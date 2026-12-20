package com.powdercraft.block;

import com.powdercraft.SimPause;
import com.powdercraft.compat.SteamLoop;
import com.powdercraft.registry.ModBlockEntities;
import com.powdercraft.screen.HeatChamberMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Containers;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.wrapper.InvWrapper;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import net.minecraft.world.SimpleContainer;
import net.minecraftforge.energy.IEnergyStorage;

/**
 * Furnace-like heat chamber: two element slots, no item output. A violent pair burns for the shorter
 * of the two elements' hardcoded burn lengths and becomes FE. The block exposes a normal Forge energy
 * capability so Mekanism universal cables can pull from it, and also pushes into nearby buffers.
 */
public class HeatChamberBlockEntity extends BlockEntity implements MenuProvider {
    public static final int MAX_ENERGY = 1_000_000;

    private final SimpleContainer inventory = new SimpleContainer(2) {
        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            return HeatChamberFuel.idOf(stack) > 0;
        }
    };
    private final IItemHandler itemHandler = new InvWrapper(inventory);
    public final SimpleContainerData data = new SimpleContainerData(4);

    private final IEnergyStorage energyStorage = new IEnergyStorage() {
        @Override public int receiveEnergy(int maxReceive, boolean simulate) {
            int room = Math.min(maxReceive, MAX_ENERGY - (int) Math.min(MAX_ENERGY, energy));
            if (!simulate && room > 0) addEnergy(room);
            return room;
        }

        @Override public int extractEnergy(int maxExtract, boolean simulate) {
            int out = (int) Math.min(maxExtract, energy);
            if (!simulate && out > 0) addEnergy(-out);
            return out;
        }

        @Override public int getEnergyStored() { return (int) Math.min(MAX_ENERGY, energy); }

        @Override public int getMaxEnergyStored() { return MAX_ENERGY; }

        @Override public boolean canExtract() { return true; }

        @Override public boolean canReceive() { return true; }
    };

    private final LazyOptional<IEnergyStorage> energyCap = LazyOptional.of(() -> energyStorage);
    private final LazyOptional<IItemHandler> itemCap = LazyOptional.of(() -> itemHandler);

    private int burnLeft;
    private int burnTotal;
    private long energyPerTick;
    private long energy;
    private int tickCounter;
    private boolean wasActive;

    public HeatChamberBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.HEAT_CHAMBER.get(), pos, state);
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, HeatChamberBlockEntity be) {
        be.tick(level, pos, state);
    }

    private void tick(Level level, BlockPos pos, BlockState state) {
        if (level.isClientSide) return;
        tickCounter++;

        if (!SimPause.isPaused() && burnLeft <= 0) tryStartBurn();

        boolean active = false;
        if (!SimPause.isPaused() && burnLeft > 0) {
            burnLeft--;
            addEnergy(energyPerTick);
            active = true;
            if (burnLeft <= 0) {
                burnTotal = 0;
                energyPerTick = 0L;
            }
            setChanged();
        }

        // Cables normally pull through the capability; this push also reaches simple buffers nearby.
        if ((tickCounter & 7) == 0 && energy > 0 && level instanceof ServerLevel server) {
            long sent = SteamLoop.addEnergy(server, pos, Math.min(energy, 8192L), 0.25F);
            if (sent > 0) {
                addEnergy(-sent);
                setChanged();
            }
        }

        syncData();
        if (active != wasActive) {
            wasActive = active;
            level.setBlock(pos, state.setValue(HeatChamberBlock.ACTIVE, active), 2);
        }
    }

    private void tryStartBurn() {
        int a = HeatChamberFuel.idOf(inventory.getItem(0));
        int b = HeatChamberFuel.idOf(inventory.getItem(1));
        if (!HeatChamberFuel.violent(a, b)) return;

        int ticks = Math.min(HeatChamberFuel.burnTicks(a), HeatChamberFuel.burnTicks(b));
        if (ticks <= 0) return;
        burnTotal = Math.min(HeatChamberFuel.MAX_BURN, ticks);
        burnLeft = burnTotal;
        energyPerTick = Math.max(1L,
                (HeatChamberFuel.energy(a) + HeatChamberFuel.energy(b)) / burnTotal);

        inventory.getItem(0).shrink(1);
        inventory.getItem(1).shrink(1);
        setChanged();
    }

    private void addEnergy(long amount) {
        energy = Math.max(0L, Math.min(MAX_ENERGY, energy + amount));
    }

    private void syncData() {
        data.set(0, Math.max(0, burnLeft));
        data.set(1, Math.max(0, burnTotal));
        data.set(2, (int) Math.min(Integer.MAX_VALUE, energy));
        data.set(3, burnLeft > 0 ? 1 : 0);
    }

    /** Blasts nearby do not damage this machine: they charge its internal buffer. */
    public void absorbExplosion(Vec3 centre) {
        double distance = centre.distanceTo(Vec3.atCenterOf(getBlockPos()));
        if (distance > 16.0D) return;
        long gain = (long) Math.min(24_000.0D, 12_000.0D / (1.0D + distance));
        if (gain <= 0) return;
        addEnergy(gain);
        setChanged();
    }

    public SimpleContainer inventory() { return inventory; }

    public void dropContents() {
        if (level == null) return;
        Containers.dropContents(level, worldPosition, inventory);
        inventory.clearContent();
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable("block.powdercraft.heat_chamber");
    }

    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int id, Inventory inv, Player player) {
        return new HeatChamberMenu(id, inv, getBlockPos());
    }

    @NotNull
    @Override
    public <T> LazyOptional<T> getCapability(@NotNull Capability<T> cap, @Nullable Direction side) {
        if (cap == ForgeCapabilities.ENERGY) return energyCap.cast();
        if (cap == ForgeCapabilities.ITEM_HANDLER) return itemCap.cast();
        return super.getCapability(cap, side);
    }

    @Override
    public void invalidateCaps() {
        super.invalidateCaps();
        energyCap.invalidate();
        itemCap.invalidate();
    }

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        tag.putInt("burnLeft", burnLeft);
        tag.putInt("burnTotal", burnTotal);
        tag.putLong("energyPerTick", energyPerTick);
        tag.putLong("energy", energy);
        tag.put("items", inventory.createTag());
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        burnLeft = tag.getInt("burnLeft");
        burnTotal = tag.getInt("burnTotal");
        energyPerTick = tag.getLong("energyPerTick");
        energy = tag.getLong("energy");
        inventory.fromTag(tag.getList("items", net.minecraft.nbt.Tag.TAG_COMPOUND));
        syncData();
    }
}
