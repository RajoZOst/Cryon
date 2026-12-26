package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.movement.PistonMove;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.Combat;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAttachEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCamera;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChangeGameState;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCloseWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCombatEvent;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerExplosion;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerJoinGame;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerAbilities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRespawn;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSoundEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnLivingEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateHealth;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowConfirmation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWorldBorder;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;

import java.util.List;

/**
 * Server-to-client packets into the core. Registered at monitor priority so it sees the final packet after every
 * other plugin, and skips cancelled ones (they never reach the client). Runs on the connection's network thread.
 *
 * <p>After every burst of entity packets it schedules one transaction on the connection's event loop, so updates are
 * bracketed tightly: the client can then only disagree with us about an update when a frame boundary falls between
 * the update and that transaction. The player's own velocity also gets one right before it, in the same flush: the
 * tick-start transaction can be milliseconds older on a busy server (KnockbackDelayB).
 *
 * <p>Chunks and block changes are recorded in the session's {@link BlockSync} for WallA, stamped with the
 * transaction sequence at the time they were written. So are camera packets onto another entity, in the session's
 * {@link com.rajozost.anticheat.core.check.CameraWatch}: the client sends no flying packets while it looks through
 * another entity.
 *
 * <p>Last, every packet goes through the {@link EspShield}, which may rewrite or drop what it says about other
 * players. It runs after everything above, so the core always sees the real values.
 */
final class OutboundBridge implements PacketListener {

    /** Potion ids as the 1.8 protocol numbers them. */
    private static final ClientVersion CLIENT = ClientVersion.V_1_8;

    private final SessionRegistry sessions;
    private final EspShield shield;
    private final PistonMoveLog pistonMoves;
    private final FailureLog failures;

    OutboundBridge(SessionRegistry sessions, EspShield shield, PistonMoveLog pistonMoves, FailureLog failures) {
        this.sessions = sessions;
        this.shield = shield;
        this.pistonMoves = pistonMoves;
        this.failures = failures;
    }

    @Override
    public void onUserDisconnect(UserDisconnectEvent event) {
        shield.forget(event.getUser());
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        long t0 = System.nanoTime();
        try {
            handleSend(event);
        } catch (RuntimeException e) {
            // The packet goes on to the client all the same (PacketEvents only logs what a listener throws).
            failures.failed("Reading the server's " + event.getPacketType().getName(), e);
            Session session = sessions.get(event.getUser());
            if (session != null) {
                session.missed.missed(t0);
            }
        } finally {
            Perf.record(Perf.Section.OUTBOUND, System.nanoTime() - t0);
        }
    }

    private void handleSend(PacketSendEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Session session = sessions.get(event.getUser());
        PacketTypeCommon type = event.getPacketType();
        if (session == null) {
            if (type == PacketType.Play.Server.CHUNK_DATA || type == PacketType.Play.Server.MAP_CHUNK_BULK) {
                sessions.chunkUnseen(event.getUser());
            } else {
                shield.beforeSession(event, type);
            }
            return;
        }
        long now = System.nanoTime();
        ConnectionEvents sink = session.sink();
        if (session.context().selfEntityId() == -1 && type != PacketType.Play.Server.JOIN_GAME
                && event.getPlayer() instanceof org.bukkit.entity.Player) {
            // JOIN_GAME went out before the session existed (see InboundBridge.onUserLogin); the first packet with a
            // Bukkit player attached supplies the own entity id.
            sink.serverJoinGame(now, ((org.bukkit.entity.Player) event.getPlayer()).getEntityId());
        }

        if (type == PacketType.Play.Server.WINDOW_CONFIRMATION) {
            WrapperPlayServerWindowConfirmation tx = new WrapperPlayServerWindowConfirmation(event);
            sink.serverTransaction(now, tx.getWindowId(), tx.getActionId(), tx.isAccepted());
        } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE) {
            WrapperPlayServerEntityRelativeMove move = new WrapperPlayServerEntityRelativeMove(event);
            sink.serverEntityRelativeMove(now, move.getEntityId(), fixed(move.getDeltaX()), fixed(move.getDeltaY()),
                    fixed(move.getDeltaZ()), move.isOnGround());
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
            WrapperPlayServerEntityRelativeMoveAndRotation move = new WrapperPlayServerEntityRelativeMoveAndRotation(event);
            sink.serverEntityRelativeMove(now, move.getEntityId(), fixed(move.getDeltaX()), fixed(move.getDeltaY()),
                    fixed(move.getDeltaZ()), move.isOnGround());
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.ENTITY_ROTATION) {
            // Look-only packets touch the client's interpolation differently per version (UpdateRules.rotationOnly).
            WrapperPlayServerEntityRotation rotation = new WrapperPlayServerEntityRotation(event);
            sink.serverEntityRotation(now, rotation.getEntityId(), rotation.isOnGround());
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
            WrapperPlayServerEntityTeleport teleport = new WrapperPlayServerEntityTeleport(event);
            Vector3d pos = teleport.getPosition();
            sink.serverEntityTeleport(now, teleport.getEntityId(), fixed(pos.getX()), fixed(pos.getY()),
                    fixed(pos.getZ()), teleport.isOnGround());
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.SPAWN_PLAYER) {
            WrapperPlayServerSpawnPlayer spawn = new WrapperPlayServerSpawnPlayer(event);
            Vector3d pos = spawn.getPosition();
            sink.serverSpawnPlayer(now, spawn.getEntityId(), fixed(pos.getX()), fixed(pos.getY()), fixed(pos.getZ()));
            int flags = spawnFlags(spawn);
            if (flags > 0) {
                sink.serverEntityFlags(now, spawn.getEntityId(), flags);
            }
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.SPAWN_LIVING_ENTITY) {
            // Mobs: Reach/Hitbox judge hits on them with their 1.8.9 box (MobSizes); the rest are ignored in the core.
            WrapperPlayServerSpawnLivingEntity spawn = new WrapperPlayServerSpawnLivingEntity(event);
            Vector3d pos = spawn.getPosition();
            sink.serverSpawnMob(now, spawn.getEntityId(), spawn.getEntityType().getLegacyId(ClientVersion.V_1_8),
                    fixed(pos.getX()), fixed(pos.getY()), fixed(pos.getZ()));
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.SPAWN_ENTITY) {
            if (spawnObject((ByteBuf) event.getByteBuf(), Protocols.newerThan18(session.protocol()), sink, now)) {
                schedulePostTransaction(event, session);
            }
        } else if (type == PacketType.Play.Server.SPAWN_PAINTING) {
            HangingSpawns.painting((ByteBuf) event.getByteBuf(), sink, now);
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
            sink.serverDestroyEntities(now, new WrapperPlayServerDestroyEntities(event).getEntityIds());
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK) {
            WrapperPlayServerPlayerPositionAndLook look = new WrapperPlayServerPlayerPositionAndLook(event);
            if ((look.getRelativeFlags().getMask() & 0x07) == 0
                    && session.setback.rotation.take(look.getX(), look.getY(), look.getZ())) {
                // One of our setbacks: the client keeps its own look (see SetbackRotation); recorded as sent.
                look.setYaw(0.0F);
                look.setPitch(0.0F);
                look.setRelativeFlags(look.getRelativeFlags().or(RelativeFlag.YAW).or(RelativeFlag.PITCH));
                event.markForReEncode(true);
            }
            sink.serverPlayerPosLook(now, look.getX(), look.getY(), look.getZ(), look.getYaw(), look.getPitch(),
                    look.getRelativeFlags().getMask());
        } else if (type == PacketType.Play.Server.BLOCK_CHANGE) {
            if (session.followsBlocks()) {
                WrapperPlayServerBlockChange change = new WrapperPlayServerBlockChange(event);
                Vector3i p = change.getBlockPosition();
                blocksPacket(session, now);
                blockSent(session, p.getX(), p.getY(), p.getZ(), change.getBlockId(), now);
            }
        } else if (type == PacketType.Play.Server.BLOCK_ACTION) {
            if (session.followsBlocks()) {
                WrapperPlayServerBlockAction action = new WrapperPlayServerBlockAction(event);
                int id = action.getBlockTypeId();
                if (id == 29 || id == 33) {
                    // A piston moves: the client moves the blocks itself when it handles this (PredictionA).
                    Vector3i p = action.getBlockPosition();
                    // Action 0 extends, 1 retracts; the parameter is the facing. The blocks come from the move the
                    // server just made (the event before it), so PredictionA can play it as the client does.
                    int facing = action.getActionData();
                    PistonMove move = facing >= 0 && facing <= 5 && action.getActionId() <= 1
                            ? pistonMoves.find(p.getX(), p.getY(), p.getZ(), action.getActionId() == 0, facing, now)
                            : null;
                    session.blockSync().pistonSent(p.getX(), p.getY(), p.getZ(),
                            session.context().latency().sentSequence(), move, now);
                }
            }
        } else if (type == PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
            if (session.followsBlocks()) {
                blocksPacket(session, now);
                for (WrapperPlayServerMultiBlockChange.EncodedBlock b
                        : new WrapperPlayServerMultiBlockChange(event).getBlocks()) {
                    blockSent(session, b.getX(), b.getY(), b.getZ(), b.getBlockId(), now);
                }
            }
        } else if (type == PacketType.Play.Server.EXPLOSION) {
            WrapperPlayServerExplosion explosion = new WrapperPlayServerExplosion(event);
            if (session.followsBlocks()) {
                // The client removes these blocks itself when it handles the explosion.
                blocksPacket(session, now);
                for (Vector3i p : explosion.getRecords()) {
                    blockSent(session, p.getX(), p.getY(), p.getZ(), 0, now);
                }
            }
            Vector3d motion = explosion.getKnockback();
            sink.serverExplosion(now, (float) motion.getX(), (float) motion.getY(), (float) motion.getZ());
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.ENTITY_VELOCITY) {
            WrapperPlayServerEntityVelocity velocity = new WrapperPlayServerEntityVelocity(event);
            org.bukkit.entity.Entity hook = session.fishHook();
            if (hook != null && velocity.getEntityId() == hook.getEntityId()) {
                Vector3d v = velocity.getVelocity();
                sink.serverFishSignal(now, ConnectionEvents.FISH_VELOCITY, hook.getEntityId(), velocityShort(v.getX()),
                        velocityShort(v.getY()), velocityShort(v.getZ()));
            }
            if (velocity.getEntityId() == session.context().selfEntityId()) {
                // Only the player's own velocity matters (others' motion does not move them, client reference P7).
                // Bracketed by transactions on both sides: v goes into this flush ahead of it (its send is recorded
                // first), v+1 follows after the send.
                session.packets.writeTransactionBeforeSend();
                Vector3d v = velocity.getVelocity();
                sink.serverEntityVelocity(System.nanoTime(), velocity.getEntityId(), velocityShort(v.getX()),
                        velocityShort(v.getY()), velocityShort(v.getZ()));
                schedulePostTransaction(event, session);
            } else if (session.context().fireballs().get(velocity.getEntityId()) != null) {
                // Another player hit it, or a plugin threw it: the client's copy flies on with this motion.
                Vector3d v = velocity.getVelocity();
                sink.serverEntityVelocity(now, velocity.getEntityId(), velocityShort(v.getX()),
                        velocityShort(v.getY()), velocityShort(v.getZ()));
                schedulePostTransaction(event, session);
            }
        } else if (type == PacketType.Play.Server.OPEN_WINDOW) {
            WrapperPlayServerOpenWindow open = new WrapperPlayServerOpenWindow(event);
            sink.serverOpenWindow(now, open.getContainerId());
            session.setOpenWindow(open.getContainerId(), CrasherChecks.windowSlots(open.getLegacyType(),
                    open.getLegacySlots()));
            // ChestStealerA times the first click from the answer to this transaction (the client handled the window).
            schedulePostTransaction(event, session);
        } else if (type == PacketType.Play.Server.CLOSE_WINDOW) {
            sink.serverCloseWindow(now, new WrapperPlayServerCloseWindow(event).getWindowId());
            session.closeOpenWindow();
        } else if (type == PacketType.Play.Server.HELD_ITEM_CHANGE) {
            int slot = new WrapperPlayServerHeldItemChange(event).getSlot();
            session.setHeldSlot(slot);
            sink.serverHeldItemChange(now, slot);
        } else if (type == PacketType.Play.Server.SET_SLOT) {
            if (setSlot(event, sink, now, session.context())) {
                // It ends an item use on the client: the answer right behind it tells whether a C08 was sent before it.
                schedulePostTransaction(event, session);
            }
        } else if (type == PacketType.Play.Server.WINDOW_ITEMS) {
            boolean newer = Protocols.newerThan18(session.context().protocol());
            windowItems(event, sink, now, newer);
            if (!newer) {
                schedulePostTransaction(event, session);
            }
        } else if (type == PacketType.Play.Server.ENTITY_EFFECT) {
            WrapperPlayServerEntityEffect effect = new WrapperPlayServerEntityEffect(event);
            if (effect.getEntityId() == session.context().selfEntityId()) {
                sink.serverEntityEffect(now, effect.getEntityId(), effect.getPotionType().getId(CLIENT),
                        effect.getEffectAmplifier());
            }
        } else if (type == PacketType.Play.Server.PLAYER_ABILITIES) {
            WrapperPlayServerPlayerAbilities abilities = new WrapperPlayServerPlayerAbilities(event);
            int flags = (abilities.isInGodMode() ? 1 : 0) | (abilities.isFlying() ? 2 : 0)
                    | (abilities.isFlightAllowed() ? 4 : 0) | (abilities.isInCreativeMode() ? 8 : 0);
            sink.serverAbilities(now, flags, abilities.getFlySpeed(), abilities.getFOVModifier());
        } else if (type == PacketType.Play.Server.UPDATE_ATTRIBUTES) {
            WrapperPlayServerUpdateAttributes attributes = new WrapperPlayServerUpdateAttributes(event);
            if (attributes.getEntityId() == session.context().selfEntityId()) {
                movementSpeed(sink, now, attributes);
            }
        } else if (type == PacketType.Play.Server.REMOVE_ENTITY_EFFECT) {
            WrapperPlayServerRemoveEntityEffect effect = new WrapperPlayServerRemoveEntityEffect(event);
            if (effect.getEntityId() == session.context().selfEntityId()) {
                sink.serverRemoveEntityEffect(now, effect.getEntityId(), effect.getPotionType().getId(CLIENT));
            }
        } else if (type == PacketType.Play.Server.CHUNK_DATA) {
            if (session.followsBlocks()) {
                chunkData(event, session, now);
            }
        } else if (type == PacketType.Play.Server.MAP_CHUNK_BULK) {
            if (session.followsBlocks()) {
                chunkBulk(event, session, now);
            }
        } else if (type == PacketType.Play.Server.RESPAWN) {
            // The client builds a new world: none of its chunks survive.
            int followed = newWorld(session);
            sink.serverRespawn(now);
            sink.serverGameMode(now, new WrapperPlayServerRespawn(event).getGameMode().getId());
            sink.traceChunk(now, followed, 0, 0);
        } else if (type == PacketType.Play.Server.ENTITY_STATUS) {
            // Status 3 for the own entity: EntityLivingBase.handleStatusUpdate runs onDeath on the client.
            WrapperPlayServerEntityStatus status = new WrapperPlayServerEntityStatus(event);
            if (status.getStatus() == 3 && status.getEntityId() == session.context().selfEntityId()) {
                sink.serverSelfDeath(now);
                schedulePostTransaction(event, session);
            }
        } else if (type == PacketType.Play.Server.COMBAT_EVENT) {
            // A 1.9+ client opens the death screen on it (1.8.9 only once the health is 0).
            if (Protocols.combatEventKills(session.protocol()) && namesDead(event, session.context().selfEntityId())) {
                sink.serverSelfDeath(now);
                schedulePostTransaction(event, session);
            }
        } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
            // The tracker's S1C carries the own health (watcher index 6, which getHealth() reads) up to a server tick
            // before the S06 health sync: health 0 there is the client's death. Only own packets are decoded.
            // Index 0 is the flag byte, which the client takes over as it is (its sprint flag without setSprinting).
            int self = session.context().selfEntityId();
            if (self != -1 && EspShield.peekEntityId(event) == self) {
                boolean dead = false;
                boolean sprintOff = false;
                for (EntityData<?> data : new WrapperPlayServerEntityMetadata(event).getEntityMetadata()) {
                    Object value = data.getValue();
                    if (data.getIndex() == 0 && value instanceof Byte) {
                        int flags = (Byte) value & 0xFF;
                        sink.serverSelfFlags(now, flags);
                        sprintOff = (flags & 8) == 0;
                    } else if (data.getIndex() == 6 && value instanceof Float && (Float) value <= 0.0F && !dead) {
                        dead = true;
                        sink.serverSelfDeath(now);
                    }
                }
                if (dead || sprintOff) {
                    // A sprint-off echo may stop a sprinting client (PredictionA's sprint stops): bound to the tick it is processed in.
                    schedulePostTransaction(event, session);
                }
            } else {
                // Another tracked player's flag byte (a 1.14+ client shows it crouched while sneaking).
                Object used = event.getLastUsedWrapper();
                int id = used instanceof WrapperPlayServerEntityMetadata
                        ? ((WrapperPlayServerEntityMetadata) used).getEntityId() : EspShield.peekEntityId(event);
                if (id != -1 && id != self && session.context().entities().get(id) != null) {
                    int flags = used instanceof WrapperPlayServerEntityMetadata
                            ? flags(((WrapperPlayServerEntityMetadata) used).getEntityMetadata()) : peekFlags(event);
                    if (flags >= 0) {
                        sink.serverEntityFlags(now, id, flags);
                    }
                }
            }
        } else if (type == PacketType.Play.Server.UPDATE_HEALTH) {
            WrapperPlayServerUpdateHealth health = new WrapperPlayServerUpdateHealth(event);
            sink.serverHealth(now, health.getHealth(), health.getFood());
            if (health.getHealth() <= 0.0F) {
                sink.serverSelfDeath(now);
                schedulePostTransaction(event, session);
            }
        } else if (type == PacketType.Play.Server.JOIN_GAME) {
            int followed = newWorld(session);
            WrapperPlayServerJoinGame join = new WrapperPlayServerJoinGame(event);
            sink.serverJoinGame(now, join.getEntityId());
            sink.serverGameMode(now, join.getGameMode().getId());
            // After the join: a trace starts with it.
            sink.traceChunk(now, followed, 0, 0);
        } else if (type == PacketType.Play.Server.ATTACH_ENTITY) {
            WrapperPlayServerAttachEntity attach = new WrapperPlayServerAttachEntity(event);
            if (!attach.isLeash()) {
                sink.serverAttachEntity(now, attach.getAttachedId(), attach.getHoldingId());
                schedulePostTransaction(event, session);
            }
        } else if (type == PacketType.Play.Server.CAMERA) {
            int camera = new WrapperPlayServerCamera(event).getCameraId();
            sink.serverCamera(now, camera);
            int self = session.context().selfEntityId();
            if (self == -1 || camera != self) {
                session.camera().cameraAway(session.context().latency().sentSequence());
            }
        } else if (type == PacketType.Play.Server.CHANGE_GAME_STATE) {
            WrapperPlayServerChangeGameState state = new WrapperPlayServerChangeGameState(event);
            if (state.getReason() == WrapperPlayServerChangeGameState.Reason.CHANGE_GAME_MODE) {
                sink.serverGameMode(now, (int) state.getValue());
            }
        } else if (type == PacketType.Play.Server.SOUND_EFFECT) {
            if (session.fishHook() != null) {
                WrapperPlayServerSoundEffect sound = new WrapperPlayServerSoundEffect(event);
                fishSound(sink, now, sound, session);
                if (isOwnBite(sound, session)) {
                    sink.serverFishBite(now);
                    schedulePostTransaction(event, session);
                }
            }
        } else if (type == PacketType.Play.Server.PARTICLE) {
            if (session.fishHook() != null) {
                fishParticle(sink, now, new WrapperPlayServerParticle(event), session);
            }
        } else if (type == PacketType.Play.Server.KEEP_ALIVE) {
            sink.serverKeepAlive(now, new WrapperPlayServerKeepAlive(event).getId());
        } else if (type == PacketType.Play.Server.WORLD_BORDER) {
            worldBorder(new WrapperPlayServerWorldBorder(event), sink, now);
        }
        shield.onPacketSend(event, session, type);
    }

    /**
     * {@code S44}: the four actions that move the border the client collides with (the field PacketEvents calls a
     * radius is the diameter; the portal teleport boundary is the absolute size).
     */
    private static void worldBorder(WrapperPlayServerWorldBorder border, ConnectionEvents sink, long now) {
        WrapperPlayServerWorldBorder.WorldBorderAction action = border.getAction();
        if (action == WrapperPlayServerWorldBorder.WorldBorderAction.SET_SIZE) {
            sink.serverWorldBorder(now, 0, 0.0D, 0.0D, 0.0D, border.getRadius(), 0L, 0);
        } else if (action == WrapperPlayServerWorldBorder.WorldBorderAction.LERP_SIZE) {
            sink.serverWorldBorder(now, 1, 0.0D, 0.0D, border.getOldRadius(), border.getNewRadius(),
                    border.getSpeed(), 0);
        } else if (action == WrapperPlayServerWorldBorder.WorldBorderAction.SET_CENTER) {
            sink.serverWorldBorder(now, 2, border.getCenterX(), border.getCenterZ(), 0.0D, 0.0D, 0L, 0);
        } else if (action == WrapperPlayServerWorldBorder.WorldBorderAction.INITIALIZE) {
            sink.serverWorldBorder(now, 3, border.getCenterX(), border.getCenterZ(), border.getOldRadius(),
                    border.getNewRadius(), border.getSpeed(), border.getPortalTeleportBoundary());
        }
    }

    /** Sounds and particles this far (blocks) from the own hook go into the trace as fish signals. */
    private static final double SIGNAL_RANGE_SQ = 3.0D * 3.0D;

    /** Squared distance from the own hook, or NaN without a live hook. Reads its position off the main thread. */
    private static double hookDistanceSq(Session session, double x, double y, double z) {
        org.bukkit.entity.Entity hook = session.fishHook();
        if (hook == null || !hook.isValid()) {
            return Double.NaN;
        }
        org.bukkit.Location at = hook.getLocation();
        double dx = x - at.getX();
        double dy = y - at.getY();
        double dz = z - at.getZ();
        return dx * dx + dy * dy + dz * dz;
    }

    private static void fishSound(ConnectionEvents sink, long now, WrapperPlayServerSoundEffect sound, Session session) {
        Vector3d p = sound.getPosition();
        double d = hookDistanceSq(session, p.getX(), p.getY(), p.getZ());
        org.bukkit.entity.Entity hook = session.fishHook();
        if (hook == null || !(d <= SIGNAL_RANGE_SQ) || sound.getSound() == null) {
            return;
        }
        // As Object: ResourceLocation implements an Adventure interface that is not on the compile classpath.
        Object id = sound.getSound().getSoundId();
        sink.serverFishSignal(now, ConnectionEvents.FISH_SOUND, hook.getEntityId(),
                Math.round(sound.getVolume() * 1000.0F), String.valueOf(id).hashCode(), (int) (Math.sqrt(d) * 100.0D));
    }

    private static void fishParticle(ConnectionEvents sink, long now, WrapperPlayServerParticle particle,
                                     Session session) {
        Vector3d p = particle.getPosition();
        double d = hookDistanceSq(session, p.getX(), p.getY(), p.getZ());
        org.bukkit.entity.Entity hook = session.fishHook();
        if (hook == null || !(d <= SIGNAL_RANGE_SQ) || particle.getParticle() == null) {
            return;
        }
        // As Object: the type's name is a ResourceLocation (see fishSound).
        Object name = particle.getParticle().getType().getName();
        sink.serverFishSignal(now, ConnectionEvents.FISH_PARTICLE, hook.getEntityId(), particle.getParticleCount(),
                String.valueOf(name).hashCode(), (int) (Math.sqrt(d) * 100.0D));
    }

    /** Bite splashes this far (blocks) from the own hook count; the hook may have moved since it played the sound. */
    private static final double BITE_RANGE_SQ = 1.5D * 1.5D;

    /**
     * The 1.8 bite ({@code EntityFishHook.onUpdate}) plays {@code random.splash} at the hook. Reads the hook's
     * position off the main thread: a stale read is at most a tick old.
     */
    private static boolean isOwnBite(WrapperPlayServerSoundEffect sound, Session session) {
        org.bukkit.entity.Entity hook = session.fishHook();
        if (hook == null || !hook.isValid() || sound.getSound() == null) {
            return false;
        }
        // As Object: ResourceLocation implements an Adventure interface that is not on the compile classpath.
        Object id = sound.getSound().getSoundId();
        String name = String.valueOf(id);
        if (!name.endsWith("random.splash") && !name.endsWith("bobber.splash")) {
            return false;
        }
        Vector3d p = sound.getPosition();
        org.bukkit.Location at = hook.getLocation();
        double dx = p.getX() - at.getX();
        double dy = p.getY() - at.getY();
        double dz = p.getZ() - at.getZ();
        return dx * dx + dy * dy + dz * dz <= BITE_RANGE_SQ;
    }

    /**
     * {@code S01}/{@code S07}: the client builds a new world without chunks. Where this session's chunk data and
     * unloads are followed ({@link Session#followsBlocks}), a column sent nothing since is empty on the client once it has
     * handled this ({@link BlockSync#column}). Returns the {@code traceChunk} kind for it, written after the packet's
     * own record (a trace starts with the join).
     */
    private static int newWorld(Session session) {
        session.newOwnWorld(session.followsBlocks());
        if (session.followsBlocks()) {
            session.blockSync().clear(session.context().latency().sentSequence());
            return ConnectionEvents.CHUNK_NEW_WORLD;
        }
        session.blockSync().clear();
        return ConnectionEvents.CHUNK_NEW_WORLD_UNFOLLOWED;
    }

    /** {@code state} is the 1.8 network id, {@code id << 4 | data}: a ghost if the world holds another (BlockSync). */
    private static void blockSent(Session session, int x, int y, int z, int state, long now) {
        session.blockSync().blockSent(x, y, z, state, session.context().latency().sentSequence(), now,
                session.context().latency().ackedSequence());
        PlayerBlocks own = session.ownBlocks();
        if (own != null) {
            own.sent(x, y, z, state, session.context().latency().sentSequence());
        }
    }

    /** Before a packet's {@link #blockSent}: those blocks change together. */
    private static void blocksPacket(Session session, long now) {
        PlayerBlocks own = session.ownBlocks();
        if (own != null) {
            own.packet(now);
        }
    }

    private static void columnSent(Session session, int x, int z, boolean load, long sequence, long now) {
        PlayerBlocks own = session.ownBlocks();
        if (own != null) {
            own.columnSent(x, z, load, sequence, now);
        }
    }

    private static void sectionsSent(Session session, int x, int z, int mask, long sequence, long now) {
        PlayerBlocks own = session.ownBlocks();
        if (own != null) {
            own.sectionsSent(x, z, mask, sequence, now);
        }
    }

    /** Watcher index 0 (the flag byte) of a spawn's data watcher, or -1 without one. */
    @SuppressWarnings("deprecation")
    private static int spawnFlags(WrapperPlayServerSpawnPlayer spawn) {
        List<EntityData<?>> data = spawn.getEntityMetadata();
        return data == null ? -1 : flags(data);
    }

    private static int flags(List<EntityData<?>> data) {
        for (int i = 0; i < data.size(); i++) {
            EntityData<?> d = data.get(i);
            if (d.getIndex() == 0 && d.getValue() instanceof Byte) {
                return (Byte) d.getValue() & 0xFF;
            }
        }
        return -1;
    }

    /**
     * Watcher index 0 of a 1.8 {@code S1C} read from the buffer without decoding it (no allocation): var-int entity id,
     * then entries of a header byte (type << 5 | index) and a value, ended by 0x7F. -1 if it has none; an entry that
     * cannot be skipped by its size (an item stack, never on a player) decodes the packet instead. The reader index is
     * restored.
     */
    static int peekFlags(PacketSendEvent event) {
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        boolean decode = false;
        try {
            ByteBufHelper.readVarInt(buf);
            while (ByteBufHelper.readableBytes(buf) > 0) {
                int header = ByteBufHelper.readUnsignedByte(buf);
                if (header == 0x7F) {
                    return -1;
                }
                int type = header >> 5;
                if (header == 0) {
                    return ByteBufHelper.readUnsignedByte(buf);
                }
                int size = type == 0 ? 1 : type == 1 ? 2 : type == 2 || type == 3 ? 4 : type == 6 || type == 7 ? 12
                        : type == 4 ? ByteBufHelper.readVarInt(buf) : -1;
                if (size < 0) {
                    decode = true;
                    break;
                }
                ByteBufHelper.readerIndex(buf, ByteBufHelper.readerIndex(buf) + size);
            }
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
        return decode ? flags(new WrapperPlayServerEntityMetadata(event).getEntityMetadata()) : -1;
    }

    /**
     * 1.8 {@code S0E}: var-int entity id, byte type, int x, y, z (1/32), two angle bytes, int data, and the speed as
     * three shorts if data is above 0. Reported, and then true: a fireball (AntiFireball), an item frame (WallB, WallE)
     * and, with {@code crystals}, an end crystal (Reach/Hitbox judge a 1.9+ client's hits on it). Read without moving
     * the reader index and without allocating: dropped items and arrows come here too.
     */
    static boolean spawnObject(ByteBuf buf, boolean crystals, ConnectionEvents sink, long now) {
        int at = buf.readerIndex();
        int entityId = 0;
        byte part;
        int shift = 0;
        do {
            part = buf.getByte(at++);
            entityId |= (part & 0x7F) << shift;
            shift += 7;
        } while (part < 0 && shift < 35);
        int type = buf.getByte(at++);
        if (type == HangingSpawns.ITEM_FRAME) {
            HangingSpawns.itemFrame(buf, at, entityId, sink, now);
            return true;
        }
        if (!Fireballs.isFireball(type) && !(crystals && type == ConnectionEvents.OBJECT_ENDER_CRYSTAL)) {
            return false;
        }
        boolean speed = buf.getInt(at + 14) > 0;
        sink.serverSpawnObject(now, entityId, type, buf.getInt(at), buf.getInt(at + 4), buf.getInt(at + 8),
                speed ? buf.getShort(at + 18) : 0, speed ? buf.getShort(at + 20) : 0,
                speed ? buf.getShort(at + 22) : 0);
        return true;
    }

    /**
     * 1.8 chunk data: int x, int z, boolean ground-up, unsigned short section mask, then the sections. Only the header
     * is read (a full decode would cost far more than everything else here); the reader index is restored.
     */
    private static void chunkData(PacketSendEvent event, Session session, long now) {
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        try {
            int x = ByteBufHelper.readInt(buf);
            int z = ByteBufHelper.readInt(buf);
            boolean groundUp = ByteBufHelper.readBoolean(buf);
            int sections = ByteBufHelper.readUnsignedShort(buf);
            BlockSync sync = session.blockSync();
            long sequence = session.context().latency().sentSequence();
            if (groundUp && sections == 0) {
                // How 1.8 unloads a chunk on the client.
                sync.chunkUnloaded(x, z, sequence, session.context().latency().ackedSequence());
                columnSent(session, x, z, false, sequence, now);
                session.sink().traceChunk(now, ConnectionEvents.CHUNK_UNLOAD, x, z);
            } else if (groundUp) {
                sync.chunkLoaded(x, z, sequence, now);
                columnSent(session, x, z, true, sequence, now);
                session.sink().traceChunk(now, ConnectionEvents.CHUNK_LOAD, x, z);
            } else {
                sync.chunkUpdated(x, z, sections, sequence, now);
                sectionsSent(session, x, z, sections, sequence, now);
                session.sink().traceChunk(now, ConnectionEvents.CHUNK_UPDATE, x, z);
            }
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /** 1.8 chunk bulk: boolean sky light, var-int count, then int x, int z, unsigned short mask per chunk. */
    private static void chunkBulk(PacketSendEvent event, Session session, long now) {
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        try {
            ByteBufHelper.readBoolean(buf);
            int count = ByteBufHelper.readVarInt(buf);
            BlockSync sync = session.blockSync();
            ConnectionEvents sink = session.sink();
            long sequence = session.context().latency().sentSequence();
            for (int i = 0; i < count; i++) {
                int x = ByteBufHelper.readInt(buf);
                int z = ByteBufHelper.readInt(buf);
                ByteBufHelper.readUnsignedShort(buf);
                sync.chunkLoaded(x, z, sequence, now);
                columnSent(session, x, z, true, sequence, now);
                sink.traceChunk(now, ConnectionEvents.CHUNK_LOAD, x, z);
            }
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /**
     * 1.8 S2F: byte window id, short slot, then the stack (short id, -1 for none; byte count, short damage, NBT). A
     * replaced held stack ends item use. A hotbar stack's item comes first: a 1.9+ client's attack charge survives the
     * same item ({@code AttackCharge}), and a use sent before the client has another one is not of it ({@code SureUse}).
     * True if it replaces the stack in hand of a client up to 1.8.9.
     */
    private static boolean setSlot(PacketSendEvent event, ConnectionEvents sink, long now, PlayerContext player) {
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        try {
            int windowId = ByteBufHelper.readByte(buf);
            int slot = ByteBufHelper.readShort(buf);
            if (windowId == 0 && slot >= ItemKeys.HOTBAR_FIRST_SLOT && slot <= ItemKeys.HOTBAR_LAST_SLOT) {
                int id = ByteBufHelper.readShort(buf);
                int data = 0;
                if (id >= 0) {
                    ByteBufHelper.readByte(buf);
                    data = ByteBufHelper.readShort(buf);
                }
                sink.serverSlotItem(now, windowId, slot, ItemKeys.key(id, data));
            }
            sink.serverSetSlot(now, windowId, slot);
            return windowId == 0 && slot == ItemKeys.HOTBAR_FIRST_SLOT + player.hand().heldSlot()
                    && !Protocols.newerThan18(player.protocol());
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /**
     * 1.8 S30: unsigned byte window id, then the stacks. With {@code items} (a 1.9+ client) window 0's hotbar items come
     * first (rare packet: the wrapper's list is fine).
     */
    private static void windowItems(PacketSendEvent event, ConnectionEvents sink, long now, boolean items) {
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        int windowId;
        try {
            windowId = ByteBufHelper.readUnsignedByte(buf);
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
        if (items && windowId == 0) {
            List<ItemStack> stacks;
            try {
                stacks = new WrapperPlayServerWindowItems(event).getItems();
            } catch (RuntimeException unreadable) {
                // Without the items the hotbar counts as unknown, which only judges fewer attacks.
                stacks = java.util.Collections.emptyList();
            }
            for (int slot = ItemKeys.HOTBAR_FIRST_SLOT; slot <= ItemKeys.HOTBAR_LAST_SLOT && slot < stacks.size(); slot++) {
                ItemStack item = stacks.get(slot);
                sink.serverSlotItem(now, 0, slot, item == null || item.isEmpty() ? ConnectionEvents.ITEM_EMPTY
                        : ItemKeys.key(item.getType().getId(ClientVersion.V_1_8), item.getLegacyData()));
            }
        }
        sink.serverWindowItems(now, windowId);
    }

    /**
     * {@code S42} ENTITY_DIED for {@code self}. Read from the buffer: the 1.8 packet's message is plain text, which the
     * wrapper parses as a component.
     */
    private static boolean namesDead(PacketSendEvent event, int self) {
        Object used = event.getLastUsedWrapper();
        if (used instanceof WrapperPlayServerCombatEvent) {
            WrapperPlayServerCombatEvent combat = (WrapperPlayServerCombatEvent) used;
            return combat.getCombat() == Combat.ENTITY_DEAD && combat.getPlayerId() == self;
        }
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        try {
            return ByteBufHelper.readVarInt(buf) == Combat.ENTITY_DEAD.getId() && ByteBufHelper.readVarInt(buf) == self;
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /** Network thread: one own transaction after the burst of packets this one belongs to. */
    static void schedulePostTransaction(PacketSendEvent event, Session session) {
        if (!session.packets.claimPostTransaction()) {
            return;
        }
        Object channel = event.getChannel();
        event.getTasksAfterSend().add(() -> ChannelHelper.runInEventLoop(channel, () -> {
            session.packets.releasePostTransaction();
            session.packets.sendTransaction();
        }));
    }

    /** 1.8 sends velocity as shorts in 1/8000 block per tick; PacketEvents divides by 8000. */
    private static int velocityShort(double blocksPerTick) {
        return (int) Math.round(blocksPerTick * 8000.0D);
    }

    /**
     * 1.8 encodes entity positions as integers in 1/32 block and PacketEvents divides by 32; multiplying back is
     * exact, rounding only guards against representation noise.
     */
    /** The own {@code generic.movementSpeed} of an {@code S20}, if it holds one. Rare packet: arrays are fine. */
    private static void movementSpeed(ConnectionEvents sink, long now, WrapperPlayServerUpdateAttributes attributes) {
        for (WrapperPlayServerUpdateAttributes.Property p : attributes.getProperties()) {
            String key = p.getKey();
            if (key == null || !key.toLowerCase(java.util.Locale.ROOT).replace("_", "").endsWith("movementspeed")) {
                continue;
            }
            java.util.List<WrapperPlayServerUpdateAttributes.PropertyModifier> mods = p.getModifiers();
            int n = mods.size();
            long[] most = new long[n];
            long[] least = new long[n];
            double[] amounts = new double[n];
            int[] ops = new int[n];
            for (int i = 0; i < n; i++) {
                WrapperPlayServerUpdateAttributes.PropertyModifier m = mods.get(i);
                java.util.UUID id = m.getUUID();
                most[i] = id == null ? 0L : id.getMostSignificantBits();
                least[i] = id == null ? 0L : id.getLeastSignificantBits();
                amounts[i] = m.getAmount();
                ops[i] = m.getOperation().ordinal();
            }
            sink.serverMovementSpeed(now, p.getValue(), most, least, amounts, ops);
        }
    }

    private static int fixed(double blocks) {
        return (int) Math.round(blocks * 32.0D);
    }
}
