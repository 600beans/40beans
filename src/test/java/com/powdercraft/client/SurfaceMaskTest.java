package com.powdercraft.client;

import com.powdercraft.block.Voxels;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.powdercraft.PowderConfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Correctness (and a real offline cost measurement) for the LOD surface mask:
 * solid interiors must classify interior, exposed faces / edges / corners and field
 * boundaries must classify surface, and the mask must depend on exactly the cells
 * that can change it (single-cell and adjacent-field changes).
 */
class SurfaceMaskTest {
    private static final int N = 16;

    @BeforeAll
    static void loadSpecDefaults() {
        PowderConfig.SPEC.setConfig(com.electronwill.nightconfig.core.CommentedConfig.inMemory());
        Voxels.refreshFallSpeed();
    }

    private static int idx(int x, int y, int z) {
        return x + N * (y + N * z);
    }

    /** 16^3 solid sand cube. */
    private static short[] solid() {
        short[] c = new short[N * N * N];
        java.util.Arrays.fill(c, (short) Voxels.SAND_ELEMENT);
        return c;
    }

    @Test
    void solidInteriorIsNotSurface() {
        short[] c = solid();
        assertFalse(SurfaceMask.isSurface(c, N, 8, 8, 8), "centre of a solid mass marked surface");
        assertFalse(SurfaceMask.isSurface(c, N, 1, 8, 8), "inner voxel marked surface");
    }

    @Test
    void exposedFacesEdgesAndCornersAreSurface() {
        short[] c = solid();
        assertTrue(SurfaceMask.isSurface(c, N, 0, 8, 8), "face voxel (x=0)");
        assertTrue(SurfaceMask.isSurface(c, N, 8, 8, N - 1), "face voxel (z=max)");
        assertTrue(SurfaceMask.isSurface(c, N, 0, 0, 8), "edge voxel");
        assertTrue(SurfaceMask.isSurface(c, N, 0, 0, 0), "corner voxel");
    }

    @Test
    void fieldBoundaryCountsAsSurface() {
        short[] c = solid();
        // Outside the field is "different", so every boundary row is surface even when
        // the neighbouring cell inside is the same element (the multi-field seam case).
        assertTrue(SurfaceMask.isSurface(c, N, 8, N - 1, 8), "top row must be surface");
        assertTrue(SurfaceMask.isSurface(c, N, 8, 0, 8), "bottom row must be surface");
        assertTrue(SurfaceMask.isSurface(c, N, N - 1, 8, 8), "east row must be surface");
    }

    @Test
    void singleCellChangeUpdatesItselfAndNeighbours() {
        short[] c = solid();
        c[idx(8, 8, 8)] = 0; // carve one cell
        // The carved cell is air; air is never in a field's visible list, so only the
        // material neighbours matter here.
        assertTrue(SurfaceMask.isSurface(c, N, 7, 8, 8), "west neighbour must become surface");
        assertTrue(SurfaceMask.isSurface(c, N, 9, 8, 8), "east neighbour must become surface");
        assertTrue(SurfaceMask.isSurface(c, N, 8, 9, 8), "upper neighbour must become surface");
        assertTrue(SurfaceMask.isSurface(c, N, 8, 7, 8), "lower neighbour must become surface");
        assertTrue(SurfaceMask.isSurface(c, N, 8, 8, 7), "north neighbour must become surface");
        assertTrue(SurfaceMask.isSurface(c, N, 8, 8, 9), "south neighbour must become surface");
        // Two cells away is unaffected by the carve.
        assertFalse(SurfaceMask.isSurface(c, N, 6, 8, 8), "cell two away should stay interior");
    }

    @Test
    void adjacentFieldChangeFlipsTheBoundaryRow() {
        short[] c = solid();
        assertTrue(SurfaceMask.isSurface(c, N, 8, N - 1, 8));
        // A cell at the top row emptied (what a neighbouring field's motion causes here):
        // the boundary cell is now air, and the cell below it must become surface.
        c[idx(8, N - 1, 8)] = 0;
        assertTrue(SurfaceMask.isSurface(c, N, 8, N - 2, 8),
                "cell below an emptied boundary cell must become surface");
        assertTrue(SurfaceMask.isSurface(c, N, 7, N - 1, 8),
                "side neighbour of an emptied boundary cell must become surface");
    }

    @Test
    void fillSlotsMatchesDirectClassification() {
        short[] c = solid();
        c[idx(3, 3, 3)] = 0;
        c[idx(5, 9, 12)] = 0;
        int[] slots = new int[]{idx(3, 3, 4), idx(8, 8, 8), idx(5, 9, 13), idx(0, 0, 0), idx(15, 15, 15)};
        byte[] out = new byte[slots.length];
        int surf = SurfaceMask.fillSlots(c, N, slots, slots.length, out);
        int expected = 0;
        for (int k = 0; k < slots.length; k++) {
            int i = slots[k];
            boolean s = SurfaceMask.isSurface(c, N, i % N, (i / N) % N, i / (N * N));
            assertEquals(s ? 1 : 0, out[k]);
            if (s) expected++;
        }
        assertEquals(expected, surf);
    }

    /**
     * Cost measurement (Task 1): per-voxel time of the mask versus an exposedFaces-
     * equivalent that also resolves element kinds for every differing neighbour.
     * Printed for the record; the assertion is a very generous upper bound only.
     */
    @Test
    void measureMaskCostPerVoxel() {
        short[] c = solid();
        c[idx(4, 4, 4)] = 0; c[idx(10, 10, 10)] = 0; c[idx(7, 12, 3)] = 0;
        int count = 4096;
        int[] slots = new int[count];
        for (int i = 0; i < count; i++) slots[i] = i;
        byte[] out = new byte[count];
        // Warm up both paths.
        for (int w = 0; w < 50; w++) {
            SurfaceMask.fillSlots(c, N, slots, count, out);
            exposedFacesEquivalent(c, N, count);
        }
        int iters = 300;
        long t0 = System.nanoTime();
        for (int it = 0; it < iters; it++) SurfaceMask.fillSlots(c, N, slots, count, out);
        long maskNs = System.nanoTime() - t0;
        t0 = System.nanoTime();
        for (int it = 0; it < iters; it++) exposedFacesEquivalent(c, N, count);
        long baseNs = System.nanoTime() - t0;
        double maskPerVoxel = (double) maskNs / (iters * count);
        double basePerVoxel = (double) baseNs / (iters * count);
        System.out.printf(java.util.Locale.ROOT,
                "surface-mask %.2f ns/voxel   exposedFaces-equivalent %.2f ns/voxel   ratio %.2fx%n",
                maskPerVoxel, basePerVoxel, maskPerVoxel / basePerVoxel);
        assertTrue(maskPerVoxel < 200.0, "mask cost regressed: " + maskPerVoxel + " ns/voxel");
    }

    /** Replica of exposedFaces()'s work: id compare, then kind resolution for differing neighbours. */
    private static int exposedFacesEquivalent(short[] c, int sn, int count) {
        int sum = 0;
        for (int i = 0; i < count; i++) {
            int x = i % sn, y = (i / sn) % sn, z = i / (sn * sn);
            int id = c[i];
            int faces = 0;
            for (int d = 0; d < 6; d++) {
                int nx = x + (d == 0 ? 1 : d == 1 ? -1 : 0);
                int ny = y + (d == 2 ? 1 : d == 3 ? -1 : 0);
                int nz = z + (d == 4 ? 1 : d == 5 ? -1 : 0);
                int nid = (nx < 0 || nx >= sn || ny < 0 || ny >= sn || nz < 0 || nz >= sn)
                        ? 0 : c[nx + sn * (ny + sn * nz)];
                if (nid == id) continue;
                if (nid != 0) {
                    Voxels.K kind = Voxels.kind(nid);
                    if (kind == Voxels.K.STATIC) continue; // opaque neighbour hides the face
                }
                faces++;
            }
            sum += faces;
        }
        return sum;
    }
}
