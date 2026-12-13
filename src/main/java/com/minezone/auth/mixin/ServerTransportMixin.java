package com.minezone.auth.mixin;

import com.minezone.auth.early.UpdateHost;
import io.netty.channel.ChannelPipeline;
import net.minecraft.network.*;
import net.minecraft.network.protocol.PacketFlow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
abstract class ServerTransportMixin {
    @Inject(method="configureSerialization", at=@At("TAIL"))
    private static void minezone$install(ChannelPipeline pipeline, PacketFlow flow, boolean local,
                                        BandwidthDebugMonitor monitor, CallbackInfo ci) {
        if (!local && flow == PacketFlow.SERVERBOUND) UpdateHost.attach(pipeline);
    }
}
