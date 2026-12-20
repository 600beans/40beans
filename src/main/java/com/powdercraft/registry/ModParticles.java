package com.powdercraft.registry;

import com.mojang.serialization.Codec;
import com.powdercraft.PowderCraft;
import com.powdercraft.PlusParticleOptions;
import com.powdercraft.PortalParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/** One custom particle: the coloured plus pixel. */
public final class ModParticles {
    public static final DeferredRegister<ParticleType<?>> PARTICLES =
            DeferredRegister.create(ForgeRegistries.PARTICLE_TYPES, PowderCraft.MODID);

    public static final RegistryObject<ParticleType<PlusParticleOptions>> PLUS =
            PARTICLES.register("plus", () -> new ParticleType<>(false, PlusParticleOptions.DESERIALIZER) {
                @Override
                public Codec<PlusParticleOptions> codec() {
                    return PlusParticleOptions.CODEC;
                }
            });

    /** Short-lived grey motes that shimmer across the void-lab portal sheet. */
    public static final RegistryObject<ParticleType<PortalParticleOptions>> PORTAL =
            PARTICLES.register("portal_spark", () -> new ParticleType<>(false, PortalParticleOptions.DESERIALIZER) {
                @Override
                public Codec<PortalParticleOptions> codec() {
                    return PortalParticleOptions.CODEC;
                }
            });

    private ModParticles() {}
}
