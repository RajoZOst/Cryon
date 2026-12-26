# Packet fuzzer

`replay/src/test/java/.../replay/PacketFuzzer.java` generates a whole connection from a seed: a 1.8.9 client
(protocol 47), or a 1.7.10 or 1.9-1.21 client ("Client versions" below), against a modelled server, written through the same `ConnectionEvents` contract the plugin feeds, as an
`.actrace`. `PacketFuzzTest` replays it through every replayable check exactly as `CorpusTest.run` wires them (trace
writer and reader included), plus the ones `CorpusTest.run` leaves out (`PacketFuzzTest.Extra`: PredictionA with
its input rules, GroundSpoof and the rest of `PredictionChecks`, PhaseA-D, Inventory, Client), so
every check the plugin registers runs on every stream. Everything comes from one `java.util.Random` per seed, so the
same seed always writes the same bytes (`deterministic()` compares hashes) and every failure reproduces from its seed alone.

```
./gradlew :replay:test --tests '*PacketFuzzTest*'          # 24 seeds per test, part of the normal replay job
./gradlew :replay:fuzz                                     # CI job "Pakke-fuzzer": 300 seeds each, known caps checked
./gradlew :replay:fuzz --tests '*PacketFuzzTest.vanilla' -Dfuzz.seed=51     # one seed (reproduces a failure)
./gradlew :replay:fuzz --tests '*PacketFuzzTest.versions' -Dfuzz.seed=3000036   # a version seed (the version is the seed's)
   [-Dfuzz.seeds=N] [-Dfuzz.offset=K] [-Dfuzz.ticks=2400] [-Dfuzz.memory.ticks=36000] [-Dfuzz.budget=60]
./gradlew :replay:traceSummary -Dsummary=$PWD/replay/build/fuzz/fuzz-vanilla-51.actrace -Dsummary.check=CriticalsD
```

`-Dfuzz.offset=K` explores seeds beyond CI's (vanilla `1+K ...`, chaos `1000001+K ...`); the known caps only apply to
CI's run. Output: `replay/build/fuzz-report.md` (CI step summary), the traces of seeds that flagged or failed in
`replay/build/fuzz/` (CI artifact `fuzz-build<run>` on failure), progress per seed in `replay/build/fuzz-progress.txt`.

## Tests

| Test | Seeds (base) | Asserts |
|---|---|---|
| `vanilla` | 1, 2, ... | No violation from any check the model covers (see "Not modelled"), except the capped known false positives; no exception; every requested packet type was sent. |
| `trackedViewHoldsWhatTheClientShows` | 1, 2, ... | At the end of every tick the position the client shows the other player at lies in one of the tracked view's branches (`TrackedPlayer`), within 1e-9: Reach, Hitbox, Misplace and Backtrack are exact only while it does. 1,300 seeds, 3.06 million ticks: 0 misses. |
| `trackedViewHoldsWhatAModernClientShows` | 8500001, ... | The same for every client of a modern server that ends its ticks: 1,000 seeds of each viewer that walks a server's stated steps, 0 misses. |
| `trackedViewHoldsWhatATeleportedClientShows` | 7600001, ... | The same for every version, teleported about 280 times in two minutes: 3,000 seeds, 0 misses. |
| `chaos` | 1000001, ... | Protocol-valid noise and a broken stream: nothing throws, nothing hangs (`fuzz.budget` s per seed; the stack of a hang is reported). Flags are expected. |
| `memory` | 2000001, 2000002 | Chaos for `fuzz.memory.ticks`: the state reachable from the `PlayerContext` (its parts, listeners, checks; counted in elements, `ReachableState`) at the end is at most 10 % + 2,000 above its value at 1/3 of the run (12,000 ticks). At 6,000 ticks the buffers are not full yet: a 1.7.10 client with world events (11000002) holds 73,288 units there, then 82,689, 81,443, 82,333 and 82,717 at 24,000, 48,000, 72,000 and 96,000. |
| `versions` | 3000001, ... | As `vanilla`, one client version per seed (`PacketFuzzTest.VERSIONS`, in turn); only the checks the plugin registers for that version count (`KNOWN_VERSIONS` capped); ClientE's report of every 1.9+ client is by design. |
| `filled` | 6000001, ... | As `versions` for the releases that skip idle ticks (1.9-1.21.1), with ViaVersion on the proxy: its status-only packet for each idle tick (`simulate-pt`). |
| `proxied` | 7000001, ... | As `versions` for every 1.9+ client whose version a proxy with ViaVersion names 0.1-2 s after the join: attached as 1.8, idle ticks filled as in `filled`. From a second after the naming only the checks in `LateVersion` count (`KNOWN_PROXIED` capped). |
| `teleports` | 7000001, ... | Vanilla clients of every version (1.8.9 every third seed, `filled` every sixth) teleported about 280 times in two minutes: warps, setbacks in place and in the air in series of up to 30 ticks, 2-12 within one tick, two places within one tick, back to an earlier tick of a jump on the spot, with ping, stalls and server lag in between (`KNOWN_TELEPORTS` capped). |
| `wrongTeleportAnswers` | 7500001-7500003 | The same teleports answered wrongly by 1.8.9, 1.20.1 and 1.21.11 (`PacketFuzzer.TeleportAnswer`): not at all, late, twice, in the wrong order, with onGround, in the client's own rotation, or beside the place. Each must be caught in every run. |
| `versionsChaos` | 4000001, ... | As `chaos`, one version per seed. |
| `worlds` | 9000001, ... | Vanilla with world events: death and respawn, a plugin's world change (S07, S08, the columns 0-40 ticks later), columns sent again, other players' blocks. Every fifth seed 1.8.9, every fifth with the filler, the others one version per seed (`KNOWN_WORLDS`). `-Dfuzz.world=<mask>`: 1 deaths, 2 world changes, 4 columns, 8 blocks. |
| `worldsChaos`, `worldsMemory` | 10000001, ..., 11000001, ... | As `chaos` and `memory`, with the world events. |
| `timerOnSlowPcs` | 9700001, ... | Only Timer, on every kind of client above by turns with a slow PC and a bad line (`PacketFuzzer.rough`: 5-20 fps, eight times the hitches and lost segments): no tick fails, so lag never causes a Timer mitigation (#34). |
| `versionsMemory` | 5000001-5000003 | As `memory`, for 1.7.10, 1.12.2 (skipping idle ticks) and 1.21.11 (tick end). |
| `deterministic` | 42 | Both modes, 1.8.9, 1.7.10, 1.12.2 and 1.21.11: same seed, same bytes. |

Packets the vanilla streams must contain (the test fails if one is missing over the run): C03, C04, C05, C06, C0F, C00,
C02 attack and interact, C08 on a block and use, C07, C09, C13, C0B, C0E, C0A, C0D, C16, and from the server S08 and S12.

A flag report names the conditions active in the 3 s before the first flag (frame rate, frame hitch, uplink or
downlink TCP stall, server lag), e.g. `first at 62.83 s during 32 fps: ...`.

## The vanilla client

Everything follows `docs/reference/client-1.8.9.md`:
- **Frames and ticks:** 30-240 fps (±5 % per frame); now and then the rate changes for 2-20 s (another scene, or the
  window in the background: 10-30 fps, the 1.8.9 slider's floor is 10) and comes back; 1 in 3,000 frames hitches
  100-500 ms. A fresh click is handled in the first tick of a frame, never in one that catches up behind it (the mouse is
  read once per frame). Packets from the server are processed at the start of a frame (P1), keep-alives on the netty
  thread as they arrive; then the due ticks run (at most 10, the rest dropped, T-rules). The first tick runs only after
  the join teleport arrived.
- **Network (TCP):** uplink and downlink base latency 5-145 ms, jitter 0-25 ms. Within a direction nothing is ever
  dropped, duplicated or reordered (the uplink counts queued against written packets and throws if they differ).
  What varies is what TCP allows: the interleaving of the two directions, keep-alive answers from the netty thread
  overtaking the main thread's packets, and 1 in 20,000 packets per direction a lost segment, after which everything
  behind it arrives together 200-800 ms late (the resend), which is also where bursts come from.
- **Server:** a transaction every tick and one more after the entity moves of a tick that has any (0.2-12 ms later, as
  the entity tracker writes it), a keep-alive every 40 ticks, a second player moving 1.5-3.5 blocks around
  (≤ 0.28 per tick, sometimes S18, destroy/respawn), rare S08 teleports and S12 knockback bracketed by transactions. 1
  in 6,000 ticks takes 100-1500 ms (a lag spike: nothing is written, the client's packets keep arriving), then Spigot's
  catch-up runs the missed ticks back to back 1-5 ms apart, never ahead of the schedule.
- **Input:** a mouse controller with tremor, turns quantized by the sensitivity's step (M5); W-taps of 1-4 ticks,
  sprint toggles and the vanilla sprint rules (sprint continues only forward, not sneaking, not using an item, not into
  a wall; a hit while sprinting slows ×0.6 and stops sprint), sneak.
- **Intents:** walk, fight (clicks at 4-9 CPS, mouse-over by vanilla ray: entity box +0.1, 3.0 reach, miss lock 10
  ticks; a click on a block starts and aborts a dig), build (C08 with vanilla face and cursor, local placement, at most
  48 blocks), dig (another point of each block; every third block dug out comes back within 8 ticks, as from a
  generator, with the key still down; vanilla `blockHitDelay` 5, damage from the start tick, `/5` off the ground),
  block with the sword (INTERACT_AT + INTERACT or C08 on a block, then C08 255; C07 release), inventory (C16 open,
  window clicks with a persistent action counter, C0D close), flight when allowed (C13).
- **Movement:** `PlayerPhysics` (the same 1.8.9 physics the checks use, checked against vanilla by the physics oracle)
  on a stone floor with the placed blocks; flying packets by M2 (position only when moved > 0.03 or every 20 ticks,
  look only when changed).

**Not modelled** (`PacketFuzzTest.notModelled`): the Aim and CombatScore families, and KillAuraG judge how a
hand moves a mouse; the fuzzer's mouse is a controller (vanilla-valid steps, no human), so their flags are not counted.

## Client versions

`PacketFuzzer(seed, mode, ticks, protocol, tickEnd, fills)`. `versions` cycles through 1.7.10, 1.9, 1.12.2, 1.13.2, 1.14.4,
1.16.5, 1.17.1, 1.18.2, 1.20.1, 1.21, 1.21.2 with and without the tick end, 1.21.5 (tick end) and 1.21.11 (tick end):
one per step in the facts of `docs/CLIENT-1.9.md`. Every 15th seed is a 26.3 or 26.4 client instead (tick end).

| Client | What the generator does differently (`docs/CLIENT-1.7.md`, `docs/CLIENT-1.9.md`) |
|---|---|
| All | The other player as the client's release shows it (`ClientEntityView`, shared with `VanillaCombatSimulation`): teleports, rounding, 26.3's queue, 26.4's steps. |
| 1.7.10 (ViaRewind) | 1.7.10 movement (`World.legacy`: step 0.5, the `ySize` gate); the pick along the current look from the `ySize` eye; a right click on a player sends only `INTERACT`. |
| 1.9+ (ViaVersion) | The release's pick: border 0, look formula (1.13+), current yaw (1.11+), crouching eye 1.27 (1.14+). Attack, block click or miss first, the swing after. No sword block. No `C16` when the inventory opens (1.12+). The movement by `PlayerPhysics`' version branches (`World.protocol`), the sneak slowdown by the last tick's pose (1.14+, `crouched`). |
| 1.9-1.21.1, and 1.21.2+ without ViaVersion 5.13 | A tick sends a flying packet only when it moved past the release's threshold (0.03, 0.0002 from 1.18.2) or 20 ticks passed, turned, or changed onGround (1.21.2+: or its wall contact). |
| 1.9-1.21.1 with ViaVersion on the proxy (`filled`) | As above, and between the client's packets ViaVersion's idle task (`PacketFuzzer.fill`): every 50 ms, a status-only packet with the client's last ground, unless the connection's flying packets, each worth 50 ms and at most 20 behind, are ahead of the time. |
| 1.21.2+ with the tick end | `clientTickEnd` at the join; a tick that sent no movement ends with a status-only flying packet, unless a teleport answer since the last tick end counted as its movement. |
| 1.21.4+ with the tick end | After the join up to 59 ticks (from 1.21.9: 199) that only end, half of them with the player hanging in the air: the world loads (`hasClientLoaded`), the player does not tick. |
| 1.21+ (chaos) | ViaVersion's use-item rotation (`clientUseRotation`) with any values, mostly followed by a use. |

## Modern servers

`PacketFuzzer(..., server)` with the server's protocol plays a 1.20.5+ client on that server (`PacketFuzzTest.MODERN`:
client and server from 1.20.5 to 26.4, 26.3 and 26.4 clients on a server that states steps among them) as `ModernInboundBridge` and `ModernOutboundBridge` hand it to the core. Added to
the version's client: teleports with ids, confirmation and answer in one flush; `/rotate` and look-at; poses, `scale` and
`entity_interaction_range` of both players; shields and swords in either hand; drops; blocks that break at once; double
clicks; entity positions in 1/4096. `modernServer` (0 flags but `KNOWN_MODERN`), `modernServerChaos` (every field any
value, also teleport, rotation and attribute ones) and `modernServerMemory` run in `:replay:test` and `:replay:fuzz`.
`modernServerWorlds` adds the world events, with what each respawn keeps, half of them without a death screen. Only the
checks `CheckRegistry.attachModern` registers count.

**The kernel's keys.** In the runs on a modern server and in `worlds` every movement packet carries what the client had
sent of sneak, sprint and keys, and a second kernel on the same stream must agree wherever it calls them known
(`PacketFuzzer.compareState`): a wrong state fails the run although no check reads it yet.

2,000 seeds (2026-12-22, about 66 hours of play): BacktrackE on 40 (TCP stalls, #132 and #261; capped at 11 of 300),
nothing else.

**Wiring.** A 1.9+ stream is replayed as `CheckRegistry.attach` wires such a client: `CorpusTest.Probe.protocol()`
makes `CorpusTest.run` build CombatChecks without the edge interpretations and stop tracking mobs, and only checks
in `CorpusTest.registeredForVia` (keep it in step with `CheckRegistry.attach`, #261) count. The other checks still run
on the stream (they must not throw or grow) and their flags are listed under the version report as "Not registered
for 1.9+ yet", for each family's version branch to start from.

## Chaos

The same client with random but well-formed packets in any order: every field any value the 1.8 wire can carry
(slots, entity ids, faces, cursor bytes, actions, window ids, huge and non-finite coordinates where the type allows),
entities in an id pool spawning, moving, teleporting and disappearing, S08 with random flags, velocity, explosions,
game mode, health, death and respawn, windows, held item, effects, abilities, attach and camera; skipped, doubled and
wrong transaction answers, bursts and freezes of up to 30 s. On top of that the stream itself breaks, which TCP never
does: 1 in 300 client packets is dropped, sent twice, or swapped with the one queued before it. ClientChecks gets
any channel with any bytes and any settings now and then (traces carry no plugin messages; `Extra` feeds it). A
flying packet the plugin's `InboundBridge` stops before the context (CrasherD's numbers: outside the world, a
rotation that is not a number) is counted as sent and not written, as no plugin trace can carry one.

## The modern bridges (`ModernBridgeFuzzTest`)

On a modern server the bridges themselves decide much of what the core gets, so the client of the modern server runs is
also written as packets: `ModernEncoder` turns each event into the bytes a vanilla client or server of that release sends
(the client's by hand from its codecs, the server's by PacketEvents), `ModernWire` hands them to `ModernInboundBridge` and
`ModernOutboundBridge`, and the core's events are compared with the sent ones, times included. Runs in
`:platform-spigot18:test` (5 seeds for each of the 18 client and server pairs, nine of them a newer client on an older modern server); `-Dbridge.fuzz.seeds=60` for a sweep.

- **Legit**: every event arrives as it was sent, and no check flags (but BacktrackE, capped by `modernServer`). On half of
  the connections the player dies, respawns and changes worlds.
- **Hostile**: between a chaos client's packets, one packet in eight is of edge numbers (NaN, infinite, any id or slot),
  cut short, or random bytes. PacketEvents may throw while it reads one (vanilla kicks for it); the bridges and the core
  never do, and no position outside the world and no slot outside the hotbar reaches the core.
- **Memory**: 10,000 new ids in every client packet, twice: the session does not grow in the second half.

An operator uses `/tick rate`, `freeze` and `step` all along on a third of the legit connections, and on every one of
`PacketFuzzTest.modernServerTickCommands`.

The client's position-and-look packets are compared by their order among the client's packets only: one is held until the
client's next packet tells whether it was a use's, past what the server writes meanwhile.

## Fights with crystals, anchors and totems (`PvpBridgeFuzzTest`)

The three simulated fights of `CrystalAuraA`, `AnchorAuraA` and `AutoTotemA` as packets through the bridges, 1.16.5 to 26.4
clients on a 1.21.11 server, hands at 7-14 clicks a second, with what `PvpEvents` adds: a respawn and teleport in the
middle of the fight (the crystals gone, or sent again), crystals that leave the player's sight and come back, and crystals
placed with the off hand. 12 seeds for each fight in `:platform-spigot18:test`; `-Dpvp.fuzz.seeds=1000` for a sweep.

- **Legit**: 0 flags of the three in 3,000 fights, and none of `InteractF` in the crystal and totem fights (the anchor
  simulation does not say where its clicks met the block). Half the world changes start the block predictions from 1 again.
- **Module**: still flagged in every fight.
- **Broken**: one event in 100 lost, repeated or swapped: no exception, and four times the length does not grow the session.

Jitter stays below 4 ms and anchors at 65 ms or more between clicks: a hand beyond that is the rules' own open question.

## Known false positives (`PacketFuzzTest.KNOWN`)

Reported under the vanilla report, not failed, but capped: on CI's run (300 seeds) more flagged seeds than the cap
fail the test, so none can grow. A fix that removes one lowers its cap in the same PR.

None (2026-12-26): BacktrackF and HitSelectB, the last two, failed on 0 of 4,000 vanilla seeds.

## Known false positives of the version runs (`PacketFuzzTest.KNOWN_VERSIONS`)

None (2026-12-22, CI's 300 version seeds).

## Found and fixed

| Finding | Where | Proof |
|---|---|---|
| TimerB at 5-20 fps on clients that skip idle ticks (`timerOnSlowPcs`, 5 of 300 seeds; `modernServer` and #469 at 13 fps): a frame's later ticks did not take their time, and jumps in step with the frames gained up to a frame each | `SlowTicks.stretchEnds`: they do, and a frame is taken off each stretch's gain | `TimerLagTest` (5 of its 6 tests fail before); 0 of 6,000 such seeds after |
| TimerA behind a proxy that names the version after the join (`proxied`, seeds 7015073 and 7030351, confirmed): until then the translator's packets for skipped ticks counted as the client's, so a client that froze while it loaded the world stood far ahead | `TimerChecks.restart`, `SubCheck.forget`: the ticks start again and every rule forgets what it counted when the version is named | `TimerModernClientTest`, `SubCheckTest`; 0 of 5,100 seeds after |
| TimerA on a player held by a teleport per tick (`teleports`, seed 7000681 on a slow PC): the ground found again between two answers passed for the translator's packet, sent too early | `ExtraTicks.ownGround` | `TimerModernClientTest`; 0 of 5,100 seeds after |
| BacktrackE on 1.9-1.21.1 clients on lines that lose packets (`worlds`, seed 9070041, confirmed; `versions`, seeds 3000197 and 3000295): the bookkeeping of holds ran only in the ticks of a client that sends every one, so every hold passed for the same one | `HeldAnswers`: a hold is told from the line's by the age of the oldest unanswered transaction at each packet | `HeldViewTest.badLinesOfAClientThatSkipsIdleTicksAreNotReported` (fails before) |
| BacktrackF on a standing 1.12.2 player at 20 fps in step with the server (`filled`, seed 6001948, not confirmed): a client that skips idle ticks shows no tick there, so its frames looked like answers held after the moves | `SplitHold`: the ticks it does send, attacks included, tell how long its frames are | `SplitHoldTest.framesInStepNeverFailAPlayerWhoStandsStill` (fails before) |
| InteractD: a player who turned to a fight dug the same block again on the way back to it and a coarse mouse stopped twice within a minute on the look it had left (`teleports`, seed 7001131; `worlds`, seed 9000177 on a slow PC; not confirmed) | `LookReturns.turnedToClick`: the dig itself must be turned away | `InteractReturnTest.digsOnTheWayBackAreNoSilentRotation` (fails before); 0 of 1,500 seeds after |
| Generator: while the own client loads its world after a respawn, the other player kept its old `scale` (`modernServerTickCommands`, seed 8001267: HitboxA, not confirmed); it ticks on and takes the new one at once (`Player.isAlwaysTicking`) | `PacketFuzzer.tickTarget` | 0 of 300 such seeds after |
| TimerB on a hitch over a death or world change (`worlds`, seed 9000175; not confirmed): the silence until the `S07`'s new player counted as slowness | `SlowTicks`: the first tick after it proves only itself | `TimerChecksTest.theSilenceUntilARespawnIsNotASlowTimer` (fails before) |
| TimerB on a hitch soon after a world change (`modernServerWorlds`, 1 of 300 seeds, not confirmed): the first tick after a gap longer than the check's window was judged without the ticks that catch up right behind it | `MinWindow.hold`: the balance from before the gap still counts | `TimerChecksTest.aHitchSoonAfterLostTicksIsNotASlowTimer` (fails before) |
| BacktrackA on a 1.13.2 client at 10 fps (`worlds`, seed 9000146), while 1.9+ clients' answers became a sign that they run: the line split one frame's answers by 17 ms, and the first passed for an earlier frame | `LagChecks.earlierFrame`: the last tick, or an answer over 50 ms before (#376) | `ViaBacktrackTest`, "13 fps, jitter 50" (fails before) |
| BlinkF on two uplink stalls of 0.7-0.8 s within 30 s (`worlds`, seed 9005404, 1.12.2): one short outage of the line looks like one short Blink | `LagChecks`: the first pair of a series is reported with the next Blink failure only (#461) | `LagChecksTest.aFirstPairOfShortStallsWaitsForMore`; 0 reported in 4,682 seeds |
| A world change in a sprint: a 1.7-1.15 client starts sprinting again without a stop (WTapB, 11 of 200 seeds) | The first sprint action of a new player entity has none before it | `WTapChecksTest.sprintThroughAWorldChangeStartsAgain` |
| A 1.16+ client keeps what it last sent of sneak and sprint through a respawn; the model reset both (PredictionA, 37 of 300 seeds) | `Protocols.respawnKeepsKeys` | `RespawnKeysTest` |
| A 1.16.4+ client falls with gravity in a column it has not got (`ClientLevel.hasChunk` is always true); the model sank it at 0.1 | `PlayerPhysics`; 1.13-1.16.3 not judged there | `MissingChunkTest.aNewClientFallsInAMissingColumn` |
| Up to 1.15: a sprint start of the new entity before the client had proven it was dropped with the old one's state (PredictionA, 4 of 1000 seeds) | A repeated start is the new entity's; one that both may have sent is not judged until the next (5 s at most) (`SelfState.newEntity`) | `RespawnKeysTest.startRepeatedAfterTheS07IsTheNewEntitys` |
| A click in flight while the server closed the window (S2E, S07) left it open for InventoryWalkA (8 of 1000 seeds) | `windowCertainlyOpen` | `InventoryChecksTest.clickInFlightWhenTheServerClosesTheWindowOpensNothing` |
| Replays never settled the columns of a trace: after its first column record every cell was unknown, and counted as open for VelocityB/C/J, KeepSprintA and NoSlowA | `CorpusTest` sets the acked sequence every tick; a column that is not certain is not open | `worlds`: 0 of 1000 seeds after |
| BacktrackE after a TCP stall in a fight (31 of 1,300 vanilla seeds, 9-13 of 300 version seeds): a downlink stall shows the target late as a hold does, an uplink stall longer than two retransmission timeouts is judged by arrival | The held view is followed tick by tick (`TrackedPlayer.fresh`), and one hold weighs 0.2 unless it lasts or the client begins to hold more often in its fights than its line does while calm (`HoldRate`, #132) | `HeldViewTest`, `HoldRateTest`; 0 of 3,000 vanilla and 1,800 version seeds after |
| BacktrackG at 12 CPS on a jittery line (seed 251): the fastest of 8 answers next to the fastest of 40 | `BacktrackStepChecks`: a second with few answers after its hits uses all its fighting answers (#336); since #440 blocks of 24 answers | `BacktrackStepChecksTest.quickClicksOnAJitteryLineNeverFail` (fails before) |
| 1.9-1.21.1 behind a proxy with ViaVersion: its idle filler ended the client's tick for every check, also between an attack or a dig and its swing (PacketOrderB, PredictionA, HitboxA/B, BadPacketsK/T, FlyA, ScaffoldB: 26 flags in 300 seeds) | Dropped in `PlayerContext.clientFlying` | `IdleFillerTest`, `AttackGeometrySimulationTest.translatorsIdlePacketsFailNothing`; `filled` 300 seeds after: one PredictionA failure of a rounding (`KNOWN_FILLED`) |
| Teleports, 1.9+: the first tick after an answer in place touches no ground (the S08 took the motion) and may be too short for a position, so the client itself sends a status-only packet with the answer's ground; it was taken for ViaVersion's filler (TimerA in 2-6 of 10 runs). The same for a 1.21.2+ client's own packet when it begins or stops to touch a wall | `SelfState.stoodAtAnswer`, `ExtraTicks.onIdlePacket` | `TimerModernClientTest`, `teleports` |
| Teleports: a dig during setbacks in place. The tick after one answer looks like the next answer (PacketOrderB), and on 1.9+ an answer cut an idle tick's swing from its dig | An answer goes out before the frame's ticks, so a packet after an action of the tick is the tick's own (`TeleportQueue.onFlying`); a swing is kept over an answer | `TeleportHandlingTest`, `teleports` |
| Teleports: a player jumping on the spot is set back to where it was some ticks ago, and the next jump passes that height while the S08 is on its way; that tick was taken for the answer (BadPacketsJ in 6 of 300 seeds) | A C06 at the place in another rotation waits for the next transaction's answer (`TeleportQueue.answerDeferred`; NoRotate still fails, then) | `TeleportHandlingTest.aJumpThroughTheTeleportsPlaceIsNotItsAnswer`, `teleports` |
| Teleports: more than 16 places in flight (a server catching up) lost the first | `TeleportQueue` holds 64 | `TeleportHandlingTest` |
| Teleports: InteractD took the eye from the teleport's place where the client had left out a position near the one it reported before | `SelfState.baseX/Y/Z` in `InteractChecks` and `AttackBoxes.eyeBox` | `teleports` |
| InteractD: a coarse mouse (steps of 0.20-0.44 degrees) came back to the exact look of a dig by chance (4 of 1,200 seeds, one failure each, 0 confirmed); ScaffoldI has the same rule for block clicks | `MouseStep.returnWeight` (#325): such a return counts only with another one within a minute | `MouseStepTest`, `InteractReturnTest`, `ScaffoldChecksTest`; 0 of 600 seeds after |
| BacktrackG flagged fights at 12 and 15 fps after calm play at 173 (seed 87, 1 of 300): under 20 fps frames and server ticks beat, so even a second's fastest answer waits up to a tick | `BacktrackStepChecks`: such seconds count for the 60 ms rule only, unless the calm ones were as slow (#323); since #440 the frame's length is read from the ticks' arrival and added to the limit | `BacktrackStepChecksTest.aLowFrameRateOnlyInFightsNeverFails` (fails before); 0 of 300 seeds after |
| A hit on the opponent in front of an aborted block, the button held on: back on the block the client digs on without a START, and AutoClickerI read a swing a tick as clicks (4 of 300 vanilla seeds once the generator hits in the middle of digs) | `ResumedDig`: only a START or the FINISH ends the resumed dig (#323) | `DigClickTest`, `AutoClickerChecksTest`; 0 of 600 seeds after |
| Generator: teleported entities (S18) were lifted 1/64 block, which only 1.7.10 does (1,124 ticks outside the tracked view, 1 MisplaceA flag) | `PacketFuzzer` | `trackedViewHoldsWhatTheClientShows`: 0 misses after |
| WallChecks held the last attack's look proofs (up to 32 candidates times 64 parts, about 70 kB) until the next one (versions memory, seed 5000003) | `WallProofs.drop` (#323) | `versionsMemory`: 57,934 → 71,708 units before, within the limit after |
| BadPacketsX and AutoClickerI/D flagged a held attack button that leaves a block and comes back: ABORT keeps `currentBlock`, so the client digs on without a START, swings every tick and sends the FINISH (37 of 100 vanilla seeds) | `DigState.strayDig`, `ResumedDig` (#319) | `BadPacketsChecksTest`, `AutoClickerChecksTest`; 0 of 600 seeds after |
| 1.9 and 1.12.2-1.14.4: TimerB behind skipped idle ticks, PredictionA along a just-placed block (3 of 300 version seeds) | `TickGaps.adjacentInFreeFall` (#306); the ties kept from skipped ticks (#310) | 0 of 300 version seeds after |
| 1.21.2-1.21.5 clients after a world change, also on 1.8.8: the kernel kept keys the new player never sent | `RespawnState.processed`, `Protocols.respawnKeepsInput`; SprintA leaves out a world that loads | `RespawnKeysTest`; `worlds` and `modernServerWorlds` compare the keys, 0 of 1,000 and 1,500 seeds after |
| 1.21.6+ clients through ViaVersion: sneaking for good after a world change with shift held, as ViaVersion sends no stop | `SelfState.onShiftKey`, `newEntityMayStand` | as above |
| Modern servers: HitboxA on a first hit after a world change when the player's own `scale` had changed while it loaded | `ModernSelf.newPlayer`; no scale is taken in a tick without the player | `SyncedValueTest.startsOver`; 0 of 1,500 seeds after |
| ClientChecks threw a NullPointerException on the network thread for a second `MC|Brand` whose bytes are no string | `PayloadText.clean` (#266) | `ClientChecksTest.unreadableSecondBrandIsASecondBrand` |
| A 26.4 client was judged as 26.3 (false HitboxA/B on legit hits): PacketEvents names every release newer than it knows as its newest | `Session.clientProtocol`: ViaVersion's own number | `ClientProtocolTest`, `ModernBridgeFuzzTest` |
| KillAuraI flagged legit 1.9+ clients that click on blocks around their target: the START comes before the swing and was no missed click | `KillAuraChecks.digStarted`, `TriggerCheck` | `TriggerTest.humanWhoseMissesClickOnABlockPasses`; 0 of 2,000 modern-server seeds after |
| AutoClickerI flagged a legit player whose `scale` the server had changed: the held dig was looked for from the unscaled eye | `ResumedDig` | `ModernDigTest`; 0 of 2,000 seeds after |
| Modern servers: NaN, infinite and out-of-world positions, and slots outside the hotbar, reached the checks | `ModernInboundBridge`: dropped, as on 1.8.8 (CrasherD's rule) | `ModernBridgeFuzzTest` |
| Modern servers: TimerB (up to 26 confirmed in a connection) after `/tick step` followed by `/tick rate`: the steps left run at the new rate | `TickRate.state` | `TickRateTest.stepsLeftRunAtARateSetDuringThem`, `PacketFuzzTest.modernServerTickCommands` |
| 1.21.2+ servers: extra ticks and guessed keys for clients older than 1.21.2, from ViaBackwards' own 50 ms timer (120 ticks a minute for a 1.8.9 client on a jittery line) | `ModernInboundBridge`: tick ends and keys only from 1.21.2+ clients | `ViaBackwardsTicksTest` |
| PredictionA hung on a 1.14+ client's move of millions of blocks (a server velocity or a far claimed position): every block on the way was read | `ModernMove.move`: not simulated above `MAX_MOVE`, as in `move` (#257) | `PlayerPhysicsTest.aMotionNoPlayerHasIsNotModelledAndReadsNoBlocksOnItsWay` (1.8 and 1.21.11) |
| WallD hung on a target candidate with a radius of 1.4E17 (seed 4000029): 2^32 x 2^32 cells are 0 in a `long`, below the limit | `Cells.more` compares each side first (WallGeometry, PhaseChecks). The radius itself grows by sqrt(3) per covered tick for a target at rest under a 1.9+ client: fixed in #297 | `WallGeometryTest.aTargetThatMayBeAnywhereCostsBoundedWork`, `CellsTest`; versionsChaos 300 seeds, 0 hangs after |
| Harness: PredictionA failed on 8 of 28 vanilla seeds while building, and on 6 of 300 while digging out the block it stood on | `PacketFuzzTest.Extra`: the client's own placements and digs reach the world as the plugin's `BlockSync.clientState` has them (`TraceWorld.placement`, new `TraceWorld.dig`), not as plain changes a tick judged later already sees | 0 of 300 seeds after |
| 1.20.5/1.20.6 servers: every item use of a 1.21+ client counted as its movement (ViaVersion writes a position-and-look packet before each) | `ModernInboundBridge`: held for the use, as an older client's own | `ModernBridgeFuzzTest` |
| 1.17-1.20.6 clients: TimerC (removed since; 6 in 60 connections on 1.20.5) when the server wrote anything between a use's rotation and the use | `OutboundBridge`, `ModernOutboundBridge`: only the client's next packet releases a held one | `ModernBridgeFuzzTest` |
| 1.20.5/1.20.6 servers: the tick after a teleport answer lost when it repeats the answer's position and rotation | `Session.answered` | `ModernBridgeFuzzTest` |
| Harness: PredictionA hung on positions beyond the `int` range (`blockCollisions`) | `PacketFuzzer.bridgeStops`: such flying packets never reach the context in the plugin | chaos 0 hangs on 1.8.9 after |
| TickBaseA flagged one hitched frame in a fight (16 of 300 vanilla seeds) | `TickBaseChecks`: the answers that arrive with the burst are its own frame's and prove nothing (since 2026-12-22: the proof needs two frames, `docs/checks/tickbase.md`) | `TickBaseChecksTest.oneHitchedFrameIsNotProof`; 0 of 1,300 seeds after (#143) |
| WallA/WallC: an attack from a far claimed position walked every block layer between eye and target on the main thread (chaos and memory seeds hung) | `WallChecks.capture`: attacks beyond every reach are not judged (#136) | `WallChecksTest.attacksFromBeyondReachAreNotJudgedAndCostBoundedWork` (hangs without the fix); chaos 300 seeds and memory 0 hangs after |
| BacktrackA flagged fights at a steady 10-20 fps with jitter (8 of 1,300 vanilla seeds): an answer waits up to a frame, while about one tick per frame still looks smooth | `LagChecks`: a hold must outlast what the client's own frames explain (#131) | `LagNetworkSimulationTest.backtrackATellsSlowFramesFromHeldPackets`; 0 of 1,300 seeds after |
| NoSlowA flagged a jump out of a sneak at a block edge while raising the sword (2 of 1,300 vanilla seeds): vanilla shortens that move but keeps its motion | `NoSlowChecks`: the kept motion is bounded over the held moves (#41) | `VanillaMovementTest.blockingNeverFlags` (block edges, one block path; both fail without the fix); 0 of 1,300 seeds after |
| Harness: speed/no-slow/keep-sprint views judged moves while flight was allowed; unbounded block loops for huge boxes and saturated coordinates | `CorpusTest` (as the plugin's `BukkitMotionView`: `mayFly`, `MAX_BLOCKS`, chunks only inside the world) | chaos seeds hung before |
| KnockbackDelayD flagged three frame hitches that fell in 3 of 4 judged knockback windows (seed 16, 1 of 1,300 seeds) | `KnockbackDelayChecks`: the reference rate's prior counts independent windows (the references overlap 9 of 10 ticks), #239 | `KnockbackDelayChecksTest.aFewHitchesInKnockbackWindowsDoNotFailKnockbackDelayD` (fails before); 0 of 1,300 seeds after |
| Generator: one-tick W-taps every time (WTapA read them as automated resets); server catch-up ran ahead of the schedule | `PacketFuzzer` | WTapA 1 of 1,300 seeds before, 0 after |
| VelocityB flagged a knockback into a block beside the player (the earlier generator, seed 337, 1 in 600): the client stood 0.018 off its last sent position after a move under the threshold | `VelocityChecks`: the x sweep box and VelocityA's column in the air include how far the tick's start may be from the last sent position, #252 | `VelocityOmittedStartTest` (fails before, 4 of 4); seed 337 of the earlier generator 0 flags after |

## Cost

Test code only; nothing runs in the plugin. Per seed of 2,400 ticks (2 min of play) about 0.05 s: vanilla 300 seeds
15.9 s (9.3 µs per packet generated, written, read and replayed through every check), chaos 300 seeds 22.0 s
(3.7 µs per packet), memory 2 × 36,000 ticks 4.5 s, on a 4-core CI-class machine.
