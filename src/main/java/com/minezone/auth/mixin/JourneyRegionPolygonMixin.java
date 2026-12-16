package com.minezone.auth.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.minezone.auth.client.JourneyRegionBounds;
import journeymap.client.render.draw.DrawPolygonStep;
import journeymap.client.render.map.Renderer;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "journeymap.client.render.draw.DrawPolygonStep", remap = false)
abstract class JourneyRegionPolygonMixin {
    @ModifyExpressionValue(method = "updatePositions",
            at = @At(value = "FIELD", target = "Ljourneymap/api/v2/client/util/UIState;blockBounds:Lnet/minecraft/world/phys/AABB;"),
            require = 0)
    private AABB minezoneauth$useCurrentMinimapBounds(AABB snapshotBounds, Renderer renderer) {
        // Only the minimap culls polygons against this snapshot before projecting them.
        String modId = ((DrawPolygonStep) (Object) this).getModId();
        return JourneyRegionBounds.forOverlay(modId, renderer, snapshotBounds);
    }
}
