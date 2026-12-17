package com.minezone.auth.client;

import static org.junit.Assert.assertEquals;

import java.awt.Rectangle;
import org.junit.Test;

public class OptionalPanelTextureTest {
    @Test
    public void texturePixelPreservesAlphaAndGreenWhileSwappingRedAndBlue() {
        assertEquals(0x803456a1, OptionalPanelTexture.argbToAbgr(0x80a15634));
    }

    @Test
    public void cropUsesOriginalLogoRegionsAndScalesWithResourcePackResolution() {
        assertEquals(new Rectangle(12, 0, 225, 225), OptionalPanelTexture.iconRegion(
                "catalog/moreoverlays.png", 800, 225));
        assertEquals(new Rectangle(24, 0, 450, 450), OptionalPanelTexture.iconRegion(
                "catalog/moreoverlays.png", 1600, 450));
        assertEquals(new Rectangle(0, 0, 40, 50), OptionalPanelTexture.iconRegion(
                "catalog/farmersdelight.png", 136, 50));
        assertEquals(new Rectangle(0, 0, 400, 400), OptionalPanelTexture.iconRegion(
                "catalog/controlling.png", 400, 400));
    }

    @Test
    public void rasterIsBoundedByPhysicalViewportAndTextureLimit() {
        assertEquals(new OptionalPanelTexture.RasterSize(1290, 1050),
                OptionalPanelTexture.rasterSize(860, 700, 1.5, 1500, 1200, 3072));
        assertEquals(new OptionalPanelTexture.RasterSize(1200, 900),
                OptionalPanelTexture.rasterSize(800, 600, 3, 1200, 1000, 3072));
        assertEquals(new OptionalPanelTexture.RasterSize(2048, 1536),
                OptionalPanelTexture.rasterSize(800, 600, 3, 2400, 1800, 2048));
    }
}
