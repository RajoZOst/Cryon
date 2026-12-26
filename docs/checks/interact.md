# InteractA, InteractB, InteractC, InteractD, InteractE, InteractF

Block interactions the 1.8.9 client could not have made from where it stood: opening chests or pressing buttons
through walls (ChestAura, GhostHand), through other players, digging out of reach or without looking (Nuker), and
anything done from a freecam position. Code: `core/.../check/interact/InteractChecks` (`PlaceListener`, `DigListener`,
`TickListener`), InteractA's main-thread half in `platform-spigot18/.../WallService`. Native 1.8.x clients only;
InteractF (`ClickPointChecks`) is for modern servers. New checks: alert and `violations.log` only, `ban-vl: 0`, nothing
cancelled.

| Check | Fails | Targets |
|---|---|---|
| InteractA | every line of sight from every possible eye point to the clicked point (`C08` cursor cube) or the dug block crosses a layer of full blocks first | ChestAura/GhostHand through walls, freecam behind a wall, Nuker through the ground |
| InteractB | every such line enters another player's box (grown by 0.1) first | clicking/digging a block behind or under another player |
| InteractC | the dug block (`C07` START/FINISH) is farther than 4.5 (5.0 creative) from both eye heights | Nuker, BlockReach on digging, freecam far away |
| InteractD | no ray along the tick's candidate rotations enters the dug block | Nuker, digging without turning (silent rotations), freecam |
| InteractE | the dug face (`C07` START/FINISH) of a full cube faces away from every possible eye point | Nuker, packet miners and FastBreak packets that name a fixed face |
| InteractF | modern servers: the clicked point, the hand, the packet's number or the dug block is one the game never sends | AutoCrystal, AutoAnchor, Surround, AutoTrap, Scaffold and packet mining, with or without rotations |

Block *clicks* out of reach or without looking are ScaffoldC/ScaffoldB (they judge every `C08` with a face, chests
included); Interact adds the same for digging, and line of sight (walls, players) for both.

## Model (1.8.9 client)

`Minecraft.runTick()` picks once at the start of the tick: `EntityRenderer.getMouseOver(1.0F)` traces blocks from the
eye of the previous tick (last reported position + 1.62, 1.54 sneaking) along the look (yaw of the previous tick, live
pitch) up to 4.5 (5.0 creative). The trace stops at the first block it enters. An entity whose box (grown by 0.1) the
ray enters before that block takes the pick (beyond 3.0 the pick becomes MISS); a right click then goes to the entity
and a left click hits it, so no `C08` with a face and no `C07` START is sent. `C08` with a face (`rightClickMouse`) and
`C07` START/FINISH (`clickBlock`, `onPlayerDamageBlock` while still on the same block) are only sent for the picked
block. The same eye and rotation candidates as Scaffold are used.

- **InteractA**: `LineOfSight.hiddenByBlocks` (WallA's `WallGeometry`: a layer of full blocks on a whole-block plane
  between the eye box and each part of the target, parts split down to 0.1). The interacted block itself never counts
  as wall (the ray ends in it). Blocks count only as for WallA (`BukkitBlockView` + `BlockSync`: full cube in every
  state, chunk loaded, the client certainly had it, not changed/sent/dug in the last 3 s). Judged on the main thread
  100 ms after arrival and confirmed on a later tick only if the same wall still stands; dropped within 3 s of a
  teleport, respawn or world change. Rotation-free and reach-free: a wall on the line to a point within reach is
  within reach too. From 2026-12-22 (#225) a dig also fails when every candidate look ray (InteractD's rotations,
  both eye heights, all trig variants) that enters the block (grown by the eye's slack) within reach enters a full block first (walls shrunk by
  the slack; an omitted position puts the real eye up to 0.03 away, found by the packet fuzzer, seed 128): the pick stops at the first block it enters, so a Nuker/GhostHand that looks through a low wall
  at a block whose top shows over it is caught although some line of sight is open. Judged and confirmed as above;
  not when the server set the look. `InteractChecksTest` (low wall: through it fails, over it passes).
  From the same day `CorpusTest` replays InteractA on every trace with blocks (`TraceBlockView`, as WallA): 49
  interactions judged per preset, 0 failures.
- **InteractB**: WallB's cover model (`PlayerCovers`, shared with WallB): the part of each other player's box every
  candidate position shares; players not certainly spawned on the client, being destroyed, ridden, dead, spectating
  or sleeping do not count. Skipped while the eye may be inside a player's box. From packets only (replayable).
- **InteractC**: nearest point of the block's cell to either eye height minus reach. The cell holds every 1.8 block
  box, so this is never stricter than the real hit point. From 2026-12-22 (#225), when the look is the client's own and
  a candidate look ray (InteractD's rotations, both eye heights, all trig variants) enters the cell, the nearest such
  entry is the distance instead: the pick stops at the reach, so a block whose near corner is in reach but whose look
  hits it further away (BlockReach on a far face) fails. The cell is
  grown by the position slack (0.03 when the client left its last move out) for this ray: along a wall an eye 0.03 to
  the side moves the entry by several times that, and only taking the slack off the distance failed legit digs at the
  edge of the reach. `InteractReachRayTest`.
- **InteractD**: as ScaffoldB with the whole cell as target (every 1.8 ray box lies in its cell). Skipped in a tick
  where the server set the rotation (S08, respawn). From 2026-12-22 (#225) also silent rotations: a Breaker/Nuker that
  turns the sent look to the block only for the START and the FINISH (1.8.9 sends nothing between them) passes the ray
  test, so InteractD also fails a look that comes back bit for bit to a look of at most 30 ticks before, after turning
  30°+ in yaw and 10°+ in pitch away for a dig (ScaffoldI's rule; a hand moves the mouse by another count on the way
  back). Weight 1 per return. A coarse mouse does come back to the exact look by chance (fuzzer: 4 returns in 1,200
  sessions, steps of 0.20-0.44 degrees, #325), so a return that a hand with this player's mouse step makes more often
  than 2e-5 (`MouseStep.returnChance`) is held: another one within a minute counts for both, alone it is no failure.
  From 2026-12-26 (#469) the dig itself must have been made at least half that far away (15° and 5°, in its tick or the
  one before): a player who turned to a fight starts the same block again on the way back to it, and a coarse mouse
  stopped twice within a minute on the look it left. A silent rotation looks at the block it digs; a dig whose own look
  misses the block fails the ray test.
  Not judged across a server rotation, a camera on another entity or riding.
  `InteractReturnTest`: a silent Breaker fails at every dig, also when it turns in steps and digs before the turn is
  over; 200 hand turns to a block and back, and digs on the way back from a fight, 0 returns.

Slack (C, D): 0.03 when the last flying packet left the position out, plus 0.01 (float rounding). InteractD tries
every rotation with the vanilla table, OptiFine Fast Math and accurate sine, each exactly. `margin` adds blocks. A/B use WallA's eye box (0.03 + 0.001).

## 1.9+ clients (2026-12-22, #303)

Judged as version branches of the same pick, only flags (`docs/CLIENT-1.9.md`, Interact, FastBreak, AutoTool and Nuker):
`version.BlockPick` gives the release's eye heights (1.27 crouching from 1.14, 0.4 swimming from 1.13), look formula,
pick rotation (head yaw up to 1.10, the tick's own rotation from 1.11, the previous packet's too when the tick may have
been skipped, and from 1.21.11 the previous yaw with the current pitch: the item pick) and move threshold (a client that
skips idle ticks never has an exact eye). InteractB uses the release's pick border (0 from 1.9) and, for a 1.14+ viewer,
counts a sneaking player as cover only where its crouching box (1.5) covers too, and only where the span up to the
interaction is certainly one tick (a 1.9-1.21.1 client's others may have moved on through skipped ticks before it). A
pick from inside the dug block hits it in every release.

**Lower poses (A-E, 1.9+ clients, 2026-12-23).** A 1.14+ client without room for its box crouches (eye 1.27) or lies (0.4)
by itself, a 1.9-1.13.2 one keeps the lower eye it came in with (1.54 sneaking, 0.4 swimming), a sprinting 1.13+ one may
swim (0.4), and no packet says so. An interaction only such an eye explains waits
(`PoseClicks`, 16 at most) until the main thread has looked at the blocks the client had around it (`SwimPose`): 1.5
blocks of room allow the crouching eye, less the lying one, water the lying one for a client that may sprint. Without
them it fails as before, one tick later. Before, the crouched and lying player failed A, D and ScaffoldB (packet fuzzer,
`teleports`), and every sprinting 1.13+ client got the swimming eye on dry ground too.

Unit tests (`ModernInteractTest`): the 1.14+ crouching eye passes where 1.8's and 1.13's fail InteractD, a dig aimed with the previous rotation passes up to 1.10 and fails from
1.11 (with the previous yaw alone it passes again from 1.21.11), a line through a player's 0.1 border fails InteractB on
1.8 and passes from 1.9, random vanilla digs on 8 releases pass.

**End crystals as covers (InteractB, 1.9+ clients, 2026-12-22).** A crosshair picks an end crystal like a player, its
box is 2 x 2 and never moves, and it stays in the client's world until the client processed the server's destroy: no
release takes it away itself when it is hit (1.21.11 `EndCrystal.hurtClient`, `MultiPlayerGameMode.attack`), but widely
used mods do ("crystal optimizer", one alone has millions of downloads), so a crystal the client has hit is no cover. A
click or dig on a block fails when every line from the eye enters the box of a crystal the client surely has: its spawn
is processed, and its destroy is not written, or the transaction written before it is not answered. An eye surely inside
the box picks the crystal too (`ProjectileUtil.getEntityHitResult`); one that only may be inside is not judged against
that crystal. The crystal never moves, so spans with skipped ticks are judged as well. This is a crystal aura that
clicks a base through a crystal it has not hit. `ModernInteractTest`; `CrystalPvpTest`'s legit fights, half with such a
mod: 0 flags.

## Skipped (honest limits)

- Riding, possible spectator mode, camera on another entity (`S43`), and >8 interactions in one tick.
- InteractA: slabs, stairs, fences, panes, glass panes, chests and other non-full blocks are not walls (as WallA). A
  wall with gaps or a diagonal wall is not proven. Blocks changed within 3 s are not walls.
- InteractB: mobs, armor stands, boats, paintings etc. are not cover; end crystals are for 1.9+
  clients (above).
- `C02` INTERACT on entities (villagers, item frames, armor stands, players) is not in the trace contract yet, so
  right-clicking entities through walls is not judged.
- Freecam as such is not visible: a freecam that sends the frozen position every tick looks like a player standing
  still. Only what it *does* from the camera is caught (clicks: ScaffoldA/B/C + InteractA/B; digs: InteractA-D;
  attacks: Reach/Hitbox/WallA). A freecam that stops sending flying packets is a blink for the Lag checks.

## Measured (2026-11-16)

Corpus (CorpusTest, 101 traces): InteractB/C/D 0 failures on 1,047 judged digs (fastbreak traces: tools, Haste,
Efficiency V, Clumsy lag, jumping, slot switching), 45 of them with another player near. No trace has `placeTarget`
records or cheat digs, so nothing is caught on real traces yet. InteractA cannot be replayed (traces have no blocks).
Unit tests (`InteractChecksTest`): chest through a wall, block dug through a wall, the clicked/dug wall block itself,
chest through a player and beside one, 2,000 random vanilla floor digs, Nuker behind the player, dig at 7 blocks, dig
at 4.3 blocks.

Own implementation from the 1.8.9 client code and the existing Wall/Scaffold geometry; no code copied.

## Buffer and cost

Every failure adds `1 + min(1, magnitude / 0.25)` (A and B magnitude 1), a pass removes `decay`. Defaults: threshold
2.5, decay 0.05, margin 0. Network thread: fixed arrays, at most 18 ray tests per dig, one cover proof per interaction
when players are near. Main thread: one query object per interaction (a few per second at most, at most 64 waiting),
block lookups cached per query.

## Game mode at join (fixed 2026-12-10)

The session registers after the server wrote `JOIN_GAME`, so the join's game mode was never seen: a player who joined
in creative was judged with the survival reach (4.5) until the next `S2B`/respawn, a false InteractC flag between 4.5 and
5.0. The platform now takes the game mode from Bukkit at login when no game-mode packet has been seen
(`InboundBridge.onUserLogin`, `GameModeTracker.known()`), written through the session sink so traces record it.
Older traces of creative players that start at join still replay as survival.

## Live test / traces needed (new jar)

1. **InteractA live** (alerts only, traces carry no blocks): a chest behind a 1-block stone wall; open it with a
   ChestAura/GhostHand/freecam module. Legit control: open chests around corners, over walls, through a slab gap, while
   building and breaking next to them.
2. `interact-legit-<person>`: normal building, mining tunnels, strip-mining, opening chests in a base, bridging next to
   other players, 0 and 150 ms lag.
3. `nuker-<client>` / `ghosthand-<client>` / `freecam-<client>`: Nuker (all radii), GhostHand, ChestAura, freecam with
   chest open and block breaking.
4. `interact-player-<client>`: a chest behind a standing player, opened with ChestAura.

## InteractE: the dug face (2026-12-22, #268)

**Rule.** The pick's ray enters the block through a face whose outer side the eye is on, and `clickBlock` /
`onPlayerDamageBlock` send that face (`objectMouseOver.sideHit`) with START and FINISH. So the top of a block can only
be dug from at or above its top plane, its bottom from at or below its bottom plane, and each side from that side.
InteractE fails a START or FINISH whose face plane every possible eye point lies behind: both eye heights (1.62 and
1.54 while the sneak state is uncertain), the last reported position with 0.03 slack after an omitted position, plus
0.01 for float rounding and `margin` (0).

- Only full cubes (`ClickedBlocks.pickFullCube`): their pick box is the cell. Any other block's box needs its data,
  which the dig record does not carry.
- Not judged while the eye may be inside the block (the ray leaves through any face), ABORT (`clickBlock` aborts the
  old block with the new block's face; BadPacketsT judges that order), a tick with a server rotation, riding, possible
  spectator mode or a camera on another entity.
- Rotation-free, unlike InteractD: a Nuker that turns to every block still fails when it names a fixed face (often
  UP or DOWN) for blocks on the other side.

**Measured.** All 185 corpus and archive traces: 57 faces judged on 9 traces (34 on `legit-tunnel-mining-delta-01`),
0 failures.

Source: GrimAC's PositionBreakA (idea only, no code copied; Grim compares the face with the block's collision shape
and grows the eye by the movement threshold). Unit tests: `InteractFaceTest` (every visible face passes, a face
behind the eye fails on every axis, slabs and unloaded blocks are not judged, eye inside the block, ABORT). Weight
`1 + min(1, distance behind / 0.25)`, threshold 2.5, decay 0.05. Alerts only.

## InteractF: clicks the game never sends (modern servers, 2026-12-22, #335)

On a modern server the click on a block (`USE_ITEM_ON`) carries its hit point as three floats, where a 1.8.8 server gets
sixteenths of a block. That makes the click exact enough to be judged without knowing the blocks. One check with one
buffer: every module that places or mines from its own packets breaks one of these, and a module that sends the game's own
clicks breaks none. Code: `ClickPointChecks`, records `CLIENT_CLICK_POINT` (93) and `CLIENT_BLOCK_SEQUENCE` (95).

**What the game does** (decompiled 1.11-26.4.1):

- **The point.** `GameRenderer.pick(1.0F)` runs at the start of the tick, from the position the last movement packet told,
  along the rotation this tick's packet will tell. The point is `eye + t * look`, sent as `(float) (point - block)`. So it
  lies on that ray, no further than the block reach (4.5, creative 5.0; from 1.20.5 the attribute
  `block_interaction_range`), on a face whose outer side the eye is on.
- **The sine.** The look comes from a table of 65,536 sines, up to 1.0E-4 rad off (some mods use another). A client keeps
  to one of them.
- **The hand.** `startUseItem` tries the main hand and then the off hand on the same hit. From 1.14 the main hand's click
  is always sent (1.13 and older: not when its block does not fit there), so an off hand's click follows a main hand's
  with the same block, face and point in the same tick.
- **The number.** From 1.19 `startPrediction` counts up by one for each dig START and FINISH, click on a block and item
  use, from 1 in a new world (a respawn in the same world counts on).
- **Digs** (START and FINISH) come from the same pick, so one of its rays enters the block's cell.

**What fails**, each click at most once: a point past every ray (by more than 1.0E-5, plus the move threshold when the
last position was left out), out of reach or on a face turned away; a point that fits another sine than the clicks before
it; the exact middle of a face (both floats within 1.0E-4 of 0.5) while the look is not straight at it, once per block and
look; an off hand's click alone; a wrong number; a dig whose block no ray enters. Weight 1 to 2 (2 from a quarter of a
block past the look), threshold 2.5, decay 0.05 per clean click: 2 or 3 such clicks.

**What is left out.**

- Every eye height counts (standing, sneaking, 0.4 for swimming, crawling and gliding), times the scale, whatever the
  server knows of the pose; not judged while a new scale is on its way.
- A piston or a shulker box moves the player after its tick, up to 0.51 along one axis. A click that such a push explains
  weighs 0.25 instead (a push is at least 0.01, so the small misses of a module that turns are not excused).
- A block that the server refuses and that comes back inside the player puts the client back to where it stood as it
  changed that block, without a packet that tells it (`ClientBlocks.returns`). A click that fails from the last position
  is measured from those places too.
- Marlow's Crystal Optimizer 2 lets a main hand without a crystal meet the crystal it hides and the off hand the block
  behind it: an off hand's click alone passes after a right click on an end crystal in the same tick. Its other clicks use
  the game's own pick.
- Riding, spectator mode, a camera on another entity, a rotation set by the server in that tick.
- Clients before 1.11 (cursor in sixteenths). ViaVersion makes up the numbers of clients before 1.19, which are not read.

**Known limits.** Mods that change where the game picks from fail by design: "accurate" or "flexible" block placement
(Tweakeroo, Litematica's easy place) and over-the-shoulder cameras that aim from the camera. Bedrock players (Geyser) are
not told apart yet and would fail; the modern engine does not support them.

**Measured.**

| | Clicks and digs | Failures |
|---|---|---|
| Unit test, 12 releases from 1.11 to 26.1, positions up to 30 million blocks out | 440,000 | 0 |
| Packet fuzzer (`modernServer`), 1,600 seeds, 16 releases, frame drops, ping, TCP stalls, teleports, scale and reach changes | 429,000 | 0 |
| `CrystalSimulation`, five kinds of hands | 18,000 | 0 |
| Paper 1.21.11 (`LiveModernServerTest`), legit bots that build, dig and fight | | 0 |
| The same server, a bot that clicks the middle of a block without turning | 110 | 110, confirmed at the second |

`ClickPointChecksTest` has the cheats one by one (wrong block, middle of the block, better sine, out of reach, face turned
away, off hand alone, number 0, packet mining) and the pushes, resizes and mods that must pass.
