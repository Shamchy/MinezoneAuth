package com.minezone.auth.client;

import java.util.Map;
import java.util.regex.Pattern;
import net.minecraft.resources.ResourceLocation;

/** Local artwork only. An offer can arrive before any of the listed mods are installed. */
final class ModIcons {
    private static final Map<String, String> ARTIFACTS = Map.of(
            "minezoneauth", "minezoneauth",
            "ui-kit", "minezone_ui_kit",
            "custom-tab-compiler", "customtabcompiler",
            "journeymap-waypoint-sync", "journeymap_waypoint_sync",
            "structurize-pack-sync", "structurizepacksync",
            "minezone-admin-panel", "minezone_admin_panel",
            "minezone-weather", "minezoneweather",
            "minezone-weatherfx", "minezoneweatherfx");

    private static final Pattern JAR = Pattern.compile(
            "([a-z_-]+?)(?:-\\d+\\.\\d+\\.\\d+(?:-prerelease\\.\\d+)?)?(-client|-all)?\\.jar");

    private ModIcons() {}

    static String displayName(String file) {
        var logo = logo(file);
        if (logo != null) return logo.title();
        var id = ownId(file);
        if (id == null) return file;
        return switch (id) {
            case "minezoneauth" -> "MineZone Auth";
            case "minezone_ui_kit" -> "MineZone UI Kit";
            case "customtabcompiler" -> "Custom Tab Compiler";
            case "journeymap_waypoint_sync" -> "JourneyMap Waypoint Sync";
            case "structurizepacksync" -> "Structurize Pack Sync";
            case "minezone_admin_panel" -> "MineZone Admin Panel";
            case "minezoneweather" -> "MineZone Weather";
            case "minezoneweatherfx" -> "MineZone WeatherFX";
            default -> file;
        };
    }

    // Only packaged art. Never resolve a server-supplied path, URL, or arbitrary JAR.
    record Logo(String id, String title, String file) {}
    private static final java.util.List<Logo> CATALOG = java.util.List.of(
            new Logo("controlling", "Controlling", "Controlling-neoforge-1.21.1-19.0.7.jar"),
            new Logo("moreoverlays", "More Overlays Updated", "moreoverlays-1.24.2-mc1.21.1-neoforge.jar"),
            new Logo("iris", "Iris", "iris-neoforge-1.8.14-beta.1+mc1.21.1.jar"),
            new Logo("appleskin", "AppleSkin", "appleskin-neoforge-mc1.21-3.0.9.jar"),
            new Logo("mousetweaks", "Mouse Tweaks", "MouseTweaks-neoforge-mc1.21-2.26.1.jar"),
            new Logo("sodium", "Sodium", "sodium-neoforge-0.8.13+mc1.21.1.jar"),
            new Logo("chat_heads", "Chat Heads", "chat_heads-0.15.7-neoforge-1.21.jar"),
            new Logo("lambdynlights", "LambDynamicLights", "lambdynamiclights-4.8.11+1.21.1.jar"),
            new Logo("tidypockets", "Tidy Pockets", "tidypockets-1.3.0-1.21.1-neoforge.jar"),
            new Logo("sound_physics_remastered", "Sound Physics Remastered", "sound-physics-remastered-neoforge-1.21.1-1.5.2.jar"),
            new Logo("searchables", "Searchables", "Searchables-neoforge-1.21.1-1.0.2.jar"),
            new Logo("create", "Create", "create-1.21.1-6.0.10.jar"),
            new Logo("farmersdelight", "Farmer's Delight", "FarmersDelight-1.21.1-1.3.4.jar"),
            new Logo("mekanism", "Mekanism", "Mekanism-1.21.1-10.7.19.85.jar"),
            new Logo("carryon", "Carry On", "carryon-neoforge-1.21.1-2.2.6.13.jar"),
            new Logo("travelersbackpack", "Traveler's Backpack", "travelersbackpack-neoforge-1.21.1-10.1.42.jar"),
            new Logo("voicechat", "Simple Voice Chat", "voicechat-neoforge-1.21.1-2.6.22.jar"),
            new Logo("supplementaries", "Supplementaries", "supplementaries-1.21.1-4.1.4-neoforge.jar"),
            new Logo("moonlight", "Moonlight Lib", "moonlight-1.21.1-3.9.2-neoforge.jar"),
            new Logo("architectury", "Architectury", "architectury-13.0.12-neoforge.jar"),
            new Logo("geckolib", "GeckoLib 4", "geckolib-neoforge-1.21.1-4.9.6.jar"));

    static Logo logo(String name) {
        for (var logo : CATALOG) if (logo.file().equalsIgnoreCase(name)) return logo;
        return null;
    }

    static ResourceLocation forFile(String name) {
        var known = logo(name);
        if (known != null) return forId(known.id());
        var id = ownId(name);
        return id == null ? null : forId(id);
    }

    private static String ownId(String name) {
        var match = JAR.matcher(name.toLowerCase(java.util.Locale.ROOT));
        if (!match.matches()) return null;
        String id = ARTIFACTS.get(match.group(1));
        if (id == null) return null;
        if ("-client".equals(match.group(2))) {
            if (!id.equals("minezoneweather")) return null;
            id = "minezoneweatherfx";
        }
        if ("-all".equals(match.group(2)) && !id.equals("minezoneauth")) return null;
        return id;
    }

    static ResourceLocation forId(String id) {
        for (var logo : CATALOG) if (logo.id().equals(id))
            return ResourceLocation.fromNamespaceAndPath("minezoneauth", "textures/gui/updates/catalog/" + id + ".png");
        if (!ARTIFACTS.containsValue(id)) return null;
        String file = id.equals("minezoneauth") ? "mod_icon" : "updates/" + id;
        return ResourceLocation.fromNamespaceAndPath("minezoneauth", "textures/gui/" + file + ".png");
    }
}
