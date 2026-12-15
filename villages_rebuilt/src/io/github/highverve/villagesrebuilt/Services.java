package io.github.highverve.villagesrebuilt;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterials;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ElytraItem;
import net.minecraft.world.item.FishingRodItem;
import net.minecraft.world.item.FlintAndSteelItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MaceItem;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.item.ShearsItem;
import net.minecraft.world.item.ShovelItem;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.TridentItem;
import net.minecraft.world.item.component.WrittenBookContent;

/**
 * What villagers do for a fee, by trade: smiths repair, the cleric blesses (golden hearts), the butcher feeds, the
 * librarian renames things and finds books, the cartographer sells maps to what's nearby. Which trade offers what is
 * in config/villages_rebuilt/services.json (modded professions can be added there). The fee is paid in emeralds; the
 * village's tax share of it goes to the Treasury, and using a service warms them to you a little (once a day).
 */
final class Services {
    private Services() {
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static Map<String, List<String>> table;

    /** The trades and their services, as shipped. */
    private static Map<String, List<String>> defaults() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("minecraft:armorer", List.of("armor"));
        m.put("minecraft:weaponsmith", List.of("weapons"));
        m.put("minecraft:toolsmith", List.of("tools"));
        m.put("minecraft:leatherworker", List.of("leather"));
        m.put("minecraft:fisherman", List.of("rods"));
        m.put("minecraft:cleric", List.of("blessing"));
        m.put("minecraft:butcher", List.of("meal"));
        m.put("minecraft:librarian", List.of("rename", "book"));
        m.put("minecraft:cartographer", List.of("maps"));
        m.put("morevillagers:miner", List.of("digging"));
        m.put("morevillagers:woodworker", List.of("axes"));
        m.put("morevillagers:hunter", List.of("bows"));
        m.put("morevillagers:explorer", List.of("maps"));
        m.put("structures", Maps.LOOK_FOR); // not a trade: what the cartographers chart
        return m;
    }

    private static Map<String, List<String>> table() {
        if (table == null) {
            Path f = LifeSettings.dir().resolve("services.json");
            try {
                if (Files.exists(f)) {
                    table = GSON.fromJson(Files.readString(f), new TypeToken<Map<String, List<String>>>() {
                    }.getType());
                }
            } catch (Exception e) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] can't read services.json: {}", e.toString());
            }
            if (table == null) {
                table = defaults();
                try {
                    Files.createDirectories(f.getParent());
                    Files.writeString(f, GSON.toJson(table));
                } catch (Exception ignored) {
                }
            }
        }
        return table;
    }

    /** The services this villager offers (none for a child, or one without a trade listed). */
    static List<String> offers(Mob mob) {
        if (!(mob instanceof Villager v) || v.isBaby()) {
            return List.of();
        }
        String prof = BuiltInRegistries.VILLAGER_PROFESSION.getKey(v.getVillagerData().getProfession()).toString();
        return table().getOrDefault(prof, List.of());
    }

    /** What the cartographers chart (structure ids or "#tags"), or null for the defaults. */
    static List<String> structures() {
        return table().get("structures");
    }

    static int priceFor(Mob mob, ServerPlayer p, double base) {
        return price(mob, p, base);
    }

    static String affordFor(ServerPlayer p, int n) {
        return afford(p, n);
    }

    static boolean payFor(ServerLevel level, Mob mob, ServerPlayer p, int n, String what) {
        return pay(level, mob, p, n, what);
    }

    // ---------------------------------------------------------------- prices

    /** Regard bends a price a little: up to a fifth off for a friend, a fifth on for someone disliked. */
    private static int price(Mob mob, ServerPlayer p, double base) {
        if (Omens.heroHere(mob, p)) {
            return 0; // they saved the village: nothing's charged while the Hero of the Village lasts
        }
        double m = 1 - Math.max(-100, Math.min(100, Regard.get(mob, p))) * 0.002;
        if (Omens.has(p, ModEffects.GOOD_FORTUNE)) {
            m *= 0.85; // a blessing from the golden glints
        }
        return Math.max(1, (int) Math.ceil(base * m));
    }

    private static int level(Mob mob) {
        return mob instanceof Villager v ? v.getVillagerData().getLevel() : 1;
    }

    private static boolean netherite(ItemStack s) {
        return BuiltInRegistries.ITEM.getKey(s.getItem()).getPath().contains("netherite");
    }

    /** About an emerald for each tenth worn away: half again for enchanted things, double for netherite. */
    private static int repairPrice(Mob mob, ServerPlayer p, ItemStack s) {
        double lost = s.getDamageValue() / (double) Math.max(1, s.getMaxDamage());
        double base = lost * 10 * (s.isEnchanted() ? 1.5 : 1) * (netherite(s) ? 2 : 1);
        return price(mob, p, base);
    }

    private static int lostPct(ItemStack s) {
        return (int) Math.round(100.0 * s.getDamageValue() / Math.max(1, s.getMaxDamage()));
    }

    /** Why they won't (or can't) mend this, or null if they will. */
    private static String cantRepair(Mob mob, ItemStack s) {
        if (s.isEmpty()) {
            return "Not wearing one";
        }
        if (!s.isDamageableItem() || s.getDamageValue() <= 0) {
            return "Not damaged";
        }
        int lv = level(mob);
        if ((netherite(s) || s.getItem() instanceof ElytraItem) && lv < 5) {
            return "Only a master works " + (netherite(s) ? "netherite" : "elytra");
        }
        if (s.isEnchanted() && lv < 3) {
            return "Needs a journeyman or better";
        }
        return null;
    }

    private static boolean vanilla(ItemStack s) {
        return BuiltInRegistries.ITEM.getKey(s.getItem()).getNamespace().equals("minecraft");
    }

    /** Does this kind of repair cover the item? */
    private static boolean covers(String kind, ItemStack s) {
        var i = s.getItem();
        return switch (kind) {
            case "weapons" -> vanilla(s) && (i instanceof SwordItem || i instanceof AxeItem || i instanceof BowItem
                    || i instanceof CrossbowItem || i instanceof TridentItem || i instanceof MaceItem);
            case "tools" -> i instanceof PickaxeItem || i instanceof ShovelItem || i instanceof HoeItem || i instanceof ShearsItem
                    || i instanceof FlintAndSteelItem;
            case "leather" -> i instanceof ElytraItem || i instanceof ArmorItem a && a.getMaterial().is(ArmorMaterials.LEATHER);
            case "rods" -> i instanceof FishingRodItem;
            case "digging" -> i instanceof PickaxeItem || i instanceof ShovelItem;
            case "axes" -> i instanceof AxeItem;
            case "bows" -> i instanceof BowItem || i instanceof CrossbowItem;
            default -> false;
        };
    }

    private static final EquipmentSlot[] ARMOR = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
    private static final String[] ARMOR_NAMES = {"Helm", "Chest", "Legs", "Boots"};

    /** Armour the armourer will look at in that slot (not elytra: that's the leatherworker's). */
    private static ItemStack armorIn(ServerPlayer p, EquipmentSlot slot) {
        ItemStack s = p.getItemBySlot(slot);
        return s.getItem() instanceof ArmorItem ? s : ItemStack.EMPTY;
    }

    // ---------------------------------------------------------------- the page

    /** Why there's no service just now (owed fines, a horde night, a fight), or null. */
    private static String refused(ServerLevel level, Mob mob, ServerPlayer p) {
        BlockPos at = mob.blockPosition();
        if (Crimes.owed(level, at, p) > 0 || Repairs.owed(level, at, p) > 0) {
            return "~Settle up with the guards first.";
        }
        BlockPos bell = Crimes.bell(level, at, 96);
        if (bell != null && Hordes.active(level, bell)) {
            return "~Not tonight! Get indoors.";
        }
        if (fighting(p)) {
            return "~Not while you're fighting!";
        }
        return null;
    }

    private static boolean fighting(ServerPlayer p) {
        return p.getLastHurtByMob() != null && p.tickCount - p.getLastHurtByMobTimestamp() < 200;
    }

    private static String cost(int n) {
        return Dialogue.icon(new ItemStack(Items.EMERALD), n);
    }

    private static String afford(ServerPlayer p, int n) {
        int have = p.getInventory().countItem(Items.EMERALD);
        return have >= n ? "" : "You have " + have + (have == 1 ? " emerald" : " emeralds");
    }

    private static String name(ItemStack s) {
        String n = s.getHoverName().getString();
        return s.has(DataComponents.CUSTOM_NAME) ? n : n.toLowerCase(java.util.Locale.ROOT);
    }

    /** The services page: its line, and the replies (each "svc:..." with its price). */
    static String page(ServerLevel level, Mob mob, ServerPlayer p, List<String[]> replies) {
        String no = refused(level, mob, p);
        if (no != null) {
            return no;
        }
        List<String> kinds = offers(mob);
        for (String kind : kinds) {
            switch (kind) {
                case "armor" -> {
                    int all = 0, n = 0;
                    for (int i = 0; i < 4; i++) {
                        ItemStack s = armorIn(p, ARMOR[i]);
                        String why = cantRepair(mob, s);
                        int c = why == null ? repairPrice(mob, p, s) : 0;
                        if (why == null) {
                            all += c;
                            n++;
                        }
                        replies.add(new String[] {"svc:armor:" + i, ARMOR_NAMES[i] + (s.isEmpty() ? "" : " (" + lostPct(s) + "%)")
                                + (why == null ? " {}" : ""), why == null ? afford(p, c) : why, why == null ? cost(c) : ""});
                    }
                    replies.add(new String[] {"svc:armor:all", "Everything" + (n > 0 ? " {}" : ""),
                            n == 0 ? "Nothing to repair" : afford(p, all), n > 0 ? cost(all) : ""});
                }
                case "weapons", "tools", "leather", "rods", "digging", "axes", "bows" -> {
                    // the item in hand (or, for the leatherworker, leather and elytra worn too)
                    List<int[]> slots = new ArrayList<>();
                    slots.add(new int[] {-1});
                    if (kind.equals("leather")) {
                        for (int i = 0; i < 4; i++) {
                            slots.add(new int[] {i});
                        }
                    }
                    boolean any = false;
                    for (int[] sl : slots) {
                        ItemStack s = sl[0] < 0 ? p.getMainHandItem() : p.getItemBySlot(ARMOR[sl[0]]);
                        if (s.isEmpty() || !covers(kind, s)) {
                            continue;
                        }
                        any = true;
                        String why = cantRepair(mob, s);
                        int c = why == null ? repairPrice(mob, p, s) : 0;
                        String label = "Repair " + s.getHoverName().getString() + " (" + lostPct(s) + "%)" + (why == null ? " {}" : "");
                        replies.add(new String[] {"svc:fix:" + kind + ":" + sl[0], label, why == null ? afford(p, c) : why,
                                why == null ? cost(c) : ""});
                    }
                    if (!any) {
                        replies.add(new String[] {"svc:none", "Repair", "Hold " + what(kind) + " to have it mended"});
                    }
                }
                case "blessing" -> {
                    int c = price(mob, p, hearts(mob) * 2);
                    boolean had = usedToday(level, mob, p, "bless");
                    replies.add(new String[] {"svc:bless", "Blessing (" + fmt(hearts(mob)) + (hearts(mob) == 1 ? " heart" : " hearts")
                            + ") {}", had ? "Once a day" : afford(p, c), cost(c)});
                }
                case "meal" -> {
                    int missing = 20 - p.getFoodData().getFoodLevel();
                    int c = price(mob, p, Math.max(1, missing / 6.0));
                    replies.add(new String[] {"svc:meal", "Meal {}", missing <= 0 ? "You're not hungry" : afford(p, c), cost(c)});
                }
                case "rename" -> {
                    ItemStack h = p.getMainHandItem();
                    int c = price(mob, p, 1);
                    replies.add(new String[] {"svc:rename", "Rename {}", h.isEmpty() ? "Hold the item to rename" : afford(p, c), cost(c)});
                }
                case "book" -> {
                    int c = price(mob, p, 3);
                    replies.add(new String[] {"svc:book", "Request Book {}", afford(p, c), cost(c)}); // asked in words: the screen drops it without Village Voices
                }
                case "maps" -> Maps.replies(level, mob, p, replies);
                default -> {
                }
            }
        }
        return kinds.contains("maps") ? Maps.line(level, mob)
                : pick("~What can I do for you?", "~For a fee, of course. What'll it be?", "~I can help with that. Which?");
    }

    private static String what(String kind) {
        return switch (kind) {
            case "weapons" -> "a weapon";
            case "tools" -> "a tool";
            case "leather" -> "leather or an elytra";
            case "rods" -> "a fishing rod";
            case "digging" -> "a pickaxe or shovel";
            case "axes" -> "an axe";
            case "bows" -> "a bow or crossbow";
            default -> "it";
        };
    }

    private static double hearts(Mob mob) {
        return 1 + (Math.max(1, Math.min(5, level(mob))) - 1) * 0.5;
    }

    private static String fmt(double d) {
        return d == Math.floor(d) ? Integer.toString((int) d) : Double.toString(d);
    }

    private static String pick(String... s) {
        return s[(int) (Math.random() * s.length)];
    }

    // ---------------------------------------------------------------- doing it

    private static boolean pay(ServerLevel level, Mob mob, ServerPlayer p, int n, String what) {
        if (p.getInventory().countItem(Items.EMERALD) < n) {
            return false;
        }
        int left = n;
        var inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize() && left > 0; i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(Items.EMERALD)) {
                int t = Math.min(left, s.getCount());
                s.shrink(t);
                left -= t;
            }
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 96);
        if (bell != null) {
            Treasury.add(level, bell, n * Laws.tax(level, bell), what, true);
        }
        warm(level, mob, p);
        return true;
    }

    private static final String DAY = "villages_rebuilt:service_day:";

    /** Using a service: +1 regard, once a day. */
    private static void warm(ServerLevel level, Mob mob, ServerPlayer p) {
        long day = level.getDayTime() / 24000L;
        var tag = mob.getPersistentData();
        if (tag.getLong(DAY + p.getUUID()) != day + 1) { // stored +1 so a missing tag (0) never matches day 0
            tag.putLong(DAY + p.getUUID(), day + 1);
            Regard.adjustPersonal(mob, p, 1);
        }
    }

    private static boolean usedToday(ServerLevel level, Mob mob, ServerPlayer p, String what) {
        return mob.getPersistentData().getLong("villages_rebuilt:" + what + "_day:" + p.getUUID()) == level.getDayTime() / 24000L + 1;
    }

    private static void markToday(ServerLevel level, Mob mob, ServerPlayer p, String what) {
        mob.getPersistentData().putLong("villages_rebuilt:" + what + "_day:" + p.getUUID(), level.getDayTime() / 24000L + 1);
    }

    private static String who(Mob mob) {
        return mob.getName().getString();
    }

    /**
     * A service chosen: done (and paid for) if it can be. What's said in the box after; "page:..." to open another
     * page (rename, the book) instead.
     */
    static String choose(ServerLevel level, Mob mob, ServerPlayer p, String choice) {
        if (refused(level, mob, p) != null) {
            return refused(level, mob, p);
        }
        String[] a = choice.split(":");
        switch (a[1]) {
            case "armor" -> {
                if (!offers(mob).contains("armor")) {
                    return null;
                }
                List<ItemStack> fix = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    if (a[2].equals("all") || a[2].equals(Integer.toString(i))) {
                        ItemStack s = armorIn(p, ARMOR[i]);
                        if (cantRepair(mob, s) == null) {
                            fix.add(s);
                        }
                    }
                }
                if (fix.isEmpty()) {
                    return null;
                }
                int c = 0;
                for (ItemStack s : fix) {
                    c += repairPrice(mob, p, s);
                }
                if (!pay(level, mob, p, c, "a repair")) {
                    return null;
                }
                fix.forEach(s -> s.setDamageValue(0));
                level.playSound(null, mob.blockPosition(), SoundEvents.ANVIL_USE, SoundSource.NEUTRAL, 0.6f, 1f);
                return who(mob) + " fully repaired your " + (fix.size() > 1 ? "armour" : name(fix.get(0))) + ".";
            }
            case "fix" -> {
                if (!offers(mob).contains(a[2])) {
                    return null;
                }
                int slot = Integer.parseInt(a[3]);
                ItemStack s = slot < 0 ? p.getMainHandItem() : p.getItemBySlot(ARMOR[Math.max(0, Math.min(3, slot))]);
                if (s.isEmpty() || !covers(a[2], s) || cantRepair(mob, s) != null) {
                    return null;
                }
                if (!pay(level, mob, p, repairPrice(mob, p, s), "a repair")) {
                    return null;
                }
                s.setDamageValue(0);
                level.playSound(null, mob.blockPosition(), SoundEvents.ANVIL_USE, SoundSource.NEUTRAL, 0.6f, 1f);
                return who(mob) + " fully repaired your " + name(s) + ".";
            }
            case "bless" -> {
                if (!offers(mob).contains("blessing") || usedToday(level, mob, p, "bless")) {
                    return null;
                }
                double h = hearts(mob);
                if (!pay(level, mob, p, price(mob, p, h * 2), "a blessing")) {
                    return null;
                }
                markToday(level, mob, p, "bless");
                float hp = (float) (h * 2);
                // golden hearts that last until they're lost (or the day is out)
                float before = p.getAbsorptionAmount();
                p.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 24000, hp > 4 ? 1 : 0, false, false, true));
                p.setAbsorptionAmount(Math.max(before, hp)); // the effect gives 4 (or 8): just the blessing's worth
                level.playSound(null, mob.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.NEUTRAL, 1f, 1.2f);
                return who(mob) + " blessed you with " + fmt(h) + (h == 1 ? " golden heart." : " golden hearts.");
            }
            case "meal" -> {
                int missing = 20 - p.getFoodData().getFoodLevel();
                if (!offers(mob).contains("meal") || missing <= 0) {
                    return null;
                }
                if (!pay(level, mob, p, price(mob, p, Math.max(1, missing / 6.0)), "a meal")) {
                    return null;
                }
                p.getFoodData().setFoodLevel(20);
                p.getFoodData().setSaturation(Math.max(p.getFoodData().getSaturationLevel(), 14f));
                level.playSound(null, p.blockPosition(), SoundEvents.PLAYER_BURP, SoundSource.PLAYERS, 0.6f, 1f);
                return who(mob) + " fed you a hearty meal.";
            }
            case "rename" -> {
                return offers(mob).contains("rename") && !p.getMainHandItem().isEmpty() ? "page:svcname" : null;
            }
            case "book" -> {
                return offers(mob).contains("book") ? "page:svcbook" : null;
            }
            case "map" -> {
                return offers(mob).contains("maps") ? Maps.buy(level, mob, p, Integer.parseInt(a[2])) : null;
            }
            default -> {
                return null;
            }
        }
    }

    /** The librarian renames what's in hand (the name typed in the box). */
    static String rename(ServerLevel level, Mob mob, ServerPlayer p, String to) {
        to = to.replaceAll("\\s+", " ").trim();
        ItemStack h = p.getMainHandItem();
        if (!offers(mob).contains("rename") || h.isEmpty() || to.isEmpty() || refused(level, mob, p) != null) {
            return null;
        }
        if (to.length() > 50) {
            to = to.substring(0, 50);
        }
        String was = name(h);
        if (!pay(level, mob, p, price(mob, p, 1), "a renaming")) {
            return null;
        }
        h.set(DataComponents.CUSTOM_NAME, Component.literal(to));
        level.playSound(null, mob.blockPosition(), SoundEvents.BOOK_PAGE_TURN, SoundSource.NEUTRAL, 1f, 1f);
        return who(mob) + " renamed your " + was + " \"" + to + "\".";
    }

    /** The librarian's book, written (by Village Voices): "title", then pages split by form feeds. Paid for on delivery. */
    static String book(ServerLevel level, Mob mob, ServerPlayer p, String text) {
        if (!offers(mob).contains("book") || refused(level, mob, p) != null) {
            return null;
        }
        String[] parts = text.split("\f");
        if (text.isBlank() || parts.length < 2) {
            return "~I couldn't find anything on that, I'm afraid.";
        }
        String title = parts[0].replaceAll("\\s+", " ").trim();
        if (title.length() > 32) { // cut at a word
            int cut = title.lastIndexOf(' ', 32);
            title = title.substring(0, cut > 8 ? cut : 32).replaceAll("[\\s,;:.-]+$", "").trim();
        }
        List<Filterable<Component>> pages = new ArrayList<>();
        for (int i = 1; i < parts.length && i <= 3; i++) {
            String pg = parts[i].trim();
            if (pg.length() > 900) {
                pg = pg.substring(0, 900);
            }
            for (String fit : fill(pg)) { // what doesn't fit on a page spills onto the next
                if (pages.size() < 6) { // aimed at three, four is fine; six only if the model ran long
                    pages.add(Filterable.passThrough(Component.literal(fit)));
                }
            }
        }
        if (pages.isEmpty() || title.isEmpty()) {
            return "~I couldn't find anything on that, I'm afraid.";
        }
        if (!pay(level, mob, p, price(mob, p, 3), "a book")) {
            return "~You'll need the emeralds for it.";
        }
        ItemStack b = new ItemStack(Items.WRITTEN_BOOK);
        b.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(title), who(mob), 0, pages, true));
        if (!p.getInventory().add(b)) {
            p.drop(b, false);
        }
        level.playSound(null, mob.blockPosition(), SoundEvents.BOOK_PAGE_TURN, SoundSource.NEUTRAL, 1f, 1f);
        return who(mob) + " found you a book: " + title + ".";
    }

    /** Book pages are 114 pixels wide and 14 lines tall: the text broken into pages that fit, a page's worth at a time. */
    static List<String> fill(String text) {
        final int width = 114, rows = 14;
        List<String> lines = new ArrayList<>(); // each wrapped line, "" for a blank one
        for (String para : text.split("\n", -1)) {
            String cur = "";
            for (String word : para.trim().split(" +")) {
                if (word.isEmpty()) {
                    continue;
                }
                String next = cur.isEmpty() ? word : cur + " " + word;
                if (px(next) <= width) {
                    cur = next;
                    continue;
                }
                if (!cur.isEmpty()) {
                    lines.add(cur);
                }
                cur = word;
                while (px(cur) > width) { // a word wider than the page: broken
                    int n = cur.length() - 1;
                    while (n > 1 && px(cur.substring(0, n)) > width) {
                        n--;
                    }
                    lines.add(cur.substring(0, n));
                    cur = cur.substring(n);
                }
            }
            lines.add(cur);
        }
        List<String> pages = new ArrayList<>();
        StringBuilder pg = new StringBuilder();
        int used = 0;
        for (String l : lines) {
            if (used == rows) {
                pages.add(pg.toString().strip());
                pg.setLength(0);
                used = 0;
            }
            if (used == 0 && l.isEmpty()) {
                continue; // no page starts on a blank line
            }
            if (used > 0) {
                pg.append('\n');
            }
            pg.append(l);
            used++;
        }
        if (!pg.toString().isBlank()) {
            pages.add(pg.toString().strip());
        }
        return pages;
    }

    /** About how wide the default font draws this, in pixels. */
    private static int px(String s) {
        int w = 0;
        for (char c : s.toCharArray()) {
            w += switch (c) {
                case 'i', '!', '.', ',', ':', ';', '|', '\'' -> 2;
                case 'l', '`' -> 3;
                case 'I', 't', '[', ']', ' ' -> 4;
                case 'f', 'k', '<', '>', '"', '(', ')', '*', '{', '}' -> 5;
                case '@', '~' -> 7;
                default -> 6;
            };
        }
        return w;
    }
}
