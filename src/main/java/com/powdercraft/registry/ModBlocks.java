package com.powdercraft.registry;

import com.powdercraft.PowderCraft;
import com.powdercraft.block.ExplosionChamberBlock;
import com.powdercraft.block.GravityAntiWellBlock;
import com.powdercraft.block.GravityAntiWellFloorBlock;
import com.powdercraft.block.DustBlock;
import com.powdercraft.block.Elements;
import com.powdercraft.block.OsmiumBlock;
import com.powdercraft.block.OsmiumPortalBlock;
import com.powdercraft.block.ParticleBlock;
import com.powdercraft.block.EnergyBlock;
import com.powdercraft.block.FuseBlock;
import com.powdercraft.block.HeatChamberBlock;
import com.powdercraft.block.Solids;
import com.powdercraft.block.VibraniumBlock;
import com.powdercraft.block.Voxels;
import com.powdercraft.item.VoxelPlaceBlockItem;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import java.util.function.Supplier;

public final class ModBlocks {
    public static final DeferredRegister<Block> BLOCKS =
            DeferredRegister.create(ForgeRegistries.BLOCKS, PowderCraft.MODID);

    /* ---- POWDERS ---- */
    public static final RegistryObject<Block> SALT = reg("salt",
            () -> new Elements.Salt(powder(MapColor.SNOW, 0.2F)));
    public static final RegistryObject<Block> GUNPOWDER = reg("gunpowder",
            () -> new Elements.Gunpowder(powder(MapColor.COLOR_GRAY, 0.2F)));
    public static final RegistryObject<Block> THERMITE = reg("thermite",
            () -> new Elements.Thermite(powder(MapColor.COLOR_ORANGE, 0.3F)));
    public static final RegistryObject<Block> COAL_DUST = reg("coal_dust",
            () -> new Elements.CoalDust(powder(MapColor.COLOR_BLACK, 0.2F)));
    public static final RegistryObject<Block> SAND_ELEMENT = reg("sand_element",
            () -> new Elements.Sand(powder(MapColor.SAND, 0.5F)));
    public static final RegistryObject<Block> NITROGLYCERIN = reg("nitroglycerin",
            () -> new Elements.Nitroglycerin(powder(MapColor.COLOR_LIGHT_BLUE, 0.1F)));

    public static final RegistryObject<Block> WAX = reg("wax",
            () -> new Elements.Wax(powder(MapColor.TERRACOTTA_YELLOW, 0.2F)));
    public static final RegistryObject<Block> WOOD = reg("wood",
            () -> new Elements.Wood(powder(MapColor.WOOD, 0.3F)));

    public static final RegistryObject<Block> GRAVITY = reg("gravity",
            () -> new Elements.Gravity(powder(MapColor.COLOR_LIGHT_BLUE, 0.2F)));

    /* ---- EXPLOSIVES ---- */
    public static final RegistryObject<Block> C4 = reg("c4",
            () -> new Elements.C4(solid(MapColor.COLOR_GREEN, 1.0F)));
    public static final RegistryObject<Block> BOMB = reg("bomb",
            () -> new Elements.Bomb(powder(MapColor.COLOR_RED, 0.5F)));
    public static final RegistryObject<Block> NAPALM = reg("napalm",
            () -> new Elements.Napalm(fluid(MapColor.COLOR_ORANGE)));
    public static final RegistryObject<Block> FIREWORKS_POWDER = reg("fireworks_powder",
            () -> new Elements.FireworksPowder(powder(MapColor.COLOR_MAGENTA, 0.2F)));
    public static final RegistryObject<Block> FUSE = reg("fuse",
            () -> new FuseBlock(solid(MapColor.TERRACOTTA_ORANGE, 0.5F), 20, false));

    /* ---- LIQUIDS ---- */
    public static final RegistryObject<Block> OIL = reg("oil",
            () -> new Elements.Oil(fluid(MapColor.COLOR_BLACK)));
    public static final RegistryObject<Block> ACID = reg("acid",
            () -> new Elements.Acid(fluid(MapColor.COLOR_LIGHT_GREEN)));
    public static final RegistryObject<Block> MERCURY = reg("mercury",
            () -> new Elements.Mercury(fluid(MapColor.COLOR_LIGHT_GRAY)));
    public static final RegistryObject<Block> LAVA_ELEMENT = reg("lava_element",
            () -> new Elements.LavaElement(fluid(MapColor.FIRE).lightLevel(s -> 15)));

    public static final RegistryObject<Block> GEL = reg("gel",
            () -> new Elements.Gel(fluid(MapColor.COLOR_PINK)));

    public static final RegistryObject<Block> SPEED_GEL = reg("speed_gel",
            () -> new Elements.SpeedGel(fluid(MapColor.COLOR_LIGHT_GREEN)));

    public static final RegistryObject<Block> BOUNCE_GEL = reg("bounce_gel",
            () -> new Elements.BounceGel(fluid(MapColor.COLOR_RED)));

    // Periodic-table additions: generic particle forms; their chemistry lives in VoxelSim and their
    // identities come from the registry name (ParticleBlock resolves the voxel id from it).
    public static final RegistryObject<Block> MAGNESIUM = reg("magnesium",
            () -> new ParticleBlock(powder(MapColor.COLOR_LIGHT_GRAY, 0.2F), ParticleBlock.Kind.POWDER, 2100));
    public static final RegistryObject<Block> BORON = reg("boron",
            () -> new ParticleBlock(powder(MapColor.COLOR_BROWN, 0.2F), ParticleBlock.Kind.POWDER, 2100));
    public static final RegistryObject<Block> PHOSPHORUS = reg("phosphorus",
            () -> new ParticleBlock(powder(MapColor.SAND, 0.2F), ParticleBlock.Kind.POWDER, 2100));
    public static final RegistryObject<Block> SULFUR = reg("sulfur",
            () -> new ParticleBlock(powder(MapColor.COLOR_YELLOW, 0.2F), ParticleBlock.Kind.POWDER, 2100));
    public static final RegistryObject<Block> CHLORINE = reg("chlorine",
            () -> new ParticleBlock(gas(MapColor.COLOR_LIGHT_GREEN), ParticleBlock.Kind.GAS, 400));
    public static final RegistryObject<Block> POTASSIUM = reg("potassium",
            () -> new ParticleBlock(powder(MapColor.COLOR_LIGHT_GRAY, 0.2F), ParticleBlock.Kind.POWDER, 2100));
    public static final RegistryObject<Block> CALCIUM = reg("calcium",
            () -> new ParticleBlock(powder(MapColor.COLOR_LIGHT_GRAY, 0.2F), ParticleBlock.Kind.POWDER, 2100));
    public static final RegistryObject<Block> ZINC = reg("zinc",
            () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_GRAY, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> SILVER = reg("silver",
            () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_GRAY, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> LEAD = reg("lead",
            () -> new ParticleBlock(solid(MapColor.COLOR_GRAY, 2.0F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> IODINE = reg("iodine",
            () -> new ParticleBlock(solid(MapColor.COLOR_PURPLE, 1.0F), ParticleBlock.Kind.STATIC, 0));

    public static final RegistryObject<Block> WATER_ELEMENT = reg("water_element",
            () -> new ParticleBlock(fluid(MapColor.WATER), ParticleBlock.Kind.LIQUID, 1000));

    /* ---- GASES ---- */
    public static final RegistryObject<Block> FLAME = reg("flame",
            () -> new Elements.Flame(gas(MapColor.FIRE).lightLevel(s -> 15)));
    public static final RegistryObject<Block> STEAM = reg("steam",
            () -> new Elements.Steam(gas(MapColor.SNOW)));
    public static final RegistryObject<Block> SMOKE = reg("smoke",
            () -> new Elements.Smoke(gas(MapColor.COLOR_GRAY)));
    public static final RegistryObject<Block> POISON_GAS = reg("poison_gas",
            () -> new Elements.PoisonGas(gas(MapColor.COLOR_GREEN)));
    public static final RegistryObject<Block> SHRINK = reg("shrink",
            () -> new Elements.Shrink(gas(MapColor.COLOR_PURPLE)));

    /* ---- 1.1.0 chemistry expansion: tiny grain blocks, not full machine blocks. ---- */
    public static final RegistryObject<Block> LITHIUM = reg("lithium",
            () -> new ParticleBlock(powder(MapColor.COLOR_YELLOW, 0.2F), ParticleBlock.Kind.POWDER, 534));
    public static final RegistryObject<Block> RUBIDIUM = reg("rubidium",
            () -> new ParticleBlock(powder(MapColor.COLOR_ORANGE, 0.2F), ParticleBlock.Kind.POWDER, 1532));
    public static final RegistryObject<Block> SODIUM = reg("sodium",
            () -> new ParticleBlock(powder(MapColor.COLOR_LIGHT_GREEN, 0.2F), ParticleBlock.Kind.POWDER, 968));
    public static final RegistryObject<Block> CARBON = reg("carbon",
            () -> new ParticleBlock(powder(MapColor.COLOR_BLACK, 0.2F), ParticleBlock.Kind.POWDER, 2267));
    public static final RegistryObject<Block> HEAVY_WATER = reg("heavy_water",
            () -> new ParticleBlock(fluid(MapColor.COLOR_BLUE), ParticleBlock.Kind.LIQUID, 1105));
    public static final RegistryObject<Block> LIQUID_OXYGEN = reg("liquid_oxygen",
            () -> new ParticleBlock(fluid(MapColor.COLOR_LIGHT_BLUE), ParticleBlock.Kind.LIQUID, 1141));
    public static final RegistryObject<Block> OZONE = reg("ozone",
            () -> new ParticleBlock(energy(MapColor.COLOR_PURPLE), ParticleBlock.Kind.GAS, 2));
    public static final RegistryObject<Block> SPONGE = reg("sponge",
            () -> new ParticleBlock(solid(MapColor.COLOR_YELLOW, 0.3F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> SOAP = reg("soap",
            () -> new ParticleBlock(powder(MapColor.SNOW, 0.2F), ParticleBlock.Kind.POWDER, 800));
    public static final RegistryObject<Block> VIRUS = reg("virus",
            () -> new ParticleBlock(powder(MapColor.COLOR_GREEN, 0.1F), ParticleBlock.Kind.POWDER, 1100));
    public static final RegistryObject<Block> BROKEN_ELECTRONIC = reg("broken_electronic",
            () -> new ParticleBlock(powder(MapColor.COLOR_GRAY, 0.3F), ParticleBlock.Kind.POWDER, 2500));
    public static final RegistryObject<Block> GRAVITON = reg("graviton",
            () -> new ParticleBlock(energy(MapColor.COLOR_PURPLE), ParticleBlock.Kind.GAS, 1));
    /** Electrical spark gas: same low-collision energy profile as GRAVITON, with a yellow map colour. */
    public static final RegistryObject<Block> SPARK = reg("spark",
            () -> new ParticleBlock(energy(MapColor.GOLD), ParticleBlock.Kind.GAS, 1));
    public static final RegistryObject<Block> GRAVITY_BOMB = reg("gravity_bomb",
            () -> new ParticleBlock(solid(MapColor.COLOR_PURPLE, 1.0F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> EXOTIC_GRAY = reg("exotic_gray",
            () -> new ParticleBlock(powder(MapColor.COLOR_GRAY, 0.3F), ParticleBlock.Kind.POWDER, 3000));
    public static final RegistryObject<Block> GLUCOSE = reg("glucose",
            () -> new ParticleBlock(powder(MapColor.COLOR_YELLOW, 0.2F), ParticleBlock.Kind.POWDER, 1540));
    public static final RegistryObject<Block> ALUMINUM = reg("aluminum",
            () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_GRAY, 2.5F), ParticleBlock.Kind.STATIC, 2700));
    public static final RegistryObject<Block> ALUMINA = reg("alumina",
            () -> new ParticleBlock(powder(MapColor.SNOW, 0.4F), ParticleBlock.Kind.POWDER, 3970));
    public static final RegistryObject<Block> PORTAL_ORANGE = reg("portal_orange",
            () -> new ParticleBlock(powder(MapColor.COLOR_ORANGE, 0.3F), ParticleBlock.Kind.POWDER, 1200));
    public static final RegistryObject<Block> PORTAL_BLUE = reg("portal_blue",
            () -> new ParticleBlock(powder(MapColor.COLOR_BLUE, 0.3F), ParticleBlock.Kind.POWDER, 1200));

    /* ---- WALLS (line-placed barriers) ---- */
    public static final RegistryObject<Block> WALL_SOLID = reg("wall_solid",
            () -> new ParticleBlock(solid(MapColor.COLOR_GRAY, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> WALL_SMOKE = reg("wall_smoke",
            () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_GRAY, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> WALL_LIQUID = reg("wall_liquid",
            () -> new ParticleBlock(solid(MapColor.COLOR_BLUE, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> WALL_HEAT = reg("wall_heat",
            () -> new ParticleBlock(solid(MapColor.COLOR_RED, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> WALL_ENERGY = reg("wall_energy",
            () -> new ParticleBlock(solid(MapColor.COLOR_YELLOW, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> WALL_VOID = reg("wall_void",
            () -> new ParticleBlock(solid(MapColor.COLOR_BLACK, 1.5F), ParticleBlock.Kind.STATIC, 0));
    // Solid-bit walls (Chisel-&-Bits-like): place in lines, fully solid/immovable.
    public static final RegistryObject<Block> WALL_STONE = reg("wall_stone",
            () -> new ParticleBlock(solid(MapColor.STONE, 1.8F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> WALL_GLASS = reg("wall_glass",
            () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_BLUE, 1.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> WALL_METAL = reg("wall_metal",
            () -> new ParticleBlock(solid(MapColor.METAL, 2.0F), ParticleBlock.Kind.STATIC, 0));

    // Powder Toy-inspired additions
    public static final RegistryObject<Block> EMBR = reg("embr", () -> new ParticleBlock(powder(MapColor.COLOR_ORANGE, 0.2F), ParticleBlock.Kind.POWDER, 0));
    public static final RegistryObject<Block> CFLM = reg("cflm", () -> new ParticleBlock(gas(MapColor.COLOR_LIGHT_BLUE), ParticleBlock.Kind.GAS, 0));
    public static final RegistryObject<Block> BGLA = reg("bgla", () -> new ParticleBlock(powder(MapColor.COLOR_LIGHT_GRAY, 0.4F), ParticleBlock.Kind.POWDER, 0));
    public static final RegistryObject<Block> CNCT = reg("cnct", () -> new ParticleBlock(powder(MapColor.COLOR_GRAY, 0.6F), ParticleBlock.Kind.POWDER, 0));
    public static final RegistryObject<Block> ROCK = reg("rock", () -> new ParticleBlock(solid(MapColor.COLOR_GRAY, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> PTNM = reg("ptnm", () -> new ParticleBlock(solid(MapColor.METAL, 2.0F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> TTAN = reg("ttan", () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_GRAY, 2.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> FRZZ = reg("frzz", () -> new ParticleBlock(powder(MapColor.COLOR_LIGHT_BLUE, 0.3F), ParticleBlock.Kind.POWDER, 0));
    public static final RegistryObject<Block> LN2 = reg("ln2", () -> new ParticleBlock(fluid(MapColor.COLOR_LIGHT_BLUE), ParticleBlock.Kind.LIQUID, 0));
    public static final RegistryObject<Block> C5 = reg("c5", () -> new ParticleBlock(powder(MapColor.COLOR_ORANGE, 0.4F), ParticleBlock.Kind.POWDER, 0));
    public static final RegistryObject<Block> DEST = reg("dest", () -> new ParticleBlock(solid(MapColor.COLOR_RED, 2.0F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> VENT = reg("vent", () -> new ParticleBlock(solid(MapColor.COLOR_GREEN, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> VACU = reg("vacu", () -> new ParticleBlock(solid(MapColor.COLOR_BLACK, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> LIGH = reg("ligh", () -> new ParticleBlock(gas(MapColor.COLOR_YELLOW), ParticleBlock.Kind.GAS, 15));
    public static final RegistryObject<Block> BIZR = reg("bizr", () -> new ParticleBlock(fluid(MapColor.COLOR_PURPLE), ParticleBlock.Kind.LIQUID, 0));
    public static final RegistryObject<Block> HEAC = reg("heac", () -> new ParticleBlock(solid(MapColor.COLOR_YELLOW, 1.8F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> SHLD = reg("shld", () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_BLUE, 2.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> FILT = reg("filt", () -> new ParticleBlock(solid(MapColor.COLOR_GRAY, 1.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> SING = reg("sing", () -> new ParticleBlock(solid(MapColor.COLOR_BLACK, 3.0F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> PIPE = reg("pipe", () -> new ParticleBlock(solid(MapColor.METAL, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> BTRY = reg("btry", () -> new ParticleBlock(solid(MapColor.COLOR_GREEN, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> PUMP = reg("pump", () -> new ParticleBlock(solid(MapColor.COLOR_GRAY, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> STOR = reg("stor", () -> new ParticleBlock(solid(MapColor.COLOR_BROWN, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> RPEL = reg("rpel", () -> new ParticleBlock(solid(MapColor.COLOR_GREEN, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> DLAY = reg("dlay", () -> new ParticleBlock(solid(MapColor.COLOR_GREEN, 1.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> DTEC = reg("dtec", () -> new ParticleBlock(solid(MapColor.COLOR_YELLOW, 1.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> TSNS = reg("tsns", () -> new ParticleBlock(solid(MapColor.COLOR_RED, 1.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> PSNS = reg("psns", () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_BLUE, 1.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> LSNS = reg("lsns", () -> new ParticleBlock(solid(MapColor.COLOR_MAGENTA, 1.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> ACEL = reg("acel", () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> DCEL = reg("dcel", () -> new ParticleBlock(solid(MapColor.COLOR_BLUE, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> FRME = reg("frme", () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_GRAY, 1.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> PSTN = reg("pstn", () -> new ParticleBlock(solid(MapColor.COLOR_BROWN, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> WHOL = reg("whol", () -> new ParticleBlock(solid(MapColor.SNOW, 3.0F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> BHOL = reg("bhol", () -> new ParticleBlock(solid(MapColor.COLOR_BLACK, 3.0F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> BCLN = reg("bcln", () -> new ParticleBlock(solid(MapColor.COLOR_GREEN, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> PCLN = reg("pcln", () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_GREEN, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> HSWC = reg("hswc", () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> FRAY = reg("fray", () -> new ParticleBlock(solid(MapColor.COLOR_YELLOW, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> ETRD = reg("etrd", () -> new ParticleBlock(solid(MapColor.METAL, 1.8F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> TRON = reg("tron", () -> new ParticleBlock(gas(MapColor.COLOR_CYAN), ParticleBlock.Kind.GAS, 10));
    public static final RegistryObject<Block> PPIP = reg("ppip", () -> new ParticleBlock(solid(MapColor.COLOR_GRAY, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> PVOD = reg("pvod", () -> new ParticleBlock(solid(MapColor.COLOR_BLACK, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> PBCN = reg("pbcn", () -> new ParticleBlock(solid(MapColor.COLOR_GREEN, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> VSNS = reg("vsns", () -> new ParticleBlock(solid(MapColor.COLOR_YELLOW, 1.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> LDTC = reg("ldtc", () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 1.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> INVS = reg("invs", () -> new ParticleBlock(solid(MapColor.SNOW, 1.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> DMG = reg("dmg", () -> new ParticleBlock(solid(MapColor.COLOR_RED, 2.0F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> FSEP = reg("fsep", () -> new ParticleBlock(powder(MapColor.COLOR_ORANGE, 0.3F), ParticleBlock.Kind.POWDER, 0));
    public static final RegistryObject<Block> FIRW = reg("firw", () -> new ParticleBlock(powder(MapColor.COLOR_YELLOW, 0.2F), ParticleBlock.Kind.POWDER, 0));
    public static final RegistryObject<Block> THDR = reg("thdr", () -> new ParticleBlock(gas(MapColor.COLOR_YELLOW), ParticleBlock.Kind.GAS, 15));
    public static final RegistryObject<Block> LRBD = reg("lrbd", () -> new ParticleBlock(fluid(MapColor.COLOR_RED), ParticleBlock.Kind.LIQUID, 0));
    public static final RegistryObject<Block> RBDM = reg("rbdm", () -> new ParticleBlock(powder(MapColor.COLOR_RED, 0.4F), ParticleBlock.Kind.POWDER, 0));
    public static final RegistryObject<Block> VRSG = reg("vrsg", () -> new ParticleBlock(gas(MapColor.COLOR_LIGHT_GRAY), ParticleBlock.Kind.GAS, 0));
    public static final RegistryObject<Block> RFGL = reg("rfgl", () -> new ParticleBlock(fluid(MapColor.COLOR_LIGHT_GREEN), ParticleBlock.Kind.LIQUID, 7));
    public static final RegistryObject<Block> MWAX = reg("mwax", () -> new ParticleBlock(fluid(MapColor.COLOR_YELLOW), ParticleBlock.Kind.LIQUID, 0));
    public static final RegistryObject<Block> VRSS = reg("vrss", () -> new ParticleBlock(solid(MapColor.TERRACOTTA_BROWN, 1.8F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> NICE = reg("nice", () -> new ParticleBlock(solid(MapColor.ICE, 1.2F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> DUSTY = reg("dusty", () -> new ParticleBlock(powder(MapColor.SAND, 0.2F), ParticleBlock.Kind.POWDER, 0));
    public static final RegistryObject<Block> GLOW_MOTE = reg("glow_mote", () -> new ParticleBlock(gas(MapColor.COLOR_YELLOW), ParticleBlock.Kind.GAS, 2));
    public static final RegistryObject<Block> FERROFLUID = reg("ferrofluid", () -> new ParticleBlock(fluid(MapColor.COLOR_BLACK), ParticleBlock.Kind.LIQUID, 0));
    public static final RegistryObject<Block> FISH = reg("fish", () -> new ParticleBlock(fluid(MapColor.WATER), ParticleBlock.Kind.LIQUID, 0));

    /* ---- SPEC ADDITIONS ---- */
    public static final RegistryObject<Block> BASE = reg("base",
            () -> new ParticleBlock(powder(MapColor.GRASS, 0.3F), ParticleBlock.Kind.POWDER, 1200));
    public static final RegistryObject<Block> RESIST = reg("resist",
            () -> new ParticleBlock(fluid(MapColor.COLOR_LIGHT_GREEN), ParticleBlock.Kind.LIQUID, 1400));
    public static final RegistryObject<Block> RESIST_SOLID = reg("resist_solid",
            () -> new ParticleBlock(solid(MapColor.COLOR_GREEN, 1.5F), ParticleBlock.Kind.STATIC, 1500));
    public static final RegistryObject<Block> BROKEN_COAL = reg("broken_coal",
            () -> new ParticleBlock(powder(MapColor.COLOR_BLACK, 0.3F), ParticleBlock.Kind.POWDER, 900));
    public static final RegistryObject<Block> POWDERED_QUARTZ = reg("powdered_quartz",
            () -> new ParticleBlock(powder(MapColor.QUARTZ, 0.3F), ParticleBlock.Kind.POWDER, 2200));
    public static final RegistryObject<Block> CLAY_DUST = reg("clay_dust",
            () -> new ParticleBlock(powder(MapColor.TERRACOTTA_LIGHT_GRAY, 0.3F), ParticleBlock.Kind.POWDER, 1600));
    public static final RegistryObject<Block> N_TYPE_SILICON = reg("n_type_silicon",
            () -> new ParticleBlock(solid(MapColor.COLOR_GRAY, 2.0F), ParticleBlock.Kind.STATIC, 2330));
    public static final RegistryObject<Block> P_TYPE_SILICON = reg("p_type_silicon",
            () -> new ParticleBlock(solid(MapColor.COLOR_GRAY, 2.0F), ParticleBlock.Kind.STATIC, 2330));
    public static final RegistryObject<Block> INSULATOR = reg("insulator",
            () -> new ParticleBlock(solid(MapColor.SAND, 1.5F), ParticleBlock.Kind.STATIC, 1800));
    public static final RegistryObject<Block> ANTI_AIR = reg("anti_air",
            () -> new ParticleBlock(energy(MapColor.COLOR_LIGHT_BLUE), ParticleBlock.Kind.GAS, 2));
    public static final RegistryObject<Block> ISOTOPE_Z = reg("isotope_z",
            () -> new ParticleBlock(fluid(MapColor.COLOR_LIGHT_GREEN), ParticleBlock.Kind.LIQUID, 19000));
    public static final RegistryObject<Block> ISOTOPE_ZS = reg("isotope_zs",
            () -> new ParticleBlock(solid(MapColor.COLOR_GREEN, 2.0F), ParticleBlock.Kind.STATIC, 19000));
    public static final RegistryObject<Block> SALTWATER = reg("saltwater",
            () -> new ParticleBlock(fluid(MapColor.WATER), ParticleBlock.Kind.LIQUID, 1100));
    public static final RegistryObject<Block> SILICON = reg("silicon",
            () -> new ParticleBlock(solid(MapColor.COLOR_GRAY, 2.0F), ParticleBlock.Kind.STATIC, 2330));
    public static final RegistryObject<Block> ANTIMATTER = reg("antimatter",
            () -> new ParticleBlock(energy(MapColor.COLOR_PURPLE), ParticleBlock.Kind.GAS, 1));

    /* ---- RADIOACTIVE (Powder Toy tab) ---- */
    public static final RegistryObject<Block> IRON = reg("iron",
            () -> new ParticleBlock(solid(MapColor.METAL, 5.0F), ParticleBlock.Kind.STATIC, 7874));
    public static final RegistryObject<Block> COPPER = reg("copper",
            () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 5.0F), ParticleBlock.Kind.STATIC, 8960));
    public static final RegistryObject<Block> GOLD = reg("gold",
            () -> new ParticleBlock(solid(MapColor.GOLD, 3.0F), ParticleBlock.Kind.STATIC, 19300));
    public static final RegistryObject<Block> TRUNK = reg("trunk",
            () -> new ParticleBlock(solid(MapColor.WOOD, 2.0F), ParticleBlock.Kind.STATIC, 600));
    public static final RegistryObject<Block> MOLTEN_IRON = reg("molten_iron",
            () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 0.0F).lightLevel(s -> 9), ParticleBlock.Kind.LIQUID, 7874));
    public static final RegistryObject<Block> MOLTEN_COPPER = reg("molten_copper",
            () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 0.0F).lightLevel(s -> 8), ParticleBlock.Kind.LIQUID, 8960));
    public static final RegistryObject<Block> MOLTEN_GOLD = reg("molten_gold",
            () -> new ParticleBlock(solid(MapColor.GOLD, 0.0F).lightLevel(s -> 10), ParticleBlock.Kind.LIQUID, 19300));
    public static final RegistryObject<Block> MOLTEN_TIN = reg("molten_tin",
            () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 0.0F).lightLevel(s -> 7), ParticleBlock.Kind.LIQUID, 6970));
    public static final RegistryObject<Block> MOLTEN_LEAD = reg("molten_lead",
            () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 0.0F).lightLevel(s -> 7), ParticleBlock.Kind.LIQUID, 10660));
    public static final RegistryObject<Block> MOLTEN_ZINC = reg("molten_zinc",
            () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 0.0F).lightLevel(s -> 7), ParticleBlock.Kind.LIQUID, 6570));
    public static final RegistryObject<Block> MOLTEN_SILVER = reg("molten_silver",
            () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 0.0F).lightLevel(s -> 8), ParticleBlock.Kind.LIQUID, 9320));
    public static final RegistryObject<Block> MOLTEN_SALT = reg("molten_salt",
            () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 0.0F).lightLevel(s -> 6), ParticleBlock.Kind.LIQUID, 1990));
    public static final RegistryObject<Block> SOLID_MERCURY = reg("solid_mercury",
            () -> new ParticleBlock(solid(MapColor.METAL, 3.0F), ParticleBlock.Kind.STATIC, 14190));
    public static final RegistryObject<Block> MERCURY_VAPOR = reg("mercury_vapor",
            () -> new ParticleBlock(energy(MapColor.COLOR_GRAY), ParticleBlock.Kind.GAS, 1));
    public static final RegistryObject<Block> COPPER_SULFATE = reg("copper_sulfate",
            () -> new ParticleBlock(fluid(MapColor.COLOR_BLUE), ParticleBlock.Kind.LIQUID, 1200));
    public static final RegistryObject<Block> SILVER_NITRATE = reg("silver_nitrate",
            () -> new ParticleBlock(fluid(MapColor.COLOR_LIGHT_GRAY), ParticleBlock.Kind.LIQUID, 1200));
    public static final RegistryObject<Block> IRON_SULFATE = reg("iron_sulfate",
            () -> new ParticleBlock(fluid(MapColor.COLOR_GREEN), ParticleBlock.Kind.LIQUID, 1200));
    public static final RegistryObject<Block> ZINC_SULFATE = reg("zinc_sulfate",
            () -> new ParticleBlock(fluid(MapColor.COLOR_LIGHT_GRAY), ParticleBlock.Kind.LIQUID, 1200));
    public static final RegistryObject<Block> SILVER_CHLORIDE = reg("silver_chloride",
            () -> new ParticleBlock(powder(MapColor.SNOW, 0.3F), ParticleBlock.Kind.POWDER, 5560));
    public static final RegistryObject<Block> COPPER_HYDROXIDE = reg("copper_hydroxide",
            () -> new ParticleBlock(powder(MapColor.COLOR_BLUE, 0.3F), ParticleBlock.Kind.POWDER, 2370));
    public static final RegistryObject<Block> MOLTEN_GALLIUM = reg("molten_gallium",
            () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_GRAY, 0.0F), ParticleBlock.Kind.LIQUID, 5900));
    public static final RegistryObject<Block> AMMONIA = reg("ammonia",
            () -> new ParticleBlock(energy(MapColor.COLOR_GRAY), ParticleBlock.Kind.GAS, 1));
    public static final RegistryObject<Block> AMMONIUM_HYDROXIDE = reg("ammonium_hydroxide",
            () -> new ParticleBlock(fluid(MapColor.COLOR_LIGHT_GRAY), ParticleBlock.Kind.LIQUID, 900));
    public static final RegistryObject<Block> LEAD_NITRATE = reg("lead_nitrate",
            () -> new ParticleBlock(fluid(MapColor.COLOR_LIGHT_GRAY), ParticleBlock.Kind.LIQUID, 1200));
    public static final RegistryObject<Block> ALUMINUM_SULFATE = reg("aluminum_sulfate",
            () -> new ParticleBlock(fluid(MapColor.COLOR_LIGHT_GRAY), ParticleBlock.Kind.LIQUID, 1200));
    public static final RegistryObject<Block> COBALT_NITRATE = reg("cobalt_nitrate",
            () -> new ParticleBlock(fluid(MapColor.COLOR_PINK), ParticleBlock.Kind.LIQUID, 1200));
    public static final RegistryObject<Block> NICKEL_SULFATE = reg("nickel_sulfate",
            () -> new ParticleBlock(fluid(MapColor.COLOR_GREEN), ParticleBlock.Kind.LIQUID, 1200));
    public static final RegistryObject<Block> FERRIC_SULFATE = reg("ferric_sulfate",
            () -> new ParticleBlock(fluid(MapColor.COLOR_ORANGE), ParticleBlock.Kind.LIQUID, 1200));
    public static final RegistryObject<Block> IRON_II_HYDROXIDE = reg("iron_ii_hydroxide",
            () -> new ParticleBlock(powder(MapColor.COLOR_GREEN, 0.3F), ParticleBlock.Kind.POWDER, 3400));
    public static final RegistryObject<Block> FERRIC_HYDROXIDE = reg("ferric_hydroxide",
            () -> new ParticleBlock(powder(MapColor.COLOR_BROWN, 0.3F), ParticleBlock.Kind.POWDER, 3900));
    public static final RegistryObject<Block> ALUMINUM_HYDROXIDE = reg("aluminum_hydroxide",
            () -> new ParticleBlock(powder(MapColor.SNOW, 0.3F), ParticleBlock.Kind.POWDER, 2420));
    public static final RegistryObject<Block> ZINC_HYDROXIDE = reg("zinc_hydroxide",
            () -> new ParticleBlock(powder(MapColor.SNOW, 0.3F), ParticleBlock.Kind.POWDER, 3050));
    public static final RegistryObject<Block> LEAD_HYDROXIDE = reg("lead_hydroxide",
            () -> new ParticleBlock(powder(MapColor.COLOR_LIGHT_GRAY, 0.3F), ParticleBlock.Kind.POWDER, 5500));
    public static final RegistryObject<Block> COBALT_HYDROXIDE = reg("cobalt_hydroxide",
            () -> new ParticleBlock(powder(MapColor.COLOR_PINK, 0.3F), ParticleBlock.Kind.POWDER, 3600));
    public static final RegistryObject<Block> NICKEL_HYDROXIDE = reg("nickel_hydroxide",
            () -> new ParticleBlock(powder(MapColor.COLOR_GREEN, 0.3F), ParticleBlock.Kind.POWDER, 4100));
    public static final RegistryObject<Block> GREEK_FIRE = reg("greek_fire",
            () -> new ParticleBlock(fluid(MapColor.COLOR_BROWN), ParticleBlock.Kind.LIQUID, 850));
    public static final RegistryObject<Block> INDICATOR = reg("indicator",
            () -> new ParticleBlock(fluid(MapColor.COLOR_GREEN), ParticleBlock.Kind.LIQUID, 1000));
    public static final RegistryObject<Block> OOBLECK = reg("oobleck",
            () -> new ParticleBlock(fluid(MapColor.TERRACOTTA_WHITE), ParticleBlock.Kind.LIQUID, 1400, 8));
    public static final RegistryObject<Block> CORNSTARCH = reg("cornstarch",
            () -> new ParticleBlock(powder(MapColor.SNOW, 0.2F), ParticleBlock.Kind.POWDER, 1500));
    public static final RegistryObject<Block> SLIME_GEL = reg("slime_gel",
            () -> new ParticleBlock(powder(MapColor.COLOR_GREEN, 0.2F), ParticleBlock.Kind.POWDER, 1200));
    public static final RegistryObject<Block> ADHESION_GEL = reg("adhesion_gel",
            () -> new ParticleBlock(powder(MapColor.COLOR_PURPLE, 0.2F), ParticleBlock.Kind.POWDER, 1100));
    public static final RegistryObject<Block> REFLECTION_GEL = reg("reflection_gel",
            () -> new ParticleBlock(powder(MapColor.COLOR_LIGHT_BLUE, 0.2F), ParticleBlock.Kind.POWDER, 1100));
    public static final RegistryObject<Block> BRIDGE_POST = reg("bridge_post",
            () -> new ParticleBlock(solid(MapColor.WOOD, 2.0F), ParticleBlock.Kind.STATIC, 900));
    public static final RegistryObject<Block> BRIDGE_PLANK = reg("bridge_plank",
            () -> new ParticleBlock(solid(MapColor.WOOD, 2.0F), ParticleBlock.Kind.STATIC, 800));
    public static final RegistryObject<Block> ROPE = reg("rope",
            () -> new ParticleBlock(powder(MapColor.COLOR_BROWN, 0.2F), ParticleBlock.Kind.POWDER, 700));

    /* ---- simple Minecraft / Mekanism-inspired additions ---- */
    public static final RegistryObject<Block> REDSTONE = reg("redstone",
            () -> new ParticleBlock(powder(MapColor.COLOR_RED, 0.3F), ParticleBlock.Kind.POWDER, 1100));
    public static final RegistryObject<Block> GLOWSTONE = reg("glowstone",
            () -> new ParticleBlock(powder(MapColor.COLOR_YELLOW, 0.3F).lightLevel(s -> 12), ParticleBlock.Kind.POWDER, 600));
    public static final RegistryObject<Block> TIN = reg("tin",
            () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_GRAY, 3.0F), ParticleBlock.Kind.STATIC, 7300));
    public static final RegistryObject<Block> STEEL = reg("steel",
            () -> new ParticleBlock(solid(MapColor.METAL, 5.0F), ParticleBlock.Kind.STATIC, 7850));
    public static final RegistryObject<Block> REFINED_OBSIDIAN = reg("refined_obsidian",
            () -> new ParticleBlock(solid(MapColor.COLOR_PURPLE, 6.0F), ParticleBlock.Kind.STATIC, 2600));

    public static final RegistryObject<Block> CLAY = reg("clay",
            () -> new ParticleBlock(powder(MapColor.CLAY, 0.6F), ParticleBlock.Kind.POWDER, 22));
    public static final RegistryObject<Block> PASTE = reg("paste",
            () -> new ParticleBlock(powder(MapColor.DIRT, 0.6F), ParticleBlock.Kind.POWDER, 25));
    public static final RegistryObject<Block> BRICK = reg("brick",
            () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 2.0F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> NITRATE = reg("nitrate",
            () -> new ParticleBlock(powder(MapColor.SNOW, 0.3F), ParticleBlock.Kind.POWDER, 18));
    public static final RegistryObject<Block> TNT = reg("tnt",
            () -> new ParticleBlock(powder(MapColor.COLOR_RED, 0.3F), ParticleBlock.Kind.POWDER, 16));
    public static final RegistryObject<Block> DIESEL = reg("diesel",
            () -> new ParticleBlock(solid(MapColor.COLOR_YELLOW, 0.0F), ParticleBlock.Kind.LIQUID, 6));
    public static final RegistryObject<Block> ANAR = reg("anar",
            () -> new ParticleBlock(powder(MapColor.COLOR_BLUE, 0.3F), ParticleBlock.Kind.POWDER, 17));
    public static final RegistryObject<Block> CATALYST = reg("catalyst",
            () -> new ParticleBlock(solid(MapColor.EMERALD, 0.0F), ParticleBlock.Kind.LIQUID, 7));
    public static final RegistryObject<Block> TUNGSTEN = reg("tungsten",
            () -> new ParticleBlock(solid(MapColor.METAL, 5.0F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> MOLTEN_TUNGSTEN = reg("molten_tungsten",
            () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 0.0F), ParticleBlock.Kind.LIQUID, 110));
    public static final RegistryObject<Block> MOLTEN_ALUMINUM = reg("molten_aluminum",
            () -> new ParticleBlock(solid(MapColor.COLOR_ORANGE, 0.0F), ParticleBlock.Kind.LIQUID, 111));
    public static final RegistryObject<Block> DYE = reg("dye",
            () -> new ParticleBlock(solid(MapColor.COLOR_MAGENTA, 0.0F), ParticleBlock.Kind.LIQUID, 8));
    public static final RegistryObject<Block> INVISIBLE = reg("invisible",
            () -> new ParticleBlock(solid(MapColor.QUARTZ, 0.6F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> NOBLE_GAS = reg("noble_gas",
            () -> new ParticleBlock(energy(MapColor.DIAMOND), ParticleBlock.Kind.GAS, 2));
    public static final RegistryObject<Block> PLASMA = reg("plasma",
            () -> new ParticleBlock(energy(MapColor.COLOR_MAGENTA), ParticleBlock.Kind.GAS, 1));
    public static final RegistryObject<Block> EXOTIC = reg("exotic",
            () -> new ParticleBlock(powder(MapColor.COLOR_GRAY, 0.3F), ParticleBlock.Kind.POWDER, 30));
    public static final RegistryObject<Block> RIME = reg("rime",
            () -> new ParticleBlock(solid(MapColor.ICE, 0.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> GLOW = reg("glow",
            () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_GREEN, 0.0F).lightLevel(s -> 15),
                    ParticleBlock.Kind.LIQUID, 14));
    public static final RegistryObject<Block> SAWDUST = reg("sawdust",
            () -> new ParticleBlock(powder(MapColor.WOOD, 0.2F), ParticleBlock.Kind.POWDER, 8));
    /** RUST_POWDER: iron oxide dust, already had textures, loot and a recipe; now actually registered. */
    public static final RegistryObject<Block> RUST_POWDER = reg("rust_powder",
            () -> new ParticleBlock(powder(MapColor.COLOR_ORANGE, 0.2F), ParticleBlock.Kind.POWDER, 18));
    public static final RegistryObject<Block> ISOTOPE = reg("isotope",
            () -> new ParticleBlock(solid(MapColor.EMERALD, 0.0F), ParticleBlock.Kind.LIQUID, 25));
    public static final RegistryObject<Block> OXYGEN = reg("oxygen",
            () -> new ParticleBlock(energy(MapColor.TERRACOTTA_WHITE), ParticleBlock.Kind.GAS, 2));
    public static final RegistryObject<Block> HYDROGEN = reg("hydrogen",
            () -> new ParticleBlock(energy(MapColor.TERRACOTTA_WHITE), ParticleBlock.Kind.GAS, 1));
    public static final RegistryObject<Block> DISTILLED_WATER = reg("distilled_water",
            () -> new ParticleBlock(solid(MapColor.WATER, 0.0F), ParticleBlock.Kind.LIQUID, 10));
    public static final RegistryObject<Block> BUBBLE_WATER = reg("bubble_water",
            () -> new ParticleBlock(solid(MapColor.WATER, 0.0F), ParticleBlock.Kind.LIQUID, 10));
    public static final RegistryObject<Block> BOYLE = reg("boyle",
            () -> new ParticleBlock(solid(MapColor.COLOR_LIGHT_GRAY, 0.0F), ParticleBlock.Kind.LIQUID, 13));
    public static final RegistryObject<Block> FOG = reg("fog",
            () -> new ParticleBlock(energy(MapColor.SNOW), ParticleBlock.Kind.GAS, 2));
    public static final RegistryObject<Block> BLUE_PHOTON = reg("blue_photon",
            () -> new ParticleBlock(energy(MapColor.COLOR_BLUE), ParticleBlock.Kind.GAS, 1));
    public static final RegistryObject<Block> RED_PHOTON = reg("red_photon",
            () -> new ParticleBlock(energy(MapColor.COLOR_RED), ParticleBlock.Kind.GAS, 1));
    public static final RegistryObject<Block> QUARTZ = reg("quartz",
            () -> new ParticleBlock(solid(MapColor.QUARTZ, 1.5F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> MOLTEN_QUARTZ = reg("molten_quartz",
            () -> new ParticleBlock(solid(MapColor.QUARTZ, 0.0F), ParticleBlock.Kind.LIQUID, 90));
    public static final RegistryObject<Block> MOLTEN_CLAY = reg("molten_clay",
            () -> new ParticleBlock(solid(MapColor.TERRACOTTA_ORANGE, 0.0F), ParticleBlock.Kind.LIQUID, 60));
    public static final RegistryObject<Block> MOLTEN_CERAMIC = reg("molten_ceramic",
            () -> new ParticleBlock(solid(MapColor.TERRACOTTA_WHITE, 0.0F), ParticleBlock.Kind.LIQUID, 80));
    public static final RegistryObject<Block> CERAMIC = reg("ceramic",
            () -> new ParticleBlock(solid(MapColor.TERRACOTTA_WHITE, 2.0F), ParticleBlock.Kind.STATIC, 0));
    public static final RegistryObject<Block> CO2 = reg("co2",
            () -> new ParticleBlock(energy(MapColor.COLOR_GRAY), ParticleBlock.Kind.GAS, 2));
    public static final RegistryObject<Block> BMTL = reg("bmtl",
            () -> new ParticleBlock(solid(MapColor.METAL, 0.0F), ParticleBlock.Kind.LIQUID, 190));
    public static final RegistryObject<Block> URANIUM = reg("uranium",
            () -> new Elements.Uranium(solid(MapColor.COLOR_GREEN, 5.0F).lightLevel(s -> 4)));
    public static final RegistryObject<Block> PLUTONIUM = reg("plutonium",
            () -> new Elements.Plutonium(solid(MapColor.COLOR_LIGHT_BLUE, 5.0F).lightLevel(s -> 6)));
    public static final RegistryObject<Block> POLONIUM = reg("polonium",
            () -> new Elements.Polonium(solid(MapColor.COLOR_LIGHT_GREEN, 4.0F).lightLevel(s -> 8)));
    public static final RegistryObject<Block> THORIUM = reg("thorium",
            () -> new Elements.Thorium(solid(MapColor.TERRACOTTA_GREEN, 5.0F).lightLevel(s -> 2)));
    public static final RegistryObject<Block> BISMUTH = reg("bismuth",
            () -> new Elements.Bismuth(solid(MapColor.COLOR_PURPLE, 3.0F)));
    /** Lighting a rectangular frame of these with flint and steel opens the void particle lab. */
    public static final RegistryObject<Block> OSMIUM = reg("osmium",
            () -> new OsmiumBlock(solid(MapColor.COLOR_LIGHT_BLUE, 6.0F).lightLevel(s -> 2)));
    /** Active portal surface. No item form; only created by lighting an osmium frame. */
    public static final RegistryObject<Block> OSMIUM_PORTAL = BLOCKS.register("osmium_portal",
            () -> new OsmiumPortalBlock(BlockBehaviour.Properties.of().mapColor(MapColor.COLOR_PURPLE)
                    .strength(0.0F).noCollission().noOcclusion().replaceable().lightLevel(s -> 12)
                    .pushReaction(PushReaction.DESTROY)
                    .isSuffocating(ModBlocks::never).isViewBlocking(ModBlocks::never)));
    public static final RegistryObject<Block> FALLOUT = reg("fallout",
            () -> new Elements.Fallout(powder(MapColor.COLOR_LIGHT_GREEN, 0.2F).lightLevel(s -> 3)));
    public static final RegistryObject<Block> DEUTERIUM = reg("deuterium",
            () -> new Elements.Deuterium(fluid(MapColor.COLOR_BLUE)));
    public static final RegistryObject<Block> TRITIUM = reg("tritium",
            () -> new Elements.Tritium(gas(MapColor.COLOR_LIGHT_GREEN).lightLevel(s -> 4)));
    public static final RegistryObject<Block> RAD_STEAM = reg("rad_steam",
            () -> new Elements.RadSteam(gas(MapColor.COLOR_LIGHT_GREEN).lightLevel(s -> 5)));

    /* ---- ENERGY PROJECTILES ---- */
    public static final RegistryObject<Block> NEUTRON = reg("neutron",
            () -> new EnergyBlock(energy(MapColor.SNOW), EnergyBlock.Type.NEUTRON, 12));

    // Life tab
    public static final RegistryObject<Block> DIRT_ELEMENT = reg("dirt_element",
            () -> new Elements.Dirt(powder(MapColor.DIRT, 0.4F)));
    public static final RegistryObject<Block> LEAF = reg("leaf",
            () -> new Elements.Leaf(powder(MapColor.PLANT, 0.2F)));
    public static final RegistryObject<Block> SEED = reg("seed",
            () -> new Elements.Seed(powder(MapColor.COLOR_YELLOW, 0.3F)));
    public static final RegistryObject<Block> ACORN = reg("acorn",
            () -> new Elements.Acorn(powder(MapColor.COLOR_BROWN, 0.4F)));
    public static final RegistryObject<Block> WORM = reg("worm",
            () -> new Elements.Worm(powder(MapColor.COLOR_PINK, 0.3F)));
    public static final RegistryObject<Block> WORM_BODY = reg("worm_body",
            () -> new ParticleBlock(powder(MapColor.COLOR_PINK, 0.3F), ParticleBlock.Kind.POWDER, Voxels.WORM_BODY));
    public static final RegistryObject<Block> WORM_TAIL = reg("worm_tail",
            () -> new ParticleBlock(powder(MapColor.COLOR_PINK, 0.3F), ParticleBlock.Kind.POWDER, Voxels.WORM_TAIL));

    public static final RegistryObject<Block> BIRD = reg("bird",
            () -> new ParticleBlock(powder(MapColor.SNOW, 0.2F), ParticleBlock.Kind.POWDER, Voxels.BIRD) {
                @Override
                public void animateTick(net.minecraft.world.level.block.state.BlockState state, net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos, net.minecraft.util.RandomSource r) {
                    // Birds should not shed green/ambient block particles.
                }
            });
    public static final RegistryObject<Block> MYCELIUM = reg("mycelium",
            () -> new Elements.Mycelium(powder(MapColor.COLOR_PURPLE, 0.35F)));
    public static final RegistryObject<Block> MUSHROOM = reg("mushroom",
            () -> new Elements.Mushroom(powder(MapColor.COLOR_RED, 0.25F)));
    public static final RegistryObject<Block> SNOW_ELEMENT = reg("snow_element",
            () -> new Elements.Snow(powder(MapColor.SNOW, 0.2F)));
    public static final RegistryObject<Block> PLANT = reg("plant",
            () -> new Elements.Plant(BlockBehaviour.Properties.of().mapColor(MapColor.PLANT).strength(0.3F)
                    .sound(SoundType.GRASS).noOcclusion().pushReaction(PushReaction.DESTROY)));
    public static final RegistryObject<Block> VINE = reg("vine",
            () -> new Elements.Vine(powder(MapColor.PLANT, 0.2F)));

    /* ---- 1.1.0 life / bio additions: tiny grain blocks with voxel ids from Voxels. ---- */
    public static final RegistryObject<Block> SEED_BIRCH = reg("seed_birch",
            () -> new ParticleBlock(powder(MapColor.COLOR_YELLOW, 0.3F), ParticleBlock.Kind.POWDER, Voxels.SEED_BIRCH));
    public static final RegistryObject<Block> SEED_SPRUCE = reg("seed_spruce",
            () -> new ParticleBlock(powder(MapColor.COLOR_BROWN, 0.3F), ParticleBlock.Kind.POWDER, Voxels.SEED_SPRUCE));
    public static final RegistryObject<Block> LEAF_BIRCH = reg("leaf_birch",
            () -> new ParticleBlock(powder(MapColor.COLOR_GREEN, 0.2F), ParticleBlock.Kind.POWDER, Voxels.LEAF_BIRCH));
    public static final RegistryObject<Block> LEAF_SPRUCE = reg("leaf_spruce",
            () -> new ParticleBlock(powder(MapColor.COLOR_GREEN, 0.2F), ParticleBlock.Kind.POWDER, Voxels.LEAF_SPRUCE));
    public static final RegistryObject<Block> MUSHROOM_CAP = reg("mushroom_cap",
            () -> new ParticleBlock(powder(MapColor.COLOR_RED, 0.2F), ParticleBlock.Kind.POWDER, Voxels.MUSHROOM_CAP));
    public static final RegistryObject<Block> ANT = reg("ant",
            () -> new ParticleBlock(powder(MapColor.COLOR_BROWN, 0.3F), ParticleBlock.Kind.POWDER, Voxels.ANT));
    public static final RegistryObject<Block> ANT_BODY = reg("ant_body",
            () -> new ParticleBlock(powder(MapColor.COLOR_BROWN, 0.3F), ParticleBlock.Kind.POWDER, Voxels.ANT_BODY));
    public static final RegistryObject<Block> ANT_TAIL = reg("ant_tail",
            () -> new ParticleBlock(powder(MapColor.COLOR_BROWN, 0.3F), ParticleBlock.Kind.POWDER, Voxels.ANT_TAIL));
    public static final RegistryObject<Block> BLOOD = reg("blood",
            () -> new ParticleBlock(fluid(MapColor.COLOR_RED), ParticleBlock.Kind.LIQUID, Voxels.BLOOD));
    public static final RegistryObject<Block> GOO_SLIME = reg("goo_slime",
            () -> new ParticleBlock(fluid(MapColor.COLOR_GREEN), ParticleBlock.Kind.LIQUID, Voxels.GOO_SLIME));
    public static final RegistryObject<Block> CLONE_VOXEL = reg("clone_voxel",
            () -> new ParticleBlock(solid(MapColor.QUARTZ, 0.6F), ParticleBlock.Kind.STATIC, Voxels.CLONE_STATIC));

    public static final RegistryObject<Block> PHOTON = reg("photon",
            () -> new EnergyBlock(energy(MapColor.GOLD).lightLevel(s -> 15), EnergyBlock.Type.PHOTON, 20));
    public static final RegistryObject<Block> ELECTRON = reg("electron",
            () -> new EnergyBlock(energy(MapColor.COLOR_BLUE), EnergyBlock.Type.ELECTRON, 14));
    public static final RegistryObject<Block> PROTON = reg("proton",
            () -> new EnergyBlock(energy(MapColor.COLOR_RED), EnergyBlock.Type.PROTON, 10));

    /* ---- SPECIAL SOLIDS ---- */
    public static final RegistryObject<Block> VOID = reg("void",
            () -> new Elements.VoidElement(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_PURPLE).strength(5.0F, 1200.0F).sound(SoundType.STONE)));
    /** Legacy name kept for recipes; the block form is a single Clone voxel, never a full machine. */
    public static final RegistryObject<Block> CLONE = reg("clone",
            () -> new ParticleBlock(solid(MapColor.QUARTZ, 0.6F), ParticleBlock.Kind.STATIC,
                    Voxels.CLONE_STATIC));
    public static final RegistryObject<Block> VIBRANIUM = reg("vibranium",
            () -> new VibraniumBlock(solid(MapColor.COLOR_CYAN, 8.0F)));
    public static final RegistryObject<Block> BROKEN_VIBRANIUM = reg("broken_vibranium",
            () -> new Elements.Sand(powder(MapColor.COLOR_CYAN, 1.0F))); // scatters as powder

    /* ---- SOLIDS TAB ---- */
    public static final RegistryObject<Block> CONTAINMENT_CASING = reg("containment_casing",
            () -> new Block(metal(MapColor.METAL)));
    public static final RegistryObject<Block> CONTAINMENT_GLASS = reg("containment_glass",
            () -> new Block(BlockBehaviour.Properties.of().mapColor(MapColor.ICE).strength(6.0F, 1200.0F)
                    .sound(SoundType.GLASS).noOcclusion().isViewBlocking(ModBlocks::never)
                    .isSuffocating(ModBlocks::never).isRedstoneConductor(ModBlocks::never)));
    public static final RegistryObject<Block> HEATER = reg("heater",
            () -> new Solids.Heater(metal(MapColor.COLOR_ORANGE).lightLevel(s -> 8)));
    public static final RegistryObject<Block> COOLER = reg("cooler",
            () -> new Solids.Cooler(metal(MapColor.ICE)));
    public static final RegistryObject<Block> REACTOR_CORE = reg("reactor_core",
            () -> new Solids.ReactorCore(metal(MapColor.COLOR_CYAN).lightLevel(s -> 7)));

    /** A 3x3x3-block fishbowl held together by an invisible voxel forcefield. */
    public static final RegistryObject<Block> GRAVITY_ANTI_WELL = reg("gravity_anti_well",
            () -> new GravityAntiWellBlock(chamberProps()));
    /** Invisible 3x3 floor collision for the gravity well base. No item. */
    public static final RegistryObject<Block> GRAVITY_ANTI_WELL_FLOOR = BLOCKS.register("gravity_anti_well_floor",
            () -> new GravityAntiWellFloorBlock(BlockBehaviour.Properties.of().mapColor(MapColor.NONE).strength(-1.0F, 3600000.0F)
                    .noOcclusion().noLootTable().pushReaction(PushReaction.BLOCK)
                    .isSuffocating(ModBlocks::never).isViewBlocking(ModBlocks::never)));

    /** The only new machine: a sealed, repairable chamber for contained NITR/C-4/GUN blasts. */
    public static final RegistryObject<Block> EXPLOSION_CHAMBER = reg("explosion_chamber",
            () -> new ExplosionChamberBlock(metal(MapColor.COLOR_RED).noOcclusion()
                    .isViewBlocking(ModBlocks::never).isSuffocating(ModBlocks::never)));

    /** Furnace-like energy machine: two violent elements in, FE out, no item output. */
    public static final RegistryObject<Block> HEAT_CHAMBER = reg("heat_chamber",
            () -> new HeatChamberBlock(metal(MapColor.COLOR_ORANGE).noOcclusion()
                    .lightLevel(s -> s.getValue(HeatChamberBlock.ACTIVE) ? 13 : 4)
                    .isViewBlocking(ModBlocks::never).isSuffocating(ModBlocks::never)));

    /* ---- SANDBOXELS BATCH (append-only) ---- */
    public static final RegistryObject<Block> DIRTY_WATER = reg("dirty_water",
            () -> new Elements.DirtyWater(fluid(MapColor.COLOR_GREEN)));
    public static final RegistryObject<Block> AMALGAM = reg("amalgam",
            () -> new Elements.Amalgam(powder(MapColor.TERRACOTTA_BROWN, 0.3F)));
    public static final RegistryObject<Block> RAD_GLASS = reg("rad_glass",
            () -> new Elements.RadGlass(solid(MapColor.COLOR_GREEN, 0.4F).lightLevel(s -> 3)));
    public static final RegistryObject<Block> HELIUM = reg("helium",
            () -> new Elements.Periodic(gas(MapColor.COLOR_PURPLE), ParticleBlock.Kind.GAS, 1));
    public static final RegistryObject<Block> BERYLLIUM = reg("beryllium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_YELLOW, 0.5F), ParticleBlock.Kind.STATIC, 1850));
    public static final RegistryObject<Block> NITROGEN = reg("nitrogen",
            () -> new Elements.Periodic(gas(MapColor.COLOR_GREEN), ParticleBlock.Kind.GAS, 1));
    public static final RegistryObject<Block> FLUORINE = reg("fluorine",
            () -> new Elements.Periodic(gas(MapColor.COLOR_LIGHT_GREEN), ParticleBlock.Kind.GAS, 2));
    public static final RegistryObject<Block> NEON = reg("neon",
            () -> new Elements.Periodic(gas(MapColor.COLOR_PURPLE), ParticleBlock.Kind.GAS, 1));
    public static final RegistryObject<Block> ARGON = reg("argon",
            () -> new Elements.Periodic(gas(MapColor.COLOR_PURPLE), ParticleBlock.Kind.GAS, 2));
    public static final RegistryObject<Block> SCANDIUM = reg("scandium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 2990));
    public static final RegistryObject<Block> TITANIUM = reg("titanium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 4507));
    public static final RegistryObject<Block> VANADIUM = reg("vanadium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 6110));
    public static final RegistryObject<Block> CHROMIUM = reg("chromium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 7140));
    public static final RegistryObject<Block> MANGANESE = reg("manganese",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 7470));
    public static final RegistryObject<Block> COBALT = reg("cobalt",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 8900));
    public static final RegistryObject<Block> NICKEL = reg("nickel",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 8908));
    public static final RegistryObject<Block> GALLIUM = reg("gallium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_LIGHT_GRAY, 0.5F), ParticleBlock.Kind.STATIC, 5910));
    public static final RegistryObject<Block> GERMANIUM = reg("germanium",
            () -> new Elements.Periodic(powder(MapColor.COLOR_GRAY, 0.3F), ParticleBlock.Kind.POWDER, 5323));
    public static final RegistryObject<Block> ARSENIC = reg("arsenic",
            () -> new Elements.Periodic(powder(MapColor.COLOR_GRAY, 0.3F), ParticleBlock.Kind.POWDER, 5727));
    public static final RegistryObject<Block> SELENIUM = reg("selenium",
            () -> new Elements.Periodic(powder(MapColor.COLOR_GREEN, 0.3F), ParticleBlock.Kind.POWDER, 4810));
    public static final RegistryObject<Block> BROMINE = reg("bromine",
            () -> new Elements.Periodic(fluid(MapColor.COLOR_LIGHT_GREEN), ParticleBlock.Kind.LIQUID, 3100));
    public static final RegistryObject<Block> KRYPTON = reg("krypton",
            () -> new Elements.Periodic(gas(MapColor.COLOR_PURPLE), ParticleBlock.Kind.GAS, 4));
    public static final RegistryObject<Block> STRONTIUM = reg("strontium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_YELLOW, 0.5F), ParticleBlock.Kind.STATIC, 2640));
    public static final RegistryObject<Block> YTTRIUM = reg("yttrium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 4470));
    public static final RegistryObject<Block> ZIRCONIUM = reg("zirconium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 6510));
    public static final RegistryObject<Block> NIOBIUM = reg("niobium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 8570));
    public static final RegistryObject<Block> MOLYBDENUM = reg("molybdenum",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 10280));
    public static final RegistryObject<Block> TECHNETIUM = reg("technetium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 11500));
    public static final RegistryObject<Block> RUTHENIUM = reg("ruthenium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 12450));
    public static final RegistryObject<Block> RHODIUM = reg("rhodium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 12410));
    public static final RegistryObject<Block> PALLADIUM = reg("palladium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 12020));
    public static final RegistryObject<Block> CADMIUM = reg("cadmium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 8650));
    public static final RegistryObject<Block> INDIUM = reg("indium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_LIGHT_GRAY, 0.5F), ParticleBlock.Kind.STATIC, 7310));
    public static final RegistryObject<Block> ANTIMONY = reg("antimony",
            () -> new Elements.Periodic(powder(MapColor.COLOR_GRAY, 0.3F), ParticleBlock.Kind.POWDER, 6697));
    public static final RegistryObject<Block> TELLURIUM = reg("tellurium",
            () -> new Elements.Periodic(powder(MapColor.COLOR_GRAY, 0.3F), ParticleBlock.Kind.POWDER, 6240));
    public static final RegistryObject<Block> XENON = reg("xenon",
            () -> new Elements.Periodic(gas(MapColor.COLOR_PURPLE), ParticleBlock.Kind.GAS, 6));
    public static final RegistryObject<Block> CESIUM = reg("cesium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_ORANGE, 0.5F), ParticleBlock.Kind.STATIC, 1870));
    public static final RegistryObject<Block> BARIUM = reg("barium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_YELLOW, 0.5F), ParticleBlock.Kind.STATIC, 3510));
    public static final RegistryObject<Block> LANTHANUM = reg("lanthanum",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 6146));
    public static final RegistryObject<Block> CERIUM = reg("cerium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 6689));
    public static final RegistryObject<Block> PRASEODYMIUM = reg("praseodymium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 6640));
    public static final RegistryObject<Block> NEODYMIUM = reg("neodymium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 7010));
    public static final RegistryObject<Block> PROMETHIUM = reg("promethium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 7260));
    public static final RegistryObject<Block> SAMARIUM = reg("samarium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 7350));
    public static final RegistryObject<Block> EUROPIUM = reg("europium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 5240));
    public static final RegistryObject<Block> GADOLINIUM = reg("gadolinium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 7900));
    public static final RegistryObject<Block> TERBIUM = reg("terbium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 8230));
    public static final RegistryObject<Block> DYSPROSIUM = reg("dysprosium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 8550));
    public static final RegistryObject<Block> HOLMIUM = reg("holmium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 8790));
    public static final RegistryObject<Block> ERBIUM = reg("erbium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 9060));
    public static final RegistryObject<Block> THULIUM = reg("thulium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 9320));
    public static final RegistryObject<Block> YTTERBIUM = reg("ytterbium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 6570));
    public static final RegistryObject<Block> LUTETIUM = reg("lutetium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_CYAN, 0.5F), ParticleBlock.Kind.STATIC, 9840));
    public static final RegistryObject<Block> HAFNIUM = reg("hafnium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 13310));
    public static final RegistryObject<Block> TANTALUM = reg("tantalum",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 16650));
    public static final RegistryObject<Block> RHENIUM = reg("rhenium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 21020));
    public static final RegistryObject<Block> IRIDIUM = reg("iridium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 22560));
    public static final RegistryObject<Block> PLATINUM = reg("platinum",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 21450));
    public static final RegistryObject<Block> THALLIUM = reg("thallium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_LIGHT_GRAY, 0.5F), ParticleBlock.Kind.STATIC, 11850));
    public static final RegistryObject<Block> ASTATINE = reg("astatine",
            () -> new Elements.Periodic(powder(MapColor.COLOR_LIGHT_GREEN, 0.3F), ParticleBlock.Kind.POWDER, 7000));
    public static final RegistryObject<Block> RADON = reg("radon",
            () -> new Elements.Periodic(gas(MapColor.COLOR_PURPLE), ParticleBlock.Kind.GAS, 10));
    public static final RegistryObject<Block> FRANCIUM = reg("francium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_ORANGE, 0.5F), ParticleBlock.Kind.STATIC, 2900));
    public static final RegistryObject<Block> RADIUM = reg("radium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_YELLOW, 0.5F), ParticleBlock.Kind.STATIC, 5500));
    public static final RegistryObject<Block> ACTINIUM = reg("actinium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_BLUE, 0.5F), ParticleBlock.Kind.STATIC, 10070));
    public static final RegistryObject<Block> PROTACTINIUM = reg("protactinium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_BLUE, 0.5F), ParticleBlock.Kind.STATIC, 15370));
    public static final RegistryObject<Block> NEPTUNIUM = reg("neptunium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_BLUE, 0.5F), ParticleBlock.Kind.STATIC, 20450));
    public static final RegistryObject<Block> AMERICIUM = reg("americium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_BLUE, 0.5F), ParticleBlock.Kind.STATIC, 13670));
    public static final RegistryObject<Block> CURIUM = reg("curium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_BLUE, 0.5F), ParticleBlock.Kind.STATIC, 13510));
    public static final RegistryObject<Block> BERKELIUM = reg("berkelium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_BLUE, 0.5F), ParticleBlock.Kind.STATIC, 14780));
    public static final RegistryObject<Block> CALIFORNIUM = reg("californium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_BLUE, 0.5F), ParticleBlock.Kind.STATIC, 15100));
    public static final RegistryObject<Block> EINSTEINIUM = reg("einsteinium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_BLUE, 0.5F), ParticleBlock.Kind.STATIC, 8840));
    public static final RegistryObject<Block> FERMIUM = reg("fermium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_BLUE, 0.5F), ParticleBlock.Kind.STATIC, 9700));
    public static final RegistryObject<Block> MENDELEVIUM = reg("mendelevium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_BLUE, 0.5F), ParticleBlock.Kind.STATIC, 10300));
    public static final RegistryObject<Block> NOBELIUM = reg("nobelium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_BLUE, 0.5F), ParticleBlock.Kind.STATIC, 9900));
    public static final RegistryObject<Block> LAWRENCIUM = reg("lawrencium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_BLUE, 0.5F), ParticleBlock.Kind.STATIC, 15600));
    public static final RegistryObject<Block> RUTHERFORDIUM = reg("rutherfordium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 23200));
    public static final RegistryObject<Block> DUBNIUM = reg("dubnium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 29300));
    public static final RegistryObject<Block> SEABORGIUM = reg("seaborgium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 35000));
    public static final RegistryObject<Block> BOHRIUM = reg("bohrium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 37100));
    public static final RegistryObject<Block> HASSIUM = reg("hassium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 40700));
    public static final RegistryObject<Block> MEITNERIUM = reg("meitnerium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 37400));
    public static final RegistryObject<Block> DARMSTADTIUM = reg("darmstadtium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 34800));
    public static final RegistryObject<Block> ROENTGENIUM = reg("roentgenium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 28700));
    public static final RegistryObject<Block> COPERNICIUM = reg("copernicium",
            () -> new Elements.Periodic(solid(MapColor.METAL, 0.5F), ParticleBlock.Kind.STATIC, 23700));
    public static final RegistryObject<Block> NIHONIUM = reg("nihonium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_LIGHT_GRAY, 0.5F), ParticleBlock.Kind.STATIC, 16000));
    public static final RegistryObject<Block> FLEROVIUM = reg("flerovium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_LIGHT_GRAY, 0.5F), ParticleBlock.Kind.STATIC, 14000));
    public static final RegistryObject<Block> MOSCOVIUM = reg("moscovium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_LIGHT_GRAY, 0.5F), ParticleBlock.Kind.STATIC, 13500));
    public static final RegistryObject<Block> LIVERMORIUM = reg("livermorium",
            () -> new Elements.Periodic(solid(MapColor.COLOR_LIGHT_GRAY, 0.5F), ParticleBlock.Kind.STATIC, 12900));
    public static final RegistryObject<Block> TENNESSINE = reg("tennessine",
            () -> new Elements.Periodic(powder(MapColor.COLOR_LIGHT_GREEN, 0.3F), ParticleBlock.Kind.POWDER, 7200));
    public static final RegistryObject<Block> OGANESSON = reg("oganesson",
            () -> new Elements.Periodic(powder(MapColor.COLOR_PURPLE, 0.3F), ParticleBlock.Kind.POWDER, 5000));
    public static final RegistryObject<Block> HYDROGEN_PEROXIDE = reg("hydrogen_peroxide",
            () -> new Elements.HydrogenPeroxide(fluid(MapColor.COLOR_LIGHT_BLUE)));
    public static final RegistryObject<Block> IODIDE = reg("iodide",
            () -> new Elements.Iodide(powder(MapColor.COLOR_LIGHT_GRAY, 0.3F)));
    public static final RegistryObject<Block> FOAM = reg("foam",
            () -> new Elements.Foam(gas(MapColor.SNOW)));
    public static final RegistryObject<Block> SUGAR = reg("sugar",
            () -> new Elements.Sugar(powder(MapColor.SNOW, 0.3F)));
    public static final RegistryObject<Block> SULFURIC_ACID = reg("sulfuric_acid",
            () -> new Elements.SulfuricAcid(fluid(MapColor.COLOR_YELLOW)));
    public static final RegistryObject<Block> NITRIC_ACID = reg("nitric_acid",
            () -> new Elements.NitricAcid(fluid(MapColor.COLOR_ORANGE)));
    public static final RegistryObject<Block> NITROGEN_DIOXIDE = reg("nitrogen_dioxide",
            () -> new Elements.NitrogenDioxide(gas(MapColor.COLOR_RED)));
    public static final RegistryObject<Block> COPPER_NITRATE = reg("copper_nitrate",
            () -> new Elements.CopperNitrate(fluid(MapColor.COLOR_CYAN)));
    public static final RegistryObject<Block> BAKING_SODA = reg("baking_soda",
            () -> new Elements.BakingSoda(powder(MapColor.SNOW, 0.3F)));
    public static final RegistryObject<Block> VINEGAR = reg("vinegar",
            () -> new Elements.Vinegar(fluid(MapColor.COLOR_LIGHT_GREEN)));
    public static final RegistryObject<Block> SODIUM_ACETATE = reg("sodium_acetate",
            () -> new Elements.SodiumAcetate(fluid(MapColor.COLOR_GREEN)));
    public static final RegistryObject<Block> SODIUM_ACETATE_SOLID = reg("sodium_acetate_solid",
            () -> new Elements.SodiumAcetateSolid(powder(MapColor.SNOW, 0.3F)));
    public static final RegistryObject<Block> YEAST = reg("yeast",
            () -> new Elements.Yeast(powder(MapColor.COLOR_YELLOW, 0.2F)));
    public static final RegistryObject<Block> BEEF = reg("beef",
            () -> new Elements.Beef(powder(MapColor.COLOR_RED, 0.25F)));
    public static final RegistryObject<Block> BREAD = reg("bread",
            () -> new Elements.Bread(powder(MapColor.COLOR_ORANGE, 0.25F)));
    public static final RegistryObject<Block> EGG = reg("egg",
            () -> new Elements.Egg(powder(MapColor.SNOW, 0.25F)));
    public static final RegistryObject<Block> HONEY = reg("honey",
            () -> new Elements.Honey(fluid(MapColor.COLOR_ORANGE)));
    public static final RegistryObject<Block> MILK = reg("milk",
            () -> new Elements.Milk(fluid(MapColor.SNOW)));
    public static final RegistryObject<Block> APPLE = reg("apple",
            () -> new Elements.Apple(powder(MapColor.COLOR_RED, 0.25F)));
    public static final RegistryObject<Block> CARROT = reg("carrot",
            () -> new Elements.Carrot(powder(MapColor.COLOR_ORANGE, 0.25F)));
    public static final RegistryObject<Block> POTATO = reg("potato",
            () -> new Elements.Potato(powder(MapColor.COLOR_ORANGE, 0.25F)));
    public static final RegistryObject<Block> WHEAT = reg("wheat",
            () -> new Elements.Wheat(powder(MapColor.COLOR_YELLOW, 0.25F)));
    public static final RegistryObject<Block> PORK = reg("pork",
            () -> new Elements.Pork(powder(MapColor.COLOR_PINK, 0.25F)));
    public static final RegistryObject<Block> CHICKEN = reg("chicken",
            () -> new Elements.Chicken(powder(MapColor.SNOW, 0.25F)));
    public static final RegistryObject<Block> YOLK = reg("yolk",
            () -> new Elements.Yolk(fluid(MapColor.COLOR_YELLOW)));

    public static final RegistryObject<Block> LED_RED = reg("led_red", () -> led(MapColor.COLOR_RED));
    public static final RegistryObject<Block> LED_ORANGE = reg("led_orange", () -> led(MapColor.COLOR_ORANGE));
    public static final RegistryObject<Block> LED_YELLOW = reg("led_yellow", () -> led(MapColor.COLOR_YELLOW));
    public static final RegistryObject<Block> LED_CHARTREUSE = reg("led_chartreuse", () -> led(MapColor.COLOR_LIGHT_GREEN));
    public static final RegistryObject<Block> LED_GREEN = reg("led_green", () -> led(MapColor.COLOR_GREEN));
    public static final RegistryObject<Block> LED_SPRING = reg("led_spring", () -> led(MapColor.COLOR_LIGHT_GREEN));
    public static final RegistryObject<Block> LED_CYAN = reg("led_cyan", () -> led(MapColor.COLOR_CYAN));
    public static final RegistryObject<Block> LED_AZURE = reg("led_azure", () -> led(MapColor.COLOR_LIGHT_BLUE));
    public static final RegistryObject<Block> LED_BLUE = reg("led_blue", () -> led(MapColor.COLOR_BLUE));
    public static final RegistryObject<Block> LED_VIOLET = reg("led_violet", () -> led(MapColor.COLOR_PURPLE));
    public static final RegistryObject<Block> LED_MAGENTA = reg("led_magenta", () -> led(MapColor.COLOR_MAGENTA));
    public static final RegistryObject<Block> LED_ROSE = reg("led_rose", () -> led(MapColor.COLOR_PINK));
    public static final RegistryObject<Block> LED_RED_DARK = reg("led_red_dark", () -> led(MapColor.COLOR_RED));
    public static final RegistryObject<Block> LED_ORANGE_DARK = reg("led_orange_dark", () -> led(MapColor.COLOR_ORANGE));
    public static final RegistryObject<Block> LED_YELLOW_DARK = reg("led_yellow_dark", () -> led(MapColor.COLOR_YELLOW));
    public static final RegistryObject<Block> LED_CHARTREUSE_DARK = reg("led_chartreuse_dark", () -> led(MapColor.COLOR_LIGHT_GREEN));
    public static final RegistryObject<Block> LED_GREEN_DARK = reg("led_green_dark", () -> led(MapColor.COLOR_GREEN));
    public static final RegistryObject<Block> LED_SPRING_DARK = reg("led_spring_dark", () -> led(MapColor.COLOR_LIGHT_GREEN));
    public static final RegistryObject<Block> LED_CYAN_DARK = reg("led_cyan_dark", () -> led(MapColor.COLOR_CYAN));
    public static final RegistryObject<Block> LED_AZURE_DARK = reg("led_azure_dark", () -> led(MapColor.COLOR_LIGHT_BLUE));
    public static final RegistryObject<Block> LED_BLUE_DARK = reg("led_blue_dark", () -> led(MapColor.COLOR_BLUE));
    public static final RegistryObject<Block> LED_VIOLET_DARK = reg("led_violet_dark", () -> led(MapColor.COLOR_PURPLE));
    public static final RegistryObject<Block> LED_MAGENTA_DARK = reg("led_magenta_dark", () -> led(MapColor.COLOR_MAGENTA));
    public static final RegistryObject<Block> LED_ROSE_DARK = reg("led_rose_dark", () -> led(MapColor.COLOR_PINK));

    /** Invisible container for loose voxels. No item. */
    public static final RegistryObject<Block> DUST = BLOCKS.register("dust",
            () -> new DustBlock(BlockBehaviour.Properties.of().mapColor(MapColor.NONE).strength(0.0F)
                    .noOcclusion().replaceable().pushReaction(PushReaction.DESTROY)
                    .isSuffocating(ModBlocks::never).isViewBlocking(ModBlocks::never)));

    public static final java.util.Set<String> SOLID_IDS = java.util.Set.of("osmium",
            "containment_casing", "containment_glass", "heater", "cooler",
            "explosion_chamber", "heat_chamber", "gravity_anti_well");

    /** Blocks that must stay real blocks: portal frames, machines and lab structure. */
    private static final java.util.Set<String> FULL_BLOCK_IDS = java.util.Set.of("osmium",
            "containment_casing", "containment_glass", "heater", "cooler", "reactor_core",
            "explosion_chamber", "heat_chamber", "gravity_anti_well");

    /* ---- helpers ---- */

    static BlockBehaviour.Properties metal(MapColor color) {
        return BlockBehaviour.Properties.of().mapColor(color).strength(8.0F, 1200.0F)
                .sound(SoundType.METAL).requiresCorrectToolForDrops();
    }


    private ModBlocks() {}

    private static RegistryObject<Block> reg(String name, Supplier<Block> supplier) {
        RegistryObject<Block> block = BLOCKS.register(name, supplier);
        ModItems.ITEMS.register(name, () -> FULL_BLOCK_IDS.contains(name)
                ? new BlockItem(block.get(), new Item.Properties().stacksTo(128))
                : new VoxelPlaceBlockItem(block.get(), new Item.Properties().stacksTo(128), Voxels.idByName(name)));
        return block;
    }

    static BlockBehaviour.Properties chamberProps() {
        return BlockBehaviour.Properties.of().mapColor(MapColor.ICE)
                .strength(6.0F, 1200.0F).sound(SoundType.GLASS).noOcclusion()
                .pushReaction(PushReaction.BLOCK)
                .isViewBlocking(ModBlocks::never).isSuffocating(ModBlocks::never);
    }

    static BlockBehaviour.Properties powder(MapColor color, float hardness) {
        return BlockBehaviour.Properties.of().mapColor(color).strength(hardness).sound(SoundType.SAND)
                .pushReaction(PushReaction.DESTROY);
    }

    static BlockBehaviour.Properties fluid(MapColor color) {
        return BlockBehaviour.Properties.of().mapColor(color).strength(0.1F).sound(SoundType.WET_GRASS)
                .noCollission().noOcclusion().pushReaction(PushReaction.DESTROY)
                .isSuffocating(ModBlocks::never).isViewBlocking(ModBlocks::never);
    }

    static BlockBehaviour.Properties gas(MapColor color) {
        return BlockBehaviour.Properties.of().mapColor(color).strength(0.0F).sound(SoundType.WOOL)
                .noCollission().noOcclusion().replaceable().pushReaction(PushReaction.DESTROY)
                .isSuffocating(ModBlocks::never).isViewBlocking(ModBlocks::never);
    }

    static BlockBehaviour.Properties solid(MapColor color, float hardness) {
        return BlockBehaviour.Properties.of().mapColor(color).strength(hardness).sound(SoundType.STONE)
                .pushReaction(PushReaction.BLOCK);
    }

    static BlockBehaviour.Properties energy(MapColor color) {
        return BlockBehaviour.Properties.of().mapColor(color).strength(0.0F)
                .noCollission().noOcclusion().replaceable().pushReaction(PushReaction.DESTROY)
                .isSuffocating(ModBlocks::never).isViewBlocking(ModBlocks::never);
    }

    private static boolean never(BlockState state, BlockGetter level, BlockPos pos) { return false; }

    private static Block led(MapColor color) {
        return new Block(BlockBehaviour.Properties.of().mapColor(color).strength(0.25F)
                .noOcclusion().lightLevel(state -> 12));
    }
}




