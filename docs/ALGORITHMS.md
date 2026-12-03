# Algorithms and tuning log

## Clustering (redesign)
1. Evidence is split into runs with no pause over 30 minutes.
2. Inside a run, items whose TF-IDF cosine is at least .10 join.
3. A device item with no topic of its own joins the nearest device item in time.
4. A plan joins only evidence that mentions it within 15 minutes of its span, and so may bridge runs.
5. A GPS stay joins the episode it overlaps most.
Vetoes: located members over 500 m apart, or an episode over 8 hours. Every merge stores its reason.
Cost: quadratic in the size of one run, since every pair in it is compared.

Known weakness: in one long unbroken run, a shared topic can chain a whole morning together. The sample shows this.

## Support score (not a probability)
100 x (.35 reliability + .30 corroboration + .20 time precision + .15 relevance) - penalty.
Each factor takes the best independent source; corroboration = 1 - 0.5^(n-1). Penalty is 20 per opposing
source (40 if the user rejected this side), at most 40. Inferences are capped at 60.

## Location
**Cleaning.** Drop invalid coordinates and samples worse than 100 m, sort, remove duplicate times, remove a sample only if
both reaching and leaving it needs over 70 m/s. An end sample is removed when only its own jump is impossible.
**Stays.** Grow from a sample while the next lies within 120 m (plus its stated accuracy, at most 60 m) of the running centre.
One stray sample is skipped. At least 8 minutes. A pause over 15 minutes ends it. O(n).
**Day.** Every stretch between two samples goes to exactly one of: at a place, travelling, not recorded. So
stationary + travel + unobserved = window, which a test checks. Distance is the sum of haversine lengths while travelling.
**Arrival and departure** are intervals between the neighbouring samples.
Example: samples at 08:30 (Home) and 09:30 (College) give arrival "between 08:30 and 09:30" and one hour unobserved.

## Reading statements (`Semantics.kt`)
Text is split into clauses. Ordered patterns decide, first match wins: question, indirect doubt, wish, hypothetical, suggestion,
cancellation, still on, rescheduling, not attended, intention, ongoing, scheduled, future, happened. Hedges ("might", "I heard") mark a
statement uncertain. An odd number of negators within four words reverses it. Anything unrecognised has no effect.
Example: "The presentation might be cancelled" is SPECULATION, effect CANCELLED, uncertain, so it can never read as cancelled.
Cost: a fixed set of patterns per clause. Limits: English, no sarcasm, weak on mixed Hindi-English.

## Which event is meant
Candidates share a word with the clause; a word used by one title counts more than one used by many.
score = .5 text + .4 time + .1 matching clock time + .1 matching place. time = exp(-hours apart / 24), or 1 when the stated day matches.
A stated day that differs rules a candidate out. "Happened" cannot come before the start. A runner-up within .12 makes it ambiguous:
nothing is attached and the item is listed as unclear. Cost: candidates per clause.
Example: "Tomorrow's presentation is cancelled" on the 26th matches only the entry on the 27th.

## Plan readings and claim-level support (`Insight.kt`)
Readings: OCCURRED, MAYBE_OCCURRED, NOT_OCCURRED, CANCELLED, MAYBE_CANCELLED, RESCHEDULED, ELSEWHERE, PRESENT. Each needs evidence.
Score = strength x support - 20 per opposing source (max 40). Strengths .85 to .35 are design choices. Readings can overlap.
Five separate claims per plan: scheduled, where you were, it took place, when it started, how long it lasted. Duration is never
filled from the planned length, and a rescheduled time is never an actual start.

## What-if, contributions, Reality Diff
All rerun `reconstruct` on a different evidence set. `compare` then lists each claim that changed with the count of supporting and
opposing items removed or added. Reality Diff can step through every import, because old versions are rebuilt, not stored. Contributions cost one rerun per item behind a claim.

## Tuning log
| Date | Change | Evidence |
|---|---|---|
| 2 Dec | Labels frozen before tuning, in the commit "Freeze evaluation scenarios and labels before tuning" | |
| 2 Dec | Initial tau 45, threshold .60 | Development F1 .63, below time-only .74 |
| 2 Dec | Tried treating zero text overlap as missing | Worse precision; removed |
| 2 Dec | Chose tau 30, threshold .40 | Development F1 .87, 0/10 false inferences. Highest was .89 with 1 false |
| 2 Dec | Answers no longer include other episodes that merely overlap | Development queries 5/7 to 6/7 |
| 2 Dec | Held-out run once with final settings | F1 .72, below time-only .86 |
| 2 Dec | Redesign, developed on cases 1-7 | Development F1 .97 (time-only .74); same result for topic threshold .02 to .15 |
| 2 Dec | Redesign committed, then cases 8-10 rerun as regression | F1 .97 (time-only .86), 2/13 unsupported inferences |
| 3 Dec | Upgrade 2 cases committed, then first run | 14/14 plan cases; jitter 60 m precision .38; 10,200 records 9.1 s |
| 3 Dec | Running centre and accuracy allowance for stays | Same seeds .92; fresh seeds .94. Sparse 10 min samples stay weak: .78, 20 min dwell error |
| 3 Dec | Removed repeated whole-list scans | 10,200 records 1.1 s, same results |
| 3 Dec | Later accounts now count against a cancellation; ties go to later evidence | A failing unit test |
| 3 Dec | Track break 30 to 15 min | Unobserved time was being counted as present |
| 3 Dec | Stale first GPS fix produced 13,574 km on the emulator | End samples are now checked too |

| 3 Dec | Five reported failures reproduced as red tests (commit "Reproduce five reported reasoning failures") | 6 failing tests |
| 3 Dec | Semantic layer, event matching, claim-level support | Same tests pass; sets A and B 40/40 and 30/30, by the same author |
| 3 Dec | Informal set C, first run | 11/30, 2 unsupported firm conclusions, old rules 19 |
| 3 Dec | Missing apostrophes, retractions, "no X today", "or what" | C 25/30 (now development); unseen D 22/25, 1 unsupported, old rules 15 |
| 3 Dec | Patterns compiled once | 10,200 records 4.4 s to 1.5 s |
| 3 Dec | "Where you were" uses named places when the planned room has no coordinates | Seen on the emulator |
| 3 Dec | Separate layers for LifeCore and map, and ahead-of-time compile | No measurable change in janky frames; Android Settings is the same on this emulator, so the change was reverted |
| 3 Dec | Conflict pairs about one question are shown as one group | Display only: every pair is kept, and new evidence reopens a decided group |
| 3 Dec | 300 random days, 11 rules | Two failures: bare "Is physics class cancelled", and a copy of a copy. Fixed after red tests |
| 3 Dec | 900 more days | A forwarded copy of a clock-repaired photo counted twice (3 days). Copies are now matched on original times too; 900 unseen days pass |
| 3 Dec | Weights and parts made switchable for study | All evaluation results identical before and after |
| 3 Dec | Watching recorded footage showed a later visit treated as an earlier one in What-if; a new random-day rule found a sibling | Visits are matched by shared evidence, or place and time. 121 tests and 600 unseen days pass |

## What the first held-out run meant
The first design's settings did not generalise. Scenarios 8-10 are now seen, so any later clustering change needs new held-out cases,
ideally written by someone other than the engine author.
