package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.latency.LatencyTracker;

/**
 * What a check can listen to: one interface per kind of event. A check implements the ones it needs and is wired by
 * {@link PlayerContext#addListeners}. Called on the connection's network thread, after the context has applied the
 * packet.
 */
public interface PlayerEvents {

    /** World actions a 1.8.9 client cannot make while a screen is open; see {@link WindowState#worldAction()}. */
    int WORLD_ATTACK = 1;
    int WORLD_SWING = 2;
    int WORLD_DIG = 3;
    int WORLD_USE = 4;
    /**
     * A right click on an entity ({@code C02} INTERACT/INTERACT_AT); only reported by
     * {@link ActionOrder#deadActionThisTick()}.
     */
    int WORLD_INTERACT = 5;

    interface TickListener {
        void onClientTick(PlayerContext player, long nanos);
    }

    /**
     * Receives every answer to an own transaction that advanced the acknowledged sequence, with that sequence and its
     * round trip. Called after {@link LatencyTracker} has updated, so {@code latency().ackedSequence() == sequence}.
     */
    interface TransactionListener {
        void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos);

        /**
         * An answer a vanilla client never gives: {@code skipped} pending transactions passed over, or
         * {@link LatencyTracker#UNKNOWN_ANSWER} for an answer to none that is pending. Called before
         * {@link #onTransactionAck} for the same answer.
         */
        default void onTransactionAnomaly(PlayerContext player, int skipped, short actionId, long nanos) {
        }

        /**
         * A {@code C0F} the 1.8.9 client never sends, whatever its timing: one of the {@code ANSWER_*} kinds. The
         * client answers only an {@code S32} that was not accepted, for window 0 or its open window, and always
         * with {@code accepted = true} ({@code NetHandlerPlayClient.handleConfirmTransaction}).
         */
        default void onImpossibleAnswer(PlayerContext player, int kind, int windowId, short actionId, long nanos) {
        }
    }

    /** {@link TransactionListener#onImpossibleAnswer}: answered an own canary ({@code S32} with accepted = true). */
    int ANSWER_CANARY = 1;
    /** {@link TransactionListener#onImpossibleAnswer}: an answer with {@code accepted = false}. */
    int ANSWER_NOT_ACCEPTED = 2;
    /** {@link TransactionListener#onImpossibleAnswer}: answered a server transaction it was never asked to answer. */
    int ANSWER_UNASKED = 3;

    /**
     * Receives every {@code S15-S18} move and {@code S18} teleport of a tracked player, on the thread that writes it,
     * after the tracker has applied it ({@code entities().get(entityId).serverX()} is the new position).
     * {@code seqBefore} is the last own transaction written before the packet.
     */
    interface EntityMoveListener {
        void onEntityMove(PlayerContext player, int entityId, long seqBefore, long nanos);
    }

    /**
     * Receives every answer to a keep-alive the server wrote (its own or the anti-cheat's probes), with its round trip.
     * The 1.8.9 client answers keep-alives on its network thread, not in a game frame.
     */
    interface KeepAliveListener {
        void onKeepAliveAck(PlayerContext player, long rttNanos, long nanos);

        /** A keep-alive answer whose id matches no pending keep-alive. */
        default void onUnknownKeepAlive(PlayerContext player, long id, long nanos) {
        }

        /**
         * A keep-alive is still unanswered although the client answered {@code later} transactions written after it
         * (see {@link LatencyTracker#ignoredKeepAlive()}).
         */
        default void onIgnoredKeepAlive(PlayerContext player, long later, long nanos) {
        }
    }

    /**
     * Receives what the server sets on this player's own motion, on the network thread when the packet is written
     * ({@code latency().sentSequence()} is the transaction written before it). Packets for other entities and those
     * that arrive before {@code S01 JoinGame} are not passed on.
     */
    interface MotionListener {
        /** {@code S12} for this player: the client replaces its motion with {@code x, y, z} (blocks per tick). */
        default void onServerVelocity(PlayerContext player, double x, double y, double z) {
        }

        /** {@code S27}: the client adds {@code x, y, z} to its motion. */
        default void onServerExplosion(PlayerContext player, double x, double y, double z) {
        }

        /** {@code S1D}/{@code S1E} for this player; {@code amplifier} is -1 when the effect is removed. */
        default void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        }

        /**
         * {@code S20} for this player's movement speed: the client replaces the attribute's base and all its
         * modifiers with these (see {@link ConnectionEvents#serverMovementSpeed}). The arrays are the caller's.
         */
        default void onServerMovementSpeed(PlayerContext player, double base, long[] uuidMost, long[] uuidLeast,
                                           double[] amounts, int[] operations) {
        }

        /**
         * {@code S39} for this player: the client sets {@code isFlying} (flag 2) and the fly speed when it processes
         * it ({@code NetHandlerPlayClient.handlePlayerAbilities}); {@code latency().sentSequence()} is the transaction
         * written before it.
         */
        default void onServerAbilities(PlayerContext player, int flags, float flySpeed) {
        }

        /**
         * {@code C13}: the client started (flag 2) or stopped flying in the tick whose flying packet comes next
         * ({@code EntityPlayerSP.sendPlayerAbilities}: a double jump before the move, a landing after it).
         */
        default void onClientAbilities(PlayerContext player, int flags) {
        }

        /**
         * {@code S1C} for this player's flag byte ({@link ConnectionEvents#serverSelfFlags}): the client overwrites its
         * sprint flag with bit 8 when it processes it; {@code latency().sentSequence()} is the transaction written
         * before it.
         */
        default void onServerSelfFlags(PlayerContext player, int flags) {
        }
    }

    /**
     * Receives every client packet after which the server may change this player's own entity flags (sneaking,
     * sprinting, using an item), on arrival: {@code latency().sentSequence()} is the transaction written before it.
     * The server echoes a changed flag byte to the player itself ({@code S1C}, {@code sendToTrackingAndSelf}), which
     * overwrites the client's own sprint flag with the server's. An attack counts too: a sprinting hit that deals
     * damage makes the server stop the player's sprint itself ({@code EntityHuman.attack}).
     */
    interface FlagListener {
        /** {@code target}: the attacked entity for {@link FlagCause#ATTACK}, otherwise -1. */
        void onFlagPacket(PlayerContext player, FlagCause cause, int target);
    }

    /** What may have changed the server's flags; see {@link FlagListener}. */
    enum FlagCause {
        ATTACK, START_SPRINTING, STOP_SPRINTING, SNEAKING, USE_ITEM, RELEASE_ITEM, HELD_ITEM
    }

    /**
     * Receives the start and possible end of the client's item use (sword block, bow, food, potion), on arrival. The
     * 1.8.9 client starts using its item in the tick it sends {@code C08} with face 255, and stops when it sends
     * {@code C07 RELEASE_USE_ITEM} or {@code C09}, drops the item, or the stack in its hand is replaced by the server
     * ({@code EntityPlayer.onUpdate} compares the stack by identity). Food, potions and milk also stop when the server
     * says they are finished ({@code S19} status 9), which is not reported here.
     */
    interface ItemUseListener {
        /** {@code C08} with face 255; {@code kind} is one of {@link ConnectionEvents#USE_UNKNOWN} ... USE_UNCLEAR. */
        void onItemUse(PlayerContext player, int kind);

        /** As above with the packet's arrival time, for a check that measures time. */
        default void onItemUse(PlayerContext player, int kind, long nanos) {
            onItemUse(player, kind);
        }

        /**
         * The client stops, or may have stopped, using its item. {@code fromServer}: a server packet that the client
         * processes later ({@code latency().sentSequence()} is the transaction written before it), so an item use that
         * arrives before the client answered the next transaction may still be ended by it.
         */
        default void onItemUseEnd(PlayerContext player, boolean fromServer) {
        }

        /**
         * A server packet changed a stack that may be the one in hand: a slot of another window (which holds the hotbar
         * at indices of its own), or of the hotbar while the slot in hand is not known. The use may go on after it.
         */
        default void onItemUseMayEnd(PlayerContext player) {
            onItemUseEnd(player, true);
        }

        /**
         * The use the last end stopped may go on after all: the client is back in the slot an {@code S09} took it from.
         */
        default void onItemUseMayGoOn(PlayerContext player) {
        }

        /**
         * The server wrote an {@code S09}, also one to the slot in hand. Until the client has processed it, a switch of
         * the client's own may stop the use without a {@code C09}: the {@code S09} takes it back before it reports the
         * slot.
         */
        default void onServerSlot(PlayerContext player) {
        }

        /**
         * 1.9+ clients: the server's flag byte for the player itself ({@code S1C}), {@code using} its bit 0x10.
         * ViaVersion turns the bit into the client's hand state ({@code EntityPacketRewriter1_9.handleEntityData}), and
         * the client starts or stops its item use by it ({@code LocalPlayer.onSyncedDataUpdated}, 1.9-1.21.11) when it
         * processes the packet, whatever its keys say: the byte of a release may stop the next use, and the byte of a
         * tap shorter than the round trip starts a use after its release. Checks that follow the client's use (not the
         * server's) need it.
         */
        default void onServerUseFlag(PlayerContext player, boolean using) {
        }

        /**
         * 1.9+ clients: the client changed its stacks itself, by a drop or a window click that may move the stack in
         * use (1.8.9 waits for the server), so it may be gone.
         */
        default void onOwnStackChange(PlayerContext player) {
        }
    }

    /**
     * Receives the player's {@code C07} packets and the platform's {@link PlayerContext#digTarget} records, on arrival.
     */
    interface DigListener {
        /** {@code action} is the raw {@code C07} status ({@code DIG_*} constants). */
        void onDig(PlayerContext player, int action, long nanos);

        /** See {@link ConnectionEvents#digTarget}; follows the START or FINISH it describes. */
        default void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        }
    }

    /**
     * Receives the player's {@code C08} packets that target a block (face not
     * {@link ConnectionEvents#PLACE_FACE_USE_ITEM}) and the platform's {@link PlayerContext#placeTarget} records, on
     * arrival.
     */
    interface PlaceListener {
        /** A {@code C08} with a block face: one {@code rightClickMouse()} on a block (place or activate). */
        void onBlockPlace(PlayerContext player, int face, long nanos);

        /** See {@link ConnectionEvents#placeTarget}; follows the {@code C08} it describes. */
        default void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        }
    }

    /**
     * Receives the bites on this player's own fishing hook ({@link ConnectionEvents#serverFishBite}), on the network
     * thread when the splash is written: {@code latency().sentSequence()} is the transaction written before it.
     */
    interface FishListener {
        void onFishBite(PlayerContext player, long nanos);
    }

    /**
     * Receives the rotation a 1.17+ client's use-item packet aims with ({@link ConnectionEvents#clientUseRotation}).
     */
    interface UseRotationListener {
        /**
         * Before the use it was written for; {@link PlayerContext#self()} still holds the last flying packet's
         * rotation.
         */
        void onUseRotation(PlayerContext player, long nanos, float yaw, float pitch);
    }

    /**
     * Receives the status-only packets a client that skips idle ticks ({@link PlayerContext#skipsTicks}) sends in no
     * tick of its own: onGround as it was, so ViaVersion wrote it for a skipped tick (its idle filler, on its own 50 ms
     * clock), or a client that no vanilla one is. The server runs a player tick for each.
     */
    interface IdlePacketListener {
        void onIdlePacket(PlayerContext player, long nanos, boolean onGround);
    }

    /**
     * Receives container windows the server opens and closes and the player's window clicks, on the network thread.
     * For {@link #onServerOpenWindow} {@code latency().sentSequence()} is the transaction written before the
     * {@code S2D}.
     */
    interface WindowListener {
        /** {@code S2D OpenWindow}. */
        default void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        }

        /** {@code C0E ClickWindow}, raw 1.8 values. */
        void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos);

        /** {@code C0D} from the client or {@code S2E} from the server: the window is gone. */
        default void onWindowClose(PlayerContext player, boolean fromServer) {
        }

        /** {@code C16} open inventory: the client opens its own inventory (window 0) in this tick. */
        default void onOpenInventory(PlayerContext player, long nanos) {
        }
    }

    /** Receives {@link ConnectionEvents#serverHealth} on the network thread when the {@code S06} is written. */
    interface HealthListener {
        void onHealth(PlayerContext player, float health, int food, long nanos);
    }

    /**
     * Receives {@link ConnectionEvents#serverSelfDeath} on the network thread: {@code S19} status 3, own {@code S1C}
     * health 0 or {@code S06} health 0 for this player, each when written. The tracker's {@code S1C} goes out with the
     * world tick, the {@code S06} at the player's next health sync, up to a server tick later.
     */
    interface DeathListener {
        void onSelfDeath(PlayerContext player, long nanos);
    }

    /**
     * Receives every {@code C06} that answers an {@code S08} on the network thread, before the teleport leaves the
     * queue. {@code judged}: the S08 set at least one axis absolutely and its rotations are known; {@code matched}: the
     * answer carries one of them (1.8.9 answers from the packet handler with exactly the rotation it just set).
     */
    interface TeleportAnswerListener {
        void onTeleportAnswer(PlayerContext player, long nanos, boolean judged, boolean matched, float yaw, float pitch,
                              float expectedYaw, float expectedPitch, int relativeFlags);
    }

    /** Receives every {@code C16 ClientStatus} action on the network thread, after the context applied it. */
    interface StatusListener {
        void onClientStatus(PlayerContext player, long nanos, int action);
    }

    /**
     * Receives every right click on an entity ({@code C02} INTERACT and INTERACT_AT) on the network thread, on arrival.
     * {@link PlayerContext#clientPackets()} already counts it.
     */
    interface InteractListener {
        void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z);

        /**
         * A right click on a player with a hit point ({@code INTERACT_AT}), judged at the end of its client tick (the
         * flying packet that carries the rotation it was aimed with), before entities move.
         */
        default void onHitPoint(PlayerContext player, com.rajozost.anticheat.core.combat.HitPointResult result) {
        }
    }

    /** Receives the left clicks of a 1.9+ client on arrival, with their time: an attack, and a swing for one. */
    interface LeftClickListener {
        void onAttackClick(PlayerContext player, int entityId, long nanos);

        /** A swing no placed block, used item or dig explains: of an attack before it, or a click on nothing. */
        default void onSwingClick(PlayerContext player, long nanos) {
        }
    }

    /**
     * End crystals the server spawns and removes for a 1.9+ client, on the network thread when the packet is written:
     * {@code latency().sentSequence()} is the transaction written before it. Position in 1/32 blocks.
     */
    interface CrystalListener {
        void onCrystalSpawn(PlayerContext player, int entityId, int fixedX, int fixedY, int fixedZ);

        default void onCrystalDestroy(PlayerContext player, int entityId) {
        }
    }

    /** Receives the exact right clicks on blocks and the numbers of the block predictions, on a modern server. */
    interface BlockClickListener {
        /** {@link ConnectionEvents#clientClickPoint}, before the click reaches any other listener. */
        void onClickPoint(PlayerContext player, boolean offHand, int x, int y, int z, int face, float cursorX,
                          float cursorY, float cursorZ, long nanos);

        void onBlockSequence(PlayerContext player, int sequence, long nanos);
    }

    /**
     * Receives the player's totem pops, its swap key ({@link ConnectionEvents#OFFHAND_SWAP}) and the slot changes that
     * take a totem in hand, on a modern server.
     */
    interface OffhandListener {
        /** Written after transaction {@code latency().sentSequence()}. */
        void onTotemPop(PlayerContext player, long nanos);

        void onOffhandSwap(PlayerContext player, long nanos);

        void onTotemHeld(PlayerContext player, long nanos);
    }

    /** Raw packet fields ({@link ConnectionEvents#clientRawFields}) and attacks on players the client has removed. */
    interface PacketFieldListener {
        void onRawFields(PlayerContext player, int kind, int a, int b, int c, int d, int e, long nanos);

        /** An attack ({@code attack}) or right click on a player whose destroy ({@code S13}) the client processed. */
        default void onRemovedTarget(PlayerContext player, int entityId, boolean attack, long nanos) {
        }

        /**
         * A 1.9+ client clicked an entity it had not been sent: the spawn is written only now ({@code spawnWritten}
         * false when the click arrived), or was written but certainly not processed ({@code true}).
         */
        default void onUnspawnedTarget(PlayerContext player, int entityId, boolean spawnWritten, long nanos) {
        }
    }

    /** Receives the riding packets ({@code C0C} every riding tick, {@code C0B} riding jumps) on the network thread. */
    interface VehicleListener {
        void onSteerVehicle(PlayerContext player, long nanos, float strafe, float forward, boolean jump,
                            boolean unmount);

        void onRidingJump(PlayerContext player, long nanos, int boost);

        /** {@code C0B OPEN_INVENTORY}: the inventory key while riding a horse. */
        default void onHorseInventory(PlayerContext player, long nanos) {
        }
    }
}
