package com.minezone.auth.mixin;

import com.minezone.auth.client.MapPresentation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "xaero.hud.minimap.module.MinimapRenderer", remap = false)
abstract class XaeroHudMixin {
    @Inject(method = "render(Lxaero/hud/minimap/module/MinimapSession;"
            + "Lxaero/hud/render/module/ModuleRenderContext;Lnet/minecraft/client/gui/GuiGraphics;F)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void minezoneauth$filter(CallbackInfo ci) {
        if (MapPresentation.current() == MapPresentation.JOURNEY) ci.cancel();
    }
}
