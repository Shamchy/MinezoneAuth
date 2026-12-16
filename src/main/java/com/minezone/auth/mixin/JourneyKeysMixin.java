package com.minezone.auth.mixin;

import com.minezone.auth.client.MapPresentation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import journeymap.client.event.handlers.KeybindingHandler;

@Pseudo
@Mixin(targets = "journeymap.client.event.handlers.KeybindingHandler", remap = false)
abstract class JourneyKeysMixin {
    @Inject(method = "consume()Z", at = @At("HEAD"), cancellable = true, require = 0)
    private void minezoneauth$ignoreShortcuts(CallbackInfoReturnable<Boolean> ci) {
        if (MapPresentation.current() != MapPresentation.XAERO) return;
        // Discard only JourneyMap's clicks so none fire when it becomes active again.
        for (var binding : ((KeybindingHandler) (Object) this).getKeyBindings().values()) {
            var key = binding.getKeyBinding();
            if (key != null) while (key.consumeClick()) { }
        }
        ci.setReturnValue(false);
    }

    @Inject(method = "consume(Ljava/lang/Class;III)Z", at = @At("HEAD"), cancellable = true, require = 0)
    private void minezoneauth$ignoreScreenShortcuts(CallbackInfoReturnable<Boolean> ci) {
        if (MapPresentation.current() == MapPresentation.XAERO) ci.setReturnValue(false);
    }
}
