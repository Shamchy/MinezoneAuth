package com.minezone.auth.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class OptionalPanelArtTest {
    private static final Font WIDE_FONT = new Font(Font.SANS_SERIF, Font.PLAIN, 16)
            .deriveFont(AffineTransform.getScaleInstance(1.15, 1));

    private static final Map<String, String> CHOOSE_LABELS = Map.ofEntries(
            Map.entry("title", "Обновление MineZone"),
            Map.entry("subtitle", "Выберите дополнения перед входом"),
            Map.entry("lang", "EN"),
            Map.entry("required", "Для входа · 10 модов"),
            Map.entry("automatic", "Добавлены автоматически"),
            Map.entry("requiredSize", "55,9 МБ"),
            Map.entry("optional", "По желанию"),
            Map.entry("count", "2 / 10"),
            Map.entry("toggle", "Выбрать все"),
            Map.entry("files", "Файлов · 21"),
            Map.entry("total", "62,8 МБ"),
            Map.entry("cancel", "Отмена"),
            Map.entry("next", "Далее →"));

    private static final Map<String, String> REQUIRED_LABELS = Map.of(
            "title", "Моды для входа", "lang", "EN",
            "tip", "Эти моды нужны для подключения к серверу.",
            "group", "Для входа · 10", "total", "55,9 МБ", "back", "Назад");

    private static final List<OptionalPanel.Row> OPTIONS = IntStream.range(0, 10)
            .mapToObj(i -> new OptionalPanel.Row("mod:" + i,
                    i == 0 ? "Controlling" : "More Overlays Updated",
                    i == 0 ? "Поиск по назначенным клавишам" : "Подсветка предметов в сундуках", "151 КБ",
                    i == 0 ? "Searchables включена" : "", null, null, i == 0, i == 1, i == 2))
            .toList();

    @Test public void wideLayoutFollowsTheReferenceAndExposesWholeRowBounds() {
        var layout = layout(1280, 820, false, CHOOSE_LABELS, OPTIONS, -50);
        assertEquals(306, layout.listX());
        assertEquals(297, layout.listY());
        assertEquals(668, layout.listWidth());
        assertEquals(369, layout.listHeight());
        assertEquals(0, layout.scroll());
        assertEquals(90, hit(layout, "mod:0").height());
        assertEquals(69, hit(layout, "mod:1").height());
        assertTrue(hit(layout, "mod:9").y() > layout.listY() + layout.listHeight());
        assertEquals("mod:0", layout.target(layout.listX() + 25, layout.listY() + 10));
        assertEquals("mod:1", layout.move("mod:0", 1).id());
        assertEquals("mod:2", layout.move("mod:1", 1).id());
        assertBefore(hit(layout, "cancel"), hit(layout, "next"));
    }

    @Test public void compactLayoutKeepsFooterReachableAndRowsClippedAtBothEnds() {
        var top = layout(320, 240, false, CHOOSE_LABELS, OPTIONS, 0);
        var end = layout(320, 240, false, CHOOSE_LABELS, OPTIONS, Integer.MAX_VALUE);
        assertTrue(top.listHeight() >= 70);
        assertTrue(top.thumbHeight() > 0);
        assertEquals(top.listY(), top.thumbY());
        assertEquals(end.listY() + end.listHeight(), end.thumbY() + end.thumbHeight());
        assertEquals(end.limit(), end.scroll());
        assertTrue(hit(end, "mod:0").y() < end.listY());
        assertTrue(hit(end, "mod:9").y() + hit(end, "mod:9").height() <= end.listY() + end.listHeight());
        assertEquals(hit(top, "next"), hit(end, "next"));
        assertTrue(hit(end, "next").y() >= end.listY() + end.listHeight());
        assertFalse(end.target(end.listX() + 25, end.listY() - 1).startsWith("mod:"));
        int reveal = top.reveal(hit(top, "mod:9"));
        assertTrue(reveal > 0);
        assertTrue(reveal <= end.limit());
    }

    @Test public void requiredEntriesStayKeyboardReachableAndDoNotOverlapFooter() {
        var files = IntStream.range(0, 10)
                .mapToObj(i -> new OptionalPanel.Row("file:" + i, "Название файла " + i, "", "18,2 МБ", "",
                        null, null, false, true, false))
                .toList();
        var wide = layout(1280, 820, true, REQUIRED_LABELS, files, 1000);
        assertEquals(0, wide.scroll());
        assertEquals(0, wide.thumbHeight());
        assertEquals("file:0", wide.move("lang", 1).id());
        assertEquals("back", wide.move("file:9", 1).id());
        assertEquals(42, hit(wide, "file:5").height());
        assertTrue(hit(wide, "file:9").y() + 42 < hit(wide, "back").y());
        var compact = layout(320, 240, true, REQUIRED_LABELS, files, 1000);
        assertTrue(compact.scroll() > 0);
        assertEquals(compact.limit(), compact.scroll());
        assertFalse(compact.target(compact.listX() + 10, compact.listY() - 1).startsWith("file:"));
    }

    @Test public void optionalHeaderActionsAndAnEmptyListHaveIndependentHitAreas() {
        var labels = new HashMap<>(CHOOSE_LABELS);
        labels.put("map", "Карта");
        labels.put("show_all", "Все моды ›");
        labels.put("optional", "Все моды ›");
        labels.put("clear", "Снять все");
        labels.remove("required");
        labels.put("empty", "Нет новых дополнений");
        var layout = layout(320, 240, false, labels, List.of(), 500);
        assertEquals(0, layout.scroll());
        assertEquals(0, layout.thumbHeight());
        assertBefore(hit(layout, "map"), hit(layout, "lang"));
        assertBefore(hit(layout, "show_all"), hit(layout, "clear"));
        assertBefore(hit(layout, "clear"), hit(layout, "toggle"));
        assertTrue(layout.hits().stream().noneMatch(h -> h.id().equals("required")));
    }

    @Test public void compactHiDpiCatalogHasIndependentSwitchesAndBulkActions() {
        var labels = new HashMap<>(CHOOSE_LABELS);
        labels.put("count", "1 / 10");
        labels.put("map", "Карта");
        labels.put("clear", "Снять все");
        var image = new BufferedImage(1920, 1440, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            g.scale(6, 6);
            var screen = OptionalPanelArt.paint(g, new OptionalPanel.View(320, 240, false, labels,
                    OPTIONS, 0, "", "", OptionalPanel.Theme.DEFAULT));
            for (String id : List.of("map", "lang", "required", "clear", "toggle", "mod:0", "mod:1", "cancel", "next")) {
                var control = hit(screen, id);
                assertEquals(id, screen.target(control.x() + control.width() / 2, control.y() + control.height() / 2));
            }
            assertEquals("mod:1", screen.target(280, hit(screen, "mod:1").y() + 17));
            assertTrue(hit(screen, "mod:1").y() + hit(screen, "mod:1").height()
                    <= screen.listY() + screen.listHeight());
        } finally {
            g.dispose();
        }
    }

    @Test public void localizedSummariesFitAtTheSmallestGuiSize() throws Exception {
        for (String locale : List.of("ru_ru", "en_us")) {
            String path = "/assets/minezoneauth/lang/" + locale + ".json";
            try (var stream = getClass().getResourceAsStream(path);
                 var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                JsonObject lang = JsonParser.parseReader(reader).getAsJsonObject();
                String backup = translate(lang, "check_backup");
                var labels = new HashMap<>(CHOOSE_LABELS);
                labels.put("cancel", translate(lang, "cancel"));
                labels.put("next", lang.get("minezoneauth.extras.next").getAsString() + " →");
                labels.put("files", translate(lang, "selection_changed"));
                labels.put("total", backup);
                assertSummaryFits(locale, labels, OptionalPanelArt.SYSTEM);
                assertSummaryFits(locale, labels, WIDE_FONT);

                String maxSize = locale.equals("ru_ru") ? "4 096,0 МБ" : "4,096.0 MB";
                labels.put("files", translate(lang, "download_total").formatted(maxSize));
                labels.put("total", backup);
                assertSummaryFits(locale, labels, OptionalPanelArt.SYSTEM);
                assertSummaryFits(locale, labels, WIDE_FONT);

                labels.remove("files");
                labels.put("total", translate(lang, "no_download"));
                assertSummaryFits(locale, labels, OptionalPanelArt.SYSTEM);
                assertSummaryFits(locale, labels, WIDE_FONT);
            }
        }
    }

    private static String translate(JsonObject lang, String key) {
        return lang.get("minezoneauth.extras.panel." + key).getAsString();
    }

    private static void assertSummaryFits(String locale, Map<String, String> labels, Font font) {
        var compact = new BufferedImage(320, 240, BufferedImage.TYPE_INT_ARGB);
        var control = new BufferedImage(540, 240, BufferedImage.TYPE_INT_ARGB);
        var layout = paint(compact, false, labels, OPTIONS, 0, font);
        var reference = paint(control, false, labels, OPTIONS, 0, font);
        String summary = locale + " " + labels.getOrDefault("files", "") + " / " + labels.get("total")
                + " in " + font.getFamily() + " " + font.getTransform();
        int textWidth = (int) Math.ceil(Math.max(advance(labels.getOrDefault("files", ""), font.deriveFont(Font.PLAIN, 11f)),
                advance(labels.get("total"), font.deriveFont(Font.BOLD, 15f))));
        assertEquals(86, reference.listHeight());
        assertArrayEquals(summary, summaryPixels(control, reference, textWidth), summaryPixels(compact, layout, textWidth));

        var first = hit(layout, "mod:0");
        var last = hit(paint(compact, false, labels, OPTIONS, Integer.MAX_VALUE, font), "mod:9");
        assertTrue(summary, first.height() <= layout.listHeight());
        assertEquals(first.id(), layout.target(first.x() + 10, first.y() + first.height() / 2));
        assertEquals(layout.listY() + layout.listHeight(), last.y() + last.height());
        assertBefore(hit(layout, "cancel"), hit(layout, "next"));
        for (String action : List.of("cancel", "next")) {
            var button = hit(layout, action);
            assertEquals(action, layout.target(button.x() + button.width() / 2, button.y() + button.height() / 2));
        }
    }

    private static float advance(String text, Font font) {
        if (text.isEmpty()) return 0;
        if (font.canDisplayUpTo(text) != -1) font = new Font(Font.SANS_SERIF, font.getStyle(), font.getSize());
        return new TextLayout(text, font, new FontRenderContext(null, true, true)).getAdvance();
    }

    private static int[] summaryPixels(BufferedImage image, OptionalPanel.Layout layout, int textWidth) {
        int panelWidth = Math.round(image.getWidth() * .99f);
        int left = (image.getWidth() - panelWidth) / 2 + 11;
        int footerTop = layout.listY() + layout.listHeight();
        var cancel = hit(layout, "cancel");
        boolean stacked = cancel.y() - footerTop > 7;
        int available = stacked ? panelWidth - 22 : cancel.x() - left - 6;
        assertTrue("Summary requires " + textWidth + " px with " + available + " px available", textWidth <= available);
        // Align the same text baselines, and include every pixel of the complete line.
        return image.getRGB(left, footerTop + (stacked ? 1 : 7), textWidth, 33, null, 0, textWidth);
    }

    @Test public void paintKeepsTheCanvasTransparentOutsideThePanel() {
        var image = new BufferedImage(320, 240, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            OptionalPanelArt.paint(g, new OptionalPanel.View(320, 240, false, CHOOSE_LABELS,
                    OPTIONS, 0, "", "next", OptionalPanel.Theme.DEFAULT));
        } finally {
            g.dispose();
        }
        assertEquals(0, image.getRGB(0, 0));
        assertEquals(0xF7, image.getRGB(160, 5) >>> 24);
        assertEquals(0xFF, image.getRGB(285, 205) >>> 24);
    }

    private static void assertBefore(OptionalPanel.Hit left, OptionalPanel.Hit right) {
        assertTrue(left.id() + " overlaps " + right.id(), left.x() + left.width() <= right.x());
    }

    private static OptionalPanel.Hit hit(OptionalPanel.Layout layout, String id) {
        return layout.hits().stream().filter(hit -> hit.id().equals(id)).findFirst().orElseThrow();
    }

    private static OptionalPanel.Layout layout(int width, int height, boolean required, Map<String, String> labels,
                                               List<OptionalPanel.Row> rows, int scroll) {
        return paint(new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), required, labels, rows, scroll);
    }

    private static OptionalPanel.Layout paint(BufferedImage image, boolean required, Map<String, String> labels,
                                              List<OptionalPanel.Row> rows, int scroll) {
        return paint(image, required, labels, rows, scroll, OptionalPanelArt.SYSTEM);
    }

    private static OptionalPanel.Layout paint(BufferedImage image, boolean required, Map<String, String> labels,
                                              List<OptionalPanel.Row> rows, int scroll, Font font) {
        var g = image.createGraphics();
        try {
            return OptionalPanelArt.paint(g, new OptionalPanel.View(image.getWidth(), image.getHeight(), required,
                    labels, rows, scroll, "", "", OptionalPanel.Theme.DEFAULT), font);
        } finally {
            g.dispose();
        }
    }
}
