package com.minezone.auth.client;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Paints the optional-mod panel and reports its controls in the same logical coordinates. */
final class OptionalPanelArt {
    private static final Color FOCUS = new Color(0xFFDB7D);
    static final Font SYSTEM = systemFont();

    private final Graphics2D g;
    private final Font baseFont;
    private final OptionalPanel.View view;
    private final OptionalPanel.Theme theme;
    private final List<OptionalPanel.Hit> hits = new ArrayList<>();
    private final boolean compact;
    private final boolean shortWindow;
    private final boolean reference;
    private final int x;
    private final int y;
    private final int width;
    private final int height;
    private final int radius;
    private final int textSize;
    private final int smallSize;
    private final Color ink;
    private final Color muted;
    private final Color accent;
    private final Color hover;

    static OptionalPanel.Layout paint(Graphics2D graphics, OptionalPanel.View view) {
        return paint(graphics, view, SYSTEM);
    }

    static OptionalPanel.Layout paint(Graphics2D graphics, OptionalPanel.View view, Font baseFont) {
        var g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            return new OptionalPanelArt(g, view, baseFont).paint();
        } finally {
            g.dispose();
        }
    }

    private OptionalPanelArt(Graphics2D g, OptionalPanel.View view, Font baseFont) {
        this.g = g;
        this.baseFont = baseFont;
        this.view = view;
        theme = view.theme();
        compact = view.width() <= 596 || view.height() <= 520;
        shortWindow = view.height() <= 315;
        reference = theme.panel() == 0xF70D1F2F && theme.mint() == 0xFF6DF1CF;
        width = compact ? Math.min(580, Math.round(view.width() * .99f))
                : Math.min(710, Math.round(view.width() * .96f));
        height = compact ? Math.round(view.height() * .98f)
                : view.height() >= 736 ? 691 : Math.min(710, Math.round(view.height() * .94f));
        x = (view.width() - width) / 2;
        y = (view.height() - height + 1) / 2;
        radius = compact ? 14 : 26;
        textSize = compact ? 14 : 16;
        smallSize = compact ? 12 : 14;
        ink = new Color(theme.text(), true);
        muted = new Color(theme.muted(), true);
        accent = new Color(theme.mint(), true);
        hover = tone(0x244055, theme.button(), theme.text(), .08f);
    }

    private OptionalPanel.Layout paint() {
        var panel = rounded(x + .5f, y + .5f, width - 1, height - 1, radius);
        Shape originalClip = g.getClip();
        Area outside = new Area(new Rectangle(view.width(), view.height()));
        outside.subtract(new Area(panel));
        g.clip(outside);
        shadow();
        g.setClip(originalClip);
        fill(panel, new Color(theme.panel(), true));

        g.clip(panel);
        int top = header();
        top = view.required() ? requiredIntro(top) : chooserIntro(top);
        int padding = compact ? 10 : 21;
        int listX = x + padding;
        int listWidth = width - 2 * padding;
        var footer = footerLayout();
        var list = rows(listX, top, listWidth, Math.max(0, footer.top() - top));
        paintFooter(footer);
        g.setClip(originalClip);
        stroke(panel, new Color(theme.border(), true), 1f);
        return new OptionalPanel.Layout(hits, listX, top, listWidth, list.height,
                list.extent, list.scroll, list.thumbY, list.thumbHeight);
    }

    private int header() {
        int pad = compact ? (shortWindow ? 11 : 13) : 27;
        int mark = compact ? 28 : 48;
        int markGap = compact ? 8 : 14;
        int headerHeight = compact ? (shortWindow ? 41 : 48) : view.required() ? 90 : 100;
        float center = y + headerHeight / 2f + (compact ? 0 : 2.5f);
        int left = x + pad;
        int right = x + width - pad;
        cube(left, center - mark / 2f, mark);

        String lang = view.text("lang");
        String map = view.text("map");
        Font smallAction = font(13, Font.BOLD);
        int actionHeight = compact ? (shortWindow ? 30 : 29) : 33;
        int langWidth = lang.isEmpty() ? 0 : (int) Math.ceil(advance(lang, smallAction)) + (compact ? 17 : 21);
        int mapWidth = map.isEmpty() ? 0 : compact ? 30 : (int) Math.ceil(advance(map, smallAction)) + 21;
        int actionY = Math.round(center - actionHeight / 2f);
        int mapX = right - langWidth - (langWidth == 0 ? 0 : 6) - mapWidth;
        int titleX = left + mark + markGap;
        int actionX = mapWidth != 0 ? mapX : right - langWidth;
        int available = (mapWidth + langWidth == 0 ? right : actionX - 6) - titleX;
        float titleSize = compact ? (shortWindow ? 17 : 19) : 28;
        Font title = font(titleSize, Font.BOLD).deriveFont(Map.of(TextAttribute.TRACKING, -.025f));
        String headline = view.text("title");
        String subtitle = view.text("subtitle");
        boolean showSubtitle = !compact && !subtitle.isEmpty();
        // The two header actions are optional. Keep both even on the smallest GUI without overlapping the title.
        if (available < advance(headline, title) && compact && mapWidth != 0 && langWidth != 0) {
            title = title.deriveFont(Math.max(titleSize - 2, 14));
        }
        var titleLine = fit(headline, title, available);
        draw(titleLine, titleX, showSubtitle ? center - 10 : center, ink);
        if (showSubtitle) oneLine(subtitle, font(smallSize, Font.PLAIN), titleX, center + 20, available, muted);
        if (mapWidth != 0) {
            var hit = new OptionalPanel.Hit("map", mapX, actionY, mapWidth, actionHeight);
            outlineAction(hit, compact ? "" : map, smallAction);
            if (compact) mapMark(mapX + mapWidth / 2f, actionY + actionHeight / 2f);
        }
        if (langWidth != 0) {
            outlineAction(new OptionalPanel.Hit("lang", right - langWidth, actionY, langWidth, actionHeight),
                    lang, smallAction);
        }
        return y + headerHeight;
    }

    private int chooserIntro(int top) {
        String required = view.text("required");
        if (!required.isEmpty()) {
            int pad = compact ? 11 : 25;
            int boxHeight = compact ? (shortWindow ? 34 : 42) : 73;
            var hit = new OptionalPanel.Hit("required", x + pad, top, width - 2 * pad, boxHeight);
            hits.add(hit);
            float boxRadius = compact ? 9 : 14;
            Color raised = new Color(theme.raised(), true);
            Color border = tone(0x38556C, theme.raised(), theme.border(), .36f);
            paintButton(hit, boxRadius, raised, hover, border);
            int inset = compact ? 11 : 17;
            int iconSize = compact ? 24 : 36;
            int labelX = hit.x() + inset + iconSize + (compact ? 6 : 14);
            float center = top + boxHeight / 2f;
            int arrowX = hit.x() + hit.width() - inset - 3;
            String size = view.text("requiredSize");
            var sizeFont = font(smallSize, Font.BOLD);
            float sizeX = arrowX - (compact ? 11 : 17) - advance(size, sizeFont);
            var name = font(textSize, Font.BOLD);
            oneLine(required, name, labelX, compact ? center : center - 11, sizeX - labelX - 8, ink);
            if (!compact) oneLine(view.text("automatic"), font(smallSize, Font.PLAIN),
                    labelX, center + 12, sizeX - labelX - 8, muted);
            draw(layout(size, sizeFont), sizeX, center, tone(0xE0EDFB, theme.muted(), theme.text(), .65f));
            lock(hit.x() + inset, center - iconSize / 2f, iconSize);
            chevron(arrowX, center);
            top += boxHeight;
        }
        int barHeight = compact ? (shortWindow ? 25 : 34) : 59;
        float center = top + barHeight / 2f + (compact ? 0 : 4);
        int edge = x + width - (compact ? 13 : 28);
        Font actionFont = font(smallSize, Font.BOLD);
        boolean twoActions = !view.text("clear").isEmpty() && !view.text("toggle").isEmpty();
        int actionPad = compact ? (twoActions ? 3 : 4) : 6;
        int toggleWidth = actionWidth(view.text("toggle"), actionFont, actionPad);
        int clearWidth = actionWidth(view.text("clear"), actionFont, actionPad);
        int toggleX = edge - toggleWidth;
        int clearX = toggleX - (toggleWidth != 0 && clearWidth != 0 ? 4 : 0) - clearWidth;
        int titleX = x + (compact ? 13 : 28);
        Font sectionFont = font(compact ? 15 : 19, Font.BOLD);
        Font countFont = font(smallSize, Font.PLAIN);
        float countWidth = advance(view.text("count"), countFont);
        int gap = compact ? 6 : 9;
        boolean showAll = !view.text("show_all").isEmpty();
        float room = clearX - titleX - countWidth - gap - 4;
        if (compact && twoActions && advance(view.text("optional"), sectionFont) > room) {
            sectionFont = sectionFont.deriveFont(13f);
        }
        var section = fit(view.text("optional"), sectionFont, room);
        if (showAll && section != null) {
            int height = compact ? 22 : 28;
            var hit = new OptionalPanel.Hit("show_all", titleX - 3, Math.round(center - height / 2f),
                    (int) Math.ceil(advance(section)) + 6, height);
            hits.add(hit);
            paintButton(hit, 6, null, hover, null);
        }
        draw(section, titleX, center, showAll ? accent : ink);
        draw(layout(view.text("count"), countFont), titleX + advance(section) + gap, center, muted);
        textAction("clear", clearX, clearWidth, center, actionFont, actionPad);
        textAction("toggle", toggleX, toggleWidth, center, actionFont, actionPad);
        return top + barHeight;
    }

    private int actionWidth(String text, Font font, int pad) {
        return text.isEmpty() ? 0 : (int) Math.ceil(advance(text, font)) + pad * 2;
    }

    private void textAction(String id, int x, int width, float center, Font font, int pad) {
        if (width == 0) return;
        int height = compact ? (shortWindow ? 22 : 24) : 28;
        var hit = new OptionalPanel.Hit(id, x, Math.round(center - height / 2f), width, height);
        hits.add(hit);
        paintButton(hit, 6, null, hover, null);
        draw(layout(view.text(id), font), hit.x() + pad, center, accent);
    }

    private int requiredIntro(int top) {
        int inset = compact ? 13 : 27;
        Font tipFont = font(compact ? 12 : 15, Font.PLAIN);
        int line = compact ? 16 : 20;
        var tip = wrap(view.text("tip"), tipFont, width - inset * 2);
        drawLines(tip, x + inset, top + line / 2f, line, tone(0xC0D6E6, theme.muted(), theme.text(), .25f));
        return top + (compact ? 6 : 16) + tip.size() * line;
    }

    private record RowText(List<TextLayout> title, List<TextLayout> description,
                           List<TextLayout> dependency, float sizeWidth, int height) {}

    private record Scroll(int height, int extent, int scroll, int thumbY, int thumbHeight) {}

    private Scroll rows(int x, int y, int width, int height) {
        int groupHeight = compact ? 33 : 36;
        int extent = view.required() ? groupHeight : 0;
        var measures = new ArrayList<RowText>(view.rows().size());
        for (var row : view.rows()) {
            var measure = measure(row, width);
            measures.add(measure);
            extent += measure.height;
        }
        int emptyLines = view.rows().isEmpty() && !view.text("empty").isEmpty() ? 1 : 0;
        extent += emptyLines * (compact ? 20 : 24);
        if (!view.required() && !compact) extent += 22;
        int limit = Math.max(0, extent - height);
        int scroll = Math.max(0, Math.min(view.scroll(), limit));
        int top = y - scroll;
        Shape originalClip = g.getClip();
        g.clipRect(x, y, width, height);
        if (view.required()) {
            draw(layout(view.text("group"), font(compact ? 13 : 15, Font.BOLD)), x, top + (compact ? 17 : 21), accent);
            top += groupHeight;
        }
        for (int i = 0; i < measures.size(); i++) {
            var row = view.rows().get(i);
            var measure = measures.get(i);
            var hit = new OptionalPanel.Hit(row.id(), x, top, width, measure.height);
            hits.add(hit);
            if (top < y + height && top + measure.height > y) {
                if (view.required()) file(row, measure, hit);
                else option(row, measure, hit);
            }
            top += measure.height;
        }
        if (emptyLines != 0) {
            oneLine(view.text("empty"), font(smallSize, Font.PLAIN), x + 5, top + 10, width - 10, muted);
        }
        g.setClip(originalClip);
        int thumbHeight = limit == 0 || height <= 0 ? 0 : Math.min(height, Math.max(15, height * height / extent));
        int thumbY = thumbHeight == 0 ? y : y + Math.round((height - thumbHeight) * (scroll / (float) limit));
        if (thumbHeight != 0) fill(rounded(x + width + 1, thumbY, 4, thumbHeight, 2),
                tone(0x477184, theme.button(), theme.border(), .65f));
        return new Scroll(height, extent, scroll, thumbY, thumbHeight);
    }

    private RowText measure(OptionalPanel.Row row, int width) {
        float size = advance(row.size(), font(smallSize, Font.PLAIN));
        if (view.required()) {
            int fileHeight = compact ? 36 : 42;
            int labelX = compact ? 28 : 44;
            int titleSize = compact ? 12 : 16;
            List<TextLayout> title = wrap(row.title(), font(titleSize, Font.PLAIN), width - labelX - size - 14);
            return new RowText(title, List.of(), List.of(), size,
                    fileHeight + Math.max(0, title.size() - 1) * (titleSize + 4));
        }
        int labelX = compact ? 39 : 58;
        int afterLabel = compact ? 45 : 64;
        if (!compact && size > 0) afterLabel += (int) Math.ceil(size) + 14;
        int textWidth = width - labelX - afterLabel;
        var title = wrap(row.title(), font(textSize, Font.BOLD), textWidth);
        var description = shortWindow ? List.<TextLayout>of()
                : wrap(row.description(), font(smallSize, Font.PLAIN), textWidth);
        var dependency = wrap(row.dependency(), font(dependencySize(), Font.BOLD), textWidth - dependencyIndent());
        int body = title.size() * titleLine() + description.size() * smallLine()
                + dependency.size() * dependencyLine() + descriptionGap(description) + dependencyGap(dependency);
        int height = Math.max(compact ? 24 : 36, body) + 2 * rowPad() + 1;
        return new RowText(title, description, dependency, compact ? 0 : size, height);
    }

    private int titleLine() { return compact ? 18 : 21; }
    private int smallLine() { return compact ? 16 : 18; }
    private int dependencySize() { return compact ? (shortWindow ? 11 : 12) : 13; }
    private int dependencyLine() { return compact ? (shortWindow ? 12 : 16) : 17; }
    private int dependencyIndent() { return compact ? 27 : 37; }
    private int rowPad() { return compact ? (shortWindow ? 6 : 9) : 13; }
    private int descriptionGap(List<TextLayout> lines) { return lines.isEmpty() ? 0 : 3; }
    private int dependencyGap(List<TextLayout> lines) { return lines.isEmpty() ? 0 : (shortWindow ? 1 : 4); }

    private void option(OptionalPanel.Row row, RowText text, OptionalPanel.Hit hit) {
        int x = hit.x();
        int top = hit.y();
        int right = x + hit.width();
        int height = hit.height();
        float middle = top + height / 2f;
        paintButton(hit, 10, null, hover, null);
        if (!hit.id().equals(view.focus())) rule(x, right, top, tone(0x283F51, theme.panel(), theme.border(), .29f));
        int iconSize = compact ? 24 : 36;
        icon(row.icon(), x + (compact ? 6 : 8), middle - iconSize / 2f, iconSize);

        int textX = x + (compact ? 39 : 58);
        int blockHeight = text.title.size() * titleLine() + text.description.size() * smallLine()
                + text.dependency.size() * dependencyLine() + descriptionGap(text.description) + dependencyGap(text.dependency);
        float cursor = middle - blockHeight / 2f;
        drawLines(text.title, textX, cursor + titleLine() / 2f, titleLine(), row.unavailable() ? muted : ink);
        cursor += text.title.size() * titleLine() + descriptionGap(text.description);
        drawLines(text.description, textX, cursor + smallLine() / 2f, smallLine(), muted);
        if (!text.dependency.isEmpty()) {
            cursor += text.description.size() * smallLine() + dependencyGap(text.dependency);
            float mid = cursor + dependencyLine() / 2f;
            Color dependency = row.selected() ? tone(0x83E4CB, theme.mint(), theme.text(), .16f) : muted;
            dependencyArrow(textX, mid, dependency);
            int depIcon = compact ? 12 : 16;
            icon(row.dependencyIcon(), textX + (compact ? 12 : 16), mid - depIcon / 2f, depIcon);
            drawLines(text.dependency, textX + dependencyIndent(), mid, dependencyLine(), dependency);
        }
        int switchWidth = compact ? 33 : 40;
        int switchX = right - (compact ? 6 : 10) - switchWidth;
        if (text.sizeWidth > 0) {
            draw(layout(row.size(), font(smallSize, Font.PLAIN)), switchX - 14 - text.sizeWidth, middle, muted);
        }
        if (row.locked() || row.unavailable()) {
            lock(switchX + (switchWidth - 21) / 2f, middle - 10.5f, 21);
        } else {
            slider(switchX, middle, switchWidth, row.selected());
        }
    }

    private void file(OptionalPanel.Row row, RowText text, OptionalPanel.Hit hit) {
        int x = hit.x();
        int right = x + hit.width();
        int iconSize = compact ? 19 : 25;
        float middle = hit.y() + hit.height() / 2f;
        paintButton(hit, 6, null, null, null);
        icon(row.icon(), x + (compact ? 4 : 5), middle - iconSize / 2f, iconSize);
        int line = compact ? 16 : 20;
        drawLines(text.title, x + (compact ? 28 : 44), middle - (text.title.size() - 1) * line / 2f, line, ink);
        draw(layout(row.size(), font(smallSize, Font.PLAIN)), right - 5 - text.sizeWidth, middle, muted);
        rule(x, right, hit.y() + hit.height() - 1, tone(0x2D4354, theme.panel(), theme.border(), .34f));
    }

    private record Footer(int top, int summaryX, int summaryWidth, float summaryCenter,
                          OptionalPanel.Hit secondary, OptionalPanel.Hit next, Font buttonFont,
                          String label, Font labelFont, Font totalFont) {}

    private Footer footerLayout() {
        int pad = compact ? 11 : 26;
        int right = x + width - pad;
        int gap = compact ? 6 : 11;
        int buttonHeight = compact ? (shortWindow ? 33 : 39) : 47;
        int footerHeight = compact ? (shortWindow ? 49 : 59) : (view.required() ? 88 : 90);
        int top = y + height - footerHeight;
        float buttonCenter = top + footerHeight / 2f - (compact ? 1 : 3);
        Font buttonFont = font(compact ? 13 : 16, Font.BOLD);
        String secondary = view.required() ? "back" : "cancel";
        int nextWidth = view.required() ? 0 : buttonWidth("next", buttonFont, compact ? 0 : 140);
        int secondWidth = buttonWidth(secondary, buttonFont, 0);
        int secondX = right - nextWidth - (nextWidth == 0 ? 0 : gap) - secondWidth;
        int buttonY = Math.round(buttonCenter - buttonHeight / 2f);
        var secondaryHit = new OptionalPanel.Hit(secondary, secondX, buttonY, secondWidth, buttonHeight);
        var nextHit = new OptionalPanel.Hit("next", right - nextWidth, buttonY, nextWidth, buttonHeight);

        int summaryX = x + pad;
        int summaryWidth = secondX - summaryX - gap;
        float summaryCenter = buttonCenter;
        String label = view.required() ? "" : view.text("files");
        Font labelFont = font(shortWindow ? 11 : smallSize, Font.PLAIN);
        Font totalFont = font(compact ? 15 : 21, Font.BOLD);
        if (compact && nextWidth != 0
                && Math.max(advance(label, labelFont), advance(view.text("total"), totalFont)) > summaryWidth) {
            top -= 34;
            summaryWidth = right - summaryX;
            summaryCenter = top + 17.5f;
        }
        return new Footer(top, summaryX, summaryWidth, summaryCenter, secondaryHit, nextHit, buttonFont,
                label, labelFont, totalFont);
    }

    private void paintFooter(Footer footer) {
        int top = footer.top();
        fill(new Rectangle(x, top, width, y + height - top), tone(0x0B1D2D, theme.panel(), 0xFF000000, .09f));
        rule(x, x + width, top, tone(0x344D60, theme.panel(), theme.border(), .38f));
        footerAction(footer.secondary(), footer.buttonFont(), false);
        footerAction(footer.next(), footer.buttonFont(), true);
        int summaryX = footer.summaryX();
        int summaryWidth = footer.summaryWidth();
        float center = footer.summaryCenter();
        if (!footer.label().isEmpty()) oneLine(footer.label(), footer.labelFont(), summaryX,
                center - (compact ? 10 : 14), summaryWidth, muted);
        oneLine(view.text("total"), footer.totalFont(), summaryX,
                center + (footer.label().isEmpty() ? 0 : compact ? 8 : 12), summaryWidth, ink);
    }

    private int buttonWidth(String id, Font font, int minimum) {
        String text = view.text(id);
        return text.isEmpty() ? 0 : Math.max(minimum, (int) Math.ceil(advance(text, font))
                + (compact ? (shortWindow ? 22 : 26) : 46));
    }

    private void outlineAction(OptionalPanel.Hit hit, String text, Font font) {
        hits.add(hit);
        paintButton(hit, 10, null, hover, tone(0x344D60, theme.panel(), theme.border(), .38f));
        centered(text, font, hit, tone(0xB4CEDE, theme.muted(), theme.text(), .13f));
    }

    private void footerAction(OptionalPanel.Hit hit, Font font, boolean primary) {
        if (hit.width() == 0) return;
        hits.add(hit);
        Color bg = primary ? accent : new Color(theme.button(), true);
        Color over = primary ? tone(0x99FFE5, theme.mint(), theme.text(), .25f) : hover;
        Color border = primary ? accent : tone(0x466378, theme.button(), theme.border(), .55f);
        paintButton(hit, 25, bg, over, border);
        centered(view.text(hit.id()), font, hit, primary ? new Color(theme.primaryText(), true) : ink);
    }

    private void paintButton(OptionalPanel.Hit hit, float radius, Color color, Color over, Color outline) {
        var shape = rounded(hit.x() + .5f, hit.y() + .5f, hit.width() - 1, hit.height() - 1, radius);
        Color fill = over != null && hit.id().equals(view.hover()) ? over : color;
        if (fill != null) fill(shape, fill);
        if (outline != null) stroke(shape, outline, 1f);
        if (hit.id().equals(view.focus())) stroke(rounded(hit.x() + 2, hit.y() + 2,
                hit.width() - 4, hit.height() - 4, radius - 1), FOCUS, 2f);
    }

    private void centered(String text, Font font, OptionalPanel.Hit hit, Color color) {
        var layout = layout(text, font);
        draw(layout, hit.x() + (hit.width() - advance(layout)) / 2f, hit.y() + hit.height() / 2f, color);
    }

    private void shadow() {
        if (!compact) {
            for (int spread = 32; spread >= 4; spread -= 4) {
                fill(rounded(x - spread, y + 12 - spread, width + spread * 2, height + spread * 2, radius + spread),
                        new Color(1, 15, 32, (36 - spread) / 2));
            }
        }
        fill(rounded(x, y + (compact ? 2 : 4), width, height, radius), new Color(8, 21, 39, 235));
    }

    private void slider(float x, float middle, int w, boolean on) {
        int h = compact ? 19 : 23;
        int d = h - 6;
        float y = middle - h / 2f;
        fill(rounded(x, y, w, h, h / 2f), on ? accent
                : tone(0x314D62, theme.button(), theme.border(), .36f));
        fill(new Ellipse2D.Float(x + (on ? w - d - 3 : 3), y + 3, d, d),
                on ? tone(0x063A3C, theme.primaryText(), theme.panel(), .07f)
                        : tone(0xC1D3DF, theme.muted(), theme.text(), .32f));
    }

    private void cube(float x, float y, float size) {
        var transform = g.getTransform();
        g.translate(x, y);
        g.scale(size / 18f, size / 18f);
        fill(polygon(1, 6, 9, 10, 9, 17, 1, 13), new Color(0x34BDA6));
        fill(polygon(9, 10, 17, 6, 17, 13, 9, 17), new Color(0x238281));
        fill(polygon(1, 6, 9, 2, 17, 6, 9, 10), new Color(0xB0FFEF));
        fill(polygon(1, 6, 9, 10, 9, 11.6f, 1, 7.5f), new Color(0x75E6C9));
        fill(polygon(6.7f, 5.6f, 9, 4.4f, 11.3f, 5.6f, 9, 6.8f), new Color(0x093642));
        g.setTransform(transform);
    }

    private void lock(float x, float y, float size) {
        var transform = g.getTransform();
        g.translate(x, y);
        g.scale(size / 18f, size / 18f);
        Path2D shackle = new Path2D.Float();
        shackle.moveTo(5.8, 9);
        shackle.lineTo(5.8, 6);
        shackle.curveTo(5.8, 1.4, 12.2, 1.4, 12.2, 6);
        shackle.lineTo(12.2, 9);
        stroke(shackle, tone(0xC8DEEC, theme.muted(), theme.text(), .38f), 1.8f);
        fill(rounded(3, 8, 12, 8, 1.2f), tone(0x77A1BB, theme.border(), theme.text(), .25f));
        rule(4.4f, 13.6f, 9, tone(0xA9C8DC, theme.muted(), theme.text(), .04f));
        var hole = tone(0x112D43, theme.panel(), theme.text(), .05f);
        fill(new Ellipse2D.Float(7.9f, 10.2f, 2.2f, 2.2f), hole);
        fill(rounded(8.4f, 11.3f, 1.2f, 2.8f, .4f), hole);
        g.setTransform(transform);
    }

    private void mapMark(float x, float y) {
        Path2D map = polygon(x - 7, y - 4, x - 2.3f, y - 6, x + 2.3f, y - 4, x + 7, y - 6,
                x + 7, y + 4, x + 2.3f, y + 6, x - 2.3f, y + 4, x - 7, y + 6);
        stroke(map, muted, 1.3f);
        stroke(new Line2D.Float(x - 2.3f, y - 6, x - 2.3f, y + 4), muted, 1.1f);
        stroke(new Line2D.Float(x + 2.3f, y - 4, x + 2.3f, y + 6), muted, 1.1f);
    }

    private void chevron(float x, float y) {
        Path2D path = new Path2D.Float();
        path.moveTo(x - 1.3f, y - 3.2f);
        path.lineTo(x + 1.8f, y);
        path.lineTo(x - 1.3f, y + 3.2f);
        stroke(path, accent, 2);
    }

    private void dependencyArrow(float x, float y, Color color) {
        float width = compact ? 8 : 10;
        Path2D path = new Path2D.Float();
        path.moveTo(x + 1, y - 4);
        path.lineTo(x + 1, y + 3);
        path.lineTo(x + width, y + 3);
        path.lineTo(x + width - 2, y + 1);
        path.moveTo(x + width, y + 3);
        path.lineTo(x + width - 2, y + 5);
        stroke(path, color, 1);
    }

    private void icon(BufferedImage image, float x, float y, int side) {
        if (image == null) return;
        float scale = Math.min(side / (float) image.getWidth(), side / (float) image.getHeight());
        int width = Math.round(image.getWidth() * scale);
        int height = Math.round(image.getHeight() * scale);
        g.drawImage(image, Math.round(x + (side - width) / 2f), Math.round(y + (side - height) / 2f),
                width, height, null);
    }

    private void oneLine(String text, Font font, float x, float middle, float width, Color color) {
        draw(fit(text, font, width), x, middle, color);
    }

    private void drawLines(List<TextLayout> lines, float x, float middle, int step, Color color) {
        for (var line : lines) {
            draw(line, x, middle, color);
            middle += step;
        }
    }

    private void draw(TextLayout text, float x, float middle, Color color) {
        if (text == null) return;
        g.setColor(color);
        text.draw(g, x, middle + (text.getAscent() - text.getDescent()) / 2f);
    }

    private float advance(String text, Font font) {
        return advance(layout(text, font));
    }

    private static float advance(TextLayout text) {
        return text == null ? 0 : text.getAdvance();
    }

    private TextLayout layout(String text, Font font) {
        if (text.isEmpty()) return null;
        return new TextLayout(text, glyphFont(font, text), g.getFontRenderContext());
    }

    private TextLayout fit(String text, Font font, float width) {
        var line = layout(text, font);
        if (advance(line) <= width) return line;
        var ellipsis = layout("…", font);
        if (width < ellipsis.getAdvance()) return null;
        int end = text.length();
        while (end > 0) {
            end = text.offsetByCodePoints(end, -1);
            var fitted = layout(text.substring(0, end).stripTrailing() + '…', font);
            if (fitted.getAdvance() <= width) return fitted;
        }
        return ellipsis;
    }

    private List<TextLayout> wrap(String text, Font font, float width) {
        if (text.isEmpty()) return List.of();
        var line = layout(text, font);
        if (advance(line) <= width) return List.of(line);
        var attributed = new AttributedString(text);
        attributed.addAttribute(TextAttribute.FONT, glyphFont(font, text));
        var measurer = new LineBreakMeasurer(attributed.getIterator(), g.getFontRenderContext());
        var lines = new ArrayList<TextLayout>();
        while (measurer.getPosition() < text.length()) lines.add(measurer.nextLayout(Math.max(1, width)));
        return lines;
    }

    private Font font(float size, int style) {
        return baseFont.deriveFont(style, size);
    }

    private static Font glyphFont(Font base, String text) {
        return base.canDisplayUpTo(text) == -1 ? base
                : new Font(Font.SANS_SERIF, base.getStyle(), base.getSize()).deriveFont(base.getSize2D());
    }

    private static Font systemFont() {
        var available = Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames());
        for (String family : List.of("SF Pro Text", "SF Pro", "Helvetica Neue", ".AppleSystemUIFont",
                "Segoe UI", "Golos Text")) {
            if (available.contains(family)) return new Font(family, Font.PLAIN, 16);
        }
        return new Font(Font.SANS_SERIF, Font.PLAIN, 16);
    }

    private Color tone(int css, int first, int second, float weight) {
        if (reference) return new Color(css);
        Color a = new Color(first, true);
        Color b = new Color(second, true);
        return new Color(
                Math.round(a.getRed() * (1 - weight) + b.getRed() * weight),
                Math.round(a.getGreen() * (1 - weight) + b.getGreen() * weight),
                Math.round(a.getBlue() * (1 - weight) + b.getBlue() * weight));
    }

    private void fill(Shape shape, Color color) {
        g.setColor(color);
        g.fill(shape);
    }

    private void stroke(Shape shape, Color color, float width) {
        g.setColor(color);
        g.setStroke(new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(shape);
    }

    private void rule(float x, float right, float y, Color color) {
        stroke(new Line2D.Float(x + .5f, y + .5f, right - .5f, y + .5f), color, 1);
    }

    private static Shape rounded(float x, float y, float w, float h, float radius) {
        float diameter = 2 * Math.min(radius, Math.min(w, h) / 2f);
        return new RoundRectangle2D.Float(x, y, w, h, diameter, diameter);
    }

    private static Path2D polygon(float... xy) {
        var path = new Path2D.Float();
        path.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
        path.closePath();
        return path;
    }
}
