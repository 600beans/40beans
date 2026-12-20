package com.powdercraft.client;

/** Tiny client-side mirror of server state the HUD and GUI need. */
public final class ClientSimState {
    /** Last pause state we asked for; the server applies it immediately. */
    public static volatile boolean paused;
    /** Mid-air paint distance in blocks (0 = paint on whatever you are looking at). */
    public static volatile int distance;
    /** True once the held wand's saved range has been read; scroll updates own this value afterwards. */
    public static volatile boolean rangeInitialized;
    /** Middle mouse toggle: while locked, the scroll wheel changes the paint range instead of the hotbar. */
    public static volatile boolean distanceLocked;
    /** Atomizer temperature display preference. Fahrenheit by default. */
    public static volatile boolean showFahrenheit = true;
    /** Client-side bloom/glow boost for glowing voxels. Off by default; toggle in settings. */
    public static volatile boolean bloomEnabled = false;
    /** Extra star flare on the brightest elements; only drawn while bloom is on. Off by default. */
    public static volatile boolean flareEnabled = false;
    /** Full-bit cubes instead of single camera-facing faces. One-face is the default. */
    public static volatile boolean fullBits = false;
    /** Drawn voxel size as a fraction of its cell (1.0 = exactly cell-sized). */
    public static volatile float voxelSize = 1.50F; // == shipped default (all tiers)
    /** Strength of sub-tick interpolation: 0 snaps, 1 matches the sync interval, 2 lags twice as far. */
    /** Render interpolation strength, LOCKED at 0.10 (no slider): above ~10% the glide renders
     *  sim churn as smooth vibration, and at 10% it is nearly a snap with a hint of glide -
     *  which tested best. Tau in the renderer scales with this. */
    public static volatile float interpScale = 0.10F;
    /** Atomizer picker background: 0 rainbow checker, 1 white checker, 2 solid black. */
    public static volatile int atomizerBackground = 0;
    /** Analysis views and eye candy (all render-side only). */
    public static volatile boolean thermalView = false;
    public static volatile boolean voxelShading = false;
    public static volatile boolean fieldGrid = false;
    public static volatile boolean motionTrails = false;
    public static volatile boolean ditherDissolve = false;
    public static volatile boolean heatShimmer = false;
    public static volatile boolean liquidSheen = false;
    public static volatile boolean partyPalette = false;
    /** Bloom strength: 0 off, 1 low, 2 medium, 3 high. Keeps bloomEnabled in sync. */
    public static volatile int bloomLevel = 0;
    /** Stack layered halos along the view axis to fake a volumetric bloom orb. */
    public static volatile boolean bloom3D = false;
    /** Performance / field debug overlay (HUD text): FPS, fields, subsystem microseconds, memory. */
    public static volatile boolean debugOverlay = false;

    private ClientSimState() {}
}
