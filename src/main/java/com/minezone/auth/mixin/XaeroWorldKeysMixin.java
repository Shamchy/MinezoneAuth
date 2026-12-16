package com.minezone.auth.mixin;

import com.minezone.auth.client.MapPresentation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "xaero.map.controls.ControlsHandler", remap = false)
abstract class XaeroWorldKeysMixin {
    @Inject(method = "keyDown", at = @At("HEAD"), cancellable = true, require = 0)
    private void minezoneauth$filter(CallbackInfo ci) {
        if (MapPresentation.current() == MapPresentation.JOURNEY) ci.cancel();
    }
}
