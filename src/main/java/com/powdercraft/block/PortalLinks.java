package com.powdercraft.block;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;

/**
 * Persistent portal links, one instance per dimension. Keeping them in world data (instead of a
 * static map) is what makes a portal pair survive a save/load, and it keeps the orb's facing fixed
 * no matter how many times new portal voxels are sprayed.
 */
public final class PortalLinks extends SavedData {
    private static final String DATA_NAME = "powdercraft_portals";

    BlockPos orange;
    BlockPos blue;
    Direction orangeFace = Direction.NORTH;
    Direction blueFace = Direction.NORTH;

    /** Transient orb-centroid cache (never saved): portal geometry changes are rare. */
    record OrbKey(BlockPos pos, int id) {}
    final Map<OrbKey, Vec3> centreCache = new HashMap<>();
    final Map<OrbKey, Long> centreStamp = new HashMap<>();

    private PortalLinks() {}

    static PortalLinks get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(PortalLinks::load, PortalLinks::new, DATA_NAME);
    }

    private static PortalLinks load(CompoundTag tag) {
        PortalLinks links = new PortalLinks();
        if (tag.contains("Orange")) {
            links.orange = BlockPos.of(tag.getLong("Orange"));
            links.orangeFace = Direction.from3DDataValue(tag.getByte("OrangeFace"));
        }
        if (tag.contains("Blue")) {
            links.blue = BlockPos.of(tag.getLong("Blue"));
            links.blueFace = Direction.from3DDataValue(tag.getByte("BlueFace"));
        }
        return links;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        if (orange != null) {
            tag.putLong("Orange", orange.asLong());
            tag.putByte("OrangeFace", (byte) orangeFace.get3DDataValue());
        }
        if (blue != null) {
            tag.putLong("Blue", blue.asLong());
            tag.putByte("BlueFace", (byte) blueFace.get3DDataValue());
        }
        return tag;
    }
}
