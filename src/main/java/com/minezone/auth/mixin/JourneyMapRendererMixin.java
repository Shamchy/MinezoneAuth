package com.minezone.auth.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.minezone.auth.client.JourneyRegionBounds;
import journeymap.api.v2.client.display.Context;
import journeymap.api.v2.client.util.UIState;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "journeymap.client.render.map.MapRenderer", remap = false)
abstract class JourneyMapRendererMixin implements JourneyRegionBounds {
    @Unique private AABB minezoneauth$viewport;

    // 6.0.10 compares UIState without blockBounds. Remember the candidate even when
    // JourneyMap keeps the old state and correctly skips its display-change event.
    @ModifyExpressionValue(method = "updateUIState(Z)V",
            at = @At(value = "NEW", target = "journeymap/api/v2/client/util/UIState"), require = 0)
    private UIState minezoneauth$rememberViewport(UIState candidate) {
        minezoneauth$viewport = candidate.ui == Context.UI.Minimap ? candidate.blockBounds : null;
        return candidate;
    }

    @Override
    public AABB minezoneauth$currentBounds() {
        return minezoneauth$viewport;
    }
}
