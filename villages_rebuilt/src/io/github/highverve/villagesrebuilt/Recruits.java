package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.animal.AbstractGolem;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Cat;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.VillagerType;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

/**
 * The Allies page: an Advisor pays emeralds to bring the village more folk. Villagers come from elsewhere and
 * arrive at midday; guards within a minute; golems are built by a villager at the golem yard (modded ones the village
 * can't put together just appear there after a minute); livestock come in pairs to the pen; cats, a hive of bees (to
 * the Supplies chest) and a wandering trader too. Limits keep it sparse; standing earns a discount, and a village
 * under threat gets its guards sooner and cheaper. Where folk arrive, the pen and the golem yard can be marked from
 * the page (the bell, until then).
 */
final class Recruits {
    private Recruits() {
    }

    private static final Random RNG = new Random();

    /** A village's orders and its marked spots. */
    static final class Village {
        List<Order> orders = new ArrayList<>();
        int nextId = 1;
        int[] arrive, pen, yard;
    }

    /** One recruit on the way. */
    static final class Order {
        int id, price, stage, placed;
        /** villager, guard, golem, animal, cat, bees, trader */
        String kind = "", type = "", payer = "", from = "", label = "";
        /** Paid by an Elder out of the treasury (refunds go back there). */
        boolean treasury;
        long due, stageAt;
        /** When the golem's builder was last moved to the yard (game time). */
        long movedAt;
        /** Who's walking in (or, for a golem, the villager building it); a second for livestock. */
        String entity = "", entity2 = "";
    }

    private static Map<String, Village> all() {
        return LifeState.data.recruits;
    }

    /** Where the village's livestock are brought (marked with the Rallying Flag), or null. */
    static BlockPos pen(ServerLevel level, BlockPos main) {
        Village vl = all().get(Builds.vkey(level, main));
        return vl == null || vl.pen == null ? null : new BlockPos(vl.pen[0], vl.pen[1], vl.pen[2]);
    }

    private static Village of(String vk) {
        return all().computeIfAbsent(vk, k -> new Village());
    }

    // ---------------------------------------------------------------- what's on offer

    /** A golem on offer: a guardian (an iron golem's match, by health) or a helper about the place. */
    private record Golem(String id, String name, int price, String icon, boolean guardian, float health) {
    }

    private record Beast(String id, String name, int price, String icon) {
    }

    private static List<Golem> golems;
    private static List<Beast> beasts;

    static void clear() {
        golems = null;
        beasts = null;
        ASKS.clear();
    }

    private static String eggOf(EntityType<?> t, String fallback) {
        SpawnEggItem egg = SpawnEggItem.byId(t);
        return egg != null ? BuiltInRegistries.ITEM.getKey(egg).toString() : fallback;
    }

    private static String nameOf(EntityType<?> t) {
        return t.getDescription().getString();
    }

    private static boolean vanillaBuilt(String id) {
        return id.equals("minecraft:iron_golem") || id.equals("minecraft:snow_golem");
    }

    /**
     * A big golem, by the same health check the golem yard sorts guardians from helpers by: an iron golem, or any
     * *_golem with near an iron golem's health (never a hay or barrel golem).
     */
    static boolean guardian(Mob m) {
        ResourceLocation rl = BuiltInRegistries.ENTITY_TYPE.getKey(m.getType());
        return rl.getPath().endsWith("golem") && m.getMaxHealth() >= LifeSettings.get().recruitGuardianHealth;
    }

    /** A golem's health, by making one (and throwing it away); 0 if it can't be made. */
    private static float health(ServerLevel level, EntityType<?> t) {
        try {
            Entity e = t.create(level);
            if (e == null) {
                return 0;
            }
            float hp = e instanceof net.minecraft.world.entity.LivingEntity le ? le.getMaxHealth() : 0;
            e.discard();
            return hp;
        } catch (Throwable ex) {
            return 0;
        }
    }

    /**
     * Snow and iron golems, then any modded golem (an entity named *_golem). Those with an iron golem's health or near
     * it are guardians; the rest are helpers.
     */
    private static List<Golem> golems(ServerLevel level) {
        if (golems != null) {
            return golems;
        }
        LifeSettings cfg = LifeSettings.get();
        List<Golem> out = new ArrayList<>();
        out.add(new Golem("minecraft:snow_golem", "Snow Golem", cfg.recruitSnowGolem, "minecraft:snow_block", false, 4));
        out.add(new Golem("minecraft:iron_golem", "Iron Golem", cfg.recruitIronGolem, "minecraft:iron_block", true, 100));
        List<Golem> mods = new ArrayList<>();
        for (var t : BuiltInRegistries.ENTITY_TYPE) {
            ResourceLocation rl = BuiltInRegistries.ENTITY_TYPE.getKey(t);
            String id = rl.toString();
            if (rl.getNamespace().equals("minecraft") || !rl.getPath().endsWith("golem") || !t.canSummon()
                    || cfg.recruitHidden.contains(id)) {
                continue;
            }
            int price = cfg.recruitGolemPrices.getOrDefault(id, cfg.recruitModGolem);
            float hp = health(level, t);
            mods.add(new Golem(id, nameOf(t), price, eggOf(t, "minecraft:carved_pumpkin"), hp >= cfg.recruitGuardianHealth, hp));
        }
        mods.sort(java.util.Comparator.comparing(Golem::name));
        out.addAll(mods);
        golems = out;
        return out;
    }

    /**
     * Breedable animals, vanilla and modded: creatures that are Animals, not tamed pets and not fighters (unless
     * allowed), priced by how big they are, a pair at a time.
     */
    private static List<Beast> beasts(ServerLevel level) {
        if (beasts != null) {
            return beasts;
        }
        LifeSettings cfg = LifeSettings.get();
        List<Beast> out = new ArrayList<>();
        for (var t : BuiltInRegistries.ENTITY_TYPE) {
            String id = BuiltInRegistries.ENTITY_TYPE.getKey(t).toString();
            if (t.getCategory() != MobCategory.CREATURE || !t.canSummon() || cfg.recruitHidden.contains(id)
                    || id.equals("minecraft:bee") || id.equals("minecraft:cat")) {
                continue;
            }
            Entity e;
            try {
                e = t.create(level);
            } catch (Throwable ex) {
                continue;
            }
            if (!(e instanceof Animal a) || e instanceof TamableAnimal) {
                if (e != null) {
                    e.discard();
                }
                continue;
            }
            boolean fighter = a.getAttributes().hasAttribute(Attributes.ATTACK_DAMAGE);
            float hp = a.getMaxHealth();
            a.discard();
            if (fighter && !cfg.recruitAnimalsAllowed.contains(id)) {
                continue;
            }
            out.add(new Beast(id, nameOf(t), Math.max(3, Math.round(hp * 0.6f)), eggOf(t, "minecraft:lead")));
        }
        out.sort(java.util.Comparator.comparing(Beast::name));
        beasts = out;
        return out;
    }

    // ---------------------------------------------------------------- counts and limits

    private static int radius(ServerLevel level, BlockPos bell) {
        Settlements.Settlement s = Settlements.ofBell(level, bell);
        return s != null ? s.radius : 64;
    }

    private static AABB area(ServerLevel level, BlockPos bell) {
        int r = radius(level, bell);
        return new AABB(bell).inflate(r, 32, r);
    }

    private static int pending(Village vl, String kind, String type) {
        int n = 0;
        for (Order o : vl.orders) {
            if (o.kind.equals(kind) && (type == null || o.type.equals(type))) {
                n++;
            }
        }
        return n;
    }

    /** Counts asked for over and over while the pages are put together: worked out once a tick. */
    private static long memoAt = -1;
    private static final Map<String, Integer> MEMO = new HashMap<>();

    private static int memo(ServerLevel level, String key, java.util.function.IntSupplier f) {
        if (level.getGameTime() != memoAt) {
            MEMO.clear();
            memoAt = level.getGameTime();
        }
        Integer v = MEMO.get(key);
        if (v == null) {
            v = f.getAsInt();
            MEMO.put(key, v);
        }
        return v;
    }

    private static int villagers(ServerLevel level, BlockPos bell) {
        return memo(level, "folk" + bell, () -> level.getEntitiesOfClass(Villager.class, area(level, bell), Villager::isAlive).size());
    }

    /** The golem and animal lists, made while the world loads (making one of every creature takes a moment). */
    static void warm(MinecraftServer srv) {
        try {
            ServerLevel level = srv.overworld();
            golems(level);
            beasts(level);
        } catch (RuntimeException ex) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Couldn't list recruits ahead of time: {}", ex.toString());
        }
    }

    private static long freeBeds(ServerLevel level, BlockPos bell) {
        long beds = level.getPoiManager().getCountInRange(h -> h.is(net.minecraft.world.entity.ai.village.poi.PoiTypes.HOME),
                bell, radius(level, bell), net.minecraft.world.entity.ai.village.poi.PoiManager.Occupancy.ANY);
        return beds - villagers(level, bell);
    }

    /** Why one more of these can't be had right now, or null. */
    private static String limit(ServerLevel level, BlockPos bell, Village vl, String kind, String type) {
        int folk = villagers(level, bell);
        AABB box = area(level, bell);
        switch (kind) {
            case "villager" -> {
                long free = freeBeds(level, bell) - pending(vl, "villager", null);
                return free > 0 ? null : "Needs a free bed";
            }
            case "guard" -> {
                if (GuardCompat.type() == null) {
                    return "Needs Guard Villagers";
                }
                int have = level.getEntities(GuardCompat.type(), box, Entity::isAlive).size() + pending(vl, "guard", null);
                return have < Math.max(1, folk / 3) ? null : "One guard per three villagers";
            }
            case "golem" -> {
                // guardians (iron golems and their like) and helpers are counted apart
                Map<String, Boolean> tier = new HashMap<>();
                for (Golem g : golems(level)) {
                    tier.put(g.id(), g.guardian());
                }
                Boolean guardian = tier.get(type);
                if (guardian == null) {
                    return "Unknown golem";
                }
                int have = memo(level, "golems" + guardian + bell, () -> {
                    int n = 0;
                    for (Mob m : level.getEntitiesOfClass(Mob.class, box, Entity::isAlive)) {
                        if (guardian.equals(tier.get(BuiltInRegistries.ENTITY_TYPE.getKey(m.getType()).toString()))) {
                            n++;
                        }
                    }
                    return n;
                });
                for (Order o : vl.orders) {
                    if (o.kind.equals("golem") && guardian.equals(tier.get(o.type))) {
                        have++;
                    }
                }
                int cap = guardian ? 1 + folk / 10 : 3 + folk / 5;
                return have < cap ? null : guardian ? "One guardian golem per ten villagers"
                        : "Three helper golems, and one more per five villagers";
            }
            case "animal" -> {
                int have = memo(level, "animals" + bell, () -> level.getEntitiesOfClass(Animal.class, box,
                        a -> a.isAlive() && !(a instanceof TamableAnimal)).size()) + pending(vl, "animal", null);
                return have < 16 + 2 * folk ? null : "The village has all the livestock it can keep";
            }
            case "wolf" -> {
                return pending(vl, "wolf", null) == 0 ? null : "One is on the way";
            }
            case "cat" -> {
                int have = level.getEntitiesOfClass(Cat.class, box, Entity::isAlive).size() + pending(vl, "cat", null);
                return have < 1 + folk / 6 ? null : "One cat per six villagers";
            }
            case "bees" -> {
                return pending(vl, "bees", null) == 0 ? null : "A hive is on its way";
            }
            case "trader" -> {
                boolean near = !level.getEntitiesOfClass(WanderingTrader.class, new AABB(bell).inflate(96), Entity::isAlive)
                        .isEmpty();
                return near ? "A wandering trader is already here" : pending(vl, "trader", null) > 0 ? "One is on the way" : null;
            }
            default -> {
                return null;
            }
        }
    }

    /** A village in danger (deaths lately, or the elder's call to deal with a threat). */
    private static boolean threatened(ServerLevel level, BlockPos bell) {
        return Threats.danger(level, bell) > 0.15 || Threats.workEnd(level, bell) < 11500;
    }

    /** Off the price: 10% at Advisor standing, 20% when deeply trusted; guards a quarter off while threatened. */
    private static int price(ServerLevel level, BlockPos bell, ServerPlayer p, String kind, int base) {
        int st = memo(level, "regard" + bell + p.getUUID(), () -> Crimes.villageRegard(level, bell, p));
        double f = st >= 80 ? 0.8 : st >= 50 ? 0.9 : 1.0;
        if (kind.equals("guard") && threatened(level, bell)) {
            f *= 0.75;
        }
        return Math.max(1, (int) Math.round(base * f));
    }

    // ---------------------------------------------------------------- paying

    private static boolean pay(ServerPlayer p, int n) {
        if (p.getAbilities().instabuild) {
            return true;
        }
        var inv = p.getInventory();
        if (inv.countItem(Items.EMERALD) < n) {
            return false;
        }
        int left = n;
        for (int i = 0; i < inv.getContainerSize() && left > 0; i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(Items.EMERALD) && s.getComponentsPatch().isEmpty()) {
                int k = Math.min(left, s.getCount());
                s.shrink(k);
                left -= k;
            }
        }
        return left == 0;
    }

    private static void refund(ServerLevel level, BlockPos bell, Order o) {
        if (o.treasury) {
            Treasury.add(level, bell, o.price, "back: " + o.label + " cancelled", false);
            return;
        }
        ServerPlayer p = null;
        try {
            p = level.getServer().getPlayerList().getPlayer(UUID.fromString(o.payer));
        } catch (IllegalArgumentException ignored) {
        }
        int n = o.price;
        if (p != null && !p.getAbilities().instabuild) {
            while (n > 0) {
                int k = Math.min(64, n);
                ItemStack s = new ItemStack(Items.EMERALD, k);
                if (!p.getInventory().add(s)) {
                    p.drop(s, false);
                }
                n -= k;
            }
        } else if (p == null) {
            Storehouse.put(level, bell, "minecraft:emerald", n); // they're away: it waits in the Supplies chest
        }
    }

    // ---------------------------------------------------------------- the page

    private static String spot(BlockPos bell, int[] at, String what) {
        if (at == null) {
            return what + ": at the bell";
        }
        int dx = at[0] - bell.getX(), dz = at[2] - bell.getZ();
        return what + ": " + Math.round(Math.hypot(dx, dz)) + " blocks " + compass(dx, dz) + " of the bell";
    }

    private static String compass(double dx, double dz) {
        if (Math.abs(dx) < 1 && Math.abs(dz) < 1) {
            return "at";
        }
        String[] n = {"east", "southeast", "south", "southwest", "west", "northwest", "north", "northeast"};
        double a = Math.toDegrees(Math.atan2(dz, dx));
        return n[(int) Math.floorMod(Math.round(a / 45.0), 8)];
    }

    private static String when(ServerLevel level, Order o) {
        long now = level.getGameTime();
        if (o.stage > 0) {
            return switch (o.kind) {
                case "golem" -> o.placed <= 0 ? "a builder is on the way" : vanillaBuilt(o.type) ? "being built"
                        : "being made, " + Math.min(99, o.placed * 100 / workFor(level, o.type)) + "%";
                default -> "walking in from the " + o.from;
            };
        }
        long t = Math.max(0, o.due - now);
        if (o.kind.equals("villager")) {
            return t > 12000 ? "arrives tomorrow at midday" : "arrives at midday";
        }
        return t < 1200 ? "within a minute" : "in about " + (t + 600) / 1200 + " minutes";
    }

    private static Net.Row offer(String title, String sub, String icon, String why, int price, String action, boolean advisor,
            String button) {
        String detail = price + " emeralds · " + sub + (why != null ? " · " + why : "");
        return new Net.Row(title, detail, icon == null ? List.of() : List.of(icon), button,
                why != null ? "" : advisor ? action : Roles.needRole(Roles.STEWARD));
    }

    /** The rows the Recruits page always shows at the top (who pays, the three spots, the emeralds in hand). */
    static final int FIXED = 5;

    private static final String[] SPOTS = {"Arrivals", "Livestock Pen", "Golem Yard"};
    private static final String[] SPOT_KEYS = {"arrive", "pen", "yard"};
    private static final String[] SPOT_ICONS = {"minecraft:bell", "minecraft:oak_fence_gate", "minecraft:carved_pumpkin"};

    private static int[] spotOf(Village vl, int i) {
        return i == 0 ? vl.arrive : i == 1 ? vl.pen : vl.yard;
    }

    /** The Allies page: who pays, the three spots, the emeralds in hand; then what's on the way. */
    static List<Net.Row> rows(ServerLevel level, BlockPos bell, ServerPlayer p) {
        boolean advisor = Roles.can(level, bell, p, Roles.STEWARD);
        Village vl = of(Builds.vkey(level, Crimes.main(level, bell)));
        List<Net.Row> out = new ArrayList<>();
        boolean elder = advisor; // the Steward, an Advisor or the Elder: they recruit with the treasury's emeralds
        out.add(new Net.Row(advisor ? "Recruiting for " + Standing.placeName(level, bell)
                : "Only the Steward, an Advisor or the Elder may recruit here",
                elder ? "Paid from the treasury" : "Paid in emeralds from your inventory"));
        for (int i = 0; i < 3; i++) {
            int[] at = spotOf(vl, i);
            out.add(new Net.Row(spot(bell, at, SPOTS[i]), "", List.of(SPOT_ICONS[i]), advisor && at != null ? "Reset" : "",
                    "rec:reset:" + SPOT_KEYS[i]));
        }
        // what's in hand, what the treasury holds (for those who recruit with it), and creative's free hand
        StringBuilder em = new StringBuilder(p.getInventory().countItem(Items.EMERALD) + " (personal)");
        if (elder) {
            em.append(", ").append(Treasury.balance(level, bell)).append(" (treasury)");
        }
        if (p.getAbilities().instabuild) {
            em.append(", free in creative");
        }
        out.add(new Net.Row(Net.CENTER, em.toString(), List.of("minecraft:emerald"), "", ""));
        boolean yardBusy = false;
        for (Order o : vl.orders) {
            boolean queued = o.kind.equals("golem") && yardBusy;
            yardBusy |= o.kind.equals("golem");
            out.add(new Net.Row(o.label, (queued ? "waiting its turn at the golem yard" : when(level, o)) + " · " + o.price
                    + " emeralds paid", List.of(),
                    advisor && o.stage == 0 ? "Cancel" : "", "rec:cancel:" + o.id));
        }
        return out;
    }

    /** The Recruit page: everyone the village can send for, with prices and limits. */
    static List<Net.Row> offers(ServerLevel level, BlockPos bell, ServerPlayer p) {
        boolean advisor = Roles.can(level, bell, p, Roles.STEWARD);
        Village vl = of(Builds.vkey(level, Crimes.main(level, bell)));
        LifeSettings cfg = LifeSettings.get();
        List<Net.Row> out = new ArrayList<>();
        out.add(Net.divider("Villagers"));
        out.add(offer("Villager", "a migrant from another village, arriving at midday; choose a trade for "
                        + cfg.recruitProfession + " more", "minecraft:villager_spawn_egg",
                limit(level, bell, vl, "villager", ""), price(level, bell, p, "villager", cfg.recruitVillager), "rec:villager",
                advisor, "Recruit"));
        if (GuardCompat.type() != null) {
            out.add(offer("Guard", threatened(level, bell) ? "comes at once, any time of day" : "arrives within a minute, any time",
                    eggOf(GuardCompat.type(), "minecraft:iron_sword"), limit(level, bell, vl, "guard", ""),
                    price(level, bell, p, "guard", cfg.recruitGuard), "rec:guard", advisor, "Recruit"));
        }
        out.add(Net.divider("Golems"));
        for (Golem g : golems(level)) {
            out.add(offer(g.name(), "created at the golem yard" + (g.guardian() ? " · a guardian" : ""), g.icon(),
                    limit(level, bell, vl, "golem", g.id()), price(level, bell, p, "golem", g.price()), "rec:golem:" + g.id(),
                    advisor, "Create"));
        }
        out.add(Net.divider("Livestock"));
        for (Beast b : beasts(level)) {
            out.add(offer(b.name(), "brought to the livestock pen", b.icon(), limit(level, bell, vl, "animal", b.id()),
                    price(level, bell, p, "animal", b.price()), "rec:animal:" + b.id(), advisor, "Purchase"));
        }
        out.add(Net.divider("Others"));
        out.add(offer("Cat", "keeps phantoms and creepers away", "minecraft:cat_spawn_egg", limit(level, bell, vl, "cat", ""),
                price(level, bell, p, "cat", cfg.recruitCat), "rec:cat", advisor, "Purchase"));
        out.add(offer("Wolf", "a tame wolf of your own: it comes to find you", "minecraft:wolf_spawn_egg",
                limit(level, bell, vl, "wolf", ""), price(level, bell, p, "wolf", cfg.recruitWolf), "rec:wolf", advisor,
                "Purchase"));
        out.add(offer("Beehive", "three bees in a hive, left in the Supplies chest: place it by the crops",
                "minecraft:beehive", limit(level, bell, vl, "bees", ""), price(level, bell, p, "bees", cfg.recruitBees),
                "rec:bees", advisor, "Purchase"));
        out.add(offer("Wandering Trader", "comes to the bell to trade, and stays a couple of days",
                "minecraft:wandering_trader_spawn_egg", limit(level, bell, vl, "trader", ""),
                price(level, bell, p, "trader", cfg.recruitTrader), "rec:trader", advisor, "Visit"));
        return out;
    }

    /** An ally's name for a vote ("an Iron Golem"), or null when there's no such ally to vote for. */
    static String allyLabel(ServerLevel level, String kind, String type) {
        String n = switch (kind) {
            case "villager" -> "Villager";
            case "guard" -> GuardCompat.type() != null ? "Guard" : null;
            case "cat" -> "Cat";
            case "bees" -> "Beehive";
            case "trader" -> "Wandering Trader";
            case "golem" -> golems(level).stream().filter(g -> g.id().equals(type)).map(Golem::name).findFirst().orElse(null);
            case "animal" -> beasts(level).stream().filter(b -> b.id().equals(type)).map(Beast::name).findFirst().orElse(null);
            default -> null;
        };
        return n == null ? null : ("AEIOUaeiou".indexOf(n.charAt(0)) >= 0 ? "an " : "a ") + n;
    }

    /** Call a Vote → Recruit an Ally: everything the Recruit page offers (but a wolf, a player's own), paid from the treasury. */
    static List<Net.Row> voteOffers(ServerLevel level, BlockPos bell) {
        List<Net.Row> out = new ArrayList<>();
        out.add(new Net.Row(Net.CENTER, "Paid from the treasury: " + Treasury.balance(level, bell) + " emeralds",
                List.of("minecraft:emerald"), "", ""));
        out.add(Net.divider("Villagers"));
        out.add(voteOffer(level, bell, "villager", "", "minecraft:villager_spawn_egg", "a migrant, any trade"));
        if (GuardCompat.type() != null) {
            out.add(voteOffer(level, bell, "guard", "", eggOf(GuardCompat.type(), "minecraft:iron_sword"), "keeps the village safe"));
        }
        out.add(Net.divider("Golems"));
        for (Golem g : golems(level)) {
            out.add(voteOffer(level, bell, "golem", g.id(), g.icon(), "created at the golem yard" + (g.guardian() ? " · a guardian" : "")));
        }
        out.add(Net.divider("Livestock"));
        for (Beast b : beasts(level)) {
            out.add(voteOffer(level, bell, "animal", b.id(), b.icon(), "brought to the livestock pen"));
        }
        out.add(Net.divider("Others"));
        out.add(voteOffer(level, bell, "cat", "", "minecraft:cat_spawn_egg", "keeps phantoms and creepers away"));
        out.add(voteOffer(level, bell, "bees", "", "minecraft:beehive", "three bees, left in the Supplies chest"));
        out.add(voteOffer(level, bell, "trader", "", "minecraft:wandering_trader_spawn_egg", "comes to trade for a couple of days"));
        return out;
    }

    private static Net.Row voteOffer(ServerLevel level, BlockPos bell, String kind, String type, String icon, String sub) {
        Village vl = of(Builds.vkey(level, Crimes.main(level, bell)));
        String label = allyLabel(level, kind, type);
        int price = basePrice(level, kind, type);
        String why = limit(level, bell, vl, kind, type);
        if (why == null && Treasury.balance(level, bell) < price) {
            why = "The treasury can't pay";
        }
        int n = why != null ? -60 : voteNeed(level, bell, kind, type);
        String title = label == null ? kind : label.replaceFirst("^an? ", "");
        return new Net.Row(title, price + " emeralds · " + sub + " · " + (why != null ? why.toLowerCase(Locale.ROOT)
                : n >= 15 ? "the village needs one" : "not much needed"), icon == null ? List.of() : List.of(icon), "Propose",
                why != null ? Net.TIP + why : "vote:add:ally:" + kind + "|" + type);
    }

    static List<Net.Row> buttons(boolean advisor) {
        return List.of(new Net.Row("Recruit", "", List.of(), "", "goto:" + Ledger.RECRUIT),
                new Net.Row("Night Watch", "", List.of(), "", "goto:" + Ledger.WATCH),
                new Net.Row("Get Rallying Flag", "", List.of(), "", "rec:tool"));
    }

    // ---------------------------------------------------------------- the Rallying Flag

    static final String TOOL = "village_life_rally_tool";

    static ItemStack tool(ServerLevel level, String vk) {
        ItemStack s = new ItemStack(ModItems.RALLYING_TOOL.get());
        name(s, 0);
        s.set(DataComponents.LORE, new net.minecraft.world.item.component.ItemLore(List.of(
                Component.literal("Right-click the ground to mark where").withStyle(ChatFormatting.GRAY),
                Component.literal("newcomers, livestock or golems go,").withStyle(ChatFormatting.GRAY),
                Component.literal("click a cell you've built (Jail),").withStyle(ChatFormatting.GRAY),
                Component.literal("mark a Watch Post, or tap a Golem").withStyle(ChatFormatting.GRAY),
                Component.literal("Patrol in order (right-click air: save).").withStyle(ChatFormatting.GRAY),
                Component.literal("Sneak + scroll to change which.").withStyle(ChatFormatting.GRAY),
                Component.literal("Sneak-click to set it back to the bell.").withStyle(ChatFormatting.GRAY))));
        net.minecraft.world.item.component.CustomData.update(DataComponents.CUSTOM_DATA, s, t -> {
            t.putString(TOOL, "rally");
            if (vk != null) {
                t.putString("vk", vk);
            }
        });
        return s;
    }

    static boolean isTool(ItemStack s) {
        var cd = s.get(DataComponents.CUSTOM_DATA);
        return cd != null && cd.copyTag().contains(TOOL);
    }

    /** The flag's marks: the three spots, then Jail, Watch Post and Golem Patrol. */
    static final int MODES = 6, JAIL = 3, POST = 4, PATROL = 5;
    private static final String[] MODE_NAMES = {"Arrivals", "Livestock Pen", "Golem Yard", "Jail", "Watch Post", "Golem Patrol"};

    private static int mode(ItemStack held) {
        return Math.floorMod(Works.tag(held).getInt("mode"), MODES);
    }

    private static void name(ItemStack s, int mode) {
        s.set(DataComponents.CUSTOM_NAME, Component.literal("Rallying Flag · " + MODE_NAMES[mode])
                .setStyle(net.minecraft.network.chat.Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
    }

    private static void turn(ServerPlayer p, int d) {
        ItemStack held = p.getMainHandItem();
        if (!isTool(held)) {
            return;
        }
        int mode = Math.floorMod(Works.tag(held).getInt("mode") + d, MODES);
        Works.setTag(held, x -> x.putInt("mode", mode));
        name(held, mode);
    }

    static void onRightClickBlock(net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickBlock e) {
        ItemStack held = e.getItemStack();
        if (!isTool(held)) {
            return;
        }
        if (e.getLevel().getBlockState(e.getPos()).getBlock() instanceof net.minecraft.world.level.block.BellBlock) {
            return; // the bell opens the Ledger, whatever's in hand
        }
        e.setCanceled(true);
        e.setCancellationResult(net.minecraft.world.InteractionResult.SUCCESS);
        if (!(e.getLevel() instanceof ServerLevel level) || !(e.getEntity() instanceof ServerPlayer p)
                || e.getHand() != net.minecraft.world.InteractionHand.MAIN_HAND) {
            return;
        }
        BlockPos at = e.getPos().relative(e.getFace() == null ? Direction.UP : e.getFace());
        BlockPos bell = Works.toolBell(level, p, held, at, "where the village's recruits go");
        if (bell == null) {
            return;
        }
        int mode = mode(held);
        if (mode == POST || mode == PATROL) {
            if (!Roles.can(level, bell, p, Roles.MARSHAL)) {
                Works.say(p, "Only the Marshal, an Advisor or the Elder of " + Standing.placeName(level, bell)
                        + (mode == POST ? " may mark watch posts." : " may set the golems' routes."), ChatFormatting.RED);
                return;
            }
            p.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
            if (mode == POST) {
                Watch.mark(level, Crimes.main(level, bell), p, at, p.isSecondaryUseActive());
            } else {
                Watch.routePoint(level, Crimes.main(level, bell), p, held, at, p.isSecondaryUseActive());
            }
            return;
        }
        if (mode == JAIL) {
            if (!Roles.can(level, bell, p, Roles.MARSHAL)) {
                Works.say(p, "Only the Marshal, an Advisor or the Elder of " + Standing.placeName(level, bell)
                        + " may mark jail cells.", ChatFormatting.RED);
                return;
            }
            p.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
            Jails.mark(level, Crimes.main(level, bell), p, e.getPos(), at, p.isSecondaryUseActive());
            return;
        }
        if (!Roles.can(level, bell, p, Roles.STEWARD)) {
            Works.say(p, "Only an Advisor of " + Standing.placeName(level, bell) + " may mark that.", ChatFormatting.RED);
            return;
        }
        Village vl = of(Builds.vkey(level, Crimes.main(level, bell)));
        int[] c = p.isSecondaryUseActive() ? null : new int[] {at.getX(), at.getY(), at.getZ()};
        switch (mode) {
            case 0 -> vl.arrive = c;
            case 1 -> vl.pen = c;
            default -> vl.yard = c;
        }
        LifeState.save();
        p.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
        if (c == null) {
            Works.say(p, Msg.g(SPOTS[mode]) + ": back to the bell.", ChatFormatting.GOLD);
            return;
        }
        level.sendParticles(p, ParticleTypes.HAPPY_VILLAGER, true, at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5, 20,
                0.5, 0.5, 0.5, 0);
        level.playSound(null, at, SoundEvents.NOTE_BLOCK_BELL.value(), SoundSource.PLAYERS, 0.6f, 1.4f);
        Works.say(p, (mode == 0 ? Msg.g("Newcomers") + " will make for" : mode == 1 ? Msg.g("Livestock") + " will be brought to"
                : Msg.g("Golems") + " will be built at") + " this spot.", ChatFormatting.GOLD);
    }

    /** Right-click in the air on Golem Patrol: saves the route drawn. */
    static void onRightClickItem(net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickItem e) {
        ItemStack held = e.getItemStack();
        if (!isTool(held) || mode(held) != PATROL || e.getHand() != net.minecraft.world.InteractionHand.MAIN_HAND) {
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(net.minecraft.world.InteractionResult.SUCCESS);
        if (e.getLevel() instanceof ServerLevel level && e.getEntity() instanceof ServerPlayer p) {
            Watch.saveRoute(level, p, held);
        }
    }

    /** Colours for the three spots' outlines: arrivals gold, the pen green, the golem yard pale blue. */
    private static final int[] SPOT_COLOURS = {0xFFD24A, 0x6CE05A, 0x60F0FF};

    /** While the tool's held: an outline on each marked spot (a column two high), the one it's set to brightest. */
    static void outline(ServerLevel level, ServerPlayer p, ItemStack held, Outlines.Out out) {
        String vk = Works.tag(held).getString("vk");
        BlockPos bell = vk.isEmpty() ? Crimes.bell(level, p.blockPosition(), 96) : Works.bellOf(level, vk);
        if (bell == null) {
            return;
        }
        if (vk.isEmpty()) {
            bell = Crimes.main(level, bell);
        }
        int mode = mode(held);
        if (mode == JAIL) {
            Jails.outline(level, Crimes.main(level, bell), out);
            return;
        }
        if (mode == POST || mode == PATROL) {
            Watch.outline(level, Crimes.main(level, bell), mode == POST, held, out);
            return;
        }
        Village vl = all().get(Builds.vkey(level, Crimes.main(level, bell)));
        for (int i = 0; i < 3; i++) {
            int[] at = vl == null ? null : spotOf(vl, i);
            if (at == null) {
                continue;
            }
            out.add(at[0], at[1], at[2], SPOT_COLOURS[i]);
            out.add(at[0], at[1] + 1, at[2], SPOT_COLOURS[i]);
        }
    }

    // ---------------------------------------------------------------- ordering

    private record Asking(String dim, BlockPos bell) {
    }

    private static final Map<UUID, Asking> ASKS = new HashMap<>();

    static void init() {
        Net.on("recruit_villager", Recruits::onTradeChosen);
        Net.on("rallyscroll", (p, choice, text, t) -> turn(p, "-1".equals(choice) ? -1 : 1));
    }

    private static String profName(VillagerProfession prof) {
        ResourceLocation rl = BuiltInRegistries.VILLAGER_PROFESSION.getKey(prof);
        String key = "entity.minecraft.villager." + (rl.getNamespace().equals("minecraft") ? "" : rl.getNamespace() + ".")
                + rl.getPath();
        String s = Component.translatable(key).getString();
        if (s.equals(key)) {
            s = rl.getPath().replace('_', ' ');
            s = Character.toUpperCase(s.charAt(0)) + s.substring(1);
        }
        return s;
    }

    private static String workstation(VillagerProfession prof) {
        for (var h : BuiltInRegistries.POINT_OF_INTEREST_TYPE.holders().toList()) {
            if (prof.heldJobSite().test(h) && !h.value().matchingStates().isEmpty()) {
                Item it = h.value().matchingStates().iterator().next().getBlock().asItem();
                if (it != Items.AIR) {
                    return BuiltInRegistries.ITEM.getKey(it).toString();
                }
            }
        }
        return null;
    }

    private static void askTrade(ServerLevel level, BlockPos bell, ServerPlayer p) {
        LifeSettings cfg = LifeSettings.get();
        int base = price(level, bell, p, "villager", cfg.recruitVillager);
        int more = price(level, bell, p, "villager", cfg.recruitVillager + cfg.recruitProfession);
        List<Net.Option> opts = new ArrayList<>();
        opts.add(new Net.Option("any", "Any trade (" + base + " emeralds)",
                "", List.of("minecraft:villager_spawn_egg"), null));
        List<Net.Option> trades = new ArrayList<>();
        for (VillagerProfession prof : BuiltInRegistries.VILLAGER_PROFESSION) {
            if (prof == VillagerProfession.NONE || prof == VillagerProfession.NITWIT) {
                continue;
            }
            String ws = workstation(prof);
            String id = BuiltInRegistries.VILLAGER_PROFESSION.getKey(prof).toString();
            trades.add(new Net.Option(id, profName(prof) + " (" + more + " emeralds)",
                    "Keeps this trade for life, workstation or not.", ws == null ? List.of() : List.of(ws), null));
        }
        trades.sort(java.util.Comparator.comparing(Net.Option::label));
        opts.addAll(trades);
        ASKS.put(p.getUUID(), new Asking(level.dimension().location().toString(), bell));
        Net.ask(p, new Net.Ask("recruit_villager", "Recruit a Villager",
                "A migrant from another village, arriving at midday.", "", "",
                opts, "any"));
    }

    private static void onTradeChosen(ServerPlayer p, String choice, String text, boolean toggled) {
        Asking a = ASKS.remove(p.getUUID());
        if (a == null || choice.isEmpty() || !(p.level() instanceof ServerLevel level)
                || !level.dimension().location().toString().equals(a.dim()) || !Roles.can(level, a.bell(), p, Roles.STEWARD)) {
            return;
        }
        LifeSettings cfg = LifeSettings.get();
        boolean any = choice.equals("any");
        VillagerProfession prof = any ? null : BuiltInRegistries.VILLAGER_PROFESSION.get(ResourceLocation.tryParse(choice));
        if (!any && (prof == null || prof == VillagerProfession.NONE)) {
            return;
        }
        int cost = price(level, a.bell(), p, "villager", cfg.recruitVillager + (any ? 0 : cfg.recruitProfession));
        order(level, a.bell(), p, "villager", any ? "" : choice, cost,
                any ? "Villager" : "Villager (" + profName(prof) + ")");
    }

    /** Pays and puts the order in; tells the player either way. */
    private static int basePrice(ServerLevel level, String kind, String type) {
        LifeSettings cfg = LifeSettings.get();
        switch (kind) {
            case "villager" -> {
                return cfg.recruitVillager;
            }
            case "guard" -> {
                return cfg.recruitGuard;
            }
            case "cat" -> {
                return cfg.recruitCat;
            }
            case "bees" -> {
                return cfg.recruitBees;
            }
            case "trader" -> {
                return cfg.recruitTrader;
            }
            case "animal" -> {
                for (Beast b : beasts(level)) {
                    if (b.id().equals(type)) {
                        return b.price();
                    }
                }
                return -1;
            }
            case "golem" -> {
                for (Golem g : golems(level)) {
                    if (g.id().equals(type)) {
                        return g.price();
                    }
                }
                return -1;
            }
            default -> {
                return -1; // a wolf is a player's own: not the village's to vote for
            }
        }
    }

    /** For a vote: how much the village needs this ally (-60 when it can't take one, or can't pay). */
    static int voteNeed(ServerLevel level, BlockPos bell, String kind, String type) {
        Village vl = of(Builds.vkey(level, Crimes.main(level, bell)));
        int price = basePrice(level, kind, type);
        if (price < 0 || limit(level, bell, vl, kind, type) != null || Treasury.balance(level, bell) < price) {
            return -60;
        }
        boolean threat = threatened(level, bell);
        return switch (kind) {
            case "guard" -> threat ? 25 : 5;
            case "villager" -> 8;
            case "cat", "animal" -> 4;
            case "bees" -> 6;
            case "trader" -> 3;
            default -> type.equals("minecraft:iron_golem") ? (memoGolems(level, bell) == 0 ? 30 : 10) : 5;
        };
    }

    private static int memoGolems(ServerLevel level, BlockPos bell) {
        return level.getEntitiesOfClass(net.minecraft.world.entity.animal.IronGolem.class, area(level, bell),
                Entity::isAlive).size();
    }

    /** The village voted for an ally: ordered, paid from the treasury. Null when done, else why not. */
    static String decree(ServerLevel level, BlockPos bell, String kind, String type, String label) {
        Village vl = of(Builds.vkey(level, Crimes.main(level, bell)));
        int cost = basePrice(level, kind, type);
        String why = cost < 0 ? "there's no such ally" : limit(level, bell, vl, kind, type);
        if (why != null) {
            return why.toLowerCase(java.util.Locale.ROOT);
        }
        if (Treasury.balance(level, bell) < cost) {
            return "the treasury couldn't pay";
        }
        Treasury.take(level, bell, cost, "for " + label + ", by vote");
        Order o = new Order();
        o.id = vl.nextId++;
        o.kind = kind;
        o.type = type;
        o.price = cost;
        o.treasury = true;
        o.payer = "";
        o.label = label.replaceFirst("^an? ", "");
        o.label = Character.toUpperCase(o.label.charAt(0)) + o.label.substring(1);
        long now = level.getGameTime(), tod = level.getDayTime() % 24000L;
        o.due = switch (kind) {
            case "villager" -> now + (tod < 5800 ? 6000 - tod : 30000 - tod);
            case "guard" -> now + 400 + RNG.nextInt(800);
            case "golem" -> now + 100;
            case "trader" -> now + 400 + RNG.nextInt(800);
            default -> now + 600 + RNG.nextInt(1200);
        };
        vl.orders.add(o);
        LifeState.save();
        return null;
    }

    private static void order(ServerLevel level, BlockPos bell, ServerPlayer p, String kind, String type, int cost, String label) {
        Village vl = of(Builds.vkey(level, Crimes.main(level, bell)));
        String why = limit(level, bell, vl, kind, type);
        if (why != null) {
            Works.say(p, why + ".", ChatFormatting.RED);
            return;
        }
        boolean fromTreasury = Roles.can(level, bell, p, Roles.STEWARD) && !p.getAbilities().instabuild;
        if (fromTreasury) {
            if (Treasury.balance(level, bell) < cost) {
                Works.say(p, "The treasury has only " + Treasury.balance(level, bell) + " emeralds.", ChatFormatting.RED);
                return;
            }
            Treasury.take(level, bell, cost, "for " + label);
        } else if (!pay(p, cost)) {
            Works.say(p, "That takes " + cost + " emeralds.", ChatFormatting.RED);
            return;
        }
        Order o = new Order();
        o.id = vl.nextId++;
        o.kind = kind;
        o.type = type;
        o.price = p.getAbilities().instabuild ? 0 : cost;
        o.treasury = fromTreasury;
        o.payer = p.getUUID().toString();
        o.label = label;
        long now = level.getGameTime(), tod = level.getDayTime() % 24000L;
        o.due = switch (kind) {
            case "villager" -> now + (tod < 5800 ? 6000 - tod : 30000 - tod); // midday, today or tomorrow
            case "guard" -> now + (threatened(level, bell) ? 100 + RNG.nextInt(200) : 400 + RNG.nextInt(800));
            case "golem" -> now + 100;
            case "trader" -> now + 400 + RNG.nextInt(800);
            default -> now + 600 + RNG.nextInt(1200);
        };
        vl.orders.add(o);
        LifeState.save();
        Works.say(p, Msg.g(label) + ": " + when(level, o) + ".", ChatFormatting.GOLD);
    }

    /** An Allies page action; true to show the page again. */
    static boolean action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        String rest = action.substring("rec:".length());
        if (!Roles.can(level, bell, p, Roles.STEWARD) && !(rest.equals("tool") && Roles.can(level, bell, p, Roles.MARSHAL))) {
            return true;
        }
        Village vl = of(Builds.vkey(level, Crimes.main(level, bell)));
        LifeSettings cfg = LifeSettings.get();
        if (rest.equals("villager")) {
            askTrade(level, bell, p);
            return false;
        }
        if (rest.equals("guard")) {
            order(level, bell, p, "guard", "", price(level, bell, p, "guard", cfg.recruitGuard), "Guard");
        } else if (rest.startsWith("golem:")) {
            String id = rest.substring(6);
            for (Golem g : golems(level)) {
                if (g.id().equals(id)) {
                    order(level, bell, p, "golem", id, price(level, bell, p, "golem", g.price()), g.name());
                }
            }
        } else if (rest.startsWith("animal:")) {
            String id = rest.substring(7);
            for (Beast b : beasts(level)) {
                if (b.id().equals(id)) {
                    order(level, bell, p, "animal", id, price(level, bell, p, "animal", b.price()), b.name());
                }
            }
        } else if (rest.equals("wolf")) {
            order(level, bell, p, "wolf", "", price(level, bell, p, "wolf", cfg.recruitWolf), "Wolf");
        } else if (rest.equals("cat")) {
            order(level, bell, p, "cat", "", price(level, bell, p, "cat", cfg.recruitCat), "Cat");
        } else if (rest.equals("bees")) {
            order(level, bell, p, "bees", "", price(level, bell, p, "bees", cfg.recruitBees), "Beehive");
        } else if (rest.equals("trader")) {
            order(level, bell, p, "trader", "", price(level, bell, p, "trader", cfg.recruitTrader), "Wandering Trader");
        } else if (rest.startsWith("cancel:")) {
            int id = Integer.parseInt(rest.substring(7));
            for (Order o : new ArrayList<>(vl.orders)) {
                if (o.id == id && o.stage == 0) {
                    vl.orders.remove(o);
                    refund(level, bell, o);
                    Works.say(p, Msg.g(o.label) + " cancelled; " + Msg.g(o.price + " emeralds") + " back.", ChatFormatting.GOLD);
                }
            }
            LifeState.save();
        } else if (rest.equals("tool")) {
            ItemStack s = tool(level, Builds.vkey(level, Crimes.main(level, bell)));
            if (!p.getInventory().add(s)) {
                p.drop(s, false);
            }
            Works.say(p, "You have the " + Msg.g("Rallying Flag") + " for " + Msg.g(Standing.placeName(level, bell)) + ".",
                    ChatFormatting.GOLD);
        } else if (rest.startsWith("reset:")) {
            switch (rest.substring(6)) {
                case "arrive" -> vl.arrive = null;
                case "pen" -> vl.pen = null;
                default -> vl.yard = null;
            }
            LifeState.save();
        }
        return true;
    }

    // ---------------------------------------------------------------- arriving

    private static BlockPos target(ServerLevel level, BlockPos bell, int[] at) {
        if (at != null) {
            return new BlockPos(at[0], at[1], at[2]);
        }
        return bell.relative(Direction.Plane.HORIZONTAL.getRandomDirection(level.random), 3);
    }

    /** A spot to walk in from, out past the houses: on firm, open ground, never a roof or a tree. Null if none. */
    private static BlockPos edge(ServerLevel level, BlockPos bell, BlockPos to) {
        int r = Math.min(48, Math.max(28, radius(level, bell) / 2));
        for (int i = 0; i < 40; i++) {
            double a = RNG.nextDouble() * Math.PI * 2;
            int dist = i < 30 ? r + RNG.nextInt(8) : 14 + RNG.nextInt(8);
            BlockPos col = new BlockPos(to.getX() + (int) (Math.cos(a) * dist), 0, to.getZ() + (int) (Math.sin(a) * dist));
            if (!level.hasChunkAt(col)) {
                continue;
            }
            BlockPos feet = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, col);
            BlockState below = level.getBlockState(feet.below());
            if (below.getFluidState().isEmpty() && below.isFaceSturdy(level, feet.below(), Direction.UP)
                    && level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                    && level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()
                    && Math.abs(feet.getY() - to.getY()) < 24 && !Builds.inside(level, feet) && !Builds.inside(level, feet.below())
                    && !below.is(BlockTags.LOGS) && !below.is(BlockTags.LEAVES)) {
                return feet;
            }
        }
        return null;
    }

    private static void announce(ServerLevel level, BlockPos bell, String msg) {
        for (ServerPlayer p : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(160, 64, 160))) {
            p.sendSystemMessage(Msg.of(msg));
        }
    }

    private static <T extends Mob> T spawn(ServerLevel level, EntityType<T> type, BlockPos at) {
        T m = type.create(level);
        if (m == null) {
            return null;
        }
        m.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, RNG.nextFloat() * 360f, 0f);
        m.finalizeSpawn(level, level.getCurrentDifficultyAt(at), MobSpawnType.EVENT, null);
        m.setPersistenceRequired();
        return level.addFreshEntity(m) ? m : null;
    }

    private static void walk(Mob m, BlockPos to) {
        if (m instanceof Villager v) {
            v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(to, 0.55f, 2));
        } else if (m instanceof PathfinderMob pm) {
            pm.getNavigation().moveTo(to.getX() + 0.5, to.getY(), to.getZ() + 0.5, m instanceof Animal ? 1.0 : 0.7);
        }
    }

    /** Sets out: the recruit appears out past the houses and walks in. False to try again a little later. */
    private static boolean start(ServerLevel level, BlockPos bell, Village vl, Order o) {
        String place = Standing.placeName(level, bell);
        BlockPos to = target(level, bell, o.kind.equals("animal") ? vl.pen : vl.arrive);
        if (o.kind.equals("bees")) {
            ItemStack hive = new ItemStack(Items.BEEHIVE);
            hive.set(DataComponents.BEES, List.of(BeehiveBlockEntity.Occupant.create(0), BeehiveBlockEntity.Occupant.create(0),
                    BeehiveBlockEntity.Occupant.create(0)));
            var box = Storehouse.box(level, bell, Storehouse.SUPPLIES);
            ItemStack rest = box.addItem(hive);
            box.setChanged();
            if (!rest.isEmpty()) {
                return false; // the Supplies chest is full: try again later
            }
            announce(level, bell, "A hive of bees has come to " + Msg.g(place) + ": it's in the " + Msg.g("Supplies chest")
                    + ", ready to place.");
            o.stage = 9;
            return true;
        }
        if (o.kind.equals("golem")) {
            o.stage = 1;
            o.stageAt = level.getGameTime();
            return true;
        }
        BlockPos at = edge(level, bell, to);
        if (at == null) {
            return false;
        }
        o.from = compass(at.getX() - bell.getX(), at.getZ() - bell.getZ());
        Mob m = null, m2 = null;
        switch (o.kind) {
            case "villager" -> {
                Villager v = spawn(level, EntityType.VILLAGER, at);
                if (v != null) {
                    v.setVillagerData(v.getVillagerData().setType(VillagerType.byBiome(level.getBiome(at))));
                    if (!o.type.isEmpty()) {
                        VillagerProfession prof = BuiltInRegistries.VILLAGER_PROFESSION.get(ResourceLocation.tryParse(o.type));
                        if (prof != null) {
                            v.setVillagerData(v.getVillagerData().setProfession(prof).setLevel(1));
                            v.setVillagerXp(1); // with experience, the trade is theirs for good
                        }
                    }
                    String name = Gender.randomName(RNG.nextBoolean() ? "f" : "m", RNG);
                    if (name != null) {
                        v.setCustomName(Component.literal(name));
                    }
                    announce(level, bell, Msg.g(v.getName().getString()) + ", a migrant from another village, is walking into "
                            + Msg.g(place) + " from the " + o.from + ".");
                }
                m = v;
            }
            case "guard" -> {
                if (GuardCompat.type() != null && GuardCompat.type().create(level) instanceof Mob g) {
                    g.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, RNG.nextFloat() * 360f, 0f);
                    g.finalizeSpawn(level, level.getCurrentDifficultyAt(at), MobSpawnType.EVENT, null);
                    String name = Gender.randomName(RNG.nextBoolean() ? "f" : "m", RNG);
                    if (name != null) {
                        g.setCustomName(Component.literal(name));
                    }
                    g.setPersistenceRequired();
                    if (level.addFreshEntity(g)) {
                        GuardCompat.stay(g, bell);
                        m = g;
                        announce(level, bell, "A guard, " + Msg.g(g.getName().getString()) + ", is coming to " + Msg.g(place)
                                + " from the " + o.from + ".");
                    }
                }
            }
            case "animal" -> {
                var t = EntityType.byString(o.type).orElse(null);
                if (t != null && t.create(level) instanceof Mob a) {
                    a.discard();
                    for (int i = 0; i < 1; i++) {
                        if (t.create(level) instanceof Mob b) {
                            b.moveTo(at.getX() + 0.5 + i, at.getY(), at.getZ() + 0.5, RNG.nextFloat() * 360f, 0f);
                            b.finalizeSpawn(level, level.getCurrentDifficultyAt(at), MobSpawnType.EVENT, null);
                            if (b instanceof Animal an) {
                                an.setAge(0);
                            }
                            b.setPersistenceRequired();
                            Livestock.mark(level, bell, b); // the village's own: the Animal Abuse law covers it
                            if (level.addFreshEntity(b)) {
                                if (i == 0) {
                                    m = b;
                                } else {
                                    m2 = b;
                                }
                            }
                        }
                    }
                    if (m != null) {
                        String n = o.label.toLowerCase(Locale.ROOT);
                        announce(level, bell, ("aeiou".indexOf(n.charAt(0)) >= 0 ? "An " : "A ") + Msg.g(n)
                                + " is being brought to " + Msg.g(place) + " from the " + o.from + ".");
                    }
                }
            }
            case "wolf" -> {
                // tame to whoever paid: it waits until they're about, then comes to find them
                ServerPlayer owner = null;
                try {
                    owner = level.getServer().getPlayerList().getPlayer(UUID.fromString(o.payer));
                } catch (IllegalArgumentException ignored) {
                }
                if (owner == null || owner.level() != level) {
                    return false;
                }
                net.minecraft.world.entity.animal.Wolf w = EntityType.WOLF.create(level);
                if (w != null) {
                    w.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, RNG.nextFloat() * 360f, 0f);
                    w.finalizeSpawn(level, level.getCurrentDifficultyAt(at), MobSpawnType.EVENT, null);
                    w.tame(owner);
                    w.setPersistenceRequired();
                    if (level.addFreshEntity(w)) {
                        owner.sendSystemMessage(Msg.of("A tame " + Msg.g("wolf") + " has come to " + Msg.g(place)
                                + " from the " + o.from + ", looking for you."));
                        o.stage = 9;
                        return true;
                    }
                }
                return false;
            }
            case "cat" -> {
                m = spawn(level, EntityType.CAT, at);
                if (m != null) {
                    announce(level, bell, "A stray " + Msg.g("cat") + " is wandering into " + Msg.g(place) + " from the " + o.from + ".");
                }
            }
            case "trader" -> {
                WanderingTrader w = spawn(level, EntityType.WANDERING_TRADER, at);
                if (w != null) {
                    w.setDespawnDelay(48000);
                    w.setWanderTarget(bell);
                    m = w;
                    announce(level, bell, "A " + Msg.g("wandering trader") + " is on the road to " + Msg.g(place) + " from the "
                            + o.from + ".");
                }
            }
            default -> {
            }
        }
        if (m == null) {
            return false;
        }
        o.entity = m.getUUID().toString();
        o.entity2 = m2 == null ? "" : m2.getUUID().toString();
        o.stage = 1;
        o.stageAt = level.getGameTime();
        walk(m, to);
        if (m2 != null) {
            walk(m2, to);
        }
        return true;
    }

    /** On the road: keeps them walking until they're there (or two minutes have gone by: then they're set down there). */
    private static boolean walking(ServerLevel level, BlockPos bell, Village vl, Order o) {
        BlockPos to = target(level, bell, o.kind.equals("animal") ? vl.pen : vl.arrive);
        boolean late = level.getGameTime() - o.stageAt > 2400;
        boolean all = true;
        for (String id : new String[] {o.entity, o.entity2}) {
            if (id.isEmpty()) {
                continue;
            }
            Entity e = level.getEntity(UUID.fromString(id));
            if (!(e instanceof Mob m) || !m.isAlive()) {
                continue; // gone (or wandered off out of reach): nothing more to do for them
            }
            double d = m.distanceToSqr(to.getCenter());
            if (d <= 16) {
                continue;
            }
            if (late) {
                m.teleportTo(to.getX() + 0.5, to.getY(), to.getZ() + 0.5);
                continue;
            }
            walk(m, to);
            all = false;
        }
        return all;
    }

    // ---------------------------------------------------------------- golems

    private static BlockPos yardSpot(ServerLevel level, BlockPos bell, Village vl) {
        BlockPos base = vl.yard != null ? new BlockPos(vl.yard[0], vl.yard[1], vl.yard[2]) : bell.offset(4, 0, 4);
        for (int i = 0; i < 40; i++) {
            BlockPos col = i == 0 ? base : base.offset(RNG.nextInt(13) - 6, 0, RNG.nextInt(13) - 6);
            BlockPos feet = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, col);
            if (Math.abs(feet.getY() - base.getY()) > 4 || !level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(),
                    Direction.UP)) {
                continue;
            }
            boolean open = true;
            for (BlockPos q : BlockPos.betweenClosed(feet.offset(-1, 0, -1), feet.offset(1, 3, 1))) {
                if (!level.getBlockState(q).getCollisionShape(level, q).isEmpty() || !level.getFluidState(q).isEmpty()) {
                    open = false;
                    break;
                }
            }
            if (open) {
                return feet;
            }
        }
        return null;
    }

    /** Where the golem's builder stands: solid ground with room, beside the golem's spot (the spot itself if none). */
    private static BlockPos standBy(ServerLevel level, BlockPos at) {
        for (int[] d : new int[][] {{0, 2}, {2, 0}, {0, -2}, {-2, 0}, {2, 2}, {-2, 2}, {2, -2}, {-2, -2}}) {
            for (int dy : new int[] {0, 1, -1, 2, -2}) {
                BlockPos feet = at.offset(d[0], dy, d[1]);
                if (level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), Direction.UP)
                        && level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                        && level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()
                        && level.getFluidState(feet).isEmpty()) {
                    return feet;
                }
            }
        }
        return at;
    }

    /** The blocks of a vanilla golem, bottom up; the carved pumpkin last (it wakes the golem). */
    private static List<BlockPos> pattern(String id, BlockPos at) {
        if (id.equals("minecraft:snow_golem")) {
            return List.of(at, at.above(), at.above(2));
        }
        return List.of(at, at.above(), at.above().east(), at.above().west(), at.above(2));
    }

    private static BlockState patternBlock(String id, int i, int n) {
        if (i == n - 1) {
            return Blocks.CARVED_PUMPKIN.defaultBlockState();
        }
        return id.equals("minecraft:snow_golem") ? Blocks.SNOW_BLOCK.defaultBlockState() : Blocks.IRON_BLOCK.defaultBlockState();
    }

    /**
     * A golem's making: a villager (a mason if there is one) walks to the yard; a vanilla golem goes up a block a
     * second, the pumpkin last; a modded one the village can't put together is just there after a minute.
     */
    /** Seconds of work a golem the village can't build block by block takes: its health over four, three at least. */
    private static int workFor(ServerLevel level, String id) {
        for (Golem g : golems(level)) {
            if (g.id().equals(id)) {
                return Math.max(3, (int) Math.ceil(g.health() / 4f));
            }
        }
        return 10;
    }

    private static boolean golem(ServerLevel level, BlockPos bell, Village vl, Order o) {
        long now = level.getGameTime();
        Villager v = o.entity.isEmpty() ? null : level.getEntity(UUID.fromString(o.entity)) instanceof Villager x && x.isAlive()
                ? x : null;
        if (v != null && v.isSleeping()) {
            return false; // the builder's abed: the work waits for morning
        }
        if (v == null) {
            Villager best = null;
            for (Villager x : level.getEntitiesOfClass(Villager.class, area(level, bell),
                    x -> x.isAlive() && !x.isBaby() && !x.isSleeping() && !Social.busy(x))) {
                boolean mason = x.getVillagerData().getProfession() == VillagerProfession.MASON;
                if (best == null || mason && best.getVillagerData().getProfession() != VillagerProfession.MASON) {
                    best = x;
                }
            }
            if (best == null) {
                return false; // nobody free: later
            }
            v = best;
            o.entity = v.getUUID().toString();
            o.stageAt = now;
        }
        if (o.entity2.isEmpty()) {
            BlockPos s = yardSpot(level, bell, vl);
            if (s == null) {
                return false;
            }
            o.entity2 = s.getX() + "," + s.getY() + "," + s.getZ();
        }
        String[] c = o.entity2.split(",");
        BlockPos at = new BlockPos(Integer.parseInt(c[0]), Integer.parseInt(c[1]), Integer.parseInt(c[2]));
        BlockPos stand = standBy(level, at);
        Builds.keepFor(level, v, stand, at.above(), 200);
        double hx = v.getX() - (at.getX() + 0.5), hz = v.getZ() - (at.getZ() + 0.5);
        boolean there = hx * hx + hz * hz <= 16 && Math.abs(v.getY() - at.getY()) <= 4; // within reach of the work
        if (!there) {
            if (now - o.stageAt > 1200 && now - o.movedAt > 600) {
                // can't get there: they find a way (once in a while, never over and over)
                o.movedAt = now;
                v.teleportTo(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5);
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} couldn't reach the golem yard; moved to {}", v.getName().getString(),
                        stand.toShortString());
            }
            return false;
        }
        v.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        if (!vanillaBuilt(o.type)) {
            // the village has no way to put this one together: it's made in a minute, and there it is
            // a second's work for each second the builder is there (kept if they're called away)
            o.placed++;
            level.sendParticles(ParticleTypes.WAX_ON, at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5, 4, 0.4, 0.6, 0.4, 0.2);
            level.playSound(null, at, SoundEvents.STONE_HIT, SoundSource.BLOCKS, 0.5f, 0.8f + RNG.nextFloat() * 0.4f);
            if (o.placed < workFor(level, o.type)) {
                return false;
            }
            var t = EntityType.byString(o.type).orElse(null);
            if (t != null && t.create(level) instanceof Mob g) {
                g.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, RNG.nextFloat() * 360f, 0f);
                g.finalizeSpawn(level, level.getCurrentDifficultyAt(at), MobSpawnType.MOB_SUMMONED, null);
                g.setPersistenceRequired();
                level.addFreshEntity(g);
                level.sendParticles(ParticleTypes.HAPPY_VILLAGER, at.getX() + 0.5, at.getY() + 1, at.getZ() + 0.5, 20, 0.5, 0.8,
                        0.5, 0);
                level.playSound(null, at, SoundEvents.IRON_GOLEM_REPAIR, SoundSource.NEUTRAL, 1f, 1f);
                announce(level, bell, Msg.g(v.getName().getString()) + " has made a " + Msg.g(o.label) + " for "
                        + Standing.placeName(level, bell) + ".");
            }
            return true;
        }
        List<BlockPos> pat = pattern(o.type, at);
        if (o.placed < pat.size()) {
            BlockPos q = pat.get(o.placed);
            BlockState s = patternBlock(o.type, o.placed, pat.size());
            level.setBlock(q, s, 3);
            level.playSound(null, q, s.getSoundType().getPlaceSound(), SoundSource.BLOCKS, 1f, 0.9f);
            o.placed++;
            return false;
        }
        // the pumpkin's on: a vanilla golem has woken (its blocks gone); if not, the village wakes it
        if (level.getBlockState(pat.get(pat.size() - 1)).is(Blocks.CARVED_PUMPKIN)) {
            for (BlockPos q : pat) {
                level.setBlock(q, Blocks.AIR.defaultBlockState(), 3);
            }
            var t = EntityType.byString(o.type).orElse(null);
            if (t != null && t.create(level) instanceof Mob g) {
                g.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0f, 0f);
                if (g instanceof net.minecraft.world.entity.animal.IronGolem ig) {
                    ig.setPlayerCreated(true);
                }
                level.addFreshEntity(g);
            }
        }
        announce(level, bell, Msg.g(v.getName().getString()) + " has built a " + Msg.g(o.label) + " for "
                + Standing.placeName(level, bell) + ".");
        return true;
    }

    /** The village bell rings for a newcomer: it swings, and everyone nearby hears it. */
    private static void ring(ServerLevel level, BlockPos bell) {
        if (level.getBlockState(bell).getBlock() instanceof net.minecraft.world.level.block.BellBlock) {
            level.blockEvent(bell, level.getBlockState(bell).getBlock(), 1, Direction.NORTH.get3DDataValue());
        }
        level.playSound(null, bell, SoundEvents.BELL_BLOCK, SoundSource.BLOCKS, 2f, 1f);
    }

    // ---------------------------------------------------------------- the tick

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 20 != 11 || all().isEmpty()) {
            return;
        }
        boolean changed = false;
        for (var en : all().entrySet()) {
            Village vl = en.getValue();
            if (vl.orders.isEmpty()) {
                continue;
            }
            for (ServerLevel level : srv.getAllLevels()) {
                BlockPos bell = Works.bellOf(level, en.getKey());
                if (bell == null || !level.hasChunkAt(bell)) {
                    continue;
                }
                long now = level.getGameTime();
                boolean yardBusy = false;
                for (Order o : new ArrayList<>(vl.orders)) {
                    boolean done = false, failed = false;
                    if (o.kind.equals("golem")) {
                        if (yardBusy) {
                            o.due = Math.max(o.due, now + 100); // the yard makes one golem at a time, in order
                            continue;
                        }
                        yardBusy = true;
                    }
                    try {
                        if (o.stage == 0) {
                            if (now >= o.due) {
                                if (start(level, bell, vl, o)) {
                                    done = o.stage == 9;
                                    changed = true;
                                } else {
                                    o.due = now + 200;
                                }
                            }
                        } else if (o.kind.equals("golem")) {
                            done = golem(level, bell, vl, o);
                            changed = true;
                        } else {
                            done = walking(level, bell, vl, o);
                        }
                    } catch (RuntimeException ex) {
                        VillagesRebuilt.LOG.warn("[villages_rebuilt] A recruit couldn't arrive: {}", ex.toString());
                        done = true;
                        failed = true;
                    }
                    if (done && !failed) {
                        ring(level, bell);
                    }
                    if (done) {
                        vl.orders.remove(o);
                        changed = true;
                    }
                }
            }
        }
        if (changed) {
            LifeState.save();
        }
    }
}
