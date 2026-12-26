package com.rajozost.anticheat.core.shield;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static com.rajozost.anticheat.core.shield.HiddenScores.Verdict.DROP;
import static com.rajozost.anticheat.core.shield.HiddenScores.Verdict.FAKE;
import static com.rajozost.anticheat.core.shield.HiddenScores.Verdict.PASS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HiddenScoresTest {

    private static final int LIST = 0;
    private static final int SIDEBAR = 1;
    private static final int BELOW_NAME = 2;
    private static final int RED_SIDEBAR = 15;

    private final HiddenScores scores = new HiddenScores();
    private final List<String> after = new ArrayList<>();
    private final HiddenScores.Sink out = (objective, owner, value) -> after.add(objective + " " + owner + " " + value);

    private List<String> after() {
        List<String> now = new ArrayList<>(after);
        Collections.sort(now);
        after.clear();
        return now;
    }

    /** {@code /scoreboard objectives add hp health}, below the name: as a 1.8 server sends it to a player who joins. */
    @Test
    void aHealthObjectiveTellsNoHealth() {
        scores.created("hp", true);
        scores.displayed(BELOW_NAME, "hp", true, out);
        assertTrue(scores.any());
        assertEquals(FAKE, scores.score("hp", "Target", 7, true));
        for (int health = 8; health <= 24; health++) {
            assertEquals(DROP, scores.score("hp", "Target", health, true), "health " + health);
        }
        assertEquals(PASS, scores.score("hp", "Target", 0, true), "the death shows on the entity too");
        assertEquals(DROP, scores.score("hp", "Target", 0, true));
        assertEquals(FAKE, scores.score("hp", "Target", 3, true));
        assertEquals(Collections.emptyList(), after());
    }

    /** A plugin's own objective, its health a number: hidden from the moment it shows below the names. */
    @Test
    void aNumberBelowTheNameOrInTheTabListIsHiddenToo() {
        for (int slot : new int[]{LIST, BELOW_NAME}) {
            scores.created("n", false);
            assertEquals(PASS, scores.score("n", "Target", 7, true), "shown nowhere: what it is for is not known");
            assertEquals(PASS, scores.score("n", "Other", 0, true));
            scores.displayed(slot, "n", true, out);
            assertEquals(Collections.singletonList("n Target 20"), after());
            assertEquals(DROP, scores.score("n", "Target", 6, true));
            assertEquals(FAKE, scores.score("n", "Other", 5, true));
            scores.removed("n");
        }
    }

    /** What the client draws stays as the server sent it, and the server never repeats what it has sent. */
    @Test
    void theSidebarIsLeftAlone() {
        for (int slot : new int[]{SIDEBAR, RED_SIDEBAR}) {
            scores.created("hp", true);
            scores.displayed(BELOW_NAME, "hp", true, out);
            assertEquals(FAKE, scores.score("hp", "Target", 7, true));
            assertEquals(DROP, scores.score("hp", "Target", 5, true));
            assertEquals(PASS, scores.score("hp", "Full", 20, true));
            scores.displayed(slot, "hp", true, out);
            assertEquals(Collections.singletonList("hp Target 5"), after(), "the real value behind the fake one");
            assertFalse(scores.any(), "nothing to read while every objective is in a sidebar");
            assertEquals(PASS, scores.score("hp", "Target", 4, true));
            scores.displayed(slot, "", true, out);
            assertEquals(Collections.emptyList(), after(), "it was public until now");
            assertTrue(scores.any());
            assertEquals(FAKE, scores.score("hp", "Target", 3, true));
            scores.removed("hp");
        }
    }

    @Test
    void aSidebarOfTextIsNotRead() {
        scores.created("board", false);
        assertTrue(scores.any(), "plugins send the lines before they show it");
        scores.displayed(SIDEBAR, "board", true, out);
        assertFalse(scores.any());
        scores.removed("board");
        assertFalse(scores.any());
        assertEquals(PASS, scores.score("board", "Target", 3, true));
        assertEquals(Collections.emptyList(), after());
    }

    @Test
    void anotherWayToDrawIt() {
        scores.created("x", false);
        assertEquals(PASS, scores.score("x", "Target", 7, true));
        scores.updated("x", true, true, out);
        assertEquals(Collections.singletonList("x Target 20"), after());
        scores.updated("unknown", true, true, out);
        assertEquals(PASS, scores.score("unknown", "Target", 7, true));
    }

    @Test
    void withTheOptionOffEveryScoreIsSent() {
        scores.created("hp", true);
        scores.displayed(LIST, "hp", false, out);
        assertEquals(PASS, scores.score("hp", "Target", 7, false));
        assertEquals(PASS, scores.score("hp", "Target", 7, false));
        // Switched on while the client plays: with the next change.
        assertEquals(FAKE, scores.score("hp", "Target", 6, true));
        assertEquals(DROP, scores.score("hp", "Target", 5, true));
        assertEquals(PASS, scores.score("hp", "Target", 5, false));
        assertEquals(Collections.emptyList(), after());
    }

    /** A proxy names a 1.7 client late: its client draws the scores after all. */
    @Test
    void aViewerWhoKeepsTheRealNamesGetsTheRealScores() {
        scores.created("hp", true);
        scores.displayed(LIST, "hp", true, out);
        scores.score("hp", "Target", 7, true);
        scores.score("hp", "Full", 20, true);
        scores.score("hp", "Dead", 0, true);
        scores.revealAll(out);
        assertEquals(Collections.singletonList("hp Target 7"), after());
        assertFalse(scores.any());
    }

    @Test
    void playersWhoLeaveAndScoresTakenBackAreForgotten() {
        scores.created("hp", true);
        scores.created("kills", false);
        scores.displayed(LIST, "kills", true, out);
        for (String owner : Arrays.asList("Left", "Reset", "ResetAll", "Stays")) {
            scores.score("hp", owner, 7, true);
            scores.score("kills", owner, 3, true);
        }
        scores.left("Left");
        scores.scoreRemoved("hp", "Reset");
        scores.scoreRemoved("", "ResetAll");
        scores.displayed(SIDEBAR, "hp", true, out);
        assertEquals(Collections.singletonList("hp Stays 7"), after());
        assertEquals(FAKE, scores.score("kills", "ResetAll", 4, true));
        assertEquals(DROP, scores.score("kills", "Reset", 4, true));
    }

    /**
     * Any order of packets: what the client draws (a sidebar, the viewer's own score, a line of text) is what the server
     * holds, and in an objective in the tab list, below the name or drawn as hearts no other player's score is ever sent
     * with its real value, or sent again because that changed (once after a sidebar, whose scores were not read).
     */
    @Test
    void aClientBehindTheShield() {
        String[] names = {"A", "B", "C"};
        String[] owners = {"Self", "§eText", "One", "Two", "Three"};
        int hidden = 0;
        int revealed = 0;
        for (int seed = 0; seed < 400; seed++) {
            Random r = new Random(seed);
            HiddenScores shield = new HiddenScores();
            Map<String, Map<String, Integer>> server = new HashMap<>();
            Map<String, Map<String, Integer>> client = new HashMap<>();
            Map<String, Boolean> hearts = new HashMap<>();
            Set<String> told = new HashSet<>();
            String[] slots = new String[19];
            int[] sent = new int[1];
            HiddenScores.Sink sink = (objective, owner, value) -> {
                client.get(objective).put(owner, value);
                sent[0]++;
            };
            for (int step = 0; step < 120; step++) {
                String name = names[r.nextInt(names.length)];
                int kind = r.nextInt(20);
                if (kind == 0 && server.containsKey(name)) {
                    server.remove(name);
                    client.remove(name);
                    hearts.remove(name);
                    for (int i = 0; i < slots.length; i++) {
                        slots[i] = name.equals(slots[i]) ? null : slots[i];
                    }
                    shield.removed(name);
                } else if (kind <= 2 && !server.containsKey(name)) {
                    server.put(name, new HashMap<>());
                    client.put(name, new HashMap<>());
                    hearts.put(name, r.nextBoolean());
                    shield.created(name, hearts.get(name));
                } else if (kind <= 5) {
                    int slot = new int[]{LIST, SIDEBAR, BELOW_NAME, RED_SIDEBAR}[r.nextInt(4)];
                    boolean clear = r.nextInt(3) == 0 || !server.containsKey(name);
                    slots[slot] = clear ? null : name;
                    int before = sent[0];
                    shield.displayed(slot, clear ? "" : name, true, sink);
                    revealed += sent[0] - before;
                } else if (server.containsKey(name)) {
                    String owner = owners[r.nextInt(owners.length)];
                    int value = r.nextInt(30) - 2;
                    server.get(name).put(owner, value);
                    boolean other = !owner.equals("Self") && !owner.startsWith("§");
                    HiddenScores.Verdict v = other && shield.any() ? shield.score(name, owner, value, true) : PASS;
                    boolean secret = other && !sidebar(slots, name)
                            && (hearts.get(name) || name.equals(slots[LIST]) || name.equals(slots[BELOW_NAME]));
                    if (secret && value > 0) {
                        hidden++;
                        boolean held = Integer.valueOf(20).equals(client.get(name).get(owner));
                        boolean again = !told.add(name + " " + owner);
                        assertEquals(held && (again || v == DROP) ? DROP : value == 20 ? PASS : FAKE, v,
                                "seed " + seed + ", step " + step);
                    }
                    if (v != DROP) {
                        client.get(name).put(owner, v == FAKE ? HiddenScores.FAKE_SCORE : value);
                    }
                }
                told.removeIf(t -> !server.containsKey(t.substring(0, 1)) || sidebar(slots, t.substring(0, 1)));
                for (String n : server.keySet()) {
                    if (sidebar(slots, n)) {
                        assertEquals(server.get(n), client.get(n), "seed " + seed + ", step " + step);
                    }
                    for (String own : new String[]{"Self", "§eText"}) {
                        assertEquals(server.get(n).get(own), client.get(n).get(own));
                    }
                }
            }
        }
        assertTrue(hidden > 5_000, hidden + " scores hidden");
        assertTrue(revealed > 500, revealed + " scores sent when an objective moved");
    }

    private static boolean sidebar(String[] slots, String name) {
        for (int i = 0; i < slots.length; i++) {
            if (i != LIST && i != BELOW_NAME && name.equals(slots[i])) {
                return true;
            }
        }
        return false;
    }
}
