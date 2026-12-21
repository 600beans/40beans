# Settings changelog

Rollback record for config test profiles. The instance config lives outside the repo at
`<PRISM_INSTANCE>\minecraft\config\`.

## S1 - perf test profile (2026-12-20)

Which file takes effect: in singleplayer the common toml is read first, then
`powdercraft-client.properties` overrides the keys it contains at client startup (simStride,
fallStepCap, ...). `particleDelayTicks` exists only in the toml - but the prefs `tps` key
re-derives delay/passes on startup, so it was moved from 10 to 7 (passes stay 1) so the
startup TPS slider resolves to exactly delay 3 instead of overwriting S1.

| Key | Before S1 | After S1 | Revert to |
|---|---|---|---|
| simulationStride (toml + prefs simStride) | 3 | 2 | 3 |
| particleDelayTicks (toml) | 2 | 3 | 2 |
| tps (prefs; re-derives delay/passes) | 10 | 7 | 10 |
| fallStepCap (toml + prefs) | 16 | 8 | 16 |
| fallSpeedMultiplier (toml) / fallSpeed (prefs) | 2048.0 | unchanged | 2048.0 |
| liquidSpreadSpeed (toml + prefs) | 200 | unchanged | 200 |
| pressureStepInterval (toml) / pressureInterval (prefs) | 1 | unchanged | 1 |
| airStepInterval (toml) / airInterval (prefs) | 1 | unchanged | 1 |
| blockSyncIntervalTicks (toml) / syncInterval (prefs) | 1 | unchanged | 1 |
| simTickBudgetMs (toml) | 25 | unchanged | 25 |
| simMaxDeferTicks (toml) | 3 | unchanged | 3 |

Post-S1 adjustment after a feel test: `speedScale` raised 50 -> 100 (both files). With S1's
fallStepCap of 8 that gives the same effective fall distance as the earlier "perfect" set
(cap 16 at 50%). Revert to 50 if the old crawl is wanted back.

Second post-S1 adjustment: `fallSpeedMultiplier`/`fallSpeed` raised 2048 -> 4096 again (both
files). The effective per-pass cap scales with fallSpeed / 5000, so at 2048 the cap was ~3
regardless of the Fall cap slider. Revert to 2048 for the old slower feel.

## Superseded

S1 (and the two adjustments above) were superseded by a full restore of the user-verified
"perfect" set saved in `PERFECT-SETTINGS-2026-12-20.md`: stride 3, delay 2, passes 1,
fall cap 16, fall speed 2048, speed 50, tps 10. Treat S1 as historical.

## C1 - client render test profile (2026-12-20)

Which file takes effect: `powdercraft-client.properties` overrides the common toml at client
startup in singleplayer, so the properties values are the effective ones; both files were
changed to keep them consistent.

| Key | Before C1 | After C1 | Revert to |
|---|---|---|---|
| maxDrawnQuadsPerFrame (toml) / quadsPerFrame (prefs) | 200000 | 100000 | 200000 |
| maxRenderPixelsPerBlock (toml) / maxPixelsPerBlock (prefs) | 7000 | 2000 | 7000 |
| renderRefreshMs (toml) / meshRefreshMs (prefs) | 0 | unchanged | 0 |
| voxelSizePercent (prefs) | 150 | unchanged | 150 |
| qualityPreset (prefs) | 2 | unchanged | 2 |
