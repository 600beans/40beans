# Render plan: CPU-side vertex cache for voxel fields

Status: design only. No GL path changes. The retained VertexBuffer / drawWithShader path stays
disabled (AMD driver crashes under Embeddium).

## Goal

At the current cost (~60 ns per emitted vertex, 64 ms/frame at 267k quads in a stress scene),
the CPU work is dominated by re-emitting geometry that did not change. Keep each field's
static-slot vertices in a reusable CPU array in the field's local space, rebuild only when
`shapeVersion` / `colorVersion` change, and per frame only translate by the camera offset and
bulk-copy into the vanilla batch.

## Why it is not a drop-in

Constraints found in `VoxelRenderer.render()`:

1. **Pose matrix.** Vertices are emitted through the current `PoseStack` matrix (`m = pose.last().pose()`),
   which includes the field render offset. A cached array must store pre-matrix local coordinates,
   and the copy step must apply the matrix (or at least the translation) - a pure bulk copy only
   works if the matrix is a translation, which it is per field (`pose.translate(renderOffset)`),
   but the camera-relative origin below changes every frame.
2. **Camera-relative origin.** Emission subtracts `camX/camY/camZ` (camera position minus block
   position), and the billboard basis (`RIGHT/UP/FORWARD`, `FRAME_WX/WY/WZ`, `FRAME_C0`) is
   recomputed from the camera every field. Camera-facing quads are therefore camera-dependent
   and cannot be cached as final vertices; the cached form has to be per-voxel data (cell,
   colour, faces) plus cheap per-frame quad generation, or a translation-only cache for
   axis-aligned cube faces.
3. **Time-dependent colours.** GRAVITY shimmer (`wellTime`), dynamic colours (`dynTick`),
   rainbow animation, heat shimmer, liquid sheen and life-based dissolve all change without
   `colorVersion` changing. The cache key must include a time bucket or those paths must stay
   uncached.
4. **Motion smoothing.** `offX/offY/offZ` and `fracY` shift per voxel every frame; cached
   vertices would need the offset applied at copy time.
5. **Mirror pass.** `MirrorPass.addVoxel(be, i)` re-renders the same voxels from a mirrored
   camera - a second cache key (or the mirror must keep the uncached path).
6. **Light/overlay.** Emission passes normal (and in other renderers light/overlay) values per
   vertex; anything cached must carry them or re-apply them on copy.
7. **LOD sampling and culling.** `step/perm/start` pick a subset per frame from the global
   budget, and per-voxel culling (behind camera, > 128 blocks) changes with the camera, so the
   cached set cannot be assumed drawn every frame.
8. **Secondary leak pixels.** `cache.small` emits an extra billboard set with its own colour
   animation.

## Shape of the design

- Per field keep `float[] staticVerts` (x,y,z,rgba per vertex) for slots with `dynSlot == false`,
  built in field-local 1/16 space (no camera, no matrix).
- Rebuild on `shapeVersion` or `colorVersion` change only (the existing version counters), plus
  a time bucket for animated colours.
- Per frame: compute the field translation (block pos + render offset - camera), then copy each
  cached vertex with `+tx +ty +tz` into the batch. This is a tight add-and-append loop, far
  cheaper than the current per-voxel branches.
- Dynamic slots (redstone, moving matter) keep the existing immediate path.
- The mirror pass keys on (field, mirrored) and may stay uncached at first.

## Simpler wins first (lower risk than the cache)

- Distance LOD: the LOD subset exists but is disabled at the full-smooth tier. A milder step
  capped at far distances would cut quads without popping up close.
- Sub-pixel culling: skip voxels whose projected size is below one pixel (screen-space test per
  voxel is cheap compared to emitting four vertices).
- Cheaper emit: hoist `be.simN()` (already `sn2`), avoid repeated `Voxels.kind(id)` lookups, keep
  the per-voxel cull before any colour work, and avoid recomputing `CREATURE_OFF` for
  non-creatures (currently written for every voxel).
- Colour: skip `fastColor` when the colour key is unchanged (already done for dynamic slots;
  extend to GRAVITY shimmer by caching on a time bucket).
- Batch: emit all static wall faces through the existing greedy merge (already done) and extend
  greedy merging to coplanar billboard runs when the colour matches exactly.
