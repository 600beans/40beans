package com.powdercraft.block;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * The owner of one voxel field: its cell storage plus the world services the simulation
 * needs from it (neighbouring fields, level, position). Production fields are owned by
 * {@link VoxelBlockEntity}, which implements this interface by pure delegation to its own
 * arrays and block-entity services. Tests substitute an in-memory owner (see
 * {@code src/test}) backed by a neighbouring-field lattice instead of a {@link Level}.
 *
 * <p>Neighbour resolution uses the same slot codes as {@code VoxelSim.look}: 1 = empty
 * space (a field may be created there), 2 = wall, 3 = an existing field.
 */
interface FieldOwner {
    // Cell storage. Accessors return the live arrays, exactly as the public fields did.
    short[] c();
    long[] occupancy();
    long[] gasOcc();
    float[] t();
    byte[] moved();
    byte[] life();
    byte[] exposure();
    byte[] drops();
    float[] press();
    byte[] src();
    byte[] rainbow();
    int[] tint();
    short[] anchor();
    float[] vx();
    float[] vy();
    float[] vz();
    float[] fallVel();
    float[] fallFrac();
    byte[] heading();
    byte[] cameFrom();
    byte[] dispFlag();
    byte[] portalCd();
    byte[] wet();
    byte[] charge();
    float[][] air();
    long[] faceLoose();

    int gravCount();
    int gravitonCount();
    int colorVersion();
    int srcVersion();
    void bumpColorVersion();
    void bumpSrcVersion();
    int occupiedCount();

    VoxelSim sim();
    int simN();
    int idx(int x, int y, int z);

    /** Sole mutator for element ids; keeps the occupancy bitmap exact. */
    void setCell(int i, int id);
    void touch();
    /** BlockEntity.setChanged equivalent (sync bookkeeping). */
    void markChanged();
    /** A neighbouring field changed this field: production wakes it. */
    void wakeFromNeighbour();
    /** Clears retained deferral debt once a linked catch-up step has repaid it. */
    void clearDeferredTicks();

    boolean sealed();
    /** True when a placement/swap into this cell is forbidden (gravity anti-wells). */
    default boolean isProtectedCell(int x, int y, int z) { return false; }

    /** Owning level, or null when there is none (tests). Callers already null-guard. */
    Level level();
    /** World position of this field's block, or null before placement. */
    BlockPos blockPos();
    /** World-space centre of one local voxel. */
    Vec3 voxelCenter(int x, int y, int z);

    /** Slot code (1 empty / 2 wall / 3 field) for a neighbouring block at the given offset. */
    int neighbourState(int cx, int cy, int cz);
    /** The existing field at that offset, or null if there is none. */
    FieldOwner neighbourField(int cx, int cy, int cz);
    /** The field at that offset, creating it when the slot is empty space; null when refused. */
    FieldOwner ensureNeighbourField(int cx, int cy, int cz);
}
