package com.powdercraft.client;

/**
 * Surface classification for budget-thinned LOD: a voxel is "surface" when at least
 * one of its six face neighbours holds a different element, or lies outside the field
 * (field boundaries always count as surface - that is what keeps multi-field blobs
 * closed at their seams when the quad budget thins them).
 *
 * <p>Pure short[] logic with no Minecraft dependency, so it runs (and is measured) in
 * unit tests. Deliberately cheaper than exposedFaces(): it compares element ids only
 * and never resolves an element kind.
 */
public final class SurfaceMask {
    private SurfaceMask() {}

    public static boolean isSurface(short[] c, int sn, int x, int y, int z) {
        int id = c[x + sn * (y + sn * z)];
        return differs(c, sn, x + 1, y, z, id)
                || differs(c, sn, x - 1, y, z, id)
                || differs(c, sn, x, y + 1, z, id)
                || differs(c, sn, x, y - 1, z, id)
                || differs(c, sn, x, y, z + 1, id)
                || differs(c, sn, x, y, z - 1, id);
    }

    private static boolean differs(short[] c, int sn, int x, int y, int z, int id) {
        if (x < 0 || x >= sn || y < 0 || y >= sn || z < 0 || z >= sn) return true; // boundary = exposed
        return c[x + sn * (y + sn * z)] != id;
    }

    /**
     * Fills {@code out[k]} for each slot k (cell index {@code slots[k]}) and returns the
     * number of surface voxels. {@code out} must have room for {@code count} entries.
     */
    public static int fillSlots(short[] c, int sn, int[] slots, int count, byte[] out) {
        int surf = 0;
        for (int k = 0; k < count; k++) {
            int i = slots[k];
            boolean s = isSurface(c, sn, i % sn, (i / sn) % sn, i / (sn * sn));
            out[k] = (byte) (s ? 1 : 0);
            if (s) surf++;
        }
        return surf;
    }
}
