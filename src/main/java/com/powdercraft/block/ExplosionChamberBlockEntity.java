package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import com.powdercraft.client.PowdercraftFonts;
import com.powdercraft.compat.SteamLoop;
import com.powdercraft.registry.ModBlockEntities;
import com.powdercraft.screen.ExplosionChamberMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/** A chamber that survives a fixed number of contained blasts, feeding pressure into the steam loop. */
public class ExplosionChamberBlockEntity extends VoxelBlockEntity implements MenuProvider {
    private int blasts;
    private boolean redstoneArmed;
    /** [0] blasts survived, [1] blast limit, [2] damaged flag. Client menu reads only this data. */
    public final SimpleContainerData data = new SimpleContainerData(3);
    /** Two furnace-like charge slots; each holds one explosive element item and is consumed on detonation. */
    private final SimpleContainer inventory = new SimpleContainer(2) {
        @Override
        public void setChanged() {
            ExplosionChamberBlockEntity.this.setChanged();
        }
    };

    public ExplosionChamberBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.EXPLOSION_CHAMBER.get(), pos, state);
        syncData();
    }

    @Override
    public boolean sealed() {
        return true;
    }

    /** An explosion chamber is a sealed experiment; do not evaporate the charge inside it. */
    @Override
    protected boolean agesParticles() {
        return false;
    }

    public Container inventory() {
        return inventory;
    }

    /** Voxel id of an explosive charge item, or -1 when the stack is not a valid charge. */
    public static int chargeId(ItemStack stack) {
        if (stack.isEmpty()) return -1;
        var key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (key == null || !key.getNamespace().equals("powdercraft")) return -1;
        int id = Voxels.idByName(key.getPath());
        return isExplosive(id) ? id : -1;
    }

    private static boolean isExplosive(int id) {
        return id == Voxels.NITR || id == Voxels.C4 || id == Voxels.GUN || Voxels.radioactive(id);
    }

    private static long chargeEnergy(int id) {
        return id == Voxels.C4 ? PowderConfig.BLAST_C4_ENERGY.get()
                : id == Voxels.GUN ? PowderConfig.BLAST_GUN_ENERGY.get()
                : PowderConfig.BLAST_NITR_ENERGY.get();
    }

    private static double chargePressure(int id) {
        return id == Voxels.C4 ? PowderConfig.BLAST_C4_PRESSURE.get()
                : id == Voxels.GUN ? PowderConfig.BLAST_GUN_PRESSURE.get()
                : PowderConfig.BLAST_NITR_PRESSURE.get();
    }

    private static Boom.Kind chargeKind(int id) {
        return Voxels.radioactive(id) ? VoxelSim.radBlastKind(id)
                : id == Voxels.GUN ? Boom.Kind.GUNPOWDER : Boom.Kind.CHEMICAL;
    }

    private void syncData() {
        data.set(0, blasts);
        data.set(1, Math.max(1, PowderConfig.CHAMBER_BLAST_LIMIT.get()));
        data.set(2, getBlockState().getValue(ExplosionChamberBlock.DAMAGED) ? 1 : 0);
    }

    @Override
    protected void afterStep(Level level, BlockPos pos, BlockState state) {
        // Ignition is checked only while the voxel step already runs, and only every few steps, so
        // there is no separate per-tick scan. Redstone ignition is fully event-driven below.
        if (age % 8 == 0 && !state.getValue(ExplosionChamberBlock.DAMAGED)) checkSpark(level, pos, state);
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, ExplosionChamberBlockEntity be) {
        if (!com.powdercraft.SimChunks.awake(level, pos)) return;
        be.tickSim(level, pos, state);
        be.syncData();
    }

    /** Called from neighborChanged when the redstone signal changes. */
    public void onRedstone(Level level, BlockPos pos, boolean powered) {
        if (!powered) {
            redstoneArmed = false;
            return;
        }
        if (redstoneArmed || level.isClientSide) return;
        redstoneArmed = true;
        detonate(level, pos, level.getBlockState(pos));
    }

    private void checkSpark(Level level, BlockPos pos, BlockState state) {
        boolean explosive = false;
        for (int id : c) {
            int v = id;
            if (v == Voxels.NITR || v == Voxels.C4 || v == Voxels.GUN || Voxels.radioactive(v)) {
                explosive = true;
                break;
            }
        }
        if (!explosive) {
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                if (chargeId(inventory.getItem(slot)) > 0) { explosive = true; break; }
            }
        }
        if (!explosive || !hasAdjacentSpark()) return;
        detonate(level, pos, state);
    }

    private boolean hasAdjacentSpark() {
        for (int i = 0; i < c.length; i++) {
            int id = c[i];
            if (!isSpark(id)) continue;
            int x = i & 15, y = (i >> 4) & 15, z = i >> 8;
            for (int d = 0; d < 6; d++) {
                int nx = x + VoxelSim.DX[d], ny = y + VoxelSim.DY[d], nz = z + VoxelSim.DZ[d];
                if (((nx | ny | nz) & ~15) != 0) continue;
                int near = c[VoxelSim.idx(nx, ny, nz)];
                if (near == Voxels.NITR || near == Voxels.C4 || near == Voxels.GUN
                        || Voxels.radioactive(near)) return true;
            }
        }
        return false;
    }

    private static boolean isSpark(int id) {
        return id == Voxels.FLAME || id == Voxels.LAVA_ELEMENT || id == Voxels.PLASMA
                || id == Voxels.ELECTRON || id == Voxels.NEUTRON || id == Voxels.SPRK || id == Voxels.FUSE;
    }

    /** Contained blast: no world damage, no entity knockback, no turbine/condenser/evaporator damage. */
    private void detonate(Level level, BlockPos pos, BlockState state) {
        if (level.isClientSide || state.getValue(ExplosionChamberBlock.DAMAGED)) return;
        int nitr = count(Voxels.NITR), c4 = count(Voxels.C4), gun = count(Voxels.GUN);
        int radId = firstRadioactive();
        boolean hadVoxelFuel = radId >= 0 || nitr + c4 + gun > 0;
        long energy = 0L;
        double pressure = 0.0D;
        Boom.Kind kind = Boom.Kind.CHEMICAL;

        if (radId >= 0) {
            energy = PowderConfig.BLAST_NITR_ENERGY.get();
            pressure = PowderConfig.BLAST_NITR_PRESSURE.get();
            kind = VoxelSim.radBlastKind(radId);
            clear(radId);
        } else if (nitr > 0) {
            energy = PowderConfig.BLAST_NITR_ENERGY.get();
            pressure = PowderConfig.BLAST_NITR_PRESSURE.get();
            clear(Voxels.NITR);
        } else if (c4 > 0) {
            energy = PowderConfig.BLAST_C4_ENERGY.get();
            pressure = PowderConfig.BLAST_C4_PRESSURE.get();
            clear(Voxels.C4);
        } else if (gun > 0) {
            energy = PowderConfig.BLAST_GUN_ENERGY.get();
            pressure = PowderConfig.BLAST_GUN_PRESSURE.get();
            clear(Voxels.GUN);
        }

        // The two furnace-like slots are real charge inputs. Each contributes half a charge so a
        // fully loaded chamber is strong but still bounded by the same survival-energy economy.
        boolean hadCharge = false;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            int id = chargeId(stack);
            if (id < 0) continue;
            stack.split(1);
            inventory.setChanged();
            hadCharge = true;
            energy += chargeEnergy(id) / 2;
            pressure += chargePressure(id) / 2;
            if (!hadVoxelFuel) kind = chargeKind(id);
        }
        if (!hadVoxelFuel && !hadCharge) return;
        if (energy <= 0L && pressure <= 0.0D) return;

        SteamLoop.blast((ServerLevel) level, pos, energy, pressure);
        if (level instanceof ServerLevel sl) {
            Boom.later(sl, pos, Math.min(3.0F, 0.8F + (float) (pressure / 40.0D)), kind,
                    kind.nuclearLike ? 400.0F : 300.0F);
        }
        blasts++;
        level.playSound(null, pos, SoundEvents.GENERIC_EXPLODE, SoundSource.BLOCKS, 0.35F, 1.3F);
        if (level instanceof ServerLevel server) {
            for (ServerPlayer player : server.getPlayers(p -> p.distanceToSqr(pos.getX(), pos.getY(), pos.getZ()) < 64 * 64)) {
                player.displayClientMessage(PowdercraftFonts.text("Contained blast: " + Math.round(pressure)
                        + " pressure -> steam, " + energy + " FE potential"), true);
            }
        }
        if (blasts >= Math.max(1, PowderConfig.CHAMBER_BLAST_LIMIT.get())) {
            level.setBlock(pos, state.setValue(ExplosionChamberBlock.DAMAGED, true), 3);
        }
        dirty = true;
        syncData();
        setChanged();
        level.sendBlockUpdated(pos, state, state, 3);
    }

    private int firstRadioactive() {
        int[] fuels = { Voxels.URANIUM, Voxels.PLUTONIUM, Voxels.POLONIUM, Voxels.THORIUM };
        for (int id : fuels) if (count(id) > 0) return id;
        return -1;
    }

    private int count(int id) {
        int n = 0;
        for (int v : c) if (v == id) n++;
        return n;
    }

    private void clear(int id) {
        for (int i = 0; i < c.length; i++) {
            if ((c[i]) != id) continue;
            setCell(i, 0);
            t[i] = 22.0F;
            life[i] = 0;
            press[i] = 0.0F;
            tint[i] = 0;
        }
        touch();
    }

    /** Crouch + empty hand empties the voxel field. */
    public void clear() {
        clearCells();
        java.util.Arrays.fill(life, (byte) 0);
        java.util.Arrays.fill(press, 0.0F);
        java.util.Arrays.fill(tint, 0);
        touch();
        setChanged();
    }

    /** Repairs the chamber with an iron or Mekanism steel ingot. */
    public void repair(Level level, BlockPos pos, ItemStack held) {
        if (!getBlockState().getValue(ExplosionChamberBlock.DAMAGED)) return;
        int per = Math.max(1, PowderConfig.CHAMBER_REPAIR_PER_INGOT.get());
        blasts = Math.max(0, blasts - per);
        held.shrink(1);
        level.setBlock(pos, getBlockState().setValue(ExplosionChamberBlock.DAMAGED, false)
                .setValue(BlockStateProperties.POWERED, level.hasNeighborSignal(pos)), 3);
        dirty = true;
        syncData();
        setChanged();
    }

    @Override
    public Component getDisplayName() {
        return PowdercraftFonts.translate("screen.powdercraft.explosion_chamber");
    }

    @Override
    public AbstractContainerMenu createMenu(int id, Inventory inv, Player player) {
        return new ExplosionChamberMenu(id, inv, getBlockPos());
    }

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        tag.putInt("blasts", blasts);
        tag.putBoolean("redstoneArmed", redstoneArmed);
        ListTag items = inventory.createTag();
        if (items != null) tag.put("Items", items);
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        blasts = tag.getInt("blasts");
        redstoneArmed = tag.getBoolean("redstoneArmed");
        if (tag.contains("Items", 10)) inventory.fromTag(tag.getList("Items", 10));
        syncData();
    }
}
