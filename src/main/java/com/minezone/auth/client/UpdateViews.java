package com.minezone.auth.client;

import java.lang.reflect.Constructor;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/** The updater can install the UI Kit itself. Never require that mod to open an update offer. */
final class UpdateViews {
    record Model(Component title, Supplier<Component> status, DoubleSupplier progress,
                 List<Component> details, List<Component> labels, Runnable primary,
                 Runnable secondary, Runnable onTick, boolean locked,
                 Map<Integer, ResourceLocation> icons, int firstFile) {}

    private static final String TYPE = "ru.minezone.uikit.client.update.UpdateScreen";
    private static Constructor<? extends Screen> factory = lookup();

    private static Constructor<? extends Screen> lookup() {
        try {
            var type = Class.forName(TYPE, false, UpdateViews.class.getClassLoader()).asSubclass(Screen.class);
            try {
                return type.getConstructor(Component.class, Supplier.class, DoubleSupplier.class, List.class,
                        List.class, Runnable.class, Runnable.class, Runnable.class, boolean.class, Map.class, int.class, Map.class);
            } catch (NoSuchMethodException oldKit) {
                try {
                    return type.getConstructor(Component.class, Supplier.class, DoubleSupplier.class, List.class,
                            List.class, Runnable.class, Runnable.class, Runnable.class, boolean.class, Map.class, int.class);
                } catch (NoSuchMethodException preIconKit) {
                    return type.getConstructor(Component.class, Supplier.class, DoubleSupplier.class, List.class,
                            List.class, Runnable.class, Runnable.class, Runnable.class, boolean.class);
                }
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    static void open(Minecraft mc, Model model, Consumer<Screen> select) {
        open(mc, model, select, Map.of());
    }

    static void open(Minecraft mc, Model model, Consumer<Screen> select, Map<Integer, List<String>> metadata) {
        // A pre-icon kit has no way to draw the artwork or mark a translated notice as a non-file.
        // Keep using it for the remaining steps; Auth can render the file list independently.
        if (factory != null && (factory.getParameterCount() >= 11 || (model.icons().isEmpty() && model.firstFile() == 0))) {
            try {
                Object[] args = {model.title(), model.status(), model.progress(), model.details(), model.labels(),
                        model.primary(), model.secondary(), model.onTick(), model.locked(), model.icons(), model.firstFile(), metadata};
                Screen screen = factory.newInstance(java.util.Arrays.copyOf(args, factory.getParameterCount()));
                select.accept(screen);
                mc.setScreen(screen);
                return;
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                factory = null;
                System.getLogger(UpdateViews.class.getName()).log(System.Logger.Level.WARNING,
                        "Cannot open UI Kit update screen. Using the built-in recovery controls.");
            }
        }
        Screen recovery = new RecoveryScreen(model, metadata);
        select.accept(recovery);
        mc.setScreen(recovery);
    }

    private UpdateViews() {}
}
