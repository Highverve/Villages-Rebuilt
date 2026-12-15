package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.trading.MerchantOffer;

/**
 * Omens: a village's hidden events, beside the Calendar. Every two to four days something unusual comes over a village,
 * and on holidays sometimes too; nobody can see what's coming (the Creative Ledger can). Phase one is the rains: odd
 * weather falling over the village for a few minutes, some of it only strange, some of it a blessing for whoever stands
 * out under it (Silver Tongue, Kindred, Good Fortune, until the next dawn). The weather is told of; the blessing isn't.
 * Like the Calendar it follows the world's days: a village nobody is near simply misses its omen.
 */
final class Omens {
    private Omens() {
    }

    /** A kind of omen: its particles, and what's said when it comes. */
    record Kind(String id, String name, String line, Holder<MobEffect> blessing, int weight) {
    }

    static final List<Kind> KINDS = List.of(
            new Kind("silver", "Silver sparks", "Silver sparks drift down over %s.", ModEffects.SILVER_TONGUE, 2),
            new Kind("petals", "Falling petals", "Pale petals fall over %s from a clear sky.", ModEffects.KINDRED, 2),
            new Kind("glints", "Golden glints", "Golden glints drift down over %s.", ModEffects.GOOD_FORTUNE, 2),
            new Kind("ash", "Ash", "Grey ash drifts over %s, though nothing is burning.", null, 1),
            new Kind("white_ash", "White ash", "White ash falls softly over %s.", null, 1),
            new Kind("glyphs", "Rising glyphs", "Faint glyphs rise from the ground all over %s.", null, 1),
            new Kind("tears", "Violet drops", "Violet drops fall over %s out of nowhere.", null, 1),
            // never picked by chance: the omen of a raid, a purple haze the day before raiders come
            new Kind("omen", "Omen haze", "A purple haze hangs over %s.", null, 0));

    static final Kind OMEN = KINDS.get(KINDS.size() - 1);

    /** How long standing out under a blessing's rain takes to be blessed. */
    private static final int BLESS_AFTER = 200;
    /** Days without omens after a village is first seen. */
    private static final int FIRST_DAYS = 3;

    /** One day's omen in a village: its kind, and when it falls (time of day). */
    record Due(long day, Kind kind, int start, int length) {
    }

    /** An omen falling now: until when (game time), who's been told, who's been out under it how long. */
    private static final class Active {
        Kind kind;
        long until;
        /** How long it falls in all (ticks). */
        int length;
        final Set<UUID> blessed = new HashSet<>();
        /** Who's been sent the rain, and when (sent again now and then, in case they joined since). */
        final Map<UUID, Long> told = new HashMap<>();
        final Map<UUID, Integer> under = new HashMap<>();
    }

    private static final Map<String, Active> ACTIVE = new HashMap<>();
    /** Omens already fallen (or missed) today: vk|day. */
    private static final Set<String> DONE = new HashSet<>();

    static void clear() {
        ACTIVE.clear();
        DONE.clear();
    }

    // ---------------------------------------------------------------- the schedule

    private static Kind pick(Random r) {
        int total = 0;
        for (Kind k : KINDS) {
            total += k.weight();
        }
        int n = r.nextInt(total);
        for (Kind k : KINDS) {
            n -= k.weight();
            if (n < 0) {
                return k;
            }
        }
        return KINDS.get(0);
    }

    private static long seed(ServerLevel level, String vk) {
        return level.getSeed() * 0x9E3779B97F4A7C15L ^ (long) vk.hashCode() * 0x0DD0E5L;
    }

    /** This village's omen on this day, or null: one every two to four days, and on some holidays. */
    static Due on(ServerLevel level, String vk, long day) {
        long s = seed(level, vk);
        // the regular ones: a chain of gaps from day zero, settled by the seed (the same every time it's asked)
        long block = day / 64;
        Random r = new Random(s ^ block * 0x51A3L);
        long d = block * 64 + r.nextInt(3); // each 64-day stretch starts afresh, so no long walk from day zero
        while (d < day) {
            d += 2 + r.nextInt(3);
        }
        if (d == day) {
            Random k = new Random(s ^ day * 0x2545F491L);
            return new Due(day, pick(k), 1000 + k.nextInt(16000), 3600 + k.nextInt(2400));
        }
        // a holiday sometimes gets one of its own
        if (Calendar.kind(day) != null) {
            Random h = new Random(s ^ day * 0x7F4A7C15L ^ 0x401DL);
            if (h.nextDouble() < 0.35) {
                return new Due(day, pick(h), 9000 + h.nextInt(6000), 3600 + h.nextInt(2400));
            }
        }
        return null;
    }

    /** Whether omens may come to this village on this day (not in its first days, nor a founded one without its wall). */
    static boolean ready(ServerLevel level, BlockPos main, long day) {
        Long seen = LifeState.data.omenSeen.get(Builds.vkey(level, main));
        if (seen == null || day < seen + FIRST_DAYS) {
            return false;
        }
        Settlements.Settlement st = Settlements.ofBell(level, main);
        if (st != null && !Settlements.worldOnly(st)) {
            // founded: not until its palisade stands (and a week at least), so a new village isn't hit with no wall
            return day >= st.day + 7 && (st.wallDone || !LifeSettings.get().palisades);
        }
        return true;
    }

    /** The next few omens due here (for the Creative Ledger). */
    static List<Due> upcoming(ServerLevel level, BlockPos main, int n) {
        List<Due> out = new ArrayList<>();
        String vk = Builds.vkey(level, main);
        long today = Calendar.day(level);
        int raidAt = LifeState.data.omenDark.containsKey(vk) ? 0 : raidIn(level, main);
        for (long d = today; d < today + 40 && out.size() < n; d++) {
            Due due = on(level, vk, d);
            if (due != null && ready(level, main, d) && (d > today || !DONE.contains(vk + "|" + d)
                    && level.getDayTime() % 24000L < due.start() + due.length())) {
                out.add(out.size() == raidAt ? new Due(due.day(), OMEN, due.start(), due.length()) : due);
            }
        }
        return out;
    }

    /** How many other omens fall here before the next raid (-1: never). */
    private static int raidIn(ServerLevel level, BlockPos main) {
        LifeSettings cfg = LifeSettings.get();
        boolean closed = Tolls.rule(level, main) == Tolls.CLOSED;
        if ((closed ? cfg.closedRaidMaxGap : cfg.omenRaidMaxGap) <= 0) {
            return -1;
        }
        return LifeState.data.raidIn.computeIfAbsent(Builds.vkey(level, main), k -> gap(level, main));
    }

    private static int gap(ServerLevel level, BlockPos main) {
        LifeSettings cfg = LifeSettings.get();
        boolean closed = Tolls.rule(level, main) == Tolls.CLOSED;
        int lo = Math.max(0, closed ? cfg.closedRaidMinGap : cfg.omenRaidMinGap);
        int hi = Math.max(lo, closed ? cfg.closedRaidMaxGap : cfg.omenRaidMaxGap);
        return lo + ThreadLocalRandom.current().nextInt(hi - lo + 1);
    }

    // ---------------------------------------------------------------- falling

    /** Every few ticks: omens start in villages players are near, fall around them, and bless those out under them. */
    static void tick(MinecraftServer srv) {
        int t = srv.getTickCount();
        if (t % 100 == 41) {
            schedule(srv);
        }
        if (t % 5 == 0 && !ACTIVE.isEmpty()) {
            fall(srv);
        }
    }

    private static void schedule(MinecraftServer srv) {
        Set<String> seen = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 160);
            if (bell == null) {
                continue;
            }
            BlockPos main = Crimes.main(level, bell);
            String vk = Builds.vkey(level, main);
            if (!seen.add(vk)) {
                continue;
            }
            long day = Calendar.day(level);
            if (LifeState.data.omenSeen.putIfAbsent(vk, day) == null) {
                LifeState.save();
            }
            int tod = (int) (level.getDayTime() % 24000L);
            raidDay(level, main, vk, p, day, tod);
            if (ACTIVE.containsKey(vk) || DONE.contains(vk + "|" + day) || !ready(level, main, day)) {
                continue;
            }
            Due due = on(level, vk, day);
            if (due == null || tod < due.start()) {
                continue;
            }
            DONE.add(vk + "|" + day);
            int left = due.start() + due.length() - tod;
            if (left <= 600) {
                continue; // arrived too late: it's passed
            }
            Kind kind = due.kind();
            Integer dark = LifeState.data.omenDark.remove(vk);
            int strength = 0, in = raidIn(level, main);
            if (dark != null) {
                kind = OMEN; // a Bad Omen brought into the village: its next omen is a raid, as strong as the bottle
                strength = dark;
            } else if (in == 0 && raidsAllowed(level, main)) {
                kind = OMEN;
                strength = Math.max(0, Math.min(2, LifeState.data.stages.getOrDefault(vk, 0))) + 1;
            } else if (in > 0) {
                LifeState.data.raidIn.put(vk, in - 1); // (at 0 with no raid allowed now: the next omen tries again)
            }
            if (kind == OMEN) {
                LifeState.data.raidIn.put(vk, gap(level, main));
            }
            LifeState.save();
            if (kind == OMEN) {
                // the raiders come as the haze fades (game time: mods like Better Days slow the clock), any time
                // that day a player's in the village
                LifeState.data.raidDue.put(vk, new long[] {day, strength, level.getGameTime() + left, 2});
                LifeState.save();
                VillagesRebuilt.LOG.info("[villages_rebuilt] Raid (level {}) due at {} as the haze fades", strength, vk);
            }
            begin(vk, kind, left); // arriving part-way through: what's left of it
        }
        DONE.removeIf(k -> {
            int i = k.lastIndexOf('|');
            long d = Long.parseLong(k.substring(i + 1));
            return srv.overworld() != null && d < Calendar.day(srv.overworld()) - 1;
        });
    }

    /** Raids may come: not on peaceful or with raids off, not in a village of fewer than six, not after a horde night. */
    private static boolean raidsAllowed(ServerLevel level, BlockPos main) {
        if (level.getDifficulty() == net.minecraft.world.Difficulty.PEACEFUL
                || level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DISABLE_RAIDS)
                || !level.dimensionType().hasRaids() || Hordes.rungSince(level, main, 3)) {
            return false;
        }
        int r = radius(level, main);
        return level.getEntitiesOfClass(net.minecraft.world.entity.npc.Villager.class,
                new net.minecraft.world.phys.AABB(main).inflate(r, 32, r), Membership.mine(level, main,
                        net.minecraft.world.entity.npc.Villager::isAlive)).size() >= 6;
    }

    /** Set while this mod starts a raid itself (its Raid Omen isn't one to stop). */
    private static boolean starting;

    /** The day after the omen haze: the raiders come, once a player's in the village after the hour set. */
    private static void raidDay(ServerLevel level, BlockPos main, String vk, ServerPlayer p, long day, int tod) {
        long[] due = LifeState.data.raidDue.get(vk);
        if (due == null) {
            return;
        }
        // brought from the testing page: timed by game ticks (mods like Better Days slow the clock), creative players count
        boolean test = due.length > 3 && due[3] == 1;
        if (test || due.length > 3 && due[3] == 2 && day <= due[0]) {
            if (level.getGameTime() >= due[2] && !p.isSpectator() && (test || !p.isCreative())
                    && Tolls.inside(level, main, p.getX(), p.getZ(), 8)
                    && level.getRaidAt(main) == null) {
                LifeState.data.raidDue.remove(vk);
                LifeState.save();
                startRaid(level, main, p, (int) due[1]);
            }
            return;
        }
        if (day > due[0]) {
            LifeState.data.raidDue.remove(vk); // nobody was here for it: it passed
            LifeState.save();
            return;
        }
        if (day < due[0] || tod < due[2] || p.isSpectator() || p.isCreative()
                || !Tolls.inside(level, main, p.getX(), p.getZ(), 8) || level.getRaidAt(main) != null) {
            return;
        }
        LifeState.data.raidDue.remove(vk);
        LifeState.save();
        startRaid(level, main, p, (int) due[1]);
    }

    /** Starts a vanilla raid on the village, of this strength (1-5), as though the player had brought a Raid Omen. */
    static void startRaid(ServerLevel level, BlockPos main, ServerPlayer p, int strength) {
        starting = true;
        try {
            p.addEffect(new MobEffectInstance(net.minecraft.world.effect.MobEffects.RAID_OMEN, 40,
                    Math.max(0, Math.min(4, strength - 1)), false, false, false));
            boolean fresh = level.getRaidAt(main) == null;
            var raid = level.getRaids().createOrExtendRaid(p, main);
            if (raid != null && fresh) {
                waves(level, main, raid, strength);
            }
            VillagesRebuilt.LOG.info("[villages_rebuilt] Omen raid on {} (level {}): {}", Builds.vkey(level, main), strength,
                    raid == null ? "refused" : "begun");
        } finally {
            p.removeEffect(net.minecraft.world.effect.MobEffects.RAID_OMEN);
            p.clearRaidOmenPosition();
            starting = false;
        }
    }

    /**
     * How many waves: a village's first raid has one, its second two, and so on up to what the difficulty gives (Easy
     * 3, Normal 5, Hard 7); after that, somewhere between the middle and the most. (Vanilla adds a bonus wave to raids
     * stronger than level I: it's counted, and a raid meant to be one wave is made level I.)
     */
    private static void waves(ServerLevel level, BlockPos main, net.minecraft.world.entity.raid.Raid raid, int strength) {
        String vk = Builds.vkey(level, main);
        int had = LifeState.data.raidsHad.merge(vk, 1, Integer::sum);
        LifeState.save();
        int cap = raid.getNumGroups(level.getDifficulty());
        int want = had <= cap ? had : cap / 2 + 1 + ThreadLocalRandom.current().nextInt(cap - cap / 2);
        want = Math.max(1, Math.min(cap, want));
        try {
            if (want == 1 && strength > 1) {
                var omen = net.minecraft.world.entity.raid.Raid.class.getDeclaredField("raidOmenLevel");
                omen.setAccessible(true);
                omen.setInt(raid, 1);
                strength = 1;
            }
            var groups = net.minecraft.world.entity.raid.Raid.class.getDeclaredField("numGroups");
            groups.setAccessible(true);
            groups.setInt(raid, Math.max(1, want - (strength > 1 ? 1 : 0)));
        } catch (ReflectiveOperationException | RuntimeException e) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] can't set the raid's waves: {}", e.toString());
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] Raid {} on {}: {} wave(s)", had, vk, want);
    }

    /**
     * A Bad Omen brought into one of the villages doesn't start a raid there: it darkens the village's next omen, which
     * becomes a raid as strong as the bottle. (A raid already under way grows, as in vanilla.)
     */
    static void onApplicable(net.neoforged.neoforge.event.entity.living.MobEffectEvent.Applicable e) {
        if (starting || !e.getEffectInstance().is(net.minecraft.world.effect.MobEffects.RAID_OMEN)
                || !(e.getEntity() instanceof ServerPlayer p)) {
            return;
        }
        ServerLevel level = p.serverLevel();
        BlockPos bell = Crimes.bell(level, p.blockPosition(), 160);
        if (bell == null || level.getRaidAt(p.blockPosition()) != null) {
            return;
        }
        BlockPos main = Crimes.main(level, bell);
        String vk = Builds.vkey(level, main);
        int strength = Math.min(5, e.getEffectInstance().getAmplifier() + 1);
        LifeState.data.omenDark.merge(vk, strength, Math::max);
        LifeState.save();
        e.setResult(net.neoforged.neoforge.event.entity.living.MobEffectEvent.Applicable.Result.DO_NOT_APPLY);
        p.displayClientMessage(Msg.of("The omen settles over " + Standing.placeName(level, main) + "."), true);
        VillagesRebuilt.LOG.info("[villages_rebuilt] Bad Omen {} darkens the next omen of {}", strength, vk);
    }

    private static void begin(String vk, Kind kind, int ticks) {
        Active a = new Active();
        a.kind = kind;
        a.until = -ticks; // set against the level's clock on the first fall
        a.length = ticks;
        ACTIVE.put(vk, a);
        VillagesRebuilt.LOG.info("[villages_rebuilt] Omen over {}: {} for {} s", vk, kind.name(), ticks / 20);
    }

    /** Creative testing: this kind of omen falls here now, for three minutes. */
    static void force(ServerLevel level, BlockPos main, String id) {
        for (Kind k : KINDS) {
            if (k.id().equals(id)) {
                begin(Builds.vkey(level, main), k, 3600);
                if (k == OMEN) { // and the raid a minute after the haze has gone
                    long at = level.getGameTime() + 3600; // as the haze fades (game time: see raidDay)
                    LifeState.data.raidDue.put(Builds.vkey(level, main), new long[] {Calendar.day(level),
                            Math.max(0, Math.min(2, LifeState.data.stages.getOrDefault(Builds.vkey(level, main), 0))) + 1, at, 1});
                    LifeState.save();
                }
            }
        }
    }

    private static void fall(MinecraftServer srv) {
        var it = ACTIVE.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            String vk = en.getKey();
            Active a = en.getValue();
            ServerLevel level = null;
            for (ServerLevel l : srv.getAllLevels()) {
                if (vk.startsWith(l.dimension().location() + "|")) {
                    level = l;
                }
            }
            BlockPos main = level == null ? null : Works.bellOf(level, vk);
            if (main == null) {
                it.remove();
                continue;
            }
            long now = level.getGameTime();
            if (a.until < 0) {
                a.until = now - a.until;
            }
            int r = radius(level, main);
            if (now >= a.until) {
                for (UUID id : a.told.keySet()) {
                    if (srv.getPlayerList().getPlayer(id) instanceof ServerPlayer p) {
                        io.github.highverve.villagesrebuilt.ui.Net.omenRain(p, "", main.getX(), main.getZ(), r, 0, 0);
                    }
                }
                it.remove();
                continue;
            }
            for (ServerPlayer p : level.players()) {
                if (p.isSpectator() || p.distanceToSqr(main.getX(), p.getY(), main.getZ()) > (r + 96.0) * (r + 96.0)) {
                    continue;
                }
                Long sent = a.told.get(p.getUUID());
                if (sent == null || now - sent > 400) {
                    a.told.put(p.getUUID(), now); // the rain itself is drawn by their game, round their camera
                    io.github.highverve.villagesrebuilt.ui.Net.omenRain(p, a.kind.id(), main.getX(), main.getZ(), r,
                            (int) (a.until - now), a.length);
                }
                if (a.kind.blessing() != null && !a.blessed.contains(p.getUUID())
                        && Tolls.inside(level, main, p.getX(), p.getZ(), 0) && level.canSeeSky(p.blockPosition().above())) {
                    int under = a.under.merge(p.getUUID(), 5, Integer::sum);
                    if (under >= BLESS_AFTER) {
                        a.blessed.add(p.getUUID());
                        int dawn = (int) (24000L - level.getDayTime() % 24000L);
                        p.addEffect(new MobEffectInstance(a.kind.blessing(), dawn, 0, false, false, true));
                    }
                }
            }
        }
    }

    /** How far the village reaches for its rain: its palisade, else its bounds. */
    private static int radius(ServerLevel level, BlockPos main) {
        Settlements.Settlement st = Settlements.wall(level, main);
        if (st != null && st.wallR > 0) {
            return st.wallR + 4;
        }
        int reach = Palisades.reach(level, main);
        return reach > 0 ? reach : st != null ? st.radius : LifeSettings.get().villageRadius;
    }

    // ---------------------------------------------------------------- what the villagers make of it

    /** The omen falling over this villager's village right now, or null. */
    static Kind falling(net.minecraft.world.entity.Mob mob) {
        if (!(mob.level() instanceof ServerLevel level) || ACTIVE.isEmpty()) {
            return null;
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 96);
        Active a = bell == null ? null : ACTIVE.get(Builds.vkey(level, Crimes.main(level, bell)));
        return a == null || a.until > 0 && level.getGameTime() >= a.until ? null : a.kind;
    }

    /** A villager's remark on the odd weather, for a greeting (null when there's none). */
    static String remark(net.minecraft.world.entity.Mob mob) {
        Kind k = falling(mob);
        if (k == null) {
            return raidToday(mob) ? pick("~The haze has lifted... they'll come now. Keep your sword close.",
                    "~Everyone's on edge. That purple haze never means anything good.",
                    "~If raiders come, they'll come today. I can feel it.") : null;
        }
        String[] lines = switch (k.id()) {
            case "silver" -> new String[] {"~Do you see them? Silver sparks, falling out of a clear sky.",
                    "~Silver sparks, drifting down from nowhere. I can't stop watching them."};
            case "petals" -> new String[] {"~Petals, and not a tree in bloom for miles. Where are they coming from?",
                    "~Pale petals everywhere. It feels like a good sign, doesn't it?"};
            case "glints" -> new String[] {"~Have you seen the glints? Like gold dust, falling.",
                    "~Gold in the air! Golden glints, drifting down. Strange days."};
            case "ash" -> new String[] {"~Ash, and nothing's burning. I don't like it.", "~Grey ash on everything. Where's the fire?"};
            case "white_ash" -> new String[] {"~White ash, falling soft as snow. Odd, isn't it?",
                    "~White ash again... I keep checking the chimneys."};
            case "glyphs" -> new String[] {"~Those marks rising from the ground... like a book come alive.",
                    "~Glyphs, floating up out of the earth. I won't step on them."};
            case "tears" -> new String[] {"~Violet drops out of nowhere. Like the sky is weeping.",
                    "~Did you feel that? Violet drops, and not a cloud."};
            case "omen" -> new String[] {"~That purple haze... the old folk say raiders follow it.",
                    "~I don't like this haze. My grandmother said raiders come when it lifts.",
                    "~A purple haze. Bar the doors, I say."};
            default -> new String[0];
        };
        return lines.length == 0 ? null : lines[ThreadLocalRandom.current().nextInt(lines.length)];
    }

    private static String pick(String... lines) {
        return lines[ThreadLocalRandom.current().nextInt(lines.length)];
    }

    /** Raiders are expected in this villager's village today (the haze fell yesterday). */
    private static boolean raidToday(net.minecraft.world.entity.Mob mob) {
        if (!(mob.level() instanceof ServerLevel level)) {
            return false;
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 96);
        long[] due = bell == null ? null : LifeState.data.raidDue.get(Builds.vkey(level, Crimes.main(level, bell)));
        return due != null && due[0] == Calendar.day(level);
    }

    /** For the AI: the odd weather over the village right now. */
    static String status(net.minecraft.world.entity.Mob mob, Player p) {
        Kind k = falling(mob);
        if (k == OMEN) {
            return "A purple haze hangs over the village right now, thickening: an ill omen. The old folk say raiders "
                    + "come as it lifts. You're uneasy and may remark on it.";
        }
        if (k == null) {
            return raidToday(mob) ? "Earlier a purple haze hung over the village, and the old folk say raiders come as "
                    + "it lifts. Everyone is on edge." : "";
        }
        return k.name() + " " + (k.id().equals("glyphs") ? "are rising from the ground all over the village"
                : "are falling over the village from a clear sky") + " right now, and nobody knows why. You may remark on it.";
    }

    // ---------------------------------------------------------------- the Hero of the Village

    /** Raids already rewarded: village|player|day. */
    private static final Set<String> HEROED = new HashSet<>();

    /**
     * Hero of the Village given at a raid's end: the village's standing (+5), a lasting title on its Ledger, its
     * services free while the effect lasts, and a victory feast at the bell the next day.
     */
    static void onAdded(net.neoforged.neoforge.event.entity.living.MobEffectEvent.Added e) {
        if (!e.getEffectInstance().is(net.minecraft.world.effect.MobEffects.HERO_OF_THE_VILLAGE)
                || !(e.getEntity() instanceof ServerPlayer p)) {
            return;
        }
        ServerLevel level = p.serverLevel();
        var raid = level.getRaidAt(p.blockPosition());
        BlockPos bell = Crimes.bell(level, raid != null ? raid.getCenter() : p.blockPosition(), raid != null ? 96 : 160);
        if (bell == null) {
            return;
        }
        BlockPos main = Crimes.main(level, bell);
        String vk = Builds.vkey(level, main);
        long day = Calendar.day(level);
        if (!HEROED.add(vk + "|" + p.getUUID() + "|" + day)) {
            return;
        }
        String id = p.getUUID().toString();
        Standing.add(level, main, p.getUUID(), 5);
        LifeState.data.heroes.computeIfAbsent(vk, k -> new HashMap<>()).merge(id, 1, Integer::sum);
        LifeState.data.heroLast.put(id, vk);
        long[] br = LifeState.data.breaches.get(vk);
        if (br != null) {
            br[1] = 1; // a closed village's breach becomes a gateway for its hero
        }
        LifeState.save();
        Events.victory(level, main, p.getName().getString());
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} is Hero of {}", p.getName().getString(), vk);
    }

    /** How many raids this player has seen off at this village. */
    static int heroCount(ServerLevel level, BlockPos bell, Player p) {
        var m = LifeState.data.heroes.get(Builds.vkey(level, Crimes.main(level, bell)));
        return m == null ? 0 : m.getOrDefault(p.getUUID().toString(), 0);
    }

    /** The village this villager belongs to was last saved by this player, and their Hero of the Village lasts. */
    static boolean heroHere(net.minecraft.world.entity.Mob mob, Player p) {
        if (p == null || !p.hasEffect(net.minecraft.world.effect.MobEffects.HERO_OF_THE_VILLAGE)
                || !(mob.level() instanceof ServerLevel level)) {
            return false;
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 96);
        return bell != null && Builds.vkey(level, Crimes.main(level, bell)).equals(LifeState.data.heroLast.get(p.getUUID().toString()));
    }

    // ---------------------------------------------------------------- the blessings at work

    static boolean has(Player p, Holder<MobEffect> e) {
        return p != null && p.hasEffect(e);
    }

    /**
     * Hero of the Village brings prices down with every villager in vanilla: here, only in the village the player saved.
     * Elsewhere the discount's taken back off.
     */
    static void heroPrices(Player p, net.minecraft.world.entity.npc.Villager v) {
        var hero = p.getEffect(net.minecraft.world.effect.MobEffects.HERO_OF_THE_VILLAGE);
        if (hero == null || heroHere(v, p)) {
            return;
        }
        double d = 0.3 + 0.0625 * hero.getAmplifier();
        for (MerchantOffer o : v.getOffers()) {
            o.addToSpecialPriceDiff(Math.max((int) Math.floor(d * o.getBaseCostA().getCount()), 1));
        }
    }

    /** Good Fortune: a trader's prices come down a sixth (a little at least). */
    static void fortune(Player p, net.minecraft.world.entity.npc.Villager v) {
        if (!has(p, ModEffects.GOOD_FORTUNE)) {
            return;
        }
        for (MerchantOffer o : v.getOffers()) {
            o.addToSpecialPriceDiff(-Math.max(1, o.getBaseCostA().getCount() / 6));
        }
    }
}
