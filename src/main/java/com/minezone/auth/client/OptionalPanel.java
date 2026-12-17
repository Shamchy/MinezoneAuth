package com.minezone.auth.client;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;

/** The painter and input handler share a single coordinate system, in logical GUI pixels. */
final class OptionalPanel {
    private OptionalPanel() {}

    record View(int width, int height, boolean required, Map<String, String> labels, List<Row> rows,
                int scroll, String hover, String focus, Theme theme) {
        String text(String key) { return labels.getOrDefault(key, ""); }
    }

    record Row(String id, String title, String description, String size, String dependency, BufferedImage icon,
               BufferedImage dependencyIcon, boolean selected, boolean locked, boolean unavailable) {}

    record Theme(int text, int muted, int mint, int panel, int raised, int border, int button, int primaryText) {
        static final Theme DEFAULT = new Theme(0xfff1f9ff, 0xffacc6d6, 0xff6df1cf, 0xf70d1f2f,
                0xff1b354b, 0xff7191a2, 0xff19374d, 0xff063734);
    }

    record Hit(String id, int x, int y, int width, int height) {
        boolean contains(int mx, int my) {
            return mx >= x && mx < x + width && my >= y && my < y + height;
        }

        boolean row() { return id.startsWith("mod:") || id.startsWith("file:"); }
    }

    record Layout(List<Hit> hits, int listX, int listY, int listWidth, int listHeight,
                  int extent, int scroll, int thumbY, int thumbHeight) {
        Layout { hits = List.copyOf(hits); }

        int limit() { return Math.max(0, extent - listHeight); }

        boolean inList(int x, int y) {
            return x >= listX && x < listX + listWidth && y >= listY && y < listY + listHeight;
        }

        boolean onTrack(int x, int y) {
            return thumbHeight > 0 && y >= listY && y < listY + listHeight
                    && x >= listX + listWidth - 2 && x < listX + listWidth + 7;
        }

        String target(int x, int y) {
            if (onTrack(x, y)) return "";
            for (Hit hit : hits) {
                if ((!hit.row() || inList(x, y)) && hit.contains(x, y)) return hit.id();
            }
            return "";
        }

        Hit move(String focus, int step) {
            int n = hits.size();
            if (n == 0) return null;
            for (int i = 0; i < n; i++) {
                if (hits.get(i).id().equals(focus)) return hits.get(Math.floorMod(i + step, n));
            }
            return hits.get(step < 0 ? n - 1 : 0);
        }

        int reveal(Hit hit) {
            if (!hit.row()) return scroll;
            int delta = hit.y - listY;
            if (delta >= 0) delta = Math.max(0, delta + Math.min(hit.height, listHeight) - listHeight);
            return Math.clamp(scroll + delta, 0, limit());
        }

        int dragged(int y, int grab) {
            int travel = listHeight - thumbHeight;
            if (travel <= 0) return scroll;
            return (int) Math.round((double) Math.clamp(y - listY - grab, 0, travel) * limit() / travel);
        }
    }
}
