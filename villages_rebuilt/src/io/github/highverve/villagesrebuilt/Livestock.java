package io.github.highverve.villagesrebuilt;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.neoforged.neoforge.event.entity.living.BabyEntitySpawnEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;

/**
 * The village's own animals: the ones it bought (brought to the livestock pen) carry an unseen mark, and so do their
 * young. Where the Animal Abuse law stands, striking one in sight of a villager or guard is a warning (then fines),
 * and killing one is a fine.
 */
final class Livestock {
    /** On a village animal: the key of the village it belongs to. */
    static final String TAG = "villages_rebuilt:livestock";

    /** When each player was last dealt with, so one swing (or a sweep) is one offense. */
    private static final Map<UUID, Long> LAST = new HashMap<>();

    private Livestock() {
    }

    static void clear() {
        LAST.clear();
    }

    /**
     * Marks an animal the village bought as its own. It never despawns (with a mod such as Respawning Animals, wild
     * animals wander off when no one's near; the village's own stay put).
     */
    static void mark(ServerLevel level, BlockPos bell, Mob m) {
        m.getPersistentData().putString(TAG, Builds.vkey(level, Crimes.main(level, bell)));
        m.setPersistenceRequired();
    }

    static boolean village(Entity e) {
        return e != null && e.getPersistentData().contains(TAG);
    }

    /**
     * Under the law here: the village's own animals, and in one of the world's own villages (whose animals came with
     * it) any unowned animal within its bounds, unless the village counts its kind a pest.
     */
    /**
     * An animal that went for a player first (hunting them, angry at them, or it struck them lately) can be fought
     * off: that's no crime. A modded snake that breeds is livestock to the law until it bites.
     */
    private static boolean selfDefence(LivingEntity a, ServerPlayer p) {
        if (a instanceof net.minecraft.world.entity.monster.Enemy) {
            return true;
        }
        if (a instanceof net.minecraft.world.entity.Mob m && m.getTarget() instanceof net.minecraft.world.entity.player.Player) {
            return true;
        }
        if (a instanceof net.minecraft.world.entity.NeutralMob nm && nm.isAngryAt(p)) {
            return true;
        }
        if (p.getLastHurtByMob() == a && p.tickCount - p.getLastHurtByMobTimestamp() < 600) {
            return true;
        }
        return a.getLastHurtMob() instanceof net.minecraft.world.entity.player.Player && a.tickCount - a.getLastHurtMobTimestamp() < 600;
    }

    /**
     * For Jade: the village an animal belongs to (its own livestock, or in one of the world's own villages an unowned
     * animal within its bounds), or null.
     */
    static String ownerName(ServerLevel level, LivingEntity a) {
        String vk = a.getPersistentData().getString(TAG);
        if (!vk.isEmpty()) {
            BlockPos bell = Works.bellOf(level, vk);
            return bell == null ? null : Standing.placeName(level, bell);
        }
        if (!covered(level, a)) {
            return null;
        }
        BlockPos bell = Crimes.bell(level, a.blockPosition(), 96);
        return bell == null ? null : Standing.placeName(level, bell);
    }

    private static boolean covered(ServerLevel level, LivingEntity a) {
        if (village(a)) {
            return true;
        }
        if (!(a instanceof net.minecraft.world.entity.animal.Animal an) || Targets.spared(an)) {
            return false;
        }
        BlockPos bell = Crimes.bell(level, a.blockPosition(), 96);
        if (bell == null) {
            return false;
        }
        BlockPos main = Crimes.main(level, bell);
        int r = Targets.bounds(level, main);
        return Hoard.worldVillage(level, main) && a.distanceToSqr(main.getX(), a.getY(), main.getZ()) < (double) r * r
                && !Targets.targeted(level, an);
    }

    /**
     * An animal the law here covers stays: when something (a mod such as Respawning Animals) would have it despawn,
     * it's kept for good instead. Asked only at that moment, so the village lookup costs nothing otherwise.
     */
    static void onDespawn(net.neoforged.neoforge.event.entity.living.MobDespawnEvent e) {
        if (e.getResult() != net.neoforged.neoforge.event.entity.living.MobDespawnEvent.Result.ALLOW
                || !(e.getEntity() instanceof net.minecraft.world.entity.animal.Animal a)
                || !(a.level() instanceof ServerLevel level)) {
            return;
        }
        if (!covered(level, a)) {
            return;
        }
        if (!village(a) && wildKept(level, a) >= WILD_KEPT) {
            return; // the village has wild animals enough: this one may go
        }
        a.setPersistenceRequired();
        e.setResult(net.neoforged.neoforge.event.entity.living.MobDespawnEvent.Result.DENY);
    }

    /**
     * How many wild animals one of the world's villages keeps from despawning. Without a cap, a mod that keeps
     * spawning animals (Respawning Animals) fills a village whose chunks stay loaded: each one wandering in stayed.
     */
    private static final int WILD_KEPT = 16;

    /** A wild animal the village keeps (not its own livestock, nobody's pet, not named or on a lead). */
    private static boolean wild(net.minecraft.world.entity.animal.Animal a) {
        return a.isAlive() && a.isPersistenceRequired() && !village(a) && !a.hasCustomName() && !a.isLeashed()
                && !(a instanceof net.minecraft.world.entity.TamableAnimal t && t.isTame())
                && !(a instanceof net.minecraft.world.entity.animal.horse.AbstractHorse h && h.isTamed());
    }

    private static List<net.minecraft.world.entity.animal.Animal> wildNear(ServerLevel level, BlockPos main) {
        int r = Targets.bounds(level, main);
        return level.getEntitiesOfClass(net.minecraft.world.entity.animal.Animal.class,
                new net.minecraft.world.phys.AABB(main).inflate(r, 48, r),
                a -> wild(a) && a.distanceToSqr(main.getX(), a.getY(), main.getZ()) < (double) r * r);
    }

    private static int wildKept(ServerLevel level, net.minecraft.world.entity.animal.Animal a) {
        BlockPos bell = Crimes.bell(level, a.blockPosition(), 96);
        return bell == null ? 0 : wildNear(level, Crimes.main(level, bell)).size();
    }

    private static java.lang.reflect.Field persistence;

    /**
     * Every minute, for the world's villages players are near: wild animals kept past the cap (those furthest from the
     * bell) are let go again, so they despawn as wild animals do once nobody's near.
     */
    static void tick(net.minecraft.server.MinecraftServer srv) {
        if (srv.getTickCount() % 1200 != 611) {
            return;
        }
        java.util.Set<String> done = new java.util.HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 160);
            if (bell == null) {
                continue;
            }
            BlockPos main = Crimes.main(level, bell);
            if (!done.add(Builds.vkey(level, main)) || !Hoard.worldVillage(level, main)) {
                continue;
            }
            List<net.minecraft.world.entity.animal.Animal> wild = new java.util.ArrayList<>(wildNear(level, main));
            if (wild.size() <= WILD_KEPT) {
                continue;
            }
            wild.sort(java.util.Comparator.comparingDouble(a -> a.distanceToSqr(main.getX(), a.getY(), main.getZ())));
            int freed = 0;
            try {
                if (persistence == null) {
                    persistence = net.minecraft.world.entity.Mob.class.getDeclaredField("persistenceRequired");
                    persistence.setAccessible(true);
                }
                for (int i = WILD_KEPT; i < wild.size(); i++) {
                    persistence.setBoolean(wild.get(i), false);
                    freed++;
                }
            } catch (ReflectiveOperationException | RuntimeException ex) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] can't let wild animals go: {}", ex.toString());
                return;
            }
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} let {} wild animals go (keeping {})",
                    Standing.placeName(level, main), freed, WILD_KEPT);
        }
    }

    /** The young of a village animal belong to the village too. */
    static void onBaby(BabyEntitySpawnEvent e) {
        if (e.getChild() == null) {
            return;
        }
        Mob from = village(e.getParentA()) ? e.getParentA() : village(e.getParentB()) ? e.getParentB() : null;
        if (from != null) {
            e.getChild().getPersistentData().putString(TAG, from.getPersistentData().getString(TAG));
            if (e.getChild() instanceof Mob child) {
                child.setPersistenceRequired();
            }
        }
    }

    /**
     * The first blow at a village's animal (each village, once a day) is held back, with a word on whose it is and
     * the law: it does no harm and isn't an offense. Not for an animal that went for the player first (a snake that
     * bites): that fight is theirs from the start. A sweep that hits several at once is held back for all of them.
     */
    static void onIncoming(net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent e) {
        LivingEntity a = e.getEntity();
        if (!(a.level() instanceof ServerLevel level) || !(e.getSource().getEntity() instanceof ServerPlayer p)
                || Crimes.exempt(p) || !LifeSettings.get().fines
                || selfDefence(a, p) || !covered(level, a)) {
            return;
        }
        BlockPos bell = Crimes.bell(level, a.blockPosition(), 96);
        if (bell == null || Laws.of(level, bell).animals == 0) {
            return;
        }
        String vk = Builds.vkey(level, bell);
        net.minecraft.nbt.CompoundTag told = p.getPersistentData().getCompound(HEADS_UP);
        long now = level.getGameTime(), at = told.getLong(vk);
        if (told.contains(vk) && now != at && now - at < 24000 && now > at) {
            return; // told already today: this one counts
        }
        e.setCanceled(true);
        if (told.contains(vk) && now == at) {
            return; // the same swing, sweeping another
        }
        told.putLong(vk, now);
        p.getPersistentData().put(HEADS_UP, told);
        String place = Standing.placeName(level, bell);
        String whose = (place.equals("the village") ? "the village's " : place + "'s ")
                + a.getType().getDescription().getString().toLowerCase(Locale.ROOT);
        Works.say(p, "That's " + (a.hasCustomName() ? a.getName().getString() + ", " + whose : whose)
                + ". Striking the village's animals is against the law here.", ChatFormatting.YELLOW);
    }

    /** On a player: village key -> when they were last stopped at a village animal. */
    private static final String HEADS_UP = "villages_rebuilt:animal_heads_up";

    static void onHurt(LivingDamageEvent.Post e) {
        LivingEntity a = e.getEntity();
        if (a.isDeadOrDying() || !(a.level() instanceof ServerLevel level)
                || !(e.getSource().getEntity() instanceof ServerPlayer p) || !covered(level, a)) {
            return; // a killing blow is dealt with in onDeath
        }
        offense(level, a, p, false);
    }

    static void onDeath(LivingDeathEvent e) {
        LivingEntity a = e.getEntity();
        if (a.level() instanceof ServerLevel level && e.getSource().getEntity() instanceof ServerPlayer p && covered(level, a)) {
            offense(level, a, p, true);
        }
    }

    private static void offense(ServerLevel level, LivingEntity a, ServerPlayer p, boolean killed) {
        if (Crimes.exempt(p) || !LifeSettings.get().fines || selfDefence(a, p)) {
            return;
        }
        BlockPos bell = Crimes.bell(level, a.blockPosition(), 96);
        if (bell == null) {
            return;
        }
        int law = Laws.of(level, bell).animals;
        if (law == 0 || !killed && level.getRaidAt(a.blockPosition()) != null) {
            return; // (in a raid, a stray blow is forgiven: killing one still counts)
        }
        long now = level.getGameTime();
        Long last = LAST.get(p.getUUID());
        if (!killed && last != null && now - last < 40) {
            return;
        }
        // someone has to see it: a villager or guard close by with the player in view
        Mob witness = null;
        for (Mob m : level.getEntitiesOfClass(Mob.class, a.getBoundingBox().inflate(16, 8, 16),
                m -> m.isAlive() && !m.isSleeping() && (m instanceof AbstractVillager || GuardCompat.isGuard(m))
                        && m.hasLineOfSight(p))) {
            if (witness == null || m.distanceToSqr(p) < witness.distanceToSqr(p)) {
                witness = m;
            }
        }
        if (witness == null) {
            return;
        }
        LAST.put(p.getUUID(), now);
        String what = a.getName().getString();
        String kind = a.hasCustomName() ? what : "the village's " + a.getType().getDescription().getString().toLowerCase(Locale.ROOT);
        Regard.adjust(witness, p, killed ? -4 : -2);
        LifeSettings cfg = LifeSettings.get();
        // the first blow, where the law gives a warning (and none in the last day): a warning on the record
        Long warned = p.getPersistentData().contains("villages_rebuilt:animal_warned")
                ? p.getPersistentData().getLong("villages_rebuilt:animal_warned") : null;
        if (!killed && law == 1 && (warned == null || now - warned > 24000 || now < warned)) {
            p.getPersistentData().putLong("villages_rebuilt:animal_warned", now);
            Crimes.warn(level, a.blockPosition(), p, "striking " + kind);
            Works.say(p, "Animal abuse: striking " + kind + " is against the law here. A warning on your record;"
                    + " next time it's a fine.", ChatFormatting.YELLOW);
        } else {
            int base = killed ? cfg.animalKillFine : cfg.animalAbuseFine;
            int fine = Laws.fine(level, bell, base);
            Crimes.add(level, a.blockPosition(), p, base, (killed ? "killing " : "striking ") + kind, false, false);
            Works.say(p, "Animal abuse: " + (killed ? "killing " : "striking ") + kind + ", a fine of " + fine
                    + (fine == 1 ? " emerald." : " emeralds."), ChatFormatting.RED);
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} {} {} (seen by {})", p.getName().getString(), killed ? "killed" : "struck",
                kind, witness.getName().getString());
    }
}
