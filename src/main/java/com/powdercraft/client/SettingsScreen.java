package com.powdercraft.client;

import com.powdercraft.PowderConfig;
import com.powdercraft.block.VoxelBlockEntity;
import com.powdercraft.block.VoxelSim;
import com.powdercraft.block.Voxels;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/** In-game physics switches; all numeric tuning still lives in the common config file. */
public class SettingsScreen extends Screen {
    private final Screen parent;
    /** Debug mode (opened by the debug stick): shows every slider. Normal settings hides them. */
    private final boolean debug;
    private Button pauseButton;
    private static final int CYAN = 0xFF00D4FF;
    private static final int PW = 268;
    private static final int PH = 330;
    private static final int ROW_GAP = 26;
    private static final int VIEW_TOP = 32;
    private static final int VIEW_BOTTOM_MARGIN = 60;

    /** Every scrollable row and its unscrolled y offset inside the panel. */
    private final List<AbstractWidget> rows = new ArrayList<>();
    private final List<Integer> rowY = new ArrayList<>();
    private int scroll;
    private int maxScroll;
    private boolean draggingBar;

    public SettingsScreen(Screen parent) {
        this(parent, false);
    }

    public SettingsScreen(Screen parent, boolean debug) {
        super(PowdercraftFonts.translate("screen.powdercraft.settings"));
        this.parent = parent;
        this.debug = debug;
    }

    @Override public boolean isPauseScreen() { return false; }

    private <T extends AbstractWidget> T row(T widget, int baseY) {
        addRenderableWidget(widget);
        rows.add(widget);
        rowY.add(baseY);
        return widget;
    }

    // Slider references kept for the debug panel's live rows.
    private IntSlider voxelSlider, motionSlider, fallCapSlider, emissionSlider, liquidSpreadSlider;
    private IntSlider delaySlider, passesSlider;
    private TpsSlider tpsSlider;

    /** Toggle row. (The toDefault parameter is retained for call-site compatibility but unused:
     *  defaults now come from the quality preset at the top, not per-row rewind buttons.) */
    private void toggleSetting(int px, int py, int y, java.util.function.Supplier<Component> label,
                               Runnable toggle, Runnable toDefault) {
        Button b = row(Button.builder(label.get(), btn -> { toggle.run(); btn.setMessage(label.get()); })
                .bounds(px + 12, py + y, PW - 24, 22).build(), y);
    }

    /** Slider row with a trailing reset button that restores the shipped default. */
    private IntSlider sliderRow(int px, int py, int y, String label, String desc, int min, int max,
                                boolean log, int initial, int def, java.util.function.IntConsumer setter) {
        IntSlider s = new IntSlider(px + 12, py + y, PW - 24 - 26, 22, label, desc, min, max, log, initial, setter);
        row(s, y);
        row(Button.builder(Component.literal("R"), b -> s.resetTo(def))
                .bounds(px + PW - 36, py + y, 22, 22).build(), y);
        return s;
    }

    /** Live-config slider with an explicit default (used for scaled double values). */
    private IntSlider dbg(int px, int py, int y, String label, String desc, int min, int max,
                     boolean log, int initial, int def, java.util.function.IntConsumer setter) {
        return sliderRow(px, py, y, label, desc, min, max, log, initial, def, v -> {
            setter.accept(v);
            applyLiveTuning();
        });
    }

    /** Live-config slider bound directly to an IntValue: default and setter come from the spec. */
    private IntSlider dbgCfg(int px, int py, int y, String label, String desc, int min, int max,
                        boolean log, net.minecraftforge.common.ForgeConfigSpec.IntValue cfg) {
        return dbg(px, py, y, label, desc, min, max, log, cfg.get(), cfg.getDefault(), cfg::set);
    }

    /** Rebuild every config snapshot so a slider change takes effect on the next sim step. */
    private static void applyLiveTuning() {
        Voxels.refreshFallSpeed();
        VoxelBlockEntity.refreshTuning();
        VoxelSim.refreshTuning();
        VoxelRenderer.refreshTuning();
        VoxelColors.refreshTuning();
        VoxelRenderer.invalidateAll();
    }

    @Override
    protected void init() {
        int px = (width - PW) / 2, py = (height - PH) / 2;
        int y = VIEW_TOP;
        if (!debug) {
            toggleSetting(px, py, y, SettingsScreen::gravityLabel,
                    () -> { PowderConfig.GRAVITY_ENABLED.set(!PowderConfig.GRAVITY_ENABLED.get()); VoxelSim.refreshTuning(); },
                    () -> { PowderConfig.GRAVITY_ENABLED.set(true); VoxelSim.refreshTuning(); });
            y += ROW_GAP;
            toggleSetting(px, py, y, SettingsScreen::gravOrbitLabel,
                    () -> PowderConfig.GRAV_BLOB_DISK_ORBIT.set(!PowderConfig.GRAV_BLOB_DISK_ORBIT.get()),
                    () -> PowderConfig.GRAV_BLOB_DISK_ORBIT.set(false));
            y += ROW_GAP;
            toggleSetting(px, py, y, SettingsScreen::airLabel,
                    () -> PowderConfig.AIR_SIMULATION.set(!PowderConfig.AIR_SIMULATION.get()),
                    () -> PowderConfig.AIR_SIMULATION.set(true));
            y += ROW_GAP;
            toggleSetting(px, py, y, SettingsScreen::bloomLabel,
                    () -> {
                        ClientSimState.bloomLevel = (ClientSimState.bloomLevel + 1) % 4;
                        ClientSimState.bloomEnabled = ClientSimState.bloomLevel > 0;
                        if (!ClientSimState.bloomEnabled) ClientSimState.flareEnabled = false;
                    },
                    () -> { ClientSimState.bloomLevel = 0; ClientSimState.bloomEnabled = false; ClientSimState.flareEnabled = false; });
            y += ROW_GAP;
            toggleSetting(px, py, y, SettingsScreen::flareLabel,
                    () -> ClientSimState.flareEnabled = !ClientSimState.flareEnabled,
                    () -> ClientSimState.flareEnabled = false);
            y += ROW_GAP;
            toggleSetting(px, py, y, () -> viewLabel("3D bloom orb", ClientSimState.bloom3D),
                    () -> ClientSimState.bloom3D = !ClientSimState.bloom3D,
                    () -> ClientSimState.bloom3D = false);
            y += ROW_GAP;
            // Analysis views and eye candy, directly under bloom.
            toggleSetting(px, py, y, () -> viewLabel("Thermal view", ClientSimState.thermalView),
                    () -> { ClientSimState.thermalView = !ClientSimState.thermalView; VoxelRenderer.invalidateAll(); },
                    () -> { ClientSimState.thermalView = false; VoxelRenderer.invalidateAll(); });
            y += ROW_GAP;

            toggleSetting(px, py, y, () -> viewLabel("Field grid", ClientSimState.fieldGrid),
                    () -> ClientSimState.fieldGrid = !ClientSimState.fieldGrid,
                    () -> ClientSimState.fieldGrid = false);
            y += ROW_GAP;
            toggleSetting(px, py, y, () -> viewLabel("Motion trails", ClientSimState.motionTrails),
                    () -> ClientSimState.motionTrails = !ClientSimState.motionTrails,
                    () -> ClientSimState.motionTrails = false);
            y += ROW_GAP;
            toggleSetting(px, py, y, () -> viewLabel("Dithered dissolve", ClientSimState.ditherDissolve),
                    () -> ClientSimState.ditherDissolve = !ClientSimState.ditherDissolve,
                    () -> ClientSimState.ditherDissolve = false);
            y += ROW_GAP;
            toggleSetting(px, py, y, () -> viewLabel("Heat shimmer", ClientSimState.heatShimmer),
                    () -> ClientSimState.heatShimmer = !ClientSimState.heatShimmer,
                    () -> ClientSimState.heatShimmer = false);
            y += ROW_GAP;
            toggleSetting(px, py, y, () -> viewLabel("Liquid sheen", ClientSimState.liquidSheen),
                    () -> ClientSimState.liquidSheen = !ClientSimState.liquidSheen,
                    () -> ClientSimState.liquidSheen = false);
            y += ROW_GAP;
            toggleSetting(px, py, y, () -> viewLabel("Party palette", ClientSimState.partyPalette),
                    () -> { ClientSimState.partyPalette = !ClientSimState.partyPalette; VoxelRenderer.invalidateAll(); },
                    () -> { ClientSimState.partyPalette = false; VoxelRenderer.invalidateAll(); });
            y += ROW_GAP;
            toggleSetting(px, py, y, () -> viewLabel("Debug overlay", ClientSimState.debugOverlay),
                    () -> ClientSimState.debugOverlay = !ClientSimState.debugOverlay,
                    () -> ClientSimState.debugOverlay = false);
            y += ROW_GAP;
            toggleSetting(px, py, y, SettingsScreen::styleLabel,
                    () -> { ClientSimState.fullBits = !ClientSimState.fullBits; VoxelRenderer.invalidateAll(); },
                    () -> { ClientSimState.fullBits = false; VoxelRenderer.invalidateAll(); });
            y += ROW_GAP;
        }
        if (debug) {
            // Hot toggles first: deep rows near the viewport edge can be visible yet inactive.
            // On/off debug switches are buttons, not 0/1 sliders (hard to hit reliably).
            toggleSetting(px, py, y, () -> viewLabel("Fast billboard", PowderConfig.RENDER_FAST_EMIT.get() == 1),
                    () -> {
                        PowderConfig.RENDER_FAST_EMIT.set(PowderConfig.RENDER_FAST_EMIT.get() == 1 ? 0 : 1);
                        applyLiveTuning();
                    },
                    () -> { PowderConfig.RENDER_FAST_EMIT.set(1); applyLiveTuning(); });
            y += ROW_GAP;
            // Dedicated ON/OFF button (the 0/1 slider was hard to hit reliably).
            toggleSetting(px, py, y, () -> viewLabel("Instanced billboards", PowderConfig.RENDER_INSTANCED.get() == 1),
                    () -> {
                        int v = PowderConfig.RENDER_INSTANCED.get() == 1 ? 0 : 1;
                        PowderConfig.RENDER_INSTANCED.set(v);
                        applyLiveTuning();
                        // Immediate feedback: the two renderers can otherwise look identical.
                        if (net.minecraft.client.Minecraft.getInstance().player != null) {
                            net.minecraft.client.Minecraft.getInstance().player.displayClientMessage(
                                    net.minecraft.network.chat.Component.literal(
                                            "Instanced billboards: " + (v == 1 ? "ON" : "OFF")), true);
                        }
                    },
                    () -> { PowderConfig.RENDER_INSTANCED.set(0); applyLiveTuning(); });
            y += ROW_GAP;
            dbgCfg(px, py, y, "Instanced texture (%)", "Per-voxel brightness variation in the instanced path (0 = off).", 0, 100, false,
                    PowderConfig.INSTANCED_TEXTURE); y += ROW_GAP;
            voxelSlider = sliderRow(px, py, y, "Voxel size (%)",
                    "How big each voxel is drawn inside its cell. Higher closes the gaps between pixels.",
                    100, 300, false, Math.round(ClientSimState.voxelSize * 100.0F), 150, v -> {
                        ClientSimState.voxelSize = v / 100.0F;
                        applyLiveTuning();
                    });
            y += ROW_GAP;
            motionSlider = sliderRow(px, py, y, "Motion smoothness (%)",
                    "How calmly voxels move themselves: gentler acceleration, longer surface rest, stickier travel directions. Higher = calmer.", 0, 300, false,
                    Math.round(Voxels.motionSmoothness() * 100.0F), PowderConfig.MOTION_SMOOTHNESS_DEFAULT, v -> {
                        PowderConfig.MOTION_SMOOTHNESS.set(v);
                        applyLiveTuning();
                    });
            y += ROW_GAP;
            fallCapSlider = sliderRow(px, py, y, "Fall cap (cells)",
                    "Most cells a voxel moves per pass. Lower = tighter, connected plumes; higher = faster.",
                    1, 64, false, PowderConfig.FALL_STEP_CAP.get(), PowderConfig.FALL_STEP_CAP_DEFAULT, v -> {
                        PowderConfig.FALL_STEP_CAP.set(v);
                        applyLiveTuning();
                    });
            y += ROW_GAP;
            tpsSlider = new TpsSlider(px + 12, py + y, PW - 24 - 26, 22);
            row(tpsSlider, y);
            row(Button.builder(Component.literal("R"), b -> tpsSlider.resetToDefault())
                    .bounds(px + PW - 36, py + y, 22, 22).build(), y);
            y += ROW_GAP;
            emissionSlider = sliderRow(px, py, y, "Emission rate (%)",
                    "How much of the brush globe the wand emits each tick. Higher = denser stream.", 5, 100, false,
                    Math.round(PowderConfig.BRUSH_EMISSION.get().floatValue() * 100.0F),
                    (int) Math.round(PowderConfig.BRUSH_EMISSION_DEFAULT * 100.0D), v -> {
                        PowderConfig.BRUSH_EMISSION.set(v / 100.0D);
                    });
            y += ROW_GAP;
            liquidSpreadSlider = sliderRow(px, py, y, "Liquid spread speed (%)",
                    "How fast settled liquids spread sideways to level out. 100 = shipped feel; 0 = no sideways spreading.", 0, 300, false,
                    PowderConfig.LIQUID_SPREAD_SPEED.get(), PowderConfig.LIQUID_SPREAD_SPEED_DEFAULT, v -> {
                        PowderConfig.LIQUID_SPREAD_SPEED.set(v);
                        applyLiveTuning();
                    });
            y += ROW_GAP;

            // ---- Live config sliders: applied to the running sim immediately, saved on exit ----
            delaySlider = dbgCfg(px, py, y, "Particle delay (ticks)", "Game ticks between simulation steps of each field.", 1, 20, false,
                    PowderConfig.PARTICLE_DELAY); y += ROW_GAP;
            passesSlider = dbgCfg(px, py, y, "Sim passes", "Complete simulation iterations per field tick.", 1, 12, false,
                    PowderConfig.SIMULATION_PASSES_PER_STEP); y += ROW_GAP;
            dbgCfg(px, py, y, "Motion passes", "Extra movement-only passes per step.", 1, 8, false,
                    PowderConfig.MOTION_PASSES); y += ROW_GAP;
            dbgCfg(px, py, y, "Chemistry passes", "Full chemistry passes per field step.", 1, 4, false,
                    PowderConfig.CHEMISTRY_PASSES); y += ROW_GAP;
            dbgCfg(px, py, y, "Sim stride", "Processes one slice of each layer per step (1 = every voxel).", 1, 8, false,
                    PowderConfig.SIM_STRIDE); y += ROW_GAP;
            dbgCfg(px, py, y, "Air interval", "Steps between air/wind grid updates.", 1, 16, false,
                    PowderConfig.AIR_STEP_INTERVAL); y += ROW_GAP;
            dbgCfg(px, py, y, "Pressure interval", "Steps between pressure diffusion passes.", 1, 32, false,
                    PowderConfig.PRESSURE_STEP_INTERVAL); y += ROW_GAP;
            dbgCfg(px, py, y, "Reaction budget", "Max reactions per field per step (0 = unlimited).", 0, 512, false,
                    PowderConfig.MAX_REACTIONS_PER_STEP); y += ROW_GAP;
            dbgCfg(px, py, y, "Max dust fields", "Hard cap on live voxel fields (each ~250 KB heap).", 256, 8192, true,
                    PowderConfig.MAX_DUST_FIELDS); y += ROW_GAP;
            dbgCfg(px, py, y, "Sync interval", "Game ticks between block-entity syncs while moving.", 1, 40, false,
                    PowderConfig.BLOCK_SYNC_INTERVAL_TICKS); y += ROW_GAP;
            dbgCfg(px, py, y, "Syncs per tick", "Voxel updates sent per tick (sub-tick syncs).", 1, 64, false,
                    PowderConfig.SYNCS_PER_TICK); y += ROW_GAP;
            dbgCfg(px, py, y, "Sim range (chunks)", "Chunks around a player that keep simulating (0 = all).", 0, 16, false,
                    PowderConfig.SIMULATION_RANGE_CHUNKS); y += ROW_GAP;
            dbgCfg(px, py, y, "Spray cadence", "Ticks between wand spray emissions.", 1, 6, false,
                    PowderConfig.SPRAY_CADENCE); y += ROW_GAP;
            dbgCfg(px, py, y, "Energy delay", "Ticks between energy projectile steps.", 1, 10, false,
                    PowderConfig.ENERGY_DELAY); y += ROW_GAP;
            dbgCfg(px, py, y, "Clone interval", "Ticks between Clone block emissions.", 1, 100, false,
                    PowderConfig.CLONE_INTERVAL); y += ROW_GAP;
            dbgCfg(px, py, y, "Render refresh (ms)", "Min ms between voxel mesh rebuilds while moving.", 0, 500, false,
                    PowderConfig.RENDER_REFRESH_MS); y += ROW_GAP;
            dbgCfg(px, py, y, "Max quads/frame", "Global voxel quads drawn per frame.", 10000, 200000, true,
                    PowderConfig.MAX_DRAWN_QUADS_PER_FRAME); y += ROW_GAP;
            dbgCfg(px, py, y, "Max pixels/block", "Visible voxel pixels drawn per block.", 256, 65536, true,
                    PowderConfig.MAX_RENDER_PIXELS_PER_BLOCK); y += ROW_GAP;
            dbg(px, py, y, "Secondary pixels (%)", "Extra small offset pixels drawn per voxel.", 0, 50, false,
                    Math.round(PowderConfig.RENDER_SECONDARY_FRACTION.get().floatValue() * 100.0F), 0,
                    v -> PowderConfig.RENDER_SECONDARY_FRACTION.set(v / 100.0D)); y += ROW_GAP;
            dbg(px, py, y, "Fall speed", "Global fall speed multiplier (the Fall speed slider).", 5, 2_000_000_000, true,
                    (int) Math.min(Integer.MAX_VALUE, Math.round(PowderConfig.FALL_SPEED_MULTIPLIER.get())),
                    (int) Math.round(PowderConfig.FALL_SPEED_DEFAULT),
                    v -> { PowderConfig.FALL_SPEED_MULTIPLIER.set((double) v); Voxels.refreshFallSpeed(); }); y += ROW_GAP;
            dbgCfg(px, py, y, "Speed scale (%)", "Global motion multiplier for all voxels.", 1, 100, false,
                    PowderConfig.SPEED_SCALE); y += ROW_GAP;
            dbgCfg(px, py, y, "Vertical fall (%)", "Vertical-only fall speed multiplier (100 = shipped).", 100, 2000, false,
                    PowderConfig.VERTICAL_FALL_PERCENT); y += ROW_GAP;
            dbgCfg(px, py, y, "Liquid speed (%)", "Liquid-only speed multiplier (100 = shipped).", 1, 500, false,
                    PowderConfig.LIQUID_SPEED_PERCENT); y += ROW_GAP;
            dbgCfg(px, py, y, "Stream speed", "Motion-direction spray extension multiplier.", 1, 8, false,
                    PowderConfig.STREAM_SPEED); y += ROW_GAP;
            dbgCfg(px, py, y, "Brush radius", "Default brush radius in voxels.", 1, 32, false,
                    PowderConfig.BRUSH_RADIUS); y += ROW_GAP;
            dbg(px, py, y, "Gravity pull (0.1 blk/s)", "GRAV pull travel, in tenths of a block per second.", 0, 160, false,
                    Math.round(PowderConfig.GRAVITY_PULL_BLOCKS_PER_SECOND.get().floatValue() * 10.0F),
                    Math.round(PowderConfig.GRAVITY_PULL_BLOCKS_PER_SECOND.getDefault().floatValue() * 10.0F),
                    v -> PowderConfig.GRAVITY_PULL_BLOCKS_PER_SECOND.set(v / 10.0D)); y += ROW_GAP;
            dbgCfg(px, py, y, "Gravity cube (voxels)", "Side of GRAV's pull cube.", 2, 16, false,
                    PowderConfig.GRAVITY_CUBE_SIZE_VOXELS); y += ROW_GAP;
            dbgCfg(px, py, y, "Gravity passes", "GRAV pull passes per step.", 1, 8, false,
                    PowderConfig.GRAVITY_PASSES_PER_STEP); y += ROW_GAP;
            dbgCfg(px, py, y, "Gravity moves/step", "Voxel moves GRAV may make per block per step.", 1, 200000, true,
                    PowderConfig.GRAVITY_MOVES_PER_STEP); y += ROW_GAP;
            dbgCfg(px, py, y, "Gravity max moves", "Absolute per-pull move cap.", 1, 1000000, true,
                    PowderConfig.GRAVITY_MAX_MOVES_PER_STEP); y += ROW_GAP;
            dbgCfg(px, py, y, "Gravity samples", "Targets sampled per GRAV step.", 1, 1000000, true,
                    PowderConfig.GRAVITY_SAMPLES_PER_STEP); y += ROW_GAP;
            dbgCfg(px, py, y, "Gravity reach (blocks)", "Legacy far reach in blocks.", 1, 128, false,
                    PowderConfig.GRAVITY_REACH_BLOCKS); y += ROW_GAP;
            dbgCfg(px, py, y, "Gravity local reach", "Local reach in voxels.", 1, 2048, true,
                    PowderConfig.GRAVITY_LOCAL_REACH_VOXELS); y += ROW_GAP;
            dbgCfg(px, py, y, "Gravity far reach", "Far-field ray reach in blocks.", 1, 64, false,
                    PowderConfig.GRAVITY_FAR_REACH_BLOCKS); y += ROW_GAP;
            dbg(px, py, y, "Gravity strength (0.1)", "Radial GRAV force, in tenths.", 1, 200, false,
                    Math.round(PowderConfig.GRAVITY_STRENGTH.get().floatValue() * 10.0F),
                    Math.round(PowderConfig.GRAVITY_STRENGTH.getDefault().floatValue() * 10.0F),
                    v -> PowderConfig.GRAVITY_STRENGTH.set(v / 10.0D)); y += ROW_GAP;
            dbg(px, py, y, "Grav power", "Overall GRAV power multiplier.", 1, 100, false,
                    Math.round(PowderConfig.GRAV_POWER_MULTIPLIER.get().floatValue()),
                    Math.round(PowderConfig.GRAV_POWER_MULTIPLIER.getDefault().floatValue()),
                    v -> PowderConfig.GRAV_POWER_MULTIPLIER.set((double) v)); y += ROW_GAP;
            // ---- Lifetime / dissipation: how far vapour travels and when it fades ----
            dbg(px, py, y, "Lifetime multiplier (0.1)", "Scales every element's base lifetime.", 1, 100, false,
                    Math.round(PowderConfig.PARTICLE_LIFETIME_MULTIPLIER.get().floatValue() * 10.0F), 10,
                    v -> PowderConfig.PARTICLE_LIFETIME_MULTIPLIER.set(v / 10.0D)); y += ROW_GAP;
            dbgCfg(px, py, y, "Gas decay start", "Travel distance (voxels) where gases start to dissipate faster.", 0, 255, false,
                    PowderConfig.GAS_DECAY_START); y += ROW_GAP;
            dbgCfg(px, py, y, "Gas decay divisor", "Extra lifetime loss per N voxels past the decay start (lower = faster).", 1, 64, false,
                    PowderConfig.GAS_DECAY_DIVISOR); y += ROW_GAP;
            dbgCfg(px, py, y, "Gas decay max", "Cap on the extra distance-decay loss (0 disables it).", 0, 64, false,
                    PowderConfig.GAS_DECAY_MAX); y += ROW_GAP;
            dbgCfg(px, py, y, "Gas max range", "Hard travel range in voxels for gases/energy (0 = unlimited).", 0, 255, false,
                    PowderConfig.GAS_MAX_RANGE); y += ROW_GAP;
            // ---- More live config knobs ----
            dbgCfg(px, py, y, "Placed sphere radius", "Radius of the globe laid by placing an element item.", 0, 32, false,
                    PowderConfig.PLACED_VOXEL_SPHERE_RADIUS); y += ROW_GAP;
            dbgCfg(px, py, y, "Max brush radius", "Largest Atomizer brush radius in voxels.", 8, 64, true,
                    PowderConfig.MAX_BRUSH_RADIUS); y += ROW_GAP;
            dbgCfg(px, py, y, "Brush block radius", "Brush radius in whole blocks for static elements.", 0, 6, false,
                    PowderConfig.BRUSH_BLOCK_RADIUS); y += ROW_GAP;
            dbg(px, py, y, "Brush fill chance (%)", "Fill probability inside the whole-block brush sphere.", 0, 100, false,
                    Math.round(PowderConfig.BRUSH_BLOCK_FILL_CHANCE.get().floatValue() * 100.0F),
                    Math.round(PowderConfig.BRUSH_BLOCK_FILL_CHANCE.getDefault().floatValue() * 100.0F),
                    v -> PowderConfig.BRUSH_BLOCK_FILL_CHANCE.set(v / 100.0D)); y += ROW_GAP;
            dbgCfg(px, py, y, "Gravity packed bonus", "Extra reach when matter is packed around GRAV.", 0, 64, false,
                    PowderConfig.GRAVITY_PACKED_REACH_BONUS); y += ROW_GAP;
            dbgCfg(px, py, y, "Gravity far rays", "Far-field sample rays per GRAV step.", 1, 256, false,
                    PowderConfig.GRAVITY_FAR_RAYS_PER_STEP); y += ROW_GAP;
            dbg(px, py, y, "Graviton chance (%)", "Pull chance per graviton step.", 0, 100, false,
                    Math.round(PowderConfig.GRAVITON_PULL_CHANCE.get().floatValue() * 100.0F),
                    Math.round(PowderConfig.GRAVITON_PULL_CHANCE.getDefault().floatValue() * 100.0F),
                    v -> PowderConfig.GRAVITON_PULL_CHANCE.set(v / 100.0D)); y += ROW_GAP;
            dbg(px, py, y, "Graviton speed (0.1 blk/s)", "Graviton approach speed, tenths of a block per second.", 1, 200, false,
                    Math.round(PowderConfig.GRAVITON_SPEED_BLOCKS_PER_SECOND.get().floatValue() * 10.0F),
                    Math.round(PowderConfig.GRAVITON_SPEED_BLOCKS_PER_SECOND.getDefault().floatValue() * 10.0F),
                    v -> PowderConfig.GRAVITON_SPEED_BLOCKS_PER_SECOND.set(v / 10.0D)); y += ROW_GAP;
            dbgCfg(px, py, y, "Graviton samples", "Matter samples per graviton pull.", 1, 200, false,
                    PowderConfig.GRAVITON_SAMPLES_PER_PULL); y += ROW_GAP;
            dbgCfg(px, py, y, "Graviton pull (blocks)", "Blocks one graviton grab moves matter.", 1, 32, false,
                    PowderConfig.GRAVITON_PULL_BLOCKS); y += ROW_GAP;
            dbgCfg(px, py, y, "Graviton radius", "Blocks searched around a graviton for matter.", 1, 64, false,
                    PowderConfig.GRAVITON_SAMPLE_RADIUS); y += ROW_GAP;
            dbg(px, py, y, "Color variation (0.01)", "Two-tone colour spread applied to voxels.", 0, 50, false,
                    Math.round(PowderConfig.COLOR_VARIATION.get().floatValue() * 100.0F),
                    Math.round(PowderConfig.COLOR_VARIATION.getDefault().floatValue() * 100.0F),
                    v -> PowderConfig.COLOR_VARIATION.set(v / 100.0D)); y += ROW_GAP;
            dbg(px, py, y, "Static shininess (0.01)", "Highlight strength on static voxel surfaces.", 0, 100, false,
                    Math.round(PowderConfig.STATIC_SHININESS.get().floatValue() * 100.0F),
                    Math.round(PowderConfig.STATIC_SHININESS.getDefault().floatValue() * 100.0F),
                    v -> PowderConfig.STATIC_SHININESS.set(v / 100.0D)); y += ROW_GAP;
            dbg(px, py, y, "Pressure color (0.01)", "How much pressure shifts a voxel colour.", 0, 100, false,
                    Math.round(PowderConfig.PRESSURE_COLOR_STRENGTH.get().floatValue() * 100.0F),
                    Math.round(PowderConfig.PRESSURE_COLOR_STRENGTH.getDefault().floatValue() * 100.0F),
                    v -> PowderConfig.PRESSURE_COLOR_STRENGTH.set(v / 100.0D)); y += ROW_GAP;
            dbg(px, py, y, "Velocity color (0.01)", "How much speed brightens a moving voxel.", 0, 100, false,
                    Math.round(PowderConfig.VELOCITY_COLOR_STRENGTH.get().floatValue() * 100.0F),
                    Math.round(PowderConfig.VELOCITY_COLOR_STRENGTH.getDefault().floatValue() * 100.0F),
                    v -> PowderConfig.VELOCITY_COLOR_STRENGTH.set(v / 100.0D)); y += ROW_GAP;
            dbg(px, py, y, "Reaction spark (%)", "Chance a reaction emits a cosmetic spark.", 0, 100, false,
                    Math.round(PowderConfig.REACTION_SPARK_CHANCE.get().floatValue() * 100.0F),
                    Math.round(PowderConfig.REACTION_SPARK_CHANCE.getDefault().floatValue() * 100.0F),
                    v -> PowderConfig.REACTION_SPARK_CHANCE.set(v / 100.0D)); y += ROW_GAP;
            dbg(px, py, y, "Reaction voxel (%)", "Chance a reaction leaves a product voxel.", 0, 100, false,
                    Math.round(PowderConfig.REACTION_VOXEL_CHANCE.get().floatValue() * 100.0F),
                    Math.round(PowderConfig.REACTION_VOXEL_CHANCE.getDefault().floatValue() * 100.0F),
                    v -> PowderConfig.REACTION_VOXEL_CHANCE.set(v / 100.0D)); y += ROW_GAP;
        }
        if (!debug) {
            pauseButton = row(Button.builder(pauseLabel(), b -> {
                PausePacket.send(!ClientSimState.paused);
                b.setMessage(pauseLabel());
            }).bounds(px + 12, py + y, PW - 24, 22).build(), y);
            y += ROW_GAP;
        }

        int viewport = PH - VIEW_BOTTOM_MARGIN - VIEW_TOP;
        maxScroll = Math.max(0, (y - VIEW_TOP) - viewport);
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        applyScroll();

        addRenderableWidget(Button.builder(PowdercraftFonts.text("Back"), b -> minecraft.setScreen(parent))
                .bounds(px + PW / 2 - 40, py + PH - 28, 80, 20).build());
    }

    /** Slides every row by the scroll offset and hides the ones outside the viewport. */
    private void applyScroll() {
        int py = (height - PH) / 2;
        int top = py + VIEW_TOP, bottom = py + PH - VIEW_BOTTOM_MARGIN;
        for (int i = 0; i < rows.size(); i++) {
            AbstractWidget w = rows.get(i);
            int wy = py + rowY.get(i) - scroll;
            w.setY(wy);
            w.visible = wy >= top && wy + w.getHeight() <= bottom;
            w.active = w.visible;
        }
    }

    private int trackTop() { return (height - PH) / 2 + VIEW_TOP; }
    private int trackBottom() { return (height - PH) / 2 + PH - VIEW_BOTTOM_MARGIN; }
    private int thumbHeight() {
        int viewport = Math.max(1, trackBottom() - trackTop());
        return Math.max(16, viewport * viewport / (viewport + Math.max(1, maxScroll)));
    }

    private void scrollTo(double my) {
        int viewport = Math.max(1, trackBottom() - trackTop());
        int thumb = thumbHeight();
        double t = (my - trackTop() - thumb / 2.0D) / Math.max(1, viewport - thumb);
        scroll = (int) Math.round(Math.max(0.0D, Math.min(1.0D, t)) * maxScroll);
        applyScroll();
    }

    private boolean barAt(double mx, double my) {
        if (maxScroll <= 0) return false;
        int px = (width - PW) / 2;
        int barX = px + PW - 9;
        return mx >= barX && mx <= barX + 6 && my >= trackTop() - 2 && my <= trackBottom() + 2;
    }

    private static Component gravityLabel() {
        return PowdercraftFonts.text("Gravity: " + (PowderConfig.GRAVITY_ENABLED.get() ? "ON" : "OFF"));
    }

    private static Component gravOrbitLabel() {
        return PowdercraftFonts.text("GRAV blob orbit: "
                + (PowderConfig.GRAV_BLOB_DISK_ORBIT.get() ? "Disk" : "3D"));
    }

    private static Component airLabel() {
        return PowdercraftFonts.text("Air sim: " + (PowderConfig.AIR_SIMULATION.get() ? "ON" : "OFF"));
    }

    private static Component pauseLabel() {
        return PowdercraftFonts.text("Simulation: " + (ClientSimState.paused ? "PAUSED" : "RUNNING"));
    }

    private static Component bloomLabel() {
        String level = switch (ClientSimState.bloomLevel) {
            case 1 -> "LOW";
            case 2 -> "MED";
            case 3 -> "HIGH";
            default -> "OFF";
        };
        return PowdercraftFonts.text("Voxel bloom: " + level);
    }

    private static Component flareLabel() {
        return PowdercraftFonts.text("Bloom flare: " + (ClientSimState.flareEnabled ? "ON" : "OFF"));
    }

    private static Component viewLabel(String name, boolean on) {
        return PowdercraftFonts.text(name + ": " + (on ? "ON" : "OFF"));
    }

    private static Component styleLabel() {
        return PowdercraftFonts.text("Voxel style: " + (ClientSimState.fullBits ? "FULL BITS" : "ONE FACE"));
    }

    /**
     * Voxel tick-rate slider (1..120 steps per second), mapped onto the particle delay and the
     * number of simulation passes per step: rate = 20 / delay * passes.
     */
    private static final class TpsSlider extends net.minecraft.client.gui.components.AbstractSliderButton implements Described {
        // Voxel TPS = sim steps per real second. 20 = one step per Minecraft tick (delay 1, 1 pass);
        // above 20 the extra steps are passes inside the tick (delay 1, up to 12 passes = 240 TPS),
        // and each pass moves the full distance - so higher TPS genuinely means faster motion.
        // The 6 ms per-field pass budget in tickSim caps the cost of the top end.
        private static final int MIN_TPS = 1, MAX_TPS = 240;
        private int lastApplied = -1;

        TpsSlider(int x, int y, int w, int h) {
            super(x, y, w, h, Component.empty(), toSlider(currentTps()));
            updateMessage();
        }

        private static int currentTps() {
            return Math.max(MIN_TPS, Math.min(MAX_TPS, ClientPrefs.currentTps()));
        }

        private static double toSlider(int tps) {
            return (Math.max(MIN_TPS, Math.min(MAX_TPS, tps)) - MIN_TPS) / (double) (MAX_TPS - MIN_TPS);
        }

        private int tps() {
            if (!Double.isFinite(this.value)) return MIN_TPS;
            return Math.max(MIN_TPS, Math.min(MAX_TPS,
                    (int) Math.round(MIN_TPS + this.value * (MAX_TPS - MIN_TPS))));
        }

        @Override
        protected void updateMessage() {
            int v = ClientPrefs.quantizedTps(tps());
            int def = Math.round(20.0F * PowderConfig.SIM_PASSES_DEFAULT
                    / PowderConfig.PARTICLE_DELAY_DEFAULT);
            setMessage(PowdercraftFonts.text("Voxel TPS: " + v
                    + (v == def ? "  (default)" : "")));
        }

        @Override
        protected void applyValue() {
            int actual = ClientPrefs.quantizedTps(tps());
            if (actual == lastApplied) return; // only when the real rate changes
            lastApplied = actual;
            ClientPrefs.applyTps(tps());
            VoxelBlockEntity.refreshTuning();
        }

        @Override public Component description() {
            return PowdercraftFonts.text("Simulation updates per second. Higher is smoother and faster, but costs CPU.");
        }

        /** Current quantized TPS (for custom-preset capture). */
        int currentTpsValue() { return ClientPrefs.quantizedTps(tps()); }

        /** Sets the slider to a specific TPS (used by the quality preset). */
        void setTps(int v) {
            this.value = toSlider(v);
            applyValue();
            updateMessage();
        }

        void resetToDefault() {
            this.value = toSlider(Math.round(20.0F * PowderConfig.SIM_PASSES_DEFAULT
                    / PowderConfig.PARTICLE_DELAY_DEFAULT));
            applyValue();
            updateMessage();
        }
    }

    /** Widgets that can explain themselves in a hover tooltip. */
    private interface Described {
        Component description();
    }

    /**
     * Generic whole-number slider for the numeric render/simulation knobs. Log scale is used where
     * the useful range spans orders of magnitude (pixel caps, quad budgets).
     */
    private static final class IntSlider extends net.minecraft.client.gui.components.AbstractSliderButton implements Described {
        private final String label;
        private final String desc;
        private final int min, max;
        private final boolean log;
        private final java.util.function.IntConsumer onChange;
        private int lastApplied = Integer.MIN_VALUE;

        IntSlider(int x, int y, int w, int h, String label, String desc, int min, int max, boolean log,
                  int initial, java.util.function.IntConsumer onChange) {
            super(x, y, w, h, Component.empty(), toSlider(initial, min, max, log));
            this.label = label; this.desc = desc; this.min = min; this.max = max; this.log = log; this.onChange = onChange;
            updateMessage();
        }

        @Override public Component description() { return PowdercraftFonts.text(desc); }

        private static double toSlider(int v, int min, int max, boolean log) {
            int clamped = Math.max(min, Math.min(max, v));
            double t = log
                    ? Math.log((double) clamped / min) / Math.log((double) max / min)
                    : (double) (clamped - min) / (max - min);
            return Double.isFinite(t) ? Math.max(0.0D, Math.min(1.0D, t)) : 0.0D;
        }

        private int value() {
            double v = log ? min * Math.pow((double) max / min, this.value)
                    : min + this.value * (max - min);
            return Math.max(min, Math.min(max, (int) Math.round(v)));
        }

        private String[] valueNames;

        /** Optional per-value display names (index = value-min); null keeps plain numbers. */
        IntSlider withValueNames(String... names) {
            this.valueNames = names;
            updateMessage();
            return this;
        }

        @Override protected void updateMessage() {
            int v = value();
            String shown = valueNames != null && v - min >= 0 && v - min < valueNames.length
                    ? valueNames[v - min] + " (" + v + ")" : Integer.toString(v);
            setMessage(PowdercraftFonts.text(label + ": " + shown));
        }

        @Override protected void applyValue() {
            int v = value();
            if (v == lastApplied) return;
            lastApplied = v;
            onChange.accept(v);
        }

        void resetTo(int v) {
            this.value = toSlider(v, min, max, log);
            applyValue();
            updateMessage();
        }

        /** Current whole-number value (for custom-preset capture). */
        int currentValue() { return value(); }
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        int px = (width - PW) / 2, py = (height - PH) / 2;
        g.fill(0, 0, width, height, 0xC0000000);
        g.fill(px + 2, py + 3, px + PW + 2, py + PH + 3, 0x88000000);
        g.fill(px, py, px + PW, py + PH, 0xF0000000);
        g.fill(px, py, px + PW, py + 1, 0xFF3A6080);
        g.fill(px, py + PH - 1, px + PW, py + PH, 0xFF3A6080);
        g.fill(px, py, px + 1, py + PH, 0xFF3A6080);
        g.fill(px + PW - 1, py, px + PW, py + PH, 0xFF3A6080);
        g.drawString(font, PowdercraftFonts.text(debug ? "Debug menu" : "Simulation settings"), px + 12, py + 10, CYAN, false);
        g.drawString(font, PowdercraftFonts.text("Pause key unbound (set in Controls)"),
                px + 12, py + PH - 48, 0xFF7AA0B8, false);
        // Small vertical scrollbar.
        if (maxScroll > 0) {
            int barX = px + PW - 8;
            int top = trackTop(), bottom = trackBottom();
            g.fill(barX, top, barX + 4, bottom, 0x40FFFFFF);
            int thumb = thumbHeight();
            int thumbY = top + (bottom - top - thumb) * scroll / Math.max(1, maxScroll);
            g.fill(barX, thumbY, barX + 4, thumbY + thumb, 0xFF80D0FF);
        }
        if (pauseButton != null) pauseButton.setMessage(pauseLabel());
        super.render(g, mx, my, pt);
        // Slider explanations: a short layman tooltip under the cursor, drawn last so it sits on
        // top of the panel instead of being clipped by the row widgets.
        for (AbstractWidget w : rows) {
            if (w.visible && w.isHovered() && w instanceof Described d) {
                g.renderTooltip(font, d.description(), mx, my);
                break;
            }
        }
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        if (maxScroll > 0) {
            scroll = Math.max(0, Math.min(maxScroll,
                    scroll - (int) Math.signum(delta) * 18));
            applyScroll();
            return true;
        }
        return super.mouseScrolled(mx, my, delta);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int btn) {
        if (btn == 0 && barAt(mx, my)) {
            draggingBar = true;
            scrollTo(my);
            return true;
        }
        return super.mouseClicked(mx, my, btn);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int btn, double dx, double dy) {
        if (draggingBar) {
            scrollTo(my);
            return true;
        }
        return super.mouseDragged(mx, my, btn, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int btn) {
        draggingBar = false;
        return super.mouseReleased(mx, my, btn);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == 256) { minecraft.setScreen(parent); return true; }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public void removed() {
        // Persist the live values once, in our own atomically-written file. Never rewrite the
        // Forge TOML at runtime: its watcher can read a half-written file and crash the game.
        ClientPrefs.save();
        super.removed();
    }
}
