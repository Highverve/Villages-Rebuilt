package io.github.highverve.villagesrebuilt;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

/**
 * The night levy: on a night when monsters come into the village, villagers take up swords from the Armory beside the
 * guards (a fifth of the village, more the more monsters there are, up to half; none once the Armory has no swords). At dawn, once it's quiet again (or by mid
 * morning regardless), each lays the sword down and is again exactly who they were: same villager, same trade,
 * home, family and friends.
 */
final class Militia {
    /** On a levied guard: the villager it was, saved whole. */
    static final String KEY = "villages_rebuilt:levy";

    private Militia() {
    }

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 200 != 40 || GuardCompat.type() == null) {
            return;
        }
        LifeSettings cfg = LifeSettings.get();
        Set<String> seen = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 64);
            if (bell == null || !seen.add(level.dimension().location() + " " + bell.toShortString())) {
                continue;
            }
            AABB area = new AABB(bell).inflate(64, 24, 64);
            List<Mob> levy = level.getEntitiesOfClass(Mob.class, area,
                    m -> m.isAlive() && m.getPersistentData().contains(KEY));
            long tod = level.getDayTime() % 24000L;
            int monsters = level.getEntitiesOfClass(Monster.class, new AABB(bell).inflate(48, 20, 48),
                    m -> m.isAlive() && !(m instanceof EnderMan)).size();
            boolean night = tod >= 13000 && tod < 23500;
            if (!night) {
                if (!levy.isEmpty() && tod < 13000 && (monsters <= 1 || tod >= 3000)) {
                    for (Mob g : levy) {
                        standDown(level, g, bell);
                    }
                }
                continue;
            }
            if (!cfg.nightLevy || monsters < 3) {
                continue;
            }
            List<Villager> folk = level.getEntitiesOfClass(Villager.class, area, Villager::isAlive);
            int guards = level.getEntitiesOfClass(Mob.class, area, m -> m.isAlive() && GuardCompat.isGuard(m)).size();
            int pop = folk.size() + guards;
            int want = Math.min(pop * cfg.levyMaxShare / 100, Math.max(1, pop / 5) + monsters / 2);
            if (guards >= want) {
                continue;
            }
            // the jobless and nitwits first, then whoever's nearest the trouble; never the elder or a child
            Villager pick = null;
            int best = Integer.MAX_VALUE;
            for (Villager v : folk) {
                if (v.isBaby() || Elder.elderOf(v) != null || Social.busy(v)) {
                    continue;
                }
                var prof = v.getVillagerData().getProfession();
                int score = (prof == VillagerProfession.NONE || prof == VillagerProfession.NITWIT ? 0 : 1000)
                        + (int) Math.sqrt(v.distanceToSqr(bell.getCenter()));
                if (score < best) {
                    best = score;
                    pick = v;
                }
            }
            if (pick != null) {
                raise(level, pick, bell);
            }
        }
    }

    private static void tell(ServerLevel level, BlockPos bell, String text) {
        for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(96, 48, 96))) {
            pl.sendSystemMessage(Msg.of(text));
        }
    }

    /** Villages already told tonight that their Armory has no swords: village key -> day. */
    private static final java.util.Map<String, Long> NO_SWORDS = new java.util.HashMap<>();

    private static void raise(ServerLevel level, Villager v, BlockPos bell) {
        ItemStack sword = Armory.takeWeapon(level, bell);
        if (sword.isEmpty()) {
            long night = (level.getDayTime() + 12000L) / 24000L;
            if (!Long.valueOf(night).equals(NO_SWORDS.put(Builds.vkey(level, bell), night))) {
                tell(level, bell, "The Armory of " + Msg.g(Standing.placeName(level, bell))
                        + " has no swords left: nobody can be levied tonight.");
            }
            return;
        }
        if (!(GuardCompat.type().create(level) instanceof Mob guard)) {
            Armory.box(level, bell).addItem(sword);
            Armory.box(level, bell).setChanged();
            return;
        }
        CompoundTag saved = v.saveWithoutId(new CompoundTag());
        saved.remove("SleepingX"); // they got out of bed for this
        saved.remove("SleepingY");
        saved.remove("SleepingZ");
        guard.copyPosition(v);
        guard.setItemSlot(EquipmentSlot.MAINHAND, sword); // from the Armory, and back there at dawn
        GuardCompat.setVariant(guard, v.getVillagerData().getType().toString());
        guard.setPersistenceRequired();
        if (v.hasCustomName()) {
            guard.setCustomName(v.getCustomName());
        }
        if (v.getPersistentData().contains("villages_rebuilt:regard")) {
            guard.getPersistentData().put("villages_rebuilt:regard", v.getPersistentData().getCompound("villages_rebuilt:regard").copy());
        }
        guard.getPersistentData().put(KEY, saved);
        if (v.isSleeping()) {
            v.stopSleeping();
        }
        v.discard();
        if (!level.addFreshEntity(guard)) {
            Armory.box(level, bell).addItem(sword);
            Armory.box(level, bell).setChanged();
            Villager back = EntityType.VILLAGER.create(level);
            if (back != null) {
                back.load(saved);
                level.addFreshEntity(back);
            }
            return;
        }
        GuardCompat.stay(guard, bell);
        level.sendParticles(ParticleTypes.ANGRY_VILLAGER, guard.getX(), guard.getEyeY(), guard.getZ(), 4, 0.3, 0.3, 0.3, 0);
        String who = guard.getName().getString();
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} took up a sword for the night", who);
        tell(level, bell, Msg.g(who) + " takes up a sword to defend " + Msg.g(Standing.placeName(level, bell)) + ".");
    }

    private static void standDown(ServerLevel level, Mob guard, BlockPos bell) {
        CompoundTag saved = guard.getPersistentData().getCompound(KEY);
        Villager v = EntityType.VILLAGER.create(level);
        if (v == null) {
            return;
        }
        v.load(saved);
        v.moveTo(guard.getX(), guard.getY(), guard.getZ(), guard.getYRot(), 0f);
        v.setHealth(Math.max(1f, Math.min(v.getMaxHealth(), guard.getHealth())));
        if (guard.getPersistentData().contains("villages_rebuilt:regard")) {
            // what they think of people now, after the night
            v.getPersistentData().put("villages_rebuilt:regard", guard.getPersistentData().getCompound("villages_rebuilt:regard").copy());
        }
        Armory.handBack(level, guard, bell);
        guard.discard();
        if (!level.addFreshEntity(v)) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] {} couldn't go back to being a villager", guard.getName().getString());
            return;
        }
        level.sendParticles(ParticleTypes.HAPPY_VILLAGER, v.getX(), v.getEyeY(), v.getZ(), 6, 0.3, 0.3, 0.3, 0);
        String who = v.getName().getString();
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} laid down the sword", who);
        tell(level, bell, Msg.g(who) + " returns the sword to the Armory and goes back to their day.");
    }
}
