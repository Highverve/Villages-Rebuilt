package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * What a village of the world's own (not founded by a player) keeps in its stores, so a key is worth using: the
 * supplies chest gets its building blocks, lights, emeralds and its trades' goods; the expeditions chest things from
 * three to five far-off lands; the treasury some savings. Stocked on first look, then topped up a little each day.
 */
final class Hoard {
    private Hoard() {
    }

    private static Map<String, Long> marks() {
        if (LifeState.data.hoard == null) {
            LifeState.data.hoard = new HashMap<>();
        }
        return LifeState.data.hoard;
    }

    /** A village the world made (its stores aren't anyone's doing). */
    static boolean worldVillage(ServerLevel level, BlockPos main) {
        return Settlements.ofBell(level, main) == null;
    }

    /** Some savings in a world village's treasury, once. */
    static void seed(ServerLevel level, BlockPos main) {
        String k = Builds.vkey(level, main) + "#" + Keys.TREASURY;
        if (!worldVillage(level, main) || marks().containsKey(k)) {
            return;
        }
        marks().put(k, level.getDayTime() / 24000L);
        if (Treasury.balance(level, main) < 20) {
            Treasury.add(level, main, 20 + level.getRandom().nextInt(41), "the village's savings", false);
        }
        LifeState.save();
    }

    /** Stocks a world village's store on first look, and tops it up a little for each day since. */
    static void stock(ServerLevel level, BlockPos at, String kind) {
        BlockPos main = Crimes.main(level, at);
        if (!worldVillage(level, main) || kind.equals(Storehouse.DISPOSAL)) {
            return;
        }
        String k = Builds.vkey(level, at) + "#" + kind;
        long today = level.getDayTime() / 24000L;
        Long last = marks().get(k);
        Storehouse.Box box = Storehouse.box(level, at, kind);
        RandomSource r = level.getRandom();
        List<ItemStack> add = new ArrayList<>();
        try {
            if (kind.equals(Storehouse.ARMORY)) {
                if (last != null) {
                    return; // stocked once; after that it's what the village makes and finds
                }
                add.addAll(armory(r));
            } else if (last == null) {
                add.addAll(kind.equals(Storehouse.SUPPLIES) ? supplies(level, main, r, false) : expedition(level, main, r, false));
            } else if (today > last && Storehouse.slotsUsed(level, at, kind) < 40) {
                for (long d = 0; d < Math.min(3, today - last); d++) {
                    add.addAll(kind.equals(Storehouse.SUPPLIES) ? supplies(level, main, r, true) : expedition(level, main, r, true));
                }
            } else {
                return;
            }
        } catch (RuntimeException ex) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Could not stock the {} at {}: {}", kind, main.toShortString(), ex.toString());
        }
        marks().put(k, today);
        for (ItemStack s : add) {
            if (!s.isEmpty()) {
                box.addItem(s); // whatever doesn't fit is left out
            }
        }
        box.setChanged();
        LifeState.save();
        if (last == null) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] Stocked the {} at {} with {} stacks", kind, main.toShortString(), add.size());
        }
    }

    /** Testing: empties a world village's Supplies and Expeditions chests and stocks them afresh. */
    static boolean restock(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        if (!worldVillage(level, main)) {
            return false;
        }
        for (String kind : new String[] {Storehouse.SUPPLIES, Storehouse.EXPEDITIONS}) {
            BlockPos at = kind.equals(Storehouse.SUPPLIES) ? bell : main;
            Storehouse.Box box = Storehouse.box(level, at, kind);
            box.clearContent();
            box.setChanged();
            marks().remove(Builds.vkey(level, at) + "#" + kind);
            stock(level, at, kind);
        }
        return true;
    }

    /** A world village's Armory: three to seven iron swords and two or three sets of leather armor. */
    private static List<ItemStack> armory(RandomSource r) {
        List<ItemStack> out = new ArrayList<>();
        for (int i = between(r, 3, 7); i > 0; i--) {
            out.add(new ItemStack(Items.IRON_SWORD));
        }
        for (int i = between(r, 2, 3); i > 0; i--) {
            out.add(new ItemStack(Items.LEATHER_HELMET));
            out.add(new ItemStack(Items.LEATHER_CHESTPLATE));
            out.add(new ItemStack(Items.LEATHER_LEGGINGS));
            out.add(new ItemStack(Items.LEATHER_BOOTS));
        }
        return out;
    }

    // ---------------------------------------------------------------- supplies

    private static int between(RandomSource r, int lo, int hi) {
        return lo + r.nextInt(hi - lo + 1);
    }

    /** {@code total} of an item, in full stacks. */
    private static List<ItemStack> stacks(Item item, int total) {
        List<ItemStack> out = new ArrayList<>();
        int max = new ItemStack(item).getMaxStackSize();
        while (total > 0) {
            int n = Math.min(max, total);
            out.add(new ItemStack(item, n));
            total -= n;
        }
        return out;
    }

    private static List<ItemStack> supplies(ServerLevel level, BlockPos main, RandomSource r, boolean topUp) {
        List<ItemStack> out = new ArrayList<>();
        Map<Item, Integer> used = buildingBlocks(level, main);
        List<Item> top = new ArrayList<>(used.keySet());
        top.sort((a, b) -> used.get(b) - used.get(a));
        if (top.isEmpty()) {
            top = List.of(Items.OAK_PLANKS, Items.COBBLESTONE, Items.OAK_LOG);
        }
        if (topUp) {
            out.addAll(stacks(top.get(r.nextInt(Math.min(4, top.size()))), between(r, 16, 64)));
            out.addAll(stacks(Items.TORCH, between(r, 8, 24)));
            out.addAll(trades(level, main, r, 1));
            return out;
        }
        for (Item it : top.subList(0, Math.min(4, top.size()))) {
            out.addAll(stacks(it, 64 * between(r, 1, 2)));
        }
        boolean lanterns = used.containsKey(Items.LANTERN);
        out.addAll(stacks(lanterns && r.nextBoolean() ? Items.LANTERN : Items.TORCH, between(r, 32, 128)));
        out.addAll(stacks(Items.EMERALD, between(r, 8, 32)));
        out.addAll(trades(level, main, r, between(r, 8, 16)));
        return out;
    }

    /** The blocks the village's buildings are mostly made of (sampled). */
    private static Map<Item, Integer> buildingBlocks(ServerLevel level, BlockPos main) {
        Map<Item, Integer> count = new LinkedHashMap<>();
        int seen = 0;
        for (Signs.Bldg b : Signs.buildings(level, main)) {
            if (seen++ > 16) {
                break;
            }
            BoundingBox box = b.box();
            if (!level.hasChunksAt(box.minX(), box.minZ(), box.maxX(), box.maxZ())) {
                continue;
            }
            for (int x = box.minX(); x <= box.maxX(); x += 2) {
                for (int y = box.minY(); y <= box.maxY(); y += 2) {
                    for (int z = box.minZ(); z <= box.maxZ(); z += 2) {
                        BlockPos pos = new BlockPos(x, y, z);
                        BlockState s = level.getBlockState(pos);
                        if (building(level, pos, s)) {
                            count.merge(s.getBlock().asItem(), 1, Integer::sum);
                        }
                    }
                }
            }
        }
        return count;
    }

    private static boolean building(ServerLevel level, BlockPos pos, BlockState s) {
        Block b = s.getBlock();
        if (s.isAir() || !(b.asItem() instanceof BlockItem) || s.hasBlockEntity() || !s.getFluidState().isEmpty()
                || s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(BlockTags.LEAVES) || s.is(BlockTags.BEDS)
                || s.is(BlockTags.SNOW) || s.is(Block.byItem(Items.GRAVEL).defaultBlockState().getBlock())) {
            return false;
        }
        if (s.is(Block.byItem(Items.LANTERN))) {
            return true;
        }
        return s.isCollisionShapeFullBlock(level, pos) || b instanceof StairBlock || b instanceof SlabBlock
                || b instanceof FenceBlock || b instanceof WallBlock || b instanceof IronBarsBlock;
    }

    /** Goods from the trades of the village's own professions. */
    private static List<ItemStack> trades(ServerLevel level, BlockPos main, RandomSource r, int n) {
        List<Villager> workers = level.getEntitiesOfClass(Villager.class, new AABB(main).inflate(64, 24, 64), v -> {
            VillagerProfession p = v.getVillagerData().getProfession();
            return v.isAlive() && p != VillagerProfession.NONE && p != VillagerProfession.NITWIT;
        });
        List<ItemStack> out = new ArrayList<>();
        for (int i = 0, tries = 0; i < n && tries < n * 6; tries++) {
            if (workers.isEmpty()) {
                Item[] plain = {Items.BREAD, Items.WHEAT, Items.CARROT, Items.POTATO, Items.APPLE, Items.LEATHER,
                        Items.PAPER, Items.COAL, Items.STRING, Items.FEATHER};
                out.add(new ItemStack(plain[r.nextInt(plain.length)], between(r, 8, 16)));
                i++;
                continue;
            }
            Villager v = workers.get(r.nextInt(workers.size()));
            MerchantOffer offer = null;
            try {
                var own = v.getOffers(); // what they actually trade (any mod's professions too)
                if (own != null && !own.isEmpty() && r.nextInt(3) > 0) {
                    offer = own.get(r.nextInt(own.size()));
                }
                var levels = VillagerTrades.TRADES.get(v.getVillagerData().getProfession());
                if (offer == null && levels != null && !levels.isEmpty()) {
                    var lists = new ArrayList<>(levels.values());
                    VillagerTrades.ItemListing[] pool = lists.get(r.nextInt(lists.size()));
                    if (pool != null && pool.length > 0) {
                        offer = pool[r.nextInt(pool.length)].getOffer(v, r);
                    }
                }
                if (offer == null && own != null && !own.isEmpty()) {
                    offer = own.get(r.nextInt(own.size()));
                }
            } catch (RuntimeException ex) {
                continue;
            }
            if (offer == null) {
                continue;
            }
            ItemStack s = offer.getResult().is(Items.EMERALD) ? offer.getCostA().copy() : offer.getResult().copy();
            if (s.isEmpty() || s.is(Items.EMERALD)) {
                continue;
            }
            s.setCount(s.isStackable() ? Math.min(s.getMaxStackSize(), between(r, 8, 16)) : 1);
            cap(s, r);
            out.add(s);
            i++;
        }
        // nothing to be had from their trades: everyday goods instead
        Item[] plain = {Items.BREAD, Items.WHEAT, Items.CARROT, Items.POTATO, Items.APPLE, Items.LEATHER,
                Items.PAPER, Items.COAL, Items.STRING, Items.FEATHER};
        while (out.size() < n) {
            out.add(new ItemStack(plain[r.nextInt(plain.length)], between(r, 8, 16)));
        }
        return out;
    }

    /**
     * Precious things come in small numbers, however a stack was scaled up; other mods' things too (2 to 8), since
     * there's no telling what they're worth. True when it's one of those (one stack of it per stocking is plenty).
     */
    static boolean cap(ItemStack s, RandomSource r) {
        if (!s.isStackable()) {
            return false;
        }
        var key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(s.getItem());
        String id = key.getPath();
        boolean modded = !key.getNamespace().equals("minecraft");
        int lo, hi;
        if (id.endsWith("map") || id.contains("_map") || id.contains("totem") || id.contains("heart_of_the_sea") || id.contains("nether_star")
                || id.contains("enchanted_golden_apple") || id.contains("netherite") || id.contains("ancient_debris")
                || id.contains("dragon") || id.contains("elytra") || id.contains("trim") || id.contains("relic")
                || id.contains("crystal") || id.contains("shard") && !id.contains("prismarine") && !id.contains("amethyst")) {
            lo = 1;
            hi = id.contains("netherite_scrap") || id.contains("ancient_debris") || id.contains("echo_shard") ? 2 : 1;
        } else if (id.contains("diamond")) {
            lo = 2;
            hi = 8;
        } else if (id.equals("golden_apple") || id.contains("music_disc") || id.contains("disc_fragment")
                || id.contains("emerald_block") || id.contains("gold_block") || id.contains("iron_block")) {
            lo = 1;
            hi = 3;
        } else {
            int rarity = s.getRarity().ordinal(); // common 0, uncommon 1, rare 2, epic 3
            if (rarity >= 2) {
                lo = 1;
                hi = 2;
            } else if (rarity == 1) {
                lo = 1;
                hi = 6;
            } else if (modded) {
                lo = 2;
                hi = 8;
            } else {
                return false;
            }
        }
        if (s.getCount() > hi) {
            s.setCount(lo + r.nextInt(hi - lo + 1));
        }
        return true;
    }

    // ---------------------------------------------------------------- expeditions

    /** Lands, and words that find their chest loot (vanilla and other mods'). */
    private static final String[][] LANDS = {
            {"ocean", "shipwreck", "buried_treasure", "underwater_ruin", "ocean"},
            {"desert", "desert_pyramid", "village_desert", "desert"},
            {"jungle", "jungle_temple", "jungle"},
            {"snow", "igloo", "village_snowy", "snow", "frozen", "ice"},
            {"taiga", "village_taiga", "taiga"},
            {"savanna", "village_savanna", "savanna"},
            {"plains", "village_plains", "village/", "plains", "meadow"},
            {"dark forest", "woodland_mansion", "dark_forest"},
            {"badlands", "abandoned_mineshaft", "badlands", "mesa"},
            {"swamp", "swamp", "witch", "bog"},
            {"mountains", "ruined_portal", "pillager_outpost", "mountain", "peak"},
            {"caves", "simple_dungeon", "ancient_city", "stronghold", "cave"}};

    private static List<ResourceLocation> chestTables(ServerLevel level) {
        List<ResourceLocation> out = new ArrayList<>();
        for (ResourceLocation id : level.getServer().reloadableRegistries().getKeys(Registries.LOOT_TABLE)) {
            if (id.getPath().startsWith("chests/") && !id.getPath().contains("nether") && !id.getPath().contains("end_city")
                    && !id.getPath().contains("bastion") && !id.getPath().contains("trial_chambers/reward")) {
                out.add(id);
            }
        }
        return out;
    }

    private static List<ItemStack> expedition(ServerLevel level, BlockPos main, RandomSource r, boolean topUp) {
        List<ResourceLocation> tables = chestTables(level);
        List<String[]> lands = new ArrayList<>(List.of(LANDS));
        java.util.Collections.shuffle(lands, new java.util.Random(r.nextLong()));
        int nLands = topUp ? 1 : between(r, 3, 5);
        int want = topUp ? between(r, 1, 2) : between(r, 10, 20);
        List<ItemStack> out = new ArrayList<>();
        java.util.Set<Item> limited = new java.util.HashSet<>();
        LootParams params = new LootParams.Builder(level).withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(main))
                .create(LootContextParamSets.CHEST);
        for (int li = 0; li < nLands && out.size() < want; li++) {
            String[] land = lands.get(li);
            List<ResourceLocation> fit = new ArrayList<>();
            for (ResourceLocation id : tables) {
                for (int w = 1; w < land.length; w++) {
                    if (id.getPath().contains(land[w])) {
                        fit.add(id);
                        break;
                    }
                }
            }
            if (fit.isEmpty()) {
                continue;
            }
            int perLand = Math.max(1, (want - out.size()) / Math.max(1, nLands - li));
            for (int roll = 0; roll < 4 && perLand > 0; roll++) {
                ResourceLocation id = fit.get(r.nextInt(fit.size()));
                List<ItemStack> got;
                try {
                    LootTable t = level.getServer().reloadableRegistries().getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id));
                    got = t.getRandomItems(params);
                } catch (RuntimeException ex) {
                    continue;
                }
                for (ItemStack s : got) {
                    if (perLand <= 0 || s.isEmpty() || s.getItem() instanceof Keys.KeyItem) {
                        continue;
                    }
                    ItemStack c = s.copy();
                    if (c.isStackable()) {
                        c.setCount(Math.min(c.getMaxStackSize(), between(r, 8, 48)));
                    }
                    if (cap(c, r) && !limited.add(c.getItem())) {
                        continue; // already one stack of that: several rolls don't add up to a pile of diamonds
                    }
                    out.add(c);
                    perLand--;
                }
            }
        }
        if (!topUp) {
            out.addAll(stacks(Items.EMERALD, between(r, 16, 32)));
        }
        return out;
    }
}
