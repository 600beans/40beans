package com.powdercraft.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.powdercraft.PlusParticleOptions;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.NotNull;
import org.joml.Vector3f;

/**
 * A camera-facing one-voxel pixel with a flat vertex colour; cosmetic effects can request a smaller
 * sub-pixel quad. No texture, no crossed quads: the cheapest spark that still reads clearly at every angle.
 */
public class PlusParticle extends Particle {

    /** Flat POSITION_COLOR quads with ordinary alpha blending. Cull is off so one quad is enough. */
    public static final ParticleRenderType RENDER_TYPE = new ParticleRenderType() {
        @Override
        public void begin(BufferBuilder builder, @NotNull TextureManager textureManager) {
            RenderSystem.depthMask(false);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableCull();
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            builder.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        }

        @Override
        public void end(@NotNull Tesselator tesselator) {
            tesselator.end();
            RenderSystem.enableCull();
            RenderSystem.depthMask(true);
            RenderSystem.disableBlend();
        }
    };

    /** Every effect particle is exactly one voxel pixel wide. */
    private static final float PIXEL = 1.0F / 16.0F;
    private static final float HALF_PIXEL = 0.5F * PIXEL;

    private final float red, green, blue;
    private final float altRed, altGreen, altBlue;
    private final float alpha, animation, phase;
    private final float scale;
    private double px, py, pz;
    private double prevX, prevY, prevZ;
    private double vx, vy, vz;

    public PlusParticle(ClientLevel level, double x, double y, double z,
                        double vx, double vy, double vz, PlusParticleOptions options) {
        super(level, x, y, z);
        this.px = x;
        this.py = y;
        this.pz = z;
        this.prevX = x;
        this.prevY = y;
        this.prevZ = z;
        this.vx = vx;
        this.vy = vy;
        this.vz = vz;
        this.red = options.r;
        this.green = options.g;
        this.blue = options.b;
        this.altRed = options.altR;
        this.altGreen = options.altG;
        this.altBlue = options.altB;
        this.alpha = options.alpha;
        this.animation = Math.max(0.0F, options.anim);
        this.phase = level.random.nextFloat() * 6.2831853F;
        this.scale = effectScale(options.size);
        this.lifetime = 14 + level.random.nextInt(12);
    }

    @Override
    public void tick() {
        this.prevX = this.px;
        this.prevY = this.py;
        this.prevZ = this.pz;
        if (ClientSimState.paused) return; // freeze cosmetic sparks with the simulation
        if (this.age++ >= this.lifetime) {
            this.remove();
            return;
        }
        this.vy -= 0.0020D;                 // a touch of gravity so sparks arc
        this.vx *= 0.965D;
        this.vy *= 0.965D;
        this.vz *= 0.965D;
        this.px += this.vx;
        this.py += this.vy;
        this.pz += this.vz;
        this.setPos(this.px, this.py, this.pz);
    }

    @Override
    public void render(VertexConsumer buffer, Camera camera, float partialTicks) {
        float t = Mth.clamp(alpha * (1.0F - (float) this.age / (float) this.lifetime), 0.0F, 1.0F);
        if (t <= 0.01F) return;
        // One sine per visible spark is cheap and keeps every blast colour moving without a texture or
        // extra packets. Static sparks keep pulse at zero and render exactly as before.
        float pulse = this.animation > 0.0F
                ? 0.5F + 0.5F * Mth.sin((this.age + partialTicks) * this.animation + this.phase)
                : 0.0F;
        float cr = Mth.lerp(pulse, this.red, this.altRed);
        float cg = Mth.lerp(pulse, this.green, this.altGreen);
        float cb = Mth.lerp(pulse, this.blue, this.altBlue);
        float pulseScale = this.scale * (1.0F + 0.18F * pulse);
        double cx = Mth.lerp(partialTicks, this.prevX, this.px) - camera.getPosition().x;
        double cy = Mth.lerp(partialTicks, this.prevY, this.py) - camera.getPosition().y;
        double cz = Mth.lerp(partialTicks, this.prevZ, this.pz) - camera.getPosition().z;
        pixel(buffer, camera, cx, cy, cz, cr, cg, cb, t, pulseScale);
    }

    /** Small cosmetic sizes become sub-pixel quads; voxels stay exactly one pixel. */
    private static float effectScale(float size) {
        if (!(size > 0.0F)) return 1.0F;
        return Mth.clamp(size / 0.10F, 0.25F, 1.0F);
    }

    /** Draws one camera-facing 1x1 pixel centred on camera-relative (cx, cy, cz). */
    public static void pixel(VertexConsumer b, Camera camera, double cx, double cy, double cz,
                             float r, float g, float blue, float a) {
        pixel(b, camera, cx, cy, cz, r, g, blue, a, 1.0F);
    }

    public static void pixel(VertexConsumer b, Camera camera, double cx, double cy, double cz,
                             float r, float g, float blue, float a, float scale) {
        Vector3f left = camera.getLeftVector();
        Vector3f up = camera.getUpVector();
        float half = HALF_PIXEL * Mth.clamp(scale, 0.05F, 1.0F);
        float rx = -left.x * half, ry = -left.y * half, rz = -left.z * half;
        float ux = up.x * half, uy = up.y * half, uz = up.z * half;

        // ONE shared camera-facing normal for all four vertices: vanilla's particle format
        // ignores it, but shader packs light per triangle - without it each voxel pixel
        // showed two differently shaded triangle halves split on the diagonal.
        float nx = ry * uz - rz * uy, ny = rz * ux - rx * uz, nz = rx * uy - ry * ux;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len > 1.0E-6F) {
            nx /= len; ny /= len; nz /= len;
            // orient toward the camera: the quad centre (relative to the camera) points away.
            if (nx * cx + ny * cy + nz * cz > 0.0F) { nx = -nx; ny = -ny; nz = -nz; }
        } else {
            nx = 0.0F; ny = 1.0F; nz = 0.0F;
        }
        b.vertex(cx - rx - ux, cy - ry - uy, cz - rz - uz).color(r, g, blue, a).normal(nx, ny, nz).endVertex();
        b.vertex(cx + rx - ux, cy + ry - uy, cz + rz - uz).color(r, g, blue, a).normal(nx, ny, nz).endVertex();
        b.vertex(cx + rx + ux, cy + ry + uy, cz + rz + uz).color(r, g, blue, a).normal(nx, ny, nz).endVertex();
        b.vertex(cx - rx + ux, cy - ry + uy, cz - rz + uz).color(r, g, blue, a).normal(nx, ny, nz).endVertex();

    }

    @Override
    public ParticleRenderType getRenderType() {
        return RENDER_TYPE;
    }

    public static class Provider implements ParticleProvider<PlusParticleOptions> {
        @Override
        public Particle createParticle(PlusParticleOptions options, ClientLevel level,
                                       double x, double y, double z,
                                       double vx, double vy, double vz) {
            return new PlusParticle(level, x, y, z, vx, vy, vz, options);
        }
    }
}
