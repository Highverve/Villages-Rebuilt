package io.github.highverve.villagesrebuilt;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;

/**
 * A wandering trader's stock for a visit: one of the trader sets (data/&lt;ns&gt;/trader_sets/*.json), a themed stall
 * of goods, of which 3-5 are picked each visit. Vanilla's common offers (flowers, saplings, seeds and the like) go;
 * its rare offer and the trader's own specialty stay. Never the same set as either of the last two visits, world-wide.
 * The set's line is what the trader tells you under "Travels".
 */
final class TraderSets {
    private TraderSets() {
    }

    static final String KEY = "villages_rebuilt:trader_set";
    private static final String GOODS = "villages_rebuilt:trader_set_goods";

    /** What this trader brought from their set this visit. */
    static Set<Item> goods(WanderingTrader t) {
        Set<Item> out = new HashSet<>();
        for (net.minecraft.nbt.Tag x : t.getPersistentData().getList(GOODS, net.minecraft.nbt.Tag.TAG_STRING)) {
            ResourceLocation rl = ResourceLocation.tryParse(x.getAsString());
            if (rl != null && BuiltInRegistries.ITEM.containsKey(rl)) {
                out.add(BuiltInRegistries.ITEM.get(rl));
            }
        }
        return out;
    }

    /** One kind of goods in a set: an item id, or a pattern ("*:*_log") that stands for every item it matches. */
    static final class Entry {
        String item = "";
        List<String> exclude = new ArrayList<>();
        int count = 8, price = 1, maxUses = 6, upTo = 1;
    }

    static final class Set_ {
        String id = "", name = "", story = "";
        int min = 3, max = 5;
        boolean overworld;
        List<Entry> entries = new ArrayList<>();
    }

    private static final Map<String, Set_> SETS = new LinkedHashMap<>();
    /** Patterns for things from other dimensions, left out of an "overworld" set. */
    private static final List<String> NOT_OVERWORLD = new ArrayList<>();

    // ---------------------------------------------------------------- the files

    static Map<String, Set_> sets() {
        if (SETS.isEmpty()) {
            try (java.io.InputStream in = TraderSets.class.getResourceAsStream("/data/villages_rebuilt/trader_sets/villages_rebuilt.json")) {
                if (in != null) {
                    Map<String, Set_> got = new LinkedHashMap<>();
                    List<String> away = new ArrayList<>();
                    read(com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)),
                            got, new HashSet<>(), away);
                    SETS.putAll(got);
                    NOT_OVERWORLD.addAll(away);
                }
            } catch (Exception ex) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] Couldn't read the trader sets: {}", ex.toString());
            }
        }
        return SETS;
    }

    static net.minecraft.server.packs.resources.PreparableReloadListener loader() {
        return new net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener(new com.google.gson.Gson(), "trader_sets") {
            @Override
            protected void apply(Map<ResourceLocation, JsonElement> files, net.minecraft.server.packs.resources.ResourceManager rm,
                    net.minecraft.util.profiling.ProfilerFiller pf) {
                Map<String, Set_> got = new LinkedHashMap<>();
                Set<String> removed = new HashSet<>();
                List<String> away = new ArrayList<>();
                List<ResourceLocation> keys = new ArrayList<>(files.keySet());
                keys.sort(java.util.Comparator.comparing((ResourceLocation k) -> !k.getNamespace().equals(VillagesRebuilt.MODID))
                        .thenComparing(Object::toString));
                for (ResourceLocation k : keys) {
                    try {
                        read(files.get(k), got, removed, away);
                    } catch (RuntimeException ex) {
                        VillagesRebuilt.LOG.warn("[villages_rebuilt] Bad trader sets file {}: {}", k, ex.toString());
                    }
                }
                removed.forEach(got::remove);
                if (!got.isEmpty()) {
                    SETS.clear();
                    SETS.putAll(got);
                    NOT_OVERWORLD.clear();
                    NOT_OVERWORLD.addAll(away);
                }
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} trader sets loaded", got.size());
            }
        };
    }

    private static void read(JsonElement el, Map<String, Set_> into, Set<String> removed, List<String> away) {
        JsonObject root = el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
        if (root.has("not_overworld") && root.get("not_overworld").isJsonArray()) {
            root.getAsJsonArray("not_overworld").forEach(x -> away.add(x.getAsString().trim().toLowerCase(Locale.ROOT)));
        }
        List<JsonElement> list = new ArrayList<>();
        if (root.has("sets") && root.get("sets").isJsonArray()) {
            root.getAsJsonArray("sets").forEach(list::add);
        } else if (el.isJsonArray()) {
            el.getAsJsonArray().forEach(list::add);
        } else if (root.has("id")) {
            list.add(root);
        }
        for (JsonElement e : list) {
            JsonObject o = e.getAsJsonObject();
            String id = str(o, "id", "").toLowerCase(Locale.ROOT);
            if (id.isEmpty()) {
                continue;
            }
            if (o.has("remove") && o.get("remove").getAsBoolean()) {
                removed.add(id);
                into.remove(id);
                continue;
            }
            Set_ s = new Set_();
            s.id = id;
            s.name = str(o, "name", id);
            s.story = str(o, "story", "");
            s.overworld = o.has("overworld") && o.get("overworld").getAsBoolean();
            if (o.has("pick") && o.get("pick").isJsonArray() && o.getAsJsonArray("pick").size() == 2) {
                s.min = Math.max(1, o.getAsJsonArray("pick").get(0).getAsInt());
                s.max = Math.max(s.min, o.getAsJsonArray("pick").get(1).getAsInt());
            }
            if (o.has("items") && o.get("items").isJsonArray()) {
                for (JsonElement ie : o.getAsJsonArray("items")) {
                    JsonObject io = ie.isJsonObject() ? ie.getAsJsonObject() : null;
                    Entry en = new Entry();
                    en.item = io == null ? ie.getAsString().trim() : str(io, "item", "");
                    if (io != null) {
                        en.count = io.has("count") ? Math.max(1, io.get("count").getAsInt()) : en.count;
                        en.price = io.has("price") ? Math.max(1, Math.min(64, io.get("price").getAsInt())) : en.price;
                        en.maxUses = io.has("max_uses") ? Math.max(1, io.get("max_uses").getAsInt()) : en.maxUses;
                        en.upTo = io.has("up_to") ? Math.max(1, io.get("up_to").getAsInt()) : en.upTo;
                        if (io.has("exclude") && io.get("exclude").isJsonArray()) {
                            io.getAsJsonArray("exclude").forEach(x -> en.exclude.add(x.getAsString().trim().toLowerCase(Locale.ROOT)));
                        }
                    }
                    if (!en.item.isEmpty()) {
                        s.entries.add(en);
                    }
                }
            }
            removed.remove(id);
            into.put(id, s);
        }
    }

    private static String str(JsonObject o, String k, String def) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString().trim() : def;
    }

    // ---------------------------------------------------------------- matching

    private static final Map<String, Pattern> GLOBS = new java.util.concurrent.ConcurrentHashMap<>();

    /** "*:*_log" against "biomesoplenty:fir_log"; a pattern without a ':' is matched against the whole id too. */
    static boolean matches(String glob, String id) {
        Pattern p = GLOBS.computeIfAbsent(glob, g -> {
            StringBuilder sb = new StringBuilder();
            for (char c : g.toCharArray()) {
                sb.append(c == '*' ? ".*" : Pattern.quote(String.valueOf(c)));
            }
            return Pattern.compile(sb.toString());
        });
        return p.matcher(id).matches();
    }

    private static boolean any(List<String> globs, String id) {
        for (String g : globs) {
            if (matches(g, id)) {
                return true;
            }
        }
        return false;
    }

    /** The items an entry stands for, here (modded ones that aren't installed simply aren't there). */
    private static List<Item> items(Entry en, boolean overworld, Set<Item> barred) {
        List<Item> out = new ArrayList<>();
        if (!en.item.contains("*")) {
            ResourceLocation rl = ResourceLocation.tryParse(en.item);
            if (rl != null && BuiltInRegistries.ITEM.containsKey(rl)) {
                Item it = BuiltInRegistries.ITEM.get(rl);
                if (!barred.contains(it)) {
                    out.add(it);
                }
            }
            return out;
        }
        for (var e : BuiltInRegistries.ITEM.entrySet()) {
            String id = e.getKey().location().toString();
            Item it = e.getValue();
            if (it == Items.AIR || barred.contains(it) || !matches(en.item, id) || any(en.exclude, id)
                    || overworld && any(NOT_OVERWORLD, id)) {
                continue;
            }
            out.add(it);
        }
        return out;
    }

    // ---------------------------------------------------------------- a visit's stock

    /** What vanilla's wandering trader sells as its common goods (and the rare, which it keeps). */
    private static Set<Item> results(WanderingTrader t, int level) {
        Set<Item> out = new HashSet<>();
        VillagerTrades.ItemListing[] ls = VillagerTrades.WANDERING_TRADER_TRADES.get(level);
        if (ls == null) {
            return out;
        }
        for (VillagerTrades.ItemListing l : ls) {
            try {
                MerchantOffer o = l.getOffer(t, t.getRandom());
                if (o != null) {
                    out.add(o.getResult().getItem());
                }
            } catch (RuntimeException ex) {
                // a listing that wants more than a trader: skip it
            }
        }
        return out;
    }

    private static List<String> recent() {
        if (LifeState.data.recentTraderSets == null) {
            LifeState.data.recentTraderSets = new ArrayList<>();
        }
        return LifeState.data.recentTraderSets;
    }

    /**
     * Clears vanilla's common goods and lays out a set's: called as a trader arrives, after their specialty.
     * {@code barred}: everyone's specialties, which no set sells.
     */
    static void stock(WanderingTrader t, Set<Item> barred) {
        MerchantOffers offers = t.getOffers();
        Set<Item> common = results(t, 1), rare = results(t, 2);
        common.removeAll(rare);
        Set<Item> keep = new HashSet<>(barred);
        offers.removeIf(o -> common.contains(o.getResult().getItem()) && !keep.contains(o.getResult().getItem()));
        RandomSource r = t.getRandom();
        List<Set_> choice = new ArrayList<>();
        for (Set_ s : sets().values()) {
            if (!recent().contains(s.id) && usable(s, barred)) {
                choice.add(s);
            }
        }
        if (choice.isEmpty()) {
            for (Set_ s : sets().values()) {
                if (usable(s, barred)) {
                    choice.add(s);
                }
            }
        }
        if (choice.isEmpty()) {
            return;
        }
        Set_ s = choice.get(r.nextInt(choice.size()));
        List<Entry> pool = new ArrayList<>(s.entries);
        java.util.Collections.shuffle(pool, new java.util.Random(r.nextLong()));
        int want = s.min + r.nextInt(s.max - s.min + 1);
        Set<Item> chosen = new HashSet<>();
        List<MerchantOffer> add = new ArrayList<>();
        Map<Entry, Integer> used = new java.util.HashMap<>();
        boolean progress = true;
        while (add.size() < want && progress) {
            progress = false;
            for (Entry en : pool) {
                if (add.size() >= want || used.getOrDefault(en, 0) >= en.upTo) {
                    continue;
                }
                List<Item> its = items(en, s.overworld, barred);
                its.removeIf(chosen::contains);
                its.removeIf(it -> offers.stream().anyMatch(o -> o.getResult().is(it)));
                if (its.isEmpty()) {
                    continue;
                }
                Item it = its.get(r.nextInt(its.size()));
                chosen.add(it);
                used.merge(en, 1, Integer::sum);
                add.add(new MerchantOffer(new ItemCost(Items.EMERALD, en.price),
                        new ItemStack(it, Math.min(en.count, it.getDefaultMaxStackSize())), en.maxUses, 1, 0.05f));
                progress = true;
            }
        }
        offers.addAll(add);
        t.getPersistentData().putString(KEY, s.id);
        net.minecraft.nbt.ListTag goods = new net.minecraft.nbt.ListTag();
        for (MerchantOffer o : add) {
            goods.add(net.minecraft.nbt.StringTag.valueOf(BuiltInRegistries.ITEM.getKey(o.getResult().getItem()).toString()));
        }
        t.getPersistentData().put(GOODS, goods);
        recent().remove(s.id);
        recent().add(s.id);
        while (recent().size() > 2) {
            recent().remove(0);
        }
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} brings goods from the {}.", t.getName().getString(),
                s.name.startsWith("The ") ? s.name.substring(4) : s.name);
    }

    private static boolean usable(Set_ s, Set<Item> barred) {
        int n = 0;
        for (Entry en : s.entries) {
            n += Math.min(en.upTo, items(en, s.overworld, barred).size());
        }
        return n >= 2;
    }

    /** The set a trader brought this visit, or null. */
    static Set_ of(Mob mob) {
        if (!(mob instanceof WanderingTrader t)) {
            return null;
        }
        String id = t.getPersistentData().getString(KEY);
        return id.isEmpty() ? null : sets().get(id);
    }

    /** "Travels" in the talk: where they've been, as the set tells it. */
    static String travels(Mob mob) {
        Set_ s = of(mob);
        return s == null || s.story.isEmpty() ? null : s.story;
    }

    /** For the AI: what they're carrying this time, and where it's from. */
    static String status(Mob mob) {
        Set_ s = of(mob);
        if (s == null) {
            return "";
        }
        return " This time you carry goods from " + (s.name.startsWith("The ") ? s.name : "the " + s.name) + "." + (s.story.isEmpty() ? "" : " Of your travels: \"" + s.story + "\"");
    }
}
