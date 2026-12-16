package com.minezone.auth.client;

import net.minecraft.world.level.Level;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class XaeroRegionLayerTest {
    @Test
    public void encodesServerRegionColorsForBothXaeroMaps() {
        var layer = new XaeroRegionLayer();
        layer.replace(List.of(
                new XaeroRegionLayer.Polygon("West", -14374419, List.of(1, 1, 6, 1, 6, 6, 1, 6)),
                new XaeroRegionLayer.Polygon("East", -23152, List.of(9, 1, 15, 1, 15, 6, 9, 6))));

        int[] colors = layer.forDimension(Level.OVERWORLD).colors(0, 0);
        assertEquals(0xeda924d2, colors[16 + 1]);
        assertEquals(0xeda92459, colors[2 * 16 + 2]);
        assertEquals(0x90a5ffd2, colors[16 + 9]);
        assertEquals(0x90a5ff59, colors[2 * 16 + 10]);
    }

    @Test
    public void rasterizesConcavePolygonByBlockIncludingNegativeChunks() {
        var layer = new XaeroRegionLayer();
        layer.replace(List.of(new XaeroRegionLayer.Polygon("MineZone", 0xff336699,
                List.of(-3, -3, 6, -3, 6, 6, 3, 6, 3, 0, -3, 0))));

        var overworld = layer.forDimension(Level.OVERWORLD);
        assertEquals(0x996633d2, overworld.colors(-1, -1)[13 * 16 + 13]);
        assertEquals(0x99663359, overworld.colors(-1, -1)[14 * 16 + 14]);
        assertEquals(0, overworld.colors(0, 0)[2 * 16 + 1]);
        assertEquals("MineZone", overworld.regionName(4, 2));
        assertNull(overworld.regionName(1, 2));
        assertNull(overworld.colors(-1, 0));
    }

    @Test
    public void regionUpdatesReplaceCachedColorsAndRemovingAllClearsOverlays() {
        var layer = new XaeroRegionLayer();
        List<Integer> points = List.of(0, 0, 10, 0, 10, 10, 0, 10);
        layer.replace(List.of(new XaeroRegionLayer.Polygon("One", 0xff0000, points)));
        var before = layer.forDimension(Level.OVERWORLD);
        assertEquals(0x0000ffd2, before.colors(0, 0)[0]);
        int hashBefore = before.regionHash(0, 0);

        layer.replace(List.of(new XaeroRegionLayer.Polygon("Two", 0x00ff00, points)));
        var after = layer.forDimension(Level.OVERWORLD);
        assertNotEquals(hashBefore, after.regionHash(0, 0));
        assertEquals(0x00ff00d2, after.colors(0, 0)[0]);
        assertEquals("Two", after.regionName(1, 1));

        layer.replace(List.of());
        var empty = layer.forDimension(Level.OVERWORLD);
        assertFalse(empty.regionHasHighlights(0, 0));
        assertEquals(0, empty.regionHash(0, 0));
        assertNull(empty.colors(0, 0));
        assertNull(empty.regionName(1, 1));
    }

    @Test
    public void displaysTwoRegionsInOneChunkAndRemovesOnlyTheDeletedRegion() {
        var layer = new XaeroRegionLayer();
        var west = new XaeroRegionLayer.Polygon("West", 0xffaa00, List.of(1, 1, 6, 1, 6, 6, 1, 6));
        var east = new XaeroRegionLayer.Polygon("East", 0xaabbff, List.of(9, 1, 15, 1, 15, 6, 9, 6));
        layer.replace(List.of(west, east));

        var both = layer.forDimension(Level.OVERWORLD);
        assertEquals(0x00aaff59, both.colors(0, 0)[2 * 16 + 2]);
        assertEquals(0xffbbaa59, both.colors(0, 0)[2 * 16 + 10]);
        assertEquals("West", both.regionName(2, 2));
        assertEquals("East", both.regionName(10, 2));

        layer.replace(List.of(east));

        var remaining = layer.forDimension(Level.OVERWORLD);
        assertNotEquals(both.regionHash(0, 0), remaining.regionHash(0, 0));
        assertEquals(0, remaining.colors(0, 0)[2 * 16 + 2]);
        assertEquals(0xffbbaa59, remaining.colors(0, 0)[2 * 16 + 10]);
        assertNull(remaining.regionName(2, 2));
    }

    @Test
    public void dimensionSelectsOverworldWithoutLeakingIntoOtherMaps() {
        var layer = new XaeroRegionLayer();
        var points = new ArrayList<>(List.of(512, 512, 520, 512, 520, 520, 512, 520));
        layer.replace(List.of(new XaeroRegionLayer.Polygon("Remote", 0xffffff, points)));
        points.clear();

        assertTrue(layer.forDimension(Level.OVERWORLD).regionHasHighlights(1, 1));
        assertFalse(layer.forDimension(Level.OVERWORLD).regionHasHighlights(0, 0));
        assertFalse(layer.forDimension(Level.NETHER).regionHasHighlights(1, 1));
        assertNull(layer.forDimension(Level.END).colors(32, 32));
        assertNull(layer.forDimension(null).regionName(513, 513));
        assertEquals("Remote", layer.forDimension(Level.OVERWORLD).regionName(513, 513));
    }
}
