package com.powdercraft.client;

import com.powdercraft.block.VoxelSim;
import com.powdercraft.block.Voxels;
import com.powdercraft.entity.VoxelEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Draws a grid-aligned voxel entity with the same camera-facing billboard look, size, colour
 * pipeline and render type as powder voxels in {@link VoxelRenderer}, so flattened redstone on or
 * under a carpet lines up seamlessly with powder redstone in neighbouring fields.
 *
 * <p>The entity's position is the exact centre of its world voxel cell; the entity renderer's pose
 * translation therefore already lands at the right place and the quad is emitted around the local
 * origin.</p>
 */
public class VoxelEntityRenderer extends EntityRenderer<VoxelEntity> {
    private static final ResourceLocation TEX = new ResourceLocation("minecraft", "textures/particle/particles.png");

    public VoxelEntityRenderer(EntityRendererProvider.Context ctx) {
        super(ctx);
    }

    @Override
    public ResourceLocation getTextureLocation(VoxelEntity entity) {
        return TEX;
    }

    @Override
    public void render(VoxelEntity entity, float yaw, float partialTick, PoseStack pose,
                       MultiBufferSource buffers, int packedLight) {
        int id = entity.voxelId();
        if (id <= 0) return;
        // When a carpet covers this voxel, hide it (it's still there for connectivity/power) and
        // let it reappear when the carpet is removed.
        net.minecraft.core.BlockPos bp = entity.blockPosition();
        net.minecraft.world.level.block.state.BlockState here = entity.level().getBlockState(bp);
        boolean underCarpet;
        if (here.getBlock() instanceof net.minecraft.world.level.block.CarpetBlock) {
            // Same block as carpet: only the bottom voxel layer sits under the carpet.
            underCarpet = (entity.cellY() & 15) == 0;
        } else {
            // Whole block is under a carpet placed above it.
            underCarpet = entity.level().getBlockState(bp.above()).getBlock() instanceof net.minecraft.world.level.block.CarpetBlock;
        }
        if (underCarpet) return;
        int cellX = entity.cellX(), cellY = entity.cellY(), cellZ = entity.cellZ();
        float time = (entity.level().getGameTime() + partialTick) / 20.0F;
        // Same powered/unpowered tint the powder field tick applies to redstone voxels.
        int tint = (id == Voxels.REDSTONE && entity.power() > 0) ? 0xFF3A3A : 0;
        int life = Voxels.lifeUnits(id);
        int packed = VoxelColors.fastColor(id, Voxels.baseTemp(id), 0.0F, 0.0F,
                cellX & 15, cellY & 15, cellZ & 15, time, VoxelSim.RAINBOW_NONE, tint, life);
        int r = (packed >>> 16) & 255, g = (packed >>> 8) & 255, b = packed & 255;
        int a = 255;

        // Same billboard half-size as VoxelRenderer's baseHalf for a 1-block, 16^3 powder field.
        float half = 0.5F * ClientSimState.voxelSize / 16.0F;
        net.minecraft.client.Camera cam = Minecraft.getInstance().gameRenderer.getMainCamera();
        Vec3 right = new Vec3(cam.getLeftVector()).scale(-1.0D);
        Vec3 up = new Vec3(cam.getUpVector());
        Vec3 forward = new Vec3(cam.getLookVector());
        float rx = (float) (right.x * half), ry = (float) (right.y * half), rz = (float) (right.z * half);
        float ux = (float) (up.x * half), uy = (float) (up.y * half), uz = (float) (up.z * half);

        // Shared flat normal oriented toward the camera, exactly like VoxelRenderer.quadNormal.
        float nx = ry * uz - rz * uy, ny = rz * ux - rx * uz, nz = rx * uy - ry * ux;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1.0E-6F) {
            nx = (float) -forward.x; ny = (float) -forward.y; nz = (float) -forward.z;
            len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len < 1.0E-6F) { nx = 0; ny = 1; nz = 0; len = 1; }
        }
        nx /= len; ny /= len; nz /= len;
        if (nx * forward.x + ny * forward.y + nz * forward.z > 0.0F) { nx = -nx; ny = -ny; nz = -nz; }

        // Soft top-light: upper edge a little brighter than the lower edge (see birdQuad).
        int rt = Math.min(255, (int) (r * 1.18F));
        int gt = Math.min(255, (int) (g * 1.18F));
        int bt = Math.min(255, (int) (b * 1.18F));
        int rb = (int) (r * 0.80F);
        int gb = (int) (g * 0.80F);
        int bb = (int) (b * 0.80F);

        VertexConsumer vc = buffers.getBuffer(RenderType.debugQuads());
        Matrix4f m = pose.last().pose();
        vc.vertex(m, -rx - ux, -ry - uy, -rz - uz).color(rb, gb, bb, a).normal(nx, ny, nz).endVertex();
        vc.vertex(m, rx - ux, ry - uy, rz - uz).color(rb, gb, bb, a).normal(nx, ny, nz).endVertex();
        vc.vertex(m, rx + ux, ry + uy, rz + uz).color(rt, gt, bt, a).normal(nx, ny, nz).endVertex();
        vc.vertex(m, -rx + ux, -ry + uy, -rz + uz).color(rt, gt, bt, a).normal(nx, ny, nz).endVertex();
        super.render(entity, yaw, partialTick, pose, buffers, packedLight);
    }
}
