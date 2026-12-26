package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.User;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * All live sessions, keyed by PacketEvents user (identity), by UUID for commands, and by exact name for the anti-ESP
 * name spoof (which must recognise player names in scoreboard packets on network threads).
 */
public final class SessionRegistry {

    private final ConcurrentHashMap<User, Session> byUser = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Session> byUuid = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Session> byName = new ConcurrentHashMap<>();
    private final CheckService checks;
    private final List<Consumer<Session>> removeListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<Session>> createListeners = new CopyOnWriteArrayList<>();

    /** ViaVersion on this server ends each 1.21.2+ client tick with a flying packet (set once at enable). */
    private volatile boolean viaTickEnd;
    /** The options of ViaVersion on this server ({@code ViaSettings} bits), -1 without it (set once at enable). */
    private volatile int viaSettings = -1;
    /** The server engine (set once at enable, before the first session). */
    private volatile ServerEngine engine;

    SessionRegistry(CheckService checks) {
        this.checks = checks;
    }

    void viaTickEnd(boolean on) {
        viaTickEnd = on;
    }

    /** The attack speed ViaVersion on this server gives 1.9+ clients ({@code AntiCheatPlugin.viaAttackSpeed}). */
    private volatile float viaAttackSpeed;

    void viaAttackSpeed(float speed) {
        viaAttackSpeed = speed;
    }

    void viaSettings(int settings) {
        viaSettings = settings;
    }

    void engine(ServerEngine engine) {
        this.engine = engine;
    }

    ServerEngine engine() {
        return engine;
    }

    /** Players who were online before the plugin and whose sessions start in the middle of theirs (a {@code /reload}). */
    private final Set<UUID> online = ConcurrentHashMap.newKeySet();

    void alreadyOnline(UUID player) {
        online.add(player);
    }

    Session create(User user) {
        Session session = new Session(user, viaTickEnd, viaSettings, viaAttackSpeed, engine);
        session.startedLate(user.getUUID() != null && online.remove(user.getUUID()));
        checks.registry().attach(session);
        for (Consumer<Session> l : createListeners) {
            l.accept(session);
        }
        byUser.put(user, session);
        if (user.getUUID() != null) {
            byUuid.put(user.getUUID(), session);
        }
        if (user.getName() != null) {
            byName.put(user.getName(), session);
        }
        return session;
    }

    /** Called with every new session (network thread, before its first play packet). */
    void onCreate(Consumer<Session> listener) {
        createListeners.add(listener);
    }

    /** Called with every session that leaves (network thread), after it is unregistered. */
    void onRemove(Consumer<Session> listener) {
        removeListeners.add(listener);
    }

    /** Users who were sent a chunk before their session began (network threads); normally none, see {@link #chunkUnseen}. */
    private final Set<User> chunksUnseen = ConcurrentHashMap.newKeySet();

    /**
     * Network thread: chunk data went to a user without a session. The server sends a player's first chunks in the tick
     * after the join, when the session exists; where one was sent earlier (another server software), the join's world is
     * not followed ({@link InboundBridge#followJoin}).
     */
    void chunkUnseen(User user) {
        chunksUnseen.add(user);
    }

    /** Network thread: whether {@link #chunkUnseen} was called for the user; forgets it. */
    boolean takeChunkUnseen(User user) {
        return !chunksUnseen.isEmpty() && chunksUnseen.remove(user);
    }

    void remove(User user) {
        Session session = byUser.remove(user);
        takeChunkUnseen(user);
        checks.forget(user.getUUID());
        if (session != null) {
            for (Consumer<Session> l : removeListeners) {
                l.accept(session);
            }
        }
        if (session != null && user.getUUID() != null) {
            byUuid.remove(user.getUUID(), session);
        }
        if (session != null && user.getName() != null) {
            byName.remove(user.getName(), session);
        }
    }

    public Session get(User user) {
        return byUser.get(user);
    }

    public Session get(UUID uuid) {
        return byUuid.get(uuid);
    }

    /** The session of the player with exactly this name, or null; any thread. */
    Session named(String name) {
        return name == null ? null : byName.get(name);
    }

    public Collection<Session> all() {
        return byUser.values();
    }

    void clear() {
        byUser.clear();
        byUuid.clear();
        byName.clear();
    }
}
