package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Element table for the per-voxel simulation. Temperatures are in degrees C, hcond is a 0..1 heat
 * conductivity, ignite is the temperature that sets the element off (0 = not flammable).
 *
 * <p>Every element also has a unique <b>weight</b> and <b>reactivity</b>. Weight feeds both buoyancy
 * (through density, kept separately) and reaction probability: light, nimble elements react faster;
 * heavy elements are slower but hit harder. Reactivity is a per-element multiplier so "more reactive"
 * elements actually feel different instead of sharing one global dice roll.</p>
 *
 * <p>The numbers are approximations of The Powder Toy's, not exact copies.</p>
 */
public final class Voxels {
    public enum K { AIR, POWDER, LIQUID, GAS, STATIC }

    private static final List<String> NAMES = new ArrayList<>();
    private static final List<K> KINDS = new ArrayList<>();
    private static final List<Integer> DENS = new ArrayList<>();
    private static final List<Integer> COLORS = new ArrayList<>();
    private static final List<Float> TEMPS = new ArrayList<>();
    private static final List<Float> HCOND = new ArrayList<>();
    private static final List<Integer> IGNITE = new ArrayList<>();
    private static final List<Integer> WEIGHTS = new ArrayList<>();
    private static final List<Float> REACTIVITY = new ArrayList<>();
    private static final Map<String, Integer> BY_NAME = new HashMap<>();

    /** Refreshed on config load/save instead of reading the config for every falling voxel. */
    private static volatile float fallSpeed = 128.0F;
    private static volatile float fallVariation = 0.35F;
    private static volatile int fallCapLoose = 256;
    private static volatile int fallCapBlocks = 512;
    /** Ceiling on cells per pass for one loose voxel (the "Fall cap" slider). */
    private static volatile int fallStepCap = 10;
    /** Global motion multiplier (the "Speed scale" slider), 1.0 = shipped speed. */
    private static volatile float speedScale = 1.0F;
    private static volatile float verticalFall = 1.0F;
    private static volatile float liquidSpeed = 1.0F;
    private static volatile float passesPerTick = 1.0F;
    /** Simulation passes per block tick (the TPS slider); motion is split across them. */
    private static volatile int tpsPasses = 1;
    /** Motion smoothness multiplier (Motion smoothness slider /100); 1.0 = shipped feel. */
    private static volatile float motionSmoothness = 1.0F;

    /** Sim-side motion smoothness (1.0 = shipped). Scales accel gentleness, cooldowns, heading stickiness. */
    public static float motionSmoothness() { return motionSmoothness; }
    /** Rolling deterministic roll for fractional fall steps; sim runs on the server thread only. */
    private static int fallRoll;

    public static void refreshFallSpeed() {
        fallSpeed = Math.max(1.0F, PowderConfig.FALL_SPEED_MULTIPLIER.get().floatValue());
        fallVariation = Math.max(0.0F, PowderConfig.FALL_STEP_VARIATION.get().floatValue());
        fallStepCap = Math.max(1, PowderConfig.FALL_STEP_CAP.get());
        // Locked (no UI slider): speed scale stays at the shipped 100% - fall cap + TPS cover speed.
        speedScale = Math.max(0.01F, Math.min(1.0F, PowderConfig.SPEED_SCALE.get() / 100.0F));
        verticalFall = Math.max(1.0F, Math.min(20.0F, PowderConfig.VERTICAL_FALL_PERCENT.get() / 100.0F));
        liquidSpeed = Math.max(0.01F, Math.min(5.0F, PowderConfig.LIQUID_SPEED_PERCENT.get() / 100.0F));
        tpsPasses = Math.max(1, PowderConfig.SIMULATION_PASSES_PER_STEP.get()); // live: debug slider
        // Passes per game tick: step-counted timers (cohesion, holds, cooldowns) divide by this
        // so raising TPS makes motion faster without shortening their real-time duration.
        int delay = Math.max(1, PowderConfig.PARTICLE_DELAY.get());
        int motion = Math.max(1, PowderConfig.MOTION_PASSES.get());
        int stream = Math.max(1, PowderConfig.STREAM_SPEED.get());
        passesPerTick = Math.max(1.0F, (float) tpsPasses * motion * stream / delay);
        motionSmoothness = Math.max(0.0F, Math.min(3.0F, PowderConfig.MOTION_SMOOTHNESS.get() / 100.0F));
        // The hard cap must scale with the multiplier. It used to be a fixed 8192, so every preset
        // above ~2000 produced exactly the same fall speed and the setting appeared to do nothing.
        // Clamp in long space: at a billion the product overflows int.
        double scale = fallSpeed / PowderConfig.FALL_SPEED_REFERENCE;
        long loose = Math.round(Math.max(1, PowderConfig.MAX_FALL_STEPS_LOOSE.get()) * scale);
        long blocks = Math.round(Math.max(1, PowderConfig.MAX_FALL_STEPS_BLOCKS.get()) * scale);
        fallCapLoose = (int) Math.max(1, Math.min(Integer.MAX_VALUE, loose));
        fallCapBlocks = (int) Math.max(1, Math.min(Integer.MAX_VALUE, blocks));
        // Rebuild the per-element fall table (NAMES is fully populated after class init; the
        // size guard in fallSteps covers any late-registered id).
        int count = NAMES.size();
        int[] table = new int[count];
        for (int i = 0; i < count; i++) table[i] = computeFallSteps(i);
        fallStepsTable = table;
    }

    /** Shared cached multiplier for loose voxels and full-block element forms. */
    public static float fallScale() {
        return fallSpeed * speedScale;
    }

    /** Global motion multiplier from the "Speed scale" slider (1.0 = shipped). */
    public static float speedScale() {
        return speedScale;
    }

    /** Vertical-only speed multiplier (verticalFallPercent / 100); spread and drift are not scaled. */
    public static float verticalFall() {
        return verticalFall;
    }

    /** Liquid-only speed multiplier (1.0 = shipped), from the liquidSpeedPercent config. */
    public static float liquidSpeed() {
        return liquidSpeed;
    }

    /** Simulation passes per game tick; step-counted timers scale by it so TPS is feel-neutral. */
    public static float passesPerTick() {
        return passesPerTick;
    }

    /**
     * General motion scale for everything that does not go through {@link #fallSteps}: gas drift,
     * liquid spreading and energy bouncing. One at the default slider value, zero near the bottom
     * (frozen), up to three at the top.
     */
    public static int flowSteps(int base) {
        if (base <= 0 || !motionAllowed()) return 0;
        // Normalised to the shipped cap (16 cells): one slider drives both the distance a
        // voxel falls and how fast gases and liquids flow. Clamped at 1 so raising the fall
        // cap never accelerates gases past their shipped rate.
        float ratio = Math.min(1.0F, fallStepCap / 16.0F);
        int steps = Math.max(1, Math.min(base * 3, Math.round(base * Math.max(0.0F, ratio))));
        // Scale after the base count, floored at one: slowing the world should not freeze gases.
        return Math.max(1, Math.round(steps * speedScale));
    }

    /** True when the slider is high enough to allow any motion at all this tick. */
    public static boolean motionAllowed() {
        return fallSpeed >= 16.0F;
    }

    /** Turns a fractional step budget into a whole number, spending the fraction randomly. */
    private static int spendFraction(float scaled) {
        // Clamp before the int cast: at the top of the slider the float product can exceed
        // Integer.MAX_VALUE, and a wrapped negative would freeze heavy elements instead.
        if (scaled >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
        if (scaled <= 0.0F) return 0;
        int whole = (int) scaled;
        float frac = scaled - whole;
        if (frac > 0.0F) {
            int h = fallRoll++ * 0x9E3779B1;
            float roll = ((h >>> 8) & 0xFFFF) / 65536.0F;
            if (roll < frac) whole++;
        }
        return whole;
    }

    /** Capped full-block fall steps; the loose-field cap is applied inside {@link #fallSteps(int)}. */
    public static int fallCapBlocks() {
        return fallCapBlocks;
    }

    private static int def(String name, K kind, int density, int color, float temp, float hc, int ignite,
                           int weight, float reactivity) {
        int id = NAMES.size();
        NAMES.add(name); KINDS.add(kind); DENS.add(density); COLORS.add(color);
        TEMPS.add(temp); IGNITE.add(ignite);
        HCOND.add(PT_CONDUCTIVITY.containsKey(name) ? PT_CONDUCTIVITY.get(name) / 250.0F : hc);
        WEIGHTS.add(weight); REACTIVITY.add(reactivity);
        BY_NAME.put(name, id);
        return id;
    }

    /* ---- extra per-element properties (name-keyed; real-world values, sensible defaults) ---- */

    /** Toxicity 0..1: how hard the element harms living matter (poison, heavy metals, radionuclides). */
    private static final java.util.Map<String, Float> PT_TOXICITY = java.util.Map.ofEntries(
        java.util.Map.entry("poison_gas", 1.0F),
        java.util.Map.entry("acid", 0.8F),
        java.util.Map.entry("mercury", 0.75F),
        java.util.Map.entry("mercury_vapor", 0.85F), // boiling mercury's vapor is acutely toxic
        java.util.Map.entry("rad_steam", 0.7F),
        java.util.Map.entry("fallout", 0.7F),
        java.util.Map.entry("uranium", 0.55F),
        java.util.Map.entry("plutonium", 0.85F),
        java.util.Map.entry("polonium", 0.95F),
        java.util.Map.entry("thorium", 0.45F),
        java.util.Map.entry("isotope", 0.4F),
        java.util.Map.entry("nitroglycerin", 0.3F),
        java.util.Map.entry("nitrate", 0.25F),
        java.util.Map.entry("co2", 0.15F),
        java.util.Map.entry("rust_powder", 0.05F)
    );

    /** Radioactivity 0..1: charges toward criticality (drives radioCharge); 0 = inert. */
    private static final java.util.Map<String, Float> PT_RADIOACTIVITY = java.util.Map.ofEntries(
        java.util.Map.entry("uranium", 0.55F),
        java.util.Map.entry("plutonium", 1.0F),
        java.util.Map.entry("polonium", 0.95F),
        java.util.Map.entry("thorium", 0.35F),
        java.util.Map.entry("isotope", 0.5F),      // unstable isotope; it still doesn't charge (see radioactive())
        java.util.Map.entry("rad_steam", 0.25F),   // inert product: reported but not charging
        java.util.Map.entry("fallout", 0.4F),      // inert product: reported but not charging
        java.util.Map.entry("tritium", 0.6F),      // beta emitter; fuses rather than charging here
        java.util.Map.entry("deuterium", 0.02F)
    );

    /** Water solubility 0..1 (real-world ordering; salt and sugar highest, oils/fats zero). */
    private static final java.util.Map<String, Float> PT_SOLUBILITY = java.util.Map.ofEntries(
        java.util.Map.entry("salt", 0.35F),
        java.util.Map.entry("nitrate", 0.75F),
        java.util.Map.entry("distilled_water", 1.0F),
        java.util.Map.entry("water_element", 1.0F),
        java.util.Map.entry("bubble_water", 1.0F),
        java.util.Map.entry("glow", 0.4F),
        java.util.Map.entry("isotope", 0.3F),
        java.util.Map.entry("rust_powder", 0.15F),
        java.util.Map.entry("snow_element", 0.12F),
        java.util.Map.entry("ice", 0.12F),
        java.util.Map.entry("clay", 0.05F),
        java.util.Map.entry("sand_element", 0.02F),
        java.util.Map.entry("coal_dust", 0.02F)
    );

    /** Electrical conductors (metals, water, molten salts, plasma). */
    private static final java.util.Map<String, Boolean> PT_ELECTRIC = java.util.Map.ofEntries(
        java.util.Map.entry("iron", true),
        java.util.Map.entry("molten_iron", true),
        java.util.Map.entry("copper", true),
        java.util.Map.entry("molten_copper", true),
        java.util.Map.entry("gold", true),
        java.util.Map.entry("molten_gold", true),
        java.util.Map.entry("tungsten", true),
        java.util.Map.entry("osmium", true),
        java.util.Map.entry("molten_tungsten", true),
        java.util.Map.entry("aluminum", true),
        java.util.Map.entry("molten_aluminum", true),
        java.util.Map.entry("mercury", true),
        java.util.Map.entry("salt", true),
        java.util.Map.entry("water_element", true),
        java.util.Map.entry("distilled_water", true),
        java.util.Map.entry("bubble_water", true),
        java.util.Map.entry("acid", true),
        java.util.Map.entry("lava_element", true),
        java.util.Map.entry("plasma", true),
        java.util.Map.entry("bmtl", true),
        java.util.Map.entry("glow", true),
        java.util.Map.entry("tin", true),
        java.util.Map.entry("steel", true)
    );

    /** Melting point in ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â°C (real values; +inf-style huge for non-melters). */
    private static final java.util.Map<String, Float> PT_MELTING = java.util.Map.ofEntries(
        java.util.Map.entry("water_element", 0.0F),
        java.util.Map.entry("ice", 0.0F),
        java.util.Map.entry("snow_element", 0.0F),
        java.util.Map.entry("salt", 801.0F),
        java.util.Map.entry("wax", 45.0F),
        java.util.Map.entry("iron", 1538.0F),
        java.util.Map.entry("molten_iron", 1538.0F),
        java.util.Map.entry("copper", 1085.0F),
        java.util.Map.entry("gold", 1064.0F),
        java.util.Map.entry("tungsten", 3422.0F),
        java.util.Map.entry("osmium", 3033.0F),
        java.util.Map.entry("quartz", 1713.0F),
        java.util.Map.entry("stone", 950.0F),
        java.util.Map.entry("glass", 1700.0F),
        java.util.Map.entry("sand_element", 1700.0F),
        java.util.Map.entry("clay", 1100.0F),
        java.util.Map.entry("brick", 1250.0F),
        java.util.Map.entry("ceramic", 1250.0F),
        java.util.Map.entry("lava_element", 700.0F),
        java.util.Map.entry("bismuth", 271.0F),
        java.util.Map.entry("tin", 232.0F),
        java.util.Map.entry("molten_tin", 232.0F),
        java.util.Map.entry("lead", 328.0F),
        java.util.Map.entry("molten_lead", 328.0F),
        java.util.Map.entry("gallium", 29.8F),
        java.util.Map.entry("molten_gallium", 29.8F),
        java.util.Map.entry("zinc", 420.0F),
        java.util.Map.entry("molten_zinc", 420.0F),
        java.util.Map.entry("silver", 962.0F),
        java.util.Map.entry("molten_silver", 962.0F),
        java.util.Map.entry("molten_salt", 801.0F),
        java.util.Map.entry("solid_mercury", -39.0F),
        java.util.Map.entry("steel", 1370.0F),
        java.util.Map.entry("refined_obsidian", 1200.0F),
        java.util.Map.entry("gunpowder", 300.0F)   // detonates first in practice
    );

    /** Boiling point in ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â°C (real values). */
    private static final java.util.Map<String, Float> PT_BOILING = java.util.Map.ofEntries(
        java.util.Map.entry("water_element", 100.0F),
        java.util.Map.entry("mercury", 357.0F),
        java.util.Map.entry("salt", 1465.0F),
        java.util.Map.entry("oil", 300.0F),
        java.util.Map.entry("diesel", 282.0F),
        java.util.Map.entry("acid", 110.0F),
        java.util.Map.entry("nitroglycerin", 200.0F),
        java.util.Map.entry("wax", 370.0F),
        java.util.Map.entry("hydrogen", -253.0F),
        java.util.Map.entry("oxygen", -183.0F),
        java.util.Map.entry("nitrogen", -196.0F),
        java.util.Map.entry("co2", -78.0F),
        java.util.Map.entry("gel", 260.0F),
        java.util.Map.entry("steam", 100.0F),
        java.util.Map.entry("osmium", 5012.0F),
        java.util.Map.entry("lava_element", 1200.0F)
    );

    /**
     * Valence bonding capacity: electrons donated or shared to complete the octet (noble
     * gases: 0, already full). Transition metals carry their common oxidation state.
     * Absent = no table entry (-1, unknown).
     */
    private static final java.util.Map<String, Integer> VALENCE = java.util.Map.ofEntries(
        java.util.Map.entry("hydrogen", 1), java.util.Map.entry("helium", 0),
        java.util.Map.entry("lithium", 1), java.util.Map.entry("beryllium", 2),
        java.util.Map.entry("boron", 3), java.util.Map.entry("carbon", 4),
        java.util.Map.entry("nitrogen", 3), java.util.Map.entry("oxygen", 2),
        java.util.Map.entry("fluorine", 1), java.util.Map.entry("neon", 0),
        java.util.Map.entry("sodium", 1), java.util.Map.entry("magnesium", 2),
        java.util.Map.entry("aluminum", 3), java.util.Map.entry("silicon", 4),
        java.util.Map.entry("phosphorus", 3), java.util.Map.entry("sulfur", 2),
        java.util.Map.entry("chlorine", 1), java.util.Map.entry("argon", 0),
        java.util.Map.entry("potassium", 1), java.util.Map.entry("calcium", 2),
        java.util.Map.entry("scandium", 3), java.util.Map.entry("titanium", 4),
        java.util.Map.entry("vanadium", 5), java.util.Map.entry("chromium", 3),
        java.util.Map.entry("manganese", 2), java.util.Map.entry("iron", 3),
        java.util.Map.entry("cobalt", 2), java.util.Map.entry("nickel", 2),
        java.util.Map.entry("copper", 2), java.util.Map.entry("zinc", 2),
        java.util.Map.entry("gallium", 3), java.util.Map.entry("germanium", 4),
        java.util.Map.entry("arsenic", 3), java.util.Map.entry("selenium", 2),
        java.util.Map.entry("bromine", 1), java.util.Map.entry("krypton", 0),
        java.util.Map.entry("rubidium", 1), java.util.Map.entry("strontium", 2),
        java.util.Map.entry("silver", 1), java.util.Map.entry("cadmium", 2),
        java.util.Map.entry("indium", 3), java.util.Map.entry("tin", 4),
        java.util.Map.entry("antimony", 3), java.util.Map.entry("tellurium", 2),
        java.util.Map.entry("iodine", 1), java.util.Map.entry("xenon", 0),
        java.util.Map.entry("cesium", 1), java.util.Map.entry("barium", 2),
        java.util.Map.entry("lanthanum", 3), java.util.Map.entry("cerium", 3),
        java.util.Map.entry("tungsten", 4), java.util.Map.entry("osmium", 4),
        java.util.Map.entry("mercury", 2), java.util.Map.entry("thallium", 3),
        java.util.Map.entry("lead", 2), java.util.Map.entry("bismuth", 3),
        java.util.Map.entry("platinum", 4), java.util.Map.entry("gold", 3),
        java.util.Map.entry("noble_gas", 0)
    );

    /** Pauling electronegativity (absent = no value, -1: noble gases bond with no one). */
    private static final java.util.Map<String, Float> ELECTRONEGATIVITY = java.util.Map.ofEntries(
        java.util.Map.entry("hydrogen", 2.20F), java.util.Map.entry("lithium", 0.98F),
        java.util.Map.entry("beryllium", 1.57F), java.util.Map.entry("boron", 2.04F),
        java.util.Map.entry("carbon", 2.55F), java.util.Map.entry("nitrogen", 3.04F),
        java.util.Map.entry("oxygen", 3.44F), java.util.Map.entry("fluorine", 3.98F),
        java.util.Map.entry("sodium", 0.93F), java.util.Map.entry("magnesium", 1.31F),
        java.util.Map.entry("aluminum", 1.61F), java.util.Map.entry("silicon", 1.90F),
        java.util.Map.entry("phosphorus", 2.19F), java.util.Map.entry("sulfur", 2.58F),
        java.util.Map.entry("chlorine", 3.16F), java.util.Map.entry("potassium", 0.82F),
        java.util.Map.entry("calcium", 1.00F), java.util.Map.entry("scandium", 1.36F),
        java.util.Map.entry("titanium", 1.54F), java.util.Map.entry("vanadium", 1.63F),
        java.util.Map.entry("chromium", 1.66F), java.util.Map.entry("manganese", 1.55F),
        java.util.Map.entry("iron", 1.83F), java.util.Map.entry("cobalt", 1.88F),
        java.util.Map.entry("nickel", 1.91F), java.util.Map.entry("copper", 1.90F),
        java.util.Map.entry("zinc", 1.65F), java.util.Map.entry("gallium", 1.81F),
        java.util.Map.entry("germanium", 2.01F), java.util.Map.entry("arsenic", 2.18F),
        java.util.Map.entry("selenium", 2.55F), java.util.Map.entry("bromine", 2.96F),
        java.util.Map.entry("rubidium", 0.82F), java.util.Map.entry("strontium", 1.00F),
        java.util.Map.entry("silver", 1.93F), java.util.Map.entry("cadmium", 1.69F),
        java.util.Map.entry("indium", 1.78F), java.util.Map.entry("tin", 1.96F),
        java.util.Map.entry("antimony", 2.05F), java.util.Map.entry("tellurium", 2.10F),
        java.util.Map.entry("iodine", 2.66F), java.util.Map.entry("cesium", 0.79F),
        java.util.Map.entry("barium", 0.89F), java.util.Map.entry("tungsten", 2.36F),
        java.util.Map.entry("mercury", 2.00F), java.util.Map.entry("thallium", 1.62F),
        java.util.Map.entry("lead", 2.33F), java.util.Map.entry("bismuth", 2.02F),
        java.util.Map.entry("platinum", 2.28F), java.util.Map.entry("gold", 2.54F)
    );

    /** Homonuclear single-bond enthalpies in kJ/mol (Pauling bond-energy estimation inputs). */
    private static final java.util.Map<String, Float> BOND_D = java.util.Map.ofEntries(
        java.util.Map.entry("hydrogen", 436.0F), java.util.Map.entry("nitrogen", 946.0F),
        java.util.Map.entry("oxygen", 146.0F), java.util.Map.entry("fluorine", 159.0F),
        java.util.Map.entry("chlorine", 243.0F), java.util.Map.entry("bromine", 193.0F),
        java.util.Map.entry("iodine", 151.0F), java.util.Map.entry("carbon", 346.0F),
        java.util.Map.entry("silicon", 226.0F), java.util.Map.entry("phosphorus", 201.0F),
        java.util.Map.entry("sulfur", 266.0F), java.util.Map.entry("sodium", 72.0F),
        java.util.Map.entry("magnesium", 148.0F)
    );

    /** Valence bonding capacity of an element voxel (-1 unknown, 0 = full octet/inert). */
    public static int valenceOf(int id) {
        Integer v = id > 0 && id < NAMES.size() ? VALENCE.get(NAMES.get(id)) : null;
        return v == null ? -1 : v;
    }

    /** Pauling electronegativity (-1 when the element has no usable value). */
    public static float electronegativityOf(int id) {
        Float v = id > 0 && id < NAMES.size() ? ELECTRONEGATIVITY.get(NAMES.get(id)) : null;
        return v == null ? -1.0F : v;
    }

    public static final int BOND_NONE = 0, BOND_COVALENT = 1, BOND_POLAR = 2, BOND_IONIC = 3;

    /**
     * Bond character from the electronegativity gap (Pauling's rule): a full octet bonds
     * with no one; dEN >= 1.7 is ionic (electrons transfer outright), 0.8-1.7 polar
     * covalent, below that covalent sharing. Unknown EN falls back to covalent.
     */
    public static int bondType(int a, int b) {
        if (valenceOf(a) == 0 || valenceOf(b) == 0) return BOND_NONE;
        float ea = electronegativityOf(a), eb = electronegativityOf(b);
        if (ea < 0.0F || eb < 0.0F) return BOND_COVALENT;
        float d = Math.abs(ea - eb);
        if (d >= 1.7F) return BOND_IONIC;
        if (d >= 0.8F) return BOND_POLAR;
        return BOND_COVALENT;
    }

    /**
     * Estimated A-B bond enthalpy in kJ/mol by Pauling's formula:
     * D(A-B) = sqrt(D(A-A).D(B-B)) + 96.5.(dEN)^2 - the ionic term is why salts form hot.
     */
    public static float bondEnergyKJ(int a, int b) {
        float da = bondD(a), db = bondD(b);
        float ea = electronegativityOf(a), eb = electronegativityOf(b);
        float d = (ea >= 0.0F && eb >= 0.0F) ? Math.abs(ea - eb) : 0.0F;
        return (float) Math.sqrt(da * db) + 96.5F * d * d;
    }

    private static float bondD(int id) {
        Float v = id > 0 && id < NAMES.size() ? BOND_D.get(NAMES.get(id)) : null;
        return v == null ? 250.0F : v;
    }

    /** Atomic number for every periodic-table element name (absent = not an element). */
    private static final java.util.Map<String, Integer> PT_Z = java.util.Map.ofEntries(
        java.util.Map.entry("hydrogen", 1),
        java.util.Map.entry("helium", 2),
        java.util.Map.entry("lithium", 3),
        java.util.Map.entry("beryllium", 4),
        java.util.Map.entry("boron", 5),
        java.util.Map.entry("carbon", 6),
        java.util.Map.entry("nitrogen", 7),
        java.util.Map.entry("oxygen", 8),
        java.util.Map.entry("fluorine", 9),
        java.util.Map.entry("neon", 10),
        java.util.Map.entry("sodium", 11),
        java.util.Map.entry("magnesium", 12),
        java.util.Map.entry("aluminum", 13),
        java.util.Map.entry("silicon", 14),
        java.util.Map.entry("phosphorus", 15),
        java.util.Map.entry("sulfur", 16),
        java.util.Map.entry("chlorine", 17),
        java.util.Map.entry("argon", 18),
        java.util.Map.entry("potassium", 19),
        java.util.Map.entry("calcium", 20),
        java.util.Map.entry("scandium", 21),
        java.util.Map.entry("titanium", 22),
        java.util.Map.entry("vanadium", 23),
        java.util.Map.entry("chromium", 24),
        java.util.Map.entry("manganese", 25),
        java.util.Map.entry("iron", 26),
        java.util.Map.entry("cobalt", 27),
        java.util.Map.entry("nickel", 28),
        java.util.Map.entry("copper", 29),
        java.util.Map.entry("zinc", 30),
        java.util.Map.entry("gallium", 31),
        java.util.Map.entry("germanium", 32),
        java.util.Map.entry("arsenic", 33),
        java.util.Map.entry("selenium", 34),
        java.util.Map.entry("bromine", 35),
        java.util.Map.entry("krypton", 36),
        java.util.Map.entry("rubidium", 37),
        java.util.Map.entry("strontium", 38),
        java.util.Map.entry("yttrium", 39),
        java.util.Map.entry("zirconium", 40),
        java.util.Map.entry("niobium", 41),
        java.util.Map.entry("molybdenum", 42),
        java.util.Map.entry("technetium", 43),
        java.util.Map.entry("ruthenium", 44),
        java.util.Map.entry("rhodium", 45),
        java.util.Map.entry("palladium", 46),
        java.util.Map.entry("silver", 47),
        java.util.Map.entry("cadmium", 48),
        java.util.Map.entry("indium", 49),
        java.util.Map.entry("tin", 50),
        java.util.Map.entry("antimony", 51),
        java.util.Map.entry("tellurium", 52),
        java.util.Map.entry("iodine", 53),
        java.util.Map.entry("xenon", 54),
        java.util.Map.entry("cesium", 55),
        java.util.Map.entry("barium", 56),
        java.util.Map.entry("lanthanum", 57),
        java.util.Map.entry("cerium", 58),
        java.util.Map.entry("praseodymium", 59),
        java.util.Map.entry("neodymium", 60),
        java.util.Map.entry("promethium", 61),
        java.util.Map.entry("samarium", 62),
        java.util.Map.entry("europium", 63),
        java.util.Map.entry("gadolinium", 64),
        java.util.Map.entry("terbium", 65),
        java.util.Map.entry("dysprosium", 66),
        java.util.Map.entry("holmium", 67),
        java.util.Map.entry("erbium", 68),
        java.util.Map.entry("thulium", 69),
        java.util.Map.entry("ytterbium", 70),
        java.util.Map.entry("lutetium", 71),
        java.util.Map.entry("hafnium", 72),
        java.util.Map.entry("tantalum", 73),
        java.util.Map.entry("tungsten", 74),
        java.util.Map.entry("rhenium", 75),
        java.util.Map.entry("osmium", 76),
        java.util.Map.entry("iridium", 77),
        java.util.Map.entry("platinum", 78),
        java.util.Map.entry("gold", 79),
        java.util.Map.entry("mercury", 80),
        java.util.Map.entry("thallium", 81),
        java.util.Map.entry("lead", 82),
        java.util.Map.entry("bismuth", 83),
        java.util.Map.entry("polonium", 84),
        java.util.Map.entry("astatine", 85),
        java.util.Map.entry("radon", 86),
        java.util.Map.entry("francium", 87),
        java.util.Map.entry("radium", 88),
        java.util.Map.entry("actinium", 89),
        java.util.Map.entry("thorium", 90),
        java.util.Map.entry("protactinium", 91),
        java.util.Map.entry("uranium", 92),
        java.util.Map.entry("neptunium", 93),
        java.util.Map.entry("plutonium", 94),
        java.util.Map.entry("americium", 95),
        java.util.Map.entry("curium", 96),
        java.util.Map.entry("berkelium", 97),
        java.util.Map.entry("californium", 98),
        java.util.Map.entry("einsteinium", 99),
        java.util.Map.entry("fermium", 100),
        java.util.Map.entry("mendelevium", 101),
        java.util.Map.entry("nobelium", 102),
        java.util.Map.entry("lawrencium", 103),
        java.util.Map.entry("rutherfordium", 104),
        java.util.Map.entry("dubnium", 105),
        java.util.Map.entry("seaborgium", 106),
        java.util.Map.entry("bohrium", 107),
        java.util.Map.entry("hassium", 108),
        java.util.Map.entry("meitnerium", 109),
        java.util.Map.entry("darmstadtium", 110),
        java.util.Map.entry("roentgenium", 111),
        java.util.Map.entry("copernicium", 112),
        java.util.Map.entry("nihonium", 113),
        java.util.Map.entry("flerovium", 114),
        java.util.Map.entry("moscovium", 115),
        java.util.Map.entry("livermorium", 116),
        java.util.Map.entry("tennessine", 117),
        java.util.Map.entry("oganesson", 118)
    );

    /** Chemistry family: 1 alkali, 2 alkaline, 3 transition, 4 post-transition, 5 metalloid,
     *  6 nonmetal, 7 halogen, 8 noble gas, 9 lanthanide, 10 actinide. 0 = not periodic. */
    private static final java.util.Map<String, Integer> PT_FAMILY = java.util.Map.ofEntries(
        java.util.Map.entry("hydrogen", 6),
        java.util.Map.entry("helium", 8),
        java.util.Map.entry("lithium", 1),
        java.util.Map.entry("beryllium", 2),
        java.util.Map.entry("boron", 5),
        java.util.Map.entry("carbon", 6),
        java.util.Map.entry("nitrogen", 6),
        java.util.Map.entry("oxygen", 6),
        java.util.Map.entry("fluorine", 7),
        java.util.Map.entry("neon", 8),
        java.util.Map.entry("sodium", 1),
        java.util.Map.entry("magnesium", 2),
        java.util.Map.entry("aluminum", 4),
        java.util.Map.entry("silicon", 5),
        java.util.Map.entry("phosphorus", 6),
        java.util.Map.entry("sulfur", 6),
        java.util.Map.entry("chlorine", 7),
        java.util.Map.entry("argon", 8),
        java.util.Map.entry("potassium", 1),
        java.util.Map.entry("calcium", 2),
        java.util.Map.entry("scandium", 3),
        java.util.Map.entry("titanium", 3),
        java.util.Map.entry("vanadium", 3),
        java.util.Map.entry("chromium", 3),
        java.util.Map.entry("manganese", 3),
        java.util.Map.entry("iron", 3),
        java.util.Map.entry("cobalt", 3),
        java.util.Map.entry("nickel", 3),
        java.util.Map.entry("copper", 3),
        java.util.Map.entry("zinc", 3),
        java.util.Map.entry("gallium", 4),
        java.util.Map.entry("germanium", 5),
        java.util.Map.entry("arsenic", 5),
        java.util.Map.entry("selenium", 6),
        java.util.Map.entry("bromine", 7),
        java.util.Map.entry("krypton", 8),
        java.util.Map.entry("rubidium", 1),
        java.util.Map.entry("strontium", 2),
        java.util.Map.entry("yttrium", 3),
        java.util.Map.entry("zirconium", 3),
        java.util.Map.entry("niobium", 3),
        java.util.Map.entry("molybdenum", 3),
        java.util.Map.entry("technetium", 3),
        java.util.Map.entry("ruthenium", 3),
        java.util.Map.entry("rhodium", 3),
        java.util.Map.entry("palladium", 3),
        java.util.Map.entry("silver", 3),
        java.util.Map.entry("cadmium", 3),
        java.util.Map.entry("indium", 4),
        java.util.Map.entry("tin", 4),
        java.util.Map.entry("antimony", 5),
        java.util.Map.entry("tellurium", 5),
        java.util.Map.entry("iodine", 7),
        java.util.Map.entry("xenon", 8),
        java.util.Map.entry("cesium", 1),
        java.util.Map.entry("barium", 2),
        java.util.Map.entry("lanthanum", 9),
        java.util.Map.entry("cerium", 9),
        java.util.Map.entry("praseodymium", 9),
        java.util.Map.entry("neodymium", 9),
        java.util.Map.entry("promethium", 9),
        java.util.Map.entry("samarium", 9),
        java.util.Map.entry("europium", 9),
        java.util.Map.entry("gadolinium", 9),
        java.util.Map.entry("terbium", 9),
        java.util.Map.entry("dysprosium", 9),
        java.util.Map.entry("holmium", 9),
        java.util.Map.entry("erbium", 9),
        java.util.Map.entry("thulium", 9),
        java.util.Map.entry("ytterbium", 9),
        java.util.Map.entry("lutetium", 9),
        java.util.Map.entry("hafnium", 3),
        java.util.Map.entry("tantalum", 3),
        java.util.Map.entry("tungsten", 3),
        java.util.Map.entry("rhenium", 3),
        java.util.Map.entry("osmium", 3),
        java.util.Map.entry("iridium", 3),
        java.util.Map.entry("platinum", 3),
        java.util.Map.entry("gold", 3),
        java.util.Map.entry("mercury", 4),
        java.util.Map.entry("thallium", 4),
        java.util.Map.entry("lead", 4),
        java.util.Map.entry("bismuth", 4),
        java.util.Map.entry("polonium", 4),
        java.util.Map.entry("astatine", 7),
        java.util.Map.entry("radon", 8),
        java.util.Map.entry("francium", 1),
        java.util.Map.entry("radium", 2),
        java.util.Map.entry("actinium", 10),
        java.util.Map.entry("thorium", 10),
        java.util.Map.entry("protactinium", 10),
        java.util.Map.entry("uranium", 10),
        java.util.Map.entry("neptunium", 10),
        java.util.Map.entry("plutonium", 10),
        java.util.Map.entry("americium", 10),
        java.util.Map.entry("curium", 10),
        java.util.Map.entry("berkelium", 10),
        java.util.Map.entry("californium", 10),
        java.util.Map.entry("einsteinium", 10),
        java.util.Map.entry("fermium", 10),
        java.util.Map.entry("mendelevium", 10),
        java.util.Map.entry("nobelium", 10),
        java.util.Map.entry("lawrencium", 10),
        java.util.Map.entry("rutherfordium", 3),
        java.util.Map.entry("dubnium", 3),
        java.util.Map.entry("seaborgium", 3),
        java.util.Map.entry("bohrium", 3),
        java.util.Map.entry("hassium", 3),
        java.util.Map.entry("meitnerium", 3),
        java.util.Map.entry("darmstadtium", 3),
        java.util.Map.entry("roentgenium", 3),
        java.util.Map.entry("copernicium", 3),
        java.util.Map.entry("nihonium", 4),
        java.util.Map.entry("flerovium", 4),
        java.util.Map.entry("moscovium", 4),
        java.util.Map.entry("livermorium", 4),
        java.util.Map.entry("tennessine", 7),
        java.util.Map.entry("oganesson", 8)
    );

    /** Element id by atomic number, built lazily so it sees the finished name table. */
    private static int[] zToId;

    public static int atomicNumber(int id) {
        if (id <= 0 || id >= NAMES.size()) return 0;
        return PT_Z.getOrDefault(NAMES.get(id), 0);
    }

    public static int family(int id) {
        if (id <= 0 || id >= NAMES.size()) return 0;
        return PT_FAMILY.getOrDefault(NAMES.get(id), 0);
    }

    public static int byZ(int z) {
        if (z <= 0 || z > 118) return 0;
        int[] table = zToId;
        if (table == null) {
            table = new int[119];
            for (java.util.Map.Entry<String, Integer> en : PT_Z.entrySet()) {
                Integer id = BY_NAME.get(en.getKey());
                if (id != null && en.getValue() > 0 && en.getValue() < table.length) table[en.getValue()] = id;
            }
            zToId = table;
        }
        return table[z];
    }

    public static float toxicity(int id) { return PT_TOXICITY.getOrDefault(NAMES.get(id), 0.0F); }
    public static float radioactivity(int id) { return PT_RADIOACTIVITY.getOrDefault(NAMES.get(id), 0.0F); }
    public static float solubility(int id) { return PT_SOLUBILITY.getOrDefault(NAMES.get(id), 0.0F); }
    public static boolean conductive(int id) { return PT_ELECTRIC.getOrDefault(NAMES.get(id), false); }
    public static float meltingPoint(int id) { return PT_MELTING.getOrDefault(NAMES.get(id), Float.MAX_VALUE); }
    public static float boilingPoint(int id) { return PT_BOILING.getOrDefault(NAMES.get(id), Float.MAX_VALUE); }
    /** Combustible: has an ignition temperature, or is a known fuel even without one. */
    public static boolean flammable(int id) {
        return ignite(id) > 0 || id == NAPALM || id == FUSE || id == GUNPOWDER || id == THERMITE;
    }

    /**
     * Charging toward criticality. Real-world rule: technetium and promethium have no stable
     * isotope, and everything from polonium (Z 84) up is radioactive. Decay products (rad steam,
     * fallout), tritium (which fuses instead) and isotope stay inert here, while still reporting a
     * {@link #radioactivity} value.
     */
    public static boolean radioactive(int id) {
        int z = atomicNumber(id);
        return z == 43 || z == 61 || z >= 84;
    }

    /** Powder Toy heat conductivity (0ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã…â€œ250), used as a per-tick chance of exchanging heat with a neighbour. */
    private static final java.util.Map<String, Integer> PT_CONDUCTIVITY = java.util.Map.ofEntries(
        java.util.Map.entry("water_element", 29),
        java.util.Map.entry("deuterium", 29), // heavy water conducts like water, not like vibranium
        java.util.Map.entry("oil", 42),
        java.util.Map.entry("acid", 34),
        java.util.Map.entry("mercury", 64), // real k~8 W/mK: a poor conductor for a metal (hc ~0.26)
        java.util.Map.entry("lava_element", 60),
        java.util.Map.entry("gel", 29),
        java.util.Map.entry("salt", 110),
        java.util.Map.entry("sand_element", 150),
        java.util.Map.entry("coal_dust", 200),
        java.util.Map.entry("gunpowder", 97),
        java.util.Map.entry("thermite", 211),
        java.util.Map.entry("wax", 44),
        java.util.Map.entry("wood", 80), // wood insulates (real k~0.15); was metal-tier 164
        java.util.Map.entry("nitrate", 50),
        java.util.Map.entry("tnt", 88),
        java.util.Map.entry("diesel", 42),
        java.util.Map.entry("anar", 70),
        java.util.Map.entry("catalyst", 88),
        java.util.Map.entry("stone", 150),
        java.util.Map.entry("glass", 150),
        java.util.Map.entry("ice", 46),
        java.util.Map.entry("snow_element", 46),
        java.util.Map.entry("steam", 48),
        java.util.Map.entry("smoke", 88),
        java.util.Map.entry("flame", 88),
        java.util.Map.entry("uranium", 251),
        java.util.Map.entry("plutonium", 251),
        java.util.Map.entry("void", 251),
        java.util.Map.entry("vibranium", 251),
        java.util.Map.entry("copper", 251),
        java.util.Map.entry("iron", 251),
        java.util.Map.entry("gold", 251),
        java.util.Map.entry("molten_iron", 211),
        java.util.Map.entry("molten_copper", 211),
        java.util.Map.entry("molten_gold", 211),
        java.util.Map.entry("molten_tin", 112),    // real k~66 -> hc ~0.45
        java.util.Map.entry("molten_lead", 75),    // real k~35 -> hc ~0.30
        java.util.Map.entry("molten_zinc", 137),   // real k~116 -> hc ~0.55
        java.util.Map.entry("molten_silver", 251), // real k~429 -> best conductor, hc 1.0
        java.util.Map.entry("molten_salt", 110),
        java.util.Map.entry("solid_mercury", 64),
        java.util.Map.entry("mercury_vapor", 20),
        java.util.Map.entry("clay", 70),
        java.util.Map.entry("paste", 29),
        java.util.Map.entry("brick", 70), // fired clay insulates like clay (70), not vibranium
        java.util.Map.entry("tungsten", 251),
        java.util.Map.entry("molten_tungsten", 251),
        java.util.Map.entry("molten_aluminum", 180),
        java.util.Map.entry("co2", 88),
        java.util.Map.entry("oxygen", 70),
        java.util.Map.entry("hydrogen", 251),
        java.util.Map.entry("fog", 100),
        java.util.Map.entry("boyle", 42),
        java.util.Map.entry("bubble_water", 29),
        java.util.Map.entry("distilled_water", 23),
        java.util.Map.entry("isotope", 29),
        java.util.Map.entry("sawdust", 70),
        java.util.Map.entry("rust_powder", 70),
        java.util.Map.entry("glow", 44),
        java.util.Map.entry("rime", 100),
        java.util.Map.entry("invisible", 164),
        java.util.Map.entry("noble_gas", 106),
        java.util.Map.entry("plasma", 5),
        java.util.Map.entry("exotic", 250),
        java.util.Map.entry("bmtl", 251),
        java.util.Map.entry("ceramic", 35),
        java.util.Map.entry("molten_ceramic", 35),
        java.util.Map.entry("quartz", 3),
        java.util.Map.entry("molten_quartz", 3),
        java.util.Map.entry("photon", 251),
        java.util.Map.entry("electron", 251),
        java.util.Map.entry("neutron", 60),
        java.util.Map.entry("proton", 61),
        java.util.Map.entry("blue_photon", 251),
        java.util.Map.entry("red_photon", 251),
        java.util.Map.entry("leaf", 40),
        java.util.Map.entry("seed", 40),
        java.util.Map.entry("acorn", 40),
        java.util.Map.entry("worm", 40),
        java.util.Map.entry("mycelium", 40),
        java.util.Map.entry("mushroom", 40),
        java.util.Map.entry("plant", 65),
        java.util.Map.entry("vine", 65),
        java.util.Map.entry("trunk", 164),
        java.util.Map.entry("dirt_element", 70),
        java.util.Map.entry("gravity", 70)
    );

    /** Powder Toy weight scale: gases 1-2, energy -1, liquids 0-49, powders 50-99, solids 100. */
    private static final java.util.Map<String, Integer> PT_WEIGHT = java.util.Map.ofEntries(
        java.util.Map.entry("flame", 1),
        java.util.Map.entry("steam", 1),
        java.util.Map.entry("smoke", 1),
        java.util.Map.entry("poison_gas", 1),
        java.util.Map.entry("tritium", 1),
        java.util.Map.entry("rad_steam", 1),
        java.util.Map.entry("co2", 1),
        java.util.Map.entry("oxygen", 1),
        java.util.Map.entry("hydrogen", 1),
        java.util.Map.entry("fog", 1),
        java.util.Map.entry("plasma", 1),
        java.util.Map.entry("noble_gas", 2),
        java.util.Map.entry("neutron", -1),
        java.util.Map.entry("photon", -1),
        java.util.Map.entry("electron", -1),
        java.util.Map.entry("proton", -1),
        java.util.Map.entry("blue_photon", -1),
        java.util.Map.entry("red_photon", -1),
        java.util.Map.entry("water_element", 30),
        java.util.Map.entry("distilled_water", 30),
        java.util.Map.entry("bubble_water", 30),
        java.util.Map.entry("deuterium", 32),
        java.util.Map.entry("oil", 20),
        java.util.Map.entry("diesel", 18),
        java.util.Map.entry("catalyst", 20),
        java.util.Map.entry("boyle", 25),
        java.util.Map.entry("acid", 35),
        java.util.Map.entry("napalm", 25),
        java.util.Map.entry("gel", 40),
        // Gels are powders now: they pile like sand, but are very light so they barely sink or spread.
        // Bounce is intentionally lighter than speed, so a mixed pile settles bounce on top.
        java.util.Map.entry("speed_gel", 9),
        java.util.Map.entry("bounce_gel", 8),
        // Liquid-metal density order audited to real densities (sink = weight+15):
        // Au 19.3 > W ~17 > Hg 13.5 > Pb 10.7 > Ag 9.3 > Cu 9.0 > Fe 7.9 > Sn 7.0 > Zn 6.6,
        // all above lava (~2.6), quartz/clay melts (~2), molten salt (2.17), water (30->45 sink).
        java.util.Map.entry("lava_element", 32),
        java.util.Map.entry("mercury", 46),
        java.util.Map.entry("glow", 30),
        java.util.Map.entry("isotope", 40),
        java.util.Map.entry("molten_iron", 37),
        java.util.Map.entry("molten_copper", 39),
        java.util.Map.entry("molten_gold", 49),
        java.util.Map.entry("molten_tungsten", 47),
        java.util.Map.entry("molten_aluminum", 25),
        java.util.Map.entry("molten_quartz", 31),
        java.util.Map.entry("molten_clay", 30),
        java.util.Map.entry("molten_ceramic", 30),
        java.util.Map.entry("molten_tin", 35),
        java.util.Map.entry("molten_lead", 43),
        java.util.Map.entry("molten_zinc", 34),
        java.util.Map.entry("molten_silver", 41),
        java.util.Map.entry("molten_salt", 32),
        java.util.Map.entry("bmtl", 49),
        java.util.Map.entry("salt", 65),
        java.util.Map.entry("sand_element", 60),
        java.util.Map.entry("gunpowder", 55),
        java.util.Map.entry("thermite", 90),
        java.util.Map.entry("coal_dust", 60),
        java.util.Map.entry("sawdust", 52),
        java.util.Map.entry("rust_powder", 58),
        java.util.Map.entry("wax", 52),
        java.util.Map.entry("clay", 58),
        java.util.Map.entry("paste", 57),
        java.util.Map.entry("nitrate", 60),
        java.util.Map.entry("tnt", 58),
        java.util.Map.entry("anar", 62),
        java.util.Map.entry("exotic", 95),
        java.util.Map.entry("snow_element", 55),
        java.util.Map.entry("dirt_element", 65),
        java.util.Map.entry("stone", 90),
        java.util.Map.entry("uranium", 98),
        java.util.Map.entry("plutonium", 98),
        java.util.Map.entry("fallout", 88),
        java.util.Map.entry("gravity", 100),
        java.util.Map.entry("wood", 60),
        java.util.Map.entry("leaf", 52),
        java.util.Map.entry("seed", 52),
        java.util.Map.entry("acorn", 54),
        java.util.Map.entry("worm", 56),
        java.util.Map.entry("mycelium", 56),
        java.util.Map.entry("mushroom", 52),
        java.util.Map.entry("vine", 52),
        java.util.Map.entry("bismuth", 96),
        java.util.Map.entry("thorium", 96),
        java.util.Map.entry("polonium", 96)
    );

    public static final int AIR = def("air", K.AIR, 0, 0, 22, 0, 0, 0, 0.0F);
    // powders
    public static final int SALT = def("salt", K.POWDER, 22, 0xF2E9E4, 22, 0.43F, 0, 72, 0.65F);
    public static final int GUNPOWDER = def("gunpowder", K.POWDER, 17, 0x4A4A63, 22, 0.10F, 300, 52, 1.20F);
    public static final int THERMITE = def("thermite", K.POWDER, 30, 0xDE670F, 22, 0.30F, 600, 141, 1.05F);
    public static final int COAL_DUST = def("coal_dust", K.POWDER, 12, 0x2B2430, 22, 0.25F, 520, 34, 0.90F);
    public static final int SAND_ELEMENT = def("sand_element", K.POWDER, 16, 0xE6C463, 22, 0.43F, 0, 81, 0.55F);
    public static final int NITROGLYCERIN = def("nitroglycerin", K.POWDER, 16, 0xE8E27A, 22, 0.20F, 150, 95, 1.35F);
    public static final int WAX = def("wax", K.POWDER, 9, 0xF0D67A, 22, 0.10F, 0, 19, 0.60F);
    public static final int WOOD = def("wood", K.POWDER, 12, 0x8A5522, 22, 0.35F, 250, 50, 0.70F);
    public static final int BOMB = def("bomb", K.POWDER, 15, 0xC22222, 22, 0.20F, 250, 64, 1.10F);
    public static final int FIREWORKS_POWDER = def("fireworks_powder", K.POWDER, 14, 0xE130E0, 22, 0.20F, 250, 46, 1.25F);
    public static final int BROKEN_VIBRANIUM = def("broken_vibranium", K.POWDER, 20, 0x0A8F8F, 22, 0.50F, 0, 105, 0.40F);
    public static final int STONE = def("stone", K.POWDER, 40, 0x8C8C8C, 22, 0.59F, 0, 162, 0.30F);
    // liquids
    public static final int WATER_ELEMENT = def("water_element", K.LIQUID, 10, 0x2360E9, 20, 0.11F, 0, 31, 0.70F);
    public static final int OIL = def("oil", K.LIQUID, 8, 0x3A2A18, 22, 0.16F, 250, 14, 0.95F);
    public static final int NAPALM = def("napalm", K.LIQUID, 9, 0xF6630E, 22, 0.16F, 200, 17, 1.15F);
    public static final int GEL = def("gel", K.LIQUID, 11, 0xF97FC3, 22, 0.10F, 120, 28, 0.45F);
    public static final int ACID = def("acid", K.LIQUID, 12, 0x8CF53A, 22, 0.34F, 0, 41, 1.30F);
    public static final int LAVA_ELEMENT = def("lava_element", K.LIQUID, 31, 0xFF5A0A, 2200, 0.24F, 0, 152, 1.40F);
    public static final int MERCURY = def("mercury", K.LIQUID, 135, 0xA8C8E8, 22, 0.98F, 0, 255, 0.75F);
    // gases
    public static final int FLAME = def("flame", K.GAS, 1, 0xFF9412, 700, 0.35F, 0, 2, 1.50F);
    public static final int STEAM = def("steam", K.GAS, 2, 0x9AC5EE, 110, 0.50F, 0, 4, 0.52F);
    public static final int SMOKE = def("smoke", K.GAS, 3, 0x66666C, 120, 0.30F, 0, 6, 0.42F);
    public static final int POISON_GAS = def("poison_gas", K.GAS, 40, 0x43C543, 22, 0.10F, 0, 47, 0.80F);
    // solids
    public static final int URANIUM = def("uranium", K.POWDER, 78, 0x4FD62B, 22, 0.40F, 350, 250, 1.00F);
    public static final int PLUTONIUM = def("plutonium", K.POWDER, 82, 0x389AF0, 22, 0.40F, 320, 255, 1.32F);
    public static final int C4 = def("c4", K.STATIC, 0, 0x3B8E3B, 22, 0.20F, 400, 88, 1.02F);
    public static final int FUSE = def("fuse", K.STATIC, 0, 0xC06A22, 22, 0.20F, 250, 38, 0.92F);
    public static final int VOID = def("void", K.STATIC, 0, 0x2A0845, 22, 0.0F, 0, 255, 2.00F);
    public static final int VIBRANIUM = def("vibranium", K.STATIC, 0, 0x08D9D9, 22, 0.90F, 0, 200, 0.85F);
    public static final int CONTAINMENT_CASING = def("containment_casing", K.STATIC, 0, 0x5F6E86, 22, 0.50F, 0, 175, 0.20F);
    public static final int HEATER = def("heater", K.STATIC, 0, 0xE8661A, 600, 0.90F, 0, 188, 1.08F);
    // internal products (not placeable from the wand)
    public static final int GLASS = def("glass", K.STATIC, 0, 0x78C7E1, 22, 0.40F, 0, 100, 0.12F);
    public static final int ICE = def("ice", K.STATIC, 0, 0x45B7EE, -5, 0.24F, 0, 39, 0.38F);

    public static final int GRAVITY = def("gravity", K.STATIC, 0, 0x7817FF, 22, 0.30F, 0, 219, 0.62F);

    // ---- Powder Toy radioactive tab (placeable) ----
    public static final int POLONIUM = def("polonium", K.POWDER, 70, 0xC8FA3C, 80, 0.55F, 260, 255, 1.45F);
    public static final int THORIUM = def("thorium", K.POWDER, 68, 0x7FA85C, 30, 0.35F, 400, 238, 0.90F);
    public static final int BISMUTH = def("bismuth", K.STATIC, 0, 0xE8A8D8, 22, 0.70F, 0, 212, 0.55F);
    public static final int FALLOUT = def("fallout", K.POWDER, 18, 0x8CBA32, 40, 0.20F, 0, 69, 0.85F);
    public static final int DEUTERIUM = def("deuterium", K.LIQUID, 11, 0x4A93FF, 10, 0.15F, 600, 35, 0.95F);
    public static final int TRITIUM = def("tritium", K.GAS, 4, 0x5CFAB4, 30, 0.40F, 350, 8, 1.10F);
    public static final int RAD_STEAM = def("rad_steam", K.GAS, 3, 0x9CF860, 140, 0.45F, 500, 7, 0.90F);


    // ---- Life tab ----
    public static final int DIRT = def("dirt_element", K.POWDER, 22, 0x7A4C24, 22, 0.35F, 0, 56, 0.25F);
    public static final int LEAF = def("leaf", K.STATIC, 0, 0x3B9427, 22, 0.40F, 180, 12, 0.35F);
    public static final int SEED = def("seed", K.POWDER, 12, 0xCFB049, 22, 0.20F, 200, 18, 0.40F);
    public static final int ACORN = def("acorn", K.POWDER, 16, 0x99601F, 22, 0.25F, 220, 35, 0.45F);
    public static final int WORM = def("worm", K.POWDER, 14, 0xD87488, 22, 0.30F, 120, 28, 0.55F);
    public static final int MYCELIUM = def("mycelium", K.POWDER, 15, 0x7D5A86, 22, 0.35F, 0, 44, 0.50F);
    public static final int MUSHROOM = def("mushroom", K.POWDER, 8, 0xC9332F, 22, 0.30F, 160, 15, 0.40F);
    public static final int SNOW = def("snow_element", K.POWDER, 10, 0xA1CAF7, -2, 0.55F, 0, 14, 0.20F);
    public static final int PLANT = def("plant", K.STATIC, 0, 0x2C9440, 22, 0.45F, 200, 50, 0.30F);
    public static final int VINE = def("vine", K.STATIC, 0, 0x1F7524, 22, 0.40F, 190, 10, 0.35F);
    /* Energy particles: sprayed like any element, but they live as light gas-like voxels that drift and fade. */
    public static final int NEUTRON = def("neutron", K.GAS, 2, 0x9A90B8, 22, 0.50F, 0, 3, 0.60F);
    public static final int PROTON = def("proton", K.GAS, 2, 0xD04A55, 22, 0.50F, 0, 3, 0.70F);
    public static final int PHOTON = def("photon", K.GAS, 1, 0xFFE25A, 22, 0.50F, 0, 1, 1.00F);
    public static final int ELECTRON = def("electron", K.GAS, 1, 0x3D7CFF, 22, 0.50F, 0, 1, 0.90F);
    /* Metals: solid iron is a permanent static voxel; molten iron flows like lava. Voxel-only (no wand block). */
    public static final int IRON = def("iron", K.STATIC, 0, 0xB8BDC9, 22, 0.80F, 0, 200, 0.25F);
    public static final int COPPER = def("copper", K.STATIC, 0, 0xE87830, 22, 0.90F, 0, 205, 0.35F);
    public static final int GOLD = def("gold", K.STATIC, 0, 0xFFCB2E, 22, 0.90F, 0, 245, 0.30F);
    public static final int TRUNK = def("trunk", K.STATIC, 0, 0x6B421C, 22, 0.35F, 250, 60, 0.70F);
    public static final int MOLTEN_COPPER = def("molten_copper", K.LIQUID, 85, 0xFF8A2A, 1600, 0.70F, 0, 170, 0.70F);
    public static final int MOLTEN_GOLD = def("molten_gold", K.LIQUID, 150, 0xFFD93A, 1600, 0.70F, 0, 220, 0.60F);
    public static final int CLAY = def("clay", K.POWDER, 22, 0xB07A58, 22, 0.30F, 0, 60, 0.25F);
    public static final int PASTE = def("paste", K.POWDER, 25, 0x9A6E4C, 22, 0.30F, 0, 70, 0.25F);
    public static final int BRICK = def("brick", K.STATIC, 0, 0xB5482A, 22, 0.60F, 0, 150, 0.20F);
    public static final int NITRATE = def("nitrate", K.POWDER, 18, 0xEDEBC4, 22, 0.20F, 0, 50, 0.80F);
    public static final int TNT = def("tnt", K.POWDER, 16, 0xD92626, 22, 0.20F, 230, 55, 1.20F);
    public static final int DIESEL = def("diesel", K.LIQUID, 6, 0x9A7A14, 22, 0.16F, 260, 12, 0.90F);
    public static final int ANAR = def("anar", K.POWDER, 17, 0x454596, 22, 0.20F, 300, 65, 1.00F);
    public static final int CATALYST = def("catalyst", K.LIQUID, 7, 0x3AF2AC, 22, 0.16F, 200, 10, 1.10F);
    public static final int TUNGSTEN = def("tungsten", K.STATIC, 0, 0x5C6482, 22, 0.70F, 0, 240, 0.30F);
    public static final int OSMIUM = def("osmium", K.STATIC, 0, 0x7A93D0, 22, 0.75F, 0, 190, 0.20F);
    public static final int MOLTEN_TUNGSTEN = def("molten_tungsten", K.LIQUID, 110, 0xFFB060, 3400, 0.70F, 0, 200, 0.50F);
    public static final int MOLTEN_ALUMINUM = def("molten_aluminum", K.LIQUID, 111, 0xFFAE66, 1100, 0.55F, 0, 155, 0.60F);
    public static final int DYE = def("dye", K.LIQUID, 8, 0xE03CC0, 22, 0.12F, 0, 10, 0.40F);
    public static final int INVISIBLE = def("invisible", K.STATIC, 0, 0x9AD2EE, 22, 0.40F, 0, 120, 0.10F);
    public static final int NOBLE_GAS = def("noble_gas", K.GAS, 2, 0x5DEBC6, 22, 0.50F, 1500, 2, 0.20F);
    public static final int PLASMA = def("plasma", K.GAS, 1, 0xF055F5, 12000, 0.50F, 1200, 1, 1.50F);
    public static final int EXOTIC = def("exotic", K.POWDER, 30, 0xB45AF0, 22, 0.40F, 0, 110, 0.90F);
    public static final int RIME = def("rime", K.STATIC, 0, 0xA1D0F7, -2, 0.80F, 0, 100, 0.20F);
    public static final int GLOW = def("glow", K.LIQUID, 14, 0xC4F83A, 22, 0.20F, 0, 18, 0.70F);
    public static final int SAWDUST = def("sawdust", K.POWDER, 8, 0xD19E52, 22, 0.25F, 260, 9, 0.70F);
    public static final int RUST_POWDER = def("rust_powder", K.POWDER, 18, 0xA8480E, 22, 0.20F, 0, 58, 0.75F);
    public static final int ISOTOPE = def("isotope", K.LIQUID, 25, 0x3AE09C, 22, 0.20F, 180, 40, 0.90F);
    public static final int OXYGEN = def("oxygen", K.GAS, 2, 0x68B7F7, 22, 0.50F, 0, 3, 1.00F);
    public static final int HYDROGEN = def("hydrogen", K.GAS, 1, 0xF0A8C8, 22, 0.50F, 500, 1, 0.90F);
    public static final int DISTILLED_WATER = def("distilled_water", K.LIQUID, 10, 0x2B96EE, 22, 0.12F, 0, 24, 0.60F);
    public static final int BUBBLE_WATER = def("bubble_water", K.LIQUID, 10, 0x24C7EE, 22, 0.12F, 0, 24, 0.70F);
    public static final int BOYLE = def("boyle", K.LIQUID, 13, 0x7AA8D0, 22, 0.16F, 0, 20, 0.70F);
    public static final int FOG = def("fog", K.GAS, 2, 0x90B5DD, 22, 0.40F, 260, 4, 0.30F);
    public static final int BLUE_PHOTON = def("blue_photon", K.GAS, 1, 0x3D88FF, 22, 0.50F, 0, 1, 1.00F);
    public static final int RED_PHOTON = def("red_photon", K.GAS, 1, 0xFF3838, 22, 0.50F, 0, 1, 1.00F);
    public static final int QUARTZ = def("quartz", K.STATIC, 0, 0xEDE3E8, 22, 0.50F, 0, 140, 0.20F);
    public static final int MOLTEN_QUARTZ = def("molten_quartz", K.LIQUID, 90, 0xFFE6C0, 2400, 0.60F, 0, 160, 0.50F);
    public static final int MOLTEN_CLAY = def("molten_clay", K.LIQUID, 60, 0xE8703C, 1600, 0.60F, 0, 120, 0.50F);
    public static final int MOLTEN_CERAMIC = def("molten_ceramic", K.LIQUID, 80, 0xF5B58A, 1800, 0.60F, 0, 140, 0.50F);
    public static final int CERAMIC = def("ceramic", K.STATIC, 0, 0xE8B48C, 22, 0.50F, 0, 150, 0.20F);
    public static final int CO2 = def("co2", K.GAS, 2, 0x7E7EC2, 22, 0.40F, 0, 4, 0.40F);
    public static final int BMTL = def("bmtl", K.LIQUID, 190, 0xC8B878, 9725, 0.70F, 0, 180, 0.80F);
    public static final int MOLTEN_IRON = def("molten_iron", K.LIQUID, 80, 0xFF7420, 2200, 0.70F, 0, 150, 0.80F);

    // ---- simple Minecraft / Mekanism-inspired additions ----
    public static final int REDSTONE = def("redstone", K.STATIC, 14, 0xC01818, 22, 0.55F, 0, 42, 1.00F);
    public static final int GLOWSTONE = def("glowstone", K.POWDER, 18, 0xE8B032, 22, 0.45F, 0, 58, 0.65F);
    public static final int TIN = def("tin", K.STATIC, 0, 0xD8DCE0, 22, 0.85F, 0, 180, 0.40F);
    public static final int STEEL = def("steel", K.STATIC, 0, 0x66809C, 22, 0.75F, 0, 210, 0.35F);
    public static final int REFINED_OBSIDIAN = def("refined_obsidian", K.STATIC, 0, 0x482A70, 22, 0.65F, 0, 230, 0.30F);

    /* ---- Powder Toy shorthand ids used by the legacy reaction set ----
     * These are aliases unless they need distinct behaviour/colour. They let the reaction code read
     * like the source rules without inventing extra placeable blocks: only the explosion chamber is a
     * new registered block. Internal products have voxel ids but no wand item/block registration. */
    public static final int HYGN = HYDROGEN;
    public static final int NBLE = NOBLE_GAS;
    public static final int NEUT = NEUTRON;
    public static final int PHOT = PHOTON;
    public static final int PLSM = PLASMA;
    public static final int ELEC = ELECTRON;
    public static final int PROT = PROTON;
    public static final int WATR = WATER_ELEMENT;
    public static final int OXYG = OXYGEN;
    public static final int DEUT = DEUTERIUM;
    public static final int DSTW = DISTILLED_WATER;
    public static final int SLTW = BUBBLE_WATER;
    public static final int GLOW_ALIAS = GLOW;
    public static final int GAS = POISON_GAS;
    public static final int PSTE = PASTE;
    public static final int GOO = GEL;
    public static final int GLUE = GEL;
    public static final int CFLM = CATALYST;
    public static final int FWRK = FIREWORKS_POWDER;
    public static final int EXOT = EXOTIC;
    public static final int VIBR = VIBRANIUM;
    public static final int BVBR = VIBRANIUM;
    public static final int GRVT = GRAVITY;
    public static final int TUNG = TUNGSTEN;
    public static final int BREL = BISMUTH;
    public static final int COAL = COAL_DUST;
    public static final int BCOL = COAL_DUST;
    public static final int PLNT = PLANT;
    public static final int STNE = STONE;
    public static final int WOOD_ALIAS = WOOD;
    public static final int GUN = GUNPOWDER;
    public static final int NITR = NITROGLYCERIN;
    public static final int CLNE = INVISIBLE;
    public static final int INST = INVISIBLE;
    public static final int GOL = GOLD;
    public static final int PSCN = IRON;
    public static final int NSCN = COPPER;
    public static final int PTCT = STEEL;
    public static final int NTCT = REFINED_OBSIDIAN;
    public static final int WWLD = WOOD;
    public static final int SWCH = REDSTONE;
    public static final int SLCN = SAND_ELEMENT;
    public static final int PTNM = TIN;
    public static final int INWR = INVISIBLE;
    /** Platinum is not a separate wand block: tin is the stand-in conductor for PT's PTNM catalyst. */
    public static final int PLATINUM = TIN;

    public static final int CAUS = def("caustic", K.LIQUID, 12, 0xA8F532, 22, 0.34F, 0, 42, 1.25F);
    public static final int RFRG = def("refrigerant", K.GAS, 2, 0x7CD0FF, -20, 0.44F, 0, 4, 0.85F);
    public static final int CLST = def("cluster", K.STATIC, 0, 0x7E7E9C, 22, 0.52F, 0, 150, 0.30F);
    public static final int DUST = def("dust", K.POWDER, 14, 0xBCAE92, 22, 0.28F, 0, 38, 0.72F);
    public static final int DYST = def("dirty_dust", K.POWDER, 14, 0x8A7458, 22, 0.24F, 0, 36, 0.68F);
    public static final int YEST = def("yeast", K.POWDER, 13, 0xDCC07A, 22, 0.38F, 180, 26, 0.88F);
    public static final int WARP = def("warp", K.GAS, 1, 0x120418, 22, 0.18F, 0, 1, 1.20F);
    public static final int WIFI = def("wifi", K.STATIC, 0, 0x50E0A0, 22, 0.62F, 0, 120, 0.95F);
    public static final int DMND = def("diamond", K.STATIC, 0, 0x9CF0F0, 22, 0.96F, 0, 252, 0.05F);
    public static final int DRAY = def("duplicator_ray", K.GAS, 1, 0xFFD0FF, 22, 0.50F, 0, 1, 1.10F);
    public static final int CRAY = def("creative_ray", K.GAS, 1, 0xA0FFA0, 22, 0.50F, 0, 1, 1.10F);
    public static final int ARAY = def("alpha_ray", K.GAS, 1, 0xFFA040, 22, 0.50F, 0, 1, 1.10F);
    public static final int BRAY = def("beta_ray", K.GAS, 1, 0xFF9A30, 120, 0.50F, 0, 1, 1.10F);
    public static final int EMP = def("emp", K.GAS, 1, 0xFFD0D0, 22, 0.50F, 0, 1, 1.15F);
    public static final int SPRK = def("spark", K.GAS, 1, 0xFFC21E, 300, 0.50F, 0, 1, 1.20F);
    public static final int GPMP = def("gravity_pump", K.GAS, 2, 0xC0A0FF, 22, 0.50F, 0, 3, 1.00F);
    public static final int DEUT_COND = def("condensed_deuterium", K.LIQUID, 12, 0x0A0F18, -273, 0.92F, 0, 40, 1.00F);
    public static final int TRITIUM_COND = def("condensed_tritium", K.LIQUID, 11, 0x4ACCA0, -250, 0.85F, 0, 28, 1.05F);
    /** Dry ice: solid CO2 below -78 ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â°C. Internal product, no wand block. */
    public static final int DRY_ICE = def("dry_ice", K.STATIC, 0, 0x9CD2F1, -78, 0.30F, 0, 70, 0.20F);
    /** Broken metal: the powder left by crushed WIFI and pressure-shocked structural metal. */
    public static final int BROKEN_METAL = def("broken_metal", K.POWDER, 18, 0x858C9E, 22, 0.30F, 0, 62, 0.80F);
    public static final int BRMT = BROKEN_METAL;

    /** Effect gas: touching it temporarily shrinks the player. Appended so existing voxel IDs stay stable. */
    public static final int SHRINK = def("shrink", K.GAS, 1, 0xB455E0, 22, 0.35F, 0, 3, 0.70F);

    /* ---- 1.1.0 chemistry expansion. Appended together so every existing voxel id stays stable. ---- */
    public static final int LITHIUM = def("lithium", K.POWDER, 6, 0xFFA8B8, 22, 0.25F, 180, 7, 1.40F);
    public static final int RUBIDIUM = def("rubidium", K.POWDER, 10, 0xFF6A5A, 22, 0.20F, 120, 12, 1.60F);
    public static final int SODIUM = def("sodium", K.POWDER, 8, 0xFFC45A, 22, 0.24F, 150, 9, 1.35F);
    public static final int CARBON = def("carbon", K.POWDER, 11, 0x38363E, 22, 0.28F, 500, 12, 0.85F);
    public static final int HEAVY_WATER = def("heavy_water", K.LIQUID, 12, 0x1F89D2, 10, 0.13F, 0, 35, 0.65F);
    public static final int LIQUID_OXYGEN = def("liquid_oxygen", K.LIQUID, 9, 0x288CF2, -183, 0.20F, 0, 15, 1.20F);
    public static final int OZONE = def("ozone", K.GAS, 3, 0x8C68D8, 22, 0.45F, 0, 3, 1.10F);
    public static final int SPONGE = def("sponge", K.STATIC, 0, 0xE0C45A, 22, 0.45F, 0, 80, 0.35F);
    public static final int SOAP = def("soap", K.POWDER, 7, 0xF0D8B4, 22, 0.20F, 220, 8, 0.45F);
    public static final int VIRUS = def("virus", K.POWDER, 5, 0x8CD032, 22, 0.15F, 90, 6, 1.30F);
    public static final int BROKEN_ELECTRONIC = def("broken_electronic", K.POWDER, 15, 0x3E6A62, 22, 0.35F, 0, 30, 0.75F);
    /** GRAVITON is a gas so it can drift; its reaction law pulls matter toward it. */
    public static final int GRAVITON = def("graviton", K.GAS, 1, 0xFFD248, 22, 0.55F, 0, 1, 1.10F);
    /** GRAVITY_BOMB is static: it sticks where it lands, arms, then produces a strong one-way push. */
    public static final int GRAVITY_BOMB = def("gravity_bomb", K.STATIC, 0, 0x6E40C0, 22, 0.30F, 0, 100, 1.00F);
    /** Grey intermediate: EXOT + NEUT first goes grey, then copies whatever matter it touches. */
    public static final int EXOTIC_GRAY = def("exotic_gray", K.POWDER, 28, 0x858890, 22, 0.40F, 0, 105, 0.80F);
    public static final int GLUCOSE = def("glucose", K.POWDER, 14, 0xEEE29A, 22, 0.25F, 250, 16, 0.55F);
    public static final int ALUMINUM = def("aluminum", K.STATIC, 0, 0xC0CCD8, 22, 0.75F, 0, 90, 0.55F);
    public static final int ALUMINA = def("alumina", K.POWDER, 20, 0xE0DCEC, 22, 0.40F, 0, 100, 0.30F);
    public static final int ANTIMATTER = def("antimatter", K.GAS, 1, 0x6E1880, 22, 0.50F, 0, 1, 2.00F);

    /* ---- 1.1.0 life / static-clone expansion. Appended so older voxel ids stay stable. ---- */
    /** Static voxel Clone: copies the first touching matter, then emits several copies per interval. */
    public static final int CLONE_STATIC = def("clone_voxel", K.STATIC, 0, 0xFF00A8, 22, 0.40F, 0, 120, 0.10F);
    // The Clone Atomizer item places this voxel; the legacy full block is never its default placement.
    static { BY_NAME.put("clone", CLONE_STATIC); }
    public static final int MUSHROOM_CAP = def("mushroom_cap", K.STATIC, 0, 0xC9332F, 22, 0.30F, 170, 14, 0.40F);
    public static final int SEED_BIRCH = def("seed_birch", K.POWDER, 12, 0xD8C06A, 22, 0.20F, 200, 18, 0.40F);
    public static final int SEED_SPRUCE = def("seed_spruce", K.POWDER, 13, 0xA8803C, 22, 0.22F, 200, 19, 0.40F);
    public static final int LEAF_BIRCH = def("leaf_birch", K.STATIC, 0, 0x6AA834, 22, 0.40F, 180, 12, 0.35F);
    public static final int LEAF_SPRUCE = def("leaf_spruce", K.STATIC, 0, 0x2A6A3C, 22, 0.40F, 190, 12, 0.35F);
    public static final int ANT = def("ant", K.POWDER, 13, 0x9C3A24, 22, 0.30F, 100, 26, 0.60F);
    public static final int BLOOD = def("blood", K.LIQUID, 11, 0xC0141C, 22, 0.28F, 0, 32, 0.45F);
    /** Distinct from the GEL alias: a slow, dripping slime with its own viscosity. */
    public static final int GOO_SLIME = def("goo_slime", K.LIQUID, 16, 0x6CD84A, 22, 0.24F, 0, 42, 0.35F);
    /** Multi-voxel creature segments. ANT/WORM remain the head IDs so old saves and recipes still work. */
    public static final int ANT_BODY = def("ant_body", K.POWDER, 13, 0x8A3220, 22, 0.30F, 100, 26, 0.60F);
    public static final int ANT_TAIL = def("ant_tail", K.POWDER, 13, 0x6E2418, 22, 0.30F, 100, 26, 0.60F);
    public static final int WORM_BODY = def("worm_body", K.POWDER, 14, 0xC8808E, 22, 0.30F, 120, 28, 0.55F);
    public static final int WORM_TAIL = def("worm_tail", K.POWDER, 14, 0xB07080, 22, 0.30F, 120, 28, 0.55F);
    /** Small flying creature. */
    public static final int BIRD = def("bird", K.GAS, 1, 0xF2F2F2, 22, 0.20F, 0, 20, 0.45F);

    public static final int LI = LITHIUM;
    public static final int RB = RUBIDIUM;
    public static final int NA = SODIUM;
    public static final int D2O = HEAVY_WATER;
    public static final int LOXY = LIQUID_OXYGEN;
    public static final int OZON = OZONE;
    public static final int SPNG = SPONGE;
    public static final int SOPE = SOAP;
    public static final int VIRS = VIRUS;
    public static final int BELC = BROKEN_ELECTRONIC;
    public static final int GRVN = GRAVITON;
    public static final int GBOM = GRAVITY_BOMB;
    public static final int EXG = EXOTIC_GRAY;
    public static final int GLUC = GLUCOSE;
    public static final int ALUM = ALUMINUM;

    /** Portal dust: same color attracts, opposite repels on contact, teleports between linked globs. */
    public static final int PORTAL_ORANGE = def("portal_orange", K.STATIC, 0, 0xFF8418, 22, 0.20F, 0, 20, 0.80F);
    public static final int PORTAL_BLUE = def("portal_blue", K.STATIC, 0, 0x1C86FF, 22, 0.20F, 0, 20, 0.80F);

    /* ---- Spec additions ---- */
    public static final int BASE = def("base", K.POWDER, 14, 0xA0D070, 22, 0.20F, 0, 40, 0.80F);
    public static final int RESIST = def("resist", K.LIQUID, 20, 0x70C0A0, 22, 0.15F, 0, 55, 0.30F);
    public static final int RESIST_SOLID = def("resist_solid", K.POWDER, 18, 0x509080, 22, 0.15F, 0, 55, 0.30F);
    public static final int BROKEN_COAL = def("broken_coal", K.POWDER, 12, 0x3A3030, 22, 0.25F, 520, 30, 0.85F);
    public static final int POWDERED_QUARTZ = def("powdered_quartz", K.POWDER, 18, 0xE8E8F0, 22, 0.35F, 0, 60, 0.20F);
    public static final int CLAY_DUST = def("clay_dust", K.POWDER, 16, 0xC0A080, 22, 0.30F, 0, 45, 0.25F);
    public static final int N_TYPE_SILICON = def("n_type_silicon", K.STATIC, 255, 0x708090, 22, 0.60F, 0, 120, 0.20F);
    public static final int P_TYPE_SILICON = def("p_type_silicon", K.STATIC, 255, 0x907080, 22, 0.60F, 0, 120, 0.20F);
    public static final int INSULATOR = def("insulator", K.STATIC, 255, 0xD0C8B0, 22, 0.10F, 0, 140, 0.10F);
    public static final int ANTI_AIR = def("anti_air", K.GAS, 0, 0xC0D0FF, 22, 0.05F, 0, 5, 0.40F);
    public static final int ISOTOPE_Z = def("isotope_z", K.LIQUID, 25, 0x80FF80, 22, 0.20F, 180, 45, 0.90F);
    public static final int ISOTOPE_ZS = def("isotope_zs", K.STATIC, 255, 0x60D060, 22, 0.20F, 220, 90, 0.50F);
    public static final int SALTWATER = def("saltwater", K.LIQUID, 12, 0x5090D0, 22, 0.15F, 0, 35, 0.60F);
    public static final int SILICON = def("silicon", K.STATIC, 255, 0x808890, 22, 0.40F, 0, 120, 0.30F);

    /** Line-placed wall voxels: small solid barriers with selective permeability. */
    public static final int WALL_SOLID = def("wall_solid", K.STATIC, 255, 0xB8D7F5, 22, 0.50F, 0, 255, 0.10F);
    public static final int WALL_SMOKE = def("wall_smoke", K.STATIC, 255, 0xC5E2FF, 22, 0.50F, 0, 255, 0.10F);
    public static final int WALL_LIQUID = def("wall_liquid", K.STATIC, 255, 0x428DFF, 22, 0.50F, 0, 255, 0.10F);
    public static final int WALL_HEAT = def("wall_heat", K.STATIC, 255, 0xFF4F1A, 22, 0.50F, 0, 255, 0.10F);
    public static final int WALL_ENERGY = def("wall_energy", K.STATIC, 255, 0xC4FF39, 22, 0.50F, 0, 255, 0.10F);
    public static final int WALL_VOID = def("wall_void", K.STATIC, 255, 0x37376C, 22, 0.50F, 0, 255, 0.10F);

    // Added Powder Toy-inspired elements (unique/no-overlap with existing)
    public static final int EMBR = def("embr", K.POWDER, 30, 0xFF5A1E, 900, 0.20F, 0, 20, 1.00F);
    public static final int BGLA = def("bgla", K.POWDER, 70, 0x8FE3E8, 22, 0.15F, 0, 90, 0.20F);
    public static final int CNCT = def("cnct", K.POWDER, 80, 0x8C8C86, 22, 0.20F, 0, 120, 0.25F);
    public static final int ROCK = def("rock", K.STATIC, 255, 0x6A6258, 22, 0.30F, 0, 180, 0.10F);
    public static final int TTAN = def("ttan", K.STATIC, 255, 0x9EA6B2, 22, 0.45F, 0, 220, 0.10F);
    public static final int FRZZ = def("frzz", K.POWDER, 35, 0xB8F0FF, -20, 0.10F, 0, 30, 0.60F);
    public static final int LN2 = def("ln2", K.LIQUID, 8, 0x9FE0FF, -196, 0.05F, 0, 10, 0.40F);
    public static final int C5 = def("c5", K.POWDER, 28, 0xD8B04A, 22, 0.10F, 220, 35, 1.10F);
    public static final int DEST = def("dest", K.STATIC, 255, 0xE0185A, 22, 0.10F, 350, 80, 1.20F);
    public static final int VENT = def("vent", K.STATIC, 255, 0x86C98A, 22, 0.40F, 0, 200, 0.10F);
    public static final int VACU = def("vacu", K.STATIC, 255, 0x2A2A44, 22, 0.40F, 0, 200, 0.10F);
    public static final int LIGH = def("ligh", K.GAS, 1, 0xEAF6FF, 2000, 0.90F, 0, 1, 1.20F);
    public static final int BIZR = def("bizr", K.LIQUID, 20, 0xB84CFF, 22, 0.15F, 0, 40, 0.90F);
    public static final int HEAC = def("heac", K.STATIC, 255, 0xE0B84A, 22, 0.98F, 0, 200, 0.10F);
    public static final int SHLD = def("shld", K.STATIC, 255, 0x5FA8E8, 22, 0.05F, 0, 220, 0.10F);
    public static final int FILT = def("filt", K.STATIC, 255, 0x6C7A88, 22, 0.35F, 0, 200, 0.10F);
    public static final int SING = def("sing", K.STATIC, 255, 0x6A00A8, 22, 0.10F, 0, 255, 1.50F);
    public static final int PIPE = def("pipe", K.STATIC, 255, 0xB8C2CC, 22, 0.30F, 0, 200, 0.10F);
    public static final int BTRY = def("btry", K.STATIC, 255, 0x69C24A, 22, 0.60F, 0, 200, 0.20F);
    public static final int PUMP = def("pump", K.STATIC, 255, 0x7F93A8, 22, 0.40F, 0, 200, 0.20F);
    public static final int STOR = def("stor", K.STATIC, 255, 0xB08A5A, 22, 0.20F, 0, 200, 0.20F);
    public static final int RPEL = def("rpel", K.STATIC, 255, 0x4AD06A, 22, 0.20F, 0, 200, 0.30F);
    public static final int DLAY = def("dlay", K.STATIC, 255, 0x7FB07F, 22, 0.30F, 0, 200, 0.10F);
    public static final int DTEC = def("dtec", K.STATIC, 255, 0xA8C84A, 22, 0.30F, 0, 200, 0.10F);
    public static final int TSNS = def("tsns", K.STATIC, 255, 0xFF8A5A, 22, 0.90F, 0, 200, 0.10F);
    public static final int PSNS = def("psns", K.STATIC, 255, 0x6AC8FF, 22, 0.30F, 0, 200, 0.10F);
    public static final int LSNS = def("lsns", K.STATIC, 255, 0xD08AFF, 22, 0.30F, 0, 200, 0.10F);
    public static final int ACEL = def("acel", K.STATIC, 255, 0xFFD23A, 22, 0.20F, 0, 200, 0.20F);
    public static final int DCEL = def("dcel", K.STATIC, 255, 0x4A78E0, 22, 0.20F, 0, 200, 0.20F);
    public static final int FRME = def("frme", K.STATIC, 255, 0xAEBEB0, 22, 0.20F, 0, 200, 0.10F);
    public static final int PSTN = def("pstn", K.STATIC, 255, 0xB89078, 22, 0.30F, 0, 200, 0.20F);
    public static final int WHOL = def("whol", K.STATIC, 255, 0xAEEBFF, 22, 0.10F, 0, 255, 1.50F);
    public static final int BHOL = def("bhol", K.STATIC, 255, 0x1A0A2A, 22, 0.10F, 0, 255, 1.50F);
    public static final int BCLN = def("bcln", K.STATIC, 255, 0x66E0A0, 22, 0.20F, 0, 200, 0.20F);
    public static final int PCLN = def("pcln", K.STATIC, 255, 0x8AFFD0, 22, 0.20F, 0, 200, 0.20F);
    public static final int HSWC = def("hswc", K.STATIC, 255, 0xFFB86A, 22, 0.95F, 0, 200, 0.10F);
    public static final int FRAY = def("fray", K.STATIC, 255, 0xE8C24A, 22, 0.20F, 0, 200, 0.30F);
    public static final int ETRD = def("etrd", K.STATIC, 255, 0x4FA0C8, 22, 0.90F, 0, 200, 0.20F);
    public static final int TRON = def("tron", K.GAS, 1, 0x14F0FF, 22, 0.50F, 0, 1, 1.00F);
    public static final int PPIP = def("ppip", K.STATIC, 255, 0x6AA8E8, 22, 0.20F, 0, 200, 0.20F);
    public static final int PVOD = def("pvod", K.STATIC, 255, 0x3A2A55, 22, 0.20F, 0, 200, 0.20F);
    public static final int PBCN = def("pbcn", K.STATIC, 255, 0x7AE8B0, 22, 0.20F, 0, 200, 0.20F);
    public static final int VSNS = def("vsns", K.STATIC, 255, 0xC8D86A, 22, 0.20F, 0, 200, 0.10F);
    public static final int LDTC = def("ldtc", K.STATIC, 255, 0xD8B86A, 22, 0.20F, 0, 200, 0.10F);
    public static final int INVS = def("invs", K.STATIC, 255, 0xA8B0B8, 22, 0.20F, 0, 200, 0.10F);
    public static final int DMG = def("dmg", K.STATIC, 255, 0xD03A3A, 22, 0.20F, 0, 200, 0.80F);
    public static final int FSEP = def("fsep", K.POWDER, 30, 0xFF4A2A, 22, 0.20F, 200, 25, 1.00F);
    public static final int FIRW = def("firw", K.POWDER, 20, 0xFF4FD8, 22, 0.10F, 180, 20, 1.10F);
    public static final int THDR = def("thdr", K.GAS, 1, 0xC9A6FF, 2500, 0.90F, 0, 1, 1.30F);
    public static final int LRBD = def("lrbd", K.LIQUID, 20, 0xFF8AE0, 40, 0.20F, 0, 50, 1.00F);
    public static final int RBDM = def("rbdm", K.POWDER, 35, 0xF03CB4, 22, 0.20F, 200, 60, 1.20F);
    public static final int VRSG = def("vrsg", K.GAS, 1, 0x7CFF5A, 22, 0.30F, 0, 1, 0.70F);
    public static final int RFGL = def("rfgl", K.LIQUID, 15, 0x6FF7D0, 22, 0.20F, 0, 20, 0.70F);
    public static final int MWAX = def("mwax", K.LIQUID, 18, 0xF2C96A, 80, 0.15F, 0, 35, 0.40F);
    public static final int VRSS = def("vrss", K.STATIC, 255, 0x7AD9C0, 22, 0.50F, 0, 200, 0.20F);
    public static final int NICE = def("nice", K.STATIC, 255, 0xD8F4FF, -50, 0.10F, 0, 120, 0.20F);
    public static final int DUSTY = def("dusty", K.POWDER, 8, 0xC8B89A, 22, 0.20F, 0, 8, 0.35F);
    public static final int GLOW_MOTE = def("glow_mote", K.GAS, 1, 0xFFF6A8, 60, 0.35F, 0, 1, 0.70F);
    public static final int FERROFLUID = def("ferrofluid", K.LIQUID, 24, 0x2A2D33, 22, 0.55F, 0, 55, 0.90F);
    public static final int FISH = def("fish", K.LIQUID, 18, 0x6FA8FF, 20, 0.30F, 0, 24, 0.35F);
    // Solid-bit walls (Chisel-&-Bits-like): immovable, solid, seamless, line-placeable.
    public static final int WALL_STONE = def("wall_stone", K.STATIC, 255, 0x8A8F96, 22, 0.45F, 0, 255, 0.10F);
    public static final int WALL_GLASS = def("wall_glass", K.STATIC, 255, 0xBFE8FF, 22, 0.35F, 0, 255, 0.10F);
    public static final int WALL_METAL = def("wall_metal", K.STATIC, 255, 0xC7CCD2, 22, 0.55F, 0, 255, 0.10F);
    public static final int SPEED_GEL = def("speed_gel", K.LIQUID, 1, 0x57F28A, 22, 0.06F, 0, 8, 0.20F);
    public static final int BOUNCE_GEL = def("bounce_gel", K.LIQUID, 1, 0xFF4A4A, 22, 0.06F, 0, 9, 0.20F);

    // Periodic-table additions. APPEND-ONLY: ids are stored in world data, so never insert above.
    public static final int MAGNESIUM = def("magnesium", K.POWDER, 9, 0xD8E0E8, 22, 0.55F, 650, 24, 1.15F);
    public static final int BORON = def("boron", K.POWDER, 12, 0x6A5A48, 22, 0.35F, 700, 11, 0.80F);
    public static final int PHOSPHORUS = def("phosphorus", K.POWDER, 11, 0xFFB8A0, 22, 0.20F, 34, 31, 1.45F);
    public static final int SULFUR = def("sulfur", K.POWDER, 13, 0xFFE02A, 22, 0.15F, 232, 32, 1.10F);
    public static final int CHLORINE = def("chlorine", K.GAS, 2, 0xC8F03A, 22, 0.30F, 0, 71, 1.25F);
    public static final int POTASSIUM = def("potassium", K.POWDER, 7, 0xE8A0F0, 22, 0.24F, 130, 39, 1.55F);
    public static final int CALCIUM = def("calcium", K.POWDER, 10, 0xD8D4C8, 22, 0.35F, 0, 40, 1.00F);
    public static final int ZINC = def("zinc", K.STATIC, 0, 0xA8C0D8, 22, 0.80F, 0, 65, 0.45F);
    public static final int SILVER = def("silver", K.STATIC, 0, 0xE8ECF0, 22, 0.95F, 0, 108, 0.25F);
    public static final int LEAD = def("lead", K.STATIC, 0, 0x707880, 22, 0.60F, 0, 207, 0.20F);
    public static final int IODINE = def("iodine", K.STATIC, 0, 0x6A3A8A, 22, 0.20F, 114, 127, 0.80F);

    // Sandboxels-sourced additions. APPEND-ONLY, same rule as every def above.
    public static final int DIRTY_WATER = def("dirty_water", K.LIQUID, 11, 0x0E824E, 20, 0.16F, 0, 33, 0.65F);
    public static final int AMALGAM = def("amalgam", K.POWDER, 139, 0x6B5535, 22, 0.60F, 0, 180, 0.50F);
    public static final int RAD_GLASS = def("rad_glass", K.STATIC, 0, 0x648C64, 22, 0.40F, 0, 100, 0.20F);
    public static final int HELIUM = def("helium", K.GAS, 1, 0xFFE0B0, 22, 0.30F, 0, 1, 0.05F);
    public static final int BERYLLIUM = def("beryllium", K.STATIC, 0, 0xB8D8A8, 22, 0.75F, 0, 20, 1.30F);
    public static final int NITROGEN = def("nitrogen", K.GAS, 1, 0x9FA8FF, 22, 0.30F, 0, 1, 0.90F);
    public static final int FLUORINE = def("fluorine", K.GAS, 2, 0xC8FF6A, 22, 0.30F, 0, 2, 1.30F);
    public static final int NEON = def("neon", K.GAS, 1, 0xFF7A3A, 22, 0.30F, 0, 1, 0.05F);
    public static final int ARGON = def("argon", K.GAS, 2, 0x9A8AFF, 22, 0.30F, 0, 2, 0.05F);
    public static final int SCANDIUM = def("scandium", K.STATIC, 0, 0xD8D8D0, 22, 0.75F, 0, 30, 0.50F);
    public static final int TITANIUM = def("titanium", K.STATIC, 0, 0xC8CCD8, 22, 0.75F, 0, 45, 0.50F);
    public static final int VANADIUM = def("vanadium", K.STATIC, 0, 0xB07AD8, 22, 0.75F, 0, 61, 0.50F);
    public static final int CHROMIUM = def("chromium", K.STATIC, 0, 0x7AD8A0, 22, 0.75F, 0, 71, 0.50F);
    public static final int MANGANESE = def("manganese", K.STATIC, 0, 0xE8A0C0, 22, 0.75F, 0, 75, 0.50F);
    public static final int COBALT = def("cobalt", K.STATIC, 0, 0x4A7AF0, 22, 0.75F, 0, 89, 0.50F);
    public static final int NICKEL = def("nickel", K.STATIC, 0, 0x8AD8A0, 22, 0.75F, 0, 89, 0.50F);
    public static final int GALLIUM = def("gallium", K.STATIC, 0, 0xC0C8D8, 22, 0.75F, 0, 59, 0.50F);
    public static final int GERMANIUM = def("germanium", K.POWDER, 53, 0xA8B0B8, 22, 0.35F, 0, 53, 0.70F);
    public static final int ARSENIC = def("arsenic", K.POWDER, 57, 0xB090C8, 22, 0.35F, 0, 57, 0.70F);
    public static final int SELENIUM = def("selenium", K.POWDER, 48, 0xE86040, 22, 0.35F, 0, 48, 0.90F);
    public static final int BROMINE = def("bromine", K.LIQUID, 31, 0xA85838, 22, 0.35F, 0, 31, 1.30F);
    public static final int KRYPTON = def("krypton", K.GAS, 4, 0xD8C8F0, 22, 0.30F, 0, 4, 0.05F);
    public static final int STRONTIUM = def("strontium", K.STATIC, 0, 0xFF7070, 22, 0.75F, 0, 26, 1.30F);
    public static final int YTTRIUM = def("yttrium", K.STATIC, 0, 0xB0B8C0, 22, 0.75F, 0, 45, 0.50F);
    public static final int ZIRCONIUM = def("zirconium", K.STATIC, 0, 0xC0C8D0, 22, 0.75F, 0, 65, 0.50F);
    public static final int NIOBIUM = def("niobium", K.STATIC, 0, 0x8090E0, 22, 0.75F, 0, 86, 0.50F);
    public static final int MOLYBDENUM = def("molybdenum", K.STATIC, 0, 0xA8B0B8, 22, 0.75F, 0, 103, 0.50F);
    public static final int TECHNETIUM = def("technetium", K.STATIC, 0, 0xB0B8B8, 22, 0.75F, 0, 115, 0.50F);
    public static final int RUTHENIUM = def("ruthenium", K.STATIC, 0, 0xB8B0B8, 22, 0.75F, 0, 124, 0.50F);
    public static final int RHODIUM = def("rhodium", K.STATIC, 0, 0xE8C8D0, 22, 0.75F, 0, 124, 0.50F);
    public static final int PALLADIUM = def("palladium", K.STATIC, 0, 0xE8E0C8, 22, 0.75F, 0, 120, 0.50F);
    public static final int CADMIUM = def("cadmium", K.STATIC, 0, 0xD8D0A8, 22, 0.75F, 0, 86, 0.50F);
    public static final int INDIUM = def("indium", K.STATIC, 0, 0x9A8AE0, 22, 0.75F, 0, 73, 0.50F);
    public static final int ANTIMONY = def("antimony", K.POWDER, 67, 0xA8A8B8, 22, 0.35F, 0, 67, 0.70F);
    public static final int TELLURIUM = def("tellurium", K.POWDER, 62, 0xD8C888, 22, 0.35F, 0, 62, 0.70F);
    public static final int XENON = def("xenon", K.GAS, 6, 0x9AC8FF, 22, 0.30F, 0, 6, 0.05F);
    public static final int CESIUM = def("cesium", K.STATIC, 0, 0xFFC84A, 22, 0.75F, 0, 20, 1.50F);
    public static final int BARIUM = def("barium", K.STATIC, 0, 0xC8F0A8, 22, 0.75F, 0, 35, 1.30F);
    public static final int LANTHANUM = def("lanthanum", K.STATIC, 0, 0xE8E8E0, 22, 0.75F, 0, 61, 0.50F);
    public static final int CERIUM = def("cerium", K.STATIC, 0, 0xFFF0A0, 22, 0.75F, 0, 67, 0.50F);
    public static final int PRASEODYMIUM = def("praseodymium", K.STATIC, 0, 0xA8E8B0, 22, 0.75F, 0, 66, 0.50F);
    public static final int NEODYMIUM = def("neodymium", K.STATIC, 0, 0xD0B0E8, 22, 0.75F, 0, 70, 0.50F);
    public static final int PROMETHIUM = def("promethium", K.STATIC, 0, 0xFF9AB0, 22, 0.75F, 0, 73, 0.50F);
    public static final int SAMARIUM = def("samarium", K.STATIC, 0, 0xFFF0C0, 22, 0.75F, 0, 74, 0.50F);
    public static final int EUROPIUM = def("europium", K.STATIC, 0, 0xFF9AD0, 22, 0.75F, 0, 52, 0.50F);
    public static final int GADOLINIUM = def("gadolinium", K.STATIC, 0, 0xE8E8F0, 22, 0.75F, 0, 79, 0.50F);
    public static final int TERBIUM = def("terbium", K.STATIC, 0, 0xFFC8D8, 22, 0.75F, 0, 82, 0.50F);
    public static final int DYSPROSIUM = def("dysprosium", K.STATIC, 0, 0xFFF0A8, 22, 0.75F, 0, 86, 0.50F);
    public static final int HOLMIUM = def("holmium", K.STATIC, 0, 0xFFE0A0, 22, 0.75F, 0, 88, 0.50F);
    public static final int ERBIUM = def("erbium", K.STATIC, 0, 0xFFB0C8, 22, 0.75F, 0, 91, 0.50F);
    public static final int THULIUM = def("thulium", K.STATIC, 0, 0xA8FFD8, 22, 0.75F, 0, 93, 0.50F);
    public static final int YTTERBIUM = def("ytterbium", K.STATIC, 0, 0xE8E8E8, 22, 0.75F, 0, 66, 0.50F);
    public static final int LUTETIUM = def("lutetium", K.STATIC, 0, 0xE0E8D8, 22, 0.75F, 0, 98, 0.50F);
    public static final int HAFNIUM = def("hafnium", K.STATIC, 0, 0xC0C8D8, 22, 0.75F, 0, 133, 0.50F);
    public static final int TANTALUM = def("tantalum", K.STATIC, 0, 0xA8B8D8, 22, 0.75F, 0, 166, 0.50F);
    public static final int RHENIUM = def("rhenium", K.STATIC, 0, 0xC0C8D0, 22, 0.75F, 0, 210, 0.50F);
    public static final int IRIDIUM = def("iridium", K.STATIC, 0, 0xD8D8E0, 22, 0.75F, 0, 226, 0.50F);
    public static final int PLATINUM_ELEMENT = def("platinum", K.STATIC, 0, 0xE8E8F0, 22, 0.75F, 0, 214, 0.50F);
    public static final int THALLIUM = def("thallium", K.STATIC, 0, 0xB8C8B8, 22, 0.75F, 0, 118, 0.50F);
    public static final int ASTATINE = def("astatine", K.POWDER, 70, 0xB060A8, 22, 0.35F, 0, 70, 1.30F);
    public static final int RADON = def("radon", K.GAS, 10, 0xFF8A8A, 22, 0.30F, 0, 10, 0.05F);
    public static final int FRANCIUM = def("francium", K.STATIC, 0, 0xFF4A6A, 22, 0.75F, 0, 29, 1.50F);
    public static final int RADIUM = def("radium", K.STATIC, 0, 0x80D0FF, 22, 0.75F, 0, 55, 1.30F);
    public static final int ACTINIUM = def("actinium", K.STATIC, 0, 0xC8D8E8, 22, 0.75F, 0, 101, 0.85F);
    public static final int PROTACTINIUM = def("protactinium", K.STATIC, 0, 0xC8C8D8, 22, 0.75F, 0, 154, 0.85F);
    public static final int NEPTUNIUM = def("neptunium", K.STATIC, 0, 0x9AB8D8, 22, 0.75F, 0, 204, 0.85F);
    public static final int AMERICIUM = def("americium", K.STATIC, 0, 0xC8B8B8, 22, 0.75F, 0, 137, 0.85F);
    public static final int CURIUM = def("curium", K.STATIC, 0, 0xE8D0A8, 22, 0.75F, 0, 135, 0.85F);
    public static final int BERKELIUM = def("berkelium", K.STATIC, 0, 0xC8B8A8, 22, 0.75F, 0, 148, 0.85F);
    public static final int CALIFORNIUM = def("californium", K.STATIC, 0, 0xD8C8B0, 22, 0.75F, 0, 151, 0.85F);
    public static final int EINSTEINIUM = def("einsteinium", K.STATIC, 0, 0xD8B8C8, 22, 0.75F, 0, 88, 0.85F);
    public static final int FERMIUM = def("fermium", K.STATIC, 0, 0xD8C8B0, 22, 0.75F, 0, 97, 0.85F);
    public static final int MENDELEVIUM = def("mendelevium", K.STATIC, 0, 0xD8C8B8, 22, 0.75F, 0, 103, 0.85F);
    public static final int NOBELIUM = def("nobelium", K.STATIC, 0, 0xD8C8C0, 22, 0.75F, 0, 99, 0.85F);
    public static final int LAWRENCIUM = def("lawrencium", K.STATIC, 0, 0xD8C8C8, 22, 0.75F, 0, 156, 0.85F);
    public static final int RUTHERFORDIUM = def("rutherfordium", K.STATIC, 0, 0xD0D8E0, 22, 0.75F, 0, 232, 0.50F);
    public static final int DUBNIUM = def("dubnium", K.STATIC, 0, 0xD8D0E0, 22, 0.75F, 0, 255, 0.50F);
    public static final int SEABORGIUM = def("seaborgium", K.STATIC, 0, 0xD0E0D8, 22, 0.75F, 0, 255, 0.50F);
    public static final int BOHRIUM = def("bohrium", K.STATIC, 0, 0xE0D0D8, 22, 0.75F, 0, 255, 0.50F);
    public static final int HASSIUM = def("hassium", K.STATIC, 0, 0xD8D8E0, 22, 0.75F, 0, 255, 0.50F);
    public static final int MEITNERIUM = def("meitnerium", K.STATIC, 0, 0xE0D8D0, 22, 0.75F, 0, 255, 0.50F);
    public static final int DARMSTADTIUM = def("darmstadtium", K.STATIC, 0, 0xD0D8D0, 22, 0.75F, 0, 255, 0.50F);
    public static final int ROENTGENIUM = def("roentgenium", K.STATIC, 0, 0xE0D0D0, 22, 0.75F, 0, 255, 0.50F);
    public static final int COPERNICIUM = def("copernicium", K.STATIC, 0, 0xD8D8D8, 22, 0.75F, 0, 237, 0.50F);
    public static final int NIHONIUM = def("nihonium", K.STATIC, 0, 0xD8D0E0, 22, 0.75F, 0, 160, 0.50F);
    public static final int FLEROVIUM = def("flerovium", K.STATIC, 0, 0xD0E0E0, 22, 0.75F, 0, 140, 0.50F);
    public static final int MOSCOVIUM = def("moscovium", K.STATIC, 0, 0xE0D0D8, 22, 0.75F, 0, 135, 0.50F);
    public static final int LIVERMORIUM = def("livermorium", K.STATIC, 0, 0xD8E0D0, 22, 0.75F, 0, 129, 0.50F);
    public static final int TENNESSINE = def("tennessine", K.POWDER, 72, 0xE0D8E0, 22, 0.35F, 0, 72, 1.30F);
    public static final int OGANESSON = def("oganesson", K.POWDER, 50, 0xD8E0E8, 22, 0.35F, 0, 50, 0.05F);
    public static final int HYDROGEN_PEROXIDE = def("hydrogen_peroxide", K.LIQUID, 12, 0x9FD8E8, 20, 0.25F, 0, 34, 1.20F);
    public static final int IODIDE = def("iodide", K.POWDER, 30, 0xD8D0C0, 20, 0.30F, 0, 90, 0.40F);
    public static final int FOAM = def("foam", K.GAS, 1, 0xF0F0E8, 20, 0.20F, 0, 1, 0.30F);
    public static final int SUGAR = def("sugar", K.POWDER, 14, 0xF0E8D8, 20, 0.25F, 0, 42, 0.40F);
    public static final int SULFURIC_ACID = def("sulfuric_acid", K.LIQUID, 18, 0xE8E0A0, 20, 0.25F, 0, 52, 1.30F);
    public static final int NITRIC_ACID = def("nitric_acid", K.LIQUID, 14, 0xE8C080, 20, 0.25F, 0, 40, 1.30F);
    public static final int NITROGEN_DIOXIDE = def("nitrogen_dioxide", K.GAS, 3, 0xB85020, 20, 0.30F, 0, 3, 0.80F);
    public static final int COPPER_NITRATE = def("copper_nitrate", K.LIQUID, 14, 0x2A8A6A, 20, 0.25F, 0, 40, 0.60F);
    public static final int BAKING_SODA = def("baking_soda", K.POWDER, 22, 0xF0F0F0, 20, 0.30F, 0, 64, 0.50F);
    public static final int VINEGAR = def("vinegar", K.LIQUID, 11, 0xD8E8C8, 20, 0.25F, 0, 32, 0.90F);
    public static final int SODIUM_ACETATE = def("sodium_acetate", K.LIQUID, 13, 0xC8D8C0, 20, 0.25F, 0, 38, 0.50F);
    public static final int SODIUM_ACETATE_SOLID = def("sodium_acetate_solid", K.POWDER, 30, 0xE8E8E0, 20, 0.30F, 0, 88, 0.40F);
    public static final int BEEF = def("beef", K.POWDER, 17, 0xA85040, 20, 0.30F, 0, 50, 0.50F);
    public static final int BREAD = def("bread", K.POWDER, 12, 0xC89050, 20, 0.30F, 0, 36, 0.50F);
    public static final int EGG = def("egg", K.POWDER, 11, 0xF0E8D0, 20, 0.30F, 0, 30, 0.40F);
    public static final int HONEY = def("honey", K.LIQUID, 20, 0xE8A820, 20, 0.25F, 0, 60, 0.50F);
    public static final int MILK = def("milk", K.LIQUID, 11, 0xF5F5F0, 20, 0.25F, 0, 32, 0.40F);
    public static final int APPLE = def("apple", K.POWDER, 13, 0xD83030, 20, 0.30F, 0, 40, 0.50F);
    public static final int CARROT = def("carrot", K.POWDER, 12, 0xE87820, 20, 0.30F, 0, 36, 0.50F);
    public static final int POTATO = def("potato", K.POWDER, 14, 0xC8A860, 20, 0.30F, 0, 42, 0.50F);
    public static final int WHEAT = def("wheat", K.POWDER, 10, 0xD8C070, 20, 0.30F, 0, 30, 0.50F);
    public static final int PORK = def("pork", K.POWDER, 16, 0xE89090, 20, 0.30F, 0, 48, 0.50F);
    public static final int CHICKEN = def("chicken", K.POWDER, 15, 0xE8C8A0, 20, 0.30F, 0, 44, 0.50F);
    public static final int YOLK = def("yolk", K.LIQUID, 12, 0xFFC020, 20, 0.20F, 0, 34, 0.40F);

    /* ---- chemistry batch 2: remaining molten metals + mercury extremes (appended last:
       element ids are positional, so new defs must never be inserted mid-list) ---- */
    public static final int MOLTEN_TIN = def("molten_tin", K.LIQUID, 70, 0xFF9A40, 400, 0.70F, 0, 46, 0.30F);
    public static final int MOLTEN_LEAD = def("molten_lead", K.LIQUID, 114, 0xFF8A30, 500, 0.55F, 0, 48, 0.25F);
    public static final int MOLTEN_ZINC = def("molten_zinc", K.LIQUID, 66, 0xFFA050, 600, 0.70F, 0, 47, 0.45F);
    public static final int MOLTEN_SILVER = def("molten_silver", K.LIQUID, 105, 0xFFB060, 1200, 0.90F, 0, 49, 0.15F);
    public static final int MOLTEN_SALT = def("molten_salt", K.LIQUID, 22, 0xFFC080, 950, 0.44F, 0, 35, 0.10F);
    public static final int SOLID_MERCURY = def("solid_mercury", K.STATIC, 135, 0xB8C4CC, -50, 0.30F, 0, 80, 0.05F);
    public static final int MERCURY_VAPOR = def("mercury_vapor", K.GAS, 1, 0xC8D4DC, 400, 0.15F, 0, 1, 0.60F);

    /* ---- chemistry batch 3: aqueous metal salts (E° displacement / precipitation substrates) ---- */
    public static final int COPPER_SULFATE = def("copper_sulfate", K.LIQUID, 12, 0x2A6AD8, 20, 0.11F, 0, 30, 0.20F);
    public static final int SILVER_NITRATE = def("silver_nitrate", K.LIQUID, 12, 0xD8E4EC, 20, 0.11F, 0, 30, 0.25F);
    public static final int IRON_SULFATE = def("iron_sulfate", K.LIQUID, 12, 0x5A9A5A, 20, 0.11F, 0, 30, 0.20F);
    public static final int ZINC_SULFATE = def("zinc_sulfate", K.LIQUID, 12, 0xC8D8DC, 20, 0.11F, 0, 30, 0.15F);
    public static final int SILVER_CHLORIDE = def("silver_chloride", K.POWDER, 56, 0xF0F0E8, 22, 0.20F, 0, 90, 0.05F);
    public static final int COPPER_HYDROXIDE = def("copper_hydroxide", K.POWDER, 24, 0x2A5AD8, 22, 0.20F, 0, 60, 0.10F);

    /* ---- batch 2 (user list): liquid gallium, appended last (ids are positional) ---- */
    public static final int MOLTEN_GALLIUM = def("molten_gallium", K.LIQUID, 55, 0xD8E2EE, 40, 0.75F, 0, 59, 0.45F);

    /* ---- qualitative analysis phase: ammonia reagents, cation solutions, hydroxide
       precipitates (appended last: ids are positional) ---- */
    public static final int AMMONIA = def("ammonia", K.GAS, 2, 0xCFE0EA, 22, 0.30F, 0, 3, 0.85F);
    public static final int AMMONIUM_HYDROXIDE = def("ammonium_hydroxide", K.LIQUID, 12, 0xD8E4EC, 22, 0.20F, 0, 28, 0.25F);
    public static final int LEAD_NITRATE = def("lead_nitrate", K.LIQUID, 12, 0xE8E4D8, 20, 0.11F, 0, 30, 0.20F);
    public static final int ALUMINUM_SULFATE = def("aluminum_sulfate", K.LIQUID, 12, 0xE0E4E8, 20, 0.11F, 0, 30, 0.20F);
    public static final int COBALT_NITRATE = def("cobalt_nitrate", K.LIQUID, 12, 0xE88AAB, 20, 0.11F, 0, 30, 0.20F);
    public static final int NICKEL_SULFATE = def("nickel_sulfate", K.LIQUID, 12, 0x4AC87A, 20, 0.11F, 0, 30, 0.20F);
    public static final int FERRIC_SULFATE = def("ferric_sulfate", K.LIQUID, 12, 0xD8A03A, 20, 0.11F, 0, 30, 0.20F);
    public static final int IRON_II_HYDROXIDE = def("iron_ii_hydroxide", K.POWDER, 22, 0x3A9A4A, 22, 0.20F, 0, 60, 0.10F);
    public static final int FERRIC_HYDROXIDE = def("ferric_hydroxide", K.POWDER, 22, 0x8A4A18, 22, 0.20F, 0, 60, 0.10F);
    public static final int ALUMINUM_HYDROXIDE = def("aluminum_hydroxide", K.POWDER, 22, 0xF2F2EC, 22, 0.20F, 0, 60, 0.10F);
    public static final int ZINC_HYDROXIDE = def("zinc_hydroxide", K.POWDER, 22, 0xF2F0E8, 22, 0.20F, 0, 60, 0.10F);
    public static final int LEAD_HYDROXIDE = def("lead_hydroxide", K.POWDER, 22, 0xE8E4D8, 22, 0.20F, 0, 60, 0.10F);
    public static final int COBALT_HYDROXIDE = def("cobalt_hydroxide", K.POWDER, 22, 0xE88BA0, 22, 0.20F, 0, 60, 0.10F);
    public static final int NICKEL_HYDROXIDE = def("nickel_hydroxide", K.POWDER, 22, 0x3AA85A, 22, 0.20F, 0, 60, 0.10F);

    /* ---- Greek fire: the Byzantine lost-recipe incendiary (appended last) ---- */
    public static final int GREEK_FIRE = def("greek_fire", K.LIQUID, 16, 0x8A6A1E, 22, 0.30F, 180, 16, 0.55F);

    /* ---- phase P4: universal pH indicator solution (appended last) ---- */
    public static final int INDICATOR = def("indicator", K.LIQUID, 11, 0x46B25A, 22, 0.14F, 0, 20, 0.60F);

    /* ---- phase V7: classroom demos (appended last: ids are positional) ---- */
    /** Oobleck (cornstarch in water): shear-thickening - flows when idle, jams solid under impact. */
    public static final int OOBLECK = def("oobleck", K.LIQUID, 14, 0xF2EEE2, 22, 0.20F, 0, 30, 0.60F);
    /** Cornstarch: fine starch powder; stirred into water it forms shear-thickening oobleck. */
    public static final int CORNSTARCH = def("cornstarch", K.POWDER, 15, 0xFAF7EC, 22, 0.25F, 0, 16, 0.35F);
    /** Portal sewage slime: slippery underfoot but adhesive, and it clings to walls. */
    public static final int SLIME_GEL = def("slime_gel", K.LIQUID, 12, 0x5E7A32, 22, 0.20F, 0, 10, 0.45F);
    /** Adhesion gel (cut from Portal 2, purple placeholder): clings to surfaces and holds matter. */
    public static final int ADHESION_GEL = def("adhesion_gel", K.LIQUID, 11, 0x8A3AD8, 22, 0.18F, 0, 9, 0.40F);
    /** Reflection gel (cut): mirror-bright, reflects light, and stays where it sticks. */
    public static final int REFLECTION_GEL = def("reflection_gel", K.LIQUID, 11, 0xC8D8E8, 22, 0.30F, 0, 11, 0.30F);

    /* ---- bridge building set: two solids joined by a hanging rope (appended last) ---- */
    /** Suspension post: the anchor a rope bridge hangs from. */
    public static final int BRIDGE_POST = def("bridge_post", K.STATIC, 0, 0x6B4A2A, 22, 0.35F, 250, 60, 0.40F);
    /** Deck plank: walkable bridge surface that the rope holds up. */
    public static final int BRIDGE_PLANK = def("bridge_plank", K.POWDER, 0, 0xA87A4A, 22, 0.30F, 220, 40, 0.35F);
    /** Rope: a string voxel that hangs from posts and holds planks. */
    public static final int ROPE = def("rope", K.POWDER, 6, 0xC8B080, 22, 0.18F, 180, 8, 0.30F);

    /** Cooked egg yolk: raw yolk set by lava or cooking heat. Appended last: element ids are positional. */
    public static final int COOKED_YOLK = def("cooked_yolk", K.POWDER, 12, 0xE8A020, 20, 0.25F, 0, 40, 0.45F);

    /** Carpet absorbed into voxels so other voxels can share its block; tinted to the carpet colour. */
    public static final int CARPET = def("carpet", K.STATIC, 6, 0xE8E8E8, 22, 0.30F, 0, 20, 0.40F);

    // Static powered rainbow LEDs. IDs are appended to preserve every saved voxel index.
    public static final int LED_RED = def("led_red", K.STATIC, 0, 0x4A1018, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_ORANGE = def("led_orange", K.STATIC, 0, 0x4A2410, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_YELLOW = def("led_yellow", K.STATIC, 0, 0x4A4010, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_CHARTREUSE = def("led_chartreuse", K.STATIC, 0, 0x304A10, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_GREEN = def("led_green", K.STATIC, 0, 0x104A18, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_SPRING = def("led_spring", K.STATIC, 0, 0x104A30, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_CYAN = def("led_cyan", K.STATIC, 0, 0x104A4A, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_AZURE = def("led_azure", K.STATIC, 0, 0x10304A, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_BLUE = def("led_blue", K.STATIC, 0, 0x10184A, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_VIOLET = def("led_violet", K.STATIC, 0, 0x30104A, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_MAGENTA = def("led_magenta", K.STATIC, 0, 0x4A1040, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_ROSE = def("led_rose", K.STATIC, 0, 0x4A1028, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_RED_DARK = def("led_red_dark", K.STATIC, 0, 0x20080C, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_ORANGE_DARK = def("led_orange_dark", K.STATIC, 0, 0x201008, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_YELLOW_DARK = def("led_yellow_dark", K.STATIC, 0, 0x201B08, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_CHARTREUSE_DARK = def("led_chartreuse_dark", K.STATIC, 0, 0x152008, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_GREEN_DARK = def("led_green_dark", K.STATIC, 0, 0x08200B, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_SPRING_DARK = def("led_spring_dark", K.STATIC, 0, 0x082015, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_CYAN_DARK = def("led_cyan_dark", K.STATIC, 0, 0x082020, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_AZURE_DARK = def("led_azure_dark", K.STATIC, 0, 0x081520, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_BLUE_DARK = def("led_blue_dark", K.STATIC, 0, 0x080B20, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_VIOLET_DARK = def("led_violet_dark", K.STATIC, 0, 0x150820, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_MAGENTA_DARK = def("led_magenta_dark", K.STATIC, 0, 0x20081B, 22, 0.30F, 0, 20, 0.20F);
    public static final int LED_ROSE_DARK = def("led_rose_dark", K.STATIC, 0, 0x200812, 22, 0.30F, 0, 20, 0.20F);

    /** Short, human-readable reaction hints used by the Atomizer hover guide. */
    private static final Map<Integer, String> REACTION_GUIDE = new HashMap<>();
    static {
        REACTION_GUIDE.put(WATER_ELEMENT, "Heat, Pressure, Cold");
        REACTION_GUIDE.put(STEAM, "Cold, Pressure, Plants");
        REACTION_GUIDE.put(SMOKE, "Water, Flame, Acid, Cold");
        REACTION_GUIDE.put(FLAME, "Powders, Gas, Water, Cold");
        REACTION_GUIDE.put(ICE, "Heat, Pressure, Salt");
        REACTION_GUIDE.put(SNOW, "Heat, Salt, Pressure");
        REACTION_GUIDE.put(LAVA_ELEMENT, "Water, Air, Metal, Cold");
        REACTION_GUIDE.put(ACID, "Metal, Water, Base, Smoke");
        REACTION_GUIDE.put(MOLTEN_GALLIUM, "Liquid gallium: melts in a warm hand at 29.8C; wets and embrittles aluminium.");
        REACTION_GUIDE.put(AMMONIA, "Ammonia: pungent alkali gas; white fumes with acid, dissolves in water to ammonium hydroxide.");
        REACTION_GUIDE.put(AMMONIUM_HYDROXIDE, "Ammonium hydroxide: the analyst's ammonia - precipitates metal hydroxides, redissolves copper and zinc ones deep blue/clear.");
        REACTION_GUIDE.put(LEAD_NITRATE, "Lead nitrate: Pb2+ solution; white precipitate with alkali, golden with iodide.");
        REACTION_GUIDE.put(FERRIC_SULFATE, "Ferric sulfate: Fe3+ solution; orange-brown precipitate with alkali.");
        REACTION_GUIDE.put(ALUMINUM_SULFATE, "Aluminium sulfate: Al3+ solution; white precipitate with alkali, redissolves in excess.");
        REACTION_GUIDE.put(GREEK_FIRE, "Greek fire: Byzantine petroleum incendiary - floats on water and keeps burning on it with a bright green flame; smother with sand, never water.");
        REACTION_GUIDE.put(INDICATOR, "Universal indicator: green neutral, red in acid, violet in base - tints itself and touching water by the pH around it.");
        REACTION_GUIDE.put(OIL, "Flame, Wax, Water");
        REACTION_GUIDE.put(GUNPOWDER, "Heat, Spark, Pressure");
        REACTION_GUIDE.put(THERMITE, "Thermite: heat or flame ignites Fe2O3 + 2 Al -> 2 Fe + Al2O3 - strongly exothermic (~2600C), it melts iron and becomes lava.");
        REACTION_GUIDE.put(SALT, "Water, Ice, Acid, Heat");
        REACTION_GUIDE.put(IRON, "Heat, Acid, Water, Oxygen");
        REACTION_GUIDE.put(COPPER, "Heat, Acid, Oxygen");
        REACTION_GUIDE.put(GOLD, "Heat, Acid");
        REACTION_GUIDE.put(VIBRANIUM, "Vibranium: stores absorbed energy and releases it as heat, pressure and a fusion flash at full charge; antimatter breaks it");
        REACTION_GUIDE.put(BROKEN_VIBRANIUM, "Heat, Light, Repair");
        REACTION_GUIDE.put(REDSTONE, "Power, Heat, Glowstone");
        REACTION_GUIDE.put(GLOWSTONE, "Water, Power, Fade");
        REACTION_GUIDE.put(TIN, "Acid, Heat, Steel");
        REACTION_GUIDE.put(STEEL, "Heat, Acid, Water");
        REACTION_GUIDE.put(REFINED_OBSIDIAN, "Void, Heat, Pressure");
        REACTION_GUIDE.put(DIRTY_WATER, "Plants, Heat, Cold");
        REACTION_GUIDE.put(AMALGAM, "Salt Water, Heat, Mercury");
        REACTION_GUIDE.put(RAD_GLASS, "Heat, Radiation");

        /* Full sentences for the elements whose old hints were cut off in the palette tooltip. */
        REACTION_GUIDE.put(WATER_ELEMENT,
                "Boils at 100C, freezes at 0C, conducts electricity, and reacts violently with Li, Na and Rb.");
        REACTION_GUIDE.put(BUBBLE_WATER,
                "Carbonated water: CO2 dissolved in water. It slowly releases bubbles when warm.");
        REACTION_GUIDE.put(HEAVY_WATER,
                "Deuterium oxide (D2O): heavy water that explodes when bombarded with neutrons.");
        REACTION_GUIDE.put(PLUTONIUM,
                "Plutonium: dense radioactive metal that sheds neutrons under pressure and reaches critical mass.");
        REACTION_GUIDE.put(TIN,
                "Tin stands in for platinum: a catalyst that accelerates hydrogen, oxygen and diesel reactions.");
        REACTION_GUIDE.put(NITROGLYCERIN,
                "Nitroglycerin: extremely shock-sensitive explosive. Heat, sparks, pressure or CLST sets it off.");
        REACTION_GUIDE.put(CLST,
                "Cluster (CLST): unstable salt clusters. Mixed with nitroglycerin they form a sensitive blasting gel.");
        REACTION_GUIDE.put(BROKEN_METAL,
                "Broken electronics: crushed circuits that leak exotic matter when sparked continuously under pressure.");
        REACTION_GUIDE.put(BROKEN_ELECTRONIC,
                "Broken electronics: crushed circuits that leak exotic matter when sparked continuously under pressure.");
        REACTION_GUIDE.put(GRAVITON,
                "Gravity: particles that attract each other and orbit, passing through one another.");
        REACTION_GUIDE.put(GRAVITY_BOMB,
                "Gravity bomb: sticks to the first object it touches, arms, then delivers a powerful directional push.");
        REACTION_GUIDE.put(LITHIUM,
                "Lithium: light alkali metal. Water makes hydrogen and a small explosion; rubidium is far worse.");
        REACTION_GUIDE.put(RUBIDIUM,
                "Rubidium: very reactive alkali metal. Contact with water causes a violent steam explosion.");
        REACTION_GUIDE.put(LIQUID_OXYGEN,
                "Liquid oxygen: cryogenic oxidiser. It flashes to oxygen gas and superheats anything burning.");
        REACTION_GUIDE.put(OZONE,
                "Ozone (O3): a sharp-smelling oxygen allotrope made from oxygen by electrical sparks; warm ozone relaxes back into oxygen.");
        REACTION_GUIDE.put(SPONGE,
                "Sponge: absorbs adjacent water instead of letting it flood through, but flashes that water to steam when heated.");
        REACTION_GUIDE.put(SOAP,
                "Soap: neutralises virus particles on contact, makes bubble water with water, and can be rendered from oil with a catalyst.");
        REACTION_GUIDE.put(EXOTIC_GRAY,
                "Exotic matter turned grey by neutrons; the next matter it touches is copied into more exotic matter.");

        /* Descriptions for the remaining palette elements. Existing entries above are left untouched. */
        REACTION_GUIDE.put(COAL_DUST, "Coal dust: burns slowly, and sustained heat turns it into gunpowder.");
        REACTION_GUIDE.put(SAND_ELEMENT, "Sand: heavy powder that piles into slopes and melts into glass at high heat.");
        REACTION_GUIDE.put(WAX, "Wax: soft, slow-burning powder that seals gaps and feeds oil flames.");
        REACTION_GUIDE.put(WOOD, "Wood: splinters into sawdust when struck and burns long enough to make charcoal.");
        REACTION_GUIDE.put(BOMB, "Bomb: a shock-sensitive charge that throws a larger, hotter blast than gunpowder.");
        REACTION_GUIDE.put(FIREWORKS_POWDER,
                "Fireworks: each grain carries a rainbow hue, static until heat, pressure or a reaction wakes it.");
        REACTION_GUIDE.put(NAPALM, "Napalm: sticky burning liquid that clings to surfaces and keeps fires alive.");
        REACTION_GUIDE.put(GEL, "Gel: viscous liquid that slows anything moving through it and holds heat longer.");
        REACTION_GUIDE.put(MERCURY, "Mercury: extremely dense liquid metal that sinks through most matter.");
        REACTION_GUIDE.put(POISON_GAS, "Poison gas: floats and spreads, then disperses in water or open air.");
        REACTION_GUIDE.put(URANIUM, "Uranium: radioactive metal that sheds neutrons and can be pushed into a nuclear blast.");
        REACTION_GUIDE.put(C4, "C-4: stable plastic explosive that only detonates from sparks, heat or a strong pressure wave.");
        REACTION_GUIDE.put(FUSE, "Fuse: carries a flame along itself to reach charges a little farther away.");
        REACTION_GUIDE.put(VOID, "Void: an entropy sink - deletes touching matter outright and pins itself to ambient temperature. Exempt from conservation by design; refined obsidian resists it and leaks blue light.");
        REACTION_GUIDE.put(HEATER, "Heater: a fixed hot block that radiates heat into nearby voxels and the air.");
        REACTION_GUIDE.put(GLASS, "Glass: clear static voxel that lets light and particles pass through the simulation.");
        REACTION_GUIDE.put(GRAVITY, "Graviton: a violet well that pulls nearby matter inward without changing its own size.");
        REACTION_GUIDE.put(POLONIUM, "Polonium: very hot radioactive metal that decays fast and releases intense bursts.");
        REACTION_GUIDE.put(THORIUM, "Thorium: long-lived radioactive metal that slowly builds a dangerous charge.");
        REACTION_GUIDE.put(BISMUTH, "Bismuth: iridescent crystal whose colours shift slowly across its surface.");
        REACTION_GUIDE.put(FALLOUT, "Fallout: radioactive dust that lingers, drifts and re-arms when disturbed.");
        REACTION_GUIDE.put(DEUTERIUM, "Deuterium: heavy hydrogen liquid that fuses under extreme heat or neutron bombardment.");
        REACTION_GUIDE.put(TRITIUM, "Tritium: radioactive hydrogen gas that fuses readily with deuterium.");
        REACTION_GUIDE.put(RAD_STEAM, "Rad steam: contaminated vapour that carries radiation into the air before condensing.");
        REACTION_GUIDE.put(DIRT, "Dirt: ordinary powder that feeds seeds, roots and mycelium when wet.");
        REACTION_GUIDE.put(LEAF, "Leaf: light powder that drifts, burns easily and slowly decays into soil.");
        REACTION_GUIDE.put(SEED, "Seed: sprouts into a thick, fast-growing voxel tree when planted on dirt.");
        REACTION_GUIDE.put(ACORN, "Acorn: a heavier seed that grows into a broad voxel oak.");
        REACTION_GUIDE.put(WORM, "Worm: a four-voxel burrower that leaves open tunnels and bursts into blood when hit hard.");
        REACTION_GUIDE.put(WORM_BODY, "Worm body: follows the head through the tunnel and fades away if the chain breaks.");
        REACTION_GUIDE.put(WORM_TAIL, "Worm tail: the last segment, bursting into blood when the worm is struck or eaten.");
        REACTION_GUIDE.put(MYCELIUM, "Mycelium: spreads through damp soil and eventually fruits mushroom caps.");
        REACTION_GUIDE.put(MUSHROOM, "Mushroom: a small edible body that grows from mycelium and decays when dry.");
        REACTION_GUIDE.put(PLANT, "Plant: static greenery that burns, feeds on water and anchors nearby soil.");
        REACTION_GUIDE.put(VINE, "Vine: climbing greenery that trails downward and roots when it touches dirt.");
        REACTION_GUIDE.put(NEUTRON, "Neutron: massless energy gas that triggers fission and transmutes radioactive matter.");
        REACTION_GUIDE.put(PROTON, "Proton: charged energy gas that ionises matter and feeds fusion reactions.");
        REACTION_GUIDE.put(PHOTON, "Photon: a fast light particle that heats what it hits and can excite glowstone.");
        REACTION_GUIDE.put(ELECTRON, "Electron: a light energy gas that powers sparks and reduces charged matter.");
        REACTION_GUIDE.put(TRUNK, "Trunk: the solid core of a voxel tree, burning slowly and carrying water upward.");
        REACTION_GUIDE.put(MOLTEN_COPPER, "Molten copper: flows while hot, then freezes into a conductive solid.");
        REACTION_GUIDE.put(MOLTEN_GOLD, "Molten gold: extremely dense liquid metal that cools into a soft nugget.");
        REACTION_GUIDE.put(MOLTEN_IRON, "Molten iron: white-hot liquid that can be alloyed into steel with the right catalyst.");
        REACTION_GUIDE.put(MOLTEN_TIN, "Molten tin: pours like water above 232C and freezes into odd shapes in water.");
        REACTION_GUIDE.put(MOLTEN_LEAD, "Molten lead: heavy liquid metal that rounds into shot as it falls and sets.");
        REACTION_GUIDE.put(MOLTEN_ZINC, "Molten zinc: galvanising coat metal for steel at 420C.");
        REACTION_GUIDE.put(MOLTEN_SILVER, "Molten silver: mirrors bright in cupellation as the last lead burns away.");
        REACTION_GUIDE.put(MOLTEN_SALT, "Molten salt: white-hot brine that crackles violently in water.");
        REACTION_GUIDE.put(SOLID_MERCURY, "Solid mercury: frozen metal below -39C, silvery and brittle.");
        REACTION_GUIDE.put(MERCURY_VAPOR, "Mercury vapor: toxic vapour from boiling mercury; condenses back to liquid metal.");
        REACTION_GUIDE.put(COPPER_SULFATE, "Copper sulfate: blue vitriol solution; less noble metals plate copper out of it.");
        REACTION_GUIDE.put(SILVER_NITRATE, "Silver nitrate: plates silver onto copper or zinc; clouds white with salt.");
        REACTION_GUIDE.put(IRON_SULFATE, "Iron sulfate: green solution; zinc plates iron out of it.");
        REACTION_GUIDE.put(ZINC_SULFATE, "Zinc sulfate: colourless solution left when zinc displaces a nobler metal.");
        REACTION_GUIDE.put(SILVER_CHLORIDE, "Silver chloride: white precipitate that darkens in light (photo paper).");
        REACTION_GUIDE.put(COPPER_HYDROXIDE, "Copper hydroxide: blue precipitate from copper solution plus alkali.");
        REACTION_GUIDE.put(CLAY, "Clay: wet earth powder that hardens into brick when fired.");
        REACTION_GUIDE.put(PASTE, "Paste: sticky clay mixture that sets into ceramic under heat and pressure.");
        REACTION_GUIDE.put(BRICK, "Brick: fired clay, strong and heat resistant but still breakable by acid.");
        REACTION_GUIDE.put(NITRATE, "Nitrate: a white oxidiser powder used in blasting gel and rocket fuel.");
        REACTION_GUIDE.put(TNT, "TNT: a pressure-sensitive charge whose blast is shaped by nearby matter.");
        REACTION_GUIDE.put(DIESEL, "Diesel: heavy fuel that burns hot and powers catalytic engines.");
        REACTION_GUIDE.put(ANAR, "ANAR: a dense high explosive made from nitrate and fuel mixtures.");
        REACTION_GUIDE.put(CATALYST, "Catalyst: a reactive fluid that speeds up oil, soap and alloy reactions without being consumed.");
        REACTION_GUIDE.put(TUNGSTEN, "Tungsten: the toughest static metal, melting only at extreme temperatures.");
        REACTION_GUIDE.put(OSMIUM, "Osmium: the densest metal, used for portal frames and pressure-resistant tools.");
        REACTION_GUIDE.put(MOLTEN_TUNGSTEN, "Molten tungsten: an incredibly hot liquid metal that freezes into a durable solid.");
        REACTION_GUIDE.put(INVISIBLE, "Invisible: a clear voxel used for clone caching and hidden simulation scaffolding.");
        REACTION_GUIDE.put(NOBLE_GAS, "Noble gas: almost inert, drifting slowly and resisting most chemistry.");
        REACTION_GUIDE.put(PLASMA, "Plasma: an ultra-hot ionised gas that melts matter and decays into ordinary energy.");
        REACTION_GUIDE.put(EXOTIC, "Exotic matter: unstable transmutative matter - neutrons drive it grey, protons cool it to catalyst, charge detonates it. Grey exotic exchanges places with matter instead of copying it.");
        REACTION_GUIDE.put(RIME, "Rime: a frosted static coating that forms on cold surfaces and melts when warmed.");
        REACTION_GUIDE.put(GLOW, "Glow: a bright liquid that lights nearby voxels and fades back to dust over time.");
        REACTION_GUIDE.put(SAWDUST, "Sawdust: light wood powder that floats on water and catches fire easily.");
        REACTION_GUIDE.put(RUST_POWDER,
                "Rust powder: flaking iron oxide that reacts with thermite, stains water and dissolves in acid into poison fumes.");
        REACTION_GUIDE.put(ISOTOPE, "Isotope: unstable residue that can be etched into redstone or driven into fission.");
        REACTION_GUIDE.put(OXYGEN, "Oxygen: a clear gas that feeds fire, rusts iron and combines with hydrogen into water.");
        REACTION_GUIDE.put(HYDROGEN, "Hydrogen: the lightest gas, explosive with oxygen and fuel for fusion.");
        REACTION_GUIDE.put(DISTILLED_WATER, "Distilled water: pure water that conducts less and reacts more gently than salt water.");
        REACTION_GUIDE.put(BOYLE, "Boyle: compressed water that expands into ordinary water when pressure drops.");
        REACTION_GUIDE.put(FOG, "Fog: a cool mist that settles into water and dims the air around it.");
        REACTION_GUIDE.put(BLUE_PHOTON, "Blue photon: a high-energy light particle that excites blue reactions and glowstone.");
        REACTION_GUIDE.put(RED_PHOTON, "Red photon: a low-energy light particle that gently warms what it touches.");
        REACTION_GUIDE.put(QUARTZ, "Quartz: a clear crystal that melts at very high heat and conducts light well.");
        REACTION_GUIDE.put(MOLTEN_QUARTZ, "Molten quartz: glowing liquid glass that cools into clear quartz.");
        REACTION_GUIDE.put(MOLTEN_CLAY, "Molten clay: hot liquid earth that hardens into ceramic as it cools.");
        REACTION_GUIDE.put(MOLTEN_CERAMIC, "Molten ceramic: a fired liquid that sets into a tough, heat-resistant solid.");
        REACTION_GUIDE.put(CERAMIC, "Ceramic: a hard, inert solid made by firing clay or paste.");
        REACTION_GUIDE.put(CO2, "Carbon dioxide: a heavy gas that sinks, snuffs out flames and forms bubbles in water.");
        REACTION_GUIDE.put(BMTL, "BMTL: a superheavy molten metal that stays liquid at almost any reachable temperature.");
        REACTION_GUIDE.put(CAUS, "Caustic: a corrosive liquid that eats metal and neutralises acids.");
        REACTION_GUIDE.put(RFRG, "Refrigerant: a cold gas that absorbs heat and condenses under pressure.");
        REACTION_GUIDE.put(DUST, "Dust: fine grey powder that settles faster than smoke and can be washed away.");
        REACTION_GUIDE.put(DYST, "Dirty dust: damp grime that clumps together and slowly dries into dust.");
        REACTION_GUIDE.put(YEST, "Yeast: a living powder that consumes sugar and bubbles when warm.");
        REACTION_GUIDE.put(WARP, "Warp: a nearly black energy gas that bends nearby particles instead of pushing them.");
        REACTION_GUIDE.put(WIFI, "Wifi: a conductive static element that carries signals through a voxel field.");
        REACTION_GUIDE.put(DMND, "Diamond: an almost incompressible crystal that conducts heat far better than it conducts cold.");
        REACTION_GUIDE.put(DRAY, "Duplicator ray: copies the first matter it touches into new particles.");
        REACTION_GUIDE.put(CRAY, "Creative ray: floods the area with matter without consuming a source.");
        REACTION_GUIDE.put(ARAY, "Alpha ray: a short-lived energy beam that ionises and heats matter.");
        REACTION_GUIDE.put(BRAY, "Beta ray: a warm energy beam that nudges electrons and sparks reactions.");
        REACTION_GUIDE.put(EMP, "EMP: a pulse that drains nearby energy particles and leaves electronics broken.");
        REACTION_GUIDE.put(SPRK,
                "Spark: a hot energy gas that ignites fuels, charges sensitive explosives and emerges from glass as a photon.");
        REACTION_GUIDE.put(GPMP, "Gravity pump: pulls matter toward itself without becoming a permanent well.");
        REACTION_GUIDE.put(DEUT_COND, "Condensed deuterium: near-absolute-zero fuel that flashes into deuterium when warmed.");
        REACTION_GUIDE.put(TRITIUM_COND, "Condensed tritium: super-cold fusion fuel that evaporates when warmed and explodes on heat.");
        REACTION_GUIDE.put(DRY_ICE, "Dry ice: frozen carbon dioxide that sublimes into CO2 instead of melting.");
        REACTION_GUIDE.put(SHRINK, "Shrink gas: permanently shrinks a survivor to a tiny speck well under one voxel tall until milk cures it.");
        REACTION_GUIDE.put(SODIUM, "Sodium: valence 1, EN 0.93 - donates its electron to halogens (ionic salt, big heat); fizzes in water.");
        REACTION_GUIDE.put(CARBON,
                "Carbon: a dark powder that burns slowly, forms the basis of life reactions, and crystallises into diamond under heat and pressure.");
        REACTION_GUIDE.put(VIRUS, "Virus: spreads into living matter, but soap neutralises it on contact.");
        REACTION_GUIDE.put(GLUCOSE, "Glucose: a sweet crystal that feeds life and can be eaten for quick energy.");
        REACTION_GUIDE.put(ALUMINUM, "Aluminum: a light reactive metal that forms alumina when oxidised.");
        REACTION_GUIDE.put(ALUMINA, "Alumina: a white oxide powder that can be refined back into aluminum.");
        REACTION_GUIDE.put(ANTIMATTER, "Antimatter: annihilates ordinary matter on contact, releasing a burst of energy.");
        REACTION_GUIDE.put(CLONE_STATIC, "Clone pixel: a frozen copy of the last sampled voxel, used by the Tiny World clone cache.");
        REACTION_GUIDE.put(MUSHROOM_CAP, "Mushroom cap: the fruiting body of mycelium, edible and quick to decay when dry.");
        REACTION_GUIDE.put(SEED_BIRCH, "Birch seed: grows a pale-barked voxel birch with light leaves.");
        REACTION_GUIDE.put(SEED_SPRUCE, "Spruce seed: grows a tall voxel spruce with dense needle canopies.");
        REACTION_GUIDE.put(LEAF_BIRCH, "Birch leaves: light green foliage that grows from birch seeds and decays slowly.");
        REACTION_GUIDE.put(LEAF_SPRUCE, "Spruce needles: dark foliage that grows from spruce seeds and resists cold.");
        REACTION_GUIDE.put(ANT, "Ant: a three-voxel forager that follows sugar trails and bites small living matter.");
        REACTION_GUIDE.put(ANT_BODY, "Ant body: marches behind the head and keeps the trail connected around turns.");
        REACTION_GUIDE.put(ANT_TAIL, "Ant tail: the last segment, which leaves the sugar trail when the ant passes.");
        REACTION_GUIDE.put(BLOOD,
                "Blood: a warm red liquid that clots in air, feeds biological reactions and is digested by acid.");
        REACTION_GUIDE.put(GOO_SLIME,
                "Goo: a slow green slime that drips, stretches, catches falling particles and dissolves in acid.");

        /* Added element descriptions shown in the Atomizer picker tooltip. */
        REACTION_GUIDE.put(EMBR, "Ember: glowing coal that heats the air, lights nearby fuel and goes out in water.");
        REACTION_GUIDE.put(BGLA, "Broken glass: sharp cullet that fuses back into a glass pane under heat or heavy pressure.");
        REACTION_GUIDE.put(CNCT, "Concrete: sets into solid rock when it drinks water, and melts to lava at extreme heat.");
        REACTION_GUIDE.put(FRZZ, "Freeze powder: chills the air, turns water to ice and quenches lava into stone.");
        REACTION_GUIDE.put(C5, "C-5: a heat- or pressure-fused military charge that only detonates when crushed or cooked.");
        REACTION_GUIDE.put(DEST, "Destroyer bomb: the biggest chemical blast, triggered by fire, sparks, heat or pressure.");
        REACTION_GUIDE.put(FSEP, "Fire separator: bursts into a ring of flame that splits one fire into many.");
        REACTION_GUIDE.put(FIRW, "Firework powder: a bright little charge that scatters coloured light instead of debris.");
        REACTION_GUIDE.put(RBDM, "Rubidium bomb: solid alkali metal that detonates violently on contact with water.");
        REACTION_GUIDE.put(LN2, "Liquid nitrogen: a true cryogen that freezes water, smothers fire and boils into gas.");
        REACTION_GUIDE.put(BIZR, "Bizarre liquid: unstable fluid that transmutes whatever it touches into random matter.");
        REACTION_GUIDE.put(RFGL, "Glow liquid: luminous fluid that sheds photons and thickens into glowstone when hot.");
        REACTION_GUIDE.put(MWAX, "Molten wax: pours when hot, freezes into wax when cool and burns if overheated.");
        REACTION_GUIDE.put(LRBD, "Liquid rubidium: molten alkali metal that explodes on water and ignites on heat.");
        REACTION_GUIDE.put(VRSG, "Variable gas: a chameleon gas that shifts buoyancy, changes identity and turns to plasma when hot.");
        REACTION_GUIDE.put(LIGH, "Lightning: a hot bolt that arcs through conductors, scorches matter and then vanishes.");
        REACTION_GUIDE.put(THDR, "Thunder: a rolling shock front of heat and pressure that rattles everything nearby.");
        REACTION_GUIDE.put(TRON, "Tron: a light cycle that runs straight, leaves a glowing wall, turns at obstacles and crashes if boxed in.");
        REACTION_GUIDE.put(BTRY, "Battery: stores charge from nearby sparks and releases it into conductors.");
        REACTION_GUIDE.put(ETRD, "Electrode: a passive relay that passes sparks on to the next conductor.");
        REACTION_GUIDE.put(BHOL, "Black hole: a hungry singularity that drags matter in and erases it.");
        REACTION_GUIDE.put(WHOL, "White hole: ejects dust and light while driving pressure outward.");
        REACTION_GUIDE.put(SING, "Singularity: a gravity well that pulls matter together without erasing it.");
        REACTION_GUIDE.put(TTAN, "Titanium: a refractory metal that spreads heat quickly and melts only when white-hot.");
        REACTION_GUIDE.put(ROCK, "Rock: melts to lava at high heat, and acid eats it into sand.");
        REACTION_GUIDE.put(VRSS, "Vibrating solid: shakes itself and shatters brittle neighbours like glass and ice.");
        REACTION_GUIDE.put(NICE, "Nitrogen ice: a very cold solid that freezes water and sublimes into gas when warm.");
        REACTION_GUIDE.put(VENT, "Vent: blows a steady updraft that lifts loose particles.");
        REACTION_GUIDE.put(VACU, "Vacuum: holds a low-pressure pocket and swallows adjacent gases.");
        REACTION_GUIDE.put(HEAC, "Heat conductor: shares its temperature with all six neighbours almost instantly.");
        REACTION_GUIDE.put(SHLD, "Shield: absorbs sparks, energy, fire and pressure before they pass through.");
        REACTION_GUIDE.put(FILT, "Filter: traps dust, smoke, fog and poison gas while clean gases pass.");
        REACTION_GUIDE.put(PIPE, "Pipe: carries gas or liquid straight through to the opposite face.");
        REACTION_GUIDE.put(PUMP, "Pump: pressurises the area and pushes fluids along.");
        REACTION_GUIDE.put(STOR, "Storage: swallows loose gas and dust, then releases it as clean dust.");
        REACTION_GUIDE.put(RPEL, "Repel: shoves loose matter away from itself.");
        REACTION_GUIDE.put(DLAY, "Delay: holds a signal for a short countdown, then passes it on.");
        REACTION_GUIDE.put(DTEC, "Detector: fires a spark when energy passes nearby.");
        REACTION_GUIDE.put(TSNS, "Temperature sensor: fires a spark once it gets hot.");
        REACTION_GUIDE.put(PSNS, "Pressure sensor: fires a spark when pressure spikes.");
        REACTION_GUIDE.put(LSNS, "Life sensor: fires when plants, seeds or living tissue are adjacent.");
        REACTION_GUIDE.put(ACEL, "Accelerator: adds wind to speed nearby loose particles up.");
        REACTION_GUIDE.put(DCEL, "Decelerator: brakes matter and bleeds off nearby pressure.");
        REACTION_GUIDE.put(FRME, "Frame: inert structural voxel that holds its shape and does not react.");
        REACTION_GUIDE.put(PSTN, "Piston: shoves everything around it one cell outward when powered.");
        REACTION_GUIDE.put(BCLN, "Breakable clone: copies a neighbour, but wears out and breaks.");
        REACTION_GUIDE.put(PCLN, "Powered clone: copies a neighbour only while receiving power.");
        REACTION_GUIDE.put(HSWC, "Heat switch: closes a circuit and sparks once it is hot enough.");
        REACTION_GUIDE.put(FRAY, "Force ray: a powered emitter that blasts matter away in a burst.");
        REACTION_GUIDE.put(PPIP, "Powered pipe: pipe throughput gated by power.");
        REACTION_GUIDE.put(PVOD, "Powered void: deletes touching matter only while powered.");
        REACTION_GUIDE.put(PBCN, "Powered breakable clone: clones while powered, then burns itself out.");
        REACTION_GUIDE.put(VSNS, "Velocity sensor: fires when a fast particle passes next door.");
        REACTION_GUIDE.put(LDTC, "Linear detector: watches both ends of its axis for travelling energy.");
        REACTION_GUIDE.put(INVS, "Invisible sensor: trips on any matter that touches it.");
        REACTION_GUIDE.put(DMG, "Damage: a cursed voxel that hurts living things and scorches matter.");

        /* Final gap-fill so every Atomizer entry has a reaction hint. */
        REACTION_GUIDE.put(STONE, "Stone: heavy solid. Melts to lava at extreme heat; stops most matter.");
        REACTION_GUIDE.put(BASE, "Base (alkali): neutralises acid into salt water and heat.");
        REACTION_GUIDE.put(SILICON, "Silicon: semiconductor solid for circuits; heat and doping change it.");
        REACTION_GUIDE.put(N_TYPE_SILICON, "N-type silicon: electron-doped semiconductor used in circuits.");
        REACTION_GUIDE.put(P_TYPE_SILICON, "P-type silicon: hole-doped semiconductor used in circuits.");
        REACTION_GUIDE.put(INSULATOR, "Insulator: blocks heat and electricity from passing through.");
        REACTION_GUIDE.put(RESIST, "Resist: heat-resistant fluid that shields what it coats.");
        REACTION_GUIDE.put(RESIST_SOLID, "Solid resist: dense heat-resistant barrier material.");
        REACTION_GUIDE.put(CONTAINMENT_CASING, "Containment casing: blast- and heat-resistant structure block.");
        REACTION_GUIDE.put(CLAY_DUST, "Clay dust: water turns it into clay; high heat fires it into ceramic.");
        REACTION_GUIDE.put(POWDERED_QUARTZ, "Powdered quartz: silica powder; melts into molten quartz and forms glass.");
        REACTION_GUIDE.put(BROKEN_COAL, "Broken coal: crushed carbon fuel that burns like coal dust.");
        REACTION_GUIDE.put(ISOTOPE_Z, "Isotope Z: unstable radioactive material; decays under heat or neutrons.");
        REACTION_GUIDE.put(ISOTOPE_ZS, "Isotope Zs: solid unstable isotope; a compact radioactive source.");
        REACTION_GUIDE.put(FERROFLUID, "Ferrofluid: magnetic liquid that spikes and follows magnetic fields.");
        REACTION_GUIDE.put(DYE, "Dye: colours liquids and stains nearby voxels.");
        REACTION_GUIDE.put(GLOW_MOTE, "Glow mote: tiny luminous spark that drifts and fades.");
        REACTION_GUIDE.put(DUSTY, "Dusty debris: inert specks that drift, settle and smother.");
        REACTION_GUIDE.put(FISH, "Fish: swims and schools in water, avoids hot water, flops toward water.");
        REACTION_GUIDE.put(BIRD, "Bird: flying creature that flocks, avoids obstacles and ground.");
        REACTION_GUIDE.put(ANTI_AIR, "Anti-air: cancels ordinary air movement in its cell.");
        REACTION_GUIDE.put(SPEED_GEL, "Speed gel: slippery surface that ramps movement speed up.");
        REACTION_GUIDE.put(BOUNCE_GEL, "Bounce gel: launches whatever touches it, harder at speed.");
        REACTION_GUIDE.put(MOLTEN_ALUMINUM, "Molten aluminum: water quenches it back to solid aluminum.");
        REACTION_GUIDE.put(PORTAL_ORANGE, "Orange portal: links to the blue portal and teleports matter.");
        REACTION_GUIDE.put(PORTAL_BLUE, "Blue portal: links to the orange portal and teleports matter.");
        REACTION_GUIDE.put(WALL_SOLID, "Barrier wall: blocks every material, still passable to players.");
        REACTION_GUIDE.put(WALL_SMOKE, "Barrier wall: passes gases, blocks liquids and powders.");
        REACTION_GUIDE.put(WALL_LIQUID, "Barrier wall: passes liquids, blocks gases and powders.");
        REACTION_GUIDE.put(WALL_HEAT, "Barrier wall: passes heat, blocks matter.");
        REACTION_GUIDE.put(WALL_ENERGY, "Barrier wall: passes energy, blocks matter.");
        REACTION_GUIDE.put(WALL_VOID, "Barrier wall: deletes whatever touches it.");
        REACTION_GUIDE.put(WALL_STONE, "Solid bit wall: blocks everything; stacks bit by bit.");
        REACTION_GUIDE.put(WALL_GLASS, "Glass bit wall: blocks everything, visibly transparent.");
        REACTION_GUIDE.put(WALL_METAL, "Metal bit wall: blocks everything; sturdy and conductive.");
        REACTION_GUIDE.put(AIR, "Air: empty space; carries pressure, wind and heat.");
        REACTION_GUIDE.put(MAGNESIUM, "Magnesium: burns white in oxygen; hot water gives hydrogen and base.");
        REACTION_GUIDE.put(PHOSPHORUS, "Phosphorus: self-ignites in air above ~40C, leaving toxic smoke.");
        REACTION_GUIDE.put(SULFUR, "Sulfur: burns to SO2, forms sulfides with metals, tarnishes silver.");
        REACTION_GUIDE.put(CHLORINE, "Chlorine: valence 1, EN 3.16 - strips electrons from metals (ionic salts), displaces iodine from iodide; toxic.");
        REACTION_GUIDE.put(POTASSIUM, "Potassium: violently reacts with water into hydrogen and base.");
        REACTION_GUIDE.put(CALCIUM, "Calcium: fizzes in water, giving hydrogen and calcium hydroxide.");
        REACTION_GUIDE.put(ZINC, "Zinc: dissolves in acid, releasing hydrogen.");
        REACTION_GUIDE.put(SILVER, "Silver: tarnishes with sulfur and destroys viruses on contact.");
        REACTION_GUIDE.put(LEAD, "Lead: dense toxic metal; acid slowly dissolves it.");
        REACTION_GUIDE.put(IODINE, "Iodine: violet crystal that sublimes into vapour when heated.");
        REACTION_GUIDE.put(BORON, "Boron: burns green; with sand and heat forms borosilicate glass.");
        REACTION_GUIDE.put(ARGON, "Argon: inert blanket gas; here it reverses rust back to iron");
        REACTION_GUIDE.put(HELIUM, "Helium: lightest gas; rises and lifts what is above it");
        REACTION_GUIDE.put(NEON, "Neon: discharge lamp; electricity sets its colour permanently");
        REACTION_GUIDE.put(XENON, "Xenon: bright cool white lamp light");
        REACTION_GUIDE.put(HYDROGEN_PEROXIDE, "Iodide catalyses it into oxygen; soap foams it. The decomposition is exothermic, so the foam warms.");
        REACTION_GUIDE.put(IODIDE, "Catalyst for peroxide decomposition - not consumed");
        REACTION_GUIDE.put(FOAM, "Unstable froth, collapses back into water");
        REACTION_GUIDE.put(SUGAR, "Sulfuric acid dehydrates it into carbon");
        REACTION_GUIDE.put(SULFURIC_ACID, "Dehydrating acid: chars sugar into carbon");
        REACTION_GUIDE.put(NITRIC_ACID, "Dissolves copper into blue-green nitrate + brown fumes");
        REACTION_GUIDE.put(NITROGEN_DIOXIDE, "Brown toxic fumes from nitric acid reactions");
        REACTION_GUIDE.put(COPPER_NITRATE, "Blue-green copper solution");
        REACTION_GUIDE.put(BAKING_SODA, "Bubbles CO2 with vinegar - mildly endothermic, so the mixture cools slightly.");
        REACTION_GUIDE.put(VINEGAR, "Weak acid; fizzes baking soda into CO2 (mildly endothermic).");
        REACTION_GUIDE.put(SODIUM_ACETATE, "Supersaturated: a seed crystal sets off chain crystallisation that is exothermic - a reusable hand warmer.");
        REACTION_GUIDE.put(SODIUM_ACETATE_SOLID, "Crystallised sodium acetate: the growing front releases heat (exothermic); warm it to dissolve.");
        REACTION_GUIDE.put(YEST, "Yeast: ferments sugar, honey, apple or milk when warm");
        REACTION_GUIDE.put(BEEF, "Beef: edible; chars near fire");
        REACTION_GUIDE.put(BREAD, "Bread: edible; baked from wheat, chars near fire");
        REACTION_GUIDE.put(EGG, "Egg: with wheat and water bakes into bread");
        REACTION_GUIDE.put(HONEY, "Honey: edible; ferments with yeast, chars near fire");
        REACTION_GUIDE.put(MILK, "Milk: edible; yeast turns it into vinegar");
        REACTION_GUIDE.put(APPLE, "Apple: edible; ferments with yeast");
        REACTION_GUIDE.put(CARROT, "Carrot: edible; chars near fire");
        REACTION_GUIDE.put(POTATO, "Potato: edible; chars near fire");
        REACTION_GUIDE.put(WHEAT, "Wheat: bakes into bread with water and heat");
        REACTION_GUIDE.put(PORK, "Pork: edible; chars near fire");
        REACTION_GUIDE.put(CHICKEN, "Chicken: edible; chars near fire");
        REACTION_GUIDE.put(COOKED_YOLK, "Cooked yolk: yolk set by lava or cooking heat; eating it restores more than raw yolk.");
        REACTION_GUIDE.put(CARPET, "Carpet: a decorative floor voxel. Painting into a carpet keeps its colour as a layer under your voxels.");
        REACTION_GUIDE.put(SUGAR, "Sugar: food and yeast fuel. Grains ride CO2 bubbles up through carbonated water (dancing-raisin demo).");
        REACTION_GUIDE.put(OOBLECK, "Oobleck (cornstarch + water): shear-thickening. It oozes slowly when left alone but jams solid under a fast hit or falling weight; no heat change.");
        REACTION_GUIDE.put(CORNSTARCH, "Cornstarch: fine starch powder. Mix it with water and it turns into shear-thickening oobleck.");
        REACTION_GUIDE.put(SLIME_GEL, "Slime (Portal sewage): slippery but adhesive. It sticks to walls and cushions what touches it.");
        REACTION_GUIDE.put(ADHESION_GEL, "Adhesion gel (cut from Portal 2): clings hard to any surface and holds matter and entities in place.");
        REACTION_GUIDE.put(REFLECTION_GEL, "Reflection gel (cut): a mirror coating. Light bounces off it cleanly, and it stays where it sticks.");
        REACTION_GUIDE.put(ALUMINUM_HYDROXIDE, "Aluminum hydroxide: white gelatinous precipitate; amphoteric - redissolves in excess alkali, and lava dehydrates it to alumina.");
        REACTION_GUIDE.put(COBALT_HYDROXIDE, "Cobalt hydroxide: rose-blue precipitate from a cobalt salt and alkali; it decomposes in heat.");
        REACTION_GUIDE.put(COBALT_NITRATE, "Cobalt nitrate: Co2+ solution; alkali drops a pink hydroxide, hot salt or acid turns the ion deep blue, and water restores pink.");
        REACTION_GUIDE.put(FERRIC_HYDROXIDE, "Ferric hydroxide: rust-brown Fe(OH)3 precipitate; heated, it gives up steam and becomes iron oxide.");
        REACTION_GUIDE.put(IRON_II_HYDROXIDE, "Iron(II) hydroxide: pale-green precipitate; oxygen in the air oxidises it to rust-brown Fe(OH)3.");
        REACTION_GUIDE.put(LEAD_HYDROXIDE, "Lead hydroxide: white precipitate; unlike zinc and aluminum it does not redissolve in ammonia.");
        REACTION_GUIDE.put(NICKEL_HYDROXIDE, "Nickel hydroxide: green precipitate from a nickel salt and alkali; a dissolved ammine tints it blue-violet.");
        REACTION_GUIDE.put(NICKEL_SULFATE, "Nickel sulfate: Ni2+ solution; alkali gives green hydroxide, ammonia tints the ammine blue-violet.");
        REACTION_GUIDE.put(ZINC_HYDROXIDE, "Zinc hydroxide: white precipitate; amphoteric - redissolves in excess alkali and in ammonia to zincate/tetraammine.");
        REACTION_GUIDE.put(ROPE, "Rope: a tether like a lead. It stays where you draw it instead of falling, stretches between bridge posts or a post and a plank deck, and you erase it to take it down.");
        REACTION_GUIDE.put(BRIDGE_POST, "Bridge post: a solid anchor for rope bridges.");
        REACTION_GUIDE.put(BRIDGE_PLANK, "Bridge plank: a walkable deck that rope spans support.");
    }

    static {
        // Family defaults: any element without a hand-written hint still explains itself in the
        // Atomizer hover guide, so the periodic entries are never silent.
        for (int id = 1; id < NAMES.size(); id++) {
            if (REACTION_GUIDE.containsKey(id)) continue;
            int fam = family(id);
            if (fam != 0) REACTION_GUIDE.put(id, familyHint(fam));
        }
    }

    /** One-line real-life behaviour for a chemistry family. */
    public static String familyHint(int fam) {
        return switch (fam) {
            case 1 -> "Alkali metal: valence 1, donates its lone electron outright (ionic bonds); reacts violently with water";
            case 2 -> "Alkaline earth: valence 2, donates two electrons (ionic bonds); reacts with water and acid";
            case 3 -> "Transition metal: variable valence, metallic bonds; conducts heat, dissolves in acid";
            case 4 -> "Post-transition metal: valence 2-4; reacts with acid and halogens";
            case 5 -> "Metalloid: valence 3-4, shares electrons (covalent network); brittle semiconductor";
            case 6 -> "Nonmetal: shares electrons (covalent bonds); reacts with hot oxygen";
            case 7 -> "Halogen: valence 1, takes one electron (ionic with metals); corrosive salt-former";
            case 8 -> "Noble gas: full octet, valence 0 - chemically inert, forms no bonds";
            case 9 -> "Lanthanide: reactive rare-earth metal";
            case 10 -> "Actinide: radioactive heavy metal";
            default -> "Periodic-table element";
        };
    }

    /** Reactions this element is known for. Kept short enough for a tooltip line. */
    public static String reactions(int id) {
        String hint = REACTION_GUIDE.get(id);
        if (hint != null) return hint;
        StringBuilder sb = new StringBuilder(switch (kind(id)) {
            case POWDER -> "Heat, pressure, mixing";
            case LIQUID -> "Heat, cold, mixing";
            case GAS -> "Heat, cold, pressure";
            case STATIC -> "Heat, acid, pressure";
            default -> "Nothing";
        });
        if (flammable(id)) sb.append(", fire");
        if (radioactive(id)) sb.append(", neutrons");
        if (isMagnetic(id)) sb.append(", magnets");
        return sb.toString();
    }

    private static final ItemStack[] ITEM_CACHE = new ItemStack[NAMES.size()];

    private Voxels() {}

    public static K kind(int id) {
        if (id <= 0 || id >= KINDS.size()) return K.STATIC;
        return KINDS.get(id);
    }
    public static int density(int id) {
        if (id <= 0 || id >= DENS.size()) return 255;
        return DENS.get(id);
    }

    /**
     * Sinking order on the Powder Toy weight scale. Solids are 100; unknown elements fall back by kind.
     * Everything that is not a gas gets a flat +10, so bulk matter is decisively heavier than air and
     * gases stay buoyant: powders sink through liquids, liquids sink through each other, and wind has
     * a much harder time shoving loose material around.
     */
    public static int sinkWeight(int id) {
        if (id <= 0) return 0;
        if (id >= NAMES.size()) return 100; // unknown/corrupt id: treat as immovable solid, never crash the tick
        Integer w = PT_WEIGHT.get(NAMES.get(id));
        int base = w != null ? w : switch (KINDS.get(id)) {
            case GAS -> 1;
            case LIQUID -> 30;
            case POWDER -> 60;
            default -> 100;
        };
        if (KINDS.get(id) == K.GAS) return base;
        // A flat +15 (was +10) makes piles settle decisively instead of sliding around like dust on ice.
        return Math.min(100, base + 15);
    }
    /**
     * Powder Toy energy particles (weight -1 on the wiki scale): light, frictionless, and they keep
     * flying until something stops them. They are treated as gases for rendering and buoyancy.
     */
    public static boolean isEnergy(int id) {
        return id == NEUTRON || id == PROTON || id == PHOTON || id == ELECTRON
                || id == BLUE_PHOTON || id == RED_PHOTON
                || id == DRAY || id == CRAY || id == ARAY || id == BRAY
                || id == EMP || id == SPRK || id == GRAVITON;
    }

    /** Elements whose fresh voxels carry a rainbow colour: a static hue until heat/pressure/reaction wakes it. */
    public static boolean rainbowVoxel(int id) {
        return id == FIREWORKS_POWDER || id == EXOTIC || id == EXOTIC_GRAY
                || id == GLOW || id == GLOWSTONE || id == PLASMA
                || id == NEUTRON || id == PROTON || id == ELECTRON
                || id == PHOTON || id == BLUE_PHOTON || id == RED_PHOTON
                || id == VIBRANIUM || id == GRAVITON || id == ANTIMATTER || id == BISMUTH;
    }

    /** Portals keep their own tint (front rim / dark back) instead of the generic rainbow. */
    public static boolean portalVoxel(int id) {
        return id == PORTAL_ORANGE || id == PORTAL_BLUE;
    }

    /** True for the incandescent melt phases: they fall hard and glow even when ambient is cool. */
    public static boolean molten(int id) {
        return id == MOLTEN_IRON || id == MOLTEN_COPPER || id == MOLTEN_GOLD
                || id == MOLTEN_TUNGSTEN || id == MOLTEN_ALUMINUM || id == MOLTEN_QUARTZ || id == MOLTEN_CLAY
                || id == MOLTEN_CERAMIC || id == BMTL || id == LAVA_ELEMENT
                || id == MOLTEN_TIN || id == MOLTEN_LEAD || id == MOLTEN_ZINC || id == MOLTEN_SILVER
                || id == MOLTEN_SALT;
    }

    /** Every molten metal (and lava) flows as a true liquid: no viscosity gate, full two-pixel leveling. */
    public static boolean isMoltenMetal(int id) {
        // Exactly the molten set (they drifted apart as duplicate lists once already).
        return molten(id);
    }

    /** Every gel voxel (Portal-style paints). Gels stick to the first surface they touch. */
    public static boolean isGel(int id) {
        return id == GEL || id == SPEED_GEL || id == BOUNCE_GEL
                || id == SLIME_GEL || id == ADHESION_GEL || id == REFLECTION_GEL;
    }

    /** Brittle building solids that can collapse when a span loses all support. */
    public static boolean structural(int id) {
        return id == BRICK || id == CERAMIC || id == GLASS || id == QUARTZ;
    }

    public static boolean isWall(int id) {
        return id == WALL_SOLID || id == WALL_SMOKE || id == WALL_LIQUID
                || id == WALL_HEAT || id == WALL_ENERGY || id == WALL_VOID
                || id == WALL_STONE || id == WALL_GLASS || id == WALL_METAL;
    }

    /** Solid Chisel-&-Bits-style walls: full barriers that build pixel by pixel. */
    public static boolean isBitWall(int id) {
        return id == WALL_STONE || id == WALL_GLASS || id == WALL_METAL;
    }

    /** Wall permeability: can voxel `mover` pass into/through wall `wallId`? */
    public static boolean wallAllows(int wallId, int mover) {
        if (mover <= 0) return true;
        if (wallId == WALL_SOLID) return false;
        if (wallId == WALL_SMOKE) return kind(mover) == K.GAS;
        if (wallId == WALL_LIQUID) return kind(mover) == K.LIQUID || isMoltenMetal(mover);
        if (wallId == WALL_HEAT) return false; // blocks until hot; melting handled in sim
        if (wallId == WALL_ENERGY) return isEnergy(mover);
        if (wallId == WALL_VOID) return false; // deletes on contact; handled in sim
        return false;
    }

    /**
     * Temperature at which a solid stops holding its shape. Below it, most solid voxels stay locked in
     * place; above it, heat unlocks them so they can creep and melt ("heated or cooled respectively").
     */
    public static float softenTemp(int id) {
        if (id == IRON) return 850.0F;
        if (id == COPPER) return 600.0F;
        if (id == GOLD) return 590.0F;
        if (id == TUNGSTEN) return 1300.0F;
        if (id == QUARTZ) return 950.0F;
        if (id == CERAMIC) return 700.0F;
        if (id == BRICK) return 700.0F;
        int ig = ignite(id);
        return ig > 0 ? ig * 0.7F : 260.0F;
    }

    /** Per-element terminal fall budget, rebuilt in refreshFallSpeed (hot loop reads the table). */
    private static volatile int[] fallStepsTable;

    /** Gravity sub-steps per tick for an element, from the refreshed table (direct compute as fallback). */
    public static int fallSteps(int id) {
        int[] t = fallStepsTable;
        return t != null && id >= 0 && id < t.length ? t[id] : computeFallSteps(id);
    }

    /**
     * Gravity sub-steps per tick. Powder Toy moves heavier matter further per frame, so weight decides
     * how fast a particle falls: a 98-weight solid drops four voxels a tick, water two, a gas none.
     */
    private static int computeFallSteps(int id) {
        int steps;
        if (isEnergy(id)) steps = 5;
        else if (molten(id)) steps = 4;   // molten matter plunges like a heavy liquid, not a slow ooze
        else {
            int w = sinkWeight(id);
            if (kind(id) == K.LIQUID) {
                // liquids keep their old viscosity feel: mercury and lava plunge, oil oozes
                steps = w >= 45 ? 3 : w >= 25 ? 2 : 1;
            } else if (w >= 90) steps = 4;
            else if (w >= 60) steps = 3;
            else if (w >= 30) steps = 2;
            else steps = 1;
        }
        // Goo is deliberately sluggish: its own viscosity setting damps the base fall rate before the
        // global "everything falls faster" multiplier is applied.
        if (id == GOO_SLIME) {
            steps = Math.max(1, steps * 2 / (PowderConfig.GOO_VISCOSITY.get() + 1));
        }
        // Deterministic per-element jitter keeps a faster world varied without a random call per voxel.
        float jitter = 1.0F;
        if (fallVariation > 0.0F) {
            int h = id * 0x45D9F3B;
            h ^= h >>> 16;
            jitter += (((h >>> 8) & 255) / 127.5F - 1.0F) * fallVariation;
        }
        // The slider is a velocity scale, not a raw step count: 1024 ~ one voxel/tick for light
        // matter, 32768 (default) ~ two blocks/tick, and the top of the slider is far beyond that.
        // At 5 the fraction is so small the voxel is effectively frozen instead of moving every tick.
        // TPS semantics (user-requested, intuitive): TPS is steps per real second and each pass moves
        // the FULL per-step distance - no divisor split - so doubling TPS genuinely doubles motion
        // speed. (The old split made TPS a smoothness-only knob, which read as broken.) Cohesion at
        // high TPS comes from marching + velocity accumulation, not from shrinking steps.
        // The Fall speed slider scales the cap too (otherwise the cap binds and the slider does
        // nothing), but never past 4x the Fall cap slider: an unbounded scale let 2.0E9 attempt
        // millions of cell swaps per voxel per pass.
        // The effective cap must also scale with the vertical-fall setting: at the old
        // two-step terminal cap every element fell at the same rate, flattening the
        // weight-derived differences that computeFallSteps encodes.
        int scaledCap = Math.max(1, (int) Math.round(looseStepCap() * fallSpeed
                * Voxels.verticalFall() / PowderConfig.FALL_SPEED_REFERENCE));
        int cap = Math.max(1, Math.min(fallCapLoose, scaledCap));
        float kindScale = kind(id) == K.LIQUID ? liquidSpeed : 1.0F;
        return Math.min(cap, spendFraction(steps * fallSpeed * jitter * kindScale / 1024.0F));
    }

    /**
     * Ceiling on how many cells one loose voxel may cross in a single simulation pass. The
     * "Fall cap" slider is the absolute limit and the fall-speed slider scales down from it:
     * at the shipped default speed the cap applies in full, below it the cap shrinks with the
     * slider, above it nothing changes (you are already at the cap - raise the cap for more).
     */
    public static int looseStepCap() {
        return fallStepCap;
    }

    /**
     * Friction 0..1: chance to refuse a horizontal slide for one tick. Gases and energy are nearly
     * frictionless, running liquids are slick, sticky powders and gels grip the surface. This is what
     * stops a pile of sand behaving like ball bearings while still letting water level out.
     */
    public static float friction(int id) {
        if (isEnergy(id) || kind(id) == K.GAS) return 0.02F;
        if (Voxels.isGel(id) || id == GOO_SLIME || id == NAPALM || id == WAX || id == PASTE || id == OOBLECK) return 0.62F;
        if (kind(id) == K.LIQUID) {
            if (id == WATER_ELEMENT || id == DISTILLED_WATER || id == SALTWATER || id == BUBBLE_WATER || id == HEAVY_WATER) return 0.30F;
            if (id == MERCURY || isMoltenMetal(id)) return 0.12F;
            if (id == OIL || id == DIESEL || id == CATALYST) return 0.30F;
            return 0.16F;
        }
        if (id == SNOW || id == RIME || id == FOG) return 0.10F;
        if (kind(id) == K.POWDER) {
            int w = sinkWeight(id);
            return w >= 80 ? 0.48F : w >= 55 ? 0.36F : 0.26F;
        }
        return 0.75F;
    }

    /** Solid and semi-solid voxels push back against entities; gases and fine haze do not. */
    public static boolean collidable(int id) {
        if (id <= 0) return false;
        K k = kind(id);
        return k == K.STATIC || k == K.POWDER || k == K.LIQUID;
    }

    /** Structural matter that still stops the player; everything else is walk-through. */
    private static final Set<Integer> PLAYER_SOLIDS = Set.of(
            DIRT, IRON, STONE, GLASS, ICE, TIN, STEEL, REFINED_OBSIDIAN, VIBRANIUM,
            BRIDGE_POST, BRIDGE_PLANK
    );

    /**
     * Almost every particle is walk-through now. Only structural solids such as dirt, iron and stone
     * keep a collision shape; powders, liquids and gases are still targetable and still shoved when
     * walked into, but they no longer behave like invisible full cubes.
     */
    public static boolean blocksPlayer(int id) {
        return id > 0 && PLAYER_SOLIDS.contains(id);
    }

    /** Fire-type elements that can light an osmium portal as an alternative to flint and steel. */
    public static boolean isFireElement(int id) {
        return id == FLAME || id == LAVA_ELEMENT || id == NAPALM || id == PLASMA
                || id == FIREWORKS_POWDER || id == FUSE || id == THERMITE || id == GLOWSTONE
                || id == SPRK;
    }

    /** Real-life magnetic/ferromagnetic responders. */
    public static boolean isMagnetic(int id) {
        return id == IRON || id == STEEL || id == MOLTEN_IRON || id == FERROFLUID
                || id == BMTL || id == TUNGSTEN || id == MOLTEN_TUNGSTEN;
    }

    /** Elements that create a magnetic/electromagnetic field in this sim. */
    public static boolean isMagnetSource(int id) {
        return id == ELECTRON || id == PROTON || id == SPRK || id == REDSTONE
                || id == BTRY || id == LIGH;
    }

    /**
     * Block-light level emitted by a loose voxel. Deliberately separate from fire elements: GLOW should
     * light its surroundings without also igniting osmium portals.
     * Kept softer than "always full-bright block" so glow feels more like small hot pixels.
     */
    public static int lightEmission(int id) {
        if (isLed(id)) return 12;
        if (id == FLAME) return 9;
        if (id == LAVA_ELEMENT) return 11;
        if (id == GLOW || id == GLOWSTONE) return 10;
        if (id == NEON) return 9;    // warm discharge-tube light
        if (id == XENON) return 11;  // bright cool lamp light
        if (id == PHOTON || id == BLUE_PHOTON || id == RED_PHOTON) return 7;
        if (id == PLASMA) return 12;
        if (id == SPRK) return 6;
        return 0;
    }

    public static boolean isLed(int id) {
        return id >= LED_RED && id <= LED_ROSE || id >= LED_RED_DARK && id <= LED_ROSE_DARK;
    }

    public static int ledColor(int id) {
        int hue = id >= LED_RED_DARK ? id - LED_RED_DARK : id - LED_RED;
        return switch (hue) {
            case 0 -> 0xFF2038;
            case 1 -> 0xFF8018;
            case 2 -> 0xFFE830;
            case 3 -> 0xA8F020;
            case 4 -> 0x20F050;
            case 5 -> 0x20F0A0;
            case 6 -> 0x20E8F0;
            case 7 -> 0x2088FF;
            case 8 -> 0x3048FF;
            case 9 -> 0x8838F0;
            case 10 -> 0xF030C8;
            case 11 -> 0xFF3878;
            default -> 0;
        };
    }

    /**
     * How far a voxel is shoved when a player walks into it. Light haze travels a long way; heavy
     * metal barely budges. Used by the partial-collision displacement, not by the simulation itself.
     */
    public static int pushSteps(int id) {
        if (id <= 0) return 0;
        int w = weight(id);
        if (w <= PowderConfig.PLAYER_PUSH_WEIGHT_LIGHT.get()) return 4;
        if (w <= PowderConfig.PLAYER_PUSH_WEIGHT_MEDIUM.get()) return 3;
        if (w <= PowderConfig.PLAYER_PUSH_WEIGHT_HEAVY.get()) return 2;
        return 1;
    }

    /** Chance for a walked-into voxel to move at all; heavier particles resist more. */
    public static float pushChance(int id) {
        if (id <= 0) return 0.0F;
        float w = weight(id);
        return Math.max(PowderConfig.PLAYER_PUSH_CHANCE_MIN.get().floatValue(),
                Math.min(1.0F, PowderConfig.PLAYER_PUSH_CHANCE_BASE.get().floatValue()
                        - w / PowderConfig.PLAYER_PUSH_CHANCE_WEIGHT_DIVISOR.get().floatValue()));
    }

    /** Wood that an axe cuts into sawdust. Tree trunks and the new species logs all count. */
    public static boolean isTreeWood(int id) {
        return id == WOOD || id == TRUNK;
    }

    /** Axe-cuttable wood: trunks, logs, leaves/needles, caps and small life. */
    public static boolean isCuttableWood(int id) {
        return isTreeWood(id) || isTreeLeaf(id) || id == MUSHROOM || isAntSegment(id) || isWormSegment(id);
    }

    /** All three segments of a marching ant, including the original head voxel. */
    public static boolean isAntSegment(int id) {
        return id == ANT || id == ANT_BODY || id == ANT_TAIL;
    }

    /** All four segments of a burrowing worm, including the original head voxel. */
    public static boolean isWormSegment(int id) {
        return id == WORM || id == WORM_BODY || id == WORM_TAIL;
    }

    /** Leaves, needles and caps: all cuttable and burnable plant matter. */
    public static boolean isTreeLeaf(int id) {
        return id == LEAF || id == LEAF_BIRCH || id == LEAF_SPRUCE || id == PLANT || id == VINE
                || id == MUSHROOM_CAP;
    }

    /** Everything that belongs to a living seed/tree/mushroom/creature chain. */
    public static boolean isLife(int id) {
        return isTreeWood(id) || isTreeLeaf(id) || id == SEED || id == ACORN || id == SEED_BIRCH
                || id == SEED_SPRUCE || isWormSegment(id) || isAntSegment(id) || id == MYCELIUM
                || id == MUSHROOM || id == BLOOD || id == GOO_SLIME || id == BIRD;
    }

    /** Solids are full-height collision; semi-solid liquids give a little underfoot. */
    public static float collisionHeight(int id) {
        K k = kind(id);
        if (k == K.STATIC) return 1.0F;
        if (k == K.POWDER) return 0.94F;
        return 0.72F;
    }

    // Bounds-guarded accessors: a corrupt/legacy id must degrade to a harmless default, never
    // throw inside the tick loop (these run per-voxel in heat/can/rebuild paths).
    public static int color(int id) { return id >= 0 && id < COLORS.size() ? COLORS.get(id) : 0; }

    /**
     * Flame-test colour (line emission of the metal in a flame, temperature-independent):
     * Li carmine, Na golden yellow, K lilac, Ca brick red, Sr scarlet, Ba apple green,
     * Cu blue-green, Pb blue-white, Zn weak blue-green, B bright green, Tl pure green,
     * Rb red-violet, Cs blue-violet. 0 = no characteristic flame colour (Fe/Au/Ag burn pale).
     */
    public static int flameColor(int id) {
        if (id == LITHIUM) return 0xFF0040;
        if (id == SODIUM) return 0xFFC800;
        if (id == POTASSIUM) return 0xC87FE0;
        if (id == CALCIUM) return 0xFF4D00;
        if (id == STRONTIUM) return 0xE0112B;
        if (id == BARIUM) return 0x9FE870;
        // Copper colours from metal, molten metal and its salts alike (the flame test burns salts).
        if (id == COPPER || id == MOLTEN_COPPER || id == COPPER_SULFATE || id == COPPER_NITRATE) return 0x00C2A8;
        if (id == LEAD || id == MOLTEN_LEAD) return 0xAFC4FF;
        if (id == ZINC || id == MOLTEN_ZINC) return 0x7FE8C8;
        if (id == BORON) return 0x00E676;
        if (id == THALLIUM) return 0x00FF41;
        if (id == RUBIDIUM) return 0xD82868;
        if (id == CESIUM) return 0x8080FF;
        if (id == GREEK_FIRE) return 0x28FF45; // bright green flame (user-specified signature)
        return 0;
    }
    public static float baseTemp(int id) { return id >= 0 && id < TEMPS.size() ? TEMPS.get(id) : 22.0F; }
    public static float hcond(int id) { return id >= 0 && id < HCOND.size() ? HCOND.get(id) : 0.0F; }
    /** Powder Toy style conductivity 0ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã…â€œ250. */
    public static int conductivity(int id) { return Math.round(hcond(id) * 250.0F); }
    public static int ignite(int id) { return id >= 0 && id < IGNITE.size() ? IGNITE.get(id) : 0; }

    /**
     * Temperature (ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â°C) at which the element detonates, or 0 when it is not an explosive.
     * Every explosive has an explicit threshold and none is below 150 ÃƒÆ’Ã¢â‚¬Å¡Ãƒâ€šÃ‚Â°C, so nothing goes off while it
     * is merely warm to the touch.
     */
    public static int explodeTemp(int id) {
        if (id == GUNPOWDER) return 300;
        if (id == NITROGLYCERIN) return 150;
        if (id == BOMB) return 250;
        if (id == C4) return 400;
        if (id == FIREWORKS_POWDER) return 250;
        if (id == TNT) return 230;
        if (id == ANAR) return 300;
        if (id == LITHIUM) return 180;
        if (id == RUBIDIUM) return 120;
        if (id == SODIUM) return 150;
        if (id == VIRUS) return 90;
        if (id == COAL_DUST) return 0;         // burns, never detonates
        return 0;
    }
    public static int weight(int id) { return WEIGHTS.get(id); }
    public static float reactivity(int id) { return REACTIVITY.get(id); }
    public static String name(int id) { return NAMES.get(id); }
    public static int count() { return NAMES.size(); }
    public static int idByName(String name) { return BY_NAME.getOrDefault(name, -1); }

    /** Heavier particles are a little less likely to start a reaction, but carry more punch when they do. */
    public static float weightFactor(int id) {
        float w = 1.25F - (weight(id) - 20) / 300.0F;
        return Math.max(0.40F, Math.min(1.35F, w));
    }

    /** Combined chance modifier for a reaction between two elements. */
    public static float reactionChance(int self, int other, float base) {
        float w = weightFactor(self);
        if (other > 0) w = 0.5F * (w + weightFactor(other));
        float p = base * reactivity(self) * w;
        return Math.max(0.0F, Math.min(1.0F, p));
    }

    /**
     * Base lifetime in game ticks. 0 means permanent (solids and internal products).
     * Gases burn off quickly, liquids and powders linger long enough to build with.
     */
    public static int lifetimeTicks(int id) {
        if (id == FLAME) return 160;
        if (id == STEAM) return 150; // shorter travel (was 220): steam dissipates closer to source
        if (id == SMOKE) return 420;
        if (id == POISON_GAS) return 600;
        if (id == SHRINK) return Math.max(20, PowderConfig.SHRINK_VOXEL_LIFETIME_TICKS.get());
        if (id == WATER_ELEMENT) return 700;      // water evaporates noticeably faster than other liquids
        if (id == OIL) return 1800;
        if (id == NAPALM) return 1200;
        if (id == GEL) return 1800;
        if (id == ACID) return 1200;
        if (id == LAVA_ELEMENT) return 2000;
        if (id == MERCURY) return 2400;
        if (id == SALT) return 1800;
        if (id == GUNPOWDER) return 1200;
        if (id == THERMITE) return 1800;
        if (id == COAL_DUST) return 1800;
        if (id == SAND_ELEMENT) return 2400;
        if (id == NITROGLYCERIN) return 900;
        if (id == WAX) return 1500;
        if (id == WOOD) return 900;
        if (id == BOMB) return 1200;
        if (id == FIREWORKS_POWDER) return 900;
        if (id == BROKEN_VIBRANIUM) return 1800;
        // GRAVITY is a permanent well: a black hole that evaporates after 90 seconds is no fun
        if (id == GRAVITY) return 0;
        if (id == DIRT) return 3600;
        if (id == LEAF) return 900;
        if (id == SEED) return 1800;
        if (id == ACORN) return 2400;
        if (id == WORM || id == WORM_BODY || id == WORM_TAIL) return 2000;
        if (id == MYCELIUM) return 3000;
        if (id == MUSHROOM) return 1500;
        if (id == SNOW) return 1800;
        if (id == VINE) return 1200;
        // Energy particles fade quickly instead of littering the world with permanent projectiles.
        if (id == NEUTRON || id == PROTON || id == PHOTON || id == ELECTRON) return 40;
        if (id == DRAY || id == CRAY || id == ARAY || id == BRAY || id == EMP || id == SPRK
                || id == GRAVITON) return 40;
        if (id == LIGH) return 60;        // a bolt fades instead of accumulating forever
        if (id == RAD_STEAM) return 180;  // contaminated vapour disperses instead of filling the world
        if (id == MOLTEN_IRON || id == MOLTEN_COPPER || id == MOLTEN_GOLD) return 3000;
        if (id == CO2) return 400;
        if (id == BMTL) return 3000;
        if (id == BROKEN_METAL) return 1800;

        if (id == HYDROGEN) return 600;
        if (id == DISTILLED_WATER) return 1100;
        if (id == BUBBLE_WATER) return 1100;
        if (id == BOYLE) return 1100;
        if (id == FOG) return 300;
        if (id == WARP) return 60;
        if (id == BLUE_PHOTON) return 40;
        if (id == RED_PHOTON) return 40;
        if (id == MOLTEN_QUARTZ) return 3000;
        if (id == MOLTEN_CLAY) return 3000;
        if (id == MOLTEN_CERAMIC) return 3000;

        if (id == CLAY) return 3000;
        if (id == PASTE) return 1800;
        if (id == NITRATE) return 1800;
        if (id == TNT) return 1800;
        if (id == DIESEL) return 2400;
        if (id == ANAR) return 1800;
        if (id == CATALYST) return 2400;
        if (id == MOLTEN_TUNGSTEN) return 3000;
        if (id == NOBLE_GAS) return 600;
        if (id == PLASMA) return 60;
        if (id == EXOTIC) return 1800;
        if (id == GLOW) return 2400;
        if (id == SAWDUST) return 1800;
        if (id == ISOTOPE) return 2400;
        if (id == OXYGEN) return 300;
        if (id == REDSTONE || id == GLOWSTONE) return 2400;
        if (id == TIN || id == STEEL || id == REFINED_OBSIDIAN) return 0;

        return 0;
    }

    /**
     * Lifetime expressed in 20-tick aging units (0..255). 0 means permanent. Everything lives twice as
     * long as the old table: builds hold together, and a scene is not gone before you finish it.
     */
    public static int lifeUnits(int id) {
        int ticks = lifetimeTicks(id);
        if (ticks <= 0) return 0;
        double scaled = ticks * 1.5D * PowderConfig.PARTICLE_LIFETIME_MULTIPLIER.get();
        return Math.max(3, Math.min(255, (int) Math.round(scaled / 10.0D)));
    }

    /** The item form of an element (powders, liquids, etc. all have block items), or EMPTY. */
    public static ItemStack itemFor(int id) {
        if (id <= 0 || id >= ITEM_CACHE.length) return ItemStack.EMPTY;
        ItemStack cached = ITEM_CACHE[id];
        if (cached == null) {
            Item item = ForgeRegistries.ITEMS.getValue(new ResourceLocation("powdercraft", NAMES.get(id)));
            cached = (item == null || item == Items.AIR) ? ItemStack.EMPTY : new ItemStack(item);
            ITEM_CACHE[id] = cached;
        }
        return cached.isEmpty() ? ItemStack.EMPTY : cached.copy();
    }

    /** Voxel id for a Powdercraft block, or -1 if it can't live as a voxel. */
    public static int idOf(Block block) {
        var key = ForgeRegistries.BLOCKS.getKey(block);
        if (key == null || !key.getNamespace().equals("powdercraft")) return -1;
        Integer id = BY_NAME.get(key.getPath());
        if (id == null || id == STONE || id == GLASS || id == ICE) return -1;
        return id;
    }
}



