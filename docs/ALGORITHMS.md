# Algorithms and tuning log

## Clustering
Signals are processed in time order. Similarity is a weighted mean of time (.35), place (.25), text (.15),
entity (.15) and calendar context (.10), renormalised over available features. Time = exp(-gap/30 min),
place = exp(-distance/250 m). Time plus one other positive feature is required. A signal joins the episode
whose three strongest similarities average at least .40. Window 3 h, maximum episode 8 h.
Cost: linear in signals times open episode size; worst case quadratic inside a window.

## Support score (not a probability)
100 x (.35 reliability + .30 corroboration + .20 time precision + .15 relevance) - penalty.
Each factor takes the best independent source; corroboration = 1 - 0.5^(n-1). Penalty is 20 per opposing
source (40 if the user rejected this side), at most 40. Inferences are capped at 60.

## Tuning log
| Date | Change | Evidence |
|---|---|---|
| 2 Dec | Labels frozen in commit 8399218 before tuning | |
| 2 Dec | Initial tau 45, threshold .60 | Development F1 .63, below time-only .74 |
| 2 Dec | Tried treating zero text overlap as missing | Worse precision; removed |
| 2 Dec | Chose tau 30, threshold .40 | Development F1 .87, 0/10 false inferences. Highest was .89 with 1 false |
| 2 Dec | Answers no longer include other episodes that merely overlap | Development queries 5/7 to 6/7 |
| 2 Dec | Held-out run once with final settings | F1 .72, below time-only .86 |

## What the held-out run means
The clustering settings did not generalise: they merge too eagerly. Do not claim that multimodal clustering
beats the baseline. Scenarios 8-10 are now seen, so any later clustering change needs new held-out cases,
ideally written by someone other than the engine author.
