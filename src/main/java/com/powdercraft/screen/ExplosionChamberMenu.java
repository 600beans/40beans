package com.powdercraft.screen;

import com.powdercraft.block.ExplosionChamberBlockEntity;
import com.powdercraft.registry.ModMenus;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

/** Furnace-like panel with two explosive charge slots and a contained-blast status bar. */
public class ExplosionChamberMenu extends AbstractContainerMenu {
    private final Container inventory;
    private final ContainerData data;
    private final BlockPos pos;

    public ExplosionChamberMenu(int id, Inventory inv, FriendlyByteBuf buf) {
        this(id, inv, buf.readBlockPos());
    }

    public ExplosionChamberMenu(int id, Inventory inv, BlockPos pos) {
        super(ModMenus.EXPLOSION_CHAMBER.get(), id);
        this.pos = pos;
        BlockEntity be = inv.player.level().getBlockEntity(pos);
        this.data = be instanceof ExplosionChamberBlockEntity chamber
                ? chamber.data : new SimpleContainerData(3);
        this.inventory = be instanceof ExplosionChamberBlockEntity chamber
                ? chamber.inventory() : new SimpleContainer(2);

        addSlot(chargeSlot(inventory, 0, 53, 35));
        addSlot(chargeSlot(inventory, 1, 107, 35));

        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(inv, col + row * 9 + 9, 8 + col * 18, 84 + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            addSlot(new Slot(inv, col, 8 + col * 18, 142));
        }
        addDataSlots(data);
    }

    private static Slot chargeSlot(Container inventory, int index, int x, int y) {
        return new Slot(inventory, index, x, y) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return ExplosionChamberBlockEntity.chargeId(stack) > 0;
            }
        };
    }

    public int blasts() { return data.get(0); }
    public int limit() { return Math.max(1, data.get(1)); }
    public boolean damaged() { return data.get(2) != 0; }

    @Override
    public boolean stillValid(Player player) {
        if (!pos.closerThan(player.blockPosition(), 8.0D)) return false;
        return player.level().getBlockEntity(pos) instanceof ExplosionChamberBlockEntity;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        ItemStack stack = slots.get(index).getItem();
        if (stack.isEmpty()) return ItemStack.EMPTY;
        ItemStack copy = stack.copy();

        if (index < 2) {
            if (!moveItemStackTo(stack, 2, 47, false)) return ItemStack.EMPTY;
        } else if (ExplosionChamberBlockEntity.chargeId(stack) > 0) {
            if (!moveItemStackTo(stack, 0, 2, false)) return ItemStack.EMPTY;
        } else if (!moveItemStackTo(stack, 2, 47, false)) {
            return ItemStack.EMPTY;
        }
        slots.get(index).set(stack.isEmpty() ? ItemStack.EMPTY : stack);
        slots.get(index).setChanged();
        return copy;
    }
}
