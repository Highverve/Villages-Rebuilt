package io.github.highverve.villagesrebuilt;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.gossip.GossipType;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Shaking a villager down: shut them in, or stand over them with a weapon, and they may hand over what emeralds they
 * have. It works, but it costs: they'll hate you, everyone nearby hears of it, and the village golems may come for you.
 * Still limited by their purse and the player's daily earnings cap.
 */
final class Extortion {
    private static final int ESCAPE = 10;
    private static final String DONE = "villages_rebuilt:extorted";
    private static final int MAX_NODES = 700;

    private Extortion() {
    }

    /** Shut in: no way to walk more than ~10 blocks from where they stand (wooden doors count as a way out). */
    static boolean trapped(Mob mob) {
        Level level = mob.level();
        BlockPos start = mob.blockPosition();
        if (!standable(level, start)) {
            start = start.above();
            if (!standable(level, start)) {
                return false; // swimming, falling... not a cell
            }
        }
        Set<BlockPos> seen = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        queue.add(start);
        seen.add(start);
        while (!queue.isEmpty()) {
            BlockPos at = queue.poll();
            if (Math.abs(at.getX() - start.getX()) > ESCAPE || Math.abs(at.getZ() - start.getZ()) > ESCAPE) {
                return false;
            }
            if (seen.size() > MAX_NODES) {
                return false; // a big space: not a prison
            }
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos side = at.relative(d);
                for (int dy = 1; dy >= -3; dy--) {
                    BlockPos n = side.offset(0, dy, 0);
                    if (dy == 1 && !open(level, at.above(2))) {
                        continue; // no headroom to step up
                    }
                    if (standable(level, n)) {
                        if (seen.add(n)) {
                            queue.add(n);
                        }
                        break;
                    }
                    if (!open(level, n) || !open(level, n.above())) {
                        if (dy <= 0) {
                            break; // wall
                        }
                    }
                }
            }
        }
        return true;
    }

    private static boolean open(Level level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return s.getCollisionShape(level, p).isEmpty() || s.is(BlockTags.WOODEN_DOORS) || s.is(BlockTags.FENCE_GATES);
    }

    private static boolean standable(Level level, BlockPos feet) {
        if (!open(level, feet) || !open(level, feet.above())) {
            return false;
        }
        BlockState below = level.getBlockState(feet.below());
        return !below.getCollisionShape(level, feet.below()).isEmpty() || below.getFluidState().isSource();
    }

    static boolean underDuress(Mob mob, Player p) {
        return !mob.isBaby() && (trapped(mob) || menaced(mob, p));
    }

    /** Emeralds they already gave in and handed this player today (0 if none). */
    static int handedToday(Mob mob, Player p) {
        CompoundTag t = mob.getPersistentData().getCompound(DONE);
        long day = mob.level().getDayTime() / 24000L;
        return t.getLong("day") == day ? t.getInt(p.getUUID().toString()) : 0;
    }

    /** Standing close with a weapon out. */
    static boolean menaced(Mob mob, Player p) {
        return p.distanceTo(mob) < 5 && Gifts.weapon(p.getMainHandItem());
    }

    /**
     * They give in and hand over up to {@code n} emeralds. Returns null, or why not: child, not_scared, broke.
     */
    static String handOver(Mob mob, Player p, int n) {
        if (!LifeSettings.get().extortion || !(mob instanceof AbstractVillager)) {
            return "cannot";
        }
        if (mob.isBaby()) {
            return "child";
        }
        if (!trapped(mob) && !menaced(mob, p)) {
            return "not_scared";
        }
        if (handedToday(mob, p) > 0) {
            return "already_gave"; // once a day: they've given in already
        }
        int give = Math.min(Math.max(1, n), Math.min(Purchases.purse(mob), Purchases.playerRoom(p)));
        if (give <= 0) {
            return "broke";
        }
        long day = mob.level().getDayTime() / 24000L;
        CompoundTag done = mob.getPersistentData().getCompound(DONE);
        if (done.getLong("day") != day) {
            done = new CompoundTag();
            done.putLong("day", day);
        }
        done.putInt(p.getUUID().toString(), give);
        mob.getPersistentData().put(DONE, done);
        Purchases.spend(mob, give);
        Purchases.earned(p, give);
        Gifts.drop(mob, new ItemStack(Items.EMERALD, give), p);
        mob.playSound(SoundEvents.VILLAGER_HURT, 1f, 1f);
        // the cost
        Regard.adjustPersonal(mob, p, -35);
        if (mob.level() instanceof net.minecraft.server.level.ServerLevel sl) {
            Crimes.add(sl, mob.blockPosition(), p, give * 2 + 5, "shaking down " + mob.getName().getString(), false,
                    false);
        }
        if (mob instanceof Villager v && LifeSettings.get().extortionAngersGolems) {
            v.getGossips().add(p.getUUID(), GossipType.MAJOR_NEGATIVE, 8); // bad, but not attack-on-sight by itself
        }
        for (Mob other : mob.level().getEntitiesOfClass(Mob.class, mob.getBoundingBox().inflate(24),
                o -> o != mob && (o instanceof AbstractVillager || GuardCompat.isGuard(o)))) {
            Regard.adjust(other, p, -12);
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} was shaken down for {} emeralds by {}", mob.getName().getString(), give,
                p.getName().getString());
        return null;
    }

    /** For the AI. */
    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().extortion || mob.isBaby()) {
            return "";
        }
        int given = handedToday(mob, p);
        String after = given > 0 ? " Earlier today you gave in and handed " + p.getName().getString() + " " + given
                + " emeralds; that's all they'll get from you, so you won't hand over any more." : "";
        if (trapped(mob)) {
            return after.isEmpty() ? "You are shut in and can't get out; " + p.getName().getString() + " could be holding you prisoner." : "You are still shut in." + after;
        }
        if (menaced(mob, p)) {
            return after.isEmpty() ? p.getName().getString() + " is standing right over you with a weapon in hand."
                    : after.trim();
        }
        return after.trim();
    }
}
