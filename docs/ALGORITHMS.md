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

## What the first held-out run meant
The first design's settings did not generalise. Scenarios 8-10 are now seen, so any later clustering change needs new held-out cases,
ideally written by someone other than the engine author.
