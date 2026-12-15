package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.village.WandererTradesEvent;

/**
 * Villages founded by a player. A Village Charter (crafted, bought from a wandering trader, or ordered from an elder
 * who trusts you) is set on open ground far from any other village: the biome's town square goes up there, bell and
 * all, and from then on the place is a village like any other: its own name, its bell, its records.
 */
final class Settlements {
    static final String CHARTER = "village_life_charter";
    static final String TITLE = "Village Charter";

    /** A founded village. */
    static final class Settlement {
        String id, dim, name, founder, founderName, style;
        /** Founded in name only: the founder picked its place, style and name, and has no founder's perks. */
        boolean nameOnly;
        int x, y, z;
        int radius = 64;
        long day;
        /** When it was founded (game time; 0 for villages founded before this was kept). */
        long foundedAt;
        /** When the next settler is due (game time), 0 = none on the way. */
        long settlerAt;
        int settlers;
        /** When the next newcomer is due (game time), once the village has its first two; 0 = none expected. */
        long arriveAt;
        /** The palisade: its radius (0 = none yet), how far round it's built, and whether it's finished. */
        int wallR, wallAt;
        boolean wallDone;
        /** After it's finished: how far round the walk topping up low stretches has got. */
        int wallTopAt;
        /**
         * The ring's layout version it was brought up to (see Builds.revise), how far round that walk is, and the version
         * the walk is for (a newer one starts it again from the beginning).
         */
        int wallRev, revAt, revFor;
        /** A village closed to outsiders: its palisade has no gateways, raised all at once (see Closed). */
        boolean sealed;
        /** Gateways north, south, east and west are open. */
        boolean gates;
        /** A wall outgrown: its radius (0 = none) and how far round taking it down has got. */
        int oldWallR, oldAt;
        /**
         * Land walled in since, one lobe at a time (centre x, z and radius): the wall runs round the outside of them
         * all. How many are finished (built, and the old wall inside them taken down), and that taking down.
         */
        java.util.List<int[]> lobes = new java.util.ArrayList<>();
        int lobesReady, clearAt;
        /** When the last lobe was begun (game time): a day at least between them. */
        long lobeAt;
        boolean clearing;
    }

    /** An order for a charter from an elder, paid by handing over emeralds. */
    static final class Order {
        String player, elder, place;
        int paid, price, bx, by, bz;
    }

    private static final Random RNG = new Random();

    private Settlements() {
    }

    static List<Settlement> all() {
        return LifeState.data.settlements;
    }

    // ---------------------------------------------------------------- finding them

    /** The founded village whose grounds (plus {@code slack}) hold this spot, nearest first. */
    static Settlement near(ServerLevel level, double x, double z, int slack) {
        String dim = level.dimension().location().toString();
        Settlement best = null;
        double bd = Double.MAX_VALUE;
        for (Settlement s : all()) {
            double d = (s.x - x) * (s.x - x) + (s.z - z) * (s.z - z);
            double r = s.radius + slack;
            if (s.dim.equals(dim) && d <= r * r && d < bd) {
                best = s;
                bd = d;
            }
        }
        return best;
    }

    static Settlement at(ServerLevel level, BlockPos pos) {
        return near(level, pos.getX() + 0.5, pos.getZ() + 0.5, 0);
    }

    /**
     * A village's first day (a whole day from its founding): its first house and a palisade a player marked come
     * first, and the work goes on through rain and outside the usual hours.
     */
    static boolean dayOne(ServerLevel level, BlockPos bell) {
        Settlement s = ofBell(level, bell);
        return s != null && s.foundedAt > 0 && level.getGameTime() - s.foundedAt < 24000L;
    }

    /**
     * What keeps a village's ring palisade: a founded village itself, or, for one of the world's own, a record kept
     * just for its palisade. Null if it has none (yet).
     */
    static Settlement wall(ServerLevel level, BlockPos bell) {
        Settlement s = ofBell(level, bell);
        return s != null ? s : LifeState.data.walls.get(Builds.vkey(level, Crimes.main(level, bell)));
    }

    /** One of the world's own villages: its palisade record (not a founded village: Settlements.near never finds it). */
    static boolean worldOnly(Settlement s) {
        return s.id != null && s.id.startsWith("world:");
    }

    /**
     * Every 10 s: the world's own villages a player is near raise their own palisade too, like founded ones, once
     * they're big enough (and unless it's turned off on their Palisades page).
     */
    private static void worldWalls(net.minecraft.server.MinecraftServer srv) {
        if (!LifeSettings.get().palisades) {
            return;
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (ServerLevel level : srv.getAllLevels()) {
            for (ServerPlayer p : level.players()) {
                BlockPos bell = Crimes.bell(level, p.blockPosition(), 96);
                if (bell == null || !seen.add(Builds.vkey(level, bell)) || ofBell(level, bell) != null || !level.hasChunkAt(bell)
                        || Palisades.ownOff(level, bell)) {
                    continue;
                }
                int r = LifeSettings.get().villageRadius;
                int folk = level.getEntitiesOfClass(net.minecraft.world.entity.npc.Villager.class,
                        new net.minecraft.world.phys.AABB(bell).inflate(r, 32, r), net.minecraft.world.entity.LivingEntity::isAlive).size();
                String k = Builds.vkey(level, bell);
                Settlement s = LifeState.data.walls.get(k);
                if (s == null) {
                    if (folk < LifeSettings.get().palisadeVillagers) {
                        continue;
                    }
                    s = new Settlement();
                    s.id = "world:" + k;
                    s.dim = level.dimension().location().toString();
                    s.name = Standing.placeName(level, bell);
                    s.style = Builds.styleOf(level, bell);
                    s.x = bell.getX();
                    s.y = bell.getY();
                    s.z = bell.getZ();
                    s.radius = r;
                    s.day = level.getDayTime() / 24000L;
                    LifeState.data.walls.put(k, s);
                    LifeState.save();
                }
                s.name = Standing.placeName(level, bell);
                Builds.palisade(level, s, bell, folk);
            }
        }
    }

    static Settlement ofBell(ServerLevel level, BlockPos bell) {
        String dim = level.dimension().location().toString();
        for (Settlement s : all()) {
            if (s.dim.equals(dim) && bell.distSqr(new BlockPos(s.x, s.y, s.z)) < 16) {
                return s;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- the charter

    static ItemStack charter() {
        ItemStack s = new ItemStack(ModItems.VILLAGE_CHARTER.get());
        s.set(DataComponents.CUSTOM_NAME, Component.literal(TITLE).setStyle(Style.EMPTY.withItalic(false)
                .withColor(ChatFormatting.GOLD)));
        s.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Right-click open ground far from any village").withStyle(ChatFormatting.GRAY),
                Component.literal("to found a new village there.").withStyle(ChatFormatting.GRAY),
                Component.literal("Rename it on an anvil to name the village.").withStyle(ChatFormatting.DARK_GRAY))));
        s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        CustomData.update(DataComponents.CUSTOM_DATA, s, t -> t.putInt(CHARTER, 1));
        return s;
    }

    static boolean isCharter(ItemStack s) {
        CustomData cd = s.get(DataComponents.CUSTOM_DATA);
        return cd != null && cd.copyTag().contains(CHARTER);
    }

    /** Setting the charter down: founds the village. */
    static void onUseCharter(PlayerInteractEvent.RightClickBlock e) {
        ItemStack held = e.getItemStack();
        if (!isCharter(held)) {
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (!(e.getEntity() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)
                || e.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        if (level.dimension() != Level.OVERWORLD) {
            p.displayClientMessage(Component.literal("A village can only be founded in the Overworld.")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        BlockPos at = e.getPos().above();
        String near = tooClose(level, at);
        if (near != null) {
            p.displayClientMessage(Component.literal("Too close to " + near + ": a new village needs about 200 blocks"
                    + " of room.").withStyle(ChatFormatting.RED), true);
            return;
        }
        String name = held.getHoverName().getString().trim();
        if (name.isEmpty() || name.equals(TITLE)) {
            name = randomName();
        }
        // styles that grow here naturally first (vanilla's before modded), then the rest
        List<String> all = Builds.styles(level), fit = new ArrayList<>(), rest = new ArrayList<>();
        for (String st : all) {
            (Builds.suits(level, at, st) ? fit : rest).add(st);
        }
        String pre = !fit.isEmpty() ? fit.get(0) : all.get(RNG.nextInt(all.size()));
        List<io.github.highverve.villagesrebuilt.ui.Net.Option> opts = new ArrayList<>();
        List<String> order = new ArrayList<>(fit);
        order.addAll(rest);
        for (String st : order) {
            List<String> kinds = Builds.kinds(level, st);
            // styles that suit the land are green (the subtitle says so): a note after the name ran into the icons
            String label = (fit.contains(st) ? ChatFormatting.GREEN.toString() : "") + Builds.styleLabel(st) + "  · "
                    + kinds.size() + (kinds.size() == 1 ? " building type" : " building types");
            String detail = (st.contains(":") ? "A " + Builds.styleMod(st) + " style. "
                    : STYLE_TEXT.getOrDefault(st, "") + " ") + "Buildings: " + String.join(", ", kinds) + ".";
            opts.add(new io.github.highverve.villagesrebuilt.ui.Net.Option(st, label, detail, Builds.styleBlocks(level, st)));
        }
        PENDING.put(p.getUUID(), new Pending(level.dimension().location().toString(), at, name));
        io.github.highverve.villagesrebuilt.ui.Net.ask(p, new io.github.highverve.villagesrebuilt.ui.Net.Ask("charter", "Settle Land",
                "Name your village and choose how it's built: every house and workshop will follow this style."
                        + (fit.isEmpty() ? " No village style belongs to this land, so one was picked at random."
                                : " Styles in green suit this land."),
                "Village name", name, opts, pre,
                "Honorary Founder\nYou pick the place, style and name,\nbut take no Advisor title or head start: earn your standing like anyone", false));
    }

    private record Pending(String dim, BlockPos at, String name) {
    }

    private static final java.util.Map<UUID, Pending> PENDING = new java.util.HashMap<>();

    private static final java.util.Map<String, String> STYLE_TEXT = java.util.Map.of(
            "plains", "Oak and cobblestone houses, dirt-path streets, oak lamp posts with torches.",
            "desert", "Sandstone and terracotta houses, smooth sandstone streets, sandstone lamps.",
            "savanna", "Acacia houses with orange terracotta, dirt-path streets, acacia posts with lanterns.",
            "snowy", "Spruce and snow-white stone houses, dirt-path streets, spruce posts with lanterns.",
            "taiga", "Spruce and cobblestone cabins, dirt-path streets, spruce posts with lanterns.");

    static void init() {
        io.github.highverve.villagesrebuilt.ui.Net.on("charter", Settlements::onCharterChosen);
        io.github.highverve.villagesrebuilt.ui.Net.on("buildings", Settlements::onBuildingChosen);
    }

    private record BuildAsk(String dim, BlockPos bell) {
    }

    private static final java.util.Map<UUID, BuildAsk> BUILD_ASKS = new java.util.HashMap<>();

    /** The Advisor's list of what the village can build: pick one and it's next. */
    static void buildingScreen(Mob mob, ServerPlayer p) {
        if (!(mob.level() instanceof ServerLevel level)) {
            return;
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell != null) {
            buildingScreen(level, bell, p);
        }
    }

    static void buildingScreen(ServerLevel level, BlockPos bell, ServerPlayer p) {
        String place = Standing.placeName(level, bell);
        if (!Roles.can(level, bell, p, Roles.PLANNER)) {
            p.displayClientMessage(Component.literal("Only an Advisor of " + place + " can ask the village for buildings.")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        Builds.Wish w = LifeState.data.wishes.get(Builds.vkey(level, bell));
        BUILD_ASKS.put(p.getUUID(), new BuildAsk(level.dimension().location().toString(), bell));
        io.github.highverve.villagesrebuilt.ui.Net.ask(p, new io.github.highverve.villagesrebuilt.ui.Net.Ask("buildings", "Build for " + place,
                w != null ? "Next up at your request: " + w.what + ". Choosing something else replaces it."
                        : "Choose what the village builds next. The blocks show what it's made of.",
                "", "", Builds.wishOptions(level, bell), "", "Advise location (you set a stake where it goes)", false));
    }

    private static void onBuildingChosen(ServerPlayer p, String choice, String text, boolean toggled) {
        BuildAsk a = BUILD_ASKS.remove(p.getUUID());
        if (a != null && choice.isEmpty() && p.level() instanceof ServerLevel lv
                && lv.dimension().location().toString().equals(a.dim())) {
            Ledger.show(lv, a.bell(), p, Ledger.BUILDINGS); // cancelled: back to the Buildings page
            return;
        }
        if (a == null || choice.isEmpty() || !(p.level() instanceof ServerLevel level)
                || !level.dimension().location().toString().equals(a.dim()) || !Roles.can(level, a.bell(), p, Roles.PLANNER)) {
            return;
        }
        String why = Builds.wish(level, a.bell(), p, choice, true);
        Builds.Wish w = LifeState.data.wishes.get(Builds.vkey(level, a.bell()));
        if (why == null && w != null && toggled) {
            Builds.planStake(level, a.bell(), p, w);
            p.displayClientMessage(Msg.of("Set the stake where you want " + Msg.g(w.what)
                    + ". The village waits " + Msg.g("five minutes") + " for you."), false);
            return;
        }
        String said = why == null && w != null
                ? "The village will build " + Msg.g(w.what) + " next."
                : "village_full".equals(why) ? "The village has grown as big as it can." : "The village can't build that.";
        p.displayClientMessage(why == null ? Msg.of(said) : Component.literal(said).withStyle(ChatFormatting.RED), false);
    }

    /** The charter, in hand or anywhere in the inventory. */
    private static ItemStack charterIn(ServerPlayer p) {
        if (isCharter(p.getMainHandItem())) {
            return p.getMainHandItem();
        }
        if (isCharter(p.getOffhandItem())) {
            return p.getOffhandItem();
        }
        for (ItemStack s : p.getInventory().items) {
            if (isCharter(s)) {
                return s;
            }
        }
        return null;
    }

    /** The answer from the founding screen: found the village, in the style picked. */
    private static void onCharterChosen(ServerPlayer p, String choice, String text, boolean toggled) {
        Pending pd = PENDING.remove(p.getUUID());
        if (pd == null || choice.isEmpty() || !(p.level() instanceof ServerLevel lv) || !Builds.styles(lv).contains(choice)) {
            return;
        }
        if (!(p.level() instanceof ServerLevel level) || !level.dimension().location().toString().equals(pd.dim())
                || p.blockPosition().distSqr(pd.at()) > 32 * 32) {
            p.displayClientMessage(Component.literal("You've wandered off from where you meant to found the village.")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        ItemStack held = charterIn(p);
        if (held == null) {
            p.displayClientMessage(Component.literal("You need the charter with you.").withStyle(ChatFormatting.RED), true);
            return;
        }
        BlockPos at = pd.at();
        String near = tooClose(level, at);
        if (near != null) {
            p.displayClientMessage(Component.literal("Too close to " + near + ": a new village needs about 200 blocks"
                    + " of room.").withStyle(ChatFormatting.RED), true);
            return;
        }
        String name = text.trim().replaceAll("\\s+", " ");
        if (name.isEmpty()) {
            name = pd.name();
        }
        if (name.length() > 32) {
            name = name.substring(0, 32).trim();
        }
        NAME_ONLY.put(p.getUUID(), toggled);
        Builds.Founded f = Builds.found(level, at, p, name, choice);
        NAME_ONLY.remove(p.getUUID());
        if (f.why() != null) {
            p.displayClientMessage(Component.literal("The town square won't fit here: " + f.why()
                    + ". Try more open, level ground.").withStyle(ChatFormatting.RED), true);
            return;
        }
        if (!p.getAbilities().instabuild) {
            held.shrink(1);
        }
        level.playSound(null, f.bell(), SoundEvents.BELL_BLOCK, SoundSource.BLOCKS, 2f, 1f);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} founded {} ({}) at {}", p.getName().getString(), name, choice,
                f.bell().toShortString());
        for (ServerPlayer o : level.getServer().getPlayerList().getPlayers()) {
            o.sendSystemMessage(Msg.of(o == p ? "**You founded " + Msg.g(name) + "!** Its bell rings for the first time."
                    : "**" + Msg.g(p.getName().getString()) + " founded the village of " + Msg.g(name) + ".**"));
        }
    }

    /** The name of a village (or founded village) within ~200 blocks, or null when there's room. */
    private static String tooClose(ServerLevel level, BlockPos at) {
        Settlement s = near(level, at.getX(), at.getZ(), 200 - 64);
        if (s != null && Math.hypot(s.x - at.getX(), s.z - at.getZ()) < 200) {
            return s.name;
        }
        BlockPos bell = Crimes.bell(level, at, 200);
        // a bell alone (a tavern's, a ruin's) is no village: only one with people living around it counts
        if (bell != null && level.getEntitiesOfClass(net.minecraft.world.entity.npc.Villager.class,
                new net.minecraft.world.phys.AABB(bell).inflate(48, 24, 48),
                net.minecraft.world.entity.LivingEntity::isAlive).size() >= 3) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] Charter blocked by a bell at {}", bell.toShortString());
            String name = Standing.placeName(level, bell);
            return (name.equals("the village") ? "a village" : name) + " (its bell is at " + bell.getX() + ", "
                    + bell.getY() + ", " + bell.getZ() + ")";
        }
        if (Repairs.inVillage(level, at)) {
            return "this village";
        }
        // villages actually in the ground nearby (every chunk around here already knows what was built in it)
        var reg = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
        int cx0 = at.getX() >> 4, cz0 = at.getZ() >> 4;
        for (int cx = cx0 - 13; cx <= cx0 + 13; cx++) {
            for (int cz = cz0 - 13; cz <= cz0 + 13; cz++) {
                var c = level.getChunkSource().getChunk(cx, cz,
                        net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS, false);
                if (c == null) {
                    continue;
                }
                for (var en : c.getAllStarts().entrySet()) {
                    var start = en.getValue();
                    if (start == null || !start.isValid() || !reg.wrapAsHolder(en.getKey()).is(StructureTags.VILLAGE)) {
                        continue;
                    }
                    var mid = start.getBoundingBox().getCenter();
                    if (Math.hypot(mid.getX() - at.getX(), mid.getZ() - at.getZ()) < 200) {
                        var id = reg.getKey(en.getKey());
                        VillagesRebuilt.LOG.info("[villages_rebuilt] Charter blocked by {} at {}", id, mid.toShortString());
                        return "a village (" + (id == null ? "?" : id.getPath().replace('_', ' ')) + ", around "
                                + mid.getX() + ", " + mid.getZ() + ")";
                    }
                }
            }
        }
        return null;
    }

    /** Founding in name only, as ticked on the Settle Land screen, while the town square goes in. */
    private static final java.util.Map<UUID, Boolean> NAME_ONLY = new java.util.HashMap<>();

    /**
     * The village's founder, with the founder's perks (always an Advisor, a head start in regard, known to everyone as
     * the founder): not someone who founded it in name only.
     */
    static boolean founderOf(Settlement s, Player p) {
        return s != null && !s.nameOnly && s.founder != null && p.getUUID().toString().equals(s.founder);
    }

    /** Called by Builds once the town square is placed: the village exists from here on. */
    static Settlement add(ServerLevel level, BlockPos bell, ServerPlayer founder, String name, String style) {
        Settlement s = new Settlement();
        s.id = UUID.randomUUID().toString();
        s.dim = level.dimension().location().toString();
        s.name = name;
        s.founder = founder.getUUID().toString();
        s.founderName = founder.getName().getString();
        s.nameOnly = NAME_ONLY.getOrDefault(founder.getUUID(), false);
        s.style = style;
        s.x = bell.getX();
        s.y = bell.getY();
        s.z = bell.getZ();
        s.day = level.getDayTime() / 24000L;
        s.foundedAt = level.getGameTime();
        all().add(s);
        Crimes.clearBells();
        LifeState.save();
        return s;
    }

    private static final String[] FRONT = {"Ash", "Birch", "Bright", "Clear", "Elm", "Fair", "Glen", "Hazel", "Holly",
            "Lark", "Maple", "Mill", "Moss", "Oak", "Pine", "Rose", "Stone", "Thorn", "Willow", "Wren", "Amber", "Brook",
            "Fern", "Hearth", "Honey", "Meadow", "Raven", "Silver", "Summer", "Wheat"};
    private static final String[] BACK = {"ford", "haven", "stead", "wick", "dale", "field", "brook", "holm", "mere",
            "vale", "ton", "bury", "hollow", "moor", "croft", "fell", "worth", "ridge"};

    static String randomName() {
        return randomName(RNG);
    }

    /** A new village name, from this random source (seeded: the same name each time), not one already in use. */
    static String randomName(Random rng) {
        for (int i = 0; i < 20; i++) {
            String n = FRONT[rng.nextInt(FRONT.length)] + BACK[rng.nextInt(BACK.length)];
            String fn = n;
            if (all().stream().noneMatch(s -> s.name.equalsIgnoreCase(fn))
                    && Standing.names().values().stream().noneMatch(fn::equalsIgnoreCase)) {
                return n;
            }
        }
        return FRONT[rng.nextInt(FRONT.length)] + BACK[rng.nextInt(BACK.length)];
    }

    /** "Highverve founded Ashford 3 days ago" for a founded village; null for the world's own. */
    static String founding(ServerLevel level, BlockPos bell) {
        Settlement s = ofBell(level, bell);
        if (s == null) {
            return null;
        }
        long days = level.getDayTime() / 24000L - s.day;
        return s.founderName + " founded " + s.name + (days <= 0 ? " today" : days == 1 ? " yesterday"
                : " " + days + " days ago");
    }

    // ---------------------------------------------------------------- settlers

    /**
     * Every 10 s: a founded village with fewer than two villagers gets a settler a few minutes later, walking in from
     * the edge of town in daylight. A man if the one already there is a woman, and the other way round, so the two
     * can make a family.
     */
    static void tick(net.minecraft.server.MinecraftServer srv) {
        if (srv.getTickCount() % 200 != 0) {
            return;
        }
        worldWalls(srv);
        if (all().isEmpty()) {
            return;
        }
        for (Settlement s : all()) {
            ServerLevel level = null;
            for (ServerLevel l : srv.getAllLevels()) {
                if (l.dimension().location().toString().equals(s.dim)) {
                    level = l;
                }
            }
            BlockPos bell = new BlockPos(s.x, s.y, s.z);
            if (level == null || level.getNearestPlayer(s.x + 0.5, s.y, s.z + 0.5, 128, false) == null
                    || !level.hasChunkAt(bell)) {
                continue;
            }
            List<net.minecraft.world.entity.npc.Villager> folk = level.getEntitiesOfClass(
                    net.minecraft.world.entity.npc.Villager.class,
                    new net.minecraft.world.phys.AABB(bell).inflate(s.radius, 32, s.radius),
                    net.minecraft.world.entity.LivingEntity::isAlive);
            long now = level.getGameTime();
            founderBonus(s, folk);
            if (folk.size() >= 2) {
                s.settlerAt = 0;
                guard(level, s, bell, folk);
                arrive(level, s, bell, folk, now);
                Builds.palisade(level, s, bell, folk.size());
                continue;
            }
            if (s.settlerAt == 0) {
                s.settlerAt = now + 1200 + RNG.nextInt(1200); // one to two minutes, day or night
                LifeState.save();
                continue;
            }
            if (now < s.settlerAt) {
                continue;
            }
            if (settle(level, s, bell, folk)) {
                s.settlerAt = 0;
                s.settlers++;
                LifeState.save();
            }
        }
    }

    /**
     * A founded village keeps guards of its own: once it has three grown villagers, a jobless one takes up the sword
     * (always leaving two at home), one guard for every six villagers, up to three.
     */
    private static void guard(ServerLevel level, Settlement s, BlockPos bell,
            List<net.minecraft.world.entity.npc.Villager> folk) {
        var type = GuardCompat.type();
        if (type == null) {
            return;
        }
        int guards = level.getEntities(type, new net.minecraft.world.phys.AABB(bell).inflate(s.radius, 32, s.radius),
                net.minecraft.world.entity.Entity::isAlive).size();
        int want = Math.min(3, 1 + folk.size() / 6);
        List<net.minecraft.world.entity.npc.Villager> adults = folk.stream().filter(v -> !v.isBaby()).toList();
        if (guards >= want || folk.size() < 3) {
            return;
        }
        if (adults.size() < 3) {
            if (guards == 0) {
                arriveGuard(level, s, bell, type); // a young family: a guard comes to them from outside
            }
            return;
        }
        net.minecraft.world.entity.npc.Villager pick = null;
        for (var v : adults) {
            var prof = v.getVillagerData().getProfession();
            if ((prof == net.minecraft.world.entity.npc.VillagerProfession.NONE
                    || prof == net.minecraft.world.entity.npc.VillagerProfession.NITWIT)
                    && !Social.busy(v) && !v.isSleeping()) {
                pick = v;
                break;
            }
        }
        if (pick == null) {
            return;
        }
        var g = type.create(level);
        if (!(g instanceof net.minecraft.world.entity.Mob guard)) {
            return;
        }
        guard.moveTo(pick.getX(), pick.getY(), pick.getZ(), pick.getYRot(), pick.getXRot());
        guard.finalizeSpawn(level, level.getCurrentDifficultyAt(pick.blockPosition()),
                net.minecraft.world.entity.MobSpawnType.CONVERSION, null);
        if (pick.hasCustomName()) {
            guard.setCustomName(pick.getCustomName());
        }
        guard.setPersistenceRequired();
        if (!level.addFreshEntity(guard)) {
            return;
        }
        GuardCompat.stay(guard, bell); // patrols the village, around its bell
        String who = pick.getName().getString();
        pick.releasePoi(net.minecraft.world.entity.ai.memory.MemoryModuleType.HOME);
        pick.releasePoi(net.minecraft.world.entity.ai.memory.MemoryModuleType.JOB_SITE);
        pick.releasePoi(net.minecraft.world.entity.ai.memory.MemoryModuleType.POTENTIAL_JOB_SITE);
        pick.releasePoi(net.minecraft.world.entity.ai.memory.MemoryModuleType.MEETING_POINT);
        pick.discard();
        level.sendParticles(net.minecraft.core.particles.ParticleTypes.HAPPY_VILLAGER, guard.getX(), guard.getEyeY(),
                guard.getZ(), 8, 0.4, 0.4, 0.4, 0);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} became a guard of {}", who, s.name);
        for (ServerPlayer p : level.getEntitiesOfClass(ServerPlayer.class,
                new net.minecraft.world.phys.AABB(bell).inflate(160, 64, 160))) {
            p.sendSystemMessage(Msg.of(Msg.g(who) + " has taken up the sword as a guard of " + Msg.g(s.name) + "."));
        }
    }

    private static void arriveGuard(ServerLevel level, Settlement s, BlockPos bell,
            net.minecraft.world.entity.EntityType<?> type) {
        for (int i = 0; i < 20; i++) {
            double a = RNG.nextDouble() * Math.PI * 2;
            BlockPos col = new BlockPos(s.x + (int) (Math.cos(a) * 20), 0, s.z + (int) (Math.sin(a) * 20));
            if (!level.hasChunkAt(col)) {
                continue;
            }
            BlockPos feet = level.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, col);
            var below = level.getBlockState(feet.below());
            if (!below.getFluidState().isEmpty() || !below.isFaceSturdy(level, feet.below(), net.minecraft.core.Direction.UP)
                    || Math.abs(feet.getY() - s.y) > 16
                    || Builds.inside(level, feet) || Builds.inside(level, feet.below())
                    || below.is(net.minecraft.tags.BlockTags.LOGS) || below.is(net.minecraft.tags.BlockTags.LEAVES)) {
                continue;
            }
            var g = type.create(level);
            if (!(g instanceof net.minecraft.world.entity.Mob guard)) {
                return;
            }
            guard.moveTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, RNG.nextFloat() * 360f, 0f);
            guard.finalizeSpawn(level, level.getCurrentDifficultyAt(feet), net.minecraft.world.entity.MobSpawnType.EVENT, null);
            String name = Gender.randomName(RNG.nextBoolean() ? "f" : "m", RNG);
            if (name != null) {
                guard.setCustomName(Component.literal(name));
            }
            guard.setPersistenceRequired();
            if (!level.addFreshEntity(guard)) {
                return;
            }
            GuardCompat.stay(guard, bell); // patrols the village, around its bell
            guard.getNavigation().moveTo(bell.getX() + 0.5, bell.getY(), bell.getZ() + 0.5, 0.6);
            String who = guard.getName().getString();
            VillagesRebuilt.LOG.info("[villages_rebuilt] Guard {} came to {}", who, s.name);
            for (ServerPlayer p : level.getEntitiesOfClass(ServerPlayer.class,
                    new net.minecraft.world.phys.AABB(bell).inflate(160, 64, 160))) {
                p.sendSystemMessage(Msg.of("A guard, " + Msg.g(who) + ", has come to watch over " + Msg.g(s.name) + "."));
            }
            return;
        }
    }

    /**
     * Now and then a newcomer hears of the village and moves in: only when there's a spare bed, about every couple
     * of days (sooner when a player nearby is well regarded there), in daytime and fair weather.
     */
    private static void arrive(ServerLevel level, Settlement s, BlockPos bell,
            List<net.minecraft.world.entity.npc.Villager> folk, long now) {
        LifeSettings cfg = LifeSettings.get();
        long beds = level.getPoiManager().getCountInRange(h -> h.is(net.minecraft.world.entity.ai.village.poi.PoiTypes.HOME),
                bell, s.radius, net.minecraft.world.entity.ai.village.poi.PoiManager.Occupancy.ANY);
        if (cfg.foundedArrivalDays <= 0 || folk.size() >= cfg.foundedMaxVillagers || beds <= folk.size()) {
            if (s.arriveAt != 0) {
                s.arriveAt = 0;
                LifeState.save();
            }
            return;
        }
        if (s.arriveAt == 0) {
            long gap = cfg.foundedArrivalDays * 24000L * (75 + RNG.nextInt(51)) / 100; // 0.75 to 1.25 of it
            gap = Math.round(gap * (1 + 1.5 * Threats.danger(level, bell))); // word of the deaths gets around too
            Player p = level.getNearestPlayer(s.x + 0.5, s.y, s.z + 0.5, 128, false);
            if (p != null && Crimes.villageRegard(level, bell, p) >= 50) {
                gap = gap * 2 / 3; // word of a good friend of the village gets around
            }
            s.arriveAt = now + gap;
            LifeState.save();
            return;
        }
        long tod = level.getDayTime() % 24000L;
        if (now < s.arriveAt || tod < 1000 || tod > 9000 || Builds.rainingAt(level, bell)) {
            return;
        }
        if (settle(level, s, bell, folk)) {
            s.arriveAt = 0;
            s.settlers++;
            LifeState.save();
        }
    }

    private static final String FOUNDER_BONUS = "village_life_founder_bonus";

    /** Everyone living in a founded village thinks a little better of its founder (+5), once. */
    private static void founderBonus(Settlement s, List<net.minecraft.world.entity.npc.Villager> folk) {
        if (s.founder == null || s.nameOnly) {
            return; // founded in name only: no head start
        }
        UUID f = UUID.fromString(s.founder);
        for (var v : folk) {
            if (!v.getPersistentData().getBoolean(FOUNDER_BONUS)) {
                v.getPersistentData().putBoolean(FOUNDER_BONUS, true);
                Regard.set(v, f, Regard.own(v, f) + 5);
            }
        }
    }

    private static final java.util.regex.Pattern BUILD_TALK = java.util.regex.Pattern.compile(
            "\\b(build\\w*|construct\\w*|workshop\\w*|farm\\w*|house\\w*|home|homes|advisor|smith\\w*|forge"
                    + "|church|temple|library|stable|need|needs)\\b");

    /** The player's title here, for the AI: founder and Advisor, and (to the elder) what they may ask for. */
    static String titleStatus(Mob mob, Player p, String topic) {
        if (!(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell == null || !Roles.can(level, bell, p, Roles.PLANNER)) {
            return "";
        }
        String you = p.getName().getString();
        Settlement s = ofBell(level, bell);
        StringBuilder sb = new StringBuilder();
        if (founderOf(s, p)) {
            sb.append(you).append(" founded ").append(s.name).append(" with a Village Charter, and is its Advisor;")
                    .append(" everyone here knows it and is glad of it. ");
        } else {
            sb.append(you).append(" is an Advisor of ").append(Standing.placeName(level, bell))
                    .append(", honored for their great standing here. ");
        }
        sb.append("Address them as \"Advisor ").append(you).append("\".");
        if (Elder.elderOf(mob) != null && (topic == null || BUILD_TALK.matcher(topic).find())) {
            Builds.Wish w = LifeState.data.wishes.get(Builds.vkey(level, bell));
            if (w != null) {
                sb.append(" At ").append(w.byName).append("'s request the village will build ").append(w.what)
                        .append(" next; one request at a time.");
            } else {
                sb.append(" As Advisor they may ask you to have the village build something: ")
                        .append(String.join(", ", Builds.wishable(level, bell)))
                        .append(". When they ask for one of these, agree and add [BUILD:<what>].");
            }
        }
        return sb.toString();
    }

    /** [BUILD:what]: the elder has the village build what an Advisor asked for, next. */
    static String build(Mob mob, ServerPlayer p, String what) {
        if (!(mob.level() instanceof ServerLevel level)) {
            return "cannot";
        }
        if (Elder.elderOf(mob) == null) {
            return "not_elder";
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell == null) {
            return "cannot";
        }
        if (!Roles.can(level, bell, p, Roles.PLANNER)) {
            return "low_standing";
        }
        String why = Builds.wish(level, bell, p, what == null ? "" : what);
        if (why == null) {
            Builds.Wish w = LifeState.data.wishes.get(Builds.vkey(level, bell));
            p.sendSystemMessage(Msg.of(Msg.g(mob.getName().getString()) + " will have the village build "
                    + (w == null ? "it" : Msg.g(w.what)) + " next."));
        }
        return why;
    }

    private static boolean settle(ServerLevel level, Settlement s, BlockPos bell,
            List<net.minecraft.world.entity.npc.Villager> folk) {
        int f = 0, m = 0;
        for (var v : folk) {
            String g = Gender.of(v);
            if ("f".equals(g)) {
                f++;
            } else if ("m".equals(g)) {
                m++;
            }
        }
        String want = f < m ? "f" : m < f ? "m" : RNG.nextBoolean() ? "f" : "m"; // evens the village out
        BlockPos at = null;
        for (int i = 0; i < 30 && at == null; i++) {
            double a = RNG.nextDouble() * Math.PI * 2;
            int dist = i < 20 ? 30 + RNG.nextInt(10) : 12 + RNG.nextInt(8);
            BlockPos col = new BlockPos(s.x + (int) (Math.cos(a) * dist), 0, s.z + (int) (Math.sin(a) * dist));
            if (!level.hasChunkAt(col)) {
                continue;
            }
            BlockPos feet = level.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, col);
            var below = level.getBlockState(feet.below());
            if (below.getFluidState().isEmpty() && below.isFaceSturdy(level, feet.below(), net.minecraft.core.Direction.UP)
                    && level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                    && level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()
                    && Math.abs(feet.getY() - s.y) < 24
                    && !Builds.inside(level, feet) && !Builds.inside(level, feet.below()) // never on a roof
                    && !below.is(net.minecraft.tags.BlockTags.LOGS) && !below.is(net.minecraft.tags.BlockTags.LEAVES)) {
                at = feet;
            }
        }
        if (at == null) {
            return false;
        }
        net.minecraft.world.entity.npc.Villager v = net.minecraft.world.entity.EntityType.VILLAGER.create(level);
        if (v == null) {
            return false;
        }
        v.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, RNG.nextFloat() * 360f, 0f);
        v.finalizeSpawn(level, level.getCurrentDifficultyAt(at), net.minecraft.world.entity.MobSpawnType.EVENT, null);
        v.setVillagerData(v.getVillagerData().setType(
                net.minecraft.world.entity.npc.VillagerType.byBiome(level.getBiome(at))));
        String name = Gender.randomName(want, RNG);
        if (name != null) {
            v.setCustomName(Component.literal(name));
        }
        if (!level.addFreshEntity(v)) {
            return false;
        }
        v.getBrain().setMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET,
                new net.minecraft.world.entity.ai.memory.WalkTarget(bell, 0.5f, 3));
        String who = v.getName().getString();
        VillagesRebuilt.LOG.info("[villages_rebuilt] Settler {} arrived in {} at {}", who, s.name, at.toShortString());
        Treasury.add(level, bell, LifeSettings.get().treasuryMigrationFee, "migration fee from " + who, false);
        for (ServerPlayer p : level.getEntitiesOfClass(ServerPlayer.class,
                new net.minecraft.world.phys.AABB(bell).inflate(160, 64, 160))) {
            p.sendSystemMessage(Msg.of((folk.size() < 2 ? "A settler, " : "A newcomer, ") + Msg.g(who)
                    + ", has arrived in " + Msg.g(s.name) + "."));
        }
        return true;
    }

    // ---------------------------------------------------------------- buying one

    /** The wandering trader sometimes has one, at a premium. */
    static void onWandererTrades(WandererTradesEvent e) {
        e.getRareTrades().add((trader, random) -> new MerchantOffer(new ItemCost(Items.EMERALD, 64), charter(), 1, 30,
                0.05f));
    }

    /**
     * The elder's trades: a charter, for whoever opens them while the village trusts them enough (charterStanding).
     * Put back each time the trades are opened, so it follows the standing of the one looking.
     */
    static void offerCharter(ServerLevel level, net.minecraft.world.entity.npc.Villager elder, Player p) {
        var offers = elder.getOffers();
        offers.removeIf(o -> isCharter(o.getResult()));
        BlockPos bell = Crimes.bell(level, elder.blockPosition(), 64);
        if (!LifeSettings.get().charters || bell == null || !trusted(level, Crimes.main(level, bell), p)) {
            return;
        }
        int price = Math.max(1, LifeSettings.get().charterPrice);
        offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, Math.min(64, price)),
                price > 64 ? java.util.Optional.of(new ItemCost(Items.EMERALD, price - 64)) : java.util.Optional.empty(),
                charter(), 0, 1, 10, 0.05f));
    }

    private static final java.util.regex.Pattern CHARTER_TALK =java.util.regex.Pattern.compile(
            "\\b(charter\\w*|found|founding|founded|settle|settlement|settlers|new village|own village|start a village"
                    + "|my own town|new town)\\b");

    private static boolean trusted(ServerLevel level, BlockPos bell, Player p) {
        return Crimes.villageRegard(level, bell, p) >= LifeSettings.get().charterStanding;
    }

    /** [CHARTER] from the elder. Null, or: cannot, not_elder, low_standing. */
    static String charter(Mob mob, ServerPlayer p) {
        if (!LifeSettings.get().charters || !(mob.level() instanceof ServerLevel level)) {
            return "cannot";
        }
        if (Elder.elderOf(mob) == null) {
            return "not_elder";
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell == null) {
            bell = mob.blockPosition();
        }
        if (!trusted(level, bell, p)) {
            return "low_standing";
        }
        Order o = LifeState.data.charterOrders.get(p.getUUID().toString());
        if (o != null) {
            return null; // already ordered: nothing new
        }
        o = new Order();
        o.player = p.getUUID().toString();
        o.elder = mob.getName().getString();
        o.place = Standing.placeName(level, bell);
        o.price = LifeSettings.get().charterPrice;
        o.bx = bell.getX();
        o.by = bell.getY();
        o.bz = bell.getZ();
        LifeState.data.charterOrders.put(o.player, o);
        LifeState.save();
        p.sendSystemMessage(Msg.of("A " + Msg.g("Village Charter") + " for " + Msg.g(o.price + " emeralds") + ". "
                + Msg.hint("Pay " + o.elder + " by sneaking and handing over emeralds.")));
        return null;
    }

    /** Paying the elder for a charter (sneak + emeralds). True when taken. */
    static boolean pay(Mob mob, ServerPlayer p, ItemStack held) {
        Order o = LifeState.data.charterOrders.get(p.getUUID().toString());
        if (o == null || !held.is(Items.EMERALD) || Elder.elderOf(mob) == null
                || mob.blockPosition().distSqr(new BlockPos(o.bx, o.by, o.bz)) > 96 * 96) {
            return false;
        }
        int use = Math.min(held.getCount(), o.price - o.paid);
        held.shrink(use);
        o.paid += use;
        if (mob.level() instanceof ServerLevel sl) {
            Treasury.addNear(sl, mob.blockPosition(), use, "paid toward a Village Charter", false);
        }
        mob.playSound(SoundEvents.VILLAGER_YES, 1f, 0.9f);
        if (o.paid >= o.price) {
            LifeState.data.charterOrders.remove(o.player);
            BehaviorUtils.throwItem(mob, charter(), p.position());
            VillagesRebuiltApi.fire(mob, p, "charter_paid", "");
            p.sendSystemMessage(Msg.of(Msg.g(o.elder) + " hands you a " + Msg.g("Village Charter") + "."));
        } else {
            VillagesRebuiltApi.fire(mob, p, "charter_part", String.valueOf(o.price - o.paid));
        }
        LifeState.save();
        return true;
    }

    /** For the AI: what the elder can do about charters, only when the talk is about one (or one is on order). */
    static String status(Mob mob, Player p, String topic) {
        if (!LifeSettings.get().charters || !(mob.level() instanceof ServerLevel level) || Elder.elderOf(mob) == null) {
            return "";
        }
        String you = p.getName().getString();
        Order o = LifeState.data.charterOrders.get(p.getUUID().toString());
        if (o != null) {
            return you + " has ordered a Village Charter from you: " + o.paid + " of " + o.price + " emeralds paid; you"
                    + " hand it over once it's paid in full.";
        }
        if (topic != null && !CHARTER_TALK.matcher(topic).find()) {
            return "";
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell == null) {
            return "";
        }
        if (!trusted(level, bell, p)) {
            return "You keep the village's charters, which let someone found a new village of their own, but you only"
                    + " give one to someone the village trusts deeply, and " + you + " isn't there yet.";
        }
        return "You keep the village's charters: a Village Charter lets someone found a new village of their own,"
                + " far from here. The village trusts " + you + " enough to sell them one for exactly "
                + LifeSettings.get().charterPrice + " emeralds; if they want it, take the order right away with"
                + " [CHARTER], and they pay you afterwards.";
    }
}
