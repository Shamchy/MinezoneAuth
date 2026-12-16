package com.minezone.auth.client;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import xaero.map.WorldMapSession;
import xaero.map.highlight.AbstractHighlighter;

import java.util.List;

public final class XaeroWorldMapRegions extends AbstractHighlighter {
    public XaeroWorldMapRegions() {
        super(false);
    }

    static void refresh() {
        var session = WorldMapSession.getCurrentSession();
        if (session == null || session.getMapProcessor() == null) return;
        var world = session.getMapProcessor().getMapWorld();
        if (world != null) world.clearAllCachedHighlightHashes();
    }

    @Override
    public int calculateRegionHash(ResourceKey<Level> dimension, int x, int z) {
        return XaeroRegionLayer.INSTANCE.forDimension(dimension).regionHash(x, z);
    }

    @Override
    public boolean regionHasHighlights(ResourceKey<Level> dimension, int x, int z) {
        return XaeroRegionLayer.INSTANCE.forDimension(dimension).regionHasHighlights(x, z);
    }

    @Override
    public boolean chunkIsHighlit(ResourceKey<Level> dimension, int x, int z) {
        return getChunkHighlitColor(dimension, x, z) != null;
    }

    @Override
    public int[] getChunkHighlitColor(ResourceKey<Level> dimension, int x, int z) {
        return XaeroRegionLayer.INSTANCE.forDimension(dimension).colors(x, z);
    }

    @Override
    public Component getBlockHighlightSubtleTooltip(ResourceKey<Level> dimension, int x, int z) {
        String name = XaeroRegionLayer.INSTANCE.forDimension(dimension).regionName(x, z);
        return name == null ? null : Component.literal(name);
    }

    @Override
    public Component getBlockHighlightBluntTooltip(ResourceKey<Level> dimension, int x, int z) {
        return null;
    }

    @Override
    public void addMinimapBlockHighlightTooltips(List<Component> tooltips, ResourceKey<Level> dimension,
                                                int x, int z, int y) {
        // Minimap 26.6.0 has its own region highlighter.
    }
}
