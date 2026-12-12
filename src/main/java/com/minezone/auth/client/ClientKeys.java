package com.minezone.auth.client;

import com.minezone.auth.MinezoneAuth;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import org.lwjgl.glfw.GLFW;

/**
 * Клиентские клавиши мода. PACIFY — переключатель «мирного режима» мобов
 * (по умолчанию N, меняется в Настройки → Управление → Клавиши → Minezone).
 */
@EventBusSubscriber(modid = MinezoneAuth.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class ClientKeys {
    public static final String CATEGORY = "key.categories.minezoneauth";

    public static final KeyMapping PACIFY = new KeyMapping(
            "key.minezoneauth.pacify",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_N,
            CATEGORY);

    public static final KeyMapping UPDATE = new KeyMapping(
            "key.minezoneauth.updates",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_U,
            CATEGORY);

    public static final KeyMapping REGIONS = new KeyMapping(
            "key.minezoneauth.regions",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_B,
            CATEGORY);

    private ClientKeys() {
    }

    @SubscribeEvent
    public static void register(RegisterKeyMappingsEvent e) {
        e.register(PACIFY);
        e.register(UPDATE);
        e.register(REGIONS);
    }
}
