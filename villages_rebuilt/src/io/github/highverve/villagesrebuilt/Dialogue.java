package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/**
 * Talking with a villager or guard face to face: a line from them and a few replies to pick from, beside them on
 * screen. Right-click opens it (sneak + right-click with an empty hand too, for when another mod takes the plain
 * click; or the Talk key while looking at them). Trading is one of the replies. The lines and what each reply does
 * live here, on the server; the screen only shows them. A line starting with "~" may open with the speaker's own
 * catch-word (Village Voices supplies those, client side).
 */
final class Dialogue {
    /** How far the player may get before the talk ends (they walked off, or were knocked away). */
    private static final double REACH = 6.0;

    /** One talk: who with, and the page it's on. */
    private record Talk(UUID mob, String page) {
    }

    /** Player -> their talk. */
    private static final Map<UUID, Talk> OPEN = new ConcurrentHashMap<>();

    private Dialogue() {
    }

    static void init() {
        Net.on("talk", (p, choice, text, toggled) -> choose(p, choice));
        Net.on("talkhold", (p, choice, text, toggled) -> {
            Talk t = OPEN.get(p.getUUID()); // still typing, or waiting on an answer: they stay put
            if (t != null) {
                Holds.hold(p.server, t.mob(), p.getUUID(), 20 * 60 * 10);
            }
        });
        Net.on("talkopen", (p, choice, text, toggled) -> {
            try {
                if (p.level().getEntity(Integer.parseInt(choice)) instanceof Mob m && m.distanceToSqr(p) < REACH * REACH) {
                    tryOpen(p, m);
                }
            } catch (NumberFormatException ignored) {
            }
        });
    }

    /** Someone the player can talk with: a villager (children too), a guard, or a wandering trader. */
    static boolean speaks(Entity e) {
        return e instanceof Villager || e instanceof WanderingTrader || GuardCompat.isGuard(e) && e instanceof Mob m && !m.isBaby();
    }

    private static boolean child(Mob mob) {
        return mob instanceof Villager v && v.isBaby();
    }

    /** Right-click: opens the talk, in place of the trades. Runs after everything else that uses the click. */
    static void onInteract(PlayerInteractEvent.EntityInteract e) {
        if (e.isCanceled() || e.getLevel().isClientSide() || e.getHand() != InteractionHand.MAIN_HAND
                || !(e.getEntity() instanceof ServerPlayer p) || !(e.getTarget() instanceof Mob mob) || !speaks(mob)) {
            return;
        }
        ItemStack held = p.getMainHandItem();
        if (p.isShiftKeyDown()) {
            // sneaking with something in hand gives it; a guard's own screen is sneak + right-click
            if (!held.isEmpty() || GuardCompat.isGuard(mob)) {
                return;
            }
        } else if (held.is(Items.NAME_TAG) || held.is(Items.LEAD) || held.getItem() instanceof SpawnEggItem) {
            return;
        }
        if (tryOpen(p, mob)) {
            e.setCanceled(true);
            e.setCancellationResult(InteractionResult.SUCCESS);
        }
    }

    /** Opens a talk with this mob, if they can talk now. False leaves the click to Minecraft. */
    static boolean tryOpen(ServerPlayer p, Mob mob) {
        if (!mob.isAlive() || mob.isSleeping() || !speaks(mob)
                || mob instanceof Villager v && v.getTradingPlayer() != null && v.getTradingPlayer() != p) {
            return false;
        }
        for (Map.Entry<UUID, Talk> en : OPEN.entrySet()) {
            if (en.getValue().mob().equals(mob.getUUID()) && !en.getKey().equals(p.getUUID())) {
                Entity other = p.serverLevel().getEntity(en.getKey());
                Net.say(p, mob, "~One moment, I'm talking with " + (other == null ? "someone" : other.getName().getString()) + ".");
                return true;
            }
        }
        close(p, null); // a talk with someone else ends
        OPEN.put(p.getUUID(), new Talk(mob.getUUID(), "main"));
        Holds.hold(p.server, mob.getUUID(), p.getUUID(), 20 * 60 * 10);
        show(p, mob, "main");
        return true;
    }

    // ---------------------------------------------------------------- pages

    private static void show(ServerPlayer p, Mob mob, String page) {
        show(p, mob, page, null);
    }

    /**
     * Shows a page. {@code say} replaces the main page's greeting (what they say to a reply). A line starting with "^"
     * is a reaction Village Voices may voice instead: the box waits for it, and falls back to this line.
     */
    private static void show(ServerPlayer p, Mob mob, String page, String say) {
        ServerLevel level = p.serverLevel();
        if (mob instanceof WanderingTrader wt) {
            Traders.meet(wt, p);
        }
        BlockPos at = mob.blockPosition();
        int regard = Regard.get(mob, p);
        List<String[]> replies = new ArrayList<>(); // id, label, tip (empty = can pick it)
        String line;
        if (page.equals("fine")) {
            int fine = Crimes.owed(level, at, p);
            line = fine > 0 ? "That's " + fine + (fine == 1 ? " emerald" : " emeralds") + ". How will you settle it?"
                    : "You owe us nothing now.";
            if (fine > 0) {
                int have = p.getInventory().countItem(Items.EMERALD);
                replies.add(new String[] {"pay", "Pay {}", have >= fine ? "" : "You have " + have + " on you",
                        icon(new ItemStack(Items.EMERALD), fine)});
                replies.add(new String[] {"service", "Community Service", ""});
                replies.add(new String[] {"jail", "Jail Time", ""});
            }
            replies.add(new String[] {"back", "Back", ""});
        } else if (page.equals("play")) {
            line = pick("~What do you want to play?", "~Ooh! What game?", "~Yay! Pick one!");
            replies.add(new String[] {"hide", "Hide & Seek", ""});
            replies.add(new String[] {"riddle", "Riddle", ""}); // asked in words: the screen drops it without Village Voices
            replies.add(new String[] {"back", "Back", ""});
        } else if (page.equals("gift")) {
            // emeralds: how many (the screen steps the count, from 1 up to what's in hand)
            int have = p.getMainHandItem().is(Items.EMERALD) ? p.getMainHandItem().getCount() : 0;
            int loan = Loans.owed(mob, p);
            line = loan > 0 ? "(Your loan of " + loan + " is paid from these first.)" : ""; // the count says enough
            if (have > 0) {
                replies.add(new String[] {"giftn:" + have, "Give {}", "", icon(new ItemStack(Items.EMERALD), 1)});
            }
            replies.add(new String[] {"back", "Back", ""});
        } else if (child(mob)) {
            line = greeting(mob, regard, p);
            replies.add(new String[] {"play", "Play", ""});
        } else if (mob instanceof WanderingTrader) {
            line = greeting(mob, regard, p);
            replies.add(new String[] {"trade", "Trade", ""});
            if (TraderSets.travels(mob) != null) {
                replies.add(new String[] {"travels", "Travels", ""});
            }
        } else if (page.equals("affairs")) {
            line = pick("~What village matter is it?", "~The village's business, then. Go on.", "~Yes? What needs settling?");
            affairs(level, mob, p, replies);
            replies.add(new String[] {"back", "Back", ""});
        } else if (page.equals("houses")) {
            line = houses(level, mob, p, replies);
            replies.add(new String[] {"affairs", "Back", ""});
        } else if (page.equals("notices")) {
            line = pick("~Here's what needs doing. Which will you take?", "~Errands and work for the village. Any of these?",
                    "~Word to carry, and work about the place. Take your pick.");
            int hidden = Notices.takeReplies(level, mob, p, replies);
            if (replies.isEmpty()) {
                line = hidden > 0 ? pick("~Those go with folk we know well. Once the village thinks better of you, they're yours to carry.",
                        "~I'd sooner send someone the village knows better. In time, perhaps.")
                        : "~That's all been taken, for now.";
            }
            replies.add(new String[] {"affairs", "Back", ""});
        } else if (page.equals("build")) {
            line = build(level, mob, p, replies);
            replies.add(new String[] {"affairs", "Back", ""});
        } else if (page.equals("wares")) {
            line = Wares.page(level, bellOf(level, mob), p, replies);
            replies.add(new String[] {"affairs", "Back", ""});
        } else if (page.equals("svc")) {
            line = Services.page(level, mob, p, replies);
            replies.add(new String[] {"back", "Back", ""});
        } else if (page.equals("svcname")) {
            line = pick("~What shall I call it?", "~And what name shall it bear?");
            replies.add(new String[] {"svc:back|name", "Back", ""}); // the screen: the line names it, typed
        } else if (page.equals("svcbook")) {
            line = pick("~What would you like to read about?", "~A book on what, then?");
            replies.add(new String[] {"svc:back|book", "Back", ""}); // the screen: the line asks for it, typed
        } else if (page.equals("vint")) {
            // today's vote: the matters on it, each to ask them about
            line = pick("~Which matter?", "~The vote? What about it?", "~Which one do you mean?");
            List<Votes.Due> due = Votes.todays(level, bellOf(level, mob));
            for (int i = 0; i < due.size() && i < 8; i++) {
                replies.add(new String[] {"vint:i:" + i, due.get(i).it().label, ""});
            }
            replies.add(new String[] {"back", "Back", ""});
        } else if (page.startsWith("vint:")) {
            // how they mean to vote on one, with the bar of where they lean, and room to argue it
            int n = Integer.parseInt(page.substring(5));
            BlockPos bell = bellOf(level, mob);
            Object[] in = Votes.intention(level, bell, mob, n);
            if (in == null) {
                show(p, mob, "vint", say);
                return;
            }
            line = "~" + in[0];
            if (say != null) {
                line = say + " " + in[0];
                say = null;
            }
            List<Votes.Due> due = Votes.todays(level, bell);
            boolean open = due.get(n).it().result.isEmpty();
            if (open) {
                replies.add(new String[] {"vint:argue", "Argue", Votes.argued(level, bell, mob, p, n) ? "You've made your case" : ""});
            }
            // the issue and the facts ride on Back, for the client to hand the model with an argument
            replies.add(new String[] {"vint:back|" + due.get(n).it().label.replace('|', '/') + "|" + Votes.facts(level, bell, mob, n),
                    "Back", ""});
            OPEN.put(p.getUUID(), new Talk(mob.getUUID(), page));
            Net.talk(p, mob, line, replies, (Integer) in[1]); // here "regard" is the notch on the bar
            return;
        } else {
            boolean guard = GuardCompat.isGuard(mob);
            int fine = guard ? Crimes.owed(level, at, p) : 0;
            BlockPos tb = guard ? bellOf(level, mob) : null;
            if (tb != null && Closed.trespassing(p, Builds.vkey(level, tb))) {
                OPEN.put(p.getUUID(), new Talk(mob.getUUID(), "toll:" + Builds.vkey(level, tb)));
                Net.talk(p, mob, Closed.line(Standing.placeName(level, tb)), Closed.replies(), 0); // closed: no talk but this
                return;
            }
            if (fine > 0) {
                line = pick("~You owe this village " + fine + (fine == 1 ? " emerald" : " emeralds") + ". Well?",
                        "~About that fine of yours. " + fine + (fine == 1 ? " emerald" : " emeralds") + ".");
                replies.add(new String[] {"fine", "Fine {}", "", icon(new ItemStack(Items.EMERALD), fine)});
            } else if ((guard || Elder.elderOf(mob) != null) && Repairs.owed(level, at, p) > 0) {
                int bill = Repairs.owed(level, at, p);
                line = pick("~There's the matter of the repairs. " + bill + (bill == 1 ? " emerald" : " emeralds") + ".",
                        "~You owe for the damage you did. " + bill + (bill == 1 ? " emerald" : " emeralds") + ".");
                replies.add(new String[] {"bill", "Bill {}", p.getInventory().countItem(Items.EMERALD) > 0 ? ""
                        : "You have no emeralds", icon(new ItemStack(Items.EMERALD), bill)});
            } else if ((guard || Elder.elderOf(mob) != null) && Tolls.owes(level, bellOf(level, mob), p)) {
                line = Tolls.line(Tolls.toll(level, bellOf(level, mob)), Standing.placeName(level, bellOf(level, mob)));
                OPEN.put(p.getUUID(), new Talk(mob.getUUID(), "toll:" + Builds.vkey(level, bellOf(level, mob))));
                Net.talk(p, mob, line, Tolls.replies(Tolls.toll(level, bellOf(level, mob)), p), 0);
                return;
            } else {
                line = greeting(mob, regard, p);
            }
            ItemStack held = p.getMainHandItem();
            // their lost item, if you've found it
            ItemStack found = Lost.carriedFor(p, mob);
            if (!found.isEmpty()) {
                replies.add(new String[] {"lostback", "Return {}", "", icon(found, 1)});
            }
            // what they need: hand it over if you have some, or ask
            String[] want = Requests.wanted(mob, p);
            if (want != null) {
                int left = Integer.parseInt(want[1]), have = Integer.parseInt(want[2]);
                if (have > 0) {
                    replies.add(new String[] {"request", have >= left ? "Deliver {}" : "Deliver {} of " + left, "",
                            want[3] + "*" + Math.min(have, left)});
                } else {
                    replies.add(new String[] {"needs", "Request {}", "", want[3] + "*" + left});
                }
            }
            // an Ominous Bottle: the Elder buys it, and it's never seen again
            boolean bottle = held.is(Items.OMINOUS_BOTTLE) && Elder.elderOf(mob) != null && mob instanceof Villager;
            if (bottle) {
                replies.add(new String[] {"bottle", "Sell {}", "", icon(held, 1)});
            }
            // a gift of what's in hand
            if (mob instanceof AbstractVillager && LifeSettings.get().gifts && !held.isEmpty() && held != found && !bottle
                    && !held.is(ModItems.DELIVERY_CHEST.get()) && Notices.noticeOf(held) == null) { // a notice's chest or letter isn't a gift
                replies.add(new String[] {"gift", "Gift {}", "", icon(held, held.getCount())});
            }
            String[] lost = found.isEmpty() ? Lost.lostBy(mob) : null;
            if (lost != null) {
                replies.add(new String[] {"lost", "Lost {}", "", lost[2]});
            }
            Notices.replies(level, mob, p, replies);
            if (!Services.offers(mob).isEmpty()) {
                replies.add(new String[] {"services", "Services", ""});
            }
            if (Votes.talksVote(level, bellOf(level, mob), mob)) {
                replies.add(new String[] {"vint", "Vote", ""});
            }
            if (Elder.elderOf(mob) != null && mob instanceof Villager) {
                replies.add(new String[] {"affairs", "Affairs", ""});
            }
            if (trades(mob)) {
                replies.add(new String[] {"trade", "Trade", ""});
            }
        }
        if (say != null) {
            line = say;
        }
        if (!replies.stream().anyMatch(rp -> rp[0].equals("back") || rp[0].startsWith("vint:back") || rp[0].startsWith("svc:back")
                || rp[0].equals("affairs") && rp[1].equals("Back"))) {
            replies.add(new String[] {"bye", "Leave", ""}); // the main page only: sub-pages have Back
        }
        OPEN.put(p.getUUID(), new Talk(mob.getUUID(), page));
        Net.talk(p, mob, line, replies, regard);
    }

    // ---------------------------------------------------------------- a vote at the bell

    /** Is this player's box showing this vote? */
    static boolean atVote(ServerPlayer p, String vk) {
        Talk t = OPEN.get(p.getUUID());
        return t != null && t.page().equals("vote:" + vk);
    }

    /**
     * Shows the vote in the player's box, beside {@code anchor} (or whoever it's already beside). {@code auto}: it
     * opened by itself as an item was read (the client may hold it back, and turns the view to the speaker).
     */
    static void showVote(ServerPlayer p, Mob anchor, String vk, boolean auto) {
        Object[] pg = Votes.page(p.serverLevel(), p, vk);
        if (pg == null) {
            return;
        }
        Talk t = OPEN.get(p.getUUID());
        Mob m = anchor;
        if (t != null && t.page().equals("vote:" + vk) && p.serverLevel().getEntity(t.mob()) instanceof Mob had && had.isAlive()) {
            m = had; // the box stays beside whoever it opened beside
        } else if (t != null) {
            close(p, null); // a talk with someone else gives way to the vote
        }
        OPEN.put(p.getUUID(), new Talk(m.getUUID(), "vote:" + vk));
        @SuppressWarnings("unchecked")
        List<String[]> replies = (List<String[]>) pg[1];
        Net.talk(p, m, (String) pg[0], replies, auto ? 1 : 0); // on a vote page, "regard" says it opened by itself
    }

    /** The toll: a guard (or the elder) asks for it, the box opening by itself. */
    static void showToll(ServerPlayer p, Mob asker, String vk, String line, List<String[]> replies, boolean auto) {
        Talk t = OPEN.get(p.getUUID());
        if (t != null) {
            close(p, null);
        }
        OPEN.put(p.getUUID(), new Talk(asker.getUUID(), "toll:" + vk));
        Net.talk(p, asker, line, replies, auto ? 1 : 0);
    }

    /** The jail: the guard reading the fines asks for an answer, the box opening by itself. */
    static void showJail(ServerPlayer p, Mob guard, String line, List<String[]> replies) {
        if (OPEN.get(p.getUUID()) != null) {
            close(p, null);
        }
        OPEN.put(p.getUUID(), new Talk(guard.getUUID(), "jail"));
        Net.talk(p, guard, line, replies, 1);
    }

    /** The vote is over: its last outcome stays in the boxes still open on it, with only Leave. */
    static void voteOver(ServerLevel level, String vk, String line) {
        for (Map.Entry<UUID, Talk> en : OPEN.entrySet()) {
            if (!en.getValue().page().equals("vote:" + vk)) {
                continue;
            }
            ServerPlayer p = level.getServer().getPlayerList().getPlayer(en.getKey());
            if (p != null && level.getEntity(en.getValue().mob()) instanceof Mob m) {
                en.setValue(new Talk(m.getUUID(), "voteover"));
                List<String[]> replies = new ArrayList<>();
                replies.add(new String[] {"vote:leave", "Leave", ""});
                Net.talk(p, m, line, replies, 0);
            }
        }
    }

    // ---------------------------------------------------------------- the Elder's affairs

    private static BlockPos bellOf(ServerLevel level, Mob mob) {
        BlockPos b = Crimes.bell(level, mob.blockPosition(), 96);
        return b == null ? null : Crimes.main(level, b);
    }

    /** The Elder's matters: houses, a commission, the village's threat, the news, keys to sell, and history on Founders' Day. */
    private static void affairs(ServerLevel level, Mob mob, ServerPlayer p, List<String[]> replies) {
        LifeSettings s = LifeSettings.get();
        BlockPos bell = bellOf(level, mob);
        if (s.houseMarket && bell != null) {
            replies.add(new String[] {"houses", "Houses {}", "", "minecraft:red_bed"});
        }
        if (s.commissions) {
            replies.add(new String[] {"build", "Commission {}", "", "villages_rebuilt:builders_stake"});
        }
        if (Wares.any(level, bell)) {
            replies.add(new String[] {"wares", "Wares {}", "", "villages_rebuilt:village_hammer"});
        }
        if (bell != null && !Rentals.resident(level, bell, p)) {
            int price = Rentals.price();
            replies.add(new String[] {"rentbed", "Rent a Bed {}", "", price > 0 ? icon(new ItemStack(Items.EMERALD), price) : "minecraft:red_bed"});
        }
        List<String[]> carry = new ArrayList<>();
        if (Notices.takeReplies(level, mob, p, carry) > 0 || !carry.isEmpty()) {
            replies.add(new String[] {"notices", "Notices {}", "", "minecraft:paper"});
        }
        String[] threat = bell == null ? null : Threats.request(level, bell);
        if (threat != null) {
            replies.add(new String[] {"threat", "Threat {}", "", threat[2]});
        }
        if (bell != null) {
            replies.add(new String[] {"news", "News", ""});
        }
        if (s.charters && bell != null) {
            int price = Math.max(1, s.charterPrice);
            Settlements.Order o = LifeState.data.charterOrders.get(p.getUUID().toString());
            int owe = price - (o == null ? 0 : o.paid), have = p.getInventory().countItem(Items.EMERALD);
            int standing = Crimes.villageRegard(level, bell, p);
            String tip = standing < s.charterStanding ? "Needs Standing " + s.charterStanding + " here (you have " + standing + ")"
                    : have < owe ? "You have " + have + " of " + owe + " emeralds" : "";
            replies.add(new String[] {"charter", "Found Village {}", tip, icon(new ItemStack(Items.EMERALD), owe)});
        }
        ItemStack key = heldKey(p);
        if (!key.isEmpty()) {
            replies.add(new String[] {"sellkey", "Sell {}", "", icon(key, 1)});
        }
        if (bell != null && Calendar.FOUNDERS.equals(Calendar.today(level))) {
            replies.add(new String[] {"history", "History", ""});
        }
    }

    private static ItemStack heldKey(ServerPlayer p) {
        for (ItemStack st : p.getInventory().items) {
            if (Keys.kindOf(st) != null) {
                return st;
            }
        }
        return ItemStack.EMPTY;
    }

    /** Emeralds already paid toward this player's open commission or purchase. */
    private static int paidSoFar(ServerPlayer p) {
        Builds.Commission c = LifeState.data.commissions.get(p.getUUID().toString());
        return c == null || c.paid >= c.price ? 0 : c.paid;
    }

    private static String cap(String size) {
        return Character.toUpperCase(size.charAt(0)) + size.substring(1);
    }

    /** Can they afford it and are they known well enough? The reply's tip ("" when it can be picked). */
    private static String canBuy(ServerLevel level, BlockPos bell, ServerPlayer p, int price) {
        int standing = Crimes.villageRegard(level, bell, p), need = LifeSettings.get().houseStanding;
        if (standing < need) {
            return "Needs Standing " + need + " here (you have " + standing + ")";
        }
        int have = p.getInventory().countItem(Items.EMERALD), owe = price - paidSoFar(p);
        return have >= owe ? "" : "You have " + have + " of " + owe + " emeralds";
    }

    /** Houses standing empty, by size, and selling back the one you own. */
    private static String houses(ServerLevel level, Mob mob, ServerPlayer p, List<String[]> replies) {
        BlockPos bell = bellOf(level, mob);
        if (bell == null) {
            return "~We've no houses to speak of.";
        }
        Map<String, Integer> sizes = new java.util.LinkedHashMap<>();
        for (String sz : List.of("small", "medium", "large")) {
            sizes.put(sz, 0);
        }
        List<Houses.House> sale = Houses.forSale(level, bell);
        for (Houses.House h : sale) {
            sizes.merge(h.size(), 1, Integer::sum);
        }
        for (Map.Entry<String, Integer> en : sizes.entrySet()) {
            if (en.getValue() > 0) {
                int price = Builds.price(en.getKey());
                replies.add(new String[] {"buy:" + en.getKey(), cap(en.getKey()) + " House {}", canBuy(level, bell, p, price),
                        icon(new ItemStack(Items.EMERALD), price)});
            }
        }
        String owned = Houses.ownedSize(level, bell, p);
        if (owned != null) {
            replies.add(new String[] {"sellhouse", "Sell House {}", "",
                    icon(new ItemStack(Items.EMERALD), Houses.salePrice(level, bell, p, owned))});
        }
        if (sale.isEmpty()) {
            return owned != null ? "~No other house stands empty. Yours, I'd buy back." : "~No house stands empty right now.";
        }
        return sale.size() == 1 ? "~One house stands empty. It could be yours." : "~" + sale.size()
                + " houses stand empty. Which size?";
    }

    /** A house built to order: the sizes and prices, and the stake again if one's still to be set. */
    private static String build(ServerLevel level, Mob mob, ServerPlayer p, List<String[]> replies) {
        BlockPos bell = bellOf(level, mob);
        BlockPos at = bell == null ? mob.blockPosition() : bell;
        Builds.Commission c = LifeState.data.commissions.get(p.getUUID().toString());
        boolean stake = c != null && c.paid >= c.price && c.house == null || bell != null && Houses.rewardStakeOut(level, bell, p);
        for (String sz : List.of("small", "medium", "large")) {
            int price = Builds.price(sz);
            replies.add(new String[] {"order:" + sz, cap(sz) + " House {}", canBuy(level, at, p, price),
                    icon(new ItemStack(Items.EMERALD), price)});
        }
        if (stake) {
            replies.add(new String[] {"stake", "Stake {}", "", "villages_rebuilt:builders_stake"});
        }
        if (c != null && c.paid < c.price && c.paid > 0) {
            return "~You've paid " + c.paid + " toward a " + c.size + " house. The rest when you're ready.";
        }
        return pick("~The builders can raise you a house, wherever you set the stake. What size?",
                "~A house of your own, built to order? Pick a size.");
    }

    /** Pays from the player's emeralds toward their open purchase or commission, until it's paid or they run out. */
    private static void payUp(Mob mob, ServerPlayer p) {
        for (ItemStack st : p.getInventory().items) {
            Builds.Commission c = LifeState.data.commissions.get(p.getUUID().toString());
            if (c == null || c.paid >= c.price) {
                return;
            }
            if (st.is(Items.EMERALD)) {
                Builds.pay(mob, p, st);
            }
        }
    }

    /** An icon for a reply: the item's id, with how many when more than one. */
    /** Gifts fine enough to win a villager over on a vote day. */
    private static boolean fine(net.minecraft.world.item.Item i) {
        return i == Items.EMERALD || i == Items.EMERALD_BLOCK || i == Items.GOLD_NUGGET || i == Items.GOLD_INGOT
                || i == Items.GOLD_BLOCK || i == Items.DIAMOND || i == Items.AMETHYST_SHARD || i == Items.CAKE
                || i == Items.GOLDEN_APPLE || i == Items.ENCHANTED_GOLDEN_APPLE || i == Items.GOLDEN_CARROT
                || i == Items.HONEY_BOTTLE;
    }

    static String icon(ItemStack s, int count) {
        String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
        return count > 1 || count == 0 ? id + "*" + count : id; // (*0: a price waived, drawn with a 0)
    }

    /** Has goods to trade: a villager with a trade, the Elder with the village's tools, or a wandering trader. */
    private static boolean trades(Mob mob) {
        if (mob instanceof WanderingTrader w) {
            return !w.getOffers().isEmpty();
        }
        if (!(mob instanceof Villager v)) {
            return false;
        }
        Wares.strip(v); // the Elder's wares are sold from Affairs now; masons' old spades come off too
        if (v.getOffers().isEmpty()) {
            return false;
        }
        VillagerProfession job = v.getVillagerData().getProfession();
        return job != VillagerProfession.NITWIT && (job != VillagerProfession.NONE || Elder.elderOf(v) != null);
    }

    private static String greeting(Mob mob, int regard, net.minecraft.world.entity.player.Player p) {
        if (!child(mob) && !(mob instanceof WanderingTrader) && Omens.heroHere(mob, p)
                && ThreadLocalRandom.current().nextInt(3) > 0) {
            return pick("~Our hero! Anything you need, it's yours.", "~You saved us all. What can I do for you?",
                    "~The hero of the village! Ask, and it's done.");
        }
        if (child(mob)) {
            return regard < 0 ? pick("~I'm not supposed to talk to you.", "~Go away!")
                    : pick("~Hi! Do you want to play?", "~Hello! Are you an adventurer?", "~Hi hi!", "~Are you here to play?");
        }
        String odd = mob instanceof WanderingTrader ? null : Omens.remark(mob);
        if (odd != null && ThreadLocalRandom.current().nextBoolean()) {
            return odd; // the strange weather over the village
        }
        if (mob instanceof WanderingTrader) {
            return pick("~Wares from far and wide! Care to look?", "~Ah, a customer. Everything's for sale.",
                    "~Long roads behind me. Buying?");
        }
        if (Elder.elderOf(mob) != null && ThreadLocalRandom.current().nextInt(3) == 0) {
            return pick("~The village's business, or your own?", "~Speak, then. I'm listening.", "~Yes? What brings you?");
        }
        if (regard >= 40) {
            return pick("~Ah, good to see you!", "~There you are, friend.", "~Always a pleasure. What is it?");
        }
        if (regard >= 10) {
            return pick("~Hello again.", "~What can I do for you?", "~Back again? Good.");
        }
        if (regard <= -25) {
            return pick("~What do you want?", "~Make it quick.", "~...Yes?");
        }
        return pick("~Can I help you?", "~What is it?", "~Yes?");
    }

    private static String farewell(Mob mob, int regard) {
        if (child(mob)) {
            return pick("~Bye!", "~See you later!", "~Bye bye!");
        }
        if (mob instanceof WanderingTrader) {
            return pick("~Safe roads.", "~Until the next town.");
        }
        if (regard >= 40) {
            return pick("~Come back anytime.", "~Take care, now.", "~Mind how you go, friend.");
        }
        if (regard <= -25) {
            return pick("~Fine.", "~Good.", "~Then stop wasting my time.");
        }
        return pick("~Another time, then.", "~Alright.", "~As you like.");
    }

    /** Walked off (or pressed Escape) without a word. */
    private static String walkedOff(Mob mob, int regard) {
        if (child(mob)) {
            return pick("~Hey! Come back!", "~Aww...", "~Wait for me!");
        }
        if (mob instanceof WanderingTrader) {
            return pick("~Your loss!", "~Hmph. Browsers.");
        }
        if (regard >= 40) {
            return pick("~Oh! Off already?", "~Hm? Was it something I said?", "~Well, don't be a stranger.");
        }
        if (regard <= -25) {
            return pick("~Good riddance.", "~Rude.", "~And stay gone.");
        }
        return pick("~...Well then.", "~Busy, I suppose.", "~Hm. Off they go.");
    }

    private static String pick(String... lines) {
        return lines[ThreadLocalRandom.current().nextInt(lines.length)];
    }

    // ---------------------------------------------------------------- replies

    private static void choose(ServerPlayer p, String choice) {
        Talk t = OPEN.get(p.getUUID());
        if (t == null || !(p.serverLevel().getEntity(t.mob()) instanceof Mob mob) || !mob.isAlive()) {
            close(p, null);
            return;
        }
        if (t.page().equals("jail")) {
            if (choice.equals("jail:hold")) {
                OPEN.remove(p.getUUID());
                Jails.boxLater(p);
                return;
            }
            int verdict = choice.equals("jail:pay") ? 1 : choice.equals("jail:serve") ? 2 : choice.equals("jail:refuse") ? -1 : 0;
            close(p, null);
            if (verdict != 0) {
                String said = Jails.answer(p, verdict);
                if (said != null) {
                    Works.say(p, said, net.minecraft.ChatFormatting.GOLD);
                }
            }
            return;
        }
        if (t.page().startsWith("toll:")) {
            if (choice.equals("toll:hold")) {
                OPEN.remove(p.getUUID()); // couldn't open just then: they ask again in a moment (or it's a fine in a minute)
                return;
            }
            String vk = t.page().substring(5);
            String say = Tolls.choose(p, vk, choice);
            BlockPos tb = Works.bellOf(p.serverLevel(), vk);
            if (choice.equals("toll:pay") && say != null && tb != null && Tolls.owes(p.serverLevel(), tb, p)) {
                Net.talk(p, mob, say, Tolls.replies(Tolls.toll(p.serverLevel(), tb), p), 0); // short of emeralds: still asked
            } else {
                close(p, say);
            }
            return;
        }
        if (t.page().startsWith("vote")) {
            if (choice.equals("vote:hold")) {
                OPEN.remove(p.getUUID()); // it couldn't open just then (another screen up, a fight): the next item tries again
                return;
            }
            if (t.page().startsWith("vote:") && (choice.equals("vote:yes") || choice.equals("vote:no") || choice.equals("vote:silent"))) {
                Votes.choose(p, t.page().substring(5), choice);
            } else { // Leave, or Escape: out of today's vote (the bell brings them back)
                if (t.page().startsWith("vote:")) {
                    Votes.choose(p, t.page().substring(5), "vote:leave");
                }
                close(p, null);
            }
            return;
        }
        int regard = Regard.get(mob, p);
        if (choice.equals("vint") || choice.startsWith("vint:back")) {
            show(p, mob, "vint");
            return;
        }
        if (choice.equals("services") || choice.startsWith("svc:back")) {
            show(p, mob, "svc");
            return;
        }
        if (choice.startsWith("svcname:") || choice.startsWith("svcbook:")) {
            String done = choice.startsWith("svcname:")
                    ? Services.rename(p.serverLevel(), mob, p, choice.substring(8))
                    : Services.book(p.serverLevel(), mob, p, choice.substring(8));
            show(p, mob, "svc", done);
            return;
        }
        if (choice.startsWith("svc:")) {
            String done = Services.choose(p.serverLevel(), mob, p, choice);
            if (done != null && done.startsWith("page:")) {
                show(p, mob, done.substring(5));
            } else {
                show(p, mob, "svc", done);
            }
            return;
        }
        if (choice.equals("vint:argue")) {
            show(p, mob, t.page().startsWith("vint:") ? t.page() : "vint"); // argued in words, on the line
            return;
        }
        if (choice.startsWith("vint:i:")) {
            show(p, mob, "vint:" + choice.substring(7));
            return;
        }
        if (choice.startsWith("vargue:") && t.page().startsWith("vint:")) {
            String[] a = choice.split(":", 3);
            int side;
            try {
                side = Integer.parseInt(a[1]);
            } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
                side = 0;
            }
            String said = Votes.argue(p.serverLevel(), bellOf(p.serverLevel(), mob), mob, p,
                    Integer.parseInt(t.page().substring(5)), side, a.length > 2 ? a[2] : "x");
            show(p, mob, t.page(), "~" + said);
            return;
        }
        if (choice.startsWith("ware:")) {
            VillagesRebuiltApi.lastFired = null;
            show(p, mob, "wares", Wares.buy(p.serverLevel(), bellOf(p.serverLevel(), mob), mob, p, choice.substring(5)));
            return;
        }
        if (choice.startsWith("giftn:")) {
            ItemStack held = p.getMainHandItem();
            VillagesRebuiltApi.lastFired = null;
            int n;
            try {
                n = Integer.parseInt(choice.substring(6));
            } catch (NumberFormatException e) {
                n = 0;
            }
            if (mob instanceof AbstractVillager v && held.is(Items.EMERALD) && n > 0) {
                int had = held.getCount();
                Gifts.giveEmeralds(v, p, held, Math.min(n, held.getCount()));
                if (held.getCount() < had || held.isEmpty()) {
                    Votes.favour(p.serverLevel(), bellOf(p.serverLevel(), mob), mob, p);
                }
            }
            show(p, mob, "main", reaction(mob));
            return;
        }
        switch (choice) {
            case "bill" -> {
                int was = Repairs.owed(p.serverLevel(), mob.blockPosition(), p);
                if (Repairs.payFromInventory(mob, p)) {
                    int left = Repairs.owed(p.serverLevel(), mob.blockPosition(), p);
                    show(p, mob, "main", left <= 0 ? "~That settles the repairs. We'll say no more of it."
                            : "~" + (was - left) + " now, " + left + " still owed.");
                } else {
                    show(p, mob, "main");
                }
            }
            case "fine" -> show(p, mob, "fine");
            case "back" -> show(p, mob, "main");
            case "play" -> show(p, mob, "play");
            case "hide" -> {
                String why = Kids.hideAndSeek(mob, p);
                if (why == null) {
                    end(p, mob);
                    Net.say(p, mob, pick("~Count to ten! No peeking!", "~You're it! Count to ten!"));
                } else {
                    show(p, mob, "play", switch (why) {
                        case "night" -> "~It's too dark to play now.";
                        case "playing" -> "~We're already playing!";
                        case "dislike" -> "~I don't want to play with you.";
                        case "nowhere" -> "~There's nowhere good to hide here.";
                        default -> "~Not right now.";
                    });
                }
            }
            case "affairs" -> show(p, mob, "affairs");
            case "houses" -> show(p, mob, "houses");
            case "build" -> show(p, mob, "build");
            case "notices" -> show(p, mob, "notices");
            case "wares" -> show(p, mob, "wares", null);
            case "rentbed" -> {
                BlockPos b = bellOf(p.serverLevel(), mob);
                show(p, mob, "affairs", b == null ? "~Another time." : Rentals.rent(p.serverLevel(), b, p));
            }
            case "buy:small", "buy:medium", "buy:large" -> {
                VillagesRebuiltApi.lastFired = null;
                String why = Houses.buy(mob, p, choice.substring(4));
                if (why == null) {
                    payUp(mob, p);
                }
                show(p, mob, "houses", why == null ? reaction(mob) : "~That can't be done just now.");
            }
            case "sellhouse" -> {
                VillagesRebuiltApi.lastFired = null;
                String why = Houses.sell(mob, p);
                show(p, mob, "houses", why == null ? reaction(mob) : "~You've no house here to sell.");
            }
            case "order:small", "order:medium", "order:large" -> {
                VillagesRebuiltApi.lastFired = null;
                String why = Builds.commission(mob, p, choice.substring(6));
                if (why == null) {
                    payUp(mob, p);
                }
                show(p, mob, "build", why == null ? reaction(mob) : "~That can't be done just now.");
            }
            case "stake" -> {
                Builds.commission(mob, p, "");
                show(p, mob, "build", "~Here's your stake. Set it where you want the house.");
            }
            case "threat" -> {
                BlockPos bell = bellOf(p.serverLevel(), mob);
                String[] th = bell == null ? null : Threats.request(p.serverLevel(), bell);
                show(p, mob, "affairs", th == null ? "~The danger's passed, for now."
                        : "~The " + th[0] + ". " + th[1] + " more dealt with, and " + Standing.placeName(p.serverLevel(), bell)
                        + " can breathe again. Until then, everyone's in early.");
            }
            case "news" -> {
                BlockPos bell = bellOf(p.serverLevel(), mob);
                show(p, mob, "affairs", bell == null ? "~Nothing worth telling." : Ledger.news(p.serverLevel(), bell));
            }
            case "history" -> {
                BlockPos bell = bellOf(p.serverLevel(), mob);
                show(p, mob, "affairs", bell == null ? "~Another time." : "~" + Calendar.founding(p.serverLevel(), bell)
                        + ". Every year on this day, we remember it.");
            }
            case "charter" -> {
                VillagesRebuiltApi.lastFired = null;
                String why = Settlements.charter(mob, p);
                if (why == null) {
                    for (ItemStack st : p.getInventory().items) {
                        if (!LifeState.data.charterOrders.containsKey(p.getUUID().toString())) {
                            break;
                        }
                        if (st.is(Items.EMERALD)) {
                            Settlements.pay(mob, p, st);
                        }
                    }
                }
                show(p, mob, "affairs", why == null ? reaction(mob) : "~Not yet. The village needs to trust you more.");
            }
            case "sellkey" -> {
                VillagesRebuiltApi.lastFired = null;
                ItemStack key = heldKey(p);
                if (!key.isEmpty()) {
                    Keys.sell(mob, p, key);
                }
                show(p, mob, "affairs", reaction(mob));
            }
            case "needs" -> show(p, mob, "main", Requests.needLine(mob));
            case "lost" -> {
                String[] l = Lost.lostBy(mob);
                show(p, mob, "main", l == null ? "~I found it again, thank you."
                        : pick("~I lost my " + l[0] + " " + l[1] + ". If you come across it, I'd be so grateful.",
                        "~My " + l[0] + "... I lost it " + l[1] + ". I'd reward whoever brings it back."));
            }
            case "bottle" -> {
                ItemStack held = p.getMainHandItem();
                if (!held.is(Items.OMINOUS_BOTTLE) || Elder.elderOf(mob) == null) {
                    show(p, mob, "main");
                    return;
                }
                int amp = held.getOrDefault(net.minecraft.core.component.DataComponents.OMINOUS_BOTTLE_AMPLIFIER, 0);
                int price = 4 + 2 * Math.max(0, Math.min(4, amp));
                held.shrink(1);
                ItemStack pay = new ItemStack(Items.EMERALD, price);
                if (!p.getInventory().add(pay)) {
                    p.drop(pay, false);
                }
                p.level().playSound(null, mob.blockPosition(), net.minecraft.sounds.SoundEvents.VILLAGER_YES,
                        net.minecraft.sounds.SoundSource.NEUTRAL, 1f, 1f);
                Works.say(p, Msg.b(mob.getName().getString()) + " bought your Ominous Bottle for " + Msg.g(price + " emeralds") + ".",
                        net.minecraft.ChatFormatting.GOLD);
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} sold an Ominous Bottle ({}) to {}", p.getName().getString(), amp,
                        mob.getName().getString());
                show(p, mob, "main", pick("~I'll see that it's never opened.", "~Better in my keeping than anyone's.",
                        "~A foul thing. It won't trouble anyone now."));
            }
            case "lostback" -> {
                ItemStack s = Lost.carriedFor(p, mob);
                VillagesRebuiltApi.lastFired = null;
                if (!s.isEmpty()) {
                    Lost.giveBack(mob, p, s);
                }
                show(p, mob, "main", reaction(mob));
            }
            case "request" -> {
                VillagesRebuiltApi.lastFired = null;
                Requests.handIn(mob, p);
                show(p, mob, "main", reaction(mob));
            }
            case "gift" -> {
                ItemStack held = p.getMainHandItem();
                VillagesRebuiltApi.lastFired = null;
                if (held.is(Items.EMERALD) && held.getCount() > 1) {
                    show(p, mob, "gift"); // how many?
                    return;
                }
                if (mob instanceof AbstractVillager v && !held.isEmpty()) {
                    net.minecraft.world.item.Item what = held.getItem();
                    int had = held.getCount();
                    Gifts.handOver(v, p, held);
                    if ((held.isEmpty() || held.getCount() < had) && fine(what)) {
                        Votes.favour(p.serverLevel(), bellOf(p.serverLevel(), mob), mob, p);
                    }
                }
                show(p, mob, "main", reaction(mob));
            }
            case "travels" -> {
                String told = TraderSets.travels(mob);
                show(p, mob, "main", told == null ? null : "~" + told);
            }
            case "trade" -> {
                end(p, mob);
                if (mob instanceof WanderingTrader w && trades(w)) {
                    w.interact(p, InteractionHand.MAIN_HAND);
                } else if (mob instanceof Villager v && trades(v)) {
                    if (v.getVillagerData().getProfession() == VillagerProfession.NONE) {
                        ElderShop.open(v, p);
                    } else {
                        v.interact(p, InteractionHand.MAIN_HAND);
                    }
                }
            }
            case "pay" -> {
                Fines.choose(p, mob, 1);
                boolean paid = Crimes.owed(p.serverLevel(), mob.blockPosition(), p) <= 0;
                show(p, mob, "main", paid ? pick("~That's settled. Mind how you go.", "~Paid in full. We're square.")
                        : "~That's not enough. Come back when you have it all.");
            }
            case "service" -> {
                String why = Service.assign(mob, p, false);
                String task = why == null ? Service.spoken(p) : null;
                show(p, mob, "main", task != null ? "~" + task : "~We don't take that kind of work here.");
            }
            case "jail" -> {
                String msg = Fines.choose(p, mob, 3);
                if (msg == null) {
                    end(p, mob);
                    Net.say(p, mob, pick("~Come along, then.", "~This way. Don't make it harder than it is."));
                } else {
                    show(p, mob, "main", "~No cell's free. Pay, or work it off.");
                }
            }
            case "bye" -> close(p, farewell(mob, regard));
            case "quiet" -> end(p, mob); // what they said was taken another way (a fine settled): no goodbyes
            default -> {
                if (choice.startsWith("notice:")) {
                    String said = Notices.choose(p, mob, choice);
                    show(p, mob, "main", said);
                } else {
                    close(p, walkedOff(mob, regard)); // Escape
                }
            }
        }
    }

    /**
     * What they say to what was just handed over: by the reaction it set off ("^" so Village Voices may voice it
     * instead), or a plain thanks when nothing was fired.
     */
    private static String reaction(Mob mob) {
        String[] f = VillagesRebuiltApi.lastFired;
        VillagesRebuiltApi.lastFired = null;
        if (f == null) {
            return "~Thank you.";
        }
        String d = f[1];
        String line = switch (f[0]) {
            case "gift_eat" -> pick("~Mm, thank you!", "~That hits the spot. Thank you.", "~Delicious. Thank you!");
            case "gift_eat_favorite" -> pick("~My favorite! Thank you!", "~Oh, you remembered! Thank you!");
            case "gift_drink" -> pick("~Thank you. I feel better already.", "~Ah, that's welcome. Thank you.");
            case "gift_hold" -> pick("~I'll carry it with pride.", "~Thank you! I'll keep it close.");
            case "gift_wear" -> pick("~Oh, thank you! It fits well.", "~Thank you, I'll wear it.");
            case "gift_keep" -> pick("~Thank you, I'll keep it safe.", "~How kind. Thank you.", "~For me? Thank you!");
            case "gift_tip" -> d.equals("an emerald") ? pick("~An emerald? You're too kind.", "~Oh! Thank you.")
                    : pick("~" + d + "? You're too generous!", "~Oh! Thank you, truly.");
            case "gift_gross" -> pick("~Ugh. No thank you.", "~I'm not eating that.");
            case "gift_poison" -> pick("~I'm not drinking that!", "~Is that a joke? No.");
            case "gift_odd" -> "~I can't drink that.";
            case "gift_child" -> "~I'm not allowed that.";
            case "gift_full" -> pick("~I couldn't take another thing, sorry.", "~My hands are full, I'm afraid.");
            case "request_part" -> "~That helps! I still need " + d + ".";
            case "request_done" -> pick("~Just what I needed! Here, for your trouble.", "~Wonderful, thank you! Take this.");
            case "lost_returned" -> pick("~You found it! Thank you so much. Here, take this.", "~My " + d.replaceAll("\\|.*", "")
                    + "! I thought it was gone for good. Thank you!");
            case "lost_not_mine" -> "~That's not mine, I'm afraid.";
            case "house_bought" -> pick("~It's yours. Welcome home.", "~The house is yours. May it serve you well.");
            case "house_sold" -> "~Done. It's the village's again.";
            case "commission_paid" -> "~Paid in full. Here's your stake: set it where you want the house.";
            case "commission_part" -> "~Thank you. " + d + " emeralds still to go.";
            case "charter_paid" -> pick("~Here it is: a charter of your own. Choose your ground well.",
                    "~The charter is yours. May your village prosper.");
            case "charter_part" -> "~Thank you. " + d + " emeralds still to go.";
            case "key_sold" -> pick("~Good. One less key in the wrong hands.", "~I'll see it back where it belongs.");
            default -> "~Thank you.";
        };
        return "^" + line;
    }

    /** Ends the talk without a word (the reply's own outcome follows), closing the screen. */
    private static void end(ServerPlayer p, Mob mob) {
        OPEN.remove(p.getUUID());
        Holds.release(p.server, mob.getUUID());
        Net.talkEnd(p);
    }

    /** Ends the player's talk, if any, with the speaker's parting line (or none). */
    static void close(ServerPlayer p, String parting) {
        Talk t = OPEN.remove(p.getUUID());
        if (t == null) {
            return;
        }
        Net.talkEnd(p);
        Entity e = p.serverLevel().getEntity(t.mob());
        if (e instanceof Mob mob) {
            Holds.release(p.server, mob.getUUID());
            if (parting != null && mob.isAlive()) {
                Net.say(p, mob, parting);
            }
        }
    }

    /** Every tick: talks end when someone's hurt, the speaker sleeps or dies, or the player gets too far away. */
    static void tick(MinecraftServer srv) {
        if (OPEN.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<UUID, Talk>> it = OPEN.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Talk> en = it.next();
            ServerPlayer p = srv.getPlayerList().getPlayer(en.getKey());
            if (p == null) {
                Holds.release(srv, en.getValue().mob());
                it.remove();
                continue;
            }
            Entity e = p.serverLevel().getEntity(en.getValue().mob());
            if (en.getValue().page().startsWith("toll:") || en.getValue().page().equals("jail")) {
                if (!(e instanceof Mob tm) || !tm.isAlive() || p.isDeadOrDying() || p.hurtTime > 0 || tm.distanceToSqr(p) > 40 * 40) {
                    close(p, null);
                }
                continue;
            }
            if (en.getValue().page().startsWith("vote")) {
                // a vote: far from the bell (walked off), or a fight, ends it in the box
                if (!(e instanceof Mob vm) || !vm.isAlive() || p.isDeadOrDying() || p.hurtTime > 0 || vm.distanceToSqr(p) > 40 * 40) {
                    String page = en.getValue().page();
                    close(p, null);
                    if (page.startsWith("vote:") && e instanceof Mob && p.distanceToSqr(e) > 40 * 40) {
                        Votes.choose(p, page.substring(5), "vote:leave");
                    }
                }
                continue;
            }
            if (!(e instanceof Mob mob) || !mob.isAlive() || mob.isSleeping() || p.isDeadOrDying()) {
                close(p, null);
            } else if (mob.hurtTime > 0 || p.hurtTime > 0) {
                close(p, null); // a fight: no time for goodbyes
            } else if (mob.distanceToSqr(p) > REACH * REACH) {
                close(p, walkedOff(mob, Regard.get(mob, p)));
            }
        }
    }

    static void clear() {
        OPEN.clear();
    }
}
