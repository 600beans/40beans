# Powdercraft 1.1 (Minecraft 1.20.1, Forge 47.x)

A falling-sand sandbox inside Minecraft, built around a 16×16×16 voxel simulation in every block.
Powders pile up, liquids flow, gases rise, temperatures conduct, and elements react with each other
*and* with the real world. This version leans much harder into The Powder Toy: every element has a
unique weight and reactivity, particles slowly dissipate, energy particles are tiny, and supported
reactions can condense into their crafting item.

## Build / run

Requires JDK 17.

```
./gradlew build        # jar ends up in build/libs/
./gradlew runClient    # launch a dev client
```

On Windows, use `gradlew.bat`. The finished artifact is `build/libs/powdercraft-1.1.0.jar`; a clean
offline rebuild is:

```
$env:JAVA_HOME='C:\Program Files\Java\jdk17.0.21_1'; .\gradlew.bat clean build -x test --offline
```

(On first run Gradle downloads Forge + Minecraft; that needs internet access.)
Import into IntelliJ / Eclipse as a normal Gradle project.

## Controls

| Input | Action |
|---|---|
| **Hold right-click** | Spray the selected element (24-block reach, brush size adjustable) |
| **Right-click milk while small** | Drink immediately and cure shrink without the full animation |
| **Sneak + right-click dust** | Eat the exact grain under the cursor (no GUI, works while small) |
| **Punch dust** | Remove the connected same-element cluster plus one layer of touching grains |
| **Walk through Tiny World** | The centred 3×3×3 container is always open to a shrunken player; the wand paints contained cubes, and right-clicking any cell opens the count picker |
| **`[` / `]`** | Brush scaler: 0/1 = one voxel, 2–12 = that exact count inside one field, 13+ = full globe |
| **Middle mouse** | Lock/unlock paint range; scroll while locked to set the mid-air distance |
| **`=`** | **Clear loose particles** in a 64-block radius (wand must be held) |
| **`.`** | Queue one single-tick simulation step while paused (works with the Atomizer open) |

`=` removes voxel dust, full-block particles, energy projectiles and reaction item drops. It is capped
(`clearMaxBlocks`) so a single press cannot freeze the server, and it prints how many blocks/drops were
cleared. The Atomizer also has **Pause/Resume** and **Step** buttons; pause/step are server-authoritative
and limited to ops (or the host in singleplayer).

### Latest 1.1.0 fixes (this build)

- **GRAV pulls everything nearby, bounded:** the well now scans its small pull cube across block borders,
  so spraying matter beside a well no longer looks like a no-op, and it can drag smoke, gases and
  equal-weight piles because equal-weight swaps are allowed. Solid element voxels are pullable too
  (disable with `physics.gravityPullStaticVoxels=false`). A shared per-step move budget
  (`gravityMovesPerStep`, default 1024) plus a hard `gravityMaxMovesPerStep` cap of 4096 stops a packed
  cube from stalling the server, and attraction sparkles are limited to two per step so a violent well
  cannot flood the particle engine or pin the GPU. Voxel block syncs now default to once every 8 ticks
  (`simulation.blockSyncIntervalTicks`) instead of every 4, and block light is only recomputed when it
  actually changed.
- **Lower GPU load:** loose particle fields keep their sampled pixels and colours in RAM, so still piles
  are not rescanned every frame; only the visible subset is emitted into the normal render buffer. The global
  cap is 90000 quads and secondary leak pixels are down to 2%. The experimental direct vertex-buffer path
  was removed after it crashed the AMD driver when GRAV was placed; rendering stays compatible with
  Embeddium/Sodium. Tiny World/chamber contents keep the exact contained-cube path.
- **Spark element:** craft Spark from two Powdercraft quartz (or two vanilla quartz). It is a real placeable
  voxel with its own item icon, wand entry and loot table, and busy chemistry occasionally leaves a Spark
  as a short-lived byproduct. The Atomizer picker no longer repeats elements in multiple categories.
- **Small GRAV and less radioactive smoke:** GRAV pulls only inside a 6×6×6 cube around each grain, so it
  cannot reach across the world or freeze placement. Reaction product voxels and every rad-steam source
  now obey config chances, so busy reactors and radioactive piles stay much thinner.
- **Precise small brush:** Atomizer scaler `0` and `1` place one voxel; `2` through `12` place exactly
  that many voxels in a fixed nearest-first pattern inside a single 16³ field. Scaler `13` and above
  resume the normal growing globe. Tiny World and loose dust use the same confined placement, so a
  tiny stroke can no longer spill into a neighbouring block.
- **Tiny World is a simple 3×3×3 container:** placing one item builds a 27-block box whose exact centre
  owns one 16³ voxel field. The field has a true centre, so brush, hit and render maths are symmetric.
  The 3×3×3 box is marked by just four dark containment posts at its vertical corners; the rest of the
  shell is invisible, so nothing hides the contents. Placement anchors off a solid floor
  or ceiling, checks that all 27 cells are free first, and drops the item back if the box will not fit.
  Contents now render as equal-sized, axis-aligned little cubes with only exposed faces — no billboard skew,
  liquid edge shrink, leak pixels, LOD thinning, or reservoir sampling inside the chamber. Tiny players walk straight through,
  the wand can always paint the chamber, right-click opens the voxel picker, and crouch-click empties the
  field. Exact-count brush strokes inset by half a voxel, so negative faces no longer skip the outer cell.
  Stale chamber entities saved by older builds under air are purged on chunk load.
- **Vanilla-material element recipes:** every Powdercraft element now has an extra `from_vanilla_*` recipe
  that consumes its matching vanilla material (balanced against the existing element-to-vanilla recipes).
  Four oak logs in a square craft Powdercraft wood, three in a line craft trunk, and a single log still
  makes oak planks exactly as vanilla always has. All original recipes remain untouched. Recipes that
  would otherwise collide use distinct rectangular shaped patterns with valid item IDs, and a lone iron
  ingot still makes iron nuggets.
- **Milk works while tiny:** right-clicking a milk bucket as a shrunken player cures shrink immediately,
  returns the empty bucket and plays the drink sound; the normal completion handler still works at full size.
- **Cluster punch:** left-click/breaking dust removes the whole connected cluster of the hit element plus
  one layer of immediately touching grains of other elements. Every edited field is force-synced and
  emptied containers are removed; every 100 mined pixels of one element bank one item.
- **GRAV placement and reach:** the GRAV/GPMP/GRAVITON *item* lays exactly one well voxel instead of a
  radius-2 globe, so it no longer fills the aimed pocket or drags away later brush strokes. The original
  64-block reach described here is superseded by the 6×6×6 pull cube at the top of this section.
- **Faster ambient heat:** hot voxels exchange heat with neighbours more often, bleed into the air grid
  faster, and lava/fire/heaters radiate into a two-voxel halo with distance falloff instead of only
  touching faces. A single uranium voxel exposed to lava within that halo charges roughly three times
  per pass and cooks off in about a second, instead of waiting indefinitely on the old 200-point cap.
- **More simulation iterations:** `simulation.simulationPassesPerStep` (default 2) runs the full voxel
  solve more than once per active particle-block tick instead of adding only another GRAV pass.
- **Void Lab towers:** the old 14×3 and 14×5 enclosures are gone. The lab now holds taller 4×4×15
  clear-glass towers with a border-only glass shell, so particles stay visible but the walls cannot
  form an osmium portal (only vanilla `minecraft:glass` frames can). Every door is placed on the longest
  side away from corners, both pressure plates sit level one block above the glass floor with supports
  underneath, and older labs are migrated in place when the new layout marker is missing.
- **Vanilla font everywhere:** ordinary Minecraft text, the Atomizer picker, tooltips and coloured Jade
  readouts all use the normal font. Existing element descriptions were kept, missing descriptions were
  added, and every description uses normal spaces instead of dot-separated words.
- **Full-sphere placement:** atomizer sprays, placed element items and dispensers all lay solid spheres.
  Occupied cells are skipped instead of stacked into columns, so strokes keep their round silhouette.
  Brushes above 8 voxels now get a write budget large enough to expand into neighbouring fields instead
  of stopping at the first 16³ block. Surface placement shifts the whole sphere into free space, and
  Chamber brushes fit the largest full globe possible inside the sealed 16³ field. Dispenser clouds keep
  their own density.
- **Brush cohesion releases properly:** fresh powder/liquid globes hold their shape for a moment, then
  weight, friction and flow take over. The field now stays awake until cohesion drains, so a globe can no
  longer sleep permanently with its gravity disabled. Weight, sink weight and density stay in the Atomizer
  element tooltips; Jade is deliberately minimal and reports only voxel names and counts.
- **Rainbow activation:** fireworks and exotic particles are born with a static rainbow hue. Heat, strong
  pressure, or being produced by a reaction activates the drifting animation; before that the hue is
  completely still and does not shimmer.
- **Shrink is a one-pixel camera:** touching shrink gas reduces a survivor to a one-voxel-wide,
  two-voxel-tall camera, hides the player model and hands, and grants Jump Boost. The extra voxel of height
  lifts the eye to 1.5 voxels so the player clears the block texture underfoot, while the open Chamber door
  stays passable. The effect no longer fades on a timer; only milk clears it. The state is saved on the player
  and refreshed after respawn or rejoin. Shrunken players can still interact and eat voxels.
- **Eating voxels:** crouch-right-clicking loose dust eats the exact grain under the cursor immediately,
  even while small. Right-clicking a Chamber frame rail opens a count picker with every element present
  in that Chamber; the chosen number is removed as one drink. Every element has an assigned effect whose level
  and duration grow with the number of voxels eaten (50 gel grains give JUMP III), and larger drinks add
  a companion effect for a compound potion. Fire deals a small amount of damage instead of a potion,
  and eating shrink applies shrink.
- **Fireworks and blasts:** rockets no longer spread or drift away from the source; bursts happen at the
  exact parent voxel. Voxel detonations (including neutron-triggered uranium) anchor to the exact
  sub-voxel centre instead of drifting to a neighbouring block. Blasts may cross blocks now: the default
  radius is 32 voxels / 3 world blocks, still hard-capped by config and bounded by a small spill budget.
  Every blast kind now pulses between its own colour and a blue/red accent; only existing pixels change
  colour and size, so the particle budget is unchanged.
- **Voxel trees:** seeds and acorns grow thicker trunks and more leaves per growth step, so the canopies
  fill in faster without changing the fixed 16³ field size.
- **Creatures have bodies again:** ants march as a three-voxel head/body/tail chain and forage along the
  horizontal plane, laying sugar trails and biting small life. Worms tunnel as a four-voxel chain through
  dirt, aerate the soil behind them and can dig vertically. The original `ant` and `worm` ids remain the
  heads, so old saves, recipes and drops keep working; separated segments collapse into dirt.
- **Rebuilt Tiny World container:** one item places a 3×3×3 box marked by four solid containment posts at
  its vertical corners, with no glass walls, windows, door or hatch. Every cell opens the eat-a-block voxel
  menu on right-click, and the wand paints fixed axis-aligned voxels from any angle. Small players walk
  straight through; normal players still meet a solid housing. Crouch-clicking empties it.
- **Clear containment glass:** containment glass uses the vanilla glass model/texture family, so it stays
  seamless with itself and other seamless glass resource packs while keeping a thin opaque border.
  Void Lab towers still use border-only vanilla-style glass.
- **Inside pressure plate:** the plate just inside each Void Lab door is level with the outside plate and
  has its own clear-glass support. Existing labs rebuild through a new generation marker.
- **Voxel light:** flame, lava, glow, glowstone and photon-family voxels emit real block light. Loose voxel
  containers update the light engine when glowing grains appear or disappear, and their colours are
  brightened to match.
- **Diamond element icons:** every element item now uses a crisp four-sided diamond icon derived from its
  old colour, with a small inner pictogram so water reads as a droplet inside the diamond, metals as ingots,
  gases as clouds, radioactive elements as radiation trefoils, and so on. Machines, tools and the guide keep
  their original artwork.
- **Clone is a voxel:** the Clone Atomizer and the legacy `clone` item place a single Clone pixel, never a
  full block. It copies the first different loose element that touches it and never copies itself.
- **Faster, varied pixels:** every element now falls 256× faster in the shipped config with deterministic
  per-element variation. Simulation settings adds Low (64×), Medium (128×) and High (256×) fall-speed
  buttons — the former High is now Low — with capped sub-steps so dense scenes stay smooth. The shared
  multiplier also drives full-block element forms.
- **GRAV attracts GRAV faster:** `GRAVITY`, `GPMP` and `GRAVITON` all act as powerful magnets and pull each
  other in as well as ordinary matter. The 60× power setting changes attraction strength, not travel
  distance; grains travel up to five blocks per simulated second, and up to five extra pull passes run
  after normal movement. While a pass pulls a grain, it briefly ignores ordinary gravity, push and drift,
  so most matter defies the ground and converges on the well. GRAVITON is a full singularity that folds all
  three gravity sources into its core and pulls mobs, players and items from several blocks away.
- **Hot-path caching:** GRAV, renderer, lifetime and fall-speed settings are snapshotted on config reload,
  so per-voxel and per-frame loops no longer repeat NightConfig lookups. GRAV's packed-mass check is one
  six-neighbour pass instead of three separate scans.
- **Million-particle rendering:** identical liquid/gas interiors are culled, and a global per-frame quad
  budget thins exposed pixels evenly across every dust block. A flooded scene stays smooth while the
  simulation, mining, eating and Jade still see every voxel.
- **Permanent mining and GRAVITON:** punched voxels are force-synced so cancelled client breaks cannot
  repaint them, and GRAVITON folds GRAV, GPMP and other GRAVITON grains into its own core.

## What changed in 1.1

### Fast one-pixel pass (latest build)
- **Every particle is one pixel:** loose voxels, gas specks, explosion sparks, energy trails and portal
  motes all draw as a single camera-facing 1/16-block quad. Cube faces, gas crosses, source-distance
  shrinking and crossed splash particles are gone.
- **Element blocks are single grains:** every element block model is now one tiny 1×1 grain at the
  centre of the block, using the original 16×16 art. Machines, Tiny World, the Explosion/Heat Chambers,
  the portal and reactors keep their full models.
- **Stable textures:** the 31 animated element sheets and their `.mcmeta` files were removed, so the
  stretched/bugged frames are gone. Only the portal sheet and wand animation remain animated.
- **Walk-through particles:** only structural solids — iron, dirt, stone, glass, ice, tin, steel,
  refined obsidian and vibranium — still block the player. All other powders, liquids, gases and energy
  are shoved aside by weight as you walk through them, and dropped items pass through without being
  pushed. The outline used for aiming still uses coarse 4×4×4 boxes (at most 64, not 4096).
- **Punching mines attached matter:** breaking a dust field follows the hit face to the nearest occupied
  pixel, flood-fills the connected cluster of that element, then clears one layer of touching grains of
  other elements as well. Left-clicking a pile does the same; the server force-syncs every edited field,
  so removed pixels never reappear from a stale client payload. Every 100 pixels of one element still
  bank one item, exactly like the atomizer.
- **Cheaper, more colourful reactions:** pair colours and 32 temperature-shaded variants are precomputed
  into a lookup table (~1.4 MB), then rebuilt on config reload with a configurable saturation boost.
  Each reaction samples its six neighbours once, and a successful flash now splits its pixels between
  both colliding colours. Every pair gets its own colour, not just named recipes. Steam/ice, hot
  metal/water, yeast/glucose, fungi/wood and photon/mineral collisions now react on direct contact
  with their own vivid flashes. Reactions roll a matching Minecraft item as the primary reward;
  Powdercraft element items are a much rarer bonus. Every drop chance, including hand-authored loot,
  is scaled down 20×.
- **Much cheaper simulation hot paths:** the renderer caches its visible-pixel list until occupancy or
  colour changes, throttles mesh rebuilds (`rendering.renderRefreshMs`, default 50), culls identical
  liquid/gas interiors and pixels behind stacked solids/glass, caps drawn pixels per block
  (`rendering.maxRenderPixelsPerBlock`, default 4096), and shares a global frame budget
  (`rendering.maxDrawnQuadsPerFrame`, default 250000) without shrinking the 4096-voxel simulation.
  The voxel loop runs one rotating stripe per step, air updates run every second step, pressure every
  fourth step, and settled fields sleep sooner. Everything falls much faster now (256× in the shipped
  config), with Low/Medium/High presets of 64×/128×/256× in Simulation settings. GRAVITY is a far more
  violent radial well with an animated violet colour and a configurable 60× power multiplier
  (`powder_toy.gravPowerMultiplier`).

### Latest build: Tiny World, source colours and creature fixes
- **One Tiny World:** the old `chamber`, `chamber_3` and `chamber_6` variants are gone. One **Tiny World**
  item places a 3×3×3 shell whose centre holds the same 16³ voxel field; the wand scaler no longer swaps
  blocks, and the Explosion Chamber is crafted from a Tiny World. Explosion Chamber and Heat Chamber are unchanged.
- **Products inherit their fuel's colour:** POISON, FOG, STEAM and FIRE created by a reaction carry an
  RGB hint from the element that burned, so poison from acid, steam from hot water and a flame from
  copper are visually distinct. Hand-placed matter still uses its base palette.
- **Energy fades fast:** photons, electrons, protons, neutrons, plasma, WARP and the ray/spark/graviton
  particles now expire in roughly two seconds instead of lingering (some were permanent).
- **Worms do not duplicate:** a brush stroke can no longer make every head grow its own four-voxel
  chain. Isolated heads grow at a configurable chance; crowded heads collapse into soil, and wand and
  dispenser worm sprays use a much lower density.
- **Vibranium ignites uranium:** a Vibranium overcharge blast charges adjacent uranium blocks directly,
  and a voxel fusion flash charges touching uranium voxels, so they detonate on their next step.

### Art & systems pass (this build)
- **Loose particles stay local:** each spray starts its own origin at the block it is painted into. If
  that particle field later flows more than two chunks from that origin in any direction (including
  vertically), it quietly clears itself. Fresh atomizer voxels are never wiped on the tick they are made,
  and sealed fields (Tiny World and Explosion Chamber) are unaffected.
- **Clear keeps the portal:** the `=` clear-all key removes loose voxels but never clears osmium portal
  frames or portal surfaces, and dropped frame items are preserved.
- **Players shove particles:** a player's real bounding box pushes loose voxels aside when walking through
  them, instead of using a small point-at-the-feet window.
- **Smoke is tiny, colourful and physical:** every smoke voxel is a sub-pixel speck with its own drifting
  soot/ash/vapour hue from its position. Cool smoke falls like fine dust; hot smoke still rises. Smoke
  has its own chemistry — wet soot becomes fog, alkaline ash neutralises acid into CO₂, cold smoke hazes,
  and smoke can smother flame into a poison pocket. No smoke spawn counts were removed.
- **Reactions have identity:** named pairs get their own real-life-inspired colour (steam white, rust
  orange, acid green, thermite white, Cherenkov green, resonant vibranium cyan...) and every successful
  reaction rolls a drop. Ordinary drops are deliberately rarer than the cobble from lava + water;
  vibranium and broken vibranium can yield diamond, netherite and a very rare refined-obsidian bonus.
- **Water is unreliable:** reaction-created water fizzles `reactions.waterReactionSkipChance` of the time
  (75% by default). Direct placement and survival water items are unaffected, so a bucket still works
  exactly as expected.
- **Molten matter plunges:** molten iron/copper/gold/tungsten/quartz/clay/ceramic, BMTL and lava fall like
  heavy liquids and glow with a rolling incandescent crust instead of looking like cold blocks.
- **Gel is a landing pad:** voxel gel and block gel slow you, bounce you and zero your fall distance.
- **Items are atomizer voxels:** crafted element items place a solid sphere at your locked paint
  distance (default 3 blocks) instead of a full block, and dispensers do the same. The sphere is shifted
  fully into free space when placed against a face. Machines, portal frame blocks, reactors, Tiny World
  and the two machine chambers remain full blocks.
- **New simple elements:** redstone, glowstone, tin, steel and refined obsidian join the palette, with
  icons, textures, recipes, loot, reactions and Mekanism-aware drops. Redstone energises into glowstone;
  glowstone slakes back; tin etches/alloys; steel forges in lava; refined obsidian leaks blue light in void.
- **Field Guide:** right-click the **Powdercraft Field Guide** for a six-page walkthrough: top features,
  field work, Mekanism options, vanilla progression, and both pages of the new chemistry equations.
  Hovering any palette element lists its reactions, and the cut-off hints are now full sentences.
- **Atomizer undo by element:** the Atomizer's **Undo** button restores the newest run of placements of
  one element, up to 2000 snapshots, including pixels painted into Tiny World. A later stroke of a
  different element is left untouched. Tiny World keeps a simple open frame so a sealed experiment stays
  visible and walk-through for a tiny player.
- **Crouch-click to consume:** crouch-right-click a loose dust field or a Chamber to receive a
  server-opened Consume screen. Water (or distilled water) and glucose grains become food/saturation
  when eaten; the server removes exactly one matching voxel. Shrunken players can use the menu again
  after milk cures the shrink gas.
- **Void lab:** the lab is a wide floor holding tall 4×4×15 clear-glass towers with border-only walls,
  longest-side doors and level inside/outside stone pressure plates. Containment glass is decorative and cannot light
  the portal; only a vanilla glass frame can. Older labs are rebuilt in place. The return portal is a
  thin, animated, translucent grey End-style sheet with tiny fast grey motes that fade in a few ticks.
- **Every item has a real icon:** all element items now use flat generated item icons instead of block
  models, so osmium, water, vibranium, machines and reactors read as symbols in inventories and the hotbar.
- **Bigger Atomizer GUI:** the picker uses 30-pixel cells with enlarged icons, a thicker framed panel, and
  a scrollbar (wheel, arrow keys or drag) so all 19 rows fit neatly on smaller screens. Osmium is also
  listed on the Special tab and places as a full portal-frame block. Flint and steel, fire charges and
  any fire-type element (flame, lava, napalm, plasma, glowstone, fuse and incendiaries) can light it.
- **Blasts hit harder:** explosion radius, chain chance and cross-block spill are configurable, while a
  shared particle cap keeps even a large detonation from flooding the scene.
- **Every element is useful:** every Powdercraft element item can be crafted into a Minecraft item, and
  each also has a Mekanism-only recipe with a mod-specific output when Mekanism is installed. The element
  is always consumed, so the survival rule still holds: you cannot use a material until you have it.

### Explosion chamber + Mekanism steam loop (this build)
- **Two new machines:** the **Explosion Chamber** (steel ingots around a Tiny World block) is sealed and
  pressure-resistant. Put NITR, C-4, gunpowder or radioactive voxels inside; touching flame, lava,
  plasma, electron, neutron, spark or fuse voxels ignites it, and a rising redstone edge also fires it.
  Radioactive fuel produces its own coloured blast. Decorative
  `containment_casing` / `containment_glass` do **not** contain knockback — only this chamber does.
  The **Explosion Chamber GUI** is furnace-like too: two charge slots accept NITR/C-4/gunpowder/radioactive
  items and consume one of each on detonation. The **Heat Chamber** is a lit, furnace-style generator with
  two element slots and no item output.
- **Distinct yields:** NITR gives the largest burst, C-4 a controlled medium burst, gunpowder the
  smallest. A contained blast does no terrain damage and shoves nobody; turbines, condensers and
  evaporators are never blast-damaged. The chamber wears one blast at a time, visually cracks at the
  configured limit (12 by default), and is repaired by right-clicking it with an iron or Mekanism steel
  ingot (4 blasts restored per ingot by default).
- **Pressure becomes steam:** blast pressure is pushed into existing Mekanism chemical tanks/pipes as
  `mekanism:water_vapor`, then `mekanism:steam` if the vapour tank is full. Nearby fire, lava, heaters
  and Fusion Reactor output feed the existing Thermal Evaporation Plant; condensed steam is returned as
  water through condensers, condensentrators, evaporation tanks and fluid buffers. No Mekanism blocks,
  gases or capabilities are registered by Powdercraft; the bridge is reflection-based and compiles
  without Mekanism on the classpath. Powdercraft is fully standalone if Mekanism is absent.
- **FE without free power:** blast energy goes only into existing Forge energy buffers, and a single
  blast can never fill more than 5% of a buffer by default (`blastEnergyCapFraction`). Overfilling a
  turbine vents steam, forces the turbine's own dump mode, closes its gas intake and records damage;
  it never explodes the turbine.
- **More Mekanism content by name:** reaction drops also resolve real Generators modules, buckets, panels,
  blades and paxels, plus Tools picks, axes and armour, by registry name only. Without those mods the
  drops fall back to vanilla equivalents.
- **Everything tunable:** blast energies, pressures, the pressure/steam ratio, device search radius,
  turbine safe-fill and damage, evaporation/fusion heat, chamber wear and repair, steam return chance,
  and all the alternative reaction thresholds are common-config options with documented defaults.

### Heat Chamber (this build)
- **Furnace-style GUI:** right-click the Heat Chamber to open a two-slot panel. Both slots accept only
  element items; there is deliberately no output slot. The furnace bar shows the contained reaction and
  the cyan bar shows stored Forge Energy.
- **Violent pairs only:** the two loaded elements must be a pair that would normally react violently
  (hydrogen + oxygen, oil + flame, uranium + neutron, deuterium + tritium, and so on). The chamber
  consumes one of each and converts the reaction into FE instead of an explosion. Burn length and FE per
  element are hardcoded defaults in `HeatChamberFuel`; nothing is registered or config-tuned here.
- **Cables, not items:** the block exposes a normal Forge energy capability, so Mekanism universal cables
  and energy cubes can pull from it, and also pushes into nearby Forge buffers. Nearby world explosions
  charge it instead of destroying it. The lit block state glows while a reaction is running.
- **Minimal Jade tooltip:** when Jade is installed, a reflection-only bridge adds just the live voxel
  composition — a `Voxels: n / 4096` total and one name/count line per element present. Weight, sinking,
  density and block descriptions are no longer shown. Jade is never imported, required, registered, or
  declared as a dependency by this mod.

### 1.1.0 chemistry pass (this build)
- **All new elements are real Atomizer blocks:** lithium, rubidium, sodium, carbon, heavy water (D₂O),
  liquid oxygen, ozone, sponge, soap, virus, broken electronics, graviton, gravity bomb, grey exotic
  matter, glucose, aluminum and alumina append a new **Chemistry** palette category. They use the same
  tiny 1×1 grain models, static textures, item icons, recipes, loot tables and Jade labels as every
  other element; no machine or portal model was changed.
- **Canonical equations are represented in the sim and the Field Guide:**
  `2H₂ + O₂ → 2H₂O`, `4H → He` (noble-gas stand-in), `CO₂ + H₂O ⇌ H₂CO₃`, `C + O₂ → CO₂`,
  `3O₂ → 2O₃`, `4Fe + 3O₂ → 2Fe₂O₃` (rust), `2H₂O → 2H₂ + O₂`,
  `2Na + 2H₂O → 2NaOH + H₂` (caustic stand-in),
  `6CO₂ + 6H₂O → C₆H₁₂O₆ + 6O₂` and `2Al + Fe₂O₃ → Al₂O₃ + 2Fe` (rust is the Fe₂O₃ stand-in).
- **Named reactions:** Li/Na/Rb split water (Rb is much more violent); water conducts electricity and
  freezes/boils at the configured 0 °C/100 °C; electrons spark electronics and react with neutrons;
  gunpowder ignites from fire or a spark but **never** makes smoke with water; LOX flashes to oxygen and
  superheats fire; oxygen ignites easily; sparks turn oxygen into ozone; diesel and nitroglycerin
  explode under pressure; CO₂ carbonates water and forms dry ice when cold; D₂O explodes with neutrons;
  plutonium sheds neutrons under pressure; polonium decays into neutrons and heat; neutrons keep their
  odd matter interactions; excess electrons blast EXOT, which turns grey and copies what it touches;
  broken electronics plus sustained sparks and pressure leak EXOT; gravitons pull with Newtonian gravity;
  gravity bombs stick, arm, then push; sawdust floats and fast powder hitting wood becomes sawdust;
  sponge absorbs water; soap neutralises virus; tin (the platinum stand-in) catalyses; thermite makes
  extremely hot molten metal.
- **Tooltip fixes:** carbonated water, D₂O, plutonium, platinum/tin, nitroglycerin, CLST, broken
  electronics and graviton now show complete reaction sentences in the Atomizer hover guide.
- **Every new threshold is a config option:** see `reactions.extended_reactions.*` below. No in-game
  sliders were added; gravity and all chemistry tuning remain common-config values.

### Pressure, friction & physics pass (this build)
- **Particles carry their own pressure:** pressure is stored per voxel, diffuses to touching particles and
  rises with heat. It drives firing, clumping and the new pressure-only laws instead of the old coarse
  air grid. Packed hydrogen fuses at pressure 50 into noble gas, neutron, photon, plasma and sometimes an
  electron; oil only boils in a genuine sustained vacuum and also flashes when a neutron strikes it.
  Both oil rules are kept, so a freshly painted grain no longer breaks down at ordinary pressure.
- **Everything is heavier and grippier:** the sinking scale gained a flat +15 for all bulk matter, and
  every element has a friction value. Powders and gels now resist sideways slides instead of behaving like
  ball bearings, while gases and energy stay slick. Liquids and gases clump into bodies instead of
  scattering; source distance still guides flow, but every visible pixel is now the same 1×1 size.
- **Structural collision only:** iron, dirt and the other structural solids form full 4×4×4 collision
  boxes. Every other particle is walk-through; gases, smoke and energy never become platforms.
- **Walking moves matter:** every non-structural powder, liquid and gravity-affected gas voxel inside the
  player's real hitbox is shoved along the largest movement axis by weight — light gas and dust travel
  farthest, heavy solids mostly stay put — while hazards like acid, gel and shrink gas keep their original
  behaviour. Dropped items ignore the pile's collision and are never pushed by it.
- **Mining gives pixels back:** breaking a dust pile clears the exact grain you hit, not a 3×3×3 patch
  and not the whole 16³ block. Every 100 pixels of one element bank one item, matching the atomizer's
  100-voxels-per-block economy.
- **Survival-only blast shove:** explosions still use the calmer particle counts, but the small knockback
  now affects only survival players outside a sealed Tiny World or Explosion Chamber. Creative players,
  spectators, mobs and anything inside a sealed field are not pushed. Portal motes and deferred blasts
  still respect Pause.
- **Static element textures:** water, lava, gravity, flame, smoke, steam, plasma, glow, glowstone,
  redstone, acid, void, distilled water and bubble water use single 16×16 images again. The old 4-frame
  sheets caused bugged/stretched frames and cost animation uploads every tick.

### Particles dissipate
Gases vanish in seconds, powders/liquids last roughly 45–150 seconds depending on the element, and
solids never expire. Loose dust ages even while its block is asleep, so settled piles do not last
forever. The fade is deliberately slow enough to build with; raise `lifetime.multiplier` for longer
scenes or set `lifetime.enabled=false` for permanent builds. Energy particles are the exception: they
fade in about two seconds. Tiny World and Explosion Chambers are sealed exhibits and do not evaporate
their contents.

### Gases are pixels
Every gas (flame, steam, smoke, poison gas, CO₂, oxygen, hydrogen and the energy particles) is drawn as one
camera-facing 1/16-block pixel instead of a translucent cube or a three-quad cross. Smoke keeps its own
position-based colour, but there is only one particle size now: one pixel.

### Ballistic energy particles
Neutrons, protons, photons and electrons no longer drift like smoke. Each one stores its travel
direction and shoots 3–5 voxels per tick, mirroring off anything solid it hits, so a single photon
ricochets around a sealed Tiny World field until it fades (about two seconds). They fly straight through
gases and never feel drag.

### Weight rules the world
The Powder Toy weight scale (`1` gas, `2` light, `30–49` liquids, `50–99` powders, `100` solids) now
drives movement as well as buoyancy:

- heavier matter falls further per tick (a 90-weight powder drops three voxels, water two, oil one);
- air updrafts only lift gases, so water and powder stay settled instead of hovering on a warm draft;
- heavy particles shrug off wind while light ones are shoved around.

### Gravity pulls hard
A `GRAVITY` voxel is a violent well: mass scales with the number of neighbouring GRAV voxels and with
the **Gravity strength** setting, samples reach far beyond one block, and hot wells pull even harder.
Overall attraction is multiplied by `powder_toy.gravPowerMultiplier` (default **60×**); travel distance
comes from `gravityPullBlocksPerSecond` (five blocks per second by default) with a near-core boost.
Vacuum attraction pushes particles by swapping them rather than deleting and recreating them.

### Spraying stacks
Aim at an existing pile and the new particle settles on top of it — the search walks up and then around
the crown, crossing block borders — instead of being swallowed or lost. Painting inside Tiny World does
the same thing, so you can build mounds rather than only a single layer. The wand also marches its own
voxel ray and sprays against the surface of a pile instead of straight through it; solid and semi-solid
voxels now have partial collision: heavy grains can be stood on, soft ones get pushed aside, and a punch
mines the exact grain you actually hit.

### Gravity is a black hole
`GRAVITY` is now a static well that floats where you spray it. It takes up to 256 sphere samples and casts
16 rays out to ten blocks, then pulls **everything** it finds toward it — including `GPMP` and
`GRAVITON` gas wells and other GRAV cores — at roughly five blocks per simulated second, shoving lighter
particles aside instead of eating them. The 60× multiplier makes grabs far more likely but does not
multiply travel distance. Loose GRAV renders as an animated faint violet speckled well instead of flat
grey. Ordinary matter is never destroyed: it piles up in a shell around the well. `GRAVITON` is the
singularity exception — it folds GRAV, GPMP and other GRAVITON grains into its core and pulls nearby
entities inward as well as feeding the well pressure.

### Every effect is one pixel
Explosions, sparks, firework bursts and the energy-projectile trails no longer use Minecraft's stock
particles. They all spawn `powdercraft:plus`, a custom camera-facing coloured quad with alpha in the
reacting element's colour; cosmetic effect pixels can be smaller than one block pixel. Portal motes use the
same scaled draw. Loose simulation voxels remain exactly 1×1.

### Ambient thermometer
While the Powder Wand is held, a thermometer sits at the bottom of the screen showing the average
temperature of the voxels around you (plus a word: freezing / cold / ambient / warm / hot / molten).
It refreshes a few times a second.

### No spontaneous detonations
Nitroglycerin only goes off from fire, heat or a real disturbance — never from a dice roll. Radioactive
elements no longer charge themselves: uranium, plutonium, polonium and thorium store energy only from
heat, fire, a heater, an energy strike or neutron impact, heat up as they fill, melt what touches them,
and detonate at their cap. Fallout stays inert. A lone isotope just sits there. With
`radioactiveEnergyBuildup` off the cap becomes a permanent meltdown instead of a blast. Each isotope now
has its own blast palette and spark/render colour (green uranium, blue plutonium, acid-yellow polonium,
muted thorium), and nuclear blasts heat nearby fissile voxels so mixed piles chain into distinctly
coloured detonations instead of one uniform green flash.

### Gel holds you
Voxel gel (not just the block form) now glues you in place: it slows movement heavily, applies Slowness,
bounces you upward and clears your fall distance while you are inside it.

### Shrink gas
The violet **Shrink** gas (block form or voxel form) permanently shrinks players who touch it. With
`effects.shrinkCameraMode` enabled (the default), the player becomes a pure two-pixel-tall camera: the hitbox
settles at `effects.shrinkVoxelSize` wide (1/16 block) and twice that tall, while the interaction eye is held
near half normal height so crosshair targeting, the wand and block use keep working. The player model and
first-person hands are not drawn. Voxel eating still works, and a shrunken player walks straight through the
Tiny World frame. Set
`effects.shrinkCameraMode` to `false` to fall back to the old
smooth `effects.shrinkMinScale` multiplier (0.03). Both modes grant Jump Boost I from
`effects.shrinkJumpAmplifier` and never restore your normal size on a timer; only milk clears it. With
`effects.shrinkPermanentUntilMilk` enabled, `shrinkDurationTicks` and `shrinkMaxDurationTicks` are only
saved-state references for migration; loose gas still evaporates after `effects.shrinkVoxelLifetimeTicks`
(600). The server-authoritative state is saved on the player and mirrored to the client, including after
respawn or rejoin. It is crafted from an amethyst shard, nether wart and glass bottle, so survival players
still need the material first.

### Liquid and motion polish
Heavy matter falls further per tick, air updrafts only lift gases, and liquids flow one voxel at a time
with a short range, so a puddle oozes out instead of streaking five pixels across the floor. Water only
shifts on most ticks, and shallow puddles creep rarely, so surfaces settle smoothly. Liquids are also
drawn faintly translucent, with near-flat shading and almost no colour noise, so a pool reads as one
body of water rather than stacked tiles.

### Slower fading, drier explosions
Particle lifetimes are roughly doubled: ageing now runs once every 20 ticks (one unit per second), and
the short-lived elements got a bump too (flame 160 ticks, plasma 200, energy particles 360). Block-form
particles were scaled to match. Explosions no longer leave steam, so blasts stop raining water — they
leave smoke, and steam only condenses into water when it is genuinely cool (below 70 °C) and then only
rarely.

### Pause / resume / single-step
The Atomizer picker has a **Pause** button next to Settings (it turns into **Resume**), plus a **Step**
button. While paused, every voxel block, energy projectile, energised block and block-form particle stops
ticking, so particles, reactions, heat and lifetimes all freeze in place. The HUD shows `PAUSED`.
Pressing **`.`** (or Step) queues exactly one server tick of simulation and then re-freezes; it works
even while the Atomizer GUI is open. Chunk sleeping still applies during a step, so only chunks near
players advance.

### Mid-air painting
The scroll wheel sets a paint range in blocks while you hold the Atomizer (`range 8` in the HUD, also
in the item tooltip). At range 0 it behaves as before — you paint the surface you are looking at. With
a range set, the brush is placed that many blocks in front of your eyes, so you can paint floating
blobs of powder and liquid in open air (dust blocks are created as needed).

### Tiny World and particles
One **Tiny World** item replaces the old `chamber`, `chamber_3` and `chamber_6` variants. It places a 3×3×3
shell whose centre block owns one 16³ field; the field, bounds and rendered pixels stay inside that volume,
and the Atomizer scaler no longer swaps in larger chamber blocks. Tiny World sits in the Tools tab with the
Heat Chamber directly below the Explosion Chamber, both of which keep their fixed models.
`[` and `]` scale the **Atomizer brush/particles**. Scaler `0` and `1` place one voxel and scaler `2`
through `12` place exactly that many voxels in a fixed nearest-first pattern confined to the current 16³
field. Above `12` the normal globe curve resumes and grows by `brushHighLevelScale` (2 per press),
clamping to `simulation.maxBrushRadius` and crossing as many 16³ dust blocks as needed. Large globes are
written centre-out, so a stroke cut short by the write budget or by the material in your inventory leaves
a smaller round blob instead of a flat slab. The wand tooltip and brush-change message show the exact
count or real radius and the scaler. Element item icons carry a small baked-in
periodic-table-style symbol along their bottom edge. Containment knockback belongs only to Tiny World and
the Explosion Chamber; decorative `containment_casing` and `containment_glass` are just structure blocks and
never trap a blast.

### Energy particles do damage
Energy particles now act on what they hit and on each other:
- **photons** burn flammables, heat what they strike and shine straight through glass;
- **protons** roast the target (and pair with electrons into hydrogen, with a flash and a pressure puff);
- **neutrons** shatter light matter and combine with protons into deuterium;
- **electrons** chill what they hit, crack water into hydrogen and oxygen, and scatter photons
  (both particles pick a new, faster heading).

### Explosion shapes
Chemical blasts tear a ragged, slightly flattened fireball (deterministic per-voxel noise, not a
perfect sphere). Radioactive blasts rise as a **mushroom column**: a narrow stem under the source, a
broad cap above it, a white-hot core, a glowing green rad-steam cloud and fallout at the rim. Colours
follow the blast kind, so gunpowder/firework/napalm detonations read differently from nuclear ones. Each
kind also gets its own blue or red pulse accent: existing blast pixels breathe between the element colour
and that accent as they fade, making the fireball and mushroom column feel animated without spawning more
particles. `steam_loop.blastAnimatedColors`, `blastColorAnimSpeed` and `blastColorPulseMix` tune the effect.

### More reactions
Clay or paste bake into ceramic next to lava (and can leave a ceramic item); snow packs into ice next
to ice; hot iron carburises with coal dust into tungsten/steel; oil plus oxygen and fire flashes off in
a small blast. The drop ledger gained recipes for ceramic, brick, glass, quenched stone, paste, ice,
deuterium and TNT, so recipe-condensed drops spread across far more reactions.

**Extra reactions (classic falling-sand chemistry):**
- **Rust & metal:** bare iron slowly rusts next to water or acid; rust powder + coal dust + heat
  synthesises **thermite** (the drop ledger mirrors rust + coal); quenching molten tungsten sets it
  solid and flashes water to steam; lava smelts vanilla iron/copper/gold blocks into molten metal
  voxels; acid rusts iron blocks into rust powder (not wood!).
- **Salt, sand & silicates:** salt + sand + heat fuses glass (salt consumed); salt + water + CO₂
  makes bubble water (soda water); wet sand packs into clay; salt melts snow; fired ceramic melts
  back to slag at 1250 °C; brick melts into molten clay in a smelter.
- **Nitrochemistry:** nitrate + fuel + fire detonates; nitrate + coal dust makes gunpowder
  (saltpeter + charcoal); poison gas kills living voxels (plants, vines, fungi, seeds, worms).
- **Combustion & fog:** diesel and sawdust are real fuels; flame spreads to them plus leaves, vines
  and plants; flammable powders burning next to free oxygen shed CO₂; hot fog clears, cold fog
  condenses to water, and fog (like smoke/CO₂) feeds plants into oxygen.
- **Unstable isotopes:** isotope slowly decays (occasionally shedding a neutron) and breeds uranium
  when hot.

### Even more reactions, no new elements
The expanded law set reuses the existing element IDs only:

- **Compression:** hot carbon under pressure crystallises into indestructible diamond.
- **Oxygen family:** warm ozone relaxes back into oxygen, while a spark striking glass emerges as a
  photon (the inverse of the photon-prism law).
- **Household chemistry:** a heated sponge flashes the water it touches into steam instead of
  absorbing it, and soap in water makes bubble water without consuming the soap.
- **Acid digestion:** acid dissolves rust, goo and blood into inert grit plus poison fumes.

Every chance and threshold is a config value under `reactions.extended_reactions`:
`carbonDiamondPressure` (40), `carbonDiamondTemp` (900), `carbonDiamondChance` (0.05),
`ozoneDecayTemp` (120), `ozoneDecayChance` (0.08), `spongeReleaseTemp` (120),
`spongeReleaseChance` (0.10), `soapBubbleChance` (0.12), `rustAcidChance` (0.05),
`gooAcidChance` (0.06), `bloodAcidChance` (0.06) and `sparkGlassPhotonChance` (0.10).

### Lava and water, Minecraft rules
Water meeting lava quenches into **stone** and can leave a **cobblestone** item after a supported quench.
The reaction works in both directions and adds pressure and heat to the air as it goes.

### Item drops
Every reaction rolls a matching Minecraft item as its primary reward. The Powdercraft element item is a
much rarer keepsake, and all rolls — including hand-authored loot — pass through the global 20× drop
scale. The generic recipe chance is capped at 1 in 500,000 (`drops.reactionDropChance`, default
`0.000001`), with the per-particle and per-level caps still in place.

### Radioactivity is throttled and interaction-only
Radioactive voxels charge **only when something acts on them**: fire, lava, a heater, matter at 250 °C
or hotter (including hot air), or an energy particle striking them. Sitting next to other fuel no
longer charges anything, so a pile of uranium or plutonium can be placed and left alone forever without
detonating. Charge bleeds away when the heat source goes. Gains are slow, melt-into-neighbours runs on
one tick in three, and isotopes no longer keep their whole dust block awake forever. The block-form
energy store is bounded (TTL + 4096-entry cap) and block radioactivity only rolls once every 4 ticks.

### Memory and save size
Clearing an empty voxel no longer creates a dust block just to write a zero into it — explosions and
reactions used to leave thousands of empty 16³ block entities behind. Per-voxel "already moved" flags
replaced an int array (16 KB → 4 KB per dust block), and temperatures save as one byte per voxel
instead of four. Together that is roughly 30 KB less per dust block, in memory and on disk.

The simulation also snapshots its hot-path switches once per config reload — air simulation, heat and
ambient heat, water equalisation, reaction budget, steam return and water-spawn skip chances, plus the
water phase temperatures — instead of rereading NightConfig for every voxel. The spark conductor list
is now a reused static array rather than a fresh allocation on each spark tick. Behaviour is unchanged;
busy fields just spend less time in config lookups.

### Fire is capped too
Hot air only ignites something when it is 1.5× past that element's ignition point, and new fire voxels
are limited to 24 per game tick — a firestorm spreads and consumes fuel instead of flash-igniting a
whole valley at once.

### One-pixel smoke
Every smoke-like speck — loose gas voxels and the custom plus particles used by blasts and trails — is
drawn as one 1/16-block pixel in the element's own colour. There are no crosses, big puffs or sub-pixel
specks any more: a cloud is a field of uniform grains, like The Powder Toy. Blast particle counts stay
roughly halved.

### Weight, wind and water
Everything that is not a gas now has a flat **+10 weight**, so bulk matter is decisively heavier than
air: powders sink through liquids, liquids sink through each other, and wind has a much harder time
shoving loose material. Air can only move a particle when it is blowing harder than a weight-dependent
threshold (dirt needs ~0.75, a gas 0.09), so **dirt and other powders stop flying around** — only a
real blast shifts them. Water is also shorter-lived than the other liquids (`water_element` 900 ticks
vs 1800–2400), so puddles evaporate first.

### Voxel rendering is lighter
Dense voxel fields keep the same billboard pixels and colours but cost less frame time. The renderer now
steps directly through its LOD sample instead of checking every cached pixel, remembers which pixels need
per-frame animation, liquid shrink, or the secondary dim, and reads hot colour settings from a config
snapshot. Heat/pressure-only changes patch the cached colours without rebuilding the sampled mesh, and
mesh rebuilds reuse scratch buffers. In practice this removes most of the per-frame CPU work in flooded
rooms and large powder piles.

### Middle-mouse paint range
The scroll wheel belongs to the hotbar again. **Middle mouse** now locks/unlocks the mid-air paint
range; while locked, the wheel adjusts the range (0–16 blocks, shown in the HUD as `range N ◀ locked`),
and unlocking hands the wheel back to hotbar selection. The change is written to the wand and echoed back
to the client slot, so repeated scrolls keep climbing instead of snapping back to the old value.

### Bismuth crystals are cubes
Bismuth now grows real hopper crystals: new voxels are added on the shell of a growing **cube**, layer
by layer up to 4×4×4, each layer touching the crystal below. That is the stepped cube habit bismuth has
in reality, instead of a diagonal staircase.

### Gravity is a local cube again
The old far-field description below is historical: the shipped well now casts no rays past its block.
`reactions.extended_reactions.gravityCubeVoxels` (6 by default) bounds every pull to a 6×6×6 cube around
the grain, so GRAV still drags hard nearby but cannot vacuum across the world. The sparse occupied-cell
list keeps placement instant, and the core pulses blue while it is feeding.

### Blasts: shaped, varied and bounded
Chain arming is narrowed to the hot core and uses `steam_loop.blastChainChance` (0.5 by default), so a
blast no longer daisy-chains across a whole field. In exchange the blast has structure: a ragged crater
or a mushroom column, ragged jets with their own pressure kicks, and a low smoke ring. Power variance and
a small bounded spill let a strong blast cross block borders without sacrificing performance.

### Ambient heat is a real field
Each block carries a coarse air-temperature grid alongside pressure and wind. It diffuses cell to cell,
hot air gains upward velocity (convection), and every particle exchanges heat with its local air cell.
A fire therefore warms the air above it, that air travels, and things that never touched the fire heat
up — hot air even ignites flammables that are not in contact with flame. Lava and steam inject heat and
pressure into the air at the source, and quenches (water on lava) add a pressure spike. Hot sources also
radiate directly into nearby voxels out to two cells with distance falloff, so lava warms its neighbours
quickly even before the air plume arrives.

### Material behaviour
- **Vibranium** stores energy from absorbed energy particles (photon / electron / neutron / proton),
  from heat and from touching fire or lava — up to full charge. At full charge it releases everything
  at once: pressure spike, fusion flash, and a spray of photons and electrons. It is never consumed.
- **Bismuth** grows stepped, iridescent hopper crystals when it is next to water (and its colour shifts
  through a rainbow as it grows). Without water it is just a hot metal that melts above 270 °C.
- **GRAV** is an animated violet black hole whose pull is now capped to a small cube around the grain
  (`gravityCubeVoxels`, 6 by default). The former 64-block near/far ranges are retained only as legacy
  config keys and are ignored. `GPMP` and `GRAVITON` are magnet wells too and attract each other. It never
  destroys voxels.

### Explosives have temperatures
Each explosive detonates at its own threshold, and none is below 150 °C: nitroglycerin 150, TNT 230,
bomb 250, fireworks powder 250, gunpowder 300, ANAR 300, C4 400. Fire contact still works; the number
is what makes a heated-but-not-burning charge go off.

### Lava and water, Minecraft rules
Water meeting lava quenches into **stone** and, at the same super-rare rate as every other reaction
drop, can leave a **cobblestone** item behind. The reaction works in both directions (water on lava and
lava on water) and adds pressure and heat to the air as it goes.

### Item drops
The generic reaction drop chance is now capped at 1 in 500,000 (`drops.reactionDropChance`, default
`0.000001`), with the per-particle and per-level caps still in place. Cobblestone from lava/water uses
exactly that chance — no special-case generosity.

### Reactor physics
Every radioactive element (uranium, plutonium, polonium, thorium) is now reactive-static, so the voxel
sim actually reaches its charging path. It stores energy up to its own cap only while something acts on
it. As it fills it heats up, sheds a colour-matched spark and melts whatever touches it (stone to lava,
iron to molten iron, wood to flame, ice to water). At the cap it detonates into its own nuclear-like blast
palette; deuterium + tritium fusion uses the cyan fusion palette instead. Uranium is the fast case: lava
within two voxels charges it about three points per pass, so a lone grain cooks off after roughly a second
of exposure while the other isotopes keep their slower, higher caps.

Two guards keep that from becoming an infinite engine: **fallout is inert** (it poisons water and
decays, but never charges or detonates again, and rad steam condenses to water rather than breeding more
fallout), and **detonations are capped at six per game tick** — a seventh only heats nearby fissile fuel
and shoves. Blasts never spawn item loot, so a chain cannot also produce infinite gunpowder items.

### Item drops are super rare
Reaction drops are clamped to at most 1 in 500,000 per reaction tick (`drops.reactionDropChance`,
default `0.000001`), and the per-particle and per-level caps still apply. Old configs cannot raise the
rate above the clamp, so a big lava/acid scene no longer rains items.

### Mycelium fruits properly
Mycelium only grows a mushroom where there is water within two voxels, and it grows a small mushroom
**voxel** on top of itself. The mushroom item only ever comes from that mushroom voxel dying, so
mushrooms never appear out of dry mycelium.

### Correctly tiny energy particles
Photons and electrons are now 2-pixel cubes; neutrons and protons are 3-pixel cubes instead of full
blocks. Their block shapes, models and item icons were all rebuilt. They leave a small particle trail
(END_ROD, electric spark, smoke, crit) and stay alive long enough to travel across a room.

### More element properties
Beyond weight and reactivity, every element now carries real per-element data (name-keyed maps in
`Voxels`, real-world values with sensible defaults), exposed for reactions and tooltips:
**toxicity**, **radioactivity**, **water solubility**, **electrical conductivity**, **melting point**,
**boiling point**, **flammability**. Radioactivity drives criticality through `Voxels.radioactive`
(fissile/fertile elements charge; decay products are inert), and `Voxels.toxicity` scales harm to
living matter.

### Calmer air
The pressure/wind field is gentler: weaker pressure→wind coupling, lower velocity retention, lighter
convection, a tighter vertical clamp, and reduced reaction/explosion pressure injection; particles
need stronger wind to be shoved and are moved less eagerly. Things no longer fly across the room.
(`airSimulation`, `vorticityConfinement`, `ambientAirPressure` still tune it.)

### Faster, leaner simulation
`airStep` no longer allocates a fresh grid per block per tick (reusable scratch buffer); the new
reaction pass has an id fast-path so only matching voxels scan neighbours; combustion no longer spawns
extra voxels in empty cells. Radioactivity lookups go through one `Voxels.radioactive` check.

### Osmium portal -> void particle lab
Craft an **Osmium** block, build a small rectangular frame (2-8 blocks wide, at least 3 tall, up to 8
wide/tall; frame is one block thick), then **right-click a frame block with flint and steel**. The frame
lights and stepping into it teleports you to `powdercraft:void_lab`, a data-driven void dimension with a
small circular super-flat island rimmed with containment casing. Its labs are built from full Minecraft
glass and every structure has a sealed glass roof. It contains a divided liquid tank, a tall sealed gas
cube, a narrow gas column, bulb-bottom heater/cooler/reactor stations, long skinny glass tube runs,
suspended bubble glasses with sealed sample chambers, and a return portal; natural mob spawns are cancelled
and nothing else generates, so it stays cheap. The built-in flat generator is all air outside the island.
The return portal (or falling back through any active portal) sends you to the dimension/coordinates you
left from. The island is generated once on server start or first entry.

### No vanilla overrides
Nothing is added under `data/minecraft`, so the vanilla recipe tree is untouched. The original
Powdercraft-only recipes and every `use_*_vanilla.json` / `use_*_mekanism.json` conversion remain in place.
The extra `from_vanilla_*` recipes live only in the `powdercraft` namespace: inputs are vanilla materials,
but they were audited so they do not duplicate each other or a plain vanilla recipe. Conflicting inputs
use distinct shaped patterns, and vulnerable single items were replaced (for example thermite now needs
an iron ingot plus the redstone item, so one iron ingot still makes nine nuggets). Recipes never consume their
own output; `powdercraft:water_element` is the base element and comes from reactions, drops or creative play.

### Survival: you need the material
In **survival**, the Atomizer can't conjure matter. You can only spray an element you actually have in
inventory, and full-block placement consumes a block. **Each element block equals 100 atomizer voxels**:
spraying spends 1/100 of a block per voxel (tracked per element on the wand); every 100 voxels removes
one block. Creative mode is unaffected. Crafting + reaction drops are how you obtain material in survival.

### Block drop for every element
Every element block has a block-drop loot table (`loot_tables/blocks/`, drop self, `survives_explosion`),
so anything you place you can break back, and reaction drops / `Voxels.itemFor` resolve to a real item.

### Colorful reactions, heat + type, radioactive
Reactions are no longer silent: each sheds a single `powdercraft:plus` pixel. Named pairs keep their
**real-life-inspired colour** — steam white, rust orange, acid green, thermite white, quench grey,
frost cyan, Cherenkov green, resonant vibranium cyan — and every other pair now gets its own generated
hue too, with heat only nudging it. The colours and 32 temperature shades are precomputed, so the extra
variety costs lookup time instead of per-tick colour maths. **Radioactive** reactions still shed extra
green/yellow/red specks (heat-brightened). Every successful reaction also rolls a rare drop; ordinary
reactions are rarer than cobble, while vibranium reactions are the prized exception.

### Sandboxels-inspired realism
New realistic reactions + real per-element properties (toxicity, radioactivity, solubility, conductivity,
melting/boiling points, flammability; see **More element properties**), balanced materials, and
heat/type-coloured effects. 

### Unique weight + reactivity
Every element has its own weight (0–255) and reactivity multiplier. Weight feeds both physics (through
buoyancy/density) and chemistry: light, nimble elements react faster; heavy elements react more slowly
but their reactions hit harder. Reactivity makes flame/acid/nitroglycerin noticeably livelier than
sand/glass/stone. Check any element's numbers by hovering it in the wand picker.

### More reactions, including real-world blocks
- Lava chars wood/logs/planks into **coal blocks**, sometimes dropping a coal item.
- Coal dust sitting next to lava slowly cooks into **gunpowder** after ~12 seconds of exposure.
- Lava + sand → glass; lava + water → stone/steam; lava + ice/snow → water.
- Flame spreads to wood and ignites oil, napalm and coal dust; water quenches flame into steam.
- Salt melts ice, dissolves in water and neutralises acid; acid dissolves powders, glass, ice and iron.
- Thermite melts iron blocks into lava; mercury eats gold blocks; steam freezes on ice back to water.
- Existing explosives, nuclear critical mass, void, clone, vibranium and machines still work.

### Ground reactions drop items
A reaction that happens on a supported voxel (something underneath it) can drop the reaction product
as a real item. The chance is multiplied when the surrounding voxels contain **all or most of that
item's crafting ingredients** — those ingredients are consumed, so this behaves like in-world
crafting. This is how a heated coal/water pocket condenses a gunpowder *item*, not just a gunpowder
voxel. The ledger follows the current recipe graph: gunpowder (water), thermite (refined obsidian),
nitroglycerin (gunpowder + wood + glass), oil (coal dust + water + glass), napalm (oil + lava), salt
(water + clay), gel (water), wood (water), mercury (refined obsidian + glass), ceramic (clay + coal
dust), brick (clay), deuterium (water + refined obsidian), TNT (gunpowder + clay + nitrate), paste
(clay + water) and tungsten (void + coal dust). Full-block ingredients such as containment glass are
approximated by their closest voxel (glass).

### Drop cap
`drops.maxDropsPerTick` (default 1) and `drops.maxDropsPerSecond` (default 1) cap reaction item
spawns **per level**. Big lava/acid scenes can no longer turn into an item-entity lag bomb.

## Elements

| Element | Type | Behaviour |
|---|---|---|
| Salt | powder | Melts ice/snow, dissolves in water, neutralises acid |
| Gunpowder | powder | Explodes when touched by fire/lava; chain-reacts |
| Thermite | powder | Very dense; burns into lava, melts iron blocks |
| Coal Dust | powder | Burns slowly; cooks into gunpowder next to lava |
| Sand | powder | Melts to glass near lava |
| Nitroglycerin | powder | Detonates on heat or random disturbance |
| Wax | powder | Melts into oil; seals/cools into a soft solid |
| Rust Powder | powder | Corrodes iron and metal |
| Oil | liquid | Floats on water, flammable, slows entities |
| Acid | liquid | Heavier than water, eats soft blocks and powders, rusts iron |
| Mercury | liquid | Very dense and toxic, amalgamates gold |
| Lava Element | liquid | 1400 °C; ignites, melts, chars wood, cools to stone |
| Gel | liquid | Very viscous, sticky, boils to steam |
| Napalm | liquid | Sticky burning liquid |
| Flame | gas | Rises, ignites, boils water into steam |
| Steam | gas | Rises, condenses on ceilings/ice |
| Smoke | gas | Tiny unique-coloured specks; cool smoke falls, hot smoke rises; own soot/acid/cold reactions |
| Poison Gas | gas | Heavy, sinks, poisons, absorbed by water |
| Shrink Gas | gas | Shrinks players to a one-pixel-wide, two-pixel-tall camera until milk; grants Jump Boost |
| Uranium / Plutonium | solid | Radioactive; plutonium reaches critical mass |
| Neutron / Photon / Electron / Proton | energy | Tiny projectiles with unique interactions |
| Void / Clone / Vibranium | special | Delete, copy, or absorb/charge |
| Chamber 1× / 3× / 6× | solids | Same sealed 16³ field in three physical frame sizes |
| Explosion Chamber | solid | Contains NITR/C-4/gunpowder blasts, turns pressure into steam/FE, wears and repairs |
| Heat Chamber | machine | Two violent element slots, no item output, hardcoded burn/FE, Forge energy and explosion charging |

## Config (`config/powdercraft-common.toml`)

Most numeric tuning is common-config only. Simulation settings has Gravity and Air toggles plus Low
(64×), Medium (128×) and High (256×) pixel fall-speed buttons; the shipped config uses High.

- `simulation.particleDelayTicks` (1), `simulation.simulationStride` (1),
  `simulation.simulationPassesPerStep` (2), `simulation.airStepInterval` (2),
  `simulation.maxReactionsPerStep` (96) — speed/load budget; passes run the whole voxel solve more than
  once per active tick, and `0` on the reaction budget disables reactions
- `simulation.simulationRangeChunks` (3) — chunks around each player that stay awake; `0` simulates all
  loaded chunks
- `simulation.energyDelayTicks` (1), `simulation.cloneIntervalTicks` (6),
  `simulation.thermiteMakesLava` (true)
- `simulation.brushRadius` (8), `simulation.brushBlockRadius` (2),
  `simulation.brushBlockFillChance` (0.35), `simulation.maxBrushRadius` (256),
  `simulation.brushDensityThreshold` (12), `simulation.brushBaseDensity` (1.0),
  `simulation.dispenserBrushDensity` (0.42), `simulation.brushDensityMax` (1.0),
  `simulation.brushWritesPerCall` (2000000), `simulation.placedVoxelSphereRadius` (2) — `brushRadius` is
  now the wand scaler, not a voxel radius; the other values tune full-globe size and fill density, and
  globes up to radius 64 automatically get enough writes to cross many 16³ fields even when
  `brushWritesPerCall` was left low by an older config
- `simulation.brushLevelOneRadius` (0), `simulation.brushLevelTwoRadius` (2),
  `simulation.brushLevelScale` (1.0), `simulation.brushHighLevelStart` (12),
  `simulation.brushHighLevelScale` (2.0) — the first three are legacy radius settings; scaler 0/1 place
  one voxel and 2–12 place that exact count inside one field, then fast globe growth resumes after 12.
  The Atomizer scaler no longer swaps chamber blocks.
- `reactions.extended_reactions.wormMoveChance` (0.10), `wormAerateChance` (0.033333),
  `wormSpawnChance` (0.35), `wormBrushDensity` (0.12) — worm behaviour; the last two stop a dense brush
  from duplicating worms and keep the placed density low
- `rendering.renderRefreshMs` (100), `rendering.maxRenderPixelsPerBlock` (2048),
  `rendering.maxDrawnQuadsPerFrame` (90000), `rendering.cullSameElementInterior` (true),
  `rendering.billboardBasisEpsilon` (0.08, legacy/unused) — client draw budget; identical liquid/gas
  interiors are hidden and oversized scenes thin out exposed pixels evenly without changing the 4096-voxel
  simulation
- `rendering.pressureStepInterval` (4), `rendering.fallSpeedMultiplier` (256.0, presets 64/128/256),
  `rendering.fallStepVariation` (0.35), `rendering.maxFallStepsLoose` (256),
  `rendering.maxFallStepsBlocks` (512), `rendering.contactLifetimeBoostTicks` (600),
  `rendering.contactLifetimeChance` (0.20),
  `rendering.colorVariation` (0.14), `rendering.pressureColorStrength` (0.22),
  `rendering.velocityColorStrength` (0.18) — physics speed, contact lifetimes and per-voxel colouring
- `rendering.reactionColorSaturation` (1.30), `reactions.extended_reactions.reactionSparkCount` (3),
  `reactions.extended_reactions.contactCondenseChance` (0.15),
  `reactions.extended_reactions.contactQuenchChance` (0.20),
  `reactions.extended_reactions.contactQuenchCooling` (220),
  `reactions.extended_reactions.contactFermentChance` (0.08),
  `reactions.extended_reactions.contactDecayChance` (0.05),
  `reactions.extended_reactions.contactPrismChance` (0.18) — reaction flash colour and the new direct
  voxel-to-voxel contacts; all are reloadable.
- `rendering.rainbowOnCreate` (true), `rendering.rainbowActivationTemp` (60),
  `rendering.rainbowActivationPressure` (25), `rendering.fireworkRainbowSpeed` (0.35),
  `rendering.exoticRainbowSpeed` (0.18) — fresh fireworks/exotic grains get a still rainbow hue that
  starts drifting only after heat, pressure or a reaction activates it
- `rendering.fireworkRocketCount` (8), `rendering.fireworkBurstCount` (3),
  `rendering.fireworkRocketSpreadVoxels` (0), `rendering.fireworkBurstPower` (2.0) — rockets burst at
  the exact parent voxel
- `steam_loop.maxExplosionRadiusVoxels` (32), `steam_loop.blastRadiusMultiplier` (2.0),
  `steam_loop.maxBlastRadiusBlocks` (3.0), `steam_loop.maxBlastParticles` (220),
  `steam_loop.blastAnimatedColors` (true), `steam_loop.blastColorAnimSpeed` (0.35),
  `steam_loop.blastColorPulseMix` (0.65), `steam_loop.blastSpillBlocks` (1),
  `steam_loop.blastSpillWrites` (96), `steam_loop.blastPowerVariance` (0.35),
  `steam_loop.blastChainChance` (0.5) — stronger, varied blasts with a blue/red colour pulse, a bounded
  cross-block spill and a hard particle budget that animation never raises
- `steam_loop.gasIgnitionTempScale` (0.75), `steam_loop.gasIgnitionChance` (0.65) — flammable gases catch
  more readily while solid and liquid ignition stays immediate
- `effects.shrinkCameraMode` (true), `effects.shrinkVoxelSize` (0.0625, camera width; height is twice this),
  `effects.shrinkPermanentUntilMilk` (true), `effects.shrinkMinScale` (0.03),
  `effects.shrinkJumpAmplifier` (1), `effects.shrinkDurationTicks` (72000),
  `effects.shrinkMaxDurationTicks` (72000), `effects.shrinkRefreshTicks` (20),
  `effects.shrinkVoxelLifetimeTicks` (600) — shrink stays until milk; duration values only reference
  saved state while permanent mode is on
- `effects.consumeWaterFood` (1), `effects.consumeWaterSaturation` (0.3),
  `effects.consumeGlucoseFood` (2), `effects.consumeGlucoseSaturation` (0.6),
  `effects.consumeGenericFood` (0), `effects.consumeMaxCount` (4096),
  `effects.consumeElementEffects` (true), `effects.consumeEffectTicks` (200),
  `effects.consumeEffectTierVoxels` (25), `effects.consumeEffectMaxTier` (8),
  `effects.consumeEffectMaxTicks` (24000), `effects.consumeCompoundEffects` (true),
  `effects.consumeCompoundTier` (1), `effects.consumeFireDamage` (0.5),
  `effects.consumeShrinkEffect` (true), `effects.consumeReachBlocks` (4.5) — direct grain eating,
  Chamber count picker, and potion level/duration compounding with voxels consumed
- `lifetime.enabled` (true) — particle dissipation on/off
- `lifetime.multiplier` (1.0) — scales every element lifetime
- `lifetime.coalToGunpowderSteps` (120) — lava exposure before coal becomes gunpowder
- `steam_loop.nitrEnergy` (12000), `steam_loop.c4Energy` (5000), `steam_loop.gunEnergy` (1200) — raw FE
  per contained blast, before the buffer cap
- `steam_loop.nitrPressure` (90), `steam_loop.c4Pressure` (35), `steam_loop.gunPressure` (10) — blast
  pressure converted to steam
- `steam_loop.pressureToSteamRatio` (6.0) — steam millibuckets per pressure unit
- `steam_loop.blastEnergyCapFraction` (0.05) — one blast fills at most 5% of an energy buffer
- `steam_loop.chamberBlastLimit` (12), `steam_loop.chamberRepairPerIngot` (4) — chamber wear/repair;
  both furnace-like chamber UIs have exactly two matching element/charge slots and no item output
- `steam_loop.steamDeviceRange` (8), `steam_loop.turbineSafeFill` (0.80),
  `steam_loop.turbineOverpressureDamage` (1) — Mekanism device search and safe turbine fill
- `steam_loop.evaporatorHeatPerEvent` (5000), `steam_loop.fusionHeatPerEvent` (500000) — heat fed to
  Thermal Evaporation / Fusion Reactor setups
- `reactions.hydrogenFusionAlternative` (false), `reactions.oilNeutronOnly` (false),
  `reactions.waterElectronSplitting` (true) — documented alternative chemistry routes
- `reactions.hydrogenFusionPressure` (50), `reactions.hydrogenFusionHeat` (1000),
  `reactions.hydrogenFusionPressureGain` (30), `reactions.hydrogenFusionElectronChance` (0.10),
  `reactions.tungstenPressureDelta` (0.5), `reactions.wifiPressureThreshold` (15),
  `reactions.goldSpawnTemp` (1200), `reactions.waterReactionSkipChance` (0.75)
- `reactions.extended_reactions.*` — all new chemistry thresholds: `alkaliWaterChance` (0.55),
  `oxygenIgniteChance` (0.35), `carbonationChance` (0.18), `heavyWaterNeutronChance` (0.30),
  `exoticNeutronChance` (0.08), `plutoniumNeutronPressure` (25), `plutoniumNeutronChance` (0.20),
  `poloniumDecayChance` (0.01), `soapVirusChance` (0.18), `platinumCatalystChance` (0.20),
  `nitroPressureChance` (0.02), `nitroPressureThreshold` (25),
  `gravityBombDelayTicks` (100), `gravityBombPush` (60), `gravitonPullChance` (0.30),
  `waterFreezeTemp` (0), `waterBoilTemp` (100), `electricSparkChance` (0.30),
  `liquidOxygenReactionChance` (0.45), `ozoneFormChance` (0.08), `spongeAbsorbChance` (0.30),
  `gravityBombStickChance` (0.25), `exoticElectronChance` (0.06), `woodSawdustSpeed` (1.5),
  `rubidiumReactionMultiplier` (2.0), `gunpowderSparkChance` (0.50),
  `thermiteMoltenChance` (0.25), `thermiteMoltenTemp` (1400), `carbonCombustionTemp` (500),
  `aluminothermyTemp` (1200), `carbonationReleaseTemp` (40),
  `brokenElectronicExoticCharge` (60), `gravitonSampleRadius` (6),
  `gravityBombRadius` (4), `gravityBombSteps` (3), `steamReturnChance` (0.25), plus the
  legacy diesel/refrigerant/dry-ice/yeast/gold/CLST thresholds
- `powder_toy.heatSimulation` (true), `powder_toy.newtonianGravity` (true),
  `powder_toy.ambientHeatSimulation` (true), `powder_toy.waterEqualisation` (true),
  `powder_toy.airSimulation` (true), `powder_toy.radioactiveEnergyBuildup` (true) — behaviour toggles
- `powder_toy.ambientAirTemperature` (22), `powder_toy.ambientAirPressure` (0),
  `powder_toy.vorticityConfinement` (0.10), `powder_toy.gravityStrength` (8.0, max 20),
  `powder_toy.gravPowerMultiplier` (60.0), `reactions.extended_reactions.gravityPullBlocksPerSecond` (12.0),
  `reactions.extended_reactions.gravityCubeVoxels` (6),
  `reactions.extended_reactions.gravityEntityPullStrength` (0.30),
  `reactions.extended_reactions.gravityEntityPullCap` (1.5) — air and Newtonian gravity tuning; GRAV pulls
  inside a 6×6×6 cube at twelve blocks a second while its 60× multiplier scales attraction strength
- `reactions.extended_reactions.gravityReachBlocks` (1),
  `reactions.extended_reactions.gravityLocalReachVoxels` (3),
  `reactions.extended_reactions.gravityPackedReachBonus` (0),
  `reactions.extended_reactions.gravityFarReachBlocks` (1),
  `reactions.extended_reactions.gravitySamplesPerStep` (256),
  `reactions.extended_reactions.gravityFarRaysPerStep` (0),
  `reactions.extended_reactions.gravityMaxMovesPerStep` (100000),
  `reactions.extended_reactions.gravityPassesPerStep` (5) — legacy keys are kept so old configs load, but
  the cube uses only the sample/move caps and extra post-movement passes; settings are snapshotted on reload
- `powder_toy.gravitonPullBlocks` (12), `powder_toy.gravitonSpeedBlocksPerSecond` (16.0),
  `powder_toy.gravitonSampleRadius` (12), `powder_toy.gravitonSamplesPerPull` (20),
  `powder_toy.gravitonSelfPull` (true), `powder_toy.gravitonSourceMerge` (true),
  `powder_toy.gravitonEntityPullStrength` (0.65), `powder_toy.gravitonEntityPullCap` (1.5),
  `powder_toy.gravitonEntityPullRadiusBlocks` (8) — the singularity folds GRAV/GPMP/GRAVITON into its
  core and pulls mobs, players and items toward it
- `powder_toy.gravityBombArmPressure` (3.0), `powder_toy.gravityBombPressureFalloff` (1.0),
  `powder_toy.gravityBombEntityImpulse` (0.45), `powder_toy.gravityBombEntityImpulseCap` (1.2) — bomb tuning
- `powder_toy.gelStickXZ` (0.25), `powder_toy.gelStickY` (0.5), `powder_toy.gelBounceMinDownSpeed` (0.05),
  `powder_toy.gelBounceHorizontalRetention` (0.5), `powder_toy.gelBounceVerticalRetention` (0.55),
  `powder_toy.gelSlowdownTicks` (60), `powder_toy.gelSlowdownAmplifier` (1),
  `powder_toy.playerPushMinSpeed` (0.03), `powder_toy.playerPushFootOffset` (0.1) — gel and pushing tuning
- `drops.dropScale` (0.0025) — global 20× reduction applied to every Powdercraft drop; the vanilla-equivalent
  item is always rolled first, and element returns are extremely rare
- `drops.reactionDropChance` (0.000001, hard-capped at 0.0000002) — recipe-drop roll
- `drops.maxDropsPerTick` (1), `drops.maxDropsPerSecond` (1) — the drop cap
- `life.seedGrowChance` (0.10), `life.acornGrowChance` (0.08), `life.treeTrunkHeight` (14),
  `reactions.extended_reactions.treeTrunkRadius` (2), `treeWoodPerStep` (2), `treeLeavesPerStep` (6),
  `treeCanopyRadius` (6), `treeCanopyLayers` (11), `treeCanopyAttemptsPerStep` (96),
  `treeBirchHeight` (12), `treeBirchRadius` (3), `treeSpruceHeight` (15),
  `treeSpruceRadius` (3),
  `mushroomStemHeight` (2), `mushroomCanopyRadius` (3),
  `mushroomCanopyAttemptsPerStep` (16), `mushroomSpawnChance` (0.02),
  `mushroomDieChance` (0.0125), `wormMoveChance` (0.10), `wormAerateChance` (0.0333),
  `woodSawdustChance` (0.05), `antBiteChance` (0.01), `antMoveChance` (0.15),
  `antTrailChance` (0.08), `bloodClotTemp` (80), `bloodClotChance` (0.02),
  `gooDripChance` (0.10), `gooViscosity` (8) — trees, mushrooms, ants, worms, blood and goo, all
  under `reactions.extended_reactions`
- `reactions.cloneCopies` (3), `reactions.cloneDupeChance` (0.25), `reactions.cloneResetOnTouch` (true),
  `reactions.virusImmuneElements` (soap, void, clone, gravity, heater, refrigerant, gravity bomb) —
  Clone and virus tuning
- `reactions.radio*` (per-energy photon/neutron/proton/electron/blue/red/photon-ray chances and gains) —
  every energy species reacts differently with radioactive matter
- `clearing.clearRadius` (64), `clearing.clearMaxBlocks` (4096) — the `=` key

## Notes / warnings

- Gunpowder explosions respect the `tntExplodes` gamerule. Thermite lava, flames and acid can wreck
  builds, and a Clone pixel emitting a liquid will happily flood the world. Raise `particleDelayTicks`
  if the simulation causes lag, and use `=` to clean up.
- Adding an element: subclass `ParticleBlock` in `Elements.java` (pick `Kind` + density), register it
  in `ModBlocks`, add it to `WandPalette` (so the wand and picker know about it), and add a
  texture/model/blockstate/loot/lang entry. For voxel behaviour also add the element to `Voxels`
  (weight, reactivity, lifetime) and a case in `VoxelSim.react`.
