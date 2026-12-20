package com.powdercraft.compat;

import com.powdercraft.block.Voxels;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Soft integration with Mekanism and its Generators/Tools add-ons. Every lookup is by registry name,
 * so the mod does not need any Mekanism jar on the classpath. If a mod (or a single item) is absent,
 * drops fall back to vanilla equivalents where possible.
 */
public final class MekanismCompat {
    private static final String MEKANISM = "mekanism";
    private static final String GENERATORS = "mekanismgenerators";
    private static final String TOOLS = "mekanismtools";

    private static final boolean LOADED = loaded(MEKANISM);
    private static final boolean GENERATORS_LOADED = loaded(GENERATORS);
    private static final boolean TOOLS_LOADED = loaded(TOOLS);

    private MekanismCompat() {}

    public static boolean isLoaded() {
        return LOADED;
    }

    public static boolean generatorsLoaded() {
        return GENERATORS_LOADED;
    }

    public static boolean toolsLoaded() {
        return TOOLS_LOADED;
    }

    /** True when the given mod id is present in the current mod list. */
    public static boolean loaded(String modid) {
        return modid != null && ModList.get().isLoaded(modid);
    }

    /** Cached check for the namespaces this class uses, with a generic fallback for any other mod. */
    private static boolean namespaceLoaded(String namespace) {
        if (MEKANISM.equals(namespace)) return LOADED;
        if (GENERATORS.equals(namespace)) return GENERATORS_LOADED;
        if (TOOLS.equals(namespace)) return TOOLS_LOADED;
        return loaded(namespace);
    }

    /** Look up any registered item by namespace and path. Empty when the owning mod is absent. */
    public static ItemStack stack(String namespace, String path, int count) {
        if (!namespaceLoaded(namespace)) return ItemStack.EMPTY;
        Item item = ForgeRegistries.ITEMS.getValue(new ResourceLocation(namespace, path));
        if (item == null || item == Items.AIR) return ItemStack.EMPTY;
        return new ItemStack(item, Math.max(1, count));
    }

    public static ItemStack stack(String path, int count) {
        return stack(MEKANISM, path, count);
    }

    public static ItemStack stackOrVanilla(String mekPath, ItemStack vanilla, int count) {
        return stackOrVanilla(MEKANISM, mekPath, vanilla, count);
    }

    public static ItemStack stackOrVanilla(String namespace, String path, ItemStack vanilla, int count) {
        ItemStack mod = stack(namespace, path, count);
        if (!mod.isEmpty()) return mod;
        if (vanilla.isEmpty()) return ItemStack.EMPTY;
        ItemStack copy = vanilla.copy();
        copy.setCount(count);
        return copy;
    }

    /** Drop at pos with chance. No-op if stack empty or not a server level. */
    public static void drop(Level level, BlockPos pos, ItemStack stack, float chance) {
        if (!(level instanceof ServerLevel server) || stack.isEmpty() || server.getRandom().nextFloat() > chance) return;
        double x = pos.getX() + 0.5 + (server.getRandom().nextDouble() - 0.5) * 0.4;
        double y = pos.getY() + 0.6;
        double z = pos.getZ() + 0.5 + (server.getRandom().nextDouble() - 0.5) * 0.4;
        ItemEntity entity = new ItemEntity(server, x, y, z, stack);
        entity.setDefaultPickUpDelay();
        server.addFreshEntity(entity);
    }

    /** Map a powdercraft reaction product to a real Mekanism item, or a vanilla stand-in. */
    public static void dropFromReaction(Level level, BlockPos pos, String reactionKey, float chance) {
        if (!LOADED) {
            // light vanilla fallbacks so the reaction still feels rewarding
            ItemStack fb = switch (reactionKey) {
                case "iron_dust", "dirty_iron" -> new ItemStack(Items.RAW_IRON);
                case "gold_dust" -> new ItemStack(Items.RAW_GOLD);
                case "copper_dust" -> new ItemStack(Items.RAW_COPPER);
                case "coal_dust" -> new ItemStack(Items.COAL);
                case "salt" -> new ItemStack(Items.REDSTONE); // weak stand-in
                case "sulfur" -> new ItemStack(Items.GUNPOWDER);
                case "uranium_dust", "yellow_cake" -> new ItemStack(Items.GLOWSTONE_DUST);
                case "steel" -> new ItemStack(Items.IRON_INGOT);
                case "fluorite" -> new ItemStack(Items.AMETHYST_SHARD);
                case "osmium" -> new ItemStack(Items.IRON_NUGGET);
                case "refined_obsidian" -> new ItemStack(Items.OBSIDIAN);
                case "tin" -> new ItemStack(Items.IRON_NUGGET);
                case "lead" -> new ItemStack(Items.IRON_NUGGET);
                case "plutonium_pellet" -> new ItemStack(Items.ECHO_SHARD);
                // Generators-shaped rewards keep a vanilla stand-in when no Mekanism mod is installed
                case "deuterium", "tritium", "condensed_deuterium" -> Voxels.itemFor(Voxels.WATER_ELEMENT);
                case "yeast" -> new ItemStack(Items.SUGAR); // fermentation stand-in
                case "photon" -> new ItemStack(Items.DAYLIGHT_DETECTOR);
                case "glow" -> new ItemStack(Items.GLOWSTONE_DUST);
                case "heater" -> new ItemStack(Items.LAVA_BUCKET);
                case "steam" -> new ItemStack(Items.IRON_INGOT);
                case "gold" -> new ItemStack(Items.GOLD_INGOT);
                // Tools-shaped rewards fall back to the closest vanilla tool/material
                case "iron" -> new ItemStack(Items.IRON_PICKAXE);
                case "diamond" -> new ItemStack(Items.DIAMOND_PICKAXE);
                case "copper" -> new ItemStack(Items.RAW_COPPER);
                case "glowstone" -> new ItemStack(Items.GLOWSTONE_DUST);
                case "void" -> new ItemStack(Items.OBSIDIAN);
                case "bmtl" -> new ItemStack(Items.IRON_AXE);
                default -> ItemStack.EMPTY;
            };
            drop(level, pos, fb, chance * 0.6F);
            return;
        }
        ItemStack stack = switch (reactionKey) {
            case "iron_dust" -> stack("dust_iron", 1);
            case "dirty_iron" -> stackOrVanilla("dirty_dust_iron", stack("dust_iron", 1), 1);
            case "gold_dust" -> stack("dust_gold", 1);
            case "copper_dust" -> stack("dust_copper", 1);
            case "tin" -> stack("dust_tin", 1);
            case "lead" -> stack("dust_lead", 1);
            case "osmium" -> {
                // keep the dust as before; Generators/Tools users may also get a real paxel
                if (TOOLS_LOADED) drop(level, pos, stack(TOOLS, "osmium_paxel", 1), chance * 0.2F);
                yield stack("dust_osmium", 1);
            }
            case "refined_obsidian" -> {
                if (TOOLS_LOADED) drop(level, pos, stack(TOOLS, "refined_obsidian_paxel", 1), chance * 0.2F);
                yield stackOrVanilla("ingot_refined_obsidian", new ItemStack(Items.OBSIDIAN), 1);
            }
            case "coal_dust" -> stack("dust_coal", 1);
            case "salt" -> stackOrVanilla("salt", stack("dust_salt", 1), 1);
            case "sulfur" -> stack("dust_sulfur", 1);
            case "uranium_dust" -> stack("dust_uranium", 1);
            case "yellow_cake" -> stack("yellow_cake_uranium", 1);
            case "fluorite" -> stack("fluorite_gem", 1);
            case "steel" -> {
                if (TOOLS_LOADED) drop(level, pos, stack(TOOLS, "steel_paxel", 1), chance * 0.2F);
                yield stack("ingot_steel", 1);
            }
            case "plutonium_pellet" -> stackOrVanilla("pellet_plutonium", stack("reprocessed_fissile_fragment", 1), 1);
            case "polonium" -> stack("pellet_polonium", 1);

            // Mekanism Generators: light, heat, steam and fusion chemistry
            case "photon" -> stackOrVanilla(GENERATORS, "solar_panel", new ItemStack(Items.DAYLIGHT_DETECTOR), 1);
            case "glow" -> stackOrVanilla(GENERATORS, "module_solar_recharging_unit", new ItemStack(Items.GLOWSTONE_DUST), 1);
            case "heater" -> stackOrVanilla(GENERATORS, "module_geothermal_generator_unit", new ItemStack(Items.LAVA_BUCKET), 1);
            case "steam" -> stackOrVanilla(GENERATORS, "turbine_blade", new ItemStack(Items.IRON_INGOT), 1);
            case "gold" -> stackOrVanilla(GENERATORS, "hohlraum", new ItemStack(Items.GOLD_INGOT), 1);
            case "deuterium" -> stackOrVanilla(GENERATORS, "deuterium_bucket", Voxels.itemFor(Voxels.WATER_ELEMENT), 1);
            case "tritium" -> stackOrVanilla(GENERATORS, "tritium_bucket", Voxels.itemFor(Voxels.WATER_ELEMENT), 1);
            case "condensed_deuterium" -> stackOrVanilla(GENERATORS, "fusion_fuel_bucket", Voxels.itemFor(Voxels.WATER_ELEMENT), 1);
            case "yeast" -> stackOrVanilla(GENERATORS, "bioethanol_bucket", new ItemStack(Items.SUGAR), 1);

            // Mekanism Tools: paxels/armour for the matching Powdercraft structural elements
            case "iron" -> stackOrVanilla(TOOLS, "iron_paxel", new ItemStack(Items.IRON_PICKAXE), 1);
            case "diamond" -> stackOrVanilla(TOOLS, "diamond_paxel", new ItemStack(Items.DIAMOND_PICKAXE), 1);
            case "copper" -> stackOrVanilla(TOOLS, "bronze_pickaxe", new ItemStack(Items.RAW_COPPER), 1);
            case "glowstone" -> stackOrVanilla(TOOLS, "refined_glowstone_pickaxe", new ItemStack(Items.GLOWSTONE_DUST), 1);
            case "void" -> stackOrVanilla(TOOLS, "refined_obsidian_chestplate", new ItemStack(Items.OBSIDIAN), 1);
            case "bmtl" -> stackOrVanilla(TOOLS, "steel_axe", new ItemStack(Items.IRON_AXE), 1);

            default -> ItemStack.EMPTY;
        };
        drop(level, pos, stack, chance);
    }
}
