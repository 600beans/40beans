package com.powdercraft.block;

/**
 * Anchor-propagation model for rope bridges, kept independent of the voxel engine so it can be
 * exercised by a plain unit test.
 *
 * <p>A bridge is a connected set of rope/plank/post voxels (joined by faces or edges, never
 * corners). Support flows from anchors - bridge posts and any solid material or world block the
 * span touches - through the whole connected component. A piece is held while its component
 * still reaches an anchor. This mirrors how structural-integrity mods propagate support from the
 * ground outward: posts are the strong anchors, rope is the weak span between them, and planks
 * are a deck that rests on either.
 */
public final class BridgeSupport {
    /** Component touches a bridge post. */
    public static final int POST = 1;
    /** Component contains a bridge plank. */
    public static final int PLANK = 2;
    /** Component contains rope. */
    public static final int ROPE = 4;
    /** Component touches the top of a post (no post voxel above it). */
    public static final int POST_TOP = 8;
    /** Component touches a solid tie-off (a material voxel or a loaded world block). */
    public static final int TIE = 16;

    private static final int VISIT_CAP = 16384;
    private static final int[][] DIRS;

    static {
        java.util.List<int[]> d = new java.util.ArrayList<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    if (dx != 0 && dy != 0 && dz != 0) continue; // corners do not connect
                    d.add(new int[]{dx, dy, dz});
                }
            }
        }
        DIRS = d.toArray(new int[0][]);
    }

    /** Read access to the voxel world, supplied by the engine or by a test. */
    public interface World {
        /** Voxel id at a world cell: {@code >0} a voxel, {@code 0} empty, {@code <0} a full block or unloaded. */
        int id(int x, int y, int z);

        boolean isBridge(int id);

        boolean isPost(int id);

        boolean isPlank(int id);

        boolean isRope(int id);

        /** A material that can tie a bridge off (any non-bridge solid/powder/liquid). */
        boolean isSolid(int id);

        /** Whether the negative-id cell is a loaded full block (rather than unloaded/out of height). */
        boolean isLoadedBlock(int x, int y, int z);
    }

    private BridgeSupport() {
    }

    /** Walks the bridge component containing the start cell and returns the accumulated flags. */
    public static int compute(World w, int sx, int sy, int sz) {
        return compute(w, sx, sy, sz, null);
    }

    /**
     * As {@link #compute(World, int, int, int)}, but when {@code visitedOut} is non-null every
     * bridge cell in the component is appended to it, so the caller can cache the result for the
     * whole span from a single walk.
     */
    public static int compute(World w, int sx, int sy, int sz, java.util.List<int[]> visitedOut) {
        java.util.HashSet<Long> visited = new java.util.HashSet<>();
        java.util.ArrayDeque<int[]> queue = new java.util.ArrayDeque<>();
        visited.add(key(sx, sy, sz));
        queue.add(new int[]{sx, sy, sz});
        if (visitedOut != null) visitedOut.add(new int[]{sx, sy, sz});
        int flags = 0;
        int visits = 0;
        while (!queue.isEmpty() && visits++ < VISIT_CAP) {
            int[] c = queue.poll();
            int id = w.id(c[0], c[1], c[2]);
            if (w.isPost(id)) {
                flags |= POST;
                if (!w.isPost(w.id(c[0], c[1] + 1, c[2]))) flags |= POST_TOP;
            } else if (w.isPlank(id)) {
                flags |= PLANK;
            } else if (w.isRope(id)) {
                flags |= ROPE;
            }
            for (int[] d : DIRS) {
                int nx = c[0] + d[0], ny = c[1] + d[1], nz = c[2] + d[2];
                long k = key(nx, ny, nz);
                if (visited.contains(k)) continue;
                int nid = w.id(nx, ny, nz);
                if (w.isBridge(nid)) {
                    visited.add(k);
                    queue.add(new int[]{nx, ny, nz});
                    if (visitedOut != null) visitedOut.add(new int[]{nx, ny, nz});
                } else if (nid < 0) {
                    if (w.isLoadedBlock(nx, ny, nz)) flags |= TIE;
                } else if (nid > 0 && w.isSolid(nid)) {
                    flags |= TIE;
                }
            }
        }
        return flags;
    }

    /** Rope holds while tied to a post (top or side) or any solid. */
    public static boolean ropeHeld(int flags) {
        return (flags & (POST | POST_TOP | TIE)) != 0;
    }

    /** A plank deck holds while part of a span touching a post, rope or solid. */
    public static boolean plankHeld(int flags) {
        return (flags & (POST | ROPE | TIE)) != 0;
    }

    private static long key(int x, int y, int z) {
        return (((long) (x & 0x1FFFFF)) << 42) | (((long) (y & 0x1FFFFF)) << 21) | ((long) (z & 0x1FFFFF));
    }
}
