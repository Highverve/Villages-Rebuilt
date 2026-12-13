package io.github.highverve.villagesrebuilt;

import java.util.Random;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Now and then a villager falls ill: slow, sneezing, and miserable for up to three days. A honey bottle, milk, a
 * golden carrot (or the cleric's remedy) cures them, and they won't forget who helped.
 */
final class Illness {
    private static final String KEY = "villages_rebuilt:sick_until";
    private static final String REMEDY_DAY = "villages_rebuilt:remedy_day";
    private static final Random RNG = new Random();

    private Illness() {
    }

    static boolean sick(Mob mob) {
        return mob.getPersistentData().contains(KEY);
    }

    static void tick(MinecraftServer srv) {
        // the cure comes by asking the cleric for a remedy, which takes Village Voices: without it, no one falls ill
        if (!LifeSettings.get().illness || !net.neoforged.fml.ModList.get().isLoaded("village_voices")) {
            return;
        }
        boolean minute = srv.getTickCount() % 1200 == 0;
        if (srv.getTickCount() % 100 != 0) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            long now = level.getGameTime();
            for (Villager v : level.getEntitiesOfClass(Villager.class, p.getBoundingBox().inflate(48), Villager::isAlive)) {
                if (sick(v)) {
                    if (now > v.getPersistentData().getLong(KEY)) {
                        v.getPersistentData().remove(KEY);
                        v.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
                        continue;
                    }
                    v.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 300, 0, false, false));
                    if (RNG.nextInt(4) == 0) {
                        level.sendParticles(ParticleTypes.SNEEZE, v.getX(), v.getEyeY(), v.getZ(), 4, 0.15, 0.05, 0.15, 0.02);
                        v.playSound(SoundEvents.PANDA_SNEEZE, 0.6f, 1.6f);
                    }
                } else if (minute && RNG.nextDouble() < LifeSettings.get().illnessChance
                        && level.getEntitiesOfClass(Villager.class, v.getBoundingBox().inflate(48), Illness::sick).isEmpty()) {
                    v.getPersistentData().putLong(KEY, now + 72000);
                    VillagesRebuilt.LOG.info("[villages_rebuilt] {} has fallen ill", v.getName().getString());
                }
            }
        }
    }

    private static boolean cure(ItemStack s) {
        return s.is(Items.HONEY_BOTTLE) || s.is(Items.MILK_BUCKET) || s.is(Items.GOLDEN_CARROT) || s.is(Items.GOLDEN_APPLE);
    }

    /** Sneak + right-click a sick villager with a cure. True when it was used. */
    static boolean tryCure(Mob mob, ServerPlayer p, ItemStack held) {
        if (!sick(mob) || !cure(held)) {
            return false;
        }
        String name = held.getHoverName().getString();
        if (held.is(Items.MILK_BUCKET)) {
            p.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.BUCKET));
        } else if (held.is(Items.HONEY_BOTTLE)) {
            held.shrink(1);
            p.getInventory().add(new ItemStack(Items.GLASS_BOTTLE));
        } else {
            held.shrink(1);
        }
        mob.getPersistentData().remove(KEY);
        mob.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
        mob.heal(mob.getMaxHealth());
        mob.playSound(SoundEvents.GENERIC_DRINK, 1f, 1f);
        if (mob.level() instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.HEART, mob.getX(), mob.getEyeY() + 0.5, mob.getZ(), 4, 0.3, 0.2, 0.3, 0);
        }
        Regard.adjustPersonal(mob, p, LifeSettings.get().cureRegard);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} cured {} with {}", p.getName().getString(), mob.getName().getString(), name);
        if (mob.level() instanceof net.minecraft.server.level.ServerLevel sl) {
            Rumors.good(sl, mob.blockPosition(), p, "cured a sick villager in");
        }
        VillagesRebuiltApi.fire(mob, p, "cured", name);
        return true;
    }

    /** The cleric hands over a remedy (a honey bottle, once a day) when someone nearby is ill. */
    static String remedy(Mob cleric, ServerPlayer p) {
        if (!Clerics.isCleric(cleric) || !(cleric.level() instanceof ServerLevel level)) {
            return "cannot";
        }
        Mob patient = level.getEntitiesOfClass(Villager.class, cleric.getBoundingBox().inflate(64), Illness::sick)
                .stream().findFirst().orElse(null);
        if (patient == null) {
            return "nobody_sick";
        }
        long day = level.getDayTime() / 24000L;
        if (cleric.getPersistentData().getLong(REMEDY_DAY) == day + 1) {
            return "already_gave";
        }
        cleric.getPersistentData().putLong(REMEDY_DAY, day + 1);
        ItemStack r = new ItemStack(Items.HONEY_BOTTLE);
        r.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                Component.translatable("entity.minecraft.villager.cleric").append("'s Remedy")
                        .withStyle(net.minecraft.ChatFormatting.LIGHT_PURPLE)); // named as the player's game names clerics
        Gifts.drop(cleric, r, p);
        return null;
    }

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().illness || !(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (sick(mob)) {
            sb.append("You're sick with a fever and feel miserable (sneezing, aching, slow). A honey bottle, a bucket")
                    .append(" of milk or a golden carrot would help (they hand it to you), or a remedy from the cleric. ");
        }
        if (Clerics.isCleric(mob)) {
            Mob patient = level.getEntitiesOfClass(Villager.class, mob.getBoundingBox().inflate(64), Illness::sick)
                    .stream().findFirst().orElse(null);
            if (patient != null) {
                sb.append(patient.getName().getString()).append(" is sick with a fever. You can give ")
                        .append(p.getName().getString()).append(" a remedy to take to them. ");
            }
        } else if (!sick(mob)) {
            Mob patient = level.getEntitiesOfClass(Villager.class, mob.getBoundingBox().inflate(48), Illness::sick)
                    .stream().findFirst().orElse(null);
            if (patient != null && patient != mob) {
                sb.append(patient.getName().getString()).append(" has been sick lately; you're worried about them. ");
            }
        }
        return sb.toString().trim();
    }
}
