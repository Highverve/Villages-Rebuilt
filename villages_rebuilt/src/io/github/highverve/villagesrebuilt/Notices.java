package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.DispenserMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.level.ChunkPos;

/**
 * The village's Notices: up to five things it's short of, posted each morning on the Ledger. Two kinds:
 * <ul>
 * <li>Wanted: goods the village has run low on (the armorer's iron, the fletcher's feathers, wheat...). Hand them to
 * the Elder, the Advisor, a title-holder or the villager who needs them, a few at a time if you like.</li>
 * <li>Delivery: a Delivery Chest of goods for a neighbouring village. Collect it from the Elder (and its manifest), and
 * hand it to the other village's Elder, Advisor or a title-holder before the days run out. They check it against the
 * manifest: anything missing cuts the pay (nothing at all past 30% missing), costs you a little with whoever checked
 * it, and costs you more, with a fine, at home (when you're next there: the village may not be about now).</li>
 * </ul>
 * A chest opens as a 3x3 (the dispenser's screen). One that's burned, blown up or lost fails the delivery at once;
 * one whose days run out is gone.
 */
final class Notices {
    private Notices() {
    }

    /** Restock notices (wanted goods) at most at once. */
    static final int MAX_RESTOCK = 5;

    /** Important notices (mail, deliveries, warnings) at most at once: more as the village grows. */
    static int maxImportant(int folk) {
        return folk < 10 ? 1 : folk < 20 ? 2 : 3;
    }

    static boolean important(Notice n) {
        return !n.kind.equals("wanted") && !n.kind.equals(PlanNotices.KIND);
    }
    /** Days a notice stays up untaken; a wanted notice's whole life. */
    static final int BOARD_DAYS = 3;
    static final String TAG = "villages_rebuilt:notice";

    /** One notice. */
    static final class Notice {
        String id = "", kind = "wanted", item = "", forWhom = "", prof = "";
        int count, given, pay, regard;
        long posted, until;
        // a delivery
        String taker = "", targetName = "", dir = "";
        long targetStart, taken = -1;
        /** The village it's from (its main bell). */
        long home;
        int dist, days;
        /** Looks in a row at the target finding nobody there. */
        int emptyChecks;
        /** What went in the chest, and what the manifest says ("id*n"). */
        List<String> packed = new ArrayList<>(), listed = new ArrayList<>();
        /** Mail: one per letter, "recipient uuid|kind|from (text)|from uuid or empty|done (0/1)". */
        List<String> letters = new ArrayList<>();
        /** A warning: what it warns of. */
        String warning = "";
        /** Plans: which work (building, palisade, path, light, obstacle), and the building it became, once staked. */
        String plan = "", build = "";
    }

    /** A delivery finished: whose, what, to where, how it went, and the day. */
    static final class Carried {
        String vkey = "", player = "", what = "", how = "";
        long day;
    }

    /** Remembers a finished delivery for its home village to ask about (for 3 days). */
    static void carried(String vk, ServerPlayer p, String what, String how) {
        if (LifeState.data.carried == null) {
            LifeState.data.carried = new ArrayList<>();
        }
        long day = today(p.serverLevel());
        LifeState.data.carried.removeIf(c -> day - c.day > 3);
        Carried c = new Carried();
        c.vkey = vk;
        c.player = p.getUUID().toString();
        c.what = what;
        c.how = how;
        c.day = day;
        LifeState.data.carried.add(c);
    }

    /** Regard and fines owed at a village the player isn't at now: settled when they're next there. */
    static final class Due {
        String vkey = "", dim = "", player = "", why = "";
        long bell;
        int regard, fine;
    }

    private static Map<String, List<Notice>> all() {
        if (LifeState.data.notices == null) {
            LifeState.data.notices = new HashMap<>();
        }
        return LifeState.data.notices;
    }

    private static List<Due> dues() {
        if (LifeState.data.noticeDues == null) {
            LifeState.data.noticeDues = new ArrayList<>();
        }
        return LifeState.data.noticeDues;
    }

    static List<Notice> of(ServerLevel level, BlockPos main) {
        return all().computeIfAbsent(Builds.vkey(level, main), k -> new ArrayList<>());
    }

    /** A notice by id, and the village (key) it's from. */
    static Object[] find(String id) {
        for (var en : all().entrySet()) {
            for (Notice n : en.getValue()) {
                if (n.id.equals(id)) {
                    return new Object[] {en.getKey(), n};
                }
            }
        }
        return null;
    }

    static long today(ServerLevel level) {
        return level.getDayTime() / 24000L;
    }

    // ---------------------------------------------------------------- what's short

    /** item, how many wanted, posted when Supplies has fewer than this, pay, who needs it (professions; empty = the village). */
    private record Want(String item, int count, int below, int pay, String forWhom, VillagerProfession... profs) {
    }

    private static final List<Want> WANTS = List.of(
            new Want("minecraft:raw_iron", 12, 4, 7, "the smiths", VillagerProfession.ARMORER, VillagerProfession.WEAPONSMITH, VillagerProfession.TOOLSMITH),
            new Want("minecraft:coal", 16, 8, 4, "the smiths", VillagerProfession.ARMORER, VillagerProfession.WEAPONSMITH, VillagerProfession.TOOLSMITH, VillagerProfession.BUTCHER),
            new Want("minecraft:feather", 16, 8, 3, "the fletcher", VillagerProfession.FLETCHER),
            new Want("minecraft:flint", 12, 6, 3, "the fletcher", VillagerProfession.FLETCHER),
            new Want("minecraft:string", 12, 4, 3, "the fletcher", VillagerProfession.FLETCHER),
            new Want("minecraft:leather", 12, 6, 5, "the leatherworker", VillagerProfession.LEATHERWORKER),
            new Want("minecraft:paper", 16, 6, 3, "the library", VillagerProfession.LIBRARIAN, VillagerProfession.CARTOGRAPHER),
            new Want("minecraft:white_wool", 12, 4, 3, "the village"), // only where there's no shepherd
            new Want("minecraft:wheat", 24, 10, 3, "the village"),
            new Want("minecraft:bread", 12, 6, 3, "the village"),
            new Want("minecraft:oak_log", 32, 16, 4, "the builders"));

    /** Goods a village sends its neighbours when its Supplies have nothing spare. */
    private static final String[][] BASICS = {{"minecraft:bread", "8", "16"}, {"minecraft:wheat", "16", "32"},
            {"minecraft:white_wool", "6", "12"}, {"minecraft:oak_log", "12", "24"}, {"minecraft:coal", "8", "16"},
            {"minecraft:torch", "12", "24"}, {"minecraft:potato", "12", "24"}, {"minecraft:carrot", "12", "24"},
            {"minecraft:leather", "4", "8"}, {"minecraft:iron_ingot", "3", "6"}};

    static Item item(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl != null && BuiltInRegistries.ITEM.containsKey(rl) ? BuiltInRegistries.ITEM.get(rl) : null;
    }

    static String itemName(String id, int n) {
        Item it = item(id);
        String name = it == null ? id : new ItemStack(it).getHoverName().getString();
        return n + " " + name;
    }

    // ---------------------------------------------------------------- the morning's notices

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 100 != 37) {
            return;
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            settle(level, p);
            arrived(level, p);
            recheckEmpty(level, p);
            callBack(p);
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 96);
            if (bell == null) {
                continue;
            }
            BlockPos main = Crimes.main(level, bell);
            String vk = Builds.vkey(level, main);
            if (!seen.add(vk) || !Crimes.inhabited(level, main)) {
                continue;
            }
            try {
                refresh(level, main);
            } catch (RuntimeException ex) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] Notices at {}: {}", main.toShortString(), ex.toString());
            }
        }
    }

    /** Clears what's run out, and posts what's short (once a day). */
    static void refresh(ServerLevel level, BlockPos main) {
        List<Notice> list = of(level, main);
        long day = today(level);
        boolean changed = list.removeIf(n -> n.taken < 0 && n.posted + BOARD_DAYS <= day || n.taken >= 0 && n.until < day);
        if (LifeState.data.hoard == null) {
            LifeState.data.hoard = new HashMap<>();
        }
        String dk = Builds.vkey(level, main) + "#notices";
        Long last = LifeState.data.hoard.get(dk);
        if (last != null && last == day) {
            if (changed) {
                LifeState.save();
            }
            return;
        }
        LifeState.data.hoard.put(dk, day);
        Random r = new Random(level.getSeed() ^ main.asLong() ^ day * 7919L);
        List<Villager> folk = Membership.folk(level, main, false);
        if (folk.size() < 3) {
            LifeState.save();
            return; // too small to post anything
        }
        java.util.Set<VillagerProfession> profs = new java.util.HashSet<>();
        for (Villager v : folk) {
            profs.add(v.getVillagerData().getProfession());
        }
        long purse = Treasury.balance(level, main);
        for (Notice n : list) {
            purse -= n.pay; // what's promised already
        }
        // wanted: what's short, needed by someone here
        List<Want> wants = new ArrayList<>(WANTS);
        java.util.Collections.shuffle(wants, r);
        for (Want w : wants) {
            if (list.stream().filter(n -> !important(n)).count() >= MAX_RESTOCK) {
                break;
            }
            boolean needed = w.profs().length == 0 || java.util.Arrays.stream(w.profs()).anyMatch(profs::contains);
            if (w.item().equals("minecraft:white_wool") && profs.contains(VillagerProfession.SHEPHERD)) {
                needed = false;
            }
            if (!needed || list.stream().anyMatch(n -> n.item.equals(w.item())) || w.pay() > purse
                    || Storehouse.count(level, main, w.item()) >= w.below() || r.nextInt(3) == 0) {
                continue;
            }
            Notice n = new Notice();
            n.id = Long.toString(r.nextLong() & 0xffffffffffL, 36);
            n.kind = "wanted";
            n.item = w.item();
            n.count = w.count();
            n.pay = w.pay();
            n.regard = 1;
            n.forWhom = w.forWhom();
            n.prof = w.profs().length == 0 ? "" : java.util.Arrays.stream(w.profs())
                    .map(pr -> BuiltInRegistries.VILLAGER_PROFESSION.getKey(pr).toString()).reduce((a, b) -> a + "," + b).orElse("");
            n.posted = day;
            n.until = day + BOARD_DAYS - 1;
            n.home = main.asLong();
            list.add(n);
            purse -= n.pay;
        }
        // important: mail, deliveries and warnings, as many as the village's size allows
        int room = maxImportant(folk.size()) - (int) list.stream().filter(Notices::important).count();
        for (int slot = 0; slot < room; slot++) {
            // a kind not up already, where one's left: a message beside a chest beside the mail, not two of one
            boolean hasMail = list.stream().anyMatch(n -> n.kind.equals("mail"));
            boolean hasChest = list.stream().anyMatch(n -> n.kind.equals("delivery"));
            boolean hasMessage = list.stream().anyMatch(n -> n.kind.equals("warning"));
            if (!hasMail && (hasChest && hasMessage || r.nextInt(3) == 0)) {
                // mail: letters for folk here (one bag at a time)
                Notice n = Mail.post(level, main, folk, r, day);
                if (n != null && n.pay <= purse) {
                    list.add(n);
                    purse -= n.pay;
                    continue;
                }
            }
            if (r.nextInt(3) == 0) {
                // a road survey (with RoadWeaver): to a neighbour with no road yet
                Notice road = Surveys.post(level, main, list, r, day);
                if (road != null && road.pay <= purse) {
                    list.add(road);
                    purse -= road.pay;
                }
                continue;
            }
            // a delivery or warning: to a named neighbour
            ChunkPos self = Neighbours.startAt(level, main);
            List<Neighbours.Near> near = new ArrayList<>(Neighbours.nearest(level, main, self, 3));
            near.removeIf(nb -> nb.dist() > 2000 || list.stream().anyMatch(n -> n.targetStart == nb.start().toLong())
                    || Tolls.closed(level, nb.start()));
            if (near.isEmpty()) {
                continue;
            }
            Neighbours.Near to = near.get(r.nextInt(near.size()));
            Notice n = new Notice();
            n.id = Long.toString(r.nextLong() & 0xffffffffffL, 36);
            n.kind = "delivery";
            n.targetStart = to.start().toLong();
            n.targetName = to.name();
            n.dist = to.dist();
            n.dir = to.dir();
            n.days = (int) Math.min(5, 2 + to.dist() / 600);
            n.pay = (int) Math.min(20, 6 + to.dist() / 120);
            n.regard = 2;
            n.posted = day;
            n.until = day + BOARD_DAYS - 1;
            n.home = main.asLong();
            boolean message = hasChest && !hasMessage || (hasChest == hasMessage && r.nextInt(10) < 4);
            if (message) { // a sealed message (a warning) instead: lighter work and lighter pay
                n.kind = "warning";
                n.warning = Warnings.pick(r);
                n.days = (int) Math.min(4, 2 + to.dist() / 800);
                n.pay = Math.max(3, n.pay / 2);
                n.regard = 1;
            }
            if (n.pay <= purse) {
                list.add(n);
                purse -= n.pay;
            }
        }
        PlanNotices.post(level, main, list, r, day);
        LifeState.save();
    }

    // ---------------------------------------------------------------- the Ledger page

    static List<Net.Row> rows(ServerLevel level, BlockPos main, ServerPlayer p) {
        List<Net.Row> out = new ArrayList<>();
        long day = today(level);
        String me = p.getUUID().toString();
        int standing = Crimes.villageRegard(level, main, p);
        List<Notice> sorted = new ArrayList<>(of(level, main));
        // important first, then Plans, restock under
        sorted.sort(java.util.Comparator.comparing(n -> important(n) ? 0 : n.kind.equals(PlanNotices.KIND) ? 1 : 2));
        boolean importantShown = false, restockShown = false, plansShown = false;
        for (Notice n : sorted) {
            boolean plan = n.kind.equals(PlanNotices.KIND);
            if (important(n) && !importantShown) {
                importantShown = true;
                out.add(new Net.Row(Net.DIVIDER, "Important"));
            } else if (plan && !plansShown) {
                plansShown = true;
                out.add(new Net.Row(Net.DIVIDER, "Plans"));
            } else if (!important(n) && !plan && !restockShown) {
                restockShown = true;
                out.add(new Net.Row(Net.DIVIDER, "Restock"));
            }
            if (plan) {
                String need = standing < needs(n) && !p.isCreative() ? "Needs standing " + needs(n) + " · " : "";
                if (n.taken >= 0) {
                    boolean mine = n.taker.equals(me);
                    out.add(new Net.Row(PlanNotices.label(n.plan), (mine ? "You're on it" : "Taken by someone else") + " · "
                            + PlanNotices.work(n) + " · +1 standing", List.of(PlanNotices.icon(n.plan)),
                            mine ? "Drop" : "", mine ? "notice:drop:" + n.id : ""));
                } else {
                    long left = n.until - day;
                    out.add(new Net.Row(PlanNotices.label(n.plan), need + PlanNotices.work(n) + " · +1 standing · from the Elder · "
                            + (left <= 0 ? "last day" : left == 1 ? "1 day left" : left + " days left"),
                            List.of(PlanNotices.icon(n.plan)), "", ""));
                }
                continue;
            }
            String pay = (standing < needs(n) && !p.isCreative() ? "Needs standing " + needs(n) + " · " : "")
                    + n.pay + (n.pay == 1 ? " emerald" : " emeralds");
            if (n.kind.equals("wanted")) {
                long left = n.until - day;
                String sub = "For " + n.forWhom + " · " + pay + " · " + (left <= 0 ? "last day" : left == 1 ? "1 day left" : left + " days left")
                        + (n.given > 0 ? " · " + n.given + " of " + n.count + " brought" : "");
                out.add(new Net.Row("Wanted: " + itemName(n.item, n.count), sub, List.of(n.item + "*" + n.count), "", ""));
            } else if (n.kind.equals("mail")) {
                long left = n.until - day;
                int open = Mail.open(n);
                String when = n.taken >= 0 ? (n.taker.equals(me) ? "You're carrying them" : "Taken by someone else") + " · "
                        + (left <= 0 ? "last day" : left == 1 ? "1 day left" : left + " days left")
                        : "Collect the letters from the Elder · " + n.days + (n.days == 1 ? " day" : " days") + " to deliver";
                out.add(new Net.Row("Mail: " + open + (open == 1 ? " letter" : " letters") + " around the village",
                        (standing < needs(n) && !p.isCreative() ? "Needs standing " + needs(n) + " · " : "") + "1 emerald a letter · " + when, List.of("minecraft:paper"), "", ""));
            } else {
                String when;
                if (n.taken >= 0) {
                    long left = n.until - day;
                    String who = n.taker.equals(me) ? "You're carrying it" : "Taken by someone else";
                    when = who + " · " + (left <= 0 ? "last day" : left == 1 ? "1 day left" : left + " days left");
                } else {
                    when = "Collect the chest from the Elder · " + n.days + " days to deliver";
                }
                boolean warn = n.kind.equals("warning"), road = n.kind.equals(Surveys.KIND);
                if (warn && n.taken < 0) {
                    when = "Collect the message from the Elder · " + n.days + " days to deliver";
                }
                if (road) {
                    when = n.taken >= 0 ? when.replace("carrying it", "surveying it")
                            : "Collect the stake from the Elder · " + n.days + " days to set it";
                }
                out.add(new Net.Row(road ? "Survey a road to " + n.targetName : warn ? "Carry a message to " + n.targetName
                        : "Deliver supplies to " + n.targetName, way(n) + " · " + pay + " · " + when,
                        List.of(road ? "villages_rebuilt:surveyors_stake" : warn ? "minecraft:written_book"
                                : "villages_rebuilt:delivery_chest"), "", ""));
            }
        }
        if (out.isEmpty()) {
            out.add(new Net.Row("Nothing posted", "The village has what it needs for now. Notices go up in the morning."));
        }
        return out;
    }

    // ---------------------------------------------------------------- talk

    /** Who can take things in for the village: the Elder, the Advisor and title-holders (and for wanted goods, whoever needs them). */
    private static boolean receives(Mob mob, Notice n) {
        if (Roles.order(mob) < 100) {
            return true;
        }
        if (n != null && n.kind.equals("wanted") && !n.prof.isEmpty() && mob instanceof Villager v) {
            String pr = BuiltInRegistries.VILLAGER_PROFESSION.getKey(v.getVillagerData().getProfession()).toString();
            return java.util.Arrays.asList(n.prof.split(",")).contains(pr);
        }
        return false;
    }

    /** The talk box's notice replies for this villager: id, label, tip, icon. */
    /** The Elder's Affairs > Notices: the important notices waiting to be carried (chests, letters, messages). */
    /** The standing a notice of this kind wants: carrying to other villages more than the village's own errands. */
    static int needs(Notice n) {
        LifeSettings s = LifeSettings.get();
        return n.kind.equals("delivery") || n.kind.equals("warning") || n.kind.equals(Surveys.KIND) ? s.noticeTravelStanding
                : s.noticeStanding;
    }

    private static boolean allowed(ServerLevel level, BlockPos main, ServerPlayer p, Notice n) {
        return p.isCreative() || Crimes.villageRegard(level, main, p) >= needs(n);
    }

    /** @return how many were left out for want of standing */
    static int takeReplies(ServerLevel level, Mob mob, ServerPlayer p, List<String[]> out) {
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 96);
        BlockPos main = bell == null ? null : Crimes.main(level, bell);
        if (main == null || Elder.elderOf(mob) == null) {
            return 0;
        }
        int hidden = 0;
        for (Notice n : of(level, main)) {
            if (n.taken >= 0) {
                continue;
            }
            if ((n.kind.equals("delivery") || n.kind.equals("mail") || n.kind.equals("warning") || n.kind.equals(PlanNotices.KIND)
                    || n.kind.equals(Surveys.KIND))
                    && !allowed(level, main, p, n)) {
                hidden++;
                continue;
            }
            switch (n.kind) {
                case "delivery" -> out.add(new String[] {"notice:take:" + n.id, "Chest for " + n.targetName + " {}", "",
                        "villages_rebuilt:delivery_chest"});
                case "mail" -> out.add(new String[] {"notice:take:" + n.id, "Letters {}", "", "minecraft:paper"});
                case "warning" -> out.add(new String[] {"notice:take:" + n.id, "Message for " + n.targetName + " {}", "",
                        "minecraft:written_book"});
                case Surveys.KIND -> out.add(new String[] {"notice:take:" + n.id, "Road to " + n.targetName + " {}", "",
                        "villages_rebuilt:surveyors_stake"});
                case PlanNotices.KIND -> out.add(new String[] {"notice:take:" + n.id, PlanNotices.reply(n.plan),
                        PlanNotices.cantTake(p, n), PlanNotices.icon(n.plan)});
                default -> {
                }
            }
        }
        return hidden;
    }

    static void replies(ServerLevel level, Mob mob, ServerPlayer p, List<String[]> out) {
        if (!(mob instanceof Villager) || mob.isBaby()) {
            return;
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 96);
        BlockPos main = bell == null ? null : Crimes.main(level, bell);
        if (main != null) {
            for (Notice n : of(level, main)) {
                if (n.kind.equals("wanted") && receives(mob, n) && allowed(level, main, p, n)) {
                    Item it = item(n.item);
                    int have = it == null ? 0 : p.getInventory().countItem(it);
                    if (have > 0) {
                        int give = Math.min(have, n.count - n.given);
                        out.add(new String[] {"notice:give:" + n.id, "Bring {}", "", n.item + "*" + give});
                    }
                }
            }
        }
        // a chest or a warning meant for this village
        if (receives(mob, null)) {
            for (ItemStack s : p.getInventory().items) {
                Notice n = noticeOf(s);
                if (n != null && (n.kind.equals("delivery") && s.is(ModItems.DELIVERY_CHEST.get())
                        || n.kind.equals("warning") && s.is(Items.WRITTEN_BOOK)) && isTarget(level, mob, n)) {
                    out.add(new String[] {"notice:hand:" + n.id, "Hand Over {}", "", n.kind.equals("warning")
                            ? "minecraft:written_book" : "villages_rebuilt:delivery_chest"});
                    break;
                }
            }
        }
        // a letter for this villager
        Mail.replies(mob, p, out);
    }

    /** A notice reply chosen: what they say back. */
    static String choose(ServerPlayer p, Mob mob, String choice) {
        String[] parts = choice.split(":", 3);
        if (parts.length < 3) {
            return null;
        }
        String[] idAndMore = parts[2].split("/", 2);
        Object[] f = find(idAndMore[0]);
        if (f == null) {
            return "~That's been seen to already.";
        }
        String vk = (String) f[0];
        Notice n = (Notice) f[1];
        ServerLevel level = p.serverLevel();
        BlockPos here = Crimes.bell(level, mob.blockPosition(), 96);
        if ((parts[1].equals("give") || parts[1].equals("take")) && here != null && !allowed(level, Crimes.main(level, here), p, n)) {
            return "~Once the village knows you better, perhaps.";
        }
        return switch (parts[1]) {
            case "give" -> give(level, p, mob, vk, n);
            case "take" -> n.kind.equals(PlanNotices.KIND) ? PlanNotices.take(level, p, mob, vk, n, bellOf(level, mob))
                    : n.kind.equals(Surveys.KIND) ? Surveys.take(level, p, mob, vk, n, bellOf(level, mob))
                    : n.kind.equals("mail") ? Mail.take(level, p, mob, vk, n)
                    : n.kind.equals("warning") ? Warnings.take(level, p, mob, vk, n) : take(level, p, mob, vk, n);
            case "hand" -> n.kind.equals("warning") ? Warnings.handOver(level, p, mob, vk, n) : handOver(level, p, mob, vk, n);
            case "letter" -> idAndMore.length < 2 ? null : Mail.deliver(level, p, mob, vk, n, Integer.parseInt(idAndMore[1]));
            default -> null;
        };
    }

    /**
     * Is this villager of the village the chest is for? Their ground is that village's (at any height), or their
     * village's bell stands within reach of its middle.
     */
    static boolean isTarget(ServerLevel level, Mob mob, Notice n) {
        var st = Neighbours.villageAround(level, mob.blockPosition());
        if (st != null && st.getChunkPos().toLong() == n.targetStart) {
            return true;
        }
        BlockPos bell = bellOf(level, mob);
        if (bell == null) {
            return false;
        }
        BlockPos mid = new ChunkPos(n.targetStart).getMiddleBlockPosition(bell.getY());
        double dx = mid.getX() - bell.getX(), dz = mid.getZ() - bell.getZ();
        return dx * dx + dz * dz <= 160 * 160;
    }

    private static BlockPos bellOf(ServerLevel level, Mob mob) {
        BlockPos b = Crimes.bell(level, mob.blockPosition(), 96);
        return b == null ? null : Crimes.main(level, b);
    }

    private static String give(ServerLevel level, ServerPlayer p, Mob mob, String vk, Notice n) {
        BlockPos main = bellOf(level, mob);
        Item it = item(n.item);
        if (main == null || it == null || !Builds.vkey(level, main).equals(vk)) {
            return null;
        }
        int want = n.count - n.given, took = 0;
        var inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize() && took < want; i++) {
            ItemStack s = inv.getItem(i);
            if (s.is(it) && s.getComponentsPatch().isEmpty()) {
                int k = Math.min(want - took, s.getCount());
                s.shrink(k);
                took += k;
            }
        }
        if (took <= 0) {
            return "~You haven't any on you.";
        }
        n.given += took;
        Storehouse.put(level, main, n.item, took);
        if (n.given < n.count) {
            LifeState.save();
            return "~That helps. We still need " + itemName(n.item, n.count - n.given) + ".";
        }
        of(level, main).remove(n);
        long paid = Treasury.take(level, main, n.pay, "a notice filled (" + itemName(n.item, n.count) + ")");
        if (paid > 0) {
            give(p, new ItemStack(Items.EMERALD, (int) paid));
        }
        for (Mob m : Crimes.folk(level, main)) {
            Regard.adjust(m, p, n.regard);
        }
        LifeState.save();
        return "~That's all of it. Thank you! Here, from the village.";
    }

    static void give(ServerPlayer p, ItemStack s) {
        if (!p.getInventory().add(s)) {
            p.drop(s, false);
        }
    }

    // ---------------------------------------------------------------- the chest

    private static String take(ServerLevel level, ServerPlayer p, Mob mob, String vk, Notice n) {
        BlockPos main = bellOf(level, mob);
        if (main == null || !Builds.vkey(level, main).equals(vk) || n.taken >= 0) {
            return "~Someone's already on their way with that one.";
        }
        Random r = new Random();
        List<ItemStack> goods = new ArrayList<>();
        // what the village can spare first, then everyday goods
        Storehouse.Box sup = Storehouse.box(level, main, Storehouse.SUPPLIES);
        Map<Item, Integer> spare = new java.util.LinkedHashMap<>();
        for (int i = 0; i < sup.getContainerSize(); i++) {
            ItemStack s = sup.getItem(i);
            if (!s.isEmpty() && s.getComponentsPatch().isEmpty() && s.getMaxStackSize() > 1) {
                spare.merge(s.getItem(), s.getCount(), Integer::sum);
            }
        }
        List<Item> spareItems = new ArrayList<>(spare.keySet());
        java.util.Collections.shuffle(spareItems, r);
        int kinds = 3 + r.nextInt(3);
        for (Item it : spareItems) {
            int have = spare.get(it);
            if (goods.size() >= kinds - 1 || have < 48) {
                continue;
            }
            int n2 = Math.min(it.getDefaultMaxStackSize(), Math.max(8, have / 4));
            String id = BuiltInRegistries.ITEM.getKey(it).toString();
            int took = Storehouse.take(level, main, id, n2);
            if (took > 0) {
                goods.add(new ItemStack(it, took));
            }
        }
        List<String[]> basics = new ArrayList<>(List.of(BASICS));
        java.util.Collections.shuffle(basics, r);
        for (String[] b : basics) {
            if (goods.size() >= kinds) {
                break;
            }
            Item it = item(b[0]);
            if (it == null || goods.stream().anyMatch(g -> g.is(it))) {
                continue;
            }
            int lo = Integer.parseInt(b[1]), hi = Integer.parseInt(b[2]);
            goods.add(new ItemStack(it, Math.min(it.getDefaultMaxStackSize(), lo + r.nextInt(hi - lo + 1))));
        }
        // and filled out with what the Supplies can spare, while they run full (a chest holds 8 lots and the manifest)
        for (ItemStack extra : Overflow.packOut(level, main, 8 - goods.size())) {
            goods.add(extra);
        }
        n.packed = new ArrayList<>();
        n.listed = new ArrayList<>();
        int skim = r.nextInt(10) < 3 ? r.nextInt(goods.size()) : -1; // now and then the manifest is short, by 10-20%
        for (int i = 0; i < goods.size(); i++) {
            ItemStack g = goods.get(i);
            String id = BuiltInRegistries.ITEM.getKey(g.getItem()).toString();
            n.packed.add(id + "*" + g.getCount());
            int listed = i == skim && g.getCount() >= 2
                    ? g.getCount() - Math.max(1, (int) Math.round(g.getCount() * (0.10 + 0.10 * r.nextDouble()))) : g.getCount();
            n.listed.add(id + "*" + listed);
        }
        n.taken = today(level);
        n.until = n.taken + n.days;
        n.taker = p.getUUID().toString();
        String from = Standing.placeName(level, main);
        ItemStack chest = new ItemStack(ModItems.DELIVERY_CHEST.get());
        List<ItemStack> inside = new ArrayList<>();
        inside.add(manifest(n, from)); // the manifest travels in the chest
        inside.addAll(goods);
        chest.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(inside));
        CompoundTag t = new CompoundTag();
        t.putString("id", n.id);
        t.putString("to", n.targetName);
        t.putString("from", from);
        CompoundTag root = new CompoundTag();
        root.put(TAG, t);
        chest.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
        give(p, chest);
        LifeState.save();
        return "~Here: supplies for " + n.targetName + ", " + n.dir + " of here. The manifest's inside. Take it to their Elder within "
                + n.days + " days.";
    }

    /** Which way the target lies from the village that sent it, in degrees: 0 north, 90 east (as F3's compass reads). */
    static int bearing(Notice n) {
        BlockPos home = BlockPos.of(n.home), to = new ChunkPos(n.targetStart).getMiddleBlockPosition(0);
        double deg = Math.toDegrees(Math.atan2(to.getX() - home.getX(), home.getZ() - to.getZ()));
        return (int) Math.round((deg % 360 + 360) % 360) % 360;
    }

    /** "~1310 blocks north (bearing 352°)". */
    /**
     * For Village Voices: this village's deliveries and warnings to neighbours, with the real distance and way, so a
     * villager asked "how far is it?" doesn't make one up.
     */
    static String status(Mob mob, Player p) {
        if (!(mob.level() instanceof ServerLevel level) || !(mob instanceof AbstractVillager)) {
            return "";
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 96);
        if (bell == null) {
            return "";
        }
        String me = p.getUUID().toString(), you = p.getName().getString();
        long day = today(level);
        List<String> out = new ArrayList<>();
        if (LifeState.data.carried != null) {
            String k1 = Builds.vkey(level, bell), k2 = Builds.vkey(level, Crimes.main(level, bell));
            for (Carried c : LifeState.data.carried) {
                if (c.player.equals(me) && (c.vkey.equals(k1) || c.vkey.equals(k2)) && day - c.day <= 3) {
                    out.add(you + " recently carried " + c.what + " for this village (" + (day == c.day ? "today"
                            : day - c.day == 1 ? "yesterday" : (day - c.day) + " days ago") + "; " + c.how + "). If it"
                            + " comes up, or early in the talk, show you know about it and ask them a question about it"
                            + " (how it was received, how the road was); don't act as if you've never heard of it.");
                }
            }
        }
        for (Notice n : of(level, bell)) {
            if (!n.kind.equals("delivery") && !n.kind.equals("warning") || n.targetName.isEmpty()) {
                continue;
            }
            String what = n.kind.equals("warning") ? "a sealed message (a warning) to " + n.targetName : "a chest of supplies to " + n.targetName;
            String where = n.targetName + " is " + n.dist + " blocks " + n.dir + " of this village (exactly that; never"
                    + " guess another number)";
            if (n.taken >= 0 && n.taker.equals(me)) {
                long left = n.until - day;
                out.add(you + " is carrying this village's " + (n.kind.equals("warning") ? "warning" : "delivery") + ": "
                        + what + ". " + where + ", and " + (left <= 0 ? "today is the last day" : left == 1 ? "there's 1 day left"
                        : "there are " + left + " days left") + " to get it there.");
            } else if (n.taken < 0) {
                out.add("The village's Notices board asks someone to carry " + what + ". " + where + ".");
            }
        }
        return String.join(" ", out);
    }

    static String way(Notice n) {
        return "~" + n.dist + " blocks " + n.dir + " (bearing " + bearing(n) + "°)";
    }

    private static ItemStack manifest(Notice n, String from) {
        net.minecraft.network.chat.MutableComponent page = Component.literal("Supplies from " + from + "\nfor " + n.targetName + ",\n~"
                + n.dist + " blocks " + n.dir + "\n(bearing " + bearing(n) + "°)\nof " + from + "\n\n");
        for (int i = 0; i < n.listed.size(); i++) {
            String[] x = n.listed.get(i).split("\\*");
            int listed = Integer.parseInt(x[1]);
            int packed = i < n.packed.size() ? Integer.parseInt(n.packed.get(i).split("\\*")[1]) : listed;
            Item it = item(x[0]);
            String name = it == null ? x[0] : new ItemStack(it).getHoverName().getString();
            if (packed != listed) { // a slip of the pen, corrected (wrongly)
                page.append(Component.literal(String.valueOf(packed)).withStyle(net.minecraft.ChatFormatting.STRIKETHROUGH));
                page.append(Component.literal(" " + listed + " " + name + "\n"));
            } else {
                page.append(Component.literal(listed + " " + name + "\n"));
            }
        }
        page.append(Component.literal("\nTo be checked by their Elder."));
        String title = "Manifest";
        if (title.length() > 32) {
            title = title.substring(0, 32);
        }
        ItemStack book = new ItemStack(Items.WRITTEN_BOOK);
        book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(title), "The Elder of " + from, 0,
                List.of(Filterable.passThrough(page)), true));
        net.minecraft.ChatFormatting grey = net.minecraft.ChatFormatting.GRAY;
        book.set(DataComponents.LORE, new net.minecraft.world.item.component.ItemLore(List.of(
                Component.literal("For " + n.targetName).withStyle(st -> st.withItalic(false).withColor(net.minecraft.ChatFormatting.GOLD)),
                Component.literal(way(n) + " of " + from).withStyle(st -> st.withItalic(false).withColor(grey)))));
        return book;
    }

    /** The notice any item of a notice belongs to (a chest, a letter, a warning), if it's still up. */
    static Notice noticeOf(ItemStack s) {
        if (s.isEmpty() || !s.has(DataComponents.CUSTOM_DATA)) {
            return null;
        }
        CompoundTag t = s.get(DataComponents.CUSTOM_DATA).copyTag().getCompound(TAG);
        Object[] f = t.contains("id") ? find(t.getString("id")) : null;
        return f == null ? null : (Notice) f[1];
    }

    /** Does this item belong to a notice at all (live or not)? */
    static boolean ofANotice(ItemStack s) {
        return !s.isEmpty() && s.has(DataComponents.CUSTOM_DATA) && s.get(DataComponents.CUSTOM_DATA).copyTag().contains(TAG);
    }

    static Object[] lookup(String id) {
        return find(id);
    }

    static void drop(String vk, Notice n) {
        List<Notice> l = all().get(vk);
        if (l != null) {
            l.remove(n);
        }
    }

    static void pay(ServerPlayer p, int n) {
        if (n > 0) {
            give(p, new ItemStack(Items.EMERALD, n));
        }
    }

    static void owed(String vk, BlockPos bell, ServerPlayer p, int regard, int fine, String why) {
        owe(vk, bell, p, regard, fine, why);
    }

    /** The notice a chest belongs to, if it's still up. */
    static Notice chestNotice(ItemStack s) {
        if (!s.is(ModItems.DELIVERY_CHEST.get())) {
            return null;
        }
        CompoundTag t = s.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getCompound(TAG);
        Object[] f = t.contains("id") ? find(t.getString("id")) : null;
        return f == null ? null : (Notice) f[1];
    }

    /** A chest whose delivery is over (expired, failed, done) is gone. */
    static boolean spent(ItemStack s) {
        CompoundTag t = s.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getCompound(TAG);
        return !t.contains("id") || find(t.getString("id")) == null;
    }

    private static String handOver(ServerLevel level, ServerPlayer p, Mob mob, String vk, Notice n) {
        ItemStack chest = ItemStack.EMPTY;
        for (ItemStack s : p.getInventory().items) {
            Notice sn = chestNotice(s);
            if (sn == n) {
                chest = s;
                break;
            }
        }
        BlockPos main = bellOf(level, mob);
        if (chest.isEmpty() || main == null || !isTarget(level, mob, n)) {
            return "~That's not meant for us.";
        }
        // check it against the manifest
        Map<String, Integer> inside = new HashMap<>();
        for (ItemStack s : chest.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).nonEmptyItems()) {
            if (s.is(Items.WRITTEN_BOOK)) {
                continue;
            }
            inside.merge(BuiltInRegistries.ITEM.getKey(s.getItem()).toString(), s.getCount(), Integer::sum);
        }
        int listed = 0, missing = 0;
        for (String l : n.listed) {
            String[] x = l.split("\\*");
            int want = Integer.parseInt(x[1]);
            listed += want;
            missing += Math.max(0, want - inside.getOrDefault(x[0], 0));
        }
        double short_ = listed == 0 ? 0 : missing / (double) listed;
        // into their supplies, all of it
        for (ItemStack s : chest.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).nonEmptyItems()) {
            if (s.is(Items.WRITTEN_BOOK) && s.has(DataComponents.WRITTEN_BOOK_CONTENT)
                    && "Manifest".equals(s.get(DataComponents.WRITTEN_BOOK_CONTENT).title().raw())) {
                continue; // they keep the manifest
            }
            int left = s.getComponentsPatch().isEmpty() ? Storehouse.put(level, main, BuiltInRegistries.ITEM.getKey(s.getItem()).toString(), s.getCount())
                    : s.getCount();
            if (left > 0) {
                Storehouse.Box sup = Storehouse.box(level, main, Storehouse.SUPPLIES);
                ItemStack rest = sup.addItem(s.copyWithCount(left));
                if (!rest.isEmpty()) {
                    mob.spawnAtLocation(rest);
                }
                sup.setChanged();
            }
        }
        chest.setCount(0);
        all().get(vk).remove(n);
        BlockPos home = BlockPos.of(n.home);
        int pay = short_ > 0.30 ? 0 : (int) Math.round(n.pay * (1 - short_));
        if (pay > 0 && home != null) {
            long paid = Treasury.take(level, home, pay, "a delivery to " + n.targetName);
            if (paid > 0) {
                give(p, new ItemStack(Items.EMERALD, (int) paid));
            }
        }
        String line;
        if (missing == 0) {
            for (Mob m : Crimes.folk(level, main)) {
                Regard.adjust(m, p, 1);
            }
            owe(vk, home, p, n.regard, 0, "");
            line = "~All here, just as the manifest says. Thank you, and our thanks to " + Standing.placeName(level, home) + ".";
        } else {
            Regard.adjust(mob, p, -3);
            int fine = (int) Math.max(3, Math.round(4 + 20 * short_));
            owe(vk, home, p, -(int) Math.round(3 + 10 * short_), fine, "a light chest for " + n.targetName);
            line = short_ > 0.30 ? "~Half of this is missing. I'll be sending word to " + Standing.placeName(level, home) + ", you can be sure."
                    : "~Some of this is missing. " + Standing.placeName(level, home) + " will hear about it.";
        }
        carried(vk, p, "a chest of supplies to " + n.targetName, missing == 0 ? "it all arrived as the manifest said"
                : "some of it was missing when it got there");
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} delivered supplies to {} ({} of {} missing)", p.getName().getString(),
                n.targetName, missing, listed);
        return line;
    }

    /** What the player has coming at home (good or bad), for when they're next there. */
    private static void owe(String vk, BlockPos bell, ServerPlayer p, int regard, int fine, String why) {
        if (bell == null || regard == 0 && fine == 0) {
            return;
        }
        Due d = new Due();
        d.vkey = vk;
        d.dim = p.serverLevel().dimension().location().toString();
        d.bell = bell.asLong();
        d.player = p.getUUID().toString();
        d.regard = regard;
        d.fine = fine;
        d.why = why;
        dues().add(d);
    }

    /** Word reaches a village the player is at now: what they owe (or are owed) in regard, and any fine. */
    private static void settle(ServerLevel level, ServerPlayer p) {
        if (dues().isEmpty()) {
            return;
        }
        String me = p.getUUID().toString(), dim = level.dimension().location().toString();
        boolean any = false;
        for (var it = dues().iterator(); it.hasNext();) {
            Due d = it.next();
            if (!d.player.equals(me) || !d.dim.equals(dim)) {
                continue;
            }
            BlockPos bell = BlockPos.of(d.bell);
            if (bell.distSqr(p.blockPosition()) > 96 * 96 || !level.isLoaded(bell)) {
                continue;
            }
            List<Mob> folk = Crimes.folk(level, bell);
            if (folk.isEmpty()) {
                continue;
            }
            for (Mob m : folk) {
                Regard.adjust(m, p, d.regard);
            }
            if (d.fine > 0) {
                Crimes.add(level, bell, p, d.fine, d.why, false, false);
                p.sendSystemMessage(Msg.of("Word has reached " + Msg.g(Standing.placeName(level, bell)) + " about " + d.why
                        + ": a fine of " + d.fine + (d.fine == 1 ? " emerald." : " emeralds.")));
            }
            it.remove();
            any = true;
        }
        if (any) {
            LifeState.save();
        }
    }

    // ---------------------------------------------------------------- the chest's own life

    /**
     * A player carrying a chest who reaches the village it's for, and finds nobody there (no bell: it's ruins, or the
     * world never built it): the delivery's called off, no fault of theirs, with half the pay for the walk. That place
     * isn't offered again.
     */
    /** The whole place around a village's start is loaded and running (not just the chunk the player's reached). */
    private static boolean settled(ServerLevel level, BlockPos mid) {
        for (int ox = -64; ox <= 64; ox += 32) {
            for (int oz = -64; oz <= 64; oz += 32) {
                if (!level.hasChunkAt(mid.offset(ox, 0, oz))) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * A bell anywhere about (anyone's): a village with a bell has an Elder to take a chest. Some modded villages are
     * built without one (CTOV's mountain villages can be): people, but nobody to hand it to.
     */
    private static boolean belled(ServerLevel level, BlockPos mid) {
        return Crimes.bell(level, mid, 128) != null || level.getPoiManager().findClosest(
                h -> h.is(net.minecraft.world.entity.ai.village.poi.PoiTypes.MEETING), mid, 128,
                net.minecraft.world.entity.ai.village.poi.PoiManager.Occupancy.ANY).isPresent();
    }

    /** Villagers about (wandering traders aside). */
    private static boolean peopled(ServerLevel level, BlockPos mid) {
        return !level.getEntitiesOfClass(net.minecraft.world.entity.npc.AbstractVillager.class,
                new net.minecraft.world.phys.AABB(mid).inflate(112, 128, 112), v -> !(v instanceof net.minecraft.world.entity.npc.WanderingTrader))
                .isEmpty();
    }

    /** A place once taken for empty that turns out to have a bell when someone stands in it is offered again. */
    private static void recheckEmpty(ServerLevel level, ServerPlayer p) {
        if (LifeState.data.emptyVillageStarts == null || LifeState.data.emptyVillageStarts.isEmpty()) {
            return;
        }
        ChunkPos start = Neighbours.startAt(level, p.blockPosition());
        if (start != null && Neighbours.isEmpty(level, start) && belled(level, p.blockPosition())) {
            Neighbours.unmarkEmpty(level, start);
        }
    }

    /** Letters and warnings whose notice is over (done, failed or out of time) are gone. */
    private static void callBack(ServerPlayer p) {
        var inv = p.getInventory();
        boolean any = false;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (!s.is(ModItems.DELIVERY_CHEST.get()) && ofANotice(s) && noticeOf(s) == null) {
                inv.setItem(i, ItemStack.EMPTY);
                any = true;
            }
        }
        if (any) {
            p.sendSystemMessage(Msg.of("The time for some of your errands has run out, and what you were carrying has been called back."));
        }
    }

    private static void arrived(ServerLevel level, ServerPlayer p) {
        for (ItemStack s : p.getInventory().items) {
            Notice n = noticeOf(s);
            if (n == null || !(n.kind.equals("delivery") && s.is(ModItems.DELIVERY_CHEST.get())
                    || n.kind.equals("warning") && s.is(Items.WRITTEN_BOOK))) {
                continue;
            }
            ChunkPos start = new ChunkPos(n.targetStart);
            BlockPos mid = start.getMiddleBlockPosition(p.getBlockY());
            double dx = mid.getX() - p.getX(), dz = mid.getZ() - p.getZ();
            if (dx * dx + dz * dz > 40 * 40 || !settled(level, mid) || belled(level, mid)) {
                n.emptyChecks = 0;
                continue;
            }
            if (++n.emptyChecks < 4) {
                continue; // look again: a good 15 seconds of finding nobody before it's called off
            }
            Neighbours.markEmpty(level, start);
            Object[] f = find(n.id);
            if (f != null) {
                all().get((String) f[0]).remove(n);
            }
            s.setCount(0);
            BlockPos home = BlockPos.of(n.home);
            long paid = Treasury.take(level, home, Math.max(1, n.pay / 2), "a delivery called off (" + n.targetName + " is empty)");
            if (paid > 0) {
                give(p, new ItemStack(Items.EMERALD, (int) paid));
            }
            boolean folk = peopled(level, mid);
            p.sendSystemMessage(Msg.of((folk ? Msg.g(n.targetName) + " has no bell, and no Elder to take the chest"
                    : "Nobody lives at " + Msg.g(n.targetName)) + ": the delivery is called off, no fault of yours."
                    + (paid > 0 ? " " + Msg.g(Standing.placeName(level, home)) + " pays " + paid + (paid == 1 ? " emerald" : " emeralds")
                    + " for the walk." : "")));
            VillagesRebuilt.LOG.info("[villages_rebuilt] Delivery to {} called off: {}", n.targetName, folk ? "no bell" : "nobody there");
            LifeState.save();
            return;
        }
    }

    /** Opens the chest in hand as a 3x3 (the dispenser's screen). */
    static void open(ServerPlayer p, InteractionHand hand) {
        open(p, hand == InteractionHand.MAIN_HAND ? p.getInventory().selected : Inventory.SLOT_OFFHAND);
    }

    /** Opens the chest in this slot of the player's inventory. */
    static void open(ServerPlayer p, int invSlot) {
        ItemStack st = p.getInventory().getItem(invSlot);
        if (!st.is(ModItems.DELIVERY_CHEST.get())) {
            return;
        }
        SimpleContainer c = new SimpleContainer(9) {
            @Override
            public void setChanged() {
                super.setChanged();
                st.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(getItems()));
            }
        };
        st.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).copyInto(c.getItems());
        p.openMenu(new SimpleMenuProvider((id, inv, pl) -> new DeliveryChestMenu(id, inv, c, st, invSlot), st.getHoverName()),
                buf -> buf.writeVarInt(invSlot));
    }

    /** A chest lying on the ground that's burned, blown up, or left to rot: the delivery fails. */
    static void onLeave(net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent e) {
        if (e.getLevel().isClientSide() || !(e.getEntity() instanceof ItemEntity ie)) {
            return;
        }
        ItemStack s = ie.getItem();
        if (s.isEmpty() || !(s.is(ModItems.DELIVERY_CHEST.get()) || s.is(Items.WRITTEN_BOOK)) || !ofANotice(s)) {
            return; // picked up (the stack goes empty), or not a chest or warning (a lost letter just never arrives)
        }
        Entity.RemovalReason why = ie.getRemovalReason();
        if (why != Entity.RemovalReason.KILLED && why != Entity.RemovalReason.DISCARDED) {
            return; // unloaded with its chunk: still there
        }
        CompoundTag t = s.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getCompound(TAG);
        Object[] f = t.contains("id") ? find(t.getString("id")) : null;
        if (f == null) {
            return;
        }
        Notice n = (Notice) f[1];
        all().get((String) f[0]).remove(n);
        LifeState.save();
        if (e.getLevel() instanceof ServerLevel level && !n.taker.isEmpty()) {
            ServerPlayer p = level.getServer().getPlayerList().getPlayer(java.util.UUID.fromString(n.taker));
            if (p != null) {
                p.sendSystemMessage(Msg.of((n.kind.equals("mail") ? "The village's letters are lost"
                        : n.kind.equals("warning") ? "The warning for " + Msg.g(n.targetName) + " is lost"
                        : "The supplies for " + Msg.g(n.targetName) + " are lost") + ": the errand has failed."));
            }
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] A delivery chest for {} was destroyed", n.targetName);
    }

    /** The Delivery Chest: opens as a 3x3; is gone once its delivery is over. */
    static final class ChestItem extends Item {
        ChestItem(Item.Properties p) {
            super(p);
        }

        @Override
        public net.minecraft.world.InteractionResultHolder<ItemStack> use(net.minecraft.world.level.Level level, Player p, InteractionHand hand) {
            ItemStack st = p.getItemInHand(hand);
            if (p instanceof ServerPlayer sp) {
                open(sp, hand);
            }
            return net.minecraft.world.InteractionResultHolder.sidedSuccess(st, level.isClientSide());
        }

        /** Right-click it where it lies in your inventory (empty-handed) to open it, as a bundle opens. */
        @Override
        public boolean overrideOtherStackedOnMe(ItemStack st, ItemStack other, net.minecraft.world.inventory.Slot slot,
                net.minecraft.world.inventory.ClickAction action, Player p, net.minecraft.world.entity.SlotAccess carried) {
            if (action != net.minecraft.world.inventory.ClickAction.SECONDARY || !other.isEmpty() || !(slot.container instanceof Inventory)) {
                return false;
            }
            if (p instanceof ServerPlayer sp) {
                int i = slot.getContainerSlot();
                sp.server.execute(() -> open(sp, i)); // after this click is done with
            }
            return true;
        }

        @Override
        public void inventoryTick(ItemStack st, net.minecraft.world.level.Level level, Entity who, int slot, boolean selected) {
            if (!level.isClientSide() && level.getGameTime() % 40 == 7 && spent(st)) {
                boolean empty = !st.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).nonEmptyItems().iterator().hasNext();
                st.setCount(0);
                if (who instanceof ServerPlayer sp && !empty) {
                    sp.sendSystemMessage(Msg.of("The delivery chest's time ran out, and it's been called back."));
                }
            }
        }

        @Override
        public void appendHoverText(ItemStack st, Item.TooltipContext ctx, List<Component> lines, net.minecraft.world.item.TooltipFlag flag) {
            CompoundTag t = st.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getCompound(TAG);
            if (t.getBoolean("mail")) {
                lines.add(Component.literal("Letters for folk in " + t.getString("from")).withStyle(net.minecraft.ChatFormatting.GRAY));
            } else if (t.contains("to")) {
                lines.add(Component.literal("From " + t.getString("from") + " to " + t.getString("to"))
                        .withStyle(net.minecraft.ChatFormatting.GRAY));
            }
        }
    }
}
