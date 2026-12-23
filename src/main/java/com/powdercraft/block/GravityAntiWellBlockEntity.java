package com.powdercraft.block;

import com.powdercraft.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * The Gravity Anti Well is a sealed 3x3x3 containment volume that sits on top of its purple anchor
 * block. It is a normal physics box, not a zero-gravity case: sprayed elements fall, flow, drift,
 * settle, heat up and react exactly as they do in loose dust. A one-voxel invisible shell keeps
 * everything inside, so the well acts like a glass terrarium for the powder simulation.
 *
 * <p>The field uses the same resolution as loose dust: 16 voxels per block on every axis. The math
 * is therefore uniform - a 3-block field is simply {@code 16 * SCALE = 48} cells wide, and every
 * cell is exactly 1/16 block. No stretching, no oversized pixels, no special physics.</p>
 */
public class GravityAntiWellBlockEntity extends VoxelBlockEntity {
    /** World blocks spanned by the field on each axis. */
    public static final int SCALE = 3;
    /** Voxels per block, matching loose dust. */
    public static final int VOXELS_PER_BLOCK = 16;
    /** Field resolution: 48^3 cells, each one exactly 1/16 block. */
    public static final int FIELD_N = VOXELS_PER_BLOCK * SCALE;

    /** Outer shell of the forcefield (inclusive). */
    private static final int WALL_MIN = 0;
    private static final int WALL_MAX = FIELD_N - 1;
    /** Cell range available to players (inside the forcefield). */
    private static final int I_MIN = 1;
    private static final int I_MAX = FIELD_N - 2;

    public GravityAntiWellBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.GRAVITY_ANTI_WELL.get(), pos, state, FIELD_N);
    }

    @Override public int simN() { return FIELD_N; }
    @Override public int simSize() { return FIELD_N * FIELD_N * FIELD_N; }
    @Override public int idx(int x, int y, int z) { return x + FIELD_N * (y + FIELD_N * z); }
    @Override public int voxelScale() { return SCALE; }
    @Override public int voxelScaleX() { return SCALE; }
    @Override public int voxelScaleY() { return SCALE; }
    @Override public int voxelScaleZ() { return SCALE; }
    @Override public boolean renderOffScreen() { return true; }
    /** Render as normal voxels - same look and size as loose dust. */
    @Override public boolean stableRender() { return false; }
    @Override public boolean sealed() { return true; }

    /** The fishbowl sits above the anchor block, so the block is the bottom centre of the 3x3x3. */
    @Override public double renderOffsetY() { return SCALE * 0.5D + 0.5D; }

    @Override
    public net.minecraft.world.phys.AABB renderAabb() {
        BlockPos p = getBlockPos();
        double cx = p.getX() + 0.5D;
        double cy = p.getY() + 0.5D + renderOffsetY();
        double cz = p.getZ() + 0.5D;
        double h = SCALE * 0.5D;
        return new net.minecraft.world.phys.AABB(cx - h, cy - h, cz - h, cx + h, cy + h, cz + h);
    }

    /** Wall cells never change once built, so revalidating all 4096 cells every tick is wasted work. */
    private boolean structureReady;
    private int structureAge;

    public static void serverTick(Level level, BlockPos pos, BlockState state, GravityAntiWellBlockEntity be) {
        if (!com.powdercraft.SimChunks.awake(level, pos)) return;
        be.maybeEnsureStructure();
        be.tickSim(level, pos, state);
        be.maybeEnsureStructure();
    }

    @Override
    protected void afterStep(Level level, BlockPos pos, BlockState state) {
        maybeEnsureStructure();
    }

    private void maybeEnsureStructure() {
        if (structureReady && (structureAge++ % 100) != 0) return;
        ensureStructure();
    }

    private void ensureStructure() {
        structureReady = true;
        int wall = Voxels.INVISIBLE;
        boolean changed = false;
        for (int y = WALL_MIN; y <= WALL_MAX; y++) {
            for (int z = WALL_MIN; z <= WALL_MAX; z++) {
                for (int x = WALL_MIN; x <= WALL_MAX; x++) {
                    boolean wallCell = x == WALL_MIN || x == WALL_MAX
                            || y == WALL_MAX
                            || z == WALL_MIN || z == WALL_MAX;
                    boolean floorCell = y == WALL_MIN;
                    // Solid 3x3x1 bottom: fill entire bottom layer so contents cannot leak through.
                    if (floorCell) {
                        int at = idx(x, y, z);
                        if ((c[at]) != wall) {
                            setCell(at, wall); t[at] = Voxels.baseTemp(wall);
                            life[at] = 0; exposure[at] = 0; drops[at] = 0; press[at] = 0.0F;
                            src[at] = 0; rainbow[at] = 0; tint[at] = 0; anchor[at] = 0;
                            vx[at] = 0.0F; vy[at] = 0.0F; vz[at] = 0.0F;
                            changed = true;
                        }
                        continue;
                    }
                    if (!wallCell) continue;
                    int at = idx(x, y, z);
                    if ((c[at]) != wall) {
                        setCell(at, wall);
                        t[at] = Voxels.baseTemp(wall);
                        life[at] = 0; exposure[at] = 0; drops[at] = 0; press[at] = 0.0F;
                        src[at] = 0; rainbow[at] = 0; tint[at] = 0; anchor[at] = 0;
                        vx[at] = 0.0F; vy[at] = 0.0F; vz[at] = 0.0F;
                        changed = true;
                    }
                }
            }
        }
        if (changed) {
            touch();
            setChanged();
        }
        if (level != null && !level.isClientSide) {
            GravityAntiWellBlock.ensureFloor(level, worldPosition);
        }
    }

    @Override public boolean isProtectedCell(int x, int y, int z) { return isProtected(x, y, z); }

    public boolean isProtected(int x, int y, int z) {
        // Walls and solid 3x3x1 bottom floor are protected.
        return x <= WALL_MIN || x >= WALL_MAX || y <= WALL_MIN || y >= WALL_MAX
                || z <= WALL_MIN || z >= WALL_MAX;
    }

    /**
     * Where the player is pointing inside the bowl. The anchor block is only one block tall, so a
     * normal block ray aimed at the fishbowl only ever hits the base. Clip the eye ray against the
     * 3x3x3 render box instead and take the first cell just inside the surface.
     */
    public int[] aimCell(ServerPlayer player) {
        if (player == null) return null;
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Vec3 end = eye.add(look.scale(8.0D));
        java.util.Optional<Vec3> clip = renderAabb().inflate(0.02D).clip(eye, end);
        if (clip.isEmpty()) return null;
        // Step just past the one-voxel invisible wall, in whichever direction points inward.
        double inward = renderAabb().contains(eye) ? -0.24D : 0.24D;
        Vec3 point = clip.get().add(look.scale(inward));
        double[] field = fieldCoords(point);
        return new int[]{
                clampI((int) Math.floor(field[0]), I_MIN, I_MAX),
                clampI((int) Math.floor(field[1]), I_MIN, I_MAX),
                clampI((int) Math.floor(field[2]), I_MIN, I_MAX)
        };
    }

    public int brush(ServerPlayer player, BlockHitResult hit, int bit, int radius, float density,
                     RandomSource r, int max) {
        if (bit < 0) return 0;
        int[] cell = aimCell(player);
        if (cell == null) cell = targetCell(hit);
        int cx = cell[0], cy = cell[1], cz = cell[2];
        int r2 = Math.max(0, radius);
        int cap = max <= 0 ? Integer.MAX_VALUE : max;
        int placed = 0;
        for (int dy = -r2; dy <= r2; dy++) {
            for (int dz = -r2; dz <= r2; dz++) {
                for (int dx = -r2; dx <= r2; dx++) {
                    if (dx * dx + dy * dy + dz * dz > r2 * r2) continue;
                    int x = cx + dx, y = cy + dy, z = cz + dz;
                    if (isProtected(x, y, z)) continue;
                    int at = idx(x, y, z);
                    int current = c[at];
                    if (bit == 0) {
                        if (current == 0) continue;
                        setCell(at, 0);
                        t[at] = 22.0F;
                        life[at] = 0;
                        exposure[at] = 0;
                        drops[at] = 0;
                        press[at] = 0.0F;
                        src[at] = 0;
                        rainbow[at] = 0;
                        tint[at] = 0;
                        anchor[at] = 0;
                        vx[at] = 0.0F; vy[at] = 0.0F; vz[at] = 0.0F;
                    } else {
                        if (current != 0) continue;
                        if (density < 1.0F && r != null && r.nextFloat() > density) continue;
                        setCell(at, bit);
                        t[at] = Voxels.baseTemp(bit);
                        life[at] = (byte) Voxels.lifeUnits(bit);
                        exposure[at] = Voxels.isEnergy(bit) ? (byte) 6 : (byte) 0;
                        drops[at] = 0;
                        press[at] = 0.0F;
                        src[at] = 0;
                        rainbow[at] = 0;
                        tint[at] = 0;
                        anchor[at] = 0;
                        vx[at] = 0.0F; vy[at] = 0.0F; vz[at] = 0.0F;
                    }
                    if (++placed >= cap) break;
                }
                if (placed >= cap) break;
            }
            if (placed >= cap) break;
        }
        if (placed > 0) {
            wake();
            touch();
            setChanged();
            if (getLevel() != null) {
                getLevel().sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
            }
        }
        return placed;
    }

    public int brushExact(ServerPlayer player, BlockHitResult hit, int bit, int count, int max) {
        int wanted = Math.max(1, count);
        if (max > 0) wanted = Math.min(wanted, max);
        int radius = (int) Math.ceil(Math.cbrt(wanted * 3.0D / (4.0D * Math.PI)));
        return brush(player, hit, bit, radius, 1.0F, null, wanted);
    }

    /**
     * Removes up to {@code max} cells of one element from inside the well. This is the well's own
     * removal path: its voxels are stretched over three blocks and sit above the anchor, so the
     * world-grid DustWorld helpers cannot address them. Takes from the center outward.
     */
    public int consume(int id, int max) {
        if (id <= 0 || max <= 0) return 0;
        int cx = FIELD_N / 2, cy = FIELD_N / 2, cz = FIELD_N / 2;
        java.util.ArrayList<int[]> matches = new java.util.ArrayList<>();
        for (int i = 0; i < c.length; i++) {
            if ((c[i]) != id) continue;
            int x = i % FIELD_N, y = (i / FIELD_N) % FIELD_N, z = i / (FIELD_N * FIELD_N);
            if (isProtected(x, y, z)) continue;
            int dx = x - cx, dy = y - cy, dz = z - cz;
            matches.add(new int[]{dx * dx + dy * dy + dz * dz, i});
        }
        matches.sort(java.util.Comparator.comparingInt(a -> a[0]));
        int removed = 0;
        for (int m = 0; m < matches.size() && removed < max; m++) {
            int i = matches.get(m)[1];
            if ((c[i]) != id) continue;
            setCell(i, 0);
            t[i] = 22.0F;
            life[i] = 0;
            exposure[i] = 0;
            drops[i] = 0;
            press[i] = 0.0F;
            src[i] = 0;
            rainbow[i] = 0;
            tint[i] = 0;
            anchor[i] = 0;
            vx[i] = 0.0F;
            vy[i] = 0.0F;
            vz[i] = 0.0F;
            removed++;
        }
        if (removed > 0) {
            wake();
            touch();
            setChanged();
            if (getLevel() != null) {
                getLevel().sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
            }
        }
        return removed;
    }

    public void clear() {
        for (int i = 0; i < c.length; i++) {
            setCell(i, 0);
            t[i] = 22.0F;
            life[i] = 0;
            exposure[i] = 0;
            drops[i] = 0;
            press[i] = 0.0F;
            src[i] = 0;
            rainbow[i] = 0;
            tint[i] = 0;
            anchor[i] = 0;
            vx[i] = 0.0F;
            vy[i] = 0.0F;
            vz[i] = 0.0F;
        }
        ensureStructure();
        wake();
        touch();
        setChanged();
        if (getLevel() != null) {
            getLevel().sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    private int[] targetCell(BlockHitResult hit) {
        Vec3 normal = Vec3.atLowerCornerOf(hit.getDirection().getNormal());
        double[] field = fieldCoords(hit.getLocation());
        double fx = clamp(field[0] - normal.x * 0.5D, I_MIN, I_MAX);
        double fy = clamp(field[1] - normal.y * 0.5D, I_MIN, I_MAX);
        double fz = clamp(field[2] - normal.z * 0.5D, I_MIN, I_MAX);
        return new int[]{
                clampI((int) Math.floor(fx), I_MIN, I_MAX),
                clampI((int) Math.floor(fy), I_MIN, I_MAX),
                clampI((int) Math.floor(fz), I_MIN, I_MAX)
        };
    }

    private double[] fieldCoords(Vec3 point) {
        Vec3 centre = Vec3.atCenterOf(worldPosition)
                .add(renderOffsetX(), renderOffsetY(), renderOffsetZ());
        double sx = voxelScaleX(), sy = voxelScaleY(), sz = voxelScaleZ();
        return new double[]{
                (point.x - centre.x + sx * 0.5D) * (simN() / sx),
                (point.y - centre.y + sy * 0.5D) * (simN() / sy),
                (point.z - centre.z + sz * 0.5D) * (simN() / sz)
        };
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int clampI(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /**
     * Sealed fields only need the cell grid, quantised temperatures and version stamps on the
     * client; skipping pressure, tint and velocity keeps the per-sync payload small.
     */
    @Override
    public net.minecraft.nbt.CompoundTag getUpdateTag() {
        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        tag.putByteArray("cells16", packIds(c));
        byte[] tq = new byte[sim.ssize];
        for (int i = 0; i < tq.length; i++) {
            tq[i] = (byte) Math.max(0, Math.min(255, Math.round((t[i] + 50.0F) / 8.0F)));
        }
        tag.putByteArray("tq", tq);
        tag.putInt("shapeVersion", shapeVersion);
        tag.putInt("colorVersion", colorVersion);
        return tag;
    }
}
