package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowConfirmation;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A server tick that replaces the stack in hand and writes nothing else: the outbound bridge adds a transaction behind
 * it, so a use the client starts in its next tick is known to come after it.
 */
class SlotTransactionTest {

    private static final long TICK = 50_000_000L;

    private final EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
    /** The transactions on their way to the client. */
    private final ArrayDeque<Short> written = new ArrayDeque<>();
    private final List<Violation> raised = new ArrayList<>();
    private final Session session;
    private final OutboundBridge bridge;
    private final User user;
    private long now = System.nanoTime();

    SlotTransactionTest() throws ReflectiveOperationException {
        ModernWire.Api.install(ServerVersion.V_1_8_8);
        user = new User(channel, ConnectionState.PLAY, ClientVersion.V_1_8, new UserProfile(new UUID(1L, 2L), "t")) {
            @Override
            public void sendPacket(PacketWrapper<?> packet) {
                written.add(((WrapperPlayServerWindowConfirmation) packet).getActionId());
                write(PacketType.Play.Server.WINDOW_CONFIRMATION, buf -> {
                    packet.buffer = buf;
                    packet.write();
                });
            }
        };
        session = new Session(user, false, -1, 0.0F, new ModernWire.Engine(Protocols.V1_8) {
            @Override
            public PacketWrapper<?> transaction(short id) {
                return new WrapperPlayServerWindowConfirmation(0, id, false);
            }
        });
        SessionRegistry sessions = new SessionRegistry(null);
        Field byUser = SessionRegistry.class.getDeclaredField("byUser");
        byUser.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<User, Session> users = (Map<User, Session>) byUser.get(sessions);
        users.put(user, session);
        Logger logger = Logger.getAnonymousLogger();
        bridge = new OutboundBridge(sessions, new EspShield(sessions, ShieldSettings::defaults, logger),
                new PistonMoveLog(), new FailureLog(logger));
        session.register(new BadPacketsChecks(CheckConfig::defaults, raised::add));
        session.packets.markInWorld();
        session.sink().serverJoinGame(now, 1);
        session.sink().clientHeldItemChange(now, 0);
        session.sink().clientEntityAction(now, ConnectionEvents.ACTION_START_SPRINTING);
        clientTick();
    }

    /** A packet to the client, read by the bridge, and what the bridge does behind it. */
    private void write(PacketTypeCommon type, Consumer<ByteBuf> body) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(ClientVersion.V_1_8));
        body.accept(buf);
        Sent event = new Sent(channel, user, buf);
        bridge.onPacketSend(event);
        if (event.hasTasksAfterSend()) {
            event.getTasksAfterSend().forEach(Runnable::run);
            channel.runPendingTasks();
        }
    }

    /** The client reads everything written so far. */
    private void answer() {
        while (!written.isEmpty()) {
            session.sink().clientTransaction(now, 0, written.poll(), true);
        }
    }

    private void clientTick() {
        now += TICK;
        session.sink().clientFlying(now, true, 0.5D, 64.0D, 0.5D, false, 0.0F, 0.0F, true);
    }

    /** NoSlow: blocks in the tick after the packet, and its sprint goes on. */
    private void blockAndSprintOn() {
        answer();
        session.sink().traceItemUse(now, ConnectionEvents.USE_BLOCK);
        session.sink().clientBlockPlace(now, ConnectionEvents.PLACE_FACE_USE_ITEM);
        for (int i = 0; i < 4; i++) {
            clientTick();
        }
        assertEquals(1, raised.stream().filter(v -> v.check == CheckType.BADPACKETS_G).count(), raised.toString());
    }

    @Test
    void blockRightAfterASlotPacketIsJudged() {
        session.packets.sendTransaction(); // the server tick's own
        write(PacketType.Play.Server.SET_SLOT, buf -> sword(buf.writeByte(0).writeShort(36)));
        assertEquals(2, written.size());
        blockAndSprintOn();
    }

    @Test
    void blockRightAfterAnInventoryPacketIsJudged() {
        session.packets.sendTransaction();
        write(PacketType.Play.Server.WINDOW_ITEMS, buf -> {
            buf.writeByte(0).writeShort(45);
            for (int slot = 0; slot < 45; slot++) {
                sword(buf);
            }
        });
        assertEquals(2, written.size());
        blockAndSprintOn();
    }

    /** Another slot ends nothing. */
    @Test
    void otherSlotsAddNoTransaction() {
        write(PacketType.Play.Server.SET_SLOT, buf -> sword(buf.writeByte(0).writeShort(37)));
        write(PacketType.Play.Server.SET_SLOT, buf -> sword(buf.writeByte(0).writeShort(9)));
        assertEquals(0, written.size());
    }

    private static void sword(ByteBuf buf) {
        buf.writeShort(276).writeByte(1).writeShort(12).writeByte(0);
    }

    private static final class Sent extends PacketSendEvent {
        Sent(Object channel, User user, Object buf) {
            super(channel, user, null, buf, true);
        }
    }
}
