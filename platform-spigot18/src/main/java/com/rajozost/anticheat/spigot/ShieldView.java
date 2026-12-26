package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.shield.HiddenScores;
import com.rajozost.anticheat.core.shield.NameTags;
import com.rajozost.anticheat.core.shield.PlayerEntities;

/**
 * What one client was sent of the other players, for the anti-ESP shield. It begins with the connection's first
 * scoreboard packet, which goes out before the session exists ({@link EspShield#beforeSession}). Network thread only.
 */
final class ShieldView {

    /** The entities the client knows as players, and what it holds of each. */
    final PlayerEntities players = new PlayerEntities();
    /** Teams, real names and name stands. */
    final NameTags tags = new NameTags();
    /** Scores that tell a health. */
    final HiddenScores scores = new HiddenScores();
}
