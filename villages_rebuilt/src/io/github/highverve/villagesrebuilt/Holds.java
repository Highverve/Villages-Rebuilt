package io.github.highverve.villagesrebuilt;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;

/**
 * Keeps a mob standing still and looking at someone while it talks. Uses a transient movement modifier, so nothing
 * is ever written to the save. Mobs on an order (following, guiding) only turn their head.
 */
final class Holds {
    private static final ResourceLocation MOD_ID = ResourceLocation.fromNamespaceAndPath(VillagesRebuilt.MODID, "talking");
    private static final AttributeModifier STILL = new AttributeModifier(MOD_ID, -1.0,
            AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);

    private record Hold(UUID target, long until) {
    }

    private static final Map<UUID, Hold> HOLDS = new ConcurrentHashMap<>();
    /** Where each held mob stood when the hold began: bumped off it (another villager shoving by), they step back. */
    private static final Map<UUID, net.minecraft.world.phys.Vec3> SPOT = new ConcurrentHashMap<>();

    private Holds() {
    }

    static void hold(MinecraftServer srv, UUID mob, UUID target, int ticks) {
        // a shorter hold doesn't cut a longer one short (a talk box open, and a quick line said)
        HOLDS.merge(mob, new Hold(target, srv.overworld().getGameTime() + ticks),
                (old, now) -> old.target().equals(now.target()) && old.until() > now.until() ? old : now);
    }

    static void release(MinecraftServer srv, UUID mob) {
        HOLDS.remove(mob);
        SPOT.remove(mob);
        if (LifeState.find(srv, mob) instanceof Mob m) {
            unfreeze(m);
        }
    }

    static void tick(MinecraftServer srv) {
        if (HOLDS.isEmpty()) {
            return;
        }
        long now = srv.overworld().getGameTime();
        Iterator<Map.Entry<UUID, Hold>> it = HOLDS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Hold> en = it.next();
            Entity me = LifeState.find(srv, en.getKey());
            Entity target = LifeState.find(srv, en.getValue().target());
            boolean done = now > en.getValue().until() || !(me instanceof Mob mob) || !mob.isAlive()
                    || target == null || !target.isAlive() || target.level() != me.level()
                    || mob.distanceToSqr(target) > 24 * 24 || mob.hurtTime > 0;
            if (done) {
                if (me instanceof Mob mob) {
                    unfreeze(mob);
                }
                SPOT.remove(en.getKey());
                it.remove();
                continue;
            }
            Mob mob = (Mob) me;
            mob.getLookControl().setLookAt(target, 30f, 30f);
            if (Orders.moving(mob.getUUID()) || Summons.active(mob.getUUID()) || Kids.active(mob.getUUID())
                    || Escort.active(mob.getUUID())) {
                unfreeze(mob);
                continue;
            }
            AttributeInstance speed = mob.getAttribute(Attributes.MOVEMENT_SPEED);
            if (speed != null && !speed.hasModifier(MOD_ID)) {
                speed.addTransientModifier(STILL);
            }
            mob.getNavigation().stop();
            if (mob instanceof Villager v) {
                v.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                v.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new EntityTracker(target, true));
            }
            mob.setYBodyRot(mob.getYHeadRot());
            stepBack(mob);
        }
    }

    /** Back toward where they stood, a little each tick, after a bump; knocked well away, they stand where they are. */
    private static void stepBack(Mob mob) {
        var pos = mob.position();
        var spot = SPOT.computeIfAbsent(mob.getUUID(), k -> pos);
        double dx = spot.x - pos.x, dz = spot.z - pos.z, d = Math.sqrt(dx * dx + dz * dz);
        if (d > 3 || Math.abs(spot.y - pos.y) > 1.2) {
            SPOT.put(mob.getUUID(), pos);
            return;
        }
        if (d < 0.25 || !mob.onGround()) {
            return;
        }
        double v = Math.min(0.1, d * 0.2);
        var dm = mob.getDeltaMovement();
        mob.setDeltaMovement(dx / d * v, dm.y, dz / d * v);
    }

    static void clear() {
        SPOT.clear();
        HOLDS.clear();
    }

    static void unfreeze(Mob mob) {
        AttributeInstance speed = mob.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed != null) {
            speed.removeModifier(MOD_ID);
        }
    }
}
