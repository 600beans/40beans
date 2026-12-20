package com.powdercraft.client;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
/**
 * Text helpers. Every surface now uses the vanilla Minecraft font, including the Atomizer picker
 * and the coloured Jade readouts. Components and styles exist on both sides, so these helpers
 * remain side-neutral.
 */
public final class PowdercraftFonts {

    private PowdercraftFonts() {}

    /** Vanilla-styled literal text. */
    public static MutableComponent text(String text) {
        return Component.literal(text);
    }

    /** Vanilla-styled translated text. */
    public static MutableComponent translate(String key, Object... args) {
        return Component.translatable(key, args);
    }

    /** Returns an unmodified copy; callers can still apply ordinary colours themselves. */
    public static MutableComponent styled(Component component) {
        return component.copy();
    }

    /** Coloured Jade readout text: vanilla font, colour only. */
    public static MutableComponent colored(String text, ChatFormatting color) {
        return Component.literal(text).withStyle(color);
    }
}
