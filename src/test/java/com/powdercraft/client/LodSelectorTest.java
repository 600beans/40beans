package com.powdercraft.client;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic tests for the budget-thinned LOD selection: silhouettes and thin
 * structures must survive, interior detail must go first, and the subset must be
 * deterministic, duplicate-free and never exceed the sample budget.
 */
class LodSelectorTest {
    private static final int N = 16;
    private static final int COUNT = N * N * N;

    /** Solid 16^3 mass: the surface flag marks the outer shell only. */
    private static byte[] solidMass() {
        byte[] s = new byte[COUNT];
        for (int y = 0; y < N; y++)
            for (int z = 0; z < N; z++)
                for (int x = 0; x < N; x++)
                    if (x == 0 || x == N - 1 || y == 0 || y == N - 1 || z == 0 || z == N - 1)
                        s[idx(x, y, z)] = 1;
        return s;
    }

    /** Thin plate (1 voxel thick) - every cell is surface. */
    private static byte[] thinPlate() {
        byte[] s = new byte[COUNT];
        for (int y = 0; y < N; y++)
            for (int x = 0; x < N; x++)
                s[idx(x, y, 8)] = 1;
        return s;
    }

    private static int idx(int x, int y, int z) {
        return x + N * (y + N * z);
    }

    private static int shellCount(byte[] mask) {
        int n = 0;
        for (byte b : mask) if (b != 0) n++;
        return n;
    }

    @Test
    void solidMassKeepsEverySurfaceVoxelWhenBudgetAllows() {
        byte[] mask = solidMass();
        int shell = shellCount(mask); // 1352
        int samples = shell + 200;    // budget above the shell
        int[] out = new int[COUNT];
        int kept = LodSelector.select(mask, COUNT, samples, 12345L, out);

        Set<Integer> chosen = new HashSet<>();
        for (int k = 0; k < kept; k++) chosen.add(out[k]);
        for (int i = 0; i < COUNT; i++) {
            if (mask[i] != 0) assertTrue(chosen.contains(i), "surface voxel " + i + " dropped");
        }
        assertTrue(kept <= samples, "kept " + kept + " over budget " + samples);
        assertTrue(kept >= samples - samples / 10, "under-filled too much: " + kept + " of " + samples);
    }

    @Test
    void interiorIsReducedBeforeExterior() {
        byte[] mask = solidMass();
        int samples = 400; // below the shell
        int[] out = new int[COUNT];
        int kept = LodSelector.select(mask, COUNT, samples, 999L, out);
        for (int k = 0; k < kept; k++) {
            assertTrue(mask[out[k]] != 0, "interior voxel drawn while surface exceeds budget");
        }
        assertTrue(kept <= samples);
        assertTrue(kept > 0, "nothing survived");
    }

    @Test
    void thinPlateAlwaysSurvivesBudgetPressure() {
        byte[] mask = thinPlate();
        int plate = shellCount(mask); // 256
        for (int samples : new int[]{16, 64, 128, 255}) {
            int[] out = new int[COUNT];
            int kept = LodSelector.select(mask, COUNT, samples, 42L, out);
            assertTrue(kept > 0, "thin plate vanished at samples=" + samples);
            assertTrue(kept <= samples);
            for (int k = 0; k < kept; k++) {
                assertTrue(mask[out[k]] != 0, "selected a non-plate cell");
            }
            if (samples >= plate) assertEquals(plate, kept, "plate not fully kept when it fits");
        }
    }

    @Test
    void selectionIsDeterministicAndDuplicateFree() {
        byte[] mask = solidMass();
        int[] a = new int[COUNT];
        int[] b = new int[COUNT];
        int na = LodSelector.select(mask, COUNT, 700, 7L, a);
        int nb = LodSelector.select(mask, COUNT, 700, 7L, b);
        assertEquals(na, nb);
        for (int k = 0; k < na; k++) assertEquals(a[k], b[k], "non-deterministic at " + k);
        Set<Integer> seen = new HashSet<>();
        for (int k = 0; k < na; k++) assertTrue(seen.add(a[k]), "duplicate slot " + a[k]);
    }

    @Test
    void fullBudgetKeepsEverything() {
        byte[] mask = solidMass();
        int[] out = new int[COUNT];
        assertEquals(COUNT, LodSelector.select(mask, COUNT, COUNT, 1L, out));
        for (int i = 0; i < COUNT; i++) assertEquals(i, out[i]);
        assertEquals(COUNT, LodSelector.select(mask, COUNT, COUNT + 500, 1L, out));
    }

    @Test
    void keptCountIsMonotoneInBudget() {
        byte[] mask = solidMass();
        int[] out = new int[COUNT];
        int prev = 0;
        for (int samples : new int[]{100, 300, 800, 1500, 3000}) {
            int kept = LodSelector.select(mask, COUNT, samples, 5L, out);
            assertTrue(kept >= prev, "kept count dropped from " + prev + " to " + kept + " at " + samples);
            assertTrue(kept <= samples);
            prev = kept;
        }
    }

    @Test
    void emptyInputsSelectNothing() {
        int[] out = new int[COUNT];
        assertEquals(0, LodSelector.select(solidMass(), 0, 100, 3L, out));
        assertEquals(0, LodSelector.select(solidMass(), COUNT, 0, 3L, out));
    }

    @Test
    void allInteriorFieldStillRespectsTheBudget() {
        // No surface flags at all: every voxel is interior, so the fill is interior-only.
        int[] out = new int[COUNT];
        int kept = LodSelector.select(new byte[COUNT], COUNT, 100, 3L, out);
        assertTrue(kept <= 100);
        assertTrue(kept > 0);
    }
}
