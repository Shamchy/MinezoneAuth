package com.minezone.auth.mixin;

import com.minezone.auth.early.LoginOffer;
import com.minezone.auth.early.OptionalOffer;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.login.ClientboundCustomQueryPacket;
import net.minecraft.network.protocol.login.custom.CustomQueryPayload;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientboundCustomQueryPacket.class)
abstract class QueryMixin {
    @Inject(method="readPayload", at=@At("HEAD"), cancellable=true)
    private static void minezone$decode(ResourceLocation id, FriendlyByteBuf buf,
                                        CallbackInfoReturnable<CustomQueryPayload> cir) {
        if (OptionalOffer.ID.equals(id)) cir.setReturnValue(OptionalOffer.read(buf));
        else if (LoginOffer.ID.equals(id)) cir.setReturnValue(LoginOffer.read(buf));
    }
}
