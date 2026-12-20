package com.powdercraft.screen;

import com.powdercraft.block.HeatChamberBlockEntity;
import com.powdercraft.block.HeatChamberFuel;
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

/** Two element slots; there is deliberately no output slot — the only output is FE. */
public class HeatChamberMenu extends AbstractContainerMenu {
    private final Container inventory;
    private final ContainerData data;
    private final BlockPos pos;

    public HeatChamberMenu(int id, Inventory inv, FriendlyByteBuf buf) {
        this(id, inv, buf.readBlockPos());
    }

    public HeatChamberMenu(int id, Inventory inv, BlockPos pos) {
        super(ModMenus.HEAT_CHAMBER.get(), id);
        this.pos = pos;
        BlockEntity be = inv.player.level().getBlockEntity(pos);
        if (!(be instanceof HeatChamberBlockEntity chamber)) {
            this.inventory = new SimpleContainer(2);
            this.data = new SimpleContainerData(4);
        } else {
            this.inventory = chamber.inventory();
            this.data = chamber.data;
        }

        addSlot(elementSlot(inventory, 0, 53, 35));
        addSlot(elementSlot(inventory, 1, 107, 35));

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

    private static Slot elementSlot(Container inventory, int index, int x, int y) {
        return new Slot(inventory, index, x, y) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return HeatChamberFuel.idOf(stack) > 0;
            }
        };
    }

    public int burnLeft() { return data.get(0); }

    public int burnTotal() { return data.get(1); }

    public int energy() { return data.get(2); }

    public boolean burning() { return data.get(3) != 0; }

    @Override
    public boolean stillValid(Player player) {
        if (!pos.closerThan(player.blockPosition(), 8.0D)) return false;
        return player.level().getBlockEntity(pos) instanceof HeatChamberBlockEntity;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        ItemStack stack = slots.get(index).getItem();
        if (stack.isEmpty()) return ItemStack.EMPTY;
        ItemStack copy = stack.copy();

        if (index < 2) {
            if (!moveItemStackTo(stack, 2, 38, false)) return ItemStack.EMPTY;
        } else if (HeatChamberFuel.idOf(stack) > 0) {
            if (!moveItemStackTo(stack, 0, 2, false)) return ItemStack.EMPTY;
        } else if (!moveItemStackTo(stack, 2, 38, false)) {
            return ItemStack.EMPTY;
        }
        slots.get(index).set(stack.isEmpty() ? ItemStack.EMPTY : stack);
        slots.get(index).setChanged();
        return copy;
    }
}
