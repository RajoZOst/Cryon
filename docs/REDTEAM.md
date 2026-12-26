# Automatic red team

`RedTeamTest` (`replay/src/test/java/.../replay/RedTeam.java`) searches each cheat's settings against the simulator for
the strongest setting no check flags. The result per cheat is a hole: the largest advantage that passes every check
its generator models, the setting that reaches it, and what catches the next step up. The results themselves are kept privately.

```
./gradlew :replay:redTeam                                  # all attacks
./gradlew :replay:redTeam -Dredteam.match='fakelag.*'      # some of them
./gradlew :replay:redTeam -Dredteam.dir=/path/to/redteam   # against the baseline in that folder (absolute path)
./gradlew :replay:redTeam -Dredteam.dir=... -Dredteam.update=true   # rewrite the baseline after an intended change
```

Output: `replay/build/redteam/hulkort.md` (table, Danish) and `holes.tsv`. It runs three times a week on `main` in the
private data repository, which holds the baseline, and by hand on a branch that changes the engine or a lag check
(maintainers).

The attacks are searched side by side, one per core (`-Dredteam.threads=<n>`). Each search depends only on its own attack
(seeds and random come from the id), so the result is the same for any number of threads.

## How it searches

- **Generators** (core `testFixtures`, same as `SimulatorTest`): `BridgeSimulation` (scaffold, tower, eagle; see
  below), `VanillaCombatSimulation` (reach, hitbox; the `via-*` attacks are 1.12.2, 1.21.1 and 1.21.11 clients, judged
  by the checks and geometry a 1.9+ client gets, `ModernClientReplay`; `via-aura-*` are `KillAuraSimulation`'s),
  `NetworkSimulation` (timer, TickBase, backtrack, FakeLag, Blink, PingSpoof, clickers), `KillAuraSimulation` (aim
  smoothing, moved from the core tests to `testFixtures`; `disorderShare`: the share of the hits an aura puts out of the
  vanilla packet order), `AuraSimulation` (one to four strafing opponents, a hand with a bell-shaped speed, 2026-12-22),
  `MovementSimulation` (velocity). New knobs, all defaulting
  to the old behaviour (the simulator baseline is unchanged): `VanillaCombatSimulation.hitboxExpand`,
  `hitboxTop` with `aimHeight` (a box grown upwards only) and `farHitChance`, `NetworkSimulation.clickSigma` and `holds()` (what a lag cheat actually held),
  `KillAuraSimulation.Aura.SMOOTH` (`smoothMin`/`smoothMax`/`smoothNoiseDeg`/`smoothMouseCounts`/`smoothFrames`), the clickers
  `NetworkSimulation.Clicker.HUMANIZED`, `PLAYBACK` (recorded hand clicks, `HandClicks`), `BUTTERFLY`, `DRAG`, `BURST`
  and `TICKS` (whole tick gaps, optional CPS limiter), `NetworkSimulation.groundShare` and `blockShare` (clicks that hit
  the ground, a tick of sword block after a click; 2026-12-22, #326), the cheat `NetworkSimulation.Cheat.AUTOBLOCK` with
  `upTicksMin`/`upTicksMax`, `downTicks` and `holdsBlock`, and `blockUpMs`/`blockDownMs`/`blockSigma` (a hand that
  block-hits, by mouse events) with `hitFrameMs` (a client whose frame takes longer at every hit; 2026-12-23, #426),
  `NetworkSimulation.serverTickMs` / `serverStalls` / `serverCatchUp` (server lag),
  `fightFps` / `longFramesPerSecond` / `longFrameMaxMs` / `tickCostMs` (a client whose frame rate falls, that stutters,
  or that works long on every tick in fights), `Link.tcp` / `Link.oneSegment` (lost packets sent again as TCP does, one
  by one or a tick at a time) and `cheatOnTick` for Smart Backtrack too (2026-12-22, #131), the Backtracks
  `FLUSH_ON_HIT`, `SPLIT_BACKTRACK` and `PULSE_BACKTRACK` with `postTransaction` (the transaction after a tick's moves,
  2026-12-22, #336), `MovementSimulation.velocityHorizontal`
  / `velocityVertical`, and for the velocity duel (2026-12-20) `velocityChance` / `velocityGroundOnly` /
  `velocitySneakTap`, `kbHoldMs` / `kbHoldChance`, `jumpResetChance` / `jumpNoise`, `kbTimerSpeed` / `kbTimerTicks` /
  `kbTimerCatchUp`, `hitMin` / `hitRange` and `bracketKnockback` (a transaction right before and after each `S12`, as
  `OutboundBridge` writes them; without it VelocityE/I could place almost no knockback); the server's knockback
  (`kbHorizontal` / `kbVertical` / `kbVerticalLimit`, `kbFromFront`, `kbSprintShare`), burning (`fireEvery`: fire's
  `S12` with the server's own motion), a Punch bow shot at itself (`selfPunchEvery` / `selfPunchLevel`) and
  `velocityPhantomJump` (2026-12-20), `velocityAirOnly` and the delayed cut `velocityDelayTicks` / `velocityCutTicks`
  (2026-12-21: the knockback tick takes the whole knockback, the share is taken off the motion that many ticks later),
  and for modern anti-knockback modes (2026-12-22, #248) `txHoldMs` / `txHoldChance` (the knockback taken at once, the
  transaction answers after it held, then sent at once), `velocityTurn` (the motion turned towards the look in the
  delayed cut's ticks) and `velocityWhere` (the cut only in water or lava, on a ladder, in a web, next to a wall or
  under a ceiling). The simulated world records its stone border too.
- **Pass**: the setting's trace raises no violation in the attack's scope (the families its generator models, as in
  `SimScenarios`) on all 5 search seeds. The vanilla setting must pass first, otherwise the attack reports a false
  positive. 5 other seeds confirm the hole ("nye seeds rene"); a hole that holds on fewer of them is seed luck at the
  edge.
- **One parameter**: 8 steps from vanilla towards the strong end, then bisection between the last pass and the first
  catch down to the resolution.
- **Several parameters**: random samples over the box (budget/4), then a pattern search from the 3 strongest passing
  ones: single steps that raise the advantage, then such a step plus one lateral step (a clicker's spread, a FakeLag's
  recoil can make room for more), steps halved when nothing passes. Budget 150 evaluations per attack
  (`-Dredteam.budget`). Deterministic: same code, same holes.
- **Measured advantage** (FakeLag): the hits flush a FakeLag's buffer, so the setting overstates the hold. The
  advantage is the longest hold every seed actually reached (`NetworkSimulation.holds()`).
- **Floor** (aim): `KillAuraSimulation`'s hand is a model, and its vanilla profile already raises AimH
  a few times; a setting passes when no check raises more than 2 above the vanilla profile on the same seeds
  (summed).
  PredictionA has no floor: any PredictionA flag on a vanilla setting is a false flag and fails the run. The `*-omit`
  attacks therefore leave positions out only with the cheat on (before 2026-12-22 the omission was in the vanilla
  setting too, and PredictionA's catches disappeared in the floor), and `position-omit` tries the omission alone.

## Baseline

`holes.tsv` in the private data repository, given with `-Dredteam.dir`. The run fails when a hole grows more than 5 % over it (a check got
weaker) or a vanilla setting is flagged; without the folder, only the latter. A hole that shrinks passes. The run prints ids and
pass or fail; the settings are only written to `build/redteam/` on your own machine. After a check change that
moves a hole on purpose, rewrite it with `-Dredteam.update=true` and commit it to the data repository when the
change is merged.

## Velocity on 1.9+ clients (2026-12-22, #384)

Generator: `ModernMovementSimulation` (core `testFixtures`), a 1.9+ client of one release through ViaVersion with its
own sprint, sneak, jump and send rules (skipped idle ticks up to 1.21.1, the tick end from 1.21.2, the `LpVec3`
knockback from 1.21.9). New knobs, all off by default (the earlier runs are unchanged): `velocityEvery` (a fight, a
knockback about every second), `explosionEvery` (an `S27` push), `pairShare` (a second push in the same server tick: a
knockback, which replaces the first, or an explosion, which adds), `bracketKnockback` (the plugin's transactions around
each `S12` and after each `S27`, one flush), and the cheats `velocityHorizontal` / `velocityVertical` /
`velocityChance` / `velocityGroundOnly`, `velocityExplosions` / `velocityKnockbacks` (what the cut applies to),
`velocityDelayTicks` / `velocityCutTicks`, `kbHoldMs` / `kbHoldChance`, `txHoldMs` / `txHoldChance` and
`jumpResetChance`. The trace replays into the movement checks the plugin registers for a 1.9+ client
(`ModernMovementRig`: Timer, Velocity, VelocityHit, KnockbackDelay, Phase, PredictionA, BadPackets,
PacketOrder) against the run's arena (`ModernMovementReplay`; `ModernMovementReplayTest`: the replay flags exactly
what the run flags, a legit fight nothing). Rows `via-velocity-*-<release>` for 1.12.2, 1.21.1 and 1.21.11 (tick end):
both axes, horizontal only, Chance, explosions only, Delay 1, Knockback Delay, held transaction answers and the jump
reset module, with the 1.8.9 rows' units and scopes (the answer-hold rows without PingSpoof, Blink and FakeLag, which
judge 1.8.9 clients only) and the same floor (0 slack).

## Scaffold, telly, keep-Y, eagle and tower (2026-12-21, #126)

Generator: `BridgeSimulation` (core `testFixtures`). A 1.8.9 client on a bridge out over the void: vanilla physics
(`PlayerPhysics`, jump delay, sneak edge stop), the pick from the previous eye along the previous yaw and the live
pitch (or the live yaw with a mouse-delay fix, one seed in three), `rightClickMouse` (4-tick delay, held button or
presses, use-item `C08` on a miss), the `onUpdateWalkingPlayer` send order and the server's `S20` after each sprint
change, the mouse in whole counts of the seed's sensitivity (0.2-1.0) with the sub-count remainder kept and about
15 % speed noise per tick, and a 25-100 ms line with jitter and stalls. The human bridges four ways: ninja
(backwards, sneaking), speed (backwards, a short sneak at the edge), telly (sprint-jump, turn back in the air, click
the outward face, turn forward before landing) and tower. A void fall is caught by a server teleport onto the
bridge. The module (`Technique.SCAFFOLD`) walks forward with the camera ahead and turns at most `turnSpeed` degrees
per tick to the face behind and back (`SNAP` at 360, `SMOOTH`, `KEEP` never back, `BACKWARDS` see below), with keep-Y, telly (turns from
the n-th air tick), movefix (keys for the turned look), GCD fix, keep sprint, a human steering the camera, and the
aim point (centre, nearest, random). Scope `BUILD_SCOPE`: Scaffold, Tower, FastPlace, PacketOrder and PredictionA
with Sprint, GroundSpoof, Timer, NoSlow and Jump. The replay world knows the player's own placements as
`BlockSync` does (`TraceWorld.placement`: air before the click, block or air until the client answered the first
transaction after it): without it a block placed later was already solid when an earlier tick was judged, and a legit
telly failed PredictionA on every fast flick.

The advantage is measured: blocks the module placed per minute (the fewest of the seeds), since a module that turns
too slowly places nothing. The vanilla setting is the ninja human.

Added 2026-12-24 (#126), all off by default: `scaffold-backwards` (`Rotations.BACKWARDS`: keep rotations that look
behind the player and walk backwards without shift, the yaw straight back, the pitch onto one point of each new
block's outward face, at most `turnSpeed` degrees per tick, movefix, the hand keeping the camera on the bridge's line),
and three attacks on the ninja human whose parameter is the share of the edges or clicks the module takes:
`scaffold-safewalk` (SafeWalk holds the player at the edge instead of shift), `scaffold-slotswitch` and
`scaffold-slotswitch-late` (a silent switch to the blocks' slot for each click, back in the same tick or at the start
of the next). The legit side gained a hand that tries the edge without shift (`bareEdgeShare`) and falls whenever its
click misses, for the false-flag sweeps. A new attack needs its row in the private baseline
(`-Dredteam.update=true` on Cryon-data).

## False flags under server lag

`serverlag-*` turn the search around: a legit player (the `NetworkSimulation` client on a 20 ms line) while the
server lags, and the "advantage" is how bad the lag may get before any check raises a flag. A stall stops every
server write (transactions, the target's moves, knockback, vanilla and plugin keep-alives); the client's packets
still arrive and are judged on the Netty thread, as on a real server. The run fails when the tolerance shrinks.

| Server lag | Tolerated without a false flag | First false flag |
|---|---|---|
| Main thread stalls every 10 s (GC, a slow tick) | **≥ 5 s** (whole range; 1.24 s before #333) | - (AutoClickerH before #333) |
| Same, missed ticks caught up afterwards (Paper) | **≥ 5 s** (whole range; 0.30 s before #333) | - (AutoClickerH before #333) |
| Short stalls every second (lag spikes) | **≥ 0.9 s** (whole range) | - |
| Low TPS the whole time | **≥ 15 TPS below 20** (5 TPS, whole range) | - |

No lag check (Backtrack, FakeLag, Blink, PingSpoof, Timer, TickBase) raises anything on a legit player
under server lag, even at 5 s stalls every 10 s. The one false flag was AutoClickerH after a stall: the target freezes
and jumps on the client, and the clicks around it lined up the bounds of a few 50-interval blocks. Since #333 a block
during which the server paused (own transactions 150+ ms apart) is not judged. KnockbackDelayB, the case #328 fixed on a busy server, is outside this
generator's scope (its player ignores knockback); the live test is the place to run lag against it.

## False flags of slow clients

`slowframes-*` do the same with the client's frames (2026-12-22, #131): it answers at the start of a frame, so a slow
frame delays the answers as a held packet does.

| Slow frames, only in fights (20 ms line, 60 fps between them) | Tolerated without a false flag | First false flag |
|---|---|---|
| A lower frame rate | down to **5 fps**, the lowest searched (22 before #131, BacktrackA; 7.6 before #456, FakeLagA) | none |
| Six long frames a second | up to **300 ms** each, the longest searched (155 before #456, FakeLagA) | none |
| 12 fps, and every tick takes long | up to **29 ms** a tick (17 before, BacktrackA) | BacktrackA |

`lossy-*` lose packets on the way to the player and send them again as TCP does (`Link.tcp`); behind a proxy that sends
each tick as one packet (`Link.oneSegment`) every loss costs the same.

| Lost packets (20 ms line) | Tolerated without a false flag | First false flag |
|---|---|---|
| Every packet on its own | up to **4.8 %** | BacktrackB |
| Behind such a proxy | **≥ 10 %** (whole range; 0.6 before, BacktrackA) | - |

## Limits

- Holes are as good as the generators. Each attack counts only its generator's families (the rest of its packets
  are not human); a hole outside the scope (say, a Reach cheat that also trips a movement check) is not seen.
- One line per attack (20 or 80 ms, 40 or 150 ms for reach). A cheater on a worse line may get more.
- The search finds a local optimum within its budget; a hole is a lower bound on what is left.
