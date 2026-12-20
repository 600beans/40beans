package com.powdercraft.block;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.HashMap;
import java.util.Map;

/**
 * Small, hand-written mirror of the mod's crafting recipes in terms of voxel elements.
 *
 * <p>When a ground reaction produces an element that can be crafted, the surrounding voxels are
 * inspected. If all - or at least most - of the "ingredients" are present, the reaction is treated as
 * a proper condensation: the drop chance is multiplied and one voxel of each nearby ingredient is
 * consumed. This is what makes a coal-dust pile cook into a gunpowder <i>item</i> when it is sitting
 * in the right mixture.</p>
 *
 * <p>The reward itself is now a matching vanilla Minecraft item. Powdercraft element items are kept,
 * but rolled separately at a much lower rate by {@link VoxelSim}.</p>
 */
public final class ReactionDrops {

    public record Recipe(int result, int[] ingredients) {}

    private static final Map<Integer, Recipe> BY_RESULT = new HashMap<>();

    static {
        // Mirror the current Powdercraft crafting recipes, expressed as element voxels. Ingredients
        // that only exist as full blocks (containment glass) use the closest voxel (glass) instead.
        // Duplicate ingredients are collapsed: the ledger needs each *kind* of ingredient present.
        add(Voxels.GUNPOWDER, Voxels.WATER_ELEMENT);
        add(Voxels.THERMITE, Voxels.REFINED_OBSIDIAN);
        add(Voxels.NITROGLYCERIN, Voxels.GUNPOWDER, Voxels.WOOD, Voxels.GLASS);
        add(Voxels.OIL, Voxels.COAL_DUST, Voxels.WATER_ELEMENT, Voxels.GLASS);
        add(Voxels.NAPALM, Voxels.OIL, Voxels.LAVA_ELEMENT);
        add(Voxels.STEAM, Voxels.WATER_ELEMENT, Voxels.FLAME);
        add(Voxels.SALT, Voxels.WATER_ELEMENT, Voxels.CLAY);
        add(Voxels.GEL, Voxels.WATER_ELEMENT);
        add(Voxels.WOOD, Voxels.WATER_ELEMENT);
        add(Voxels.MERCURY, Voxels.REFINED_OBSIDIAN, Voxels.GLASS);
        // extended ledger: fired clay, brick, deuterium and explosives
        add(Voxels.CERAMIC, Voxels.CLAY, Voxels.COAL_DUST);
        add(Voxels.BRICK, Voxels.CLAY);
        add(Voxels.DEUTERIUM, Voxels.WATER_ELEMENT, Voxels.REFINED_OBSIDIAN);
        add(Voxels.TNT, Voxels.GUNPOWDER, Voxels.CLAY, Voxels.NITRATE);
        add(Voxels.PASTE, Voxels.CLAY, Voxels.WATER_ELEMENT);
        add(Voxels.TUNGSTEN, Voxels.VOID, Voxels.COAL_DUST);
    }

    private static void add(int result, int... ingredients) {
        BY_RESULT.put(result, new Recipe(result, ingredients));
    }

    public static Recipe forResult(int id) {
        return BY_RESULT.get(id);
    }

    /** The vanilla Minecraft item that corresponds to a reaction product. */
    public static ItemStack generalDrop(int id, int other) {
        if (id <= 0) id = other;
        if (id <= 0) return new ItemStack(Items.STICK);
        ItemStack mapped = vanillaItem(id);
        if (!mapped.isEmpty()) return mapped;

        return switch (Voxels.kind(id)) {
            case POWDER -> new ItemStack(Items.SAND);
            case LIQUID -> new ItemStack(Items.SLIME_BALL);
            case GAS -> new ItemStack(Items.GUNPOWDER);
            case STATIC -> new ItemStack(Items.COBBLESTONE);
            default -> new ItemStack(Items.STICK);
        };
    }

    /** Name-driven mirror so every element, including advanced ones, has a sensible vanilla reward. */
    private static ItemStack vanillaItem(int id) {
        String name = Voxels.name(id);
        return switch (name) {
            case "iron", "rust_powder", "tin", "osmium" -> new ItemStack(Items.IRON_NUGGET);
            case "copper", "molten_copper" -> new ItemStack(Items.RAW_COPPER);
            case "gold", "molten_gold" -> new ItemStack(Items.GOLD_NUGGET);
            case "steel", "bmtl", "molten_iron", "molten_tungsten", "thermite" -> new ItemStack(Items.IRON_INGOT);
            case "refined_obsidian", "void" -> new ItemStack(Items.OBSIDIAN);
            case "vibranium", "broken_vibranium" -> new ItemStack(Items.DIAMOND);
            case "salt", "sand_element", "quartz", "molten_quartz" -> new ItemStack(Items.SAND);
            case "glass" -> new ItemStack(Items.GLASS);
            case "coal_dust", "smoke" -> new ItemStack(Items.COAL);
            case "gunpowder", "nitrate", "anar", "sulfur" -> new ItemStack(Items.GUNPOWDER);
            case "thermite_powder", "catalyst", "glowstone", "glow" -> new ItemStack(Items.GLOWSTONE_DUST);
            case "wax" -> new ItemStack(Items.HONEYCOMB);
            case "wood", "trunk" -> new ItemStack(Items.OAK_LOG);
            case "sawdust" -> new ItemStack(Items.OAK_PLANKS);
            case "gravity", "redstone" -> new ItemStack(Items.REDSTONE);
            case "snow_element", "snow", "rime", "steam", "fog", "ice", "molten_clay" -> new ItemStack(Items.SNOWBALL);
            case "dirt_element" -> new ItemStack(Items.DIRT);
            case "leaf", "leaf_birch", "leaf_spruce" -> new ItemStack(Items.OAK_LEAVES);
            case "seed" -> new ItemStack(Items.WHEAT_SEEDS);
            case "acorn" -> new ItemStack(Items.OAK_SAPLING);
            case "seed_birch", "seed_spruce" -> new ItemStack(Items.WHEAT_SEEDS);
            case "worm" -> new ItemStack(Items.BONE_MEAL);
            case "mycelium" -> new ItemStack(Items.MYCELIUM);
            case "mushroom", "mushroom_cap" -> new ItemStack(Items.RED_MUSHROOM);
            case "plant", "vine" -> new ItemStack(Items.VINE);
            case "clay", "paste", "ceramic", "brick", "molten_ceramic" -> new ItemStack(Items.CLAY_BALL);
            case "oil", "diesel", "gel", "acid", "slime", "goo_slime" -> new ItemStack(Items.SLIME_BALL);
            case "mercury", "lead" -> new ItemStack(Items.IRON_NUGGET);
            case "lava_element", "fire", "flame", "napalm", "fuse", "fireworks_powder", "plasma" ->
                    new ItemStack(Items.BLAZE_POWDER);
            case "c4", "bomb", "tnt", "nitroglycerin" -> new ItemStack(Items.TNT);
            case "water_element", "distilled_water", "bubble_water", "boyle", "deuterium", "tritium",
                 "rad_steam" -> Voxels.itemFor(Voxels.WATER_ELEMENT);
            case "oxygen", "hydrogen", "noble_gas", "co2", "invisible" -> new ItemStack(Items.GLASS);
            case "uranium", "plutonium", "polonium", "thorium", "bismuth", "isotope", "fallout",
                 "exotic", "yellow_cake" -> new ItemStack(Items.ECHO_SHARD);
            case "photon", "electron", "proton", "neutron", "blue_photon", "red_photon" ->
                    new ItemStack(Items.GLOWSTONE_DUST);
            case "firework" -> new ItemStack(Items.FIREWORK_ROCKET);
            case "lithium", "rubidium", "sodium", "aluminum" -> new ItemStack(Items.IRON_NUGGET);
            case "carbon" -> new ItemStack(Items.COAL);
            case "heavy_water" -> new ItemStack(Items.WATER_BUCKET);
            case "liquid_oxygen" -> new ItemStack(Items.SNOWBALL);
            case "ozone" -> new ItemStack(Items.GLASS);
            case "sponge" -> new ItemStack(Items.SPONGE);
            case "soap" -> new ItemStack(Items.PAPER);
            case "virus" -> new ItemStack(Items.SPIDER_EYE);
            case "broken_electronic", "broken_metal" -> new ItemStack(Items.REDSTONE);
            case "graviton", "warp" -> new ItemStack(Items.ENDER_PEARL);
            case "spark" -> new ItemStack(Items.GLOWSTONE_DUST);
            case "gravity_bomb" -> new ItemStack(Items.GUNPOWDER);
            case "exotic_gray" -> new ItemStack(Items.ECHO_SHARD);
            case "glucose" -> new ItemStack(Items.SUGAR);
            case "alumina" -> new ItemStack(Items.IRON_NUGGET);
            case "caustic" -> new ItemStack(Items.SLIME_BALL);
            case "refrigerant" -> new ItemStack(Items.SNOWBALL);
            case "cluster", "dust" -> new ItemStack(Items.SAND);
            case "dirty_dust" -> new ItemStack(Items.DIRT);
            case "yeast" -> new ItemStack(Items.WHEAT);
            case "wifi", "emp", "gravity_pump" -> new ItemStack(Items.REDSTONE);
            case "diamond" -> new ItemStack(Items.DIAMOND);
            case "duplicator_ray", "creative_ray", "alpha_ray", "beta_ray" -> new ItemStack(Items.GLOWSTONE_DUST);
            case "condensed_deuterium", "condensed_tritium", "dry_ice" -> new ItemStack(Items.ICE);
            case "shrink" -> new ItemStack(Items.GLASS_BOTTLE);
            case "clone_voxel" -> new ItemStack(Items.AMETHYST_SHARD);
            case "ant", "ant_body", "ant_tail" -> new ItemStack(Items.STRING);
            case "blood" -> new ItemStack(Items.RED_DYE);
            case "worm_body", "worm_tail" -> new ItemStack(Items.BONE_MEAL);
            case "antimatter" -> new ItemStack(Items.ENDER_PEARL);
            default -> ItemStack.EMPTY;
        };
    }

    private ReactionDrops() {}
}
