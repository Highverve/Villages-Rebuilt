package io.github.highverve.villagesrebuilt;

import java.util.Comparator;
import java.util.List;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.npc.Villager;

/** Every day or two, two villagers in the village you're in have a child (up to a villager limit). */
final class Births {
    private Births() {
    }

    static void tick(MinecraftServer srv) {
        LifeSettings cfg = LifeSettings.get();
        if (!cfg.births || srv.getTickCount() % 200 != 0) {
            return;
        }
        if (told != null) {
            Villager a = told[0] instanceof Villager v ? v : null, b = told[1] instanceof Villager v ? v : null;
            Villager baby = told[2] instanceof Villager v ? v : null;
            ServerPlayer p = told[3] instanceof ServerPlayer sp ? sp : null;
            told = null;
            if (a != null && a.isAlive() && b != null && baby != null && p != null && !p.hasDisconnected()) {
                String g = Gender.of(baby);
                String kid = (g == null ? "a baby" : g.equals("f") ? "a baby girl" : "a baby boy")
                        + (baby.hasCustomName() ? " named " + baby.getName().getString() : "");
                VillagesRebuiltApi.fire(a, p, "baby", b.getName().getString() + "|" + kid);
            }
        }
        long now = srv.overworld().getGameTime();
        if (LifeState.data.nextBirthTime < 0) {
            schedule(srv, now);
            return;
        }
        if (now < LifeState.data.nextBirthTime) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            int r = cfg.villageRadius;
            List<Villager> all = level.getEntitiesOfClass(Villager.class, p.getBoundingBox().inflate(r, 32, r),
                    Villager::isAlive);
            if (all.size() >= cfg.maxVillagers) {
                continue;
            }
            List<Villager> adults = all.stream().filter(v -> !v.isBaby() && !Orders.has(v.getUUID())).toList();
            if (adults.size() < 2) {
                continue;
            }
            Villager a = adults.get(level.getRandom().nextInt(adults.size()));
            Villager b = adults.stream().filter(v -> v != a && v.distanceTo(a) < 24 && Gender.couple(a, v))
                    .min(Comparator.comparingDouble(v -> v.distanceToSqr(a))).orElse(null);
            if (b == null) {
                continue;
            }
            Villager baby = a.getBreedOffspring(level, b);
            if (baby == null) {
                continue;
            }
            baby.setAge(-24000);
            baby.moveTo(a.getX(), a.getY(), a.getZ(), 0f, 0f);
            level.addFreshEntityWithPassengers(baby);
            Family.record(a, b, baby);
            level.broadcastEntityEvent(a, (byte) 12);
            level.broadcastEntityEvent(b, (byte) 12);
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} and {} had a child", a.getName().getString(), b.getName().getString());
            told = new Object[] {a, b, baby, p}; // told at the next look, once the baby has its name
            schedule(srv, now);
            return;
        }
        // nobody's in a village that has room: try again in a little while
        LifeState.data.nextBirthTime = now + 2400;
    }

    /** A birth waiting to be told: parent, partner, baby, player. */
    private static Object[] told;

    private static void schedule(MinecraftServer srv, long now) {
        LifeSettings cfg = LifeSettings.get();
        double days = cfg.birthMinDays + srv.overworld().getRandom().nextDouble() * (cfg.birthMaxDays - cfg.birthMinDays);
        LifeState.data.nextBirthTime = now + (long) (days * 24000);
        LifeState.save();
    }
}
