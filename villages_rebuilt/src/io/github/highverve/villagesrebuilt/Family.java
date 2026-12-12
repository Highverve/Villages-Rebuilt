package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.neoforged.neoforge.event.entity.living.BabyEntitySpawnEvent;

/** Who a child's parents are, and each parent's children, kept on the villagers themselves. */
final class Family {
    private static final String PARENTS = "villages_rebuilt:parents";
    private static final String CHILDREN = "villages_rebuilt:children";

    private Family() {
    }

    /** Vanilla breeding (player-fed or natural). */
    static void onBaby(BabyEntitySpawnEvent e) {
        if (e.getChild() instanceof Villager child && e.getParentA() instanceof Villager a
                && e.getParentB() instanceof Villager b && !child.level().isClientSide()) {
            Gender.give(child); // named now, so the family remembers the right name
            record(a, b, child);
        }
    }

    static void record(Mob a, Mob b, Mob child) {
        ListTag parents = new ListTag();
        parents.add(entry(a));
        parents.add(entry(b));
        child.getPersistentData().put(PARENTS, parents);
        if (!child.level().isClientSide()) {
            Regard.inherit(child, a, b);
        }
        for (Mob parent : new Mob[] {a, b}) {
            ListTag kids = parent.getPersistentData().getList(CHILDREN, Tag.TAG_COMPOUND);
            kids.add(entry(child));
            parent.getPersistentData().put(CHILDREN, kids);
        }
    }

    private static CompoundTag entry(Mob m) {
        CompoundTag t = new CompoundTag();
        t.putUUID("id", m.getUUID());
        t.putString("name", m.getName().getString());
        return t;
    }

    /** Current name if the villager is around (names can be given a moment after birth), else the remembered one. */
    private static String name(ServerLevel level, CompoundTag t) {
        UUID id = t.getUUID("id");
        Entity e = level.getEntity(id);
        if (e != null) {
            String n = e.getName().getString();
            t.putString("name", n);
            return n + (e.isAlive() ? "" : " (passed away)");
        }
        return t.getString("name");
    }

    static List<UUID> parentIds(Mob mob) {
        List<UUID> out = new ArrayList<>();
        for (Tag t : mob.getPersistentData().getList(PARENTS, Tag.TAG_COMPOUND)) {
            out.add(((CompoundTag) t).getUUID("id"));
        }
        return out;
    }

    static List<String> parents(Mob mob) {
        return names(mob, PARENTS);
    }

    static List<String> children(Mob mob) {
        return names(mob, CHILDREN);
    }

    private static List<String> names(Mob mob, String key) {
        List<String> out = new ArrayList<>();
        if (!(mob.level() instanceof ServerLevel level)) {
            return out;
        }
        for (Tag t : mob.getPersistentData().getList(key, Tag.TAG_COMPOUND)) {
            String n = name(level, (CompoundTag) t);
            if (!n.isBlank()) {
                out.add(n);
            }
        }
        return out;
    }

    static List<UUID> childIds(Mob mob) {
        List<UUID> out = new ArrayList<>();
        for (Tag t : mob.getPersistentData().getList(CHILDREN, Tag.TAG_COMPOUND)) {
            out.add(((CompoundTag) t).getUUID("id"));
        }
        return out;
    }

    /** Parent and child, or brother and sister (a parent in common): never a couple. */
    static boolean related(Mob a, Mob b) {
        List<UUID> pa = parentIds(a), pb = parentIds(b);
        if (pa.contains(b.getUUID()) || pb.contains(a.getUUID())) {
            return true;
        }
        for (UUID u : pa) {
            if (pb.contains(u)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- the world's villages: families from the start

    /** A house: beds this close together are under one roof. */
    private static final int HOUSE = 6;

    static void tick(net.minecraft.server.MinecraftServer srv) {
        if (srv.getTickCount() % 400 != 211) {
            return;
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (net.minecraft.server.level.ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            net.minecraft.core.BlockPos main = Crimes.bell(level, p.blockPosition(), 96);
            if (main == null || !seen.add(Builds.vkey(level, main)) || !Hoard.worldVillage(level, main)) {
                continue;
            }
            if (LifeState.data.hoard == null) {
                LifeState.data.hoard = new java.util.HashMap<>();
            }
            String k = Builds.vkey(level, main) + "#families";
            if (LifeState.data.hoard.containsKey(k)) {
                continue;
            }
            try {
                if (seed(level, main)) {
                    LifeState.data.hoard.put(k, level.getDayTime() / 24000L);
                    LifeState.save();
                }
            } catch (RuntimeException ex) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] Couldn't work out the families at {}: {}", main.toShortString(), ex.toString());
            }
        }
    }

    private static net.minecraft.core.BlockPos bed(Villager v) {
        return v.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.HOME)
                .map(net.minecraft.core.GlobalPos::pos).orElse(null);
    }

    private static boolean underOneRoof(net.minecraft.core.BlockPos a, net.minecraft.core.BlockPos b) {
        return a != null && b != null && a.distSqr(b) <= HOUSE * HOUSE;
    }

    /**
     * A world village's people, the first time it's seen: those who share a house are a couple (a woman and a man,
     * not related), its children are theirs (two at most to a couple), and someone who lives alone may be a grown
     * child of one of them. Families already known (children born here, partners) are kept. False to try again later.
     */
    static boolean seed(ServerLevel level, net.minecraft.core.BlockPos main) {
        List<Villager> all = Membership.folk(level, main, true);
        List<Villager> adults = new ArrayList<>(), kids = new ArrayList<>();
        for (Villager v : all) {
            (v.isBaby() ? kids : adults).add(v);
        }
        if (adults.size() < 2) {
            return false; // nobody about yet
        }
        java.util.Random r = new java.util.Random(level.getSeed() ^ main.asLong());
        java.util.Collections.shuffle(adults, r);
        List<Villager[]> couples = new ArrayList<>();
        java.util.Set<Villager> paired = new java.util.HashSet<>();
        for (Villager a : adults) { // partners already
            UUID pid = Bonds.partnerId(a);
            if (pid == null || paired.contains(a)) {
                continue;
            }
            for (Villager b : adults) {
                if (b.getUUID().equals(pid) && !paired.contains(b)) {
                    couples.add(new Villager[] {a, b});
                    paired.add(a);
                    paired.add(b);
                }
            }
        }
        for (Villager a : adults) { // under one roof
            if (paired.contains(a) || Bonds.partnerId(a) != null) {
                continue;
            }
            for (Villager b : adults) {
                if (b == a || paired.contains(b) || Bonds.partnerId(b) != null || !Gender.couple(a, b) || related(a, b)
                        || !underOneRoof(bed(a), bed(b))) {
                    continue;
                }
                Bonds.link(a, b, "partner");
                couples.add(new Villager[] {a, b});
                paired.add(a);
                paired.add(b);
                break;
            }
        }
        if (couples.isEmpty()) {
            return true; // nobody to make a family of: done
        }
        int kidsGiven = 0, grown = 0;
        for (Villager k : kids) {
            if (!parentIds(k).isEmpty()) {
                continue;
            }
            net.minecraft.core.BlockPos at = bed(k) != null ? bed(k) : k.blockPosition();
            Villager[] best = null;
            double bd = Double.MAX_VALUE;
            for (Villager[] c : couples) {
                if (childIds(c[0]).size() >= 2) {
                    continue;
                }
                net.minecraft.core.BlockPos home = bed(c[0]) != null ? bed(c[0]) : c[0].blockPosition();
                double d = home.distSqr(at);
                if (d < bd) {
                    bd = d;
                    best = c;
                }
            }
            if (best != null) {
                record(best[0], best[1], k);
                kidsGiven++;
            }
        }
        for (Villager a : adults) { // living alone: now and then a couple's grown child
            if (paired.contains(a) || Bonds.partnerId(a) != null || !parentIds(a).isEmpty() || !childIds(a).isEmpty()
                    || r.nextInt(100) >= 25) {
                continue;
            }
            boolean alone = true;
            for (Villager b : adults) {
                if (b != a && underOneRoof(bed(a), bed(b))) {
                    alone = false;
                    break;
                }
            }
            if (!alone || bed(a) == null) {
                continue;
            }
            List<Villager[]> open = new ArrayList<>();
            for (Villager[] c : couples) {
                if (childIds(c[0]).size() < 3) {
                    open.add(c);
                }
            }
            if (!open.isEmpty()) {
                Villager[] c = open.get(r.nextInt(open.size()));
                record(c[0], c[1], a);
                grown++;
            }
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] Families at {}: {} couples, {} children, {} grown children",
                Standing.placeName(level, main), couples.size(), kidsGiven, grown);
        return true;
    }

    /** For the AI: "Your parents are A and B." / "Your children: C, D." */
    static String status(Mob mob) {
        List<String> parts = new ArrayList<>();
        List<String> p = parents(mob);
        if (p.size() == 2) {
            parts.add("Your parents are " + p.get(0) + " and " + p.get(1) + ".");
        }
        List<String> c = children(mob);
        if (!c.isEmpty()) {
            parts.add("Your " + (c.size() == 1 ? "child is " : "children are ") + String.join(", ", c) + ".");
        }
        return String.join(" ", parts);
    }
}
