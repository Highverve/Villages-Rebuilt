package io.github.highverve.villagesrebuilt.ui;

import io.github.highverve.villagesrebuilt.LifeSettings;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.DoubleFunction;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.components.tabs.TabManager;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * Villages: Rebuilt's settings, opened from the Config button in the Mods list: six tabs laid out like Minecraft's own
 * options. Each tab shows its on/off switches and main numbers; Show Advanced adds the fine-tuning. Changes apply at
 * once in singleplayer and are saved to config/villages_rebuilt/settings.json on Done. The long block lists and the
 * golem price table stay in that file (Open Config Folder).
 */
public final class VillagesRebuiltSettingsScreen extends Screen {
    /** Remembered while the game runs: whether the fine-tuning shows, and the tab last open. */
    private static boolean advanced;
    private static int lastTab;

    private final Screen parent;
    private final HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this);
    private final TabManager tabs = new TabManager(this::addRenderableWidget, this::removeWidget);
    private TabNavigationBar bar;
    private final List<ListTab> all = new ArrayList<>();

    /** Client only: puts this screen behind the Config button in the Mods list. */
    public static void register(net.neoforged.fml.ModContainer container) {
        container.registerExtensionPoint(net.neoforged.neoforge.client.gui.IConfigScreenFactory.class,
                (mod, parent) -> new VillagesRebuiltSettingsScreen(parent));
    }

    private VillagesRebuiltSettingsScreen(Screen parent) {
        super(Component.literal("Villages: Rebuilt Settings"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        all.clear();
        all.add(villagers());
        all.add(villageLife());
        all.add(law());
        all.add(guards());
        all.add(building());
        all.add(economy());
        bar = TabNavigationBar.builder(tabs, width).addTabs(all.toArray(new Tab[0])).build();
        addRenderableWidget(bar);

        LinearLayout footer = layout.addToFooter(LinearLayout.horizontal().spacing(6));
        footer.addChild(CycleButton.onOffBuilder(advanced)
                .withTooltip(v -> Tooltip.create(Component.literal("Also show the fine-tuning: regard amounts, prices, tool uses, timings.")))
                .create(0, 0, 100, 20, Component.literal("Advanced"), (b, v) -> {
                    advanced = v;
                    rememberTab();
                    minecraft.setScreen(new VillagesRebuiltSettingsScreen(parent));
                }));
        footer.addChild(Button.builder(Component.literal("Open Folder"), b -> Util.getPlatform().openPath(LifeSettings.folder()))
                .width(100).tooltip(Tooltip.create(Component.literal(
                        "Opens config/villages_rebuilt. The path, slope and palisade block lists and the golem prices are edited in settings.json there (with the game closed, or this screen shut).")))
                .build());
        footer.addChild(Button.builder(Component.literal("Reset"), b -> {
            LifeSettings.reset();
            rememberTab();
            minecraft.setScreen(new VillagesRebuiltSettingsScreen(parent));
        }).width(100).tooltip(Tooltip.create(Component.literal("Every setting back to how a fresh install has it, the lists too."))).build());
        footer.addChild(Button.builder(Component.literal("Done"), b -> onClose()).width(100).build());
        layout.visitWidgets(w -> {
            w.setTabOrderGroup(1);
            addRenderableWidget(w);
        });
        bar.selectTab(Math.max(0, Math.min(all.size() - 1, lastTab)), false);
        repositionElements();
    }

    @Override
    protected void repositionElements() {
        if (bar == null) {
            return;
        }
        bar.setWidth(width);
        bar.arrangeElements();
        int top = bar.getRectangle().bottom();
        tabs.setTabArea(new ScreenRectangle(0, top, width, height - layout.getFooterHeight() - top));
        layout.setHeaderHeight(top);
        layout.arrangeElements();
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        return bar.keyPressed(key) || super.keyPressed(key, scan, mods);
    }

    private void rememberTab() {
        lastTab = Math.max(0, all.indexOf(tabs.getCurrentTab()));
    }

    @Override
    public void onClose() {
        rememberTab();
        LifeSettings.sanitize();
        LifeSettings.save();
        minecraft.setScreen(parent);
    }

    // ================================================================ the tabs

    private ListTab villagers() {
        ListTab t = new ListTab("Villagers");
        t.section("Everyday Life");
        t.flag("villagersHeal", "Healing", "Villagers heal: fully overnight in bed, by eating what they carry when badly hurt, and slowly otherwise.");
        t.flag("regardParticles", "Regard Sparkles", "Green sparkles when someone comes to like you more, angry clouds when they like you less.");
        t.flag("bonds", "Friends & Partners", "Villagers have friends, rivals and partners of their own.");
        t.num("bellCallRange", "Bell Calls", 0, 160, 8, blocks, "How far you hear a village's bell ring on the hour (8am-6pm) until you've opened its Ledger, to find its centre (0: never).");
        t.flag("dialogueRight", "Talk Box on Right", "When talking with a villager, the box sits to their right (otherwise their left).");
        t.flag("talkTurnCamera", "Turn to the Speaker", "When the talk box opens by itself (a vote read out at the bell), your view turns to whoever is speaking.");
        t.num("dialogueTypeSpeed", "Answer Typing Speed", 20, 400, 10, v -> (int) v + " letters/s", "How fast an answer to a question types out in the talk box (Village Voices).");
        t.flag("socialLife", "Social Life", "Welcome backs, sheltering from rain, the midday meal, villagers trading, friends visiting your home.");
        t.flag("appearance", "Notice Looks", "Villagers notice how you look (on fire, badly hurt, fine armor) and dislike a weapon drawn while you talk.");
        t.flag("homes", "Homes", "A house you own in a village (bought, or built from a stake) is your home: you're a resident there.");
        t.flag("titles", "Titles", "Your standing in a village as a title, shown on the bell in Jade and known to villagers.");
        t.flag("confessions", "Confessions", "{cleric}s hear confessions: once a day, the cleric likes you a little more.");
        t.adv();
        t.num("confessionRegard", "Confession Regard", 0, 20, 1, plain, "Regard a confession earns with the cleric who hears it.");
        t.num("talkRegardPerDay", "Talk Regard a Day", 0, 20, 1, plain, "Most regard pleasant conversation earns with one villager in a day (+1 per pleasant message).");
        t.num("giftRegardPerDay", "Gifts a Day", 0, 20, 1, plain, "Gifts to one villager in a day that win regard: +1 each.");
        t.num("titleRegard", "Title Regard", 0, 30, 1, plain, "Regard a title given (or taken) is worth with its holder.");
        t.num("titleRegardKin", "...With Kin", 0, 10, 1, plain, "And with the holder's family and friends.");

        t.section("Children");
        t.flag("kidsFollow", "Tag Along", "Children who like you sometimes tag along until a parent calls them home.");
        t.flag("hideAndSeek", "Hide and Seek", "Children play hide and seek; finding them earns regard.");
        t.adv();
        t.num("kidsFollowRegard", "Tag Along From", 0, 100, 1, plain, "Regard a child needs before tagging along.");
        t.num("hideAndSeekRegard", "Finding Regard", 0, 20, 1, plain, "Regard for finding a hiding child.");

        t.section("Orders");
        t.num("followMaxBlocksFromHome", "Follow Up To", 16, 1000, 8, blocks, "How far from home a villager who doesn't know you well (regard under 30) follows before getting nervous and heading back.");
        t.num("guideMaxBlocks", "Longest Guide", 50, 3000, 50, blocks, "The longest trip a villager will guide you on.");
        t.adv();
        t.num("workRegard", "Leave Work From", 0, 100, 1, plain, "Villagers at work won't go off guiding or following unless they like you at least this much.");
        t.num("nightRegard", "Out at Night From", 0, 100, 1, plain, "Regard needed for a villager to keep following you, or stay out, after dark.");

        t.section("Births");
        t.flag("births", "Births", "Villagers have babies, now and then, when there's room.");
        t.num("maxVillagers", "Up To", 2, 100, 1, v -> (int) v + " villagers", "No births when this many villagers (babies too) already live around you.");
        t.num("birthMinDays", "A Birth Every", 0.25, 10, 0.25, days, "The shortest wait between births.");
        t.num("birthMaxDays", "...Up To", 0.25, 10, 0.25, days, "The longest wait between births (never less than the shortest).");
        t.adv();
        t.num("villageRadius", "Village Radius", 24, 160, 8, blocks, "Blocks around you counted as \"the village\" for births and guards.");
        return t;
    }

    private ListTab villageLife() {
        ListTab t = new ListTab("Village Life");
        t.section("Gatherings");
        t.flag("events", "Gatherings", "Gatherings, weddings and funerals at the bell.");
        t.flag("calendar", "Calendar & Elders", "The moon calendar's holidays (Market, Harvest, Remembrance, Sowing and Founders' Day), and each village's Elder: the villager who leads its votes and Trial Day, and deals for the village (houses, charters, keys, tools). Off: no holidays and no Elders.");
        t.flag("marketTrader", "Market Day Trader", "A wandering trader visits each village on Market Day.");
        t.flag("fireworks", "Fireworks", "Fireworks over the bell at sunset on Founders' Day.");
        t.flag("crowd", "Crowd Chatter", "The crowd at the bell: watching the fireworks, and short chatter when folk gather.");
        t.adv();
        t.num("crowdSeconds", "Crowd Lines Every", 3, 60, 1, secs, "Seconds between crowd lines (the actual wait is this to twice this).");

        t.section("Happenings");
        t.flag("requests", "Requests", "Villagers now and then need something, and pay a little for it.");
        t.flag("lostItems", "Lost Items", "Villagers now and then lose something outside the village, for you to find and bring back.");
        t.flag("illness", "Illness", "Villagers sometimes fall ill; curing them earns regard. Needs Village Voices (the cleric's remedy is asked for).");
        t.flag("threats", "Threats", "Deaths and monsters near villages are tracked: deaths slow work and newcomers, and the elder may ask you to clear a threat.");
        t.flag("hordeAlarm", "Horde Alarm", "At night, when enough monsters get inside the walls, the bell sounds: everyone goes indoors and the doors are barricaded until dawn (monsters can't break them).");
        t.num("hordeSize", "Horde Size", 3, 60, 1, v -> (int) v + " monsters", "How many monsters inside the walls (or the village, with no palisade) sound the horde alarm.");
        t.flag("rumors", "Rumors", "Banishments and killings become rumors other towns have heard.");
        t.flag("expeditions", "Expeditions", "Villages send out expeditions once they're big enough.");
        t.num("neighbourVillages", "Neighbour Villages", 1, 8, 1, v -> (int) v + " villages", "How many of the nearest villages each village knows by name (shown in Village Details), named before anyone visits them.");
        t.flag("workshops", "Village Work", "Each morning villagers work their trade with what the village has: smiths smelt ore and make armor and swords for the Armory, butchers cook, farmers, fishermen and shepherds bring in food and wool.");
        t.flag("disposal", "Tidying Up", "Villagers pick up what's left lying about the village and put it away: weapons and armor in the Armory, food in the supplies, the rest in Disposal.");
        t.adv();
        t.num("illnessChance", "Illness Chance", 0, 0.005, 0.0001, v -> String.format("%.2f%%", v * 100), "Chance a villager falls ill, per villager per minute near you.");
        t.num("cureRegard", "Cure Regard", 0, 30, 1, plain, "Regard for curing a sick villager.");
        t.num("rumorDays", "Rumors Last", 1, 60, 1, days, "How long other towns remember a rumor.");
        t.num("expeditionVillagers", "Expeditions From", 2, 30, 1, v -> (int) v + " villagers", "How big a village has to be before expeditions open.");
        t.num("expeditionAutoDays", "Own Expedition Every", 1, 14, 1, days, "How often a village sends an expedition of its own.");
        t.num("minesEmeraldsMin", "Mines: Fewest", 1, 32, 1, emeralds, "Fewest emeralds each villager brings back from the Emerald Mines. One who comes back hurt brings 1 to one less than this.");
        t.num("minesEmeraldsMax", "Mines: Most", 1, 64, 1, emeralds, "Most emeralds each villager brings back from the Emerald Mines.");
        t.num("pestChance", "Pest Chance", 0, 100, 1, intPercent, "Chance one of the world's own villages counts its commonest animal a pest.");
        return t;
    }

    private ListTab law() {
        ListTab t = new ListTab("Law");
        t.section("Forgiveness");
        t.flag("forgivingGuards", "Forgiving Guards", "Guards and golems only attack you on sight while you're dangerous: just after violence in the village, or for a few days after killing someone there. Being disliked, or owing fines, gets you fined and banished instead, never attacked.");
        t.flag("forgiveAccidentalHits", "Forgive Accidents", "Hits on friendly mobs that land while you're fighting monsters (a cleaving swing) do no harm and anger no one.");
        t.flag("ignoreAreaDamage", "Ignore Area Damage", "Your area damage (relics, spells, explosions...) never hurts friendly mobs; only melee and arrows count.");
        t.wide(t.list("friendlyMobs", "Friendly Mobs", "Mobs whose accidental hits are forgiven, by entity id, separated by commas."));
        t.adv();
        t.num("forgivePerMob", "Forgiven Hits", 0, 10, 1, plain, "How many accidents one mob forgives within the window before counting hits as real.");
        t.num("forgiveWindowSeconds", "Within", 5, 600, 5, secs, "The window for forgiven hits.");
        t.num("combatRadius", "Combat Radius", 2, 16, 0.5, blocks, "Blocks around you and the mob hit checked for monsters when deciding a hit was an accident.");

        t.section("Fines & Your Record");
        t.flag("fines", "Fines", "Crimes add to a fine the guards collect (sneak + right-click a guard with emeralds).");
        t.flag("callGuards", "Calling the Guards", "Villagers may call the guards on you; a guard hears them out, then has a word with you.");
        t.flag("communityService", "Community Service", "Guards let you work off a fine with a task.");
        t.flag("recordSurcharge", "Record Surcharge", "A record means higher prices (10% per fine, up to 30%) until it fades.");
        t.num("fineDueDays", "Fines Due In", 1, 10, 1, days, "Days to pay a fine (or a repair bill) before it counts against you.");
        t.num("recordFadeDays", "Record Fades After", 1, 60, 1, days, "Warnings and settled fines drop off your record after this many days without new trouble.");
        t.adv();
        t.num("callGuardsFineChance", "Called Guard Fines", 0, 1, 0.05, percent, "Chance a called guard fines you (1-2 emeralds) instead of just warning you.");
        t.num("serviceValue", "Task Worth", 1, 20, 1, emeralds, "Emeralds each finished community service task takes off a fine.");
        t.num("violenceMemoryMinutes", "Violence Remembered", 1, 60, 1, v -> (int) v + " min", "How long guards treat you as an active threat after violence.");
        t.num("killMemoryDays", "Killing Remembered", 1, 30, 1, days, "How long a killing keeps you an active threat while the village hates you.");

        t.section("Crimes");
        t.flag("trespassing", "Trespassing", "Walking into villagers' homes uninvited (at night, or lingering by day with the doors shut).");
        t.flag("cropTheft", "Crop Theft", "Harvesting or trampling the village's fields in front of villagers.");
        t.flag("arson", "Arson", "Starting fires or pouring lava in a village (campfires, candles and netherrack are fine).");
        t.flag("theft", "Theft", "Taking things from chests in a village while villagers watch (your own placed chests never count).");
        t.flag("vandalism", "Vandalism", "Breaking house blocks (not your own) in front of villagers costs regard with each one watching. Writing on or wiping signs in a village counts too, with a small fine (Fines, under Advanced).");
        t.flag("littering", "Littering", "Dropping items in a village in front of a guard and leaving them: a warning, then 1-emerald fines.");
        t.flag("extortion", "Extortion", "Villagers shut in (by blocks you placed; a pit dug around them doesn't count, they dig out) or threatened with a weapon may hand over emeralds, at a heavy cost in regard.");
        t.flag("extortionAngersGolems", "Extortion Spreads", "Extortion also spreads strong bad gossip: repeat offenders end up with guards and golems against them.");
        t.adv();
        t.num("theftOwnPenalty", "Theft (Owner)", 0, 50, 1, plain, "Regard lost with the chest's owner.");
        t.num("theftSeenPenalty", "Theft (Witness)", 0, 50, 1, plain, "Regard lost with each villager who saw it.");
        t.num("vandalismDailyLoss", "Vandalism a Day", 0, 30, 1, plain, "Most regard one witness loses for vandalism in a day (-1 per block).");

        t.section("Fines");
        t.adv();
        t.num("threatFine", "Threats", 0, 64, 1, emeralds, "Threatening a villager or guard with a sword in hand, where the law forbids threats.");
        t.num("animalAbuseFine", "Animal Abuse", 0, 64, 1, emeralds, "Striking one of the village's own animals (after the warning, where the law gives one).");
        t.num("animalKillFine", "Animal Killing", 0, 64, 1, emeralds, "Killing one of the village's own animals.");
        t.num("jailBreakFine", "Jailbreak", 0, 64, 1, emeralds, "Breaking out of jail, or breaking someone else out.");
        t.num("signVandalFine", "Sign Writing", 0, 64, 1, emeralds, "Writing on or wiping a sign in a village, outside your own house.");
        t.num("signageVandalFine", "Village Signs", 0, 64, 1, emeralds, "Writing on or wiping one of the village's own signs.");
        t.num("burglaryFine", "Burglary", 0, 64, 1, emeralds, "The Burglary fine.");
        t.num("burglaryRegard", "Burglary Regard", 0, 100, 1, plain, "Regard lost with every villager when caught burgling.");

        t.section("Jail & Banishment");
        t.flag("jails", "Jails", "Villages put up cells; a guard or golem blow that would nearly kill you jails you instead.");
        t.flag("banishment", "Banishment", "Unpaid fines, or a village that dislikes you enough on average, get you banished for a while.");
        t.num("strangerCaptureChance", "Monsters: Stranger", 0, 100, 1, intPercent, "Chance a stranger takes a beaten monster (a tenth of its health left) prisoner, when the village has a free cell.");
        t.num("captureChance", "Monsters: Resident", 0, 100, 1, intPercent, "Chance a resident, or a guard with no title, takes a beaten monster prisoner.");
        t.num("titleCaptureChance", "Monsters: Marshal", 0, 100, 1, intPercent, "Chance a Marshal or Wallwarden (player or guard) takes a beaten monster prisoner.");
        t.num("advisorCaptureChance", "Monsters: Advisor", 0, 100, 1, intPercent, "Chance an Advisor or the Elder (player or guard) takes a beaten monster prisoner.");
        t.num("strangerZombieCaptureChance", "Zombie Villagers: Stranger", 0, 100, 1, intPercent, "Chance a stranger takes a beaten zombie villager prisoner, for the village's {cleric} to cure.");
        t.num("zombieCaptureChance", "Zombie Villagers: Resident", 0, 100, 1, intPercent, "Chance a resident, a guard with no title or a golem takes a beaten zombie villager prisoner.");
        t.num("titleZombieCaptureChance", "Zombie Villagers: Marshal", 0, 100, 1, intPercent, "Chance a Marshal or Wallwarden (player or guard) takes a beaten zombie villager prisoner.");
        t.num("advisorZombieCaptureChance", "Zombie Villagers: Advisor", 0, 100, 1, intPercent, "Chance an Advisor or the Elder (player or guard) takes a beaten zombie villager prisoner.");
        t.num("banishRegard", "Banished Below", -100, 0, 1, plain, "The standing that gets you banished.");
        t.adv();
        t.num("banishRadius", "Banished To", 16, 256, 8, blocks, "How far from the bell guards push a banished player (no damage). A village with a palisade pushes them past it instead, if that's farther.");

        t.section("Village Keys");
        t.adv();
        t.num("keyDropEvoker", "Evoker Key Drop", 0, 1, 0.05, percent, "Chance an evoker drops a village key (+1% per Looting level).");
        t.num("keyDropRaider", "Raider Key Drop", 0, 0.2, 0.005, v -> String.format("%.1f%%", v * 100), "Chance another raider (or a witch in a raid) drops one.");
        t.num("keyPrice", "Key Price", 0, 64, 1, emeralds, "What a village's elder pays for a key, from its treasury.");
        t.num("keySaleRegard", "Key Sale Regard", 0, 50, 1, plain, "Regard from the elder for a key sold (once a day per village).");
        t.num("keySaleStanding", "Key Sale Standing", 0, 20, 1, plain, "Standing with everyone else for a key sold.");
        return t;
    }

    private ListTab guards() {
        ListTab t = new ListTab("Guards");
        t.section("Guards");
        t.flag("guardRecruitment", "Recruitment", "Jobless villagers pick up weapons lying around the village (dropped by fallen guards) and become guards.");
        t.flag("volunteerWhenNoGuards", "Volunteers", "With no guards left at all, a jobless villager sometimes volunteers on their own (about every other day).");
        t.num("villagersPerGuard", "One Guard Per", 1, 10, 1, v -> (int) v + " villagers", "How many guards a village wants: one per this many villagers.");
        t.num("minGuards", "At Least", 0, 10, 1, v -> (int) v + " guards", "The fewest guards a village wants, however small.");
        t.flag("guardCrossbows", "Crossbows", "Every guard carries a crossbow, drawing their melee weapon only for close targets on the ground.");
        t.adv();
        t.wide(t.text("volunteerWeapon", "Volunteer Weapon", "The item id a volunteer takes up."));

        t.section("Nights");
        t.flag("nightWatch", "Night Watch", "At night guards may ask for help; killing enough monsters near the village earns its thanks.");
        t.flag("golemDefaultPatrol", "Golem Patrol", "With no patrol routes marked, golems walk a loop around the bell at night instead of standing still.");
        t.flag("nightLevy", "Night Levy", "On nights with monsters in a village, villagers take up swords beside the guards, back to normal at dawn.");
        t.num("levyMaxShare", "Levy Up To", 0, 100, 5, intPercent, "The most of a village (villagers and guards together) under arms on such a night.");
        t.adv();
        t.num("nightWatchKills", "Watch Kills", 1, 20, 1, plain, "Monsters to kill near the village for the night watch's thanks.");
        return t;
    }

    private ListTab building() {
        ListTab t = new ListTab("Building");
        t.section("Upkeep");
        t.flag("repairs", "Repairs", "Villagers put back village blocks destroyed by explosions, endermen, fire or players.");
        t.flag("repairBills", "Repair Bills", "Players are billed for damage they caused: 1 emerald + 1 per 8 blocks; unpaid in time, it's a fine.");
        t.flag("signage", "Signage", "Signs at the village's doors saying who lives and works there (the Ledger's Signage page).");
        t.flag("sealBanners", "Seal Banners", "Each village's seal (a banner of its own) flown by its doors and gateways, and sold by its elder.");
        t.adv();
        t.num("repairInterval", "Repair Every", 10, 400, 10, ticks, "Time between repaired blocks.");
        t.num("sealPrice", "Seal Price", 0, 64, 1, emeralds, "What the elder asks for a copy of the village's seal.");

        t.section("New Houses");
        t.flag("houses", "New Houses", "Villages with more villagers than beds build a new house, in their own style.");
        t.num("maxNewHouses", "Up To", 0, 30, 1, v -> (int) v + " each", "The most new houses one village builds.");
        t.adv();
        t.num("buildInterval", "Build Step Every", 5, 200, 5, ticks, "Time between building steps (each places a block or two).");
        t.num("workInterval", "Crew Step Every", 5, 200, 5, ticks, "Time between blocks for each crew raising palisades or taking things down.");

        t.section("Pathways");
        t.flag("pathways", "Pathways", "Paths marked with the Pathway Spade, laid by repair crews when there's nothing to mend.");
        t.note("Which blocks paths are made of: settings.json (Open Folder).");
        t.adv();
        t.num("pathMaxLength", "Longest Stretch", 8, 256, 8, blocks, "The longest stretch between two clicks of the spade.");
        t.num("pathInterval", "Path Block Every", 5, 200, 5, ticks, "Time between blocks for each crew laying paths.");
        t.num("pathToolUses", "Spade Uses", 8, 1024, 8, plain, "Blocks a bought Pathway Spade can mark before it wears out (the Advisor's never does).");
        t.num("pathToolPrice", "Spade Price", 0, 64, 1, emeralds, "What the elder or a mason asks for a Pathway Spade.");

        t.section("Palisades");
        t.flag("villageLights", "Village Lights", "Once its palisade is up (or from its second day), a village puts up 5-10 lights on posts in its dark corners, so monsters don't spawn inside. A vote can add more.");
        t.flag("palisades", "Palisades", "Founded villages raise a wooden palisade, open where the streets go out, once big enough.");
        t.flag("palisadeFreeDecor", "Free Decor Blocks", "Common decor blocks are free for palisades too: anything not an ore, very hard to get, or made from metal, gems or emeralds.");
        t.num("palisadeVillagers", "Walls From", 2, 30, 1, v -> (int) v + " villagers", "How big a founded village has to be before it walls itself in.");
        t.note("Which blocks palisades are made of: settings.json (Open Folder).");
        t.adv();
        t.num("palisadeLobeRadius", "Lobe Size", 8, 64, 1, blocks, "A walled village outgrowing its walls takes in more land in lobes this big...");
        t.num("palisadeLobes", "Most Lobes", 0, 16, 1, plain, "...at most this many.");
        t.num("palisadeToolUses", "Wall Tool Uses", 8, 256, 8, plain, "Columns a bought Wall, Window or Gate Tool can mark before it wears out.");
        t.num("palisadeToolPrice", "Wall Tool Price", 0, 64, 1, emeralds, "What the elder asks for each palisade tool.");

        t.section("Village Hammer & Tools");
        t.adv();
        t.num("hammerUses", "Hammer Uses", 16, 1024, 16, plain, "Uses of a Village Hammer (a palisade column takes 4, a path block 1).");
        t.num("hammerPrice", "Hammer Price", 0, 64, 1, emeralds, "What the elder asks for a Village Hammer.");
        t.num("hammerSparkTicks", "Spark Every", 10, 200, 5, ticks, "How often a block on a building site sparkles for the hammer.");
        t.num("hammerBuildBlocks", "Blocks a Hit", 1, 50, 1, plain, "Blocks one hit of the hammer builds.");
        t.num("hammerBuildWear", "Build Wear", 0, 20, 1, plain, "Hammer uses a building hit costs.");
        t.num("hammerDeconBlocks", "Take Down a Hit", 1, 50, 1, plain, "Blocks one hit takes down around a marked block.");
        t.num("hammerDeconWear", "Take Down Wear", 0, 20, 1, plain, "Hammer uses taking down costs.");
        t.num("hammerPalisadeColumns", "Columns a Swing", 1, 16, 1, plain, "Palisade columns one swing builds.");
        t.num("hammerPathBlocks", "Path a Swing", 1, 50, 1, plain, "Path blocks one swing lays.");
        t.num("hammerHelpRegard", "Helping Regard", 0, 50, 1, plain, "Regard from a building's builders for helping put all of it up with the hammer.");
        t.num("hammerHelpStanding", "Helping Standing", 0, 20, 1, plain, "The most standing hammer help earns: for a building, 1 per 100 blocks of it up to this, by your share of it; for palisade columns and paths, 1 per 100 blocks, up to this a day.");
        t.num("deconToolUses", "Marker Uses", 16, 2048, 16, plain, "Blocks a bought Deconstruction Marker can mark before it wears out.");
        t.num("deconToolPrice", "Marker Price", 0, 64, 1, emeralds, "What the elder asks for a Deconstruction Marker.");
        t.num("deconMaxArea", "Biggest Area", 64, 8192, 64, plain, "Most blocks one sneak-clicked area can mark.");

        t.section("Founded Villages");
        t.num("foundedMaxBuildings", "Buildings Up To", 0, 100, 1, plain, "How many buildings a founded village's planner puts up by itself (homes, farms, workshops).");
        t.flag("foundedRestInRain", "Rest in Rain", "Founded villages don't start building in the rain.");
        t.num("foundedArrivalDays", "Newcomer Every", 0, 14, 1, v -> v == 0 ? "never" : days.apply(v), "Average days between newcomers to a founded village (only with a spare bed).");
        t.num("foundedMaxVillagers", "Newcomers Until", 2, 100, 1, v -> (int) v + " villagers", "Newcomers stop coming once a founded village is this big.");
        t.adv();
        t.num("foundedPlanMinutes", "Plan Every", 1, 30, 1, v -> (int) v + " min", "Minutes between a founded village's planning rounds (1 = a new project as soon as one's done).");
        return t;
    }

    private ListTab economy() {
        ListTab t = new ListTab("Economy");
        t.section("Gifts & Trade");
        t.flag("gifts", "Gifts", "Sneak + right-click a villager with an item to give it to them.");
        t.flag("buyFromPlayers", "Villagers Buy", "Villagers may pay emeralds for things you give them (within what it's worth, their purse, and a daily cap).");
        t.flag("loans", "Loans", "Villagers who like you lend emeralds, paid back with a quarter on top within two days.");
        t.flag("treasury", "Treasury", "Each village keeps a treasury, filled by trade, Market Day and newcomers; buying a house back draws on it.");
        t.adv();
        t.num("maxKeptGifts", "Gifts Kept", 1, 27, 1, plain, "Most items (besides food and potions, which are used up) a villager keeps for you.");
        t.num("maxPayPerItem", "Most Paid", 1, 64, 1, emeralds, "The most a villager pays for one thing.");
        t.num("playerSalesPerDay", "Sales a Day", 1, 64, 1, plain, "How many things a villager buys from players in a day.");
        t.num("loanRegard", "Loans From", 0, 100, 1, plain, "Regard a villager needs before lending to you.");

        t.section("Treasury");
        t.adv();
        t.num("treasuryTradeTax", "Trade Share", 0, 1, 0.05, percent, "Share of the emeralds in player trades that goes to the treasury.");
        t.num("treasuryVillagerTrade", "Villager Trades", 0, 2, 0.05, v -> String.format("%.2f", v), "Emeralds per villager-to-villager trade.");
        t.num("treasuryMarketPerVillager", "Market Day", 0, 10, 1, v -> (int) v + " a villager", "Emeralds per villager when the Market Day trader comes...");
        t.num("treasuryMarketBase", "...Plus", 0, 50, 1, emeralds, "...and this much on top, whatever the village's size.");
        t.num("marketBuyShare", "Market Buying", 0, 1, 0.05, percent, "Share of the Treasury the village may spend on the trader's goods on Market Day (0: none).");
        t.num("treasuryMigrationFee", "Newcomer Fee", 0, 50, 1, emeralds, "Emeralds from each newcomer who settles.");
        t.num("donationRegardTimes", "Donations a Day", 0, 10, 1, plain, "Donations a day that win regard: +1 each with the Elder, Advisor and titled villagers.");

        t.section("Houses");
        t.flag("commissions", "Commissions", "The elder takes commissions: the village builds you a house, for emeralds up front.");
        t.flag("houseMarket", "House Market", "The elder sells empty houses and buys yours back.");
        t.flag("houseReward", "House Reward", "Once per village: a builder's stake for a house on reaching enough standing.");
        t.num("rewardStanding", "Reward At", 0, 100, 1, v -> (int) v + " standing", "The standing that earns the house reward.");
        t.adv();
        t.num("priceSmall", "Small House", 1, 256, 1, emeralds, "Price of a small commissioned house.");
        t.num("priceMedium", "Medium House", 1, 256, 1, emeralds, "Price of a medium commissioned house.");
        t.num("priceLarge", "Large House", 1, 256, 1, emeralds, "Price of a large commissioned house.");
        t.num("emptyDays", "For Sale After", 0, 30, 1, days, "How long a house stands empty before the elder sells it.");
        t.num("bedRentPrice", "Bed for the Night", 0, 16, 1, emeralds, "What the elder asks for a spare bed for the night (not offered where you live).");
        t.num("sellMinPercent", "Buy Back From", 0, 100, 5, intPercent, "Share of the price the elder pays back at 0 standing or below...");
        t.num("sellMaxPercent", "...Up To", 0, 100, 5, intPercent, "...rising to this...");
        t.num("sellFullStanding", "...At", 0, 100, 1, v -> (int) v + " standing", "...at this standing.");

        t.section("Charters & Ranks");
        t.flag("charters", "Village Charters", "Found a village of your own: elders sell a charter once you're well thought of.");
        t.flag("outsiderLaw", "Outsider Law", "Some villages ask outsiders a toll for the day (a guard asks on the way in; refusing is a fine). The Elder can change it on the Laws page.");
        t.flag("roadSurveys", "Road Surveys", "With RoadWeaver: a village with no road to a neighbour asks you to survey one. Set the Surveyor's Stake by their bell, and RoadWeaver builds it.");
        t.flag("planNotices", "Plans Notices", "Work on the village itself: the Elder hands you a tool for its palisades, paths, lights or clearing, or a stake for a new building.");
        t.num("noticeStanding", "Notices At", -100, 100, 1, v -> (int) v + " standing", "The standing a village wants before you take its Plans, fill its Restock notices or carry its mail.");
        t.num("noticeTravelStanding", "Deliveries At", -100, 100, 1, v -> (int) v + " standing", "The standing a village wants before you carry its chests and messages to other villages, or survey a road to one.");
        t.num("tollWaiveStanding", "No Toll At", -100, 100, 1, v -> (int) v + " standing", "The standing at which a village with a toll lets you in free.");
        t.num("toolStanding", "Tools At", -100, 100, 1, v -> (int) v + " standing", "The standing a village wants before its Elder sells you its tools, or you use an Auxiliary Builder there.");
        t.num("houseStanding", "Houses At", -100, 100, 1, v -> (int) v + " standing", "The standing an elder wants before selling you a house or taking your order for one.");
        t.num("charterStanding", "Charters At", 0, 100, 1, v -> (int) v + " standing", "The standing an elder wants before selling you a charter.");
        t.num("charterPrice", "Charter Price", 1, 256, 1, emeralds, "What a charter costs.");
        t.adv();
        t.num("advisorGain", "Advisor From", 0, 100, 1, v -> (int) v + " standing", "Standing that makes you a village's Advisor...");
        t.num("advisorLose", "...Until Under", 0, 100, 1, v -> (int) v + " standing", "...kept until it falls under this.");
        t.num("elderGain", "Elder From", 0, 100, 1, v -> (int) v + " standing", "Standing that makes you a village's Elder...");
        t.num("elderLose", "...Until Under", 0, 100, 1, v -> (int) v + " standing", "...kept until it falls under this.");

        t.section("Allies Prices");
        t.adv();
        t.num("recruitVillager", "Villager", 0, 128, 1, emeralds, "Price of a villager on the Allies page (before standing discounts).");
        t.num("recruitProfession", "Profession", 0, 128, 1, emeralds, "Added for a villager with a profession.");
        t.num("recruitGuard", "Guard", 0, 128, 1, emeralds, "Price of a guard.");
        t.num("recruitTrader", "Wandering Trader", 0, 128, 1, emeralds, "Price of a wandering trader.");
        t.num("recruitIronGolem", "Iron Golem", 0, 128, 1, emeralds, "Price of an iron golem.");
        t.num("recruitSnowGolem", "Snow Golem", 0, 128, 1, emeralds, "Price of a snow golem.");
        t.num("recruitModGolem", "Other Golems", 0, 128, 1, emeralds, "Price of other mods' golems, unless the golem price table (settings.json) says otherwise.");
        t.num("recruitGuardianHealth", "Guardian Health", 10, 300, 5, v -> (int) v + " hp", "Golems with this much health or more count as guardians (one per ten villagers, like iron golems).");
        t.num("recruitCat", "Cat", 0, 128, 1, emeralds, "Price of a cat.");
        t.num("recruitWolf", "Wolf", 0, 128, 1, emeralds, "Price of a wolf.");
        t.num("recruitBees", "Bees", 0, 128, 1, emeralds, "Price of bees.");
        t.wide(t.list("recruitAnimalsAllowed", "Fighting Livestock", "Fighting animals that may still be recruited as livestock, by entity id, separated by commas."));
        t.wide(t.list("recruitHidden", "Never Offered", "Entities never offered on the Allies page, by entity id, separated by commas."));
        return t;
    }

    // ================================================================ formats

    private static final DoubleFunction<String> plain = v -> v == Math.floor(v) ? String.valueOf((int) v) : String.valueOf(v);
    private static final DoubleFunction<String> blocks = v -> plain.apply(v) + " blocks";
    private static final DoubleFunction<String> secs = v -> (int) v + "s";
    private static final DoubleFunction<String> days = v -> plain.apply(v) + (v == 1 ? " day" : " days");
    private static final DoubleFunction<String> emeralds = v -> (int) v + (v == 1 ? " emerald" : " emeralds");
    private static final DoubleFunction<String> percent = v -> Math.round(v * 100) + "%";
    private static final DoubleFunction<String> intPercent = v -> (int) v + "%";
    /** Ticks, shown as seconds. */
    private static final DoubleFunction<String> ticks = v -> {
        double s = v / 20.0;
        return (s == Math.floor(s) ? String.valueOf((int) s) : String.format("%.2f", s).replaceAll("0+$", "")) + "s";
    };

    /** A tooltip; "{cleric}" becomes the game's own name for the profession (whatever a resource pack calls it). */
    private static Tooltip tip(String text) {
        MutableComponent c = Component.empty();
        String[] parts = text.split("\\{cleric\\}", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                c.append(Component.translatable("entity.minecraft.villager.cleric"));
            }
            c.append(parts[i]);
        }
        return Tooltip.create(c);
    }

    private static Field field(String name) {
        try {
            return LifeSettings.class.getField(name);
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException("No setting " + name, e);
        }
    }

    // ================================================================ a tab: one scrolling list

    /** A tab's contents as added: sections of widgets, some only shown with Advanced on. */
    private final class ListTab implements Tab {
        private final Component title;
        private final SettingsList list;
        /** Rows of the section being added, waiting until it's known whether anything in it shows. */
        private final List<Row> pending = new ArrayList<>();
        private String sectionTitle;
        private AbstractWidget half;
        private boolean adv;

        ListTab(String title) {
            this.title = Component.literal(title);
            this.list = new SettingsList(minecraft, width, 100, 0);
        }

        @Override
        public Component getTabTitle() {
            return title;
        }

        @Override
        public void visitChildren(java.util.function.Consumer<AbstractWidget> c) {
            flush();
            c.accept(list);
        }

        @Override
        public void doLayout(ScreenRectangle r) {
            list.updateSizeAndPosition(r.width(), r.height(), r.top());
        }

        /** A new section; what follows is basic until adv(). */
        void section(String name) {
            flush();
            sectionTitle = name;
            adv = false;
        }

        /** What follows in this section only shows with Advanced on. */
        void adv() {
            adv = true;
        }

        private boolean shows() {
            return !adv || advanced;
        }

        /** Two widgets a row; a lone one waits for a partner. */
        private void add(AbstractWidget w) {
            if (!shows()) {
                return;
            }
            if (half == null) {
                half = w;
                return;
            }
            AbstractWidget a = half, b = w;
            half = null;
            pending.add(new Row(List.of(a, b)) {
                @Override
                void layout(GuiGraphics g, int left, int top, int width) {
                    a.setX(left);
                    a.setY(top);
                    b.setX(left + 160);
                    b.setY(top);
                }
            });
        }

        private void endHalf() {
            if (half != null) {
                AbstractWidget a = half;
                half = null;
                pending.add(new Row(List.of(a)) {
                    @Override
                    void layout(GuiGraphics g, int left, int top, int width) {
                        a.setX(left);
                        a.setY(top);
                    }
                });
            }
        }

        /** Ends the section: its heading and rows go in only if anything in it shows. */
        private void flush() {
            endHalf();
            if (pending.isEmpty()) {
                return;
            }
            if (sectionTitle != null) {
                String name = sectionTitle;
                list.add(new Row(List.of()) {
                    @Override
                    void layout(GuiGraphics g, int left, int top, int width) {
                        g.drawCenteredString(font, Component.literal(name).withStyle(ChatFormatting.BOLD, ChatFormatting.YELLOW),
                                left + width / 2, top + 9, 0xFFFFFF);
                    }
                });
            }
            pending.forEach(list::add);
            pending.clear();
        }

        void flag(String name, String label, String tipText) {
            Field f = field(name);
            boolean value;
            try {
                value = f.getBoolean(LifeSettings.get());
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
            add(CycleButton.onOffBuilder(value).withTooltip(v -> tip(tipText))
                    .create(0, 0, 150, 20, Component.literal(label), (b, v) -> {
                        try {
                            f.setBoolean(LifeSettings.get(), v);
                        } catch (IllegalAccessException e) {
                            throw new IllegalStateException(e);
                        }
                    }));
        }

        void num(String name, String label, double min, double max, double step, DoubleFunction<String> fmt, String tipText) {
            Field f = field(name);
            double value;
            try {
                value = ((Number) f.get(LifeSettings.get())).doubleValue();
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
            Slider s = new Slider(label, min, max, step, value, fmt, v -> {
                try {
                    Class<?> type = f.getType();
                    if (type == int.class) {
                        f.setInt(LifeSettings.get(), (int) Math.round(v));
                    } else if (type == float.class) {
                        f.setFloat(LifeSettings.get(), (float) v);
                    } else {
                        f.setDouble(LifeSettings.get(), v);
                    }
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            });
            s.setTooltip(tip(tipText));
            add(s);
        }

        /** A list of ids, as one comma-separated line. */
        Labeled list(String name, String label, String tipText) {
            Field f = field(name);
            List<?> value;
            try {
                value = (List<?>) f.get(LifeSettings.get());
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
            EditBox box = box(label, tipText, value == null ? "" : String.join(", ", value.stream().map(String::valueOf).toList()));
            box.setResponder(v -> {
                try {
                    f.set(LifeSettings.get(), new ArrayList<>(Arrays.stream(v.split("[,\\s]+")).filter(x -> !x.isBlank()).toList()));
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            });
            return new Labeled(label, box);
        }

        /** One piece of text. */
        Labeled text(String name, String label, String tipText) {
            Field f = field(name);
            String value;
            try {
                value = (String) f.get(LifeSettings.get());
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
            EditBox box = box(label, tipText, value == null ? "" : value);
            box.setResponder(v -> {
                try {
                    f.set(LifeSettings.get(), v.trim());
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            });
            return new Labeled(label, box);
        }

        private EditBox box(String label, String tipText, String value) {
            EditBox box = new EditBox(font, 0, 0, 198, 18, Component.literal(label));
            box.setMaxLength(2048);
            box.setValue(value);
            box.moveCursorToStart(false);
            box.setTooltip(tip(tipText));
            return box;
        }

        /** A labelled text box across the whole row. */
        void wide(Labeled l) {
            if (!shows()) {
                return;
            }
            endHalf();
            pending.add(new Row(List.of(l.box)) {
                @Override
                void layout(GuiGraphics g, int left, int top, int width) {
                    g.drawString(font, l.label, left, top + 6, 0xFFFFFF);
                    l.box.setX(left + width - 199);
                    l.box.setY(top + 1);
                }
            });
        }

        /** A line of grey text across the row. */
        void note(String text) {
            if (!shows()) {
                return;
            }
            endHalf();
            pending.add(new Row(List.of()) {
                @Override
                void layout(GuiGraphics g, int left, int top, int width) {
                    g.drawString(font, text, left, top + 6, 0xA0A0A0);
                }
            });
        }
    }

    private record Labeled(String label, EditBox box) {
    }

    private final class SettingsList extends ContainerObjectSelectionList<Row> {
        SettingsList(Minecraft mc, int width, int height, int top) {
            super(mc, width, height, top, 25);
        }

        @Override
        public int getRowWidth() {
            return 310;
        }

        void add(Row row) {
            addEntry(row);
        }
    }

    /** One row: its widgets, placed (and anything else drawn) by layout() each frame. */
    private abstract static class Row extends ContainerObjectSelectionList.Entry<Row> {
        private final List<AbstractWidget> widgets;

        Row(List<AbstractWidget> widgets) {
            this.widgets = widgets;
        }

        abstract void layout(GuiGraphics g, int left, int top, int width);

        @Override
        public void render(GuiGraphics g, int index, int top, int left, int width, int height, int mouseX, int mouseY,
                boolean hovered, float partial) {
            layout(g, left, top, width);
            for (AbstractWidget w : widgets) {
                w.render(g, mouseX, mouseY, partial);
            }
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return widgets;
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return widgets;
        }
    }

    /** A vanilla slider over [min, max] in steps, showing "Label: value". */
    private static final class Slider extends AbstractSliderButton {
        private final String label;
        private final double min, max, step;
        private final DoubleFunction<String> fmt;
        private final java.util.function.DoubleConsumer set;

        Slider(String label, double min, double max, double step, double value, DoubleFunction<String> fmt,
                java.util.function.DoubleConsumer set) {
            super(0, 0, 150, 20, Component.empty(), (Math.max(min, Math.min(max, value)) - min) / (max - min));
            this.label = label;
            this.min = min;
            this.max = max;
            this.step = step;
            this.fmt = fmt;
            this.set = set;
            updateMessage();
        }

        private double current() {
            double v = min + value * (max - min);
            v = Math.round(v / step) * step;
            v = Math.round(v * 10000) / 10000.0; // no 0.30000000000000004
            return Math.max(min, Math.min(max, v));
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(label + ": " + fmt.apply(current())));
        }

        @Override
        protected void applyValue() {
            set.accept(current());
        }
    }
}
