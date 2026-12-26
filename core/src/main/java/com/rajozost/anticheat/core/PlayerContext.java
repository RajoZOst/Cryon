package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackCharge;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.latency.CalmJitter;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.TickRate;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.self.ClientBorder;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.EntityTracker;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.core.tracking.Hangings;
import com.rajozost.anticheat.core.tracking.MobHulls;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.PutBacks;
import com.rajozost.anticheat.core.tracking.RidingTracker;
import com.rajozost.anticheat.core.tracking.IdleSkips;
import com.rajozost.anticheat.core.tracking.SkippedTicks;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.LowPrecisionVelocity;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.UseRotations;
import com.rajozost.anticheat.core.version.ViaSettings;

import java.util.UUID;

/**
 * Everything the anti-cheat knows about one connection. Single writer: every {@link ConnectionEvents} method must be
 * called on the connection's network thread, in wire order. Other threads may only read values documented as safe.
 *
 * <h2>Attack timing</h2>
 * An attack ({@code C02}) is sent during client tick k, before the flying packet that ends tick k. Its geometry needs
 * the rotation from that flying packet, so attacks are queued and resolved when it arrives, before the tracked
 * entities are advanced by that tick.
 *
 * <h2>Packet order facts</h2>
 * Each attack also records where it sat in the inbound stream ({@link AttackResult#swung},
 * {@link AttackResult#afterEntityAction}, and the transaction and teleport answers seen when it arrived). A 1.8.9
 * client sends {@code C0A} then {@code C02} from {@code clickMouse}, all sneak/sprint {@code C0B}s later in the tick
 * from {@code onUpdateWalkingPlayer}, and transaction and teleport answers only from the packet handlers at the start
 * of a frame, never inside a tick (docs/reference/client-1.8.9.md T4, M3, P1, P2). These are facts for checks, not
 * verdicts.
 */
public final class PlayerContext implements ConnectionEvents, PlayerEvents {

    /** {@code S08} relative flags of yaw and pitch (1.8: Y_ROT 0x08, X_ROT 0x10). */
    public static final int RELATIVE_YAW = 0x08;
    public static final int RELATIVE_PITCH = 0x10;
    /** {@code S1C} flag byte: the player uses an item ({@code Entity.setEating}). */
    private static final int FLAG_USING_ITEM = 0x10;
    /** X (1), Y (2) and Z (4) bits of the S08 relative-flags field. */
    public static final int RELATIVE_POSITION = 0x07;
    private final UUID uuid;
    private final String name;
    private final LatencyTracker latency = new LatencyTracker();
    private final SelfState self = new SelfState();
    private final GameModeTracker gameMode = new GameModeTracker();
    /** The world border as the client has it at each tick (S44), for the prediction world. */
    private final ClientBorder border = new ClientBorder();
    private int selfEntityId = -1;
    private double lastAttackPointExcess = Double.NaN;
    /** The player whose pick a click of the next tick is tested against ({@link #probePick}), or -1. */
    private int pickProbe = -1;
    private boolean clickPickedProbe;
    private double lastInteractExcess = Double.NaN;
    private boolean lastInteractQueued;
    private final ContextListeners listeners = new ContextListeners(this);
    /** The other entities as the client sees them. */
    private final EntityUpdates world = new EntityUpdates(this, latency, listeners);
    private final AttackQueue attacks =
            new AttackQueue(this, latency, self, world.entities(), world.mobs(), gameMode, listeners);
    /** A 1.9+ client's attack charge at each attack (1.8 and 1.7 have none). */
    private final AttackCharge charge = new AttackCharge();
    private final TeleportQueue teleports = new TeleportQueue(this, latency, self, listeners);
    private long clientPackets;
    private final TransactionAnswers answers = new TransactionAnswers();
    /** Own transaction written before the last respawn: until a later one is answered, the client may still ride. */
    private long ridingResetSeq = -1;
    private final ServerRotations serverRotations = new ServerRotations();

    /** PingSpoofE: the server-list ping before the join; -1 when unknown. */
    private long statusRttNanos = -1L;
    /** PingSpoofF: the keep-alive round trip before JoinGame; -1 when unknown. */
    private long joinRttNanos = -1L;
    private final WindowState window = new WindowState();
    /** Sequence written before the last packet that moved the player from the server (velocity, explosion, S08). */
    private long serverMotionSeq = Long.MIN_VALUE;
    /** Own velocities written ({@code S12} for this player, {@code S27}). */
    private long serverMotions;
    /** When the last velocity or explosion for this player was written ({@code nanos} of its event). */
    private long serverMotionNanos = Long.MIN_VALUE;
    /**
     * Teleport answers after which the client's terrain screen is closed ({@link #terrainScreenMayBeOpen()}). The
     * session starts after JoinGame, so the screen may be open until the first answer.
     */
    private long terrainClosedAt = 1L;
    private final LifeState life = new LifeState();
    private boolean tickEnd;
    /** {@link #clientViaSettings}: ViaVersion on this server's options ({@code ViaSettings} bits). */
    private int viaSettings = ViaSettings.DEFAULTS;
    private boolean viaSettingsReported;
    /** Acknowledged sequence when the last flying packet with a position came. */
    private long ackedAtLastPosition = Long.MIN_VALUE;
    private boolean selfFlagsReported;
    /** Valid during {@link TickListener} callbacks: the tick-ending flying packet carried a rotation. */
    private boolean tickHadLook;
    /** The tick's flying packet had the shape of a use rotation ({@link UseRotations#candidate}) no use followed. */
    private boolean tickMaybeUse;
    private boolean tickStatusOnly;
    /** {@link #clientPackets} at the last window click of a 1.20.5-1.21.4 client; the translator's answer follows it. */
    private long translatorAnswerDue = Long.MIN_VALUE;
    private int translatorAnswerWindow;
    private volatile int protocol = 47;
    /** The server's protocol ({@link #serverVersion}); 47 for 1.8.8. Set before any packet, read when checks attach. */
    private volatile int serverProtocol = Protocols.V1_8;
    private ModernSelf modernSelf;
    /** Null for a client that is never put back ({@link Protocols#putsBack}). */
    private PutBacks putBacks;
    /** A modern server's rotations without a teleport; null on a 1.8.8 server. */
    private ServerTurns turns;
    /** A modern server's tick rate as this client has it; null until the server sends one (1.8.8 never does). */
    private TickRate tickRate;

    private final HeldItem hand = new HeldItem(this, latency, listeners, charge);
    private final DigState digs = new DigState(this);
    private final Clicks clicks = new Clicks(this, listeners, attacks, digs);
    private final KeyInput keys = new KeyInput();
    private final RespawnState respawns = new RespawnState(this, latency, self, keys);
    private final TickSpans spans = new TickSpans(this, latency, self, teleports, world);
    private final MoveProof moveProof = new MoveProof(this, self);
    private final UseTicks uses = new UseTicks();
    private final ActionOrder order = new ActionOrder(this, latency, window);
    private final Abilities abilities = new Abilities(latency);
    private final CameraView camera = new CameraView(this, latency, serverRotations);
    private final FireballHits fireballHits = new FireballHits();

    public PlayerContext(UUID uuid, String name) {
        this.uuid = uuid;
        this.name = name;
    }

    /** Valid during {@link FlagListener} callbacks: when the packet arrived. */
    public long flagNanos() {
        return listeners.flagNanos();
    }

    @Override
    public void clientClickPoint(long nanos, boolean offHand, int x, int y, int z, int face, float cursorX,
                                 float cursorY, float cursorZ) {
        listeners.onClickPoint(offHand, x, y, z, face, cursorX, cursorY, cursorZ, nanos);
    }

    @Override
    public void clientBlockSequence(long nanos, int sequence) {
        listeners.onBlockSequence(sequence, nanos);
    }

    @Override
    public void serverTotemPop(long nanos) {
        listeners.onTotemPop(nanos);
    }

    @Override
    public void clientRawFields(long nanos, int kind, int a, int b, int c, int d, int e) {
        listeners.onRawFields(kind, a, b, c, d, e, nanos);
    }

    @Override
    public void clientInteractEntity(long nanos, int entityId, boolean at, float x, float y, float z) {
        clientPackets++;
        order.action(ActionOrder.ORDER_INTERACT);
        if (protocol >= Protocols.V1_15 && Protocols.useSwings(protocol)) {
            clicks.mayUseSwing();
        }
        order.deadAction(WORLD_INTERACT);
        if (skipsTicks()) {
            // The click's pick came after the ticks the client may have run since its last flying packet: the entities
            // take them first, as for an attack judged at arrival (AttackQueue.enqueue); not an anchor, the next
            // flying packet counts this span again.
            spans.coverSkippedTicksUntil(nanos);
        }
        lastInteractExcess = attacks.bounds.interactExcess(entityId, at, x, y, z);
        lastInteractQueued = at && !legacyClient()
                && attacks.hitPoints.add(entityId, x, y, z, lastInteractExcess);
        listeners.onInteract(nanos, entityId, at, x, y, z);
        world.removedTarget(entityId, false, nanos);
    }

    /**
     * Client packets the 1.8.9 client sends from its main thread (every {@code client*} event except
     * {@link #clientKeepAlive}, which it answers from the network thread), counted on arrival. Two packets the client
     * sends back to back from one method have consecutive counts.
     */
    public long clientPackets() {
        return clientPackets;
    }

    @Override
    public void clientRidingJump(long nanos, int boost) {
        clientPackets++;
        listeners.onRidingJump(nanos, boost);
    }

    @Override
    public void clientSteerVehicle(long nanos, float strafe, float forward, boolean jump, boolean unmount) {
        clientPackets++;
        listeners.onSteerVehicle(nanos, strafe, forward, jump, unmount);
    }

    @Override
    public void serverHealth(long nanos, float health, int food) {
        hand.serverFood(food);
        life.health(health, nanos);
        listeners.onHealth(health, food, nanos);
    }

    public void addAttackListener(AttackListener listener) {
        listeners.attack.add(listener);
    }

    public void addTickListener(TickListener listener) {
        listeners.tick.add(listener);
    }

    /**
     * Adds {@code listener} to the list of every listener interface it implements, so a check is wired by what it
     * declares. Each list keeps the order of these calls (a check registered later hears an event later).
     */
    public void addListeners(Object listener) {
        listeners.addAll(listener);
    }

    // ---- inbound -----------------------------------------------------------------------------------------------

    /**
     * A status-only packet that changes nothing, from a client that sends no such packet: 1.9+ clients send one only
     * when their ground changed. ViaVersion on a proxy, or with {@code nms-player-ticking} off, writes it for ticks the
     * client skipped, but on a clock of its own (every 50 ms, when its count of flying packets is behind): it lands
     * between two packets of one tick, and while the client's packets are held up it keeps coming, so it says nothing
     * about when the client's ticks ran. Only {@link IdlePacketListener}s see it (TimerA judges when it comes); every
     * client that skips idle ticks is followed by its own packets alone ({@link SkippedTicks}), as with ViaVersion's
     * defaults on the server, where no such packet comes.
     *
     * <p>A 1.21.2+ client also sends one when it begins or stops to touch a wall: a tick like any other where the
     * translator's cannot come.
     */
    private boolean idlePacket(boolean onGround) {
        if (!skipsTicks()) {
            return false;
        }
        // The filler has the last tick's ground, up to ViaVersion 5.13.0 also a teleport answer's.
        // The client itself sends the answer's ground too, in the tick after a teleport to where it reported to be last:
        // the S08 took its motion, so it touches no ground, and one step is too short for a position.
        boolean fills = !idleFillerHidden();
        return (fills || !Protocols.sendsTickEnd(protocol))
                && (onGround == self.tickGround()
                || fills && onGround == self.onGround() && !self.stoodAtAnswer(Protocols.movementThresholdSquared(protocol)));
    }

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z,
                             boolean hasLook, float yaw, float pitch, boolean onGround) {
        if (!hasPos && !hasLook && idlePacket(onGround)) {
            listeners.onIdlePacket(nanos, onGround);
            return;
        }
        clientPackets++;
        clicks.onFlying();
        life.moved();
        uses.onFlying(self, hasLook);
        boolean teleportAnswer = teleports.onFlying(nanos, hasPos, x, y, z, hasLook, yaw, pitch, onGround,
                order.actionsThisTick() > 0 && !skipsTicks()
                        && (!Protocols.sendsTickEnd(protocol) || teleports.answers() == spans.answersAtTickEnd()))
                || turns != null && turns.onFlying(latency.ackedSequence(), protocol, hasPos, hasLook, yaw, pitch,
                onGround);
        if (teleportAnswer) {
            teleportAnswered(nanos, onGround);
        } else {
            startTick(nanos, hasPos, x, y, z, hasLook, yaw, pitch, onGround);
        }
        // A teleport answer is sent from the packet handler, not from a tick, so it does not end a tick.
        self.onFlying(nanos, hasPos, x, y, z, hasLook, yaw, pitch, onGround, teleportAnswer);
        if (hasPos) {
            ackedAtLastPosition = latency.ackedSequence();
        }
        clicks.disarm();
        if (!teleportAnswer) {
            endTick(nanos, hasPos || hasLook);
        }
        if (hasPos || !skipsTicks()) {
            // The checks have seen this tick as part of the ride: its move led from before the ride to where it ended.
            riding().onOwnTick(selfEntityId, latency.ackedSequence());
        }
    }

    private void teleportAnswered(long nanos, boolean onGround) {
        if (skipsTicks() && attacks.waiting()) {
            // Their ticks were idle (no packet ended them) and over before the client handled the S08: aimed from where
            // and as it last reported itself, not from where the S08 put it.
            resolveBeforeTickEnd(nanos, self.yaw(), self.pitch());
        }
        spans.onAnswer(nanos);
        if (respawns.pending() > 0 && teleports.takeRespawnAnswer()) {
            // The answer to an S08 written after the S07 comes from the new player entity.
            respawnProcessed();
            self.newPlayerGround(onGround);
        }
    }

    /**
     * The flying packet that ends a tick, before it is applied to {@link #self()}: what the tick did before its
     * movement packet, in the client's order (its clicks and attacks, then the entities' tick).
     */
    private void startTick(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                           float pitch, boolean onGround) {
        boolean moved = hasPos && (skipsTicks() || uses.inThisTick())
                && moveProof.movedTooFarForSkip(x, y, z, onGround);
        double skipAllowance = spans.onTick(nanos, moved, hasLook, yaw, pitch);
        // The flying packet proves the camera is back on the player; the span since the previous one may have
        // been spent looking through another entity if such a camera packet was not certainly processed then.
        camera.latch();
        respawns.onTick(hasPos || hasLook);
        tickHadLook = hasLook;
        tickMaybeUse = hasPos && hasLook && UseRotations.candidate(protocol, self, x, y, z, onGround);
        tickStatusOnly = !hasPos && !hasLook && onGround == (skipsTicks() ? self.tickGround() : self.onGround());
        float tickYaw = hasLook ? yaw : self.yaw();
        float tickPitch = hasLook ? pitch : self.pitch();
        clicks.countTick(tickYaw, tickPitch);
        spans.onMove(hasPos, x, z);
        // A click without a dig: did the tick's mouse-over certainly hold the probed player (HitSelectA)?
        clickPickedProbe = pickProbe >= 0 && clicks.clicksThisTick() > 0 && digs.ticksSinceDig() > 0
                && attacks.bounds.certainlyPicked(pickProbe, tickYaw, tickPitch, spans.oneTick());
        attacks.held.onTick(nanos);
        // The fireballs as the frame's packets left them (before its ticks), for this tick's mouse-over.
        fireballs().beforePick(latency.ackedSequence(), spans.covered(), skipAllowance);
        attacks.resolve(tickYaw, tickPitch, spans.oneTick());
        fireballs().advance();
        if (teleports.maybeAnswer()) {
            // An answer runs no tick.
            world.optionalTick();
        } else if (skipsTicks()) {
            attacks.held.onSkippingClient(nanos);
            world.tick();
        } else {
            world.tick(attacks.held.freshSeqAtTick(nanos));
        }
        riding().onTick(latency.ackedSequence());
        spans.entitiesTicked();
        // Where the tick starts: World.isInsideBorder reads the position before the move.
        border.tick(nanos, latency.ackedSequence(), self.hasPosition(), self.x(), self.z(), legacyClient());
        if (putBacks != null) {
            putBacks.beforeTick(self, hasPos, x, y, z, latency.ackedSequence(),
                    teleports.answers() != spans.answersAtTickEnd(), latency.ackedSequence() <= serverMotionSeq + 2,
                    !self.positionExact() || spans.skippedBeforeTick() != 0);
        }
    }

    /** The tick is over and {@link #self()} has its flying packet: the listeners judge it. */
    private void endTick(long nanos, boolean moved) {
        clicks.endTick();
        boolean attacked = clicks.attacksThisTick() > 0;
        if (digs.digging() && modernSelf != null && (attacked || !clicks.swungInTick())) {
            digs.endUnseenDig(attacked);
        }
        order.endTick();
        charge.onTickEnd(latency.ackedSequence());
        self.endTick();
        serverRotations.endTick(latency.ackedSequence());
        gameMode.endTick();
        if (modernSelf != null && (moved || !loadingWorld())) {
            modernSelf.endTick(latency.ackedSequence());
        }
        spans.endTick();
        if (tickRate != null) {
            tickRate.onTick(latency.ackedSequence());
        }
        listeners.onClientTick(nanos);
        clicks.nextTick();
        digs.nextTick();
        uses.nextTick();
        order.nextTick();
        abilities.nextTick();
        teleports.endTick();
        fireballHits.nextTick();
        window.endTick();
        keys.nextTick();
    }

    @Override
    public void clientHiddenAttack(long nanos, int entityId) {
        clientPackets++;
        hand.hiddenAttack();
        charge.hidden();
        if (entityId != STAB) {
            clicks.hiddenAttack(entityId);
        }
    }

    /**
     * The client's packets may come without the movement packets that end their ticks (a 1.9+ player that the server
     * killed a while ago), so nothing that counts per tick can judge them. They do nothing on the server.
     */
    private boolean ticksMissing(long nanos) {
        return Protocols.translatorDropsDeadMoves(protocol, serverProtocol) && life.movesEnded(nanos);
    }

    /** {@link #ticksMissing}, and the client may not know that it is dead: it fights on. */
    private boolean fightsOnDead(long nanos) {
        return ticksMissing(nanos) && !certainlyDead();
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
        clientPackets++;
        if (fightsOnDead(nanos)) {
            return;
        }
        attacks.onArrival(nanos);
        world.removedTarget(entityId, true, nanos);
        TrackedPlayer mob = mobs().size() > 0 ? mobs().get(entityId) : null;
        if (mob != null) {
            mob.onAttacked();
        }
        lastAttackPointExcess = attacks.bounds.attackExcess(entityId);
        order.worldAction(WORLD_ATTACK);
        boolean swingsAfter = Protocols.swingsAfterAttack(protocol);
        boolean swung = clicks.attack(swingsAfter);
        hand.staleUse().onAttack();
        listeners.onLeftClick(entityId, true, nanos);
        // The charge of this attack is known to the listeners (attackCharge().last()).
        byte attackCharge = charge.onAttack(latency.ackedSequence());
        listeners.onFlagPacket(nanos, FlagCause.ATTACK, entityId);
        if (!swingsAfter && !swung) {
            clicks.unswungAttack();
        }
        if (skipsTicks() && attacks.full()) {
            // Judged now, beyond what the span holds (AttackQueue.enqueue): the entities first take the ticks the
            // client may have run since its last flying packet, as at a use; the next one counts this span again.
            spans.coverSkippedTicksUntil(nanos);
        }
        boolean queued = attacks.enqueue(nanos, entityId, swung, order.entityActionThisTick(), teleports.answers(),
                attackCharge);
        if (swingsAfter) {
            clicks.expectSwing(entityId, queued);
        }
    }

    @Override
    public void clientSwing(long nanos) {
        clientPackets++;
        if (fightsOnDead(nanos)) {
            return;
        }
        boolean ofAttack = clicks.swing();
        charge.onSwing();
        order.action(ActionOrder.ORDER_SWING);
        order.worldAction(WORLD_SWING);
        clicks.countSwing(ofAttack, nanos);
    }

    @Override
    public void clientDigging(long nanos, int action) {
        clientPackets++;
        charge.onDigging(action);
        order.action(ActionOrder.ORDER_DIG);
        clicks.onDig(action);
        digs.onDig(action);
        if (action == DIG_START) {
            order.worldAction(WORLD_DIG);
        } else if (action == DIG_RELEASE_USE_ITEM) {
            hand.released(nanos);
        } else if (action == DIG_DROP_STACK || action == DIG_DROP_ITEM) {
            // A drop (Q) does not end the use on the client: EntityPlayerSP.dropOneItem only sends the C07. The use
            // ends when the server's S2F replaces the stack in hand (EntityPlayer.onUpdate: itemInUse != current item),
            // which serverSetSlot reports as a server end. Eat + jump + drop is legit full speed only from that tick
            // on.
            hand.dropped();
        }
        listeners.onDig(action, nanos);
    }

    @Override
    public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
        digs.target(x, y, z, blockId, itemId, efficiency);
        if (putBacks != null && !BlockShapes.passable(blockId)) {
            putBacks.changed(x, y, z, isDoor(blockId) ? 1 : 0, reachesUp(blockId) ? 1.5D : 1.0D, true, self,
                    changeRange(), latency.sentSequence());
        }
        listeners.onDigTarget(x, y, z, blockId, itemId, efficiency);
    }

    /** How far from its eyes the client may change a block. */
    private double changeRange() {
        return modernSelf == null ? PutBacks.RANGE : Math.max(PutBacks.RANGE, modernSelf.blockRange());
    }

    private static boolean isDoor(int blockId) {
        return blockId == 64 || blockId == 71 || blockId >= 193 && blockId <= 197;
    }

    /** Fences, walls and fence gates; also any block 1.8 does not know. */
    private static boolean reachesUp(int blockId) {
        return blockId == 85 || blockId == 113 || blockId == 139 || blockId == 107 || blockId >= 183 && blockId <= 192
                || blockId < 0 || blockId > 197;
    }

    @Override
    public void placeTarget(long nanos, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        if (putBacks != null) {
            // A door, gate or trapdoor it may have opened; a door changes both halves.
            putBacks.changed(x, y, z, 1, 1.5D, false, self, changeRange(), latency.sentSequence());
        }
        listeners.onPlaceTarget(x, y, z, cursorX, cursorY, cursorZ);
    }

    @Override
    public void clientOffhand(long nanos, int kind, int item, int use, int x, int y, int z, int face) {
        clientPackets++;
        clicks.disarm();
        if (kind == OFFHAND_SWING) {
            order.action(ActionOrder.ORDER_SWING);
            order.worldAction(WORLD_SWING);
            return;
        }
        if (kind == OFFHAND_SWAP) {
            order.action(ActionOrder.ORDER_DIG);
            order.worldAction(WORLD_DIG);
            // The server stops the use as it swaps the hands (handlePlayerAction: stopUsingItem).
            hand.useEnded(false);
            listeners.onOffhandSwap(nanos);
            return;
        }
        clicks.offhandUsed();
        if (kind == OFFHAND_INTERACT) {
            order.action(ActionOrder.ORDER_INTERACT);
            order.worldAction(WORLD_INTERACT);
            return;
        }
        order.action(ActionOrder.ORDER_PLACE);
        order.worldAction(WORLD_USE);
        if (kind == OFFHAND_USE && use != USE_NONE) {
            hand.usedOffhand(item, use);
        }
    }

    @Override
    public void clientBlockPlace(long nanos, int face) {
        clientPackets++;
        charge.onPlace(face, hand.nextUseKind());
        order.action(ActionOrder.ORDER_PLACE);
        clicks.disarm(); // rightClickMouse runs after the tick's clickMouse calls: never between C0A and C02
        order.worldAction(WORLD_USE);
        if (face != PLACE_FACE_USE_ITEM) {
            clicks.placed();
            hand.placed();
            listeners.onBlockPlace(face, nanos);
            return;
        }
        if (Protocols.newerThan18(protocol) && Protocols.useSwings(protocol)) {
            clicks.mayUseSwing();
        }
        hand.used(nanos);
    }

    @Override
    public void clientEntityAction(long nanos, int action) {
        clientPackets++;
        self.onEntityAction(action, ACTION_START_SNEAKING, ACTION_STOP_SNEAKING,
                ACTION_START_SPRINTING, ACTION_STOP_SPRINTING);
        if (ticksMissing(nanos)) {
            return;
        }
        order.action(ActionOrder.ORDER_ENTITY_ACTION);
        if (action == ACTION_START_SNEAKING || action == ACTION_STOP_SNEAKING
                || action == ACTION_START_SPRINTING || action == ACTION_STOP_SPRINTING) {
            order.entityAction();
            clicks.disarm();
        }
        if (action == ACTION_START_GLIDING && modernSelf != null) {
            modernSelf.onGlide(latency.sentSequence());
        }
        if (action == ACTION_OPEN_HORSE_INVENTORY) {
            listeners.onHorseInventory(nanos);
        }
        if (action == ACTION_START_SPRINTING) {
            listeners.onFlagPacket(nanos, FlagCause.START_SPRINTING, -1);
        } else if (action == ACTION_STOP_SPRINTING) {
            listeners.onFlagPacket(nanos, FlagCause.STOP_SPRINTING, -1);
        } else if (action == ACTION_START_SNEAKING || action == ACTION_STOP_SNEAKING) {
            listeners.onFlagPacket(nanos, FlagCause.SNEAKING, -1);
        }
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        clientPackets++;
        clicks.answered();
        if (!accepted) {
            listeners.onImpossibleAnswer(ANSWER_NOT_ACCEPTED, windowId, actionId, nanos);
        }
        if (!LatencyTracker.isOwnTransaction(windowId, actionId, accepted)) {
            foreignAnswer(nanos, windowId, actionId, accepted);
            return;
        }
        if (answers.takeCanary(actionId, latency.ackedSequence())) {
            listeners.onImpossibleAnswer(ANSWER_CANARY, windowId, actionId, nanos);
            return;
        }
        long ackedBefore = latency.ackedSequence();
        int anomaly = latency.onTransactionAck(actionId, nanos);
        spans.skippedTicks().frame(nanos);
        if (anomaly != 0) {
            listeners.onTransactionAnomaly(anomaly, actionId, nanos);
        }
        if (latency.ackedSequence() != ackedBefore) {
            attacks.held.onAnswer(latency.lastRttNanos(), nanos, !skipsTicks());
            listeners.onTransactionAck(latency.ackedSequence(), latency.lastRttNanos(), nanos);
        }
        long later = latency.ignoredKeepAlive();
        if (later > 0) {
            listeners.onIgnoredKeepAlive(later, nanos);
        }
        gameMode.onAcked(latency.ackedSequence());
        if (modernSelf != null) {
            modernSelf.onAcked(latency.ackedSequence());
            turns.onAcked(latency.ackedSequence(), protocol);
        }
        teleports.onAcked(latency.ackedSequence(), anomaly > 0,
                Protocols.translatorDropsDeadMoves(protocol, serverProtocol) && life.movesDropped());
        if (respawns.certainlyProcessed()) {
            respawnProcessed();
        }
    }

    /** An answer to a transaction of the server's own (a rejected window click), or to none. */
    private void foreignAnswer(long nanos, int windowId, short actionId, boolean accepted) {
        if (translatorAnswerDue == clientPackets - 1 && windowId == translatorAnswerWindow && actionId == 0
                && accepted) {
            // ViaVersion's own answer right after a 1.20.5-1.21.4 click (Protocols.translatorAnswersClicks): not
            // the client's, and it answers nothing the server wrote.
            translatorAnswerDue = Long.MIN_VALUE;
            return;
        }
        answers.foreignAnswer();
        if (!answers.takeAsked(windowId, actionId, latency.ackedSequence()) && accepted && !answers.askedOverflowed()
                && latency.ackedSequence() > 0) {
            // Before the first own answer, the S32 it answers may predate tracking (a trace started mid-session).
            listeners.onImpossibleAnswer(ANSWER_UNASKED, windowId, actionId, nanos);
        }
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
        attacks.held.onUplinkPacket(nanos);
        long rtt = latency.onKeepAliveAck(id, nanos);
        if (rtt >= 0) {
            listeners.onKeepAliveAck(rtt, nanos);
        } else {
            listeners.onUnknownKeepAlive(id, nanos);
        }
    }

    // ---- outbound ----------------------------------------------------------------------------------------------

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        if (LatencyTracker.isOwnTransaction(windowId, actionId, accepted)) {
            if (accepted) {
                // An own canary: the client never answers an accepted S32, so it is not a pending ping.
                answers.canarySent(actionId, latency.sentSequence());
                return;
            }
            latency.onTransactionSent(actionId, nanos);
        } else if (!accepted) {
            answers.askedSent(windowId, actionId, latency.sentSequence(), latency.ackedSequence());
        }
    }

    /** Own canary transactions written to the client ({@code S32} with accepted = true). */
    public long canariesSent() {
        return answers.canariesSent();
    }

    @Override
    public void serverKeepAlive(long nanos, long id) {
        latency.onKeepAliveSent(id, nanos);
    }

    @Override
    public void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        world.spawnPlayer(nanos, entityId, fixedX, fixedY, fixedZ);
    }

    @Override
    public void serverEntitySpawn(long nanos, int entityId, int type, double x, double y, double z) {
        world.spawnModern(nanos, entityId, type, x, y, z);
    }

    @Override
    public void serverEntityStep(long nanos, int entityId, int ticks, boolean more) {
        TrackedPlayer player = entities().get(entityId);
        if (player != null) {
            player.onStep(ticks, more);
        }
    }

    @Override
    public void serverEntityDelta(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        world.delta(nanos, entityId, deltaX, deltaY, deltaZ);
    }

    @Override
    public void serverEntityPosition(long nanos, int entityId, double x, double y, double z, boolean base,
                                     boolean onGround) {
        world.position(nanos, entityId, x, y, z, base);
    }

    @Override
    public void serverEntityPose(long nanos, int entityId, int pose) {
        if (entityId == selfEntityId) {
            if (modernSelf != null) {
                modernSelf.onPose(pose, latency.sentSequence());
            }
            return;
        }
        TrackedPlayer player = entities().get(entityId);
        if (player != null) {
            player.onPose(pose, latency.sentSequence());
        }
    }

    @Override
    public void serverEntityAttribute(long nanos, int entityId, int attribute, double value) {
        if (entityId == selfEntityId) {
            if (modernSelf != null) {
                modernSelf.onAttribute(attribute, value, latency.sentSequence());
            }
            return;
        }
        TrackedPlayer player = attribute == ATTRIBUTE_SCALE ? entities().get(entityId) : null;
        if (player != null) {
            player.onScale(value, latency.sentSequence());
        }
    }

    @Override
    public void serverVersion(long nanos, int protocol) {
        this.serverProtocol = protocol;
        modernSelf = protocol == Protocols.V1_8 ? null : new ModernSelf();
        turns = protocol == Protocols.V1_8 ? null : new ServerTurns();
    }

    /** Reach, scale and pose the server gives this client; null on a 1.8.8 server. */
    public ModernSelf modernSelf() {
        return modernSelf;
    }

    @Override
    public void serverTickRate(long nanos, float rate, boolean frozen) {
        if (tickRate == null) {
            tickRate = new TickRate();
        }
        tickRate.state(rate, frozen, latency.sentSequence());
    }

    @Override
    public void serverTickSteps(long nanos, int steps) {
        if (tickRate != null) {
            tickRate.step(steps, latency.sentSequence());
        }
    }

    /** How long this client's ticks take under the server's {@code /tick}; null when it never sent a tick rate. */
    public TickRate tickRate() {
        return tickRate;
    }

    @Override
    public void clientVersion(long nanos, int protocol) {
        this.protocol = protocol;
        respawns.versionNamed();
        if (!Protocols.putsBack(protocol)) {
            putBacks = null;
        } else if (putBacks == null) {
            putBacks = new PutBacks();
        }
        if (clientPackets > 0) {
            spans.versionChanged();
            if (Protocols.newerThan18(protocol)) {
                listeners.forget();
            }
        }
        self.setLegacyEye(legacyClient());
        attacks.attacker.setVersion(protocol, tickEnd, serverProtocol);
        charge.teleportAborts(Protocols.teleportAbortsDig(protocol));
        world.setVersion(protocol, serverProtocol);
    }

    @Override
    public void clientTickEnd(long nanos) {
        tickEnd = true;
        attacks.attacker.setVersion(protocol, true, serverProtocol);
    }

    @Override
    public void serverViaAttackSpeed(long nanos, float speed) {
        charge.viaAttackSpeed(speed);
    }

    @Override
    public void clientInput(long nanos, int flags) {
        keys.onInput(flags, respawns.pending(), protocol, self);
    }

    @Override
    public void clientViaSettings(long nanos, int settings) {
        viaSettings = settings & ViaSettings.ALL;
        viaSettingsReported = true;
    }

    /** Resolves the attacks that wait, aimed with this look, at a packet that does not end their tick. */
    private void resolveBeforeTickEnd(long nanos, float yaw, float pitch) {
        camera.latch();
        int skipped = 0;
        double skipAllowance = 0.0D;
        if (skipsTicks()) {
            // Not an anchor (it may not end a tick); the next flying packet counts this span again.
            skipped = spans.mostTicksSince(nanos, 0L);
            skipAllowance = spans.allowance(nanos);
            spans.coverSkippedTicks(skipped, skipAllowance);
        } else if (spans.hiddenTicks() > 0) {
            skipped = spans.hiddenTicks();
            skipAllowance = Double.POSITIVE_INFINITY;
            spans.coverHiddenTicks(skipped);
        }
        fireballs().beforePick(latency.ackedSequence(), skipped, skipAllowance);
        attacks.resolve(yaw, pitch, !skipsTicks() && skipped == 0);
    }

    @Override
    public void clientUseRotation(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        // The use comes from the tick's key handling, after its attacks and before its own movement packet, with the
        // tick's rotation: those attacks were aimed with it, whether or not a flying packet of its own follows.
        resolveBeforeTickEnd(nanos, yaw, pitch);
        uses.aimed(self, yaw, pitch);
        listeners.onUseRotation(nanos, yaw, pitch);
        if (!uses.onUse(self, protocol, yaw, pitch)) {
            return;
        }
        if (skipsTicks()) {
            // A tick without a flying packet of its own if it is one: it counts against the skip clocks.
            double allowance = spans.allowance(nanos);
            fireballs().optionalTick(allowance);
            world.optionalTick(allowance);
        } else {
            fireballs().optionalTick(Double.POSITIVE_INFINITY);
            world.optionalTick();
        }
    }

    /** A velocity, explosion or teleport may have moved the client since the last position it sent. */
    boolean pushMayBeUnseen() {
        return serverMotionSeq >= ackedAtLastPosition;
    }

    /** {@link #clientTickEnd} was reported: the translator ends each tick with a flying packet. */
    public boolean tickEndReported() {
        return tickEnd;
    }

    /**
     * Valid during {@link TickListener} callbacks: a client that ends every tick with a flying packet may have sent no
     * movement by itself, however long it stood still: it loads the world ({@link #loadingWorld}), looks through another
     * entity ({@code sendPosition}: {@code isControlledCamera}) or is dead (removed after 20 ticks). 1.8 clients send no
     * flying packet in these ticks.
     */
    public boolean tickEndAlone() {
        return tickEnd && (loadingWorld() || camera.cameraAwayThisTick() || possiblyDead(latency.ackedSequence()));
    }

    /**
     * With {@link #clientTickEnd}: ViaVersion counts a teleport's answer as the movement of the tick after it
     * ({@code MovementTracker.markMovementReceived}), so that tick has no flying packet if it ended where the client last
     * sent it was. A server that gets the tick end itself (1.21.2+) sees every tick.
     */
    public boolean answersHideTicks() {
        return !skipsTicks() && Protocols.sendsTickEnd(protocol) && !Protocols.sendsTickEnd(serverProtocol);
    }

    /** A tick may end without a flying packet ({@link Protocols#skipsTicks}): 1.9+ unless {@link #clientTickEnd}. */
    public boolean skipsTicks() {
        return Protocols.skipsTicks(protocol, tickEnd);
    }

    /** ViaVersion's options on this server ({@code ViaSettings}): its defaults unless {@link #viaSettingsReported}. */
    public int viaSettings() {
        return viaSettings;
    }

    /** {@link #clientViaSettings} was reported: ViaVersion on this server translates this client. */
    public boolean viaSettingsReported() {
        return viaSettingsReported;
    }

    @Override
    public void serverEntityFlags(long nanos, int entityId, int flags) {
        TrackedPlayer player = entities().get(entityId);
        if (player != null) {
            player.onFlags(flags, latency.sentSequence());
        }
    }

    /** The protocol the client joined with (47 = 1.8.x, 4/5 = 1.7 through ViaRewind). */
    public int protocol() {
        return protocol;
    }

    /**
     * The protocol of the server itself (47 = 1.8.8). Fixed for the session before its first packet; checks read it
     * when they are attached, never per packet ({@code docs/design/multi-server-version.md}).
     */
    public int serverProtocol() {
        return serverProtocol;
    }

    /**
     * A 1.7 client (protocol 4 or 5, translated by ViaRewind): 1.7.10 movement (step 0.5, 1.7 block shapes), no
     * {@code INTERACT_AT}, and digging and swinging while an item is in use.
     */
    public boolean legacyClient() {
        return protocol == 4 || protocol == 5;
    }

    /**
     * The acknowledged sequence of the server packets the client had handled when its current tick's
     * {@code getMouseOver} picked what its clicks hit. A 1.8.9 client handles packets at the start of a frame, before
     * its ticks: everything acknowledged so far. A 1.7.10 client runs {@code getMouseOver} first in {@code runTick}
     * and handles the tick's packets after it ({@code PlayerControllerMP.updateController}), before the clicks: only
     * what was acknowledged by the previous tick-ending flying packet. Valid until the tick's flying packet is handled.
     */
    public long pickAcked() {
        return legacyClient() ? serverRotations.ackedAtLastTick() : latency.ackedSequence();
    }

    /**
     * True for a 1.7 client whose own teleport answer ({@code C06}) arrived in this tick before an action that was
     * aimed with {@code getMouseOver}: {@code answersAtArrival} teleport answers when the action arrived. 1.7.10
     * handles the {@code S08} after the tick's {@code getMouseOver}, so the action aimed from the eye and rotation
     * before the teleport, which the client never reports.
     */
    boolean teleportedAfterPick(long answersAtArrival) {
        return legacyClient() && answersAtArrival != spans.answersAtTickEnd();
    }

    @Override
    public void serverSpawnMob(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ) {
        world.spawnMob(nanos, entityId, type, fixedX, fixedY, fixedZ);
    }

    @Override
    public void serverSpawnObject(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ, int speedX,
                                  int speedY, int speedZ) {
        world.spawnObject(nanos, entityId, type, fixedX, fixedY, fixedZ, speedX, speedY, speedZ,
                spans.skipClockFloor());
    }

    @Override
    public void serverSpawnHanging(long nanos, int entityId, int width, int height, int x, int y, int z, int facing) {
        world.spawnHanging(nanos, entityId, width, height, x, y, z, facing);
    }

    @Override
    public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
        // Not what a trace starts with (or'ed with CHUNK_ANSWERED): what it hangs there was written after the column.
        if (kind == CHUNK_LOAD || kind == CHUNK_UNLOAD) {
            world.hangings().onChunk(chunkX, chunkZ);
        }
    }

    @Override
    public void serverEntityRelativeMove(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        world.relativeMove(nanos, entityId, deltaX, deltaY, deltaZ);
    }

    @Override
    public void serverEntityRotation(long nanos, int entityId, boolean onGround) {
        world.rotation(nanos, entityId);
    }

    @Override
    public void serverEntityTeleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround) {
        world.teleport(nanos, entityId, fixedX, fixedY, fixedZ);
    }

    @Override
    public void serverDestroyEntities(long nanos, int[] entityIds) {
        for (int id : entityIds) {
            endRides(nanos, id);
            world.destroy(id);
        }
    }

    @Override
    public void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch, int relativeFlags) {
        serverMotionSeq = latency.sentSequence();
        // Every S08 sets the client's rotation (relative flags add to it, and setRotation wraps yaw to +-360).
        recordServerRotation();
        int flags = relativeFlags;
        if ((flags & RELATIVE_POSITION) != 0 && legacyClient()) {
            // 1.7.10's S08 has no relative axes: ViaRewind adds the last position the client sent, in a tick or an answer.
            x += (flags & 1) != 0 ? self.x() : 0.0D;
            y += (flags & 2) != 0 ? self.y() : 0.0D;
            z += (flags & 4) != 0 ? self.z() : 0.0D;
            flags &= ~RELATIVE_POSITION;
        }
        teleports.add(latency.sentSequence(), x, y, z, yaw, pitch, flags, serverMotions);
    }

    @Override
    public void serverTeleport(long nanos, int id, double x, double y, double z, double vx, double vy, double vz,
                               float yaw, float pitch, int relativeFlags) {
        serverMotionSeq = latency.sentSequence();
        recordServerRotation();
        if ((relativeFlags & RELATIVE_POSITION) != 0) {
            self.reset();
        }
        // Also a relative one: its id, not its position, tells the answer.
        teleports.addWithId(latency.sentSequence(), id, serverMotions);
    }

    @Override
    public void serverRotation(long nanos, float yaw, float pitch, int flags) {
        recordServerRotation();
        if (turns != null && (flags & ROTATION_LOOK_AT) == 0) {
            turns.add(latency.sentSequence(), (flags & RELATIVE_YAW) != 0 ? Float.NaN : yaw,
                    (flags & RELATIVE_PITCH) != 0 ? Float.NaN : pitch);
        }
    }

    @Override
    public void clientTeleportConfirm(long nanos, int id) {
        teleports.onConfirm(id);
    }

    @Override
    public void serverSelfDeath(long nanos) {
        // The first death packet counts (S19 or S1C, then S06); onDeath sets the motion.
        serverMotionSeq = latency.sentSequence();
        life.death(latency.sentSequence());
        listeners.onSelfDeath(nanos);
    }

    @Override
    public void serverSelfFlags(long nanos, int flags) {
        selfFlagsReported = true;
        hand.staleUse().onServerFlags(Math.max(0, flags));
        if (flags < 0) {
            return;
        }
        listeners.onServerSelfFlags(flags);
        if (Protocols.newerThan18(protocol)) {
            listeners.onServerUseFlag((flags & FLAG_USING_ITEM) != 0);
        }
    }

    /**
     * The stream reports the server's echoes of the own flag byte ({@link ConnectionEvents#serverSelfFlags}): live
     * from 2026-12-19 and in traces recorded since. Without it, an echo can only be guessed from the client packets
     * that may have changed the server's flags ({@link FlagListener}).
     */
    public boolean selfFlagsReported() {
        return selfFlagsReported;
    }

    @Override
    public void serverFishBite(long nanos) {
        listeners.onFishBite(nanos);
    }

    /** {@code S07} respawns (a new player entity), not counting joins. */
    public int respawnsOnly() {
        return life.respawnsOnly();
    }

    /** The own transaction written right before the last {@code S07}: answered after it once acknowledged past it. */
    public long lastRespawnSeq() {
        return life.lastRespawnSeq();
    }

    /** Respawns and join games written so far; a change means the client gets a new player (fresh food, 20). */
    public int respawns() {
        return life.respawns();
    }

    /**
     * The own transaction written right before the last join or respawn. Until the client answers a later one, its
     * packets may still come from the player entity before it (a proxy server switch, a respawn in flight).
     */
    public long newEntitySeq() {
        return life.newEntitySeq();
    }

    /** The client processed the last S07: what follows comes from its new player entity. */
    private void respawnProcessed() {
        teleports.respawnProcessed();
        if (modernSelf != null) {
            modernSelf.newPlayer();
        }
        respawns.processed();
    }

    /** Respawns the client has processed: a change means that its packets come from a new player entity. */
    public int newEntities() {
        return respawns.newEntities();
    }

    /**
     * The client may still load the world after a join or respawn and not tick its player ({@link
     * Protocols#worldLoadTicks}), while every tick end still becomes a flying packet: these prove nothing about the
     * player, which neither falls nor takes knockback. Over with the first movement of its own (a new player always
     * sends its position). Always false for a client whose tick ends are not reported, but for the first ticks after
     * the join, in which a proxy may still name its version.
     */
    public boolean loadingWorld() {
        return respawns.loadingWorld();
    }

    @Override
    public void serverRespawnKeeps(long nanos, int kept) {
        respawns.nextKeeps(kept);
    }

    @Override
    public void serverRespawn(long nanos) {
        long seq = latency.sentSequence();
        hand.newPlayerWritten();
        charge.newPlayer(seq);
        life.respawn(seq);
        border.respawn(seq);
        terrainClosedAt = teleports.answers() + teleports.pending() + 1L;
        window.serverClose(seq);
        serverMotionSeq = seq;
        // The client keeps its old world and player entity until it processes the S07: attacks in flight resolve
        // against the entities as it saw them, and its own state stays until a later answer proves the new entity.
        world.destroyAll();
        ridingResetSeq = seq;
        self.respawnWritten();
        if (tickRate != null) {
            tickRate.newWorld(seq);
        }
        if (modernSelf != null) {
            modernSelf.onRespawn(seq);
        }
        respawns.written();
        teleports.markRespawn();
        recordServerRotation();
        // Respawning gives the client a new player entity, which becomes the camera.
        camera.newPlayer();
        hand.useEnded(true);
    }

    @Override
    public void serverCamera(long nanos, int entityId) {
        camera.onServer(entityId);
    }

    @Override
    public void traceSelfState(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        self.restore(x, y, z, yaw, pitch, onGround);
        world.snapshotAt(nanos);
    }

    @Override
    public void traceEntityView(long nanos, int entityId, double minX, double minY, double minZ, double maxX,
                                double maxY, double maxZ) {
        TrackedPlayer entity = world.trackedEntity(entityId);
        if (entity != null) {
            entity.viewWithin(minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    @Override
    public void serverJoinGame(long nanos, int entityId) {
        hand.newPlayerWritten();
        charge.newPlayer(latency.sentSequence());
        fireballs().clear();
        respawns.joinWritten();
        life.join(latency.sentSequence());
        border.join(latency.sentSequence());
        terrainClosedAt = teleports.answers() + teleports.pending() + 1L;
        selfEntityId = entityId;
        world.unspawned().known(entityId);
        hand.newController();
        digs.newController();
        clicks.newController();
        camera.newPlayer();
        // A new player (rotation 0/0, reporting from 0, 0, 0). The session starts in PlayerJoinEvent, after JoinGame: an
        // S08 a spawn plugin wrote earlier in that event is applied (and answered) unseen, before any transaction the
        // session writes.
        recordServerRotation();
    }

    @Override
    public void serverAttachEntity(long nanos, int entityId, int vehicleId) {
        world.attach(entityId, vehicleId, attacks.riding);
        if (modernSelf != null && entityId == selfEntityId && vehicleId != -1) {
            // Boarding a boat turns the player to its bow (ClientPacketListener.handleSetEntityPassengersPacket).
            recordServerRotation();
        }
    }

    /**
     * The client takes {@code entityId} out of its world: {@code World.removeEntity} puts whoever rides it off it
     * ({@code riddenByEntity.mountEntity(null)}, as an {@code S1B} without a vehicle does) and it rides nothing itself.
     * A 1.8.8 server writes the rider nothing else when its vehicle dies or a plugin removes it: its
     * {@code World.updateEntities} only forgets the vehicle, and {@code EntityPlayerMP.mountEntity}, which writes the
     * {@code S1B}, never runs.
     */
    private void endRides(long nanos, int entityId) {
        for (int rider = riding().riderOf(entityId); rider != -1; rider = riding().riderOf(entityId)) {
            serverAttachEntity(nanos, rider, -1);
        }
        riding().onRemoved(entityId, latency.sentSequence(), pickAcked());
    }

    @Override
    public void serverGameMode(long nanos, int mode) {
        gameMode.onServerGameMode(mode, latency.sentSequence());
    }

    @Override
    public void serverEntityVelocity(long nanos, int entityId, int velX, int velY, int velZ) {
        if (selfEntityId == -1 || entityId != selfEntityId) {
            fireballs().onVelocity(entityId, velX, velY, velZ, latency.sentSequence());
            return;
        }
        serverMotionSeq = latency.sentSequence();
        serverMotionNanos = nanos;
        serverMotions++;
        // NetHandlerPlayClient.handleEntityVelocity: setVelocity(vel / 8000.0D); 1.21.9+ gets it rounded.
        double x = velX / 8000.0D;
        double y = velY / 8000.0D;
        double z = velZ / 8000.0D;
        if (Protocols.lowPrecisionVelocity(protocol)) {
            double scale = LowPrecisionVelocity.scale(x, y, z);
            x = LowPrecisionVelocity.component(x, scale);
            y = LowPrecisionVelocity.component(y, scale);
            z = LowPrecisionVelocity.component(z, scale);
        }
        listeners.onServerVelocity(x, y, z);
    }

    @Override
    public void serverExplosion(long nanos, float motionX, float motionY, float motionZ) {
        serverMotionSeq = latency.sentSequence();
        serverMotionNanos = nanos;
        serverMotions++;
        listeners.onServerExplosion(motionX, motionY, motionZ);
    }

    @Override
    public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
        if (selfEntityId != -1 && entityId == selfEntityId) {
            listeners.onServerEffect(effectId, amplifier);
        }
    }

    @Override
    public void serverMovementSpeed(long nanos, double base, long[] uuidMost, long[] uuidLeast, double[] amounts,
                                    int[] operations) {
        charge.ownAttributes(latency.sentSequence());
        moveProof.speedAttribute(IdleSkips.attributeValue(base, amounts, operations));
        listeners.onServerMovementSpeed(base, uuidMost, uuidLeast, amounts, operations);
    }

    @Override
    public void serverRemoveEntityEffect(long nanos, int entityId, int effectId) {
        if (selfEntityId != -1 && entityId == selfEntityId) {
            listeners.onServerEffect(effectId, -1);
        }
    }

    // ---- attack resolution -------------------------------------------------------------------------------------

    /** Attacks seen so far; the latest attack has this number ({@link AttackResult#serial}). */
    public long attackSerial() {
        return attacks.attackSerial();
    }

    /**
     * Every attack up to this {@link #attackSerial()} has been resolved (its {@link AttackListener}s have run) or
     * discarded (respawn, or more than 16 in one tick).
     */
    public long attacksSettledThrough() {
        return attacks.attacksSettledThrough();
    }

    /**
     * True if the client certainly rides nothing now: its own entity is known, every respawn and every attach or
     * dismount written for it has been processed (a transaction written after it was answered), and none left it
     * riding(). The client only mounts when an {@code S1B} names it, so its riding is a subset of the server's.
     */
    public boolean selfCertainlyNotRiding() {
        long acked = latency.ackedSequence();
        return selfEntityId != -1 && acked > ridingResetSeq && riding().certainlyOnFoot(selfEntityId, acked);
    }

    /**
     * True if the player may ride an entity on the client now, or left one and has not ended a tick since: its eye and
     * its last move are then not what its reported positions say.
     */
    public boolean selfPossiblyRiding() {
        return selfEntityId != -1 && riding().possiblyRiding(selfEntityId, latency.ackedSequence());
    }

    boolean anyRiding(int targetId) {
        long acked = pickAcked();
        return riding().possiblyRiding(targetId, acked)
                || (selfEntityId != -1 && riding().possiblyRiding(selfEntityId, acked));
    }

    // ---- server-set rotations ----------------------------------------------------------------------------------

    private void recordServerRotation() {
        serverRotations.record(latency.sentSequence());
    }

    // ---- accessors ---------------------------------------------------------------------------------------------

    @Override
    public void clientHeldItemChange(long nanos, int slot) {
        clientPackets++;
        charge.onHeldItemChange(slot);
        order.action(ActionOrder.ORDER_HELD_ITEM);
        hand.clientSlot(nanos, slot);
    }

    /** {@link WindowState#clickedItem()} when the click carried no item record (traces before 2026-11-23). */
    public static final int NO_ITEM = Integer.MIN_VALUE;

    @Override
    public void clientClickedItem(long nanos, int itemId) {
        window.clickedItem(itemId);
    }

    /** {@link WindowState#clickAction()} when the click carried no action record (traces before 2026-11-23). */
    public static final int NO_ACTION = Integer.MIN_VALUE;

    @Override
    public void clientClickAction(long nanos, int actionNumber) {
        window.clickAction(actionNumber);
    }

    @Override
    public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
        clientPackets++;
        charge.onWindowClick();
        // 1.13+ handle the screen's input while the frame polls its events, after its ticks: no tick's action.
        if (Protocols.windowClicksInTick(protocol)) {
            order.action(ActionOrder.ORDER_WINDOW_CLICK);
        }
        if (Protocols.translatorAnswersClicks(protocol)) {
            translatorAnswerDue = clientPackets;
            translatorAnswerWindow = windowId;
        }
        boolean movesHand = hand.movesHand(windowId, slot, button, mode);
        window.click(windowId, latency.ackedSequence(), movesHand);
        if (movesHand || hand.takesUsedStack(windowId, slot, button, mode, window.serverWindow())) {
            hand.ownStackChange();
        }
        listeners.onWindowClick(windowId, slot, button, mode, nanos);
        window.clickDispatched();
    }

    @Override
    public void clientCloseWindow(long nanos, int windowId) {
        clientPackets++;
        window.clientClose();
        clicks.translatorWindow(false);
        listeners.onWindowClose(false);
    }

    @Override
    public void clientStatus(long nanos, int action) {
        clientPackets++;
        if (action == STATUS_OPEN_INVENTORY) {
            // Minecraft.runTick sends C16 right before displayGuiScreen(new GuiInventory).
            window.openInventory(latency.ackedSequence());
            listeners.onOpenInventory(nanos);
        }
        listeners.onClientStatus(nanos, action);
    }

    @Override
    public void serverOpenWindow(long nanos, int windowId) {
        // Open on the client only once it processed the packet: proven by the first click.
        window.serverOpen(windowId);
        clicks.translatorWindow(true);
        listeners.onServerOpenWindow(windowId, nanos);
    }

    @Override
    public void serverCloseWindow(long nanos, int windowId) {
        window.serverClose(latency.sentSequence());
        clicks.translatorWindow(false);
        listeners.onWindowClose(true);
    }

    @Override
    public void serverHeldItemChange(long nanos, int slot) {
        charge.onServerHeldItemChange(slot, latency.sentSequence());
        hand.serverSlot(slot);
    }

    @Override
    public void traceItemUse(long nanos, int kind) {
        hand.nextUse(kind);
    }

    @Override
    public void traceUsedItem(long nanos, int itemId, int data) {
        hand.nextItem(itemId, data);
        if (itemId == ITEM_SPEAR && Protocols.picksWithItemRange(protocol)) {
            attacks.attacker.spear();
        }
    }

    @Override
    public void serverSetSlot(long nanos, int windowId, int slot) {
        charge.onSetSlot(windowId, slot, latency.sentSequence());
        hand.serverSetSlot(windowId, slot);
    }

    @Override
    public void serverSlotItem(long nanos, int windowId, int slot, int item) {
        charge.slotItem(windowId, slot, item);
    }

    @Override
    public void serverWindowItems(long nanos, int windowId) {
        charge.onWindowItems(windowId, latency.sentSequence());
        hand.useEnded(true);
    }

    /**
     * Valid during {@link TickListener} callbacks: the tick-ending flying packet carried a rotation ({@code C05} or
     * {@code C06}); {@code self().yaw()}/{@code pitch()} are then its values. Teleport answers are not ticks.
     */
    public boolean tickHadLook() {
        return tickHadLook;
    }

    /**
     * The tick's flying packet was a position-and-look at the position last sent with the onGround last sent, the shape
     * of a 1.17+ use rotation ({@link UseRotations}): if ViaVersion cancelled the use after it (a sword's main-hand use
     * while it blocks with a shield), it went on as a flying packet, and the client's own next one carries the same
     * rotation, because a use never moves {@code yRotLast}. Never for 1.8.9 or 1.9-1.16.
     */
    public boolean tickMaybeUse() {
        return tickMaybeUse;
    }

    /**
     * Valid during {@link TickListener} callbacks: the tick-ending flying packet carried neither a position nor a
     * rotation and left onGround as it was ({@code C03} with the same ground). A 1.8 client sends one in every idle
     * tick; a 1.9+ client only when its ground changes, 1.21.2+ also when it touches or leaves a wall. The idle packets
     * a translator writes for skipped ticks never get here ({@code idlePacket}).
     */
    public boolean tickStatusOnly() {
        return tickStatusOnly;
    }

    /**
     * ViaVersion runs on this server and its idle filler never reaches the checks: the server ticks an idle player
     * itself ({@code nms-player-ticking}), or no one does ({@code simulate-pt} off). Every flying packet is then the
     * client's own (or written for one of its uses). False if the filler may arrive, or if it is not known.
     */
    public boolean idleFillerHidden() {
        return viaSettingsReported && ((viaSettings & ViaSettings.NMS_PLAYER_TICKING) != 0
                || (viaSettings & ViaSettings.SIMULATE_PT) == 0);
    }

    public UUID uuid() {
        return uuid;
    }

    public String name() {
        return name;
    }

    public LatencyTracker latency() {
        return latency;
    }

    /** What the packets prove about a 1.9+ client's attack charge (meaningless for 1.8 and 1.7 clients). */
    public AttackCharge attackCharge() {
        return charge;
    }

    public SelfState self() {
        return self;
    }

    public EntityTracker entities() {
        return world.entities();
    }

    /** Mobs beyond the full model's cap ({@link MobHulls}). */
    public MobHulls mobHulls() {
        return world.mobHulls();
    }

    /** The fireballs this client shows ({@link Fireballs}). */
    public Fireballs fireballs() {
        return world.fireballs();
    }

    /** Paintings and item frames of the client's world. */
    public Hangings hangings() {
        return world.hangings();
    }

    /** Mobs this client knows about (see {@link MobSizes}); separate from the players in {@link #entities()}. */
    public EntityTracker mobs() {
        return world.mobs();
    }

    /** The slot and stack in hand, and the item in use. */
    public HeldItem hand() {
        return hand;
    }

    /** Its open window and clicks in it. */
    public WindowState window() {
        return window;
    }

    /** The block it digs. */
    public DigState digs() {
        return digs;
    }

    /** Its arm swings, clicks and attacks. */
    public Clicks clicks() {
        return clicks;
    }

    /** The movement keys a 1.21.2+ client reports. */
    public KeyInput keys() {
        return keys;
    }

    /** How many ticks it ran between its flying packets. */
    public TickSpans spans() {
        return spans;
    }

    /** The flying packets it sent for item uses. */
    public UseTicks uses() {
        return uses;
    }

    /** The order of its packets within a tick. */
    public ActionOrder order() {
        return order;
    }

    /** Whether it may fly. */
    public Abilities abilities() {
        return abilities;
    }

    /** The entity it looks through. */
    public CameraView camera() {
        return camera;
    }

    /** This tick's hits on fireballs(). */
    public FireballHits fireballHits() {
        return fireballHits;
    }

    /** Where the client may have been put back; null for one that never is. */
    PutBacks putBacks() {
        return putBacks;
    }

    public GameModeTracker gameMode() {
        return gameMode;
    }

    /** The client's world border per tick ({@link ClientBorder#at} on the main thread). */
    public ClientBorder border() {
        return border;
    }

    @Override
    public void serverWorldBorder(long nanos, int action, double centerX, double centerZ, double oldDiameter,
            double newDiameter, long lerpMillis, int worldSize) {
        border.border(action, centerX, centerZ, oldDiameter, newDiameter, lerpMillis, worldSize,
                latency.sentSequence(), nanos);
    }

    /**
     * Sequence written before the last packet with which the server moved this player (velocity, explosion, teleport,
     * respawn); the client has applied it once {@code latency().ackedSequence()} reached it.
     */
    public long serverMotionSeq() {
        return serverMotionSeq;
    }

    /**
     * When the velocity or explosion being dispatched (the last one) was written. Network thread (the writer), like
     * the listeners that read it.
     */
    public long serverMotionNanos() {
        return serverMotionNanos;
    }

    /**
     * True if the client is certainly dead now: it answered a transaction written after its death packet ({@code S06}
     * health 0 or {@code S19} status 3, both set the health to 0 on the client) and has not answered the one written
     * just before its respawn ({@code S07}), so it processed the death and not yet the respawn.
     */
    public boolean certainlyDead() {
        return life.certainlyDead(latency.ackedSequence());
    }

    /**
     * True if the client may be dead at {@code acked} ({@code latency().ackedSequence()}): from the acknowledgement of
     * the transaction before its death packet until one after its respawn. A dead client moves by the motion
     * {@code EntityPlayer.onDeath} set, with no input and a 0.2 box, which no movement check models; it cannot attack.
     */
    public boolean possiblyDead(long acked) {
        return life.possiblyDead(acked);
    }

    public RidingTracker riding() {
        return world.riding();
    }

    /** This player's own entity id, or -1 before {@code S01 JoinGame}. */
    public int selfEntityId() {
        return selfEntityId;
    }

    /** {@link #answersStalled}: own transactions unanswered this long beyond the floor make every hit impossible. */
    public static final long ANSWER_STALL_NANOS = 1_000_000_000L;

    /**
     * True if the oldest own transaction has waited more than {@link #ANSWER_STALL_NANOS} beyond the floor round
     * trip (or beyond nothing, once no answer is left to give a floor). A client that stops answering keeps every
     * teleport pending, so its attacks have no known attacker state and cannot be judged; it also aims at a world it
     * stopped acknowledging. A legit downlink frozen that long loses the hit (its view is a second old anyway).
     */
    public boolean answersStalled(long nanos) {
        long floor = latency.floorNanos(nanos);
        return latency.oldestPendingAgeNanos(nanos) > ANSWER_STALL_NANOS + Math.max(0L, floor);
    }

    /**
     * How far beyond {@code floor} this player's answers come while not fighting ({@link CalmJitter#allowanceNanos}), or
     * -1 while fewer than 10 of the last 60 seconds were calm. Network thread.
     */
    public long calmAllowanceNanos(long nanos, long floor) {
        return attacks.held.calmAllowanceNanos(nanos, floor);
    }

    /**
     * How far the latest right click on an entity lay beyond the entity reach when it arrived (positive = impossible),
     * or NaN when it could not be judged. Set before the interact listeners run.
     */
    public double lastInteractExcess() {
        return lastInteractExcess;
    }

    /**
     * During {@link InteractListener#onInteract}: whether this right click's hit point was queued, so its geometry (and
     * its {@link #lastInteractExcess}) reaches {@link InteractListener#onHitPoint} at the end of its tick.
     */
    public boolean lastInteractQueued() {
        return lastInteractQueued;
    }

    /**
     * For the attack just received ({@link #clientAttack}): blocks by which even the nearest point of the target's
     * hitbox is beyond reach, or NaN if it cannot be judged. Positive means no legitimate client could have hit.
     */
    public double lastAttackPointExcess() {
        return lastAttackPointExcess;
    }

    /** Attacks dropped because more than 16 arrived in one client tick (a client that skips ticks has them judged). */
    public long droppedAttacks() {
        return attacks.droppedAttacks();
    }

    /** Attacks of a tick-skipping client judged on arrival, beyond what its span holds ({@code UNAIMED}). */
    public long unaimedAttacks() {
        return attacks.unaimedAttacks();
    }

    /**
     * A time the client's tick now arriving cannot have run before: when the server wrote the transaction the client
     * answered last (the same TCP stream, so the answer came first), or the smallest long before any answer.
     */
    public long clientClock() {
        return latency.ackedSequence() == 0 ? Long.MIN_VALUE : latency.lastAckNanos() - latency.lastRttNanos();
    }

    /** Teleport answers matched so far: each is a frame-start packet, sent from the client's packet handler. */
    public long teleportAnswers() {
        return teleports.answers();
    }

    /**
     * The times something other than its own move placed the client: {@link #teleportAnswers} and the ticks that fit a
     * client put back out of a block ({@link PutBacks}).
     */
    public long placements() {
        return teleports.answers() + (putBacks == null ? 0L : putBacks.count());
    }

    /** During {@link TickListener} callbacks: where the client may have been put back before this tick, or null. */
    public PutBacks putBack() {
        return putBacks != null && putBacks.possible() ? putBacks : null;
    }

    /**
     * During {@link TickListener} callbacks: the axes ({@link #RELATIVE_POSITION} bits) whose motion every teleport
     * answered since the last tick left alone, relative ones ({@code handlePlayerPosLook} clears the motion of an
     * absolute axis only). All of them if none was answered.
     */
    public int teleportAnswerKeeps() {
        return teleports.answerKeeps();
    }

    /** During {@link TickListener} callbacks: the tick's packet may have been the last teleport's answer instead. */
    public boolean maybeTeleportAnswer() {
        return teleports.maybeAnswer();
    }

    /**
     * During {@link TickListener} and {@link IdlePacketListener} callbacks after an answer: {@code ClientTick#resetDoubt}.
     */
    public int teleportAnswerDoubt() {
        return teleports.answerDoubt();
    }

    /**
     * Own velocities ({@link #serverMotions}) written before the teleport answered last: the client handled them before
     * it.
     */
    public long teleportAnswerMotions() {
        return teleports.answerMotions();
    }

    /** Own velocities written before the last answered teleport with an absolute x: it cleared what they set of it. */
    public long teleportClearedX() {
        return teleports.clearedX();
    }

    public long teleportClearedY() {
        return teleports.clearedY();
    }

    public long teleportClearedZ() {
        return teleports.clearedZ();
    }

    /**
     * Own velocities written before the first teleport the client has not answered ({@link Long#MAX_VALUE} with none):
     * it handles its packets in order, so none written later has reached it.
     */
    public long pendingTeleportMotions() {
        return teleports.pendingMotions();
    }

    /** Teleports given up without an answer matched to them: where the client went, and when, is not known. */
    public long lostTeleports() {
        return teleports.lost();
    }

    /** Own velocities written so far ({@code S12} for this player, {@code S27}), counted before the listeners run. */
    public long serverMotions() {
        return serverMotions;
    }

    /**
     * Movement packets so far that the client sent from its packet handler instead of a tick: its answers to teleports
     * and, on a modern server, to rotations ({@link #serverRotation}).
     */
    public long packetAnswers() {
        return turns == null ? teleports.answers() : teleports.answers() + turns.answers();
    }

    /** x of the last teleport answer; see {@link #teleportAnswers()}. */
    public double teleportAnswerX() {
        return teleports.answerX();
    }

    public double teleportAnswerY() {
        return teleports.answerY();
    }

    public double teleportAnswerZ() {
        return teleports.answerZ();
    }

    /**
     * Valid during {@link TickListener} callbacks: true if the client may have applied a server-set rotation (an S08
     * of any kind, or a respawn) since the previous tick-ending flying packet, so this tick's rotation change need not
     * come from the mouse.
     */
    public boolean rotationForcedThisTick() {
        return serverRotations.forcedThisTick();
    }

    /**
     * Valid during attack and {@link TickListener} callbacks: true if the client may have rendered through another
     * entity (S43) since the previous tick-ending flying packet. Such a span can hold many ticks without flying
     * packets, and its clicks aim from the other entity's eyes.
     */
    @Override
    public void statusPing(long nanos, long rttNanos, long ageNanos) {
        if (rttNanos > 0) {
            statusRttNanos = rttNanos;
        }
    }

    @Override
    public void joinPing(long nanos, long rttNanos) {
        if (rttNanos > 0) {
            joinRttNanos = rttNanos;
        }
    }

    /** PingSpoofF: the keep-alive round trip before JoinGame, or -1. */
    public long joinRttNanos() {
        return joinRttNanos;
    }

    /** PingSpoofE: the server-list round trip measured before the join, or -1. */
    public long statusRttNanos() {
        return statusRttNanos;
    }

    @Override
    public void clientAbilities(long nanos, int flags) {
        clientPackets++;
        abilities.onClient(flags);
        listeners.onClientAbilities(flags);
    }

    @Override
    public void serverAbilities(long nanos, int flags, float flySpeed, float walkSpeed) {
        abilities.onServer(flags);
        listeners.onServerAbilities(flags, flySpeed);
    }

    /**
     * Asks whether the next tick's left click, if it has one without a dig, was made while the tick's mouse-over
     * certainly held player {@code entityId} ({@link #clickPickedProbe}); -1 stops asking. A vanilla client then sends
     * {@code C02} on it with the swing. Costs one geometry test per such click.
     */
    public void probePick(int entityId) {
        pickProbe = entityId;
    }

    /**
     * Valid during {@link TickListener} callbacks: this tick had a left click without a dig, and every legitimate look of
     * the tick entered the probed player's box within 3.0 ({@link #probePick}; never with an omitted position, a
     * teleport, riding, spectator or another camera).
     */
    public boolean clickPickedProbe() {
        return clickPickedProbe;
    }

    /**
     * The most the client's eye can be from {@code target}'s box where both stand now, over its eye heights, its
     * release's pick border and every candidate of the target; the target must not be degraded.
     */
    public double maxPointDistance(TrackedPlayer target) {
        return attacks.bounds.maxPointDistance(target);
    }

    /** Teleports the client processed without the exact vanilla answer (a protocol anomaly). */
    public long unansweredTeleports() {
        return turns == null ? teleports.unanswered() : teleports.unanswered() + turns.unanswered();
    }

    /** Teleport ids the client confirmed that no pending teleport has (a vanilla client confirms each one once). */
    public long unknownTeleportConfirms() {
        return teleports.unknownConfirms();
    }

    /**
     * Of {@link #unansweredTeleports()}: those in a burst of setbacks to the place the client had already answered, lost
     * together with transaction answers ({@link #setbackBurstLost()}).
     */
    public long unansweredTeleportsInLostBurst() {
        return teleports.unansweredAfterSkip();
    }

    /**
     * In {@link TransactionListener#onTransactionAnomaly}: the skipped stretch held a burst of five or more setbacks to the
     * place the client had already answered (seen on a legit player stuck in a block).
     */
    public boolean setbackBurstLost() {
        return teleports.burstLost(latency.ackedSequence());
    }

    /**
     * True while the client may show its terrain screen ({@code GuiDownloadTerrain}): opened by JoinGame and by a
     * Respawn into another dimension, closed by {@code handlePlayerPosLook} when it handles the first S08 after it (the
     * answer to that S08 comes from the same handler). While it is open, 1.8.9 and 1.7.10 send a {@code C00} with id 0
     * every 20 ticks ({@code updateScreen}), an id the server never wrote.
     */
    public boolean terrainScreenMayBeOpen() {
        return teleports.answers() < terrainClosedAt;
    }

    /** Teleports sent but not yet answered by the client. */
    public int pendingTeleports() {
        return teleports.pending();
    }

    /** The own transaction written before the oldest teleport the client has not answered (-1: none). */
    long oldestTeleportSeq() {
        return teleports.oldestSeq();
    }
}
