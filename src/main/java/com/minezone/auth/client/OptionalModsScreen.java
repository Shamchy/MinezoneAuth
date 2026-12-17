package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.ModList;
import org.lwjgl.glfw.GLFW;

import java.text.NumberFormat;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** One scrollable draft. No files are touched until the normal updater verifies its offer. */
final class OptionalModsScreen extends Screen {
    private final ModChoices draft;
    private final boolean playing;
    private final Consumer<Set<String>> save;
    private final Consumer<Set<String>> editMaps;
    private final Runnable cancel;
    private final List<OptionalMods.Item> options;
    private List<OptionalMods.Item> visibleOptions;
    private final List<Pack.Entry> required;
    private final Set<String> currentFiles;
    private final Set<String> savedExtras;
    private final Set<String> pendingBackupExtras;
    private final Map<String, String> names = new HashMap<>();
    private final MapPromptStyle style = MapPromptStyle.lookup();
    private final ExtraSelection selection;

    private static final ResourceLocation GLASS = ResourceLocation.fromNamespaceAndPath(
            "minezone_ui_kit", "textures/gui/backgrounds/glass.png");
    private final OptionalPanelTexture texture = new OptionalPanelTexture();
    private OptionalPanelText words;
    private OptionalPanel.Layout layout;
    private OptionalPanel.Theme theme;
    private List<OptionalPanel.Row> rows;
    private Map<String, String> labels;
    private boolean requiredView, glass, selectGroup;
    private String focus = "";
    private int scroll, savedScroll, grab = -1, inset, cssWidth, cssHeight;

    OptionalModsScreen(ModChoices draft, boolean playing, Consumer<Set<String>> save,
                       Consumer<Set<String>> editMaps, Runnable cancel) {
        this(draft, playing, save, editMaps, cancel, Set.of());
    }

    OptionalModsScreen(ModChoices draft, boolean playing, Consumer<Set<String>> save,
                       Consumer<Set<String>> editMaps, Runnable cancel, Set<String> newIds) {
        this(draft, playing, save, editMaps, cancel, newIds, List.of(), Set.of());
    }

    OptionalModsScreen(ModChoices draft, boolean playing, Consumer<Set<String>> save,
                       Consumer<Set<String>> editMaps, Runnable cancel, Set<String> newIds,
                       List<Pack.Entry> required, Set<String> currentFiles) {
        this(draft, playing, save, editMaps, cancel, newIds, required, currentFiles, draft.extraIds(), Set.of());
    }

    OptionalModsScreen(ModChoices draft, boolean playing, Consumer<Set<String>> save,
                       Consumer<Set<String>> editMaps, Runnable cancel, Set<String> newIds,
                       List<Pack.Entry> required, Set<String> currentFiles, Set<String> savedExtras,
                       Set<String> pendingBackupExtras) {
        super(text("title"));
        this.draft = draft;
        this.playing = playing;
        this.save = save;
        this.editMaps = editMaps;
        this.cancel = cancel;
        this.required = List.copyOf(required);
        this.currentFiles = Set.copyOf(currentFiles);
        this.savedExtras = Set.copyOf(savedExtras);
        this.pendingBackupExtras = Set.copyOf(pendingBackupExtras);
        this.selection = new ExtraSelection(draft, required, currentFiles, savedExtras);
        options = draft.extras().stream()
                .filter(item -> selection.showOption(item.id())).toList();
        visibleOptions = filterOptions(options, newIds);
        names.put("searchables", "Searchables");
        for (var item : draft.catalog().items()) names.put(item.id(), item.title());
    }

    private Set<String> chosenExtras() {
        return draft.combine(draft.maps(), selection.selected()).extraIds();
    }

    static List<OptionalMods.Item> filterOptions(List<OptionalMods.Item> options, Set<String> newIds) {
        if (newIds.isEmpty()) return options;
        var recent = options.stream().filter(item -> newIds.contains(item.id())).toList();
        return recent.isEmpty() || recent.size() == options.size() ? options : recent;
    }

    static Component fileSize(long bytes, NumberFormat format) {
        if (bytes < 1024) return text("bytes", format.format(bytes));
        if (bytes < 1024 * 1024) return text("kib", format.format(bytes / 1024.0));
        return text("mib", format.format(bytes / (1024.0 * 1024)));
    }

    static Component mapName(Set<String> ids) {
        if (ids.contains("journeymap")) return Component.literal("JourneyMap");
        if (ids.contains("xaerominimap") && ids.contains("xaeroworldmap")) return Component.literal("Xaero");
        if (ids.contains("xaerominimap")) return Component.literal("Xaero’s Minimap");
        if (ids.contains("xaeroworldmap")) return Component.literal("Xaero’s World Map");
        return Component.translatable("minezoneauth.optional_mods.none");
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("minezoneauth.extras." + key, args);
    }

    @Override protected void init() {
        var resources = minecraft.getResourceManager();
        words = new OptionalPanelText(resources, words == null
                ? minecraft.getLanguageManager().getSelected().startsWith("ru") : words.russian);
        theme = palette();
        glass = theme == OptionalPanel.Theme.DEFAULT && !minecraft.options.highContrast().get()
                && resources.getResource(GLASS).isPresent();
        refresh();
    }

    private OptionalPanel.Theme palette() {
        var defaults = OptionalPanel.Theme.DEFAULT;
        if (style == null || style.standardUpdateTheme()) return defaults;
        return new OptionalPanel.Theme(style.color("text", defaults.text()), style.color("muted", defaults.muted()),
                style.color("accent", defaults.mint()), style.color("base", defaults.panel()),
                style.color("raised", defaults.raised()), style.color("border", defaults.border()),
                style.color("surface", defaults.button()), style.color("onAccent", defaults.primaryText()));
    }

    private long bytes(List<Pack.Entry> files) {
        return files.stream().filter(f -> !currentFiles.contains(f.name())).mapToLong(Pack.Entry::size).sum();
    }

    record DownloadSummary(int files, long bytes, boolean changed, boolean checkBackup) {}

    static DownloadSummary downloadSummary(ModChoices draft, Set<String> selected, Set<String> savedExtras,
                                           List<Pack.Entry> required, Set<String> currentFiles,
                                           Set<String> pendingBackupExtras, Predicate<String> loaded) {
        var files = new ArrayList<>(required);
        files.addAll(draft.catalog().selected(selected));
        int missing = 0;
        long bytes = 0;
        for (var file : files) {
            if (currentFiles.contains(file.name())) continue;
            missing++;
            bytes += file.size();
        }
        var choice = draft.combine(draft.maps(), selected);
        boolean checkBackup = !choice.selected().containsAll(pendingBackupExtras)
                || ChoiceMenu.hasPendingExtraDisable(savedExtras, choice, loaded);
        return new DownloadSummary(missing, bytes, !choice.extraIds().equals(savedExtras), checkBackup);
    }

    private void refresh() {
        layout = null;
        grab = -1;
        var display = new HashMap<String, String>();
        display.put("title", words.get(requiredView ? "panel.required" : playing ? "title" : "update"));
        display.put("lang", words.russian ? "EN" : "RU");
        display.put("empty", words.get(requiredView ? "no_files" : "empty"));
        if (requiredView) {
            display.put("tip", words.get("panel.tip"));
            display.put("group", words.get("panel.group", required.size()));
            display.put("back", words.get("panel.back"));
            display.put("total", words.size(bytes(required)));
            rows = required.stream().map(this::file).toList();
        } else {
            display.put("subtitle", words.get(playing ? "playing_hint" : "panel.choose"));
            if (editMaps != null) display.put("map", words.get("panel.map"));
            if (!required.isEmpty()) {
                display.put("required", words.required(required.size()));
                display.put("requiredSize", words.size(bytes(required)));
                display.put("automatic", words.get("automatic"));
            }
            rows = visibleOptions.stream().map(this::option).toList();
            if (visibleOptions != options) display.put("show_all", words.get("show_all") + " ›");
            display.put("optional", display.getOrDefault("show_all", words.get("panel.optional")));
            display.put("count", rows.stream().filter(OptionalPanel.Row::selected).count() + " / " + rows.size());
            selectGroup = rows.stream().anyMatch(r -> !r.selected() && !r.unavailable() && !r.locked());
            if (selectGroup || selection.hasClearableChoices()) {
                display.put("toggle", words.get(selectGroup ? "select_all" : "clear_all"));
            }
            var summary = downloadSummary(draft, selection.selected(), savedExtras, required, currentFiles,
                    pendingBackupExtras, ModList.get()::isLoaded);
            if (summary.files() == 0) {
                if (summary.changed()) display.put("files", words.get("panel.selection_changed"));
                display.put("total", words.get(summary.checkBackup() ? "panel.check_backup" : "panel.no_download"));
            } else if (summary.checkBackup()) {
                display.put("files", words.get("panel.download_total", words.size(summary.bytes())));
                display.put("total", words.get("panel.check_backup"));
            } else {
                display.put("files", words.get("panel.files", summary.files()));
                display.put("total", words.size(summary.bytes()));
            }
            display.put("cancel", words.get("panel.cancel"));
            display.put("next", words.get("next") + " →");
        }
        labels = Map.copyOf(display);
    }

    private String dependencyNames(List<String> ids) {
        String first = names.getOrDefault(ids.getFirst(), ids.getFirst());
        if (ids.size() == 1) return first;
        if (ids.size() == 2) return words.get("dependency_pair", first, names.getOrDefault(ids.get(1), ids.get(1)));
        return words.get("more_dependencies", first, ids.size() - 1);
    }

    private OptionalPanel.Row option(OptionalMods.Item item) {
        String id = item.id();
        var deps = selection.dependencies(id);
        var users = selection.requiredBy(id);
        boolean selected = selection.selected().contains(id);
        boolean locked = selection.locked(id), unavailable = selection.unavailable(id);
        String detail = words.description(id, item.file().name());
        if (!users.isEmpty()) detail = words.get("required_by", dependencyNames(users));
        else if (locked) detail = words.get("map_requires");
        else if (unavailable && deps.isEmpty()) detail = words.get("other_map");
        String dependency = "";
        if (!deps.isEmpty()) {
            String key = unavailable ? "unavailable" : deps.stream().allMatch(selection::installed) ? "dependency_ready"
                    : selected || selection.required(deps.getFirst()) ? "panel.includes" : "panel.needs";
            dependency = words.get(key, dependencyNames(deps));
        }
        long size = (selection.installed(id) ? 0 : item.file().size()) + selection.automaticDependencyBytes(id);
        return new OptionalPanel.Row("mod:" + id, item.title(), detail, size == 0 ? words.get("installed") : words.size(size),
                dependency, texture.icon(ModIcons.forId(id)), deps.isEmpty() ? null : texture.icon(ModIcons.forId(deps.getFirst())),
                selected, locked, unavailable);
    }

    private OptionalPanel.Row file(Pack.Entry file) {
        var item = draft.catalog().items().stream().filter(i -> i.file().equals(file)).findFirst().orElse(null);
        String title = item == null ? ModIcons.displayName(file.name()) : item.title();
        var icon = item == null ? ModIcons.forFile(file.name()) : ModIcons.forId(item.id());
        return new OptionalPanel.Row("file:" + file.name(), title, file.name(),
                currentFiles.contains(file.name()) ? words.get("installed") : words.size(file.size()),
                "", texture.icon(icon), null, true, true, false);
    }

    @Override public void renderBackground(GuiGraphics g, int mx, int my, float delta) {
        if (minecraft.level != null) {
            renderTransparentBackground(g);
        } else if (glass) {
            // The reference uses CSS background-position:center and background-size:cover.
            float scale = Math.max(width / 1254f, height / 406f);
            int w = Math.round(1254 * scale), h = Math.round(406 * scale);
            g.blit(GLASS, (width - w) / 2, (height - h) / 2, w, h, 0, 0, 1254, 406, 1254, 406);
            g.fillGradient(0, 0, width, height, 0x52102a46, 0x6b02132d);
        } else if (style == null || !style.surface(g, "background", 0, 0, width, height)) {
            super.renderBackground(g, mx, my, delta);
        }
    }

    @Override public void render(GuiGraphics g, int mx, int my, float delta) {
        super.render(g, mx, my, delta);
        var warning = minecraft.getToasts().getToast(SystemToast.class, SystemToast.SystemToastId.UNSECURE_SERVER_WARNING);
        int top = warning == null || width - warning.width() >= (width + 710) / 2
                || warning.height() < (height - 710) / 2 ? 0 : warning.height();
        if (top != inset) {
            inset = top;
            layout = null;
            grab = -1;
        }
        // Retain a usable logical viewport even with a toast above a 320 x 240 GUI.
        cssHeight = Math.max(240, height - inset);
        cssWidth = Math.round((float) width * cssHeight / Math.max(1, height - inset));
        String hover = layout == null ? "" : layout.target(localX(mx), localY(my));
        var view = new OptionalPanel.View(cssWidth, cssHeight, requiredView, labels, rows, scroll, hover, focus, theme);
        layout = texture.draw(g, view, minecraft.getWindow().getGuiScale(), width, height, inset);
        if (layout != null) scroll = layout.scroll();
    }

    private int localX(double x) { return (int) Math.floor(x * cssWidth / width); }
    private int localY(double y) { return (int) Math.floor((y - inset) * cssHeight / (height - inset)); }

    private void activate(String id) {
        switch (id) {
            case "cancel", "back" -> onClose();
            case "next" -> save.accept(chosenExtras());
            case "map" -> editMaps.accept(chosenExtras());
            case "required" -> {
                requiredView = true;
                savedScroll = scroll;
                scroll = 0;
                if (!focus.isEmpty()) focus = "back";
                refresh();
            }
            case "show_all" -> {
                visibleOptions = options;
                scroll = 0;
                focus = "mod:" + options.getFirst().id();
                refresh();
            }
            case "lang" -> {
                words = new OptionalPanelText(minecraft.getResourceManager(), !words.russian);
                refresh();
            }
            case "toggle" -> {
                if (selectGroup)
                    selection.selectGroup(visibleOptions.stream().map(OptionalMods.Item::id).toList(), true);
                else selection.selectAll(false);
                refresh();
            }
            default -> {
                if (!id.startsWith("mod:")) return;
                String key = id.substring(4);
                if (selection.locked(key) || selection.unavailable(key)) return;
                selection.toggle(key);
                refresh();
            }
        }
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (button != 0 || layout == null) return false;
        int mx = localX(x), my = localY(y);
        if (layout.onTrack(mx, my)) {
            grab = my >= layout.thumbY() && my < layout.thumbY() + layout.thumbHeight()
                    ? my - layout.thumbY() : layout.thumbHeight() / 2;
            scroll = layout.dragged(my, grab);
            focus = "";
            return true;
        }
        String id = layout.target(mx, my);
        if (id.isEmpty()) return false;
        focus = "";
        activate(id);
        return true;
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (button != 0 || grab < 0 || layout == null) return false;
        scroll = layout.dragged(localY(y), grab);
        return true;
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        if (button != 0 || grab < 0) return false;
        grab = -1;
        return true;
    }

    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (layout == null || dy == 0 || !layout.inList(localX(x), localY(y))) return false;
        scroll = Math.clamp(scroll - Math.round(38 * dy), 0, layout.limit());
        focus = "";
        return true;
    }

    @Override public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (layout == null) return false;
        switch (key) {
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_SPACE -> {
                if (focus.isEmpty() || layout.hits().stream().noneMatch(h -> h.id().equals(focus))) return false;
                activate(focus);
            }
            case GLFW.GLFW_KEY_TAB, GLFW.GLFW_KEY_DOWN, GLFW.GLFW_KEY_UP, GLFW.GLFW_KEY_LEFT, GLFW.GLFW_KEY_RIGHT -> {
                boolean reverse = key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_UP
                        || key == GLFW.GLFW_KEY_TAB && (mods & GLFW.GLFW_MOD_SHIFT) != 0;
                var hit = layout.move(focus, reverse ? -1 : 1);
                if (hit == null) return false;
                focus = hit.id();
                scroll = layout.reveal(hit);
            }
            case GLFW.GLFW_KEY_HOME, GLFW.GLFW_KEY_END, GLFW.GLFW_KEY_PAGE_DOWN, GLFW.GLFW_KEY_PAGE_UP -> {
                int target = switch (key) {
                    case GLFW.GLFW_KEY_HOME -> 0;
                    case GLFW.GLFW_KEY_END -> layout.limit();
                    case GLFW.GLFW_KEY_PAGE_UP -> scroll - layout.listHeight();
                    default -> scroll + layout.listHeight();
                };
                scroll = Math.clamp(target, 0, layout.limit());
                focus = "";
            }
            default -> { return super.keyPressed(key, scan, mods); }
        }
        return true;
    }

    @Override protected void updateNarrationState(NarrationElementOutput out) {
        super.updateNarrationState(out);
        if (labels == null) return;
        String description = labels.getOrDefault(focus, "");
        if (focus.equals("map")) description = words.get("map", mapName(draft.maps()).getString());
        for (var row : rows) {
            if (!focus.equals(row.id())) continue;
            description = String.join(" ", row.title(), row.description(), row.size(), row.dependency(),
                    requiredView ? "" : words.get(row.selected() ? "selected" : "unselected"));
            break;
        }
        out.add(NarratedElementType.POSITION, Component.literal(description));
        out.add(NarratedElementType.HINT, Component.literal(labels.getOrDefault("files", "") + " " + labels.get("total")));
    }

    @Override public void onClose() {
        if (!requiredView) {
            cancel.run();
            return;
        }
        requiredView = false;
        scroll = savedScroll;
        if (!focus.isEmpty()) focus = "required";
        refresh();
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public Component getTitle() {
        return labels == null ? super.getTitle() : Component.literal(labels.get("title"));
    }

    @Override public void removed() {
        texture.close();
        rows = List.of();
        layout = null;
        super.removed();
    }
}
