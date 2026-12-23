package com.powdercraft.client;

/**
 * Per-field classification of synchronization and mesh state, used by the diagnostic
 * reports so that distinct conditions are never conflated:
 *
 * <ul>
 *   <li>{@link #OLD_UNCHANGED}: the snapshot is old but the field has nothing pending -
 *       a sleeping, unchanged field. Not a defect.</li>
 *   <li>{@link #SERVER_AHEAD}: authoritative server state is newer than the client's
 *       applied snapshot (sync delay, not a renderer problem).</li>
 *   <li>{@link #CLIENT_DIVERGED}: the client's content differs from the authoritative
 *       server content at the shared boundary (needs the server state, so it is only
 *       ever set when that is safely readable, e.g. singleplayer).</li>
 *   <li>{@link #MESH_STALE}: the rendered mesh is older than the client voxel state
 *       (rebuild backlog).</li>
 *   <li>{@link #MESH_MISSING}: the mesh lacks boundary voxels the client state has
 *       (the confirmed hole condition).</li>
 * </ul>
 *
 * Pure function, unit-testable without Minecraft.
 */
public final class SyncClassification {
    public static final int OLD_UNCHANGED = 1;
    public static final int SERVER_AHEAD = 2;
    public static final int CLIENT_DIVERGED = 4;
    public static final int MESH_STALE = 8;
    public static final int MESH_MISSING = 16;
    // ---- mesh-invalidation classes (classifyMesh) ----
    /** Deferred, but its occupancy already equals the mesh: visually valid, rebuild not needed. */
    public static final int DEFERRED_VISUALLY_VALID = 32;
    /** Deferred and its occupancy differs from the mesh: genuinely outdated geometry. */
    public static final int DEFERRED_GEOMETRICALLY_OUTDATED = 64;
    /** Deferred for many frames in a row: queued but not admitted (potential starvation). */
    public static final int QUEUED_NOT_ADMITTED = 128;
    /** Rebuilt last frame and stale again now: the rebuild was immediately invalidated. */
    public static final int REBUILT_THEN_INVALIDATED = 256;
    /** Mesh version claims current but occupancy differs: a version/content mismatch. */
    public static final int VERSION_CURRENT_GEOMETRY_WRONG = 512;

    /** Snapshot age beyond which an otherwise clean field is reported as merely old. */
    public static final long OLD_SNAPSHOT_MS = 5_000L;
    /** Deferred frames after which a queued field counts as not admitted. */
    public static final int QUEUED_FRAMES = 60;

    private SyncClassification() {}

    /**
     * @param serverKnown     authoritative server state was safely readable for this field
     * @param boundaryDiffers server and client occupancy differ on the shared boundary row
     * @param serverVersion   authoritative server shape version (ignored when !serverKnown)
     * @param clientVersion   client-applied shape version
     * @param meshVersion     shape version the rendered mesh represents (-1 = no mesh yet)
     * @param missingTop      client-occupied top-row voxels absent from the mesh
     * @param syncAgeMs       age of the last received snapshot
     */
    public static int classify(boolean serverKnown, boolean boundaryDiffers, int serverVersion,
                              int clientVersion, int meshVersion, int missingTop, long syncAgeMs) {
        int f = 0;
        if (meshVersion >= 0 && meshVersion != clientVersion) f |= MESH_STALE;
        if (missingTop > 0) f |= MESH_MISSING;
        if (serverKnown) {
            if (serverVersion > clientVersion) f |= SERVER_AHEAD;
            if (boundaryDiffers) f |= CLIENT_DIVERGED;
        }
        if (f == 0 && syncAgeMs >= OLD_SNAPSHOT_MS) f |= OLD_UNCHANGED;
        return f;
    }

    public static String describe(int flags) {
        if (flags == 0) return "current";
        StringBuilder s = new StringBuilder();
        append(s, flags, OLD_UNCHANGED, "old-unchanged");
        append(s, flags, SERVER_AHEAD, "server-ahead");
        append(s, flags, CLIENT_DIVERGED, "client-diverged");
        append(s, flags, MESH_STALE, "mesh-stale");
        append(s, flags, MESH_MISSING, "mesh-missing");
        append(s, flags, DEFERRED_VISUALLY_VALID, "deferred-valid");
        append(s, flags, DEFERRED_GEOMETRICALLY_OUTDATED, "deferred-outdated");
        append(s, flags, QUEUED_NOT_ADMITTED, "queued-long");
        append(s, flags, REBUILT_THEN_INVALIDATED, "rebuilt-then-invalidated");
        append(s, flags, VERSION_CURRENT_GEOMETRY_WRONG, "version-current-geometry-wrong");
        return s.toString();
    }

    /**
     * Mesh-invalidation classification for one field this frame.
     *
     * @param stale            shapeVersion differs from the mesh's version
     * @param deferred         the rebuild was deferred this frame
     * @param geometrySame     occupancy ({@code c}) equals the mesh snapshot ({@code builtC})
     * @param staleFrames      consecutive deferred frames
     * @param rebuiltLastFrame the mesh was rebuilt on the previous frame
     */
    public static int classifyMesh(boolean stale, boolean deferred, boolean geometrySame,
                                   int staleFrames, boolean rebuiltLastFrame) {
        int f = 0;
        if (deferred && geometrySame) f |= DEFERRED_VISUALLY_VALID;
        if (deferred && !geometrySame) f |= DEFERRED_GEOMETRICALLY_OUTDATED;
        if (deferred && staleFrames >= QUEUED_FRAMES) f |= QUEUED_NOT_ADMITTED;
        if (rebuiltLastFrame && stale) f |= REBUILT_THEN_INVALIDATED;
        if (!stale && rebuiltLastFrame && !geometrySame) f |= VERSION_CURRENT_GEOMETRY_WRONG;
        return f;
    }

    private static void append(StringBuilder s, int flags, int bit, String name) {
        if ((flags & bit) == 0) return;
        if (s.length() > 0) s.append('+');
        s.append(name);
    }
}
