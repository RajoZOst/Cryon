# Clients 1.9 and newer (ViaVersion)

The server is 1.8.8. Newer clients join through ViaVersion, which translates their packets to 1.8 ones. Their own
behaviour (hitbox, eye, aim, ticks) is still that of their release, so every check that judges them models that
release. This file lists the facts per release that the checks use, where each one was read, and what ViaVersion
changes on the way. Code: `core/.../version/Protocols.java` (one method per fact), `AttackGeometry.setVersion`.
Release by release against Grim, ViaVersion's settings, ViaFabricPlus and the open gaps:
[`research/modern-clients.md`](research/modern-clients.md).

## Where it is in the code

- Which checks judge a 1.9+ client, and that they only flag: `Punisher.VIA_FLAG_ONLY`, `Session.fullChecks()`.
- Version: PacketEvents, or the proxy (`ClientVersions`, `vv:proxy_details`; violations wait until it is known:
  `LateViaCombat`, `LateVersion`). Protocol numbers and facts: `Protocols`.
- Ticks without a flying packet: `SkippedTicks`, `IdleSkips`. Held keys on 1.21.2+: `ViaInputTap`, in front of
  ViaVersion's decoder → `Session.clientInput`.
- Sword blocking: `SwordBlocking`; attack charge: `AttackCharge`; block picking: `BlockPick`; block shapes for rays:
  `RayShapes`; blocks PredictionA and PhaseC/D judge on: `ModernBlocks`.

## Sources

- **Vanilla clients, decompiled** (Mojang's own jars, `piston-data.mojang.com`, Vineflower): 1.9.4, 1.10.2, 1.11,
  1.11.2, 1.12, 1.12.1, 1.12.2, 1.13.2, 1.14.4, 1.15.2, 1.16.1, 1.16.2, 1.16.5, 1.17.1, 1.18.2, 1.19.4, 1.20.1,
  1.20.2, 1.20.4, 1.21.1, 1.21.4, 1.21.5, 1.21.8, 1.21.9, 1.21.10, 1.21.11, 26.1, 26.3, 26.4. Classes were found by their constants (the move threshold in `LocalPlayer`, the
  sine scale in `Mth`, NBT keys in `Entity`), so obfuscated names did not matter. 26.1 ships unobfuscated.
- **Paper 1.21.4** (`fill.papermc.io`, Mojang names): `Player`, `Entity`, `LivingEntity`, `ProjectileUtil`, `Mth`.
- **ViaVersion** source (GPL-3.0): what reaches a 1.8 server (below).
- **GrimAC** (GPL-3.0): its list of per-version eye heights and the 0.03/0.0002 movement threshold, checked against
  the clients above; for Velocity/Timer its version branches in the movement engine (motion cutoff, axis order, sneak
  edges, NegativeTimer resetting on skipped ticks). Facts only, no code copied (`CREDITS.md`).

## Facts per release

| Fact | Releases | Value | Where |
|---|---|---|---|
| Pick border | ≤1.8 / 1.9+ | 0.1 / 0 | 1.8 `getCollisionBorderSize`; 1.9+ `Entity.getPickRadius()` returns 0, `ProjectileUtil.getEntityHitResult` inflates by it |
| Standing eye | all | `(double) 1.62F` | `Player.STANDING_DIMENSIONS.withEyeHeight(1.62F)` |
| Sneaking eye | ≤1.13.2 / 1.14+ | `1.62F - 0.08F` / `1.27F` | 1.14+ crouching pose, `withEyeHeight(1.27F)` |
| Crouching while flying | 1.14+ | standing pose | `updatePlayerPose`: `isShiftKeyDown() && !abilities.flying` |
| Swimming eye | 1.13+ | `0.4F` | swimming pose; swimming needs sprinting in water |
| No room for the standing box | ≤1.13.2 / 1.14+ | the box and eye it has stay (sneaking 1.65 and 1.54, 1.13 also swimming 0.6 and 0.4), without the shift key / it crouches (1.5, 1.27) or lies (0.6, 0.4) by itself | `EntityPlayer.updateSize` sets a box only where it fits, `getEyeHeight` asks the height / `Player.updatePlayerPose` |
| Sneak state at an attack | 1.9+ | the last one sent | a change of the shift key is sent in the tick that made it, after that tick's attacks, and the pose changes in the same tick; the next tick picks with it (`LocalPlayer.tick`, `Player.updatePlayerPose`) |
| Pick yaw | ≤1.10 / 1.11+ | head yaw (previous tick) / current | 1.9-1.10 `EntityLivingBase.getLook(1.0F)` uses `rotationYawHead` (MC-67665); 1.11+ `LocalPlayer` overrides it (`getViewYRot`: current yaw unless riding) |
| Look formula | ≤1.12.2 / 1.13+ | `getVectorForRotation` / `calculateViewVector` | 1.13+: `(sin(-yaw) cos(pitch), -sin(pitch), cos(-yaw) cos(pitch))`, no half turn |
| Sine table index | ≤1.21.10 / 1.21.11+ | `(int)(a * 10430.378F)` / `(long)(a * 10430.378350470453)` | `Mth.sin(float)` became `Mth.sin(double)` in 1.21.11 |
| Move threshold | ≤1.18.1 / 1.18.2+ | 0.03 / 0.0002 | `sendPosition`: `> 9.0E-4` (squared) became `> Mth.square(2.0E-4)` |
| Pick timing | all checked | start of the tick, partial tick 1.0 | `Minecraft.tick`: `gameRenderer.pick(1.0F)`, then keybinds (attacks), then the level tick (movement packet) |
| Entity reach | all | 3.0 survival | 1.21.4 `GameRenderer.pick`: hit closer than `entityInteractionRange()` (3.0) |
| Item pick | 1.21.11+ holding an item | head yaw, box + 0.1F, hit point within 3.1F | ViaVersion 5.7.0+ `use-1_8-hitbox-margin` (default on) gives every item on a 1.8 server `attack_range` (reach 3, creative 4, margin 0.1F); `LocalPlayer.raycastHitResult` picks with it first, blocks too ("The 1.21.11+ item pick") |
| Motion cutoff | ≤1.8 / 1.9+ | 0.005 / 0.003 per axis | `LivingEntity.aiStep`: `Math.abs(x) < 0.003` (Grim `getMovementThreshold`) |
| Knockback precision | ≤1.21.8 / 1.21.9+ | `short / 8000` per axis / each axis 15 bits of the vector's largest component rounded up: 0.385 arrives as 0.38497 | 1.21.9 `ClientboundSetEntityMotionPacket` is an `LpVec3`; ViaVersion `EntityPacketRewriter1_21_9` writes `short / 8000` into it. An explosion's push stays three doubles (`LowPrecisionVelocity`) |
| Horizontal cutoff | 1.21.5+ | by length: x and z zeroed together when `x² + z² < 9.0E-6` | 1.21.5 `aiStep` `horizontalDistanceSqr` (Grim) |
| Collision axis order | ≤1.13.2 / 1.14+ | y, x, z / y, then the larger of x and z first | 1.14 `Entity.collideBoundingBox` (Grim) |
| Sneak edge rule | ≤1.16.1 / 1.16.2+ | on the ground / also in the air above ground (`isAboveGround`, MC-2404) | 1.16.2 `maybeBackOffFromEdge` (Grim) |
| Status-only flying | 1.9-1.21.1 | only when onGround changes (1.21.2+: also horizontal collision) | `sendPosition` |
| Mouse turn | ≤1.12.2 / 1.13-1.16.5 / 1.17-1.20.4 / 1.20.5+ | once per frame, `(float) counts * f1` then `* 0.15` in double / on every cursor event, `counts * d1 * 0.15` in double / every event, `(float) (counts * d1) * 0.15F` in float / once per frame, the same float | `EntityRenderer.updateCameraAndRender`; `MouseHandler.onMove` calls `turnPlayer` (plus once per frame in `runTick`); `Entity.turn(double, double)`; 1.20.5 `handleAccumulatedMovement` (after the ticks, before rendering) |
| Sensitivity | ≤1.12.2 / 1.13+ | float `(float) k / 142.0F` (slider pixels), `f = s * 0.6F + 0.2F` in float / double from the double cursor position, `d = s * 0.6F + 0.2F` in double | `GuiOptionSlider`; 1.13 `OptionSlider` |
| Cursor deltas | 1.13+ | GLFW doubles: whole counts on Windows and X11 (raw input from 1.14, one event per report), fractions on macOS and Wayland | `glfwSetCursorPosCallback` |
| Cinematic camera | ≤1.12.2 / 1.13+ | `MouseFilter` once per tick / `SmoothDouble` on every `turnPlayer` (lerp 0.5, time since the last call × `d1`) | 1.14.4-1.21.11 `SmoothDouble` unchanged |
| Spyglass | 1.17+ | turns with `d³`, without the factor 8 | `turnPlayer`: `isScoping()` |
| Clicks | all | every click of a frame is handled in its first tick | 1.8.9 `runTick` drains `Mouse.next()`; 1.9+ `handleKeybinds`: `keyAttack.consumeClick()` |
| Block reach | all | 4.5 survival, 5.0 creative, to the hit point | ≤1.20.4 the pick ray's length; 1.20.5+ `blockInteractionRange()`, a hit farther than it is a miss |
| Eye inside the clicked block | ≤1.12.2 / 1.13.2 / 1.14+ | exit face / no hit / hit at the eye, opposite face | 1.14 `VoxelShape.clip`: `start + 0.001 · ray`, `Direction.getNearest(-ray)`, `inside` set |
| Fire under the crosshair | ≤1.15.2 / 1.16+ | not picked / picked (1/16 high floor) | 1.16 `BaseFireBlock` shape `box(0, 0, 0, 16, 1, 16)` |

Facts that cannot happen on a 1.8.8 server and are not modelled: elytra (no item), riptide (no trident), crawling into
a one-block gap (the 1.8 server sets a 1.8-high player back out of blocks; it lets one with 1.74 blocks of room pass, and
one that a block was placed over).

## What ViaVersion does on a 1.8 server

- **1.9-1.21.1 skip idle ticks**: a tick without movement or rotation sends nothing. ViaVersion fills it with a
  status-only flying packet from a 50 ms task when it runs on a proxy (or with `nms-player-ticking: false`); on a
  Bukkit server with the default it ticks the player directly, which no packet shows. So for these releases the eye is
  never taken as exact (always within the move threshold), an attack may have been aimed with the previous tick's
  whole rotation (a tick with no flying packet after it), and the entity model follows the ticks they may have run
  without a packet (`SkippedTicks`, `IdleSkips`, `docs/checks/reach-hitbox.md`), so every attack is judged. A vanilla
  client skips a tick only while it moves less than the threshold, and sends a position at least every 20 ticks.
- **Idle packets** (from 2026-12-22): that task (`ViaIdleThread`, `MovementTracker`) runs on its own 50 ms clock and
  writes whenever its count of the client's flying packets is behind, for up to a second. Such a packet can land
  between two packets of one client tick, and it keeps coming while the client's own packets are held up on the way, so
  it says nothing about the client's ticks. Counted as ticks they failed legit 1.9-1.21.1 clients behind a proxy
  (Hitbox, InteractD, ScaffoldB, PacketOrderA-C, BadPacketsK). `PlayerContext.idlePacket` now drops a status-only packet
  with the last tick's onGround (`SelfState.tickGround`; up to ViaVersion 5.13.0 also a teleport answer's) before any
  check counts it: 1.9+ sends one only when its onGround changes (1.21.2+ also when it touches or leaves a wall, kept
  where the server's ViaVersion settings say that the task never writes for it, `idleFillerHidden`). Every client that
  skips idle ticks is then followed by its own packets alone, as with ViaVersion's defaults on this server. 1.8.9 and
  1.21.2+ with the tick end never skip ticks, so nothing changes for them. The 1.8 server ticks the player for each, so
  TimerA judges those the task cannot have written (`IdlePacketListener`); every other Timer, Blink, TickBase, KillAura,
  BadPackets, PacketOrder and FastPlace verdict is the same with and without them (`IdlePacketTest`, four releases). A
  teleport answer is the first clock anchor of a session (`SkippedTicks.answered`).
- **Dead players** (until the respawn, every 1.9+ release on a 1.8 server): ViaVersion drops their movement packets after
  the first 20, answers to teleports too, but passes every other packet on (`docs/checks/badpackets.md`, BadPacketsM).
- **1.21.2+ end every tick** with `CLIENT_TICK_END` (`Minecraft.tick`, after the level tick). ViaVersion 5.13.0
  (2026-12-11, #5108, `MovementTracker.endClientTick`) turns it into a status-only flying packet when the tick sent no
  movement (`Protocol1_21To1_21_2`, servers ≤1.8; its idle task skips 1.21.2+ from then on). One flying packet per
  tick, as 1.8: no gate, exact eye, Timer. Before 5.13 these clients skip idle ticks like 1.9-1.21.1. The plugin
  detects the method at startup (log line `Client versions: this server's ViaVersion ...`) and reports it per session
  (`ConnectionEvents.clientTickEnd`, trace record 68); a proxy's ViaVersion is never assumed to do it. A teleport
  answer counts as the movement of its tick (`markMovementReceived`): after a teleport to the last sent position the
  tick has no flying packet of its own; PredictionA tries that idle tick once per answer, and other players' positions,
  a hit's aim and every check that counts ticks take one that may have run (`PlayerContext.answersHideTicks`,
  `tickGap`). From 5.13.1 (#5178) a dead player's flying packets stop after 20 ticks.
- **A tick end proves no player tick** (1.21.2+, `PlayerContext.tickEndAlone`). 1.21.4+ `LocalPlayer.tick` runs only
  once `hasClientLoaded`: after every join and respawn the player hangs where the teleport put it, neither falling nor
  taking knockback, until its section is compiled (up to 1.21.8 59 ticks at most, `clientLoadedTimeoutTimer`; from
  1.21.9 30 s, `LevelLoadTracker`), while `CLIENT_TICK_END` goes on and ViaVersion writes a status-only packet per
  tick with the new player's onGround (false). `PlayerContext.loadingWorld` lasts from the respawn to the first
  position of its own, which a new player always sends (from the join, if a proxy names the version later). A camera on another entity (`isControlledCamera`) and a dead
  player send no movement either. 1.8.9 sends no flying packet in any of these ticks, and 1.21.2-1.21.3 always tick:
  their `LocalPlayer.tick` has no chunk check (up to 1.21.1 `hasChunkAt`, always true on the client: decompiled
  1.16.5 `ClientLevel.hasChunk`), so a teleport into a missing chunk of the
  same world stops no 1.21.2+ client.
- **Respawn** (1.16.5, 1.19.3-1.20.2, 1.20.5, 1.21, 1.21.2, 1.21.5, 1.21.6 and 1.21.11 read): `handleRespawn` hands the
  old player's sneak key and sprint flag to the new one as `wasShiftKeyDown`/`wasSprinting`, so a held key is not sent
  again and one let go ends with its first tick (`Protocols.respawnKeepsKeys`, taken as 1.16+; 1.8-1.15 start with
  neither). From 1.20 only if the packet keeps the entity data (bit 2 of `dataToKeep`), which ViaVersion always sets on a
  1.8.8 server and a vanilla server sets for a world change, not after a death (0, or 1 for the attributes with
  `keepInventory`). `ModernOutboundBridge` reports it (`serverRespawnKeeps`, trace record 96). What is handed on up to
  1.21.5 is the old player's pressed key, so none after two respawns without a tick between. From 1.21.6 it is
  the last sent `PLAYER_INPUT` instead; the last sent keys of 1.21.2-1.21.5 start empty in every new player
  (`Protocols.respawnKeepsInput`). ViaVersion makes the sneak action of a 1.21.6+ client's shift key only where it
  differs from its `SneakStorage`, which every respawn packet clears: a key let go after a world change ends with no
  `C0B`, so the kernel follows the key itself (`SelfState.onShiftKey`), and without the keys (ViaVersion on a proxy) the
  sneak is open until the next action. The new player has the eye height of scale 1 until its own first tick
  (`refreshDirtyAttributes`), however long the world loads, and without bit 1 no attribute modifiers: 1.21+ keep the
  base values, 1.20.5 has the defaults (`OwnAttributes`). In a column it has not got, the player
  falls with gravity (`travel`: `!hasChunkAt` never holds); up to 1.12.2 it sinks at 0.1; 1.13-1.16.3 not read.
- **1.21+ use-item rotation**: 1.21's `USE_ITEM` carries the rotation and 1.20.5 has none, so with
  `fix-1_21-placement-rotation` (default on, `BlockItemPacketRewriter1_21`) ViaVersion writes a position-and-look packet
  before every one: its stored last position and onGround, the use's rotation. It marks the tick's movement, so it is
  one flying packet more in a tick that moves, and the only one in a tick that does not. The bridge holds a 1.21+ C06
  at the last position until the next packet; followed by a C08 with face 255 it is reported as
  `clientUseRotation` (trace record 69), not as a tick. The use comes from the tick's key handling, after its attacks
  and before its own movement packet, with the tick's rotation: pending attacks are judged with it there. Equal to the
  rotation last sent, the tick may have moved nothing (a turn sends a packet of its own): the entities may then have
  taken a tick there, and both are kept (`EntityTracker.optionalTick`), and TimerB gets a tick back. After a respawn
  ViaVersion's stored position is 0, 0, 0 until the client's next position; a use in that window passes as a normal
  flying packet; a respawn opens the loading screen (`startWaitingForNewLevel`), which blocks item use until then.
- **1.17-1.20.6 use-item position**: `MultiPlayerGameMode.useItem` sends a position-and-look packet (current position,
  rotation, onGround) before every `USE_ITEM`, for each hand it tries (decompiled 1.17.1 and 1.20.4; 1.16.5 sends
  none). It does not update `LocalPlayer`'s last sent position or rotation, so it is never the tick's movement, and it
  lies within the move threshold of the last sent position with the last sent onGround. ViaVersion passes it as a
  `C06` and turns the use into a `C08` with face 255, but cancels the main hand's use while it fakes sword blocking
  with a shield (`shield-blocking`): a sword click then sends `C06`, `C06`, `C08` (off hand), or a lone `C06` while the
  client has no shield in its off hand yet. Before 2026-12-22 these were flying packets, an extra tick each (TimerA/C,
  Velocity's knockback tick, the entity model, AutoClicker's spans). `version.UseRotations` holds such a `C06` (up to
  two, for ViaVersion's 1.21+ ones too, also on a 1.20.5/1.20.6 server) until the client's next packet: a `C08` with face 255 makes them use rotations
  (`clientUseRotation`), anything else passes them on, as use rotations if they repeat the rotation last sent (a tick's
  own position-and-look packet has turned), otherwise as flying packets (it may be the 20-tick position refresh with a
  turn). A 1.17-1.20.6 use rotation never gives a tick back (`stillUseRotations`, entity optional tick: 1.21+ only).
- **1.21.2+ keys** (from 2026-12-22): `LocalPlayer.tick` sends `PLAYER_INPUT` (forward, backward, left, right, jump,
  shift, sprint key: `self.InputKeys`) after the tick's movement and before its movement packet, only when the keys
  differ from the last sent ones; after a respawn see above. ViaVersion cancels it on a 1.8 server (a steer packet while
  riding; from 1.21.6 the shift key becomes the sneak `C0B`). `ViaInputTap`, a Netty handler right in front of
  ViaVersion's `via-decoder` (decompressed frames of the client's own protocol), reads it first: a two-byte frame
  with the id of `Protocols.playerInputPacketId` (0x28 for 1.21.2, 0x29 for 1.21.4-1.21.5, 0x2A for 1.21.6-1.21.11,
  0x2B for 26.x), no copy and no allocation, every frame passed on unchanged, on the event loop before ViaVersion and
  PacketEvents see the same frame (wire order). Reported as `clientInput` (trace record 73; the first record, with
  `InputKeys.STATE`, says the stream reports keys and none are held), `KeyInput.inputKeys()` are then the keys of
  each movement packet's tick; `/ac info` shows the count. Only with ViaVersion on this server (behind a proxy-side
  ViaVersion the server sees 1.8 frames). `KeyInput.inputKeysThroughout()` has the keys held in every input state
  since the last tick (a key let go in a tick whose only flying packet was a use rotation). Read by the 1.21.2+
  branches of JumpA (NoJumpDelay from the jump key, `checks/jump.md`), InventoryWalkC (keys behind a screen,
  `checks/inventory.md`) and
  RefillA/B (own inventory clicked without its screen, `checks/refill.md`);
  PredictionA, NoSlow and KeepSprint can once the 1.9+ movement engine runs.
- **ViaVersion's options** (from 2026-12-22): the ones in `research/modern-clients.md` section 3 are read once at
  startup from its `config.yml` (`ViaConfig`, defaults for a missing key; the hitbox margin only on 5.7.0+), logged
  (`Client versions: ViaVersion's options the checks follow: ...`) and reported per translated session
  (`clientViaSettings`, `version.ViaSettings`, trace record 74). Without the record the checks assume the defaults.
- Attack speed is set to 20 for the own player, with the tool modifiers zeroed, in each attribute packet the server
  sends for that player (`EntityPacketRewriter1_9`, `UPDATE_ATTRIBUTES`); before the first one the client's default
  of 4 holds (a 5-tick charge). The charge scales no damage on a 1.8 server; on the client it still decides whether
  a sprint hit slows the attacker (see "Combat mechanics" below). Swing packets lose their hand and a 1.9+ client swings
  after the attack, `ACCEPT_TELEPORTATION` is dropped (the C06 answer passes), 1.17+ ping/pong become transactions.
  The clicks and the attack order are used by KillAura and AutoClicker (below); teleports follow in a later phase.
- Other players' sneaking: a 1.14+ client takes another player's pose from the server (`RemotePlayer` does not compute
  it), and ViaVersion adds the crouching pose to the `S1C` that sets the sneak flag (`recalculatePlayerPose`), so the
  box is 0.6 by 1.5 (`Player.POSES`) from the moment that packet is processed (`refreshDimensions`). Modelled from
  2026-12-20: the flag byte of every tracked player is recorded (`serverEntityFlags`, trace record 67) and a 1.14+
  viewer's target is 1.5 high once a later transaction is answered; while a change waits for it, 1.8 (the larger box).

## Combat mechanics of 1.9+ on a 1.8 server (from 2026-12-22)

Read in ViaVersion `29e220a` (5.13.x) and the decompiled 1.9.4, 1.12.2, 1.16.5, 1.21.3, 1.21.4 and 26.1 clients.

| Mechanic | What reaches this server | Judged by |
|---|---|---|
| Sword blocking (shields) | A 1.8 sword block (`C08` face 255, `C07` release). What blocks on the client is ViaVersion's doing: 1.9-1.21.3 a shield it puts in the off hand (`shield-blocking`, default on; `no-delay-shield-blocking` forwards the main hand's `USE_ITEM`, else the off hand's; `show-shield-when-sword-in-hand` keeps the shield while a sword is held), taken away at every release, drop and other use and given back with the next block through its own packets; 1.21.4 (ViaVersion 5.2.1+) the sword as a consumable with the block animation; 1.21.5+ (5.3.0+) the sword with `blocks_attacks`. With `shield-blocking` off a 1.9-1.21.3 sword blocks nothing on the client and sends a `C08` every 4 ticks while the key is held. | AutoBlockA/B (`SwordBlocking`, `docs/checks/autoblock.md`) |
| Attack cooldown | No damage effect (1.8 server). ViaVersion's attack speed 20 (above) makes the charge full a tick after each attack. On the client the charge (above 0.9) decides whether a sprint hit slows the attacker to 0.6 and stops its sprint. | PredictionA's KeepSprint rule (`AttackCharge`, below) |
| Crits | Decided by the 1.8 server from the client's own movement packets (falling, not on the ground); the 1.9+ client's own crit rule (charge, not sprinting) only draws particles. | CriticalsD, BadPacketsL, PredictionA (`docs/checks/criticals.md`, "1.9+ clients") |
| Shield warm-up, axe disables a shield, sweep attacks, mace smash | Server-side 1.9+ rules: never run here. | - |
| Offhand swap (`F`), totems | `PLAYER_ACTION` status 6 is cancelled by ViaVersion, and the client swaps only when the server says so (`handleKeybinds` sends the packet, nothing else). A click on the off-hand slot is sent as a throw (`-999`) and the slot wiped. No totem exists. | - |
| Use from the off hand | Off-hand `USE_ITEM_ON` and entity interactions are cancelled; an off-hand `USE_ITEM` only passes as the shield patch's block. | - |

A 1.9+ client moves window stacks and drops its stack in hand itself (1.8.9 waits for the server), so a window click or
a drop may end its item use without a release.

**The server's flag byte starts and stops the client's item use.** ViaVersion adds the 1.9 hand state to every `S1C` with
a player's flag byte, the client's own included: bit 0x10 (eating, blocking, drawing) becomes "main hand active"
(`EntityPacketRewriter1_9.handleEntityData`, ViaVersion `29e220a`). When the client processes it, it stops a use that the
byte does not have, and starts one with whatever is in its main hand when the byte has it and it uses nothing
(`LocalPlayer.onSyncedDataUpdated` / `notifyDataManagerChange`, read in 1.9.4, 1.12.2, 1.13.2, 1.14.4, 1.17.1, 1.19.4 and
1.21.1-1.21.11). 1.8.9 ignores the bit for itself. What follows (`PlayerContext.ItemUseListener.onServerUseFlag`):

- The byte of a release reaches a client that draws or blocks again: the new use stops, and with the key held the client
  sends another `C08` without a `C07` (AutoBlockA).
- The byte of a use that was shorter than the round trip arrives after its release: the client uses the item again and,
  the key being up, sends a second `C07` without a `C08` (BadPacketsI); with the key down it uses without a `C08`.
- Once the client answered the transaction after a byte that turned the bit on, it surely uses something, a sword it
  cannot block with included (NoSlow).

### The attack charge (`AttackCharge`, from 2026-12-22)

Decompiled 1.21.11 and 26.1 (1.9.4, 1.12.2 and 1.16.5 by the same rules), ViaVersion `EntityPacketRewriter1_9`:

| Fact | Value | Where |
|---|---|---|
| Charge | `clamp((ticker + 0.5) / delay, 0, 1)`, delay `(float)(1 / attackSpeed * 20)` | `Player.getAttackStrengthScale(0.5F)`, `getCurrentItemAttackStrengthDelay` |
| Sprint knockback | only when the charge is above 0.9; only it (with a Knockback enchantment up to 1.20.6) slows the attacker x0.6 and ends its sprint, and only on a player (`RemotePlayer.hurtClient` returns true, other entities false) | `Player.attack`, `causeExtraKnockback` |
| Ticker | +1 in `Player.tick` after the move; 0 when the main-hand stack is another item than the tick before (`ItemStack.isSameItem`: count and durability do not count) | `Player.tick` |
| Resets | every attack (`MultiPlayerGameMode.attack`), a click on nothing (`startAttack` MISS, then 10 ticks without clicks until the button is released), an aborted dig (`stopDestroyBlock`, sends `ABORT`: after the tick's clicks when released, from 26.3 also from a teleport while digging, in the packet handler before them, and when the game pauses) | the only callers of `resetAttackStrengthTicker` besides the server |
| Order in a tick | `gameMode.tick` (a slot chosen in the previous tick's keys is sent), keys (hotbar, drop), attack clicks (all buffered clicks), use, `continueAttack` (abort), then the player tick | `Minecraft.tick`, `handleKeybinds` |
| Attack speed | 4 (delay 5: ticker 5 is the first above 0.9) unless the server sends one; equipment modifiers are applied by the server only (`detectEquipmentUpdates` under `!isClientSide`), and a 1.8 server sends none | `LivingEntity.tick`, `Attributes.ATTACK_SPEED` |
| ViaVersion | 5.1+: `generic.attack_speed` 20 in every own `UPDATE_ATTRIBUTES`, unconditionally (`minimize-cooldown` removed); 5.0.x: 15.9 when `minimize-cooldown: true` (default). Both are full one tick after a reset. | `EntityPacketRewriter1_9` |
| Item use completion | from the server's entity event 9 (`S19` status 9), not on the client's own count | `LivingEntity.updateUsingItem` (`!isClientSide`), `Player.handleEntityEvent` |

The plugin reads ViaVersion's setting at startup (log line `Client versions: this server's ViaVersion gives 1.9+ clients
attack speed ...`, `ConnectionEvents.serverViaAttackSpeed`, trace record 78) and the item in each hotbar slot from every
`S2F`/`S30` of window 0 (`serverSlotItem`, record 79: `id << 16 | data`, data 0 for items with durability), so the
durability update after each sword hit is not a new item. An attack is `FULL` when the packets prove the charge was
above 0.9: with ViaVersion's speed processed (an own `S20` the client has answered past since its player entity was
made), no reset earlier in the same tick (another attack, a miss's swing, an abort) and no possible new item at the end
of the previous tick (a slot switch, drop, placed or thrown item, a use that may have consumed it, or a server slot
change processed between the last two flying packets); otherwise 5 ticks after the last reset and new item. In one tick
only a drop swings before an attack, nothing is used and nothing aborted before it (from 26.3 a teleport aborts a dig),
so such a packet before an attack counts only when the span up to the flying packet may hold more than one tick; the
verdict is settled there. `LOW` for a later attack of the same tick, `UNKNOWN` for the rest. A proxy's ViaVersion is
never assumed: those sessions get no KeepSprint.

### Sprint resets (from 2026-12-22)

`LocalPlayer.aiStep` and `sendPosition` of the decompiled releases; read by WTapA-E (`docs/checks/wtap.md`).

| Fact | Releases |
|---|---|
| A charged hit on a player stops the sprint in the hit tick; the sprint key starts it again in the same tick, so no packet | 1.9+ |
| Double tap: a new forward press within 7 ticks of the last | 1.9-1.21.8 |
| Double tap window is the `sprintWindow` option, 0-10 ticks | 1.21.9+ |
| Double tap only on the ground | 1.9-1.12.2 |
| ... or with the eyes in water | 1.13-1.21.4 |
| ... anywhere | 1.21.5+ |
| A crouched player keeps a running sprint and cannot start one | 1.14+ (1.21.4 stops it) |
| An item in use stops a running sprint | up to 1.13.2 (through the scaled input), 1.21.4 |
| Blindness stops a running sprint | 1.21.9+ |
| The sprint runs out after 600 ticks | 1.8 only |

BlockHitA and HitSelectA, B have no rule of the client's to follow, only its packets (skipped ticks) and its pick
border: `docs/checks/blockhit.md`, `hitselect.md`.

## Timer and Velocity (from 2026-12-21)

TimerA/B, VelocityE/G/I and PredictionA judge 1.9+ clients in the same engine as 1.8.9, with the release's facts above
(`Protocols.motionCutoff`, `horizontalCutoffByLength`, `collisionAxesByMagnitude`, `sneakEdgeInAir`). Clients that skip
idle ticks (1.9-1.21.1, 1.21.2+ before ViaVersion 5.13) are judged on what a skipped tick can and cannot hide
(`core/.../version/TickGaps.java`, per check):

- A status-only flying packet with unchanged onGround is the translator's idle filler, which `PlayerContext.clientFlying`
  drops before any check sees it: ViaVersion's idle task writes it on its own 50 ms clock, between any two of the
  client's packets (an attack and its swing, an ABORT and its START). Every client then looks like one whose ViaVersion
  runs on the server: its own packets alone tell its ticks. The filler has the last tick's onGround
  (`SelfState.tickGround`), up to ViaVersion 5.13.0 also a teleport answer's. TimerA still judges when it comes
  (`IdlePacketListener`). Such a packet is kept only when ViaVersion on this server writes none
  (`PlayerContext.idleFillerHidden`): a 1.21.2+ client then sent it itself, when its wall contact changed.
- Two packets are proven adjacent ticks when the fall between them is too large to hide a skipped tick: in the air
  gravity alone adds 0.08 x 0.98 per tick, so after the first air tick a skipped tick would have moved more than the
  move threshold. `adjacent()` needs nothing but the fall (world-free); `adjacentInOpenAir()` also uses the rise and
  the horizontal speed where the open-air test has cleared the walls; `adjacentInFreeFall()` also needs the move
  before to be the air step from the one before it (no flight hover, no 1.13+ water sink, no ladder or cobweb).
- TimerB judges a skipping client only over ticks proven adjacent, by the exact step of a free flight (`exactFall`), in a
  free fall or by a move too large to follow a skipped tick (`TickSpans.movedEveryTick`), and keeps its balance over the
  others (Grim's NegativeTimer resets on point-three ticks). A frame is taken off what each such stretch gains. From
  1.12.2 the client's timer has no clock sync, so no freeze allowance, and no margin on top of that frame.
- Paper 1.8.8 ticks the player for every flying packet: idle packets beyond ViaVersion's own (`IdlePacketListener`) and
  use rotations no client sends are extra ticks (TimerA, FastEatA, FastBowA, RegenA). The gaps between the client's
  answers bound its longest frame, and with it TimerA's catch-up time (`docs/checks/timer.md`).
- After an answer near the position it last reported in a tick, the client's next tick may be a status-only packet with
  onGround false: the S08 took its motion, so it touches no ground (`SelfState.stoodAtAnswer`). It is a tick, not idle.
- A teleport answer has onGround false whatever the client's own is; the client compares later ticks with its own
  (`SelfState.tickGround`).
- Velocity: the knockback tick allows one move threshold more per axis when the tick before is not proven adjacent;
  an axis whose knockback can be fully explained by idle drift (below two thresholds after drag) is not judged. The
  ticks after (C, H, J) are judged only over proven-adjacent ticks. VelocityG ignores hits merged with an unproven
  gap. PredictionA judges the knockback for 1.9+ too (from #212, below).
- Only flags: `punish()` skips Timer and Velocity for 1.9+ (no tick dropping, no ban); a setback only with
  `mitigation.setback-newer-clients` (off, "Setbacks" below).

- Knockback of 1.21.9+ clients is rounded as their packet rounds it before any check sees it (`LowPrecisionVelocity`,
  `PlayerContext.serverEntityVelocity`).
- KnockbackDelay (from 2026-12-22, #384): the answers around the `S12` as for 1.8.9; the translator's idle packets are
  no ticks of the client, and KnockbackDelayD counts a window only over ticks `movedEveryTick` proves on a client that
  skips idle ticks (`docs/checks/knockback-delay.md`). On a 1.8.8 server the only pushes are `S12` and `S27` (wind
  charges, the mace and shields push only on 1.9+ servers); `ModernVelocityTest` plays both, two in a tick and fights
  on 12 releases.

Measured: `ViaTraceTest` replays the only real 1.9+ trace (a reach client recorded in October 2026, 2,821 ticks, all of
them skipping: before ViaVersion 5.13). The trace names no version; its knockbacks move the client by the values an
`LpVec3` rounds to, not by the exact `short / 8000`, so it is 1.21.9 or newer (docs and tests called it 1.12.2
until 2026-12-22). It replays with 0 Timer and 0 Velocity failures (1,442 Velocity judgements); as a 1.8 client it gave TimerB 139, VelocityH 2,
VelocityJ 1, which is why the branch is needed. Synthetic: `TimerSkippedTicksTest` (1.12.2 at 60 fps, 20-300 ms ping,
with and without ViaVersion's filler, 3 seeds x 300 s: 0 failures; timer 1.05 caught by A/C; 0.6 while falling by B)
and `VelocityChecksTest.modernClientsAreJudgedOnTheirOwnRules` (1.12.2, 1.18.2, 1.21.5, 4 networks, 10 seeds: 0 legit
failures; anti-knockback 0/0 confirmed by A and B, 50 % and 80 % by B, vertical 50 % by A). Without the version branch
a legit 1.12.2 client failed VelocityB/C/J 10 times in one seed.

ViaVersion on the proxy: the server sees protocol 47 and learns the version from the proxy (`docs/checks/client.md`).
From then on the same Reach/Hitbox rules apply (`LateViaCombat`); the proxy's idle task fills skipped ticks less
evenly than the server's tick, so 1.9-1.21.1 stay behind the gate there too.

## PredictionA (from 2026-12-21, #212)

PredictionA predicts 1.9+ clients with their release's movement code: version
branches in `PlayerPhysics` (the release from `BlockStates.protocol()`, set by the `ModernBlocks` view), the same
search and follow in `MovementPredictor`. The facts, per release (`Protocols`; from Grim's version branches, GPL-3.0,
see CREDITS.md, checked against the decompiled clients where they were at hand):

| Fact | Up to 1.8.9 | 1.9+ |
|---|---|---|
| Motion cutoff | 0.005 per axis | 0.003 per axis; 1.21.5+ x and z together when `x^2 + z^2 < 9.0E-6` |
| Input rotation | `yaw * (float) PI / 180` | `yaw * 0.017453292F` (`Mth.DEG_TO_RAD`) |
| Input vector | floats (`moveFlying`) | 1.9-1.13.2 the same floats; 1.14+ doubles (`getInputVector`: normalised past length 1, by a float length before 1.17); 1.21.5+ keys normalised first, x0.98, item x0.2, sneak x0.3, then scaled for square movement |
| Sneak slowdown | the shift key this tick | 1.14+: the crouching pose of the end of the last tick |
| Ground acceleration | `0.16277136F / (f * 0.91F)^3` | 1.13 `0.16277137F`; 1.14+ `0.21600002F / f^3` |
| Air speed | 0.02, +0.006 after a sprinting tick | the same up to 1.18.1; 1.18.2 `0.02F + 0.006F`; 1.19.4+ `0.025999999F` while sprinting now |
| Jump | `0.42F` (+ `0.1F` per Jump Boost level, in double) | 1.14+ in float; 1.20.5+ none below `1.0E-5F`; 1.21.2+ `max(power, motionY)`; sprint push `x0.2F`, 1.20.5+ `x0.2` (double) |
| Sneak edge | box 1.0 down, on the ground | 1.11+ 0.6 down; 1.16.2+ also in the air within 0.6 minus the fall distance of ground; 1.20.5+ only the space under the feet |
| Collision | y, x, z | 1.14+ y first, then z before x if `abs(x) < abs(z)`; `abs(d) < 1.0E-7` is 0 once a box is in the list; a move of `lengthSqr <= 1.0E-7` is not applied (1.21.2+ unless it lost less than that) |
| Step | lift, across, down by the lift | 1.14-1.20.6: three tries (up and across, up from the box grown along the move then across), down by the requested y; 1.21+: each height of the boxes met (`collectCandidateStepUpHeights`), lowest first |
| Clip | exact compare | 1.14+ `horizontalCollision` only if an axis lost `1.0E-5F` (`Mth.equal`; bytecode of 1.14.4 and 1.16.5); 1.18.2+ its motion stops only then too |
| Friction block | `floor(y) - 1` | 1.15+ `floor(y - 0.5000001)`; 1.20+ the supporting block: of those under the box, the one whose centre is nearest to the feet (of two as near, the later in y, z, x), found after each move that ends on the ground |
| Sine table | vanilla, OptiFine | the same; 1.21.11+ vanilla is `Mth.sin(double)` (`DoubleIndexMath`) |
| Ladder box | 2/16 deep | 3/16 deep (from #230) |
| Climbing (ladder, vine) | x/z clamped to `0.15F`, y to `-0.15D`, sneak holds; lift 0.2 after a move against a wall | the same up to 1.13; 1.14+ y to `(double) -0.15F` and the lift also with the jump key (`(horizontalCollision \|\| jumping) && onClimbable()`), in the air too; the fall distance is cleared |
| Soul sand | 7/8 high, x0.4 per block the box touches after the move | the same up to 1.14; 1.15+ x`(double) 0.4F` once, the speed factor of the block at the feet or else the one at the friction height (1.20+: under the supporting block; a box over cells that differ is not judged) |
| Snow layer | (layers - 1) / 8 high | the same; 1.13+ one layer has no box (ViaVersion may show it as two, so one layer is not judged for 1.13+) |
| Fence | a post and an arm to each joined side, 1.5 high | the same shape (1.9-1.12 pillar and side boxes, 1.13+ `FenceBlock`); joins: see below (from #263) |
| Wall | one box over the joined sides, 1.5 high (a straight wall narrowed to 6/16) | the same up to 1.12.2; 1.13+ arms 6/16 wide and a post 8/16 wide, all 1.5 high, the post left out only on a straight wall with air above (ViaVersion's `WallConnectionHandler`) |
| Pane, iron bars | 2/16 thick; joined to nothing: a cross | 1.9+ a post and an arm to each joined side, 1 high; joined to nothing: the post alone up to 1.12.2, the cross for 1.13+ (ViaVersion's `GlassConnectionHandler` on a 1.8 server) |
| Vine | climbable wherever it is | the same; a 1.13+ vine with no cube beside it may be air when ViaVersion's `vine-climb-fix` is on |
| Stairs | slab and step, corners from the neighbouring stairs (in the client) | the same shapes; 1.13+ shows the shape ViaVersion computes (`StairConnectionHandler`, 1.12's `getStairsShape`), straight without its joins (from #230) |
| Chest | 14/16 high, 1/16 in from each side, stretched to a chest of the same kind; one bounds shared by all chests | each chest its own bounds (`getBoundingBox`, north, south, west, east); 1.13+ the type ViaVersion computes (`ChestConnectionHandler`): 1.12's side only for a chest facing across the join, single without its joins; ender chest the same everywhere |
| Door | 3/16 thick, side from the lower half (facing, open) and the upper half (hinge), whatever block is there | 1.9-1.12 the other half only from the same door; 1.13+ ViaVersion's joined state (`DoorConnectionHandler`), without its joins each half alone (the lower half with the right hinge, the upper half east and closed) |
| Trapdoor | 3/16 thick, bottom, top or open against its side | the same shapes; 1.9+ an open trapdoor over a ladder may be climbed (not played: unknown) |
| Farmland | full cube | the same up to 1.9.4; 1.11+ 15/16 high; 1.10-1.10.2 share a protocol number but not the box (not judged) |

Fences, walls and panes join their neighbours by the release's rules: 1.9-1.12.2 clients join them themselves
(`canConnectTo`; 1.12 by block face shapes), 1.13+ clients show the block states ViaVersion computes for them
(`serverside-blockconnections`, its connection table) and do not join them again. A join is used only where every
rule gives the same answer (`BlockShapes.modernJoin`): a fence of the same kind, a wall to a wall, a pane to a pane,
iron bars or (not 1.12) glass, and the plain opaque cubes all of them join; nothing to blocks without a box, carpet or
half slabs. For 1.13+ the joins follow this server's ViaVersion settings (`serverside-blockconnections`,
`blockconnection-method`, read at enable from the configuration the running ViaVersion has loaded,
`ViaBlockSettings`; settings that cannot be read count as not known); the same read tells whether `vine-climb-fix` may
turn a free vine into air.

Stairs, chests and doors are shaped the same way from #230: 1.9-1.12.2 by the client's own rules, 1.13+ by the state
ViaVersion sends. Where that state depends on its joins and they are not known, only the shapes every setting gives are
used (straight stairs, single chests, a door half whose own data already gives its box); the rest are not judged.
Data that ViaVersion's 1.12 to 1.13 block mappings do not cover (stairs 8-15, chests not facing a side, farmland 8-15,
doors 12-15) is another block on a 1.13+ client and is not judged either.

World states the branches do not model (`ModernBlocks` maps their blocks to unknown, `PlayerPhysics` marks the move
uncertain, `PredictionWorld.pushFree` covers entity pushing) make the tick uncertain: it is not judged and the
prediction follows the client. An item may be in use the server does not see (the off hand, the shield ViaVersion
shows for a sword): both are tried.

Skipped idle ticks (1.9-1.21.1, and 1.21.2+ before ViaVersion 5.13): a tick without a packet moved less than the move
threshold from the last sent position, kept the rotation and the on-ground. The translator's idle packets never
reach the checks ("Idle packets"); the most ticks that can have run before a packet (`Tick.ghosts`) are
`TickSpans.skippedBeforeTick()` (at most 20, the position refresh). A tick no input explains from
the last state is tried again from the end of every idle run (one input held for 1 to `ghosts` ticks, the last tick's
or this tick's sneak, sprint and item, no jump), each tick within the threshold with the last sent on-ground; a run
stops at a fixed point. After a tie (inputs that ended alike and left different states) the runs start from each of
the states kept (from #263; before, a tick after a tie was not tried after skipped ticks). The client sends its sneak and sprint changes in skipped ticks too: two or more since the last
flying packet mean a skipped tick may have run with the other state, which the runs then try (from #230); the tick
after a run takes the run's sprint as the one before it (the air speed reads it up to 1.18.1). On a ladder or vine the
lift after each skipped tick depends on a wall or the jump key, so the motion after such a tick is followed loosely. A tick the search explained directly is followed loosely when one idle tick could have run
before it (held at an edge, or at rest), since its motion may be another. Idle ticks are tried with each sine table when
the tick is as near as those differ, and one that touched an unknown block leaves the motion unknown. A velocity is never put into an idle run: a
knockback moves the client past the threshold in the tick it takes it, so a refused knockback after an idle span is
still a miss.

From 2026-12-22 the input rules (`docs/checks/input-rules.md`), GroundSpoofA/B and PhaseA-D
judge 1.9+ too (below); KillAuraH and the NoFall debt still read 1.8.9 rules the branches do not have. Only flags: `Punisher.VIA_FLAG_ONLY` (no ban; a setback
only with `mitigation.setback-newer-clients`).

Setbacks (#370; `mitigation.setback-newer-clients`, off): with the switch on, the checks that set a 1.8 client back do
the same to 1.9-1.21 clients; everything else stays flag-only. What differs:
- The blocks a client holds were only followed on a real server for a session with `WallChecks` (1.8), so PredictionA,
  Speed, Fly, Phase and the drained Velocity checks never judged a 1.9+ client there: every block was unknown. The
  offline tests, which hand the blocks over themselves, did not show it. `OutboundBridge.followsBlocks` now also asks for
  `PredictionChecks`.
- A target run on along a refused knockback (`docs/checks/prediction.md`) counted packets. A 1.9-1.21.1 client that stands
  still sends one a second, so an anti-knockback client was lifted a little higher by each hit (12.5 blocks).
  `TargetRun.projectByClock` runs the target on by the clock.
- 1.17+: the first tick after a teleport equals its answer and looked like the position packet of a use-item
  (`UseRotations`), so the client still counted as near the place before the teleport: the next failure sent it back
  there, once through a wall. While the client owes the position after an answer, that packet is its tick.
- A client that stands still sends a reminder of the same position after ticks that left it out. That was taken for a
  possible end of a hidden jump and loosened PredictionA by half a block for the next ticks, so one refused knockback
  could hide the next (once for a whole run). A jump that ends where the client stood hit a ceiling, which cleared its
  motion.
- 1.14-1.18.1: our physics called a sideways move under `1.0E-7` (walking almost exactly along an axis) a wall. The live
  bot, which moves by the same physics, stopped its sprint on flat ground and the NoStop rule (then WTapC) flagged it as soon as the blocks
  were known. The check was right about the stop; no real client makes it. Fixed in the collision flag ("Clip" above).
- Measured: `LiveLagTest` `vialag` (`docs/LIVE-TEST.md`).

Measured: `ModernMovementTest` moves a client of 13 releases (1.9 to 1.21.11; 1.21.2+ with and without the tick end)
by its own release's code over blocks the branches model, sending packets as 1.9+ does
(idle ticks send nothing; the timing bound one higher now and then), 8 seeds x 2,500 ticks each: 0 PredictionA and 0
VelocityD failures, 43-66 % of the ticks strict. Refused knockback (all, or 40 % of it horizontally), 1 % ground speed
and sprint air acceleration without sprinting are each caught on 1.12.2, 1.14, 1.18.2, 1.21 and 1.21.5 (100+ failures
per 4 seeds). `ViaTraceTest.viaTraceMovesAsItsRelease` replays the real 1.21.9+ trace: PredictionA fails 5 ticks (43 as
1.12.2), VelocityD none of the 9 knockbacks it judges. It has no blocks recorded (the floor is
inferred, walls are missing) and is a cheat that sends its own sprint packets around hits, so its failures are no
legit measure. From #263 the arena also has fences, walls, panes and iron bars (a pen, a wall with a corner and blocks above,
a pane line meeting bars, single pieces, random pieces): 0 failures on all 13 releases with ViaVersion's joins known and
unknown, 856-1,389 judged ticks touching them per release, and a client that
walks through them is caught on 1.9, 1.12.2, 1.13, 1.16.2 and 1.21.5 (18-65 failures per 4 seeds). The joins and
shapes per release are in `ModernJoinsTest`. From #230 a third arena has a stair field (outer and inner corners), a row
of chests (single, joined across, joined along, north to south, an ender chest), doors (closed, open, halves of two
doors), a trapdoor field, an open trapdoor over a ladder and farmland: 0 failures on all 13 releases with ViaVersion's
joins known and unknown, 3,800-5,100 judged ticks touching them per release with the joins known (2,800-5,000
unknown), and a client that walks through chests, doors and trapdoors is caught on 1.9, 1.12.2, 1.13, 1.16.2 and 1.21.5
(93-152 failures per 4 seeds). Shapes per release: `ModernShapesTest`.
No legit 1.9+ trace with blocks exists yet: until one has been replayed with 0 failures, PredictionA and
VelocityD only flag 1.9+.

### Liquids, swimming, cobwebs and slime (from 2026-12-22)

Water, lava and cobwebs are played for 1.9-1.12.2 and 1.14+ (`ModernBlocks.liquids`; `PlayerPhysics`, `ModernFluid`),
slime for every release. 1.13-1.13.2, the first releases that swim, have rules of their own that are not played: a
tick near a liquid or a cobweb is not judged there. What does not exist on a 1.8 server is not played either: bubble
columns, honey, powder snow, soul speed, elytra, riptide, wind charges, levitation and slow falling.

| Fact | 1.9-1.12.2 | 1.14+ |
|---|---|---|
| Liquid met | 1.8's scan; the way out of a liquid against a wall (`isAnyLiquid`) stops below `ceil` of the box's top, 1.8.9 reads `floor` of it too | the box less 0.001, by the height of each block's fluid (`updateFluidHeightAndDoFluidPushing`) |
| Push | 0.014 along the flow in water | the mean of the flows met, scaled below 0.4 deep: 0.014 in water; lava from 1.16 (0.0023333333333333335, 0.007 in the Nether) |
| Falling water pulls down | beside a block with a solid side: 1.12 cubes but ice, leaves, glass, glowstone, beacon, sea lantern | beside a block whose far side is sturdy (`isFaceSturdy`: the collision shape covers it; never leaves or ice; soul sand and eight layers of snow from 1.16) |
| Swimming | - | sprint with the eyes in water (1.16+: at the end of the last tick; 1.17.1+ also water at the feet), until the sprint or the water ends; the box is 0.6 high, the look pulls the motion up or down |
| Crouching | the box is 1.65 high while sneaking, from the end of the tick | the box is 1.5 high; under a lower ceiling the player crawls (0.6) and moves at the sneak speed. 1.21.4 also stops its sprint then |
| Depth Strider | boots, as 1.8.9 | the same; 1.21+ the attribute, which ViaVersion sends with some packets that carry the boots: none and every level worn in the session are tried in each tick |
| In lava | 1.8's box | 1.14, 1.15: a flag the last move's end left (a teleport keeps it); 1.16+ by the fluid's height |
| Cobweb met | the box less 0.001 where the move ended | the same up to 1.19.2, less 1.0E-7 from 1.19.3, 1.0E-5 from 1.21.2; 1.21.2+ also on the way there (up to 1.21.4 only for a move of a block, from 1.21.5 axis by axis) |
| Slime | as 1.8.9 | the block 0.2 under the feet (1.20+: under the supporting block); from 1.21.2 walking on it slows behind the whole tick's friction and gravity, before that within the move |
| A corner | - | 1.14-1.18.1 stop only z when x and z are both blocked: the kept x motion follows keys the position does not show, so the tick after is loose |
| Shapes overlapped by at most 1.0E-7 | block | do not (1.16+: a full cube still does) |

A teleport clears the motion but keeps the client's on-ground, keys, pose, swim and the cobweb or lava it touched last.
Ticks with a teleport on its way are not judged; what they leave is taken from the packets and the blocks at the
position sent (`PoseFit.skipped`). A swim that may have begun there is tried as a second start.

### Checked against the real clients (from 2026-12-22)

The movement code of eleven releases (1.12.2, 1.14.4, 1.16.5, 1.17.1, 1.18.2, 1.19.4, 1.20.4, 1.21.1, 1.21.4, 1.21.5,
1.21.11) was run itself: Mojang's own player class, headless, on the blocks ViaVersion shows, pressing random keys like
a player (chasing points, jumping, sprinting, sneaking, drawing a bow, knocked back, teleported), every packet through
PredictionA, Phase, Speed, Fly, Step, NoSlow, Velocity, KeepSprint, GroundSpoof, Jump, Sprint, Timer and
BadPackets. The arenas: pillars, slabs, ice, carpet, low ceilings; stairs, fences, walls, panes, doors, chests, ladders,
vines, snow, soul sand, farmland; pools, flows and waterfalls of water or lava; cobwebs; slime. A vanilla client flags
nothing, and 65-90 % of its ticks are judged. The clients are not in the repo (Mojang's code); what they sent is:
`core/src/test/resources/vanilla/<release>.gz`, played back by `VanillaRecordingsTest` in the same arenas
(`VanillaClientRun`, whose random numbers must not change: a new arena or key means new recordings). The `cheats-`
files are the same clients on other blocks than they are told (solid or missing liquid, no cobweb) or 5 % faster in
water: PredictionA fails each within a second.

## GroundSpoof, FastLadder and the input rules (from 2026-12-22)

GroundSpoofA/B and PredictionA's input rules (`docs/checks/input-rules.md`) judge what the prediction
proves, so they run on the release's own; their rules, read from the decompiled clients (`LocalPlayer.aiStep`, `Entity.move`,
`LivingEntity.handleOnClimbable`), per release:

| Rule | 1.8.9 | 1.9+ |
|---|---|---|
| On-ground | `isCollidedVertically && motionY < 0` of the move | the same in every release (1.18.2+ `verticalCollisionBelow`) |
| Jump delay | 10 ticks while the key is held, cleared with the key up | the same; the rule counts the idle ticks a skipping client may have run before a packet (`MovementPredictor.idleBound`: the timing bound, 0 where the search proved none ends there) |
| Sprint stop | `moveForward < 0.8` (no forward key, sneak x0.3, item x0.2), a wall, food <= 6 | 1.9-1.13.2 the same (1.13: also at the water surface). 1.14+: no forward impulse, food <= 6, a wall, the water surface; sneaking and an item keep a running sprint (only no start: impulse >= 0.8 after the scaling, 1.21.5+ `canStartSprinting`). 1.18+: a wall only if the move it left is more than 8 degrees off the keys (`isHorizontalCollisionMinor`). 1.21.4: also the crouching pose or an item in use (`shouldStopSprinting`) |
| Sneak | the shift key of the tick | 1.14+: the crouching pose, the shift key sent with the tick before |
| Ladder climb | 0.15 clamp, 0.2 up against a wall or jumping, x0.98 | the same bound (0.1176 a tick) |
| Packets | sprint, sneak, flying | 1.21.2+: shift (`PLAYER_INPUT`/press shift) before the sprint |

- **Sprint while sneaking** (1.14+): judged only right after a tick that sent the sneak with no idle tick between (crouched for
  certain); in 1.21.4 any sprint then, in the other releases only a sprint the tick before did not have (a start).
- **Sprint after a wall**: not after idle ticks the client may have run (the last of them sets the collision); 1.18+ a wall is proven
  only if no input that ends there (its keys within 10 degrees of the move are run with every knockback, item, jump,
  speed and hit choice) left a minor collision.
- **GroundSpoofA/B**: no change; the 1.9+ registration has no NoFall debt (`setFallDebt`).

Measured (`ModernMovementChecksTest`, `ModernMovementSimulation`: a packet-level client of 13 releases 1.9-1.21.11,
1.21.2+ with and without the tick end, each release's sprint/sneak/jump rules and `sendPosition` with skipped idle
ticks, ping 50-200 ms with jitter, knockback every 2-6 s, hunger spells, head hitters, 4 seeds x 6,000 ticks, two
holding the jump key): 0 GroundSpoof/Jump/Sprint failures. NoFall (GroundSpoofA), NoGround (GroundSpoofB), and
by PredictionA OmniSprint, a sprint kept after a wall, a sprint started or kept crouched and NoJumpDelay under a ceiling
are flagged on all 13 releases. Found by it and fixed: a sprint after idle ticks (a 1.21.2 client at rest against
a wall started a sprint after a knockback) and the 1.18+ minor wall judged with the first keys the search landed with (in
a corner every key ends alike). The 1.12.2 seed holding the jump key at a sneak edge on a pillar fails PredictionA once
(0.0014, the jump tick's clamp); handed to the PredictionA audit.

## Phase (from 2026-12-22)

PhaseA-D judge 1.9+ with the release's lowest box (1.65 sneaking 1.9-1.12.2, 0.6 swimming/crawling from 1.13), both
horizontal axis orders from 1.14, the release's move threshold as the left-out radius (and after idle ticks), and only
the shapes `ModernBlocks` models; flag only, no glitch guard (`docs/checks/phase.md`).

## NoSlow (from 2026-12-22)

PredictionA's NoSlow rule (`docs/checks/input-rules.md`) judges every 1.9+ client, flag only. The slowdown is the same 0.2 on both inputs in every release (`LocalPlayer.aiStep`; 1.21.5+ `modifyInput`, with the same length for a
diagonal). The branches:

| Rule | 1.8.9 | 1.9+ |
|---|---|---|
| Sprint while using | stops before the move | the same up to 1.13.2 and in 1.21.4; 1.14-1.21.3 and 1.21.5+ sprint on (only no start), with the sprint's speed and jump boost |
| When a use is sure (`SureUse`) | from the `C08` | from the `C08` for a bow, food, a drink and a sword that blocks itself (1.21.4+, ViaVersion 5.2.1+), unless a flag byte without the bit is under way; otherwise, and for the shield of 1.9-1.21.3, once the client answered past the flag byte with the bit |
| What ends it | `C07`, `C09`, a server packet for the stack | also the flag byte without the bit, a window click that may move the stack, a drop |
| Cutoff, idle ticks, pushing, floor | | as Speed (above): no verdict on a span that may hold idle ticks, near players and mobs, or on a floor that is not plain under the whole box |
| Slime | | no verdict on the move after the one that ended on it, which slime slowed by more than friction |
| Sneak edge | on the ground, 0.3 at once | from 1.16.2 in the air too; from 1.14 the slowdown follows the pose, so the first tick of the shift key may keep a full sprint jump's motion |

## KillAura and AutoClicker (from 2026-12-21)

Facts (decompiled clients, ViaVersion source, cheat sources):

- A 1.9+ click on an entity sends the attack, then the swing (`Minecraft.startAttack`: `gameMode.attack`, then
  `player.swing`); 1.8.9's `clickMouse` sends the swing first. A miss sends the swing alone. ViaVersion passes the swing
  without its hand (an off-hand swing arrives as a `C0A` too) and cancels off-hand interacts.
- 1.21.11+ spectators attack (spectate) without a swing (Grim `PacketOrderB`).
- A successful item use (snowball, egg, pearl, rod) swings right after its `C08` with face 255: not a click.
- With attack speed 20 a module timed by the cooldown attacks every tick (20/s): Wurst TriggerBot's speed "auto",
  Meteor KillAura's default delay. Wurst's `AttackSwing` default sends no swing packet; Argon's TriggerBot clicks a
  sword every 540-550 ms.
- The real 1.21.9+ trace (a reach cheat) sends attack, swing, swing for every attack (0 attacks without one); 2,538 of
  its 2,821 spans and 511 of 527 attack ticks are proven one tick.

Checks (version branches in `OrderCheck`, `UseCheck` and `RightClickCheck`, `TriggerCheck.version`, `AutoClickerChecks`; only flags, also
with ViaVersion on the proxy through `LateViaCombat` and `LateViaKillAura`):

- **KillAuraA**: the swing must come directly after the attack; a transaction answer may come between, any other packet
  breaks the pair (`Clicks.swingFollows`). 1.21.11+ spectators are exempt.
  From 2026-12-22 (#243) also the rest of 1.8.9's order: no sprint or sneak change of the same tick before the attack,
  and no transaction or teleport answer between it and its tick's flying packet. It needs a span of one tick: a player
  who sneaks in a tick without a flying packet and hits in the next sends the same packets. Where the move proves the
  tick, an attack counts as on 1.8.9; where only the packets' timing does ("When a span is proven one tick"), an eighth
  of that, failed or passed, and a failure is reported only once ten confirm. In a longer span the order counts for
  nothing, either way.
- **KillAuraI** (triggerbot): the mouse-over with the release's pick (no border, its look formula and pick yaw, standing,
  sneaking and swimming eyes, the eye grown by the move threshold), judged only on proven one-tick spans; for 1.21.11+
  also the item pick (from 2026-12-22, "The 1.21.11+ item pick").
- **AutoClicker**: the clicks of a span that may hold skipped ticks are spread over them for the rates (A, C). An
  interval is known when as many flying packets lie between the two clicks as the most ticks they may span (the
  spans' own bounds, capped for all of them together by the time since the anchors before the first click's span:
  one skipped tick shadows the next second of spans, but they hold it once). Otherwise it lies between the two.
  Such an interval breaks B's pairs and I's run, and leaves an H block unjudged unless both its bounds take it in.
  D and G take it at its shortest, with the window's budget: the time since the anchors before the window's first
  click bounds the ticks all its intervals together may lack, since the intervals between two clicks add up to the
  ticks between the first and the last. D counts that many of its 1-tick intervals as longer; G takes the largest
  variance the budget allows (all of it on the longest, at none or all of it, the variance being convex in it) and the
  least whole-tick minimum; a window that is neither steady nor unsteady whatever they were leaves G's run as it is.
  E (no outlier allowed) and J are not judged while their window holds one. Leaving such intervals out instead biased
  H: dropped intervals are the long ones, and a 1.12.2 hand reached the same longest gap three blocks in a row. An idle
  packet is no tick: its clicks go with the next flying packet's span, which may then hold a skipped tick.
- **KillAuraE** (from 2026-12-22, #390): `Minecraft.handleKeybinds` drops the attack clicks of every tick in which the
  client uses an item, on every release; else the attacks come first, the uses after them. So an attack fails while
  `SureUse` says that a use goes on ("NoSlow" above: from the `C08`, or from the server's flag byte where ViaVersion's
  shield decides), also while the server packet that ends it is still under way, and, on spans proven one tick, in the
  tick of a release or after a `C08`. A meal only the server goes on with counts as for 1.8.9.
- **KillAuraA, open dig** (#390): `continueAttack` runs after the clicks and aborts the dig in the tick of an attack on an
  entity (`stopDestroyBlock`), left out only while an item is in use, so a START in an earlier span, an attack in a span
  without `C07` and `C08`, then an ABORT or FINISH never come from vanilla, however many ticks the span holds. A
  1.17-1.20.6 use that ViaVersion cancels leaves its own flying packet between the two: such an attack waits one span.
- **KillAuraJ** (#390): a right click on a player as for 1.8.9, never while an item is in use. Up to 1.21.11 with the
  pair `INTERACT_AT`, `INTERACT` (26.1+ sends one packet, which ViaVersion splits: not judged). The hit point lies on the
  box without the 0.1 margin (1.21.11+ also with it), at the height of any pose; a ray from inside the box gives the
  eye, so a near attacker's point inside it proves nothing.
- The aim checks of KillAuraChecks (KillAuraD, F, G, M, AimH, M, P): "Aim" below.

KillAuraA's swing rule is Grim's `PacketOrderB` for 1.9+ (an attack whose next packet, answers aside, is not its
swing), here behind ViaVersion on a 1.8 server. Grim has no autoclicker or triggerbot check to compare with.

Measured:

- Real 1.21.9+ trace (`ViaTraceTest`): 0 attacks without a swing, KillAuraA/I 0 failures. Its two swings per attack
  double its click rate: AutoClickerA 18 failures (a cheat trace; no vanilla client swings twice).
- `ModernAuraTest` (26 cases: order, idle packets, spectators, item-use swings, one-tick proof, skipped spans,
  a bounded clicker on a 1.12.2 client standing still a tick every 10 s fails AutoClickerH, a clicker in every tick
  over 0-80 ms of jitter fails AutoClickerD).
- `ModernUseAttackTest` (#390): 13 releases that fight, right-click the player, dig, eat, draw bows and block, by the keys
  and by the flag byte, with a shield from ViaVersion, none, or unknown settings (proxy), taps, drops, slot changes, worn
  swords, open inventories, idle ticks and 50-200 ms of ping: 0 failures of KillAuraA, E and J in 2,880 runs of 6,000
  ticks (40 seeds). The first run found one: the cancelled use of 1.17-1.20.6 above. Attacks while using, in the tick of
  a release and in the middle of a dig fail on every release.
- `ViaTriggerTest`: every `TriggerTest` case (legit hands pass, triggerbots fail) as a 1.12.2 and a 1.21.1 client.
- `ViaKillAuraSimulationTest`, legit: the 23 `KillAuraChecksTest` profiles (ping, jitter, fps, stutters, cinematic,
  zoom, sensitivity, teleports, respawn, long fights) as 1.12.2 and 1.21.1, 3 seeds each: 0 failures of KillAuraA and
  AutoClickerA-J; over 20 seeds 0 failures of KillAuraA and AutoClickerA-H, J (920 runs). The simulated hand
  (random click times) fails KillAuraI and AutoClickerI about as often as it does as a 1.8.9 client (3 of 460 runs
  each).
- Without the version branches (1.9+ judged as 1.8.9) nearly every 1.9+ attack fails KillAuraA (its swing comes after
  it).
- KillAuraA's order (2026-12-22): an aura that resets its sprint before each attack and one that attacks after its
  movement packet, confirmed in 10 of 10 fights of 30 seconds on 1.9, 1.12.2 and 1.21.1 as on 1.8.9 (before: 0 of 10).
  Legit: 0 failures in 1,890 fights (23 profiles,
  three ways to sprint, ten seeds, three releases; 1.29 million attacks), and 0 reported in 396 hours of a player who
  stands still, sneaks and switches targets on 11 bad networks (8.5 million attacks, 240,000 of them right after a sneak
  or sprint change; the fullest buffer 0.75 of 2.5).

## When a span is proven one tick (from 2026-12-22, #243)

A 1.9-1.21.1 client sends nothing for a tick in which it neither moved nor turned, so what lies between two of its
flying packets may come from several ticks. KillAuraI, KillAuraA's order, AutoBlock, Interact, the exact eye of
Reach and Hitbox and others judge only a span that held one (`TickSpans.tickGap() == 0`). Two things prove that:

- **The move** (`TickSpans.tickCertain`, `IdleSkips`): the tick moved the player further than one after a skipped
  tick can. It holds whatever the network does. In the legit corpus 22 % of the attacks come in such a tick (median
  trace 24 %).
- **The timing** (`SkippedTicks`): the packets of the last second leave no room for another tick. That holds as long as
  one of them came in time. After an uplink stall of more than a second none is left in the window: what the stall held
  up arrives at once, and until 2026-12-22 every packet of that burst read as one tick, however many the client skipped.
  Now each packet keeps the server time the client had answered by then (`LatencyTracker.answeredNanos`, when the last
  own transaction it answered was written), and three of the last twenty must not have come further behind that than this
  one (20 ms of slack). Otherwise the answers bound the span instead (`SkippedTicks.most`): the client ran no more ticks
  in it than the server time it answered holds, and one more. That is never less than two ticks, so it proves nothing,
  and the checks that count ticks get what the span can have held.

Measured on 18 simulated networks (jitter, spikes, steps, ramps, stalls of 0.3-3 s that drain at once or slowly, each way
and both, server lag) at 12-250 FPS, 18.7 million spans of a client that skips one tick in ten:

| Rule | Spans with a skipped tick called one tick | One-tick spans proven |
|---|---|---|
| arrival times alone (before) | 10.2 % (181,192 of 1,780,944) | 18.5 % |
| and one packet no further behind | 0.29 % (5,113) | 10.8 % |
| and three (now) | 0.019 % (342) | 7.4 % |

What it proves less is mostly what it had proven by luck in stalls: at 60 FPS a steady line keeps 14.9 of 14.9 %, one
with 0-40 ms of jitter 11.6 of 11.6 %, one with spikes of 50-400 ms 14.1 of 16.5 %. What is left comes when the delay
falls by a tick on the way up just as it rises on the way down.

The movement checks (PredictionA, SpeedA, FlyA) take the same bound for the ticks they let a player slide on unseen.
A legit walker whose uplink stalls every 5-25 s failed them where it had let go of the keys in such a burst (1.12.2, 1.14
and 1.16.5, each 12 runs of 5 minutes per stall length; `ModernMovementSimulation.uplinkStall`):

| Stall | Before | Now |
|---|---|---|
| 0.6 s | 0 | 0 |
| 1.2 s | PredictionA 15, SpeedB 5, FlyA 2 | 0 |
| 2.5 s | PredictionA 354, FlyA 86, SpeedB 63, SpeedC 7, SpeedA 2 | 0 |

They judge 0-1.5 % fewer ticks for it.

PredictionA (with its NoSlow rule) and Phase fail a single tick, so what is left above still reached them: on a line of 300 ms
with 80 ms of jitter that loses 3 % of the packets each way, one skipped tick in 300 arrives as if there were none, and at
the top of a jump it decides the next tick (21 of 594 legit runs of 5 minutes, and once in the live test). They take the
bound as it is only where the line is steady (`SkippedTicks.steady`: five of the last twenty packets came as close behind
the server's time, within 20 ms, as any of the last 8-16 seconds). Elsewhere they take one tick more, or what the packets'
own lateness leaves room for (`SkippedTicks.mostUnsteady`: every packet of a burst is late, by several ticks): too low for
4 of 396,000 spans instead of 254 (`SkippedTicksSimulationTest`). The runs that failed are in `ModernMovementLegitTest`.

A steady line does not show how late the client itself ran its ticks. A tick runs in the first frame after it is due, so
where a frame is about as long as a tick (18-22 fps) every tick of a second can come more than 20 ms late, until one
frame runs two of them; if the first is an idle one, its packet is missing and the arrival times leave no room for it. A
legit 1.12.2 bot at 20 fps failed PredictionA so in a live test (2026-12-23), and 14 of 750 simulated runs of 5 minutes
at 18-22 fps on five releases did. The frames show themselves: a client answers a transaction at the start of a frame,
and a tick was not due yet in the last frame before its own. `SkippedTicks.byFrames` therefore gives each anchor the
lateness its frame allows instead of 20 ms, and the two checks take the third least room of them where that is more. Now
0 of 750, and a client at 60 or 144 fps is judged on as many ticks as before (69.2 % of its one-tick spans on a steady
line; at 18-22 fps 33.7 % instead of 34.6 %). The proofs of the other checks (`SkippedTicks.most`) do not use it yet: one
span in 1,000-2,700 with a skipped tick is still called one tick at those frame rates.

The simulated movement cheats on 1.12.2-1.21.1 (`ModernMovementSimulation`) are caught in as many runs as before, with
0-10 % fewer flags, and fewer still where a tick shows little: NoJumpDelay 43 %, sprinting into walls 30 %, sprinting
while sneaking 24 %, sprint resets with the forward key down 20 %.

From 1.14 to 1.20.6 a client that steps off the edge it was landing on goes up 0.6 and all the way down again, and is on
the ground if that sum is not the fall it wanted to the last bit. There the reported on-ground is taken as it is
(`PlayerPhysics.toldGround`); the position is judged as always.

The entity model behind Reach and Hitbox takes the same bound for the ticks the client's view of an entity may have
advanced unseen, and where no packet came in time no skip clock limits them (`SkippedTicks.allowance`). A legit fighter
who stood still for some ticks in such a stall was otherwise judged against a view the client had left (12 fights of
5 minutes per release, 8 % idle, 1.12.2 / 1.16.5 / 1.21.1):

| Stall | Before | Now |
|---|---|---|
| 0.6 s | 0 | 0 |
| 1.2 s | 0 / 0 / HitboxB 1 | 0 |
| 2.5 s | ReachA 33 / 31 / 46, ReachB 29 / 31 / 40, HitboxB 11 / 6 / 6, in 33 of the 36 fights | 0 |

`SkippedTicksSimulationTest` holds the model to this (15 networks), `ModernAuraTest`,
`ModernMovementLegitTest.legitClientAfterLongUplinkStallsFailsNothing` and
`AttackGeometrySimulationTest.longUplinkStallsFailNothing` a burst after a stall of 1.5-2.5 seconds.

## The 1.21.11+ item pick (from 2026-12-22)

ViaVersion 5.7.0+ adds `attack_range(0, 3, 0, 4, 0.1F, 1)` to every item it sends a 1.21.11+ client when the server is
1.8 or older (`BlockItemPacketRewriter1_21_11.appendItemDataFixComponents`, option `use-1_8-hitbox-margin`, default
true), so that items reach like 1.8's 0.1 border. An empty hand has no item and no component. Decompiled 1.21.11
(Mojang names) and 26.1, identical:

- `LocalPlayer.raycastHitResult` takes the component of `getActiveItem()` (the main hand while not using an item,
  and an attack is only possible then) and picks with `AttackRange.getClosesetHit` first. Only if that finds nothing
  (a miss) does the normal pick run (current rotation, 3.0, no border). A block it finds (within 4.5) is the result
  and no entity pick follows.
- `ProjectileUtil.getHitEntitiesAlong`: the ray starts at `getEyePosition()` along `getHeadLookAngle()` (the current
  pitch and `yHeadRot`, which `Player.aiStep` sets to the yaw of the previous tick: the head yaw of 1.9-1.10) and is
  `3 + max(0, getKnownMovement() . look)` long (`deltaMovement`: the client's motion after its last tick, knockback
  and pushes included). `getManyEntityHitResult`: the eye inside a box is a hit at the eye; else the ray's entry into
  the real box; else, if it enters the box grown by 0.1F, the hit point is where the line from that entry to the box's
  centre enters the real box (`clip`; a block between drops it). An eye between the two boxes is not in the real one
  and has no entry into the grown one (`AABB.clip` tries only the faces ahead), so nothing is hit unless the ray
  enters the real box. The nearest hit point of all entities wins.
- `Minecraft.startAttack` sends the attack only if that hit point is within `maxReach + hitboxMargin` (3.0F + 0.1F,
  summed as floats: 3.1F; creative 4.1F) of the eye (`AttackRange.isInRange`); farther, it only swings (no miss, no
  cooldown reset). A right click on the same result is sent while the real box is within the entity reach
  (`isWithinEntityInteractionRange`, 3.0), whatever the hit point.

Modelled in `AttackGeometry` as item looks next to the normal ones: the head-yaw candidates of 1.8 (previous yaw,
the previous tick-ending one after a teleport answer, and the previous rotation whole for a client that skips idle
ticks) with the client's own hit point (`itemHitDistance`) less 0.1F against the reach, every ray length from 3 up
(the motion is not known well enough to bound it, and the 3.1F limit on the hit point binds anyway). The hand is not
known, so both picks are always allowed. The nearest point of an attack may be 0.1F farther (ReachB, the
impossible-hit gate), a right click's not. KillAuraI's crosshair counts the item pick as on. A server that turns the
option off gets the lenient side of this.

- **MisplaceA**: a hit point that came through the margin does not lie on the look ray. The line it was moved along
  runs through the box's centre, so the entry into the grown box is known exactly from the hit point, and that entry
  must lie on the ray (`HitPointGeometry.offRays`), to the same margin as a normal hit point.
- **WallA to WallE**: the look only has to reach the target's margin before a block (`AttackResult.targetBorder`,
  `lookLimit`). Another player covers the target with its real box only, and only so far before the target's margin
  that its hit point is surely the nearer one: the target's may lie up to a quarter of the way to its box's centre
  nearer than where the look entered the margin (`ItemPick.depth`, `PlayerCovers.setPick`: 0.195 along a
  horizontal axis, 0.27 along the vertical one for any look, less along a known one).
- **KillAuraG and AimP**: the crosshair half width is 0.4 again, as on 1.8 (`KillAuraChecks.crosshairHalfWidth`).

Blocks are picked the same way: a block within 3 blocks (plus the motion) of the eye is found along the previous
tick's yaw with the live pitch. `version.BlockPick` tries that rotation too from 1.21.11 (InteractA-D, ScaffoldA-I,
resumed digs), at any distance: it is a yaw the client held a tick before, so a silent rotation gains nothing. Before,
a legit 1.21.11 client that digs or builds while it turns failed InteractD and ScaffoldB (490 and 109 confirmed flags in
`CrystalPvpTest`'s simulated fights; after it 0 flags of any check in 1,120 fights of 3 minutes on 7 releases, half
behind a proxy).

## The eye of a 1.9+ client (from 2026-12-22, #236)

What `AttackGeometry` measures a hit from, by what the packets prove (Reach, Hitbox and the shared geometry):

- **Position**. A client that skips idle ticks (1.9-1.21.1; 1.21.2+ without the tick-end packet) can have moved less
  than its threshold in a tick it sent nothing for, so its eye is a ball (0.03, from 1.18.2 0.0002) around the last
  position sent. Where the packets' timing proves that the span since the last flying packet was one tick
  (`TickSpans.oneTick()`: `tickGap() == 0` with a full window of anchors), there was no such tick: the eye is
  exactly there.
- **Rotation**. The previous packet's whole rotation (the aim of an attack in a skipped tick) is a candidate only while
  the span may hold a skipped tick.
- **Sneaking**. The eye is the one of the sneak state last sent before the attack, for each attack of a tick on its own.
  Before, a client that changed its sneaking within the last tick had both heights (0.35 apart from 1.14).
- **Swimming**. The packets do not say whether a sprinting 1.13+ client swims. Before, every hit could use the swimming
  eye, 1.22 below the standing one: a hit over the target's head was explained by it. Now a hit is measured from the
  standing and sneaking eyes first; only one that they cannot explain and the swimming eye can waits (`SwimHits`, 16 at
  most) until the main thread has looked at the blocks (`BukkitMotionView.upright`, `SwimPose`): the pose needs water
  within a block of the player's box (it was set in the tick before, from where the player stood a tick earlier), or a
  block in the way of a standing player. Neither: the hit is judged without that eye. A block that changed or is not
  known to the client, or more hits than fit: judged with it, as before.
- **No room (2026-12-23)**. A 1.14+ client under a block 1.5 to 1.8 above its feet crouches (eye 1.27) and under a lower
  one lies (0.4), without shift or sprint, and no packet says so. A 1.9-1.13.2 client that sneaked in keeps its eye at
  1.54 after the shift key, a 1.13 one that swam in at 0.4. Their hits wait in the same way (`lowestPose`), without the
  water for a client that does not sprint, and get the eyes of the poses the blocks allow: with 1.5 blocks of room a 1.14+
  client has the crouching eye and not the lying one. Before, they were judged from the standing eye and could fail
  Hitbox. The box is widened by the move the client may have left out (0.03); that alone does not put it under the
  second block of a full wall it stands beside, only a block over open or partly filled space counts there.
- A use's own flying packet (1.17+, the position and look repeated) is not counted as a tick: counting it hid a skipped
  one for a second.

A target nobody updates while the client idles: each covering of unseen ticks now keeps a branch's ball if it already
holds every way the target can go (`TrackedPlayer.coverUnseenTicks`), so a resting target stays exact and one that moved
is exact again when it has arrived.

What cooldown abuse gives: nothing here. A 1.8 server has no attack cooldown, so an aura that ignores the client's own
only clicks faster (AutoClickerA, D, E, I and the KillAura checks); the hit itself is measured the same.

Measured (`AttackGeometrySimulationTest`, `ModernClientReplay`): 1.27 million attacks of legit clients of nine releases
(1.9, 1.12.2, 1.13.2, 1.14, 1.18.1, 1.18.2, 1.21.1, 1.21.4, 1.21.11; standing, walking, running, idling, stalls, up to
300 ms and 200 ms of jitter): 0 out of reach or off the box. Of 494,000 eyes claimed to be exact, 4 were off, by less
than the threshold, all at 80 ms with 200 ms of jitter (`SkippedTicks`' bound fails when a packet is faster than the
whole second before it). Legit swimmers of five releases: 0 of 21,904 hits fail, and each of the 9,657 that need the
swimming eye fails without it.

## 26.2 to 26.4.1 (from 2026-12-22, #270 G3)

Decompiled 26.2, 26.3 and 26.4.1 against 26.1, with ViaVersion `29e220a` (`Protocol26_2To26_3`, `26_3To26_4`):

| Fact | Releases | What reaches a 1.8 server | Where |
|---|---|---|---|
| Swing packet | 26.3+ | `PUNCH` replaces `SWING`, sent explicitly after an attack, a miss and each dig tick (`LocalPlayer` no longer sends one in `swing`); ViaVersion maps it to a main-hand swing, so `C02` then `C0A` as before. Spectators still attack without one. | `Minecraft.startAttack`, `continueAttack`; `EntityPacketRewriter26_3` |
| Swing after use, place or interact | 26.3+ | none: `swing(hand, animation, false)` animates locally only, ViaVersion adds no packet. A `C08` comes without its `C0A` (26.2 and older: one right after a successful use). | `Minecraft.startUseItem` |
| Dig packets | 26.3+ | on a 26.3+ server `CHANGE_DESTROY_DIRECTION` (the same block through another face) is new between `START_` and `ABORT_DESTROY_BLOCK`, so every later action has another number; it says nothing a check reads | `ServerboundPlayerActionPacket.Action`, `MultiPlayerGameMode.continueDestroyBlock` |
| Teleport answer | 26.3+ | `ACCEPT_TELEPORTATION` carries the position and rotation; ViaVersion writes them as the position-and-look packet older clients send right after it (not on the ground): the same `C06` answer. A 26.3+ server gets the one packet, which `ModernInboundBridge` hands on as the two. | `ClientPacketListener.handleMovePlayer`; `EntityPacketRewriter26_3` |
| Entity interpolation | 26.2 | as 26.1: 3 linear steps from the current position (`InterpolationHandler`) | `LivingEntity` |
| Entity interpolation | 26.3 | `SteppedInterpolationHandler`: every move is queued as a step (ViaVersion: 3 ticks each), the entity walks the whole path of queued positions and only speeds up when it falls behind (`max(remaining / 2, 1)`, eased by half each tick; a player's update interval is 2). With a move every tick it trails about 2 moves, after a burst of moves several more. | `SteppedInterpolationHandler`, `LivingEntity.createInterpolationHandler`; `EntityPacketRewriter26_3` |
| Entity interpolation | 26.4+ | stepped, but ViaVersion sets `startImmediately` for servers older than 26.3: each move cancels the queue and lerps from the current position over 3 ticks (`Player`: `create(this, 3)`), the same positions as 26.1. | `SteppedInterpolationHandler.startInterpolating`; `EntityPacketRewriter26_4.handleVecDelta` |
| Attack charge, sprint knockback | 26.2-26.4.1 | unchanged (`Player.attack`, `causeExtraKnockback`, the same reset callers) | `Player`, `MultiPlayerGameMode`, `Minecraft` |
| Move threshold, idle ticks, tick end | 26.2-26.4.1 | unchanged (`Mth.square(2.0E-4)`, 20-tick reminder, `CLIENT_TICK_END` every tick) | `LocalPlayer.sendPosition`, `Minecraft.tick` |
| Tick order | 26.3+ | `gameMode.tick` (the slot packet) before the pick, not after; keys and attacks still follow both | `Minecraft.tick` |

So 26.3 is the one release that queues its view of other players: with a target sprinting at 0.28 blocks a tick, its
position lies up to 0.15 blocks behind and 0.09 ahead of three linear steps with a move every tick, 0.41/0.23 with 3
ticks of jitter, and up to about 1.1 blocks behind when 5 % of the moves arrive 2-6 ticks late. The entity model follows
the queue (`StepRows`, "Other entities"); 26.4's rotation-only packet, which speeds up the rest of the way, too.

## Aim (from 2026-12-22)

Facts (decompiled clients, the "Mouse turn" to "Clicks" rows above):

- A tick without a flying packet did not turn (no rotation change, no move of the threshold), so each packet's rotation
  change is one tick's turn; only the number of ticks between two packets is uncertain. `TickSpans.tickGap`: the
  most ticks beyond one before the packet (0 when every tick ends with a flying packet, 1.8.9 and 1.21.2+ with the tick
  end; the `SkippedTicks` bound for 1.9-1.21.1).
- 1.13-1.20.4 turn on every cursor event: with a mouse that reports one count at a time, every count of a tick adds the
  same float increment (within a binade of the angle), so turns of the same count total are the same float whatever
  the frames; 1.8.9's float also depends on how the frames split the counts.
- 1.11+ pick with the yaw of the tick itself, and all clicks of a frame are handled in its first tick: at a frame rate
  under 20 a one-frame flick is attacked in the first tick after it, and the frame's other ticks do not turn. 1.8.9
  picks with the yaw of the tick before, so its click in that tick still aims where the camera was.
- No pick border: the crosshair hits a player within its own half width `(double) 0.3F` (1.8.9: 0.4 with the border).

Checks (`KillAuraChecks.aimTick` with the tick gap, version branches, only flags; the Aim family is in
`Punisher.viaFlagOnly`):

- Windows "within N ticks" (combat, fight and attack windows of KillAuraD/G/M, AimH, M, P) count the most
  ticks a span may hold. Runs of consecutive ticks
  (AimH, M, P) start again after a span that may hold skipped
  ticks; KillAuraG judges an attack after the jump only where it surely came within their window.
  An attack before the translator's idle filler belongs to the client's next own packet.
- KillAuraG and AimP's frozen pitch: the crosshair half width 0.3 (0.4 with the 1.21.11+ item pick).
- KillAuraG for 1.11+: a jump attacked in its own tick whose next tick did not turn, or held exactly
  before the return, is one frame of a low frame rate and not judged. An aura that re-aims in the next tick is.

Measured:

- `ViaAimSimulationTest`: `KillAuraSimulation` turns as each release's code does (`Protocols.mouseTurn`: cursor events
  at 125-8000 Hz or one per frame, double sensitivity, `SmoothDouble`, the spyglass, fractional deltas, 1.21.2+ tick
  end). The legit hand (40 profiles: the `KillAuraChecksTest` ones, 8-25 FPS, the 1.13+ mice) x 5 seeds, runs with a
  failure:

  | Check | 1.8.9 | 1.12.2 | 1.16.5 | 1.20.1 | 1.21.1 | 1.21.4 (tick end) |
  |---|---|---|---|---|---|---|
  | KillAuraD, M, AimM, P | 0 | 0 | 0 | 0 | 0 | 0 |
  | KillAuraG | 0 | 0 | 0 | 0 | 0 | 0 |
  | AimH | 72 | 56 | 47 | 51 | 56 | 58 |

  The simulated hand fails AimH on 1.8.9 too (its aim noise and steady speed are no real hand's; the check is
  tuned on real traces), so the test holds every release to 1.8.9's count on the same profiles and seeds (within 4 runs
  or a third).
- Auras on every release (2 seeds each): rotating visibly or silently confirmed by KillAuraD, a switch aura by
  KillAuraG or AimH, a smoothing assist over the frames by AimM, a yaw-only assist and one on a human hand by
  AimP.
- `ViaAimRulesTest`: the one-frame rules (1.11 and 1.21.1 not judged, 1.8.9 and 1.9 judged, a re-aiming tick judged).
- Real 1.21.9+ trace (`ViaTraceTest`): AimM 1 failure, as 1.8.9 AimM 2 (the gap rule drops one
  window); a reach cheat whose aim was measured before as AimM 0.30 (`docs/checks/aim.md`).
- Seen on the way, 1.8.9 too: the simulated hand at 15 FPS fails AimM once in 30 seeds on 1.8.9 and 1.21.4 alike
  (scores 0.16 and 0.19). Not changed here.

## Scaffold, Tower and FastPlace (from 2026-12-22, #303)

Facts (decompiled 1.14.4, 1.15.2, 1.16.1, 1.21.4; ViaVersion source):

- One block pick per tick, at its start (`gameRenderer.pick(1.0F)` before the key handling), from the eye at the
  position the last tick ended with, along the release's look (formula and pick yaw above): the same instant as
  1.8.9's `getMouseOver`. Every press calls `startUseItem` once, a held button again when `rightClickDelay` (4) ran
  out, and all of it comes before the tick's movement packet.
- `startUseItem` tries the main hand, then the off hand: a `USE_ITEM_ON` on the picked block, then a `USE_ITEM` if it
  did not succeed. ViaVersion makes the main hand's `USE_ITEM_ON` a `C08` with face and cursor, cancels the off hand's
  (an off-hand block is a ghost on the client until the server corrects it), and makes every `USE_ITEM` a `C08` with
  face 255 and the main-hand item (`shield-blocking` drops the main hand's while it fakes sword blocking).
- Cursor: 1.9-1.10 send 1.8's bytes, `(int) (f * 16)`; 1.11+ send floats, which ViaVersion turns back into
  `(short) (f * 16)`: the same 1/16 cells as a 1.8.9 click (FastPlaceB, ScaffoldA/B/E/H).
- ViaVersion drops 1.14's `inside` flag (no check reads it). 1.19+ number their block actions, which
  ViaVersion acknowledges itself (on a Bukkit server two ticks later): the client holds the server's block updates for
  the blocks it predicted until then, within `BlockSync`'s 3 s window for its own placements.
- When that answer ends a prediction and the server's state differs from the client's (`ClientLevel.syncBlockState`), the
  block takes the server's state, and a player whose box then meets it (`Entity.isColliding`) is moved
  (`absMoveTo`) to where it stood when it changed the block first: a dig down in a protected area, a gate it opened and
  walked into. Its motion, on-ground and pose go on, no packet tells of it, and the next move starts there.
  `tracking.PutBacks` keeps the last 16 blocks a client changed with that place, for 12 answered transactions.
  PredictionA tries the place as one more start of the tick; NoSlow, KeepSprint, Velocity and Jump take such a tick as after a teleport (`PlayerContext.placements`), only if the move fits it at least as
  well as going on; Phase starts from the new position. `BlockSync.predicts` holds the client's own door or block
  until the answer (5 transactions after the server's packet).
- A 1.9+ jump rises 0.42, 0.7532, 1.0013, 1.1661, 1.2492, 1.2522 (the 0.003 cutoff keeps the apex tick's 0.003 rise
  that 1.8.9 zeroes), then falls 1.1767, 1.0247 and lands: the arc a tower follows. Jump Boost adds 0.1 a level
  in every release (1.20.5+ as the `JUMP_STRENGTH` attribute).

Checks (version branches; only flags, also with ViaVersion on the proxy, where the instances attached as 1.8 follow
the release by themselves, `LateVersion`):

Skipped ticks count once (`tracking.SkipClock`, every block check below). `TickSpans.tickGap` says how many ticks one
span may hold beyond its own, and a tick left out shows in the gaps of up to 20 packets after it. A check that needs a
skipped tick to explain what it saw takes it from its own clock, and a taken tick explains nothing else. Two bounds, both
true for every client whose ticks follow its clock: the delays of the last second's packets, and the client's own time
(every packet and every taken tick is 50 ms of it, between the last transaction it answered and now, 11 ticks of
catch-up allowed). A check judges as soon as no tick is left, and otherwise takes one instead of leaving the span out.
After an uplink stall of more than a second none of the last packets came in time, so there only the second bound counts
(from 2026-12-22, `SkippedTicks.allowance`, "When a span is proven one tick"): a vanilla player who placed or dug blocks
during the stall failed FastPlaceB, FastBreakA and NukerA (`SkippedTickAttackTest.vanillaInAStallPasses`).

- **ScaffoldA-I**: `version.BlockPick` holds the release's pick: eye heights (sneaking 1.27 from 1.14, swimming 0.4 from
  1.13 while sprint is possible, a flying 1.14+ player with shift standing), look formula and pick yaw (≤1.10 the head
  yaw: 1.8.9's combinations of previous, current and tick-end rotation; 1.11+ the current rotation, and the previous one
  as well while a skipped tick is left for the click; 1.21.11+ also the previous yaw with the current pitch, the item
  pick), and the eye grown by the move threshold whenever the position may lie behind (a skipping client never has an
  exact eye). A, B and C take every eye and rotation; a click only the eye of a lower pose explains (0.4 swimming;
  also the ones a client has where a block leaves no room to stand, "No room" above) waits (`PoseClicks`, 16 at most)
  until the main thread has looked for water or a low ceiling around the player, as Reach and Hitbox do (`SwimPose`), and
  is judged without that eye if there was none. InteractA-E do the same. E judges clicks with one certain eye, and those of a sprinting 1.13+
  client that the upright eye hits; a look that only grazes the clicked cell's cube uses a skipped tick, where another
  look clicked. D counts the ticks a turn to the block may have been held, skipped ones included; G compares a turn after
  a possible gap when the click cannot have come from the look before it. H accepts the 1.14+ hit at the eye inside the
  block; F accepts fire from 1.16.
- **FastPlaceA-C**: B takes a skipped tick for another target in the same span (the clicks of a skipped tick arrive with
  the next tick's) and fails when none is left; A and C take one for an interval that is only as long as vanilla's with
  it (a held button standing still sends no flying packet between its clicks).

Measured:

- `ViaBridgeSimulationTest`: the bridging simulator as a vanilla client of 13 releases (1.9, 1.10, 1.11, 1.12.2,
  1.13.2, 1.14.4, 1.16.5, 1.17.1, 1.18.2, 1.20.1, 1.21.1, 1.21.4, 1.21.11; 1.21.2+ with and without tick end; the
  releases that skip idle ticks do so, 27,784 ticks without a flying packet): ninja, speed, telly and tower bridging,
  3 seeds each, 0 failures of Scaffold, Tower and FastPlace. A scaffold module (silent rotations) is confirmed on every
  release (ScaffoldD and I). A 1.14.4 ninja bridge judged as a 1.8.9 client fails ScaffoldB about 130 times a run
  (the 1.27 crouching eye): the version branch is needed.
- Packet fuzzer (#298), 140 vanilla seeds over 13 version configurations with Scaffold, Tower and FastPlace counted:
  0 flags of the three (before the branches: ScaffoldB on 1.14+ and ScaffoldC flagged vanilla seeds).
- Unit tests: a 1.9 client's held button standing still (no flying packet between two clicks) and two targets in a
  span that may hold three ticks pass FastPlace (both failed FastPlaceB/C before); two targets in a proven tick and a
  click every tick still fail.

## Interact, FastBreak, AutoTool and Nuker (from 2026-12-22, #303)

Facts (decompiled 1.14.4, 1.15.2, 1.16.1, 1.21.4 `MultiPlayerGameMode`, `Minecraft.startAttack/continueAttack`, the tool
items and block properties; ViaVersion source):

- Digging uses the same pick as a block click (above): one per tick, before the movement packet. `startAttack` sends
  START, then swings; `continueAttack` damages the block and swings again in the same tick (1.8.9: swing, START,
  damage, swing). A held button moving to another block sends ABORT for the old one and START (one swing, no damage in
  that tick). Every tick spent digging swings once, the 5-tick `destroyDelay` after a break included, after the tick's
  FINISH. From 1.14 `destroyBlockPos` keeps its y after a break (1.8-1.13 set it to -1).
- The slot: from 1.14 `startDestroyBlock` does not sync it; a number key in the click's tick sends its `C09` after
  START. A switch while the button holds sends `C09`, ABORT, START, as on 1.8.9.
- Damage per tick is 1.8.9's (`speed / hardness / 30`, 100 without the right tool, Efficiency, Haste, Mining Fatigue,
  a fifth off the ground; water is not known to the server). The 1.8 blocks keep their hardness except pistons (0.5 up
  to 1.15, 1.5 from 1.16) and infested blocks (0.75 in 1.8, 0 in 1.13-1.16, broken at START without FINISH; half the
  host's from 1.17: 0.75 stone, 1.0 cobblestone). Tools that break faster than in 1.8:

  | Tool | Blocks | From |
  |---|---|---|
  | pickaxe | stone button, infested blocks | 1.9 (in 1.14.4's `DIGGABLES`, 1.21.4's `mineable/pickaxe`) |
  | pickaxe | pistons | 1.16 (1.16.1 `DIGGABLES`, not 1.15.2) |
  | axe | wooden button | 1.9 (1.14.4 `DIGGABLES`) |
  | hoe | leaves, sponge, hay bale | 1.16 (1.16.1 `HoeItem.DIGGABLES`, not 1.15.2) |
  | shears | vines (2.0) | 1.16.2 (1.21.4 `ShearsItem`, not 1.16.1) |

  Swords keep 1.8's rules (cobweb 15, plants, leaves, gourds 1.5). A rule seen only in a later decompiled release is
  taken from the release after the earlier one that lacks it (lenient for the releases in between).
- Entities take a block click or dig only when the pick ray enters their box first, with the release's border (0 from
  1.9); a 1.14+ viewer gives a sneaking player the 1.5-high crouching box.

Checks (version branches; only flags, also with ViaVersion on the proxy, `LateVersion`):

- **InteractA-D**: `version.BlockPick` as Scaffold (eye heights, look formula, pick rotation, move threshold, every eye
  and rotation tried). InteractB with the release's pick border and, for a 1.14+ viewer, a cover only where the
  crouching box holds too (`TrackedPlayer.minHeight`), only where the span up to the interaction is certainly one tick
  (the others' interpolation may have run on through skipped ticks before it). InteractD's exact-return rule is
  unchanged: a tick without a flying packet holds the look.
- **FastBreakA**: the faster of 1.8's and the release's tool and hardness (`BreakSpeed.modernStrength/modernHardness`).
  A break takes the skipped ticks it needs (the break delay first) and leaves the rest for the next ones, and has no
  more damage ticks plus delay ticks than swings since START (the START's tick counts two in either order).
- **AutoToolB** (#265): a switch counts as the hit's own only in a span of one tick (`TickSpans.likelyGap`).
- **AutoToolA**: the 1.14+ `C09` after START counts as the start's switch; a switch that may belong to a skipped tick
  takes that tick, and is the START's own when none is left.
- **NukerA** takes a skipped tick for each further block dug in one span and fails when none is left; **NukerB** takes fire as pickable from 1.16; **NukerC**
  is unchanged (every release sends ABORT and FINISH only for its `destroyBlockPos`).

Measured:

- `SkippedTickAttackTest`, `ModernScaffoldAttackTest`: fast breaks, a nuker, two targets in a tick, placing every tick
  and every second tick, fast towers and scaffolds of a client that sends every flying packet, leaves one of 18 out,
  leaves one out that the proxy fills, holds every second one back, or sends none: every one is caught where the time
  can tell; vanilla digging in each of the five ways fails nothing.
- Unit tests (`ModernFastBreakTest`, `ModernInteractTest`): a skipping 1.9+ client digging at vanilla speed passes
  FastBreakA, one a tick early fails, a fast break across skipped ticks fails, swing spam with a flying packet every
  tick fails; hoe on hay passes from 1.16 and fails before, pickaxe on a piston passes on 1.16 and fails on 1.15. The
  1.14+ crouching eye passes InteractD where 1.8's and 1.13's sneaking eye fail; a dig aimed with the previous tick's
  rotation passes up to 1.10 and fails from 1.11; a line through another player's 0.1 border fails InteractB on 1.8
  and passes from 1.9; random vanilla digs on 8 releases pass.
- Packet fuzzer (#298), 140 vanilla seeds over 13 version configurations with Interact, FastBreak, AutoTool and Nuker
  counted (and Scaffold, Tower, FastPlace): 0 flags. Before the branches the same seeds flagged FastBreakA on 75,
  InteractD on 70, InteractC on 38 and InteractB on 16; on the way, a held button's START tick (no damage) counted
  against the swing budget (FastBreakA at 93-99 % of the damage) and InteractB judged a dig after skipped ticks against
  the others' positions of the last flying packet (1 seed).

## Other entities (from 2026-12-22)

Where a client shows another player or mob (the basis of Reach, Hitbox, Misplace and BacktrackE) is the server's
position updates run through that release's interpolation. `TrackedPlayer` models it per release
(`UpdateRules`, one method per fact in `Protocols`; set from `PlayerContext.clientVersion`). Moves (`S15`/`S17`) are
the same everywhere: the target is the server position (1/32 on a 1.8 server; 1.9+ keep 1/4096, but ViaVersion only
multiplies 1.8's deltas, so the same positions), reached in 3 steps. The rest differs:

| Fact | Releases | Behaviour | Where (decompiled) |
|---|---|---|---|
| Teleport height | 1.7 / 1.8+ | `y / 32 + 1/64` / `y / 32` | 1.7.10 `handleEntityTeleport`: `setPositionAndRotation2(x, y + 0.015625, z, ..., 3)`; ViaRewind passes player positions unchanged |
| Near teleport (within 1/32, y 1/64, of the shown position) | 1.8-1.16.1 / 1.7, 1.16.2+ | stays where it is / moves to the target like any teleport | 1.8.9 `handleEntityTeleport` (current position, 3 steps); 1.9.4-1.14.4 0 steps; 1.15.2, 1.16.1 current position, 3 steps; gone in 1.16.2 (`ClientPacketListener.handleTeleportEntity` always `lerpTo(target, 3)`) |
| Rotation-only `S16` | ≤1.14.4 | 3 new steps towards the server position | `handleEntityMovement` (any `S14`) |
| | 1.15-1.20.1, 1.21.5-1.21.8 | the entity stops where it is shown | 1.15+ `lerpTo(getX(), getY(), getZ(), ..., 3)`; 1.21.5 `moveOrInterpolateTo(position(), ...)` |
| | 1.20.2-1.21.4, 1.21.9+ | 3 new steps towards the running target; stays at rest | 1.20.2 `lerpTo(lerpTargetX(), ...)`; 1.21.9 `InterpolationHandler` keeps the target position |
| Step rounding | ≤1.20.1 / 1.20.2+ | `p + (t - p) / n` / `p + (1 / n) * (t - p)` (differs in the last bit for n = 3) | 1.20.2 `Mth.lerp(1.0 / lerpSteps, x, target)` |
| Restated target | 1.21.9+ | an update with the running target and rotation changes nothing (a move without delta, a teleport with the same rotation; the rotation is not known, so both are kept) | 1.21.9 `InterpolationHandler.interpolateTo`: no restart while interpolating to the same position and rotation |
| Far teleport | 1.21.2+ | put there at once (no steps) beyond 64 blocks; the model judges on the hull until resynced | ViaVersion maps `S18` to `ENTITY_POSITION_SYNC` (`EntityPacketRewriter1_21_2`); `handleEntityPositionSync`: `distanceToSqr > 4096` snaps |
| ViaVersion's rotation after a teleport | 1.9-1.14.4, ViaVersion 5.13.0+ | a rotation-only packet follows each teleport of a living entity (not seen by the server; both kept) | ViaVersion #5149 |
| Stepped interpolation | 26.4+ | a move or position sync is one step of 3 ticks that starts at once (ViaVersion, `startImmediately`: the server is older than 26.3): fractions `1F / 3F`, a half, then exactly the target | `SteppedInterpolationHandler.advance`, `advanceToNextStep`; ViaVersion `EntityPacketRewriter26_3`/`26_4` |
| | 26.4+ | a rotation-only packet adds a step at the target weighted with the type's update interval (players 2, mobs 3) and sets 3 ticks again: the entity gets there sooner (players 5/9, 7/9 or 2/3 of the way, then the target; mobs 2/3 or 5/6) | `AbstractInterpolationHandler.interpolateTo` with the running target, `startInterpolating` |
| Queued steps | 26.3 | an update does not restart anything: a move or position sync adds a step of 3 ticks (ViaVersion), a rotation-only packet one of the type's update interval n (players 2, mobs 3) at the last end; each step is walked in a line from the one before it. A running interpolation ignores an update with the last step's end and rotation (the rotation is not known: both kept). Per tick `speed += 1F / n * (max(work / n, 1F) - speed)`, then `min(speed, work)` ticks of steps are walked (`work`: the ticks left) | `SteppedInterpolationHandler.getNewPositionAndRotation`, `advance`, `setStartingPoint`; `AbstractInterpolationHandler.interpolateTo` |
| Stated steps | 26.3+ servers, 26.3+ clients | a move and a position sync carry their way as up to several steps with the ticks each took (none: one step of the type's update interval), queued one after the other; a packet of several whose last end is the running one is one step of the interval; nothing starts at once | `VecDelta.Stepped`, `PositionPath.Stepped`; `SteppedInterpolationTracker`; `AbstractInterpolationHandler.interpolateTo` |
| Weighted queue | 26.4 on a 26.3+ server | the steps' ticks are weights: every update makes 3 ticks left, each tick walks `total / left` of the weights still queued (floats, so a last bit may stay queued until the next tick or update) | `SteppedInterpolationHandler.advance` |
| Mob boxes | 1.7 / 1.8 / 1.9+ / 26.1+ | 1.7.10: zombie and villager 1.8 high, skeleton (wither) 0.72 by 2.34, silverfish 0.3 by 0.7, snow golem 0.4 wide, cow 1.3; rabbit shown as a chicken, endermite as a squid (not tracked). 1.9+: creeper 1.7, skeleton (wither) 0.7 by 2.4, cow and mooshroom 1.4, wolf 0.85, villager 1.95, iron golem 2.7, horse 1.3964844 wide, rabbit 0.4 by 0.5 (26.1+: 0.49 by 0.6) | 1.7.10, 1.9.4, 1.12.2 `setSize`; 1.14.4-26.4 `EntityType` `sized`; ViaRewind `EntityPacketRewriter1_8` |

`S16` is its own event since 2026-12-22 (`ConnectionEvents.serverEntityRotation`, trace record 75); older traces carry
it as a move of 0, which replays as before (1.8.9's rule, the same for both). `AttackGeometrySimulationTest
.everyReleaseSeesTheTargetWhereTheModelDoes` runs simulated clients of 20 releases with each release's own rules
written down from the decompiled code (`VanillaCombatSimulation.clientMove/clientTeleport/clientRotation`), frequent
teleports and rotation-only packets and six network profiles: 0 legitimate hits out of reach or off the box in about
290,000. The same runs judged with the 1.8.9 rules for every release: about 100 legitimate hits per 14,000 off the box
on 1.15-1.20.1 and 1.21.5-1.21.8 (the stopped entity), and single ones just beyond 3.0 on 1.21.2+.

The same simulation for 26.4 and 26.4.1 (players and mobs): 0 legitimate failures; judged with the 1.21.9+ rules
instead, 46 and 43 legitimate hits beyond reach (up to 3.15).

26.3 (`StepRows`): what an entity shows next depends on its whole queue and on three floats (ticks into the step, ticks
left, speed), so every branch holds a queue. Nothing restarts, so branches that differ only in the tick an update came
in never meet exactly, they come closer: such branches merge into one with a timing slack, whose shown ball covers the
path the slack stands for (1/256 tick, about 1 mm for a sprinting target, unless more than 16 branches are left). The
norm the slack is measured in never grows with a tick (`StepRowsTest`). Judged with the 1.21.9+ rules, 163 of 21,534
legitimate hits were beyond reach (up to 3.44) and 29 off the box, also without any ping; with the queue 0 and 0. A
reach of 3.3 is measured as often as on 1.8.9 (87 % of the hits beyond 3.0 over six network profiles).

On a server that states the steps (26.3+, modern engine only) both 26.3 and 26.4 queue them. 26.3 stays `StepRows`,
with the server's ticks instead of ViaVersion's three. 26.4 is `WeightRows`: a row is its rearmost client's point and the
weights before it, how much less may be left to its first one, and the least and the most ticks left; without any doubt
about the timing it is that client's own floats. Both share the rules around the queue (`QueueRows`: what restates an
end, what a packet of several steps does, merging). `StatedStepsTest` holds them against the client's code
(`ClientEntityView`) with random paths, `PacketFuzzTest.trackedViewHoldsWhatAModernClientShows` in 3,000 connections.

`everyReleaseShowsTheTargetInsideABranch` checks the view after every client tick, not only at hits: on 10 releases
(1.7.10 to 26.4, 26.3 among them) the place the client shows is inside a branch to 2E-9 in about 21,500 ticks each.

## Lag families (from 2026-12-22)

Backtrack (but E, which Reach/Hitbox judge with the hits), FakeLag, Blink, TickBase, PingSpoof, KnockbackDelay and
LagScore judge 1.9+ clients as version branches, only flags (`Punisher.viaFlagOnly`). ViaVersion on this server:
`CheckRegistry.attach` registers them as for 1.8; on the proxy: the set attached as for 1.8 follows the release by
itself and its reports count once the version is named (`LateVersion`).

Facts (decompiled clients 1.12.2, 1.16.5, 1.17.1, 1.19, 1.19.2, 1.19.3, 1.19.4, 1.20.4, 1.21.4):

- Transactions (1.9-1.16 `handleConfirmTransaction`) and 1.17+ pings (`handlePing`; ViaVersion turns our `S32` into a
  ping and the pong into a `C0F`) are answered on the main thread at the start of a frame, before its ticks
  (`runTick`: `runAllTasks`, then up to 10 ticks, then the mouse): as 1.8.9 does, so the answers' timing means the same.
- Keep-alives are answered at once on the network thread up to 1.19.3. 1.19.4+ (`handleKeepAlive`: `sendWhen(...,
  () -> !RenderSystem.isFrozenAtPollEvents(), 1 min)`) hold the answer while the game has been inside `glfwPollEvents`
  for over 200 ms (a window dragged or resized) and send it in the first tick after (`ClientPacketListener.tick` from
  `MultiPlayerGameMode.tick`): after that frame's transaction answers and before the tick's flying packet
  (`Protocols.defersKeepAliveWhileFrozen`).
- Idle ticks send nothing (above); ViaVersion's idle packet (proxy, or `nms-player-ticking: false`) is a status-only
  `C03` on its own 50 ms clock.

Rules:

- ViaVersion's idle packet is no tick: every lag check skips it, and the silence probes (BlinkB) keep running through it
  (`InboundBridge`: `Session.markFlying` only for the client's own packets).
- FakeLagA: a stall of a client that skips idle ticks counts only when its burst holds at least two ticks (an idle span
  ends with one packet). BacktrackA counts fight and calm time only over spans without a gap above 110 ms.
- BacktrackA-C ask whether the client itself froze before they call a late answer held. For a client that skips idle
  ticks an answer shows that it runs as well as a tick does (#376). Two answers within 50 ms may be one frame's, split
  by the line, and prove no frame between them. BacktrackA's proof of short frames takes only a tick less than one after
  the answer.
- BacktrackG leaves out answers that a client freeze held back. For a client that skips idle ticks an answer shows that
  it runs as well as a tick does: it stands still in a fight without a tick for up to a second, but answers in every
  frame, and a frozen one answers nothing. How long its frames are is read from its ticks' arrival (a gap of two ticks
  counts only when the next one follows at once, otherwise a tick was left out), and from its answers' when it is too
  still to send enough of them.
- BacktrackE counts the holds of a client that skips idle ticks from the age of its oldest unanswered transaction at
  each of its flying packets and attacks, and, while calm, at each answer (#469).
- BacktrackF's second rule reads from the ticks a client does send (its attacks are ticks too) whether its frames are
  long enough to run an idle tick each: then an answer that comes a frame late is no hold (#469).
- Mobs are tracked with the release's boxes ("Other entities"): hits on them are judged by Reach and Hitbox, and a
  fight with a mob is a fight for every check above, as on 1.8.9.
- PingSpoofA for 1.19.4+: a keep-alive answered after a later transaction counts only when a flying packet came between
  the first transaction answer that overtook it and its own answer; without one it may be a frozen window's deferral.
- PingSpoofG: an overtake that closed without the skipped-frame proof counts for a client that skips idle ticks only
  when a tick came within 100 ms of it (the client was ticking, not standing still).
- KnockbackDelay A-C and E judge as for 1.8.9; a hold while the client stands still has no smooth ticks and counts for E
  on its knockbacks and its other answer pairs alike. D: a window counts (reference or knockback) only when each tick
  after the first one after the answer came one tick after the previous by its move alone (`TickGaps.exactFall`: the
  next motion y of free flight to 1E-9, which a skipped tick or anything but free flight breaks; `TickGaps.adjacent`),
  and its lateness is measured from that first tick. A late arrival cannot prove the tick count, and a proof from it
  would keep late reference windows out but not late knockbacks.

Measured:

- `ViaLagSimulationTest`: `NetworkSimulation` as each release (idle spans skipped, ViaVersion's idle packet,
  1.21.2+'s tick end, attack-then-swing, 1.19.4+'s keep-alive deferral in freezes) for 1.12.2, 1.16.5, 1.20.1 and
  1.21.1 with and without the idle packet, 1.21.4 with the tick end and with the idle packet; every client walks, the
  1.8.9 reference too. Legit (the 1.8.9 matrix's connections, plus aimed fights at 80-300 ms with jitter and loss):
  0 confirmations outside the scenarios the 1.8.9 matrix calls indistinguishable. Cheats (the 1.8.9 matrix's plus
  smart Backtrack, random FakeLag, PingSpoof, Timer Pulse, TickBase charge/past/future and selective Backtrack in aimed
  fights): every one the 1.8.9 matrix catches is confirmed on every release in as many of 4 seeds, within one; smart
  Backtrack on an 80 ms line, the only one a seed behind, is 51/60 against 1.8.9's 49/60 over 60 seeds.
- `ViaBacktrackTest`: 1.8.9, 1.12.2, 1.21.1 and 1.21.11 in five-minute runs with seven fights, clicking and moving, or
  at the pace of a sword's cooldown and still with the mouse still for 90 % of the fight. Ten Backtracks (constant
  30-400 ms, on a zombie, smart, selective, flushed before the hit, pulsed, with the answers let through) are each
  confirmed on every release, seed and style; seven legit lines (20-150 ms, jitter, loss, 13-20 fps) confirm nothing.
- `KnockbackDelayChecksTest`: 1.12.2 and 1.20.1 with and without the idle packet: idle spans, a bad connection and
  frame hitches 0 failures in 10 x 5 minutes; holds of 100-600 ms confirmed by A while walking and by E while standing
  still; D 0 failures in 10 x 20 minutes of duels (lowest chance 10^-3.8), a timer slowed after the knockback
  (0.73x for 5 ticks, 0.8x and 0.9x for 2) confirmed in at least 2 of 3 seeds.

## KnockbackDisplace (from 2026-12-22)

The server knocks back with the yaw of the last flying packet before the attack. 1.9-1.10 aim with it too (the head
yaw): A-C as for 1.8.9. 1.11+ aim with the yaw sent after the attack, so a hand's look-away-and-back hit sends a
displacing client's yaws: A and B do not judge 1.11+, C judges the added angle (turns that are no whole mouse steps)
where the attack's tick is proven one tick. C up to 1.12.2 (1.8.9's mouse); holds counted in ticks; only flags
(`docs/checks/knockback-displace.md`).

## Reach, Hitbox, Misplace (from 2026-12-22)

ReachC/D, HitboxC/D and MisplaceA/B join ReachA/B and HitboxA/B for every 1.9+ client (`CombatChecks`; with
ViaVersion on the proxy through `LateViaCombat`). Facts from the decompiled clients:

- The hit point of `INTERACT_AT` is the pick's hit vector minus the target's position, as on 1.8.9
  (`interactWithEntity` 1.9-1.12.2, `MultiPlayerGameMode.interactAt` 1.14+: `getLocation().subtract(entity.x, ...)`),
  on the box grown by the pick border (0 from 1.9). ViaVersion drops the off hand's and passes the floats unchanged.
- From an eye inside the box: up to 1.12.2 `AxisAlignedBB.calculateIntercept` tries all six faces and returns the exit
  face; from 1.13 the box's clip tries only the faces the ray enters through (1.13.2 already, before the 1.14
  `AABB.clip`), finds nothing, and the pick keeps the eye (`raytraceresult == null ? eye : hitVec`; 1.14+
  `ProjectileUtil.getEntityHitResult`: `clip(...).orElse(from)`): `Protocols.hitPointAtEyeInside`.
- HitboxC's fixed interpretation: up to 1.10 the yaw source (head yaw or current) and the trig implementation, from
  1.11 the trig implementation alone.

Rules: a client that skips idle ticks has the exact eye and look of 1.8 in a span proven one tick ("The eye of a 1.9+
client" above), and every eye and look a skipped tick allows otherwise; a right click is judged at arrival after the entities took the ticks it may have
skipped. Measured in `docs/checks/reach-hitbox.md` ("1.9+ hit points and edges").

## Wall (from 2026-12-22)

WallA to WallE judge every 1.9+ client with its release's outlines, joins, eye, pick border and boxes of sneaking
players, only flags. Facts, the comparison with Mojang's code and the measurements: `docs/checks/wall.md`, "1.9+ clients".

- Outlines changed in 1.9 (a lone pane is a post, gates beside walls are lower, stairs have corners in the state,
  lily pad, cobblestone wall 14/16), 1.13 (voxel shapes: crosses instead of hulls, anvil, cactus, vines) and 1.14
  (beds on legs). Flowers are offset by position from 1.9.
- 1.9-1.12.2 clients join fences, panes, walls, stairs and doors themselves (`getActualState`); 1.13+ clients hold the
  state they were sent, which ViaVersion joins on the server (`serverside-blockconnections`).
- Another player's box is 1.65 high while it sneaks for 1.9-1.13.2 clients, 1.5 for 1.14+; ViaVersion passes the flag.
- The swimming pose (eye 0.4) needs water at the position the previous tick started with, or no room to stand
  (`Entity.updateSwimming`, `Player.updatePlayerPose`): `SwimPose` asks the blocks, for the walls (`LowPose`) as for the reach. Up to
  1.12.2 the walls take the sneaking eye there, and the water counts only for a client that may sprint (from 2026-12-23).

## BadPackets and PacketOrder (from 2026-12-22)

Facts (decompiled 1.9, 1.12.2, 1.13.2, 1.14.4, 1.16.5, 1.17.1, 1.19.2, 1.19.3, 1.21.3, 1.21.4 and 1.21.11 clients,
ViaVersion 5.13's rewriters; `Protocols` names each one):

- Transactions: 1.9-1.16.5 `handleContainerAck` is 1.8.9's rule (answers only an unaccepted `S32`, for window 0 or the
  open one). From 1.17 ViaVersion turns an unaccepted `S32` into a ping (id `1 << 30 | window << 16 | action`), turns
  the pong back into `C0F(window, action, true)` and drops an accepted `S32`; the ping is handled at the start of a
  frame like 1.8.9's `S32`. So BadPacketsQ's canaries go to 1.7-1.16.5 clients only (`readsAcceptedTransactions`).
- Window clicks: up to 1.12.2 `runTick` handles the open screen's input (`currentScreen.handleInput()`), so a `C0E`
  belongs to a tick; from 1.13 it comes from GLFW callbacks after the frame's ticks (`windowClicksInTick`: no
  BadPacketsK action). 1.9-1.16.5 count clicks with `++changeUid` like 1.8.9; from 1.17 the click carries a state id
  and ViaVersion writes 0 (`clickCarriesCounter`: no BadPacketsS). 1.20.5-1.21.4 with ViaVersion's
  `ignore-1_20_5-1_21_4-click-items` (on by default): right after each click ViaVersion writes its own
  `C0F(window, 0, true)` (`translatorAnswersClicks`; not judged by Q).
- Trades: for each `SELECT_TRADE` of a 1.14-1.16.5 client ViaVersion writes a resync click of its own
  (`ItemPacketRewriter1_14`: slot -999, button 2, mode 5, random number; `translatorClicksForTrades`). A click of that
  shape in a server window is not judged by S, and the next click teaches the window's counter again.
- Teleport answers: the yaw is `yaw % 360` up to 1.19.2 and as sent from 1.19.3; the pitch is `pitch % 360` on 1.8.9,
  `clamp(pitch, -90, 90) % 360` on 1.9-1.19.2 (`absMoveTo`), as sent on 1.19.3-1.21.1 (`setXRot`), and
  `clamp(pitch % 360, -90, 90)` from 1.21.2 (`teleportYaw`/`teleportPitch`, BadPacketsJ). A riding 1.21.2+ client does
  not apply a teleport and answers at its seat; ViaVersion 5.13.1+ confirms the target with a `C04` (onGround false)
  and drops that answer (`ridingTeleportConfirmedByTranslator`, BadPacketsM).
- Use items: 1.17-1.20.6 send a position-and-look before every use (`useItem`), 1.21+ ViaVersion writes one at its
  stored position (`UseRotations`); neither moves `xLast`, `positionReminder` or `yRotLast`. ViaVersion cancels a
  sword's main-hand use while it fakes shield blocking (1.9-1.21.3); with no off hand yet that packet stays a flying
  packet, and the tick's own flying packet repeats its rotation (`PlayerContext.tickMaybeUse`).
- Swings: ViaVersion's `cancel-swing-in-inventory` (1.16+, on by default) drops a `C0A` while a window the server opened
  is open in its view, from the `S2D` it passed on until a close either way, so also before the client processed the
  `S2D` (`swingDroppedInWindow`, `Clicks.swingMayBeDroppedInTick`).
- Ticks: a 1.9-1.21.1 client (and 1.21.2+ without the tick end) sends nothing in an idle tick, so a span between two
  flying packets may hold several ticks, each with its own sprint/sneak update, `updateController`, pick and
  `positionReminder` step (`TickSpans`, the KillAura rule).
- Sword blocking does not exist from 1.9 (ViaVersion's shield), and from 1.14 an item use does not stop sprinting
  (`itemUseStopsSprint`).

Checks (version branches, only flags, also with ViaVersion on the proxy through `LateVersion`):

- Unchanged on 1.9+: A, B, C, E, H, I, N, O, P, R, T, U, V.
- **E**: ticks only the tick end may have sent are not counted (`tickEndAlone`).
- **D**: a rotation repeating one from a use-shaped packet (`tickMaybeUse`) is not judged.
- **F**, **K**: judged on spans proven one tick (`TickSpans`); K counts no 1.13+ window click.
- **G**: not judged (no sword blocking).
- **J**: the release's rotation (above). **M**: the riding 1.21.2+ confirmation counts as the answer; without it such a
  teleport is not counted as ignored.
- **L**: the release's threshold (0.03, 2.0E-4 from 1.18.2), the reference only over spans proven one tick; a
  use-shaped packet is neither judged nor the reference, at most every other tick-ending packet.
- **Q**: canaries for 1.7-1.16.5; ViaVersion's click answer is not judged. **S**: not judged from 1.17.
- **PacketOrderA**, **C**: judged on spans proven one tick; an end crystal hit first is no target of A
  (`HitCrystals`). **B**: not judged in a tick ViaVersion may have dropped the swing in. KillAuraA follows the same swing
  rule. **D**: only an attack in the tick the client closed a window; from 1.13, where input comes between the ticks,
  only when that tick holds a window click too (`docs/checks/packetorder.md`).

Measured: `BadPacketsVersionTest`, `PacketOrderVersionTest` (each branch passes vanilla and still fails the cheat in a
one-tick span); packet fuzzer, 300 version seeds (1.9-1.21.11, with #298's 1.9+ client): 0 flags of BadPackets and
PacketOrder (before: BadPacketsL 272 seeds, K 203, F 14, PacketOrderC 54); 300 vanilla 1.8.9 seeds unchanged.

## Inventory checks (from 2026-12-22)

InventoryWalkA/B, ChestStealerA-C, RefillA/B, AutoPotB, C and FastBowB judge every 1.9+ client as
version branches, only flags (`Punisher.viaFlagOnly`). Facts per release:

- The own inventory: up to 1.11.2 the inventory key sends `C16 OPEN_INVENTORY_ACHIEVEMENT` right before it shows the
  screen (`Minecraft.processKeyBinds`, read from the 1.11.2 jar). 1.12 made the achievement an advancement and dropped
  the action: 1.12.2's `CPacketClientStatus.State` has `PERFORM_RESPAWN` and `REQUEST_STATS` only. So RefillA judges
  1.9-1.11.2 like 1.8.9 and not 1.12+ (`Protocols.announcesInventory`); InventoryWalk proves the own inventory of a
  1.12+ client open by its first click, as it does for a server window.
- Screens release the keys and the mouse as in 1.8.9: `setScreen` calls `KeyMapping.releaseAll`, `KeyboardHandler`
  presses a `KeyMapping` only without a screen (1.16.5-1.21.11), and `MouseHandler.turnPlayer` turns only while the
  mouse is grabbed.
- Coasting keeps at most 0.91 of the speed (air) in every version, except while swimming: a 1.13+ client that swims
  along the ground keeps its sprint without forward input (`LocalPlayer.aiStep`, 1.21.11 `shouldStopSwimSprinting`),
  sprinting in water has friction 0.9, and a current adds up to 0.014 a tick. InventoryWalkA's walking tick for 1.13+
  must therefore also be faster than `0.9 * previous + 0.015`; walking (0.2159) and sprinting still are. Dolphin's
  Grace (0.96) does not exist on a 1.8 server.
- 1.13+ window clicks come from GLFW callbacks between ticks: a click belongs to the span between two flying packets,
  as a 1.8.9 click belongs to its tick. A 1.13+ client also closes and reopens a screen between ticks, so
  InventoryWalkB does not judge a tick with a client close (`C0D`; for every version).
- `handleKeybinds` keeps 1.8.9's order (hotbar keys and drop before the attack and use loops; the slot is sent before
  the use). A 1.13+ scroll is sent by the next tick's `MultiPlayerGameMode.tick`. A 1.13-1.21.3 pick-block goes to
  ViaVersion's `MC|PickItem` payload, and ViaVersion picks a 1.21.4+ one on the server (`BukkitPickItemProvider`):
  neither is a client slot change for PacketOrderC.
- A 1.17+ use has a rotation of its own (`Protocols.useSendsPosition`, `useCarriesRotation`): the camera's, which the
  same tick's `sendPosition` sends too when it changed. AutoPotB judges the two against each other, exactly
  (`docs/checks/autopot.md`). When the turn's own position-and-look packet comes at an unchanged position right before
  an equal use rotation, both are taken for the use's; the player's rotation then follows it at the next flying packet.
- ViaVersion turns a click on the 1.9+ off-hand slot (window 0, slot 45) into a drop click on slot -999, and with
  `quick-move-action-fix` (off by default) handles a 1.12+ shift-click on the main thread itself, so the checks never
  see it.

A client that skips idle ticks (`skipsTicks`, 1.9-1.21.1) sends no flying packet while it stands still at a chest:

- ChestStealerA judges the first click by the `S2D`'s send time alone (the bound for a click before the answer), never
  by counted ticks.
- ChestStealerB and the rotation rules (AutoPotB, FastBowB: the jump's span and the use's or release's span),
  and InventoryWalkA (this span and the previous) judge only spans proven one tick (`TickSpans`).
- ChestStealerC and AutoPotC count each span as the most ticks it may hold (`skippedBeforeTick`), so the rate window
  never covers more than a second and a heal is never counted closer to the drop than it was.
- RefillB counts the most ticks since the `C16` (1.12+: since the last attack, use, dig or turn, `ModernRefillChecks`)
  and judges only a first click that is surely fast or surely slow.

Measured: `RefillVersionTest`, `ChestStealerVersionTest`, `AutoPotVersionTest`, `InventoryVersionTest`,
`FastBowVersionTest` (each branch passes the vanilla span and still fails the cheat in a one-tick span); packet fuzzer,
300 version seeds (1.9-1.21.11, with #298's 1.9+ client): 0 flags of these families (before: RefillA 124 seeds,
AutoPotA 1); 300 vanilla 1.8.9 seeds unchanged.

## AutoFish and HorseJump (from 2026-12-22)

Read from `DeathScreen`, `LocalPlayer.aiStep`/`tick`, `ClientPacketListener`, `FishingHook` and `SoundEngine` of 1.12.2,
1.13.2, 1.14.4, 1.16.5, 1.18.2, 1.20.4, 1.21.4 and 1.21.11, and ViaVersion 5.13:

| Fact | 1.8.9 | 1.9+ |
|---|---|---|
| Horse jump charge and power | counter, `(int) (power * 100)` | the same |
| Keys while riding | `C05`, `C0C` every tick | the same up to 1.21.1; from 1.21.2 sent on a change, and ViaVersion repeats the last ones after each rotation, from "no key" at the mount |
| Rod, hook, bite | splash, hook motion, use before the move | the same |
| Sound at volume 0 | skipped | not played, but its subtitle is shown (1.12.2, 1.14.4, 1.21.11) |

- **AutoFishA/B** measures time instead of flying packets. What a client did in answer to a packet took
  at most the time from writing the packet to the answer's arrival, less the fastest recent round trip. A late packet
  makes that bound longer, never shorter, so lag cannot fail a legit player.
- **AutoFishB**'s bait goes without the silent splash, which subtitles would show; the hook's motion is the same.
- **HorseJumpA** from 1.21.2 knows the keys from the first `C0C` of a ride with one down, and forgets them when the jump
  key goes up without a jump (the passengers were sent again).
- **Measured** (`ViaAutoFishTest`, `ViaHorseJumpTest`; frames, stalls, jitter, lost packets):
  Fishing by hand (reactions from 150 ms): 0 failures, a module is confirmed on every
  release. 5 million ticks of riding and walking on ten releases: 0 failures; full power from a tap is confirmed.

## Fireballs (from 2026-12-22, #363)

AntiFireballA and B judge every 1.9+ client, only flags. `Fireballs.setVersion` picks the release's flight and packet
rules; read in the decompiled 1.9.4, 1.12.2, 1.13.2, 1.14.4, 1.15.2, 1.16.1, 1.16.5, 1.17.1, 1.18.2, 1.19.4, 1.20.1,
1.20.4, 1.20.6, 1.21.1, 1.21.3, 1.21.4, 1.21.5, 1.21.8, 1.21.10, 1.21.11, 26.1 and 26.4.1 clients:

| Fact | Releases | Value | Where |
|---|---|---|---|
| Flight | ≤1.20.6 | starts still; moves, then `motion = (motion + acceleration) * 0.95F`, the acceleration being the spawn's speed normalised to 0.1 | `EntityFireball.onUpdate`, `AbstractHurtingProjectile.tick` |
| | 1.21-1.21.1 | starts with the spawn's speed; moves, then `motion = (motion + normalize(motion) * 0.1) * 0.95F` | `accelerationPower` replaced the three acceleration fields |
| | 1.21.2+ | the same speed-up, but before the move, and the move ends at the first block or entity in its way | `applyInertia`, then `getHitResultOnMoveVector` |
| No speed in the spawn | ≤1.15.2 / 1.16+ | NaN / it stands still until a packet moves it | `recreateFromPacket`: `d != 0` |
| Speed precision | ≤1.21.8 / 1.21.9+ | `short / 8000` / `LpVec3`, spawn and velocity | as for knockback |
| Rotation-only packet | ≤1.14.4 / 1.15+ | puts it at the server's position / only turns it | "Other entities" (`Protocols.rotationOnly`) |
| Teleport within 1/32 (1/64 high) | ≤1.16.1 / 1.16.2+ | ignored / moves it | `Protocols.nearTeleportStays` |
| Moved into a block | 1.8 / 1.9+ | lifted out of it / stays | `setPositionAndRotation2` |
| Interpolation | all | none | no release gives a projectile an interpolation handler |
| Pickable | all | large fireball yes, small fireball and wither skull no | 1.20.5+ the `redirectable_projectile` tag, which ViaVersion fills with the large fireball |
| Pick border | all | 1.0 | `getCollisionBorderSize`, `getPickRadius` |
| Item pick | 1.21.11+ | the 1 x 1 box + 0.1F, always inside the normal pick's | "The 1.21.11+ item pick" |

A client that skips idle ticks (`skipsTicks`) flies the fireball on in them. Each state is therefore a box from the
fewest to the most ticks it can have run, the ticks counted by the same clock as an entity's (`SkippedTicks`), and a hit
in the span may be before or after the packets of the span. A 1.21.2+ fireball may have stopped at a block or an entity:
until a packet moves it, its box goes back to where it was last certain.

Measured: `docs/checks/antifireball.md`.

## Known gaps

- CriticalsC does not judge 1.9+ (a fall's length is only known in ticks proven adjacent). Small steps from
  1.18.2 on are PredictionA's, by the movement.
- Timer for 1.9-1.21.1 has fewer judgeable ticks than for 1.8.9, since an idle tick sends nothing. TimerB judges such a client only over ticks a free fall or the size of the move proves adjacent.
- KnockbackDelayD for 1.9-1.21.1 judges only windows in free flight (knockbacks, jumps) and only after about 100
  reference windows from the fight's jumps; the first tick after the answer is not judged.
- PingSpoofA for 1.19.4+: a keep-alive that overtook without a flying packet between is not judged (a frozen window's
  deferral looks the same).
- Wall for a client of the proxy's ViaVersion counts only what every joined state has in common (its settings are
  unknown). WallB and WallE keep the swimming eye for every sprinting 1.13+ client.
- KnockbackDisplaceA and B cannot judge 1.11+ (the flick is not the aim there); C can.
- Reach, Hitbox and Misplace on 1.9-1.21.1 in spans that may hold a skipped tick (idle, or heavy jitter without the
  move proof): judged on every view such a tick allows. A 1.13+ hit point from an eye inside the target's box is the eye: not judged.
- A 1.21.2+ far teleport (beyond 64 blocks) snaps without cancelling a running interpolation, which then goes on
  shifted by the jump (`adjustInterpolationTargetFromDeltas`); the hull the model judges on does not hold that shift.
- Aim on 1.13+: no real trace yet; the numbers come from the simulation with each release's decompiled mouse code.
  With fractional cursor deltas (macOS, Wayland)
  the mouse step is not learnt, and the checks that need it (KillAuraD, AimP's frozen pitch,
  KnockbackDisplaceC) judge less.
- BadPacketsF, K, L and PacketOrderA, C need spans proven one tick: a skipped tick shadows the next second of spans
  (`SkippedTicks`), so an idle 1.9-1.21.1 client is judged less than a 1.8.9 one.
- ChestStealerB, AutoPotB, FastBowB and InventoryWalkA need spans proven one tick, and ChestStealerC and AutoPotC
  count the most ticks a span may hold: an idle 1.9-1.21.1 client is judged less by them than a 1.8.9 one (RefillB
  only after an action or turn whose span is proven). ChestStealerA judges it by the send time, as a 1.8.9 click
  before its answer.
- 1.17-1.20.6: an unmoved position-and-look followed by its rotation again is the shape of a use ViaVersion cancelled;
  BadPacketsL and D excuse it at most every other tick-ending packet.
- KillAuraI and AutoClickerB, E, H, I and J need proven ticks. D and G judge with the window's
  tick budget, A/C and KillAuraA's swing rule judge everything.
- KeepSprint for 1.9+ judges only charged hits: with ViaVersion's speed nearly all; without it (or before the own
  `S20` is answered) only hits 5 ticks after the last one.
  Sessions with ViaVersion on the proxy get no KeepSprint (the speed there is not known).
- WTapD, WTapE and HitSelectA need proven ticks: an idle 1.9-1.21.1 client is judged less than a 1.8.9 one. No legit 1.9+
  trace has confirmed WTapA-E, HitSelectA, B, BlockHitA and ShiftA yet; their numbers come from simulated clients and
  1.8 traces replayed as 1.9+.
- Entity pushing: ViaVersion's `prevent-collision` (default on) turns the 1.9+ collision rule off for players; with
  it off, the 1.9+ push rules are not modelled separately from 1.8's.
- The lower eyes (0.4 swimming or lying, 1.27 or 1.54 crouched without shift) are allowed only where a 1.13+ client that
  may sprint can have swum (water within a block of its box) or a block is in the way of a standing one ("The eye of a 1.9+
  client"). There a dry sprinter still gets the swimming one.
- A 1.9-1.21.1 client standing still and spamming swings while it digs has its FastBreakA ticks bounded only by the
  clock since its last flying packet (each span counts the ticks it may hold), not by its swings.
- 1.13-1.13.2: no movement verdict near water, lava or a cobweb.
- Infested blocks on 1.13-1.16 break at START without FINISH: FastBreakA sees no break to judge.
