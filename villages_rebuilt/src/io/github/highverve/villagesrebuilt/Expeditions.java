package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.configurations.BlockColumnConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.SimpleBlockConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;

/**
 * Expeditions: once a village has ten villagers, a few of them can be sent out for the day to a land nearby (lumbering,
 * mining, foraging, hunting) or to the Emerald Mines. What they bring back comes from what that land really grows and
 * holds (its trees, ores, plants and animals, from any mod), into the Storehouse's Expeditions chest; the mines' emeralds
 * go to the treasury. They walk out of the village, are gone (stored) while away, and walk back in. Nobody dies; someone
 * may come back hurt, with less. Up to three out at once. Sent by an Advisor, the Elder or the Voyager; a repeat sends the
 * same one every morning (waiting while there aren't enough villagers). With no player Voyager, the village sends its own
 * now and then: the Elder mostly to the mines, a villager Voyager anywhere.
 */
final class Expeditions {
    private Expeditions() {
    }

    static final String MINES = "mines", TRADE = "trade", RAID = "raid", LUMBER = "lumber", MINE = "mine", FORAGE = "forage",
            HUNT = "hunt", FISH = "fish", DIG = "dig";
    private static final List<String> ACTS = List.of(LUMBER, MINE, FORAGE, HUNT, FISH, DIG);

    /** The pinned trips: not to any one land. */
    static boolean pinned(String act) {
        return act.equals(MINES) || act.equals(TRADE) || act.equals(RAID);
    }
    /** Beyond this, a trip takes a day and a night (and brings more back). */
    private static final int FAR = 512;

    // ---------------------------------------------------------------- state

    static final class Member {
        String id = "", name = "", nbt = "";
        boolean hurt;
    }

    static final class Plan {
        String biome = "", act = "", place = "";
        /** The realm (dimension) it goes to: "" for the village's own. */
        String dim = "";
        int dist;
        double angle;
        int size = 2;
        String by = "";
        boolean paused;
        /** A repeat: the day it last went out. */
        long lastDay = -1;
    }

    static final class Trip {
        Plan plan = new Plan();
        String dim = "";
        int bx, by, bz;
        /** "waiting" (sets out in the morning), "leaving", "away". */
        String state = "waiting";
        List<Member> party = new ArrayList<>();
        long departAt, leftAt, backAt;
    }

    static final class Book {
        List<Trip> trips = new ArrayList<>();
        List<Plan> repeats = new ArrayList<>();
        /** Old saves: one trip and one repeat at most. */
        Trip trip;
        Plan repeat;
        long lastDay = -1, lastAuto = -1;
        /** How many of its own the village sent on {@link #lastAuto} (two a day at 20 villagers). */
        int autoToday;
        boolean toldPaused;
    }

    /** Expeditions out at once (and repeats kept). */
    static final int MAX = 3;

    private static Map<String, Book> all() {
        return LifeState.data.expeditions;
    }

    private static Book book(ServerLevel level, BlockPos bell) {
        Book b = all().computeIfAbsent(Builds.vkey(level, Crimes.main(level, bell)), k -> new Book());
        upgrade(b);
        return b;
    }

    /** An old save's single trip and repeat move into the lists. */
    private static void upgrade(Book b) {
        if (b.trips == null) {
            b.trips = new ArrayList<>();
        }
        if (b.repeats == null) {
            b.repeats = new ArrayList<>();
        }
        if (b.trip != null) {
            b.trips.add(b.trip);
            b.trip = null;
        }
        if (b.repeat != null) {
            b.repeats.add(b.repeat);
            b.repeat = null;
        }
    }

    /** Players' party size and repeat choice for the next send. */
    private static final Map<UUID, Integer> SIZE = new HashMap<>();
    private static final Set<UUID> REPEAT = new HashSet<>();
    private static final Map<UUID, String> PICK = new HashMap<>();
    /** The realm each player is looking at ("" or absent: the village's own). */
    private static final Map<UUID, String> DIMSEL = new HashMap<>();
    private static final Map<String, Scan> SCANS = new HashMap<>();
    private static final Map<String, Map<String, List<Entry>>> POOLS = new HashMap<>();

    static void clear() {
        SIZE.clear();
        REPEAT.clear();
        PICK.clear();
        DIMSEL.clear();
        REALM_LANDS.clear();
        SHOWS.clear();
        LISTINGS = null;
        CHESTS = null;
        endSeen = false;
        SCANS.clear();
        POOLS.clear();
    }

    // ---------------------------------------------------------------- the lands around

    record Land(String id, String name, int dist, double angle, Holder<Biome> biome, boolean extra, String dim) {
        Land(String id, String name, int dist, double angle, Holder<Biome> biome, boolean extra) {
            this(id, name, dist, angle, biome, extra, "");
        }
    }

    private record Scan(List<Land> near, List<Land> farther) {
    }

    private static final int[] RADII = {0, 96, 160, 256, 384, 512, 640, 768, 1024, 1280, 1536, 1792, 2048, 2560, 3072, 3584, 4096};
    /** The nearest lands listed, and how many farther ones (a new few every few days) besides. */
    private static final int NEAR = 15, FARTHER = 5, ROTATE_DAYS = 3;

    /**
     * The lands near the village: the 15 nearest (any within 1024 blocks, big ones out to 2048), then 5 farther ones,
     * a new pick every three days (out to 4096). Biomes never move, so the scan is done once each time the world loads.
     */
    static List<Land> lands(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        String key = Builds.vkey(level, main);
        Scan s = SCANS.get(key);
        if (s == null) {
            s = scan(level, main);
            SCANS.put(key, s);
        }
        List<Land> out = new ArrayList<>(s.near());
        List<Land> pick = new ArrayList<>(s.farther());
        long turn = level.getDayTime() / 24000L / ROTATE_DAYS;
        java.util.Collections.shuffle(pick, new java.util.Random(key.hashCode() * 31L + turn));
        pick = new ArrayList<>(pick.subList(0, Math.min(FARTHER, pick.size())));
        pick.sort(Comparator.comparingInt(Land::dist));
        out.addAll(pick);
        return out;
    }

    /** Days until the farther lands change. */
    static int rotateIn(ServerLevel level) {
        return (int) (ROTATE_DAYS - (level.getDayTime() / 24000L) % ROTATE_DAYS);
    }

    private static Scan scan(ServerLevel level, BlockPos main) {
        Map<String, Land> near = new LinkedHashMap<>();
        Map<String, Integer> seen = new HashMap<>();
        for (int r : RADII) {
            int dirs = r == 0 ? 1 : 16;
            for (int i = 0; i < dirs; i++) {
                double a = Math.PI * 2 * i / dirs;
                int x = main.getX() + (int) Math.round(Math.sin(a) * r), z = main.getZ() - (int) Math.round(Math.cos(a) * r);
                Holder<Biome> b = level.getBiome(new BlockPos(x, Math.max(main.getY(), 64), z));
                String id = b.unwrapKey().map(k -> k.location().toString()).orElse(null);
                if (id == null) {
                    continue;
                }
                seen.merge(id, 1, Integer::sum);
                if (!near.containsKey(id)) {
                    near.put(id, new Land(id, pretty(id), r, a, b, false));
                }
            }
        }
        List<Land> close = new ArrayList<>(), far = new ArrayList<>();
        for (Land l : near.values()) {
            if (pools(level, l).isEmpty()) {
                continue;
            }
            if (l.dist() <= 1024 || l.dist() <= 2048 && seen.get(l.id()) >= 3) {
                close.add(l);
            } else {
                far.add(new Land(l.id(), l.name(), l.dist(), l.angle(), l.biome(), true));
            }
        }
        close.sort(Comparator.comparingInt(Land::dist));
        while (close.size() > NEAR) {
            Land l = close.remove(close.size() - 1);
            far.add(new Land(l.id(), l.name(), l.dist(), l.angle(), l.biome(), true));
        }
        return new Scan(close, far);
    }

    static String pretty(String id) {
        String p = id.substring(id.indexOf(':') + 1);
        p = p.substring(p.lastIndexOf('/') + 1);
        StringBuilder b = new StringBuilder();
        for (String w : p.split("_")) {
            if (!w.isEmpty()) {
                b.append(b.length() > 0 ? " " : "").append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
            }
        }
        return b.toString();
    }

    static String direction(double a) {
        String[] n = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};
        int i = (int) Math.round(Math.toDegrees(a) / 45.0);
        return n[((i % 8) + 8) % 8];
    }

    private static String where(int dist, double angle) {
        return dist < 64 ? "around the village" : "~" + (dist / 50 * 50) + " blocks " + direction(angle);
    }

    private static String where(Land l) {
        return l.dim().isEmpty() ? where(l.dist(), l.angle()) : "through the portal";
    }

    private static String back(int dist) {
        return dist >= FAR ? "back tomorrow morning" : "back by evening";
    }

    // ---------------------------------------------------------------- what a land holds

    /** One thing an expedition might bring back: a block (by its drops), an item, or an animal (by its loot). */
    record Entry(String kind, Object what, double weight, int min, int max, List<String> shows) {
    }

    /** By activity: what this land can give, from its own trees, ores, plants and animals. */
    static Map<String, List<Entry>> pools(ServerLevel level, Land land) {
        Map<String, List<Entry>> cached = POOLS.get(land.id());
        if (cached != null) {
            return cached;
        }
        Map<String, Map<Object, double[]>> acc = new HashMap<>();
        Biome b = land.biome().value();
        Holder<Biome> bh = land.biome();
        boolean water = bh.is(BiomeTags.IS_OCEAN) || bh.is(BiomeTags.IS_DEEP_OCEAN) || bh.is(BiomeTags.IS_RIVER);
        RandomSource rng = RandomSource.create(land.id().hashCode());
        String biomeNs = land.id().substring(0, land.id().indexOf(':'));
        try {
            for (HolderSet<PlacedFeature> step : b.getGenerationSettings().features()) {
                for (Holder<PlacedFeature> pf : step) {
                    String ns = pf.unwrapKey().map(k -> k.location().getNamespace()).orElse(biomeNs);
                    double freq = frequency(pf.value()) * (ns.equals("minecraft") ? 1.0 : 0.1); // mod worldgen: rare
                    pf.value().feature().value().getFeatures().forEach(cf -> read(cf, freq, rng, acc));
                }
            }
        } catch (Throwable e) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Could not read the land {}: {}", land.id(), e.toString());
        }
        Map<String, List<Entry>> out = new LinkedHashMap<>();
        if (land.dim().equals("minecraft:the_end") && !land.id().equals("minecraft:the_end")) {
            // the outer islands: chorus groves and end stone (their features can't be read)
            add(acc, FORAGE, "minecraft:chorus_fruit", 10);
            add(acc, FORAGE, "minecraft:chorus_flower", 0.5);
            add(acc, MINE, net.minecraft.world.level.block.Blocks.END_STONE.defaultBlockState(), 10);
        }
        if (water) {
            acc.clear(); // open water: fishing only
        }
        // lumbering: logs, their saplings, sticks (and apples from oaks)
        Map<Object, double[]> lum = acc.getOrDefault(LUMBER, Map.of());
        if (!lum.isEmpty()) {
            List<Entry> l = new ArrayList<>();
            double logs = 0;
            for (var en : lum.entrySet()) {
                String id = (String) en.getKey();
                double w = en.getValue()[0];
                if (id.startsWith("sapling|")) {
                    l.add(new Entry("item", id.substring(8), w * 0.35, 1, 2, List.of(id.substring(8))));
                } else if (id.equals("minecraft:apple")) {
                    l.add(new Entry("item", id, w * 0.12, 1, 3, List.of(id)));
                } else {
                    l.add(new Entry("item", id, w, 3, 8, List.of(id)));
                    logs += w;
                }
            }
            if (logs > 0) {
                l.add(new Entry("item", "minecraft:stick", logs * 0.25, 2, 6, List.of("minecraft:stick")));
                out.put(LUMBER, l);
            }
        }
        for (String act : List.of(MINE, FORAGE)) {
            Map<Object, double[]> m = acc.getOrDefault(act, Map.of());
            if (m.isEmpty()) {
                continue;
            }
            double total = m.values().stream().mapToDouble(x -> x[0]).sum();
            List<Entry> l = new ArrayList<>();
            for (var en : m.entrySet()) {
                boolean common = en.getValue()[0] / total > 0.12;
                if (en.getKey() instanceof String id) {
                    l.add(new Entry("item", id, en.getValue()[0], 1, common ? 4 : 2, List.of(id)));
                    continue;
                }
                List<String> shows = dropsOf(level, (BlockState) en.getKey());
                if (shows.isEmpty()) {
                    continue;
                }
                // what breaking it gives (raw iron, not iron ore; seeds from grass)
                boolean ore = act.equals(MINE) && ((BlockState) en.getKey()).is(net.neoforged.neoforge.common.Tags.Blocks.ORES);
                if (ore) { // what a mining party goes for: found more often, brought back by the handful
                    l.add(new Entry("block", en.getKey(), en.getValue()[0] * 3, 2, 5, shows));
                } else {
                    l.add(new Entry("block", en.getKey(), en.getValue()[0], common ? 2 : 1, common ? 6 : 2, shows));
                }
            }
            if (act.equals(MINE) && !l.isEmpty()) {
                l.add(new Entry("item", "minecraft:flint", total * 0.12, 1, 2, List.of("minecraft:flint"))); // sifted gravel
            }
            if (act.equals(FORAGE) && !l.isEmpty() && b.hasPrecipitation() && b.getBaseTemperature() > 0.2f) {
                l.add(new Entry("item", "minecraft:wheat_seeds", total * 0.08, 1, 4, List.of("minecraft:wheat_seeds")));
            }
            if (!l.isEmpty()) {
                out.put(act, l);
            }
        }
        List<Entry> hunt = new ArrayList<>();
        List<MobSpawnSettings.SpawnerData> game = new ArrayList<>();
        try {
            game.addAll(b.getMobSettings().getMobs(MobCategory.CREATURE).unwrap());
            if (!land.dim().isEmpty()) {
                game.addAll(b.getMobSettings().getMobs(MobCategory.MONSTER).unwrap()); // other realms: hunting monsters
            }
        } catch (Throwable e) {
            game.clear();
        }
        if (water) {
            game.clear();
        }
        try {
            for (MobSpawnSettings.SpawnerData sd : game) {
                Item egg = net.minecraft.world.item.SpawnEggItem.byId(sd.type);
                hunt.add(new Entry("mob", sd.type, Math.max(1, sd.getWeight().asInt()), 1, 1,
                        egg == null ? List.of() : List.of(BuiltInRegistries.ITEM.getKey(egg).toString())));
            }
        } catch (Throwable e) {
            hunt.clear();
        }
        if (!hunt.isEmpty()) {
            out.put(HUNT, hunt);
        }
        if (water || bh.is(BiomeTags.IS_BEACH) || bh.is(net.neoforged.neoforge.common.Tags.Biomes.IS_SWAMP)) {
            String fishing = "minecraft:gameplay/fishing";
            out.put(FISH, List.of(new Entry("loot", fishing, 1, 1, 1, lootShows(level, fishing))));
        }
        if (sandy(land)) {
            List<Entry> dig = new ArrayList<>();
            for (String[] t : new String[][] {{"minecraft:archaeology/desert_pyramid", "3"}, {"minecraft:archaeology/desert_well", "2"},
                    {"minecraft:archaeology/trail_ruins_common", "2"}, {"minecraft:archaeology/trail_ruins_rare", "0.4"}}) {
                List<String> shows = lootShows(level, t[0]);
                if (!shows.isEmpty()) {
                    dig.add(new Entry("loot", t[0], Double.parseDouble(t[1]), 1, 1, shows));
                }
            }
            dig.add(new Entry("item", "minecraft:sand", 4, 2, 6, List.of("minecraft:sand")));
            List<String> patterns = new ArrayList<>();
            for (Item it : BuiltInRegistries.ITEM) {
                if (it instanceof net.minecraft.world.item.BannerPatternItem) {
                    patterns.add(BuiltInRegistries.ITEM.getKey(it).toString());
                }
            }
            for (String pat : patterns) {
                dig.add(new Entry("item", pat, 0.5 / patterns.size(), 1, 1, List.of(pat)));
            }
            dig.add(new Entry("book", "", 0.35, 1, 1, List.of("minecraft:enchanted_book")));
            out.put(DIG, dig);
        }
        POOLS.put(land.id(), out);
        return out;
    }

    private static void add(Map<String, Map<Object, double[]>> acc, String act, Object what, double w) {
        if (w > 0) {
            acc.computeIfAbsent(act, k -> new LinkedHashMap<>()).computeIfAbsent(what, k -> new double[1])[0] += w;
        }
    }

    private static void read(ConfiguredFeature<?, ?> cf, double freq, RandomSource rng, Map<String, Map<Object, double[]>> acc) {
        Object c = cf.config();
        if (c instanceof TreeConfiguration t) {
            Block log = t.trunkProvider.getState(rng, BlockPos.ZERO).getBlock();
            Block leaves = t.foliageProvider.getState(rng, BlockPos.ZERO).getBlock();
            String logId = BuiltInRegistries.BLOCK.getKey(log).toString(), leafId = BuiltInRegistries.BLOCK.getKey(leaves).toString();
            if (log.asItem() == Items.AIR) {
                return;
            }
            add(acc, LUMBER, BuiltInRegistries.ITEM.getKey(log.asItem()).toString(), freq);
            String sap = sapling(leafId, logId);
            if (sap != null) {
                add(acc, LUMBER, "sapling|" + sap, freq);
            }
            if (leafId.equals("minecraft:oak_leaves") || leafId.equals("minecraft:dark_oak_leaves")) {
                add(acc, LUMBER, "minecraft:apple", freq);
                add(acc, FORAGE, "minecraft:apple", freq * 0.3);
            }
            for (var d : t.decorators) {
                String dn = d.getClass().getSimpleName();
                if (dn.contains("Cocoa")) {
                    add(acc, FORAGE, "minecraft:cocoa_beans", freq);
                } else if (dn.contains("Beehive")) { // bee nests: honeycomb and honey
                    add(acc, FORAGE, "minecraft:honeycomb", freq * 0.6);
                    add(acc, FORAGE, "minecraft:honey_bottle", freq * 0.4);
                }
            }
        } else if (c instanceof net.minecraft.world.level.levelgen.feature.HugeFungusConfiguration h) {
            for (BlockState st : new BlockState[] {h.stemState, h.hatState, h.decorState}) {
                if (st != null && st.getBlock().asItem() != Items.AIR) {
                    add(acc, LUMBER, BuiltInRegistries.ITEM.getKey(st.getBlock().asItem()).toString(), freq);
                }
            }
            String stem = BuiltInRegistries.BLOCK.getKey(h.stemState.getBlock()).toString();
            String fungus = stem.replace("_stem", "_fungus");
            ResourceLocation fr = ResourceLocation.tryParse(fungus);
            if (!fungus.equals(stem) && fr != null && BuiltInRegistries.ITEM.containsKey(fr)) {
                add(acc, LUMBER, "sapling|" + fungus, freq);
            }
        } else if (c instanceof OreConfiguration o) {
            for (OreConfiguration.TargetBlockState t : o.targetStates) {
                add(acc, MINE, t.state, freq * Math.max(1, o.size));
            }
        } else if (c instanceof SimpleBlockConfiguration s) {
            for (BlockState st : states(s.toPlace(), rng)) {
                plant(acc, st, freq);
            }
        } else if (c instanceof BlockColumnConfiguration bc) {
            for (BlockColumnConfiguration.Layer layer : bc.layers()) {
                for (BlockState st : states(layer.state(), rng)) {
                    plant(acc, st, freq);
                }
            }
        }
    }

    /** Every block a provider can place (a flower patch picks among several). */
    private static Set<BlockState> states(net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider p,
            RandomSource rng) {
        Set<BlockState> out = new java.util.LinkedHashSet<>();
        for (int i = 0; i < 16; i++) {
            try {
                out.add(p.getState(rng, new BlockPos(i * 37, 64, i * 53)));
            } catch (Throwable e) {
                break;
            }
        }
        return out;
    }

    /** A block placed as a plant: forage, unless it's really stone (to mining) or earth, wood or leaves (neither). */
    private static void plant(Map<String, Map<Object, double[]>> acc, BlockState st, double freq) {
        if (st.isAir() || !st.getFluidState().isEmpty() || st.is(net.minecraft.tags.BlockTags.LOGS)
                || st.is(net.minecraft.tags.BlockTags.LEAVES) || st.is(net.minecraft.tags.BlockTags.DIRT)) {
            return;
        }
        if (st.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE)) {
            add(acc, MINE, st, freq);
        } else if (!st.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_SHOVEL)) {
            add(acc, FORAGE, st, freq);
        }
    }

    /** Sand country, by its tags or (for mods that don't tag it) its name; never a beach. */
    private static boolean sandy(Land land) {
        Holder<Biome> b = land.biome();
        if (b.is(BiomeTags.IS_BEACH) || b.is(net.neoforged.neoforge.common.Tags.Biomes.IS_BEACH)) {
            return false;
        }
        String path = land.id().substring(land.id().indexOf(':') + 1);
        return b.is(net.neoforged.neoforge.common.Tags.Biomes.IS_DESERT) || b.is(BiomeTags.IS_BADLANDS)
                || b.is(net.neoforged.neoforge.common.Tags.Biomes.IS_BADLANDS) || path.contains("desert") || path.contains("dune")
                || path.contains("badlands") || path.contains("mesa") || path.contains("outback");
    }

    /** One roll of a loot table: a fishing catch, a brushed find, a chest's contents. */
    static List<ItemStack> lootRoll(ServerLevel level, BlockPos at, String table) {
        try {
            var key = ResourceKey.create(Registries.LOOT_TABLE, ResourceLocation.parse(table));
            LootTable t = level.getServer().reloadableRegistries().getLootTable(key);
            String path = table.substring(table.indexOf(':') + 1);
            var set = path.startsWith("gameplay/fishing") ? LootContextParamSets.FISHING
                    : path.startsWith("archaeology/") ? LootContextParamSets.ARCHAEOLOGY : LootContextParamSets.CHEST;
            ItemStack tool = set == LootContextParamSets.FISHING ? new ItemStack(Items.FISHING_ROD) : new ItemStack(Items.BRUSH);
            for (int withTool = 0; withTool < 2; withTool++) {
                try {
                    LootParams.Builder lb = new LootParams.Builder(level).withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(at));
                    if ((withTool == 0) == (set == LootContextParamSets.FISHING)) {
                        lb.withParameter(LootContextParams.TOOL, tool);
                    }
                    return new ArrayList<>(t.getRandomItems(lb.create(set)));
                } catch (IllegalArgumentException | IllegalStateException e) {
                    // the other way round (with or without a tool)
                }
            }
        } catch (Throwable e) {
            // a table a mod made odd
        }
        return new ArrayList<>();
    }

    /** What a loot table can give, from a few rolls. */
    private static final Map<String, List<String>> SHOWS = new HashMap<>();

    private static List<String> lootShows(ServerLevel level, String table) {
        List<String> known = SHOWS.get(table);
        if (known != null) {
            return known;
        }
        Set<String> out = new java.util.LinkedHashSet<>();
        for (int i = 0; i < 40; i++) {
            for (ItemStack s : lootRoll(level, level.getSharedSpawnPos(), table)) {
                out.add(BuiltInRegistries.ITEM.getKey(s.getItem()).toString());
            }
        }
        List<String> list = new ArrayList<>(out);
        SHOWS.put(table, list);
        return list;
    }

    /** What breaking a block by hand can give (a few tries, for the chancy ones). */
    private static List<String> dropsOf(ServerLevel level, BlockState st) {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (int i = 0; i < 24; i++) {
            try {
                for (ItemStack s : Block.getDrops(st, level, level.getSharedSpawnPos(), null)) {
                    if (!s.isEmpty()) {
                        out.add(BuiltInRegistries.ITEM.getKey(s.getItem()).toString());
                    }
                }
            } catch (Throwable e) {
                break;
            }
        }
        return new ArrayList<>(out);
    }

    /** The sapling that goes with a tree: from its leaves (oak_leaves -> oak_sapling), else its log. */
    private static String sapling(String leaves, String log) {
        List<String> tries = new ArrayList<>();
        tries.add(leaves.replace("_leaves", "_sapling"));
        tries.add(log.replace("_log", "_sapling").replace("_stem", "_sapling"));
        if (log.equals("minecraft:mangrove_log")) {
            tries.add(0, "minecraft:mangrove_propagule");
        }
        if (leaves.equals("minecraft:azalea_leaves") || leaves.equals("minecraft:flowering_azalea_leaves")) {
            tries.add(0, "minecraft:azalea");
        }
        for (String t : tries) {
            ResourceLocation rl = ResourceLocation.tryParse(t);
            if (rl != null && BuiltInRegistries.ITEM.containsKey(rl) && !t.equals(leaves) && !t.equals(log)) {
                return t;
            }
        }
        return null;
    }

    /** How often a feature is placed in a chunk, read off its placement (count, rarity, noise counts). */
    private static double frequency(PlacedFeature pf) {
        double f = 1;
        for (PlacementModifier m : pf.placement()) {
            try {
                String kind = m.getClass().getSimpleName();
                List<Integer> ints = new ArrayList<>();
                net.minecraft.util.valueproviders.IntProvider prov = null;
                for (Class<?> c = m.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (java.lang.reflect.Field fl : c.getDeclaredFields()) {
                        if (java.lang.reflect.Modifier.isStatic(fl.getModifiers())) {
                            continue;
                        }
                        fl.setAccessible(true);
                        Object v = fl.get(m);
                        if (v instanceof net.minecraft.util.valueproviders.IntProvider ip && prov == null) {
                            prov = ip;
                        } else if (v instanceof Integer i) {
                            ints.add(i);
                        }
                    }
                }
                if (kind.equals("RarityFilter") && !ints.isEmpty()) {
                    f /= Math.max(1, ints.get(0));
                } else if (kind.equals("NoiseThresholdCountPlacement") && ints.size() >= 2) {
                    f *= Math.max(0.1, (ints.get(0) + ints.get(1)) / 2.0);
                } else if (kind.equals("NoiseBasedCountPlacement")) {
                    f *= 4;
                } else if (prov != null && (kind.contains("Count") || kind.equals("CountPlacement"))) {
                    f *= Math.max(0.1, (prov.getMinValue() + prov.getMaxValue()) / 2.0);
                }
            } catch (Throwable e) {
                // an odd modifier: leave the frequency as it is
            }
        }
        return f;
    }

    /** A few things each kind of trip could bring back, for the page. */
    private static List<String> sample(Map<String, List<Entry>> pools, String act) {
        List<Entry> pool = new ArrayList<>(pools.getOrDefault(act, List.of()));
        pool.sort(Comparator.comparingDouble(Entry::weight).reversed());
        Set<String> out = new java.util.LinkedHashSet<>();
        for (Entry e : pool) {
            out.addAll(e.shows());
        }
        return new ArrayList<>(out);
    }

    /** Up to six icons, then "+N" naming the rest when pointed at. */
    private static List<String> icons(List<String> all) {
        if (all.size() <= 7) {
            return all;
        }
        List<String> out = new ArrayList<>(all.subList(0, 6));
        out.add(Net.MORE + String.join(",", all.subList(6, all.size())));
        return out;
    }

    // ---------------------------------------------------------------- loot

    private static List<ItemStack> roll(ServerLevel level, BlockPos at, List<Entry> pool, int rolls) {
        List<ItemStack> out = new ArrayList<>();
        double total = pool.stream().mapToDouble(Entry::weight).sum();
        RandomSource r = level.random;
        for (int i = 0; i < rolls && total > 0; i++) {
            double pick = r.nextDouble() * total;
            Entry e = pool.get(pool.size() - 1);
            for (Entry x : pool) {
                pick -= x.weight();
                if (pick <= 0) {
                    e = x;
                    break;
                }
            }
            int k = Mth.nextInt(r, e.min(), e.max());
            try {
                switch (e.kind()) {
                    case "item" -> {
                        Item it = BuiltInRegistries.ITEM.get(ResourceLocation.parse((String) e.what()));
                        if (it != Items.AIR) {
                            out.add(new ItemStack(it, k));
                        }
                    }
                    case "loot" -> out.addAll(lootRoll(level, at, (String) e.what()));
                    case "book" -> out.add(net.minecraft.world.item.enchantment.EnchantmentHelper.enchantItem(r,
                            new ItemStack(Items.BOOK), Mth.nextInt(r, 5, 30), level.registryAccess(), java.util.Optional.empty()));
                    case "block" -> {
                        List<ItemStack> drops = List.of();
                        for (int t = 0; t < 4 && drops.isEmpty(); t++) {
                            drops = Block.getDrops((BlockState) e.what(), level, at, null);
                        }
                        for (ItemStack s : drops) {
                            s.setCount(Math.min(s.getMaxStackSize(), s.getCount() * k));
                            out.add(s);
                        }
                    }
                    default -> {
                        Entity ent = ((EntityType<?>) e.what()).create(level);
                        for (int beast = 0; beast < 2 && ent instanceof LivingEntity le; beast++) { // two of them a roll
                            LootTable t = level.getServer().reloadableRegistries().getLootTable(le.getLootTable());
                            LootParams lp = new LootParams.Builder(level).withParameter(LootContextParams.THIS_ENTITY, le)
                                    .withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(at))
                                    .withParameter(LootContextParams.DAMAGE_SOURCE, level.damageSources().generic())
                                    .create(LootContextParamSets.ENTITY);
                            out.addAll(t.getRandomItems(lp));
                        }
                        Item egg = net.minecraft.world.item.SpawnEggItem.byId((EntityType<?>) e.what());
                        if (egg != null && r.nextDouble() < 0.02) {
                            out.add(new ItemStack(egg)); // now and then, one brought back alive
                        }
                    }
                }
            } catch (Throwable ex) {
                // something a mod made odd: that one comes back empty
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- who can go

    static int villagers(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        int n = level.getEntitiesOfClass(Villager.class, new net.minecraft.world.phys.AABB(main).inflate(64, 24, 64),
                Membership.mine(level, main, Villager::isAlive)).size();
        for (Trip t : book(level, main).trips) {
            if (t.state.equals("away")) {
                n += t.party.size();
            }
        }
        return n;
    }

    static boolean open(ServerLevel level, BlockPos bell) {
        return LifeSettings.get().expeditions && villagers(level, bell) >= LifeSettings.get().expeditionVillagers;
    }

    /** Grown villagers free to go (not the elder, not asleep): those without a trade first. */
    private static List<Villager> free(ServerLevel level, BlockPos bell) {
        var elder = Elder.elder(level, bell);
        Set<String> going = new HashSet<>();
        for (Trip t : book(level, bell).trips) {
            for (Member m : t.party) {
                going.add(m.id);
            }
        }
        List<Villager> out = new ArrayList<>();
        for (Villager v : Laws.folk(level, bell)) {
            if (v != elder && !v.isSleeping() && !GuardCompat.isGuard(v) && !going.contains(v.getUUID().toString())) {
                out.add(v);
            }
        }
        java.util.Collections.shuffle(out);
        out.sort(Comparator.comparingInt(v -> {
            VillagerProfession pr = v.getVillagerData().getProfession();
            return pr == VillagerProfession.NONE || pr == VillagerProfession.NITWIT ? 0 : 1;
        }));
        return out;
    }

    // ---------------------------------------------------------------- sending

    private static String what(Plan p) {
        return switch (p.act) {
            case MINES -> "to the Emerald Mines";
            case TRADE -> "to trade with neighbouring villages";
            case RAID -> "to raid old dungeons";
            case FISH -> "fishing in the " + p.place;
            case DIG -> "digging for relics in the " + p.place;
            case LUMBER -> "lumbering in the " + p.place;
            case MINE -> "mining in the " + p.place;
            case FORAGE -> "foraging in the " + p.place;
            default -> "hunting in the " + p.place;
        };
    }

    static String actName(String act) {
        return switch (act) {
            case MINES -> "Emerald Mines";
            case TRADE -> "Neighbouring Villages";
            case RAID -> "Dungeon Raiding";
            case FISH -> "Fishing";
            case DIG -> "Archaeology";
            case LUMBER -> "Lumbering";
            case MINE -> "Mining";
            case FORAGE -> "Foraging";
            default -> "Hunting";
        };
    }

    private static String actIcon(String act) {
        return switch (act) {
            case MINES -> "minecraft:emerald";
            case TRADE -> "minecraft:bell";
            case RAID -> "minecraft:chest";
            case FISH -> "minecraft:fishing_rod";
            case DIG -> "minecraft:brush";
            case LUMBER -> "minecraft:iron_axe";
            case MINE -> "minecraft:iron_pickaxe";
            case FORAGE -> "minecraft:sweet_berries";
            default -> "minecraft:bow";
        };
    }

    private static String risk(String act, int dist, boolean realm) {
        double r = injury(act, dist, realm);
        return r < 0.08 ? "little risk" : r < 0.15 ? "some risk" : "risky";
    }

    private static double injury(String act, int dist, boolean realm) {
        double r = switch (act) {
            case RAID -> 0.3;
            case HUNT -> 0.2;
            case TRADE, FISH -> 0.04;
            case DIG -> 0.08;
            case MINE -> 0.15;
            case MINES -> 0.12;
            case LUMBER -> 0.1;
            default -> 0.06;
        };
        return r + (dist >= FAR ? 0.05 : 0) + (realm ? 0.1 : 0);
    }

    /** The mines lie in one direction from each village, always. */
    private static double minesAngle(ServerLevel level, BlockPos main) {
        return (Math.floorMod(Builds.vkey(level, main).hashCode(), 360)) * Math.PI / 180;
    }

    private static Plan minesPlan(ServerLevel level, BlockPos main, int size, String by) {
        Plan p = new Plan();
        p.act = MINES;
        p.place = "Emerald Mines";
        p.dist = 300;
        p.angle = minesAngle(level, main);
        p.size = size;
        p.by = by;
        return p;
    }

    private static Plan landPlan(Land l, String act, int size, String by) {
        Plan p = new Plan();
        p.biome = l.id();
        p.act = act;
        p.place = l.name();
        p.dist = l.dist();
        p.angle = l.angle();
        p.size = size;
        p.by = by;
        p.dim = l.dim();
        return p;
    }

    private static Plan pinnedPlan(ServerLevel level, BlockPos main, String act, int size, String by) {
        if (act.equals(MINES)) {
            return minesPlan(level, main, size, by);
        }
        Plan p = new Plan();
        p.act = act;
        p.place = act.equals(TRADE) ? "neighbouring villages" : "old dungeons";
        p.dist = act.equals(TRADE) ? 400 : 800;
        p.angle = minesAngle(level, main) + (act.equals(TRADE) ? 2.1 : 4.2);
        p.size = size;
        p.by = by;
        return p;
    }

    private static Plan copy(Plan o) {
        Plan p = new Plan();
        p.biome = o.biome;
        p.act = o.act;
        p.place = o.place;
        p.dist = o.dist;
        p.angle = o.angle;
        p.size = o.size;
        p.by = o.by;
        p.dim = o.dim == null ? "" : o.dim;
        return p;
    }

    /** Sends an expedition: null if it's set out (or will in the morning), else why not. */
    static String send(ServerLevel level, BlockPos bell, Plan plan) {
        BlockPos main = Crimes.main(level, bell);
        Book b = book(level, main);
        long day = level.getDayTime() / 24000L, tod = level.getDayTime() % 24000L;
        if (!open(level, main)) {
            return "Expeditions need " + LifeSettings.get().expeditionVillagers + " villagers.";
        }
        if (b.trips.size() >= MAX) {
            return "Three expeditions are out already.";
        }
        boolean tomorrow = tod >= 9000;
        List<Villager> free = free(level, main);
        if (free.size() < plan.size) {
            return free.isEmpty() ? "Nobody's free to go." : "Only " + free.size() + " can go right now.";
        }
        Trip t = new Trip();
        t.plan = plan;
        t.dim = level.dimension().location().toString();
        t.bx = main.getX();
        t.by = main.getY();
        t.bz = main.getZ();
        if (tomorrow) {
            t.state = "waiting";
            t.departAt = (day + 1) * 24000L + 1000;
        } else {
            depart(level, main, b, t, free);
        }
        b.trips.add(t);
        LifeState.save();
        return null;
    }

    private static BlockPos exit(ServerLevel level, BlockPos main, double angle) {
        int x = main.getX() + (int) Math.round(Math.sin(angle) * 44), z = main.getZ() - (int) Math.round(Math.cos(angle) * 44);
        BlockPos p = new BlockPos(x, main.getY(), z);
        if (level.hasChunkAt(p)) {
            return level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p);
        }
        return p;
    }

    private static void depart(ServerLevel level, BlockPos main, Book b, Trip t, List<Villager> free) {
        t.party.clear();
        for (int i = 0; i < Math.min(t.plan.size, free.size()); i++) {
            Member m = new Member();
            m.id = free.get(i).getUUID().toString();
            m.name = free.get(i).getName().getString();
            t.party.add(m);
        }
        t.state = "leaving";
        t.leftAt = level.getDayTime();
        long day = level.getDayTime() / 24000L, tod = level.getDayTime() % 24000L;
        b.lastDay = day;
        t.backAt = t.plan.dist >= FAR ? (day + 1) * 24000L + 1500 : day * 24000L + Math.max(11000, tod + 3000);
        tell(level, main, namesG(t) + (t.party.size() == 1 ? " sets" : " set") + " out " + whatG(t.plan) + ", "
                + back(t.plan.dist) + ".", ChatFormatting.GOLD);
        Treasury.note(level, main, names(t) + " went " + what(t.plan) + (t.plan.by.isEmpty() ? "" : " (sent by " + t.plan.by + ")"));
    }

    private static String names(Trip t) {
        List<String> n = t.party.stream().map(m -> m.name).toList();
        if (n.size() <= 1) {
            return n.isEmpty() ? "Nobody" : n.get(0);
        }
        return String.join(", ", n.subList(0, n.size() - 1)) + " and " + n.get(n.size() - 1);
    }

    /** The party's names, each as a gold accent (for messages). */
    private static String namesG(Trip t) {
        List<String> n = t.party.stream().map(m -> Msg.g(m.name)).toList();
        if (n.size() <= 1) {
            return n.isEmpty() ? "Nobody" : n.get(0);
        }
        return String.join(", ", n.subList(0, n.size() - 1)) + " and " + n.get(n.size() - 1);
    }

    /** {@link #what} with the place picked out in gold (for messages). */
    private static String whatG(Plan p) {
        String w = what(p);
        if (p.act.equals(MINES)) {
            return w.replace("Emerald Mines", Msg.g("Emerald Mines"));
        }
        if (p.place != null && !p.place.isEmpty() && w.endsWith(p.place)) {
            return w.substring(0, w.length() - p.place.length()) + Msg.g(p.place);
        }
        return w;
    }

    /** GOLD means an ordinary message: white with its markup. Other colours stay whole-message colours. */
    private static void tell(ServerLevel level, BlockPos main, String msg, ChatFormatting c) {
        Component line = c == ChatFormatting.GOLD ? Msg.of(msg) : Component.literal(msg).withStyle(c);
        for (ServerPlayer p : level.players()) {
            if (p.blockPosition().distSqr(main) < 160 * 160) {
                p.sendSystemMessage(line);
            }
        }
    }

    // ---------------------------------------------------------------- the day's goings-on

    /** Every second: trips leaving, coming home; every five seconds, near players: repeats and the village's own. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 20 != 7 || !LifeSettings.get().expeditions) {
            return;
        }
        for (var en : all().entrySet()) {
            Book bk = en.getValue();
            upgrade(bk);
            for (Trip t : new ArrayList<>(bk.trips)) {
                ServerLevel level = srv.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(t.dim)));
                if (level != null) {
                    step(level, new BlockPos(t.bx, t.by, t.bz), bk, t);
                }
            }
        }
        if (srv.getTickCount() % 100 != 7) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos near = Crimes.bell(level, p.blockPosition(), 64);
            if (near == null) {
                continue;
            }
            BlockPos main = Crimes.main(level, near);
            if (seen.add(Builds.vkey(level, main))) {
                plan(level, main);
            }
        }
    }

    private static void step(ServerLevel level, BlockPos main, Book b, Trip t) {
        long now = level.getDayTime();
        switch (t.state) {
            case "waiting" -> {
                if (now < t.departAt || !level.isPositionEntityTicking(main) || Threats.active(level, main)) {
                    return;
                }
                List<Villager> free = free(level, main);
                if (free.isEmpty()) {
                    if (now > t.departAt + 12000) {
                        b.trips.remove(t); // nobody could go all day
                        LifeState.save();
                    }
                    return;
                }
                depart(level, main, b, t, free);
                LifeState.save();
            }
            case "leaving" -> {
                BlockPos out = exit(level, main, t.plan.angle);
                boolean late = now - t.leftAt > 1200;
                boolean changed = false;
                var it = t.party.iterator();
                while (it.hasNext()) {
                    Member m = it.next();
                    if (!m.nbt.isEmpty()) {
                        continue;
                    }
                    Entity e = level.getEntity(UUID.fromString(m.id));
                    if (!(e instanceof Villager v) || !v.isAlive()) {
                        if (now - t.leftAt > 2400) {
                            it.remove(); // never seen again in time: they stayed home
                            changed = true;
                        }
                        continue;
                    }
                    if (late || v.blockPosition().distSqr(main) > 40 * 40 || v.blockPosition().distSqr(out) < 6 * 6) {
                        CompoundTag tag = new CompoundTag();
                        if (v.save(tag)) {
                            Builds.release(v.getUUID());
                            m.nbt = tag.toString();
                            v.discard();
                            changed = true;
                        }
                    } else {
                        Builds.keepFor(level, v, out, out, 60);
                    }
                }
                if (t.party.isEmpty()) {
                    b.trips.remove(t);
                    LifeState.save();
                    return;
                }
                if (t.party.stream().allMatch(m -> !m.nbt.isEmpty())) {
                    t.state = "away";
                    changed = true;
                }
                if (changed) {
                    LifeState.save();
                }
            }
            case "away" -> {
                if (now < t.leftAt) {
                    t.backAt = now; // time was turned back: they come home now
                }
                if (now >= t.backAt && level.isPositionEntityTicking(main)) {
                    home(level, main, b, t);
                }
            }
            default -> b.trips.remove(t);
        }
    }

    private static void home(ServerLevel level, BlockPos main, Book b, Trip t) {
        BlockPos out = exit(level, main, t.plan.angle);
        if (!level.isPositionEntityTicking(out)) {
            out = main.offset(3, 0, 3);
        }
        RandomSource r = level.random;
        double risk = injury(t.plan.act, t.plan.dist, t.plan.dim != null && !t.plan.dim.isEmpty());
        int hurt = 0;
        List<Villager> back = new ArrayList<>();
        for (Member m : t.party) {
            m.hurt = r.nextDouble() < risk;
            hurt += m.hurt ? 1 : 0;
            try {
                CompoundTag tag = TagParser.parseTag(m.nbt);
                if (level.getEntity(UUID.fromString(m.id)) != null) {
                    continue; // somehow already here
                }
                BlockPos at = out;
                Entity e = EntityType.loadEntityRecursive(tag, level, x -> {
                    x.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, x.getYRot(), x.getXRot());
                    return x;
                });
                if (e instanceof Villager v && level.addFreshEntity(v)) {
                    back.add(v);
                    if (m.hurt) {
                        v.setHealth(Math.max(2, v.getMaxHealth() * 0.4f));
                        v.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 2400));
                        v.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 600));
                    }
                    Builds.keepFor(level, v, main.offset(r.nextInt(7) - 3, 0, r.nextInt(7) - 3), main, 400);
                }
            } catch (Exception ex) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] An expedition member couldn't come home: {}", ex.toString());
            }
        }
        int n = t.party.size();
        boolean empty = n == 1 && hurt == 1 && r.nextDouble() < 0.25;
        double share = n == 0 ? 0 : (n - hurt + 0.5 * hurt) / n;
        String hurtNote = hurt == 0 ? "" : hurt == 1 && n == 1 ? " " + Msg.warn(t.party.get(0).name + " came back hurt.")
                : " " + Msg.warn(String.join(", ", t.party.stream().filter(m -> m.hurt).map(m -> m.name).toList())
                        + (hurt == 1 ? " was" : " were") + " hurt.");
        String head = "**" + namesG(t) + (n == 1 ? " is" : " are") + " back from the " + Msg.g(t.plan.place) + "**";
        if (empty) {
            tell(level, main, head + ", " + Msg.warn("hurt and empty-handed") + ".", ChatFormatting.GOLD);
            Treasury.note(level, main, names(t) + " came back from the " + t.plan.place + " hurt, with nothing");
        } else if (t.plan.act.equals(TRADE)) {
            int em = 0;
            for (Member m : t.party) {
                em += m.hurt ? Mth.nextInt(r, 0, 2) : Mth.nextInt(r, 2, 5);
            }
            em = Math.max(1, em);
            Treasury.add(level, main, em, "traded with neighbouring villages", false);
            List<ItemStack> goods = tradeGoods(level, Math.max(1, (int) Math.round((Mth.nextInt(r, 2, 4) + (n - 1)) * share)));
            int got = store(level, main, goods)[0];
            tell(level, main, head + ": " + Msg.g(em + (em == 1 ? " emerald" : " emeralds")) + " for the treasury and "
                    + Msg.g(got + (got == 1 ? " thing" : " things")) + " in the Expeditions chest." + hurtNote,
                    ChatFormatting.GOLD);
            Treasury.note(level, main, names(t) + " traded with neighbouring villages: " + em + " emeralds, " + got + " goods");
        } else if (t.plan.act.equals(RAID)) {
            List<String> where = new ArrayList<>();
            List<ItemStack> found = new ArrayList<>();
            List<String> tables = chestTables(level);
            int want = (int) Math.round(Mth.nextInt(r, 5, 10) * (1 + 0.5 * (n - 1)) * share);
            for (int tries = 0; tries < 8 && found.size() < want && !tables.isEmpty(); tries++) {
                String tb = tables.get(r.nextInt(tables.size()));
                List<ItemStack> got = lootRoll(level, main, tb);
                if (!got.isEmpty()) {
                    found.addAll(got);
                    String nm = chestName(tb);
                    if (!where.contains(nm)) {
                        where.add(nm);
                    }
                }
            }
            java.util.Collections.shuffle(found, new java.util.Random(r.nextLong()));
            List<ItemStack> keep = new ArrayList<>(found.subList(0, Math.min(Math.max(1, want), found.size())));
            int[] g = store(level, main, keep);
            tell(level, main, head + ": " + Msg.g(g[0] + (g[0] == 1 ? " thing" : " things")) + " in the Expeditions chest"
                    + (where.isEmpty() ? "" : ", from " + String.join(", ", where.subList(0, Math.min(3, where.size()))))
                    + (g[1] > 0 ? " (" + Msg.warn(g[1] + " left behind: the chest is full") + ")" : "") + "." + hurtNote,
                    ChatFormatting.GOLD);
            Treasury.note(level, main, names(t) + " raided old dungeons and brought back " + g[0] + " things");
        } else if (t.plan.act.equals(MINES)) {
            int em = 0;
            int lo = Math.max(1, LifeSettings.get().minesEmeraldsMin), hi = Math.max(lo, LifeSettings.get().minesEmeraldsMax);
            for (Member m : t.party) {
                em += m.hurt ? Mth.nextInt(r, 1, Math.max(1, lo - 1)) : Mth.nextInt(r, lo, hi);
            }
            em = n == 1 && empty ? 0 : Math.max(1, em); // a lone villager hurt may come back with nothing
            Treasury.add(level, main, em, "from the Emerald Mines", false);
            tell(level, main, head + ": " + Msg.g(em + (em == 1 ? " emerald" : " emeralds")) + " for the treasury." + hurtNote,
                    ChatFormatting.GOLD);
        } else {
            Land land = findLand(level, main, t.plan.biome);
            Holder<Biome> bh = land != null ? land.biome() : level.registryAccess().registryOrThrow(Registries.BIOME)
                    .getHolder(ResourceKey.create(Registries.BIOME, ResourceLocation.parse(t.plan.biome))).orElse(null);
            List<ItemStack> loot = new ArrayList<>();
            if (bh != null) {
                Land l = land != null ? land : new Land(t.plan.biome, t.plan.place, t.plan.dist, t.plan.angle, bh, false,
                        t.plan.dim == null ? "" : t.plan.dim);
                List<Entry> pool = pools(level, l).getOrDefault(t.plan.act, List.of());
                double rolls = Mth.nextInt(r, 8, 14) * (1 + 0.5 * (n - 1)) * (t.plan.dist >= FAR ? 1.5 : 1) * share;
                loot = roll(level, main, pool, Math.max(1, (int) Math.round(rolls)));
            }
            Storehouse.Box box = Storehouse.box(level, main, Storehouse.EXPEDITIONS);
            int got = 0, lost = 0;
            for (ItemStack s : loot) {
                int c = s.getCount();
                ItemStack left = box.addItem(s);
                got += c - left.getCount();
                lost += left.getCount();
            }
            box.setChanged();
            tell(level, main, head + ": " + Msg.g(got + (got == 1 ? " thing" : " things")) + " in the Expeditions chest"
                    + (lost > 0 ? " (" + Msg.warn(lost + " left behind: the chest is full") + ")" : "") + "." + hurtNote,
                    ChatFormatting.GOLD);
            Treasury.note(level, main, names(t) + " came back from " + what(t.plan) + " with " + got + " things");
        }
        b.trips.remove(t);
        LifeState.save();
    }

    /** Into the Expeditions chest: {stored, left behind}. */
    private static int[] store(ServerLevel level, BlockPos main, List<ItemStack> items) {
        Storehouse.Box box = Storehouse.box(level, main, Storehouse.EXPEDITIONS);
        int got = 0, lost = 0;
        for (ItemStack s : items) {
            int c = s.getCount();
            ItemStack left = box.addItem(s);
            got += c - left.getCount();
            lost += left.getCount();
        }
        box.setChanged();
        return new int[] {got, lost};
    }

    // ---------------------------------------------------------------- trading and raiding

    private record Listing(VillagerProfession prof, net.minecraft.world.entity.npc.VillagerTrades.ItemListing listing) {
    }

    private static List<Listing> LISTINGS;
    private static List<String> CHESTS;

    /** Goods from what villagers (any trade, any mod's) sell; never maps (finding a structure takes too long). */
    private static List<ItemStack> tradeGoods(ServerLevel level, int n) {
        if (LISTINGS == null) {
            LISTINGS = new ArrayList<>();
            for (var en : net.minecraft.world.entity.npc.VillagerTrades.TRADES.entrySet()) {
                for (var arr : en.getValue().values()) {
                    for (var l : arr) {
                        String c = l.getClass().getName();
                        if (!c.contains("Map") && !c.contains("Treasure") && !c.contains("Explorer")) {
                            LISTINGS.add(new Listing(en.getKey(), l));
                        }
                    }
                }
            }
        }
        List<ItemStack> out = new ArrayList<>();
        RandomSource r = level.random;
        for (int tries = 0; tries < n * 6 && out.size() < n && !LISTINGS.isEmpty(); tries++) {
            Listing l = LISTINGS.get(r.nextInt(LISTINGS.size()));
            try {
                Villager v = EntityType.VILLAGER.create(level);
                if (v == null) {
                    break;
                }
                v.setVillagerData(v.getVillagerData().setProfession(l.prof()));
                var offer = l.listing().getOffer(v, r);
                if (offer != null && !offer.getResult().isEmpty() && !offer.getResult().is(Items.EMERALD)) {
                    out.add(offer.getResult().copy());
                }
            } catch (Throwable e) {
                // an odd trade: try another
            }
        }
        return out;
    }

    /** Every chest loot table (any mod's structures), but villages' and the spawn chest. */
    private static List<String> chestTables(ServerLevel level) {
        if (CHESTS == null) {
            CHESTS = new ArrayList<>();
            for (ResourceLocation rl : level.getServer().reloadableRegistries().getKeys(Registries.LOOT_TABLE)) {
                String p = rl.getPath();
                if (p.contains("chests/") && !p.contains("village") && !p.contains("spawn_bonus")) {
                    CHESTS.add(rl.toString());
                }
            }
        }
        return CHESTS;
    }

    /** "minecraft:chests/ancient_city" -> "an Ancient City". */
    private static String chestName(String table) {
        String p = table.substring(table.indexOf(':') + 1);
        int i = p.indexOf("chests/");
        String rest = i >= 0 ? p.substring(i + 7) : p;
        String name = pretty(rest.contains("/") ? rest.substring(0, rest.indexOf('/')) : rest);
        if (name.isEmpty()) {
            name = pretty(table);
        }
        return ("AEIOU".indexOf(name.charAt(0)) >= 0 ? "an " : "a ") + name;
    }

    // ---------------------------------------------------------------- other realms

    /** Another dimension: open to expeditions or not (and why not). */
    record Realm(String id, String name, boolean open, String why, ServerLevel level, BlockPos gate) {
    }

    private static boolean endSeen;

    /** Has anyone been to the End (is any of it generated)? */
    private static boolean endVisited(MinecraftServer srv) {
        if (!endSeen) {
            try {
                java.nio.file.Path dir = srv.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("DIM1")
                        .resolve("region");
                if (java.nio.file.Files.isDirectory(dir)) {
                    try (var files = java.nio.file.Files.list(dir)) {
                        endSeen = files.anyMatch(f -> f.toString().endsWith(".mca"));
                    }
                }
            } catch (Exception e) {
                return false;
            }
        }
        return endSeen;
    }

    /** A portal to that realm within 128 blocks of the village (the Nether's, or a mod's own portal), or null. */
    private static BlockPos portal(ServerLevel level, BlockPos main, String dim) {
        String ns = dim.substring(0, dim.indexOf(':'));
        try {
            return level.getPoiManager().findClosest(h -> dim.equals("minecraft:the_nether")
                    ? h.is(net.minecraft.world.entity.ai.village.poi.PoiTypes.NETHER_PORTAL)
                    : h.unwrapKey().map(k -> k.location().getNamespace().equals(ns) && k.location().getPath().contains("portal"))
                            .orElse(false), main, 128, net.minecraft.world.entity.ai.village.poi.PoiManager.Occupancy.ANY)
                    .orElse(null);
        } catch (Throwable e) {
            return null;
        }
    }

    /** The realms besides the village's own: the Nether (a portal near and 10 villagers), the End (someone's been, 13
     * villagers), any other (its portal near, 10 villagers). */
    static List<Realm> realms(ServerLevel level, BlockPos main) {
        List<Realm> out = new ArrayList<>();
        String home = level.dimension().location().toString();
        int n = villagers(level, main);
        for (ServerLevel o : level.getServer().getAllLevels()) {
            String id = o.dimension().location().toString();
            if (id.equals(home)) {
                continue;
            }
            if (id.equals("minecraft:the_end")) {
                boolean seen = endVisited(level.getServer());
                out.add(new Realm(id, pretty(id), seen && n >= 13, !seen ? "Nobody has been to the End yet"
                        : "Needs 13 villagers", o, null));
            } else {
                BlockPos gate = portal(level, main, id);
                out.add(new Realm(id, pretty(id), gate != null && n >= 10, gate == null ? "Needs a portal near the village"
                        : "Needs 10 villagers", o, gate));
            }
        }
        return out;
    }

    private static final Map<String, List<Land>> REALM_LANDS = new HashMap<>();

    /** A realm's lands: a few of its biomes (not scanned: an assortment, new every few days). */
    static List<Land> realmLands(ServerLevel level, BlockPos main, Realm r) {
        List<Land> all = REALM_LANDS.get(r.id());
        if (all == null) {
            all = new ArrayList<>();
            try {
                for (Holder<Biome> b : r.level().getChunkSource().getGenerator().getBiomeSource().possibleBiomes()) {
                    String id = b.unwrapKey().map(k -> k.location().toString()).orElse(null);
                    if (id == null) {
                        continue;
                    }
                    Land l = new Land(id, pretty(id), 1000, 0, b, false, r.id());
                    if (!pools(level, l).isEmpty()) {
                        all.add(l);
                    }
                }
            } catch (Throwable e) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] Could not read the realm {}: {}", r.id(), e.toString());
            }
            REALM_LANDS.put(r.id(), all);
        }
        double angle = r.gate() == null ? minesAngle(level, main) + 1.3
                : Math.atan2(r.gate().getX() - main.getX(), -(r.gate().getZ() - main.getZ()));
        List<Land> pick = new ArrayList<>();
        for (Land l : all) {
            pick.add(new Land(l.id(), l.name(), l.dist(), angle, l.biome(), false, l.dim()));
        }
        long turn = level.getDayTime() / 24000L / ROTATE_DAYS;
        java.util.Collections.shuffle(pick, new java.util.Random((Builds.vkey(level, main) + r.id()).hashCode() * 31L + turn));
        return new ArrayList<>(pick.subList(0, Math.min(8, pick.size())));
    }

    /** A land by its biome id: near the village, or in an open realm. */
    static Land findLand(ServerLevel level, BlockPos main, String id) {
        for (Land l : lands(level, main)) {
            if (l.id().equals(id)) {
                return l;
            }
        }
        for (Realm r : realms(level, main)) {
            for (Land l : realmLands(level, main, r)) {
                if (l.id().equals(id)) {
                    return l;
                }
            }
        }
        return null;
    }

    private static Realm realm(ServerLevel level, BlockPos main, String id) {
        for (Realm r : realms(level, main)) {
            if (r.id().equals(id)) {
                return r;
            }
        }
        return null;
    }

    /** Mornings: a repeat goes out again (or waits for enough villagers); else the village may send its own. */
    private static void plan(ServerLevel level, BlockPos main) {
        Book b = book(level, main);
        long day = level.getDayTime() / 24000L, tod = level.getDayTime() % 24000L;
        if (tod < 1000 || tod > 6000 || Threats.active(level, main)) {
            return;
        }
        for (Plan rp : b.repeats) {
            if (rp.lastDay == day || b.trips.size() >= MAX) {
                continue;
            }
            boolean enough = open(level, main) && free(level, main).size() >= rp.size;
            if (!enough) {
                if (!rp.paused) {
                    rp.paused = true;
                    tell(level, main, "The repeating expedition " + what(rp) + " waits: not enough villagers.",
                            ChatFormatting.YELLOW);
                    LifeState.save();
                }
                continue;
            }
            rp.paused = false;
            if (send(level, main, copy(rp)) == null) {
                rp.lastDay = day;
                LifeState.save();
            }
        }
        // the village sends its own only when nothing else is going (at 20 villagers, two of its own a day)
        boolean big = villagers(level, main) >= 20;
        if (b.trips.size() >= (big ? 2 : 1) || !b.repeats.isEmpty() || !big && b.lastDay == day) {
            return;
        }
        boolean second = big && b.lastAuto == day && b.autoToday < 2;
        if (!open(level, main) || Roles.byPlayer(level, main, Roles.VOYAGER)
                || !second && day - b.lastAuto < LifeSettings.get().expeditionAutoDays) {
            return;
        }
        RandomSource r = level.random;
        String voyager = Roles.villagerHolder(level, main, Roles.VOYAGER);
        boolean elder = voyager == null;
        int size = 1 + r.nextInt(3);
        List<Land> lands = lands(level, main);
        Plan p;
        if (lands.isEmpty() || r.nextDouble() < (elder ? 0.6 : 0.2)) {
            p = minesPlan(level, main, size, elder ? "the Elder" : voyager);
        } else {
            Land l = lands.get(r.nextInt(Math.min(lands.size(), 6)));
            List<String> acts = new ArrayList<>(pools(level, l).keySet());
            p = landPlan(l, acts.get(r.nextInt(acts.size())), size, elder ? "the Elder" : voyager);
        }
        int free = free(level, main).size();
        if (free == 0) {
            return;
        }
        p.size = Math.min(p.size, free);
        b.autoToday = b.lastAuto == day ? b.autoToday + 1 : 1;
        b.lastAuto = day;
        send(level, main, p);
    }

    /** For the Calendar: {day, what, about} for each expedition out. */
    static List<Object[]> calendar(ServerLevel level, BlockPos bell) {
        List<Object[]> out = new ArrayList<>();
        for (Trip t : book(level, bell).trips) {
            String head = actName(t.plan.act) + (pinned(t.plan.act) ? "" : " in the " + t.plan.place);
            if (t.state.equals("waiting")) {
                out.add(new Object[] {t.departAt / 24000L, "Expedition sets out", head});
            } else {
                out.add(new Object[] {t.backAt / 24000L, "Expedition back at " + Laws.clock(t.backAt % 24000L),
                        head + " · " + names(t)});
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- pages

    static final int FIXED = 1;

    private static boolean can(ServerLevel level, BlockPos bell, ServerPlayer p) {
        return Roles.can(level, bell, p, Roles.VOYAGER);
    }

    static int size(ServerPlayer p) {
        return SIZE.getOrDefault(p.getUUID(), 2);
    }

    private static String status(ServerLevel level, Trip t) {
        long tod = t.backAt % 24000L;
        return switch (t.state) {
            case "waiting" -> "Sets out tomorrow morning";
            case "leaving" -> names(t) + (t.party.size() == 1 ? " is" : " are") + " heading out";
            default -> names(t) + " · back " + (t.backAt / 24000L > level.getDayTime() / 24000L ? "tomorrow at " : "at ")
                    + Laws.clock(tod);
        };
    }

    /** The page, never a crash: if something can't be read, a line saying so. */
    static List<Net.Row> safe(java.util.function.Supplier<List<Net.Row>> page) {
        try {
            return page.get();
        } catch (Throwable e) {
            VillagesRebuilt.LOG.error("[villages_rebuilt] The Expeditions page failed", e);
            return List.of(new Net.Row(Net.CENTER, "Couldn't read the lands around (see the log)", List.of(), "", ""));
        }
    }

    static List<Net.Row> rows(ServerLevel level, BlockPos bell, ServerPlayer p) {
        BlockPos main = Crimes.main(level, bell);
        Book b = book(level, main);
        LifeSettings cfg = LifeSettings.get();
        List<Net.Row> out = new ArrayList<>();
        boolean open = open(level, main), can = can(level, main, p);
        int n = size(p);
        out.add(new Net.Row(Net.CENTER, "Party: " + n + (n == 1 ? " villager" : " villagers") + (REPEAT.contains(p.getUUID())
                ? " · repeating daily" : ""), List.of(), "", ""));
        if (!open) {
            out.add(new Net.Row("Expeditions open at " + cfg.expeditionVillagers + " villagers", villagers(level, main)
                    + " live here now", List.of("minecraft:compass"), "", ""));
        } else if (b.trips.isEmpty()) {
            out.add(new Net.Row("No expeditions out", "Up to " + MAX + " at once · sent after 3pm, they set out the next morning",
                    List.of("minecraft:compass"), "", ""));
        }
        for (Trip t : b.trips) {
            out.add(new Net.Row("Out: " + actName(t.plan.act) + (pinned(t.plan.act) ? "" : " in the " + t.plan.place),
                    status(level, t), List.of(actIcon(t.plan.act)), "", ""));
        }
        for (int i = 0; i < b.repeats.size(); i++) {
            Plan rp = b.repeats.get(i);
            out.add(new Net.Row("Repeats: " + actName(rp.act) + (pinned(rp.act) ? "" : " in the " + rp.place),
                    (rp.paused ? "Waiting for enough villagers" : "Every morning") + " · " + rp.size
                            + (rp.size == 1 ? " villager" : " villagers"), List.of("minecraft:repeater"),
                    "Stop", can ? "exp:stop:" + i : Roles.needRole(Roles.VOYAGER)));
        }
        // the realms: the Overworld, the Nether, the End, then any others with lands worth the trip
        out.add(Net.divider("Realms"));
        String home = level.dimension().location().toString();
        out.add(new Net.Row(pretty(home), "The Emerald Mines, neighbouring villages, dungeons and the lands around",
                List.of("minecraft:grass_block"), "View", "exp:realm:home"));
        List<Realm> others = new ArrayList<>();
        List<Realm> all = new ArrayList<>();
        for (Realm r : realms(level, main)) {
            if (!realmLands(level, main, r).isEmpty()) {
                all.add(r);
            }
        }
        for (String id : List.of("minecraft:the_nether", "minecraft:the_end")) {
            for (Realm r : all) {
                if (r.id().equals(id)) {
                    out.add(realmRow(level, main, r));
                }
            }
        }
        for (Realm r : all) {
            if (!r.id().equals("minecraft:the_nether") && !r.id().equals("minecraft:the_end")) {
                others.add(r);
            }
        }
        if (!others.isEmpty()) {
            out.add(Net.divider("Other Realms"));
            for (Realm r : others) {
                out.add(realmRow(level, main, r));
            }
        }
        return out;
    }

    private static Net.Row realmRow(ServerLevel level, BlockPos main, Realm r) {
        String icon = r.id().equals("minecraft:the_nether") ? "minecraft:netherrack"
                : r.id().equals("minecraft:the_end") ? "minecraft:end_stone" : "minecraft:ender_eye";
        return new Net.Row(r.name(), r.open() ? "Open to expeditions · riskier · " + realmLands(level, main, r).size()
                + " lands" : "Closed: " + r.why(), List.of(icon), "View", r.open() ? "exp:realm:" + r.id() : Net.TIP + r.why());
    }

    /** The realm being looked at, by name. */
    static String realmTitle(ServerLevel level, BlockPos bell, ServerPlayer p) {
        String sel = DIMSEL.getOrDefault(p.getUUID(), "");
        return sel.isEmpty() ? pretty(level.dimension().location().toString()) : pretty(sel);
    }

    /** One realm: the Overworld's pinned trips and its lands, near and farther; another realm's lands. */
    static List<Net.Row> realmRows(ServerLevel level, BlockPos bell, ServerPlayer p) {
        BlockPos main = Crimes.main(level, bell);
        LifeSettings cfg = LifeSettings.get();
        List<Net.Row> out = new ArrayList<>();
        boolean open = open(level, main), can = can(level, main, p);
        int n = size(p);
        String sel = DIMSEL.getOrDefault(p.getUUID(), "");
        Realm shown = sel.isEmpty() ? null : realm(level, main, sel);
        out.add(new Net.Row(Net.CENTER, "Party: " + n + (n == 1 ? " villager" : " villagers") + (REPEAT.contains(p.getUUID())
                ? " · repeating daily" : ""), List.of(), "", ""));
        if (!sel.isEmpty() && (shown == null || !shown.open())) {
            out.add(new Net.Row(Net.CENTER, "Closed to expeditions" + (shown == null ? "" : ": " + shown.why()), List.of(), "", ""));
            return out;
        }
        List<Land> lands;
        if (shown == null) {
            String deny = Roles.needRole(Roles.VOYAGER) + ", and " + cfg.expeditionVillagers + " villagers";
            String ok = can && open ? "" : deny;
            out.add(Net.divider("Pinned"));
            out.add(new Net.Row("Emerald Mines", "Emeralds for the treasury · " + risk(MINES, 300, false) + " · back by evening",
                    List.of("minecraft:emerald", "minecraft:iron_pickaxe"), "Send", ok.isEmpty() ? "exp:send:" + MINES : ok));
            out.add(new Net.Row("Neighbouring Villages", "Trading: emeralds for the treasury, goods from their trades · "
                    + risk(TRADE, 400, false) + " · back by evening", List.of("minecraft:emerald", "minecraft:bell"), "Send",
                    ok.isEmpty() ? "exp:send:" + TRADE : ok));
            out.add(new Net.Row("Dungeon Raiding", "5-10 finds from structures' chests · " + risk(RAID, 800, false)
                    + " · back tomorrow morning", List.of("minecraft:chest", "minecraft:iron_sword"), "Send",
                    ok.isEmpty() ? "exp:send:" + RAID : ok));
            out.add(Net.divider("Lands nearby"));
            lands = lands(level, main);
        } else {
            int d = rotateIn(level);
            out.add(Net.divider("Lands · new ones " + (d == 1 ? "tomorrow" : "in " + d + " days")));
            lands = realmLands(level, main, shown);
        }
        if (lands.isEmpty()) {
            out.add(new Net.Row(Net.CENTER, "No lands worth the trip", List.of(), "", ""));
        }
        boolean farther = false;
        for (Land l : lands) {
            if (l.extra() && !farther) {
                farther = true;
                int d = rotateIn(level);
                out.add(Net.divider("Farther lands · new ones " + (d == 1 ? "tomorrow" : "in " + d + " days")));
            }
            Map<String, List<Entry>> pools = pools(level, l);
            List<String> icons = new ArrayList<>();
            for (String a : ACTS) {
                if (pools.containsKey(a)) {
                    icons.add(actIcon(a));
                }
            }
            out.add(new Net.Row(l.name(), where(l) + " · " + back(l.dist()), icons, "Choose", "exp:pick:" + l.id()));
        }
        return out;
    }

    static List<Net.Row> buttons(ServerPlayer p) {
        return List.of(new Net.Row("Fewer", "", List.of(), "", "exp:fewer"), new Net.Row("More", "", List.of(), "", "exp:more"),
                new Net.Row(REPEAT.contains(p.getUUID()) ? "Repeat: On" : "Repeat: Off", "", List.of(), "", "exp:repeat"));
    }

    /** One land: what each kind of trip there could bring back. */
    static List<Net.Row> land(ServerLevel level, BlockPos bell, ServerPlayer p) {
        BlockPos main = Crimes.main(level, bell);
        List<Net.Row> out = new ArrayList<>();
        Land land = PICK.containsKey(p.getUUID()) ? findLand(level, main, PICK.get(p.getUUID())) : null;
        if (land == null) {
            out.add(new Net.Row(Net.CENTER, "Choose a land on the Expeditions page", List.of(), "", ""));
            return out;
        }
        int n = size(p);
        boolean ok = can(level, main, p) && open(level, main);
        String deny = Roles.needRole(Roles.VOYAGER) + ", and " + LifeSettings.get().expeditionVillagers + " villagers";
        out.add(new Net.Row(land.name(), where(land) + " · " + back(land.dist()) + " · party of " + n
                + (REPEAT.contains(p.getUUID()) ? ", repeating" : ""), List.of("minecraft:compass"), "", ""));
        Map<String, List<Entry>> pools = pools(level, land);
        for (String a : ACTS) {
            if (!pools.containsKey(a)) {
                continue;
            }
            out.add(new Net.Row(actName(a), risk(a, land.dist(), !land.dim().isEmpty())
                    + (a.equals(DIG) ? " · sherds, templates, patterns, books" : ""),
                    icons(sample(pools, a)), "Send " + n, ok ? "exp:send:" + land.id() + "|" + a : deny));
        }
        return out;
    }

    /** The plan of the last expedition sent if it waits for the morning, else null. */
    private static Plan lastWaiting(Book b) {
        if (b.trips.isEmpty()) {
            return null;
        }
        Trip t = b.trips.get(b.trips.size() - 1);
        return t.state.equals("waiting") ? t.plan : null;
    }

    /** A page action; returns the page to show next (-1 to stay put). */
    static int action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        BlockPos main = Crimes.main(level, bell);
        Book b = book(level, main);
        switch (action) {
            case "exp:fewer", "exp:more" -> {
                SIZE.put(p.getUUID(), Mth.clamp(size(p) + (action.equals("exp:more") ? 1 : -1), 1, 3));
                return -2;
            }
            case "exp:repeat" -> {
                if (!REPEAT.remove(p.getUUID())) {
                    REPEAT.add(p.getUUID());
                }
                return -2;
            }
            default -> {
            }
        }
        if (action.startsWith("exp:stop:")) {
            try {
                int i = Integer.parseInt(action.substring(9));
                if (can(level, main, p) && i >= 0 && i < b.repeats.size()) {
                    Plan rp = b.repeats.remove(i);
                    LifeState.save();
                    Works.say(p, "The expedition " + whatG(rp) + " won't repeat any more.", ChatFormatting.GOLD);
                }
            } catch (NumberFormatException e) {
                return -1;
            }
            return Ledger.EXPEDITIONS;
        }
        if (action.startsWith("exp:realm:")) {
            String id = action.substring(10);
            if (id.equals("home")) {
                DIMSEL.remove(p.getUUID());
            } else {
                DIMSEL.put(p.getUUID(), id);
            }
            return Ledger.REALM;
        }
        if (action.startsWith("exp:pick:")) {
            PICK.put(p.getUUID(), action.substring(9));
            return Ledger.EXPEDITION;
        }
        if (!action.startsWith("exp:send:") || !can(level, main, p)) {
            return -1;
        }
        String arg = action.substring(9);
        String by = p.getName().getString();
        Plan plan = null;
        if (pinned(arg)) {
            plan = pinnedPlan(level, main, arg, size(p), by);
        } else if (arg.contains("|")) {
            String id = arg.substring(0, arg.indexOf('|')), act = arg.substring(arg.indexOf('|') + 1);
            Land l = findLand(level, main, id);
            if (l != null && pools(level, l).containsKey(act)) {
                if (!l.dim().isEmpty()) {
                    Realm r = realm(level, main, l.dim());
                    if (r == null || !r.open()) {
                        Works.say(p, (r == null ? "That realm" : r.name()) + " is closed to expeditions"
                                + (r == null ? "." : ": " + r.why().toLowerCase(java.util.Locale.ROOT) + "."), ChatFormatting.RED);
                        return -1;
                    }
                }
                plan = landPlan(l, act, size(p), by);
            }
        }
        if (plan == null) {
            return -1;
        }
        boolean repeat = REPEAT.contains(p.getUUID());
        if (repeat && b.repeats.size() >= MAX) {
            Works.say(p, "There are " + MAX + " repeating expeditions already.", ChatFormatting.RED);
            return -1;
        }
        Plan keep = repeat ? copy(plan) : null;
        String why = send(level, main, plan);
        if (why != null && !(repeat && why.startsWith("Three"))) {
            Works.say(p, why, ChatFormatting.RED);
            return -1;
        }
        boolean waits = why == null && plan == lastWaiting(b);
        if (repeat) {
            if (why == null) {
                // this one counts as today's go (or tomorrow's, if it waits for the morning)
                keep.lastDay = level.getDayTime() / 24000L + (waits ? 1 : 0);
            }
            b.repeats.add(keep);
            LifeState.save();
            Works.say(p, "The expedition " + whatG(keep) + " will go out " + Msg.g("every morning") + (why != null
                    ? ", starting once there's room (three at most)." : "."), ChatFormatting.GOLD);
        } else if (waits) {
            Works.say(p, "The expedition " + whatG(plan) + " sets out " + Msg.g("tomorrow morning") + ".", ChatFormatting.GOLD);
        }
        return Ledger.EXPEDITIONS;
    }
}
