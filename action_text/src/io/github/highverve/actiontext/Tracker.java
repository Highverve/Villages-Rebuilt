package io.github.highverve.actiontext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.phys.Vec3;

/** Watches nearby mobs each client tick and decides when one of them says something. */
public final class Tracker {
    static final class State {
        double lastX;
        double lastZ;
        boolean hasPos;
        int stillTicks;
        long nextStep;
        long nextStill;
        int lastHurtTime;
        boolean wasAggressive;
        boolean wasBurning;
        boolean wasInWater;
        boolean lowHealthSaid;
        boolean deathSaid;
        long nextIdle;
        long nextAttackLine;
        long nextGreet;
        long nextStare;
        long reactionCooldownUntil;
        int stareTicks;
        long seenTick;
        long lastHurtTick = -100000;
        long lastBurnTick = -100000;
        String lastLine;
        Bubble bubble;
    }

    private static final Map<Integer, State> STATES = new HashMap<>();
    private static final Random RNG = new Random();
    private static long tick;
    private static ClientLevel lastLevel;

    private Tracker() {
    }

    public static Bubble bubbleFor(Entity e) {
        State s = STATES.get(e.getId());
        return s == null ? null : s.bubble;
    }

    static void tick(Minecraft mc) {
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level != lastLevel) {
            STATES.clear();
            lastLevel = level;
        }
        if (level == null || player == null || mc.isPaused()) {
            return;
        }
        tick++;
        Settings cfg = Settings.get();
        if (!cfg.enabled) {
            STATES.clear();
            return;
        }
        double rangeSq = cfg.range * cfg.range;
        int active = 0;
        for (State s : STATES.values()) {
            if (s.bubble != null) {
                active++;
            }
        }
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getViewVector(1.0f);
        double px = player.getX(), py = player.getY(), pz = player.getZ();
        for (Entity e : level.entitiesForRendering()) {
            if (!(e instanceof Mob mob)) {
                continue;
            }
            double dx = e.getX() - px, dy = e.getY() - py, dz = e.getZ() - pz;
            if (dx * dx + dy * dy + dz * dz > rangeSq || e.isInvisible()) {
                continue;
            }
            State s = STATES.computeIfAbsent(mob.getId(), k -> {
                State n = new State();
                n.nextIdle = tick + 60 + RNG.nextInt(Math.max(1, cfg.idleMaxSeconds * 20));
                n.lastHurtTime = mob.hurtTime;
                n.wasAggressive = mob.isAggressive();
                n.wasBurning = mob.isOnFire();
                n.wasInWater = mob.isInWater();
                return n;
            });
            s.seenTick = tick;
            if (s.bubble != null) {
                s.bubble.age++;
                if (s.bubble.age >= s.bubble.lifetime) {
                    s.bubble = null;
                    active--;
                }
            }
            active += decide(mob, s, cfg, active, player, eye, look) ? 1 : 0;
        }
        STATES.values().removeIf(s -> s.seenTick != tick);
        focus(mc, level, player, cfg);
    }

    /** The mob whose bubble is in focus this tick, or -1 (none: one bubble or fewer about, or focus is off). */
    private static int focusId = -1;

    static int focusId() {
        return focusId;
    }

    /**
     * Picks the bubble in focus: the one nearest the crosshair (within a few degrees), else the newest spoken line.
     * Then every bubble eases toward being in focus, stepped back, or (with no focus) neither.
     */
    private static void focus(Minecraft mc, ClientLevel level, LocalPlayer player, Settings cfg) {
        focusId = -1;
        if (cfg.focus) {
            Vec3 eye = player.getEyePosition();
            Vec3 look = player.getViewVector(1.0f);
            double cos = Math.cos(Math.toRadians(Math.max(0.5, cfg.focusLookDegrees)));
            int shown = 0, aimed = -1, newest = -1;
            double best = cos, nearest = Double.MAX_VALUE;
            long born = -1;
            Vec3 right = look.cross(new Vec3(0, 1, 0));
            right = right.lengthSqr() < 1e-6 ? new Vec3(1, 0, 0) : right.normalize();
            Vec3 up = right.cross(look).normalize();
            for (var en : STATES.entrySet()) {
                Bubble b = en.getValue().bubble;
                Entity e = level.getEntity(en.getKey());
                if (b == null || b.step || b.block || e == null) {
                    continue;
                }
                shown++;
                // the crosshair on the bubble itself (its whole width and height, with some room round it) ...
                Vec3 anchor = BubbleRenderer.anchor(e, 1f).subtract(eye);
                double t = anchor.dot(look);
                if (t > 0.5) {
                    double[] sz = BubbleRenderer.size(b);
                    Vec3 off = look.scale(t).subtract(anchor);
                    double dx = off.dot(right), dy = off.dot(up);
                    double pad = 0.2 + t * 0.012; // a little more room the farther it is
                    if (Math.abs(dx) <= sz[0] / 2 + pad && dy >= -pad - 0.3 && dy <= sz[1] + pad && t < nearest) {
                        nearest = t;
                        aimed = en.getKey();
                        best = 2; // a hit on a bubble beats a near miss on a mob
                    }
                }
                // ... or on the mob, near enough
                Vec3 mid = e.position().add(0, e.getBbHeight() * 0.6, 0).subtract(eye);
                double c = mid.normalize().dot(look);
                if (c > best) {
                    best = c;
                    aimed = en.getKey();
                }
                if (b.pinned && b.born > born) {
                    born = b.born;
                    newest = en.getKey();
                }
            }
            if (shown >= 2) {
                focusId = aimed >= 0 ? aimed : newest;
            }
        }
        for (var en : STATES.entrySet()) {
            Bubble b = en.getValue().bubble;
            if (b != null) {
                b.ease(focusId >= 0 && en.getKey() == focusId, focusId >= 0 && en.getKey() != focusId);
            }
        }
    }

    /** @return true if a new bubble was started for an entity that had none. */
    /** Mobs another mod wants left without canned lines for now (Villages: Rebuilt's talk box open with them). */
    static volatile java.util.function.Predicate<Mob> quiet;

    private static boolean decide(Mob mob, State s, Settings cfg, int active, LocalPlayer player, Vec3 eye, Vec3 look) {
        var q = quiet;
        if (q != null && q.test(mob)) {
            return false; // talking face to face: their words are in the talk box
        }
        String event = null;
        boolean reaction = false;

        // Death
        if (mob.isDeadOrDying()) {
            if (!s.deathSaid) {
                s.deathSaid = true;
                if (RNG.nextDouble() < cfg.reactionChance + 0.15) {
                    return say(mob, s, "death", 30, true, active, cfg);
                }
            }
            return false;
        }
        // Just got hit
        int ht = mob.hurtTime;
        if (ht > 0 && ht > s.lastHurtTime) {
            float frac = mob.getHealth() / Math.max(1f, mob.getMaxHealth());
            if (frac < 0.3f && !s.lowHealthSaid) {
                s.lowHealthSaid = true;
                event = "low_health";
            } else {
                event = "hurt";
            }
            reaction = true;
            s.lastHurtTick = tick;
        }
        s.lastHurtTime = ht;
        if (mob.getHealth() / Math.max(1f, mob.getMaxHealth()) > 0.5f) {
            s.lowHealthSaid = false;
        }
        // Turned hostile
        boolean aggressive = mob.isAggressive();
        if (event == null && aggressive && !s.wasAggressive) {
            event = "attack_start";
            reaction = true;
            s.nextAttackLine = tick + 120 + RNG.nextInt(120);
        }
        s.wasAggressive = aggressive;
        if (event == null && aggressive && tick >= s.nextAttackLine) {
            s.nextAttackLine = tick + 140 + RNG.nextInt(160);
            event = "attacking";
            reaction = true;
        }
        // Caught fire / fell in water
        boolean burning = mob.isOnFire();
        if (burning) {
            s.lastBurnTick = tick;
        }
        if (event == null && burning && !s.wasBurning) {
            event = "burning";
            reaction = true;
        }
        s.wasBurning = burning;
        boolean wet = mob.isInWater();
        if (event == null && wet && !s.wasInWater && !isAquatic(mob)) {
            event = "water";
            reaction = true;
        }
        s.wasInWater = wet;

        if (event != null) {
            if (tick < s.reactionCooldownUntil || RNG.nextDouble() >= cfg.reactionChance) {
                return false;
            }
            if (active >= cfg.maxBubbles + 3 && s.bubble == null) {
                return false;
            }
            return say(mob, s, event, 40, reaction, active, cfg);
        }

        // Footsteps while moving (e.g. *boing!*), and the odd sound while standing still (*rustle*)
        boolean moving = false;
        if (s.hasPos) {
            double mx = mob.getX() - s.lastX, mz = mob.getZ() - s.lastZ;
            moving = mx * mx + mz * mz > 0.0009;
        }
        s.lastX = mob.getX();
        s.lastZ = mob.getZ();
        s.hasPos = true;
        if (moving && s.stillTicks > 0) {
            s.nextStep = tick; // just set off: first step right away
        }
        s.stillTicks = moving ? 0 : s.stillTicks + 1;
        if (moving && has(mob, "moving") && (s.bubble == null || s.bubble.step || s.bubble.ambient)) {
            if (tick >= s.nextStep) {
                boolean had = s.bubble != null;
                String text = pick(mob, s, "moving");
                if (text != null) {
                    s.bubble = Bubble.step(text);
                    s.nextStep = tick + 14;
                    return !had;
                }
            }
            return false;
        }
        if (!moving && s.stillTicks > 20 && tick >= s.nextStill && has(mob, "still")) {
            s.nextStill = tick + 60 + RNG.nextInt(100);
            if (s.bubble == null && active < cfg.maxBubbles) {
                boolean shown = say(mob, s, "still", 0, false, active, cfg);
                if (s.bubble != null) {
                    s.bubble.ambient = true;
                }
                return shown;
            }
        }

        if (aggressive) {
            return false;
        }
        // Asleep: no greetings, stare reactions or normal chatter; only sleep lines (if the mob has any).
        if (mob.isSleeping()) {
            s.stareTicks = 0;
            if (tick >= s.nextIdle) {
                int min = cfg.idleMinSeconds * 20;
                int max = cfg.idleMaxSeconds * 20;
                s.nextIdle = tick + min + RNG.nextInt(Math.max(1, max - min + 1));
                if (s.bubble == null && active < cfg.maxBubbles && has(mob, "sleeping")) {
                    return say(mob, s, "sleeping", 0, false, active, cfg);
                }
            }
            return false;
        }
        double distSq = mob.distanceToSqr(player);
        // Player staring at it (only checked for mobs within 10 blocks; the line-of-sight ray runs last)
        boolean staring = false;
        if (distSq < 100) {
            Vec3 to = mob.getBoundingBox().getCenter().subtract(eye);
            double len = to.length();
            staring = len > 0.01 && to.scale(1 / len).dot(look) > 0.985 && player.hasLineOfSight(mob);
        }
        s.stareTicks = staring ? s.stareTicks + 1 : 0;
        if (s.stareTicks >= 50 && tick >= s.nextStare && s.bubble == null) {
            s.nextStare = tick + 1200;
            s.stareTicks = 0;
            if (has(mob, "stared")) {
                return say(mob, s, "stared", 0, false, active, cfg);
            }
        }
        // Player walks up close
        if (distSq < 16 && tick >= s.nextGreet && s.bubble == null) {
            s.nextGreet = tick + 1800 + RNG.nextInt(1200);
            if (RNG.nextDouble() < 0.5 && has(mob, "greet") && active < cfg.maxBubbles) {
                return say(mob, s, "greet", 0, false, active, cfg);
            }
        }
        // Ambient
        if (tick >= s.nextIdle) {
            int min = cfg.idleMinSeconds * 20;
            int max = cfg.idleMaxSeconds * 20;
            s.nextIdle = tick + min + RNG.nextInt(Math.max(1, max - min + 1));
            if (s.bubble != null || active >= cfg.maxBubbles) {
                return false;
            }
            return say(mob, s, ambientState(mob), 0, false, active, cfg);
        }
        return false;
    }

    private static String ambientState(Mob mob) {
        if (mob.isSleeping() && has(mob, "sleeping")) {
            return "sleeping";
        }
        if (mob instanceof TamableAnimal t && t.isTame() && has(mob, "tamed") && RNG.nextBoolean()) {
            return "tamed";
        }
        boolean sky = mob.level().canSeeSky(mob.blockPosition());
        if (sky && mob.level().isRaining() && RNG.nextBoolean() && has(mob, "idle_rain")) {
            return "idle_rain";
        }
        long time = mob.level().getDayTime() % 24000L;
        boolean night = time > 13000 && time < 23000;
        if (night && mob.level().dimensionType().hasSkyLight() && RNG.nextBoolean() && has(mob, "idle_night")) {
            return "idle_night";
        }
        return "idle";
    }

    private static boolean isAquatic(Mob mob) {
        String g = Groups.primary(mob);
        return g.equals("fish") || g.equals("aquatic") || g.equals("aquatic_monster");
    }

    private static boolean has(Mob mob, String state) {
        return !candidates(mob, state).isEmpty();
    }

    /** Lines for a state: the mob's own lines first, otherwise its group's; ambient lines may mix in realm flavour. */
    static List<String> candidates(Mob mob, String state) {
        String id = Groups.id(mob);
        String group = Groups.primary(mob);
        List<String> own = LineBank.INSTANCE.entityLines(id, state);
        List<String> grp = LineBank.INSTANCE.groupLines(group, state);
        // Children and villagers without a trade (unemployed, nitwit) never talk about selling.
        String sub = villagerVariant(mob);
        if (sub != null) {
            List<String> subGrp = LineBank.INSTANCE.groupLines(sub, state);
            List<String> subOwn = LineBank.INSTANCE.entityLines(id + "#" + sub, state);
            if (!subGrp.isEmpty() || !subOwn.isEmpty()) {
                own = subOwn;
                grp = subGrp;
            }
        }
        if (state.equals("tamed") && own.isEmpty() && grp.isEmpty()) {
            grp = LineBank.INSTANCE.groupLines("pet", "idle");
        }
        List<String> out = new ArrayList<>();
        if (!own.isEmpty()) {
            out.addAll(own);
            // A little group flavour for variety, but only for plain ambient chatter.
            if (state.equals("idle") && own.size() >= 3 && RNG.nextInt(4) == 0) {
                out = new ArrayList<>(grp.isEmpty() ? own : grp);
            }
        } else {
            out.addAll(grp);
        }
        if (state.equals("idle")) {
            String realm = Groups.realm(mob);
            if (realm != null && RNG.nextInt(3) == 0) {
                List<String> r = LineBank.INSTANCE.groupLines(realm, "idle");
                if (!r.isEmpty()) {
                    out = new ArrayList<>(r);
                }
            }
        }
        return out;
    }

    private static String villagerVariant(Mob mob) {
        if (!(mob instanceof Villager v)) {
            return null;
        }
        if (v.isBaby()) {
            return "villager_child";
        }
        VillagerProfession p = v.getVillagerData().getProfession();
        return p == VillagerProfession.NONE || p == VillagerProfession.NITWIT ? "villager_jobless" : null;
    }

    private static boolean say(Mob mob, State s, String state, int cooldown, boolean reaction, int active, Settings cfg) {
        if (s.bubble != null && s.bubble.pinned) {
            return false;
        }
        String text = pick(mob, s, state);
        if (text == null) {
            return false;
        }
        boolean hadBubble = s.bubble != null;
        s.bubble = new Bubble(text, reaction);
        s.reactionCooldownUntil = tickNow() + cooldown;
        return !hadBubble;
    }

    /** A random line for the state (not the same as last time if there's a choice), placeholders filled in. */
    private static String pick(Mob mob, State s, String state) {
        List<String> lines = candidates(mob, state);
        if (lines.isEmpty()) {
            return null;
        }
        String line = lines.get(RNG.nextInt(lines.size()));
        if (lines.size() > 1 && line.equals(s.lastLine)) {
            line = lines.get(RNG.nextInt(lines.size()));
        }
        s.lastLine = line;
        Minecraft mc = Minecraft.getInstance();
        return line.replace("{player}", mc.player == null ? "traveler" : mc.player.getName().getString())
                .replace("{name}", mob.getDisplayName().getString());
    }

    /** Shows a line on the tracked mob nearest to a sound (within 2 blocks), replacing what it was saying. */
    static void sayAtSound(double x, double y, double z, String text) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        Mob best = null;
        double bestD = 4.0;
        for (Map.Entry<Integer, State> en : STATES.entrySet()) {
            Entity e = mc.level.getEntity(en.getKey());
            if (e instanceof Mob m) {
                double d = m.distanceToSqr(x, y, z);
                if (d < bestD) {
                    bestD = d;
                    best = m;
                }
            }
        }
        if (best != null) {
            State s = STATES.get(best.getId());
            if (s.bubble != null && s.bubble.pinned) {
                return;
            }
            s.bubble = new Bubble(text, true);
            s.lastLine = text;
        }
    }

    /** Puts a bubble on a mob (creating its state if needed), replacing whatever it was showing. */
    static void setBubble(Mob mob, Bubble b) {
        State s = STATES.computeIfAbsent(mob.getId(), k -> {
            State n = new State();
            n.nextIdle = tick + 200;
            n.lastHurtTime = mob.hurtTime;
            n.wasAggressive = mob.isAggressive();
            n.wasBurning = mob.isOnFire();
            n.wasInWater = mob.isInWater();
            n.seenTick = tick;
            return n;
        });
        s.bubble = b;
        if (b != null) {
            s.lastLine = b.text;
            s.nextIdle = Math.max(s.nextIdle, tick + 200);
        }
    }

    /** Removes a pinned/thinking bubble from a mob (if it still has one). */
    static void clearPinned(Mob mob) {
        State s = STATES.get(mob.getId());
        if (s != null && s.bubble != null && s.bubble.pinned) {
            s.bubble = null;
        }
    }

    /** Short description of what just happened to the mob, for the AI. */
    static String recentEvents(Mob mob) {
        State s = STATES.get(mob.getId());
        if (s == null) {
            return null;
        }
        List<String> out = new ArrayList<>();
        if (tick - s.lastHurtTick < 200) {
            out.add("you were hurt a moment ago");
        }
        if (tick - s.lastBurnTick < 300) {
            out.add(mob.isOnFire() ? "you are on fire right now" : "you were just on fire");
        }
        return out.isEmpty() ? null : String.join("; ", out);
    }

    /** Picks a canned line for a mob (used when the AI is unavailable or for creatures that do not speak). */
    static String cannedLine(Mob mob, String... states) {
        for (String st : states) {
            List<String> l = candidates(mob, st);
            if (!l.isEmpty()) {
                return l.get(RNG.nextInt(l.size()));
            }
        }
        return null;
    }

    static long tickNow() {
        return tick;
    }
}
