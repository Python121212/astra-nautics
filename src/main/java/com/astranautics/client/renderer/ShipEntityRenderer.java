package com.astranautics.client.renderer;

import com.astranautics.content.ship.ShipEntity;
import com.astranautics.content.ship.ShipStructure;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

public class ShipEntityRenderer extends EntityRenderer<ShipEntity> {
    private final BlockRenderDispatcher blockRenderer;

    public ShipEntityRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.blockRenderer = context.getBlockRenderDispatcher();
        this.shadowRadius = 0.0F;
    }

    @Override
    public void render(ShipEntity entity, float entityYaw, float partialTick, PoseStack poseStack,
                       MultiBufferSource buffer, int packedLight) {
        ShipStructure structure = entity.getStructure();
        if (structure == null || structure.isEmpty()) {
            return;
        }

        Vec3 center = structure.getCenterOfMass();

        poseStack.pushPose();

        // Rotate around the structure's center of mass.
        poseStack.translate(center.x, center.y, center.z);
        poseStack.mulPose(Axis.YP.rotationDegrees(entity.getShipRotYaw()));
        poseStack.mulPose(Axis.XP.rotationDegrees(entity.getShipRotPitch()));
        poseStack.mulPose(Axis.ZP.rotationDegrees(entity.getShipRotRoll()));
        poseStack.translate(-center.x, -center.y, -center.z);

        // Render each block at its relative position.
        for (var entry : structure.getBlocks().entrySet()) {
            BlockPos rel = entry.getKey();
            BlockState state = entry.getValue();

            if (state.isAir() || state.getRenderShape() != RenderShape.MODEL) {
                continue;
            }

            poseStack.pushPose();
            poseStack.translate(rel.getX(), rel.getY(), rel.getZ());
            this.blockRenderer.renderSingleBlock(state, poseStack, buffer, packedLight, OverlayTexture.NO_OVERLAY);
            poseStack.popPose();
        }

        poseStack.popPose();
        super.render(entity, entityYaw, partialTick, poseStack, buffer, packedLight);
    }

    @Override
    public ResourceLocation getTextureLocation(ShipEntity entity) {
        return InventoryMenu.BLOCK_ATLAS;
    }
}
