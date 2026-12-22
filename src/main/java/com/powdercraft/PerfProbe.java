package com.powdercraft;

/**
 * Coarse per-subsystem tick timings from {@link System#nanoTime()} deltas, logged every 30 s
 * when enabled ({@code perfLog} in the common config). Relative signal only: nanoTime has
 * microsecond-grade resolution, depends on the OS clock source and can skew across cores -
 * it is a profiler-lite for spotting which subsystem grows, never a benchmark harness
 * (use JMH/JFR for numbers you would publish).
 */
public final class PerfProbe {
    public static volatile boolean enabled;

    public static final int SIM = 0, AIR = 1, PRESSURE = 2, GRAV = 3, SYNC = 4,
            TICKSIM = 5, ENCODE = 6, BRUSH = 7, FIELDS = 8,
            LAYER_DOWN = 9, LAYER_UP = 10, MARGOLUS = 11, SLOTS = 12;
    private static final String[] NAMES =
            {"sim", "air", "pressure", "grav", "sync", "ticksim", "encode", "brush", "fields",
                    "layer down", "layer up", "margolus"};
    // ---- Step counters (cheap ints; no nanoTime per voxel) ----
    public static final int CNT_LAYER = 0, CNT_FALL_POWDER = 1, CNT_FALL_LIQUID = 2, CNT_SPREAD = 3,
            CNT_REACT = 4, CNT_SWAP = 5, CNT_CAP = 6, CNT_CELLS_POWDER = 7, CNT_CELLS_LIQUID = 8,
            CNT_REQ_CELLS = 9, CNT_COL_CELLS = 10, CNT_ACC_CELLS = 11, CNT_BLOCKED = 12,
            CNT_COL_LIMIT = 13, CNT_LIQ_REQ = 14, CNT_LIQ_EMPTY = 15, CNT_LIQ_DISP = 16,
            CNT_LIQ_BLOCK = 17, CNT_GROUPS = 18, CNT_GRP_ALLOW = 19, CNT_REDIST = 20,
            CNT_RADIAL = 21, CNT_DOWN_GAIN = 22, CNT_REDIST_FAIL = 23, CNT_STALE = 24, CNT_SLOTS = 25;
    private static final String[] CNT_NAMES =
            {"visited", "fall powder", "fall liquid", "spreads", "reactions", "swaps", "cap hits",
                    "cells powder", "cells liquid", "req cells", "col cells", "acc cells",
                    "blocked", "col limit", "liq req", "liq empty", "liq disp", "liq block",
                    "groups", "grp allow", "redistributed", "radial gain", "down gain", "redist fail",
                    "stale pm"};
    private static final long[] counter = new long[CNT_SLOTS];
    private static int counterSteps;
    private static final long[] total = new long[SLOTS];
    private static final int[] calls = new int[SLOTS];
    private static final long WINDOW_NS = 30_000_000_000L;
    private static long windowStart = System.nanoTime();
    /** Start times of the currently open sections; sections may nest (TICKSIM contains SIM). */
    private static final long[] startStack = new long[32];
    private static int depth;
    /** Per-window counters for the summary line. */
    private static int ticks;
    private static int fieldsStepped;
    private static int fieldsDeferred;
    private static int syncCalls;

    private PerfProbe() {}

    /** Start a timed section. Sections may nest: each end() closes the most recent begin(). */
    public static void begin() {
        if (enabled && depth < startStack.length) startStack[depth++] = System.nanoTime();
    }

    /** End the section started by the last {@link #begin()} and accumulate into {@code slot}. */
    public static void end(int slot) {
        if (!enabled || depth <= 0) return;
        long dt = System.nanoTime() - startStack[--depth];
        total[slot] += dt;
        calls[slot]++;
        long now = System.nanoTime();
        if (now - windowStart >= WINDOW_NS) {
            windowStart = now;
            log();
        }
    }

    /** One server tick of the window (used to turn window totals into per-tick averages). */
    public static void countTick() {
        if (enabled) ticks++;
    }

    /** One field step: counted as stepped, or as deferred when the shared budget pushed it. */
    public static void countField(boolean deferred) {
        if (!enabled) return;
        if (deferred) fieldsDeferred++;
        else fieldsStepped++;
    }

    /** One {@code sendBlockUpdated} call. */
    public static void countSync() {
        if (enabled) syncCalls++;
    }

    /** Adds to a step counter (cheap ints, flushed per simulation step). */
    public static void count(int slot, int n) {
        if (enabled && n > 0 && slot >= 0 && slot < CNT_SLOTS) counter[slot] += n;
    }

    /** One simulation step finished: counters are averaged over these. */
    public static void countStep() {
        if (enabled) counterSteps++;
    }

    /** Per-step average of one counter since the last 30 s window. */
    public static long counterPerStep(int slot) {
        return counterSteps == 0 || slot < 0 || slot >= CNT_SLOTS ? 0L : counter[slot] / counterSteps;
    }

    /** Raw window total of one counter (e.g. cells crossed in the last 30 s). */
    public static long counterTotal(int slot) {
        return slot < 0 || slot >= CNT_SLOTS ? 0L : counter[slot];
    }

    public static String counterName(int slot) {
        return slot >= 0 && slot < CNT_NAMES.length ? CNT_NAMES[slot] : "?";
    }

    /** Live per-slot average in microseconds without resetting, for the debug overlay. */
    public static int averageUs(int slot) {
        int n = calls[slot];
        return n == 0 ? 0 : (int) (total[slot] / n / 1000L);
    }

    public static String slotName(int slot) {
        return slot >= 0 && slot < NAMES.length ? NAMES[slot] : "?";
    }

    private static void log() {
        StringBuilder sb = new StringBuilder("PerfProbe 30s avg/call: ");        for (int i = 0; i < SLOTS; i++) {
            // The summary below still needs the per-tick totals: reset them after it.
            if (i == FIELDS || i == TICKSIM || i == ENCODE || i == BRUSH) continue;
            if (calls[i] == 0) continue;
            sb.append(NAMES[i]).append('=').append(total[i] / calls[i] / 1000L).append("us(").append(calls[i]).append(") ");
            total[i] = 0;
            calls[i] = 0;
        }
        // Per-server-tick summary: totals divided by the number of ticks in the window.
        if (ticks > 0) {
            sb.append("| per tick: ticksim=").append(total[TICKSIM] / ticks / 1000L)
                    .append("us encode=").append(total[ENCODE] / ticks / 1000L)
                    .append("us brush=").append(total[BRUSH] / ticks / 1000L)
                    .append("us fields=").append(fieldsStepped / ticks)
                    .append(" deferred=").append(fieldsDeferred / ticks)
                    .append(" syncs=").append(syncCalls / ticks);
        }
        // Displacement per second (30 s window): cells crossed by falling powder / liquid.
        sb.append(String.format(java.util.Locale.ROOT, " | cells/s powder=%.0f liquid=%.0f",
                counterTotal(CNT_CELLS_POWDER) / 30.0, counterTotal(CNT_CELLS_LIQUID) / 30.0));
        // Per-step averages of the cheap integer counters.
        if (counterSteps > 0) {
            sb.append(" | per step:");
            for (int i = 0; i < CNT_SLOTS; i++) {
                sb.append(' ').append(CNT_NAMES[i]).append('=').append(counter[i] / counterSteps);
            }
        }
        java.util.Arrays.fill(counter, 0L);
        counterSteps = 0;
        total[TICKSIM] = 0;
        total[ENCODE] = 0;
        total[BRUSH] = 0;
        total[FIELDS] = 0;
        calls[TICKSIM] = 0;
        calls[ENCODE] = 0;
        calls[BRUSH] = 0;
        calls[FIELDS] = 0;
        ticks = 0;
        fieldsStepped = 0;
        fieldsDeferred = 0;
        syncCalls = 0;
        // Sampled layer breakdown: heat vs reaction handling per voxel (movement is the rest).
        sb.append(" | layer sample: heat=").append(com.powdercraft.block.VoxelSim.slHeatNsAvg()).append("ns(n=")
                .append(com.powdercraft.block.VoxelSim.slHeatCount()).append(") react=")
                .append(com.powdercraft.block.VoxelSim.slReactNsAvg()).append("ns(n=")
                .append(com.powdercraft.block.VoxelSim.slReactCount()).append(')');
        // Sampled movement-sweep split (which section of the layer walk costs what), ns per voxel.
        sb.append(" | move sample: anchor=").append(com.powdercraft.block.VoxelSim.mvNsAvg(0))
                .append("ns(n=").append(com.powdercraft.block.VoxelSim.mvCount(0))
                .append(") fall=").append(com.powdercraft.block.VoxelSim.mvNsAvg(1))
                .append("ns(n=").append(com.powdercraft.block.VoxelSim.mvCount(1))
                .append(") spread=").append(com.powdercraft.block.VoxelSim.mvNsAvg(2))
                .append("ns(n=").append(com.powdercraft.block.VoxelSim.mvCount(2))
                .append(") push=").append(com.powdercraft.block.VoxelSim.mvNsAvg(3))
                .append("ns(n=").append(com.powdercraft.block.VoxelSim.mvCount(3))
                .append(") props=").append(com.powdercraft.block.VoxelSim.mvNsAvg(4))
                .append("ns(n=").append(com.powdercraft.block.VoxelSim.mvCount(4)).append(')');
        // Candidate-predicate probe: sampled, read-only, RNG-free.
        long pSampled = com.powdercraft.block.VoxelSim.predSampled();
        if (pSampled > 0) {
            sb.append(" | predicate: exam=").append(com.powdercraft.block.VoxelSim.predExamined())
                    .append(" sampled=").append(pSampled)
                    .append(" cand=").append(com.powdercraft.block.VoxelSim.predCandidateHits())
                    .append(String.format(java.util.Locale.ROOT, " (%.0f%%)", 100.0 * com.powdercraft.block.VoxelSim.predCandidateHits() / pSampled))
                    .append(String.format(java.util.Locale.ROOT, " overhead=%.2fms", com.powdercraft.block.VoxelSim.predNsTotal() / 1.0E6))
                    .append(" cats:");
            for (int i = 0; i < 8; i++) {
                sb.append(' ').append(com.powdercraft.block.VoxelSim.predCategoryName(i))
                        .append('=').append(com.powdercraft.block.VoxelSim.predCategoryHits(i));
            }
        }
        // Reaction-chain sample: per-element cost with attempt/success counts.
        sb.append(" | react: sampled=").append(com.powdercraft.block.VoxelSim.rxSamples())
                .append(" inner=").append(com.powdercraft.block.VoxelSim.rxInnerAvgNs()).append("ns")
                .append(" begin=").append(com.powdercraft.block.VoxelSim.rxBeginAvgNs()).append("ns");
        for (int id : com.powdercraft.block.VoxelSim.rxTopIds(5)) {
            if (id < 0) continue;
            sb.append(" id").append(id).append('=')
                    .append(com.powdercraft.block.VoxelSim.rxAttemptsOf(id)).append('/')
                    .append(com.powdercraft.block.VoxelSim.rxSuccessOf(id)).append('/')
                    .append(com.powdercraft.block.VoxelSim.rxNsOf(id) / 1000L).append("us");
        }
        // Lava-branch split (sampled invocations only; attempts are on the react line above).
        sb.append(" | lava: waterRN=").append(com.powdercraft.block.VoxelSim.lvNsAvg(0))
                .append("ns(n=").append(com.powdercraft.block.VoxelSim.lvCount(0))
                .append(") sandRN=").append(com.powdercraft.block.VoxelSim.lvNsAvg(1))
                .append("ns(n=").append(com.powdercraft.block.VoxelSim.lvCount(1))
                .append(") oil=").append(com.powdercraft.block.VoxelSim.lvNsAvg(2))
                .append("ns(n=").append(com.powdercraft.block.VoxelSim.lvCount(2))
                .append(") world=").append(com.powdercraft.block.VoxelSim.lvNsAvg(3))
                .append("ns(n=").append(com.powdercraft.block.VoxelSim.lvCount(3))
                .append(") rest=").append(com.powdercraft.block.VoxelSim.lvNsAvg(4))
                .append("ns(n=").append(com.powdercraft.block.VoxelSim.lvCount(4)).append(')');
        // Reaction path split: where a sampled reaction call spends its time.
        sb.append(" | rxpath:");
        for (int i = 0; i < 5; i++) {
            sb.append(' ').append(com.powdercraft.block.VoxelSim.rxpName(i))
                    .append('=').append(com.powdercraft.block.VoxelSim.rxpNsAvg(i))
                    .append("ns(n=").append(com.powdercraft.block.VoxelSim.rxpCount(i)).append(')');
        }
        com.powdercraft.block.VoxelSim.resetRx();
        com.powdercraft.block.VoxelSim.resetSl();
        // Sync traffic and the edit lifecycle (singleplayer clock).
        sb.append(String.format(java.util.Locale.ROOT, " | sync %.1f KB/s",
                com.powdercraft.block.VoxelBlockEntity.syncBytesOut / 1024.0 / 30.0));
        com.powdercraft.block.VoxelBlockEntity.syncBytesOut = 0L;
        org.slf4j.LoggerFactory.getLogger("powdercraft").info(sb.toString());
        // Server tick cost next to the subsystem split so the overlay and the log agree.
        net.minecraft.server.MinecraftServer srv = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        if (srv != null) {
            float mspt = srv.getAverageTickTime();
            org.slf4j.LoggerFactory.getLogger("powdercraft").info(String.format(java.util.Locale.ROOT,
                    "PerfProbe server: mspt=%.2f tps=%.1f",
                    mspt, Math.min(20.0F, 1000.0F / Math.max(50.0F, mspt))));
        }
    }
}
