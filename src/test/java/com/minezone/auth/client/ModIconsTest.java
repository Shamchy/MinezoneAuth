package com.minezone.auth.client;

import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class ModIconsTest {
    @Test public void showsLocalArtworkForEveryKnownReleaseBeforeInstallation() throws Exception {
        var files = Map.of(
                "minezoneauth-1.16.0-all.jar", "minezoneauth",
                "ui-kit-1.14.0.jar", "minezone_ui_kit",
                "custom-tab-compiler-0.9.0-prerelease.3.jar", "customtabcompiler",
                "journeymap-waypoint-sync-0.10.0.jar", "journeymap_waypoint_sync",
                "structurize-pack-sync-0.15.0.jar", "structurizepacksync",
                "minezone-admin-panel-1.0.1.jar", "minezone_admin_panel",
                "minezone-weather-1.9.0.jar", "minezoneweather",
                "minezone-weather-1.9.0-prerelease.1-client.jar", "minezoneweatherfx");
        for (var file : files.entrySet()) {
            var icon = ModIcons.forFile(file.getKey());
            assertNotNull(file.getKey(), icon);
            assertEquals(ModIcons.forId(file.getValue()), icon);
            assertEquals("minezoneauth", icon.getNamespace());
            try (var stream = getClass().getResourceAsStream("/assets/minezoneauth/" + icon.getPath())) {
                assertNotNull(file.getKey(), stream);
                var image = javax.imageio.ImageIO.read(stream);
                assertEquals(256, image.getWidth());
                assertEquals(256, image.getHeight());
            }
        }
        assertEquals(ModIcons.forId("minezoneauth"), ModIcons.forFile("MinezoneAuth-1.5.2.jar"));
    }

    @Test public void ignoresFilenamesOutsideTheLocalCatalog() {
        for (String file : new String[]{"minezoneauth-helper.jar", "foo-minezoneauth.jar", "minezoneauth-1.2.3-sources.jar",
                "ui-kit-1.2.3-client.jar", "minezone-weather-1.9.0-lab.jar", "example.jar", "../ui-kit.jar"}) {
            assertNull(file, ModIcons.forFile(file));
        }
        assertNull(ModIcons.forId("other:mod"));
    }

    @Test public void approvedCatalogHasLocalLogosEvenBeforeAnOptionalModIsInstalled() throws Exception {
        assertEquals("MineZone Auth", ModIcons.displayName("minezoneauth-1.16.0-all.jar"));
        assertEquals("MineZone WeatherFX", ModIcons.displayName("minezone-weather-1.9.0-client.jar"));
        assertEquals("Create", ModIcons.displayName("create-1.21.1-6.0.10.jar"));
        assertEquals("different.jar", ModIcons.displayName("different.jar"));
        assertEquals(ModIcons.forId("searchables"), ModIcons.forFile("Searchables-neoforge-1.21.1-1.0.2.jar"));
        for (var id : "controlling moreoverlays iris appleskin mousetweaks sodium chat_heads lambdynlights tidypockets sound_physics_remastered searchables create farmersdelight mekanism carryon travelersbackpack voicechat supplementaries moonlight architectury geckolib".split(" ")) {
            var icon = ModIcons.forId(id);
            assertNotNull(id, icon);
            try (var stream = getClass().getResourceAsStream("/assets/minezoneauth/" + icon.getPath())) {
                assertNotNull(id, stream);
                assertNotNull(id, javax.imageio.ImageIO.read(stream));
            }
        }
    }
}
