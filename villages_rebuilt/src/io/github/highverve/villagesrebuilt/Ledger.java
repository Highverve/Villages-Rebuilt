package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/**
 * The Village Ledger: right-clicking a village's bell opens it (crouch to ring the bell as usual). Pages for the
 * village at a glance, its people (each can be called to the bell), and what it's building; Send Home rings the
 * bell the vanilla way, Call Everyone gathers the village at the bell.
 */
final class Ledger {
    private Ledger() {
    }

    private record Open(String dim, BlockPos bell) {
    }

    private static final Map<UUID, Open> OPEN = new HashMap<>();
    /** The bell each player opened the Ledger at (a village may have several, or its bell may have moved). */
    private static final Map<UUID, BlockPos> RING = new HashMap<>();

    /** The bell this player is using: the one they clicked, else the village's own. */
    static BlockPos ringOf(ServerPlayer p, BlockPos bell) {
        BlockPos r = RING.get(p.getUUID());
        return r != null && r.distSqr(bell) < 200 * 200 ? r : bell;
    }
    /** Page numbers, for coming back to a page. */
    static final int BUILDINGS = 5, PATHWAYS = 6, PALISADES = 7, DECONSTRUCTION = 8, RECRUITS = 9, RECRUIT = 10, POLITICS = 11, LAWS = 12, TRIBUTE = 13, ROLES = 14, APPOINT = 15, VOTES = 16, PROPOSE = 17, RECORD = 18, CALENDAR = 19, EXPEDITIONS = 20, EXPEDITION = 21, REALM = 22, DETAILS = 23, SIGNAGE = 24, PAL_HISTORY = 25, TESTING = 26, SIGN_STYLE = 27, AUXILIARY = 28, WATCH = 29, FOLK = 1;
    static final int NOTICES = 38;
    /** Folk's sub-pages: the village's people, and the villages around it. */
    static final int VILLAGERS = 39, NEIGHBOURS = 40;
    /** Call a Vote's own pages. */
    static final int PROPOSE_ALLY = 30, PROPOSE_BUILD = 31, PROPOSE_PARDON = 32, PROPOSE_NAME = 33, PROPOSE_TITLE = 34,
            PROPOSE_HOLDER = 35, PROPOSE_BANISH = 36, PAST_VOTES = 37;
    /** Villagers called to the bell (from the Ledger), so a ring sending everyone home can let them go. */
    private static final java.util.Set<UUID> CALLED = new java.util.HashSet<>();

    static void init() {
        Net.on("ledger", Ledger::onAction);
        Votes.init();
    }

    /** Lets go of everyone called to this bell, so they can answer its ring and hurry home. */
    private static void dismiss(ServerLevel level, BlockPos bell, int r) {
        if (CALLED.isEmpty()) {
            return;
        }
        for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(r + 16, 32, r + 16),
                v -> CALLED.contains(v.getUUID()))) {
            CALLED.remove(v.getUUID());
            Builds.release(v.getUUID());
            v.getBrain().eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET);
            v.getBrain().eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.LOOK_TARGET);
            v.getNavigation().stop();
        }
    }

    /**
     * The client's side of a plain right-click on a bell: the click is the bell's (the Ledger, a vote), so whatever's in
     * hand isn't used as well (eaten, thrown, placed). The server still gets the click. Sneaking leaves it alone.
     */
    static void onClientBell(PlayerInteractEvent.RightClickBlock e) {
        if (e.isCanceled() || !e.getLevel().isClientSide() || e.getEntity().isSecondaryUseActive()
                || !(e.getLevel().getBlockState(e.getPos()).getBlock() instanceof BellBlock)) {
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
    }

    static void onRightClickBell(PlayerInteractEvent.RightClickBlock e) {
        if (e.isCanceled() || !(e.getLevel() instanceof ServerLevel level) || !(e.getEntity() instanceof ServerPlayer p)
                || e.getHand() != InteractionHand.MAIN_HAND
                || !(level.getBlockState(e.getPos()).getBlock() instanceof BellBlock)) {
            return;
        }
        if (p.isSecondaryUseActive()) {
            BlockPos b = Crimes.bell(level, e.getPos(), 4);
            if (b != null) {
                dismiss(level, b, radius(level, b)); // rung by hand: the called villagers answer it too
            }
            return;
        }
        BlockPos bell = Crimes.bell(level, e.getPos(), 4);
        if (bell == null || Settlements.ofBell(level, bell) == null && level.getEntitiesOfClass(Mob.class,
                new AABB(bell).inflate(48, 24, 48), m -> m.isAlive() && (m instanceof Villager || GuardCompat.isGuard(m))).isEmpty()) {
            return; // a bell on its own rings as ever
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        RING.put(p.getUUID(), e.getPos().immutable());
        show(level, bell, p, 0);
    }

    /**
     * Beds still held for villagers who aren't around any more (taken up as guards before that let them go, say):
     * freed, so others can sleep there. Beds of players' houses, and of anyone out on guard tonight, stay held.
     */
    private static void freeLostBeds(ServerLevel level, BlockPos bell, int r) {
        AABB area = new AABB(bell).inflate(r + 64, 48, r + 64);
        if (!level.getEntitiesOfClass(Mob.class, area, m -> m.getPersistentData().contains(Militia.KEY)).isEmpty()) {
            return;
        }
        java.util.Set<BlockPos> claimed = new java.util.HashSet<>();
        for (Villager v : level.getEntitiesOfClass(Villager.class, area, Villager::isAlive)) {
            v.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.HOME).ifPresent(g -> {
                if (g.dimension() == level.dimension()) {
                    claimed.add(g.pos());
                }
            });
        }
        String dim = level.dimension().location().toString();
        for (Houses.Deed d : LifeState.data.deeds) {
            if (d.dim.equals(dim)) {
                for (int[] b : d.beds) {
                    claimed.add(new BlockPos(b[0], b[1], b[2]));
                }
            }
        }
        var poi = level.getPoiManager();
        List<BlockPos> lost = poi.getInRange(h -> h.is(PoiTypes.HOME), bell, r, PoiManager.Occupancy.IS_OCCUPIED)
                .map(net.minecraft.world.entity.ai.village.poi.PoiRecord::getPos).filter(b -> !claimed.contains(b)).toList();
        for (BlockPos b : lost) {
            Houses.freeBed(poi, b);
        }
        if (!lost.isEmpty()) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] freed {} bed(s) nobody was using at {}", lost.size(), bell.toShortString());
        }
    }

    private static int radius(ServerLevel level, BlockPos bell) {
        Settlements.Settlement s = Settlements.ofBell(level, bell);
        return s != null ? s.radius : 64;
    }

    private static String job(Mob m) {
        if (GuardCompat.isGuard(m)) {
            return m.getPersistentData().contains(Militia.KEY) ? "Guard for the night" : "Guard";
        }
        if (!(m instanceof Villager v)) {
            return "";
        }
        if (v.isBaby()) {
            return "Child";
        }
        String elder = "";
        VillagerProfession prof = v.getVillagerData().getProfession();
        if (prof == VillagerProfession.NONE) {
            return elder + "No job yet";
        }
        String n = prof.name();
        n = Character.toUpperCase(n.charAt(0)) + n.substring(1).replace('_', ' ');
        if (prof == VillagerProfession.NITWIT) {
            return elder + n;
        }
        String[] lvl = {"", "Novice", "Apprentice", "Journeyman", "Expert", "Master"};
        int l = Math.max(1, Math.min(5, v.getVillagerData().getLevel()));
        return elder + n + " · " + lvl[l];
    }

    /** What's on, day by day, for the next few days: {what, about}, by day. */
    static java.util.TreeMap<Long, List<String[]>> days(ServerLevel level, BlockPos bell, int ahead) {
        java.util.TreeMap<Long, List<String[]>> out = new java.util.TreeMap<>();
        long today = level.getDayTime() / 24000L;
        if (LifeSettings.get().calendar && level.dimensionType().hasSkyLight()) {
            for (long d = today; d <= today + ahead; d++) {
                String k = Calendar.kind(d);
                if (k != null) {
                    out.computeIfAbsent(d, x -> new ArrayList<>()).add(new String[] {Calendar.name(k), Calendar.about(k)});
                }
            }
        }
        for (Object[] e : Events.upcoming(level, bell)) {
            long d = (long) e[0];
            if (d >= today && d <= today + ahead) {
                out.computeIfAbsent(d, x -> new ArrayList<>()).add(new String[] {(String) e[1], ""});
            }
        }
        for (Object[] ex : Expeditions.calendar(level, bell)) {
            if ((long) ex[0] >= today && (long) ex[0] <= today + ahead) {
                out.computeIfAbsent((long) ex[0], x -> new ArrayList<>()).add(new String[] {(String) ex[1], (String) ex[2]});
            }
        }
        for (Votes.Proposal v : Votes.scheduled(Votes.book(level, bell))) {
            if (v.day >= today && v.day <= today + ahead) {
                out.computeIfAbsent(v.day, x -> new ArrayList<>()).add(new String[] {"Vote at " + Laws.clock(
                        Votes.voteTime(level, bell)), v.byName + " proposes to " + Votes.kindName(v.kind)});
            }
        }
        return out;
    }

    /** For the Elder's News in the talk: today's doings, last night's losses, and any threat or horde. */
    static String news(ServerLevel level, BlockPos bell) {
        List<String> parts = new ArrayList<>();
        List<String[]> today = days(level, bell, 0).getOrDefault(level.getDayTime() / 24000L, List.of());
        if (!today.isEmpty()) {
            parts.add("Today: " + String.join(", ", merged(today)) + ".");
        }
        int lost = Threats.lostLastNight(level, bell);
        if (lost > 0) {
            parts.add(lost == 1 ? "We lost one of our own last night." : "We lost " + lost + " of our own last night.");
        }
        String[] threat = Threats.request(level, bell);
        if (threat != null) {
            parts.add("Folk come in early until the " + threat[0] + " are dealt with.");
        }
        if (Hordes.active(level, bell)) {
            parts.add("The doors stay barred until dawn.");
        }
        return parts.isEmpty() ? "~A quiet day. Nothing worth telling." : "~" + String.join(" ", parts);
    }

    /** The day's lines by name, the same one once ("2 votes at 3pm" for two proposals at the bell). */
    private static List<String> merged(List<String[]> lines) {
        Map<String, Integer> n = new java.util.LinkedHashMap<>();
        for (String[] x : lines) {
            n.merge(x[0], 1, Integer::sum);
        }
        List<String> out = new ArrayList<>();
        n.forEach((k, c) -> out.add(c > 1 && k.startsWith("Vote at ") ? c + " votes at " + k.substring(8) : k));
        return out;
    }

    static void show(ServerLevel level, BlockPos bell, ServerPlayer p, int page) {
        BellCall.opened(level, bell, p);
        Elder.elderName(level, bell); // checks the elder is still around (a new one if they've wandered off)
        int r = radius(level, bell);
        AABB area = new AABB(bell).inflate(r, 32, r);
        List<Villager> folk = level.getEntitiesOfClass(Villager.class, area, Membership.mine(level, bell, Villager::isAlive));
        List<Mob> guards = level.getEntitiesOfClass(Mob.class, area, m -> m.isAlive() && GuardCompat.isGuard(m));
        int golems = level.getEntitiesOfClass(IronGolem.class, area, IronGolem::isAlive).size();
        long kids = folk.stream().filter(Villager::isBaby).count();
        Settlements.Settlement st = Settlements.ofBell(level, bell);
        String place = Standing.placeName(level, bell);
        boolean advisor = Houses.advisor(level, bell, p);

        // ---- overview
        List<Net.Row> over = new ArrayList<>();
        String elderId = Rank.elderPlayer(level, bell), elderName = Rank.elderName(level, bell);
        over.add(new Net.Row("Elder: " + (p.getUUID().toString().equals(elderId) ? "You" : elderName == null ? "none yet"
                : elderName), elderId != null ? "A player" : "The village's eldest", List.of("minecraft:golden_helmet"), "", ""));
        int raids = Omens.heroCount(level, bell, p);
        if (raids > 0) {
            over.add(new Net.Row("Hero of " + place, "You defended against " + raids + (raids == 1 ? " raid" : " raids") + " here",
                    List.of("minecraft:totem_of_undying"), "", ""));
        }
        List<String[]> today = days(level, bell, 0).getOrDefault(level.getDayTime() / 24000L, List.of());
        over.add(new Net.Row(today.isEmpty() ? "Today: an ordinary day" : "Today: " + today.get(0)[0],
                today.isEmpty() ? "" : today.size() > 1 ? String.join(" · ", merged(today.subList(1, today.size()))) : today.get(0)[1], List.of("minecraft:clock"), "", ""));
        over.add(new Net.Row("Population: " + (folk.size() + guards.size()), folk.size() + " villagers" + (kids > 0
                ? " (" + kids + (kids == 1 ? " child)" : " children)") : "") + ", " + guards.size()
                + (guards.size() == 1 ? " guard" : " guards") + (golems > 0 ? ", " + golems + (golems == 1 ? " golem" : " golems") : "")));
        List<Net.Row> details = new ArrayList<>();
        if (st != null) {
            details.add(new Net.Row("Founded on day " + (st.day + 1), "by " + st.founderName + " with a Village Charter"));
        }
        details.add(new Net.Row("Seal of " + place, "Flown by the doors and gateways · the Elder sells copies",
                List.of(Seals.icon(level, bell)), "", ""));
        String style = Builds.styleOf(level, bell);
        details.add(new Net.Row("Style: " + Builds.styleLabel(style), Builds.styleMod(style), Builds.styleBlocks(level, style),
                "", ""));
        var poi = level.getPoiManager();
        freeLostBeds(level, bell, r);
        long beds = poi.getCountInRange(h -> h.is(PoiTypes.HOME), bell, r, PoiManager.Occupancy.ANY);
        long freeBeds = poi.getCountInRange(h -> h.is(PoiTypes.HOME), bell, r, PoiManager.Occupancy.HAS_SPACE);
        long jobs = poi.getCountInRange(h -> h.is(net.minecraft.tags.PoiTypeTags.ACQUIRABLE_JOB_SITE), bell, r,
                PoiManager.Occupancy.ANY);
        long freeJobs = poi.getCountInRange(h -> h.is(net.minecraft.tags.PoiTypeTags.ACQUIRABLE_JOB_SITE), bell, r,
                PoiManager.Occupancy.HAS_SPACE);
        details.add(new Net.Row("Beds: " + beds, freeBeds + " free", List.of("minecraft:red_bed"), "", ""));
        details.add(new Net.Row("Workstations: " + jobs, freeJobs + " free", List.of("minecraft:crafting_table"), "", ""));
        details.addAll(Houses.saleRows(level, bell, p));
        BlockPos home = Crimes.main(level, bell);
        for (Neighbours.Near nb : Neighbours.nearest(level, home, Neighbours.startAt(level, home), LifeSettings.get().neighbourVillages)) {
            details.add(new Net.Row("Neighbour: " + nb.name(), "~" + (nb.dist() / 50 * 50) + " blocks " + nb.dir(),
                    List.of("minecraft:map"), "", ""));
        }
        int regard = Crimes.villageRegard(level, bell, p);
        String feel = regard >= 70 ? "Deeply trusted" : regard >= 40 ? "Well liked" : regard >= 15 ? "Liked"
                : regard > -15 ? "Not well known yet" : regard > -40 ? "Viewed warily" : regard > -70 ? "Disliked" : "Hated";
        int rank = Rank.of(level, bell, p);
        over.add(new Net.Row("You: " + (rank > Rank.STRANGER ? Rank.name(rank) + " " : "") + p.getName().getString(),
                feel + " here · Standing " + regard, List.of(), "", "", List.of(), List.of(), "goto:" + RECORD));
        List<Net.Row> record = new ArrayList<>();
        record.add(new Net.Row((rank > Rank.STRANGER ? Rank.name(rank) + " " : "") + p.getName().getString(),
                feel + " here · Standing " + regard, List.of("minecraft:player_head"), "", ""));
        record.addAll(Crimes.recordRows(level, bell, p));
        List<Net.Row> calendar = new ArrayList<>();
        long today0 = level.getDayTime() / 24000L;
        for (var en : days(level, bell, 15).entrySet()) {
            long d = en.getKey();
            calendar.add(Net.divider("Day " + (d + 1) + (d == today0 ? " · today" : d == today0 + 1 ? " · tomorrow" : "")));
            for (String[] e : en.getValue()) {
                calendar.add(new Net.Row(e[0], e[1]));
            }
        }
        List<Net.Row> overButtons = List.of(new Net.Row("Send Home", "", List.of(), "", "home"),
                new Net.Row("Call Everyone", "", List.of(), "", "callall"));

        // ---- people
        List<Mob> people = new ArrayList<>(folk);
        people.addAll(guards);
        people.sort(Comparator.<Mob>comparingInt(Roles::order) // the Elder, the Advisor and title-holders first
                .thenComparing(m -> m.getName().getString().toLowerCase(java.util.Locale.ROOT)));
        List<Net.Row> rows = new ArrayList<>();
        // the village's own people first, then its standing guards (the night levy are villagers, listed as such)
        List<Mob> standing = new ArrayList<>();
        for (Mob m : people) {
            if (GuardCompat.isGuard(m) && !m.getPersistentData().contains(Militia.KEY)) {
                standing.add(m);
            }
        }
        people.removeAll(standing);
        if (!people.isEmpty() || !standing.isEmpty()) {
            rows.add(Net.divider("Village"));
        }
        List<Mob> listed = new ArrayList<>(people);
        listed.add(null); // where the guards' heading goes
        listed.addAll(standing);
        for (Mob m : listed) {
            if (m == null) {
                if (!standing.isEmpty()) {
                    rows.add(Net.divider("Guards"));
                }
                continue;
            }
            boolean elder = Elder.elderOf(m) != null;
            int rg = Regard.get(m, p);
            String title = Roles.titleOf(m);
            rows.add(new Net.Row(m.getName().getString(), title != null ? title + " · " + job(m) : job(m), List.of(Net.TAG + (rg > 0 ? "+" : "") + rg),
                    m.isSleeping() ? "" : "Call",
                    "call:" + m.getUUID(), elder ? List.of("minecraft:bell") : List.of(),
                    elder ? List.of("Elder") : List.of(), "inspect:" + m.getUUID()).withView("cam:e:" + m.getId())
                    .withAdjust(Testing.allowed(p) ? "cre:reg:" + m.getId() : ""));
        }
        // villagers turned zombie: still the village's, in the jail or out there
        for (net.minecraft.world.entity.monster.ZombieVillager z : level.getEntitiesOfClass(
                net.minecraft.world.entity.monster.ZombieVillager.class, area.inflate(32, 0, 32),
                z -> z.isAlive() && Zombies.former(z))) {
            String where = Jails.prisoner(z) ? (z.isConverting() ? "in the jail, being cured" : "held in the jail") : "loose";
            rows.add(new Net.Row(z.getName().getString(), "Zombie villager · " + where, List.of("minecraft:zombie_villager_spawn_egg"),
                    "", "").withView("cam:e:" + z.getId()));
        }
        // families: each couple, and their children
        List<Net.Row> fam = new ArrayList<>();
        java.util.Set<java.util.UUID> done = new java.util.HashSet<>();
        for (Villager v : folk) {
            java.util.UUID pid = Bonds.partnerId(v);
            if (pid == null || done.contains(v.getUUID())) {
                continue;
            }
            done.add(v.getUUID());
            done.add(pid);
            String other = Bonds.partnerName(v);
            java.util.LinkedHashSet<String> offspring = new java.util.LinkedHashSet<>(Family.children(v));
            if (level.getEntity(pid) instanceof Mob pm) {
                offspring.addAll(Family.children(pm));
            }
            fam.add(new Net.Row(v.getName().getString() + " & " + other, offspring.isEmpty() ? "No children"
                    : (offspring.size() == 1 ? "Child: " : "Children: ") + String.join(", ", offspring), List.of("minecraft:red_bed"), "", ""));
        }
        if (!fam.isEmpty()) {
            rows.add(Net.divider("Families"));
            rows.addAll(fam);
        }
        List<Net.Row> travellers = Traders.rows(level, p);
        if (!travellers.isEmpty()) {
            rows.add(Net.divider("Travellers"));
            rows.addAll(travellers);
        }

        // ---- folk: a summary, with the people and the neighbours a page each
        List<Net.Row> folkHub = new ArrayList<>();
        folkHub.add(new Net.Row("Villagers: " + people.size(), people.isEmpty() ? "Nobody lives here now"
                : fam.size() + (fam.size() == 1 ? " family" : " families"), List.of("minecraft:totem_of_undying"), "", ""));
        folkHub.add(new Net.Row("Guards: " + standing.size(), standing.isEmpty() ? "No standing guards"
                : "Standing guards (the night levy are villagers)", List.of("minecraft:iron_sword"), "", ""));
        if (!travellers.isEmpty()) {
            folkHub.add(new Net.Row("Travellers: " + travellers.size(), "Wandering traders about the village",
                    List.of("minecraft:lead"), "", ""));
        }
        List<Net.Row> nbRows = neighbourRows(level, Crimes.main(level, bell), p);
        folkHub.add(new Net.Row("Neighbours: " + nbRows.size(), nbRows.isEmpty() ? "No villages near enough to know"
                : "The villages around, and how they take to outsiders", List.of("minecraft:map"), "", ""));
        if (nbRows.isEmpty()) {
            nbRows.add(new Net.Row(Net.CENTER, "No villages near enough to know", List.of(), "", ""));
        }

        // ---- building
        List<Net.Row> build = Builds.ledgerRows(level, bell);
        Settlements.Settlement ws = Settlements.wall(level, bell);
        if (ws != null && ws.wallR > 0 && !ws.wallDone && !Palisades.ownOff(level, bell)) {
            Settlements.Settlement st2 = ws;
            build.add(new Net.Row(st2.oldWallR > 0 ? "Raising a wider palisade"
                    : Builds.lobes(st2).size() > st2.lobesReady ? "Walling in more land" : "Raising a palisade",
                    Builds.wallPercent(level, bell, st2) + "% done"));
        }
        List<Net.Row> buildButtons = List.of(new Net.Row("Get Village Hammer", "", List.of(), "", "hammer"),
                new Net.Row("Request a Building", "", List.of(), "",
                        Roles.can(level, bell, p, Roles.PLANNER) ? "request" : Roles.needRole(Roles.PLANNER)));

        OPEN.put(p.getUUID(), new Open(level.dimension().location().toString(), bell));
        // ---- planning: what's going up, and the ways in
        List<Net.Row> planning = new ArrayList<>();
        long building = build.stream().filter(x -> x.sub().contains("% done") && !x.text().startsWith("Raising")).count();
        planning.add(new Net.Row("Buildings: " + (building == 0 ? "nothing under way" : building + " under way"),
                "Request buildings, see their plans"));
        List<Net.Row> pathRows = Paths.rows(level, bell);
        planning.add(new Net.Row("Pathways: " + pathRows.get(0).text().replace("Scheduled: ", "") + " scheduled",
                "Mark paths, choose their blocks"));
        List<Net.Row> palRows = Palisades.rows(level, bell);
        planning.add(new Net.Row("Palisades: " + palRows.get(0).text().replace("Scheduled: ", "") + " scheduled",
                "Mark walls, windows and gates; edit the profiles"));
        int decon = Works.scheduled(level, bell, "decon");
        List<String> mendLines = Repairs.jade(level, bell, p);
        String mending = mendLines.stream().filter(x -> x.startsWith("Repairs")).findFirst().orElse("Repairs: nothing to mend");
        String bill = mendLines.stream().filter(x -> x.startsWith("Repair bill")).findFirst().orElse("");
        planning.add(new Net.Row(mending, bill.isEmpty() ? "Damage in the village is mended by its crews" : "Your " + bill
                .substring(0, 1).toLowerCase(java.util.Locale.ROOT) + bill.substring(1), List.of("minecraft:anvil"), "", ""));
        List<Net.Row> signRows = Signs.rows(level, bell, p);
        int signs = Signs.of(level, bell).placed.size();
        planning.add(new Net.Row("Signage: " + signs + (signs == 1 ? " sign" : " signs") + " up",
                "Who lives and works where, at every door", List.of("minecraft:oak_sign"), "", ""));
        planning.add(Auxiliary.summary(level, bell, p));
        planning.add(new Net.Row("Deconstruction: " + decon + (decon == 1 ? " block" : " blocks") + " to take down",
                "Mark blocks for the village to take down"));

        // ---- the storehouse
        List<Net.Row> store = new ArrayList<>();
        store.add(new Net.Row("Supplies", Storehouse.slotsUsed(level, bell, Storehouse.SUPPLIES) + " of "
                + Storehouse.SIZE + " slots used · paths, palisades, deconstruction", List.of("villages_rebuilt:supplies_key"), "Open",
                "store:supplies"));
        BlockPos mainBell = Crimes.main(level, bell);
        boolean expOpen = Expeditions.open(level, mainBell) || Storehouse.slotsUsed(level, mainBell, Storehouse.EXPEDITIONS) > 0;
        store.add(new Net.Row("Expeditions", expOpen ? Storehouse.slotsUsed(level, mainBell, Storehouse.EXPEDITIONS) + " of "
                + Storehouse.SIZE + " slots used · what expeditions bring home" : "Opens up with expeditions",
                List.of("villages_rebuilt:expedition_key"), "Open", expOpen ? "store:expeditions" : Net.TIP + "Opens up with expeditions"));
        Armory.box(level, mainBell); // a world village's is stocked on first look
        int swords = Armory.weapons(level, mainBell);
        store.add(new Net.Row("Armory", Storehouse.slotsUsed(level, mainBell, Storehouse.ARMORY) + " of " + Storehouse.SIZE
                + " slots used · " + (swords == 0 ? "no swords left for the night levy" : swords + (swords == 1 ? " sword" : " swords")
                + " for the night levy"), List.of("villages_rebuilt:armory_key"), "Open", "store:armory"));
        int left = Disposal.daysLeft(level);
        store.add(new Net.Row("Disposal", Storehouse.slotsUsed(level, mainBell, Storehouse.DISPOSAL) + " of "
                + Storehouse.SIZE + " slots used · emptied " + (left == 0 ? "at midnight" : left == 1 ? "in a day"
                : "in " + left + " days"), List.of("minecraft:composter"), "Open", "store:disposal"));

        Net.show(p, new Net.Board("ledger", place, stage(level, bell, folk.size() + guards.size()) + " Ledger", Roles.gate(level, bell, p, List.of(
                new Net.Page("Overview", over, overButtons).withLinks(1, NOTICES, 2, 3, 9, 11, 20, 4, 19).withCorner("goto:" + DETAILS)
                        .withIcon(Seals.icon(level, bell))
                        .withView(Signs.above(level, bell)).withTools(Testing.allowed(p) ? "goto:" + TESTING : ""),
                new Net.Page("Folk", folkHub, List.of()).withLinks(VILLAGERS, NEIGHBOURS).withIcon("minecraft:totem_of_undying"),
                new Net.Page("Planning", planning, List.of()).withLinks(5, 6, 7, 8, SIGNAGE, AUXILIARY).withIcon("minecraft:writable_book"),
                new Net.Page("Threats", Threats.rows(level, bell), Threats.buttons()).withIcon("minecraft:iron_sword"),
                new Net.Page("Storehouse", store, List.of()).withIcon("minecraft:chest"),
                new Net.Page("Buildings", build, buildButtons).withIcon("villages_rebuilt:village_hammer").withView(Signs.tour(level, bell)),
                new Net.Page("Pathways", pathRows, Paths.buttons(level, bell, Roles.can(level, bell, p, Roles.WAYMASTER))).withIcon("villages_rebuilt:pathway_tool"),
                new Net.Page("Palisades", palRows, Palisades.buttons(level, bell, Roles.can(level, bell, p, Roles.WALLWARDEN))).withIcon("villages_rebuilt:palisade_tool"),
                new Net.Page("Deconstruction", Works.rows(level, bell), Works.buttons(Roles.can(level, bell, p, Roles.PLANNER)))
                        .withIcon("villages_rebuilt:deconstruction_tool"),
                new Net.Page("Allies", Recruits.rows(level, bell, p), Recruits.buttons(Roles.can(level, bell, p, Roles.STEWARD)))
                        .withIcon("minecraft:emerald").withFixed(Recruits.FIXED),
                new Net.Page("Recruit", Recruits.offers(level, bell, p), List.of(), true).withIcon("minecraft:emerald")
                        .withBack(RECRUITS),
                new Net.Page("Politics", Politics.rows(level, bell, p), Politics.buttons())
                        .withIcon("minecraft:golden_helmet").withFixed(Politics.FIXED),
                new Net.Page("Laws", Laws.rows(level, bell, p), List.of()).withIcon("minecraft:writable_book")
                        .withFixed(Laws.FIXED).withBack(POLITICS),
                new Net.Page("Tribute", Tribute.rows(level, bell, p), Tribute.buttons()).withIcon("minecraft:gold_ingot")
                        .withFixed(Tribute.FIXED).withBack(POLITICS),
                new Net.Page("Roles", Roles.rows(level, bell, p), List.of()).withIcon("minecraft:golden_helmet")
                        .withFixed(Roles.FIXED).withBack(POLITICS),
                new Net.Page("Appoint", Roles.candidates(level, bell, p), List.of(), true).withIcon("minecraft:golden_helmet")
                        .withFixed(Roles.PICK_FIXED).withBack(ROLES),
                new Net.Page("Votes", Votes.rows(level, bell, p), Votes.buttons(level, bell, p)).withIcon("minecraft:bell")
                        .withFixed(Votes.FIXED).withBack(POLITICS),
                new Net.Page("Call a Vote", Votes.options(level, bell, p), List.of(), true).withIcon("minecraft:bell")
                        .withFixed(1).withBack(VOTES),
                new Net.Page("Your Record", record, List.of()).withIcon("minecraft:paper").withBack(0),
                new Net.Page("Calendar", calendar, List.of()).withIcon("minecraft:clock"),
                new Net.Page("Expeditions", Expeditions.safe(() -> Expeditions.rows(level, bell, p)), Expeditions.buttons(p))
                        .withIcon("minecraft:compass").withFixed(Expeditions.FIXED),
                new Net.Page("Expedition", Expeditions.safe(() -> Expeditions.land(level, bell, p)), Expeditions.buttons(p))
                        .withIcon("minecraft:compass").withBack(REALM),
                new Net.Page(Expeditions.realmTitle(level, bell, p), Expeditions.safe(() -> Expeditions.realmRows(level, bell, p)),
                        Expeditions.buttons(p)).withIcon("minecraft:compass").withFixed(1).withBack(EXPEDITIONS),
                new Net.Page("Village Details", details, List.of()).withIcon("minecraft:spyglass").withBack(0),
                new Net.Page("Signage", signRows, Signs.buttons(Roles.can(level, bell, p, Roles.PLANNER)))
                        .withIcon("minecraft:oak_sign").withFixed(3),
                new Net.Page("Palisade History", Palisades.history(level, bell), List.of()).withIcon("minecraft:oak_fence")
                        .withBack(PALISADES),
                new Net.Page("Testing", Testing.rows(level, bell, p), List.of()).withIcon("minecraft:command_block")
                        .withBack(0),
                new Net.Page("Sign Style", Signs.styleRows(level, bell, p), List.of()).withIcon("minecraft:glow_ink_sac")
                        .withBack(SIGNAGE),
                new Net.Page("Auxiliary", Auxiliary.rows(level, bell, p), Auxiliary.buttons()).withIcon("villages_rebuilt:aux_builder"),
                new Net.Page("Night Watch", Watch.rows(level, bell, p), Watch.buttons(Roles.can(level, bell, p, Roles.MARSHAL)))
                        .withIcon("minecraft:lantern").withFixed(Watch.FIXED).withBack(RECRUITS),
                new Net.Page("Recruit an Ally", Recruits.voteOffers(level, bell), List.of(), true).withIcon("minecraft:emerald")
                        .withFixed(1).withBack(PROPOSE),
                new Net.Page("Construct a Building", Votes.buildOptions(level, bell), List.of(), true).withIcon("minecraft:bricks")
                        .withFixed(1).withBack(PROPOSE),
                new Net.Page("Pardon a Prisoner", Votes.pardonOptions(level, bell), List.of()).withIcon("minecraft:iron_bars")
                        .withFixed(1).withBack(PROPOSE),
                new Net.Page("Propose a New Name", Votes.nameOptions(level, bell), List.of()).withIcon("minecraft:name_tag")
                        .withFixed(1).withBack(PROPOSE),
                new Net.Page("Propose a Title", Roles.titleRows(level, bell, p, Votes.titlePick(p)), List.of())
                        .withIcon("minecraft:golden_helmet").withFixed(1).withBack(PROPOSE),
                new Net.Page("Propose a " + Roles.name(Votes.titlePick(p)), Votes.holderOptions(level, bell, p), List.of(), true)
                        .withIcon(Roles.icon(Votes.titlePick(p))).withFixed(1).withBack(PROPOSE_TITLE),
                new Net.Page("Banish a Villager", Votes.banishOptions(level, bell, p), List.of(), true)
                        .withIcon("minecraft:barrier").withFixed(1).withBack(PROPOSE),
                new Net.Page("Past Votes", Votes.past(level, bell), List.of(), true).withIcon("minecraft:bell")
                        .withBack(VOTES),
                new Net.Page("Notices", Notices.rows(level, mainBell, p), List.of()).withIcon("minecraft:paper"),
                new Net.Page("Villagers", rows, List.of(), true).withIcon("minecraft:totem_of_undying").withBack(FOLK),
                new Net.Page("Neighbours", nbRows, List.of()).withIcon("minecraft:map").withBack(FOLK))),
                page));
    }

    /** The villages around: how far and which way, how they take to outsiders, and whether a road joins them. */
    private static List<Net.Row> neighbourRows(ServerLevel level, BlockPos main, ServerPlayer p) {
        List<Net.Row> out = new ArrayList<>();
        boolean roads = RoadWeaverRoads.roads(level);
        BlockPos home = roads ? RoadWeaverRoads.endpoint(level, main) : null;
        for (Neighbours.Near nb : Neighbours.nearest(level, main, Neighbours.startAt(level, main),
                Math.max(3, LifeSettings.get().neighbourVillages))) {
            String rule;
            BlockPos theirs = nb.at() != null && level.hasChunkAt(nb.at()) ? Crimes.bell(level, nb.at(), 96) : null;
            if (!LifeSettings.get().outsiderLaw) {
                rule = "";
            } else if (theirs != null) {
                rule = " · " + Tolls.describe(level, theirs);
            } else {
                int r = Tolls.drawn(level, nb.start());
                rule = " · " + (r == Tolls.CLOSED ? "Closed" : r == Tolls.FEE ? "Toll" : "Open");
            }
            String road = "";
            if (home != null) {
                BlockPos there = RoadWeaverRoads.endpoint(level, nb.start().getMiddleBlockPosition(main.getY()));
                road = there != null && RoadWeaverRoads.connected(level, home, there) ? " · a road joins us" : "";
            }
            out.add(new Net.Row(nb.name(), "~" + (nb.dist() / 50 * 50) + " blocks " + nb.dir() + rule + road,
                    List.of("minecraft:map"), "", ""));
        }
        return out;
    }

    /** How big the place has grown, by its people (villagers and guards): Hamlet, Village, then Town. */
    static String stage(int people) {
        return STAGES[stageOf(people)];
    }

    private static final String[] STAGES = {"Hamlet", "Village", "Town"};

    private static int stageOf(int people) {
        return people < 8 ? 0 : people < 25 ? 1 : 2;
    }

    /**
     * The place's stage, never going back: once grown to a Village or a Town it keeps the name (the houses built for
     * that many are still standing), whatever befalls its people.
     */
    static String stage(ServerLevel level, BlockPos bell, int people) {
        String k = Builds.vkey(level, Crimes.main(level, bell));
        int was = LifeState.data.stages.getOrDefault(k, 0), now = stageOf(people);
        if (now > was) {
            LifeState.data.stages.put(k, now);
            LifeState.save();
            was = now;
        }
        return STAGES[Math.max(0, Math.min(2, was))];
    }

    /** What a villager or guard is up to, in a few words. */
    private static String doing(ServerLevel level, Mob m) {
        if (m.isSleeping()) {
            return "Asleep";
        }
        if (m.getPersistentData().contains(Militia.KEY)) {
            return "Standing guard for the night";
        }
        if (!(m instanceof Villager v)) {
            return GuardCompat.isGuard(m) ? "On guard" : "";
        }
        String b = Builds.doing(level, v.getUUID());
        if (b != null) {
            return b;
        }
        if (Repairs.mending(v.getUUID())) {
            return "Mending the village";
        }
        if (CALLED.contains(v.getUUID())) {
            return "Answering your call at the bell";
        }
        var a = v.getBrain().getActiveNonCoreActivity().orElse(null);
        if (a == null) {
            return "Wandering about";
        }
        if (a == net.minecraft.world.entity.schedule.Activity.WORK) {
            return "Working at their workstation";
        }
        if (a == net.minecraft.world.entity.schedule.Activity.REST) {
            return "Heading to bed";
        }
        if (a == net.minecraft.world.entity.schedule.Activity.MEET) {
            return "Meeting with the others";
        }
        if (a == net.minecraft.world.entity.schedule.Activity.PLAY) {
            return "Playing";
        }
        if (a == net.minecraft.world.entity.schedule.Activity.PANIC) {
            return "Panicking!";
        }
        if (a == net.minecraft.world.entity.schedule.Activity.HIDE) {
            return "Hiding indoors (the bell rang)";
        }
        if (a == net.minecraft.world.entity.schedule.Activity.RAID
                || a == net.minecraft.world.entity.schedule.Activity.PRE_RAID) {
            return "Sheltering from a raid";
        }
        return "Wandering about";
    }

    private static void inspect(ServerLevel level, ServerPlayer p, Mob m) {
        List<Net.Row> rows = new ArrayList<>();
        int regard = Regard.get(m, p);
        String feel = regard >= 70 ? "Trusts you completely" : regard >= 40 ? "Likes you a lot" : regard >= 15
                ? "Likes you" : regard > -15 ? "Doesn't know you well yet" : regard > -40 ? "Wary of you"
                : regard > -70 ? "Dislikes you" : "Can't stand you";
        rows.add(new Net.Row("Regard: " + (regard > 0 ? "+" : "") + regard, feel + (Regard.hostile(m, p) ? " · hostile" : "")));
        rows.add(new Net.Row("Health: " + (int) Math.ceil(m.getHealth()) + " / " + (int) m.getMaxHealth(),
                m.getHealth() < m.getMaxHealth() * 0.5f ? "Badly hurt" : m.getHealth() < m.getMaxHealth() ? "Hurt" : "Well"));
        rows.add(new Net.Row("Doing: " + doing(level, m), ""));
        if (m instanceof Villager wv) {
            String made = Workshops.madeToday(wv);
            if (made != null) {
                rows.add(new Net.Row("Today: " + made, "Their day's work"));
            }
            if (wv.getVillagerData().getProfession() == net.minecraft.world.entity.npc.VillagerProfession.FARMER
                    && wv.getPersistentData().contains(Workshops.CROPS)) {
                List<String> grows = new ArrayList<>();
                for (var it : Workshops.crops(wv)) {
                    grows.add(new net.minecraft.world.item.ItemStack(it).getHoverName().getString());
                }
                rows.add(new Net.Row("Grows: " + String.join(", ", grows), ""));
            }
            if (wv.getVillagerData().getProfession() == net.minecraft.world.entity.npc.VillagerProfession.FISHERMAN
                    && wv.getPersistentData().contains(Workshops.FISH)) {
                List<String> fish = new ArrayList<>();
                for (var it : Workshops.catches(level, wv)) {
                    fish.add(new net.minecraft.world.item.ItemStack(it).getHoverName().getString());
                }
                rows.add(new Net.Row("Catches: " + String.join(", ", fish), ""));
            }
            if (wv.getVillagerData().getProfession() == net.minecraft.world.entity.npc.VillagerProfession.CLERIC
                    && wv.getPersistentData().contains(Workshops.POTIONS)) {
                List<String> pots = new ArrayList<>();
                for (var pot : Workshops.remedies(wv)) {
                    pots.add(net.minecraft.world.item.alchemy.PotionContents.createItemStack(
                            net.minecraft.world.item.Items.POTION, pot).getHoverName().getString());
                }
                rows.add(new Net.Row("Brews: " + String.join(", ", pots), ""));
            }
        }
        String need = Requests.jade(m);
        rows.add(new Net.Row(need != null ? need : "No open requests", need != null ? "An open request" : ""));
        String lost = Lost.jade(m);
        if (lost != null) {
            rows.add(new Net.Row(lost, ""));
        }
        if (m instanceof Villager v) {
            var brain = v.getBrain();
            boolean bed = brain.getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.HOME).isPresent();
            boolean site = brain.getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.JOB_SITE).isPresent();
            rows.add(new Net.Row(bed ? "Has a bed" : "No bed of their own", v.isBaby() ? "" : site ? "Has a workstation"
                    : "No workstation"));
        }
        String partner = Bonds.partnerName(m);
        if (partner != null) {
            rows.add(new Net.Row("Partner: " + partner, ""));
        }
        var parents = Family.parents(m);
        if (parents.size() == 2) {
            rows.add(new Net.Row("Parents: " + parents.get(0) + " & " + parents.get(1), ""));
        }
        var children = Family.children(m);
        if (!children.isEmpty()) {
            rows.add(new Net.Row((children.size() == 1 ? "Child: " : "Children: ") + String.join(", ", children), ""));
        }
        String elderOf = Elder.elderOf(m);
        if (elderOf != null) {
            rows.add(new Net.Row(elderOf.equals("the village") ? "Village Elder" : "Elder of " + elderOf, ""));
        }
        String title = Roles.titleOf(m);
        if (title != null) {
            rows.add(new Net.Row("The village's " + title, ""));
        }
        List<Net.Row> buttons = new ArrayList<>();
        if (!m.isSleeping()) {
            buttons.add(new Net.Row("Call to the Bell", "", List.of(), "", "call:" + m.getUUID()));
        }
        BlockPos home = Crimes.bell(level, m.blockPosition(), 96);
        if (home != null && !m.isBaby() && Elder.elderOf(m) == null && Rank.atLeast(level, home, p, Rank.ADVISOR)) {
            buttons.add(new Net.Row("Propose Banishing", "", List.of(), "", "vote:add:banish:" + m.getUUID()));
        }
        Net.show(p, new Net.Board("ledger", m.getName().getString(), job(m),
                List.of(new Net.Page("Details", rows, buttons)), 0, true));
    }

    /** The Ledger again, on this page, for the village the player last opened it at (if still near). */
    static void reshow(ServerPlayer p, int page) {
        Open o = OPEN.get(p.getUUID());
        if (o != null && p.level() instanceof ServerLevel level && level.dimension().location().toString().equals(o.dim())
                && p.blockPosition().distSqr(ringOf(p, o.bell())) <= 24 * 24) {
            show(level, o.bell(), p, page);
        }
    }

    private static void onAction(ServerPlayer p, String action, String text, boolean toggled) {
        Open o = OPEN.get(p.getUUID());
        if (o == null || !(p.level() instanceof ServerLevel level) || !level.dimension().location().toString().equals(o.dim())
                || p.blockPosition().distSqr(ringOf(p, o.bell())) > 24 * 24) {
            return;
        }
        BlockPos bell = o.bell(), ring = ringOf(p, bell);
        String place = Standing.placeName(level, bell);
        int r = radius(level, bell);
        String refused = Roles.check(level, bell, p, action);
        if (refused != null) {
            p.displayClientMessage(Component.literal(refused.substring(Net.TIP.length())).withStyle(ChatFormatting.RED), true);
            return;
        }
        switch (action) {
            case "home" -> {
                dismiss(level, bell, r);
                if (level.getBlockState(ring).getBlock() instanceof BellBlock b) {
                    b.attemptToRing(p, level, ring, null); // the vanilla bell: everyone hurries indoors
                }
            }
            case "callall" -> {
                int n = 0;
                for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(r, 32, r),
                        Membership.mine(level, bell, v -> v.isAlive() && !v.isSleeping() && !v.isBaby()))) {
                    BlockPos spot = ring.offset(level.random.nextInt(9) - 4, 0, level.random.nextInt(9) - 4);
                    Builds.keepFor(level, v, spot, ring, 1200);
                    CALLED.add(v.getUUID());
                    n++;
                }
                p.displayClientMessage(Msg.of(n == 0 ? "Nobody's awake to answer the bell."
                        : "The villagers of " + Msg.g(place) + " are coming to the bell."), true);
            }
            case "request" -> Settlements.buildingScreen(level, bell, p);
            case "hammer" -> {
                if (Roles.can(level, bell, p, Roles.PLANNER) || Roles.can(level, bell, p, Roles.WALLWARDEN)
                        || Roles.can(level, bell, p, Roles.WAYMASTER)) {
                    net.minecraft.world.item.ItemStack s = Works.hammer(level, true);
                    if (!p.getInventory().add(s)) {
                        p.drop(s, false);
                    }
                    Works.say(p, "You have the village's [[Village Hammer]].", ChatFormatting.GOLD);
                }
            }
            default -> {
                if (action.startsWith("notice:drop:")) {
                    PlanNotices.drop(p, action.substring(12));
                    show(level, bell, p, NOTICES);
                    return;
                }
                if (action.equals("threat:log")) {
                    Threats.showLog(p, level, bell);
                    return;
                }
                if (action.equals("threat:targets")) {
                    Targets.open(p, level, bell);
                    return;
                }
                if (action.equals("threat:jail")) {
                    Jails.show(p, level, bell);
                    return;
                }
                if (action.startsWith("bcancel:")) {
                    if (Builds.cancelBuild(level, bell, p, action.substring(8))) {
                        show(level, bell, p, 5);
                    }
                    return;
                }
                if (action.startsWith("aux:")) {
                    int back = Auxiliary.action(level, bell, p, action);
                    if (back >= 0) {
                        show(level, bell, p, back);
                    }
                    return;
                }
                if (action.startsWith("cre:")) {
                    int back = Testing.action(level, bell, p, action);
                    if (back >= 0) {
                        show(level, bell, p, back);
                    }
                    return;
                }
                if (action.startsWith("sign:")) {
                    if (Signs.action(level, bell, p, action)) {
                        show(level, bell, p, action.equals("sign:now") ? SIGNAGE : SIGN_STYLE);
                    }
                    return;
                }
                if (action.startsWith("pal:")) {
                    if (Palisades.action(level, bell, p, action)) {
                        show(level, bell, p, String.valueOf(PAL_HISTORY).equals(text) ? PAL_HISTORY : PALISADES);
                    }
                    return;
                }
                if (action.startsWith("vote:")) {
                    int next = Votes.action(level, bell, p, action);
                    if (next >= 0) {
                        show(level, bell, p, next);
                    }
                    return;
                }
                if (action.startsWith("role:")) {
                    int next = Roles.action(level, bell, p, action);
                    if (next >= 0) {
                        show(level, bell, p, next);
                    }
                    return;
                }
                if (action.startsWith("law:")) {
                    if (Laws.action(level, bell, p, action)) {
                        show(level, bell, p, LAWS);
                    }
                    return;
                }
                if (action.startsWith("tri:")) {
                    if (Tribute.action(level, bell, p, action)) {
                        show(level, bell, p, TRIBUTE);
                    }
                    return;
                }
                if (action.startsWith("watch:")) {
                    if (Watch.action(level, bell, p, action)) {
                        show(level, bell, p, WATCH);
                    }
                    return;
                }
                if (action.startsWith("rec:")) {
                    if (Recruits.action(level, bell, p, action)) {
                        show(level, bell, p, String.valueOf(RECRUIT).equals(text) ? RECRUIT : RECRUITS);
                    }
                    return;
                }
                if (action.startsWith("dec:")) {
                    if (Works.action(level, bell, p, action)) {
                        show(level, bell, p, DECONSTRUCTION);
                    }
                    return;
                }
                if (action.startsWith("path:")) {
                    if (Paths.action(level, bell, p, action)) {
                        show(level, bell, p, PATHWAYS);
                    }
                    return;
                }
                if (action.startsWith("exp:")) {
                    int next = Expeditions.action(level, bell, p, action);
                    if (next == -2) {
                        next = String.valueOf(EXPEDITION).equals(text) ? EXPEDITION
                                : String.valueOf(REALM).equals(text) ? REALM : EXPEDITIONS;
                    }
                    if (next >= 0) {
                        show(level, bell, p, next);
                    }
                    return;
                }
                if (action.equals("store:expeditions")) {
                    Storehouse.open(p, level, Crimes.main(level, bell), Storehouse.EXPEDITIONS, place + ": Expeditions");
                    return;
                }
                if (action.equals("store:armory")) {
                    Storehouse.open(p, level, Crimes.main(level, bell), Storehouse.ARMORY, place + ": Armory");
                    return;
                }
                if (action.equals("store:disposal")) {
                    Storehouse.open(p, level, Crimes.main(level, bell), Storehouse.DISPOSAL, place + ": Disposal");
                    return;
                }
                if (action.equals("store:supplies")) {
                    Storehouse.open(p, level, bell, Storehouse.SUPPLIES, place + ": Supplies");
                    return;
                }
                if (action.startsWith("plan:")) {
                    List<String> info = Builds.planInfo(level, bell, action.substring(5));
                    if (info.size() < 5) {
                        return;
                    }
                    List<Net.Row> rows = List.of(new Net.Row(info.get(2), info.get(3), Builds.planBlocks(level, info.get(4)),
                            "", ""));
                    Net.show(p, new Net.Board("ledger", info.get(0), info.get(1), List.of(new Net.Page("Plan", rows,
                            List.of(), false, Builds.blueprintOf(level, bell, action.substring(5)))), 0, true));
                    return;
                }
                if (action.startsWith("inspect:")) {
                    try {
                        if (level.getEntity(UUID.fromString(action.substring(8))) instanceof Mob m && m.isAlive()) {
                            inspect(level, p, m);
                        }
                    } catch (IllegalArgumentException e) {
                        return;
                    }
                }
                if (action.startsWith("call:")) {
                    UUID id;
                    try {
                        id = UUID.fromString(action.substring(5));
                    } catch (IllegalArgumentException e) {
                        return;
                    }
                    if (level.getEntity(id) instanceof Mob m && m.isAlive()) {
                        if (m instanceof Villager v) {
                            Builds.keepFor(level, v, ring.offset(1, 0, 1), ring, 1200);
                            CALLED.add(v.getUUID());
                        } else {
                            m.getNavigation().moveTo(ring.getX() + 0.5, ring.getY(), ring.getZ() + 1.5, 0.7);
                        }
                        p.displayClientMessage(Msg.of(Msg.g(m.getName().getString()) + " is coming to the bell."), true);
                    }
                }
            }
        }
    }
}
