# LifeCache: your memories, with receipts

SNH'26 · App Development · SNH-AD-05 Personal Experience Reconstruction Engine

LifeCache is a native Android app that turns photos, screenshots, calendar entries, GPS tracks, chats,
notes and app activity into a timeline in which **every line opens its evidence**. It draws your day as places, travel and missing time. It separates what was
recorded, what is inferred, where sources disagree, and what nobody recorded. Everything runs on the device.

| Today | Memory X-Ray | What if this were wrong? | Ask |
|---|---|---|---|
| ![](docs/img/today.png) | ![](docs/img/xray.png) | ![](docs/img/whatif.png) | ![](docs/img/ask.png) |

Screenshots: Android emulator, airplane mode, invented sample data.

LifeCache is an uncertainty-aware personal experience reconstruction engine. It doesn't just tell you what happened. It shows
what supports that conclusion, what contradicts it, and what changes when the evidence changes.

## What makes it different
- **What if this were wrong?** Switch off a source and the same engine rebuilds the day. In the sample,
  ignoring chats, voice notes and photos turns "Sources disagree about Capstone Presentation" into
  "nothing shows whether it happened". Every changed claim says why. Nothing is scripted.
- **Plans are not proof.** A calendar entry never shows attendance by itself.
- **Copies are not corroboration.** A forwarded photo does not count as a second witness.
- **Clock repair.** A wrong camera clock is corrected only when geotagged photos agree on one unambiguous
  offset against GPS. The original time is kept.
- **Questions, plans and rumours prove nothing.** "Did it happen?", "it might be cancelled" and "rescheduled to 12:00" are read for what they are.
- **Each claim has its own support.** Being there, it happening, when it started and how long it lasted are separate.
- **The right event.** A message about tomorrow's class never touches today's; an unclear reference is attached to nothing.
- **Unknown stays unknown.**

- **A day that adds up.** Time at places, travelling and not recorded always equals the recorded window.
- **Plan readings.** Took place, cancelled, rescheduled, elsewhere or unknown, each with its own evidence.
- **Memory X-Ray and Reality Diff.** See which item matters most, and what a new import changed.

## Requirement matrix
| Requirement | Code (`engine/src/main/kotlin/dev/lifecache/engine`) | Check | Screen |
|---|---|---|---|
| Multimodal ingestion | `Ingest.kt`, app `Importer.kt` | `IngestTest` | Import |
| Temporal alignment | `Align.kt` | `clockSkewCorrectedAndOriginalKept` | Evidence sheet |
| Event clustering | `Cluster.kt` | `distantPlacesNeverMerge` | Ask, episodes |
| Evidence confidence | `score` in `Reconstruct.kt` | `removingSupportNeverRaisesTheScore` | Evidence sheet |
| Missing-event inference | `gaps`, `transitions` | `inferredIntervalsAreBoundedByEvidence` | Timeline |
| Statement reading, event matching | `Semantics.kt` | `SemanticsTest`, `VerifiedFailuresTest` | Evidence sheet |
| Claim-level support | `Insight.kt` | `claimsHaveSeparateSupport` | Memory X-Ray |
| Experiments | `Explain.kt` | `experimentSeparatesPresenceFromOccurrence` | What if |
| Contradictions | `Claims.kt` | `planVersusActualIsDetectedAndReversible` | Conflicts |
| Timeline reconstruction | `reconstruct`, `Query.kt` | `queryResolvesLastThursdayAndCitesEverySentence` | Timeline |

## Architecture
```mermaid
flowchart LR
  F[Photos, calendar, GPX, chat, notes] --> A[Adapters: EXIF, OCR, parsers]
  A --> DB[(Room: evidence and user decisions only)]
  DB --> R["reconstruct(evidence): pure Kotlin"]
  R --> AL[Align] --> CL[Cluster] --> CT[Claims and conflicts] --> IN[Infer gaps] --> SC[Score]
  SC --> UI[Compose: ask, timeline, evidence]
  UI -->|switch off a source| R
```
There is no backend, account or API. Conclusions are never stored; they are recomputed, so deletion cannot
leave a stale claim.

## Build
Needs JDK 17 and Android SDK 35. Set `sdk.dir` in `local.properties`, then:
```
gradlew :engine:test :app:assembleRelease
gradlew :evaluation:run --args=report
gradlew :evaluation:run --args=upgrade
gradlew :evaluation:run --args=semantics
gradlew :evaluation:run --args=robustness
```
The release build is signed with the local debug key so it can be installed for judging. It is not a Play Store key.

## Evaluation and limits
See [EVALUATION_ROBUSTNESS.md](docs/EVALUATION_ROBUSTNESS.md), [EVALUATION_SEMANTICS.md](docs/EVALUATION_SEMANTICS.md), [EVALUATION_UPGRADE.md](docs/EVALUATION_UPGRADE.md), [EVALUATION.md](docs/EVALUATION.md), [ARCHITECTURE.md](docs/ARCHITECTURE.md), [ROADMAP.md](docs/ROADMAP.md) and [ALGORITHMS.md](docs/ALGORITHMS.md), including the first design that
**lost** to the time-only baseline and the redesign that followed.
- Data is synthetic and authored with the project; it does not show real-world accuracy.
- Tested on one API 35 emulator. Not tested on a physical phone or with TalkBack.
- Voice notes are imported transcripts; LifeCache does not transcribe audio.
- Sample app activity is an imported file, not live usage history.
- The map is an offline sketch without streets. Location is recorded only while the app is open.
- With samples 10 minutes apart, dwell error averaged about 20 minutes.
- Statements are read by English patterns, not by a language model. Mixed Hindi-English is mostly left unread.
- Scrolling on the emulator had 14-28% janky frames. Android Settings measured 23% on the same emulator, so this does not show phone smoothness. Support scores are not probabilities.
- A content hash shows a file is unchanged since import, not that it is truthful.

## Disclosure
AI assistance: Claude Code (Anthropic) wrote most of the code, tests and documents under the student's direction.
Third party: Kotlin, Jetpack Compose, Room, AndroidX ExifInterface, Lifecycle and Activity (Apache 2.0);
Google ML Kit Text Recognition, bundled model (Google ML Kit terms). Sample files were generated by
`scripts/make_sample.py`.
