package io.github.highverve.villagevoices;

import io.github.highverve.actiontext.ActionTextApi;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.neoforged.fml.ModList;

/**
 * A small "village wiki": when the player's message names a creature, item, structure or biome from the modpack,
 * the villager is given real facts about it (where it lives, drops, recipes, where structures generate), read from
 * the running game, plus any hand-written entries in config/action_text/knowledge.json.
 */
final class Knowledge {
    private enum Kind { ENTITY, STRUCTURE, BIOME, ITEM, CUSTOM }

    private record Topic(Kind kind, ResourceLocation id, String name, String custom) {
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static Object builtFor;
    private static final List<Topic> TOPICS = new ArrayList<>();
    private static final Map<ResourceLocation, Set<ResourceLocation>> SPAWN_BIOMES = new HashMap<>();
    private static final Map<ResourceLocation, Set<String>> BIOME_DIMS = new HashMap<>();
    private static final Map<String, String> CACHE = new HashMap<>();

    private Knowledge() {
    }

    /** Facts about up to three topics named in {@code message}. Empty outside singleplayer. */
    static List<String> lookup(String message) {
        List<String> out = new ArrayList<>();
        IntegratedServer srv = Minecraft.getInstance().getSingleplayerServer();
        if (srv == null || message == null || message.isBlank()) {
            return out;
        }
        try {
            build(srv);
            String msg = " " + message.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9' ]", " ") + " ";
            boolean[] used = new boolean[msg.length()];
            for (Topic t : TOPICS) {
                if (out.size() >= 3) {
                    break;
                }
                if (t.name().matches("(small |medium |large |big |old |new )?(house|home|village|bell|tavern)")) {
                    continue; // everyday village words, not that mod's structure of the same name
                }
                int at = find(msg, t.name());
                if (at < 0) {
                    continue;
                }
                boolean overlap = false;
                for (int i = at; i < at + t.name().length(); i++) {
                    overlap |= used[i];
                }
                if (overlap) {
                    continue;
                }
                for (int i = at; i < at + t.name().length(); i++) {
                    used[i] = true;
                }
                String f = CACHE.computeIfAbsent(t.kind() + "|" + t.id() + "|" + t.name(), k -> describe(srv, t));
                if (f != null && !f.isEmpty()) {
                    out.add(f);
                }
            }
        } catch (Exception e) {
            VillageVoices.LOG.warn("[village_voices] Knowledge lookup failed: {}", e.toString());
        }
        return out;
    }

    /** Index of the name as a whole word (plurals allowed), or -1. */
    private static int find(String msg, String name) {
        int from = 0;
        while (true) {
            int i = msg.indexOf(name, from);
            if (i < 0) {
                return -1;
            }
            int end = i + name.length();
            boolean startOk = i > 0 && msg.charAt(i - 1) == ' ';
            boolean endOk = end < msg.length() && (msg.charAt(end) == ' ' || msg.charAt(end) == '\''
                    || (msg.charAt(end) == 's' && end + 1 < msg.length() && msg.charAt(end + 1) == ' '));
            if (startOk && endOk) {
                return i;
            }
            from = i + 1;
        }
    }

    // ---------------------------------------------------------------- index

    private static void build(IntegratedServer srv) {
        if (builtFor == srv) {
            return;
        }
        builtFor = srv;
        TOPICS.clear();
        SPAWN_BIOMES.clear();
        BIOME_DIMS.clear();
        CACHE.clear();
        Registry<Biome> biomes = srv.registryAccess().registryOrThrow(Registries.BIOME);
        for (ServerLevel level : srv.getAllLevels()) {
            String dim = pretty(level.dimension().location());
            for (Holder<Biome> h : level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes()) {
                h.unwrapKey().ifPresent(k -> BIOME_DIMS.computeIfAbsent(k.location(), x -> new LinkedHashSet<>()).add(dim));
            }
        }
        for (Map.Entry<ResourceKey<Biome>, Biome> en : biomes.entrySet()) {
            MobSpawnSettings ms = en.getValue().getMobSettings();
            for (MobCategory cat : MobCategory.values()) {
                for (MobSpawnSettings.SpawnerData d : ms.getMobs(cat).unwrap()) {
                    SPAWN_BIOMES.computeIfAbsent(BuiltInRegistries.ENTITY_TYPE.getKey(d.type), x -> new LinkedHashSet<>())
                            .add(en.getKey().location());
                }
            }
        }
        Map<String, Topic> byName = new LinkedHashMap<>();
        for (Map.Entry<String, String> c : custom().entrySet()) {
            String n = norm(c.getKey());
            if (n.length() >= 3) {
                byName.put(n, new Topic(Kind.CUSTOM, null, n, c.getValue()));
            }
        }
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            if (type.getCategory() == MobCategory.MISC && !SPAWN_BIOMES.containsKey(BuiltInRegistries.ENTITY_TYPE.getKey(type))
                    && !DefaultAttributes.hasSupplier(type)) {
                continue;
            }
            add(byName, Kind.ENTITY, BuiltInRegistries.ENTITY_TYPE.getKey(type), type.getDescription().getString());
        }
        for (ResourceLocation id : srv.registryAccess().registryOrThrow(Registries.STRUCTURE).keySet()) {
            add(byName, Kind.STRUCTURE, id, WorldFacts.pretty(id));
        }
        for (ResourceLocation id : biomes.keySet()) {
            add(byName, Kind.BIOME, id, pretty(id));
        }
        for (Item item : BuiltInRegistries.ITEM) {
            add(byName, Kind.ITEM, BuiltInRegistries.ITEM.getKey(item), item.getDescription().getString());
        }
        TOPICS.addAll(byName.values());
        // longest names first so "zombie villager" beats "zombie"; custom entries win ties
        TOPICS.sort(Comparator.comparingInt((Topic t) -> -t.name().length()).thenComparing(t -> t.kind().ordinal()));
    }

    private static void add(Map<String, Topic> map, Kind kind, ResourceLocation id, String name) {
        String n = norm(name);
        if (n.length() < 4 || n.equals("air") || map.containsKey(n)) {
            return;
        }
        map.put(n, new Topic(kind, id, n, null));
    }

    private static String norm(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9' ]", " ").replaceAll("\\s+", " ").trim();
    }

    // ---------------------------------------------------------------- descriptions

    private static String describe(IntegratedServer srv, Topic t) {
        return switch (t.kind()) {
            case CUSTOM -> t.custom();
            case ENTITY -> entity(srv, t.id());
            case STRUCTURE -> structure(srv, t.id());
            case BIOME -> biome(srv, t.id());
            case ITEM -> item(srv, t.id());
        };
    }

    @SuppressWarnings("unchecked")
    private static String entity(IntegratedServer srv, ResourceLocation id) {
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.get(id);
        String name = type.getDescription().getString();
        StringBuilder sb = new StringBuilder(name).append(" (creature");
        String mod = modName(id);
        if (mod != null) {
            sb.append(", from the ").append(mod).append(" lands");
        }
        sb.append("): ");
        MobCategory cat = type.getCategory();
        sb.append(cat == MobCategory.MONSTER ? "hostile" : cat == MobCategory.CREATURE || cat.getName().contains("ambient")
                ? "peaceful" : cat.getName().contains("water") ? "a water creature" : "unusual").append(". ");
        if (DefaultAttributes.hasSupplier(type)) {
            AttributeSupplier a = DefaultAttributes.getSupplier((EntityType<? extends LivingEntity>) type);
            if (a.hasAttribute(Attributes.MAX_HEALTH)) {
                double hp = a.getValue(Attributes.MAX_HEALTH);
                sb.append(hp >= 150 ? "Extremely tough" : hp >= 60 ? "Very tough" : hp >= 30 ? "Tough" : "Not very tough")
                        .append(" (about ").append((int) Math.round(hp / 2)).append(" hearts)");
            }
            if (a.hasAttribute(Attributes.ATTACK_DAMAGE)) {
                double dmg = a.getValue(Attributes.ATTACK_DAMAGE);
                if (dmg > 0) {
                    sb.append(", hits for about ").append(Math.max(1, (int) Math.round(dmg / 2))).append(" hearts");
                }
            }
            sb.append(". ");
        }
        Set<ResourceLocation> where = SPAWN_BIOMES.get(id);
        if (where != null && !where.isEmpty()) {
            sb.append("Roams naturally in ").append(biomeList(where, 8)).append(". ");
        } else {
            sb.append("Not known to roam the land naturally; it is tied to certain places, events or other realms. ");
        }
        List<String> drops = drops(srv, id);
        if (!drops.isEmpty()) {
            sb.append("Drops ").append(String.join(", ", drops)).append(".");
        }
        return sb.toString().trim();
    }

    private static String biomeList(Set<ResourceLocation> biomes, int max) {
        List<String> names = new ArrayList<>();
        Set<String> dims = new LinkedHashSet<>();
        for (ResourceLocation b : biomes) {
            if (names.size() < max) {
                names.add(pretty(b));
            }
            dims.addAll(BIOME_DIMS.getOrDefault(b, Set.of()));
        }
        String s = String.join(", ", names) + (biomes.size() > max ? " and more" : "");
        if (!dims.isEmpty()) {
            s += " (" + String.join(", ", dims) + ")";
        }
        return s;
    }

    private static List<String> drops(IntegratedServer srv, ResourceLocation id) {
        List<String> out = new ArrayList<>();
        ResourceLocation file = ResourceLocation.fromNamespaceAndPath(id.getNamespace(),
                "loot_table/entities/" + id.getPath() + ".json");
        Optional<Resource> res = srv.getResourceManager().getResource(file);
        if (res.isEmpty()) {
            return out;
        }
        try (Reader r = res.get().openAsReader()) {
            collectItems(JsonParser.parseReader(r), out);
        } catch (Exception ignored) {
            // unreadable loot table: no drops listed
        }
        return out.size() > 6 ? out.subList(0, 6) : out;
    }

    private static void collectItems(JsonElement e, List<String> out) {
        if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) {
                collectItems(x, out);
            }
        } else if (e.isJsonObject()) {
            JsonObject o = e.getAsJsonObject();
            if (o.has("type") && o.get("type").isJsonPrimitive() && o.get("type").getAsString().endsWith("item")
                    && o.has("name") && o.get("name").isJsonPrimitive()) {
                ResourceLocation rl = ResourceLocation.tryParse(o.get("name").getAsString());
                if (rl != null && BuiltInRegistries.ITEM.containsKey(rl)) {
                    String n = BuiltInRegistries.ITEM.get(rl).getDescription().getString();
                    if (!out.contains(n)) {
                        out.add(n);
                    }
                }
            }
            for (Map.Entry<String, JsonElement> en : o.entrySet()) {
                if (!en.getKey().equals("conditions") && !en.getKey().equals("functions")) {
                    collectItems(en.getValue(), out);
                }
            }
        }
    }

    private static String structure(IntegratedServer srv, ResourceLocation id) {
        Structure s = srv.registryAccess().registryOrThrow(Registries.STRUCTURE).get(id);
        if (s == null) {
            return null;
        }
        Set<ResourceLocation> bs = new LinkedHashSet<>();
        s.biomes().forEach(h -> h.unwrapKey().ifPresent(k -> bs.add(k.location())));
        StringBuilder sb = new StringBuilder(WorldFacts.pretty(id)).append(" (a place");
        String mod = modName(id);
        if (mod != null) {
            sb.append(", ").append(mod);
        }
        sb.append("): ");
        sb.append(bs.isEmpty() ? "rarely seen." : "found in " + biomeList(bs, 8) + ".");
        return sb.toString();
    }

    private static String biome(IntegratedServer srv, ResourceLocation id) {
        StringBuilder sb = new StringBuilder(pretty(id)).append(" (a kind of land)");
        Set<String> dims = BIOME_DIMS.get(id);
        if (dims != null && !dims.isEmpty()) {
            sb.append(" in ").append(String.join(", ", dims));
        }
        sb.append(".");
        Biome b = srv.registryAccess().registryOrThrow(Registries.BIOME).get(id);
        if (b != null) {
            List<String> mons = new ArrayList<>();
            for (MobSpawnSettings.SpawnerData d : b.getMobSettings().getMobs(MobCategory.MONSTER).unwrap()) {
                String n = d.type.getDescription().getString();
                if (!mons.contains(n) && mons.size() < 6) {
                    mons.add(n);
                }
            }
            if (!mons.isEmpty()) {
                sb.append(" Dangers there: ").append(String.join(", ", mons)).append(".");
            }
        }
        return sb.toString();
    }

    private static String item(IntegratedServer srv, ResourceLocation id) {
        Item item = BuiltInRegistries.ITEM.get(id);
        String name = item.getDescription().getString();
        StringBuilder sb = new StringBuilder(name).append(" (an item");
        String mod = modName(id);
        if (mod != null) {
            sb.append(", ").append(mod);
        }
        sb.append(")");
        if (VillageVoices.VR && id.getNamespace().equals("villages_rebuilt")) {
            String f = io.github.highverve.villagesrebuilt.VillagesRebuiltApi.itemFact(id.getPath());
            if (f != null) {
                return sb.append(": ").append(f).append(".").toString();
            }
        }
        // the game's own recipe first: a modpack's odd recipes (paper from cod) would only mislead
        List<String> madeFrom = null;
        boolean vanilla = false;
        for (RecipeHolder<?> h : srv.getRecipeManager().getRecipes()) {
            ItemStack result;
            try {
                result = h.value().getResultItem(srv.registryAccess());
            } catch (Exception e) {
                continue;
            }
            boolean own = h.id().getNamespace().equals(id.getNamespace());
            if (!result.is(item) || vanilla || madeFrom != null && !own) {
                continue;
            }
            List<String> ing = new ArrayList<>();
            for (Ingredient in : h.value().getIngredients()) {
                ItemStack[] opts = in.getItems();
                if (opts.length > 0) {
                    String n = opts[0].getHoverName().getString();
                    if (!ing.contains(n)) {
                        ing.add(n);
                    }
                }
            }
            if (!ing.isEmpty()) {
                madeFrom = ing;
                vanilla = own;
            }
        }
        if (madeFrom != null) {
            sb.append(": made from ").append(String.join(", ", madeFrom.subList(0, Math.min(6, madeFrom.size()))));
        } else {
            sb.append(": not crafted; you're not sure where it comes from");
        }
        return sb.append(".").toString();
    }

    private static String modName(ResourceLocation id) {
        if (id == null || id.getNamespace().equals("minecraft")) {
            return null;
        }
        return ModList.get().getModContainerById(id.getNamespace())
                .map(c -> c.getModInfo().getDisplayName()).orElse(null);
    }

    static String pretty(ResourceLocation id) {
        String p = id.getPath();
        int slash = p.lastIndexOf('/');
        return (slash >= 0 ? p.substring(slash + 1) : p).replace('_', ' ');
    }

    /** config/action_text/knowledge.json: {"keyword": "fact the villagers know"}. Created with an example. */
    private static Map<String, String> custom() {
        Path f = VoicesSettings.dir().resolve("knowledge.json");
        try {
            if (!Files.exists(f)) {
                Map<String, String> ex = new LinkedHashMap<>();
                ex.put("_example keyword", "Write what villagers should know about it here. Keys are matched as whole words in what you say.");
                Files.createDirectories(f.getParent());
                Files.writeString(f, GSON.toJson(ex), StandardCharsets.UTF_8);
            }
            try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                Map<String, String> m = GSON.fromJson(r, new TypeToken<Map<String, String>>() {
                }.getType());
                if (m != null) {
                    m.keySet().removeIf(k -> k.startsWith("_"));
                    return m;
                }
            }
        } catch (Exception e) {
            VillageVoices.LOG.warn("[village_voices] Bad knowledge.json: {}", e.toString());
        }
        return Map.of();
    }
}
