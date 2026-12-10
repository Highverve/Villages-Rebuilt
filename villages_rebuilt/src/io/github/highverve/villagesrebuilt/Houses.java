package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * The house market, through the elder. Houses no villager has slept in for a while are for sale (the village's own
 * old houses and the new ones it built); a house you own (bought, or commissioned) can be sold back for 60% of its
 * price, up to 90% with good Standing. A sold house goes back to the village: its beds are free for villagers again.
 * And once per village, reaching 70 Standing earns a builder's stake for a house of the village's choosing.
 */
final class Houses {
    /** A house a player owns. */
    static final class Deed {
        String dim, owner, size, place, build = "";
        int bx, by, bz, x0, y0, z0, x1, y1, z1;
        List<int[]> beds = new ArrayList<>();
        long since;
    }

    /** The Standing reward, per player and village: owed (not yet handed over), given (stake in hand), used. */
    static final class Reward {
        String size, state = "owed", place;
        int bx, by, bz;
    }

    /** A house in a village (not necessarily for sale). */
    record House(String key, BoundingBox box, List<BlockPos> beds, String size, String build) {
    }

    private static final Random RNG = new Random();

    private Houses() {
    }

    /**
     * An Advisor of this village: its founder, or someone honored with the house reward (rewardStanding) who
     * hasn't fallen out of favor since (Standing 50+). Advisors are greeted by the title and may ask for buildings.
     */
    static boolean advisor(ServerLevel level, BlockPos bell, net.minecraft.world.entity.player.Player p) {
        return Rank.atLeast(level, bell, p, Rank.ADVISOR);
    }

    static String houseKey(ServerLevel level, BoundingBox b) {
        return level.dimension().location() + "|" + b.minX() + "," + b.minY() + "," + b.minZ();
    }

    private static String villageKey(ServerLevel level, BlockPos bell) {
        return level.dimension().location() + "|" + bell.getX() + "," + bell.getY() + "," + bell.getZ();
    }

    /** A village piece that's a home (with a bed in it, checked separately): by its template's path. */
    private static final java.util.regex.Pattern HOUSE_PIECE = java.util.regex.Pattern.compile(
            "/(houses?|homes?)/|_house|house_|longhouse|cottage|cabin|\\bhut|tipi");

    static String sizeOfTemplate(String id) {
        return id.contains("small") ? "small" : id.contains("big") || id.contains("large") ? "large" : "medium";
    }

    // ---------------------------------------------------------------- finding houses

    /** Every house of this village: its own (from the village's plan) and the ones built since. */
    static List<House> houses(ServerLevel level, BlockPos bell) {
        List<House> out = new ArrayList<>();
        PoiManager poi = level.getPoiManager();
        List<BlockPos> allBeds = poi.getInRange(h -> h.is(PoiTypes.HOME), bell, 112, PoiManager.Occupancy.ANY)
                .map(PoiRecord::getPos).toList();
        var reg = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        Set<String> seen = new HashSet<>();
        for (Structure s : level.structureManager().getAllStructuresAt(bell).keySet()) {
            if (!reg.wrapAsHolder(s).is(StructureTags.VILLAGE)) {
                continue;
            }
            StructureStart start = level.structureManager().getStructureAt(bell, s);
            if (!start.isValid()) {
                continue;
            }
            for (var piece : start.getPieces()) {
                if (!(piece instanceof PoolElementStructurePiece pp)) {
                    continue;
                }
                String id = pp.getElement().toString();
                if (!HOUSE_PIECE.matcher(id).find()) {
                    continue; // vanilla's .../houses/plains_small_house_1, CTOV's .../house/med_2, huts, tipis...
                }
                BoundingBox box = piece.getBoundingBox();
                List<BlockPos> beds = allBeds.stream().filter(box::isInside).toList();
                if (!beds.isEmpty() && seen.add(houseKey(level, box))) {
                    out.add(new House(houseKey(level, box), box, beds, sizeOfTemplate(id), ""));
                }
            }
        }
        List<Builds.Build> built = new ArrayList<>(LifeState.data.builds);
        built.addAll(Builds.auxBuildings(level, bell)); // a player's design with a bed, built by the village
        for (Builds.Build b : built) {
            BoundingBox box = Builds.box(level, b);
            if (!b.done || box == null || !b.dim.equals(level.dimension().location().toString())
                    || bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) >= 16 && !Builds.isAux(b)) {
                continue;
            }
            List<BlockPos> beds = allBeds.stream().filter(box::isInside).toList();
            if (!beds.isEmpty() && seen.add(houseKey(level, box))) {
                out.add(new House(houseKey(level, box), box, beds, Builds.sizeOf(b), b.id));
            }
        }
        return out;
    }

    private static boolean ownedByAPlayer(ServerLevel level, House h) {
        String dim = level.dimension().location().toString();
        for (Deed d : LifeState.data.deeds) {
            if (!d.dim.equals(dim)) {
                continue;
            }
            if (houseKey(level, BoundingBox.fromCorners(new BlockPos(d.x0, d.y0, d.z0), new BlockPos(d.x1, d.y1, d.z1)))
                    .equals(h.key())) {
                return true;
            }
            for (int[] b : d.beds) {
                if (h.box().isInside(toPos(b))) {
                    return true;
                }
            }
        }
        for (Homes.Home home : LifeState.data.homes.values()) {
            if (home.owned && home.dim.equals(level.dimension().location().toString()) && h.box().inflatedBy(1).isInside(
                    new BlockPos(home.x, home.y, home.z))) {
                return true;
            }
        }
        return false;
    }

    private static BlockPos toPos(int[] a) {
        return new BlockPos(a[0], a[1], a[2]);
    }

    /** Houses nobody (villager or player) lives in, empty for at least emptyDays. Updates the empty-since record. */
    static List<House> forSale(ServerLevel level, BlockPos bell) {
        migrate(level);
        long day = level.getDayTime() / 24000L;
        PoiManager poi = level.getPoiManager();
        Set<BlockPos> free = new HashSet<>(poi.getInRange(h -> h.is(PoiTypes.HOME), bell, 112, PoiManager.Occupancy.HAS_SPACE)
                .map(PoiRecord::getPos).toList());
        List<House> out = new ArrayList<>();
        Map<String, Long> since = LifeState.data.emptySince;
        for (House h : houses(level, bell)) {
            boolean empty = free.containsAll(h.beds()) && !ownedByAPlayer(level, h);
            if (!empty) {
                since.remove(h.key());
                continue;
            }
            long from = since.computeIfAbsent(h.key(), k -> day);
            if (day - from >= LifeSettings.get().emptyDays) {
                out.add(h);
            }
        }
        if (since.size() > 2000) {
            since.clear();
        }
        return out;
    }

    /** Commissioned houses finished before deeds existed get one. */
    private static void migrate(ServerLevel level) {
        for (Builds.Build b : LifeState.data.builds) {
            if (!b.done || b.owner.isEmpty() || !b.dim.equals(level.dimension().location().toString())) {
                continue;
            }
            boolean has = false;
            for (Deed d : LifeState.data.deeds) {
                has |= b.id.equals(d.build);
            }
            BoundingBox box = Builds.box(level, b);
            if (!has && box != null) {
                LifeState.data.deeds.add(deed(level, new BlockPos(b.bx, b.by, b.bz), box, Builds.bedsOf(level, b),
                        Builds.sizeOf(b), b.owner, b.id));
                LifeState.save();
            }
        }
    }

    private static Deed deed(ServerLevel level, BlockPos bell, BoundingBox box, List<BlockPos> beds, String size, String owner,
            String build) {
        Deed d = new Deed();
        d.dim = level.dimension().location().toString();
        d.owner = owner;
        d.size = size;
        d.build = build == null ? "" : build;
        d.place = Standing.placeName(level, bell);
        d.bx = bell.getX();
        d.by = bell.getY();
        d.bz = bell.getZ();
        d.x0 = box.minX();
        d.y0 = box.minY();
        d.z0 = box.minZ();
        d.x1 = box.maxX();
        d.y1 = box.maxY();
        d.z1 = box.maxZ();
        for (BlockPos b : beds) {
            d.beds.add(new int[] {b.getX(), b.getY(), b.getZ()});
        }
        d.since = level.getDayTime() / 24000L;
        return d;
    }

    /** Is pos part of a house this player owns (the house's box, one block of slack around it)? */
    static boolean ownHouse(ServerLevel level, BlockPos pos, java.util.UUID player) {
        return ownHouse(level, pos, player, 1, 1);
    }

    /** Same, with {@code side} blocks of slack around it and {@code below} under it. */
    static boolean ownHouse(ServerLevel level, BlockPos pos, java.util.UUID player, int side, int below) {
        String dim = level.dimension().location().toString(), id = player.toString();
        for (Deed d : LifeState.data.deeds) {
            if (d.dim.equals(dim) && id.equals(d.owner)
                    && pos.getX() >= Math.min(d.x0, d.x1) - side && pos.getX() <= Math.max(d.x0, d.x1) + side
                    && pos.getY() >= Math.min(d.y0, d.y1) - below && pos.getY() <= Math.max(d.y0, d.y1) + 2
                    && pos.getZ() >= Math.min(d.z0, d.z1) - side && pos.getZ() <= Math.max(d.z0, d.z1) + side) {
                return true;
            }
        }
        return false;
    }

    private static Deed deedOf(ServerLevel level, BlockPos bell, Player p) {
        migrate(level);
        String dim = level.dimension().location().toString(), id = p.getUUID().toString();
        Deed best = null;
        for (Deed d : LifeState.data.deeds) {
            if (d.owner.equals(id) && d.dim.equals(dim) && bell.distSqr(new BlockPos(d.bx, d.by, d.bz)) < 16) {
                best = d;
            }
        }
        return best;
    }

    /** For the talk: the size of the house this player owns here, or null. */
    static String ownedSize(ServerLevel level, BlockPos bell, Player p) {
        Deed d = deedOf(level, bell, p);
        return d == null ? null : d.size;
    }

    /** For the talk: the reward stake was handed over but not set yet (so it can be given again). */
    static boolean rewardStakeOut(ServerLevel level, BlockPos bell, Player p) {
        Reward r = LifeState.data.rewards.get(p.getUUID() + "|" + villageKey(level, bell));
        return r != null && r.state.equals("given");
    }

    // ---------------------------------------------------------------- prices

    /** 60% of the price at 0 Standing or below, rising to 90% at 50 and above. */
    static int salePrice(ServerLevel level, BlockPos bell, Player p, String size) {
        LifeSettings s = LifeSettings.get();
        int standing = Crimes.villageRegard(level, bell, p);
        double f = Math.max(0, Math.min(1, standing / (double) Math.max(1, s.sellFullStanding)));
        double pct = s.sellMinPercent + (s.sellMaxPercent - s.sellMinPercent) * f;
        return (int) Math.round(Builds.price(size) * pct / 100.0);
    }

    private static String where(BlockPos bell, BoundingBox box) {
        double dx = box.getCenter().getX() - bell.getX(), dz = box.getCenter().getZ() - bell.getZ();
        int dist = (int) Math.round(Math.sqrt(dx * dx + dz * dz));
        if (dist < 8) {
            return "right by the bell";
        }
        String ns = dz < -Math.abs(dx) / 2 ? "north" : dz > Math.abs(dx) / 2 ? "south" : "";
        String ew = dx > Math.abs(dz) / 2 ? "east" : dx < -Math.abs(dz) / 2 ? "west" : "";
        return "about " + dist + " blocks " + ns + ew + " of the bell";
    }

    // ---------------------------------------------------------------- buying

    /** [BUY_HOUSE:size] from the elder. Null, or: cannot, not_elder, none_for_sale. */
    static String buy(Mob mob, ServerPlayer p, String arg) {
        if (!LifeSettings.get().houseMarket || !(mob.level() instanceof ServerLevel level)) {
            return "cannot";
        }
        if (Elder.elderOf(mob) == null) {
            return "not_elder";
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell == null) {
            return "cannot";
        }
        if (Crimes.villageRegard(level, bell, p) < LifeSettings.get().houseStanding) {
            return "low_standing";
        }
        String want = arg == null ? "" : arg.toLowerCase(java.util.Locale.ROOT);
        House pick = null;
        for (House h : forSale(level, bell)) {
            boolean fits = want.isBlank() || want.contains(h.size()) || want.contains("big") && h.size().equals("large");
            if (fits && (pick == null || h.box().getCenter().distSqr(p.blockPosition())
                    < pick.box().getCenter().distSqr(p.blockPosition()))) {
                pick = h;
            }
        }
        if (pick == null) {
            return "none_for_sale";
        }
        Builds.Commission old = LifeState.data.commissions.get(p.getUUID().toString());
        Builds.Commission c = new Builds.Commission();
        c.player = p.getUUID().toString();
        c.size = pick.size();
        c.price = Builds.price(pick.size());
        c.paid = old == null || old.paid >= old.price ? 0 : old.paid;
        c.elder = mob.getName().getString();
        c.place = Standing.placeName(level, bell);
        c.bx = bell.getX();
        c.by = bell.getY();
        c.bz = bell.getZ();
        c.house = pick.key();
        LifeState.data.commissions.put(c.player, c);
        LifeState.save();
        BlockPos at = pick.box().getCenter();
        p.sendSystemMessage(Msg.of("House for sale: the " + Msg.g(pick.size() + " house") + " " + where(bell, pick.box())
                + " (" + at.getX() + ", " + at.getZ() + "), " + Msg.g(c.price + " emeralds")
                + (c.paid > 0 ? " (" + c.paid + " already paid)" : "") + ". "
                + Msg.hint("Pay " + c.elder + " by sneaking and handing over emeralds.")));
        if (c.paid >= c.price) {
            complete(mob, p, c);
        }
        return null;
    }

    /** Paid in full: the house is theirs. */
    static void complete(Mob elder, ServerPlayer p, Builds.Commission c) {
        ServerLevel level = (ServerLevel) elder.level();
        BlockPos bell = new BlockPos(c.bx, c.by, c.bz);
        House h = null;
        for (House x : houses(level, bell)) {
            if (x.key().equals(c.house)) {
                h = x;
            }
        }
        LifeState.data.commissions.remove(c.player);
        if (h == null || ownedByAPlayer(level, h)) {
            // gone since (or taken): give the money back
            refund(elder, p, c.paid);
            p.sendSystemMessage(Component.literal("That house isn't for sale any more; " + c.elder
                    + " gives your emeralds back.").withStyle(ChatFormatting.YELLOW));
            LifeState.save();
            return;
        }
        PoiManager poi = level.getPoiManager();
        for (BlockPos bed : h.beds()) {
            poi.take(t -> t.is(PoiTypes.HOME), (t, pos) -> pos.equals(bed), bed, 1);
        }
        LifeState.data.deeds.add(deed(level, bell, h.box(), h.beds(), h.size(), c.player, h.build()));
        LifeState.data.emptySince.remove(h.key());
        for (Builds.Build b : LifeState.data.builds) {
            if (b.id.equals(h.build())) {
                b.owner = c.player;
            }
        }
        Homes.claim(p, level, h.beds().get(0));
        LifeState.save();
        BlockPos at = h.box().getCenter();
        p.sendSystemMessage(Msg.of("**The " + Msg.g(h.size() + " house") + " at " + at.getX() + ", " + at.getZ() + " in "
                + Msg.g(c.place) + " is yours.** It's your home now."));
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} bought the {} house at {} in {}", p.getName().getString(), h.size(),
                at.toShortString(), c.place);
        VillagesRebuiltApi.fire(elder, p, "house_bought", h.size() + " house");
    }

    private static void refund(Mob from, ServerPlayer p, int n) {
        while (n > 0) {
            int k = Math.min(64, n);
            BehaviorUtils.throwItem(from, new ItemStack(Items.EMERALD, k), p.position());
            n -= k;
        }
    }

    // ---------------------------------------------------------------- selling

    /** Frees a bed for villagers. A bed that's gone (moved, broken in a renovation) is simply skipped. */
    static void freeBed(PoiManager poi, BlockPos bed) {
        try {
            poi.release(bed);
        } catch (IllegalStateException gone) {
            // no bed there any more
        }
    }

    /** [SELL_HOUSE] to the elder. Null, or: cannot, not_elder, no_house. */
    static String sell(Mob mob, ServerPlayer p) {
        if (!LifeSettings.get().houseMarket || !(mob.level() instanceof ServerLevel level)) {
            return "cannot";
        }
        if (Elder.elderOf(mob) == null) {
            return "not_elder";
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        Deed d = bell == null ? null : deedOf(level, bell, p);
        if (d == null) {
            return "no_house";
        }
        int price = salePrice(level, bell, p, d.size);
        LifeState.data.deeds.remove(d);
        PoiManager poi = level.getPoiManager();
        for (int[] b : d.beds) {
            freeBed(poi, toPos(b)); // villagers may move in
        }
        for (Builds.Build b : LifeState.data.builds) {
            if (b.id.equals(d.build)) {
                b.owner = "";
            }
        }
        Homes.Home home = Homes.of(p);
        BoundingBox box = BoundingBox.fromCorners(new BlockPos(d.x0, d.y0, d.z0), new BlockPos(d.x1, d.y1, d.z1));
        if (home != null && home.dim.equals(d.dim) && box.inflatedBy(1).isInside(new BlockPos(home.x, home.y, home.z))) {
            LifeState.data.homes.remove(p.getUUID().toString());
        }
        LifeState.data.emptySince.remove(houseKey(level, box));
        refund(mob, p, price);
        Treasury.take(level, bell, price, "to buy back " + p.getName().getString() + "'s house");
        mob.playSound(SoundEvents.VILLAGER_YES, 1f, 0.9f);
        LifeState.save();
        p.sendSystemMessage(Msg.of("You sold your " + d.size + " house in " + Msg.g(d.place) + " for "
                + Msg.g(price + " emeralds") + ". It belongs to the village again."));
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} sold their {} house in {} for {}", p.getName().getString(), d.size,
                d.place, price);
        VillagesRebuiltApi.fire(mob, p, "house_sold", String.valueOf(price));
        return null;
    }

    // ---------------------------------------------------------------- the Standing reward

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 100 != 0) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 64);
            if (bell == null) {
                continue;
            }
            if (srv.getTickCount() % 1200 == 0 && LifeSettings.get().houseMarket) {
                forSale(level, bell); // keeps the empty-since days current
            }
            if (!LifeSettings.get().houseReward) {
                continue;
            }
            String key = p.getUUID() + "|" + villageKey(level, bell);
            Reward r = LifeState.data.rewards.get(key);
            if (r == null) {
                if (Crimes.villageRegard(level, bell, p) < LifeSettings.get().rewardStanding) {
                    continue;
                }
                r = new Reward();
                r.size = new String[] {"small", "medium", "large"}[RNG.nextInt(3)];
                r.place = Standing.placeName(level, bell);
                r.bx = bell.getX();
                r.by = bell.getY();
                r.bz = bell.getZ();
                LifeState.data.rewards.put(key, r);
                LifeState.save();
                Mob elder = Elder.elder(level, bell);
                p.sendSystemMessage(Msg.of("You're held in such esteem in " + Msg.g(r.place) + " that "
                        + (elder != null ? Msg.g(elder.getName().getString()) + ", the elder," : "the elder")
                        + " wants a word with you."));
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} earned a {} house reward in {}", p.getName().getString(), r.size,
                        r.place);
            }
            if (r.state.equals("owed")) {
                Mob elder = Elder.elder(level, bell);
                if (elder != null && !elder.isSleeping() && elder.distanceTo(p) < 6) {
                    give(elder, p, key, r);
                    VillagesRebuiltApi.fire(elder, p, "house_reward", r.size);
                }
            }
        }
    }

    private static void give(Mob elder, ServerPlayer p, String key, Reward r) {
        Builds.giveStake(elder, p, r.size, key);
        r.state = "given";
        LifeState.save();
    }

    /** The reward stake for this village, if there is one to hand over again. */
    static boolean regive(Mob elder, ServerPlayer p) {
        if (!(elder.level() instanceof ServerLevel level)) {
            return false;
        }
        BlockPos bell = Crimes.bell(level, elder.blockPosition(), 64);
        if (bell == null) {
            return false;
        }
        String key = p.getUUID() + "|" + villageKey(level, bell);
        Reward r = LifeState.data.rewards.get(key);
        if (r == null || r.state.equals("used")) {
            return false;
        }
        give(elder, p, key, r);
        return true;
    }

    /** The reward stake was set: done for good. */
    static Reward useReward(String key) {
        Reward r = LifeState.data.rewards.get(key);
        if (r == null || r.state.equals("used")) {
            return null;
        }
        return r;
    }

    static void rewardUsed(String key) {
        Reward r = LifeState.data.rewards.get(key);
        if (r != null) {
            r.state = "used";
            LifeState.save();
        }
    }

    // ---------------------------------------------------------------- for the AI and Jade

    /** For the Ledger's village details: houses for sale (and their prices), and the player's own. */
    static List<io.github.highverve.villagesrebuilt.ui.Net.Row> saleRows(ServerLevel level, BlockPos bell, Player p) {
        List<io.github.highverve.villagesrebuilt.ui.Net.Row> out = new ArrayList<>();
        if (!LifeSettings.get().houseMarket) {
            return out;
        }
        List<House> sale = forSale(level, bell);
        out.add(io.github.highverve.villagesrebuilt.ui.Net.divider("Houses for sale"));
        if (sale.isEmpty()) {
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row(io.github.highverve.villagesrebuilt.ui.Net.CENTER, "None for sale right now",
                    List.of(), "", ""));
        }
        for (House h : sale) {
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row("A " + h.size() + " house", where(bell, h.box()) + " · "
                    + Builds.price(h.size()) + " emeralds · ask the elder", List.of("minecraft:oak_door"), "", ""));
        }
        Deed d = deedOf(level, bell, p);
        if (d != null) {
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row("Your house: " + d.size, "Sells back for " + salePrice(level, bell, p, d.size)
                    + " emeralds", List.of("minecraft:red_bed"), "", ""));
        }
        return out;
    }

    static String jade(ServerLevel level, BlockPos bell, Player p) {
        if (!LifeSettings.get().houseMarket) {
            return null;
        }
        int n = forSale(level, bell).size();
        Deed d = deedOf(level, bell, p);
        String own = d != null ? "Your house: " + d.size + " (sells for " + salePrice(level, bell, p, d.size) + ")" : null;
        String sale = n > 0 ? "Houses for sale: " + n : null;
        if (own == null) {
            return sale;
        }
        return sale == null ? own : sale + "\n" + own;
    }

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().houseMarket || Elder.elderOf(mob) == null || !(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell == null) {
            return "";
        }
        String n = p.getName().getString();
        List<String> out = new ArrayList<>();
        String key = p.getUUID() + "|" + villageKey(level, bell);
        Reward r = LifeState.data.rewards.get(key);
        if (r != null && !r.state.equals("used")) {
            out.add("The village has honored " + n + " for their great standing here with a " + r.size
                    + " house, free: you " + (r.state.equals("given") ? "gave them a builder's stake to set where they"
                    + " want it (if they've lost it, add [COMMISSION] to give another)" : "will hand them a builder's"
                    + " stake for it") + ".");
        }
        Builds.Commission c = LifeState.data.commissions.get(p.getUUID().toString());
        if (c != null && c.house != null && c.paid < c.price) {
            out.add(n + " is buying a " + c.size + " house from the village and still owes " + (c.price - c.paid)
                    + " emeralds; they pay by handing them to you.");
        }
        List<House> sale = forSale(level, bell);
        boolean trusted = Crimes.villageRegard(level, bell, p) >= LifeSettings.get().houseStanding;
        if (!sale.isEmpty() && !trusted) {
            out.add("The village has empty houses, but it only sells them to folk it knows and trusts, and " + n
                    + " isn't there yet: they'd need a better standing here first. Owning a house is what makes someone"
                    + " a resident.");
        } else if (!sale.isEmpty()) {
            List<String> list = new ArrayList<>();
            for (House h : sale.subList(0, Math.min(4, sale.size()))) {
                list.add("a " + h.size() + " house " + where(bell, h.box()) + " (" + Builds.price(h.size()) + " emeralds)");
            }
            out.add("Empty houses the village would sell: " + String.join("; ", list) + ". If " + n
                    + " wants to buy one and agrees on it, add [BUY_HOUSE:small], [BUY_HOUSE:medium] or [BUY_HOUSE:large]"
                    + " right away (the nearest of that size): that starts the sale, and they pay afterwards by handing you"
                    + " emeralds. Only these are for sale now; a bigger one would have to be built (a commission).");
        }
        Deed d = deedOf(level, bell, p);
        if (d != null) {
            int price = salePrice(level, bell, p, d.size);
            out.add(n + " owns a " + d.size + " house here. If they want to sell it, the village pays exactly " + price
                    + " emeralds for it, no more (a used house is worth less than the " + Builds.price(d.size)
                    + " a new one costs; better standing would fetch more). Quote " + price + " and nothing else; only if"
                    + " they agree, add [SELL_HOUSE].");
        }
        return String.join(" ", out);
    }
}
