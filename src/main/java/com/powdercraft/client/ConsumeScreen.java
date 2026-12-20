package com.powdercraft.client;

import com.powdercraft.PowderConfig;
import com.powdercraft.block.ConsumeLogic;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.List;

/** Interface for eating a chosen number of a selected voxel element in dust fields and chambers. */
public final class ConsumeScreen extends Screen {
    private static final int CYAN = 0xFF00D4FF;
    private static final int DIM = 0xFF7AA0B8;

    private final BlockPos block;
    private final List<ConsumeLogic.Entry> options = new ArrayList<>();
    private EditBox countBox;
    private int scroll;
    private String draftCount = "10";

    public ConsumeScreen(BlockPos block) {
        super(PowdercraftFonts.translate("screen.powdercraft.consume"));
        this.block = block.immutable();
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    protected void init() {
        options.clear();
        if (minecraft != null && minecraft.level != null) {
            options.addAll(ConsumeLogic.options(minecraft.level, block));
        }
        scroll = Mth.clamp(scroll, 0, Math.max(0, options.size() - 1));
        rebuildConsumeWidgets();
    }

    private void rebuildConsumeWidgets() {
        clearWidgets();
        int panelH = panelHeight();
        int cx = width / 2, top = height / 2 - panelH / 2;

        countBox = new EditBox(font, cx - 70, top + 30, 140, 20,
                PowdercraftFonts.text("Voxels per bite"));
        countBox.setValue(draftCount);
        countBox.setMaxLength(6);
        countBox.setFilter(s -> s.isEmpty() || s.chars().allMatch(Character::isDigit));
        countBox.setResponder(s -> draftCount = s);
        addRenderableWidget(countBox);

        if (options.isEmpty()) {
            addRenderableWidget(Button.builder(PowdercraftFonts.text("Nothing to consume here"),
                    b -> onClose()).pos(cx - 80, top + 64).size(160, 20).build());
        } else {
            int rows = rowsPerPage(panelH);
            for (int row = 0; row < rows; row++) {
                int idx = scroll + row;
                if (idx >= options.size()) break;
                ConsumeLogic.Entry entry = options.get(idx);
                String count = entry.count() > 9999 ? (entry.count() / 1000) + "k" : String.valueOf(entry.count());
                String eatLabel = fitText("Eat " + count + "x " + entry.label(), 232);
                addRenderableWidget(Button.builder(
                                PowdercraftFonts.text(eatLabel),
                                b -> {
                                    ConsumePacket.send(block, entry.id(), chosenCount());
                                    onClose();
                                })
                        .pos(cx - 120, top + 58 + row * 22).size(240, 20).build());
            }
        }
        addRenderableWidget(Button.builder(PowdercraftFonts.text("Close"),
                b -> onClose()).pos(cx - 40, top + panelH - 26).size(80, 20).build());
    }

    private int chosenCount() {
        int max = Math.max(1, PowderConfig.CONSUME_MAX_COUNT.get());
        try {
            return Math.max(1, Math.min(max, Integer.parseInt(draftCount.trim())));
        } catch (NumberFormatException e) {
            return 10;
        }
    }

    private int panelHeight() {
        return Math.min(300, Math.max(160, height - 40));
    }

    private int rowsPerPage(int panelH) {
        return Math.max(1, (panelH - 96) / 22);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (options.isEmpty()) return super.mouseScrolled(mouseX, mouseY, delta);
        int maxScroll = Math.max(0, options.size() - rowsPerPage(panelHeight()));
        int next = Mth.clamp(scroll - (delta > 0 ? 1 : -1), 0, maxScroll);
        if (next == scroll) return super.mouseScrolled(mouseX, mouseY, delta);
        scroll = next;
        rebuildConsumeWidgets();
        return true;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        Minecraft mc = minecraft;
        if (mc != null && mc.level != null) renderBackground(g);
        else g.fillGradient(0, 0, width, height, -1072689136, -804253680);

        int panelH = panelHeight();
        int x = width / 2 - 130, y = height / 2 - panelH / 2;
        g.fill(x + 3, y + 4, x + 263, y + panelH + 4, 0x88000000);
        g.fill(x, y, x + 260, y + panelH, 0xF0080D14);
        frame(g, x, y, x + 260, y + panelH);

        net.minecraft.client.gui.Font f = font != null ? font
                : (minecraft != null ? minecraft.font : null);
        if (f != null) {
            g.drawCenteredString(f, getTitle(), width / 2, y + 8, CYAN);
            g.drawCenteredString(f, PowdercraftFonts.text("Set an amount, then click an element to eat."),
                    width / 2, y + 20, DIM);
            if (!options.isEmpty()) {
                g.drawCenteredString(f, PowdercraftFonts.text("Eats from the center. Scroll for more."),
                        width / 2, y + 52, DIM);
            }
        }
        super.render(g, mouseX, mouseY, partialTick);
    }

    /** Trims a button caption with an ellipsis so long element names cannot spill out of the panel. */
    private String fitText(String text, int maxWidth) {
        net.minecraft.client.gui.Font f = font != null ? font
                : (minecraft != null ? minecraft.font : null);
        if (f == null || f.width(text) <= maxWidth) return text;
        String dots = "...";
        int dotsW = f.width(dots);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            if (f.width(out.toString() + text.charAt(i)) + dotsW > maxWidth) break;
            out.append(text.charAt(i));
        }
        return out + dots;
    }

    private static void frame(GuiGraphics g, int x0, int y0, int x1, int y1) {
        int colour = 0xFF2B5D82;
        g.fill(x0, y0, x1, y0 + 1, colour);
        g.fill(x0, y1 - 1, x1, y1, colour);
        g.fill(x0, y0, x0 + 1, y1, colour);
        g.fill(x1 - 1, y0, x1, y1, colour);
    }
}
