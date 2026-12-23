package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * First production-logic test: runs the real {@link VoxelSim} movement code
 * ({@code stepMotion}) over an in-memory field lattice and checks conservation of matter,
 * occupancy-bitmap exactness, and run-to-run determinism under a seeded random source.
 */
class VoxelSimMotionTest {
    private static final int N = 16;
    private static final int SAND = 24;
    private static final long SEED = 20261222L;
    private static final int STEPS = 30;

    @BeforeAll
    static void loadSpecDefaults() {
        // Forge refuses config reads before the spec is loaded (dev env). Loading the real
        // PowderConfig spec over an empty config makes every read fall back to its declared
        // default - the same values the game uses for a fresh config file.
        PowderConfig.SPEC.setConfig(com.electronwill.nightconfig.core.CommentedConfig.inMemory());
    }

    private record Scene(InMemoryFieldOwner.Lattice lattice, InMemoryFieldOwner home) {}

    /** An inert static floor at y=0 with a 2x2x6 sand column suspended above it. */
    private static Scene scene() {
        var lattice = new InMemoryFieldOwner.Lattice(N);
        InMemoryFieldOwner home = lattice.fieldAtBlock(0, 0, 0);
        for (int x = 0; x < N; x++)
            for (int z = 0; z < N; z++)
                home.setCell(home.idx(x, 0, z), Voxels.IRON);
        for (int x = 7; x <= 8; x++)
            for (int z = 7; z <= 8; z++)
                for (int y = 8; y < 8 + SAND / 4; y++)
                    home.setCell(home.idx(x, y, z), Voxels.SAND_ELEMENT);
        return new Scene(lattice, home);
    }

    private static void runSteps(Scene scene) {
        VoxelSim sim = scene.home().sim();
        var rnd = new InMemoryFieldOwner.DeterministicRandomSource(SEED);
        // Same per-pass stamp/epoch protocol VoxelBlockEntity.tickSimBody drives in production.
        for (int step = 1; step <= STEPS; step++) {
            sim.setMoveStamp((byte) step);
            sim.setMoveEpoch(step);
            sim.stepMotion(rnd);
            // Neighbouring fields created by cross-boundary movement step with the same stamps.
            for (InMemoryFieldOwner f : scene.lattice().all()) {
                if (f != scene.home()) {
                    f.sim().setMoveStamp((byte) step);
                    f.sim().setMoveEpoch(step);
                    f.sim().stepMotion(rnd);
                }
            }
        }
    }

    private static Map<String, short[]> snapshot(InMemoryFieldOwner.Lattice lattice) {
        var snap = new TreeMap<String, short[]>();
        for (InMemoryFieldOwner f : lattice.all())
            snap.put(f.blockPos().toString(), Arrays.copyOf(f.c(), f.c().length));
        return snap;
    }

    @Test
    void sandFallsConservingMatterWithExactOccupancyAndDeterministicOutcome() {
        Scene first = scene();
        runSteps(first);

        int sand = 0;
        int lowestSandY = Integer.MAX_VALUE;
        for (InMemoryFieldOwner f : first.lattice().all()) {
            // Occupancy bitmap must exactly match the non-empty cells.
            long bits = 0;
            for (long w : f.occupancy()) bits += Long.bitCount(w);
            assertEquals(f.occupiedCount(), bits, "occupancy bitmap drifted from cell array");

            int n = f.simN();
            for (int i = 0; i < f.c().length; i++) {
                if (f.c()[i] == Voxels.SAND_ELEMENT) {
                    sand++;
                    int y = f.blockPos().getY() * n + (i / n) % n;
                    lowestSandY = Math.min(lowestSandY, y);
                }
            }
        }

        // Conservation: no sand created or destroyed by movement.
        assertEquals(SAND, sand, "sand voxel count changed during movement");
        // The column actually fell, and landed on (not through) the iron floor at y=0.
        assertTrue(lowestSandY > 0, "sand fell through the iron floor");
        assertTrue(lowestSandY < 8, "sand never fell from its starting column");

        // Determinism: a fresh scene with the same seed and stamps ends identically.
        Scene second = scene();
        runSteps(second);
        Map<String, short[]> a = snapshot(first.lattice());
        Map<String, short[]> b = snapshot(second.lattice());
        assertEquals(a.keySet(), b.keySet(), "created neighbour fields differ between runs");
        for (String key : a.keySet())
            assertArrayEquals(a.get(key), b.get(key), "final cells differ between seeded runs at " + key);
    }
}
