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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.TextColor;
import net.minecraft.world.item.DyeColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.PoiTypeTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.block.state.properties.RotationSegment;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CeilingHangingSignBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.WallHangingSignBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.phys.AABB;

/**
 * Signage: a sign at every outside door of the village's buildings, saying who lives or works there. Workshops get the
 * business sign (the trade, a rule, the workers), homes the resident sign (the residents, or Vacant), a player's house
 * its owner's name, any other building its name. Checked once a morning (and when the signs are changed on the
 * Ledger's Signage page). Signs a player breaks are mended and billed like any other block of the village.
 */
final class Signs {
    private Signs() {
    }

    static final String DEF_BUSINESS = "minecraft:spruce_hanging_sign", DEF_RESIDENT = "minecraft:oak_sign";
    private static final int W = 15;
    static final String DEF_DIVIDER = "-----";

    /** A village's signs: the two kinds chosen, the last morning checked, and each sign put up (by its door). */
    static final class Village {
        String business = DEF_BUSINESS, resident = DEF_RESIDENT;
        long day = -1;
        /** The line under a business's name. */
        String divider = DEF_DIVIDER;
        /** How names are written: business names (and buildings' names), and residents' names. */
        Style bStyle = new Style(), rStyle = new Style();
        Map<String, Placed> placed = new LinkedHashMap<>();
    }

    /** Text style for one kind of name: a dye colour ("" = plain), bold, italics, glowing. */
    static final class Style {
        String color = "";
        boolean bold, italic, glow;

        String describe() {
            List<String> l = new ArrayList<>();
            l.add(color.isEmpty() ? "Plain" : dyeName(color));
            if (bold) {
                l.add("Bold");
            }
            if (italic) {
                l.add("Italics");
            }
            if (glow) {
                l.add("Glowing");
            }
            return String.join(" · ", l);
        }
    }

    static final class Placed {
        /** "b" business (name, divider, workers), "r" residents, "n" a building's name. */
        String kind;
        int x, y, z;
        String item = "", building = "", summary = "";
        int cx, cz;
        /** The building's bounds (for the camera). */
        int x0, y0, z0, x1, y1, z1;
        List<String> lines = new ArrayList<>();
    }

    /** A building of the village: its name and bounds. */
    record Bldg(String key, String name, BoundingBox box) {
    }

    private record Edit(String dim, BlockPos bell) {
    }

    private static final Map<UUID, Edit> EDITING = new HashMap<>();
    /** Which kind of name a player is picking a colour for ("b" or "r"). */
    private static final Map<UUID, String> STYLING = new HashMap<>();
    private static final Map<Item, Block> WALL = new HashMap<>();

    static void init() {
        Net.on("signsave", (p, choice, text, t) -> saved(p, choice));
        Net.on("signcolor", (p, choice, text, t) -> colorPicked(p, choice));
        Net.on("signdivider", (p, choice, text, t) -> dividerPicked(p, choice, text));
    }

    static void clear() {
        EDITING.clear();
        STYLING.clear();
        WALL.clear();
    }

    static Village of(ServerLevel level, BlockPos bell) {
        if (LifeState.data.signs == null) {
            LifeState.data.signs = new HashMap<>();
        }
        Village v = LifeState.data.signs.computeIfAbsent(Builds.vkey(level, Crimes.main(level, bell)), k -> new Village());
        if (v.placed == null) {
            v.placed = new LinkedHashMap<>();
        }
        if (v.divider == null) {
            v.divider = DEF_DIVIDER;
        }
        if (v.bStyle == null) {
            v.bStyle = new Style();
        }
        if (v.rStyle == null) {
            v.rStyle = new Style();
        }
        if (v.bStyle.color == null) {
            v.bStyle.color = "";
        }
        if (v.rStyle.color == null) {
            v.rStyle.color = "";
        }
        return v;
    }

    // ---------------------------------------------------------------- the morning check

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 100 != 37 || !LifeSettings.get().signage) {
            return;
        }
        Set<String> done = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 128);
            if (bell == null || !done.add(Builds.vkey(level, bell))) {
                continue;
            }
            Village v = of(level, bell);
            long day = level.getDayTime() / 24000L;
            if (v.day != day) {
                v.day = day;
                try {
                    refresh(level, bell);
                } catch (Throwable t) {
                    VillagesRebuilt.LOG.warn("[villages_rebuilt] signage failed", t);
                }
                LifeState.save();
            }
        }
    }

    /** Puts up, rewrites or takes down the village's signs to match who lives and works where. How many changed. */
    static int refresh(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        Village v = of(level, main);
        String dim = level.dimension().location().toString();
        List<Villager> vills = level.getEntitiesOfClass(Villager.class, new AABB(main).inflate(176, 80, 176), x -> x.isAlive());
        PoiManager poi = level.getPoiManager();
        List<BlockPos> beds = poi.getInRange(h -> h.is(PoiTypes.HOME), main, 176, PoiManager.Occupancy.ANY)
                .map(PoiRecord::getPos).toList();
        List<PoiRecord> jobs = poi.getInRange(h -> h.is(PoiTypeTags.ACQUIRABLE_JOB_SITE), main, 176, PoiManager.Occupancy.ANY)
                .toList();
        Map<String, Placed> want = new LinkedHashMap<>();
        Set<String> keep = new HashSet<>();
        int changed = 0;
        for (Bldg b : buildings(level, main)) {
            BoundingBox box = b.box();
            if (!level.hasChunksAt(box.minX() - 2, box.minZ() - 2, box.maxX() + 2, box.maxZ() + 2)) {
                for (var e : v.placed.entrySet()) { // not loaded: leave its signs be
                    Placed pl = e.getValue();
                    if (box.inflatedBy(3).isInside(new BlockPos(pl.x, pl.y, pl.z))) {
                        keep.add(e.getKey());
                    }
                }
                continue;
            }
            // who's there
            List<String> players = players(level, box);
            List<String> workers = new ArrayList<>(), residents = new ArrayList<>();
            Map<String, Integer> trades = new LinkedHashMap<>();
            for (Villager vl : vills) {
                GlobalPos job = memory(vl, MemoryModuleType.JOB_SITE), home = memory(vl, MemoryModuleType.HOME);
                String name = vl.getName().getString();
                if (job != null && job.dimension().location().toString().equals(dim) && box.isInside(job.pos())) {
                    workers.add(name);
                    trades.merge(profName(vl.getVillagerData().getProfession()), 1, Integer::sum);
                }
                if (home != null && home.dimension().location().toString().equals(dim) && box.isInside(home.pos())) {
                    residents.add(name);
                }
            }
            String trade = null;
            int best = 0;
            for (var e : trades.entrySet()) {
                if (e.getValue() > best) {
                    best = e.getValue();
                    trade = e.getKey();
                }
            }
            if (trade == null) {
                for (PoiRecord r : jobs) {
                    if (box.isInside(r.getPos())) {
                        trade = tradeOf(r);
                        if (trade != null) {
                            break;
                        }
                    }
                }
            }
            boolean hasBeds = beds.stream().anyMatch(box::isInside);
            List<String> lines;
            String item, summary, kind;
            if (!players.isEmpty()) {
                lines = residential(players);
                item = v.resident;
                summary = String.join(" & ", players);
                kind = "r";
            } else if (trade != null) {
                lines = business(trade, workers, v.divider);
                item = v.business;
                summary = trade + ": " + (workers.isEmpty() ? "Vacant" : String.join(" & ", workers));
                kind = "b";
            } else if (hasBeds) {
                lines = residents.isEmpty() ? residential(List.of("Vacant")) : residential(residents);
                item = v.resident;
                summary = residents.isEmpty() ? "Vacant" : String.join(" & ", residents);
                kind = "r";
            } else {
                lines = named(b.name());
                item = v.business;
                summary = b.name();
                kind = "n";
            }
            if (item == null || item.isEmpty()) {
                continue;
            }
            for (BlockPos[] d : doors(level, box)) {
                Placed pl = new Placed();
                pl.kind = kind;
                pl.item = item;
                pl.lines = lines;
                pl.building = b.name();
                pl.summary = summary;
                pl.cx = box.getCenter().getX();
                pl.cz = box.getCenter().getZ();
                pl.x0 = box.minX();
                pl.y0 = box.minY();
                pl.z0 = box.minZ();
                pl.x1 = box.maxX();
                pl.y1 = box.maxY();
                pl.z1 = box.maxZ();
                pl.x = d[0].getX();
                pl.y = d[0].getY();
                pl.z = d[0].getZ();
                want.put(key(d[0]), pl); // d[0] the door, d[1].getX() its outward direction
                outOf.put(key(d[0]), Direction.from3DDataValue(d[1].getX()));
                sealAt.add(new Object[] {b.key(), d[0], Direction.from3DDataValue(d[1].getX())});
            }
        }
        // take down signs whose doors are gone (or whose kind changed), then put up and rewrite
        for (var it = v.placed.entrySet().iterator(); it.hasNext();) {
            var e = it.next();
            if (keep.contains(e.getKey())) {
                continue;
            }
            Placed old = e.getValue();
            Placed nw = want.get(e.getKey());
            BlockPos at = new BlockPos(old.x, old.y, old.z);
            boolean present = level.getBlockState(at).getBlock() instanceof SignBlock;
            if (nw == null || !nw.item.equals(old.item)) {
                if (present && level.isLoaded(at)) {
                    level.setBlock(at, Blocks.AIR.defaultBlockState(), 3);
                    changed++;
                }
                it.remove();
            }
        }
        for (var e : want.entrySet()) {
            Placed nw = e.getValue();
            Placed old = v.placed.get(e.getKey());
            BlockPos door = new BlockPos(nw.x, nw.y, nw.z);
            if (old != null && !(level.getBlockState(new BlockPos(old.x, old.y, old.z)).getBlock() instanceof SignBlock)) {
                v.placed.remove(e.getKey()); // gone (broken, or something else there now): put up again
                old = null;
            }
            if (old == null) {
                BlockPos at = put(level, door, outOf.get(e.getKey()), nw.item);
                if (at == null) {
                    continue;
                }
                nw.x = at.getX();
                nw.y = at.getY();
                nw.z = at.getZ();
                v.placed.put(e.getKey(), nw);
                write(level, at, nw, v);
                changed++;
                continue;
            }
            BlockPos at = new BlockPos(old.x, old.y, old.z);
            if (!old.lines.equals(nw.lines)) {
                changed++;
            }
            old.lines = nw.lines;
            old.kind = nw.kind;
            old.building = nw.building;
            old.summary = nw.summary;
            old.cx = nw.cx;
            old.cz = nw.cz;
            old.x0 = nw.x0;
            old.y0 = nw.y0;
            old.z0 = nw.z0;
            old.x1 = nw.x1;
            old.y1 = nw.y1;
            old.z1 = nw.z1;
            write(level, at, old, v);
        }
        // the village's seal beside a door of each building (after the signs, so it takes the other side)
        for (Object[] sa : sealAt) {
            Seals.atDoor(level, main, (String) sa[0], (BlockPos) sa[1], (Direction) sa[2]);
        }
        sealAt.clear();
        outOf.clear();
        LifeState.save();
        return changed;
    }

    /** The doors of this check, for the seal: {building key, door, outward direction}. */
    private static final List<Object[]> sealAt = new ArrayList<>();

    /** The outward direction of each door being signed this check. */
    private static final Map<String, Direction> outOf = new HashMap<>();

    private static GlobalPos memory(Villager v, MemoryModuleType<GlobalPos> m) {
        try {
            return v.getBrain().getMemory(m).orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    private static String key(BlockPos p) {
        return p.getX() + "," + p.getY() + "," + p.getZ();
    }

    // ---------------------------------------------------------------- the buildings

    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_/.-]+");

    /** The village's buildings: those it was generated with, then those built since (not the town square). */
    static List<Bldg> buildings(ServerLevel level, BlockPos main) {
        List<Bldg> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        var reg = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        for (Structure s : level.structureManager().getAllStructuresAt(main).keySet()) {
            if (!reg.wrapAsHolder(s).is(StructureTags.VILLAGE)) {
                continue;
            }
            StructureStart start = level.structureManager().getStructureAt(main, s);
            if (!start.isValid()) {
                continue;
            }
            for (var piece : start.getPieces()) {
                if (!(piece instanceof PoolElementStructurePiece pp)) {
                    continue;
                }
                Matcher m = ID.matcher(pp.getElement().toString());
                if (!m.find() || !BUILDING.matcher(m.group()).find()) {
                    continue;
                }
                BoundingBox box = piece.getBoundingBox();
                String k = Houses.houseKey(level, box);
                if (seen.add(k)) {
                    out.add(new Bldg(k, pieceName(m.group()), box));
                }
            }
        }
        String dim = level.dimension().location().toString();
        for (Builds.Build b : Builds.auxBuildings(level, main)) {
            BoundingBox box = Builds.box(level, b);
            if (box != null && seen.add(Houses.houseKey(level, box))) {
                out.add(new Bldg(Houses.houseKey(level, box), b.aux.name, box));
            }
        }
        for (Builds.Build b : LifeState.data.builds) {
            if (!b.done || !dim.equals(b.dim) || "center".equals(b.size)
                    || Crimes.main(level, new BlockPos(b.bx, b.by, b.bz)).distSqr(main) >= 16
                    && main.distSqr(new BlockPos(b.bx, b.by, b.bz)) >= 16) {
                continue;
            }
            BoundingBox box = Builds.box(level, b);
            if (box != null && seen.add(Houses.houseKey(level, box))) {
                out.add(new Bldg(Houses.houseKey(level, box), Builds.builtName(level, main, b), box));
            }
        }
        return out;
    }

    /** "minecraft:village/plains/houses/plains_small_house_1" -> "Small House". */
    /**
     * A village piece that's a building (not a road, a decoration or a pen): vanilla keeps them all under
     * .../houses/, CTOV under .../house/ and .../jobsite/; other packs' homes go by Houses' own pattern.
     */
    static final Pattern BUILDING = Pattern.compile("/(houses?|homes?|jobsites?|jobs|workshops?)/|_house|house_"
            + "|longhouse|cottage|cabin|\\bhut|tipi");

    private static String pieceName(String id) {
        String[] segs = id.substring(id.indexOf(':') + 1).split("/");
        String n = segs[segs.length - 1].replaceAll("_?\\d+$", "");
        switch (n) { // CTOV's houses are just big_1, med_2, small_3
            case "big", "large" -> n = "big_house";
            case "med", "medium" -> n = "house";
            case "small" -> n = "small_house";
            default -> {
            }
        }
        for (int i = 0; i < segs.length - 1; i++) {
            if (n.startsWith(segs[i] + "_")) {
                n = n.substring(segs[i].length() + 1);
            }
        }
        return Builds.titleCase(n.replace('_', ' '));
    }

    /** The players whose house this is (a deed, or a home they set here). */
    static List<String> players(ServerLevel level, BoundingBox box) {
        String dim = level.dimension().location().toString();
        List<String> ids = new ArrayList<>();
        for (Houses.Deed d : LifeState.data.deeds) {
            if (!d.dim.equals(dim)) {
                continue;
            }
            boolean in = box.isInside(new BlockPos((d.x0 + d.x1) / 2, (d.y0 + d.y1) / 2, (d.z0 + d.z1) / 2));
            for (int[] bd : d.beds) {
                in |= box.isInside(new BlockPos(bd[0], bd[1], bd[2]));
            }
            if (in && !ids.contains(d.owner)) {
                ids.add(d.owner);
            }
        }
        for (var e : LifeState.data.homes.entrySet()) {
            Homes.Home h = e.getValue();
            if (h.owned && h.dim.equals(dim) && box.inflatedBy(1).isInside(new BlockPos(h.x, h.y, h.z)) && !ids.contains(e.getKey())) {
                ids.add(e.getKey());
            }
        }
        List<String> out = new ArrayList<>();
        for (String id : ids) {
            out.add(playerName(level, id));
        }
        return out;
    }

    private static String playerName(ServerLevel level, String id) {
        try {
            UUID u = UUID.fromString(id);
            var pl = level.getServer().getPlayerList().getPlayer(u);
            if (pl != null) {
                return pl.getName().getString();
            }
            var cache = level.getServer().getProfileCache();
            var prof = cache == null ? null : cache.get(u).orElse(null);
            return prof != null ? prof.getName() : "A Traveler";
        } catch (Exception e) {
            return "A Traveler";
        }
    }

    private static String profName(VillagerProfession prof) {
        ResourceLocation rl = BuiltInRegistries.VILLAGER_PROFESSION.getKey(prof);
        if (rl == null) {
            return "Workshop";
        }
        String key = "entity.minecraft.villager." + (rl.getNamespace().equals("minecraft") ? "" : rl.getNamespace() + ".")
                + rl.getPath();
        String s = Component.translatable(key).getString();
        if (s.equals(key)) {
            s = Builds.titleCase(rl.getPath().replace('_', ' '));
        }
        return s.equals("Armorer") ? "Armorsmith" : s;
    }

    /** The trade a workstation is for, or null. */
    private static String tradeOf(PoiRecord r) {
        for (VillagerProfession prof : BuiltInRegistries.VILLAGER_PROFESSION) {
            if (prof != VillagerProfession.NONE && prof.heldJobSite().test(r.getPoiType())) {
                return profName(prof);
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- the text

    /** Names packed into lines of a sign: "Jenna & Arthur", "Jenna, Arthur & Bo"; else "Jenna & Family". */
    private static List<String> pack(List<String> names, int max, boolean onePerLine) {
        List<String> pieces = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            String n = names.get(i);
            pieces.add(i < names.size() - 2 ? n + "," : i == names.size() - 2 ? n + " &" : n);
        }
        List<String> lines = new ArrayList<>();
        if (onePerLine && pieces.size() <= max) {
            lines.addAll(pieces);
        } else {
            String cur = "";
            for (String pc : pieces) {
                if (!cur.isEmpty() && cur.length() + 1 + pc.length() > W) {
                    lines.add(cur);
                    cur = pc;
                } else {
                    cur = cur.isEmpty() ? pc : cur + " " + pc;
                }
            }
            if (!cur.isEmpty()) {
                lines.add(cur);
            }
        }
        boolean fits = lines.size() <= max && lines.stream().allMatch(l -> l.length() <= W);
        if (fits) {
            return lines;
        }
        String first = names.get(0).length() > W - 2 ? names.get(0).substring(0, W - 2) : names.get(0);
        if (names.size() == 1) {
            return List.of(first);
        }
        return onePerLine || (first + " & Family").length() > W ? List.of(first + " &", "Family") : List.of(first + " & Family");
    }

    private static List<String> business(String trade, List<String> workers, String divider) {
        List<String> names = workers.isEmpty() ? List.of("Vacant") : pack(workers, 2, true);
        List<String> out = new ArrayList<>(List.of(cut(trade), cut(divider == null ? DEF_DIVIDER : divider)));
        out.addAll(names);
        return pad(out);
    }

    private static List<String> residential(List<String> names) {
        List<String> l = pack(names, 4, false);
        List<String> out = new ArrayList<>();
        if (l.size() <= 2) {
            out.add("");
        }
        out.addAll(l);
        return pad(out);
    }

    /** A building's name, wrapped onto the middle of the sign. */
    private static List<String> named(String name) {
        List<String> words = List.of(name.split(" "));
        List<String> l = new ArrayList<>();
        String cur = "";
        for (String w : words) {
            if (!cur.isEmpty() && cur.length() + 1 + w.length() > W) {
                l.add(cur);
                cur = w;
            } else {
                cur = cur.isEmpty() ? w : cur + " " + w;
            }
        }
        if (!cur.isEmpty()) {
            l.add(cur);
        }
        List<String> out = new ArrayList<>();
        if (l.size() <= 2) {
            out.add("");
        }
        for (String s : l) {
            out.add(cut(s));
        }
        return pad(out);
    }

    private static String cut(String s) {
        return s.length() > W ? s.substring(0, W) : s;
    }

    private static List<String> pad(List<String> l) {
        List<String> out = new ArrayList<>(l.subList(0, Math.min(4, l.size())));
        while (out.size() < 4) {
            out.add("");
        }
        return out;
    }

    private static void write(ServerLevel level, BlockPos at, Placed pl, Village v) {
        if (!(level.getBlockEntity(at) instanceof SignBlockEntity be)) {
            return;
        }
        List<String> lines = pl.lines;
        String kind = pl.kind != null ? pl.kind : pl.item.equals(v.resident) ? "r" : "n";
        Style st = kind.equals("r") ? v.rStyle : v.bStyle;
        SignText t = new SignText();
        for (int i = 0; i < 4 && i < lines.size(); i++) {
            // a business sign: only its name (the first line) is styled; the divider and workers stay plain
            boolean named = !kind.equals("b") || i == 0;
            t = t.setMessage(i, named ? styled(lines.get(i), st) : Component.literal(lines.get(i)));
        }
        if (st.glow) {
            DyeColor dye = st.color.isEmpty() ? null : DyeColor.byName(st.color, null);
            t = t.setHasGlowingText(true).setColor(dye != null ? dye : DyeColor.BLACK);
        }
        be.setText(t, true);
        be.setText(t, false);
        be.setChanged();
        BlockState s = level.getBlockState(at);
        level.sendBlockUpdated(at, s, s, 3);
    }

    private static Component styled(String text, Style st) {
        MutableComponent c = Component.literal(text);
        net.minecraft.network.chat.Style s = net.minecraft.network.chat.Style.EMPTY.withBold(st.bold).withItalic(st.italic);
        DyeColor dye = st.color.isEmpty() ? null : DyeColor.byName(st.color, null);
        if (dye != null) {
            s = s.withColor(TextColor.fromRgb(dye.getTextColor()));
        }
        return c.setStyle(s);
    }

    static String dyeName(String color) {
        String n = color.replace('_', ' ');
        return n.isEmpty() ? "Plain" : Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    // ---------------------------------------------------------------- the doors

    /** The outside doors of a building: each door's lower half, with its outward direction (as {door, (dir,0,0)}). */
    private static List<BlockPos[]> doors(ServerLevel level, BoundingBox box) {
        List<BlockPos[]> out = new ArrayList<>();
        Set<BlockPos> done = new HashSet<>();
        for (BlockPos q : BlockPos.betweenClosed(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())) {
            BlockState s = level.getBlockState(q);
            if (!(s.getBlock() instanceof DoorBlock) || s.getValue(DoorBlock.HALF) != DoubleBlockHalf.LOWER
                    || done.contains(q)) {
                continue;
            }
            BlockPos d = q.immutable();
            Direction f = s.getValue(DoorBlock.FACING);
            // a double door is one door
            for (Direction side : new Direction[] {f.getClockWise(), f.getCounterClockWise()}) {
                BlockState n = level.getBlockState(d.relative(side));
                if (n.getBlock() instanceof DoorBlock && n.getValue(DoorBlock.FACING).getAxis() == f.getAxis()) {
                    done.add(d.relative(side).immutable());
                }
            }
            done.add(d);
            int a = sky(level, d, f), b = sky(level, d, f.getOpposite());
            Direction out1;
            if (a < 0 && b < 0) {
                continue; // between rooms
            } else if (b < 0 || a >= 0 && a < b) {
                out1 = f;
            } else if (a < 0 || b < a) {
                out1 = f.getOpposite();
            } else {
                out1 = box.isInside(d.relative(f)) ? f.getOpposite() : f;
            }
            out.add(new BlockPos[] {d, new BlockPos(out1.get3DDataValue(), 0, 0)});
        }
        return out;
    }

    /** How many steps out of a door (that way) the sky shows, or -1 if a wall or roof comes first. */
    private static int sky(ServerLevel level, BlockPos door, Direction dir) {
        for (int i = 1; i <= 4; i++) {
            BlockPos head = door.relative(dir, i).above();
            BlockState s = level.getBlockState(head);
            if (!s.getCollisionShape(level, head).isEmpty()) {
                return -1;
            }
            if (level.canSeeSky(head)) {
                return i;
            }
        }
        return -1;
    }

    // ---------------------------------------------------------------- putting a sign up

    private static boolean open(ServerLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return (s.isAir() || s.is(BlockTags.REPLACEABLE)) && s.getFluidState().isEmpty();
    }

    /** The standing (or ceiling) block of a sign item, or null. */
    private static Block standing(String id) {
        Item it = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(id));
        return it instanceof BlockItem bi && (bi.getBlock() instanceof StandingSignBlock
                || bi.getBlock() instanceof CeilingHangingSignBlock) ? bi.getBlock() : null;
    }

    /** The wall block of a sign item (wall sign or wall hanging sign), or null. */
    private static Block wall(String id) {
        Item it = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(id));
        if (it == null || it == Items.AIR) {
            return null;
        }
        Block w = WALL.computeIfAbsent(it, k -> {
            for (Block b : BuiltInRegistries.BLOCK) {
                if ((b instanceof WallSignBlock || b instanceof WallHangingSignBlock) && b.asItem() == k) {
                    return b;
                }
            }
            return Blocks.AIR;
        });
        return w == Blocks.AIR ? null : w;
    }

    static boolean signItem(Item it) {
        return it instanceof BlockItem bi && (bi.getBlock() instanceof StandingSignBlock
                || bi.getBlock() instanceof CeilingHangingSignBlock);
    }

    /** Puts a sign up by a door; where it went, or null if there's no room. */
    private static BlockPos put(ServerLevel level, BlockPos door, Direction out, String item) {
        Block st = standing(item), wl = wall(item);
        if (st == null || out == null) {
            return null;
        }
        List<BlockPos> spots = new ArrayList<>();
        List<BlockState> states = new ArrayList<>();
        if (st instanceof CeilingHangingSignBlock) {
            // right above the door if there's room; else one out from it, under what's above or off the wall
            BlockPos a = door.above(2), b = a.relative(out);
            spots.add(a);
            states.add(ceiling(level, st, a, out));
            spots.add(b);
            states.add(ceiling(level, st, b, out));
            if (wl != null) {
                spots.add(b);
                states.add(wl.defaultBlockState().setValue(WallHangingSignBlock.FACING, out.getClockWise()));
            }
        } else if (wl != null) {
            for (Direction side : new Direction[] {out.getClockWise(), out.getCounterClockWise()}) {
                spots.add(door.above().relative(out).relative(side));
                states.add(wl.defaultBlockState().setValue(WallSignBlock.FACING, out));
            }
            spots.add(door.above(2).relative(out));
            states.add(wl.defaultBlockState().setValue(WallSignBlock.FACING, out));
        }
        for (int i = 0; i < spots.size(); i++) {
            BlockPos at = spots.get(i);
            BlockState s = states.get(i);
            if (open(level, at) && s.canSurvive(level, at)) {
                level.setBlock(at, s, 3);
                return at;
            }
        }
        return null;
    }

    private static BlockState ceiling(ServerLevel level, Block st, BlockPos at, Direction out) {
        BlockPos up = at.above();
        boolean full = Block.isFaceFull(level.getBlockState(up).getCollisionShape(level, up), Direction.DOWN);
        return st.defaultBlockState().setValue(CeilingHangingSignBlock.ROTATION, RotationSegment.convertToSegment(out))
                .setValue(CeilingHangingSignBlock.ATTACHED, !full);
    }

    // ---------------------------------------------------------------- mending and lookups

    private static Placed at(ServerLevel level, BlockPos pos) {
        if (LifeState.data.signs == null) {
            return null;
        }
        String dim = level.dimension().location() + "|";
        for (var e : LifeState.data.signs.entrySet()) {
            if (!e.getKey().startsWith(dim) || e.getValue().placed == null) {
                continue;
            }
            for (Placed pl : e.getValue().placed.values()) {
                if (pl.x == pos.getX() && pl.y == pos.getY() && pl.z == pos.getZ()) {
                    return pl;
                }
            }
        }
        return null;
    }

    /** One of the village's signs (billed and mended like the rest of the village). */
    static boolean is(ServerLevel level, BlockPos pos) {
        return at(level, pos) != null;
    }

    /** A sign put back by the repair crews gets its words back. */
    static void restored(ServerLevel level, BlockPos pos) {
        if (LifeState.data.signs == null) {
            return;
        }
        String dim = level.dimension().location() + "|";
        for (var e : LifeState.data.signs.entrySet()) {
            if (!e.getKey().startsWith(dim) || e.getValue().placed == null) {
                continue;
            }
            for (Placed pl : e.getValue().placed.values()) {
                if (pl.x == pos.getX() && pl.y == pos.getY() && pl.z == pos.getZ()) {
                    Village v = e.getValue();
                    if (v.bStyle == null || v.rStyle == null || v.divider == null) {
                        continue; // an old save: written plain until the next morning check
                    }
                    write(level, pos, pl, v);
                    return;
                }
            }
        }
    }

    // ---------------------------------------------------------------- the Ledger page

    private static String itemName(String id) {
        Item it = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(id));
        return id.isEmpty() || it == null || it == Items.AIR ? "None" : new ItemStack(it).getHoverName().getString();
    }

    /** Sign style: how business and resident names are written, and the divider (Planner, Advisor or Elder). */
    static List<Net.Row> styleRows(ServerLevel level, BlockPos bell, ServerPlayer viewer) {
        return styleRows(level, bell, of(level, bell), viewer);
    }

    private static List<Net.Row> styleRows(ServerLevel level, BlockPos bell, Village v, ServerPlayer viewer) {
        boolean can = viewer != null && Roles.can(level, bell, viewer, Roles.PLANNER);
        String deny = Roles.needRole(Roles.PLANNER);
        List<Net.Row> out = new ArrayList<>();
        for (String k : new String[] {"b", "r"}) {
            out.add(Net.divider(k.equals("b") ? "Business names" : "Resident names"));
            Style st = k.equals("b") ? v.bStyle : v.rStyle;
            String who = k.equals("b") ? "Business names" : "Resident names";
            out.add(new Net.Row(who + ": " + st.describe(), k.equals("b") ? "The trade or building name on a sign"
                    : "The names on homes and players' houses", st.color.isEmpty() ? List.of() : List.of("minecraft:"
                    + st.color + "_dye"), "Colour", can ? "sign:col:" + k : deny));
            out.add(new Net.Row("   Bold", "", List.of(), st.bold ? "On" : "Off", can ? "sign:bold:" + k : deny));
            out.add(new Net.Row("   Italics", "", List.of(), st.italic ? "On" : "Off", can ? "sign:ital:" + k : deny));
            out.add(new Net.Row("   Glowing", "Glow lights up the whole sign", List.of(), st.glow ? "On" : "Off",
                    can ? "sign:glow:" + k : deny));
        }
        out.add(Net.divider("Divider"));
        out.add(new Net.Row("Divider: " + (v.divider.isEmpty() ? "(none)" : v.divider), "The line under a business's name",
                List.of(), "Edit", can ? "sign:div" : deny));
        return out;
    }

    static List<Net.Row> rows(ServerLevel level, BlockPos bell) {
        return rows(level, bell, null);
    }

    static List<Net.Row> rows(ServerLevel level, BlockPos bell, ServerPlayer viewer) {
        Village v = of(level, bell);
        BlockPos main = Crimes.main(level, bell);
        List<Net.Row> out = new ArrayList<>();
        out.add(new Net.Row("Business sign: " + itemName(v.business), "Workshops and other buildings",
                v.business.isEmpty() ? List.of() : List.of(v.business), "", ""));
        out.add(new Net.Row("Resident sign: " + itemName(v.resident), "Homes, and players' houses",
                v.resident.isEmpty() ? List.of() : List.of(v.resident), "", ""));
        out.add(new Net.Row("Sign style", "Business " + v.bStyle.describe() + " · Residents " + v.rStyle.describe()
                + " · Divider " + (v.divider.isEmpty() ? "(none)" : v.divider), List.of("minecraft:glow_ink_sac"), "Edit",
                "goto:" + Ledger.SIGN_STYLE));
        Map<String, Placed> byBuilding = new LinkedHashMap<>();
        Map<String, Integer> count = new HashMap<>();
        for (Placed pl : v.placed.values()) {
            String k = pl.cx + "," + pl.cz;
            byBuilding.putIfAbsent(k, pl);
            count.merge(k, 1, Integer::sum);
        }
        out.add(Net.divider("Signs · " + v.placed.size()));
        if (byBuilding.isEmpty()) {
            out.add(new Net.Row(Net.CENTER, "No signs up yet · they go up each morning", List.of(), "", ""));
        }
        List<Map.Entry<String, Placed>> list = new ArrayList<>(byBuilding.entrySet());
        list.sort((a, b) -> Double.compare(dist(main, a.getValue()), dist(main, b.getValue())));
        for (var e : list) {
            Placed pl = e.getValue();
            int n = count.get(e.getKey());
            double dx = pl.cx - main.getX(), dz = pl.cz - main.getZ();
            int d = (int) Math.round(Math.sqrt(dx * dx + dz * dz));
            String where = d < 6 ? "by the bell" : "~" + d + " blocks " + Expeditions.direction(Math.atan2(dx, -dz));
            String view = pl.x0 == 0 && pl.x1 == 0 && pl.z0 == 0 && pl.z1 == 0
                    ? Net.view(pl.cx - 6, pl.y - 2, pl.cz - 6, pl.cx + 6, pl.y + 8, pl.cz + 6)
                    : Net.view(pl.x0, pl.y0, pl.z0, pl.x1, pl.y1, pl.z1);
            out.add(new Net.Row(pl.summary, pl.building + " · " + where + (n > 1 ? " · " + n + " doors" : ""),
                    List.of(pl.item), "", "").withView(view));
        }
        return out;
    }

    /** A tour of the village's buildings, round the bell ("cam:t:box;box;..."), or empty. */
    static String tour(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        List<Bldg> bs = new ArrayList<>(buildings(level, main));
        bs.sort((a, b) -> Double.compare(angle(main, a.box()), angle(main, b.box())));
        List<String> out = new ArrayList<>();
        for (Bldg b : bs.subList(0, Math.min(40, bs.size()))) {
            BoundingBox x = b.box();
            out.add(x.minX() + "," + x.minY() + "," + x.minZ() + "," + x.maxX() + "," + x.maxY() + "," + x.maxZ());
        }
        return out.isEmpty() ? "" : "cam:t:" + String.join(";", out);
    }

    /** The village from above: over the bell, high enough to take in every building ("cam:v:x,y,z,r"). */
    static String above(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        double r = 40;
        for (Bldg b : buildings(level, main)) {
            BoundingBox x = b.box();
            for (int[] c : new int[][] {{x.minX(), x.minZ()}, {x.maxX(), x.minZ()}, {x.minX(), x.maxZ()}, {x.maxX(), x.maxZ()}}) {
                r = Math.max(r, Math.hypot(c[0] - main.getX(), c[1] - main.getZ()));
            }
        }
        return "cam:v:" + main.getX() + "," + main.getY() + "," + main.getZ() + "," + (int) Math.min(160, r + 6);
    }

    private static double angle(BlockPos main, BoundingBox x) {
        return Math.atan2(x.getCenter().getX() - main.getX(), -(x.getCenter().getZ() - main.getZ()));
    }

    private static double dist(BlockPos main, Placed pl) {
        return Math.hypot(pl.cx - main.getX(), pl.cz - main.getZ());
    }

    static List<Net.Row> buttons(boolean planner) {
        return List.of(new Net.Row("Choose Signs", "", List.of(), "", planner ? "sign:edit" : Roles.needRole(Roles.PLANNER)),
                new Net.Row("Update Signs", "", List.of(), "", planner ? "sign:now" : Roles.needRole(Roles.PLANNER)));
    }

    /** A Signage page action; true to show the page again. */
    static boolean action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        if (!Roles.can(level, bell, p, Roles.PLANNER)) {
            return false;
        }
        if (action.equals("sign:edit")) {
            openEditor(p, level, bell);
            return false;
        }
        Village v = of(level, bell);
        if (action.startsWith("sign:bold:") || action.startsWith("sign:ital:") || action.startsWith("sign:glow:")) {
            Style st = action.endsWith(":r") ? v.rStyle : v.bStyle;
            switch (action.substring(5, 9)) {
                case "bold" -> st.bold = !st.bold;
                case "ital" -> st.italic = !st.italic;
                default -> st.glow = !st.glow;
            }
            refresh(level, bell);
            return true;
        }
        if (action.startsWith("sign:col:")) {
            String k = action.substring(9);
            STYLING.put(p.getUUID(), k);
            EDITING.put(p.getUUID(), new Edit(level.dimension().location().toString(), bell));
            Style st = k.equals("r") ? v.rStyle : v.bStyle;
            List<Net.Option> opts = new ArrayList<>();
            opts.add(new Net.Option("plain", "Plain", "The sign's own text colour.", List.of()));
            for (DyeColor d : DyeColor.values()) {
                opts.add(new Net.Option(d.getName(), dyeName(d.getName()), "Names written in " + dyeName(d.getName())
                        .toLowerCase(java.util.Locale.ROOT) + ".", List.of("minecraft:" + d.getName() + "_dye")));
            }
            Net.ask(p, new Net.Ask("signcolor", (k.equals("r") ? "Resident" : "Business") + " Name Colour",
                    "How " + (k.equals("r") ? "residents' names" : "business and building names") + " are written.",
                    "", "", opts, st.color.isEmpty() ? "plain" : st.color));
            return false;
        }
        if (action.equals("sign:div")) {
            EDITING.put(p.getUUID(), new Edit(level.dimension().location().toString(), bell));
            Net.ask(p, new Net.Ask("signdivider", "Sign Divider", "The line under a business's name (up to " + W
                    + " characters). Leave it empty for no line.", "Divider", v.divider,
                    List.of(new Net.Option("use", "Use this text", "Signs are rewritten right away."),
                            new Net.Option("default", "Default: " + DEF_DIVIDER, "Back to the usual line.")), "use"));
            return false;
        }
        if (action.equals("sign:now")) {
            int n = refresh(level, bell);
            of(level, bell).day = level.getDayTime() / 24000L;
            Works.say(p, n == 0 ? "The signs are all up to date." : Msg.g(n + (n == 1 ? " sign" : " signs")) + " put up or rewritten.",
                    ChatFormatting.GOLD);
            return true;
        }
        return false;
    }

    static void openEditor(ServerPlayer p, ServerLevel level, BlockPos bell) {
        EDITING.put(p.getUUID(), new Edit(level.dimension().location().toString(), bell));
        Village v = of(level, bell);
        List<String> free = new ArrayList<>();
        for (Item it : BuiltInRegistries.ITEM) {
            if (signItem(it)) {
                free.add(BuiltInRegistries.ITEM.getKey(it).toString());
            }
        }
        free.sort((a, b) -> {
            boolean ha = a.contains("hanging"), hb = b.contains("hanging");
            return ha != hb ? (ha ? 1 : -1) : a.compareTo(b);
        });
        Net.edit(p, new Net.Profiles(Standing.placeName(level, bell) + ": Signage", 0, List.of(v.business, v.resident),
                List.of(DEF_BUSINESS, DEF_RESIDENT), free, List.of()));
    }

    private static void colorPicked(ServerPlayer p, String choice) {
        Edit e = EDITING.get(p.getUUID());
        String k = STYLING.remove(p.getUUID());
        ServerLevel level = p.serverLevel();
        if (e == null || k == null || !e.dim().equals(level.dimension().location().toString())) {
            return;
        }
        if (!choice.isEmpty() && Roles.can(level, e.bell(), p, Roles.PLANNER)
                && (choice.equals("plain") || DyeColor.byName(choice, null) != null)) {
            Village v = of(level, e.bell());
            (k.equals("r") ? v.rStyle : v.bStyle).color = choice.equals("plain") ? "" : choice;
            refresh(level, e.bell());
        }
        Ledger.show(level, e.bell(), p, Ledger.SIGN_STYLE);
    }

    private static void dividerPicked(ServerPlayer p, String choice, String text) {
        Edit e = EDITING.get(p.getUUID());
        ServerLevel level = p.serverLevel();
        if (e == null || !e.dim().equals(level.dimension().location().toString())) {
            return;
        }
        if (!choice.isEmpty() && Roles.can(level, e.bell(), p, Roles.PLANNER)) {
            Village v = of(level, e.bell());
            String d = choice.equals("default") ? DEF_DIVIDER : text == null ? "" : text.replaceAll("[\\p{Cntrl}§]", "").trim();
            v.divider = cut(d);
            refresh(level, e.bell());
        }
        Ledger.show(level, e.bell(), p, Ledger.SIGN_STYLE);
    }

    private static void saved(ServerPlayer p, String choice) {
        Edit e = EDITING.get(p.getUUID());
        ServerLevel level = p.serverLevel();
        if (e == null || !e.dim().equals(level.dimension().location().toString()) || !Roles.can(level, e.bell(), p, Roles.PLANNER)) {
            return;
        }
        String[] f = choice.split("\n", -1);
        if (f.length != 2) {
            return;
        }
        for (String id : f) {
            if (!id.isEmpty() && !signItem(BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(id)))) {
                return;
            }
        }
        Village v = of(level, e.bell());
        v.business = f[0];
        v.resident = f[1];
        int n = refresh(level, e.bell());
        Works.say(p, "Signage saved" + (n > 0 ? ": " + Msg.g(n + (n == 1 ? " sign" : " signs")) + " changed." : "."),
                ChatFormatting.GOLD);
    }
}
