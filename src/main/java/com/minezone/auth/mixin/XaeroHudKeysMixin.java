package com.minezone.auth.mixin;

import com.minezone.auth.client.MapPresentation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import xaero.hud.controls.key.KeyMappingController;

@Pseudo
@Mixin(targets = "xaero.hud.controls.key.KeyMappingTickHandler", remap = false)
abstract class XaeroHudKeysMixin {
    @Inject(method = "getUpdatedPressedValue", at = @At("HEAD"), cancellable = true, require = 0)
    private void minezoneauth$ignoreShortcuts(KeyMappingController controller, CallbackInfoReturnable<Boolean> ci) {
        if (MapPresentation.current() != MapPresentation.JOURNEY) return;
        // Keep the normal release path. Never consume a shared vanilla key.
        if (controller.isXaeroKey()) while (controller.getKeyMapping().consumeClick()) { }
        ci.setReturnValue(false);
    }
}
