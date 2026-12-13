package com.minezone.auth.client;

import java.lang.reflect.Constructor;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** The updater can install the UI Kit itself. Never require that mod to open an update offer. */
final class UpdateViews {
    record Model(Component title, Supplier<Component> status, DoubleSupplier progress,
                 List<Component> details, List<Component> labels, Runnable primary,
                 Runnable secondary, Runnable onTick, boolean locked) {}

    private static final String TYPE = "ru.minezone.uikit.client.update.UpdateScreen";
    private static Constructor<? extends Screen> factory = lookup();

    private static Constructor<? extends Screen> lookup() {
        try {
            return Class.forName(TYPE, false, UpdateViews.class.getClassLoader()).asSubclass(Screen.class)
                    .getConstructor(Component.class, Supplier.class, DoubleSupplier.class, List.class,
                            List.class, Runnable.class, Runnable.class, Runnable.class, boolean.class);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    static void open(Minecraft mc, Model model, Consumer<Screen> select) {
        if (factory != null) {
            try {
                Screen screen = factory.newInstance(model.title(),model.status(),model.progress(),
                        model.details(),model.labels(),model.primary(),model.secondary(),model.onTick(),model.locked());
                select.accept(screen);
                mc.setScreen(screen);
                return;
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                factory = null;
                System.getLogger(UpdateViews.class.getName()).log(System.Logger.Level.WARNING,
                        "Cannot open UI Kit update screen. Using the built-in recovery controls.");
            }
        }
        Screen recovery = new RecoveryScreen(model);
        select.accept(recovery);
        mc.setScreen(recovery);
    }

    private UpdateViews() {}
}
