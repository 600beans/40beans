package com.powdercraft.client;

import com.powdercraft.block.Voxels;
import com.powdercraft.compat.AE2Compat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;

public class ElementInfoScreen extends Screen {
    private final ItemStack stack;
    private final int elementId;

    public ElementInfoScreen(ItemStack stack, int elementId) {
        super(Component.literal("Element Info"));
        this.stack = stack;
        this.elementId = elementId;
    }

    /** Screen to return to when the info panel closes (the Atomizer, an inventory, or null). */
    private static Screen returnTo;

    public static void openFor(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        int id = resolveElementId(stack);
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        boolean powdercraftItem = key != null && "powdercraft".equals(key.getNamespace());
        if (id <= 0 && !powdercraftItem) return;
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.screen instanceof ElementInfoScreen)) returnTo = mc.screen;
        mc.setScreen(new ElementInfoScreen(stack.copy(), id));
    }

    /**
     * Closes the info panel and restores whatever was underneath. The old close path called
     * setScreen(null), which threw away the Atomizer when inspecting from inside it.
     */
    public static void closeToPrevious() {
        Minecraft mc = Minecraft.getInstance();
        Screen back = returnTo;
        returnTo = null;
        if (mc.screen instanceof ElementInfoScreen) mc.setScreen(back);
    }

    public static int resolveElementId(ItemStack stack) {
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (key == null) return 0;
        // block/item names mostly match voxel names
        String path = key.getPath();
        int id = Voxels.idByName(path);
        if (id > 0) return id;
        // common aliases
        if (path.equals("powder_wand")) return 0;
        if (path.equals("voxel_bottle")) {
            net.minecraft.nbt.CompoundTag tag = stack.getTag();
            if (tag != null && tag.contains("VoxelId")) return tag.getInt("VoxelId");
        }
        if (path.equals("voxel_bowl")) {
            net.minecraft.nbt.CompoundTag tag = stack.getTag();
            if (tag != null && tag.contains("VoxelId")) return tag.getInt("VoxelId");
        }
        return 0;
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderBackground(g);
        int w = Math.min(320, this.width - 40);
        int h = Math.min(220, this.height - 40);
        int x = (this.width - w) / 2;
        int y = (this.height - h) / 2;
        // cute panel
        g.fill(x - 2, y - 2, x + w + 2, y + h + 2, 0xFFB9A7D8);
        g.fill(x, y, x + w, y + h, 0xFFF8F3FF);
        g.fill(x, y, x + w, y + 22, 0xFFE7D9FF);
        g.drawString(font, "Powdercraft Info", x + 8, y + 7, 0x5A3A7A, false);

        int yy = y + 30;
        if (stack.getItem() instanceof com.powdercraft.item.PowderWandItem) {
            g.drawString(font, "Atomizer", x + 10, yy, 0x3A2A4A, false); yy += 12;
            for (String line : wrap("Sprays/erases voxel elements, paints Tiny Worlds, and can place solid machine blocks. Hold right click to spray. Sneak+right click opens element picker. [ / ] change brush size, middle mouse locks paint distance, = clears loose particles nearby.", w - 20)) {
                g.drawString(font, line, x + 10, yy, 0x5B4A6A, false); yy += 10;
            }
            yy += 4;
            for (String line : wrap("Tips: use small brush for precision, distance mode for mid-air painting, and walls to build tiny pipes/chambers.", w - 20)) {
                if (yy > y + h - 16) break;
                g.drawString(font, line, x + 10, yy, 0x6A4F86, false); yy += 10;
            }
            g.drawString(font, "Hold/press P to close", x + w - 108, y + h - 12, 0x8A77A5, false);
            super.render(g, mouseX, mouseY, partial);
            return;
        }

        if (elementId <= 0) {
            g.drawString(font, stack.getHoverName().getString(), x + 10, yy, 0x3A2A4A, false); yy += 12;
            String desc = describeItem(stack);
            for (String line : wrap(desc, w - 20)) {
                g.drawString(font, line, x + 10, yy, 0x5B4A6A, false); yy += 10;
            }
            g.drawString(font, "Hold/press P to close", x + w - 108, y + h - 12, 0x8A77A5, false);
            super.render(g, mouseX, mouseY, partial);
            return;
        }

        String name = Voxels.name(elementId);
        int color = Voxels.color(elementId);
        g.fill(x + 10, yy - 2, x + 24, yy + 12, 0xFF000000 | color);
        g.drawString(font, pretty(name), x + 30, yy, 0x3A2A4A, false);
        g.drawString(font, "#" + elementId + "  " + Voxels.kind(elementId).name().toLowerCase(), x + 30, yy + 10, 0x7A5E96, false);
        yy += 28;

        List<String> props = new ArrayList<>();
        props.add("What it does: " + behavior(name, elementId));
        props.add("Body: " + bodyType(name, elementId));
        props.add("Attraction/force: " + attraction(name, elementId));
        props.add("Phase/changes: " + phaseChanges(name, elementId));
        props.add("Drink effect: " + com.powdercraft.block.ConsumeLogic.effectLabel(elementId));
        props.add(String.format("Density: %.1f   Weight: %d   Heat conduct: %.2f", (float)Voxels.density(elementId), Voxels.sinkWeight(elementId), Voxels.hcond(elementId)));
        props.add(String.format("Base temp: %.0fC   Ignite: %s   Solubility: %.2f", Voxels.baseTemp(elementId), Voxels.ignite(elementId)>0?Voxels.ignite(elementId)+"C":"no", Voxels.solubility(elementId)));
        props.add("Flags: " + flags(elementId));
        List<String> ae2 = AE2Compat.rewardNamesForDisplay(elementId);
        props.add("AE2 rewards (if AE2 installed): " + (ae2.isEmpty() ? "none" : String.join(", ", ae2)));
        props.add("Drops: reactions can drop vanilla/material items; AE2 rewards are chance-based.");

        for (String line : props) {
            for (String wline : wrap(line, w - 24)) {
                if (yy > y + h - 14) break;
                g.drawString(font, wline, x + 10, yy, 0x5B4A6A, false);
                yy += 10;
            }
        }
        g.drawString(font, "Hold/press P to close", x + w - 108, y + h - 12, 0x8A77A5, false);
        super.render(g, mouseX, mouseY, partial);
    }

    @Override
    public void onClose() {
        closeToPrevious();
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // Hold P to inspect: the key PRESS does nothing here (the release closes it), so
        // holding keeps the panel up instead of toggling it off under the finger.
        if (Keys.INFO.matches(keyCode, scanCode)) return true;
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private static String pretty(String name) {
        String[] parts = name.split("_");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
        }
        return sb.toString();
    }

    private static String flags(int id) {
        List<String> f = new ArrayList<>();
        if (Voxels.flammable(id)) f.add("flammable");
        if (Voxels.molten(id)) f.add("molten");
        if (Voxels.radioactive(id)) f.add("radioactive");
        if (Voxels.isEnergy(id)) f.add("energy");
        if (Voxels.isWall(id)) f.add("wall");
        if (Voxels.isFireElement(id)) f.add("fire");
        if (Voxels.lightEmission(id) > 0) f.add("light");
        if (Voxels.isMagnetic(id)) f.add("magnetic");
        return f.isEmpty() ? "none" : String.join(", ", f);
    }

    private static String behavior(String name, int id) {
        String direct = switch (name) {
            case "water_element" -> "Real-life analog: water. Flows and pools, cools hot materials, boils into steam at high heat, freezes into ice when cold, and carries pressure through pipes and gaps.";
            case "lava_element" -> "Real-life analog: lava/magma. Dense hot fluid that ignites flammables, melts softer solids, and cools into stone-like solids when exposed to cold/water.";
            case "steam" -> "Real-life analog: steam/water vapor. Hot gas that rises quickly, spreads pressure, and condenses back toward water when cooled.";
            case "smoke" -> "Real-life analog: smoke/soot-laden air. Light hot byproduct of burning that rises, drifts, and disperses over time.";
            case "gravity" -> "Powdercraft anomaly: a gravity well. Pulls nearby voxels inward (N-body style attraction in sim) and compresses matter into dense clumps.";
            case "antimatter" -> "Powdercraft anomaly inspired by antimatter. Violent contact/reaction behavior and strong destabilization when mixed; not a real-life stable material.";
            case "uranium","plutonium","thorium","polonium" -> "Real-life analog: radioactive metals/isotopes. Dense solids that can emit radiation effects, build heat/charge, and participate in high-energy reactions.";
            case "fireworks_powder" -> "Real-life analog: pyrotechnic composition. Ignites quickly, launches sparks/color bursts, and is sensitive to heat or sparks.";
            case "tnt","c4","nitroglycerin","bomb","gunpowder" -> "Real-life analog: explosive/propellant. Stores chemical energy and can detonate or rapidly burn from heat, shock, pressure, or ignition.";
            case "oil","diesel","napalm" -> "Real-life analog: hydrocarbon fuels. Flammable liquids that spread, soak surfaces, burn hot, and produce smoke/pressure.";
            case "ice" -> "Real-life analog: solid water ice. Rigid/brittle crystal that melts into water near 0C and can cool nearby materials.";
            case "rime" -> "Real-life analog: frost/rime ice. Light, brittle frozen deposit that melts quickly under heat.";
            case "snow" -> "Real-life analog: snow. Soft granular ice crystals; compressible pile that melts into water when warmed.";
            case "sand_element" -> "Real-life analog: sand. Loose granular mineral grains that pour/pile, can bury gaps, and fuse toward glass when very hot.";
            case "glass" -> "Real-life analog: glass. Hard, brittle amorphous solid; rigid until very high heat softens/melts it.";
            case "flame" -> "Real-life analog: flame/hot combustion gas. Rises quickly, transfers heat, ignites flammable materials, and dies out as fuel/heat dissipates into smoke.";
            case "plasma" -> "Real-life analog: plasma (ionized gas). Extremely hot, energetic, and expansive; dumps heat into nearby matter and can trigger violent reactions before cooling.";
            case "spark" -> "Real-life analog: electrical spark. Tiny, brief, high-temperature discharge that can ignite fuels or trigger sensitive elements.";
            case "photon","blue_photon","red_photon" -> "Real-life analog: light/photon. Fast short-range light particle that bounces, can pass through glass, and transfers energy/heat on impact.";
            case "electron" -> "Real-life analog: electron. Light charged particle with short travel range; can interact electrically, scatter, and trigger energy reactions.";
            case "proton" -> "Real-life analog: proton. Heavier positively charged particle; short-range, high-impact energy carrier for reactions.";
            case "neutron" -> "Real-life analog: neutron. Neutral penetrating particle; short-to-medium range and useful for triggering nuclear/transmutation reactions.";
            case "lightning" -> "Real-life analog: lightning/electric discharge. Fast, high-energy strike that delivers heat/charge and can ignite or trigger reactions.";
            case "ember" -> "Real-life analog: ember/hot coal fragment. Small glowing solid that lingers, radiates heat, and can relight flammable materials.";
            case "acid","caustic" -> "Real-life analog: corrosive acid/caustic fluid. Flows and chemically eats susceptible materials; dangerous on contact.";
            case "mercury" -> "Real-life analog: mercury. Very dense liquid metal that flows smoothly, sinks under lighter liquids, and conducts heat.";
            case "magnesium" -> "Real-life analog: magnesium. Light silvery metal; burns with a brilliant white flame and reacts with hot water to give hydrogen and magnesium hydroxide.";
            case "boron" -> "Real-life analog: boron. Dark metalloid; burns green and, with sand at high heat, forms borosilicate glass.";
            case "phosphorus" -> "Real-life analog: white phosphorus. Waxy, self-igniting in air at low temperature, producing dense oxide smoke.";
            case "sulfur" -> "Real-life analog: sulfur. Yellow brittle solid; burns to SO2, tarnishes metals and forms sulfides.";
            case "chlorine" -> "Real-life analog: chlorine gas. Dense yellow-green toxic gas; reacts with sodium to salt and with hydrogen to hydrochloric acid.";
            case "potassium" -> "Real-life analog: potassium. Soft alkali metal that reacts violently with water, giving hydrogen and potassium hydroxide.";
            case "calcium" -> "Real-life analog: calcium. Reactive alkaline-earth metal; fizzes in water to hydrogen and calcium hydroxide.";
            case "zinc" -> "Real-life analog: zinc. Bluish metal that dissolves in acid releasing hydrogen.";
            case "silver" -> "Real-life analog: silver. Shiny metal; tarnishes with sulfur and is antimicrobial.";
            case "lead" -> "Real-life analog: lead. Dense toxic metal; resists water but dissolves in acid.";
            case "iodine" -> "Real-life analog: iodine. Violet-black crystal that sublimes into a violet vapour when heated.";
            case "hydrogen" -> "Real-life analog: hydrogen gas. Extremely light, rises fast, diffuses easily, and is highly flammable in air/oxygen.";
            case "oxygen","liquid_oxygen" -> "Real-life analog: oxygen (gas/liquid). Not fuel by itself but strongly supports combustion; makes fires burn hotter/faster.";
            case "nitrogen","ln2" -> "Real-life analog: nitrogen/liquid nitrogen. Mostly inert; used here as coolant/diluent that can suppress fire and absorb heat.";
            case "helium" -> "Real-life analog: helium. Very light inert gas that rises and disperses without burning.";
            case "neon","noble_gas" -> "Real-life analog: noble gas. Inert, non-flammable, drifts/disperses and mainly affects pressure/spacing.";
            case "dust","coal_dust","rust_powder","sawdust" -> "Real-life analog: fine particulate dust. Loose, soft granular material that piles, can be stirred up, and may burn/react depending on composition.";
            case "ash" -> "Real-life analog: ash. Light, powdery combustion residue; soft pile that drifts and smears.";
            case "stone","basalt","granite","rock" -> "Real-life analog: stone/rock. Heavy rigid solid, resistant to flow and ordinary pressure; can crack or melt only at extreme heat.";
            case "metal","iron","steel","copper","gold","tin","tungsten","aluminum" -> "Real-life analog: metal. Dense rigid solid, good heat conductor; can melt at high temperature and re-solidify when cooled.";
            case "wood","trunk" -> "Real-life analog: wood. Fibrous solid (stiff but not stone-hard), flammable, chars/burns when heated.";
            case "clone_voxel" -> "Powdercraft machine/anomaly. Clones nearby voxel material patterns, creating repeated structures or spreading material.";
            case "void" -> "Powdercraft anomaly: void sink. Deletes/consumes matter it contacts instead of storing it.";
            case "vent" -> "Powdercraft machine: vent. Releases or routes pressure/flow, useful for moving gases or liquids.";
            case "pipe","ppip" -> "Powdercraft machine: pipe/channel. Guides flow through a constrained path rather than letting it spread freely.";
            case "pump" -> "Powdercraft machine: pump. Applies directional force to move fluids/gases/material through systems.";
            case "heater","heac" -> "Powdercraft machine: heater. Adds heat energy to nearby voxels, driving melting, boiling, and ignition.";
            case "fuse" -> "Real-life analog: fuse. Slow/controlled burn path that carries ignition to explosives or other flammable parts.";
            case "portal_blue","portal_orange" -> "Powdercraft anomaly: paired portals. Teleports matter between linked endpoints (game rule), preserving motion/flow in a playful way.";
            case "sponge" -> "Real-life analog: sponge. Soft porous solid that absorbs nearby liquid and holds it.";
            case "wifi" -> "Powdercraft machine signal element. Transmits triggers/signals wirelessly for contraptions.";
            case "wall_solid","wall_liquid","wall_gas","wall_smoke","wall_heat","wall_energy","wall_void" -> "Powdercraft barrier. Rigid immovable wall that selectively blocks/passes specific materials or energy types.";
            case "saltwater" -> "Real-life analog: salt water/brine. Flows like water but with salt content that changes freezing/evaporation and reactions.";
            case "bubble_water" -> "Real-life analog: carbonated water. Water carrying dissolved CO2; releases the gas as bubbles when warmed or depressurised.";
            case "heavy_water","deuterium","tritium" -> "Real-life analog: heavy water / hydrogen isotopes. Chemically water-like but heavier; used in nuclear, fusion and cryogenic reactions.";
            case "ozone" -> "Real-life analog: ozone. Reactive oxygen allotrope; decays into ordinary oxygen and oxidises many materials (also an irritant to breathe).";
            case "anti_air" -> "Powdercraft anomaly: anti-air. A gas-like filler that cancels ordinary air movement in its cell.";
            case "vine" -> "Real-life analog: vine/plant tendril. Flexible organic growth that can attach/spread and burns when heated.";
            case "plant","seed","leaf","leaf_birch","leaf_spruce","seed_birch","seed_spruce","mushroom","mushroom_cap","mycelium" -> "Real-life analog: plant/fungal matter. Soft organic material that can grow/spread in some cases, burns, and reacts to water/heat.";
            case "wax" -> "Real-life analog: wax. Soft solid at room temperature, melts into a thick liquid when heated, and can burn slowly as fuel.";
            case "mwax" -> "Real-life analog: melted wax. Thick warm liquid wax that flows slowly and can solidify again when cooled.";
            case "goo_slime","gel" -> "Real-life analog: slime/gel. Soft, squishy, deformable material that flows slowly and sticks together more than water.";
            case "rubber" -> "Real-life analog: rubber. Soft elastic solid that bends/compresses and resists brittle fracture.";
            case "mud" -> "Real-life analog: mud/wet soil. Soft, deformable mixture of water and fine solids; flows sluggishly and can dry or harden.";
            case "clay","clay_dust" -> "Real-life analog: clay. Soft when loose/wet, packable, and can harden/fire into ceramic/brick at high heat.";
            case "concrete","cement" -> "Real-life analog: cement/concrete. Starts workable but becomes rigid and stone-like as it sets/cures.";
            case "honey" -> "Real-life analog: honey. Thick viscous liquid; soft-flowing and slow to pour.";
            case "milk" -> "Real-life analog: milk. Water-like liquid food that flows easily and mixes/cools.";
            case "blood" -> "Real-life analog: blood. Viscous biological liquid that splashes/flows and can stain or soak materials.";
            case "coal" -> "Real-life analog: coal. Brittle carbon-rich solid fuel; burns when ignited and leaves ash/smoke.";
            case "charcoal" -> "Real-life analog: charcoal. Porous brittle fuel that ignites easier than coal and burns hot.";
            case "diamond" -> "Real-life analog: diamond. Extremely hard rigid crystal; very resistant to deformation (game-sim limits apply).";
            case "obsidian" -> "Real-life analog: obsidian/volcanic glass. Hard, rigid, brittle solid formed by rapid cooling of lava.";
            case "salt" -> "Real-life analog: salt crystals. Brittle granular solid that dissolves in water and affects freezing/melting behavior.";
            case "sugar" -> "Real-life analog: sugar crystals. Brittle granular solid that dissolves in water and can caramelize/burn with heat.";
            case "soap" -> "Real-life analog: soap. Soft solid that can dissolve/mix with water and helps break up oils in reactions.";
            case "foam" -> "Real-life analog: foam. Very light, soft, compressible material full of gas pockets.";
            case "feather" -> "Real-life analog: feather/down. Extremely light, soft, flexible material that drifts easily in air.";
            case "paper" -> "Real-life analog: paper. Thin fibrous solid; light, flexible, and very flammable.";
            case "cloth","cotton" -> "Real-life analog: cloth/fiber. Soft flexible material that can absorb some liquids and burns easily.";
            case "web" -> "Real-life analog: spider silk/web. Thin, flexible, sticky/tensile fibers that trap or slow movement.";
            case "dry_ice" -> "Real-life analog: dry ice (solid CO2). Cold rigid solid that sublimates into CO2 gas instead of melting into a normal liquid.";
            case "co2" -> "Real-life analog: carbon dioxide gas. Heavy-ish invisible gas; can come from dry ice sublimation and can deposit as dry ice in extreme cold.";
            case "glow" -> "Powdercraft glowing material. Emits soft light; behaves as a luminous fluid/material rather than a full bright block source.";
            case "glowstone" -> "Glowing mineral dust. Emits warm light and can act as a luminous heat-adjacent material in reactions.";
            case "ferrofluid" -> "Real-life analog: ferrofluid (magnetic nanoparticles in carrier oil). Dark liquid that flows like oil but is pulled toward magnetic/electromagnetic sources and can form spikes/clumps in fields.";
            case "fish" -> "Powdercraft creature voxel: fish. Swims through water, flops on land, and dries out if stranded too long.";
            case "worm" -> "Powdercraft creature (voxel). A burrowing worm-like mover that tunnels through soft material, pushing loose dirt and powder aside as it goes.";
            case "worm_body" -> "Powdercraft creature segment. Follows the worm head through tunnels; soft-bodied segment that breaks apart when the chain is damaged.";
            case "worm_tail" -> "Powdercraft creature segment. Tail end of the worm chain; soft-bodied and fragile when separated.";
            case "ant" -> "Powdercraft creature (voxel). Small insect-like mover that walks/climbs over surfaces and moves loose material around.";
            case "ant_body" -> "Powdercraft creature segment. Middle body segment of the ant; follows the head and keeps the creature connected.";
            case "ant_tail" -> "Powdercraft creature segment. Rear segment of the ant; soft-bodied and vulnerable when disconnected.";
            case "tron" -> "Powdercraft element: tiny light cars. They race in straight lines, leave glowing light trails/walls behind them, turn when blocked, and crash when boxed in.";
            case "bhol" -> "Powdercraft anomaly: black hole. Pulls matter inward strongly and consumes what reaches it (stronger/more destructive than gravity).";
            case "whol" -> "Powdercraft anomaly: white hole. Pushes matter/pressure outward and ejects material instead of pulling it in.";
            case "graviton" -> "Powdercraft anomaly: mobile graviton particle. Moves around while attracting nearby matter; a drifting gravity source.";
            case "gravity_bomb" -> "Powdercraft anomaly device. Sticks/arms, then releases a strong directional gravity/push effect.";
            case "sing" -> "Powdercraft anomaly: singularity-like core. Extremely dense/gravity-dominant object used for collapse/attraction effects.";
            default -> null;
        };
        if (direct != null) return direct;

        // Keyword fallbacks for the many variants not listed explicitly.
        if (name.contains("fire") || name.contains("flame") || name.contains("ember") || name.contains("torch")) {
            return "Real-life analog: fire/embers. Hot reactive element that radiates heat, ignites flammable materials, and fades as fuel/oxygen/heat run out.";
        }
        if (name.contains("lava") || name.contains("molten") || name.contains("magma")) {
            return "Real-life analog: molten rock/metal. Very hot liquid that flows, transfers intense heat, and solidifies when cooled.";
        }
        if (name.contains("water") || name.contains("ice") || name.contains("snow") || name.contains("rime") || name.contains("steam")) {
            return "Real-life analog: water phase state (liquid/ice/vapor). Changes phase with temperature/pressure and exchanges heat with surroundings.";
        }
        if (name.contains("gas") || name.contains("smoke") || name.equals("air") || name.contains("fog")) {
            return "Real-life analog: gas/aerosol. No fixed shape; expands, drifts, and responds to pressure and temperature.";
        }
        if (name.contains("acid") || name.contains("caustic")) {
            return "Real-life analog: corrosive chemical. Soft-flowing fluid that damages/reacts with vulnerable materials.";
        }
        if (name.contains("oil") || name.contains("fuel") || name.contains("diesel") || name.contains("napalm")) {
            return "Real-life analog: fuel/oil. Viscous flammable liquid that can ignite, spread fire, and generate smoke/heat.";
        }
        if (name.contains("bomb") || name.contains("tnt") || name.contains("explosive") || name.contains("nitro") || name.contains("dynam")) {
            return "Real-life analog: explosive. Solid or liquid energetic material that can release energy suddenly when triggered.";
        }
        if (name.contains("uranium") || name.contains("pluton") || name.contains("rad") || name.contains("thorium") || name.contains("polonium")) {
            return "Real-life analog: radioactive substance. Dense material with radiation/decay effects and heat/energy reactions in sim.";
        }
        if (name.contains("metal") || name.contains("iron") || name.contains("steel") || name.contains("copper") || name.contains("gold") || name.contains("tin") || name.contains("tungsten")) {
            return "Real-life analog: metal. Rigid, dense, heat-conductive solid that can melt at high temperature.";
        }
        if (name.contains("glass")) {
            return "Real-life analog: glass. Hard, rigid, brittle solid that can soften/melt at very high temperatures.";
        }
        if (name.contains("wood") || name.contains("leaf") || name.contains("plant") || name.contains("seed") || name.contains("vine")) {
            return "Real-life analog: organic matter. Soft-to-fibrous solid, often flammable, and responsive to heat/water.";
        }
        if (name.contains("portal") || name.contains("warp")) {
            return "Powdercraft anomaly: teleport/warp field. Moves matter between points or alters normal movement rules.";
        }
        if (name.contains("gravity") || name.contains("black_hole") || name.contains("sing")) {
            return "Powdercraft anomaly: gravity source. Creates attraction/repulsion-like motion effects that pull or fling nearby matter.";
        }
        if (name.contains("wire") || name.contains("elec") || name.contains("volt") || name.contains("spark")) {
            return "Real-life analog: electrical component/discharge. Conducts or releases energy that can trigger heat and reactions.";
        }
        if (name.contains("dust") || name.contains("powder") || name.contains("sand") || name.contains("ash")) {
            return "Real-life analog: granular powder. Soft pile of loose particles that can flow, settle, and scatter.";
        }
        if (name.contains("slime") || name.contains("gel") || name.contains("goo")) {
            return "Real-life analog: soft gel/slime. Deformable, squishy material that flows slowly and sticks.";
        }
        // Kind-based fallback so no element is left vague.
        return switch (Voxels.kind(id)) {
            case POWDER -> "Granular material (real-life analog: powder/sand/soil). Soft pile of loose particles that settles, pours, and shifts under pressure.";
            case LIQUID -> "Liquid material (real-life analog: fluid). No fixed shape; flows, pools, and transmits pressure.";
            case GAS -> "Gas/energy-like material (real-life analog: gas/vapor). Diffuse, expands or rises, and spreads through open space.";
            case STATIC -> "Solid/static material (real-life analog: rigid solid/object). Holds shape in place unless changed by reactions or heat.";
            case AIR -> "Empty space. No material behavior.";
        };
    }

    private static String bodyType(String name, int id) {
        String lower = name;
        if (lower.contains("slime") || lower.contains("goo") || lower.contains("gel") || lower.contains("mud") || lower.contains("sponge") || lower.contains("wax") || lower.contains("foam") || lower.contains("blood") || lower.contains("honey")) {
            return "Soft/deformable body. Squishes or flows under force rather than holding a rigid shape.";
        }
        if (lower.contains("rubber") || lower.contains("vine") || lower.contains("leaf") || lower.contains("cloth") || lower.contains("paper") || lower.contains("web")) {
            return "Soft/flexible solid. Bends easily and deforms without shattering like stone.";
        }
        if (lower.contains("sand") || lower.contains("dust") || lower.contains("powder") || lower.contains("ash") || lower.contains("snow") || lower.contains("dirt")) {
            return "Granular/soft body. Made of loose particles that can pile, pour, and collapse.";
        }
        if (lower.contains("worm") || lower.contains("ant")) {
            return "Soft-bodied creature. Flexible segments that move and can be broken apart.";
        }
        return switch (Voxels.kind(id)) {
            case STATIC -> "Rigid solid body. Holds its shape; resists flow (can still melt/break/react under extreme conditions).";
            case POWDER -> "Granular body. Loose particles with no fixed shape; piles and shifts.";
            case LIQUID -> "Fluid body. No fixed shape; conforms to space and flows under gravity/pressure.";
            case GAS -> "Diffuse body. No fixed shape or volume; expands and drifts freely.";
            case AIR -> "No body.";
        };
    }

    private static String describeItem(net.minecraft.world.item.ItemStack stack) {
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        String path = key == null ? "" : key.getPath();
        return switch (path) {
            case "gravity_anti_well" -> "Anti-Gravity Well. Creates a field that counteracts gravity pull inside its area, letting you suspend or stabilize voxel builds. Use it to keep floating structures/particles from collapsing inward.";
            case "gravity_anti_well_floor" -> "Anti-Gravity Well floor component. Supports/forms the anti-gravity well structure.";
            case "explosion_chamber" -> "Explosion Chamber. Contains volatile voxel reactions/explosions so you can test dangerous mixes safely.";
            case "heat_chamber" -> "Heat Chamber. Enclosed chamber for heating/cooking/reacting voxels in a controlled space.";
            case "heater" -> "Heater machine. Adds heat to nearby voxels, causing melting, ignition, boiling, or other heat-driven reactions.";
            case "cooler" -> "Cooler machine. Removes heat from nearby voxels, causing freezing, condensation, or stabilizing hot reactions.";
            case "containment_casing" -> "Containment Casing. Structural block for containment builds; rigid and used to enclose reactors/chambers.";
            case "containment_glass" -> "Containment Glass. Transparent containment block for viewing reactions while keeping them enclosed.";
            case "clone" -> "Clone machine/block. Copies voxel/material patterns for duplication setups.";
            case "tiny_world" -> "Tiny World. A miniature contained simulation space for building and testing voxel contraptions.";
            case "argon" -> "Argon (Z=18). Noble gas used as a shielding gas; in this sim it reverses rust back into iron.";
            case "helium" -> "Helium (Z=2). The lightest noble gas: it rises and lifts the voxel above it.";
            case "neon" -> "Neon (Z=10). Noble gas; glows like a discharge tube. Enough nearby electricity makes it strike and keep a fixed colour.";
            case "xenon" -> "Xenon (Z=54). Dense noble gas; glows cool blue-white and emits bright lamp light.";
            case "voxel_bowl" -> "Voxel Bowl. Holds mixed voxels as a serving/container. Can be filled from voxel sources and used for consumption/transport.";
            case "voxel_bottle" -> "Voxel Bottle. Holds a measured amount of one voxel type for drinking/throwing/transport.";
            case "powder_wand" -> "Atomizer tool. Sprays, erases, and places voxel materials.";
            case "vacuum" -> "Vacuum tool. Pulls loose voxels toward you from a forward cone and stores them in its 54-slot inventory. Sneak+use opens the inventory, right-click toggles suction. Ideal for cleaning spills and collecting elements.";
            case "voxel_gun" -> "Voxel Gun. Select ammo with a voxel item in offhand (or sneak-use), absorb stone for energy (1 stone = 100 energy, max 5000), then shoot. Costs 100 energy and 2 voxel ammo per shot. Fires a very fast projectile: on entity hit it deals voxel-based damage and applies that voxel's effect; on miss it places 1 voxel where it lands and that voxel expires quickly (5s max).";
            default -> {
                int vid = Voxels.idByName(path);
                int fam = Voxels.family(vid);
                if (fam != 0) {
                    yield periodicDescription(Voxels.name(vid), fam, Voxels.atomicNumber(vid));
                }
                yield switch (path) {
                    case "speed_gel" -> "Speed Gel (green). Very slippery movement gel. Standing/moving on it ramps your speed up exponentially the longer you stay on it.";
                    case "bounce_gel" -> "Bounce Gel (bright red). Launches you upward/outward as soon as you touch it; launch power scales with your speed.";
                    default -> "Powdercraft item/block. Hold/use it in-world; if it places or stores voxels, its behavior depends on the voxel material.";
                };
            }
        };
    }

    /** Real-life one-liner for a periodic-table element, used by the inspect screen. */
    private static String periodicDescription(String name, int family, int z) {
        String shown = name.isEmpty() ? "Element" : Character.toUpperCase(name.charAt(0)) + name.substring(1);
        String fam = switch (family) {
            case 1 -> "Alkali metal: soft and violently reactive with water; it must be stored under oil.";
            case 2 -> "Alkaline-earth metal: reacts with water and acids, giving hydrogen.";
            case 3 -> "Transition metal: hard, conductive, and dissolves in strong acid.";
            case 4 -> "Post-transition metal: softer metal that reacts with acids and halogens.";
            case 5 -> "Metalloid: brittle, semiconductor-like element.";
            case 6 -> "Nonmetal: brittle and insulating; reactivity varies with heat.";
            case 7 -> "Halogen: corrosive and reactive; forms salts with metals.";
            case 8 -> "Noble gas: chemically inert under normal conditions.";
            case 9 -> "Lanthanide: reactive rare-earth metal that tarnishes in air.";
            case 10 -> "Actinide: radioactive heavy metal.";
            default -> "Periodic-table element.";
        };
        return String.format("%s (Z=%d). %s", shown, z, fam);
    }

    private static String attraction(String name, int id) {
        if (name.equals("gravity")) return "N-body-like attraction (pull). Pulls nearby voxels toward the source; force depends on distance/mass settings in sim.";
        if (name.equals("graviton")) return "Mobile N-body-like attraction (pull). A moving gravity source that drags nearby matter toward itself.";
        if (name.equals("gravity_bomb")) return "Directional gravity burst (push). Arms then pushes matter away strongly instead of pulling.";
        if (name.equals("bhol")) return "Strong attraction + consumption. Pulls matter inward more aggressively and deletes matter at the core.";
        if (name.equals("whol")) return "Repulsion/outflow. Pushes matter and pressure outward; opposite behavior to a black hole.";
        if (name.equals("sing")) return "Singularity attraction. Dense core with strong inward pull/collapse behavior.";
        if (name.equals("antimatter")) return "Anomalous interaction. Uses gravity-like/chaotic attraction-reaction behavior (game rule), not normal matter attraction.";
        if (name.contains("magnet") || name.equals("iron") || name.equals("steel")) return "No gravity-field attraction, but ferromagnetic in real life (can be attracted by magnets). In this sim it mainly responds to heat/physics normally.";
        if (Voxels.isMagnetic(id)) return "Magnetically responsive (real-life ferromagnetic/ferrofluid behavior). Can be pulled toward magnetic/electromagnetic sources (electrons/sparks/redstone/battery/lightning-like energy).";
        if (Voxels.isEnergy(id)) return "No N-body attraction. Moves/reacts as energy/field-like voxel.";
        return "No special N-body attraction. Follows normal voxel movement (gravity, pressure, flow, diffusion).";
    }

    private static String phaseChanges(String name, int id) {
        return switch (name) {
            case "water_element" -> "Freezes to ice around 0C; boils to steam around 100C+ (with heat/pressure influence).";
            case "ice","rime","snow" -> "Melts to water when warmed above freezing.";
            case "steam" -> "Condenses to water when cooled / under suitable conditions.";
            case "lava_element" -> "Cools/solidifies into stone-like material; stays molten when hot.";
            case "stone","rock","basalt","granite" -> "Solid at normal temps; can melt into lava at extreme heat.";
            case "iron" -> "Solid metal; melts around very high heat (sim: molten iron) and can solidify when cooled.";
            case "gold" -> "Solid metal; melts at high heat (lower than iron in real life) and solidifies when cooled.";
            case "copper" -> "Solid metal; melts at high heat and solidifies when cooled.";
            case "glass" -> "Rigid solid; softens/melts at very high heat (silica-glass behavior).";
            case "sand_element" -> "Granular solid; can fuse/melt into glass at very high heat.";
            case "wax" -> "Soft solid; melts into molten wax when heated; can re-solidify when cooled.";
            case "mwax" -> "Liquid wax phase; cools and solidifies back into wax.";
            case "oil","diesel" -> "Liquid fuel; can vaporize/burn at high heat (combustion reaction).";
            case "mercury" -> "Liquid metal at room temp; can freeze/solidify in extreme cold (if simulated) and boil at high heat.";
            case "nitrogen" -> "Gas at room temp; condenses to liquid nitrogen when very cold.";
            case "ln2" -> "Very cold liquid; boils/evaporates as it warms (coolant behavior).";
            case "oxygen" -> "Gas at room temp; can condense to liquid oxygen in extreme cold.";
            case "liquid_oxygen" -> "Cold liquid; evaporates/boils into oxygen gas when warmed.";
            case "co2" -> "Gas; can deposit as dry ice in extreme cold (and dry ice sublimates back).";
            case "dry_ice" -> "Solid CO2; sublimates directly into CO2 gas as it warms.";
            default -> {
                Voxels.K k = Voxels.kind(id);
                if (Voxels.molten(id)) yield "Molten/liquid phase. Can solidify when cooled enough.";
                yield switch (k) {
                    case LIQUID -> "Liquid phase. May evaporate/boil when heated or freeze/solidify when cooled (depends on material).";
                    case GAS -> "Gas phase. May condense to liquid/solid when cooled or compressed (depends on material).";
                    case POWDER -> "Solid granular phase. May melt/fuse when heated or dissolve/react in some cases.";
                    case STATIC -> "Solid phase. May melt, burn, or break down when heated/reacted (depends on material).";
                    case AIR -> "No phase changes.";
                };
            }
        };
    }

    private List<String> wrap(String text, int width) {
        List<String> out = new ArrayList<>();
        String[] words = text.split(" ");
        StringBuilder line = new StringBuilder();
        for (String w : words) {
            String test = line.length() == 0 ? w : line + " " + w;
            if (this.font.width(test) > width && line.length() > 0) {
                out.add(line.toString());
                line = new StringBuilder(w);
            } else {
                line = new StringBuilder(test);
            }
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }
}
