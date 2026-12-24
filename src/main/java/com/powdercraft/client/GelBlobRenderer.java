package com.powdercraft.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.powdercraft.block.Voxels;
import com.powdercraft.entity.GelBlobEntity;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Renders {@link GelBlobEntity} as a fast single camera-facing billboard
 * matching the voxel-stack size and top-lit shading.
 */
public class GelBlobRenderer extends EntityRenderer<GelBlobEntity> {
    private static final ResourceLocation TEX = new ResourceLocation("minecraft", "textures/particle/particles.png");

    public GelBlobRenderer(EntityRendererProvider.Context ctx) {
        super(ctx);
    }

    @Override
    public ResourceLocation getTextureLocation(GelBlobEntity entity) {
        return TEX;
    }

    @Override
    public void render(GelBlobEntity entity, float yaw, float partialTick, PoseStack pose,
                       MultiBufferSource buffers, int packedLight) {
        int id = entity.voxelId();
        if (id <= 0) return;

        int col = Voxels.color(id);
        int baseR = (col >>> 16) & 255;
        int baseG = (col >>> 8) & 255;
        int baseB = col & 255;

        int r = Math.min(entity.voxelRadius(), 3);
        float px = (r <= 1 ? 0.65F : 0.85F) / 16.0F;
        float half = (r + 0.65F) * px;

        float vy = (float) Math.abs(entity.getDeltaMovement().y);
        float stretchY = Mth.clamp(1.0F + vy * 0.40F, 1.0F, 1.50F);
        float squashXZ = 1.0F / (float) Math.sqrt(stretchY);

        Camera cam = Minecraft.getInstance().gameRenderer.getMainCamera();
        Vec3 right = new Vec3(cam.getLeftVector()).scale(-1.0D);
        Vec3 up = new Vec3(cam.getUpVector());
        Vec3 forward = new Vec3(cam.getLookVector());

        float hw = half * squashXZ;
        float hh = half * stretchY;
        float rx = (float) (right.x * hw), ry = (float) (right.y * hw), rz = (float) (right.z * hw);
        float ux = (float) (up.x * hh), uy = (float) (up.y * hh), uz = (float) (up.z * hh);

        float nx = (float) -forward.x, ny = (float) -forward.y, nz = (float) -forward.z;

        int rt = Math.min(255, (int) (baseR * 1.15F));
        int gt = Math.min(255, (int) (baseG * 1.15F));
        int bt = Math.min(255, (int) (baseB * 1.15F));
        int rb = (int) (baseR * 0.78F);
        int gb = (int) (baseG * 0.78F);
        int bb = (int) (baseB * 0.78F);

        pose.pushPose();
        pose.translate(0.0F, half, 0.0F);
        Matrix4f m = pose.last().pose();
        VertexConsumer vc = buffers.getBuffer(RenderType.debugQuads());

        vc.vertex(m, -rx - ux, -ry - uy, -rz - uz).color(rb, gb, bb, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(m, rx - ux, ry - uy, rz - uz).color(rb, gb, bb, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(m, rx + ux, ry + uy, rz + uz).color(rt, gt, bt, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(m, -rx + ux, -ry + uy, -rz + uz).color(rt, gt, bt, 240).normal(nx, ny, nz).endVertex();

        pose.popPose();
        super.render(entity, yaw, partialTick, pose, buffers, packedLight);
    }
}
