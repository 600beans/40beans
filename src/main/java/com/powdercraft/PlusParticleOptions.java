package com.powdercraft;

import com.mojang.brigadier.StringReader;
import com.mojang.serialization.Codec;
import com.powdercraft.registry.ModParticles;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * A coloured one-voxel pixel used for sparks and blasts. The optional alternate colour lets the client
 * pulse a pixel between two hues over its lifetime, so explosions read as animated without spawning
 * extra particles or adding an animated texture.
 */
public class PlusParticleOptions implements ParticleOptions {
    /** The /particle command form carries no data; the network form carries colour and animation. */
    public static final Codec<PlusParticleOptions> CODEC =
            Codec.unit(new PlusParticleOptions(1.0F, 1.0F, 1.0F, 0.75F, 0.14F));

    public static final ParticleOptions.Deserializer<PlusParticleOptions> DESERIALIZER =
            new ParticleOptions.Deserializer<>() {
                @Override
                public PlusParticleOptions fromCommand(ParticleType<PlusParticleOptions> type, StringReader reader) {
                    return new PlusParticleOptions(1.0F, 1.0F, 1.0F, 0.75F, 0.14F);
                }

                @Override
                public PlusParticleOptions fromNetwork(ParticleType<PlusParticleOptions> type, FriendlyByteBuf buf) {
                    return read(buf);
                }
            };

    public final float r, g, b;
    public final float altR, altG, altB;
    public final float alpha, size, anim;

    public PlusParticleOptions(float r, float g, float b, float alpha, float size) {
        this(r, g, b, r, g, b, alpha, size, 0.0F);
    }

    public PlusParticleOptions(float r, float g, float b, float altR, float altG, float altB,
                               float alpha, float size, float anim) {
        this.r = r;
        this.g = g;
        this.b = b;
        this.altR = altR;
        this.altG = altG;
        this.altB = altB;
        this.alpha = alpha;
        this.size = size;
        this.anim = anim;
    }

    /** Build a static one from a packed 0xRRGGBB colour. */
    public static PlusParticleOptions color(int rgb, float alpha, float size) {
        return new PlusParticleOptions(channel(rgb, 16), channel(rgb, 8), channel(rgb, 0), alpha, size);
    }

    /** Build a pixel that pulses between two packed colours at the given speed. */
    public static PlusParticleOptions animated(int rgb, int alt, float alpha, float size, float speed) {
        return new PlusParticleOptions(channel(rgb, 16), channel(rgb, 8), channel(rgb, 0),
                channel(alt, 16), channel(alt, 8), channel(alt, 0), alpha, size, speed);
    }

    private static float channel(int rgb, int shift) {
        return ((rgb >> shift) & 0xFF) / 255.0F;
    }

    public static PlusParticleOptions read(FriendlyByteBuf buf) {
        return new PlusParticleOptions(buf.readFloat(), buf.readFloat(), buf.readFloat(),
                buf.readFloat(), buf.readFloat(), buf.readFloat(),
                buf.readFloat(), buf.readFloat(), buf.readFloat());
    }

    @Override
    public ParticleType<?> getType() {
        return ModParticles.PLUS.get();
    }

    @Override
    public void writeToNetwork(FriendlyByteBuf buf) {
        buf.writeFloat(r);
        buf.writeFloat(g);
        buf.writeFloat(b);
        buf.writeFloat(altR);
        buf.writeFloat(altG);
        buf.writeFloat(altB);
        buf.writeFloat(alpha);
        buf.writeFloat(size);
        buf.writeFloat(anim);
    }

    @Override
    public String writeToString() {
        return "powdercraft:plus";
    }
}
