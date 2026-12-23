package com.powdercraft.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic tests for the report classifier: the five conditions must stay
 * distinguishable and never be conflated (an old but unchanged snapshot is not a
 * defect; a client/content divergence is only claimed when the server is readable).
 */
class SyncClassificationTest {
    private static final long OLD = SyncClassification.OLD_SNAPSHOT_MS + 1_000L;
    private static final long FRESH = 100L;

    @Test
    void oldButUnchangedSnapshotIsItsOwnClass() {
        int f = SyncClassification.classify(false, false, 0, 500, 500, 0, OLD);
        assertEquals(SyncClassification.OLD_UNCHANGED, f);
        assertEquals("old-unchanged", SyncClassification.describe(f));
    }

    @Test
    void changedServerStateNotYetSynchronized() {
        int f = SyncClassification.classify(true, false, 900, 500, 500, 0, FRESH);
        assertEquals(SyncClassification.SERVER_AHEAD, f);
    }

    @Test
    void clientContentDiffersFromAuthoritative() {
        int f = SyncClassification.classify(true, true, 500, 500, 500, 0, FRESH);
        assertEquals(SyncClassification.CLIENT_DIVERGED, f);
    }

    @Test
    void meshStaleRelativeToClientState() {
        int f = SyncClassification.classify(false, false, 0, 900, 500, 0, FRESH);
        assertEquals(SyncClassification.MESH_STALE, f);
    }

    @Test
    void meshMissingGeometryPresentInClientState() {
        int f = SyncClassification.classify(false, false, 0, 900, 900, 6, FRESH);
        assertEquals(SyncClassification.MESH_MISSING, f);
    }

    @Test
    void remoteServerCannotJudgeAuthoritativeState() {
        // Server not readable: the classifier must not claim server-ahead or divergence.
        int f = SyncClassification.classify(false, true, 900, 500, 500, 0, FRESH);
        assertEquals(0, f, "must not guess about server state when it is not readable");
    }

    @Test
    void conditionsCombineWithoutCollapsing() {
        int f = SyncClassification.classify(true, true, 900, 500, 400, 3, OLD);
        assertTrue((f & SyncClassification.SERVER_AHEAD) != 0);
        assertTrue((f & SyncClassification.CLIENT_DIVERGED) != 0);
        assertTrue((f & SyncClassification.MESH_STALE) != 0);
        assertTrue((f & SyncClassification.MESH_MISSING) != 0);
        assertEquals(0, f & SyncClassification.OLD_UNCHANGED,
                "a field with real defects is not merely old-unchanged");
        assertEquals("server-ahead+client-diverged+mesh-stale+mesh-missing",
                SyncClassification.describe(f));
    }

    @Test
    void newFieldWithoutMeshIsNotStale() {
        int f = SyncClassification.classify(false, false, 0, 10, -1, 0, FRESH);
        assertEquals(0, f, "no mesh yet is not a stale mesh");
    }

    @Test
    void deferredMeshIsSplitByActualOccupancy() {
        int valid = SyncClassification.classifyMesh(true, true, true, 5, false);
        assertEquals(SyncClassification.DEFERRED_VISUALLY_VALID, valid,
                "deferred with unchanged occupancy must not be called outdated");
        int outdated = SyncClassification.classifyMesh(true, true, false, 5, false);
        assertEquals(SyncClassification.DEFERRED_GEOMETRICALLY_OUTDATED, outdated);
    }

    @Test
    void queuedButNotAdmittedNeedsManyFrames() {
        assertEquals(0, SyncClassification.classifyMesh(true, true, false,
                SyncClassification.QUEUED_FRAMES - 1, false) & SyncClassification.QUEUED_NOT_ADMITTED);
        assertTrue((SyncClassification.classifyMesh(true, true, false,
                SyncClassification.QUEUED_FRAMES, false) & SyncClassification.QUEUED_NOT_ADMITTED) != 0);
    }

    @Test
    void rebuiltThenInvalidatedIsDetected() {
        assertTrue((SyncClassification.classifyMesh(true, false, false, 0, true)
                & SyncClassification.REBUILT_THEN_INVALIDATED) != 0);
        assertEquals(0, SyncClassification.classifyMesh(false, false, true, 0, true)
                & SyncClassification.REBUILT_THEN_INVALIDATED);
    }

    @Test
    void versionCurrentButGeometryWrongIsItsOwnAlarm() {
        int f = SyncClassification.classifyMesh(false, false, false, 0, true);
        assertEquals(SyncClassification.VERSION_CURRENT_GEOMETRY_WRONG, f);
        assertEquals(0, SyncClassification.classifyMesh(false, false, true, 0, true),
                "current version with matching occupancy is clean");
    }
}
