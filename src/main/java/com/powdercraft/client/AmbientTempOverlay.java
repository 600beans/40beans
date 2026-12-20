package com.powdercraft.client;

import com.powdercraft.PowderConfig;
import com.powdercraft.block.VoxelBlockEntity;
import com.powdercraft.item.PowderWandItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;

/**
 * Small thermometer in the corner of the HUD while the Powder Wand is held: the average temperature of
 * the voxels around the player, i.e. how hot the air they are standing in actually is.
 */
public final class AmbientTempOverlay implements IGuiOverlay {

    /** Cached reading, refreshed a few times a second by {@link ClientEvents}. */
    private static volatile float cached = 22.0F;

    public AmbientTempOverlay() {}

    public static float cached() {
        return cached;
    }

    /** Samples the voxels near the player and updates the cached reading. Called from the client tick. */
    public static void refresh(Minecraft mc) {
        Player player = mc.player;
        Level level = mc.level;
        if (player == null || level == null) {
            cached = PowderConfig.ambientTemp();
            return;
        }
        BlockPos base = player.blockPosition();
        double sum = 0.0D;
        int n = 0;
        for (BlockPos p : BlockPos.betweenClosed(base.offset(-5, -3, -5), base.offset(5, 3, 5))) {
            BlockEntity be = level.getBlockEntity(p);
            if (!(be instanceof VoxelBlockEntity vb)) continue;
            for (int i = 0; i < vb.c.length; i++) {
                if (vb.c[i] == 0) continue;
                sum += vb.t[i];
                n++;
            }
        }
        cached = n == 0 ? PowderConfig.ambientTemp() : (float) (sum / n);
    }

    private static boolean holdsWand(Player player) {
        return player.getMainHandItem().getItem() instanceof PowderWandItem
                || player.getOffhandItem().getItem() instanceof PowderWandItem;
    }

    /** Blue (cold) through white to red (glowing), with a little slack either side of room temperature. */
    private static int tempColor(float t) {
        if (t < 22.0F) {
            float k = Math.min(1.0F, (22.0F - t) / 60.0F);
            return lerpColor(0xFFD8D8D8, 0xFF4A8CFF, k);
        }
        float k = Math.min(1.0F, (t - 22.0F) / 900.0F);
        return k < 0.5F ? lerpColor(0xFFD8D8D8, 0xFFFF9A3A, k * 2.0F)
                : lerpColor(0xFFFF9A3A, 0xFFFF3A2A, (k - 0.5F) * 2.0F);
    }

    private static int lerpColor(int a, int b, float k) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int r = (int) (ar + (br - ar) * k);
        int g = (int) (ag + (bg - ag) * k);
        int bl = (int) (ab + (bb - ab) * k);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    /** Draws a little thermometer plus a temperature readout. */
    private static void thermometer(GuiGraphics g, int x, int y, float temp) {
        int ink = 0xFF202020;
        int track = 0xFFBFBFBF;
        int col = tempColor(temp);
        // glass tube
        g.fill(x + 4, y, x + 10, y + 1, ink);
        g.fill(x + 3, y + 1, x + 4, y + 12, ink);
        g.fill(x + 10, y + 1, x + 11, y + 12, ink);
        g.fill(x + 4, y + 11, x + 10, y + 12, ink);
        g.fill(x + 5, y + 2, x + 9, y + 11, track);
        // mercury: 0 °C at the bottom, 1200 °C at the top of the scale
        float frac = Math.max(0.0F, Math.min(1.0F, temp / 1200.0F));
        int height = Math.round(9 * frac) + 1;
        g.fill(x + 5, y + 11 - height, x + 9, y + 11, col);
        // bulb
        g.fill(x + 2, y + 11, x + 12, y + 17, ink);
        g.fill(x + 3, y + 12, x + 11, y + 16, col);
        // tick marks
        g.fill(x + 12, y + 3, x + 13, y + 4, ink);
        g.fill(x + 12, y + 7, x + 13, y + 8, ink);
    }

    @Override
    public void render(ForgeGui gui, GuiGraphics graphics, float partialTick, int screenWidth, int screenHeight) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.options.hideGui || mc.screen != null) return;
        if (!holdsWand(player)) return;

        float temp = cached;
        int x = screenWidth / 2 - 91;
        // sit clear above the hotbar so the PAUSED / range lines never collide with the hotbar slots
        int y = screenHeight - 62;
        thermometer(graphics, x, y, temp);

        String label = ClientSimState.showFahrenheit
                ? (Math.round(temp * 9.0F / 5.0F + 32.0F) + " F")
                : (Math.round(temp) + " C");
        String mood = temp >= 600 ? "molten" : temp >= 200 ? "hot" : temp <= 0 ? "freezing"
                : temp < 15 ? "cold" : temp <= 30 ? "ambient" : "warm";
        graphics.drawString(mc.font, PowdercraftFonts.text(label), x + 16, y + 1, tempColor(temp), true);
        graphics.drawString(mc.font, PowdercraftFonts.text(mood), x + 16, y + 10, 0xFF9A9A9A, false);

        // paused state + paint range, right under the thermometer
        int lineY = y + 19;
        if (ClientSimState.paused) {
            graphics.drawString(mc.font, PowdercraftFonts.text("PAUSED"), x + 1, lineY, 0xFFFFC040, true);
            lineY += 9;
        }
        int range = ClientSimState.distance;
        if (range != 0 || ClientSimState.distanceLocked) {
            graphics.drawString(mc.font, PowdercraftFonts.text("range " + range
                            + (range < 0 ? " (eggshell)" : "")
                            + (ClientSimState.distanceLocked ? " \u25c0 locked" : "")),
                    x + 1, lineY, ClientSimState.distanceLocked ? 0xFFFFC040 : 0xFF60C0FF, false);
        }
    }
}
