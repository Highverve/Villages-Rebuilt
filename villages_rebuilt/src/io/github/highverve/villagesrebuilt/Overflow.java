package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

/**
 * Keeping the Supplies from filling up. What the village keeps: valuables (iron, gold, gems, potions, anything
 * enchanted) and its staple blocks (the few it has most of). Everything else is spare: odds and ends, one-offs and small
 * stacks first. Spare goods fill out delivery chests, the wandering trader buys them on Market Day (paying well), and
 * potions past a handful go to the Disposal.
 */
final class Overflow {
    private Overflow() {
    }

    /** Market Day sells down to this many slots used (of 54). */
    static final int SELL_TO = 36;
    /** At most this many lots sold a Market Day. */
    static final int SELL_MAX = 18;
    /** Potions kept in the Supplies. */
    static final int POTIONS = 8;
    /** Staple blocks: the village's most plentiful few, never sold or sent off. */
    static final int STAPLES = 4;

    private static final Set<Item> VALUABLE = Set.of(Items.IRON_INGOT, Items.IRON_BLOCK, Items.RAW_IRON, Items.IRON_NUGGET,
            Items.GOLD_INGOT, Items.GOLD_BLOCK, Items.RAW_GOLD, Items.GOLD_NUGGET, Items.DIAMOND, Items.DIAMOND_BLOCK,
            Items.EMERALD, Items.EMERALD_BLOCK, Items.NETHERITE_INGOT, Items.NETHERITE_SCRAP, Items.ANCIENT_DEBRIS,
            Items.COPPER_INGOT, Items.LAPIS_LAZULI, Items.AMETHYST_SHARD, Items.ENDER_PEARL, Items.TOTEM_OF_UNDYING,
            Items.ENCHANTED_BOOK, Items.EXPERIENCE_BOTTLE, Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE, Items.NAME_TAG,
            Items.SADDLE);

    static boolean potion(ItemStack s) {
        return s.is(Items.POTION) || s.is(Items.SPLASH_POTION) || s.is(Items.LINGERING_POTION);
    }

    /** Never sold or packed off. */
    static boolean valuable(ItemStack s) {
        return VALUABLE.contains(s.getItem()) || potion(s) || s.isEnchanted() || s.has(DataComponents.CUSTOM_NAME)
                || s.has(DataComponents.CUSTOM_DATA);
    }

    /** The village's staple blocks: the few block kinds it holds most of. */
    private static Set<Item> staples(Storehouse.Box box) {
        Map<Item, Integer> n = new HashMap<>();
        for (int i = 0; i < box.getContainerSize(); i++) {
            ItemStack s = box.getItem(i);
            if (!s.isEmpty() && s.getItem() instanceof BlockItem && !valuable(s)) {
                n.merge(s.getItem(), s.getCount(), Integer::sum);
            }
        }
        Set<Item> out = new HashSet<>();
        n.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(STAPLES).forEach(e -> out.add(e.getKey()));
        return out;
    }

    /** The spare slots, the likeliest to go first: one-offs and small stacks, then the rest smallest first. */
    static List<Integer> spare(Storehouse.Box box) {
        Set<Item> keep = staples(box);
        Map<Item, Integer> kinds = new HashMap<>();
        for (int i = 0; i < box.getContainerSize(); i++) {
            ItemStack s = box.getItem(i);
            if (!s.isEmpty()) {
                kinds.merge(s.getItem(), s.getCount(), Integer::sum);
            }
        }
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < box.getContainerSize(); i++) {
            ItemStack s = box.getItem(i);
            if (!s.isEmpty() && !valuable(s) && !keep.contains(s.getItem())) {
                out.add(i);
            }
        }
        out.sort(Comparator.comparingInt(i -> kinds.get(box.getItem(i).getItem())));
        return out;
    }

    private static int used(Storehouse.Box box) {
        int n = 0;
        for (int i = 0; i < box.getContainerSize(); i++) {
            if (!box.getItem(i).isEmpty()) {
                n++;
            }
        }
        return n;
    }

    /** Spare goods for a delivery chest: up to {@code slots} lots, taken out of the Supplies (only while it's half full). */
    static List<ItemStack> packOut(ServerLevel level, BlockPos main, int slots) {
        List<ItemStack> out = new ArrayList<>();
        Storehouse.Box box = Storehouse.box(level, main, Storehouse.SUPPLIES);
        if (slots <= 0 || used(box) <= Storehouse.SIZE / 2) {
            return out;
        }
        for (int i : spare(box)) {
            if (out.size() >= slots || used(box) <= Storehouse.SIZE / 2) {
                break;
            }
            out.add(box.getItem(i).copy());
            box.setItem(i, ItemStack.EMPTY);
        }
        box.setChanged();
        return out;
    }

    /** What the trader pays for a lot, generously: a few emeralds for a tool or armour, one per dozen-odd of anything else. */
    private static int worth(ItemStack s) {
        if (s.getMaxStackSize() == 1) {
            return s.isDamageableItem() && s.getDamageValue() > s.getMaxDamage() / 2 ? 1 : 3;
        }
        return Math.max(1, s.getCount() / (s.getItem() instanceof BlockItem ? 24 : 12));
    }

    /** Market Day, before it buys: the village sells its spare goods to the trader when the Supplies run full. */
    static void sell(ServerLevel level, BlockPos main, WanderingTrader t) {
        Storehouse.Box box = Storehouse.box(level, main, Storehouse.SUPPLIES);
        if (used(box) <= SELL_TO) {
            return;
        }
        int lots = 0, paid = 0;
        Map<String, Integer> names = new java.util.LinkedHashMap<>();
        for (int i : spare(box)) {
            if (used(box) <= SELL_TO || lots >= SELL_MAX) {
                break;
            }
            ItemStack s = box.getItem(i);
            paid += worth(s);
            names.merge(s.getHoverName().getString(), s.getCount(), Integer::sum);
            box.setItem(i, ItemStack.EMPTY);
            lots++;
        }
        if (lots == 0) {
            return;
        }
        box.setChanged();
        List<String> shown = new ArrayList<>();
        for (var en : names.entrySet()) {
            if (shown.size() >= 4) {
                break;
            }
            shown.add(en.getValue() + " " + en.getKey());
        }
        String list = String.join(", ", shown) + (names.size() > 4 ? " and more" : "");
        String place = Standing.placeName(level, main);
        Treasury.add(level, main, paid, "Market Day: spare supplies sold to " + t.getName().getString(), false);
        for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(main).inflate(96, 48, 96))) {
            pl.sendSystemMessage(Msg.of(Msg.g(place) + " sold " + lots + " lots of spare supplies (" + list + ") to "
                    + Msg.g(t.getName().getString()) + " for " + paid + (paid == 1 ? " emerald." : " emeralds.")));
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] Market Day: {} sold {} lots ({}) to {} for {} emeralds", place, lots, list,
                t.getName().getString(), paid);
    }

    /** Potions past a handful go to the Disposal (the oldest-looking first: the last ones found). */
    static void potions(ServerLevel level, BlockPos main) {
        Storehouse.Box box = Storehouse.box(level, main, Storehouse.SUPPLIES);
        int seen = 0;
        boolean moved = false;
        Storehouse.Box bin = null;
        for (int i = 0; i < box.getContainerSize(); i++) {
            ItemStack s = box.getItem(i);
            if (!potion(s)) {
                continue;
            }
            seen += s.getCount();
            if (seen <= POTIONS) {
                continue;
            }
            int over = Math.min(s.getCount(), seen - POTIONS);
            if (bin == null) {
                bin = Storehouse.box(level, main, Storehouse.DISPOSAL);
            }
            ItemStack rest = bin.addItem(s.split(over));
            s.grow(rest.getCount()); // the Disposal's full: it stays
            moved |= rest.getCount() < over;
        }
        if (moved) {
            box.setChanged();
            bin.setChanged();
            VillagesRebuilt.LOG.info("[villages_rebuilt] {}: potions past {} moved from Supplies to Disposal",
                    Standing.placeName(level, main), POTIONS);
        }
    }

    static String id(ItemStack s) {
        return BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
    }
}
