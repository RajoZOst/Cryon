package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.UseRotations;
import com.rajozost.anticheat.core.version.ViaSettings;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/**
 * A 1.9-1.21 client behind ViaVersion for the timer checks: its own {@code Timer} and frames, the movement packets of
 * {@code LocalPlayer.sendPosition} (threshold, changed rotation or ground only, a position every 20 ticks), the
 * position-and-look packet of a use (1.17-1.20.6 its own, 1.21+ ViaVersion's), ViaVersion's idle filler or the 1.21.2+
 * tick end, over a TCP network with ping, jitter, stalls and freezes. The cheats run on top of it.
 */
final class ModernTimerSimulation {

    private static final CheckConfig DEFAULTS = CheckConfig.defaults();

    /** What the player does for a while; each a stretch of 1 to 4 s picked at random from {@link Config#modes}. */
    enum Mode { IDLE, WALK, SPRINT, SPRINT_JUMP, SNEAK, FALL, HOVER, SINK, TURN, JUMP, WALK_JUMP }

    static final class Config {
        int protocol = 340;
        /** ViaVersion 5.13+ on this server: a 1.21.2+ client's tick end closes every tick with a flying packet. */
        boolean tickEnd;
        /** ViaVersion's idle task is seen ({@code nms-player-ticking: false}, or a proxy); else the server ticks. */
        boolean filler;
        /**
         * Above 0: ViaVersion runs on the proxy, which names the version so long after the join. Until then the client
         * is a 1.8 one to the checks; what they report until a second later does not count ({@code VersionHold}).
         */
        double namedAfterMs;
        double seconds = 120;
        double pingMs = 40;
        double jitterMs = 10;
        double fps = 60;
        double fpsJitter = 0.2D;
        /** Transactions the server writes per tick: two more around every knockback, a fight has several a tick. */
        int transactionsPerTick = 1;
        double freezePerSecond;
        double freezeMinMs = 100;
        double freezeMaxMs = 2500;
        double stallPerSecond;
        double stallMinMs = 100;
        double stallMaxMs = 1500;
        /** Chance that a packet's segment is lost, either way: it and all behind it wait for the resend. */
        double packetLoss;
        /**
         * Stalls of the server's path from ViaVersion per second, 200 to 1200 ms: with the filler on a proxy, whatever
         * it sent meanwhile arrives at once; {@code fillerLate}: only the filler's task stands still (a server's main
         * thread) and makes up for its runs at the end.
         */
        double serverStallPerSecond;
        boolean fillerLate;
        /** Teleports per second (the player where it stands). */
        double teleportPerSecond;
        /** Right clicks per second while not eating (each a use of its own rotation). */
        double usesPerSecond;
        Mode[] modes = {Mode.IDLE, Mode.WALK, Mode.SPRINT, Mode.SPRINT_JUMP, Mode.SNEAK, Mode.FALL, Mode.TURN};
        /** Stands still for so many ticks after the join. */
        int standsTicks = 40;
        /** Jumps every so many ticks and not before; 0: again as soon as it lands. */
        int jumpEvery;

        // Cheats, from cheatFromMs on.
        double cheatFromMs = 10_000;
        /** Client timer speed. */
        double timer = 1.0D;
        /** Instead of it, over and over: {ticks, speed}. TimerRange: {{35, 1}, {3, 0.45}, {5, 1.5}}. */
        double[][] pattern = new double[0][];
        /** Holds up to this many ticks back while it stands still, and runs them at once when it starts to move. */
        int burst;
        /** Extra status-only packets per tick, extra position-and-look packets of a use per tick (with or without it). */
        double statusSpam;
        double useSpam;
        boolean useSpamUses = true;

        @Override
        public String toString() {
            return String.format("%d%s%s %.0f+-%.0f ms %.0f fps", protocol, tickEnd ? " tick end" : "",
                    filler ? " filler" : "", pingMs, jitterMs, fps);
        }
    }

    static final class Result {
        long failedA;
        long failedB;
        long flags;
        /** Flying packets that {@code mitigation.timer-drop} would have kept from the server. */
        long dropped;
        /** Seconds from the cheat's start to the first confirmed violation, or -1. */
        double caughtAfter = -1;
        /** Ticks the client ran, and flying packets the server read beyond them (each one a server tick). */
        long ticks;
        long flying;
        double maxAheadMs;
        double maxSlowMs;

        long failed() {
            return failedA + failedB;
        }

        @Override
        public String toString() {
            return String.format("A %d B %d, %d flags, first after %.1f s (ticks %d, flying %d; ahead %.0f, behind "
                    + "%.0f ms)", failedA, failedB, flags, caughtAfter, ticks, flying, maxAheadMs,
                    maxSlowMs);
        }
    }

    private static final int SERVER_TX = 0;
    private static final int CLIENT_TX = 1;
    private static final int FLYING = 2;
    private static final int USE = 3;
    private static final int SPRINT = 4;
    private static final int TELEPORT = 5;

    private static final class Ev {
        double at;
        final int kind;
        short id;
        boolean pos;
        double x;
        double y;
        double z;
        boolean look;
        float yaw;
        float pitch;
        boolean ground;
        /** Answers a teleport. */
        boolean answer;

        Ev(double at, int kind) {
            this.at = at;
            this.kind = kind;
        }
    }

    private static final double GROUND_Y = 64.0D;
    /** Exactly the client's: a tick of free flight proves itself by them ({@code TickGaps.exactFall}). */
    private static final double JUMP = (double) 0.42F;
    private static final double DRAG = (double) 0.98F;

    private final Config c;
    private final Random rnd;
    /** Server to client and client to server, each in order. */
    private final List<Ev> serverWrites = new ArrayList<>();
    private final List<Ev> up = new ArrayList<>();
    private final List<double[]> stalls = new ArrayList<>();
    private double lastUp;
    private double lastSent = Double.NaN;
    private double lastDelay;

    // The client's player.
    private double x = 0.5D;
    private double y = GROUND_Y;
    private double vx;
    private double vy;
    private boolean ground = true;
    private float yaw;
    private float pitch;
    private double sentX = x;
    private double sentY = y;
    private float sentYaw;
    private float sentPitch;
    private boolean sentGround = true;
    private int reminder;
    private boolean sprinting;
    private Mode mode = Mode.IDLE;
    private int modeTicks;
    private int jumpTick;
    private boolean movedThisTick;

    private ModernTimerSimulation(Config config, long seed) {
        this.c = config;
        this.rnd = new Random(seed);
        this.modeTicks = config.standsTicks;
        this.jumpTick = config.jumpEvery > 0 ? rnd.nextInt(config.jumpEvery) : 0;
    }

    static Result run(Config config, long seed) {
        ModernTimerSimulation sim = new ModernTimerSimulation(config, seed);
        return sim.judge(sim.play());
    }

    /** The cheat's game speed after {@code ticks} ticks. */
    private double speed(long ticks) {
        long cycle = 0;
        for (double[] part : c.pattern) {
            cycle += (long) part[0];
        }
        long at = cycle == 0 ? 0 : ticks % cycle;
        for (double[] part : c.pattern) {
            if (at < part[0]) {
                return part[1];
            }
            at -= (long) part[0];
        }
        return c.timer;
    }

    private double oneWay() {
        return c.pingMs / 2 + rnd.nextDouble() * c.jitterMs;
    }

    private double lost() {
        return c.packetLoss > 0 && rnd.nextDouble() < c.packetLoss ? 200 + c.pingMs + rnd.nextDouble() * 50 : 0;
    }

    private double stalled(double at) {
        return held(stalls, at);
    }

    private static double held(List<double[]> windows, double at) {
        for (double[] w : windows) {
            if (at >= w[0] && at < w[1]) {
                return w[1];
            }
        }
        return at;
    }

    private Ev send(double t, int kind) {
        // Packets written in the same moment travel back to back; TCP never reorders.
        double delay = t == lastSent ? lastDelay : oneWay();
        lastSent = t;
        lastDelay = delay;
        lastUp = Math.max(lastUp, stalled(t + delay)) + lost();
        Ev e = new Ev(lastUp, kind);
        up.add(e);
        return e;
    }

    private void flying(double t, boolean pos, boolean look, float lookYaw, double px, double py, boolean g) {
        Ev e = send(t, FLYING);
        e.pos = pos;
        e.x = px;
        e.y = py;
        e.z = 0.5D;
        e.look = look;
        e.yaw = lookYaw;
        e.pitch = pitch;
        e.ground = g;
        movedThisTick = true;
    }

    /** {@code useItem}: 1.17-1.20.6 sends the current position and rotation first, for 1.21+ ViaVersion does. */
    private void use(double t, boolean withUse) {
        if (Protocols.useSendsPosition(c.protocol)) {
            flying(t, true, true, yaw, x, y, ground);
        } else if (Protocols.useCarriesRotation(c.protocol)) {
            flying(t, true, true, yaw, sentX, sentY, sentGround);
        }
        if (withUse) {
            send(t, USE);
        }
    }

    private long play() {
        double end = c.seconds * 1000.0D;
        for (double t = 3000; c.stallPerSecond > 0; ) {
            t += -Math.log(1 - rnd.nextDouble()) / c.stallPerSecond * 1000.0D;
            if (t >= end) {
                break;
            }
            double length = c.stallMinMs + rnd.nextDouble() * (c.stallMaxMs - c.stallMinMs);
            stalls.add(new double[]{t, t + length});
            t += length;
        }
        List<Ev> down = new ArrayList<>();
        List<Double> arrivals = new ArrayList<>();
        double lastDown = 0;
        short id = 0;
        for (double s = 0; s < end; s += 50) {
            for (int k = 0; k < c.transactionsPerTick; k++) {
                double at = s + k * 50.0D / c.transactionsPerTick;
                Ev tx = new Ev(at, SERVER_TX);
                tx.id = --id == Short.MIN_VALUE ? id = -1 : id;
                serverWrites.add(tx);
                down.add(tx);
                lastDown = Math.max(lastDown, at + oneWay()) + lost();
                arrivals.add(lastDown);
            }
            if (s > 3000 && rnd.nextDouble() < c.teleportPerSecond * 0.05D) {
                Ev tp = new Ev(s + 50.0D - 50.0D / c.transactionsPerTick, TELEPORT);
                serverWrites.add(tp);
                down.add(tp);
                arrivals.add(lastDown);
            }
        }
        boolean dips = c.protocol < 340;
        double t = JOIN;
        double last = t;
        double adjustment = 1.0D;
        double syncSpan = 0;
        double syncStart = t;
        double partial = 0;
        double spam = 0;
        double uses = 0;
        int next = 0;
        long ticks = 0;
        int held = 0;
        while (t < end) {
            while (next < down.size() && arrivals.get(next) <= t) {
                Ev in = down.get(next++);
                if (in.kind == SERVER_TX) {
                    send(t, CLIENT_TX).id = in.id;
                } else {
                    // Where it stands: 1.9+ answers with onGround false and keeps its own last sent state.
                    yaw %= 360.0F;
                    in.x = x;
                    in.y = y;
                    in.yaw = yaw;
                    in.pitch = pitch;
                    flying(t, true, true, yaw, x, y, false);
                    up.get(up.size() - 1).answer = true;
                    vx = 0;
                    vy = 0;
                }
            }
            boolean cheating = t >= c.cheatFromMs;
            double elapsed = t - last;
            if (dips) {
                if (elapsed <= 1000) {
                    syncSpan += elapsed;
                    if (syncSpan > 1000) {
                        adjustment += (syncSpan / (t - syncStart) - adjustment) * 0.2D;
                        syncStart = t;
                        syncSpan = 0;
                    }
                } else {
                    elapsed = 0;
                }
                elapsed *= adjustment;
            }
            last = t;
            partial += elapsed / 50.0D * (cheating ? speed(ticks) : 1.0D);
            int n = (int) partial;
            partial -= n;
            n = Math.min(n, 10);
            if (cheating && c.burst > 0) {
                if (mode == Mode.IDLE && modeTicks <= c.burst + 1 && held < c.burst) {
                    int keep = Math.min(n, c.burst - held);
                    held += keep;
                    n -= keep;
                } else if (mode == Mode.IDLE && held >= c.burst && n > 0) {
                    // The stretch of standing still ends here: the held ticks move it.
                    modeTicks = 1;
                    n += held;
                    held = 0;
                }
            }
            for (int i = 0; i < n; i++) {
                uses += c.usesPerSecond * 0.05D;
                tick(t, uses >= 1.0D && rnd.nextInt(3) == 0);
                if (uses >= 1.0D && usedThisTick) {
                    uses -= 1.0D;
                }
                ticks++;
                if (cheating) {
                    spam += c.statusSpam + c.useSpam;
                    while (spam >= 1.0D) {
                        spam--;
                        if (c.statusSpam > 0) {
                            flying(t, false, false, 0F, 0, 0, sentGround);
                        } else {
                            use(t, c.useSpamUses);
                        }
                    }
                }
            }
            double frame = 1000.0D / c.fps * (1.0D + (rnd.nextDouble() * 2 - 1) * c.fpsJitter);
            if (rnd.nextDouble() < c.freezePerSecond * frame / 1000.0D) {
                frame = c.freezeMinMs + rnd.nextDouble() * (c.freezeMaxMs - c.freezeMinMs);
            }
            t += frame;
        }
        return ticks;
    }

    private boolean usedThisTick;

    private void tick(double t, boolean use) {
        usedThisTick = false;
        if (mode == Mode.TURN || mode != Mode.IDLE && rnd.nextInt(3) == 0) {
            yaw += (float) (rnd.nextGaussian() * 6.0D);
        }
        if (use) {
            use(t, true);
            usedThisTick = true;
        }
        if (--modeTicks <= 0 && ground) {
            mode = c.modes[rnd.nextInt(c.modes.length)];
            modeTicks = 20 + rnd.nextInt(60);
            if (mode == Mode.FALL || mode == Mode.HOVER || mode == Mode.SINK) {
                y = GROUND_Y + (mode == Mode.FALL ? 30.0D : 5.0D);
                vy = 0;
                ground = false;
            }
        }
        boolean sprint = mode == Mode.SPRINT || mode == Mode.SPRINT_JUMP;
        if (sprint != sprinting) {
            sprinting = sprint;
            send(t, SPRINT).ground = sprint;
        }
        if (mode == Mode.HOVER || mode == Mode.SINK) {
            vx = 0.012D;
            x += vx;
            y -= mode == Mode.SINK ? 0.025D : 0.0D;
            if (modeTicks <= 0) {
                y = GROUND_Y;
                ground = true;
            }
        } else {
            boolean due = c.jumpEvery == 0 || jumpTick++ % c.jumpEvery == 0;
            boolean jump = (mode == Mode.SPRINT_JUMP || mode == Mode.JUMP || mode == Mode.WALK_JUMP) && ground && due;
            boolean onGround = ground;
            double input = mode == Mode.WALK || mode == Mode.WALK_JUMP || sprint ? 0.98D
                    : mode == Mode.SNEAK ? 0.98D * 0.3D : 0.0D;
            vx = Math.abs(vx) < 0.003D ? 0.0D : vx;
            if (jump) {
                vy = JUMP;
                vx += sprint ? 0.2D : 0.0D;
            }
            vx += input * (sprint ? 1.3D : 1.0D) * (onGround ? 0.1D : 0.02D);
            x += vx;
            y += vy;
            vy = (vy - 0.08D) * DRAG;
            ground = y <= GROUND_Y && (vy <= 0 || onGround && !jump);
            if (ground) {
                y = GROUND_Y;
                vy = -0.0784D;
            }
            vx *= onGround ? 0.546D : 0.91D;
        }
        double dx = x - sentX;
        double dy = y - sentY;
        reminder++;
        boolean moved = dx * dx + dy * dy > Protocols.movementThresholdSquared(c.protocol) || reminder >= 20;
        boolean turned = yaw != sentYaw || pitch != sentPitch;
        if (moved || turned) {
            flying(t, moved, turned, yaw, x, y, ground);
        } else if (ground != sentGround) {
            flying(t, false, false, 0F, 0, 0, ground);
        }
        if (moved) {
            sentX = x;
            sentY = y;
            reminder = 0;
        }
        sentYaw = yaw;
        sentPitch = pitch;
        sentGround = ground;
        if (c.tickEnd && !movedThisTick) {
            // ViaVersion's answer to the tick end: nothing moved since the last one (a teleport answer counts).
            flying(t, false, false, 0F, 0, 0, sentGround);
        }
        movedThisTick = false;
    }

    /**
     * The client's packets as ViaVersion passes them on, its {@code IdlePacketTask} (its own 50 ms clock) writing one
     * for every 50 ms without a flying packet, at most 20 behind ({@code MovementTracker}), with their arrival times
     * at the server.
     */
    private List<Ev> translated(Result r) {
        List<double[]> pauses = new ArrayList<>();
        for (double t = 3000; c.serverStallPerSecond > 0 && t < c.seconds * 1000.0D; ) {
            t += -Math.log(1 - rnd.nextDouble()) / c.serverStallPerSecond * 1000.0D;
            double length = 200 + rnd.nextDouble() * 1000;
            pauses.add(new double[]{t, t + length});
            t += length;
        }
        List<Ev> out = new ArrayList<>(up.size());
        double nextIdle = 0;
        double nextTask = 1000;
        boolean lastGround = true;
        for (Ev e : up) {
            while (c.filler && !c.tickEnd) {
                double task = c.fillerLate ? held(pauses, nextTask) : nextTask;
                if (task > e.at) {
                    break;
                }
                if (task >= nextIdle) {
                    nextIdle = Math.max(nextIdle + 50, task - 1000);
                    Ev idle = new Ev(task, FLYING);
                    idle.ground = lastGround;
                    out.add(idle);
                }
                nextTask += 50;
            }
            if (e.kind == FLYING) {
                nextIdle = Math.max(nextIdle + 50, e.at - 1000);
                if (!e.answer) {
                    lastGround = e.ground;
                }
            }
            out.add(e);
        }
        for (Ev e : out) {
            r.flying += e.kind == FLYING ? 1 : 0;
            e.at = c.fillerLate ? e.at : held(pauses, e.at);
        }
        return out;
    }

    /** When the client joins: its first frame. */
    private static final double JOIN = 1000;

    private Result judge(long ticks) {
        Result r = new Result();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "modern");
        boolean named = c.namedAfterMs == 0;
        long countsFrom = named ? 0 : nanos(JOIN + c.namedAfterMs + 1000);
        if (named) {
            ctx.clientVersion(0, c.protocol);
        }
        if (c.tickEnd) {
            ctx.clientTickEnd(0);
        }
        if (!c.filler) {
            ctx.clientViaSettings(0, ViaSettings.DEFAULTS);
        }
        long[] now = {0};
        TimerChecks timer = new TimerChecks(() -> DEFAULTS, v -> {
            if (now[0] < countsFrom) {
                return;
            }
            r.failedA += v.check == CheckType.TIMER_A ? 1 : 0;
            r.failedB += v.check == CheckType.TIMER_B ? 1 : 0;
            if (v.confirmed) {
                r.flags++;
                if (r.caughtAfter < 0) {
                    r.caughtAfter = now[0] / 1.0E9D - c.cheatFromMs / 1000.0D;
                }
            }
        });
        ctx.addListeners(timer);
        ctx.serverJoinGame(0, 1);
        UseRotations uses = new UseRotations();
        int written = 0;
        for (Ev e : translated(r)) {
            while (written < serverWrites.size() && serverWrites.get(written).at <= e.at) {
                Ev w = serverWrites.get(written++);
                now[0] = nanos(w.at);
                if (w.kind == SERVER_TX) {
                    ctx.serverTransaction(now[0], 0, w.id, false);
                } else {
                    uses.flush(ctx.self(), ctx);
                    ctx.serverPlayerPosLook(now[0], w.x, w.y, 0.5D, w.yaw, w.pitch, 0);
                }
            }
            now[0] = nanos(e.at);
            if (!named && e.at >= JOIN + c.namedAfterMs) {
                named = true;
                ctx.clientVersion(now[0], c.protocol);
            }
            if (e.kind == USE) {
                uses.take(ctx);
                ctx.clientBlockPlace(now[0], ConnectionEvents.PLACE_FACE_USE_ITEM);
                continue;
            }
            if (e.kind == FLYING && e.pos && e.look && uses.offer(ctx.protocol(), ctx.self(), ctx.pendingTeleports(),
                    now[0], e.x, e.y, e.z, e.yaw, e.pitch, e.ground, ctx)) {
                continue;
            }
            uses.flush(ctx.self(), ctx);
            if (e.kind == FLYING) {
                ctx.clientFlying(now[0], e.pos, e.x, e.y, e.z, e.look, e.yaw, e.pitch, e.ground);
                r.dropped += timer.takeExcessTick() ? 1 : 0;
            } else if (e.kind == CLIENT_TX) {
                ctx.clientTransaction(now[0], 0, e.id, true);
            } else {
                ctx.clientEntityAction(now[0], e.ground ? ConnectionEvents.ACTION_START_SPRINTING
                        : ConnectionEvents.ACTION_STOP_SPRINTING);
            }
        }
        r.ticks = ticks;
        r.maxAheadMs = timer.maxAheadNanos() / 1.0E6D;
        r.maxSlowMs = timer.maxSlowNanos() / 1.0E6D;
        return r;
    }

    private static long nanos(double ms) {
        return Math.round(ms * 1.0E6D);
    }
}
