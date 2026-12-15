package io.github.highverve.villagesrebuilt;

import net.minecraft.core.BlockPos;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.gossip.GossipType;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;

/**
 * How much a villager (or guard...) likes each player, -100..100, kept in the mob's own saved data. Villagers also
 * fold in vanilla reputation, and changes feed vanilla gossip, so being liked lowers trade prices too.
 */
final class Regard {
    private static final String KEY = "villages_rebuilt:regard";
    private static final String TALK = "villages_rebuilt:talk_gain";
    private static final String KILLS = "villages_rebuilt:kill_thanks";

    private Regard() {
    }

    private static final String MEND = "villages_rebuilt:regard_day";
    private static final String PEAK = "villages_rebuilt:regard_peak";
    private static final String GRUDGE = "villages_rebuilt:grudge";

    /** After a killing, the village's dislike only fades to -10 until amends are made (fine paid, service done). */
    static void grudge(Mob mob, UUID player, boolean on) {
        CompoundTag root = mob.getPersistentData();
        CompoundTag g = root.getCompound(GRUDGE);
        if (on) {
            g.putBoolean(player.toString(), true);
        } else {
            g.remove(player.toString());
        }
        root.put(GRUDGE, g);
    }

    /**
     * Feelings drift: negative regard moves 3 a day back toward neutral (only to -10 while a killing grudge stands);
     * positive regard fades 1 a day, but never below the highest milestone reached (25, 50, 75, 100).
     */
    private static void mend(Mob mob) {
        CompoundTag root = mob.getPersistentData();
        long day = mob.level().getDayTime() / 24000L;
        if (!root.contains(MEND)) {
            root.putLong(MEND, day);
            return;
        }
        long days = day - root.getLong(MEND);
        if (days <= 0) {
            return;
        }
        root.putLong(MEND, day);
        CompoundTag t = root.getCompound(KEY), peak = root.getCompound(PEAK), grudge = root.getCompound(GRUDGE);
        for (String k : t.getAllKeys()) {
            int v = t.getInt(k);
            if (v < 0) {
                int cap = grudge.getBoolean(k) ? -10 : 0;
                if (v < cap) {
                    t.putInt(k, (int) Math.min(cap, v + 3 * days));
                }
            } else if (v > 0) {
                int pk = Math.max(peak.getInt(k), v);
                peak.putInt(k, pk);
                int floor = Math.min(100, pk / 25 * 25);
                if (v > floor) {
                    t.putInt(k, (int) Math.max(floor, v - days));
                }
            }
        }
        root.put(KEY, t);
        root.put(PEAK, peak);
    }

    /** The mob's own feeling about the player (without vanilla reputation). */
    static int own(Mob mob, UUID player) {
        if (!mob.level().isClientSide()) {
            mend(mob);
        }
        CompoundTag t = mob.getPersistentData().getCompound(KEY);
        return t.getInt(player.toString());
    }

    /** Overall regard, -100..100. */
    static int get(Mob mob, Player player) {
        int r = own(mob, player.getUUID());
        if (mob instanceof Villager v) {
            r += Math.max(-30, Math.min(30, v.getPlayerReputation(player) / 4));
        } else if (GuardCompat.isGuard(mob)) {
            r += Math.max(-30, Math.min(30, GuardCompat.reputation(mob, player) / 4));
        }
        return Math.max(-100, Math.min(100, r));
    }

    /** A change of regard; the village's standing moves by its share of the village (see Standing). */
    static void adjust(Mob mob, Player player, int delta) {
        adjust(mob, player, delta, -1);
    }

    /** A kindness (or wrong) done to this one villager: standing moves by a quarter of it. */
    static void adjustPersonal(Mob mob, Player player, int delta) {
        adjust(mob, player, delta, 0.25);
    }

    /** Talk: regard only, standing doesn't move. */
    static void adjustRegardOnly(Mob mob, Player player, int delta) {
        adjust(mob, player, delta, 0);
    }

    /** The folk counted for a village's standing, a second at a time (a reward to everyone asks once, not once each). */
    private static final java.util.Map<String, long[]> FOLK_COUNT = new java.util.HashMap<>();

    /** @param share of the change that goes to standing; -1 for "one villager's share of the village". */
    private static void adjust(Mob mob, Player player, int delta, double share) {
        if (delta == 0) {
            return;
        }
        if (delta > 0 && Omens.has(player, ModEffects.KINDRED)) {
            delta += Math.max(1, delta / 2); // a blessing from the falling petals: half again
        }
        BlockPos main = null;
        if (share != 0 && mob.level() instanceof net.minecraft.server.level.ServerLevel sl && !mob.isBaby()) {
            String vk = mob instanceof net.minecraft.world.entity.npc.Villager v ? Membership.of(sl, v) : null;
            BlockPos bell = vk != null ? keyPos(vk) : Crimes.bell(sl, mob.blockPosition(), 96);
            if (bell != null && (vk == null || sl.dimension().location().toString().equals(vk.substring(0, vk.indexOf('|'))))) {
                main = Crimes.main(sl, bell);
                Standing.ensure(sl, main, player.getUUID());
            }
        }
        int before = own(mob, player.getUUID());
        set(mob, player.getUUID(), before + delta);
        int moved = own(mob, player.getUUID()) - before;
        if (main != null && moved != 0) {
            var sl = (net.minecraft.server.level.ServerLevel) mob.level();
            double part = share;
            if (share < 0) {
                String k = Builds.vkey(sl, main);
                long now = sl.getGameTime();
                long[] c = FOLK_COUNT.get(k);
                if (c == null || now - c[0] > 20) {
                    c = new long[] {now, Math.max(1, Crimes.folk(sl, main).size())};
                    FOLK_COUNT.put(k, c);
                }
                part = 1.0 / c[1];
            }
            Standing.add(sl, main, player.getUUID(), moved * part);
        }
        if (LifeSettings.get().regardParticles && mob.level() instanceof net.minecraft.server.level.ServerLevel sl) {
            int n = Math.min(8, 1 + Math.abs(delta) / 2);
            sl.sendParticles(delta > 0 ? net.minecraft.core.particles.ParticleTypes.HAPPY_VILLAGER
                            : net.minecraft.core.particles.ParticleTypes.ANGRY_VILLAGER, mob.getX(), mob.getEyeY() + 0.4,
                    mob.getZ(), delta > 0 ? n * 2 : Math.max(1, n / 2), 0.35, 0.25, 0.35, 0);
        }
        var gossips = mob instanceof Villager v ? v.getGossips() : GuardCompat.isGuard(mob) ? GuardCompat.gossips(mob) : null;
        if (gossips != null) {
            gossips.add(player.getUUID(), delta > 0 ? GossipType.MINOR_POSITIVE : GossipType.MINOR_NEGATIVE,
                    Math.abs(delta));
        }
    }

    /** "minecraft:overworld|x,y,z" -> its position. */
    private static BlockPos keyPos(String vk) {
        try {
            String[] f = vk.substring(vk.indexOf('|') + 1).split(",");
            return new BlockPos(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Will this mob attack the player on sight (guards: their reputation; golems: villagers around them)? */
    static boolean hostile(Mob mob, Player p) {
        if (LifeSettings.get().forgivingGuards && (GuardCompat.isGuard(mob)
                || mob instanceof net.minecraft.world.entity.animal.IronGolem)) {
            return mob.getTarget() == p || mob.level() instanceof net.minecraft.server.level.ServerLevel sl
                    && Crimes.activeThreat(sl, mob.blockPosition(), p);
        }
        if (GuardCompat.isGuard(mob)) {
            return GuardCompat.reputation(mob, p) <= GuardCompat.threshold();
        }
        if (mob instanceof net.minecraft.world.entity.animal.IronGolem g) {
            if (g.getTarget() == p || p.getUUID().equals(g.getPersistentAngerTarget())) {
                return true;
            }
            return !g.isPlayerCreated() && !mob.level().getEntitiesOfClass(Villager.class, g.getBoundingBox().inflate(10, 8, 10),
                    v -> v.getPlayerReputation(p) <= -100).isEmpty();
        }
        return false;
    }

    /** A newborn starts out feeling about each player as its parents do on average (one who never met them counts 0). */
    static void inherit(Mob child, Mob a, Mob b) {
        java.util.Set<String> players = new java.util.HashSet<>(a.getPersistentData().getCompound(KEY).getAllKeys());
        players.addAll(b.getPersistentData().getCompound(KEY).getAllKeys());
        for (String k : players) {
            UUID id;
            try {
                id = UUID.fromString(k);
            } catch (IllegalArgumentException ex) {
                continue;
            }
            int avg = Math.round((own(a, id) + own(b, id)) / 2f);
            if (avg != 0) {
                set(child, id, avg);
            }
        }
    }

    static void set(Mob mob, UUID player, int value) {
        CompoundTag root = mob.getPersistentData();
        CompoundTag t = root.getCompound(KEY);
        int v = Math.max(-100, Math.min(100, value));
        t.putInt(player.toString(), v);
        root.put(KEY, t);
        CompoundTag peak = root.getCompound(PEAK);
        if (v > peak.getInt(player.toString())) {
            peak.putInt(player.toString(), v);
            root.put(PEAK, peak);
        }
    }

    /** Regard earned by talking, capped per in-game day so chat can't be farmed. */
    static void fromTalk(Mob mob, Player player, int mood) {
        mood = Appearance.onTalk(mob, player, Math.max(-3, Math.min(3, mood)));
        if (mood > 0) {
            mood = 1; // a pleasant message is worth one point, however glowing
            long day = mob.level().getDayTime() / 24000L;
            CompoundTag root = mob.getPersistentData();
            CompoundTag t = root.getCompound(TALK);
            if (t.getLong("day") != day) {
                t.putLong("day", day);
                t.putInt("gained", 0);
            }
            int room = LifeSettings.get().talkRegardPerDay - t.getInt("gained");
            mood = Math.min(mood, Math.max(0, room));
            t.putInt("gained", t.getInt("gained") + mood);
            root.put(TALK, t);
        } else if (mood < 0) {
            // a little put out is nothing; only real offense costs, and at most 3 a day from talk
            mood = mood + 1;
            long day = mob.level().getDayTime() / 24000L;
            CompoundTag root = mob.getPersistentData();
            CompoundTag t = root.getCompound(TALK);
            if (t.getLong("lostDay") != day) {
                t.putLong("lostDay", day);
                t.putInt("lost", 0);
            }
            int take = Math.min(-mood, Math.max(0, 3 - t.getInt("lost")));
            t.putInt("lost", t.getInt("lost") + take);
            root.put(TALK, t);
            mood = -take;
        }
        adjustRegardOnly(mob, player, mood);
    }

    private static final String RUDE = "villages_rebuilt:rude_loss";

    /** Rudeness and crude talk: a small loss, at most 12 a day per mob so a bad mood can't sink everything. */
    static void fromRudeness(Mob mob, Player player, int amount) {
        if (amount <= 0) {
            return;
        }
        long day = mob.level().getDayTime() / 24000L;
        CompoundTag root = mob.getPersistentData();
        CompoundTag t = root.getCompound(RUDE);
        if (t.getLong("day") != day) {
            t.putLong("day", day);
            t.putInt("lost", 0);
        }
        int take = Math.min(amount, Math.max(0, 8 - t.getInt("lost")));
        t.putInt("lost", t.getInt("lost") + take);
        root.put(RUDE, t);
        adjustRegardOnly(mob, player, -take);
    }

    /** After two villagers talk, their opinions of the player drift a little toward each other. */
    static void spread(Mob a, Mob b, UUID player) {
        int ra = own(a, player), rb = own(b, player);
        String bond = Bonds.kind(a, b);
        if (ra == rb || "rival".equals(bond)) {
            return; // rivals don't take each other's word for anything
        }
        double f = "friend".equals(bond) || "partner".equals(bond) ? 0.3 : 0.15;
        set(a, player, ra + (int) Math.round((rb - ra) * f));
        set(b, player, rb + (int) Math.round((ra - rb) * f));
    }

    /** Villagers nearby are grateful when the player kills a monster near them (a little, a few times a day). */
    static void onDeath(LivingDeathEvent e) {
        if (e.getEntity().level().isClientSide() || !(e.getEntity() instanceof Enemy)
                || !(e.getSource().getEntity() instanceof Player p)) {
            return;
        }
        long day = e.getEntity().level().getDayTime() / 24000L;
        for (Mob m : e.getEntity().level().getEntitiesOfClass(Mob.class, e.getEntity().getBoundingBox().inflate(16),
                m -> m.isAlive() && (m instanceof AbstractVillager || Forgive.friendly(m)))) {
            CompoundTag root = m.getPersistentData();
            CompoundTag t = root.getCompound(KILLS);
            if (t.getLong("day") != day) {
                t.putLong("day", day);
                t.putInt("n", 0);
            }
            if (t.getInt("n") < 5) {
                t.putInt("n", t.getInt("n") + 1);
                root.put(KILLS, t);
                adjust(m, p, 1);
            }
        }
    }

    /** Words for a regard value, for the AI. */
    static String words(int r) {
        if (r >= 70) {
            return "you're very fond of them and trust them completely";
        }
        if (r >= 40) {
            return "you like them a lot";
        }
        if (r >= 15) {
            return "you like them";
        }
        if (r > -15) {
            return "you don't know them well yet";
        }
        if (r > -40) {
            return "you're wary of them";
        }
        if (r > -70) {
            return "you dislike them";
        }
        return "you can't stand them and don't trust them at all";
    }
}
