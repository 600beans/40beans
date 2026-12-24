package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GRAV "black hole" properties, driven through the real {@link VoxelSim#step}:
 * matter inside the well's pull cube is captured before it can free-fall back out, every
 * material is pulled at the same rate, matter is conserved, and nothing is ever thrown
 * farther from the well than it started.
 */
class VoxelSimGravityTest {
    private static final int N = 16;
    private static final long SEED = 20261223L;

    @BeforeAll
    static void loadSpecDefaults() {
        PowderConfig.SPEC.setConfig(com.electronwill.nightconfig.core.CommentedConfig.inMemory());
        Voxels.refreshFallSpeed();
    }

    private record Scene(InMemoryFieldOwner.Lattice lattice, InMemoryFieldOwner home) {}

    private static Scene wellScene() {
        var lattice = new InMemoryFieldOwner.Lattice(N);
        InMemoryFieldOwner home = lattice.fieldAtBlock(0, 0, 0);
        home.setCell(home.idx(8, 8, 8), Voxels.GRAVITY);
        return new Scene(lattice, home);
    }

    private static void runSteps(Scene s, int steps) {
        var rnd = new InMemoryFieldOwner.DeterministicRandomSource(SEED);
        VoxelSim sim = s.home().sim();
        for (int step = 1; step <= steps; step++) {
            sim.setMoveStamp((byte) step);
            sim.setMoveEpoch(step);
            sim.step(rnd);
            for (InMemoryFieldOwner f : new ArrayList<>(s.lattice().all())) {
                if (f == s.home()) continue;
                f.sim().setMoveStamp((byte) step);
                f.sim().setMoveEpoch(step);
                f.sim().step(rnd);
            }
        }
    }

    /** All voxel positions (world voxel coords) of the given id, plus their count. */
    private static List<int[]> positions(InMemoryFieldOwner.Lattice lattice, int id) {
        List<int[]> out = new ArrayList<>();
        for (InMemoryFieldOwner f : new ArrayList<>(lattice.all())) {
            int bx = f.blockPos().getX() * N, by = f.blockPos().getY() * N, bz = f.blockPos().getZ() * N;
            for (int i = 0; i < f.c().length; i++) {
                if (f.c()[i] != id) continue;
                out.add(new int[]{bx + i % N, by + (i / N) % N, bz + i / (N * N)});
            }
        }
        return out;
    }

    private static double dist(int[] p, double cx, double cy, double cz) {
        double dx = p[0] - cx, dy = p[1] - cy, dz = p[2] - cz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    @Test
    void fallingMatterIsCapturedBeforeItCanFallPastTheWell() {
        Scene s = wellScene();
        // Sand dropped from the top of the well's cube, including directly above the well.
        for (int x = 7; x <= 9; x++)
            for (int z = 7; z <= 9; z++)
                for (int y = 12; y <= 14; y++)
                    s.home().setCell(s.home().idx(x, y, z), Voxels.SAND_ELEMENT);
        int before = positions(s.lattice(), Voxels.SAND_ELEMENT).size();
        assertEquals(27, before);

        runSteps(s, 25);

        List<int[]> after = positions(s.lattice(), Voxels.SAND_ELEMENT);
        assertEquals(before, after.size(), "sand must be captured, not consumed by the well");
        double worst = 0.0;
        for (int[] p : after) {
            // Every grain stays inside the well's field (y >= 0) instead of free-falling out of it,
            // and ends up packed around the well.
            assertTrue(p[1] >= 0, "sand fell past the well and left the field at " + p[0] + "," + p[1] + "," + p[2]);
            worst = Math.max(worst, dist(p, 8.0, 8.0, 8.0));
        }
        // Pulled into a compact ball around the centre (initial top corners were ~10.4 cells away).
        assertTrue(worst <= 6.0, "captured sand should form a compact ball around the well, worst=" + worst);
    }

    @Test
    void everyMaterialIsPulledAtTheSameRate() {
        Scene s = wellScene();
        // Same starting distance (3 cells) on the +X axis: a powder and a static solid.
        s.home().setCell(s.home().idx(11, 8, 8), Voxels.SAND_ELEMENT);
        s.home().setCell(s.home().idx(11, 9, 8), Voxels.IRON);
        runSteps(s, 2);
        List<int[]> sand = positions(s.lattice(), Voxels.SAND_ELEMENT);
        List<int[]> iron = positions(s.lattice(), Voxels.IRON);
        assertEquals(1, sand.size());
        assertEquals(1, iron.size());
        double ds = dist(sand.get(0), 8, 8, 8);
        double di = dist(iron.get(0), 8, 8, 8);
        assertTrue(ds < 3.0, "sand should have moved inward, distance=" + ds);
        assertTrue(di < 3.0, "iron should have moved inward, distance=" + di);
        assertEquals(ds, di, 0.6, "GRAV must pull materials uniformly (sand=" + ds + ", iron=" + di + ")");
    }

    @Test
    void simpleGravityPathAlsoCapturesAndPullsUniformly() {
        PowderConfig.NEWTONIAN_GRAVITY.set(false);
        VoxelSim.refreshTuning();
        try {
            Scene s = wellScene();
            s.home().setCell(s.home().idx(8, 12, 8), Voxels.SAND_ELEMENT);
            s.home().setCell(s.home().idx(12, 8, 8), Voxels.IRON);
            runSteps(s, 12);
            List<int[]> sand = positions(s.lattice(), Voxels.SAND_ELEMENT);
            List<int[]> iron = positions(s.lattice(), Voxels.IRON);
            assertEquals(1, sand.size(), "sand destroyed");
            assertEquals(1, iron.size(), "iron destroyed");
            assertTrue(sand.get(0)[1] >= 0, "sand fell past the well in simple mode");
            double ds = dist(sand.get(0), 8, 8, 8);
            double di = dist(iron.get(0), 8, 8, 8);
            assertTrue(ds <= 2.5, "sand not pulled in: " + ds);
            assertTrue(di <= 2.5, "iron not pulled in: " + di);
        } finally {
            PowderConfig.NEWTONIAN_GRAVITY.set(true);
            VoxelSim.refreshTuning();
        }
    }

    @Test
    void matterInsideTheCubeIsNeverThrownFartherOut() {
        Scene s = wellScene();
        // Voxels spread around the well at mixed distances, including the cube's far corners.
        int[][] spots = {
                {2, 8, 8}, {14, 8, 8}, {8, 2, 8}, {8, 14, 8}, {8, 8, 2}, {8, 8, 14},
                {2, 2, 2}, {14, 14, 14}, {3, 13, 3}, {13, 3, 13}
        };
        for (int[] p : spots) s.home().setCell(s.home().idx(p[0], p[1], p[2]), Voxels.IRON);
        int before = positions(s.lattice(), Voxels.IRON).size();
        assertEquals(spots.length, before);
        double startMax = 0.0;
        for (int[] p : spots) startMax = Math.max(startMax, dist(p, 8, 8, 8));

        for (int step = 0; step < 10; step++) {
            runSteps(s, 1);
            List<int[]> now = positions(s.lattice(), Voxels.IRON);
            assertEquals(before, now.size(), "iron count changed");
            for (int[] p : now) {
                double d = dist(p, 8, 8, 8);
                assertTrue(d <= startMax + 1.0,
                        "a voxel was ejected outward: distance " + d + " > start max " + startMax);
            }
        }
    }
}
