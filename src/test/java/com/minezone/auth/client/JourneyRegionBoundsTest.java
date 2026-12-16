package com.minezone.auth.client;

import net.minecraft.world.phys.AABB;
import org.junit.Test;

import static org.junit.Assert.*;

public class JourneyRegionBoundsTest {
    private final AABB origin = new AABB(766, 63, 606, 1056, 448, 896);
    private final AABB destination = new AABB(-2371, 63, -320, -2081, 448, -30);

    @Test
    public void returningFromXaeroUsesCurrentRendererForBothMineZoneLayers() {
        JourneyRegionBounds first = () -> origin;
        JourneyRegionBounds second = () -> destination;
        for (String id : new String[]{"minezoneauth", "minezone_regions"}) {
            assertSame(destination, JourneyRegionBounds.forOverlay(id, second, origin));
            assertSame(origin, JourneyRegionBounds.forOverlay(id, first, destination));
        }
    }

    @Test
    public void preservesThirdPartyAndUninitializedViews() {
        JourneyRegionBounds moved = () -> destination;
        JourneyRegionBounds empty = () -> null;
        assertSame(origin, JourneyRegionBounds.forOverlay("other", moved, origin));
        assertSame(origin, JourneyRegionBounds.forOverlay("minezoneauth", empty, origin));
        assertSame(origin, JourneyRegionBounds.forOverlay("minezoneauth", new Object(), origin));
        assertNull(JourneyRegionBounds.forOverlay("minezoneauth", empty, null));
    }
}
