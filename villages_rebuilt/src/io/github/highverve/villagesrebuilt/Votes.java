package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/**
 * Village votes. One a day at most, at 4pm (2pm while a threat keeps everyone in early), never on Remembrance Day or
 * Founders' Day. Each is called by one proposer (a villager, the evening before, or a player from the Votes page) and
 * may bundle up to three items of one kind: a law change, an ally to recruit, a building, banishing a villager,
 * demoting or electing a player, or giving a villager a title. The grown villagers and guards gather at the bell (not
 * those fighting for their lives) and vote on each item in turn, aloud: the proposer first, the elder last. Each weighs
 * what the village needs, who's asking, who it's about, and their own leanings. Players at the bell vote with
 * "@vote yes" or "@vote no". When a player is Elder, a villager wanting a vote asks them in person that evening.
 */
final class Votes {
    private Votes() {
    }

    static final class Item {
        String kind = "", arg = "", label = "", subject = "", subjectName = "";
        int yes, no;
        String result = "";
    }

    static final class Proposal {
        String by = "", byName = "";
        boolean byPlayer;
        String kind = "";
        List<Item> items = new ArrayList<>();
        long day;
        /** "asking" (the Elder hasn't answered yet) or "scheduled". */
        String state = "scheduled";
        long askedDay = -1;
    }

    static final class Book {
        /** Old saves: the one proposal there was. Moved into {@link #queue} on load. */
        Proposal next;
        /** The proposals for the next vote, one per kind, in the order they'll be voted on. */
        List<Proposal> queue = new ArrayList<>();
        List<String> past = new ArrayList<>();
        long lastAskDay = -1;
        /** The share of those who may vote that usually come to the bell (a running average), and over how many votes. */
        double turnout;
        int turnouts;
    }

    private static final class Session {
        String vk;
        BlockPos bell;
        /** The day's proposals, voted one after another; {@code pr} is the one being voted on. */
        List<Proposal> prs = new ArrayList<>();
        int pi;
        Proposal pr;
        int idx = -1;
        long itemStart;
        List<Mob> voters = new ArrayList<>();
        int spoken;
        Map<UUID, Integer> cast = new HashMap<>();
        long thinkingUntil;
        boolean announced;
        /** Someone at the bell has remarked on the turnout (half an hour before voting). */
        boolean remarked;
        /** Everyone called to the bell for this vote, let go when it's over. */
        Set<UUID> gathered = new HashSet<>();
        /** In the talk box: what was last said aloud (an item read out, or its outcome). */
        String line = "";
        /** An outcome being heard before the next item is read (game time it ends; 0 = none). */
        long pauseUntil;
        /** Players who left the vote (Leave, or Escape): silent on every item today, unless they come back at the bell. */
        Set<UUID> left = new HashSet<>();
    }

    private static final Map<String, Session> LIVE = new HashMap<>();
    /** Players at a vote now (read from the chat box, so kept where any thread can see it). */
    private static volatile Set<UUID> nearVote = Set.of();
    /** Villagers asking a player Elder for tomorrow's vote: villager -> player. */
    private static final Map<UUID, UUID> ASKING = new ConcurrentHashMap<>();
    /** Villagers and guards called to a vote now: work and errands leave them be until it's over. */
    private static final Set<UUID> GATHERED = ConcurrentHashMap.newKeySet();

    /** Is this villager (or guard) at a vote, or on their way to it? */
    static boolean atVote(UUID id) {
        return GATHERED.contains(id);
    }

    static final int MAX_ITEMS = 3;
    /** Proposals a vote takes, each of a different kind. */
    static final int MAX_KINDS = 3;
    private static final int ITEM_TICKS = 600;
    private static final String TRAITS = "village_life_traits";
    private static final String[] TRAIT_NAMES = {"cautious", "frugal", "loyal", "kind", "bold", "stern"};

    static void clear() {
        ARGUED.clear();
        FAVOUR.clear();
        LIVE.clear();
        GATHERED.clear();
        ASKING.clear();
        nearVote = Set.of();
    }

    private static Map<String, Book> all() {
        return LifeState.data.votes;
    }

    static Book book(ServerLevel level, BlockPos bell) {
        Book b = all().computeIfAbsent(Builds.vkey(level, Crimes.main(level, bell)), k -> new Book());
        if (b.past == null) {
            b.past = new ArrayList<>();
        }
        if (b.queue == null) {
            b.queue = new ArrayList<>();
        }
        if (b.next != null) {
            b.queue.add(b.next);
            b.next = null;
        }
        return b;
    }

    /** The proposal of this kind waiting for the vote, or null. */
    static Proposal ofKind(Book b, String kind) {
        for (Proposal pr : b.queue) {
            if (pr.kind.equals(kind)) {
                return pr;
            }
        }
        return null;
    }

    /** The proposals going ahead (not still waiting on the Elder's word), in order. */
    static List<Proposal> scheduled(Book b) {
        return b.queue.stream().filter(x -> "scheduled".equals(x.state)).toList();
    }

    private static boolean mine(Proposal pr, ServerPlayer p) {
        return pr.byPlayer && pr.by.equals(p.getUUID().toString());
    }

    /** Can this player still put something to the next vote (a new kind, or more on their own)? */
    static boolean room(Book b, ServerPlayer p) {
        return b.queue.size() < MAX_KINDS || b.queue.stream().anyMatch(x -> mine(x, p) && x.items.size() < MAX_ITEMS);
    }

    /** When the village votes: 3pm (gathering at the bell from 2pm), or earlier when it's under threat. */
    static long voteTime(ServerLevel level, BlockPos bell) {
        return Threats.active(level, bell) ? 7600 : 9000;
    }

    /** How long before the vote the villagers gather at the bell: an hour. */
    static final long GATHER = 1000;

    private static boolean holiday(ServerLevel level) {
        String k = Calendar.today(level);
        return Calendar.REMEMBRANCE.equals(k) || Calendar.FOUNDERS.equals(k);
    }

    // ---------------------------------------------------------------- items

    static Item item(String kind, String arg, String subject, String subjectName, String label) {
        Item it = new Item();
        it.kind = kind;
        it.arg = arg;
        it.subject = subject == null ? "" : subject;
        it.subjectName = subjectName == null ? "" : subjectName;
        it.label = label;
        return it;
    }

    private static final String[] FINE_NAMES = {"lenient", "standard", "harsh"};
    private static final String[] CURFEW_NAMES = {"4pm", "5:30pm", "6:30pm"};

    /** The law changes there are from where the laws stand now. */
    private static List<Item> lawItems(ServerLevel level, BlockPos bell) {
        Laws.Book l = Laws.of(level, bell);
        List<Item> out = new ArrayList<>();
        if (l.tax < 20) {
            out.add(item("law", "tax+", null, null, "Raise the tax to " + (l.tax + 5) + "%"));
        }
        if (l.tax > 0) {
            out.add(item("law", "tax-", null, null, "Lower the tax to " + (l.tax - 5) + "%"));
        }
        if (l.fines < 2) {
            out.add(item("law", "fines+", null, null, "Make fines " + FINE_NAMES[l.fines + 1]));
        }
        if (l.fines > 0) {
            out.add(item("law", "fines-", null, null, "Make fines " + FINE_NAMES[l.fines - 1]));
        }
        if (l.curfew > 0) {
            out.add(item("law", "curfew-", null, null, "Bring the curfew forward to " + CURFEW_NAMES[l.curfew - 1]));
        }
        if (l.curfew < 2) {
            out.add(item("law", "curfew+", null, null, "Push the curfew back to " + CURFEW_NAMES[l.curfew + 1]));
        }
        out.add(l.posture == 0 ? item("law", "posture1", null, null, "Have the guards keep the watch posts at night")
                : item("law", "posture0", null, null, "Let the guards roam at night"));
        String[] voting = {"Open the vote to everyone", "Let only residents vote", "Let only title-holders vote"};
        int vt = Laws.voting(level, bell);
        for (int i = 0; i < 3; i++) {
            if (i != vt) {
                out.add(item("law", "voting" + i, null, null, voting[i]));
            }
        }
        return out;
    }

    private static final String[][] ALLIES = {{"golem", "minecraft:iron_golem", "an Iron Golem"},
            {"golem", "minecraft:snow_golem", "a Snow Golem"}, {"guard", "", "a Guard"}, {"villager", "", "a Villager"}};

    private static List<Item> allyItems() {
        List<Item> out = new ArrayList<>();
        for (String[] a : ALLIES) {
            out.add(item("ally", a[0] + "|" + a[1], null, a[2], "Recruit " + a[2]));
        }
        return out;
    }

    private static List<Item> buildItems() {
        return List.of(item("build", "home", null, null, "Build a house"), item("build", "farm", null, null, "Build a farm"),
                item("build", "job", null, null, "Build a workplace"), item("build", "lights", null, null, "Put up more lights"));
    }

    static String kindName(String kind) {
        return switch (kind) {
            case "law" -> "change the laws";
            case "ally" -> "recruit";
            case "build" -> "build";
            case "banish" -> "banish";
            case "demote" -> "demote";
            case "elect" -> "elect an Elder";
            case "title", "ptitle" -> "give titles";
            case "pardon" -> "pardon prisoners";
            case "target" -> "add targets";
            case "targets" -> "set the targets";
            case "untarget" -> "drop targets";
            case "rename" -> "rename the village";
            default -> kind;
        };
    }

    // ---------------------------------------------------------------- judging

    private static Set<String> traits(Mob m) {
        var d = m.getPersistentData();
        if (!d.contains(TRAITS)) {
            java.util.Random r = new java.util.Random(m.getUUID().getLeastSignificantBits());
            List<String> pool = new ArrayList<>(List.of(TRAIT_NAMES));
            Collections.shuffle(pool, r);
            d.putString(TRAITS, String.join(",", pool.subList(0, 1 + r.nextInt(2))));
        }
        return new HashSet<>(List.of(d.getString(TRAITS).split(",")));
    }

    private static int bond(Mob a, Mob b) {
        if (a == null || b == null || a == b) {
            return 0;
        }
        if (Family.parentIds(a).contains(b.getUUID()) || Family.parentIds(b).contains(a.getUUID())) {
            return 2;
        }
        String k = Bonds.kind(a, b);
        return k == null ? 0 : k.equals("partner") ? 2 : k.equals("friend") ? 1 : k.equals("rival") ? -1 : 0;
    }

    private static int free(ServerLevel level, BlockPos bell) {
        int folk = Laws.folk(level, bell).size();
        long beds = level.getPoiManager().getCountInRange(h -> h.is(net.minecraft.world.entity.ai.village.poi.PoiTypes.HOME),
                Crimes.main(level, bell), 64, net.minecraft.world.entity.ai.village.poi.PoiManager.Occupancy.ANY);
        return (int) beds - folk;
    }

    /** What the village needs this, from -60 (it can't, or mustn't) to about +35. */
    private static int need(ServerLevel level, BlockPos bell, Item it) {
        boolean threat = Threats.active(level, bell);
        long coins = Treasury.balance(level, bell);
        return switch (it.kind) {
            case "law" -> switch (it.arg) {
                case "tax+" -> coins < 20 ? 20 : -15;
                case "tax-" -> coins > 100 ? 15 : -5;
                case "fines+" -> -5;
                case "fines-" -> 5;
                case "curfew-" -> threat ? 25 : -10;
                case "curfew+" -> threat ? -25 : 5;
                case "posture1" -> threat ? 25 : -10;
                case "posture0" -> threat ? -20 : 10;
                case "voting0" -> -5;
                case "voting1" -> 5;
                case "voting2" -> -10; // most would lose their say
                default -> 0;
            };
            case "ally" -> {
                String[] a = it.arg.split("\\|", 2);
                yield Recruits.voteNeed(level, bell, a[0], a.length > 1 ? a[1] : "");
            }
            case "build" -> switch (it.arg.startsWith("tpl:") ? it.arg.split(":", 3)[1] : it.arg) {
                case "home" -> free(level, bell) <= 0 ? 25 : -5;
                case "lights" -> Lights.voteNeed(level, bell);
                default -> 10;
            };
            case "targets" -> Targets.listNeed(level, bell, it.arg);
            case "banish" -> -20;
            case "rename" -> -15; // folk are fond of the name they have
            case "title" -> 5;
            case "ptitle" -> 0; // a newcomer running part of the village: it rests on how they're thought of
            case "pardon" -> Jails.pardonNeed(level, bell, it.subject);
            case "target" -> Targets.voteNeed(level, bell, it.arg, true);
            case "untarget" -> Targets.voteNeed(level, bell, it.arg, false);
            default -> 0;
        };
    }

    private static ServerPlayer player(ServerLevel level, String id) {
        try {
            return level.getServer().getPlayerList().getPlayer(UUID.fromString(id));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Mob mob(ServerLevel level, String id) {
        try {
            return level.getEntity(UUID.fromString(id)) instanceof Mob m ? m : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** How this villager (or guard) votes on the item, with no player's sway (a vote decided quietly). */
    private static boolean judge(ServerLevel level, BlockPos bell, Mob v, Proposal pr, Item it) {
        return lean(level, bell, v, pr, it) > 0;
    }

    /**
     * How this villager leans on the item, before any player's sway: above 0 is for. Each point is about a percent of
     * the way along the intention bar (-50 to 50); the proposer, and one the item is about, are settled (100).
     */
    private static double lean(ServerLevel level, BlockPos bell, Mob v, Proposal pr, Item it) {
        String me = v.getUUID().toString();
        if (!pr.byPlayer && pr.by.equals(me)) {
            return 100;
        }
        double s = need(level, bell, it);
        // who's asking
        if (pr.byPlayer) {
            ServerPlayer p = player(level, pr.by);
            if (p != null) {
                s += Regard.get(v, p) * 0.3;
                if (Rank.atLeast(level, bell, p, Rank.ELDER) && traits(v).contains("loyal")) {
                    s += 15;
                }
            }
        } else {
            s += bond(v, mob(level, pr.by)) * 12;
        }
        // who it's about
        switch (it.kind) {
            case "banish", "title" -> {
                if (it.subject.equals(me)) {
                    return it.kind.equals("title") ? 100 : -100;
                }
                int b = bond(v, mob(level, it.subject));
                s += it.kind.equals("banish") ? (b > 0 ? -40 : b < 0 ? 20 : 0) : (b > 0 ? 15 : b < 0 ? -15 : 0);
            }
            case "ptitle" -> {
                ServerPlayer sub = player(level, it.subject);
                s += (sub == null ? 0 : Regard.get(v, sub)) * 0.6 - 5;
            }
            case "demote", "elect" -> {
                ServerPlayer sub = player(level, it.subject);
                int r = sub == null ? 0 : Regard.get(v, sub);
                s += it.kind.equals("demote") ? -r * 0.6 : r * 0.6 - 15;
                if (it.kind.equals("elect") && v == Elder.elder(level, bell)) {
                    s -= 20;
                }
            }
            default -> {
            }
        }
        // their own leanings
        for (String t : traits(v)) {
            s += switch (t) {
                case "cautious" -> it.kind.equals("law") || it.kind.equals("rename") ? -8 : it.kind.equals("banish") ? -10
                        : it.kind.equals("ally") || it.kind.equals("build") ? -5 : 0;
                case "frugal" -> it.arg.equals("tax+") ? -20 : it.arg.equals("tax-") ? 15 : it.kind.equals("ally") ? -15 : 0;
                case "kind" -> it.kind.equals("banish") ? -25 : it.kind.equals("pardon") ? 12 : it.kind.equals("target") ? -8
                        : it.kind.equals("untarget") ? 6 : it.kind.equals("targets") ? -4
                        : it.arg.equals("fines+") || it.kind.equals("demote") ? -10 : 0;
                case "bold" -> it.kind.equals("ally") ? 12 : it.kind.equals("build") ? 10 : it.arg.equals("posture1") ? 10
                        : it.kind.equals("rename") ? 10 : 0;
                case "stern" -> it.arg.equals("fines+") ? 15 : it.kind.equals("banish") ? 10 : it.arg.equals("curfew-") ? 8
                        : it.kind.equals("pardon") ? -15 : it.kind.equals("target") ? 8 : it.kind.equals("untarget") ? -6
                        : it.kind.equals("targets") ? 4 : 0;
                case "loyal" -> !pr.byPlayer && Elder.elder(level, bell) != null
                        && pr.by.equals(Elder.elder(level, bell).getUUID().toString()) ? 15 : 0;
                default -> 0;
            };
        }
        // and a little of their mood that day
        long seed = v.getUUID().getMostSignificantBits() ^ (level.getDayTime() / 24000L) * 31 ^ it.label.hashCode();
        s += new java.util.Random(seed).nextInt(21) - 10;
        return s;
    }

    // ---------------------------------------------------------------- players' sway

    /** Arguments made before the vote: "day|villager|item" → player → the points it was worth (one per player). */
    private static final Map<String, Map<UUID, Integer>> ARGUED = new HashMap<>();
    /** Villagers given something fine on a vote day: "day|villager|player". */
    private static final Set<String> FAVOUR = new HashSet<>();
    /** The most all of one player's sway can move one villager. */
    static final int SWAY_CAP = 30;

    private static String itemKey(Item it) {
        return it.kind + ":" + it.arg + ":" + it.subject;
    }

    private static long today(ServerLevel level) {
        return level.getDayTime() / 24000L;
    }

    /** Yesterday's arguments and favours are forgotten. */
    private static void forgetOld(ServerLevel level) {
        String pre = today(level) + "|";
        ARGUED.keySet().removeIf(k -> !k.startsWith(pre));
        FAVOUR.removeIf(k -> !k.startsWith(pre));
    }

    /**
     * How far the players move this villager on the item: each one's vote (if they've cast it, by how the villager
     * regards them and their standing, up to 20, and away from it when they're disliked), their argument (up to 12),
     * and a gift that day (10, toward the side they've taken); 30 at most from any one player.
     */
    private static double sway(ServerLevel level, BlockPos bell, Mob v, Item it, Map<UUID, Integer> cast) {
        long day = today(level);
        Map<UUID, Integer> argued = ARGUED.getOrDefault(day + "|" + v.getUUID() + "|" + itemKey(it), Map.of());
        Set<UUID> who = new HashSet<>(argued.keySet());
        if (cast != null) {
            for (Map.Entry<UUID, Integer> en : cast.entrySet()) {
                if (en.getValue() != 0 && level.getServer().getPlayerList().getPlayer(en.getKey()) != null) {
                    who.add(en.getKey());
                }
            }
        }
        double total = 0;
        for (UUID id : who) {
            int c = cast == null ? 0 : cast.getOrDefault(id, 0);
            int a = argued.getOrDefault(id, 0);
            double x = a;
            ServerPlayer p = level.getServer().getPlayerList().getPlayer(id);
            if (c != 0 && p != null) {
                x += c * Math.max(-20, Math.min(20, Regard.get(v, p) * 0.12 + Standing.get(level, bell, p) * 0.08));
            }
            int dir = c != 0 ? c : Integer.signum(a);
            if (dir != 0 && FAVOUR.contains(day + "|" + v.getUUID() + "|" + id)) {
                x += 10 * dir;
            }
            total += Math.max(-SWAY_CAP, Math.min(SWAY_CAP, x));
        }
        return total;
    }

    /** An item on today's vote, with the proposal it's part of. */
    record Due(Proposal pr, Item it) {
    }

    /** What the village votes on today (empty when there's no vote today, or it's been and gone). */
    static List<Due> todays(ServerLevel level, BlockPos bell) {
        if (bell == null) {
            return List.of();
        }
        Session s = LIVE.get(Builds.vkey(level, Crimes.main(level, bell)));
        List<Proposal> prs;
        if (s != null) {
            prs = s.prs;
        } else {
            long day = today(level), tod = level.getDayTime() % 24000L;
            if (tod > voteTime(level, bell) + 3000) {
                return List.of();
            }
            prs = scheduled(book(level, bell)).stream().filter(x -> x.day == day).toList();
        }
        List<Due> out = new ArrayList<>();
        for (Proposal pr : prs) {
            for (Item it : pr.items) {
                out.add(new Due(pr, it));
            }
        }
        return out;
    }

    /** Is there a vote today this villager may take part in (so they'll talk about it)? */
    static boolean talksVote(ServerLevel level, BlockPos bell, Mob v) {
        return bell != null && !v.isBaby() && Laws.mayVote(level, bell, v) && !todays(level, bell).isEmpty();
    }

    /** Where they stand on today's item n: {what they say (no "~"), the bar's notch -50..50}, or null. */
    static Object[] intention(ServerLevel level, BlockPos bell, Mob v, int n) {
        List<Due> d = todays(level, bell);
        if (n < 0 || n >= d.size()) {
            return null;
        }
        Due x = d.get(n);
        Session s = LIVE.get(Builds.vkey(level, Crimes.main(level, bell)));
        boolean now = s != null && s.pr == x.pr() && s.idx >= 0 && s.idx < x.pr().items.size() && s.pr.items.get(s.idx) == x.it();
        double sc = lean(level, bell, v, x.pr(), x.it()) + sway(level, bell, v, x.it(), now ? s.cast : null);
        int bar = (int) Math.round(Math.max(-50, Math.min(50, sc)));
        java.util.Random r = new java.util.Random();
        String line;
        if (!x.it().result.isEmpty()) {
            line = "That's been settled: " + x.it().result.toLowerCase(java.util.Locale.ROOT) + ".";
        } else if (now && s.cast.containsKey(v.getUUID())) {
            line = s.cast.get(v.getUUID()) > 0 ? "I voted aye." : "I voted nay.";
        } else if (!x.pr().byPlayer && x.pr().by.equals(v.getUUID().toString())) {
            line = "I proposed it. Of course I'm for it.";
        } else if (sc >= 100 || sc <= -100) {
            line = sc > 0 ? "It's about me. I'm for it, naturally." : "Vote against myself? Hardly.";
        } else {
            String[][] say = {
                    {"I'll vote against it.", "Not a chance. I'm against it.", "I'm against it, and that's that."},
                    {"I may vote against it.", "I'm not sure about it. Leaning against.", "I don't much like it."},
                    {"I'm undecided.", "I haven't made up my mind.", "I could go either way."},
                    {"I may vote for it.", "I'm leaning towards it.", "I think I'm for it."},
                    {"I'll vote for it.", "I'm for it, no question.", "Aye, I'm for it."}};
            int band = sc <= -30 ? 0 : sc < -10 ? 1 : sc <= 10 ? 2 : sc < 30 ? 3 : 4;
            line = say[band][r.nextInt(3)];
        }
        return new Object[] {line, bar};
    }

    /** What the model is told when judging an argument to this villager: the village's situation, and who they are. */
    static String facts(ServerLevel level, BlockPos bell, Mob v, int n) {
        List<Due> d = todays(level, bell);
        if (n < 0 || n >= d.size()) {
            return "";
        }
        Due x = d.get(n);
        StringBuilder sb = new StringBuilder();
        sb.append("Proposed by ").append(x.pr().byName).append(". The village has ").append(Treasury.balance(level, bell))
                .append(" emeralds in its treasury").append(Threats.active(level, bell) ? " and is under threat" : ", no threat")
                .append(", and ").append(Math.max(0, free(level, bell))).append(" free beds.");
        Set<String> tr = traits(v);
        if (!tr.isEmpty()) {
            sb.append(" This villager is ").append(String.join(", ", tr)).append(".");
        }
        return sb.toString().replace('|', '/');
    }

    /** Has this player argued item n with this villager today? */
    static boolean argued(ServerLevel level, BlockPos bell, Mob v, ServerPlayer p, int n) {
        List<Due> d = todays(level, bell);
        return n >= 0 && n < d.size() && ARGUED.getOrDefault(today(level) + "|" + v.getUUID() + "|" + itemKey(d.get(n).it()),
                Map.of()).containsKey(p.getUUID());
    }

    /**
     * A player's argument about item n, as the model judged it: side 1 for, -1 against, 0 neither; grade strong, fair,
     * weak or rude ("x": it couldn't be judged). What the villager says to it (no "~").
     */
    static String argue(ServerLevel level, BlockPos bell, Mob v, ServerPlayer p, int n, int side, String grade) {
        List<Due> d = todays(level, bell);
        if (n < 0 || n >= d.size() || !d.get(n).it().result.isEmpty()) {
            return "It's too late for that now.";
        }
        if (grade.equals("x")) {
            return "I'm not sure what you mean.";
        }
        forgetOld(level);
        Map<UUID, Integer> m = ARGUED.computeIfAbsent(today(level) + "|" + v.getUUID() + "|" + itemKey(d.get(n).it()),
                k -> new HashMap<>());
        if (m.containsKey(p.getUUID())) {
            return "You've made your case. I'll think on it.";
        }
        side = Integer.signum(side);
        boolean silver = Omens.has(p, ModEffects.SILVER_TONGUE); // a blessing from the silver sparks: lesser points carry more
        int pts = switch (grade) {
            case "strong" -> 12 * side;
            case "fair" -> (silver ? 9 : 6) * side;
            case "weak" -> (silver ? 3 : 0) * side;
            case "rude" -> -5 * side;
            default -> 0;
        };
        double before = lean(level, bell, v, d.get(n).pr(), d.get(n).it()) + sway(level, bell, v, d.get(n).it(), null);
        m.put(p.getUUID(), pts);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} argued with {} on \"{}\": {} {} = {} points; leaning {} -> {}",
                p.getName().getString(), v.getName().getString(), d.get(n).it().label, side > 0 ? "for" : side < 0 ? "against"
                        : "neither", grade, pts, Math.round(before), Math.round(before + pts));
        java.util.Random r = new java.util.Random();
        if (grade.equals("rude")) {
            return r.nextBoolean() ? "Mind your tongue." : "Is that how you'd win me over?";
        }
        if (pts == 0) {
            return r.nextBoolean() ? "That doesn't change my mind." : "I'm not convinced.";
        }
        return grade.equals("strong") ? (r.nextBoolean() ? "That's a good point." : "Hm. You may be right.")
                : (r.nextBoolean() ? "There's something in that." : "I'll grant you that.");
    }

    /** Something fine given on a vote day: the villager is more open to the giver's side today. */
    static void favour(ServerLevel level, BlockPos bell, Mob v, ServerPlayer p) {
        if (!todays(level, bell).isEmpty()) {
            forgetOld(level);
            FAVOUR.add(today(level) + "|" + v.getUUID() + "|" + p.getUUID());
        }
    }

    // ---------------------------------------------------------------- effects

    private static void apply(ServerLevel level, BlockPos bell, Proposal pr, Item it) {
        String place = Standing.placeName(level, bell);
        switch (it.kind) {
            case "law" -> {
                Laws.Book l = Laws.of(level, bell);
                switch (it.arg) {
                    case "tax+" -> l.tax = Math.min(20, l.tax + 5);
                    case "tax-" -> l.tax = Math.max(0, l.tax - 5);
                    case "fines+" -> l.fines = Math.min(2, l.fines + 1);
                    case "fines-" -> l.fines = Math.max(0, l.fines - 1);
                    case "curfew-" -> l.curfew = Math.max(0, l.curfew - 1);
                    case "curfew+" -> l.curfew = Math.min(2, l.curfew + 1);
                    case "posture1" -> l.posture = 1;
                    case "posture0" -> l.posture = 0;
                    case "voting0", "voting1", "voting2" -> l.voting = it.arg.charAt(6) - '0';
                    default -> {
                    }
                }
            }
            case "ally" -> {
                String[] a = it.arg.split("\\|", 2);
                String why = Recruits.decree(level, bell, a[0], a.length > 1 ? a[1] : "", it.subjectName);
                if (why != null) {
                    Treasury.note(level, bell, "Recruiting " + it.subjectName + " passed, but " + why);
                }
            }
            case "build" -> {
                if (it.arg.equals("lights")) {
                    Lights.more(level, bell);
                } else {
                    Builds.wishFor(level, bell, it.arg, pr.byName);
                }
            }
            case "banish" -> {
                Mob m = mob(level, it.subject);
                Roles.vacate(it.subject);
                if (m != null && m.isAlive()) {
                    tell(level, bell, it.subjectName + " packs up and leaves " + place + ".", ChatFormatting.YELLOW);
                    level.sendParticles(net.minecraft.core.particles.ParticleTypes.POOF, m.getX(), m.getY() + 1, m.getZ(),
                            12, 0.3, 0.5, 0.3, 0.02);
                    m.discard();
                }
            }
            case "rename" -> Standing.rename(level, bell, it.arg, "by a vote " + pr.byName + " called");
            case "demote" -> Rank.demote(level, bell, it.subject);
            case "elect" -> Rank.elect(level, bell, it.subject, it.subjectName);
            case "ptitle" -> {
                ServerPlayer p = player(level, it.subject);
                if (p != null) {
                    Roles.grantVoted(level, bell, it.arg, p);
                }
            }
            case "pardon" -> Jails.pardon(level, bell, it.subject);
            case "target", "untarget" -> Targets.apply(level, bell, it.arg, it.kind.equals("target"));
            case "targets" -> Targets.applyList(level, bell, it.arg);
            case "title" -> {
                Mob m = mob(level, it.subject);
                if (m != null && m.isAlive()) {
                    Roles.grant(level, bell, it.arg, m);
                    ServerPlayer p = pr.byPlayer ? player(level, pr.by) : null;
                    if (p != null) {
                        Regard.adjust(m, p, LifeSettings.get().titleRegard); // they put the village's trust in them
                    }
                }
            }
            default -> {
            }
        }
        LifeState.save();
    }

    /** A title vote that fails still warms the villager a little to the player who proposed them. */
    private static void failed(ServerLevel level, Proposal pr, Item it) {
        if (it.kind.equals("title") && pr.byPlayer) {
            Mob m = mob(level, it.subject);
            ServerPlayer p = player(level, pr.by);
            if (m != null && p != null) {
                Regard.adjust(m, p, 2);
            }
        }
    }

    // ---------------------------------------------------------------- proposing

    /** A player calls (or adds to) a vote; null when it's done, else why not. */
    static String propose(ServerLevel level, BlockPos bell, ServerPlayer p, Item it) {
        if (!Laws.mayVote(level, bell, p)) {
            return "Here only " + Laws.voters(level, bell) + " may ask for a vote.";
        }
        Book b = book(level, bell);
        String vk = Builds.vkey(level, Crimes.main(level, bell));
        if (LIVE.containsKey(vk)) {
            return "The village is voting now.";
        }
        long day = level.getDayTime() / 24000L, tod = level.getDayTime() % 24000L;
        long voteDay = !b.queue.isEmpty() ? b.queue.get(0).day
                : tod < voteTime(level, bell) - GATHER - 800 && !holiday(level) ? day : day + 1;
        if (it.kind.equals("pardon") && !Jails.beforeTrial(level, voteDay)) {
            return "Too late for a pardon: the prisoners face Trial Day first.";
        }
        Proposal same = ofKind(b, it.kind);
        if (same != null) {
            if (!mine(same, p)) {
                return same.byName + " has proposed to " + kindName(same.kind) + " already: one proposal of each kind a vote.";
            }
            if (same.items.size() >= MAX_ITEMS) {
                return "A proposal takes " + MAX_ITEMS + " items at most.";
            }
            for (Item o : same.items) {
                if (o.label.equals(it.label)) {
                    return "That's on the vote already.";
                }
            }
        } else if (b.queue.size() >= MAX_KINDS) {
            return "Maximum votes for " + (voteDay == day ? "today" : "tomorrow") + ": " + MAX_KINDS + " proposals.";
        }
        String no = elderAllows(level, bell, p, it);
        if (no != null) {
            return no;
        }
        if (same != null) {
            same.items.add(it);
            LifeState.save();
            return null;
        }
        Proposal pr = new Proposal();
        pr.by = p.getUUID().toString();
        pr.byName = p.getName().getString();
        pr.byPlayer = true;
        pr.kind = it.kind;
        pr.items.add(it);
        pr.day = voteDay;
        b.queue.add(pr);
        LifeState.save();
        Treasury.note(level, bell, pr.byName + " called a vote to " + kindName(pr.kind) + ", "
                + (pr.day == day ? "this afternoon" : "tomorrow afternoon"));
        return null;
    }

    /** Turned down today: player|village -> day. */
    private static final Map<String, Long> REFUSED = new HashMap<>();

    /**
     * A resident (not an Advisor) asking a villager elder for a vote: the elder agrees readily to what the village
     * needs, and the better the village thinks of them, the more readily; what it doesn't need, from someone it
     * doesn't think much of, rarely. Turned down, they can ask again tomorrow. Null when it goes ahead.
     */
    private static String elderAllows(ServerLevel level, BlockPos bell, ServerPlayer p, Item it) {
        Mob elder = Elder.elder(level, bell);
        if (Rank.atLeast(level, bell, p, Rank.ADVISOR) || Rank.elderPlayer(level, bell) != null || elder == null) {
            return null;
        }
        long day = level.getDayTime() / 24000L;
        String k = p.getUUID() + "|" + Builds.vkey(level, Crimes.main(level, bell));
        String who = elder.getName().getString();
        if (REFUSED.getOrDefault(k, -1L) == day) {
            return who + " has turned down a vote of yours today. Ask again tomorrow.";
        }
        int need = need(level, bell, it), regard = Crimes.villageRegard(level, bell, p);
        double chance = Math.max(0.05, Math.min(0.95, 0.3 + need / 40.0 + regard / 120.0));
        if (level.random.nextDouble() < chance) {
            return null;
        }
        REFUSED.put(k, day);
        return who + " won't put that to a vote" + (need <= 0 ? ": the village has no need of it." : ", not today.");
    }

    /** A player Elder refuses another player's proposal before the vote: it's dropped, and they're told. */
    private static void deny(ServerLevel level, BlockPos bell, ServerPlayer p, String kind) {
        if (!p.getUUID().toString().equals(Rank.elderPlayer(level, bell))
                || LIVE.containsKey(Builds.vkey(level, Crimes.main(level, bell)))) {
            return;
        }
        Book b = book(level, bell);
        Proposal pr = ofKind(b, kind);
        if (pr == null || !pr.byPlayer || mine(pr, p)) {
            return;
        }
        b.queue.remove(pr);
        LifeState.save();
        String what = kindName(pr.kind);
        Treasury.note(level, bell, p.getName().getString() + " refused " + pr.byName + "'s vote to " + what);
        Works.say(p, "You kept " + pr.byName + "'s proposal to " + what + " from the vote.", ChatFormatting.YELLOW);
        ServerPlayer by = player(level, pr.by);
        if (by != null) {
            Works.say(by, "The Elder, " + p.getName().getString() + ", won't put your proposal to " + what + " to a vote.",
                    ChatFormatting.RED);
        }
    }

    /** The player takes back what they proposed (of one kind, or all of it) before the vote's held. */
    static boolean withdraw(ServerLevel level, BlockPos bell, ServerPlayer p, String kind) {
        Book b = book(level, bell);
        if (LIVE.containsKey(Builds.vkey(level, Crimes.main(level, bell)))
                || !b.queue.removeIf(x -> mine(x, p) && (kind == null || x.kind.equals(kind)))) {
            return false;
        }
        LifeState.save();
        Treasury.note(level, bell, p.getName().getString() + " withdrew " + (kind == null ? "their proposals"
                : "their proposal to " + kindName(kind)));
        return true;
    }

    /** In the evening, a villager may want the village to vote on something tomorrow. */
    private static void villagerProposes(ServerLevel level, BlockPos bell, Book b, long day) {
        java.util.Random rng = new java.util.Random();
        List<Item> best = new ArrayList<>();
        int top = 0;
        // allies the village needs, and can pay for
        List<Item> allies = new ArrayList<>();
        int allyTop = 0;
        for (Item it : allyItems()) {
            int n = need(level, bell, it);
            if (n >= 15) {
                allies.add(it);
                allyTop = Math.max(allyTop, n);
            }
        }
        if (allyTop > top) {
            top = allyTop;
            best = allies.subList(0, Math.min(MAX_ITEMS, allies.size()));
        }
        // a house when there aren't beds enough
        if (free(level, bell) <= 0 && LifeState.data.wishes.get(Builds.vkey(level, Crimes.main(level, bell))) == null
                && 25 > top) {
            top = 25;
            best = List.of(buildItems().get(0));
        }
        // more lights, after horde nights
        if (Lights.wanted(level, bell, day) && 30 > top) {
            top = 30;
            best = List.of(buildItems().get(3));
        }
        // a law, when a player Elder holds the laws (a villager elder just decrees it)
        if (Rank.elderPlayer(level, bell) != null) {
            List<Item> laws = new ArrayList<>();
            int lawTop = 0;
            for (Item it : lawItems(level, bell)) {
                int n = need(level, bell, it);
                if (n >= 20) {
                    laws.add(it);
                    lawTop = Math.max(lawTop, n);
                }
            }
            if (lawTop > top) {
                top = lawTop;
                best = laws.subList(0, Math.min(MAX_ITEMS, laws.size()));
            }
        }
        // rarely, a soft heart for one of the prisoners before Trial Day
        if (top < 15 && rng.nextInt(6) == 0) {
            Item pd = Jails.pardonSuggestion(level, bell, day + 1);
            if (pd != null) {
                top = 15;
                best = List.of(pd);
            }
        }
        // uncommonly, a pest or a killer to be targeted (or an old target dropped)
        if (top < 15 && rng.nextInt(8) == 0) {
            Item ti = Targets.suggestion(level, bell);
            if (ti != null && need(level, bell, ti) >= 0) {
                top = 15;
                best = List.of(ti);
            }
        }
        // very rarely, someone thinks the village deserves a new name
        if (top < 15 && rng.nextInt(60) == 0) {
            String n = Settlements.randomName();
            top = 15;
            best = List.of(item("rename", n, null, null, "Rename the village " + n));
        }
        // now and then, an honour for a well-suited neighbour
        if (top < 15 && rng.nextInt(4) == 0) {
            Item t = Roles.titleSuggestion(level, bell);
            if (t != null) {
                top = 15;
                best = List.of(t);
            }
        }
        if (top < 15 || top < 25 && rng.nextBoolean() || b.queue.size() >= MAX_KINDS || ofKind(b, best.get(0).kind) != null) {
            return;
        }
        Mob elder = Elder.elder(level, bell);
        List<Villager> folk = new ArrayList<>(Laws.folk(level, bell));
        folk.remove(elder);
        folk.removeIf(v -> v.isSleeping() || !Laws.mayVote(level, bell, v));
        if (folk.isEmpty()) {
            return;
        }
        Villager by = folk.get(rng.nextInt(folk.size()));
        Proposal pr = new Proposal();
        pr.by = by.getUUID().toString();
        pr.byName = by.getName().getString();
        pr.kind = best.get(0).kind;
        pr.items = new ArrayList<>(best);
        pr.day = day + 1;
        if (best.get(0).arg.equals("lights")) {
            Lights.proposed(level, bell, day);
        }
        String what = String.join(", ", pr.items.stream().map(i -> i.label).toList());
        String elderId = Rank.elderPlayer(level, bell);
        if (elderId == null) {
            schedule(level, bell, b, pr, what);
            return;
        }
        int ask = Laws.of(level, bell).requests;
        if (ask == 1) {
            schedule(level, bell, b, pr, what);
            return;
        }
        ServerPlayer el = player(level, elderId);
        if (ask == 2 || el == null || el.level() != level
                || el.blockPosition().distSqr(Crimes.main(level, bell)) > 96 * 96) {
            return; // the Elder isn't about to ask (or turns every request down): no vote tomorrow
        }
        pr.state = "asking";
        pr.askedDay = level.getDayTime() / 24000L;
        b.queue.add(pr);
        LifeState.save();
        ASKING.put(by.getUUID(), el.getUUID());
        Builds.keepFor(level, by, el.blockPosition(), el.blockPosition(), 400);
        VillagesRebuiltApi.fire(by, el, "vote_request", what);
        Works.say(el, Msg.g(by.getName().getString()) + " wants tomorrow's vote to decide: " + what
                + ". " + Msg.hint("Answer them by talking to them (@" + by.getName().getString() + " ...). It lapses at nightfall."),
                ChatFormatting.GOLD);
    }

    private static void schedule(ServerLevel level, BlockPos bell, Book b, Proposal pr, String what) {
        pr.state = "scheduled";
        if (!b.queue.contains(pr)) {
            b.queue.add(pr);
        }
        LifeState.save();
        Treasury.note(level, bell, pr.byName + " called a vote for tomorrow: " + what);
        tell(level, bell, Msg.g(pr.byName) + " has called a vote for " + Msg.g("tomorrow afternoon") + ": " + what + ".",
                ChatFormatting.GOLD);
    }

    /** The Elder answers a villager's request (1 yes, -1 no, 0 couldn't tell); what to tell them. */
    static String answer(ServerPlayer p, UUID mob, int verdict) {
        if (!(p.level() instanceof ServerLevel level) || !p.getUUID().equals(ASKING.get(mob))) {
            return null;
        }
        if (verdict == 0) {
            return "(Couldn't tell if that was a yes or a no.)";
        }
        ASKING.remove(mob);
        Mob m = level.getEntity(mob) instanceof Mob mm ? mm : null;
        BlockPos bell = m == null ? null : Crimes.bell(level, m.blockPosition(), 96);
        if (bell == null) {
            return null;
        }
        Book b = book(level, bell);
        Proposal pr = null;
        for (Proposal x : b.queue) {
            if ("asking".equals(x.state) && x.by.equals(mob.toString())) {
                pr = x;
            }
        }
        if (pr == null) {
            return null;
        }
        String what = String.join(", ", pr.items.stream().map(i -> i.label).toList());
        if (verdict > 0) {
            schedule(level, bell, b, pr, what);
            return "You allowed " + pr.byName + "'s vote.";
        }
        b.queue.remove(pr);
        LifeState.save();
        Treasury.note(level, bell, p.getName().getString() + " turned down " + pr.byName + "'s vote (" + what + ")");
        if (m != null) {
            Regard.adjust(m, p, -1);
        }
        return "You turned down " + pr.byName + "'s vote.";
    }

    static boolean asking(UUID mob, UUID player) {
        return player.equals(ASKING.get(mob));
    }

    /** The villagers asking this player (the Elder) for tomorrow's vote. */
    static List<UUID> askingOf(UUID player) {
        List<UUID> out = new ArrayList<>();
        ASKING.forEach((mob, pl) -> {
            if (pl.equals(player)) {
                out.add(mob);
            }
        });
        return out;
    }

    // ---------------------------------------------------------------- the vote itself

    private static void tell(ServerLevel level, BlockPos bell, String msg, ChatFormatting c) {
        for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(160, 64, 160))) {
            // GOLD means an ordinary message: white with its markup; other colours stay whole-message colours
            pl.sendSystemMessage(c == ChatFormatting.GOLD ? Msg.of(msg) : Component.literal(msg).withStyle(c));
        }
    }

    private static void speak(ServerLevel level, BlockPos bell, String who, String line) {
        speak(level, bell, who, null, line);
    }

    /** A line said at the vote: in chat, and in a bubble over the speaker's head (when it's a mob and Action Text's in). */
    private static void speak(ServerLevel level, BlockPos bell, String who, Mob by, String line) {
        speakAt(level, bell, who, by, line);
    }

    /** A line said aloud somewhere (a vote, a trial): in chat for those within earshot, and in a bubble over the speaker. */
    static void speakAt(ServerLevel level, BlockPos at, String who, Mob by, String line) {
        for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(at).inflate(48, 24, 48))) {
            pl.sendSystemMessage(Component.literal("[" + who + "] ").withStyle(ChatFormatting.GOLD)
                    .append(Msg.of(line)));
            if (by != null && by.isAlive() && by.level() == level && pl.distanceToSqr(by) < 64 * 64) {
                io.github.highverve.villagesrebuilt.ui.Net.say(pl, by, line);
            }
        }
    }

    /** The Elder, if they're a villager and at (or near) the bell to read the vote; else null. */
    private static Mob reader(ServerLevel level, BlockPos bell) {
        return elderNear(level, bell, bell, 24);
    }

    /** The village's Elder, if they're a villager and within {@code r} blocks of {@code at}; else null. */
    static Mob elderNear(ServerLevel level, BlockPos bell, BlockPos at, int r) {
        Mob e = Rank.elderPlayer(level, bell) != null ? null : Elder.elder(level, bell); // a player Elder speaks for themself
        return e != null && e.isAlive() && e.blockPosition().distSqr(at) < r * r ? e : null;
    }

    private static boolean fighting(Mob m) {
        return m.getLastHurtByMob() != null && m.tickCount - m.getLastHurtByMobTimestamp() < 200
                || m.getTarget() != null && m.getTarget().isAlive();
    }

    /** Grown villagers and guards who can come to the bell. */
    private static List<Mob> able(ServerLevel level, BlockPos bell, double r) {
        List<Mob> out = new ArrayList<>();
        for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(bell).inflate(r, 24, r),
                m -> m.isAlive() && !m.isBaby() && !m.isSleeping() && (m instanceof Villager || GuardCompat.isGuard(m)))) {
            if (!fighting(m) && !Orders.has(m.getUUID())) {
                out.add(m);
            }
        }
        return out;
    }

    /** How near the bell a villager (or guard) must stand for their vote to count. */
    static final double AT_BELL = 12;

    private static boolean atBell(Mob m, BlockPos bell) {
        return m.distanceToSqr(bell.getX() + 0.5, bell.getY(), bell.getZ() + 0.5) <= AT_BELL * AT_BELL;
    }

    /** A place to stand near the bell: on the ground a few blocks from it, not on the bell's own post. */
    private static BlockPos spotNear(ServerLevel level, BlockPos bell, java.util.Random rng) {
        for (int i = 0; i < 6; i++) {
            int dx = rng.nextInt(9) - 4, dz = rng.nextInt(9) - 4;
            if (Math.abs(dx) + Math.abs(dz) < 2) {
                continue;
            }
            BlockPos g = Builds.groundAtPublic(level, bell.getX() + dx, bell.getZ() + dz);
            if (g != null && Math.abs(g.getY() + 1 - bell.getY()) <= 4) {
                return g.above();
            }
        }
        return bell.offset(2, 0, 2);
    }

    /**
     * Calls everyone able to the bell (and keeps calling, so late-comers come too). The ones already standing near a
     * spot keep it; work, errands and visits leave them be until the vote's over.
     */
    private static void gather(ServerLevel level, Session s, long ticks) {
        java.util.Random rng = new java.util.Random();
        List<Mob> called = able(level, s.bell, 96);
        for (Proposal pr : s.prs) { // whoever called a vote comes to it, however far off or busy
            Mob by = pr.byPlayer ? null : mob(level, pr.by);
            if (by != null && by.isAlive() && !by.isSleeping() && !fighting(by) && !called.contains(by)) {
                called.add(by);
            }
        }
        for (Mob m : called) {
            if (!Laws.mayVote(level, s.bell, m)) {
                continue; // no say in it: they get on with their day
            }
            boolean fresh = s.gathered.add(m.getUUID());
            GATHERED.add(m.getUUID());
            boolean near = m.distanceToSqr(s.bell.getX() + 0.5, s.bell.getY(), s.bell.getZ() + 0.5) <= 36;
            if (m instanceof Villager v) {
                BlockPos spot = fresh || !near ? spotNear(level, s.bell, rng) : v.blockPosition();
                v.getBrain().eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
                Builds.keepFor(level, v, spot, s.bell, (int) ticks);
            } else if (!near) {
                BlockPos spot = spotNear(level, s.bell, rng);
                m.getNavigation().moveTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, 0.6);
            }
        }
    }

    /** Of those who may vote and could come, the share standing at the bell now (-1 if nobody may). */
    private static double turnout(ServerLevel level, BlockPos bell) {
        int may = 0, here = 0;
        for (Mob m : able(level, bell, 96)) {
            if (Laws.mayVote(level, bell, m)) {
                may++;
                if (atBell(m, bell)) {
                    here++;
                }
            }
        }
        return may == 0 ? -1 : here / (double) may;
    }

    private static final String[] MORE = {"Quite a crowd today!", "More of us than usual. Good to see.",
            "Everyone's come out for this one.", "Busier than most votes, this."};
    private static final String[] FEWER = {"Thin turnout today.", "Fewer of us than usual.", "Where is everyone?",
            "Not many came for this one."};
    private static final String[] USUAL = {"About the usual crowd.", "The usual faces.", "Much the same turnout as ever."};

    /** Half an hour before voting, someone at the bell remarks on the turnout against what the village is used to. */
    private static void remark(ServerLevel level, Session s) {
        double now = turnout(level, s.bell);
        List<Mob> here = new ArrayList<>();
        for (Mob m : able(level, s.bell, AT_BELL)) {
            if (m instanceof Villager && Laws.mayVote(level, s.bell, m) && atBell(m, s.bell)) {
                here.add(m);
            }
        }
        if (now < 0 || here.isEmpty()) {
            return;
        }
        Book b = book(level, s.bell);
        java.util.Random r = new java.util.Random();
        String line;
        if (b.turnouts == 0) {
            line = now >= 0.75 ? "Nearly everyone's here." : now <= 0.35 ? "Not many of us yet." : "A fair crowd so far.";
        } else if (now >= b.turnout + 0.15) {
            line = MORE[r.nextInt(MORE.length)];
        } else if (now <= b.turnout - 0.15) {
            line = FEWER[r.nextInt(FEWER.length)];
        } else {
            line = USUAL[r.nextInt(USUAL.length)];
        }
        Mob who = here.get(r.nextInt(here.size()));
        speak(level, s.bell, who.getName().getString(), who, line);
    }

    /** As voting begins: the turnout goes into what the village is used to (the last ten votes or so weigh most). */
    private static void noteTurnout(ServerLevel level, Session s) {
        double now = turnout(level, s.bell);
        if (now < 0) {
            return;
        }
        Book b = book(level, s.bell);
        int n = Math.min(b.turnouts, 9);
        b.turnout = (b.turnout * n + now) / (n + 1);
        b.turnouts++;
        LifeState.save();
    }

    /** The vote's over (or given up): everyone goes back to their day. */
    private static void disperse(Session s) {
        for (UUID id : s.gathered) {
            Builds.letGo(id);
            GATHERED.remove(id);
        }
        s.gathered.clear();
    }

    private static List<ServerPlayer> present(ServerLevel level, BlockPos bell) {
        return level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(24, 12, 24), p -> !p.isSpectator());
    }

    /** A player's vote (1 yes, -1 no, 0 couldn't tell); what to tell them. */
    static String cast(ServerPlayer p, int verdict) {
        Session s = sessionNear(p);
        if (s == null) {
            return "There's no vote at the bell just now.";
        }
        if (s.idx < 0 && p.level() instanceof ServerLevel lv) {
            return "The villagers are still gathering: voting begins at " + Laws.clock(voteTime(lv, s.bell)) + ".";
        }
        if (p.level() instanceof ServerLevel lv && !Laws.mayVote(lv, s.bell, p)) {
            return "Here only " + Laws.voters(lv, s.bell) + " may vote.";
        }
        if (verdict == 0) {
            return "Couldn't tell if that was a yes or a no. Try \"@vote yes\" or \"@vote no\".";
        }
        if (s.pauseUntil > 0) {
            return "Wait for the next item to be read.";
        }
        s.cast.put(p.getUUID(), verdict);
        Item it = s.pr.items.get(s.idx);
        if (p.level() instanceof ServerLevel level) {
            speak(level, s.bell, p.getName().getString(), verdict > 0 ? "Aye." : "Nay.");
            refresh(level, s);
        }
        return "You voted " + (verdict > 0 ? "for" : "against") + ": " + it.label + ".";
    }

    /** A player's vote is on its way (being read): the item waits a few seconds for it. */
    static void thinking(ServerPlayer p) {
        Session s = sessionNear(p);
        if (s != null && p.level() instanceof ServerLevel level) {
            s.thinkingUntil = level.getGameTime() + 200;
        }
    }

    private static Session sessionNear(Player p) {
        for (Session s : LIVE.values()) {
            if (p.level().dimension().location().toString().equals(s.vk.substring(0, s.vk.indexOf('|')))
                    && p.blockPosition().distSqr(s.bell) < 32 * 32) {
                return s;
            }
        }
        return null;
    }

    static boolean near(UUID player) {
        return nearVote.contains(player);
    }

    private static void startItem(ServerLevel level, Session s) {
        s.idx++;
        Item it = s.pr.items.get(s.idx);
        s.itemStart = level.getGameTime();
        s.spoken = 0;
        s.cast.clear();
        s.thinkingUntil = 0;
        // everyone near enough to be on their way; only those at the bell when their turn comes are counted
        List<Mob> v = able(level, s.bell, 40);
        v.removeIf(m -> !Laws.mayVote(level, s.bell, m));
        Mob elder = Elder.elder(level, s.bell);
        Mob by = s.pr.byPlayer ? null : mob(level, s.pr.by);
        boolean elderHere = v.remove(elder);
        v.remove(by);
        boolean byHere = by != null && by.isAlive() && !by.isSleeping() && Laws.mayVote(level, s.bell, by);
        Collections.shuffle(v);
        if (byHere) {
            if (atBell(by, s.bell)) {
                v.add(0, by); // the proposer speaks first
            } else {
                v.add(by); // still on the way: they speak near the end
            }
        }
        if (elderHere) {
            v.add(elder);
        }
        s.voters = v;
        if (s.pr.byPlayer) { // a player who proposed it is for it
            ServerPlayer pp = player(level, s.pr.by);
            if (pp != null && present(level, s.bell).contains(pp) && Laws.mayVote(level, s.bell, pp)) {
                s.cast.put(pp.getUUID(), 1);
            }
        }
        String reader = Rank.elderName(level, s.bell);
        int n = s.pr.items.size();
        String lead = n == 1 ? "" : s.idx == 0 ? "First, " : s.idx == n - 1 ? "And last, " : "Next, ";
        speak(level, s.bell, reader == null ? "Vote" : reader, reader(level, s.bell),
                lead + s.pr.byName + " proposes we " + said(it.label) + ". Who's for it?");
        s.line = capital(lead + s.pr.byName + " proposes we " + said(it.label) + ". Who's for it?");
        openBoxes(level, s);
    }

    /** An item's label as it's said aloud, mid-sentence: "Raise the tax to 15%" becomes "raise the tax to 15%". */
    static String said(String label) {
        String s = label.replace("Set the targets: ", "Set the targets to ");
        return s.isEmpty() ? s : Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    private static String capital(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static final String[] NUMBERS = {"none", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
            "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty"};

    /** A vote count as it's said: "four", or digits past twenty. */
    static String words(int n) {
        return n >= 0 && n < NUMBERS.length ? NUMBERS[n] : Integer.toString(n);
    }

    private static final String[] AYE = {"Aye.", "Aye!", "I'm for it.", "Yes.", "Aye, I say."};
    private static final String[] NAY = {"Nay.", "No.", "I'm against it.", "Nay, I say.", "Not for me."};

    private static void step(ServerLevel level, Session s) {
        long now = level.getGameTime(), tod = level.getDayTime() % 24000L;
        Book b = book(level, s.bell);
        if (s.idx < 0) {
            long at = voteTime(level, s.bell);
            boolean first = !s.announced;
            if (!s.announced) {
                s.announced = true;
                tell(level, s.bell, "**The villagers of " + Msg.g(Standing.placeName(level, s.bell)) + " gather at the bell to"
                        + " vote** (" + String.join("; ", s.prs.stream().map(x -> x.byName + " proposes to " + kindName(x.kind))
                        .toList()) + "). Voting begins at " + Msg.g(Laws.clock(at)) + ".", ChatFormatting.GOLD);
                level.playSound(null, s.bell, SoundEvents.BELL_BLOCK, SoundSource.BLOCKS, 2f, 1f);
            }
            if (first || (now / 20) % 5 == 0 || tod >= at) {
                gather(level, s, Math.max(200, at - tod) + (long) s.prs.stream().mapToInt(x -> x.items.size()).sum() * ITEM_TICKS + 200);
            }
            if (!s.remarked && tod >= at - 500 && tod < at) { // half an hour before
                s.remarked = true;
                remark(level, s);
            }
            if (tod >= at) {
                noteTurnout(level, s);
                startItem(level, s);
            }
            return;
        }
        if (s.pauseUntil > 0) {
            if (now < s.pauseUntil) {
                return; // the outcome is heard before the next item
            }
            s.pauseUntil = 0;
            next(level, s, b);
            return;
        }
        if ((now / 20) % 5 == 0) {
            int left = s.pr.items.size() - s.idx;
            for (int i = s.pi + 1; i < s.prs.size(); i++) {
                left += s.prs.get(i).items.size();
            }
            gather(level, s, (long) left * ITEM_TICKS + 200);
        }
        Item it = s.pr.items.get(s.idx);
        long t = now - s.itemStart;
        int spacing = (int) Math.max(12, Math.min(40, 360 / Math.max(1, s.voters.size())));
        while (s.spoken < s.voters.size() && t >= 60 + (long) s.spoken * spacing) {
            Mob m = s.voters.get(s.spoken++);
            if (!m.isAlive() || fighting(m) || m.isSleeping() || !atBell(m, s.bell)) {
                continue; // called away, or never made it to the bell: no vote
            }
            boolean yes = lean(level, s.bell, m, s.pr, it) + sway(level, s.bell, m, it, s.cast) > 0;
            s.cast.put(m.getUUID(), yes ? 1 : -1);
            java.util.Random r = new java.util.Random(m.getUUID().getLeastSignificantBits() + s.idx);
            speak(level, s.bell, m.getName().getString(), m, yes ? AYE[r.nextInt(AYE.length)] : NAY[r.nextInt(NAY.length)]);
            refresh(level, s);
        }
        boolean villagersDone = s.spoken >= s.voters.size();
        boolean playersDone = true;
        for (ServerPlayer p : present(level, s.bell)) {
            if (!s.cast.containsKey(p.getUUID()) && Laws.mayVote(level, s.bell, p)) {
                playersDone = false;
            }
        }
        boolean over = villagersDone && (playersDone && t >= 60 + (long) s.voters.size() * spacing + 40 || t >= ITEM_TICKS)
                && now >= s.thinkingUntil;
        if (!over) {
            return;
        }
        int yes = 0, no = 0;
        for (int c : s.cast.values()) {
            if (c > 0) {
                yes++;
            } else if (c < 0) {
                no++; // 0 is silent
            }
        }
        it.yes = yes;
        it.no = no;
        boolean passed = yes > no;
        it.result = (passed ? "Passed " : "Failed ") + yes + " to " + no;
        String reader = Rank.elderName(level, s.bell);
        String count = words(yes) + " to " + words(no);
        int pick = new java.util.Random().nextInt(2);
        String verdict = yes == no ? "It's a tie, " + count + ", so the motion to " + said(it.label) + " fails."
                : passed ? (pick == 0 ? "The motion to " + said(it.label) + " carries, " + count + "."
                        : "Then it's decided, " + count + ". We'll " + said(it.label) + ".")
                : (pick == 0 ? "The motion to " + said(it.label) + " fails, " + count + "."
                        : "Then we won't " + said(it.label) + ". " + capital(words(yes)) + " for, " + words(no) + " against.");
        speak(level, s.bell, reader == null ? "Vote" : reader, reader(level, s.bell), capital(verdict));
        s.line = capital(verdict);
        Treasury.note(level, s.bell, "Vote: " + it.label + " — " + it.result.toLowerCase(java.util.Locale.ROOT));
        b.past.add("Day " + (s.pr.day + 1) + ": " + it.label + " — " + it.result.toLowerCase(java.util.Locale.ROOT));
        while (b.past.size() > 40) {
            b.past.remove(0);
        }
        if (passed) {
            apply(level, s.bell, s.pr, it);
        } else {
            failed(level, s.pr, it);
        }
        boolean last = s.idx + 1 >= s.pr.items.size() && s.pi + 1 >= s.prs.size();
        if (last) {
            refresh(level, s); // the last outcome stays in the box until they leave it
            next(level, s, b);
            return;
        }
        s.pauseUntil = now + 80; // heard in the box a moment before the next item
        refresh(level, s);
    }

    /** On to the next item, the next proposal, or (all decided) the end of the vote. */
    private static void next(ServerLevel level, Session s, Book b) {
        if (s.idx + 1 < s.pr.items.size()) {
            startItem(level, s);
            return;
        }
        if (s.pi + 1 < s.prs.size()) { // the next proposal
            s.pr = s.prs.get(++s.pi);
            s.idx = -1;
            startItem(level, s);
            return;
        }
        // all decided: everyone goes back to their day
        disperse(s);
        b.queue.removeAll(s.prs);
        LifeState.save();
        LIVE.remove(s.vk);
        Dialogue.voteOver(level, s.vk, s.line);
    }

    // ---------------------------------------------------------------- the vote in the talk box

    /** Who the box sits beside: the one reading, else the proposer, else a voter at the bell. */
    private static Mob anchor(ServerLevel level, Session s) {
        Mob m = reader(level, s.bell);
        if (m == null && s.pr != null && !s.pr.byPlayer) {
            m = mob(level, s.pr.by);
        }
        if (m == null || !m.isAlive()) {
            m = null;
            for (Mob v : able(level, s.bell, AT_BELL)) {
                if (m == null || v.distanceToSqr(s.bell.getCenter()) < m.distanceToSqr(s.bell.getCenter())) {
                    m = v;
                }
            }
        }
        return m;
    }

    /** The vote's key (village), for the talk box to find it again. */
    static String sessionKey(ServerPlayer p) {
        Session s = sessionNear(p);
        return s == null ? null : s.vk;
    }

    /** The box's line and replies ({id, label, tip}) for this player, or null when there's no vote on. */
    static Object[] page(ServerLevel level, ServerPlayer p, String vk) {
        Session s = LIVE.get(vk);
        if (s == null || s.idx < 0 && s.pauseUntil == 0) {
            return null;
        }
        List<String[]> replies = new ArrayList<>();
        String line = s.line;
        boolean open = s.pauseUntil == 0 && s.idx >= 0;
        if (open) {
            int yes = 0, no = 0;
            for (int c : s.cast.values()) {
                if (c > 0) {
                    yes++;
                } else if (c < 0) {
                    no++;
                }
            }
            line += "\n\n" + (yes == 1 ? "1 aye" : yes + " ayes") + " \u00b7 " + (no == 1 ? "1 nay" : no + " nays");
            Integer mine = s.cast.get(p.getUUID());
            if (!Laws.mayVote(level, s.bell, p)) {
                String why = "Here only " + Laws.voters(level, s.bell) + " may vote";
                replies.add(new String[] {"vote:yes", "Yes", why});
                replies.add(new String[] {"vote:no", "No", why});
            } else {
                String done = mine == null ? "" : mine > 0 && mine(s.pr, p) ? "You proposed it" : mine > 0 ? "You said aye"
                        : mine < 0 ? "You said nay" : "You kept quiet";
                replies.add(new String[] {"vote:yes", "Yes", done});
                replies.add(new String[] {"vote:no", "No", done});
                replies.add(new String[] {"vote:silent", "Stay Silent", done});
            }
        }
        replies.add(new String[] {"vote:leave", "Leave", ""});
        return new Object[] {line, replies};
    }

    /** A reply in the box: aye, nay, silent, or leave (silent for the rest of today's vote). */
    static void choose(ServerPlayer p, String vk, String choice) {
        Session s = LIVE.get(vk);
        if (s == null || !(p.level() instanceof ServerLevel level)) {
            return;
        }
        switch (choice) {
            case "vote:yes", "vote:no" -> {
                if (s.idx >= 0 && s.pauseUntil == 0 && !s.cast.containsKey(p.getUUID())) {
                    String said = cast(p, choice.equals("vote:yes") ? 1 : -1);
                    p.displayClientMessage(Component.literal(said).withStyle(ChatFormatting.GRAY), true);
                }
            }
            case "vote:silent" -> {
                if (s.idx >= 0 && s.pauseUntil == 0 && !s.cast.containsKey(p.getUUID())) {
                    s.cast.put(p.getUUID(), 0);
                }
            }
            default -> { // leave
                s.left.add(p.getUUID());
                if (s.idx >= 0 && s.pauseUntil == 0) {
                    s.cast.putIfAbsent(p.getUUID(), 0);
                }
            }
        }
        refresh(level, s);
    }

    /** Shows the vote in the box of everyone who has it open (and opens it for whoever should have it now). */
    private static void refresh(ServerLevel level, Session s) {
        Mob a = anchor(level, s);
        for (ServerPlayer p : present(level, s.bell)) {
            if (Dialogue.atVote(p, s.vk)) {
                Dialogue.showVote(p, a, s.vk, false);
            }
        }
    }

    /** An item is read: the box opens by itself for those who may vote here (and haven't left today's vote). */
    private static void openBoxes(ServerLevel level, Session s) {
        Mob a = anchor(level, s);
        for (ServerPlayer p : present(level, s.bell)) {
            if (!Laws.mayVote(level, s.bell, p)) {
                continue;
            }
            if (s.left.contains(p.getUUID())) {
                s.cast.putIfAbsent(p.getUUID(), 0);
                continue;
            }
            if (a == null) {
                p.displayClientMessage(Component.literal("Vote with \"@vote yes\" or \"@vote no\" (open chat)")
                        .withStyle(ChatFormatting.YELLOW), true);
            } else {
                Dialogue.showVote(p, a, s.vk, !Dialogue.atVote(p, s.vk));
            }
        }
    }

    static void onRightClickBell(net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickBlock e) {
        if (e.isCanceled() || !(e.getLevel() instanceof ServerLevel level) || !(e.getEntity() instanceof ServerPlayer p)
                || e.getHand() != net.minecraft.world.InteractionHand.MAIN_HAND || p.isSecondaryUseActive()
                || !(level.getBlockState(e.getPos()).getBlock() instanceof net.minecraft.world.level.block.BellBlock)) {
            return;
        }
        if (onBell(level, p, e.getPos())) {
            e.setCanceled(true);
            e.setCancellationResult(net.minecraft.world.InteractionResult.SUCCESS);
        }
    }

    /** Right-clicking the bell while a vote is on: back to it in the box. True when it was taken. */
    static boolean onBell(ServerLevel level, ServerPlayer p, BlockPos clicked) {
        Session s = sessionNear(p);
        if (s == null || s.idx < 0 && s.pauseUntil == 0 || clicked.distSqr(s.bell) > 16 * 16) {
            return false;
        }
        Mob a = anchor(level, s);
        if (a == null) {
            return false;
        }
        s.left.remove(p.getUUID());
        if (s.cast.getOrDefault(p.getUUID(), 1) == 0 && !s.cast.isEmpty()) {
            s.cast.remove(p.getUUID()); // left this item silent: they may vote on it after all
        }
        Dialogue.showVote(p, a, s.vk, false);
        return true;
    }

    /** A vote nobody was about for: decided where the villagers stood, without the gathering. */
    private static void decideQuietly(ServerLevel level, BlockPos bell, Book b, List<Proposal> due) {
        for (Proposal pr : due) {
        for (Item it : pr.items) {
            int yes = 0, no = 0;
            for (Mob m : able(level, bell, 64)) {
                if (!Laws.mayVote(level, bell, m)) {
                    continue;
                }
                if (judge(level, bell, m, pr, it)) {
                    yes++;
                } else {
                    no++;
                }
            }
            boolean passed = yes > no;
            it.result = (passed ? "Passed " : "Failed ") + yes + " to " + no;
            Treasury.note(level, bell, "Vote: " + it.label + " — " + it.result.toLowerCase(java.util.Locale.ROOT));
            b.past.add("Day " + (pr.day + 1) + ": " + it.label + " — " + it.result.toLowerCase(java.util.Locale.ROOT));
            if (passed) {
                apply(level, bell, pr, it);
            } else {
                failed(level, pr, it);
            }
        }
        }
        while (b.past.size() > 40) {
            b.past.remove(0);
        }
        b.queue.removeAll(due);
        LifeState.save();
    }

    /** Once a second: proposals in the evening, requests lapsing, gatherings and votes at the bell. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 20 != 9) {
            return;
        }
        Set<String> seen = new HashSet<>();
        Set<UUID> near = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos at = Crimes.bell(level, p.blockPosition(), 64);
            if (at == null) {
                continue;
            }
            BlockPos bell = Crimes.main(level, at);
            String vk = Builds.vkey(level, bell);
            if (!seen.add(vk)) {
                continue;
            }
            Book b = book(level, bell);
            long day = level.getDayTime() / 24000L, tod = level.getDayTime() % 24000L, vt = voteTime(level, bell);
            for (Proposal pr : new ArrayList<>(b.queue)) {
                if ("asking".equals(pr.state) && (day > pr.askedDay || tod >= 13500)) {
                    Treasury.note(level, bell, pr.byName + "'s request for a vote lapsed unanswered");
                    try {
                        ASKING.remove(UUID.fromString(pr.by));
                    } catch (IllegalArgumentException ignored) {
                    }
                    b.queue.remove(pr);
                    LifeState.save();
                }
            }
            List<Proposal> due = scheduled(b);
            if (!due.isEmpty() && !LIVE.containsKey(vk)) {
                long pday = due.get(0).day;
                if (pday <= day && holiday(level)) {
                    for (Proposal pr : b.queue) {
                        pr.day = day + 1;
                    }
                    LifeState.save();
                    Treasury.note(level, bell, "The vote waits a day: no votes on a holiday");
                } else if (pday < day || pday == day && tod > vt + 3000) {
                    decideQuietly(level, bell, b, due);
                } else if (pday == day && tod >= vt - GATHER) {
                    Session s = new Session();
                    s.vk = vk;
                    s.bell = bell;
                    s.prs = new ArrayList<>(due);
                    s.pr = s.prs.get(0);
                    LIVE.put(vk, s);
                }
            }
            if (b.queue.size() < MAX_KINDS && b.queue.stream().allMatch(x -> x.day > day) && !LIVE.containsKey(vk) && tod >= 11000 && tod < 12500 && b.lastAskDay != day && !holiday(level)) {
                b.lastAskDay = day;
                villagerProposes(level, bell, b, day);
            }
        }
        for (Session s : new ArrayList<>(LIVE.values())) {
            ServerLevel level = null;
            String dim = s.vk.substring(0, s.vk.indexOf('|'));
            for (ServerLevel l : srv.getAllLevels()) {
                if (l.dimension().location().toString().equals(dim)) {
                    level = l;
                }
            }
            if (level == null || !level.hasChunkAt(s.bell)) {
                disperse(s);
                LIVE.remove(s.vk);
                continue;
            }
            step(level, s);
            for (ServerPlayer p : present(level, s.bell)) {
                near.add(p.getUUID());
            }
        }
        nearVote = Set.copyOf(near);
    }

    // ---------------------------------------------------------------- pages

    static final int FIXED = 1;

    static List<Net.Row> rows(ServerLevel level, BlockPos bell, ServerPlayer p) {
        Book b = book(level, bell);
        List<Net.Row> out = new ArrayList<>();
        long day = level.getDayTime() / 24000L;
        Session live = LIVE.get(Builds.vkey(level, Crimes.main(level, bell)));
        String clock = Laws.clock(voteTime(level, bell));
        if (b.queue.isEmpty()) {
            out.add(new Net.Row("No vote called", "Votes are held at " + clock + " (gathering an hour before) · up to "
                    + MAX_KINDS + " proposals, not on holidays", List.of("minecraft:bell"), "", ""));
        } else {
            long d = b.queue.get(0).day;
            String when = live != null ? (live.idx < 0 ? "Gathering at the bell now" : "Voting now")
                    : (d == day ? "Today" : d == day + 1 ? "Tomorrow" : "Day " + (d + 1)) + " at " + clock;
            out.add(new Net.Row(b.queue.size() + " of " + MAX_KINDS + " proposals", when, List.of("minecraft:bell"), "", ""));
        }
        for (Proposal pr : b.queue) {
            boolean voting = live != null && live.pr == pr && live.idx >= 0;
            String sub = "asking".equals(pr.state) ? "Waiting on the Elder's word" : voting ? "Voting now: item "
                    + (live.idx + 1) + " of " + pr.items.size() : pr.items.size() + " of " + MAX_ITEMS + " items";
            boolean own = mine(pr, p) && live == null;
            out.add(Net.divider(pr.byName + " proposes to " + kindName(pr.kind)));
            out.add(new Net.Row(Net.CENTER, sub, List.of(), "", ""));
            for (Item it : pr.items) {
                out.add(new Net.Row(it.label, it.result.isEmpty() ? "To be voted on" : it.result));
            }
            if (own) {
                out.add(new Net.Row("Withdraw this proposal", "", List.of("minecraft:barrier"), "Withdraw",
                        "vote:withdraw:" + pr.kind));
            } else if (live == null && pr.byPlayer && p.getUUID().toString().equals(Rank.elderPlayer(level, bell))) {
                out.add(new Net.Row("Refuse this proposal", "As Elder, keep it from the vote", List.of("minecraft:barrier"),
                        "Refuse", "vote:deny:" + pr.kind));
            }
        }
        return out;
    }

    /** Votes → Past Votes: what the village has decided, newest first. */
    static List<Net.Row> past(ServerLevel level, BlockPos bell) {
        Book b = book(level, bell);
        List<Net.Row> out = new ArrayList<>();
        for (int i = b.past.size() - 1; i >= 0; i--) {
            String e = b.past.get(i);
            int c = e.indexOf(": ");
            out.add(c > 0 ? new Net.Row(e.substring(c + 2), e.substring(0, c)) : new Net.Row(e, ""));
        }
        return out;
    }

    static List<Net.Row> buttons(ServerLevel level, BlockPos bell, ServerPlayer p) {
        Book b = book(level, bell);
        boolean live = LIVE.containsKey(Builds.vkey(level, Crimes.main(level, bell)));
        boolean mine = !live && b.queue.stream().anyMatch(x -> mine(x, p));
        boolean can = Laws.mayVote(level, bell, p);
        long day = level.getDayTime() / 24000L;
        String act = !can ? Net.TIP + "Here only " + Laws.voters(level, bell) + " may call a vote"
                : live ? Net.TIP + "The village is voting now"
                : !room(b, p) ? Net.TIP + "Maximum votes for " + (b.queue.get(0).day == day ? "today" : "tomorrow")
                : "goto:" + Ledger.PROPOSE;
        return List.of(new Net.Row(b.queue.isEmpty() ? "Call a Vote" : "Add to Vote", "", List.of(), "", act),
                new Net.Row("Withdraw All", "", List.of(), "", mine ? "vote:withdraw" : ""),
                new Net.Row("Past Votes", "", List.of(), "", b.past.isEmpty() ? Net.TIP + "No votes held yet"
                        : "goto:" + Ledger.PAST_VOTES));
    }

    /** What a vote can be called on: law changes and elections here; the rest each open a page of their own. */
    static List<Net.Row> options(ServerLevel level, BlockPos bell, ServerPlayer p) {
        List<Net.Row> out = new ArrayList<>();
        out.add(new Net.Row(Net.CENTER, "Up to " + MAX_ITEMS + " items, all of one kind", List.of(), "", ""));
        out.add(Net.divider("Laws"));
        for (Item it : lawItems(level, bell)) {
            out.add(new Net.Row(it.label, "", List.of("minecraft:writable_book"), "Propose", "vote:add:law:" + it.arg));
        }
        out.add(Net.divider("The Village"));
        out.add(new Net.Row("Recruit an Ally", "Villagers, guards, golems, livestock and more, paid from the treasury",
                List.of("minecraft:emerald"), "Propose", "goto:" + Ledger.PROPOSE_ALLY));
        out.add(new Net.Row("Construct a Building", "A house, a farm or a workplace of this village's style",
                List.of("minecraft:bricks"), "Propose", "goto:" + Ledger.PROPOSE_BUILD));
        int jailed = Jails.prisoners(level, bell).size();
        out.add(new Net.Row("Pardon a Prisoner", jailed == 0 ? "Nobody is in the jail" : jailed + (jailed == 1 ? " prisoner" : " prisoners")
                + " · only before Trial Day", List.of("minecraft:iron_bars"), "Propose",
                jailed == 0 ? Net.TIP + "Nobody is in the jail" : "goto:" + Ledger.PROPOSE_PARDON));
        out.add(new Net.Row("Change the Targets", "Set them as you'd have them: the vote takes the whole list",
                List.of("minecraft:iron_sword"), "Propose", "vote:targets"));
        out.add(new Net.Row("Propose a New Name", "Now " + Standing.placeName(level, bell), List.of("minecraft:name_tag"),
                "Propose", "goto:" + Ledger.PROPOSE_NAME));
        // anyone who may call a vote may propose these; the Elder may refuse to put them to the village
        out.add(new Net.Row("Propose a Title", "Put yourself or a villager forward for one of the village's titles",
                List.of("minecraft:golden_helmet"), "Propose", "goto:" + Ledger.PROPOSE_TITLE));
        out.add(new Net.Row("Banish a Villager", "Send someone away from the village for good", List.of("minecraft:barrier"),
                "Propose", "goto:" + Ledger.PROPOSE_BANISH));
        List<Net.Row> people = new ArrayList<>();
        String elderId = Rank.elderPlayer(level, bell);
        for (ServerPlayer o : level.getEntitiesOfClass(ServerPlayer.class, new AABB(Crimes.main(level, bell)).inflate(96, 48, 96))) {
            int r = Rank.of(level, bell, o);
            String n = o == p ? "yourself" : o.getName().getString();
            if (r == Rank.ADVISOR && !o.getUUID().toString().equals(elderId)) {
                people.add(new Net.Row(o == p ? "Stand for Elder" : "Make " + n + " the Elder", "Elect a player Elder",
                        List.of("minecraft:golden_helmet"), "Propose", "vote:add:elect:" + o.getUUID()));
            }
            if (r >= Rank.ADVISOR && o != p) {
                people.add(new Net.Row("Demote " + n, r == Rank.ELDER ? "From Elder to Advisor" : "No longer an Advisor",
                        List.of("minecraft:leather_boots"), "Propose", "vote:add:demote:" + o.getUUID()));
            }
        }
        if (!people.isEmpty()) {
            out.add(Net.divider("Elder and Advisors"));
            out.addAll(people);
        }
        return out;
    }

    /** Call a Vote → Construct a Building: every plan the village's style has, as the request screen lists them. */
    static List<Net.Row> buildOptions(ServerLevel level, BlockPos bell) {
        List<Net.Row> out = new ArrayList<>();
        out.add(new Net.Row(Net.CENTER, "The village builds it next, if the vote passes", List.of("minecraft:bricks"), "", ""));
        out.add(new Net.Row("More Lights", Lights.describe(level, bell), List.of("minecraft:lantern"), "Propose",
                "vote:add:build:lights"));
        for (Net.Option o : Builds.wishOptions(level, bell)) {
            List<String> icons = o.icons() == null ? List.of() : o.icons().subList(0, Math.min(3, o.icons().size()));
            out.add(new Net.Row(o.label(), o.detail(), icons.isEmpty() ? List.of("minecraft:bricks") : icons, "Propose",
                    "vote:add:build:" + o.id()));
        }
        return out;
    }

    /** "House (Small)" from an option's label (without the ✔ for ones built already). */
    private static String plainLabel(String label) {
        int t = label.indexOf(" \u2714");
        return t < 0 ? label : label.substring(0, t);
    }

    /** Call a Vote → Pardon a Prisoner: whoever's in the jail. */
    static List<Net.Row> pardonOptions(ServerLevel level, BlockPos bell) {
        List<Net.Row> out = new ArrayList<>();
        out.add(new Net.Row(Net.CENTER, "A pardon must be voted before Trial Day", List.of("minecraft:iron_bars"), "", ""));
        for (Jails.Cell c : Jails.prisoners(level, bell)) {
            String k = Jails.killText(c.kills);
            List<String> egg = Threats.egg(c.kind);
            out.add(new Net.Row("The " + c.name, k.isEmpty() ? "No killings on record" : k,
                    egg.isEmpty() ? List.of("minecraft:iron_bars") : egg, "Propose", "vote:add:pardon:" + c.who));
        }
        return out;
    }

    /** Call a Vote → Propose a New Name: write one, or take one of a few the village might like. */
    static List<Net.Row> nameOptions(ServerLevel level, BlockPos bell) {
        List<Net.Row> out = new ArrayList<>();
        String now = Standing.placeName(level, bell);
        out.add(new Net.Row(Net.CENTER, "Now " + now + " · folk are fond of the name they have", List.of("minecraft:name_tag"), "", ""));
        out.add(new Net.Row("Write your own", "Any name, 2 to 32 letters", List.of("minecraft:writable_book"), "Write…",
                "vote:rename"));
        out.add(Net.divider("Suggestions"));
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (int i = 0; i < 40 && seen.size() < 6; i++) {
            String n = cleanName(Settlements.randomName());
            if (n != null && !n.equalsIgnoreCase(now)) {
                seen.add(n);
            }
        }
        for (String n : seen) {
            out.add(new Net.Row(n, "", List.of("minecraft:name_tag"), "Propose", "vote:add:rename:" + n));
        }
        return out;
    }

    /** The title each player is choosing a villager for, on Propose a Title. */
    private static final Map<UUID, String> TITLE_PICK = new HashMap<>();

    static String titlePick(ServerPlayer p) {
        return TITLE_PICK.getOrDefault(p.getUUID(), Roles.PLANNER);
    }

    /** Call a Vote → Propose a Title → (a title): the villagers who could hold it. */
    static List<Net.Row> holderOptions(ServerLevel level, BlockPos bell, ServerPlayer p) {
        String role = titlePick(p);
        List<Net.Row> out = new ArrayList<>();
        out.add(new Net.Row(Net.CENTER, "Who should be the " + Roles.name(role) + "?", List.of(Roles.icon(role)), "", ""));
        String held = Roles.holder(level, bell, role);
        String why = held != null ? Net.TIP + held + " holds it now" : Roles.selfProposable(level, bell, p);
        out.add(new Net.Row("Yourself", "Run this part of the village yourself, if the village agrees",
                List.of("minecraft:player_head"), "Propose", why != null ? why : "vote:add:ptitle:" + role));
        out.addAll(Roles.folkRows(level, bell, p, true, "Propose", "vote:add:title:" + role + ":"));
        return out;
    }

    /** Call a Vote → Banish a Villager. */
    static List<Net.Row> banishOptions(ServerLevel level, BlockPos bell, ServerPlayer p) {
        List<Net.Row> out = new ArrayList<>();
        out.add(new Net.Row(Net.CENTER, "Banished, they pack up and leave for good", List.of("minecraft:barrier"), "", ""));
        out.addAll(Roles.folkRows(level, bell, p, false, "Propose", "vote:add:banish:"));
        return out;
    }

    /**
     * The Targets screen, put to the vote: one item, the whole list. A player adding to their own vote replaces the
     * list they proposed before.
     */
    static void proposeTargets(ServerLevel level, BlockPos bell, ServerPlayer p, String arg) {
        if (Targets.listOf(arg).equals(Targets.current(level, bell))) {
            Works.say(p, "Those are the targets already.", ChatFormatting.RED);
            return;
        }
        Item it = item("targets", arg, null, null, Targets.listLabel(arg));
        Book b = book(level, bell);
        Proposal pr = ofKind(b, "targets");
        if (pr != null && mine(pr, p) && !LIVE.containsKey(Builds.vkey(level, Crimes.main(level, bell)))) {
            pr.items.removeIf(x -> x.kind.equals("targets"));
        }
        String why = propose(level, bell, p, it);
        if (why != null) {
            Works.say(p, why, ChatFormatting.RED);
            return;
        }
        Works.say(p, "On the vote: " + Msg.g(it.label) + ".", ChatFormatting.GOLD);
        Ledger.show(level, bell, p, Ledger.VOTES);
    }

    // ---------------------------------------------------------------- renaming

    private record RenameAsk(String dim, BlockPos bell, boolean now) {
    }

    private static final Map<UUID, RenameAsk> RENAMING = new HashMap<>();

    static void init() {
        Net.on("rename", Votes::onRenamed);
    }

    /** The name box: a new name to put to the vote, or (the Elder) to give the village now. */
    private static void askName(ServerLevel level, BlockPos bell, ServerPlayer p, boolean now) {
        RENAMING.put(p.getUUID(), new RenameAsk(level.dimension().location().toString(), bell, now));
        String place = Standing.placeName(level, bell);
        Net.ask(p, new Net.Ask("rename", now ? "Rename " + place : "Propose a Name",
                now ? "As Elder you may give " + place + " a new name. Its waystones and title follow."
                        : "Put a new name for " + place + " to the village's vote. Folk are fond of the name they have.",
                "New name", "", List.of(new Net.Option("name", now ? "Rename the village" : "Put it to the vote",
                        now ? "The village takes the new name at once." : "Added to the next vote (up to "
                                + MAX_ITEMS + " items of one kind).")), "name"));
    }

    /** A cleaned-up village name, or null if it won't do. */
    static String cleanName(String text) {
        String n = text == null ? "" : text.trim().replaceAll("\\s+", " ");
        if (n.length() > 32) {
            n = n.substring(0, 32).trim();
        }
        return n.length() < 2 || !n.matches("[\\p{L}0-9' .\\-]+") ? null : n;
    }

    private static void onRenamed(ServerPlayer p, String choice, String text, boolean toggled) {
        RenameAsk a = RENAMING.remove(p.getUUID());
        if (a == null || choice.isEmpty() || !(p.level() instanceof ServerLevel level)
                || !level.dimension().location().toString().equals(a.dim())) {
            return;
        }
        String n = cleanName(text);
        if (n == null) {
            Works.say(p, "That won't do for a name: letters, spaces and a little punctuation, 2 to 32 long.", ChatFormatting.RED);
            return;
        }
        if (n.equalsIgnoreCase(Standing.placeName(level, a.bell()))) {
            Works.say(p, "That's its name already.", ChatFormatting.RED);
            return;
        }
        if (a.now()) {
            if (!Rank.atLeast(level, a.bell(), p, Rank.ELDER)) {
                Works.say(p, "Only the Elder renames the village.", ChatFormatting.RED);
                return;
            }
            Standing.rename(level, a.bell(), n, "by " + p.getName().getString() + ", the Elder");
            return;
        }
        String why = propose(level, a.bell(), p, item("rename", n, null, null, "Rename the village " + n));
        Works.say(p, why != null ? why : "On the vote: " + Msg.g("Rename the village " + n) + ".",
                why != null ? ChatFormatting.RED : ChatFormatting.GOLD);
    }

    /** A Votes page action; returns the page to show next (-1 to leave it). */
    static int action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        if (action.startsWith("vote:deny:")) {
            deny(level, bell, p, action.substring("vote:deny:".length()));
            return Ledger.VOTES;
        }
        if (action.equals("vote:withdraw") || action.startsWith("vote:withdraw:")) {
            withdraw(level, bell, p, action.equals("vote:withdraw") ? null : action.substring("vote:withdraw:".length()));
            return Ledger.VOTES;
        }
        if (action.equals("vote:rename") || action.equals("vote:rename:now")) {
            boolean now = action.endsWith(":now");
            if (now ? !Rank.atLeast(level, bell, p, Rank.ELDER) : !Laws.mayVote(level, bell, p)) {
                Works.say(p, now ? "Only the Elder renames the village." : "Here only " + Laws.voters(level, bell)
                        + " may ask for a vote.", ChatFormatting.RED);
                return -1;
            }
            askName(level, bell, p, now);
            return -1;
        }
        if (action.equals("vote:targets")) {
            if (!Laws.mayVote(level, bell, p)) {
                Works.say(p, "Here only " + Laws.voters(level, bell) + " may ask for a vote.", ChatFormatting.RED);
                return -1;
            }
            Targets.open(p, level, bell, true);
            return -1;
        }
        if (action.startsWith("vote:tpick:")) {
            TITLE_PICK.put(p.getUUID(), action.substring("vote:tpick:".length()));
            return Ledger.PROPOSE_HOLDER;
        }
        if (!action.startsWith("vote:add:")) {
            return -1;
        }
        String[] a = action.substring(9).split(":", 3);
        Item it = null;
        switch (a[0]) {
            case "law" -> {
                for (Item x : lawItems(level, bell)) {
                    if (x.arg.equals(a.length > 1 ? a[1] : "")) {
                        it = x;
                    }
                }
            }
            case "ally" -> {
                String arg = action.substring("vote:add:ally:".length());
                String[] k = arg.split("\\|", 2);
                String label = Recruits.allyLabel(level, k[0], k.length > 1 ? k[1] : "");
                if (label != null) {
                    it = item("ally", arg, null, label, "Recruit " + label);
                }
            }
            case "build" -> {
                String arg = action.substring("vote:add:build:".length());
                for (Item x : buildItems()) {
                    if (x.arg.equals(arg)) {
                        it = x;
                    }
                }
                for (Net.Option o : arg.startsWith("tpl:") ? Builds.wishOptions(level, bell) : List.<Net.Option>of()) {
                    if (o.id().equals(arg)) {
                        String n = plainLabel(o.label());
                        it = item("build", arg, null, n, "Build " + ("AEIOUaeiou".indexOf(n.charAt(0)) >= 0 ? "an " : "a ") + n);
                    }
                }
            }
            case "rename" -> {
                String n = cleanName(action.substring("vote:add:rename:".length()));
                if (n != null && !n.equalsIgnoreCase(Standing.placeName(level, bell))) {
                    it = item("rename", n, null, null, "Rename the village " + n);
                }
            }
            case "elect", "demote" -> {
                ServerPlayer o = a.length > 1 ? player(level, a[1]) : null;
                if (o != null) {
                    String n = o.getName().getString();
                    it = item(a[0], "", o.getUUID().toString(), n, a[0].equals("elect") ? "Make " + n + " the Elder"
                            : "Demote " + n);
                }
            }
            case "title" -> {
                String[] t = action.substring("vote:add:title:".length()).split(":", 2);
                Mob m = t.length > 1 ? mob(level, t[1]) : null;
                if (m != null) {
                    String n = m.getName().getString();
                    it = item("title", t[0], m.getUUID().toString(), n, "Make " + n + " the " + Roles.name(t[0]));
                }
            }
            case "ptitle" -> {
                String role = a.length > 1 ? a[1] : "";
                if (Roles.list().stream().anyMatch(r -> r[0].equals(role)) && Roles.holder(level, bell, role) == null
                        && Roles.selfProposable(level, bell, p) == null) {
                    String n = p.getName().getString();
                    it = item("ptitle", role, p.getUUID().toString(), n, "Make " + n + " the " + Roles.name(role));
                }
            }
            case "banish" -> {
                Mob m = a.length > 1 ? mob(level, a[1]) : null;
                if (m != null) {
                    String n = m.getName().getString();
                    it = item("banish", "", m.getUUID().toString(), n, "Banish " + n);
                }
            }
            case "pardon" -> it = a.length > 1 ? Jails.pardonItem(level, bell, a[1]) : null;
            case "target", "untarget" -> {
                String type = action.substring(("vote:add:" + a[0] + ":").length());
                for (Item x : Targets.voteOptions(level, bell)) {
                    if (x.kind.equals(a[0]) && x.arg.equals(type)) {
                        it = x;
                    }
                }
            }
            default -> {
            }
        }
        if (it == null) {
            return -1;
        }
        String why = propose(level, bell, p, it);
        if (why != null) {
            Works.say(p, why, ChatFormatting.RED);
            return -1;
        }
        Works.say(p, "On the vote: " + Msg.g(it.label) + ".", ChatFormatting.GOLD);
        return Ledger.VOTES;
    }
}
