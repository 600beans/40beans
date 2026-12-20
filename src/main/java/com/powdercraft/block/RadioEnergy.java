package com.powdercraft.block;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight per-position energy store for world-space radioactive blocks.
 * Voxel chambers use {@code exposure[]} instead; this covers placeable element blocks.
 *
 * <p>Entries carry the tick they were last written, and anything untouched for a few minutes is
 * evicted, so a long-lived world cannot slowly fill this map.</p>
 */
public final class RadioEnergy {
    /** Hard cap on live entries. */
    private static final int MAX_ENTRIES = 4096;
    /** Entries not touched for this many ticks (about 3 minutes) are dropped. */
    private static final long TTL_TICKS = 3600L;

    private static final Map<Long, Entry> STORE = new ConcurrentHashMap<>();

    private record Entry(int charge, long tick) {}

    private RadioEnergy() {}

    private static long key(ServerLevel level, BlockPos pos) {
        ResourceKey<Level> dim = level.dimension();
        int dh = dim.location().hashCode();
        return (long) dh << 48 ^ pos.asLong();
    }

    public static int get(ServerLevel level, BlockPos pos) {
        Entry e = STORE.get(key(level, pos));
        return e == null ? 0 : e.charge();
    }

    public static int add(ServerLevel level, BlockPos pos, int amount) {
        long k = key(level, pos);
        long now = level.getGameTime();
        Entry old = STORE.get(k);
        int v = Math.min(255, (old == null ? 0 : old.charge()) + amount);
        STORE.put(k, new Entry(v, now));
        trim(level);
        return v;
    }

    public static void clear(ServerLevel level, BlockPos pos) {
        STORE.remove(key(level, pos));
    }

    /** Evicts stale entries, and everything at all if the map somehow grows past the cap. */
    private static void trim(ServerLevel level) {
        long now = level.getGameTime();
        if (STORE.size() > 512) {
            Iterator<Map.Entry<Long, Entry>> it = STORE.entrySet().iterator();
            while (it.hasNext()) {
                if (now - it.next().getValue().tick() > TTL_TICKS) it.remove();
            }
        }
        if (STORE.size() > MAX_ENTRIES) {
            Iterator<Map.Entry<Long, Entry>> it = STORE.entrySet().iterator();
            int n = 0;
            while (it.hasNext() && n < MAX_ENTRIES / 2) {
                it.next();
                it.remove();
                n++;
            }
        }
    }

    /** Kept for callers that used the old name. */
    public static void trimIfHuge() {
        if (STORE.size() > MAX_ENTRIES) {
            Iterator<Map.Entry<Long, Entry>> it = STORE.entrySet().iterator();
            int n = 0;
            while (it.hasNext() && n < MAX_ENTRIES / 2) {
                it.next();
                it.remove();
                n++;
            }
        }
    }
}
