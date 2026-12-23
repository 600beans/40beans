package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic tests and measurements for the bounded linked-group stepping:
 * an oversized connected body is split by the chain cap without tearing, each field
 * steps at most once per epoch, and the printed numbers record cells fallen per game
 * tick at 1, 10 and 50 fields plus simulation ms per field pass.
 */
class VoxelSimGroupSchedulingTest {
    private static final int N = 16;
    private static final long SEED = 987654321L;

    @BeforeAll
    static void load() {
        PowderConfig.SPEC.setConfig(com.electronwill.nightconfig.core.CommentedConfig.inMemory());
        Voxels.refreshFallSpeed();
    }

    private record Pos(int x, int y, int z) {}

    private static void resetFallRoll() {
        try {
            var f = Voxels.class.getDeclaredField("fallRoll");
            f.setAccessible(true);
            f.setInt(null, 0);
        } catch (Exception e) { throw new AssertionError(e); }
    }

    private static void put(InMemoryFieldOwner.Lattice l, int id, int wx, int wy, int wz) {
        var o = l.fieldAtBlock(Math.floorDiv(wx, N), Math.floorDiv(wy, N), Math.floorDiv(wz, N));
        o.setCell(o.idx(Math.floorMod(wx, N), Math.floorMod(wy, N), Math.floorMod(wz, N)), id);
    }

    private static void box(InMemoryFieldOwner.Lattice l, int id, int x0, int x1, int y0, int y1, int z0, int z1) {
        for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++)
            put(l, id, x, y, z);
    }

    private static Set<Pos> voxels(InMemoryFieldOwner.Lattice l, int id) {
        Set<Pos> out = new HashSet<>();
        int count = 0;
        for (var f : l.all()) {
            int bx = f.blockPos().getX() * N, by = f.blockPos().getY() * N, bz = f.blockPos().getZ() * N;
            for (int i = 0; i < f.c().length; i++) if (f.c()[i] == id) {
                out.add(new Pos(bx + i % N, by + (i / N) % N, bz + i / (N * N)));
                count++;
            }
        }
        return out;
    }

    private static List<Integer> components(Set<Pos> v) {
        Set<Pos> unseen = new HashSet<>(v);
        List<Integer> sizes = new ArrayList<>();
        while (!unseen.isEmpty()) {
            Pos s = unseen.iterator().next();
            ArrayDeque<Pos> q = new ArrayDeque<>(List.of(s));
            unseen.remove(s);
            int n = 0;
            while (!q.isEmpty()) {
                Pos p = q.poll();
                n++;
                for (int d = 0; d < 6; d++) {
                    int dx = d == 0 ? 1 : d == 1 ? -1 : 0, dy = d == 2 ? 1 : d == 3 ? -1 : 0, dz = d == 4 ? 1 : d == 5 ? -1 : 0;
                    if (unseen.remove(new Pos(p.x + dx, p.y + dy, p.z + dz))) q.add(new Pos(p.x + dx, p.y + dy, p.z + dz));
                }
            }
            sizes.add(n);
        }
        sizes.sort(Comparator.reverseOrder());
        return sizes;
    }

    private static int emptyRows(Set<Pos> v) {
        var ys = new HashSet<Integer>();
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (Pos p : v) { ys.add(p.y()); min = Math.min(min, p.y()); max = Math.max(max, p.y()); }
        int gaps = 0;
        for (int y = min; y <= max; y++) if (!ys.contains(y)) gaps++;
        return gaps;
    }

    private static int minY(Set<Pos> v) { return v.stream().mapToInt(Pos::y).min().orElseThrow(); }

    /** One production-protocol tick over every field, ascending. */
    private static void tick(InMemoryFieldOwner.Lattice l, int step) {
        List<InMemoryFieldOwner> fields = new ArrayList<>(l.all());
        fields.sort(Comparator.comparingInt((InMemoryFieldOwner f) -> f.blockPos().getX())
                .thenComparingInt(f -> f.blockPos().getY())
                .thenComparingInt(f -> f.blockPos().getZ()));
        var rnd = new InMemoryFieldOwner.DeterministicRandomSource(SEED + step);
        for (InMemoryFieldOwner f : fields) {
            f.sim().setMoveStamp((byte) step);
            f.sim().setMoveEpoch(step);
            f.sim().stepMotion(rnd);
        }
    }

    /**
     * A 12-field-tall connected body in one tick: the chain cap splits it, but the boundary
     * every column crosses is kept attached (epoch-pinned columnBudget), so nothing tears.
     */
    @Test
    void oversizedGroupSplitsWithoutTearing() {
        var lattice = new InMemoryFieldOwner.Lattice(N);
        box(lattice, Voxels.SAND_ELEMENT, 6, 9, 8, 8 + 12 * N - 1, 6, 9); // 4x192x4, 12 fields
        int count = 4 * 4 * 12 * N;
        resetFallRoll();
        int cappedBefore = VoxelSim.groupCapped;
        int stepsBefore = VoxelSim.groupSteps;
        tick(lattice, 1);
        Set<Pos> sand = voxels(lattice, Voxels.SAND_ELEMENT);
        assertEquals(count, sand.size(), "voxels lost");
        assertEquals(List.of(count), components(sand), "split group tore the blob");
        assertEquals(0, emptyRows(sand), "split group opened empty rows");
        int chain = VoxelSim.groupSteps - stepsBefore;
        assertTrue(chain <= VoxelSim.MAX_GROUP_STEPS * lattice.all().size(),
                "chain steps not bounded: " + chain);
    }

    /** A field already stepped via a hook is not stepped twice in the same epoch. */
    @Test
    void hookSteppedFieldIsNotSteppedTwice() {
        var lattice = new InMemoryFieldOwner.Lattice(N);
        box(lattice, Voxels.SAND_ELEMENT, 6, 9, 13, 18, 6, 9);
        resetFallRoll();
        List<InMemoryFieldOwner> fields = new ArrayList<>(lattice.all());
        fields.sort(Comparator.comparingInt((InMemoryFieldOwner f) -> f.blockPos().getY()));
        var lower = fields.get(0);
        var upper = fields.get(fields.size() - 1);
        var rnd = new InMemoryFieldOwner.DeterministicRandomSource(SEED);
        lower.sim().setMoveStamp((byte) 1);
        lower.sim().setMoveEpoch(1);
        lower.sim().stepMotion(rnd);
        Set<Pos> afterFirst = voxels(lattice, Voxels.SAND_ELEMENT);
        assertTrue(upper.sim().changed, "upper field not stepped by the hook");
        // Same epoch from the ticker: the epoch guard must make it a no-op.
        upper.sim().setMoveStamp((byte) 1);
        upper.sim().setMoveEpoch(1);
        upper.sim().stepMotion(rnd);
        assertEquals(afterFirst, voxels(lattice, Voxels.SAND_ELEMENT), "field stepped twice in one epoch");
    }

    /** Cells fallen per game tick for free-falling 4x4 blobs 1, 10 and 50 fields tall. */
    @Test
    void cellsFallenPerTickAt1_10_50Fields() {
        StringBuilder line = new StringBuilder("cells/tick: ");
        for (int fieldCount : new int[]{1, 10, 50}) {
            var lattice = new InMemoryFieldOwner.Lattice(N);
            int height = fieldCount * N;
            box(lattice, Voxels.SAND_ELEMENT, 6, 9, 40, 40 + height - 1, 6, 9);
            int count = 16 * height;
            resetFallRoll();
            int start = 40;
            int ticks = 5;
            for (int s = 1; s <= ticks; s++) tick(lattice, s);
            Set<Pos> sand = voxels(lattice, Voxels.SAND_ELEMENT);
            assertEquals(count, sand.size(), fieldCount + " fields: voxels lost");
            assertEquals(List.of(count), components(sand), fieldCount + " fields: fragmented");
            assertEquals(0, emptyRows(sand), fieldCount + " fields: empty rows");
            double cellsPerTick = (double) (start - minY(sand)) / ticks;
            line.append(fieldCount).append("f=").append(String.format(java.util.Locale.ROOT, "%.1f", cellsPerTick)).append("  ");
            assertTrue(cellsPerTick >= 1.0, fieldCount + " fields barely fell: " + cellsPerTick);
        }
        System.out.println(line);
    }

    /** Measured simulation ms per field pass (movement only - not mesh rebuild). */
    @Test
    void simMsPerFieldPass() {
        var lattice = new InMemoryFieldOwner.Lattice(N);
        box(lattice, Voxels.SAND_ELEMENT, 6, 9, 4, 11, 6, 9); // 4x8x4 dense loose field
        var field = lattice.all().iterator().next();
        var rnd = new InMemoryFieldOwner.DeterministicRandomSource(SEED);
        int passes = 300;
        // Warm up.
        for (int i = 0; i < 50; i++) { field.sim().setMoveStamp((byte) i); field.sim().setMoveEpoch(i); field.sim().stepMotion(rnd); }
        long t0 = System.nanoTime();
        for (int i = 0; i < passes; i++) {
            field.sim().setMoveStamp((byte) (100 + i));
            field.sim().setMoveEpoch(100 + i);
            field.sim().stepMotion(rnd);
        }
        double msPerPass = (System.nanoTime() - t0) / 1.0E6 / passes;
        System.out.println(String.format(java.util.Locale.ROOT, "sim ms/pass: %.3f", msPerPass));
        assertTrue(msPerPass < 50.0, "sim pass unexpectedly slow: " + msPerPass);
    }
}
