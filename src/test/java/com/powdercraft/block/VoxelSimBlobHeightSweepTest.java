package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Height-sweep diagnostic for internal blob holes: solid cubes and stepped irregular
 * blobs at heights 3, 5, 8, 12, 16, 20, for sand and water. After every simulation
 * pass it captures: per-element voxel conservation, connected component count,
 * detached voxel count (components must be exactly [count]), column gaps (missing y
 * inside a (x,z) column), and empty horizontal rows.
 */
class VoxelSimBlobHeightSweepTest {
    private static final int N = 16;
    private static final long SEED = 987654321L;
    private static final int PASSES = 5;

    @BeforeAll
    static void loadSpecDefaults() {
        PowderConfig.SPEC.setConfig(com.electronwill.nightconfig.core.CommentedConfig.inMemory());
        Voxels.refreshFallSpeed();
    }

    private record Pos(int x, int y, int z) {
        Pos down() { return new Pos(x, y - 1, z); }
        List<Pos> neighbours() {
            return List.of(new Pos(x - 1, y, z), new Pos(x + 1, y, z),
                    new Pos(x, y - 1, z), new Pos(x, y + 1, z),
                    new Pos(x, y, z - 1), new Pos(x, y, z + 1));
        }
        @Override public String toString() { return x + "," + y + "," + z; }
    }

    // ------------------------------------------------------------ harness (mirrors VoxelSimMovementScenariosTest)

    private static InMemoryFieldOwner.Lattice lattice() {
        return new InMemoryFieldOwner.Lattice(N);
    }

    private static void resetFallRoll() {
        try {
            var f = Voxels.class.getDeclaredField("fallRoll");
            f.setAccessible(true);
            f.setInt(null, 0);
        } catch (Exception e) {
            throw new AssertionError("could not reset Voxels.fallRoll", e);
        }
    }

    private static void put(InMemoryFieldOwner.Lattice lattice, int id, int wx, int wy, int wz) {
        InMemoryFieldOwner owner = lattice.fieldAtBlock(
                Math.floorDiv(wx, N), Math.floorDiv(wy, N), Math.floorDiv(wz, N));
        int lx = Math.floorMod(wx, N), ly = Math.floorMod(wy, N), lz = Math.floorMod(wz, N);
        owner.setCell(owner.idx(lx, ly, lz), id);
    }

    private static void box(InMemoryFieldOwner.Lattice lattice, int id,
                            int x0, int x1, int y0, int y1, int z0, int z1) {
        for (int x = x0; x <= x1; x++)
            for (int y = y0; y <= y1; y++)
                for (int z = z0; z <= z1; z++)
                    put(lattice, id, x, y, z);
    }

    private static void cubeAt(InMemoryFieldOwner.Lattice l, int id, int y0, int h) {
        // 4x4 cross-section, height h, airborne at y0.
        box(l, id, 6, 9, y0, y0 + h - 1, 6, 9);
    }

    private static void irregularAt(InMemoryFieldOwner.Lattice l, int id, int y0, int h) {
        for (int y = y0; y < y0 + h; y++) {
            int half = switch (y - y0) {
                case 0, 1 -> 2;
                case 2, 3 -> 3;
                case 4, 5 -> 2;
                default -> 1;
            };
            box(l, id, 8 - half, 8 + half - 1, y, y, 8 - half, 8 + half - 1);
        }
    }

    private static Map<Pos, Integer> world(InMemoryFieldOwner.Lattice lattice) {
        Map<Pos, Integer> world = new HashMap<>();
        for (InMemoryFieldOwner f : lattice.all()) {
            int bx = f.blockPos().getX() * N, by = f.blockPos().getY() * N, bz = f.blockPos().getZ() * N;
            for (int i = 0; i < f.c().length; i++) {
                int id = f.c()[i];
                if (id == 0) continue;
                Pos p = new Pos(bx + i % N, by + (i / N) % N, bz + i / (N * N));
                world.put(p, id);
            }
        }
        return world;
    }

    private static List<Integer> componentSizes(Set<Pos> voxels) {
        Set<Pos> unseen = new HashSet<>(voxels);
        List<Integer> sizes = new ArrayList<>();
        while (!unseen.isEmpty()) {
            Pos start = unseen.iterator().next();
            int size = 0;
            ArrayDeque<Pos> queue = new ArrayDeque<>(List.of(start));
            unseen.remove(start);
            while (!queue.isEmpty()) {
                Pos p = queue.poll();
                size++;
                for (Pos n : p.neighbours())
                    if (unseen.remove(n)) queue.add(n);
            }
            sizes.add(size);
        }
        sizes.sort(Comparator.reverseOrder());
        return sizes;
    }

    // ------------------------------------------------------------ per-pass capture + assertions

    private static void assertClean(String label, InMemoryFieldOwner.Lattice lattice, int id, int expectedCount) {
        Map<Pos, Integer> world = world(lattice);
        // Conservation: exactly one element with the initial voxel count.
        Map<Integer, Integer> counts = new TreeMap<>();
        for (var e : world.entrySet()) counts.merge(e.getValue(), 1, Integer::sum);
        assertEquals(Map.of(id, expectedCount), counts, label + ": conservation " + counts);
        // Single face-connected component (no detached voxels).
        Set<Pos> vox = new HashSet<>();
        for (Pos p : world.keySet()) vox.add(p);
        assertEquals(List.of(expectedCount), componentSizes(vox), label + ": components");
        // No column gaps: each (x,z) column's occupied y-set is contiguous.
        Map<String, List<Integer>> cols = new TreeMap<>();
        for (Pos p : vox) cols.computeIfAbsent(p.x() + "," + p.z(), k -> new ArrayList<>()).add(p.y());
        for (var e : cols.entrySet()) {
            List<Integer> ys = e.getValue();
            Collections.sort(ys);
            int span = ys.get(ys.size() - 1) - ys.get(0) + 1;
            assertEquals(span, ys.size(), label + ": column " + e.getKey() + " has gaps");
        }
        // No empty horizontal rows inside the occupied y-range.
        Set<Integer> ys = new HashSet<>();
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (Pos p : vox) { ys.add(p.y()); minY = Math.min(minY, p.y()); maxY = Math.max(maxY, p.y()); }
        for (int y = minY; y <= maxY; y++) assertTrue(ys.contains(y), label + ": empty row y=" + y);
    }

    // ------------------------------------------------------------ driver

    private static int countVoxels(String shape, int height) {
        if (shape.equals("cube")) return 16 * height;
        int total = 0;
        for (int i = 0; i < height; i++) {
            int half = switch (i) { case 0, 1 -> 2; case 2, 3 -> 3; case 4, 5 -> 2; default -> 1; };
            total += (2 * half) * (2 * half);
        }
        return total;
    }

    private static void runCase(String shape, int height, int id) {
        runCase(shape, height, id, 4, 0);
    }

    private static void runCase(String shape, int height, int id, int width, int mode) {
        var lattice = lattice();
        if (shape.equals("cube")) box(lattice, id, 8 - width / 2, 8 + width / 2 - 1, 20, 20 + height - 1, 8 - width / 2, 8 + width / 2 - 1);
        else irregularAt(lattice, id, 20, height);
        int expected = shape.equals("cube") ? width * width * height : countVoxels(shape, height);
        resetFallRoll();
        var rnd = new InMemoryFieldOwner.DeterministicRandomSource(SEED);
        for (int p = 1; p <= PASSES; p++) {
            List<InMemoryFieldOwner> fields = new ArrayList<>(lattice.all());
            var cmp = Comparator.comparingInt((InMemoryFieldOwner f) -> f.blockPos().getX())
                    .thenComparingInt(f -> f.blockPos().getY())
                    .thenComparingInt(f -> f.blockPos().getZ());
            if (mode == 1 || (mode == 2 && p % 2 == 0)) cmp = cmp.reversed();
            fields.sort(cmp);
            for (InMemoryFieldOwner f : fields) {
                f.sim().setMoveStamp((byte) p);
                f.sim().setMoveEpoch(p);
                f.sim().stepMotion(rnd);
            }
            assertClean(shape + "/" + height + "/w" + width + "/m" + mode + "/"
                    + (id == Voxels.SAND_ELEMENT ? "sand" : "water")
                    + " pass" + p, lattice, id, expected);
        }
    }

    @Test
    void heightSweepCubesAndIrregularsSandWater() {
        int[] heights = {3, 5, 8, 12, 16, 20};
        for (String shape : new String[]{"cube", "irregular"}) {
            for (int h : heights) {
                runCase(shape, h, Voxels.SAND_ELEMENT);
                runCase(shape, h, Voxels.WATER_ELEMENT);
            }
        }
    }

    /**
     * Wide + tall + long-fall sweep across field-processing orders: the gameplay cases that
     * exposed visual holes. 8x8 cross-sections at 5, 12 and 20 blocks tall, 20 passes each,
     * ascending/descending/alternating, sand and water. Detached side clusters or internal
     * holes would show as component/column-gap/conservation failures here.
     */
    @Test
    void wideTallBlobsStayIntactAcrossOrdersAndLongFalls() {
        int[] heights = {5, 12, 20};
        for (int mode = 0; mode < 3; mode++) {
            for (int h : heights) {
                runCase("cube", h, Voxels.SAND_ELEMENT, 8, mode);
                runCase("cube", h, Voxels.WATER_ELEMENT, 8, mode);
            }
        }
    }
}
