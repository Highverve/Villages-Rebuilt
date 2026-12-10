package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterials;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.AABB;

/**
 * The village at work: once a day, in working hours, everyone with a trade works their craft with what the village has.
 * Fishermen, farmers and shepherds bring in fish, produce and wool; smiths smelt the ores in the stores; butchers cook
 * the raw meat; the armorer makes armor and the weaponsmith swords for the Armory (iron; diamond at Master, when there
 * are diamonds), always the piece the Armory has fewest of; the leatherworker makes leather armor; the fletcher
 * arrows; the mason stone bricks; the cleric a potion or two. More at higher levels. Food, wool and bricks go to the
 * supplies (a stack of each at most), weapons and armor to the Armory, ingots back where the ore was. Nothing is
 * made from what isn't there, and nothing past what the stores can hold.
 */
final class Workshops {
    private Workshops() {
    }

    /** On a villager: "day|what they made". */
    static final String MADE = "villages_rebuilt:made";
    /** On a farmer: what they grow (item ids, comma separated). */
    static final String CROPS = "villages_rebuilt:crops";

    private static final Item[] PRODUCE = {Items.WHEAT, Items.CARROT, Items.POTATO, Items.BEETROOT, Items.MELON,
            Items.PUMPKIN, Items.SWEET_BERRIES};
    private static final EquipmentSlot[] SLOTS = {EquipmentSlot.CHEST, EquipmentSlot.HEAD, EquipmentSlot.LEGS, EquipmentSlot.FEET};
    /** Armor (other than leather) the armorer keeps the Armory stocked with, per slot; leather per slot; swords. */
    private static final int ARMOR_CAP = 6, LEATHER_CAP = 4, SWORD_CAP = 8, ARROW_CAP = 64, POTION_CAP = 3;

    static void tick(MinecraftServer srv) {
        if (!LifeSettings.get().workshops || srv.getTickCount() % 200 != 87) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            long tod = level.getDayTime() % 24000L;
            if (tod < 2000 || tod >= 9000) {
                continue; // working hours
            }
            BlockPos main = Crimes.bell(level, p.blockPosition(), 96);
            if (main == null || !seen.add(level.dimension().location() + " " + main.toShortString())) {
                continue;
            }
            if (LifeState.data.hoard == null) {
                LifeState.data.hoard = new java.util.HashMap<>();
            }
            String k = Builds.vkey(level, main) + "#worked";
            long today = level.getDayTime() / 24000L;
            Long last = LifeState.data.hoard.get(k);
            if (last != null && last >= today) {
                continue;
            }
            LifeState.data.hoard.put(k, today);
            try {
                work(level, main, today);
            } catch (RuntimeException ex) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] The day's work at {} failed: {}", main.toShortString(), ex.toString());
            }
            LifeState.save();
        }
    }

    /** What this villager made today, or null. */
    static String madeToday(Villager v) {
        String s = v.getPersistentData().getString(MADE);
        int bar = s.indexOf('|');
        if (bar < 0) {
            return null;
        }
        long day = v.level().getDayTime() / 24000L;
        return s.substring(0, bar).equals(String.valueOf(day)) ? s.substring(bar + 1) : null;
    }

    // ---------------------------------------------------------------- the day's work

    /** One villager's day: what they made, by name and count, in order. */
    private static final class Day {
        final Villager v;
        final Map<String, Integer> made = new LinkedHashMap<>();

        Day(Villager v) {
            this.v = v;
        }

        void add(String verb, ItemStack s, int n) {
            if (n > 0) {
                made.merge(verb + " " + s.getHoverName().getString(), n, Integer::sum);
            }
        }
    }

    private static int order(VillagerProfession pr) {
        List<VillagerProfession> l = List.of(VillagerProfession.FISHERMAN, VillagerProfession.FARMER, VillagerProfession.SHEPHERD,
                VillagerProfession.TOOLSMITH, VillagerProfession.ARMORER, VillagerProfession.WEAPONSMITH, VillagerProfession.BUTCHER,
                VillagerProfession.LEATHERWORKER, VillagerProfession.FLETCHER, VillagerProfession.MASON, VillagerProfession.CLERIC);
        int i = l.indexOf(pr);
        return i < 0 ? 99 : i;
    }

    /** Base output, more with each level: Novice x1 up to Master x2. */
    private static int scaled(Villager v, int base) {
        int lvl = Math.max(1, Math.min(5, v.getVillagerData().getLevel()));
        return base * (3 + lvl) / 4;
    }

    private static void work(ServerLevel level, BlockPos main, long today) {
        List<Villager> folk = new ArrayList<>(level.getEntitiesOfClass(Villager.class, new AABB(main).inflate(96, 32, 96),
                Membership.mine(level, main, v -> v.isAlive() && !v.isBaby())));
        folk.removeIf(v -> order(v.getVillagerData().getProfession()) == 99);
        if (folk.isEmpty()) {
            return;
        }
        folk.sort(Comparator.comparingInt(v -> order(v.getVillagerData().getProfession())));
        Hoard.stock(level, main, Storehouse.EXPEDITIONS);
        Hoard.stock(level, main, Storehouse.SUPPLIES);
        Storehouse.Box exp = Storehouse.box(level, main, Storehouse.EXPEDITIONS);
        Storehouse.Box sup = Storehouse.box(level, main, Storehouse.SUPPLIES);
        Storehouse.Box arm = Armory.box(level, main);
        List<Day> days = new ArrayList<>();
        // gathering, smelting and cooking first; then making things from what's been smelted
        for (Villager v : folk) {
            Day d = new Day(v);
            days.add(d);
            VillagerProfession pr = v.getVillagerData().getProfession();
            if (pr == VillagerProfession.FISHERMAN) {
                fish(level, d, sup);
            } else if (pr == VillagerProfession.FARMER) {
                farm(level, d, sup);
            } else if (pr == VillagerProfession.SHEPHERD) {
                int n = room(sup, new ItemStack(Items.WHITE_WOOL), 64, scaled(v, 4));
                d.add("Sheared", new ItemStack(Items.WHITE_WOOL), n - leftover(sup, new ItemStack(Items.WHITE_WOOL, n)));
            } else if (pr == VillagerProfession.TOOLSMITH || pr == VillagerProfession.ARMORER || pr == VillagerProfession.WEAPONSMITH) {
                cook(level, d, RecipeType.BLASTING, "Smelted", scaled(v, 4), List.of(exp, sup), null);
            } else if (pr == VillagerProfession.BUTCHER) {
                cook(level, d, RecipeType.SMOKING, "Cooked", scaled(v, 4), List.of(sup, exp), sup);
            }
        }
        for (Day d : days) {
            VillagerProfession pr = d.v.getVillagerData().getProfession();
            if (pr == VillagerProfession.ARMORER) {
                armor(d, List.of(exp, sup), arm, false);
            } else if (pr == VillagerProfession.WEAPONSMITH) {
                swords(d, List.of(exp, sup), arm);
            } else if (pr == VillagerProfession.LEATHERWORKER) {
                armor(d, List.of(exp, sup), arm, true);
            } else if (pr == VillagerProfession.FLETCHER) {
                arrows(d, List.of(exp, sup), arm);
            } else if (pr == VillagerProfession.MASON) {
                bricks(d, List.of(exp), sup); // never the supplies' own stone: paths and walls need it
            } else if (pr == VillagerProfession.CLERIC) {
                brew(level, d, sup);
            }
        }
        exp.setChanged();
        sup.setChanged();
        arm.setChanged();
        List<String> log = new ArrayList<>();
        for (Day d : days) {
            if (d.made.isEmpty()) {
                continue;
            }
            List<String> parts = new ArrayList<>();
            d.made.forEach((what, n) -> parts.add(what + " ×" + n));
            String text = String.join(", ", parts);
            d.v.getPersistentData().putString(MADE, today + "|" + text);
            log.add(d.v.getName().getString() + ": " + text);
            SoundEvent s = d.v.getVillagerData().getProfession().workSound();
            if (s != null) {
                level.playSound(null, d.v.getX(), d.v.getY(), d.v.getZ(), s, SoundSource.NEUTRAL, 0.8f, 1f);
            }
            level.sendParticles(ParticleTypes.HAPPY_VILLAGER, d.v.getX(), d.v.getEyeY() + 0.3, d.v.getZ(), 4, 0.3, 0.3, 0.3, 0);
        }
        if (!log.isEmpty()) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] The day's work at {}: {}", Standing.placeName(level, main), String.join("; ", log));
        }
    }

    // ---------------------------------------------------------------- the stores

    private static boolean plain(ItemStack s) {
        return !s.isEmpty() && s.getComponentsPatch().isEmpty();
    }

    private static int count(Storehouse.Box b, Predicate<ItemStack> what) {
        int n = 0;
        for (int i = 0; i < b.getContainerSize(); i++) {
            if (what.test(b.getItem(i))) {
                n += b.getItem(i).getCount();
            }
        }
        return n;
    }

    private static int count(List<Storehouse.Box> boxes, Item item) {
        int n = 0;
        for (Storehouse.Box b : boxes) {
            n += count(b, s -> plain(s) && s.is(item));
        }
        return n;
    }

    /** Takes n of a plain item across the boxes (callers check there's enough). */
    private static void take(List<Storehouse.Box> boxes, Item item, int n) {
        for (Storehouse.Box b : boxes) {
            for (int i = b.getContainerSize() - 1; i >= 0 && n > 0; i--) {
                ItemStack s = b.getItem(i);
                if (plain(s) && s.is(item)) {
                    int k = Math.min(n, s.getCount());
                    s.shrink(k);
                    n -= k;
                }
            }
        }
    }

    /** How many of {@code want} fit under the cap (the same item already there counts against it). */
    private static int room(Storehouse.Box b, ItemStack like, int cap, int want) {
        int have = count(b, s -> ItemStack.isSameItemSameComponents(s, like));
        return Math.max(0, Math.min(want, cap - have));
    }

    /** Puts the stack in; returns how many didn't fit. */
    private static int leftover(Storehouse.Box b, ItemStack s) {
        if (s.isEmpty()) {
            return 0;
        }
        return b.addItem(s).getCount();
    }

    // ---------------------------------------------------------------- the trades

    /** On a fisherman: the fish they catch (item ids); on a cleric: the potions they brew. */
    static final String FISH = "villages_rebuilt:fish", POTIONS = "villages_rebuilt:potions";
    /** Set once a villager's Master pick (a fish, a crop, a potion) has been added. */
    private static final String MASTER = "villages_rebuilt:master_pick";

    private static List<String> list(Villager v, String tag) {
        List<String> out = new ArrayList<>();
        for (String id : v.getPersistentData().getString(tag).split(",")) {
            if (!id.isEmpty()) {
                out.add(id);
            }
        }
        return out;
    }

    private static void keep(Villager v, String tag, List<String> ids) {
        v.getPersistentData().putString(tag, String.join(",", ids));
    }

    /** One more pick, once, when they reach Master. */
    private static boolean masterPick(Villager v, String tag) {
        String k = MASTER + "|" + tag;
        if (v.getVillagerData().getLevel() < 5 || v.getPersistentData().getBoolean(k)) {
            return false;
        }
        v.getPersistentData().putBoolean(k, true);
        return true;
    }

    private static Item item(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl == null ? null : BuiltInRegistries.ITEM.getOptional(rl).orElse(null);
    }

    private static String id(Item i) {
        return BuiltInRegistries.ITEM.getKey(i).toString();
    }

    /** What can be fished up here, by how often it comes up: the fishing loot tables (with mods' fish), rolled. */
    private static Map<Item, Integer> fishHere(ServerLevel level, Villager v) {
        Map<Item, Integer> seen = new LinkedHashMap<>();
        try {
            LootParams params = new LootParams.Builder(level).withParameter(LootContextParams.ORIGIN, v.position())
                    .withParameter(LootContextParams.TOOL, new ItemStack(Items.FISHING_ROD))
                    .create(LootContextParamSets.FISHING);
            for (var key : List.of(BuiltInLootTables.FISHING_FISH, BuiltInLootTables.FISHING)) {
                LootTable t = level.getServer().reloadableRegistries().getLootTable(key);
                boolean fishTable = key == BuiltInLootTables.FISHING_FISH;
                for (int i = 0; i < 40; i++) {
                    for (ItemStack s : t.getRandomItems(params)) {
                        FoodProperties f = s.get(DataComponents.FOOD);
                        if ((fishTable || s.is(ItemTags.FISHES)) && f != null && f.effects().isEmpty()) {
                            seen.merge(s.getItem(), 1, Integer::sum); // nothing that poisons (no pufferfish)
                        }
                    }
                }
            }
        } catch (RuntimeException ex) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Couldn't roll the fishing tables: {}", ex.toString());
        }
        return seen;
    }

    /** Picks one of the fish, by how often it's caught, that isn't already in the list. */
    private static Item pickFish(Map<Item, Integer> here, List<String> have, RandomSource r) {
        int total = 0;
        for (var en : here.entrySet()) {
            if (!have.contains(id(en.getKey()))) {
                total += en.getValue();
            }
        }
        if (total <= 0) {
            return null;
        }
        int roll = r.nextInt(total);
        for (var en : here.entrySet()) {
            if (have.contains(id(en.getKey()))) {
                continue;
            }
            roll -= en.getValue();
            if (roll < 0) {
                return en.getKey();
            }
        }
        return null;
    }

    /** The fisherman's fish: two or three of what's caught here, picked when they first fish; one more at Master. */
    static List<Item> catches(ServerLevel level, Villager v) {
        List<String> ids = list(v, FISH);
        boolean first = ids.isEmpty();
        boolean more = !first && masterPick(v, FISH);
        if (first || more) {
            Map<Item, Integer> here = fishHere(level, v);
            int want = first ? 2 + v.getRandom().nextInt(2) + (v.getVillagerData().getLevel() >= 5 ? 1 : 0) : 1;
            if (first && v.getVillagerData().getLevel() >= 5) {
                masterPick(v, FISH);
            }
            for (int i = 0; i < want; i++) {
                Item f = pickFish(here, ids, v.getRandom());
                if (f != null) {
                    ids.add(id(f));
                }
            }
            if (ids.isEmpty()) {
                ids.add(id(Items.COD));
                ids.add(id(Items.SALMON));
            }
            keep(v, FISH, ids);
        }
        List<Item> out = new ArrayList<>();
        for (String s : ids) {
            Item i = item(s);
            if (i != null) {
                out.add(i);
            }
        }
        return out.isEmpty() ? List.of(Items.COD) : out;
    }

    private static void fish(ServerLevel level, Day d, Storehouse.Box sup) {
        List<Item> kinds = catches(level, d.v);
        RandomSource r = level.getRandom();
        Map<Item, Integer> caught = new LinkedHashMap<>();
        for (int i = scaled(d.v, 4); i > 0; i--) {
            caught.merge(kinds.get(r.nextInt(kinds.size())), 1, Integer::sum);
        }
        for (var en : caught.entrySet()) {
            ItemStack like = new ItemStack(en.getKey());
            int k = room(sup, like, like.getMaxStackSize(), en.getValue());
            d.add("Caught", like, k - leftover(sup, new ItemStack(en.getKey(), k)));
        }
    }

    /** The farmer's crops: one picked when they first work, a second once they're a Master. */
    static List<Item> crops(Villager v) {
        List<Item> out = new ArrayList<>();
        for (String id : v.getPersistentData().getString(CROPS).split(",")) {
            ResourceLocation rl = ResourceLocation.tryParse(id);
            if (!id.isEmpty() && rl != null) {
                BuiltInRegistries.ITEM.getOptional(rl).ifPresent(out::add);
            }
        }
        int want = v.getVillagerData().getLevel() >= 5 ? 2 : 1;
        boolean changed = false;
        while (out.size() < want) {
            Item pick = PRODUCE[v.getRandom().nextInt(PRODUCE.length)];
            if (!out.contains(pick)) {
                out.add(pick);
                changed = true;
            }
        }
        if (changed) {
            List<String> ids = new ArrayList<>();
            for (Item i : out) {
                ids.add(BuiltInRegistries.ITEM.getKey(i).toString());
            }
            v.getPersistentData().putString(CROPS, String.join(",", ids));
        }
        return out;
    }

    private static void farm(ServerLevel level, Day d, Storehouse.Box sup) {
        List<Item> crops = crops(d.v);
        int each = Math.max(1, scaled(d.v, 4) / crops.size() + (crops.size() > 1 ? 1 : 0));
        for (Item crop : crops) {
            ItemStack like = new ItemStack(crop);
            int k = room(sup, like, like.getMaxStackSize(), each);
            d.add("Harvested", like, k - leftover(sup, new ItemStack(crop, k)));
            if (crop == Items.WHEAT && k < each) {
                // the wheat's stacked full: bale the surplus
                ItemStack bale = new ItemStack(Items.HAY_BLOCK);
                int b = Math.min(count(List.of(sup), Items.WHEAT) / 9, room(sup, bale, 64, 1 + (each - k) / 9));
                if (b > 0) {
                    take(List.of(sup), Items.WHEAT, b * 9);
                    d.add("Baled", bale, b - leftover(sup, new ItemStack(Items.HAY_BLOCK, b)));
                }
            }
        }
    }

    /**
     * Smelting (blast furnace) or cooking (smoker): n of whatever in the boxes has a recipe of that kind. The result goes
     * back where it came from, or into {@code to}, capped at a stack of each.
     */
    private static void cook(ServerLevel level, Day d, RecipeType<? extends AbstractCookingRecipe> type, String verb, int n,
            List<Storehouse.Box> from, Storehouse.Box to) {
        Map<Item, ItemStack> recipe = new java.util.HashMap<>();
        for (Storehouse.Box b : from) {
            for (int i = 0; i < b.getContainerSize() && n > 0; i++) {
                ItemStack s = b.getItem(i);
                if (!plain(s) || s.isDamageableItem()) {
                    continue; // never melt down tools or armor
                }
                ItemStack out = recipe.computeIfAbsent(s.getItem(), it -> result(level, type, new ItemStack(it)));
                if (out.isEmpty()) {
                    continue;
                }
                Storehouse.Box dest = to != null ? to : b;
                int k = Math.min(n, s.getCount());
                if (to != null) {
                    k = room(dest, out, out.getMaxStackSize(), k * out.getCount()) / Math.max(1, out.getCount());
                }
                if (k <= 0) {
                    continue;
                }
                ItemStack made = out.copyWithCount(out.getCount() * k);
                s.shrink(k);
                int lost = leftover(dest, made);
                if (lost > 0 && dest == b) {
                    s.grow(lost / Math.max(1, out.getCount())); // no room: the ore stays ore
                }
                d.add(verb, out, made.getCount() - lost);
                n -= k;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static ItemStack result(ServerLevel level, RecipeType<? extends AbstractCookingRecipe> type, ItemStack in) {
        SingleRecipeInput input = new SingleRecipeInput(in);
        ItemStack out = level.getRecipeManager().getRecipeFor((RecipeType<AbstractCookingRecipe>) type, input, level)
                .map(h -> h.value().assemble(input, level.registryAccess())).orElse(ItemStack.EMPTY);
        if (out.isEmpty() && type == RecipeType.SMOKING && in.has(DataComponents.FOOD)) {
            // a mod's meat or fish with only a furnace recipe: food to food still counts
            ItemStack f = level.getRecipeManager().getRecipeFor(RecipeType.SMELTING, input, level)
                    .map(h -> h.value().assemble(input, level.registryAccess())).orElse(ItemStack.EMPTY);
            out = f.has(DataComponents.FOOD) ? f : ItemStack.EMPTY;
        }
        return out;
    }

    private static int cost(EquipmentSlot slot) {
        return switch (slot) {
            case HEAD -> 5;
            case CHEST -> 8;
            case LEGS -> 7;
            default -> 4;
        };
    }

    private static Item piece(String material, EquipmentSlot slot) {
        return switch (material) {
            case "diamond" -> switch (slot) {
                case HEAD -> Items.DIAMOND_HELMET;
                case CHEST -> Items.DIAMOND_CHESTPLATE;
                case LEGS -> Items.DIAMOND_LEGGINGS;
                default -> Items.DIAMOND_BOOTS;
            };
            case "leather" -> switch (slot) {
                case HEAD -> Items.LEATHER_HELMET;
                case CHEST -> Items.LEATHER_CHESTPLATE;
                case LEGS -> Items.LEATHER_LEGGINGS;
                default -> Items.LEATHER_BOOTS;
            };
            default -> switch (slot) {
                case HEAD -> Items.IRON_HELMET;
                case CHEST -> Items.IRON_CHESTPLATE;
                case LEGS -> Items.IRON_LEGGINGS;
                default -> Items.IRON_BOOTS;
            };
        };
    }

    private static boolean leather(ItemStack s) {
        return s.getItem() instanceof ArmorItem a && a.getMaterial().is(ArmorMaterials.LEATHER);
    }

    /** Armor in the order the Armory needs it most: the slot with fewest pieces first (chest, helmet, legs, boots on a tie). */
    private static void armor(Day d, List<Storehouse.Box> stores, Storehouse.Box arm, boolean ofLeather) {
        int n = scaled(d.v, 2);
        boolean master = d.v.getVillagerData().getLevel() >= 5;
        for (int made = 0; made < n; made++) {
            EquipmentSlot slot = null;
            int fewest = Integer.MAX_VALUE;
            for (EquipmentSlot sl : SLOTS) {
                int c = count(arm, s -> s.getItem() instanceof ArmorItem a && a.getEquipmentSlot() == sl && leather(s) == ofLeather);
                if (c < fewest) {
                    fewest = c;
                    slot = sl;
                }
            }
            if (slot == null || fewest >= (ofLeather ? LEATHER_CAP : ARMOR_CAP)) {
                return; // the Armory's stocked
            }
            int need = cost(slot);
            String material;
            Item mat;
            if (ofLeather) {
                material = "leather";
                mat = Items.LEATHER;
            } else if (master && count(stores, Items.DIAMOND) >= need) {
                material = "diamond";
                mat = Items.DIAMOND;
            } else {
                material = "iron";
                mat = Items.IRON_INGOT;
            }
            if (count(stores, mat) < need || !arm.canAddItem(new ItemStack(piece(material, slot)))) {
                return; // waits for what it needs: never another piece out of turn
            }
            take(stores, mat, need);
            ItemStack out = new ItemStack(piece(material, slot));
            arm.addItem(out.copy());
            d.add("Made", out, 1);
        }
    }

    private static void swords(Day d, List<Storehouse.Box> stores, Storehouse.Box arm) {
        int n = scaled(d.v, 2);
        boolean master = d.v.getVillagerData().getLevel() >= 5;
        for (int made = 0; made < n; made++) {
            if (count(arm, GuardWeapons::melee) >= SWORD_CAP) {
                return;
            }
            Item mat = master && count(stores, Items.DIAMOND) >= 2 ? Items.DIAMOND : Items.IRON_INGOT;
            ItemStack out = new ItemStack(mat == Items.DIAMOND ? Items.DIAMOND_SWORD : Items.IRON_SWORD);
            if (count(stores, mat) < 2 || !arm.canAddItem(out)) {
                return;
            }
            take(stores, mat, 2);
            arm.addItem(out.copy());
            d.add("Made", out, 1);
        }
    }

    /** Arrows: a flint and a feather make four (the sticks are the fletcher's own). */
    private static void arrows(Day d, List<Storehouse.Box> stores, Storehouse.Box arm) {
        ItemStack like = new ItemStack(Items.ARROW);
        // with flint and feathers in the stores, 8 to 16 a day; without, 4 of their own
        int sets = Math.min(scaled(d.v, 2), Math.min(count(stores, Items.FLINT), count(stores, Items.FEATHER)));
        int arrows = room(arm, like, ARROW_CAP, Math.max(4, sets * 4));
        sets = Math.min(sets, arrows / 4);
        if (arrows <= 0) {
            return;
        }
        if (sets > 1 || sets == 1 && arrows > 4) {
            take(stores, Items.FLINT, sets);
            take(stores, Items.FEATHER, sets);
        }
        d.add("Fletched", like, arrows - leftover(arm, new ItemStack(Items.ARROW, arrows)));
    }

    /** Stone bricks from the Expeditions chest's stone, and bricks (no clay needed) for the rest of the day. */
    private static void bricks(Day d, List<Storehouse.Box> stores, Storehouse.Box sup) {
        int n = scaled(d.v, 8);
        ItemStack cut = new ItemStack(Items.STONE_BRICKS);
        int want = room(sup, cut, 64, n);
        int made = 0;
        for (Item src : new Item[] {Items.STONE, Items.COBBLESTONE}) {
            int k = Math.min(want - made, count(stores, src));
            if (k > 0) {
                take(stores, src, k);
                made += k;
            }
        }
        d.add("Cut", cut, made - leftover(sup, new ItemStack(Items.STONE_BRICKS, made)));
        ItemStack fired = new ItemStack(Items.BRICKS);
        int b = room(sup, fired, 64, n - made);
        d.add("Fired", fired, b - leftover(sup, new ItemStack(Items.BRICKS, b)));
    }

    private static final List<Holder<Potion>> REMEDIES = List.of(Potions.HEALING, Potions.REGENERATION, Potions.FIRE_RESISTANCE,
            Potions.SWIFTNESS, Potions.STRENGTH, Potions.NIGHT_VISION, Potions.WATER_BREATHING);

    /** The cleric's potions: three picked when they first brew (one always Healing); a fourth at Master. */
    static List<Holder<Potion>> remedies(Villager v) {
        List<String> ids = list(v, POTIONS);
        boolean first = ids.isEmpty();
        boolean more = !first && masterPick(v, POTIONS);
        if (first || more) {
            List<Holder<Potion>> pool = new ArrayList<>(REMEDIES);
            java.util.Collections.shuffle(pool, new java.util.Random(v.getRandom().nextLong()));
            int want = first ? 3 + (v.getVillagerData().getLevel() >= 5 ? 1 : 0) : 1;
            if (first) {
                ids.add(potionId(Potions.HEALING));
                want--;
                if (v.getVillagerData().getLevel() >= 5) {
                    masterPick(v, POTIONS);
                }
            }
            for (Holder<Potion> pot : pool) {
                if (want > 0 && !ids.contains(potionId(pot))) {
                    ids.add(potionId(pot));
                    want--;
                }
            }
            keep(v, POTIONS, ids);
        }
        List<Holder<Potion>> out = new ArrayList<>();
        for (String id : ids) {
            ResourceLocation rl = ResourceLocation.tryParse(id);
            if (rl != null) {
                BuiltInRegistries.POTION.getHolder(rl).ifPresent(out::add);
            }
        }
        return out.isEmpty() ? List.of(Potions.HEALING) : out;
    }

    private static String potionId(Holder<Potion> pot) {
        return pot.unwrapKey().map(k -> k.location().toString()).orElse("minecraft:healing");
    }

    /** One to three potions a day (by level), of their own kinds, whichever the supplies are shortest of. */
    private static void brew(ServerLevel level, Day d, Storehouse.Box sup) {
        int lvl = Math.max(1, Math.min(5, d.v.getVillagerData().getLevel()));
        int n = 1 + (lvl - 1) / 2;
        List<Holder<Potion>> mine = remedies(d.v);
        for (int made = 0; made < n; made++) {
            Holder<Potion> best = null;
            int fewest = POTION_CAP;
            for (Holder<Potion> pot : mine) {
                ItemStack like = PotionContents.createItemStack(Items.POTION, pot);
                int have = count(sup, x -> ItemStack.isSameItemSameComponents(x, like));
                if (have < fewest) {
                    fewest = have;
                    best = pot;
                }
            }
            if (best == null) {
                return; // a few of each already
            }
            ItemStack s = PotionContents.createItemStack(Items.POTION, best);
            if (leftover(sup, s.copy()) > 0) {
                return;
            }
            d.add("Brewed", s, 1);
        }
    }
}
