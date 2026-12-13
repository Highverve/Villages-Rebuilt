package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/**
 * Crime and punishment, per village (a village = its bell). Crimes add to a fine the guards collect; an unpaid fine
 * or a village that can't stand you gets you banished for a while (guards shove you out, no damage). Guards and
 * golems only attack on sight when you're an active threat: you just hurt someone here, or killed someone recently
 * and they still hate you. Low reputation alone never makes them attack.
 */
final class Crimes {
    private Crimes() {
    }

    // ---------------------------------------------------------------- records

    static BlockPos bell(ServerLevel level, BlockPos near, int radius) {
        Optional<BlockPos> b = level.getPoiManager().findClosest(h -> h.is(PoiTypes.MEETING), p -> inhabited(level, p),
                near, radius, PoiManager.Occupancy.ANY);
        return b.map(at -> main(level, at)).orElse(null);
    }

    /** Whether a bell is a village's, and for how long that answer holds (game time). */
    private static final java.util.Map<String, long[]> INHABITED = new java.util.HashMap<>();

    /**
     * Whether a bell belongs to a village: one founded by a player, one with villagers or guards about, or one the
     * world built as a village (even if its people are gone) that illagers haven't made their camp. A bell in a
     * pillager camp or a ruin on its own isn't anyone's village: no calendar, no jail, no records.
     */
    static boolean inhabited(ServerLevel level, BlockPos bell) {
        String k = level.dimension().location() + "|" + bell.asLong();
        long now = level.getGameTime();
        long[] c = INHABITED.get(k);
        if (c != null && c[1] > now) {
            return c[0] == 1;
        }
        boolean yes;
        if (Settlements.near(level, bell.getX() + 0.5, bell.getZ() + 0.5, 0) != null) {
            yes = true;
        } else if (!level.hasChunkAt(bell)) {
            yes = c != null ? c[0] == 1 : village(level, bell) != null; // can't look: go by what was seen
        } else {
            net.minecraft.world.phys.AABB area = new net.minecraft.world.phys.AABB(bell).inflate(48, 24, 48);
            yes = !level.getEntitiesOfClass(Mob.class, area,
                    m -> m.isAlive() && (m instanceof Villager || GuardCompat.isGuard(m))).isEmpty()
                    || village(level, bell) != null && level.getEntitiesOfClass(
                            net.minecraft.world.entity.raid.Raider.class, area,
                            r -> r.isAlive() && !r.hasActiveRaid()).isEmpty();
        }
        if (INHABITED.size() > 2000) {
            INHABITED.clear();
        }
        INHABITED.put(k, new long[] {yes ? 1 : 0, now + 200});
        return yes;
    }

    private static final java.util.Map<String, BlockPos> MAIN = new java.util.HashMap<>();

    static void clearBells() {
        MAIN.clear();
    }

    /**
     * A village with more than one bell (a tavern's, a chapel's) is still one village: everything about it (its elder,
     * its records, its gatherings) goes by its main bell, the one in the town center (or nearest it).
     */
    static BlockPos main(ServerLevel level, BlockPos bell) {
        Settlements.Settlement s = Settlements.near(level, bell.getX() + 0.5, bell.getZ() + 0.5, 0);
        if (s != null) {
            return new BlockPos(s.x, s.y, s.z); // a founded village: everything goes by where it was founded
        }
        String k = level.dimension().location() + "|" + bell.asLong();
        BlockPos cached = MAIN.get(k);
        if (cached != null) {
            return cached;
        }
        BlockPos out = bell;
        net.minecraft.world.level.levelgen.structure.StructureStart start = village(level, bell);
        if (start == null) {
            // a bell just outside the village (a tavern on the edge): go by the village nearby
            Optional<BlockPos> other = level.getPoiManager().findClosest(h -> h.is(PoiTypes.MEETING),
                    p -> !p.equals(bell) && village(level, p) != null, bell, 96, PoiManager.Occupancy.ANY);
            if (other.isPresent()) {
                start = village(level, other.get());
            }
        }
        if (start != null) {
            var box = start.getBoundingBox();
            var center = start.getPieces().isEmpty() ? null : start.getPieces().get(0).getBoundingBox();
            BlockPos mid = box.getCenter();
            int r = Math.max(box.getXSpan(), box.getZSpan()) / 2 + 16;
            BlockPos best = null;
            for (BlockPos p : level.getPoiManager().getInRange(h -> h.is(PoiTypes.MEETING), mid, r,
                    PoiManager.Occupancy.ANY).map(net.minecraft.world.entity.ai.village.poi.PoiRecord::getPos).toList()) {
                boolean inCenter = center != null && center.inflatedBy(2).isInside(p);
                boolean bestInCenter = best != null && center != null && center.inflatedBy(2).isInside(best);
                if (best == null || inCenter && !bestInCenter
                        || inCenter == bestInCenter && p.distSqr(mid) < best.distSqr(mid)) {
                    best = p;
                }
            }
            if (best != null && (best.equals(bell) || best.distSqr(bell) < 160 * 160)) {
                out = best;
            }
        }
        if (MAIN.size() > 500) {
            MAIN.clear();
        }
        MAIN.put(k, out);
        return out;
    }

    static net.minecraft.world.level.levelgen.structure.StructureStart village(ServerLevel level, BlockPos pos) {
        var reg = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
        for (var s : level.structureManager().getAllStructuresAt(pos).keySet()) {
            if (reg.wrapAsHolder(s).is(net.minecraft.tags.StructureTags.VILLAGE)) {
                var start = level.structureManager().getStructureAt(pos, s);
                if (start.isValid()) {
                    return start;
                }
            }
        }
        return null;
    }

    private static String key(ServerLevel level, BlockPos bell, UUID p) {
        return level.dimension().location() + "|" + bell.getX() + "|" + bell.getY() + "|" + bell.getZ() + "|" + p;
    }

    /**
     * Where a village's records for this player live. Normally its bell; if the bell was torn down (or moved), the
     * nearest existing record still counts, so breaking the bell doesn't wipe the slate. With {@code create}, a
     * village with no bell at all is anchored where the crime happened.
     */
    /**
     * How far from the bell a banished player is kept: Banished To, or 16 blocks past the village's palisade if that
     * reaches farther (guards shouldn't stop pushing at a wall the player's still inside).
     */
    static int banishReach(ServerLevel level, BlockPos bell) {
        int wall = Palisades.reach(level, bell);
        return Math.max(LifeSettings.get().banishRadius, wall > 0 ? wall + 16 : 0);
    }

    /** How far to look for the village a banished player is near: as far as any palisade might push them. */
    private static int banishSearch() {
        return LifeSettings.get().banishRadius + 128;
    }

    static BlockPos anchor(ServerLevel level, BlockPos where, int radius, UUID p, boolean create) {
        BlockPos bell = bell(level, where, radius);
        String dim = level.dimension().location() + "|";
        String tail = "|" + p;
        BlockPos center = bell != null ? bell : where;
        String bestKey = null;
        BlockPos best = null;
        for (String k : LifeState.data.crimes.keySet()) {
            if (!k.startsWith(dim) || !k.endsWith(tail)) {
                continue;
            }
            String[] f = k.substring(dim.length(), k.length() - tail.length()).split("\\|");
            if (f.length != 3) {
                continue;
            }
            BlockPos at = new BlockPos(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]));
            if (at.distSqr(center) <= 64L * 64L && (best == null || at.distSqr(center) < best.distSqr(center))) {
                best = at;
                bestKey = k;
            }
        }
        if (bell != null) {
            if (best != null && !best.equals(bell) && !LifeState.data.crimes.containsKey(key(level, bell, p))) {
                LifeState.data.crimes.put(key(level, bell, p), LifeState.data.crimes.remove(bestKey)); // new bell
                LifeState.save();
            }
            return bell;
        }
        if (best != null) {
            return best;
        }
        return create ? where : null;
    }

    /** Tearing down a village's bell is a crime too (and doesn't erase anything). */
    static void onBreak(net.neoforged.neoforge.event.level.BlockEvent.BreakEvent e) {
        if (e.getLevel().isClientSide() || !(e.getLevel() instanceof ServerLevel level)
                || !(e.getState().getBlock() instanceof net.minecraft.world.level.block.BellBlock)
                || e.getPlayer() == null || exempt(e.getPlayer())
                || level.getEntitiesOfClass(Villager.class, new net.minecraft.world.phys.AABB(e.getPos()).inflate(32))
                .isEmpty()) {
            return;
        }
        add(level, e.getPos(), e.getPlayer(), 10, "tearing down the village bell", false, false);
    }

    static final String LAWFUL_TEST = "villages_rebuilt:lawful_test";

    /** Above the law: spectators, and creative players (unless testing as if in survival). */
    static boolean exempt(Player p) {
        return p.isSpectator() || p.isCreative() && !p.getPersistentData().getBoolean(LAWFUL_TEST);
    }

    static LifeState.Crime rec(ServerLevel level, BlockPos bell, UUID p, boolean create) {
        if (bell == null) {
            return null;
        }
        String k = key(level, bell, p);
        LifeState.Crime c = LifeState.data.crimes.get(k);
        if (c == null && create) {
            c = new LifeState.Crime();
            LifeState.data.crimes.put(k, c);
        }
        if (c != null) {
            fade(c, level.getGameTime());
        }
        return c;
    }

    /** A crime near {@code where}. Adds to the village's fine; violence/kills also make you an active threat. */
    static void add(ServerLevel level, BlockPos where, Player p, int fine, String reason, boolean violence, boolean kill) {
        if (!LifeSettings.get().fines || exempt(p)) {
            return;
        }
        BlockPos bell = anchor(level, where, 96, p.getUUID(), true);
        LifeState.Crime c = rec(level, bell, p.getUUID(), true);
        if (c == null) {
            return;
        }
        if (bell != null && !reason.equals("an unpaid repair bill")) {
            fine = Laws.fine(level, bell, fine); // as the village's law weighs it
        }
        long now = level.getGameTime();
        // one fight, one fine: repeated swings at the same victim within 10 s don't pile up
        boolean same = reason.equals(c.lastReason) && now - c.lastAdd < 200;
        c.lastReason = reason;
        c.lastAdd = now;
        boolean fresh = c.fine <= 0;
        if (fresh) {
            c.fineSince = now;
        }
        if (!same) {
            c.fine += Math.max(0, fine);
            c.fines++;
            c.lastOffense = now;
            if ((kill || violence) && bell != null) {
                // what vanilla gossip used to carry into the folk's average: a killing, a blow
                Standing.add(level, bell, p.getUUID(), kill ? -25 : -3);
            }
        }
        c.reasons.remove(reason);
        c.reasons.add(reason);
        while (c.reasons.size() > 4) {
            c.reasons.remove(0);
        }
        if (violence) {
            // one stray hit costs a fine and some regard; a second within a minute (or a killing) is an attack
            c.hitStreak = now - c.lastHit < 1200 ? c.hitStreak + 1 : 1;
            c.lastHit = now;
            if (c.hitStreak >= 2 || kill || threatened(p, now)) { // no grace after a threat
                c.lastViolence = now;
            }
        }
        if (kill) {
            c.lastKill = now;
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {}: {} (fine now {})", p.getName().getString(), reason, c.fine);
        LifeState.save();
        if (fresh && c.fine > 0 && p instanceof ServerPlayer sp) {
            Fines.hint(level, where, sp); // a new fine: how to settle it
        }
    }

    // ---------------------------------------------------------------- threats

    /** When each player last threatened a villager or guard (game time). */
    private static final java.util.Map<UUID, Long> THREATENED = new java.util.concurrent.ConcurrentHashMap<>();

    /** Threatened someone in the last five minutes: a blow now is an attack, with no grace. */
    static boolean threatened(Player p, long now) {
        Long t = THREATENED.get(p.getUUID());
        return t != null && now - t >= 0 && now - t < 6000;
    }

    /**
     * "I'm going to kill you", said to a villager or guard where the law forbids it: a warning, or a fine with a sword
     * in hand. Either way, for the next five minutes a blow counts as an attack straight away.
     */
    static void threaten(ServerLevel level, Mob mob, Player p) {
        if (!(mob instanceof AbstractVillager || GuardCompat.isGuard(mob)) || !(p instanceof ServerPlayer sp)) {
            return;
        }
        BlockPos bell = bell(level, mob.blockPosition(), 96);
        if (bell == null || Laws.of(level, bell).threats == 0 || !LifeSettings.get().fines || exempt(p)) {
            return;
        }
        long now = level.getGameTime();
        THREATENED.put(p.getUUID(), now);
        Regard.adjust(mob, p, -3);
        ItemStack held = p.getMainHandItem();
        boolean armed = held.is(net.minecraft.tags.ItemTags.SWORDS) || held.getItem() instanceof net.minecraft.world.item.SwordItem;
        String who = mob.getName().getString();
        int fine = Laws.fine(level, bell, LifeSettings.get().threatFine);
        if (armed) {
            add(level, mob.blockPosition(), p, LifeSettings.get().threatFine, "threatening " + who + " with a sword", false, false);
            Works.say(sp, "Threatening " + who + " with a sword drawn: a fine of " + fine + (fine == 1 ? " emerald." : " emeralds.")
                    + " Strike now and it's an attack.", net.minecraft.ChatFormatting.RED);
        } else {
            warn(level, mob.blockPosition(), p, "threatening " + who);
            Works.say(sp, "Threatening " + who + ": a warning on your record. Strike now and it's an attack.",
                    net.minecraft.ChatFormatting.YELLOW);
        }
        Mob guard = null;
        for (Mob g : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(24),
                m -> m != mob && m.isAlive() && !m.isSleeping() && GuardCompat.isGuard(m) && m.hasLineOfSight(p))) {
            if (guard == null || g.distanceToSqr(p) < guard.distanceToSqr(p)) {
                guard = g;
            }
        }
        if (guard != null) {
            VillagesRebuiltApi.fire(guard, p, armed ? "threat_fine" : "threat_warning", armed ? String.valueOf(fine) : who);
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} threatened {}{}", p.getName().getString(), who, armed ? " (armed)" : "");
    }

    /** A warning on the record (no fine). */
    static void warn(ServerLevel level, BlockPos where, Player p, String reason) {
        if (!LifeSettings.get().fines || exempt(p)) {
            return;
        }
        BlockPos bell = anchor(level, where, 96, p.getUUID(), true);
        LifeState.Crime c = rec(level, bell, p.getUUID(), true);
        if (c == null) {
            return;
        }
        c.warnings++;
        c.lastOffense = level.getGameTime();
        c.reasons.remove(reason);
        c.reasons.add(reason);
        while (c.reasons.size() > 4) {
            c.reasons.remove(0);
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {}: warned for {}", p.getName().getString(), reason);
        LifeState.save();
    }

    /** Settled records fade after recordFadeDays without new trouble. */
    private static void fade(LifeState.Crime c, long now) {
        if (c.fine <= 0 && !banished(c, now) && (c.fines > 0 || c.warnings > 0)
                && now - c.lastOffense > LifeSettings.get().recordFadeDays * 24000L) {
            c.fines = 0;
            c.warnings = 0;
            c.breakouts = 0;
            c.reasons.clear();
            LifeState.save();
        }
    }

    private static final java.util.Map<String, Object[]> RECORD_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    /** For Jade: {"Record: 2 fines, 1 warning (clears in 6 days)", tone 1/0/-1}. Cached a second per player. */
    /** Your record here, row by row: fines and warnings, what you owe, banishment, what it was for. */
    static List<io.github.highverve.villagesrebuilt.ui.Net.Row> recordRows(ServerLevel level, BlockPos where, Player p) {
        List<io.github.highverve.villagesrebuilt.ui.Net.Row> out = new ArrayList<>();
        long now = level.getGameTime();
        BlockPos bell = anchor(level, where, 96, p.getUUID(), false);
        LifeState.Crime c = rec(level, bell, p.getUUID(), false);
        LifeSettings cfg = LifeSettings.get();
        if (c == null || c.fines <= 0 && c.warnings <= 0 && c.fine <= 0 && !banished(c, now)) {
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row("Record: clean", "No fines or warnings on file",
                    List.of("minecraft:paper"), "", ""));
            return out;
        }
        out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row("Record: " + c.fines + (c.fines == 1 ? " fine, " : " fines, ") + c.warnings
                + (c.warnings == 1 ? " warning" : " warnings"), "It fades after " + cfg.recordFadeDays
                + " days without new trouble", List.of("minecraft:paper"), "", ""));
        if (c.fine > 0) {
            long due = c.fineSince < 0 ? -1 : (c.fineSince + cfg.fineDueDays * 24000L - now) / 24000L;
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row("Owes " + c.fine + (c.fine == 1 ? " emerald" : " emeralds"),
                    "Pay a guard: sneak + right-click them with emeralds" + (due >= 0 ? " · due in " + (due + 1)
                            + (due == 0 ? " day" : " days") : ""), List.of("minecraft:emerald"), "", ""));
        }
        if (banished(c, now)) {
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row("Banished", "Until day " + (c.banishedUntil / 24000L + 1),
                    List.of("minecraft:barrier"), "", ""));
        }
        if (c.reasons != null && !c.reasons.isEmpty()) {
            out.add(io.github.highverve.villagesrebuilt.ui.Net.divider("Recent offences"));
            for (int i = c.reasons.size() - 1; i >= 0; i--) {
                String r = c.reasons.get(i);
                out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row(Character.toUpperCase(r.charAt(0)) + r.substring(1), ""));
            }
        }
        return out;
    }

    static Object[] record(ServerLevel level, BlockPos where, Player p) {
        long now = level.getGameTime();
        String ck = p.getUUID() + "|" + where.getX() / 16 + "|" + where.getZ() / 16;
        Object[] hit = RECORD_CACHE.get(ck);
        if (hit != null && now - (long) hit[0] < 20) {
            return new Object[] {hit[1], hit[2]};
        }
        if (RECORD_CACHE.size() > 200) {
            RECORD_CACHE.clear();
        }
        BlockPos bell = anchor(level, where, 96, p.getUUID(), false);
        LifeState.Crime c = rec(level, bell, p.getUUID(), false);
        String s;
        int tone;
        if (c == null || c.fines <= 0 && c.warnings <= 0 && c.fine <= 0 && !banished(c, now)) {
            s = "Record: clean";
            tone = 1;
        } else {
            List<String> parts = new ArrayList<>();
            if (c.fines > 0) {
                parts.add(c.fines + (c.fines == 1 ? " fine" : " fines"));
            }
            if (c.warnings > 0) {
                parts.add(c.warnings + (c.warnings == 1 ? " warning" : " warnings"));
            }
            s = "Record: " + (parts.isEmpty() ? "on file" : String.join(", ", parts));
            if (c.fine > 0) {
                s += ", owes " + c.fine + (c.fine == 1 ? " emerald" : " emeralds");
            }
            if (banished(c, now)) {
                s += ", banished";
            } else if (c.fine <= 0) {
                long left = LifeSettings.get().recordFadeDays * 24000L - (now - c.lastOffense);
                if (left > 0) {
                    long d = (left + 23999) / 24000;
                    s += " (clears in " + d + (d == 1 ? " day)" : " days)");
                }
            }
            tone = c.fine > 0 || banished(c, now) ? -1 : 0;
        }
        RECORD_CACHE.put(ck, new Object[] {now, s, tone});
        return new Object[] {s, tone};
    }

    /** Percent added to trade prices while the record stands. */
    static int surcharge(ServerLevel level, BlockPos where, Player p) {
        LifeState.Crime c = rec(level, anchor(level, where, 96, p.getUUID(), false), p.getUUID(), false);
        if (c == null) {
            return 0;
        }
        int pct = Math.min(30, 10 * c.fines);
        return c.fine > 0 ? Math.max(pct, 10) : pct;
    }

    static boolean banished(LifeState.Crime c, long now) {
        return c != null && c.banishedUntil > now;
    }

    /** The player's standing in this village (its own number now; see Standing). */
    static int villageRegard(ServerLevel level, BlockPos bell, Player p) {
        return Standing.get(level, bell, p);
    }

    /** The folk's average regard for the player (what standing started from). */
    static int folkRegard(ServerLevel level, BlockPos bell, Player p) {
        List<net.minecraft.world.entity.Mob> vs = folk(level, bell);
        if (vs.isEmpty()) {
            return 0;
        }
        int sum = 0;
        for (net.minecraft.world.entity.Mob v : vs) {
            sum += Regard.get(v, p);
        }
        return sum / vs.size();
    }

    /**
     * The grown folk whose regard makes up the village's standing: its villagers near the bell, and those of them out
     * with a sword for the night (the night levy, who keep what they think of people).
     */
    static List<net.minecraft.world.entity.Mob> folk(ServerLevel level, BlockPos bell) {
        java.util.function.Predicate<Villager> mine = Membership.member(level, bell);
        return level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, new net.minecraft.world.phys.AABB(bell).inflate(48),
                m -> m.isAlive() && (m instanceof Villager v && !v.isBaby() && mine.test(v) || m.getPersistentData().contains(Militia.KEY)));
    }

    /** Hurt someone here just now, or killed someone recently and the village still hates you. */
    static boolean activeThreat(ServerLevel level, BlockPos where, Player p) {
        BlockPos bell = anchor(level, where, 96, p.getUUID(), false);
        LifeState.Crime c = rec(level, bell, p.getUUID(), false);
        if (c == null) {
            return false;
        }
        long now = level.getGameTime();
        LifeSettings s = LifeSettings.get();
        if (now - c.lastViolence < s.violenceMemoryMinutes * 1200L) {
            return true;
        }
        return now - c.lastKill < s.killMemoryDays * 24000L && villageRegard(level, bell, p) < -40;
    }

    /** Killed a villager, guard or golem here, still remembered: no yielding for them. */
    static boolean killer(ServerLevel level, BlockPos where, Player p) {
        LifeState.Crime c = rec(level, anchor(level, where, 96, p.getUUID(), false), p.getUUID(), false);
        return c != null && level.getGameTime() - c.lastKill < LifeSettings.get().killMemoryDays * 24000L;
    }

    /** Ever killed a villager, guard or golem here (on the record). */
    static boolean everKilled(ServerLevel level, BlockPos where, Player p) {
        LifeState.Crime c = rec(level, anchor(level, where, 96, p.getUUID(), false), p.getUUID(), false);
        return c != null && c.lastKill > -1_000_000_000L;
    }

    /** They yielded: the fight's over (the fines stand). */
    static void standDown(ServerLevel level, BlockPos where, Player p) {
        LifeState.Crime c = rec(level, anchor(level, where, 96, p.getUUID(), false), p.getUUID(), false);
        if (c != null) {
            c.lastViolence = -1_000_000_000L;
            c.hitStreak = 0;
            LifeState.save();
        }
    }

    /** What they owe in fines here. */
    static int owed(ServerLevel level, BlockPos where, Player p) {
        LifeState.Crime c = rec(level, anchor(level, where, 96, p.getUUID(), false), p.getUUID(), false);
        return c == null ? 0 : Math.max(0, c.fine);
    }

    // ---------------------------------------------------------------- who guards and golems may attack

    private static boolean polices(LivingEntity e) {
        return GuardCompat.isGuard(e) || e instanceof IronGolem;
    }

    private static boolean mayAttack(Mob mob, Player p) {
        if (exempt(p)) {
            return true; // vanilla rules
        }
        if (Yield.yielded(p, mob.level().getGameTime())) {
            return false; // they yielded, and haven't struck anyone since
        }
        if (Jails.held(p)) {
            return false; // in a cell: the law has them
        }
        if (mob.getLastHurtByMob() == p && mob.tickCount - mob.getLastHurtByMobTimestamp() < 600) {
            return true; // self-defense
        }
        return activeThreat((ServerLevel) mob.level(), mob.blockPosition(), p);
    }

    static void onTarget(LivingChangeTargetEvent e) {
        if (!LifeSettings.get().forgivingGuards || e.getEntity().level().isClientSide()
                || !(e.getEntity() instanceof Mob mob) || !polices(mob)
                || !(e.getNewAboutToBeSetTarget() instanceof Player p)) {
            return;
        }
        if (!mayAttack(mob, p)) {
            e.setCanceled(true);
            calm(mob, p);
        }
    }

    private static void calm(Mob mob, Player p) {
        if (mob instanceof NeutralMob n && p.getUUID().equals(n.getPersistentAngerTarget())) {
            n.stopBeingAngry();
        }
    }

    // ---------------------------------------------------------------- crimes from deaths

    static void onDeath(LivingDeathEvent e) {
        LivingEntity v = e.getEntity();
        if (v.level().isClientSide() || !(e.getSource().getEntity() instanceof Player p)
                || !(v instanceof AbstractVillager || GuardCompat.isGuard(v) || v instanceof IronGolem)
                || v instanceof WanderingTrader) {
            return;
        }
        boolean golem = v instanceof IronGolem;
        if (!golem) {
            for (Mob m : v.level().getEntitiesOfClass(Mob.class, v.getBoundingBox().inflate(64, 24, 64),
                    m -> m != v && m.isAlive() && (m instanceof AbstractVillager || GuardCompat.isGuard(m)))) {
                Regard.grudge(m, p.getUUID(), true);
            }
        }
        add((ServerLevel) v.level(), v.blockPosition(), p, golem ? 10 : 20, "killing " + v.getName().getString(), true,
                true);
        if (!golem) {
            Rumors.add((ServerLevel) v.level(), v.blockPosition(), p,
                    "killed " + (GuardCompat.isGuard(v) ? "a guard" : "a villager") + " in");
        }
    }

    // ---------------------------------------------------------------- paying fines (sneak + right-click a guard)

    static void onInteract(PlayerInteractEvent.EntityInteract e) {
        if (e.getLevel().isClientSide() || e.getHand() != InteractionHand.MAIN_HAND
                || !(e.getEntity() instanceof ServerPlayer p) || !p.isShiftKeyDown()
                || !GuardCompat.isGuard(e.getTarget()) || !(e.getTarget() instanceof Mob guard)) {
            return;
        }
        if (Heists.owes((ServerLevel) guard.level(), guard.blockPosition(), p)
                && Heists.seize((ServerLevel) guard.level(), p, guard)) {
            e.setCanceled(true); // the stolen goods first; the fine after
            e.setCancellationResult(InteractionResult.SUCCESS);
            return;
        }
        ItemStack held = p.getMainHandItem();
        if (!held.is(Items.EMERALD)) {
            return;
        }
        if (Repairs.pay(guard, p, held)) {
            e.setCanceled(true);
            e.setCancellationResult(InteractionResult.SUCCESS);
            return;
        }
        ServerLevel level = (ServerLevel) guard.level();
        BlockPos bell = anchor(level, guard.blockPosition(), 96, p.getUUID(), false);
        LifeState.Crime c = rec(level, bell, p.getUUID(), false);
        if (c == null || c.fine <= 0) {
            return; // nothing owed: leave the guard to Guard Villagers
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        int use = Math.min(held.getCount(), c.fine);
        held.shrink(use);
        c.fine -= use;
        Treasury.add(level, bell, use, "fine paid by " + p.getName().getString(), false);
        guard.playSound(SoundEvents.VILLAGER_YES, 1f, 0.8f);
        if (c.fine > 0) {
            VillagesRebuiltApi.fire(guard, p, "fine_part", String.valueOf(c.fine));
        } else {
            settled(level, bell, p, c, guard);
        }
        LifeState.save();
    }

    /** Paid up: the matter is settled (and any banishment lifted). */
    private static void settled(ServerLevel level, BlockPos bell, Player p, LifeState.Crime c, Mob guard) {
        boolean wasBanished = banished(c, level.getGameTime());
        c.fine = 0;
        c.fineSince = -1;
        c.banishedUntil = -1;
        c.reasons.clear();
        // paid up: the matter is settled, so they're no longer treated as an active threat
        c.lastViolence = -1_000_000_000L;
        c.hitStreak = 0;
        for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(48), Crimes::polices)) {
            if (m.getTarget() == p) {
                m.setTarget(null);
            }
            calm(m, p);
        }
        for (Mob m : level.getEntitiesOfClass(Mob.class, new net.minecraft.world.phys.AABB(bell).inflate(48),
                m -> m.isAlive() && (m instanceof Villager || GuardCompat.isGuard(m)))) {
            Regard.grudge(m, p.getUUID(), false);
            Regard.adjust(m, p, 1);
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} paid their fine{}", p.getName().getString(),
                wasBanished ? "; banishment lifted" : "");
        if (guard != null) {
            VillagesRebuiltApi.fire(guard, p, "fine_paid", wasBanished ? "banished" : "");
        }
        if (p instanceof ServerPlayer sp) {
            Jails.returnTools(level, bell, sp);
        }
    }

    /** In jail, serving time: an hour served works off one emerald. What's left (0: served, and settled). */
    static int serveHour(ServerLevel level, BlockPos where, ServerPlayer p) {
        BlockPos bell = anchor(level, where, 96, p.getUUID(), false);
        LifeState.Crime c = rec(level, bell, p.getUUID(), false);
        if (c == null || c.fine <= 0) {
            return 0;
        }
        c.fine--;
        if (c.fine <= 0) {
            settled(level, bell, p, c, null);
        }
        LifeState.save();
        return Math.max(0, c.fine);
    }

    /** In jail: every emerald owed paid from their pockets at once. False if they haven't enough. */
    static boolean payFromPockets(ServerLevel level, BlockPos where, ServerPlayer p, Mob guard) {
        return payFromPockets(level, where, p, guard, " in jail");
    }

    /** The whole fine from the player's pockets, if they have it; true when nothing's left owing. */
    static boolean payFromPockets(ServerLevel level, BlockPos where, ServerPlayer p, Mob guard, String how) {
        BlockPos bell = anchor(level, where, 96, p.getUUID(), false);
        LifeState.Crime c = rec(level, bell, p.getUUID(), false);
        if (c == null || c.fine <= 0) {
            return true;
        }
        int owed = c.fine;
        if (p.getInventory().countItem(Items.EMERALD) < owed) {
            return false;
        }
        p.getInventory().clearOrCountMatchingItems(s -> s.is(Items.EMERALD), owed, p.inventoryMenu.getCraftSlots());
        p.inventoryMenu.broadcastChanges();
        Treasury.add(level, bell, owed, "fine paid by " + p.getName().getString() + how, false);
        settled(level, bell, p, c, how.equals(" in jail") ? null : guard); // in jail, the release says it
        LifeState.save();
        return true;
    }

    /** In jail, and wouldn't (or couldn't) pay: banished for a day, the fine still owed. Not hunted: just shown out. */
    static void banishFromJail(ServerLevel level, BlockPos where, ServerPlayer p, String why) {
        BlockPos bell = anchor(level, where, 96, p.getUUID(), true);
        LifeState.Crime c = rec(level, bell, p.getUUID(), true);
        if (c == null) {
            return;
        }
        long now = level.getGameTime();
        c.banishedUntil = now + 24000;
        if (c.fineSince < 0) {
            c.fineSince = now;
        }
        c.reasons.remove(why);
        c.reasons.add(why);
        while (c.reasons.size() > 4) {
            c.reasons.remove(0);
        }
        c.lastViolence = -1_000_000_000L;
        c.hitStreak = 0;
        LifeState.save();
        Rumors.add(level, bell, p, "was banished from");
    }

    /** Breaking out of jail (or someone else out): a fine, and the guards after them at once. */
    static void breakout(ServerLevel level, BlockPos where, Player p, int fine, String why) {
        add(level, where, p, fine, why, true, false);
        LifeState.Crime c = rec(level, anchor(level, where, 96, p.getUUID(), false), p.getUUID(), false);
        if (c != null) {
            c.lastViolence = level.getGameTime();
            if (why.startsWith("breaking out")) {
                c.breakouts++;
            }
            LifeState.save();
        }
    }

    /** Broken out of this village's jail before (and the record hasn't faded). */
    static boolean brokeOut(ServerLevel level, BlockPos where, Player p) {
        LifeState.Crime c = rec(level, anchor(level, where, 96, p.getUUID(), false), p.getUUID(), false);
        return c != null && c.breakouts > 0;
    }

    // ---------------------------------------------------------------- escorts for the banished

    /** The guards (one or two) sticking to each banished player while they're inside the village. */
    private static final java.util.Map<UUID, List<UUID>> ESCORTS = new java.util.HashMap<>();

    /**
     * Every quarter second: a banished player inside the village has one or two guards on them the whole way,
     * sight or no sight, until they're out (the shoving is in {@link #tick}).
     */
    static void escort(MinecraftServer srv) {
        if (srv.getTickCount() % 5 != 2) {
            return;
        }
        LifeSettings s = LifeSettings.get();
        if (!s.fines || !s.banishment) {
            ESCORTS.clear();
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            long now = level.getGameTime();
            BlockPos bell = exempt(p) || !p.isAlive() ? null : anchor(level, p.blockPosition(), banishSearch(), p.getUUID(), false);
            LifeState.Crime c = bell == null ? null : rec(level, bell, p.getUUID(), false);
            int out = bell == null ? 0 : banishReach(level, bell);
            if (c == null || !banished(c, now) || p.blockPosition().distSqr(bell) >= (double) out * out
                    || Jails.held(p)) {
                ESCORTS.remove(p.getUUID());
                continue;
            }
            List<Mob> on = new ArrayList<>();
            for (UUID id : ESCORTS.getOrDefault(p.getUUID(), List.of())) {
                if (level.getEntity(id) instanceof Mob m && m.isAlive() && !m.isSleeping() && m.distanceTo(p) < 96) {
                    on.add(m);
                }
            }
            if (on.size() < 2) {
                List<Mob> more = level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(48, 24, 48),
                        m -> m.isAlive() && !m.isSleeping() && GuardCompat.isGuard(m) && !on.contains(m));
                more.sort(java.util.Comparator.comparingDouble(m -> m.distanceToSqr(p)));
                for (Mob m : more) {
                    if (on.size() >= 2) {
                        break;
                    }
                    on.add(m);
                }
            }
            ESCORTS.put(p.getUUID(), new ArrayList<>(on.stream().map(Mob::getUUID).toList()));
            for (Mob g : on) {
                if (g.getTarget() == p) {
                    continue;
                }
                double d = g.distanceTo(p);
                if (d > 2.5) {
                    g.getNavigation().moveTo(p, d > 10 ? 1.3 : 1.15);
                }
                g.getLookControl().setLookAt(p);
            }
        }
    }

    /** The nearest of the guards escorting a banished player, or null. */
    private static Mob escortOf(ServerLevel level, Player p) {
        Mob best = null;
        for (UUID id : ESCORTS.getOrDefault(p.getUUID(), List.of())) {
            if (level.getEntity(id) instanceof Mob m && m.isAlive() && (best == null || m.distanceToSqr(p) < best.distanceToSqr(p))) {
                best = m;
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- guards at work

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 20 != 0 || !LifeSettings.get().fines) {
            return;
        }
        LifeSettings s = LifeSettings.get();
        boolean slow = srv.getTickCount() % 1200 == 0;
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            if (exempt(p) || !p.isAlive()) {
                continue;
            }
            ServerLevel level = p.serverLevel();
            long now = level.getGameTime();
            // let go of attacks that are no longer allowed
            if (s.forgivingGuards) {
                for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(32),
                        m -> polices(m) && (m.getTarget() == p
                                || m instanceof NeutralMob n && p.getUUID().equals(n.getPersistentAngerTarget())))) {
                    if (!mayAttack(m, p)) {
                        m.setTarget(null);
                        calm(m, p);
                    }
                }
            }
            BlockPos bell = anchor(level, p.blockPosition(), banishSearch(), p.getUUID(), false);
            if (bell == null) {
                continue;
            }
            LifeState.Crime c = rec(level, bell, p.getUUID(), false);
            if (slow && s.banishment && !banished(c, now)) {
                int vr = villageRegard(level, bell, p);
                boolean overdue = c != null && c.fine > 0 && c.fineSince >= 0 && now - c.fineSince > s.fineDueDays * 24000L;
                if (vr < s.banishRegard || overdue) {
                    c = rec(level, bell, p.getUUID(), true);
                    c.banishedUntil = now + (overdue ? 48000 : 24000);
                    c.fine = Math.max(c.fine, 10);
                    if (c.fineSince < 0) {
                        c.fineSince = now;
                    }
                    String why = overdue ? "never paying their fine" : "being thoroughly disliked";
                    c.reasons.remove(why);
                    c.reasons.add(why);
                    LifeState.save();
                    Rumors.add(level, bell, p, "was banished from");
                    VillagesRebuilt.LOG.info("[villages_rebuilt] {} is banished from the village at {} ({})",
                            p.getName().getString(), bell.toShortString(), why);
                    Mob g = nearestGuard(level, p);
                    if (g != null) {
                        VillagesRebuiltApi.fire(g, p, "banished", String.valueOf(c.fine));
                    }
                }
            }
            if (c == null || c.fine <= 0 && !banished(c, now)) {
                continue;
            }
            if (c.banishedUntil > 0 && c.banishedUntil <= now) {
                c.banishedUntil = -1; // served; the fine (if any) is still owed
                LifeState.save();
            }
            Mob g = banished(c, now) ? escortOf(level, p) : null;
            if (g == null) {
                g = nearestGuard(level, p);
            }
            if (g == null || g.getTarget() == p) {
                continue;
            }
            double toBell = Math.sqrt(p.blockPosition().distSqr(bell));
            if (banished(c, now) && s.banishment && toBell < banishReach(level, bell)) {
                g.getNavigation().moveTo(p, 1.15);
                if (g.distanceTo(p) < 3.5 && now - c.lastPush >= 60 && p.getVehicle() == null) {
                    c.lastPush = now;
                    Vec3 away = new Vec3(p.getX() - (bell.getX() + 0.5), 0, p.getZ() - (bell.getZ() + 0.5));
                    if (away.lengthSqr() < 1) {
                        away = new Vec3(p.getX() - g.getX(), 0, p.getZ() - g.getZ());
                    }
                    away = away.normalize();
                    g.swing(InteractionHand.MAIN_HAND);
                    g.getLookControl().setLookAt(p);
                    p.setDeltaMovement(away.x * 1.3, 0.45, away.z * 1.3);
                    p.hurtMarked = true; // sends the push to the client; no damage is dealt
                    level.playSound(null, p.blockPosition(), SoundEvents.PLAYER_ATTACK_KNOCKBACK,
                            net.minecraft.sounds.SoundSource.HOSTILE, 1f, 1f);
                    VillagesRebuiltApi.fire(g, p, "banish_push", "");
                }
            } else if (c.fine > 0 && now - c.lastDemand > 3600) {
                g.getNavigation().moveTo(p, 1.0);
                if (g.distanceTo(p) < 5) {
                    c.lastDemand = now;
                    g.getNavigation().stop();
                    g.getLookControl().setLookAt(p);
                    VillagesRebuiltApi.fire(g, p, "fine_demand", String.valueOf(c.fine));
                }
            }
        }
    }

    private static Mob nearestGuard(ServerLevel level, Player p) {
        Mob best = null;
        for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(24),
                m -> m.isAlive() && GuardCompat.isGuard(m) && m.hasLineOfSight(p))) {
            if (best == null || m.distanceToSqr(p) < best.distanceToSqr(p)) {
                best = m;
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- for the AI

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().fines || !(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        LifeState.Crime c = rec(level, anchor(level, mob.blockPosition(), 96, p.getUUID(), false), p.getUUID(), false);
        if (c == null) {
            return "";
        }
        long now = level.getGameTime();
        String n = p.getName().getString();
        boolean guard = GuardCompat.isGuard(mob);
        List<String> out = new ArrayList<>();
        String why = c.reasons.isEmpty() ? "" : " (for " + String.join(", ", c.reasons) + ")";
        if (banished(c, now)) {
            long left = c.banishedUntil - now;
            String when = left > 24000 ? "for a couple more days" : left > 12000 ? "until tomorrow" : "for a few more hours";
            out.add(n + " is banished from this village " + when + why + "."
                    + (guard ? " As a guard, you tell them to leave." : " You want them gone."));
        }
        if (c.fine > 0) {
            out.add(n + " owes the village a fine of " + c.fine + " emeralds" + (banished(c, now) ? "" : why)
                    + (guard ? ". As a guard, you collect it: they pay by handing you emeralds"
                    + (banished(c, now) ? ", and paying lifts the banishment." : ".")
                    : "; the guards collect it."));
        }
        if (now - c.lastViolence < LifeSettings.get().violenceMemoryMinutes * 1200L) {
            out.add(n + " just attacked someone here. You're " + (guard ? "on guard against them." : "frightened of them."));
        } else if (now - c.lastKill < LifeSettings.get().killMemoryDays * 24000L) {
            out.add(n + " killed someone from this village recently.");
        }
        if (c.fines > 0 || c.warnings > 0) {
            out.add(n + " has a record in this village: " + (c.fines > 0 ? c.fines + " fine(s)" : "")
                    + (c.fines > 0 && c.warnings > 0 ? " and " : "") + (c.warnings > 0 ? c.warnings + " warning(s)" : "")
                    + (c.reasons.isEmpty() ? "" : ", lately for " + String.join(", ", c.reasons)) + ".");
        }
        return String.join(" ", out);
    }
}
