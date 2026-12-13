package com.minezone.auth.mixin;

import com.minezone.auth.early.SyncReport;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.login.ServerboundCustomQueryAnswerPacket;
import net.minecraft.network.protocol.login.custom.CustomQueryAnswerPayload;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerboundCustomQueryAnswerPacket.class)
abstract class SyncReportMixin {
    @Inject(method = "readPayload", at = @At("HEAD"), cancellable = true)
    private static void minezone$readSyncReport(int transaction, FriendlyByteBuf buf,
            CallbackInfoReturnable<CustomQueryAnswerPayload> ci) {
        SyncReport report = SyncReport.tryRead(buf);
        if (report != null) ci.setReturnValue(report);
    }
}
