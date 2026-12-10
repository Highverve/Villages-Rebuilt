package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * The storehouse's Disposal chest. Things left lying about in a village are picked up by a villager who walks close by,
 * and put away: weapons and armor in the Armory, food in the supplies (a stack of each at most), the rest in Disposal. What a player drops is left 30 seconds first (so a guard can see it as littering); what villagers
 * throw each other, and what they'd pick up for themselves anyway (food, seeds), is left alone. Every third midnight
 * the chest is emptied.
 */
final class Disposal {
    private Disposal() {
    }

    /** How close a villager walks to a thing to take it. */
    private static final double REACH = 3.5;
    /** Left this long when a player dropped it (Litter judges at 30 seconds). */
    private static final int PLAYER_AGE = 640, OTHER_AGE = 100;

    static void tick(MinecraftServer srv) {
        if (!LifeSettings.get().disposal) {
            return;
        }
        int t = srv.getTickCount();
        if (t % 200 == 113) {
            emptyOld(srv);
        }
        if (t % 20 != 7) {
            return;
        }
        Set<UUID> seen = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            if (p.isSpectator()) {
                continue;
            }
            ServerLevel level = p.serverLevel();
            for (ItemEntity ie : level.getEntitiesOfClass(ItemEntity.class, p.getBoundingBox().inflate(80, 32, 80),
                    ItemEntity::isAlive)) {
                if (!seen.add(ie.getUUID()) || ie.hasPickUpDelay() || ie.getAge() < OTHER_AGE) {
                    continue;
                }
                Entity by = ie.getOwner();
                if (by instanceof AbstractVillager || by instanceof Player && ie.getAge() < PLAYER_AGE) {
                    continue;
                }
                ItemStack stack = ie.getItem();
                Villager taker = null;
                boolean wanted = false;
                for (Villager v : level.getEntitiesOfClass(Villager.class, ie.getBoundingBox().inflate(REACH, 1.5, REACH),
                        Villager::isAlive)) {
                    if (v.wantsToPickUp(stack)) {
                        wanted = true; // theirs to pick up as ever
                        break;
                    }
                    if (taker == null && !v.isBaby() && !v.isSleeping() && v.hasLineOfSight(ie)) {
                        taker = v;
                    }
                }
                if (wanted || taker == null) {
                    continue;
                }
                BlockPos near = Crimes.bell(level, ie.blockPosition(), 64);
                if (near == null) {
                    continue;
                }
                BlockPos bell = Crimes.main(level, near);
                ItemStack rest = stack.copy();
                if (Armory.belongs(rest)) {
                    Storehouse.Box armory = Armory.box(level, bell);
                    rest = armory.addItem(rest);
                    armory.setChanged();
                } else if (rest.has(net.minecraft.core.component.DataComponents.FOOD)) {
                    // food to the supplies, up to a stack of each kind
                    Storehouse.Box sup = Storehouse.box(level, bell, Storehouse.SUPPLIES);
                    int have = 0;
                    for (int i = 0; i < sup.getContainerSize(); i++) {
                        if (ItemStack.isSameItemSameComponents(sup.getItem(i), rest)) {
                            have += sup.getItem(i).getCount();
                        }
                    }
                    int room = Math.min(rest.getCount(), rest.getMaxStackSize() - have);
                    if (room > 0) {
                        ItemStack left = sup.addItem(rest.split(room));
                        rest.grow(left.getCount());
                        sup.setChanged();
                    }
                }
                if (!rest.isEmpty()) {
                    Storehouse.Box box = Storehouse.box(level, bell, Storehouse.DISPOSAL);
                    box.addItem(rest); // what doesn't fit is thrown away with the rest
                    box.setChanged();
                }
                taker.take(ie, stack.getCount());
                level.playSound(null, taker.blockPosition(), SoundEvents.ITEM_PICKUP, SoundSource.NEUTRAL, 0.3f, 1f);
                ie.discard();
                LifeState.save();
            }
        }
    }

    /** Midnights passed, in threes: a new one each time the chest is due to be emptied. */
    private static long period(MinecraftServer srv) {
        return (srv.overworld().getDayTime() + 6000L) / 24000L / 3L;
    }

    /** Days until it's next emptied (0: tonight). */
    static int daysLeft(ServerLevel level) {
        long day = level.getServer().overworld().getDayTime();
        long next = (period(level.getServer()) + 1) * 3L * 24000L - 6000L;
        return (int) Math.max(0, (next - day) / 24000L);
    }

    private static void emptyOld(MinecraftServer srv) {
        long period = period(srv);
        Map<String, Long> done = LifeState.data.disposalEmptied;
        String tail = "#" + Storehouse.DISPOSAL;
        for (String key : new ArrayList<>(LifeState.data.stores.keySet())) {
            if (!key.endsWith(tail)) {
                continue;
            }
            Long last = done.get(key);
            if (last == null) {
                done.put(key, period);
                LifeState.save();
            } else if (last != period) {
                Storehouse.empty(key);
                done.put(key, period);
                VillagesRebuilt.LOG.info("[villages_rebuilt] Emptied the disposal chest {}", key);
            }
        }
    }
}
