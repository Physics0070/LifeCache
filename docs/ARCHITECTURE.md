# Architecture

| Module | Job |
|---|---|
| `engine` | Pure Kotlin, no Android. Everything LifeCache concludes is computed here |
| `app` | Android: file adapters, OCR, GPS recording, Room, Compose screens |
| `evaluation` | Synthetic cases, baseline, benchmarks. Never shipped in the app |

## Data flow
```mermaid
flowchart TD
  IN[Picked files, calendar, foreground GPS] --> IMP[Importer: EXIF, OCR, parsers]
  IMP --> DB[(Room: artifact, signal, assertion, label)]
  DB --> REC["reconstruct(signals, assertions, excluded, labels)"]
  REC --> CLEAN[Clean track, align clocks] --> STAY[Stays] --> DUP[Copies] --> CLU[Cluster]
  CLU --> CLA[Typed claims] --> CON[Conflicts] --> EV[Events, gaps, scores] --> STO[Plan readings]
  STO --> DAY[dayReport: map and summary]
  STO --> ASK[askDays, answer]
  STO --> XR[xray, contributions, recovery]
  DB -->|fewer artifacts| WI[What-if] --> REC
  DB -->|without last import| RD[Reality Diff] --> REC
```

## Why conclusions are not stored
Only evidence, your decisions and your place names are stored. Deleting evidence therefore cannot leave a stale claim,
and an earlier version of the story can be rebuilt by leaving out later evidence. The cost is recomputation.

## Database (version 2)
`artifact` (one imported item, id from content hash) · `signal` (observations, deleted with their artifact) ·
`assertion` (your decisions and testimony) · `label` (your place names, added by migration 1 to 2).

## Graph
Claims hold the ids of supporting and contradicting signals. `xray` turns them into typed edges: SUPPORTS, CONTRADICTS,
INFERRED_FROM, OCCURRED_AT, PRECEDES. The X-Ray screen shows how each item relates to the leading reading. No graph database is used. SUPERSEDES is not implemented.

## Map
A sketch drawn from real coordinates on the phone. It has no streets and makes no network request, because the app has
no internet permission. Markers that would overlap are moved apart and joined to their true position by a line.

## Screens
`Design.kt` holds every colour, size and duration, plus LifeCore. `Today.kt`, `LifeMap.kt`, `Stream.kt`, `XRay.kt`, `Lab.kt` (experiments and
Ask), `Timeline.kt` (evidence sheet and conflicts), `MainActivity.kt` (navigation and Vault). LifeCore shows engine state; it is not a model.
Animations stop when the system animation scale is zero. `respond()` is the one place questions enter, so a future language model could
replace intent choice there without touching the engine that supplies the facts.

## Recurring events
Daily and weekly calendar repeats become separate entries with their own ids (at most 60). Rules listing several weekdays keep only the first.
