package io.github.highverve.villagesrebuilt;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.event.entity.player.PlayerWakeUpEvent;

/**
 * Own a house in a village (bought from the elder, or built from a builder's stake) and it's your home: you're a
 * resident there. Neighbors notice when you've been away for a few days.
 */
final class Homes {
    static final class Home {
        String dim;
        int x, y, z;
        String place;
        long since;
        long lastSeenDay;
        long lastNeighborDay = -1;
        int awayDays;
        long welcomeUntil;
        /** Set when the home came with a house they own (bought, or built from a stake), not just a bed slept in. */
        boolean owned;
    }

    private Homes() {
    }

    /**
     * The player's home: only a house they own in a village (bought from the elder, or built from a builder's stake).
     * Homes from older versions, set just by sleeping in a bed, count only if that bed is in a house they own.
     */
    static Home of(Player p) {
        Home h = LifeState.data.homes.get(p.getUUID().toString());
        if (h == null || h.owned) {
            return h;
        }
        String id = p.getUUID().toString();
        BlockPos at = new BlockPos(h.x, h.y, h.z);
        for (Houses.Deed d : LifeState.data.deeds) {
            if (d.owner.equals(id) && d.dim.equals(h.dim) && net.minecraft.world.level.levelgen.structure.BoundingBox
                    .fromCorners(new BlockPos(d.x0, d.y0, d.z0), new BlockPos(d.x1, d.y1, d.z1)).inflatedBy(2).isInside(at)) {
                h.owned = true;
                LifeState.save();
                return h;
            }
        }
        return null;
    }

    /** A house you bought or the village built for you: it's your home now, and you're a resident there. */
    static void claim(ServerPlayer p, ServerLevel level, BlockPos bed) {
        if (!LifeSettings.get().homes) {
            return;
        }
        long day = level.getDayTime() / 24000L;
        Home h = new Home();
        h.dim = level.dimension().location().toString();
        h.x = bed.getX();
        h.y = bed.getY();
        h.z = bed.getZ();
        h.place = WaystoneCompat.nameNear(level, bed.getX(), bed.getZ(), 128);
        h.since = day;
        h.lastSeenDay = day;
        h.owned = true;
        LifeState.data.homes.put(p.getUUID().toString(), h);
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} now lives in {} (bed at {})", p.getName().getString(),
                h.place == null ? "a village" : h.place, bed.toShortString());
        List<Villager> around = level.getEntitiesOfClass(Villager.class, new net.minecraft.world.phys.AABB(bed).inflate(64, 16, 64),
                Villager::isAlive);
        Mob first = around.stream().filter(v -> !v.isSleeping())
                .min((a, b) -> Double.compare(a.distanceToSqr(p), b.distanceToSqr(p))).orElse(null);
        for (Villager v : around) {
            VillagesRebuiltApi.fire(v, p, "neighbor_known", ""); // everyone in town learns who you are
        }
        if (first != null) {
            VillagesRebuiltApi.fire(first, p, "new_neighbor", "");
        }
    }

    /**
     * Sleeping no longer makes a home (owning a house does); in your own house it just keeps track of which bed you
     * use. No regard for it either: residency is earned with the house.
     */
    static void onWake(PlayerWakeUpEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !LifeSettings.get().homes || e.wakeImmediately()
                || p.getSleepTimer() < 90) {
            return;
        }
        BlockPos bed = p.getSleepingPos().orElse(p.blockPosition());
        Home h = of(p);
        if (h == null || !h.dim.equals(p.serverLevel().dimension().location().toString())
                || bed.distSqr(new BlockPos(h.x, h.y, h.z)) > 16 * 16) {
            return;
        }
        h.x = bed.getX();
        h.y = bed.getY();
        h.z = bed.getZ();
        LifeState.save();
    }

    /** Notices when you come home after a while away. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 200 != 0 || !LifeSettings.get().homes) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            Home h = of(p);
            if (h == null || !h.dim.equals(p.level().dimension().location().toString())
                    || p.blockPosition().distSqr(new BlockPos(h.x, h.y, h.z)) > 64 * 64) {
                continue;
            }
            long day = p.level().getDayTime() / 24000L;
            if (day - h.lastSeenDay >= 3) {
                h.awayDays = (int) (day - h.lastSeenDay);
                h.welcomeUntil = p.level().getGameTime() + 12000;
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} is home after {} days away", p.getName().getString(), h.awayDays);
            }
            if (h.lastSeenDay != day) {
                h.lastSeenDay = day;
                LifeState.save();
            }
        }
    }

    static boolean livesNear(Mob mob, Player p, double r) {
        Home h = of(p);
        return h != null && h.dim.equals(mob.level().dimension().location().toString())
                && mob.blockPosition().distSqr(new BlockPos(h.x, h.y, h.z)) < r * r;
    }

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().homes || !livesNear(mob, p, 72)) {
            return "";
        }
        Home h = of(p);
        String n = p.getName().getString();
        StringBuilder sb = new StringBuilder(n).append(" lives here in the village now");
        sb.append(livesNear(mob, p, 24) ? ", right near you: they're your neighbor." : "; they're one of the villagers' neighbors.");
        if (p.level().getGameTime() < h.welcomeUntil) {
            sb.append(" They've just come home after being away ").append(h.awayDays)
                    .append(" days; you noticed they were gone.");
        }
        return sb.toString();
    }
}
