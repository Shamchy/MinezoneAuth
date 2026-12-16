package com.minezone.auth.mixin;

import com.minezone.auth.client.MapPresentation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "xaero.hud.minimap.waypoint.render.world.WaypointWorldRenderer", remap = false)
abstract class XaeroWaypointsMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true, require = 0)
    private void minezoneauth$filter(CallbackInfoReturnable<Boolean> ci) {
        if (MapPresentation.current() == MapPresentation.JOURNEY) ci.setReturnValue(false);
    }
}
