package com.powdercraft.world;

import com.powdercraft.PowderCraft;
import com.powdercraft.block.OsmiumPortalBlock;
import com.powdercraft.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.portal.PortalInfo;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.ITeleporter;

import java.util.function.Function;

/**
 * A large, flat void platform holding sealed glass experiment enclosures,
 * no natural mob spawns, and a return portal. Built once on first entry (or server start);
 * legacy labs are upgraded in place when the glass marker is missing.
 */
public final class VoidLab {

    public static final ResourceLocation ID = new ResourceLocation(PowderCraft.MODID, "void_lab");
    public static final ResourceKey<Level> DIMENSION = ResourceKey.create(Registries.DIMENSION, ID);

    private static final BlockPos MARKER = new BlockPos(0, -2, 0);
    private static final BlockPos VERSION_MARKER = new BlockPos(1, -2, 0);
    /** Second-generation marker: kept from the earlier decoration pass. */
    private static final BlockPos DECOR_MARKER = new BlockPos(2, -2, 0);
    /** Third-generation marker: missing means the old tanks/decor must become the sealed labs. */
    private static final BlockPos LAYOUT_MARKER = new BlockPos(3, -2, 0);
    /** Fourth-generation marker and sole completion flag; missing means rebuild the rooms in glass. */
    private static final BlockPos GLASS_MARKER = new BlockPos(4, -2, 0);
    /** Fifth-generation marker: repairs a missing return portal in already-upgraded labs. */
    private static final BlockPos PORTAL_MARKER = new BlockPos(5, -2, 0);
    /** Sixth-generation marker: rebuilds the taller, non-portal glass towers. */
    private static final BlockPos LAYOUT2_MARKER = new BlockPos(6, -2, 0);
    /** Seventh-generation marker: aligns the inside pressure plate with the outside one. */
    private static final BlockPos PLATE_MARKER = new BlockPos(7, -2, 0);
    private static final int FLOOR_RADIUS = 48;
    private static final BlockPos SPAWN = new BlockPos(4, 2, 4);
    private static final String LAST = "powdercraft_void_portal_at";
    private static final String FROM = "powdercraft_void_from";
    private static final String FROM_X = "powdercraft_void_from_x";
    private static final String FROM_Y = "powdercraft_void_from_y";
    private static final String FROM_Z = "powdercraft_void_from_z";
    private static final long COOLDOWN = 60L;

    /**
     * Legacy tank footprints: x0, y0, z0, width, depth, height, divider.
     * Retained only to tear old labs down; nothing here is built any more.
     */
    private static final int[][] LEGACY_TANKS = {
            {-13, 1, -9, 10, 7, 4, 1},
            {2, 1, -9, 8, 7, 6, 0},
            {-2, 1, 3, 5, 5, 9, 0}
    };

    /**
     * Legacy decoration volumes, inclusive x0,y0,z0 - x1,y1,z1.
     * Retained only so old bulb stations, tube runs and bubble rails are erased.
     */
    private static final int[][] LEGACY_DECOR_BOXES = {
            {-13, 1, -1, -11, 5, 1},
            {5, 1, -1, 7, 5, 1},
            {10, 1, 3, 12, 5, 5},
            {-9, 1, -11, -1, 4, -11},
            {-13, 1, 2, -4, 4, 2},
            {3, 1, 2, 9, 4, 2},
            {-9, 1, 9, -2, 9, 11}
    };

    /**
     * The glass rooms. Columns are x0, z0, width, depth, roofY, doorX/hint.
     * Walls are clear containment glass, so the vanilla-glass portal cannot form from a lab shell.
     * Doors are placed on the longest wall and never in a corner; pressure plates are one block up.
     */
    private static final int[][] ENCLOSURES = {
            {-34, -28, 18, 3, 5, -27},  // long low north tube
            {-10, -32, 3, 18, 8, -10},  // tall north-south tube
            {10, -28, 12, 8, 6, 13},    // wide shallow north tank
            {22, -18, 4, 4, 15, 24},    // tall north-east tower
            {-30, -14, 9, 7, 12, -27},  // tall north-west rectangle
            {-34, 16, 10, 6, 7, -31},   // wide south-west rectangle
            {-20, 22, 4, 10, 9, -20},   // narrow south-west tube
            {-6, 18, 8, 7, 11, -5},     // tall south-centre rectangle
            {8, 18, 15, 3, 13, 12},     // long high south tube
            {8, 26, 4, 4, 15, 10}       // tall south-east tower
    };

    /** Removed 14-wide labs; retained only so old worlds clear their footprints on upgrade. */
    private static final int[][] LEGACY_ENCLOSURES = {
            {22, -18, 14, 3, 10, 25},
            {8, 26, 14, 5, 14, 12}
    };

    /** Perimeter lighting for the widened platform; none overlaps an enclosure or the portal. */
    private static final BlockPos[] LIGHTS = {
            new BlockPos(-32, 1, -32), new BlockPos(32, 1, -32),
            new BlockPos(-32, 1, 32), new BlockPos(32, 1, 32),
            new BlockPos(0, 1, -44), new BlockPos(44, 1, 0),
            new BlockPos(0, 1, 44), new BlockPos(-44, 1, 0)
    };

    private VoidLab() {}

    public static boolean isLab(ServerLevel level) {
        return level.dimension().equals(DIMENSION);
    }

    /**
     * Idempotent. The iron marker short-circuits everything; without it an existing island is
     * stripped in the old lab volumes and the glass-room volumes, then rebuilt. Older markers are
     * reasserted on rebuild and never gate generation.
     */
    public static void ensureGenerated(ServerLevel level) {
        if (level.getBlockState(GLASS_MARKER).is(Blocks.IRON_BLOCK)
                && level.getBlockState(LAYOUT2_MARKER).is(Blocks.IRON_BLOCK)) {
            // Older glass labs were built before the return portal was restored on upgrade.
            if (!level.getBlockState(PORTAL_MARKER).is(Blocks.IRON_BLOCK)) {
                exitPortal(level);
                level.setBlock(PORTAL_MARKER, Blocks.IRON_BLOCK.defaultBlockState(), 2);
            }
            if (!level.getBlockState(PLATE_MARKER).is(Blocks.IRON_BLOCK)) {
                // Rebuild only the tower volumes so the inside plate drops back to door height.
                clearEnclosures(level);
                buildEnclosures(level);
                level.setBlock(PLATE_MARKER, Blocks.IRON_BLOCK.defaultBlockState(), 2);
            }
            return;
        }

        BlockState floor = ModBlocks.CONTAINMENT_CASING.get().defaultBlockState();
        boolean generated = level.getBlockState(MARKER).is(Blocks.BEDROCK);

        if (generated) {
            // Keep y=0, the markers and the portal exactly where they are; clear only labs.
            clearLegacyStructures(level);
            clearEnclosures(level);
            widenFloor(level, floor);
            buildEnclosures(level);
            exitPortal(level);
            buildLights(level);
            markGenerated(level);
            return;
        }

        widenFloor(level, floor);
        level.setBlock(MARKER, Blocks.BEDROCK.defaultBlockState(), 2);
        buildEnclosures(level);
        exitPortal(level);
        buildLights(level);
        markGenerated(level);
    }

    private static void markGenerated(ServerLevel level) {
        level.setBlock(VERSION_MARKER, Blocks.DIAMOND_BLOCK.defaultBlockState(), 2);
        level.setBlock(DECOR_MARKER, Blocks.EMERALD_BLOCK.defaultBlockState(), 2);
        level.setBlock(LAYOUT_MARKER, Blocks.GOLD_BLOCK.defaultBlockState(), 2);
        level.setBlock(GLASS_MARKER, Blocks.IRON_BLOCK.defaultBlockState(), 2);
        level.setBlock(PORTAL_MARKER, Blocks.IRON_BLOCK.defaultBlockState(), 2);
        level.setBlock(LAYOUT2_MARKER, Blocks.IRON_BLOCK.defaultBlockState(), 2);
        level.setBlock(PLATE_MARKER, Blocks.IRON_BLOCK.defaultBlockState(), 2);
    }

    /** Grows the casing platform to radius 48; only y=0 is ever touched. */
    private static void widenFloor(ServerLevel level, BlockState floor) {
        int radius2 = FLOOR_RADIUS * FLOOR_RADIUS;
        for (int x = -FLOOR_RADIUS; x <= FLOOR_RADIUS; x++) {
            for (int z = -FLOOR_RADIUS; z <= FLOOR_RADIUS; z++) {
                if (x * x + z * z > radius2) continue;
                level.setBlock(new BlockPos(x, 0, z), floor, 2);
            }
        }
    }

    /** Erases the old three-tank and decoration layout; never touches the floor or markers. */
    private static void clearLegacyStructures(ServerLevel level) {
        for (int[] tank : LEGACY_TANKS) {
            int x0 = tank[0];
            int y0 = tank[1];
            int z0 = tank[2];
            int x1 = x0 + tank[3] - 1;
            int z1 = z0 + tank[4] - 1;
            int y1 = y0 + tank[5] + 1;
            clearBox(level, x0, y0, z0, x1, y1, z1);
        }
        for (int[] box : LEGACY_DECOR_BOXES) {
            clearBox(level, box[0], box[1], box[2], box[3], box[4], box[5]);
        }
    }

    /** Erases current and removed enclosures plus their aprons and roof margins. */
    private static void clearEnclosures(ServerLevel level) {
        clearLayout(level, ENCLOSURES);
        clearLayout(level, LEGACY_ENCLOSURES);
    }

    private static void clearLayout(ServerLevel level, int[][] layout) {
        for (int[] e : layout) {
            clearBox(level, e[0] - 2, 1, e[1] - 2,
                    e[0] + e[2] + 1, Math.max(e[4], 15) + 2, e[1] + e[3] + 2);
        }
    }

    /** Inclusive clearing helper. y is clamped to 1+ so the floor and markers are safe. */
    private static void clearBox(ServerLevel level, int x0, int y0, int z0,
                                 int x1, int y1, int z1) {
        BlockState air = Blocks.AIR.defaultBlockState();
        int startY = Math.max(1, y0);
        for (int x = x0; x <= x1; x++) {
            for (int y = startY; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    level.setBlock(new BlockPos(x, y, z), air, 2);
                }
            }
        }
    }

    /** Builds every sealed glass room from the shared layout table. */
    private static void buildEnclosures(ServerLevel level) {
        for (int[] e : ENCLOSURES) {
            enclosure(level, e[0], e[1], e[2], e[3], e[4], e[5]);
        }
    }

    /**
     * One sealed room: a clear containment-glass floor, rim walls and roof. Containment glass is
     * deliberately not vanilla glass, so these shells can never be ignited as osmium portals.
     * The two-high iron door always sits on the longest wall, away from corners, with a raised
     * pressure plate on each side. A sea lantern keeps the interior visible.
     */
    private static void enclosure(ServerLevel level, int x0, int z0, int width, int depth,
                                  int roofY, int doorX) {
        BlockState glass = ModBlocks.CONTAINMENT_GLASS.get().defaultBlockState();
        int x1 = x0 + width - 1;
        int z1 = z0 + depth - 1;

        // Closed clear-glass bottom at y=1.
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                level.setBlock(new BlockPos(x, 1, z), glass, 2);
            }
        }

        // Only the perimeter is glazed; the interior stays open and easy to read.
        for (int y = 2; y < roofY; y++) {
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    if (x == x0 || x == x1 || z == z0 || z == z1) {
                        level.setBlock(new BlockPos(x, y, z), glass, 2);
                    }
                }
            }
        }

        // Closed clear-glass roof.
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                level.setBlock(new BlockPos(x, roofY, z), glass, 2);
            }
        }

        level.setBlock(new BlockPos(x0 + 1, 2, z0 + 1),
                Blocks.SEA_LANTERN.defaultBlockState(), 2);

        boolean longSideIsX = width >= depth;
        Direction facing = longSideIsX ? Direction.SOUTH : Direction.WEST;
        BlockPos lower;
        if (longSideIsX) {
            int along = Math.max(x0 + 1, Math.min(doorX, x1 - 1));
            lower = new BlockPos(along, 2, z1);
        } else {
            int along = Math.max(z0 + 1, Math.min(z0 + depth / 2, z1 - 1));
            lower = new BlockPos(x0, 2, along);
        }
        BlockPos upper = lower.above();

        BlockState lowerDoor = Blocks.IRON_DOOR.defaultBlockState()
                .setValue(DoorBlock.FACING, facing)
                .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
        BlockState upperDoor = Blocks.IRON_DOOR.defaultBlockState()
                .setValue(DoorBlock.FACING, facing)
                .setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
        level.setBlock(lower, lowerDoor, 2);
        level.setBlock(upper, upperDoor, 2);

        // Both plates sit one block above the glass floor, level with the door's lower half.
        BlockPos outside = lower.relative(facing);
        BlockPos inside = lower.relative(facing.getOpposite());
        level.setBlock(outside.below(), glass, 2);
        level.setBlock(outside, Blocks.STONE_PRESSURE_PLATE.defaultBlockState(), 2);
        level.setBlock(inside.below(), glass, 2);
        level.setBlock(inside, Blocks.STONE_PRESSURE_PLATE.defaultBlockState(), 2);
    }

    /** Scaled lighting for the wider platform; called for fresh and upgraded labs. */
    private static void buildLights(ServerLevel level) {
        for (BlockPos p : LIGHTS) {
            level.setBlock(p, Blocks.SEA_LANTERN.defaultBlockState(), 2);
        }
    }

    private static void exitPortal(ServerLevel level) {
        BlockState frame = Blocks.GLASS.defaultBlockState();
        BlockState portal = ModBlocks.OSMIUM_PORTAL.get().defaultBlockState()
                .setValue(OsmiumPortalBlock.AXIS, net.minecraft.core.Direction.Axis.X);
        int z = 10;
        for (int x = -1; x <= 2; x++) {
            for (int y = 1; y <= 5; y++) {
                boolean edge = x == -1 || x == 2 || y == 1 || y == 5;
                level.setBlock(new BlockPos(x, y, z), edge ? frame : portal, 2);
            }
        }
    }

    /** Keeps a player who logs back in inside the void dimension on the island. */
    public static void keepPlayerOnIsland(ServerPlayer player, ServerLevel level) {
        if (!isLab(level)) return;
        if (player.getY() < -40 || Math.abs(player.getX()) > 48 || Math.abs(player.getZ()) > 48) {
            teleport(player, level, spawnPoint());
        }
    }

    /** Called when an entity stands in an active osmium portal. */
    public static void tryTeleport(ServerPlayer player, ServerLevel level) {
        CompoundTag data = player.getPersistentData();
        long now = level.getGameTime();
        if (data.getLong(LAST) + COOLDOWN > now) return;
        data.putLong(LAST, now);

        if (isLab(level)) {
            ResourceLocation returnId = ResourceLocation.tryParse(data.getString(FROM));
            ResourceKey<Level> returnKey = returnId == null ? Level.OVERWORLD
                    : ResourceKey.create(Registries.DIMENSION, returnId);
            ServerLevel dest = level.getServer().getLevel(returnKey);
            if (dest == null) dest = level.getServer().getLevel(Level.OVERWORLD);
            if (dest == null) return;

            Vec3 origin = new Vec3(data.getDouble(FROM_X), data.getDouble(FROM_Y), data.getDouble(FROM_Z));
            teleport(player, dest, origin);
            return;
        }

        ServerLevel dest = level.getServer().getLevel(DIMENSION);
        if (dest == null) return;
        ensureGenerated(dest);

        data.putString(FROM, level.dimension().location().toString());
        data.putDouble(FROM_X, player.getX());
        data.putDouble(FROM_Y, player.getY());
        data.putDouble(FROM_Z, player.getZ());
        teleport(player, dest, spawnPoint());
    }

    private static Vec3 spawnPoint() {
        return new Vec3(SPAWN.getX() + 0.5D, SPAWN.getY(), SPAWN.getZ() + 0.5D);
    }

    private static void teleport(ServerPlayer player, ServerLevel dest, Vec3 position) {
        ITeleporter teleporter = new ITeleporter() {
            @Override
            public PortalInfo getPortalInfo(Entity entity, ServerLevel level,
                                            Function<ServerLevel, PortalInfo> defaultPortalInfo) {
                return new PortalInfo(position, Vec3.ZERO, entity.getYRot(), entity.getXRot());
            }
        };
        player.changeDimension(dest, teleporter);
    }
}
