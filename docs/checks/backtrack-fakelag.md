# BacktrackA, BacktrackB, BacktrackC, BacktrackE, BacktrackF, BacktrackG, FakeLagA, FakeLagC, FakeLagD, BlinkB, BlinkD, BlinkE, BlinkF, BlinkG

Some checks named in the measurements below are gone since 2026-12-22: [removed.md](removed.md).

BacktrackA-C, FakeLagA, FakeLagC and Blink live behind `core/.../check/lag/LagChecks.java`, one class per kind of hold (`InboundHolds`,
`OutboundStalls`, `BlinkStalls`, ...; `LagLine` is what they read, `FightHolds` the holds in combat against the calm ones,
`SteadyHolds` BacktrackA's equal ones), and judge *hold episodes*, not single packets. They read every
answer to an own transaction (`PlayerContext.TransactionListener`, with its round trip), every client tick and every
attack. Only native 1.8.x clients are checked.

| Check | Cheats it targets | Fails when |
|---|---|---|
| BacktrackA | Backtrack (client sits on the server's packets, so it sees and hits the target at an old position) | the 3rd *inbound* combat hold within 20 s, beyond what 3x the player's calm hold rate gives by chance |
| BacktrackF | Smart Backtrack; Backtrack or an ack-only hold that delays only what comes after the other players' moves | the answers wait for the target's next move: later when it goes away than when it comes closer (t 3.5, 12 ms+); or the answer to the transaction written right after a tick's moves comes 28 ms+ later than the one written right before them, on more than two thirds of the ticks of a fight |
| BacktrackG | Backtrack with a constant delay that is only on while fighting, from 10 ms up | a fight's fast answers stand 9 ms+ above the calm level before it, block of 24 answers against block of 24, in 3 fights (and half of all judged fights) within 5 min, and by more than the line's own spread and slower frames explain; or 60 ms+ in 2 fights within 5 min (BacktrackD's rule, retired into G 2026-12-20) |
| FakeLagA | FakeLag, LagRange, Blink (client sits on its own packets and releases them in a burst) | the 3rd *outbound* combat hold within 20 s, beyond what 2.5x the player's calm hold rate gives by chance |
| FakeLagD | FakeLag/Blink that flushes on an own attack (LiquidBounce, Vape, Drip LagRange, HitFlick + Blink); LagRange, holding packets or putting the client to sleep; an aura in a client that froze | stall after stall ends in a burst whose only attack is in its last tick, far more often than the player's own clicking explains (binomial tail ≤ 1e-5 over the last 16 or 32 stalls); or the target comes into reach during the stalls or just before them (LagRange, TickBase of one tick), far more often than around as many ticks of the fight at any other time (chance ≤ 1e-4 over the last 64); or an attack is proven to be behind the first tick of its frame |

## Model

**Floor.** The fastest transaction round trip answered in the last 30 s. It is what the connection can do when
nothing holds packets back. Both checks abstain while the floor is above 80 ms (see Limitations).

**Inbound hold (BacktrackA).** A run of answers more than 50 ms (+ `margin`) above the floor, during which the
client's flying packets kept arriving with no gap over 110 ms, and where the hold exceeds the longest tick gap since it
began by more than one tick plus 50 ms. The uplink was undisturbed, so the delay was on the way *in*: the client held
the server's packets (transactions travel in the same stream as entity moves, so they are held with them). The tick-gap
rule removes client frame hitches: a client that stalls for H ms delays both its answers and its next flying packet by
H ms, so its "hold" exceeds its tick gap only by the line's jitter. This rule was added after a Vape Hitboxes trace
showed ~60 ms hitches with 105-110 ms tick gaps. From 2026-12-22 a combat hold must also outlast what the client's own
frames explain, see "BacktrackA and slow frames".

**Outbound hold (FakeLagA).** A gap of 150 ms to 2 s between two flying packets that ends in a burst whose
transaction answers (arriving up to 20 ms after the gap ends) are more than 150 ms (+ `margin`) above the floor. Gaps
over 2 s are freezes and belong to the timer checks (TimerB's freeze allowance). From 2026-12-23 the late answers must
also come between the ticks: all of them in one row is a game that froze, see "FakeLagA, frame hitches and lost packets".

**Combat hold.** A hold counts only if the player attacked within 1 s before it began or while it lasted.

**Why a pattern and not one hold.** A single late answer proves nothing; real connections spike. What a network does
not do is hold packets again and again, exactly while the player attacks, on a connection that otherwise answers in a
few milliseconds. A check therefore needs the 3rd combat hold within 20 s.

**Baseline: holds must be tied to fighting.** A low-ping player on bad wifi spikes all the time, fighting or not (a
legit trace from delta002: 10 ms floor, answers jumping 60-300 ms about once a second, 149 false failures in the first
version). So every hold is also counted against the player's own calm rate. Time with an attack in the last second is
combat time, the rest is calm time; holds that start out of combat are calm holds. Both counts and both times decay
with τ = 120 s. A combat hold is judged only when the player has at least 5 s of calm time and
`combat holds / combat time >= ratio x (calm holds + 1) / (calm time + 10 s)`. The prior (one hold per 10 s) keeps a
short calm without holds from making every combat hold suspicious, so the baseline is usable after 5 s instead of 10 s
(Vape Backtrack 0-100 in a 56 s trace with 6 s of calm was never judged with 10 s). Ratio: 4 for BacktrackA (3 fails
delta002 twice with the shorter calm), 3 for FakeLagA (4 loses Drip FakeLag Flush, LagRange and Vape FakeLag
Dynamic). Legit Clumsy Drop 4% (alfa, 21 Oct) holds as often in combat as out of it (ratio 1.0): 0 failures, 83
without the baseline.

**Steady holds (BacktrackA).** A cheat holds for its configured delay every time; a bad connection holds for whatever
the loss costs. When the last 6 combat holds each lasted 3+ answers and their excess differs by at most 15 ms, the
ratio is 1.5 instead of 4. Drip Backtrack also holds while the target is in range without an attack (calm holds), which
kept its ratio at 2-3 (alfa, 22 Oct: holds of 76-90 ms on a 15 ms floor). Legit bad-connection traces never show 6
steady holds in a row (their excess ranges 50-500 ms), but a line that only loses packets or whose ping jumps far can,
see "BacktrackA, heavy ticks, lost packets and jitter".

Steady holds also skip the 5 s of calm time (2026-10-29): the prior (one hold per 10 s) stands in for the calm rate, so
a player who fights from the first second with a fixed delay is judged at the 6th steady hold. Drip Backtrack 100
with vanilla-like KB (alfa, 59 s) is now confirmed after 12 s instead of 30 s (27 / 26 failures instead of 7 / 6);
Drip LagRange 302 also fails BacktrackA (40 / 39, a cheat trace). Every legit trace: still 0.

**Long holds and shared lines (BacktrackA, 2026-12-24).** The line remembers 128 attacks (before 16): a hold longer
than 16 attacks could not find the attack it began with, counted as calm and raised the player's calm rate. And with 10 s
or more of calm time a row of equal holds is now also judged by chance, against 1.5 times the calm rate, as other holds
are against 3 times theirs. A video stream or an upload on the same router fills the queue to the same depth chunk after
chunk, so its holds are equal, but it comes in calm play as often as in fights.

| Simulated, 4 seeds a setting | Before | Now |
|---|---|---|
| Legit, a stream on the same line, 20 and 100 ms, fights with calm play between: settings with a flag | 1 of 32 | 0 |
| Backtrack that opens for 70-230 ms every 3 s, fights of 3 minutes, 20 ms: runs with a BacktrackA flag | 0 of 16 | 16 |

**A fight without a pause (BacktrackA, 2026-12-26, #604).** Calm time is forgotten with τ = 120 s, so after a few minutes
of fighting, or with a pause of a few seconds now and then, less than 10 s of it was left. Equal holds were then judged by
the prior alone, which a stream passes at once. `SteadyHolds` now keeps its own count:

- **Rest** is time more than 5 s after an own attack and more than 2 s before the next fight's first one: a cheat goes on
  for a moment after the last hit, and starts as soon as a target is near. The last 120 s of rest count, however long
  ago, until new rest replaces them.
- Only holds **as long as the row's** (within 15 ms) are compared, in fights and at rest. Other holds say nothing about
  one of a fixed length.
- How often they come at rest is known from a few holds only, so the number in a fight is judged as **negative binomial**
  (chance under 0.5 % at 1.5 times the rate at rest). Little rest proves little.
- With less than 10 s of rest and no such hold in it, the prior stands in as before (Drip Backtrack 100 above), but the
  row's length must be that of more than a third of the fight's holds: among very many of any length, six in a row are
  alike by chance.

And a hold only counts when it lies more than 40 ms above the fastest answer since a second before it. A route that gets
40-50 ms longer lifts every answer to the limit, and its jitter then looked like hold after hold.

| Simulated: sessions with a BacktrackA failure | Before | Now |
|---|---|---|
| Legit, a stream on the line at 20 and 60 ms, 15 / 40 / 100 s of rest, then one fight to the 10th minute | 64 of 64 each | 0 of 320 each |
| Legit, a route that drifts by 45-50 ms, 32-52 ms, seven fights (4 lines) | 51 of 800 | 0 |
| Legit, mixed bad lines (loss 0-2 %, drift, bursts, 30-145 fps), fights with short pauses, seeds not used to choose the numbers: failed / confirmed | 31 / 13 of 8,000 | 7 / 2 |
| Backtrack that opens for 70-230 ms every 1.5 s, fights of 3 minutes: confirmed, median time | 192 of 192, 16-40 s | 192, 16-35 s |
| The same every 3 s, 5 s / 20 s before the first fight | 192 of 192, 26-47 s / 95-104 s | 191, 26-47 s / 242-260 s |

Requires more testing: a recording of a fight without a pause next to a real stream.

Every judged combat hold fails. Each failure adds `1 + min(1, excess / 200 ms)` to the buffer, each client tick
removes `decay` (0.002, so 0.04 per second), and a failure that leaves the buffer at or above `threshold` (2.5) is
confirmed. Every failure is reported.

The design (§5.B) planned BacktrackA as a reordering test (transactions answered before held entity moves). None of
the real Backtrack traces reorder: replaying them with the strict transaction brackets gives 100% legitimate hits
for every cheat, because Vape and Drip hold the transactions together with the entity moves. That is why the checks
judge timing, and why Reach cannot see these cheats (the client really had only the old position).

Idea sources: Grim's transaction-based latency handling and the "combat-correlated latency" signal from design §5.B.
Grim is GPL; ideas only, no code copied.

## Measured on the real corpus (2026-10-21, with baseline)

`failed / confirmed`; "first failure" is seconds from the start of the trace.

| Trace | Floor | BacktrackA | FakeLagA | First failure |
|---|---|---|---|---|
| legit PvP, players A and B | ~6 ms | 0 / 0 | 0 / 0 | none |
| legit, delta002 on bad wifi (spikes 60-300 ms) | ~10 ms | 0 / 0 | 0 / 0 | none |
| legit, alfa 11 min no lag; alfa hitting AFK players | low | 0 / 0 | 0 / 0 | none |
| legit, Clumsy 190-330 ms (5 traces) | 75-315 ms | not judged | not judged | none |
| Vape Backtrack, Latency 1-100 | ~6 ms | 103 / 102 | 0 | 163 s |
| Drip Backtrack, Delay 100 | ~10 ms | 17 / 16 | 0 | 18 s |
| Drip Backtrack, Delay 250 | ~10 ms | 19 / 18 | 0 | 51 s |
| Drip Backtrack, Delay 100, alfa (22 Oct, 143 s) | ~15 ms | 40 / 39 (5 / 4 before steady holds) | 0 | 25 s |
| Drip Backtrack, Delay 100, vanilla-like KB, alfa (59 s) | ~14 ms | 7 / 6 (0 before) | 0 | 30 s |
| Drip LagRange, Delay 300 | ~15 ms | 0 | 5 / 4 | 63 s |
| Drip FakeLag, Static 200, Legit mode + Flush on hit | ~9 ms | 0 | 8 / 7 | 29 s |
| Vape FakeLag, Dynamic 300 | ~8 ms | 5 / 4 | 2 / 1 | 27 s (BacktrackA) |

The baseline costs speed: a cheater is caught after enough calm time has been seen and the combat rate stands out,
typically 20-60 s into fighting instead of 5-10 s. All other corpus traces: 0 failures in both checks.

Synthetic (`LagChecksTest`): inbound and outbound holds while fighting are caught; holds before any calm time, a bad
connection that spikes in and out of combat alike, frame hitches, holds without attacks, slow connections and constant
latency are never judged. `LagTraceTest` replays the delta002 trace (over 100 combat holds, 0 failures).

## BacktrackA and slow frames (2026-12-22, #131)

**Finding.** A legit player whose game drops to 10-25 fps in fights, or stutters there, failed BacktrackA (packet
fuzzer: 8 of 1,300 vanilla connections; more than half of the simulated runs below). A 1.8.9 client answers at the start
of a frame and then runs the ticks that are due (`Minecraft.runGameLoop`), so an answer waits for its frame: up to 50 ms
at 20 fps, up to 100 ms at 10 fps, while one or two flying packets still come per frame. The wait is never longer than
the tick gap, but the rule only asked for "longer than the gap", and jitter adds to the one and takes from the other.
Calm time runs at the normal frame rate, so the calm rate did not help.

**Rule.** A combat hold counts when one of these shows that no frame explains it. `line` is the player's own calm
answers' jitter (`CalmJitter`, as in BacktrackE), 25-50 ms, and 50 ms while it is not known.

1. *A frame ran without answering.* Answers come before the ticks of their frame, so a flying packet that arrives after
   the answer was due (sent + floor) is from a frame that did not answer: a hold when it comes later than due by more
   than `line`. This needs no guess about the frame rate and holds for every client. A client that skips idle ticks
   (1.9-1.21.1) shows an earlier frame by its last tick or by an answer over 50 ms before this one: closer answers may be
   one frame's, split by the line (#376).
2. *The client's frames are short.* A Smart Backtrack of 35-50 ms can end so close to a tick that rule 1 never sees it.
   A client with frames shorter than a tick also answers in frames without a tick, well before the next flying packet
   (`AnswerFrames`: at least 2 of the last 8 answered ticks, by more than half of `line`). For such a client a hold also
   counts when it is longer than the tick gap by `line` - 25 ms, unless a tick gap over 50 ms + `line` in the last second
   shows a stutter.

A hold that a frame explains still counts for the calm rate and breaks a row of steady holds, as before, so the rule can
only fail less than the old one. O(1) per packet, a few long operations; no allocation.

| Legit simulation (4 seeds each, 15-55 ms round trip, jitter 5-20) | Runs that failed, before | Now |
|---|---|---|
| Fights at 25 / 20 / 16 / 12 / 10 fps, 60 fps between them (120 s) | 16 / 32 / 35 / 34 / 26 of 36 | 0 |
| Fights with 1 / 3 / 6 / 10 frames of 45-100 ms a second (300 s, seven fights) | 10 / 46 / 65 / 71 of 96 | 0 |
| The whole session at a steady 25 / 20 / 15 / 12 / 10 fps, jitter 5-30 (300 s) | 29 / 36 / 60 / 60 / 40 of 96 | 0 |
| Fights at 10-25 fps on a line with a jitter of 30-40 ms | 51 of 120 | 0 |
| Packet fuzzer, vanilla seeds 1-1,300 | 8 | 0 |

| Smart Backtrack, always the same hold (4 seeds, 4 lines) | Runs caught, before | Now |
|---|---|---|
| 32 / 35 ms, jitter 5 | 14 / 16 of 16 | 13 / 16 |
| 32 / 35 ms, jitter 12 | 16 / 16 of 16 | 10 / 13 |
| 40, 50, 60, 80, 150 ms, jitter 5 and 12 | all 160 | all 160 |
| 100 and 150 ms by a client that fights at 20 / 16 / 12 fps | all 192 | all 192 |

Corpus and archive: every cheat trace keeps its failures except Drip LagRange 302 (3 → 2): 4 of its 48 holds lasted only
as long as the tick gap beside them (54-112 ms at gaps of 54-102 ms), which a 10-20 fps client shows too. What the rule
gives up is the band where a hold and a slow frame look the same, below about one tick. In the worst case measured (40
runs per length) 20 / 30 / 40 / 50 ms are caught in 17 / 28 / 33 / 38 runs, 36 / 40 / 40 / 40 before, and 55 ms and more
in all. BacktrackE, F and G judge those holds as before, and the red team finds no larger hole than on the old rule.

Tests: `AnswerFramesTest`, `LagNetworkSimulationTest.backtrackATellsSlowFramesFromHeldPackets` and
`.backtrackACatchesShortHoldsAndSlowClients` (the first fails with the old rule, the second without `AnswerFrames`),
simulator `sim-legit-net-fights-12fps`, `-stutter` and `sim-bypass-smart-backtrack-16fps`, red team
`slowframes-fights` and `slowframes-stutter`.

## BacktrackA, heavy ticks, lost packets and jitter (2026-12-22)

**Heavy ticks.** The rule above dated a frame by its flying packet, but that packet leaves only when its tick has done
the work before it. On a PC that needs 20 ms per tick the second tick of a frame looked like a frame that ran without
answering, and the first like a frame without a tick: legit fights at 10-16 fps failed. Now flying packets up to 30 ms
apart (plus half of what `line` is above 25 ms) with no answer between them are one frame, which began at the first of
them; all answers of a frame come before its first tick, so an answer between two flying packets is a new frame. And a
client that ran two ticks in a frame in the last 5 s only shows a frame without a tick by an answer more than 20 ms
before its flying packet (rule 2; half of `line` otherwise, as before).

**Lost packets.** Steady holds were taken for a cheat's fixed delay because a bad line "holds for whatever the loss
costs". A lost packet costs the same every time: TCP sends it again a round trip after a later one was written, and that
one follows at once, or in the next tick if the lost one was the last of its tick, as every packet is behind a proxy that
sends each tick as one. So a row of 6 holds is no longer steady when the mean of their excess lies between the floor and
the floor + 50 ms + twice the player's usual excess (+ 3 ms), and more than half of them let go at once (all answers
within 25 ms, as everything behind a resent packet does). Such holds are judged like uneven ones again (3x the
calm rate beyond chance, 10 s of calm time). 4,447 rows of steady holds from legit lossy lines: the longest is 2.5 ms over
the bound without the 3 ms.

**Jitter alone.** When a line's ping jumps far enough, that alone brings answers more than 50 ms above the floor. The
longest of many round trips all lie near the top of the jitter, so six such holds in a row are often within 15 ms of each
other, and most of them do not let go at once. The player's other answers show such a line: jitter that begins at the
floor only reaches 50 ms above it when its middle lies more than 25 ms above it. So a row of 6 holds is not steady either
while the mean excess of the last 512 answers that were not held (9 s at three per tick) is above 25 ms.

| Legit simulation | Runs that failed, before | Now |
|---|---|---|
| Fights at 10-16 fps with ticks of 20 ms, jitter 8 and 12 | 39 of 72 | 0 |
| Fights at 10-20 fps with ticks of 10 ms, at 20 fps with 20 ms | 0 of 120 | 0 |
| 0.5 / 1 / 2 % loss behind a proxy that sends each tick as one packet, 10-60 ms round trip | 6 / 10 / 12 of 24 | 0 |
| The same with every packet on its own | 0 / 0 / 1 of 24 | 0 |
| 0.5-4 % loss, 12-144 fps, 10-75 ms round trip, up to seven fights in 300 s | not measured | 0 of 408 |
| Ping that jumps by up to 70-140 ms, one way or both, no loss, two minutes of fighting at 30-240 fps | 140 of 180 | 0 |
| The live test's four lines (0.5-3 % loss, a lost packet comes again only after three later ones), the same fight | 11 of 216 | 0 |

Ticks of 25 ms are tolerated too as long as the flying packet leaves in the first third of the tick (the player is the
first entity the client updates). At 30 ms a tick BacktrackA fails again. Not modelled: a sender that only resends after
three later packets and gets one per tick from such a proxy, which holds for up to two ticks more. Linux is no such
sender (measured on 6.18, `docs/LIVE-TEST.md`); the live test's line was one until 2026-12-23. 576 more runs at 200 to
350 ms round trip, where Linux waits a quarter round trip instead of a tick: 0 failures.

Cheats: of 504 simulated Smart Backtracks of 40-150 ms 492 are caught (496 before; every one of 50 ms and up as before),
and no hole of the red team's lag attacks moves. Real traces, failures / confirmed:

| Trace | As recorded, before | Now | After 40 s of walking, before | Now |
|---|---|---|---|---|
| Drip Backtrack 100 | 8 / 6 | 0 / 0 | 15 / 14 | 14 / 13 |
| Drip Backtrack 100, alfa | 39 / 38 | 33 / 32 | 55 / 54 | 48 / 47 |
| Drip Backtrack 100, vanilla-like KB | 27 / 26 | 27 / 26 | 30 / 29 | 30 / 29 |
| Vape FakeLag, Dynamic 300 (FakeLagC catches it) | 2 / 1 | 0 / 0 | 5 / 4 | 5 / 4 |
| Vape Backtrack 100, Drip LagRange 302, all others | | unchanged | | unchanged |

The first one starts in its fight and holds for just as long as a lost packet would on its line, so it needs the calm
time that every player on a server has had before a fight (`LagWarmup`, which `CorpusTest` replays every trace with).

Tests: `LagNetworkSimulationTest.backtrackATellsLostPacketsFromHeldPackets` (13 of 48 runs fail with the old rule),
`.backtrackATellsJitterFromHeldPackets` (17 of 18 without the jitter rule) and the heavy ticks in
`.backtrackATellsSlowFramesFromHeldPackets` (9 of 18), `LagChecksTest.holdsOfOneRoundTripAreNotSteady` and
`.holdsOfOneRoundTripAreJudgedByTheirRate`, simulator `sim-legit-net-fights-heavy-ticks`, `sim-legit-net-tcp-loss` and
`-proxy`, red team `slowframes-heavy-ticks`, `lossy-line` and `lossy-line-proxy`.

## FakeLagA and frame hitches (2026-12-23, #456)

A legit player whose PC hitches for 110-300 ms only while fighting (more players, particles and sounds) failed FakeLagA:
the stalls stand out from calm play exactly as a module's do. So did the live test's legit bots on a 30 fps client with
hitches. No margin moved.

**A freeze answers in one row.** The client answers whatever waits at the start of a frame, before that frame's ticks.
After a freeze every answer it delayed therefore comes in one row, with no flying packet in between. An outage both ways
brings the held ticks first and the late answers after them, also in one row. Packets held on the way out arrive in the
order they were written: answer, tick, answer, tick. A stall counts only if its late answers come in at least 2 rows with
a flying packet between them. An answer is late if it was due (sent + floor) more than 25 ms, and twice what this
player's answers usually take above the floor, before the stall ended. What a later slow frame delays was not due then
and does not count, so the answers can be read for 250 ms after the stall: Drip's LagRange lets its queue go in parts
about 50 ms apart. A freeze in calm play no longer raises the calm rate either.

| Legit, five-minute sessions with seven fights | Before: failed / confirmed | Now |
|---|---|---|
| Hitches of 110-500 ms, 48 lines (20-60 ms, jitter 3-20, 30-144 fps, heavy ticks, 1 % loss, 1.16.5) | 886 / 832 of 1,920 | 0 of 1,920 |
| 80 harder ones (100-600 ms, jitter 35, 2 % loss, 10-240 fps, 1.8.9 and 1.16.5) | 5,370 / 5,179 of 8,000 | 3 / 0 of 8,000 |
| 64 lossy lines without hitches (0.5-4 %, 1.8.9 and 1.16.5) | 23 / 10 of 6,400 | 16 / 8 of 6,400 |
| Legit corpus and archive over eleven worse lines | 3 / 3 of 5,368 | 3 / 2 of 5,368 |

Every real cheat trace has the same FakeLagA failures as before. Simulated FakeLag, Blink and LagRange are caught as often
on clean lines and more often on lossy ones, where a freeze in calm play no longer hides them.

A LagRange that puts the client to sleep (`sim-bypass-lagrange-sleep`, `-aura`) is judged by FakeLagD, with as many
flags as before.

## The chance of a few holds (2026-12-23, #469)

A line that loses 1-4 % of its packets stalls the uplink a few times early in a fight by chance, and FakeLagA failed. The
combat holds had to beat `ratio x calm rate` by 3 standard deviations, which says little where less than one hold is
expected: three where 0.6 are usual passed, and chance gives those one time in 43. BacktrackA and FakeLagA now take the
Poisson chance itself: fail when a connection that holds `ratio` times as often as in calm play would hold this many
times in the same time with a chance under 0.5 %. The test is stricter for few holds and looser for many, so the ratios
came down (BacktrackA 4 to 3, FakeLagA 3 to 2.5), and the prior for the calm rate counts as 5 s instead of 10. The rule
for steady holds stays (1.5x, 10 s): a Wi-Fi scan pauses a line for the same time again and again, in and out of combat
alike, and at 1x half of its fights would fail.

Five-minute sessions with seven fights, seeds not used to choose the numbers, failed / confirmed:

| FakeLagA | Before | Now |
|---|---|---|
| Legit, 64 lossy lines (0.5-4 %, 1.8.9 and 1.16.5) | 51 / 31 of 17,280 | 28 / 20 |
| Legit, jitter 5-60 ms, 0-3 % loss, 20-240 fps | 29 / 8 of 13,500 | 10 / 4 |
| Legit, hitches of 100-600 ms | 7 / 1 of 19,200 | 3 / 0 |
| FakeLag, Blink, LagRange and Backtrack, 0-2 % loss: confirmed | 4,906 | 4,925 |

| BacktrackA | Before | Now |
|---|---|---|
| The same legit lines | 4 / 0 of 16,920 | 0 |
| Backtrack on hit and in pulses, 0-2 % loss: confirmed | 581 | 597 |
| Legit, equal pauses of 160-300 ms every 1-8 s | 66 / 37 of 1,296 | the same |

Every real cheat trace is still caught. Left: 1 of 600 legit sessions on lossy lines still fails FakeLagA. Requires more
testing.

## BacktrackB

BacktrackA needs fighting and a calm baseline, so it is slow (Vape Backtrack: 165 s) and blind to a client that holds
incoming packets while it is not attacking (Slinky Blink "In", no attacks: 0 failures). BacktrackB judges the share of
time, not the link to combat. It uses BacktrackA's inbound holds (answers 50 ms+ above the floor, ticks smooth, the
hold longer than any tick gap in it, floor at most 80 ms) and adds up those of 150 ms or more that began in the last
10 s of a fight. It fails at the end of a hold when they are 3 or more, add up to 750 ms (+ `margin`), and the player's
own line would hold that much by itself less than once in 1,000 times. A failure adds `1 + min(1, hold / 200 ms)`;
buffer, decay and threshold as BacktrackA, so the second long hold is confirmed.

**What the line does by itself (`HoldChance`, 2026-12-23).** A real downlink loses a segment now and then and holds as
much while the player walks alone; a cheat holds for its delay, again and again, when a target is near. So the time out
of combat (at least 20 s, no hit or knockback in 10 s) tells how often this line holds and for how long. Held time is
divided by the hold that gives the same mean and variance, `sum(x^2) / sum(x)` over the calm holds and the fight's, and
that count is compared with the negative binomial for the calm rate: Poisson, with the rate itself only known from the
holds seen. Until 2026-12-23 it was a fixed limit, 1250 ms and 3 times the calm share. An estimate from two or three
calm holds is often a third of the truth, so lines with jitter and loss failed (a 1.21.4 bot of the live test with 80 ms
ping, unsteady, 2 % loss: 1526 ms in 8 holds, #469).

| Simulated, 5 minutes | Fixed limit | Chance |
|---|---|---|
| Legit fights on 8 lines with jitter and 2-6 % loss: sessions with a failure | 242 of 1,680 | 4 |
| ... confirmed | 139 | 1 |
| Vape Backtrack, Latency 100 (real trace) | 53 / 52 | 65 / 64 |

The Backtrack rules together catch the same cheats as before: corpus, simulator and red team are unchanged. Requires
more testing.

| Trace | Held in worst 10 s | BacktrackB | First confirmed | BacktrackA first |
|---|---|---|---|---|
| Slinky Blink In 0.5 s (no attacks) | 5262 ms | 0 since 2026-11-17 (was 18 / 17) | | never |
| Slinky Blink In 2.0 s | 9543 ms | 9 / 8 | 10 s | never |
| Vape Backtrack, Latency 1-100 | 2033 ms | 55 / 53 | 56 s | 165 s |
| Vape Backtrack, Latency 0-100 | 2434 ms | 29 / 28 | 10 s | 55 s |
| Drip Backtrack, Delay 250 | 1852 ms | 28 / 27 | 22 s | 23 s |
| Drip LagRange, Delay 302 | 1897 ms | 9 / 8 | 13 s | 14 s |
| Slinky Knockback Delay 200 / 500 ms | 2301 / 5092 ms | 6 / 5, 23 / 22 | 33 s, 6 s | |
| Vape Knockback Delay 200-250 | 2203 ms | 8 / 7 | 7 s | |
| Drip Backtrack, Delay 100 (holds 66-110 ms) | 0 | 0 | | BacktrackA catches it |
| every legit trace (corpus, velocity, autoclicker, fastbreak, noslow) | at most 1036 ms | 0 | | |

The table is from the fixed limit. Known false-positive risk: a line that gets worse just as the fight starts. Raise
`margin` (ms) if bad-wifi players flag. Short Backtrack delays (100 ms or less) stay with BacktrackA.

**Combat only (2026-11-17).** A hold is only counted when the player attacked or got knockback (`S12`) at most 10 s
before it began, or during it. Live false positives the same day: Charli walking alone (~20 ms ping, 150-400 ms
downlink holds about once a second for 4 s, 1.9 s held in 10 s: confirmed BacktrackB) and alfa standing with the
downlink held 0.8-4.8 s. Bad wifi looks exactly like Blink In, and out of combat a held downlink gains nothing.
Cost: Slinky Blink In 0.5 s while only walking is no longer caught (0 / 0); Blink In 2.0 s still is (3 / 2, the trace
has hits); every Backtrack, LagRange and Knockback Delay trace is unchanged (Vape Latency 1-100: 53 / 52 instead of
55 / 53). Both live traces are in the corpus as legit (`legit-charli-walking-downlink-holds`,
`legit-alfa-standing-downlink-lag`).

## BacktrackC

Added 2026-11-09 after the owner recorded a live cheater (india, Backtrack Delay 100, Min range 2.01, Max range
3.25; `backtrack-india-delay100-range2.01-3.25`). That Backtrack holds rarely and briefly: 17 holds in 63 s, each
one batch of transactions answered 40-105 ms above an 8 ms floor. BacktrackB needs holds of 150 ms+; Reach sees nothing
(transactions are held with the entity moves, longest hit 2.98). What gives it away is *when* it holds:

- every hold starts with a batch the server sent 3-96 ms after an attack arrived (the cheat starts holding on its hit),
  while 0 of the 227 batches sent at other times in combat were held;
- the held answers arrive 1-6 ms after the flying packet of a tick with an attack (it lets go when it hits again):
  9 of 14 held batches, against 15% of all answers in combat.

**Hit-triggered hold.** The first late answer after one in time: more than 40 ms (+ `margin`) above the floor, due (sent
plus the floor) at most 100 ms after an attack, arriving at most 10 ms after the flying packet of a tick that carried an
attack, with the ticks since it was sent at most 110 ms apart and the hold more than 20 ms longer than the longest tick
gap minus one tick (a frame hitch delays answers and ticks alike). Later answers of the same hold count for nothing.

**Its chance.** A bad line holds packets as long, and a fast clicker has a hit near both ends of most holds. So every hold
in a row of hits is also laid over the player's own clicks of the last 5 s, one tick earlier at a time: the share of the
places where hits begin and end it too is the chance that this one did by itself (2026-12-25, #604). A lost packet that
TCP sends again takes a round trip, at once or one server tick later: such a hold ends a fixed time after the server's
tick, so it may end right behind the client's tick every time. Any other hold ends anywhere in the tick, and the 10 ms
after it count as a quarter of one.

**Fails when** chance gives so many hit-triggered holds of the last 32 holds at most 10^-5 of the time (a binomial tail at
their average chance), from the 3rd on. Holds more than 120 s apart start over. Each failure adds 1.5 (threshold 2.5), so
the second within ~25 s confirms. No calm baseline is needed. At most 100 shifts over two rings per hold; no allocation.

| Trace | BacktrackC | First failure | First confirmed |
|---|---|---|---|
| india, Backtrack Delay 100, range 2.01-3.25 (63 s, 289 hits) | 3 / 2 | 40.6 s | 46.0 s |
| every other recording (all legit incl. bad wifi, Clumsy lag/drop, high ping; all cheats) | 0 | | |

**Before.** Until 2026-12-25 it failed at the 3rd hit-triggered hold in 30 s when those were 25% of all held batches. That
said nothing about how often this player hits: at 36 ms ping a packet sent again comes a little more than 40 ms late.

| Simulated legit sessions with a failure (fights of 20-100 s, 40-145 fps) | Before | Now |
|---|---|---|
| 25-70 ms, 0.3-1% of the packets lost, 720 sessions | 6 | 0 |
| 20-44 ms, 0-1% lost, a route that drifts by 40-64 ms, 2,400 sessions | 2 | 0 |

`HitHoldsTest` keeps the seeds that failed.

## BacktrackE (server-side Backtrack window, 2026-12-05)

BacktrackA-D judge *timing* and need a pattern; a single hit on an old position always got through, and Reach cannot
see it (the client really had only the old position). BacktrackE limits the advantage instead: every hit is checked
against the positions the target had inside the attacker's own ping window, and a hit that connects only on positions
the target had already left before that window is refused by `mitigation.validate-hits` (held until the tick ends,
dropped before the server sees it: no damage, no knockback, no sprint reset). Same engine as Reach/Hitbox (#229) and
walls (#233), extended to time.

**Window.** When the attack arrives, the server knows how far the client's view is held back (its oldest unanswered
own transaction against the floor round trip). The *fresh view* (`TrackedPlayer.freshView`) is every position a client
with `floor + window` latency could show: the targets written before `now - floor - window`, back 100 ms for the 1.8.9
interpolation (3 increments, the tracker moves players every 2 ticks), joined by samples at a quarter and three quarters whose radius covers the whole
segments. `window` is the player's own:

- at least 30 ms (downlink jitter);
- the player's **calm jitter** (`CalmJitter`): of the slowest round trip of each calm second (no own attack for
  3 s) in the last 60 s, the k-th slowest with k one per 10 calm seconds (at least 2), minus the floor, capped at 1 s.
  A downlink that spikes on its own (bad wifi, loss) spikes while walking too, so its window follows it; a Backtrack
  that holds only in fights does not widen it. One outage does not open it, and (since 2026-12-06, external review) a
  client that holds the server's packets while calm on purpose must do it in a tenth of its calm seconds instead of
  twice a minute;
- 200 ms while fewer than 10 calm seconds are known (fighting right after joining): benefit of the doubt for a lossy
  line (legit Clumsy Drop 4 %, delta002: one 185 ms retransmission hold in a fight). Only attacks on something the
  client was sent (a spawned player or mob) make a second a fighting one (2026-12-20): a C02 on an id the server never
  spawned is ignored by the server and no longer keeps the baseline unknown.
  Not while every answer is late (2026-12-23, #536, `LatencyTracker.stepped`): when in 3 of the last 6 s even the
  fastest answer came 60 ms or more after the floor, after a step and not a slow climb, no lost segment explains it, and
  the window is the one of a line without jitter. On a floor above 80 ms only seconds whose answers were about equally
  late count (heavy loss delays the fastest answer too, but not equally). Measured on about 800 simulated legit lines
  (loss, wifi bursts, low frame rates, a ping that drifts), every recording and the packet fuzzer: no legit hit more
  refused than before. A real step in the ping (a new route) counts as the answers it gives until the floor follows,
  at most 30 s, as it does with a known calm jitter.

**Fails when** the hit connects on the client's view (ray within reach) but on every position of the fresh view the
look misses or enters beyond reach (+ `margin`, blocks). On a floor above 80 ms (slow line, see below) only with the
stricter window. The check itself is log only (`alerts: false`, no
ban) while new; the hit is refused either way. A hit that is not held back beyond the window is never judged.
O(1) per answer, O(60) + the fresh view (at most 24 points) per attack, no allocation. A view that needs more points
(many queued updates behind a long hold) is coarsened instead of skipped (2026-12-20): first the branches become one
ball, then each segment one sample, at last everything one ball. Coarser only means more positions, so no hit is
refused for it; until then such a view returned -1 and the hit was not judged at all.

**Measured.**

| Simulator (`BacktrackWindowSimulationTest`, target strafing at 0.28 b/tick, 3 seeds) | Hits refused |
|---|---|
| Backtrack 100 / 150 / 250 / 400 ms | 0 / 411 of 1261 / 961 of 1299 / 974 of 1289 |
| FakeLag 200 / 300 ms, Blink 1.5 / 3 s | 359, 536, 89, 409 of ~1250 (320, 530, 84, 406 before 2026-12-06) |
| Backtrack 200 ms on bad wifi (window opened by calm spikes) | 30 of 1297 (23 before 2026-12-06) |
| legit: good line, bad wifi both ways, Charli downlink holds, uplink holds, 3 % loss, jitter, high ping, low fps, tab-out, freezes, wifi power save, everything | 0 |
| legit: bad wifi fighting from the first second | 36 of 2429 |
| legit: downlink frozen 0.8-4.8 s every 8 s (beyond the 1 s cap) | 77 of 1201 (69 before the stalled-answers rule) |
| legit: 5 % loss both ways | 1 of 1199 |
| legit: bad wifi both ways at a steady 20 fps (tabbed out, fighting) | 1 of 1281; over 30 seeds 14 of 12,669, at 60 fps 26 of 12,629 (seeds 1-3 lose none at 60 fps) |
| legit, same as a cheat: bad wifi / downlink holds only while fighting | 274 / 79 of ~1300 |

| Real traces | Hits refused |
|---|---|
| Vape Backtrack Latency 100 | 12 of 684 (7 before the k-th slowest calm second) |
| Drip LagRange Delay 300 / 302 | 24 of 253 / 5 of 280 |
| Vape FakeLag Dynamic 300 | 10 of 309 |
| every legit trace (corpus + 175 project traces, incl. bad wifi, Clumsy drop and lag) | 0 (`CorpusTest` asserts it) |

Most real Backtrack traces were recorded against players standing still or walking straight at the attacker, where
an old position is hardly anywhere else: the cheat gains nothing there and nothing is refused.

Known false positives (hits lost, never a ban): a legit player whose downlink stalls only in fights, or who fights from
the first second on a bad line and stalls more than 200 ms, or whose downlink freezes for more than a second; in each
case the target was not where they hit any more. Raise `margin` (blocks; 0.28 is one tick of sprinting) or disable
BacktrackE to give them the hit.

**Slow lines (floor above 80 ms, 2026-12-06, review B4).** Until now BacktrackE did not judge them: Clumsy lag on a
160-340 ms floor holds 250-650 ms in fights, and lifting the gate alone refused 88 legit hits in 4 traces
(legit-player-lag75-drop3 55, legit-player-lag-340ms 29, legit-player-02 3, legit-lag75-delta002-02 1), all but one
with the 200 ms benefit-of-the-doubt window (no calm baseline). On a slow line the window now needs:

- while the player's calm jitter is unknown (fewer than 10 calm seconds), **200 ms + 8.5 × (floor - 80 ms)**, at most
  1 s (`PlayerContext.highFloorUnknownWindowPerFloor`): continuous with the 200 ms of a normal line, so a constant
  delay just over 80 ms gains nothing. Until 2026-12-20 there was no fresh view and no verdict at all before that, so
  a cheat on a line above 80 ms (or one that held its answers 81 ms+ to fake one, while fighting from the start) was
  never judged (review). 2 × and 5 × the floor refused legit hits on Clumsy traces (legit-player-lag-340ms 2,
  legit-player-lag75-drop3 19 / 1: a retransmission held 871 ms against a 809 ms window, floor 163 ms); 8.5 per ms
  (905 ms there) refuses none;
- at least **half the floor** (`PlayerContext.highFloorWindowPerFloor`): TCP resends a lost segment after a round
  trip plus its variance, so legit holds grow with the floor. 0.25 refuses one delta002 hit (Clumsy lag 75, floor
  160 ms, calm jitter 48 ms, held 98 ms); 0.5 refuses none.

| Simulator (3 seeds, ~1250 hits each) | Hits refused (window ≥ 0.5 × floor) | Before (80 ms gate) |
|---|---|---|
| Backtrack 150 / 250 / 400 / 600 ms on a 160 ms line | 0 / 761 / 980 / 946 | 0 |
| Backtrack 300 / 600 ms on a 300 ms line | 778 / 931 | 0 |
| legit: 160 ms line with jitter 0-150 ms; 200 ms with jitter 80 | 0 | 0 |
| legit: 160 ms line, 3 % loss / bad wifi bursts; 300 ms line, 2 % loss | 5 / 3 / 10 | 7 / 0 / 4 (stalled answers) |
| legit: 160 ms line, 3 % loss, fighting from the first second | 4 (stalled answers) | 4 |

A lost segment on a slow line holds everything behind it for a round trip plus the retransmission timeout (360 ms+ at
160 ms), beyond any window that still catches a Backtrack; the gate lost such hits too, as stalled answers.

| Real traces, floor above 80 ms | Hits refused |
|---|---|
| every legit trace (Clumsy lag 75 / 150 / 340, drop 3 %, 200 ms for 25 min, delta002 and alfa on lag 75) | 0 (`CorpusTest`) |
| the same after 40 s of calm walking on a clean line first, so Clumsy starts with the first fight (the "bad line only in fights" case) | legit-player-lag-340ms 30, legit-player-lag75-drop3 5, legit-player-lag75-190ms 2 |
| cheat traces on a slow line (Vape Reach/Hitbox/KillAura on Clumsy lag 75) | 0: none of them holds the target back |

No Backtrack trace on a slow line exists yet.

**Stalled answers (2026-12-06, external review).** A client that stops answering transactions keeps every teleport
pending, so its attacks have no known attacker state and Reach/Hitbox/BacktrackE could not judge them until
BadPacketsB (10 s). Now hit validation (`mitigation.validate-hits`, with BacktrackE enabled) refuses every attack that
arrives while the oldest own transaction has waited more than 1 s beyond the floor (`PlayerContext.answersStalled`,
verdict `STALLED`), but only when nothing else can judge it: no attacker state (a teleport it never acknowledged)
or no BacktrackE window (no floor left). A judged attack keeps its own verdict, so a legit frozen downlink loses no
more than before except during teleports. The same hit loss as a legit
downlink frozen over a second (already listed below). `CorpusTest` asserts 0 such hits on legit traces; 0 on all
project traces too.

**Held answers, mobs, filler attacks (2026-12-20, external review).** An attacker-side review listed ways around the
window; each was built as a red-team attack (`docs/REDTEAM.md`) and tried against main first:

| Finding | On main | Now |
|---|---|---|
| Holding the transaction after a target's spawn (`NOT_ON_CLIENT`) or the `C06` after a teleport (`NO_ATTACKER_STATE`): every hit meanwhile unjudged | real (status counts: 86 / 63 unjudged attacks per run) | `HELD` when even a client answering within the window had answered it: judged on the fresh view (or the branches, with none), refused by hit validation; a teleport that waits less is judged from the reported position (the client answers it before any later attack) |
| A fresh view over 24 points returned -1: not judged | real (long holds with many queued moves) | coarsened to fit (branches as one ball, one sample per segment, at last one ball) |
| Mobs had no fresh view | real (Backtrack on a zombie ≥ 500 ms) | same model with the mob's box: 294 ms (20 ms line) |
| Attacks on a never-spawned id keep every second "fighting", so the calm jitter stays unknown (200 ms window) | real (294 ms at 80 ms) | only attacks on spawned targets count: 60 ms |
| A floor just over 80 ms with unknown calm jitter had no fresh view | real (≥ 500 ms) | 200 ms + 8.5 × (floor - 80 ms): 302 ms at 80 ms |
| Ack-only hold (Design 1: only the answers held, view fresh) | real, ping spoofing | unchanged: 0.69 blocks on the longest hit at hold 173 ms; above it BacktrackE. PingSpoofC/D (kernel round trip) and PingSpoofG are the defence |
| Fighting without any calm second | real | inherent: the 200 ms benefit of the doubt (294 ms with interpolation); a hold kept up 30 s becomes the floor (ping) |
| `VEHICLE`: withheld unmount answer | real, niche | unchanged (no vehicle model), `STALLED` after 1 s over the floor |

`BacktrackA-D`, `F` and `G` (timing only) now also see attacks on mobs, and none of the lag checks counts an attack on
an id the server never spawned. Corpus: 0 legit hits refused (238 traces); `SimulatorTest` baseline unchanged;
`BacktrackWindowSimulationTest`: Backtrack 400 ms on a zombie and with filler attacks refused on most hits, legit 0.

**Eye (2026-12-20, review).** The fresh ray and point distances measured from the last flying packet's position
(`self.x/y/z`) while the rest of the hit uses the client's `lastReportedPos` (`SelfState.baseX/Y/Z`: a teleport answer
does not move it). After a small setback the two differ; both now use the base.

**TCP stalls at high ping (2026-12-21, #132).** A lost segment holds everything behind it until the retransmission
(200-400 ms at a 300 ms line). On the uplink, the attack then arrives late in a burst with the ticks before it, and
its arrival put the fresh cutoff (`arrival - floor - window`) past positions the client had seen when it really sent
the hit: legit hits read as held. Two changes:

- *Uplink bursts are dated by the client's tick clock* (`C/latency/UplinkClock`, used by `HeldAnswers`). After 100 ms+
  of silence, packets less than 10 ms apart are a burst; a tick in it is dated 50 ms after the previous tick's date,
  bounded below by every burst answer's write time + floor (it cannot have been sent before the transaction reached
  the client) and by the last arrival before the silence, and never later than its arrival. Calm packets and a frame
  hitch (a late tick followed by calm ones) keep their arrival. Only a silence a TCP retransmission explains is
  dated: at most twice (floor + 200 ms, Linux's minimum retransmission timeout), a lost segment and its lost
  retransmission, and at most 1 s. A longer silence (a Blink, a freeze) keeps its arrival, as before: at a 20 ms floor
  that is 440 ms. Clients that
  skip ticks (`skipsTicks`) are never dated. The date sets the
  fresh cutoff, `HELD` and `STALLED`; floor and calm jitter stay on arrival. The date only counts while the client's
  answers vouch for it: one that still holds an answer beyond its window at the date is judged at arrival (a client
  holding its answers and leaving out ticks would otherwise earn the credit; `HeldAnswersTest`).
- *A downlink stall counts once.* A stalled downlink holds the client's view as a cheat's would; it cannot be told
  apart, so the hit is still refused by hit validation, but further failures on the same held view (same acked
  sequence at arrival) do not add to the buffer, so one stall never confirms alone.

| `BacktrackWindowSimulationTest` (3 seeds, ~1250 hits each) | Refused before | Now |
|---|---|---|
| Backtrack 100 / 150 / 250 / 400 ms; on a 160 ms line 250 / 400 / 600 ms; on a 300 ms line 300 / 600 ms | 0 / 384 / 943 / 971; 761 / 980 / 946; 778 / 931 | the same |
| Backtrack 200 ms on bad wifi | 28 | 12 |
| FakeLag 200 / 300 ms | 340 / 522 | 0 (the hits were sent on a fresh view; FakeLagA-D and BlinkD judge the hold) |
| Blink 1.5 s all held / keep-alives pass / on a 160 ms line, Blink 3 s (beyond a retransmission) | 78 / 99 / 98, 384 | the same |
| legit: bad wifi only while fighting / duels / 300 ms line, 2 % loss | 268 / 34 / 9 | 192 / 23 / 4 |
| legit: 160 ms line 3 % loss / bad wifi / fighting from the first second | 5 / 3 / 4 | 3 / 0 / 3 |
| legit: 5 % loss, 20 fps with bad wifi | 1 / 1 | 0 / 0 |
| legit: every other line | 0 | 0 |

Packet fuzzer (#63, 300 vanilla seeds): 20 failures on 11 seeds (7 confirmed, 9 on uplink stalls) → 10 on 5 seeds
(5 confirmed): 2 downlink stalls (unconfirmed) and 3 uplink stalls of 598-740 ms at 88-182 ms floors, beyond two
retransmission timeouts (the fuzzer draws 200-800 ms at any floor); `PacketFuzzTest.KNOWN` allows 5 seeds (was 11).
After main's CriticalsC/D changes (#82), `fakelag-vape-dynamic300` also loses 4 of its 22 CriticalsD flags with E's
3 fewer (adaptive strictness); it stays caught by FakeLagB/C. Live lag test (`LiveLagTest`, 300 ms ± 30, 2 % of reads held 200-400 ms, 5 min):
`LagTwinHitter6` failed 3 times (1 confirmed); its trace is in the archive
(`live-lag-029_LagTwinHitter6-20261221-144101`) and now fails once, unconfirmed (a downlink stall: the hit came
before 15 answers in the same burst). Simulator: Vape Backtrack Latency 100 11 → 8 failures, LagRange 300/302 24/5 →
17/4, Vape FakeLag Dynamic 300 11 → 8, `sim-backtrack-on-hit-300` 185 → 151, `sim-blink-2000` 73 → 69,
`sim-blink-600-every-8s` 10 → 9, `sim-fakelag-300` 176 → 0 (still caught by FakeLagA and BlinkD);
legit `sim-legit-net-300ms-loss` 5 → 1. Corpus 0 legit refused.

**Exact fresh view, hits right after catching up, lost segments (2026-12-22, #336, #132).** A red team round built
Backtracks that know this check (`flush-*`, `split-*` and `pulse-backtrack-*` in `docs/REDTEAM.md`). What changed:

- *The fresh view is the client's own model.* Until now it was the target's positions within the window, joined by
  balls. Now a second copy of the target (`TrackedPlayer.fresh`) steps through the same queue as the client's, but with
  the transactions a client answering within its window had answered by each tick: same interpolation, same branches,
  same version rules (`docs/checks/reach-hitbox.md`). It starts when an answer is first held beyond the window and ends
  when both show the same again, so a line that answers on time costs one comparison per tick. The views the copy does
  not follow (a 26.3 viewer's step queue, a hit while the answer to a spawn is held) keep the points.
- *A hit right after the client caught up is judged.* A client that answers everything just before its hit had no
  answer outstanding, so its view counted as fresh, while the target it aimed at was still on its way from the old
  position. The copy is not: it has been moving for as long as the window allows. A lost segment that has just come in
  leaves the same view, so hit validation refuses such a hit only from a client that holds more often than its line.
- *One hold tells nothing, holds in hit after hit do.* A failure is reported only when the buffer reaches the
  threshold. The first failure on a hold counts a fifth (`STALL_WEIGHT`), the same hold again after 400 ms counts fully.
  A hit on a view that is not held back passes. Before, such a hit was not judged at all, so on a good line the buffer
  never fell and the second stall of a session confirmed, however long after the first.
- *Holds that come with the fights count fully* (`C/latency/HoldRate`, `AttackResult.heldOften`). A lost segment or a
  Wi-Fi pause holds the answers as a Backtrack does; what differs is when: a line's pauses come at the same rate while
  the player walks around. Calm time gives the line's rate `r` (holds that begin beyond the window, one per 400 ms; 2
  holds in 20 s on top of what was seen, at least 0.02/s; the last 5 s before a fight are left out, as LagRange holds from
  when an opponent is near). Each hold that begins in a fight, `t` seconds of fighting
  after the one before, adds `-ln(1 - e^(-r t)) - 2`. That is -1 on average for the line itself and grows with every hold
  that comes too soon, so the sum (never below 0, a CUSUM) stays near 0 on any line, however bad, and reaches the limit
  of 10 after some 8-15 holds of a client that holds in its fights only. From there a failure counts fully, gives back
  what the failures of the last minute were discounted by, and the hits in between pass nothing. Its hits are then also
  judged on the points the target passed within the window at the hit's arrival, not only on the copy: a lag switch holds
  the client's own packets as well, so the tick the copy steps with is itself late.

| Sessions BacktrackE confirms (network simulator, 3 min with 90 s of fighting; legit 300-600 seeds, cheats 100) | A fixed limit of 12 holds a minute | `HoldRate` |
|---|---|---|
| legit, 20-80 ms lines that pause for 100-400 ms every 5-10 s | 4-12 % (30-45 % before this change) | 0 |
| legit, loss up to 4 %, 20-300 ms lines | 0 | 0 |
| Smart Backtrack 500 ms after 8 % of the hits, 20 / 80 / 150 ms line | | 96 / 73 / 72 % |
| the same after 12 % | | 100 / 99 / 100 % |
| the same after 17 % and more | | 100 % |

- *An uplink silence of up to three retransmission timeouts* (at most 1 s; the first retransmission lost as well) is
  dated by the tick clock when no silence over two of them came in the last 30 s (`UplinkClock.LONG_EVERY_SECONDS`). A
  Blink of that length repeats and keeps its arrival.

| Sessions BacktrackE confirms (network simulator, 60 seeds each; 3 min, long 30 min) | Before | Now |
|---|---|---|
| legit, 30 kinds of lines: 20-300 ms, jitter 5-40 ms, loss 0.2-4 % | 0-27 % | 0 |
| legit, long sessions on clean 20 / 40 / 80 / 160 ms lines, loss 0.03-0.1 % | 2 / 47 / 35-82 / 72-100 % | 0 |
| Backtrack, smart, from hit to hit, split or pulsed, 200 / 300 ms on 20 / 80 / 160 ms lines | 100 %, after 0-2 s of fight | 100 %, after 1-4 s |
| Backtrack / smart / split / pulsed 100 ms on a 20 ms line | 0 | 100 %, after 1-6 s |
| from hit to hit, 100 ms on a 20 ms line | 0 | 73 % |
| Backtrack that catches up right before its hits, 100 / 200 / 300 ms on a 20 ms line | 0 | 100 %, after 3-11 s |
| the same, 200 / 300 ms on 80 and 160 ms lines | 0 | 100 %, after 5-7 s |
| 100 ms on an 80 ms line, smart / pulsed / split (BacktrackA, F and G judge it too) | 0 | 30 / 60 / 6 % |
| 100 ms on a 160 ms line (inside the window) | 0 | 0 |

The price is a hold by chance in a short session. Smart Backtrack 500 ms after 12 / 17 / 25 % of the hits for 60 s of
fighting is confirmed in 87 / 99 / 100 % of the sessions on a 20 ms line, 23 / 83 / 100 % at 80 ms and 17 / 65 / 99 % at
150 ms (90 s of fighting: the table above). Before, 91-98 % at 12 %, by the rule that also confirmed up to a quarter of the lossy legit sessions and every
long one. A lag switch (the line held both ways every 1.5 s for up to the setting) is confirmed in 35 / 88 / 100 % of the
sessions at 150 / 173 / 200 ms on a 20 ms line, 33 / 85 / 100 % at 220 / 250 / 300 ms on a 150 ms line.

Packet fuzzer: 0 failures of BacktrackE on 4,800 legit connections (3,000 of 1.8.x, 1,800 of every other version; 31 of
1,300 before). Simulator: each cheat loses the first, now quiet, failures
(`backtrack-vape-latency100` 29 → 28, `lagrange-drip-delay300` 11 → 9); `lagrange-drip-delay302`,
`sim-blink-600-every-8s` and `sim-blink-both-150ms` lose E's 2-4 failures and stay caught by FakeLagA, BlinkD and
BlinkF; `sim-legit-net-300ms-loss` 1 → 0. Hit validation refuses a hit on a held
view whatever its weight here, except the ones right after catching up (above).

**Clients that skip idle ticks (2026-12-26, #469).** `STALL_WEIGHT` and `HoldRate` only ran in the ticks of a client that
sends every one. For 1.9-1.21.1 every hold therefore passed for the same one: the second lost segment of a session
counted fully, and a client that holds in its fights only was never told from its line. Such a client has no clock of
its ticks, but the age of its oldest unanswered transaction is known whenever a packet comes: a flying packet, an attack
or, while calm, an answer (a player who stands still sends nothing else). In a fight answers alone count for nothing: a
game that froze answers first and ticks then, so its late answers are over when its next tick comes, as on 1.8.9. 1.8.9
and 1.21.2+ (tick end) are unchanged.

| Sessions BacktrackE confirms (network simulator, 3 min with 90 s of fighting, 20 seeds a line) | 1.8.9 | 1.12.2 / 1.21.1 before | Now |
|---|---|---|---|
| legit, 34 lines: 20-300 ms, jitter 5-40 ms, loss 0.2-4 %, pauses of 100-400 ms every 5-10 s | 0 of 680 | 45 / 50 of 680 | 0 / 0 |
| legit, 30 min on clean 20-160 ms lines, loss 0.03-0.1 % (12 seeds) | 0 of 72 | 16 / 17 of 72 | 0 / 0 |

No Backtrack or lag switch is confirmed in fewer sessions than before, and some in more (36 settings, 720 sessions a
release: 14 / 13 more). The ones that hold now and then take as long as on 1.8.9: a lag switch of 200 ms on a 20 ms line
12 → 34 s, 1.8.9 30 s. With 400 seeds on the worst lines (300 ms, loss 0.2-4 %) 9 of 2,400 sessions of 1.12.2 are
confirmed, 2 of 1.8.9. `HeldViewTest`.

## FakeLagC

Added 2026-11-16. Vape FakeLag Dynamic 300 sends its ticks at ~12 per second for up to 15 s while its backlog grows
(transactions answered up to 7.4 s late), with no gap over 230 ms. FakeLagA needs a stall of 150 ms+ ending in a burst,
FakeLagB a floor the answers keep touching, BadPacketsB 10 s; it was only confirmed after 33 s (BacktrackA). What gives
it (and Vape Blink) away: the server's keep-alives are answered within ~8 ms the whole time. Vape lets keep-alives
through its queue so the player is not kicked.

**Why that is impossible for a vanilla client.** The server writes keep-alives and transactions in one TCP stream, so
the client reads a transaction written before a keep-alive first. It answers the keep-alive at once on its network
thread, the transaction in its next frame, before that frame's ticks. Upstream, its packets arrive in the order it
wrote them, whatever the network does. So between the keep-alive answer and the transaction answer, the only flying
packets that can arrive are the rest of the frame that was running when the transaction came in: at most 9 (a 1.8.9
frame catches up at most 10 ticks), written back to back. A lost uplink segment holds the keep-alive answer with
everything else; a frozen game answers the transaction before its catch-up ticks; an inbound hold delays the
keep-alive as much as the transaction.

**Fails when** a keep-alive is answered while an own transaction the server wrote before it is unanswered, and before
that answer at least 3 (+ `margin`) flying packets arrive, and either more than 10 or spread over 150 ms or more.
Pure ordering, no floor or timing baseline, so it works at any ping. A failure adds `1 + min(1, ticks / 20)`
(threshold 2.5), so the second confirms. State: four longs and an int; O(1) per packet, no allocation. Included in
`cancel-lagged-hits`. New: alerts and hit cancelling like FakeLagA/B, no ban (`ban-vl: 0`) until it has run live.

| Trace | FakeLagC | First confirmed | Before |
|---|---|---|---|
| Vape FakeLag Dynamic 300 | 32 / 31 | 3.6 s | BacktrackA 33 s, FakeLagA 100 s |
| Vape Blink Outgoing | 5 / 4 | 12.8 s | BlinkB 12.8 s |
| Vape Blink Bi-Directional | 9 / 8 | 11.6 s | BlinkB 11.6 s |
| every other trace (155 distinct: corpus + project traces, legit incl. high ping 200-340 ms, Clumsy lag and drop, bad wifi; all other cheats) | 0 | | |

Measured on all traces: in every legit trace at most 1 flying packet ever arrives between a keep-alive answer and the
answer to a transaction written before it (the theory allows 9). Drip, Slinky and Vape Backtrack hold keep-alives
with everything else, so FakeLagC does not see them.

Offline the traces only have the server's keep-alives (every 2 s). Live, the plugin also writes its own keep-alive at
least every 250 ms while FakeLagC is enabled (since 2026-11-16; answers are dropped before the server sees them, ~4
small packets a second per player), plus BlinkB's probes every 100 ms during a silence. So a hold that lets
keep-alives through is judged ~8 times as often as in the traces: Vape FakeLag Dynamic should confirm within a second
or two of its first hold, and a Vape Backtrack/Blink hold of 150 ms+ is seen whenever it happens instead of only when a
2 s keep-alive falls inside it.

Known false-positive risks: none measured. In theory a client mod that answers keep-alives at once but queues its game
packets for several frames (no known 1.8.9 client does).

## FakeLagD: held until an own attack (2026-12-19)

`core/.../check/lag/FlushChecks.java`, its first two signs in `AttackStalls` and `ReachStalls`. The red team's FakeLag (random holds of up to 0.9 s, released by the player's
own hit, pause after it) needs its own check: its holds are too
rare and too varied for FakeLagA's rate and BlinkD's equal lengths, and they hold the keep-alives too (no FakeLagC or
BlinkB proof).

**Signal.** A FakeLag that flushes on attack holds every own packet and sends the held ticks the moment the player
attacks, so the burst that ends its stall has one attack, in its last tick. The network does not know what a packet
holds: a lost uplink segment, a Wi-Fi stall or a late read end on a timer of their own, so the last tick of a legit
burst is a random tick of the player's own click stream. A frozen client handles the clicks made during the freeze in
the first tick it catches up, not the last (LWJGL fills the mouse buffer once per frame).

**Null hypothesis.** Only the player's clicking, no model of the line: `q(N)` is the share of fighting ticks (an own
attack within 60 ticks) that have an attack and none in the `N - 1` ticks before, counted per player over all play,
with a prior of 200 ticks at the bound `1 / N` and capped there (halved every ~20 min of fighting, so it follows the
player).

**Fails when** a stall of 100 ms or more ends in a burst (flying packets at most 20 ms apart) of 3+ ticks whose last
tick is a fighting tick and which brought at least 4 client packets before that tick, and its only attack is in its
last tick (a *hit*); the hit and `q(N)` go into a ring of the last 32 such stalls, and those or the last 16 hold 4+
hits (+ `margin`) with a binomial tail of at most 1e-5 at their average `q(N)` (since 2026-12-24; before a Poisson tail
over the last 16, which asks for about three hits more). Weight `1 + min(1, gap / 500 ms)`,
threshold 2.5. Pure order and counting, so it works at any floor, also above 80 ms.

- The 4 packets rule out TCP's own release: a lost segment is resent after three duplicate ACKs or when a later
  segment is SACKed (RACK), so an attack can release a stall only if few packets went out behind the lost one.
  `aStallTheAttackItselfReleasedIsNotJudged`: without them nothing is judged.
- Stalls that end in a burst with an attack earlier than the last tick, or none, are judged as misses; a cheat that
  sometimes flushes on its own timer only lowers its hit share.

| Traces / simulation | Judged stalls | Hits | FakeLagD |
|---|---|---|---|
| Vape HitFlick 90 + Blink | 54 | 49 | 40 / 39 |
| Drip LagRange Delay 100 / 302 | 72 / 38 | 5 / 5 | 0 (mostly 1-2 tick bursts; FakeLagB, BlinkD) |
| Slinky Blink Out 0.25 s, disable on attack | 12 | 2 | 0 (BlinkD, FakeLagA) |
| Legit corpus and archive (285 stalls; most: Clumsy lag 75 + drop 3 %: 4 of 168, lag 340 ms: 2 of 86) | 285 | 6 | 0 |
| Null calibration: 576 simulations, loss 3/5/8 %, pings 10-150 ms, random and fixed 3-10 CPS clickers | 45,118 | 1,798 | 0 (smallest tail 0.012) |
| `FlushChecksTest`: legit (clean, 3/8 % loss, Wi-Fi bursts, uplink holds 150-600 ms, freezes, 4/15 fps, fixed 3-10 CPS) | | | 0 |
| `FlushChecksTest`: FakeLag 300-600 ms released by the hit, 20/80/150 ms lines, 4 seeds | | | fails every run |

Known false-positive risks: none measured. In
theory a client that writes its attack only after a stall (no known 1.8.9 client). State: two rings of 32, 21 counts;
O(1) per tick, O(20) per attack, no allocation. New: alerts only, no ban or mitigation.

### LagRange: the target comes into reach during the stall (2026-12-22, #241)

A LagRange does not wait for a click. It holds the own packets, or puts the whole client to sleep, while a target walks
up, and lets go in the tick that shows the target in reach: on the opponent's screen the player stands still out of
reach and then hits. With a player's own clicks the attack comes a few ticks later, so the first sign misses it.

**Second sign** (`ReachStalls`). Loss, Wi-Fi and frame hitches come at any moment of a fight; a LagRange's stalls all
end as the target comes into reach, and a TickBase's all begin just after it did. The null hypothesis is the fight itself:
a stall whose burst brought `N` ticks holds that moment with the chance `q(N)`, the share of the fight's ticks with an
approach (out of reach, then in it) among it, the 4 before and the `N` after. It needs no model of the line and no floor.

- The target is the player attacked last, for 100 ticks after an attack and within 8 blocks. In reach is 2.9 blocks
  from the eye to the nearest point of its box as the client shows it at that tick (the branch model, so a held or late
  answer does not move it).
- Judged: stalls of 70 ms or more that end with 1-20 ticks at once (since 2026-12-24; before 100 ms, 2-20 ticks and
  only approaches during the stall), the last 64 of them, and the last 64 of 100 ms or more alone, so a long hold is not
  lost among a bad line's short stalls. Fails when so many of them held the moment that chance gives it at most 1 time
  in 10,000 (+ `margin`, in powers of ten); then both windows start over, so a flag (threshold 2.5) takes two failures
  from separate stalls.
- A stall within 5 ticks of the last judged one is left out: a line that hangs for a second right after one approach
  would count that approach again and again.
- **A slow computer hitches over its own hits** (particles, sounds), and the first hits follow an approach. So a stall
  after an approach is not judged when the approach can be its cause (since 2026-12-24, after a false flag in
  simulation). It is judged when the approach was in the very last tick and that one had no attack, or when it was no
  hitch: the client answered a transaction 55 ms or more after its last tick and 15 ms or more before the next, so its
  frames ran without the tick that was due; or the last tick before it came 20 ms or more ahead of the 20 a second of
  the 10 before it (TickBase Future runs its extra tick first), and a hitch only delays.
- `q(N)` follows the fight (halved every 3,000 ticks), starts from a prior of 200 ticks at 0.05 per tick, and is raised
  by a quarter for fights that run in and out more just while the line is bad. The tail is a binomial at the average
  chance, which is an upper bound when the chances differ.
- Only clients that send a packet every tick. One that skips idle ticks (1.9+) has gaps while the player stands still and
  waits for the target.

**Third sign.** Vanilla 1.8.9 handles the packets at the start of a frame, runs every tick that is due and reads the
mouse once per frame, so every click of a frame is in its *first* tick. An answer to a transaction written at `s` comes
from a frame that began after `s` + floor; counted from when the last flying packet before the answer arrived, that
proves how many ticks were due, and the flying packets after the answer are all that frame's. An attack behind the first
of them is no click: an aura or a triggerbot in a client that froze, or ticks from a queue that lets the answers pass.
Delays only shorten the proven time (as in TickBaseA/B). It needs 5 ms + the floor's own spread more than the ticks take,
200 answered transactions, and not 10 s after a silence of 500 ms+ (the vanilla timer can run slow then, client
reference M6). Only 1.8 clients: 1.7 answers inside its ticks, and 1.9+ is not verified.

| Traces / simulation | Stalls | Result |
|---|---|---|
| The corpus's and archive's legit and pending traces: does the moment come more often than by chance? | 2,171 (385 more not judged) | held it in 169, expected 428; the least likely trace 10^-0.2 (fails at 10^-4) |
| The same traces: do stalls begin within 4 ticks after an own hit? | 4,380 | 1,671, expected 1,655 |
| Hitches of 160 and 250 ms over own hits, at once or when the answer shows, 60 and 144 fps, 60-150 ms | 108 h of fights | 0 failures (before, hitches of 80 and 130 ms: 22 of 32 runs of 5 minutes flagged) |
| Random stalls laid over 66 recorded fights (76 h a setting), 0.5-40 % of the ticks, short and long bursts, also in clusters | 10 million | 0 failures, the least likely 10^-2.8 |
| TickBase of one tick, Future, 10-150 ms, at most once a second | 5 minutes with 3-4 of fighting | flagged in every run |
| LagRange of 72 ms (asleep) and 64-68 ms (holding), 20 and 80 ms | flag within 150 s of fighting | every run |
| Late attack, closest attack in those 75 (1,624 bursts, 350 attacks behind a burst's first tick) | | 62 ms short of the proof |
| Same, simulated legit clients (5,445 bursts, 166 attacks) | | 48 ms short |
| LagRange laid over 30 real fights (stalls of 100 ms+ only, 2026-12-22): 100 / 150 / 200 / 300 / 400 ms | flag after 12 / 13 / 14 / 15 / 20 | 26 / 25 / 26 / 23 / 19 of 30 fights, after 38 / 47 / 54 / 70 / 75 s of fighting |
| Vape HitFlick 90 + Blink; all other real cheat traces | | 40 / 39 as before; unchanged |

Holds that do not wait for the target are FakeLagA's and the Blink checks'. Known false-positive risks: a client whose
frame rate drops just as an opponent it already fights comes back into reach, again and again (traces: 169 of 2,171
against 428 by chance). Cost:
about 30 ns and 0.1 B a tick more on the corpus's legit traces; O(1) per tick, O(64) per stall that held the moment.

## Constant FakeLag (research, 2026-11-16)

Drip FakeLag Static 200 and Vape FakeLag Latency 300 delay every outgoing packet, keep-alives included, by a constant
amount from the first second of the trace. On the wire that is the same as a player with 200-300 ms ping: one-way delays
cannot be measured without a shared clock, and the round trip is all the server has. The one physical difference is
that the delay is only upstream and is added in the client, not on the network, so the operating system's TCP round
trip (`TCP_INFO`) stays low while the game's round trip is high. That cannot be used here: the server sits behind
BungeeCord (`bungeecord: true`), so the backend's TCP peer is the proxy, and Spigot 1.8.8's Netty 4.0.23 has no
`EpollTcpInfo`. It could only work as a plugin on the proxy. A constant delay switched on mid-fight (floor jumping from
~10 to ~210 ms in one step and back) would be visible, but no trace shows it yet.

## Ideas tried and rejected (2026-11-16)

Measured on all traces; none of them separates cheats from legit traces well enough to become a check.

- **Holds tied to the target's distance** (Slinky's and Drip's Backtrack only hold inside a range band). Drip
  Backtrack holds 7-30% of answers while the nearest player is 3-6 blocks away and ~0% under 3 blocks; Vape Backtrack
  holds at every distance (22-43%). But legit Clumsy Drop 4% holds more the closer the fight (alfa 22% under 3 blocks,
  12% beyond 12), and BacktrackA already catches Drip in 12-25 s.
- **Holds of a quantized length** (Vape Backtrack Latency 100 holds for +100 or +200 ms: 44% of its held answers sit
  100-110 ms above the floor). Legit bad wifi (delta002) has its own peak at 100-120 ms (17%), most likely Wi-Fi power
  save buffering on the access point's ~102 ms beacon. Not safe.
- **Inbound holds measured against keep-alives** (keep-alive answered at once, transaction after an inbound hold).
  Drip, Slinky and Vape Backtrack hold keep-alives together with everything else; only 1 of 206 keep-alives in the
  Vape Backtrack trace was overtaken. FakeLagC already judges the cases where they are not.
- **Where answers sit between ticks** (a FakeLag that releases its queue on the client tick glues answers to flying
  packets). Clumsy (legit lag) batches packets the same way: 27-62% of answers glued in legit high-ping traces.

Public sources read: Grim issue #1080 (Backtrack: maintainers have no Backtrack check, a commenter suggests "transaction
stale while positions continue", which is BacktrackA/B), LiquidBounce issues #5168 and #8115 (their Backtrack broke
transaction order on target switches; Grim flags that with its order checks, BadPacketsA here), Slinky's Backtrack
docs (holds all incoming packets inside a target range, optionally only while the target's hurt time is low; "Disable
on hit" for knockback), AntiFakeLag (Modrinth: burst and keep-alive timing variance, no source).

## Bad connections (2026-11-09)

The owner saw Blink flag legit players with bad internet live, although no recorded trace (all Clumsy on a good line)
shows it. Grim, the open-source reference, never flags a delayed or held stream as such: it kicks only after a
transaction stays unanswered for 60 s, flags answers out of order, and its NegativeTimer (experimental) needs the
movement clock to fall 1200 ms behind the clock the client proved with transaction answers. We kept our checks but
moved them to the same ground (ideas only, no Grim code):

- **BlinkA is log only** (`alerts: false`, `mitigate: false`, `ban-vl: 0`, old values migrated). With no proof, a 1 s+
  uplink stall with every tick and answer in the burst is exactly what TCP retransmission on a lossy uplink gives
  (Windows' retransmission timeout starts at 300 ms and doubles: two losses of the same segment stall ~1 s). Every cheat
  it caught is still caught by BlinkB or BlinkC.
- **BlinkB needs the proof 1 s or more into the silence** (was 150 ms + one round trip with the probes). A vanilla game
  that freezes catches up at most 10 ticks in its next frame, so after 1 s it can never bring the full burst; shorter
  silences can be a hitch on a bad PC or a burst of loss.
- **BlinkC needs the stalls back to back** (at most 3 s of play between them). Retransmission timeouts can repeat a
  length; they come with loss bursts, not right after each other the way a fixed-duration blink restarts.

Result on all 230 traces: legit 0 as before; Vape Blink Outgoing BlinkB 7 (was 8, its 0.79 s blink proven 169 ms in is
no longer judged), Bi-Directional 9; Slinky Out 1.95 s BlinkC 6; Slinky Both 2.95 s BlinkC 4. Lost: Vape blinks under
~1 s (they move the player less than a second's walk) and Slinky Out 1.95 s now has BlinkC only.

**2026-11-16: BlinkB's 1 s minimum is back to 150 ms.** Looking again, the 1 s minimum protected against nothing
BlinkB's other rules do not already rule out, and it cost every blink under a second:

- A lost uplink segment cannot give a proof at any length: the keep-alive answer queues behind it with the ticks
  (TCP order), so it arrives in the burst, not during the silence (`lostPacketsAndOutagesAreNotBlinkB`).
- A frame hitch (bad PC) gives a proof, but the game handles every transaction queued during the freeze at the start
  of its next frame, before all of that frame's catch-up ticks. BlinkB needs at least 2 answers to transactions sent
  before the proof sitting *between* the burst's ticks, on time; a hitch has none (`hitchesAreNotBlinkB`,
  `aHitchFollowedByLostPacketsIsNotBlinkB`, with probes at 8, 60 and 150 ms ping).
- What flagged legit players on 2026-11-09 was most likely BlinkA (it had alerts and no proof at all); it stays log
  only.

All 151 traces: legit 0 (as before). Vape Blink Outgoing BlinkB 8 (the 0.79 s blink is judged again). Live, the probes
give a proof ~100-200 ms into every blink, so Vape-style blinks (keep-alives pass) from ~0.3 s on are caught.

## BlinkB

BlinkA needs a stall of 1 s, because a lost TCP segment stalls the uplink for a few hundred milliseconds and the
burst after it looks exactly like a blink. BlinkB tells the two apart during the stall itself, from 150 ms on, by
TCP's order: the client's packets arrive in the order it wrote them, lost or not.

**Proof that the connection works.** While no flying packet has come for 100 ms, the plugin writes its own keep-alive
every 100 ms (`S00`, ids from -1 000 000 000 down; the answers are dropped before the server sees them, and stop after
10 s). The 1.8.9 client answers keep-alives on its network thread, not in a game frame. An answer to a keep-alive (or
transaction) the server sent at least 100 ms after the last flying packet arrived, received while still no flying
packet has come, proves that the client wrote no tick in that time: a tick written before the answer would have
arrived before it. So the stall is not the network. It is a frozen game, a dead player, a chunk the client has not
loaded, a slow timer, or a blink.

**Judged at the burst.** When the ticks come back, BlinkB fails if

1. the stall lasted 150 ms or more and the proving answer was sent 1 s or more into it (since 2026-11-09),
2. the burst brought at least 80% of the ticks the stall lasted (a game frozen for over 0.55 s catches up at most 10
   ticks, a dead player or one in an unloaded chunk none; the Vape freeze in `backtrack-vape-latency100` brought 1 of
   109), and
3. the game handled the server's packets between those ticks on time: 90% of the answers to transactions sent during
   the stall sit where the tick before them would have arrived one round trip after the transaction was sent (window
   -100 ms to floor + 100 ms), including at least 2 to transactions sent before the proving answer. Those reached the
   client before the proof did (TCP order downstream). A game that only hitched answers them in its first frame,
   before its catch-up ticks, so a hitch followed by a lost packet cannot pass.

A second path (two transaction answers from different frames during the stall, for a Blink that lets transactions
through) was removed on 2026-10-29 after the owner saw BlinkB flag legit players walking around. It assumed that only the
game thread answers transactions. A client that answers them off the game thread (not vanilla; possibly Lunar or
Badlion) looks exactly like it while it hitches loading chunks. No cheat trace was caught by that path.

A blink is therefore flagged in the tick its held packets arrive. It cannot be flagged earlier: while Vape holds
everything but keep-alives, the server sees the same as with a frozen game (keep-alives answered, nothing else), and a
legit player can freeze for seconds (dragging the window on Windows, a GC pause). Weight and buffer as BlinkA. A
blink that BlinkB fails is not also judged by BlinkA.

**Hit cancelling (no flag).** With `mitigation.cancel-impossible-hits` on, an attack is dropped when it arrives after
150 ms of proven silence or in the burst that ends it: the client held it back. A frozen game sends no attacks, so a
legit player loses at most the first click after a long freeze.

**Blink setback (2026-11-17).** With `mitigation.blink-setback` on (default; menu: Indstillinger, "Teleport tilbage
ved Blink"), every BlinkB, D, E or F failure (`mitigate: true`) teleports the player back to where it stood
after the last tick before the held stall, so the blink moves it nowhere. The usual setback cannot do this: the
failure is judged when the burst ends, and by then the held ticks have moved the last safe position to the blink's
end. The network thread remembers the position before every stall of 150 ms or more (O(1) per tick, no allocation);
the main thread teleports on its next tick, not after a server teleport, respawn or world change since the stall
began, never for players with `cryon.bypass`. Every failure, not only confirmed ones: each already needs BlinkB's
proof or repeated stalls, and freezes, tab-outs and lag do not fail them (see BlinkD).

**Lagged hits (no flag).** With `mitigation.cancel-lagged-hits` on (the default from 2026-12-16; an existing `config.yml` is switched on
once), an attack is dropped when the
player's BacktrackA, BacktrackB, FakeLagA or FakeLagB is confirmed (buffer at or above its threshold: a hold failed in
roughly the last minute) and the client is holding packets right now: its oldest unanswered transaction is more than
50 ms older than the floor, or the attack came in the burst that ends a FakeLag stall (`LagChecks.laggedHit`, O(1)).
Several big anticheats mitigate lag cheats (cancel or weaken hits while a hold is running) instead of only flagging;
this is our own version. Legit players never confirm these checks, so a real lag spike alone never costs a hit.

Measured (2026-10-29, all 224 traces): 0 legit hits dropped (`CorpusTest` asserts it). Hits dropped in cheat traces:

| Trace | Attacks | Dropped |
|---|---:|---:|
| Vape Backtrack, Latency 1-100 | 684 | 137 |
| Vape Backtrack, Latency 0-100 | 223 | 60 |
| Drip Backtrack, Delay 250 | 393 | 11 |
| Drip Backtrack, Delay 100 (alfa) | 691 | 5 |
| Drip FakeLag Static 200, legit flush | 438 | 95 |
| Vape FakeLag Dynamic 300 | 309 | 140 |
| Drip LagRange, Delay 100 (alfa) | 1224 | 385 |
| Drip LagRange, Delay 300 / 302 | 253 / 280 | 122 / 73 |
| Vape HitFlick 90 + Blink | 65 | 24 |

Short Drip Backtrack holds (66-110 ms) are rarely running at the moment of a hit, so few of those hits are dropped.

**BlinkA's window.** BlinkA's on-time window is mirrored (`-(floor + 100 ms)` to `+100 ms` where the tick sits one
round trip after the transaction): it only fits round trips under ~100 ms. It is kept as published; BlinkB uses the
right window and covers high ping with the proof instead of the 1 s minimum.

| Trace | BlinkB | BlinkA | Notes |
|---|---|---|---|
| Vape Blink, Outgoing only (13 stalls of 0.22-7.5 s) | 7 / 6 | 2 / 1 | the 0.79 s blink proven 169 ms into it is not judged since 2026-11-09; the 0.22, 0.30 and 0.84 s stalls had no keep-alive inside |
| Vape Blink, Bi-Directional (10 blinks of 1.1-9.4 s) | 9 / 8 | 1 / 0 | the 1.1 s one had no keep-alive inside |
| all other 119 traces: legit (high ping 200-340 ms, Clumsy lag, drop 3-4%, bad wifi), FakeLag, LagRange, Backtrack, Timer, velocity legit | 0 | 0 | no legit stall ever had a proving answer (largest lead 43 ms) |

Offline the traces only have the server's own keep-alives, every 2 s, so short blinks are often without proof. Live,
the probes give proof ~100-150 ms + one round trip into every stall. Also tried: a lead of 0 ms fails the "live" path on
3 legit traces (at high FPS a game runs many frames between ticks), a lead of 50 ms is still clean; 100 ms is kept for
a full tick of margin.

Known false-positive risks: none measured. In theory: a client whose game keeps running but skips ticks and then
replays all of them at once (no vanilla 1.8.9 behaviour); a proxy that does not keep the order of one connection.

### BlinkB: a frozen frame that answers before its ticks (2026-12-26)

A legit player who tabbed out failed BlinkB once: a 246 ms freeze, 9 transactions answered, then the ticks, with 3 more
answers among them. A frame answers what waited and then runs its ticks. A keep-alive that arrives in between is
answered at once by the network thread (the proof), and the transactions next to it wait for the next frame, which comes
right after the first: they sit between the burst's ticks, on time, like held ones.

What tells them apart is the first 9: a client that holds its packets holds those too. So the interleaved proof is void
when the game answered, before the burst, a transaction sent a tick (50 ms) or more into the silence. A hold starts
before the next tick is due, so it never lets such an answer pass. The bound on the ticks of a release (below) is
unchanged.

### BlinkB: proof of an oversized movement release (outgoing audit)

When a transaction or keep-alive answer reaches the server during the silence, TCP order proves every flying packet
in the later burst was written after the answer. The response could not have been written before the server sent
its request. Even if a frame was stalled at that point, vanilla can have at most 10 catch-up ticks per frame.
A conservative bound allows two frames in progress, two rounding ticks, and 25 ticks/s over the entire interval
from the request's server send time until the last burst packet's server arrival. A full burst larger than that bound
is another BlinkB proof, excluding server pauses. This is separate from the existing interleaved-transaction proof;
the check still gives at most one BlinkB failure per release. The necessary evidence is outbound only.

Regression: varying long movement holds with replies passing, at 20/200/300 ms modelled round-trip floors, now
confirm BlinkB; ordinary frozen frames and a hitch followed by TCP loss remain clean in the small wire model.
No change to the threshold, decay, mitigation or punishment defaults.

## BlinkD

Added 2026-11-16. Slinky's Blink holds *everything* (keep-alives too: none of the 56 holds in the Slinky traces let one
through), so BlinkB never gets a proof, and its "Maximum duration" of 0.25-0.5 s is under BlinkC's 1 s minimum. What
gives it away is the same as for BlinkC: it restarts right after each flush and every hold lasts its set duration
(Slinky Out 0.5 s: 29 holds of 497-514 ms, ~0.3-1 s of play between them).

**Fails when** a stall of 200 ms up to 1 s, whose burst brought at least 90% of the ticks it lasted, lasted the same
within 8 ms as at least 5 other such stalls in the same back-to-back chain (at most 3 s of play between one stall and
the next, all within 30 s; from 500 ms no chain, within 60 s), while the floor is at most 80 ms. Each further matching stall fails again. Weight and
buffer as BlinkA (a 0.5 s blink adds 1.25, so the second failure confirms). Own ring of 16 stalls, so short stalls never
bridge or crowd out BlinkC's chain; no allocation.

Why short stalls of one length are not the network: a lost uplink segment on a low-ping connection that keeps ticking
is resent after three later segments (fast retransmit) or after a timeout, so its stall follows the loss and the
round trip, not a timer. The legit low-ping traces show it: `fastbreak-legit-jump` (4 ms floor) has 11 back-to-back
stalls of 158-325 ms, at most 2 of them within 8 ms of another; bad wifi (delta002) and Clumsy Drop 4% (alfa, delta002)
none. Above an 80 ms floor this no longer holds: Clumsy lag 150 ms with drops gives retransmission timeouts of
375-470 ms that repeat to a few ms (`legit-player-lag75-drop3`: 17 matches in a chain), hence the floor limit, as for
the other lag checks.

**Spaced blinks (2026-12-08).** A stall of 500 ms or more needs no back-to-back chain: 5 earlier stalls of the same
length (8 ms) within 60 s are enough. The replay simulator found a blink of 0.6 s every 4 s (keep-alives let through,
standing still) that nothing caught: 3.4 s of play between holds breaks the 3 s chain, BlinkC starts at 1 s, BlinkF at
700 ms, and the held transactions give BlinkB no proof. At an 80 ms floor or less one lost uplink segment stalls for one
retransmission timeout (200 ms Linux, 300 ms Windows) plus the floor and a tick; the longest full-burst short stall in
any legit trace (corpus, simulator and all 174 project traces) is 345 ms. 500 ms+ needs the retransmission lost too,
whose doubled timeout does not repeat to 8 ms five times a minute. Measured: `sim-blink-600` 0 → 23, a 0.6 s blink
every 8 s (`sim-blink-600-every-8s`) 6, every legit trace unchanged (0).

| Trace | BlinkD | Other lag checks |
|---|---|---|
| Slinky Blink Out 0.5 s (29 holds) | 24 / 22 | 0 before |
| Slinky Blink Both 0.5 s (14 holds) | 6 / 4 | 0 before |
| Slinky Blink Out 0.25 s, disable on attack (13 holds, some cut short) | 4 / 2 | FakeLagA 9 / 8 |
| Vape HitFlick 90 + Blink | 5 / 3 | FakeLagA 16 / 15 |
| Slinky Out 1.95 s, Both 2.95 s, Vape Blink | 0 (over 1 s: BlinkC / BlinkB) | |
| every legit trace (corpus + project traces: high ping, Clumsy lag and drop, bad wifi) | 0 | |

Measured on 151 distinct traces. Legit worst case: 2 matches at 8 ms (3 at 10 ms); BlinkD needs 5. New: alerts and
setback, no ban (`ban-vl: 0`) until it has run live.

**Tabbed out or frozen (2026-11-17).** the owner saw older versions flag Blink on a player who had been out of Minecraft
for a while. A 1.8.9 game that freezes (window dragged on Windows, a heavy program in front, a GC pause) still answers
keep-alives on its network thread, answers the transactions it received at the start of its next frame, before that
frame's ticks, and catches up at most 10 ticks. `tabbingOutOrFreezingIsNotBlink` simulates freezes of 0.3-20 s, 8 times
in a row, at 8, 60 and 150 ms ping: BlinkA-D and FakeLagC 0. The older flag most likely came from BlinkB's transaction
path (removed 2026-10-29) or BlinkA with alerts (log only since 2026-11-09).

One case did flag: a client capped to a few frames per second while unfocused (Lunar/OptiFine "unfocused FPS", 2-4
FPS) stalls 250-500 ms per frame at a steady interval and brings all those ticks in each frame: BlinkD 89 failures in
20 s (`aLowFrameRateWhileUnfocusedIsNotBlink`). BlinkD now skips a stall when an answer the server sent 100 ms+ into it
arrived before the burst (BlinkB's proof): such a client answers the probes and transactions during the silence, while
a blink that holds everything, or a lost uplink segment, never lets one through. All traces unchanged (Slinky 0.25 /
0.5 s still 24 / 6 / 4).

**Above an 80 ms floor (2026-12-22).** Judged too, for stalls of the floor + 480 ms or more: longer than one lost packet
makes them on any legit trace (at most the floor + 407 ms), so what `legit-player-lag75-drop3` repeats does not count.
Always without the chain (5 earlier ones within 8 ms in 60 s), and the equal stalls must be more than random loss
gives among all recent full-burst stalls (BlinkF's table below, at least half of them): a packet lost twice repeats its
length as well when the round trip is steady, on simulated lines from 10 % loss on.

**A lost packet at 20-80 ms (2026-12-23, #455).** The live test confirmed a legit 1.12.2 player (80 ms, ±35 ms, 2 % loss):
seven stalls of 211-223 ms in a row. A sender without RACK sends a lost packet again once three later
ones have arrived, so each loss stalls the client up to a tick, three ticks and a round trip: under 200 ms next to the
server, the same 210-280 ms every time at a floor of 20-80 ms. There a stall must now last the floor + 200 ms
(`EqualStalls.ABOVE_FLOOR_MS`); up to a 20 ms floor nothing changes.

| 30 min per line, 20-90 ms, 3-40 ms jitter, 1-5 % loss | Lines with BlinkD | BlinkD before | Now |
|---|---|---|---|
| Older loss model (#455) | 21 of 42 | 571 | 0 |
| Only three later packets send a lost one again | 21 of 63 | 495 | 0 |
| The same, one packet per tick | 22 of 63 | 972 | 0 |
| Senders with RACK | 0 of 84 | 0 | 0 |

Every Blink in the corpus keeps its flags (HitFlick 5, Slinky 24 / 6 / 4).

Known false-positive risks: none measured. In theory a low-ping uplink that loses a segment every second and always
recovers in the same time to 8 ms (a link whose retransmissions all end on the minimum timeout with no jitter). Live
violations of BlinkD on players with bad internet are wanted (`violations.log`).

## BlinkE

Added 2026-11-18. The owner: a player can blink the whole way from spawn to a cell or a safezone, and can be hit and
knocked back ("boosted") many times while blinking without the attackers following. BlinkB only sees a blink that lets
keep-alives through, BlinkC/D only repeated blinks of one length, and BlinkA (one long blink with the server's packets
handled on time) is log only. BlinkE is BlinkA's signal with a stricter shape, alerts and the blink setback:

- a stall of **2 s or more** without flying packets,
- a burst bringing **90 %** of the stall's ticks (a frozen game catches up 10 per frame, so it cannot),
- **8+ answers** to transactions sent during the stall, **90 %** of them one round trip after they were sent, between
  the ticks they belong to (BlinkB's window: lag in [-100 ms, floor + 100 ms]).

Judged after BlinkB, before BlinkA; a stall BlinkE fails is not also judged by BlinkA. Weight and buffer as BlinkA: one
blink adds up to 2 (unconfirmed, threshold 2.5), the second confirms. Every failure sets the player back to where the
stall began (`mitigation.blink-setback`), so the knockback taken during the blink goes too: the server never saw the
player move while it was held, and the setback skips nothing the server sent later (not after a server teleport).

**Why 2 s and not BlinkA's 1 s.** BlinkA was made log only (2026-11-09) because one lost uplink segment holds every
later tick (TCP order) while the downlink and the ACKs on the other later uplink segments flow, which is the same burst.
That only lasts while the same segment is lost again: fast retransmit (~one round trip), then Windows' 300 ms timeout
doubling (Linux/macOS from 200 ms). Three losses of one segment stall ~1.1 s; reaching 2 s takes four. A real uplink
outage (all packets) gives no ACKs to the server, whose own retransmission timer collapses its window within a few
hundred ms, so the transactions of the rest of the outage reach the client late and fail the 90 % rule
(`anUplinkOutageThatStopsTheDownlinkIsNotBlinkE`).

| Source | BlinkE | Notes |
|---|---|---|
| Simulator Blink 3000 ms (6 seeds) | 174 | confirmed 6/6 (was BlinkA/BlinkC only) |
| Simulator legit, all 17 scenarios x 6 seeds (bad wifi, loss 3-5 %, downlink holds 0.8-4.8 s, freezes 0.3-5 s, tab-out, 200 ms ping with jitter) | 0 | |
| `oneLongBlinkThatHoldsKeepAlivesTooFailsBlinkE` (8/60/150 ms, 2.1/4/9 s) | 1 each | BlinkB 0 (no proof) |
| `tabbingOutOrFreezingIsNotBlink`, `aLowFrameRateWhileUnfocusedIsNotBlink` | 0 | |
| All 162 traces (corpus + project traces) | 0 | the traced blinks over 2 s are all BlinkB already (Vape) or hold the server's packets too (Slinky Both 2.95 s, BlinkC) |

Known false-positive risk: one uplink segment lost four times in a row while the rest of the connection works (at 5 %
random loss roughly once per couple of hours of play; real loss comes in bursts that delay the downlink too). The cost
is a setback to where the player stood 2 s earlier, which a player on such a line already sees as lag. New: alerts and
setback, no ban (`ban-vl: 0`) until it has run live; live violations on players with bad internet are wanted.

## BlinkF

Added 2026-11-18 from the owner's trace `blink-eat-alfa-03` (build260, 8 ms): Slinky Blink Both, In and Out with
changing durations. Build260 caught 3 of its 19 stalls (BlinkE). The rest fell between the checks:

- **7 Both blinks of 1.5-3.9 s**: the server's packets wait too, so every answer comes after the burst (no BlinkA/B/E),
  and no two lengths match within 10 ms (no BlinkC).
- **12 Out blinks of 0.36-3.5 s**: answers on time, but no keep-alive passes (no BlinkB proof), under 2 s (no BlinkE)
  and of changing length (no BlinkD); BlinkA logs the ones of 1 s+.

What every one of them has: a full burst (90 % of the stall's ticks, which a frozen game cannot bring) after a stall
far longer than anything a legit player at a low floor shows. Across all 163 traces, full-burst stalls of 600 ms or
more at a floor of 80 ms or less: **0 in legit traces**. The legit ones (680-850 ms) are all at 160-315 ms floors
(Clumsy lag, 200 ms ping).

BlinkF fails a full-burst stall of **700 ms** or more at a floor of **80 ms** or less when another one began within
**30 s** before it, of any length and whether the server's packets were handled on time or not. Judged after BlinkB
and BlinkE (one failure per stall), before BlinkA. Weight, buffer, setback and no ban as BlinkE.

Why 700 ms: one lost uplink segment holds the ticks behind it until it gets through. Two losses of it (fast
retransmit, then Windows' 300 ms timeout) stall ~0.45 s; a third (600 ms timeout) ~1.05 s. 700 ms needs the third
loss, twice in 30 s. The simulator's "uplink holds 150-600 ms every second" gave BlinkF 21 failures at a 600 ms minimum
and 0 at 700 ms. A real outage both ways twice in 30 s is a connection that barely plays; the cost is a setback to
where the stall began.

| Source | BlinkF | Notes |
|---|---|---|
| `blink-eat-alfa-03` (Both + Out, changing lengths) | 13 / 12 | BlinkE 3; together 16 of 19 stalls (missed: the first one, and two Out blinks of 361 / 466 ms) |
| Slinky Out 1.95 s | 12 / 11 | was BlinkA (log) + BlinkC 6 |
| Slinky Both 2.95 s | 6 / 5 | was BlinkC 4 |
| Vape Blink Outgoing / Bi-Directional | 3 / 1 | the blinks BlinkB did not take |
| Simulator Blink 1500 ms | 162 | confirmed 6/6; Blink 600 ms is under the minimum |
| All legit traces and simulator scenarios | 0 | incl. freezes 0.3-20 s, tab-out, uplink holds up to 650 ms every second |

**Above an 80 ms floor, and blinks under 700 ms (2026-12-22, #241).** BlinkF abstained above an 80 ms floor, so a Blink
of changing length under BlinkE's 2 s passed there, one a cheat can also buy itself by holding a delay from login on. At
any floor a Blink of 0.5-0.7 s of changing length passed. Both follow from what a lost uplink packet costs at a floor F
(measured on the legit traces with loss, 160-340 ms floors):

| Lost | Stall | Legit traces |
|---|---|---|
| once | F + 150-250 ms (three later segments, then a round trip) or one timeout | at most F + 407 ms |
| twice | ~2 F + 500 ms (one retransmission timeout more) | 750-850 ms at F = 163 ms |
| three times | ~4 F + 1,100 ms (the timeout doubles) | none |

- **The minimum grows with the floor**: 700 ms + 3 ms per ms of floor above 80 (910 ms at 150, 1,360 at 300), which
  stays between two and three losses at every floor.
- **Steady blinks**: a full-burst stall of F + 480 ms or more with 90 % of at least 5 answers on time (the server's
  packets came through and were handled, so the line was not down) is a packet lost at least twice. The 4th in 60 s fails.
- **More than chance**: a line that loses packets mostly loses them once. Of the last 16 full-burst stalls the long ones
  must be at least half, and so many that random loss gives them at most once in 1,000 (each long with a chance of
  15 % for steady blinks, 2 % for the ones over the minimum above an 80 ms floor). A Blink leaves no short stalls.

| Source | Before | Now |
|---|---|---|
| `blink-slinky-out-0.5s`, `sim-blink-600`, `sim-blink-600-every-8s` | BlinkF 0 / 0 / 0 (BlinkD 24 / 22 / 6) | BlinkF 26 / 25 / 11 |
| `sim-blink-random-150ms` (0.65-0.85 s, drawn) / `sim-blink-both-150ms` (0.95-1.25 s, line held both ways) | 0 / 0 | 25 / 27 |
| Every legit and pending trace among the 353 of the simulator (corpus, archive, synthetic) | 0 | 0 |
| Simulated legit lines, 90-400 ms, 0.2-10 % loss both ways, with and without uplink bursts, 784 hours | 0 | 0 |

The same step was tried for FakeLagA and FakeLagB and taken out again: on two legit Clumsy traces
(`legit-player-lag-340ms`, `legit-player-lag75-drop3`) that start after 40 s of calm FakeLagA failed 62 and 32 times (a
line that starts losing packets when the fight starts looks the same), and FakeLagB failed simulated lines at 120-250 ms
with 3-5 % loss.

**The first pair waits (2026-12-23, #461).** Two uplink stalls of 0.7-0.8 s within 30 s failed BlinkF once on a legit
1.12.2 client in the packet fuzzer (`worlds`, seed 9005404). TCP cannot tell them from a short Blink: a Wi-Fi outage of
half a second takes every retransmission in it, and the next one comes after 0.7-1.1 s. So the first failure of a series
counts in the buffer but is reported with the next one, a third stall within 30 s or another Blink failure. Reported at
once, as before: two stalls of 4 x the floor + 1,100 ms or more (more than three losses), a pair after another Blink
failure, steady blinks, and a failure that confirms. What is confirmed, and when, does not change.

- Fuzzer, 1.8.9, 4,682 seeds (156 hours): one such pair, nothing reported.
- Corpus, archive and simulator: every BlinkF count unchanged, 0 legit.
- A Blink failure sends a 1.8.9 player back to where the stall began, so a legit pair no longer does that either.

**Server pauses (2026-11-28).** the owner failed BlinkF legit on mc-test (Oracle E2.1.Micro, 1 GB with swap): "807ms
without ticks, then 17 ticks at once, 0.8s after another such stall (3 of 4 transactions on time)". A frozen game
cannot bring 17 ticks, but only 4 transactions were written in those 0.8 s: one server tick (that server writes ~4 a
tick at ~10 TPS, as its trace from the same session shows). The server itself stood still (GC, swap, CPU steal) and
then read the ticks that had waited in its socket all at once. An uplink loss would have let the server write ~32
transactions meanwhile, all answered in the burst.

The server's own transactions are timestamped on the network thread as they are encoded, one every tick. A gap of
150 ms+ between two of them, minus one tick, is a server pause (`LatencyTracker.serverPausedNanos`, also one still
running). BlinkA, E and F now judge the stall minus the pauses in it; BlinkC and D skip a stall with a pause of a tick
or more (GC pauses can repeat their length); BlinkB is unchanged (its proof is an answer read during the silence, which
a paused server cannot read). Only the server's own standstill is taken off: a 1.5 s blink over a 300 ms pause is
still 1.2 s. The detail says "server paused Xms of it" when a pause was taken off.

- `serverPausesAreNotBlinkF` (pauses of 0.7-1.3 s every 1.7 s at 8 / 35 ms): BlinkF 11 before, now 0 on BlinkA-F.
- `blinksDuringServerPausesStillFailBlinkF`: 4 of 5 (as without the pauses).
- Corpus unchanged.

Known gap: a cheat that blinks while the server's main thread lags (a lag machine) gets the lag taken off. The tick
loop lagging alone does not stop the network thread reading, so it only matters when both happen at once.

## BlinkG (Blink In)

Added 2026-11-18 from the owner's trace `BlinkSlinky22IN22` (Slinky Blink In, build with BlinkF, 8 ms floor, 95 s): 18
holds of 1.2-9.6 s in which every transaction and keep-alive waited while the ticks kept coming every 50 ms (longest
gap 112 ms). Nothing flagged until he attacked: Slinky releases the held packets on an attack, and BacktrackA/B judged
that hold (a Blink In is a Backtrack: the client looks at an older world).

**Why no Blink check saw it.** On the wire it is exactly downlink lag: the server's packets come back late, the
client's ticks are fine. Legit traces have the same (`legit-alfa-standing-downlink-lag`, Charli's walking downlink
holds, the simulator's "downlink holds 0.8-4.8 s every 8 s"), so no length, rhythm or answer pattern tells them apart,
and keep-alives are held too (no TCP-order proof like BlinkB's).

**The proof is one layer down.** When the network holds the server's packets, they have not reached the client's
machine, which acknowledges nothing: the server's kernel keeps them in the socket's send queue. When Slinky holds them,
the client's kernel received and acknowledged them at once; only the game sits on them. So the plugin reads the
kernel's TCP table (`/proc/net/tcp`, `tcp6`; Linux) every 100 ms while a player has a transaction unanswered for 400
ms or more, and calls `LagChecks.kernelAcked` when that player's send queue is empty. BlinkG fails when, at two such
samples at least 150 ms apart for the same unanswered transaction:

- it has been unanswered at least **500 ms beyond the floor** (so holds from ~0.8 s on),
- the client's ticks are still coming (last one within 150 ms: a frozen game handles nothing, ticks included),
- the floor is 80 ms or less.

The 1.8.9 client handles every received packet at the start of each frame, before that frame's ticks, so a received
transaction cannot wait half a second while ticks keep coming. One failure per hold; weight by length as the other
Blink checks. By default it only alerts and logs. `mitigate: true` drops the player's hits while a proven hold lasts (it
aims at a world it stopped updating),
and a confirmed violation cancels hits like the combat checks. No setback: Blink In does not move the player.

**Direct connections.** A proxy (BungeeCord, Velocity, TCPShield) acknowledges for the client, so the server's own
queue says nothing about the client there. The platform does not read its own table when `settings.bungeecord` is
on in spigot.yml, or for a socket from a loopback address, whose address differs from the game address (IP
forwarding), or that shares its IP with another online player's socket. Not on Windows servers (no `/proc`).

**Not behind BungeeCord/Velocity:** the proxy owns the client's socket. TCPShield Sentry Tunnel keeps the player's own
socket (`docs/NETWORK.md`).

**Measured:** traces carry no kernel samples, so BlinkG is 0 on every trace by construction; the unit tests
(`serverPacketsHeldAfterTheClientAcknowledgedThemFailBlinkG`, `downlinkLagFreezesAndShortHoldsAreNotBlinkG`) model
both sides. It requires more testing. Known false-positive risks: a proxy the detection above misses (e.g. TCPShield
without IP forwarding and only one player online); a client whose network thread is stuck for half a second while
the game runs (not seen).

## Lag audit (2026-11-18)

### Network simulator
`core/src/testFixtures/.../sim/NetworkSimulation.java` replays a 2-minute session (three fights, calm walking in
between) through a millisecond model of the link: base delay, jitter, random loss, TCP head-of-line blocking with fast
retransmit (RTT + 40-160 ms) and RTO (200-300 ms, doubling), loss bursts in each direction, Wi-Fi power save (holds in
~102 ms beacon steps), freezes, tab-out at 4 fps and low FPS (a frame answers transactions first, then runs its
ticks). `LagNetworkSimulationTest.matrix()` runs every scenario with 6 seeds and asserts:

- **Legit, 0 confirmed violations in every lag check:** good line, bad wifi both ways, long downlink holds
  (Charli/alfa style), uplink holds, 3 % and 5 % loss, 200 ms ping with 80 ms jitter, jitter 0-150, tab-out at 4 fps
  while taking hits, 15 fps, freezes, Wi-Fi power save, bad wifi from the first second, everything combined.
- **Cheats, confirmed in every seed:** Backtrack 100/150/250/400, Backtrack on hit, FakeLag 200/300, Blink 1500,
  Backtrack 200 on bad wifi.
- Not asserted (known misses): FakeLag 100, a blink under 1 s that holds the keep-alives too (from 2026-12-19
  "all held"; one that lets them through is asserted caught), and bad wifi that only happens while fighting (it is
  the same signal as a cheat).

Run one scenario with `./gradlew :core:test --tests '*LagNetworkSimulationTest*' -Dsim.debug=<name> -Dsim.seed=<n>`.

### False positives the simulator found and fixed
- **Low FPS in combat (A/B/C):** a hold was measured against the largest gap between client ticks, but the still-open
  gap since the last tick was ignored. At 4-15 fps a hold during a slow frame looked like a hold with ticks flowing.
  `maxGapSince` now includes the open gap.
- **Early-fight noise (A, FakeLagA):** a hold is now combat or calm by when it *started* (same rule as the time
  counting), calm needs 10 s (was 5), and the combat count must beat the expected count by 3 standard deviations
  (since 2026-12-23 the Poisson chance itself) unless the holds are steady.
- **BacktrackB on symmetric bad wifi:** B now has a calm baseline. It needs 20 s of calm (no hit or knockback within
  10 s); since 2026-12-23 it fails by the chance that the line holds this much by itself (see BacktrackB).

### BacktrackD (retired 2026-12-20)
Retired: BacktrackG does its job (see "BacktrackG: two fights at 60 ms+" below). The ID is never reused; an old
`checks.BacktrackD` section in config.yml is removed at startup with a log line (`CheckFileValues.REMOVED_CHECKS`).
What it did: Backtrack with a constant delay adds that delay to every transaction answer while it is on. BacktrackD kept the
fastest round trip of every second, split into fighting and calm seconds. A fight is *stepped* when the fastest round
trip of its last 5 complete seconds is 60 ms+ above the median of the calm seconds' minima (last 60 s, at least 10 s)
for 3 s in a row. The 2nd stepped fight within 5 minutes fails and is confirmed at once. A rise in fastest round trip
is not jitter (jitter raises the slow answers, not the fastest one), so bad wifi does not trip it unless the line is
worse in every second of two fights. Simulator: Backtrack 100-400 caught in every seed, also on bad wifi; 0 on every
legit scenario. Corpus: 0 on every legit trace; Drip FakeLag Static 200 with the warm-up.

### Advantage: did the held view give the hit?
(Since 2026-12-05 the fresh view uses BacktrackE's window, floor + 30 ms or the player's calm jitter, with 100 ms of
interpolation instead of 60 + 150 ms, and BacktrackE refuses such hits on floors up to 80 ms; see BacktrackE.)
Every attack now also gets a *fresh view*: where a client at its fastest round trip (+60 ms) would have seen the
target (`TrackedPlayer.freshView`, with interpolation samples). `AttackResult.heldAdvantage()` is true when the hit is
within reach on the view the client had but out of reach on the fresh view. Measured on the corpus, this is **not a
gate**: Backtrack cheat traces rarely win a measurable hit this way (Vape Latency 100: 12 of 684 hits, Drip 250: 3/393,
Drip 100: 0), while legit lag traces win more (lag-340: 43, drop3: 95). It is shown in alerts instead:

- BacktrackA-C alerts end with "N of the last 32 held hits only legal on the held view".
- A Reach/Hitbox alert on a hit made while the view was held 50 ms+ beyond the fastest round trip gets
  " + Backtrack: view held X ms, ray Y on the target's fresh position" (or "misses"). This is the "Backtrack + Reach"
  case: reach over the limit *and* a held view.

### Corpus warm-up
Calm time is now required before A, B and FakeLagA judge, and most corpus cheat traces start fighting within seconds.
`CorpusTest` therefore also replays every trace after a 40 s calm simulated prelude (`LagWarmup`), which is what a
real session looks like. Legit traces must give 0 in both runs; a cheat counts as caught in either. With the warm-up
every lag cheat caught before is caught again.

## Limitations

- **Constant delay is ping.** A cheat that adds the same delay from login on (Vape FakeLag Latency, Drip FakeLag
  Static) is indistinguishable from a player who really has that ping: the server cannot measure one-way delay.
  PingSpoofC (`pingspoof.md`) compares it with the kernel's TCP round trip on a direct connection. Reach
  still judges every hit against what the client had been sent, so the gain is limited to what real ping gives.
- **Slow connections are not judged by BacktrackA/B and FakeLagA/B.** Above an 80 ms floor, real jitter (and Clumsy)
  produces holds of hundreds of milliseconds in every fight, so a hold cannot be told apart from it. BacktrackE-H,
  FakeLagD and BlinkB-F judge at any floor (BlinkD and BlinkF since 2026-12-22).
- **Low-ping packet loss.** One real bad-wifi trace (delta002) is covered by the baseline. A Clumsy trace with Drop only
  (no Lag) is still wanted before these checks count towards punishment.
- Vape Backtrack 1-100 is first confirmed 164 s into its trace, but its first combat hold is at 157 s: the check
  needs ~7 s (3 holds) once the cheat holds while fighting. Vape Backtrack 0-100 (random delay, never steady) needs a
  calm baseline and is confirmed after 55 s.
- **Fighting from the join** (no 10 s of calm yet) is no longer judged by A, B or FakeLagA; C, D and the Blink checks
  still run. Slinky Blink In 2.0 s and Vape FakeLag Dynamic 300 are caught there only after the warm-up or by other
  checks (FakeLagC, BadPacketsB).
- BlinkD and FakeLagB can flag (unconfirmed) at 5-8 % loss.
- **Bad wifi only while fighting** is the same signal as a lag cheat and cannot be told apart.
- **Uplink credit (BacktrackE, 2026-12-21).** A tick in an uplink burst is dated by the client's tick clock, so a
  client that sends fewer ticks than time passed during a hold gets its hit dated up to the silence (at most twice
  floor + 200 ms, once in 30 s three times) too early. A 1.8 client sends a flying packet every tick, and 1.9+ clients (which may skip ticks) are never dated;
  a cheat that drops ticks to earn the credit still has to hold its uplink, which FakeLagA-D and the Blink checks
  judge on their own.

## Selective Backtrack (target moves only, 2026-12-11)

Current open-source clients (OpenMyau/Raven "BackTrack", likely Drip) hold only the target's own `S14`/`S18`/`S19`
packets while it moves away, and let transactions, keep-alives and everything else through. Every timing check
(BacktrackA-E, FakeLag, Blink) sees an honest connection. What stops it is the branch model: a transaction written
after the target's move was answered, so the client must have applied that move, and a hit on the box it left fails
ReachA/HitboxA (and is refused by hit validation).

Simulator (`NetworkSimulation.Cheat.SELECTIVE_BACKTRACK`, target strafing 3 blocks each way, attacks up to the shown
3.0 edge): 250 ms holds HitboxA 75 / ReachA 38 at 20 ms, HitboxA 80 / ReachA 44 at 80 ms; 100 ms (OpenMyau default)
only HitboxB 8. Legit on the same pattern: 0. Below ~100 ms the held box stays within the interpolation and the 0.1
border of the box the server expects, so a single hit cannot prove it; Drip Delay 250 in the corpus never gained a hit
that needed the old position (its target walked straight at the player).

## BacktrackF: answers that wait for the target's next move (2026-12-15)

`core/.../check/lag/BacktrackWaitChecks.java` pairs answers with moves, `WaitSides.java` compares them. Smart Backtrack (LiquidBounce nextgen / FDPClient, read as research)
holds every incoming packet after the player's own hits while the target moves away, and lets them all through as soon
as a move arrives that shows the target closer. BacktrackA-C abstain above an 80 ms floor and BacktrackE's window
covers a 100-150 ms hold, so on an 80 ms+ line it was not seen.

**Signal.** The transactions held with the moves are answered late when the target's next move went away and early
when it came closer. The delay of an answer then depends on a packet the server wrote *after* the transaction. TCP
delivers in order and a later packet can neither speed up nor slow down an earlier one, so no connection, at any
ping, jitter or loss, produces that; only a client that decides when to process packets by their content.

**Rule.** Every transaction written while fighting (within 1 s of a hit on the target) is paired with the first move
(`S15-S18`) of the last attacked player written after it, classified as farther or closer than the move before
(horizontal distance to the player, within 6 blocks). The answer's delay over the floor (capped at 500 ms) is compared
between "next farther" and "next closer", separately for the direction of the move before (the target's motion
carries on, so this keeps the current direction, which the 2026-12-08 attempt was confounded by, out of the
comparison). Welch t per stratum, combined (Stouffer), over an exponentially weighted window of ~600 pairs. Fails
from the 400th pair at t ≥ 3.5 (+ `margin`; 4.0 before 2026-12-23) with a mean difference of at least 8 ms. The delay is
the part that the client's ticks prove, and all pairs of 1.5 s are one cause (2026-12-25, below). A failure empties the
window; while the buffer holds it, the next one needs t ≥ 2.75 from 300 new pairs. Buffer threshold 2.5, so the second failure confirms. O(1) per packet, a ring of 128 transactions, no allocation.

| Traces | Largest t / difference | BacktrackF |
|---|---|---|
| Simulator smart Backtrack 20 / 80 / 150 ms line (chance 50 %) | 6.4 / 6.2 (20, 80 ms), 30-36 ms | 5 / 5 / 3 |
| Simulator smart Backtrack, chance 100 % | 17.9, 67 ms | 5 |
| Vape Backtrack 0-100 / Latency 100 | 7.1 / 6.0, 45 / 29 ms | 7 / 2 |
| Drip LagRange 100 (alfa) / 300 (crashed) | 5.5 / 4.9, 31 / 53 ms | 2 / 2 |
| Vape HitFlick + Blink | 6.0, 33 ms | 4 |
| Legit (corpus, archive, simulator incl. bad wifi, Clumsy 75-330 ms, loss) | t up to 6.5, difference at most 12.7 ms | 0 |

Legit play reaches high t with a small difference (`velocity-drip-legit-alfa` 6.5 at 10.7 ms, `legit-lag75-delta002-02`
5.7 at 12.7 ms): with thousands of pairs a few ms of systematic difference is significant. The size of the difference
is the rule that separates; an early version without the warm-up failed `legit-lag75-delta002-02` once at 289 pairs.

**Several opponents (2026-12-20, external review).** The move chain (last distance, direction, the transaction before
the last move) was one for the last attacked player and restarted whenever the player hit someone else, so hitting
two opponents in turn lost most pairs: red team Smart Backtrack on a 150 ms line 52 ms, against two opponents hit in
turn (`smart-backtrack-twin-150ms`) 138 ms. Now a chain is kept for each of the last 4 attacked players (every move
of theirs updates it, a pair is made only on the current target's move): 45-52 ms. Corpus 0 legit; on the real
cheat traces F keeps its confirmations (Vape Latency 100 2 → 3 failures, others ±1). Known risk: a downlink whose delay really follows the target's movement, e.g. a server that sends far
more for a player moving away; none of the traces shows it.

**High ping and TCP stalls (2026-12-21, #176).** A legit hitter at 300 ms with TCP stalls (`LiveLagTest`
`LagTwinHitter6`, 2 % of reads held 200-400 ms) failed at t 4.0 / 64 ms after 403 pairs. Two causes:

- *Direction from a frozen player.* "Farther" compared the target's distance to where the player was at each move.
  An uplink stall freezes the player's reported position while it chases its target, so the target read as moving
  away exactly while the player's answers were held with the stall. Both distances are now measured from where the
  player is now (the target's chain keeps its last position, not its distance), so the player's own movement cannot
  label a move. A Backtrack's hold follows the target's move, which is unchanged.
- *Answers of one stall are not independent.* A stall delivers its held answers together with one shared delay;
  counted as separate pairs they ran the t up by chance over a long fight. Answers less than
  5 ms apart (`BURST_MS`) now form one cluster, and the variance is cluster-robust (sum of each cluster's
  squared deviation from the stratum mean, per stratum). A Backtrack's answers that wait for different moves are
  separate clusters, so its t is kept.

Over the corpus, archive and two live lag runs (24 bots each, 60 s and 5 min): legit 0 failures (lag hitters at most
t 2.4, before 4.9). Cheat traces: Vape Backtrack Latency 100 2 → 9 failures, 0-100 7 → 6, the simulator's smart
Backtrack 20/80/150 ms 5/5/3 unchanged. Lost: Drip LagRange 100/300 (2/2) and Vape HitFlick + Blink (4). Those hold
the *uplink* (their expected checks, FakeLagA/B and BlinkD/KnockbackDisplace, still catch them); F caught them by the
frozen-position artefact that also flagged the legit hitter. O(1) per answer and move, no allocation.

**Slow frames (2026-12-22, #336).** The packet fuzzer failed 5 of 4,800 legit connections (4 vanilla, 1 of another
version) at 10-21 fps with a difference of 20-30 ms. An answer waits for its frame there, and what the player does in a
fight ties its frames to the target's steps for a while. The cause is the one of BacktrackA above, and so is the proof:
answers come before the ticks of their frame, so a client that ran a tick after the answer was due (written + floor) and
before it came sat on the packet. For each answer F now also keeps how long after it was due the client's last tick came,
and the mean of that must differ between the two sides by 6 ms (`MIN_SKIPPED_MS`). Over 3,000 fuzzer seeds, the corpus
and the archive with the limits lowered to 3 ms and t 3.5, the legit cases reach -3.5 to 3.7 ms, and every failure on a
cheat has 10.3 ms or more, so none is lost. With that proof the 20 ms are not needed any more: 12 ms.

**One cause counts once (2026-12-23, #469).** The live test's PvP bots failed on lines of 100-300 ms that lose packets,
about once a run and confirmed in every fifth, with a difference of 30-200 ms. Answers of one burst counted as one cause,
but the other side of a pair did not: a target whose own line loses a packet stands still and then makes one long move,
which is the next move of up to 17 transactions, and all of them took its direction. A few such moves decided the t. Now

- a cause is everything that shares its first pair's burst **or** its first pair's move (`closeCause`),
- each side needs 7 causes of about the same weight (`MIN_CAUSES`, Kish's effective sample size),
- the limit is t 3.5 instead of 4.0, as the t is no longer inflated.

| Traces | Before | Now |
|---|---|---|
| 4,500 simulated minutes at 60, 150 and 300 ms, both lines losing 0.5-5 % | 50 failures, 8 confirmed | 7, none confirmed |
| 278 legit sessions: the live test's bots (clean to 300 ms with 3 % loss), corpus, archive, simulator | 2, 1 confirmed | 2, none confirmed |
| Of these, real players | 0 | 0 |
| Vape Backtrack Latency 100 / 0-100 | 9 / 6 | 9 / 3 |
| Simulator smart Backtrack 20 / always / 16 fps / 80 / 150 ms | 5 / 5 / 5 / 5 / 3 | 5 / 5 / 4 / 5 / 2 |
| Red team, smart Backtrack 80 / 150 / twin 150 ms line | 33.4 / 54.9 / 31.0 ms | 33.5 / 54.9 / 32.1 ms |

**Each failure its own pairs (2026-12-23).** The live test then confirmed a legit fight at 150 ms with 1 % loss: t 3.5
after 438 pairs and 3.7 after 665. The second failure was the first one again, from a window that still held it. A
failure now empties the window, and the one that confirms it needs t 2.5 from 300 pairs of its own.

| Traces | One sliding window | Now |
|---|---|---|
| 207 legit fights of the live test's bots, 689,000 pairs (9.5 hours of hitting) | 3 fail | 3 fail, none confirmed |
| Vape Backtrack Latency 100 / 0-100 | 9 / 3 failures | 5 / 2, both confirmed |
| Simulator smart Backtrack 20 / always / 16 fps / 80 / 150 ms | 5 / 5 / 4 / 5 / 2 | 3 / 3 / 3 / 3 / 2, all confirmed |

A t of 2.5 from an empty window comes up in one of 12 legit fights (17 of 207), so alone it proves nothing: it only counts
right after a failure at 3.5, which one in 70 has.

Every cheat is still confirmed. Tried and dropped then: one pair per burst (fewer pairs, but three times the false failures on
the simulated lines), one pair per move (loses the smart Backtrack), blocks of 250-2,000 ms (no better).

**Only what the client's ticks prove, and a loss is one cause (2026-12-25, #604).** The live test confirmed two legit
fights at 150 ms with 1 % loss (#469). To measure how often chance does that, the answers of a recorded fight are paired
with moves 4-80 s away from them: both keep their own rhythm, and no link is left. Two things made chance too likely:

- *A stall on the way up counted as waiting.* The delay is now how long after the answer was due a tick still came in an
  earlier burst (packets more than 5 ms apart). A line that holds the client's packets holds its ticks too, and a slow
  frame sends its ticks with the answers; both give 0. The separate 6 ms of ticks are not needed any more.
- *One lost packet delays answers for about a second*, on the player's line and on the target's, over several bursts and
  moves. A cause is now everything within 1.5 s (`CAUSE_MS`).

| | Before | Now |
|---|---|---|
| Legit bot fights with 1 % loss, 29 million shifted pairs: fail | 21 | 7 |
| Of these, how often a second failure follows within 1,000 pairs | 2.6 % | 0.15 % |
| 900 simulated legit sessions of 5 minutes, 60-300 ms, 0.5-5 % loss: fail | 2 | 0 |
| Simulated smart Backtrack at 20-150 ms, 0-1 % loss, 120 sessions: confirmed | 44 | 48 |
| Vape Backtrack Latency 100 / 0-100 (failures) | 5 / 2 | 2 / 0 |

The 56 s of Vape 0-100 hold too few causes: its t is 2.9 at the end. That Backtrack holds at random instead of waiting for
the target's next move, which is the other Backtrack checks' job.

### BacktrackF's second rule: only what comes after the moves is held (2026-12-22, #336)

`core/.../check/lag/SplitHold.java`, owned by `BacktrackWaitChecks`, same buffer. The server writes a transaction at the start of its tick and one more
right after the tick's entity moves (`OutboundBridge.schedulePostTransaction`), 0-15 ms later. A client that lets the
first through at once and holds the second (with the moves before it, or only its answer) keeps its ping: the floor,
the calm jitter and BacktrackE's window follow the fast answers.

**Signal.** Both come through the same TCP stream milliseconds apart and are answered in the first frame that has them.
So the second answer comes with the first, or one frame later when a frame began between the two. Jitter, loss and Wi-Fi
delay the first as much: TCP delivers in order.

**Rule.** While fighting (2 s after an own attack), a pair is late when the second answer comes more than 28 ms
(+ `margin`) after the first, loses more to it than the two were written apart, and the first did not come with a
client tick (5 ms) unless another tick came well between them. Late counts +1, on time -2, on time with a tick -1,
never below 0; the rule fails at 15 and starts over, and two failures confirm. Pairs written more than 24 ms apart are not judged. O(1) per move, answer and
tick, no allocation.

**Why these conditions.** A client at 60, 40 or 20 fps runs in step with the server's 20 ticks: its frames can begin
between the two transactions in every tick for minutes. The packet fuzzer found this at exactly 20 fps with the first
version of the rule (25 ms, no tick condition: 1 of 300 seeds). Below 40 fps, a frame of `T` ms begins between packets
`g` ms apart in `g` of `T` ticks and costs `T - g`, so with `T - g > g` at most half of the pairs are late; at 20 fps in
step, the answers come with the client's ticks.

| Measured | Failures | Highest evidence (fails at 15) |
|---|---|---|
| Packet fuzzer, 5,000 seeds (1.8.x and every other version), 2.9 million pairs | 0 | 5 |
| Legit simulator lines, 10-144 fps, 20-300 ms, jitter up to 80 ms, loss up to 4 % | 0 | 7 |
| Legit corpus and archive | 0 | - |
| Only the answers held 25 / 40 ms+ after the moves (`ackhold-split`), 40 and 80 ms lines | caught in 4 / 5 of 5 seeds | |
| Moves and answers held 50-200 ms, transactions before them passed, 20 / 40 ms lines | caught in 5 of 5 seeds | |
| The same on an 80 ms line | caught in 5 of 5 seeds from 52-75 ms | |

**Ticks that are not sent (2026-12-26, #469).** A 1.9-1.21.1 client sends nothing in an idle tick, so a player who stands
still at 20 fps shows late pairs without a tick, just as a hold does (`filled` seed 6001948; at 20 fps in step with the
server up to 27 of 40 simulated sessions of 5 minutes were confirmed). Its frames answer in one go what came since the
last one: the second answer comes with the first one of the next tick, 35-125 ms after its own first. For a client that
skips idle ticks such a pair counts only while the ticks it does send (a position every 20th at least, and its attacks)
show shorter frames: three in a row that did not come with an answer, or one more than 28 ms after the last answer.
Each speaks for five pairs. Otherwise the pair takes one back when the wait is one frame of a tick's length, as a pair with
its tick does, and nothing when it is longer. A tick next to the first answer explains a wait of one tick, no longer one: the
next tick may not have been sent.

| Simulated sessions with a failure | Before | Now |
|---|---|---|
| legit, 1.12.2, 20 fps in step, 5 min, a tenth, half or all of the time standing still, uplink jitter 5-25 ms (960) | 308, 212 confirmed | 5, none confirmed |
| Moves and answers held 50-200 ms, transactions before them passed; 1.12.2 moving, clicking or at a sword's pace while standing still (2,592 sessions of 3 min: confirmed) | 2,499 | 2,500 |

Known false positives: none known; a client whose frames are in step with the server's ticks and whose own ticks fall
between two answers more than 28 ms apart would be one. Registered for every client version. Alerts and log only (no ban, no mitigation).

## BacktrackG: a small step in fight after fight (2026-12-19)

`core/.../check/lag/BacktrackStepChecks.java` files the answers, `StepFights.java` judges. A Backtrack of 20-50 ms at low ping was caught by nothing:
BacktrackD needs a 60 ms step, BacktrackA-C see no hold (the delay is constant, not a hold episode), BacktrackE's
window is wider than the delay and BacktrackF needs a hold that follows the target.

**Signal.** The fastest answers are the line's floor plus what the client adds; jitter, loss and Wi-Fi only ever make the
other answers slower. A constant Backtrack raises the fastest by its delay exactly while fighting. One fight
proves nothing (a route can change), but the same step in fight after fight, and not out of combat between them, is the
cheat switching on and off.

**Rule (since 2026-12-23, #440).** Equally many answers are compared, and the line's own spread sets the limit.

- *Blocks.* Answers are read in blocks of 24: fighting (sent within 1 s after an own hit) or calm (more than 3 s after
  one). A block's level is the mean of its 3rd and 5th fastest answer. The calm level is the median of the last 32 calm
  blocks (at least 10, none older than 180 s) when the fight starts, and a fight's step is the median of its blocks
  above that.
- *Left out:* answers behind a client freeze over 150 ms, and answers that arrive in one burst (15 ms) though they were
  written over 100 ms or more: a lost segment holds everything behind it.
- *Slower frames.* An answer waits for the client's next frame, and so does the client's tick, but a Backtrack does not
  touch the ticks. Evenly spread waits of up to F ms have a variance of F²/12, so what the spread of the ticks' arrival
  grew by from calm to the fight gives the frame, and half of it (at most 50 ms) is added to the limit. The answers' own
  spread counts instead for a client too still to send ticks, and beside them only where both more than doubled: a
  Backtrack that lets everything pass now and then spreads the answers, never the ticks.
- *A line that moves.* A ping that wanders over some seconds lifts every block of a fight alike, so the blocks are not
  independent and their number proves less than it seems. The calm play after a fight shows where the line went: when
  the next fight starts, the last one is measured from the middle between the calm level before and after it, and
  0.2 times the move squared, divided by the number of fights, is added to the squared standard error. A rise is read
  from the lower quartile of the calm blocks since the fight and is at most 4 standard deviations of the calm blocks,
  so a Backtrack that holds on after the fight does not pass as a line that moved.
- *Frames as long as a tick.* At about 20 fps the answers of a whole fight can wait alike for their frame, and the calm
  blocks may happen to stray less. From 3 blocks beyond the first of each fight, the blocks' own spread within the
  fights counts where it is wider than the calm one, up to twice its standard deviation: a hold that lets go within a
  fight spreads them more.
- *Frames of exactly a tick (2026-12-25, #595).* VSync holds a game too heavy for 30 fps at 20, in step with the server's
  20 ticks: every answer then comes with a tick and those of a whole fight wait alike, up to 50 ms, while the ticks stay
  even. The client answers keep-alives on its network thread, not in a frame (`KeepAliveLine`: the middle one of the fight
  above that of the calm play, less one standard error). So a fight in which under 25 % of the answered ticks had their
  answer in an earlier frame counts only as far as its keep-alives rose too, and 50 ms less when there were too few
  (`StepFight.framesLastTicks`). The other way round, a lift the keep-alives share is no frame's, at any frame rate: the
  allowance for slower frames is at most what the answers rose above the keep-alives.
- *FakeLag* flushes its own packets every few ticks, which spreads ticks and answers alike. It shows by ticks that
  arrive together with an answer between them (a slow frame answers everything before its first tick) in 14 %+ of the
  fight's ticks and at most 4 % of the calm ones; such a fight gets no allowance for frames or lost segments.
- *Fails* when a fight's step is 9 ms (+ `margin`) or more, it is at least the 3rd such fight and half of those within
  5 min, and the median of all their blocks (6+) stands above the larger of 9 ms + 1 standard error and 5 standard
  errors, plus the frames' part. Or when it is the 2nd fight within 5 min 60 ms+ (and 5 standard errors) above its own
  calm level.

O(1) per answer and tick, a sort of 24 per block and of at most 144 per fight, no allocation.

| Simulator, 2026-12-23, sessions with a failure | before | with the moving line and the fights' own spread |
|---|---|---|
| Legit, ping that moves 10-40 ms each way over 2-40 s, 2,880 sessions of 300 s | 190 | 13 |
| Legit, always 18-22 fps, fights of some seconds, 10,800 sessions of 130 s | 11 | 4 |

Backtrack of 10-100 ms, pulsed and on hit, is caught as much as before.

| Simulator, 2026-12-25, six lines of 2-200 ms with jitter 0.5-30 ms: sessions with a failure | before | with keep-alives |
|---|---|---|
| Legit, 144 fps and exactly 20 in fights | 348 of 360 | 0 |
| Legit, always exactly 20 fps, with hitches | 3 of 360 | 0 |
| Legit, 144 fps and 10-45 in fights | 1 of 360 | 0 |
| Legit, 60-144 fps, and a ping that wanders by 10-40 ms | 0 of 720 | 0 |
| Backtrack 15 / 20 / 30 ms by a client at 10-20 fps in fights | 8 / 19 / 50 of 72 | 59 / 68 / 71 |
| Backtrack 15 / 20 / 30 ms at 60-144 fps | 72 / 72 / 72 of 72 | 65 / 71 / 72 |

The 15 ms lost at 60 fps and more are on lines with 15-30 ms of jitter each way. Requires more testing.

| Simulator (300 s; 8 lines of 20-200 ms with jitter 3-30 ms, clean and 1 % loss) | per-second rule | blocks |
|---|---|---|
| Legit, steady frame rate, 640 sessions | 0 | 0 |
| Backtrack 10 / 15 / 20 / 25 ms, 640 sessions each | 37 / 59 / 73 / 82 % | 59 / 97 / 100 / 100 % |

| Simulator (300 s, `NetworkSimulation`) | per-second rule | blocks |
|---|---|---|
| Legit fights with few hits, 1.8.9, 1.12.2, 1.21.11, steady and dropping frame rates: sessions with a flag | 38 of 1,080 | 2 of 1,080 |
| Legit fights at 10-30 fps, 173 fps while calm | 16 of 5,040 | 3 of 5,040 |
| Legit fights at 10-20 fps on a jittery line (12-30 ms each way; measured by team-3 with ticks that take time, before the FakeLag rule) | 106 of 192 | 0 of 192 |
| Smart Backtrack 30-300 ms, sessions caught by BacktrackG | 0 of 60 | 60 of 60 |
| Backtrack that lets everything pass right before the hit, 30-300 ms | 0 of 60 | 60 of 60 |
| Backtrack in pulses, 30-300 ms | 34 of 60 | 60 of 60 |
| FakeLag 60-150 ms, 20-100 ms lines | 158 of 210 | 204 of 210 |
| Hold of 300 ms from each hit, 1.12.2 (BacktrackA and B catch all 10) | 9 of 10 | 4 of 10 |
| Corpus and the live test's traces, legit | 1 | 0 |

Known false positives: a line that gets slower only while fighting (e.g. a router that shapes the player's own uploads
during fights) in three fights within 5 min. A frame rate that falls from 144 to 40 in every fight on a 200 ms line with
30 ms jitter and 1 % loss still fails a few percent of 5 minute sessions. Not judged: fights with fewer than 24 fighting
answers, play without calm time between fights (FFA), and holds shorter than about half of the line's jitter.

**The per-second rule (2026-12-19 to 2026-12-23).** What follows is how the rule above came about; its measurements were
made with the fastest answer of each second.

Answers were bucketed by the second their transaction was sent: fighting (sent within 1 s after an own hit)
or calm (more than 3 s after, or before the first hit); a client tick gap over 150 ms drops the answers it may have
delayed (those to transactions sent before the gap ended and answered after it began, 2026-12-20 review: before, one
gap dropped its whole second, so a client that froze one tick a second hid the Backtrack); a second with more dropped
than kept answers is not filed (below). `aFreezeEverySecondDoesNotHideTheBacktrack`, `legitFreezesNeverFail`. A fight starts at a hit after 3 s without one and ends 5 s after
the last hit. Its step is the median of its seconds' minima (at least 3) minus the median of the last 20 calm seconds
(at least 10, none older than 180 s). A fight with a step of 10 ms (+ `margin`) or more counts; the check fails when 3
such fights fall within 5 min and they are at least half of the fights judged there. Buffer threshold 2.5, weighted
so the first failure confirms (it already rests on 3 fights). O(1) per answer, rings of 64 seconds, 20 calm seconds
and 8 fights, no allocation.

| Traces (300 s, 7 fights, 3 seeds unless named) | Step per fight | BacktrackG |
|---|---|---|
| Simulator Backtrack 20 / 30 / 50 / 70 / 100 ms, 20 ms line | ≈ the delay | fails every seed (first at ~105 s) |
| Simulator Backtrack 150 ms (120 s, 3 fights) | ≈ 150 ms | 1 (also BacktrackD/E) |
| Simulator FakeLag 100 ms, 20 ms line | 39 ms | fails |
| Simulator Backtrack 50 ms, 80 ms line | ≈ 50 ms | partly: answers above the 80 ms floor gate are skipped |
| Legit simulator: clean, jitter 40/150, 2-3 % loss, Wi-Fi bursts and power save, downlink holds, 15 fps, all at once, Wi-Fi only while fighting (20 and 80 ms lines) | largest single fight 20 ms, otherwise ≤ 8 ms | 0 |
| Legit corpus and archive, also after the 40 s calm warm-up | third largest step within 5 min at most 4 ms | 0 |
| Real Backtrack traces (Vape 0-100 / Latency 100, Drip LagRange, india 40-105) | intermittent holds, short fights | 0 (BacktrackA/C/F catch them) |

Known false positives: a line that gets slower only while fighting (e.g. a router that shapes the player's own
uploads during fights) in three fights within 5 min; none of the legit traces shows it. Not judged: fights with fewer
than 3 fighting seconds, play without calm seconds between fights (FFA), and Backtrack only on own hits or only
while the target moves away (BacktrackA and F).

**Two fights at 60 ms+ (2026-12-20, BacktrackD folded in).** BacktrackD caught a constant Backtrack of 60 ms+ in two
fights; G needed three. G now also fails when a fight's step is 60 ms (+ `margin`, and at least G's own limit) or
more and it is the 2nd such fight within 5 min, then BacktrackD was retired. This step is taken over every answer
sent within 1 s after an own hit, filed by the hit at or before its send time: a hold longer than the time between
hits keeps the answer waiting past the next hit, and the narrow filing (answers sent after the newest hit, which
the 10 ms rule keeps because it follows the cheat's holds best) filed no fighting second at all for holds over
~250 ms. Ring of the last 32 hits, O(32) per answer at most, no allocation.

| Measured | main (BacktrackD + G) | now (G) |
|---|---|---|
| Lag simulator (`LagNetworkSimulationTest`, 6 seeds): Backtrack 100 / 150 / 250 / 400 ms, 200 ms on bad wifi | D 6/6 each, G alone 4/6, 5/6, 0/6, 0/6, 1/6 | G 6/6 each |
| Lag simulator legit lines (clean, jitter, loss, Wi-Fi, low fps, freezes, 20-300 ms) | 0 | 0 |
| Replay simulator `sim-backtrack-150` (also `sim17-`) | D 2, E 151, G 1 | E 151, G 2 |
| Corpus and archive after the 40 s warm-up | D only on pending `fakelag-drip-static200` | G on pending `fakelag-drip-static200` (step 201 ms) and `fakelag-vape-latency300` (301 ms) |
| Legit corpus and archive after the warm-up, 29 fights | 0 | 0; largest step 26 ms (limit 60) |
| Red team (all backtrack, fakelag, blink, ackhold attacks) and Grim benchmark | unchanged | unchanged |

**Above 80 ms (2026-12-20, external review).** G did not judge floors above 80 ms, so a constant delay that lifted the
floor over it (or a slow line) hid every Backtrack from it. Dropping the gate alone failed a legit simulator line
(jitter 0-150 ms each way: TCP's in-order delivery lifts the floor over 80 ms and spreads the per-second minima). Now a
fight that starts on a floor above 80 ms also needs a step of twice the spread (75th minus 25th percentile) of the calm
seconds' fastest answers (`highFloorBand`); on a clean slow line that spread is a few ms, on a jittery one tens.

| Simulator (300 s, 7 fights, 3 seeds) | BacktrackG |
|---|---|
| Backtrack 30 / 50 ms on a 100 and a 150 ms line (jitter 10) | fails every seed (4-5 of 6-7 fights stepped) |
| Backtrack 30 ms on a 300 ms line | 1 of 3 seeds (too few judged fights) |
| Legit 100 / 150 / 300 ms lines: clean, jitter 40, jitter 150, 3 % loss, Wi-Fi bursts, 15 fps | 0 |
| Corpus (legit-highping-200ms-25min, legit-player-lag150-330ms, legit-lag75-delta002-02 now judge 2 fights each) | 0 stepped |

**Under 20 fps only in fights (2026-12-22, #323).** The packet fuzzer (seed 87) failed G on a client at 173 fps that
dropped to 12 and 15 fps in its fights. A client answers at the start of a frame, and a frame longer than a tick beats
with the server's ticks: at 15 fps (67 ms) an answer waits one of four phases 17 ms apart, at 12 fps one of five, at
10 fps one of two 50 ms apart, so even the fastest answer of a second may wait up to a tick. Such a second is told by
its ticks: every frame runs one right after its answers, and some run two. A fighting second with 3+ catch-up ticks and
no answer left without a tick for 15 ms counts for the 60 ms rule only, unless most of the calm seconds were as slow.

| Simulator (300 s, 7 fights; 10 / 12 / 15 fps in fights, 173 outside) | before | now |
|---|---|---|
| Legit, steady frames and frames ±8 %, 4 phases, 20 and 80 ms lines | up to 7 of 7 fights stepped (10-36 ms) | 0 |
| Backtrack 80 ms | fails every seed | fails every seed (big step) |
| 15 fps all the time: legit / Backtrack 30 ms | 0 / fails every seed | 0 / fails every seed |

A client at exactly 20 fps in its fights and faster outside them failed until 2026-12-25 (above).

**Seconds with few answers (2026-12-22, #336).** The narrow filing keeps the answers sent after the newest hit, so at 12
CPS some 5-8 of a second's 20-40 are left. The fastest of 8 draws from a jittery line is slower than the fastest of 40
from the same line, so quick clicking looked like a step (fuzzer seed 251), and a real one often had no second with
enough answers. Now a fighting second uses the narrow filing only when it kept at least half of the second's answers, and
every answer sent while fighting otherwise, as the 60 ms rule does.

| Simulator (300 s, 7 fights, 60 seeds; 20-300 ms lines, jitter 3-40 ms, slow to 12 CPS clicking) | before | now |
|---|---|---|
| Legit, 60 configurations | up to 5 of 60 fail | 0, no stepped fight |
| Backtrack 25 ms | 0-1 of 60 at 190-300 ms and 12 CPS | 60 of 60 everywhere |

**Stalled lines and jitter at any floor (2026-12-20).** The per-answer gap drop (review fix above) and judging floors
over 80 ms (#27) each passed alone; together they failed two legit cases, so `main` went red and #30 put the 80 ms
gate back. Two changes bring G back above 80 ms without them:

- Simulator jitter 0-150 ms each way: the floor drifts between 57 and 108 ms, so some fights started under 80 ms got no
  band and stepped 12-19 ms on a calm spread of 14-25 ms (seed 4: 3 of 3 fights). Fix: the band
  (`highFloorBand` × calm spread) now holds at every floor; on a clean line the spread is a few ms, so the 10 ms step
  still decides.
- Corpus `legit-player-lag75-drop3` after the 40 s calm warm-up (Clumsy 75 ms + 3 % drop, floor 163 ms): most answers
  wait behind tick gaps, and the few kept ones right after each stall are still 25-67 ms above the floor while TCP
  recovers; the old whole-second drop had hidden them, so 5 of 5 fights stepped (calm spread 8-9 ms). Fix: a second
  with more dropped than kept answers is not filed.

| Test | Before | After |
|---|---|---|
| Simulator jitter 0-150 ms, 6 seeds | 1 confirmed | 0 |
| `legit-player-lag75-drop3` after warm-up | 3 failures (5 of 5 fights stepped) | 0 (1 judged) |
| `aFreezeEverySecondDoesNotHideTheBacktrack`, `highFloorBacktrackFails`, `smallConstantBacktrackFailsEverySeed` | pass | pass |
| Corpus, simulator baseline | | unchanged |

**Review of 2026-12-20 (F and G, file-only).** Verified against the code and `CheckConfig`; red-team attacks in
`docs/REDTEAM.md`:

| Finding | Verdict |
|---|---|
| F's buffer never fills (decay per pair against a fail every 200 pairs) | wrong: F's decay is 0.002 (`CheckType.BACKTRACK_F`), 200 passes take 0.4, a failure adds 2: the second failure confirms (3.6 of 2.5) |
| G off above an 80 ms floor | real, fixed (above) |
| Median hides a fight half stepped | by design: a hold only while the target retreats is F's and A's (smart Backtrack 31-52 ms); an upper quartile would count the seconds Wi-Fi lifts |
| F should compare the answer with the next move's arrival | not possible: the server sees when it wrote the move, not when the client got it; the farther/closer comparison is already the order test |
| F restarts on every target switch | real, fixed (above) |
| F's stale direction after a move beyond 6 blocks, no reset on respawn | true but harmless: a wrong label cannot make legit answer delays differ. Restarting the chain there was tried: it cost 7-9 % of the pairs and BacktrackF's confirmation on `lagrange-drip-delay100-alfa`, so it was left out |
| F: frames after a hit are slower | bounded: an answer waits at most one frame; the 20 ms minimum difference is above it (legit max 12.7 ms) |
| G: answers to transactions written just before the first hit are dropped | true, harmless: 1-2 calm answers per fight |
| G: 1.7 clients, frame rate | no effect: the step is fight minus calm on the same client; per-second minima of ~20 answers lose at most a frame |
| G: a loss burst under 150 ms lifts the minimum | wrong: the minimum of a second comes from answers outside the burst |
| G: a cheat can blank G by freezing 160 ms every second | no longer: only the answers the freeze may have delayed are left out (#464, `aFreezeEverySecondDoesNotHideTheBacktrack`) |
| G alerts on every stepped fight once 3 are stepped | by design: each stepped fight is new evidence, at most one per fight |
| F: drop instead of cap answers over 500 ms; `strata == 0` skips the pass | would hide long holds; nothing to decay while there is no verdict |
| Performance (sqrt, `String.format` on failure) | negligible: per pair, not per packet; formatting only on a failure. F now compares squared distances |

## Outgoing coverage audit (#81)

Positive examples from a 120-second `NetworkSimulation` sweep, six deterministic seeds per combination, base RTT
as listed (each link half of the stated RTT, default jitter). Confirmed in all six seeds at each listed combination, except the separately noted FakeLagC wire regression.
These are measured examples, not guarantees of detection on a real network or all possible settings. BlinkG is
incoming and intentionally outside this audit.

| Check | Hold pattern with confirmed evidence | Example hold length | Model RTT (ms) |
|---|---|---|---|
| FakeLagA | periodic in combat | 200, 300, 600 ms | 20 |
| FakeLagB | periodic outgoing | 3000 ms | 20 |
| FakeLagC | keep-alive answers pass; wire-order regression (3 tested floors) | 1600 ms | 16, 120, 300 |
| FakeLagD | random combat holds, released on own hit | 300–600 ms | 20, 80, 150, 300 |
| FakeLagD | LagRange: held or asleep until the target is in reach (2026-12-22, `sim-bypass-lagrange-*`) | 72–300 ms | 20, 80, 150 |
| FakeLagD | TickBase of one tick at the approach, Future (2026-12-24) | 50 ms | 10-150 |
| BlinkA | periodic all outgoing; internal confirmations (log only) | 1500 ms | 80 |
| BlinkB | periodic with keep-alive passing | 600, 1500, 3000 ms | 20, 80, 150, 300 |
| BlinkC | repeating all outgoing / keep-alive passing | 1500, 3000 ms | 20, 80, 150, 300 |
| BlinkD | periodic all outgoing | 600 ms | 20 |
| BlinkE | periodic all outgoing | 3000 ms | 20, 80, 150, 300 |
| BlinkF | periodic all outgoing | 1500 ms | 20 (150 since 2026-12-22, `sim-blink-both-150ms`) |

The `LagNetworkSimulationTest.matrix` includes jitter up to 150 ms, loss, Wi-Fi bursts, frame stalls and high RTT.
All asserted network profiles remained free of new confirmed flags in the run; raw failures on unchanged checks
and the deliberately indistinguishable connection profiles are not zero by design. Actual client traces and the
server network path remain important controls. No incoming Backtrack or Timer changes in this audit.

## 1.9+ clients (2026-12-22)

Every check here but BacktrackE (judged with the hits, `docs/checks/reach-hitbox.md`) judges 1.9+ clients as a
version branch, only flags. A 1.9-1.21.1 client sends no flying packet in an idle tick and ViaVersion may fill them
with its own idle packet: that packet is no tick for any of these checks or the silence probes, a FakeLagA stall
needs a burst of at least two ticks, BacktrackA counts fight and calm time only over spans without a gap above
110 ms, and for BacktrackA-C and G an answer shows as well as a tick that the client runs. Rules, facts and the simulated
matrix (0 legit confirmations on 1.12.2-1.21.4, every cheat of the 1.8.9 matrix caught as often): `docs/CLIENT-1.9.md`,
"Lag families".
