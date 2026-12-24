package com.powdercraft.client;

import com.powdercraft.block.Voxels;
import com.powdercraft.item.WandPalette;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Atomizer palette: more specific columns, a bottom horizontal scroll bar, and an undo button.
 * Icons stay centred in their cells; wand NBT still uses the stable flat index.
 */
public class WandScreen extends Screen {
    private static final int CELL = 36;          // icon box
    private static final int LABEL_H = 9;        // small element name under the icon
    private static final int ROW_H = CELL + LABEL_H;
    private static final int ROW_STEP = ROW_H + 4; // row + gap (PAD is horizontal)
    private static final int COL_W = 70;
    private static final int PAD = 4;
    private static final int HEADER = 16;
    private static final int TOP_BAR = 18;
    private static final int PANEL_PAD = 7;
    private static final int BUTTON_W = 52;
    private static final int TAB_H = 16;
    private static final int TAB_GAP = 2;
    private static final int CYAN = 0xFF00D4FF;
    private static final int DIM = 0xFF7AA0B8;

    private int selFlat;
    /** Category shown in the grid; the bottom tabs set it. */
    private int activeCat;
    private int rowScroll;
    private int maxRowScroll;
    private int tabHover = -1;
    private boolean settingsHover;
    private boolean pauseHover;
    private boolean stepHover;
    private boolean undoHover;
    private boolean searchHover;
    private boolean searchOpen;
    private EditBox searchBox;
    // uses ClientSimState.showFahrenheit so the HUD gauge follows the same toggle.
    private boolean tempHover;
    private boolean bgHover;
    private WandPalette.Entry hovered;
    private long openMillis;
    private final java.util.Map<Integer, String> labelCache = new java.util.HashMap<>();
    private final java.util.Map<Integer, Component> tabText = new java.util.HashMap<>();
    private final List<int[]> tabRects = new ArrayList<>();
    /** One baked atlas of every element icon: a single texture bind for the whole grid. */
    private net.minecraft.resources.ResourceLocation iconAtlasId;
    private static final int ATLAS_COLS = 32;
    private static final int ATLAS_ICON = 16;
    private static final int ATLAS_SIZE = ATLAS_COLS * ATLAS_ICON;
    private long tabLayoutKey = Long.MIN_VALUE;
    private int cachedTabRows = 1;
    private int cachedTabRowsKey = -1;
    private List<WandPalette.DisplayCategory> searchCache;
    private String searchQuery;

    public WandScreen(int currentFlatIndex) {
        super(PowdercraftFonts.translate("screen.powdercraft.wand"));
        int total = WandPalette.flat().size();
        selFlat = Math.max(0, Math.min(currentFlatIndex, total));
        activeCat = categoryOf(selFlat);
        openMillis = System.currentTimeMillis();
    }

    /** Index of the display category holding a flat palette slot (0 when not found). */
    private static int categoryOf(int flat) {
        List<WandPalette.DisplayCategory> dc = WandPalette.displayCats();
        for (int i = 0; i < dc.size(); i++) {
            for (WandPalette.Entry e : dc.get(i).elements()) {
                if (e.index() == flat) return i;
            }
        }
        return 0;
    }

    @Override
    protected void init() {
        super.init();
        int px = panelX(), py = panelY(), pw = panelW();
        int bw = buttonW();
        int sx = px + pw - 8 - bw;
        int qx = sx - bw - 4;
        int stx = qx - bw - 4;
        int ux = stx - bw - 4;
        int tempX = ux - bw - 4;
        int searchX = tempX - bw - 4;
        searchBox = new EditBox(font, searchX, py + 2, bw, TOP_BAR - 4, Component.literal("Search"));
        searchBox.setMaxLength(64);
        searchBox.setVisible(searchOpen);
        searchBox.setFocused(searchOpen);
        searchBox.setHint(Component.literal("Search..."));
        addRenderableWidget(searchBox);
    }

    private List<WandPalette.DisplayCategory> cats() {
        if (!searchOpen || searchBox == null) return WandPalette.displayCats();
        String q = searchBox.getValue().trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return WandPalette.displayCats();
        // Re-running the scan on every call made typing rebuild the result list dozens of times
        // per frame. Cache it against the current query instead.
        if (searchCache != null && q.equals(searchQuery)) return searchCache;
        List<WandPalette.Entry> matches = new ArrayList<>();
        List<java.util.function.Supplier<Block>> flat = WandPalette.flat();
        // Search the same canonical entries the picker shows, so legacy aliases and hidden blocks
        // (duplicate slots, old wall barriers, Dusty) never produce a second confusing result.
        java.util.LinkedHashSet<Integer> visible = new java.util.LinkedHashSet<>();
        for (WandPalette.DisplayCategory dc : WandPalette.displayCats()) {
            for (WandPalette.Entry entry : dc.elements()) visible.add(entry.index());
        }
        for (int i : visible) {
            if (i < 0 || i >= flat.size()) continue;
            java.util.function.Supplier<Block> b = flat.get(i);
            int vid = com.powdercraft.block.Voxels.idOf(b.get());
            if (vid == com.powdercraft.block.Voxels.DUSTY) continue;
            String name = b.get().getName().getString().toLowerCase(Locale.ROOT);
            String id = vid > 0 ? com.powdercraft.block.Voxels.name(vid) : "";
            if (name.contains(q) || (id != null && id.toLowerCase(Locale.ROOT).contains(q))) {
                matches.add(new WandPalette.Entry(i, b));
            }
        }
        searchQuery = q;
        searchCache = List.of(new WandPalette.DisplayCategory("Search", 0xFF80D0FF, matches));
        return searchCache;
    }

    private List<WandPalette.DisplayCategory> baseCats() { return WandPalette.displayCats(); }

    private boolean searching() {
        return searchOpen && searchBox != null && !searchBox.getValue().trim().isEmpty();
    }

    /** The one category drawn in the grid right now (search results win while searching). */
    private WandPalette.DisplayCategory shownCat() {
        List<WandPalette.DisplayCategory> list = searching() ? cats() : baseCats();
        if (list.isEmpty()) return null;
        if (!searching()) activeCat = Mth.clamp(activeCat, 0, list.size() - 1);
        return list.get(searching() ? 0 : activeCat);
    }

    private static int totalElements() { return WandPalette.flat().size(); }

    private int gridCols() {
        int usable = panelW() - PANEL_PAD * 2;
        return Math.max(1, usable / (COL_W + PAD));
    }

    private int maxRows() {
        WandPalette.DisplayCategory cat = shownCat();
        return cat == null ? 1 : Math.max(1, cat.elements().size());
    }

    private int panelW() { return Math.max(240, Math.min(width - 12, 760)); }

    /** Six top-bar buttons must always fit inside the panel, even on very large GUI scales. */
    private int buttonW() {
        int fit = (panelW() - 14 - 5 * 4) / 6;
        return Math.max(24, Math.min(BUTTON_W, fit));
    }

    private boolean compactBar() { return buttonW() < 50; }

    private int panelH() { return Math.max(180, Math.min(height - 20, 460)); }

    private int panelX() { return (width - panelW()) / 2; }

    private int panelY() { return (height - panelH()) / 2; }

    private int gridTop() { return panelY() + PANEL_PAD + TOP_BAR + HEADER; }

    private String tabLabel(int i) {
        List<WandPalette.DisplayCategory> tabs = baseCats();
        return i >= tabs.size() ? "Erase" : tabs.get(i).label();
    }

    private int tabCount() { return baseCats().size() + 1; }

    private int tabWidth(String label) {
        int text = font == null ? label.length() * 6 : font.width(label);
        return text + 8;
    }

    private int tabRows() {
        int key = panelW() * 31 + tabCount();
        if (key == cachedTabRowsKey) return cachedTabRows;
        int usable = panelW() - PANEL_PAD * 2;
        int rowW = 0, rows = 1;
        for (int i = 0; i < tabCount(); i++) {
            int w = tabWidth(tabLabel(i)) + TAB_GAP;
            if (rowW > 0 && rowW + w > usable) { rows++; rowW = 0; }
            rowW += w;
        }
        cachedTabRowsKey = key;
        cachedTabRows = rows;
        return rows;
    }

    /** Flowing tab layout shared by drawing and hit-testing: x, y, w, h, index, labelWidth. */
    private void layoutTabs() {
        long key = ((long) panelX() << 40) ^ ((long) panelY() << 20)
                ^ ((long) panelW() * 31L) ^ ((long) panelH() * 131L) ^ tabCount();
        if (key == tabLayoutKey) return;
        tabLayoutKey = key;
        tabRects.clear();
        int x = panelX() + PANEL_PAD;
        int maxX = panelX() + panelW() - PANEL_PAD;
        int y = tabsTop();
        for (int i = 0; i < tabCount(); i++) {
            String label = tabLabel(i);
            int textW = font == null ? label.length() * 6 : font.width(label);
            int w = textW + 8;
            if (x + w > maxX && x > panelX() + PANEL_PAD) {
                x = panelX() + PANEL_PAD;
                y += TAB_H + TAB_GAP;
            }
            tabRects.add(new int[]{x, y, w, TAB_H, i, textW});
            x += w + TAB_GAP;
        }
    }

    private int tabsH() { return tabRows() * (TAB_H + TAB_GAP); }

    private int tabsTop() { return panelY() + panelH() - PANEL_PAD - tabsH() + TAB_GAP; }

    private int footerY() { return tabsTop() - 11; }

    private int viewportH() {
        return Math.max(ROW_STEP, panelH() - PANEL_PAD * 2 - TOP_BAR - HEADER - tabsH() - 14);
    }

    private void refreshScroll() {
        maxRowScroll = Math.max(0, maxRows() * ROW_STEP - viewportH());
        rowScroll = Mth.clamp(rowScroll, 0, maxRowScroll);
    }

    private int rowY(int row) { return gridTop() + row * ROW_STEP - rowScroll; }

    /** Grid cell position; icons are centred in the cell so labels share the same axis. */
    private int cellX(int col) { return panelX() + PANEL_PAD + col * (COL_W + PAD); }

    private int iconX(int col) { return cellX(col) + (COL_W - CELL) / 2; }

    private static void border(GuiGraphics g, int x0, int y0, int x1, int y1, int color) {
        g.fill(x0, y0, x1, y0 + 1, color);
        g.fill(x0, y1 - 1, x1, y1, color);
        g.fill(x0, y0, x0 + 1, y1, color);
        g.fill(x1 - 1, y0, x1, y1, color);
    }

    private static int alpha(int rgb, int a) { return (a << 24) | (rgb & 0x00FFFFFF); }

    private static int pastelRainbow(float t) {
        t = t - (float) Math.floor(t);
        float r = 0.72F + 0.28F * Mth.sin((float) (t * Math.PI * 2.0F));
        float gg = 0.72F + 0.28F * Mth.sin((float) ((t + 1.0F / 3.0F) * Math.PI * 2.0F));
        float b = 0.72F + 0.28F * Mth.sin((float) ((t + 2.0F / 3.0F) * Math.PI * 2.0F));
        int ri = Mth.clamp((int) (r * 255.0F), 0, 255);
        int gi = Mth.clamp((int) (gg * 255.0F), 0, 255);
        int bi = Mth.clamp((int) (b * 255.0F), 0, 255);
        return (ri << 16) | (gi << 8) | bi;
    }

    private static void rainbowChecker(GuiGraphics g, int x0, int y0, int x1, int y1, int cell) {
        cell = Math.max(cell, 24);
        for (int x = x0; x < x1; x += cell) {
            // The pastel hue depends only on the column, so evaluate it once per column instead
            // of once per checker cell.
            float t = (float) (x - x0) / (float) Math.max(1, x1 - x0);
            int rainbow = 0x66_000000 | pastelRainbow(t);
            for (int y = y0; y < y1; y += cell) {
                boolean black = (((x - x0) / cell) + ((y - y0) / cell) & 1) == 0;
                int color = black ? 0x55000000 : rainbow;
                g.fill(x, y, Math.min(x + cell, x1), Math.min(y + cell, y1), color);
            }
        }
    }

    /** Monochrome checker variant used by the Atomizer background switcher. */
    private static void whiteChecker(GuiGraphics g, int x0, int y0, int x1, int y1, int cell) {
        cell = Math.max(cell, 24);
        for (int y = y0; y < y1; y += cell) {
            cell = Math.max(cell, 24);
        for (int x = x0; x < x1; x += cell) {
                boolean light = ((((x - x0) / cell) + ((y - y0) / cell)) & 1) == 0;
                g.fill(x, y, Math.min(x + cell, x1), Math.min(y + cell, y1),
                        light ? 0xFFE8E8E8 : 0xFF9A9A9A);
            }
        }
    }

    private WandPalette.Entry entryAt(double mx, double my) {
        int bottom = gridTop() + viewportH();
        if (my < gridTop() || my >= bottom) return null;
        WandPalette.DisplayCategory cat = shownCat();
        if (cat == null) return null;
        int cols = gridCols();
        for (int e = 0; e < cat.elements().size(); e++) {
            int col = e % cols, rw = e / cols;
            int cx = cellX(col);
            int ey = rowY(rw);
            if (ey + ROW_H < gridTop() || ey > bottom) continue;
            if (mx >= cx && mx < cx + COL_W && my >= ey && my < ey + ROW_H) return cat.elements().get(e);
        }
        return null;
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        refreshScroll();
        int px = panelX(), py = panelY(), pw = panelW(), ph = panelH();

        float anim = Math.min(1.0F, (System.currentTimeMillis() - openMillis) / 140.0F);
        g.fill(0, 0, width, height, ((int) (0xB0 * anim)) << 24);
        g.fill(px + 3, py + 4, px + pw + 3, py + ph + 4, 0x99000000);
        g.fill(px, py, px + pw, py + ph, 0xF002060F);
        int bgMode = ClientSimState.atomizerBackground;
        if (bgMode == 2) {
            g.fill(px + 3, py + 3, px + pw - 3, py + ph - 3, 0xFF000000); // solid black
        } else if (bgMode == 1) {
            whiteChecker(g, px + 3, py + 3, px + pw - 3, py + ph - 3, 10);
            g.fill(px + 3, py + 3, px + pw - 3, py + ph - 3, 0x60101830); // keep text readable
        } else {
            rainbowChecker(g, px + 3, py + 3, px + pw - 3, py + ph - 3, 10);
            g.fill(px + 3, py + 3, px + pw - 3, py + ph - 3, 0x50101830); // slight blue tint, darker
        }
        border(g, px, py, px + pw, py + ph, 0xFF2B5D82);
        border(g, px + 2, py + 2, px + pw - 2, py + ph - 2, 0xFF14283A);
        g.fill(px + 3, py + 3, px + pw - 3, py + TOP_BAR, 0xEE050E1A);

        int buttonY = py + 2;
        int buttonH = TOP_BAR - 4;
        int bw = buttonW();
        boolean compact = compactBar();
        int sx = px + pw - 8 - bw;
        int qx = sx - bw - 4;
        int stx = qx - bw - 4;
        int ux = stx - bw - 4;
        int tempX = ux - bw - 4;
        int searchX = tempX - bw - 4;
        int bgX = searchX - bw - 4;
        // Only show the title when it will not run into the first button.
        if (bgX - (px + 8) > 64) {
            g.drawString(font, PowdercraftFonts.text("Atomizer"), px + 8, py + 4, CYAN, false);
        }

        settingsHover = hover(mx, my, sx, buttonY, bw, buttonH);
        button(g, sx, buttonY, bw, buttonH, compact ? "Set" : "Settings", settingsHover, CYAN);

        pauseHover = hover(mx, my, qx, buttonY, bw, buttonH);
        String pauseLabel = compact ? (ClientSimState.paused ? "Run" : "Hold")
                : (ClientSimState.paused ? "Resume" : "Pause");
        button(g, qx, buttonY, bw, buttonH, pauseLabel, pauseHover,
                ClientSimState.paused ? 0xFFFFC040 : 0xFF60C0FF);

        stepHover = hover(mx, my, stx, buttonY, bw, buttonH);
        button(g, stx, buttonY, bw, buttonH, compact ? "1t" : "Step", stepHover, 0xFF60C0FF);

        undoHover = hover(mx, my, ux, buttonY, bw, buttonH);
        button(g, ux, buttonY, bw, buttonH, compact ? "Undo" : "Undo type", undoHover, 0xFFFF9A2E);

        tempHover = hover(mx, my, tempX, buttonY, bw, buttonH);
        button(g, tempX, buttonY, bw, buttonH, ClientSimState.showFahrenheit ? (compact ? "F" : "Temp: F")
                : (compact ? "C" : "Temp: C"), tempHover, 0xFF90E0FF);

        searchHover = hover(mx, my, searchX, buttonY, bw, buttonH);
        if (searchOpen) {
            if (searchBox != null) {
                searchBox.setX(searchX);
                searchBox.setY(buttonY);
                searchBox.setWidth(bw);
                searchBox.setHeight(buttonH);
                searchBox.setVisible(true);
            }
        } else {
            if (searchBox != null) searchBox.setVisible(false);
            // magnifying glass icon button
            g.fill(searchX, buttonY, searchX + bw, buttonY + buttonH, searchHover ? 0xFF162838 : 0xFF0C1520);
            border(g, searchX, buttonY, searchX + bw, buttonY + buttonH, searchHover ? 0xFFFFFFFF : 0xFF80D0FF);
            int cx = searchX + bw / 2, cy = buttonY + buttonH / 2 - 1;
            border(g, cx - 4, cy - 4, cx + 4, cy + 4, searchHover ? 0xFFFFFFFF : 0xFF80D0FF);
            g.fill(cx + 3, cy + 3, cx + 7, cy + 4, searchHover ? 0xFFFFFFFF : 0xFF80D0FF);
            g.fill(cx + 4, cy + 4, cx + 8, cy + 5, searchHover ? 0xFFFFFFFF : 0xFF80D0FF);
        }

        // Background switcher: rainbow checker -> white checker -> solid black.
        bgHover = hover(mx, my, bgX, buttonY, bw, buttonH);
        g.fill(bgX, buttonY, bgX + bw, buttonY + buttonH, bgHover ? 0xFF162838 : 0xFF0C1520);
        border(g, bgX, buttonY, bgX + bw, buttonY + buttonH, bgHover ? 0xFFFFFFFF : 0xFF80D0FF);
        int dcx = bgX + bw / 2, dcy = buttonY + buttonH / 2 - 1;
        int ink = bgHover ? 0xFFFFFFFF : 0xFF80D0FF;
        border(g, dcx - 4, dcy - 3, dcx + 4, dcy + 3, ink);   // monitor frame
        g.fill(dcx - 2, dcy - 1, dcx + 2, dcy + 1, ink);       // screen
        g.fill(dcx - 1, dcy + 3, dcx + 1, dcy + 4, ink);       // neck
        g.fill(dcx - 3, dcy + 4, dcx + 3, dcy + 5, ink);       // stand

        hovered = null;
        tabHover = -1;
        int hy = py + PANEL_PAD + TOP_BAR;
        int gt = gridTop();
        int bottom = gt + viewportH();
        int clipLeft = px + 3, clipRight = px + pw - 3;

        WandPalette.DisplayCategory cat = shownCat();
        // Header for the one shown category.
        if (cat != null) {
            g.fill(px + PANEL_PAD, hy, px + pw - PANEL_PAD, gt - 1, alpha(cat.color(), 0x66));
            border(g, px + PANEL_PAD, hy, px + pw - PANEL_PAD, gt - 1, alpha(cat.color(), 0xFF));
            g.drawCenteredString(font, PowdercraftFonts.text(cat.label()), px + pw / 2, hy + 3, 0xFFFFFFFF);
        }

        g.enableScissor(clipLeft, hy, clipRight, bottom);
        if (cat != null) {
            int cols = gridCols();
            for (int e = 0; e < cat.elements().size(); e++) {
                int col = e % cols, rw = e / cols;
                int cx = cellX(col);
                int ey = rowY(rw);
                if (ey + ROW_H < gt || ey > bottom || cx + COL_W < clipLeft || cx > clipRight) continue;
                WandPalette.Entry entry = cat.elements().get(e);
                int ix = iconX(col);
                boolean sel = entry.index() == selFlat;
                boolean hov = mx >= cx && mx < cx + COL_W && my >= ey && my < ey + ROW_H;
                if (hov) hovered = entry;
                g.fill(ix, ey, ix + CELL, ey + CELL,
                        sel ? 0xFF1A2A18 : hov ? 0xFF182028 : 0xFF0C1018);
                if (sel || hov) {
                    border(g, ix, ey, ix + CELL, ey + CELL, sel ? 0xFFFFD040 : CYAN);
                }
                // One batched blit from a single baked atlas: no per-cell 3D item render (which
                // flushes the GUI buffer) and no per-element texture binds.
                ensureIconAtlas();
                int fi = entry.index();
                if (iconAtlasId != null && fi >= 0 && fi < ATLAS_COLS * ATLAS_COLS) {
                    g.blit(iconAtlasId, ix, ey, CELL, CELL,
                            (float) ((fi % ATLAS_COLS) * ATLAS_ICON),
                            (float) ((fi / ATLAS_COLS) * ATLAS_ICON),
                            ATLAS_ICON, ATLAS_ICON, ATLAS_SIZE, ATLAS_SIZE);
                }
                if (sel || hov) {
                    g.drawCenteredString(font, label(entry), cx + COL_W / 2, ey + CELL + 1,
                            sel ? 0xFFFFD040 : 0xFFFFFFFF);
                }
            }
        }
        g.disableScissor();

        // Vertical scrollbar, only when the shown category overflows.
        if (maxRowScroll > 0) {
            int tx = px + pw - PANEL_PAD - 3;
            int ty = gt;
            int th = viewportH();
            g.fill(tx, ty, tx + 3, ty + th, 0xFF070C12);
            border(g, tx, ty, tx + 3, ty + th, 0xFF3A6080);
            int thumb = Math.max(16, th * th / (maxRows() * ROW_STEP + th));
            int top = ty + (int) ((th - thumb) * (rowScroll / (float) maxRowScroll));
            g.fill(tx + 1, top, tx + 2, top + thumb, 0xFF4A809F);
        }

        // Bottom tab strip: one labelled button per category plus the eraser. Clicking a tab shows
        // that category in the grid; the eraser button picks the eraser slot and closes the screen.
        layoutTabs();
        List<WandPalette.DisplayCategory> tabs = baseCats();
        for (int[] rect : tabRects) {
            int tx = rect[0], ty = rect[1], tw = rect[2], i = rect[4];
            boolean eraser = i == tabs.size();
            boolean active = !eraser && !searching() && i == activeCat;
            boolean hov = hover(mx, my, tx, ty, tw, TAB_H);
            if (hov) tabHover = i;
            int color = eraser ? 0xFFFF6666 : tabs.get(i).color();
            g.fill(tx, ty, tx + tw, ty + TAB_H,
                    active ? alpha(color, 0xCC) : hov ? 0xFF162838 : 0xFF0C1520);
            border(g, tx, ty, tx + tw, ty + TAB_H,
                    active || hov ? 0xFFFFFFFF : alpha(color, 0xFF));
            g.drawCenteredString(font, tabText.computeIfAbsent(i, k -> PowdercraftFonts.text(tabLabel(k))),
                    tx + tw / 2, ty + 4, active || hov ? 0xFFFFFFFF : 0xFFD8E8F0);
        }

        Component selected = selFlat >= totalElements()
                ? PowdercraftFonts.translate("item.powdercraft.powder_wand.eraser")
                : PowdercraftFonts.styled(totalElements() > selFlat
                        ? WandPalette.flat().get(selFlat).get().getName() : Component.literal("Unknown"));
        g.drawCenteredString(font, PowdercraftFonts.translate("tooltip.powdercraft.selected", selected),
                width / 2, footerY(), 0xFFFFE08A);

        List<Component> tip = tooltipAt(mx, my);
        if (tip != null) g.renderComponentTooltip(font, tip, mx, my);
        super.render(g, mx, my, pt);
    }

    /** Fits a label to the column, trimming with an ellipsis instead of clipping. */
    private String fit(String text, int maxWidth) {
        if (font.width(text) <= maxWidth) return text;
        String ellipsis = "...";
        int ellipsisW = font.width(ellipsis);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            if (font.width(out.toString() + text.charAt(i)) + ellipsisW > maxWidth) break;
            out.append(text.charAt(i));
        }
        return out + ellipsis;
    }

    private String label(WandPalette.Entry entry) {
        String cached = labelCache.get(entry.index());
        if (cached != null) return cached;
        String fitted = fit(entry.block().get().getName().getString(), COL_W - 4);
        labelCache.put(entry.index(), fitted);
        return fitted;
    }

    /**
     * Bakes every element icon into one dynamic texture on first use: item texture when it
     * exists, block texture otherwise. One atlas means one texture bind and one batch for the
     * whole grid, instead of an item render or a bind per cell.
     */
    private void ensureIconAtlas() {
        if (iconAtlasId != null) return;
        var mc = net.minecraft.client.Minecraft.getInstance();
        var img = new com.mojang.blaze3d.platform.NativeImage(
                com.mojang.blaze3d.platform.NativeImage.Format.RGBA, ATLAS_SIZE, ATLAS_SIZE, false);
        var rm = mc.getResourceManager();
        List<java.util.function.Supplier<Block>> all = WandPalette.flat();
        for (int k = 0; k < all.size() && k < ATLAS_COLS * ATLAS_COLS; k++) {
            Block block = all.get(k).get();
            var key = net.minecraftforge.registries.ForgeRegistries.BLOCKS.getKey(block);
            String ns = key == null ? "powdercraft" : key.getNamespace();
            String path = key == null ? "stone" : key.getPath();
            var opt = rm.getResource(new net.minecraft.resources.ResourceLocation(ns, "textures/item/" + path + ".png"));
            if (opt.isEmpty()) {
                opt = rm.getResource(new net.minecraft.resources.ResourceLocation(ns, "textures/block/" + path + ".png"));
            }
            if (opt.isEmpty()) continue;
            try (var in = opt.get().open();
                 var src = com.mojang.blaze3d.platform.NativeImage.read(in)) {
                int ox = (k % ATLAS_COLS) * ATLAS_ICON, oy = (k / ATLAS_COLS) * ATLAS_ICON;
                for (int y = 0; y < ATLAS_ICON && y < src.getHeight(); y++) {
                    for (int x = 0; x < ATLAS_ICON && x < src.getWidth(); x++) {
                        img.setPixelRGBA(ox + x, oy + y, src.getPixelRGBA(x, y));
                    }
                }
            } catch (Exception ignored) {}
        }
        var dyn = new net.minecraft.client.renderer.texture.DynamicTexture(img);
        iconAtlasId = mc.getTextureManager().register("powdercraft_atomizer_icons", dyn);
    }

    private static boolean hover(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private static void button(GuiGraphics g, int x, int y, int w, int h, String label,
                               boolean hovered, int tint) {
        g.fill(x, y, x + w, y + h, hovered ? 0xFF162838 : 0xFF0C1520);
        border(g, x, y, x + w, y + h, hovered ? 0xFFFFFFFF : tint);
        g.drawCenteredString(font(), PowdercraftFonts.text(label), x + w / 2, y + 3,
                hovered ? 0xFFFFFFFF : tint);
    }

    /** Screen.font is protected; the button helper is static, so use the shared client font. */
    private static net.minecraft.client.gui.Font font() {
        return net.minecraft.client.Minecraft.getInstance().font;
    }

    private List<Component> tooltipAt(int mx, int my) {
        if (hovered != null) {
            Block block = hovered.block().get();
            int vid = Voxels.idOf(block);
            if (vid > 0) {
                int tC = Math.min(4000, (int) Voxels.baseTemp(vid));
                String tStr = ClientSimState.showFahrenheit ? ((int) (tC * 9.0F / 5.0F + 32) + "F") : (tC + "C");
                String capStr = ClientSimState.showFahrenheit ? "7232F" : "4000C";
                return List.of(
                        PowdercraftFonts.styled(block.getName()),
                        PowdercraftFonts.text("Reactions: " + Voxels.reactions(vid)),
                        PowdercraftFonts.text(String.format("wt %d  sink %d  dens %d  %s (cap %s)",
                                Voxels.weight(vid), Voxels.sinkWeight(vid), Voxels.density(vid), tStr, capStr)));
            }
            return List.of(PowdercraftFonts.styled(block.getName()));
        }
        if (searchHover) return List.of(PowdercraftFonts.text("Search elements"));
        if (bgHover) {
            String mode = ClientSimState.atomizerBackground == 0 ? "rainbow checker"
                    : ClientSimState.atomizerBackground == 1 ? "white checker" : "solid black";
            return List.of(PowdercraftFonts.text("Background: " + mode + " (click to cycle)"));
        }
        if (tabHover >= 0) {
            List<WandPalette.DisplayCategory> tabs = baseCats();
            return List.of(PowdercraftFonts.text(tabHover >= tabs.size()
                    ? "Eraser" : tabs.get(tabHover).label()));
        }
        if (settingsHover) return List.of(PowdercraftFonts.text("Simulation settings"));        if (pauseHover) return List.of(PowdercraftFonts.text(ClientSimState.paused
                ? "Resume: particles and reactions continue" : "Pause: freeze every particle and reaction"));
        if (stepHover) return List.of(PowdercraftFonts.text("Advance one frozen tick (. also works)"));
        if (undoHover) return List.of(PowdercraftFonts.text("Undo every voxel placed with the last element"));
        return null;
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        refreshScroll();
        if (mx >= panelX() && mx <= panelX() + panelW()
                && my >= gridTop() && my <= gridTop() + viewportH()) {
            rowScroll = Mth.clamp(rowScroll - (int) Math.signum(delta) * ROW_STEP, 0, maxRowScroll);
            return true;
        }
        return super.mouseScrolled(mx, my, delta);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int btn) {
        refreshScroll();
        if (btn != 0) return super.mouseClicked(mx, my, btn);
        int px = panelX(), py = panelY(), pw = panelW();
        int buttonY = py + 2, buttonH = TOP_BAR - 4;
        int bw = buttonW();
        int sx = px + pw - 8 - bw;
        int qx = sx - bw - 4;
        int stx = qx - bw - 4;
        int ux = stx - bw - 4;
        int tempX = ux - bw - 4;
        int searchX = tempX - bw - 4;
        int bgX = searchX - bw - 4;
        if (searchOpen && searchBox != null && searchBox.mouseClicked(mx, my, btn)) {
            searchBox.setFocused(true);
            return true;
        }
        // Bottom tab strip: switch category (or pick the eraser and close).
        layoutTabs();
        for (int[] rect : tabRects) {
            if (!hover(mx, my, rect[0], rect[1], rect[2], TAB_H)) continue;
            int i = rect[4];
            if (i == baseCats().size()) { commit(totalElements()); return true; }
            if (searchOpen && searchBox != null) {
                searchOpen = false;
                searchBox.setValue("");
                searchBox.setVisible(false);
                searchBox.setFocused(false);
            }
            activeCat = i;
            rowScroll = 0;
            return true;
        }
        if (hover(mx, my, tempX, buttonY, bw, buttonH)) {
            ClientSimState.showFahrenheit = !ClientSimState.showFahrenheit;
            return true;
        }
        if (hover(mx, my, searchX, buttonY, bw, buttonH)) {
            searchOpen = !searchOpen;
            if (searchBox != null) {
                searchBox.setVisible(searchOpen);
                searchBox.setFocused(searchOpen);
                if (!searchOpen) { searchBox.setValue(""); rowScroll = 0; }
            }
            return true;
        }
        if (hover(mx, my, bgX, buttonY, bw, buttonH)) {
            ClientSimState.atomizerBackground = (ClientSimState.atomizerBackground + 1) % 3;
            return true;
        }
        if (hover(mx, my, ux, buttonY, bw, buttonH)) {
            UndoPacket.send();
            return true;
        }
        if (hover(mx, my, stx, buttonY, bw, buttonH)) {
            StepPacket.send(1);
            return true;
        }
        if (hover(mx, my, qx, buttonY, bw, buttonH)) {
            PausePacket.send(!ClientSimState.paused);
            return true;
        }
        if (hover(mx, my, sx, buttonY, bw, buttonH)) {
            minecraft.setScreen(new SettingsScreen(this));
            return true;
        }
        WandPalette.Entry hit = entryAt(mx, my);
        if (hit != null) { commit(hit.index()); return true; }
        return super.mouseClicked(mx, my, btn);
    }

    private void commit(int flatIndex) {
        selFlat = flatIndex;
        WandSelectPacket.sendToServer(flatIndex);
        onClose();
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (searchOpen && searchBox != null && searchBox.isFocused()) {
            if (key == 256) { // ESC closes search first
                searchOpen = false;
                searchBox.setVisible(false);
                searchBox.setFocused(false);
                searchBox.setValue("");
                rowScroll = 0;
                return true;
            }
            if (searchBox.keyPressed(key, scan, mods)) { rowScroll = 0; return true; }
        }
        if (key == 256) { onClose(); return true; }
        refreshScroll();
        if (key == 265 || key == 264) {
            rowScroll = Mth.clamp(rowScroll + (key == 265 ? -1 : 1) * ROW_STEP, 0, maxRowScroll);
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public boolean charTyped(char c, int mods) {
        if (searchOpen && searchBox != null && searchBox.isFocused()) {
            if (searchBox.charTyped(c, mods)) { rowScroll = 0; return true; }
        }
        return super.charTyped(c, mods);
    }
}
