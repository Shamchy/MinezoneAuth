package com.minezone.auth.client;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import xaero.common.XaeroMinimapSession;
import xaero.common.minimap.highlight.AbstractHighlighter;
import xaero.hud.minimap.info.render.compile.InfoDisplayCompiler;

public final class XaeroMinimapRegions extends AbstractHighlighter {
    public XaeroMinimapRegions() {
        super(false);
    }

    static void refresh() {
        var session = XaeroMinimapSession.getCurrentSession();
        if (session == null || session.getMinimapProcessor() == null) return;
        var handler = session.getMinimapProcessor().getMinimapWriter().getDimensionHighlightHandler();
        if (handler != null) handler.requestRefresh();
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
    public void addBlockHighlightTooltips(InfoDisplayCompiler compiler, ResourceKey<Level> dimension,
                                          int x, int z, int y) {
        // The fullscreen map labels regions. The minimap only draws the layer.
    }
}
