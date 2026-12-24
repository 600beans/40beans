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

import java.util.ArrayList;
import java.util.List;

/**
 * Renders {@link GelBlobEntity} as a crisp, face-culled 3D stack of voxel pixels
 * using precomputed per-radius face tables for fast per-frame rendering.
 */
public class GelBlobRenderer extends EntityRenderer<GelBlobEntity> {
    private static final ResourceLocation TEX = new ResourceLocation("minecraft", "textures/particle/particles.png");

    /** Precomputed exposed face mesh for one blob radius (all quads flattened into primitive arrays). */
    private static final class BlobMesh {
        final float[] verts; // 12 floats per quad (4 vertices * xyz)
        final float[] norms; // 3 floats per quad (nx, ny, nz)
        final float[] shade; // 1 float per quad (face shade)
        final int[] hash;    // 1 int per quad (position hash for per-pixel jitter)
        final int count;

        BlobMesh(float[] verts, float[] norms, float[] shade, int[] hash, int count) {
            this.verts = verts;
            this.norms = norms;
            this.shade = shade;
            this.hash = hash;
            this.count = count;
        }
    }

    private static final BlobMesh[] MESHES = new BlobMesh[4];

    static {
        for (int r = 0; r <= 3; r++) {
            MESHES[r] = buildMesh(r);
        }
    }

    private static boolean filled(int dx, int dy, int dz, double r2) {
        return dx * dx + dy * dy + dz * dz <= r2;
    }

    private static BlobMesh buildMesh(int r) {
        float px = (r <= 1 ? 0.65F : 0.85F) / 16.0F;
        double r2 = (r + 0.35D) * (r + 0.35D);
        List<float[]> vList = new ArrayList<>();
        List<float[]> nList = new ArrayList<>();
        List<Float> sList = new ArrayList<>();
        List<Integer> hList = new ArrayList<>();

        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (!filled(dx, dy, dz, r2)) continue;
                    int h = (dx * 73856093) ^ (dy * 19349663) ^ (dz * 83492791);
                    float x0 = (dx - 0.5F) * px, x1 = (dx + 0.5F) * px;
                    float y0 = (dy - 0.5F) * px, y1 = (dy + 0.5F) * px;
                    float z0 = (dz - 0.5F) * px, z1 = (dz + 0.5F) * px;

                    if (!filled(dx, dy + 1, dz, r2)) {
                        vList.add(new float[]{x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0});
                        nList.add(new float[]{0, 1, 0});
                        sList.add(1.14F);
                        hList.add(h);
                    }
                    if (!filled(dx, dy - 1, dz, r2)) {
                        vList.add(new float[]{x0, y0, z1, x0, y0, z0, x1, y0, z0, x1, y0, z1});
                        nList.add(new float[]{0, -1, 0});
                        sList.add(0.70F);
                        hList.add(h);
                    }
                    if (!filled(dx, dy, dz - 1, r2)) {
                        vList.add(new float[]{x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0});
                        nList.add(new float[]{0, 0, -1});
                        sList.add(0.88F);
                        hList.add(h);
                    }
                    if (!filled(dx, dy, dz + 1, r2)) {
                        vList.add(new float[]{x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1});
                        nList.add(new float[]{0, 0, 1});
                        sList.add(0.95F);
                        hList.add(h);
                    }
                    if (!filled(dx - 1, dy, dz, r2)) {
                        vList.add(new float[]{x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0});
                        nList.add(new float[]{-1, 0, 0});
                        sList.add(0.84F);
                        hList.add(h);
                    }
                    if (!filled(dx + 1, dy, dz, r2)) {
                        vList.add(new float[]{x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1});
                        nList.add(new float[]{1, 0, 0});
                        sList.add(0.97F);
                        hList.add(h);
                    }
                }
            }
        }

        int count = vList.size();
        float[] verts = new float[count * 12];
        float[] norms = new float[count * 3];
        float[] shade = new float[count];
        int[] hash = new int[count];
        for (int i = 0; i < count; i++) {
            System.arraycopy(vList.get(i), 0, verts, i * 12, 12);
            System.arraycopy(nList.get(i), 0, norms, i * 3, 3);
            shade[i] = sList.get(i);
            hash[i] = hList.get(i);
        }
        return new BlobMesh(verts, norms, shade, hash, count);
    }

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

        int r = Math.min(Math.max(entity.voxelRadius(), 0), 3);
        float px = (r <= 1 ? 0.65F : 0.85F) / 16.0F;
        // Subtle velocity-based teardrop stretch while falling (skip sqrt when nearly stationary).
        float vy = (float) Math.abs(entity.getDeltaMovement().y);
        float stretchY = vy < 0.01F ? 1.0F : Mth.clamp(1.0F + vy * 0.40F, 1.0F, 1.50F);
        float squashXZ = stretchY == 1.0F ? 1.0F : 1.0F / (float) Math.sqrt(stretchY);

        pose.pushPose();
        pose.translate(0.0F, (r + 0.5F) * px, 0.0F);
        pose.scale(squashXZ, stretchY, squashXZ);

        Matrix4f m = pose.last().pose();
        VertexConsumer vc = buffers.getBuffer(RenderType.debugQuads());
        BlobMesh mesh = MESHES[r];
        float[] v = mesh.verts;
        float[] n = mesh.norms;
        float[] s = mesh.shade;
        int[] h = mesh.hash;
        int seed = entity.getId() * 31;

        // Local vector from blob center toward camera for fast backface culling (~50% fewer quads).
        net.minecraft.world.phys.Vec3 camPos = this.entityRenderDispatcher.camera.getPosition();
        float lx = (float) (camPos.x - entity.getX());
        float ly = (float) (camPos.y - (entity.getY() + (r + 0.5F) * px));
        float lz = (float) (camPos.z - entity.getZ());

        for (int i = 0; i < mesh.count; i++) {
            int ni = i * 3;
            float nx = n[ni], ny = n[ni + 1], nz = n[ni + 2];
            if (nx * lx + ny * ly + nz * lz <= -0.15F) continue;
            float jitter = 0.90F + (((h[i] ^ seed) & 15) * (0.20F / 15.0F));
            float mul = jitter * s[i];
            int sr = Math.min(255, (int) (baseR * mul));
            int sg = Math.min(255, (int) (baseG * mul));
            int sb = Math.min(255, (int) (baseB * mul));
            int vi = i * 12;
            vc.vertex(m, v[vi], v[vi + 1], v[vi + 2]).color(sr, sg, sb, 240).normal(nx, ny, nz).endVertex();
            vc.vertex(m, v[vi + 3], v[vi + 4], v[vi + 5]).color(sr, sg, sb, 240).normal(nx, ny, nz).endVertex();
            vc.vertex(m, v[vi + 6], v[vi + 7], v[vi + 8]).color(sr, sg, sb, 240).normal(nx, ny, nz).endVertex();
            vc.vertex(m, v[vi + 9], v[vi + 10], v[vi + 11]).color(sr, sg, sb, 240).normal(nx, ny, nz).endVertex();
        }

        pose.popPose();
        super.render(entity, yaw, partialTick, pose, buffers, packedLight);
    }
}
