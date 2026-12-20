package com.powdercraft;

import com.mojang.brigadier.StringReader;
import com.mojang.serialization.Codec;
import com.powdercraft.registry.ModParticles;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * A tiny grey speck that flickers at the void-lab portal. Same five-channel payload as the coloured
 * plus particle, but its own type so it can use a much shorter, faster, gravity-free provider.
 */
public final class PortalParticleOptions extends PlusParticleOptions {

    public static final Codec<PortalParticleOptions> CODEC =
            Codec.unit(new PortalParticleOptions(0.78F, 0.80F, 0.86F, 0.90F, 0.014F));

    public static final ParticleOptions.Deserializer<PortalParticleOptions> DESERIALIZER =
            new ParticleOptions.Deserializer<>() {
                @Override
                public PortalParticleOptions fromCommand(ParticleType<PortalParticleOptions> type,
                                                         StringReader reader) {
                    return new PortalParticleOptions(0.78F, 0.80F, 0.86F, 0.90F, 0.014F);
                }

                @Override
                public PortalParticleOptions fromNetwork(ParticleType<PortalParticleOptions> type,
                                                         FriendlyByteBuf buf) {
                    return new PortalParticleOptions(buf.readFloat(), buf.readFloat(), buf.readFloat(),
                            buf.readFloat(), buf.readFloat());
                }
            };

    public PortalParticleOptions(float r, float g, float b, float alpha, float size) {
        super(r, g, b, alpha, size);
    }

    @Override
    public ParticleType<?> getType() {
        return ModParticles.PORTAL.get();
    }

    @Override
    public String writeToString() {
        return "powdercraft:portal_spark";
    }
}
