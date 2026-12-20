# Settings snapshot - 2026-12-20 (rollback reference)

Taken just before the performance/speed retune. Deployed jar at snapshot time:
`powdercraft-1.1.0.jar` SHA-256 `47B85956479B18BCCE832D76A63DA9FF6A08E6085125CEE05A03063B1D856E06`
(every older jar is backed up in `...\PrismLauncher\instances\674\minecraft\mods\powdercraft-backup\`).

## powdercraft-common.toml (values that differ from a fresh default)

| Key | Value |
|---|---|
| airStepInterval | 1 |
| particleDelayTicks | 2 |
| simulationStride | 1 |
| simulationPassesPerStep | 1 |
| motionPasses | 1 |
| chemistryPasses | 1 |
| blockSyncIntervalTicks | 1 |
| syncsPerTick | 1 |
| simulationRangeChunks | 0 |
| maxDustFields | 4096 |
| energyDelayTicks | 1 |
| cloneIntervalTicks | 1 |
| sprayCadence | 1 |
| renderRefreshMs | 32 |
| maxDrawnQuadsPerFrame | 200000 |
| maxRenderPixelsPerBlock | 7000 |
| pressureStepInterval | 1 |
| fallSpeedMultiplier | 2.0E9 |
| fallStepCap | 64 |
| liquidSpreadSpeed | 200 |
| streamSpeed | 1 |
| speedScale | 50 |
| motionSmoothness | 300 |

## powdercraft-client.properties

```
fallStepCap=64
sprayCadence=1
fallSpeed=2.0E9
smoothingPercent=10
syncInterval=1
maxPixelsPerBlock=7000
meshRefreshMs=32
simStride=1
air=true
syncsPerTick=1
reactionBudget=100
motionPasses=1
quadsPerFrame=200000
secondaryPercent=0
brushEmission=20
voxelSizePercent=150
liquidSpreadSpeed=200
pressureInterval=1
streamSpeed=1
qualityPreset=2
airInterval=1
tps=10
gravity=true
background=0
speedScale=50
chemistryPasses=1
```

To roll back: restore these values in both files (or copy an old jar from the backup folder).
