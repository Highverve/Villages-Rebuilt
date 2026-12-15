package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;

/**
 * What other mods (Village Voices) may use. Everything here runs on the server thread, with server-side entities.
 */
public final class VillagesRebuiltApi {
    /** Something happened that the mob might say something about. Called on the server thread. */
    public interface Listener {
        /**
         * @param kind accident, gift_eat, gift_eat_favorite, gift_drink, gift_hold, gift_wear, gift_keep, gift_tip,
         *             gift_gross, gift_poison, gift_odd, gift_child, gift_full, paid, paid_part, paid_failed,
         *             guide_arrived, guide_stuck, guide_lost, follow_night, follow_far, follow_lost, stay_night,
         *             volunteer, baby
         */
        void on(Mob mob, Player player, String kind, String detail);
    }

    private static volatile Listener listener;

    private VillagesRebuiltApi() {
    }

    public static void setListener(Listener l) {
        listener = l;
    }

    /** A funeral, wedding or festival is going on near this entity (either side; safe from the client thread). */
    /** Is this player at a village vote right now (so "@vote" makes sense)? Safe from any thread. */
    public static boolean voteNear(UUID player) {
        return Votes.near(player);
    }

    /** Is this player in jail with their fines read and a guard waiting on an answer ("@jail")? Any thread. */
    public static boolean jailAsked(UUID player) {
        return Jails.asked(player);
    }

    /** A jailed player's answer: 1 pay, -1 refuse, 2 wait, 0 couldn't tell. What to tell them, or null. Server thread. */
    public static String jail(ServerPlayer p, int verdict) {
        return Jails.answer(p, verdict);
    }

    /** A player's vote: 1 yes, -1 no, 0 couldn't tell. Returns what to tell them. Server thread. */
    public static String vote(ServerPlayer p, int verdict) {
        return Votes.cast(p, verdict);
    }

    /** A player's vote is being read (by the model): the vote waits a few seconds for it. Server thread. */
    public static void voteThinking(ServerPlayer p) {
        Votes.thinking(p);
    }

    /** Is this villager asking this player (the Elder) for tomorrow's vote? Safe from any thread. */
    public static boolean voteAsked(UUID mob, UUID player) {
        return Votes.asking(mob, player);
    }

    /** The Elder's answer to a villager's request: 1 yes, -1 no, 0 couldn't tell. What to tell them, or null. */
    public static String answerVote(ServerPlayer p, UUID mob, int verdict) {
        return Votes.answer(p, mob, verdict);
    }

    public static boolean gatheringNear(net.minecraft.world.entity.Entity e) {
        return Events.gatheringNear(e.level().dimension().location().toString(), e.getX(), e.getY(), e.getZ());
    }

    /** The last reaction fired (kind, detail), for the talk box to answer with when Village Voices doesn't. */
    static volatile String[] lastFired;

    static void fire(Mob mob, Player player, String kind, String detail) {
        lastFired = new String[] {kind, detail == null ? "" : detail};
        Listener l = listener;
        if (l != null) {
            try {
                l.on(mob, player, kind, detail == null ? "" : detail);
            } catch (Exception e) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] Listener failed: {}", e.toString());
            }
        }
    }

    // ---- holding still while talking

    /** Client side: asks a speaker a question in words (Village Voices does). */
    public interface Asker {
        /** Whether this speaker can be asked things now (the AI is on, and they talk). */
        boolean available(Mob mob);

        /**
         * Asks; the answer comes back through {@link #replied}. False when the words were taken another way
         * (settling a fine, asking to be jailed): no answer is coming, and the talk ends.
         */
        boolean ask(Mob mob, String said);

        /**
         * As {@link #ask(Mob, String)}, with the line the talk box showed them saying just before (a scripted line, a
         * fine's outcome, their last answer; may be empty): theirs, said to the player, so a follow-up makes sense.
         */
        default boolean ask(Mob mob, String said, String heard) {
            return ask(mob, said);
        }

        /** Whether an answer from this speaker is still on its way (a question, or a reaction to something). */
        default boolean thinking(Mob mob) {
            return false;
        }
    }

    private static Asker asker;

    /** Client side: judges a player's argument to a villager about a vote (Village Voices does, with its model). */
    public interface Arguer {
        /**
         * Judges the argument; {@code then} gets "side:grade" on the client thread (side 1 for, -1 against, 0 neither;
         * grade strong, fair, weak or rude; "0:x" when it couldn't be judged). False when it can't be judged at all.
         */
        boolean argue(String issue, String facts, String said, java.util.function.Consumer<String> then);
    }

    private static Arguer arguer;

    /** Client side: writes a librarian's book on a subject (Village Voices does, with its model). */
    public interface Writer {
        /** Writes it; {@code then} gets "title\fpage\fpage..." on the client thread ("" if it failed). False if it can't. */
        boolean write(String author, String subject, java.util.function.Consumer<String> then);
    }

    private static Writer writer;

    public static void setWriter(Writer w) {
        writer = w;
    }

    public static Writer writer() {
        return writer;
    }

    public static void setArguer(Arguer a) {
        arguer = a;
    }

    public static Arguer arguer() {
        return arguer;
    }
    /** Client side: the entity id of whoever the talk box is open with (-1: none), and where their answers go. */
    private static volatile int talkBox = -1;
    private static java.util.function.BiConsumer<Mob, String> replies;

    public static void setAsker(Asker a) {
        asker = a;
    }

    public static Asker asker() {
        return asker;
    }

    /** Client side, the talk box: open with this entity (or -1), and where answers go. */
    public static void talkBox(int entity, java.util.function.BiConsumer<Mob, String> sink) {
        talkBox = entity;
        replies = sink;
    }

    /** Client side: is the talk box open with this speaker (so their answer goes in it, not over their head)? */
    public static boolean inTalkBox(Mob mob) {
        return mob != null && mob.getId() == talkBox && mob.level().isClientSide();
    }

    /** Client side: is the talk box open at all? */
    public static boolean talkBoxOpen() {
        return talkBox >= 0;
    }

    /** Client side: a speaker's answer, for the talk box. */
    public static void replied(Mob mob, String text) {
        var r = replies;
        if (r != null && inTalkBox(mob)) {
            r.accept(mob, text);
        }
    }

    private static java.util.function.Function<Mob, String> catchWords;

    /** Client side: who supplies each speaker's catch-word ("Hrm.", "Pah!"); Village Voices does. */
    public static void setCatchWords(java.util.function.Function<Mob, String> f) {
        catchWords = f;
    }

    /** This speaker's catch-word, or null when nobody supplies them. */
    public static String catchWord(Mob mob) {
        try {
            return catchWords == null ? null : catchWords.apply(mob);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static void hold(MinecraftServer srv, UUID mob, UUID lookAt, int ticks) {
        Holds.hold(srv, mob, lookAt, ticks);
    }

    public static void release(MinecraftServer srv, UUID mob) {
        Holds.release(srv, mob);
    }

    // ---- regard

    /** How much the mob likes the player, -100..100. */
    public static int regard(Mob mob, Player p) {
        return Regard.get(mob, p);
    }

    /** "you like them a lot" etc. */
    public static String regardWords(int regard) {
        return Regard.words(regard);
    }

    /** How the player's words made the mob feel, -3..3 (positive gains are capped per day). */
    public static void mood(Mob mob, Player p, int mood) {
        Regard.fromTalk(mob, p, mood);
    }

    /** The villager calls the guards on the player. Null when a guard is coming, else: cannot, too_soon, no_guard. */
    public static String callGuards(Mob mob, ServerPlayer p, String why) {
        return Summons.call(mob, p, why);
    }

    /** The traveler answered a child's riddle correctly. */
    public static String riddle(Mob mob, ServerPlayer p) {
        return Kids.riddle(mob, p);
    }

    /** A child starts a game of hide and seek. Null, or why not: cannot, night, playing, dislike, nowhere. */
    public static String hideAndSeek(Mob mob, ServerPlayer p) {
        return Kids.hideAndSeek(mob, p);
    }

    /** A guard's decision after questioning the player: dismiss, warning, fine:n. Null, or no_hearing. */
    /** The elder sells an empty house (small, medium, large). Null, or: cannot, not_elder, none_for_sale. */
    public static String buyHouse(Mob mob, ServerPlayer p, String arg) {
        return Houses.buy(mob, p, arg);
    }

    /** The elder buys the player's house back. Null, or: cannot, not_elder, no_house. */
    public static String sellHouse(Mob mob, ServerPlayer p) {
        return Houses.sell(mob, p);
    }

    /** The elder makes the player a title they asked for. Null, or why not (killer, low_standing, taken...). */
    public static String title(Mob mob, ServerPlayer p, String role) {
        if (!(mob.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return "cannot";
        }
        net.minecraft.core.BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        return bell == null ? "cannot" : Roles.grantAsked(level, bell, p, mob, role == null ? "" : role);
    }

    /** The elder takes an order for a Village Charter. Null, or: cannot, not_elder, low_standing. */
    public static String charter(Mob mob, ServerPlayer p) {
        return Settlements.charter(mob, p);
    }

    /** Founded villages in this dimension: {name, style, x, y, z, radius}. */
    public static List<String[]> settlements(net.minecraft.server.level.ServerLevel level) {
        List<String[]> out = new ArrayList<>();
        String dim = level.dimension().location().toString();
        for (Settlements.Settlement s : Settlements.all()) {
            if (s.dim.equals(dim)) {
                out.add(new String[] {s.name, Builds.styleLabel(s.style).toLowerCase(java.util.Locale.ROOT), String.valueOf(s.x), String.valueOf(s.y), String.valueOf(s.z),
                        String.valueOf(s.radius)});
            }
        }
        return out;
    }

    /** The elder takes a house commission (small, medium, large). Null, or: cannot, not_elder. */
    public static String commission(Mob mob, ServerPlayer p, String arg) {
        return Builds.commission(mob, p, arg);
    }

    /** A guard assigns community service. Null, or: cannot, nothing_owed. */
    /** What a villager knows of one of this mod's items (by its id path), or null. Said as a fact, after its name. */
    public static String itemFact(String path) {
        return switch (path) {
            case "village_hammer" -> "made by the village and sold by the village Elder, for helping villagers build";
            case "palisade_tool" -> "made by the village and sold by the village Elder, for laying out a palisade wall";
            case "deconstruction_tool" -> "made by the village and sold by the village Elder, for marking blocks for the"
                    + " builders to take down";
            case "village_charter" -> "sold by a village Elder to someone the village trusts greatly, for founding a new"
                    + " village";
            case "builders_stake" -> "sold by the village Elder, for marking where the builders put up a new house; the"
                    + " house is the buyer's";
            case "pathway_tool" -> "handed out at the village bell, for marking paths for the builders";
            case "rallying_tool" -> "handed out at the village bell, for marking where newcomers, livestock and golems go";
            case "aux_marker", "aux_builder" -> "handed out at the village bell, for copying a building for the builders";
            case "supplies_key", "expedition_key", "treasury_key" -> "a key to one of the village's chests; raiders"
                    + " carry them off, and the Elder buys them back";
            default -> null;
        };
    }

    /**
     * "@Guard pay|service|jail": 1 pay, 2 community service, 3 jail, 0 if the words after the name aren't one of those.
     * Village Voices passes these to the server (/villagesrebuilt fine) rather than to the model.
     */
    public static int fineWord(String afterName) {
        return Fines.word(afterName);
    }

    /** [JAIL] from a guard: the player serves their fine in a cell. Null, or: nothing_owed, no_cell. */
    public static String jailMe(Mob guard, ServerPlayer p) {
        return Jails.surrender(guard, p);
    }

    public static String service(Mob mob, ServerPlayer p) {
        return Service.assign(mob, p);
    }

    public static String verdict(Mob mob, ServerPlayer p, String arg) {
        return Summons.decide(mob, p, arg);
    }

    /** A cleric gives the player a remedy for a sick villager. Null, or: cannot, nobody_sick, already_gave. */
    public static String remedy(Mob mob, ServerPlayer p) {
        return Illness.remedy(mob, p);
    }

    /** How the player is addressed here: their first title ("Marshal"), else "Elder" or "Advisor", or null. */
    public static String address(Player p) {
        if (!(p.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return null;
        }
        net.minecraft.core.BlockPos bell = Crimes.bell(level, p.blockPosition(), 64);
        if (bell == null) {
            return null;
        }
        List<String> t = Roles.titles(level, bell, p);
        if (!t.isEmpty()) {
            return t.get(0);
        }
        int r = Rank.of(level, bell, p);
        return r >= Rank.ELDER ? "Elder" : r >= Rank.ADVISOR ? "Advisor" : null;
    }

    /** A child's parents (ids, possibly no longer alive). */
    public static List<java.util.UUID> parents(Mob mob) {
        return Family.parentIds(mob);
    }

    /** Family tie between two villagers: sibling, parent (a is b's parent), child, or null. */
    public static String kin(Mob a, Mob b) {
        List<java.util.UUID> pa = Family.parentIds(a), pb = Family.parentIds(b);
        if (pa.contains(b.getUUID())) {
            return "child";
        }
        if (pb.contains(a.getUUID())) {
            return "parent";
        }
        for (java.util.UUID u : pa) {
            if (pb.contains(u)) {
                return "sibling";
            }
        }
        return null;
    }

    /** How two villagers get along: friend, rival, partner, or null. */
    public static String bond(Mob a, Mob b) {
        return Bonds.kind(a, b);
    }

    /** A cleric hears the player's confession. Null when absolved, else: cannot, already_confessed. */
    public static String confess(Mob mob, ServerPlayer p) {
        return Clerics.confess(mob, p);
    }

    /** The player threatened the mob ("I'm going to kill you"): a warning or fine where the law forbids it. */
    public static void threaten(Mob mob, Player p) {
        if (mob.level() instanceof net.minecraft.server.level.ServerLevel level) {
            Crimes.threaten(level, mob, p);
        }
    }

    /** The player was rude or crude to the mob: a small regard loss (capped per day). */
    public static void rude(Mob mob, Player p, int amount) {
        Regard.fromRudeness(mob, p, amount);
    }

    /** After two villagers talk, their opinions of the player drift toward each other. */
    public static void spreadRegard(Mob a, Mob b, Player p) {
        Regard.spread(a, b, p.getUUID());
    }

    // ---- orders

    /**
     * follow, stay, home, stop, guide (arg "x,z|Place name"). Returns null when started, else a reason: child,
     * dislike, night, too_far, unknown_place, guard_duty, cannot.
     */
    public static String order(Mob mob, ServerPlayer p, String action, String arg) {
        return Orders.start(mob, p, action, arg);
    }

    /** The mob is on an order (following, staying, guiding, going home). */
    public static boolean busy(UUID mob) {
        return Orders.has(mob);
    }

    /** Offer to do {@code action} once paid {@code price} emeralds (handed over with sneak + right-click). */
    public static void offerDeal(Mob mob, Player p, String action, String arg, int price) {
        Orders.setDeal(mob, p, action, arg, price);
    }

    /** The player will pay {@code amount} emeralds after the favor (due on arrival or when the trip ends). */
    public static void owe(Mob mob, Player p, int amount) {
        Debts.owe(mob, p, amount);
    }

    /**
     * The mob agreed to pay {@code n} emeralds for something the player gave (or is about to give) them. Returns
     * null, or why not: child, dislike, broke, cannot.
     */
    public static String pay(Mob mob, Player p, int n) {
        return Purchases.pay(mob, p, n);
    }

    /** Shut in or threatened, the mob gives in and hands over emeralds. Null, or why not: child, not_scared, broke. */
    public static String handOver(Mob mob, Player p, int n) {
        return Extortion.handOver(mob, p, n);
    }

    /**
     * The mob said it's handing over emeralds but gave no tag. Does whatever honestly fits: pays for a gift it hasn't
     * paid for, or gives in to a threat. Otherwise nothing. Returns what it did: "paid", "handed_over" or null.
     */
    public static String paysOut(Mob mob, Player p, int n) {
        if (Purchases.payIfOwed(mob, p, n)) {
            return "paid";
        }
        if (LifeSettings.get().extortion && !mob.isBaby() && (Extortion.trapped(mob) || Extortion.menaced(mob, p))) {
            return Extortion.handOver(mob, p, n) == null ? "handed_over" : null;
        }
        return null;
    }

    /** Agreed to sell one of its real trades; the player pays first. Null, or why not: nothing_to_sell, dislike. */
    public static String sell(Mob mob, Player p, String what) {
        return Selling.offer(mob, p, what);
    }

    /** Lend the player up to {@code n} emeralds. Null, or why not: child, dislike, broke, already_lent. */
    public static String lend(Mob mob, Player p, int n) {
        return Loans.lend(mob, p, n);
    }

    /** The waystone name of the village around (x, z), if there is one. */
    public static String villageName(net.minecraft.server.level.ServerLevel level, int x, int z, int radius) {
        Settlements.Settlement s = Settlements.near(level, x, z, radius);
        if (s != null) {
            return s.name;
        }
        String n = Standing.givenNear(level, x, z, radius); // kept names first: waystones may be "North <name>" now
        return n != null ? n : WaystoneCompat.nameNear(level, x, z, radius);
    }

    /** Hands back gifts matching {@code what} (blank = all). Returns the names given back. */
    public static List<String> giveBack(Mob mob, Player p, String what) {
        return Gifts.giveBack(mob, p, what);
    }

    /** The player's title in the village they're in ("Advisor"), or null. */
    public static String title(Player p) {
        if (!(p.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return null;
        }
        net.minecraft.core.BlockPos bell = Crimes.bell(level, p.blockPosition(), 64);
        return bell != null && Houses.advisor(level, bell, p) ? "Advisor" : null;
    }

    /** Opens the building request screen for an Advisor of the mob's village. */
    public static void buildingScreen(Mob mob, ServerPlayer p) {
        Settlements.buildingScreen(mob, p);
    }

    /** [BUILD:what] from the elder, for an Advisor. Null, or a reason it can't be done. */
    public static String build(Mob mob, ServerPlayer p, String what) {
        return Settlements.build(mob, p, what);
    }

    /**
     * What a death means, now; or, for a villager killed by a zombie (who may turn into a zombie villager instead,
     * decided just after), at the end of the tick, and only if they didn't. Server thread.
     */
    public static void unlessTurned(net.neoforged.neoforge.event.entity.living.LivingDeathEvent e, Runnable r) {
        Zombies.unlessTurned(e, r);
    }

    /** A few sentences about the mob's situation with the player, for the AI. */
    public static String status(Mob mob, Player p) {
        return status(mob, p, null);
    }

    private static final java.util.regex.Pattern HOUSE_TALK = java.util.regex.Pattern.compile(
            "\\b(house|houses|home|homes|build|built|building|builder|commission\\w*|stake|property|move in|land"
                    + "|sell|selling|sold|buy|buying|bought)\\b");
    private static final java.util.regex.Pattern TRADE_TALK = java.util.regex.Pattern.compile(
            "\\b(buy|buying|sell|selling|trade|trading|price|prices|cost|costs|emeralds?|wares|goods|shop|got any"
                    + "|have any|for sale|pay|paid|worth|bread|food|torch\\w*|lantern\\w*)\\b");

    /**
     * @param topic what's being talked about (the player's words and the last few lines, lower case), or null for
     *     everything. Long notes about houses and trading are left out unless the talk is about them.
     */
    public static String status(Mob mob, Player p, String topic) {
        boolean houses = topic == null || HOUSE_TALK.matcher(topic).find();
        boolean trade = topic == null || TRADE_TALK.matcher(topic).find();
        List<String> parts = new ArrayList<>();
        String crime = Crimes.status(mob, p);
        if (!crime.isEmpty()) {
            parts.add(crime);
        }
        String s = Orders.status(mob, p);
        if (!s.isEmpty()) {
            parts.add(s);
        }
        List<String> kept = new ArrayList<>();
        for (Gifts.Kept k : Gifts.stored(mob)) {
            String n = (k.stack().getCount() > 1 ? k.stack().getCount() + " " : "") + k.stack().getHoverName().getString();
            String b = k.bought() ? ", you paid for it so it's yours" : "";
            kept.add(switch (k.use()) {
                case "held" -> n + " (you carry it" + b + ")";
                case "worn" -> n + " (you wear it" + b + ")";
                default -> b.isEmpty() ? n : n + " (" + b.substring(2) + ")";
            });
        }
        if (!kept.isEmpty()) {
            parts.add("Things " + p.getName().getString() + " gave you that you still have: " + String.join(", ", kept) + ".");
        }
        for (String extra : new String[] {Summons.status(mob, p), Kids.status(mob, p), Rumors.status(mob, p),
                Homes.status(mob, p), Standing.status(mob, p), Illness.status(mob, p), Bonds.status(mob),
                Events.status(mob, p), Elder.status(mob, p), Calendar.status(mob, p), Omens.status(mob, p), Targets.status(mob, p),
                Service.status(mob, p), Appearance.status(mob, p), Social.status(mob, p), Lost.status(mob, p), Notices.status(mob, p),
                Repairs.status(mob, p), houses ? Builds.status(mob, p) : "",
                houses ? Houses.status(mob, p) : "", Settlements.status(mob, p, topic),
                Settlements.titleStatus(mob, p, topic), Zombies.status(mob, p)}) {
            if (!extra.isEmpty()) {
                parts.add(extra);
            }
        }
        String trader = Traders.status(mob);
        if (!trader.isEmpty()) {
            trader += TraderSets.status(mob);
        }
        if (!trader.isEmpty()) {
            parts.add(trader);
        }
        String g = Gender.of(mob);
        if (g != null && (mob instanceof net.minecraft.world.entity.npc.Villager || !trader.isEmpty())) {
            parts.add(mob.isBaby() ? (g.equals("f") ? "You're a girl." : "You're a boy.")
                    : (g.equals("f") ? "You're a woman." : "You're a man."));
        }
        String family = Family.status(mob);
        if (!family.isEmpty()) {
            parts.add(family);
        }
        if (mob instanceof net.minecraft.world.entity.npc.AbstractVillager) {
            parts.add("Your favorite food is " + Gifts.favoriteName(mob) + ".");
            String held = Extortion.status(mob, p);
            if (!held.isEmpty()) {
                parts.add(held);
            }
            for (String extra : new String[] {trade ? Selling.status(mob) : "", Requests.status(mob, p),
                    Loans.status(mob, p)}) {
                if (!extra.isEmpty()) {
                    parts.add(extra);
                }
            }
            String buy = trade ? Purchases.status(mob, p) : "";
            if (!buy.isEmpty()) {
                parts.add(buy);
            }
        }
        return String.join(" ", parts);
    }

    /** Things the mob is keeping that the player gave them. */
    public static boolean hasGifts(Mob mob) {
        return !Gifts.stored(mob).isEmpty();
    }

    public static String compass(double dx, double dz) {
        return Orders.compass(dx, dz);
    }
}
