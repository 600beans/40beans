package com.powdercraft.screen;

import com.powdercraft.client.PowdercraftFonts;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/** Hand-drawn, furnace-style panel: exactly two element slots and no item output. */
public class HeatChamberScreen extends AbstractContainerScreen<HeatChamberMenu> {
    private static final int CYAN = 0xFF00D4FF;
    private static final int ORANGE = 0xFFFF9A2E;
    private static final int DIM = 0xFF7AA0B8;

    public HeatChamberScreen(HeatChamberMenu menu, Inventory player, Component title) {
        super(menu, player, title);
        this.imageWidth = 176;
        this.imageHeight = 166;
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        int x = leftPos;
        int y = topPos;

        g.fill(x + 3, y + 4, x + imageWidth + 3, y + imageHeight + 4, 0x88000000);
        g.fill(x, y, x + imageWidth, y + imageHeight, 0xF0080D14);
        frame(g, x, y, x + imageWidth, y + imageHeight, 0xFF2B5D82);
        frame(g, x + 1, y + 1, x + imageWidth - 1, y + imageHeight - 1, 0x80406080);

        // Two input sockets, matching the menu's slot coordinates. The boxes are deliberately bright:
        // this machine has no item output, so the only interactive squares must be unmistakable.
        slotFrame(g, x + 50, y + 32);
        slotFrame(g, x + 104, y + 32);
        g.drawString(font, PowdercraftFonts.text("INPUT 1"), x + 53, y + 19, CYAN, false);
        g.drawString(font, PowdercraftFonts.text("INPUT 2"), x + 107, y + 19, CYAN, false);

        int burn = menu.burnLeft();
        int total = menu.burnTotal();
        int progress = total > 0 ? Math.round(100.0F * (total - burn) / total) : 0;
        bar(g, x + 38, y + 68, 100, 10, progress, ORANGE);

        int fe = Math.max(0, menu.energy());
        int charge = Math.min(100, fe / 1000);
        bar(g, x + 38, y + 84, 100, 8, charge, CYAN);
        g.drawString(font, PowdercraftFonts.text("FE " + fe), x + 38, y + 95, CYAN, false);
        g.drawString(font, PowdercraftFonts.text("Two violent elements -> FE. No item output."),
                x + 12, y + 110, DIM, false);
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        Component title = PowdercraftFonts.styled(getTitle());
        g.drawString(font, title, imageWidth / 2 - font.width(title) / 2, 6, CYAN, false);
        if (menu.burning()) {
            g.drawString(font, PowdercraftFonts.text("Reacting"), 38, 56, ORANGE, false);
        }
    }

    private static void slotFrame(GuiGraphics g, int x, int y) {
        g.fill(x - 3, y - 3, x + 23, y + 23, 0xFF0A1119);
        frame(g, x - 3, y - 3, x + 23, y + 23, CYAN);
        g.fill(x - 1, y - 1, x + 21, y + 21, 0xFF1C2733);
        frame(g, x - 1, y - 1, x + 21, y + 21, 0xFF63B7D2);
        // Corner tabs make each square read as a socket even when an element item fills the middle.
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
