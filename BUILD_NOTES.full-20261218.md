# Powdercraft Build Notes - 10x Pixel Fixes & Sprite Personality

## Reference Annex (user-supplied 2026-12-16, for upcoming phases)
Reactions/compounds sources:
1. Five basic reaction types + product prediction (LibreTexts): https://chem.libretexts.org/Courses/Valley_City_State_University/Chem_121/Chapter_5%3A_Introduction_to_Redox_Chemistry/5.3%3A_Types_of_Chemical_Reactions
2. Common reaction types incl. redox (Dummies): https://www.dummies.com/article/academics-the-arts/science/chemistry/the-common-types-of-chemical-reactions-194231
3. Synthesis/decomposition/displacement, homogeneous vs heterogeneous (PCC): https://products.pcc.eu/en/academy/types-of-chemical-reactions
4. Qualitative inorganic analysis (Wikipedia): https://en.wikipedia.org/wiki/Qualitative_inorganic_analysis
5. Cation tests with NaOH + ammonia tables (Open University): https://www.open.edu/openlearncreate/mod/page/view.php?id=191539
6. Precipitate colours poster (RSC/Compound Interest): https://edu.rsc.org/download?ac=17602
7. Briggs-Rauscher oscillating reaction (CU Boulder): https://www.colorado.edu/lab/lecture-demo-manual/x870-briggs-rauscher-reaction-oscillating-clock
8. Iodine clock (UW): https://chem.washington.edu/lecture-demos/iodine-clock-reaction
9. Luminol cold light (RSC): https://edu.rsc.org/resources/chemiluminescence-of-luminol-a-cold-light-experiment/823.article
Colors:
10. Flame tests (Chemguide): https://www.chemguide.co.uk/inorganic/group1/flametests.html
11. Flame test + spectra (LibreTexts): https://chem.libretexts.org/Bookshelves/Analytical_Chemistry/Qualitative_Analysis_of_Common_Cations_in_Water_(Malik)/2%3A_Experimental_techniques/2.6%3A_Flame_test
12. Colours of complex metal ions (Chemguide): https://chemguide.co.uk/inorganic/complexions/colour.html
13. Colour in transition metal compounds (RSC): https://edu.rsc.org/resources/ultraviolet-visible-uv-vis-spectroscopy-colour-in-transition-metal-compounds/4010249.article
14. Transition metal ion colours poster (RSC/CIC): https://edu.rsc.org/download?ac=14881
15. Pyrotechnic colorant table (Wikipedia): https://en.wikipedia.org/wiki/Pyrotechnic_colorant
16. Science of fireworks / why blue is hard (NOVA): https://www.pbs.org/wgbh/nova/article/fireworks-chemistry-colors
17. Light and colour in fireworks (Imperial): https://ch.ic.ac.uk/local/projects/gondhia/lightcolour.html
18. pH and colour change (ACS): https://www.acs.org/middleschoolchemistry/lessonplans/chapter6/lesson8.html
19. Indicators and titrations (Imperial): https://ch.ic.ac.uk/rzepa/aptonge/mdl/indi/indicator.html
20. Chemiluminescence and glow sticks (Temple): https://sites.temple.edu/chemdemo/2024/10/24/chemiluminescence/
Fantasy/magic:
21. Alchemy (WHE): https://www.worldhistory.org/Alchemy/
22. Why alchemy in fantasy (Conversation): https://theconversation.com/why-the-ancient-promise-of-alchemy-is-fulfilled-in-reading-109497
23. Brief history of alchemy (Kent): https://blogs.kent.ac.uk/specialcollections/?p=3299
24. Alchemy Is Magic (TV Tropes): https://tvtropes.org/pmwiki/pmwiki.php/Main/AlchemyIsMagic
25. Why we love elemental fantasy (Fantasy-Faction): https://fantasy-faction.com/2024/why-do-we-love-elemental-fantasy
26. Classical elements (Simple Wikipedia): https://simple.wikipedia.org/wiki/Classical_element
27. Fantasy Metals (TV Tropes): https://tvtropes.org/pmwiki/pmwiki.php/Main/FantasyMetals
28. Fantasy metals vs real chemistry (Sharon Hill): https://sharonahill.com/fantasy-metals-not-all-bolognium/
29. Greek fire (Wikipedia): https://en.wikipedia.org/wiki/Greek_fire
30. Sanderson's First Law (hard vs soft magic): https://brandonsanderson.com/sandersons-first-law/
Mapping to mod state: five-types covered piecemeal (synthesis=valence ionic block,
displacement=E°/halogen ladder, decomposition=phase/peroxide, combustion=fuel system);
qualitative precip tests partial (BASE=NaOH proxy; NH3 needs a new AMMONIA element);
flame colours via Voxels.flameColor table; complex-ion colours via tints (Cu2+ blue etc.
in E°/precipitation salts); pyrotechnic hues deployed (blue deliberately weak);
pH tint deployed; chemiluminescence branches deployed. Gaps pulled forward now:
Briggs-Rauscher oscillator + luminol (below). Fantasy section = design compass only
(Sanderson: hard-rules system; fantasy metals get real-chemistry behaviour first).

## Vanilla Mechanics Annex (user-supplied 2026-12-16, links 1-100)
Vanilla wiki mechanics (1-25): minecraft.wiki/w/Entity#Motion_of_entities, Player#Movement,
Sprinting, Sneaking, Jump_boost, Slipperiness (redirects to April-Fools potato effect - dead
page), Terminal_velocity (redirects to Entity#Motion), Knockback, Hitbox, Bounding_box, Tick,
Random_tick, Redstone_dust#Redstone_mechanics_detail, Redstone_circuits/Tick, Falling_block,
Water_(fluid)#Physics, Lava#Physics, Water_current, Damage, Armor#Reducing_damage,
Attack_cooldown, Enchanting#Mechanics, Piston#Mechanics, Elytra#Mechanics, Boat#Mechanics.
Key constants read 2026-12-16 (Entity motion table + Tick, in full):
- Entity motion = 3 ops/tick (acceleration, drag multiply, position); ORDER differs per kind
  and changes terminal velocity. Living: order Pos,Accel,Drag; g=-0.08, dragV=0.98,
  dragH=0.91 x ground friction (0.6 default, 0.8 slime, 0.98 ice/packed/frosted, 0.989 blue
  ice); terminal 3.92 m/t (78.4 m/s). Items/falling blocks/TNT: Accel,Pos,Drag; g=-0.04,
  dragV=0.98, terminal 1.96 m/t. Projectiles g=-0.03..-0.07 drag 0.99. Fireballs +0.10
  (buoyant), drag 0.95. Closed forms per ordering on the page (drag^n series).
- Player movement: walk accel 0.098/tick, terminal walk 4.317 m/s (a/(1-r), r=0.546 ground),
  sprint x1.3 = 5.612 m/s; flying accel 0.049 drag 0.91 ~10.89 m/s. Ladder descent cap ~3 m/s.
  Sneaking: slower accel, edge-stop, detection radius cut.
- Tick: fixed 20 TPS (50 ms), MSPT budget is the real constraint (PerfProbe framing agrees);
  loop order: scheduled block ticks -> fluid ticks -> chunks (spawn/weather/random) -> block
  events -> entities -> block entities. Scheduled-tick priorities -3..3 (repeaters/comparators
  only deviate), block before fluid, JE cap 65536/tick. Random tick JE default speed 3 per
  4096-subchunk: median interval 47.3 s, mean 68.3 s (geometric) - the same budget logic as
  our KMC half-cadence gate. Fire uses scheduled ticks 30-40 gt, not random ticks.
  Redstone tick = 2 gt (JE community term, no hard unit; Bedrock P/C-tick phases official).
- Knockback: base melee 1.552 blocks horizontal, +2.586/enchant level (KB II = 6.724),
  sprint-hit adds more; vertical 0.8125 -> 1.0 with any KB level. (Explosion shove analog.)
- Pistons: push <=12 blocks, extension 2 gt after start delay; abort-retract if blocked.
- Falling blocks: entity falls straight, despawns to item after 600 gt (100 gt into void);
  one update can chain-collapse a region (our wake-neighbours analog).
- Hitboxes: entity-entity overlap applies small horizontal push proportional to overlap;
  NO vertical entity-entity collision (stacking from above is legal).
- Elytra: drag grows with speed; sharp turns bleed speed fast (hairpin = safe landing),
  gentle turns little - velocity-dependent turning loss, not a fixed drag.
- Boats: thrust exponential-approaches v_max where thrust=drag; reverse thrust = 1/8 forward;
  torque yaw drag-capped; JE boat sinks in downward-flowing water.
- Armor: durability -1 per 4 HP incoming (min 1) per piece; protection covers most damage
  types except void/kill/powder-snow-without-leather etc. (full table on page).
Mappings/tooling (26-35): Yarn/intermediary/Quilt/Lorenz/mapping-io are Fabric-ecosystem name
systems - NOT applicable (we build against Mojang official mappings). MCPConfig (#28) is the
Forge-relevant one (1.20.1 decompiled sources reference). Linkie (#32) browser useful only
for cross-loader name lookups.
Fabric APIs (36-50): wrong loader for this mod - design references only (movement tutorial,
fluid transfer api analog to DustWorld put/swap transfers, entity events).
Forge/NeoForge (51-60): THE applicable stack. #58 (1.20.x entity events in Forge source) is
the exact API surface this mod targets; NeoForge (55-57) is the successor line - migration
reference only while we stay on Forge 1.20.1.
Sponge/Bukkit/Paper (61-72): wrong server stacks. #67 Paper patches/sources = genuinely
useful readable vanilla+diff source; #70-71 tick config concepts (MSPT-oriented) transfer.
Physics/tick mods (73-85): study references. Lithium (76) entity/block optimisation ideas
(several already independently adopted: slab rebuilds, KMC gate, delta sync); Carpet/TIS
(73,83) tick-timing laboratory methods; Sodium (77) renderer (we stay immediate-mode by
crash-history decision); Create (88-89) kinetic-energy mechanical systems if ever modelled;
Simple Magnets (80) custom entity physics example.
Physics engines (86-93): Bullet/jMonkeyEngine assessed before on the GPU/ECS decisions -
rejected for this mod (JVM server-side cell sim by design).
Protocol/bots (94-100): Prismarine-physics reimplements the exact vanilla integrator above
in JS - useful as a validation oracle for creature/dust motion models if we ever audit them;
Mineflayer/minecraft-data are test-harness references only.

## Forge Infrastructure Annex (user-supplied 2026-12-16, links 1-100)
Forge core (1-15): MinecraftForge repo + wiki + docs + files server; MCPConfig (#5, the
decompile/mapping config ForgeGradle consumes - our readable vanilla source comes from
this pipeline), ForgeGradle (#6, our build plugin), EventBus (#7). 1.20.x source trees:
registries (#8, DeferredRegister - ModBlocks pattern), event (#9, our hooks surface),
capabilities (#10, unused by this mod), network (#11 - we sync via BlockEntity update
packets + one-edge ResyncPacket instead of SimpleChannel), fml (#12), @Mod (#13).
Issues/discussions (#14-15) = upstream bug lookup only.
NeoForge (16-30): the successor fork and its tooling (NeoGradle/NeoForm/ModDevGradle/
FancyModLoader/bus 1.20.x->modern build/request concepts). Reference only while this mod
targets Forge 1.20.1; docs.neoforged.net concepts (registries/events/networking/
capabilities) describe the modern API shape, not ours.
Docs/tutorials (31-45): docs.minecraftforge.net/en/latest = CURRENT version docs, not
1.20.1 (version-pinned API truth lives in the 1.20.x source tree, #8-12 above / #53-55).
Concepts that transfer unchanged: registries/DeferredRegister (76), blocks/items (36-37),
config ForgeConfigSpec (44 - PowderConfig), commands (45), sides (90 - client/server
split discipline behind our isClientSide guards), resources/datagen (39-40, 77-85 -
models/sounds/recipes/loot/tags; this mod is code-defined content, datagen unused).
Mappings/tooling (46-55): MCPConfig + 1.20.x patches/ (#55) = decompiled vanilla with
Forge diffs (best exact-behaviour reference). AccessTransformers (#50), SpecialSource,
mergetool, Installer, ForgeAutoRenamingTool = build internals, not used directly.
Dependencies (56-65): FML loading internals, ForgeSPI, DiffPatch, securing/merging
tooling - build plumbing only; this mod stays dependency-free by design.
Example mods (66-75): MDK (67) template lineage of this project; MinecraftByExample (68)
teaching reference; Bookshelf/CreativeCore (69,71) utility libs deliberately NOT taken
(dep-free mod); Botania/TwilightForest/Create/ForbiddenArcanus = design references.
Registries/datagen/resources (76-85): see 31-45 verdicts.
Networking/capabilities (86-92): SimpleChannel/custom-payload docs describe the
packet APIs we bypass; attachments (89) is the 1.20.5+ successor to capabilities;
update-checker/credits (91-92) unused.
Cross-loader/build (93-100): Architectury/Connector = Fabric-on-NeoForge shims,
irrelevant to a Forge-only mod. ForgeGradle wiki (97) + Gradle (98) = our build system.
Community archive (100) = historical bug/workaround search only.
Read-verified addendum (docs actually fetched 2026-12-16):
- Versioned docs DO exist at docs.minecraftforge.net/en/1.20.1/ (selector: 1.21.x/1.20.x/
  1.20.1/1.19.x) - use those URLs, not /latest/, for API truth on this mod.
- Capabilities concept page is 404 at /latest/concepts/capabilities/ (moved under
  datastorage/); irrelevant here regardless.
- Registries (1.20.1 = latest text): two routes - DeferredRegister (recommended;
  create(registryKey, modid), register(name, supplier) -> RegistryObject, attach to mod
  bus) or RegisterEvent. Dynamic registries are data-file-only. Never query registries
  mid-registration (NeoForge doc states it as a hard danger note).
- Events: game bus = MinecraftForge.EVENT_BUS; mod bus =
  FMLJavaModLoadingContext.get().getModEventBus(); @Mod.EventBusSubscriber auto-registers
  static handlers to the game bus. NeoForge differs: mod bus is a constructor parameter,
  annotated handlers must be static, many mod-bus events fire in parallel.
- Networking: 1.20.1 SimpleChannel via NetworkRegistry.newSimpleChannel(channelId,
  protocolVersionSupplier, clientAccepted, serverAccepted); sendToServer / sendTo(player).
  NeoForge is a different world: RegisterPayloadHandlersEvent + typed payload registrar
  (post-1.20.5 payload system). This mod bypasses both (BE sync packets).
- Sides: singleplayer integrated server still reports Dist.CLIENT physically;
  DistExecutor safe* variants wrap handler exceptions (Java 9+ invokedynamic change) -
  prefer plain isClientSide branching in common code, as this mod does.
- Config: ForgeConfigSpec.Builder push/pop sections; build() vs configure() (pair of
  spec + holder class); ModConfigEvent.Loading/Reloading arrive on the mod bus for ALL
  configs (check the supplied ModConfig object) - matches PowderConfig usage.

## 7-Phase Plan (2026-12-16, from reference annexes; P1/P2/P4 removed by user)
P1 Clean finish on exact-cell rendering: delete-or-dormant decision for offset/glide
   machinery (keep dormant), fracY-only sub-cell motion final, colour-cache by 16C temp
   bucket + tint version instead of blind 30 Hz recompute (biggest remaining CPU lever,
   zero visual change), remove [PCDIAG] log counters, rebuild-budget tuning.
P2 Sync hardening (Forge networking/sides lessons): audit delta-vs-keyframe cadence under
   overload, resync edge cases (fresh client, dimension change), packet size caps; keep
   BE-packet sync (SimpleChannel bypass is deliberate and documented).
P3 Five-reaction-types completion (LibreTexts/Dummies/PCC): audit synthesis/decomposition/
   single+double displacement/combustion coverage per family; drive energetics from the
   valence/bond-energy tables (ionic heat generalised); valence-capacity-limited
   consumption so stoichiometry reads correctly (e.g. 2:1 H2:O2 effects).
P4 Qualitative + colour phase II: indicator element (pH tint by neighbours), flame-test
   wire play (salt on wire in flame = pure emission colour), complex-ion colour rules
   extended (tetraammine/hexaaqua shifts on ligand change: Cl- blue Co, CN- effects).
P5 Pyrotechnics & energetics polish: star-colour purity rules done - add shell variety
   (comets/crossettes via existing Boom rings), chlorine-donor sourcing gameplay (salt
   near burst = blue unlocked), Greek-fire projectiles via existing hopper/pipe devices.
P6 Hard-magic rules bible (Sanderson): document conservation laws the sim actually obeys
   (matter/energy bookkeeping audit of morph/put rules), give VOID/EXOTIC/VIBRANIUM
   consistent internal rules + costs; fix the worst conservation violations found.
P7 Validation tooling: in-game debug overlay (awake fields, per-subsystem ms, changed
   cells/snapshot - the counters that diagnosed the bounce, productised behind a toggle),
   Carpet/TIS-style tick-timing lab scenes as saved fixtures, deploy checklist unchanged
   (hash-verify, game-closed rule). Dead-code sweep round 3 after P1 decision.
Explicit non-goals (settled decisions): retained VBO/GPU compute (AMD crash history),
worker-thread meshing (immediate-mode VertexConsumer is render-thread only), occlusion
queries (GL objects in renderer), Fabric/NeoForge port (Forge 1.20.1 target stands),
halo additive blending experiment (removed as P4 by user).

## Phase Batch v3 (user list 2026-12-17: reactions + emission spectra, links 1-100)
Source groups: acid-base/gas classics (1-15), emission spectra & glow (16-35), flame-test
metal colours (36-48), complex ions (49-62), pH indicators (63-72), oscillating/clock
reactions (73-82), luminescence & fire colour (83-92), classroom demos (93-100).
V1 Emission-spectrum model: one small spectral-line table per element drives flame tests,
   neon discharge, aurora and lightning colour from the same data (blackbody stays only
   for thermal glow - the blackbody-vs-emission distinction is the point). Neon's 12-hue
   rainbow lamp becomes the discharge colour per gas (argon violet, krypton lavender...).
V2 Gas classics: baking soda + vinegar fizz (exists - audit), elephant toothpaste
   (peroxide + iodide/blood catalyst foam - catalase rule exists), Alka-Seltzer
   (baking soda + citric acid + water -> CO2 burst), nucleation (Mentos exists).
V3 pH indicator family: split INDICATOR into real indicators with their ranges -
   phenolphthalein (colourless -> pink above pH 8), methyl orange (red -> yellow),
   bromothymol blue (yellow -> blue), litmus, red cabbage (anthocyanin full range).
V4 Oscillating systems: Belousov-Zhabotinsky travelling colour waves (reaction-diffusion
   on the liquid field - Turing-pattern style), keep BR + iodine clock + Landolt.
V5 Luminescence: fluorescence vs phosphorescence (glow-in-the-dark charge/decay), glow
   stick (peroxide + dye), bioluminescence (fish/plant), luminol (exists).
V6 Complex-ion colours: permanganate redox fade (exists - audit), vanadium rainbow
   (multi-stage oxidation colours), Prussian blue (cyanotype exists), thiocyanate deep red,
   chromium oxidation-state colours, nickel chloride hydrate shift.
V7 Classroom demos: dancing raisins (CO2 bubble buoyancy on a solid), oobleck
   (variable-viscosity cell), supersaturation crystal growth (exists - audit), thermite
   (exists), exothermic/endothermic bookkeeping guide text.
Status: queued. Read the relevant links per phase when it starts.

## Changes Made

### Bridge lead anchor fix (deployed D9DEEDA4...136AC, hash-verified)
- The remembered post now wins as the rope anchor in both modes (previously only when
  aiming at air), and it is only stored when no valid anchor exists, so aiming at the
  destination post no longer overwrites the start post you touched first.
- Connect detection widened from the exact aimed voxel to its 3x3x3 neighbourhood.
- Build: BUILD SUCCESSFUL. Jar SHA-256 D9DEEDA4716B2B86A7CA5F699AE62EA9D55C7204CE1010F1C2CE4B44686136AC.
  Deployed after the game closed; previous jar 898B42DC...59FCFC is in powdercraft-backup as
  ...-20261217-224426.jar.

### Bridge remake: top-of-post rope, suspended plank (deployed 898B42DC...59FCFC, hash-verified)
- Rope/plank restored to the palette. Rope placement now starts only at a post TOP
  (the component walk picks the topmost post cell nearest the aim; spans with no post
  top refuse rope). Aiming at a post stores its column as the remembered anchor, so
  stretching into air works without both posts in view.
- Sim: rope is held only when tied at both ends to post tops (two top anchors) or
  post-top-to-plank; a loose rope flops once its short construction anchor expires.
  Planks are held while their span ties to a post/solid, and rope-attached decks get
  the sag/sway relaxation (a second string to the other post completes the suspension).
- Build: BUILD SUCCESSFUL. Jar SHA-256 898B42DC40DA240CD882E9E29C4727306F8581E976F3D8E3B3CBD9FDA159FCFC.
  Deployed after the game closed; previous jar 81F146EF...ADCBE is in powdercraft-backup as
  ...-20261217-224017.jar.

### Bridge scrapped except posts (deployed 81F146EF...ADCBE, superseded)
- Rope and bridge plank removed from the Atomizer palette (flat + Bridge display tab)
  and their placement branch deleted; bridge posts keep their stacking behaviour.
- Rope/plank support rules removed from the sim: any existing rope/plank voxels now
  behave as loose powder and fall. Their element ids and block registrations are kept
  so old saves/items do not break; the span/sag code is now dead but harmless.
- Build: BUILD SUCCESSFUL. Jar SHA-256 81F146EF91F864F45D94B8A9A49D15755BD4A4D5CD356AE49453FB6028EADCBE.
  Deployed after the game closed; previous jar 2B11ACB4...31A56 is in powdercraft-backup as
  ...-20261217-223654.jar.

### Rope requires a post (deployed 2B11ACB4...31A56, hash-verified)
- Rope placement is now gated on the span reaching a bridge post: the component walk
  reports post presence and extendBridgePiece refuses rope otherwise. The solid-surface
  tie-off shortcut was removed, so rope can no longer start from a wall/ground/plank-only
  component. Planks are unchanged (they can still start a deck at the aimed cell).
- Build: BUILD SUCCESSFUL. Jar SHA-256 2B11ACB40B611482958992485F77CA0573E7880C071967F4ADD1105E42131A56.
  Deployed after the game closed; previous jar 1C9AEE50...FA980 is in powdercraft-backup as
  ...-20261217-223137.jar.

### Small breaks clear only the local quad (deployed 1C9AEE50...FA980, hash-verified)
- Punching/breaking a connected cluster of under 200 voxels now removes only the
  same-element voxels inside the 4x4x4 quad containing the hit voxel, instead of the
  whole element type (creative network wipe / survival cluster + radius-8 scan).
  Clusters of 200+ keep the previous full behaviour in both modes.
- This jar also carries the rope two-anchor rule + remembered anchor build below.
- Build: BUILD SUCCESSFUL. Jar SHA-256 1C9AEE50AEA633AD607704468889E65FE952DCF15DCF9F47E552A5B3D55FA980.
  Deployed after the game closed; previous jar 31423DCF...979DC is in powdercraft-backup as
  ...-20261217-222216.jar.

### Rope two-anchor rule + remembered anchor (built 8EC54C33...2298D992, deployed in 1C9AEE50)
- Rope now only stays up when its span ties two anchors together: post-to-plank, or two
  distinct anchor clusters (post-to-post, post-to-wall). A single-ended rope flops down
  as soon as its short construction anchor (16, was 48) expires.
- The wand remembers the last bridge piece touched (player persistent data, 5 min):
  aiming into air stretches from that piece even when it is off crosshair, so stretching
  across a gap no longer needs both posts in view at once.
- Build: BUILD SUCCESSFUL. Jar SHA-256 8EC54C33E2FED64FEE73E541AF631D67A5E116C38875F410F421578D2298D992.

### Bridge connect only to aimed bridge pieces (deployed 9B1E02B9...FEAC1, hash-verified)
- Point-and-connect previously fired for any surface hit, so aiming past the span at a
  background wall/ground laid the whole path to that background and routed around the far
  post. Connect now only fires when the voxel actually under the crosshair is a bridge
  piece (rope/plank/post, found by voxel raycast even with nothing behind it). Aiming at
  anything else stretches a burst outward instead.
- Build: BUILD SUCCESSFUL. Jar SHA-256 9B1E02B9C0BC8AEBD11D5979E3A98EFC3EA6A673084AF8A6C6948149DC6FEAC1.
  Deployed after the game closed; previous jar 4D171F41...84B31F is in powdercraft-backup as
  ...-20261217-221448.jar.

### Bridge placement: point-and-connect (deployed 4D171F41...84B31F, hash-verified)
- Aiming at any surface (post, plank, wall) with rope/plank selected now lays the whole
  A* path to that target in one emission (subject to survival material), instead of
  1-4 voxels per emission. Aiming into air stretches a burst of at least 8 cells per
  emission toward the paint point.
- Build: BUILD SUCCESSFUL. Jar SHA-256 4D171F4122187B5977D165398D366234F320610B0C35904AA49CF5847C84B31F.
  Deployed after the game closed; previous jar 31423DCF...979DC is in powdercraft-backup as
  ...-20261217-221243.jar.

### Anchor-to-anchor sag curve (deployed 31423DCF...979DC, hash-verified)
- Span walks now collect their anchor points (posts and solid tie-offs). With anchors at
  both ends, each cell's sag floor is interpolated along the chord between the extreme
  anchors, minus a parabolic sag (max depth at mid-span, 1 voxel per block of anchor
  distance, capped at 24). Single-anchor spans keep the flat floor from the previous build.
- Cells only droop down to their curve floor, so a span settles into the curve and stops;
  cells drawn below the curve are left alone.
- Build: BUILD SUCCESSFUL. Jar SHA-256 31423DCF021A93E8D6FBB9B532449C809674567F351FF3506168706AD6F979DC.
  Deployed after the game closed; previous jar C65BCB65...9461A is in powdercraft-backup as
  ...-20261217-220718.jar.

### Bridge loop: 3-voxel anchor, deck held by rope, catenary sag (deployed C65BCB65...9461A, superseded)
- Anchor search tolerance widened from 1 to 3 voxels (sampled every 4 voxels with a
  7x7x7 neighbourhood), so an endpoint slightly off the crosshair still counts.
- Planks are held while their span ties off to a post OR any solid (previously post only),
  so a deck hanging from rope tied to a wall/post stays up instead of falling off.
- Catenary-style sag: span walks now use 18-neighbour connectivity (a draped chain stays
  one component) and compute a per-span sag floor (lowest anchor Y minus a depth that
  grows with span length, 1 voxel per block, capped at 24). Held rope and plank cells
  droop one voxel at a time towards that floor, only when they stay connected afterwards;
  rope-attached planks also sway sideways. Longer bridges sag deeper, and the curve
  settles instead of the strand falling apart.
- Build: BUILD SUCCESSFUL. Jar SHA-256 C65BCB65D4B499D6409F0945CB045152FEC2ACAE1AC8FBC7F764057C1969461A.
  Deployed after the game closed; the intermediate 82D527B0 build was superseded before
  deployment. Previous deployed jar 9E4DDCE7...F3CE is in powdercraft-backup as
  ...-20261217-220555.jar.

### Bridge math review: loaded-solid tie-off (deployed 9E4DDCE7...F3CE, hash-verified)
- Audit of the bridge placement/span math: A* Manhattan heuristic is admissible, the
  21-bit coordinate packing is collision-safe for component-local spans, and the deck
  two-layer band (including the existing-two-deep case) is correct.
- One flaw found and fixed: readVoxel returns -1 for unloaded chunks and outside the
  build height as well as for full blocks, so rope near a chunk border counted empty
  space as a tie-off surface. Both the span walk and the solid tie-off check now only
  count -1 when the chunk is loaded and inside the build height.
- Build: BUILD SUCCESSFUL. Jar SHA-256 9E4DDCE735141DD06895BC2C0840891CFA2D977DE0A743737E9C99F103C0F3CE.
  Deployed after the game closed; previous jar F03F9A25...5EB4B is in powdercraft-backup as
  ...-20261217-215655.jar.

### Rope is a tied cable (deployed F03F9A25...5EB4B, hash-verified)
- Rope no longer relies on a vertical-chain test plus an expiring construction anchor
  (that is what made it slide down posts and fall apart once the anchor decayed). While
  its span touches a bridge post or any solid surface (new span flag 4), the whole tied
  line holds exactly as drawn. Draw a sagging curve by aiming downward if you want one.
  A span touching neither still falls.
- Rope can now tie off directly to a solid surface being aimed at (wall, ground, post):
  with no bridge piece in reach, the first cell is placed against that surface and the
  strand stretches from there.
- Build: BUILD SUCCESSFUL. Jar SHA-256 F03F9A258F4D090E82A9938E21D500D316DF28EBD47DB9305A5D956458C5EB4B.
  Deployed after the game closed; previous jar 7EAA8E4C...51126 is in powdercraft-backup as
  ...-20261217-215529.jar.

### Bridge pieces stretch and stack (deployed 7EAA8E4C...51126, hash-verified)
- Follow-up loop: bridge targeting now distinguishes aiming at a surface (build to that
  surface, from any distance) from aiming into air (build outward to the normal paint
  distance). The anchor is the first bridge piece met along the whole gaze ray with a
  one-cell neighbourhood tolerance, refined to its component point nearest the aim.
- Build: BUILD SUCCESSFUL. Jar SHA-256 7EAA8E4C7CACF19012B14676DAF2E076DB9A39BCD6C90126FEBDEA4FB9751126.
  Deployed after the game closed; previous jar C8D0D5EE...806CA40 is in powdercraft-backup as
  ...-20261217-215031.jar.

### Bridge pieces stretch and stack, first pass (deployed C8D0D5EE...806CA40, superseded)
- Rope and planks extend cell by cell from an existing bridge piece: the anchor is the
  last bridge piece along the whole eye->aim segment (one-cell tolerance), refined to the
  connected component's point nearest the aim. An A* path over empty cells then lays the
  next voxels one step at a time toward the aim, routing around obstructions.
- The existing strand's construction anchor (rope 48, plank 24) is refreshed on every
  extension emission, and checked before wind in the sim, so a span being stretched does
  not fall before it connects. Once it reaches a plank it is held by the span rule.
- Span detection is now global (crosses field borders via DustWorld reads) with a
  per-step cache, instead of the old local walk that stopped at field edges and after
  256 cells.
- Bridge posts stack straight up: aiming at an existing post extends that column;
  otherwise the column rises from the aimed cell (with a downward scan for the post
  under a mid-air aim).
- Follow-up loop: bridge pieces now always target the aimed surface (the default
  2-block paint distance put the target in empty air before the piece being aimed at,
  so rope/planks found no anchor and never spawned). Planks are drawn as a deck: A*
  spine clamped to a two-layer band (existing two-deep decks are recognised), then a
  sideways plank-form fill around the spine in layer 0 and layer 1 only. With no
  existing piece, the first plank spawns at the aimed cell and fills its strip.
- Build: BUILD SUCCESSFUL. Jar SHA-256 C8D0D5EE9129E15C23F939B839B98B23E166A01CE68AA88D775799648806CA40.
  Deployed after the game closed; previous jar 130B63BC...5F3FE6 is in powdercraft-backup as
  ...-20261217-213156.jar.

### Rope dangles; planks are held by the span (deployed 6FAF608A...8474F, hash-verified)
- Rope tied to a post now dangles: a cell only holds when its span reaches a
  post AND it sits in a vertical chain (rope/post above, or rope below). Horizontal rope
  therefore falls and piles into a hanging chain from the post instead of staying rigid.
- A span that reaches BOTH a post and a bridge plank becomes taut and holds.
- Bridge planks are now a falling powder, held only while their span still reaches a post,
  so posts + ropes + deck behave as one structure: two ropes from posts hold the plank.
- The span walk reports post contact and plank presence separately (bounded BFS reusing the
  shared visited stamps).

### Bridge set: post, plank, rope (deployed 11C0AE83...213C, hash-verified)
- Three appended voxels: BRIDGE_POST and BRIDGE_PLANK (STATIC, walkable - added to
  PLAYER_SOLIDS) and ROPE (POWDER string).
- Rope is held while its connected span reaches a post or plank (bounded BFS sharing the
  gel visited stamps); otherwise it falls. Anchored rope bridges therefore stay up.
- Palette: appended to Chemistry III (flat order) plus a new "Bridge" display tab;
  registration, lang and assets for all three.
- This jar also carries the S2 shallow-water height field and the stream-bridging fix.
- Not yet: true catenary sag (rope is held rigidly, not a verlet chain), dyeable railings,
  or material drops when a bridge collapses.
- Build: BUILD SUCCESSFUL. Jar SHA-256 11C0AE835FAC925494879CF429EF9F529957D3197EC5CFD64A017AF73484213C.
  Deployed after the game closed; previous jar 08395C24...CF2B59 is in powdercraft-backup as
  ...-20261217-210332.jar. The heap-dump JVM flag was also re-applied to instance.cfg while
  PrismLauncher was closed.

### Fluid phases: S2 shallow-water height field (built E1A582F2...D67D50C, deploy held - game running)
- S1 (stable fluids on the air grid) was already in the codebase: airStep does forces,
  semi-Lagrangian advection, divergence, a red-black SOR pressure solve and projection.
- S2 added: liquidHeightStep() builds a coarse 4x4x4 liquid-height field from the water-like
  voxels and biases each one's spread heading downhill (steepest descent). The existing
  spread physics still does the moving; the height field only supplies the gradient.
- Also included in this jar: the stream-bridging fix (no stray voxel under a clump painted
  on a surface).
- Build: BUILD SUCCESSFUL. Jar SHA-256 E1A582F28A80EBF08EEB44C66C973DE9B331F9CCE2CC1F66C25CE76ECD67D50C.

### Stagnant gas dissolves instead of piling at borders (deployed 08395C24...CF2B59, hash-verified)
- A gas voxel that cannot move at all in a drift pass - boxed in, wedged against a field
  edge, or held back by the field creation cap - now ages on a 1/8 chance instead of
  sitting there forever. Plumes dissipate instead of forming a permanent pile at their
  border.

### Structural stress + phosphorescence (deployed FA0C0E62...584DDF, hash-verified)
- Idea 4: brittle building solids (brick, ceramic, glass, quartz) now check support.
  A bounded flood fill (8 blocks) follows the connected solid/powder mass; if it never
  reaches a full world block, the voxel crumbles into rubble (glass -> sand, brick and
  ceramic -> clay dust, quartz -> powdered quartz) at a 1/140 cadence. Normal grounded
  builds are safe; long unsupported spans and piles with their base removed collapse.
- Idea 5: phosphorescence. Glowstone and Glow liquid absorb nearby light (photons,
  lightning, sparks, flame, glow motes, heat) into their charge byte, then keep emitting
  glow motes as the charge fades - glow-in-the-dark, distinct from being emissive.

### Reaction-diffusion waves + faceted crystals (deployed 6BBB70EF...F22A9, hash-verified)
- Idea 2: the Briggs-Rauscher oscillator is now a cyclic three-state CA (colourless ->
  blue -> amber -> colourless). A cell adopts the NEXT state when a neighbour already
  holds it, so fronts travel and curl into spirals instead of each voxel cycling on its
  own timer; rare spontaneous excitation seeds fresh waves.
- Idea 3: faceted grain growth. Ice fills concave crystal corners quickly and grows lone
  tips slowly; the sodium acetate front picks the most enclosed liquid cell; molten
  quartz crystallises preferentially where quartz contacts already exist.

### Gas/energy distance decay: no reset, no 8-block wall (deployed EAEF347C...1461D58, hash-verified)
- `src` (travel distance) was exchanged on gas-into-gas swaps, so a traveller inherited
  the destination's low distance and never aged out. Only the leading edge ever decayed,
  which is why the plume piled up behind it. The mover now keeps the larger of the two
  distances (both swap paths).
- The decay ramp is continuous (`dist / 16` from 24 cells, capped at 18) instead of
  starting hard at 64 and spiking into the 8-block cut-off.

### Runaway rad steam / spark / lightning (deployed CC2D6890...10743, hash-verified)
- RAD_STEAM and LIGH had no lifetime (permanent), so they accumulated forever.
  They now age out (180 and 60 ticks).
- Spark conduction along metals/water branched: a successful step made a new spark and
  only half the time removed the old one. It now MOVES - source always consumed, one new
  spark - so a wire cannot breed an exponential spark population.
- LIGH's spark burst cut from 1/6 x 2-4 to 1/12 x 1-2, and LIGH no longer triggers the
  fog-to-lightning conversion (only SPARK/ELECTRON do), breaking the LIGH -> spark -> LIGH
  feedback loop.

### OOM safeguards: heap dump + configurable field cap (deployed 204AF26F...87FFB0, hash-verified)
- Instance 674's JvmArgs now include -XX:+HeapDumpOnOutOfMemoryError and a HeapDumpPath
  inside the instance folder, so the next OOM leaves an hprof we can actually analyse
  (instance.cfg was backed up next to itself first).
- The dust field cap is now PowderConfig "maxDustFields" (default 4096, range 256..8192)
  instead of a hardcoded 8192: worst-case field heap halves (~1 GB at ~250 KB per field).
  Matter that would need a new field past the cap is simply not created.

### Less smoke, more spread (deployed BB43D786...78CAD, hash-verified)
- put() drops half of would-be SMOKE (same throttle pattern steam/lava already use), and a
  dying FLAME becomes smoke only half the time - the rest just goes out.
- Cool smoke no longer sinks 70% of the time: it now spreads sideways (mostly horizontal,
  with occasional slow sink/rise), and its clump cohesion is reduced from 35% to 15%, so
  it wisps instead of clotting.

### Range 0 = flat plane fill (deployed 8FDA15DC...18DDA, hash-verified)
- Range 0 now paints a one-voxel-thick patch in the aimed surface plane using the existing
  brushBits flat fill (the bit-wall painter), instead of a sphere/exact brush that kept
  accepting cells in front of already-painted ones. Repeated strokes spread across the face
  and cannot pile outward toward the player. The mirror-only front-cell exception is gone
  because it is no longer needed.
- The DustWorld surface brush variants from the previous build were reverted (unused).

### Range 0 paints the aimed surface layer (deployed 8654718E...D8944, hash-verified)
- Range 0 now targets the first empty cell of the aimed surface and restricts writes to
  that face layer: new brushSurface/brushExactSurface only accept a cell whose neighbour
  one step behind it (along the surface normal) is occupied or solid. Repeated strokes
  trace the surface instead of mounding toward the player.
- Applies to every element, so the earlier mirror-only special case is folded into this
  general rule. Misses (no surface) and the eraser keep the old behaviour; mid-air painting
  is unchanged.

### Range-0 front-cell targeting: mirror only (deployed E3CDA5C5...608153, hash-verified)
- Follow-up to the clumping fix: the exact-voxel front-cell placement now applies only to
  REFLECTION_GEL. Every other element, all other gels included, uses blob-centred
  placement.

### Range-0 clumping fix (deployed 3ACC2CFF...C72F6F, hash-verified)
- The exact-voxel front-cell targeting added for gel side painting was applied to every
  element, which made range-0 painting clump at one spot instead of spreading over the
  surface. It is now restricted to gels; other elements (and the eraser) use the original
  blob-centred placement.

### Gel drawing preserved (deployed DF7AB8B4...6142F6, hash-verified)
- Surface attraction is now mirror-gel only: other gels keep the exact shape you paint
  instead of being pulled onto the nearest wall.
- The mirror's two-voxel flattening only runs on filled patches (3+ gel neighbours), so a
  drawn mirror line (at most two neighbours) keeps its exact shape while thick coatings
  still flatten into a film.

### Gel surface attraction (deployed 27041841...DB3385, hash-verified)
- Free gels are pulled toward the nearest solid surface within 4 cells (1/2 gate, one
  cell per move) instead of raining straight past a wall. Once adjacent, the
  mother-seeded normal takes over and holds them, so painting works at normal distance
  instead of only with the brush flush against the surface.

### Gel sheet orientation: mother-seeded normal (deployed B075AAEA...E0590A, hash-verified)
- Ideas 1+2. The first gel voxel on a surface seeds a plane normal (the direction into
  that surface) in the low 3 bits of its heading byte; other gel cells inherit it from
  adjacent gel. While a solid is reachable along that normal (6-cell probe, gaps in the
  sheet tolerated), the gel is held - its gravity is oriented into the wall - and the
  mirror's sideways relaxation uses that same plane instead of re-detecting it (which
  could flip axis as the patch grew).
- If the surface disappears the normal is cleared and the gel falls normally again.
- Replaces the flood-fill hold from the previous build (no per-field stamp array).

### Gel hold bridges holes and thick piles (deployed 6FBC4CEE...B24424, hash-verified)
- gelStuck keeps the cheap 3-cell axis probe, then falls back to a bounded flood fill
  through connected gel looking for a solid. Small holes in the coating and piles thicker
  than the probe no longer detach the rest of the sheet, so the film stays on the wall.
- The visited stamps are a lazily allocated 4 KB byte array per field that needs the fill;
  the queue is only allocated when the fill actually runs.

### Mirror film spreads along the surface only (deployed A718570B...D7AE65, hash-verified)
- Excess mirror gel is no longer pushed off the surface. gelSpread now searches up to
  6 cells along the plane for a surface-adjacent empty cell and moves one step toward the
  nearest one; if the surface is full it stays thicker there instead of raining gel onto
  the floor. Sideways chance raised to 1/3.
- The stick probe itself is unchanged (solid within 3 cells through gel); the falling mess
  was the old off-surface fallback, and that gel was also what made the wall film look like
  it was not holding.

### Gels as surface-tension liquids; mirror film capped at 2 (deployed 3713FD4A...007620, hash-verified)
- Option 4: all gels are K.LIQUID now (GEL already was; SPEED_GEL, BOUNCE_GEL, SLIME_GEL,
  ADHESION_GEL and REFLECTION_GEL changed from POWDER). A stuck gel holds in the liquid
  branch too, via a short surface probe (solid within 3 cells, reached through gel).
- The two-voxel cap applies to REFLECTION_GEL only: a stuck mirror cell deeper than two
  voxels from the surface slides sideways along the plane into an empty surface-adjacent
  cell (1/4 chance per step). Painting a wall now builds a flat 2-voxel mirror film instead
  of a mound. Other gels stick and stack as before.
- friction: every gel uses the sticky 0.62 group.
- gelStuck was simplified from a flood fill to the 3-cell probe (no allocation, and it
  matches the 2-layer design).

### Mirror: reflection scale is always -1 along the plane axis (deployed B0EB75CB...564E39, hash-verified)
- The pose scale along the mirror axis was -sign instead of -1, so with the camera on the
  negative side of the plane the "reflection" was the identity transform - only some
  orientations actually reflected. The sign now only picks the min/max surface; the
  reflection is always -1 on that axis.

### Mirror: plane from the gel's thin axis (deployed CBA49202...789E47, hash-verified)
- The mirror axis was chosen from the camera direction, so turning the view could re-pick
  the plane and zoom the sampled image (north/west happened to work). It now comes from the
  gel's own extent: a flat patch is thin along exactly one axis, and that axis is its
  normal, independent of where the camera looks. Thick blobs with no clear thin axis still
  fall back to the camera axis. The plane sits on the surface nearest the camera along it.

### Mirror: UV matrix chain matched to the shader (deployed C90DCABC...544BCC, hash-verified)
- The UV projection now uses exactly the chain the shader uses:
  projection * RenderSystem modelview * event pose (computed before pushing the pose).
  It previously used projection * pose only, so a non-identity modelview base offset the
  sampled image - the face-on "very zoomed in" view, while grazing angles hid it.
- Quad size is back to 1.0x the gel billboard (no overlap) to cut pixel stacking at
  grazing angles.

### Mirror: later composite stage + quad coverage (deployed CEB04F37...5B4B6, hash-verified)
- The log showed the pass running cleanly (no exceptions; points capped, 16 fields,
  1 entity, 8 fields drawn, plane on the camera-side gel surface at x=18.47 with the
  camera at x=17.19), so the remaining problem is compositing/coverage, not the transform.
- Moved the pass to AFTER_TRANSLUCENT_BLOCKS: translucent blocks (glass, water) draw after
  block entities and could cover the mirror.
- Mirror quads are 1.4x the gel billboard so the white gel cannot peek around their edges.
- Point cap 512 -> 2048 so the centroid is not biased by scan order on larger patches; the
  diagnostic line logs once per game tick instead of every frame.

### Mirror: no self-reflection + dark backing (deployed D0077071...10333, hash-verified)
- The mirrored image re-rendered the gel itself, and a point on the mirror plane
  reflects to itself - so the white gel surface sat at the nearest depth inside the
  target and occluded everything behind it (the mirror read as a solid silver voxel).
  The gel is now skipped while the mirrored image is being built
  (MirrorPass.isRendering), while still being collected in the normal pass.
- The offscreen target is cleared to an opaque dark backing instead of transparent, so
  empty reflection areas read as dark glass instead of letting the white gel show through.

### Mirror: modelview sync for the gel quads (deployed ACBA6DA9...74E9BA, hash-verified)
- The raw POSITION_TEX draw reads ModelViewMat from the RenderSystem stack, not from the
  event PoseStack. The two are now synced (push, multiply the event pose,
  applyModelViewMatrix) around the draw, so the quads land where the UV projection assumes
  they do - the previous mismatch put them far from the gel voxels.
- The mirror log now prints axis, sign, plane, gel centroid and camera once a second, so a
  wrong plane is directly visible in latest.log.

### Gel wall painting, client-side adhesion, mirror pose (deployed FDE8CC1B...49740, hash-verified)
- Gel support is now a bounded flood-fill through the connected gel blob instead of a
  single-cell check: any gel in a blob that touches a solid (directly or through more gel)
  is held. Painting layer 2, 3... onto a wall now works for EVERY gel, not just adhesion.
  A free-floating blob still falls as a body. Queue capped at 128 cells; a stamp array
  avoids clearing 4096 entries per check.
- Adhesion effects run on the client as well as the server now (vanilla cobweb logic is
  client-side too; a server-only "stuck" was overridden by client movement prediction
  every tick). Gel sampling reaches across block borders via the neighbouring block
  entity, so it works on both sides.
- Mirror: fixed the dust re-render pose. The normal block-entity dispatcher translates the
  pose to the block before calling the renderer; the manual mirror call was missing that,
  so the mirrored dust was drawn near the world origin - the "reflection is so far away /
  off screen" symptom.
- Build: BUILD SUCCESSFUL. Jar SHA-256 FDE8CC1B996F4D745007867534F0FF7D49ED23979793FCD8C00DB5B1B1B49740.
  Deployed after the game closed; previous jar F9158673...B424A is in powdercraft-backup as
  ...-20261217-052532.jar.

### Adhesion reach across fields + mirror diagnostics (deployed F9158673...B424A, hash-verified)
- Adhesion/sticky gel sampling in DustBlock now crosses field borders: the ±2 voxel scan
  reads neighbouring dust fields instead of skipping out-of-block coordinates. Gel on a
  wall (or a layer just below the feet) is finally detected, so a single voxel should hold
  you like a cobweb. Crouching still shears the hold.
- Sticky gels also hold matter painted onto them: SLIME_GEL / ADHESION_GEL neighbours keep
  powders and liquids from falling (stuckToAdhesive, scheduled stripe + catch-up pass).
- Mirror: the pass still does not show up in game, so this build adds diagnostics instead
  of guessing. It logs `mirror: points=... fields=... entities=... fieldsDrawn=... axis=...
  sign=...` once a second and logs the first exception from each stage (pass, entity,
  dust) with a stack trace. Culling is disabled while the mirrored copy is drawn.
- Build: BUILD SUCCESSFUL. Jar SHA-256 F9158673E97DB619A99765582A80317767EF1F0CEC51B114898FC72B61EB424A.
  Deployed after the game closed; previous jar 48B2BD41...67B5B is in powdercraft-backup as
  ...-20261217-050759.jar.

### Mirror gel: per-voxel textured mirror pass (deployed 48B2BD41...67B5B, hash-verified)
- Replaced the scissor overdraw with a framebuffer-texture pass (option 3): the mirrored
  scene (nearby entities + dust fields through a reflected PoseStack) is rendered once into
  an offscreen TextureTarget. The mirror-gel voxels are then drawn as small camera-facing
  quads that sample that target by projected screen UV. The gel geometry IS the mask, so
  every voxel is a mirror piece, adjacent voxels join into one surface, and no stencil is
  needed.
- The target is window-sized, resized when the window changes, cleared transparent; the
  main framebuffer is re-bound before compositing. A recursion flag stops the mirrored
  dust pass from collecting mirrors again; every stage is guarded by try/catch.
- Limit: only entities and dust fields are re-rendered (not vanilla terrain), and
  mirror-in-mirror still shows the gel's opaque surface rather than a second bounce.
- Build: BUILD SUCCESSFUL. Jar SHA-256 48B2BD41C61EA17588AB5620E8AEF703618A7906DC33C0C5E2AB8E38A5167B5B.
  Deployed after the game closed; previous jar 93D73315...02006E is in powdercraft-backup as
  ...-20261217-045538.jar.

### Mirror extent + side-face painting (deployed 93D73315...02006E, hash-verified)
- Mirror: the pass used only the LOD-sampled visible gel voxels, so the screen rectangle
  was a tiny window and the plane could sit inside a thick blob (a "block big, zoomed
  face" mirror). The first mirror voxel seen in a field now triggers a full-field gel
  scan (capped, 6 fields/frame), and the plane is placed on the gel surface nearest the
  camera along the dominant camera axis instead of a centroid/normal average (which can
  cancel on thin sheets).
- Wand scaler 0: a single exact voxel now paints the aimed surface cell itself
  (voxelCentre of the last empty cell before the obstruction) instead of the blob centre,
  which buried side-face placements inside the pile. When the ray hits a full block, the
  location is stepped half a voxel out of the hit face, so floor() lands in the empty cell
  for side faces as reliably as for tops.
- Build: BUILD SUCCESSFUL. Jar SHA-256 93D73315548A3C945D69CFD49D67C2F495D7848C187AF6F17D70C1EE4602006E.
  Deployed after the game closed; previous jar 02155205...E2962 is in powdercraft-backup as
  ...-20261217-043319.jar.

### Mirror gel: experimental planar reflection pass (deployed 02155205...E2962, hash-verified)
- Supersedes the "not done" note below: a real reflection pass now exists.
- New client `MirrorPass`: the dust renderer records every visible REFLECTION_GEL voxel
  (world position + exposed-air face normals). At RenderLevelStageEvent.AFTER_BLOCK_ENTITIES
  the nearby entities and dust fields are re-rendered through a PoseStack reflected across
  the gel plane, clipped to the mirror's projected screen rectangle with a scissor. Depth
  testing is off during the pass so the reflected image overdraws the opaque gel surface.
- The plane comes from the dominant exposed-face axis of the gel voxels, so a mirror on a
  wall reflects across that wall. The pass only runs when mirror voxels were drawn this
  frame.
- Experimental by nature: there is no stencil, so the reflection fills the scissor rect
  rather than the exact gel shape; there is no depth occlusion; and the pass re-renders up
  to 8 dust fields and 24 entities. Every stage is guarded by try/catch, so a failure
  leaves normal rendering untouched.
- Build: BUILD SUCCESSFUL. Jar SHA-256 02155205D5E7EB1CA90F2ED18AEA81E5E16510D7B7C7A548734366681F7E2962.
  Deployed after the game closed; previous jar 0D5C7A0D...80125A is in powdercraft-backup as
  ...-20261217-042507.jar.

### Adhesion stickiness, voxel size default, mirror light (deployed 0D5C7A0D...80125A, hash-verified)
- Adhesion gel is now stickier than a cobweb (web uses 0.25/0.05/0.25): 0.20/0.04/0.20
  with the downward drift clamped. Crouching shears the hold: 0.50/0.85/0.50, so you drop
  fast instead of hanging.
- Voxel size default is 150 (was 180): ClientSimState, the quality-preset values, the
  custom slot seed and the settings screen fallback. The deployed prefs file already had
  voxelSizePercent=150, but the preset re-applied 180 over it on load - now it stays 150.
- Reflection gel: a mirrored step no longer re-scatters on the next bounce iteration, so
  photons leave along the exact mirrored axis instead of a random new direction.
- NOT done - honest limit: the mirror does not visually reflect the player or the
  surroundings. That needs a second, mirrored world render pass into a framebuffer and a
  projected texture on the gel surface; this renderer is immediate-mode block-entity quads
  with no retained buffers, and that kind of pass is a large, crash-prone renderer feature
  (AMD driver history on this instance). The gel mirrors light particles in the sim and
  stays put; real planar reflection would be a separate project.
- Build: BUILD SUCCESSFUL. Jar SHA-256 0D5C7A0D84BB2473F1358BB54C97985727825D19C37E5E3086961B169180125A.
  Deployed after the game closed; previous jar 6928DE22...F64D is in powdercraft-backup as
  ...-20261217-040444.jar.

### Portal link cleanup after breaking an orb (deployed 6928DE22...F64D, hash-verified)
- Root cause of the odd teleport after break-and-replace: the saved orange/blue link could
  outlive its orb. registerAuto only checked that the old field's block entity existed,
  and removing a dust field never dropped its link, so a later teleport read a dead orb's
  centroid and facing.
- DustBlock.onRemove now drops both links when a dust field is replaced or removed (not on
  chunk unload). registerAuto validates that the linked field still CONTAINS that portal
  colour (fieldHas), not merely that a block entity exists there.
- Removed the radius-8 fallback scan that re-registered any nearby orb: it could hijack
  the link and send the traveller somewhere unrelated (e.g. beneath the platform). A stale
  link is now cleared and the traversal fails safely until a portal is placed again.
- Orb-centroid cache is keyed by field + colour (one field can hold both) and invalidated
  per field. The mapped exit offset is clamped to the exit orb's aperture (0.35 blocks), so
  a rotation cannot place you a block off the orb and off the platform.
- Build: BUILD SUCCESSFUL. Jar SHA-256 6928DE22D3C0B45E4CBBDE49B3269828220DB79B118091DED9B5D1854D55F64D.
  Deployed after the game closed; previous jar B69263E1...F7D2 is in powdercraft-backup as
  ...-20261217-035940.jar.

### Element names + reaction guides for the qualitative set (deployed B69263E1...F7D2, hash-verified)
- 17 registered blocks had no lang entry, so the Atomizer tooltip showed raw ids
  (`block.powdercraft.cobalt_hydroxide`). Added block + item names for all 17: the ammonia
  suite, the cation solutions, the hydroxide precipitates, molten gallium, Greek fire and
  the universal indicator.
- 8 of them had only the generic kind fallback for "Reactions"; added specific guides that
  match the code: amphoteric hydroxide redissolution (Al, Zn), Fe(OH)2 air oxidation to
  Fe(OH)3, hydroxide dehydration in lava, cobalt pink/blue ion equilibrium, nickel ammine
  tint, and the Pb hydroxide non-redissolution test.

### Portal bounce + exit impulse (deployed 3C6A401E...91168D, hash-verified)
- Cooldown cut from 10 ticks to 2: bouncing A<->B now re-triggers on every pass like Portal,
  while a same-tick re-entry is still refused.
- Exit is a real spit-out: the normal component of the exit velocity now has a floor of
  0.30 (tangential motion kept), so a slow walk-in still leaves the exit face instead of
  being set down on the block in front of the portal. Exit offset raised 0.22 -> 0.40 so
  the body clears the orb before physics resumes.
- Camera still untouched (rotation is never written on traversal).
- Build: BUILD SUCCESSFUL. Jar SHA-256 3C6A401E2DEF6B188F48B12C796C2502F7A07635113ECD076EB5BC71C891168D.
  Deployed after the game closed; previous jar E3A8417E...08C212 is in powdercraft-backup as
  ...-20261217-033523.jar.

### Portal/gel follow-up: wall sticking + camera untouched (deployed E3A8417E...08C212, hash-verified)
- Gels now stick to the sides of full world blocks, not only to dust voxels: `gelStuck`
  treats a field-edge neighbour (n < 0, a non-dust block) as a solid surface. All six
  sides, and it applies to every gel through `Voxels.isGel`.
- Portal traversal no longer changes the camera: entity rotation (yaw/pitch) is left
  exactly as it was - only position and velocity are transformed. Non-player entities
  keep their rotation too.
- Direction rule (Portal/Source, unchanged): matter enters the bright face of A moving
  -A.face and leaves the bright face of B moving +B.face, with the shortest rotation
  between them. For two portals facing each other this is a straight tube, and the two
  directions are independent: falling into the one placed while looking down continues
  downward out of the other, and rising into the one placed while looking up continues
  upward. Each traversal reads only the current pair geometry, never history.
- Build: BUILD SUCCESSFUL. Jar SHA-256 E3A8417E0730934F9F2E101F3DCB3AC68A89C5C023584620969DB3C1E408C212.
  Deployed after the game closed; previous jar 542105AA...EAE28 is in powdercraft-backup as
  ...-20261217-032048.jar.

### Atomizer item sprites: cubes -> pyramid silhouette (deployed 542105AA...EAE28, hash-verified)
- 36 fully-opaque 16x16 item textures rendered as flat cubes in the Atomizer (the
  E-degree salts, hydroxides, molts, gels, oobleck, cornstarch...). Rebuilt into the
  silhouette the rest of the palette uses: rows 1-9 a triangle, rows 10-15 the full-width
  base.
- Flat single-colour sprites get the shared shading: near-white left face, mid tone,
  dark right face, dark outline, and the salt template's cream speckled base rows copied
  verbatim so every element reads as one family.
- Detailed fully-opaque art (dusty) keeps its own pixels, clipped to the silhouette.
  explosion_chamber is deliberately untouched (a machine icon, not an element).
- Block textures are unchanged (placed blocks are meant to be cubes). Originals backed
  up in %TEMP%\pc-item-textures-backup-20261217-030957.
- Build: BUILD SUCCESSFUL. Jar SHA-256 542105AA3BFDEA71A2E127E6F5179B3EC74C15F113B876711D226450AD4EAE28.
  Deployed after the game closed; previous jar F74E00F0...B460F9 is in powdercraft-backup as
  ...-20261217-031206.jar.

### Portal traversal: stateless relative transform (deployed F74E00F0...B460F9, hash-verified)
- Modelled on Portal/Source: each traversal is a local transform, no stored history.
  The rotation T is the shortest rotation mapping -A.face (travel into A's bright face)
  to +B.face (travel out of B's bright face); position offset, look and velocity are all
  re-expressed with T (PortalManager.rotateBetween, Rodrigues, deterministic 180 roll).
- Entities: position is mapped from A's orb centroid to B's orb centroid through T (was:
  a fixed exit voxel), and speed magnitude is now CONSERVED ("speedy thing in, speedy
  thing out") with only the direction rotated. The old code forced a fixed 0.20 exit
  speed and flipped the exit face to follow the look vector; both are gone - you always
  exit the bright face, and entersFront still rejects the back.
- Voxels: portalTransport maps the particle's offset from A's centroid into B's frame,
  picks the exit voxel nearest that mapped point (shape preserved, rotated) instead of
  one fixed "best" voxel, and carries the rotated momentum into the arriving voxel.
  Only the bright front is an entrance now (dot(approach, face) >= 0).
- Facing ownership: register() no longer overwrites an orb's facing on every voxel
  sprayed - once a field is the registered portal its face is kept, so a wandering aim
  cannot rotate the whole orb. Facing still comes from the placement look (-look) for a
  genuinely new field.
- Fixed in passing: destination portalCd / velocity writes now index with the owning
  field's simN instead of the source field's (multi-block fields).
- Limit: entity exit carries yaw/pitch only (no roll), and a body straddling both portal
  planes is still teleported per-voxel/per-entity rather than clipped across the crossing.
- Build: BUILD SUCCESSFUL. Jar SHA-256 F74E00F0AF31AF7639E84329832EB44DFBB90C30A057ABC8949DB99825B460F9.
  Deployed after the game closed; previous jar 9ED87035...E77F3E is in powdercraft-backup as
  ...-20261217-030236.jar.

### Special tab + Portal gels (deployed 9ED87035...E77F3E, hash-verified)
- New elements appended after `cornstarch` (ids positional): `slime_gel` (Portal sewage:
  slippery + adhesive, sticks to walls), `adhesion_gel` (cut gel, purple placeholder;
  clings hard and arrests downward drift), `reflection_gel` (cut mirror gel; reflects
  energy particles cleanly).
- Wand display: the Special tab now holds the two portal voxels and every gel (GEL,
  SPEED_GEL, BOUNCE_GEL, SLIME_GEL, ADHESION_GEL, REFLECTION_GEL) alongside the existing
  VOID/VIBRANIUM entries. Portals moved out of Effects and the older gels out of Liquids so
  each element is still shown exactly once. The FLAT category order was not touched - new
  elements are appended to Chemistry III, so old wand NBT indices stay valid.
- Gel gravity: `Voxels.isGel` + `gelStuck` - a gel touching a solid (STATIC or POWDER, not
  another gel) skips movement in both the scheduled stripe and the catch-up fall, so every
  gel (old and new) stays put once attached. Remove the surface and it falls again.
- Reflection: energy hitting REFLECTION_GEL mirrors the blocked axis instead of
  scattering/absorbing (no heat deposited).
- Entity contact: slime = sticky + a speed nudge, adhesion = hard cling + downward-drift
  clamp, reflection = slick with no fall damage; the player push no longer shoves any gel.
- Assets for the three gels, ModBlocks registration, lang entries, guide lines and consume
  effects.
- Honest limit: "paints its surface with itself" is represented by the sticky coating
  layer itself. No unbounded self-spreading rule was added - it would grow without a bound
  along any wall.
- Build: BUILD SUCCESSFUL. Jar SHA-256 9ED8703510E8B2E50A779885B25C0E0578DF82EFDBF56A2A6E6E6F7951E77F3E.
  Deployed after the game closed; previous jar 89823E28...658DA4 is in powdercraft-backup as
  ...-20261217-025308.jar.

### V7b: cornstarch element + oobleck recipe (deployed 89823E28...658DA4, hash-verified)
- User correction: oobleck must be made from cornstarch and water. Added `cornstarch`
  (appended after `oobleck`; ids positional) as a fine K.POWDER, density 15.
- Reaction in sandboxelsLaws: CORNSTARCH next to WATER (1/4 gate) consumes the water and
  morphs into OOBLECK - the starch takes the water up into the shear-thickening suspension.
- Assets (blockstate, block/item models, flat textures), ModBlocks registration, wand
  palette appended to Chemistry III (flat order) and Compounds (display), lang entries,
  guide text for both elements.
- Build: BUILD SUCCESSFUL. Jar SHA-256 89823E28555155881A2E99681B7C3FB641FC6ADB68A968B2BB28D1ED3D658DA4.
  Deployed after the game closed; previous jar 26187CEA...E88FD is in powdercraft-backup as
  ...-20261217-023939.jar.

### Phase V7: classroom demos (deployed 26187CEA...E88FD, hash-verified)
- Oobleck is now a real voxel (`oobleck`, appended after `indicator`: ids are positional).
  It is a thick liquid (spread viscosity 6, friction 0.62) with shear-thickening: a fast
  hit from any non-oobleck mover (fallVel >= 1.5) jams it by raising its cohesion anchor
  (8 + 4*impact, capped 28). The normal anchor decay releases it, so a heavy object rides
  the surface for a moment and then sinks a step at a time instead of splashing through.
  The impact is absorbed (mover fallVel zeroed). Same rule in fall() and catchUpFall();
  no new state arrays and no extra ids - the existing anchor is reused.
- Assets: blockstate + block/item models + flat 16x16 block/item textures in the element
  colour; ModBlocks registration; wand palette appended to Chemistry III (flat order)
  and Compounds (display); lang entry. No loot table, matching indicator.
- Guide text (exothermic/endothermic bookkeeping): thermite (strongly exothermic),
  peroxide decomposition (exothermic), baking soda + vinegar (mildly endothermic),
  sodium acetate supersaturation and solid (exothermic), sugar (dancing-raisin note),
  oobleck (no heat change).
- Audits: dancing raisins = SUGAR in BUBBLE_WATER rises while bubbly (exists; the Mentos
  CO2 rule consumes the fizz on the same contact, so the dance self-limits). Supersaturation
  = seed crystallisation + chain front + heat (exists; the guide says "warm to dissolve"
  but there is NO reverse dissolution rule - known gap, not added here). Thermite = burn
  to lava, melts iron, Mg thermite, rust + coal synthesis (exists).
- Build: BUILD SUCCESSFUL. Jar SHA-256 26187CEA1CF6DAAD4D9A25F89F8D97C584A59402A0F3D3162785E4095BBE88FD.
  Deployed to instance 674 after the game closed (source and destination hashes match); the
  previous jar CABC1040...D1745 is in powdercraft-backup as ...-20261217-023641.jar.

### Averaging overlay for Complementary/Photon (deployed 5857F00F...6468FB) - test
- User idea: overlay a flipped half-alpha copy so the dark triangle is covered.
  Implemented in PlusParticle.pixel: when ShaderCompat.splitsTriangles() (Iris pack name
  contains complementary/photon, cached 3 s), a second copy with the vertex order
  rotated by one (opposite diagonal) is emitted at half alpha. Each voxel half then gets
  one light + one dark contribution. Cost: 2x quads for that path only.
- Expected: partial averaging (two regions light+dark, one dark+dark, one light+light),
  not a guaranteed uniform voxel - user should judge visually.
- Box-mode crash (7B79449C) was reverted first (0088BE1D); cube idea dropped by user.

### Box rendering while shaders are active (deployed 7B79449C...14A4CE5)
- Photon's particle shader read too: it decodes normals from the normal buffer and uses
  per-vertex UV-mid logic (mc_midTexCoord / is_top_vertex) that untextured quads cannot
  supply - same class of problem as Complementary. Both packs split our billboards.
- Fix: boxMode() = user full-bits OR ShaderCompat.shadersActive() (soft Iris reflection,
  cached 2 s). All 16 VoxelRenderer fullBits sites now use boxMode(), so with any shader
  pack active voxels render as axis-aligned cube faces (real planar normals, what deferred
  packs expect) with exposed-face culling - a dense mass only pays for its surface.
  Vanilla keeps cheap billboards. Full-bits look is unchanged for users who enabled it.

### Complementary particle-alpha workaround, built in (deployed E28C53A5...ABB50)
- Source found (Shader Fixer, kotmatross28729/Shader-fixer): Complementary multiplies
  particle colour by alpha in its shader AND the fixed-function GL_SRC_ALPHA blend does
  it again -> low-alpha particles render very dark. Their fix: when the active pack is
  Complementary, use GL_ONE as the blend source factor (one multiplication only).
- Implemented in-mod: ShaderCompat soft-detects the pack via Iris reflection (cached 5s,
  no dependency), and PlusParticle's render type picks ONE/ONE_MINUS_SRC_ALPHA in that
  case, default blend otherwise. No effect when detection fails (safe no-op).
- Targets the PlusParticle (loose voxel) path; the BER debugQuads path uses a vanilla
  RenderType whose blend state is fixed by vanilla (custom RenderType needed there).

### Textured particle path REVERTED - crashed (back at A3E4EC36...26F84)
- 52ED9ABC (POSITION_TEX_COLOR + white texture) crashed the client when steam particles
  drew next to lava/water: FileNotFoundException powdercraft:particle/white (texture IS
  in the jar - failure is inside the shader/texture pipeline) + GL error id=1014.
  Did NOT fix the two-tone split either. Reverted to POSITION_COLOR; white.png removed.
- FINAL: the shader two-tone split is not fixable from the mod. Every mod-side lever was
  tested and eliminated (opaque alpha, shared normals in both render paths, bloom off,
  second shader pack, custom normal format [crashed], textured particle path [crashed]).
  Vanilla rendering is unaffected. Do not attempt further changes without shader-side work.
- Last mod-side lever for the shader two-tone split: our voxel quads were untextured
  (POSITION_COLOR), the odd one out - every vanilla particle is textured. Now uses
  POSITION_TEX_COLOR + getPositionTexColorShader + a generated solid-white 16x16 texture
  (assets/powdercraft/textures/particle/white.png) with constant UV (0.5, 0.5). Colour
  identical; the quad now looks like a vanilla particle to the shader pipeline.
- If still split: conclude shader-side, stop.

### Malformed blockstates repaired (deployed EEC6E47C...4433BC)
- 13 blockstate files contained `": {` (an empty variant key missing one quote),
  e.g. copper_hydroxide/silver_nitrate - which produced "missing model for variant"
  warnings and silently unrendered block models. All rewritten to the canonical
  `"variants": { "": { "model": ... } }`.
- Full-chain validation script run: every blockstate -> model reference resolves and
  every model -> texture reference resolves (0 missing models, 0 missing textures).
- Crash log pasted by the user was the shader pack's custom-uniform resolution failing
  in Emberlens (endFlashIntensity), not a mod failure; the format experiment was already
  reverted before it.

### Particle normal format RETRIED (deployed EF75F169...6629) - user chose to retry
- Root cause identified in Complementary's gbuffers_basic: it computes
  normalize(ViewToPlayer(geoNormal*10000)) from gl_Normal; our POSITION_COLOR format
  supplies no normal so gl_Normal is the GL default (0,0,0) -> normalize -> NaN ->
  per-triangle garbage shading. Bliss happens not to depend on it (user: "bliss works fine").
- VOXEL_FORMAT (Position+Normal+Color) restored in PlusParticle with the shared
  camera-facing normal. The earlier report of a crash from this exact change was
  ambiguous (the crash report found at the time was an old unrelated config-write crash),
  so per the user's decision it is retried in isolation. If it crashes: revert to
  40DD4582-equivalent (POSITION_COLOR) immediately; backup jar is in powdercraft-backup.

### Particle format normal experiment REVERTED (crashed; back at 40DD4582...99615)
- E7E83562 (custom Position+Normal+Color format for the particle render type) crashed the
  client under the shader pipeline and did not fix the split. Reverted to POSITION_COLOR.
- CONCLUSION on the two-tone shader split: all mod-side vertex data is constant per quad
  (opaque test, shared normals, bloom off, second shader pack all tested); the format cannot
  carry a normal without crashing; the remaining cause is inside the shader pipeline's
  per-triangle stage. Not fixable from the mod without a shader-side change. Recorded as a
  known cosmetic limitation (vanilla is unaffected).

### Particle format now carries normals (deployed E7E83562...F9523C)
- Root-cause chain for the shader-only two-tone voxel split: opaque test (no change) ruled
  out blending; second shader pack ruled out pack-specificity; but the particle format was
  POSITION_COLOR, which has NO normal element - every .normal() call was a no-op and shader
  packs reconstructed per-triangle normals from depth, which differ between the two
  triangles of a tiny voxel quad. Fix: custom VOXEL_FORMAT (Position + Normal + Color) for
  the PlusParticle render type; the shared camera-facing normal is now actually delivered.
- If a pack still splits after this, the remaining lever is the vanilla shader binding
  (getPositionColorShader ignores Normal, so only Iris-side consumers benefit).

### Vapor range + loose-particle normals (deployed BF31B61D...4B83F)
- Vapors fully dissolve within ~8 blocks: distance decay for all finite-life gases
  (mercury vapour, fume, smoke, poison...) now starts at 64 cells and ramps
  (dist-64)/4+1 capped +16 per aging step, so nothing vapor-ish survives past 128 cells.
  Steam keeps its own stronger early decay (16/32).
- The remaining dark triangle: loose voxel pixels are drawn by PlusParticle.pixel (the
  particle path), which was NOT given a normal in the earlier VoxelRenderer fix. It now
  emits one shared camera-facing normal for all four vertices too. birdQuad's top-light
  gradient untouched.

### Shader two-tone quads fixed (deployed 036FE0C0...A9DEF)
- Under shader packs each voxel quad showed two differently shaded triangles split on the
  diagonal; vanilla looked fine (user: "it doesnt happen in vanilla"). Cause: our quads
  emitted vertex colours but NO vertex normal - vanilla's particle format has no normal
  attribute, while shader packs light per triangle. Fix: every billboard/face quad now
  emits ONE shared normal for all four vertices (quadNormal helper: camera-facing, oriented
  toward the camera; cube faces derive it from the geometry). birdQuad keeps its
  original top-light gradient (a deliberate look) - only the shared normal was added there
  after the user challenged the unrequested colour change (reverted, 466F979C).

### Phase 7: validation tooling (deployed 70D24F08...C0E449)
- Debug overlay (HUD, toggle "Debug overlay" in Atomizer settings): FPS, live field
  count, PerfProbe per-subsystem microseconds (live averages via new averageUs/slotName
  accessors, non-destructive), heap used/max. Renders after the hotbar overlay only,
  never over a screen.
- Lab fixtures: `/powdercraft lab <water|lava|mixed|gas|acid|grav>` (permission 2)
  stamps a reproducible standard scene beside the player via DustWorld.setVoxel -
  the Carpet/TIS tick-timing idea in one command (LabCommand, registered on the
  RegisterCommandsEvent through the game bus).
- Dead-code sweep round 3: scripted private-field scan unreliable (regex extraction),
  substituted by direct reference counts for every member touched since round 2 - all
  >= 2 references, none dead. Consistent with round 2's zero. Known debt unchanged
  (VoxelSim size, phase() duplicate thresholds, dormant glide arrays).

### Phase 6: hard-magic rules bible (deployed 228BB4FE...E15447)
THE LAWS (what the sim actually obeys - Sanderson-hard, documented):
1. Movement conserves matter exactly: swap()/swapVoxels() exchange full state; nothing is
   created or destroyed by motion.
2. morph() is 1:1: one voxel becomes one voxel.
3. put() is the only source/sink inside reactions, and it is bounded: a reaction consumes
   its named reactants and emits its named products (E° plating consumes ions, ionic salt
   consumes valence-worth of halogen, H2+O2 consumes 2:1, precipitation consumes the salt).
4. Heat is not conserved as a currency - reactions set temperatures from bond enthalpies
   (Arrhenius, Pauling estimates); CLAUSIUS/CLAPEYRON latent heat clamps prevent runaway.
5. Catalysts are not consumed (platinum, manganese in the oscillator, binding agents) -
   matching real catalysis, not a conservation loophole.
6. The single deliberate exception: VOID is an entropy sink. It deletes touching matter
   and pins its own temperature to ambient. Its one counter-rule is that refined
   obsidian resists it, leaking blue light instead.
- Fixed this round: EXOTIC_GRAY duplicated matter (it copied a neighbour's id into
  itself while the neighbour stayed - 1 exotic + 1 water became 2 water). It now
  EXCHANGES: grey becomes the neighbour's id, the neighbour becomes grey. The
  transmutation still spreads; the count is conserved.
- VIBRANIUM audited and kept: it consumes touching energy particles into charge and, at
  full charge, releases pressure + air heat + a fusion flash and seeds photons/electrons
  into empty neighbours - a real store/convert/release cycle, not free creation.
- EXOTIC audited: every conversion is a 1:1 morph catalysed by a non-consumed neighbour
  (neutron -> grey, proton -> catalyst, vibranium <-> catalyst interconversion) - the
  catalyst pattern, consistent with rule 5.
- Guide text for VOID/EXOTIC/VIBRANIUM now states their rules in-game.

### Phase 5: pyrotechnics polish (deployed 603451DB...53EA5)
- Shell variety in Boom.spawnFirework: 5 shells - peony (classic radial), ring (8 points
  on a circle in a random plane, point-placed zero-spread), willow (gold top fan + dim
  drooping trail), crossette (4 axis comet clusters), pistil (contrasting bright core in
  the peony). All point-placed shapes stay <= ~10 particle sends per shell (server cost).
- Chlorine donors for the hard blue extended: SALTWATER and SILVER_CHLORIDE also unlock
  the deep-blue CuCl emission (chloride sources), alongside CHLORINE gas and SALT.
- Greek fire projectiles: already supported - VoxelGunItem accepts any voxel item as
  ammo (Voxels.idOf), so GREEK_FIRE loaded in the voxel gun flies as a shot with its
  properties. No new code; documented.

### Textures for new elements + hold-to-inspect fix (deployed 882B7E2F...E89BC)
- 17 elements had no assets (molten_gallium, ammonia, ammonium_hydroxide, lead_nitrate,
  aluminum_sulfate, cobalt_nitrate, nickel_sulfate, ferric_sulfate, iron_ii_hydroxide,
  ferric_hydroxide, aluminum_hydroxide, zinc_hydroxide, lead_hydroxide, cobalt_hydroxide,
  nickel_hydroxide, greek_fire, indicator): generated 16x16 solid PNGs in their exact
  element colour (existing textures are flat single-colour fills; verified silver_nitrate
  = its def colour), block+item texture, block model (mini cube), item model, blockstate.
  They now render in the Atomizer (Chemistry III tab) and as items.
- P inspect reworked: hover-only (held-item fallback removed - inspecting your hand made
  it fire constantly), hold semantics (press opens, release closes - the press inside the
  panel no longer toggles it), and closing RESTORES the previous screen. The Atomizer
  glitch was setScreen(null) on close, which threw the Atomizer away, plus the key-release
  handler immediately reopening the panel.

### Compound + lava chemistry (deployed 410B5443...02A56)
- Audit: the new compounds had NO lava rules at all - only the generic 1500C melt.
  The one explicit lava+fume rule in the codebase is Elements.Acid.react (acid+lava
  -> poison gas with obsidian), which is the pre-existing acid behaviour, not compounds.
- Added explicit per-class lava chemistry (1/6 gate per step, returns early so no
  generic rule decides): metal sulfates -> SO2/SO3 fumes (POISON_GAS, real decomp at
  >600C) and the salt dissolves into the melt; nitrates -> NO2 brown fumes; ammonia /
  ammonium hydroxide -> NO2 + steam and consumed (oxidation at red heat); Al(OH)3 ->
  ALUMINA + steam (exact oxide); Fe(OH)2/Fe(OH)3 -> RUST_POWDER + steam; Cu/Zn/Pb/Co/Ni
  hydroxides -> steam + dissolve into the melt; indicator -> smoke + consumed (chars).
- Salts/most solids still reach the generic melt at sustained 1500C.

### Phase 4: qualitative + colour II (deployed 463C8AC3...59CB51)
- New INDICATOR element (universal indicator solution, appended last + registered +
  Chemistry III): tints itself and touching water by local pH (red acid, violet base,
  green neutral) every few steps.
- Flame-test wire play: FLAME tinting now checks salts first via saltFlameColor()
  (SALT->Na yellow, Cu salts->blue-green, Pb nitrate/hydroxide->blue-white, Zn->weak
  blue-green): a flame test burns the salt, not the bare metal.
- Complex-ion shifts: cobalt chloride equilibrium - Co2+ solution is pink hexaaqua when
  cool/dilute, deep blue tetrachlorocobaltate when hot and chloride-rich (salt or acid);
  copper ammine (deep blue) dilutes back to hexaaqua blue in excess water. CN- complex
  rules deliberately absent: no cyanide element exists, and faking one would be wrong.

### Phase 3: five reaction types + stoichiometry (deployed 7B751935...4B8BED)
- Audit: synthesis (ionic valence block, metal oxides), decomposition (peroxide hot,
  baking soda hot, NH4OH warm, electrolysis, sublimation), single displacement (E°,
  halogen ladder), double displacement (precipitation suite), combustion (fuel system) -
  all present. The 1:1 defects were the real gap.
- H2 + O2 stoichiometry: 2 H + 1 O -> water (both hydrogens consumed, oxygen consumed),
  heat = 400 + Pauling bond energy H-O. Without a second adjacent H no reaction (ratio
  enforced, hydrogen depletes 2x oxygen).
- Ionic salt valence ratio: metal donates valence() electrons, halogen takes 1, so Mg/Ca
  need 2 halogens (MgCl2) and alkali metals 1; insufficient halogen = no reaction yet.

### Steam: half travel, smoother dissipation (deployed 96A61E36...462EB9)
- lifetimeTicks STEAM 220 -> 150; distance decay restructured: hot steam decays from
  16 cells (cap +10), condensing steam now decays gently from 32 (was fully exempt -
  the reason plumes hung). Net travel roughly halved.
- Dissipation animation: noise dissolve is now smoothstepped over the last 75% of each
  element's max life (full density plateau first quarter) instead of linear life/32 -
  the old window spanned steam's entire life, so it speckled from birth. Stable-cube
  mist alpha scaled by maxLife with the same smoothstep (was fixed 40-unit window).
  VoxelColors.maxLifeOf() accessor added.

### Phase 2: sync hardening (deployed 19196516...64EE98)
- Audit: no server-side c[] writes bypass setCell (dirty tracking sound); keyframe
  cadence (1000 syncs) and overload sync-halving kept.
- ResyncPacket handler now distance-gates (128 blocks): forceFullSync is no longer
  triggerable remotely at will.
- Malformed/truncated delta packets now request a resync (once per divergence, flag
  resets on keyframe) instead of silently dropping and diverging for up to 1000 syncs.
- src/rainbow/tint arrays cloned at every packet and save site (9 sites): NBT held live
  references before, so Netty encode / chunk-save IO could read arrays mid-mutation.

### Greek fire burns bright green (deployed D45D50A9...982B)
- flameColor(GREEK_FIRE) and the thrown-flame tint both 0xFF8A2A -> 0x28FF45 (user
  signature). Guide text updated.

### Phase 1: exact-cell cleanup + colour cache (deployed B07A7C19...F54D)
- [PCDIAG] diagnostics fully removed from VoxelBlockEntity.load (counters, logger,
  snapshot counting loops); fold logic itself unchanged (exact-cell snap stands).
- Colour cache: VoxelRenderer dyn-refresh now keys each slot on quantized inputs
  (temp 16C bucket matching sync quantization, pressure /5 matching VoxelColors,
  life >>3, speed x2, tint). Unchanged key + non-time-animated voxel reuses the last
  shade instead of recomputing fastColor 30x/s. VoxelColors.timeAnimated() encodes the
  branch audit: liquids (wave), statics with shininess>0, stained sheen, rainbow drift,
  party palette, named animated ids always recompute; moving energy always recomputes.
- Glide machinery remains dormant by decision (off/rate arrays kept, never fed).

### Atomizer tabs: Compounds filled, new elements homed (deployed C6623BA0...7AA26)
- Display-layer only (flat NBT indices untouched). Compounds tab expanded from 12 to 38
  entries: moved SALT/RUST_POWDER/BASE (from Powders), ACID (from Liquids), ALUMINA
  (from Minerals) in, plus all salt solutions (Cu/Fe/Zn/Al/Pb/Co/Ni sulfates+nitrates,
  AgNO3, AgCl), all 8 hydroxides, COPPER_HYDROXIDE, MOLTEN_SALT, AMMONIA,
  AMMONIUM_HYDROXIDE. Organic explosives stay in Explosives/Powders by usability.
- Homed elements missing from every display tab: MOLTEN_GALLIUM + MOLTEN_TIN/LEAD/ZINC/
  SILVER -> Heavy Metals; SOLID_MERCURY -> Liquids; MERCURY_VAPOR -> Gases;
  GREEK_FIRE -> Explosives.

### Flame tests + pyrotechnic colours + Greek fire (deployed 5C1FEC79...295FB5)
- Flame audit: table already matched refs 10-11 for metals; added copper salts
  (COPPER_SULFATE/COPPER_NITRATE) + molten Cu/Pb/Zn variants, Na tuned golden.
- Pyrotechnics (refs 15-17): burst colour now strongest-emitter-wins over all touching
  salts; copper gives deep blue 0x1A4AFF only with a chlorine donor touching (CHLORINE
  gas or SALT), else fails pale 0x9AB8A0 (the hard blue); sodium near masks 70% toward
  yellow; side flames share the star hue instead of random rainbows.
- Greek fire: new appended element (floats density 0.55, ignite 180): near flame it
  throws tinted flame above itself and burns down slowly; water contact boils a steam
  interface but cannot smother it; sand burial smothers to smoke.
- Registrations: batch-2 + qualitative elements + Greek fire now have ModBlocks entries
  and a "Chemistry III" palette category (appended last; flat indices stable), so all
  recent elements are placeable from the wand.

### Qualitative analysis phase + ammonia suite (deployed 9D5369E8...FEE93D)
- 14 appended elements: AMMONIA gas, AMMONIUM_HYDROXIDE solution, LEAD_NITRATE,
  ALUMINUM_SULFATE, COBALT_NITRATE (pink), NICKEL_SULFATE (green), FERRIC_SULFATE (Fe3+
  orange), and hydroxide precipitates IRON_II (green), FERRIC (orange-brown), ALUMINUM,
  ZINC, LEAD (white), COBALT (pink), NICKEL (green) hydroxides.
- NaOH tests (BASE): all new solutions precipitate their coloured hydroxide; Al/Zn
  hydroxides redissolve in excess alkali (amphoteric). Existing FeSO4 rule retargeted
  RUST_POWDER -> IRON_II_HYDROXIDE; Fe(OH)2 air-oxidises to FERRIC_HYDROXIDE.
- Ammonia tests: CuSO4 -> blue Cu(OH)2 ppt -> excess NH3 redissolves deep-blue
  tetraammine (tint 0x14248A); AgCl dissolves in NH3; Zn(OH)2 dissolves in NH3; Ni2+
  ammine blue-violet tint; Co2+ chloride blue when warm+salt.
- Ammonia cycle: NH3+water -> AMMONIUM_HYDROXIDE; warm NH4OH releases NH3 gas; NH3+acid
  vapour white ammonium-salt fume. Guide entries added for the new reagents.

### Briggs-Rauscher + luminol (deployed 3FB83404...850732)
- BR oscillator: water touching peroxide + iodine + manganese cycles tint blue
  (starch-iodine) -> amber -> colourless at ~1/18 per chemistry step per stage.
- Luminol: peroxide + blood (Fe catalyst) -> blue-tinted blood, GLOW_MOTE photons at
  AMBIENT temp (cold light, zero heat), peroxide consumed to water.

### Valence bonding layer (deployed AE254EA7...1472E8F834)
- Voxels tables (Pauling values, name-keyed like PT_*): VALENCE (electrons donated/shared
  to octet; noble gases 0), ELECTRONEGATIVITY, homonuclear BOND_D. API: valenceOf,
  electronegativityOf, bondType (NONE/COVALENT/POLAR/IONIC by dEN thresholds 0/0.8/1.7),
  bondEnergyKJ via Pauling D(A-B)=sqrt(Daa.Dbb)+96.5.dEN^2.
- Reactions: electropositive metals (Na/K/Li/Rb/Cs/Ca/Mg) + halogens (F2/Cl2/Br2/I2) form
  salt when bondType==IONIC, heat/brightness scaled by bondEnergyKJ; Cl2 displaces iodine
  from iodide (EN ladder). Existing covalent molecule elements (H2/O2/H2O/CO2...) and
  combustion rules unchanged.
- Guide: familyHint now states valence/bonding per family; sodium/chlorine entries carry
  EN + valence. Boundary: voxels are bulk-matter units, not single atoms - bonding is
  enforced at reaction level (transfer/sharing outcomes + energetics), no per-atom bond
  graph. Noble gases bond with no one (valence 0 -> BOND_NONE everywhere).

### Batch 2 user-list reactions (deployed A3BF7DE2...718EC)
- New element MOLTEN_GALLIUM (appended last): gallium melts >=29.8C (hand-melt), supercools
  to 24C before setting; embrittles aluminium in both forms. PT_MELTING entries added.
- reactInner batch: cerium spark shower + oxidise; samarium hot-burn to flame; tellurium
  blue flame; zirconium+steam -> H2 + oxide; bromine+Al flash fire; Pt catalyses H2 ignition;
  Ta anodize rainbow tint near spark/electron/battery; Mn permanganate purple water tint +
  acid bleach; Co ink pink/blue-by-heat water tint; iodine clock simplified (peroxide frees
  iodine from iodide, iodine stains water deep blue); golden rain gold tint (Pb+iodine in
  water); silver-cleaning reversal (tarnished silver + Al + soda/saltwater -> bright);
  glass quench shatters to BGLA while BGLA itself is quench-immune; frost-fern tint on cold
  glass in steam; Lichtenberg white figures in glass near discharge; sparkler wire (iron +
  fireworks powder + flame showers sparks, consumes coating); silicon P-N junction LED
  (powered junction morphs to glowstone); Daniell cell (Zn+CuSO4+Cu sheds current sparks);
  electric fish discharge near metal in water; MWAX lava-lamp rise/sink by temp in water;
  LN2 Leidenfrost droplet dance on LN2 surface; ferrofluid spikes climb near field sources;
  food Maillard browning>150C -> char>240C (bread/beef/pork/chicken), ceviche egg->snow in
  acid, milk curdles to goo in acid. New tintAt() getter beside setTint.

### Acid dilution boils (deployed 568BB91B...CC7E10)
- Acid+water previously did nothing (density interchange only -> piling). New interface
  reaction in reactInner: ACID/SULFURIC_ACID/NITRIC_ACID next to WATER_ELEMENT or
  DISTILLED_WATER flashes the water neighbour to 140C steam and itself to 120C steam
  (acid carried off as vapour), +pressure puff. Rolls 1/3 sulfuric, 1/6 nitric, 1/8
  generic per chemistry step. Saltwater keeps its gentler existing dilution rule.

### Exact-cell permanent (deployed CAC7CA68...24A88)
- Threshold-5 build (CC216C00) tested "bouncy" again: ANY applied glide (exponential,
  linear, >=5-cell selective) reads as bounce; exact-cell confirmed beautiful three times
  (era#1 3E0D4E26, A/B 69DECEB2, now permanent). All folds snap at fold time
  (threshold <127 = always); glide machinery dormant. Sub-cell fall = fracY only.
- DO NOT re-enable offset application without explicit user request. Diagnostics still in
  at 200-snap cadence (remove in a future cleanup if desired).

### Exact-cell permanent design (deployed CC216C00...6A91B, threshold tightened to 5)
- A/B result: user "Beautifu" with offsets never applied. Applying small-displacement
  glide WAS the bounce. Permanent design: folds <5 cells snap to exact cell at fold time
  (off/rate zeroed); >=5-cell displacements linear-glide (teleport prevention for extreme
  fallers/grav streams). Threshold raised 3->5 at user request ("make it tighter").
  Renderer gate restored (interpTau>=8ms). Diagnostics kept at 200-snapshot cadence.
- If fast streams teleport after deploy, lower the threshold; if bounce returns,
  raise it / remove big-fold glide.

### TEMP exact-cell A/B experiment (deployed 69DECEB2...95267)
- Linear glide (99D0132B) still "bouncy" within a ~2s test. Decisive A/B: position offsets
  folded but NEVER applied (gate && false); drawn at exact snapshot cell + fracY sub-cell.
  Reproduces era#1 "beautiful" (3E0D4E26, where tau<8ms guard meant same).
- If still bouncy here -> sim-side churn (changedCells ~14/snapshot in settled scenes per
  [PCDIAG]) is the cause and glide was innocent. If beautiful -> glide application itself
  is the bounce; then re-enable selectively (e.g. only |off|>1 folds) rather than all.

### Linear glide replaces exponential decay (deployed 99D0132B...62543)
- revFolds=0 in every [PCDIAG] line of the 35FD3F51 session: reversal churn ruled out.
  Bounce persisted for ALL elements.
- Mechanism: exponential offset decay never arrives; repeated same-direction folds
  accumulate against the ±4 clamp, and on landing/stop the offset elastic-settles -
  perceived bounce on every mover.
- Fix: constant-rate linear glide. Fold stores rate = appliedDelta/periodMs per axis
  (rateX/Y/Z); renderer moves offsets toward zero at that rate, stopping exactly at zero
  (glideStep). Arrives one period after fold, then dead stop. Reversal suppression kept.
- Test pending. If still bouncy: next suspect is syncPeriodMs measurement (tau/period
  mis-measure making glide rate wrong) - add periodMs to [PCDIAG] and read it.

### Reversal-fold suppression (deployed 35FD3F51...BC3D73)
- User reports ALL elements bounce -> shared fold/glide path, not per-element physics.
- Test pending: revFolds counter distinguishes reversal mechanism (high revFolds + still =
  confirmed) vs tau/hop mechanism (revFolds~0 + still bouncing -> inspect syncPeriodMs
  measurement; tau=max(8,...) clamp always passes the >=8ms apply-guard).
- [PCDIAG] evidence from 41D34B24 session: ~340 folds/snapshot (avg |v| sum ~6 cells) vs
  only ~20 changed cells/snapshot. recordMotion stamps fold en masse; a stamp reversing
  next snapshot renders as glide-out-and-back = bounce.
- Fix (client): per-cell last-fold signum memory (lastDx/lastDy/lastDz). A fold exactly
  reversing the previous fold at that cell snaps instead of gliding (frac continuity kept);
  same-direction travel keeps gliding. diagRevFolds counter added.
- Open question for user: which scene/element visibly bounces (gas? lava? mixed pile?).

### Swap stamps no longer fold (deployed 41D34B24...223F13F40) - test pending
- Mechanism found by audit: swap()/swapLocal()/swapVoxels set dispFlag=1 + vx=±1 on BOTH
  cells for every exchange incl. density swaps into occupied cells (gate only covers empty
  targets). A voxel swapping +1 then -1 within one step ends HOME stamped -1; client folds
  it as a 1-cell excursion gliding back every sync = sawtooth bounce. Hidden in era #1 by
  the ~3ms tau; period-long glide renders it faithfully.
- Fix: dispFlag cleared (not set) by swap/swapLocal/swapVoxels/Dust swapCells - only
  recordMotion net displacements flag. Delta sync threshold raised >=1.0 -> >1.0 (parity
  with full path, ancient inconsistency). Fast multi-cell motion still glides.
- [PCDIAG] diagnostics kept for verification, now via LogUtils logger (System.out never
  reached latest.log) every 20 snapshots. REMOVE after verification.

### TEMP vibration diagnostics deployed (CFF73BBE...BCD377) - awaiting user log lines
- Gate restore (BC61E54C) did NOT fix the vibration. Stop-guessing instrumentation added
  to VoxelBlockEntity.load (client): per-100-snapshot [PCDIAG] log lines with avg changed
  cells/snapshot, offset folds/snapshot + fold magnitude, temp-bucket flips/snapshot.
  Settled scene interpretation: changedCells>0 = sim really swaps settled matter;
  changedCells~0 but folds>0 = renderer folding without id changes (fracY-only folds);
  tempFlips>0 with both ~0 = colour shimmer only. REMOVE diagnostics after diagnosis.

### Original one-refusal gate restored (deployed BC61E54C...238F4)
- Vibration returned "worse" after the gate was removed entirely. Diagnosis from backups:
  the delta-sync `s2>=1.0` fold inconsistency exists in EVERY backup (ancient, was present
  in the "beautiful" build, not the regression). The only change since "beautiful" that
  touches bounce behaviour was removing cameFrom entirely.
- Restored the ORIGINAL one-refusal rule exactly as it was in the beautiful build:
  refuse ONE step straight back into the just-vacated EMPTY cell, then clear (so flow can
  never jam - the piling was the PERSISTENT variant, which stays reverted). Grav-hauled
  matter exempt in swapLocal. cameFrom array + exchange in swap/swapLocal/swapVoxels,
  reset in put/morph/putExact/clearCells.
- Distinction to keep straight: persistent gate = piling (bad, stays out); one-refusal
  gate = bounce damped, self-clearing (was in the build you called beautiful).

### Revert bounce gate + kill colour flicker (deployed 74433D48...14761B)
- Persistent cameFrom gate REVERTED (it jammed flow - things piled instead of moving back).
  cameFrom array and all bookkeeping removed again: bouncing beats jamming.
- Instead, the flicker sources in the colour path were fixed:
  (1) blackBody now INTERPOLATES between LUT entries - a voxel on a 16C bucket boundary
      flipped shades every step as its temperature jittered;
  (2) pressure colour input quantized to 5-unit steps - the pressure solve oscillates a few
      units on settled pools and repainted them at solve rate.
  Both are invisible-when-static changes (max 2/255 shift) that remove the per-step repaint.

### Persistent bounce memory (deployed 09F03E9E...AF8D)
- "Everything bouncy again" after interpolation started working: the A<->B bounce is now
  RENDERED as a smooth bounce instead of a one-frame flicker. The cameFrom refusal cleared
  itself after one refusal, so the bounce resumed on alternate steps. Now the refusal
  persists until the voxel moves another way (any successful swap overwrites the memory);
  grav pulls remain exempt. No clearing, no target-emptiness condition - direction-exact.
- Deadlock check: the block is axis-specific (only the exact reverse direction), so all
  other five directions and continued motion along the same axis stay available.

### Halo cluster suppression (deployed DCF92FDF...416DFE)
- Each glowing voxel emitted ~7 stacked quads (3-5 rotated squares + core + 2 specks), so a
  dense lava pile burned tens of thousands of quads per field. A halo with >=2 glowing
  face-neighbours is fully overlapped by theirs, so it is now skipped (buriedGlow check,
  both draw paths) - invisible by construction, isolated glows keep full halos.
- Combined with the earlier distance falloff: halos now scale with what can actually be seen.

### FPS-cost guide audit (deployed 4FBA266D...FF264C)
- Applied: halo fill-rate falloff with distance (scale 1.0 within 16 blocks, easing
  to 0.35 by ~58+, both draw paths) - stacked blend quads are the guide's named top cost.
- Already in place (verified): single debugQuads batch (no draw-call storm); rebuild budget
  6 fields/frame with deferral (no long-frame meshing spikes); mesh cache reuses rgba/centres;
  per-voxel camera+distance culling (fwd<-1, d2>128^2); camera-side face selection (back-face);
  empty-plane skip; distance LOD sampling via quality preset; bloom budget 4096 and
  fullBits halos only for flares; GC trimmed in tick path (sync arrays can't be pooled -
  encode on Netty thread).
- Rule-of-thumb compliance: dtMs is used ONLY for cosmetic offset decay; all cell state
  advances on the fixed step counter, so FPS never alters sim results.
- Not adopted / flagged: opaque-then-transparent pass split (everything shares one translucent
  batch; restructuring is a bigger refactor), worker-thread meshing (immediate-mode
  VertexConsumer is render-thread only), occlusion queries (needs GL query objects in the
  renderer - crash-history territory).

### Binary greedy meshing for full-bit cubes (deployed C1DA037E...BF420A)
- Full-bit cube faces (static, non-animated, no live interpolation offsets) now feed the
  existing per-slice greedy merger that walls use - identical winding/colour - instead of one
  quad per face. Runs of equal faces collapse into rectangles. Moving/animated voxels keep
  per-voxel emission (per-cell offsets would snap inside a merged rect).
- The 64-bit-mask SWAR form from the reference is the right tool for much larger volumes
  (our mask is 16x16 ints + visited array; sn<=16 fields are small enough that it wins nothing
  measurable). Not adopted: no visual difference, same merge result.

### DDA raycast + branching lightning (deployed 64C92504...1062BC)
- Amanatides-Woo DDA replaces fixed-step ray sampling in DustWorld.surfaceAlongRay/
  firstVoxelAlongRay (0.4/0.25-voxel steps tunnelled past thin diagonal sheets and reread
  cells). One shared walkRay: every crossed cell exactly once, guard = manhattan cell span.
- LIGH now grows a branching bolt (dielectric-breakdown-inspired): jagged step strongly
  biased downward (62%), sideways otherwise, 1/6 fork; capped at 4 new cells per step per
  field so a bolt forms and fades instead of exploding. Fulgurite reaction now includes LIGH
  (a bolt through sand leaves a branching glass tube).
- Assessed, not adopted: SVO/SVDAG/GigaVoxels (our fields are dense fixed 16^3 - sparse
  hierarchies only pay at much larger scale), Morton order (full memory-layout refactor),
  binary greedy meshing (greedy walls already exist; full-bit path is 64-bit mask work for
  later), union-find destruction (mining uses bounded flood fill; revisit if chunky
  detach physics is added), voxel cone tracing (needs shaders; embedding lighting is baked),
  Teardown volume-texture raymarching (GPU technique, crash-history territory), palette
  bit-pack storage (370 ids > 255, delta sync already sparse), cloud physics (our steam/
  humidity already models condensation; lapse-rate cloud base is a Minecraft-sky concern).
- Adopted kinetic-Monte-Carlo core: only re-evaluate reactions whose neighbourhood
  changed. A cell that neither moved nor neighbours a mover this step runs reactions at
  half cadence (hash-gated); contact chemistry needs a changed neighbour and is unaffected;
  out-of-field neighbours count dirty (seam chemistry). Uses the existing per-step moved
  stamps - zero new memory. Tradeoff: pure-chance chemistry in settled piles (rust, slow
  decay) proceeds at half rate.
- Assessed and rejected for now: full Gillespie/alias event queues (needs rates we don't
  have and a chain restructure; revisit after profiling), Rete (our per-element id dispatch
  is already the fast path), flecs ECS (SoA arrays already are the data-oriented answer),
  LLNL combustion mechanisms (not voxel-grid data), reaction-diffusion tutorials (our
  spread+reaction already is Gray-Scott-shaped), graph colouring (moved stamps already
  guarantee no cell updates twice per step). Type-object: partially adopted long ago
  (PT_* tables + element defs are data-driven).
- Unused technique noted: event queue for reaction side effects (we still mutate mid-update).

### Portal voxel transport (deployed 731634ED...67CC8E)
- Before: entities teleported between linked portal globs; MATTER did not travel through
  portals at all (a voxel touching the orb stayed put).
- Now (PT PRTI/PRTO model): a particle touching a portal voxel is carried to the partner
  portal and released in front of its bright face (marched out to the first free cell).
  put() clears velocity/heading/render offsets on arrival, so nothing streaks across the
  jump (interpolation reset - the Godot-teleport lesson). 1/3 chance per portal voxel/step.
- Portal ping-pong guard: portalCd byte travels WITH the voxel through swaps (added to
  swap/swapLocal/swapVoxels exchange + put/morph/placement clears); arrival stamps the
  step counter, re-entry within 24 steps refused (one refusal consumes a stale stamp).
- Not applicable here (flagged): 8:1 Nether coordinate scaling (no dimension hop - portals
  are in-level voxel orbs), stencil/oblique seamless rendering (needs shaders; crash history),
  client prediction override (server-authoritative sim).

### Measurement pass: PerfProbe + allocation trim (deployed 7E4F6BFD...877E3E)
- New com.powdercraft.PerfProbe: nanoTime section timers for sim/air/pressure/grav/sync,
  averaged and logged every 30s when `perfLog` (common config, default off) is enabled.
  Explicitly relative-signal only (nanoTime caveats: resolution, clock source, cross-core skew);
  JMH-grade numbers need a separate harness.
- moveCreatureChain's five per-move int arrays replaced with reusable scratch fields.
- Allocation audit: tick-path allocations now only creature spawn/pick scratch and the sync
  packet arrays (tq/pq/vAt/vVec). The packet arrays CANNOT be pooled - packets encode on the
  Netty thread after getUpdateTag returns, so reusing them would corrupt in-flight syncs.
- JFR/VisualVM usage for this build documented: `jcmd <pid> JFR.start duration=60s
  filename=prof.jfr settings=profile` then `jfr print --events jdk.ExecutionSample,jdk.ObjectAllocationSample prof.jfr`;
  enable `perfLog=true` in powdercraft-common.toml for the subsystem breakdown.

### Real interpolation: tau = sync period, full displacement (deployed 536B1E4A...AC4DFF)
- "Voxels teleport" root: tau was periodMs*0.3*interpScale = ~3ms at the locked 10%, so the
  offset died within one frame and every move was a hard hop at sync rate. tau is now
  max(8ms, 0.9*period) - fixed, slider-independent - so the offset glides across the whole
  period (true interpolation). The fold cap returns to 4 cells: with a period-long tau a
  multi-cell offset is a smooth trail, not a one-frame duplicate (the echo needed the tiny tau).
- Keeps: no-overshoot fold, monotonic levelling, cameFrom memory, wind gate, liquid drag.

### Liquid-drag limits on multi-cell movers (deployed 30CDB907...054C34)
- Mixed saltwater/lava/grav ball churned because matter was swapped 15-50 cells per voxel
  per step (grav pull passes, fall-through-liquid, spread chains), so pixels "teleported"
  past each other. Real liquids limit this with viscosity.
- Added the liquid-drag rule (powders already had it) to: the main liquid fall loop, the
  Newtonian pullToward, the simple-gravity path, and the Dust marchLocal/marchWorld loops.
  Moving through a liquid cell now ends that mover's multi-step run for the tick; motion
  through air/empty space keeps full speed. Mixing becomes flow-past-neighbours, not jumps.

### Lag offset applied only when it can glide (deployed 3E0D4E26...52B29F6)
- Residual subtle vibration traced to the interpolation offset itself: at the locked
  smoothing, tau ~= 3ms (far below one frame), so a folded offset never interpolates - it
  draws the voxel up to a cell off for exactly one frame per sync. The position offset now
  applies only when tau >= 8ms (about half a frame); below that the exact cell is drawn.
  Offsets still fold (colour refresh/trails unaffected). Not slider-based: the rule is
  self-consistency (interpolate only when interpolation spans a frame), true at any setting.

### Monotonic levelling replaces slider-scaled shuffle (deployed 2169A78E...CC4106)
- Zoomed lava screenshots: subtle residual jitter. Remaining sideways churn was the
  equal-pressure move, gated by a spread-speed-scaled coin flip. Replaced with a monotonic
  criterion: move sideways only if the destination's liquid column (stacked liquid below,
  up to 8) is strictly SHORTER than the source's - true levelling, which cannot oscillate by
  construction (a potential strictly decreases). No slider involvement.
- Column test only runs when a sideways move is about to happen (steps > 0, no drop).

### Duplicate-voxel hover fix (deployed 7FADC7E9...48D7E7)
- Screenshot showed "duplicate lava voxels" above a pile: that is the interpolation offset.
  Fast fallers fold a huge displacement (accelerated fall = up to 30 cells/step) into the
  render offset, and since the offset decays in ~3ms (far shorter than the 50-100ms sync
  period) it can never actually glide - it just draws the voxel N cells above for one frame
  per sync = a persistent hovering duplicate. Fold is now hard-capped at 1 cell.

### Order-independent anti-oscillation memory (deployed 25ACC9EB...BDEF29)
- The unused technique from the references: per-cell update HISTORY (double-buffer/Margolus
  family). Per-step moved stamps forget after a step, so A-B-A bounces could repeat forever.
- New byte[] cameFrom per field (dir+1 of where the occupant arrived from). swap/swapLocal
  refuse ONE immediate reversal into the just-vacated empty cell (grav pulls exempt - the pull
  must win), then clear. Set on every swap (incl. DustWorld.swapVoxels), cleared by put/morph/
  placement. Slider-independent by construction: it damps churn at ANY spread speed.
- Deployed 25ACC9EB...BDEF29.

### Shadow-duplicate + wind-twitch fixes (deployed 0A17AAAD...04A4E)
- "Shadows of the same voxel on piles": threshold sampling picked the primary set with
  hash(seed,cell) and the dim leak set with hash(seed^0x9E3779B9,cell) INDEPENDENTLY, so a cell
  could be drawn twice - full bright + smaller dim copy. Leak pixels now only take cells the
  primary set did NOT keep.
- "Vibrate at odd intervals": air/pressure solve pulses every couple of steps shoved even
  supported pile voxels sideways (push()), so piles twitched on the solve interval. Supported
  non-gas voxels now need 2x the wind threshold to move; gases unaffected, explosions still shove.

### Ghost frame removed (deployed 378F5408...87EC7B0)
- The ~2ms lag ghost quad (715C622D) showed as a visible doubled voxel behind fast movers
  (most obvious around clone particles, whose copies are ordinary element ids and can't be
  excluded by id). Removed entirely: interpTau/ghostBudget locals, the ghost emission, and
  the extra cell-coord condition it needed. Halo depth-bias fix and all other rendering
  changes remain. YAGNI: the speculative polish cost more than it gave.

### Complexity audit / dead-code sweep (built 71763CB5...AC135C, deploy pending game close)
- Against YAGNI / Beck rules / dead-code / wrong-abstraction: verdict "partly guilty".
- Deleted 9 verified-dead members (no references anywhere in src): VoxelSim.setSourceDist,
  hasSupport, reactionTint, blackBody (VoxelColors owns the live one), gravPower,
  insidePullCube, gravityCondense, clearMotion; DustBlockEntity.sq.
- isMoltenMetal() now delegates to molten(): the two lists were exact duplicates that drifted
  apart once already (Beck rule 3, no duplication).
- Second sweep (deployed C790468D): cross-file scan of every private member found 13 more
  orphans, all deleted - ConsumeLogic.FALLBACK_EFFECTS/effectTier, ParticleBlock.airy,
  VoxelMining.PIXELS_PER_ITEM, VoxelSim.ELECTRIFIED_FRAMES/COOLDOWN_FRAMES/SPARK_SHED_CHANCE/
  QUARTZ_CRACK_CHANCE, VoxelRenderer.BAYER4/VOXEL_SEAM_OVERLAP/GPU_SESSION_START,
  WandScreen.ITEM_SCALE/stackCache. Re-scan: zero single-reference private members remain.
- Known remaining debt, deliberately NOT touched: VoxelSim is ~10k lines with a ~4k-line
  reactInner (bloater); phase() hardcodes thresholds that duplicate PT_MELTING/PT_BOILING
  (two sources of truth - wrong-abstraction risk); dormant retained-VBO block stays as
  crash-evidence guard; many proxy stand-ins (RUST_POWDER et al.) are pragmatic compression.
  The tag-pair (NOAA-style reactive-group) reaction model is the right-abstraction direction
  if reactInner ever needs restructuring.

### Perf caps after overload report (deployed 6B20FD34...AAA1A)
- User saw "Can't keep up!" 2s -> 8s behind. Capped the three per-voxel cost multipliers added
  tonight: Arrhenius extra reactInner rolls 3 -> 1 (max x2 calls, was x4); chained liquid spread
  attempts cap 4 -> 3; glass-tinting block now checks the 5 metal ids BEFORE temp()/random
  instead of running on every hot voxel.
- If overload persists, next evidence needed is a spark capture (/spark profiler) in the busy
  scene - the remaining costs are ordinary per-voxel rules, not multipliers.

### Vibration checklist audit (deployed 07F52804...0ABDEC)
- Fixed from the list: #10 Z-fighting - halo glow quads are coplanar with the voxel core and
  with each other in the same depth-writing batch; added a data-side depth bias (DEPTH_PUSH,
  -0.05 cell toward camera, applied in pixelAniso/birdQuad/orbQuad, set only inside halo()).
- Already implemented (verified): #2 per-cell moved stamp; #3 atomic content-exchanging swaps
  (no cell double-written); #4 random column start per step + correct sweep order (solids
  bottom-up, gases top-down); #5 field sleep + idle counter; #7 Schmitt hysteresis on the major
  phase pairs (ice 0/0.5, lava-stone 700/950, Cu 1085/1060, steam 70 vs water 100); #8 fixed
  last deploy (>1.0 fold); #9 hashes are per-cell static, animated colours are slow sines not
  per-frame noise; #11 vertices are chunk-relative + matrix-translated; #12 no retained buffer
  swaps (VBO path disabled); #13 render reads client-side copies only.
- #1 verified: fall() only moves when the destination actually passes can(); a supported grain
  never moves. #6: equal-pressure churn gated (>=2 liquid neighbours).

### In-place twitch root cause (deployed C1E9A564...2C65)
- The sync sparse displacement list (vAt/vVec, shared by the offset fold and trails) filtered on
  |v|^2 >= 1.0, which ADMITS exactly-1 single-cell swap stamps - though the dispFlag doc says
  only true net displacements belong there. Every ordinary swap injected a 1-cell offset that
  decays in ~3ms = one frame = the visible twitch. Now strictly > 1.0: single-cell swaps no
  longer fold; multi-cell marchers still interpolate smoothly.

### In-place vibration fix round 2 (deployed 5363F994...41B309)
- foldOffset bounds the render offset by the step's own travel (max(1,|delta|)): oscillating
  voxels re-added the same +d at the same cell every sync (same sign, so the zero-crossing rule
  missed it) and grew to the 4-cell clamp. Lag beyond one step is never needed.
- Equal-pressure pool-widening moves require >=2 liquid neighbours: a lone edge pixel crawling
  leaves a notch that churns forever - the residual vibration source in settling pools.

### In-place vibration fix (deployed 49E4D9BD...CE1ED7F)
- Render offset fold could cross zero: a voxel swapping A<->B got off=+d then -d, overshooting
  past rest and springing back every sync - a perpetual sub-cell shimmer. foldOffset() now
  never lets an offset change sign (arrival at rest wins) and snaps |off|<0.02 to zero.
- Remaining suspects if any shimmer persists: liquid equal-pressure churn at spread speed >100%
  (the deliberate pool-widening moves) and the 30 Hz dynamic colour blend - both config-tunable.

### Ghost frame (~2ms lag) for smoother voxel motion (deployed 715C622D...6C2BF1)
- One extra dim quad (alpha x0.35) per visibly-moving billboard, drawn at an exaggerated
  interpolation offset: the decay is exp(-t/tau) so 2ms earlier = offset*(1+2/tau), capped at
  +1.5x. Budget-capped at 2048 ghosts/frame, plain billboards only (no creatures/cube bits).
  Cell coords now computed whenever offsets are active (needed by the ghost math).

### Static pixel-tail fix (deployed 5BAF622D...6590BFB)
- settleStatic let any static with air below and <=1 sideways support creep down slowly, so
  blob undersides shed a one-voxel tail (grav shared it via the straggler path). Now: grav
  sources return immediately (always float, never shed), and any voxel touching ANYTHING in
  6 directions is structure and never creeps. Only a fully isolated stray voxel settles.

### Math review (deployed 83CD727A...BBDEFD4)
- Arrhenius cache bucketed at the LOW edge (idx*5-50): 22C computed as 0.87 instead of 1.00
  (-13%, worst ~-15% at bucket bottoms). Now caches the bucket CENTRE (+2.5C), worst error ~7%.
- Noise dissolve ((u*2)>life) hid 50% of voxels on the first fade tick (life=31) then ramped to
  3%: discontinuous. Now (u>=life): visible fraction = life/32 exactly, linear and continuous
  (100% at 32, 50% at 16, 3% at 1).
- Numerically verified correct: blackbody LUT index/interp/clamps, heatBlendK (0 at 527, 0.46 at
  1000, 0.75 at 1200, 0.88 cap), distance-decay steps (1/2/3/5/9 at dist 24/25/48/100/192+),
  Arrhenius clamp saturation (>=~200C all capped; calls capped x4 anyway), src consumers
  (charge counters, clone id, creature home) unaffected by the gas increment.
- Judgment call (pre-existing, not changed): lifeUnits = ticks*1.5/10 and aging removes 1 unit
  per 30 ticks -> effective lifetime = 4.5x nominal ticks (steam table 220t actually lasts ~50s).
  The "one unit = one second" comment is off (30 ticks = 1.5s); changing it would retune every
  element's lifetime, so left as designed.

### Distance-decay lifetimes + grav lone-grain fix + noise dissolve (deployed C24F141C...733C130)
- Gas/energy travel distance now tracked (swap/swapLocal increment src on empty moves, creatures
  exempt); ageParticles adds distance decay (dist>24: +dist/24 per aging tick, cap +8) for GAS/
  energy finite-life voxels. STEAM at <=100C exempt (condensing into raincloud = the exception;
  distilled rain is liquid kind, naturally exempt). Creatures exempt.
- Grav regression fixed: lone grains float again (no grav within 3x3x3 -> float); only voxels
  shed from a cluster (grav nearby but not face-adjacent) drop via straggler bypass.
- Noise dissolve: finite-life gas/energy voxels always speckle-fade in their last 32 life units
  (hash threshold in draw loop; coords computed for them), toggle still gates other kinds.
  Alpha mist fade unchanged (complementary).

### Eat-effects from user list + P-inspect guides (deployed F877DB77...085E, hash-verified)
- ConsumeLogic.Potion extended with optional secondary effect (backwards-compatible ctor);
  applyBowlDrink applies it + MILK clears all effects. Instant Damage mapped to MobEffects.HARM
  (amp = level-1; ANTIMATTER/LIGH = X). Existing sane entries kept (water breathing, gold
  absorption, GRAVITY/GRAVITON levitation = the flying ones, foods); changed where list differed
  (acid->HARM+Poison, mercury->nausea+poison, iron->strength+poison-overdose, osmium inert null,
  napalm moved out of fire-only branch to CONFUSION+fire+POISON, etc). New lines for compounds,
  Chemistry-II salts/solutions, and ~35 periodic-table elements previously on kind defaults.
  Durations keep the existing dose-scaling formula (per-element list durations not encoded);
  max 2 effects per element.
- P-inspect pages: REACTION_GUIDE entries added for all 13 Chemistry-II elements.
- Supersedes pending 913138C1 (worm/bird/column fixes included).

### Worm/bird cleanup + blob column fix + user-list batch 1 (built 913138C1...7529C, deploy pending game close)
- Worms no longer chip wood into sawdust: fast-powder wood-chip reaction exempts worm/ant
  segments (they were generating SAWDUST when crawling over wood at speed).
- Birds: perched droppings (DIRT deposits) and nest-building (shuffling GLUCOSE/DUST voxels
  around the perch) removed; plumage/result unchanged, perched birds simply rest.
- Column beneath solid blobs: settleStatic creep now refuses voxels that are part of a
  connected mass (same-id above with sideways support) - only truly lone fragments settle,
  so globes stop shedding a dotted column from their underside.
- Grav stragglers: connected cluster still floats (exemption kept), but an isolated grav
  voxel with no grav neighbour now settles to the ground instead of hanging frozen forever.
- User-list batch 1: salt+ice flash-freeze; fulgurite (sand+SPRK/ELECTRON/THDR -> GLASS tube
  downward); wax smoke-trail relight; snow Leidenfrost skitter+steam; napalm black smoke;
  oil boilover fireball; fire whirl (cluster+O2 superheat, stretches up); boiler rupture
  (STEAM>=120 pressure burst); backdraft (dense smoke+O2+flame); compost self-heat to 70C+steam;
  trunk petrification (very slow, SAND+water); uranium Cherenkov blue tint on water; PHOTON
  triggers H2+Cl2 detonation; ELECTRON aurora green tint on O2; neutron activation Na->ISOTOPE;
  proton+Li -> 2xHELIUM; iron sparkler sparks; plaster sets with water -> CERAMIC; nitrate+base+
  water endothermic freeze (ICE -20C); plasma streamer crawl; rime feather growth into FOG;
  hydrogen+soap pop; Mentos geyser (BUBBLE_WATER+SUGAR); cyanotype (BLUE_PHOTON+FeSO4 -> blue
  precipitate); ruby tint (RED_PHOTON on ALUMINA); void water boil/freeze flash.
- Enhancements to existing handlers: fireworks burst now takes flame-test hue from touching
  metal salts (else random); fuse chain leaves smoke trail; sulfur flame tinted blue #3366FF;
  SAWDUST added to dust-explosion fuels; BERYLLIUM emerald added to glass-tint block.

### Review pass + glass tinting/dissolution (deployed FA5FC07A...4B33CF3)
- Review fixes: (1) E° displacement rolled once per DIRECTION (up to 6x intended rate when
  surrounded by solution) -> break after first eligible candidate. (2) Tollens mirror never
  depleted silver nitrate (infinite silver) -> morph spent reagent to SALTWATER. (3) LN2+water
  wrongly made STEAM -> now flash-freezes interface to ICE(-80C) + nitrogen boil-off (real physics).
- New: glass tinting by metal oxides at >800C (Co blue #2440FF, Mn violet #8A3FFC, Au ruby #FF2A4A,
  U green #66FF33 via setTint on GLASS neighbors); SALT/SUGAR dissolution into water; tin pest
  (<5C slow crumble -> BROKEN_METAL); hot copper black oxide skin (-> BROKEN_METAL).
- Audited rest of tonight's batches line-by-line (6140-6389 + displacement): morph/put coords,
  temp gates, roll denominators, product proxies all consistent; no other defects found.
  Color math re-verified: heatBlendK smoothstep values at 700/1000/1200C, LUT index math,
  ageDim fraction normalization (FLAME 24u / SMOKE 63u), oxy threshold vs Phase-5 floors.

### Heavy-metal + animated + more reactions (deployed 9350A6B8...83163, supersedes 0EF53C1C/3D566186 pending builds)
- More batch: brine electrolysis (Cl2+H2+base bubbles); acid/vinegar etches STONE->SAND+CO2;
  galvanic Fe-Cu corrosion accelerated; rust creep into adjacent iron; baking soda thermal
  decomposition >150C (CO2 + SALT proxy); dust explosions (dense SUGAR/COAL_DUST near flame);
  Mg burns in CO2 (flame + ALUMINA ash proxy); Fenton peroxide+iron O2 burst; red-hot STEEL quench
  crack -> BROKEN_METAL + steam; Pb+S -> BROKEN_METAL (galena proxy); LN2+water violent boil-off
  -> NITROGEN; distilled-water freeze front; cold honey -> SUGAR crystals; warm milk souring ->
  VINEGAR.
- Animated batch: Cu/Ag dendrite growth into own salt solutions; Cu patina -> COPPER_HYDROXIDE
  (very slow); Tollens silver mirror (AgNO3+glucose -> SILVER film); Fehling 3-body (CuSO4+glucose+
  BASE -> red RUST_POWDER proxy); catalase foam (BLOOD+peroxide -> FOAM+O2); Mg thermite (2600C +
  spark shower); rocket candy (SUGAR+NITRATE jet flame); molten salt+water crackle (steam + salt
  spatter); sodium acetate crystallization wave (solid triggers neighbor solution chain + heat);
  freeze front (cold water touching ICE crystallizes cell-by-cell); Zn+steam -> H2 (hot only);
  Hg+S -> cinnabar (RUST_POWDER red proxy); gallium embrittles ALUMINUM -> AMALGAM; hot Fe+Cl2 ->
  RUST_POWDER fumes; BAKING_SODA+ACID hard fizz (CO2 + brine).
- Audit: IRIDIUM/ANTIMONY/CHROMIUM/COBALT/MANGANESE had ZERO VoxelSim mentions; ARSENIC/CADMIUM/
  OSMIUM/NICKEL near-zero. Added: acid+H2 for Mn(-1.19)/Cd(-0.40)/Ni(-0.26)/Co(-0.28) in the Phase-1
  acid chain + E° displacement entries; amalgams (Hg+Au/Ag/Al -> AMALGAM; Al+Hg slow embrittle);
  Ag+Cl2 tarnish -> SILVER_CHLORIDE; Os+O2 hot -> POISON_GAS (OsO4); As+O2 hot -> POISON_GAS;
  Sb+Cl2 hot -> POISON_GAS; U+hot water -> H2 (steam splitting); Pu+water hot -> FLAME
  (pyrophoric hydride, slow roll); Pb moist-air corrosion crust (AgCl white proxy, very slow);
  Th+O2 hot -> CERAMIC (ThO2); Au aqua regia (NITRIC_ACID+SALT+heat -> HEAVY_WATER proxy).
  Deliberately inert (correct): IRIDIUM (nothing touches it), CHROMIUM (passivates), TUNGSTEN
  carbide (no element), Au in plain acid/chlorine alone.

### Color rollout (blackbody / flame-test / pH / chemiluminescence / blending / palettes)
- Phase C1 (done, 89249CC0): vendian blackbody LUT (256-entry, log-T interp, baked intensity,
  0 below 527C) replacing crude ramp in slow path + saturation fudge in fast path; heatBlendK
  smoothstep 527->1527C; FLAME soot-LUT branch; thermal view blends to LUT above 527C;
  Voxels.flameColor table (Li/Na/K/Ca/Sr/Ba/Cu/Pb/Zn/B/Tl/Rb/Cs) + inheritSourceTint hook.
- Phase C2 (done, F78A7B45): oxy-flame blue-white override >=1600C (fast+slow paths); pH indicator
  tinting (ACID red / BASE violet quantized blends); chemiluminescence branches (TRITIUM blue,
  GLOW warm pulse, temp-independent); flame-test early-return in inheritSourceTint (skips
  vibrant/stain dilution) + neighbor preference for flame-test metals + generalized tick
  flame-vapor block (all flameColor metals via 6-neighbor loop).
- Phase C3 (done in F78A7B45 except halo): age-LUT lifecycle dimming via new fastColor life param
  (9 renderer sites plumbed, maxLife snapshot in refreshTuning) for SMOKE (also hot-soot warm
  tint), STEAM (new branch + animated() refresh), FLAME (tinted+untinted). Halo additive switch
  DEFERRED: audit verified lightning() is a drop-in (SRC_ALPHA,ONE) but carries weather-target
  binding + cull-on + second-batch risks under Embeddium with this codebase's crash history;
  fallback is a mod CompositeRenderType (LIGHTNING_TRANSPARENCY + NO_CULL + main target).
  Needs an in-game test session before shipping. Cosine-palette unification skipped (fireworks/
  bismuth sine cost is negligible at dyn cadence; BB/AGE LUTs already cover the hot paths).

### Chemistry rollout plan (user: "add all, break into phases")
- Phase 1 (done, D6DCEB35): acid+metal H2, neutralization heat, salt-on-ice, hc fixes.
- Phase 2 (done, E6242723): 7 new elements appended after YOLK (IDs preserved): molten_tin (232C),
  molten_lead (328), molten_zinc (420), molten_silver (962), molten_salt (801), solid_mercury (-39),
  mercury_vapor (boils 357, condenses <=300). Phase pairs with hysteresis bands; ModBlocks regs;
  generated blockstate/model/item-model/loot/textures/lang assets; PT_WEIGHT/PT_CONDUCTIVITY/
  PT_MELTING/toxicity entries; molten()/isMoltenMetal() extended. NOTE: not yet in WandPalette
  curated lists (placeable via creative inventory items).
- Phase 3 (done, 887A1C0D): 6 elements appended (copper_sulfate/silver_nitrate/iron_sulfate/
  zinc_sulfate solutions, silver_chloride + copper_hydroxide precipitates) + generic E° displacement
  handler (metalEo/solutionEo helpers; rate+heat scale with potential gap; wrong-way pairs inert),
  AgCl precipitation (AgNO3 + salt/brine), Cu(OH)2 + Fe(OH)3-as-rust precipitation with BASE,
  nitrate+fuel ignition gated by heat/flame/lava, chlorine+fuel contact ignition, molten-metal+water
  steam flash (iron splits some steam to H2), saponification oil+base->soap.
- Phase 4 (done, B3E1586A): Arrhenius scaling in react() wrapper - Ea=50kJ/mol normalized at 22C,
  cached by 5C steps; cold randomized skip (0C ~x0.19, -20C ~x0.03), hot up to 3 extra reactInner
  rolls (cap x4 effective). Hard temp gates inside reactInner unchanged; Tron exempt.
- Phase 5 (done, 00B8412F): latent heat at phase() tail (melt absorbs clamped at threshold,
  freeze/condense releases clamped at threshold; boiling exempt - paid by boiler); oxy-fuel flame
  tiers (floor 1600C in O2 / 2000C in LO2, radiance 120 vs 65); pressure-shifted boiling
  (+0.5C/unit, evaporation suppressed by pressure - Le Chatelier); PT_WEIGHT density audit
  (Au>W>Hg>Pb>Ag>Cu>Fe>Sn>Zn, lava/quartz/clay/salt melts corrected to float on metals).
  ALL PHASES COMPLETE.
- Phase 6 cleanup (done, 3BD898DF): incomplete combustion (sealed/no-air burning fuel smoulders
  to SMOKE instead of FLAME), slow sub-boiling evaporative crystallization of saltwater->SALT,
  WandPalette appended "Chemistry II" category with all Phase 2+3 elements (append-only).

### Latest batch: chemistry batch 2 elements (see plan above)
- Already present (verified, not duplicated): thermite Al+rust->molten iron @2500C, acid+Mg->H2,
  O2 rusts steel, Na/K/Li+water violent rules, real PT_MELTING/PT_BOILING tables, phase thresholds
  at real mp for Fe/Cu/Au/Al/quartz/wax/dry-ice/LOX.
- Acid + above-H metals (Zn brisk, Al film-slowed, Fe moderate, steel slower, Sn slow, Pb armoured
  crawl) -> HYDROGEN + heat + pressure. Below-H metals (Cu/Ag/Au/Hg) deliberately inert to acid.
- Neutralization products now come out at 110C (was AMBIENT) - acid+base visibly steams.
- Salt-on-ice: salt/saltwater contact melts ice down to -21C (freezing-point depression).
- Conductivity fixes: mercury 251->64, brick 251->70, wood 164->80, deuterium 251->29 (PT scale;
  mercury/brick/wood were metal-tier conductors, real k is low).
- Deferred (bigger/riskier): molten Sn/Pb/Zn/Ag/salt elements, Arrhenius rate scaling, latent-heat
  plateaus, oxy-fuel flame tiers, E° displacement plating (needs metal-salt solution elements).
- Deployed D6DCEB35...22FF5F9.

### Latest batch: grav immovability guards (swapLocal + swapVoxels grav-target refusals)
- Spire still visible after settleStatic fix: pre-fix displaced grains now float frozen below
  the ball (grav exemption stops them falling/clearing), plus swapLocal lacked swap()'s
  grav-target guard. Added guard to swapLocal and DustWorld.swapVoxels so no swap path can
  displace a well cell. Existing spire remnants must be cleared by breaking the ball.
- Deployed 84CEEAD6...BEA3B5F30E.

### Latest batch: grav spire fix (settleStatic exempts grav sources)
- GRAVITY is K.STATIC; settleStatic (unsupported-fragment creep) had no grav-source exemption,
  unlike the GAS branch which explicitly floats grav sources. Bottom-of-cluster GRAVITY voxels
  with air below and <=1 side support crept down one by one - the 1-wide dotted spire under
  the ball. settleStatic now returns early for isGravSource(id), next to the DMND exemption.
- Deployed 84357193...ACF68AA69.

### Latest batch: GRAV ball shape (surface-first packing; Newtonian shell rule + horizontal rim slip)
- Mohawk cause: pullLocal processed buckets closest-first, so interior voxels moved and
  restamped (pullStamp) the cells below the surface every pull - the surface layer could
  never sink into the pack and arrivals stacked upward into a spike; bottom arrivals
  similarly dangled as strands. Now farthest-first: surface sinks before interior moves.
- VoxelSim.pullToward: shell rule (no swap-through-occupied within Chebyshev 2 of the grain,
  matching the Dust march) and rim slip restricted to horizontal, toward the well axis
  (random vertical slips ratcheted matter up between multiple grain centres).
- Deployed 4DD28E63...7CC5.

### Latest batch: GRAV ball-up speed (move budget 1024 -> 16384, bigger step caps)
- Ball-up slowness was throughput: MOVE_BUDGET capped cross-field marching at 1024 cell-moves
  per field per tick, so a full pool field (~50k moves to drain) took many seconds per layer.
- Budget -> 16384; pullSteps formula 4+(100-w)*24/100 (water 14 -> 17); marchWorld cap 14 -> 20.
- Deployed B0FBA553...693AA80.

### Latest batch: GRAV accretion ball (centroid target + shell-resting pack)
- Teardrop cause: pullFromWell targeted the first-found grain (index-biased cluster corner),
  pullLocal targeted nearest individual grains, and tryStep swapped through occupied cells
  everywhere - endless churn tunnelling to grains instead of a packed shell growing outward.
- pullLocal and pullFromWell now target the grain cluster CENTROID (full scan average).
- Shell rule: within Chebyshev 2 of the target, matter only enters empty cells (tryStep and
  the cross-seam swap in marchWorld) - core packs solid, ball grows outward as a shell.
- Deployed 7B7A54A3...730ED86.

### Latest batch: GRAV pull stronger (held liquids stop falling; bigger march budgets)
- Root cause of "water just falls": liquid fall was NOT gated by gravHeld (old comment said
  deliberate), so fall velocity spooled toward the 30-cell terminal while GRAV hauled the voxel
  up 8 cells/tick - gravity outran the pull. Powder fell correctly because its term IS gated.
- Liquid + powder branches: while grav-held, fall term is 0 and fallVel/fallFrac are zeroed
  (release restarts acceleration smoothly from 0). Lava/molten boost skipped while held.
- pullSteps formula raised (3 + (100-w)*20/100; water 45 -> 14) and marchWorld cap 8 -> 14.
- Deployed 2C75464F...540AEC1F.

### Latest batch: GRAV march fixes (seam swaps, proportional axes, stamp-on-move only)
- Diagnosis from screenshots (column under well, frozen chunks mid-air, pool not draining):
  cross-field march stalled at occupied block seams and reset mover state via putExact;
  dominant-axis-first marching streamed matter in a vertical column; blanket holdMagnet
  pre-stamps levitated voxels that never moved.
- DustWorld.swapVoxels: full-state cross-field exchange (all per-cell arrays + displacement
  stamps), used by marchWorld at seams (through occupants like tryStep); moveVoxel fallback
  only into empty air with no field.
- marchLocal/marchWorld: first axis now picked proportional to distance share
  (weightedFirstAxis, same isotropy trick as pullToward); axisOrder removed.
- holdMagnet stamps removed from pullLocal/pullTowardWorld pre-passes; tryStep stamps only
  landing cells that actually moved.
- Built and deployed C9167BA6...2B17B (hash-verified; first deploy attempt held while game ran).

### Latest batch: Liquid flow slider replaced by Liquid spread speed (%); plunge removed
- Why the range-doubling pass "didn't work": range was never the binding constraint on flat
  ground - the deterministic surface-rest gate (supported + no adjacent side drop -> rest),
  the equal-pressure downhill gate, settled-rest probability and multi-step cooldowns were.
- New LIQUID_SPREAD_SPEED config/slider (0-300%, default 200): chained spread attempts follow
  the voxel to its landing cell (mvX/mvY/mvZ, cooldown bypassed for chains), cooldowns scale
  down by speed, surface-rest gate bypassed above 100%, equal-pressure sideways moves allowed
  on a growing share of attempts, friction/settled-rest probabilities divided by speed.
  0% = no sideways spreading (falling still works). Snapshot in SimTuning.liquidSpread.
- Removed: LIQUID_FLOW config + slider (legacy prefs value migrates x50 onto the new scale),
  the flow>1 column plunge swap, and the origin-cell repeated spread() calls that mostly
  no-opped after the voxel moved. Custom-preset slot now stores the percent.
- Deployed D4FF6DAC...2E77FD6C.

### Latest batch: settling liquid spread reach doubled
- spread() base ranges doubled: water 8->16, acid 5->10, oil 4->8, lava/molten 3->6,
  viscous 2->4, other liquids 5->10. Pressure/volume bonuses unchanged; total capped at
  field size sn; source-decay divisors doubled with the table (80/64) to keep proportions.
  Moves remain one adjacent cell per call - reach only, no leaps.
- Deployed 32B208BF...C26869152F83.

### Latest batch: deep audit round 3 (gravityCondense full-state swap; drift/spread/heat/fall re-verified)
- gravityCondense hand-rolled its swap (c/t/life/exposure/tint only), dropping press/src/rainbow/
  drops/wet/charge/fallVel/fallFrac/heading and never recording motion; now uses swapLocal.
  (Method currently has no callers - fix is latent-correctness, zero behavior change.)
- Re-verified clean: drift() air index (layer() passes local 0..sn-1; airIdx clamping equivalent
  for all sn in use), spread() downhill/pressure gates + heading/cooldown writes, can()/fall()
  density ordering + friction gate (friction max 0.75 -> gate max 0.41), heat() cold branch +
  colorVersion compare, explode() radius clamps + chain-arming gate, put()/morph() state resets
  (wet/charge intentionally stay with the cell), no direct .c[] writes bypassing setCell.
- acceleratedSteps cached its Math.pow(0.5, smoothness-1) rate multiplier keyed on the smoothness
  value (was evaluated per falling voxel per step - pure waste, identical result).
- Deployed D702B6A5...FC8BF78677A9DA5E (supersedes DDD1ADF7 from the first round-3 build).

### Latest batch: deep audit round 2 (reaction-cache swap invalidation, addAirHeat snapshot)
- swap()/swapLocal() now noteReactionChange both arrival cells when a reaction cache is live
  (previously only put/morph invalidated it - reactions that swapped then re-read neighbours via
  the cache could act on stale entries).
- addAirHeat uses the SimTuning ambient snapshot instead of two PowderConfig.ambientTemp() callouts.
- Audited clean this round: phase() thresholds/hysteresis, tickWetCharge, DustBlockEntity census +
  empty-field warm-keep, air Poisson sign conventions, reflect/PERP tables, drift air indexing,
  ParticleBlock fall cap (bounded by FALL_STEP_CAP), wake coverage (paint/swap/undo/mine/portal).
- Deployed 263395B3...237EDA213E40.

### Latest batch: math audit fixes (simple-gravity diagonal corner-clip + missing recordMotion, particle divisor)
- gravityAttractSimple stepped diagonally on all axes at once (signum on x,y,z), clipping through
  wall corners unlike the Newtonian axis-step path; now dominant-axis steps only.
- gravityAttractSimple never called recordMotion (pulled voxels snapped in simple mode); now records
  net displacement like pullToward.
- GRAV sparkle spawn position divided by hardcoded 16 instead of sn (wrong in 48^3 fields).
- Audited clean: air Poisson signs, reflect/perp tables, heat exchange conservation, hydrostatic
  press bounds, fall table math, heading/cooldown clamps at smoothness 300.
- Deployed 717EE461...D0359C9098.

### Latest batch: less steam/lava/water + mist fade + heat early-out + keyframe 1000 + denormal flush
- Creation cuts: reaction steam/lava pass rate 1/2 -> 1/3 in put(); reaction-water fizzle floored
  at 85% in the tuning snapshot. Lifetimes: steam 300->220, water 900->700, lava 2400->2000 ticks.
- Mist fade: finite-life voxels (life<40 units) fade alpha linearly to 0 at expiry in both rebuild
  paths (flat scan + slab scan) - dissipation reads as mist thinning instead of popping.
- Heat early-out: conduction exchange skipped when |tn-t| < 0.05 C (both local/remote paths) -
  ambient-settled voxels no longer write temps / bump colorVersion (recolor+sync churn).
- Delta keyframe interval 200 -> 1000 syncs. Velocity denormal tail flushed in acceleratedSteps.
- Deployed E8E9EE7A...31C036.

### Latest batch: HOTFIX retained VBO permanently disabled (second native AMD driver crash, same offset)
- 00:19 session: crash in atio6axx.dll+0x2406c7d seconds after dimension change, on the round-2
  retained path (probing caught an upload error in the prior session but cannot prevent a driver
  fault during the call itself). drawWithShader under Embeddium on this driver is unsafe.
- retainedAvailable() now returns false permanently (both loose and stable paths dormant;
  capture/draw code retained for reference). Per-frame emit path is the supported renderer.
- Deployed B6AE6436...459F.

### Latest batch: slab partial rebuilds (loose 16^3 fields rescan only changed Y-slabs)
- rebuild() gains a slabbed path (non-stable, sn=16, secondary=0): 4 slabs of 4 Y-levels; clean
  slabs (cells identical to BE.builtC, updated after each geometry rebuild) reuse their segment
  arrays (colours refreshed from the previous flat rgba); dirty slabs rescan via scanSegment
  (identical per-voxel logic) with per-slab threshold sampling + hysteresis.
- Flat concatenated arrays are assembled from segments, so draw loop, dynSlot partition, VBO
  capture and greedy walls work unchanged. Stable/large fields keep the original flat rebuild.
- Deployed 6E503B93...ECBDCDA8 (includes fall cap 30 default).

### Latest batch: screenshot values baked as FULL defaults (voxel 180, smoothness 200, fall cap 32, TPS 10, emission 20, liquid 4)
- Loved-state backup first: %TEMP%\pc-backup-loved2-20261216-000706 (E959BD31 jar + src).
- PARTICLE_DELAY_DEFAULT 1->2 (TPS 10 at 1 pass), FALL_STEP_CAP_DEFAULT 10->32,
  LIQUID_FLOW_DEFAULT 1->4, ClientSimState.voxelSize 1.65->1.80; preset statics/slider tiers now
  apply voxel 180 + TPS 10 at every tier; custom-seed/reset-to-tier2 TPS 10.
  (Motion smoothness 200, emission 20% already matched.)
- Deployed A9BAE0D1...5326798.

### Latest batch: field-proliferation caps (OOM crash at TPS/smoothness 32 - ensure() created fields unboundedly)
- Crash stack: OOM allocating DustBlockEntity in VoxelSim.ensure <- swap <- drift <- stepMotion.
  Gas drift crossing into air blocks creates a new ~250KB field per border cell; at high TPS the
  chain proliferates thousands of fields -> heap death.
- Caps in ensure(): total live VoxelBlockEntity instances < 8192 (counted in ctor, decremented in
  setRemoved) and <=64 creations per game tick. Beyond caps, swaps/puts abort cleanly (null owner).
- Deployed E959BD31...169DFA1.

### Latest batch: tick-cost round 2 (gas sleep, load stagger, zero-pressure skip)
- Gases no longer mark busy unconditionally (settled smoke fields sleep; movement sets changed
  via swap as before). Load-herd stagger: first-step slots spread over 20 ticks (single placed
  fields step immediately). pressureStep gated on anyPressure() again.
- Deployed 8A2762DF...6B9E9F63E.

### Latest batch: OOM/leak fix - sync backoff under overload, per-field pass budget, rebuild budget
- User log: sliding Voxel TPS up -> "Can't keep up" escalation -> OutOfMemoryError in Netty
  writeAndFlush queue (integrated connection has no backpressure drop). Cause: TPS slider multiplies
  passes x sub-tick flushes per field per tick; each flush packs full temp/pressure arrays and
  queued packet objects accumulate faster than the client drains them.
- Fixes: per-field pass budget restored (passes>0 dropped past 6 ms, pass 0 always runs);
  overload detection (tick gap >70 ms) disables mid-tick flushes and halves end-of-tick sync rate;
  renderer caps geometry rebuilds at 6/frame (excess fields draw previous cache, retry next frame).
- Retained VBO round 2 confirmed clean before the OOM (probe caught upload error, no crash).
- Deployed A446DA88...8248A7A.

### Latest batch: slider value names (Weak/Balanced/Full/Custom) + stable-path retained VBO
- Quality slider now labels values Weak/Balanced/Full/Custom (IntSlider.withValueNames).
- renderStable cubes now retained-VBO too: capture emits ALL faces (camera-side tests would go
  stale; depth resolves hidden faces), dynamic-colour/moving slots stay per-frame via dynSlot
  (now filled in the stable rebuild branch). finishCapture factored out shared by both paths.
- User confirmed round-2 retained path clean (no [powdercraft-gpu] errors, no crash).
- Deployed 4BB7D7AA...CCC70D.

### Latest batch: shipped defaults = live session values; GPU residency round 2 (probed, warmup-guarded)
- ClientSimState.voxelSize default 1.80 -> 1.65 (matches tier 0/1 effective value). All other
  shipped defaults already matched the live session (TPS 20, fall cap 10, motion smoothness 200
  with range to 300, emission 20%, liquid flow 1, interp locked 10%, quality preset 0).
- Retained VBO re-enabled with safeguards after round-1 AMD driver crash: glGetError probe after
  setup/bind/draw/unbind/upload (first error logs "[powdercraft-gpu] ..." once and disables retained
  VBOs session-wide, closing the buffer); 2 s session warmup skip; retained draw moved BEFORE the
  vanilla batch opens (right after pose/camera setup) to avoid mid-batch GL state interference.
- Deployed A6CF49EB...577DF25F. Awaiting user launch: absence of [powdercraft-gpu] log lines =
  clean retained path on AMD+Embeddium; presence names the failing step.

### Latest batch: HOTFIX retained VBO disabled after native AMD driver crash (hs_err_pid7336)
- User log: GL_INVALID_OPERATION (1014) storm then JVM fatal EXCEPTION_ACCESS_VIOLATION in
  atio6axx.dll seconds after dimension load, on the retained-VBO build (D023EFD6). Raw
  VertexBuffer.drawWithShader inside the BER corrupts GL state under Embeddium on this driver.
- Fix: retainedEnabled=false gates both capture and draw; per-frame emit path (loved state)
  restored. Capture/draw code dormant. Do not re-enable without isolating the GL error first
  (likely VAO/shader-uniform state vs Embeddium's renderer; needs a debug-context test).
- Deployed CFF34758...D8995.

### Latest batch: retained VBO for static voxels (block-style GPU residency, hybrid per-frame dynamics)
- On the first frame after a rebuild, static slots' vertices are tee-captured into a persistent
  VertexBuffer (upload once per snapshot); later frames draw it with debugQuads render state +
  positionColor shader (projection from the game's own fov field, reflectively read) and emit
  only dynamic slots per frame (dynamic colour, creatures, gliding/offset voxels).
- dynSlot partition computed at rebuild (dynamic/creature/vx-vy-vz/offsets). Recolour drops the
  VBO (recapture next frame); cache replace/invalidateAll close buffers; any GL failure sets
  vboFailed and falls back to the per-frame path permanently for that cache.
- Deployed D023EFD6...43C1643C.

### Latest batch: tick-cost cuts from log evidence (Can't keep up 33s behind) - plane skip done right, grav gates
- Log shows server saturation escalating to 675 ticks behind with many blobs placed. Per-field
  fixed costs now gated on maintained counters (single mutation point setCell; rebuilt on load):
  gasOcc bitmap + gravCount/gravitonCount in VoxelBlockEntity.
- layer(): CORRECT strided empty-plane skip (per-z-row occupancy words; gas pass uses gasOcc,
  solid pass occupancy&~gasOcc) - powder-only fields skip all 16 gas planes, sparse fields skip
  empty planes. (Previous contiguous-block version was the floater bug - removed, now correct.)
- orbitStep(): returns immediately when gravitonCount<2 instead of scanning 4096 cells/step.
  gravityPostPasses(): returns when gravCount==0 instead of scanning per pass.
- Deployed 88EA7A52...CC2A6.

### Latest batch: lowest tier made smooth too (cap/mesh unified) - loved-state backed up first
- Backup (user loved AC5D6AAC state): %TEMP%\pc-backup-loved-20261215-230634 (jar + full src).
- qualityPixelCap = 7034 and qualityMeshRefreshMs = 0 at ALL tiers (were 3500/5500 and 16ms at
  tiers 0-1); tier-0/1 voxel size 150/165 -> 165. Tiers now differ mainly in voxel size.
- Deployed 4985F432...DF0B26C.

### Latest batch: Motion smoothness default 200 (range 300) + custom preset (3) with red reset
- MOTION_SMOOTHNESS_DEFAULT 100 -> 200; slider/config range 0..300 (Voxels clamp 3.0; formulas are
  clamped-safe at s=3: cooldown 14 steps, heading keep 0.98, accel x0.25).
- Quality preset gains index 3 "Custom": leaving it captures live slider values into
  ClientPrefs.custom* (persisted in properties); entering restores them. First entry seeds from
  current values. applyPresetStatics skips tier 3 so saved values stand across launches.
- Red "Reset custom preset to #2" button as the last row: overwrites the custom store with tier-2
  values (and switches to preset 3 so it applies visibly). Label drawn red in render() overlay
  (vanilla buttons ignore component colour).
- Deployed AC5D6AAC...49DD.

### Latest batch: quick-wins bundle + greedy wall meshing (frustum cull, delta re-enabled)
- Per-voxel frustum/distance cull in loose draw loop (behind-camera via FORWARD dot, >128 blocks skip).
- Delta sync re-enabled (fresh-client covered by ResyncPacket + 200-sync keyframes).
- Greedy meshing (0fps) for loose-path wall cubes: collected during loop, merged per axis/slice/
  same-colour into rectangles with cubeFace-identical winding; falls back to cubeFaces for sn>16.
  Stable-chamber cubes not yet greedy (deferred).
- Deployed D4AA6154...277BF.

### Latest batch: sampling hysteresis (deadbanded rebuild threshold count)
- Rebuild keep-threshold now reuses the previous build's effective count while the live count is
  within ±5% (Cached.sampleCount chained through rebuild calls), so marginal-cell membership is
  stable across rebuilds under small churn instead of flipping a few dozen cells per snapshot.
- Deployed 14066215...D08AD64.

### Latest batch: spawn scale-in reverted; sub-cell fall fractions (true continuous positions)
- Spawn scale-in fully removed (prevC field/snapshot, Cached.spawnNano, draw scaling).
- Sub-cell positions: new per-voxel fallFrac[0,1) accumulator - acceleratedSteps now moves
  floor(frac+v) cells and retains the remainder (blocked resets frac; velocity rules unchanged).
  fallFrac exchanges through swaps, zeroes on put/morph, persists as "ffrac" (byte/255).
- Sync: sparse vVec stride 3->4 (4th byte = fracY quantized), both full and (dormant) delta paths;
  client decode accepts stride 3 (legacy) or 4. Offset fold corrected for fraction change:
  offY -= vy - (newFrac-oldFrac) keeps absolute drawn position continuous across snapshots.
- Draw: cy -= fracY * cellHeight on top of centres+offsets. Gases unaffected (frac stays 0).
- Build succeeded; deploy held (game running).

### Latest batch: swap-stamped displacement flags (all swap paths glide) + spawn scale-in
- swap()/swapLocal() now flag BOTH arrival cells with their actual swap displacement (dispFlag=1,
  source only if a displaced voxel arrived there). Per-cell stamp = final occupant's last arrival
  displacement; recordMotion still overwrites marchers with net displacement. This covers every
  bare swap site (gravity pulls, reactions, creature hops, player-adjacent swaps) without per-site
  bookkeeping. Multi-cell plunge leap (dropTo) explicitly clearMotion'd to snap.
- Spawn fade: VoxelBlockEntity.prevC snapshots ids at load() entry; rebuild marks cells empty in
  prevC with spawnNano=now; draw scales them in smoothstep over 90 ms. Chunk-load pop-in softened too.
- Deployed 86318AA3...B3A9.

### Latest batch: per-frame draw-path cleanup (hoisted divisions, cached perm, lazy coords, dyn 30 Hz)
- pixelAniso/birdQuad/trail/halo geometry no longer divides sx/sn per voxel: FRAME_WX/WY/WZ/C0
  statics set once per render()/renderStable() entry (render thread only).
- LOD scramble permutation cached in Cached at rebuild (was gcd search per frame per field).
- Cell coords (vx,vy,vz divisions) computed only for dither/sheen/creature/trail paths; common
  path reads Cached.centers. Trail displacement reads gated behind the motionTrails toggle.
- Dynamic colour refresh 120 Hz -> 30 Hz (waveforms are 1-6 Hz; temporal blend unchanged).
- Deployed 1481D949...967B2.

### Latest batch: sim audit cleanup (dead solver/budget code removed, element accessors bounds-guarded)
- Deleted ~180 lines dead code: liquidPressureSolve + fluid arrays + vel/sample helpers (uncalled
  since the solve drop), anyPressure, budgetTick/budgetStartNano fields + assignment, quantizeVelocity.
  Stale tickSim comments corrected.
- Hardened Voxels accessors: sinkWeight/color/baseTemp/hcond/conductivity/ignite now bounds-guarded
  (kind/density already were) - a corrupt/legacy id degrades to a harmless default instead of
  throwing inside the tick loop.
- Audit verdict on the core (march, move stamp, stripe, headings, cooldowns, dispFlag): sound,
  kept as-is. Wake paths verified comprehensive (paint/swap/undo/mine unlock sleeping fields).
- Deployed 55CEAE2E...B1CC607.

### Latest batch: HOTFIX empty-plane skip removed (strided planes judged empty -> permanent floaters)
- The scale-batch plane skip assumed a Y-plane is a contiguous index block; idx = x+16*(y+16z)
  makes planes strided (one row per z). Occupied planes were skipped forever -> floating voxels,
  no exception (same silent class as COL16 bug). Skip removed entirely (comment left in code).
- Occupancy bitmap is now only used for the nonAir census (busy/idle), never for visitation -
  desync-tolerant by construction.
- Deployed 589C0951...B32B8. Existing worlds self-heal: saved cells intact, floaters fall once visited.

### Latest batch: REVERT to CDFD known-good state (user request after pile-up bounce)
- Reverted post-CDFD changes: centre-cache reads (draw loop computes centres again; hx hoist kept,
  identical math), delta sync disabled again (dormant), per-field pass budget removed, overload tau
  stretch removed, pressureStep anyPressure gate removed, tiered pixel caps + 16ms mesh restored,
  Motion smoothness default already 100 from stabilize round.
- Kept (behavior-identical): empty-plane skip (empty planes had no cells to visit), resync packet
  (inert while delta off), hx hoist.
- Build succeeded; deploy held (game running). NOTE: pile-up bounce at scale was never A/B-tested
  against CDFD itself - if it recurs on this build with many blobs, it is load-driven (MSPT/FPS),
  next step is spark profiling rather than more reverts.

### Latest batch: many-blobs scale fixes (empty-plane skip, delta sync re-enabled)
- User: fine for a few blobs, bounces with many placed (tick/client load compounding across fields).
- layer(): empty Y-planes return after 4 occupancy-word reads instead of 256 iterations x2 passes
  (behavior identical - empty planes had no cells to visit; arrivals handled next step as before).
- Delta sync re-enabled (fresh-client covered by ResyncPacket + 200-sync keyframe): cuts per-tick
  snapshot bytes and client unpack loops, the other compounding costs at scale.
- Deployed E363E557...375C711A7.

### Latest batch: STABILIZE - revert global budget deferral, disable delta sync, cap sampling off, smoothness default 100
- User: choppy + slight bounce after overload/perf rounds. Reverted the risky layer of recent changes:
  global cross-field budget deferral REMOVED (alternating-tick stepping = chop; per-field 6 ms pass
  budget kept); delta sync DISABLED (full keyframes again - known-good path; delta code dormant);
  pixel cap 7034 at all tiers (rebuild sampling never engages per-field, no subset flips);
  MOTION_SMOOTHNESS_DEFAULT back to 100 (200 made ramps sluggish under snap rendering);
  overload tau stretch clamped to 150 ms period.
- Kept (verified-safe wins): centre caching, layer pow2 walk (fixed), heat/pressureStep local paths,
  fall-steps table, dispFlag gating, headings, spread cooldown/rest, adjacent spread, pressure-solve
  removal, fluid-velocity separation, interp lock 10%.
- Deployed 19F4BF60...ED13D37.

### Latest batch: HOTFIX global budget starvation (deterministic field order froze late fields forever)
- User: everything floats/no move on 785A3429 build. Global 25 ms budget + fixed BE tick order meant
  the same late fields deferred EVERY tick (busy-keep-awake fix prevented sleep, not starvation).
- Fix: budget raised to 35 ms and deferral rotates by (posHash + gameTime) parity - overloaded fields
  step on alternating ticks instead of freezing permanently. Deployed 849A7BB9...554099B68.
- If a SINGLE isolated field also floats, budget is exonerated; next suspects are the fall-steps
  table / accel at smoothness 200 (both reviewed, look correct).

### Latest batch: HOTFIX delta-to-fresh-client (chunk-join path uses getUpdateTag) + budget starvation
- Verified from mapped 1.20.1 jar: ClientboundLevelChunkPacketData$BlockEntityInfo.create calls
  getUpdateTag() - so a joining/rejoining/dimension-changing client whose server BE had sentFull=true
  received a DELTA as its first data (empty/stale field until next keyframe). Breaks multiplayer joins,
  dimension travel, and chunk unload/reload on the client.
- Fix: client detects delta-without-full (clientReceivedFull flag in load) and sends new ResyncPacket
  (id 11, channel VERSION bumped to 8); server forceFullSync() marks all cells dirty + sentFull=false.
- Also: budget-deferred fields counted as idle and slept permanently after 20 starved ticks - deferred
  steps now set anyBusy (stay awake, resume next tick).
- Deployed 785A3429...93B205. No exceptions in logs (silent state bugs, same class as COL16 hotfix).

### Latest batch: overload glide, global tick budget, pressure gate, Motion smoothness default 200
- Renderer: when measured sync period >100 ms (server TPS dropping), decay tau stretches to
  period*0.22 so voxels keep gliding across the whole gap instead of snap-freeze-snap. Normal
  cadence keeps the locked 10% interp (tau unchanged at 50 ms period).
- Tick: global per-tick voxel budget (~25 ms shared across fields, reset each game tick on first
  field); fields past budget defer their step to next tick (never queued). Per-field 6 ms pass
  budget unchanged.
- pressureStep gated on anyPressure() scan (settled zero-pressure fields skip the 4096x6 diffusion;
  reaction pressure still diffuses when present).
- MOTION_SMOOTHNESS_DEFAULT 100 -> 200; presets set 200 at every tier.
- Deployed FC3343EB...1EBAE.

### Latest batch: TPS slider to 240 with honest speed semantics (no divisor split)
- TpsSlider MAX_TPS 20 -> 240 (delay 1 x up to 12 passes). Removed the fallSteps pass divisor:
  each pass now moves the full capped distance, so TPS genuinely scales motion speed
  (20 = one step/tick baseline, 40 = 2x, 240 = 12x). Chemistry still once per step.
  The 6 ms per-field pass budget caps top-end cost. Presets still ship TPS 20.
- Deployed 2B8CF6D5...EA9A77.

### Latest batch: centre caching + substep budget guard (vertex-streaming & tick-loop rounds)
- Renderer: per-voxel base centres computed once at rebuild (Cached.centers) instead of 3 divisions
  per voxel per frame; cell coords (vx/vy/vz) now computed only for dither/sheen/creature/trail
  paths; hx/hy/hz hoisted out of the draw loop.
- tickSim: per-field 6 ms pass budget (checked between passes, >=1 pass guaranteed); overruns drop
  remaining passes this tick instead of compounding (vanilla haveTime/write-off analogue).
- Reference verdicts applied: MC BufferBuilder already does transient allocation + orphaning (no raw
  GL needed); greedy meshing only valid for wall cubes (billboards never coplanar) - deferred;
  Folia/Carpet loop surgery unavailable in Forge; spark tickmonitor recommended for MSPT baselines.
- Deployed 0F186803...CCE023 (includes delta sync).

### Latest batch: delta sync (changed cells + version-gated arrays, forced keyframe every 200 syncs)
- GPU-round conclusion applied: minimize crossings, batch per tick. Server now tracks per-cell dirty
  flags (setCell/clearCells) + srcVersion; after the first full keyframe, getUpdateTag sends only
  changed cell indices/ids, tq2/press/rainbow only when colorVersion changed, src only when
  srcVersion changed, tint with explicit clear marker, vAt displacements as before.
- Full keyframe when >50% cells dirty or every 200 syncs (~10 s) as drift insurance. Client load()
  applies delta arrays independently (absent = keep), sync clock updates on delta packets too.
- Disk saves unchanged (saveAdditional always full). Build succeeded; deploy held (game running).

### Latest batch: HOTFIX layer column base index (perf round scrambled the sim, everything floated)
- COL16_BASE used (z<<4) instead of (z<<8): at = base+(y<<4) addressed wrong cells (still in-bounds,
  so no exception - log was clean). Fixed to x+(z<<8); exhaustively verified vs idxI (0 mismatches
  over all 4096 cells). Deployed CDFDBB6B...463C89.

### Latest batch: perf round (layer pow2 walk, heat local path, pressureStep local, fall table, decay scope)
- layer(): sn=16 fast path - bitmask plane index + precomputed column tables (was %plane,%sn,/sn per
  cell), stripe phase via increment counter instead of i%simStride per cell. Non-16 fields unchanged.
- heat(): ambient temp snapshotted into SimTuning (was PowderConfig.ambientTemp() per voxel);
  neighbour conduction uses a local fast path (direct c[]/t[] when in-field, no cross-field look()).
- pressureStep(): in-field neighbours read press[] directly instead of pressure()/get() lookups.
- Voxels.fallSteps: per-element table rebuilt in refreshFallSpeed (was per-voxel jitter hash + RNG).
- Renderer offset decay iterates visible+small cells only (was all 4096); folds clamped to ±4 cells
  so undrawn cells can't accumulate stale offsets.
- Reference pass (PT Air.cpp/elements, WebGL fluid, Bridson, SebLague SPH, FleX PBF, spatial hashing,
  boids, RTCD): confirms grid=free neighbour search, coarse-field + warm-started relaxation ≈ our
  pressureStep; coarse velocity advection deferred (bounce history with solver-driven gates);
  GPU/SPH/MAC non-transferable. Deployed DFC53D45...CE73 (BD901C28 perf batch preceded it same day).

### Latest batch: recordMotion coverage completed (energy, magnets, static settle, fish) + drift slide bug
- bounce() energy particles now record net displacement (incl. the reflect-exit path) - previously snapped.
- magnetNudge, settleStatic (via fall()'s mv*), and stranded-fish hops now recordMotion.
- drift() ceiling/floor slide swaps now update cx/cz (pre-existing bug: recorded motion landed on the
  pre-slide cell, folding offsets onto the wrong voxel).
- Remaining unrecorded: bird/ant/worm chain rebuilds (put-based, move rarely - snap acceptable).
- Build succeeded; deploy held while Minecraft was running.

### Latest batch: motion smoothness effects widened (slider verified wired, was too subtle)
- User: slider did nothing perceptible. Wiring verified intact (config -> Voxels snapshot -> sim);
  ranges were simply weak (accel x0.67 at 200%, cooldown 3->6, heading +0.3).
- Widened, still identity at 100%: accel rate x2^(1-s) (0.5x at 200%, 2x at 0%);
  spread cooldown round(3*s^2) (12 steps at 200%); heading retention slope 0.45 (0.98 cap);
  liquid own-kind velocity damp factor 0.5*s (0 at 0%, 1.0 keep-full at 200%).
- Deployed D5C00CC0...32347A7.

### Latest batch: interpolation locked at 10%, Smoothing slider replaced by Motion smoothness
- User found vibration returns above ~10% smoothing (glide renders sim churn faithfully) and asked
  for the value defaulted to 10, slider removed, and a new slider for voxel-animation smoothness.
- interpScale locked at 0.10 everywhere (ClientSimState default, ClientPrefs.applyPresetStatics);
  Smoothing slider deleted.
- New "Motion smoothness (%)" slider (0..200, default 100) -> PowderConfig.MOTION_SMOOTHNESS ->
  Voxels.motionSmoothness snapshot. Scales sim-side calm: fall accel rate x2/(1+s), spread cooldown
  steps round(3s), heading retention probs (base + (s-1)*0.3, clamped). All identical at 100%.
  Preset tiers set it 150/100/100.
- Deployed 00ED1095...C5C7CCD.

### Latest batch: deterministic surface rest in spread() (settled pools still vibrated at Smoothing 0)
- User A/B: vibration is liquids-only and persists at Smoothing 0 -> sim-side, not interpolation.
- Flat-pool analysis: final-scan destP gate and edge-scan drop requirement should already stop
  equal-pressure moves, but the older settled gate only rested RANDOMLY (40%/18%) when a surface
  voxel had room - the remaining 60% kept swapping into notches at step rate.
- Fix: deterministic rest - supported-below + unpressured + no sideways drop (empty side cell with
  empty below) => spread returns false. Pool edges/cliffs and pressured voxels still flow.
- Deployed CAB2F3C8...264D208E5.

### Latest batch: stable rebuild sampling (reservoir reshuffle caused crazy-fast flicker)
- User: bounce gone, slight ghost bounce + crazy-fast vibration (suspected a default).
- Cause: with mesh throttle at 0, rebuild() runs every snapshot; its reservoir sampler assigned
  slots by scan position, so any field denser than the pixel cap (3500 at tier 0 - i.e. most pools)
  got a wholesale reshuffled drawn subset EVERY snapshot = 20 Hz flicker/ghosting. Sparse fields
  (gases) under the cap were unaffected.
- Fix: threshold sampling by per-cell hash - a voxel's keep/drop depends on its own cell index, so
  membership is stable across rebuilds; only marginal cells flip when the count changes.
- Deployed 6BF9FF7F...F8201.

### Latest batch: spread cooldown (parallel-update surface waves in settled pools)
- After solve removal pools were less bouncy but still vibraty: every surface voxel reacts to the
  same notches in the same step; filling one opens another, so waves chase forever.
- Per-voxel spread cooldown packed into the heading byte's high nibble (heading dir+1 low 3 bits;
  swaps already exchange the byte): successful spread sets cooldown 3 at the destination, spread()
  ticks it down and rests while >0. Falling liquids unaffected (no spread while airborne).
- Deployed 9AB14E91...606BAE772F.

### Latest batch: liquidPressureSolve dropped (settled dense liquids bounced at solve cadence)
- Pattern: gases + falling liquids smooth; settled water/lava/dense liquids bounce, worse with
  sink weight. Residual consumer analysis: after the velocity-hint removal the solve's only effect
  was writing press[], which gates spread - and its Gauss-Seidel pressure oscillates (gravity
  seeding scales with sinkWeight/8), flipping spread gates every other step (10 Hz bounce).
- Removed the call in VoxelSim.step(). press[] is still diffused by pressureStep() (reaction/
  explosion pressure), which is what spread gates and pressure tint actually need.
  liquidPressureSolve/fluid* arrays are now dead code kept for possible revival.
- Deployed C7191024...DF1B18.

### Latest batch: sideways spread strictly downhill (settled pool churn/bounce-in-place)
- Falling liquids were fine after adjacent-spread; settled pools still churned. Final-scan gate
  replaced: sideways spread now requires a drop below the destination OR destination pressure
  lower than own by >1 (was: pressured/volume exemptions allowed equal-pressure sideways swaps
  every step, chasing surface notches forever).
- Deployed B4ABC550...2C60.

### Latest batch: spread moves one adjacent cell (no more multi-cell leaps, snapped or glided)
- User: recording spread leaps made bounce worse; spread path itself identified as culprit.
- Reverted spread recordMotion->clearMotion first (in 4724AE8D), then fixed the mechanism: edge-scan
  now swaps ONE cell toward the rim, final scan swaps ONE adjacent cell in the qualifying direction,
  push-through-lighter-liquid only when adjacent - all recorded (1-cell glides, like gas drift).
  Scans still decide direction (drop/pressure/rim); speed comes from repeated spread calls per step.
- Also dropped liquid scale effects in the renderer (src-shrink + surface 1.10x bump): size pulsed
  at snapshot rate as src incremented on swaps and the surface flag flipped.
- Liquid velocity damp x0.5 on own-kind block retained. Deployed A72D9C58...8A3116.

### Latest batch: liquids glide like gases (spread records motion again, velocity damp on support)
- Gases went smooth with dispFlag gating; liquids still vibrated because spread swaps had their
  displacement cleared (snapped teleports at step rate). The original spread-tearing was the swap-
  stamp garbage, now gated - so spread sites recordMotion again (push-through, edge-scan leap,
  final scan).
- Liquid fall velocity now damps x0.5 per pass when blocked by own kind (was kept at terminal,
  so supported surface voxels plunged multi-cell the moment support moved). Static landing still
  zeroes. Deployed 5A18D9D0...122986.

### Latest batch: dispFlag gating - only recordMotion displacements fold into render offsets
- User experiment: vibration vanished at Smoothing 0 -> interpolation fold, not sim churn.
- Root cause: `swap()` stamps vx/vy/vz = ±1 step on BOTH cells it touches, and the sync sparse list
  included every cell with |v|>=1. Most cells' synced vectors were arbitrary last-touch stamps (path
  cells, displaced partners, vacated cells), not the final occupant's net displacement. Folding those
  into persistent offsets injected ±1-cell garbage each snapshot = smooth vibration everywhere.
- Fix: new `dispFlag` per voxel - set only by recordMotion, cleared by swap/swapLocal/clearMotion/
  put/morph. Sync sparse list now includes flagged cells only; client fold iterates the vAt list only.
- Deploy note: process checks now filter java command lines for minecraft/prism/forge (the Gradle
  daemon JVM caused false "game running" holds). Deployed 65C111C3...2F86F (includes heading batch).

### Latest batch: heading persistence (sim-level oscillation is rendered faithfully smooth)
- Round-2 build (E6171F49) deployed as fallback first; user still saw smooth vibration everywhere.
- Added per-voxel `heading` (byte, dir+1; exchanged in swaps, zeroed on put/morph):
  - `drift()` gases keep last step's direction 75% (initial) / 70% (mid-drift re-roll) instead of
    re-rolling headings every step - the random-walk-in-place source for smoke/gas jiggle.
  - `fall()` diagonals prefer the last diagonal direction 80% - grains on slopes alternated
    left/right diagonals each step.
  - `spread()` scan rotation prefers last spread direction 80%; edge-scan stores its rim direction.
- Build succeeded; deploy held while Minecraft was running.

### Latest batch: bounce hunt round 2 - lagY fold dropped, mesh throttle and LOD off at all tiers
- User report: still bouncy everywhere, including smoke (gases never touch the pressure solve), so the
  solver-velocity separation (previous batch, still undeployed at report time) was not the whole story.
- **lagY fold removed:** the offset fold's lagY fallback matched every dense-body cell to a same-id
  neighbour above, folding +1 into offsets EVERY snapshot (decay pulls it back = per-tick sawtooth).
  Offsets now fold recorded displacement vectors only; computeLag deleted entirely (lagY array kept as
  the sizing source for offX/offY/offZ).
- **Mesh throttle = 0 at all tiers** (was 16/16/0): throttled rebuilds drew fresh offsets on stale
  cell lists for up to the throttle window each snapshot.
- **Per-frame LOD thinning disabled at all tiers:** frameKeep crosses the 60k quad budget as the
  camera moves fields in/out of frustum, swapping the drawn subset = shimmering. Rebuild pixel cap
  remains the only thinning.
- If still bouncy after this: suspect sim-level stochastic oscillation (random diagonal/drift
  tie-breaking each step, faithfully smoothed by the damping) - fix would be heading persistence.
- Build succeeded; deploy held while Minecraft was running.

### Latest batch: fluid solver velocities separated from displacement log (smooth liquid vibration)
- Symptom: every liquid voxel vibrated smoothly; steam (no pressure solve) was perfect.
- Cause: `liquidPressureSolve` wrote its Gauss-Seidel velocities into vx/vy/vz - the same arrays the
  client folds into render offsets each snapshot. Solver velocities aren't displacements and flip sign
  as the projection iterates, so resting liquid got phantom offset shifts every step, smoothed into
  oscillation by the exponential damping.
- Fix: solver now uses dedicated Eulerian arrays fluidVx/fluidVy/fluidVz (per VoxelSim, lazy like
  fluidP; getLiquidVel reads the neighbour field's arrays). vx/vy/vz are once again pure recorded
  displacement. Build succeeded; deploy held while Minecraft was running.

### Latest batch: TPS slider capped at 20 (one step per Minecraft tick)
- TpsSlider MAX_TPS 120 -> 20. Voxel "TPS" above 20 was substeps (passes>1 at delay 1) inside a single
  50 ms game tick - legal, but confusingly named after Minecraft's own 20 TPS ceiling and it outran the
  tick cadence interpolation is tuned for. All quality tiers now use 20 (delay 1, 1 pass). Raise
  MAX_TPS in SettingsScreen to re-enable substeps.
- Note: the preset-drives-sliders + exp-damping batches below were built earlier but only deployed now
  (7B78B983...4BA8349) - the user had been testing the first preset build (363D3555), which did not move
  the other sliders at all.

### Latest batch: exponential-damping interpolation (bounciness scaled with Smoothing slider)
- Root cause of "bouncier at higher smoothing": the old model drew voxel at snapshot - disp*frac*scale;
  at every snapshot boundary frac resets to 1, so position jumped BACKWARD by (scale-1)*disp, then
  glided forward - a sawtooth whose amplitude grows with the slider.
- Replaced with persistent per-voxel render offsets (offX/offY/offZ in VoxelBlockEntity, client-side):
  on snapshot load each mover's offset shifts by -displacement (recorded vector preferred, lagY
  fallback) so absolute drawn position is continuous; each frame offsets decay exponentially toward
  zero with tau = 0.3 * measuredPeriod * smoothing. Smoothing now means "how long the glide lasts",
  never overshoot. Paused freezes decay but keeps offsets applied.
- Tooltip updated. Build succeeded; deploy (with the preset batch) held while Minecraft was running.

### Latest batch: preset drives all sliders, Quality on top, rewind buttons removed, bounce fix
- **Bouncy voxels fixed:** tier-0 mesh throttle 50 ms drew stale meshes with fresh displacement
  vectors (spring-back look), compounded by the 150% smoothing set in prefs (overshoot past the
  previous snapshot, up to 1.5x a 10-cell fall). Tier-0/1 mesh throttle is now 16 ms; tier smoothing
  values are 100/125/150.
- **Quality preset moved to the top row** of Simulation settings and now drives the other sliders:
  tier 0 = voxel 150%, smoothing 100%, TPS 20, fall cap 10, emission 20%, liquid flow 1;
  tier 1 = 165% / 125% / 30 TPS / 10 / 20% / 1; tier 2 = 180% / 150% / 30 TPS / 10 / 20% / 1
  (SettingsScreen.applyPresetToSliders via stored slider refs; ClientPrefs.applyPresetStatics at
  launch so the tier owns the values over stale prefs entries).
- **Per-row rewind (↺) buttons removed everywhere** - the preset is the single source of defaults now.
- Build succeeded; deploy held while Minecraft was running.

### Latest batch: quality preset for weaker PCs (default tier 0)
- Slider-only tuning could not reach the expensive internals (now locked), so one "Quality preset"
  slider (0 weaker PC / 1 balanced / 2 full smooth) drives them together via PowderConfig.QUALITY_PRESET:
  pixel cap 3500/5500/7034, mesh throttle 50/16/0 ms, per-frame LOD thinning on/on/off, client lagY
  matching off/off/on (recorded displacement vectors cover falls/pushes below the top tier). Persisted
  in client prefs as qualityPreset; default 0.
- Smoothing (%) stays user-controlled and free (interpolation costs no sim/render work).
- Instance prefs set for the weak-PC profile: qualityPreset=0, voxelSizePercent=150, tps=20,
  fallStepCap=10, smoothingPercent=150. Deployed 363D3555...36027B.

### Latest batch: liquid anti-jitter (water/lava vibration at normal TPS)
- **Removed the CFD velocity-hint swap in `spread()`:** it followed pressure-solve velocities stored in
  the shared vx/vy/vz arrays, which the solver rewrites every other step; the hint flipped sign and
  surface voxels ping-ponged sideways at step rate.
- **Sideways spread now requires a downhill reason:** unpressured liquid (volumeBoost < 6) only spreads
  sideways when the scan found an actual drop, replacing the random "creep" roll that let resting
  surface voxels swap in random directions every step (invisible at 2 TPS, violent at 20). Pressured /
  fully-surrounded liquid still levels freely; the edge-scan-to-drop branch is unchanged.
- Steam unaffected (gas drift has persistent headings, no spread/solve paths) - matches the report that
  steam looks perfect. Residual suspect if vibration persists: liquidPressureSolve still writes its
  velocities into vx/vy/vz (the displacement log); next cut would be separate fluid-velocity storage.
- Built and deployed (50624761...8221780ED) once the game closed.

### Latest batch: smoothness cuts - dropped spread-leap glide, per-frame LOD sampling, mesh throttle
- Placement of the previous batch (cohesion/TPS20/UI) deployed first as fallback (F8EA7C6B...), then:
- **Spread leaps no longer glide:** liquid spread swaps (multi-cell levelling jumps) now clear the
  recorded displacement at the destination (`clearMotion`) instead of recording it - the voxel snaps to
  its levelled cell rather than gliding back through the body it leapt through. Falls and 1-cell wind
  pushes still glide. Suspect #1 for blob tearing/holes.
- **Per-frame LOD subset sampling dropped:** the renderer now draws everything cached every frame
  (step forced to 1). The budget-driven subset swaps made voxels pop in/out as load fluctuated; the
  rebuild-time pixel cap (7034/block) is the only thinning left.
- **Mesh refresh throttle dropped to 0:** stale meshes (up to 50 ms) were drawn with fresh displacement
  vectors mismatched against old positions. Rebuild/recolor now happens on the first frame after a
  snapshot change (RENDER_REFRESH_MS_DEFAULT 50 -> 0; locked snapshot reads the constant).
- **Creatures interpolate now:** bird/fish/worm/ant models receive the same interpolation offset as
  loose voxels via CREATURE_OFF consumed in birdQuad (their funnel), instead of snapping cell-to-cell.
- Source backup: %TEMP%\pc-src-backup-smoothcuts-20261215-192856. Deployed EE6C6158...0C915C.

### Latest batch: cohesion + glide-period fixes, TPS 20 default, settings row repair
- **UI repair:** the slider-deletion batch ate the `y += ROW_GAP` before the pause button, overlapping
  Liquid flow and "Simulation: RUNNING" on one row. Restored.
- **Blob tearing fixed:** fall velocity now resets only on landing on STATIC ground (or world edge).
  Blocked-by-own-kind voxels keep their velocity, so a placed water blob falls as one body instead of
  the bottom layer accelerating away and leaving strata/holes.
- **Glide period measured, not computed:** sub-tick syncs arrive in one burst per step, so the old
  step/syncs period (33 ms of a 100 ms step) made motion glide-then-freeze (the "snap"). The client now
  measures the actual inter-burst interval (`syncPeriodMs` EMA in VoxelBlockEntity.load, gaps <5 ms
  ignored as intra-burst) and glides over the full step.
- **TPS default is now 20** (PARTICLE_DELAY_DEFAULT 1, SIM_PASSES_DEFAULT 1) - reported best-looking.
  Existing prefs files still carry their saved tps and override this; the deployed instance prefs were
  set to 20 at deploy time.
- Build succeeded; deploy held while Minecraft was running.

### Latest batch: smoothstep easing on snapshot interpolation
- Glide progress is now eased (smoothstep) before applying displacement: voxels accelerate away from
  the previous snapshot and settle into the new one with zero velocity at both ends, instead of the
  constant-speed glide that popped at each edge. interpScale still multiplies after easing.
- Creature-model interpolation (bird/fish/worm/ant snapping cell-to-cell) identified but NOT done -
  deferred per user choice (easing only this round).
- Minecraft-source review (tick/partialTick, .mcmeta stepped-vs-interpolate, JSON models, Blockbench
  easing, Fabric/NeoForge patterns, Sodium coalescing) confirms the current architecture; texture-atlas
  and model-file techniques do not transfer to the procedural vertex-colour renderer.
- Deployed jar SHA-256 996E7B64...3615022.

### Latest batch: settings slimmed - 15 sliders locked at defaults and hidden
- Settings screen now shows only 6 numeric sliders: Voxel size (180%), Smoothing (175%), Fall cap (10),
  Voxel TPS (30), Emission rate (20%), Liquid flow (1). Removed rows: Fall speed passes, Speed scale,
  Stream speed, Spray cadence, Sim stride, Mesh refresh, Max pixels, Quads, Secondary pixels,
  Air interval, Pressure interval, Reaction budget, Chemistry passes, Sync interval, Syncs per tick.
- Locking is enforced in the tuning snapshots (VoxelBlockEntity.refreshTuning, VoxelSim.refreshTuning,
  Voxels.refreshFallSpeed, VoxelRenderer.refreshTuning + interpolation period, PowderWandItem cadence/
  stream-fill), which now read the *_DEFAULT constants directly - stale values in old config/prefs
  files cannot revive the removed knobs. The TOML entries still exist for hand-editing by power users,
  but the game ignores them for locked keys.
- Kept defaults verified coherent: fall cap 10 split over 3 TPS passes (delay 2), chemistry 1 pass,
  syncs 64/tick, stride 3, air/pressure intervals 2/2, reaction budget 100, caps 7034 px / 60000 quads,
  secondary 0%. Fixed the TPS slider's stale "(default)" marker (was hardcoded 10, now computed: 30).
  Mesh refresh: was effectively clamped to 16 ms in VoxelRenderer.Tuning while the written default
  said 240 (the clamp silently won). Raised deliberately to 50 ms (one rebuild per server tick max):
  clamp and RENDER_REFRESH_MS_DEFAULT now both say 50.
- Build succeeded; deploy held because Minecraft was running at build time.

### Latest batch: Tier 1 motion pass (velocity accumulation, 3D interpolation, local fast path)
- **Falling now accelerates.** New per-voxel `fallVel` (saved as `fvel`, 1/16 cell/pass steps; server-only,
  travels through swaps like temperature). Each pass velocity is updated BEFORE moving
  (semi-implicit Euler): `v += (terminal - v) * rate` (powder 0.45, liquid 0.30), terminal still from
  `Voxels.fallSteps`. Sub-1 velocities accumulate deterministically across passes; landing resets to 0.
  Freshly sprayed matter starts at rest and accelerates instead of teleporting to full speed.
- **Interpolation is 3D now.** `recordMotion` also fires for liquid spread swaps and wind push, and the
  renderer offsets by the exact recorded (vx,vy,vz) when present (lagY column match remains the fallback).
- **Interpolation clock fixed.** Alpha now uses wall-clock receipt time (`lastSyncNano`) over the real
  sync period (step interval / syncs actually flushed), so sub-tick syncs no longer all stamp one tick.
- **Local fast path:** `catchUpFall` uses `swapLocal` inside the field instead of cross-field ensure/wake.
- Source backup: `%TEMP%\pc-src-backup-tier1-20261215-190917`. Deployed jar SHA-256 70FDBB8F...400B28D.
  In-game feel (acceleration ramp, diagonal smoothness, water) still to verify.

### Latest batch: top-lit voxel gradient
- Every voxel billboard now shades its upper edge ~18% brighter and its lower edge ~20% darker, so a flat square reads as a tiny lit volume. Same quad count, no extra geometry.

### Latest batch: smoothest defaults
- Defaults are now the smoothest configuration: Fall cap 1, TPS 120 (delay 1, 6 passes), 8 syncs per
  tick, 175% smoothing, 180% voxel size. Existing prefs/config files keep their saved values until
  the rewind buttons (or a fresh prefs file) restore them.

### Latest batch: one-cell TPS scaling
- With Fall cap at 1, TPS now multiplies speed again (each pass is exactly one cell, the TPT/Noita model of many unit steps per second). Above a one-cell cap the distance is still split across passes so higher TPS smooths instead of tearing.

### Latest batch: textured Atomizer cells, cheaper UI draw
- Atomizer cells draw the element's own item/block texture as a batched blit again (the flat
  swatches were a regression). Per-cell 3D item renders were the likely FPS cost: each one
  alternated render types with the label text and forced buffer flushes.
- Defaults follow the live session: fall cap 5, syncs per tick range 1..64.

### Latest batch: defaults from the live session, cheaper Atomizer
- Every slider/config default now matches the values in the running instance (fall cap 20, TPS 30,
  voxel size 180%, smoothing 175%, 2 syncs/tick, air 3, pressure 5, reaction budget 60, mesh
  refresh 60 ms, 7034 pixels, 60000 quads, 0% secondary, emission 20%, brush speed 32878).
- Atomizer FPS: element labels are only drawn for the hovered/selected cell (the ~100 text draws
  per frame were the cost), and item stacks plus tab labels are cached instead of rebuilt every
  frame.
- "Syncs per tick" range raised to 1..8.

### Latest batch: smoothing slider
- **Smoothing (%)** slider (0..200, default 100) scales the sub-tick interpolation lag: 0 snaps to
  the snapshot, 100 matches one sync interval, 200 lags twice as far (smoother, at the cost of
  visible latency). Persisted in the client prefs.

### Latest batch: stable LOD step
- The per-frame LOD factor is quantised to a power of two. The raw budget ratio changes every frame, so the drawn voxel subset used to swap constantly, which read as voxels wobbling or crawling in place.

### Latest batch: eggshell fix, sub-tick syncs, temporal colour
- **Eggshell (cage) mode fixed:** the continuous-spray gate skipped cage/bit shapes on every
  non-3rd tick, so they never placed. They stay on the 3-tick cadence now, and bit patches use
  the full exact count again.
- **Syncs per tick** slider (1..4, default 1, `simulation.syncsPerTick`): flushes voxel updates
  mid-tick so the client can draw intermediate states; the last pass still uses the normal sync.
- **Temporal colour:** palette changes ease toward the new shade (`blendRgb`) in both the cached
  recolour and the animated per-frame path instead of snapping. The leftover 1.16 surface
  highlight in the recolour path is gone too.

### Latest batch: exact per-voxel snapshot interpolation
- Every applied snapshot fills `lagY` by matching each incoming voxel to the nearest same-id voxel of the previous snapshot (preferring above), and the renderer draws it that far behind, gliding it in over the sync interval (`lastSyncTime` + partial tick). This is the vanilla particle prev/current model: exact per-voxel positions, so no velocity guess and no torn bands. Big fields (the 48 well) skip it.

### Latest batch: warm-field reuse instead of reallocation
- An empty dust field that sits directly below a field with live voxels is no longer deleted:
  its grace timer resets, so the next falling stream or blast reuses the existing ~150 KB of
  arrays instead of allocating a fresh field at the same spot. It still deletes once the field
  above empties, so at most one warm empty field exists per occupied field.
- Full block-entity instance pooling was deliberately not done: the per-voxel arrays are shared
  by reference with the renderer cache, undo snapshots and tooltip readers, so recycling them
  could hand a live reader another field's data.

### Latest batch: uniform per-field interpolation
- Each rendered frame averages the displacement of a field's moving voxels and shifts the whole
  field back by `lag = passes/delay * (1 - partialTick)`, gliding into the snapshot instead of
  snapping. It is one shift per field (no per-voxel differences, so no torn bands), applies only
  when at least a third of the sampled voxels are moving, clamps to 8 cells, and is off while
  paused.

### Latest batch: labelled tabs, bigger icons, full pause, GRAV motion record
- Atomizer tabs are text-labelled buttons with variable widths that wrap; element icons are
  larger (36 px cell, 2.1x item scale) and the panel is taller.
- Pause now also freezes the player-shove of loose voxels, `VoxelShotEntity` projectiles and the
  cosmetic plus particles, so walking into a paused field no longer moves it.
- GRAV records a pulled voxel's whole displacement (`recordMotion`) instead of leaving only the
  last single-cell swap, so the sub-tick interpolation can smooth gravity-hauled matter too.

### Latest batch: safe sub-tick interpolation
- Airborne voxels are drawn behind their snapshot along their last displacement and glide into
  place over the tick (`lag = passes/delay * (1 - partialTick)`), clamped to 8 cells. Resting
  voxels (something directly below) are never shifted, and interpolation is disabled while the
  simulation is paused - the per-voxel shift on a frozen field was what tore the orb into bands
  before. Render-only; it does not fill real material gaps.
- Firework/explosion specks look smoother because they are `powdercraft:plus` particles handled
  by the vanilla particle engine (per-frame interpolation, tiny quads, no voxel draw path).

### Latest batch: tabbed Atomizer grid
- The picker is now one category at a time in a wrapped grid that fills the panel width, with a
  tab strip along the bottom (one button per category, showing its first element icon in the
  category colour) plus an eraser tab. The horizontal scrollbar and the side-by-side columns are
  gone; only a vertical bar remains, and only for categories that overflow. Search results open
  as their own view, and clicking a tab clears the search.

### Latest batch: uniform liquid shade
- Removed the depth-based liquid darkening. A pool under a mound was darker the deeper it sat, so moving voxels looked like a different shade than the settled body. Liquids now draw one flat colour with a faint 8% meniscus on the top sheet only.

### Latest batch: 165% voxels, calmer water
- Voxel size default is now 165%.
- **Block-border "surface" lines removed:** the liquid surface test read the cell above as
  air when it left the field, so every 16-voxel border inside one pool drew as a bright
  surface line (with the 10% size bump). It now asks the block above.
- **Water no longer looks like soup:** liquids get a quarter of the per-voxel tone noise, and
  the per-channel sine hue swings were replaced by one gentle brightness wave (much calmer for
  water, boyle, salt/distilled/bubble/heavy water).

### Latest batch: shared move stamp, voxel size slider
- Cross-block "already moved" marks now use a stamp shared by every field (game tick + pass
  index) instead of a per-field boolean that was wiped each pass, removing the seams a falling orb
  got at 16-voxel borders.
- New **Voxel size (%)** slider (100..200, default 120): scales each drawn voxel inside its cell,
  closing the gaps between neighbouring pixels. Persisted in the client prefs.

### Latest batch: render gap sources
- **Interior culling is stricter:** liquids/gases are culled only when all 26 neighbours are the
  same element (was 6 faces). Billboards are smaller than their cells, so face-surrounded edge
  voxels stayed visible through corner gaps at grazing angles and read as dotted rows.
- **Dissolve dither is hash noise** instead of a 4x4 Bayer matrix, which at distance read as
  regular horizontal lines (only used when "Dithered dissolve" is on).

### Latest batch: scrambled LOD sampling
- The per-frame pixel thinning walked the cached voxel list with an even stride, which selected
  voxels in regular x/y rows - at grazing angles those drew as long dotted lines near the horizon.
  Samples now come from a multiplicative permutation (golden-ratio multiplier coprime with the
  list length), so the kept subset is pseudo-random at the same per-frame cost.

### Latest batch: extra motion passes are movement-only
- Raising Stream speed / Fall speed used to re-run the whole rule set per pass, so reactions,
  heat, liquid spreading and anchor decay all ran several times per tick - that is what eroded a
  cohesive ball into pancakes as speed rose. Extra passes now run `VoxelSim.stepMotion`: every
  voxel takes its ballistic move (fall/drift), but chemistry, flow, wind, magnets and anchor
  decay run only in the TPS passes.
- The first `simPasses` passes stay full passes, so TPS still controls the overall simulation rate.

### Latest batch: stream speed (speed with a filled stream)
- **Stream speed** slider (1..8, `simulation.streamSpeed`): multiplies motion passes *and* extends
  the wand's spray along the element's motion direction by exactly the distance the previous clump
  fell (capped at 64 cells), so raising the speed no longer breaks the stream into pancakes.
- **TPS is smoothness-only again:** the per-pass fall budget is divided by the TPS pass count, so
  raising TPS adds smaller steps instead of more distance.
- **Liquid flow** slider (0..5, default 1) caps the extra levelling passes that flattened falling
  water, and `liquidColumnFalling` now treats gas pockets as open space and scans deeper.

### Latest batch: two motion sliders again
- **Fall speed (passes)** 1..8 (`simulation.motionPasses`): multiplies the simulation passes, so
  matter covers more distance per tick while each pass still moves at most the fall cap.
- **Fall cap (cells)** 1..64 (`simulation.fallStepCap`): the per-pass distance ceiling that keeps
  falling clusters round and connected.
- Both are in Simulation settings, persist in the client prefs, and have rewind buttons.

### Latest batch: one plain fall-speed slider
- The fall-speed and fall-cap sliders are merged into **"Fall speed (cells)"**, 1..64, default 16:
  a plain per-step distance that directly bounds loose voxel motion. The old logarithmic
  5..1e12 multiplier is gone (its useful range was a sliver of the bar and it saturated against
  the cap), and gas/liquid flow scales from the same value (`fallStepCap / 16`).
- TPS remains the smoothness knob: it splits the same motion into more, smaller passes.

### Latest batch: fall-speed slider hang
- **Config write storm:** dragging the fall-speed slider rewrote the TOML and woke Forge's config
  watcher on every pixel. Writes are now throttled to one per 200 ms with the final value flushed
  on release (the label still tracks live).
- **Unbounded full-block fall:** `ParticleBlock.fallSteps` scaled its step count with the slider
  (millions of block moves per tick). It is bounded by the same `fallStepCap` as loose voxels.

### Latest batch: 20% emission default, fall cap slider
- `brushEmission` default is now 0.2 (20%).
- **New "Fall cap (cells)" slider** (1..64, default 16), persisted in the client prefs: the maximum
  cells one loose voxel may cross in a pass, read through `Voxels.looseStepCap()`. Lower keeps a
  plume tighter, higher lets it skip ahead.
- The experimental ghost copies along the fall path were removed: they cluttered piles and did not
  close the gaps.

### Latest batch: emission rate slider
- Continuous wand spray now emits at `brushEmission` (default 1.0 = a full globe every tick,
  three times the previous one-third rate). New "Emission rate (%)" slider (5..100) in Simulation
  settings, persisted in the client prefs and reset by its rewind button.

### Latest batch: render interpolation + global step clock
- **#8 render interpolation:** each voxel is drawn slightly behind its synced snapshot along its
  last displacement, scaled by the passes left in the tick and `1 - partialTick`. The next
  snapshot lands where the previous frame ended, so per-tick jumps no longer snap.
- **#7 global step clock:** every dust field now steps on `level.getGameTime() % delay` instead of
  its own `age`. Fields created at different times used to simulate up to a tick apart, which
  sheared a falling stream at every block border.

### Latest batch: continuous wand emission, unified anchor hold
- **Wand spray is continuous.** The plain globe spray now runs every tick at one third of the
  density (same material per second) instead of a full globe every 3 ticks, so successive
  emissions overlap instead of forming fall-sized gaps. Precision modes (bits, walls, cage,
  exact counts) and erasing/energy keep their original cadence.
- **Anchor hold matches between paths.** The unscheduled catch-up move used to hold any voxel
  with `anchor > 0` while the stripe released at `<= 8` (and only the stripe decayed anchors), so
  a fresh globe could erode unevenly. Both now use the same threshold rule.

### Latest batch: TPS smooths instead of speeding up
- **Why turning TPS up made the salt pancakes worse:** the TPS slider raises
  `simulationPassesPerStep`, and every pass moved a voxel the whole per-step distance. The wand
  emits every 3 game ticks, so at high TPS each emission was separated by many passes worth of
  fall (at max TPS roughly 18 blocks), while at 10 TPS it was about 1.5 blocks.
- **Fix:** the motion budget is now split across passes (`Voxels.motionPasses`): the per-pass
  ceiling and the fractional step count are both divided by the pass count. Total fall distance
  per game tick is unchanged, and more passes become more, smaller sub-steps - TPS is now a
  smoothness knob. The fall-speed slider still sets the actual speed.

### Latest batch: stone grey, calcium shimmer, exaggerated periodic colours
- **Stone is a neutral grey** (`0x8C8C8C`, was warm `0x85807A`).
- **Calcium's opal shimmer is gone.** It came from the velocity hue tint, which only became
  visible after the velocity sync fix: any fast voxel blended toward a time-cycling rainbow, and a
  pale element like calcium showed it most. The tint now applies only to energy particles.
- **All 118 periodic elements recoloured** with exaggerated real-world colours (cobalt deep blue,
  chromium emerald, manganese pink, copper orange, bromine red-brown, iodine purple, neon orange-red,
  caesium gold, erbium rose, ...). Kept the already-good ones (gold, carbon, boron, silicon, iron,
  tungsten, osmium, uranium, plutonium, bismuth). Item/block icon PNGs were not regenerated - this
  changes the voxel colours.
- Containment glass textures updated from the artist's new block/item PNGs.

### Latest batch: slider tooltips, airborne water keeps its shape
- **Every slider explains itself on hover.** A short layman tooltip is drawn under the cursor
  (fall speed, TPS, stride, mesh refresh, pixel/quad caps, secondary pixels, air/pressure
  intervals, reaction budget).
- **Water no longer pancakes in mid-air.** A liquid only spreads sideways when its column is
  supported; `liquidColumnFalling` scans down through its own liquid and skips the spread while
  there is still open space below, so a thrown ball falls as a ball instead of flattening into a
  ragged half sphere.

### Latest batch: full motion cohesion, bounded fall, slider defaults
- **Gases are cohesive too.** `catchUpMove` now gives unscheduled gas voxels their drift (and keeps
  energy/graviton/tron/bird on their own paths), so every kind keeps moving as one body instead of
  only the scheduled stripe.
- **Fall distance is bounded.** `Voxels.looseStepCap()` caps one loose voxel at 16 cells per step
  at the default speed (one block), growing by one block per 10x of the slider. This is what
  actually removes the detached strata; the old per-visit distance was hundreds of cells. TPS is
  now the practical speed knob.
- **Stride no longer shortens movement.** With every voxel moving every step, the previous
  divide-by-stride budget was removed; the stride now only thins the chemistry/flow stripe.
- **Slider defaults have one source of truth.** `PowderConfig` default constants feed both the
  config spec and the rewind buttons, so the air interval row now resets to 10 (it still said 2)
  and cannot drift again; the TPS reset derives from the delay/passes defaults.

### Latest batch: quieter defaults
- **Air grid interval default is now 10** (`simulation.airStepInterval`), down from 2: wind and
  convection stay usable at a tenth of the solve cost. Existing config/prefs files keep their saved
  value until the row's rewind button (or a fresh config) restores the default.
- **Motion streaks are opt-in.** The renderer now draws the tapering trail only when the Simulation
  settings "Motion trails" toggle is on; ordinary fast-falling voxels no longer get vertical smears.
  The sparse velocity sync from the previous batch stays, so the toggle still has data to draw.

### Latest batch: scan fixes (sim correctness, sync, perf)
- **Motion velocity is synced again.** `vx/vy/vz` were loaded but never written, so the client's
  motion streaks never triggered. The update tag now carries a sparse `vAt`/`vVec` list of fast
  movers only, and the load path decodes cells instead of dividing by 127.
- **Dust origin survives reloads.** `DustBlockEntity.load` now calls `loadAdditional`, so the saved
  `Origin` is actually read and far-flowed fields are culled after a reload too.
- **Temperature range widened.** New saves/syncs use `tq2` (16 C steps, -50..4030 C) so lava,
  plasma and molten tungsten no longer clamp to 1990 C on reload; legacy `tq` still loads.
- **GRAV census is cheap.** `DustBlockEntity.serverTick` uses the occupancy popcount and rescans
  GRAVITY cells only when the field changed or every 4 ticks.
- **Shape caches hold owners weakly.** `DustBlock.CachedShape` no longer keeps discarded fields
  (up to ~75 MB) reachable through the block singleton.
- **Smaller fixes:** drop positions use `voxelCenter` instead of voxel indices as block offsets;
  the well bottle no longer masks 16-bit ids with `& 0xFF`; cross-field swaps carry `wet`/`charge`;
  the GRAV one-step hold really lasts one following step; gel selection keeps priority and
  distance separately; `blockSyncIntervalTicks` is no longer silently capped at 2; the configured
  render-pixel cap is a cap again (`Math.min`, not `Math.max`).
- **Left for a dedicated pass:** 48-cubed well coordinate handling (it only simulates its 0..15
  corner), mixed-size cross-field array indexing, asynchronous large brushes, GRAV field sweep
  sharing, hot-loop config snapshots and `phase()` metadata reset.

### Latest batch: coherent falling + gas drift speed
- **Falling plumes sheared into horizontal sheets.** The stripe walk gave the full rule set to only
  1/stride of the field per step, but a processed voxel falls its whole multi-cell distance while the
  voxels above and below stay frozen, so a plume detached into thin strata with empty space between
  them (the 16-cell motion streak could not bridge jumps of hundreds of cells).
- **Fix:** `VoxelSim.layer` now visits every cell each step. The scheduled stripe still runs the full
  rule set; every other loose powder/liquid voxel gets its straight-down move (`catchUpFall`), so a
  column moves together. Diagonal slides, spreading, wind and reactions remain striped.
- The per-visit move budget is divided by the stride (`stepBudget`) so average fall speed is unchanged,
  and the hashed plane start is now shared by every Y plane (`layerStart`) so a column is either fully
  scheduled or not at all.
- **Gas drift was 320 moves per pass.** `Voxels.flowSteps` multiplied by the raw slider value
  (800000), though it is documented as "1 at the default, up to 3 at the top". It now normalizes to the
  shipped default (160x): base steps at default, up to 3x at the top, 1 near the bottom, 0 when frozen.
  Gas drift does 2-4 one-cell moves per pass instead of 320, and liquid spreading 1 pass instead of 160.
- Deployed; in-game behaviour still to be verified (salt plume, steam rise, water levelling).

### Latest batch: per-setting rewind buttons
- Every row in Simulation settings now has a small rewind button that restores the shipped
  default: visual toggles return to off, gravity/air return to on, and each slider resets to
  its default (fall speed 160x, TPS 10, stride 6, mesh refresh 120 ms, pixels 10007, quads
  101574, secondary 2%, air 2, pressure 4, reaction budget 96).

### Previous batch: 160x fall default and gap-filling motion streaks
- **Fall speed default is now 160x** (800000 on the slider scale).
- **Why voxel plumes had gaps:** a voxel can travel many cells in one simulation step, so a cloud
  appears as separate strata with empty space between them.
- **Fix:** the simulation now records the whole per-step displacement on the voxel that ended up
  at the final cell (instead of the last single-cell swap). The renderer stretches a fast voxel
  into one tapering streak spanning that path, filling the gaps. Streaks are drawn by default for
  voxels that moved more than 1.5 cells; the motion-trails toggle keeps them on slower voxels too.
  Length is capped at 16 cells.

### Previous batch: more performance sliders
- Four more persisted sliders in Simulation settings: **secondary pixels (%)**, **air interval**,
  **pressure interval** and **reaction budget**.
- Why the tuned screenshot settings looked better: with ONE FACE billboards the renderer is
  fill-rate bound. A lower global quad budget makes it thin pixels by LOD stride instead of
  pushing every pixel; a higher sim stride cuts simulation work per step; a throttled mesh
  refresh rebuilds fewer meshes per second. Less drawn and rebuilt per frame = higher FPS.

### Previous batch: tuned defaults, cold GRAV, water flash, cross-block sync
- **Defaults now match the tuned settings screenshot:** fall speed 1.55x (7750), sim stride 6,
  max pixels per block 10007, quads per frame 101574, mesh refresh 120 ms (slider range 0..240 ms).
  TPS stays 10 (delay 2). Liquid sheen and voxel shading are off by default again.
- **Cold GRAV fixed:** the thermal factor could reach exactly 0 at 0 C, so a well sitting in cold
  water or deuterium pulled nothing. It is floored at 0.35; heat still boosts it.
- **Water flashing:** liquid colour undulation cut from about +/-30 to +/-12 and slowed.
- **Cross-block "teleporting":** block syncs now flush on the shared game clock instead of each
  block's own age, so a voxel crossing a border updates both sides in the same tick.

### Previous batch: defaults, light blink, seams, more sliders
- **New defaults:** fall speed 0.800x (4000) and 10 TPS (particle delay 2, one pass).
- **Light blinking fixed:** `refreshLight` was dead code - both callers cleared `lightDirty`
  before calling it, so it always returned early. The emitted level was also scaled by the live
  particle count, which oscillates as a pile churns; it now uses coarse wide buckets so a single
  moving particle no longer changes the block light. The light engine check now actually runs
  when the level changes.
- **Voxel seams:** billboards are drawn 5% wider than their cell, closing the hairline
  transparent gaps between neighbours at oblique angles.
- **New sliders** in Simulation settings, persisted in the client prefs: simulation stride,
  mesh refresh (ms), max pixels per block, and quads per frame.

### Previous batch: smoother voxel presentation at 120 Hz
- **Animation cadence raised from 24 Hz to 120 Hz.** The old 24 Hz cap existed because the
  cached mesh rebuild used a different time base and the palette visibly snapped; every colour
  path shares one time value now, so the cap is gone.
- **Mesh refresh default is now 8 ms (120 Hz)** for moving fields, down from 16 ms.
- **AO voxel shading and liquid sheen are on by default**, so voxels read with depth and wet
  surfaces out of the box.
- Note: if motion still looks choppy it is the simulation rate, not the renderer - the TPS and
  fall-speed sliders control how often voxels actually move.

### Previous batch: fog byproducts tamed, portal reliability
- **Fog** had three condensation paths at 1/10, 1/18 and 1/28 - a cold cloud rained a tenth of
  itself per step. They are now 1/40 (ice or freezing), 1/90 (cool air) and 1/70 (dense cloud).
- **Byproduct audit:** every other water-producing rule is 1/90 or rarer, or a bounded phase
  cycle (steam condensation, ice + flame, acid dilution). The 1/3 ice + flame rule turns one
  ice and one flame into one water and one steam, so it creates no net matter.
- **Portals:**
  - `entersFront` now also accepts an entity that is past the centre plane when it is heading
    out of the bright face; fast players used to be rejected mid-entry.
  - `findPortalVoxel` now picks an open, centred voxel instead of always the topmost (which could
    be buried in the frame), and its best-score comparison no longer mishandles negative scores.
  - The exit collision escape walks out along the exit direction before creeping upward.

### Previous batch: yolk, GRAV rearrangement, portal exit side
- **Yolk** is a new element (Food tab, fully registered). Eggs crack into yolk after
  falling 8 or more cells, or when a player's feet come within half a block of the grain.
- **GRAV now rearranges everything it pulls:** `tryStep` no longer refuses equal-weight or
  solid targets, so a packed pile can shift and the voxels under the well move up instead
  of pooling. Wells themselves are never displaced and the per-pull stamp prevents loops.
- **Portal exit side:** the exit continues the traveller's heading (look direction) relative
  to the destination's stored facing, instead of always using the stored face (which plopped
  players out the wrong side) or velocity (which carried the previous trip's impulse). Fixed
  exit speed keeps repeated teleports identical.

### Previous batch: reactions for every periodic element
- **New family laws:** metals and metalloids oxidise in hot oxygen (oxygen consumed, heat
  released); halogens and hydrogen burn into a flare; nitrogen + oxygen under a spark becomes
  nitrogen dioxide; selenium, tellurium and arsenic oxidise into toxic fumes.
- **Noble gases** now emit photons when excited by energy (their discharge spectra) while
  staying chemically inert, and **radon** slowly decays into polonium, releasing helium.
- Together with the existing water (alkali/alkaline), acid (metals) and salt (halogen + metal)
  rules, every one of the 118 periodic elements now has at least one voxel-to-voxel reaction.

### Previous batch: every food voxel reacts
- **Fermentation:** warm yeast now feeds on sugar, honey or apple (consuming it) or turns
  milk into vinegar, always producing CO2 and heat.
- **Baking:** egg + wheat + water bakes into bread when hot.
- **Charring:** every food voxel (including vinegar and sugar) burns into carbon + steam
  next to flame or above 300 C.
- Guide hints added for the whole food set.

### Previous batch: lead alchemy, food voxels and a Food tab
- **Lead under GRAV** slowly transmutes into gold (1 in 400 per step while gravity is
  holding it). The lead block now drops either lead or iron (50/50), `use_lead_vanilla`
  turns lead into 2 iron ingots, and `use_gold_vanilla` now yields 2 gold ingots instead
  of raw gold.
- **Yeast is a real element now:** it had a voxel definition but no block or item.
- **11 Minecraft food voxels added**, each fully registered: beef, bread, egg, honey, milk,
  apple, carrot, potato, wheat, pork and chicken. A new **Food** column in the Atomizer holds
  them (appended, so flat indices stay stable).
- **Eating:** food voxels restore double hunger and half saturation; honey/apple give
  regeneration, carrot night vision, meats saturation II, milk saturation.
- **Chemistry:** warm yeast ferments sugar into CO2; wheat + water bakes into bread when hot.
- Every food also has a vanilla-linked recipe pair (vanilla item -> 4 voxels, and back).

### Previous batch: compound chemistry batch (12 new elements + their demos)
- **New elements, fully registered** (def, block, class, palette column, lang, models,
  block/item textures, loot, crafting recipe): hydrogen peroxide, iodide, foam, sugar,
  sulfuric acid, nitric acid, nitrogen dioxide, copper nitrate, baking soda, vinegar,
  sodium acetate and sodium acetate crystal. Voxel ids are now 358.
- **Elephant toothpaste:** peroxide + iodide -> oxygen; with soap it becomes rising foam.
  Iodide is a catalyst and is never consumed. Hot peroxide also decomposes on its own.
- **Carbon snake:** sugar + sulfuric acid -> carbon column + steam + toxic gas + heat.
- **Copper + nitric acid:** copper -> blue-green copper nitrate, brown nitrogen dioxide, heat.
- **Hot ice:** baking soda + vinegar -> sodium acetate solution + CO2; a supercooled
  solution seeded by salt or a crystal solidifies and releases heat.
- Foam collapses back into water over time.
- **Checked before deploy:** no duplicate defs or registry names, every picker entry resolves
  to a distinct flat slot, and every recipe reference points at a real item (the vinegar recipe
  originally named yeast, which is a voxel with no registered item, so it now uses sugar + water).

### Previous batch: classic chemistry demos (thermite, sodium + water, coloured fire)
- **Thermite:** the existing `Al + rust -> molten iron + alumina` rule now runs at 2500 C molten
  iron, sets the alumina cell to 2200 C, dumps 500 C into the air and throws sparks, so the
  reaction keeps itself lit and propagates until one reactant runs out.
- **Sodium in water:** the existing `Na + H2O -> caustic + hydrogen` rule now also throws bright
  yellow sodium sparks, heats the air and sometimes leaves flame, so the hydrogen (ignition 500 C)
  can catch fire.
- **Coloured fire:** a flame next to copper burns blue-green, sodium yellow and potassium lilac
  (the classic flame tests). The colour is stored as the flame's tint and the fast colour path
  now honours a tinted flame.
- Still to come from the same list (they need new elements such as peroxide, soap foam, sodium
  acetate, vinegar and baking soda): elephant toothpaste, carbon snake, copper + nitric acid,
  hot ice.

### Previous batch: neon/xenon lighting, argon unrusting, helium lift
- **Neon and xenon are real light sources:** block light 9 and 11, with their own discharge
  colours (warm orange-red, cool blue-white) in both the fast and slow colour paths. Bloom
  follows automatically because it already keys off `lightEmission`.
- **Neon wattage:** nearby electricity (spark, electron, lightning, battery, redstone, wifi)
  charges the tube; at 8 accumulated charge it strikes, picks a colour from the power source and
  **keeps it permanently** (per-voxel tint, saved and carried by the voxel). Charge leaks away
  when the power is removed, so it must be sustained to strike.
- **Argon unrusts metals** (explicitly a game feature - argon is inert in real life): rust
  powder next to argon turns back into iron.
- **Helium lifts:** a helium voxel with a non-gas voxel directly above and free space above that
  shoves the voxel one cell upward instead of being blocked by it.
- Guide hints and inspect-page text updated for all four elements.

### Previous batch: real chemistry for the full table, fission, inspect text
- **Periodic data:** every one of the 118 elements now has an atomic number and a chemistry family
  (`PT_Z`, `PT_FAMILY`, `atomicNumber`, `family`, `byZ`), generated from the element table.
- **Radioactivity follows real life:** technetium, promethium and every element from polonium
  (Z 84) upward now charge/detonate through the existing isotope system, instead of only U/Pu/Po/Th.
- **Fission added:** a heavy nucleus (Z >= 90) that goes critical now scatters two asymmetric
  fission fragments plus free neutrons, on top of the existing blast and fallout.
- **Family reactions for the new elements:** alkali/alkaline metals + water -> hydrogen + heat,
  metals + acid -> hydrogen, halogens + metals -> salt + heat. Noble gases stay inert, as they are
  in real life.
- **Inspect pages:** family-based descriptions for every periodic element, and the Atomizer hover
  guide now has a family hint for every element without a hand-written one.

### Previous batch: adaptive id packing + another deep pass
- **Adaptive packing:** `packIds` now writes one byte per cell when every id in the field fits in
  a byte, and two bytes only when a field actually holds an id above 255. The reader detects the
  form by array length. This restores the pre-migration save and sync payload (4 KB per 4096
  field instead of 8 KB) for all normal content, which also cuts allocation churn at the OOM
  crash site.
- **Verified in this pass:** GRAV tables are all field-sized (`gravHeldUntil`, `gravSources`,
  macro gates); no item or tool stores element ids in byte arrays or byte NBT; `phase()` handles
  only specific legacy elements, so it does not conflict with the new melt law; the remaining
  id-indexed arrays are either bounds-checked or fed only valid ids.

### Previous batch: deep bug hunt - reaction gate excluded the new elements
- **Root cause of "new elements ignore extreme heat":** `CAN_REACT` is built once from
  `isReactiveStatic(id)`, which whitelisted only a handful of solids. Every periodic element
  registered as `K.STATIC` was therefore skipped by the whole `react()` chain, including the new
  heat-melting law. All elements from Sandboxels onwards are now always scanned.
- **Hardened the salt bug:** `WandPalette.e()` used to fall back to flat index 0 (a real element,
  salt) when a block was missing from the palette. It now points at the eraser slot and logs the
  block name, so the failure can never masquerade as a working element again.
- **Verified in this pass:** the renderer cache is a `WeakHashMap` keyed by block entity (no leak),
  every field is 16³ so the 48³ scratch buffers are safe, no array is indexed by an element id,
  and the remaining hardcoded element lists are behaviour choices rather than gates.

### Previous batch: whole-code audit
- **Verified with scripts:** every registered block has a voxel def (or is an intentional full block),
  no recipe/loot/blockstate/model references a missing powdercraft id or texture, NBT save and load
  keys are symmetric (legacy readers documented), and the occupancy bitmap has no untracked writes.
- **Fixed:** `ExplosionChamberBlockEntity.checkSpark` still masked element ids with `& 0xFF`, so any
  element above 255 was counted as its low byte (e.g. helium looked like air).
- **Property-tested:** the bitmap walk reproduced brute-force occupancy on 200 random fields, and
  the 16-bit id packing round-tripped 500 random arrays - both exact.
- **Known pre-existing gaps left alone:** some element blocks have no loot table and the two gel
  items have no item texture; none of them reference missing ids.

### Previous batch: GRAV decoupled from fall speed, slower defaults, heat melting, lava blink
- **GRAV pulls everything, immediately:** fast-moving matter is no longer skipped (it used to
  return early above a velocity threshold, so falling liquids dropped through a GRAV shell),
  gravity passes no longer require `Voxels.motionAllowed()` (the fall-speed slider used to switch
  GRAV off below 16), and all configured pull passes run instead of a hard cap of two.
- **Defaults:** TPS default is now 1 (`particleDelayTicks` 20, one pass). Fall speed default is
  857, one third of the old 2570 (~0.171x reference). Saved values in an existing config or
  client-prefs file still win - the default only applies to fresh settings.
- **Extreme heat:** every element added from Sandboxels onwards (append-only id range) now melts:
  solids run into lava at 1500 C and energetic gases ionise into plasma at 3000 C. Walls,
  portals and gravity sources are excluded. Older elements keep their hand-written rules.
- **Lava blink:** the cached mesh rebuild and recolour paths passed `time = 0` to the colour
  function while the 24 Hz animated pass used real time, so lava snapped between two palettes.
  One time value is now threaded through every colour path.

### Previous batch: palette index fix, deterministic portals, bird particles, bounded rad glass
- **Atomizer index bug (all new elements placed salt):** the periodic elements existed in the
  picker view but not in the flat palette it resolves against, so `e(block)` fell back to flat
  index 0 (salt) for every one of them - they all highlighted together and all placed salt.
  They are now appended to the flat palette; a static check confirms all 316 picker entries
  resolve to distinct flat slots.
- **Portals:** the exit direction is now the destination portal's stored facing (how it was
  placed) instead of being derived from the traveller's motion, with a fixed exit speed. The
  second and every later teleport behave identically, indefinitely.
- **Birds:** nest weaving no longer moves green plant voxels (dust/glucose only), and the
  black/white plumage tint now overrides any inherited colour.
- **Rad glass bounded:** glass + rad steam now consumes the rad steam (matching the Sandboxels
  payload), and rad glass only re-emits inside its own field. The glass -> rad glass -> rad
  steam chain can no longer create unbounded voxel blocks, which is the most likely amplifier
  of the reported OOM crash (`OutOfMemoryError` in `getUpdateTag` after sustained overload).
- **Sync churn:** `getUpdateTag` skips the 16 KB tint array when no tint is present; the client
  clears its tint when the key is absent.
- If the OOM returns with a clean scene, it is plain heap exhaustion: raise `-Xmx` or shrink the
  loaded voxel scene; the crash was not a logic exception.

### Previous batch: periodic chemistry, folded picker, verified colours
- **Picker has no new tabs.** The 87 periodic additions were folded into the existing columns:
  gases into Gases, bromine into Liquids, alkali/alkaline into Alkali Metals, transition and
  post-transition into Heavy Metals, actinides into Radioactive, lanthanides/metalloids/halogen
  solids into Minerals, selenium into Powders. Every tab and every entry is now sorted
  alphabetically at display time; wand NBT indices are unaffected.
- **Colours verified.** All 87 new block/item textures were generated from the same hex as their
  `Voxels.def`. A check over every one confirmed the flat block texture equals the voxel colour,
  the item icon is an opaque diamond with its label band, and the corners are transparent.
- **Real-world chemistry added:** caesium and francium tear water apart (francium explodes);
  strontium, barium and radium fizz into hydrogen and heat; beryllium strips oxygen from steam;
  fluorine splits water into oxygen and burns with hydrogen; hot bromine volatilises into toxic
  vapour and alkali metals fix it as salt; mercury now also amalgamates nickel, platinum, cadmium,
  indium, thallium and bismuth.

### Previous batch: full periodic table + alphabetical Atomizer
- **Removed the visible Sandboxels tab.** Dirty water now sits in Liquids, amalgam in Powders and
  rad glass in Radioactive. The flat palette category stays (invisible) so wand NBT indices do not shift.
- **All 118 periodic elements are now real elements.** 31 already existed; 87 were added, each with a
  `Voxels.def`, a `ModBlocks` registration (generic `Elements.Periodic` class), blockstate, block and
  item models, block and item textures, loot table and lang entries. Gases are `K.GAS`, bromine is a
  liquid, metal solids are `K.STATIC`, non-metal solids are `K.POWDER`. Voxel ids are now 346 in total.
- **Picker:** (superseded) an earlier build added 11 `PT ...` family columns; the next batch folded
  every periodic element into the existing tabs instead, so there are no extra tabs.
- **Alphabetical presentation:** `displayCats()` now sorts tabs by label and entries by element name at
  build time. NBT indices are unaffected because every entry resolves to its stable flat index by block.
- The new elements are physical materials for now (no element-specific chemistry yet); each has its
  table colour, phase and density, and the radioactive ones can get their decay rules in a later batch.

### Previous batch: occupancy-bitmap swap fix + Atomizer picker entries
- **Bug:** the occupancy bitmap only followed voxel creation/destruction, not swaps. A swap
  between an occupied and an empty cell moves a particle, so the destination bit stayed clear
  and the moved voxel became invisible to the simulation - fire froze in place and liquids piled
  into odd shapes. Every swap/move now writes through `setCell` as well.
- **Reverted** the sparse layer walk to the original hashed plane order; the falling-sand physics
  is tuned around that order. The bitmap now only supplies the O(words) occupancy count.
- **Atomizer:** dirty water, amalgam and rad glass were only in the flat NBT palette, not in
  `displayCats()`, so the picker could not show them. They are now a `Sandboxels` picker column.

### Previous batch: first new elements from Sandboxels
- **dirty_water** (id 256): murky liquid, density 11. Water + dust -> dirty water; plants/vines/mycelium
  clean it back (0.05); rock silts it into sand (rare); boils at 105 C into steam + a little CO2;
  freezes below -5 C into ice; smothers fire into steam.
- **amalgam** (id 257): heavy powder, density 139, from soft metals + mercury (0.01). Salt water
  attacks it back into mercury + sodium + hydrogen (0.01); it melts to mercury at 223 C.
- **rad_glass** (id 258): static glass, faint light. Glass + rad steam -> rad glass (0.33), glass +
  uranium -> rad glass (0.01); it slowly re-emits rad steam and melts into molten quartz at 1500 C.
- **Full registration** per element: `Voxels.def`, an `Elements` class, `ModBlocks` registration
  (plus `VoxelPlaceBlockItem` with the voxel id), an appended `Sandboxels` palette category, lang
  entries, blockstate + block/item models, block/item textures, loot table, crafting recipe and a
  vanilla-use recipe. All appended, never inserted.
- These are the first elements above the old 255 limit, exercising the 16-bit id migration.

### Previous batch: exact occupancy bitmap (no full-field scan per step)
- **Idea from Sandboxels:** its simulation keeps an active-pixel list and never scans the empty grid.
  The previous batch built that list by walking all 4096 cells every step, which kept the scan cost.
- **Bitmap:** `VoxelBlockEntity.occupancy` is one bit per voxel (`long[]`, 512 bytes per 4096 field).
  A single `setCell(i, id)` helper is now the only mutator for element ids, so the bitmap cannot
  drift from `c`; `clearCells()` and `rebuildOccupancy()` cover bulk erases and loading. Swaps and
  moves that exchange two cells still write `c` directly because they never change occupancy.
- **Step:** `VoxelSim.step` walks the bitmap word by word (`Long.numberOfTrailingZeros`) into the
  y-ordered cell list. Cost is `sn²` word reads plus occupied cells instead of 4096 cell reads.
  Dense fields see the same set of cells; sparse fields skip every empty one.
- **Converted writers:** `VoxelSim` (put/morph/clear/wall), `DustWorld`, `DustBlockEntity`,
  `ExplosionChamberBlockEntity`, `GravityAntiWellBlockEntity`, `PortalManager`, `VoxelMining`,
  `VoxelUndo`, `VoxelShotEntity`, `VoxelGunItem`, `VoxelBowlItem`, `VoxelBlockEntity` expiry.
- Source backup: `%TEMP%\pc-src-backup-20261213-202345`.

### Previous batch: more Sandboxels laws + sparse cell iteration
- **More laws** in `VoxelSim.sandboxelsLaws`, source probabilities preserved: iron + blood ->
  rust (0.003), steel + blood -> rust (0.002), oxygen + yeast -> carbon dioxide (0.05),
  neutron + gunpowder -> dust (0.05).
- **Performance, adopted from Sandboxels' active-pixel model:** `VoxelSim.step` now builds a
  y-ordered list of occupied cell indices in the same pass it already used to count occupancy,
  and `layer` walks only those cells instead of testing all 256 positions of every plane. An
  empty plane still consumes the same `r.nextInt(plane)` roll, so the RNG sequence is unchanged.
  The list is a per-step snapshot; the existing `id == 0` and `moved[]` guards keep displaced
  voxels from being processed twice.
- **Effect:** plane work now scales with the number of occupied voxels rather than the full
  16³ field (about 3× fewer hot-loop visits for a sparse field at stride 1); dense fields
  behave as before. Source backup: `%TEMP%\pc-src-backup-20261213-201955`.

### Previous batch: first Sandboxels law port
- **Source correction:** `mods/elem3.js` from the Sandboxels archives is a placeholder pack - 27,208
  definitions that are all `state: liquid`, `behavior: LIQUID`, `density: 1000`, 27,204 of them hidden,
  with joke names. The real definitions live inline in `index.html` of the official release
  (`sandboxels-1.13.2.zip`): 509 parsed element blocks. Ports come from there.
- **New laws** in `VoxelSim.sandboxelsLaws`, source probabilities preserved:
  magnesium + steam -> hydrogen (0.05), magnesium + salt water -> hydrogen (0.01),
  acid + magnesium -> hydrogen (0.03), oxygen + steel -> rust (0.02),
  ozone + steel -> rust + oxygen (0.04), salt + rime -> salt water (0.075).
- **Extended law:** the existing CO2/smoke/fog + plant -> oxygen rule now also accepts vine.
- Only existing element ids were used; no palette entries were added.

### Previous batch: 16-bit element ids (the 255-element cap is gone)
- **Why it was capped:** voxel ids lived in `byte[] c` (and `byte[] anchor`, renderer caches,
  undo snapshots and NBT), and a Java byte is a signed 8-bit value. 256 ids including air is
  exactly what one byte can address.
- **What changed:** `VoxelBlockEntity.c` and `anchor` are now `short[]`; every `& 0xFF` read
  mask, byte temporary and `(byte)` write on those arrays was removed across the block,
  client, item and entity packages. Renderer id caches and scratch buffers, `VoxelUndo.Entry`,
  the `DustBlockEntity` pull-step cache and `JadeCompat`'s composition counter follow the
  wider type. Counter arrays (`life`, `exposure`, `src`, `wet`, `charge`, `drops`, `rainbow`,
  pressure and velocity quantisation) stay one byte each. Fixed-size id tables now size from
  `Voxels.count()` instead of a literal 256.
- **Save compatibility:** NBT now stores `"cells16"` / `"anchor16"` as packed little-endian
  16-bit ids (8 KB per 4096 field, only 4 KB more than the old byte arrays). Loading still
  accepts the legacy `"cells"` / `"anchor"` byte arrays, so existing worlds open unchanged;
  re-saving migrates them. The sync packet uses the same packed format.
- **Known scaling note:** `ReactionTable` allocates `count² × 32` shaded colours, so it grows
  quadratically with the palette (~8 MB now, ~33 MB at 512 elements, ~128 MB at 1000). It is
  no longer a cap, but it is the first table to rework before adding hundreds of elements.
- Source backup before the migration: `%TEMP%\pc-src-backup-20261213-195148`.

### Previous batch: cheaper cached rendering, small GRAV cube, Spark, fewer rad voxels, deduped picker
- **GPU load is bounded without raw GL draws:** loose voxel fields keep their sampled meshes and colours in
  RAM, so still piles are not rescanned every frame; only the visible subset is emitted into the normal
  render buffer. An experimental direct `VertexBuffer` path crashed the AMD driver through
  `atio6axx.dll` when GRAV was placed, so it was removed in favour of the Embeddium/Sodium-compatible
  path. The default refresh is 100 ms, the global quad cap is 90000, and secondary leak pixels are 2% of
  the sampled set. `billboardBasisEpsilon` remains as a legacy config key but is no longer used. Sealed
  chambers keep their tiny fixed-axis immediate path because their visible faces depend on camera position.
- **GRAV is local again:** the old 64-block sphere and far-field rays are gone. `gravityCubeVoxels = 6`
  bounds every pull to a 6×6×6 neighbourhood around the grain, with legacy reach knobs kept only so old
  config files still load. The sparse occupied-cell candidate list, sample cap and stronger pull speed
  remain, so placement still cannot freeze and small players can keep painting.
- **Spark is a real element:** the existing `SPRK` voxel now has a registered block/item, textures,
  model, loot table, language entries and two recipes (2 Powdercraft quartz or 2 vanilla quartz). It is
  appended to the end of the wand palette so saved NBT indices stay valid, and a low-chance successful
  reaction can leave a real Spark voxel beside the cosmetic plus-particle flash.
- **Fewer persistent reaction particles:** `reactionVoxelChance = 0.55` gates extra reaction products;
  `reactionSparkByproductChance = 0.025` bounds real Spark byproducts; `radSteamSpawnChance = 0.35`
  gates every radioactive steam emission site, including blasts and charged radioactive blocks.
- **Atomizer picker deduplicated:** `displayCats()` now shows each flat element index once. Legacy flat
  aliases 97/132/133 still resolve for old wands, but OSMIUM, TINY_WORLD and EXPLOSION_CHAMBER no longer
  appear twice in the visible element tree.

### Latest batch: launch NPE guard, usable tiny interactions, GRAV placement, ambient heat
- **Voxy preload NPE:** `ChunkDataEvent.Load` can arrive with a null `LevelAccessor` during Voxy chunk
  preloading. The stale Tiny World sweep now ignores those events instead of logging the same NPE thousands
  of times and inflating `latest.log`.
- **Tiny players can use things again:** the shrunken hitbox stays one voxel wide and two tall, but the
  shared entity eye no longer sits on the floor. It is held near half normal height, so vanilla crosshair
  targeting, wand sprays, element placement and block/entity use all resolve normally. Element items also
  paint a Tiny World shell through its outline when collision is disabled for small players.
- **GRAV no longer blocks the next stroke:** every GRAV form still places as one well, but attraction skips
  fresh brush cohesion and never shoves anchored voxels aside. Tiny World brush strokes now receive the same
  short anchor as loose world strokes, so the next powder/liquid globe settles instead of being vacuumed away.
  The pull loop no longer spends 100000 uniform random samples across a 64-block sphere (which almost never
  landed near the well while stalling the server); it walks the sparse occupied-cell list instead, with the
  configured sample count as a hard cap, and the default cap is now 10000. The far-field rays now start beyond the local reach instead of past
  their own end, so distant blocks can actually be pulled. Pulling is stronger (12 blocks/sec instead of 5) while doing fewer passes (3 instead
  of 5); source and target lists are built in one scan and local swaps bypass block/cache lookups.
- **Ambient heat spreads properly:** every voxel hotter than 60 °C radiates into nearby matter and the air,
  lava/fire/heaters radiate faster and farther, air-temperature diffusion is stronger, and the convection
  sign now makes hot air rise. One uranium voxel near lava gains charge quickly from the sustained soak and
  detonates after a visible delay rather than sitting inert.

### Current batch: 3×3×3 centred Tiny World, de-conflicted recipes, precise brush, cluster punch, stronger GRAV, faster voxel rendering
- **Higher voxel FPS:** the renderer now walks its LOD sampling stride directly instead of testing every
  cached pixel, caches which pixels are animated/rainbow/liquid, bakes the secondary 85% dim and all
  hot colour config values into snapshots, and reuses its 4096-cell scratch buffers. Colour-only changes
  (heat/pressure) patch the existing sampled mesh instead of rescanning and re-sampling the whole field.
  Loose fields keep the same pixels, colours, billboard basis and LOD selection; only per-frame CPU work
  is removed. Sealed Tiny World fields use a separate contained-cube path below.
- **Exact small wand placements:** the Atomizer scaler is now `0` = one voxel, `1` = one voxel,
  `2`..`12` = that exact voxel count, and `13`+ = the normal growing globe. Exact placements use a
  nearest-first pattern clamped to the aimed 16³ field in both loose dust and Tiny World, so tiny
  strokes never leak into a neighbouring block. Tooltips and the brush-change message show the exact
  count or globe radius.
- **Tiny World is now a simple centred 3×3×3 container:** one item builds 27 linked blocks and the exact
  centre owns the single sealed 16³ field. The old door/hatch/aperture design is gone; the dead `open`
  property and its 27 duplicate blockstate variants are gone too, leaving exactly 27 legal offset states.
  Six face-centre windows stay open and small players still walk through. Contents no longer share the dust
  billboard path: each voxel is a fixed axis-aligned cube with equal per-axis size, exposed-face culling,
  camera-facing face selection, and all vertices clamped inside the 3×3×3 box. No LOD thinning, liquid edge
  shrink, leak pixels, reservoir sampling, or camera-rotated quads can distort the sample. The shell is now
  just four 4-voxel-thick containment-casing posts at the vertical corners of the box; every other cell has
  an empty model, so there are no glass planes or overlapping faces. Exact-count brush strokes
  inset by half a voxel so negative faces no longer skip cell 0, and consume/menu positions resolve any
  linked cell back to the centre BE. Placement now checks all 27 candidate cells first and drops the item
  back instead of overwriting unreplaceable terrain. Offsets remain `0..2` with `1` as the centre; breaking
  any block still removes the whole chamber and returns one item.
- **Vanilla-material element recipes:** added 124 `from_vanilla_*` recipes in the `powdercraft` namespace,
  one per element, derived from the existing element-to-vanilla mappings with balanced input counts.
  Four oak logs in a square craft Powdercraft wood and three in a line craft trunk; a single oak log
  keeps the vanilla oak-planks recipe. Audited every generated recipe signature and converted all 63
  colliding recipes to distinct **rectangular** shaped patterns; every row is now equal width and every
  item ID was validated against the 1.20.1 item registry. Vulnerable single-item recipes now use safe
  inputs (iron ingot + the redstone item for thermite, blaze powder for flame/plasma, four quartz for
  molten quartz), so one iron ingot still makes nine nuggets. No original recipe and no
  `data/minecraft` recipe was changed.
- **Stable Atomizer range:** the HUD copies the wand's saved `Dist` only when the held stack changes, and the
  server now forces the NBT-only slot update back to the client. Middle-mouse lock plus repeated scrolls
  therefore climb smoothly and survive relogs/dimension hops instead of snapping back each tick.
- **Stale Tiny World cleanup:** when a chunk loads, any `powdercraft:tiny_world` block entity sitting under
  a non-centre/non-Tiny-World state is removed, and the ticker also self-removes such a stale BE. This
  silences the old `state Block{minecraft:air} invalid for ticking` warning without touching live chambers.
- **Milk while tiny:** right-clicking a milk bucket as a shrunken player immediately cures shrink,
  consumes the bucket and returns the empty bucket plus the drink sound. The normal vanilla finish
  handler still works at full size.
- **Cluster punch:** dust punches flood-fill the hit element's connected cluster and remove one layer
  of immediately touching grains of other elements. Every touched field is force-synced, empty fields
  are removed, and every 100 mined pixels of one element bank one item.
- **Much stronger GRAV:** reach/far-reach/local-reach now default to 64 blocks / 64 blocks / 1024
  voxels, with 100000 samples and a 100000-move cap while keeping the 5-blocks-per-second speed.
  Block-form GRAV samples the full 64-block sphere under that budget instead of scanning its whole cube.
- **GRAV items no longer block the brush:** placing the GRAV/GPMP/GRAVITON item lays exactly one well
  voxel instead of the default radius-2 globe. A packed globe filled the aimed pocket with permanent
  static attractors, pulled later voxels away from the brush, and ran many long-range pull loops at once.
- **Faster ambient heat:** neighbour conduction now rolls against 140 instead of 250 and exchanges at
  0.95 instead of 0.65, air exchange rose from 0.06 to 0.10, and air diffusion/relaxation rose to 0.28 /
  0.016. Fire, lava and heaters radiate into a two-voxel halo with falloff and inject more heat into air.
- **Lava cooks uranium:** uranium detects lava within two voxels, gains at least three charge per pass,
  and has a 100-point cap instead of 200, so one voxel detonates after about a second of nearby lava.
- **More simulation passes:** `simulation.simulationPassesPerStep` (default 2) repeats the complete
  voxel movement/reaction solve per active block tick, accumulating changed/busy state across passes.

### Previous batch: Tiny World, colours, physics and creature fixes
- **Tiny World:** removed `ChamberBlock`/`ChamberBlockEntity` and the `chamber`, `chamber_3`,
  `chamber_6` registrations. `TinyWorldBlock`/`TinyWorldBlockEntity` keep the 16³ field, with the legacy
  door/open state, item model, recipe, loot table and conversion recipes renamed. The open state is now
  ignored because the frame is permanently passable; the current batch expands that frame to 3×3×3.
  Explosion Chamber and Heat Chamber remain; the Explosion Chamber recipe now consumes a Tiny World.
  Wand flat indices 132/133 remain aliases for the removed variants; 134 is still Heat Chamber.
- **Source-coloured products:** added a per-voxel `tint` array to `VoxelBlockEntity`, persisted in NBT
  and update packets, swapped with moving voxels, restored by undo and cleared on expiry/direct writes.
  `VoxelSim.inheritSourceTint()` colours POISON/FOG/STEAM/FIRE reaction products from the element they
  replaced (or a touching fuel) via `ReactionTable.tint()`; the renderer includes it in cached and
  animated colour paths.
- **Punching (superseded):** this batch first made `DustBlock.attack()` clear exactly the crosshair
  voxel and force-sync the field; the current batch expands that to the connected cluster plus one
  touching layer, as described above.
- **Energy lifetime:** `Voxels.lifetimeTicks()` gives photons/electrons/protons/neutrons, blue/red
  photons, plasma, WARP, rays, sparks and gravitons short lives (~40 ticks; WARP/plasma ~60).
- **Vibranium → uranium:** block overcharge calls `Elements.igniteFromBlast()` on neighbours; voxel
  fusion charges adjacent uranium voxels to the radio cap so they detonate on their next sim step.
- **Worms:** orphan heads now collapse into soil instead of each spawning a new four-voxel chain;
  isolated heads use `reactions.extended_reactions.wormSpawnChance`, and wand/dispenser worm sprays use
  `wormBrushDensity`. Element-item worm spheres place a single voxel.
- **Fall/GRAV:** presets 64/128/256, shipped High 256; the current batch raises GRAV reach to 64 blocks.
- **Jade:** tooltip shows only voxel name and count; no weight/sink/density/block description.

### 3. Large Atomizer Brush Shape (`DustWorld.java`, `PowderWandItem.java`, `VoxelPlaceBlockItem.java`)
**Problem:** Past brush level 10 the painted globe could turn into a flat sheet. When a stroke was cut
short by the write budget or by surviving-material limits, the old nested loops had already filled one
side of the sphere, so a truncated brush read as a slab that only grew in width.

**Fix:** `DustWorld.brush()` now visits cells in centre-out shells, so any truncated stroke leaves a
smaller round globe instead of a flat slice. Surface painting also shifts the sphere by one radius plus
half a voxel into free space, and mid-air painting keeps large globes in front of the eyes.

### 4. Element Icon Abbreviations (`tools/BakeElementLabels.java`, item textures)
Small periodic-table-style symbols are baked into the bottom six pixels of every element item icon
(`H2O`, `FE`, `NACL`, `U`, ...). Tools, books and the wand are untouched. Re-run the tool with JDK 17
from `powdercraft-mod` if a symbol map changes:
`& "C:\Program Files\Java\jdk17.0.21_1\bin\java.exe" tools\BakeElementLabels.java`

### 5. Compile Fixes (`VoxelColors.java`, `PowderConfig.java`)
Restored the missing plutonium decay variable, static-surface phase/hue locals and the two colour
config values referenced by the sprite-personality code so the project builds cleanly again.

### 1. Voxel Rendering Scale Fix (VoxelRenderer.java)
**Problem:** Voxels landed incorrectly at large pixel sizes when the old 3x/6x Chambers stretched one
16³ field across several blocks.

**Fix:** Added `S10X` so a 10x display uses `10/16` instead of the standard `S = 1/16`. With the new
single-block **Tiny World**, the field stays local, so `pixel()` always uses the 1/16 basis inside the
block; the larger brush sizes expand into neighbouring dust blocks instead of scaling a chamber mesh.

### 2. Sprite Personality (VoxelColors.java)

Added element-specific visual characteristics beyond basic heat tinting:

#### Powders
- **Dirt/Stone/Rust types:** Rough, uneven surface with increased texture variation
- **Wood types:** Organic patterns with greenish/brownish undertones  
- **Powder/organic matter:** Subtle speckles from noise

#### Liquids
- Slight highlights based on viscosity (molten = 0.4, water = 0.7)
- Flow-phase gradients that make pools look as continuous bodies of liquid

#### Gases
- Scattering effects based on particle density and speed
- Brighter particles move faster

#### Static Elements
- Material-specific surface highlights
- Metals show polish-dependent shininess
- All static voxels get subtle wave patterns based on phase/time/position

## Build Instructions (Windows)

Requires JDK 17:
```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk17.0.21_1'; .\gradlew.bat clean build -x test --offline
```

Or use IntelliJ/Eclipse as a normal Gradle project.

## Latest deployment

Built with the command above and copied to
`C:\Users\Nicho\AppData\Roaming\PrismLauncher\instances\674\minecraft\mods\powdercraft-1.1.0.jar`.
SHA-256: `3DE5FCD746378ACBBCBE9C613EC4BCC75B88A0763CAFB0BB5FA7A8FDD6A6C01B` (1099634 bytes).

Tiny World's glass shell is replaced by four dark containment-casing posts at the vertical corners of the
3×3×3 box; the other 23 cell models are empty, the posts use the default solid render layer, and the new
`tiny_world_post` texture gives each post a vertical highlight with segment bands.

This pass fixed GRAV's "does not pull" report and the 100% GPU / ~58 s server stall: the pull cube now
crosses voxel-block borders and can displace equal-weight matter, GRAV moves share a per-step budget
(1024 default, 4096 hard cap), sparkles are capped at two per step, voxel block syncs default to every
8 ticks, and block light is only recalculated when it changed. Tiny World placement, tritium
condensation/fusion, cobble and vanilla reaction drops are unchanged from the previous deploy.

Static resource validation of that jar: 510 recipe JSON files, 65 shaped / 445 shapeless, 124
`from_vanilla_*` supplements, 0 ragged patterns, 0 duplicate supplement signatures, 0 invalid item IDs,
0 `data/minecraft` overrides, and no `redstone_dust` ID. Oak recipes remain `LL|LL → wood` and
`LLL → trunk`; thermite is `iron_ingot + redstone`. Runtime loading was not re-launched in this pass.

## Testing

Look for these visual changes in-game:

1. **Liquids (WATER_ELEMENT, LAVA_ELEMENT)**: Should look like smooth flowing surfaces instead of tiled squares with flat shading
2. **Gases**: Particles should scatter differently based on their speed and density
3. **Wood types**: LEAF/WOOD should have organic, natural-looking textures
4. **Metals**: IRON/COPPER/GOLD should show subtle surface reflections
5. **Radioactive elements**: URANIUM/PLUTONIUM get unique decay colors (green/purple vs blue-yellow)

## Files Modified

- `powdercraft-mod/src/main/java/com/powdercraft/client/VoxelRenderer.java` - Fixed 10x pixel scaling, LOD stride sampling, cached dynamic/liquid masks, colour-only mesh patches, reusable mesh scratch buffers
- `powdercraft-mod/src/main/java/com/powdercraft/client/VoxelColors.java` - Added element-specific sprites and a hot-path config snapshot
- `powdercraft-mod/src/main/java/com/powdercraft/client/ClientSetup.java` - Refreshes renderer and colour config snapshots on reload
- `powdercraft-mod/src/main/java/com/powdercraft/block/VoxelBlockEntity.java` - Adds the stable container render flag
- `powdercraft-mod/src/main/java/com/powdercraft/block/TinyWorldBlock.java` - Safe 27-cell placement checks and container-only documentation
- `powdercraft-mod/src/main/java/com/powdercraft/block/TinyWorldBlockEntity.java` - Stable container rendering and half-voxel exact brush inset
- `powdercraft-mod/src/main/java/com/powdercraft/block/ConsumeLogic.java` - Resolves Tiny World cells to the centre field
- `powdercraft-mod/src/main/java/com/powdercraft/item/PowderWandItem.java` - Updated 3×3×3 outline fallback comment
- `powdercraft-mod/src/main/resources/assets/powdercraft/blockstates/tiny_world.json` - 27 offset-only variants, no dead `open` state
- `powdercraft-mod/src/main/resources/assets/powdercraft/models/block/tiny_world_*.json` - Four corner-post models with empty models for the other 23 cells
- `powdercraft-mod/src/main/java/com/powdercraft/client/ClientSetup.java` - Tiny World posts use the default solid render layer
- `powdercraft-mod/src/main/java/com/powdercraft/registry/ModBlocks.java` - Tiny World uses glass map colour and break sound
- `powdercraft-mod/src/main/java/com/powdercraft/item/VoxelPlaceBlockItem.java` - Single-voxel GRAV/GPMP/GRAVITON item placement
- `powdercraft-mod/src/main/java/com/powdercraft/block/VoxelSim.java` - Faster conduction/air heat, hot-source halo, fast lava→uranium charge
