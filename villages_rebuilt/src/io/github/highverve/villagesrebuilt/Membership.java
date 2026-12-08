package io.github.highverve.villagesrebuilt;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.phys.AABB;

import java.util.List;
import java.util.function.Predicate;

/**
 * Which village a villager belongs to: a tag they keep, so two villages grown close together don't both count them
 * (votes, standing, the elder, tribute, crews). Given the first time they're counted: the village whose bell is
 * nearest their bed, or nearest where they stand if they have none (crowded villages have more folk than beds).
 * It changes only when they claim a bed nearer another village's bell (they've moved house), or when their village is
 * gone. Babies take their parents' village.
 */
final class Membership {
    static final String KEY = "villages_rebuilt:village";
    private static final String BED = "villages_rebuilt:village_bed";

    private Membership() {
    }

    /** The village (its key, see Builds.vkey) this villager belongs to; null if there's none about. */
    static String of(ServerLevel level, Villager v) {
        CompoundTag d = v.getPersistentData();
        String tag = d.getString(KEY);
        BlockPos bed = Social.bed(v, level);
        if (!tag.isEmpty() && standing(level, tag)) {
            boolean sameBed = bed == null || d.contains(BED) && d.getLong(BED) == bed.asLong();
            if (sameBed) {
                return tag; // homeless for now, or the same bed: where they belong hasn't changed
            }
        }
        BlockPos near = Crimes.bell(level, bed != null ? bed : v.blockPosition(), 128);
        if (near == null) {
            return tag.isEmpty() ? null : tag;
        }
        String k = Builds.vkey(level, Crimes.main(level, near));
        if (!k.equals(tag)) {
            if (!tag.isEmpty()) {
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} now belongs to {} (was {})", v.getName().getString(), k, tag);
            }
            d.putString(KEY, k);
        }
        if (bed != null) {
            d.putLong(BED, bed.asLong());
        } else {
            d.remove(BED);
        }
        return k;
    }

    /** Does this villager belong to the village of this (main) bell? */
    static boolean in(ServerLevel level, Villager v, BlockPos main) {
        String k = of(level, v);
        return k == null || k.equals(Builds.vkey(level, main));
    }

    /** A test for "belongs to the village of this bell", for a getEntitiesOfClass filter. */
    static Predicate<Villager> member(ServerLevel level, BlockPos bell) {
        String k = Builds.vkey(level, Crimes.main(level, bell));
        return v -> {
            String m = of(level, v);
            return m == null || m.equals(k);
        };
    }

    /** This filter, and belonging to the village of this bell (checked last: the filter is usually cheaper). */
    static Predicate<Villager> mine(ServerLevel level, BlockPos bell, Predicate<Villager> also) {
        Predicate<Villager> m = member(level, bell);
        return v -> also.test(v) && m.test(v);
    }

    /**
     * The village's own living villagers: its members within reach of its bell. The search reaches past the usual 64
     * blocks, so a member out at the edge still counts, and a neighbor village's folk don't.
     */
    static List<Villager> folk(ServerLevel level, BlockPos bell, boolean babies) {
        BlockPos main = Crimes.main(level, bell);
        Predicate<Villager> mine = member(level, main);
        return level.getEntitiesOfClass(Villager.class, new AABB(main).inflate(96, 32, 96),
                v -> v.isAlive() && (babies || !v.isBaby()) && mine.test(v));
    }

    /** Move a villager to another village (for a recruit who settles elsewhere). */
    static void set(ServerLevel level, Villager v, BlockPos bell) {
        v.getPersistentData().putString(KEY, Builds.vkey(level, Crimes.main(level, bell)));
        v.getPersistentData().remove(BED);
    }

    /** Is that village still there? Its bell stands (or it was founded), or it's too far off to look. */
    private static boolean standing(ServerLevel level, String vk) {
        BlockPos b;
        try {
            b = Works.bellOf(level, vk);
        } catch (RuntimeException e) {
            return false;
        }
        if (b == null) {
            return true; // another dimension's village: leave it be
        }
        return !level.isLoaded(b) || level.getBlockState(b).getBlock() instanceof BellBlock
                || Settlements.ofBell(level, b) != null;
    }

    /** A baby is born into its parents' village. */
    static void onBaby(net.neoforged.neoforge.event.entity.living.BabyEntitySpawnEvent e) {
        if (e.getChild() instanceof Villager child && e.getParentA() instanceof Villager a) {
            String k = a.getPersistentData().getString(KEY);
            if (!k.isEmpty()) {
                child.getPersistentData().putString(KEY, k);
            }
        }
    }
}
