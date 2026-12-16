package com.minezone.auth.mixin;

import com.minezone.auth.MinezoneAuth;
import com.minezone.auth.client.XaeroWorldMapRegions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import xaero.map.highlight.HighlighterRegistry;

@Pseudo
@Mixin(targets = "xaero.map.highlight.HighlighterRegistry", remap = false)
abstract class XaeroWorldMapHighlightersMixin {
    @Inject(method = "end", at = @At("HEAD"), require = 0)
    private void minezoneauth$registerRegions(CallbackInfo ci) {
        try {
            ((HighlighterRegistry) (Object) this).register(new XaeroWorldMapRegions());
        } catch (LinkageError incompatible) {
            MinezoneAuth.LOGGER.warn("Could not register the MineZone region overlay in Xaero WorldMap", incompatible);
        }
    }
}
