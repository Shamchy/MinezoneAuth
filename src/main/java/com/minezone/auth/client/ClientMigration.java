package com.minezone.auth.client;

import com.minezone.auth.MinezoneAuth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.loading.FMLPaths;

@EventBusSubscriber(modid = MinezoneAuth.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class ClientMigration {
    private ClientMigration() {}

    @SubscribeEvent
    public static void onSetup(FMLClientSetupEvent event) {
        LegacyScripts.clean(FMLPaths.GAMEDIR.get(),
                name -> MinezoneAuth.LOGGER.info("Minezone: removed legacy script {}", name),
                name -> MinezoneAuth.LOGGER.warn("Minezone: cannot clean {}, will retry next launch", name));
    }
}
