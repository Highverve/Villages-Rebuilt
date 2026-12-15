package io.github.highverve.villagesrebuilt;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.neoforged.fml.loading.FMLPaths;

/** config/villages_rebuilt/settings.json */
public final class LifeSettings {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static LifeSettings instance = new LifeSettings();

    // ---- Forgiving villagers, guards and golems
    /** Hits on friendly mobs that land while you're fighting monsters (cleaving swings) do no harm and anger no one. */
    public boolean forgiveAccidentalHits = true;
    public List<String> friendlyMobs = new ArrayList<>(List.of("minecraft:villager", "minecraft:iron_golem",
            "guardvillagers:guard", "minecraft:wandering_trader"));
    /** How many accidents one mob forgives within forgiveWindowSeconds before it starts counting hits as real. */
    public int forgivePerMob = 3;
    public int forgiveWindowSeconds = 120;
    /** Blocks around you (and around the mob hit) checked for monsters when deciding a hit was an accident. */
    public double combatRadius = 7.0;
    /** Green sparkles when a mob comes to like you more, angry clouds when it likes you less. */
    public boolean regardParticles = true;
    /** Villagers heal: fully overnight in bed, by eating what they carry when badly hurt, and slowly otherwise. */
    public boolean villagersHeal = true;
    /** Villagers may call the guards on you; a guard hears them out and then has a word with you. */
    public boolean callGuards = true;
    /** Chance a called guard fines you (1-2 emeralds) instead of just warning you. */
    public double callGuardsFineChance = 0.2;
    /** Clerics hear confessions: once a day, the cleric who hears it likes you this much more. */
    public boolean confessions = true;
    public int confessionRegard = 1;
    /** Most regard a pleasant conversation can earn per villager per day (+1 per pleasant message). */
    public int talkRegardPerDay = 3;
    /** Villagers at work won't go off guiding/following unless they like you at least this much. */
    public int workRegard = 40;
    /** Banishments and killings become rumors other towns have heard, for this many days. */
    public boolean rumors = true;
    public int rumorDays = 10;
    /** Breaking house blocks (not your own) in front of villagers: -1 regard per witness, at most this much a day each. */
    public boolean vandalism = true;
    public int vandalismDailyLoss = 6;
    /** Threatening a villager or guard with a sword in hand (where the law forbids threats); just words are a warning. */
    public int threatFine = 3;
    /** Animal Abuse law: striking one of the village's own animals (after the warning, where the law gives one). */
    public int animalAbuseFine = 3;
    /** Animal Abuse law: killing one of the village's own animals. */
    public int animalKillFine = 8;
    /** Jails: villages put up cells; a guard or golem blow that would nearly kill a player jails them instead. */
    public boolean jails = true;
    /** Breaking out of jail (or someone else out). */
    public int jailBreakFine = 10;
    /**
     * Jails: the chance (percent) a beaten monster (a tenth of its health left) is taken prisoner, by the rank of who
     * beat it: a stranger, a resident (and a guard or golem with no title), a Marshal or Wallwarden, an Advisor or Elder.
     */
    public int strangerCaptureChance = 0;
    public int captureChance = 10;
    public int titleCaptureChance = 30;
    public int advisorCaptureChance = 30;
    /** Jails: the same for a beaten zombie villager (who can then be cured by the village's cleric). */
    public int strangerZombieCaptureChance = 20;
    public int zombieCaptureChance = 50;
    public int titleZombieCaptureChance = 75;
    public int advisorZombieCaptureChance = 100;
    /** Targets: the chance (percent) one of the world's own villages counts its commonest animal a pest. */
    public int pestChance = 20;
    /** Writing on (or wiping) a sign in a village, outside your own house; and one of the village's own signs. */
    public int signVandalFine = 1;
    public int signageVandalFine = 4;
    /** Children who like you (at least kidsFollowRegard) sometimes tag along until a parent calls them home. */
    public boolean kidsFollow = true;
    public int kidsFollowRegard = 30;
    /** Children play hide and seek; finding them earns this much regard. */
    public boolean hideAndSeek = true;
    public int hideAndSeekRegard = 3;
    /** A house you own in a village is your home: you're a resident there, and neighbors notice when you've been away. */
    public boolean homes = true;
    /** At night guards may ask for help; killing at least nightWatchKills monsters near the village earns its thanks. */
    public boolean nightWatch = true;
    /**
     * Golems in a village with no patrol routes marked walk a loop of four points around the bell at night (picked
     * anew each evening), instead of standing wherever they were. Marked routes always come first.
     */
    public boolean golemDefaultPatrol = true;
    /** Dropping items in a village in front of a guard (and leaving them): a warning, then 1-emerald fines. */
    public boolean littering = true;
    /** Villagers pick up what's left lying about the village and put it in the storehouse's Disposal chest. */
    public boolean disposal = true;
    /** Villagers work their trade once a day with what the village has (see Workshops). */
    public boolean workshops = true;
    /** How many of the nearest villages a village knows by name (its neighbours, for deliveries). */
    public int neighbourVillages = 3;
    public int nightWatchKills = 3;
    /** Your standing in a village as a title (shown on the village bell in Jade, and known to villagers). */
    public boolean titles = true;
    /** Villagers sometimes fall ill (chance per villager per minute near you); a cure earns cureRegard. */
    public boolean illness = true;
    public double illnessChance = 0.0008;
    public int cureRegard = 8;
    /** Villagers have friends, rivals and partners of their own. */
    public boolean bonds = true;
    /** Gatherings, weddings and funerals at the bell. */
    public boolean events = true;
    /** The moon calendar (Market, Harvest, Remembrance, Sowing and Founders' Day) and village elders. */
    public boolean calendar = true;
    /** How far a village's bell is heard calling to a player who hasn't opened its Ledger (on the hour, 8am-6pm; 0: never). */
    public int bellCallRange = 96;
    /** A wandering trader visits each village on Market Day. */
    public boolean marketTrader = true;
    /**
     * Omens: between raids on a village, at least this many other omens fall, and at most omenRaidMaxGap; then comes
     * the purple haze, and raiders as it fades. omenRaidMaxGap 0: no raids from omens. A Bad Omen brought into a
     * village makes its next omen one, whatever these are.
     */
    public int omenRaidMinGap = 6;
    public int omenRaidMaxGap = 12;
    /** The same for villages closed to outsiders (raided more often: their wall is broken through). */
    public int closedRaidMinGap = 2;
    public int closedRaidMaxGap = 4;
    /** Fireworks over the bell at sunset on Founders' Day. */
    public boolean fireworks = true;
    /** The crowd at the bell: watching the Founders' Day fireworks, and short scripted chatter when folk gather. */
    public boolean crowd = true;
    /** Seconds between crowd lines (the actual wait is this to twice this). */
    public int crowdSeconds = 10;
    /** Your area damage (relics, spells, explosions...) never hurts friendly mobs; only melee and projectiles count. */
    public boolean ignoreAreaDamage = true;

    // ---- Gifts (sneak + right-click a villager with an item)
    public boolean gifts = true;
    /** Most items (besides food and potions, which are used up) a villager keeps for you. */
    public int maxKeptGifts = 9;
    /** Villagers may pay emeralds for things players give them (within what it's worth, their purse, and a daily cap). */
    public boolean buyFromPlayers = true;
    public int maxPayPerItem = 8;
    public int playerSalesPerDay = 16;
    /** Villagers shut in or threatened with a weapon may hand over emeralds, at a heavy cost in regard. */
    public boolean extortion = true;
    /** Extortion also spreads strong bad gossip (repeat offenders end up with guards and golems against them). */
    public boolean extortionAngersGolems = true;

    /** Taking things from chests in a village while villagers watch costs regard (your own placed chests never count). */
    public boolean theft = true;
    public int theftOwnPenalty = 15;
    public int theftSeenPenalty = 8;
    /** Villagers now and then need something and pay a little for it. */
    public boolean requests = true;
    /** Villagers who like you lend emeralds (paid back with a quarter on top within two days). */
    public boolean loans = true;
    public int loanRegard = 30;

    // ---- Crime and punishment (per village)
    /** Guards and golems only attack on sight when you're an active threat (recent violence, or a recent killing
     *  while the village still hates you); otherwise low reputation means fines and banishment, not attacks. */
    public boolean forgivingGuards = true;
    /** Crimes add to a fine the guards collect (sneak + right-click a guard with emeralds). */
    public boolean fines = true;
    public int fineDueDays = 2;
    /** Walking into villagers' homes uninvited (at night, or lingering by day with the doors shut). */
    public boolean trespassing = true;
    /** Harvesting or trampling the village's fields in front of villagers. */
    public boolean cropTheft = true;
    /** Starting fires or pouring lava in a village (campfires, candles, netherrack are fine). */
    public boolean arson = true;
    /** Guards let you work off a fine with a task; each finished task takes serviceValue emeralds off. */
    public boolean communityService = true;
    public int serviceValue = 4;
    /** Warnings and settled fines drop off your record after this many days without new trouble. */
    public int recordFadeDays = 10;
    /** A record means higher prices (10% per fine, up to 30%) until it fades. */
    public boolean recordSurcharge = true;
    /** Villagers notice how you look (on fire, badly hurt, fine armor) and dislike a weapon drawn while talking. */
    public boolean appearance = true;
    /** Welcome backs, sheltering from rain, the midday meal, villagers trading, friends visiting your home. */
    public boolean socialLife = true;
    /** Villagers now and then lose something outside the village, for you to find and bring back. */
    public boolean lostItems = true;
    /** Villagers put back village blocks destroyed by explosions, endermen, fire or players (one per repairInterval ticks). */
    public boolean repairs = true;
    /** The talk box sits to the right of the villager (left when off); it moves over when there's no room. */
    public boolean dialogueRight = false;
    /** When the talk box opens by itself (a vote read out at the bell), the view turns to whoever is speaking. */
    public boolean talkTurnCamera = true;
    /** How fast an answer types out in the talk box, in letters a second. */
    public int dialogueTypeSpeed = 90;
    /** Signs at the village's doors saying who lives and works there (see the Ledger's Signage page). */
    public boolean signage = true;
    /** Each village's seal (a banner of its own) flown by its doors and gateways, and sold by its elder. */
    public boolean sealBanners = true;
    /** Emeralds the elder asks for a copy of the village's seal. */
    public int sealPrice = 4;
    public int repairInterval = 60;
    /** Players are billed for damage they caused: 1 emerald + 1 per 8 blocks; unpaid after fineDueDays it's a fine. */
    public boolean repairBills = true;
    /** Villages with more villagers than beds build a new house (in their own style), up to maxNewHouses each. */
    public boolean houses = true;
    public int maxNewHouses = 7;
    /** Ticks between building steps (each step places a block or two). */
    public int buildInterval = 30;
    /** The elder takes commissions: the village builds you a house, for emeralds up front. */
    public boolean commissions = true;
    public int priceSmall = 24;
    public int priceMedium = 40;
    public int priceLarge = 64;
    /** The elder sells empty houses (empty at least emptyDays) and buys yours back. */
    public boolean houseMarket = true;
    public int emptyDays = 1;
    /** A spare bed for the night from the Elder (not for residents): its price in emeralds. */
    public int bedRentPrice = 2;
    /** Villages put up lights on posts in their dark corners (see Lights). */
    public boolean villageLights = true;
    /** Selling back: sellMinPercent of the price at 0 Standing or below, up to sellMaxPercent at sellFullStanding. */
    public int sellMinPercent = 60;
    public int sellMaxPercent = 90;
    public int sellFullStanding = 50;
    /** Once per village: a builder's stake for a house (random size) on reaching rewardStanding. */
    public boolean houseReward = true;
    public int rewardStanding = 70;

    /**
     * The standing (average regard) a village wants before the elder sells you a house or takes your order for one.
     * Owning a house there is what makes you a resident.
     */
    public int houseStanding = 20;
    /** Standing a village wants before you take on its notices: restock and mail, then carrying to other villages. */
    public int noticeStanding = 20, noticeTravelStanding = 30;
    /** Gifts a day, per villager, that win regard: +1 each. */
    public int giftRegardPerDay = 3;

    /** Village Charters: found a village of your own. Elders sell one at charterStanding, for charterPrice. */
    public boolean charters = true;
    public int charterStanding = 50;
    public int charterPrice = 48;
    /** How many buildings a founded village's planner puts up by itself (homes, farms, workshops). */
    public int foundedMaxBuildings = 30;
    /** Minutes between a founded village's planning rounds (1 = start a new project as soon as one is done). */
    public int foundedPlanMinutes = 1;
    /** Founded villages don't start building in the rain. */
    public boolean foundedRestInRain = true;
    /** Average in-game days between newcomers to a founded village (only when there's a spare bed). 0 = none. */
    public int foundedArrivalDays = 2;
    /** Newcomers stop coming once a founded village has this many villagers. */
    public int foundedMaxVillagers = 30;
    /** Founded villages raise a wooden palisade (open gateways where the streets go out) once this big. */
    public boolean palisades = true;
    /** On nights with monsters in a village, villagers take up swords beside the guards, back to normal at dawn. */
    public boolean nightLevy = true;
    /** The most of a village (villagers and guards together, in percent) under arms on such a night. */
    public int levyMaxShare = 50;
    public int palisadeVillagers = 5;
    /**
     * Common decor blocks are free for palisades too, besides palisadeBlocks: anything that isn't an ore, very hard
     * to get, mined or crafted back into gems, metal or dust, or crafted from metal, diamonds or emeralds.
     */
    public boolean palisadeFreeDecor = true;
    /** Unpaid fines, or a village that dislikes you this much on average, get you banished for a while. */
    public boolean banishment = true;
    public int banishRegard = -70;
    /** How far from the village bell guards push a banished player (no damage), or past its palisade if that's farther. */
    public int banishRadius = 64;
    public int violenceMemoryMinutes = 5;
    public int killMemoryDays = 3;

    // ---- Village keys and burglary
    /** Chance an evoker drops a village key; other raiders (and witches in a raid), plus 1% per Looting level. */
    public double keyDropEvoker = 0.30;
    public double keyDropRaider = 0.025;
    /** What a village's Elder pays for a key (from its treasury). */
    public int keyPrice = 10;
    /** Regard from the Elder, and from everyone else, for a key sold (once a day per village). */
    public int keySaleRegard = 3;
    public int keySaleStanding = 1;
    /** The Burglary fine, and the regard lost with every villager when caught. */
    public int burglaryFine = 30;
    public int burglaryRegard = 40;

    // ---- Orders
    /** Regard needed for a villager to keep following or staying out after dark. */
    public int nightRegard = 50;
    /** A villager who follows you this far from where they started gets nervous and heads home (regard under 30). */
    public int followMaxBlocksFromHome = 160;
    /** Longest trip a villager will guide you on. */
    public int guideMaxBlocks = 700;

    // ---- Guards
    /** Jobless villagers pick up weapons lying around the village (dropped by fallen guards) and become guards. */
    public boolean guardRecruitment = true;
    /** Wanted guards: one per this many villagers (at least minGuards). */
    public int villagersPerGuard = 3;
    public int minGuards = 2;
    /** With no guards left at all, a jobless villager sometimes volunteers on their own (about every other day). */
    public boolean volunteerWhenNoGuards = true;
    public String volunteerWeapon = "minecraft:iron_sword";
    /** Every guard carries a crossbow, drawing their melee weapon only for close targets on the ground. */
    public boolean guardCrossbows = true;

    // ---- Births
    public boolean births = true;
    public double birthMinDays = 1.0;
    public double birthMaxDays = 2.0;
    /** No births when this many villagers (babies included) already live around you. */
    public int maxVillagers = 20;
    /** Blocks around you counted as "the village" for births and guards. */
    public int villageRadius = 64;

    // ---- Threats
    /** Track deaths and monsters near villages: deaths slow work and newcomers; the elder may ask you to clear a threat. */
    public boolean threats = true;
    /** Horde nights: enough monsters inside the walls at night and the bell sounds, everyone goes in, doors barricaded till dawn. */
    public boolean hordeAlarm = true;
    /** Monsters inside the walls (or the village, with no palisade) that make a horde. */
    public int hordeSize = 12;

    // ---- Pathways
    /** Paths marked with the Pathway Spade, laid by the repair crews when there's nothing to mend. */
    public boolean pathways = true;
    /** Path blocks a village makes itself (free). Any other plain block can be supplied by players. Unknown ids are skipped. */
    public List<String> pathBlocks = new ArrayList<>(List.of(
            "minecraft:dirt_path", "minecraft:gravel", "minecraft:coarse_dirt",
            "minecraft:rooted_dirt", "minecraft:podzol", "minecraft:mycelium",
            "minecraft:moss_block", "minecraft:mud", "minecraft:packed_mud",
            "minecraft:mud_bricks", "minecraft:cobblestone", "minecraft:mossy_cobblestone",
            "minecraft:stone_bricks", "minecraft:mossy_stone_bricks", "minecraft:cobbled_deepslate",
            "minecraft:polished_andesite", "minecraft:polished_granite", "minecraft:polished_diorite",
            "minecraft:tuff_bricks", "minecraft:bricks", "minecraft:sandstone",
            "minecraft:smooth_sandstone", "minecraft:cut_sandstone", "minecraft:red_sandstone",
            "minecraft:smooth_red_sandstone", "minecraft:oak_planks", "minecraft:spruce_planks",
            "minecraft:birch_planks", "minecraft:jungle_planks", "minecraft:acacia_planks",
            "minecraft:dark_oak_planks", "minecraft:mangrove_planks", "minecraft:cherry_planks",
            "minecraft:bamboo_planks", "biomeswevegone:lush_dirt_path", "biomeswevegone:sandy_dirt_path",
            "biomeswevegone:peat", "biomeswevegone:packed_pale_mud", "biomeswevegone:pale_mud_bricks",
            "biomeswevegone:dacite_cobblestone", "biomeswevegone:white_dacite_cobblestone", "biomeswevegone:dacite_bricks",
            "biomeswevegone:white_dacite_bricks", "biomeswevegone:dacite_tiles", "biomeswevegone:white_dacite_tiles",
            "biomeswevegone:red_rock_bricks", "biomeswevegone:red_rock_tiles", "biomeswevegone:white_sandstone",
            "biomeswevegone:smooth_white_sandstone", "biomeswevegone:windswept_sandstone", "biomeswevegone:smooth_windswept_sandstone",
            "biomeswevegone:pink_sandstone", "biomeswevegone:smooth_pink_sandstone", "biomesoplenty:white_sandstone",
            "biomesoplenty:smooth_white_sandstone", "biomesoplenty:orange_sandstone", "biomesoplenty:smooth_orange_sandstone",
            "biomesoplenty:black_sandstone", "biomesoplenty:smooth_black_sandstone"));
    /** Stairs and slabs for where paths climb a block (free). Others can be supplied. */
    public List<String> pathSlopeBlocks = new ArrayList<>(List.of(
            "minecraft:cobblestone_stairs", "minecraft:cobblestone_slab", "minecraft:mossy_cobblestone_stairs",
            "minecraft:mossy_cobblestone_slab", "minecraft:stone_brick_stairs", "minecraft:stone_brick_slab",
            "minecraft:mossy_stone_brick_stairs", "minecraft:mossy_stone_brick_slab", "minecraft:cobbled_deepslate_stairs",
            "minecraft:cobbled_deepslate_slab", "minecraft:polished_andesite_stairs", "minecraft:polished_andesite_slab",
            "minecraft:brick_stairs", "minecraft:brick_slab", "minecraft:mud_brick_stairs",
            "minecraft:mud_brick_slab", "minecraft:sandstone_stairs", "minecraft:sandstone_slab",
            "minecraft:smooth_sandstone_stairs", "minecraft:smooth_sandstone_slab", "minecraft:red_sandstone_stairs",
            "minecraft:red_sandstone_slab", "minecraft:oak_stairs", "minecraft:oak_slab",
            "minecraft:spruce_stairs", "minecraft:spruce_slab", "minecraft:birch_stairs",
            "minecraft:birch_slab", "minecraft:jungle_stairs", "minecraft:jungle_slab",
            "minecraft:acacia_stairs", "minecraft:acacia_slab", "minecraft:dark_oak_stairs",
            "minecraft:dark_oak_slab", "minecraft:mangrove_stairs", "minecraft:mangrove_slab",
            "minecraft:cherry_stairs", "minecraft:cherry_slab", "minecraft:bamboo_stairs",
            "minecraft:bamboo_slab", "biomeswevegone:dacite_cobblestone_stairs", "biomeswevegone:dacite_cobblestone_slab",
            "biomeswevegone:white_dacite_cobblestone_stairs", "biomeswevegone:white_dacite_cobblestone_slab", "biomeswevegone:dacite_brick_stairs",
            "biomeswevegone:dacite_brick_slab", "biomeswevegone:white_dacite_brick_stairs", "biomeswevegone:white_dacite_brick_slab",
            "biomeswevegone:red_rock_brick_stairs", "biomeswevegone:red_rock_brick_slab", "biomeswevegone:pale_mud_bricks_stairs",
            "biomeswevegone:pale_mud_bricks_slab", "biomeswevegone:white_sandstone_stairs", "biomeswevegone:white_sandstone_slab",
            "biomeswevegone:smooth_white_sandstone_stairs", "biomeswevegone:smooth_white_sandstone_slab", "biomeswevegone:windswept_sandstone_stairs",
            "biomeswevegone:windswept_sandstone_slab", "biomesoplenty:white_sandstone_stairs", "biomesoplenty:white_sandstone_slab",
            "biomesoplenty:smooth_white_sandstone_stairs", "biomesoplenty:smooth_white_sandstone_slab", "biomesoplenty:orange_sandstone_stairs",
            "biomesoplenty:orange_sandstone_slab", "biomesoplenty:smooth_orange_sandstone_stairs", "biomesoplenty:smooth_orange_sandstone_slab"));
    /** Blocks a bought Pathway Spade can mark before it wears out (the Advisor's never does). */
    public int pathToolUses = 64;
    /** Emeralds the elder or a mason asks for a Pathway Spade. */
    public int pathToolPrice = 6;
    /** Longest stretch between two clicks. */
    public int pathMaxLength = 64;
    /** Ticks between blocks for each crew laying paths. */
    public int pathInterval = 20;
    /**
     * Blocks palisades are built of for free (the village cuts and quarries its own). Any other must be given, through
     * the Supplies chest (and what's given comes back when it's taken down).
     */
    public List<String> palisadeBlocks = new ArrayList<>(List.of(
            "minecraft:oak_log", "minecraft:stripped_oak_log", "minecraft:oak_planks", "minecraft:oak_fence",
            "minecraft:spruce_log", "minecraft:stripped_spruce_log", "minecraft:spruce_planks", "minecraft:spruce_fence",
            "minecraft:birch_log", "minecraft:stripped_birch_log", "minecraft:birch_planks", "minecraft:birch_fence",
            "minecraft:jungle_log", "minecraft:stripped_jungle_log", "minecraft:jungle_planks", "minecraft:jungle_fence",
            "minecraft:acacia_log", "minecraft:stripped_acacia_log", "minecraft:acacia_planks", "minecraft:acacia_fence",
            "minecraft:dark_oak_log", "minecraft:stripped_dark_oak_log", "minecraft:dark_oak_planks", "minecraft:dark_oak_fence",
            "minecraft:mangrove_log", "minecraft:stripped_mangrove_log", "minecraft:mangrove_planks", "minecraft:mangrove_fence",
            "minecraft:cherry_log", "minecraft:stripped_cherry_log", "minecraft:cherry_planks", "minecraft:cherry_fence",
            "minecraft:bamboo_block", "minecraft:stripped_bamboo_block", "minecraft:bamboo_planks", "minecraft:bamboo_fence",
            "minecraft:crimson_stem", "minecraft:crimson_planks", "minecraft:crimson_fence", "minecraft:warped_stem",
            "minecraft:warped_planks", "minecraft:warped_fence", "minecraft:cobblestone", "minecraft:mossy_cobblestone",
            "minecraft:cobblestone_wall", "minecraft:mossy_cobblestone_wall", "minecraft:stone", "minecraft:stone_bricks",
            "minecraft:mossy_stone_bricks", "minecraft:stone_brick_wall", "minecraft:mossy_stone_brick_wall", "minecraft:andesite",
            "minecraft:andesite_wall", "minecraft:diorite", "minecraft:diorite_wall", "minecraft:granite",
            "minecraft:granite_wall", "minecraft:cobbled_deepslate", "minecraft:cobbled_deepslate_wall", "minecraft:sandstone",
            "minecraft:cut_sandstone", "minecraft:sandstone_wall", "minecraft:red_sandstone", "minecraft:cut_red_sandstone",
            "minecraft:red_sandstone_wall", "minecraft:bricks", "minecraft:brick_wall", "minecraft:mud_bricks",
            "minecraft:mud_brick_wall", "minecraft:glass", "minecraft:glass_pane"));
    /** The Village Hammer on a building site: how often a block sparkles (ticks), and what a hit builds and costs. */
    public int hammerSparkTicks = 60;
    public int hammerBuildBlocks = 10;
    public int hammerBuildWear = 3;
    /** The Village Hammer on a block marked to take down: how many come down around it, and what that costs. */
    public int hammerDeconBlocks = 10;
    public int hammerDeconWear = 3;
    /** Helping put a building up with the hammer, all of it: regard from its builders, standing with everyone else. */
    /** Palisade columns, and path blocks, one swing of the Village Hammer does (the clicked one and the nearest). */
    public int hammerPalisadeColumns = 4, hammerPathBlocks = 10;
    /** Regard a title given (or taken) is worth with its holder, and with their family and friends. */
    public int titleRegard = 8, titleRegardKin = 2;
    public int hammerHelpRegard = 8;
    /** The most standing helping with the hammer earns: a whole building (by its size), or palisade and paths in a day. */
    public int hammerHelpStanding = 3;
    /** A walled village outgrowing its palisade walls in more land: lobes this big, at most this many. */
    public int palisadeLobeRadius = 24;
    public int palisadeLobes = 8;
    /** The Allies page: prices in emeralds (before standing discounts). */
    public int recruitVillager = 20;
    public int recruitProfession = 10;
    public int recruitGuard = 24;
    public int recruitSnowGolem = 6;
    public int recruitIronGolem = 40;
    public int recruitModGolem = 16;
    public java.util.Map<String, Integer> recruitGolemPrices = new java.util.HashMap<>(java.util.Map.of(
            "golemoverhaul:netherite_golem", 64, "friendsandfoes:copper_golem", 12, "friendsandfoes:tuff_golem", 12));
    public int recruitCat = 4;
    public int recruitBees = 12;
    public int recruitTrader = 10;
    public int recruitWolf = 8;
    /** Ranks: Advisor gained over / lost under; Elder gained over / lost under (Standing). */
    public int advisorGain = 50, advisorLose = 25, elderGain = 90, elderLose = 60;
    /** The treasury, and what fills it: a share of the emeralds in player trades, per villager-to-villager trade, per
     *  villager when the Market Day trader comes, and from each newcomer who settles. Buying a house back draws on it. */
    public boolean treasury = true;
    public double treasuryTradeTax = 0.1;
    public double treasuryVillagerTrade = 0.25;
    public int treasuryMarketPerVillager = 1;
    /** And this much on top, whatever the village's size. */
    public int treasuryMarketBase = 5;
    /** On Market Day the village buys from the trader's stall with up to this share of its Treasury (0: it doesn't buy). */
    public double marketBuyShare = 0.25;
    public int treasuryMigrationFee = 5;
    /**
     * Donations a day that win regard: each is +1 with the Elder, the Advisor and villagers holding a title (the ones
     * who answer for the treasury). Ordinary villagers don't notice. More donations are still welcome.
     */
    public int donationRegardTimes = 3;
    /** Expeditions: open at this many villagers; the village sends its own every this many days. */
    public boolean expeditions = true;
    public int expeditionVillagers = 7, expeditionAutoDays = 2;
    /** Emerald Mines: emeralds each villager brings back (one who comes back hurt: 1 to one less than the low end). */
    public int minesEmeraldsMin = 4, minesEmeraldsMax = 7;
    /** Golems with this much health or more are guardians (one per ten villagers, like iron golems). */
    public float recruitGuardianHealth = 60;
    /** Fighting animals that may still be recruited as livestock, and entities never offered. */
    public java.util.List<String> recruitAnimalsAllowed = new java.util.ArrayList<>(java.util.List.of("minecraft:goat",
            "minecraft:rabbit"));
    public java.util.List<String> recruitHidden = new java.util.ArrayList<>(java.util.List.of("minecraft:strider"));
    /** Columns a bought Wall, Window or Gate Tool can mark before it wears out (the Advisor's never does). */
    public int palisadeToolUses = 64;
    /** Emeralds the elder asks for each palisade tool. */
    public int palisadeToolPrice = 6;
    /** Blocks a bought Deconstruction Marker can mark before it wears out. */
    public int deconToolUses = 256;
    /** Emeralds the elder asks for a Deconstruction Marker. */
    public int deconToolPrice = 8;
    /** Most blocks one sneak-clicked area can mark. */
    public int deconMaxArea = 1024;
    /** Uses of a Village Hammer (a palisade column takes 4, a path block 1). */
    public int hammerUses = 256;
    /** Emeralds the elder asks for a Village Hammer. */
    public int hammerPrice = 8;
    /** Plans notices: work on the village itself (palisades, paths, lights, clearing, a new building), with a tool to do it. */
    public boolean planNotices = true;
    /** With RoadWeaver: villages post notices to survey a road to a neighbour they have none to. */
    public boolean roadSurveys = true;
    /** Outsider Acceptance: some villages ask a toll of outsiders (see Tolls). */
    public boolean outsiderLaw = true;
    /** The standing at which a village waives its toll for you. */
    public int tollWaiveStanding = 50;
    /** The standing a player needs in a village to buy its tools from the Elder (and to use an Auxiliary Builder there). */
    public int toolStanding = 30;
    /** Ticks between blocks for each crew raising palisades or taking things down. */
    public int workInterval = 15;

    public static LifeSettings get() {
        return instance;
    }

    /** The config folder (the settings screen's Open Config Folder). */
    public static Path folder() {
        return dir();
    }

    static Path dir() {
        return Migrate.folder(FMLPaths.CONFIGDIR.get().resolve(VillagesRebuilt.MODID));
    }

    public static void load() {
        try {
            Path f = dir().resolve("settings.json");
            if (Files.exists(f)) {
                try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                    LifeSettings s = GSON.fromJson(r, LifeSettings.class);
                    if (s != null) {
                        instance = s;
                    }
                }
            }
            sanitize();
            save();
        } catch (Exception e) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Could not read settings.json, using defaults", e);
            instance = new LifeSettings();
        }
    }

    /** Every setting back to a fresh install's (the settings screen's Reset to Defaults); saved on Done. */
    public static void reset() {
        instance = new LifeSettings();
        sanitize();
    }

    /** Missing lists filled in, and numbers kept within what makes sense. */
    public static void sanitize() {
        LifeSettings s = instance;
        {
            if (s.friendlyMobs == null) {
                s.friendlyMobs = new ArrayList<>();
            }
            if (s.pathBlocks == null) {
                s.pathBlocks = new LifeSettings().pathBlocks;
            }
            if (s.palisadeBlocks == null) {
                s.palisadeBlocks = new LifeSettings().palisadeBlocks;
            }
            if (s.pathSlopeBlocks == null) {
                s.pathSlopeBlocks = new LifeSettings().pathSlopeBlocks;
            }
            s.forgivePerMob = Math.max(0, s.forgivePerMob);
            s.forgiveWindowSeconds = Math.max(5, s.forgiveWindowSeconds);
            s.combatRadius = Math.max(2, Math.min(16, s.combatRadius));
            s.maxKeptGifts = Math.max(1, Math.min(27, s.maxKeptGifts));
            s.villagersPerGuard = Math.max(1, s.villagersPerGuard);
            s.minGuards = Math.max(0, s.minGuards);
            s.birthMinDays = Math.max(0.25, s.birthMinDays);
            s.birthMaxDays = Math.max(s.birthMinDays, s.birthMaxDays);
            s.maxVillagers = Math.max(2, s.maxVillagers);
            s.villageRadius = Math.max(24, Math.min(160, s.villageRadius));
            s.hordeSize = Math.max(3, Math.min(60, s.hordeSize));
            s.neighbourVillages = Math.max(1, Math.min(8, s.neighbourVillages));
            if (s.recruitAnimalsAllowed == null) {
                s.recruitAnimalsAllowed = new ArrayList<>();
            }
            if (s.recruitHidden == null) {
                s.recruitHidden = new ArrayList<>();
            }
            if (s.recruitGolemPrices == null) {
                s.recruitGolemPrices = new LifeSettings().recruitGolemPrices;
            }
            if (s.volunteerWeapon == null || s.volunteerWeapon.isBlank()) {
                s.volunteerWeapon = "minecraft:iron_sword";
            }
        }
    }

    public static void save() {
        try {
            Files.createDirectories(dir());
            try (Writer w = Files.newBufferedWriter(dir().resolve("settings.json"), StandardCharsets.UTF_8)) {
                GSON.toJson(instance, w);
            }
        } catch (Exception e) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Could not write settings.json", e);
        }
    }
}
