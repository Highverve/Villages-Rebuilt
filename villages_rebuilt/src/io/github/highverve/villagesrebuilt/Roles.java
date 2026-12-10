package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;

/**
 * A village's titles: Treasurer, Planner, Steward, Wallwarden, Waymaster and Marshal, each over one part of village
 * life, plus a villager Advisor. The Elder appoints and dismisses them. A title nobody holds is the Elder's to run (the
 * village goes on as ever); a villager's title is honorary (the village still runs that part itself); a player who
 * holds one runs that part themselves: they get its page's controls, and the village stops doing it on its own.
 * Villages found already standing start with an Advisor and one other title filled.
 */
final class Roles {
    private Roles() {
    }

    static final String ADVISOR = "advisor", TREASURER = "treasurer", PLANNER = "planner", STEWARD = "steward",
            WALLWARDEN = "wallwarden", WAYMASTER = "waymaster", MARSHAL = "marshal", VOYAGER = "voyager";

    private record Role(String id, String name, String runs, String icon) {
    }

    private static final List<Role> ROLES = List.of(
            new Role(ADVISOR, "Advisor", "Counsels the Elder (a villager)", "minecraft:writable_book"),
            new Role(TREASURER, "Treasurer", "The tax", "minecraft:emerald"),
            new Role(PLANNER, "Planner", "Buildings and deconstruction", "minecraft:bricks"),
            new Role(STEWARD, "Steward", "Allies and recruiting", "minecraft:lead"),
            new Role(WALLWARDEN, "Wallwarden", "The palisade", "minecraft:oak_fence"),
            new Role(WAYMASTER, "Waymaster", "Streets and pathways", "minecraft:dirt_path"),
            new Role(MARSHAL, "Marshal", "The guards and the curfew", "minecraft:shield"),
            new Role(VOYAGER, "Voyager", "Expeditions", "minecraft:compass"));

    static final class Holder {
        /** "v" a villager, "p" a player. */
        String kind = "";
        String id = "";
        String name = "";
        /** A villager holder: when they were last seen (game time), so one long gone gives the title up. */
        long seen;
    }

    static final class Book {
        Map<String, Holder> held = new LinkedHashMap<>();
        boolean seeded;
    }

    private static Map<String, Book> all() {
        return LifeState.data.roles;
    }

    private static Book book(ServerLevel level, BlockPos bell) {
        Book b = all().computeIfAbsent(Builds.vkey(level, Crimes.main(level, bell)), k -> new Book());
        if (b.held == null) {
            b.held = new LinkedHashMap<>();
        }
        return b;
    }

    static String name(String role) {
        for (Role r : ROLES) {
            if (r.id().equals(role)) {
                return r.name();
            }
        }
        return role;
    }

    /** The titles a player can hold: {id, name, icon item}. */
    static List<String[]> list() {
        List<String[]> out = new ArrayList<>();
        for (Role r : ROLES) {
            if (!r.id().equals(ADVISOR)) {
                out.add(new String[] {r.id(), r.name(), r.icon()});
            }
        }
        return out;
    }

    /** Whoever holds the title here (their name), or null. */
    static String holder(ServerLevel level, BlockPos bell, String role) {
        Holder h = book(level, bell).held.get(role);
        return h == null ? null : h.name;
    }

    /** Testing: take the title (from whoever has it), or give it up if it's yours. */
    static void toggle(ServerLevel level, BlockPos bell, Player p, String role) {
        if (ROLES.stream().noneMatch(r -> r.id().equals(role))) {
            return;
        }
        Book b = book(level, bell);
        if (holds(level, bell, p, role)) {
            b.held.remove(role);
        } else {
            b.held.put(role, of(p));
        }
        LifeState.save();
    }

    /** Does this player hold the title here? */
    static boolean holds(ServerLevel level, BlockPos bell, Player p, String role) {
        Holder h = book(level, bell).held.get(role);
        return h != null && h.kind.equals("p") && h.id.equals(p.getUUID().toString());
    }

    /** Does this player hold any title here? */
    static boolean holdsAny(ServerLevel level, BlockPos bell, Player p) {
        String id = p.getUUID().toString();
        return book(level, bell).held.values().stream().anyMatch(h -> h.kind.equals("p") && h.id.equals(id));
    }

    /** Is the title held by a player (who then runs it, not the village)? */
    static boolean byPlayer(ServerLevel level, BlockPos bell, String role) {
        Holder h = book(level, bell).held.get(role);
        return h != null && h.kind.equals("p");
    }

    /** The villager holding the title here (their name), or null. */
    static String villagerHolder(ServerLevel level, BlockPos bell, String role) {
        Holder h = book(level, bell).held.get(role);
        return h != null && h.kind.equals("v") ? h.name : null;
    }

    /** May this player use that part's controls: an Advisor (or Elder) anywhere, a title-holder in their own part. */
    static boolean can(ServerLevel level, BlockPos bell, Player p, String role) {
        return Houses.advisor(level, bell, p) || holds(level, bell, p, role);
    }

    // ---------------------------------------------------------------- who may press what

    /** A disabled button's reason: "Required: Waymaster, Advisor or Elder". */
    static String need(String... who) {
        StringBuilder sb = new StringBuilder("Required: ");
        for (int i = 0; i < who.length; i++) {
            sb.append(i == 0 ? "" : i == who.length - 1 ? " or " : ", ").append(who[i]);
        }
        return Net.TIP + sb;
    }

    /** "Required: <title>, Advisor or Elder". */
    static String needRole(String role) {
        return need(name(role), "Advisor", "Elder");
    }

    static final String SUPPLIES_NEED = need("Resident", "any title", "Advisor", "Elder");

    /** Supplies: residents, anyone with a title here, Advisors and the Elder. */
    static boolean supplies(ServerLevel level, BlockPos bell, Player p) {
        return Rank.atLeast(level, bell, p, Rank.RESIDENT) || !titles(level, bell, p).isEmpty();
    }

    private static boolean day(ServerLevel level) {
        return level.getDayTime() % 24000L < 12000;
    }

    /** Why this player may not use this Ledger action here (a {@link #need} reason), or null if they may. */
    static String check(ServerLevel level, BlockPos bell, Player p, String action) {
        if (action == null || action.isEmpty() || action.startsWith(Net.TIP)) {
            return null;
        }
        if (action.equals("store:supplies") || action.equals("path:store") || action.equals("pal:store")
                || action.equals("dec:store")) {
            return supplies(level, bell, p) ? null : SUPPLIES_NEED;
        }
        String role = action.equals("store:expeditions") ? VOYAGER
                : action.equals("store:armory") ? MARSHAL
                : action.startsWith("path:") ? WAYMASTER
                : action.startsWith("pal:") ? WALLWARDEN
                : action.startsWith("dec:") ? PLANNER
                : action.equals("rec:tool") ? STEWARD
                : action.startsWith("exp:send") || action.startsWith("exp:stop") || action.startsWith("exp:repeat") ? VOYAGER
                : action.equals("request") ? PLANNER
                : action.equals("aux:marker") || action.equals("aux:tool") || action.startsWith("aux:build") || action.startsWith("aux:cancel") ? PLANNER
                : action.equals("home") && day(level) || action.equals("callall") && !day(level) ? MARSHAL : null;
        if (action.equals("rec:tool") && !can(level, bell, p, STEWARD) && !can(level, bell, p, MARSHAL)) {
            return need("Steward", "Marshal", "Advisor", "Elder");
        }
        if (action.equals("rec:tool")) {
            return null; // a Marshal needs the flag for watch posts and golem patrols
        }
        if (action.startsWith("watch:") && !action.startsWith("watch:view") && !action.equals("watch:posture")
                && !can(level, bell, p, MARSHAL)) {
            return needRole(MARSHAL);
        }
        if (action.equals("hammer") && !can(level, bell, p, PLANNER) && !can(level, bell, p, WALLWARDEN)
                && !can(level, bell, p, WAYMASTER)) {
            return need("Planner", "Wallwarden", "Waymaster", "Advisor", "Elder");
        }
        return role == null || can(level, bell, p, role) ? null : needRole(role);
    }

    // ---------------------------------------------------------------- asking the elder for a title

    /**
     * May this player be given a title by the villager elder, if they ask in conversation: a resident at least, in good
     * enough standing, and never someone who's killed here (whose hand might be behind the dead). Null if so, else why not.
     */
    private static String askable(ServerLevel level, BlockPos bell, Player p) {
        if (Rank.elderPlayer(level, bell) != null || Elder.elder(level, bell) == null) {
            return "no_elder";
        }
        if (!Rank.atLeast(level, bell, p, Rank.RESIDENT)) {
            return "not_resident";
        }
        if (Crimes.everKilled(level, bell, p)) {
            return "killer";
        }
        if (Crimes.villageRegard(level, bell, p) < -10) {
            return "low_standing";
        }
        return null;
    }

    /** How willing the elder is to give them this title: 0..1. Danger, and the dead of last night, weigh heavily. */
    private static double willing(ServerLevel level, BlockPos bell, Player p, String role) {
        double danger = Threats.danger(level, bell);
        int folk = Laws.folk(level, bell).size(), lost = Threats.lostLastNight(level, bell);
        double dead = folk + lost == 0 ? 0 : lost / (double) (folk + lost);
        boolean defense = role.equals(WALLWARDEN) || role.equals(MARSHAL) || role.equals(STEWARD);
        return Math.max(0, Math.min(1, 0.1 + Crimes.villageRegard(level, bell, p) / 200.0
                + (Rank.atLeast(level, bell, p, Rank.ADVISOR) ? 0.15 : 0)
                + (defense ? danger * 0.7 + dead * 1.2 : danger * 0.15)));
    }

    /** For the elder's conversation: the titles nobody holds, and how ready they are to give each to this player. */
    static String elderNote(ServerLevel level, BlockPos bell, Player p) {
        Book b = book(level, bell);
        List<String> eager = new ArrayList<>(), open = new ArrayList<>(), loath = new ArrayList<>();
        for (Role r : ROLES) {
            if (r.id().equals(ADVISOR) || b.held.containsKey(r.id())) {
                continue;
            }
            double w = willing(level, bell, p, r.id());
            String s = r.name() + " (" + r.runs().toLowerCase(java.util.Locale.ROOT) + ")";
            (w >= 0.5 ? eager : w >= 0.25 ? open : loath).add(s);
        }
        if (eager.isEmpty() && open.isEmpty() && loath.isEmpty()) {
            return "";
        }
        String why = askable(level, bell, p);
        StringBuilder sb = new StringBuilder("Titles nobody holds: ");
        sb.append(String.join(", ", eager.isEmpty() ? List.of() : eager));
        if (why != null) {
            sb.setLength(0);
            sb.append("You won't give them any title of the village (").append(switch (why) {
                case "killer" -> "they've killed here: their hands may be behind the dead";
                case "low_standing" -> "the village thinks too little of them";
                case "not_resident" -> "they don't live here";
                default -> "it isn't yours to give";
            }).append("); if they ask, say no.");
            return sb.toString();
        }
        sb.setLength(0);
        if (!eager.isEmpty()) {
            sb.append("The village is in danger and short of hands: you'd gladly make them ").append(String.join(" or ", eager))
                    .append(" if they offer. ");
        }
        if (!open.isEmpty()) {
            sb.append("You'd consider making them ").append(String.join(" or ", open)).append(", if they make a good case. ");
        }
        if (!loath.isEmpty()) {
            sb.append("You're reluctant to make them ").append(String.join(" or ", loath))
                    .append(": they'd have to convince you. ");
        }
        sb.append("[TITLE:name] makes them that title, once they ask and you agree.");
        return sb.toString();
    }

    /** The elder agreed (in conversation) to make them this title. Null, or why not. */
    static String grantAsked(ServerLevel level, BlockPos bell, ServerPlayer p, Mob elder, String role) {
        String id = role.trim().toLowerCase(java.util.Locale.ROOT);
        Role r = ROLES.stream().filter(x -> x.id().equals(id) || x.name().equalsIgnoreCase(id)).findFirst().orElse(null);
        if (r == null || r.id().equals(ADVISOR)) {
            return "no_such_title";
        }
        if (Elder.elderOf(elder) == null) {
            return "not_elder";
        }
        String why = askable(level, bell, p);
        if (why != null) {
            return why;
        }
        Book b = book(level, bell);
        if (b.held.containsKey(r.id())) {
            return "taken";
        }
        Holder h = of(p);
        b.held.put(r.id(), h);
        LifeState.save();
        Treasury.note(level, bell, elder.getName().getString() + " made " + h.name + " the " + r.name());
        Works.say(p, Msg.g(elder.getName().getString()) + " makes you the " + Msg.g(r.name()) + " of "
                + Standing.placeName(level, bell) + ".", ChatFormatting.GOLD);
        return null;
    }

    /**
     * May this player put themselves forward for a title by vote: a resident, in fair standing, who's never killed
     * here. Null if so, else a disabled button's reason.
     */
    static String selfProposable(ServerLevel level, BlockPos bell, Player p) {
        if (!Rank.atLeast(level, bell, p, Rank.RESIDENT)) {
            return Net.TIP + "Only residents can hold a title";
        }
        if (Crimes.everKilled(level, bell, p)) {
            return Net.TIP + "The village won't trust a killer with it";
        }
        if (Crimes.villageRegard(level, bell, p) < -10) {
            return Net.TIP + "Your standing here is too low";
        }
        return null;
    }

    /** A vote made this player a title-holder (if it's still free). */
    static void grantVoted(ServerLevel level, BlockPos bell, String role, ServerPlayer p) {
        Book b = book(level, bell);
        if (b.held.containsKey(role)) {
            return;
        }
        Holder h = of(p);
        b.held.put(role, h);
        LifeState.save();
        Treasury.note(level, bell, "The village voted " + h.name + " the " + name(role));
        Works.say(p, "The village makes you the " + Msg.g(name(role)) + " of " + Standing.placeName(level, bell) + ".",
                ChatFormatting.GOLD);
    }

    /** The Ledger's pages with every button this player may not use turned off, saying who may. */
    static List<Net.Page> gate(ServerLevel level, BlockPos bell, Player p, List<Net.Page> pages) {
        List<Net.Page> out = new ArrayList<>();
        for (Net.Page pg : pages) {
            out.add(new Net.Page(pg.name(), gateRows(level, bell, p, pg.rows()), gateRows(level, bell, p, pg.buttons()),
                    pg.search(), pg.plan(), pg.links(), pg.icon(), pg.fixed(), pg.back(), pg.corner(), pg.view(), pg.tools()));
        }
        return out;
    }

    private static List<Net.Row> gateRows(ServerLevel level, BlockPos bell, Player p, List<Net.Row> rows) {
        List<Net.Row> out = new ArrayList<>(rows.size());
        for (Net.Row r : rows) {
            String why = check(level, bell, p, r.action());
            out.add(why == null ? r : new Net.Row(r.text(), r.sub(), r.icons(), r.button(), why, r.badges(), r.tips(),
                    r.inspect(), r.view(), r.adjust()));
        }
        return out;
    }

    /** The player's titles here, by name. */
    static List<String> titles(ServerLevel level, BlockPos bell, Player p) {
        List<String> out = new ArrayList<>();
        for (var en : book(level, bell).held.entrySet()) {
            if (en.getValue().kind.equals("p") && en.getValue().id.equals(p.getUUID().toString())) {
                out.add(name(en.getKey()));
            }
        }
        return out;
    }

    /** A villager's title (in whichever village), or null. */
    static String titleOf(Mob m) {
        String id = m.getUUID().toString();
        for (Book b : all().values()) {
            if (b.held == null) {
                continue;
            }
            for (var en : b.held.entrySet()) {
                if (en.getValue().kind.equals("v") && en.getValue().id.equals(id)) {
                    return name(en.getKey());
                }
            }
        }
        return null;
    }

    /** Where they sit on the Villagers page: the Elder first, then the Advisor, then the other titles in order; 100 for anyone else. */
    static int order(Mob m) {
        if (Elder.elderOf(m) != null) {
            return 0;
        }
        String t = titleOf(m);
        if (t == null) {
            return 100;
        }
        for (int i = 0; i < ROLES.size(); i++) {
            if (ROLES.get(i).name().equals(t)) {
                return 1 + i; // the Advisor is first in the list
            }
        }
        return 99;
    }

    /** How much a donation warms this villager: the elder twice, the Advisor half again, a title-holder a quarter. */
    static double weight(ServerLevel level, BlockPos bell, Mob v, Mob elder) {
        if (v == elder) {
            return 2.0;
        }
        String id = v.getUUID().toString();
        for (var en : book(level, bell).held.entrySet()) {
            if (en.getValue().kind.equals("v") && en.getValue().id.equals(id)) {
                return en.getKey().equals(ADVISOR) ? 1.5 : 1.25;
            }
        }
        return 1.0;
    }

    // ---------------------------------------------------------------- appointing

    private static Holder of(Mob m) {
        Holder h = new Holder();
        h.kind = "v";
        h.id = m.getUUID().toString();
        h.name = m.getName().getString();
        return h;
    }

    private static Holder of(Player p) {
        Holder h = new Holder();
        h.kind = "p";
        h.id = p.getUUID().toString();
        h.name = p.getName().getString();
        return h;
    }

    /** The villager's family and friends nearby: they feel a title given or taken, a little. */
    private static List<Villager> close(ServerLevel level, BlockPos bell, Mob m) {
        List<Villager> out = new ArrayList<>();
        List<UUID> parents = Family.parentIds(m);
        for (Villager o : Laws.folk(level, bell)) {
            if (o == m) {
                continue;
            }
            if (parents.contains(o.getUUID()) || Family.parentIds(o).contains(m.getUUID()) || Bonds.kind(m, o) != null) {
                out.add(o);
            }
        }
        return out;
    }

    /** Regard for a title given (+) or taken (-): big for the holder, small for their family and friends. */
    private static void feel(ServerLevel level, BlockPos bell, Player by, Mob m, int sign) {
        LifeSettings cfg = LifeSettings.get();
        Regard.adjust(m, by, sign * cfg.titleRegard);
        for (Villager o : close(level, bell, m)) {
            Regard.adjust(o, by, sign * cfg.titleRegardKin);
        }
    }

    private static Mob mob(ServerLevel level, Holder h) {
        try {
            return level.getEntity(UUID.fromString(h.id)) instanceof Mob m ? m : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- pages

    static final int FIXED = 0;
    /** The title each player is choosing someone for. */
    private static final Map<UUID, String> PICK = new HashMap<>();

    static List<Net.Row> rows(ServerLevel level, BlockPos bell, ServerPlayer p) {
        Book b = book(level, bell);
        boolean elder = Rank.atLeast(level, bell, p, Rank.ELDER);
        List<Net.Row> out = new ArrayList<>();
        for (Role r : ROLES) {
            if (r.id().equals(ADVISOR)) {
                out.add(Net.divider("The Elder's Hand"));
            } else if (r.id().equals(TREASURER)) {
                out.add(Net.divider("Counsel"));
            }
            Holder h = b.held.get(r.id());
            String who = h == null ? (r.id().equals(ADVISOR) ? "nobody" : "the Elder")
                    : h.kind.equals("p") && h.id.equals(p.getUUID().toString()) ? "you" : h.name;
            String sub = r.runs() + (h == null || r.id().equals(ADVISOR) ? ""
                    : h.kind.equals("p") ? " · run by hand, not by the village" : " · honorary: the village runs it");
            String btn = "", act = "";
            if (h != null && h.kind.equals("p") && h.id.equals(p.getUUID().toString()) && !elder) {
                btn = "Resign";
                act = "role:resign:" + r.id();
            } else if (h != null) {
                btn = "Dismiss";
                act = elder ? "role:revoke:" + r.id() : need("Elder");
            } else if (!elder && Rank.atLeast(level, bell, p, Rank.ADVISOR)) {
                btn = "Propose";
                act = "role:pick:" + r.id(); // an Advisor can put someone to the village's vote
            } else {
                btn = "Appoint";
                act = elder ? "role:pick:" + r.id() : need("Elder");
            }
            out.add(new Net.Row(r.name() + ": " + who, sub, List.of(r.icon()), btn, act));
        }
        return out;
    }

    static final int PICK_FIXED = 1;

    /** Who could take the title being chosen: grown villagers without one, and players here. */
    static List<Net.Row> candidates(ServerLevel level, BlockPos bell, ServerPlayer p) {
        String role = PICK.getOrDefault(p.getUUID(), PLANNER);
        Book b = book(level, bell);
        Set<String> titled = new HashSet<>();
        for (Holder h : b.held.values()) {
            if (h.kind.equals("v")) {
                titled.add(h.id);
            }
        }
        List<Net.Row> out = new ArrayList<>();
        boolean appoint = Rank.atLeast(level, bell, p, Rank.ELDER);
        out.add(new Net.Row(Net.CENTER, (appoint ? "Appointing a " : "Proposing a ") + name(role)
                + (appoint ? "" : " (put to the village's vote)"), List.of(), "", ""));
        Mob elder = Elder.elder(level, bell);
        if (appoint && !role.equals(ADVISOR)) {
            BlockPos main = Crimes.main(level, bell);
            for (ServerPlayer o : level.getEntitiesOfClass(ServerPlayer.class, new AABB(main).inflate(96, 48, 96))) {
                out.add(new Net.Row(o == p ? o.getName().getString() + " (you)" : o.getName().getString(),
                        "A player · " + Rank.name(Rank.of(level, bell, o)) + " · would run it by hand",
                        List.of("minecraft:player_head"), "Appoint", "role:give:" + o.getUUID()));
            }
        }
        List<Villager> folk = new ArrayList<>(Laws.folk(level, bell));
        folk.sort(java.util.Comparator.comparing(v -> v.getName().getString().toLowerCase(java.util.Locale.ROOT)));
        for (Villager v : folk) {
            if (v == elder || titled.contains(v.getUUID().toString())) {
                continue;
            }
            int rg = Regard.get(v, p);
            String job = v.getVillagerData().getProfession() == VillagerProfession.NONE ? "Unemployed"
                    : cap(v.getVillagerData().getProfession().name());
            out.add(new Net.Row(v.getName().getString(), job, List.of(Net.TAG + (rg > 0 ? "+" : "") + rg),
                    appoint ? "Appoint" : "Propose", appoint ? "role:give:" + v.getUUID()
                            : "vote:add:title:" + role + ":" + v.getUUID()));
        }
        return out;
    }

    /** Call a Vote → Propose a Title: each title, who holds it, and a button to choose it. */
    static List<Net.Row> titleRows(ServerLevel level, BlockPos bell, ServerPlayer p, String chosen) {
        Book b = book(level, bell);
        List<Net.Row> out = new ArrayList<>();
        out.add(new Net.Row(Net.CENTER, "Choose a title, then who should hold it", List.of(), "", ""));
        for (Role r : ROLES) {
            Holder h = b.held.get(r.id());
            String who = h == null ? (r.id().equals(ADVISOR) ? "nobody" : "the Elder") : h.name;
            out.add(new Net.Row(r.name(), r.runs() + " · held by " + who, List.of(r.icon()),
                    r.id().equals(chosen) ? "Chosen" : "Choose", "vote:tpick:" + r.id()));
        }
        return out;
    }

    /** The title's icon, for a page header. */
    static String icon(String role) {
        return ROLES.stream().filter(r -> r.id().equals(role)).map(Role::icon).findFirst().orElse("minecraft:golden_helmet");
    }

    /**
     * The village's grown villagers, by name, each with a button: for a title (those without one already) or to
     * banish. Never the Elder.
     */
    static List<Net.Row> folkRows(ServerLevel level, BlockPos bell, ServerPlayer p, boolean forTitle, String button,
            String actionPrefix) {
        Set<String> titled = new HashSet<>();
        for (Holder h : book(level, bell).held.values()) {
            if (h.kind.equals("v")) {
                titled.add(h.id);
            }
        }
        Mob elder = Elder.elder(level, bell);
        List<Villager> folk = new ArrayList<>(Laws.folk(level, bell));
        folk.sort(java.util.Comparator.comparing(v -> v.getName().getString().toLowerCase(java.util.Locale.ROOT)));
        List<Net.Row> out = new ArrayList<>();
        for (Villager v : folk) {
            if (v == elder || v.isBaby() || forTitle && titled.contains(v.getUUID().toString())) {
                continue;
            }
            int rg = Regard.get(v, p);
            String job = v.getVillagerData().getProfession() == VillagerProfession.NONE ? "Unemployed"
                    : cap(v.getVillagerData().getProfession().name());
            if (!forTitle && titled.contains(v.getUUID().toString())) {
                job += " · holds a title";
            }
            out.add(new Net.Row(v.getName().getString(), job, List.of(Net.TAG + (rg > 0 ? "+" : "") + rg), button,
                    actionPrefix + v.getUUID()));
        }
        return out;
    }

    private static String cap(String s) {
        String t = s.contains(":") ? s.substring(s.indexOf(':') + 1) : s;
        t = t.replace('_', ' ');
        return t.isEmpty() ? t : Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    /** A page action; returns the page to show next (-1 to leave it). */
    static int action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        String[] a = action.split(":", 3);
        if (a.length < 3) {
            return -1;
        }
        Book b = book(level, bell);
        boolean elder = Rank.atLeast(level, bell, p, Rank.ELDER);
        String place = Standing.placeName(level, bell);
        switch (a[1]) {
            case "pick" -> {
                if (!elder && !Rank.atLeast(level, bell, p, Rank.ADVISOR)) {
                    return -1;
                }
                PICK.put(p.getUUID(), a[2]);
                return Ledger.APPOINT;
            }
            case "give" -> {
                String role = PICK.get(p.getUUID());
                if (!elder || role == null || b.held.containsKey(role)) {
                    return Ledger.ROLES;
                }
                UUID id;
                try {
                    id = UUID.fromString(a[2]);
                } catch (IllegalArgumentException e) {
                    return -1;
                }
                Holder h;
                if (level.getEntity(id) instanceof ServerPlayer o) {
                    if (role.equals(ADVISOR)) {
                        return -1;
                    }
                    h = of(o);
                } else if (level.getEntity(id) instanceof Villager v && v.isAlive()) {
                    h = of(v);
                    feel(level, bell, p, v, 1);
                } else {
                    return Ledger.APPOINT;
                }
                b.held.put(role, h);
                LifeState.save();
                Treasury.note(level, bell, p.getName().getString() + " made " + h.name + " the " + name(role));
                Works.say(p, Msg.g(h.name) + " is now the " + Msg.g(name(role)) + " of " + place + ".", ChatFormatting.GOLD);
                if (h.kind.equals("p") && !h.id.equals(p.getUUID().toString())
                        && level.getServer().getPlayerList().getPlayer(id) instanceof ServerPlayer o) {
                    Works.say(o, Msg.g(p.getName().getString()) + " made you the " + Msg.g(name(role)) + " of " + place + ".",
                            ChatFormatting.GOLD);
                }
                if (h.kind.equals("v") && mob(level, h) instanceof Mob m) {
                    VillagesRebuiltApi.fire(m, p, "title_given", name(role));
                }
                return Ledger.ROLES;
            }
            case "revoke", "resign" -> {
                Holder h = b.held.get(a[2]);
                boolean self = h != null && h.kind.equals("p") && h.id.equals(p.getUUID().toString());
                if (h == null || !(elder || a[1].equals("resign") && self)) {
                    return Ledger.ROLES;
                }
                b.held.remove(a[2]);
                LifeState.save();
                if (self) {
                    Treasury.note(level, bell, p.getName().getString() + " gave up the title of " + name(a[2]));
                    Works.say(p, "You're no longer the " + Msg.g(name(a[2])) + ".", ChatFormatting.GOLD);
                } else {
                    Treasury.note(level, bell, p.getName().getString() + " dismissed " + h.name + " as " + name(a[2]));
                    Works.say(p, Msg.g(h.name) + " is no longer the " + Msg.g(name(a[2])) + ".", ChatFormatting.GOLD);
                    if (h.kind.equals("v") && mob(level, h) instanceof Mob m) {
                        feel(level, bell, p, m, -1);
                        VillagesRebuiltApi.fire(m, p, "title_taken", name(a[2]));
                    }
                }
                return Ledger.ROLES;
            }
            default -> {
                return -1;
            }
        }
    }

    /** A title given by vote. */
    static void grant(ServerLevel level, BlockPos bell, String role, Mob m) {
        Book b = book(level, bell);
        if (b.held.containsKey(role)) {
            return;
        }
        b.held.values().removeIf(h -> h.kind.equals("v") && h.id.equals(m.getUUID().toString()));
        b.held.put(role, of(m));
        LifeState.save();
    }

    /** Whoever this is gives up any title they hold (banished, say). */
    static void vacate(String id) {
        for (Book b : all().values()) {
            if (b.held != null && b.held.values().removeIf(h -> h.id.equals(id))) {
                LifeState.save();
            }
        }
    }

    /** For a villager's proposal: an empty title and a neighbour suited to it, or null. */
    static Votes.Item titleSuggestion(ServerLevel level, BlockPos bell) {
        Book b = book(level, bell);
        Mob elder = Elder.elder(level, bell);
        Set<String> titled = new HashSet<>();
        for (Holder h : b.held.values()) {
            titled.add(h.id);
        }
        for (Role r : ROLES) {
            if (r.id().equals(ADVISOR) || b.held.containsKey(r.id())) {
                continue;
            }
            for (Villager v : Laws.folk(level, bell)) {
                if (v != elder && !titled.contains(v.getUUID().toString()) && suits(v, r.id())) {
                    String n = v.getName().getString();
                    return Votes.item("title", r.id(), v.getUUID().toString(), n, "Make " + n + " the " + r.name());
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- upkeep

    /** A villager with a title dies: it falls back to the Elder. */
    static void onDeath(LivingDeathEvent e) {
        if (!(e.getEntity() instanceof Mob v) || !(v.level() instanceof ServerLevel level)) {
            return;
        }
        String id;
        if (v instanceof Villager) {
            id = v.getUUID().toString();
        } else if (v.getPersistentData().contains(Militia.KEY)) {
            // out with a sword for the night: the villager they were is the one who held it
            var saved = v.getPersistentData().getCompound(Militia.KEY);
            if (!saved.hasUUID("UUID")) {
                return;
            }
            id = saved.getUUID("UUID").toString();
        } else if (Zombies.former(v) && Zombies.was(v) != null) {
            id = Zombies.was(v).toString(); // a villager turned zombie: their titles fall as if they'd died a villager
        } else {
            return;
        }
        BlockPos bell = Crimes.bell(level, v.blockPosition(), 96);
        vacate(level, bell, id, ", died; the title falls to the Elder");
    }

    /** A villager's titles (in any village) fall back to the Elder, noted in the village's record. */
    private static void vacate(ServerLevel level, BlockPos bell, String id, String why) {
        for (Book b : all().values()) {
            if (b.held == null) {
                continue;
            }
            var it = b.held.entrySet().iterator();
            while (it.hasNext()) {
                var en = it.next();
                if (en.getValue().kind.equals("v") && en.getValue().id.equals(id)) {
                    it.remove();
                    LifeState.save();
                    if (bell != null) {
                        Treasury.note(level, bell, en.getValue().name + ", the " + name(en.getKey()) + why);
                    }
                }
            }
        }
    }

    /** Every five seconds: a village found already standing gets its first Advisor and one other title. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 100 != 83) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos near = Crimes.bell(level, p.blockPosition(), 64);
            if (near == null) {
                continue;
            }
            BlockPos bell = Crimes.main(level, near);
            if (seen.add(Builds.vkey(level, bell))) {
                seed(level, bell);
                missing(level, bell);
            }
        }
    }

    /**
     * Titles held by villagers nobody has seen for a whole day while someone was about the village (lost some way
     * the village didn't see: turned by a zombie, wandered off for good) fall back to the Elder.
     */
    private static void missing(ServerLevel level, BlockPos bell) {
        Book b = book(level, bell);
        long now = level.getGameTime();
        Set<String> levy = new HashSet<>();
        for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(bell).inflate(96, 48, 96),
                m -> m.isAlive() && m.getPersistentData().contains(Militia.KEY))) {
            var saved = m.getPersistentData().getCompound(Militia.KEY);
            if (saved.hasUUID("UUID")) {
                levy.add(saved.getUUID("UUID").toString());
            }
        }
        List<String> gone = new ArrayList<>();
        for (Holder h : b.held.values()) {
            if (!h.kind.equals("v")) {
                continue;
            }
            net.minecraft.world.entity.Entity e;
            try {
                e = level.getEntity(UUID.fromString(h.id));
            } catch (IllegalArgumentException ex) {
                continue;
            }
            if (e != null && e.isAlive() || levy.contains(h.id) || h.seen <= 0 || now < h.seen) {
                h.seen = now;
            } else if (now - h.seen > 24000L) {
                gone.add(h.id);
            }
        }
        for (String id : gone) {
            vacate(level, bell, id, ", hasn't been seen in a day; the title falls to the Elder");
        }
    }

    private static void seed(ServerLevel level, BlockPos bell) {
        Book b = book(level, bell);
        if (b.seeded) {
            return;
        }
        if (Settlements.ofBell(level, bell) != null) {
            b.seeded = true; // a founded village starts with the Elder running everything
            LifeState.save();
            return;
        }
        Mob elder = Elder.elder(level, bell);
        List<Villager> folk = new ArrayList<>(Laws.folk(level, bell));
        folk.remove(elder);
        if (folk.size() < 2) {
            return; // not everyone's about yet
        }
        java.util.Random rng = new java.util.Random();
        Villager adv = folk.remove(rng.nextInt(folk.size()));
        b.held.put(ADVISOR, of(adv));
        String role = List.of(TREASURER, PLANNER, STEWARD, WALLWARDEN, WAYMASTER, MARSHAL).get(rng.nextInt(6));
        Villager pick = null;
        for (Villager v : folk) {
            if (suits(v, role)) {
                pick = v;
                break;
            }
        }
        if (pick == null) {
            pick = folk.get(rng.nextInt(folk.size()));
        }
        b.held.put(role, of(pick));
        folk.remove(pick);
        Treasury.note(level, bell, adv.getName().getString() + " serves as Advisor");
        Treasury.note(level, bell, pick.getName().getString() + " serves as " + name(role));
        if (Laws.voting(level, bell) == 2) {
            // only title-holders vote here: more of the village holds one (3 or 4 titles in all)
            List<String> more = new ArrayList<>(List.of(TREASURER, PLANNER, STEWARD, WALLWARDEN, WAYMASTER, MARSHAL));
            more.remove(role);
            java.util.Collections.shuffle(more, rng);
            int extra = 1 + rng.nextInt(2);
            for (String r : more) {
                if (extra <= 0 || folk.isEmpty()) {
                    break;
                }
                Villager v = folk.stream().filter(x -> suits(x, r)).findFirst().orElse(folk.get(rng.nextInt(folk.size())));
                folk.remove(v);
                b.held.put(r, of(v));
                Treasury.note(level, bell, v.getName().getString() + " serves as " + name(r));
                extra--;
            }
        }
        b.seeded = true;
        LifeState.save();
    }

    /** The trade that fits a title, for a village's first holder. */
    private static boolean suits(Villager v, String role) {
        VillagerProfession pr = v.getVillagerData().getProfession();
        return switch (role) {
            case TREASURER -> pr == VillagerProfession.CLERIC || pr == VillagerProfession.LIBRARIAN;
            case PLANNER -> pr == VillagerProfession.MASON;
            case STEWARD -> pr == VillagerProfession.SHEPHERD || pr == VillagerProfession.BUTCHER;
            case WALLWARDEN -> pr == VillagerProfession.TOOLSMITH;
            case WAYMASTER -> pr == VillagerProfession.CARTOGRAPHER;
            case MARSHAL -> pr == VillagerProfession.WEAPONSMITH || pr == VillagerProfession.ARMORER;
            default -> false;
        };
    }
}
