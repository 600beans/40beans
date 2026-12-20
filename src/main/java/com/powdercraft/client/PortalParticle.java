package com.powdercraft.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.powdercraft.PortalParticleOptions;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;

/**
 * Fast grey motes that die in a handful of ticks. Each one is a single 1x1 pixel, drifting along the
 * portal sheet with no gravity and fading almost immediately, so the surface shimmers instead of
 * emitting sparks.
 */
public class PortalParticle extends Particle {

    private final float red, green, blue, alpha;
    private final float scale;
    private double px, py, pz;
    private double prevX, prevY, prevZ;
    private final double vx, vy, vz;

    public PortalParticle(ClientLevel level, double x, double y, double z,
                          double vx, double vy, double vz, PortalParticleOptions options) {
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
        this.alpha = options.alpha;
        this.scale = options.size > 0.0F ? Mth.clamp(options.size / 0.014F, 0.25F, 1.0F) : 1.0F;
        this.lifetime = 5 + level.random.nextInt(5);
    }

    @Override
    public void tick() {
        this.prevX = this.px;
        this.prevY = this.py;
        this.prevZ = this.pz;
        if (this.age++ >= this.lifetime) {
            this.remove();
            return;
        }
        this.px += this.vx;
        this.py += this.vy;
        this.pz += this.vz;
        this.setPos(this.px, this.py, this.pz);
    }

    @Override
    public void render(VertexConsumer buffer, Camera camera, float partialTicks) {
        float t = Mth.clamp(alpha * (1.0F - (float) this.age / (float) this.lifetime), 0.0F, 1.0F);
        if (t <= 0.02F) return;
        double cx = Mth.lerp(partialTicks, this.prevX, this.px) - camera.getPosition().x;
        double cy = Mth.lerp(partialTicks, this.prevY, this.py) - camera.getPosition().y;
        double cz = Mth.lerp(partialTicks, this.prevZ, this.pz) - camera.getPosition().z;
        PlusParticle.pixel(buffer, camera, cx, cy, cz, red, green, blue, t, scale);
    }

    @Override
    public ParticleRenderType getRenderType() {
        return PlusParticle.RENDER_TYPE;
    }

    public static class Provider implements ParticleProvider<PortalParticleOptions> {
        @Override
        public Particle createParticle(PortalParticleOptions options, ClientLevel level,
                                       double x, double y, double z,
                                       double vx, double vy, double vz) {
            return new PortalParticle(level, x, y, z, vx, vy, vz, options);
        }
    }
}
