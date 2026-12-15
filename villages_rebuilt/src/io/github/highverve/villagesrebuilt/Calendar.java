package io.github.highverve.villagesrebuilt;

import it.unimi.dsi.fastutil.ints.IntList;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.entity.player.PlayerContainerEvent;
import net.neoforged.neoforge.event.level.BlockEvent;

/**
 * The village calendar follows the moon (one phase per day, named for the night to come):
 * full moon Market Day, last quarter Harvest Day, new moon Remembrance Day, first quarter Sowing Day, and every
 * second waxing crescent Founders' Day. The gatherings (Founders', Remembrance) run through {@link Events}.
 */
final class Calendar {
    static final String MARKET = "market", HARVEST = "harvest", REMEMBRANCE = "remembrance", SOWING = "sowing",
            FOUNDERS = "founders", TRIAL = "trial";
    private static final Random RNG = new Random();
    private static final String[] FOUNDERS_NAMES = {"Aldric", "Brannoc", "Edda", "Hilde", "Osric", "Maren", "Torvald",
            "Wenna", "Gareth", "Isolde", "Corwin", "Elspeth", "Bertram", "Rowena", "Anselm", "Gisela"};

    static final class Memorial {
        String dim;
        int x, y, z;
        String name;
        long day;
    }

    private static final Set<String> TOLD = new HashSet<>();
    private static final Set<String> TRADERS = new HashSet<>();
    private static final Map<String, int[]> GIFTS = new HashMap<>(); // player|bell|day -> {given, lastTick}
    private static final Map<String, int[]> SOWN = new HashMap<>(); // player|bell|day -> {planted, rewards}
    private static final Map<String, Long> CLOSED_SAID = new HashMap<>();

    private Calendar() {
    }

    static void clear() {
        TOLD.clear();
        TRADERS.clear();
        GIFTS.clear();
        SOWN.clear();
        CLOSED_SAID.clear();
    }

    /** What kind of day this is (by day number), or null for an ordinary day. */
    static String kind(long day) {
        return switch ((int) (day % 8)) {
            case 0 -> MARKET;
            case 2 -> HARVEST;
            case 4 -> (day / 8) % 2 == 0 ? TRIAL : REMEMBRANCE; // the new moon: the two take turns
            case 5 -> (day / 8) % 2 == 0 ? FOUNDERS : null;
            case 6 -> SOWING;
            default -> null;
        };
    }

    static String name(String kind) {
        return switch (kind) {
            case MARKET -> "Market Day";
            case HARVEST -> "Harvest Day";
            case REMEMBRANCE -> "Remembrance Day";
            case SOWING -> "Sowing Day";
            case FOUNDERS -> "Founders' Day";
            case TRIAL -> "Trial Day";
            default -> kind;
        };
    }

    /** What happens on that kind of day, in a line. */
    static String about(String kind) {
        return switch (kind) {
            case MARKET -> "A wandering trader visits, and prices are lower";
            case HARVEST -> "The village shares its harvest";
            case SOWING -> "Everyone helps plant the fields";
            case REMEMBRANCE -> "A quiet day to remember the dead · shops close in the afternoon · no votes";
            case FOUNDERS -> "The founding story at midday, fireworks at sunset · no votes";
            case TRIAL -> "At midday the village gathers at the jail and its prisoners are put to death";
            default -> "";
        };
    }

    static long day(ServerLevel level) {
        return level.getDayTime() / 24000L;
    }

    static String today(ServerLevel level) {
        return LifeSettings.get().calendar && level.dimensionType().hasSkyLight() ? kind(day(level)) : null;
    }

    /** "Aldric founded Arcanholm about 140 years ago", the same every time for a village. */
    static String founding(ServerLevel level, BlockPos bell) {
        String own = Settlements.founding(level, bell);
        if (own != null) {
            return own;
        }
        Random r = new Random(bell.asLong() ^ level.dimension().location().hashCode());
        return FOUNDERS_NAMES[r.nextInt(FOUNDERS_NAMES.length)] + " founded " + Standing.placeName(level, bell)
                + " about " + (60 + r.nextInt(25) * 10) + " years ago";
    }

    static void recordDeath(ServerLevel level, BlockPos bell, String name) {
        Memorial m = new Memorial();
        m.dim = level.dimension().location().toString();
        m.x = bell.getX();
        m.y = bell.getY();
        m.z = bell.getZ();
        m.name = name;
        m.day = day(level);
        List<Memorial> all = LifeState.data.memorial;
        all.add(m);
        List<Memorial> here = remembered(level, bell);
        if (here.size() > 12) {
            all.remove(here.get(0));
        }
        LifeState.save();
    }

    /** Someone from this village who died in the last few days (most recent), or null. */
    static String recentLoss(ServerLevel level, BlockPos bell, int days) {
        long today = day(level);
        String name = null;
        for (Memorial m : remembered(level, bell)) {
            if (today - m.day <= days) {
                name = m.name;
            }
        }
        return name;
    }

    private static List<Memorial> remembered(ServerLevel level, BlockPos bell) {
        String dim = level.dimension().location().toString();
        List<Memorial> out = new ArrayList<>();
        for (Memorial m : LifeState.data.memorial) {
            if (m.dim.equals(dim) && bell.distSqr(new BlockPos(m.x, m.y, m.z)) < 72 * 72) {
                out.add(m);
            }
        }
        return out;
    }

    // ---- ticking

    static void tick(MinecraftServer srv) {
        if (!LifeSettings.get().calendar || srv.getTickCount() % 20 != 0) {
            return;
        }
        Set<String> bellsDone = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            String kind = today(level);
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 64);
            if (bell == null || !level.dimensionType().hasSkyLight()) {
                continue;
            }
            long day = day(level), tod = level.getDayTime() % 24000L;
            String place = Standing.placeName(level, bell);
            String bk = level.dimension().location() + "|" + bell.toShortString();
            // gatherings, scheduled a day ahead
            for (long d = day; d <= day + 1; d++) {
                String k = kind(d);
                if ((FOUNDERS.equals(k) || REMEMBRANCE.equals(k)) && (d > day || tod < 6000)) {
                    Events.calendar(level, bell, k, d);
                }
            }
            if (kind == null) {
                continue;
            }
            String toldKey = p.getUUID() + "|" + bk + "|" + day;
            if (tod < 12000 && TOLD.add(toldKey)) {
                String msg = switch (kind) {
                    case MARKET -> "**It's [[Market Day]]** in " + Msg.g(place) + ": "
                            + (TRADERS.contains(bk + "|" + day) ? "a wandering trader came by this morning."
                            : tod < 1000 ? "a wandering trader arrives at 7am." : tod < 6000 ? "a wandering trader arrives soon." : "")
                            + (tod < 6000 || TRADERS.contains(bk + "|" + day) ? " " : "") + "Prices are a little lower.";
                    case HARVEST -> "**It's [[Harvest Day]]** in " + Msg.g(place) + ": the villagers are sharing their harvest.";
                    case SOWING -> "**It's [[Sowing Day]]** in " + Msg.g(place) + ": the farmers would welcome help planting.";
                    case TRIAL -> Jails.prisoners(level, bell).isEmpty() ? null
                            : "**It's [[Trial Day]]** in " + Msg.g(place) + ": at midday the prisoners in the jail are put to death.";
                    default -> null; // gatherings announce themselves
                };
                if (msg != null) {
                    p.sendSystemMessage(Msg.of(msg));
                }
            }
            boolean firstForBell = bellsDone.add(bk);
            switch (kind) {
                case MARKET -> {
                    if (firstForBell && tod >= 1000 && tod < 6000) {
                        trader(level, bell, bk + "|" + day, place);
                    }
                }
                case HARVEST -> {
                    if (tod >= 1000 && tod < 11000) {
                        harvestGift(level, bell, p, bk + "|" + day);
                    }
                }
                case FOUNDERS -> {
                    if (firstForBell && tod >= 11900 && tod < 13300 && LifeSettings.get().fireworks
                            && RNG.nextInt(2) == 0) {
                        firework(level, bell);
                    }
                }
                default -> {
                }
            }
        }
        if (TOLD.size() > 500) {
            TOLD.clear();
        }
        if (GIFTS.size() > 500) {
            GIFTS.clear();
            SOWN.clear();
        }
    }

    private static void trader(ServerLevel level, BlockPos bell, String key, String place) {
        if (!LifeSettings.get().marketTrader || TRADERS.contains(key)) {
            return;
        }
        TRADERS.add(key);
        if (!level.getEntitiesOfClass(WanderingTrader.class, new AABB(bell).inflate(64, 24, 64)).isEmpty()) {
            return;
        }
        for (int tries = 0; tries < 10; tries++) {
            BlockPos at = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    bell.offset(RNG.nextInt(13) - 6, 0, RNG.nextInt(13) - 6));
            if (Math.abs(at.getY() - bell.getY()) > 4 || !level.getBlockState(at.below()).isSolid()) {
                continue;
            }
            WanderingTrader t = EntityType.WANDERING_TRADER.spawn(level, at, MobSpawnType.EVENT);
            if (t != null) {
                t.setDespawnDelay((int) Math.max(6000, 13000 - level.getDayTime() % 24000L));
                t.setWanderTarget(bell);
                VillagesRebuilt.LOG.info("[villages_rebuilt] Market Day: a wandering trader came to {}", place);
                int folk = level.getEntitiesOfClass(net.minecraft.world.entity.npc.Villager.class,
                        new AABB(bell).inflate(64, 24, 64), net.minecraft.world.entity.LivingEntity::isAlive).size();
                Treasury.add(level, bell, LifeSettings.get().treasuryMarketBase + folk * LifeSettings.get().treasuryMarketPerVillager,
                        "Market Day toll from the wandering trader", false);
                TraderSets.Set_ set = TraderSets.of(t);
                String who = t.hasCustomName() ? Msg.g(t.getName().getString()) : "A wandering trader";
                String goods = set == null ? "" : ", with goods from " + Msg.g(set.name.startsWith("The ") ? set.name : "the " + set.name);
                for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(96, 48, 96))) {
                    pl.sendSystemMessage(Msg.of(who + " has arrived in " + Msg.g(place) + " for [[Market Day]]" + goods + "."));
                }
            }
            return;
        }
    }

    private static final ItemStack[] HARVEST_FOOD = {new ItemStack(Items.BREAD, 2), new ItemStack(Items.BAKED_POTATO, 3),
            new ItemStack(Items.APPLE, 2), new ItemStack(Items.CARROT, 4), new ItemStack(Items.PUMPKIN_PIE),
            new ItemStack(Items.BEETROOT_SOUP), new ItemStack(Items.MELON_SLICE, 4)};

    private static void harvestGift(ServerLevel level, BlockPos bell, ServerPlayer p, String key) {
        int[] g = GIFTS.computeIfAbsent(p.getUUID() + "|" + key, k -> new int[] {0, 0});
        int now = level.getServer().getTickCount();
        if (g[0] >= 2 || now - g[1] < 2400 || RNG.nextInt(8) != 0) {
            return;
        }
        Villager giver = null;
        for (Villager v : level.getEntitiesOfClass(Villager.class, p.getBoundingBox().inflate(10, 4, 10),
                v -> v.isAlive() && !v.isBaby() && !v.isSleeping() && !v.isTrading() && v.hasLineOfSight(p)
                        && Regard.get(v, p) >= 0 && !Regard.hostile(v, p))) {
            boolean farmer = v.getVillagerData().getProfession() == VillagerProfession.FARMER;
            if (giver == null || farmer && giver.getVillagerData().getProfession() != VillagerProfession.FARMER
                    || v.distanceToSqr(p) < giver.distanceToSqr(p)) {
                giver = v;
            }
        }
        if (giver == null) {
            return;
        }
        g[0]++;
        g[1] = now;
        ItemStack food = HARVEST_FOOD[RNG.nextInt(HARVEST_FOOD.length)].copy();
        BehaviorUtils.throwItem(giver, food, p.position());
        VillagesRebuiltApi.fire(giver, p, "harvest_gift", (food.getCount() > 1 ? food.getCount() + " " : "some ")
                + food.getHoverName().getString());
    }

    static void firework(ServerLevel level, BlockPos bell) {
        DyeColor[] dyes = DyeColor.values();
        FireworkExplosion.Shape[] shapes = FireworkExplosion.Shape.values();
        FireworkExplosion boom = new FireworkExplosion(shapes[RNG.nextInt(shapes.length)],
                IntList.of(dyes[RNG.nextInt(dyes.length)].getFireworkColor(), dyes[RNG.nextInt(dyes.length)].getFireworkColor()),
                IntList.of(dyes[RNG.nextInt(dyes.length)].getFireworkColor()), RNG.nextBoolean(), RNG.nextBoolean());
        ItemStack rocket = new ItemStack(Items.FIREWORK_ROCKET);
        rocket.set(DataComponents.FIREWORKS, new Fireworks(1 + RNG.nextInt(2), List.of(boom)));
        BlockPos at = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING,
                bell.offset(RNG.nextInt(17) - 8, 0, RNG.nextInt(17) - 8));
        FireworkRocketEntity fr = new FireworkRocketEntity(level, at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5, rocket);
        level.addFreshEntity(fr);
        Crowd.launched(level, bell, fr);
        if (RNG.nextInt(3) > 0) {
            confetti(level, bell);
        }
    }

    /**
     * With Supplementaries: a villager in the square pops a confetti popper into the air (its sound, and a burst of its
     * confetti; no litter left on the ground).
     */
    private static void confetti(ServerLevel level, BlockPos bell) {
        var type = net.minecraft.core.registries.BuiltInRegistries.PARTICLE_TYPE.get(
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("supplementaries", "confetti"));
        if (!(type instanceof net.minecraft.core.particles.SimpleParticleType conf)) {
            return; // no Supplementaries
        }
        List<net.minecraft.world.entity.npc.Villager> here = level.getEntitiesOfClass(net.minecraft.world.entity.npc.Villager.class,
                new net.minecraft.world.phys.AABB(bell).inflate(16, 6, 16), v -> v.isAlive() && !v.isSleeping());
        if (here.isEmpty()) {
            return;
        }
        var v = here.get(RNG.nextInt(here.size()));
        double x = v.getX(), y = v.getEyeY() + 0.4, z = v.getZ();
        var sound = net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.get(
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("supplementaries", "item.confetti_popper"));
        level.playSound(null, x, y, z, sound != null ? sound : net.minecraft.sounds.SoundEvents.FIREWORK_ROCKET_BLAST,
                net.minecraft.sounds.SoundSource.NEUTRAL, 1f, 0.9f + RNG.nextFloat() * 0.2f);
        for (int i = 0; i < 40; i++) { // count 0: each one flies off with its own speed, up and out
            level.sendParticles(conf, x, y, z, 0, (RNG.nextDouble() - 0.5) * 0.5, 0.4 + RNG.nextDouble() * 0.5,
                    (RNG.nextDouble() - 0.5) * 0.5, 1.0);
        }
    }

    // ---- events

    /** Market Day discounts; on Remembrance Day afternoons the shops are closed. */
    static void onOpen(PlayerContainerEvent.Open e) {
        if (!(e.getContainer() instanceof MerchantMenu) || !(e.getEntity() instanceof ServerPlayer p)) {
            return;
        }
        ServerLevel level = p.serverLevel();
        String kind = today(level);
        AbstractVillager trader = null;
        for (AbstractVillager v : level.getEntitiesOfClass(AbstractVillager.class, p.getBoundingBox().inflate(10),
                v -> v.getTradingPlayer() == p)) {
            trader = v;
        }
        if (!(trader instanceof Villager v)) {
            return;
        }
        int pct = LifeSettings.get().recordSurcharge ? Crimes.surcharge(level, v.blockPosition(), p) : 0;
        if (pct > 0) {
            for (MerchantOffer o : v.getOffers()) {
                o.addToSpecialPriceDiff(Math.max(1, o.getBaseCostA().getCount() * pct / 100));
            }
        }
        Laws.priceUp(level, v);
        Omens.heroPrices(p, v);
        Omens.fortune(p, v);
        if (kind == null) {
            return;
        }
        if (kind.equals(MARKET)) {
            for (MerchantOffer o : v.getOffers()) {
                o.addToSpecialPriceDiff(-Math.max(1, o.getBaseCostA().getCount() / 5));
            }
        } else if (kind.equals(REMEMBRANCE) && level.getDayTime() % 24000L >= 9000) {
            p.closeContainer();
            Long last = CLOSED_SAID.get(v.getUUID().toString());
            if (last == null || level.getGameTime() - last > 600) {
                CLOSED_SAID.put(v.getUUID().toString(), level.getGameTime());
                VillagesRebuiltApi.fire(v, p, "closed_remembrance", "");
            }
        }
    }

    /** Sowing Day: planting crops in the village earns the farmers' thanks. */
    static void onPlace(BlockEvent.EntityPlaceEvent e) {
        if (e.isCanceled() || !(e.getEntity() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)
                || !SOWING.equals(today(level)) || !e.getPlacedBlock().is(BlockTags.CROPS)) {
            return;
        }
        BlockPos bell = Crimes.bell(level, e.getPos(), 64);
        if (bell == null) {
            return;
        }
        int[] s = SOWN.computeIfAbsent(p.getUUID() + "|" + level.dimension().location() + "|" + bell.toShortString()
                + "|" + day(level), k -> new int[] {0, 0});
        s[0]++;
        if ((s[0] - 1) % 4 != 0 || s[1] >= 3) { // the first crop counts at once, then every fourth
            return;
        }
        s[1]++;
        Mob thanker = null;
        List<Villager> farmers = level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(64, 24, 64),
                Membership.mine(level, bell, v -> v.isAlive() && v.getVillagerData().getProfession() == VillagerProfession.FARMER));
        boolean none = farmers.isEmpty();
        if (none) { // no farmers here: the whole village is glad of the help
            farmers = level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(64, 24, 64),
                    Membership.mine(level, bell, v -> v.isAlive() && !v.isBaby()));
        }
        Standing.add(level, bell, p.getUUID(), 1); // the village's festival: standing in full
        for (Villager v : farmers) {
            Regard.adjustRegardOnly(v, p, 1);
            if (!v.isSleeping() && (thanker == null || v.distanceToSqr(p) < thanker.distanceToSqr(p))) {
                thanker = v;
            }
        }
        // a word each time it counts, so the help is seen
        String who = (none ? "The folk of " : "The farmers of ") + Msg.g(Standing.placeName(level, bell));
        Works.say(p, "[[Sowing Day]]: " + who + (s[1] == 3 ? " thank you for all your planting today." : " are glad of your help planting.")
                + " (Regard +1" + (s[1] == 3 ? ", the most planting earns in a day)" : ")"), ChatFormatting.GREEN);
        if (s[1] == 1 && thanker != null && thanker.distanceToSqr(p) < 32 * 32) {
            VillagesRebuiltApi.fire(thanker, p, "sowing_thanks", "");
        }
    }

    // ---- what villagers know, and Jade

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().calendar || !(mob instanceof AbstractVillager) || !(mob.level() instanceof ServerLevel level)
                || !level.dimensionType().hasSkyLight()) {
            return "";
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        List<String> out = new ArrayList<>();
        if (bell != null) {
            out.add("Local history: " + founding(level, bell) + ".");
        }
        long day = day(level);
        String kind = kind(day);
        if (kind != null) {
            out.add(switch (kind) {
                case MARKET -> "Today is Market Day (full moon): a wandering trader visits, and the village gives small"
                        + " discounts on trades.";
                case HARVEST -> "Today is Harvest Day: the village shares its harvest, handing food to friends.";
                case SOWING -> "Today is Sowing Day: everyone helps plant the fields, and you're grateful to anyone who helps.";
                case FOUNDERS -> "Today is Founders' Day, the village's big celebration: the elder tells the founding story"
                        + " at the bell at midday, there are treats and games for the children, and fireworks at sunset.";
                case TRIAL -> "Today is Trial Day (new moon): at midday the village gathers at the jail, and the monsters the"
                        + " guards caught are put to death one by one. Justice for the ones they hurt.";
                default -> {
                    String s = "Today is Remembrance Day (new moon): a quiet day to remember those who've died";
                    if (bell != null) {
                        List<String> names = new ArrayList<>();
                        for (Memorial m : remembered(level, bell)) {
                            names.add(m.name);
                        }
                        if (!names.isEmpty()) {
                            s += ", like " + String.join(", ", names.subList(Math.max(0, names.size() - 5), names.size()));
                        }
                    }
                    yield s + ". Shops close in the afternoon.";
                }
            });
        }
        String next = kind(day + 1);
        if (next != null) {
            out.add("Tomorrow is " + name(next) + ".");
        }
        return String.join(" ", out);
    }

    /** Bell tooltip: "Today: Market Day" or "Tomorrow: Founders' Day". */
    static String jade(ServerLevel level) {
        if (!LifeSettings.get().calendar || !level.dimensionType().hasSkyLight()) {
            return null;
        }
        long day = day(level);
        String k = kind(day);
        if (k != null) {
            return "Today: " + name(k);
        }
        k = kind(day + 1);
        return k != null ? "Tomorrow: " + name(k) : null;
    }
}
