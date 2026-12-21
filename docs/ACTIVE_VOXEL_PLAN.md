# Active-voxel worklist design (investigation, not implemented)

Status: design only. No code changed. Rendering, scheduler budgets and sleep rules are out of scope.

## 1. Every reason a voxel can become eligible

Movement / fall
- Gravity: any loose voxel with an empty or lighter cell below (checked every pass, unconditionally).
- Stored motion: `fallVel != 0` or `fallFrac != 0` - the voxel will move on the next pass.
- Diagonal slide: blocked below and a passable corner (friction/heading rolls decide).
- Liquid plunge: heavy liquids / molten metals get a higher terminal step.
- Column cohesion: `passMoved` of the same element below caps the move.

Pressure / air
- `push(id,x,y,z)` when air simulation is on and the local air cell has pressure/wind.
- `addPressure`/`addWind` from hot or reacting matter writing into the air grid.
- `pressureStep` diffusion: every occupied cell exchanges with its six neighbours; hydrostatic law
  couples whole liquid columns; hot matter keeps generating pressure.
- Air grid advection moving wind into a neighbouring coarse cell.

Liquids
- Sideways spread attempts (spread cooldown, liquidSpreadSpeed slider, pressure-gated).
- Pool equalisation (waterEqualisation) when a neighbour is lower / open.
- Viscous drag when a liquid is displaced.

Chemistry / thermal
- `phase()` thresholds (temperature/pressure) per element.
- `react()` contact pairs (CAN_REACT), locality gate (`rxDue`), per-step reaction budget.
- `heat()` conduction with a random neighbour, plus ambient bleed, every full pass.
- Wet/charge tick (`tickWetCharge`).
- Special element laws: gel attach, rope/plank holds, magnetic nudge, GRAV sources, portals,
  energy particles, creatures, oobleck.

Neighbour- and boundary-driven
- A neighbour cell empties or becomes lighter (space opens).
- A neighbour field swaps matter in (`swap`/`put`/`morph` across a border).
- A neighbour field's internal move leaves a border cell empty (no write into us: we are not notified).
- Pressure or temperature diffuses across a border.
- New voxels created (brush, explosion, reaction product) or removed (punch, clear, reaction).
- Player edits and redstone/block updates (`DustBlock` neighbour changed -> wake + schedule tick).

## 2. Dependency activation model

Each mutation is an event that enqueues a region: the written cell plus its 6 (or 26) neighbours,
and for border cells the mirrored cells in the adjacent field (which wakes that field). Pressure
and temperature writes enqueue only when the value changed by more than the existing gates
(0.01 pressure, 2 C colour threshold, etc.). External block updates enqueue the whole field (as
`wake()` does today). A cell is processed at most once per pass (existing `moved` stamp).

## 3. The exactness problem (why a fully exact worklist is impossible today)

The simulation consumes one shared `RandomSource` in walk order: `heat()` rolls a neighbour per
voxel every full pass, `fall()` rolls friction and heading, spread and reactions roll too. If a
sparse walk skips a voxel, every later roll shifts, so the outcome differs from the full walk even
when no cell was wrongly skipped. Exact bit-for-bit equivalence therefore requires either
(a) keeping the full walk (no sparsity), or (b) per-cell deterministic rolls (the earlier
`cellRoll` experiment): `hash(cell, step, salt)`. (b) makes skipping provably safe but changes the
random sequence itself - statistically equivalent, not identical.

Other dependencies that prevent naive sparsity:
- `pressureStep` is a global Jacobi diffusion: every occupied cell reads six neighbours; pressure is
  nonzero everywhere inside packed liquid, so it cannot be made sparse without changing semantics.
- Hydrostatic pressure couples a whole column, not a cell.
- Reaction contact pairs need both cells present; removing one from the walk changes the pair order.
- `moved` stamps, stripe scheduling (`simStride`/`simPhase`) and the two-direction sweep define
  update order; a worklist changes that order.

## 4. Proposed hybrid design

- Keep the existing full-scan pass as the reference and as the fallback for every non-sparse case.
- Per field: `int[] activeQ`, `int activeCount`, `int[] activeStamp` (stamp per cell, no clearing).
- Enqueue on every mutation (`swap`, `swapLocal`, `put`, `morph`, `setCell` callers) and on border
  exchanges into the neighbour's border cells. Enqueue the written cell + 6 neighbours; diagonals
  are covered by the two faces involved in a diagonal move.
- A "sparse pass" visits only enqueued cells, running the same per-voxel code as the full pass.
- Keep heat, pressure, air and reactions on the full pass (they are 1-6 us of an ~800 us pass and
  are not sparse-friendly). Only the movement section is sparsified.
- Adaptive fallback: if `activeCount > threshold` (e.g. 30% of occupied), run the full walk and
  clear the queue - churning lava fields keep today's behaviour.
- Validation sweep: every K passes (e.g. 20), run one full walk; if it changes any cell that the
  sparse passes would have missed (detected by comparing the changed set with the enqueued set),
  log a discrepancy and fall back for that field.
- Dormant cells are still reached by heat/pressure because those stay on the full pass.

## 5. Expected complexity

- Current: O(N) per pass for the layer walk.
- Sparse: O(A + E) per pass, A = active cells, E = enqueues (about 6 per mutation).
- Measured today: a settled field of 4096 cells has only tens of active cells; a churning one has
  thousands. Break-even is around A ~ N/3 including maintenance, so settled piles gain roughly
  5-20x on the movement part and busy fields gain nothing (they fall back).
- Because movement is ~99% of a pass (`heat`+`react` ~6 us of ~800 us), the potential win is large
  for mostly-settled scenes and zero for fully churning ones.

## 6. Correctness risks

- RNG order divergence (fundamental, see §3) - the sparse walk is not bit-identical.
- Missed enqueues: border writes, neighbour internal moves, pressure/temperature diffusion,
  redstone, player edits, creation/removal, stored velocity, anchor drain.
- Double processing within a pass (needs the moved stamp and the active stamp together).
- Worklist maintenance cost exceeding the win in busy fields (mitigated by the adaptive fallback).
- Memory: two int arrays per field (~32 KB) - acceptable, but the field cap makes it ~130 MB at 4096 fields.

## 7. Test plan

Offline / in-code:
- Conservation: element counts before/after must match (no lost/duplicated voxels) for every scenario.
- Determinism harness per commit: run the same scene with a fixed seed on the full walk and on the
  sparse walk with sparse RNG; compare final state hashes - they will differ under shared RNG, so
  compare invariants (counts, occupancy, pressure mass) and, with per-cell rolls, exact hashes.
- Discrepancy instrumentation: every validation sweep logs cells that the full walk changed but
  the worklist had not enqueued. Target: zero misses.

In game (the user runs these):
- Scenes: large water column, sand into water, mixed liquids, lava/water mix, sealed full pile,
  GRAV orb, brush painting, border-crossing streams, a nearly idle field receiving one particle.
- Read the `perf` lines: sim us/pass, layer down, visited (sparse should cut it), writes, deferred,
  sleeping, MSPT, worst tick, and visual checks for stranded particles.

## 8. Recommendation

Start with the enqueue infrastructure + the validation sweep behind a config flag defaulting off,
measure the active fraction in real scenes, and only then enable the sparse movement walk. If the
shared-RNG divergence is unacceptable, the prerequisite is switching movement decisions to
per-cell deterministic rolls - a separate, user-visible behaviour decision.

---

# Revision 2 - two-stage architecture

## 9. Cost accounting correction

The earlier line "heat, pressure, air and reactions total ~6 us" conflated units. Corrected from
the logs:

| Section | Cost | Unit |
|---|---|---|
| layer down | 618-842 us | per pass (whole field) |
| layer up | 20-45 us | per pass |
| pressureStep | 105-215 us | per pass |
| airStep | 75-91 us | per pass |
| margolus | 13-14 us | per pass |
| heat | 0-1 us | per sampled voxel |
| react | 2-6 us | per sampled voxel |

So pressure is a real per-pass cost (10-25% of a pass), not negligible; heat and reactions are
per-voxel and small. A ~800-1000 us field pass = layer down (~620-840) + pressure (~105-215) +
air (~75-91) + margolus (~13) + overhead. Movement inside layer down is the largest single part,
but pressure is a genuine second target.

## 10. Stage separation

Stage 1 (discovery, no RNG): a cheap per-cell predicate deciding whether a cell *could* act.
Conservative examples:
- below cell empty or lighter, or `fallVel/fallFrac != 0`;
- air pressure/wind at the cell nonzero (`push` possible);
- liquid with spread cooldown 0 and an open/lower lateral neighbour;
- `CAN_REACT` element with a contact pair or a phase threshold nearby;
- temperature differing from a neighbour by more than the conduction gate;
- anchor pending, wet/charge pending, or a special element law.

Stage 2 (execution): the existing full rule set, only for candidates. Discovery can be a full
cheap scan or an incrementally maintained set.

## 11. Ordering preservation

The cheapest exact-order design is the *ordered candidate walk*: iterate the same hashed
column/plane order as today, but execute only cells whose active stamp is set. The scan stays
O(N) but its per-cell cost is a stamp test (a few ns), while execution is O(A). This preserves the
relative order of executed cells exactly, which matters for `moved` stamps, stripe phases and
collision resolution.

## 12. RNG analysis (can the shared stream be preserved?)

Draw sites in a full pass, in walk order:
- `heat()`: one `r.nextInt(6)` per occupied voxel, every full pass, unconditional.
- wet/charge: one roll for many voxels.
- steam/device sampling: `r.nextInt(120)` per voxel.
- `fall()`: friction roll only when blocked below; heading roll when sliding; swap choices.
- `spread()`: rolls per attempt. Reactions and `phase()`: many rolls, branch-dependent.

Conclusion: every occupied voxel consumes at least one draw (heat) in a full pass, and blocked
cells consume draws in motion passes too. Avoiding movement math while keeping the stream would
require executing every draw-consuming branch - which is most of the cost - so exact stream
preservation is impractical. This is the fundamental exactness barrier.

## 13. Three approaches compared

| | A: full scan + predicate | B: incremental candidate list | C: per-cell deterministic RNG |
|---|---|---|---|
| RNG semantics | unchanged (no draws skipped) | reordered draws -> statistical only | new per-cell stream (hash of cell, step, salt) |
| Max saving | low (skips only non-RNG work) | high on settled fields (5-20x movement) | none alone; prerequisite for B's exactness and threading |
| Exactness vs today | bit-exact | not bit-exact | not bit-exact, but self-consistent/parallel-safe |
| Memory | none | stamp + queue ~32 KB/field | none |
| Maintenance | per-cell predicate | enqueue 6 neighbours per mutation | hash per roll (~5-10 ns vs ~3-5 ns) |
| Risk | low | medium (missed enqueues) | medium (behaviour sequence changes) |

## 14. Memory and maintenance estimates

- B: `int[ssize]` stamp + `int[ssize]` queue = 32 KB per field; at the 4096-field cap that is up to
  128 MB if every field is active, allocated lazily per field.
- Every mutation enqueues 6 neighbours: a busy field with thousands of mutations per pass pays
  nearly the same as the scan it replaces. An adaptive fallback (active > ~30% -> full walk) is
  required.
- Border exchanges must enqueue the mirrored cells in the neighbour field (it already gets woken).

## 15. Recommendation

1. First add the *predicate as a counter only* (no behaviour change): count candidate cells per
   pass in real scenes. That gives the exact ceiling for A and B before any risky work.
2. If the active fraction is below ~20%: implement B as the ordered candidate walk (preserves
   order), keep pressure/air/reactions full, add the validation sweep, and accept statistical RNG
   equivalence - or do C first if you want exactness and future threading.
3. If the active fraction is high: stop - the worklist cannot win, and the remaining levers are
   pressure (dense by nature) and per-voxel movement math.
4. Treat C as a separate behaviour decision: it changes the random sequence once, then makes all
   later sparsity exact and parallel-safe.

