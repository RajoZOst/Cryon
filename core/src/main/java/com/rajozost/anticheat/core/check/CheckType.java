package com.rajozost.anticheat.core.check;

/**
 * Every released sub-check, with everything about it that is not code: what alerts say, what the menu says, and its
 * {@link Rule} (default settings, what it may do and how much it counts). A new rule is one entry here. IDs never
 * change meaning once released; a replaced algorithm gets a new letter, so logs stay interpretable (design §5.J).
 */
public enum CheckType {

    /** The attack's target was beyond reach along every legitimate look ray. */
    REACH_A("Reach", "A", "ray distance beyond reach",
            "The aim line's distance to the target is over reach.",
            Rule.of(Rule.REACH).proof().clearAt(0.25D).mitigates().bans().exact()),
    /** The attack's target was beyond reach from the eye in any direction (rotation-free lower bound). */
    REACH_B("Reach", "B", "nearest-point distance beyond reach",
            "Even the target's closest point is over reach.",
            Rule.of(Rule.REACH).proof().clearAt(0.25D).mitigates().bans().exact()),
    /**
     * A right click on an entity (C02 INTERACT_AT hit point) beyond reach: the mouse-over finds no entity there.
     *
     * <p>ReachC: exact distance of the right click's hit point; weight 1-2 like ReachA, decay per right click within
     * reach; the second is confirmed.
     */
    REACH_C("Reach", "C", "right-clicked an entity beyond reach (aura AutoBlock range)",
            "Right-clicked a player or mob further away than reach (aura AutoBlock range).",
            Rule.of(2.5D, 0.05D, 0.0D)),
    /** No legitimate look ray hits the target's vanilla hitbox. */
    HITBOX_A("Hitbox", "A", "look ray misses the hitbox",
            "The aim line does not hit the hitbox.",
            Rule.of(Rule.REACH).proof().clearAt(0.25D).mitigates().bans().exact()),
    /**
     * The look ray reaches the vanilla hitbox only beyond reach, a slightly grown box would be hit within reach, and
     * the player shows no reach that only longer reach explains (Hitboxes with a small value).
     */
    HITBOX_B("Hitbox", "B", "look ray reaches the hitbox within reach only if it is grown",
            "The aim line only hits within reach if the hitbox is bigger.",
            Rule.of(Rule.REACH).proof().clearAt(0.25D).mitigates().bans().statistical()),
    /** Attack packets in an order the 1.8.9 client never sends: no arm swing, after sprint/sneak, or after the tick. */
    KILLAURA_A("KillAura", "A", "attack packet order a vanilla client never sends",
            "Attack packets in an order vanilla never sends.",
            Rule.standard().proof().mitigates().bans().exact()),
    /** Rotations in combat that are not whole mouse steps, while the player's other rotations are. */
    KILLAURA_D("KillAura", "D", "combat rotation not made by a mouse",
            "Combat rotation not made by a mouse.",
            Rule.standard().validated().clearAt(0.25D)),
    /**
     * An attack in a tick that began with an item in use (sword block, bow), or in the tick of a release or after an
     * item use: {@code Minecraft.runTick} drops every attack click while an item is in use (AutoBlock).
     */
    KILLAURA_E("KillAura", "E", "attacked while blocking or using an item",
            "Hit while the sword was blocking (AutoBlock) or in the same tick as a block.",
            Rule.of(Rule.USE_ATTACK).mitigates().statistical()),
    /** Every part of the target box is hidden behind a layer of full blocks from every possible eye point. */
    WALL_A("Wall", "A", "attack through a solid wall",
            "Attack through a solid wall.",
            Rule.standard().mitigates().bans().statistical()),
    /** Every line of sight from every possible eye point to the target enters another player's box first. */
    WALL_B("Wall", "B", "attack through another player or a painting",
            "Attack through another player, a painting or an item frame.",
            Rule.standard().mitigates().bans().statistical()),
    /** Every look ray the client may have aimed along that reaches the target hits full blocks first. */
    WALL_C("Wall", "C", "attack aimed through a solid wall",
            "Aimed through a solid wall, even though a small part of the target could be seen.",
            Rule.standard().mitigates().bans().statistical()),
    /**
     * The client ran more ticks than 20 per second of its own clock allow.
     *
     * <p>Timer checks judge every client tick (20 per second) instead of every attack, so decay is per tick and margin
     * is in milliseconds. See {@code docs/checks/timer.md}.
     */
    TIMER_A("Timer", "A", "client ticks faster than 20 per second",
            "The client ticks faster than 20 per second.",
            Rule.of(2.5D, 0.002D, 50.0D).proof().mitigates().bans().exact().setsBack()),
    /** The client ran fewer ticks than 20 per second while it kept processing packets. */
    TIMER_B("Timer", "B", "client ticks slower than 20 per second",
            "The client ticks slower than 20 per second.",
            Rule.of(2.5D, 0.002D, 300.0D).validated().lagSensitive().mitigates().bans().statistical()),
    /**
     * Over many seconds the client's ticks arrive ever earlier against their schedule (lowest arrival offset falls),
     * while the round trip does not: a slow timer (1-5%) that TimerA's per-tick lead does not reach yet.
     */
    /** Inbound packets (transactions too) held back again and again while attacking, with the client's ticks smooth. */
    BACKTRACK_A("Backtrack", "A", "incoming packets held back while fighting",
            "Incoming packets held back during combat.",
            Rule.of(Rule.LAG).validated().clearAt(200.0D).lagSensitive().mitigates().bans().statistical()),
    /** Inbound packets held back for a large share of 10 s, with the client's ticks smooth; fighting or not. */
    BACKTRACK_B("Backtrack", "B", "incoming packets held back much of the time",
            "Incoming packets held back a large part of the time, also out of combat.",
            Rule.of(Rule.LAG).validated().clearAt(200.0D).lagSensitive().mitigates().bans().statistical()),
    /** Short inbound holds that begin right after an attack and are released right after the next attack tick. */
    BACKTRACK_C("Backtrack", "C", "incoming packets held from one hit to the next",
            "Incoming packets held back briefly from one hit to the next.",
            Rule.of(Rule.LAG).validated().clearAt(200.0D).lagSensitive().mitigates().bans().statistical()),
    // BacktrackD ("ping rises while fighting") was retired 2026-12-20: BacktrackE and BacktrackG caught every trace
    // and red team attack it caught. The ID is never reused.
    /**
     * The hit connects only on positions the target had already left longer ago than the attacker's own connection
     * explains (floor round trip, its calm jitter, interpolation).
     *
     * <p>BacktrackE: decay per judged (held-back) hit, margin in blocks beyond reach on the positions within the ping
     * window. Log only (no alert) while new: every failed hit is already refused by hit validation, and a legit player
     * on a bad downlink who fights from the first second fails it during their holds (simulator; see
     * backtrack-fakelag.md).
     */
    BACKTRACK_E("Backtrack", "E", "hit on a position the target left beyond the ping window",
            "Hits only land where the opponent stood longer ago than the player's ping explains. The hit "
                    + "is rejected (no damage, no knockback). Log only.",
            Rule.of(2.5D, 0.05D, 0.0D).logOnly().clearAt(0.25D).lagSensitive().statistical()),
    /**
     * Answers to own transactions wait for the target's next move: held while it moves away (smart Backtrack); or the
     * answer after a tick's entity moves is late against the one right before them, tick after tick.
     */
    BACKTRACK_F("Backtrack", "F", "answers waited for the target's moves (smart Backtrack)",
            "Answers were late when the opponent moved away next and early when it came closer, or the "
                    + "answer sent after others moved was held back and the one before it not: the client claims to "
                    + "see others later (smart Backtrack), at any ping.",
            Rule.of(2.5D, 0.002D, 0.0D).noMitigation()),
    /** The fastest answer rises by the same amount in fight after fight (a constant Backtrack while fighting). */
    BACKTRACK_G("Backtrack", "G", "fastest answer slower in fight after fight",
            "The fastest answer is slower in fight after fight than out of combat: a fixed Backtrack, from "
                    + "a few milliseconds in 3 fights to 60 ms+ in 2, at any ping.",
            Rule.of(Rule.LAG).clearAt(50.0D).lagSensitive().noMitigation()),
    /** Outbound packets held back and released in bursts again and again while attacking. */
    FAKELAG_A("FakeLag", "A", "own packets held back while fighting",
            "Own packets held back during combat.",
            Rule.of(Rule.LAG).validated().clearAt(200.0D).lagSensitive().mitigates().bans().statistical()),
    /** A keep-alive answered ahead of an own transaction written before it, while held ticks kept coming. */
    FAKELAG_C("FakeLag", "C", "keep-alive answered ahead of own packets held back",
            "Keep-alive sent past own packets that were held back.",
            Rule.of(Rule.LAG).validated().clearAt(20.0D).mitigates().statistical()),
    /**
     * Own packets held, or the whole client stopped, until an own attack or until the target is in reach, stall after
     * stall (FakeLag flush on attack, LagRange).
     */
    FAKELAG_D("FakeLag", "D", "own packets held until the target is in reach or hit",
            "Own packets held, or the whole client stopped, until the player attacks or the target is in "
                    + "reach, stall after stall (FakeLag with flush on attack, LagRange), at any ping.",
            Rule.of(Rule.LAG).clearAt(500.0D)),
    BLINK_B("Blink", "B", "own packets held back while the connection was proven to work",
            "Ticks held back while the connection provably worked.",
            Rule.of(Rule.LAG).validated().clearAt(2000.0D).mitigates().bans().statistical().setsBack()),
    /** Own packets held back for the same fraction of a second again and again, back to back (short fixed Blink). */
    BLINK_D("Blink", "D", "own packets held back for the same short time many times in a row",
            "Ticks held back under a second, equally long many times in a row.",
            Rule.of(Rule.LAG).validated().mitigates().statistical().setsBack()),
    /** Own packets held back for 2 s or more while the client handled the server's packets on time (long Blink). */
    BLINK_E("Blink", "E", "own packets held back for a long time while the game kept running",
            "Ticks held back for 2 s or more while the client handled the server's packets on time (long "
                    + "blink, e.g. from spawn to a safe zone).",
            Rule.of(Rule.LAG).validated().mitigates().statistical().setsBack()),
    /** Two full-burst stalls of 0.6 s or more within 30 s at a low ping, any length, any direction (repeated Blink). */
    BLINK_F("Blink", "F", "own packets held back for over half a second twice within 30 s",
            "Ticks held back over half a second twice in 30 s at low ping, whatever the length and "
                    + "direction (repeated blink).",
            Rule.of(Rule.LAG).validated().mitigates().statistical().setsBack()),
    /** The server's packets held after the client's machine received them, while it kept ticking (Blink In). */
    BLINK_G("Blink", "G", "server packets held back after they reached the client (Blink In)",
            "The server's packets held back after the client's machine received them, while the player "
                    + "keeps ticking (Blink In). Linux and direct connection only (not behind a proxy).",
            Rule.of(Rule.LAG).validated()),
    /**
     * Jump resets in the exact knockback tick, again and again, without the early jumps a human's anticipation gives
     * (a jump-reset module answering the packet).
     *
     * <p>VelocityE judges every knockback on the ground (decay per knockback without a failure). Margin is the most
     * early jumps per exact jump reset among the last 50 that still fails: 0, since 0.05 flagged a simulated human who
     * jump-resets 60 % exactly once in 300 sessions (Drip Legit: 1 early jump in 46 resets). See {@code
     * docs/checks/velocity.md}.
     */
    VELOCITY_E("Velocity", "E", "jump reset exactly on every knockback (jump-reset module)",
            "Jumps exactly in the knockback tick again and again, but never too early (jump reset module, "
                    + "e.g. Drip Legit).",
            Rule.of(2.5D, 0.1D, 0.0D).noMitigation()),
    /**
     * A hit on a player in the very tick the client applies its knockback (x/z x0.6) far more often than the player's
     * own hit rate in the ticks before allows: attack-reduce velocity modules.
     *
     * <p>VelocityG fails a hit in the knockback tick while that many such hits among the last 40 knockbacks are less
     * likely than 10^-margin under the player's own hit rate in the ticks before them; each knockback tick without a
     * hit takes decay off. See {@code docs/checks/velocity.md}.
     */
    VELOCITY_G("Velocity", "G", "hit exactly in the knockback tick again and again (attack-reduce velocity)",
            "Hits exactly in the tick the knockback lands, far more often than the player's own click rate "
                    + "allows (the hit cuts 40 % of the knockback: attack-reduce velocity).",
            Rule.of(2.5D, 0.25D, 6.0D).noMitigation()),
    /**
     * Jumps from the ground in the very tick the client applies its knockback far more often than in the tick before
     * it: a jump-reset module, also one that jumps at random in fights so that VelocityE sees early jumps.
     *
     * <p>VelocityI fails a jump in the knockback tick while that many such jumps among the last 100 knockbacks are
     * less likely than 10^-margin under the jump rate in the tick before them (x4, the sharpest anticipation allowed);
     * each knockback tick standing without a jump takes decay off. See {@code docs/checks/velocity.md}.
     */
    VELOCITY_I("Velocity", "I",
            "jumped exactly in the knockback tick far more often than a tick early (jump-reset module)",
            "Jumps in the very tick the knockback lands far more often than a tick before it (jump reset "
                    + "module, also one that hops at random to hide it).",
            Rule.of(2.5D, 0.25D, 6.0D).noMitigation()),
    /**
     * Left clicks averaged over 5 s of client ticks above the configured rate.
     *
     * <p>AutoClickerA judges once per second, so decay is per second, and margin is the click-rate cap in clicks per
     * second. See {@code docs/checks/autoclicker.md}.
     */
    AUTOCLICKER_A("AutoClicker", "A", "clicks faster than the allowed rate",
            "Clicks faster than the allowed rate.",
            Rule.of(2.5D, 0.25D, 22.0D).validated().clearAt(5.0D).mitigates().bans().statistical()),
    /**
     * AutoClickerB judges every 20 click intervals, so decay is per judgement, and margin is the highest rate of a
     * 2-tick gap after a 2-tick gap, relative to the share of 2-tick gaps, that fails.
     */
    AUTOCLICKER_B("AutoClicker", "B", "clicks spaced by a program: slow gaps never come in pairs",
            "Clicks spread by a program: long pauses never come in pairs.",
            Rule.of(2.5D, 0.5D, 0.10D).validated().mitigates().bans().statistical()),
    /**
     * AutoClickerC judges every tick, failing at most every 5 ticks: margin is the highest click rate over the last
     * half second that passes (34: 17 clicks; legit corpus at most 14, 16 with a light clicker), and decay is per
     * passed tick.
     */
    AUTOCLICKER_C("AutoClicker", "C", "clicks far faster than a human for half a second",
            "Clicks far faster than a human for half a second.",
            Rule.of(2.5D, 0.05D, 34.0D).validated().clearAt(5.0D)),
    /**
     * AutoClickerD judges every 10 click intervals, so decay is per judgement, and margin is the highest share of
     * exactly 1-tick intervals among the last 100 that passes (legit corpus at most 0.80).
     */
    AUTOCLICKER_D("AutoClicker", "D", "clicks in every tick, too evenly for a hand",
            "Clicks in almost every tick: too even for a hand.",
            Rule.of(2.5D, 0.25D, 0.83D).bans()),
    /**
     * 12.5+ clicks per second where every one of 100 click intervals is one of the two whole ticks around the mean,
     * for 5 judgements in a row (140 intervals): a hand that fast adds a double click or a longer gap.
     *
     * <p>AutoClickerE judges every 10 click intervals (decay per judgement). Margin is the most click intervals of the
     * last 100 that may lie outside the two whole ticks around their mean while the step still counts as tight (0:
     * none).
     */
    AUTOCLICKER_E("AutoClicker", "E", "fast clicks with no human outlier gaps",
            "Fast clicks without a single double click or long gap: no hand.",
            Rule.of(2.5D, 0.5D, 0.0D).mitigates().bans()),
    /**
     * 5-10.5 clicks per second whose 100 click intervals vary at most {@code margin} ticks² more than whole ticks
     * force, for 8 judgements in a row (170 intervals): a fixed delay with a few milliseconds of jitter.
     *
     * <p>AutoClickerG judges every 10 click intervals (decay per judgement). Margin is the highest variance (ticks²)
     * of the last 100 intervals above the whole-tick minimum that still counts as steady (legit corpus at least 0.34).
     */
    AUTOCLICKER_G("AutoClicker", "G", "slower clicks with a fixed delay",
            "5-10 clicks/s on a fixed delay: steadier than a hand.",
            Rule.of(2.5D, 0.5D, 0.15D)),
    /**
     * {@code margin} blocks of 50 click intervals in a row with the same shortest and longest interval (2+ ticks
     * apart): a random delay between fixed bounds.
     *
     * <p>AutoClickerH judges every block of 50 click intervals (decay per block). Margin is the number of blocks in a
     * row with the same bounds that fails (legit corpus at most 4).
     */
    AUTOCLICKER_H("AutoClicker", "H", "click gaps always between the same bounds",
            "Click gaps always between the same shortest and longest: a random delay with bounds.",
            Rule.of(2.5D, 0.5D, 3.0D).mitigates().bans()),
    /**
     * A run of more than {@code margin} single clicks in consecutive ticks (exactly 20 clicks per second), and a
     * second such run within 20 s: a clicker held down for moments at a time.
     *
     * <p>AutoClickerI: margin is the longest run of single clicks in consecutive ticks (1-tick intervals) that does
     * not count (legit corpus and archive: two runs of 9 within 20 s, never two of 10). A failure needs a second
     * counted run within 20 s and adds {@code HeldRule.FAIL_WEIGHT} (2.5), so it is confirmed at once;
     * decay is per counted run with no other one in the window.
     */
    AUTOCLICKER_I("AutoClicker", "I", "clicked in every tick again and again: a clicker held down",
            "A click in every tick again and again: a clicker held down for moments.",
            Rule.of(2.5D, 0.5D, 9.0D).mitigates().bans()),
    /**
     * At 10+ clicks per second, a slow click gap two or more ticks above the usual one is as common as the gap a tick
     * shorter, and not one gap is 1-3 ticks longer: a random delay with a bounded drop (Vape Extra/Extra+).
     *
     * <p>AutoClickerJ judges every 10 click intervals (decay per judgement). Margin is the number of shelf-and-cliff
     * judgements in a row from which each one fails (legit corpus and archive: 0; Vape Extra+ 7-21).
     */
    AUTOCLICKER_J("AutoClicker", "J", "slow click gaps that stop dead at a fixed longest gap",
            "Slow click gaps that stop dead at one longest gap: a random delay with a fixed drop.",
            Rule.of(2.5D, 0.5D, 4.0D).bans()),
    /**
     * InventoryWalkA judges walking ticks in an open window: margin is the walking ticks a window needs before it
     * fails, decay is per window closed without a failure. See {@code docs/checks/inventory.md}.
     */
    INVENTORY_WALK_A("InventoryWalk", "A", "moved as if walking while an inventory was open",
            "Moved as if walking with an inventory open.",
            Rule.of(2.5D, 0.5D, 5.0D).setsBack()),
    /**
     * The camera turned while a window was on screen for the whole tick (no mouse look with a screen open).
     *
     * <p>InventoryWalkB: each turn with a window open adds 2 (the second within a few windows is confirmed); margin is
     * the degrees a turn may have (0: exact, the client sends the same float); decay is per window closed.
     */
    INVENTORY_WALK_B("InventoryWalk", "B", "turned the camera while an inventory was open",
            "Turned the camera with an inventory open (the mouse does not steer the camera in a GUI).",
            Rule.of(2.5D, 0.5D, 0.0D).mitigates().statistical()),
    /**
     * A tick with a window on screen that the movement engine explains only with movement keys or a jump.
     *
     * <p>InventoryWalkC: a failure weighs 1-2 (2 at 0.05 blocks); decay per judged tick; margin = blocks.
     */
    INVENTORY_WALK_C("InventoryWalk", "C", "walked or jumped while an inventory was open",
            "Walked or jumped with an inventory open: the movement needs keys, which a GUI releases (InvMove).",
            Rule.of(3.0D, 0.05D, 0.0D).mitigates().statistical()),
    /**
     * Client ticks slower on the way down after a jump than on the ground while fighting (timer criticals).
     *
     * <p>CriticalsC judges every combat jump once 10 are measured: margin is the share by which the median fall must
     * run slower than real time and than the ground, decay is per passed jump. See {@code docs/checks/criticals.md}.
     */
    CRITICALS_C("Criticals", "C", "client ticks slower on the way down while fighting",
            "The client ticks slower on the way down after a jump during combat.",
            Rule.of(2.5D, 0.25D, 0.04D).clearAt(25.0D).lagSensitive()),
    /** An attack in the air let through ahead of its tick, or a client that answered but did not tick (lag crits). */
    CRITICALS_D("Criticals", "D", "attack sent while its own movement was held back",
            "Hit sent while movement was held back in the air.",
            Rule.standard().lagSensitive()),
    /**
     * Inbound packets held 15+ ms from the own knockback on, on nearly every knockback (short Knockback Delay).
     *
     * <p>KnockbackDelayB judges every knockback whose two neighbouring answers arrived: decay is per knockback that
     * was not held, margin is extra milliseconds of hold required. See {@code docs/checks/knockback-delay.md}.
     */
    KNOCKBACK_DELAY_B("KnockbackDelay", "B", "held its own knockback back a little, every time",
            "Held back its knockback slightly, every time.",
            Rule.of(2.5D, 0.25D, 0.0D).validated().clearAt(200.0D).lagSensitive().mitigates().bans().statistical()),
    /**
     * Inbound packets held 100+ ms from the own knockback on, with smooth ticks, on more of the last 100 knockbacks
     * than the connection's own rate of such holds explains: rare long holds that never make 3 of 10.
     *
     * <p>KnockbackDelayC fails a held knockback while that many held ones among the last 100 are less likely than
     * 10^-margin under the connection's own rate of holds; a held one that is not takes decay off.
     */
    KNOCKBACK_DELAY_C("KnockbackDelay", "C", "held its own knockback back far more often than its connection lags",
            "Holds back its knockback now and then, far more often than its connection lags (rare long holds).",
            Rule.of(2.5D, 0.25D, 6.0D).lagSensitive().noMitigation()),
    /**
     * The client's ticks after its own knockback come later against its tick schedule than after its other transaction
     * answers, on more of the last 100 knockbacks than the connection's own rate explains (a timer slowed on the hit
     * and caught up after).
     *
     * <p>KnockbackDelayD fails a knockback whose ticks came late while that many late ones among the last 100 are less
     * likely than 10^-margin under the connection's own rate after its other answers; a late one that is not takes
     * decay off.
     */
    KNOCKBACK_DELAY_D("KnockbackDelay", "D", "slowed its own ticks right after its knockback",
            "Slows its own ticks right after its knockback and catches up later (timer on the hit).",
            Rule.of(2.5D, 0.25D, 6.0D).lagSensitive().noMitigation()),
    /**
     * Inbound packets held from the own knockback on while the client also stopped ticking, on more of the last 100
     * knockbacks than the connection's own rate of such frozen holds on its other answer pairs explains.
     *
     * <p>KnockbackDelayE: as KnockbackDelayC, for holds with the client's ticks stopped (frozen holds) against the
     * connection's own rate of them on its other answer pairs.
     */
    KNOCKBACK_DELAY_E("KnockbackDelay", "E", "froze and held its own knockback back far more often than it lags",
            "Froze and held back its knockback far more often than its connection lags (holds hidden "
                    + "behind stopped ticks).",
            Rule.of(2.5D, 0.25D, 6.0D).lagSensitive().noMitigation()),
    /**
     * Yaw turned away 2-5 ticks before the hit and back in its tick (Vape HitFlick).
     *
     * <p>KnockbackDisplaceB: a turned yaw held 2-5 ticks before the hit.
     */
    KNOCKBACK_DISPLACE_B("KnockbackDisplace", "B", "held its yaw turned away until the hit",
            "Kept yaw turned away until the hit.",
            Rule.of(2.5D, 0.05D, 38.0D).off().clearAt(45.0D)),
    /**
     * A returned flick around a hit whose turns away and back were an angle added to the mouse's own yaw.
     *
     * <p>KnockbackDisplaceC: a returned flick (held up to 10 ticks) whose turns are not whole mouse steps; margin is
     * the smallest flick in degrees. Off with A and B from 2026-11-17 until it was shown live-safe; on again since
     * 2026-12-19: a hand only turns by whole steps (0 failures on every trace). A and B stay off. See {@code
     * docs/checks/knockback-displace.md}.
     */
    KNOCKBACK_DISPLACE_C("KnockbackDisplace", "C", "turned its yaw away for the hit by an angle no mouse made",
            "Yaw turned away for the hit at an angle no mouse made.",
            Rule.of(2.5D, 0.05D, 15.0D).mitigates()),
    /**
     * A block finished before the ticks since its START could have broken it with the held item (FastMine).
     *
     * <p>FastBreakA judges every timed break: decay is per break that passed, margin the share faster than vanilla
     * that still passes (0 = exactly vanilla; ticks are counted, not timed, so the model has no jitter to absorb). See
     * {@code docs/checks/fastbreak.md}.
     */
    FASTBREAK_A("FastBreak", "A", "broke a block faster than its hardness and tool allow",
            "Broke a block faster than hardness and tool allow.",
            Rule.of(2.05D, 0.1D, 0.0D).validated().clearAt(1.0D).bans().statistical().cancelsItself()),
    /** Block clicks one tick apart, many in a row: a held button clicks every 4th tick (FastPlace delay 0). */
    FASTPLACE_A("FastPlace", "A", "clicked blocks every tick",
            "Clicked every tick many times in a row (held button: every 4th).",
            Rule.standard().cancelsItself()),
    /** Two block clicks in one tick at different targets: one tick's clicks share one pick (Scaffold, multi-place). */
    FASTPLACE_B("FastPlace", "B", "clicked two different blocks in one tick",
            "Clicked two different blocks in the same tick.",
            Rule.standard().bans().exact().cancelsItself()),
    /** Clicks exactly 2 or 3 ticks apart, many in a row: a held button clicks every 4th tick (FastPlace delay 1-3). */
    FASTPLACE_C("FastPlace", "C", "clicked blocks at a steady pace faster than a held button",
            "Clicked at a fixed beat every 2nd or 3rd tick many times in a row (held button: every 4th).",
            Rule.standard().cancelsItself()),
    /** A block click on a face whose plane the eye was behind: a ray cannot enter a face from behind. */
    SCAFFOLD_A("Scaffold", "A", "clicked a block face it could not see",
            "Clicked a block face the eyes were behind.",
            Rule.standard().clearAt(0.5D).cancelsItself()),
    /** A block click whose hit point no ray along the tick's look passes through (no or late rotation). */
    SCAFFOLD_B("Scaffold", "B", "clicked a block point it was not looking at",
            "Clicked a point it was not looking at.",
            Rule.standard().clearAt(0.5D).cancelsItself()),
    /** A block click whose hit point is beyond the block reach (4.5, 5.0 in creative). */
    SCAFFOLD_C("Scaffold", "C", "clicked a block out of reach",
            "Clicked a block further away than 4.5 blocks.",
            Rule.standard().clearAt(1.0D).cancelsItself()),
    /**
     * A block click inside a look held 1-3 ticks that the player turned into and straight back out of (silent).
     *
     * <p>ScaffoldD: +1 per snapped click, decay per click with a calm look; margin = degrees added to the snap.
     *
     * <p>Second rule (own buffer, these settings): 8+ bridge blocks in a row placed from the ground without shift while
     * walking straight off each edge, each hit only with the pitch of its click's own tick: each fails 1.25 from the
     * 8th, decay per judged block without the turn; margin = degrees the earlier pitch is moved towards the click's.
     */
    SCAFFOLD_D("Scaffold", "D", "turned to the block only for the click and straight back",
            "Turned towards the block only for the click and straight back (silent rotations).",
            Rule.of(2.5D, 0.25D, 0.0D).cancelsItself()),
    /**
     * Clicks on the same 1/16 point of each new block although the last look would land elsewhere (computed aim).
     *
     * <p>ScaffoldE: +1 per click on the same cell from the second repeat in a row, decay per click that moved its aim
     * to a new cell; confirmed at the fifth repeat as before; margin = blocks.
     */
    SCAFFOLD_E("Scaffold", "E", "aimed at the same point of every new block",
            "Hit the same point on every new block, even though the aim had to move (computed aim).",
            Rule.of(3.5D, 1.0D, 0.0D).cancelsItself()),
    /**
     * A block click on air, a liquid or fire as the client held it: the look ray never stops there.
     *
     * <p>ScaffoldF: exact, a failure weighs 2, decay per click on a block that was there; the second is confirmed.
     */
    SCAFFOLD_F("Scaffold", "F", "clicked air or a liquid (no block there to click)",
            "Clicked air, water, lava or fire, which the crosshair can never stop on (AirPlace, LiquidPlace).",
            Rule.of(2.5D, 0.05D, 0.0D).cancelsItself()),
    /**
     * ScaffoldH: exact (the hit point lies on the named face of a full cube), a failure weighs 2; the second is
     * confirmed.
     */
    SCAFFOLD_H("Scaffold", "H", "clicked a point that is not on the face it named",
            "Clicked a point that is not on the block face it named (the block goes where the crosshair "
                    + "could not put it).",
            Rule.of(2.5D, 0.05D, 0.0D).noMitigation()),
    /**
     * The look came back bit for bit to the one it had before turning 30+ degrees (yaw) and 10+ (pitch) away for a
     * block click: silent rotations that hand the camera's own look back.
     *
     * <p>ScaffoldI: an exact return weighs 1, a click no return covered removes 0.25; the fifth return in a row is
     * confirmed.
     */
    SCAFFOLD_I("Scaffold", "I", "came back to the exact look it had before turning to the block",
            "Turned away to place a block and came back to exactly the same look as before (silent rotations).",
            Rule.of(4.5D, 0.25D, 0.0D).noMitigation()),
    /** A block click (open, use, place) or dig whose every line of sight from the eye crosses full blocks first. */
    INTERACT_A("Interact", "A", "used or dug a block through a wall",
            "Used or dug a block through a wall of full blocks.",
            Rule.standard().cancelsItself()),
    /** A block click or dig whose every line of sight from the eye enters another player's box first. */
    INTERACT_B("Interact", "B", "used or dug a block through a player",
            "Used or dug a block through another player.",
            Rule.standard().cancelsItself()),
    /** A dig (START or FINISH) of a block farther from the eye than the block reach (4.5, 5.0 in creative). */
    INTERACT_C("Interact", "C", "dug a block out of reach",
            "Dug a block further away than 4.5 blocks.",
            Rule.standard().cancelsItself()),
    /** A dig of a block no ray along the tick's look enters (Nuker, digging without turning, freecam). */
    INTERACT_D("Interact", "D", "dug a block it was not looking at",
            "Dug a block it was not looking at.",
            Rule.standard().cancelsItself()),
    /** A keep-alive answered after a transaction the server wrote later than it (keep-alive answers held back). */
    PINGSPOOF_A("PingSpoof", "A", "keep-alive answered after a later transaction",
            "Answered a keep-alive after a transaction sent later.",
            Rule.standard().proof().clearAt(20.0D).mitigates().bans().exact()),
    /** A keep-alive answer whose id the server never sent (made up, or answered twice). */
    PINGSPOOF_B("PingSpoof", "B", "keep-alive answered that was never sent",
            "Answered a keep-alive the server never sent.",
            Rule.standard().proof().mitigates().bans().exact()),
    /**
     * The game's round trip far above the network's (kernel TCP round trip read on the proxy): packets held in the
     * game.
     *
     * <p>PingSpoofC: margin is the milliseconds the game's fastest round trip may exceed the kernel's (one client
     * frame and scheduling); decay is per sample under it. See {@code docs/checks/pingspoof.md}.
     */
    PINGSPOOF_C("PingSpoof", "C", "game ping far above the network's own ping (packets held in the client)",
            "The game's ping far above the network's own ping (the server's TCP measurement): packets held "
                    + "back in the client (FakeLag/Backtrack). Requires Linux and a direct connection.",
            Rule.of(2.5D, 0.05D, 40.0D).clearAt(140.0D)),
    /**
     * Transactions answered long after the client's machine acknowledged them, again and again (dynamic FakeLag).
     *
     * <p>PingSpoofD: margin = ms a transaction may wait after the kernel ACK (a 10 fps frame plus uplink jitter).
     */
    PINGSPOOF_D("PingSpoof", "D", "answers held after the client's machine had acknowledged them",
            "Transaction answers held back long after the client's machine had received them, again and "
                    + "again (FakeLag only in fights). Low ping only.",
            Rule.of(2.5D, 0.1D, 100.0D).clearAt(300.0D).statistical()),
    /**
     * Game ping far above the server-list ping measured just before the join (constant FakeLag/Backtrack).
     *
     * <p>PingSpoofE: margin = ms the fastest game answer may exceed the server-list ping before the join.
     */
    PINGSPOOF_E("PingSpoof", "E", "game ping far above its server-list ping before the join",
            "The in-game ping is far above the ping from the server list right before join (constant "
                    + "FakeLag/Backtrack, also behind TCPShield).",
            Rule.of(2.5D, 0.5D, 60.0D).clearAt(160.0D)),
    /**
     * Game ping far above a keep-alive answered before JoinGame, outside any world (constant FakeLag/Backtrack).
     *
     * <p>PingSpoofF: margin = ms the fastest game answer may exceed the keep-alive answered before JoinGame.
     */
    PINGSPOOF_F("PingSpoof", "F", "game ping far above its ping at login, before the world",
            "The in-game ping is far above the ping measured at login, before the client had a world "
                    + "(constant FakeLag/Backtrack, also on Direct Connect and behind TCPShield).",
            Rule.of(2.5D, 0.5D, 60.0D).clearAt(160.0D)),
    /** An own transaction answer a vanilla client never gives: pending ones skipped, or one never sent or answered. */
    BADPACKETS_A("BadPackets", "A", "transaction answered out of order or never sent",
            "Skipped transactions or answered one that was never sent.",
            Rule.of(Rule.EXACT_TICK).proof().mitigates().bans().exact()),
    /** An own transaction left unanswered for over a second beyond the fastest round trip while ticks kept coming. */
    BADPACKETS_B("BadPackets", "B", "transaction left unanswered while the client kept ticking",
            "Left a transaction unanswered for over a second while it kept ticking.",
            Rule.of(Rule.LAG).clearAt(2000.0D).lagSensitive()),
    /** A pitch beyond +-90, a hotbar slot outside 0-8 or an attack on itself: values a 1.8.9 client cannot send. */
    BADPACKETS_C("BadPackets", "C", "pitch, slot, attack or right-click target a client cannot send",
            "Pitch over 90, hotbar slot outside 0-8, or a hit or right click on itself.",
            Rule.of(Rule.EXACT_TICK).mitigates().statistical()),
    /** A rotation or held-item slot sent again unchanged; the 1.8.9 client sends both only when they change. */
    BADPACKETS_D("BadPackets", "D", "rotation or held slot sent again unchanged",
            "Sent the same rotation or the same hotbar slot again unchanged.",
            Rule.standard().mitigates().statistical()),
    /** 21+ movement packets in a row without a position; the 1.8.9 client sends one at least every 20 ticks. */
    BADPACKETS_E("BadPackets", "E", "movement packets without a position for over 20 ticks",
            "Over 20 movement packets in a row without a position (Freecam).",
            Rule.of(Rule.EXACT_TICK).mitigates().statistical()),
    /** A sent position whose box overlaps a solid full cube that the box at the last sent position did not (Phase). */
    PHASE_A("Phase", "A", "moved into a solid block",
            "Went into a full block it was not in before (vanilla collision always stops).",
            Rule.of(Rule.PHASE).mitigates().setsBack()),
    /** One tick's move that every 1.8.9 path (y, x, z or a step) takes through a solid full cube (VClip/HClip). */
    PHASE_B("Phase", "B", "moved through a solid block",
            "Got through a full block in one tick, which no 1.8.9 movement can.",
            Rule.of(Rule.PHASE).mitigates().setsBack()),
    /** A sent position whose box overlaps any 1.8.9 collision box (door, gate, fence, pane, slab, ...) it did not. */
    PHASE_C("Phase", "C", "moved into a block's collision shape",
            "Went into a door, gate, fence, pane, slab or other block shape it was not in before.",
            Rule.of(Rule.PHASE).mitigates().setsBack()),
    /** One tick's move that every 1.8.9 path takes through any collision box (HClip through a door, pane or fence). */
    PHASE_D("Phase", "D", "moved through a block's collision shape",
            "Got through a door, gate, fence, pane or other block shape in one tick.",
            Rule.of(Rule.PHASE).mitigates().setsBack()),
    /** Two sprint or two sneak actions in one tick; the 1.8.9 client sends at most one of each per tick (NoStop). */
    BADPACKETS_F("BadPackets", "F", "sprint or sneak toggled twice in one tick",
            "Two sprint or two sneak packets in the same tick (NoStop).",
            Rule.of(Rule.EXACT_TICK).mitigates().statistical()),
    /**
     * Sprint resets that stop within a tick of every hit and start the next tick, too often for a hand (WTap).
     *
     * <p>WTapA: a fast reset while 7 of the last 10 were fast adds 1, a slow reset removes {@code decay}. See {@code
     * docs/checks/wtap.md}.
     */
    WTAP_A("WTap", "A", "sprint reset after hits too fast and regular for a hand",
            "Stopped sprinting in the tick of the hit and started again the next tick, 12 of the last 16 resets.",
            Rule.of(2.5D, 1.0D, 0.0D).statistical()),
    /**
     * The same sprint action twice in a row; the 1.8.9 client alternates START and STOP per player entity (NoStop).
     *
     * <p>WTapB: exact, every repeated sprint action fails (weight 1, threshold 2.5, decay per alternating action).
     */
    WTAP_B("WTap", "B", "started sprinting again without stopping (NoStop)",
            "NoStop: sent START_SPRINTING again without STOP in between, so every hit gets sprint "
                    + "knockback. 1.8.9 always alternates between START and STOP.",
            Rule.of(2.5D, 0.05D, 0.0D)),
    /**
     * Stopped sprinting in the very tick of its hits and started again without a double tap, too often for a hand.
     *
     * <p>WTapD: margin = locked resets (stop in the hit tick, start no double tap or echo explains) among the last 20
     * from which each further one fails (weight 1, threshold 2.5, decay 1 per other reset). Legit worst 7 of 20 on
     * every bundled trace. 18 (not lower): with overlapping windows over a long session, a hand locking 27 % of its
     * resets (the highest legit rate, 8 of 30) with lag-1 correlation 0.15 reaches it in 3E-4 of 1,000-reset sessions
     * (about 20 minutes of fighting); 13 would be reached in 42 %. {@code docs/checks/wtap.md}.
     */
    WTAP_D("WTap", "D", "sprint reset locked to the tick of the hit",
            "Stopped sprinting in the very tick of its hit on a player and started again without a double "
                    + "tap or the server's echo, 18 of the last 20 resets.",
            Rule.of(2.5D, 1.0D, 18.0D).statistical()),
    /**
     * Stopped sprinting the same number of ticks after its hits, too regularly for a hand.
     *
     * <p>WTapE: margin = judged resets in a row at one delay (1+ ticks) from which each further one fails (weight 1,
     * threshold 2.5, decay 1 per other reset). Longest run on any bundled trace 5; a hand at one delay in 62 % of its
     * resets (the upper bound for the most regular legit hand, 19 of 41) with lag-1 correlation 0.15 runs 40 in 5E-5
     * of 1,000-reset sessions. A 20-reset window cannot do it: a hand at 46 % reaches 18 of 20 in 2-12 % of sessions.
     */
    WTAP_E("WTap", "E", "sprint reset at a fixed delay after the hit",
            "Stopped sprinting the same number of ticks (1+) after its hit on a player in 40 resets in a row.",
            Rule.of(2.5D, 1.0D, 40.0D).statistical()),
    /**
     * Held its own packets so that its sword block stayed up on the server: through a hit, or between its own hits.
     *
     * <p>BlockHitA: one per episode, decay per tick (0.04 a second), the third within about 25 s confirmed.
     *
     * <p>BlockHitA: a block held through a hit weighs up to 1 (the third within 25 s is confirmed), the sum over the
     * releases that came with the next block 2.5.
     */
    BLOCKHIT_A("BlockHit", "A", "held its packets so that its sword block stayed up (AutoBlock)",
            "Held packets back so that its sword block stayed up on the server: through a hit, or between "
                    + "its own hits (AutoBlock).",
            Rule.of(2.5D, 0.002D, 0.0D).statistical()),
    /**
     * Silent through every hurt-resistance span after its hits, then clicked exactly when the target could be hurt
     * again.
     *
     * <p>HitSelectA: margin is the on-time samples (of 20, none early) from which a sample fails; legit maximum 16, so
     * 17 (2026-12-20, was 18). A failure adds 1 every 5th sample, a sample that does not hold removes {@code decay}.
     * See {@code docs/checks/hitselect.md}.
     */
    HITSELECT_A("HitSelect", "A", "clicked only when the target could take damage (HitSelect)",
            "No click in the 9 ticks after 20 hits in a row (target within reach), next hit in tick 10-12 "
                    + "at least 18 times.",
            Rule.of(2.5D, 0.5D, 17.0D).statistical()),
    /**
     * Silent next to a player until hit, then a click within a tick of the hit, again and again (wait for first hit).
     *
     * <p>HitSelectB: a fast reaction adds 1 while the evidence that the player's own silences do not end so is 100,000
     * to 1; a slow one removes {@code decay}. Only confirmed failures are reported.
     */
    HITSELECT_B("HitSelect", "B", "waited for the first hit, then clicked faster than a reaction",
            "Stood by a player without clicking, got hit and clicked within 1 tick, far more often than "
                    + "its own pauses end so (waits for the first hit).",
            Rule.of(2.5D, 1.0D, 0.0D).statistical()),
    /**
     * A fishing rod reeled in within a tick of the client hearing the bite, again and again (AutoFish).
     *
     * <p>AutoFishA: a reel-in within a tick of the bite adds 1, a slower one removes {@code decay}; the third fast one
     * in a row is confirmed. See {@code docs/checks/autofish.md}.
     */
    AUTOFISH_A("AutoFish", "A", "reeled in faster than a human reacts to a bite",
            "Reeled the rod in at most one tick after the bite, three times in a row.",
            Rule.of(2.5D, 1.0D, 0.0D).statistical().cancelsItself()),
    /**
     * Reeled in on a silent bite (volume-0 splash, 1/8000 hook nudge) sent only to it, which no human perceives.
     *
     * <p>AutoFishB: +1 per bait taken, {@code decay} per bait left alone; three in a row is confirmed. On by default;
     * it writes a fake (silent) bite to the player.
     */
    AUTOFISH_B("AutoFish", "B", "reeled in on a silent bait bite only it was sent",
            "Reeled the rod in on a silent fake bite that only it was sent (bait), three times in a row. "
                    + "Off by default.",
            Rule.of(2.5D, 1.0D, 0.0D).noMitigation()),
    /**
     * The position is not one the 1.8.9 movement code can reach with any input (wrong movement).
     *
     * <p>PredictionA: a failure adds 1 plus up to 1 more at an offset of 0.1 beyond the tolerance, a passed tick takes
     * 0.02 off; confirmed at 3 (two plain failures close together). margin: blocks beyond the tolerance that still
     * pass. See {@code docs/checks/prediction.md}.
     */
    PREDICTION_A("Prediction", "A", "moved where no 1.8.9 input leads",
            "Stood somewhere no 1.8.9 input can lead to (deviation from the predicted position).",
            Rule.of(3.0D, 0.02D, 0.0D).mitigates().setsBack()),
    /** Still sprinting a tick after it started blocking with a sword; 1.8.9 stops sprint while using an item. */
    BADPACKETS_G("BadPackets", "G", "kept sprinting while blocking with a sword",
            "Kept sprinting while blocking with the sword (NoSlow).",
            Rule.of(Rule.EXACT_TICK).mitigates().statistical()),
    /** Attacked, swung, dug or clicked the world while a window was proven open (inventory KillAura). */
    BADPACKETS_H("BadPackets", "H", "attacked or clicked the world with a window open",
            "Hit, swung, dug or clicked with a window open (inventory aura).",
            Rule.standard().mitigates().statistical()),
    /**
     * Jumped again within 3 ticks of the last jump (a 2-block ceiling) more often in a row than a hand tapping space
     * keeps up; jumps where the delay could not matter do not end the run.
     *
     * <p>JumpA: every jump within 3 ticks past 16 in a row adds 1, a jump that waited on the ground takes 1 off; jumps
     * the delay never touched leave the run alone; confirmed at 3. margin: more such jumps in a row that still pass.
     * See {@code docs/checks/jump.md}.
     */
    JUMP_A("Jump", "A", "jumped again within 3 ticks, every time the delay mattered (NoJumpDelay)",
            "Jumped again within 3 ticks of the last jump (2-block ceiling) more than 16 times in a row "
                    + "without ever waiting on the ground; open-ground jumps do not end the run.",
            Rule.of(3.0D, 1.0D, 0.0D).noMitigation()),
    /** The client brand (MC|Brand) names a forbidden client. The client's own word: evidence, not proof. */
    CLIENT_A("Client", "A", "brand of a forbidden client",
            "The brand (MC|Brand) contains a banned client name.",
            Rule.standard().noMitigation()),
    /** The Forge mod list has a forbidden mod. */
    CLIENT_B("Client", "B", "forbidden Forge mod",
            "The Forge mod list has a banned mod.",
            Rule.standard().noMitigation()),
    /** A forbidden plugin channel was registered or used. */
    CLIENT_C("Client", "C", "forbidden plugin channel",
            "Registered or used a banned plugin channel.",
            Rule.standard().noMitigation()),
    /** The brand does not fit the client (spoofed, sent twice, unprintable, missing) or a malformed mod list. */
    CLIENT_D("Client", "D", "brand does not fit the client (spoofed or tampered)",
            "The brand does not match the client (fake, sent twice, missing).",
            Rule.standard().noMitigation()),
    /** Joined with another protocol than 1.8's through ViaVersion/ViaRewind; only Reach/Hitbox judge it. */
    CLIENT_E("Client", "E", "joined with a version only Reach/Hitbox judge (1.9+)",
            "Joined with a version other than 1.8 (Via): only Reach/Hitbox, Timer, Velocity, KillAura, "
                    + "AutoClicker and PredictionA judge it.",
            Rule.standard().noMitigation()),
    /** The Forge version in the mod list belongs to another Minecraft version than the protocol (ViaMCP spoof). */
    CLIENT_F("Client", "F", "Forge version does not fit the joined version (version switcher)",
            "The Forge version does not match the version it joined with (version switcher).",
            Rule.standard().noMitigation()),
    /** The settings packet (C15) is not one 1.8.9 writes (locale, view distance, skin bits) or never came. */
    CLIENT_G("Client", "G", "settings packet not written by a 1.8.9 client (tampered or missing)",
            "The settings packet (C15) is not written by a 1.8.9 client or never came.",
            Rule.standard().noMitigation()),
    /** The brand names a client (Lunar) whose own plugin channel never came: a borrowed brand. */
    CLIENT_H("Client", "H", "brand of a known client without its channel (borrowed brand)",
            "The brand says Lunar, but Lunar's own channel never came (borrowed brand).",
            Rule.standard().noMitigation()),
    /** The client tells together reach the score threshold: one alert with every reason. */
    CLIENT_I("Client", "I", "several client tells together (hidden or spoofed client)",
            "Several client signs together: hidden or forged client (combined score).",
            Rule.standard().noMitigation()),
    /** Reported on-ground where the 1.8.9 movement code proves the sent position is in the air (NoFall spoof). */
    GROUNDSPOOF_A("GroundSpoof", "A", "claimed ground in the air (NoFall)",
            "Said \"on ground\" mid-air where the position is exactly a fall (NoFall: avoids fall damage).",
            Rule.of(Rule.GROUNDSPOOF).dealsFallDamage()),
    /** Reported in the air where the 1.8.9 movement code proves the sent position landed (NoGround, criticals). */
    GROUNDSPOOF_B("GroundSpoof", "B", "claimed air while standing on the ground (NoGround/Criticals)",
            "Said \"in the air\" where the position is exactly a landing on the ground "
                    + "(NoGround/Criticals: free critical hits).",
            Rule.of(Rule.GROUNDSPOOF)),
    /**
     * Dug (START/FINISH) two or more different blocks in one tick; the 1.8.9 client digs one picked block (Nuker).
     *
     * <p>NukerA: exact, a failure weighs 2 so the second Nuker tick within a few judged ticks is confirmed.
     */
    NUKER_A("Nuker", "A", "dug several blocks in one tick",
            "Dug two or more different blocks in one tick (vanilla: one).",
            Rule.of(3.5D, 0.05D, 0.0D).noMitigation()),
    /** START or FINISH on a block that was air, a liquid or fire on the client's screen: no look ray stops there. */
    NUKER_B("Nuker", "B", "dug air or a liquid (no block there to dig)",
            "Started or finished digging air, water, lava or fire, which the crosshair can never stop on.",
            Rule.standard().noMitigation()),
    /** FINISH or ABORT at a block other than the one the client's last unfinished START named (packet mine). */
    NUKER_C("Nuker", "C", "finished or aborted a block it had not started",
            "Finished or aborted a block other than the one it started (vanilla: always the started block).",
            Rule.standard().noMitigation()),
    /**
     * First click in a container window within a tick of the window appearing, again and again (ChestStealer).
     *
     * <p>ChestStealerA: as AutoFishA, the third fast first click in a row is confirmed.
     */
    CHESTSTEALER_A("ChestStealer", "A", "clicked in a chest faster than a human reacts to it opening",
            "Clicked in a chest at most one tick after it opened, three times in a row.",
            Rule.of(2.5D, 1.0D, 0.0D).noMitigation()),
    /**
     * Shift-clicked 4+ different slots in one tick, not a shift double-click (ChestStealer).
     *
     * <p>ChestStealerB: margin adds slots to the 4 that fail; a failure weighs 2, the second is confirmed.
     */
    CHESTSTEALER_B("ChestStealer", "B", "shift-clicked many slots in one tick",
            "Shift-clicked four or more different slots in one tick.",
            Rule.of(3.5D, 0.1D, 0.0D).noMitigation()),
    /**
     * More than 15 aimed clicks on new slots in one second of client ticks (ChestStealer, Refill, InvManager).
     *
     * <p>ChestStealerC: margin adds clicks to the 15 per second; one failure per window weighs 2, the second is
     * confirmed. Log only (2026-12-21) until legit traces of the fastest looting exist: a 16+ cps clicker who sweeps
     * the mouse over a full chest can put every press on a new slot.
     */
    CHESTSTEALER_C("ChestStealer", "C", "clicked more slots in a second than a hand can",
            "Clicked more than 15 different slots in one second (provisional, log only).",
            Rule.of(3.5D, 0.5D, 0.0D).logOnly().noMitigation()),
    /**
     * Rotation that jumps for the tick of an item use and returns to where it was (silent rotation).
     *
     * <p>AutoPotB: margin = degrees allowed between the return and the old rotation; a failure weighs 2, the second is
     * confirmed. A 1.17+ use's own rotation has no margin.
     */
    AUTOPOT_B("AutoPot", "B", "rotation jumped away for an item use and straight back",
            "The aim jumped away for an item use and exactly back, twice.",
            Rule.of(2.5D, 0.5D, 2.0D).noMitigation()),
    /**
     * Over all sessions, most heals (healing potion, soup) came within 2 ticks of the damage before them (AutoPot).
     *
     * <p>AutoPotC: margin = largest legit share of reflex heals (all sessions); a judged share at or under it removes
     * 0.5.
     */
    AUTOPOT_C("AutoPot", "C", "healed faster than a human reacts to damage, over many sessions",
            "Over all sessions, most heals (potion, soup) came within 2 ticks of the hit before them (no "
                    + "human reaction).",
            Rule.of(2.5D, 0.5D, 0.6D).noMitigation()),
    /**
     * Click in the own inventory that was never opened (no C16).
     *
     * <p>RefillA: a click in the own inventory without opening it; a failure weighs 2, the second span is confirmed.
     */
    REFILL_A("Refill", "A", "clicked in the inventory without opening it",
            "Clicked in its inventory without having opened it.",
            Rule.of(2.5D, 0.05D, 0.0D).noMitigation()),
    /**
     * First click in the own inventory faster than a human reacts to it opening.
     *
     * <p>RefillB: as ChestStealerA, the third fast first click in a row is confirmed.
     */
    REFILL_B("Refill", "B", "clicked in the inventory faster than a human reacts to it opening",
            "Clicked in the inventory at most one tick after it opened, three times in a row.",
            Rule.of(2.5D, 1.0D, 0.0D).noMitigation()),
    /**
     * Bow released aimed by a rotation the camera never had: jumped for one tick and straight back (silent aim).
     *
     * <p>FastBowB: margin = degrees allowed between the return and the old rotation; a failure weighs 2, the second is
     * confirmed.
     */
    FASTBOW_B("FastBow", "B", "rotation jumped away for a bow release and straight back",
            "The aim jumped away when the bow was released and exactly back (silent bow aimbot), twice.",
            Rule.of(2.5D, 0.5D, 2.0D).noMitigation()),
    /**
     * Skipped ticks while frames kept running, then made them up faster than normal and hit (TickBase).
     *
     * <p>TickBaseA, TickBaseB: a failure weighs 1.4-2 (a frame proven 100-250 ms after the last tick), so two or three
     * confirm; the decay is per tick (0.6 a minute, vanilla fails once in ~1,000 h of constant fighting with hitches).
     * margin = ms added to A's lead, and to every allowance of the proof (B).
     */
    TICKBASE_A("TickBase", "A", "skipped ticks while running, then made them up and hit",
            "Skipped ticks while frames provably ran (answers to transactions), then made them up and hit.",
            Rule.of(3.0D, 0.0005D, 0.0D).noMitigation()),
    /** TickBaseA's pause with a shorter lead: 2 ticks, or more at a high ping. */
    TICKBASE_B("TickBase", "B", "skipped ticks while running (short pause), then made them up and hit",
            "Like TickBaseA with a shorter proof (a pause of 2 ticks, or more at a high ping).",
            Rule.of(3.0D, 0.0005D, 0.0D).noMitigation()),
    /**
     * Rotation jumped onto the attacked player, on 1.9+ also an end crystal, only for the attack and straight back.
     *
     * <p>KillAuraG: margin = degrees allowed between the return and the rotation before the jump (5 since 2026-12-20;
     * the closest legit return is 11.6); the second is confirmed.
     */
    KILLAURA_G("KillAura", "G", "turned onto its target only for the attack and straight back",
            "The aim jumped onto the target only for the hit and exactly back (silent aura).",
            Rule.of(2.5D, 0.5D, 5.0D)),
    /**
     * Every click next to a player hit, though the crosshair kept leaving it: clicks only on target (triggerbot).
     *
     * <p>KillAuraI judges every click next to a player (fails at most every 10): margin is the fewest times the
     * crosshair left the player within the 50 clicks for a window without a miss to fail (legit at most 2).
     */
    KILLAURA_I("KillAura", "I", "clicked only while the crosshair was on a player (triggerbot)",
            "Only clicks when the aim is on a player (triggerbot): no misses even when the target slides "
                    + "out, or only misses while the aim is on the target.",
            Rule.of(2.5D, 0.05D, 3.0D)),
    /**
     * Keys turned against every turn of the sent yaw: the walk follows a hidden camera (Movement fix).
     *
     * <p>KillAuraH: a failure is already 11 of 16 fitting key changes; the third in a row confirms.
     */
    KILLAURA_H("KillAura", "H", "turned its keys against every rotation (silent aura Movement fix)",
            "The keys turn against every single rotation, so the walking follows a hidden camera (silent "
                    + "aura with Movement fix).",
            Rule.of(2.5D, 0.1D, 0.0D).noMitigation()),
    /**
     * Entity right click (C02 INTERACT/INTERACT_AT) that Minecraft.rightClickMouse cannot send (aura AutoBlock).
     *
     * <p>KillAuraJ: exact packet rules, no margin; the second failure is confirmed.
     */
    KILLAURA_J("KillAura", "J", "right-clicked a player with packets a vanilla click cannot send (aura AutoBlock)",
            "Right-click on a player with packets a vanilla click cannot send (aura AutoBlock with interact).",
            Rule.of(2.5D, 0.05D, 0.0D).mitigates()),
    // KillAuraB and N (caught by the others too), K (fake player behind the view) and L (copy of a guard): deleted
    // 2026-12-23 (docs/checks/removed.md). The IDs are never reused.
    /**
     * Three different players attacked within 10 ticks, each with its own swing, by turns no hand keeps up (switch
     * aura).
     *
     * <p>KillAuraM: one failure per 10-tick window with 3 + margin different targets, decay per tick with attacks; the
     * second within a fight is confirmed.
     */
    KILLAURA_M("KillAura", "M", "attacked three different players, turning between them faster than a hand keeps up",
            "Hit three different players within half a second, each hit with its own swing, and went on "
                    + "turning from one to the next faster than a hand keeps up (switch aura).",
            Rule.of(2.5D, 0.05D, 0.0D)),
    /** Item use released (C07) while no item was in use (fake unblock, NoSlow release spam). */
    BADPACKETS_I("BadPackets", "I", "released an item it was not using",
            "Released an item (C07) it was not using (fake unblock, NoSlow spam).",
            Rule.standard().mitigates()),
    /** Teleport (S08) answered with a rotation the teleport did not set (NoRotate). */
    BADPACKETS_J("BadPackets", "J", "answered a teleport with its own rotation (NoRotate)",
            "Answered a teleport with its own rotation instead of the server's (NoRotate).",
            Rule.standard().mitigates()),
    /** Swing, dig, click, sprint/sneak, slot or window click sent after the tick's flying packet (post). */
    BADPACKETS_K("BadPackets", "K", "sent an action after its tick's movement packet (post)",
            "Sent swing, click, slot switch or sprint after the tick's movement packet (post).",
            Rule.of(Rule.EXACT_TICK).mitigates()),
    /** Position sent without moving 0.03 before the 20-tick heartbeat (NoFall/GroundSpoof resends, packet offsets). */
    BADPACKETS_L("BadPackets", "L", "sent a position it had not moved far enough to send",
            "Sent a position without having moved 0.03 block (NoFall, GroundSpoof, packet Criticals).",
            Rule.standard().mitigates()),
    /** Teleport (S08) never answered although a later transaction was (AntiSetback/NoTeleport). */
    BADPACKETS_M("BadPackets", "M", "ignored a teleport (AntiSetback)",
            "Ignored a teleport from the server (AntiSetback/NoTeleport): never answered S08.",
            Rule.standard()),
    /** Attack, swing, dig, click or interact sent while certainly dead (death screen open). */
    BADPACKETS_N("BadPackets", "N", "attacked or clicked while dead",
            "Hit, swung or clicked while the player was dead (the death screen was open).",
            Rule.standard()),
    /** C13 abilities sent while the server never allowed flight (Fly that sets isFlying). */
    BADPACKETS_O("BadPackets", "O", "sent flying abilities without being allowed to fly",
            "Sent flying abilities (C13) although the server did not allow flight (Fly).",
            Rule.standard()),
    /** Riding: a {@code C0C} strafe/forward value no 1.8.9 key combination produces (vehicle speed, NaN). */
    BADPACKETS_P("BadPackets", "P", "steered a vehicle with a value no key gives",
            "Steered a horse/boat (C0C) with a value no keys can give (vehicle speed).",
            Rule.standard()),
    /** A transaction answer 1.8.9 never gives: to an accepted canary or confirmation, or with accepted = false. */
    BADPACKETS_Q("BadPackets", "Q", "answered a transaction a 1.8.9 client never answers (own answers)",
            "Answered a decoy transaction that 1.8.9 never answers: the client makes its own answers "
                    + "(disabler, ping spoof, backtrack).",
            Rule.standard()),
    /** C0C steering, horse jump or horse inventory while the client certainly rides nothing (disablers). */
    BADPACKETS_R("BadPackets", "R", "sent riding packets without riding anything",
            "Sent riding packets (C0C, horse jump, horse inventory) without sitting on anything (disabler).",
            Rule.standard()),
    /** A C0E action number the client's per-container counter cannot give (hand-built window clicks). */
    BADPACKETS_S("BadPackets", "S", "clicked a window with an action number its counter cannot give",
            "Click in a window with a click number the client's counter cannot give: the click is "
                    + "hand-built (InvManager, ChestStealer, AutoArmor).",
            Rule.standard()),
    /** C07/C08/C0B with a field 1.8.9 fills with a constant (hand-built NoSlow/AutoBlock/AutoPot packets). */
    BADPACKETS_T("BadPackets", "T", "sent a packet field a 1.8.9 client never fills that way",
            "Sent C07/C08/C0B with fields 1.8.9 always fills the same way (e.g. release at -1,-1,-1): the "
                    + "packet is hand-built (NoSlow, AutoBlock, AutoPot).",
            Rule.standard()),
    /** Attack or right click on a player the client has removed from its world. */
    BADPACKETS_U("BadPackets", "U", "attacked a player its client had already removed",
            "Hit a player the client had already removed from its world (aura with a stored target, backtrack).",
            Rule.standard()),
    /** A yaw jump of whole turns from a quiet tick: a rotation wrapped to +-180 (1.8.9 never wraps its yaw). */
    BADPACKETS_V("BadPackets", "V", "sent a yaw wrapped by whole turns (rotation computed in +-180)",
            "Yaw jumped whole turns (e.g. 179 to -179) from a calm tick: rotation computed in ±180 and "
                    + "sent without adding it to the client's yaw (aura). 1.8.9 never wraps yaw.",
            Rule.of(Rule.EXACT_TICK)),
    /** Exact: C07 ABORT or FINISH with no START since the last one (disablers, packet miners). */
    BADPACKETS_X("BadPackets", "X", "stopped digging a block it never started",
            "Aborted a dig it had not started, or finished two digs with one start (disabler, packet "
                    + "miner). 1.8.9 only aborts a dig it started.",
            Rule.standard()),
    /** Answers transactions from running frames while sending no flying packet (movement packets cancelled). */
    BADPACKETS_Y("BadPackets", "Y", "kept answering the server without sending its movement packets",
            "Kept answering the server but sent no movement packets (Freecam, PotionSaver, Freeze). 1.8.9 "
                    + "sends one every tick, also when standing still.",
            Rule.standard()),
    /**
     * Horse jump stronger than the held jump key charged, or sent without releasing it (HorseJump).
     *
     * <p>HorseJumpA: exact client counter; a failure weighs 2, the second is confirmed.
     */
    HORSEJUMP_A("HorseJump", "A", "jumped a horse with more power than the jump key charged",
            "Horse jump with more power than the ticks the space bar was held (full jump on a tap).",
            Rule.of(2.5D, 0.25D, 0.0D).noMitigation()),
    /** Hit on a large fireball no look of the tick met within reach (AntiFireball). */
    ANTIFIREBALL_A("AntiFireball", "A", "hit a fireball out of reach or not under the crosshair",
            "Hit a fireball from beyond reach or without looking at it.",
            Rule.of(Rule.ANTIFIREBALL).noMitigation()),
    /** Exact: hit on a small fireball or wither skull, which the mouse-over never picks (AntiFireball). */
    ANTIFIREBALL_B("AntiFireball", "B", "hit a small fireball or wither skull no crosshair can pick",
            "Hit a blaze's small fireball or a wither skull, which no crosshair can hit.",
            Rule.of(Rule.ANTIFIREBALL).noMitigation()),
    /** More client packets than a client can send, beyond a burst allowance (packet flood). */
    CRASHER_A("Crasher", "A", "flooded the server with packets",
            "More packets than a client can send (packet flood).",
            Rule.standard().cancelsItself()),
    /** Window click with a mode, button or slot the 1.8.9 client never sends. */
    CRASHER_B("Crasher", "B", "window click a client cannot send",
            "Window click with a mode, button or slot 1.8.9 never sends.",
            Rule.standard().cancelsItself()),
    /** Book, sign or plugin message spam, or a book beyond the 1.8.9 editor's limits. */
    CRASHER_C("Crasher", "C", "book, sign or plugin message spam or oversized book",
            "Spam with books, signs or plugin messages, or a book over the limits.",
            Rule.standard().cancelsItself()),
    /** Position or rotation that is not a finite number or lies outside the world. */
    CRASHER_D("Crasher", "D", "position or rotation not a number or outside the world",
            "Position or rotation that is not a number or lies outside the world.",
            Rule.standard().cancelsItself()),
    /** Chat messages, commands or tab completions beyond what typing or clicking sends (chat/command flood). */
    CRASHER_E("Crasher", "E", "chat, command or tab-complete flood",
            "More chat messages, commands or tab completions than typing or clicking sends (flood).",
            Rule.standard().cancelsItself()),
    /**
     * Aim smoothing: 5 yaw turns in a row are the same share of the angle left to the target, within a mouse step.
     *
     * <p>AimH: a run weighs 2 up to 100 % sensitivity and less with a coarser mouse step, every other judged turn
     * takes 0.01, so three runs within about 200 judged turns are confirmed. A legit hand makes one in 5,000 at 100 %.
     */
    AIM_H("Aim", "H", "aim turned by a share of the angle left to the target (smoothing)",
            "5 turns in a row were the same share of the angle left to the target (smoothing), or most "
                    + "turns onto a player were at full speed from their first tick, or the turns of a long "
                    + "fight had a highest speed, however far off the opponent was.",
            Rule.of(4.0D, 0.01D, 0.0D).statistical()),
    // AimJ (the turn's correlation with the target's moves peaked at 0-1 ticks) and AimO (the yaw tracked with a frozen
    // pitch) went into AimP on 2026-12-22; AimD, G, I, K, L and N were deleted on 2026-12-23
    // (docs/checks/removed.md). The IDs are never reused.
    /**
     * Smoothing assist: in fights each tick's turn closes a share of the angle left to the target with none of a
     * hand's momentum (least-squares share minus momentum over 300 fight ticks above 0.15; legit at most -0.20).
     *
     * <p>AimM judges windows of 300 fight ticks: margin is the share minus momentum that fails (0.15; legit at most
     * -0.20). A failure weighs 2, a passed window takes 0.02: a second failed window within 75 passed ones is
     * confirmed.
     */
    AIM_M("Aim", "M", "aim closed a share of the angle to the target each tick without a hand's momentum (smoothing)",
            "Over 15 seconds of fighting each turn closed a share of the angle left to the target without "
                    + "carrying on from the last turn like a hand does. Catches smoothing aim assists, also when "
                    + "spread over every frame.",
            Rule.of(3.5D, 0.02D, 0.15D).statistical()),
    /**
     * The aim follows the target without a hand: over 400 fight ticks (or up to 12 times that) the yaw answers the
     * unforeseeable part of the target's moves in the same tick or within 100 ms of the first frame that shows them (a
     * hand needs 150-250 ms), or the yaw tracks the target on 12 ticks of one fight (more at high sensitivity) while
     * the pitch stays the exact same float (legit at most 6).
     *
     * <p>AimP judges windows of 400 fight ticks: margin is the score that fails (5; legit at most 3.9, standard
     * deviation 1.5). A failure weighs 2 at the limit and 3.5 (confirmed) from 1.75 times it, a passed window takes
     * 0.05: a second failure within 10 passed windows is confirmed. A frozen pitch that tracks for 12 ticks (80 per
     * degree of mouse step at high sensitivity) weighs 2 in the same buffer.
     */
    AIM_P("Aim", "P", "aim followed the target like no hand can: faster than it can be seen, or with a frozen pitch",
            "The aim followed the target like no hand can: over 20+ seconds of fighting it answered the "
                    + "target's sudden moves within 100 ms of seeing them (a human needs 150-250 ms), or it tracked "
                    + "the target for 12+ ticks while the pitch did not move at all. Catches tracking auras and aim "
                    + "assists, also ones that only help the player's own hand.",
            Rule.of(3.5D, 0.05D, 5.0D).statistical()),
    PACKETORDER_A("PacketOrder", "A", "clicked an entity and a block, or two different things, in one tick",
            "Hit/right-clicked an entity and a block, or two different things, in the same tick (vanilla: "
                    + "one crosshair target per tick). Aura + Scaffold/Nuker, multi-aura.",
            Rule.of(Rule.PACKETORDER).noMitigation()),
    PACKETORDER_B("PacketOrder", "B", "dug a block without swinging its arm in that tick",
            "Dug (START/FINISH) without an arm swing in the same tick (vanilla always swings). Packet "
                    + "Nuker, FastBreak, GhostHand.",
            Rule.of(Rule.PACKETORDER).noMitigation()),
    /** A C09 neither at the tick start nor directly before its action: slot switched and back (NoSlow/AutoBlock). */
    PACKETORDER_C("PacketOrder", "C", "switched slot where a 1.8.9 client never sends it (NoSlow/AutoBlock switch)",
            "Switched hotbar slot where a 1.8.9 client never sends it: in the middle of a tick, or back in "
                    + "the tick after a click. NoSlow and AutoBlock switch modes, AutoPot, AutoSoup, AutoTool.",
            Rule.of(Rule.PACKETORDER).noMitigation()),
    /** A C08 block/use click while a sword block or bow draw from an earlier tick surely still goes on (AutoBlock). */
    AUTOBLOCK_A("AutoBlock", "A", "blocked again without unblocking (C08 while still blocking)",
            "Sent a new block (C08) while the sword block from an earlier tick was still running, without "
                    + "releasing (vanilla never right-clicks during use). Packet/fake AutoBlock.",
            Rule.of(Rule.AUTOBLOCK).noMitigation()),
    /** A C07 release and a C08 block/use click in one tick, either order; runTick does only one of the two. */
    AUTOBLOCK_B("AutoBlock", "B", "unblocked and blocked in the same tick",
            "Released (C07) and blocked (C08) in the same tick (vanilla only does one per tick). AutoBlock "
                    + "around the hit, NoSlow switch.",
            Rule.of(Rule.AUTOBLOCK).noMitigation()),
    /**
     * PingSpoofG: margin = ms the fastest transaction answer of 30 s may exceed the fastest keep-alive answer of the
     * same 30 s (legit traces at most 3.7 ms). A passed judgement takes 1 off, so three failures in a row confirm.
     */
    PINGSPOOF_G("PingSpoof", "G", "transaction answers held back while keep-alives pass (only C0F delayed)",
            "Transaction answers held back while keep-alives get through: the ping that lag checks and the "
                    + "hit window use is inflated (FakeLag/Backtrack that only delays C0F).",
            Rule.of(2.5D, 1.0D, 20.0D).clearAt(120.0D)),
    /**
     * A tick that moved by a knockback arrived before the answer to the transaction written ahead of the S12.
     *
     * <p>PingSpoofH: each knockback moved ahead of its answer adds 1.5 (two confirm); one moved in order takes decay
     * off.
     */
    PINGSPOOF_H("PingSpoof", "H", "moved by a knockback before answering the transaction sent ahead of it",
            "Moved by a knockback in a tick sent before the answer to the transaction written ahead of it: "
                    + "ping spoof that holds keep-alive and transaction answers while the ticks go out (impossible "
                    + "for vanilla at any ping).",
            Rule.of(2.5D, 0.05D, 0.0D).clearAt(100.0D)),
    // CombatScoreA ("several combat measurements at the edge of legit together") was removed 2026-12-21 (the owner):
    // every cheat trace it flagged is flagged by another check. The ID is never reused.
    /**
     * Switched to the tool for the block in the tick digging started, 2 digs in a row (AutoTool).
     *
     * <p>AutoToolA: every dig past the streak fails (weight 1), the third confirmed; margin = digs added to the
     * streak.
     */
    AUTOTOOL_A("AutoTool", "A", "switched to the right tool in the tick it started digging, dig after dig",
            "Switched to the tool in the tick digging started, twice or more in a row.",
            Rule.of(2.5D, 1.0D, 0.0D).bans()),
    /**
     * Another slot in the tick of a hit on a player, hit after hit (AutoWeapon, attribute swap).
     *
     * <p>AutoToolB: {@code margin}: hits of the last 16 in a switch's tick from which each further one fails.
     */
    AUTOTOOL_B("AutoTool", "B", "switched to another slot in the tick of the hit, hit after hit",
            "Switched to another slot in the tick of the hit in 14 of the last 16 hits on players.",
            Rule.of(2.5D, 0.25D, 14.0D)),
    /**
     * A right click's hit point ({@code C02 INTERACT_AT}, relative to where the client showed the target) is on no
     * legitimate look ray from any position the client could have shown the target at: the client showed it
     * somewhere else (Misplace) or aimed along a ray it did not send.
     */
    MISPLACE_A("Misplace", "A", "block-hit point shows the target where no legitimate view had it",
            "A block-hit's hit point is off every aim line to where the target really was: the client "
                    + "showed it moved.",
            Rule.of(Rule.HIT_POINT).statistical()),
    /**
     * Hits beyond reach under the player's own aim interpretation, counted over a long window: the reach a small
     * Misplace (target drawn a little closer) gives now and then, which ReachA and HitboxB each see too rarely to
     * confirm.
     *
     * <p>MisplaceB: each hit beyond reach under the player's own aim adds 1 (any magnitude above the margin), each
     * other hit takes 0.002: three within about 500 hits are confirmed. Exact per hit, so the long memory costs
     * nothing.
     */
    MISPLACE_B("Misplace", "B", "hits a little beyond reach now and then over a long time (small misplace)",
            "Now and then a hit a little over reach, remembered over hundreds of hits.",
            Rule.of(2.01D, 0.002D, 0.0D).statistical()),
    /** A right click's hit point lies outside the vanilla hitbox around the client's own view of the target. */
    HITBOX_D("Hitbox", "D", "block-hit point outside the vanilla hitbox (grown hitbox)",
            "A block-hit's hit point lies outside the vanilla hitbox (bigger hitbox).",
            Rule.of(Rule.HIT_POINT).statistical()),
    /**
     * A right click's hit point lies on the target's box moved towards the attacker (a Reach module that moves the box
     * instead of lengthening the ray, Drip Lite), outside the vanilla box, where only such a move or a grown box puts
     * it.
     */
    REACH_D("Reach", "D", "block-hit point on the target's box moved towards the player (box-moving reach)",
            "A block-hit's hit point lies on the target's hitbox moved closer to the player (reach that "
                    + "moves the box, Drip Lite).",
            Rule.of(Rule.HIT_POINT).statistical()),
    /**
     * WallA's or WallC's proof holds once blocks the 1.8.9 look ray stops on that are not full cubes count too (slabs,
     * stairs, fences, panes, walls, gates, doors, trapdoors, signs, plants, cobwebs), each by its ray shape.
     */
    WALL_D("Wall", "D", "attack through slabs, stairs, fences, panes, doors, plants or cobwebs",
            "Attack through slabs, stairs, fences, panes, doors, plants or cobwebs, which stop a vanilla hit too.",
            Rule.standard().statistical()),
    WALL_E("Wall", "E", "attack aimed through another player or a painting",
            "Attack aimed through another player, a painting or an item frame: the look ray reaches it first, "
                    + "so a vanilla hit lands on it.",
            Rule.standard().statistical()),
    /** A dig (START or FINISH) of a full cube on a face whose plane every possible eye point is behind. */
    INTERACT_E("Interact", "E", "dug a block face its eye was behind",
            "Dug a face of a block that faces away from its eye (Nuker, packet miner).",
            Rule.standard().noMitigation()),
    /** A window click or close while the window was open a whole tick and the last C0B still said sprinting. */
    INVENTORY_WALK_D("InventoryWalk", "D", "clicked or closed a window while still sprinting",
            "Clicked or closed a window while still sprinting: a GUI releases the keys in its first tick "
                    + "(InvMove).",
            Rule.standard().statistical()),
    CRASHER_F("Crasher", "F", "creative action outside creative or a tab completion longer than the chat field",
            "A creative inventory packet outside creative, or a tab completion longer than the chat field holds.",
            Rule.standard().noMitigation()),
    BADPACKETS_W("BadPackets", "W", "spectated (C18) outside spectator mode",
            "Sent a spectate packet outside spectator mode (only the spectator menu sends it).",
            Rule.standard()),
    PACKETORDER_D("PacketOrder", "D", "opened or closed a window, clicked in it or dropped in an order no tick sends",
            "Opened the inventory, dropped an item or clicked a window in an order no tick sends, or "
                    + "fought in the tick a window closed (AutoArmor, InventoryCleaner, AutoPot, ChestStealer).",
            Rule.standard().noMitigation()),
    PACKETORDER_E("PacketOrder", "E", "picked up and shift-clicked items in the same tick",
            "Picked up and shift-clicked items in the same tick (vanilla: all clicks of a tick see the "
                    + "same shift key). AutoArmor, InventoryCleaner, Refill.",
            Rule.standard().noMitigation()),
    /** Hits and places end crystals sooner than a hand can answer to them, or aims at their exact middle. */
    CRYSTALAURA_A("CrystalAura", "A", "placed, hit or aimed at end crystals as no hand can",
            "Places and hits end crystals the moment the last one is gone or the new one is there, before "
                    + "a hand can react, aims at their exact middle, or hits exactly as many ticks apart every time.",
            Rule.of(Rule.EVIDENCE).noMitigation()),
    /** Three clicks and two slot changes within 2 ticks, or exactly as many ticks apart every time. */
    ANCHORAURA_A("AnchorAura", "A", "placed, charged and set off respawn anchors as no hand can",
            "Places, charges and sets off respawn anchors within 2 ticks, or in exactly the same ticks "
                    + "every time.",
            Rule.of(Rule.EVIDENCE).noMitigation()),
    /** A new totem in a hand within 2 ticks of the client seeing one pop, or exactly as many ticks after every pop. */
    AUTOTOTEM_A("AutoTotem", "A", "had a new totem in hand after a pop as no hand can",
            "Has a new totem in hand within 2 ticks of seeing one pop, or exactly as many ticks after every pop.",
            Rule.of(Rule.EVIDENCE).noMitigation()),
    /** Modern servers: a right click on a block whose point, hand or prediction number the game never sends. */
    INTERACT_F("Interact", "F", "clicked or dug a block as the game never does",
            "Clicked or dug a block as the game never does: past its look, out of reach, with the off hand "
                    + "alone or with a made-up packet (modern servers).",
            Rule.standard().noMitigation());

    private final String family;
    private final String letter;
    private final String description;
    private final String text;
    private final Rule rule;

    CheckType(String family, String letter, String description, String text, Rule rule) {
        this.family = family;
        this.letter = letter;
        this.description = description;
        this.text = text;
        this.rule = rule;
    }

    /** Its default settings, and how much a flag of it counts. */
    public Rule rule() {
        return rule;
    }

    /** What the player did, in the menu's words. */
    public String text() {
        return text;
    }

    public String family() {
        return family;
    }

    /** Stable ID such as {@code ReachA}. */
    public String id() {
        return family + letter;
    }

    /** What the player did, in a few words: alerts and {@code violations.log}. */
    public String description() {
        return description;
    }

    /** Case-insensitive lookup by {@link #id()}; null if unknown. */
    public static CheckType byId(String id) {
        for (CheckType t : values()) {
            if (t.id().equalsIgnoreCase(id)) {
                return t;
            }
        }
        return null;
    }
}
