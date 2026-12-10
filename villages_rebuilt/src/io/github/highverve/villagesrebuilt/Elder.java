package io.github.highverve.villagesrebuilt;

import java.util.Map;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/**
 * Every villager gets an age (made up the first time it matters; children born here start young), and the oldest
 * adult of each village is its elder: the one who speaks for the town and tells the founding story.
 */
final class Elder {
    private static final String AGE = "villages_rebuilt:age";

    static final class Rec {
        String id;
        String name;
        String place;
        /** Game time the elder was last seen in the village. */
        long seen;
    }

    private Elder() {
    }

    private static Map<String, Rec> all() {
        return LifeState.data.elders;
    }

    private static String key(ServerLevel level, BlockPos bell) {
        return level.dimension().location() + "|" + bell.getX() + "," + bell.getY() + "," + bell.getZ();
    }

    /** Age in years, or -1 for non-villagers. */
    static int age(Mob mob) {
        if (!(mob instanceof Villager v)) {
            return -1;
        }
        var tag = mob.getPersistentData();
        int age = tag.getInt(AGE);
        Random rng = new Random(mob.getUUID().getMostSignificantBits() ^ age);
        boolean bornHere = !Family.parentIds(mob).isEmpty();
        if (age <= 0) {
            age = v.isBaby() ? 4 + rng.nextInt(9) : bornHere ? 18 + rng.nextInt(5) : 20 + rng.nextInt(60);
            tag.putInt(AGE, age);
        } else if (!v.isBaby() && age < 18) {
            age = 18 + rng.nextInt(4); // grew up
            tag.putInt(AGE, age);
        }
        return age;
    }

    private static Villager oldest(ServerLevel level, BlockPos bell, UUID except) {
        Villager best = null;
        int bestAge = -1;
        for (Villager v : Membership.folk(level, bell, false)) {
            if (v.getUUID().equals(except)) {
                continue;
            }
            int a = age(v);
            if (a > bestAge || a == bestAge && v.getUUID().compareTo(best.getUUID()) < 0) {
                best = v;
                bestAge = a;
            }
        }
        return best;
    }

    /** When (game time) each village's elder was first found missing, while the village was loaded. */
    private static final Map<String, Long> MISSING = new java.util.HashMap<>();
    private static final long AWOL_AFTER = 24000; // a day away from the village

    /**
     * Keeps track of the elder being at home. One who hasn't been seen in the village for a day (while it's loaded
     * and others are there) has wandered off for good: the next oldest becomes elder. Returns true if replaced.
     */
    private static boolean awol(ServerLevel level, BlockPos bell, String k, Rec r, Entity e) {
        long now = level.getGameTime();
        if (e != null && e.blockPosition().distSqr(bell) < 128 * 128) {
            MISSING.remove(k);
            if (now - r.seen > 1200) {
                r.seen = now;
                LifeState.save();
            }
            return false;
        }
        UUID id = UUID.fromString(r.id);
        if (!level.isLoaded(bell) || oldest(level, bell, id) == null) {
            return false;
        }
        if (r.seen == 0) {
            r.seen = now; // from before this was tracked: start counting now
            LifeState.save();
        }
        long since = MISSING.computeIfAbsent(k, kk -> now);
        if (now - r.seen < AWOL_AFTER || now - since < 2400) {
            return false;
        }
        Villager next = oldest(level, bell, id);
        MISSING.remove(k);
        Rec nr = new Rec();
        nr.id = next.getUUID().toString();
        nr.name = next.getName().getString();
        nr.place = r.place;
        nr.seen = now;
        all().put(k, nr);
        LifeState.save();
        String msg = Msg.g(r.name) + ", elder of " + r.place + ", hasn't been seen in the village for days. " + Msg.g(nr.name)
                + " is the new elder.";
        VillagesRebuilt.LOG.info("[villages_rebuilt] {}", Msg.plain(msg));
        for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(128, 64, 128))) {
            pl.sendSystemMessage(Msg.of(msg));
        }
        return true;
    }

    private static Rec rec(ServerLevel level, BlockPos bell) {
        if (!LifeSettings.get().calendar) {
            return null;
        }
        bell = Crimes.main(level, bell);
        String k = key(level, bell);
        String dim = level.dimension().location() + "|";
        final BlockPos mainBell = bell;
        boolean dropped = all().keySet().removeIf(other -> {
            if (other.equals(k) || !other.startsWith(dim)) {
                return false;
            }
            String[] f = other.substring(dim.length()).split(",");
            BlockPos at = new BlockPos(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]));
            return at.distSqr(mainBell) < 160 * 160 && level.isLoaded(at) && Crimes.main(level, at).equals(mainBell);
        });
        if (dropped) {
            LifeState.save();
        }
        Rec r = all().get(k);
        if (r != null) {
            Entity e = level.getEntity(UUID.fromString(r.id));
            if (e != null && !e.isAlive()) {
                all().remove(k);
                r = null;
            } else if (e != null && !(e instanceof Villager)) {
                // no longer a villager (took up arms as a guard, or was turned): the next eldest speaks for the town
                all().remove(k);
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} is no longer a villager; {} needs a new elder", r.name, r.place);
                String was = r.name, place = r.place;
                r = null;
                Villager next = oldest(level, bell, null);
                if (next != null) {
                    String msg = Msg.g(was) + " has left the elder's place in " + place + ". " + Msg.g(next.getName().getString())
                            + " is the new elder.";
                    for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(128, 64, 128))) {
                        pl.sendSystemMessage(Msg.of(msg));
                    }
                }
            } else if (awol(level, mainBell, k, r, e)) {
                r = all().get(k);
            }
        }
        if (r == null) {
            Villager v = oldest(level, bell, null);
            if (v == null) {
                return null;
            }
            r = new Rec();
            r.id = v.getUUID().toString();
            r.name = v.getName().getString();
            r.place = Standing.placeName(level, bell);
            all().put(k, r);
            LifeState.save();
        } else if (r.place == null || r.place.equals("the village")) {
            // recorded before the village had a name of its own
            String n = Standing.placeName(level, bell);
            if (n != null && !n.equals(r.place)) {
                r.place = n;
                LifeState.save();
            }
        }
        return r;
    }

    /** The elder, if loaded. */
    static Mob elder(ServerLevel level, BlockPos bell) {
        Rec r = rec(level, bell);
        return r != null && level.getEntity(UUID.fromString(r.id)) instanceof Mob m && m.isAlive() ? m : null;
    }

    static String elderName(ServerLevel level, BlockPos bell) {
        Rec r = rec(level, bell);
        return r == null ? null : r.name;
    }

    /** Where this mob is elder (the place name), or null. Cheap: no searching. */
    static String elderOf(Mob mob) {
        String id = mob.getUUID().toString();
        for (Rec r : all().values()) {
            if (r.id.equals(id)) {
                return r.place;
            }
        }
        return null;
    }

    static void onDeath(Villager v, ServerLevel level) {
        onDeath(v.getUUID(), v.getName().getString(), level);
    }

    /** No longer a villager (became a guard): gives up the elder's place at once; the next eldest is chosen when asked. */
    static void stepDown(Villager v) {
        if (all().values().removeIf(r -> r.id.equals(v.getUUID().toString()))) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} gave up the elder's place", v.getName().getString());
            LifeState.save();
        }
    }

    /** The villager with this UUID has died (as a villager, or as the zombie villager they'd become). */
    static void onDeath(UUID uuid, String name, ServerLevel level) {
        String id = uuid.toString();
        var it = all().entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            if (!en.getValue().id.equals(id)) {
                continue;
            }
            it.remove();
            String[] p = en.getKey().split("\\|")[1].split(",");
            BlockPos bell = new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
            Villager next = oldest(level, bell, uuid);
            String place = en.getValue().place;
            String msg = Msg.g(name) + ", elder of " + place + ", has died.";
            if (next != null) {
                Rec r = new Rec();
                r.id = next.getUUID().toString();
                r.name = next.getName().getString();
                r.place = place;
                all().put(en.getKey(), r);
                msg += " " + Msg.g(r.name) + " is the new elder.";
            }
            VillagesRebuilt.LOG.info("[villages_rebuilt] {}", Msg.plain(msg));
            for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(128, 64, 128))) {
                pl.sendSystemMessage(Msg.of(msg));
            }
            LifeState.save();
            return;
        }
    }

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().calendar || !(mob instanceof Villager) || !(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        int age = age(mob);
        StringBuilder sb = new StringBuilder("You are ").append(age).append(" years old. ");
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell == null) {
            return sb.toString().trim();
        }
        Rec r = rec(level, bell);
        if (r == null) {
            return sb.toString().trim();
        }
        if (r.id.equals(mob.getUUID().toString())) {
            sb.append("You are the elder of ").append(r.place)
                    .append(", its oldest villager: people look to you for wisdom, you speak for the village, and on"
                            + " Founders' Day you tell the story of how it was founded. Buying, selling or having a house"
                            + " built in the village is your business alone: handle it yourself, never send them to"
                            + " anyone else.");
            if (p != null) {
                String titles = Roles.elderNote(level, bell, p);
                if (!titles.isEmpty()) {
                    sb.append(" ").append(titles);
                }
            }
        } else {
            sb.append("The village elder is ").append(r.name).append(".");
        }
        String threat = Threats.status(level, bell);
        if (!threat.isEmpty()) {
            sb.append(" ").append(threat);
        }
        return sb.toString().trim();
    }
}
