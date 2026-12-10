package io.github.highverve.villagesrebuilt;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import net.minecraft.world.entity.Mob;
import net.neoforged.fml.ModList;

/**
 * Names and genders. Villages: Rebuilt ships its own female and male name lists (data/villages_rebuilt/names.json)
 * and names every unnamed villager, wandering trader and guard from them. With the Villager Names mod installed it steps aside and
 * lets that mod do the naming. Its names come from Collective's lists, which are read too.
 * Minecraft keeps no gender, so it's worked out from the name: only in the female list = woman, only in the male
 * list = man, otherwise unknown.
 */
final class Gender {
    private static Set<String> female;
    private static Set<String> male;
    /** Names only in one list, ready to pick from. */
    private static java.util.List<String> onlyFemale, onlyMale;
    private static final java.util.Random RNG = new java.util.Random();

    private Gender() {
    }

    private static void load() {
        if (female != null) {
            return;
        }
        female = new HashSet<>();
        male = new HashSet<>();
        try (InputStream in = Gender.class.getResourceAsStream("/data/villages_rebuilt/names.json")) {
            if (in != null) {
                JsonObject o = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                fill(o.getAsJsonArray("female_names"), female);
                fill(o.getAsJsonArray("male_names"), male);
            }
        } catch (Exception e) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Could not read the name lists: {}", e.toString());
        }
        try {
            var info = ModList.get().getModFileById("collective");
            if (info == null) {
                return;
            }
            Path p = info.getFile().findResource("data", "collective", "json", "entity_names.json");
            if (!Files.exists(p)) {
                return;
            }
            try (InputStream in = Files.newInputStream(p)) {
                JsonObject o = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                fill(o.getAsJsonArray("female_names"), female);
                fill(o.getAsJsonArray("male_names"), male);
            }
        } catch (Exception e) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Could not read Collective's name lists: {}", e.toString());
        } finally {
            onlyFemale = new java.util.ArrayList<>(female);
            onlyFemale.removeAll(male);
            onlyMale = new java.util.ArrayList<>(male);
            onlyMale.removeAll(female);
            VillagesRebuilt.LOG.info("[villages_rebuilt] Names loaded ({} female, {} male)", onlyFemale.size(), onlyMale.size());
        }
    }

    private static void fill(JsonArray a, Set<String> into) {
        if (a == null) {
            return;
        }
        for (JsonElement e : a) {
            into.add(e.getAsString().toLowerCase(Locale.ROOT));
        }
    }

    /** "f", "m", or null when the name doesn't say. */
    static String of(Mob mob) {
        if (!mob.hasCustomName()) {
            return null;
        }
        load();
        String trader = Traders.gender(mob.getName().getString());
        if (trader != null) {
            return trader;
        }
        // the first word that's a known name: "Farstrider Wenna", "Old Marek" and "Saffi of the Dunes" all count
        for (String w : mob.getName().getString().trim().split("[\\s-]+")) {
            String n = w.toLowerCase(Locale.ROOT);
            boolean f = female.contains(n), m = male.contains(n);
            if (f || m) {
                return f == m ? null : f ? "f" : "m";
            }
        }
        return null;
    }

    /** A first name that's clearly a woman's ("f") or a man's ("m"), from the same lists; null if unknown. */
    static String randomName(String g, java.util.Random rng) {
        load();
        java.util.List<String> pool = g.equals("f") ? onlyFemale : onlyMale;
        if (pool.isEmpty()) {
            return null;
        }
        String n = pool.get(rng.nextInt(pool.size()));
        return Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    /** True unless the Villager Names mod is installed, which then names villagers and guards instead. */
    static boolean naming() {
        return !ModList.get().isLoaded("villagernames");
    }

    /** Gives an unnamed villager or guard a first name (a woman's or a man's, even odds). */
    static void give(Mob m) {
        if (m.hasCustomName() || m.level().isClientSide() || !naming()) {
            return;
        }
        String n = randomName(RNG.nextBoolean() ? "f" : "m", RNG);
        if (n != null) {
            m.setCustomName(net.minecraft.network.chat.Component.literal(n));
        }
    }

    /** Villagers, wandering traders and guards arriving in the world (born, spawned, or loaded) without a name get one. */
    static void onJoin(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent e) {
        if (e.getLevel().isClientSide() || !(e.getEntity() instanceof Mob m)) {
            return;
        }
        if (m instanceof net.minecraft.world.entity.npc.Villager
                || m instanceof net.minecraft.world.entity.npc.WanderingTrader
                || GuardCompat.type() != null && m.getType() == GuardCompat.type()) {
            give(m);
        }
    }

    /** Could these two be a couple (partners, parents)? Only a woman and a man, so both names must say which. */
    static boolean couple(Mob a, Mob b) {
        String ga = of(a), gb = of(b);
        return ga != null && gb != null && !ga.equals(gb);
    }
}
