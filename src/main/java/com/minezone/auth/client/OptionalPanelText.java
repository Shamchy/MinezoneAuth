package com.minezone.auth.client;

import java.io.IOException;
import java.text.NumberFormat;
import java.util.HashMap;
import java.util.IllegalFormatException;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.locale.Language;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

/** Screen-local translation. Changing RU/EN never reloads resource packs or writes options. */
final class OptionalPanelText {
    private static final String PREFIX = "minezoneauth.extras.";
    final boolean russian;
    private final Map<String, String> strings = new HashMap<>();
    private final NumberFormat mb;

    OptionalPanelText(ResourceManager resources, boolean russian) {
        this.russian = russian;
        String locale = russian ? "ru_ru" : "en_us";
        mb = NumberFormat.getNumberInstance(russian ? Locale.forLanguageTag("ru-RU") : Locale.US);
        mb.setMinimumFractionDigits(1);
        mb.setMaximumFractionDigits(1);
        var path = ResourceLocation.fromNamespaceAndPath("minezoneauth", "lang/" + locale + ".json");
        for (var resource : resources.getResourceStack(path)) {
            try (var stream = resource.open()) {
                Language.loadFromJson(stream, strings::put);
            } catch (IOException | com.google.gson.JsonParseException ignored) {
                // Leave the built-in translations available if an override cannot be read.
            }
        }
    }

    String get(String key, Object... args) {
        String pattern = strings.get(PREFIX + key);
        if (pattern != null) {
            try {
                return args.length == 0 ? pattern : pattern.formatted(args);
            } catch (IllegalFormatException ignored) {
                // Use the game's normal translation fallback for a malformed resource-pack entry.
            }
        }
        return I18n.get(PREFIX + key, args);
    }

    String description(String id, String fallback) {
        return strings.getOrDefault(PREFIX + "description." + id, fallback);
    }

    String size(long bytes) {
        if (bytes < 1024 && bytes > 0) return get("bytes", bytes);
        if (bytes < 1048576) return get("panel.kb", Math.round(bytes / 1024d));
        return get("panel.mb", mb.format(bytes / 1048576d));
    }

    String required(int count) {
        return get("panel.group", count) + " " + get("panel." + plural(count, russian));
    }

    static String plural(int count, boolean russian) {
        if (!russian) return count == 1 ? "one" : "many";
        if (count % 100 >= 11 && count % 100 <= 14) return "many";
        return switch (count % 10) {
            case 1 -> "one";
            case 2, 3, 4 -> "few";
            default -> "many";
        };
    }
}
