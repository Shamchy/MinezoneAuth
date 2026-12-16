package com.minezone.auth.mixin;

import com.minezone.auth.client.UpdateSession;
import com.minezone.auth.early.LoginOffer;
import com.minezone.auth.early.OptionalOffer;
import net.minecraft.network.protocol.login.ServerboundCustomQueryAnswerPacket;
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
    @Unique private OptionalOffer minezone$optional;

    @Inject(method="handleCustomQuery",at=@At("HEAD"),cancellable=true)
    private void minezone$check(ClientboundCustomQueryPacket packet, CallbackInfo ci) {
        if (!minezone$received && packet.payload() instanceof OptionalOffer options) {
            minezone$optional = options;
            ci.cancel();
            connection.send(new ServerboundCustomQueryAnswerPacket(packet.transactionId(), null));
            return;
        }
        if (!(packet.payload() instanceof LoginOffer offer) || serverData == null || minezone$received) return;
        minezone$received = true;
        ci.cancel();
        minecraft.execute(() -> UpdateSession.receive(minecraft,parent,connection,serverData,offer,minezone$optional,packet.transactionId()));
    }
}
