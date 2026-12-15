package io.github.highverve.villagesrebuilt;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

/** Small per-world state in &lt;world&gt;/villages_rebuilt/state.json. */
final class LifeState {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    static final class Data {
        long nextBirthTime = -1;
        long nextVolunteerTime = -1;
        java.util.Set<String> placedContainers = new java.util.HashSet<>();
        /** House blocks players placed in villages (theirs to take down again). */
        java.util.Set<String> placedBlocks = new java.util.HashSet<>();
        /** Big news (banishments, killings) that other towns have heard about. */
        java.util.List<Rumors.Rumor> rumors = new java.util.ArrayList<>();
        /** Where each player lives (a bed in a house they own), by player UUID. */
        java.util.Map<String, Homes.Home> homes = new java.util.HashMap<>();
        /** Festivals, weddings and funerals, coming up or just held. */
        java.util.List<Events.VEvent> events = new java.util.ArrayList<>();
        /** Per village (bell) and player: fines, banishment, recent violence. */
        java.util.Map<String, Crime> crimes = new java.util.HashMap<>();
        /** Villagers who died, per village, for Remembrance Day. */
        java.util.List<Calendar.Memorial> memorial = new java.util.ArrayList<>();
        /** Each village's elder, by bell. */
        java.util.Map<String, Elder.Rec> elders = new java.util.HashMap<>();
        /** Crops players planted in villages (theirs to harvest). */
        java.util.Set<String> plantedCrops = new java.util.HashSet<>();
        /** Community service in progress, by player UUID. */
        java.util.Map<String, Service.Task> service = new java.util.HashMap<>();
        /** Things villagers lost outside the village. */
        java.util.List<Lost.L> lost = new java.util.ArrayList<>();
        /** Last day each player was in each village (player|village). */
        java.util.Map<String, Long> visits = new java.util.HashMap<>();
        /** Village blocks waiting to be put back. */
        java.util.List<Repairs.Rep> repairs = new java.util.ArrayList<>();
        /** Repair bills, by player|village. */
        java.util.Map<String, Repairs.Bill> bills = new java.util.HashMap<>();
        /** Any block a player placed inside a village's bounds (theirs; never "repaired"). */
        java.util.Set<String> playerPlaced = new java.util.HashSet<>();
        /** New houses, built or going up. */
        java.util.List<Builds.Build> builds = new java.util.ArrayList<>();
        /** Auxiliary structures being built (and a few finished), from players' designs. */
        java.util.List<Builds.Build> auxBuilds = new java.util.ArrayList<>();
        /** Each player's library of auxiliary designs, by UUID. */
        java.util.Map<String, java.util.List<Auxiliary.Design>> designs = new java.util.HashMap<>();
        /** House commissions taken by elders, by player. */
        java.util.Map<String, Builds.Commission> commissions = new java.util.HashMap<>();
        /** Houses players own. */
        java.util.List<Houses.Deed> deeds = new java.util.ArrayList<>();
        /** Since which day each house has stood empty (house key). */
        java.util.Map<String, Long> emptySince = new java.util.HashMap<>();
        /** The once-per-village Standing reward (player|village). */
        java.util.Map<String, Houses.Reward> rewards = new java.util.HashMap<>();
        java.util.List<Settlements.Settlement> settlements = new java.util.ArrayList<>();
        java.util.Map<String, Settlements.Order> charterOrders = new java.util.HashMap<>();
        /** Buildings an Advisor asked a village for, by village (dim|x,y,z of the bell). */
        java.util.Map<String, Builds.Wish> wishes = new java.util.HashMap<>();
        /** Pathways, by village. */
        java.util.Map<String, Paths.Plan> paths = new java.util.HashMap<>();
        /** Storehouse chests (village#kind): each slot's item, "" when empty. */
        java.util.Map<String, java.util.List<String>> stores = new java.util.HashMap<>();
        /** When each disposal chest was last emptied (in threes of midnights). */
        java.util.Map<String, Long> disposalEmptied = new java.util.HashMap<>();
        /** Deaths and monsters noted, by village. */
        java.util.Map<String, Threats.Threat> threats = new java.util.HashMap<>();
        /** Palisade and deconstruction work, by village. */
        java.util.Map<String, Works.Plan> works = new java.util.HashMap<>();
        /** Palisade profiles and marked columns, by village. */
        java.util.Map<String, Palisades.Pal> pals = new java.util.HashMap<>();
        /** The ring palisades of the world's own villages (not founded), by main bell. */
        java.util.Map<String, Settlements.Settlement> walls = new java.util.HashMap<>();
        /** Recruits on the way and the spots they make for, by village. */
        java.util.Map<String, Recruits.Village> recruits = new java.util.HashMap<>();
        /** Players' ranks (Advisor, Elder) by "player|village". */
        java.util.Map<String, Integer> ranks = new java.util.HashMap<>();
        /** Each village's treasury and record. */
        java.util.Map<String, Treasury.Book> treasury = new java.util.HashMap<>();
        /** Each village's laws. */
        java.util.Map<String, Laws.Book> laws = new java.util.HashMap<>();
        /** Each village's titles. */
        java.util.Map<String, Roles.Book> roles = new java.util.HashMap<>();
        /** Each village's next vote and past ones. */
        java.util.Map<String, Votes.Book> votes = new java.util.HashMap<>();
        /** A demoted player can't rise again here until this day ("player|village" -> day). */
        java.util.Map<String, Long> rankHold = new java.util.HashMap<>();
        /** Each village's expedition out, its repeat, and when it last sent one. */
        java.util.Map<String, Expeditions.Book> expeditions = new java.util.HashMap<>();
        java.util.Map<String, Signs.Village> signs = new java.util.HashMap<>();
        /** Each village's seal (its banner), and where it's been hung, by main bell. */
        java.util.Map<String, Seals.Seal> seals = new java.util.HashMap<>();
        /** Watch posts and golem patrol routes, by village. */
        java.util.Map<String, Watch.Book> watch = new java.util.HashMap<>();
        /** The furthest each village has grown: 0 Hamlet, 1 Village, 2 Town (it never goes back). */
        java.util.Map<String, Integer> stages = new java.util.HashMap<>();
        /** Names given to the world's own villages that have no waystone to name them, by main bell. */
        java.util.Map<String, String> villageNames = new java.util.HashMap<>();
        /** Names of the world's villages by their structure's start chunk (dim|x,z), given before anyone visits. */
        java.util.Map<String, String> villagePreNames = new java.util.HashMap<>();
        /** Village starts found to be empty (no bell when someone went there), never offered as neighbours again. */
        java.util.List<String> emptyVillageStarts = new java.util.ArrayList<>();
        /** Village starts checked for a bell (had one, or were given one): never given another. */
        java.util.List<String> belledStarts = new java.util.ArrayList<>();
        /** The trader sets of the last two visits (world-wide), so the next is something else. */
        java.util.List<String> recentTraderSets = new java.util.ArrayList<>();
        /** Villages (vkey) each player (UUID) has opened the Ledger of: their bells no longer call to them. */
        java.util.Map<String, java.util.List<String>> ledgerSeen = new java.util.HashMap<>();
        /** Bells VillageBells put up (village start -> bell), and those it has looked over again since. */
        java.util.Map<String, Long> placedBells = new java.util.HashMap<>();
        java.util.List<String> bellsRechecked = new java.util.ArrayList<>();
        /** World villages whose waystones have been named for where they stand (by main bell). */
        java.util.Set<String> waystonesNamed = new java.util.HashSet<>();
        /** The day each world village's store was last stocked (village#kind). */
        java.util.Map<String, Long> hoard = new java.util.HashMap<>();
        /** The world's four wandering traders, and the names of those who died. */
        java.util.List<Traders.Slot> traders = new java.util.ArrayList<>();
        /** Each village's notices (by village key), and what players owe villages they weren't at. */
        java.util.Map<String, java.util.List<Notices.Notice>> notices = new java.util.HashMap<>();
        java.util.List<Notices.Due> noticeDues = new java.util.ArrayList<>();
        /** Deliveries players finished lately, so the village they were for at home can ask how it went. */
        java.util.List<Notices.Carried> carried = new java.util.ArrayList<>();
        /** Each player's standing in each village (by village key, then player). */
        java.util.Map<String, java.util.Map<String, Standing.St>> standing = new java.util.HashMap<>();
        /** Each village's lights on posts (see Lights). */
        java.util.Map<String, Lights.Book> lights = new java.util.HashMap<>();
        /** Roads surveyed (village key ">" RoadWeaver's x,z of the other end): not posted again. */
        java.util.List<String> surveyed = new java.util.ArrayList<>();
        /** Scaffolding up at buildings going up: build id → dimension|packed position of each piece (see Scaffolds). */
        java.util.Map<String, java.util.List<String>> scaffolds = new java.util.HashMap<>();
        /** Omens: village key -> the day it was first seen (no omens for its first days). */
        java.util.Map<String, Long> omenSeen = new java.util.HashMap<>();
        /** Omens: village key -> the strength of the raid its next omen becomes (a Bad Omen brought in). */
        java.util.Map<String, Integer> omenDark = new java.util.HashMap<>();
        /** Omens: village key -> how many other omens fall there before its next raid. */
        java.util.Map<String, Integer> raidIn = new java.util.HashMap<>();
        /** Raids: village key -> how many it's had (each brings one more wave than the last, up to the difficulty's). */
        java.util.Map<String, Integer> raidsHad = new java.util.HashMap<>();
        /** Palisades broken by raiders: village key -> {day broken, won by a hero (0/1), ring places...}. */
        java.util.Map<String, long[]> breaches = new java.util.HashMap<>();
        /** Omens: village key -> {day, strength, time of day} of the raid due after the omen haze. */
        java.util.Map<String, long[]> raidDue = new java.util.HashMap<>();
        /** Raids seen off: village key -> player -> how many times they were made Hero of the Village there. */
        java.util.Map<String, java.util.Map<String, Integer>> heroes = new java.util.HashMap<>();
        /** Player -> the village key they were last Hero of the Village for. */
        java.util.Map<String, String> heroLast = new java.util.HashMap<>();
        /** The data-file ids of the traders who died. */
        java.util.List<String> formerTraderKeys = new java.util.ArrayList<>();
        java.util.List<String> formerTraders = new java.util.ArrayList<>();
        /** Per player: the traders they'd met who have since died. */
        java.util.Map<String, java.util.List<String>> formerTraderMet = new java.util.HashMap<>();
        /** Stolen goods owed back (village|player#kind@time). */
        java.util.Map<String, Loot> loot = new java.util.HashMap<>();
        /** Each village's jail cells and who's in them (by main bell). */
        java.util.Map<String, Jails.Book> jails = new java.util.HashMap<>();
        /** Villagers who were zombies and were cured (by UUID): what they went through, for the AI. */
        java.util.Map<String, Zombies.Cure> cures = new java.util.HashMap<>();
        /** Perches that keep catching villagers (a stair "chair" under a plank "table", say): "dim|packed pos". */
        java.util.List<String> traps = new java.util.ArrayList<>();
        /** Each village's targets (killed on sight) and the mobs it's seen. */
        java.util.Map<String, Targets.Book> targets = new java.util.HashMap<>();
    }

    /** Goods taken from a store with a key, and caught. */
    static final class Loot {
        String kind = "";
        int x, y, z;
        java.util.Map<String, Integer> items = new java.util.HashMap<>();
    }

    static final class Crime {
        int fine;
        long fineSince = -1;
        long banishedUntil = -1;
        long lastViolence = -1_000_000_000L;
        long lastKill = -1_000_000_000L;
        long lastPush;
        long lastDemand = -1_000_000_000L;
        long lastAdd = -1_000_000_000L;
        long lastHit = -1_000_000_000L;
        int hitStreak;
        /** The record: fines and warnings, until it fades (recordFadeDays without new trouble). */
        int fines, warnings;
        /** Times they've broken out of jail (on the record until it fades). */
        int breakouts;
        long lastOffense = -1_000_000_000L;
        String lastReason = "";
        java.util.List<String> reasons = new java.util.ArrayList<>();
    }

    static Data data = new Data();
    private static Path file;

    private LifeState() {
    }

    static void onServerStarted(ServerStartedEvent e) {
        file = e.getServer().getWorldPath(LevelResource.ROOT).normalize().resolve(VillagesRebuilt.MODID);
        file = Migrate.folder(file).resolve("state.json");
        dirty = false;
        data = new Data();
        try {
            if (Files.exists(file)) {
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    Data d = GSON.fromJson(r, Data.class);
                    if (d != null) {
                        data = d;
                    }
                    if (data.placedContainers == null) {
                        data.placedContainers = new java.util.HashSet<>();
                    }
                    if (data.placedBlocks == null) {
                        data.placedBlocks = new java.util.HashSet<>();
                    }
                    if (data.homes == null) {
                        data.homes = new java.util.HashMap<>();
                    }
                    if (data.events == null) {
                        data.events = new java.util.ArrayList<>();
                    }
                    for (Events.VEvent ev : data.events) {
                        if (ev.attended == null) {
                            ev.attended = new java.util.ArrayList<>();
                        }
                        if (ev.presence == null) {
                            ev.presence = new java.util.HashMap<>();
                        }
                    }
                    if (data.rumors == null) {
                        data.rumors = new java.util.ArrayList<>();
                    }
                    if (data.memorial == null) {
                        data.memorial = new java.util.ArrayList<>();
                    }
                    if (data.plantedCrops == null) {
                        data.plantedCrops = new java.util.HashSet<>();
                    }
                    if (data.lost == null) {
                        data.lost = new java.util.ArrayList<>();
                    }
                    for (Lost.L l : data.lost) {
                        if (l.told == null) {
                            l.told = new java.util.ArrayList<>();
                        }
                    }
                    if (data.repairs == null) {
                        data.repairs = new java.util.ArrayList<>();
                    }
                    for (Repairs.Rep rep : data.repairs) {
                        if (rep.culprit == null) {
                            rep.culprit = "";
                        }
                    }
                    if (data.bills == null) {
                        data.bills = new java.util.HashMap<>();
                    }
                    if (data.playerPlaced == null) {
                        data.playerPlaced = new java.util.HashSet<>();
                    }
                    if (data.builds == null) {
                        data.builds = new java.util.ArrayList<>();
                    }
                    if (data.auxBuilds == null) {
                        data.auxBuilds = new java.util.ArrayList<>();
                    }
                    if (data.designs == null) {
                        data.designs = new java.util.HashMap<>();
                    }
                    if (data.cures == null) {
                        data.cures = new java.util.HashMap<>();
                    }
                    if (data.traps == null) {
                        data.traps = new java.util.ArrayList<>();
                    }
                    for (Builds.Build b : data.auxBuilds) {
                        if (b.fill == null) {
                            b.fill = new java.util.ArrayList<>();
                        }
                        if (b.need == null) {
                            b.need = "";
                        }
                    }
                    for (Builds.Build b : data.builds) {
                        if (b.fill == null) {
                            b.fill = new java.util.ArrayList<>();
                        }
                        if (b.owner == null) {
                            b.owner = "";
                        }
                        if (b.size == null) {
                            b.size = "";
                        }
                    }
                    if (data.commissions == null) {
                        data.commissions = new java.util.HashMap<>();
                    }
                    if (data.deeds == null) {
                        data.deeds = new java.util.ArrayList<>();
                    }
                    for (Houses.Deed deed : data.deeds) {
                        if (deed.beds == null) {
                            deed.beds = new java.util.ArrayList<>();
                        }
                        if (deed.build == null) {
                            deed.build = "";
                        }
                    }
                    if (data.emptySince == null) {
                        data.emptySince = new java.util.HashMap<>();
                    }
                    if (data.rewards == null) {
                        data.rewards = new java.util.HashMap<>();
                    }
                    if (data.settlements == null) {
                        data.settlements = new java.util.ArrayList<>();
                    }
                    if (data.wishes == null) {
                        data.wishes = new java.util.HashMap<>();
                    }
                    if (data.paths == null) {
                        data.paths = new java.util.HashMap<>();
                    }
                    if (data.disposalEmptied == null) {
                        data.disposalEmptied = new java.util.HashMap<>();
                    }
                    if (data.stores == null) {
                        data.stores = new java.util.HashMap<>();
                    }
                    if (data.works == null) {
                        data.works = new java.util.HashMap<>();
                    }
                    if (data.pals == null) {
                        data.pals = new java.util.HashMap<>();
                    }
                    if (data.walls == null) {
                        data.walls = new java.util.HashMap<>();
                    }
                    if (data.recruits == null) {
                        data.recruits = new java.util.HashMap<>();
                    }
                    if (data.hoard == null) {
                        data.hoard = new java.util.HashMap<>();
                    }
                    if (data.loot == null) {
                        data.loot = new java.util.HashMap<>();
                    }
                    if (data.ranks == null) {
                        data.ranks = new java.util.HashMap<>();
                    }
                    if (data.treasury == null) {
                        data.treasury = new java.util.HashMap<>();
                    }
                    if (data.laws == null) {
                        data.laws = new java.util.HashMap<>();
                    }
                    if (data.roles == null) {
                        data.roles = new java.util.HashMap<>();
                    }
                    if (data.votes == null) {
                        data.votes = new java.util.HashMap<>();
                    }
                    if (data.rankHold == null) {
                        data.rankHold = new java.util.HashMap<>();
                    }
                    if (data.expeditions == null) {
                        data.expeditions = new java.util.HashMap<>();
                    }
                    for (Expeditions.Book eb : data.expeditions.values()) {
                        if (eb.trip != null && (eb.trip.party == null || eb.trip.plan == null)) {
                            eb.trip = null;
                        }
                    }
                    if (data.threats == null) {
                        data.threats = new java.util.HashMap<>();
                    }
                    if (data.charterOrders == null) {
                        data.charterOrders = new java.util.HashMap<>();
                    }
                    if (data.visits == null) {
                        data.visits = new java.util.HashMap<>();
                    }
                    if (data.service == null) {
                        data.service = new java.util.HashMap<>();
                    }
                    if (data.elders == null) {
                        data.elders = new java.util.HashMap<>();
                    }
                    if (data.crimes == null) {
                        data.crimes = new java.util.HashMap<>();
                    }
                    for (Crime c : data.crimes.values()) {
                        if (c.reasons == null) {
                            c.reasons = new java.util.ArrayList<>();
                        }
                        if (c.lastReason == null) {
                            c.lastReason = "";
                        }
                    }
                }
            }
        } catch (Exception ex) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Could not read state.json: {}", ex.toString());
        }
    }

    static void onServerStopped(ServerStoppedEvent e) {
        dirty = true;
        flush(true);
        file = null;
    }

    /** Something changed: state.json is written within five seconds (not now: it's big, and things change often). */
    private static volatile boolean dirty;
    private static final java.util.concurrent.ExecutorService WRITER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "villages_rebuilt-save");
        t.setDaemon(true);
        return t;
    });
    private static java.util.concurrent.Future<?> pending;

    static void save() {
        if (file != null) {
            dirty = true;
        }
    }

    /** Every five seconds, if anything changed: the JSON is made here (on the server thread), written on another. */
    static void flushTick(MinecraftServer srv) {
        if (dirty && srv.getTickCount() % 100 == 37) {
            flush(false);
        }
    }

    private static void flush(boolean wait) {
        if (file == null || !dirty) {
            return;
        }
        dirty = false;
        String json;
        try {
            json = GSON.toJson(data);
        } catch (Exception ex) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Could not save state.json: {}", ex.toString());
            return;
        }
        Path to = file;
        if (wait) {
            try {
                if (pending != null) {
                    pending.get();
                }
            } catch (Exception ignored) {
            }
            write(to, json);
        } else {
            pending = WRITER.submit(() -> write(to, json));
        }
    }

    /** Written to a spare file first, then swapped in: never left half-written. */
    private static void write(Path to, String json) {
        try {
            Files.createDirectories(to.getParent());
            Path tmp = to.resolveSibling("state.json.tmp");
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception ex) {
                Files.move(tmp, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception ex) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Could not save state.json: {}", ex.toString());
        }
    }

    static Entity find(MinecraftServer srv, UUID id) {
        for (ServerLevel l : srv.getAllLevels()) {
            Entity e = l.getEntity(id);
            if (e != null) {
                return e;
            }
        }
        return null;
    }

    /** Night as villagers see it (they want to be home and in bed). */
    static boolean night(ServerLevel level) {
        long t = level.getDayTime() % 24000L;
        return t >= 13000 && t < 23000;
    }
}
