package com.powdercraft.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic tests for the time-budgeted rebuild admission policy: priority tiers,
 * hard bounds, the urgent reserve, and simulated large/sustained backlogs proving the
 * budget is respected while no field starves.
 */
class RebuildUrgencyTest {
    private static final long COST_NS = 200_000L; // 0.2 ms measured cost per field rebuild

    @Test
    void scoreOrdersPriorityTiers() {
        int missing = RebuildUrgency.score(true, false, 0, 0);
        int boosted = RebuildUrgency.score(false, true, 0, 0);
        int fair = RebuildUrgency.score(false, false, 0, RebuildUrgency.FAIR_STALE_FRAMES);
        int hugeLag = RebuildUrgency.score(false, false, RebuildUrgency.LAG_URGENT, 0);
        int laggy = RebuildUrgency.score(false, false, RebuildUrgency.LAG_HIGH, 0);
        int ordinary = RebuildUrgency.score(false, false, 0, 0);
        assertTrue(missing > boosted);
        assertTrue(boosted > fair);
        assertEquals(fair, hugeLag, "fairness and huge lag share the urgent tier");
        assertTrue(fair > laggy);
        assertTrue(laggy > ordinary);
    }

    @Test
    void hardMaxRebuildsIsABound() {
        assertTrue(RebuildUrgency.defer(RebuildUrgency.HARD_MAX_REBUILDS, 4, 0L),
                "count bound must stop admission regardless of time");
        assertFalse(RebuildUrgency.defer(RebuildUrgency.HARD_MAX_REBUILDS - 1, 0, 0L));
    }

    @Test
    void timeBudgetStopsAdmission() {
        assertTrue(RebuildUrgency.defer(1, 4, RebuildUrgency.TIME_BUDGET_NS),
                "time budget must stop admission even for urgent fields");
        assertFalse(RebuildUrgency.defer(1, 4, RebuildUrgency.TIME_BUDGET_NS - 1));
    }

    @Test
    void reserveTailIsKeptForUrgentFields() {
        long inReserve = RebuildUrgency.RESERVE_NS;
        assertTrue(RebuildUrgency.defer(1, 0, inReserve), "ordinary field must yield in the reserve");
        assertFalse(RebuildUrgency.defer(1, RebuildUrgency.URGENT_SCORE, inReserve),
                "urgent field may use the reserve");
        assertFalse(RebuildUrgency.defer(1, 0, inReserve - 1), "ordinary field may use the main budget");
    }

    /** Steps one frame over dirty fields in order; returns the measured frame time. */
    private static long simulateFrame(int[] staleFrames, boolean[] urgent, boolean[] dirty) {
        long spent = 0L;
        int rebuilds = 0;
        for (int i = 0; i < dirty.length; i++) {
            if (!dirty[i]) continue;
            int score = urgent[i] ? 4 : RebuildUrgency.score(false, false, 0, staleFrames[i]);
            if (RebuildUrgency.defer(rebuilds, score, spent)) {
                staleFrames[i]++;
                continue;
            }
            rebuilds++;
            spent += COST_NS;
            staleFrames[i] = 0;
            dirty[i] = false;
        }
        return spent;
    }

    @Test
    void largeBacklogDrainsWithinTheBudgetWithoutStarvation() {
        int fields = 400; // hundreds of dirty fields: the report scenario
        int[] staleFrames = new int[fields];
        boolean[] urgent = new boolean[fields];
        boolean[] dirty = new boolean[fields];
        java.util.Arrays.fill(dirty, true);
        int rebuiltTotal = 0;
        long maxFrame = 0L;
        int frames = 0;
        while (rebuiltTotal < fields && frames < 200) {
            frames++;
            long spent = simulateFrame(staleFrames, urgent, dirty);
            maxFrame = Math.max(maxFrame, spent);
            for (int i = 0; i < fields; i++) if (!dirty[i] && staleFrames[i] == 0) {
                // count once per field: mark clean fields as counted by clearing dirty permanently
            }
            rebuiltTotal = fields - countDirty(dirty);
        }
        assertEquals(fields, rebuiltTotal, "backlog never fully drained (starvation)");
        assertTrue(maxFrame <= RebuildUrgency.TIME_BUDGET_NS,
                "frame exceeded the time budget: " + maxFrame + " ns");
        assertTrue(frames <= fields, "drain took " + frames + " frames for " + fields + " fields");
    }

    private static int countDirty(boolean[] dirty) {
        int n = 0;
        for (boolean d : dirty) if (d) n++;
        return n;
    }

    @Test
    void sustainedUpdatesStayBoundedAndEachFieldRebuilds() {
        int fields = 300;
        int[] staleFrames = new int[fields];
        boolean[] urgent = new boolean[fields];
        boolean[] dirty = new boolean[fields];
        int[] lastRebuilt = new int[fields];
        java.util.Arrays.fill(lastRebuilt, -1);
        int frames = 1000;
        long maxFrame = 0L;
        for (int f = 0; f < frames; f++) {
            // Continuous churn: a rolling third of the fields is dirty each frame.
            for (int i = 0; i < fields; i++) if (Math.floorMod(i + f, 3) == 0) dirty[i] = true;
            long spent = simulateFrame(staleFrames, urgent, dirty);
            maxFrame = Math.max(maxFrame, spent);
            for (int i = 0; i < fields; i++) if (!dirty[i] && staleFrames[i] == 0) lastRebuilt[i] = f;
        }
        assertTrue(maxFrame <= RebuildUrgency.TIME_BUDGET_NS,
                "sustained backlog exceeded the time budget: " + maxFrame + " ns");
        for (int i = 0; i < fields; i++) {
            assertTrue(lastRebuilt[i] >= 0, "field " + i + " never rebuilt under continuous updates");
        }
    }

    @Test
    void boundaryCriticalFieldWinsTheReserveOverOrdinaryOnes() {
        // Fill the main budget with ordinary fields, then check the reserve behaviour.
        long spent = 0L;
        int rebuilds = 0;
        while (!RebuildUrgency.defer(rebuilds, 0, spent)) {
            rebuilds++;
            spent += 500_000L; // 0.5 ms each
        }
        assertTrue(spent >= RebuildUrgency.RESERVE_NS, "ordinary fields filled past the reserve");
        assertFalse(RebuildUrgency.defer(rebuilds, 4, spent),
                "boundary-critical field must still be admitted in the reserve");
        assertTrue(RebuildUrgency.defer(rebuilds, 0, spent),
                "ordinary field must be deferred once the reserve is reached");
    }
}
