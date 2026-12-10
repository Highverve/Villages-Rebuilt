package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * When a village is short of guards, a jobless villager picks up a weapon lying around (a fallen guard's, say) and
 * becomes a guard. With no guards left at all, one may volunteer on their own now and then.
 */
final class Guards {
    private record Fetch(UUID item, long until) {
    }

    private static final Map<UUID, Fetch> FETCHING = new HashMap<>();

    private Guards() {
    }

    static void clear() {
        FETCHING.clear();
    }

    static void tick(MinecraftServer srv) {
        LifeSettings cfg = LifeSettings.get();
        if (!cfg.guardRecruitment || GuardCompat.type() == null) {
            return;
        }
        tickFetching(srv);
        if (srv.getTickCount() % 200 != 0) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            int r = cfg.villageRadius;
            List<Villager> villagers = level.getEntitiesOfClass(Villager.class, p.getBoundingBox().inflate(r, 32, r),
                    Villager::isAlive);
            if (villagers.size() < 3) {
                continue;
            }
            int guards = level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(r + 32, 40, r + 32),
                    m -> m.isAlive() && GuardCompat.isGuard(m)).size();
            int wanted = Math.max(cfg.minGuards, villagers.size() / cfg.villagersPerGuard);
            if (guards + FETCHING.size() >= wanted) {
                continue;
            }
            // a weapon lying on the ground, and a jobless villager near it
            List<ItemEntity> weapons = level.getEntitiesOfClass(ItemEntity.class, p.getBoundingBox().inflate(r, 24, r),
                    ie -> ie.isAlive() && ie.getAge() > 100 && usable(ie.getItem())
                            && FETCHING.values().stream().noneMatch(f -> f.item().equals(ie.getUUID())));
            boolean started = false;
            for (ItemEntity ie : weapons) {
                Villager v = villagers.stream()
                        .filter(x -> !x.isBaby() && !x.isSleeping() && mayEnlist(x) && !Orders.has(x.getUUID())
                                && !FETCHING.containsKey(x.getUUID()) && x.distanceTo(ie) < 24)
                        .min(Comparator.comparingDouble(x -> x.distanceToSqr(ie))).orElse(null);
                if (v != null) {
                    FETCHING.put(v.getUUID(), new Fetch(ie.getUUID(), level.getGameTime() + 20 * 60));
                    started = true;
                    break;
                }
            }
            if (!started && guards == 0 && cfg.volunteerWhenNoGuards && villagers.size() >= 4) {
                long now = level.getGameTime();
                if (LifeState.data.nextVolunteerTime < 0) {
                    LifeState.data.nextVolunteerTime = now + 24000L + level.getRandom().nextInt(24000);
                    LifeState.save();
                } else if (now >= LifeState.data.nextVolunteerTime) {
                    Villager v = villagers.stream().filter(x -> !x.isBaby() && !x.isSleeping() && mayEnlist(x)
                            && !Orders.has(x.getUUID())).findAny().orElse(null);
                    if (v != null) {
                        Item w = BuiltInRegistries.ITEM.get(ResourceLocation.parse(cfg.volunteerWeapon));
                        convert(v, new ItemStack(w == Items.AIR ? Items.IRON_SWORD : w), List.of(), p);
                        LifeState.data.nextVolunteerTime = now + 24000L + level.getRandom().nextInt(24000);
                        LifeState.save();
                    }
                }
            }
        }
    }

    /** A jobless villager with no office: the Elder and title-holders (the Advisor too) never take up arms. */
    static boolean mayEnlist(Villager v) {
        return Gifts.jobless(v) && Elder.elderOf(v) == null && Roles.titleOf(v) == null;
    }

    private static boolean usable(ItemStack s) {
        return s.is(Gifts.GUARD_CONVERT) || Gifts.weapon(s) && !(s.getItem() instanceof ArmorItem);
    }

    private static void tickFetching(MinecraftServer srv) {
        if (FETCHING.isEmpty() || srv.getTickCount() % 10 != 0) {
            return;
        }
        var it = FETCHING.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            Entity ve = LifeState.find(srv, en.getKey());
            Entity ie = LifeState.find(srv, en.getValue().item());
            if (!(ve instanceof Villager v) || !v.isAlive() || !(ie instanceof ItemEntity item) || !item.isAlive()
                    || ve.level() != ie.level() || v.level().getGameTime() > en.getValue().until() || !mayEnlist(v)) {
                it.remove();
                continue;
            }
            if (v.distanceTo(item) > 1.8) {
                v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(item.blockPosition(), 0.6f, 0));
                continue;
            }
            it.remove();
            ItemStack weapon = item.getItem().split(1);
            if (item.getItem().isEmpty()) {
                item.discard();
            }
            // armor from the same fallen guard, lying close by
            List<ItemStack> armor = new ArrayList<>();
            for (ItemEntity a : v.level().getEntitiesOfClass(ItemEntity.class, v.getBoundingBox().inflate(4),
                    a -> a.isAlive() && a.getItem().getItem() instanceof ArmorItem)) {
                armor.add(a.getItem().copy());
                a.discard();
            }
            ServerPlayer near = (ServerPlayer) v.level().getNearestPlayer(v, 64);
            convert(v, weapon, armor, near);
        }
    }

    /** Turns a villager into a guard holding {@code weapon}, keeping their name, look and what they were given. */
    static void convert(Villager v, ItemStack weapon, List<ItemStack> armor, ServerPlayer witness) {
        var type = GuardCompat.type();
        if (type == null || !(v.level() instanceof ServerLevel level)) {
            return;
        }
        Entity e = type.create(level);
        if (!(e instanceof Mob guard)) {
            return;
        }
        guard.copyPosition(v);
        guard.setItemSlot(EquipmentSlot.MAINHAND, weapon);
        for (ItemStack a : armor) {
            EquipmentSlot slot = guard.getEquipmentSlotForItem(a);
            if (guard.getItemBySlot(slot).isEmpty()) {
                guard.setItemSlot(slot, a);
            } else {
                Gifts.drop(v, a, null);
            }
        }
        GuardCompat.setVariant(guard, v.getVillagerData().getType().toString());
        guard.setPersistenceRequired();
        if (v.hasCustomName()) {
            guard.setCustomName(v.getCustomName());
            guard.setCustomNameVisible(v.isCustomNameVisible());
        }
        // carry over how they feel about people, and hand back anything they were keeping
        if (v.getPersistentData().contains("villages_rebuilt:regard")) {
            guard.getPersistentData().put("villages_rebuilt:regard", v.getPersistentData().getCompound("villages_rebuilt:regard").copy());
        }
        for (Gifts.Kept k : Gifts.stored(v)) {
            Gifts.drop(v, k.stack(), witness);
        }
        v.getPersistentData().remove(Gifts.KEY);
        v.releasePoi(MemoryModuleType.HOME);
        v.releasePoi(MemoryModuleType.JOB_SITE);
        v.releasePoi(MemoryModuleType.POTENTIAL_JOB_SITE);
        v.releasePoi(MemoryModuleType.MEETING_POINT);
        level.addFreshEntity(guard);
        level.sendParticles(ParticleTypes.HAPPY_VILLAGER, v.getX(), v.getY() + 1, v.getZ(), 12, 0.4, 0.6, 0.4, 0);
        Elder.stepDown(v); // the guard is someone new to the game: the old record would wait days to notice
        v.discard();
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} took up arms as a guard", guard.getName().getString());
        VillagesRebuiltApi.fire(guard, witness, "volunteer", weapon.getHoverName().getString());
    }
}
