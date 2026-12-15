package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;

/**
 * Outsider Acceptance: how a village takes to outsiders. Open (most), Fee (a toll for the day), or Closed (no one gets
 * in). Drawn from the world seed and the village's place, so it's settled before anyone arrives; the Elder can change it
 * after. Residents are never asked, and nor is a friend of the village (standing 50). The toll is not a crime: only
 * refusing it (or walking on without paying) becomes a fine.
 */
final class Tolls {
    private Tolls() {
    }

    static final int OPEN = 0, FEE = 1, CLOSED = 2;
    static final String[] RULES = {"Open", "Fee", "Closed"};
    /** Closed villages come with their walls and guards (Closed): off, a drawn Closed is a Fee. */
    static final boolean CLOSED_READY = true;
    static final int[] TOLLS = {3, 5, 8, 10};

    /** On the player: village key -> the day the toll was settled (paid, or fined for). */
    private static final String PAID = "villages_rebuilt:tolls";

    /** Asked for the toll: player -> {village key, tick asked}; the speaker. */
    private static final Map<UUID, Object[]> ASKED = new HashMap<>();
    /** Warned on the way in today: player|vk|day. */
    private static final java.util.Set<String> WARNED = new java.util.HashSet<>();
    /** Village key -> its structure start (Long.MIN_VALUE: none, a founded village or a lone bell). */
    private static final Map<String, Long> STARTS = new HashMap<>();

    static void clear() {
        ASKED.clear();
        WARNED.clear();
        STARTS.clear();
    }

    // ---------------------------------------------------------------- the law

    private static Random draw(ServerLevel level, ChunkPos start) {
        return new Random(level.getSeed() * 0x5DEECE66DL ^ start.toLong() * 31L ^ 0x70117L);
    }

    /** The rule a world's village starts with, from the seed and where it stands (never Closed near world spawn). */
    static int drawn(ServerLevel level, ChunkPos start) {
        if (start == null) {
            return OPEN;
        }
        double d = draw(level, start).nextDouble();
        int rule = d < 0.80 ? OPEN : d < 0.95 ? FEE : CLOSED;
        if (rule == CLOSED) {
            BlockPos sp = level.getSharedSpawnPos();
            BlockPos mid = start.getMiddleBlockPosition(sp.getY());
            if (!CLOSED_READY || level.dimension() != net.minecraft.world.level.Level.OVERWORLD
                    || mid.distSqr(sp) < 1024.0 * 1024.0) {
                rule = FEE;
            }
        }
        return rule;
    }

    private static int drawnToll(ServerLevel level, ChunkPos start) {
        Random r = draw(level, start);
        r.nextDouble();
        return TOLLS[r.nextInt(TOLLS.length)];
    }

    private static ChunkPos start(ServerLevel level, BlockPos main) {
        String vk = Builds.vkey(level, main);
        Long s = STARTS.get(vk);
        if (s == null) {
            ChunkPos c = Settlements.ofBell(level, main) != null ? null : Neighbours.startAt(level, main);
            s = c == null ? Long.MIN_VALUE : c.toLong();
            STARTS.put(vk, s);
        }
        return s == Long.MIN_VALUE ? null : new ChunkPos(s);
    }

    /** This village's rule: the Elder's, or as drawn (founded villages start Open; Closed only where no player has standing). */
    static int rule(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        Laws.Book b = Laws.of(level, main);
        if (b.outsiders >= 0) {
            return Math.min(b.outsiders, CLOSED_READY ? CLOSED : FEE);
        }
        int r = drawn(level, start(level, main));
        if (r == CLOSED) {
            var t = LifeState.data.standing == null ? null : LifeState.data.standing.get(Builds.vkey(level, main));
            if (t != null && !t.isEmpty()) {
                r = FEE; // someone already has standing here (an older world): a toll at most
            }
        }
        return r;
    }

    /** The rule for a neighbour not visited yet (notices and surveys never go to a Closed one). */
    static boolean closed(ServerLevel level, ChunkPos start) {
        return drawn(level, start) == CLOSED;
    }

    static int toll(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        Laws.Book b = Laws.of(level, main);
        if (b.toll > 0) {
            return b.toll;
        }
        ChunkPos s = start(level, main);
        return s == null ? 5 : drawnToll(level, s);
    }

    /** The rule in a few words: "Open", "Fee · 5 emeralds", "Closed". */
    static String describe(ServerLevel level, BlockPos bell) {
        int r = rule(level, bell);
        return r == FEE ? "Toll · " + toll(level, bell) + " emeralds" : RULES[r];
    }

    /** The Laws page button: Open -> toll 3 -> 5 -> 8 -> 10 -> Open. True if harsher. */
    static boolean cycle(ServerLevel level, BlockPos bell, Laws.Book b) {
        int r = rule(level, bell), t = toll(level, bell);
        if (r == OPEN) {
            b.outsiders = FEE;
            b.toll = TOLLS[0];
            return true;
        }
        for (int i = 0; i < TOLLS.length - 1; i++) {
            if (t <= TOLLS[i]) {
                b.outsiders = FEE;
                b.toll = TOLLS[i + 1];
                return true;
            }
        }
        b.outsiders = OPEN;
        return false;
    }

    /**
     * A villager elder's decree, now and then (a week apart at most): a toll after the horde has come, and open again
     * once the village is doing well. Never to or from Closed.
     */
    static void decree(ServerLevel level, BlockPos main, Laws.Book b, String elder) {
        long day = level.getDayTime() / 24000L;
        if (b.outsiderDay >= 0 && day - b.outsiderDay < 7) {
            return;
        }
        int r = rule(level, main);
        if (r == OPEN && Hordes.rungSince(level, main, 2)) {
            b.outsiders = FEE;
            b.toll = toll(level, main);
            b.outsiderDay = day;
            LifeState.save();
            Treasury.note(level, main, elder + " decreed a toll of " + b.toll + " emeralds on outsiders, after the horde");
        } else if (r == FEE && Treasury.balance(level, main) > 150 && !Threats.active(level, main)
                && !Hordes.rungSince(level, main, 7)) {
            b.outsiders = OPEN;
            b.outsiderDay = day;
            LifeState.save();
            Treasury.note(level, main, elder + " lifted the toll on outsiders, the village doing well");
        }
    }

    // ---------------------------------------------------------------- the toll

    private static CompoundTag paidTag(ServerPlayer p) {
        CompoundTag d = p.getPersistentData();
        if (!d.contains(PAID)) {
            d.put(PAID, new CompoundTag());
        }
        return d.getCompound(PAID);
    }

    private static boolean settled(ServerPlayer p, String vk, long day) {
        CompoundTag t = paidTag(p);
        return t.contains(vk) && t.getLong(vk) == day;
    }

    private static void settle(ServerPlayer p, String vk, long day) {
        paidTag(p).putLong(vk, day);
        ASKED.remove(p.getUUID());
    }

    /** Never asked: residents, friends of the village, creative players. */
    private static boolean exempt(ServerLevel level, BlockPos main, ServerPlayer p) {
        return Crimes.exempt(p) || Rank.atLeast(level, main, p, Rank.RESIDENT)
                || Crimes.villageRegard(level, main, p) >= LifeSettings.get().tollWaiveStanding;
    }

    /** Inside the village: within its palisade (lobes and all), or its bounds without one; margin blocks more. */
    static boolean inside(ServerLevel level, BlockPos main, double x, double z, double margin) {
        Settlements.Settlement st = Settlements.ofBell(level, main);
        if (st != null && st.wallR > 0) {
            return Builds.nearWall(st, main, x, z, margin);
        }
        int reach = Palisades.reach(level, main);
        int r = reach > 0 ? reach : st != null ? st.radius : LifeSettings.get().villageRadius;
        return Math.hypot(x - main.getX(), z - main.getZ()) <= r + margin;
    }

    /** Villages raided today: village key -> day. */
    private static final java.util.Map<String, Long> RAIDED = new java.util.HashMap<>();

    /** A raid is on here, or was today. */
    static boolean raidedToday(ServerLevel level, BlockPos main) {
        String vk = Builds.vkey(level, main);
        long day = level.getDayTime() / 24000L;
        if (level.getRaidAt(main) != null) {
            RAIDED.put(vk, day);
            return true;
        }
        Long d = RAIDED.get(vk);
        return d != null && d == day;
    }

    /** Owes the toll here today (and may be asked for it). */
    static boolean owes(ServerLevel level, BlockPos bell, ServerPlayer p) {
        if (!LifeSettings.get().outsiderLaw || bell == null) {
            return false;
        }
        BlockPos main = Crimes.main(level, bell);
        if (raidedToday(level, main)) {
            return false; // no toll on a day of a raid
        }
        return rule(level, main) == FEE && !exempt(level, main, p)
                && !settled(p, Builds.vkey(level, main), level.getDayTime() / 24000L);
    }

    /** Every second: warnings on the way in, the toll asked for inside, and a fine for walking on without paying. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 20 != 7) {
            return;
        }
        if (!LifeSettings.get().outsiderLaw) {
            ASKED.clear();
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            if (p.isSpectator() || p.isDeadOrDying() || Jails.held(p)) {
                continue;
            }
            BlockPos near = Crimes.bell(level, p.blockPosition(), 160);
            if (near == null) {
                ASKED.remove(p.getUUID());
                continue;
            }
            BlockPos main = Crimes.main(level, near);
            if (!owes(level, main, p)) {
                ASKED.remove(p.getUUID());
                continue;
            }
            String vk = Builds.vkey(level, main);
            long day = level.getDayTime() / 24000L;
            int toll = toll(level, main);
            String place = Standing.placeName(level, main);
            boolean in = inside(level, main, p.getX(), p.getZ(), 0);
            if (!in) {
                Object[] a = ASKED.get(p.getUUID());
                if (a != null && vk.equals(a[0])) {
                    ASKED.remove(p.getUUID()); // walked back out: no harm done
                }
                if (inside(level, main, p.getX(), p.getZ(), 16) && WARNED.add(p.getUUID() + "|" + vk + "|" + day)) {
                    p.sendSystemMessage(Msg.of(Msg.g(place) + " asks a toll of " + Msg.g(toll + " emeralds")
                            + " of outsiders, good for the day. A guard will ask you for it."));
                    p.displayClientMessage(Component.literal("Toll ahead: " + toll + " emeralds").withStyle(ChatFormatting.YELLOW), true);
                }
                continue;
            }
            Object[] a = ASKED.get(p.getUUID());
            int now = srv.getTickCount();
            if (a == null || !vk.equals(a[0])) {
                Mob m = asker(level, main, p);
                if (m == null) {
                    continue; // nobody about to ask: they'll ask when they see you
                }
                ASKED.put(p.getUUID(), new Object[] {vk, now, m.getUUID()});
                m.getNavigation().moveTo(p, 0.7);
                Dialogue.showToll(p, m, vk, line(toll, place), replies(toll, p), true);
                continue;
            }
            // asked already: the guard keeps after them; past a minute inside unpaid, it's a fine
            if (level.getEntity((UUID) a[2]) instanceof Mob m && m.isAlive() && m.distanceToSqr(p) > 9) {
                m.getNavigation().moveTo(p, 0.7);
            }
            if (now - (int) a[1] > 1200) {
                refuse(level, main, p, false);
            }
        }
    }

    /** Who asks: the nearest guard about (they see you), else the elder near the bell. */
    private static Mob asker(ServerLevel level, BlockPos main, ServerPlayer p) {
        Mob best = null;
        for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(p.blockPosition()).inflate(32, 12, 32),
                m -> m.isAlive() && GuardCompat.isGuard(m) && !Jails.prisoner(m) && m.hasLineOfSight(p))) {
            if (best == null || m.distanceToSqr(p) < best.distanceToSqr(p)) {
                best = m;
            }
        }
        if (best != null) {
            return best;
        }
        Mob e = Elder.elder(level, main);
        return e != null && e.isAlive() && e.distanceToSqr(p) < 32 * 32 ? e : null;
    }

    static String line(int toll, String place) {
        return "~Hold there. Outsiders pay " + toll + " emeralds to come into " + place + ". It's good till tomorrow.";
    }

    static List<String[]> replies(int toll, ServerPlayer p) {
        List<String[]> out = new ArrayList<>();
        int have = p.getInventory().countItem(Items.EMERALD);
        out.add(new String[] {"toll:pay", "Pay {}", have >= toll ? "" : "You haven't " + toll + " emeralds",
                "minecraft:emerald*" + toll});
        out.add(new String[] {"toll:refuse", "Refuse", ""});
        out.add(new String[] {"toll:leave", "Leave", ""});
        return out;
    }

    /** A choice in the toll box: the line to say back, or null to close it. */
    static String choose(ServerPlayer p, String vk, String choice) {
        ServerLevel level = p.serverLevel();
        BlockPos main = Works.bellOf(level, vk);
        if (main == null) {
            return null;
        }
        if (choice.equals("toll:pay")) {
            int toll = toll(level, main);
            if (p.getInventory().countItem(Items.EMERALD) < toll) {
                return "~Come back with the emeralds, then.";
            }
            int left = toll;
            for (int i = 0; i < p.getInventory().getContainerSize() && left > 0; i++) {
                var s = p.getInventory().getItem(i);
                if (s.is(Items.EMERALD)) {
                    int n = Math.min(left, s.getCount());
                    s.shrink(n);
                    left -= n;
                }
            }
            Treasury.add(level, main, toll, "a toll from " + p.getName().getString(), false);
            settle(p, vk, level.getDayTime() / 24000L);
            p.sendSystemMessage(Msg.of("You paid the toll of " + Msg.g(toll + " emeralds") + " to "
                    + Msg.g(Standing.placeName(level, main)) + ". You're welcome here until tomorrow."));
            return "~Welcome, then. Mind the law while you're here.";
        }
        if (choice.equals("toll:refuse")) {
            refuse(level, main, p, true);
            return null;
        }
        return null; // Leave: a minute to pay or go
    }

    /** Refused, or walked on a minute without paying: the toll becomes a fine (settled for the day). */
    private static void refuse(ServerLevel level, BlockPos main, ServerPlayer p, boolean said) {
        String vk = Builds.vkey(level, main);
        int toll = toll(level, main);
        settle(p, vk, level.getDayTime() / 24000L);
        Crimes.add(level, main, p, Laws.fine(level, main, toll), said ? "refusing the toll" : "not paying the toll", false, false);
        Works.say(p, (said ? "You refused the toll" : "You walked on without paying the toll") + " of "
                + Standing.placeName(level, main) + ": now it's a fine.", ChatFormatting.RED);
    }
}
