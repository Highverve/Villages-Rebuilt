package io.github.highverve.villagesrebuilt;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.FireChargeItem;
import net.minecraft.world.item.FlintAndSteelItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractCandleBlock;
import net.minecraft.world.level.block.AbstractCauldronBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/**
 * Starting fires or pouring lava in a village, seen by a villager or guard: arson. No warning: a 5-emerald fine and
 * the village's anger. Lighting campfires and candles, netherrack, soul sand and portals is fine.
 */
final class Arson {
    private static final java.util.Map<java.util.UUID, Long> LAST = new java.util.concurrent.ConcurrentHashMap<>();

    private Arson() {
    }

    static void onRightClick(PlayerInteractEvent.RightClickBlock e) {
        if (e.isCanceled() || !LifeSettings.get().arson || !(e.getEntity() instanceof ServerPlayer p) || p.isCreative()
                || !(e.getLevel() instanceof ServerLevel level)) {
            return;
        }
        ItemStack held = e.getItemStack();
        boolean fire = held.getItem() instanceof FlintAndSteelItem || held.getItem() instanceof FireChargeItem;
        boolean lava = held.is(Items.LAVA_BUCKET);
        if (!fire && !lava) {
            return;
        }
        BlockState on = level.getBlockState(e.getPos());
        if (on.getBlock() instanceof CampfireBlock || on.getBlock() instanceof AbstractCandleBlock
                || on.getBlock() instanceof AbstractCauldronBlock || on.is(Blocks.NETHERRACK) || on.is(Blocks.SOUL_SAND)
                || on.is(Blocks.SOUL_SOIL) || on.is(Blocks.OBSIDIAN) || on.is(Blocks.CRYING_OBSIDIAN)
                || on.is(Blocks.MAGMA_BLOCK) || on.is(Blocks.CANDLE_CAKE)) {
            return;
        }
        BlockPos at = e.getPos().relative(e.getFace() == null ? net.minecraft.core.Direction.UP : e.getFace());
        if (Crimes.bell(level, at, 64) == null) {
            return;
        }
        Long last = LAST.get(p.getUUID());
        if (last != null && level.getGameTime() - last < 200) {
            return; // one fire, one crime
        }
        Mob guard = null, witness = null;
        for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(24, 8, 24),
                m -> m.isAlive() && !m.isSleeping() && (m instanceof Villager || GuardCompat.isGuard(m))
                        && m.hasLineOfSight(p))) {
            Regard.adjust(m, p, -15);
            if (GuardCompat.isGuard(m) && (guard == null || m.distanceToSqr(p) < guard.distanceToSqr(p))) {
                guard = m;
            }
            if (witness == null || m.distanceToSqr(p) < witness.distanceToSqr(p)) {
                witness = m;
            }
        }
        if (witness == null) {
            return;
        }
        LAST.put(p.getUUID(), level.getGameTime());
        Crimes.add(level, at, p, 5, "arson", false, false);
        Repairs.watchFire(level, at, p);
        String what = lava ? "pouring lava" : "starting a fire";
        if (guard != null) {
            VillagesRebuiltApi.fire(guard, p, "arson_guard", what);
        } else {
            VillagesRebuiltApi.fire(witness, p, "arson_seen", what);
        }
    }
}
