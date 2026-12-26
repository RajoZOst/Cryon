package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnLivingEntity;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/**
 * The anti-ESP shield on the wire (docs/checks/anti-esp.md): what a 1.8.8 server sends about another player, byte for
 * byte through the outbound bridge, and what the viewer's client gets of it.
 */
class EspShieldTest {

    private static final int VIEWER = 1;
    private static final int OTHER = 2;
    private static final UUID OTHER_ID = new UUID(3L, 4L);
    /** Metadata headers: the type in the top three bits (0 byte, 2 int, 3 float), the index below. */
    private static final int HEALTH = 3 << 5 | 6;
    private static final int POTION_COLOR = 2 << 5 | 7;
    private static final int ABSORPTION = 3 << 5 | 17;

    /** Every option on, equipment too. */
    private ShieldSettings settings = ShieldSettings.defaults().with(ShieldOption.EQUIPMENT, true);
    private final SessionRegistry sessions = new SessionRegistry(null);
    private final OutboundBridge bridge;
    private final User viewer;
    /** What the shield sent of its own accord, each packet as "type body". */
    private final List<PacketWrapper<?>> silent = new ArrayList<>();
    /** Reads the next packet before the bridge does, as another listener may; null: nobody. */
    private Consumer<PacketSendEvent> readFirst;

    EspShieldTest() throws ReflectiveOperationException {
        ModernWire.Api.install(ServerVersion.V_1_8_8);
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                // The shield logs what it could not rewrite and sends it as it was.
                throw new AssertionError(record.getMessage(), record.getThrown());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        bridge = new OutboundBridge(sessions, new EspShield(sessions, () -> settings, logger), new PistonMoveLog(),
                new FailureLog(logger));
        viewer = user("Viewer", new UUID(1L, 2L), ClientVersion.V_1_8);
        join(user("Other", OTHER_ID, ClientVersion.V_1_8), OTHER);
    }

    private User user(String name, UUID id, ClientVersion version) {
        return new User(new EmbeddedChannel(new ChannelInboundHandlerAdapter()), ConnectionState.PLAY, version,
                new UserProfile(id, name)) {
            @Override
            public void sendPacketSilently(PacketWrapper<?> packet) {
                silent.add(packet);
            }
        };
    }

    /** The player's session begins, as in the join event. */
    private void join(User user, int entityId) throws ReflectiveOperationException {
        Session session = new Session(user, false, -1, 0.0F, new ModernWire.Engine(Protocols.V1_8));
        session.setSpoofNames(settings.names());
        session.sink().serverJoinGame(System.nanoTime(), entityId);
        put("byUser", user, session);
        put("byUuid", user.getUUID(), session);
        put("byName", user.getName(), session);
    }

    @SuppressWarnings("unchecked")
    private void put(String map, Object key, Session session) throws ReflectiveOperationException {
        Field f = SessionRegistry.class.getDeclaredField(map);
        f.setAccessible(true);
        ((Map<Object, Session>) f.get(sessions)).put(key, session);
    }

    // ---- the wire --------------------------------------------------------------------------------------------------

    /** A packet from the server to the viewer: the body its client gets, or null if it gets none. */
    private ByteBuf send(PacketTypeCommon type, Consumer<ByteBuf> body) {
        return send(viewer, type, body);
    }

    private ByteBuf send(User to, PacketTypeCommon type, Consumer<ByteBuf> body) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(ClientVersion.V_1_8));
        int start = buf.readableBytes();
        body.accept(buf);
        ByteBuf sent = buf.copy(start, buf.readableBytes() - start);
        Sent event = new Sent(to.getChannel(), to, buf);
        event.markForReEncode(false); // as the plugin sets PacketEvents up
        if (readFirst != null) {
            readFirst.accept(event);
        }
        bridge.onPacketSend(event);
        if (event.isCancelled()) {
            sent = null;
        } else if (event.needsReEncode()) {
            PacketWrapper<?> packet = event.getLastUsedWrapper();
            packet.buffer = sent = Unpooled.buffer();
            packet.write();
        }
        if (event.hasTasksAfterSend()) {
            event.getTasksAfterSend().forEach(Runnable::run);
        }
        return sent;
    }

    private static final class Sent extends PacketSendEvent {
        Sent(Object channel, User user, Object buf) {
            super(channel, user, null, buf, true);
        }
    }

    private static ByteBuf string(ByteBuf out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        ByteBufHelper.writeVarInt(out, b.length);
        return out.writeBytes(b);
    }

    private static String string(ByteBuf in) {
        byte[] b = new byte[ByteBufHelper.readVarInt(in)];
        in.readBytes(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    /** {@code S1C}: entries are header, value, header, value. */
    private ByteBuf metadata(int entityId, Object... entries) {
        return send(PacketType.Play.Server.ENTITY_METADATA, out -> {
            ByteBufHelper.writeVarInt(out, entityId);
            entries(out, entries);
        });
    }

    private static void entries(ByteBuf out, Object... entries) {
        for (int i = 0; i < entries.length; i += 2) {
            out.writeByte((Integer) entries[i]);
            Object value = entries[i + 1];
            if (value instanceof Byte) {
                out.writeByte((Byte) value);
            } else if (value instanceof Integer) {
                out.writeInt((Integer) value);
            } else {
                out.writeFloat((Float) value);
            }
        }
        out.writeByte(0x7F);
    }

    /** Index and value of every entry, as text. */
    private static String entries(ByteBuf in) {
        Map<Integer, Object> all = new TreeMap<>();
        for (int header = in.readUnsignedByte(); header != 0x7F; header = in.readUnsignedByte()) {
            Object value;
            if (header >> 5 == 0) {
                value = in.readByte();
            } else if (header >> 5 == 2) {
                value = in.readInt();
            } else {
                assertEquals(3, header >> 5);
                value = in.readFloat();
            }
            all.put(header & 31, value);
        }
        return all.toString();
    }

    private static String entriesOf(int entityId, ByteBuf packet) {
        assertNotNull(packet);
        assertEquals(entityId, ByteBufHelper.readVarInt(packet));
        return entries(packet);
    }

    /** {@code S0C} of the other player with these metadata entries. */
    private ByteBuf spawn(Object... entries) {
        return send(PacketType.Play.Server.SPAWN_PLAYER, out -> {
            ByteBufHelper.writeVarInt(out, OTHER);
            out.writeLong(OTHER_ID.getMostSignificantBits()).writeLong(OTHER_ID.getLeastSignificantBits());
            out.writeInt(320).writeInt(2048).writeInt(320).writeByte(0).writeByte(0).writeShort(0);
            entries(out, entries);
        });
    }

    private static String spawned(ByteBuf packet) {
        assertEquals(OTHER, ByteBufHelper.readVarInt(packet));
        packet.skipBytes(16 + 12 + 2 + 2);
        return entries(packet);
    }

    // ---- health and effects ----------------------------------------------------------------------------------------

    @Test
    void aHealthThatChangesTellsNothing() throws ReflectiveOperationException {
        join(viewer, VIEWER);
        assertEquals("{0=0, 6=20.0, 7=0, 17=0.0}", spawned(spawn(0, (byte) 0, HEALTH, 13.5F, POTION_COLOR, 0x7FB8B8,
                ABSORPTION, 4.0F)));
        // Each of these packets would say: now.
        assertNull(metadata(OTHER, HEALTH, 9.0F));
        assertNull(metadata(OTHER, HEALTH, 12.0F, ABSORPTION, 0.0F));
        assertNull(metadata(OTHER, POTION_COLOR, 0));
        assertEquals("{0=2}", entriesOf(OTHER, metadata(OTHER, HEALTH, 11.0F, 0, (byte) 2)));
        // The own health, and a mob's.
        assertEquals("{6=9.0}", entriesOf(VIEWER, metadata(VIEWER, HEALTH, 9.0F)));
        assertEquals("{6=9.0}", entriesOf(7, metadata(7, HEALTH, 9.0F)));
    }

    /** The death itself is seen by everyone, and the health a dead player gets back. */
    @Test
    void aDeathIsShown() throws ReflectiveOperationException {
        join(viewer, VIEWER);
        spawn(HEALTH, 13.5F);
        assertEquals("{6=0.0}", entriesOf(OTHER, metadata(OTHER, HEALTH, 0.0F)));
        assertEquals("{6=20.0}", entriesOf(OTHER, metadata(OTHER, HEALTH, 7.0F)));
        send(PacketType.Play.Server.ENTITY_STATUS, out -> out.writeInt(OTHER).writeByte(3));
        assertEquals("{6=20.0}", entriesOf(OTHER, metadata(OTHER, HEALTH, 8.0F)));
        assertNull(metadata(OTHER, HEALTH, 9.0F));
        // A new entity on the client.
        assertEquals("{6=20.0}", spawned(spawn(HEALTH, 13.5F)));
        assertNull(metadata(OTHER, HEALTH, 9.0F));
    }

    /** Another listener has decoded the packet: its bytes are read, its wrapper is not. */
    @Test
    void aPacketReadBeforeIsRewrittenToo() throws ReflectiveOperationException {
        join(viewer, VIEWER);
        spawn(HEALTH, 13.5F);
        readFirst = WrapperPlayServerEntityMetadata::new;
        assertNull(metadata(OTHER, HEALTH, 9.0F));
        assertEquals("{0=2}", entriesOf(OTHER, metadata(OTHER, HEALTH, 11.0F, 0, (byte) 2)));
    }

    /** {@code S20} with a value per attribute and one modifier on each. */
    private String attributes(int entityId, String... keys) {
        ByteBuf packet = send(PacketType.Play.Server.UPDATE_ATTRIBUTES, out -> {
            ByteBufHelper.writeVarInt(out, entityId);
            out.writeInt(keys.length);
            for (String key : keys) {
                string(out, key).writeDouble(40.0D);
                ByteBufHelper.writeVarInt(out, 1);
                out.writeLong(5L).writeLong(6L).writeDouble(0.2D).writeByte(2);
            }
        });
        if (packet == null) {
            return null;
        }
        assertEquals(entityId, ByteBufHelper.readVarInt(packet));
        List<String> left = new ArrayList<>();
        for (int n = packet.readInt(); n > 0; n--) {
            left.add(string(packet));
            packet.skipBytes(8);
            packet.skipBytes((16 + 8 + 1) * ByteBufHelper.readVarInt(packet));
        }
        return left.toString();
    }

    @Test
    void attributesThatNameAnEffectAreNotSent() throws ReflectiveOperationException {
        join(viewer, VIEWER);
        spawn(HEALTH, 13.5F);
        assertNull(attributes(OTHER, "generic.maxHealth", "generic.movementSpeed"));
        assertNull(attributes(OTHER, "generic.movementSpeed"));
        assertEquals("[generic.attackDamage]", attributes(OTHER, "generic.maxHealth", "generic.attackDamage"));
        assertEquals("[generic.maxHealth, generic.movementSpeed]",
                attributes(VIEWER, "generic.maxHealth", "generic.movementSpeed"));
        settings = settings.with(ShieldOption.EFFECTS, false);
        assertEquals("[generic.movementSpeed]", attributes(OTHER, "generic.maxHealth", "generic.movementSpeed"));
        settings = settings.with(ShieldOption.HEALTH, false);
        assertEquals("[generic.maxHealth]", attributes(OTHER, "generic.maxHealth"));
    }

    // ---- equipment -------------------------------------------------------------------------------------------------

    @Test
    void howManyAreLeftIsNotSent() throws ReflectiveOperationException {
        join(viewer, VIEWER);
        spawn(HEALTH, 20.0F);
        ByteBuf packet = send(PacketType.Play.Server.ENTITY_EQUIPMENT, out -> {
            ByteBufHelper.writeVarInt(out, OTHER);
            out.writeShort(0).writeShort(368).writeByte(11).writeShort(0).writeByte(0); // ender pearls in hand
        });
        assertEquals(OTHER, ByteBufHelper.readVarInt(packet));
        assertEquals(0, packet.readShort());
        assertEquals(368, packet.readShort());
        assertEquals(1, packet.readByte());
    }

    // ---- scores ----------------------------------------------------------------------------------------------------

    private void objective(User to, String name, String type) {
        send(to, PacketType.Play.Server.SCOREBOARD_OBJECTIVE, out ->
                string(string(string(out, name).writeByte(0), "title"), type));
    }

    private void display(User to, int slot, String name) {
        send(to, PacketType.Play.Server.DISPLAY_SCOREBOARD, out -> string(out.writeByte(slot), name));
    }

    /** {@code S3C}: the value the client gets, or null. */
    private Integer score(User to, String owner, String objective, int value) {
        ByteBuf packet = send(to, PacketType.Play.Server.UPDATE_SCORE, out ->
                ByteBufHelper.writeVarInt(string(string(out, owner).writeByte(0), objective), value));
        return packet == null ? null : value(packet, owner, objective);
    }

    private static int value(ByteBuf packet, String owner, String objective) {
        assertEquals(owner, string(packet));
        assertEquals(0, packet.readByte());
        assertEquals(objective, string(packet));
        return ByteBufHelper.readVarInt(packet);
    }

    /** What the shield sent by itself, as score packets. */
    private List<Integer> silentScores(String owner, String objective) {
        List<Integer> values = new ArrayList<>();
        for (PacketWrapper<?> packet : silent) {
            ByteBuf out = Unpooled.buffer();
            packet.buffer = out;
            packet.write();
            values.add(value(out, owner, objective));
        }
        silent.clear();
        return values;
    }

    /** The login brings the scoreboard before the session: hearts below the name, a number in the list, a sidebar. */
    @Test
    void scoresThatTellAHealthAreHiddenFromTheLoginOn() throws ReflectiveOperationException {
        objective(viewer, "hp", "hearts");
        display(viewer, 2, "hp");
        assertEquals(20, score(viewer, "Other", "hp", 7));
        objective(viewer, "num", "integer");
        display(viewer, 0, "num");
        assertEquals(20, score(viewer, "Other", "num", 14));
        objective(viewer, "side", "integer");
        display(viewer, 1, "side");
        assertEquals(3, score(viewer, "Other", "side", 3));

        join(viewer, VIEWER);
        assertNull(score(viewer, "Other", "hp", 6));
        assertNull(score(viewer, "Other", "num", 12));
        assertEquals(4, score(viewer, "Other", "side", 4));
        // The own score, a line of text, a player who is not here: all as the server sends them.
        assertEquals(5, score(viewer, "Viewer", "hp", 5));
        assertEquals(9, score(viewer, "Nobody", "hp", 9));
        assertEquals(Collections.emptyList(), silent);

        // In the sidebar the client draws it with the real name.
        display(viewer, 1, "num");
        assertEquals(Collections.singletonList(12), silentScores("Other", "num"));
        assertEquals(11, score(viewer, "Other", "num", 11));
    }

    /** A 1.7 client keeps the real names and draws the scores: what it was sent before is put right. */
    @Test
    void a17ClientGetsItsScoresBack() throws ReflectiveOperationException {
        User old = user("Old", new UUID(5L, 6L), ClientVersion.V_1_7_10);
        objective(old, "hp", "hearts");
        display(old, 2, "hp");
        assertEquals(20, score(old, "Other", "hp", 7));
        join(old, 9);
        assertEquals(6, score(old, "Other", "hp", 6));
        assertEquals(Collections.singletonList(7), silentScores("Other", "hp"));
        assertEquals(5, score(old, "Other", "hp", 5));
    }

    // ---- names -----------------------------------------------------------------------------------------------------

    /** A team that came with the login: its colour is on the label, and a name tag it hides stays hidden. */
    @Test
    void teamsOfTheLoginCount() throws ReflectiveOperationException {
        send(PacketType.Play.Server.TEAMS, out -> {
            string(string(string(string(out, "red").writeByte(0), "red"), "\u00a7c"), "\u00a7r");
            string(out.writeByte(3), "never").writeByte(12);
            ByteBufHelper.writeVarInt(out, 1);
            string(out, "Other");
        });
        join(viewer, VIEWER);
        ByteBuf tab = send(PacketType.Play.Server.PLAYER_INFO, out -> {
            ByteBufHelper.writeVarInt(out, 0);
            ByteBufHelper.writeVarInt(out, 1);
            out.writeLong(OTHER_ID.getMostSignificantBits()).writeLong(OTHER_ID.getLeastSignificantBits());
            string(out, "Other").writeByte(0).writeByte(0).writeByte(40).writeByte(0);
        });
        tab.skipBytes(2 + 16);
        assertEquals(ShieldSettings.DEFAULT_FAKE_NAME, string(tab));
        silent.clear();

        spawn(0, (byte) 0, HEALTH, 13.5F);
        WrapperPlayServerSpawnLivingEntity stand = null;
        for (PacketWrapper<?> packet : silent) {
            stand = packet instanceof WrapperPlayServerSpawnLivingEntity ? (WrapperPlayServerSpawnLivingEntity) packet
                    : stand;
        }
        assertNotNull(stand);
        Map<Integer, Object> label = new TreeMap<>();
        for (EntityData<?> d : stand.getEntityMetadata()) {
            label.put(d.getIndex(), d.getValue());
        }
        assertEquals("\u00a7cOther\u00a7r", label.get(2));
        assertEquals((byte) 0, label.get(3), "the server hides this name tag");
        assertTrue((Byte) label.get(0) != 0);
    }

    @Test
    void whatAConnectionWithoutASessionWasSentIsForgottenWithIt() throws ReflectiveOperationException {
        objective(viewer, "hp", "hearts");
        display(viewer, 2, "hp");
        bridge.onUserDisconnect(new com.github.retrooper.packetevents.event.UserDisconnectEvent(viewer));
        join(viewer, VIEWER);
        assertEquals(7, score(viewer, "Other", "hp", 7), "an objective this connection does not know");
    }
}
