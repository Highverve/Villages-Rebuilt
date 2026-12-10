package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;

/**
 * Villagers have their own relationships: a close friend, sometimes a rival, sometimes a partner (parents of a child
 * always are). Kept on the villagers, mutual, and made up the first time anyone asks.
 */
final class Bonds {
    private static final String KEY = "villages_rebuilt:bonds";
    private static final String SET = "villages_rebuilt:bonds_set";

    private Bonds() {
    }

    private static ListTag list(Mob m) {
        return m.getPersistentData().getList(KEY, Tag.TAG_COMPOUND);
    }

    static String kind(Mob a, Mob b) {
        ensure(a);
        for (Tag t : list(a)) {
            CompoundTag c = (CompoundTag) t;
            if (c.getUUID("id").equals(b.getUUID())) {
                return c.getString("kind");
            }
        }
        return null;
    }

    static boolean hasKind(Mob m, String kind) {
        for (Tag t : list(m)) {
            if (((CompoundTag) t).getString("kind").equals(kind)) {
                return true;
            }
        }
        return false;
    }

    static void link(Mob a, Mob b, String kind) {
        for (Mob[] pair : new Mob[][] {{a, b}, {b, a}}) {
            ListTag l = list(pair[0]);
            l.removeIf(t -> ((CompoundTag) t).getUUID("id").equals(pair[1].getUUID()));
            CompoundTag c = new CompoundTag();
            c.putUUID("id", pair[1].getUUID());
            c.putString("name", pair[1].getName().getString());
            c.putString("kind", kind);
            l.add(c);
            pair[0].getPersistentData().put(KEY, l);
        }
    }

    /** Makes up this villager's relationships the first time they matter. */
    static void ensure(Mob mob) {
        if (!LifeSettings.get().bonds || !(mob instanceof Villager v) || v.isBaby()
                || mob.getPersistentData().getBoolean(SET) || !(mob.level() instanceof ServerLevel level)) {
            return;
        }
        List<Villager> others = level.getEntitiesOfClass(Villager.class, mob.getBoundingBox().inflate(48),
                o -> o != mob && o.isAlive() && !o.isBaby());
        if (others.size() < 2) {
            return; // wait until they have neighbors
        }
        mob.getPersistentData().putBoolean(SET, true);
        Random rng = new Random(mob.getUUID().getLeastSignificantBits());
        // a child's parents are partners
        for (Tag t : mob.getPersistentData().getList("villages_rebuilt:children", Tag.TAG_COMPOUND)) {
            Entity kid = level.getEntity(((CompoundTag) t).getUUID("id"));
            if (kid instanceof Mob k) {
                for (UUID pid : Family.parentIds(k)) {
                    if (!pid.equals(mob.getUUID()) && level.getEntity(pid) instanceof Mob partner && partner.isAlive()) {
                        link(mob, partner, "partner");
                    }
                }
            }
        }
        List<Villager> pool = new ArrayList<>(others);
        java.util.Collections.shuffle(pool, rng);
        boolean friend = hasKind(mob, "friend"), rival = hasKind(mob, "rival"), partner = hasKind(mob, "partner");
        for (Villager o : pool) {
            if (bondedTo(mob, o)) {
                continue;
            }
            if (!friend) {
                link(mob, o, "friend");
                friend = true;
            } else if (!partner && rng.nextDouble() < 0.35 && !hasKind(o, "partner") && Gender.couple(mob, o)
                    && !Family.related(mob, o)) {
                link(mob, o, "partner");
                partner = true;
                if (rng.nextDouble() < 0.5) {
                    Events.wedding(level, mob, o);
                }
            } else if (!rival && rng.nextDouble() < 0.4) {
                link(mob, o, "rival");
                rival = true;
            }
        }
    }

    /** The partner's UUID, or null. */
    static UUID partnerId(Mob m) {
        for (Tag t : list(m)) {
            CompoundTag c = (CompoundTag) t;
            if (c.getString("kind").equals("partner")) {
                return c.getUUID("id");
            }
        }
        return null;
    }

    /** The partner's name (current if they're about), or null. */
    static String partnerName(Mob m) {
        for (Tag t : list(m)) {
            CompoundTag c = (CompoundTag) t;
            if (c.getString("kind").equals("partner")) {
                Entity e = m.level() instanceof ServerLevel l ? l.getEntity(c.getUUID("id")) : null;
                return e != null ? e.getName().getString() + (e.isAlive() ? "" : " (passed away)") : c.getString("name");
            }
        }
        return null;
    }

    private static boolean bondedTo(Mob a, Mob b) {
        for (Tag t : list(a)) {
            if (((CompoundTag) t).getUUID("id").equals(b.getUUID())) {
                return true;
            }
        }
        return false;
    }

    static String status(Mob mob) {
        ensure(mob);
        if (!(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        List<String> out = new ArrayList<>();
        for (Tag t : list(mob)) {
            CompoundTag c = (CompoundTag) t;
            Entity e = level.getEntity(c.getUUID("id"));
            if (e != null && !e.isAlive()) {
                continue;
            }
            String n = e != null ? e.getName().getString() : c.getString("name");
            out.add(switch (c.getString("kind")) {
                case "partner" -> "Your partner is " + n + ".";
                case "friend" -> n + " is your close friend.";
                case "rival" -> "You and " + n + " don't get along at all (an old rivalry).";
                default -> "";
            });
        }
        out.removeIf(String::isEmpty);
        return String.join(" ", out);
    }
}
