package com.powdercraft;

/**
 * Global simulation pause with a one-tick debug step.
 *
 * <p>When paused, every voxel block, energy projectile and block-form particle stays frozen. A queued
 * step temporarily lifts the pause for exactly one server tick, then restores it, so a single frame of
 * reactions/movement can be inspected without unfreezing the whole world. Toggled from the Atomizer
 * GUI, the pause/step keys, or the step button.</p>
 */
public final class SimPause {
    private static volatile boolean paused;
    private static volatile boolean stepping;
    private static volatile int pendingSteps;

    private SimPause() {}

    public static boolean isPaused() {
        return paused && !stepping;
    }

    public static boolean isStepping() {
        return stepping;
    }

    public static boolean toggle() {
        paused = !paused;
        if (paused) pendingSteps = 0;
        return paused;
    }

    public static void set(boolean value) {
        paused = value;
        if (value) pendingSteps = 0;
    }

    /** Queues one or more single-tick advances. */
    public static void requestSteps(int count) {
        pendingSteps = Math.min(16, pendingSteps + Math.max(1, count));
    }

    /** Called at ServerTick START; true means this tick is the unfrozen debug step. */
    public static boolean beginStep() {
        if (pendingSteps <= 0) {
            stepping = false;
            return false;
        }
        pendingSteps--;
        stepping = true;
        return true;
    }

    /** Called at ServerTick END; restores the frozen state after a debug step. */
    public static void endStep() {
        stepping = false;
    }
}
