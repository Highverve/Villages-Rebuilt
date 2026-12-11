package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;

/**
 * The world's four wandering traders. Every wandering trader that turns up is one of four people, each with a name of
 * their own (from a traders' list) and the same UUID every visit, so whoever remembers them (Village Voices) remembers
 * them again, in any village. When one leaves (despawns) they'll be back some day; when one dies, their name and
 * memory go with them, and a new trader takes the place.
 */
final class Traders {
    private Traders() {
    }

    static final int SLOTS = 4;

    /** One of the world's traders. */
    static final class Slot {
        String name = "", id = "";
        /** Which trader (their id in the data files). */
        String key = "";
        /** The day they were last seen arriving (-1 never). */
        long lastSeen = -1;
        /** When they were last about (arriving, or leaving), in day time; -1 unknown. */
        long lastSeenAt = -1;
        int visits;
        /** What they keep between visits (their regard for people, and the like), as SNBT. */
        String data = "";
        /** Players who've met them (talked or traded). */
        List<String> met = new ArrayList<>();
    }

    // ---------------------------------------------------------------- who they are: data/<ns>/wandering_traders/*.json

    /** One of the traders a world can have, from the data files. */
    static final class Def {
        String id = "", name = "", fullName = "", gender = "", backstory = "", item = "";
        int count = 1, price = 1, maxUses = 1;
    }

    private static final java.util.LinkedHashMap<String, Def> DEFS = new java.util.LinkedHashMap<>();

    /** The traders, from every data pack (this mod's own file first); the built-in list if none are loaded yet. */
    static java.util.Map<String, Def> defs() {
        if (DEFS.isEmpty()) {
            try (java.io.InputStream in = Traders.class.getResourceAsStream("/data/villages_rebuilt/wandering_traders/villages_rebuilt.json")) {
                if (in != null) {
                    read(com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)),
                            DEFS, new java.util.HashSet<>());
                }
            } catch (Exception ex) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] Couldn't read the wandering traders: {}", ex.toString());
            }
        }
        return DEFS;
    }

    /** Loads data/<ns>/wandering_traders/*.json on every reload. */
    static net.minecraft.server.packs.resources.PreparableReloadListener loader() {
        return new net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener(new com.google.gson.Gson(), "wandering_traders") {
            @Override
            protected void apply(java.util.Map<net.minecraft.resources.ResourceLocation, com.google.gson.JsonElement> files,
                    net.minecraft.server.packs.resources.ResourceManager rm, net.minecraft.util.profiling.ProfilerFiller pf) {
                java.util.LinkedHashMap<String, Def> got = new java.util.LinkedHashMap<>();
                java.util.Set<String> removed = new java.util.HashSet<>();
                List<net.minecraft.resources.ResourceLocation> keys = new ArrayList<>(files.keySet());
                keys.sort(java.util.Comparator.comparing((net.minecraft.resources.ResourceLocation k) -> !k.getNamespace().equals(VillagesRebuilt.MODID))
                        .thenComparing(Object::toString));
                for (var k : keys) {
                    try {
                        read(files.get(k), got, removed);
                    } catch (RuntimeException ex) {
                        VillagesRebuilt.LOG.warn("[villages_rebuilt] Bad wandering traders file {}: {}", k, ex.toString());
                    }
                }
                removed.forEach(got::remove);
                if (!got.isEmpty()) {
                    DEFS.clear();
                    DEFS.putAll(got);
                }
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} wandering traders loaded", got.size());
            }
        };
    }

    private static void read(com.google.gson.JsonElement el, java.util.Map<String, Def> into, java.util.Set<String> removed) {
        if (el.isJsonObject() && el.getAsJsonObject().has("traders")) {
            el = el.getAsJsonObject().get("traders");
        }
        List<com.google.gson.JsonElement> list = new ArrayList<>();
        if (el.isJsonArray()) {
            el.getAsJsonArray().forEach(list::add);
        } else {
            list.add(el);
        }
        for (com.google.gson.JsonElement e : list) {
            com.google.gson.JsonObject o = e.getAsJsonObject();
            String id = str(o, "id", str(o, "name", "")).toLowerCase(java.util.Locale.ROOT);
            if (id.isEmpty()) {
                continue;
            }
            if (o.has("remove") && o.get("remove").getAsBoolean()) {
                removed.add(id);
                into.remove(id);
                continue;
            }
            Def d = new Def();
            d.id = id;
            d.name = str(o, "name", id);
            d.fullName = str(o, "full_name", d.name);
            d.gender = str(o, "gender", "");
            d.backstory = str(o, "backstory", "");
            if (o.has("specialty") && o.get("specialty").isJsonObject()) {
                com.google.gson.JsonObject sp = o.getAsJsonObject("specialty");
                d.item = str(sp, "item", "");
                d.count = sp.has("count") ? Math.max(1, sp.get("count").getAsInt()) : 1;
                d.price = sp.has("price") ? Math.max(1, Math.min(64, sp.get("price").getAsInt())) : 1;
                d.maxUses = sp.has("max_uses") ? Math.max(1, sp.get("max_uses").getAsInt()) : 1;
            }
            removed.remove(id);
            into.put(id, d);
        }
    }

    private static String str(com.google.gson.JsonObject o, String k, String def) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString().trim() : def;
    }

    static Def def(Slot s) {
        return s == null || s.key == null ? null : defs().get(s.key);
    }

    /** "f" or "m" for one of the traders, by the name they go by; null if it isn't one of theirs. */
    static String gender(String shown) {
        for (Def d : defs().values()) {
            if (d.fullName.equals(shown)) {
                return d.gender.equals("f") || d.gender.equals("m") ? d.gender : null;
            }
        }
        return null;
    }

    /** Names worlds already have, from before the traders had files: the same people, in the file's first forty. */
    private static final String[] LEGACY_IDS = {"marek", "saffi", "tobias", "wenna", "soren", "corvin", "lisel", "barnaby",
            "logan", "hollis", "wren", "dagny", "emeric", "nell", "orrin", "robbie", "ezra", "lottie", "arlo", "arin",
            "maren", "ignatio", "trevor", "birchie", "jory", "sable", "mateo", "ilka", "gideon", "perpetua", "rafe", "silas",
            "alden", "bastian", "iris", "caspar", "sophia", "tibor", "greta", "lucan"};
    private static final String[][] LEGACY_NAMES = {{
            "Old Marek", "Saffi of the Dunes", "Tobiah Two-Coats", "Wenna Farstride", "Ishmet the Pale", "Corvin Ashby",
            "Madame Liesl", "Barnaby Thistle", "Yusra Lantern", "Hollis Grey", "Petronel Vask", "Dagny Saltwind",
            "Emeric Quill", "Nell of the Crossroads", "Orrin Mudd", "Tamsin Rook", "Ezra Blackwater", "Lottie Pennyroyal",
            "Silas Wend", "Mother Agathe", "Fennick Drew", "Zora Cinderbloom", "Abram Kettle", "Odalys Marsh",
            "Jory Halfpenny", "Sable Venn", "Cuthbert Moss", "Ilka Brightwater", "Gideon Larch", "Perpetua Dunn",
            "Rafe Tallow", "Mirela Sorrel", "Old Hesper", "Bastian Crow", "Wilhelmina Fitch", "Caspar Loam",
            "Ysolde Wren", "Tibor Hask", "Greta Underhill", "Lucan Flint"}, {
            "Old Marek", "Saffi of the Dunes", "Tobiah Two-Coats", "Farstrider Wenna", "Ishmet the Pale",
            "Corvin of the Long Road", "Madame Liesl", "Lucky Barnaby", "Yusra the Lamplighter", "Greycloak Hollis",
            "Petronel the Weaver", "Saltwind Dagny", "Emeric the Scribe", "Nell of the Crossroads", "Muddy Orrin",
            "Tamsin of the Rooks", "Ezra of Blackwater", "Lottie the Herbwife", "Silas Half-Shod", "Mother Agathe",
            "Fennick Three-Pockets", "Zora the Fire-Eater", "Abram the Tinker", "Odalys of the Fens", "Halfpenny Jory",
            "Sable the Quiet", "Mossback Cuthbert", "Ilka of the Springs", "Gideon the Tall", "Sister Perpetua",
            "Rafe the Candlemaker", "Mirela the Dyer", "Old Hesper", "Bastian One-Eye", "Aunt Wilhelmina",
            "Caspar the Seedman", "Songbird Ysolde", "Tibor the Bear", "Greta from Under the Hill", "Lucan the Knifegrinder"}};

    /** Which trader a name (as shown, now or once) belongs to; null if none. */
    private static String keyFor(String shown) {
        for (Def d : defs().values()) {
            if (d.fullName.equals(shown)) {
                return d.id;
            }
        }
        for (String[] set : LEGACY_NAMES) {
            for (int i = 0; i < set.length && i < LEGACY_IDS.length; i++) {
                if (set[i].equals(shown)) {
                    return LEGACY_IDS[i];
                }
            }
        }
        return null;
    }

    private static List<Slot> slots() {
        if (LifeState.data.traders == null) {
            LifeState.data.traders = new ArrayList<>();
        }
        if (LifeState.data.formerTraderKeys == null) {
            LifeState.data.formerTraderKeys = new ArrayList<>();
        }
        List<Slot> s = LifeState.data.traders;
        for (Slot x : s) {
            if (x.key == null || x.key.isEmpty()) {
                String k = keyFor(x.name);
                x.key = k == null ? "" : k;
            }
            Def d = def(x);
            if (d != null) {
                x.name = d.fullName; // the files have the last word on what they're called
            }
        }
        if (LifeState.data.formerTraders != null && LifeState.data.formerTraderKeys.isEmpty()) {
            for (String n : LifeState.data.formerTraders) {
                String k = keyFor(n);
                if (k != null) {
                    LifeState.data.formerTraderKeys.add(k);
                }
            }
        }
        java.util.function.UnaryOperator<String> now = n -> {
            Def d = keyFor(n) == null ? null : defs().get(keyFor(n));
            return d == null ? n : d.fullName;
        };
        if (LifeState.data.formerTraders != null) {
            LifeState.data.formerTraders.replaceAll(now);
        }
        if (LifeState.data.formerTraderMet != null) {
            LifeState.data.formerTraderMet.values().forEach(l -> l.replaceAll(now));
        }
        while (s.size() < SLOTS) {
            Slot n = new Slot();
            Def d = freshDef();
            n.key = d == null ? "" : d.id;
            n.name = d == null ? "Wandering Trader" : d.fullName;
            n.id = UUID.randomUUID().toString();
            s.add(n);
        }
        return s;
    }

    private static Def freshDef() {
        java.util.Set<String> taken = new java.util.HashSet<>(LifeState.data.formerTraderKeys);
        for (Slot s : LifeState.data.traders) {
            taken.add(s.key);
        }
        List<Def> free = new ArrayList<>();
        for (Def d : defs().values()) {
            if (!taken.contains(d.id)) {
                free.add(d);
            }
        }
        if (free.isEmpty()) { // all used up: those who died come round again (never one already about)
            for (Def d : defs().values()) {
                boolean about = false;
                for (Slot s : LifeState.data.traders) {
                    about |= d.id.equals(s.key);
                }
                if (!about) {
                    free.add(d);
                }
            }
        }
        return free.isEmpty() ? null : free.get(new java.util.Random().nextInt(free.size()));
    }

    // ---------------------------------------------------------------- their specialty

    private static net.minecraft.world.item.Item item(Def d) {
        net.minecraft.resources.ResourceLocation rl = d == null ? null : net.minecraft.resources.ResourceLocation.tryParse(d.item);
        if (rl == null || !net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(rl)) {
            return null;
        }
        return net.minecraft.core.registries.BuiltInRegistries.ITEM.get(rl);
    }

    /** Their own goods: the specialty is theirs alone (no one else sells it), and they always have it. */
    private static void stock(WanderingTrader t, Def mine) {
        try {
            net.minecraft.world.item.trading.MerchantOffers offers = t.getOffers();
            java.util.Set<net.minecraft.world.item.Item> others = new java.util.HashSet<>();
            for (Def d : defs().values()) {
                net.minecraft.world.item.Item it = item(d);
                if (it != null && d != mine) {
                    others.add(it);
                }
            }
            net.minecraft.world.item.Item own = item(mine);
            others.remove(own);
            offers.removeIf(o -> others.contains(o.getResult().getItem()));
            if (own != null && offers.stream().noneMatch(o -> o.getResult().is(own))) {
                offers.add(0, new net.minecraft.world.item.trading.MerchantOffer(
                        new net.minecraft.world.item.trading.ItemCost(net.minecraft.world.item.Items.EMERALD, mine.price),
                        new net.minecraft.world.item.ItemStack(own, Math.min(mine.count, own.getDefaultMaxStackSize())),
                        mine.maxUses, 1, 0.05f));
            }
            // this visit's goods: one of the trader sets, in place of vanilla's common stock
            java.util.Set<net.minecraft.world.item.Item> barred = new java.util.HashSet<>(others);
            if (own != null) {
                barred.add(own);
            }
            TraderSets.stock(t, barred);
        } catch (RuntimeException ex) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Couldn't stock {}'s goods: {}", t.getName().getString(), ex.toString());
        }
    }

    /** For the AI: who this trader is. */
    static String status(net.minecraft.world.entity.Mob mob) {
        if (!(mob instanceof WanderingTrader t)) {
            return "";
        }
        Def d = def(of(t));
        if (d == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder("Your name is " + d.name + ", a wandering trader");
        sb.append(d.fullName.equals(d.name) ? "." : "; people know you as " + d.fullName + ".");
        if (!d.backstory.isEmpty()) {
            sb.append(' ').append(d.backstory);
        }
        net.minecraft.world.item.Item it = item(d);
        if (it != null) {
            sb.append(" Your specialty, which no other trader sells, is ").append(new net.minecraft.world.item.ItemStack(it).getHoverName().getString()).append('.');
        }
        return sb.toString();
    }

    private static boolean present(MinecraftServer srv, UUID id) {
        for (ServerLevel l : srv.getAllLevels()) {
            if (l.getEntity(id) != null) {
                return true;
            }
        }
        return false;
    }

    /** The slot this trader is, or null. */
    static Slot of(WanderingTrader t) {
        String id = t.getUUID().toString();
        for (Slot s : slots()) {
            if (s.id.equals(id)) {
                return s;
            }
        }
        return null;
    }

    /** A wandering trader arriving (not loaded from disk): one of the four who isn't already about. */
    static void onJoin(EntityJoinLevelEvent e) {
        if (e.getLevel().isClientSide() || e.loadedFromDisk() || !(e.getEntity() instanceof WanderingTrader t)
                || !(e.getLevel() instanceof ServerLevel level) || of(t) != null) {
            return;
        }
        List<Slot> free = new ArrayList<>();
        for (Slot s : slots()) {
            if (!present(level.getServer(), UUID.fromString(s.id))) {
                free.add(s);
            }
        }
        if (free.isEmpty()) {
            stock(t, null); // all four are about already: this one's a stranger (named as anyone else), without their goods
            return;
        }
        // the one away longest comes back first (now and then another)
        free.sort(java.util.Comparator.comparingLong(s -> s.lastSeen));
        Slot s = free.size() > 1 && level.getRandom().nextInt(3) == 0 ? free.get(1) : free.get(0);
        t.setUUID(UUID.fromString(s.id));
        t.setCustomName(Component.literal(s.name));
        if (s.data != null && !s.data.isEmpty()) {
            try {
                t.getPersistentData().merge(net.minecraft.nbt.TagParser.parseTag(s.data)); // they remember you
            } catch (Exception ex) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] Couldn't restore {}'s memories: {}", s.name, ex.toString());
            }
        }
        stock(t, def(s));
        s.lastSeen = level.getDayTime() / 24000L;
        s.lastSeenAt = level.getDayTime();
        s.visits++;
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] The wandering trader {} has arrived (visit {})", s.name, s.visits);
    }

    /** A named trader leaving (despawning, or unloaded): what they think of people goes with them, for next time. */
    static void onLeave(net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent e) {
        if (e.getLevel().isClientSide() || !(e.getEntity() instanceof WanderingTrader t) || !t.isAlive()) {
            return;
        }
        Slot s = of(t);
        if (s != null) {
            s.data = t.getPersistentData().toString();
            s.lastSeenAt = t.level().getDayTime();
            LifeState.save();
        }
    }

    /** A player talking or trading with a named trader: they've met. */
    static void meet(WanderingTrader t, net.minecraft.world.entity.player.Player p) {
        Slot s = of(t);
        if (s != null && !s.met.contains(p.getUUID().toString())) {
            s.met.add(p.getUUID().toString());
            LifeState.save();
        }
    }

    /** The traders this player has met, for the Folk page: the living four, and those who died. */
    static List<io.github.highverve.villagesrebuilt.ui.Net.Row> rows(ServerLevel level, net.minecraft.server.level.ServerPlayer p) {
        List<io.github.highverve.villagesrebuilt.ui.Net.Row> out = new ArrayList<>();
        String me = p.getUUID().toString();
        long today = level.getDayTime() / 24000L;
        for (Slot s : slots()) {
            if (!s.met.contains(me)) {
                continue;
            }
            net.minecraft.world.entity.Entity e = null;
            for (ServerLevel l : level.getServer().getAllLevels()) {
                e = l.getEntity(UUID.fromString(s.id));
                if (e != null) {
                    break;
                }
            }
            int rg = e instanceof net.minecraft.world.entity.Mob m ? Regard.get(m, p) : savedRegard(s, me);
            long at = s.lastSeenAt >= 0 ? s.lastSeenAt : s.lastSeen >= 0 ? s.lastSeen * 24000L : -1;
            long ticks = at < 0 ? -1 : Math.max(0, level.getDayTime() - at);
            long hours = ticks / 1000, days = ticks / 24000;
            String when = e != null ? "about now" : ticks < 0 ? "not seen yet" : hours < 1 ? "last seen within the hour"
                    : days < 1 ? "last seen " + hours + (hours == 1 ? " hour ago" : " hours ago")
                    : "last seen " + days + (days == 1 ? " day ago" : " days ago");
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row(s.name, "Wandering trader · " + s.visits
                    + (s.visits == 1 ? " visit · " : " visits · ") + when,
                    List.of(io.github.highverve.villagesrebuilt.ui.Net.TAG + (rg > 0 ? "+" : "") + rg), "", ""));
        }
        if (LifeState.data.formerTraderMet != null) {
            for (String n : LifeState.data.formerTraderMet.getOrDefault(me, List.of())) {
                out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row(n, "Wandering trader · died",
                        List.of("minecraft:wither_rose"), "", ""));
            }
        }
        return out;
    }

    private static int savedRegard(Slot s, String player) {
        try {
            return net.minecraft.nbt.TagParser.parseTag(s.data).getCompound("villages_rebuilt:regard").getInt(player);
        } catch (Exception ex) {
            return 0;
        }
    }

    /** A named trader who dies is gone for good: a new trader, with a new name, takes the place. */
    static void onDeath(LivingDeathEvent e) {
        if (!(e.getEntity() instanceof WanderingTrader t) || t.level().isClientSide()) {
            return;
        }
        Slot s = of(t);
        if (s == null) {
            return;
        }
        if (LifeState.data.formerTraders == null) {
            LifeState.data.formerTraders = new ArrayList<>();
        }
        LifeState.data.formerTraders.add(s.name);
        if (s.key != null && !s.key.isEmpty()) {
            LifeState.data.formerTraderKeys.add(s.key);
        }
        if (LifeState.data.formerTraderMet == null) {
            LifeState.data.formerTraderMet = new java.util.HashMap<>();
        }
        for (String who : s.met) {
            LifeState.data.formerTraderMet.computeIfAbsent(who, k -> new ArrayList<>()).add(s.name);
        }
        s.met = new ArrayList<>();
        s.data = "";
        String was = s.name;
        s.key = "";
        Def d = freshDef();
        s.key = d == null ? "" : d.id;
        s.name = d == null ? "Wandering Trader" : d.fullName;
        s.id = UUID.randomUUID().toString();
        s.lastSeen = -1;
        s.visits = 0;
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] The wandering trader {} died; {} will travel in their place", was, s.name);
    }
}
