package com.powdercraft.client;

import net.minecraft.client.Minecraft;

/** Client entry point for the debug stick: opens the live config slider panel. */
public final class DebugMenu {
    private DebugMenu() {}

    public static void open() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) mc.setScreen(new SettingsScreen(null, true));
    }
}
