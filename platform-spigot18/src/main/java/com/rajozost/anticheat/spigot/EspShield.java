package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataType;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.nbt.NBT;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTList;
import com.github.retrooper.packetevents.protocol.nbt.NBTType;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.protocol.util.LegacyComponent;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.adventure.AdventureSerializer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAttachEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisplayScoreboard;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnLivingEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateScore;
import com.rajozost.anticheat.core.shield.AttributeSpoof;
import com.rajozost.anticheat.core.shield.EquipmentSpoof;
import com.rajozost.anticheat.core.shield.HiddenScores;
import com.rajozost.anticheat.core.shield.MetadataSpoof;
import com.rajozost.anticheat.core.shield.NameTags;
import com.rajozost.anticheat.core.shield.PlayerEntities;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import com.rajozost.anticheat.core.shield.ShownPlayer;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Anti-ESP / anti-Nametags: rewrites what one viewer is told about other players, so ESP, Nametags and ArmorHUD modules
 * learn nothing useful (see {@code docs/checks/anti-esp.md}). Called by {@link OutboundBridge} for every packet after
 * the bridge has fed the real values to the core, on the viewer's network thread, and touches no Bukkit API.
 */
final class EspShield {

    /** The client-only team that hides the fake name's nametag. */
    static final String HIDE_TEAM = "cryon-names";

    private final SessionRegistry sessions;
    private final Supplier<ShieldSettings> settings;
    private final Logger logger;
    /** What connections without a session were sent of the scoreboard ({@link #beforeSession}); normally for a moment. */
    private final ConcurrentHashMap<User, ShieldView> early = new ConcurrentHashMap<>();
    /** Reflection for the tab display name: its Adventure type may be relocated inside PacketEvents. */
    private final Method fromLegacy;
    private final Method getDisplayName;
    private final Method setDisplayName;
    private final Constructor<WrapperPlayServerPlayerInfo.PlayerData> newPlayerData;
    private volatile boolean failureLogged;

    EspShield(SessionRegistry sessions, Supplier<ShieldSettings> settings, Logger logger) {
        this.sessions = sessions;
        this.settings = settings;
        this.logger = logger;
        Method from = null;
        Method get = null;
        Method set = null;
        Constructor<WrapperPlayServerPlayerInfo.PlayerData> data = null;
        try {
            from = AdventureSerializer.class.getMethod("fromLegacyFormat", String.class);
            get = WrapperPlayServerPlayerInfo.PlayerData.class.getMethod("getDisplayName");
            set = WrapperPlayServerPlayerInfo.PlayerData.class.getMethod("setDisplayName", from.getReturnType());
            data = WrapperPlayServerPlayerInfo.PlayerData.class.getConstructor(from.getReturnType(), UserProfile.class,
                    GameMode.class, int.class);
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("Anti-ESP: tab display names unavailable (" + e + "); anti-esp.names is ignored.");
            from = null;
        }
        this.fromLegacy = from;
        this.getDisplayName = get;
        this.setDisplayName = set;
        this.newPlayerData = data;
    }

    void onPacketSend(PacketSendEvent event, Session session, PacketTypeCommon type) {
        try {
            rewrite(event, session, type);
        } catch (RuntimeException e) {
            failed(type, e);
        }
    }

    /** A packet the shield cannot handle goes out unchanged rather than breaking the connection. */
    private void failed(PacketTypeCommon type, RuntimeException e) {
        if (!failureLogged) {
            failureLogged = true;
            logger.log(Level.WARNING, "Anti-ESP could not rewrite " + type + "; it is sent unchanged (logged once)", e);
        }
    }

    /**
     * A packet to a connection without a session. The server sends the main scoreboard with the login, the session starts
     * in the join event after it: the teams the labels depend on (a name tag the server hides stays hidden) and the
     * scores are read from the first packet on. Whether this is a 1.7 client, which keeps the real names, is known later
     * ({@link #rewrite}).
     */
    void beforeSession(PacketSendEvent event, PacketTypeCommon type) {
        boolean teams = type == PacketType.Play.Server.TEAMS;
        if (!teams && !isScoreboard(type)) {
            return;
        }
        try {
            ShieldSettings s = settings.get();
            if (!s.names() || fromLegacy == null) {
                return;
            }
            ShieldView view = early.computeIfAbsent(event.getUser(), u -> new ShieldView());
            if (teams) {
                readTeam(event, view.tags);
            } else {
                scoreboard(event, event.getUser(), view.scores, type, s.health());
            }
        } catch (RuntimeException e) {
            failed(type, e);
        }
    }

    /** The connection is gone (with or without a session); any thread. */
    void forget(User user) {
        early.remove(user);
    }

    private ShieldView view(Session session) {
        ShieldView view = session.shieldView();
        if (view == null) {
            view = early.remove(session.user());
            if (view == null) {
                view = new ShieldView();
            }
            session.shieldView(view);
        }
        return view;
    }

    private void rewrite(PacketSendEvent event, Session session, PacketTypeCommon type) {
        ShieldView view = view(session);
        PlayerEntities players = view.players;
        int self = session.context().selfEntityId();
        ShieldSettings s = settings.get();
        boolean names = names(session);
        if (!names && view.scores.any()) {
            // A 1.7 client after all: it knows the others by their real names and draws their scores. Ahead of this
            // packet, which may be a newer score.
            User user = session.user();
            view.scores.revealAll((objective, owner, value) -> user.sendPacketSilently(score(objective, owner, value)));
        }

        if (type == PacketType.Play.Server.SPAWN_PLAYER) {
            spawnPlayer(event, session, view, self, s, names);
        } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
            destroy(event, view);
        } else if (type == PacketType.Play.Server.RESPAWN) {
            players.clear();
            view.tags.entitiesCleared();
        } else if (type == PacketType.Play.Server.JOIN_GAME) {
            players.clear();
            view.tags.clear();
            view.scores.clear();
        } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
            int id = entityId(event);
            if (!players.isOtherPlayer(id, self)) {
                return;
            }
            NameTags.Tag tag = names ? view.tags.tag(id) : null;
            if (s.health() || s.effects() || tag != null) {
                WrapperPlayServerEntityMetadata meta = new WrapperPlayServerEntityMetadata(event);
                List<EntityData<?>> entries = meta.getEntityMetadata();
                if (tag != null) {
                    int flags = flags(entries);
                    if (flags >= 0) {
                        view.tags.flags(tag, flags);
                        int offset = tag.standOffset();
                        if (view.tags.refresh(tag, viewerName(session))) {
                            User user = session.user();
                            int standId = tag.standId;
                            List<EntityData<?>> standMeta = standLabel(tag);
                            event.getTasksAfterSend().add(() -> user.sendPacketSilently(
                                    new WrapperPlayServerEntityMetadata(standId, standMeta)));
                            if (tag.standOffset() != offset) {
                                // Sneaking lowers vanilla's label by 0.125: the stand follows.
                                stand(tag).move(event, 0, tag.standOffset() - offset, 0);
                            }
                        }
                    }
                }
                List<EntityData<?>> spoofed = metadata(entries, s, players.shown(id));
                if (spoofed != null && spoofed.isEmpty()) {
                    // Nothing but values the client holds already. The packet alone would tell that the real ones changed.
                    event.setCancelled(true);
                } else if (spoofed != null) {
                    meta.setEntityMetadata(spoofed);
                    event.markForReEncode(true);
                }
            }
        } else if (type == PacketType.Play.Server.ENTITY_STATUS) {
            Object used = event.getLastUsedWrapper();
            if (used instanceof WrapperPlayServerEntityStatus && ((WrapperPlayServerEntityStatus) used).getStatus() == 3) {
                ShownPlayer shown = players.shown(((WrapperPlayServerEntityStatus) used).getEntityId());
                if (shown != null) {
                    shown.died();
                }
            }
        } else if (type == PacketType.Play.Server.UPDATE_ATTRIBUTES) {
            if (s.health() || s.effects()) {
                attributes(event, players, self, s);
            }
        } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE
                || type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
            if (names) {
                relativeMove(event, view.tags);
            }
        } else if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
            if (names) {
                teleport(event, session.user(), view.tags);
            }
        } else if (type == PacketType.Play.Server.ATTACH_ENTITY) {
            if (names) {
                attach(event, session.user(), view.tags);
            }
        } else if (type == PacketType.Play.Server.ENTITY_EFFECT) {
            // OutboundBridge has already decoded effects (the buffer is consumed), so the wrapper is reused here.
            if (s.effects() && players.isOtherPlayer(new WrapperPlayServerEntityEffect(event).getEntityId(), self)) {
                event.setCancelled(true);
            }
        } else if (type == PacketType.Play.Server.REMOVE_ENTITY_EFFECT) {
            if (s.effects()
                    && players.isOtherPlayer(new WrapperPlayServerRemoveEntityEffect(event).getEntityId(), self)) {
                event.setCancelled(true);
            }
        } else if (type == PacketType.Play.Server.ENTITY_EQUIPMENT) {
            if (s.equipment() && players.isOtherPlayer(entityId(event), self)) {
                equipment(event, new WrapperPlayServerEntityEquipment(event));
            }
        } else if (type == PacketType.Play.Server.PLAYER_INFO) {
            if (names) {
                playerInfo(event, session, view, s.fakeName());
            }
        } else if (type == PacketType.Play.Server.TEAMS) {
            if (names) {
                teams(event, session, view.tags, s.fakeName());
            }
        } else if (names && isScoreboard(type)) {
            scoreboard(event, session.user(), view.scores, type, s.health());
        }
    }

    /**
     * Whether this client gets the shared fake name: fixed at login, not for 1.7 clients (ViaRewind replaces armor
     * stands with holograms that do not follow a vehicle, so the real name would hang where the player spawned), and
     * not without the tab display name (every entry would read the fake name).
     */
    private boolean names(Session session) {
        return session.spoofNames() && fromLegacy != null && !session.context().legacyClient();
    }

    /** The entity of a metadata or equipment packet, also when another listener or the bridge has decoded it. */
    private static int entityId(PacketSendEvent event) {
        Object used = event.getLastUsedWrapper();
        return used instanceof WrapperPlayServerEntityMetadata ? ((WrapperPlayServerEntityMetadata) used).getEntityId()
                : used instanceof WrapperPlayServerEntityEquipment
                ? ((WrapperPlayServerEntityEquipment) used).getEntityId() : peekEntityId(event);
    }

    /**
     * The leading var-int entity id of a 1.8 metadata or equipment packet, read without decoding the rest: most of
     * these packets are about mobs and are left alone. The reader index is restored. Only valid while no wrapper has
     * read the buffer yet (a wrapper leaves the reader index at the end); -1 otherwise.
     */
    static int peekEntityId(PacketSendEvent event) {
        if (event.getLastUsedWrapper() != null) {
            return -1;
        }
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        try {
            return ByteBufHelper.readVarInt(buf);
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /** The 1.8 spawn packet carries the whole data watcher, health included (deprecated only for 1.15+). */
    @SuppressWarnings("deprecation")
    private void spawnPlayer(PacketSendEvent event, Session session, ShieldView view, int self, ShieldSettings s,
                             boolean names) {
        WrapperPlayServerSpawnPlayer spawn = new WrapperPlayServerSpawnPlayer(event);
        PlayerEntities players = view.players;
        int id = spawn.getEntityId();
        players.spawned(id);
        if (!players.isOtherPlayer(id, self)) {
            return;
        }
        if (names) {
            NameTags tags = view.tags;
            String real = spawn.getUUID() == null ? null : tags.realName(spawn.getUUID());
            if (real != null) {
                int flags = flags(spawn.getEntityMetadata());
                Vector3d at = spawn.getPosition();
                NameTags.Tag tag = tags.spawned(id, real, Math.max(0, flags), fixed(at.getX()), fixed(at.getY()),
                        fixed(at.getZ()));
                tags.refresh(tag, viewerName(session));
                User user = session.user();
                tag.handle = new NameStand(user, tag.standId);
                List<EntityData<?>> meta = standLabel(tag);
                meta.add(new EntityData<>(10, EntityDataTypes.BYTE, (byte) NameTags.STAND_FLAGS));
                Vector3d standAt = new Vector3d(tag.x / 32.0D, (tag.y + tag.standOffset()) / 32.0D, tag.z / 32.0D);
                event.getTasksAfterSend().add(() -> user.sendPacketSilently(new WrapperPlayServerSpawnLivingEntity(
                        tag.standId, new UUID(0L, tag.standId), EntityTypes.ARMOR_STAND, standAt, 0F, 0F, 0F,
                        Vector3d.zero(), meta)));
            }
        }
        if (s.health() || s.effects()) {
            List<EntityData<?>> spoofed = metadata(spawn.getEntityMetadata(), s, players.shown(id));
            if (spoofed != null) {
                spawn.setEntityMetadata(spoofed);
                event.markForReEncode(true);
            }
        }
    }

    /** A destroyed player takes its name stand along, in the same packet. */
    private static void destroy(PacketSendEvent event, ShieldView view) {
        WrapperPlayServerDestroyEntities destroy = new WrapperPlayServerDestroyEntities(event);
        int[] ids = destroy.getEntityIds();
        int stands = 0;
        for (int id : ids) {
            view.players.destroyed(id);
            if (view.tags.tag(id) != null) {
                stands++;
            }
        }
        if (stands == 0) {
            return;
        }
        int[] all = java.util.Arrays.copyOf(ids, ids.length + stands);
        int n = ids.length;
        for (int id : ids) {
            NameTags.Tag tag = view.tags.destroyed(id);
            if (tag != null) {
                all[n++] = tag.standId;
            }
        }
        destroy.setEntityIds(all);
        event.markForReEncode(true);
    }

    // ---- the name stand follows its player ------------------------------------------------------------------------

    /**
     * The stand gets the same relative move as its player, so the client's {@code serverPos} of both stays
     * {@link NameTags.Tag#standOffset()} apart and both interpolate alike (3 steps, living entities). OutboundBridge
     * has decoded the packet; its wrapper is read without a copy.
     */
    private static void relativeMove(PacketSendEvent event, NameTags tags) {
        Object used = event.getLastUsedWrapper();
        int id;
        double dx;
        double dy;
        double dz;
        if (used instanceof WrapperPlayServerEntityRelativeMove) {
            WrapperPlayServerEntityRelativeMove m = (WrapperPlayServerEntityRelativeMove) used;
            id = m.getEntityId();
            dx = m.getDeltaX();
            dy = m.getDeltaY();
            dz = m.getDeltaZ();
        } else if (used instanceof WrapperPlayServerEntityRelativeMoveAndRotation) {
            WrapperPlayServerEntityRelativeMoveAndRotation m = (WrapperPlayServerEntityRelativeMoveAndRotation) used;
            id = m.getEntityId();
            dx = m.getDeltaX();
            dy = m.getDeltaY();
            dz = m.getDeltaZ();
        } else {
            return;
        }
        NameTags.Tag tag = tags.tag(id);
        if (tag == null) {
            return;
        }
        int fx = fixed(dx);
        int fy = fixed(dy);
        int fz = fixed(dz);
        tag.x += fx;
        tag.y += fy;
        tag.z += fz;
        stand(tag).move(event, fx, fy, fz);
    }

    private static void teleport(PacketSendEvent event, User user, NameTags tags) {
        Object used = event.getLastUsedWrapper();
        if (!(used instanceof WrapperPlayServerEntityTeleport)) {
            return;
        }
        WrapperPlayServerEntityTeleport t = (WrapperPlayServerEntityTeleport) used;
        NameTags.Tag tag = tags.tag(t.getEntityId());
        if (tag == null) {
            return;
        }
        Vector3d pos = t.getPosition();
        tag.x = fixed(pos.getX());
        tag.y = fixed(pos.getY());
        tag.z = fixed(pos.getZ());
        WrapperPlayServerEntityTeleport standTeleport = new WrapperPlayServerEntityTeleport(tag.standId,
                new Vector3d(tag.x / 32.0D, (tag.y + tag.standOffset()) / 32.0D, tag.z / 32.0D), 0F, 0F, false);
        event.getTasksAfterSend().add(() -> user.sendPacketSilently(standTeleport));
    }

    /**
     * The server stops moving a player who rides a vehicle (the client places it on the vehicle): the stand rides the
     * player meanwhile, so the name comes along (about 0.45 lower than vanilla). On the way off, the client puts the
     * dismounted stand on the player's head, the stand's own height, and the next moves keep both in step.
     */
    private static void attach(PacketSendEvent event, User user, NameTags tags) {
        Object used = event.getLastUsedWrapper();
        if (!(used instanceof WrapperPlayServerAttachEntity)) {
            return;
        }
        WrapperPlayServerAttachEntity a = (WrapperPlayServerAttachEntity) used;
        NameTags.Tag tag = a.isLeash() ? null : tags.tag(a.getAttachedId());
        if (tag == null) {
            return;
        }
        boolean riding = a.getHoldingId() != -1;
        if (riding == tag.riding) {
            return;
        }
        tag.riding = riding;
        int standId = tag.standId;
        int vehicle = riding ? tag.entityId : -1;
        event.getTasksAfterSend().add(() -> user.sendPacketSilently(
                new WrapperPlayServerAttachEntity(standId, vehicle, false)));
    }

    private static NameStand stand(NameTags.Tag tag) {
        return (NameStand) tag.handle;
    }

    private static int fixed(double blocks) {
        return (int) Math.round(blocks * 32.0D);
    }

    /** Metadata index 0 (sneaking, invisible, ...) of a player, or -1 when the packet does not carry it. */
    private static int flags(List<EntityData<?>> entries) {
        if (entries != null) {
            for (int i = 0; i < entries.size(); i++) {
                EntityData<?> d = entries.get(i);
                if (d.getIndex() == 0 && d.getValue() instanceof Byte) {
                    return ((Byte) d.getValue()) & 0xFF;
                }
            }
        }
        return -1;
    }

    /** The stand's flags, name and name visibility as last refreshed ({@link NameTags#refresh}). */
    private static List<EntityData<?>> standLabel(NameTags.Tag tag) {
        List<EntityData<?>> meta = new ArrayList<>(4);
        meta.add(new EntityData<>(0, EntityDataTypes.BYTE, (byte) tag.sentFlags()));
        meta.add(new EntityData<>(2, EntityDataTypes.STRING, tag.sentLabel()));
        meta.add(new EntityData<>(3, EntityDataTypes.BYTE, (byte) (tag.sentShown() ? 1 : 0)));
        return meta;
    }

    // ---- health and effects ---------------------------------------------------------------------------------------

    /**
     * The entries to send, maybe none, or null when nothing changes. The decoded entries are not modified; {@code shown}
     * takes note of what the client holds then.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<EntityData<?>> metadata(List<EntityData<?>> entries, ShieldSettings s, ShownPlayer shown) {
        if (entries == null) {
            return null;
        }
        List<EntityData<?>> out = null;
        for (int i = 0; i < entries.size(); i++) {
            EntityData<?> d = entries.get(i);
            Object value = d.getValue();
            Object sent = MetadataSpoof.entry(d.getIndex(), value, s, shown);
            if (sent != value && out == null) {
                out = new ArrayList<>(entries.subList(0, i));
            }
            if (sent != MetadataSpoof.OMIT && out != null) {
                out.add(sent == value ? d : new EntityData(d.getIndex(), (EntityDataType) d.getType(), sent));
            }
        }
        return out;
    }

    /** {@code S20} of another player without the attributes that name an effect ({@link AttributeSpoof}). */
    private static void attributes(PacketSendEvent event, PlayerEntities players, int self, ShieldSettings s) {
        // OutboundBridge has decoded it (the buffer is consumed): the new wrapper takes its values.
        WrapperPlayServerUpdateAttributes packet = new WrapperPlayServerUpdateAttributes(event);
        if (!players.isOtherPlayer(packet.getEntityId(), self)) {
            return;
        }
        List<WrapperPlayServerUpdateAttributes.Property> all = packet.getProperties();
        List<WrapperPlayServerUpdateAttributes.Property> kept = new ArrayList<>(all.size());
        for (WrapperPlayServerUpdateAttributes.Property p : all) {
            if (!AttributeSpoof.hidden(p.getKey(), s)) {
                kept.add(p);
            }
        }
        if (kept.isEmpty()) {
            event.setCancelled(true);
        } else if (kept.size() < all.size()) {
            packet.setProperties(kept);
            event.markForReEncode(true);
        }
    }

    // ---- scores ---------------------------------------------------------------------------------------------------

    private static boolean isScoreboard(PacketTypeCommon type) {
        return type == PacketType.Play.Server.UPDATE_SCORE || type == PacketType.Play.Server.SCOREBOARD_OBJECTIVE
                || type == PacketType.Play.Server.DISPLAY_SCOREBOARD;
    }

    /** For a viewer who knows the others under the fake name ({@link HiddenScores}). */
    private void scoreboard(PacketSendEvent event, User viewer, HiddenScores scores, PacketTypeCommon type,
                            boolean hide) {
        if (type == PacketType.Play.Server.UPDATE_SCORE) {
            // The one that comes often (a sidebar that counts): read only where an objective is in no sidebar.
            if (scores.any()) {
                score(event, viewer, scores, hide);
            }
        } else if (type == PacketType.Play.Server.SCOREBOARD_OBJECTIVE) {
            WrapperPlayServerScoreboardObjective o = new WrapperPlayServerScoreboardObjective(event);
            boolean hearts = o.getRenderType() == WrapperPlayServerScoreboardObjective.RenderType.HEARTS;
            switch (o.getMode()) {
                case CREATE:
                    scores.created(o.getName(), hearts);
                    break;
                case REMOVE:
                    scores.removed(o.getName());
                    break;
                default:
                    scores.updated(o.getName(), hearts, hide, after(event, viewer));
                    break;
            }
        } else {
            WrapperPlayServerDisplayScoreboard d = new WrapperPlayServerDisplayScoreboard(event);
            scores.displayed(d.getPosition(), d.getScoreName(), hide, after(event, viewer));
        }
    }

    private void score(PacketSendEvent event, User viewer, HiddenScores scores, boolean hide) {
        WrapperPlayServerUpdateScore packet = new WrapperPlayServerUpdateScore(event);
        String owner = packet.getEntityName();
        if (packet.getAction() == WrapperPlayServerUpdateScore.Action.REMOVE_ITEM) {
            scores.scoreRemoved(packet.getObjectiveName(), owner);
            return;
        }
        // Only another player who is on: the viewer's own score is drawn, and so are NPCs and lines of text.
        Session other = sessions.named(owner);
        if (other == null || other.user() == viewer || owner.equals(viewer.getName()) || !packet.getValue().isPresent()) {
            return;
        }
        switch (scores.score(packet.getObjectiveName(), owner, packet.getValue().get(), hide)) {
            case FAKE:
                packet.setValue(Optional.of(HiddenScores.FAKE_SCORE));
                event.markForReEncode(true);
                break;
            case DROP:
                event.setCancelled(true);
                break;
            default:
                break;
        }
    }

    /** Sends scores behind the current packet, in order. */
    private static HiddenScores.Sink after(PacketSendEvent event, User user) {
        return (objective, owner, value) ->
                event.getTasksAfterSend().add(() -> user.sendPacketSilently(score(objective, owner, value)));
    }

    private static WrapperPlayServerUpdateScore score(String objective, String owner, int value) {
        return new WrapperPlayServerUpdateScore(owner, WrapperPlayServerUpdateScore.Action.CREATE_OR_UPDATE_ITEM,
                objective, Optional.of(value));
    }

    // ---- equipment ------------------------------------------------------------------------------------------------

    private static void equipment(PacketSendEvent event, WrapperPlayServerEntityEquipment packet) {
        List<Equipment> items = packet.getEquipment();
        List<Equipment> out = new ArrayList<>(items.size());
        boolean changed = false;
        for (Equipment e : items) {
            ItemStack item = e.getItem();
            ItemStack stripped = strip(item);
            changed |= stripped != item;
            out.add(new Equipment(e.getSlot(), stripped));
        }
        if (changed) {
            packet.setEquipment(out);
            event.markForReEncode(true);
        }
    }

    /** The stripped copy of an item, or the item itself when stripping changes nothing. */
    static ItemStack strip(ItemStack item) {
        if (item == null || item.isEmpty()) {
            return item;
        }
        int damage = EquipmentSpoof.damage(item.getType().getMaxDurability(), item.getLegacyData());
        int amount = EquipmentSpoof.amount(item.getAmount());
        NBTCompound tag = item.getNBT();
        NBTCompound stripped = new NBTCompound();
        if (tag != null) {
            for (Map.Entry<String, NBT> e : tag.getTags().entrySet()) {
                if (EquipmentSpoof.keepRootTag(e.getKey())) {
                    stripped.setTag(e.getKey(), e.getValue().copy());
                }
            }
            NBT ench = tag.getTagOrNull(EquipmentSpoof.ENCH);
            if (EquipmentSpoof.glint(ench != null && ench.getType() == NBTType.LIST)) {
                stripped.setTag(EquipmentSpoof.ENCH, NBTList.createCompoundList());
            }
            NBTCompound display = tag.getCompoundTagOrNull(EquipmentSpoof.DISPLAY);
            if (display != null) {
                NBTCompound kept = new NBTCompound();
                for (Map.Entry<String, NBT> e : display.getTags().entrySet()) {
                    if (EquipmentSpoof.keepDisplayTag(e.getKey())) {
                        kept.setTag(e.getKey(), e.getValue().copy());
                    }
                }
                if (!kept.isEmpty()) {
                    stripped.setTag(EquipmentSpoof.DISPLAY, kept);
                }
            }
        }
        NBTCompound next = stripped.isEmpty() ? null : stripped;
        NBTCompound before = tag == null || tag.isEmpty() ? null : tag;
        if (damage == item.getLegacyData() && amount == item.getAmount() && Objects.equals(before, next)) {
            return item;
        }
        return ItemStack.builder()
                .type(item.getType())
                .amount(amount)
                .legacyData(damage)
                .nbt(next)
                .version(item.getVersion())
                .registryHolder(item.getRegistryHolder())
                .build();
    }


    // ---- names ----------------------------------------------------------------------------------------------------

    private void playerInfo(PacketSendEvent event, Session session, ShieldView view, String fakeName) {
        WrapperPlayServerPlayerInfo info = new WrapperPlayServerPlayerInfo(event);
        WrapperPlayServerPlayerInfo.Action action = info.getAction();
        NameTags tags = view.tags;
        if (action == WrapperPlayServerPlayerInfo.Action.REMOVE_PLAYER) {
            for (WrapperPlayServerPlayerInfo.PlayerData entry : info.getPlayerDataList()) {
                if (entry.getUserProfile() != null) {
                    String real = tags.realName(entry.getUserProfile().getUUID());
                    if (real != null) {
                        view.scores.left(real);
                    }
                    tags.tabRemoved(entry.getUserProfile().getUUID());
                }
            }
            return;
        }
        boolean add = action == WrapperPlayServerPlayerInfo.Action.ADD_PLAYER;
        if (!add && action != WrapperPlayServerPlayerInfo.Action.UPDATE_DISPLAY_NAME) {
            return;
        }
        UUID viewer = session.user().getUUID();
        boolean changed = false;
        for (WrapperPlayServerPlayerInfo.PlayerData entry : info.getPlayerDataList()) {
            UserProfile profile = entry.getUserProfile();
            UUID target = profile == null ? null : profile.getUUID();
            boolean serverDisplay = displayName(entry) != null;
            if (add) {
                // Only real connected players other than the viewer: NPCs and fake tab entries keep their names.
                if (target == null || target.equals(viewer) || sessions.get(target) == null
                        || profile.getName() == null) {
                    continue;
                }
                tags.tabAdded(target, profile.getName(), serverDisplay);
                // Same UUID and skin textures, the shared name. The decoded entry belongs to this viewer.
                entry.setUserProfile(new UserProfile(target, fakeName, profile.getTextureProperties()));
                changed = true;
            } else {
                if (target == null || tags.realName(target) == null) {
                    continue;
                }
                tags.serverDisplayName(target, serverDisplay);
            }
            String label = tags.tabLabelToSend(target);
            if (label != null) {
                setDisplayName(entry, label);
                changed = true;
            }
        }
        if (changed) {
            event.markForReEncode(true);
            if (add && tags.hideTeamToSend()) {
                hideFakeName(event, session, fakeName);
            }
        }
    }

    /**
     * Once per scoreboard: a team of the fake name alone, nametag visibility {@code never}, so vanilla does not draw
     * the fake name over the players (Nametags modules ignore it). Sent after this packet, so after the join.
     */
    private void hideFakeName(PacketSendEvent event, Session session, String fakeName) {
        WrapperPlayServerTeams.ScoreBoardTeamInfo info = emptyTeam();
        if (info == null) {
            if (!failureLogged) {
                failureLogged = true;
                logger.warning("Anti-ESP: cannot build a team with this PacketEvents; the fake name shows over players");
            }
            return;
        }
        User user = session.user();
        event.getTasksAfterSend().add(() -> user.sendPacketSilently(new WrapperPlayServerTeams(HIDE_TEAM,
                WrapperPlayServerTeams.TeamMode.CREATE, info, Collections.singletonList(fakeName))));
    }

    /** A team without name, prefix or suffix, its nametags hidden; null if this PacketEvents cannot build one. */
    private static WrapperPlayServerTeams.ScoreBoardTeamInfo emptyTeam() {
        try {
            for (Constructor<?> k : WrapperPlayServerTeams.ScoreBoardTeamInfo.class.getConstructors()) {
                if (k.getParameterTypes().length == 7 && k.getParameterTypes()[0] == LegacyComponent.class) {
                    // LegacyComponent's other constructor names Adventure's Component, which is not on the compile path.
                    LegacyComponent none = LegacyComponent.class.getConstructor(String.class).newInstance("");
                    return (WrapperPlayServerTeams.ScoreBoardTeamInfo) k.newInstance(none, none, none,
                            WrapperPlayServerTeams.NameTagVisibility.NEVER, WrapperPlayServerTeams.CollisionRule.ALWAYS,
                            null, WrapperPlayServerTeams.OptionData.NONE);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
        return null;
    }

    /**
     * Teams are read, never rewritten: the server's teams keep naming real players (the fake name is in none, so a
     * Teams module finds no teammate). A change can move a label or hide a name, so stands and tab entries are
     * refreshed after the packet.
     */
    private void teams(PacketSendEvent event, Session session, NameTags tags, String fakeName) {
        if (readTeam(event, tags)) {
            refreshAll(event, session, tags, fakeName);
        }
    }

    /** One {@code S3E}; false if it says nothing. */
    private static boolean readTeam(PacketSendEvent event, NameTags tags) {
        WrapperPlayServerTeams teams = new WrapperPlayServerTeams(event);
        String name = teams.getTeamName();
        WrapperPlayServerTeams.ScoreBoardTeamInfo info = teams.getTeamInfo().orElse(null);
        switch (teams.getTeamMode()) {
            case CREATE:
                if (info == null) {
                    return false;
                }
                tags.createTeam(name, legacy(info.getLegacyPrefix()), legacy(info.getLegacySuffix()),
                        visibility(info), seeFriendlyInvisibles(info), teams.getPlayers());
                return true;
            case REMOVE:
                tags.removeTeam(name);
                return true;
            case UPDATE:
                if (info == null) {
                    return false;
                }
                tags.updateTeam(name, legacy(info.getLegacyPrefix()), legacy(info.getLegacySuffix()),
                        visibility(info), seeFriendlyInvisibles(info));
                return true;
            case ADD_ENTITIES:
                tags.addMembers(name, teams.getPlayers());
                return true;
            case REMOVE_ENTITIES:
                tags.removeMembers(name, teams.getPlayers());
                return true;
            default:
                return false;
        }
    }

    /** Sends, after the current packet, every stand label and tab name that changed. */
    private void refreshAll(PacketSendEvent event, Session session, NameTags tags, String fakeName) {
        String viewerName = viewerName(session);
        List<WrapperPlayServerEntityMetadata> stands = null;
        for (int slot = 0; slot < tags.tagCapacity(); slot++) {
            NameTags.Tag tag = tags.tagSlot(slot);
            if (tag != null && tags.refresh(tag, viewerName)) {
                if (stands == null) {
                    stands = new ArrayList<>();
                }
                stands.add(new WrapperPlayServerEntityMetadata(tag.standId, standLabel(tag)));
            }
        }
        List<WrapperPlayServerPlayerInfo.PlayerData> tab = null;
        for (UUID uuid : tags.tabEntries()) {
            String label = tags.tabLabelToSend(uuid);
            if (label != null) {
                if (tab == null) {
                    tab = new ArrayList<>();
                }
                tab.add(tabEntry(uuid, fakeName, label));
            }
        }
        if (stands == null && tab == null) {
            return;
        }
        User user = session.user();
        List<WrapperPlayServerEntityMetadata> standPackets = stands;
        List<WrapperPlayServerPlayerInfo.PlayerData> tabEntries = tab;
        event.getTasksAfterSend().add(() -> {
            if (standPackets != null) {
                for (WrapperPlayServerEntityMetadata p : standPackets) {
                    user.sendPacketSilently(p);
                }
            }
            if (tabEntries != null) {
                user.sendPacketSilently(new WrapperPlayServerPlayerInfo(
                        WrapperPlayServerPlayerInfo.Action.UPDATE_DISPLAY_NAME, tabEntries));
            }
        });
    }

    private static String legacy(LegacyComponent text) {
        return text == null ? "" : text.getLegacy();
    }

    private static NameTags.Visibility visibility(WrapperPlayServerTeams.ScoreBoardTeamInfo info) {
        WrapperPlayServerTeams.NameTagVisibility v = info.getTagVisibility();
        return v == null ? NameTags.Visibility.ALWAYS : NameTags.Visibility.of(v.getId());
    }

    private static boolean seeFriendlyInvisibles(WrapperPlayServerTeams.ScoreBoardTeamInfo info) {
        WrapperPlayServerTeams.OptionData o = info.getOptionData();
        return o != null && (o.getByteValue() & 0x02) != 0;
    }

    // Adventure's Component is not on the compile path (PacketEvents may relocate it): reflection.

    private Object displayName(WrapperPlayServerPlayerInfo.PlayerData entry) {
        try {
            return getDisplayName.invoke(entry);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("tab display name", e);
        }
    }

    private void setDisplayName(WrapperPlayServerPlayerInfo.PlayerData entry, String legacyText) {
        try {
            setDisplayName.invoke(entry, fromLegacy.invoke(null, legacyText));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("tab display name", e);
        }
    }

    private WrapperPlayServerPlayerInfo.PlayerData tabEntry(UUID uuid, String fakeName, String legacyText) {
        try {
            return newPlayerData.newInstance(fromLegacy.invoke(null, legacyText), new UserProfile(uuid, fakeName),
                    GameMode.SURVIVAL, 0);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("tab display name", e);
        }
    }

    private static String viewerName(Session session) {
        return session.user().getName();
    }
}
