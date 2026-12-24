package com.powdercraft.client;

/**
 * Admission policy for loose-field mesh rebuilds. Instead of a fixed rebuild count,
 * a frame may spend up to {@link #TIME_BUDGET_NS} of measured rebuild time; a generous
 * {@link #HARD_MAX_REBUILDS} count remains as a safety bound. The last quarter of the
 * time budget is reserved for urgent fields, and urgency scores keep boundary-
 * critical, boosted, very-lagging and long-stale fields first in line:
 *
 * <ol>
 *   <li>missing boundary geometry (mesh lacks voxels the sim has),</li>
 *   <li>fields adjacent to a field rebuilt last frame (shared boundary changed),</li>
 *   <li>long-stale fields (fairness - nothing stays stale forever) or huge lag,</li>
 *   <li>fields with a large simulation-to-mesh version gap,</li>
 *   <li>any other visible dirty field.</li>
 * </ol>
 *
 * Pure and unit-testable; the renderer feeds it measured per-frame rebuild time.
 */
public final class RebuildUrgency {
    /** Measured mesh-rebuild time allowed per frame (~3 ms target to avoid frame-time spikes). */
    public static final long TIME_BUDGET_NS = 3_000_000L;
    /** Tail of the time budget reserved for urgent fields only. */
    public static final long RESERVE_NS = TIME_BUDGET_NS * 3 / 4;
    /** Hard bound on rebuilds per frame (prevents bursty stutter frames). */
    public static final int HARD_MAX_REBUILDS = 24;
    /** Deferred frames after which fairness alone makes a field urgent. */
    public static final int FAIR_STALE_FRAMES = 120;
    /** Version lag that makes a field urgent on its own. */
    public static final int LAG_URGENT = 4096;
    /** Version lag that counts as a large gap (urgency tier 1). */
    public static final int LAG_HIGH = 512;
    /** Minimum score that counts as urgent (fairness / huge lag and above). */
    public static final int URGENT_SCORE = 2;

    private RebuildUrgency() {}

    /**
     * Priority score, higher first: 4 missing boundary geometry, 3 boundary boost,
     * 2 stale fairness or huge lag, 1 large version lag, 0 ordinary dirty field.
     */
    public static int score(boolean boundaryMissing, boolean boundaryBoost, int versionLag, int staleFrames) {
        if (boundaryMissing) return 4;
        if (boundaryBoost) return 3;
        if (staleFrames >= FAIR_STALE_FRAMES || versionLag >= LAG_URGENT) return 2;
        if (versionLag >= LAG_HIGH) return 1;
        return 0;
    }

    /**
     * True when this field's rebuild should wait.
     *
     * @param rebuilds      geometry rebuilds already admitted this frame
     * @param score         this field's {@link #score}
     * @param frameRebuildNs measured rebuild time already spent this frame
     */
    public static boolean defer(int rebuilds, int score, long frameRebuildNs) {
        if (rebuilds >= HARD_MAX_REBUILDS) return true;
        if (frameRebuildNs >= TIME_BUDGET_NS) return true;
        // Keep the tail of the budget for urgent fields so a run of cheap ordinary
        // fields cannot consume the whole frame before a boundary-critical one appears.
        return score < URGENT_SCORE && frameRebuildNs >= RESERVE_NS;
    }
}
