package com.minezone.auth.mixin;

import com.minezone.auth.AuthEvents;
import com.minezone.auth.early.UpdateHost;
import com.minezone.auth.early.LoginOffer;
import com.minezone.auth.early.SyncReport;
import com.mojang.authlib.GameProfile;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.login.*;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.concurrent.ThreadLocalRandom;

@Mixin(ServerLoginPacketListenerImpl.class)
abstract class LoginServerMixin {
    @Shadow @Final Connection connection;
    @Unique private int minezone$id;
    @Unique private boolean minezone$optionalPending;
    @Unique private GameProfile minezone$profile;
    @Unique private LoginOffer minezone$index;
    @Unique private volatile boolean minezone$waiting;
    @Unique private boolean minezone$sent;

    @Inject(method="verifyLoginAndFinishConnectionSetup", at=@At("HEAD"), cancellable=true)
    private void minezone$wait(GameProfile profile, CallbackInfo ci) {
        if (minezone$waiting) ci.cancel();
    }

    // Only offer the index after PlayerList.canPlayerLogin has accepted the profile.
    @Inject(method="verifyLoginAndFinishConnectionSetup", cancellable=true,
            at=@At(value="INVOKE",target="Lnet/minecraft/server/MinecraftServer;getCompressionThreshold()I",ordinal=0))
    private void minezone$offer(GameProfile profile, CallbackInfo ci) {
        if (minezone$sent || connection.isMemoryConnection()) return;
        minezone$sent = true;
        var offers = UpdateHost.loginOffers(connection.getRemoteAddress(), profile.getId(), profile.getName());
        if (offers == null) return;
        // Reserve id + 1 for the standard query when a catalog is offered first.
        minezone$id = ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE - 1);
        minezone$profile = profile;
        minezone$index = offers.required();
        minezone$optionalPending = offers.optional() != null;
        minezone$waiting = true;
        if (minezone$optionalPending) {
            connection.send(new ClientboundCustomQueryPacket(minezone$id, offers.optional()));
        } else {
            connection.send(new ClientboundCustomQueryPacket(minezone$id, minezone$index));
        }
        ci.cancel();
    }

    @Inject(method="handleCustomQueryPacket", at=@At("HEAD"), cancellable=true)
    private void minezone$answer(ServerboundCustomQueryAnswerPacket packet, CallbackInfo ci) {
        if (minezone$waiting && packet.transactionId() == minezone$id) {
            ci.cancel();
            if (minezone$optionalPending) {
                // Minecraft decodes even a null answer as DiscardedQueryAnswerPayload.
                // Only the transaction ID matters here. Reports belong to the next query.
                minezone$optionalPending = false;
                connection.send(new ClientboundCustomQueryPacket(++minezone$id, minezone$index));
                return;
            }
            if (packet.payload() instanceof SyncReport report
                    && !UpdateHost.acceptReport(minezone$index, minezone$profile.getId(),
                            minezone$profile.getName(), report)) {
                // The client is leaving for the updater. Don't race it into configuration.
                minezone$index = null;
                return;
            }
            if (minezone$index != null) {
                if (packet.payload() == SyncReport.CLEAN) AuthEvents.markClean(connection);
                minezone$waiting = false;
            }
        }
    }
}
