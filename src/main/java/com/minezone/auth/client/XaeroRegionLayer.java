package com.minezone.auth.client;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;

/** Publishes an entire region list at once to Xaero's render and map worker threads. */
final class XaeroRegionLayer {
    private static final Snapshot EMPTY = new Snapshot(0, List.of());
    static final XaeroRegionLayer INSTANCE = new XaeroRegionLayer();

    private volatile Snapshot current = EMPTY;

    void replace(List<Polygon> polygons) {
        current = new Snapshot(current.revision + 1, List.copyOf(polygons));
    }

    Snapshot forDimension(ResourceKey<Level> dimension) {
        // RegionList has no dimension field. Match the existing JourneyMap overlay.
        return Level.OVERWORLD.equals(dimension) ? current : EMPTY;
    }

    static final class Snapshot {
        private static final int[] NO_COLORS = new int[0];
        private static final int MAX_CACHED_CHUNKS = 1024;

        private final int revision;
        private final List<Polygon> polygons;
        private final SequencedMap<Long, int[]> chunks = new LinkedHashMap<>(16, 0.75f, true);

        private Snapshot(int revision, List<Polygon> polygons) {
            this.revision = revision;
            this.polygons = polygons;
        }

        int regionHash(int regionX, int regionZ) {
            return regionHasHighlights(regionX, regionZ) ? revision : 0;
        }

        boolean regionHasHighlights(int regionX, int regionZ) {
            return overlaps(regionX << 9, regionZ << 9, 512);
        }

        // Xaero treats returned color buffers as read-only and uses z * 16 + x.
        synchronized int[] colors(int chunkX, int chunkZ) {
            int x = chunkX << 4;
            int z = chunkZ << 4;
            if (!overlaps(x, z, 16)) return null;
            long key = ((long) chunkX << 32) | (chunkZ & 0xffffffffL);
            int[] colors = chunks.computeIfAbsent(key, ignored -> rasterize(x, z));
            if (chunks.size() > MAX_CACHED_CHUNKS) chunks.pollFirstEntry();
            return colors == NO_COLORS ? null : colors;
        }

        String regionName(int x, int z) {
            Polygon region = at(x, z);
            return region == null ? null : region.name;
        }

        private boolean overlaps(int x, int z, int size) {
            for (Polygon region : polygons) {
                if (region.minX < x + size && region.maxX > x
                        && region.minZ < z + size && region.maxZ > z) return true;
            }
            return false;
        }

        private int[] rasterize(int x, int z) {
            int[] colors = null;
            for (int dz = 0; dz < 16; dz++) {
                for (int dx = 0; dx < 16; dx++) {
                    int blockX = x + dx;
                    int blockZ = z + dz;
                    Polygon region = at(blockX, blockZ);
                    if (region == null) continue;
                    boolean edge = at(blockX - 1, blockZ) != region || at(blockX + 1, blockZ) != region
                            || at(blockX, blockZ - 1) != region || at(blockX, blockZ + 1) != region;
                    if (colors == null) colors = new int[256];
                    colors[dz * 16 + dx] = region.bgrHighBytes | (edge ? 210 : 89);
                }
            }
            return colors == null ? NO_COLORS : colors;
        }

        private Polygon at(int x, int z) {
            for (Polygon region : polygons) {
                if (region.contains(x + 0.5, z + 0.5)) return region;
            }
            return null;
        }
    }

    static final class Polygon {
        private final String name;
        private final int bgrHighBytes;
        private final List<Integer> points;
        private final int minX, minZ, maxX, maxZ;

        Polygon(String name, int color, List<Integer> points) {
            this.name = name;
            // Convert 0xAARRGGBB to Xaero Minimap and World Map's 0xBBGGRRAA.
            // Rasterization supplies its own opacity in the low byte.
            this.bgrHighBytes = Integer.reverseBytes(color) & 0xffffff00;
            this.points = List.copyOf(points);
            int lowX = points.getFirst(), highX = lowX;
            int lowZ = points.get(1), highZ = lowZ;
            for (int i = 2; i < points.size(); i += 2) {
                int x = points.get(i), z = points.get(i + 1);
                lowX = Math.min(lowX, x);
                lowZ = Math.min(lowZ, z);
                highX = Math.max(highX, x);
                highZ = Math.max(highZ, z);
            }
            minX = lowX;
            minZ = lowZ;
            maxX = highX;
            maxZ = highZ;
        }

        private boolean contains(double x, double z) {
            if (x < minX || x >= maxX || z < minZ || z >= maxZ) return false;
            boolean inside = false;
            for (int i = 0, j = points.size() - 2; i < points.size(); j = i, i += 2) {
                double xi = points.get(i), zi = points.get(i + 1);
                double xj = points.get(j), zj = points.get(j + 1);
                if ((zi > z) != (zj > z) && x < (xj - xi) * (z - zi) / (zj - zi) + xi) {
                    inside = !inside;
                }
            }
            return inside;
        }
    }
}
