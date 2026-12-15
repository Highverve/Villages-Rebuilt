package io.github.highverve.villagesrebuilt;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * The mod's own effects: the blessings that come down with some of the Omens' rains. They do nothing by themselves;
 * the village's systems look for them (votes, regard, prices).
 */
final class ModEffects {
    private ModEffects() {
    }

    static final DeferredRegister<MobEffect> EFFECTS = DeferredRegister.create(Registries.MOB_EFFECT, VillagesRebuilt.MODID);

    /** Silver sparks: arguments about a vote count for more. */
    static final DeferredHolder<MobEffect, MobEffect> SILVER_TONGUE = EFFECTS.register("silver_tongue",
            () -> new Blessing(0xD8E4F0));
    /** Petals: regard grows faster. */
    static final DeferredHolder<MobEffect, MobEffect> KINDRED = EFFECTS.register("kindred", () -> new Blessing(0xF4A6C8));
    /** Golden glints: better prices. */
    static final DeferredHolder<MobEffect, MobEffect> GOOD_FORTUNE = EFFECTS.register("good_fortune",
            () -> new Blessing(0xF2C230));

    static void register(IEventBus modBus) {
        EFFECTS.register(modBus);
    }

    private static final class Blessing extends MobEffect {
        Blessing(int color) {
            super(MobEffectCategory.BENEFICIAL, color);
        }
    }
}
