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

import java.util.ArrayList;
import java.util.List;

/**
 * Soft integration with Applied Energistics 2 (AE2). Lookups are by registry name so this mod does
 * not need AE2 on the classpath. When AE2 is absent everything is a no-op.
 */
public final class AE2Compat {
    private static final String AE2 = "ae2";
    private static final boolean LOADED = ModList.get().isLoaded(AE2) || ModList.get().isLoaded("appliedenergistics2");

    private AE2Compat() {}

    public static boolean isLoaded() {
        return LOADED;
    }

    private static ItemStack stack(String path, int count) {
        if (!LOADED) return ItemStack.EMPTY;
        Item item = ForgeRegistries.ITEMS.getValue(new ResourceLocation(AE2, path));
        if (item == null || item == Items.AIR) return ItemStack.EMPTY;
        return new ItemStack(item, Math.max(1, count));
    }

    public static void drop(Level level, BlockPos pos, ItemStack stack, float chance) {
        if (!(level instanceof ServerLevel server) || stack.isEmpty() || server.getRandom().nextFloat() > chance) return;
        double x = pos.getX() + 0.5 + (server.getRandom().nextDouble() - 0.5) * 0.4;
        double y = pos.getY() + 0.6;
        double z = pos.getZ() + 0.5 + (server.getRandom().nextDouble() - 0.5) * 0.4;
        ItemEntity entity = new ItemEntity(server, x, y, z, stack);
        entity.setDefaultPickUpDelay();
        server.addFreshEntity(entity);
    }

    /**
     * Maps most elements to a sensible AE2 powder/material reward. Returns empty for elements with no AE2 pairing.
     */
    public static ItemStack rewardFor(int id, int other) {
        if (id <= 0) return ItemStack.EMPTY;
        ItemStack stack = rewardForName(Voxels.name(id));
        if (stack.isEmpty() && other > 0) stack = rewardForName(Voxels.name(other));
        return stack;
    }

    /** Display-friendly list for UI (works even if AE2 not installed; shows planned rewards). */
    public static List<ItemStack> rewardsForDisplay(int id) {
        List<ItemStack> out = new ArrayList<>();
        if (id <= 0) return out;
        String name = Voxels.name(id);
        for (String path : rewardPathsForName(name)) {
            Item item = ForgeRegistries.ITEMS.getValue(new ResourceLocation(AE2, path));
            if (item != null && item != Items.AIR) out.add(new ItemStack(item));
            else out.add(new ItemStack(Items.BARRIER)); // placeholder shouldn't happen in normal UI use
        }
        return out;
    }

    public static List<String> rewardNamesForDisplay(int id) {
        List<String> out = new ArrayList<>();
        for (String path : rewardPathsForName(Voxels.name(id))) out.add(path);
        return out;
    }

    private static ItemStack rewardForName(String name) {
        List<String> paths = rewardPathsForName(name);
        if (paths.isEmpty()) return ItemStack.EMPTY;
        // deterministic pick from list based on name hash for variety
        String path = paths.get(Math.floorMod(name.hashCode(), paths.size()));
        ItemStack st = stack(path, 1);
        if (!st.isEmpty()) return st;
        // if AE2 not loaded, return EMPTY for actual drops but UI uses names
        return ItemStack.EMPTY;
    }

    private static List<String> rewardPathsForName(String name) {
        List<String> p = new ArrayList<>();
        switch (name) {
            // Quartz/silica/glass family
            case "sand_element", "glass", "quartz", "molten_quartz", "salt", "nitrate", "sulfur", "ice", "rime", "snow", "snow_element" -> {
                p.add("certus_quartz_dust"); p.add("certus_quartz_crystal");
            }
            case "ceramic", "clay", "brick", "molten_clay", "molten_ceramic", "dirt_element", "dust", "dirty_dust" -> {
                p.add("certus_quartz_crystal"); p.add("certus_quartz_dust");
            }
            // Energy / charge / light
            case "spark", "electron", "proton", "neutron", "photon", "blue_photon", "red_photon", "glow", "glowstone" -> {
                p.add("charged_certus_quartz_crystal"); p.add("fluix_dust");
            }
            case "plasma", "fire", "flame", "lava_element", "heater" -> {
                p.add("fluix_dust"); p.add("certus_quartz_dust");
            }
            // Gravity / void / space / exotic
            case "void", "warp", "graviton", "gravity", "gravity_bomb", "antimatter", "gravity_pump" -> {
                p.add("ender_dust"); p.add("singularity");
            }
            case "exotic", "exotic_gray", "condensed_deuterium", "condensed_tritium", "deuterium", "tritium" -> {
                p.add("sky_dust"); p.add("fluix_pearl");
            }
            // Metals / tech
            case "iron", "molten_iron", "rust_powder", "steel", "bmtl", "broken_metal" -> {
                p.add("silicon"); p.add("certus_quartz_dust");
            }
            case "copper", "molten_copper", "tin", "aluminum", "alumina", "lead" -> {
                p.add("certus_quartz_dust"); p.add("silicon");
            }
            case "gold", "molten_gold", "diamond" -> {
                p.add("certus_quartz_crystal"); p.add("fluix_crystal");
            }
            case "osmium", "tungsten", "molten_tungsten", "refined_obsidian" -> {
                p.add("sky_dust"); p.add("silicon");
            }
            // Radioactive / chemical
            case "uranium", "plutonium", "polonium", "thorium", "yellow_cake", "fallout", "rad_steam", "isotope" -> {
                p.add("fluix_dust"); p.add("sky_dust");
            }
            case "acid", "caustic", "mercury", "oil", "diesel", "napalm", "gel" -> {
                p.add("sky_dust"); p.add("ender_dust");
            }
            // Logic / techy misc
            case "redstone", "wifi", "emp", "broken_electronic", "clone_voxel" -> {
                p.add("logic_processor_press"); p.add("calculation_processor_press");
            }
            case "duplicator_ray", "creative_ray", "alpha_ray", "beta_ray", "laser" -> {
                p.add("fluix_pearl"); p.add("charged_certus_quartz_crystal");
            }
            // Organic / fuels / misc
            case "coal_dust", "carbon", "wood", "sawdust", "wax" -> {
                p.add("sky_dust"); p.add("certus_quartz_dust");
            }
            case "water_element", "bubble_water", "distilled_water", "steam", "fog", "cloud" -> {
                p.add("certus_quartz_dust");
            }
            case "plant", "vine", "seed", "seed_birch", "seed_spruce", "acorn", "leaf", "leaf_birch", "leaf_spruce", "algae", "moss" -> {
                p.add("certus_quartz_crystal"); p.add("fluix_dust");
            }
            case "slime", "goo_slime", "blood", "worm", "worm_body", "worm_tail", "ant", "ant_body", "ant_tail" -> {
                p.add("ender_dust");
            }
            case "nitroglycerin", "gunpowder", "tnt", "c4", "bomb", "fireworks_powder", "thermite", "thermite_powder" -> {
                p.add("sky_dust"); p.add("fluix_dust");
            }
            default -> { }
        }
        return p;
    }

    /** Convenience drop for reaction sites. */
    public static void dropRewardForReaction(Level level, BlockPos pos, int id, int other, float chance) {
        chance *= 0.25F; // overall drop decrease
        if (!LOADED) return;
        ItemStack reward = rewardFor(id, other);
        if (reward.isEmpty()) {
            // fallback: try display path names directly
            List<String> paths = rewardPathsForName(Voxels.name(id));
            if (paths.isEmpty() && other > 0) paths = rewardPathsForName(Voxels.name(other));
            if (!paths.isEmpty()) reward = stack(paths.get(Math.floorMod((id + other) * 31, paths.size())), 1);
        }
        drop(level, pos, reward, chance);
    }
}
