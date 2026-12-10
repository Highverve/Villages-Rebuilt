package io.github.highverve.villagesrebuilt;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.phys.AABB;

/**
 * Guards mend the village's iron golems: by day, a golem below 70% health is seen to by the nearest idle guard, who
 * walks over and patches it with iron ingots from the supplies (each one as much as a player's would), until it's
 * whole or the iron runs out.
 */
final class GolemMending {
    private GolemMending() {
    }

    private static final float BELOW = 0.7f;
    private static final float PER_INGOT = 25f;
    /** Golem -> the guard seeing to it. */
    private static final Map<UUID, UUID> MENDER = new HashMap<>();

    static void clear() {
        MENDER.clear();
    }

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 40 != 19 || GuardCompat.type() == null) {
            return;
        }
        Set<IronGolem> seen = new HashSet<>();
        Set<UUID> busy = new HashSet<>(MENDER.values());
        Set<UUID> live = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            long tod = level.getDayTime() % 24000L;
            if (tod >= 12000) {
                continue; // by day only
            }
            for (IronGolem g : level.getEntitiesOfClass(IronGolem.class, p.getBoundingBox().inflate(96, 48, 96),
                    IronGolem::isAlive)) {
                if (!seen.add(g)) {
                    continue;
                }
                UUID mid = MENDER.get(g.getUUID());
                boolean mending = mid != null;
                if (!mending && g.getHealth() >= g.getMaxHealth() * BELOW || mending && g.getHealth() >= g.getMaxHealth()
                        || g.getTarget() != null) {
                    MENDER.remove(g.getUUID());
                    continue;
                }
                BlockPos main = Crimes.bell(level, g.blockPosition(), 64);
                if (main == null || Storehouse.count(level, main, "minecraft:iron_ingot") <= 0) {
                    MENDER.remove(g.getUUID());
                    continue;
                }
                Mob guard = mending && level.getEntity(mid) instanceof Mob m && m.isAlive() && m.getTarget() == null ? m : null;
                if (guard == null) {
                    double best = 32 * 32;
                    for (Mob m : level.getEntitiesOfClass(Mob.class, g.getBoundingBox().inflate(32, 8, 32),
                            m -> m.isAlive() && GuardCompat.isGuard(m) && m.getTarget() == null && !busy.contains(m.getUUID()))) {
                        double d = m.distanceToSqr(g);
                        if (d < best) {
                            best = d;
                            guard = m;
                        }
                    }
                    if (guard == null) {
                        MENDER.remove(g.getUUID());
                        continue;
                    }
                    MENDER.put(g.getUUID(), guard.getUUID());
                    busy.add(guard.getUUID());
                }
                live.add(g.getUUID());
                if (guard.distanceToSqr(g) > 3.5 * 3.5) {
                    guard.getNavigation().moveTo(g, 0.8);
                    g.getNavigation().stop(); // the golem waits for them
                    continue;
                }
                guard.getLookControl().setLookAt(g);
                if (Storehouse.take(level, main, "minecraft:iron_ingot", 1) == 1) {
                    g.heal(PER_INGOT);
                    level.playSound(null, g.getX(), g.getY(), g.getZ(), SoundEvents.IRON_GOLEM_REPAIR, SoundSource.NEUTRAL,
                            1f, 1f + (level.getRandom().nextFloat() - level.getRandom().nextFloat()) * 0.2f);
                    guard.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
                    LifeState.save();
                }
            }
        }
        MENDER.keySet().retainAll(live);
    }
}
