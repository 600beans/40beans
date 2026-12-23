package com.powdercraft.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import org.lwjgl.glfw.GLFW;

public final class Keys {
    public static final KeyMapping BIGGER = new KeyMapping("key.powdercraft.brush_bigger",
            InputConstants.KEY_RBRACKET, "key.categories.powdercraft");
    public static final KeyMapping SMALLER = new KeyMapping("key.powdercraft.brush_smaller",
            InputConstants.KEY_LBRACKET, "key.categories.powdercraft");
    /** "=" clears loose particles around the player. */
    public static final KeyMapping CLEAR = new KeyMapping("key.powdercraft.clear_particles",
            GLFW.GLFW_KEY_EQUAL, "key.categories.powdercraft");
    /** "." advances a paused simulation by one tick. */
    public static final KeyMapping STEP = new KeyMapping("key.powdercraft.step_simulation",
            GLFW.GLFW_KEY_PERIOD, "key.categories.powdercraft");
    /** Unbound by default so players can pick their own key in Options > Controls > Key Binds. */
    public static final KeyMapping PAUSE = new KeyMapping("key.powdercraft.toggle_pause",
            GLFW.GLFW_KEY_UNKNOWN, "key.categories.powdercraft");
    /** Middle mouse: lock/unlock the mid-air paint range so the scroll wheel stays on the hotbar. */
    public static final KeyMapping RANGE_LOCK = new KeyMapping("key.powdercraft.range_lock",
            InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, "key.categories.powdercraft");
    /** Hold/press P on a Powdercraft item to open element info (Ponder/guide style). */
    public static final KeyMapping INFO = new KeyMapping("key.powdercraft.info",
            GLFW.GLFW_KEY_P, "key.categories.powdercraft");
    /** TEMPORARY diagnostic on/off (see RenderDebug): reports only, no overlay controls. */
    public static final KeyMapping DIAG_TOGGLE = new KeyMapping("key.powdercraft.diag_toggle",
            GLFW.GLFW_KEY_F8, "key.categories.powdercraft");

    private Keys() {}
}
