# 1.8.9 client behaviour reference

Facts the combat model relies on, checked against decompiled 1.8.9 client sources (MCP 9.18 naming). Each entry names the method so it can be re-checked. When code depends on one of these facts, it cites this file. If a fact turns out wrong, fix it here first, then add a regression test.

Sources were read from a public MCP 1.8.9 workspace; no Mojang code is copied into this repository.

## Targeting and attacks

| # | Fact | Where |
|---|------|-------|
| T1 | Entity reach in survival is 3.0: `getMouseOver` traces up to the block reach (4.5) and discards an entity hit whose hit vector is farther than 3.0 from the eye. In creative (`extendedReach`) the limit is 6.0 and the 3.0 cut is not applied. | `EntityRenderer.getMouseOver` |
| T2 | The entity ray test uses the target's bounding box expanded by `getCollisionBorderSize()` = `0.1F`. Distance is from the eye to the box entry point, or 0 if the eye is inside the box. A block hit closer than the entity hides it. | `EntityRenderer.getMouseOver`, `Entity.getCollisionBorderSize` |
| T3 | `Minecraft.runTick` calls `getMouseOver(1.0F)` at the start of every tick, before key handling. Clicks in that tick (`while (keyBindAttack.isPressed()) clickMouse()`) all use that one result, so every attack in a tick targets the same entity. | `Minecraft.runTick` |
| T4 | `clickMouse` swings (`C0A`) before attacking (`C02`). | `Minecraft.clickMouse` |
| T5 | With partial ticks 1.0, the eye is `posX, posY + getEyeHeight(), posZ`: the position at the end of the previous tick, which is the last position the client reported (or within 0.03 of it, see M2). | `Entity.getPositionEyes` |
| T6 | The look vector uses `rotationYawHead` for yaw (`EntityLivingBase.getLook`), and `rotationYawHead` is only set from `rotationYaw` during the tick (`EntityPlayer.updateEntityActionState`). Mouse input changes `rotationYaw`/`rotationPitch` every frame (`Entity.setAngles`). So at tick start, vanilla aims with **the yaw sent at the end of the previous tick and the live pitch**, which is the pitch sent at the end of this tick. This is the well-known 1.8 "mouse delay"; client mods that fix it use the live yaw instead. | `EntityLivingBase.getLook`, `EntityPlayer.updateEntityActionState`, `Entity.setAngles` |
| T7 | Look vector: `getVectorForRotation(pitch, yaw)` in float, with `MathHelper.sin/cos` from a 65536-entry table indexed by `(int)(angle * 10430.378F)`. | `Entity.getVectorForRotation`, `MathHelper` |
| T8 | Eye height is `1.62F`, minus `0.08F` while sneaking (float arithmetic). Player box is `0.6F x 1.8F`, unchanged by sneaking; `setPosition` builds it from `width / 2.0F` in float. | `EntityPlayer.getEyeHeight`, `Entity.setPosition` |
| T9 | `getMouseOver` first traces blocks along the look ray up to `getBlockReachDistance()`: 4.5, or 5.0 in creative. A full cube is hit where the ray enters it. An entity is picked only if the ray enters its box (T2) strictly closer than that block hit, so a wall in front hides it; in creative, blocks beyond 5.0 hide nothing. | `EntityRenderer.getMouseOver`, `PlayerControllerMP.getBlockReachDistance`, `World.rayTraceBlocks` |
| T10 | A right click on an entity sends `C02 INTERACT_AT` (hit point minus the entity's position, as floats) and then `C02 INTERACT` on the same entity, both from the main thread in `rightClickMouse`; the second is skipped only when `interactAt` returns true (armor stands; never for players). Keep-alives are answered from the network thread (`handleKeepAlive` is not queued), so a `C00` is the only packet that can fall between them. A `C08` with the held item follows when neither call returned true. | `Minecraft.rightClickMouse`, `PlayerControllerMP.isPlayerRightClickingOnEntity`, `interactWithEntitySendPacket`, `NetHandlerPlayClient.handleKeepAlive` |
| T11 | The hit point is `calculateIntercept` of the look ray (4.5 or 5 blocks long) with the box expanded by `0.1F`, also when the eye is inside the box, so it is on a face of that box: relative to a player x, z in [-0.4, 0.4], y in [-0.1, 1.9]. A dying or sleeping player is resized to 0.2 x 0.2 and placed again (`onDeath`, `trySleep`). `rightClickMouse` is only called in `runTick` while no item is in use and not in a tick that released one. | `EntityRenderer.getMouseOver`, `AxisAlignedBB.calculateIntercept`, `EntityPlayer.onDeath`, `trySleep`, `Minecraft.runTick` |

## Movement packets

| # | Fact | Where |
|---|------|-------|
| M1 | Every tick on foot ends with exactly one flying packet from `onUpdateWalkingPlayer` (`C03`/`C04`/`C05`/`C06`). Riding sends `C05` + `C0C` instead. On foot the flying packet is sent only while the player is its own camera (`isCurrentViewEntity`): with the camera on another entity (spectating, `S43`) the client still sends its sneak/sprint changes (`C0B`), clicks and transaction answers, but no flying packet. An unloaded own chunk does not stop it (`chunkExists` is always true on the client). A dead player's body ticks 20 times more with their flying packets, then it is removed and none are sent until the `S07`'s new player (`onDeathUpdate`, `World.updateEntities`). | `EntityPlayerSP.onUpdate`, `onUpdateWalkingPlayer`, `isCurrentViewEntity` |
| M2 | Position is included when the squared distance from the last reported position exceeds `9.0E-4`, or every 20 ticks. Rotation is included when yaw or pitch changed at all. | `onUpdateWalkingPlayer` |
| M3 | Sprint/sneak changes (`C0B`) are sent at the start of `onUpdateWalkingPlayer`, before that tick's flying packet. | `onUpdateWalkingPlayer` |
| M4 | A server teleport (`S08`) is answered immediately from the packet handler with a `C06` at exactly the new position and `onGround = false`. That packet does not end a tick. | `NetHandlerPlayClient.handlePlayerPosLook` |
| M5 | Mouse turning: every frame turns yaw and pitch by `(float) (counts * f1) * 0.15` degrees each (stored as float), with `f = sensitivity * 0.6F + 0.2F` and `f1 = f * f * f * 8.0F`. So a tick's rotation is a whole number of steps `0.15 * f1` (0.0096 to 1.2 degrees for sensitivity 0 to 200%) up to float rounding, unless the cinematic camera (or OptiFine zoom) smooths it. Pitch is clamped to +-90. | `EntityRenderer.updateCameraAndRender`, `Entity.setAngles` |
| M6 | `Minecraft.Timer.updateTimer`: a frame more than 1 s (system clock) after the previous one gets no tick time at all (no catch-up), and skips the clock-sync bookkeeping, so the next sync measures `elapsed / (elapsed + freeze)` and moves `timeSyncAdjustment` 20% of the way to it. The client then ticks up to 20% slow, recovering by a fifth per second; in total it loses `1 - ratio` seconds, under 1 s. Seen on a real trace: about 15% slow for 3 s after a 5.5 s freeze. Frames up to 1 s apart catch up at most 10 ticks. | `Minecraft.Timer.updateTimer` |

## Packet processing and other players

| # | Fact | Where |
|---|------|-------|
| P1 | Play packets are queued to the main thread (`checkThreadAndEnqueue`) and run in a batch at the start of each frame in `runGameLoop`, before that frame's ticks. Several ticks can run in one frame without packets in between. | `Minecraft.runGameLoop`, `PacketThreadUtil` |
| P2 | `S32` with `accepted = false` for window 0 (or the open window) is answered at once with a `C0F` carrying the same id. | `NetHandlerPlayClient.handleConfirmTransaction` |
| P3 | Other players (`EntityOtherPlayerMP`): position packets only set a target and 3 increments; each tick's `onLivingUpdate` moves `1/increments` of the remaining distance. | `EntityOtherPlayerMP.setPositionAndRotation2`, `onLivingUpdate` |
| P4 | Relative moves (`S15`/`S17`) and look-only packets (`S16`) all go through `handleEntityMovement`, which adds the delta to `serverPosX/Y/Z` (1/32 block) and restarts interpolation towards `serverPos / 32`. Look-only packets therefore also restart interpolation. | `NetHandlerPlayClient.handleEntityMovement` |
| P5 | `S18` teleports set `serverPos`; if the target is within `1/32` on x and z and `1/64` on y of the current position, the current position is kept as the target. | `NetHandlerPlayClient.handleEntityTeleport` |
| P6 | `S0C` spawns place the player directly at `pos / 32` with no interpolation. | `NetHandlerPlayClient.handleSpawnPlayer` |
| P7 | Other players' motion (`S12`) does not move them on the client: `EntityOtherPlayerMP.onLivingUpdate` never calls `moveEntity`. | `EntityOtherPlayerMP.onLivingUpdate` |
| P8 | `S13` takes the entity out of the world: whoever rides it is dismounted (at the vehicle's x and z, on top of its box, the motion of the last tick kept) and it leaves its own vehicle, as by an `S1B` without one. A 1.8.8 server writes the rider nothing else when its vehicle dies or is removed: `World.updateEntities` only forgets the vehicle, while a dismount through `EntityPlayerMP.mountEntity` writes an `S1B` and an `S08`. | `WorldClient.removeEntityFromWorld`, `World.removeEntity`, `Entity.mountEntity` |

## Own motion (Velocity checks)

| # | Fact | Where |
|---|------|-------|
| V1 | `S12` for the player's own entity sets `motionX/Y/Z = velocity / 8000.0D` (replacing the old motion), from the packet handler at the start of a frame. | `NetHandlerPlayClient.handleEntityVelocity`, `Entity.setVelocity` |
| V2 | `S27` adds the packet's player motion fields to `motionX/Y/Z`. | `NetHandlerPlayClient.handleExplosion` |
| V3 | `onLivingUpdate` zeroes motion components under `0.005D`, handles jumping, scales `moveStrafing`/`moveForward` by 0.98, then `moveEntityWithHeading` calls `moveFlying` and `moveEntity(motion)`; friction (x0.91, x slipperiness on ground) and gravity (`(motionY - 0.08) * 0.98`) are applied after the move. | `EntityLivingBase.onLivingUpdate`, `moveEntityWithHeading` |
| V4 | `moveFlying(strafe, forward, friction)` adds `friction` along the key direction turned by the yaw (`MathHelper.sin/cos(yaw * PI / 180)`), normalised only when the input length is at least 1, so its size is at most `friction`. Friction is `getAIMoveSpeed() * 0.16277136F / (slipperiness * 0.91F)^3` on ground (0.1, x1.3 sprinting, x(1 + 0.2 per speed level); 0.13 sprinting on normal blocks) and `jumpMovementFactor` in air (0.02, 0.026 sprinting). `jump()` sets `motionY = 0.42F` (+0.1F per jump boost level) and, sprinting, subtracts `sin(yaw) * 0.2F` from x and adds `cos(yaw) * 0.2F` to z. | `Entity.moveFlying`, `EntityLivingBase.moveEntityWithHeading`, `EntityLivingBase.jump`, `EntityPlayer.onLivingUpdate` |
| V5 | Attacking in a tick (`clickMouse`, before the player's tick in `runTick`) with knockback (sprinting or a knockback item) multiplies `motionX/Z` by 0.6 and stops sprinting; `EntityOtherPlayerMP.attackEntityFrom` returns true, so this happens on every hit on a player. | `EntityPlayer.attackTargetEntityWithCurrentItem` |
| V6 | On a ladder or vine x/z are clamped to +-0.15 before the move; in a cobweb the move is scaled by 0.25 / 0.05; in water or lava flow is added and `moveFlying` uses 0.02. | `EntityLivingBase.moveEntityWithHeading`, `Entity.moveEntity`, `Entity.handleWaterMovement` |
| V7 | Sneaking on the ground, `moveEntity` shortens x/z so the player does not leave an edge. | `Entity.moveEntity` |
| V8 | Using an item scales the key input by 0.2 and sneaking by 0.3; both only shrink the acceleration. | `EntityPlayerSP.onLivingUpdate`, `MovementInputFromOptions` |
| V9 | The server stops a sprint itself on a damaging sprint hit and sends changed flags of the player's own entity back to it (`S1C`); the client then takes the server's sprint flag. With the sprint key held the client starts sprinting again later in the same tick (after its clicks) and sends no `C0B`, so only a hit in the first tick after the echo is unslowed. | `EntityHuman.attack` (server), `EntityTrackerEntry.sendToTrackingAndSelf`, `EntityPlayerSP.onLivingUpdate` |

## Still to verify

- Server side (PaperSpigot 1.8.8 build 445): entity tracker interval and order within a tick, and whether the scheduler task that sends the tick-start transaction runs before the tracker. The model is correct either way (it brackets with whatever transactions it sees), but tighter brackets mean fewer candidates.
- OptiFine "Fast Math" trig table: covered by a provisional angular slack (`LookVector.FAST_MATH_TOLERANCE_RAD`, `AttackGeometry.NUMERIC_SLACK`), not yet measured.
- Lunar/Badlion/Forge mods that change targeting (mouse delay fix, hit-delay fix): the model accepts both yaw interpretations (T6).
