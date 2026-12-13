package io.github.highverve.villagesrebuilt;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;

/** Clerics hear confessions: once a day, the cleric thinks a little better of the penitent. */
final class Clerics {
    private static final String KEY = "villages_rebuilt:confessions";

    private Clerics() {
    }

    static boolean isCleric(Mob m) {
        return m instanceof Villager v && !v.isBaby() && v.getVillagerData().getProfession() == VillagerProfession.CLERIC;
    }

    /** Returns null when absolved, else why not: cannot, already_confessed. */
    static String confess(Mob cleric, ServerPlayer p) {
        if (!isCleric(cleric) || !LifeSettings.get().confessions || !(cleric.level() instanceof ServerLevel level)) {
            return "cannot";
        }
        long day = level.getDayTime() / 24000L;
        CompoundTag root = cleric.getPersistentData();
        CompoundTag t = root.getCompound(KEY);
        String k = p.getUUID().toString();
        if (t.contains(k) && t.getLong(k) == day) {
            return "already_confessed";
        }
        t.putLong(k, day);
        root.put(KEY, t);
        int gain = LifeSettings.get().confessionRegard;
        Regard.adjustPersonal(cleric, p, gain);
        level.sendParticles(ParticleTypes.END_ROD, p.getX(), p.getY() + 2.2, p.getZ(), 12, 0.3, 0.2, 0.3, 0.02);
        level.playSound(null, p.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, p.getSoundSource(), 1f, 1.2f);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} confessed to {}: +{} regard", p.getName().getString(),
                cleric.getName().getString(), gain);
        return null;
    }
}
