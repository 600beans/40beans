package com.powdercraft.block;

import com.powdercraft.PowderConfig;

/**
 * Precomputed reaction colours and reaction gates.
 *
 * <p>The old code compared every reaction pair with ~30 {@code pair()} checks on every successful
 * reaction, then blended a fresh colour per particle. That was cheap per call but added up across a
 * busy field. This table trades about 2 MB of RAM for O(1) lookups: base pair colours are rebuilt only
 * on config reload, then a 32-step temperature-shaded palette is generated for every ordered pair.</p>
 */
final class ReactionTable {
    /** Voxels.count() already includes AIR at id 0, so valid ids are 0..count-1. */
    private static final int STRIDE = Voxels.count();
    private static final int BUCKETS = 32;
    private static final float MIN_T = -120.0F;
    private static final float MAX_T = 1200.0F;

    private static final int[] BASE = new int[STRIDE * STRIDE];
    private static final int[] SHADED = new int[STRIDE * STRIDE * BUCKETS];
    private static final boolean[] EXTRA = new boolean[STRIDE];
    private static volatile float saturation = 1.0F;

    static {
        refresh();
    }

    /** Rebuild the palette after a config reload; per-reaction lookups stay O(1). */
    static synchronized void refresh() {
        saturation = Math.max(0.0F, PowderConfig.REACTION_COLOR_SATURATION.get().floatValue());
        for (int i = 0; i < EXTRA.length; i++) EXTRA[i] = false;
        int count = Voxels.count();
        for (int a = 0; a < STRIDE; a++) {
            for (int b = 0; b < STRIDE; b++) {
                // Same hue offset for (a,b) and (b,a), different between pairs.
                int hash = (Math.min(a, b) * 73 + Math.max(a, b) * 151) & 255;
                int base = vivid(saturate(baseFor(a, b)), (hash / 255.0F - 0.5F) * 0.24F);
                BASE[a * STRIDE + b] = base;
                for (int bucket = 0; bucket < BUCKETS; bucket++) {
                    float t = MIN_T + (bucket + 0.5F) * (MAX_T - MIN_T) / BUCKETS;
                    SHADED[(a * STRIDE + b) * BUCKETS + bucket] = vivid(shade(base, t), 0.0F);
                }
            }
        }

        // Named pairs keep their recognisable flash. Unnamed pairs keep the generated mix above, so a
        // reaction between any two elements now gets its own colour instead of falling back to one hue.
        put(Voxels.WATER_ELEMENT, Voxels.FLAME, 0xE8F4FF);
        put(Voxels.WATER_ELEMENT, Voxels.LAVA_ELEMENT, 0xB8C8D8);
        put(Voxels.WATER_ELEMENT, Voxels.ICE, 0x9FE6FF);
        put(Voxels.WATER_ELEMENT, Voxels.SNOW, 0xB9E9FF);
        put(Voxels.WATER_ELEMENT, Voxels.RIME, 0xA8DFFF);
        put(Voxels.WATER_ELEMENT, Voxels.GRAVITY, 0x66CCFF);
        put(Voxels.WATER_ELEMENT, Voxels.OIL, 0x9B8CFF);
        put(Voxels.WATER_ELEMENT, Voxels.STEAM, 0xD8ECFF);
        put(Voxels.SMOKE, Voxels.WATER_ELEMENT, 0xB0B8C8);
        put(Voxels.SMOKE, Voxels.FLAME, 0x6A5A50);
        put(Voxels.SMOKE, Voxels.ACID, 0x9BFF5A);
        put(Voxels.SMOKE, Voxels.BLUE_PHOTON, 0x8AA6FF);
        put(Voxels.GUNPOWDER, Voxels.FLAME, 0xFFC857);
        put(Voxels.COAL_DUST, Voxels.FLAME, 0xFF7A33);
        put(Voxels.OIL, Voxels.FLAME, 0xFFB347);
        put(Voxels.NAPALM, Voxels.FLAME, 0xFF5A10);
        put(Voxels.WAX, Voxels.FLAME, 0xFFE0A0);
        put(Voxels.WOOD, Voxels.FLAME, 0xFFA050);
        put(Voxels.THERMITE, Voxels.FLAME, 0xFFF2C0);
        put(Voxels.THERMITE, Voxels.IRON, 0xFFF2C0);
        put(Voxels.ACID, Voxels.IRON, 0x9CFF3C);
        put(Voxels.ACID, Voxels.COPPER, 0x9CFF3C);
        put(Voxels.ACID, Voxels.GOLD, 0xFFE86A);
        put(Voxels.ACID, Voxels.STEEL, 0x9CFF3C);
        put(Voxels.ACID, Voxels.TIN, 0xC8E8FF);
        put(Voxels.ACID, Voxels.FLAME, 0x8CFF2A);
        put(Voxels.ACID, Voxels.WATER_ELEMENT, 0xC8FF8A);
        put(Voxels.ACID, Voxels.SALT, 0x8CE8B4);
        put(Voxels.IRON, Voxels.OXYGEN, 0xC35A2A);
        put(Voxels.IRON, Voxels.RUST_POWDER, 0xC35A2A);
        put(Voxels.IRON, Voxels.COAL_DUST, 0x8C8C96);
        put(Voxels.ICE, Voxels.FLAME, 0xAEECFF);
        put(Voxels.SALT, Voxels.ICE, 0xDDEEFF);
        put(Voxels.SALT, Voxels.SNOW, 0xDDEEFF);
        put(Voxels.VIBRANIUM, Voxels.HEATER, 0x00FFD0);
        put(Voxels.VIBRANIUM, Voxels.PHOTON, 0x00FFD0);
        put(Voxels.VIBRANIUM, Voxels.VOID, 0x00FFD0);
        put(Voxels.VIBRANIUM, Voxels.BROKEN_VIBRANIUM, 0x66FFE8);
        put(Voxels.BROKEN_VIBRANIUM, Voxels.HEATER, 0x66FFF0);
        put(Voxels.BROKEN_VIBRANIUM, Voxels.PHOTON, 0x66FFF0);
        put(Voxels.GLOWSTONE, Voxels.WATER_ELEMENT, 0xFFE9A0);
        put(Voxels.GLOWSTONE, Voxels.REDSTONE, 0xFFC24A);
        put(Voxels.REDSTONE, Voxels.ELECTRON, 0xFF3B2E);
        put(Voxels.REDSTONE, Voxels.PHOTON, 0xFF3B2E);
        put(Voxels.STEEL, Voxels.LAVA_ELEMENT, 0xC0D0E0);
        put(Voxels.REFINED_OBSIDIAN, Voxels.VOID, 0x8A4CFF);
        put(Voxels.COAL_DUST, Voxels.SALT, 0xAFB8C8);
        put(Voxels.GUNPOWDER, Voxels.SALT, 0xD6C2A0);
        put(Voxels.RUST_POWDER, Voxels.COAL_DUST, 0xB4552E);
        put(Voxels.COAL_DUST, Voxels.WAX, 0x6B5A3E);
        put(Voxels.WATER_ELEMENT, Voxels.WAX, 0xFFF0C8);
        put(Voxels.CLAY, Voxels.LAVA_ELEMENT, 0xD98B5F);
        put(Voxels.CLAY, Voxels.WATER_ELEMENT, 0xB79A78);
        put(Voxels.CLAY, Voxels.SAND_ELEMENT, 0xC98A5A);
        put(Voxels.SAND_ELEMENT, Voxels.LAVA_ELEMENT, 0xFFD9A0);
        put(Voxels.WATER_ELEMENT, Voxels.GLOW, 0xADC9FF);
        put(Voxels.NITRATE, Voxels.CLAY, 0xE8D8A8);
        put(Voxels.GLASS, Voxels.WATER_ELEMENT, 0xBFE8F0);
        put(Voxels.WOOD, Voxels.STONE, 0x7A6248);
        put(Voxels.HYDROGEN, Voxels.OXYGEN, 0x9FE8FF);
        put(Voxels.HYDROGEN, Voxels.PHOTON, 0xFFE8A0);
        put(Voxels.DEUTERIUM, Voxels.NEUTRON, 0x66FFD0);
        put(Voxels.NEUTRON, Voxels.GLASS, 0x66AAFF);
        put(Voxels.NEUTRON, Voxels.DISTILLED_WATER, 0x7CFF6A);
        put(Voxels.PLASMA, Voxels.WATER_ELEMENT, 0xD070FF);
        put(Voxels.PLASMA, Voxels.STEEL, 0xFF70C0);
        put(Voxels.NEUTRON, Voxels.PLUTONIUM, 0x7CFF6A);
        put(Voxels.URANIUM, Voxels.NEUTRON, 0x8CFF5A);
        put(Voxels.CAUS, Voxels.POISON_GAS, 0x9CFF5A);
        put(Voxels.CAUS, Voxels.RFRG, 0x72D2D4);
        put(Voxels.CAUS, Voxels.IRON, 0x8CFF3C);
        put(Voxels.RFRG, Voxels.DEUT_COND, 0x9CE0FF);
        put(Voxels.CLST, Voxels.WATER_ELEMENT, 0xD8B8A8);
        put(Voxels.CLST, Voxels.NITROGLYCERIN, 0xFFC857);
        put(Voxels.YEST, Voxels.DYST, 0xEEDCB4);
        put(Voxels.DYST, Voxels.FLAME, 0xC8B090);
        put(Voxels.DUST, Voxels.FLAME, 0xFFD8A0);
        put(Voxels.WARP, Voxels.IRON, 0x2A0838);
        put(Voxels.WARP, Voxels.ELECTRON, 0x7A3CFF);
        put(Voxels.WIFI, Voxels.ELECTRON, 0x40FFA0);
        put(Voxels.WIFI, Voxels.SPRK, 0xB0FF60);
        put(Voxels.WIFI, Voxels.BRMT, 0xA07050);
        put(Voxels.DRAY, Voxels.ELECTRON, 0xFFD0FF);
        put(Voxels.CRAY, Voxels.ELECTRON, 0xA0FFA0);
        put(Voxels.ARAY, Voxels.ELECTRON, 0xFFA040);
        put(Voxels.BRAY, Voxels.ELECTRON, 0xFF9A30);
        put(Voxels.EMP, Voxels.WIFI, 0x9CC8FF);
        put(Voxels.EMP, Voxels.ELECTRON, 0x66AAFF);
        put(Voxels.VIBRANIUM, Voxels.EXOTIC, 0xB8F4FF);
        put(Voxels.CATALYST, Voxels.VIBRANIUM, 0x40FFB0);
        put(Voxels.BREL, Voxels.EXOTIC, 0xD8EEFF);
        put(Voxels.BRMT, Voxels.THERMITE, 0xC08050);
        put(Voxels.GOLD, Voxels.NEUTRON, 0xFFE86A);
        put(Voxels.HYDROGEN, Voxels.DIESEL, 0x9FE8FF);
        put(Voxels.NEUTRON, Voxels.NITROGLYCERIN, 0xD8C070);
        put(Voxels.CO2, Voxels.DRY_ICE, 0xD8ECF4);
        put(Voxels.PLANT, Voxels.CO2, 0x7CFF6A);
        // 1.1.0 chemistry: each named pair keeps a recognisable flash instead of a generic average.
        put(Voxels.LITHIUM, Voxels.WATER_ELEMENT, 0xFFE8A0);
        put(Voxels.RUBIDIUM, Voxels.WATER_ELEMENT, 0xFFA060);
        put(Voxels.SODIUM, Voxels.WATER_ELEMENT, 0xFFF0B0);
        put(Voxels.GUNPOWDER, Voxels.SPRK, 0xFFD060);
        put(Voxels.LIQUID_OXYGEN, Voxels.FLAME, 0xAEE8FF);
        put(Voxels.OXYGEN, Voxels.OZONE, 0xB090FF);
        put(Voxels.HEAVY_WATER, Voxels.NEUTRON, 0x9CFFE0);
        put(Voxels.ELECTRON, Voxels.WATER_ELEMENT, 0x7CB8FF);
        put(Voxels.SPONGE, Voxels.WATER_ELEMENT, 0xE0D0A0);
        put(Voxels.SOAP, Voxels.VIRUS, 0xF0E8B0);
        put(Voxels.PLATINUM, Voxels.HYDROGEN, 0xD8F0FF);
        put(Voxels.PLATINUM, Voxels.DIESEL, 0xB0D8FF);
        put(Voxels.ALUMINUM, Voxels.RUST_POWDER, 0xFFF2C0);
        put(Voxels.GRAVITON, Voxels.STONE, 0xB060FF);
        put(Voxels.GRAVITY_BOMB, Voxels.IRON, 0x7040C0);
        put(Voxels.EXOTIC_GRAY, Voxels.IRON, 0xA8A8B8);

        // Expanded reaction set: compression, relaxation, household chemistry and acid digestion.
        // These are all existing element ids; the colours keep each new law visually distinct.
        put(Voxels.CARBON, Voxels.DMND, 0xB8D8FF);
        put(Voxels.OZONE, Voxels.OXYGEN, 0xA8D8FF);
        put(Voxels.SPONGE, Voxels.STEAM, 0xD8E0C0);
        put(Voxels.SOAP, Voxels.WATER_ELEMENT, 0xE8F0FF);
        put(Voxels.RUST_POWDER, Voxels.ACID, 0xA8FF4A);
        put(Voxels.GOO_SLIME, Voxels.ACID, 0x8CFF4A);
        put(Voxels.BLOOD, Voxels.ACID, 0xC83C5A);
        put(Voxels.SPRK, Voxels.GLASS, 0xFFF0B0);

        // Added contact reactions: each pair gets a distinct flash instead of a generic blend.
        put(Voxels.STEAM, Voxels.ICE, 0xBFEFFF);
        put(Voxels.STEAM, Voxels.RIME, 0xA8DFFF);
        put(Voxels.STEAM, Voxels.DRY_ICE, 0xD0F0FF);
        put(Voxels.STEAM, Voxels.GLASS, 0xC8E8F0);
        put(Voxels.WATER_ELEMENT, Voxels.IRON, 0xFFB070);
        put(Voxels.WATER_ELEMENT, Voxels.COPPER, 0xFF9A50);
        put(Voxels.WATER_ELEMENT, Voxels.GOLD, 0xFFE0A0);
        put(Voxels.WATER_ELEMENT, Voxels.TIN, 0xC8E0FF);
        put(Voxels.WATER_ELEMENT, Voxels.STEEL, 0xA0D8F0);
        put(Voxels.WATER_ELEMENT, Voxels.TUNGSTEN, 0xFFC890);
        put(Voxels.YEST, Voxels.GLUCOSE, 0xFFE8A0);
        put(Voxels.MYCELIUM, Voxels.TRUNK, 0x8CCF70);
        put(Voxels.MYCELIUM, Voxels.LEAF, 0x9CE878);
        put(Voxels.MUSHROOM, Voxels.WOOD, 0xC07050);
        put(Voxels.PHOTON, Voxels.REDSTONE, 0xFF5A3C);
        put(Voxels.PHOTON, Voxels.GLOWSTONE, 0xFFE8A0);
        put(Voxels.PHOTON, Voxels.GLASS, 0x8AC8FF);

        setExtra(Voxels.IRON, Voxels.RUST_POWDER, Voxels.MOLTEN_TUNGSTEN, Voxels.SAND_ELEMENT,
                Voxels.SALT, Voxels.SNOW, Voxels.NITRATE, Voxels.COAL_DUST, Voxels.SAWDUST,
                Voxels.WOOD, Voxels.DIESEL, Voxels.POISON_GAS, Voxels.FOG, Voxels.ISOTOPE,
                Voxels.CAUS, Voxels.RFRG, Voxels.CLST, Voxels.DUST, Voxels.DYST, Voxels.YEST,
                Voxels.WARP, Voxels.WIFI, Voxels.DMND, Voxels.DRAY, Voxels.CRAY, Voxels.ARAY,
                Voxels.BRAY, Voxels.EMP, Voxels.SPRK, Voxels.GPMP, Voxels.DEUT_COND,
                Voxels.DRY_ICE, Voxels.BREL, Voxels.BRMT, Voxels.EXOTIC, Voxels.VIBRANIUM,
                Voxels.CATALYST, Voxels.GOLD, Voxels.TIN, Voxels.STEAM, Voxels.PLANT,
                Voxels.LITHIUM, Voxels.RUBIDIUM, Voxels.SODIUM, Voxels.CARBON, Voxels.HEAVY_WATER,
                Voxels.LIQUID_OXYGEN, Voxels.OZONE, Voxels.SPONGE, Voxels.SOAP, Voxels.VIRUS,
                Voxels.BROKEN_ELECTRONIC, Voxels.GRAVITON, Voxels.GRAVITY_BOMB,
                Voxels.EXOTIC_GRAY, Voxels.GLUCOSE, Voxels.ALUMINUM, Voxels.ALUMINA,
                Voxels.GOO_SLIME, Voxels.BLOOD);
    }

    /** Each fire-type element keeps its own hue when it reacts, so sparks read as the cause, not grey. */
    private static int fireBase(int id) {
        if (id == Voxels.FLAME) return 0xFF9A30;
        if (id == Voxels.LAVA_ELEMENT) return 0xFF5A18;
        if (id == Voxels.NAPALM) return 0xFF6A10;
        if (id == Voxels.PLASMA) return 0xD070FF;
        if (id == Voxels.FIREWORKS_POWDER) return 0xDD66FF;
        if (id == Voxels.FUSE) return 0xFFC060;
        if (id == Voxels.THERMITE) return 0xFFF2C0;
        if (id == Voxels.GLOWSTONE) return 0xFFE9A0;
        if (id == Voxels.SPRK) return 0xB0FF60;
        return Voxels.color(id);
    }

    private static int baseFor(int a, int b) {
        if (a <= 0) return b > 0 ? Voxels.color(b) : 0xFFFFFF;
        if (b <= 0) return Voxels.color(a);
        int ca, cb;
        if (Voxels.isFireElement(a) || Voxels.isFireElement(b)) {
            int fire = Voxels.isFireElement(a) ? a : b;
            int other = fire == a ? b : a;
            ca = fireBase(fire);
            cb = Voxels.color(other);
            float w = Math.max(0.0F, Math.min(1.0F,
                    PowderConfig.FIRE_REACTION_COLOR_WEIGHT.get().floatValue()));
            int fr = (ca >> 16) & 255, fg = (ca >> 8) & 255, fb = ca & 255;
            int or = (cb >> 16) & 255, og = (cb >> 8) & 255, ob = cb & 255;
            ca = ((int) (fr * w + or * (1.0F - w)) << 16)
                    | ((int) (fg * w + og * (1.0F - w)) << 8)
                    | (int) (fb * w + ob * (1.0F - w));
            cb = ca;
        } else {
            ca = Voxels.color(a);
            cb = Voxels.color(b);
        }
        int r = (((ca >> 16) & 255) + ((cb >> 16) & 255)) / 2;
        int g = (((ca >> 8) & 255) + ((cb >> 8) & 255)) / 2;
        int bl = ((ca & 255) + (cb & 255)) / 2;
        // A tiny pair-specific nudge makes even unnamed reactions distinct without noisy per-tick maths.
        int n = (a * 37 + b * 91) & 255;
        r = (r + n / 5) & 255;
        g = (g + ((n >> 3) & 31)) & 255;
        bl = (bl + ((n >> 6) & 15)) & 255;
        return (r << 16) | (g << 8) | bl;
    }

    /** Push a colour away from grey without changing its hue, using the config snapshot. */
    private static int saturate(int rgb) {
        float strength = saturation;
        if (!(strength > 0.0F)) return rgb;
        // Staining should read clearly even at default config.
        strength = Math.max(strength, 1.35F);
        int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
        float grey = (r + g + b) / 3.0F;
        r = clamp((int) (grey + (r - grey) * strength));
        g = clamp((int) (grey + (g - grey) * strength));
        b = clamp((int) (grey + (b - grey) * strength));
        return (r << 16) | (g << 8) | b;
    }

    /** Shifts hue and keeps enough saturation that a flash never reads as white or grey. */
    static int vivid(int rgb, float hueShift) {
        float[] hsb = java.awt.Color.RGBtoHSB((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255, null);
        // Near-grey inputs have no real hue, so borrow one from the colour value itself.
        float hue = hsb[1] < 0.12F ? ((rgb * 31) & 255) / 255.0F : hsb[0];
        float sat = Math.max(0.78F, hsb[1]);
        float bright = Math.max(0.62F, Math.min(1.0F, hsb[2] * 1.05F));
        return java.awt.Color.HSBtoRGB(hue + hueShift, Math.min(1.0F, sat), bright) & 0xFFFFFF;
    }

    private static int clamp(int v) { return Math.max(0, Math.min(255, v)); }

    private static void put(int a, int b, int rgb) {
        if (a <= 0 || b <= 0 || a >= STRIDE || b >= STRIDE) return;
        int color = vivid(saturate(rgb), 0.0F);
        int baseIndex = a * STRIDE + b;
        BASE[baseIndex] = color;
        BASE[b * STRIDE + a] = color;
        for (int bucket = 0; bucket < BUCKETS; bucket++) {
            float t = MIN_T + (bucket + 0.5F) * (MAX_T - MIN_T) / BUCKETS;
            int shaded = vivid(shade(color, t), 0.0F);
            SHADED[baseIndex * BUCKETS + bucket] = shaded;
            SHADED[(b * STRIDE + a) * BUCKETS + bucket] = shaded;
        }
    }

    private static void setExtra(int... ids) {
        for (int id : ids) if (id > 0 && id < STRIDE) EXTRA[id] = true;
    }

    private static int shade(int base, float t) {
        if (t > 90.0F) {
            float k = Math.min(0.28F, (t - 90.0F) / 1400.0F);
            return blend(base, blackBody(t), k);
        }
        if (t < 8.0F) {
            float k = Math.min(0.3F, (8.0F - t) / 100.0F);
            return blend(base, t < 0 ? 0xC8D2FF : 0xA0D2FF, k);
        }
        return base;
    }

    private static int blackBody(float t) {
        float r, g, b;
        if (t < 500.0F) {
            float k = Math.max(0.0F, (t - 90.0F) / 410.0F);
            r = lerp(90, 255, k); g = lerp(10, 90, k); b = 0;
        } else if (t < 900.0F) {
            float k = (t - 500.0F) / 400.0F;
            r = 255; g = lerp(90, 210, k); b = lerp(0, 60, k);
        } else {
            float k = Math.min(1.0F, (t - 900.0F) / 500.0F);
            r = 255; g = lerp(210, 255, k); b = lerp(60, 255, k);
        }
        return ((int) r << 16) | ((int) g << 8) | (int) b;
    }

    private static float lerp(float a, float b, float k) { return a + (b - a) * k; }

    private static int blend(int a, int b, float k) {
        float ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        float br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        int r = (int) lerp(ar, br, k), g = (int) lerp(ag, bg, k), bl = (int) lerp(ab, bb, k);
        return (Math.max(0, Math.min(255, r)) << 16)
                | (Math.max(0, Math.min(255, g)) << 8)
                | Math.max(0, Math.min(255, bl));
    }

    static int tint(int a, int b) {
        if (a < 0 || a >= STRIDE || b < 0 || b >= STRIDE) return 0;
        return BASE[a * STRIDE + b];
    }

    static int color(int a, int b, float t) {
        if (a < 0 || a >= STRIDE) a = 0;
        if (b < 0 || b >= STRIDE) b = 0;
        int bucket = (int) ((t - MIN_T) * BUCKETS / (MAX_T - MIN_T));
        if (bucket < 0) bucket = 0;
        else if (bucket >= BUCKETS) bucket = BUCKETS - 1;
        return SHADED[(a * STRIDE + b) * BUCKETS + bucket];
    }

    static boolean extraCandidate(int id) {
        return id > 0 && id < STRIDE && EXTRA[id];
    }

    private ReactionTable() {}
}
