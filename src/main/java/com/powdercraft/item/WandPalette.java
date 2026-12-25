package com.powdercraft.item;

import com.powdercraft.registry.ModBlocks;
import net.minecraft.world.level.block.Block;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Element palette. The legacy {@link #cats()} order is append-only because wand NBT stores a flat
 * index. {@link #displayCats()} is a reorganised view for the picker screen; entries point back to
 * the stable flat indices, so elements can live in whichever category actually describes them.
 */
public final class WandPalette {
    public record Category(String label, int color, List<Supplier<Block>> elements) {}
    public record Entry(int index, Supplier<Block> block) {}
    public record DisplayCategory(String label, int color, List<Entry> elements) {}

    private static List<Category> cats;
    private static List<Supplier<Block>> flat;
    private static List<DisplayCategory> display;

    private WandPalette() {}

    public static synchronized List<Category> cats() {
        if (cats == null) {
            cats = List.of(
                    new Category("Powders", 0xFFD0A060, List.of(ModBlocks.SALT, ModBlocks.GUNPOWDER, ModBlocks.THERMITE,
                            ModBlocks.COAL_DUST, ModBlocks.SAND_ELEMENT, ModBlocks.NITROGLYCERIN, ModBlocks.WAX,
                            ModBlocks.WOOD, ModBlocks.GRAVITY, ModBlocks.SNOW_ELEMENT, ModBlocks.RUST_POWDER)),
                    new Category("Explosives", 0xFFE04030, List.of(ModBlocks.C4, ModBlocks.BOMB, ModBlocks.NAPALM,
                            ModBlocks.FIREWORKS_POWDER, ModBlocks.FUSE)),
                    new Category("Liquids", 0xFF4080D0, List.of(ModBlocks.WATER_ELEMENT, ModBlocks.OIL, ModBlocks.ACID,
                            ModBlocks.MERCURY, ModBlocks.LAVA_ELEMENT, ModBlocks.GEL, ModBlocks.SPEED_GEL, ModBlocks.BOUNCE_GEL, ModBlocks.DEUTERIUM)),
                    new Category("Gases", 0xFFB0C8A0, List.of(ModBlocks.FLAME, ModBlocks.STEAM, ModBlocks.SMOKE,
                            ModBlocks.POISON_GAS, ModBlocks.TRITIUM, ModBlocks.RAD_STEAM)),
                    new Category("Life", 0xFF40C060, List.of(
                            ModBlocks.DIRT_ELEMENT, ModBlocks.LEAF, ModBlocks.SEED, ModBlocks.ACORN,
                            ModBlocks.WORM, ModBlocks.BIRD, ModBlocks.MYCELIUM, ModBlocks.MUSHROOM, ModBlocks.PLANT, ModBlocks.VINE, ModBlocks.TRUNK)),
                    new Category("Radioactive", 0xFF60D040, List.of(
                            ModBlocks.URANIUM, ModBlocks.PLUTONIUM, ModBlocks.POLONIUM, ModBlocks.THORIUM,
                            ModBlocks.BISMUTH, ModBlocks.FALLOUT)),
                    new Category("Energy", 0xFFFFFF60, List.of(ModBlocks.PHOTON, ModBlocks.ELECTRON,
                            ModBlocks.NEUTRON, ModBlocks.PROTON)),
                    new Category("Metals", 0xFFC8C8D0, List.of(ModBlocks.IRON, ModBlocks.COPPER, ModBlocks.GOLD,
                            ModBlocks.OSMIUM, ModBlocks.MOLTEN_IRON, ModBlocks.MOLTEN_COPPER, ModBlocks.MOLTEN_GOLD,
                            ModBlocks.TIN, ModBlocks.STEEL)),
                    new Category("Minecraft", 0xFFE06040, List.of(ModBlocks.REDSTONE, ModBlocks.GLOWSTONE,
                            ModBlocks.REFINED_OBSIDIAN)),
                    new Category("Advanced", 0xFFFF8040, List.of(ModBlocks.CLAY, ModBlocks.PASTE, ModBlocks.BRICK, ModBlocks.NITRATE, ModBlocks.TNT, ModBlocks.DIESEL, ModBlocks.ANAR, ModBlocks.CATALYST, ModBlocks.TUNGSTEN, ModBlocks.MOLTEN_TUNGSTEN, ModBlocks.INVISIBLE, ModBlocks.NOBLE_GAS, ModBlocks.PLASMA, ModBlocks.EXOTIC, ModBlocks.RIME, ModBlocks.GLOW, ModBlocks.SAWDUST, ModBlocks.ISOTOPE, ModBlocks.OXYGEN)),
                    new Category("Advanced II", 0xFFFFA060, List.of(ModBlocks.CERAMIC, ModBlocks.CO2, ModBlocks.BMTL, ModBlocks.HYDROGEN, ModBlocks.DISTILLED_WATER, ModBlocks.BUBBLE_WATER, ModBlocks.BOYLE, ModBlocks.FOG, ModBlocks.BLUE_PHOTON, ModBlocks.RED_PHOTON, ModBlocks.QUARTZ, ModBlocks.MOLTEN_QUARTZ, ModBlocks.MOLTEN_CLAY, ModBlocks.MOLTEN_CERAMIC)),
                    new Category("Special", 0xFFAA55FF, List.of(ModBlocks.VOID, ModBlocks.VIBRANIUM,
                            ModBlocks.BROKEN_VIBRANIUM, ModBlocks.OSMIUM)),
                    new Category("Tools", 0xFF9AA0B0, List.of(
                            ModBlocks.GRAVITY_ANTI_WELL, ModBlocks.EXPLOSION_CHAMBER, ModBlocks.HEATER, ModBlocks.COOLER,
                            ModBlocks.CONTAINMENT_CASING, ModBlocks.CONTAINMENT_GLASS,
                            ModBlocks.CLONE)),
                    // Appended so old wand NBT indices keep pointing at the same element.
                    new Category("Effects", 0xFFAA66FF, List.of(ModBlocks.SHRINK)),
                    // Appended last so every older palette index remains stable.
                    new Category("Chemistry", 0xFF70D0FF, List.of(
                            ModBlocks.LITHIUM, ModBlocks.RUBIDIUM, ModBlocks.SODIUM, ModBlocks.CARBON,
                            ModBlocks.HEAVY_WATER, ModBlocks.LIQUID_OXYGEN, ModBlocks.OZONE,
                            ModBlocks.SPONGE, ModBlocks.SOAP, ModBlocks.VIRUS,
                            ModBlocks.BROKEN_ELECTRONIC, ModBlocks.GRAVITON, ModBlocks.GRAVITY_BOMB,
                            ModBlocks.EXOTIC_GRAY, ModBlocks.GLUCOSE, ModBlocks.ALUMINUM,
                            ModBlocks.ALUMINA)),
                    // Appended last: species seeds/leaves, biological fluids and the static voxel Clone.
                    new Category("Nature II", 0xFF50C080, List.of(
                            ModBlocks.SEED_BIRCH, ModBlocks.SEED_SPRUCE, ModBlocks.LEAF_BIRCH,
                            ModBlocks.LEAF_SPRUCE, ModBlocks.MUSHROOM_CAP, ModBlocks.ANT,
                            ModBlocks.BLOOD, ModBlocks.GOO_SLIME, ModBlocks.CLONE_VOXEL)),
                    // Appended, never inserted: slots 132/133 used to be the removed 3x/6x chambers.
                    // Keep them as hidden aliases so old wands still resolve to real blocks and 134
                    // remains the Heat Chamber.
                    new Category("Machines", 0xFF9AA0B0, List.of(
                            ModBlocks.GRAVITY_ANTI_WELL, ModBlocks.EXPLOSION_CHAMBER, ModBlocks.HEAT_CHAMBER)),
                    // Appended last: Spark takes flat index 135 without shifting any older wand NBT slot.
                    new Category("Energy II", 0xFFFFE060, List.of(ModBlocks.SPARK)),
                    // Appended last: Antimatter takes the next flat index without shifting older slots.
                    new Category("Exotic", 0xFFFF40FF, List.of(ModBlocks.ANTIMATTER)),
                    // Appended last: line-placed wall voxels.
                    new Category("Walls", 0xFF90A0B0, List.of(
                            ModBlocks.WALL_SOLID, ModBlocks.WALL_SMOKE, ModBlocks.WALL_LIQUID,
                            ModBlocks.WALL_HEAT, ModBlocks.WALL_ENERGY, ModBlocks.WALL_VOID)),
                    // Appended last: spec additions.
                    new Category("Spec", 0xFFA0C080, List.of(
                            ModBlocks.BASE, ModBlocks.RESIST, ModBlocks.RESIST_SOLID, ModBlocks.BROKEN_COAL,
                            ModBlocks.POWDERED_QUARTZ, ModBlocks.CLAY_DUST, ModBlocks.N_TYPE_SILICON,
                            ModBlocks.P_TYPE_SILICON, ModBlocks.INSULATOR, ModBlocks.ANTI_AIR,
                            ModBlocks.ISOTOPE_Z, ModBlocks.ISOTOPE_ZS, ModBlocks.SALTWATER, ModBlocks.SILICON)),
                    // Appended last: portal dusts.
                    new Category("Portals", 0xFFFF8040, List.of(ModBlocks.PORTAL_ORANGE, ModBlocks.PORTAL_BLUE, ModBlocks.MOLTEN_ALUMINUM, ModBlocks.DYE)),
                    // Appended last: newly added elements (append-only).
                    new Category("Added", 0xFF66CCFF, List.of(
                            ModBlocks.EMBR, ModBlocks.BGLA, ModBlocks.CNCT, ModBlocks.ROCK, ModBlocks.TTAN,
                            ModBlocks.FRZZ, ModBlocks.LN2, ModBlocks.C5, ModBlocks.DEST, ModBlocks.VENT,
                            ModBlocks.VACU, ModBlocks.LIGH, ModBlocks.BIZR, ModBlocks.HEAC, ModBlocks.SHLD,
                            ModBlocks.FILT, ModBlocks.SING, ModBlocks.PIPE, ModBlocks.BTRY, ModBlocks.PUMP,
                            ModBlocks.STOR, ModBlocks.RPEL, ModBlocks.DLAY, ModBlocks.DTEC, ModBlocks.TSNS,
                            ModBlocks.PSNS, ModBlocks.LSNS, ModBlocks.ACEL, ModBlocks.DCEL, ModBlocks.FRME,
                            ModBlocks.PSTN, ModBlocks.WHOL, ModBlocks.BHOL, ModBlocks.BCLN, ModBlocks.PCLN,
                            ModBlocks.HSWC, ModBlocks.FRAY, ModBlocks.ETRD, ModBlocks.TRON, ModBlocks.PPIP,
                            ModBlocks.PVOD, ModBlocks.PBCN, ModBlocks.VSNS, ModBlocks.LDTC, ModBlocks.INVS,
                            ModBlocks.DMG, ModBlocks.FSEP, ModBlocks.FIRW, ModBlocks.THDR,
                            ModBlocks.LRBD, ModBlocks.RBDM, ModBlocks.VRSG, ModBlocks.RFGL, ModBlocks.MWAX,
                            ModBlocks.VRSS, ModBlocks.NICE, ModBlocks.DUSTY, ModBlocks.GLOW_MOTE, ModBlocks.FERROFLUID, ModBlocks.FISH)),
                    // Appended last: solid-bit walls (Chisel-&-Bits-like). Never insert; flat indices are stable.
                    new Category("Bit Walls", 0xFFB0C0D0, List.of(
                            ModBlocks.WALL_STONE, ModBlocks.WALL_GLASS, ModBlocks.WALL_METAL)),
                    // Appended last: periodic-table elements.
                    new Category("Elements", 0xFFB0D0E0, List.of(
                            ModBlocks.MAGNESIUM, ModBlocks.BORON, ModBlocks.PHOSPHORUS, ModBlocks.SULFUR,
                            ModBlocks.CHLORINE, ModBlocks.POTASSIUM, ModBlocks.CALCIUM, ModBlocks.ZINC,
                            ModBlocks.SILVER, ModBlocks.LEAD, ModBlocks.IODINE)),
                    // Appended last: Sandboxels-sourced elements (append-only, flat indices stable).
                    new Category("Sandboxels", 0xFF66CCAA, List.of(
                            ModBlocks.DIRTY_WATER, ModBlocks.AMALGAM, ModBlocks.RAD_GLASS)),
                    // Appended last: periodic-table elements (append-only, flat indices stable).
                    new Category("Periodic", 0xFFB0D0E0, List.of(
                            ModBlocks.IRIDIUM, ModBlocks.CALIFORNIUM, ModBlocks.TERBIUM, ModBlocks.NICKEL,
                            ModBlocks.VANADIUM, ModBlocks.LIVERMORIUM, ModBlocks.BERKELIUM, ModBlocks.MOLYBDENUM,
                            ModBlocks.SEABORGIUM, ModBlocks.GADOLINIUM, ModBlocks.XENON, ModBlocks.AMERICIUM,
                            ModBlocks.CERIUM, ModBlocks.PROTACTINIUM, ModBlocks.MEITNERIUM, ModBlocks.MENDELEVIUM,
                            ModBlocks.DUBNIUM, ModBlocks.RUTHERFORDIUM, ModBlocks.CESIUM, ModBlocks.COPERNICIUM,
                            ModBlocks.COBALT, ModBlocks.NEON, ModBlocks.LUTETIUM, ModBlocks.FLEROVIUM,
                            ModBlocks.PROMETHIUM, ModBlocks.PALLADIUM, ModBlocks.RADIUM, ModBlocks.OGANESSON,
                            ModBlocks.SAMARIUM, ModBlocks.TANTALUM, ModBlocks.THALLIUM, ModBlocks.BERYLLIUM,
                            ModBlocks.ACTINIUM, ModBlocks.CHROMIUM, ModBlocks.TELLURIUM, ModBlocks.MOSCOVIUM,
                            ModBlocks.LANTHANUM, ModBlocks.FERMIUM, ModBlocks.RHODIUM, ModBlocks.HOLMIUM,
                            ModBlocks.YTTERBIUM, ModBlocks.ASTATINE, ModBlocks.HASSIUM, ModBlocks.HELIUM,
                            ModBlocks.NEPTUNIUM, ModBlocks.PRASEODYMIUM, ModBlocks.TENNESSINE, ModBlocks.TITANIUM,
                            ModBlocks.DYSPROSIUM, ModBlocks.NIHONIUM, ModBlocks.DARMSTADTIUM, ModBlocks.YTTRIUM,
                            ModBlocks.MANGANESE, ModBlocks.RHENIUM, ModBlocks.FLUORINE, ModBlocks.RADON,
                            ModBlocks.CURIUM, ModBlocks.FRANCIUM, ModBlocks.TECHNETIUM, ModBlocks.SCANDIUM,
                            ModBlocks.BOHRIUM, ModBlocks.EUROPIUM, ModBlocks.CADMIUM, ModBlocks.THULIUM,
                            ModBlocks.ARGON, ModBlocks.ERBIUM, ModBlocks.EINSTEINIUM, ModBlocks.ZIRCONIUM,
                            ModBlocks.NIOBIUM, ModBlocks.LAWRENCIUM, ModBlocks.NEODYMIUM, ModBlocks.INDIUM,
                            ModBlocks.GERMANIUM, ModBlocks.RUTHENIUM, ModBlocks.ROENTGENIUM, ModBlocks.KRYPTON,
                            ModBlocks.GALLIUM, ModBlocks.SELENIUM, ModBlocks.BROMINE, ModBlocks.STRONTIUM,
                            ModBlocks.ARSENIC, ModBlocks.NOBELIUM, ModBlocks.BARIUM, ModBlocks.HAFNIUM,
                            ModBlocks.NITROGEN, ModBlocks.PLATINUM, ModBlocks.ANTIMONY)),
                    // Appended last: compound chemistry batch (append-only).
                    new Category("Compounds", 0xFF88D0C0, List.of(
                            ModBlocks.HYDROGEN_PEROXIDE, ModBlocks.IODIDE, ModBlocks.FOAM, ModBlocks.SUGAR,
                            ModBlocks.SULFURIC_ACID, ModBlocks.NITRIC_ACID, ModBlocks.NITROGEN_DIOXIDE, ModBlocks.COPPER_NITRATE,
                            ModBlocks.BAKING_SODA, ModBlocks.VINEGAR, ModBlocks.SODIUM_ACETATE, ModBlocks.SODIUM_ACETATE_SOLID)),

                    // Appended last: food voxels (append-only).
                    new Category("Food", 0xFFE0A060, List.of(
                            ModBlocks.YEAST, ModBlocks.BEEF, ModBlocks.BREAD, ModBlocks.EGG,
                            ModBlocks.HONEY, ModBlocks.MILK, ModBlocks.APPLE, ModBlocks.CARROT,
                            ModBlocks.POTATO, ModBlocks.WHEAT, ModBlocks.PORK, ModBlocks.CHICKEN, ModBlocks.YOLK)),
                    // Appended last: chemistry batches 2-3 elements (append-only, flat indices stable).
                    new Category("Chemistry II", 0xFF70D0C0, List.of(
                            ModBlocks.MOLTEN_TIN, ModBlocks.MOLTEN_LEAD, ModBlocks.MOLTEN_ZINC,
                            ModBlocks.MOLTEN_SILVER, ModBlocks.MOLTEN_SALT, ModBlocks.SOLID_MERCURY,
                            ModBlocks.MERCURY_VAPOR, ModBlocks.COPPER_SULFATE, ModBlocks.SILVER_NITRATE,
                            ModBlocks.IRON_SULFATE, ModBlocks.ZINC_SULFATE, ModBlocks.SILVER_CHLORIDE,
                            ModBlocks.COPPER_HYDROXIDE)),
                    // Appended last: batch-2/qualitative-analysis elements + Greek fire (unsorted tail).
                    new Category("Chemistry III", 0xFF70B8D0, List.of(
                            ModBlocks.MOLTEN_GALLIUM, ModBlocks.AMMONIA, ModBlocks.AMMONIUM_HYDROXIDE,
                            ModBlocks.LEAD_NITRATE, ModBlocks.ALUMINUM_SULFATE, ModBlocks.COBALT_NITRATE,
                            ModBlocks.NICKEL_SULFATE, ModBlocks.FERRIC_SULFATE, ModBlocks.IRON_II_HYDROXIDE,
                            ModBlocks.FERRIC_HYDROXIDE, ModBlocks.ALUMINUM_HYDROXIDE, ModBlocks.ZINC_HYDROXIDE,
                            ModBlocks.LEAD_HYDROXIDE, ModBlocks.COBALT_HYDROXIDE, ModBlocks.NICKEL_HYDROXIDE,
                            ModBlocks.GREEK_FIRE, ModBlocks.INDICATOR, ModBlocks.OOBLECK, ModBlocks.CORNSTARCH,
                            ModBlocks.SLIME_GEL, ModBlocks.ADHESION_GEL, ModBlocks.REFLECTION_GEL,
                            ModBlocks.BRIDGE_POST, ModBlocks.BRIDGE_PLANK, ModBlocks.ROPE)));
        }
        return cats;
    }

    public static synchronized List<Supplier<Block>> flat() {
        if (flat == null) {
            flat = new ArrayList<>();
            for (Category c : cats()) flat.addAll(c.elements());
        }
        return flat;
    }

    private static Entry e(int index) { return new Entry(index, flat().get(index)); }

    private static Entry e(java.util.function.Supplier<net.minecraft.world.level.block.Block> block) {
        List<java.util.function.Supplier<net.minecraft.world.level.block.Block>> f = flat();
        for (int i = 0; i < f.size(); i++) {
            if (f.get(i) == block || f.get(i).get() == block.get()) return new Entry(i, f.get(i));
        }
        // fallback: match by block instance identity on first get
        for (int i = 0; i < f.size(); i++) {
            if (f.get(i).equals(block)) return new Entry(i, f.get(i));
        }
        // Never fall back to index 0: that is a real element (salt), so a missing palette entry
        // used to look like "every element places salt". The eraser slot cannot be mistaken for
        // an element, and the warning names the culprit.
        System.err.println("[WandPalette] block missing from flat palette: " + block.get());
        return new Entry(flat().size(), block);
    }

    /**
     * Organised picker columns. Entries resolve through the block registry object, so they always point
     * at the first (canonical) flat index even when new categories are appended. Every real element is
     * shown exactly once; legacy NBT-only aliases (the duplicate OSMIUM / gravity well / chamber slots,
     * the old wall barriers, Dusty and the internal-only blocks) are deliberately omitted from this
     * view but stay in {@link #flat()} so old wands keep resolving.
     */
        public static synchronized List<DisplayCategory> displayCats() {
        if (display == null) {
            display = List.of(
                    new DisplayCategory("Powders", 0xFFD0A060, List.of(
                            e(ModBlocks.GUNPOWDER), e(ModBlocks.THERMITE), e(ModBlocks.COAL_DUST),
                            e(ModBlocks.SAND_ELEMENT), e(ModBlocks.NITROGLYCERIN), e(ModBlocks.WAX), e(ModBlocks.WOOD),
                            e(ModBlocks.GRAVITY), e(ModBlocks.SNOW_ELEMENT), e(ModBlocks.SAWDUST),
                            e(ModBlocks.CARBON), e(ModBlocks.BROKEN_COAL), e(ModBlocks.POWDERED_QUARTZ),
                            e(ModBlocks.CLAY_DUST), e(ModBlocks.EMBR), e(ModBlocks.BGLA), e(ModBlocks.CNCT),
                            e(ModBlocks.FRZZ), e(ModBlocks.PHOSPHORUS), e(ModBlocks.SULFUR), e(ModBlocks.AMALGAM),
                            e(ModBlocks.SELENIUM)
                            )),
                    new DisplayCategory("Explosives", 0xFFE04030, List.of(
                            e(ModBlocks.C4), e(ModBlocks.BOMB), e(ModBlocks.NAPALM), e(ModBlocks.FIREWORKS_POWDER),
                            e(ModBlocks.FUSE), e(ModBlocks.TNT), e(ModBlocks.NITRATE), e(ModBlocks.GRAVITY_BOMB),
                            e(ModBlocks.C5), e(ModBlocks.DEST), e(ModBlocks.FSEP), e(ModBlocks.FIRW),
                            e(ModBlocks.RBDM), e(ModBlocks.GREEK_FIRE)
                            )),
                    new DisplayCategory("Liquids", 0xFF4080D0, List.of(
                            e(ModBlocks.WATER_ELEMENT), e(ModBlocks.OIL), e(ModBlocks.MERCURY), e(ModBlocks.SOLID_MERCURY),
                            e(ModBlocks.LAVA_ELEMENT),
                            e(ModBlocks.DEUTERIUM), e(ModBlocks.HEAVY_WATER), e(ModBlocks.LIQUID_OXYGEN), e(ModBlocks.DISTILLED_WATER),
                            e(ModBlocks.BUBBLE_WATER), e(ModBlocks.DIESEL), e(ModBlocks.RESIST), e(ModBlocks.SALTWATER),
                            e(ModBlocks.MOLTEN_ALUMINUM), e(ModBlocks.DYE), e(ModBlocks.LN2), e(ModBlocks.BIZR),
                            e(ModBlocks.RFGL), e(ModBlocks.MWAX), e(ModBlocks.LRBD), e(ModBlocks.DIRTY_WATER),
                            e(ModBlocks.BROMINE)
                            )),
                    new DisplayCategory("Gases", 0xFFB0C8A0, List.of(
                            e(ModBlocks.FLAME), e(ModBlocks.STEAM), e(ModBlocks.SMOKE), e(ModBlocks.POISON_GAS),
                            e(ModBlocks.TRITIUM), e(ModBlocks.RAD_STEAM), e(ModBlocks.MERCURY_VAPOR), e(ModBlocks.OXYGEN), e(ModBlocks.HYDROGEN),
                            e(ModBlocks.OZONE), e(ModBlocks.CO2), e(ModBlocks.NOBLE_GAS), e(ModBlocks.FOG),
                            e(ModBlocks.ANTI_AIR), e(ModBlocks.VRSG), e(ModBlocks.CHLORINE), e(ModBlocks.HELIUM),
                            e(ModBlocks.NITROGEN), e(ModBlocks.FLUORINE), e(ModBlocks.NEON), e(ModBlocks.ARGON),
                            e(ModBlocks.KRYPTON), e(ModBlocks.XENON), e(ModBlocks.RADON), e(ModBlocks.OGANESSON)
                            )),
                    new DisplayCategory("Energy", 0xFFFFD060, List.of(
                            e(ModBlocks.PHOTON), e(ModBlocks.ELECTRON), e(ModBlocks.NEUTRON), e(ModBlocks.PROTON),
                            e(ModBlocks.PLASMA), e(ModBlocks.INVISIBLE), e(ModBlocks.GRAVITON), e(ModBlocks.BROKEN_ELECTRONIC),
                            e(ModBlocks.SPARK), e(ModBlocks.ANTIMATTER), e(ModBlocks.LIGH), e(ModBlocks.THDR),
                            e(ModBlocks.TRON), e(ModBlocks.ETRD), e(ModBlocks.BHOL), e(ModBlocks.WHOL),
                            e(ModBlocks.SING)
                            )),
                    new DisplayCategory("Life", 0xFF40C060, List.of(
                            e(ModBlocks.DIRT_ELEMENT), e(ModBlocks.LEAF), e(ModBlocks.SEED), e(ModBlocks.ACORN),
                            e(ModBlocks.WORM), e(ModBlocks.BIRD), e(ModBlocks.MYCELIUM), e(ModBlocks.MUSHROOM),
                            e(ModBlocks.PLANT), e(ModBlocks.VINE), e(ModBlocks.TRUNK), e(ModBlocks.SPONGE),
                            e(ModBlocks.SOAP), e(ModBlocks.VIRUS), e(ModBlocks.GLUCOSE), e(ModBlocks.ANT),
                            e(ModBlocks.BLOOD), e(ModBlocks.CLONE_VOXEL), e(ModBlocks.FISH), e(ModBlocks.SEED_BIRCH),
                            e(ModBlocks.SEED_SPRUCE), e(ModBlocks.LEAF_BIRCH), e(ModBlocks.LEAF_SPRUCE), e(ModBlocks.MUSHROOM_CAP),
                            e(ModBlocks.GOO_SLIME)
                            )),
                    new DisplayCategory("Alkali Metals", 0xFFB0E060, List.of(
                            e(ModBlocks.LITHIUM), e(ModBlocks.RUBIDIUM), e(ModBlocks.SODIUM), e(ModBlocks.ALUMINUM),
                            e(ModBlocks.TIN), e(ModBlocks.IRON), e(ModBlocks.COPPER), e(ModBlocks.GOLD),
                            e(ModBlocks.TUNGSTEN), e(ModBlocks.MOLTEN_TUNGSTEN), e(ModBlocks.MAGNESIUM), e(ModBlocks.POTASSIUM),
                            e(ModBlocks.CALCIUM), e(ModBlocks.BERYLLIUM), e(ModBlocks.STRONTIUM), e(ModBlocks.CESIUM),
                            e(ModBlocks.BARIUM), e(ModBlocks.FRANCIUM), e(ModBlocks.RADIUM)
                            )),
                    new DisplayCategory("Heavy Metals", 0xFFC8C8D0, List.of(
                            e(ModBlocks.OSMIUM), e(ModBlocks.BISMUTH), e(ModBlocks.STEEL), e(ModBlocks.BMTL),
                            e(ModBlocks.MOLTEN_IRON), e(ModBlocks.MOLTEN_COPPER), e(ModBlocks.MOLTEN_GOLD), e(ModBlocks.QUARTZ),
                            e(ModBlocks.MOLTEN_TIN), e(ModBlocks.MOLTEN_LEAD), e(ModBlocks.MOLTEN_ZINC), e(ModBlocks.MOLTEN_SILVER),
                            e(ModBlocks.MOLTEN_CLAY), e(ModBlocks.MOLTEN_CERAMIC), e(ModBlocks.MOLTEN_QUARTZ), e(ModBlocks.TTAN),
                            e(ModBlocks.ZINC), e(ModBlocks.SILVER), e(ModBlocks.LEAD), e(ModBlocks.SCANDIUM),
                            e(ModBlocks.TITANIUM), e(ModBlocks.VANADIUM), e(ModBlocks.CHROMIUM), e(ModBlocks.MANGANESE),
                            e(ModBlocks.COBALT), e(ModBlocks.NICKEL), e(ModBlocks.GALLIUM), e(ModBlocks.MOLTEN_GALLIUM), e(ModBlocks.YTTRIUM),
                            e(ModBlocks.ZIRCONIUM), e(ModBlocks.NIOBIUM), e(ModBlocks.MOLYBDENUM), e(ModBlocks.TECHNETIUM),
                            e(ModBlocks.RUTHENIUM), e(ModBlocks.RHODIUM), e(ModBlocks.PALLADIUM), e(ModBlocks.CADMIUM),
                            e(ModBlocks.INDIUM), e(ModBlocks.HAFNIUM), e(ModBlocks.TANTALUM), e(ModBlocks.RHENIUM),
                            e(ModBlocks.IRIDIUM), e(ModBlocks.PLATINUM), e(ModBlocks.THALLIUM), e(ModBlocks.RUTHERFORDIUM),
                            e(ModBlocks.DUBNIUM), e(ModBlocks.SEABORGIUM), e(ModBlocks.BOHRIUM), e(ModBlocks.HASSIUM),
                            e(ModBlocks.MEITNERIUM), e(ModBlocks.DARMSTADTIUM), e(ModBlocks.ROENTGENIUM), e(ModBlocks.COPERNICIUM),
                            e(ModBlocks.NIHONIUM), e(ModBlocks.FLEROVIUM), e(ModBlocks.MOSCOVIUM), e(ModBlocks.LIVERMORIUM)
                            )),
                    new DisplayCategory("Radioactive", 0xFF60D040, List.of(
                            e(ModBlocks.URANIUM), e(ModBlocks.PLUTONIUM), e(ModBlocks.POLONIUM), e(ModBlocks.THORIUM),
                            e(ModBlocks.FALLOUT), e(ModBlocks.ISOTOPE), e(ModBlocks.EXOTIC_GRAY), e(ModBlocks.ISOTOPE_Z),
                            e(ModBlocks.ISOTOPE_ZS), e(ModBlocks.CATALYST), e(ModBlocks.EXOTIC), e(ModBlocks.RAD_GLASS),
                            e(ModBlocks.ACTINIUM), e(ModBlocks.PROTACTINIUM), e(ModBlocks.NEPTUNIUM), e(ModBlocks.AMERICIUM),
                            e(ModBlocks.CURIUM), e(ModBlocks.BERKELIUM), e(ModBlocks.CALIFORNIUM), e(ModBlocks.EINSTEINIUM),
                            e(ModBlocks.FERMIUM), e(ModBlocks.MENDELEVIUM), e(ModBlocks.NOBELIUM), e(ModBlocks.LAWRENCIUM)
                            )),
                    new DisplayCategory("Minerals", 0xFFE0B060, List.of(
                            e(ModBlocks.REDSTONE), e(ModBlocks.GLOWSTONE), e(ModBlocks.REFINED_OBSIDIAN), e(ModBlocks.PASTE),
                            e(ModBlocks.BRICK), e(ModBlocks.ANAR), e(ModBlocks.CLAY), e(ModBlocks.CERAMIC),
                            e(ModBlocks.RESIST_SOLID), e(ModBlocks.N_TYPE_SILICON), e(ModBlocks.P_TYPE_SILICON), e(ModBlocks.INSULATOR),
                            e(ModBlocks.SILICON), e(ModBlocks.ROCK), e(ModBlocks.VRSS),
                            e(ModBlocks.NICE), e(ModBlocks.GLOW_MOTE), e(ModBlocks.FERROFLUID), e(ModBlocks.BORON),
                            e(ModBlocks.IODINE), e(ModBlocks.GERMANIUM), e(ModBlocks.ARSENIC), e(ModBlocks.ANTIMONY),
                            e(ModBlocks.TELLURIUM), e(ModBlocks.LANTHANUM), e(ModBlocks.CERIUM), e(ModBlocks.PRASEODYMIUM),
                            e(ModBlocks.NEODYMIUM), e(ModBlocks.PROMETHIUM), e(ModBlocks.SAMARIUM), e(ModBlocks.EUROPIUM),
                            e(ModBlocks.GADOLINIUM), e(ModBlocks.TERBIUM), e(ModBlocks.DYSPROSIUM), e(ModBlocks.HOLMIUM),
                            e(ModBlocks.ERBIUM), e(ModBlocks.THULIUM), e(ModBlocks.YTTERBIUM), e(ModBlocks.LUTETIUM),
                            e(ModBlocks.ASTATINE), e(ModBlocks.TENNESSINE)
                            )),
                    new DisplayCategory("Special", 0xFFAA55FF, List.of(
                            e(ModBlocks.VOID), e(ModBlocks.VIBRANIUM), e(ModBlocks.BROKEN_VIBRANIUM),
                            e(ModBlocks.PORTAL_ORANGE), e(ModBlocks.PORTAL_BLUE),
                            e(ModBlocks.GEL), e(ModBlocks.SPEED_GEL), e(ModBlocks.BOUNCE_GEL),
                            e(ModBlocks.SLIME_GEL), e(ModBlocks.ADHESION_GEL), e(ModBlocks.REFLECTION_GEL)
                            )),
                    new DisplayCategory("Effects", 0xFFAA66FF, List.of(
                            e(ModBlocks.SHRINK), e(ModBlocks.RIME), e(ModBlocks.GLOW), e(ModBlocks.BOYLE)
                            )),
                    new DisplayCategory("Machines", 0xFF9AA0B0, List.of(
                            e(ModBlocks.GRAVITY_ANTI_WELL), e(ModBlocks.EXPLOSION_CHAMBER), e(ModBlocks.HEAT_CHAMBER), e(ModBlocks.HEATER),
                            e(ModBlocks.COOLER), e(ModBlocks.CONTAINMENT_CASING), e(ModBlocks.CONTAINMENT_GLASS), e(ModBlocks.CLONE)
                            )),
                    new DisplayCategory("Devices", 0xFF7FA8D8, List.of(
                            e(ModBlocks.VENT), e(ModBlocks.VACU), e(ModBlocks.PIPE), e(ModBlocks.PPIP),
                            e(ModBlocks.PUMP), e(ModBlocks.STOR), e(ModBlocks.BTRY), e(ModBlocks.ACEL),
                            e(ModBlocks.DCEL), e(ModBlocks.RPEL), e(ModBlocks.PSTN), e(ModBlocks.FRME),
                            e(ModBlocks.HSWC),
                            e(ModBlocks.LED_RED), e(ModBlocks.LED_ORANGE), e(ModBlocks.LED_YELLOW),
                            e(ModBlocks.LED_CHARTREUSE), e(ModBlocks.LED_GREEN), e(ModBlocks.LED_SPRING),
                            e(ModBlocks.LED_CYAN), e(ModBlocks.LED_AZURE), e(ModBlocks.LED_BLUE),
                            e(ModBlocks.LED_VIOLET), e(ModBlocks.LED_MAGENTA), e(ModBlocks.LED_ROSE),
                            e(ModBlocks.LED_RED_DARK), e(ModBlocks.LED_ORANGE_DARK), e(ModBlocks.LED_YELLOW_DARK),
                            e(ModBlocks.LED_CHARTREUSE_DARK), e(ModBlocks.LED_GREEN_DARK), e(ModBlocks.LED_SPRING_DARK),
                            e(ModBlocks.LED_CYAN_DARK), e(ModBlocks.LED_AZURE_DARK), e(ModBlocks.LED_BLUE_DARK),
                            e(ModBlocks.LED_VIOLET_DARK), e(ModBlocks.LED_MAGENTA_DARK), e(ModBlocks.LED_ROSE_DARK)
                            )),
                    new DisplayCategory("Sensors", 0xFF8FC0A8, List.of(
                            e(ModBlocks.DLAY), e(ModBlocks.DTEC), e(ModBlocks.TSNS), e(ModBlocks.PSNS),
                            e(ModBlocks.LSNS), e(ModBlocks.VSNS), e(ModBlocks.LDTC), e(ModBlocks.BCLN),
                            e(ModBlocks.PCLN), e(ModBlocks.FRAY), e(ModBlocks.PVOD), e(ModBlocks.PBCN),
                            e(ModBlocks.HEAC), e(ModBlocks.SHLD), e(ModBlocks.FILT), e(ModBlocks.INVS),
                            e(ModBlocks.DMG)
                            )),
                    new DisplayCategory("Walls", 0xFF90A0B0, List.of(
                            e(ModBlocks.WALL_STONE), e(ModBlocks.WALL_GLASS), e(ModBlocks.WALL_METAL)
                            )),
                    new DisplayCategory("Compounds", 0xFF88D0C0, List.of(
                            e(ModBlocks.HYDROGEN_PEROXIDE), e(ModBlocks.IODIDE), e(ModBlocks.FOAM), e(ModBlocks.SUGAR),
                            e(ModBlocks.SULFURIC_ACID), e(ModBlocks.NITRIC_ACID), e(ModBlocks.NITROGEN_DIOXIDE), e(ModBlocks.COPPER_NITRATE),
                            e(ModBlocks.BAKING_SODA), e(ModBlocks.VINEGAR), e(ModBlocks.SODIUM_ACETATE), e(ModBlocks.SODIUM_ACETATE_SOLID),
                            // salts, acids, bases, hydroxides and oxides (moved here from Powders/Liquids/Minerals):
                            e(ModBlocks.SALT), e(ModBlocks.RUST_POWDER), e(ModBlocks.BASE), e(ModBlocks.ACID),
                            e(ModBlocks.ALUMINA), e(ModBlocks.MOLTEN_SALT), e(ModBlocks.AMMONIA), e(ModBlocks.AMMONIUM_HYDROXIDE),
                            e(ModBlocks.COPPER_SULFATE), e(ModBlocks.SILVER_NITRATE), e(ModBlocks.IRON_SULFATE), e(ModBlocks.ZINC_SULFATE),
                            e(ModBlocks.FERRIC_SULFATE), e(ModBlocks.LEAD_NITRATE), e(ModBlocks.ALUMINUM_SULFATE), e(ModBlocks.COBALT_NITRATE),
                            e(ModBlocks.NICKEL_SULFATE), e(ModBlocks.SILVER_CHLORIDE), e(ModBlocks.COPPER_HYDROXIDE),
                            e(ModBlocks.IRON_II_HYDROXIDE), e(ModBlocks.FERRIC_HYDROXIDE), e(ModBlocks.ALUMINUM_HYDROXIDE),
                            e(ModBlocks.ZINC_HYDROXIDE), e(ModBlocks.LEAD_HYDROXIDE), e(ModBlocks.COBALT_HYDROXIDE),
                            e(ModBlocks.NICKEL_HYDROXIDE), e(ModBlocks.OOBLECK), e(ModBlocks.CORNSTARCH)
                            )),
                    new DisplayCategory("Food", 0xFFE0A060, List.of(
                            e(ModBlocks.VINEGAR), e(ModBlocks.YEAST), e(ModBlocks.BEEF), e(ModBlocks.BREAD),
                            e(ModBlocks.EGG), e(ModBlocks.HONEY), e(ModBlocks.MILK), e(ModBlocks.APPLE),
                            e(ModBlocks.CARROT), e(ModBlocks.POTATO), e(ModBlocks.WHEAT), e(ModBlocks.PORK),
                            e(ModBlocks.CHICKEN), e(ModBlocks.YOLK)
                            )),
                    new DisplayCategory("Bridge", 0xFFC8A060, List.of(
                            e(ModBlocks.BRIDGE_POST), e(ModBlocks.BRIDGE_PLANK), e(ModBlocks.ROPE)
                            )));
        }
        // Alphabetical presentation: tabs by label, entries by element name. NBT indices are
        // unaffected because every entry resolves to its stable flat index by block.
        List<DisplayCategory> sorted = new ArrayList<>(display);
        sorted.sort(java.util.Comparator.comparing(DisplayCategory::label, String.CASE_INSENSITIVE_ORDER));
        for (int i = 0; i < sorted.size(); i++) {
            DisplayCategory dc = sorted.get(i);
            List<Entry> entries = new ArrayList<>(dc.elements());
            entries.sort(java.util.Comparator.comparing(en -> en.block().get().getName().getString(),
                    String.CASE_INSENSITIVE_ORDER));
            sorted.set(i, new DisplayCategory(dc.label(), dc.color(), entries));
        }
        display = List.copyOf(sorted);
        return display;
    }
}
