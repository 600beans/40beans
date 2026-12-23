package com.powdercraft.block;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * In-memory {@link FieldOwner} for tests: the same cell storage and the same
 * {@code setCell} occupancy bookkeeping as production, but neighbour fields come from a
 * {@link Lattice} of in-memory owners instead of a Minecraft {@link Level}.
 */
final class InMemoryFieldOwner implements FieldOwner {

    /** A 3D lattice of fields addressed by block offset; absent slots are empty space. */
    static final class Lattice {
        private record Key(int x, int y, int z) {}

        private final int n;
        private final Map<Key, InMemoryFieldOwner> fields = new HashMap<>();

        Lattice(int n) { this.n = n; }

        InMemoryFieldOwner existing(int bx, int by, int bz) {
            return fields.get(new Key(bx, by, bz));
        }

        /** The field at a block offset, creating it (empty) when absent. */
        InMemoryFieldOwner fieldAtBlock(int bx, int by, int bz) {
            return fields.computeIfAbsent(new Key(bx, by, bz),
                    k -> new InMemoryFieldOwner(this, bx, by, bz, n));
        }

        Collection<InMemoryFieldOwner> all() { return fields.values(); }
    }

    /** Deterministic {@link RandomSource}: a plain seeded {@link Random}. */
    static final class DeterministicRandomSource implements RandomSource {
        private final Random random;

        DeterministicRandomSource(long seed) { this.random = new Random(seed); }

        @Override public int nextInt() { return random.nextInt(); }
        @Override public int nextInt(int bound) { return random.nextInt(bound); }
        @Override public long nextLong() { return random.nextLong(); }
        @Override public boolean nextBoolean() { return random.nextBoolean(); }
        @Override public float nextFloat() { return random.nextFloat(); }
        @Override public double nextDouble() { return random.nextDouble(); }
        @Override public void setSeed(long seed) { random.setSeed(seed); }
        @Override public RandomSource fork() { return new DeterministicRandomSource(random.nextLong()); }
        @Override public net.minecraft.world.level.levelgen.PositionalRandomFactory forkPositional() {
            // Worldgen-only factory; the sim never forks positionally. A type-based proxy
            // avoids depending on its exact method names while returning this source.
            return (net.minecraft.world.level.levelgen.PositionalRandomFactory)
                    java.lang.reflect.Proxy.newProxyInstance(
                            DeterministicRandomSource.class.getClassLoader(),
                            new Class<?>[]{net.minecraft.world.level.levelgen.PositionalRandomFactory.class},
                            (proxy, method, args) -> {
                                if (method.getReturnType() == void.class) {
                                    ((StringBuilder) args[0]).append("deterministic");
                                    return null;
                                }
                                return this;
                            });
        }
        @Override public double nextGaussian() { return random.nextGaussian(); }
    }

    private final Lattice lattice;
    private final int bx, by, bz;
    private final int n;

    private final short[] c;
    private final long[] occupancy;
    private final long[] gasOcc;
    private final float[] t;
    private final byte[] moved;
    private final byte[] life;
    private final byte[] exposure;
    private final byte[] drops;
    private final float[] press;
    private final byte[] src;
    private final byte[] rainbow;
    private final int[] tint;
    private final short[] anchor;
    private final float[] vx;
    private final float[] vy;
    private final float[] vz;
    private final float[] fallVel;
    private final float[] fallFrac;
    private final byte[] heading;
    private final byte[] cameFrom;
    private final byte[] dispFlag;
    private final byte[] portalCd;
    private final byte[] wet;
    private final byte[] charge;
    private final float[][] air;
    private final long[] faceLoose = new long[24];

    private int gravCount;
    private int gravitonCount;
    private int colorVersion;
    private int srcVersion;
    int shapeVersion;

    private final VoxelSim sim;

    InMemoryFieldOwner(Lattice lattice, int bx, int by, int bz, int n) {
        this.lattice = lattice;
        this.bx = bx;
        this.by = by;
        this.bz = bz;
        this.n = n;
        int s = n * n * n;
        this.c = new short[s];
        this.occupancy = new long[(s + 63) >> 6];
        this.gasOcc = new long[(s + 63) >> 6];
        this.t = new float[s];
        this.moved = new byte[s];
        this.life = new byte[s];
        this.exposure = new byte[s];
        this.drops = new byte[s];
        this.press = new float[s];
        this.src = new byte[s];
        this.rainbow = new byte[s];
        this.tint = new int[s];
        this.anchor = new short[s];
        this.vx = new float[s];
        this.vy = new float[s];
        this.vz = new float[s];
        this.fallVel = new float[s];
        this.fallFrac = new float[s];
        this.heading = new byte[s];
        this.cameFrom = new byte[s];
        this.dispFlag = new byte[s];
        this.portalCd = new byte[s];
        this.wet = new byte[s];
        this.charge = new byte[s];
        int an = Math.max(1, n / 4);
        this.air = new float[6][an * an * an];
        java.util.Arrays.fill(this.t, 22.0F);
        this.sim = new VoxelSim(this, n);
    }

    /** Same mutator contract (and occupancy/gas/count bookkeeping) as VoxelBlockEntity.setCell. */
    @Override
    public void setCell(int i, int id) {
        int old = c[i];
        if (old == id) return;
        c[i] = (short) id;
        if ((old == 0) != (id == 0)) {
            if (id == 0) occupancy[i >> 6] &= ~(1L << (i & 63));
            else occupancy[i >> 6] |= 1L << (i & 63);
        }
        if (id != 0 && Voxels.kind(id) == Voxels.K.GAS) gasOcc[i >> 6] |= 1L << (i & 63);
        else gasOcc[i >> 6] &= ~(1L << (i & 63));
        if (VoxelSim.isGravSource(id)) gravCount++;
        if (VoxelSim.isGravSource(old)) gravCount--;
        if (id == Voxels.GRAVITON) gravitonCount++;
        if (old == Voxels.GRAVITON) gravitonCount--;
    }

    @Override public short[] c() { return c; }
    @Override public long[] occupancy() { return occupancy; }
    @Override public long[] gasOcc() { return gasOcc; }
    @Override public float[] t() { return t; }
    @Override public byte[] moved() { return moved; }
    @Override public byte[] life() { return life; }
    @Override public byte[] exposure() { return exposure; }
    @Override public byte[] drops() { return drops; }
    @Override public float[] press() { return press; }
    @Override public byte[] src() { return src; }
    @Override public byte[] rainbow() { return rainbow; }
    @Override public int[] tint() { return tint; }
    @Override public short[] anchor() { return anchor; }
    @Override public float[] vx() { return vx; }
    @Override public float[] vy() { return vy; }
    @Override public float[] vz() { return vz; }
    @Override public float[] fallVel() { return fallVel; }
    @Override public float[] fallFrac() { return fallFrac; }
    @Override public byte[] heading() { return heading; }
    @Override public byte[] cameFrom() { return cameFrom; }
    @Override public byte[] dispFlag() { return dispFlag; }
    @Override public byte[] portalCd() { return portalCd; }
    @Override public byte[] wet() { return wet; }
    @Override public byte[] charge() { return charge; }
    @Override public float[][] air() { return air; }
    @Override public long[] faceLoose() { return faceLoose; }
    @Override public int gravCount() { return gravCount; }
    @Override public int gravitonCount() { return gravitonCount; }
    @Override public int colorVersion() { return colorVersion; }
    @Override public int srcVersion() { return srcVersion; }
    @Override public void bumpColorVersion() { colorVersion++; }
    @Override public void bumpSrcVersion() { srcVersion++; }
    @Override public int occupiedCount() {
        int count = 0;
        for (short id : c) if (id != 0) count++;
        return count;
    }
    @Override public VoxelSim sim() { return sim; }
    @Override public int simN() { return n; }
    @Override public int idx(int x, int y, int z) { return x + n * (y + n * z); }

    @Override public void touch() { shapeVersion++; colorVersion++; }
    @Override public void markChanged() { /* no level to notify */ }
    @Override public void wakeFromNeighbour() { /* in-memory fields are always awake */ }
    /** Retained deferral debt; tests set it directly and stepLinked must clear it. */
    int deferredTicks;
    @Override public void clearDeferredTicks() { deferredTicks = 0; }

    @Override public boolean sealed() { return false; }

    @Override public Level level() { return null; }
    @Override public BlockPos blockPos() { return new BlockPos(bx, by, bz); }

    @Override
    public Vec3 voxelCenter(int x, int y, int z) {
        return new Vec3(
                bx + 0.5D + ((x + 0.5D) / n - 0.5D),
                by + 0.5D + ((y + 0.5D) / n - 0.5D),
                bz + 0.5D + ((z + 0.5D) / n - 0.5D));
    }

    @Override
    public int neighbourState(int cx, int cy, int cz) {
        return lattice.existing(bx + cx, by + cy, bz + cz) != null ? 3 : 1;
    }

    @Override
    public FieldOwner neighbourField(int cx, int cy, int cz) {
        return lattice.existing(bx + cx, by + cy, bz + cz);
    }

    @Override
    public FieldOwner ensureNeighbourField(int cx, int cy, int cz) {
        return lattice.fieldAtBlock(bx + cx, by + cy, bz + cz);
    }
}
