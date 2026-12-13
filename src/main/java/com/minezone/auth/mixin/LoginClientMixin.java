package com.minezone.auth.mixin;

import com.minezone.auth.client.PreflightScreen;
import com.minezone.auth.early.LoginOffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.*;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.login.ClientboundCustomQueryPacket;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientHandshakePacketListenerImpl.class)
abstract class LoginClientMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow @Final private ServerData serverData;
    @Shadow @Final private Screen parent;
    @Shadow @Final private Connection connection;
    @Unique private boolean minezone$received;

    @Inject(method="handleCustomQuery",at=@At("HEAD"),cancellable=true)
    private void minezone$check(ClientboundCustomQueryPacket packet, CallbackInfo ci) {
        if (!(packet.payload() instanceof LoginOffer offer) || serverData == null || minezone$received) return;
        minezone$received = true;
        ci.cancel();
        minecraft.execute(() -> PreflightScreen.receive(minecraft,parent,connection,serverData.ip,offer,packet.transactionId()));
    }
}
