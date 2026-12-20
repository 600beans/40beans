package com.powdercraft.compat;

import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Method;
import java.util.Optional;

/** Soft JEI hook (no compile dependency). Lets P-key inspect work while hovering JEI ingredients. */
public final class JeiCompat {
    private JeiCompat() {}

    public static ItemStack getHoveredStack() {
        try {
            Object runtime = getRuntime();
            if (runtime != null) {
                // Common JEI 1.20.1 overlays/guis
                ItemStack st;
                st = extractFrom(runtime, "getIngredientListOverlay");
                if (!st.isEmpty()) return st;
                st = extractFrom(runtime, "getBookmarkOverlay");
                if (!st.isEmpty()) return st;
                st = extractFromObject(invokeNoArg(runtime, "getRecipesGui"));
                if (!st.isEmpty()) return st;

                // Fallback: probe any no-arg method that looks overlay/gui-like.
                for (Method m : runtime.getClass().getMethods()) {
                    if (m.getParameterCount() != 0) continue;
                    String n = m.getName().toLowerCase();
                    if (!n.contains("overlay") && !n.contains("gui") && !n.contains("screen")) continue;
                    try {
                        Object o = m.invoke(runtime);
                        st = extractFromObject(o);
                        if (!st.isEmpty()) return st;
                    } catch (Throwable ignored) {}
                }
            }

            // Fallback: inspect current screen directly (RecipesGui or other JEI screens).
            Object screen = net.minecraft.client.Minecraft.getInstance().screen;
            ItemStack st = extractFromObject(screen);
            if (!st.isEmpty()) return st;
            if (screen != null) {
                for (Method m : screen.getClass().getMethods()) {
                    if (m.getParameterCount() != 0) continue;
                    String n = m.getName().toLowerCase();
                    if (!n.contains("ingredient") && !n.contains("focus") && !n.contains("under")) continue;
                    try {
                        Object o = m.invoke(screen);
                        ItemStack got = unwrapOptionalIngredient(o);
                        if (!got.isEmpty()) return got;
                        got = unwrapItemStackLike(o);
                        if (!got.isEmpty()) return got;
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {
        }
        return ItemStack.EMPTY;
    }

    private static Object getRuntime() {
        // JEI 15+ common path
        try {
            Class<?> internal = Class.forName("mezz.jei.common.Internal");
            try {
                Method getRuntime = internal.getMethod("getRuntime");
                Object r = getRuntime.invoke(null);
                if (r != null) return r;
            } catch (Throwable ignored) {}
            try {
                Method getJeiRuntime = internal.getMethod("getJeiRuntime");
                Object r = getJeiRuntime.invoke(null);
                if (r != null) return r;
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}

        // Some distributions expose a static runtime holder
        try {
            Class<?> jei = Class.forName("mezz.jei.api.runtime.JeiRuntime");
            Method getInstance = jei.getMethod("getInstance");
            Object r = getInstance.invoke(null);
            if (r != null) return r;
        } catch (Throwable ignored) {}
        return null;
    }

    private static ItemStack extractFrom(Object runtime, String getter) {
        return extractFromObject(invokeNoArg(runtime, getter));
    }

    private static ItemStack extractFromObject(Object obj) {
        if (obj == null) return ItemStack.EMPTY;
        // Direct ingredient under mouse
        ItemStack st = unwrapOptionalIngredient(invokeNoArg(obj, "getIngredientUnderMouse"));
        if (!st.isEmpty()) return st;
        // Some overlays expose item stack helper
        st = unwrapItemStackLike(invokeNoArg(obj, "getItemStackUnderMouse"));
        if (!st.isEmpty()) return st;
        // Recipes GUI may expose focused stacks in different names
        st = unwrapOptionalIngredient(invokeNoArg(obj, "getIngredientUnderMouse", 1));
        if (!st.isEmpty()) return st;
        return ItemStack.EMPTY;
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeNoArg(Object target, String name, int dummy) {
        // try any method with that name and 0 args via declared scan
        if (target == null) return null;
        for (Method m : target.getClass().getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == 0) {
                try { return m.invoke(target); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static ItemStack unwrapItemStackLike(Object obj) {
        if (obj instanceof ItemStack st) return st;
        if (obj instanceof Optional<?> optional) {
            Object v = optional.orElse(null);
            if (v instanceof ItemStack st) return st;
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack unwrapOptionalIngredient(Object opt) {
        if (opt == null) return ItemStack.EMPTY;
        try {
            Object typed = opt;
            if (opt instanceof Optional<?> optional) {
                if (optional.isEmpty()) return ItemStack.EMPTY;
                typed = optional.get();
            }
            if (typed == null) return ItemStack.EMPTY;

            // ITypedIngredient#getIngredient()
            try {
                Method getIngredient = typed.getClass().getMethod("getIngredient");
                Object ing = getIngredient.invoke(typed);
                ItemStack st = unwrapItemStackLike(ing);
                if (!st.isEmpty()) return st;
                // sometimes ingredient is wrapped/cheat helper; try getItemStack on it
                if (ing != null) {
                    try {
                        Method gis = ing.getClass().getMethod("getItemStack");
                        st = unwrapItemStackLike(gis.invoke(ing));
                        if (!st.isEmpty()) return st;
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}

            // ITypedIngredient#getItemStack() (optional/stack)
            try {
                Method getItemStack = typed.getClass().getMethod("getItemStack");
                Object ing = getItemStack.invoke(typed);
                ItemStack st = unwrapItemStackLike(ing);
                if (!st.isEmpty()) return st;
            } catch (Throwable ignored) {}

            // direct ItemStack
            ItemStack direct = unwrapItemStackLike(typed);
            if (!direct.isEmpty()) return direct;
        } catch (Throwable ignored) {}
        return ItemStack.EMPTY;
    }
}
