package com.rajozost.anticheat.core.shield;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Scoreboard scores that tell another player's health, for one viewer who knows the others under the shared fake name
 * ({@link NameTags}). The client looks the number in the tab list and below a name up by the name in the profile, so it
 * draws none for a renamed player: what the server sends under the real name only serves a client that reads the
 * packet. Such a score is sent as {@link #FAKE_SCORE} while it is above 0, and once: repeated, it would tell each time
 * the real one changes.
 *
 * <p>Hidden are the scores of an objective drawn as hearts (in vanilla the criterion {@code health}, and only that) and
 * of any other in the tab list or below the name, where plugins show the health as a number. An objective in a sidebar
 * is drawn with every name in it and stays as the server sends it; the real values behind the fake ones are kept for
 * the moment it moves there. Only players on this server are remembered, and only for objectives in no sidebar.
 *
 * <p>Owned by the viewer's network thread.
 */
public final class HiddenScores {

    /** What another player's hidden score reads: full health, as the entity shows it. */
    public static final int FAKE_SCORE = (int) MetadataSpoof.FAKE_HEALTH;

    /** Display slots of 1.8: 0 the tab list, 1 the sidebar, 2 below the name, 3 to 18 the sidebar of a team colour. */
    private static final int SLOTS = 19;
    private static final int BY_NAME = 1 | 1 << 2;

    /** What happens to a score packet. */
    public enum Verdict {
        /** Sent as it is. */
        PASS,
        /** Sent with {@link #FAKE_SCORE}. */
        FAKE,
        /** Not sent: the client holds the fake score already. */
        DROP
    }

    /** Takes the scores to send after the packet at hand. */
    public interface Sink {
        void score(String objective, String owner, int value);
    }

    private static final class Score {
        int real;
        int sent;
    }

    private static final class Objective {
        final String name;
        boolean hearts;
        /** A bit per display slot it is shown in. */
        int slots;
        /** Other players' scores, by name, while it is in no sidebar. */
        final Map<String, Score> scores = new HashMap<>();

        Objective(String name) {
            this.name = name;
        }

        boolean inSidebar() {
            return (slots & ~BY_NAME) != 0;
        }

        boolean hidden() {
            return !inSidebar() && (hearts || slots != 0);
        }
    }

    private final Map<String, Objective> objectives = new HashMap<>();
    private final Objective[] shown = new Objective[SLOTS];
    /** Objectives in no sidebar. */
    private int followed;

    /** Whether a score packet is to be read at all: false on a server with nothing but a sidebar. */
    public boolean any() {
        return followed > 0;
    }

    // ---- objectives (S3B, S3D) ------------------------------------------------------------------------------------

    /** Mode 0: a new objective, shown nowhere yet. */
    public void created(String name, boolean hearts) {
        removed(name);
        Objective o = new Objective(name);
        o.hearts = hearts;
        objectives.put(name, o);
        followed++;
    }

    /** Mode 1. */
    public void removed(String name) {
        Objective o = objectives.remove(name);
        if (o == null) {
            return;
        }
        if (!o.inSidebar()) {
            followed--;
        }
        for (int i = 0; i < SLOTS; i++) {
            if (shown[i] == o) {
                shown[i] = null;
            }
        }
    }

    /** Mode 2: another way to draw it. */
    public void updated(String name, boolean hearts, boolean hide, Sink out) {
        Objective o = objectives.get(name);
        if (o == null) {
            return;
        }
        boolean before = o.hidden();
        o.hearts = hearts;
        if (hide && !before && o.hidden()) {
            cover(o, out);
        }
    }

    /** The objective a slot shows from now on; an empty or unknown name clears it. */
    public void displayed(int slot, String name, boolean hide, Sink out) {
        if (slot < 0 || slot >= SLOTS) {
            return;
        }
        Objective before = shown[slot];
        Objective next = objectives.get(name);
        if (before == next) {
            return;
        }
        shown[slot] = next;
        if (before != null) {
            slots(before, before.slots & ~(1 << slot), hide, out);
        }
        if (next != null) {
            slots(next, next.slots | 1 << slot, hide, out);
        }
    }

    private void slots(Objective o, int slots, boolean hide, Sink out) {
        boolean sidebar = o.inSidebar();
        boolean hidden = o.hidden();
        o.slots = slots;
        if (sidebar != o.inSidebar()) {
            followed += sidebar ? 1 : -1;
        }
        if (o.inSidebar()) {
            reveal(o, out);
        } else if (hide && !hidden && o.hidden()) {
            cover(o, out);
        }
    }

    /** Scores that went out before the objective came where nobody but a cheat reads them. */
    private static void cover(Objective o, Sink out) {
        for (Map.Entry<String, Score> e : o.scores.entrySet()) {
            Score s = e.getValue();
            if (s.sent > 0 && s.sent != FAKE_SCORE) {
                s.sent = FAKE_SCORE;
                out.score(o.name, e.getKey(), FAKE_SCORE);
            }
        }
    }

    /** The client draws them all from now on: the real ones where it holds a fake, and nothing to remember. */
    private static void reveal(Objective o, Sink out) {
        for (Map.Entry<String, Score> e : o.scores.entrySet()) {
            Score s = e.getValue();
            if (s.sent != s.real) {
                out.score(o.name, e.getKey(), s.real);
            }
        }
        o.scores.clear();
    }

    // ---- scores (S3C) ---------------------------------------------------------------------------------------------

    /**
     * A new value for {@code owner}, another player on this server (not the viewer, whose own score is drawn, and no
     * line of text or NPC, which keep their names).
     */
    public Verdict score(String objective, String owner, int value, boolean hide) {
        Objective o = objectives.get(objective);
        if (o == null || o.inSidebar()) {
            return Verdict.PASS;
        }
        boolean fake = hide && o.hidden();
        int send = fake && value > 0 ? FAKE_SCORE : value;
        Score s = o.scores.get(owner);
        boolean held = s != null && s.sent == send;
        if (s == null) {
            s = new Score();
            o.scores.put(owner, s);
        }
        s.real = value;
        s.sent = send;
        return fake && held ? Verdict.DROP : send == value ? Verdict.PASS : Verdict.FAKE;
    }

    /** The server takes a score back: of one objective, or of all with an empty name. */
    public void scoreRemoved(String objective, String owner) {
        if (objective == null || objective.isEmpty()) {
            left(owner);
            return;
        }
        Objective o = objectives.get(objective);
        if (o != null) {
            o.scores.remove(owner);
        }
    }

    /** Another player's tab entry went: its score stays on the client as it is, and nothing is remembered. */
    public void left(String owner) {
        if (followed == 0) {
            return;
        }
        for (Objective o : objectives.values()) {
            o.scores.remove(owner);
        }
    }

    // ---- the viewer ------------------------------------------------------------------------------------------------

    /** The viewer keeps the real names after all (a 1.7 client), so its client draws the scores: the real ones again. */
    public void revealAll(Sink out) {
        for (Objective o : objectives.values()) {
            reveal(o, out);
        }
        clear();
    }

    /** Join game: the client starts with an empty scoreboard. */
    public void clear() {
        objectives.clear();
        Arrays.fill(shown, null);
        followed = 0;
    }
}
