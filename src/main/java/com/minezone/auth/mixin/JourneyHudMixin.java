package com.minezone.auth.mixin;

import com.minezone.auth.client.MapPresentation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "journeymap.client.event.NeoForgeHudOverlayEvents", remap = false)
abstract class JourneyHudMixin {
    // Skip JourneyMap's paired pre/post handlers together, including the effects icon override.
    @Inject(method = {"preOverlayHighest", "preOverlayLowest", "preLayerHighest", "preLayerNormal",
            "preLayerLowest", "postLayerLowest", "postGuiOverlay", "onRenderOverlayDebug"},
            at = @At("HEAD"), cancellable = true, require = 0)
    private void minezoneauth$filter(CallbackInfo ci) {
        if (MapPresentation.current() == MapPresentation.XAERO) ci.cancel();
    }
}
