package com.powdercraft.block;

import com.powdercraft.item.VoxelPlaceBlockItem;
import net.minecraft.world.item.ItemStack;

import java.util.HashSet;
import java.util.Set;

/**
 * Hard-coded heat-chamber fuel table. Each element has its own burn length and FE yield; the chamber
 * only fires when the two loaded elements are a pair that would normally react violently. The reaction
 * is contained: the elements are consumed and their energy becomes FE instead of an explosion.
 */
public final class HeatChamberFuel {
    public static final int MAX_BURN = 600;

    private static final int[] BURN = new int[Voxels.count()];
    private static final long[] ENERGY = new long[Voxels.count()];
    private static final Set<Long> PAIRS = new HashSet<>();

    static {
        define(Voxels.HYDROGEN, 120, 900);
        define(Voxels.OXYGEN, 90, 450);
        define(Voxels.FLAME, 40, 300);
        define(Voxels.LAVA_ELEMENT, 300, 5000);
        define(Voxels.SPRK, 30, 600);
        define(Voxels.GUNPOWDER, 180, 2600);
        define(Voxels.NITROGLYCERIN, 220, 9000);
        define(Voxels.C4, 320, 12000);
        define(Voxels.OIL, 260, 3200);
        define(Voxels.NAPALM, 300, 4800);
        define(Voxels.WAX, 200, 1200);
        define(Voxels.COAL_DUST, 240, 1600);
        define(Voxels.THERMITE, 280, 4200);
        define(Voxels.IRON, 200, 1000);
        define(Voxels.ACID, 160, 1400);
        define(Voxels.WATER_ELEMENT, 40, 100);
        define(Voxels.REDSTONE, 90, 700);
        define(Voxels.ELECTRON, 60, 800);
        define(Voxels.NEUTRON, 80, 1600);
        define(Voxels.PHOTON, 50, 700);
        define(Voxels.PLASMA, 260, 6000);
        define(Voxels.URANIUM, 400, 10000);
        define(Voxels.PLUTONIUM, 500, 16000);
        define(Voxels.DEUTERIUM, 140, 2600);
        define(Voxels.TRITIUM, 160, 3200);

        markViolent(Voxels.HYDROGEN, Voxels.OXYGEN);
        markViolent(Voxels.HYDROGEN, Voxels.FLAME);
        markViolent(Voxels.OIL, Voxels.FLAME);
        markViolent(Voxels.NAPALM, Voxels.FLAME);
        markViolent(Voxels.WAX, Voxels.FLAME);
        markViolent(Voxels.GUNPOWDER, Voxels.FLAME);
        markViolent(Voxels.GUNPOWDER, Voxels.SPRK);
        markViolent(Voxels.NITROGLYCERIN, Voxels.FLAME);
        markViolent(Voxels.NITROGLYCERIN, Voxels.SPRK);
        markViolent(Voxels.C4, Voxels.FLAME);
        markViolent(Voxels.C4, Voxels.SPRK);
        markViolent(Voxels.THERMITE, Voxels.FLAME);
        markViolent(Voxels.IRON, Voxels.OXYGEN);
        markViolent(Voxels.ACID, Voxels.IRON);
        markViolent(Voxels.WATER_ELEMENT, Voxels.LAVA_ELEMENT);
        markViolent(Voxels.COAL_DUST, Voxels.OXYGEN);
        markViolent(Voxels.REDSTONE, Voxels.ELECTRON);
        markViolent(Voxels.URANIUM, Voxels.NEUTRON);
        markViolent(Voxels.PLUTONIUM, Voxels.NEUTRON);
        markViolent(Voxels.DEUTERIUM, Voxels.TRITIUM);
        markViolent(Voxels.PHOTON, Voxels.PLASMA);
    }

    private HeatChamberFuel() {}

    private static void define(int id, int burn, long energy) {
        if (id <= 0 || id >= BURN.length) return;
        BURN[id] = burn;
        ENERGY[id] = energy;
    }

    private static void markViolent(int a, int b) {
        PAIRS.add(key(a, b));
    }

    private static long key(int a, int b) {
        return ((long) Math.min(a, b) << 16) | Math.max(a, b);
    }

    /** The element id carried by a physical element item, or -1 for anything else. */
    public static int idOf(ItemStack stack) {
        if (stack.isEmpty() || !(stack.getItem() instanceof VoxelPlaceBlockItem item)) return -1;
        return item.voxelId();
    }

    public static boolean violent(int a, int b) {
        return a > 0 && b > 0 && PAIRS.contains(key(a, b));
    }

    public static int burnTicks(int id) {
        return id > 0 && id < BURN.length ? BURN[id] : 0;
    }

    public static long energy(int id) {
        return id > 0 && id < ENERGY.length ? ENERGY[id] : 0L;
    }
}
