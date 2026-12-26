# Live test

A real PaperSpigot 1.8.8 server (build 445, Java 8) with the plugin (PacketEvents 2.14.0 shaded in), played by scripted 1.8.9
bots over protocol 47. Module `live-test/`. The 1.8.9 scenarios and the 1.8.8 and 1.7.10
oracles run on every push and PR (`build.yml`, job `Live-test (rigtig server)`); `via`, `vialag`, `viapvp` and `modern`
run once a day on `main` (`daily.yml`), and by hand on a branch that touches 1.9+ clients or modern
servers.

```
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.java=/path/to/java8/bin/java          # 46 bots, 60 s
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=perf -Dlive.java=...          # B4: platform CPU
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=lag -Dlive.java=...           # setbacks under lag, 29 bots
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=vialag -Dlive.java17=...      # 1.12.2-1.21.4 bots, lag, setbacks on
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=packetevents -Dlive.java=...  # shaded PacketEvents, /reload
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=api -Dlive.java=...           # the API for other plugins
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=shield -Dlive.java=...        # what a client is told about others
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=humans -Dlive.java=...        # human-like legit bots, corpus
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=pvp -Dlive.java=...           # legit PvP, ping, jitter, low fps
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=viapvp -Dlive.java17=...      # the same on every newer release
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=arena -Dlive.humans.seconds=40 -Dlive.java=...  # blocks set by commands
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=via -Dlive.java17=...         # 1.12.2/1.16.5/1.20.1/1.21.4 bots via ViaVersion
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=modern -Dlive.modernJava=...  # Paper 1.21.11 (Java 21)
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=modernperf -Dlive.modernJava=... -Dlive.perf.bots=60  # its CPU
```

The physics oracle (`./gradlew :live-test:oracleTest`, `docs/PHYSICS-ORACLE.md`) lives in the same module (source set
`oracle`) and the same CI job, but needs no server: it runs vanilla 1.8.8's movement code in the test JVM.

| Property | Default | Meaning |
|---|---|---|
| `live.java` / env `LIVE_JAVA` | the test JVM | Java that runs the server (1.8.8 needs Java 8) |
| `live.modernJava` / env `LIVE_MODERN_JAVA` | the test JVM | Java that runs the modern server (Java 21) |
| `live.cache` | `live-test/build/live/cache` | Paper jar, its patched jar, PacketEvents (sha256 checked) |
| `live.seconds` | 60 | play time of the main scenario |
| `live.only` | all | comma list of bot names (a cheat bot and its dummy) |
| `live.fps` | 60 | bot frame rate |
| `live.perf.bots`, `live.perf.seconds` | 40, 30 | perf scenario: bots (fighter/target pairs 16 blocks apart), measured window |
| `live.perf.clients` | 47 | perf scenario: protocols the bot pairs get in turn; 340, 754, 763, 769 join through ViaVersion on `live.java17` |
| `live.perf.via` | false | perf scenario: that server for 1.8.9 bots too |
| `live.perf.baseline` | true | perf scenario: `false` skips the plain-Paper run (when profiling the plugin) |
| `live.lag.seconds` | 60 | lag scenario: play time |
| `live.serverArgs` | none | extra JVM options for the server, e.g. `-XX:StartFlightRecording=...` |
| `live.humans.seconds` | 120 | play time of the `humans`, `via`, `pvp` and `viapvp` scenarios (CI: 100 for the last two) |
| `live.java17` | the test JVM | Java 17+ for the `via` and `viapvp` scenarios' server (ViaVersion 5) |

Output in `live-test/build/live/`: `live-test-report.md` (table per bot, problems, violations.log), `live-perf-report.md`,
`live-lag-report.md` (table, problems, known gaps, the legit bots' own violation lines with how many confirmed, where
the requested setbacks went, console notes, `/ac perf`; the rest of its violations.log only in the artifact),
`server/console.log`, `server/plugins/Cryon/` (violations.log, a trace per bot), the same under `lag/` for the
lag scenario. CI uploads them as artifact `live-test-build<run>` (daily: `live-test-daily<run>`) and puts the
reports in the build summary (the lag report in a step of its own: a step's summary holds at most 1 MiB).

## Bots (`Bot`)

One thread per bot runs the 1.8.9 frame loop (`Minecraft.runGameLoop`): scheduled packets at the frame start, then
ticks from a 20 Hz timer (no catch-up after a 1 s freeze), mouse turns applied per frame as whole mouse counts through
`setAngles`. Each tick follows `Minecraft.runTick`: held item sync, pick (block ray 4.5, entity ray 3.0 with the
previous tick's yaw), attack/use clicks (`leftClickCounter`, `rightClickDelayTimer`), `onLivingUpdate` sprint rules,
core `PlayerPhysics` for the move, then `onUpdateWalkingPlayer` (C03-C06 rules, C0B before the flying). Knockback,
S08 (answered with C06 at once), S32 (C0F), keep-alive on the network thread, chunks and block changes for collision,
other players' 3-step interpolation. Packets that arrived in one socket read are handed to the frame together (as
Netty fires them). Bots join with Resistance 255 so fights never end.

Like the client, a bot ticks from `JoinGame` on, also while the terrain downloads: `JoinGame` and `Respawn` give a new
player at 8.5, 65, 8.5 with rotation 0/0, which falls 0.098 a tick in an unloaded chunk. The script starts once the
bot's chunk is loaded. A dead bot keeps ticking until its death time reaches 20 and respawns after 1.5-3 s.

The server runs a helper plugin (`live-test/src/helper`, `LiveHelper`): it teleports every joining player to a spawn
at `LOWEST` priority of `PlayerJoinEvent` (like a spawn plugin, before the join's own `S08`), holds the join 150 ms
(`live.join.delay`) and sets the respawn location.

## Scenario (`LiveServerTest`)

| Bot | Script | Must |
|---|---|---|
| LegitFighter, LegitTarget | `Fighter` (reaction delay, aim point, W-tap, log-normal clicks) vs. a `Walker` | 0 flags, 10+ hits |
| LegitWalker | `Walker`: sprint, jumps, sneak, inventory open/close | 0 flags |
| LegitBuilder | `Builder`: towers dirt 3-5 high, clicks once the aim has settled | 0 flags, 5+ blocks |
| LegitChest | `ChestUser`: opens a full chest, shift-clicks stacks out | 0 flags, 2+ stacks |
| LegitTabbedOut20, LegitTabbedOut10 | no input, frames capped to a steady 20 / 10 fps (unfocused FPS limit, `Bot.steadyFrames`): locked to the server's ticks | 0 flags (PingSpoofG flagged this live before 2026-12-19, FakeLagB at 10 fps in run 801) |
| CheatReach | reach 3.4-3.75 | ReachA/B or Hitbox |
| CheatKeepSprint | no sprint stop or ×0.6 on hits | PredictionA |
| CheatVelocity | ignores own S12 (hit by VeloHitter) | PredictionA |
| CheatAura | swings at two players at once | KillAuraA, HitboxA |
| CheatGhostEater | eats golden apples, flicks the slot out and back, hits meanwhile | KillAuraE, and no meal with a landed hit finished (`item-use-fix`) |
| LegitEater | a Fighter that eats a golden apple between two exchanges | 0 flags, 4+ apples eaten |
| CheatWallAura | hits a dummy in a stone cell through the wall (2 s old at the start), and clicks the wall and starts and cancels digs at it in between (`Bot.dig`) | WallA |
| CheatPaintAura | hits a dummy behind a painting that hangs over a doorway | WallB/E |
| CheatTimer | timer 1.05 | TimerA-C |
| CheatNoSlow | blocks with a sword while sprinting at full speed | PredictionA |
| CheatBlink | holds every packet 2.5 s out of 6 | Blink/FakeLag |
| CheatStrafe | every move 20 degrees beside the view, a direction no keys give | PredictionA |
| CheatStep | up and down full blocks in one tick, without a jump | PredictionA |
| CheatNoStop | sprints without telling the server | PredictionA |
| CheatFly | hovers after jumps | PredictionA, GroundSpoof |
| CheatPhase | HClip through a 1-block wall | PhaseA/B, PredictionA |
| CheatAirPlace | C08 against an air block | ScaffoldF |
| CheatScaffold | walks backwards placing under itself, no rotation | ScaffoldA-C/E |
| CheatPingSpoof | answers transactions 100 ms late (`Bot.transactionDelayNanos`), keep-alives at once | PingSpoofG |
| CheatSlotClick | every 2 s a window click on slot 60 of its own 45-slot inventory (`Bot.rawWindowClick`); the server log must show no `Error executing task` | CrasherB |
| LegitRejoin | `Dummy`, disconnects and joins again at 20 s and 40 s | 0 flags, 2+ rejoins |
| LegitRespawn | `Dummy`, killed at 10 s and 30 s | 0 flags, 2+ respawns |
| LegitPlatform | no input, steady 19 fps; every 6 s a teleport and the platform under it in one server tick, then down again and the platform taken away | 0 flags, 12+ commands (#422) |
| LegitFloor | walks in small circles; every 4 s to a new place, where the console then takes the ground away (`/fill`: no block event, sent to the client a server tick later) | 0 flags, 12+ commands |

Dummies (ReachDummy, SprintDummy, VeloHitter, AuraDummyA/B, WallDummy, PaintDummy, BaitDummy) are legit and must stay at 0 too. A
creeping phase (0.05 a tick into the wall) is no test: vanilla's own check already pulls any box deeper than 0.0625 back.

**Sunken bots.** After its teleport a bot sinks until its chunk arrives, and the server puts it back. Now and then one
stays down: it ends up on the bedrock and does nothing (LegitFighter on `main`, LegitBuilder on a PR, both on
2026-12-23). The likely reason, not measured: while the server is still loading the chunk itself it finds no blocks to
collide with and accepts the move, and a player that already stands in blocks is never put back. So 3.5 s after the
teleports every bot below the ground is teleported again and listed in the report; one that is still there at the start
fails the run.

The test fails on a legit flag, a cheat not caught, too little activity, a lost connection, or a plugin exception in
the server log. Flags on legit bots that do not fail it (listed under "Flag på legit-bots, der ikke fejler testen"):
`KNOWN` in `LiveServerTest`, false flags open in their own task (remove the entry when the fix is merged), and the
statistical checks on human input (Aim, AutoClicker, ScaffoldE): a scripted bot is not a human, so those are
measured on real traces in the corpus. ScaffoldE logs every click on the same 1/16 cell as the last one after the aim
moved; with the Builder's random aim point that is about 1 in 64 clicks, so a run of 45-60 blocks has one about every
second time (confirmation needs five in a row).

### Found by the live test (2026-12-19)

- KnockbackDelayB on legit bots with 21 players: transaction v is the tick-start one, the own S12 comes from the
  tracker later in the tick, so on a busy server a 60 FPS client answers v and v+1 in different frames (onset 10-14 ms
  on 40-50 % of knockbacks). 0 with 2 players. Fixed in #328 (a transaction right before the own S12).
- BadPacketsM at join with a spawn plugin (two `S08` to the same place in one server tick, answered with the same
  `C06`), and BadPacketsD/L when the session missed the spawn plugin's `S08` (it starts in `PlayerJoinEvent`):
  `docs/checks/badpackets.md`. AutoRespawnA on a bot that sent no flying packets while dead (a bot bug).

## Setbacks under lag (`LiveLagTest`, #78)

The same server, plugin and bots, but every bot plays through its own `net/LagProxy`: a TCP relay on 127.0.0.1 that
holds each read for the one-way delay plus jitter, and 2 % of reads for a retransmission on top (200-400 ms, the Linux
minimum RTO and up). The jitter is a matter of when a read left, not of what else did: one delay for every 50 ms, also
for those in which nothing was sent. Drawn for the reads (until 2026-12-23), a tick of many packets arrived later than
one of few, so the line got slower in every fight and BacktrackG took legit bots for a lag switch (#478). TCP stays in
order: a held read holds everything behind it, so a loss is a stall and then a burst, never a reorder or a drop.
Profiles: 100 ms (50 +-10 each way), 200 ms (100 +-20), 300 ms (150 +-30), all 2 % loss.
Checked with an echo client at 300 ms, 400 messages: 0 out of order, RTT min 247, median 310, p95 576, max 729 ms.

Bots (34), seeded per role:
- Legit at each profile, each profile in its own row: a walker (sprint, jump, sneak, inventory), a fighter and its
  target (knockback both ways), a builder.
- Courses along +x, each cheat next to a legit twin with the same profile, seed and script but no cheat (`script/Runner`):
  Speed (1.3 times the move) at all three profiles; Timer (1.05), NoSlow (blocking at full speed) and a glide (no fall
  after a jump) at 300 ms.
- Three more Phase bots on a 3 s line, where an answer takes longer than PredictionA holds its target (#486).
- At 300 ms: Phase through a 1-block wall (`Cheats.phase`), and anti-knockback (`Cheats.velocity`) against a legit
  dummy hit by the same kind of fighter. A second anti-knockback pair (`LagVeloFixed6`, twin `LagFixedTwin6`) is pushed
  by the helper plugin instead (`livekb`: the punch's velocity, 0.4 away and 0.36 up, at the same server ticks for
  both, gaps 10, 10, 8, 8, 12, 10, 9 and 14 ticks, the direction turned after every 6), so both get the same pushes
  whatever the fighters do.

Run: join through the proxies, teleport, setup, a count, `livepos reset`, `livekb start`, play `live.lag.seconds`,
`livekb stop`, then every cheat stops (script hooks and bot flags), 2.5 s to settle, a count, 5 s, a second count.
Server-side positions and the highest y the server held come from the helper plugin's `livepos` (sampled every tick
from the reset; also the knockbacks taken, the horizontal way held, and the rise over the 20 ticks after each hit, so
the report gives path and rise per hit for the anti-knockback pairs), setbacks from
`/ac info` (`setbacks N`, and where the requested ones went), teleports from the bot's own `S08` count, the server's
own corrections from its console ("<name> moved wrongly!", "moved too quickly!").

Fails when:
- a legit bot is set back (before the start or while playing), gets an `S08` while playing that is neither one of our
  setbacks nor a logged server correction, or is flagged by a check that sets back with the default config
  (`LiveLagTest.SETBACK_CHECKS`: TimerA, PhaseA/B, PredictionA, BlinkB, D-F;
  not GroundSpoofA and InventoryWalkA, which do not mitigate by default);
- a cheat is not caught, never set back, ends more than 1 block farther along its course than its twin, or the server
  held it more than 0.05 higher than its twin; Phase ends past the wall, or stood behind it in any tick; the fighter pair's anti-knockback bot is held
  less than 70 % of its twin's horizontal way per knockback taken (`LiveLagTest.PUSH_PER_HIT`; the net way depends on
  where the fighters stand), takes fewer than 10 knockbacks, or is held more than 0.05 higher than its twin;
- the fixed pair's anti-knockback bot gets a setback for less than half of the pushes, moves less than 90 % of its
  twin's way per push with each of them, is lifted more per push than its twin on average, or is held more than one
  push's arc (0.961) above the highest point a legit twin on the schedule got to, in this run or one before
  (`LiveLagTest.HIGHEST_TWIN`). How many pushes get a setback (62-84 % over 11 runs) and how many land in the air (a
  twin's own highest point: 6.47-8.67 over 107 of them) are the line's luck, so neither the way per push (69-95 % of the
  twin's in the same runs) nor the two highest points compare one to one; the way per setback (106-119 %) and the mean
  rise (0.22-0.31 against 0.41-0.46) do;
- between the two counts a legit bot gets any setback or `S08`, or a cheat more than one of either (a setback loop:
  a loop repeats itself a round trip apart; a single late one is a check's memory, such as TimerA's buffer keeping a
  timer cheat confirmed for about a minute, and is listed in the report); any bot loses its connection; or the plugin
  logs an error.

Flags of other checks on legit bots are listed in the report but do not fail it: `LiveServerTest` judges those
without lag. Known gaps open in their own issue (`LiveLagTest.KNOWN`, each tied to a bot, the problem's wording and,
for a false positive, the failures behind it; `LiveLagRulesTest`) are listed under "Kendte" and do not fail it:
#172 (only the fighter pair: each twin is hit by its own fighter, at its own times, so neither its way per knockback nor
its arcs are the anti-knockback bot's; the fixed pair, with the same pushes at the same ticks, is judged on its setbacks).
Remove an entry with its fix (#173, the sprint-sized PredictionA failure on a legit fighter, was fixed on 2026-12-21).

### 1.9-1.21 clients (`-Dlive.scenario=vialag`, #370)

The same rules for 1.12.2, 1.16.5, 1.20.1 and 1.21.4 bots through ViaVersion, on the Java 17 server, with
`mitigation.setback-newer-clients: true` (off by default): 84 bots, per release a legit walker, fighter, target and
builder at 100, 200 and 300 ms, and Speed, Glide, Timer, Phase and anti-knockback (the fixed pair) each next to its twin.
Also fails when a bot and the server end more than 0.05 apart (`APART`), when no setback kept a cheat's look, or when a
teleport reaches the bot with motion or a half relative look (`ModernBot.position21`). Report:
`live-vialag-report.md`. Three full runs (2026-12-22): every cheat caught and set back on every release, no legit bot set
back.

## Human-like legit bots, synthetic legit corpus (`LiveHumansTest`, #275)

Legit 1.8.9 bots that play like people, each behaviour on four links: straight to the server, and through
`net/LagProxy` at 60 ms (+-5 jitter each way, 0.5 % loss), 150 ms (+-15, 1 %) and 300 ms (+-40, 3 %). 20 bots,
`live.humans.seconds` (120). Every bot draws its frame rate (40-144 fps) and sensitivity, and carries the fraction of a
mouse count a turn leaves over to the next tick (`Bot.carrySubCounts`, a sensor does the same) instead of rounding each
tick. Movement is the core's `PlayerPhysics`, the same code the physics oracle holds to vanilla 1.8.8 at 1E-9.

| Behaviour | Script | Must |
|---|---|---|
| bridge | `Bridger`: sneak bridging backwards along +x two blocks above the ground; sneaks from about half a block before the edge, looks 81-84 deg down at the last block's east face, clicks once the pick lands on it; pauses and looks around now and then | 15+ blocks |
| parkour | `Parkour`: a seeded lane (`Parkour.course`) of platforms one block up with gaps of 1-4 and one-block steps, there and back; jumps somewhere in the last half block before an edge, walks short gaps now and then, climbs back on after a miss | 8+ gap jumps landed |
| swim | `Swimmer`: a 10 x 6 pool three deep; swims with jump held, sinks now and then, climbs out against the bank, walks and sprints on it | 200+ ticks in water |
| pvp, pvp-blockhit | two `Fighter`s against each other: click rate drifting every second (5.5-12 and 7-14 CPS), motor noise that grows with the turn (`Aim.motorNoise`), jump approaches, block-hits with a sword | 15+ attacks each |

Fails on any confirmed violation of any bot (all are legit), too little activity, a lost connection, a missing trace
or a plugin error. Unconfirmed failures are listed in the report (`live-humans-report.md`) but do not fail it.

Each bot's trace is copied to `live-test/build/live/humans/corpus/synthetic-legit_<behaviour>_<link>_s<seed>.actrace`
with `manifest.tsv` (behaviour, client, link, RTT, jitter, loss, seed, fps, sensitivity, activity, failures, confirmed).
CI uploads the folder in artifact `live-test-build<run>`; sets of it are kept in the private data repository under
`synthetic/` (labelled synthetic: scripted clients, no real players). `live.humans.debug=true` prints every bot's
position every 5 s.

### Newer clients through ViaVersion (`-Dlive.scenario=via`)

The same server with ViaVersion 5.13.1 (GitHub release, SHA-256 checked, `TestServer.via`). ViaVersion 5 needs Java
17+, so the server runs on `live.java17` (default: the test JVM) with `use-native-transport=false` (the 1.8 server's
Netty 4.0 epoll transport cannot read buffers on Java 17+). Bots (`ModernBot`) join as 1.12.2 (protocol 340), 1.16.5
(754), 1.20.1 (763) or 1.21.4 (769): their own handshake and login, 1.21.4's configuration phase (brand, client information, known packs,
keep-alive, ping, finish), and packet ids taken from ViaVersion's own packet enums (`ClientboundPackets1_12_1`,
`ServerboundPackets1_12_1`, `ClientboundPackets1_16_2`, `ServerboundPackets1_16_2`, `ClientboundPackets1_19_4`,
`ServerboundPackets1_19_4`, `ClientboundPackets1_21_2`, `ServerboundPackets1_21_4`, the 1.20.5/1.21 configuration
enums). The game logic is `Bot`'s; packets are read into the 1.8 layout and written in the release's own. Rules of the
release (`Protocols`, `docs/CLIENT-1.9.md`):

- `LocalPlayer.sendPosition`: the reminder counts first (a position every 20 ticks, 1.8 every 21), the move threshold,
  a rotation when it changed, a status-only packet only when onGround (1.21.4: or the horizontal collision) changed,
  otherwise nothing; 1.21.4 ends every tick with `CLIENT_TICK_END` and sends `PLAYER_INPUT` when the keys change,
  before the sprint/sneak commands.
- Physics: the core's `PlayerPhysics` with the release's own movement branches (`ClientWorld.protocol`), so PredictionA
  judges these bots too.
- Combat: attack, then swing; the sprint hit's slowdown only with the attack charged above 0.9 (ViaVersion gives the
  attack speed 20, so it always is); the pick without the 0.1 border, with the current yaw, 1.21.4 with the 1.13+ look
  formula.
- Other players (`RemotePlayer`): near teleports and rotation-only packets by the release ("Other entities" in
  `docs/CLIENT-1.9.md`); 1.8.9's rules gave legit 1.16.5 and 1.20.1 bots HitboxA failures no such client can cause.
- Teleports confirmed before their answer, and answered in the rotation the release stores (`Protocols.teleportYaw`:
  1.19.3+ keeps the yaw as sent; the bots took it `% 360` on every release until 2026-12-23, so a server correction
  several turns round gave a legit 1.20.1 bot BadPacketsJ and PredictionA), transactions answered as 1.12 transactions or
  1.21.4 pongs, keep-alives on the network thread, chunk batches acknowledged, `PLAYER_LOADED` after the first position (1.21.4), and the own
  entity's sprint flag and movement speed attribute (1.21.4: registry id with the player's base 0.1, modifier
  `minecraft:sprinting`) from the server.

Judged counts (`BlockCheckCounts`): before the bots leave, the test reads `/ac info <bot> verbose` ("judged against blocks") of every moving
legit bot and fails if PredictionA or PhaseA judged less than one tick per second for a version, or
InteractA nothing for a version whose bots build. A check that does not know the client's blocks judges nothing and
flags nothing, so only the counts show it. With `Session.followsBlocks()` false for 1.9+, PredictionA judges
0 ticks and the test fails; PhaseA and InteractA read the server's world and go on judging.

Worlds (`ModernChunks`): chunk data of each format (1.12 values spanning longs; 1.16 packed per long with heightmap
NBT and biome array; 1.18+ paletted block and biome containers per section, NBT without root name from 1.20.2), block
updates (1.14+ position layout) and section updates (1.12 multi-block, 1.16.2+ section position and varlongs, 1.16.x's
trust-edges flag). 1.13+ state ids map to 1.8 blocks with tables generated from vanilla's `blocks.json` report
(`live-test/tools/modern_blocks.py` → `src/main/resources/modern-blocks/<release>.tsv`); unknown states count as
stone. Ticks of unloaded chunks are skipped like the client does. 1.8 builds courses only in loaded chunks, so a bot
stands in the middle of its course while it is built (`setupX`).

Roster: PvP pairs of every release and a 1.21.4 player against a 1.8.9 one; sneak bridging and parkour of every
release, a walker per release (and 1.8.9), and swimming on 1.12.2, all straight; at 150 ms the PvP pairs and the
1.16.5 and 1.21.4 bridgers and parkour runners; and two controls (a 3.4-block reach cheat on 1.12.2 and on 1.21.4
against a dummy of the same release), which must be caught by ReachA/B or HitboxA/B and stay out of the corpus.
Swimming stays on 1.12.2: 1.13+ water (swimming pose, the water-drag changes) is not in `PlayerPhysics`. Report
`live-via-report.md` (it also lists the 1.21.4 attribute ids and bases the bot saw), traces in `via/corpus/`.
`-Dlive.humans.blocks=true` prints the blocks around each bot and every chunk and block update with
`live.humans.debug`.

One walker per release (`VDie...`) is killed every 15 s and clicks Respawn after 1.5-3 s (Spigot 1.8.8 sends two respawn
packets per death): a new player entity with its first packets, and on 1.21.2+ the teleport ViaVersion adds after each
respawn (position 0 0 0 relative, yaw -180), whose confirmation it drops while the position answer goes on to the server.
First run (120 s, 7 deaths each): 0 flags.

### Blocks set by commands (`-Dlive.scenario=arena`)

40 legit 1.8.9 bots on the lines below jump for 40 s while the console sets and removes blocks over them, 4 or 10,000 at
a time for each: no Bukkit event, whole sections in one packet, and a server that stalls and catches up
(`docs/checks/prediction.md`, "Blocks changed without an event"). Report `live-arena-report.md`.

### PvP under ping, jitter and low FPS (`-Dlive.scenario=pvp`, `viapvp`)

The fights where false flags hurt most, all legit. `pvp` is 1.8.9 (45 bots), `viapvp` the same roster on 1.12.2, 1.16.5,
1.20.1 and 1.21.4 (84 bots, without block-hitting). Reports `live-pvp-report.md` and `live-viapvp-report.md`, traces
in `pvp/corpus/` and `viapvp/corpus/`.

- **Lines**: clean, 60 ms, 80 ms with ±35 ms jitter each way and 2 % loss (`jitter`), 150 ms, 300 ms with 3 % loss.
  `LagProxy.Profile.fastRetransmit()` sends a lost segment again as TCP does. The server's kernel (Linux) does it once
  one later segment has arrived and a round trip and a quarter have passed, the client's (Windows) after three later
  ones; either after the retransmission timeout at the latest. Without it every loss stalls the line 200-400 ms, which
  real connections rarely do. Until 2026-12-23 the server waited for three too: a lost packet then held a 60 ms line for
  170 ms every time, which BacktrackA took for a cheat's fixed delay (#467).
  Measured on Linux 6.18, one packet per tick, every hold: 105 ms at 54 ms round trip (a tick and a round trip), 379 ms
  at 300 ms (a round trip and a quarter).
- **Frame rates**: one bot of each pair and the bridger run at 12-30 fps, the other at 60 or 144, with frame hitches of
  up to 350 ms (`Bot.hitchPerSecond`).
- **Styles** (`Duelist`): `combo` (W-tap, S-tap or shift-tap after hits, strafing), `knockback` (Knockback II sword, jump
  resets), `blockhit`, `bridgefight` (on a narrow bridge). `Bridger` runs a low-fps sneak bridge.
- **Aim**: each fighter turns with a corpus player's hand (`HumanHand`, `docs/HUMAN-MODEL.md`) at that player's
  sensitivity.
- **Control**: one 5 % speed bot per release. It must be *confirmed* by PredictionA, so a check that silently stops
  judging a release fails the run. That is how the first fault below was found.

Found by these bots (2026-12-22), all fixed with a regression test:

| Fault | Effect |
|---|---|
| Chunks and blocks sent to 1.9+ clients were not followed (`Session.followsBlocks`) | PredictionA and VelocityD never judged a 1.9+ client on a live server |
| `UseRotations`: the first tick after a teleport (1.17-1.21.1) was taken for a use-item rotation | the tick was lost: PredictionA failed after teleports |
| `TeleportQueue` held 16 entries; Spigot repeats a teleport for each late packet, 50 at 300 ms | the answers past it counted as ticks: TimerA confirmed |
| VelocityB/F: a 1.21.2+ jump keeps a higher knockback, but still adds the sprint jump's push | VelocityB failed on jump resets |
| A sprint hit in a tick that moved too little to send a packet was not tried before the next one | PredictionA confirmed an S-tap |
| 1.14-1.18.1: a sideways move near zero counted as a wall (`Entity.move` compares with `Mth.equal`) | the bots' own physics stopped the sprint: PredictionA (NoStop) |
| CriticalsD took the ground's held share, read from at most 40 ticks, for the line's exact rate (#428) | CriticalsD confirmed on unsteady lines |
| KnockbackDelayA (removed since) and B took 3 of 10 held knockbacks for a cheat where jitter holds 5 % of all answers (#441) | KnockbackDelayA confirmed on an unsteady line |
| TimerA forgot how long a 1.9+ client's frame was once it answered more than about two transactions a tick | TimerA confirmed after a freeze of 0.3 s in a fight |
| Adaptive strictness tightened TimerA to 15 ms, under a slow client's frame (`AnswerFrames.floor`, #428) | TimerA confirmed for low-fps players another check had flagged |

`LiveHumansTest` has no list of known false flags: any confirmed flag on a legit bot fails the run. The report then
holds what the bot's trace has around its first confirmed flags (`FlagWindow`): moves, transactions, own velocities,
teleports and block changes.

## Platform CPU (`LivePerfTest`, B4)

The same load (40 bots fighting in pairs, most within tracking range of each other) on plain Paper and on Paper +
PacketEvents + plugin; server CPU per thread group from `/proc/<pid>/task` over the window, `/ac perf` and
`/ac perf detail` from the same window, and the main thread's measured extra next to what `/ac perf` shows. See
`docs/PERFORMANCE.md`.

Profiling the server: async-profiler (`asprof -d 28 -e itimer -i 1ms -t -o collapsed -f out.txt <pid>`) attached once
`Perf measurement reset.` is in `perf-on/console.log`, or a flight recording through `live.serverArgs`.

## API (`LiveApiTest`)

`-Dlive.scenario=api`: LiveHelper's `liveapi` uses Cryon's API as another plugin would ([API.md](API.md)). A flying bot is flagged
and set back; exempt from `Movement` it is neither; afterwards it is flagged again, and the plugin stops its setbacks and
then its ban. Every event must come on the main thread.

## Anti-ESP (`LiveShieldTest`)

`-Dlive.scenario=shield`: one bot is hurt, healed and given Health Boost, Speed, Absorption and a stack, with its health on the
scoreboard before the second bot joins. Both write down every packet about the first one: its own client must be told the
real values, the other must not be told one of them, nor that one changed ([checks/anti-esp.md](checks/anti-esp.md)).

## Shaded PacketEvents (`LivePacketEventsTest`)

PacketEvents is shaded and relocated into the plugin jar: its own instance, its handlers named after the plugin
(`pe-decoder-cryon`, `pe-encoder-cryon`). Two servers: the plugin alone, and next to the standalone
PacketEvents plugin (what another plugin may need). On each, a reach cheat must be flagged and a legit walker not,
before and after three `/reload`s with nobody online; every connection must carry our handlers exactly once (and the
standalone's once); no thread may be left behind by the reloads (by name; Bukkit's async scheduler pool and the JDK's keep-alive timer
come and go on their own). LiveHelper's `livepipe`
prints each player's netty handler names. Report: `live-packetevents-report.md`.

The first server also starts with a `config.yml` from before the merged checks (`MenuTour`): its values must have moved with
`config-before-merge.yml` beside it, and an operator opens every check in `/ac menu` and turns one off and on.

The plugin loads after a standalone PacketEvents (`softdepend`), so the order on every connection is fixed:
`decompress, pe-decoder-cryon, pe-decoder-packetevents, decoder` and
`compress, pe-encoder-cryon, pe-encoder-packetevents, encoder`. Inbound we read each packet before every
listener of the other instance (as `InboundBridge` at `LOWEST` does on our own); outbound we read the bytes after
the other instance's listeners changed them (as `OutboundBridge` at `MONITOR`). `HitHoldBridge`'s "after every other
plugin" holds only for plugins on our instance: a plugin on another PacketEvents sees a held attack when it is
released.

## Modern server (`LiveModernServerTest`)

The same jar on Paper 1.21.11 (build 133, SHA-256 checked, kept in the cache folder) with Java 21
(`docs/design/multi-server-version.md`, phase 2):

- Without `-Dcryon.modernServer=true` the plugin must refuse the server, and a client must still join it.
- With it, two 1.21.11 clients (`ModernClient`: login, configuration phase, teleports, a circle at 20 ticks per second)
  play 15 s, are teleported (at join, by a spawn plugin, absolute and relative) and sent back to the configuration
  phase for two seconds (LiveHelper's `livereconfigure`), which ends the session and starts a new one. (Each player
  only once it has answered every keepalive: Paper drops an answer that arrives after it sent the start of that phase,
  and then kicks the player for answering the next one "out-of-order", with or without this plugin.) Every ping and
  teleport the client answered must be in its sessions (the last five pings may be on their way when it leaves), with
  no latency anomaly, no packet of another phase and no plugin error in the server log. They also play through
  `/tick rate` 10, 40 and 7, a freeze, and a third client joins at rate 10: none of the three may be flagged.
- The two also fight: they see each other as `RemotePlayer` shows other players (`ModernPlayer`, on `ClientEntityView`),
  run circles of 0.2 blocks a tick, sneak, follow the other with a hand (`ModernHand`: reaction time, whole mouse counts,
  9 clicks a second with human gaps) and hit only what their own pick finds within their reach. Meanwhile `/rotate` turns
  them, absolutely, relatively and to face the other; every such rotation the client answered must be in its session.
  After 15 s `/attribute` gives one of them a reach of 4.5 and the other a scale of 1.6. At least 90 % of their hits must
  be judged, some from beyond 3 blocks, and none flagged (one unconfirmed failure of a check in
  `CHANCE` in the test, such as AutoClickerH on clicks that are even by chance, is no flag).
- Ten clients cheat. Each must be flagged by its own check (first in `CHEATS`), and by no check that its cheat does not
  explain:

| Client | Cheat | Must flag |
|---|---|---|
| TIMER_FAST, TIMER_SLOW | 1.1x and 0.8x timer | TimerA, TimerB |
| DROPS_PINGS | every 20th ping unanswered | BadPacketsA |
| IGNORES_TP | a teleport ignored | BadPacketsM |
| REACH | hits from up to 4.2 blocks | ReachA |
| HITBOX | hits on boxes grown by 0.3 | HitboxA |
| NO_SWING | attacks without a swing | KillAuraA |
| MULTI | hits everyone near in one tick | HitboxA, KillAuraM |
| SNAP | looks at its target only for the tick of a hit | KillAuraG |
| CLICKER | a click in every tick | AutoClickerD |
| PLACER | clicks the middle of a block without looking at it | InteractF |

- `/cryon trace` records both clients. One of them first places obsidian, puts an end crystal on it with the off hand,
  swaps its hands, digs, draws a bow and clicks in its inventory (`ModernClient.startWork`): the trace must hold exactly
  those clicks with their items and blocks. The replay of each trace through every check of a modern server must judge the
  hits the server judged, without a failure (`ModernTrace`).
- The clients run frames as vanilla does: the packets that came since the last frame, then the ticks that are due, at most
  10. `-Dlive.seconds=300` makes the fight longer; stopping and continuing the test process or the server meanwhile
  (`kill -STOP`, `-CONT`) shows what a freeze does to the checks.

Report: `live-test/build/live/live-modern-report.md`.

### What a client sees, block for block (`LiveModernBlocksTest`)

Two 1.21.11 clients with lag, one in survival and one in creative, dig and build in the same 5x4x5 blocks where four
chunks meet (`ModernBuilder` on `ModernWorld`: the client's own copy of the world with its predictions), while LiveHelper's
`liveblocks` sets blocks with and without physics, shows blocks to one of them alone, sends chunks again and cancels 15 %
of their clicks. LiveHelper writes down what `ClientBlocks` says of every cell for every tick of the clients; the test
compares it with what they saw. A cell it calls certain and that was not so fails the test; unknown cells may be at most
40 % in so dense a mess. `-Dlive.blocks.seconds` (60) and `-Dlive.blocks.seed` (1). Report:
`live-modern-blocks-report.md`.

### Phase (`LiveModernPhaseTest`)

Four 1.21.11 clients with lag run through an arena (`ModernWalker`: the 1.21.11 client's collisions, steps and poses,
`ModernMover`): one half holds a block of each of some 80 shapes and four doors, the other is dug and built in by the
clients and by `liveblocks` as above. Their collision boxes are the server's own (`getCollisionShape`), not Cryon's. Two are
legit and may not be flagged at all; one walks through walls and one falls through floors every five seconds, and both
must be caught by Phase. What Cryon said of the changing half is compared with what the four saw, as above.
`-Dlive.phase.seconds` (60) and `-Dlive.phase.seed` (1). Report: `live-modern-phase-report.md`.
