package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deferred-field catch-up: a field that lost passes to the shared budget repays the
 * gravity distance on its next run via {@link VoxelSim#fallScale}. These tests drive the
 * real movement code over the in-memory lattice and pin the properties that matter:
 * distance equivalence at 1st/2nd/4th-step cadences, no truncated cross-field fall
 * distance, no floor penetration while boosted, and the linked-step contract
 * (caller's fallScale, debt cleared once, scale restored). fallScale must stay
 * gravity-only.
 */
class VoxelSimFallScaleTest {
    private static final int N = 16;
    private static final long SEED = 987654321L;

    @BeforeAll
    static void loadSpecDefaults() {
        PowderConfig.SPEC.setConfig(com.electronwill.nightconfig.core.CommentedConfig.inMemory());
        Voxels.refreshFallSpeed();
    }

    private record Pos(int x, int y, int z) {
        List<Pos> neighbours() {
            return List.of(new Pos(x - 1, y, z), new Pos(x + 1, y, z),
                    new Pos(x, y - 1, z), new Pos(x, y + 1, z),
                    new Pos(x, y, z - 1), new Pos(x, y, z + 1));
        }
        @Override public String toString() { return x + "," + y + "," + z; }
    }

    // ------------------------------------------------------------ harness

    /** Voxels.spendFraction advances a static rolling counter; equal runs start equal. */
    private static void resetFallRoll() {
        try {
            Field f = Voxels.class.getDeclaredField("fallRoll");
            f.setAccessible(true);
            f.setInt(null, 0);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("could not reset Voxels.fallRoll", e);
        }
    }

    /**
     * Runs a test body with one deterministic slow step per pass (1 cell), so cadence
     * equivalence can be observed inside a single field without boundary effects. The
     * previous config is restored afterwards.
     */
    private static void withSlowFall(Runnable body) {
        double oldSpeed = PowderConfig.FALL_SPEED_MULTIPLIER.get();
        int oldVertical = PowderConfig.VERTICAL_FALL_PERCENT.get();
        int oldCap = PowderConfig.FALL_STEP_CAP.get();
        try {
            PowderConfig.FALL_SPEED_MULTIPLIER.set(1024.0D);
            PowderConfig.VERTICAL_FALL_PERCENT.set(100);
            PowderConfig.FALL_STEP_CAP.set(1);
            Voxels.refreshFallSpeed();
            body.run();
        } finally {
            PowderConfig.FALL_SPEED_MULTIPLIER.set(oldSpeed);
            PowderConfig.VERTICAL_FALL_PERCENT.set(oldVertical);
            PowderConfig.FALL_STEP_CAP.set(oldCap);
            Voxels.refreshFallSpeed();
        }
    }

    private static void put(InMemoryFieldOwner.Lattice lattice, int id, int wx, int wy, int wz) {
        InMemoryFieldOwner owner = lattice.fieldAtBlock(
                Math.floorDiv(wx, N), Math.floorDiv(wy, N), Math.floorDiv(wz, N));
        owner.setCell(owner.idx(Math.floorMod(wx, N), Math.floorMod(wy, N), Math.floorMod(wz, N)), id);
    }

    private static void box(InMemoryFieldOwner.Lattice lattice, int id,
                            int x0, int x1, int y0, int y1, int z0, int z1) {
        for (int x = x0; x <= x1; x++)
            for (int y = y0; y <= y1; y++)
                for (int z = z0; z <= z1; z++)
                    put(lattice, id, x, y, z);
    }

    private static Set<Pos> voxels(InMemoryFieldOwner.Lattice lattice, int id) {
        Set<Pos> out = new HashSet<>();
        for (InMemoryFieldOwner f : lattice.all()) {
            int bx = f.blockPos().getX() * N, by = f.blockPos().getY() * N, bz = f.blockPos().getZ() * N;
            for (int i = 0; i < f.c().length; i++) {
                if (f.c()[i] != id) continue;
                Pos p = new Pos(bx + i % N, by + (i / N) % N, bz + i / (N * N));
                assertTrue(out.add(p), "two voxels occupy " + p);
            }
        }
        return out;
    }

    private static List<Integer> components(Set<Pos> voxels) {
        Set<Pos> unseen = new HashSet<>(voxels);
        List<Integer> sizes = new ArrayList<>();
        while (!unseen.isEmpty()) {
            Pos start = unseen.iterator().next();
            ArrayDeque<Pos> queue = new ArrayDeque<>(List.of(start));
            unseen.remove(start);
            int size = 0;
            while (!queue.isEmpty()) {
                Pos p = queue.poll();
                size++;
                for (Pos n : p.neighbours()) if (unseen.remove(n)) queue.add(n);
            }
            sizes.add(size);
        }
        sizes.sort(Comparator.reverseOrder());
        return sizes;
    }

    private static int emptyRows(Set<Pos> voxels) {
        Set<Integer> ys = new HashSet<>();
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (Pos p : voxels) { ys.add(p.y()); min = Math.min(min, p.y()); max = Math.max(max, p.y()); }
        int gaps = 0;
        for (int y = min; y <= max; y++) if (!ys.contains(y)) gaps++;
        return gaps;
    }

    /** Conservation, one connected body, no empty rows and no gaps inside any (x,z) column. */
    private static void assertIntact(InMemoryFieldOwner.Lattice lattice, int id, int count, String label) {
        Set<Pos> vox = voxels(lattice, id);
        assertEquals(count, vox.size(), label + ": voxel count");
        assertEquals(List.of(count), components(vox), label + ": fragmented");
        assertEquals(0, emptyRows(vox), label + ": empty horizontal rows");
        Map<String, List<Integer>> columns = new TreeMap<>();
        for (Pos p : vox) columns.computeIfAbsent(p.x() + "," + p.z(), k -> new ArrayList<>()).add(p.y());
        for (Map.Entry<String, List<Integer>> e : columns.entrySet()) {
            List<Integer> ys = e.getValue();
            Collections.sort(ys);
            int span = ys.get(ys.size() - 1) - ys.get(0) + 1;
            assertEquals(span, ys.size(), label + ": column " + e.getKey() + " has gaps");
        }
    }

    private static List<InMemoryFieldOwner> sortedFields(InMemoryFieldOwner.Lattice lattice) {
        List<InMemoryFieldOwner> fields = new ArrayList<>(lattice.all());
        fields.sort(Comparator.comparingInt((InMemoryFieldOwner f) -> f.blockPos().getX())
                .thenComparingInt(f -> f.blockPos().getY())
                .thenComparingInt(f -> f.blockPos().getZ()));
        return fields;
    }

    /** Empty fields below keep groupRunBelow scanning instead of stopping at the first air cell. */
    private static void reserveBelow(InMemoryFieldOwner.Lattice lattice, int fromBlockY, int toBlockY) {
        for (int by = fromBlockY; by >= toBlockY; by--) lattice.fieldAtBlock(0, by, 0);
    }

    /** One cadence-governed tick over every field: due fields repay debt, others accrue it. */
    private static void cadenceTick(List<InMemoryFieldOwner> fields, int tick, int cadence,
                                    InMemoryFieldOwner.DeterministicRandomSource rnd) {
        for (InMemoryFieldOwner f : fields) {
            if (tick % cadence == 0) {
                f.sim().fallScale = Math.min(4, f.deferredTicks + 1);
                f.deferredTicks = 0;
                f.sim().setMoveStamp((byte) tick);
                f.sim().setMoveEpoch(tick);
                f.sim().stepMotion(rnd);
                f.sim().fallScale = 1;
            } else {
                f.deferredTicks++;
            }
        }
    }

    // ------------------------------------------------------------ cadence equivalence

    /**
     * One 4x4x8 blob run every 1st, 2nd and 4th step with the production debt rule
     * (fallScale = min(4, owed + 1)) must cover the same distance over time, with no
     * voxel lost and no gaps opened.
     */
    @Test
    void cadenceDistanceMatchesForEveryFirstSecondAndFourthStep() {
        withSlowFall(() -> {
            int[] cadences = {1, 2, 4};
            int ticks = 8;
            int[] finalMinY = new int[cadences.length];
            for (int ci = 0; ci < cadences.length; ci++) {
                int cadence = cadences[ci];
                var lattice = new InMemoryFieldOwner.Lattice(N);
                box(lattice, Voxels.SAND_ELEMENT, 6, 9, 40, 47, 6, 9);
                resetFallRoll();
                var rnd = new InMemoryFieldOwner.DeterministicRandomSource(SEED);
                List<InMemoryFieldOwner> fields = sortedFields(lattice);
                for (int tick = 1; tick <= ticks; tick++) cadenceTick(fields, tick, cadence, rnd);
                assertIntact(lattice, Voxels.SAND_ELEMENT, 128, "cadence " + cadence);
                finalMinY[ci] = voxels(lattice, Voxels.SAND_ELEMENT).stream()
                        .mapToInt(Pos::y).min().orElseThrow();
            }
            assertEquals(finalMinY[0], finalMinY[1], "running every 2nd step lost fall distance");
            assertEquals(finalMinY[0], finalMinY[2], "running every 4th step lost fall distance");
        });
    }

    // ------------------------------------------------------------ passMoved width

    /**
     * columnBudget must pass through a fall distance beyond the old 127-cell byte
     * clamp. A clamped read would pin the column above to 127 while the lower part
     * moved on, tearing the body; the storage is wide enough for any real distance.
     */
    @Test
    void columnBudgetReadsFullPassDistanceBeyondByteRange() throws Exception {
        var lattice = new InMemoryFieldOwner.Lattice(N);
        InMemoryFieldOwner lower = lattice.fieldAtBlock(0, 0, 0);
        InMemoryFieldOwner upper = lattice.fieldAtBlock(0, 1, 0);
        int id = Voxels.SAND_ELEMENT;
        lower.setCell(lower.idx(8, 15, 8), id);
        upper.setCell(upper.idx(8, 0, 8), id);
        lower.sim().setMoveEpoch(7);
        upper.sim().setMoveEpoch(7);
        int lowerIndex = lower.idx(8, 15, 8);
        Field passMoved = VoxelSim.class.getDeclaredField("passMoved");
        passMoved.setAccessible(true);
        short[] moved = (short[]) passMoved.get(lower.sim());
        moved[lowerIndex] = 200;
        Method columnBudget = VoxelSim.class.getDeclaredMethod(
                "columnBudget", int.class, int.class, int.class, int.class);
        columnBudget.setAccessible(true);
        int budget = (int) columnBudget.invoke(upper.sim(), 8, 0, 8, id);
        assertEquals(200, budget, "columnBudget truncated the lower field's pass distance");
    }

    // ------------------------------------------------------------ floors

    /** Boosted runs must land on a floor in a lower field, never pass through it. */
    @Test
    void boostedFallNeverPassesThroughFloor() {
        var lattice = new InMemoryFieldOwner.Lattice(N);
        // Empty field between the blob and the floor field, so the group run can resolve
        // the whole drop instead of stopping at the first unscanned air cell.
        lattice.fieldAtBlock(0, 1, 0);
        InMemoryFieldOwner floor = lattice.fieldAtBlock(0, 0, 0);
        for (int x = 0; x < N; x++)
            for (int z = 0; z < N; z++)
                floor.setCell(floor.idx(x, 0, z), Voxels.IRON);
        box(lattice, Voxels.SAND_ELEMENT, 6, 9, 40, 47, 6, 9);
        resetFallRoll();
        var rnd = new InMemoryFieldOwner.DeterministicRandomSource(SEED);
        List<InMemoryFieldOwner> fields = sortedFields(lattice);
        for (int tick = 1; tick <= 12; tick++) cadenceTick(fields, tick, 4, rnd);
        Set<Pos> sand = voxels(lattice, Voxels.SAND_ELEMENT);
        assertEquals(128, sand.size(), "sand lost");
        assertTrue(sand.stream().allMatch(p -> p.y() >= 1), "sand passed through the floor: " + sand);
        assertIntact(lattice, Voxels.SAND_ELEMENT, 128, "boosted floor landing");
    }

    // ------------------------------------------------------------ linked steps

    /**
     * A field stepped as a linked neighbour uses the caller's fallScale, has its own
     * retained debt cleared (not repaid twice) and gets its previous scale restored.
     */
    @Test
    void linkedStepInheritsCallerFallScaleAndClearsDebt() {
        withSlowFall(() -> {
            var lattice = new InMemoryFieldOwner.Lattice(N);
            InMemoryFieldOwner lower = lattice.fieldAtBlock(0, 0, 0);
            InMemoryFieldOwner upper = lattice.fieldAtBlock(0, 1, 0);
            reserveBelow(lattice, -1, -8);
            box(lattice, Voxels.SAND_ELEMENT, 6, 9, 14, 17, 6, 9); // spans the y=16 boundary
            lower.deferredTicks = 5;
            upper.sim().fallScale = 4;
            resetFallRoll();
            var rnd = new InMemoryFieldOwner.DeterministicRandomSource(SEED);
            upper.sim().setMoveStamp((byte) 1);
            upper.sim().setMoveEpoch(1);
            upper.sim().stepMotion(rnd);
            upper.sim().fallScale = 1;

            assertEquals(0, lower.deferredTicks, "linked field debt was not cleared");
            assertEquals(1, lower.sim().fallScale, "linked field fallScale was not restored");
            assertIntact(lattice, Voxels.SAND_ELEMENT, 64, "linked step");
        });
    }

    // ------------------------------------------------------------ gravity only

    /** fallScale accelerates gravity only: identical gas drift at 1x and 4x. */
    @Test
    void fallScaleDoesNotAccelerateGasFlow() {
        assertArrayEquals(gasPass(1), gasPass(4), "fallScale changed gas flow");
    }

    private static short[] gasPass(int fallScale) {
        var lattice = new InMemoryFieldOwner.Lattice(N);
        InMemoryFieldOwner home = lattice.fieldAtBlock(0, 0, 0);
        home.setCell(home.idx(8, 8, 8), Voxels.SMOKE);
        resetFallRoll();
        home.sim().fallScale = fallScale;
        home.sim().setMoveStamp((byte) 1);
        home.sim().setMoveEpoch(1);
        home.sim().stepMotion(new InMemoryFieldOwner.DeterministicRandomSource(SEED));
        home.sim().fallScale = 1;
        return home.c().clone();
    }
}
