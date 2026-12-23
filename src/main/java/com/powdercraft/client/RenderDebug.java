package com.powdercraft.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;

import com.powdercraft.block.VoxelBlockEntity;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HashSet;

/**
 * TEMPORARY automatic render diagnostic for the tall-blob hole investigation.
 *
 * <p>The toggle lives in Options &gt; Controls (Powdercraft category, F8 by default)
 * and starts ON; there are no overlay buttons and no screenshot hotkey. While disabled
 * every hook returns after one boolean check.
 *
 * <p>A one-time {@code summary} report is written 30 s after the first field is drawn, so
 * a join/place/wait session always leaves a file with the current counters;
 * {@code hole}/{@code sync} reports follow whenever a real signal appears.
 *
 * <p>While enabled it watches each rendered field and writes a report to
 * {@code <game dir>/powdercraft-diag/reports/} when a likely visual hole or field
 * synchronization problem is detected:
 * <ul>
 *   <li>{@code hole}: a deferred field's drawn mesh is provably missing boundary voxels
 *       that exist in the simulation ({@code c != 0} where {@code builtC == 0} on the
 *       field's top row). This is a confirmed missing-geometry condition, not just a
 *       stale mesh.</li>
 *   <li>{@code sync}: many gap-risk pairs (a deferred field directly below a field
 *       rebuilt in the same frame) together with a large snapshot-epoch spread.</li>
 * </ul>
 * A plain deferred rebuild alone is never reported as a defect. Reports are throttled
 * by a per-signature cooldown and a session cap.
 *
 * <p>To remove the feature: delete this file, the {@code // DIAG} call sites in
 * {@link VoxelRenderer}, the key entry in {@link Keys}, its registration in
 * {@code ClientSetup}, the toggle handling in {@code ClientEvents}, and the lang line.
 */
public final class RenderDebug implements IGuiOverlay {
    private static final int MAX_REPORTS = 64;
    private static final long COOLDOWN_MS = 10_000L;
    private static final long MIN_GAP_MS = 1_000L;
    private static final int MAX_TABLE_LINES = 800;
    private static final int MAX_PAIR_LINES = 60;
    private static final int MAX_DEDUP_KEYS = 256;
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private static final DateTimeFormatter HUMAN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static boolean enabled = true;
    private static int reportsThisSession;
    private static long firstFieldMs;
    private static boolean summaryWritten;
    private static final HashMap<String, Long> lastReportMs = new HashMap<>();
    private static long lastReportAnyMs;

    // ---- per-frame field records (primitive arrays, reused; cleared each frame) ----
    private static int fieldCount;
    private static long[] fPos = new long[512];
    private static int[] fSim = new int[512];
    private static int[] fMesh = new int[512];
    private static int[] fFlags = new int[512]; // bit 1 = rebuilt this frame, bit 2 = deferred, plus SyncClassification bits
    private static int[] fMissingTop = new int[512];
    private static long[] fSyncTick = new long[512];
    private static long[] fSyncNano = new long[512];
    /** Field block entities of this frame (same-frame only; cleared at the next beginFrame). */
    private static VoxelBlockEntity[] fBe = new VoxelBlockEntity[512];
    /** First positive-direction neighbour index per field (-1 = none), for adjacency metrics. */
    private static int[] fUp = new int[512];
    private static int[] fEast = new int[512];
    private static int[] fSouth = new int[512];
    private static final HashMap<Long, Integer> posIndex = new HashMap<>();
    private static int adjacentEpochMismatch;    // differing sync ticks AND pending geometry
    private static int adjacentEpochMismatchAll; // differing sync ticks, regardless of staleness

    // ---- per-frame summary (also shown in the HUD indicator while enabled) ----
    private static int fieldsThisFrame;
    private static int staleMeshes;
    private static int maxVersionLag;
    private static int deferredFields;
    private static int adjacentPairs;
    private static int gapRiskPairs;
    private static int missingFields;
    private static int missingCells;
    private static int epochCount;
    private static long epochSpreadMs;
    private static int budgetKeepPct;

    private static final HashSet<Long> rebuiltSet = new HashSet<>();

    public RenderDebug() {}

    public static boolean isEnabled() {
        return enabled;
    }

    public static void toggle() {
        enabled = !enabled;
        if (enabled) {
            // Re-arm the one-time summary after a manual off/on cycle.
            firstFieldMs = 0L;
            summaryWritten = false;
        }
    }

    public static int reportsThisSession() {
        return reportsThisSession;
    }

    /** Called from VoxelRenderer.beginFrame(). */
    public static void beginFrame() {
        if (!enabled) return;
        if (fieldCount > 0) java.util.Arrays.fill(fBe, 0, fieldCount, null);
        fieldCount = 0;
        fieldsThisFrame = 0;
        staleMeshes = 0;
        maxVersionLag = 0;
        deferredFields = 0;
        adjacentPairs = 0;
        gapRiskPairs = 0;
        missingFields = 0;
        missingCells = 0;
        epochCount = 0;
        epochSpreadMs = 0L;
    }

    private static void ensure(int n) {
        if (n <= fPos.length) return;
        int cap = Math.max(n, fPos.length * 2);
        fPos = java.util.Arrays.copyOf(fPos, cap);
        fSim = java.util.Arrays.copyOf(fSim, cap);
        fMesh = java.util.Arrays.copyOf(fMesh, cap);
        fFlags = java.util.Arrays.copyOf(fFlags, cap);
        fMissingTop = java.util.Arrays.copyOf(fMissingTop, cap);
        fSyncTick = java.util.Arrays.copyOf(fSyncTick, cap);
        fSyncNano = java.util.Arrays.copyOf(fSyncNano, cap);
        fBe = java.util.Arrays.copyOf(fBe, cap);
        fUp = java.util.Arrays.copyOf(fUp, cap);
        fEast = java.util.Arrays.copyOf(fEast, cap);
        fSouth = java.util.Arrays.copyOf(fSouth, cap);
    }

    /**
     * One entry per rendered field, from VoxelRenderer.renderBody (a {@code // DIAG} call
     * site). {@code drawnVersion} is the shape version the drawn mesh represents.
     */
    public static void noteField(VoxelBlockEntity be, int drawnVersion, boolean rebuilt, boolean deferred,
                                 int staleFrames, boolean rebuiltLastFrame) {
        if (!enabled) return;
        ensure(fieldCount + 1);
        int k = fieldCount++;
        if (firstFieldMs == 0L) firstFieldMs = System.currentTimeMillis();
        fieldsThisFrame++;
        fBe[k] = be;
        fPos[k] = be.getBlockPos().asLong();
        fSim[k] = be.shapeVersion;
        fMesh[k] = drawnVersion;
        boolean stale = drawnVersion >= 0 && drawnVersion != be.shapeVersion;
        // Occupancy-vs-mesh comparison only where it decides a classification (bounded cost).
        boolean geometrySame = !(deferred || rebuiltLastFrame)
                || java.util.Arrays.equals(be.c, be.builtC);
        fFlags[k] = (rebuilt ? 1 : 0) | (deferred ? 2 : 0)
                | SyncClassification.classifyMesh(stale, deferred, geometrySame, staleFrames, rebuiltLastFrame);
        fMissingTop[k] = 0; // arrays are reused across frames: clear the previous frame's value
        fSyncTick[k] = be.lastSyncTime;
        fSyncNano[k] = be.lastSyncNano;
        if (deferred) deferredFields++;
        if (drawnVersion >= 0 && drawnVersion != be.shapeVersion) {
            staleMeshes++;
            maxVersionLag = Math.max(maxVersionLag, be.shapeVersion - drawnVersion);
        }
        // Confirmed missing geometry: the deferred mesh predates cells that exist now.
        // Only the top row is compared (the boundary a falling body crosses); top-row
        // cells are never interior-culled, so a miss here is really undrawn.
        if (deferred && drawnVersion >= 0) {
            int missing = VoxelRenderer.missingTopCells(be);
            fMissingTop[k] = missing;
            if (missing > 0) {
                missingFields++;
                missingCells += missing;
            }
        }
    }

    // ------------------------------------------------------------ frame analysis + reports

    /** Called at the end of the HUD overlay draw: the frame's records are complete here. */
    private static void analyse(Minecraft mc) {
        if (!enabled || fieldCount == 0) return;
        budgetKeepPct = Math.round(VoxelRenderer.budgetKeepPercent());
        // Adjacency: deferred fields face-adjacent to a field rebuilt this frame, and the
        // directional gap-risk subset (deferred field directly below a rebuilt field).
        rebuiltSet.clear();
        for (int k = 0; k < fieldCount; k++) if ((fFlags[k] & 1) != 0) rebuiltSet.add(fPos[k]);
        long worstHolePos = 0L;
        int worstHoleMissing = 0;
        long firstGapRiskPos = 0L;
        int gapRisk = 0;
        for (int k = 0; k < fieldCount; k++) {
            if ((fFlags[k] & 2) == 0) continue;
            BlockPos pos = BlockPos.of(fPos[k]);
            boolean adjacent = false;
            for (int d = 0; d < 6 && !adjacent; d++) adjacent = rebuiltSet.contains(neighbour(pos, d).asLong());
            if (adjacent) adjacentPairs++;
            if (rebuiltSet.contains(pos.above().asLong())) {
                gapRisk++;
                if (firstGapRiskPos == 0L) firstGapRiskPos = fPos[k];
            }
            if (fMissingTop[k] > worstHoleMissing) {
                worstHoleMissing = fMissingTop[k];
                worstHolePos = fPos[k];
            }
        }
        gapRiskPairs = gapRisk;
        // Snapshot epochs: distinct last-sync game ticks and receipt-time spread.
        var ticks = new HashSet<Long>();
        long oldest = Long.MAX_VALUE, newest = Long.MIN_VALUE;
        for (int k = 0; k < fieldCount; k++) {
            if (fSyncTick[k] > 0L) ticks.add(fSyncTick[k]);
            long n = fSyncNano[k];
            if (n > 0L) {
                if (n < oldest) oldest = n;
                if (n > newest) newest = n;
            }
        }
        epochCount = ticks.size();
        epochSpreadMs = newest >= oldest && oldest != Long.MAX_VALUE ? (newest - oldest) / 1_000_000L : 0L;

        // Adjacent-field snapshot coherence: each face-adjacent pair counted once. A pair
        // with different applied sync ticks only matters when one side has pending geometry
        // (otherwise the older snapshot is simply an unchanged sleeping field).
        posIndex.clear();
        for (int k = 0; k < fieldCount; k++) posIndex.put(fPos[k], k);
        adjacentEpochMismatch = 0;
        adjacentEpochMismatchAll = 0;
        for (int k = 0; k < fieldCount; k++) {
            BlockPos p = BlockPos.of(fPos[k]);
            epochPair(p.east(), k);
            epochPair(p.above(), k);
            epochPair(p.south(), k);
        }

        if (missingFields > 0) {
            report(mc, "hole", worstHolePos);
        } else if (gapRiskPairs >= 8 && epochSpreadMs >= 500L) {
            report(mc, "sync", firstGapRiskPos);
        }
        // One-time summary 30 s in: a join/place/wait session always leaves a report, even
        // when nothing was confirmed wrong (the counters are the result).
        if (!summaryWritten && firstFieldMs != 0L && System.currentTimeMillis() - firstFieldMs >= 30_000L) {
            summaryWritten = report(mc, "summary", fPos[0]);
        }
    }

    /** Counts one adjacent pair's epoch relation (called once per pair, positive directions). */
    private static void epochPair(BlockPos n, int k) {
        Integer j = posIndex.get(n.asLong());
        if (j == null) return;
        if (fSyncTick[j] == fSyncTick[k]) return;
        adjacentEpochMismatchAll++;
        boolean pending = (fFlags[k] & 2) != 0 || (fFlags[j] & 2) != 0
                || fMissingTop[k] > 0 || fMissingTop[j] > 0
                || (fMesh[k] >= 0 && fMesh[k] != fSim[k])
                || (fMesh[j] >= 0 && fMesh[j] != fSim[j]);
        if (pending) adjacentEpochMismatch++;
    }

    private static BlockPos neighbour(BlockPos pos, int d) {        return switch (d) {
            case 0 -> pos.east();
            case 1 -> pos.west();
            case 2 -> pos.above();
            case 3 -> pos.below();
            case 4 -> pos.south();
            default -> pos.north();
        };
    }

    /** Writes a throttled report; returns true when the file was actually written. */
    private static boolean report(Minecraft mc, String kind, long triggerPos) {
        if (reportsThisSession >= MAX_REPORTS) return false;
        long now = System.currentTimeMillis();
        if (lastReportAnyMs != 0L && now - lastReportAnyMs < MIN_GAP_MS) return false;
        BlockPos pos = BlockPos.of(triggerPos);
        String signature = kind + ":" + (pos.getX() >> 4) + ":" + (pos.getY() >> 4) + ":" + (pos.getZ() >> 4);
        Long last = lastReportMs.get(signature);
        if (last != null && now - last < COOLDOWN_MS) return false;
        if (lastReportMs.size() >= MAX_DEDUP_KEYS) lastReportMs.clear();
        lastReportMs.put(signature, now);
        lastReportAnyMs = now;
        reportsThisSession++;

        String text = buildReport(mc, kind, pos);
        File dir = new File(mc.gameDirectory, "powdercraft-diag/reports");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        String name = "pc-report_" + kind + "_" + LocalDateTime.now().format(STAMP) + ".txt";
        try {
            Files.writeString(new File(dir, name).toPath(), text);
        } catch (IOException ignored) {
            return false;
        }
        return true;
    }

    private static String buildReport(Minecraft mc, String kind, BlockPos trigger) {
        BlockPos player = mc.player != null ? mc.player.blockPosition() : trigger;
        StringBuilder s = new StringBuilder(1 << 16);
        s.append("PowderCraft render diagnostic report\n");
        s.append("kind: ").append(kind).append('\n');
        s.append("time: ").append(LocalDateTime.now().format(HUMAN)).append('\n');
        s.append("world position: ").append(player.toShortString())
                .append("   trigger field: ").append(trigger.toShortString()).append('\n');
        s.append("reason: ");
        if (kind.equals("hole")) {
            s.append("confirmed missing geometry - ").append(missingFields)
                    .append(" deferred mesh(es) lack ").append(missingCells)
                    .append(" boundary voxels that exist in the simulation (c!=0, builtC==0 on the top row)\n");
        } else if (kind.equals("summary")) {
            s.append("periodic summary 30 s after the first field was drawn - no defect is implied; ")
                    .append(missingFields > 0 ? "a hole was also present this frame"
                            : "no confirmed hole in this frame").append('\n');
        } else {
            s.append("field synchronization suspicion - ").append(gapRiskPairs)
                    .append(" gap-risk pairs (deferred field directly below a rebuilt field) with a ")
                    .append(epochSpreadMs).append(" ms snapshot receipt spread across ")
                    .append(epochCount).append(" distinct sync ticks\n");
        }
        s.append('\n').append("frame summary\n");
        s.append("  fields drawn: ").append(fieldsThisFrame).append('\n');
        s.append("  stale meshes: ").append(staleMeshes).append(" (max version lag ").append(maxVersionLag).append(")\n");
        s.append("  deferred rebuilds: ").append(VoxelRenderer.frameDeferredRebuilds).append('\n');
        s.append("  rebuilt this frame: ").append(VoxelRenderer.frameRebuilds).append('\n');
        s.append("  adjacent rebuilt/deferred: ").append(adjacentPairs).append('\n');
        s.append("  gap-risk pairs (deferred below rebuilt): ").append(gapRiskPairs).append('\n');
        s.append("  confirmed missing boundary geometry: ").append(missingFields)
                .append(" field(s), ").append(missingCells).append(" cell(s)\n");
        s.append("  snapshot receipt spread (informational - idle unchanged fields count too): ")
                .append(epochCount).append(" distinct ticks, ").append(epochSpreadMs).append(" ms\n");
        s.append("  adjacent epoch mismatches: ").append(adjacentEpochMismatchAll)
                .append(" (with pending geometry: ").append(adjacentEpochMismatch).append(")\n");
        s.append("  global quad budget keep: ").append(budgetKeepPct).append("% (raw ")
                .append(VoxelRenderer.rawQuadsLastFrame()).append(" / budget ")
                .append(VoxelRenderer.drawBudgetQuads()).append(")\n");
        s.append("  LOD masks: ").append(VoxelRenderer.masksCalculated).append(" calculated, ")
                .append(VoxelRenderer.masksReused).append(" reused, ")
                .append(String.format(java.util.Locale.ROOT, "%.2f ms", VoxelRenderer.maskCalcNs / 1.0E6))
                .append("; fields needing LOD: ").append(VoxelRenderer.fieldsRequiringLod).append('\n');
        s.append("  rebuild (mesh construction) time: ")
                .append(String.format(java.util.Locale.ROOT, "%.2f ms", VoxelRenderer.frameRebuildNs / 1.0E6))
                .append("; oldest deferred mesh age: ").append(VoxelRenderer.oldestStaleMs())
                .append(" ms; backlog: ").append(VoxelRenderer.frameDeferredRebuilds)
                .append(" deferred field(s)\n");
        s.append("  fields that slept with unsynced changes (now flushed before sleep): ")
                .append(VoxelBlockEntity.sleptDirty).append('\n');
        s.append("  frame: ").append(VoxelRenderer.frameRebuilds).append(" rebuilt, ")
                .append(VoxelRenderer.frameDeferredRebuilds).append(" deferred, render ")
                .append(String.format(java.util.Locale.ROOT, "%.2f ms", VoxelRenderer.frameRenderNs / 1.0E6))
                .append(", FPS ").append(mc.getFps()).append('\n');
        s.append("  render mode overrides: none\n");

        // Worst hole fields and the gap-risk neighbour pairs: the actual cause evidence.
        s.append('\n').append("gap-risk neighbours (deferred field below rebuilt field)\n");
        int pairs = 0;
        for (int k = 0; k < fieldCount && pairs < MAX_PAIR_LINES; k++) {
            if ((fFlags[k] & 2) == 0) continue;
            BlockPos p = BlockPos.of(fPos[k]);
            int u = upRebuilt(p);
            if (u < 0) continue;
            s.append("  D ").append(p.toShortString())
                    .append(" sim=").append(fSim[k]).append(" mesh=").append(fMesh[k])
                    .append(" missingTop=").append(fMissingTop[k])
                    .append(" syncTick=").append(fSyncTick[k])
                    .append("  <-  U ").append(BlockPos.of(fPos[u]).toShortString())
                    .append(" sim=").append(fSim[u]).append(" mesh=").append(fMesh[u])
                    .append((fFlags[u] & 1) != 0 ? " rebuilt" : "").append('\n');
            pairs++;
        }
        if (pairs == 0) s.append("  (none this frame)\n");

        // Per-field classification. Authoritative server state is compared only when it is
        // safely readable in-process (singleplayer); a remote server reports n/a instead.
        net.minecraft.world.level.Level serverLevel = null;
        if (mc.getSingleplayerServer() != null && mc.level != null) {
            serverLevel = mc.getSingleplayerServer().getLevel(mc.level.dimension());
        }
        int oldUnchanged = 0, serverAhead = 0, clientDiverged = 0, meshStale = 0, meshMissing = 0;
        int deferredValid = 0, deferredOutdated = 0, queuedLong = 0, reinvalidated = 0, versionWrong = 0;
        long nowNano = System.nanoTime();
        for (int k = 0; k < fieldCount; k++) {
            VoxelBlockEntity be = fBe[k];
            if (be == null) continue;
            VoxelBlockEntity sbe = serverField(serverLevel, BlockPos.of(fPos[k]));
            boolean boundaryDiffers = false;
            if (sbe != null && sbe.c.length == be.c.length) {
                int sn = be.simN();
                for (int x = 0; x < sn && !boundaryDiffers; x++) {
                    for (int z = 0; z < sn && !boundaryDiffers; z++) {
                        int i = be.idx(x, sn - 1, z);
                        boundaryDiffers = (sbe.c[i] != 0) != (be.c[i] != 0);
                    }
                }
            }
            long ageMs = fSyncNano[k] > 0L ? Math.max(0L, (nowNano - fSyncNano[k]) / 1_000_000L) : 0L;
            int flags = SyncClassification.classify(sbe != null, boundaryDiffers,
                    sbe != null ? sbe.shapeVersion : 0, fSim[k], fMesh[k], fMissingTop[k], ageMs);
            if ((flags & SyncClassification.OLD_UNCHANGED) != 0) oldUnchanged++;
            if ((flags & SyncClassification.SERVER_AHEAD) != 0) serverAhead++;
            if ((flags & SyncClassification.CLIENT_DIVERGED) != 0) clientDiverged++;
            if ((flags & SyncClassification.MESH_STALE) != 0) meshStale++;
            if ((flags & SyncClassification.MESH_MISSING) != 0) meshMissing++;
            if ((fFlags[k] & SyncClassification.DEFERRED_VISUALLY_VALID) != 0) deferredValid++;
            if ((fFlags[k] & SyncClassification.DEFERRED_GEOMETRICALLY_OUTDATED) != 0) deferredOutdated++;
            if ((fFlags[k] & SyncClassification.QUEUED_NOT_ADMITTED) != 0) queuedLong++;
            if ((fFlags[k] & SyncClassification.REBUILT_THEN_INVALIDATED) != 0) reinvalidated++;
            if ((fFlags[k] & SyncClassification.VERSION_CURRENT_GEOMETRY_WRONG) != 0) versionWrong++;
        }
        s.append('\n').append("classification (").append(fieldCount).append(" fields; server state ")
                .append(serverLevel != null ? "readable" : "not readable (remote/multiplayer)")
                .append(")\n");
        s.append("  old but unchanged snapshot: ").append(oldUnchanged).append('\n');
        s.append("  server ahead of client snapshot: ").append(serverAhead).append('\n');
        s.append("  client content differs from server at boundary: ").append(clientDiverged).append('\n');
        s.append("  mesh stale vs client voxel state: ").append(meshStale).append('\n');
        s.append("  mesh missing geometry that exists in client state: ").append(meshMissing).append('\n');
        s.append("  deferred but still visually valid: ").append(deferredValid).append('\n');
        s.append("  deferred and geometrically outdated: ").append(deferredOutdated).append('\n');
        s.append("  queued but not admitted (> ").append(SyncClassification.QUEUED_FRAMES)
                .append(" frames): ").append(queuedLong).append('\n');
        s.append("  rebuilt then immediately invalidated: ").append(reinvalidated).append('\n');
        s.append("  mesh version current but geometry wrong: ").append(versionWrong).append('\n');
        s.append("  wasted rebuilds skipped this frame (occupancy already valid): ")
                .append(VoxelRenderer.skippedValidRebuilds).append('\n');

        // Missing-geometry detail per voxel: server / client / mesh occupancy plus versions,
        // so the report shows which stage first loses or delays the voxel.
        s.append('\n').append("missing-geometry detail (first fields and cells)\n");
        int detailFields = 0;
        for (int k = 0; k < fieldCount && detailFields < 8; k++) {
            if (fMissingTop[k] <= 0 || fBe[k] == null) continue;
            detailFields++;
            VoxelBlockEntity be = fBe[k];
            VoxelBlockEntity sbe = serverField(serverLevel, BlockPos.of(fPos[k]));
            BlockPos base = BlockPos.of(fPos[k]);
            s.append("  field ").append(base.toShortString())
                    .append(" simV=").append(fSim[k]).append(" meshV=").append(fMesh[k])
                    .append(" serverV=").append(sbe != null ? sbe.shapeVersion : -1)
                    .append(" full=").append(be.receivedFullSnapshot() ? 1 : 0).append('\n');
            int sn = be.simN();
            int shown = 0;
            for (int x = 0; x < sn && shown < 8; x++) {
                for (int z = 0; z < sn && shown < 8; z++) {
                    int i = be.idx(x, sn - 1, z);
                    if (be.c[i] == 0 || be.builtC[i] != 0) continue;
                    s.append("    cell ").append(base.getX() * sn + x).append(',')
                            .append(base.getY() * sn + sn - 1).append(',')
                            .append(base.getZ() * sn + z)
                            .append(" server=").append(sbe != null ? (sbe.c[i] != 0 ? 1 : 0) : -1)
                            .append(" client=").append(be.c[i] != 0 ? 1 : 0)
                            .append(" mesh=").append(be.builtC[i] != 0 ? 1 : 0).append('\n');
                    shown++;
                }
            }
        }

        s.append('\n').append("per-field table (").append(fieldCount).append(" fields, capped at ")
                .append(MAX_TABLE_LINES).append(")\n");
        int lines = Math.min(fieldCount, MAX_TABLE_LINES);
        for (int k = 0; k < lines; k++) {
            s.append("  ").append(BlockPos.of(fPos[k]).toShortString())
                    .append(" sim=").append(fSim[k]).append(" mesh=").append(fMesh[k])
                    .append((fFlags[k] & 2) != 0 ? " DEFERRED" : (fFlags[k] & 1) != 0 ? " rebuilt" : "")
                    .append(fMissingTop[k] > 0 ? " missingTop=" + fMissingTop[k] : "")
                    .append(" syncTick=").append(fSyncTick[k]).append('\n');
        }
        if (fieldCount > lines) s.append("  ... ").append(fieldCount - lines).append(" more fields omitted\n");
        return s.toString();
    }

    private static VoxelBlockEntity serverField(net.minecraft.world.level.Level serverLevel, BlockPos pos) {
        if (serverLevel == null) return null;
        return serverLevel.getBlockEntity(pos) instanceof VoxelBlockEntity v ? v : null;
    }

    private static int upRebuilt(BlockPos pos) {
        for (int k = 0; k < fieldCount; k++) {
            if (fPos[k] == pos.above().asLong() && (fFlags[k] & 1) != 0) return k;
        }
        return -1;
    }

    // ------------------------------------------------------------ HUD indicator

    @Override
    public void render(ForgeGui gui, GuiGraphics g, float partialTick, int screenWidth, int screenHeight) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui) return;
        int y = screenHeight - 12;
        if (!enabled) {
            g.drawString(mc.font, "diag OFF", 4, y, 0xFF808080, true);
            return;
        }
        analyse(mc);
        g.drawString(mc.font, "diag ON  reports " + reportsThisSession, 4, y,
                reportsThisSession > 0 ? 0xFFFFC040 : 0xFF7CFF9A, true);
        g.drawString(mc.font, "stale " + staleMeshes + " (oldest " + VoxelRenderer.oldestStaleMs()
                        + " ms)  gap-risk " + gapRiskPairs
                        + "  adj-mismatch " + adjacentEpochMismatch
                        + "  keep " + budgetKeepPct + "%",
                4, y - 10, 0xFF7CFF9A, true);
        g.drawString(mc.font, "lod " + VoxelRenderer.fieldsRequiringLod
                        + "  mask " + VoxelRenderer.masksCalculated + "/" + VoxelRenderer.masksReused
                        + "  " + (VoxelRenderer.maskCalcNs / 1_000_000.0) + " ms",
                4, y - 20, 0xFF7CFF9A, true);
    }
}
