import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Bakes periodic-table-style abbreviations into the bottom of Powdercraft element item icons.
 *
 * Run from powdercraft-mod after editing a symbol map:
 *   & "C:\Program Files\Java\jdk17.0.21_1\bin\java.exe" tools\BakeElementLabels.java
 *
 * Only element icons are changed. Tools, books and the wand itself are left alone.
 */
public final class BakeElementLabels {
    private static final File ITEM_DIR = new File(
            "src/main/resources/assets/powdercraft/textures/item");

    private static final Set<String> SKIP = Set.of(
            "powder_wand", "tutorial_book", "tiny_world", "containment_casing",
            "containment_glass", "cooler", "explosion_chamber", "heater", "reactor_core");

    private static final Map<String, String> LABELS = labels();

    private static final Map<Character, String[]> FONT = font();

    private BakeElementLabels() {}

    public static void main(String[] args) throws Exception {
        File[] files = ITEM_DIR.listFiles((dir, name) -> name.endsWith(".png"));
        if (files == null) throw new IllegalStateException("No item textures in " + ITEM_DIR);

        int changed = 0;
        for (File file : files) {
            String name = file.getName().substring(0, file.getName().length() - 4);
            if (SKIP.contains(name)) continue;

            String label = LABELS.get(name);
            if (label == null) {
                label = fallback(name);
                System.out.println("No explicit label for " + name + ", using " + label);
            }
            BufferedImage src = ImageIO.read(file);
            if (src == null) throw new IllegalStateException("Unreadable PNG: " + file);
            BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(),
                    BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = out.createGraphics();
            g.drawImage(src, 0, 0, null);
            bake(g, label);
            g.dispose();
            ImageIO.write(out, "png", file);
            changed++;
        }
        System.out.println("Baked labels into " + changed + " element icons.");
    }

    private static void bake(Graphics2D g, String label) {
        int h = g.getClipBounds() == null ? 16 : g.getClipBounds().height;
        // The caller always draws into a 16px icon; keep this robust if that changes.
        h = 16;
        int top = h - 6;

        g.setComposite(AlphaComposite.SrcOver);
        g.setColor(new Color(6, 10, 16, 190));
        g.fillRect(0, top, 16, 6);

        String text = label.length() > 4 ? label.substring(0, 4) : label;
        int width = text.length() * 3 + (text.length() - 1);
        int x = (16 - width) / 2;
        g.setColor(new Color(255, 244, 214, 255));
        for (int c = 0; c < text.length(); c++) {
            String[] glyph = FONT.get(Character.toUpperCase(text.charAt(c)));
            if (glyph == null) continue;
            for (int row = 0; row < 5; row++) {
                for (int col = 0; col < 3; col++) {
                    if (glyph[row].charAt(col) == '#') {
                        g.fillRect(x + c * 4 + col, top + row, 1, 1);
                    }
                }
            }
        }
    }

    private static String fallback(String name) {
        StringBuilder sb = new StringBuilder();
        for (String part : name.split("_")) {
            if (!part.isEmpty()) sb.append(Character.toUpperCase(part.charAt(0)));
        }
        String s = sb.toString();
        return s.isEmpty() ? "?" : s.substring(0, Math.min(4, s.length()));
    }

    private static Map<String, String> labels() {
        Map<String, String> m = new HashMap<>();
        put(m, "acid", "ACID");
        put(m, "acorn", "ACRN");
        put(m, "alumina", "AL2");
        put(m, "aluminum", "AL");
        put(m, "anar", "ANAR");
        put(m, "ant", "ANT");
        put(m, "bismuth", "BI");
        put(m, "blood", "BLD");
        put(m, "blue_photon", "BPH");
        put(m, "bmtl", "BMTL");
        put(m, "bomb", "BOMB");
        put(m, "boyle", "BOYL");
        put(m, "brick", "BRK");
        put(m, "broken_electronic", "BRKE");
        put(m, "broken_vibranium", "BVIB");
        put(m, "bubble_water", "BUB");
        put(m, "c4", "C4");
        put(m, "carbon", "C");
        put(m, "catalyst", "CAT");
        put(m, "ceramic", "CER");
        put(m, "clay", "CLAY");
        put(m, "clone", "CLN");
        put(m, "clone_voxel", "CVX");
        put(m, "co2", "CO2");
        put(m, "coal_dust", "CD");
        put(m, "copper", "CU");
        put(m, "deuterium", "D2");
        put(m, "diesel", "DSL");
        put(m, "dirt_element", "DIRT");
        put(m, "distilled_water", "H2O");
        put(m, "electron", "EL");
        put(m, "exotic", "EX");
        put(m, "exotic_gray", "EXG");
        put(m, "fallout", "FALL");
        put(m, "fireworks_powder", "FWP");
        put(m, "flame", "FL");
        put(m, "fog", "FOG");
        put(m, "fuse", "FUSE");
        put(m, "gel", "GEL");
        put(m, "glow", "GLOW");
        put(m, "glowstone", "GLS");
        put(m, "glucose", "GLU");
        put(m, "gold", "AU");
        put(m, "goo_slime", "GOO");
        put(m, "graviton", "GVT");
        put(m, "gravity", "GRV");
        put(m, "gravity_bomb", "GB");
        put(m, "gunpowder", "GP");
        put(m, "heavy_water", "D2O");
        put(m, "hydrogen", "H2");
        put(m, "invisible", "INV");
        put(m, "iron", "FE");
        put(m, "isotope", "ISO");
        put(m, "lava_element", "LAVA");
        put(m, "leaf", "LEAF");
        put(m, "leaf_birch", "LBR");
        put(m, "leaf_spruce", "LSP");
        put(m, "liquid_oxygen", "LOX");
        put(m, "lithium", "LI");
        put(m, "mercury", "HG");
        put(m, "molten_ceramic", "MCER");
        put(m, "molten_clay", "MCLY");
        put(m, "molten_copper", "MCU");
        put(m, "molten_gold", "MAU");
        put(m, "molten_iron", "MFE");
        put(m, "molten_quartz", "MQZ");
        put(m, "molten_tungsten", "MW");
        put(m, "mushroom", "MUSH");
        put(m, "mushroom_cap", "MCAP");
        put(m, "mycelium", "MYC");
        put(m, "napalm", "NAP");
        put(m, "neutron", "N");
        put(m, "nitrate", "NO3");
        put(m, "nitroglycerin", "NG");
        put(m, "noble_gas", "NOB");
        put(m, "oil", "OIL");
        put(m, "osmium", "OS");
        put(m, "oxygen", "O2");
        put(m, "ozone", "O3");
        put(m, "paste", "PST");
        put(m, "photon", "PH");
        put(m, "plant", "PLT");
        put(m, "plasma", "PLS");
        put(m, "plutonium", "PU");
        put(m, "poison_gas", "PSN");
        put(m, "polonium", "PO");
        put(m, "proton", "PR");
        put(m, "quartz", "QTZ");
        put(m, "rad_steam", "RST");
        put(m, "red_photon", "RPH");
        put(m, "redstone", "RED");
        put(m, "refined_obsidian", "OBS");
        put(m, "rime", "RIM");
        put(m, "rubidium", "RB");
        put(m, "rust_powder", "RST");
        put(m, "salt", "NACL");
        put(m, "sand_element", "SIO2");
        put(m, "sawdust", "SD");
        put(m, "seed", "SEED");
        put(m, "seed_birch", "SB");
        put(m, "seed_spruce", "SS");
        put(m, "shrink", "SHR");
        put(m, "smoke", "SMK");
        put(m, "snow_element", "SNOW");
        put(m, "soap", "SOP");
        put(m, "sodium", "NA");
        put(m, "sponge", "SPG");
        put(m, "steam", "STM");
        put(m, "steel", "STL");
        put(m, "thermite", "THM");
        put(m, "thorium", "TH");
        put(m, "tin", "SN");
        put(m, "tnt", "TNT");
        put(m, "tritium", "T2");
        put(m, "trunk", "TRK");
        put(m, "tungsten", "W");
        put(m, "uranium", "U");
        put(m, "vibranium", "VIB");
        put(m, "vine", "VIN");
        put(m, "virus", "VIR");
        put(m, "void", "VOID");
        put(m, "water_element", "H2O");
        put(m, "wax", "WAX");
        put(m, "wood", "WOOD");
        put(m, "worm", "WRM");
        return m;
    }

    private static void put(Map<String, String> m, String name, String label) {
        m.put(name, label);
    }

    private static Map<Character, String[]> font() {
        Map<Character, String[]> f = new HashMap<>();
        glyph(f, 'A', "###", "#.#", "###", "#.#", "#.#");
        glyph(f, 'B', "##.", "#.#", "##.", "#.#", "##.");
        glyph(f, 'C', ".##", "#..", "#..", "#..", ".##");
        glyph(f, 'D', "##.", "#.#", "#.#", "#.#", "##.");
        glyph(f, 'E', "###", "#..", "##.", "#..", "###");
        glyph(f, 'F', "###", "#..", "##.", "#..", "#..");
        glyph(f, 'G', ".##", "#..", "#.#", "#.#", ".##");
        glyph(f, 'H', "#.#", "#.#", "###", "#.#", "#.#");
        glyph(f, 'I', "###", ".#.", ".#.", ".#.", "###");
        glyph(f, 'J', "..#", "..#", "..#", "#.#", ".#.");
        glyph(f, 'K', "#.#", "#.#", "##.", "#.#", "#.#");
        glyph(f, 'L', "#..", "#..", "#..", "#..", "###");
        glyph(f, 'M', "#.#", "###", "###", "#.#", "#.#");
        glyph(f, 'N', "#.#", "###", "###", "###", "#.#");
        glyph(f, 'O', ".#.", "#.#", "#.#", "#.#", ".#.");
        glyph(f, 'P', "##.", "#.#", "##.", "#..", "#..");
        glyph(f, 'Q', ".#.", "#.#", "#.#", "##.", ".##");
        glyph(f, 'R', "##.", "#.#", "##.", "#.#", "#.#");
        glyph(f, 'S', ".##", "#..", ".#.", "..#", "##.");
        glyph(f, 'T', "###", ".#.", ".#.", ".#.", ".#.");
        glyph(f, 'U', "#.#", "#.#", "#.#", "#.#", ".##");
        glyph(f, 'V', "#.#", "#.#", "#.#", ".#.", ".#.");
        glyph(f, 'W', "#.#", "#.#", "###", "###", "#.#");
        glyph(f, 'X', "#.#", "#.#", ".#.", "#.#", "#.#");
        glyph(f, 'Y', "#.#", "#.#", ".#.", ".#.", ".#.");
        glyph(f, 'Z', "###", "..#", ".#.", "#..", "###");
        glyph(f, '0', "###", "#.#", "#.#", "#.#", "###");
        glyph(f, '1', ".#.", "##.", ".#.", ".#.", "###");
        glyph(f, '2', "##.", "..#", ".#.", "#..", "###");
        glyph(f, '3', "###", "..#", ".##", "..#", "###");
        glyph(f, '4', "#.#", "#.#", "###", "..#", "..#");
        glyph(f, '5', "###", "#..", "###", "..#", "###");
        glyph(f, '6', "###", "#..", "###", "#.#", "###");
        glyph(f, '7', "###", "..#", ".#.", ".#.", ".#.");
        glyph(f, '8', "###", "#.#", "###", "#.#", "###");
        glyph(f, '9', "###", "#.#", "###", "..#", "###");
        return f;
    }

    private static void glyph(Map<Character, String[]> f, char c, String... rows) {
        f.put(c, rows);
    }
}
