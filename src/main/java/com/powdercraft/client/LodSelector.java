package com.powdercraft.client;

/**
 * Budget-thinned voxel selection for the loose-field draw loop: exterior (surface)
 * voxels are kept before interior ones, so when the global quad budget forces LOD
 * degradation the silhouettes, thin plates and boundary rows survive and only the
 * hidden interior thins out. Pure and deterministic - the same inputs always select
 * the same subset - and independent of Minecraft, so it is unit-testable.
 */
public final class LodSelector {
    private LodSelector() {}

    /**
     * Chooses up to {@code samples} slot indices out of {@code count}, preferring slots
     * whose {@code surface} flag is non-zero. Writes the chosen slots into {@code out}
     * (ascending) and returns how many were written. Never writes more than
     * {@code min(samples, count)} entries and never duplicates a slot.
     *
     * @param surface per-slot mask: non-zero means the voxel has at least one exposed
     *                face (a silhouette/surface voxel worth keeping)
     * @param seed    per-field mix so different fields thin different voxels
     */
    public static int select(byte[] surface, int count, int samples, long seed, int[] out) {
        if (count <= 0 || samples <= 0) return 0;
        if (samples >= count) {
            for (int i = 0; i < count; i++) out[i] = i;
            return count;
        }
        int surf = 0;
        for (int i = 0; i < count; i++) if (surface[i] != 0) surf++;
        int k = 0;
        if (surf > 0) {
            if (surf <= samples) {
                // Every exterior voxel survives; the interior fills the rest.
                for (int i = 0; i < count && k < samples; i++) if (surface[i] != 0) out[k++] = i;
            } else {
                // Exterior alone exceeds the budget: thin it by hash threshold, top up once.
                long limit = (long) (((double) samples / surf) * 0x80000000L);
                if (limit < 1L) limit = 1L;
                k = fill(surface, count, seed, true, 0L, limit, out, k, samples);
                if (k < samples) k = fill(surface, count, seed, true, limit, limit << 1, out, k, samples);
                if (k == 0) {
                    // Pathological rounding: never drop the whole exterior, take the first few.
                    for (int i = 0; i < count && k < samples; i++) if (surface[i] != 0) out[k++] = i;
                }
            }
        }
        if (k < samples) {
            int interior = count - surf;
            if (interior > 0) {
                long limit = (long) (((double) (samples - k) / interior) * 0x80000000L);
                if (limit < 1L) limit = 1L;
                k = fill(surface, count, seed, false, 0L, limit, out, k, samples);
            }
        }
        return k;
    }

    /**
     * Scans slots in order, appending those whose surface flag matches {@code want} and
     * whose hash falls in {@code [h0, h1)}, until {@code max} entries are written.
     */
    private static int fill(byte[] surface, int count, long seed, boolean want,
                            long h0, long h1, int[] out, int k, int max) {
        for (int i = 0; i < count && k < max; i++) {
            if ((surface[i] != 0) != want) continue;
            long h = pick(seed, i) & 0x7FFFFFFFL;
            if (h >= h0 && h < h1) out[k++] = i;
        }
        return k;
    }

    /** Deterministic 31-bit mix (same family as the renderer's sampling hash). */
    static long pick(long seed, int j) {
        long h = seed ^ ((j + 1L) * 0x5BD1E995L);
        h ^= h >>> 15;
        h *= 0x5BD1E995L;
        h ^= h >>> 13;
        return h & 0x7FFFFFFFL;
    }
}
