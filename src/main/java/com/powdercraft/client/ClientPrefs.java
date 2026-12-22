package com.powdercraft.client;

import com.powdercraft.PowderConfig;
import com.powdercraft.block.VoxelBlockEntity;
import com.powdercraft.block.Voxels;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/**
 * Client-side preferences for the in-game settings screen. They are written to a tiny properties
 * file with an atomic move instead of rewriting the Forge TOML at runtime: the TOML watcher could
 * read a half-written config and crash the game with a duplicate-table parse error.
 */
public final class ClientPrefs {
    private static final Path FILE = FMLPaths.CONFIGDIR.get().resolve("powdercraft-client.properties");
    private static boolean loaded;

    private ClientPrefs() {}

    /** Reads the saved preferences once and applies them over the config defaults. */
    public static void loadAndApply() {
        if (loaded) return;
        loaded = true;
        Properties p = new Properties();
        if (Files.isRegularFile(FILE)) {
            try (InputStream in = Files.newInputStream(FILE)) { p.load(in); } catch (IOException ignored) {}
        }
        try {
            String v = p.getProperty("fallSpeed");
            if (v != null) {
                double d = Double.parseDouble(v);
                PowderConfig.FALL_SPEED_MULTIPLIER.set(Math.max(PowderConfig.FALL_SPEED_MIN,
                        Math.min(PowderConfig.FALL_SPEED_MAX, d)));
            }
            String t = p.getProperty("tps");
            if (t != null) {
                applyTps(Integer.parseInt(t));
            }
            String ss = p.getProperty("simStride");
            if (ss != null) PowderConfig.SIM_STRIDE.set(Integer.parseInt(ss));
            String mr = p.getProperty("meshRefreshMs");
            if (mr != null) PowderConfig.RENDER_REFRESH_MS.set(Integer.parseInt(mr));
            String mp = p.getProperty("maxPixelsPerBlock");
            if (mp != null) PowderConfig.MAX_RENDER_PIXELS_PER_BLOCK.set(Integer.parseInt(mp));
            String qb = p.getProperty("quadsPerFrame");
            if (qb != null) PowderConfig.MAX_DRAWN_QUADS_PER_FRAME.set(Integer.parseInt(qb));
            String sec = p.getProperty("secondaryPercent");
            if (sec != null) PowderConfig.RENDER_SECONDARY_FRACTION.set(Integer.parseInt(sec) / 100.0D);
            String vs = p.getProperty("voxelSizePercent");
            if (vs != null) ClientSimState.voxelSize = Math.max(1.0F, Math.min(3.0F, Integer.parseInt(vs) / 100.0F));
            String smooth = p.getProperty("smoothingPercent");
            if (smooth != null) ClientSimState.interpScale = Math.max(0.0F, Math.min(2.0F, Integer.parseInt(smooth) / 100.0F));
            String ai = p.getProperty("airInterval");
            if (ai != null) PowderConfig.AIR_STEP_INTERVAL.set(Integer.parseInt(ai));
            String pri = p.getProperty("pressureInterval");
            if (pri != null) PowderConfig.PRESSURE_STEP_INTERVAL.set(Integer.parseInt(pri));
            String rxn = p.getProperty("reactionBudget");
            if (rxn != null) PowderConfig.MAX_REACTIONS_PER_STEP.set(Integer.parseInt(rxn));
            String em = p.getProperty("brushEmission");
            if (em != null) PowderConfig.BRUSH_EMISSION.set(Math.max(0.05D, Math.min(1.0D, Integer.parseInt(em) / 100.0D)));
            String fc = p.getProperty("fallStepCap");
            if (fc != null) PowderConfig.FALL_STEP_CAP.set(Math.max(1, Math.min(64, Integer.parseInt(fc))));
            String ssc = p.getProperty("speedScale");
            if (ssc != null) PowderConfig.SPEED_SCALE.set(Math.max(1, Math.min(100, Integer.parseInt(ssc))));
            String mpass = p.getProperty("motionPasses");
            if (mpass != null) PowderConfig.MOTION_PASSES.set(Math.max(1, Math.min(8, Integer.parseInt(mpass))));
            String sc = p.getProperty("sprayCadence");
            if (sc != null) PowderConfig.SPRAY_CADENCE.set(Math.max(1, Math.min(6, Integer.parseInt(sc))));
            String ls = p.getProperty("liquidSpreadSpeed");
            if (ls != null) {
                PowderConfig.LIQUID_SPREAD_SPEED.set(Math.max(0, Math.min(300, Integer.parseInt(ls))));
            } else {
                // Legacy "liquidFlow" (0..5 passes): migrate onto the percent scale (4 -> 200).
                String lf = p.getProperty("liquidFlow");
                if (lf != null) PowderConfig.LIQUID_SPREAD_SPEED.set(Math.max(0, Math.min(300, Integer.parseInt(lf) * 50)));
            }
            String sts = p.getProperty("streamSpeed");
            if (sts != null) PowderConfig.STREAM_SPEED.set(Math.max(1, Math.min(8, Integer.parseInt(sts))));
            String chem = p.getProperty("chemistryPasses");
            if (chem != null) PowderConfig.CHEMISTRY_PASSES.set(Math.max(1, Math.min(4, Integer.parseInt(chem))));
            String sync = p.getProperty("syncInterval");
            if (sync != null) PowderConfig.BLOCK_SYNC_INTERVAL_TICKS.set(Math.max(1, Math.min(40, Integer.parseInt(sync))));
            String spt = p.getProperty("syncsPerTick");
            if (spt != null) PowderConfig.SYNCS_PER_TICK.set(Math.max(1, Math.min(64, Integer.parseInt(spt))));
            String g = p.getProperty("gravity");
            if (g != null) PowderConfig.GRAVITY_ENABLED.set(Boolean.parseBoolean(g));
            String a = p.getProperty("air");
            if (a != null) PowderConfig.AIR_SIMULATION.set(Boolean.parseBoolean(a));
            String bg = p.getProperty("background");
            if (bg != null) ClientSimState.atomizerBackground = Math.max(0, Math.min(2, Integer.parseInt(bg)));
            // Visual effects deliberately start OFF every launch; only their in-game toggles enable them.
            // Voxel style is also not persisted: every launch starts in ONE FACE mode.
        } catch (RuntimeException ignored) {
            // A corrupt line just falls back to the config defaults.
        }
        // Migrate entries still at an OLD default to the new defaults; anything else counts as a
        // deliberate customization and is preserved.
        if (PowderConfig.SPEED_SCALE.get() == 50) PowderConfig.SPEED_SCALE.set(PowderConfig.SPEED_SCALE_DEFAULT);
        if (PowderConfig.MOTION_PASSES.get() == 2 && PowderConfig.MOTION_PASSES_DEFAULT == 1) {
            PowderConfig.MOTION_PASSES.set(PowderConfig.MOTION_PASSES_DEFAULT);
        }
        // Older default pairs that were superseded: only bare defaults migrate, deliberate
        // customizations (any other value) are preserved.
        if (PowderConfig.VERTICAL_FALL_PERCENT.get() == 400) PowderConfig.VERTICAL_FALL_PERCENT.set(PowderConfig.VERTICAL_FALL_DEFAULT);
        if (PowderConfig.LIQUID_SPEED_PERCENT.get() == 100) PowderConfig.LIQUID_SPEED_PERCENT.set(PowderConfig.LIQUID_SPEED_DEFAULT);
        org.slf4j.LoggerFactory.getLogger("powdercraft").info(
                "Runtime motion settings: particleDelayTicks={} motionPasses={} simulationPasses={} speedScale={}%"
                        + " verticalFallPercent={}% fallSpeedMultiplier={} fallStepCap={} motionSmoothness={} liquidSpeedPercent={}%",
                PowderConfig.PARTICLE_DELAY.get(), PowderConfig.MOTION_PASSES.get(),
                PowderConfig.SIMULATION_PASSES_PER_STEP.get(), PowderConfig.SPEED_SCALE.get(),
                PowderConfig.VERTICAL_FALL_PERCENT.get(), PowderConfig.FALL_SPEED_MULTIPLIER.get(),
                PowderConfig.FALL_STEP_CAP.get(), PowderConfig.MOTION_SMOOTHNESS.get(),
                PowderConfig.LIQUID_SPEED_PERCENT.get());
        Voxels.refreshFallSpeed();
        try { VoxelBlockEntity.refreshTuning(); } catch (Throwable ignored) {}
        try { VoxelBlockEntity.refreshTuning(); } catch (Throwable ignored) {}
        try { VoxelRenderer.refreshTuning(); } catch (Throwable ignored) {}
    }

    // Custom preset (index 3) storage: the user's own slider values, captured when leaving
    // preset 3 and restored when returning to it. Persisted in the properties file.
    public static int customVoxel = 150;
    public static int customMotion = 200;
    public static int customTps = 10;
    public static int customFallCap = 30;
    public static int customEmission = 20;
    public static int customLiquid = PowderConfig.LIQUID_SPREAD_SPEED_DEFAULT;
    public static boolean customInitialized;

    /** Tier-2 (full smooth) values, also used to seed/reset the custom slot. */
    public static void setCustomToTier2() {
        customVoxel = 150;
        customMotion = PowderConfig.MOTION_SMOOTHNESS_DEFAULT;
        customTps = 10;
        customFallCap = PowderConfig.FALL_STEP_CAP_DEFAULT;
        customEmission = (int) Math.round(PowderConfig.BRUSH_EMISSION_DEFAULT * 100.0D);
        customLiquid = PowderConfig.LIQUID_SPREAD_SPEED_DEFAULT;
        customInitialized = true;
    }

    /** Applies a quality tier's slider values to the live config/state (no widgets involved). */
    public static void applyPresetStatics(int tier) {
        if (tier == 3) return; // custom: user's saved slider values stand as-is
        ClientSimState.voxelSize = 1.50F;
        ClientSimState.interpScale = 0.10F; // locked: >~10% renders sim churn as vibration
        PowderConfig.MOTION_SMOOTHNESS.set(PowderConfig.MOTION_SMOOTHNESS_DEFAULT);
        applyTps(10);
        PowderConfig.FALL_STEP_CAP.set(PowderConfig.FALL_STEP_CAP_DEFAULT);
        PowderConfig.BRUSH_EMISSION.set(PowderConfig.BRUSH_EMISSION_DEFAULT);
        PowderConfig.LIQUID_SPREAD_SPEED.set(PowderConfig.LIQUID_SPREAD_SPEED_DEFAULT);
    }

    /**
     * Delay/passes pair whose rate (20 * passes / delay) is closest to the wanted TPS. The old
     * formula rounded the delay first, so e.g. 30 TPS silently became 40. A tiny search over the
     * whole 20x12 space always finds the nearest real rate.
     */
    private static int[] bestPair(int target) {
        int want = Math.max(1, Math.min(240, target));
        int bestDelay = 1, bestPasses = 1;
        double bestErr = Double.MAX_VALUE;
        for (int delay = 1; delay <= 20; delay++) {
            for (int passes = 1; passes <= 12; passes++) {
                double rate = 20.0D * passes / delay;
                double err = Math.abs(Math.log(rate / want));
                if (err < bestErr) { bestErr = err; bestDelay = delay; bestPasses = passes; }
            }
        }
        return new int[]{bestDelay, bestPasses};
    }

    /** The real TPS the current delay/passes settings produce. */
    public static int currentTps() {
        int delay = Math.max(1, PowderConfig.PARTICLE_DELAY.get());
        int passes = Math.max(1, PowderConfig.SIMULATION_PASSES_PER_STEP.get());
        return Math.round(20.0F * passes / delay);
    }

    /** The nearest achievable TPS for a slider target, without changing anything. */
    public static int quantizedTps(int target) {
        int[] pair = bestPair(target);
        return Math.round(20.0F * pair[1] / pair[0]);
    }

    /** Applies the nearest achievable TPS and returns the real rate. */
    public static int applyTps(int target) {
        int[] pair = bestPair(target);
        PowderConfig.PARTICLE_DELAY.set(pair[0]);
        PowderConfig.SIMULATION_PASSES_PER_STEP.set(pair[1]);
        Voxels.refreshFallSpeed();
        return Math.round(20.0F * pair[1] / pair[0]);
    }

    /** Writes the current settings atomically so a crash mid-write cannot corrupt the file. */
    public static void save() {
        Properties p = new Properties();
        p.setProperty("fallSpeed", Double.toString(PowderConfig.FALL_SPEED_MULTIPLIER.get()));
        p.setProperty("tps", Integer.toString(currentTps()));
        p.setProperty("simStride", Integer.toString(PowderConfig.SIM_STRIDE.get()));
        p.setProperty("meshRefreshMs", Integer.toString(PowderConfig.RENDER_REFRESH_MS.get()));
        p.setProperty("maxPixelsPerBlock", Integer.toString(PowderConfig.MAX_RENDER_PIXELS_PER_BLOCK.get()));
        p.setProperty("quadsPerFrame", Integer.toString(PowderConfig.MAX_DRAWN_QUADS_PER_FRAME.get()));
        p.setProperty("secondaryPercent", Integer.toString(Math.round(PowderConfig.RENDER_SECONDARY_FRACTION.get().floatValue() * 100.0F)));
        p.setProperty("voxelSizePercent", Integer.toString(Math.round(ClientSimState.voxelSize * 100.0F)));
        p.setProperty("smoothingPercent", Integer.toString(Math.round(ClientSimState.interpScale * 100.0F)));
        p.setProperty("airInterval", Integer.toString(PowderConfig.AIR_STEP_INTERVAL.get()));
        p.setProperty("pressureInterval", Integer.toString(PowderConfig.PRESSURE_STEP_INTERVAL.get()));
        p.setProperty("reactionBudget", Integer.toString(PowderConfig.MAX_REACTIONS_PER_STEP.get()));
        p.setProperty("brushEmission", Integer.toString(Math.round(PowderConfig.BRUSH_EMISSION.get().floatValue() * 100.0F)));
        p.setProperty("fallStepCap", Integer.toString(PowderConfig.FALL_STEP_CAP.get()));
        p.setProperty("speedScale", Integer.toString(PowderConfig.SPEED_SCALE.get()));
        p.setProperty("motionPasses", Integer.toString(PowderConfig.MOTION_PASSES.get()));
        p.setProperty("sprayCadence", Integer.toString(PowderConfig.SPRAY_CADENCE.get()));
        p.setProperty("liquidSpreadSpeed", Integer.toString(PowderConfig.LIQUID_SPREAD_SPEED.get()));
        p.setProperty("streamSpeed", Integer.toString(PowderConfig.STREAM_SPEED.get()));
        p.setProperty("chemistryPasses", Integer.toString(PowderConfig.CHEMISTRY_PASSES.get()));
        p.setProperty("syncInterval", Integer.toString(PowderConfig.BLOCK_SYNC_INTERVAL_TICKS.get()));
        p.setProperty("syncsPerTick", Integer.toString(PowderConfig.SYNCS_PER_TICK.get()));
        p.setProperty("gravity", Boolean.toString(PowderConfig.GRAVITY_ENABLED.get()));
        p.setProperty("air", Boolean.toString(PowderConfig.AIR_SIMULATION.get()));
        p.setProperty("background", Integer.toString(ClientSimState.atomizerBackground));
        p.setProperty("qualityPreset", Integer.toString(PowderConfig.QUALITY_PRESET));
        if (customInitialized) {
            p.setProperty("customVoxel", Integer.toString(customVoxel));
            p.setProperty("customMotion", Integer.toString(customMotion));
            p.setProperty("customTps", Integer.toString(customTps));
            p.setProperty("customFallCap", Integer.toString(customFallCap));
            p.setProperty("customEmission", Integer.toString(customEmission));
            p.setProperty("customLiquid", Integer.toString(customLiquid));
        }
        try {
            Files.createDirectories(FILE.getParent());
            Path tmp = FILE.resolveSibling(FILE.getFileName() + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp)) {
                p.store(out, "Powdercraft client preferences");
            }
            try {
                Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {}
    }
}
