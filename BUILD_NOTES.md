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
displacement=EÂ°/halogen ladder, decomposition=phase/peroxide, combustion=fuel system);
qualitative precip tests partial (BASE=NaOH proxy; NH3 needs a new AMMONIA element);
flame colours via Voxels.flameColor table; complex-ion colours via tints (Cu2+ blue etc.
in EÂ°/precipitation salts); pyrotechnic hues deployed (blue deliberately weak);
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

## Current state (2026-12-18)
- Bridge: rope is a tether (never falls); planks are held while their span touches a post, rope or solid; posts are solid, never creep, and stack. The support walker lives in BridgeSupport.java (engine-independent, unit-tested).
- Latest deployed jar: 59926709beca22e06584813e2df23ef7683180502d150f0b362875bdf1a87c75. Previous jars are in powdercraft-backup.
- Pre-prune notes (full build history + reference annexes) are in BUILD_NOTES.full-20261218.md.

## Settled decisions (do not reopen without technical reason)
- Voxels render at exact snapshot cells; glide/interpolation is dormant. DO NOT re-enable offset application without an explicit user request.
- No GPU compute, retained VBOs, worker-thread meshing or occlusion queries (AMD driver crash history on this instance).
- Element IDs are positional and append-only: never insert, reorder or delete Voxels.def entries.
- WandPalette flat order is append-only; the flat NBT indices must stay stable.
- Forge 1.20.1 only; dependency-free mod by design.
- Deploy only with the game closed, hash-verify the jar, and back up the previous one.

## Open items
- Bridge: verify in-game. Optional later: true catenary sag, dyeable railings, material drops on collapse.
- Mirror: real planar reflection of the player/world is deferred (needs a framebuffer pass; AMD crash history). Mirror-in-mirror shows the opaque gel. Portal entity exit has no roll; a body straddling two portal planes is teleported per-voxel, not clipped.
- Chemistry: Phase Batch v3 is queued (emission-spectrum model, gas classics, pH indicator family, oscillating systems, luminescence, complex-ion colours, classroom demos). Also open: reverse-dissolution for supersaturation, CN- complex colours (no cyanide element), some molten metals missing from WandPalette.
- Vibration: exact-cell is permanent; the [PCDIAG] diagnostics are still in and can be removed.
- Shader two-tone voxel split under Complementary/Photon: won't fix (all mod-side levers exhausted).
- Halo additive switch: deferred pending an in-game test.
- Refactor debt: VoxelSim ~10k lines with a ~4k-line reactInner; phase() duplicates PT_MELTING/PT_BOILING thresholds. Suggested direction: tag-pair reactive-group reaction model.
- Carpet voxel entities (deployed 2026-12-19, needs in-game verify): redstone on a carpet or a carpet laid over a powder field stores grid-aligned VoxelEntity cells (exact 1/16 centres) rendered with the same billboard/colour/tint/debugQuads path as VoxelRenderer. Power is shared by RedstoneWire (per-tick memoised component BFS over dust fields + redstone entities) and mirrored in DATA_POWER; flattened entities live in the host DustBlock so its getSignal still powers adjacent mechanisms (a wire made only of carpet-block entities powers the wire but the carpet block itself cannot emit block signal). Painting on carpet: readVoxel treats empty carpet cells as 0 so rays land in the bottom cell of the carpet block. Carpet removed -> entity converts back via DustWorld.putExact on next tick. Command-erasing the host DustBlock while a carpet entity remains will recreate the field.
- Testing: no automated tests in the build (a BridgeSupport test harness lives in %TEMP%\opencode\bridgetest).

## New queue
- [IN PROGRESS - staged] Decouple voxel storage from block positions so voxels can coexist with any block (carpet, stone, ...). User chose the full rewrite over absorb/replace.
  - Constraint: one block per position is a hard Minecraft rule; the DustBlock currently IS the voxel container.
  - Source backup before starting: powdercraft-backup\src-20261218.zip (instance 674). Jar backups: powdercraft-backup\powdercraft-1.1.0.prev.jar.
  - Stage 1: introduce a VoxelOverlay SavedData (per-level map of BlockPos -> 16^3 field arrays) and route DustWorld.readVoxel/putExact through it as a fallback when a non-Dust block occupies the position. Inert until populated; no behaviour change. Verify: build + no regressions.
  - Stage 2: populate overlays on placement into blocked cells; world save/load of overlays. Verify: painted voxels persist across reload.
  - Stage 3: tick overlay fields (global server tick near players) reusing VoxelSim. Verify: overlay voxels move like normal voxels.
  - Stage 4: client sync + rendering of overlays (custom packet + renderer pass). Verify: overlays visible and updating.
  - Stage 5: undo/mining/consume reach overlays. Verify: full feature parity.
  - Each stage: build, deploy only game-closed, hash-verify, and needs an in-game check before the next.
