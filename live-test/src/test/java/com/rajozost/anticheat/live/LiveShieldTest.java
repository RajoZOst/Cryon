package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;
import com.rajozost.anticheat.live.script.Dummy;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * Anti-ESP on a real server (docs/checks/anti-esp.md): one player is hurt, has effects, a stack in its hand and its
 * health on the scoreboard. Its own client is told the real values; a second client, which writes down every packet
 * about it from its login on, must not be told one of them. {@code -Dlive.scenario=shield}.
 */
class LiveShieldTest {

    private static final String TARGET = "Target";
    private static final int ENDER_PEARL = 368;

    @Test
    void shield() throws Exception {
        if (!"shield".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        try (TestServer server = new TestServer(dir.resolve("server-shield"), cache, java,
                Paths.get(System.getProperty("live.plugin")))) {
            server.helper(Paths.get(System.getProperty("live.helper")));
            // The marker of the migration that once turned an old default equipment off.
            server.start("anti-esp:\n  equipment: true\nmigrations:\n  anti-esp-names-on: true\n");
            // Hearts below the name, a number in the tab list, a sidebar, and a team that hides its name tags.
            for (String c : new String[] {"objectives add hp health", "objectives setdisplay belowName hp",
                    "objectives add num dummy", "objectives setdisplay list num", "objectives add side dummy",
                    "objectives setdisplay sidebar side", "teams add red", "teams option red color red",
                    "teams option red nametagVisibility never", "teams join red " + TARGET,
                    "players set " + TARGET + " num 14", "players set " + TARGET + " side 17"}) {
                server.command("scoreboard " + c);
            }
            Told target = new Told(TARGET, 11L, true);
            join(server, target, 300.5);
            server.command("give " + TARGET + " ender_pearl 11"); // vanilla's command knows no item by its number
            await("the target holds the pearls", () -> {
                int[] hand = target.inventory[36 + target.heldSlot];
                return hand != null && hand[0] == ENDER_PEARL && hand[1] == 11;
            });
            server.command("effect " + TARGET + " 7 1 0"); // 6 damage; peaceful gives one back per second
            await("the target is hurt", () -> target.of("health").stream().anyMatch(h -> (Float) h < 16.0F));

            Told viewer = new Told("Viewer", 22L, false);
            join(server, viewer, 304.5);
            await("the viewer sees the target", () -> !viewer.of("health").isEmpty() && !viewer.of("side").isEmpty());
            for (String e : new String[] {"21 1000 4", "1 1000 2", "22 1000 3", "6 1 2", "7 1 1"}) {
                // Health Boost, Speed, Absorption, then healed and hurt again: each in a tick of its own.
                server.command("effect " + TARGET + " " + e);
                Thread.sleep(200);
            }
            server.command("scoreboard players set " + TARGET + " num 9");
            await("the target has the effects", () -> target.of("effects").contains(21)
                    && target.of("attributes").contains("generic.maxHealth=40.0") && target.of("num").contains(9)
                    && target.of("health").stream().anyMatch(h -> (Float) h > 20.0F));
            Thread.sleep(2000);
            server.command("scoreboard players set " + TARGET + " side 18");
            await("the sidebar", () -> viewer.of("side").contains(18));
            System.out.println("Target: " + target);
            System.out.println("Viewer: " + viewer);

            assertEquals("[20.0]", viewer.of("health").toString());
            assertEquals("[0.0]", viewer.of("absorption").toString());
            assertEquals("[0]", viewer.of("potion").toString());
            assertEquals(0, viewer.changes, "packets that say that a value changed");
            assertEquals("[]", viewer.of("effects").toString());
            assertEquals("[]", viewer.of("attributes").toString());
            assertEquals("[20]", viewer.of("hp").toString());
            assertEquals("[20]", viewer.of("num").toString());
            assertEquals("[17, 18]", viewer.of("side").toString());
            assertEquals("[1]", viewer.of("pearls").toString());
            assertEquals("[\u00a7cTarget\u00a7r shown=0]", viewer.of("label").toString());
            assertTrue(target.of("absorption").contains(16.0F) && target.of("hp").size() > 2, target::toString);

            // A death is seen, and nothing of the life after it.
            server.command("kill " + TARGET);
            await("the target dies", () -> viewer.of("health").contains(0.0F));
            await("and comes back", () -> target.respawns > 0);
            Thread.sleep(1500);
            assertEquals("[0.0, 20.0]", viewer.of("health").toString());

            target.disconnect();
            viewer.disconnect();
            server.close();
            List<String> log = server.output(0);
            assertFalse(log.stream().anyMatch(l -> l.contains("WARN") && l.contains("Anti-ESP")), () -> String.join("\n", log));
            List<String> errors = LiveServerTest.pluginErrors(log);
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    private static void join(TestServer server, Bot bot, double x) throws Exception {
        bot.connect("127.0.0.1", server.port);
        await(bot.name + " joins", () -> bot.spawned);
        server.command("tp " + bot.name + " " + x + " 4 300.5 0 0");
        Thread.sleep(4000); // for the first 3 s nothing hurts a player
    }

    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 300 && !done.getAsBoolean(); i++) {
            Thread.sleep(100);
        }
        assertTrue(done.getAsBoolean(), what);
    }

    /** A bot that writes down what its client is told about the target: itself, or a player it is shown. */
    private static final class Told extends Bot {
        private static final UUID ABOUT = Connection.offlineUuid(TARGET);
        private final boolean self;
        private int id = -1;
        private int stand = -1;
        /** Every value of a kind once. */
        private final Map<String, Set<Object>> told = new TreeMap<>();
        /** Health, absorption and potion values that came after the player appeared, without its death. */
        volatile int changes;

        Told(String name, long seed, boolean self) {
            super(name, seed, new Dummy());
            this.self = self;
        }

        synchronized Set<Object> of(String kind) {
            Set<Object> values = told.get(kind);
            return values == null ? new TreeSet<>() : new TreeSet<>(values);
        }

        private synchronized void tell(String kind, Object value) {
            told.computeIfAbsent(kind, k -> new TreeSet<>()).add(value);
        }

        @Override
        public synchronized String toString() {
            return told.toString();
        }

        @Override
        protected void receive(int packet, Buf in) {
            read(packet, Buf.wrap(in.toArray(), 0, in.readable()));
            super.receive(packet, in);
        }

        private void read(int packet, Buf in) {
            switch (packet) {
                case 0x01: // Join Game
                    id = self ? in.readInt() : id;
                    break;
                case 0x04: { // Entity Equipment
                    if (in.readVarInt() == id && in.readShort() == 0) {
                        int[] item = in.readItem();
                        if (item[0] == ENDER_PEARL) {
                            tell("pearls", item[1]);
                        }
                    }
                    break;
                }
                case 0x0C: { // Spawn Player
                    int spawned = in.readVarInt();
                    if (in.readUuid().equals(ABOUT)) {
                        id = spawned;
                        in.skip(12 + 2 + 2);
                        metadata(in.readMetadata());
                    }
                    break;
                }
                case 0x0F: { // Spawn Mob: the only one here is the target's name stand
                    stand = in.readVarInt();
                    in.skip(1 + 12 + 3 + 6);
                    label(in.readMetadata());
                    break;
                }
                case 0x1C: { // Entity Metadata
                    int about = in.readVarInt();
                    if (about == id) {
                        Map<Integer, Object> entries = in.readMetadata();
                        changes += metadata(entries);
                    } else if (about == stand && stand != -1) {
                        label(in.readMetadata());
                    }
                    break;
                }
                case 0x1D: // Entity Effect
                    if (in.readVarInt() == id) {
                        tell("effects", in.readByte());
                    }
                    break;
                case 0x20: // Entity Properties
                    if (in.readVarInt() == id) {
                        for (int n = in.readInt(); n > 0; n--) {
                            String key = in.readString();
                            double base = in.readDouble();
                            double value = base;
                            for (int m = in.readVarInt(); m > 0; m--) {
                                in.readUuid();
                                double amount = in.readDouble();
                                value += in.readByte() == 0 ? amount : base * amount;
                            }
                            tell("attributes", key + "=" + value);
                        }
                    }
                    break;
                case 0x3C: { // Update Score
                    if (in.readString().equals(TARGET) && in.readByte() == 0) {
                        String objective = in.readString();
                        tell(objective, in.readVarInt());
                    }
                    break;
                }
                default:
                    break;
            }
        }

        /** Notes the values, and returns how many of them tell something new to a client that knows the player. */
        private int metadata(Map<Integer, Object> entries) {
            int values = 0;
            for (Map.Entry<Integer, Object> e : entries.entrySet()) {
                String kind = e.getKey() == 6 ? "health" : e.getKey() == 17 ? "absorption" : e.getKey() == 7 ? "potion"
                        : e.getKey() == 8 ? "ambient" : null;
                if (kind != null) {
                    tell(kind, e.getValue());
                    values++;
                }
            }
            return values;
        }

        private void label(Map<Integer, Object> entries) {
            if (entries.containsKey(2) && entries.containsKey(3)) {
                tell("label", entries.get(2) + " shown=" + entries.get(3));
            }
        }
    }
}
