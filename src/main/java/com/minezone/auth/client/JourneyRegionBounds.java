package com.minezone.auth.client;

import com.minezone.auth.JourneyMapRegions;
import com.minezone.auth.MinezoneAuth;
import net.minecraft.world.phys.AABB;

/** Current viewport of one JourneyMap renderer. No JourneyMap types in the fallback path. */
public interface JourneyRegionBounds {
    AABB minezoneauth$currentBounds();

    static AABB forOverlay(String modId, Object renderer, AABB snapshot) {
        if ((MinezoneAuth.MODID.equals(modId) || JourneyMapRegions.GROUP.equals(modId))
                && renderer instanceof JourneyRegionBounds view) {
            AABB current = view.minezoneauth$currentBounds();
            if (current != null) return current;
        }
        return snapshot;
    }
}
