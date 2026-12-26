# ScaffoldA-ScaffoldF, ScaffoldH, ScaffoldI

Code: `core/.../check/scaffold/`: `ScaffoldChecks` gets the clicks and judges A, B and C, `LookBack` D and I,
`BridgeTurns` D's second rule, `EdgeTie` A at an exact block edge, `AnchorRule` E, `ClickedBlocks` F and H. Uses the platform's `placeTarget` record (block position and cursor bytes of
every `C08` with a face, added with FastPlace). New checks: alert and `violations.log` only, `ban-vl: 0`, nothing
cancelled.

| Check | Fails | Targets |
|---|---|---|
| ScaffoldA | the eye is behind the clicked face (inner side of its plane through the hit point) | Scaffold/place modules that click faces they cannot see (e.g. the top of the block they stand on from below, sides from the wrong side) |
| ScaffoldB | no ray along the tick's look passes through the hit point | Scaffold without rotations, rotations a tick late, "silent" place packets |
| ScaffoldC | the hit point is farther from the eye than 4.5 (5.0 creative) | BlockReach, far place |
| ScaffoldD | the look turned 20+ degrees in one tick into a look held 1-3 ticks around the click and as far back the next tick; second rule: 8 bridge blocks in a row placed from the ground without shift while walking straight off each edge, each hit only with the pitch of its click's own tick | Scaffold/Tower with silent rotations that face the block only for the click; keep rotations that walk backwards and turn onto each block as they click it |
| ScaffoldE | the click hits the same point (to 0.002 block) as the last click although the last look, from the new eye, lands 3/16+ away, for the second time in a row | rotations computed to a fixed point of the block (face centre, corner, edge) |
| ScaffoldF | the clicked block was air, water, lava or fire on the client's screen | AirPlace, LiquidPlace (bridging over water/lava), place packets built by hand with a wrong block |
| ScaffoldH | the hit point is not on the face the click names (full cube: cursor byte 0 or 16 along its axis; slab-like boxes: their own face) | Scaffold modules that name a side face while the cursor sits on a face in view, packets built by hand |
| ScaffoldI | the look came back bit for bit to a look it had at most 30 ticks before, after turning 30+ degrees in yaw and 10+ in pitch away for a block click | Scaffold, telly, keep-Y and tower modules with silent rotations that hand the camera's own look back, however slowly they turn |

## Model (1.8.9 client)

`Minecraft.runTick()` picks the clicked block once at the start of the tick: `EntityRenderer.getMouseOver(1.0F)` casts
a ray from `getPositionEyes(1.0F)` (the position at the end of the previous tick, i.e. the last reported position,
plus 1.62, 1.54 sneaking) along `getLook(1.0F)` up to `getBlockReachDistance()` (4.5, creative 5.0).
`EntityLivingBase.getLook(1.0F)` uses `rotationYawHead`, updated during the tick, so the yaw of the previous tick; the
pitch is live and is sent at the end of this tick. Like `AttackGeometry`, every candidate is tried: yaw of the previous
tick, of this tick and of the last tick-ending packet before a teleport answer; pitch of this and the previous tick;
both eye heights for one tick after a sneak change.

`PlayerControllerMP.onPlayerRightClick` sends the hit point as `(int) ((float) (hit - block) * 16.0F)`, so the true hit
point lies in a 1/16 cube. All three checks test that cube.

Slack: 0.03 when the last flying packet omitted the position (`OMITTED_POSITION_RADIUS`), plus 0.01 for float rounding.
Every rotation candidate is tried with the vanilla table, OptiFine Fast Math (up to 3.2e-3 rad off, Lunar/Badlion) and
accurate sine, each exactly (since 2026-11-19; before, Fast Math could fail ScaffoldB at 4+ blocks). `margin` (blocks) adds to it.

## 1.9+ clients (2026-12-22, #303)

Judged as version branches of the same model, only flags (`docs/CLIENT-1.9.md`, Scaffold, Tower and FastPlace):
`version.BlockPick` gives the release's eye heights (1.27 crouching from 1.14, 0.4 swimming from 1.13), look formula,
pick yaw (head yaw up to 1.10, the current yaw from 1.11, from 1.21.11 also the previous one: the item pick) and move
threshold; a client that skips idle ticks never has an exact eye and may have picked with the previous tick's rotation,
once per tick it skipped (`SkipClock`). A click only the eye of a lower pose explains (a sprinting 1.13+ client's that may
swim; also one that has a lower pose for want of room, without shift or sprint) is judged without
that eye unless the main thread finds water or a low ceiling around the player (`PoseClicks`). E judges a sprinting
1.13+ client's clicks where the upright eye hits, and takes a skipped tick for a look that only grazes the clicked cell's
cube; D counts the skipped ticks a turn may have been held; G compares the turns whose click cannot have come from the
look before. H accepts the 1.14+ hit at the eye inside the clicked block, F accepts fire from 1.16. The bridging
simulator as a vanilla client of 13 releases: 0 failures; a scaffold module is confirmed on every release; a 1.14.4 ninja
bridge judged as 1.8.9 fails ScaffoldB about 130 times a run.

## Skipped (honest limits)

- ScaffoldA is skipped while the eye (with slack) may be inside the clicked block: the ray then starts inside it (tall
  grass, sugar cane, a flower at head height) and leaves through any face.
- ScaffoldB is skipped in a tick where the server set the rotation (S08 or respawn).
- Nothing is judged while riding, in a possible spectator mode, or while the camera may be on another entity (S43).

## Buffer and cost

A failure adds `1 + min(1, miss / w)` (w = 0.5 block for A and B, 1 block for C); a passed click removes `decay`.
Defaults: threshold 2.5, decay 0.05, margin 0. Cost: fixed arrays for at most 8 clicks per tick, up to 72 ray tests
per click (2 eye heights, 3 yaws, 3 pitches, 4 trig variants; duplicates skipped), a bisection only on failure;
nothing allocated unless a failure is reported.

## ScaffoldD: turned to the block only for the click (2026-12-08)

Silent rotations send the look that faces the block in the flying packets around the click while the camera stays
where the player looks; the server sees the look jump to the block and jump back. Over ticks `t-5 .. t+4` around a
click in tick `t` (the flying packet that ends it): a look held from tick `s` to `e` (1-3 ticks, `s <= t`,
`e >= t-1`, so it holds the look of the pick) is a snap when

- the turn into it (`s-1 -> s`) and out of it (`e -> e+1`) are both at least 20 degrees (`m` = the smaller, angle =
  hypot of wrapped yaw and pitch change; `margin` adds degrees),
- the held look and the tick before the turn in (`s-2 -> s-1`) and after the turn out (`e+1 -> e+2`) move at most
  `0.25 m` per tick and over the hold,
- the look after the return is within `0.35 m` of the look before the turn in.

A human turning to a block behind and back speeds up and slows down over several ticks, so the calm tick on each side
excludes it (a unit test turns 180 degrees over 6 ticks, clicks and turns back: 0 failures). Judged 4 ticks after the
click; skipped when the server set the look, the camera was away or the player may ride in the window. Several clicks
in one tick count once. +1 per snapped click tick, `decay` (0.25) per calm one, threshold 2.5: three snapped clicks
close together confirm; one flick-clutch (look down, place, look up in one tick each) does not.

**Measured.** All 175 traces (corpus and project folder): 98 click ticks judged, 0 snaps. Over every tick of play
(as if each tick had a click, 445,000 ticks): the pattern with 20+ degrees occurs only in cheat traces (Vape HitFlick,
a killaura snap) and in `legit-hitflick-delta002` (a human doing deliberate flicks: 10 in 739 ticks, no block clicks).
So a human who flick-places three blocks in a row can fail it: a known risk until bridging/clutch traces exist.

### Second rule: a turn onto each bridge block in its click's tick (2026-12-24, #126)

Code: `BridgeTurns` (own buffer, ScaffoldD's settings, its own step history and face geometry; `ScaffoldChecks` hands
over each click after ScaffoldB and casts the rays); unit tests
`BridgeTurnsTest`; simulated module `BridgeSimulation.Rotations.BACKWARDS`, legit hand without shift
`BridgeSimulation.bareEdgeShare`.

**Idea.** Keep rotations never turn back, so the first rule has nothing to see: the module looks behind the player
the whole time, walks backwards without shift and turns its pitch onto each new block's outward face. Walking off an
edge without shift leaves about 1.4 ticks (0.3 blocks at 0.216 per tick) before the player falls. From an eye past the
edge, a look held still meets the face below it for at most 0.115 blocks of that walk (from 1.62 to 2.62 below the
eye, at most 0.3 past the edge, for any pitch and yaw), and with each block the edge comes 0.08 blocks later in the
stride (5 x 0.216 - 1), so a still look places at most two blocks in a row this way. To go on the look has to be on
each face in the one tick it can be hit. The module turns there in that very tick; a hand cannot see where the edge
falls in a tick.

**Rule.** A bridge block is a click on a side face of the block the feet stand level with. It is judged when the click
came from the ground, upright for certain (no sneak, no sneak change), ScaffoldB found a ray, the server did not set
the look, no tick was skipped, and the last tick walked at least 0.2 blocks off the clicked face (walking: 0.216, the
5th tick from a stand). It turned when the pitch changed in the click's tick and no ray with an earlier pitch (the last
packet's and the last tick-ending one's, each moved `margin` degrees towards the click's), with any candidate yaw and
from any of the click's eyes, meets the face (grown by the position slack). Every bridge block that is not judged, or
judged without a turn, ends the run, as do 40 ticks without a bridge block and a teleport. From the 8th turned block
in a row each one fails with weight 1.25 against ScaffoldD's threshold (2.5): the 9th confirms. A judged block without
a turn takes the decay (0.25). Same mitigation as ScaffoldD.

**Measured (2026-12-24, legit, simulator, 30 seeds of 5 minutes each, the rule's own counters).**

| Bridge | Blocks placed | Falls | Judged blocks | Turned | Longest run | ScaffoldD failures |
|---|---|---|---|---|---|---|
| Ninja, speed, telly, tower hands | 63,334 | 2,918 | 0 (shift, or in the air) | - | 0 | 0 |
| The ninja hand without shift at every edge | 674 | 6,587 | 122 | 33 | 2 | 0 |
| The same at half the edges | 1,463 | 5,562 | 137 | 22 | 2 | 0 |

A hand's pitch trembles, so a block it does place has often just come under the crosshair (33 of 122), but a still
look reaches two in a row at most, and the hand falls on the third. Legit sweeps with the rule, 60 seeds of 5 minutes
each (`BridgeSimulationTest`'s check over 480 runs): ninja, speed, telly, tower, and the ninja and speed hands without
shift at every and at half of the edges: 0 flags in the building scope. The corpus (242 traces) and the fuzzer (22
tests): 0. The keep-rotation module is caught (`sim-scaffold-backwards`, `BridgeSimulationTest`, the red team's
`scaffold-backwards`); its measurements by setting are in Cryon-data. The rule requires more testing with real
bridging traces (none exist yet, see "Traces needed").

**Cost.** Only bridge blocks the gate lets through cast rays: at most 6 rotations by 3 trig variants against a thin box
(the face), no allocation unless a failure is reported. Every tick: the last position and step (5 assignments).
`ScaffoldChecks` per client tick, main and this change (best of 300 replays of a 5-minute bridge trace, a replay
without checks subtracted, sandbox JDK 21; differences under about 40 ns are noise): legit ninja 226 / 258-282 ns,
telly 305 / 265-271 ns, the ninja hand without shift 85 / 101-106 ns; the keep-rotation module 352 / 748-784 ns (its
failure reports). Allocated: 0 bytes on the three legit traces, about 2 KB per reported failure.

**Fixed 2026-12-24 (ScaffoldA, a click exactly on a block's edge).** The legit hand without shift is teleported back
onto the bridge after each fall, to a block's centre with a yaw rounded to whole degrees. With a yaw of 45 degrees the
ray meets a block exactly at its corner, on two of its planes at once, and `Block.collisionRayTrace` names the first
of west, east, down, up, north, south, which may be the face whose plane the eye is behind: 2 false ScaffoldA flags
in 12 runs. ScaffoldA now passes a click whose candidate ray passes through the edge of the named face with a later
face of that order the eye is in front of (within double rounding, 1e-4, plus the position's own slack, not the 0.01
of ScaffoldB). A face that comes earlier than the one the eye sees still fails, since the tie would have named the
earlier one. Code: `EdgeTie`; the face and edge boxes of both come from `FaceClick.planes`. The simulator's pick broke
such ties in another order (now vanilla's).

**Fixed 2026-12-21 (ScaffoldB, legit tunnel-mining trace).** With the head inside the clicked block (suffocating in a
tunnel wall) the pick starts inside the block and leaves through the clicked face; with the position up to 0.03 old
the exit point moves along the face, and two clicks failed ScaffoldB by 0.01-0.03. ScaffoldB now skips a click while
the eye may be inside the clicked block, as ScaffoldA already did. A scaffold module never clicks the block its head
is in, so nothing is lost.

## ScaffoldE: the same point of every new block (2026-12-08)

Aim computed to the block hits a fixed point of it: the face centre, a corner, the nearest edge. Each click with a
known look (ScaffoldB found a candidate ray through the hit cell) is compared with the previous one (same face, at
most 20 ticks before, no sneak change): cast the previous click's look from this click's eye onto this face's plane.
If it lands at least 3/16 block (plus slack and `margin`) from the centre of this click's 1/16 cell along a face axis,
the aim had to move to hit this cell. Then: the same cell as the previous click for the second (or later) time in a
row is +1, the first repeat counts nothing, another cell is `decay` (1.0). Threshold 3.5: five such clicks in a row
(confirmed at the same click as before, 2026-12-19). Where the old look still lands on the cell (standing still, towering
straight down, bridging with a fixed look at the same step) nothing is judged, so the same cell then is no evidence.

**Measured.** 20 clicks judged on real traces, 0 failures. A human landing on the same of about 256 cells after moving
the aim has a chance of a few percent per click; five in a row is the confirmation.

**Fixed 2026-12-19 (live test, PR 331 run 778).** The legit bot LegitBuilder (aims at a random point of the middle
8x8 cells of the top face, ~27 chained clicks per run) once hit cell 8,16,8 twice in a row, 2 blocks apart: one
unconfirmed failure (buffer 1.00 of 4.5). That is chance (about 1 in 64 per click pair, ~10-30 % per run for the bot),
not computed aim. A single repeat no longer fails; two repeats in a row (about 1 in 4,000) do.

**Fixed 2026-12-20 (live test, legit player).** Standing still and clicking the west face of a ladder over and over
(cursor x 14/16) failed twice: the previous look was measured on the cube's plane (x 0) instead of the ladder's face,
so it "missed" the cell by 0.48. Only clicks on the cube's face (cursor 0 or 16 along the face's axis, every full
block) are judged now; a click on a smaller shape also breaks the chain.

**Changed 2026-12-21 (#146, external review, bridging simulator in #39): the same point, not the same cell.** A hand
that aims at a face's centre lands on a cell corner (cells 7 and 8 on both axes), and a backwards bridge holds the hit
in a narrow band (sneak edge, steep pitch), so the same cell repeats far more often than 1 in 64. A player standing
still and placing a row along a wall, aimed at each block's face centre with 0.2 deg of noise, failed E 39 times in
40 runs of 21 clicks (none confirmed); the bridging simulator flagged a speed bridge on 2 of 40 seeds. Now a repeat
needs the same hit point within 0.002 block on both face axes: the point where the candidate ray ScaffoldB matched
(its rotation, trig variant and eye) meets the face's plane. Computed aim lands there to float precision. Unit test
`standingStillRowAimedAtFaceCentresPassesE` (0.2 deg, 40 runs: 0 failures; 200 runs at 0.1 deg: 8 failures, none
confirmed; at 0.05 deg, below one mouse step at the default sensitivity, the first confirmation appears). The look
cast for the 3/16 shift now uses the matched trig variant too.

## ScaffoldF: clicked air or a liquid (2026-12-11)

`Minecraft.runTick` sends a `C08` with a face only for `objectMouseOver.typeOfHit == BLOCK`, and the pick
(`Entity.rayTrace` -> `World.rayTraceBlocks(start, end, false, false, true)`) only stops at a block whose
`canCollideCheck(state, false)` is true: never air (`BlockAir`), fire (`isCollidable` false) or a liquid
(`BlockLiquid.canCollideCheck` needs `hitIfLiquid`). A miss is sent as an item use (face 255). So a block click on a
cell that held air, water, lava or fire on the client is a module that builds the packet itself: AirPlace, LiquidPlace
(Liquids/LiquidInteract: placing against water or lava to bridge over it; CraftBukkit places into the clicked liquid,
it is replaceable) or a scaffold that computes a wrong neighbour. Exact, no margin.

**What the client held.** The verdict needs the block as it was on the client's screen at the click, not as it is
when the main thread looks. `BlockSync.clickTarget` (network thread, before the click marks the block) keeps the
click only if the chunk and the block were settled at the client's acknowledged sequence (no block change, dig or
click the client may not have processed, nothing within 3 s). `drainClickTargets` (main thread, next server tick)
then reports the block only if nothing but the click itself touched it since: the record started with this click,
only the click's own marks (`CLICK_ONLY`/`PLACE_ONLY`) and at most the echo of one state; no block event by anyone
else (`RecentChanges.changedByOther`), no ghost, chunk loaded. The state is the world's (which must equal the echo,
if one was sent), or, if the server placed into the clicked block, the state the placement replaced
(`BlockPlaceEvent.getBlockReplacedState`). CraftBukkit ignores clicks on air (`PlayerInteractManager.interact`
returns at `Blocks.AIR`), so an air click leaves the world as it was.

**Legit cases ruled out.** A click on the client's own block that the server refused (placed in the previous tick,
the air echo not processed yet): the block was marked by that placement, so it is not settled. Another player
breaking the clicked block in the same tick: a block event. Ghost blocks a plugin sent with `sendBlockChange`: ghosts.
A block the server changed without an event and had not sent when the click was made (`RecentChanges.unsentLately`: the
unsent blocks of this drain and the last): a trapdoor placed without the block it hangs on breaks on the server when it
is clicked (found on a server, 2026-12-25), and the answer to the click already says air. NukerB skips those too. Air the
server did not change is still judged. Not covered: a block set to air by another plugin's task that runs after this
tick's drain and is sent in the same tick; one such click is one unconfirmed failure.

**Measured.** All traces with blocks (corpus, archive, project folder): 192 block clicks whose block was known and untouched for 3 s (traces in both the corpus and the project folder count twice), 0 on air or a liquid. No
AirPlace/LiquidPlace trace. Unit tests: `BlockSyncTest` (air with a sword and a block, a block, the own refused
block, a liquid the placement replaced, every foreign change), `ScaffoldChecksTest.clickOnAirOrLiquidFailsScaffoldF`.
Replay: traces from 2026-12-22 also record the box the platform read each tick (`traceScan`), so a cell with no block
record there is confirmed air; `CorpusTest` judges F and H on a click whose cell has been known for 3 s (older traces
have no scan box and are not judged). +2 per failure, `decay` 0.05 per click on a
real block, threshold 2.5: the second within 30 clicks is confirmed. Alerts, ban-vl 0. Cost: the click and one map
lookup on the network thread, one block read per click on the main thread; fixed arrays (16 clicks per tick).

## ScaffoldH: the hit point is not on the named face (2026-12-20, #47)

**Rule.** `Block.collisionRayTrace` returns the face the pick's ray entered and a hit point on that face of the block's
box; the client sends `(int) ((float) (hit - block) * 16.0F)` per axis. On a full cube the face lies at 0 (down,
north, west) or 1 (up, south, east), and the `(float)` cast removes the double error of `getIntermediateWith*Value`
(also at 30 million: the error is far below a float step at 1.0), so the byte along the face's axis is exactly 0 or 16
and the other two are 0-16. Any other value is a packet the pick never builds. The server places at `block + face` and
uses the cursor only for orientation, so a module can name a side face while its cursor sits on a face in view, and
ScaffoldA/B (which build the face from the cursor) pass it. Exact, no margin, +2 per failure, `decay` 0.05 per passed
click, threshold 2.5: the second within about 40 clicks is confirmed. Alerts, ban-vl 0. 1.7 clients send the same
bytes from the same 1.7.10 pick.

**Which clicks.** Blocks whose pick box is the whole cell in every state (`ClickedBlocks.pickFullCube`: the full
collision cubes of `BlockShapes` without farmland), and since 2026-12-21 (#146, external review) boxes that span the
whole cell in x and z with a height the state alone fixes (`ClickedBlocks.slabBox`, from the 1.8.9 and 1.7.10
`setBlockBounds`): single slabs (bottom 0-8, top 8-16 with data bit 8), farmland (15), snow layers ((layers) x 2),
carpet (1), bed (9), enchantment table (12), daylight sensors (6). On those the named face must lie at the box's
sixteenth (down at the bottom, up at the top), and a side face's y byte within the box. Stairs, chests, fences, panes
and other shapes whose box depends on neighbours or is not on whole sixteenths are skipped, not guessed. The client's
own fresh placement is judged on full cubes and slabs only (snow and carpet change their data under the same id, which
the client may predict differently for a moment). Judged on the main thread when the block the client held is certain:
- a settled block (the `BlockSync.clickTarget` path of ScaffoldF, `ClickJudge.clicked` with the face and cursor);
- the client's own fresh placement (`ClickJudge.ownClicked`, the usual bridging target): only the client's placing
  clicks of one block changed it since it settled, the server placed it (`BlockPlaceEvent`) over plain air, and every
  state sent since has the placed block's id. The client then holds that block, or air until the echo; a block click on
  air is not possible either, so the rule holds in both. Placed into tall grass or another state, refused, air or
  another block sent, or a block event by someone else: not judged.

**Measured.** Unit tests: `ScaffoldFaceSpoofTest` (the bridge with the off-face cursor fails H on all 40 clicks, A/B/C
pass; the honest cursor passes H and fails A; every face with the other bytes at 0, 8 and 16 passes; slab, farmland,
chest not judged), `BlockSyncTest` (own placement reported with face and cursor; grass, refused, air echo, other
block, foreign event not reported). Replayed by `CorpusTest` on traces with `traceScan` boxes (from
2026-12-22); older traces are not judged. **Needs** a live run with the legit builder bots and bridging traces.

## ScaffoldI: the exact look back after the click (2026-12-21, #126)

**Rule.** At the first tick of a new look (yaw or pitch differs from the tick before), the last 30 ticks are searched
for the nearest tick with the same yaw and pitch as floats, bit for bit (`home`). It fails if a block click came
after `home` up to this tick (the click of this very tick counts: a module that places after its turned flying
packet sends `flying(aim)`, `C08`, `flying(camera)`), and the looks in between turned at least 30 degrees in yaw
(wrapped) and 10 in pitch away from it. A teleport, respawn, camera on another entity or riding in between ends the
search. Silent rotations keep the camera's own look on the client and send the module's look for the click; when
they let go, the client sends the camera's look again, the same floats as before the turn. A hand that turns away
and back moves the mouse by another number of counts in at least one axis, and even with the same counts there and
back the float sums do not always come back to the start (`(float) (yaw + counts * f1 * 0.15)`). ScaffoldD needs
the turn in and out to be one tick each; ScaffoldI does not care how fast the module turns.

**Buffer.** An exact return weighs 1, once per excursion; a click that no return covered within the window removes
0.25. Threshold 4.5: about five returns with no more than a few uncovered clicks between them. Alerts and
`violations.log` only, ban-vl 0, nothing cancelled. From 2026-12-22 (#325) the first return of a coarse mouse is held:
if a hand with the player's mouse step (`MouseStep`: at most the smallest single-axis look change of the last 30-60 s) makes it more often than 2e-5, it is no failure
alone, and the next return within a minute counts for both. A module returns after every click, so it is confirmed at
the same return as before.

**Why 30/10 and 30 ticks.** Every repo trace (corpus, archive, via, traces, blockhit, hidden-attack, lunar-fastmath,
grim: 265,000 ticks, every tick taken as a click): exact returns
over a 2/2 deg excursion within 40 ticks happen 13 times, 11 of them in KillAura cheat traces (silent hit flicks)
and 1 in a legit trace (10/6 deg, 7 ticks). At 20/10 deg there is 1 legit one, from a 1.9+ client through Via
(37/16 deg over 33 ticks), outside the window. At 30/0, 0/20 and 30/10 within 30 ticks: 0 legit. A scaffold module
turns about 180 degrees in yaw and 50 in pitch. A 180-degree turn key (yaw only) is not judged.

**Measured.**
- Bridging simulator, legit (`BridgeSimulationTest`, 60 seeds of 5 minutes each per technique: ninja, speed, telly,
  tower; 123,885 clicks): 0 ScaffoldI failures.
- Bridging simulator, modules (3 seeds each): snap 4,502 flags, smooth turns at 100 deg/tick
  1,295, telly from the 1st or 3rd air tick 1,509 / 846, keep-Y 2,607, GCD fix 1,283, with the human steering the
  camera on 5 % / 20 % of the ticks 1,029 / 451. Keep rotation (never back) is not seen (ScaffoldD catches some of it,
  and its second rule the backwards bridge since 2026-12-24).
- Red team (`docs/REDTEAM.md`): the silent, telly, keep-Y and GCD-fix holes went from 95-154 placements per minute
  (2-tick turns ScaffoldD cannot see) to 0.
- Simulator baseline: 8 new bridging scenarios (`sim-legit-bridge-*`, `sim-scaffold-*`, `sim-tower-motion`); every
  corpus and archive row unchanged (0 ScaffoldI).
- Unit tests (`ScaffoldChecksTest`): 2-tick turns with the camera handed back fail (D does not), a module that places
  after its turned flying packet fails, a hand that comes back by another count of mouse steps passes, small and
  yaw-only excursions, no click, a teleport and a return after more than 30 ticks are not judged.

**Cost.** A ring of 32 looks and click flags. On a tick that changed the look while a click lies in the window:
a scan of up to 30 float pairs; the excursion's size is measured only on an exact match. No allocation unless a
failure is reported. `ScaffoldChecks` per client tick (best of 200 replays, JDK 21): legit
telly bridge 110-160 ns with ScaffoldI, 50-80 ns without; a module's trace (a failure and its report every few ticks)
300-360 ns, 16-150 ns without.

## Bridging simulator (2026-12-21, #126)

`BridgeSimulation` (core `testFixtures`) plays a 1.8.9 client bridging and towering: vanilla physics, pick, clicks,
sends and mouse steps, a 25-100 ms line with jitter (details in `docs/REDTEAM.md`). `BridgeSimulationTest` asserts
that every legit technique fails nothing in the building scope on 6 seeds each, PredictionA included (the replay
world knows the player's own placements as `BlockSync` does).

New knobs (2026-12-24, all off by default, the old rows unchanged): `safewalkShare` (SafeWalk holds the player at the
edge instead of shift: PredictionA, the edge stop without the sneak's slow input), `bareEdgeShare` (a legit hand that
tries the edge without shift and falls when its click misses), `slotSpoofShare`/`slotSpoofLate` (a silent switch to
the blocks' slot for each click, back in the same tick or the next: PacketOrderC), and `Rotations.BACKWARDS` (keep
rotations walking backwards without shift, the pitch onto each block's face as it clicks: ScaffoldD's second rule).
The pick breaks a tie at a block's edge in `Block.collisionRayTrace`'s order. `BridgeSimulationTest` adds the hand
without shift (at every edge and at half of them, 6 seeds each) to the legit sweep, and asserts each module's check.

Legit sweeps, 60 seeds of 5 minutes per technique, after the ScaffoldE/ScaffoldG change from #146 (see their
sections): 0 flags in the building scope on ninja, speed, telly and tower bridging (ScaffoldI 0 of 123,885 clicks,
PredictionA 0). Before that change the simulator found ScaffoldG on telly bridging (23 flags on 18 of 60 seeds: a hand
that tracks the face repeats a small pair of mouse counts) and ScaffoldE on speed bridging (2 on 2 of 60: the sneak
edge stop and the steep pitch hold the hit in a narrow band of the outward face).

## Game mode at join (fixed 2026-12-10)

The session registers after the server wrote `JOIN_GAME`, so the join's game mode was never seen: a player who joined
in creative was judged with the survival reach (4.5) until the next `S2B`/respawn, a false ScaffoldC flag between 4.5 and
5.0. The platform now takes the game mode from Bukkit at login when no game-mode packet has been seen
(`InboundBridge.onUserLogin`, `GameModeTracker.known()`), written through the session sink so traces record it.
Older traces of creative players that start at join still replay as survival.

## Traces needed (new jar)

- `place-legit-<person>`: bridging (ninja, speed, god-bridge, breezily), tower, building normally, placing while
  sneaking and jumping, with 0 and 150 ms lag.
- `scaffold-<client>-<mode>`: normal, tower, keep-y, sprint, "legit"/eagle, with and without rotations.
- `liquidplace-<client>` / `airplace-<client>`: bridging over water and lava, placing in the air (ScaffoldF).
- `blockreach-<client>`: place reach 5-6 if the client has it.
