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

    public static final int SIM = 0, AIR = 1, PRESSURE = 2, GRAV = 3, SYNC = 4, SLOTS = 5;
    private static final String[] NAMES = {"sim", "air", "pressure", "grav", "sync"};
    private static final long[] total = new long[SLOTS];
    private static final int[] calls = new int[SLOTS];
    private static final long WINDOW_NS = 30_000_000_000L;
    private static long windowStart = System.nanoTime();
    private static long t0;

    private PerfProbe() {}

    /** Start a timed section. Sections are sequential, not nested. */
    public static void begin() {
        if (enabled) t0 = System.nanoTime();
    }

    /** End the section started by the last {@link #begin()} and accumulate into {@code slot}. */
    public static void end(int slot) {
        if (!enabled) return;
        long dt = System.nanoTime() - t0;
        total[slot] += dt;
        calls[slot]++;
        long now = System.nanoTime();
        if (now - windowStart >= WINDOW_NS) {
            windowStart = now;
            log();
        }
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
        StringBuilder sb = new StringBuilder("PerfProbe 30s avg/call: ");
        for (int i = 0; i < SLOTS; i++) {
            if (calls[i] == 0) continue;
            sb.append(NAMES[i]).append('=').append(total[i] / calls[i] / 1000L).append("us(").append(calls[i]).append(") ");
            total[i] = 0;
            calls[i] = 0;
        }
        org.slf4j.LoggerFactory.getLogger("powdercraft").info(sb.toString());
    }
}
