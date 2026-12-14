package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.phys.AABB;

/**
 * Market Day buying: half an hour after a wandering trader reaches a village on Market Day, the village buys 2-3 of
 * the goods from their stall, what it needs most first (the Armory's gaps, the smiths' ore, the builders' blocks, food
 * when the stores run low), each as many times as the offer allows. It pays from the Treasury, without the tax, and
 * spends no more than its share of what's there (a setting) beyond what notices have promised. Weapons and armor go
 * to the Armory, the rest to the Supplies. Once a day per village.
 */
final class MarketBuying {
    private MarketBuying() {
    }

    private static final String SEEN = "villages_rebuilt:market_seen";
    /** Half an hour, in game time. */
    private static final int WAIT = 500;
    private static final int ARMOR_CAP = 6, SWORD_CAP = 8;

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 100 != 83) {
            return;
        }
        for (ServerLevel level : srv.getAllLevels()) {
            tidy(level);
            if (!Calendar.MARKET.equals(Calendar.today(level))) {
                continue;
            }
            for (ServerPlayer p : level.players()) {
                for (WanderingTrader t : level.getEntitiesOfClass(WanderingTrader.class, p.getBoundingBox().inflate(128, 64, 128),
                        WanderingTrader::isAlive)) {
                    try {
                        check(level, t);
                    } catch (RuntimeException ex) {
                        VillagesRebuilt.LOG.warn("[villages_rebuilt] Market Day buying: {}", ex.toString());
                    }
                }
            }
        }
    }

    /** Once a day, each village a player is near: potions past a handful leave the Supplies. */
    private static void tidy(ServerLevel level) {
        long day = level.getDayTime() / 24000L;
        for (ServerPlayer p : level.players()) {
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 96);
            if (bell == null) {
                continue;
            }
            BlockPos main = Crimes.main(level, bell);
            String k = Builds.vkey(level, main) + "#tidy";
            if (LifeState.data.hoard == null) {
                LifeState.data.hoard = new HashMap<>();
            }
            Long last = LifeState.data.hoard.get(k);
            if (last != null && last == day) {
                continue;
            }
            LifeState.data.hoard.put(k, day);
            Overflow.potions(level, main);
        }
    }

    private static void check(ServerLevel level, WanderingTrader t) {
        BlockPos bell = Crimes.bell(level, t.blockPosition(), 64);
        if (bell == null) {
            return;
        }
        BlockPos main = Crimes.main(level, bell);
        String vk = Builds.vkey(level, main);
        long day = level.getDayTime() / 24000L;
        if (LifeState.data.hoard == null) {
            LifeState.data.hoard = new HashMap<>();
        }
        Long last = LifeState.data.hoard.get(vk + "#market");
        if (last != null && last == day) {
            return; // bought already today
        }
        String seenKey = SEEN + ":" + vk;
        long now = level.getGameTime();
        if (!t.getPersistentData().contains(seenKey) || now - t.getPersistentData().getLong(seenKey) > 24000) {
            t.getPersistentData().putLong(seenKey, now); // arrived (or first noticed) now
            return;
        }
        if (now - t.getPersistentData().getLong(seenKey) < WAIT) {
            return;
        }
        LifeState.data.hoard.put(vk + "#market", day);
        Overflow.sell(level, main, t); // its spare goods first, when the Supplies run full
        if (LifeSettings.get().marketBuyShare > 0) {
            buy(level, main, t);
        }
        LifeState.save();
    }

    private record Pick(MerchantOffer offer, Item item, double need) {
    }

    private static void buy(ServerLevel level, BlockPos main, WanderingTrader t) {
        Set<Item> stall = TraderSets.goods(t);
        if (stall.isEmpty()) {
            return;
        }
        Set<VillagerProfession> profs = new HashSet<>();
        for (Villager v : Membership.folk(level, main, false)) {
            profs.add(v.getVillagerData().getProfession());
        }
        List<Pick> picks = new ArrayList<>();
        for (MerchantOffer o : t.getOffers()) {
            Item it = o.getResult().getItem();
            if (!stall.contains(it) || !o.getCostB().isEmpty()) {
                continue;
            }
            double need = need(level, main, it, profs);
            if (need > 0) {
                picks.add(new Pick(o, it, need + level.random.nextDouble() * 0.5));
            }
        }
        picks.sort((a, b) -> Double.compare(b.need(), a.need()));
        int want = 2 + level.random.nextInt(2);
        // what it may spend: its share of the Treasury, less what notices have promised
        long purse = Treasury.balance(level, main);
        for (Notices.Notice n : Notices.of(level, main)) {
            purse -= n.pay;
        }
        long budget = (long) Math.floor(Math.max(0, purse) * LifeSettings.get().marketBuyShare);
        double tax = Math.max(0, Math.min(0.9, Laws.tax(level, main)));
        List<String> bought = new ArrayList<>();
        long spent = 0;
        for (Pick pk : picks) {
            if (bought.size() >= want) {
                break;
            }
            int price = pk.offer().getCostA().getCount(), times = pk.offer().getMaxUses();
            ItemStack each = pk.offer().getResult();
            // as many times as it can afford, without the tax
            int can = 0;
            long cost = 0;
            for (int k = times; k >= 1; k--) {
                long c = price * (long) k;
                c -= (long) Math.floor(c * tax);
                if (spent + c <= budget) {
                    can = k;
                    cost = c;
                    break;
                }
            }
            if (can == 0) {
                continue;
            }
            int n = each.getCount() * can;
            int left = store(level, main, each, n);
            if (left >= n) {
                continue; // nowhere to put it
            }
            spent += cost;
            String what = Notices.itemName(BuiltInRegistries.ITEM.getKey(pk.item()).toString(), n - left);
            bought.add(what);
        }
        if (bought.isEmpty()) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] Market Day: {} bought nothing from {}", Standing.placeName(level, main),
                    t.getName().getString());
            return;
        }
        String list = String.join(", ", bought);
        Treasury.take(level, main, spent, "Market Day: " + list + " from " + t.getName().getString());
        String place = Standing.placeName(level, main);
        for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(main).inflate(96, 48, 96))) {
            pl.sendSystemMessage(Msg.of(Msg.g(place) + " bought " + list + " from " + Msg.g(t.getName().getString())
                    + " for " + spent + (spent == 1 ? " emerald." : " emeralds.")));
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] Market Day: {} bought {} from {} ({} emeralds)", place, list,
                t.getName().getString(), spent);
    }

    /** How much the village wants this (0: not at all). */
    private static double need(ServerLevel level, BlockPos main, Item it, Set<VillagerProfession> profs) {
        String id = BuiltInRegistries.ITEM.getKey(it).toString();
        if (it instanceof ArmorItem || it instanceof SwordItem) {
            int cap = it instanceof SwordItem ? SWORD_CAP : ARMOR_CAP;
            int have = armory(level, main, it);
            return have >= cap ? 0 : 3 + (cap - have) / (double) cap;
        }
        boolean smiths = profs.contains(VillagerProfession.ARMORER) || profs.contains(VillagerProfession.WEAPONSMITH)
                || profs.contains(VillagerProfession.TOOLSMITH);
        if (id.endsWith("_ore") || id.endsWith("_ingot") || id.startsWith("minecraft:raw_")) {
            return smiths ? 2.5 : 0.5;
        }
        int have = Storehouse.count(level, main, id);
        if (it.components().has(DataComponents.FOOD)) {
            return have < 32 ? 2 : 0.3;
        }
        if (it instanceof BlockItem) {
            return have < 64 ? 1.5 : 0.3;
        }
        return have < 16 ? 1 : 0.2;
    }

    private static int armory(ServerLevel level, BlockPos main, Item it) {
        Storehouse.Box b = Storehouse.box(level, main, Storehouse.ARMORY);
        int n = 0;
        for (int i = 0; i < b.getContainerSize(); i++) {
            if (b.getItem(i).is(it)) {
                n += b.getItem(i).getCount();
            }
        }
        return n;
    }

    /** Weapons and armor to the Armory, the rest to the Supplies; returns how many didn't fit. */
    private static int store(ServerLevel level, BlockPos main, ItemStack each, int n) {
        Item it = each.getItem();
        if (it instanceof ArmorItem || it instanceof SwordItem) {
            Storehouse.Box b = Storehouse.box(level, main, Storehouse.ARMORY);
            int left = n;
            while (left > 0) {
                int k = Math.min(left, it.getDefaultMaxStackSize());
                ItemStack rest = b.addItem(each.copyWithCount(k));
                left -= k - rest.getCount();
                if (!rest.isEmpty()) {
                    break;
                }
            }
            b.setChanged();
            return left;
        }
        return Storehouse.put(level, main, BuiltInRegistries.ITEM.getKey(it).toString(), n);
    }
}
