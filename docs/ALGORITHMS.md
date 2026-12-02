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

## Plan readings
Each calendar entry gets at most: OCCURRED, CANCELLED, RESCHEDULED (per time), ELSEWHERE, PRESENT. A reading exists only if
something supports it. Score = strength x support score of its evidence - 20 per opposing source (max 40). Strengths are
.85, .85, .75, .70, .70: design choices, not learned. Readings can overlap, so they are not normalised to 100.
GPS at the place supports only PRESENT. Your testimony is shown but never changes a score.
Work: plans x (nearby claims), so no combinations are generated.

## What-if, contributions, Reality Diff
All rerun `reconstruct` on a different evidence set. Contributions cost one rerun per item behind a claim.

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

## What the first held-out run meant
The first design's settings did not generalise. Scenarios 8-10 are now seen, so any later clustering change needs new held-out cases,
ideally written by someone other than the engine author.
