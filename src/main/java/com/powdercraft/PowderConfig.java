package com.powdercraft;

import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

/**
 * Common config — mirrors the spirit of The Powder Toy's Settings dialog
 * (heat, Newtonian gravity, ambient air, water equalisation, etc.).
 */
public final class PowderConfig {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.IntValue PARTICLE_DELAY;
    public static final ForgeConfigSpec.IntValue SIM_STRIDE;
    public static final ForgeConfigSpec.IntValue SIMULATION_PASSES_PER_STEP;
    public static final ForgeConfigSpec.IntValue MOTION_PASSES;
    public static final ForgeConfigSpec.IntValue CHEMISTRY_PASSES;
    public static final ForgeConfigSpec.IntValue BLOCK_SYNC_INTERVAL_TICKS;
    public static final ForgeConfigSpec.IntValue SYNCS_PER_TICK;
    public static final ForgeConfigSpec.IntValue AIR_STEP_INTERVAL;
    public static final ForgeConfigSpec.IntValue SIMULATION_RANGE_CHUNKS;
    public static final ForgeConfigSpec.IntValue MAX_REACTIONS_PER_STEP;
    /** Shared per-game-tick simulation budget across every field, in milliseconds. */
    public static final ForgeConfigSpec.IntValue SIM_TICK_BUDGET_MS;
    /** Max ticks in a row one field's whole step may be deferred by the shared budget. */
    public static final ForgeConfigSpec.IntValue SIM_MAX_DEFER_TICKS;
    /** Forced-set wall budget per tick: once the cap-forced fields spend it, more stay deferred. */
    public static final ForgeConfigSpec.IntValue SIM_FORCED_BUDGET_MS;
    /** Consecutive write-free steps before a mixed inert field may sleep. */
    public static final ForgeConfigSpec.IntValue SIM_MIXED_SLEEP_STEPS;
    public static final ForgeConfigSpec.IntValue MAX_DUST_FIELDS;
    public static final ForgeConfigSpec.IntValue ENERGY_DELAY;
    public static final ForgeConfigSpec.IntValue CLONE_INTERVAL;
    public static final ForgeConfigSpec.IntValue BRUSH_RADIUS;
    public static final ForgeConfigSpec.IntValue BRUSH_BLOCK_RADIUS;
    public static final ForgeConfigSpec.DoubleValue BRUSH_BLOCK_FILL_CHANCE;
    public static final ForgeConfigSpec.IntValue MAX_BRUSH_RADIUS;
    public static final ForgeConfigSpec.IntValue BRUSH_DENSITY_THRESHOLD;
    public static final ForgeConfigSpec.DoubleValue BRUSH_BASE_DENSITY;
    public static final ForgeConfigSpec.DoubleValue DISPENSER_BRUSH_DENSITY;
    public static final ForgeConfigSpec.DoubleValue BRUSH_DENSITY_MAX;
    public static final ForgeConfigSpec.DoubleValue BRUSH_EMISSION;
    public static final ForgeConfigSpec.IntValue SPRAY_CADENCE;
    public static final ForgeConfigSpec.IntValue BRUSH_WRITES_PER_CALL;
    public static final ForgeConfigSpec.IntValue PLACED_VOXEL_SPHERE_RADIUS;
    public static final ForgeConfigSpec.IntValue ATOMIZER_LEVEL_ONE_RADIUS;
    public static final ForgeConfigSpec.IntValue ATOMIZER_LEVEL_TWO_RADIUS;
    public static final ForgeConfigSpec.DoubleValue ATOMIZER_LEVEL_SCALE;
    public static final ForgeConfigSpec.IntValue ATOMIZER_HIGH_LEVEL_START;
    public static final ForgeConfigSpec.DoubleValue ATOMIZER_HIGH_LEVEL_SCALE;
    public static final ForgeConfigSpec.BooleanValue THERMITE_MAKES_LAVA;
    public static final ForgeConfigSpec.IntValue RENDER_REFRESH_MS;
    /** 1 = specialised emitter for ordinary billboards, 0 = general path (A/B toggle). */
    public static final ForgeConfigSpec.IntValue RENDER_FAST_EMIT;
    /** 1 = experimental GPU-instanced billboard prototype, 0 = the legacy renderer (default). */
    public static final ForgeConfigSpec.IntValue RENDER_INSTANCED;
    /** Per-voxel brightness variation strength for the instanced path, 0..100 (default 40). */
    public static final ForgeConfigSpec.IntValue INSTANCED_TEXTURE;
    public static final ForgeConfigSpec.IntValue MAX_DRAWN_QUADS_PER_FRAME;
    public static final ForgeConfigSpec.IntValue MAX_RENDER_PIXELS_PER_BLOCK;
    public static final ForgeConfigSpec.IntValue PRESSURE_STEP_INTERVAL;
    public static final ForgeConfigSpec.DoubleValue FALL_SPEED_MULTIPLIER;
    public static final ForgeConfigSpec.IntValue FALL_STEP_CAP;
    public static final ForgeConfigSpec.BooleanValue PERF_LOG;
    public static final ForgeConfigSpec.IntValue LIQUID_SPREAD_SPEED;
    public static final ForgeConfigSpec.IntValue STREAM_SPEED;
    public static final ForgeConfigSpec.IntValue SPEED_SCALE;
    public static final int VERTICAL_FALL_DEFAULT = 800;
    /** Dedicated vertical-fall multiplier percent: speeds falling without touching spread or drift. */
    public static final ForgeConfigSpec.IntValue VERTICAL_FALL_PERCENT;
    /** Liquid-only speed multiplier in percent (water, lava, mercury...); 100 = shipped. */
    public static final ForgeConfigSpec.IntValue LIQUID_SPEED_PERCENT;
    public static final ForgeConfigSpec.IntValue MOTION_SMOOTHNESS;
    public static final ForgeConfigSpec.DoubleValue FALL_STEP_VARIATION;
    public static final ForgeConfigSpec.IntValue MAX_FALL_STEPS_LOOSE;
    public static final ForgeConfigSpec.IntValue MAX_FALL_STEPS_BLOCKS;
    /** Presets exposed by the in-game Simulation settings screen. The former High is now the lowest setting. */
    public static final double FALL_SPEED_LOW = 16384.0D;
    public static final double FALL_SPEED_MEDIUM = 24576.0D;
    public static final double FALL_SPEED_HIGH = 32768.0D;
    /** Slider default and the "1x" point for flow, buoyancy and friction scaling. */
    public static final double FALL_SPEED_REFERENCE = 5000.0D;
    /** Slider default: a calm fall speed (1.6x the 1x reference) so motion reads as travel, not teleport. */
    public static final double FALL_SPEED_DEFAULT = 4096.0D;
    /** Slider floor and ceiling: 5 is nearly frozen, the top is a trillion. */
    public static final double FALL_SPEED_MIN = 5.0D;
    public static final double FALL_SPEED_MAX = 1_000_000_000_000.0D;
    /**
     * Shipped defaults for the Simulation settings sliders. The config spec and the per-row
     * rewind buttons both read these, so a default can never drift out of sync with its reset.
     */
    public static final int PARTICLE_DELAY_DEFAULT = 2;
    public static final int SIM_PASSES_DEFAULT = 1;
    public static final int SIM_STRIDE_DEFAULT = 1;
    public static final int MOTION_PASSES_DEFAULT = 1;
    public static final int CHEMISTRY_PASSES_DEFAULT = 1;
    public static final int BLOCK_SYNC_INTERVAL_DEFAULT = 1;
    public static final int SYNCS_PER_TICK_DEFAULT = 1;
    public static final int RENDER_REFRESH_MS_DEFAULT = 0;
    public static final int MAX_QUADS_DEFAULT = 200_000;
    public static final int MAX_PIXELS_DEFAULT = 7_000;
    public static final double SECONDARY_FRACTION_DEFAULT = 0.0D;
    public static final int AIR_STEP_INTERVAL_DEFAULT = 1;
    public static final int PRESSURE_STEP_INTERVAL_DEFAULT = 1;
    public static final int MAX_REACTIONS_DEFAULT = 100;
    /** Cells a loose voxel may cross in one pass; the "Fall cap" slider sets this.
     *  The effective cap also scales with the fall-speed and vertical-fall settings. */
    public static final int FALL_STEP_CAP_DEFAULT = 3;
    /** Global motion multiplier in percent; the "Speed scale" slider sets this. */
    public static final int SPEED_SCALE_DEFAULT = 100;
    /** Liquid-only speed multiplier default, in percent. */
    public static final int LIQUID_SPEED_DEFAULT = 200;
    /** Sim-side motion smoothness percent (Motion smoothness slider); 100 = shipped feel. */
    public static final int MOTION_SMOOTHNESS_DEFAULT = 300;
    /** Liquid sideways-spread speed percent (Liquid spread speed slider); 100 = shipped feel. */
    public static final int LIQUID_SPREAD_SPEED_DEFAULT = 200;
    /** Motion passes for the "Stream speed" slider; the spray fill scales with it too. */
    public static final int STREAM_SPEED_DEFAULT = 1;
    /** Fraction of a brush globe the wand emits per tick while spraying continuously. */
    public static final double BRUSH_EMISSION_DEFAULT = 0.2D;
    /** Ticks between wand spray emissions; 1 is every tick. */
    public static final int SPRAY_CADENCE_DEFAULT = 1;
    /**
     * Client quality preset (Quality slider): 0 = weaker PC, 1 = balanced, 2 = full smooth.
     * Drives the locked render internals that have no individual sliders - pixel cap, mesh
     * throttle, per-frame LOD thinning and client lagY matching - so one knob trades cost for
     * smoothness instead of fifteen. Interpolation itself (smoothing %) is free and stays on.
     * Lives here (common) because both the renderer and VoxelBlockEntity.load read it.
     */
    public static volatile int QUALITY_PRESET = 2; // fixed at full smooth: presets were removed from the UI
    public static int qualityPixelCap() {
        // 7034 at every tier (even the weakest): below-field-size caps engage rebuild sampling,
        // whose subset flips read as choppy flicker. 7034 > max visible per 16^3 field.
        return MAX_PIXELS_DEFAULT;
    }
    public static int qualityMeshRefreshMs() {
        // 0 at every tier: rebuild on the first frame after each snapshot (no stale-mesh offsets).
        return 0;
    }
    /** Per-frame LOD subset thinning: off at every tier. When the global quad budget crossed,
     *  the drawn subset swapped frame-to-frame (camera movement changes the raw count), which
     *  read as shimmering/bouncing. The rebuild-time pixel cap is the only thinning now. */
    public static boolean qualityLodEnabled() { return false; }
    /** Client lagY column matching per snapshot: only the full tier pays for it (vector
     *  displacement interpolation covers recorded movers below it). */
    public static boolean qualityLagEnabled() { return QUALITY_PRESET >= 2; }
    public static final ForgeConfigSpec.IntValue CONTACT_LIFETIME_BOOST_TICKS;
    public static final ForgeConfigSpec.DoubleValue CONTACT_LIFETIME_CHANCE;
    public static final ForgeConfigSpec.DoubleValue COLOR_VARIATION;
    public static final ForgeConfigSpec.DoubleValue VOXEL_DENSITY;
    public static final ForgeConfigSpec.DoubleValue STATIC_SHININESS;
    public static final ForgeConfigSpec.DoubleValue PRESSURE_COLOR_STRENGTH;
    public static final ForgeConfigSpec.DoubleValue VELOCITY_COLOR_STRENGTH;
    public static final ForgeConfigSpec.DoubleValue RENDER_SECONDARY_FRACTION;
    public static final ForgeConfigSpec.DoubleValue RENDER_SECONDARY_CAP_FRACTION;
    public static final ForgeConfigSpec.DoubleValue RENDER_SECONDARY_SCALE;
    public static final ForgeConfigSpec.DoubleValue RENDER_SECONDARY_DROP;
    public static final ForgeConfigSpec.DoubleValue RENDER_LIQUID_EDGE_SHRINK;
    public static final ForgeConfigSpec.DoubleValue RENDER_LIQUID_EDGE_MIN_SCALE;
    public static final ForgeConfigSpec.BooleanValue RENDER_CULL_SAME_INTERIOR;
    public static final ForgeConfigSpec.DoubleValue RENDER_BILLBOARD_EPSILON;
    public static final ForgeConfigSpec.DoubleValue FIRE_REACTION_COLOR_WEIGHT;
    public static final ForgeConfigSpec.DoubleValue REACTION_COLOR_SATURATION;
    public static final ForgeConfigSpec.IntValue FIRE_GLOW_R;
    public static final ForgeConfigSpec.IntValue FIRE_GLOW_G;
    public static final ForgeConfigSpec.IntValue FIRE_GLOW_B;
    public static final ForgeConfigSpec.DoubleValue FIREWORK_RAINBOW_SPEED;
    public static final ForgeConfigSpec.DoubleValue EXOTIC_RAINBOW_SPEED;
    public static final ForgeConfigSpec.DoubleValue SMOKE_HUE_SPEED;
    public static final ForgeConfigSpec.DoubleValue RAINBOW_ACTIVATION_TEMP;
    public static final ForgeConfigSpec.DoubleValue RAINBOW_ACTIVATION_PRESSURE;
    public static final ForgeConfigSpec.BooleanValue RAINBOW_ON_CREATE;
    public static final ForgeConfigSpec.IntValue FIREWORK_ROCKET_COUNT;
    public static final ForgeConfigSpec.IntValue FIREWORK_BURST_COUNT;
    public static final ForgeConfigSpec.DoubleValue FIREWORK_ROCKET_SPREAD_VOXELS;
    public static final ForgeConfigSpec.DoubleValue FIREWORK_BURST_POWER;
    public static final ForgeConfigSpec.IntValue MAX_EXPLOSION_RADIUS_VOXELS;
    public static final ForgeConfigSpec.DoubleValue BLAST_RADIUS_MULTIPLIER;
    public static final ForgeConfigSpec.DoubleValue MAX_BLAST_RADIUS_BLOCKS;
    public static final ForgeConfigSpec.IntValue MAX_BLAST_PARTICLES;
    public static final ForgeConfigSpec.BooleanValue BLAST_ANIMATED_COLORS;
    public static final ForgeConfigSpec.DoubleValue BLAST_COLOR_ANIM_SPEED;
    public static final ForgeConfigSpec.DoubleValue BLAST_COLOR_PULSE_MIX;
    public static final ForgeConfigSpec.IntValue BLAST_SPILL_BLOCKS;
    public static final ForgeConfigSpec.IntValue BLAST_SPILL_WRITES;
    public static final ForgeConfigSpec.DoubleValue BLAST_POWER_VARIANCE;
    public static final ForgeConfigSpec.DoubleValue BLAST_CHAIN_CHANCE;
    public static final ForgeConfigSpec.DoubleValue GAS_IGNITION_TEMP_SCALE;
    public static final ForgeConfigSpec.DoubleValue GAS_IGNITION_CHANCE;

    public static final ForgeConfigSpec.IntValue SHRINK_DURATION_TICKS;
    public static final ForgeConfigSpec.IntValue SHRINK_MAX_DURATION_TICKS;
    public static final ForgeConfigSpec.IntValue SHRINK_REFRESH_TICKS;
    public static final ForgeConfigSpec.DoubleValue SHRINK_MIN_SCALE;
    public static final ForgeConfigSpec.BooleanValue SHRINK_CAMERA_MODE;
    public static final ForgeConfigSpec.DoubleValue SHRINK_VOXEL_SIZE;
    public static final ForgeConfigSpec.BooleanValue SHRINK_PERMANENT;
    public static final ForgeConfigSpec.IntValue SHRINK_JUMP_AMPLIFIER;
    public static final ForgeConfigSpec.IntValue SHRINK_VOXEL_LIFETIME_TICKS;
    public static final ForgeConfigSpec.IntValue CONSUME_WATER_FOOD;
    public static final ForgeConfigSpec.DoubleValue CONSUME_WATER_SATURATION;
    public static final ForgeConfigSpec.IntValue CONSUME_GLUCOSE_FOOD;
    public static final ForgeConfigSpec.DoubleValue CONSUME_GLUCOSE_SATURATION;
    public static final ForgeConfigSpec.IntValue CONSUME_GENERIC_FOOD;
    public static final ForgeConfigSpec.IntValue CONSUME_MAX_COUNT;
    public static final ForgeConfigSpec.BooleanValue CONSUME_EFFECTS;
    public static final ForgeConfigSpec.IntValue CONSUME_EFFECT_TICKS;
    public static final ForgeConfigSpec.IntValue CONSUME_EFFECT_TIER_VOXELS;
    public static final ForgeConfigSpec.IntValue CONSUME_EFFECT_MAX_TIER;
    public static final ForgeConfigSpec.IntValue CONSUME_EFFECT_MAX_TICKS;
    public static final ForgeConfigSpec.BooleanValue CONSUME_COMPOUND_EFFECTS;
    public static final ForgeConfigSpec.IntValue CONSUME_COMPOUND_TIER;
    public static final ForgeConfigSpec.DoubleValue CONSUME_FIRE_DAMAGE;
    public static final ForgeConfigSpec.BooleanValue CONSUME_SHRINK_EFFECT;
    public static final ForgeConfigSpec.DoubleValue CONSUME_REACH_BLOCKS;

    public static final ForgeConfigSpec.BooleanValue PARTICLE_LIFETIME;
    public static final ForgeConfigSpec.DoubleValue PARTICLE_LIFETIME_MULTIPLIER;
    public static final ForgeConfigSpec.IntValue GAS_DECAY_START;
    public static final ForgeConfigSpec.IntValue GAS_DECAY_DIVISOR;
    public static final ForgeConfigSpec.IntValue GAS_DECAY_MAX;
    public static final ForgeConfigSpec.IntValue GAS_MAX_RANGE;
    public static final ForgeConfigSpec.IntValue COAL_GUNPOWDER_STEPS;

    public static final ForgeConfigSpec.DoubleValue REACTION_DROP_CHANCE;
    public static final ForgeConfigSpec.DoubleValue DROP_SCALE;
    public static final ForgeConfigSpec.IntValue MAX_DROPS_PER_TICK;
    public static final ForgeConfigSpec.IntValue MAX_DROPS_PER_SECOND;

    public static final ForgeConfigSpec.IntValue CLEAR_RADIUS;
    public static final ForgeConfigSpec.IntValue CLEAR_MAX_BLOCKS;

    /* ---- Powder Toy style toggles ---- */
    public static final ForgeConfigSpec.BooleanValue HEAT_SIMULATION;
    /** Master switch for falling: false freezes every loose voxel in place. */
    public static final ForgeConfigSpec.BooleanValue GRAVITY_ENABLED;
    public static final ForgeConfigSpec.BooleanValue NEWTONIAN_GRAVITY;
    public static final ForgeConfigSpec.BooleanValue GRAV_BLOB_DISK_ORBIT;
    public static final ForgeConfigSpec.BooleanValue AMBIENT_HEAT;
    public static final ForgeConfigSpec.BooleanValue WATER_EQUALISATION;
    public static final ForgeConfigSpec.BooleanValue AIR_SIMULATION;
    public static final ForgeConfigSpec.DoubleValue AMBIENT_TEMPERATURE;
    public static final ForgeConfigSpec.DoubleValue AMBIENT_PRESSURE;
    public static final ForgeConfigSpec.DoubleValue VORTICITY;
    public static final ForgeConfigSpec.DoubleValue GRAVITY_STRENGTH;
    public static final ForgeConfigSpec.DoubleValue GRAV_POWER_MULTIPLIER;
    public static final ForgeConfigSpec.BooleanValue GRAVITON_SELF_PULL;
    public static final ForgeConfigSpec.BooleanValue RADIO_ENERGY_BUILDUP;

    /* ---- explosion chamber + Mekanism steam loop (all "tune" values) ---- */
    public static final ForgeConfigSpec.IntValue BLAST_NITR_ENERGY;
    public static final ForgeConfigSpec.IntValue BLAST_C4_ENERGY;
    public static final ForgeConfigSpec.IntValue BLAST_GUN_ENERGY;
    public static final ForgeConfigSpec.DoubleValue BLAST_NITR_PRESSURE;
    public static final ForgeConfigSpec.DoubleValue BLAST_C4_PRESSURE;
    public static final ForgeConfigSpec.DoubleValue BLAST_GUN_PRESSURE;
    public static final ForgeConfigSpec.DoubleValue PRESSURE_TO_STEAM_RATIO;
    public static final ForgeConfigSpec.DoubleValue BLAST_ENERGY_CAP_FRACTION;
    public static final ForgeConfigSpec.IntValue CHAMBER_BLAST_LIMIT;
    public static final ForgeConfigSpec.IntValue CHAMBER_REPAIR_PER_INGOT;
    public static final ForgeConfigSpec.IntValue RADIOACTIVE_RAINBOW_RINGS;
    public static final ForgeConfigSpec.DoubleValue RADIOACTIVE_BLAST_BASE_POWER;
    public static final ForgeConfigSpec.DoubleValue RADIOACTIVE_BLAST_RADIUS_POWER;
    public static final ForgeConfigSpec.DoubleValue RADIOACTIVE_BLAST_POWER_CAP;
    public static final ForgeConfigSpec.IntValue STEAM_DEVICE_RANGE;
    public static final ForgeConfigSpec.DoubleValue TURBINE_SAFE_FILL;
    public static final ForgeConfigSpec.IntValue TURBINE_OVERPRESSURE_DAMAGE;
    public static final ForgeConfigSpec.DoubleValue EVAPORATOR_HEAT_PER_EVENT;
    public static final ForgeConfigSpec.DoubleValue FUSION_HEAT_PER_EVENT;

    /* ---- legacy reaction alternatives / thresholds ---- */
    public static final ForgeConfigSpec.BooleanValue HYDROGEN_FUSION_ALTERNATIVE;
    public static final ForgeConfigSpec.BooleanValue OIL_NEUTRON_ONLY;
    public static final ForgeConfigSpec.BooleanValue WATER_ELECTROLYSIS_ENABLED;
    public static final ForgeConfigSpec.DoubleValue WATER_REACTION_SKIP_CHANCE;
    public static final ForgeConfigSpec.DoubleValue HYDROGEN_FUSION_PRESSURE;
    public static final ForgeConfigSpec.DoubleValue HYDROGEN_FUSION_HEAT;
    public static final ForgeConfigSpec.DoubleValue HYDROGEN_FUSION_PRESSURE_GAIN;
    public static final ForgeConfigSpec.DoubleValue HYDROGEN_FUSION_ELEC_CHANCE;
    public static final ForgeConfigSpec.DoubleValue TUNGSTEN_PRESSURE_DELTA;
    public static final ForgeConfigSpec.DoubleValue WIFI_PRESSURE_THRESHOLD;
    public static final ForgeConfigSpec.DoubleValue GOLD_SPAWN_TEMP;

    /* ---- Powder Toy reaction laws added for the full element set ---- */
    public static final ForgeConfigSpec.DoubleValue DIESEL_IGNITION_PRESSURE;
    public static final ForgeConfigSpec.DoubleValue HYDROGEN_DIESEL_PRESSURE;
    public static final ForgeConfigSpec.DoubleValue CAUS_GAS_PRESSURE;
    public static final ForgeConfigSpec.DoubleValue RFRG_LIQUEFY_PRESSURE;
    public static final ForgeConfigSpec.DoubleValue DEUT_CONDENSE_TEMP;
    public static final ForgeConfigSpec.DoubleValue TRITIUM_CONDENSE_TEMP;
    public static final ForgeConfigSpec.DoubleValue DRY_ICE_FORM_TEMP;
    public static final ForgeConfigSpec.DoubleValue DRY_ICE_SUBLIME_TEMP;
    public static final ForgeConfigSpec.DoubleValue YEAST_GROW_TEMP_LOW;
    public static final ForgeConfigSpec.DoubleValue YEAST_GROW_TEMP_HIGH;
    public static final ForgeConfigSpec.DoubleValue YEAST_DIE_TEMP;
    public static final ForgeConfigSpec.DoubleValue DIRTY_DUST_BURN_TEMP;
    public static final ForgeConfigSpec.DoubleValue GOLD_NEUTRON_CHANCE;
    public static final ForgeConfigSpec.DoubleValue CLST_WATER_CHANCE;
    public static final ForgeConfigSpec.DoubleValue CAUS_ETCH_CHANCE;
    public static final ForgeConfigSpec.DoubleValue YEAST_GROW_CHANCE;
    public static final ForgeConfigSpec.DoubleValue WARP_SWAP_CHANCE;
    public static final ForgeConfigSpec.DoubleValue EXOTIC_BREL_CHANCE;
    public static final ForgeConfigSpec.DoubleValue VIBRANIUM_EXOTIC_CHANCE;
    public static final ForgeConfigSpec.DoubleValue CATALYST_VIBRANIUM_CHANCE;
    public static final ForgeConfigSpec.DoubleValue BROKEN_METAL_THERMITE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue STEAM_CONDENSE_CHANCE;

    /* ---- new chemistry / physics laws requested for 1.1.0 ---- */
    public static final ForgeConfigSpec.DoubleValue ALKALI_WATER_CHANCE;
    public static final ForgeConfigSpec.DoubleValue OXYGEN_IGNITE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue CARBONATION_CHANCE;
    public static final ForgeConfigSpec.DoubleValue D2O_NEUTRON_CHANCE;
    public static final ForgeConfigSpec.DoubleValue EXOTIC_NEUTRON_CHANCE;
    public static final ForgeConfigSpec.DoubleValue PLUTONIUM_NEUTRON_PRESSURE;
    public static final ForgeConfigSpec.DoubleValue POLONIUM_DECAY_CHANCE;
    public static final ForgeConfigSpec.DoubleValue SOAP_VIRUS_CHANCE;
    public static final ForgeConfigSpec.DoubleValue PLATINUM_CATALYST_CHANCE;
    public static final ForgeConfigSpec.DoubleValue NITRO_PRESSURE_CHANCE;
    public static final ForgeConfigSpec.IntValue GRAVITY_BOMB_DELAY_TICKS;
    public static final ForgeConfigSpec.DoubleValue GRAVITY_BOMB_PUSH;
    public static final ForgeConfigSpec.DoubleValue GRAVITON_PULL_CHANCE;
    public static final ForgeConfigSpec.DoubleValue WATER_FREEZE_TEMP;
    public static final ForgeConfigSpec.DoubleValue WATER_BOIL_TEMP;
    public static final ForgeConfigSpec.DoubleValue SPARK_ELECTRIC_CHANCE;
    public static final ForgeConfigSpec.DoubleValue LIQUID_OXYGEN_CHANCE;
    public static final ForgeConfigSpec.DoubleValue OZONE_FORM_CHANCE;
    public static final ForgeConfigSpec.DoubleValue SPONGE_ABSORB_CHANCE;
    public static final ForgeConfigSpec.DoubleValue GRAVITY_BOMB_STICK_CHANCE;
    public static final ForgeConfigSpec.DoubleValue EXOTIC_ELECTRON_CHANCE;
    public static final ForgeConfigSpec.DoubleValue WOOD_SAWDUST_SPEED;
    public static final ForgeConfigSpec.DoubleValue RUBIDIUM_REACTION_MULTIPLIER;
    public static final ForgeConfigSpec.DoubleValue GUNPOWDER_SPARK_CHANCE;
    public static final ForgeConfigSpec.DoubleValue THERMITE_MOLTEN_CHANCE;
    public static final ForgeConfigSpec.DoubleValue CARBONATION_RELEASE_TEMP;
    public static final ForgeConfigSpec.DoubleValue NITRO_PRESSURE_THRESHOLD;
    public static final ForgeConfigSpec.DoubleValue PLUTONIUM_NEUTRON_CHANCE;
    public static final ForgeConfigSpec.IntValue BROKEN_ELECTRONIC_EXOTIC_CHARGE;
    public static final ForgeConfigSpec.DoubleValue THERMITE_MOLTEN_TEMP;
    public static final ForgeConfigSpec.DoubleValue CARBON_COMBUSTION_TEMP;
    public static final ForgeConfigSpec.DoubleValue ALUMINOTHERMY_TEMP;
    public static final ForgeConfigSpec.IntValue GRAVITON_SAMPLE_RADIUS;
    public static final ForgeConfigSpec.IntValue GRAVITON_PULL_BLOCKS;
    public static final ForgeConfigSpec.DoubleValue GRAVITON_SPEED_BLOCKS_PER_SECOND;
    public static final ForgeConfigSpec.IntValue GRAVITY_BOMB_RADIUS;
    public static final ForgeConfigSpec.IntValue GRAVITY_BOMB_STEPS;
    public static final ForgeConfigSpec.DoubleValue REACTION_SPARK_CHANCE;
    public static final ForgeConfigSpec.IntValue REACTION_SPARK_COUNT;
    public static final ForgeConfigSpec.DoubleValue REACTION_VOXEL_CHANCE;
    public static final ForgeConfigSpec.DoubleValue REACTION_SPARK_BYPRODUCT_CHANCE;
    public static final ForgeConfigSpec.DoubleValue RAD_STEAM_SPAWN_CHANCE;
    public static final ForgeConfigSpec.DoubleValue CONTACT_CONDENSE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue CONTACT_QUENCH_CHANCE;
    public static final ForgeConfigSpec.DoubleValue CONTACT_QUENCH_COOLING;
    public static final ForgeConfigSpec.DoubleValue CONTACT_FERMENT_CHANCE;
    public static final ForgeConfigSpec.DoubleValue CONTACT_DECAY_CHANCE;
    public static final ForgeConfigSpec.DoubleValue CONTACT_PRISM_CHANCE;
    public static final ForgeConfigSpec.DoubleValue VIRUS_EAT_CHANCE;
    public static final ForgeConfigSpec.IntValue CLONE_COPIES;
    public static final ForgeConfigSpec.DoubleValue CLONE_DUPE_CHANCE;
    public static final ForgeConfigSpec.BooleanValue CLONE_RESET_ON_TOUCH;

    /* ---- expanded reaction laws. These reuse existing element ids only. ---- */
    public static final ForgeConfigSpec.DoubleValue CARBON_DIAMOND_PRESSURE;
    public static final ForgeConfigSpec.DoubleValue CARBON_DIAMOND_TEMP;
    public static final ForgeConfigSpec.DoubleValue CARBON_DIAMOND_CHANCE;
    public static final ForgeConfigSpec.DoubleValue OZONE_DECAY_TEMP;
    public static final ForgeConfigSpec.DoubleValue OZONE_DECAY_CHANCE;
    public static final ForgeConfigSpec.DoubleValue SPONGE_RELEASE_TEMP;
    public static final ForgeConfigSpec.DoubleValue SPONGE_RELEASE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue SOAP_BUBBLE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue RUST_ACID_CHANCE;
    public static final ForgeConfigSpec.DoubleValue GOO_ACID_CHANCE;
    public static final ForgeConfigSpec.DoubleValue BLOOD_ACID_CHANCE;
    public static final ForgeConfigSpec.DoubleValue SPARK_GLASS_CHANCE;

    /* ---- 1.1.0 physics / reaction / life tuning. Every magic number has a config default. ---- */
    public static final ForgeConfigSpec.DoubleValue GRAVITY_PULL_BLOCKS_PER_SECOND;
    public static final ForgeConfigSpec.IntValue GRAVITY_CUBE_SIZE_VOXELS;
    public static final ForgeConfigSpec.IntValue GRAVITY_REACH_BLOCKS;
    public static final ForgeConfigSpec.IntValue GRAVITY_LOCAL_REACH_VOXELS;
    public static final ForgeConfigSpec.IntValue GRAVITY_PACKED_REACH_BONUS;
    public static final ForgeConfigSpec.IntValue GRAVITY_FAR_REACH_BLOCKS;
    public static final ForgeConfigSpec.IntValue GRAVITY_SAMPLES_PER_STEP;
    public static final ForgeConfigSpec.IntValue GRAVITY_FAR_RAYS_PER_STEP;
    public static final ForgeConfigSpec.IntValue GRAVITY_MAX_MOVES_PER_STEP;
    public static final ForgeConfigSpec.IntValue GRAVITY_MOVES_PER_STEP;
    public static final ForgeConfigSpec.BooleanValue GRAVITY_PULL_STATIC;
    public static final ForgeConfigSpec.IntValue GRAVITY_PASSES_PER_STEP;
    public static final ForgeConfigSpec.DoubleValue GRAVITY_THERMAL_SCALE;
    public static final ForgeConfigSpec.DoubleValue GRAVITY_ENTITY_PULL_STRENGTH;
    public static final ForgeConfigSpec.DoubleValue GRAVITY_ENTITY_PULL_CAP;
    public static final ForgeConfigSpec.IntValue GRAVITON_SAMPLES_PER_PULL;
    public static final ForgeConfigSpec.DoubleValue GRAVITON_PRESSURE_GAIN;
    public static final ForgeConfigSpec.BooleanValue GRAVITON_SOURCE_MERGE;
    public static final ForgeConfigSpec.DoubleValue GRAVITON_ENTITY_PULL_STRENGTH;
    public static final ForgeConfigSpec.DoubleValue GRAVITON_ENTITY_PULL_CAP;
    public static final ForgeConfigSpec.IntValue GRAVITON_ENTITY_PULL_RADIUS_BLOCKS;
    public static final ForgeConfigSpec.DoubleValue GRAVITY_BOMB_ARM_PRESSURE;
    public static final ForgeConfigSpec.DoubleValue GRAVITY_BOMB_PRESSURE_FALLOFF;
    public static final ForgeConfigSpec.DoubleValue GRAVITY_BOMB_ENTITY_IMPULSE;
    public static final ForgeConfigSpec.DoubleValue GRAVITY_BOMB_ENTITY_IMPULSE_CAP;
    public static final ForgeConfigSpec.DoubleValue GEL_STICK_XZ;
    public static final ForgeConfigSpec.DoubleValue GEL_STICK_Y;
    public static final ForgeConfigSpec.DoubleValue GEL_BOUNCE_HORIZONTAL;
    public static final ForgeConfigSpec.DoubleValue GEL_BOUNCE_VERTICAL;
    public static final ForgeConfigSpec.DoubleValue GEL_BOUNCE_MIN_DOWN_SPEED;
    public static final ForgeConfigSpec.IntValue GEL_SLOWDOWN_TICKS;
    public static final ForgeConfigSpec.IntValue GEL_SLOWDOWN_AMPLIFIER;
    public static final ForgeConfigSpec.IntValue ENERGY_BOUNCE_MIN_STEPS;
    public static final ForgeConfigSpec.IntValue ENERGY_BOUNCE_EXTRA_STEPS;
    public static final ForgeConfigSpec.DoubleValue ENERGY_BEND_CHANCE;
    public static final ForgeConfigSpec.IntValue ENERGY_SCATTER_KNOTS;
    public static final ForgeConfigSpec.DoubleValue PLAYER_PUSH_MIN_SPEED;
    public static final ForgeConfigSpec.DoubleValue PLAYER_PUSH_FOOT_OFFSET;
    public static final ForgeConfigSpec.DoubleValue PLAYER_PUSH_CHANCE_BASE;
    public static final ForgeConfigSpec.DoubleValue PLAYER_PUSH_CHANCE_WEIGHT_DIVISOR;
    public static final ForgeConfigSpec.DoubleValue PLAYER_PUSH_CHANCE_MIN;
    public static final ForgeConfigSpec.IntValue PLAYER_PUSH_WEIGHT_LIGHT;
    public static final ForgeConfigSpec.IntValue PLAYER_PUSH_WEIGHT_MEDIUM;
    public static final ForgeConfigSpec.IntValue PLAYER_PUSH_WEIGHT_HEAVY;
    public static final ForgeConfigSpec.DoubleValue WIND_PUSH_THRESHOLD;
    public static final ForgeConfigSpec.DoubleValue WIND_PUSH_WEIGHT_FACTOR;
    public static final ForgeConfigSpec.DoubleValue WIND_PUSH_PRESSURE_FACTOR;
    public static final ForgeConfigSpec.DoubleValue WIND_PUSH_FRICTION_FACTOR;
    public static final ForgeConfigSpec.DoubleValue WIND_PUSH_CHANCE_SCALE;
    public static final ForgeConfigSpec.DoubleValue WIND_PUSH_CHANCE_DIVISOR;
    public static final ForgeConfigSpec.DoubleValue WIND_PUSH_CHANCE_CAP;

    public static final ForgeConfigSpec.DoubleValue RADIO_PHOTON_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_PHOTON_GAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_NEUTRON_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_NEUTRON_GAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_PROTON_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_PROTON_GAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_ELECTRON_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_ELECTRON_GAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_BLUE_PHOTON_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_BLUE_PHOTON_GAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_RED_PHOTON_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_RED_PHOTON_GAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_DRAY_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_DRAY_GAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_CRAY_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_CRAY_GAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_ARAY_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_ARAY_GAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_BRAY_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_BRAY_GAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_EMP_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_EMP_DRAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_SPRK_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_SPRK_GAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_GRAVITON_CHANCE;
    public static final ForgeConfigSpec.IntValue RADIO_GRAVITON_GAIN;
    public static final ForgeConfigSpec.DoubleValue RADIO_ISOTOPE_TRANSMUTE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue RADIO_RAD_STEAM_CONDENSE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue RADIO_FALLOUT_REARM_CHANCE;
    public static final ForgeConfigSpec.DoubleValue RADIO_TRITIUM_FUSION_CHANCE;
    public static final ForgeConfigSpec.DoubleValue RADIO_DEUTERIUM_FUSION_CHANCE;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> VIRUS_IMMUNE_ELEMENTS;

    public static final ForgeConfigSpec.DoubleValue SEED_GROW_CHANCE;
    public static final ForgeConfigSpec.DoubleValue ACORN_GROW_CHANCE;
    public static final ForgeConfigSpec.IntValue TREE_TRUNK_HEIGHT;
    public static final ForgeConfigSpec.IntValue TREE_TRUNK_RADIUS;
    public static final ForgeConfigSpec.IntValue TREE_WOOD_PER_STEP;
    public static final ForgeConfigSpec.IntValue TREE_LEAVES_PER_STEP;
    public static final ForgeConfigSpec.IntValue TREE_CANOPY_RADIUS;
    public static final ForgeConfigSpec.IntValue TREE_CANOPY_LAYERS;
    public static final ForgeConfigSpec.IntValue TREE_CANOPY_ATTEMPTS;
    public static final ForgeConfigSpec.DoubleValue TREE_LEAF_DECAY_CHANCE;
    public static final ForgeConfigSpec.IntValue TREE_BIRCH_HEIGHT;
    public static final ForgeConfigSpec.IntValue TREE_BIRCH_RADIUS;
    public static final ForgeConfigSpec.IntValue TREE_SPRUCE_HEIGHT;
    public static final ForgeConfigSpec.IntValue TREE_SPRUCE_RADIUS;
    public static final ForgeConfigSpec.IntValue MUSHROOM_STEM_HEIGHT;
    public static final ForgeConfigSpec.IntValue MUSHROOM_CANOPY_RADIUS;
    public static final ForgeConfigSpec.IntValue MUSHROOM_CANOPY_ATTEMPTS;
    public static final ForgeConfigSpec.DoubleValue MUSHROOM_SPAWN_CHANCE;
    public static final ForgeConfigSpec.DoubleValue MUSHROOM_DIE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue MYCELIUM_SPREAD_CHANCE;
    public static final ForgeConfigSpec.DoubleValue DIRT_PLANT_CHANCE;
    public static final ForgeConfigSpec.DoubleValue WOOD_SAWDUST_CHANCE;
    public static final ForgeConfigSpec.DoubleValue WORM_MOVE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue WORM_AERATE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue WORM_SPAWN_CHANCE;
    public static final ForgeConfigSpec.DoubleValue WORM_BRUSH_DENSITY;
    public static final ForgeConfigSpec.DoubleValue ANT_MOVE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue ANT_TRAIL_CHANCE;
    public static final ForgeConfigSpec.DoubleValue ANT_BITE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue BLOOD_CLOT_CHANCE;
    public static final ForgeConfigSpec.DoubleValue BLOOD_CLOT_TEMP;
    public static final ForgeConfigSpec.IntValue GOO_VISCOSITY;
    public static final ForgeConfigSpec.DoubleValue GOO_DRIP_CHANCE;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();

        b.comment("Simulation speed").push("simulation");
        PARTICLE_DELAY = b.comment("Game ticks between simulation steps of each particle block.",
                        "Higher = slower simulation but much less server load. 2 = 10 TPS per pass (default).")
                .defineInRange("particleDelayTicks", PARTICLE_DELAY_DEFAULT, 1, 20);
        SIM_STRIDE = b.comment("Process only one slice of each layer per step, cycling through the rest.",
                        "1 processes every voxel every step; higher values trade responsiveness for load.")
                .defineInRange("simulationStride", SIM_STRIDE_DEFAULT, 1, 8);
        SIMULATION_PASSES_PER_STEP = b.comment("Complete simulation iterations run per active particle-block tick.",
                        "1 pass with delay 2 gives 10 TPS (default); raise for faster voxels.")
                .defineInRange("simulationPassesPerStep", SIM_PASSES_DEFAULT, 1, 12);
        MOTION_PASSES = b.comment("Extra simulation passes multiplied with the TPS passes.",
                        "More passes = faster falling at the same per-pass distance, at a CPU cost.")
                .defineInRange("motionPasses", MOTION_PASSES_DEFAULT, 1, 8);
        CHEMISTRY_PASSES = b.comment("Full chemistry passes per block step (reactions, heat, spreading).",
                        "Higher = faster chemistry, but each update changes more and can look choppy.")
                .defineInRange("chemistryPasses", CHEMISTRY_PASSES_DEFAULT, 1, 4);
        BLOCK_SYNC_INTERVAL_TICKS = b.comment("Game ticks between block-entity syncs while a field is moving.",
                        "Every dirty voxel block sends its cells to the client; 1 syncs every tick.",
                        "Lower = smoother voxel motion, higher = less network/CPU load.")
                .defineInRange("blockSyncIntervalTicks", BLOCK_SYNC_INTERVAL_DEFAULT, 1, 40);
        SYNCS_PER_TICK = b.comment("Voxel updates sent to the client per game tick (sub-tick syncs).",
                        "More updates = smoother motion between ticks, at a network and CPU cost.")
                .defineInRange("syncsPerTick", SYNCS_PER_TICK_DEFAULT, 1, 64);
        AIR_STEP_INTERVAL = b.comment("Steps between coarse air/pressure-grid updates. Higher is cheaper.",
                        "10 is the shipped default: wind and convection stay usable at a tenth of the cost.")
                .defineInRange("airStepInterval", AIR_STEP_INTERVAL_DEFAULT, 1, 16);
        SIMULATION_RANGE_CHUNKS = b.comment("Chunks around each player that keep simulating.",
                        "Particles in farther chunks sleep. 0 simulates every loaded chunk.")
                .defineInRange("simulationRangeChunks", 3, 0, 16);
        MAX_REACTIONS_PER_STEP = b.comment("Maximum reactions that may fire per voxel block per step.",
                        "0 disables the budget. Bounded reactions keep a crowded scene from spiking.")
                .defineInRange("maxReactionsPerStep", MAX_REACTIONS_DEFAULT, 0, 512);
        SIM_TICK_BUDGET_MS = b.comment("Milliseconds of voxel simulation ALL fields together may spend per game tick.",
                        "Extra passes stop when it is spent, and a field that would start with nothing left is",
                        "deferred to the next tick. Bounds the server tick cost as more fields become active.")
                .defineInRange("simTickBudgetMs", 25, 1, 100);
        SIM_MAX_DEFER_TICKS = b.comment("Max ticks in a row one field's whole step may be deferred by the budget.",
                        "At the cap the field always runs, so no field can starve.")
                .defineInRange("simMaxDeferTicks", 3, 0, 20);
        SIM_FORCED_BUDGET_MS = b.comment("Wall budget per tick for fields forced to run by the defer cap.",
                        "Under sustained overload the rest stay deferred so the server tick can recover",
                        "and the deferred queue drains. Light scenes run the full set as before.")
                .defineInRange("simForcedBudgetMs", 10, 1, 50);
        SIM_MIXED_SLEEP_STEPS = b.comment("Consecutive write-free simulation steps required before a mixed",
                        "field of inert matter may sleep. Higher = more conservative.")
                .defineInRange("simMixedSleepSteps", 20, 1, 200);
	        MAX_DUST_FIELDS = b.comment("Hard cap on live voxel fields (each costs roughly 250 KB of heap).",
                        "Lower it if heavy reaction scenes run the JVM out of memory; matter that would",
                        "need a new field past the cap is simply not created.")
                .defineInRange("maxDustFields", 4096, 256, 8192);
        ENERGY_DELAY = b.comment("Game ticks between movement steps of each energy projectile.")
                .defineInRange("energyDelayTicks", 1, 1, 10);
        CLONE_INTERVAL = b.comment("Game ticks between each particle a Clone block emits.")
                .defineInRange("cloneIntervalTicks", 1, 1, 100);
        BRUSH_RADIUS = b.comment("Default Atomizer scaler. 0/1 place one voxel, 2..12 place that exact",
                        "count inside one field, and higher values are the normal growing globe radius.")
                .defineInRange("brushRadius", 8, 0, 512);
        BRUSH_BLOCK_RADIUS = b.comment("Brush radius in whole blocks for placing static block elements.")
                .defineInRange("brushBlockRadius", 2, 0, 6);
        BRUSH_BLOCK_FILL_CHANCE = b.comment("Fill probability inside the whole-block brush sphere.")
                .defineInRange("brushBlockFillChance", 0.35D, 0.0D, 1.0D);
        MAX_BRUSH_RADIUS = b.comment("Maximum Atomizer brush radius in voxels, changed with [ and ].",
                        "Larger values allow very large brushes.")
                .defineInRange("maxBrushRadius", 512, 8, 2048);
        BRUSH_DENSITY_THRESHOLD = b.comment("Legacy density ramp threshold; brushes are now always full globes.")
                .defineInRange("brushDensityThreshold", 12, 1, 512);
        BRUSH_BASE_DENSITY = b.comment("Fill probability for the atomizer spray. 1.0 paints a solid globe.")
                .defineInRange("brushBaseDensity", 1.0D, 0.05D, 1.0D);
        DISPENSER_BRUSH_DENSITY = b.comment("Fill probability for a dispenser's atomizer cloud.")
                .defineInRange("dispenserBrushDensity", 0.42D, 0.05D, 1.0D);
        BRUSH_DENSITY_MAX = b.comment("Fill probability at the maximum brush radius. 1.0 fills the sphere.")
                .defineInRange("brushDensityMax", 1.0D, 0.1D, 1.0D);
        BRUSH_EMISSION = b.comment("Fraction of the brush globe the wand emits each tick while spraying.",
                        "1.0 emits a full globe every tick; lower values thin the stream.")
                .defineInRange("brushEmission", BRUSH_EMISSION_DEFAULT, 0.05D, 1.0D);
        SPRAY_CADENCE = b.comment("Ticks between wand spray emissions.",
                        "1 emits every tick (the most continuous stream); higher emits bigger, rarer globes.")
                .defineInRange("sprayCadence", SPRAY_CADENCE_DEFAULT, 1, 6);
        BRUSH_WRITES_PER_CALL = b.comment("Maximum voxel writes in one atomizer spray tick.",
                        "Large values let big brushes place in one stroke.")
                .defineInRange("brushWritesPerCall", 16_000_000, 64, Integer.MAX_VALUE);
        PLACED_VOXEL_SPHERE_RADIUS = b.comment("Radius in voxels of the sphere laid by placing an element item.",
                        "The whole sphere is placed in free space in front of the clicked face.")
                .defineInRange("placedVoxelSphereRadius", 2, 0, 32);
        ATOMIZER_LEVEL_ONE_RADIUS = b.comment("Legacy radius setting. Scaler 0 and 1 now place one exact voxel.")
                .defineInRange("brushLevelOneRadius", 0, 0, 32);
        ATOMIZER_LEVEL_TWO_RADIUS = b.comment("Legacy radius setting. Scaler 2 now places two exact voxels.")
                .defineInRange("brushLevelTwoRadius", 2, 1, 64);
        ATOMIZER_LEVEL_SCALE = b.comment("Legacy pre-13 radius step. Exact voxel counts are used through scaler 12.")
                .defineInRange("brushLevelScale", 1.0D, 0.25D, 8.0D);
        ATOMIZER_HIGH_LEVEL_START = b.comment("Scaler level where the fast-growth globe curve takes over.",
                        "Scaler 0/1 place one voxel; 2 through 12 place that exact number in one field;",
                        "the normal globe curve resumes above 12.")
                .defineInRange("brushHighLevelStart", 12, 2, 256);
        ATOMIZER_HIGH_LEVEL_SCALE = b.comment("Radius gained per Atomizer level above brushHighLevelStart.",
                        "2.0 means each [ press after level 12 adds two voxel radii.")
                .defineInRange("brushHighLevelScale", 2.0D, 0.25D, 8.0D);
        THERMITE_MAKES_LAVA = b.comment("If true, burning thermite turns into lava source blocks.")
                .define("thermiteMakesLava", true);
        b.pop();

        b.comment("Client voxel rendering budget. A house full of water should stay smooth.").push("rendering");
        RENDER_REFRESH_MS = b.comment("Minimum milliseconds between voxel mesh rebuilds while a pile is moving.",
                        "The renderer keeps cached GPU buffers and only re-uploads at this interval.",
                        "Lower values make motion smoother at higher GPU cost.")
                .defineInRange("renderRefreshMs", RENDER_REFRESH_MS_DEFAULT, 0, 500);
        RENDER_FAST_EMIT = b.comment("Specialised emitter for ordinary billboard voxels (1 = on, 0 = general path).",
                        "Both paths emit identical geometry; this only A/Bs the CPU cost.")
                .defineInRange("renderFastBillboard", 1, 0, 1);
        RENDER_INSTANCED = b.comment("GPU-instanced billboard renderer (1 = on, the default; 0 = legacy renderer).",
                        "Turn it off only by switching this to 0: the instanced path falls back to legacy",
                        "automatically on unsupported hardware (needs OpenGL 3.3) or any GL failure.")
                .defineInRange("renderInstanced", 1, 0, 1);
        INSTANCED_TEXTURE = b.comment("Per-voxel brightness variation for instanced billboards, in percent.",
                        "Derived from the world voxel position (stable across rebuilds) and centred on the",
                        "current colour. 0 = off, 100 = strongest.")
                .defineInRange("instancedTexture", 40, 0, 100);
        MAX_DRAWN_QUADS_PER_FRAME = b.comment("Global voxel quads drawn per frame across every dust block.",
                        "Large scenes thin out exposed pixels evenly; this is a GPU load cap.")
                .defineInRange("maxDrawnQuadsPerFrame", MAX_QUADS_DEFAULT, 10000, Integer.MAX_VALUE);
        MAX_RENDER_PIXELS_PER_BLOCK = b.comment("Maximum visible voxel pixels drawn per block.",
                        "Large fields need a high cap to avoid missing voxels.")
                .defineInRange("maxRenderPixelsPerBlock", MAX_PIXELS_DEFAULT, 256, Integer.MAX_VALUE);
        PRESSURE_STEP_INTERVAL = b.comment("Steps between per-voxel pressure diffusion passes.")
                .defineInRange("pressureStepInterval", PRESSURE_STEP_INTERVAL_DEFAULT, 1, 32);
        FALL_SPEED_MULTIPLIER = b.comment("Multiplier applied to every element's fall steps.",
                        "Adjusted by the slider in Simulation settings (5 .. 1000000000000), default 800000 (160x).",
                        "The effective fall cap scales with this value, so the whole range changes speed.")
                .defineInRange("fallSpeedMultiplier", FALL_SPEED_DEFAULT, FALL_SPEED_MIN, FALL_SPEED_MAX);
        FALL_STEP_CAP = b.comment("Maximum cells one loose voxel may cross in a single simulation pass.",
                        "Lower keeps a falling plume coherent; higher lets it skip ahead faster.")
                .defineInRange("fallStepCap", FALL_STEP_CAP_DEFAULT, 1, 64);
        PERF_LOG = b.comment("Log per-subsystem tick timings (sim/air/pressure/grav/sync) every 30s.",
                        "Measurement aid with slight overhead; leave off for normal play.")
                .define("perfLog", false);
        LIQUID_SPREAD_SPEED = b.comment("How fast settled liquids spread sideways, in percent (100 = shipped).",
                        "0 stops sideways spreading; higher repeats spread attempts, shortens rest cooldowns and loosens the level-pool gates.")
                .defineInRange("liquidSpreadSpeed", LIQUID_SPREAD_SPEED_DEFAULT, 0, 300);
        STREAM_SPEED = b.comment("Speed multiplier that also extends the spray along the motion direction.",
                        "Higher moves matter faster while the emitted stream stays filled instead of gapping.")
                .defineInRange("streamSpeed", STREAM_SPEED_DEFAULT, 1, 8);
        SPEED_SCALE = b.comment("Global speed multiplier for all voxel motion, in percent.",
                        "100 = full speed; the shipped default is 50%. Use verticalFallPercent for falling only.")
                .defineInRange("speedScale", SPEED_SCALE_DEFAULT, 1, 100);
        VERTICAL_FALL_PERCENT = b.comment("Vertical fall speed multiplier, in percent (100 = shipped speed).",
                        "Speeds up falling only - horizontal spreading, gas drift, reactions and heat are",
                        "untouched, unlike the global speed scale.")
                .defineInRange("verticalFallPercent", VERTICAL_FALL_DEFAULT, 100, 2000);
        LIQUID_SPEED_PERCENT = b.comment("Liquid-only speed multiplier, in percent (100 = shipped).",
                        "Raises or lowers how fast water, lava, mercury and other liquids fall",
                        "without touching powders, gases or reactions.")
                .defineInRange("liquidSpeedPercent", LIQUID_SPEED_DEFAULT, 1, 500);
        MOTION_SMOOTHNESS = b.comment("Sim-side motion smoothness, in percent (100 = shipped).",
                        "Higher: gentler fall acceleration, longer spread cooldowns, stickier headings - calmer voxels. Lower: snappier, livelier motion.")
                .defineInRange("motionSmoothness", MOTION_SMOOTHNESS_DEFAULT, 0, 300);
        FALL_STEP_VARIATION = b.comment("Deterministic per-element variation in fall steps.",
                        "0 keeps the old weight-only speeds; 0.35 makes heavy and light matter visibly different.")
                .defineInRange("fallStepVariation", 0.35D, 0.0D, 1.0D);
        MAX_FALL_STEPS_LOOSE = b.comment("Hard cap on loose voxel sub-steps per simulation tick.",
                        "Kept as a config ceiling so faster presets cannot stall a dense scene.")
                .defineInRange("maxFallStepsLoose", 8192, 1, 16384);
        MAX_FALL_STEPS_BLOCKS = b.comment("Hard cap on full-block element sub-steps per simulation tick.")
                .defineInRange("maxFallStepsBlocks", 16384, 1, 32768);
        CONTACT_LIFETIME_BOOST_TICKS = b.comment("Lifetime added when a voxel keeps touching another element.",
                        "Mixed piles survive longer than isolated dust instead of vanishing in holes.")
                .defineInRange("contactLifetimeBoostTicks", 600, 0, 12000);
        CONTACT_LIFETIME_CHANCE = b.comment("Chance per aging pass that a touching voxel gets the lifetime boost.")
                .defineInRange("contactLifetimeChance", 0.20D, 0.0D, 1.0D);
        COLOR_VARIATION = b.comment("Two-tone colour spread applied to every element voxel.")
                .defineInRange("colorVariation", 0.14D, 0.0D, 0.5D);
        VOXEL_DENSITY = b.comment("Reference density used to brighten fast-moving gas pixels.")
                .defineInRange("voxelDensity", 300.0D, 1.0D, 1000.0D);
        STATIC_SHININESS = b.comment("Strength of the subtle highlight on static voxel surfaces.")
                .defineInRange("staticShininess", 0.35D, 0.0D, 1.0D);
        PRESSURE_COLOR_STRENGTH = b.comment("How much high/low pressure shifts a voxel colour.")
                .defineInRange("pressureColorStrength", 0.22D, 0.0D, 1.0D);
        VELOCITY_COLOR_STRENGTH = b.comment("How much movement speed brightens a moving voxel.")
                .defineInRange("velocityColorStrength", 0.18D, 0.0D, 1.0D);
        RENDER_SECONDARY_FRACTION = b.comment("Fraction of visible pixels also drawn as a smaller offset pixel.",
                        "Kept low by default because each extra pixel doubles GPU overdraw in dense fields.")
                .defineInRange("secondaryPixelFraction", SECONDARY_FRACTION_DEFAULT, 0.0D, 0.5D);
        RENDER_SECONDARY_CAP_FRACTION = b.comment("Maximum secondary pixels as a fraction of the render cap.")
                .defineInRange("secondaryPixelCapFraction", 0.04D, 0.0D, 0.5D);
        RENDER_SECONDARY_SCALE = b.comment("Size of a secondary pixel relative to a normal voxel pixel.")
                .defineInRange("secondaryPixelScale", 0.45D, 0.1D, 0.9D);
        RENDER_SECONDARY_DROP = b.comment("Downward offset of a secondary pixel, in voxel units.")
                .defineInRange("secondaryPixelDrop", 0.25D, 0.0D, 0.9D);
        RENDER_LIQUID_EDGE_SHRINK = b.comment("How much a liquid pixel shrinks per source-distance step.")
                .defineInRange("liquidEdgeShrinkPerStep", 0.01D, 0.0D, 0.05D);
        RENDER_LIQUID_EDGE_MIN_SCALE = b.comment("Smallest scale applied to a far-travelled liquid pixel.")
                .defineInRange("liquidEdgeMinScale", 0.65D, 0.2D, 1.0D);
        RENDER_CULL_SAME_INTERIOR = b.comment("Hide liquid/gas voxels completely surrounded by the same element.",
                        "Only invisible interiors are skipped; every exposed surface pixel is still drawn.")
                .define("cullSameElementInterior", true);
        RENDER_BILLBOARD_EPSILON = b.comment("Legacy camera-bucket knob from the direct vertex-buffer renderer.",
                        "The renderer now emits through the normal render buffer, so this value is kept only for old configs.")
                .defineInRange("billboardBasisEpsilon", 0.08D, 0.0D, 0.5D);
        FIRE_REACTION_COLOR_WEIGHT = b.comment("Share of the reacting fire element's colour in reaction sparks.")
                .defineInRange("fireReactionColorWeight", 0.75D, 0.0D, 1.0D);
        REACTION_COLOR_SATURATION = b.comment("Colour boost applied to every reaction flash.",
                        "1.0 keeps the authored palette; higher values make pair colours more vivid.")
                .defineInRange("reactionColorSaturation", 1.30D, 0.0D, 2.5D);
        FIRE_GLOW_R = b.defineInRange("fireGlowRed", 55, 0, 255);
        FIRE_GLOW_G = b.defineInRange("fireGlowGreen", 40, 0, 255);
        FIRE_GLOW_B = b.defineInRange("fireGlowBlue", 20, 0, 255);
        FIREWORK_RAINBOW_SPEED = b.defineInRange("fireworkRainbowSpeed", 0.35D, 0.0D, 4.0D);
        EXOTIC_RAINBOW_SPEED = b.defineInRange("exoticRainbowSpeed", 0.18D, 0.0D, 4.0D);
        SMOKE_HUE_SPEED = b.defineInRange("smokeHueSpeed", 0.02D, 0.0D, 1.0D);
        RAINBOW_ON_CREATE = b.comment("Give freshly created fireworks/exotic voxels their rainbow colour.")
                .define("rainbowOnCreate", true);
        RAINBOW_ACTIVATION_TEMP = b.comment("Temperature that activates a new rainbow voxel's animation.",
                        "Below this it keeps a static rainbow until heat, pressure or a reaction activates it.")
                .defineInRange("rainbowActivationTemp", 60.0D, 0.0D, 1000.0D);
        RAINBOW_ACTIVATION_PRESSURE = b.comment("Absolute particle pressure that activates a rainbow animation.")
                .defineInRange("rainbowActivationPressure", 25.0D, 0.0D, 100.0D);
        FIREWORK_ROCKET_COUNT = b.comment("Number of rocket bursts emitted by block-form fireworks powder.")
                .defineInRange("fireworkRocketCount", 8, 1, 32);
        FIREWORK_BURST_COUNT = b.comment("Number of colour bursts drawn at the exact parent voxel.")
                .defineInRange("fireworkBurstCount", 3, 1, 12);
        FIREWORK_ROCKET_SPREAD_VOXELS = b.comment("Maximum offset of a rocket from the parent voxel.",
                        "0 keeps every burst centred on the voxel that reacted.")
                .defineInRange("fireworkRocketSpreadVoxels", 0.0D, 0.0D, 16.0D);
        FIREWORK_BURST_POWER = b.comment("Power of the immediate firework flash at the parent voxel.")
                .defineInRange("fireworkBurstPower", 2.0D, 0.5D, 8.0D);
        b.pop();

        b.comment("Shrink gas: permanent/camera mode, exposure duration and smallest legacy player scale.").push("effects");
        SHRINK_DURATION_TICKS = b.comment("Ticks at full shrink. In permanent mode this is only a scale reference.",
                        "Milk is the only cure while shrinkPermanentUntilMilk is true.")
                .defineInRange("shrinkDurationTicks", 72000, 20, Integer.MAX_VALUE);
        SHRINK_MIN_SCALE = b.comment("Legacy scale multiplier used when camera mode is disabled.")
                .defineInRange("shrinkMinScale", 0.03D, 0.02D, 0.9D);
        SHRINK_CAMERA_MODE = b.comment("Reduce a shrunken player to a two-pixel-tall camera with no drawn model.",
                        "The hitbox is one voxel wide so the Tiny World shell is passable, but one pixel taller")
                .define("shrinkCameraMode", true);
        SHRINK_VOXEL_SIZE = b.comment("Voxel edge used by the shrunken camera. Width is one voxel, height two. 1/16 block.")
                .defineInRange("shrinkVoxelSize", 0.0625D, 0.02D, 0.5D);
        SHRINK_PERMANENT = b.comment("Keep the player shrunken until milk instead of fading back after the timer.")
                .define("shrinkPermanentUntilMilk", true);
        SHRINK_JUMP_AMPLIFIER = b.comment("Jump Boost amplifier granted while shrunk. 0 disables the boost.")
                .defineInRange("shrinkJumpAmplifier", 1, 0, 4);
        SHRINK_REFRESH_TICKS = b.comment("Ticks of shrink added each time the player keeps touching the gas.")
                .defineInRange("shrinkRefreshTicks", 20, 1, 200);
        SHRINK_MAX_DURATION_TICKS = b.comment("Hard cap on the stored shrink timer. Cannot be lower than the full duration.")
                .defineInRange("shrinkMaxDurationTicks", 72000, 20, Integer.MAX_VALUE);
        SHRINK_VOXEL_LIFETIME_TICKS = b.comment("Base lifetime of loose shrink-gas voxels before they evaporate.")
                .defineInRange("shrinkVoxelLifetimeTicks", 600, 20, 12000);
        CONSUME_WATER_FOOD = b.comment("Food points restored by drinking one water voxel from the crouch GUI.")
                .defineInRange("consumeWaterFood", 1, 0, 20);
        CONSUME_WATER_SATURATION = b.comment("Saturation restored by drinking one water voxel.")
                .defineInRange("consumeWaterSaturation", 0.3D, 0.0D, 20.0D);
        CONSUME_GLUCOSE_FOOD = b.comment("Food points restored by eating one glucose voxel from the crouch GUI.")
                .defineInRange("consumeGlucoseFood", 2, 0, 20);
        CONSUME_GLUCOSE_SATURATION = b.comment("Saturation restored by eating one glucose voxel.")
                .defineInRange("consumeGlucoseSaturation", 0.6D, 0.0D, 20.0D);
        CONSUME_GENERIC_FOOD = b.comment("Food points restored by one non-food element voxel. 0 keeps the economy strict.")
                .defineInRange("consumeGenericFood", 0, 0, 20);
        CONSUME_MAX_COUNT = b.comment("Largest number of matching voxels the consume screen may eat at once.")
                .defineInRange("consumeMaxCount", 4096, 1, 65536);
        CONSUME_EFFECTS = b.comment("Apply the element's assigned potion effect when a voxel is eaten.")
                .define("consumeElementEffects", true);
        CONSUME_EFFECT_TICKS = b.comment("Base duration in ticks of an element's assigned potion effect.",
                        "Duration grows one step for every CONSUME_EFFECT_TIER_VOXELS voxels eaten at once.")
                .defineInRange("consumeEffectTicks", 200, 1, 12000);
        CONSUME_EFFECT_TIER_VOXELS = b.comment("Voxels eaten in one drink per extra potion level/duration step.",
                        "Gel's JUMP I becomes JUMP III after 50 voxels with the default 25.")
                .defineInRange("consumeEffectTierVoxels", 25, 1, 4096);
        CONSUME_EFFECT_MAX_TIER = b.comment("Maximum extra potion levels gained by eating many voxels.")
                .defineInRange("consumeEffectMaxTier", 8, 0, 16);
        CONSUME_EFFECT_MAX_TICKS = b.comment("Hard cap on a scaled potion effect's duration in ticks.")
                .defineInRange("consumeEffectMaxTicks", 24000, 1, 120000);
        CONSUME_COMPOUND_EFFECTS = b.comment("Add a companion potion effect when a large batch is consumed.")
                .define("consumeCompoundEffects", true);
        CONSUME_COMPOUND_TIER = b.comment("Effect tier at which the companion potion is added.")
                .defineInRange("consumeCompoundTier", 1, 0, 16);
        CONSUME_FIRE_DAMAGE = b.comment("Damage dealt by eating one fire voxel instead of a potion effect.")
                .defineInRange("consumeFireDamage", 0.5D, 0.0D, 20.0D);
        CONSUME_SHRINK_EFFECT = b.comment("Eating a shrink voxel applies the same permanent shrink as the gas.")
                .define("consumeShrinkEffect", true);
        CONSUME_REACH_BLOCKS = b.comment("Maximum reach for crouch-right-click eating and the consume GUI.",
                        "Raised so a very small player can still eat the voxel under their feet.")
                .defineInRange("consumeReachBlocks", 8.0D, 1.0D, 24.0D);
        b.pop();

        b.comment("Powder Toy–style physics toggles (like the in-game Settings dialog).").push("powder_toy");
        HEAT_SIMULATION = b.comment("Heat conduction between voxels. Disable only for debugging.")
                .define("heatSimulation", true);
        GRAVITY_ENABLED = b.comment("Master gravity switch. False stops all loose voxels falling.",
                        "The Atomizer Settings tab can toggle this while playing.")
                .define("gravityEnabled", true);
        NEWTONIAN_GRAVITY = b.comment("GRAV pulls with F ∝ 1/r² (Newtonian). Disable for cheaper radial suck.")
                .define("newtonianGravity", true);
        GRAV_BLOB_DISK_ORBIT = b.comment("Use a flat accretion disk for GRAV-pulled blob entities instead of a 3D orbit.")
                .define("gravBlobDiskOrbit", false);
        AMBIENT_HEAT = b.comment("Particles slowly drift toward ambient air temperature.")
                .define("ambientHeatSimulation", true);
        WATER_EQUALISATION = b.comment("Liquids equalize height more aggressively (PT water equalisation).")
                .define("waterEqualisation", true);
        AIR_SIMULATION = b.comment("Pressure / wind grid that shoves loose particles.")
                .define("airSimulation", true);
        AMBIENT_TEMPERATURE = b.comment("Ambient air temperature in °C (PT default 22).")
                .defineInRange("ambientAirTemperature", 22.0D, -273.0D, 2000.0D);
        AMBIENT_PRESSURE = b.comment("Base ambient air pressure bias.")
                .defineInRange("ambientAirPressure", 0.0D, -50.0D, 50.0D);
        VORTICITY = b.comment("How strongly air swirls (vorticity confinement style).")
                .defineInRange("vorticityConfinement", 0.10D, 0.0D, 1.0D);
        GRAVITY_STRENGTH = b.comment("Multiplier for radial GRAV pull strength. Higher is more violent.")
                .defineInRange("gravityStrength", 8.0D, 0.1D, 20.0D);
        GRAV_POWER_MULTIPLIER = b.comment("Overall power scale for GRAV. 60 means sixty times the original pull.",
                        "This scales attraction strength and how often matter is dragged; travel distance is separate.")
                .defineInRange("gravPowerMultiplier", 100.0D, 1.0D, 100.0D);
        RADIO_ENERGY_BUILDUP = b.comment("Radioactive elements store energy and eventually detonate.")
                .define("radioactiveEnergyBuildup", true);
        b.pop();

        b.comment("Particles slowly dissipate, like dust in The Powder Toy.").push("lifetime");
        PARTICLE_LIFETIME = b.comment("Enable particle dissipation. Disable for permanent builds.")
                .define("enabled", true);
        PARTICLE_LIFETIME_MULTIPLIER = b.comment("Multiplier applied to every element's base lifetime.")
                .defineInRange("multiplier", 1.0D, 0.1D, 10.0D);
        GAS_DECAY_START = b.comment("Travel distance in voxels after which drifting gases and energy start to dissipate faster.")
                .defineInRange("gasDecayStart", 24, 0, 255);
        GAS_DECAY_DIVISOR = b.comment("Extra lifetime loss per this many voxels travelled past the decay start.",
                        "Lower = plumes die off much faster once they travel far.")
                .defineInRange("gasDecayDivisor", 16, 1, 64);
        GAS_DECAY_MAX = b.comment("Cap on the extra distance-decay lifetime loss (0 disables distance decay).")
                .defineInRange("gasDecayMax", 18, 0, 64);
        GAS_MAX_RANGE = b.comment("Hard travel range in voxels from the source for gases/energy (0 = unlimited).",
                        "Past this distance the voxel is removed outright.")
                .defineInRange("gasMaxRange", 0, 0, 255);
        COAL_GUNPOWDER_STEPS = b.comment("Steps of lava exposure before coal dust cooks into gunpowder.")
                .defineInRange("coalToGunpowderSteps", 120, 10, 250);
        b.pop();

        b.comment("Ground reaction item drops. Every chance is scaled down 20x globally.").push("drops");
        REACTION_DROP_CHANCE = b.comment("Base chance for a supported reaction to drop its item.",
                        "Reactions are rolled constantly, so item drops are super rare on purpose:",
                        "the effective chance is capped at 1 in 500,000 per reaction no matter what",
                        "this is set to, so an old config cannot turn the world into an item fountain.",
                        "A matching vanilla item is now the primary reward; Powdercraft element items",
                        "are kept as a much rarer bonus. Hand-authored drops are scaled too.")
                .defineInRange("reactionDropChance", 1.0E-6D, 0.0D, 1.0D);
        DROP_SCALE = b.comment("Global multiplier for every mod drop chance. 0.0025 is another 20x",
                        "rarer than the previous 0.05 scale. Set to 0 to disable random drops entirely.")
                .defineInRange("dropScale", 0.0025D, 0.0D, 1.0D);
        MAX_DROPS_PER_TICK = b.defineInRange("maxDropsPerTick", 1, 0, 256);
        MAX_DROPS_PER_SECOND = b.defineInRange("maxDropsPerSecond", 1, 0, 2048);
        b.pop();

        b.comment("The '=' key clears loose particles around the player. Osmium portal frames and portal surfaces are preserved.").push("clearing");
        CLEAR_RADIUS = b.defineInRange("clearRadius", 64, 8, 128);
        CLEAR_MAX_BLOCKS = b.defineInRange("clearMaxBlocks", 4096, 64, 32768);
        b.pop();

        b.comment("Explosion chamber and the Mekanism steam/turbine loop. All values are tunable.").push("steam_loop");
        BLAST_NITR_ENERGY = b.comment("FE produced by one NITR blast before the buffer cap.",
                        "NITR is the large, fast burst.").defineInRange("nitrEnergy", 12000, 0, 1_000_000);
        BLAST_C4_ENERGY = b.comment("FE produced by one C-4 blast before the buffer cap.",
                        "C-4 is the smaller controlled charge.").defineInRange("c4Energy", 5000, 0, 1_000_000);
        BLAST_GUN_ENERGY = b.comment("FE produced by one gunpowder blast before the buffer cap.",
                        "Gunpowder is the smallest charge.").defineInRange("gunEnergy", 1200, 0, 1_000_000);
        BLAST_NITR_PRESSURE = b.defineInRange("nitrPressure", 90.0D, 1.0D, 1000.0D);
        BLAST_C4_PRESSURE = b.defineInRange("c4Pressure", 35.0D, 1.0D, 1000.0D);
        BLAST_GUN_PRESSURE = b.defineInRange("gunPressure", 10.0D, 1.0D, 1000.0D);
        PRESSURE_TO_STEAM_RATIO = b.comment("Steam millibuckets produced per unit of blast pressure.",
                        "Blast pressure is pushed into a nearby Mekanism gas tank as water vapour/steam.")
                .defineInRange("pressureToSteamRatio", 6.0D, 0.1D, 100.0D);
        BLAST_ENERGY_CAP_FRACTION = b.comment("One blast can never fill more than this fraction of an energy buffer.",
                        "0.05 means a single explosion tops up at most 5% of a connected buffer.")
                .defineInRange("blastEnergyCapFraction", 0.05D, 0.0D, 1.0D);
        CHAMBER_BLAST_LIMIT = b.comment("Blasts a chamber survives before it needs repair.")
                .defineInRange("chamberBlastLimit", 12, 1, 1024);
        CHAMBER_REPAIR_PER_INGOT = b.comment("Wear removed by one iron/steel ingot used on a chamber.")
                .defineInRange("chamberRepairPerIngot", 4, 1, 128);
        MAX_EXPLOSION_RADIUS_VOXELS = b.comment("Hard cap on voxel blast radius. 16 voxels is one block.",
                        "Blasts may now exceed one block; the dense in-field rewrite stays bounded by this cap.")
                .defineInRange("maxExplosionRadiusVoxels", 32, 1, 64);
        BLAST_RADIUS_MULTIPLIER = b.comment("Base radius multiplier applied to every chemical blast.")
                .defineInRange("blastRadiusMultiplier", 2.0D, 1.0D, 6.0D);
        MAX_BLAST_RADIUS_BLOCKS = b.comment("Hard cap on world-space blast radius, in blocks.",
                        "All visual and physical blast sources are clamped to this radius.")
                .defineInRange("maxBlastRadiusBlocks", 3.0D, 0.25D, 8.0D);
        MAX_BLAST_PARTICLES = b.comment("Hard cap on cosmetic particles emitted by one explosion.",
                        "Bigger blasts spread further and flash brighter without multiplying particles forever.")
                .defineInRange("maxBlastParticles", 220, 32, 600);
        BLAST_ANIMATED_COLORS = b.comment("Blast pixels pulse between their element colour and a blue/red accent.",
                        "No extra particles are spawned; only existing pixels change colour and size.")
                .define("blastAnimatedColors", true);
        BLAST_COLOR_ANIM_SPEED = b.comment("Radians per tick of the explosion colour pulse.")
                .defineInRange("blastColorAnimSpeed", 0.35D, 0.0D, 2.0D);
        BLAST_COLOR_PULSE_MIX = b.comment("How far a blast pixel leans toward its blue/red accent at peak pulse.")
                .defineInRange("blastColorPulseMix", 0.65D, 0.0D, 1.0D);
        BLAST_SPILL_BLOCKS = b.comment("How many blocks outside its parent field a blast may scorch.",
                        "Spill is written with a separate, much smaller budget than the dense in-field rewrite.")
                .defineInRange("blastSpillBlocks", 1, 0, 3);
        BLAST_SPILL_WRITES = b.comment("Maximum voxel writes in the bounded cross-block blast spill pass.")
                .defineInRange("blastSpillWrites", 96, 0, 512);
        BLAST_POWER_VARIANCE = b.comment("Random +/- fraction applied to each non-nuclear blast's power.")
                .defineInRange("blastPowerVariance", 0.35D, 0.0D, 1.0D);
        BLAST_CHAIN_CHANCE = b.comment("Chance that a nearby explosive is armed by a blast core.")
                .defineInRange("blastChainChance", 0.5D, 0.0D, 1.0D);
        GAS_IGNITION_TEMP_SCALE = b.comment("Flammable gases ignite at this fraction of their listed threshold.")
                .defineInRange("gasIgnitionTempScale", 0.75D, 0.1D, 2.0D);
        GAS_IGNITION_CHANCE = b.comment("Chance that a gas touching flame/lava actually catches each reaction pass.")
                .defineInRange("gasIgnitionChance", 0.65D, 0.0D, 1.0D);
        RADIOACTIVE_RAINBOW_RINGS = b.comment("Extra rainbow rings drawn around a radioactive explosion.")
                .defineInRange("radioactiveRainbowRings", 2, 0, 4);
        RADIOACTIVE_BLAST_BASE_POWER = b.comment("Base blast power of a radioactive detonation.")
                .defineInRange("radioactiveBlastBasePower", 0.8D, 0.0D, 16.0D);
        RADIOACTIVE_BLAST_RADIUS_POWER = b.comment("Blast power added per voxel of radioactive charge radius.")
                .defineInRange("radioactiveBlastRadiusPower", 0.9D, 0.0D, 16.0D);
        RADIOACTIVE_BLAST_POWER_CAP = b.comment("Hard cap on radioactive blast power.")
                .defineInRange("radioactiveBlastPowerCap", 4.0D, 0.5D, 32.0D);
        STEAM_DEVICE_RANGE = b.comment("Blocks searched for gas tanks, turbines and evaporation plants.")
                .defineInRange("steamDeviceRange", 8, 1, 32);
        TURBINE_SAFE_FILL = b.comment("Steam-tank fill fraction a turbine tolerates before it is damaged and stopped.",
                        "Overpressure vents the steam instead of exploding the turbine.")
                .defineInRange("turbineSafeFill", 0.80D, 0.01D, 1.0D);
        TURBINE_OVERPRESSURE_DAMAGE = b.defineInRange("turbineOverpressureDamage", 1, 0, 100);
        EVAPORATOR_HEAT_PER_EVENT = b.comment("Heat injected into a Thermal Evaporation Plant by nearby fire or lava.")
                .defineInRange("evaporatorHeatPerEvent", 5000.0D, 0.0D, 1.0E9D);
        FUSION_HEAT_PER_EVENT = b.comment("Heat injected when a Mekanism Fusion Reactor output is used as a heat source.")
                .defineInRange("fusionHeatPerEvent", 500000.0D, 0.0D, 1.0E12D);
        b.pop();

        b.comment("Legacy Powder Toy reaction defaults and their documented alternatives.").push("reactions");
        HYDROGEN_FUSION_ALTERNATIVE = b.comment("Default HYGN fusion is NBLE + NEUT + PHOT + PLSM (+10% ELEC).",
                        "Enable the testing alternative: NBLE + CO2 and/or OXYG instead.")
                .define("hydrogenFusionAlternative", false);
        OIL_NEUTRON_ONLY = b.comment("Default includes OIL at low pressure -> GAS (user testing).",
                        "Enable to use only NEUT + OIL -> GAS (wiki).")
                .define("oilNeutronOnly", false);
        WATER_ELECTROLYSIS_ENABLED = b.comment("Default WATR + ELEC -> OXYG + HYGN (user testing).",
                        "Disable for the wiki-style behaviour where electrons do not split water.")
                .define("waterElectronSplitting", true);
        WATER_REACTION_SKIP_CHANCE = b.comment("Chance that a reaction-created water voxel fizzles out.",
                        "Direct placement from a bucket or the wand is never skipped. 0.75 is the tuned default.")
                .defineInRange("waterReactionSkipChance", 0.75D, 0.0D, 1.0D);
        HYDROGEN_FUSION_PRESSURE = b.defineInRange("hydrogenFusionPressure", 50.0D, 1.0D, 1000.0D);
        HYDROGEN_FUSION_HEAT = b.defineInRange("hydrogenFusionHeat", 1000.0D, 0.0D, 100000.0D);
        HYDROGEN_FUSION_PRESSURE_GAIN = b.defineInRange("hydrogenFusionPressureGain", 30.0D, 0.0D, 1000.0D);
        HYDROGEN_FUSION_ELEC_CHANCE = b.defineInRange("hydrogenFusionElectronChance", 0.10D, 0.0D, 1.0D);
        TUNGSTEN_PRESSURE_DELTA = b.defineInRange("tungstenPressureDelta", 0.5D, 0.0D, 100.0D);
        WIFI_PRESSURE_THRESHOLD = b.defineInRange("wifiPressureThreshold", 15.0D, -100.0D, 1000.0D);
        GOLD_SPAWN_TEMP = b.defineInRange("goldSpawnTemp", 1200.0D, -273.0D, 100000.0D);

        b.comment("Chances and thresholds for the extended Powder Toy element laws.").push("extended_reactions");
        DIESEL_IGNITION_PRESSURE = b.defineInRange("dieselIgnitionPressure", 5.0D, -100.0D, 100.0D);
        HYDROGEN_DIESEL_PRESSURE = b.defineInRange("hydrogenDieselPressure", 8.0D, 0.0D, 100.0D);
        CAUS_GAS_PRESSURE = b.defineInRange("causticGasPressure", 3.0D, 0.0D, 100.0D);
        RFRG_LIQUEFY_PRESSURE = b.defineInRange("refrigerantLiquefyPressure", 2.0D, 0.0D, 100.0D);
        DEUT_CONDENSE_TEMP = b.defineInRange("deuteriumCondenseTemp", -230.0D, -273.0D, 0.0D);
        TRITIUM_CONDENSE_TEMP = b.defineInRange("tritiumCondenseTemp", -220.0D, -273.0D, 0.0D);
        DRY_ICE_FORM_TEMP = b.defineInRange("dryIceFormTemp", -78.0D, -273.0D, 0.0D);
        DRY_ICE_SUBLIME_TEMP = b.defineInRange("dryIceSublimeTemp", -70.0D, -273.0D, 0.0D);
        YEAST_GROW_TEMP_LOW = b.defineInRange("yeastGrowTempLow", 30.0D, -273.0D, 200.0D);
        YEAST_GROW_TEMP_HIGH = b.defineInRange("yeastGrowTempHigh", 44.0D, -273.0D, 200.0D);
        YEAST_DIE_TEMP = b.defineInRange("yeastDieTemp", 100.0D, 0.0D, 1000.0D);
        DIRTY_DUST_BURN_TEMP = b.defineInRange("dirtyDustBurnTemp", 200.0D, 0.0D, 2000.0D);
        GOLD_NEUTRON_CHANCE = b.defineInRange("goldNeutronAbsorbChance", 0.14D, 0.0D, 1.0D);
        CLST_WATER_CHANCE = b.defineInRange("clusterWaterChance", 0.00067D, 0.0D, 1.0D);
        CAUS_ETCH_CHANCE = b.defineInRange("causticEtchChance", 0.05D, 0.0D, 1.0D);
        YEAST_GROW_CHANCE = b.defineInRange("yeastGrowChance", 0.02D, 0.0D, 1.0D);
        WARP_SWAP_CHANCE = b.defineInRange("warpSwapChance", 0.40D, 0.0D, 1.0D);
        EXOTIC_BREL_CHANCE = b.defineInRange("exoticBismuthChance", 0.10D, 0.0D, 1.0D);
        VIBRANIUM_EXOTIC_CHANCE = b.defineInRange("vibraniumExoticChance", 0.05D, 0.0D, 1.0D);
        CATALYST_VIBRANIUM_CHANCE = b.defineInRange("catalystVibraniumChance", 0.08D, 0.0D, 1.0D);
        BROKEN_METAL_THERMITE_CHANCE = b.defineInRange("brokenMetalThermiteChance", 0.02D, 0.0D, 1.0D);
        STEAM_CONDENSE_CHANCE = b.defineInRange("steamReturnChance", 0.25D, 0.0D, 1.0D);
        ALKALI_WATER_CHANCE = b.defineInRange("alkaliWaterChance", 0.55D, 0.0D, 1.0D);
        OXYGEN_IGNITE_CHANCE = b.defineInRange("oxygenIgniteChance", 0.35D, 0.0D, 1.0D);
        CARBONATION_CHANCE = b.defineInRange("carbonationChance", 0.18D, 0.0D, 1.0D);
        D2O_NEUTRON_CHANCE = b.defineInRange("heavyWaterNeutronChance", 0.30D, 0.0D, 1.0D);
        EXOTIC_NEUTRON_CHANCE = b.defineInRange("exoticNeutronChance", 0.08D, 0.0D, 1.0D);
        PLUTONIUM_NEUTRON_PRESSURE = b.defineInRange("plutoniumNeutronPressure", 25.0D, -100.0D, 1000.0D);
        POLONIUM_DECAY_CHANCE = b.defineInRange("poloniumDecayChance", 0.01D, 0.0D, 1.0D);
        SOAP_VIRUS_CHANCE = b.defineInRange("soapVirusChance", 0.18D, 0.0D, 1.0D);
        PLATINUM_CATALYST_CHANCE = b.defineInRange("platinumCatalystChance", 0.20D, 0.0D, 1.0D);
        NITRO_PRESSURE_CHANCE = b.defineInRange("nitroPressureChance", 0.02D, 0.0D, 1.0D);
        GRAVITY_BOMB_DELAY_TICKS = b.defineInRange("gravityBombDelayTicks", 100, 20, 200);
        GRAVITY_BOMB_PUSH = b.defineInRange("gravityBombPush", 60.0D, 1.0D, 1000.0D);
        GRAVITON_PULL_CHANCE = b.defineInRange("gravitonPullChance", 0.85D, 0.0D, 1.0D);
        WATER_FREEZE_TEMP = b.defineInRange("waterFreezeTemp", 0.0D, -100.0D, 100.0D);
        WATER_BOIL_TEMP = b.defineInRange("waterBoilTemp", 100.0D, 20.0D, 500.0D);
        SPARK_ELECTRIC_CHANCE = b.defineInRange("electricSparkChance", 0.30D, 0.0D, 1.0D);
        LIQUID_OXYGEN_CHANCE = b.defineInRange("liquidOxygenReactionChance", 0.45D, 0.0D, 1.0D);
        OZONE_FORM_CHANCE = b.defineInRange("ozoneFormChance", 0.08D, 0.0D, 1.0D);
        SPONGE_ABSORB_CHANCE = b.defineInRange("spongeAbsorbChance", 0.30D, 0.0D, 1.0D);
        GRAVITY_BOMB_STICK_CHANCE = b.defineInRange("gravityBombStickChance", 0.25D, 0.0D, 1.0D);
        EXOTIC_ELECTRON_CHANCE = b.defineInRange("exoticElectronChance", 0.06D, 0.0D, 1.0D);
        WOOD_SAWDUST_SPEED = b.defineInRange("woodSawdustSpeed", 1.5D, 0.0D, 8.0D);
        RUBIDIUM_REACTION_MULTIPLIER = b.defineInRange("rubidiumReactionMultiplier", 2.0D, 1.0D, 8.0D);
        GUNPOWDER_SPARK_CHANCE = b.defineInRange("gunpowderSparkChance", 0.50D, 0.0D, 1.0D);
        THERMITE_MOLTEN_CHANCE = b.defineInRange("thermiteMoltenChance", 0.25D, 0.0D, 1.0D);
        CARBONATION_RELEASE_TEMP = b.defineInRange("carbonationReleaseTemp", 40.0D, -50.0D, 500.0D);
        NITRO_PRESSURE_THRESHOLD = b.defineInRange("nitroPressureThreshold", 25.0D, -100.0D, 1000.0D);
        PLUTONIUM_NEUTRON_CHANCE = b.defineInRange("plutoniumNeutronChance", 0.20D, 0.0D, 1.0D);
        BROKEN_ELECTRONIC_EXOTIC_CHARGE = b.defineInRange("brokenElectronicExoticCharge", 60, 1, 255);
        THERMITE_MOLTEN_TEMP = b.defineInRange("thermiteMoltenTemp", 1400.0D, 0.0D, 100000.0D);
        CARBON_COMBUSTION_TEMP = b.defineInRange("carbonCombustionTemp", 500.0D, 0.0D, 100000.0D);
        ALUMINOTHERMY_TEMP = b.defineInRange("aluminothermyTemp", 1200.0D, 0.0D, 100000.0D);
        GRAVITON_SAMPLE_RADIUS = b.comment("Blocks searched around a graviton for matter to pull.")
                .defineInRange("gravitonSampleRadius", 12, 1, 128);
        GRAVITON_PULL_BLOCKS = b.comment("Blocks a single graviton grab moves matter toward the source.")
                .defineInRange("gravitonPullBlocks", 12, 1, 32);
        GRAVITON_SPEED_BLOCKS_PER_SECOND = b.comment("Average graviton pulls per second. 16 fits the 0.85 tick chance.")
                .defineInRange("gravitonSpeedBlocksPerSecond", 16.0D, 0.0D, 20.0D);
        GRAVITY_BOMB_RADIUS = b.defineInRange("gravityBombRadius", 4, 1, 16);
        GRAVITY_BOMB_STEPS = b.defineInRange("gravityBombSteps", 3, 1, 16);
        REACTION_SPARK_CHANCE = b.comment("Chance that a successful reaction emits a cosmetic spark pixel.")
                .defineInRange("reactionSparkChance", 0.10D, 0.0D, 1.0D);
        REACTION_SPARK_COUNT = b.comment("Pixels in one reaction flash, split between both reacting colours.",
                        "Radioactive reactions add one extra core pixel on top of this count.")
                .defineInRange("reactionSparkCount", 3, 1, 8);
        REACTION_VOXEL_CHANCE = b.comment("Chance that a reaction actually leaves a new product voxel.",
                        "This bounds the number of persistent particles in a busy reactor; cosmetic flashes are separate.")
                .defineInRange("reactionVoxelChance", 0.55D, 0.0D, 1.0D);
        REACTION_SPARK_BYPRODUCT_CHANCE = b.comment("Chance that a successful reaction leaves one short-lived Spark voxel.",
                        "Kept low so Spark reads as an electrical side effect instead of filling the field.")
                .defineInRange("reactionSparkByproductChance", 0.025D, 0.0D, 1.0D);
        RAD_STEAM_SPAWN_CHANCE = b.comment("Chance applied to radioactive steam emission sites.",
                        "Lower this when a radioactive pile produces too much green vapour.")
                .defineInRange("radSteamSpawnChance", 0.35D, 0.0D, 1.0D);
        CONTACT_CONDENSE_CHANCE = b.comment("Chance that steam touching a cold surface condenses into clean water.")
                .defineInRange("contactCondenseChance", 0.15D, 0.0D, 1.0D);
        CONTACT_QUENCH_CHANCE = b.comment("Chance that water touching very hot metal flashes to steam.")
                .defineInRange("contactQuenchChance", 0.20D, 0.0D, 1.0D);
        CONTACT_QUENCH_COOLING = b.comment("Degrees removed from a metal grain when it quenches water.")
                .defineInRange("contactQuenchCooling", 220.0D, 0.0D, 5000.0D);
        CONTACT_FERMENT_CHANCE = b.comment("Chance that yeast touching glucose ferments it into CO2.")
                .defineInRange("contactFermentChance", 0.08D, 0.0D, 1.0D);
        CONTACT_DECAY_CHANCE = b.comment("Chance that mycelium or mushroom decays nearby wood into dirt.")
                .defineInRange("contactDecayChance", 0.05D, 0.0D, 1.0D);
        CONTACT_PRISM_CHANCE = b.comment("Chance that a photon striking a mineral becomes a coloured photon.")
                .defineInRange("contactPrismChance", 0.18D, 0.0D, 1.0D);
        VIRUS_EAT_CHANCE = b.comment("Chance per reaction attempt that virus consumes a neighbouring voxel.")
                .defineInRange("virusEatChance", 0.08D, 0.0D, 1.0D);
        CLONE_COPIES = b.comment("How many voxels a touched Clone block emits each interval.")
                .defineInRange("cloneCopies", 3, 1, 16);
        CLONE_DUPE_CHANCE = b.comment("Chance of one extra cloned voxel per emission burst.")
                .defineInRange("cloneDupeChance", 0.25D, 0.0D, 1.0D);
        CLONE_RESET_ON_TOUCH = b.comment("Touching a Clone pixel with a different element clears its cached element.")
                .define("cloneResetOnTouch", true);

        b.comment("Extra laws that reuse existing elements: carbon compression, ozone decay, sponges, soap and acid digestion.");
        CARBON_DIAMOND_PRESSURE = b.defineInRange("carbonDiamondPressure", 40.0D, 0.0D, 1000.0D);
        CARBON_DIAMOND_TEMP = b.defineInRange("carbonDiamondTemp", 900.0D, 0.0D, 100000.0D);
        CARBON_DIAMOND_CHANCE = b.defineInRange("carbonDiamondChance", 0.05D, 0.0D, 1.0D);
        OZONE_DECAY_TEMP = b.defineInRange("ozoneDecayTemp", 120.0D, -273.0D, 10000.0D);
        OZONE_DECAY_CHANCE = b.defineInRange("ozoneDecayChance", 0.08D, 0.0D, 1.0D);
        SPONGE_RELEASE_TEMP = b.defineInRange("spongeReleaseTemp", 120.0D, -273.0D, 10000.0D);
        SPONGE_RELEASE_CHANCE = b.defineInRange("spongeReleaseChance", 0.10D, 0.0D, 1.0D);
        SOAP_BUBBLE_CHANCE = b.defineInRange("soapBubbleChance", 0.12D, 0.0D, 1.0D);
        RUST_ACID_CHANCE = b.defineInRange("rustAcidChance", 0.05D, 0.0D, 1.0D);
        GOO_ACID_CHANCE = b.defineInRange("gooAcidChance", 0.06D, 0.0D, 1.0D);
        BLOOD_ACID_CHANCE = b.defineInRange("bloodAcidChance", 0.06D, 0.0D, 1.0D);
        SPARK_GLASS_CHANCE = b.defineInRange("sparkGlassPhotonChance", 0.10D, 0.0D, 1.0D);

        b.comment("Physics tuning. GRAV now pulls only inside a small cube around each grain:",
                        "six voxels per axis by default. The old 64-block radial/far-field reach is gone.");
        GRAVITY_PULL_BLOCKS_PER_SECOND = b.defineInRange("gravityPullBlocksPerSecond", 12.0D, 0.0D, 16.0D);
        GRAVITY_CUBE_SIZE_VOXELS = b.comment("Side length of GRAV's pull cube, in voxels.",
                        "6 means three voxels behind and two ahead of the grain on each axis.")
                .defineInRange("gravityCubeVoxels", 16, 2, 16);
        // Legacy knobs remain defined so an old config file does not log unknown keys. GRAV ignores them.
        GRAVITY_REACH_BLOCKS = b.defineInRange("gravityReachBlocks", 10, 1, 128);
        GRAVITY_LOCAL_REACH_VOXELS = b.defineInRange("gravityLocalReachVoxels", 8, 1, 2048);
        GRAVITY_PACKED_REACH_BONUS = b.defineInRange("gravityPackedReachBonus", 0, 0, 64);
        GRAVITY_FAR_REACH_BLOCKS = b.defineInRange("gravityFarReachBlocks", 4, 1, 64);
        GRAVITY_SAMPLES_PER_STEP = b.defineInRange("gravitySamplesPerStep", 65536, 1, 1000000);
        GRAVITY_FAR_RAYS_PER_STEP = b.defineInRange("gravityFarRaysPerStep", 16, 0, 256);
        GRAVITY_MAX_MOVES_PER_STEP = b.defineInRange("gravityMaxMovesPerStep", 16384, 1, 1000000);
        GRAVITY_MOVES_PER_STEP = b.comment("Hard cap on voxel moves GRAV may perform per block per step.",
                        "Every source and post pass shares this budget. 0 = unlimited (not recommended).",
                        "This is what keeps a GRAV cluster from stalling the game and pinning the GPU.")
                .defineInRange("gravityMovesPerStep", 16384, 0, 200000);
        GRAVITY_PULL_STATIC = b.comment("Let GRAV pull solid element voxels, like The Powder Toy's GRAV.",
                        "False restores the old behaviour where only powders, liquids and gases moved.")
                .define("gravityPullStaticVoxels", true);
        GRAVITY_PASSES_PER_STEP = b.comment("How many GRAV pull passes run after normal movement each step.",
                        "Fewer passes with more travel per grab are faster; raise this only for stubborn piles.")
                .defineInRange("gravityPassesPerStep", 8, 1, 8);
        GRAVITY_THERMAL_SCALE = b.defineInRange("gravityThermalScale", 1.0D, 0.0D, 4.0D);
        GRAVITY_ENTITY_PULL_STRENGTH = b.defineInRange("gravityEntityPullStrength", 0.30D, 0.0D, 4.0D);
        GRAVITY_ENTITY_PULL_CAP = b.defineInRange("gravityEntityPullCap", 1.5D, 0.0D, 8.0D);
        GRAVITON_SAMPLES_PER_PULL = b.defineInRange("gravitonSamplesPerPull", 20, 1, 64);
        GRAVITON_PRESSURE_GAIN = b.defineInRange("gravitonPressureGain", 6.0D, 0.0D, 100.0D);
        GRAVITON_SELF_PULL = b.comment("Let a graviton fold every gravity source into its own core.")
                .define("gravitonSelfPull", true);
        GRAVITON_SOURCE_MERGE = b.comment("When true, GRAVITON, GRAV and GPMP all merge into the singularity.")
                .define("gravitonSourceMerge", true);
        GRAVITON_ENTITY_PULL_STRENGTH = b.comment("Velocity added per tick to mobs and players caught by a graviton.")
                .defineInRange("gravitonEntityPullStrength", 0.65D, 0.0D, 8.0D);
        GRAVITON_ENTITY_PULL_CAP = b.comment("Maximum approach speed imposed by a graviton singularity.")
                .defineInRange("gravitonEntityPullCap", 1.5D, 0.0D, 16.0D);
        GRAVITON_ENTITY_PULL_RADIUS_BLOCKS = b.comment("Blocks around a graviton that its singularity pulls entities from.")
                .defineInRange("gravitonEntityPullRadiusBlocks", 8, 1, 24);
        GRAVITY_BOMB_ARM_PRESSURE = b.defineInRange("gravityBombArmPressure", 3.0D, 0.0D, 100.0D);
        GRAVITY_BOMB_PRESSURE_FALLOFF = b.defineInRange("gravityBombPressureFalloff", 1.0D, 0.0D, 16.0D);
        GRAVITY_BOMB_ENTITY_IMPULSE = b.defineInRange("gravityBombEntityImpulse", 0.45D, 0.0D, 8.0D);
        GRAVITY_BOMB_ENTITY_IMPULSE_CAP = b.defineInRange("gravityBombEntityImpulseCap", 1.20D, 0.0D, 16.0D);
        GEL_STICK_XZ = b.defineInRange("gelStickXZ", 0.25D, 0.0D, 1.0D);
        GEL_STICK_Y = b.defineInRange("gelStickY", 0.50D, 0.0D, 1.0D);
        GEL_BOUNCE_HORIZONTAL = b.defineInRange("gelBounceHorizontalRetention", 0.50D, 0.0D, 1.0D);
        GEL_BOUNCE_VERTICAL = b.defineInRange("gelBounceVerticalRetention", 0.55D, 0.0D, 1.0D);
        GEL_BOUNCE_MIN_DOWN_SPEED = b.defineInRange("gelBounceMinDownSpeed", 0.05D, 0.0D, 1.0D);
        GEL_SLOWDOWN_TICKS = b.defineInRange("gelSlowdownTicks", 60, 0, 1200);
        GEL_SLOWDOWN_AMPLIFIER = b.defineInRange("gelSlowdownAmplifier", 1, 0, 4);
        ENERGY_BOUNCE_MIN_STEPS = b.defineInRange("energyBounceMinSteps", 3, 1, 16);
        ENERGY_BOUNCE_EXTRA_STEPS = b.defineInRange("energyBounceExtraSteps", 3, 0, 16);
        ENERGY_BEND_CHANCE = b.defineInRange("energyBendChance", 1.0D / 48.0D, 0.0D, 1.0D);
        ENERGY_SCATTER_KNOTS = b.defineInRange("energyScatterKnots", 2, 1, 6);
        PLAYER_PUSH_MIN_SPEED = b.defineInRange("playerPushMinSpeed", 0.03D, 0.0D, 1.0D);
        PLAYER_PUSH_FOOT_OFFSET = b.defineInRange("playerPushFootOffset", 0.10D, 0.0D, 1.0D);
        PLAYER_PUSH_CHANCE_BASE = b.defineInRange("playerPushChanceBase", 1.25D, 0.0D, 4.0D);
        PLAYER_PUSH_CHANCE_WEIGHT_DIVISOR = b.defineInRange("playerPushChanceWeightDivisor", 300.0D, 1.0D, 4096.0D);
        PLAYER_PUSH_CHANCE_MIN = b.defineInRange("playerPushChanceMin", 0.08D, 0.0D, 1.0D);
        PLAYER_PUSH_WEIGHT_LIGHT = b.defineInRange("playerPushWeightLight", 10, 1, 256);
        PLAYER_PUSH_WEIGHT_MEDIUM = b.defineInRange("playerPushWeightMedium", 25, 2, 256);
        PLAYER_PUSH_WEIGHT_HEAVY = b.defineInRange("playerPushWeightHeavy", 60, 3, 256);
        WIND_PUSH_THRESHOLD = b.defineInRange("windPushThreshold", 0.18D, 0.0D, 10.0D);
        WIND_PUSH_WEIGHT_FACTOR = b.defineInRange("windPushWeightFactor", 0.017D, 0.0D, 1.0D);
        WIND_PUSH_PRESSURE_FACTOR = b.defineInRange("windPushPressureFactor", 0.004D, 0.0D, 1.0D);
        WIND_PUSH_FRICTION_FACTOR = b.defineInRange("windPushFrictionFactor", 0.55D, 0.0D, 1.0D);
        WIND_PUSH_CHANCE_SCALE = b.defineInRange("windPushChanceScale", 1.6D, 0.0D, 10.0D);
        WIND_PUSH_CHANCE_DIVISOR = b.defineInRange("windPushChanceDivisor", 8.0D, 0.1D, 256.0D);
        WIND_PUSH_CHANCE_CAP = b.defineInRange("windPushChanceCap", 0.40D, 0.0D, 1.0D);

        b.comment("Every energy type reacts with radioactive matter in its own way.");
        RADIO_PHOTON_CHANCE = b.defineInRange("radioPhotonChance", 0.35D, 0.0D, 1.0D);
        RADIO_PHOTON_GAIN = b.defineInRange("radioPhotonGain", 3, 0, 32);
        RADIO_NEUTRON_CHANCE = b.defineInRange("radioNeutronChance", 0.25D, 0.0D, 1.0D);
        RADIO_NEUTRON_GAIN = b.defineInRange("radioNeutronGain", 4, 0, 32);
        RADIO_PROTON_CHANCE = b.defineInRange("radioProtonChance", 0.20D, 0.0D, 1.0D);
        RADIO_PROTON_GAIN = b.defineInRange("radioProtonGain", 3, 0, 32);
        RADIO_ELECTRON_CHANCE = b.defineInRange("radioElectronChance", 0.30D, 0.0D, 1.0D);
        RADIO_ELECTRON_GAIN = b.defineInRange("radioElectronGain", 2, 0, 32);
        RADIO_BLUE_PHOTON_CHANCE = b.defineInRange("radioBluePhotonChance", 0.30D, 0.0D, 1.0D);
        RADIO_BLUE_PHOTON_GAIN = b.defineInRange("radioBluePhotonGain", 4, 0, 32);
        RADIO_RED_PHOTON_CHANCE = b.defineInRange("radioRedPhotonChance", 0.25D, 0.0D, 1.0D);
        RADIO_RED_PHOTON_GAIN = b.defineInRange("radioRedPhotonGain", 2, 0, 32);
        RADIO_DRAY_CHANCE = b.defineInRange("radioDrayChance", 0.10D, 0.0D, 1.0D);
        RADIO_DRAY_GAIN = b.defineInRange("radioDrayGain", 2, 0, 32);
        RADIO_CRAY_CHANCE = b.defineInRange("radioCrayChance", 0.02D, 0.0D, 1.0D);
        RADIO_CRAY_GAIN = b.defineInRange("radioCrayGain", 6, 0, 32);
        RADIO_ARAY_CHANCE = b.defineInRange("radioArayChance", 0.15D, 0.0D, 1.0D);
        RADIO_ARAY_GAIN = b.defineInRange("radioArayGain", 3, 0, 32);
        RADIO_BRAY_CHANCE = b.defineInRange("radioBrayChance", 0.15D, 0.0D, 1.0D);
        RADIO_BRAY_GAIN = b.defineInRange("radioBrayGain", 2, 0, 32);
        RADIO_EMP_CHANCE = b.defineInRange("radioEmpChance", 0.20D, 0.0D, 1.0D);
        RADIO_EMP_DRAIN = b.defineInRange("radioEmpDrain", 1, 0, 64);
        RADIO_SPRK_CHANCE = b.defineInRange("radioSparkChance", 0.25D, 0.0D, 1.0D);
        RADIO_SPRK_GAIN = b.defineInRange("radioSparkGain", 2, 0, 32);
        RADIO_GRAVITON_CHANCE = b.defineInRange("radioGravitonChance", 0.05D, 0.0D, 1.0D);
        RADIO_GRAVITON_GAIN = b.defineInRange("radioGravitonGain", 5, 0, 32);
        RADIO_ISOTOPE_TRANSMUTE_CHANCE = b.defineInRange("radioIsotopeTransmuteChance", 0.05D, 0.0D, 1.0D);
        RADIO_RAD_STEAM_CONDENSE_CHANCE = b.defineInRange("radioRadSteamCondenseChance", 0.05D, 0.0D, 1.0D);
        RADIO_FALLOUT_REARM_CHANCE = b.defineInRange("radioFalloutRearmChance", 0.01D, 0.0D, 1.0D);
        RADIO_TRITIUM_FUSION_CHANCE = b.defineInRange("radioTritiumFusionChance", 0.02D, 0.0D, 1.0D);
        RADIO_DEUTERIUM_FUSION_CHANCE = b.defineInRange("radioDeuteriumFusionChance", 0.01D, 0.0D, 1.0D);
        VIRUS_IMMUNE_ELEMENTS = b.comment("Voxels a virus cannot convert. Soap is the only cure.")
                .defineList("virusImmuneElements", List.of("virus", "soap", "void", "invisible",
                                "clone", "clone_voxel", "gravity", "heater", "refrigerant", "gravity_bomb",
                                "vibranium"), o -> o instanceof String);

        b.comment("Life, trees and the new biological elements.");
        SEED_GROW_CHANCE = b.defineInRange("seedGrowChance", 0.10D, 0.0D, 1.0D);
        ACORN_GROW_CHANCE = b.defineInRange("acornGrowChance", 0.08D, 0.0D, 1.0D);
        TREE_TRUNK_HEIGHT = b.defineInRange("treeTrunkHeight", 14, 3, 15);
        TREE_TRUNK_RADIUS = b.comment("Radius of a voxel tree trunk; 1 is one voxel, 2 is a 3x3 trunk.")
                .defineInRange("treeTrunkRadius", 2, 1, 4);
        TREE_WOOD_PER_STEP = b.comment("Trunk layers added per growth step.")
                .defineInRange("treeWoodPerStep", 2, 1, 8);
        TREE_LEAVES_PER_STEP = b.comment("Leaf voxels added per canopy growth step.")
                .defineInRange("treeLeavesPerStep", 6, 1, 32);
        TREE_CANOPY_RADIUS = b.defineInRange("treeCanopyRadius", 6, 1, 7);
        TREE_CANOPY_LAYERS = b.defineInRange("treeCanopyLayers", 11, 1, 15);
        TREE_CANOPY_ATTEMPTS = b.defineInRange("treeCanopyAttemptsPerStep", 96, 1, 256);
        TREE_LEAF_DECAY_CHANCE = b.defineInRange("treeLeafDecayChance", 0.0015D, 0.0D, 1.0D);
        TREE_BIRCH_HEIGHT = b.defineInRange("treeBirchHeight", 12, 3, 15);
        TREE_BIRCH_RADIUS = b.defineInRange("treeBirchRadius", 3, 1, 7);
        TREE_SPRUCE_HEIGHT = b.defineInRange("treeSpruceHeight", 15, 3, 15);
        TREE_SPRUCE_RADIUS = b.defineInRange("treeSpruceRadius", 3, 1, 7);
        MUSHROOM_STEM_HEIGHT = b.defineInRange("mushroomStemHeight", 2, 1, 6);
        MUSHROOM_CANOPY_RADIUS = b.defineInRange("mushroomCanopyRadius", 3, 1, 7);
        MUSHROOM_CANOPY_ATTEMPTS = b.defineInRange("mushroomCanopyAttemptsPerStep", 16, 1, 128);
        MUSHROOM_SPAWN_CHANCE = b.defineInRange("mushroomSpawnChance", 0.02D, 0.0D, 1.0D);
        MUSHROOM_DIE_CHANCE = b.defineInRange("mushroomDieChance", 0.0125D, 0.0D, 1.0D);
        MYCELIUM_SPREAD_CHANCE = b.defineInRange("myceliumSpreadChance", 0.05D, 0.0D, 1.0D);
        DIRT_PLANT_CHANCE = b.defineInRange("dirtPlantChance", 0.0125D, 0.0D, 1.0D);
        WOOD_SAWDUST_CHANCE = b.defineInRange("woodSawdustChance", 0.05D, 0.0D, 1.0D);
        WORM_MOVE_CHANCE = b.defineInRange("wormMoveChance", 0.10D, 0.0D, 1.0D);
        WORM_AERATE_CHANCE = b.defineInRange("wormAerateChance", 0.033333D, 0.0D, 1.0D);
        WORM_SPAWN_CHANCE = b.comment("Chance for an isolated placed worm head to grow a body chain.",
                        "Nearby heads never spawn extra chains, so a brush stroke cannot duplicate worms.")
                .defineInRange("wormSpawnChance", 0.35D, 0.0D, 1.0D);
        WORM_BRUSH_DENSITY = b.comment("Density applied when spraying worm heads with the wand or dispenser.")
                .defineInRange("wormBrushDensity", 0.12D, 0.01D, 1.0D);
        ANT_MOVE_CHANCE = b.defineInRange("antMoveChance", 0.15D, 0.0D, 1.0D);
        ANT_TRAIL_CHANCE = b.defineInRange("antTrailChance", 0.08D, 0.0D, 1.0D);
        ANT_BITE_CHANCE = b.defineInRange("antBiteChance", 0.01D, 0.0D, 1.0D);
        BLOOD_CLOT_CHANCE = b.defineInRange("bloodClotChance", 0.02D, 0.0D, 1.0D);
        BLOOD_CLOT_TEMP = b.defineInRange("bloodClotTemp", 80.0D, -273.0D, 10000.0D);
        GOO_VISCOSITY = b.defineInRange("gooViscosity", 8, 1, 64);
        GOO_DRIP_CHANCE = b.defineInRange("gooDripChance", 0.10D, 0.0D, 1.0D);
        b.pop();
        b.pop();

        SPEC = b.build();
    }

    private PowderConfig() {}

    /** Hard ceiling on reaction drops: configs are clamped, so loot stays a rare accident, not a farm. */
    private static final float DROP_CEILING = 1.0E-7F;

    /** Global drop multiplier applied to every drop roll, including hand-authored loot. */
    public static float dropScale() { return DROP_SCALE.get().floatValue(); }

    /** The chance a single supported reaction drops its item, after the global reduction. */
    public static float dropChance() {
        return dropScale() * Math.min(DROP_CEILING, REACTION_DROP_CHANCE.get().floatValue());
    }

    public static float ambientTemp() {
        return AMBIENT_TEMPERATURE.get().floatValue();
    }
}
