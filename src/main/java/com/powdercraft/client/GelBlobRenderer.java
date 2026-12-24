package com.powdercraft.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.powdercraft.block.Voxels;
import com.powdercraft.entity.GelBlobEntity;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.joml.Matrix4f;

/**
 * Renders {@link GelBlobEntity} as a crisp, face-culled 3D stack of voxel pixels
 * with velocity-based stretch/squash and subtle per-pixel shading.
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

    private static boolean filled(int dx, int dy, int dz, double r2) {
        return dx * dx + dy * dy + dz * dz <= r2;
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
        // Subtle velocity-based teardrop stretch while falling.
        float vy = (float) Math.abs(entity.getDeltaMovement().y);
        float stretchY = Mth.clamp(1.0F + vy * 0.40F, 1.0F, 1.50F);
        float squashXZ = 1.0F / (float) Math.sqrt(stretchY);

        pose.pushPose();
        pose.translate(0.0F, (r + 0.5F) * px, 0.0F);
        pose.scale(squashXZ, stretchY, squashXZ);

        Matrix4f m = pose.last().pose();
        VertexConsumer vc = buffers.getBuffer(RenderType.debugQuads());

        double r2 = (r + 0.35D) * (r + 0.35D);
        int seed = entity.getId() * 31;

        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (!filled(dx, dy, dz, r2)) continue;

                    boolean top = !filled(dx, dy + 1, dz, r2);
                    boolean bot = !filled(dx, dy - 1, dz, r2);
                    boolean north = !filled(dx, dy, dz - 1, r2);
                    boolean south = !filled(dx, dy, dz + 1, r2);
                    boolean west = !filled(dx - 1, dy, dz, r2);
                    boolean east = !filled(dx + 1, dy, dz, r2);
                    if (!top && !bot && !north && !south && !west && !east) continue;

                    // Subtle deterministic per-pixel brightness variation.
                    int h = ((dx * 73856093) ^ (dy * 19349663) ^ (dz * 83492791) ^ seed) & 15;
                    float jitter = 0.90F + (h / 15.0F) * 0.20F;
                    int pr = Math.min(255, (int) (baseR * jitter));
                    int pg = Math.min(255, (int) (baseG * jitter));
                    int pb = Math.min(255, (int) (baseB * jitter));

                    float x0 = (dx - 0.5F) * px, x1 = (dx + 0.5F) * px;
                    float y0 = (dy - 0.5F) * px, y1 = (dy + 0.5F) * px;
                    float z0 = (dz - 0.5F) * px, z1 = (dz + 0.5F) * px;

                    if (top) quad(vc, m, x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0, 0, 1, 0, pr, pg, pb, 1.14F);
                    if (bot) quad(vc, m, x0, y0, z1, x0, y0, z0, x1, y0, z0, x1, y0, z1, 0, -1, 0, pr, pg, pb, 0.70F);
                    if (north) quad(vc, m, x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0, 0, -1, pr, pg, pb, 0.88F);
                    if (south) quad(vc, m, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0, 0, 1, pr, pg, pb, 0.95F);
                    if (west) quad(vc, m, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1, 0, 0, pr, pg, pb, 0.84F);
                    if (east) quad(vc, m, x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1, 0, 0, pr, pg, pb, 0.97F);
                }
            }
        }

        pose.popPose();
        super.render(entity, yaw, partialTick, pose, buffers, packedLight);
    }

    private static void quad(VertexConsumer vc, Matrix4f m,
                             float x0, float y0, float z0,
                             float x1, float y1, float z1,
                             float x2, float y2, float z2,
                             float x3, float y3, float z3,
                             float nx, float ny, float nz,
                             int r, int g, int b, float shade) {
        int sr = Math.min(255, (int) (r * shade));
        int sg = Math.min(255, (int) (g * shade));
        int sb = Math.min(255, (int) (b * shade));
        vc.vertex(m, x0, y0, z0).color(sr, sg, sb, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(m, x1, y1, z1).color(sr, sg, sb, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(m, x2, y2, z2).color(sr, sg, sb, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(m, x3, y3, z3).color(sr, sg, sb, 240).normal(nx, ny, nz).endVertex();
    }
}
