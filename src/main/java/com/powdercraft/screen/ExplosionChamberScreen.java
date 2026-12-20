package com.powdercraft.screen;

import com.powdercraft.client.PowdercraftFonts;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/** Hand-drawn furnace-style panel with two charge slots, blast counter and operating hints. */
public class ExplosionChamberScreen extends AbstractContainerScreen<ExplosionChamberMenu> {
    private static final int CYAN = 0xFF00D4FF;
    private static final int ORANGE = 0xFFFF9A2E;
    private static final int RED = 0xFFFF6040;
    private static final int DIM = 0xFF7AA0B8;

    public ExplosionChamberScreen(ExplosionChamberMenu menu, Inventory player, Component title) {
        super(menu, player, title);
        this.imageWidth = 176;
        this.imageHeight = 166;
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        int x = leftPos, y = topPos;
        g.fill(x + 3, y + 4, x + imageWidth + 3, y + imageHeight + 4, 0x88000000);
        g.fill(x, y, x + imageWidth, y + imageHeight, 0xF0080D14);
        frame(g, x, y, x + imageWidth, y + imageHeight, 0xFF2B5D82);
        frame(g, x + 1, y + 1, x + imageWidth - 1, y + imageHeight - 1, 0x80406080);

        // Two real charge sockets, laid out exactly like the Heat Chamber's furnace-style inputs.
        slotFrame(g, x + 50, y + 32);
        slotFrame(g, x + 104, y + 32);
        g.drawString(font, PowdercraftFonts.text("CHARGE 1"), x + 53, y + 19, CYAN, false);
        g.drawString(font, PowdercraftFonts.text("CHARGE 2"), x + 107, y + 19, CYAN, false);

        int limit = menu.limit();
        int blasts = Math.min(limit, menu.blasts());
        int percent = limit > 0 ? 100 * blasts / limit : 0;
        bar(g, x + 38, y + 68, 100, 10, percent, menu.damaged() ? RED : ORANGE);
        g.drawString(font, PowdercraftFonts.text("Blasts: " + blasts + " / " + limit),
                x + 38, y + 80, menu.damaged() ? RED : CYAN, false);
        g.drawString(font, PowdercraftFonts.text(menu.damaged() ? "STATUS: DAMAGED" : "STATUS: SEALED"),
                x + 38, y + 92, menu.damaged() ? RED : CYAN, false);
        g.drawString(font, PowdercraftFonts.text("Two charges + spark, or pulse redstone."),
                x + 12, y + 106, DIM, false);
        g.drawString(font, PowdercraftFonts.text("Sneak + empty hand: clear   Ingot: repair"),
                x + 12, y + 118, DIM, false);
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        Component title = PowdercraftFonts.styled(getTitle());
        g.drawCenteredString(font, title, imageWidth / 2, 8, CYAN);
    }

    private static void slotFrame(GuiGraphics g, int x, int y) {
        g.fill(x - 3, y - 3, x + 23, y + 23, 0xFF0A1119);
        frame(g, x - 3, y - 3, x + 23, y + 23, CYAN);
        g.fill(x - 1, y - 1, x + 21, y + 21, 0xFF1C2733);
        frame(g, x - 1, y - 1, x + 21, y + 21, 0xFF63B7D2);
        g.fill(x - 4, y - 3, x - 2, y - 1, CYAN);
        g.fill(x + 22, y - 3, x + 24, y - 1, CYAN);
        g.fill(x - 4, y + 21, x - 2, y + 23, CYAN);
        g.fill(x + 22, y + 21, x + 24, y + 23, CYAN);
    }

    private static void bar(GuiGraphics g, int x, int y, int w, int h, int percent, int colour) {
        g.fill(x, y, x + w, y + h, 0xFF05080C);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0xFF17222C);
        int filled = Math.max(0, Math.min(w - 2, w * percent / 100));
        if (filled > 0) g.fill(x + 1, y + 1, x + 1 + filled, y + h - 1, colour);
    }

    private static void frame(GuiGraphics g, int x0, int y0, int x1, int y1, int colour) {
        g.fill(x0, y0, x1, y0 + 1, colour);
        g.fill(x0, y1 - 1, x1, y1, colour);
        g.fill(x0, y0, x0 + 1, y1, colour);
        g.fill(x1 - 1, y0, x1, y1, colour);
    }
}
