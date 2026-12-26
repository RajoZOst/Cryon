package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.PlayerEvents.CrystalListener;
import com.rajozost.anticheat.core.PlayerEvents.DeathListener;
import com.rajozost.anticheat.core.PlayerEvents.DigListener;
import com.rajozost.anticheat.core.PlayerEvents.EntityMoveListener;
import com.rajozost.anticheat.core.PlayerEvents.FishListener;
import com.rajozost.anticheat.core.PlayerEvents.FlagListener;
import com.rajozost.anticheat.core.PlayerEvents.HealthListener;
import com.rajozost.anticheat.core.PlayerEvents.IdlePacketListener;
import com.rajozost.anticheat.core.PlayerEvents.InteractListener;
import com.rajozost.anticheat.core.PlayerEvents.ItemUseListener;
import com.rajozost.anticheat.core.PlayerEvents.KeepAliveListener;
import com.rajozost.anticheat.core.PlayerEvents.BlockClickListener;
import com.rajozost.anticheat.core.PlayerEvents.LeftClickListener;
import com.rajozost.anticheat.core.PlayerEvents.MotionListener;
import com.rajozost.anticheat.core.PlayerEvents.PacketFieldListener;
import com.rajozost.anticheat.core.PlayerEvents.PlaceListener;
import com.rajozost.anticheat.core.PlayerEvents.OffhandListener;
import com.rajozost.anticheat.core.PlayerEvents.StatusListener;
import com.rajozost.anticheat.core.PlayerEvents.TeleportAnswerListener;
import com.rajozost.anticheat.core.PlayerEvents.TickListener;
import com.rajozost.anticheat.core.PlayerEvents.TransactionListener;
import com.rajozost.anticheat.core.PlayerEvents.UseRotationListener;
import com.rajozost.anticheat.core.PlayerEvents.VehicleListener;
import com.rajozost.anticheat.core.PlayerEvents.WindowListener;
import com.rajozost.anticheat.core.PlayerEvents.FlagCause;
import com.rajozost.anticheat.core.check.RuleSource;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.HitPointResult;
import com.rajozost.anticheat.core.perf.Perf;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

/**
 * The listener lists of one {@link PlayerContext}, one per listener interface, each in registration order, and a method
 * per event that calls them all. One that throws is reported ({@link ListenerFailures}) and does not stop the others.
 */
final class ContextListeners {

    private final PlayerContext player;
    private long flagNanos;
    /** Every list below; before them, since each adds itself. */
    private final List<Listeners<?>> all = new ArrayList<>(32);

    final CopyOnWriteArrayList<AttackListener> attack = list(AttackListener.class);
    final CopyOnWriteArrayList<TickListener> tick = list(TickListener.class);
    final CopyOnWriteArrayList<TransactionListener> transaction = list(TransactionListener.class);
    final CopyOnWriteArrayList<KeepAliveListener> keepAlive = list(KeepAliveListener.class);
    final CopyOnWriteArrayList<FlagListener> flag = list(FlagListener.class);
    final CopyOnWriteArrayList<MotionListener> motion = list(MotionListener.class);
    final CopyOnWriteArrayList<ItemUseListener> itemUse = list(ItemUseListener.class);
    final CopyOnWriteArrayList<DigListener> dig = list(DigListener.class);
    final CopyOnWriteArrayList<PlaceListener> place = list(PlaceListener.class);
    final CopyOnWriteArrayList<FishListener> fish = list(FishListener.class);
    final CopyOnWriteArrayList<UseRotationListener> useRotation = list(UseRotationListener.class);
    final CopyOnWriteArrayList<IdlePacketListener> idlePacket = list(IdlePacketListener.class);
    final CopyOnWriteArrayList<WindowListener> window = list(WindowListener.class);
    final CopyOnWriteArrayList<HealthListener> health = list(HealthListener.class);
    final CopyOnWriteArrayList<DeathListener> death = list(DeathListener.class);
    final CopyOnWriteArrayList<TeleportAnswerListener> teleportAnswer = list(TeleportAnswerListener.class);
    final CopyOnWriteArrayList<VehicleListener> vehicle = list(VehicleListener.class);
    final CopyOnWriteArrayList<StatusListener> status = list(StatusListener.class);
    final CopyOnWriteArrayList<InteractListener> interact = list(InteractListener.class);
    final CopyOnWriteArrayList<PacketFieldListener> packetField = list(PacketFieldListener.class);
    final CopyOnWriteArrayList<EntityMoveListener> entityMove = list(EntityMoveListener.class);
    final CopyOnWriteArrayList<CrystalListener> crystal = list(CrystalListener.class);
    final CopyOnWriteArrayList<OffhandListener> offhand = list(OffhandListener.class);
    final CopyOnWriteArrayList<LeftClickListener> leftClick = list(LeftClickListener.class);
    final CopyOnWriteArrayList<BlockClickListener> blockClick = list(BlockClickListener.class);

    ContextListeners(PlayerContext player) {
        this.player = player;
    }

    private static final class Listeners<T> extends CopyOnWriteArrayList<T> {
        private static final long serialVersionUID = 1L;
        private final transient Class<T> type;

        Listeners(Class<T> type) {
            this.type = type;
        }

        void addIfOne(Object listener) {
            if (type.isInstance(listener)) {
                addIfAbsent(type.cast(listener));
            }
        }
    }

    private <T> Listeners<T> list(Class<T> type) {
        Listeners<T> list = new Listeners<>(type);
        all.add(list);
        return list;
    }

    /** Adds {@code listener} to the list of every listener interface it implements, once. */
    void addAll(Object listener) {
        for (Listeners<?> list : all) {
            list.addIfOne(listener);
        }
    }

    /** What every rule counted so far was judged by another release's rules. */
    void forget() {
        for (Listeners<?> list : all) {
            for (Object listener : list) {
                if (listener instanceof RuleSource) {
                    ((RuleSource) listener).rules(SubCheck::forget);
                }
            }
        }
    }

    /** For the rare events; those of every tick, move or answer have a loop of their own, which allocates nothing. */
    private static <T> void each(CopyOnWriteArrayList<T> listeners, Consumer<T> event) {
        for (T listener : listeners) {
            try {
                event.accept(listener);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onFlagPacket(long nanos, FlagCause cause, int target) {
        flagNanos = nanos;
        each(flag, l -> l.onFlagPacket(player, cause, target));
    }

    void onItemUseEnd(boolean fromServer) {
        each(itemUse, l -> l.onItemUseEnd(player, fromServer));
    }

    void onItemUseMayGoOn() {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onItemUseMayGoOn(player);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onItemUseMayEnd() {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onItemUseMayEnd(player);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onOwnStackChange() {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onOwnStackChange(player);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onClickPoint(boolean offHand, int x, int y, int z, int face, float cursorX, float cursorY, float cursorZ,
            long nanos) {
        for (BlockClickListener listener : blockClick) {
            try {
                listener.onClickPoint(player, offHand, x, y, z, face, cursorX, cursorY, cursorZ, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onBlockSequence(int sequence, long nanos) {
        for (BlockClickListener listener : blockClick) {
            try {
                listener.onBlockSequence(player, sequence, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onTotemPop(long nanos) {
        each(offhand, l -> l.onTotemPop(player, nanos));
    }

    void onCrystalDestroy(int entityId) {
        each(crystal, l -> l.onCrystalDestroy(player, entityId));
    }

    void onRawFields(int kind, int a, int b, int c, int d, int e, long nanos) {
        for (PacketFieldListener listener : packetField) {
            try {
                listener.onRawFields(player, kind, a, b, c, d, e, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onUnspawnedTarget(int entityId, boolean spawnWritten, long nanos) {
        each(packetField, l -> l.onUnspawnedTarget(player, entityId, spawnWritten, nanos));
    }

    void onRemovedTarget(int entityId, boolean attack, long nanos) {
        each(packetField, l -> l.onRemovedTarget(player, entityId, attack, nanos));
    }

    void onInteract(long nanos, int entityId, boolean at, float x, float y, float z) {
        each(interact, l -> l.onInteract(player, nanos, entityId, at, x, y, z));
    }

    void onRidingJump(long nanos, int boost) {
        each(vehicle, l -> l.onRidingJump(player, nanos, boost));
    }

    void onSteerVehicle(long nanos, float strafe, float forward, boolean jump, boolean unmount) {
        for (VehicleListener listener : vehicle) {
            try {
                listener.onSteerVehicle(player, nanos, strafe, forward, jump, unmount);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onHealth(float health, int food, long nanos) {
        for (HealthListener listener : this.health) {
            try {
                listener.onHealth(player, health, food, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onIdlePacket(long nanos, boolean onGround) {
        for (IdlePacketListener listener : idlePacket) {
            try {
                listener.onIdlePacket(player, nanos, onGround);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onDig(int action, long nanos) {
        for (DigListener listener : dig) {
            try {
                listener.onDig(player, action, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onDigTarget(int x, int y, int z, int blockId, int itemId, int efficiency) {
        for (DigListener listener : dig) {
            try {
                listener.onDigTarget(player, x, y, z, blockId, itemId, efficiency);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onPlaceTarget(int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        for (PlaceListener listener : place) {
            try {
                listener.onPlaceTarget(player, x, y, z, cursorX, cursorY, cursorZ);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onOffhandSwap(long nanos) {
        each(offhand, l -> l.onOffhandSwap(player, nanos));
    }

    void onItemUse(int kind) {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onItemUse(player, kind);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onBlockPlace(int face, long nanos) {
        for (PlaceListener listener : place) {
            try {
                listener.onBlockPlace(player, face, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onItemUse(int kind, long nanos) {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onItemUse(player, kind, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onHorseInventory(long nanos) {
        each(vehicle, l -> l.onHorseInventory(player, nanos));
    }

    void onTransactionAnomaly(int skipped, short actionId, long nanos) {
        each(transaction, l -> l.onTransactionAnomaly(player, skipped, actionId, nanos));
    }

    void onTransactionAck(long sequence, long rttNanos, long nanos) {
        for (TransactionListener listener : transaction) {
            try {
                listener.onTransactionAck(player, sequence, rttNanos, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onIgnoredKeepAlive(long later, long nanos) {
        each(keepAlive, l -> l.onIgnoredKeepAlive(player, later, nanos));
    }

    void onImpossibleAnswer(int kind, int windowId, short actionId, long nanos) {
        each(transaction, l -> l.onImpossibleAnswer(player, kind, windowId, actionId, nanos));
    }

    void onKeepAliveAck(long rttNanos, long nanos) {
        for (KeepAliveListener listener : keepAlive) {
            try {
                listener.onKeepAliveAck(player, rttNanos, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onUnknownKeepAlive(long id, long nanos) {
        each(keepAlive, l -> l.onUnknownKeepAlive(player, id, nanos));
    }

    void onUseRotation(long nanos, float yaw, float pitch) {
        for (UseRotationListener listener : useRotation) {
            try {
                listener.onUseRotation(player, nanos, yaw, pitch);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onCrystalSpawn(int entityId, int fixedX, int fixedY, int fixedZ) {
        for (CrystalListener listener : crystal) {
            try {
                listener.onCrystalSpawn(player, entityId, fixedX, fixedY, fixedZ);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onSelfDeath(long nanos) {
        each(death, l -> l.onSelfDeath(player, nanos));
    }

    void onServerSelfFlags(int flags) {
        each(motion, l -> l.onServerSelfFlags(player, flags));
    }

    void onServerUseFlag(boolean using) {
        each(itemUse, l -> l.onServerUseFlag(player, using));
    }

    void onFishBite(long nanos) {
        each(fish, l -> l.onFishBite(player, nanos));
    }

    void onServerVelocity(double x, double y, double z) {
        each(motion, l -> l.onServerVelocity(player, x, y, z));
    }

    void onServerExplosion(double x, double y, double z) {
        each(motion, l -> l.onServerExplosion(player, x, y, z));
    }

    void onServerEffect(int effectId, int amplifier) {
        each(motion, l -> l.onServerEffect(player, effectId, amplifier));
    }

    void onServerMovementSpeed(double base, long[] uuidMost, long[] uuidLeast, double[] amounts, int[] operations) {
        each(motion, l -> l.onServerMovementSpeed(player, base, uuidMost, uuidLeast, amounts, operations));
    }

    void onTotemHeld(long nanos) {
        each(offhand, l -> l.onTotemHeld(player, nanos));
    }

    void onWindowClick(int windowId, int slot, int button, int mode, long nanos) {
        each(window, l -> l.onWindowClick(player, windowId, slot, button, mode, nanos));
    }

    void onWindowClose(boolean fromServer) {
        each(window, l -> l.onWindowClose(player, fromServer));
    }

    void onOpenInventory(long nanos) {
        each(window, l -> l.onOpenInventory(player, nanos));
    }

    void onClientStatus(long nanos, int action) {
        each(status, l -> l.onClientStatus(player, nanos, action));
    }

    void onServerOpenWindow(int windowId, long nanos) {
        each(window, l -> l.onServerOpenWindow(player, windowId, nanos));
    }

    void onServerSlot() {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onServerSlot(player);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onClientAbilities(int flags) {
        each(motion, l -> l.onClientAbilities(player, flags));
    }

    void onServerAbilities(int flags, float flySpeed) {
        each(motion, l -> l.onServerAbilities(player, flags, flySpeed));
    }

    /** A client tick ended; with {@code /ac perf detail} each check's share of it is measured. */
    void onClientTick(long nanos) {
        ConcurrentHashMap<Class<?>, LongAdder[]> perf = Perf.detail();
        for (TickListener listener : tick) {
            try {
                long start = perf == null ? 0L : System.nanoTime();
                listener.onClientTick(player, nanos);
                if (perf != null) {
                    Perf.detail(perf, listener.getClass(), System.nanoTime() - start);
                }
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** A resolved attack, measured as a tick; a mob's is UNKNOWN_TARGET to every listener that does not judge mobs. */
    void onAttack(AttackResult r) {
        ConcurrentHashMap<Class<?>, LongAdder[]> perf = Perf.detail();
        AttackResult.Status status = r.status;
        for (AttackListener listener : attack) {
            try {
                r.status = !r.mob || listener.acceptsMobs() ? status : AttackResult.Status.UNKNOWN_TARGET;
                long start = perf == null ? 0L : System.nanoTime();
                listener.onAttack(player, r);
                if (perf != null) {
                    Perf.detail(perf, listener.getClass(), System.nanoTime() - start);
                }
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** A right click's hit point, at the end of its tick. */
    void onHitPoint(HitPointResult r) {
        each(interact, l -> l.onHitPoint(player, r));
    }

    /** A tracked player moved. Indexed: the most frequent event, so it takes no iterator. */
    void onEntityMove(int entityId, long seqBefore, long nanos) {
        for (int i = 0, n = entityMove.size(); i < n; i++) {
            EntityMoveListener listener = entityMove.get(i);
            try {
                listener.onEntityMove(player, entityId, seqBefore, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** An attack on {@code attacked}, or ({@code attack} false) a swing that is a click. */
    void onLeftClick(int attacked, boolean attack, long nanos) {
        for (LeftClickListener listener : leftClick) {
            try {
                if (attack) {
                    listener.onAttackClick(player, attacked, nanos);
                } else {
                    listener.onSwingClick(player, nanos);
                }
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** When the packet of the current {@link FlagListener} call arrived. */
    long flagNanos() {
        return flagNanos;
    }
}
