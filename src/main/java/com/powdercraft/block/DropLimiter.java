package com.powdercraft.block;

import com.powdercraft.PowderConfig;
import net.minecraft.world.level.Level;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Cheap, allocation-free cap on reaction item drops. This is the "drop cap": no matter how large a
 * chain reaction gets, a level can only spawn a handful of item entities per tick and a few dozen
 * per second. That keeps big lava/acid scenes from turning into an item-entity lag bomb.
 */
public final class DropLimiter {

    private static final Map<Level, long[]> STATE = new WeakHashMap<>();

    private DropLimiter() {}

    /** @return true if the caller may spawn one more reaction drop. */
    public static boolean allow(Level level) {
        if (level == null) return false;
        long now = level.getGameTime();
        long[] s = STATE.computeIfAbsent(level, k -> new long[]{-1L, 0L, 0L, 0L});
        if (s[0] != now) {
            s[0] = now;
            s[1] = 0L;
        }
        if (s[2] == 0L || now - s[2] >= 20L) {
            s[2] = now;
            s[3] = 0L;
        }
        int perTick = PowderConfig.MAX_DROPS_PER_TICK.get();
        int perSecond = PowderConfig.MAX_DROPS_PER_SECOND.get();
        if (perTick <= 0 || perSecond <= 0) return false;
        if (s[1] >= perTick || s[3] >= perSecond) return false;
        s[1]++;
        s[3]++;
        return true;
    }
}
