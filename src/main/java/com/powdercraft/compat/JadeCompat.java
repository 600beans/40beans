package com.powdercraft.compat;

import com.powdercraft.block.VoxelSim;
import com.powdercraft.block.Voxels;
import com.powdercraft.client.PowdercraftFonts;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Map;

/**
 * Soft Jade 11.13.2 tooltip bridge. Everything Jade-related is resolved by name at install time: no
 * Jade class is imported, no plugin is annotated/registered, and there is no Forge or mods.toml
 * dependency. Jade's own callback container is reached reflectively at load complete, so a missing
 * Jade or a changed API is a harmless no-op.
 */
public final class JadeCompat {
    private static boolean installed;

    /** Reused per tooltip frame under the lock; indexed by voxel id (0 unused). */
    private static final int[] COUNTS = new int[Math.max(1, Voxels.count() + 1)];

    /** Friendly names for the common elements; everything else falls back to Voxels.name(id). */
    private static final Map<Integer, String> LABELS = Map.ofEntries(
            Map.entry(Voxels.WATER_ELEMENT, "Water"),
            Map.entry(Voxels.SAND_ELEMENT, "Sand"),
            Map.entry(Voxels.OIL, "Oil"),
            Map.entry(Voxels.STONE, "Stone"),
            Map.entry(Voxels.SALT, "Salt"),
            Map.entry(Voxels.LAVA_ELEMENT, "Lava"),
            Map.entry(Voxels.STEAM, "Steam"),
            Map.entry(Voxels.SMOKE, "Smoke"),
            Map.entry(Voxels.FLAME, "Flame"),
            Map.entry(Voxels.GUNPOWDER, "Gunpowder"),
            Map.entry(Voxels.COAL_DUST, "Coal dust"),
            Map.entry(Voxels.DIRT, "Dirt"),
            Map.entry(Voxels.ICE, "Ice"),
            Map.entry(Voxels.SNOW, "Snow"),
            Map.entry(Voxels.WOOD, "Wood"),
            Map.entry(Voxels.IRON, "Iron"),
            Map.entry(Voxels.ACID, "Acid"),
            Map.entry(Voxels.URANIUM, "Uranium"),
            Map.entry(Voxels.PLUTONIUM, "Plutonium"),
            Map.entry(Voxels.NEUTRON, "Neutron"),
            Map.entry(Voxels.DIESEL, "Diesel"),
            Map.entry(Voxels.GLASS, "Glass"),
            Map.entry(Voxels.CLAY, "Clay"),
            Map.entry(Voxels.GLOWSTONE, "Glowstone"),
            Map.entry(Voxels.REDSTONE, "Redstone"),
            Map.entry(Voxels.VOID, "Void"),
            Map.entry(Voxels.C4, "C-4"),
            Map.entry(Voxels.TNT, "TNT"),
            Map.entry(Voxels.NAPALM, "Napalm"),
            Map.entry(Voxels.GEL, "Gel"),
            Map.entry(Voxels.MERCURY, "Mercury"),
            Map.entry(Voxels.VIBRANIUM, "Vibranium"),
            Map.entry(Voxels.LITHIUM, "Lithium"),
            Map.entry(Voxels.RUBIDIUM, "Rubidium"),
            Map.entry(Voxels.SODIUM, "Sodium"),
            Map.entry(Voxels.CARBON, "Carbon"),
            Map.entry(Voxels.HEAVY_WATER, "Heavy water"),
            Map.entry(Voxels.LIQUID_OXYGEN, "Liquid oxygen"),
            Map.entry(Voxels.OZONE, "Ozone"),
            Map.entry(Voxels.SPONGE, "Sponge"),
            Map.entry(Voxels.SOAP, "Soap"),
            Map.entry(Voxels.VIRUS, "Virus"),
            Map.entry(Voxels.BROKEN_ELECTRONIC, "Broken electronics"),
            Map.entry(Voxels.GRAVITON, "Gravity"),
            Map.entry(Voxels.GRAVITY, "Graviton"),
            Map.entry(Voxels.GRAVITY_BOMB, "Gravity bomb"),
            Map.entry(Voxels.EXOTIC_GRAY, "Grey exotic matter"),
            Map.entry(Voxels.GLUCOSE, "Glucose"),
            Map.entry(Voxels.ALUMINUM, "Aluminum"),
            Map.entry(Voxels.ALUMINA, "Alumina"),
            Map.entry(Voxels.PORTAL_ORANGE, "Orange Portal"),
            Map.entry(Voxels.PORTAL_BLUE, "Blue Portal"),
            Map.entry(Voxels.WALL_SOLID, "Solid Wall"),
            Map.entry(Voxels.WALL_SMOKE, "Smoke Wall"),
            Map.entry(Voxels.WALL_LIQUID, "Liquid Wall"),
            Map.entry(Voxels.WALL_HEAT, "Heat Wall"),
            Map.entry(Voxels.WALL_ENERGY, "Energy Wall"),
            Map.entry(Voxels.WALL_VOID, "Void Wall"),
            Map.entry(Voxels.BASE, "Base"),
            Map.entry(Voxels.RESIST, "Resist"),
            Map.entry(Voxels.RESIST_SOLID, "Solid Resist"),
            Map.entry(Voxels.BROKEN_COAL, "Broken Coal"),
            Map.entry(Voxels.POWDERED_QUARTZ, "Powdered Quartz"),
            Map.entry(Voxels.CLAY_DUST, "Clay Dust"),
            Map.entry(Voxels.N_TYPE_SILICON, "N-Type Silicon"),
            Map.entry(Voxels.P_TYPE_SILICON, "P-Type Silicon"),
            Map.entry(Voxels.INSULATOR, "Insulator"),
            Map.entry(Voxels.ANTI_AIR, "Anti-Air"),
            Map.entry(Voxels.ISOTOPE_Z, "Isotope Z"),
            Map.entry(Voxels.ISOTOPE_ZS, "Isotope Zs")
    );

    private JadeCompat() {}

    /** Call once from client setup / load complete. Safe to call repeatedly. */
    public static void install() {
        if (installed) return;
        try {
            if (!ModList.get().isLoaded("jade")) return;
            Class<?> callbackType = Class.forName("snownee.jade.api.callback.JadeTooltipCollectedCallback");
            Class<?> tooltipType = Class.forName("snownee.jade.api.ITooltip");
            Class<?> blockType = Class.forName("snownee.jade.api.BlockAccessor");
            Class<?> registrationType = Class.forName("snownee.jade.impl.WailaClientRegistration");
            Object registration = field(null, registrationType, "INSTANCE");
            if (registration == null) registration = invokeStatic(registrationType, "instance");
            if (registration == null || !callbackType.isInterface()) return;

            Class<?> voxelType;
            try { voxelType = Class.forName("com.powdercraft.block.VoxelBlockEntity"); }
            catch (Throwable ignored) { voxelType = null; }

            final Class<?> tooltip = tooltipType;
            final Class<?> blocks = blockType;
            final Class<?> voxels = voxelType;
            InvocationHandler handler = (proxy, method, args) -> {
                if ("equals".equals(method.getName()) && method.getParameterCount() == 1) return proxy == args[0];
                if ("hashCode".equals(method.getName()) && method.getParameterCount() == 0) return System.identityHashCode(proxy);
                if ("toString".equals(method.getName()) && method.getParameterCount() == 0) return "powdercraft.jade.callback";
                if ("onTooltipCollected".equals(method.getName()) && args != null && args.length == 2) {
                    try { collected(args[0], args[1], blocks, tooltip, voxels); } catch (Throwable ignored) {}
                }
                return null;
            };
            Object callback = Proxy.newProxyInstance(callbackType.getClassLoader(),
                    new Class<?>[]{callbackType}, handler);
            Method add = registrationType.getMethod("addTooltipCollectedCallback", int.class, callbackType);
            add.invoke(registration, 1000, callback);
            installed = true;
            sort(field(registration, registrationType, "tooltipCollectedCallback"));
        } catch (Throwable ignored) {
            // No Jade, a different Jade build or a changed API: standalone play is unaffected.
        }
    }

    private static void collected(Object tooltip, Object accessor, Class<?> blockType,
                                  Class<?> tooltipType, Class<?> voxelType) {
        if (!blockType.isInstance(accessor)) return;
        Object target = call(accessor, "getBlock");
        if (!(target instanceof Block block)) return;
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
        if (id == null || !"powdercraft".equals(id.getNamespace())) return;
        String path = id.getPath();
        boolean container = isVoxelContainer(path);
        if (!container) {
            // Only speak up when the block has no proper translated name. Otherwise this line just
            // duplicates the tooltip title with a "Powdercraft:" prefix on every single block.
            Component shown = block.getName();
            if (shown.getString().equals(block.getDescriptionId())) {
                String nice = path.replace('_', ' ');
                line(tooltip, tooltipType, "Powdercraft: " + nice, ChatFormatting.GOLD);
            }
        }
        if (voxelType == null) {
            if (container) line(tooltip, tooltipType, "Voxels: empty", ChatFormatting.GRAY);
            return;
        }
        Object be = call(accessor, "getBlockEntity");
        if (!voxelType.isInstance(be)) {
            if (container) line(tooltip, tooltipType, "Voxels: empty", ChatFormatting.GRAY);
            return;
        }
        // Recognize any voxel-holding block entity, not just hardcoded containers.
        Object cells = field(be, voxelType, "c");
        if (cells instanceof short[] data) {
            voxelLines(tooltip, tooltipType, data);
            return;
        }
        if (cells instanceof byte[] data) {
            short[] wide = new short[data.length];
            for (int i = 0; i < data.length; i++) wide[i] = (short) (data[i] & 0xFF);
            voxelLines(tooltip, tooltipType, wide);
            return;
        }
        // Changed BE layout: still report a count if the old API survives, otherwise stay quiet.
        int remaining = number(call(be, "remainingVoxels"));
        if (remaining > 0) {
            line(tooltip, tooltipType, "Voxels: " + remaining + " / " + VoxelSim.SIZE, ChatFormatting.GREEN);
        } else if (container) {
            line(tooltip, tooltipType, "Voxels: empty", ChatFormatting.GRAY);
        }
    }

    /** Counts non-zero voxel ids in the client's c and reports every element present. */
    private static void voxelLines(Object tooltip, Class<?> type, short[] data) {
        int total;
        synchronized (COUNTS) {
            Arrays.fill(COUNTS, 0);
            total = 0;
            for (short b : data) {
                int voxel = b;
                if (voxel == 0) continue;
                total++;
                if (voxel < COUNTS.length) COUNTS[voxel]++;
            }
            if (total == 0) {
                line(tooltip, type, "Voxels: empty", ChatFormatting.GRAY);
                return;
            }
            line(tooltip, type, "Voxels: " + total + " / " + VoxelSim.SIZE, ChatFormatting.GREEN);
            int shown = 0;
            for (int voxel = 1; voxel < COUNTS.length; voxel++) {
                int n = COUNTS[voxel];
                if (n <= 0) continue;
                // Keep the tooltip a sane size: a mixed pile can hold dozens of element types and
                // Jade's box then overflows the screen.
                if (shown >= 8) {
                    line(tooltip, type, "+ more elements", ChatFormatting.DARK_GRAY);
                    break;
                }
                shown++;
                line(tooltip, type, label(voxel) + " x" + n, colorFor(voxel));
            }
        }
    }

    /** Only these blocks hold the voxel grid; everything else must never be reported as empty. */
    private static boolean isVoxelContainer(String path) {
        return "gravity_anti_well".equals(path) || "explosion_chamber".equals(path) || "dust".equals(path);
    }

    private static String label(int voxel) {
        String known = LABELS.get(voxel);
        if (known != null) return known;
        String name;
        try { name = Voxels.name(voxel); }
        catch (Throwable ignored) { return "Voxel #" + voxel; }
        if (name == null || name.isEmpty()) return "Voxel #" + voxel;
        return humanise(name);
    }

    /** Turn ids such as "snow_element" or "coal_dust" into readable tooltip labels. */
    private static String humanise(String raw) {
        String s = raw.endsWith("_element") ? raw.substring(0, raw.length() - 8) : raw;
        s = s.replace('_', ' ');
        if (s.isEmpty()) return raw;
        StringBuilder out = new StringBuilder(s.length());
        boolean upper = true;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            out.append(upper ? Character.toUpperCase(ch) : ch);
            upper = ch == ' ';
        }
        return out.toString();
    }

    private static ChatFormatting colorFor(int voxel) {
        try {
            return switch (Voxels.kind(voxel)) {
                case POWDER -> ChatFormatting.YELLOW;
                case LIQUID -> ChatFormatting.AQUA;
                case GAS -> ChatFormatting.LIGHT_PURPLE;
                case STATIC -> ChatFormatting.GOLD;
                default -> ChatFormatting.GRAY;
            };
        } catch (Throwable ignored) {
            return ChatFormatting.GRAY;
        }
    }

    private static void line(Object tooltip, Class<?> tooltipType, String text, ChatFormatting color) {
        Component styled = PowdercraftFonts.colored(text, color);
        try {
            Method add = tooltipType.getMethod("add", Component.class);
            add.invoke(tooltip, styled);
        } catch (Throwable ignored) {
            call(tooltip, "add", new Class<?>[]{Component.class}, styled);
        }
    }

    private static Object call(Object target, String name) {
        return call(target, name, new Class<?>[0]);
    }

    private static Object call(Object target, String name, Class<?>[] params, Object... args) {
        if (target == null) return null;
        try { return target.getClass().getMethod(name, params).invoke(target, args); }
        catch (Throwable ignored) { return null; }
    }

    private static Object invokeStatic(Class<?> owner, String name) {
        try { return owner.getMethod(name).invoke(null); }
        catch (Throwable ignored) { return null; }
    }

    private static Object field(Object target, Class<?> owner, String name) {
        try {
            Field f = owner.getField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (Throwable ignored) {}
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            try {
                Field f = type.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static int number(Object value) {
        return value instanceof Number n ? n.intValue() : -1;
    }

    private static void sort(Object callbacks) {
        if (callbacks == null) return;
        try { callbacks.getClass().getMethod("sort").invoke(callbacks); return; } catch (Throwable ignored) {}
        for (Class<?> type = callbacks.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            try {
                Method m = type.getDeclaredMethod("sort");
                m.setAccessible(true);
                m.invoke(callbacks);
                return;
            } catch (Throwable ignored) {}
        }
    }
}
