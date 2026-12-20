package com.powdercraft.client;

import com.powdercraft.PowderConfig;
import com.powdercraft.block.VoxelSim;
import com.powdercraft.block.Voxels;

/** Voxel display colour: element base, noise, ambient heat glow, frost, and special pulses. */
public final class VoxelColors {
    private VoxelColors() {}

    private static float lerp(float a, float b, float k) { return a + (b - a) * k; }

    /** Config snapshot: fastColor runs for every cached pixel, so it must not hit NightConfig per call. */
    private record Tuning(float fireworkRainbowSpeed, float exoticRainbowSpeed, float smokeHueSpeed,
                          int fireGlowR, int fireGlowG, int fireGlowB, float colorVariation,
                          float voxelDensity, float staticShininess, float pressureColorStrength,
                          float velocityColorStrength) {}

    private static volatile Tuning tuning;

    private static int[] maxLife; // per-element max remaining-life units, snapshotted with Tuning

    public static void refreshTuning() {
        tuning = new Tuning(
                PowderConfig.FIREWORK_RAINBOW_SPEED.get().floatValue(),
                PowderConfig.EXOTIC_RAINBOW_SPEED.get().floatValue(),
                PowderConfig.SMOKE_HUE_SPEED.get().floatValue(),
                PowderConfig.FIRE_GLOW_R.get(),
                PowderConfig.FIRE_GLOW_G.get(),
                PowderConfig.FIRE_GLOW_B.get(),
                PowderConfig.COLOR_VARIATION.get().floatValue(),
                PowderConfig.VOXEL_DENSITY.get().floatValue(),
                PowderConfig.STATIC_SHININESS.get().floatValue(),
                PowderConfig.PRESSURE_COLOR_STRENGTH.get().floatValue(),
                PowderConfig.VELOCITY_COLOR_STRENGTH.get().floatValue());
        int n = Voxels.count();
        int[] ml = new int[n];
        for (int i = 0; i < n; i++) ml[i] = Voxels.lifeUnits(i);
        maxLife = ml;
    }

    private static Tuning tuning() {
        Tuning t = tuning;
        if (t == null) {
            refreshTuning();
            t = tuning;
        }
        return t;
    }

    // Vendian blackbody chromaticity stops (degC -> RGB with baked intensity; the vendian
    // table is hue-only with max channel normalized, so early stops are scaled down: faint
    // at the 527C Draper point, full chromaticity from ~927C). Interpolated in log(K) at
    // init into a 256-entry LUT (16C steps from -100C): per-voxel cost is one array read.
    private static final float[] BB_STOP_T = {527, 727, 927, 1127, 1327, 1527, 1727, 1927, 2327, 2727, 3727, 4727};
    private static final int[] BB_STOP_RGB = {
            0x280400, 0xBF2A00, 0xFF5300, 0xFF6500, 0xFF7300, 0xFF7E00,
            0xFF8912, 0xFF932C, 0xFFA54F, 0xFFB46B, 0xFFD1A3, 0xFFE4CE};
    private static final int[] BB_LUT = buildBlackBodyLut();

    private static int[] buildBlackBodyLut() {
        int[] lut = new int[256];
        for (int i = 0; i < lut.length; i++) {
            lut[i] = blackBodyStop(-100.0F + i * 16.0F);
        }
        return lut;
    }

    private static int blackBodyStop(float tc) {
        if (tc <= BB_STOP_T[0]) return 0x000000;
        int last = BB_STOP_T.length - 1;
        if (tc >= BB_STOP_T[last]) return BB_STOP_RGB[last];
        float lk = (float) Math.log(tc + 273.15F);
        for (int s = 0; s < last; s++) {
            if (tc <= BB_STOP_T[s + 1]) {
                float l0 = (float) Math.log(BB_STOP_T[s] + 273.15F);
                float l1 = (float) Math.log(BB_STOP_T[s + 1] + 273.15F);
                float k = (lk - l0) / Math.max(1.0E-4F, l1 - l0);
                int c0 = BB_STOP_RGB[s], c1 = BB_STOP_RGB[s + 1];
                int r = (int) lerp((c0 >> 16) & 255, (c1 >> 16) & 255, k);
                int g = (int) lerp((c0 >> 8) & 255, (c1 >> 8) & 255, k);
                int b = (int) lerp(c0 & 255, c1 & 255, k);
                return (r << 16) | (g << 8) | b;
            }
        }
        return BB_STOP_RGB[last];
    }

    /**
     * Vendian-calibrated blackbody colour for a temperature in degC (0 below visible glow).
     * Interpolates BETWEEN LUT entries: nearest-entry lookup made a voxel sitting on a bucket
     * boundary flip between two shades every step as its temperature jittered (visible
     * vibration on lava piles).
     */
    static int blackBody(float t) {
        float f = (t + 100.0F) / 16.0F;
        int idx = (int) f;
        if (idx < 0) return BB_LUT[0];
        if (idx >= BB_LUT.length - 1) return BB_LUT[BB_LUT.length - 1];
        int c0 = BB_LUT[idx], c1 = BB_LUT[idx + 1];
        float k = f - idx;
        int r = (int) lerp((c0 >> 16) & 255, (c1 >> 16) & 255, k);
        int g = (int) lerp((c0 >> 8) & 255, (c1 >> 8) & 255, k);
        int b = (int) lerp(c0 & 255, c1 & 255, k);
        return (r << 16) | (g << 8) | b;
    }

    private static float smoothstep(float a, float b, float x) {
        float k = Math.max(0.0F, Math.min(1.0F, (x - a) / (b - a)));
        return k * k * (3.0F - 2.0F * k);
    }

    /** How strongly blackbody colour replaces base colour: 0 below the Draper point, ~0.88 by 1527C. */
    private static float heatBlendK(float t) {
        return smoothstep(527.0F, 1527.0F, t) * 0.88F;
    }

    // Age-lifecycle brightness curve (64-entry LUT by remaining-life fraction): fresh = 1.0,
    // dying = 0.55. Alpha disappearance stays the renderer's mist fade; this only darkens RGB.
    private static final float[] AGE_LUT = buildAgeLut();

    private static float[] buildAgeLut() {
        float[] lut = new float[64];
        for (int i = 0; i < 64; i++) lut[i] = 0.55F + 0.45F * (i / 63.0F);
        return lut;
    }

    /** Nominal max life units for an element (0 = permanent), from the tuning LUT. */
    public static int maxLifeOf(int id) {
        int[] ml = maxLife;
        return ml != null && id >= 0 && id < ml.length ? ml[id] : 0;
    }

    private static float ageDim(int id, int life) {
        if (life <= 0 || maxLife == null || id < 0 || id >= maxLife.length) return 1.0F;
        int max = maxLife[id];
        if (max <= 0) return 1.0F;
        return AGE_LUT[Math.min(63, life * 63 / max)];
    }

    /** Compact HSBâ†’RGB used for per-voxel smoke colours; all channels stay in 0..255. */
    private static int hsb(float hue, float sat, float bright) {
        float h6 = ((hue % 1.0F) + 1.0F) % 1.0F * 6.0F;
        int sector = (int) h6;
        float f = h6 - sector;
        float p = bright * (1.0F - sat), q = bright * (1.0F - sat * f), w = bright * (1.0F - sat * (1.0F - f));
        float rr, gg, bb;
        switch (sector) {
            case 0 -> { rr = bright; gg = w; bb = p; }
            case 1 -> { rr = q; gg = bright; bb = p; }
            case 2 -> { rr = p; gg = bright; bb = w; }
            case 3 -> { rr = p; gg = q; bb = bright; }
            case 4 -> { rr = w; gg = p; bb = bright; }
            default -> { rr = bright; gg = p; bb = q; }
        }
        return ((int) (rr * 255) << 16) | ((int) (gg * 255) << 8) | (int) (bb * 255);
    }

    /**
     * Fast path for flat one-pixel particles. No sine, hashing or per-voxel noise: the element keeps its
     * recognisable base colour, with a cheap heat/cold tint so a hot pile still reads as hot.
     */
    public static int fastColor(int id, float t) {
        return fastColor(id, t, 0.0F, 0.0F, 0, 0, 0, 0.0F, VoxelSim.RAINBOW_NONE);
    }

    /** Positional fast path: only the exotic elements pay for a tiny spatial hash. */
    public static int fastColor(int id, float t, int x, int y, int z) {
        return fastColor(id, t, 0.0F, 0.0F, x, y, z, 0.0F, VoxelSim.RAINBOW_NONE);
    }

    /** Renderer path: pressure and motion feed the physical colour response. */
    public static int fastColor(int id, float t, float pressure, float speed,
                                int x, int y, int z, float time) {
        return fastColor(id, t, pressure, speed, x, y, z, time, VoxelSim.RAINBOW_NONE);
    }

    /**
     * Renderer path with the per-voxel rainbow flag. A static rainbow uses only the spatial hue; an
     * activated one adds the configured time drift. Particles whose flag is off keep their base colour.
     */
    public static int fastColor(int id, float t, float pressure, float speed,
                                int x, int y, int z, float time, byte rainbow) {
        return fastColor(id, t, pressure, speed, x, y, z, time, rainbow, 0, 0);
    }

    /**
     * Renderer path with an optional inherited RGB override. Reaction products such as flame, steam,
     * poison and fog keep a hint of the element they burned from; heat, noise, pressure and motion still
     * apply on top of that colour.
     */
    public static int fastColor(int id, float t, float pressure, float speed,
                                int x, int y, int z, float time, byte rainbow, int tint, int life) {
        Tuning cfg = tuning();
        int baseColor = Voxels.color(id);
        int base = baseColor;
        boolean stained = tint != 0 && id != Voxels.VOID;
        if (stained) {
            int tr = (tint >> 16) & 255, tg = (tint >> 8) & 255, tb = tint & 255;
            int br = (baseColor >> 16) & 255, bg = (baseColor >> 8) & 255, bb = baseColor & 255;
            // Dye soaks in but keeps most of the material underneath: a gentler blend keeps reacting
            // piles readable instead of turning them into flat neon.
            base = ((br + (int) ((tr - br) * 0.55F)) << 16)
                    | ((bg + (int) ((tg - bg) * 0.55F)) << 8)
                    | (bb + (int) ((tb - bb) * 0.55F));
        }
        int r = (base >> 16) & 255, g = (base >> 8) & 255, b = base & 255;
        if (id != Voxels.VOID) {
            float boost = stained ? 1.40F : 1.35F;
            float br = (r + g + b) / 3.0F;
            r = (int) Math.max(0, Math.min(255, br + (r - br) * boost));
            g = (int) Math.max(0, Math.min(255, br + (g - br) * boost));
            b = (int) Math.max(0, Math.min(255, br + (b - br) * boost));
        }
        
        // Element-specific personality: give each element unique characteristics beyond heat tint
        if (id == Voxels.VOID) {
            // Void eats light and heat - always dark, never glowing orange.
            r = 8; g = 4; b = 16;
        } else if (Voxels.isEnergy(id)) {
            // Each energy type reads as a different element, and its colour shifts hard by temperature:
            // cold (<0C) = frozen/charged, warm (300-800C) = excited, hot (>800C) = white-hot burst.
            int stage = t >= 800.0F ? 2 : t >= 300.0F ? 1 : t < 0.0F ? -1 : 0;
            int er, eg, eb;
            if (id == Voxels.PHOTON) {
                // yellow -> orange flare -> white-gold
                if (stage < 0) { er = 120; eg = 180; eb = 255; }
                else if (stage == 0) { er = 255; eg = 235; eb = 90; }
                else if (stage == 1) { er = 255; eg = 150; eb = 30; }
                else { er = 255; eg = 250; eb = 210; }
            } else if (id == Voxels.BLUE_PHOTON) {
                // cyan -> electric blue -> white-blue
                if (stage < 0) { er = 40; eg = 255; eb = 220; }
                else if (stage == 0) { er = 70; eg = 140; eb = 255; }
                else if (stage == 1) { er = 30; eg = 80; eb = 255; }
                else { er = 210; eg = 235; eb = 255; }
            } else if (id == Voxels.RED_PHOTON) {
                // deep red -> crimson flare -> white-red
                if (stage < 0) { er = 180; eg = 40; eb = 255; }
                else if (stage == 0) { er = 255; eg = 55; eb = 55; }
                else if (stage == 1) { er = 255; eg = 20; eb = 20; }
                else { er = 255; eg = 210; eb = 210; }
            } else if (id == Voxels.NEUTRON) {
                // pale silver -> lime-green radiation -> blinding white-green
                if (stage < 0) { er = 170; eg = 210; eb = 255; }
                else if (stage == 0) { er = 210; eg = 220; eb = 235; }
                else if (stage == 1) { er = 120; eg = 255; eb = 90; }
                else { er = 230; eg = 255; eb = 230; }
            } else if (id == Voxels.ELECTRON) {
                // blue -> violet arc -> white-violet
                if (stage < 0) { er = 60; eg = 255; eb = 255; }
                else if (stage == 0) { er = 70; eg = 140; eb = 255; }
                else if (stage == 1) { er = 170; eg = 60; eb = 255; }
                else { er = 245; eg = 220; eb = 255; }
            } else if (id == Voxels.PROTON) {
                // red -> magenta-hot -> white-magenta
                if (stage < 0) { er = 255; eg = 120; eb = 180; }
                else if (stage == 0) { er = 255; eg = 80; eb = 80; }
                else if (stage == 1) { er = 255; eg = 40; eb = 200; }
                else { er = 255; eg = 225; eb = 245; }
            } else {
                // Fallback for any other energy-like id.
                if (stage < 0) { er = 140; eg = 200; eb = 255; }
                else if (stage == 0) { er = 255; eg = 255; eb = 180; }
                else if (stage == 1) { er = 255; eg = 160; eb = 60; }
                else { er = 255; eg = 255; eb = 255; }
            }
            // Small per-voxel flicker so explosions don't look flat.
            int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
            float flicker = 0.85F + 0.15F * (((h >>> 16) & 255) / 255.0F);
            r = (int) (er * flicker);
            g = (int) (eg * flicker);
            b = (int) (eb * flicker);
        } else if (id == Voxels.GRAVITY) {
            // A violet well with rings crawling inward. The renderer calls this every frame for GRAV,
            // so the field reads as alive instead of a static grey cloud.
            float dx = (x & 15) - 7.5F, dy = (y & 15) - 7.5F, dz = (z & 15) - 7.5F;
            float radial = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            float wave = 0.5F + 0.5F * (float) Math.sin(time * 6.0F - radial * 1.35F
                    + (x * 13 + y * 7 + z * 17) * 0.11F);
            r = (int) lerp(82, 196, wave);
            g = (int) lerp(30, 96, wave);
            b = (int) lerp(142, 255, wave);
        } else if (id == Voxels.FLAME && tint != 0) {
            // Flame-test colours: a tinted flame burns in the metal's hue instead of orange.
            float f = 0.6F + 0.4F * (float) Math.sin(time * 6.0F + (x + y) * 0.7F);
            r = Math.min(255, (int) (((tint >> 16) & 255) * (0.8F + 0.3F * f)));
            g = Math.min(255, (int) (((tint >> 8) & 255) * (0.8F + 0.3F * f)));
            b = Math.min(255, (int) ((tint & 255) * (0.8F + 0.3F * f)));
            float ad = ageDim(id, life);
            r = (int) (r * ad); g = (int) (g * ad); b = (int) (b * ad);
        } else if (id == Voxels.NEON) {
            if (tint != 0) {
                // Struck neon keeps the colour it settled on: no animation over it any more.
                r = (tint >> 16) & 255;
                g = (tint >> 8) & 255;
                b = tint & 255;
            } else {
                float f = 0.5F + 0.5F * (float) Math.sin(time * 2.0F + (x + z) * 0.3F);
                r = 255;
                g = (int) lerp(90, 165, f);
                b = (int) lerp(25, 70, f);
            }
        } else if (id == Voxels.XENON) {
            float f = 0.5F + 0.5F * (float) Math.sin(time * 1.6F + (x + z) * 0.3F);
            r = (int) lerp(185, 240, f);
            g = (int) lerp(210, 248, f);
            b = 255;
        } else if (id == Voxels.FIREWORKS_POWDER && rainbow != VoxelSim.RAINBOW_NONE) {
            // Raden (Japanese mother-of-pearl inlay): iridescent nacre bands.
            float drift = rainbow == VoxelSim.RAINBOW_ACTIVE
                    ? time * cfg.fireworkRainbowSpeed * 2.4F : 0.0F;
            int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
            float p = drift + ((h & 1023) / 1023.0F) * 6.28318F + (x + y * 0.7F + z * 0.3F) * 0.35F;
            float ir = 0.55F + 0.45F * (float) Math.sin(p);
            float ig = 0.55F + 0.45F * (float) Math.sin(p + 2.094F);
            float ib = 0.55F + 0.45F * (float) Math.sin(p + 4.188F);
            float pearl = 0.75F + 0.25F * (float) Math.sin(p * 1.7F + ((h >>> 10) & 15) * 0.2F);
            r = (int) (lerp(120, 255, ir) * pearl);
            g = (int) (lerp(120, 255, ig) * pearl);
            b = (int) (lerp(140, 255, ib) * pearl);
        } else if (id == Voxels.EXOTIC && rainbow != VoxelSim.RAINBOW_NONE) {
            float drift = rainbow == VoxelSim.RAINBOW_ACTIVE
                    ? time * cfg.exoticRainbowSpeed : 0.0F;
            int c = hsb(drift + (((x * 13 + y * 7 + z * 17) & 255) / 255.0F), 0.55F, 1.0F);
            r = (c >> 16) & 255; g = (c >> 8) & 255; b = c & 255;
        } else if (rainbow != VoxelSim.RAINBOW_NONE && Voxels.rainbowVoxel(id)) {
            float drift = rainbow == VoxelSim.RAINBOW_ACTIVE ? time * 0.8F : 0.0F;
            int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
            float hue = drift + ((h & 1023) / 1023.0F);
            float sat = 0.70F;
            float val = id == Voxels.BISMUTH ? 0.45F : 0.95F; // bismuth: dark rainbow
            int c = hsb(hue, sat, val);
            r = (c >> 16) & 255; g = (c >> 8) & 255; b = c & 255;
        } else if (id == Voxels.SMOKE && tint == 0) {
            int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
            int c = hsb(((h >>> 8) & 255) / 255.0F
                            + time * cfg.smokeHueSpeed,
                    0.10F + 0.22F * (((h >>> 16) & 255) / 255.0F), 0.62F);
            r = (c >> 16) & 255; g = (c >> 8) & 255; b = c & 255;
            // Soot cooling (Fedkiw): hot fresh smoke reads warm grey-orange; as the voxel
            // cools and ages it darkens toward grey (age LUT by remaining-life fraction).
            if (t > 150.0F) {
                float wk = Math.min(1.0F, (t - 150.0F) / 400.0F);
                r = (int) lerp(r, Math.min(255, r + 70), wk * 0.5F);
                g = (int) lerp(g, Math.min(255, g + 25), wk * 0.5F);
                b = (int) (b * (1.0F - wk * 0.4F));
            }
            float ad = ageDim(id, life);
            r = (int) (r * ad); g = (int) (g * ad); b = (int) (b * ad);
        } else if (id == Voxels.ACID) {
            // Universal-indicator tinting: strong acid reads red (per-element, quantized).
            r = (int) lerp(r, 216, 0.45F);
            g = (int) lerp(g, 20, 0.45F);
            b = (int) lerp(b, 10, 0.45F);
        } else if (id == Voxels.BASE) {
            // Strong alkali reads violet on universal indicator.
            r = (int) lerp(r, 148, 0.45F);
            g = (int) lerp(g, 30, 0.45F);
            b = (int) lerp(b, 211, 0.45F);
        } else if (id == Voxels.TRITIUM) {
            // Chemiluminescence: fixed blue glow independent of temperature (decay excitation).
            float f = 0.8F + 0.25F * (float) Math.sin(time * 1.4F + (x + y) * 0.3F);
            g = (int) (g * f);
            b = Math.min(255, (int) (b * f) + 30);
        } else if (id == Voxels.GLOW) {
            // Chemiluminescent warm self-glow: emitter-fixed hue, slow intensity pulse.
            float f = 0.85F + 0.3F * (float) Math.sin(time * 1.8F + (x + y) * 0.3F);
            r = Math.min(255, (int) (r * f) + 20);
            g = Math.min(255, (int) (g * f) + 30);
            b = Math.min(255, (int) (b * f));
        } else if (id == Voxels.WARP) {
            int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
            float f = ((h >>> 24) & 255) / 255.0F;
            r = 18 + 12 * (int) f;
            g = 3 + 6 * (int) f;
            b = 34 + 20 * (int) f;
        } else if (Voxels.radioactive(id)) {
            // Radioactive voxels use unique decay shimmer: uranium/plutonium pool, polonium sparkles
            int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
            float f = 0.75F + 0.25F * (float) Math.sin(time * 2.1F + x * 0.7F + y * 1.1F + z * 0.9F);
            if (id == Voxels.URANIUM || id == Voxels.POLONIUM) {
                // Uranium/Polonium: deep green with purple undertones when "decaying"
                float decay = ((h >> 8) & 255) / 255.0F;
                r = (int) lerp(140, 60, decay * f);
                g = (int) lerp(200, 30, decay * f);
                b = (int) lerp(80, 180, decay * f);
            } else if (id == Voxels.PLUTONIUM) {
                // Plutonium: blue-purple with bright flashes when "hot"
                float decay = ((h >>> 8) & 255) / 255.0F;
                r = (int) lerp(40, 60, f);
                g = (int) lerp(80, 130, f);
                b = Math.min(255, (int) ((b + 120 * f) * (1.0F - decay)));
            } else { // Thorium: gold-yellow with subtle shimmer
                float shine = ((h >> 16) & 255) / 255.0F;
                r = (int) lerp(210, 240, shine);
                g = (int) lerp(170, 200, shine * f);
                b = (int) lerp(90, 110, shine);
            }
        } else if (id == Voxels.FISH) {
            // Playful tropical fish: bright stripes that shimmer as it swims.
            int stripe = Math.floorMod(x * 3 + y * 5 + z * 2 + (int) (time * 4.0F), 4);
            int rr; int gg; int bb;
            switch (stripe) {
                case 0 -> { rr = 255; gg = 140; bb = 60; }   // coral orange
                case 1 -> { rr = 80; gg = 220; bb = 255; }   // aqua
                case 2 -> { rr = 255; gg = 220; bb = 90; }   // sunny yellow
                default -> { rr = 180; gg = 90; bb = 255; }  // violet fin
            }
            float pulse = 0.85F + 0.15F * (float) Math.sin(time * 2.2F + x * 0.7F + z * 0.5F);
            r = Math.max(0, Math.min(255, (int) (rr * pulse)));
            g = Math.max(0, Math.min(255, (int) (gg * pulse)));
            b = Math.max(0, Math.min(255, (int) (bb * pulse)));
        } else if (id == Voxels.STEAM) {
            // Lifecycle dimming only (age LUT); steam keeps its pale blue base at any age.
            float ad = ageDim(id, life);
            r = (int) (r * ad); g = (int) (g * ad); b = (int) (b * ad);
        } else if (id == Voxels.FLAME) {
            // Soot emission (Fedkiw): flame colour follows soot temperature via the blackbody
            // LUT instead of a fixed orange - cool base deep orange, hot core yellow-white.
            // Minimum blend keeps the 700C air floor reading as flame, not dull red.
            int bb = blackBody(t);
            float k = Math.max(0.35F, heatBlendK(t));
            r = (int) lerp(r, (bb >> 16) & 255, k);
            g = (int) lerp(g, (bb >> 8) & 255, k);
            b = (int) lerp(b, bb & 255, k);
            r = Math.min(255, r + cfg.fireGlowR);
            g = Math.min(255, g + cfg.fireGlowG);
            b = Math.min(255, b + cfg.fireGlowB);
            // Oxy-fuel tier: at/above 1600C the flame is premixed/sootless and reads blue-white
            // (CH/C2 band emission), not soot orange. Blend in by temperature.
            if (t >= 1600.0F) {
                float ok = smoothstep(1600.0F, 1900.0F, t);
                r = (int) lerp(r, 120, ok * 0.85F);
                g = (int) lerp(g, 190, ok * 0.85F);
                b = (int) lerp(b, 255, ok * 0.90F);
            }
            float ad = ageDim(id, life);
            r = (int) (r * ad); g = (int) (g * ad); b = (int) (b * ad);
        } else if (Voxels.molten(id) || Voxels.isFireElement(id)) {
            r = Math.min(255, r + cfg.fireGlowR);
            g = Math.min(255, g + cfg.fireGlowG);
            b = Math.min(255, b + cfg.fireGlowB);
        } else if (t > 90.0F) {
            boolean waterLike = id == Voxels.WATER_ELEMENT || id == Voxels.DISTILLED_WATER || id == Voxels.BUBBLE_WATER
                    || id == Voxels.HEAVY_WATER || id == Voxels.SALTWATER || id == Voxels.STEAM;
            if (waterLike) {
                // Keep water/steam blue when superheated/boiling (no white bleach).
                float k = Math.min(1.0F, (t - 90.0F) / 500.0F);
                r = (int) lerp(r, 70, k * 0.35F);
                g = (int) lerp(g, 150, k * 0.45F);
                b = (int) lerp(b, 255, k * 0.70F);
            } else {
                // Blackbody blend (vendian LUT): hot matter takes the thermal-radiation colour
                // over its base, fully by ~1500C. Replaces the old saturation/glow fudge.
                float k = heatBlendK(t);
                if (k > 0.0F) {
                    int bb = blackBody(t);
                    r = (int) lerp(r, (bb >> 16) & 255, k);
                    g = (int) lerp(g, (bb >> 8) & 255, k);
                    b = (int) lerp(b, bb & 255, k);
                }
            }
        } else if (t < 0.0F) {
            // Wider cold palette: cyan -> deep blue/violet depending on element hash.
            float k = Math.min(1.0F, -t / 140.0F);
            int coldHue = ((x * 73856093) ^ (y * 19349663) ^ (z * 83492791)) & 3;
            int cr = coldHue == 0 ? 120 : coldHue == 1 ? 90 : 150;
            int cg = coldHue == 2 ? 170 : 220;
            int cb = 255;
            r = (int) lerp(r, cr, 0.35F + k * 0.55F);
            g = (int) lerp(g, cg, 0.25F + k * 0.55F);
            b = (int) lerp(b, cb, 0.25F + k * 0.65F);
        }
        if (Voxels.lightEmission(id) > 0) {
            r = Math.min(255, r + 26);
            g = Math.min(255, g + 26);
            b = Math.min(255, b + 26);
        }
        
        // Element-specific personality beyond heat tint:
        // Powders: texture variation based on element type (dirt/stone/rust vs wood/sawdust vs metal)
        // Metals: subtle reflections based on surface polish level
        // Liquids: slight gradient for viscosity indication
        // Gases: scattering effects from particle density
        
        int grain = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
        float tone = ((grain >>> 14) & 255) / 255.0F;
        float spread = Math.max(0.0F, cfg.colorVariation);
        Voxels.K kind = Voxels.kind(id);
        // Liquids get a quarter of the per-voxel tone spread: full powder noise on a liquid body
        // reads as a mottled soup instead of one transparent volume.
        float shade = kind == Voxels.K.LIQUID
                ? 1.0F + (tone - 0.5F) * 0.5F * spread
                : 1.0F + (tone - 0.5F) * 2.0F * spread;
        r *= shade;
        g *= shade;
        b *= shade;
        // Add element-specific personality based on element properties
        float grainAmp = cfg.colorVariation;
        
        if (kind == Voxels.K.POWDER) {
            // Powders have distinctive surface characteristics: dirt/stone have noise, metals shine, wood has organic patterns
            int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
            float texture = ((h >> 14) & 255) / 255.0F;
            
            // Dirt/stone/rust type: rough, uneven surface
            if (id == Voxels.DIRT || id == Voxels.STONE || id == Voxels.RUST_POWDER || 
                id == Voxels.COAL_DUST || id == Voxels.SAWDUST) {
                float variation = 1.0F + texture * 0.6F;
                r *= Math.max(0.7F, variation);
                g *= Math.max(0.7F, variation);
                b *= Math.max(0.7F, variation);
            }
            // Wood types: organic patterns with slight greenish/brownish undertones
            else if (id == Voxels.WOOD || id == Voxels.LEAF) {
                float var = 1.0F + texture * 0.4F;
                r *= Math.min(1.8F, var); g *= Math.min(1.8F, var); b *= Math.min(1.8F, var);
            }
            // Powder/organic matter: subtle speckles from noise
            else if (id == Voxels.BROKEN_VIBRANIUM || id == Voxels.EXOTIC) {
                float noise = ((h >> 24) & 255) / 255.0F;
                r *= lerp(1.0F, 1.3F, noise);
            }
        } else if (kind == Voxels.K.LIQUID) {
            // Liquids: one gentle brightness wave instead of per-channel hue swings. The old
            // red/green/blue sine offsets shifted hue per voxel, which turned water into
            // teal-and-orange patches.
            boolean calm = id == Voxels.WATER_ELEMENT || id == Voxels.BOYLE
                    || id == Voxels.DISTILLED_WATER || id == Voxels.SALTWATER
                    || id == Voxels.BUBBLE_WATER || id == Voxels.HEAVY_WATER;
            float f = 0.5F + 0.5F * (float) Math.sin(time * 1.2F + (x + z) * 0.05F + y * 0.02F);
            float k = (calm ? 0.05F : 0.12F) * (Voxels.molten(id) ? 1.4F : 1.0F);
            r *= 1.0F - k * f;
            g *= 1.0F - k * f;
            b *= 1.0F + k * 0.4F * f;
        } else if (kind == Voxels.K.GAS) {
            // Gases: particles scatter light differently, with speed affecting brightness
            float density = Math.max(0, cfg.voxelDensity);
            r *= lerp(1.0F, 1.4F + speed * 0.2F, density / 300.0F);
        } else if (kind == Voxels.K.STATIC) {
            // Static elements: solid surface with material-specific highlights
            float hue = ((grain >>> 8) & 255) / 255.0F;
            float phase = time * 0.5F + x * 0.02F + y * 0.01F;
            float shine = Math.max(0, cfg.staticShininess);
            r += Math.sin(phase * 3F + hue * 0.4F) * 10 * shine;
        }
        
        // Pressure and motion effects (common to all elements)
        float pStrength = Math.max(0.0F, cfg.pressureColorStrength);
        // Quantize before colouring: the pressure solve oscillates a few units every step on
        // settled pools, which repainted them at solve rate (flicker read as vibration).
        float pq = Math.round(pressure / 5.0F) * 5.0F;
        float p = Math.max(-1.0F, Math.min(1.0F, pq / 60.0F)) * pStrength;
        r += p * 25.0F;
        g += p * 20.0F;
        b += p * 10.0F;
        
        // Creatures have their own palettes (plumage, fish stripes): the rainbow velocity tint
        // used to flash odd green over them, so it is skipped for animal voxels. Ordinary matter
        // is skipped too: a hue-cycling tint on a pale element reads as an opal shimmer, which is
        // not what stone, salt or calcium should do. Only energy particles keep it.
        boolean creature = id == Voxels.BIRD || id == Voxels.FISH
                || Voxels.isWormSegment(id) || Voxels.isAntSegment(id);
        float vStrength = (creature || !Voxels.isEnergy(id)) ? 0.0F
                : Math.max(0.0F, cfg.velocityColorStrength);
        float v = Math.min(1.0F, speed / 6.0F) * vStrength;
        if (v > 0.01F) {
            int vh = (x * 1103515245) ^ (y * 12345) ^ (z * 31337);
            float vhue = time * 1.8F + speed * 0.35F + ((vh & 255) / 255.0F);
            int vc = hsb(vhue, 0.85F, 1.0F);
            float vr = ((vc >> 16) & 255), vg = ((vc >> 8) & 255), vb = vc & 255;
            float blend = Math.min(0.75F, v * 0.9F);
            r = (int) (lerp(r, vr, blend) + v * 30.0F);
            g = (int) (lerp(g, vg, blend) + v * 30.0F);
            b = (int) (lerp(b, vb, blend) + v * 30.0F);
        }

        // Stained/dyed voxels get a subtle wet-paint sheen so the stain reads as intentional.
        if (stained) {
            int sh = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
            float sheen = 0.88F + 0.12F * (float) Math.sin(time * 2.2F + (sh & 255) * 0.05F);
            float hi = ((sh >>> 8) & 255) / 255.0F;
            r = (int) (r * sheen + hi * 18.0F);
            g = (int) (g * sheen + ((sh >>> 16) & 255) / 255.0F * 18.0F);
            b = (int) (b * sheen + (1.0F - hi) * 18.0F);
        }

        // Party mode: hue-shift everything over time (pure sandbox fun).
        if (ClientSimState.partyPalette) {
            float hue = (time * 0.6F + (x + y + z) * 0.02F) % 1.0F;
            if (hue < 0.0F) hue += 1.0F;
            int pc = hsb(hue, 0.80F, 0.95F);
            r = (int) lerp(r, (pc >> 16) & 255, 0.70F);
            g = (int) lerp(g, (pc >> 8) & 255, 0.70F);
            b = (int) lerp(b, pc & 255, 0.70F);
        }

        // Thermal analysis view: cold stops below the Draper point, vendian blackbody above it.
        if (ClientSimState.thermalView) {
            float n = Math.max(0.0F, Math.min(1.0F, (t + 100.0F) / 1700.0F));
            float[][] stops = {
                    {0.00F, 20, 40, 140},    // deep cold blue
                    {0.25F, 0, 180, 220},    // cyan
                    {0.50F, 240, 220, 40},   // yellow
                    {0.75F, 240, 70, 20},    // red
                    {1.00F, 255, 255, 255}   // white hot
            };
            for (int si = 0; si < stops.length - 1; si++) {
                if (n > stops[si + 1][0]) continue;
                float k = (n - stops[si][0]) / Math.max(1.0E-4F, stops[si + 1][0] - stops[si][0]);
                r = (int) lerp(stops[si][1], stops[si + 1][1], k);
                g = (int) lerp(stops[si][2], stops[si + 1][2], k);
                b = (int) lerp(stops[si][3], stops[si + 1][3], k);
                break;
            }
            float tk = smoothstep(527.0F, 900.0F, t);
            if (tk > 0.0F) {
                int bb = blackBody(t);
                r = (int) lerp(r, (bb >> 16) & 255, tk);
                g = (int) lerp(g, (bb >> 8) & 255, tk);
                b = (int) lerp(b, bb & 255, tk);
            }
        }

        return (Math.max(0, Math.min(255, (int) r)) << 16)
                | (Math.max(0, Math.min(255, (int) g)) << 8)
                | Math.max(0, Math.min(255, (int) b));
    }

    /**
     * True when {@link #fastColor} for this voxel depends on wall-clock time: liquid
     * brightness wave, static shine (when enabled), stained sheen, rainbow drift, party
     * palette, and the named animated branches (gravity well, xenon, tritium, glow,
     * fish stripes, neon, smoke hue drift, radioactive shimmer). Everything else is a
     * pure function of the quantized inputs (temp bucket, pressure bucket, life bucket,
     * tint, speed bucket) the renderer keys its colour cache on.
     */
    public static boolean timeAnimated(int id, byte rainbow, int tint) {
        if (ClientSimState.partyPalette) return true;
        if (tint != 0 && id != Voxels.VOID) return true; // stained sheen (also tinted flame/neon)
        if (rainbow == VoxelSim.RAINBOW_ACTIVE
                && (Voxels.rainbowVoxel(id) || id == Voxels.FIREWORKS_POWDER || id == Voxels.EXOTIC)) return true;
        Voxels.K kind = Voxels.kind(id);
        if (kind == Voxels.K.LIQUID) return true;
        if (kind == Voxels.K.STATIC && tuning().staticShininess > 0.0F) return true;
        return id == Voxels.GRAVITY || id == Voxels.XENON || id == Voxels.TRITIUM || id == Voxels.GLOW
                || id == Voxels.FISH || id == Voxels.NEON || id == Voxels.SMOKE
                || Voxels.radioactive(id);
    }

    public static int color(int id, float t, int x, int y, int z, float time) {
        int base = Voxels.color(id);
        float r = (base >> 16) & 255, g = (base >> 8) & 255, b = base & 255;

        int h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
        h ^= h >>> 13;
        h *= 0x5bd1e995;
        h ^= h >>> 15;
        // liquids get a much flatter colour so their surfaces read as one smooth sheet
        float noiseAmp = Voxels.kind(id) == Voxels.K.LIQUID ? 0.05F : 0.16F;
        float noise = 1.0F + (((h & 255) / 255.0F) - 0.5F) * noiseAmp;
        float phase = time * 0.35F + (h & 1023) * 0.017F;

        // Every smoke speck gets its own drifting hue from its world position: soot grey, warm ash,
        // cool haze and pale vapour all mingle instead of one flat grey cloud.
        if (id == Voxels.SMOKE) {
            float hue = ((h >>> 8) & 255) / 255.0F;
            float sat = 0.10F + 0.22F * (((h >>> 16) & 255) / 255.0F);
            float bright = 0.34F + 0.34F * (((h >>> 24) & 255) / 255.0F)
                    + 0.08F * (float) Math.sin(phase * 1.7F);
            int smoke = hsb(hue, sat, Math.max(0.18F, Math.min(0.82F, bright)));
            r = (smoke >> 16) & 255; g = (smoke >> 8) & 255; b = smoke & 255;
        } else if (id == Voxels.GRAVITY) {
            // Violet, inward-crawling rings. Kept in the slow colour path too for any other renderer.
            float dx = (x & 15) - 7.5F, dy = (y & 15) - 7.5F, dz = (z & 15) - 7.5F;
            float radial = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            float f = 0.5F + 0.5F * (float) Math.sin(time * 6.0F - radial * 1.35F + (h & 15) * 0.4F);
            r = lerp(82, 196, f);
            g = lerp(30, 96, f);
            b = lerp(142, 255, f);
        } else if (id == Voxels.EXOTIC) {
            // Blue-white, shifting between icy cyan and pale white.
            float f = 0.5F + 0.5F * (float) Math.sin(phase * 1.9F + (h & 15) * 0.2F);
            r = lerp(150, 245, f);
            g = lerp(210, 255, f);
            b = 255;
        } else if (id == Voxels.WARP) {
            // Almost black purple: only a faint edge glimmer reveals the displacement field.
            float f = 0.5F + 0.5F * (float) Math.sin(phase * 2.4F + (h & 3));
            r = 16 + 14 * f;
            g = 3 + 6 * f;
            b = 30 + 22 * f;
        } else if (id == Voxels.FLAME) {
            float f = 0.5F + 0.5F * (float) Math.sin(phase * 3.0F);
            float flick = 0.5F + 0.5F * (float) Math.sin(phase * 9.0F + (h & 7) * 0.7F);
            r = 255;
            g = lerp(90, 245, f) * (0.88F + 0.12F * flick);
            b = lerp(15, 110, 1.0F - f) * (0.75F + 0.25F * flick);
            if (t >= 1600.0F) { r = 170; g = 220; b = 255; } // oxy tier: premixed blue-white
        } else if (id == Voxels.LAVA_ELEMENT) {
            // Slow, shallow variation: the old fast deep sine made lava visibly blink.
            float f = 0.5F + 0.5F * (float) Math.sin(phase * 0.5F);
            float crack = 0.5F + 0.5F * (float) Math.sin(phase * 0.9F + (h & 15) * 0.35F);
            r = lerp(235, 255, f);
            g = lerp(95, 165, crack);
            b = lerp(10, 45, crack * 0.45F);
        } else if (id == Voxels.PLASMA) {
            float f = 0.5F + 0.5F * (float) Math.sin(phase * 4.0F + (h & 7));
            float pulse = 0.5F + 0.5F * (float) Math.sin(phase * 10.0F + (h & 3));
            r = lerp(190, 255, f);
            g = lerp(80, 220, 1.0F - f) * (0.85F + 0.15F * pulse);
            b = lerp(230, 255, 0.5F + 0.5F * f);
        } else if (id == Voxels.SPRK) {
            float f = 0.5F + 0.5F * (float) Math.sin(phase * 12.0F + (h & 3));
            r = 255;
            g = lerp(200, 255, f);
            b = lerp(90, 220, f);
        } else if (id == Voxels.GLOWSTONE || id == Voxels.GLOW) {
            float f = 0.5F + 0.5F * (float) Math.sin(phase * 1.8F + (h & 7) * 0.2F);
            r = Math.min(255, r + 45 * f);
            g = Math.min(255, g + 35 * f);
            b = Math.min(255, b + 14 * f);
        } else if (id == Voxels.NEON) {
            // Neon discharge is a warm orange-red, not the pale grey of the raw element.
            float f = 0.5F + 0.5F * (float) Math.sin(phase * 2.0F + (h & 7) * 0.3F);
            r = 255;
            g = (int) lerp(90, 165, f);
            b = (int) lerp(25, 70, f);
        } else if (id == Voxels.XENON) {
            // Xenon lamps read as a cool, very bright blue-white.
            float f = 0.5F + 0.5F * (float) Math.sin(phase * 1.6F + (h & 7) * 0.3F);
            r = (int) lerp(185, 240, f);
            g = (int) lerp(210, 248, f);
            b = 255;
        } else if (id == Voxels.THDR) {
            float f = 0.5F + 0.5F * (float) Math.sin(phase * 8.0F + (h & 15));
            r = lerp(160, 255, f);
            g = lerp(140, 230, f);
            b = 255;
        } else if (id == Voxels.LRBD) {
            float f = 0.5F + 0.5F * (float) Math.sin(phase * 2.2F + (h & 7) * 0.3F);
            r = lerp(220, 255, f);
            g = lerp(90, 160, 1.0F - f);
            b = lerp(180, 255, f);
        } else if (id == Voxels.RUBIDIUM && t > 120.0F) {
            float f = 0.5F + 0.5F * (float) Math.sin(time * 4.0F + (x + y + z) * 0.3F);
            r = 255;
            g = (int) lerp(30, 90, f);
            b = (int) lerp(10, 40, f);
        } else if (Voxels.molten(id)) {
            float f = 0.5F + 0.5F * (float) Math.sin(phase * 2.0F + (h & 15) * 0.4F);
            if (id == Voxels.MOLTEN_COPPER) {
                r = lerp(220, 255, f);
                g = lerp(90, 180, f);
                b = lerp(10, 50, f * 0.5F);
            } else {
                // A molten voxel is visibly liquid fire: a bright rolling crust over its base metal colour.
                r = lerp(Math.min(255, r + 90), 255, f * 0.75F);
                g = lerp(Math.min(255, g + 35), 235, f * 0.55F);
                b = lerp(b, 90, f * 0.35F);
            }
        } else if (id == Voxels.ACID) {
            float f = 0.85F + 0.3F * (float) Math.sin(phase * 2.5F);
            r *= f; g *= f; b *= f;
        } else if (id == Voxels.PLUTONIUM) {
            float f = 0.75F + 0.35F * (float) Math.sin(phase * 0.8F);
            r *= f; g *= f;
            b = Math.min(255, b * (f + 0.15F));
        } else if (id == Voxels.URANIUM || id == Voxels.POLONIUM) {
            if ((h & 15) == 0 && Math.sin(phase * 4.0F) > 0.3) {
                r = 200; g = 255; b = 160;
            }
        } else if (id == Voxels.THORIUM) {
            float f = 0.85F + 0.15F * (float) Math.sin(phase * 0.6F);
            g = Math.min(255, g * f + 10);
        } else if (id == Voxels.FALLOUT || id == Voxels.RAD_STEAM) {
            float f = 0.7F + 0.3F * (float) Math.sin(phase * 2.2F);
            r = Math.min(255, r * f + 20);
            g = Math.min(255, g * f + 40);
        } else if (id == Voxels.TRITIUM || id == Voxels.DEUTERIUM) {
            float f = 0.8F + 0.25F * (float) Math.sin(phase * 1.4F);
            b = Math.min(255, b * f + 30);
            g = Math.min(255, g * f);
        } else if (id == Voxels.BISMUTH) {
            // iridescent oxide film: a slow rainbow shift with a per-voxel offset
            float k = (phase * 0.30F + (h & 255) * 0.0039F) % 1.0F;
            r = lerp(r, 120 + 130 * (float) Math.sin(k * 6.2832F), 0.65F);
            g = lerp(g, 120 + 130 * (float) Math.sin(k * 6.2832F + 2.0944F), 0.65F);
            b = lerp(b, 120 + 130 * (float) Math.sin(k * 6.2832F + 4.1888F), 0.65F);
        } else if (id == Voxels.FIREWORKS_POWDER) {
            float f = (float) Math.sin(phase * 5.0F) * 0.5F + 0.5F;
            r = lerp(r, 255, f);
            g = lerp(g, 220, f * 0.6F);
            b = lerp(b, 255, 1.0F - f);
        }

        r *= noise;
        g *= noise;
        b *= noise;

        // Pre-ignition blush
        int ig = Voxels.ignite(id);
        if (ig > 0 && t > 0.6F * ig && t < ig) {
            float k = (t - 0.6F * ig) / (0.4F * ig) * 0.55F;
            r = lerp(r, 255, k);
            g = lerp(g, 140, k);
            b = lerp(b, 30, k);
        }

        // Heat: a black-body ramp (dull red â†’ orange â†’ yellow â†’ white-hot) blended over the base colour,
        // so conducted heat reads as a smooth gradient across a surface instead of a flat tint.
        if (t > 90 && id != Voxels.FLAME && id != Voxels.HEATER && !Voxels.molten(id)
                && id != Voxels.PLASMA) {
            float k = heatBlendK(t);
            int hot = blackBody(t);
            float hr = (hot >> 16) & 255, hg = (hot >> 8) & 255, hb = hot & 255;
            r = lerp(r, hr, k);
            g = lerp(g, hg, k);
            b = lerp(b, hb, k);
        }
        // Cold: pale cyan that deepens into frost below freezing
        if (t < 8 && id != Voxels.ICE) {
            float k = Math.min(0.6F, (8 - t) / 60.0F);
            r = lerp(r, t < 0 ? 200 : 160, k);
            g = lerp(g, 210, k);
            b = lerp(b, 255, k);
        }

        // Subtle category polish (performance-safe: math only, no particles).
        if (Voxels.kind(id) == Voxels.K.LIQUID && id != Voxels.LAVA_ELEMENT && !Voxels.molten(id)) {
            float shimmer = 0.94F + 0.06F * (float) Math.sin(phase * 2.4F + (h & 15) * 0.35F);
            r *= shimmer;
            g *= shimmer;
            b = Math.min(255, b * (1.01F + 0.04F * shimmer));
        } else if (Voxels.isEnergy(id)) {
            float pulse = 0.90F + 0.10F * (float) Math.sin(phase * 6.0F + (h & 7) * 0.4F);
            r = Math.min(255, r * pulse + 8);
            g = Math.min(255, g * pulse + 8);
            b = Math.min(255, b * pulse + 8);
        } else if (Voxels.radioactive(id)) {
            float pulse = 0.92F + 0.08F * (float) Math.sin(phase * 3.0F + (h & 7) * 0.3F);
            g = Math.min(255, g * pulse + 10);
        }

        int rr = Math.max(0, Math.min(255, (int) r));
        int gg = Math.max(0, Math.min(255, (int) g));
        int bb = Math.max(0, Math.min(255, (int) b));
        return (rr << 16) | (gg << 8) | bb;
    }
}
