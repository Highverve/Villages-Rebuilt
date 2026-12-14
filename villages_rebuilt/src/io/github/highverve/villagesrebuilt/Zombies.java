package io.github.highverve.villagesrebuilt;

import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.monster.ZombieVillager;
import net.minecraft.world.entity.npc.Villager;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingConversionEvent;

/**
 * Villagers turned into zombie villagers stay who they were. Minecraft gives the zombie (and the villager cured from
 * it) a new UUID, but everything the village knows of someone (family, titles, home, Village Voices' memories) is kept
 * by their UUID: so the zombie is tagged with the villager's, and the villager cured from it is given it back before
 * they're in the world. Their name carries over by itself.
 */
final class Zombies {
    private Zombies() {
    }

    /** On a zombie villager: the villager they were (UUID), and the day they turned. */
    static final String WAS = "villages_rebuilt:was", TURNED_DAY = "villages_rebuilt:turned";
    /** On a zombie villager that was a standing guard: cured, they take up arms again. */
    static final String WAS_GUARD = "villages_rebuilt:was_guard";
    /** Cured guards waiting a tick (to be in the world) to take up arms again. */
    private static final List<UUID> REARM = new java.util.ArrayList<>();
    private static final java.util.Map<UUID, ServerLevel> REARM_IN = new java.util.HashMap<>();

    /** A cured villager's story: the day they turned (-1 not known), the day they were cured, who cured them, in jail. */
    static final class Cure {
        long turned = -1, cured;
        String by = "";
        boolean jail;
    }

    // ---------------------------------------------------------------- a villager killed by a zombie may turn instead

    /** A death waited on: who, what it means, and where (a guard's turning may come with no event to say so). */
    private record Wait(UUID id, Runnable run, ServerLevel level, net.minecraft.world.phys.Vec3 at, String name, boolean named,
            boolean guard) {
    }

    private static final List<Wait> WAITING = new java.util.ArrayList<>();
    private static final java.util.Set<UUID> TURNED = new java.util.HashSet<>();

    /**
     * A villager killed by a zombie may yet turn into a zombie villager: Minecraft decides just after the death.
     * (Not on Easy or Peaceful, where they never turn.)
     */
    static boolean mayTurn(net.neoforged.neoforge.event.entity.living.LivingDeathEvent e) {
        // villagers, and guards (Guard Villagers turns them into zombie villagers too)
        return (e.getEntity() instanceof Villager || GuardCompat.isGuard(e.getEntity()))
                && e.getSource().getEntity() instanceof net.minecraft.world.entity.monster.Zombie
                && e.getEntity().level().getDifficulty().getId() >= 2;
    }

    /** What a death means (a funeral, a title falling vacant...): now, or for one who may turn, once it's clear they didn't. */
    static void unlessTurned(net.neoforged.neoforge.event.entity.living.LivingDeathEvent e, Runnable r) {
        if (mayTurn(e) && e.getEntity().level() instanceof ServerLevel lv) {
            WAITING.add(new Wait(e.getEntity().getUUID(), r, lv, e.getEntity().position(), e.getEntity().getName().getString(),
                    e.getEntity().hasCustomName(), GuardCompat.isGuard(e.getEntity())));
        } else {
            r.run();
        }
    }

    /** A death listener that waits to see whether a villager killed by a zombie turned into one instead. */
    static java.util.function.Consumer<net.neoforged.neoforge.event.entity.living.LivingDeathEvent> deferred(
            java.util.function.Consumer<net.neoforged.neoforge.event.entity.living.LivingDeathEvent> h) {
        return e -> unlessTurned(e, () -> h.accept(e));
    }

    /** End of each tick: the deaths waited on are dealt with, unless the villager turned. */
    static void tick() {
        rearm();
        if (WAITING.isEmpty()) {
            TURNED.clear();
            return;
        }
        List<Wait> now = new java.util.ArrayList<>(WAITING);
        WAITING.clear();
        for (Wait w : now) {
            if (TURNED.contains(w.id())) {
                continue;
            }
            ZombieVillager z = fresh(w);
            if (z != null) {
                turned(w.level(), w.id(), z, w.name(), w.named(), w.at(), w.guard()); // a guard turned: no event says so
                continue;
            }
            try {
                w.run().run();
            } catch (RuntimeException ex) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] A death couldn't be dealt with: {}", ex.toString());
            }
        }
        TURNED.clear();
    }

    /** A zombie villager that came into being just now where this one died: what they turned into. */
    private static ZombieVillager fresh(Wait w) {
        for (ZombieVillager z : w.level().getEntitiesOfClass(ZombieVillager.class,
                new net.minecraft.world.phys.AABB(w.at(), w.at()).inflate(2), z -> z.tickCount <= 3 && !z.getPersistentData().contains(WAS))) {
            return z;
        }
        return null;
    }

    /** Someone turned into a zombie villager: the zombie keeps who they were, and those near hear of it. */
    private static void turned(ServerLevel level, UUID was, ZombieVillager z, String name, boolean named, net.minecraft.world.phys.Vec3 at,
            boolean guard) {
        z.getPersistentData().putString(WAS, was.toString());
        if (guard) {
            z.getPersistentData().putBoolean(WAS_GUARD, true);
        }
        z.getPersistentData().putLong(TURNED_DAY, Calendar.day(level));
        z.setPersistenceRequired(); // they don't wander off and vanish: a cleric may yet bring them back
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} was turned into a zombie villager at {}", name,
                net.minecraft.core.BlockPos.containing(at).toShortString());
        if (named) {
            for (ServerPlayer p : level.players()) {
                if (p.distanceToSqr(at) < 64 * 64) {
                    Works.say(p, "**" + Msg.g(name) + " has been turned into a zombie villager.** ~~If the guards catch"
                            + " them, the village's " + Msg.CLERIC + " can cure them.~~", ChatFormatting.GOLD);
                }
            }
        }
    }

    /** A cured guard's zombie gear, into their village's Armory (or at their feet if it's full or there's none). */
    private static void stowGear(ServerLevel level, ZombieVillager z) {
        net.minecraft.core.BlockPos near = Crimes.bell(level, z.blockPosition(), 96);
        Storehouse.Box box = near == null ? null : Armory.box(level, Crimes.main(level, near));
        for (net.minecraft.world.entity.EquipmentSlot slot : net.minecraft.world.entity.EquipmentSlot.values()) {
            net.minecraft.world.item.ItemStack s = z.getItemBySlot(slot);
            if (s.isEmpty() || dropped(level, z, s)) {
                continue; // nothing there, or Minecraft has dropped it already
            }
            net.minecraft.world.item.ItemStack c = s.copy();
            z.setItemSlot(slot, net.minecraft.world.item.ItemStack.EMPTY);
            if (box != null && box.canAddItem(c)) {
                box.addItem(c);
            } else {
                z.spawnAtLocation(c);
            }
        }
    }

    /** Is this stack lying where the zombie stands, dropped just now? */
    private static boolean dropped(ServerLevel level, ZombieVillager z, net.minecraft.world.item.ItemStack s) {
        for (net.minecraft.world.entity.item.ItemEntity ie : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                z.getBoundingBox().inflate(2), ie -> ie.getAge() <= 1)) {
            if (net.minecraft.world.item.ItemStack.isSameItemSameComponents(ie.getItem(), s)) {
                return true;
            }
        }
        return false;
    }

    /** Cured guards back to their post: a guard again, with the Armory's best weapon (and its armour, in time). */
    private static void rearm() {
        if (REARM.isEmpty()) {
            return;
        }
        List<UUID> now = new java.util.ArrayList<>(REARM);
        REARM.clear();
        for (UUID id : now) {
            ServerLevel level = REARM_IN.remove(id);
            if (level == null || !(level.getEntity(id) instanceof Villager v) || !v.isAlive()) {
                continue;
            }
            net.minecraft.core.BlockPos near = Crimes.bell(level, v.blockPosition(), 96);
            net.minecraft.world.item.ItemStack weapon = near == null ? net.minecraft.world.item.ItemStack.EMPTY
                    : Armory.takeWeapon(level, Crimes.main(level, near));
            String name = v.getName().getString();
            Guards.convert(v, weapon, List.of(), null);
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} was cured and is a guard again", name);
        }
    }

    /** A former villager of some village (not one that was always a zombie). */
    static boolean former(net.minecraft.world.entity.Entity e) {
        return e instanceof ZombieVillager && e.getPersistentData().contains(WAS);
    }

    static UUID was(net.minecraft.world.entity.Entity e) {
        try {
            return UUID.fromString(e.getPersistentData().getString(WAS));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static void onConverted(LivingConversionEvent.Post e) {
        if (!(e.getEntity().level() instanceof ServerLevel level)) {
            return;
        }
        if ((e.getEntity() instanceof Villager || GuardCompat.isGuard(e.getEntity())) && e.getOutcome() instanceof ZombieVillager z) {
            var v = e.getEntity();
            TURNED.add(v.getUUID()); // not a death after all
            turned(level, v.getUUID(), z, v.getName().getString(), v.hasCustomName(), v.position(), GuardCompat.isGuard(v));
        } else if (e.getEntity() instanceof ZombieVillager z && e.getOutcome() instanceof Villager v) {
            v.getPersistentData().remove(WAS);
            Cure c = new Cure();
            c.turned = z.getPersistentData().contains(TURNED_DAY) ? z.getPersistentData().getLong(TURNED_DAY) : -1;
            c.cured = Calendar.day(level);
            String by = Jails.cured(level, z, v);
            c.jail = by != null;
            c.by = by == null ? "" : by;
            LifeState.data.cures.put(v.getUUID().toString(), c);
            Events.notDead(level, v.getName().getString()); // a funeral held for them already (from before this was caught)
            if (z.getPersistentData().getBoolean(WAS_GUARD)) {
                stowGear(level, z); // the zombie's gear goes to the Armory; cured, they take up arms again
                REARM.add(v.getUUID());
                REARM_IN.put(v.getUUID(), level);
            }
            LifeState.save();
        }
    }

    /** For the AI: a villager cured not long ago remembers having been a zombie. */
    static String status(net.minecraft.world.entity.Mob mob, net.minecraft.world.entity.player.Player p) {
        if (!(mob instanceof Villager) || !(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        Cure c = LifeState.data.cures.get(mob.getUUID().toString());
        if (c == null) {
            return "";
        }
        long ago = Calendar.day(level) - c.cured;
        if (ago > 30) {
            return "";
        }
        String when = ago <= 0 ? "Earlier today" : ago == 1 ? "Yesterday" : ago + " days ago";
        long days = c.turned < 0 ? -1 : c.cured - c.turned;
        String cleric = Msg.local(Msg.CLERIC).toLowerCase(java.util.Locale.ROOT);
        StringBuilder sb = new StringBuilder("A zombie attacked you and turned you into a zombie villager")
                .append(days == 1 ? " for a day" : days > 1 ? " for " + days + " days" : "").append(". ");
        if (c.jail) {
            sb.append("The guards caught you and locked you in the village jail, where ")
                    .append(c.by.isEmpty() ? "the village's " + cleric : c.by + ", the village's " + cleric)
                    .append(", cured you with a splash of weakness and a golden apple. ");
        } else {
            sb.append("Someone cured you with a splash of weakness and a golden apple. ");
        }
        sb.append(when).append(" you became yourself again. You remember being a zombie only dimly, like a fever dream;"
                + " it shook you, and you're grateful to be alive. You did NOT die.");
        return sb.toString();
    }

    /** The villager cured from a former villager joins the world as who they were (their old UUID). */
    static void onJoin(EntityJoinLevelEvent e) {
        if (e.getLevel().isClientSide() || e.loadedFromDisk() || !(e.getEntity() instanceof Villager v)
                || !(e.getLevel() instanceof ServerLevel level)) {
            return;
        }
        List<ZombieVillager> near = level.getEntitiesOfClass(ZombieVillager.class, v.getBoundingBox().inflate(0.6),
                z -> z.isAlive() && !z.isRemoved() && z.distanceToSqr(v) < 0.01 && former(z));
        if (near.isEmpty()) {
            return;
        }
        UUID was = was(near.get(0));
        if (was == null || was.equals(v.getUUID()) || level.getEntity(was) != null) {
            return;
        }
        v.setUUID(was);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} was cured: back as who they were", v.getName().getString());
    }
}
