package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;

/**
 * Villages closed to outsiders (Outsider Law, Closed). Before anyone gets near, the village has its palisade up all at
 * once, with no gateways, its jail built, and its guards keeping the watch posts at night. An outsider found inside is
 * told to leave and shoved back the way they came for about a minute; then the guards lose patience and mean to take
 * them in (a fine for trespassing, and the fight that lands them in the jail). Let out, they're walked out of the
 * village. Nothing stops a determined outsider but the guards: there's no teleporting back.
 */
final class Closed {
    private Closed() {
    }

    /** About a minute inside, once seen, before the guards turn on them. */
    private static final int PATIENCE = 1200;
    private static final int TRESPASS_FINE = 5;

    /** Someone seen inside a closed village today: how long they've been in, who's seeing them out. */
    private static final class Trespass {
        String vk;
        long day, last, shove;
        int spent;
        UUID guard;
        boolean hostile;
    }

    private static final Map<UUID, Trespass> SEEN = new HashMap<>();
    /** Warned on the way in today: player|vk|day. */
    private static final Set<String> WARNED = new HashSet<>();

    static void clear() {
        SEEN.clear();
        WARNED.clear();
    }

    /** Being seen out of a closed village right now (the talk box with a guard says so). */
    static boolean trespassing(ServerPlayer p, String vk) {
        Trespass t = SEEN.get(p.getUUID());
        return t != null && t.vk.equals(vk) && t.day == p.level().getDayTime() / 24000L;
    }

    /** Let out of the jail: what happened in the village is over. */
    static void forget(ServerPlayer p) {
        SEEN.remove(p.getUUID());
    }

    static String line(String place) {
        return "~" + place + " is closed to outsiders. Turn around and go back the way you came.";
    }

    static List<String[]> replies() {
        List<String[]> out = new ArrayList<>();
        out.add(new String[] {"toll:leave", "Leave", ""});
        return out;
    }

    // ---------------------------------------------------------------- the village made ready

    /** Every half second: closed villages near players get ready (wall, jail, watch), and outsiders inside are seen out. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 10 != 3) {
            return;
        }
        if (!LifeSettings.get().outsiderLaw) {
            SEEN.clear();
            return;
        }
        Set<String> seen = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 160);
            if (bell == null) {
                continue;
            }
            BlockPos main = Crimes.main(level, bell);
            if (Tolls.rule(level, main) != Tolls.CLOSED) {
                continue;
            }
            if (seen.add(Builds.vkey(level, main))) {
                prepare(level, main);
                mendBreach(level, main);
            }
            if (!Tolls.raidedToday(level, main)) { // on a day of a raid the guards have other work
                enforce(level, main, p);
            }
        }
    }

    /** The wall raised (no gateways), the jail built, the watch posts kept: before anyone arrives. */
    private static void prepare(ServerLevel level, BlockPos main) {
        if (!level.hasChunkAt(main)) {
            return;
        }
        Settlements.Settlement st = Settlements.wall(level, main);
        String k = Builds.vkey(level, main);
        if (st == null) {
            st = new Settlements.Settlement();
            st.id = "world:" + k;
            st.dim = level.dimension().location().toString();
            st.name = Standing.placeName(level, main);
            st.style = Builds.styleOf(level, main);
            st.x = main.getX();
            st.y = main.getY();
            st.z = main.getZ();
            st.radius = LifeSettings.get().villageRadius;
            st.day = level.getDayTime() / 24000L;
            LifeState.data.walls.put(k, st);
            LifeState.save();
        }
        if (!st.sealed) {
            st.sealed = true;
            st.wallDone = false; // a wall it had already: its gateways are walled up
            st.wallAt = 0;
            LifeState.save();
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} is closed to outsiders: walling itself in", st.name);
        }
        Laws.Book law = Laws.of(level, main);
        if (law.posture != 1) {
            law.posture = 1; // the watch posts are kept every night
            LifeState.save();
        }
        if (LifeSettings.get().palisades && !st.wallDone && !Palisades.ownOff(level, main)) {
            Builds.sealNow(level, st, main, 64);
        }
        Jails.ensure(level, main);
    }

    /**
     * The morning after a raid broke through the wall: the gap is mended, walled up, or (if someone was made the
     * village's hero) made a gateway for them.
     */
    private static void mendBreach(ServerLevel level, BlockPos main) {
        String vk = Builds.vkey(level, main);
        long[] br = LifeState.data.breaches.get(vk);
        if (br == null || level.getRaidAt(main) != null) {
            return;
        }
        long day = level.getDayTime() / 24000L, tod = level.getDayTime() % 24000L;
        if (day <= br[0] || tod < 1000) {
            return;
        }
        Settlements.Settlement st = Settlements.wall(level, main);
        LifeState.data.breaches.remove(vk);
        LifeState.save();
        if (st == null) {
            return;
        }
        int[] idx = new int[br.length - 2];
        for (int i = 2; i < br.length; i++) {
            idx[i - 2] = (int) br[i];
        }
        Builds.mend(level, st, main, idx, br[1] == 1);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} mended the breach in its wall{}", st.name, br[1] == 1 ? " as a gateway" : "");
    }

    // ---------------------------------------------------------------- outsiders inside

    private static void enforce(ServerLevel level, BlockPos main, ServerPlayer p) {
        UUID id = p.getUUID();
        if (p.isSpectator() || p.isDeadOrDying() || Jails.held(p) || Crimes.exempt(p)
                || Rank.atLeast(level, main, p, Rank.RESIDENT) || Omens.heroCount(level, main, p) > 0) {
            return;
        }
        String vk = Builds.vkey(level, main);
        long day = level.getDayTime() / 24000L, now = level.getGameTime();
        String place = Standing.placeName(level, main);
        Trespass t = SEEN.get(id);
        if (t != null && (!t.vk.equals(vk) || t.day != day)) {
            SEEN.remove(id);
            t = null;
        }
        if (!Tolls.inside(level, main, p.getX(), p.getZ(), 0)) {
            if (t != null) {
                t.last = 0; // out: the clock stops (it starts again where it left off, today)
            }
            if (Tolls.inside(level, main, p.getX(), p.getZ(), 16) && WARNED.add(id + "|" + vk + "|" + day)) {
                p.sendSystemMessage(Msg.of(Msg.g(place) + " is closed to outsiders. Its guards will turn you away."));
                p.displayClientMessage(Component.literal("Closed to outsiders").withStyle(ChatFormatting.RED), true);
            }
            return;
        }
        if (t == null) {
            Mob g = seer(level, p);
            if (g == null) {
                return; // nobody's seen them yet
            }
            t = new Trespass();
            t.vk = vk;
            t.day = day;
            t.guard = g.getUUID();
            t.last = now;
            SEEN.put(id, t);
            g.getNavigation().moveTo(p, 0.9);
            Dialogue.showToll(p, g, vk, line(place), replies(), true);
            Works.say(p, "You're trespassing in " + Msg.b(place) + ", which is closed to outsiders. Leave, or in a minute"
                    + " the guards will take you in.", ChatFormatting.RED);
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} was found trespassing in {}", p.getName().getString(), place);
            return;
        }
        if (t.last > 0) {
            t.spent += (int) Math.min(40, now - t.last);
        }
        t.last = now;
        Mob g = level.getEntity(t.guard) instanceof Mob m && m.isAlive() && !Jails.prisoner(m) ? m : null;
        if (g == null || g.distanceToSqr(p) > 48 * 48) {
            g = seer(level, p);
            if (g != null) {
                t.guard = g.getUUID();
            }
        }
        if (t.hostile) {
            LifeState.Crime c = Crimes.rec(level, Crimes.anchor(level, main, 96, id, false), id, false);
            if (c != null) {
                c.lastViolence = now; // still inside: still fair game
            }
            // the guards who see them go after them (the law allows it: they've been told)
            for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(32, 12, 32),
                    m -> m.isAlive() && GuardCompat.isGuard(m) && !Jails.prisoner(m) && !m.isSleeping() && m.hasLineOfSight(p))) {
                if (m.getTarget() != p) {
                    m.setTarget(p);
                }
            }
            return;
        }
        if (t.spent >= PATIENCE) {
            turn(level, main, p, t, place);
            return;
        }
        if (g == null) {
            return;
        }
        if (g.distanceToSqr(p) > 2.5 * 2.5) {
            g.getNavigation().moveTo(p, 0.9);
        } else if (now - t.shove >= 50) {
            shove(level, main, p, g);
            t.shove = now;
        }
    }

    /** A guard who can see them (the nearest), or null. */
    private static Mob seer(ServerLevel level, ServerPlayer p) {
        Mob best = null;
        for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(p.blockPosition()).inflate(32, 12, 32),
                m -> m.isAlive() && GuardCompat.isGuard(m) && !Jails.prisoner(m) && !m.isSleeping() && m.hasLineOfSight(p))) {
            if (best == null || m.distanceToSqr(p) < best.distanceToSqr(p)) {
                best = m;
            }
        }
        return best;
    }

    /** Pushed back toward the way out (away from the bell): no harm done, just plain enough. */
    private static void shove(ServerLevel level, BlockPos main, ServerPlayer p, Mob g) {
        double dx = p.getX() - main.getX(), dz = p.getZ() - main.getZ(), len = Math.hypot(dx, dz);
        if (len < 1) {
            dx = p.getX() - g.getX();
            dz = p.getZ() - g.getZ();
            len = Math.max(0.01, Math.hypot(dx, dz));
        }
        g.getLookControl().setLookAt(p);
        g.swing(InteractionHand.MAIN_HAND);
        p.knockback(0.9, -dx / len, -dz / len); // knockback pushes away from the point given
        p.hurtMarked = true;
        level.playSound(null, p.blockPosition(), SoundEvents.PLAYER_ATTACK_KNOCKBACK, SoundSource.HOSTILE, 0.8f, 0.9f);
        p.displayClientMessage(Component.literal(g.getName().getString() + " shoves you back. Leave.")
                .withStyle(ChatFormatting.RED), true);
    }

    /** A minute inside: a fine for trespassing, and the guards mean to take them in. */
    private static void turn(ServerLevel level, BlockPos main, ServerPlayer p, Trespass t, String place) {
        t.hostile = true;
        Crimes.add(level, main, p, TRESPASS_FINE, "trespassing", false, false);
        LifeState.Crime c = Crimes.rec(level, Crimes.anchor(level, main, 96, p.getUUID(), true), p.getUUID(), true);
        if (c != null) {
            c.lastViolence = level.getGameTime(); // the guards may fight them now
            LifeState.save();
        }
        Dialogue.close(p, null);
        Works.say(p, "The guards of " + Msg.b(place) + " have had enough: they mean to " + Msg.g("take you in") + ".",
                ChatFormatting.RED);
        VillagesRebuilt.LOG.info("[villages_rebuilt] The guards of {} turned on {} for trespassing", place, p.getName().getString());
    }
}
