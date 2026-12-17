package com.minezone.auth.client;

import com.minezone.auth.MinezoneAuth;
import com.minezone.auth.early.ModChoices;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.lang.reflect.Constructor;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** The built-in screen also works with clients that have not yet installed the new UI Kit. */
final class MapChoiceViews {
    private static final Set<String> JOURNEY = Set.of("journeymap");
    private static final Set<String> XAERO = Set.of("xaerominimap", "xaeroworldmap");
    private static Constructor<? extends Screen> factory = lookup("ru.minezone.uikit.client.MapChoiceScreen",
            int.class, boolean.class, String.class, IntConsumer.class, Runnable.class);
    private static Constructor<? extends Screen> instantFactory = lookup("ru.minezone.uikit.client.MapChoiceScreen",
            int.class, boolean.class, String.class, IntConsumer.class, Runnable.class, boolean.class);
    private static Constructor<? extends Screen> promptFactory = lookupPrompt("ru.minezone.uikit.client.MapPromptScreen");

    private static Constructor<? extends Screen> restartFactory = lookupRestart("ru.minezone.uikit.client.MapRestartScreen");

    static Screen create(ModChoices choices, boolean playing, Consumer<Set<String>> save, Runnable cancel) {
        return create(choices, playing, false, save, cancel);
    }

    static Screen create(ModChoices choices, boolean playing, boolean dual, Consumer<Set<String>> save, Runnable cancel) {
        var catalog = choices.catalog();
        if ((dual ? instantFactory : factory) != null && catalog.resolve(ModChoices.MAP_IDS).containsAll(ModChoices.MAP_IDS)
                && catalog.items().stream().filter(item -> ModChoices.MAP_IDS.contains(item.id()))
                        .allMatch(item -> item.requires().isEmpty())) {
            var selected = choices.maps();
            int initial = selected.isEmpty() ? 2 : selected.equals(JOURNEY) ? 0 : selected.equals(XAERO) ? 1 : -1;
            var update = ClientKeys.UPDATE;
            String keyHint = update.isDefault() ? "U / Г" : update.getTranslatedKeyMessage().getString();
            IntConsumer saveMap = index -> {
                switch (index) {
                    case 0 -> save.accept(JOURNEY);
                    case 1 -> save.accept(XAERO);
                    case 2 -> save.accept(Set.of());
                    default -> throw new IllegalArgumentException("Invalid map selection");
                }
            };
            try {
                if (dual) return instantFactory.newInstance(initial, playing, keyHint, saveMap, cancel, true);
                return factory.newInstance(initial, playing, keyHint, saveMap, cancel);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                if (dual) instantFactory = null;
                else factory = null;
                MinezoneAuth.LOGGER.warn("Could not open the UI Kit map selection. Using built-in controls.", unavailable);
            }
        }
        return new MapOptionsScreen(choices, playing, dual, save, cancel);
    }

    enum RestartAction { NOW, LATER, CANCEL }

    static Prompt restartPromptContent(boolean missing) {
        return new Prompt(Component.translatable("minezoneauth.menu.maps"), Component.empty(),
                Component.translatable("minezoneauth.choices.restart_title"),
                Component.translatable(missing ? "minezoneauth.choices.download_detail"
                        : "minezoneauth.choices.restart_detail"),
                Component.translatable("minezoneauth.choices.restart_note"), List.of(
                        Component.translatable(missing ? "minezoneauth.choices.download_now"
                                : "minezoneauth.choices.restart_now"),
                        Component.translatable("minezoneauth.choices.restart_later"),
                        CommonComponents.GUI_CANCEL));
    }

    static Screen restartPrompt(boolean missing, Consumer<RestartAction> decision) {
        return restartPrompt(missing, false, decision);
    }

    static Screen restartPrompt(boolean missing, boolean extras, Consumer<RestartAction> decision) {
        var content = restartPromptContent(missing);
        var prompt = extras ? new Prompt(Component.translatable("minezoneauth.optional_mods.title"),
                Component.empty(), Component.translatable("minezoneauth.selection.restart"),
                content.detail(), content.note(), content.actions()) : content;
        IntConsumer choose = index -> decision.accept(RestartAction.values()[index]);
        if (restartFactory != null) {
            try {
                return prompt.instantiateRestart(restartFactory, choose);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                restartFactory = null;
                MinezoneAuth.LOGGER.warn("Could not open the UI Kit map restart prompt. Using built-in controls.", unavailable);
            }
        }
        return new FallbackMapPromptScreen(prompt, choose, MapPromptStyle.lookup());
    }

    static Constructor<? extends Screen> lookupRestart(String type) {
        return lookup(type, Component.class, Component.class, Component.class, Component.class, Component.class,
                List.class, IntConsumer.class);
    }

    static Prompt savingPrompt() { return savingPrompt(false); }

    static Prompt savingPrompt(boolean extras) {
        return new Prompt(Component.translatable(extras ? "minezoneauth.optional_mods.title" : "minezoneauth.menu.maps"), Component.empty(),
                Component.translatable("minezoneauth.choices.saving"), Component.empty(), Component.empty(), List.of());
    }

    static Prompt saveFailedPrompt() { return saveFailedPrompt(false); }

    static Prompt saveFailedPrompt(boolean extras) {
        return new Prompt(Component.translatable(extras ? "minezoneauth.optional_mods.title" : "minezoneauth.menu.maps"), Component.empty(),
                Component.translatable(extras ? "minezoneauth.selection.failed" : "minezoneauth.choices.failed"),
                Component.translatable(extras ? "minezoneauth.selection.retry" : "minezoneauth.choices.retry"), Component.empty(),
                List.of(Component.translatable("minezoneauth.choices.back_to_maps"), CommonComponents.GUI_CANCEL));
    }

    static Screen prompt(Prompt prompt, Consumer<Boolean> decision) {
        if (promptFactory != null) {
            try {
                return prompt.instantiate(promptFactory, decision);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                promptFactory = null;
                MinezoneAuth.LOGGER.warn("Could not open the UI Kit map prompt. Using built-in controls.", unavailable);
            }
        }
        return new FallbackMapPromptScreen(prompt, decision);
    }

    static Constructor<? extends Screen> lookupPrompt(String type) {
        return lookup(type, Component.class, Component.class, Component.class, Component.class, Component.class,
                List.class, Consumer.class);
    }

    private static Constructor<? extends Screen> lookup(String type, Class<?>... parameters) {
        try {
            return Class.forName(type, false, MapChoiceViews.class.getClassLoader()).asSubclass(Screen.class)
                    .getConstructor(parameters);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    record Prompt(Component title, Component subtitle, Component heading, Component detail, Component note,
                  List<Component> actions) {
        Screen instantiateRestart(Constructor<? extends Screen> constructor, IntConsumer decision)
                throws ReflectiveOperationException {
            return constructor.newInstance(title, subtitle, heading, detail, note, actions, decision);
        }

        Screen instantiate(Constructor<? extends Screen> constructor, Consumer<Boolean> decision)
                throws ReflectiveOperationException {
            return constructor.newInstance(title, subtitle, heading, detail, note, actions, decision);
        }
    }

    private MapChoiceViews() {}
}
