package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.level.BlockEvent;

/**
 * The village jail. Every village has its builders put up three cells (iron bars round a 2x2 room, two high, with a
 * floor and a roof of its most common building block) somewhere quiet 20-45 blocks from the bell, as Prison Cells, the
 * built-in Auxiliary design; a Prison Cell a player marks joins the jail too once it's up. Marshals can also mark cells
 * they've built themselves with the Rallying Flag. A guard or golem blow that would leave a player on 2 health or less
 * throws them in a free cell instead (the middle default cell is kept for players); a guard comes along to read their
 * fines: pay and walk free, refuse (or can't) and be banished. Breaking the bars or roof is breaking out.
 */
final class Jails {
    private Jails() {
    }

    /** A cell: its room's low corner (the 2x2x2 of air), and who's in it. */
    static final class Cell {
        int x, y, z;
        /** The room's size (width along x, depth along z, height). */
        int w = 2, d = 2, h = 2;
        /** One of the village's own (it mends them), and the one kept for players. */
        boolean auto, reserved;
        /** The prisoner: UUID, name, and "player" or the entity type's id. */
        String who = "", name = "", kind = "";
        long since;
        /**
         * A player's stay: 0 waiting for a guard, 1 a guard on the way, 2 fines read, 3 serving their time (a guard looks
         * in now and then); when the next step (or patrol) falls due.
         */
        int stage;
        long due;
        String guard = "";
        /** On patrol: when the guard looking in walks off again (0 = not there yet). */
        long leave;
        /** Serving time: the day-time when the hour now being served began (-1 not yet); when they were last seen. */
        long hour = -1, seen;
        /** What the prisoner killed in the village: "villager", "guard", "golem", "livestock". */
        List<String> kills = new ArrayList<>();
        /**
         * A zombie villager's cure: the day the cleric comes (-1 not set), 0 waiting / 1 potion thrown / 2 being cured,
         * and when the next step falls due (or when the cleric set out).
         */
        long cureDay = -1, cureAt;
        int cure;

        boolean empty() {
            return who == null || who.isEmpty();
        }

        boolean player() {
            return "player".equals(kind);
        }

        void free() {
            who = "";
            name = "";
            kind = "";
            stage = 0;
            guard = "";
            kills = new ArrayList<>();
            cureDay = -1;
            cureAt = 0;
            cure = 0;
        }

        boolean zombieVillager() {
            return "minecraft:zombie_villager".equals(kind);
        }

        BlockPos room() {
            return new BlockPos(x, y, z);
        }

        Vec3 centre() {
            return new Vec3(x + w / 2.0, y, z + d / 2.0);
        }

        /** Part of this cell's floor, bars or roof. */
        boolean shell(BlockPos p) {
            int dx = p.getX() - x, dy = p.getY() - y, dz = p.getZ() - z;
            if (dx < -1 || dx > w || dy < -1 || dy > h || dz < -1 || dz > d) {
                return false;
            }
            return !(dx >= 0 && dx < w && dz >= 0 && dz < d && dy >= 0 && dy < h);
        }
    }

    /** A village's jail: its cells, and what its own are built of. */
    static final class Book {
        List<Cell> cells = new ArrayList<>();
        String block = "";
        boolean made;
        long nextTry;
        /** The day its last Trial Day was held. */
        long trialDone = -1;
        /** Pickaxes and axes taken off repeat escapees (by player UUID, saved stacks), kept in the supplies. */
        Map<String, List<String>> tools = new HashMap<>();
    }

    private static final Random RNG = new Random();

    static Book of(String vk) {
        return LifeState.data.jails.computeIfAbsent(vk, k -> new Book());
    }

    /** Does this box (inclusive) touch any jail cell's floor, bars or roof in this dimension? */
    static boolean overlaps(ServerLevel level, int x0, int y0, int z0, int x1, int y1, int z1) {
        String dim = level.dimension().location() + "|";
        for (var en : LifeState.data.jails.entrySet()) {
            if (!en.getKey().startsWith(dim)) {
                continue;
            }
            for (Cell c : en.getValue().cells) {
                if (x0 <= c.x + c.w && x1 >= c.x - 1 && y0 <= c.y + c.h && y1 >= c.y - 1 && z0 <= c.z + c.d
                        && z1 >= c.z - 1) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- who's held

    /** Each jailed player's cell ("vk#x,y,z"), rebuilt from the books after a load. */
    private static final Map<UUID, String> HELD = new HashMap<>();
    private static Object indexed;
    /** Jailed players with their fines read and a guard waiting on an answer (for the "@jail" chat). */
    private static volatile Set<UUID> asked = Set.of();

    private static void index() {
        if (indexed == LifeState.data) {
            return;
        }
        indexed = LifeState.data;
        HELD.clear();
        for (var en : LifeState.data.jails.entrySet()) {
            for (Cell c : en.getValue().cells) {
                if (!c.empty() && c.player()) {
                    try {
                        HELD.put(UUID.fromString(c.who), key(en.getKey(), c));
                        c.stage = Math.min(c.stage, 0); // after a reload the guard comes round again
                    } catch (IllegalArgumentException ignored) {
                        c.free();
                    }
                }
            }
        }
    }

    private static String key(String vk, Cell c) {
        return vk + "#" + c.x + "," + c.y + "," + c.z;
    }

    private record Loc(String vk, Book book, Cell cell) {
    }

    private static Loc find(String key) {
        int h = key.lastIndexOf('#');
        String vk = key.substring(0, h);
        Book b = LifeState.data.jails.get(vk);
        if (b == null) {
            return null;
        }
        String at = key.substring(h + 1);
        for (Cell c : b.cells) {
            if ((c.x + "," + c.y + "," + c.z).equals(at)) {
                return new Loc(vk, b, c);
            }
        }
        return null;
    }

    /** In a cell right now: guards and golems leave them be. */
    static boolean held(LivingEntity p) {
        index();
        return HELD.containsKey(p.getUUID());
    }

    /** Jailed, fines read, a guard waiting for an answer: chat starts with "@jail". Safe from any thread. */
    static boolean asked(UUID p) {
        return asked.contains(p);
    }

    // ---------------------------------------------------------------- the ticks

    static void tick(MinecraftServer srv) {
        if (!LifeSettings.get().jails) {
            return;
        }
        int t = srv.getTickCount();
        if (t % 20 == 7) {
            index();
            hold(srv);
            prisoners(srv);
        }
        if (t % 200 == 57) {
            villages(srv, t % 600 == 57);
        }
    }

    /** Villages near players: their jail put up once there's a spot, and their own cells kept mended. */
    private static void villages(MinecraftServer srv, boolean mend) {
        Set<String> seen = new HashSet<>();
        for (ServerLevel level : srv.getAllLevels()) {
            for (ServerPlayer p : level.players()) {
                BlockPos bell = Crimes.bell(level, p.blockPosition(), 96);
                if (bell == null) {
                    continue;
                }
                BlockPos main = Crimes.main(level, bell);
                String vk = Builds.vkey(level, main);
                if (!seen.add(vk) || !level.hasChunkAt(main)) {
                    continue;
                }
                Book b = of(vk);
                long now = level.getGameTime();
                if (!b.made && now >= b.nextTry && !Settlements.dayOne(level, main)) {
                    if (!build(level, main, b)) {
                        b.nextTry = now + 2400; // two minutes on, the land round about may be loaded, or cleared
                    }
                    LifeState.save();
                }
                if (mend) {
                    mend(level, b);
                }
            }
        }
    }

    /** A closed village's jail goes up before anyone arrives (its wall too): put up now if it can be. */
    static void ensure(ServerLevel level, BlockPos main) {
        if (!LifeSettings.get().jails) {
            return;
        }
        Book b = of(Builds.vkey(level, main));
        long now = level.getGameTime();
        if (!b.made && now >= b.nextTry) {
            if (!build(level, main, b)) {
                b.nextTry = now + 600;
            }
            LifeState.save();
        }
    }

    // ---------------------------------------------------------------- putting up the village's own cells

    /** Natural ground (where the cells may go, and what isn't a building block). */
    private static boolean ground(BlockState s) {
        return s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(Blocks.GRAVEL)
                || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.SNOW) || s.is(Blocks.SANDSTONE) || s.is(BlockTags.TERRACOTTA)
                || s.is(Blocks.CLAY) || s.is(Blocks.MOSS_BLOCK) || s.is(BlockTags.ICE);
    }

    private static boolean open(BlockState s) {
        return s.isAir() || s.is(BlockTags.REPLACEABLE) || s.is(BlockTags.FLOWERS) || s.is(BlockTags.SAPLINGS);
    }

    /** The village's most common building block (its houses' planks, cobblestone, sandstone...). */
    static BlockState material(ServerLevel level, BlockPos main) {
        Map<Block, Integer> n = new HashMap<>();
        for (int dx = -40; dx <= 40; dx += 2) {
            for (int dz = -40; dz <= 40; dz += 2) {
                if (dx * dx + dz * dz > 1600 || !level.hasChunkAt(main.offset(dx, 0, dz))) {
                    continue;
                }
                for (int y = main.getY() - 4; y <= main.getY() + 10; y++) {
                    BlockPos q = new BlockPos(main.getX() + dx, y, main.getZ() + dz);
                    BlockState s = level.getBlockState(q);
                    if (s.isAir() || !s.getFluidState().isEmpty() || s.hasBlockEntity() || ground(s) || s.is(BlockTags.LOGS)
                            || s.is(BlockTags.LEAVES) || s.is(Blocks.HAY_BLOCK) || s.is(Blocks.GLASS) || s.is(BlockTags.WOOL)
                            || s.is(Blocks.DIRT_PATH) || s.is(Blocks.FARMLAND) || s.is(Blocks.SMOOTH_SANDSTONE) && Builds.isRoad(level, q)
                            || s.is(Blocks.PUMPKIN) || s.is(Blocks.MELON) || s.is(Blocks.BELL) || !s.isCollisionShapeFullBlock(level, q)) {
                        continue;
                    }
                    n.merge(s.getBlock(), 1, Integer::sum);
                }
            }
        }
        Block best = null;
        int most = 0;
        for (var en : n.entrySet()) {
            if (en.getValue() > most) {
                best = en.getKey();
                most = en.getValue();
            }
        }
        if (best == null || most < 8) {
            String st = Builds.styleOf(level, main);
            return st != null && st.contains("desert") ? Blocks.CUT_SANDSTONE.defaultBlockState()
                    : Blocks.COBBLESTONE.defaultBlockState();
        }
        return best.defaultBlockState();
    }

    /** A spot for one cell: its 4x4 corner, its floor height, how good it is (lower is better). */
    private record Site(int ox, int oz, int y0, double score) {
    }

    /** Most blocks a cell may clear (plants, a tree's trunk and leaves, a hump of earth) to fit. */
    private static final int CLEAR_MAX = 16;

    /** Why spots were turned down, for the log when none fits: unloaded, palisade, footprint, overhead, slope, border, taken. */
    private static final int[] WHY = new int[7];
    /** The ground blocks turned down as not natural, by id (the log names the commonest when no spot is found). */
    private static final Map<String, Integer> NOT_GROUND = new HashMap<>();
    /** The blocks overhead that turned spots down (or "too much to dig"), for the same log line. */
    private static final Map<String, Integer> OVERHEAD = new HashMap<>();
    /** The built blocks round about that turned spots down, for the same log line. */
    private static final Map<String, Integer> BORDER = new HashMap<>();
    private static final Set<String> TOLD_NO_SITE = new HashSet<>();

    /** Something built at the top of the ground here: a wall, fence, workstation, or a block standing on it. */
    private static boolean built(ServerLevel level, BlockPos g, BlockState gs) {
        if (gs.hasBlockEntity() || gs.is(BlockTags.FENCES) || gs.is(BlockTags.WALLS) || gs.is(BlockTags.FENCE_GATES)
                || !gs.isCollisionShapeFullBlock(level, g) && !gs.is(BlockTags.LOGS) && !Palisades.terrainSlab(gs)) {
            BORDER.merge(BuiltInRegistries.BLOCK.getKey(gs.getBlock()).toString(), 1, Integer::sum);
            return true;
        }
        BlockPos u = g.above();
        BlockState up = level.getBlockState(u);
        // grass, ferns and flowers of any mod (nothing to bump into), or a slab of Terrain Slabs, are the wild
        if (open(up) || soft(up) || Palisades.terrainSlab(up) || up.getCollisionShape(level, u).isEmpty()
                && !up.hasBlockEntity() && up.getFluidState().isEmpty()) {
            return false;
        }
        BORDER.merge(BuiltInRegistries.BLOCK.getKey(up.getBlock()).toString() + " on top", 1, Integer::sum);
        return true;
    }

    /** What a cell may clear away: plants, trees, snow, natural earth and stone. */
    private static boolean soft(BlockState s) {
        return open(s) || s.is(BlockTags.LOGS) || s.is(BlockTags.LEAVES) || ground(s) || s.is(Blocks.SNOW)
                || s.is(Blocks.PUMPKIN) || s.is(Blocks.MELON) || s.is(Blocks.CACTUS) || s.is(Blocks.SUGAR_CANE)
                || s.is(Blocks.BAMBOO) || s.is(Blocks.MOSS_CARPET) || s.is(Blocks.VINE);
    }

    /** One cell: 4x4 (a 2x2 room inside bars), on natural ground or close to it. */
    private static Site site(ServerLevel level, BlockPos main, int ox, int oz, Settlements.Settlement wall, List<Cell> taken) {
        if (!level.hasChunkAt(new BlockPos(ox - 2, 0, oz - 2)) || !level.hasChunkAt(new BlockPos(ox + 5, 0, oz + 5))
                || !level.hasChunkAt(new BlockPos(ox - 2, 0, oz + 5)) || !level.hasChunkAt(new BlockPos(ox + 5, 0, oz - 2))) {
            WHY[0]++;
            return null;
        }
        for (Cell c : taken) {
            // keep a block of ground between cells (a cell's 4x4 starts one before its room)
            if (ox <= c.x + 3 && ox + 3 >= c.x - 2 && oz <= c.z + 3 && oz + 3 >= c.z - 2) {
                WHY[6]++;
                return null;
            }
        }
        if (wall != null && wall.wallR > 0) {
            for (int[] k : new int[][] {{ox, oz}, {ox + 3, oz}, {ox, oz + 3}, {ox + 3, oz + 3}}) {
                if (Math.hypot(k[0] - wall.x, k[1] - wall.z) > wall.wallR - 5) {
                    WHY[1]++;
                    return null; // inside the palisade, and clear of it
                }
            }
        }
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (int x = ox; x < ox + 4; x++) {
            for (int z = oz; z < oz + 4; z++) {
                BlockPos g = Builds.groundAtPublic(level, x, z);
                BlockState gs = level.getBlockState(g);
                if (Palisades.terrainSlab(gs)) {
                    g = g.below(); // Terrain Slabs' smoothing: the ground is under it (the cell's floor replaces it)
                    gs = level.getBlockState(g);
                }
                // vanilla ground, or any mod's natural stone, dirt or sand (as houses allow)
                boolean natural = ground(gs) || Builds.groundOk(level, g, gs);
                if (!gs.getFluidState().isEmpty() || !natural || Builds.isRoad(level, g) || Builds.inside(level, g)
                        || Palisades.colY(level, main, x, z) != Integer.MIN_VALUE) {
                    WHY[2]++;
                    String why = !gs.getFluidState().isEmpty() ? "water" : !natural
                            ? BuiltInRegistries.BLOCK.getKey(gs.getBlock()).toString() : Builds.isRoad(level, g) ? "road"
                            : Builds.inside(level, g) ? "building" : "palisade";
                    NOT_GROUND.merge(why, 1, Integer::sum);
                    return null;
                }
                lo = Math.min(lo, g.getY());
                hi = Math.max(hi, g.getY());
            }
        }
        if (hi - lo > 4 || Math.abs(hi - main.getY()) > 20) {
            WHY[4]++;
            return null;
        }
        int y0 = lo + (hi - lo + 1) / 2; // the floor: humps cut down, hollows made up
        int clear = 0;
        for (int x = ox; x < ox + 4; x++) {
            for (int z = oz; z < oz + 4; z++) {
                for (int y = y0 + 1; y <= y0 + 5; y++) {
                    BlockState s = level.getBlockState(new BlockPos(x, y, z));
                    if (s.isAir() || s.is(BlockTags.REPLACEABLE)) {
                        continue;
                    }
                    BlockPos at = new BlockPos(x, y, z);
                    if (s.getCollisionShape(level, at).isEmpty() && !s.hasBlockEntity() && s.getFluidState().isEmpty()) {
                        continue; // grass, ferns and flowers of any mod: cut away
                    }
                    if (!soft(s) && !Builds.groundOk(level, at, s) && !Palisades.terrainSlab(s) || s.hasBlockEntity()
                            || !s.getFluidState().isEmpty()) {
                        WHY[3]++;
                        OVERHEAD.merge(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString(), 1, Integer::sum);
                        return null; // something built overhead
                    }
                    // leaves and vines are cut away freely (a jungle canopy); logs, earth and stone are dug, a few
                    boolean leafy = s.is(BlockTags.LEAVES) || s.is(Blocks.VINE) || s.is(Blocks.MOSS_CARPET);
                    if (!open(s) && !leafy && ++clear > CLEAR_MAX) {
                        WHY[3]++;
                        OVERHEAD.merge("too much to dig", 1, Integer::sum);
                        return null;
                    }
                }
            }
        }
        // a block of room round it: nothing built there, and the land not falling away; a street alongside is good
        int road = 0;
        for (int x = ox - 1; x <= ox + 4; x++) {
            for (int z = oz - 1; z <= oz + 4; z++) {
                if (x >= ox && x < ox + 4 && z >= oz && z < oz + 4) {
                    continue;
                }
                BlockPos g = Builds.groundAtPublic(level, x, z);
                if (Builds.isRoad(level, g)) {
                    road++;
                    continue;
                }
                BlockState gs = level.getBlockState(g);
                if (Palisades.terrainSlab(gs)) {
                    g = g.below();
                    gs = level.getBlockState(g);
                }
                String why = Math.abs(g.getY() - y0) > 3 ? "uneven ground" : !gs.getFluidState().isEmpty() && g.getY() >= y0
                        ? "water" : gs.is(Blocks.FARMLAND) ? "farmland" : Builds.inside(level, g) ? "a building" : null;
                if (why != null) {
                    BORDER.merge(why, 1, Integer::sum);
                }
                if (why != null || built(level, g, gs)) {
                    WHY[5]++;
                    return null;
                }
            }
        }
        double dist = Math.hypot(ox + 2 - main.getX(), oz + 2 - main.getZ());
        double near = 0;
        for (Cell c : taken) {
            if (c.auto) {
                near = near == 0 ? Math.hypot(ox + 1 - c.x, oz + 1 - c.z) : Math.min(near, Math.hypot(ox + 1 - c.x, oz + 1 - c.z));
            }
        }
        double score = (hi - lo) * 1.5 + clear * 0.5 + Math.abs(dist - 30) * 0.2 - Math.min(road, 4) * 1.5 + near * 0.6;
        return new Site(ox, oz, y0, score);
    }

    /**
     * Anything alive caught where a new cell went up (a hay golem dozing there, a cat) is moved out to the nearest safe
     * ground round it: something firm underfoot, room to stand, no water, and not in any cell.
     */
    private static void evict(ServerLevel level, Site s, List<Cell> cells) {
        AABB box = new AABB(s.ox(), s.y0() - 1, s.oz(), s.ox() + 4, s.y0() + 6, s.oz() + 4);
        List<LivingEntity> caught = level.getEntitiesOfClass(LivingEntity.class, box, LivingEntity::isAlive);
        if (caught.isEmpty()) {
            return;
        }
        BlockPos spot = null;
        double bd = Double.MAX_VALUE;
        double cx = s.ox() + 2, cz = s.oz() + 2;
        for (int r = 1; r <= 5 && spot == null; r++) {
            for (int x = s.ox() - r; x <= s.ox() + 3 + r; x++) {
                for (int z = s.oz() - r; z <= s.oz() + 3 + r; z++) {
                    if (x > s.ox() - r && x < s.ox() + 3 + r && z > s.oz() - r && z < s.oz() + 3 + r) {
                        continue; // only this ring
                    }
                    boolean inCell = false;
                    for (Cell c : cells) {
                        inCell |= x >= c.x - 1 && x <= c.x + 2 && z >= c.z - 1 && z <= c.z + 2;
                    }
                    if (inCell) {
                        continue;
                    }
                    BlockPos g = Builds.groundAtPublic(level, x, z);
                    BlockPos feet = g.above();
                    BlockState under = level.getBlockState(g);
                    if (!under.isFaceSturdy(level, g, net.minecraft.core.Direction.UP) || !under.getFluidState().isEmpty()
                            || Math.abs(feet.getY() - (s.y0() + 1)) > 3) {
                        continue;
                    }
                    boolean room = true;
                    for (int k = 0; k <= 1; k++) {
                        BlockPos q = feet.above(k);
                        BlockState qs = level.getBlockState(q);
                        room &= qs.getCollisionShape(level, q).isEmpty() && qs.getFluidState().isEmpty();
                    }
                    double d = (x + 0.5 - cx) * (x + 0.5 - cx) + (z + 0.5 - cz) * (z + 0.5 - cz);
                    if (room && d < bd) {
                        bd = d;
                        spot = feet;
                    }
                }
            }
        }
        if (spot == null) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Nowhere safe to move {} out of the new cell at {},{},{}", caught.size(),
                    s.ox(), s.y0(), s.oz());
            return;
        }
        for (LivingEntity e : caught) {
            e.teleportTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
            if (e instanceof Mob m) {
                m.getNavigation().stop();
            }
            VillagesRebuilt.LOG.info("[villages_rebuilt] Moved {} out of the way of a new jail cell, to {}", e.getName().getString(),
                    spot.toShortString());
        }
    }

    /** The best spot for one more cell, or null. */
    private static Site bestSite(ServerLevel level, BlockPos main, Settlements.Settlement wall, List<Cell> taken, int reach) {
        Site best = null;
        for (int r = 18; r <= reach; r += 3) {
            int steps = 32;
            for (int a = 0; a < steps; a++) {
                double ang = a * 2 * Math.PI / steps + r * 0.37;
                int ox = main.getX() + (int) Math.round(Math.cos(ang) * r) - 2;
                int oz = main.getZ() + (int) Math.round(Math.sin(ang) * r) - 2;
                Site s = site(level, main, ox, oz, wall, taken);
                if (s != null && (best == null || s.score < best.score)) {
                    best = s;
                }
            }
        }
        return best;
    }

    /**
     * Marks the village's cells for its builders: three of them, each where a 4x4 patch can be had (clearing a few
     * plants, a tree or a hump of earth if need be), near one another. They go up block by block as Prison Cells (an
     * Auxiliary design), ahead of anything else on that page, and join the jail as each is finished. Whatever spot
     * can't be found now is tried again later.
     */
    private static boolean build(ServerLevel level, BlockPos main, Book b) {
        long own = b.cells.stream().filter(c -> c.auto).count();
        if (own >= 3) {
            b.made = true;
            return true;
        }
        Settlements.Settlement wall = Settlements.wall(level, main);
        int reach = wall != null && wall.wallR > 0 ? Math.max(42, Math.min(60, wall.wallR - 7)) : 42;
        String mat = cellBlock(level, main);
        java.util.Arrays.fill(WHY, 0);
        NOT_GROUND.clear();
        OVERHEAD.clear();
        BORDER.clear();
        List<Builds.Build> ordered = Builds.cellOrders(level, main);
        List<Cell> taken = new ArrayList<>(b.cells);
        for (Builds.Build o : ordered) {
            taken.add(roomOf(o));
        }
        List<Cell> made = new ArrayList<>();
        while (own + ordered.size() + made.size() < 3) {
            Site s = bestSite(level, main, wall, taken, reach);
            if (s == null) {
                break;
            }
            // the hollows under the floor made up, the room and a little headroom over the roof cleared
            int[] fill = new int[16];
            int below = 0;
            for (int x = 0; x < 4; x++) {
                for (int z = 0; z < 4; z++) {
                    BlockPos g = Builds.groundAtPublic(level, s.ox() + x, s.oz() + z);
                    fill[z * 4 + x] = Math.max(0, s.y0() - g.getY() - 1);
                    below = Math.max(below, fill[z * 4 + x]);
                }
            }
            Builds.Build o = Builds.orderAux(level, main, null, Auxiliary.cellDesign(mat, fill, below, 2),
                    new BlockPos(s.ox(), s.y0() - below, s.oz()), 0);
            if (!LifeSettings.get().houses) {
                Builds.buildNow(level, o); // the village doesn't build: up at once, as cells used to go
            }
            Cell c = new Cell();
            c.x = s.ox() + 1;
            c.z = s.oz() + 1;
            c.y = s.y0() + 1;
            made.add(c);
            taken.add(c);
        }
        String place = Standing.placeName(level, main);
        if (made.isEmpty()) {
            if (ordered.isEmpty() && TOLD_NO_SITE.add(Builds.vkey(level, main))) {
                VillagesRebuilt.LOG.info("[villages_rebuilt] No spot for a jail cell yet in {} (18-{} blocks out). Turned down for:"
                        + " unloaded {}, palisade {}, footprint not natural ground {}, overhead {}, slope {}, border built on {},"
                        + " too near a cell {}. Footprints turned down for: {}; overhead: {}; border: {}", place, reach, WHY[0], WHY[1], WHY[2], WHY[3],
                        WHY[4], WHY[5], WHY[6], NOT_GROUND.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                                .limit(5).map(en -> en.getKey() + " " + en.getValue()).toList(),
                        OVERHEAD.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                                .limit(5).map(en -> en.getKey() + " " + en.getValue()).toList(),
                        BORDER.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                                .limit(5).map(en -> en.getKey() + " " + en.getValue()).toList());
            }
            return false;
        }
        if (b.block.isEmpty()) {
            b.block = mat;
        }
        LifeState.save();
        for (Cell c : made) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} marked a jail cell to build at {},{},{} ({} blocks from the bell, {})",
                    place, c.x, c.y, c.z, (int) Math.round(Math.sqrt(main.distSqr(c.room()))), mat);
        }
        int far = (int) Math.round(Math.sqrt(main.distSqr(made.get(0).room())));
        String what = made.size() == 1 ? "a jail cell" : made.size() + " jail cells";
        for (ServerPlayer p : level.players()) {
            if (p.distanceToSqr(main.getX(), main.getY(), main.getZ()) < 128 * 128) {
                Works.say(p, Msg.b(place) + " has marked " + Msg.g(what) + " to build, about " + Msg.g(far + " blocks")
                        + " from the bell. ~~Its builders put them up before anything else on the Auxiliary page.~~",
                        ChatFormatting.GOLD);
            }
        }
        return false; // made once they're built
    }

    /** The block a village's jail cells are built of: its own (as before), else its most common building block. */
    static String cellBlock(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        Book b = LifeState.data.jails.get(Builds.vkey(level, main));
        if (b != null && !b.block.isEmpty() && BuiltInRegistries.BLOCK.get(ResourceLocation.parse(b.block)) != Blocks.AIR) {
            return b.block;
        }
        return BuiltInRegistries.BLOCK.getKey(material(level, main).getBlock()).toString();
    }

    /** Where a Prison Cell being built has its room: inside its 4x4, on the first layer that's cleared. */
    static Cell roomOf(Builds.Build o) {
        Auxiliary.Design d = o.aux;
        int cave = d.palette.indexOf("minecraft:cave_air"), ry = 1;
        for (int y = 0; y < d.sy; y++) {
            if (d.cells[(y * d.sz + 1) * d.sx + 1] == cave) {
                ry = y;
                break;
            }
        }
        Cell c = new Cell();
        c.x = o.ox + 1;
        c.y = o.oy + ry;
        c.z = o.oz + 1;
        return c;
    }

    /** A Prison Cell finished (the village's own, or one a player marked): it joins the jail, and is mended like the rest. */
    static void cellBuilt(ServerLevel level, Builds.Build o) {
        BlockPos main = Crimes.main(level, new BlockPos(o.bx, o.by, o.bz));
        Book b = of(Builds.vkey(level, main));
        Cell c = roomOf(o);
        for (Cell x : b.cells) {
            if (x.x == c.x && x.y == c.y && x.z == c.z) {
                return; // already one
            }
        }
        long own = b.cells.stream().filter(x -> x.auto).count();
        c.auto = true;
        c.reserved = own == 1 && b.cells.stream().noneMatch(x -> x.reserved); // the second is kept for players
        b.cells.add(c);
        if (b.block.isEmpty()) {
            b.block = o.aux.palette.get(0);
        }
        b.made = own + 1 >= 3;
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] A jail cell was finished in {} at {},{},{}{}", o.place, c.x, c.y, c.z,
                c.reserved ? " (kept for players)" : "");
        // whoever was still inside when the roof went on (the builder, often) is let out
        BlockPos out = outsideSpot(level, c, main);
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class,
                new AABB(c.x, c.y, c.z, c.x + c.w, c.y + c.h, c.z + c.d), x -> x.isAlive()
                        && !(x instanceof net.minecraft.world.entity.monster.Enemy))) {
            e.teleportTo(out.getX() + 0.5, out.getY(), out.getZ() + 0.5);
            if (e instanceof Mob m) {
                m.getNavigation().stop();
            }
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} was inside the new jail cell; let out", e.getName().getString());
        }
    }

    /** The village's own cells, put back as they were where something's knocked out (explosions, break-outs). */
    private static void mend(ServerLevel level, Book b) {
        if (b.block.isEmpty()) {
            return; // no cells of its own yet
        }
        Block mat = BuiltInRegistries.BLOCK.get(ResourceLocation.parse(b.block));
        if (mat == Blocks.AIR) {
            mat = Blocks.COBBLESTONE;
        }
        List<BlockPos> bars = new ArrayList<>();
        for (Cell c : b.cells) {
            if (!c.auto || !level.hasChunkAt(c.room())) {
                continue;
            }
            for (int dx = -1; dx <= 2; dx++) {
                for (int dz = -1; dz <= 2; dz++) {
                    boolean inner = dx >= 0 && dx <= 1 && dz >= 0 && dz <= 1;
                    for (int dy = -1; dy <= 2; dy++) {
                        BlockPos q = new BlockPos(c.x + dx, c.y + dy, c.z + dz);
                        if (inner && dy >= 0 && dy <= 1 || !level.getBlockState(q).isAir()
                                || !level.getEntitiesOfClass(LivingEntity.class, new AABB(q)).isEmpty()) {
                            continue;
                        }
                        if (dy == -1 || inner) {
                            level.setBlock(q, mat.defaultBlockState(), 3);
                        } else {
                            level.setBlock(q, Blocks.IRON_BARS.defaultBlockState(), 3);
                            bars.add(q);
                        }
                    }
                }
            }
        }
        for (BlockPos q : bars) {
            level.setBlock(q, Block.updateFromNeighbourShapes(level.getBlockState(q), level, q), 3);
        }
    }

    // ---------------------------------------------------------------- cells a Marshal builds

    private static boolean solid(ServerLevel level, BlockPos q) {
        return !level.getBlockState(q).getCollisionShape(level, q).isEmpty();
    }

    /** A cell: 2x2x2 of room, a floor under it, a roof over it, and closed in on every side. */
    static boolean sound(ServerLevel level, int x, int y, int z) {
        for (int dx = 0; dx <= 1; dx++) {
            for (int dz = 0; dz <= 1; dz++) {
                if (!solid(level, new BlockPos(x + dx, y - 1, z + dz)) || level.getBlockState(new BlockPos(x + dx, y + 2, z + dz)).isAir()) {
                    return false;
                }
                for (int dy = 0; dy <= 1; dy++) {
                    BlockPos q = new BlockPos(x + dx, y + dy, z + dz);
                    if (solid(level, q) || !level.getBlockState(q).getFluidState().isEmpty()) {
                        return false;
                    }
                }
            }
        }
        int[][] side = {{-1, 0}, {-1, 1}, {2, 0}, {2, 1}, {0, -1}, {1, -1}, {0, 2}, {1, 2}};
        for (int dy = 0; dy <= 1; dy++) {
            for (int[] s : side) {
                if (!solid(level, new BlockPos(x + s[0], y + dy, z + s[1]))) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The Rallying Flag (Jail): marks the cell clicked (or the one by it), or with {@code remove} takes the mark off. */
    static void mark(ServerLevel level, BlockPos main, ServerPlayer p, BlockPos clicked, BlockPos at, boolean remove) {
        String vk = Builds.vkey(level, main);
        Book b = of(vk);
        if (remove) {
            Cell near = null;
            double nd = 9;
            for (Cell c : b.cells) {
                double d = c.centre().add(0, 1, 0).distanceToSqr(Vec3.atCenterOf(at));
                if (d < nd) {
                    near = c;
                    nd = d;
                }
            }
            if (near == null) {
                Works.say(p, "~~There's no marked cell here.~~", ChatFormatting.GOLD);
                return;
            }
            if (!near.empty()) {
                Works.say(p, "!!Someone's in that cell!!: let them out first.", ChatFormatting.GOLD);
                return;
            }
            b.cells.remove(near);
            LifeState.save();
            Works.say(p, "That cell is " + Msg.g("no longer") + " part of the jail. ~~" + b.cells.size()
                    + (b.cells.size() == 1 ? " cell" : " cells") + " left.~~", ChatFormatting.GOLD);
            return;
        }
        int[] best = room(level, at, clicked);
        if (best == null) {
            Works.say(p, "~~There's no room to stand there: click the floor inside the cell.~~", ChatFormatting.GOLD);
            return;
        }
        for (Cell c : b.cells) {
            if (best[0] < c.x + c.w && c.x < best[0] + best[3] && best[2] < c.z + c.d && c.z < best[2] + best[4]
                    && best[1] < c.y + c.h && c.y < best[1] + 2) {
                Works.say(p, c.x == best[0] && c.y == best[1] && c.z == best[2] ? "~~That cell is already part of the jail.~~"
                        : "!!That overlaps a cell!! already marked.", ChatFormatting.GOLD);
                return;
            }
        }
        Cell c = new Cell();
        c.x = best[0];
        c.y = best[1];
        c.z = best[2];
        c.w = best[3];
        c.d = best[4];
        b.cells.add(c);
        LifeState.save();
        BlockPos q = c.room();
        level.sendParticles(p, net.minecraft.core.particles.ParticleTypes.HAPPY_VILLAGER, true, q.getX() + 1.0, q.getY() + 1.0,
                q.getZ() + 1.0, 20, 0.6, 0.6, 0.6, 0);
        level.playSound(null, q, SoundEvents.IRON_DOOR_CLOSE, SoundSource.PLAYERS, 0.7f, 1f);
        Works.say(p, "Marked as a " + Msg.g("jail cell") + " (" + c.w + "x" + c.d + "). ~~The jail has " + b.cells.size()
                + " cells now.~~", ChatFormatting.GOLD);
    }

    /** Room to stand: neither the block nor the one over it in the way. */
    private static boolean standable(ServerLevel level, int x, int y, int z) {
        return !solid(level, new BlockPos(x, y, z)) && !solid(level, new BlockPos(x, y + 1, z));
    }

    /** The room's floor-level corner, width and depth ({x, y, z, w, d}), or null with no room to stand. */
    private static int[] room(ServerLevel level, BlockPos at, BlockPos clicked) {
        BlockPos s = solid(level, at) ? clicked.above() : at;
        if (solid(level, s)) {
            return null;
        }
        for (int i = 0; i < 3 && !solid(level, s.below()); i++) {
            s = s.below(); // down to its floor
        }
        int y = s.getY();
        // walled in: everything you can walk to from here, if that's 4x4 or less
        java.util.ArrayDeque<int[]> q = new java.util.ArrayDeque<>();
        Set<Long> seen = new HashSet<>();
        if (standable(level, s.getX(), y, s.getZ())) {
            q.add(new int[] {s.getX(), s.getZ()});
            seen.add(BlockPos.asLong(s.getX(), 0, s.getZ()));
        }
        int x0 = s.getX(), x1 = s.getX(), z0 = s.getZ(), z1 = s.getZ();
        boolean leaks = q.isEmpty();
        while (!q.isEmpty() && !leaks) {
            int[] c = q.poll();
            x0 = Math.min(x0, c[0]);
            x1 = Math.max(x1, c[0]);
            z0 = Math.min(z0, c[1]);
            z1 = Math.max(z1, c[1]);
            if (x1 - x0 >= 4 || z1 - z0 >= 4) {
                leaks = true;
                break;
            }
            for (int[] n : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int nx = c[0] + n[0], nz = c[1] + n[1];
                if (standable(level, nx, y, nz) && seen.add(BlockPos.asLong(nx, 0, nz))) {
                    q.add(new int[] {nx, nz});
                }
            }
        }
        if (!leaks) {
            return new int[] {x0, y, z0, x1 - x0 + 1, z1 - z0 + 1};
        }
        // open on some side: the 2x2 here with the most wall (or corners) round it
        int[] best = null;
        int most = -1;
        int[][] side = {{-1, 0}, {-1, 1}, {2, 0}, {2, 1}, {0, -1}, {1, -1}, {0, 2}, {1, 2}};
        for (int ox = s.getX() - 1; ox <= s.getX(); ox++) {
            for (int oz = s.getZ() - 1; oz <= s.getZ(); oz++) {
                boolean clear = true;
                for (int dx = 0; dx <= 1; dx++) {
                    for (int dz = 0; dz <= 1; dz++) {
                        clear &= standable(level, ox + dx, y, oz + dz);
                    }
                }
                if (!clear) {
                    continue;
                }
                int walls = 0;
                for (int[] w : side) {
                    for (int dy = 0; dy <= 1; dy++) {
                        if (solid(level, new BlockPos(ox + w[0], y + dy, oz + w[1]))) {
                            walls++;
                        }
                    }
                }
                if (walls > most) {
                    most = walls;
                    best = new int[] {ox, y, oz, 2, 2};
                }
            }
        }
        return best != null ? best : new int[] {s.getX(), y, s.getZ(), 1, 1};
    }

    /** Somewhere to put a prisoner: the room clear, and the village's own cells whole. */
    static boolean usable(ServerLevel level, Cell c) {
        if (c.auto) {
            return sound(level, c.x, c.y, c.z);
        }
        for (int dx = 0; dx < c.w; dx++) {
            for (int dz = 0; dz < c.d; dz++) {
                for (int dy = 0; dy < c.h; dy++) {
                    if (solid(level, new BlockPos(c.x + dx, c.y + dy, c.z + dz))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** While the flag's on Jail: each cell's room outlined (gold kept for players, red with someone in it). */
    static void outline(ServerLevel level, BlockPos main, Outlines.Out out) {
        Book b = LifeState.data.jails.get(Builds.vkey(level, main));
        if (b == null) {
            return;
        }
        for (Cell c : b.cells) {
            int col = !c.empty() ? 0xFF5040 : c.reserved ? 0xFFD24A : 0xD0D0D0;
            for (int dx = 0; dx < c.w; dx++) {
                for (int dz = 0; dz < c.d; dz++) {
                    for (int dy = 0; dy < c.h; dy++) {
                        out.add(c.x + dx, c.y + dy, c.z + dz, col);
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- arrests

    /** A guard or golem blow that would leave a player on 2 health or less: into a cell with them instead. */
    static void onDamage(LivingDamageEvent.Pre e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !LifeSettings.get().jails || Crimes.exempt(p) || held(p)
                || !(e.getSource().getEntity() instanceof Mob m) || !(GuardCompat.isGuard(m) || m instanceof IronGolem)
                || p.getHealth() - e.getNewDamage() > 2f) {
            return;
        }
        if (arrest(p.serverLevel(), p, m, false)) {
            e.setNewDamage(0);
        }
    }

    /** The cell for a player: the one kept for players if it's free, else any free one, whole and loaded. */
    private static Cell freeCell(ServerLevel level, Book b, boolean forPlayer) {
        Cell any = null;
        for (Cell c : b.cells) {
            if (!c.empty() || !level.hasChunkAt(c.room()) || !usable(level, c) || c.reserved && !forPlayer) {
                continue;
            }
            if (c.reserved) {
                return c;
            }
            if (any == null) {
                any = c;
            }
        }
        return any;
    }

    /**
     * [JAIL] from a guard: a player who'd rather serve their fine than pay it is taken to a cell, straight to serving
     * their time. Null when done, or why not: nothing_owed, no_cell.
     */
    static String surrender(Mob guard, ServerPlayer p) {
        if (!(guard.level() instanceof ServerLevel level) || !LifeSettings.get().jails) {
            return "no_cell";
        }
        if (held(p)) {
            return null;
        }
        if (Crimes.owed(level, guard.blockPosition(), p) <= 0) {
            return "nothing_owed";
        }
        return arrest(level, p, guard, true) ? null : "no_cell";
    }

    /** Whether there's a free cell for a player in the village near this guard (for what the guard can offer). */
    static boolean cellFor(ServerLevel level, BlockPos near) {
        BlockPos bell = Crimes.bell(level, near, 96);
        Book b = bell == null ? null : LifeState.data.jails.get(Builds.vkey(level, Crimes.main(level, bell)));
        return b != null && freeCell(level, b, true) != null;
    }

    private static boolean arrest(ServerLevel level, ServerPlayer p, Mob by, boolean asked) {
        BlockPos bell = Crimes.bell(level, p.blockPosition(), 96);
        if (bell == null) {
            bell = Crimes.bell(level, by.blockPosition(), 96);
        }
        if (bell == null) {
            return false;
        }
        BlockPos main = Crimes.main(level, bell);
        String vk = Builds.vkey(level, main);
        Book b = LifeState.data.jails.get(vk);
        Cell c = b == null ? null : freeCell(level, b, true);
        if (c == null) {
            return false; // nowhere to put them: the guards fight on
        }
        long now = level.getGameTime();
        standDown(level, p);
        Crimes.standDown(level, p.blockPosition(), p);
        p.stopRiding();
        p.teleportTo(level, c.centre().x, c.y, c.centre().z, p.getYRot(), p.getXRot());
        p.setDeltaMovement(Vec3.ZERO);
        p.hurtMarked = true;
        p.fallDistance = 0;
        p.setRemainingFireTicks(0);
        c.who = p.getUUID().toString();
        c.name = p.getName().getString();
        c.kind = "player";
        c.since = now;
        c.stage = asked ? 3 : 0; // asked to go: straight to serving their time
        c.due = asked ? now + 400 + RNG.nextInt(401) : now + 300 + RNG.nextInt(301); // 15 to 30 seconds
        c.guard = "";
        c.hour = -1;
        index();
        HELD.put(p.getUUID(), key(vk, c));
        LifeState.save();
        level.playSound(null, c.room(), SoundEvents.IRON_DOOR_CLOSE, SoundSource.HOSTILE, 1f, 0.8f);
        if (Crimes.brokeOut(level, main, p)) {
            confiscate(level, main, b, p);
        }
        String place = Standing.placeName(level, main);
        if (asked) {
            int hours = Crimes.owed(level, c.room(), p);
            Works.say(p, Msg.b(by.getName().getString()) + " takes you to " + Msg.g("jail") + " in " + Msg.b(place) + " to "
                    + Msg.g("serve your time") + ": " + Msg.g(hours + (hours == 1 ? " hour" : " hours"))
                    + ", one for each emerald.\n~~Guards will look in now and then. Pay what's left any time with @jail pay.~~",
                    ChatFormatting.GOLD);
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} asked to serve their fine in jail in {}", c.name, place);
            return true;
        }
        Works.say(p, "You're beaten down and thrown in " + Msg.g("jail") + " in " + Msg.b(place)
                + ".\n~~A guard will be along to read out your fines.~~", ChatFormatting.GOLD);
        Rumors.add(level, main, p, "was thrown in jail in");
        if (GuardCompat.isGuard(by)) {
            VillagesRebuiltApi.fire(by, p, "jailed", "");
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} was jailed in {} (cell at {},{},{})", c.name, place, c.x, c.y, c.z);
        return true;
    }

    private static boolean tool(net.minecraft.world.item.ItemStack s) {
        return s.is(net.minecraft.tags.ItemTags.PICKAXES) || s.is(net.minecraft.tags.ItemTags.AXES)
                || s.getItem() instanceof net.minecraft.world.item.PickaxeItem || s.getItem() instanceof net.minecraft.world.item.AxeItem;
    }

    /** Broke out before: their pickaxes and axes go into the village's supplies until the fine's paid. */
    private static void confiscate(ServerLevel level, BlockPos main, Book b, ServerPlayer p) {
        if (b.tools == null) {
            b.tools = new HashMap<>();
        }
        Storehouse.Box box = Storehouse.box(level, main, Storehouse.SUPPLIES);
        List<String> took = b.tools.computeIfAbsent(p.getUUID().toString(), k -> new ArrayList<>());
        var inv = p.getInventory();
        int n = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            net.minecraft.world.item.ItemStack s = inv.getItem(i);
            if (s.isEmpty() || !tool(s)) {
                continue;
            }
            net.minecraft.world.item.ItemStack rest = box.addItem(s.copy());
            int moved = s.getCount() - rest.getCount();
            if (moved <= 0) {
                continue; // the supplies are full: they keep it
            }
            net.minecraft.world.item.ItemStack taken = s.copy();
            taken.setCount(moved);
            took.add(taken.save(level.registryAccess()).toString());
            inv.setItem(i, rest);
            n += moved;
        }
        if (took.isEmpty()) {
            b.tools.remove(p.getUUID().toString());
        }
        LifeState.save();
        if (n > 0) {
            p.inventoryMenu.broadcastChanges();
            Works.say(p, "You broke out before, so the guards take your " + Msg.g("pickaxes and axes") + " (" + n
                    + ") into the village's supplies.\n~~You get them back when your fine is paid.~~", ChatFormatting.GOLD);
            VillagesRebuilt.LOG.info("[villages_rebuilt] Took {} tools off {} (broke out before)", n, p.getName().getString());
        }
    }

    /** Fine paid: whatever's left in the supplies of their confiscated tools goes back to them. */
    static void returnTools(ServerLevel level, BlockPos bell, ServerPlayer p) {
        BlockPos main = Crimes.main(level, bell);
        Book b = LifeState.data.jails.get(Builds.vkey(level, main));
        List<String> took = b == null || b.tools == null ? null : b.tools.remove(p.getUUID().toString());
        if (took == null || took.isEmpty()) {
            return;
        }
        Storehouse.Box box = Storehouse.box(level, main, Storehouse.SUPPLIES);
        int back = 0, gone = 0;
        for (String saved : took) {
            net.minecraft.world.item.ItemStack want;
            try {
                want = net.minecraft.world.item.ItemStack.parse(level.registryAccess(),
                        net.minecraft.nbt.TagParser.parseTag(saved)).orElse(net.minecraft.world.item.ItemStack.EMPTY);
            } catch (Exception ex) {
                continue;
            }
            int need = want.getCount();
            for (int i = 0; i < box.getContainerSize() && need > 0; i++) {
                net.minecraft.world.item.ItemStack s = box.getItem(i);
                if (net.minecraft.world.item.ItemStack.isSameItemSameComponents(s, want)) {
                    int k = Math.min(need, s.getCount());
                    net.minecraft.world.item.ItemStack give = s.split(k);
                    need -= k;
                    back += k;
                    if (!p.getInventory().add(give)) {
                        p.drop(give, false);
                    }
                }
            }
            gone += need;
        }
        box.setChanged();
        LifeState.save();
        if (back > 0 || gone > 0) {
            Works.say(p, back > 0 ? "Your " + Msg.g("pickaxes and axes") + " are handed back (" + back + ")."
                    + (gone > 0 ? "\n~~" + gone + " had already been taken from the supplies.~~" : "")
                    : "~~Your confiscated tools had already been taken from the supplies.~~", ChatFormatting.GOLD);
        }
    }

    /** Every guard and golem after the player lets them be. */
    private static void standDown(ServerLevel level, ServerPlayer p) {
        for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(48),
                m -> m.isAlive() && (GuardCompat.isGuard(m) || m instanceof IronGolem))) {
            if (m.getTarget() == p) {
                m.setTarget(null);
            }
            if (m instanceof NeutralMob n && p.getUUID().equals(n.getPersistentAngerTarget())) {
                n.stopBeingAngry();
            }
            if (m.getLastHurtByMob() == p) {
                m.setLastHurtByMob(null);
            }
            m.getBrain().eraseMemory(MemoryModuleType.ATTACK_TARGET);
        }
    }

    private static Mob nearestGuard(ServerLevel level, Vec3 at, double r) {
        Mob best = null;
        for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(at, at).inflate(r, 24, r),
                m -> m.isAlive() && !m.isSleeping() && GuardCompat.isGuard(m))) {
            if (best == null || m.distanceToSqr(at) < best.distanceToSqr(at)) {
                best = m;
            }
        }
        return best;
    }

    private static Mob guardOf(ServerLevel level, Cell c) {
        if (c.guard == null || c.guard.isEmpty()) {
            return null;
        }
        try {
            Entity e = level.getEntity(UUID.fromString(c.guard));
            return e instanceof Mob m && m.isAlive() ? m : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean inCell(Cell c, Entity e) {
        return e.getX() > c.x - 0.4 && e.getX() < c.x + c.w + 0.4 && e.getZ() > c.z - 0.4 && e.getZ() < c.z + c.d + 0.4
                && e.getY() > c.y - 1.2 && e.getY() < c.y + c.h + 0.2;
    }

    /** Every second: each jailed player's stay, step by step. */
    private static void hold(MinecraftServer srv) {
        Set<UUID> waiting = new HashSet<>();
        for (var en : new ArrayList<>(HELD.entrySet())) {
            ServerPlayer p = srv.getPlayerList().getPlayer(en.getKey());
            if (p == null) {
                continue; // away: the cell waits for them
            }
            Loc loc = find(en.getValue());
            if (loc == null || !p.getUUID().toString().equals(loc.cell.who)) {
                HELD.remove(en.getKey());
                continue;
            }
            Cell c = loc.cell;
            ServerLevel level = p.serverLevel();
            if (!loc.vk.startsWith(level.dimension().location() + "|")) {
                escaped(srv, p, loc, "leaving the jail");
                continue;
            }
            if (!p.isAlive()) {
                continue; // onDeath frees the cell
            }
            if (!inCell(c, p)) {
                escaped(srv, p, loc, "breaking out of jail");
                continue;
            }
            long now = level.getGameTime();
            Mob guard = guardOf(level, c);
            switch (c.stage) {
                case 0 -> {
                    if (now < c.due) {
                        break;
                    }
                    Mob g = nearestGuard(level, c.centre(), 64);
                    if (g != null) {
                        c.stage = 1;
                        c.guard = g.getUUID().toString();
                        c.due = now + 800;
                        g.getNavigation().moveTo(c.centre().x, c.y, c.centre().z, 0.8);
                        LifeState.save();
                    } else if (now >= c.due + 600) {
                        read(level, p, loc, null); // no guard about: the fines come from the village all the same
                    }
                }
                case 1 -> {
                    if (guard == null) {
                        c.stage = 0;
                        c.due = now;
                        break;
                    }
                    double dx = guard.getX() - c.centre().x, dz = guard.getZ() - c.centre().z;
                    if (dx * dx + dz * dz < 3.6 * 3.6 && Math.abs(guard.getY() - c.y) < 3 || now >= c.due) {
                        read(level, p, loc, guard);
                    } else {
                        guard.getNavigation().moveTo(c.centre().x, c.y, c.centre().z, 0.8);
                    }
                }
                case 3 -> {
                    if (serve(level, p, c, now)) {
                        release(level, p, loc, guard, "You've " + Msg.g("served your time") + ". The guard lets you out.", false);
                        break;
                    }
                    if (Crimes.owed(level, c.room(), p) <= 0) {
                        release(level, p, loc, guard, "Your fines are paid. The guard " + Msg.g("lets you out") + ".", true);
                        break;
                    }
                    patrol(level, p, c, guard, now);
                    if (guard != null && guard.distanceTo(p) < 16) {
                        waiting.add(p.getUUID());
                    }
                }
                default -> {
                    if (Crimes.owed(level, c.room(), p) <= 0) {
                        release(level, p, loc, guard, "Your fines are paid. The guard " + Msg.g("lets you out") + ".", true);
                        break;
                    }
                    if (now >= c.due) {
                        banish(level, p, loc, guard, "You give no answer, and that's taken as a refusal.");
                        break;
                    }
                    if (guard != null) {
                        guard.getNavigation().stop();
                        guard.getLookControl().setLookAt(p);
                        Long box = BOX.get(p.getUUID());
                        if (box != null && now >= box && guard.distanceTo(p) < 8) {
                            BOX.remove(p.getUUID());
                            showBox(level, p, c, guard);
                        }
                    }
                    if (guard == null || guard.distanceTo(p) < 16) {
                        waiting.add(p.getUUID());
                    }
                }
            }
        }
        asked = Set.copyOf(waiting);
    }

    /**
     * Serving time: each in-game hour in the cell works off one emerald of the fines. Time away from the game doesn't
     * count. True once the last of it is served.
     */
    private static boolean serve(ServerLevel level, ServerPlayer p, Cell c, long now) {
        long t = level.getDayTime();
        if (c.hour < 0 || t < c.hour || now - c.seen > 200) {
            c.hour = t; // just begun, the clock turned back, or they were away: count from now
        }
        c.seen = now;
        int left = -1;
        while (t - c.hour >= 1000) {
            c.hour += 1000;
            left = Crimes.serveHour(level, c.room(), p);
            if (left <= 0) {
                return true;
            }
        }
        if (left > 0) {
            Works.say(p, "Time served. " + Msg.g(left + (left == 1 ? " hour" : " hours")) + " left, or pay "
                    + Msg.g(left + (left == 1 ? " emerald" : " emeralds")) + " to go now.", ChatFormatting.GOLD);
            LifeState.save();
        }
        return false;
    }

    /**
     * Waiting it out: every 20-40 seconds a guard walks over, stands at the cell looking in for a few seconds, and goes
     * back to their rounds. Not a word: just a reminder someone's watching.
     */
    private static void patrol(ServerLevel level, ServerPlayer p, Cell c, Mob guard, long now) {
        if (guard == null) {
            if (!c.guard.isEmpty()) {
                c.guard = ""; // lost them (died, or wandered out of reach): the next one comes in time
                c.leave = 0;
                c.due = now + 400 + RNG.nextInt(401);
            }
            if (now < c.due) {
                return;
            }
            Mob g = nearestGuard(level, c.centre(), 64);
            if (g == null) {
                c.due = now + 400;
                return;
            }
            c.guard = g.getUUID().toString();
            c.leave = 0;
            c.due = now + 800; // forty seconds to get here
            g.getNavigation().moveTo(c.centre().x, c.y, c.centre().z, 0.7);
            return;
        }
        double dx = guard.getX() - c.centre().x, dz = guard.getZ() - c.centre().z;
        boolean there = dx * dx + dz * dz < 3.6 * 3.6 && Math.abs(guard.getY() - c.y) < 3;
        if (c.leave == 0 && there) {
            c.leave = now + 100 + RNG.nextInt(61); // five to eight seconds' look
        }
        if (c.leave > 0 && now >= c.leave || c.leave == 0 && now >= c.due) {
            guard.getNavigation().stop(); // back to their rounds
            c.guard = "";
            c.leave = 0;
            c.due = now + 400 + RNG.nextInt(401); // the next in twenty to forty seconds
            return;
        }
        if (c.leave > 0) {
            guard.getNavigation().stop();
            guard.getLookControl().setLookAt(p);
        } else {
            guard.getNavigation().moveTo(c.centre().x, c.y, c.centre().z, 0.7);
        }
    }

    /** The guard reads out the fines: pay and go free, refuse (or can't) and be banished. */
    private static void read(ServerLevel level, ServerPlayer p, Loc loc, Mob guard) {
        Cell c = loc.cell;
        int owed = Crimes.owed(level, c.room(), p);
        if (owed <= 0) {
            release(level, p, loc, guard, "You owe nothing, so you're " + Msg.g("let go") + " with a warning.", false);
            return;
        }
        c.stage = 2;
        c.due = level.getGameTime() + 1800; // a minute and a half to answer
        LifeState.save();
        if (guard != null) {
            BOX.put(p.getUUID(), level.getGameTime() + 30); // the talk box, a moment after they speak
        }
        String fine = Msg.g(owed + (owed == 1 ? " emerald" : " emeralds"));
        Works.say(p, (guard != null ? Msg.b(guard.getName().getString()) + " reads out your fines: " : "Your fines are read out: ")
                + fine + ". Pay and you " + Msg.g("walk free") + ", or " + Msg.g("serve your time") + ": an hour for each emerald ("
                + owed + (owed == 1 ? " hour" : " hours") + "). Refuse, or come up short, and you're " + Msg.g("banished")
                + ".\n~~Answer in chat (@jail): pay, serve, or refuse. Or sneak and hand the emeralds to the guard.~~",
                ChatFormatting.GOLD);
        if (guard != null) {
            guard.getNavigation().stop();
            guard.getLookControl().setLookAt(p);
            VillagesRebuiltApi.fire(guard, p, "jail_fines", String.valueOf(owed));
        }
    }

    /** When the guard reading the fines opens the talk box with the jailed player (game time). */
    private static final Map<UUID, Long> BOX = new HashMap<>();

    /** The fines read, in the talk box: Pay, Serve Time, Refuse (the same answers as @jail). */
    private static void showBox(ServerLevel level, ServerPlayer p, Cell c, Mob guard) {
        int owed = Crimes.owed(level, c.room(), p);
        if (owed <= 0) {
            return;
        }
        int have = p.getInventory().countItem(net.minecraft.world.item.Items.EMERALD);
        List<String[]> replies = new ArrayList<>();
        replies.add(new String[] {"jail:pay", "Pay {}", have >= owed ? "" : "You haven't " + owed + " emeralds",
                "minecraft:emerald*" + owed});
        replies.add(new String[] {"jail:serve", "Serve Time", ""});
        replies.add(new String[] {"jail:refuse", "Refuse", ""});
        Dialogue.showJail(p, guard, "~Your fines come to " + owed + (owed == 1 ? " emerald" : " emeralds")
                + ". Pay and you walk free, or serve an hour for each. Refuse, and you're banished.", replies);
    }

    /** The talk box couldn't open just then (another screen up): the guard tries again shortly. */
    static void boxLater(ServerPlayer p) {
        if (HELD.containsKey(p.getUUID())) {
            BOX.put(p.getUUID(), p.level().getGameTime() + 100);
        }
    }

    /** "@jail ...": 1 pay, -1 refuse, 2 serve the time (or wait), 0 unclear. What to tell them (or null when it's been said). Server thread. */
    static String answer(ServerPlayer p, int verdict) {
        index();
        String key = HELD.get(p.getUUID());
        Loc loc = key == null ? null : find(key);
        if (loc == null || loc.cell.stage < 2) {
            return key == null ? "You're not in jail." : "No one's asked you anything yet.";
        }
        ServerLevel level = p.serverLevel();
        Mob guard = guardOf(level, loc.cell);
        if (verdict == 0) {
            return "The guard wants a plain answer: pay, serve your time, or refuse.";
        }
        if (verdict == 2) {
            if (loc.cell.stage == 3) {
                int left = Crimes.owed(level, loc.cell.room(), p);
                return "You're already serving your time: " + left + (left == 1 ? " hour" : " hours") + " left.";
            }
            Cell c = loc.cell;
            c.stage = 3;
            c.guard = "";
            c.leave = 0;
            c.due = level.getGameTime() + 400 + RNG.nextInt(401);
            c.hour = -1;
            LifeState.save();
            if (guard != null) {
                guard.getNavigation().stop();
            }
            int hours = Crimes.owed(level, c.room(), p);
            Works.say(p, "You'll " + Msg.g("serve your time") + ": " + Msg.g(hours + (hours == 1 ? " hour" : " hours"))
                    + ", one for each emerald.\n~~Guards will look in now and then. Pay what's left any time with @jail pay.~~",
                    ChatFormatting.GOLD);
            return null;
        }
        if (verdict < 0) {
            banish(level, p, loc, guard, "You refuse to pay.");
            return null;
        }
        int owed = Crimes.owed(level, loc.cell.room(), p);
        if (!Crimes.payFromPockets(level, loc.cell.room(), p, guard)) {
            banish(level, p, loc, guard, "You can't pay the " + Msg.g(owed + " emeralds") + ".");
            return null;
        }
        release(level, p, loc, guard, "You pay " + Msg.g(owed + (owed == 1 ? " emerald" : " emeralds"))
                + ", and the guard " + Msg.g("lets you out") + ".", true);
        return null;
    }

    /** Out of the cell, beside it (on the side nearest the bell). */
    private static void putOutside(ServerLevel level, ServerPlayer p, Loc loc) {
        Cell c = loc.cell;
        BlockPos main = Works.bellOf(level, loc.vk);
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        int[][] spots = {{-2, 0}, {-2, 1}, {3, 0}, {3, 1}, {0, -2}, {1, -2}, {0, 3}, {1, 3}};
        for (int[] s : spots) {
            for (int dy = -1; dy <= 2; dy++) {
                BlockPos q = new BlockPos(c.x + s[0], c.y + dy, c.z + s[1]);
                if (solid(level, q.below()) && !solid(level, q) && !solid(level, q.above())) {
                    double d = main == null ? 0 : q.distSqr(main);
                    if (d < bd) {
                        best = q;
                        bd = d;
                    }
                    break;
                }
            }
        }
        if (best == null) {
            int x = c.x - 2, z = c.z;
            best = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
        }
        p.teleportTo(level, best.getX() + 0.5, best.getY(), best.getZ() + 0.5, p.getYRot(), p.getXRot());
    }

    private static void free(Loc loc, UUID who) {
        loc.cell.free();
        HELD.remove(who);
        LifeState.save();
    }

    private static void release(ServerLevel level, ServerPlayer p, Loc loc, Mob guard, String msg, boolean paid) {
        free(loc, p.getUUID());
        BOX.remove(p.getUUID());
        BlockPos main = Works.bellOf(level, loc.vk);
        boolean closed = main != null && Tolls.rule(level, main) == Tolls.CLOSED;
        level.playSound(null, loc.cell.room(), SoundEvents.IRON_DOOR_OPEN, SoundSource.HOSTILE, 1f, 1f);
        if (closed) {
            marchOut(level, p, loc.cell, main); // closed to outsiders: walked out of the village
            Closed.forget(p);
            msg += " You're walked out of the village.";
        } else {
            putOutside(level, p, loc);
        }
        Dialogue.close(p, null);
        Works.say(p, msg, ChatFormatting.GOLD);
        if (guard != null && paid) {
            VillagesRebuiltApi.fire(guard, p, "jail_paid", "");
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} was let out of jail{}", p.getName().getString(), paid ? " (paid)" : "");
    }

    private static void banish(ServerLevel level, ServerPlayer p, Loc loc, Mob guard, String why) {
        Cell c = loc.cell;
        BlockPos main = Works.bellOf(level, loc.vk);
        if (main == null) {
            main = c.room();
        }
        Crimes.banishFromJail(level, c.room(), p, "refusing to pay their fines");
        free(loc, p.getUUID());
        BOX.remove(p.getUUID());
        Closed.forget(p);
        Dialogue.close(p, null);
        marchOut(level, p, c, main);
        String place = Standing.placeName(level, main);
        Works.say(p, why + " You're " + Msg.g("banished") + " from " + Msg.b(place)
                + " for a day and marched out past its edge.\n~~Paying your fine to a guard lifts it.~~", ChatFormatting.GOLD);
        if (guard != null) {
            VillagesRebuiltApi.fire(guard, p, "banished", String.valueOf(Crimes.owed(level, main, p)));
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} was banished from {} from jail", p.getName().getString(), place);
    }

    /** Marched out past the edge of the village (past its palisade), the way the jail faces. */
    private static void marchOut(ServerLevel level, ServerPlayer p, Cell c, BlockPos main) {
        Vec3 dir = new Vec3(c.centre().x - main.getX(), 0, c.centre().z - main.getZ());
        dir = dir.lengthSqr() < 1 ? new Vec3(1, 0, 0) : dir.normalize();
        Settlements.Settlement st = Settlements.wall(level, main);
        double r = Math.max(Crimes.banishReach(level, main), st != null ? st.wallR : 0) + 8;
        int x = (int) Math.floor(main.getX() + dir.x * r), z = (int) Math.floor(main.getZ() + dir.z * r);
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        p.teleportTo(level, x + 0.5, y, z + 0.5, p.getYRot(), p.getXRot());
        p.fallDistance = 0;
    }

    private static void escaped(MinecraftServer srv, ServerPlayer p, Loc loc, String why) {
        free(loc, p.getUUID());
        ServerLevel level = null;
        for (ServerLevel l : srv.getAllLevels()) {
            if (loc.vk.startsWith(l.dimension().location() + "|")) {
                level = l;
            }
        }
        if (level == null) {
            return;
        }
        int fine = Laws.fine(level, loc.cell.room(), LifeSettings.get().jailBreakFine);
        Crimes.breakout(level, loc.cell.room(), p, LifeSettings.get().jailBreakFine, why);
        Works.say(p, "!!You broke out of jail!!: a fine of " + Msg.g(fine + (fine == 1 ? " emerald" : " emeralds"))
                + ", and the guards are after you.", ChatFormatting.GOLD);
        Mob g = nearestGuard(level, loc.cell.centre(), 48);
        if (g != null && g.level() == p.level()) {
            VillagesRebuiltApi.fire(g, p, "jail_break", "");
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} broke out of jail", p.getName().getString());
    }

    /** Breaking a cell's bars, roof or floor: from inside it's breaking out; letting someone else out is a crime too. */
    static void onBreak(BlockEvent.BreakEvent e) {
        if (!(e.getLevel() instanceof ServerLevel level) || !(e.getPlayer() instanceof ServerPlayer p) || Crimes.exempt(p)
                || !LifeSettings.get().jails) {
            return;
        }
        String dim = level.dimension().location() + "|";
        for (var en : LifeState.data.jails.entrySet()) {
            if (!en.getKey().startsWith(dim)) {
                continue;
            }
            for (Cell c : en.getValue().cells) {
                if (!c.shell(e.getPos()) || c.empty()) {
                    continue;
                }
                index();
                if (c.who.equals(p.getUUID().toString())) {
                    escaped(level.getServer(), p, new Loc(en.getKey(), en.getValue(), c), "breaking out of jail");
                } else {
                    int fine = Laws.fine(level, c.room(), LifeSettings.get().jailBreakFine);
                    Crimes.breakout(level, c.room(), p, LifeSettings.get().jailBreakFine, "breaking into the jail");
                    Works.say(p, "!!Breaking into the jail!!: a fine of " + Msg.g(fine + (fine == 1 ? " emerald" : " emeralds"))
                            + ", and the guards are after you.", ChatFormatting.GOLD);
                }
                return;
            }
        }
    }

    /** A prisoner dying frees the cell; a monster killing one of the village's own has it on its record. */
    static void onDeath(LivingDeathEvent e) {
        if (e.getEntity().level().isClientSide()) {
            return;
        }
        LivingEntity v = e.getEntity();
        if (e.getSource().getEntity() instanceof Mob killer && killer instanceof net.minecraft.world.entity.monster.Enemy) {
            String what = v instanceof net.minecraft.world.entity.npc.Villager ? "villager" : GuardCompat.isGuard(v) ? "guard"
                    : v instanceof IronGolem ? "golem" : Livestock.village(v) ? "livestock" : null;
            if (what != null) {
                String had = killer.getPersistentData().getString(KILLS);
                killer.getPersistentData().putString(KILLS, had.isEmpty() ? what : had + "," + what);
            }
        }
        if (LifeState.data.jails.isEmpty()) {
            return;
        }
        String id = e.getEntity().getUUID().toString();
        for (var en : LifeState.data.jails.entrySet()) {
            for (Cell c : en.getValue().cells) {
                if (id.equals(c.who)) {
                    c.free();
                    HELD.remove(e.getEntity().getUUID());
                    LifeState.save();
                    return;
                }
            }
        }
    }

    // ---------------------------------------------------------------- captures

    /** A monster's record: what it's killed of the village's own ("villager,golem"). */
    static final String KILLS = "villages_rebuilt:kills";
    /** A prisoner: the cell it's in ("vk#x,y,z"). */
    static final String PRISONER = "villages_rebuilt:prisoner";
    /** Put to death on Trial Day: its drops go to the village's Disposal (its vk). */
    static final String EXECUTED = "villages_rebuilt:executed";

    static boolean prisoner(Entity e) {
        return e.getPersistentData().contains(PRISONER);
    }

    /** Fits a cell and stays in one: no endermen, shulkers, vexes or bosses, nothing over 2 wide or 2 high. */
    private static boolean capturable(Mob m) {
        return (m instanceof net.minecraft.world.entity.monster.Enemy || m.level() instanceof ServerLevel sl && Targets.targeted(sl, m))
                && !(m instanceof net.minecraft.world.entity.monster.EnderMan)
                && !(m instanceof net.minecraft.world.entity.monster.Shulker) && !(m instanceof net.minecraft.world.entity.monster.Vex)
                && !m.getType().is(net.neoforged.neoforge.common.Tags.EntityTypes.BOSSES) && m.getBbWidth() < 1.95f
                && m.getBbHeight() < 1.99f && (!m.hasCustomName() || m instanceof net.minecraft.world.entity.monster.ZombieVillager) && !m.isLeashed() && !prisoner(m);
    }

    /** A guard's blow that leaves a monster on a tenth of its health or less: now and then, into a cell with it. */
    static void onMobDamage(LivingDamageEvent.Pre e) {
        // if (e.getEntity() instanceof net.minecraft.world.entity.monster.ZombieVillager zvm && zvm.level() instanceof ServerLevel
        //         && zvm.getHealth() - e.getNewDamage() <= 0) {
        //     // a zombie villager's last blow: why it wasn't taken prisoner, if it isn't (for testing the catch)
        //     var by = e.getSource().getEntity();
        //     VillagesRebuilt.LOG.info("[villages_rebuilt] Zombie villager {} dealt a last blow by {} ({}; guard {}, capturable {}, chance {})",
        //             zvm.getName().getString(), by == null ? e.getSource().getMsgId() : by.getName().getString(),
        //             by == null ? "-" : BuiltInRegistries.ENTITY_TYPE.getKey(by.getType()), by != null && GuardCompat.isGuard(by),
        //             capturable(zvm), LifeSettings.get().zombieCaptureChance);
        // }
        if (!(e.getEntity() instanceof Mob m) || !(m.level() instanceof ServerLevel level) || !LifeSettings.get().jails
                || !(e.getSource().getEntity() instanceof LivingEntity by) || m.getHealth() - e.getNewDamage() > m.getMaxHealth() * 0.1f
                || !capturable(m)) {
            return;
        }
        // zombie villagers (someone's neighbour, maybe): by golems too
        boolean zv = m instanceof net.minecraft.world.entity.monster.ZombieVillager;
        if (!(by instanceof ServerPlayer || GuardCompat.isGuard(by) || zv && by instanceof IronGolem)) {
            return;
        }
        BlockPos bell = Crimes.bell(level, m.blockPosition(), 96);
        if (bell == null) {
            return;
        }
        BlockPos main = Crimes.main(level, bell);
        if (RNG.nextInt(100) >= captureChance(level, main, by, zv)) {
            return;
        }
        String vk = Builds.vkey(level, main);
        Book b = LifeState.data.jails.get(vk);
        Cell c = b == null ? null : freeCell(level, b, false);
        if (c == null && zv && b != null) {
            c = makeRoom(level, b, vk); // someone's neighbour comes before a monster waiting for Trial Day
        }
        if (c == null) {
            if (zv) {
                VillagesRebuilt.LOG.info("[villages_rebuilt] No free cell for {}", m.getName().getString());
            }
            return; // no room: they fight it out
        }
        e.setNewDamage(0);
        capture(level, m, vk, c, by);
        if (zv && by instanceof ServerPlayer p) {
            for (net.minecraft.world.entity.npc.Villager v : Membership.folk(level, main, true)) {
                Regard.adjust(v, p, 1); // a neighbour saved
            }
        }
    }

    /**
     * Every cell is full and a zombie villager has been caught: the monster held longest is put to death now rather than
     * on Trial Day, and its cell is the zombie villager's. Never a player, nor another zombie villager (or a villager
     * turned). Null if there's no such monster.
     */
    private static Cell makeRoom(ServerLevel level, Book b, String vk) {
        Cell pick = null;
        Mob who = null;
        for (Cell c : b.cells) {
            if (c.empty() || c.player() || c.zombieVillager() || c.reserved || !level.hasChunkAt(c.room()) || !usable(level, c)) {
                continue;
            }
            Mob m;
            try {
                m = level.getEntity(UUID.fromString(c.who)) instanceof Mob mm ? mm : null;
            } catch (IllegalArgumentException ex) {
                m = null;
            }
            if (m != null && Zombies.former(m)) {
                continue;
            }
            if (pick == null || c.since < pick.since) {
                pick = c;
                who = m;
            }
        }
        if (pick == null) {
            return null;
        }
        String name = pick.name, k = killText(pick.kills);
        if (who != null && who.isAlive()) {
            who.getPersistentData().putString(EXECUTED, vk);
            level.sendParticles(net.minecraft.core.particles.ParticleTypes.CRIT, who.getX(), who.getY() + 1, who.getZ(), 20, 0.3, 0.5, 0.3, 0.1);
            level.playSound(null, who.blockPosition(), SoundEvents.PLAYER_ATTACK_STRONG, SoundSource.HOSTILE, 1f, 0.8f);
            who.kill();
            for (ServerPlayer o : level.players()) {
                if (o.distanceToSqr(who) < 96 * 96) {
                    Works.say(o, "The jail is full: the " + Msg.b(name) + " is put to death early to make room."
                            + (k.isEmpty() ? "" : " ~~" + k + ".~~"), ChatFormatting.GOLD);
                }
            }
        }
        pick.free();
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] The jail was full: the {} was put to death early to make room", name);
        return pick;
    }

    /**
     * The chance (percent) this one takes a beaten monster prisoner here, by rank: a stranger, a resident (or a guard
     * or golem with no title), a Marshal or Wallwarden, an Advisor or the Elder. Players and guards alike.
     */
    static int captureChance(ServerLevel level, BlockPos main, LivingEntity by, boolean zv) {
        int tier = 1;
        if (by instanceof ServerPlayer p) {
            int rank = Rank.of(level, main, p);
            tier = rank >= Rank.ADVISOR ? 3 : Roles.holds(level, main, p, Roles.MARSHAL) || Roles.holds(level, main, p, Roles.WALLWARDEN) ? 2
                    : rank >= Rank.RESIDENT ? 1 : 0;
        } else if (by instanceof Mob guard && !(by instanceof IronGolem)) {
            String t = Roles.titleOf(guard);
            tier = Roles.name(Roles.ADVISOR).equals(t) ? 3 : Roles.name(Roles.MARSHAL).equals(t) || Roles.name(Roles.WALLWARDEN).equals(t) ? 2 : 1;
        }
        LifeSettings s = LifeSettings.get();
        return zv ? new int[]{s.strangerZombieCaptureChance, s.zombieCaptureChance, s.titleZombieCaptureChance, s.advisorZombieCaptureChance}[tier]
                : new int[]{s.strangerCaptureChance, s.captureChance, s.titleCaptureChance, s.advisorCaptureChance}[tier];
    }

    private static void capture(ServerLevel level, Mob m, String vk, Cell c, LivingEntity guard) {
        m.stopRiding();
        m.ejectPassengers();
        m.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, net.minecraft.world.item.ItemStack.EMPTY);
        m.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, net.minecraft.world.item.ItemStack.EMPTY);
        calm(m);
        m.setPersistenceRequired();
        // a name of its own (a zombie villager who was someone) is kept; else it's known by what it is
        String name = m.hasCustomName() ? m.getCustomName().getString() : m.getType().getDescription().getString();
        if (!m.hasCustomName()) {
            m.setCustomName(net.minecraft.network.chat.Component.literal(name));
            m.getPersistentData().putBoolean(JAILNAME, true);
        }
        m.getPersistentData().putString(PRISONER, key(vk, c));
        m.teleportTo(c.centre().x, c.y, c.centre().z);
        m.setDeltaMovement(Vec3.ZERO);
        m.getNavigation().stop();
        m.setRemainingFireTicks(0);
        if (guard instanceof Mob gm) {
            gm.setTarget(null);
        }
        c.who = m.getUUID().toString();
        c.name = name;
        c.kind = BuiltInRegistries.ENTITY_TYPE.getKey(m.getType()).toString();
        c.since = level.getGameTime();
        c.stage = 0;
        c.kills = new ArrayList<>();
        for (String k : m.getPersistentData().getString(KILLS).split(",")) {
            if (!k.isBlank()) {
                c.kills.add(k);
            }
        }
        boolean zv = m instanceof net.minecraft.world.entity.monster.ZombieVillager;
        if (zv) {
            c.cureDay = Calendar.day(level) + 1; // the cleric comes the next day
        }
        LifeState.save();
        level.playSound(null, c.room(), SoundEvents.IRON_DOOR_CLOSE, SoundSource.HOSTILE, 1f, 0.9f);
        String k = killText(c.kills);
        String by = guard instanceof IronGolem ? "golems" : "guards";
        BlockPos main = Works.bellOf(level, vk);
        String after = !zv ? "" : main != null && hasCleric(level, main) ? " ~~The " + Msg.CLERIC + " will come to cure them tomorrow.~~"
                : " ~~With no " + Msg.CLERIC + " to cure them, they'll face Trial Day.~~";
        for (ServerPlayer p : level.players()) {
            if (p.distanceToSqr(c.centre()) < 96 * 96) {
                String who = guard instanceof ServerPlayer sp ? (sp == p ? "You have" : Msg.g(sp.getName().getString()) + " has") : "The " + by + " have";
                Works.say(p, (zv && m.getPersistentData().getBoolean(JAILNAME) == false
                        ? who + " caught " + Msg.b(name) + ", now a zombie villager, and locked them in the " + Msg.g("jail") + "."
                        : who + " caught " + article(name) + Msg.b(name) + " and locked it in the " + Msg.g("jail") + ".")
                        + (k.isEmpty() ? "" : " ~~" + k + ".~~") + after, ChatFormatting.GOLD);
            }
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} caught a {} for the jail at {},{},{}", guard.getName().getString(), name, c.x, c.y, c.z);
    }

    private static String article(String name) {
        return "AEIOU".indexOf(Character.toUpperCase(name.charAt(0))) >= 0 ? "an " : "a ";
    }

    private static void calm(Mob m) {
        unraid(m);
        m.setTarget(null);
        if (m instanceof NeutralMob n) {
            n.stopBeingAngry();
        }
        m.setLastHurtByMob(null);
        m.getBrain().eraseMemory(MemoryModuleType.ATTACK_TARGET);
    }

    /**
     * A raider taken prisoner is out of its raid: the raid doesn't wait on it (a wave ends when the rest are dead) and it
     * never joins another.
     */
    private static void unraid(Mob m) {
        if (m instanceof net.minecraft.world.entity.raid.Raider r) {
            r.setCanJoinRaid(false);
            var raid = r.getCurrentRaid();
            if (raid != null) {
                raid.removeFromRaid(r, false);
                r.setCurrentRaid(null);
            }
        }
    }

    /** Prisoners go after no one, and no mob goes after them (guards would shoot through the bars). */
    static void onTarget(net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent e) {
        LivingEntity to = e.getNewAboutToBeSetTarget();
        if (to != null && !e.getEntity().level().isClientSide() && (prisoner(e.getEntity()) || prisoner(to))) {
            e.setCanceled(true);
        }
    }

    /** Every second: prisoners kept harmless and in their cells (put back, or loose if the cell's broken). */
    private static void prisoners(MinecraftServer srv) {
        for (ServerLevel level : srv.getAllLevels()) {
            String dim = level.dimension().location() + "|";
            for (var en : LifeState.data.jails.entrySet()) {
                if (!en.getKey().startsWith(dim)) {
                    continue;
                }
                for (Cell c : en.getValue().cells) {
                    if (c.empty() && level.hasChunkAt(c.room()) && srv.getTickCount() % 100 < 20) {
                        letOut(level, en.getKey(), c); // a villager who wandered (or was built) into an empty cell
                    }
                    if (c.empty() || c.player() || !level.hasChunkAt(c.room())) {
                        continue;
                    }
                    Entity e;
                    try {
                        e = level.getEntity(UUID.fromString(c.who));
                    } catch (IllegalArgumentException ex) {
                        c.free();
                        continue;
                    }
                    if (!(e instanceof Mob m) || !m.isAlive()) {
                        continue; // not loaded yet
                    }
                    if (m.getTarget() != null) {
                        calm(m);
                    } else {
                        unraid(m); // (prisoners taken before this was so)
                    }
                    if (!m.getMainHandItem().isEmpty()) {
                        m.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, net.minecraft.world.item.ItemStack.EMPTY);
                    }
                    if (m instanceof net.minecraft.world.entity.monster.ZombieVillager z && inCell(c, m)) {
                        tend(level, en.getKey(), c, z);
                    }
                    if (inCell(c, m)) {
                        continue;
                    }
                    if (usable(level, c) && m.distanceToSqr(c.centre()) < 8 * 8) {
                        m.teleportTo(c.centre().x, c.y, c.centre().z); // slipped through somehow: back it goes
                        continue;
                    }
                    loose(level, m, c);
                }
            }
            trials(level);
        }
    }

    /** On a prisoner: the jail gave it its name ("Zombie"), to come off again when it's let go. */
    static final String JAILNAME = "villages_rebuilt:jailname";

    /** A prisoner let go or loose: the name the jail gave it comes off (one of its own stays). */
    private static void unname(Mob m) {
        if (m.getPersistentData().getBoolean(JAILNAME)) {
            m.setCustomName(null);
        }
        m.getPersistentData().remove(JAILNAME);
    }

    // ---------------------------------------------------------------- curing zombie villagers

    /** The village has a cleric (awake or not): its jailed zombie villagers are cured, not tried. */
    static boolean hasCleric(ServerLevel level, BlockPos main) {
        return Laws.folk(level, main).stream().anyMatch(Clerics::isCleric);
    }

    /** The village's cleric nearest to {@code near}, awake; or null. */
    private static net.minecraft.world.entity.npc.Villager cleric(ServerLevel level, BlockPos main, BlockPos near) {
        net.minecraft.world.entity.npc.Villager best = null;
        for (net.minecraft.world.entity.npc.Villager v : Laws.folk(level, main)) {
            if (Clerics.isCleric(v) && !v.isSleeping() && (best == null || v.distanceToSqr(near.getCenter()) < best.distanceToSqr(near.getCenter()))) {
                best = v;
            }
        }
        return best;
    }

    private static final String[] CURE_START = {"Hold still, %s. This will help.", "Easy now, %s. We'll have you back.",
            "Steady, %s. This won't hurt for long."};
    private static final String[] CURE_FEED = {"Now eat this. All of it.", "Here, eat this golden apple.",
            "Eat this, and rest."};

    /**
     * A jailed zombie villager, each second: from the day after they were caught (in working hours), the village's
     * cleric comes to the cell, splashes them with a potion of weakness and feeds them a golden apple, and the cure
     * begins. Being cured, they're let out ({@link #cured}).
     */
    private static void tend(ServerLevel level, String vk, Cell c, net.minecraft.world.entity.monster.ZombieVillager z) {
        if (z.isConverting()) {
            c.cure = 2;
            return;
        }
        if (c.cure == 2) {
            c.cure = 0; // the cure didn't take: the cleric comes again
        }
        long now = level.getGameTime(), tod = level.getDayTime() % 24000L, day = Calendar.day(level);
        if (c.cureDay < 0) {
            c.cureDay = day + 1;
        }
        if (day < c.cureDay || tod < 1000 || tod >= 11000) {
            return;
        }
        BlockPos main = Works.bellOf(level, vk);
        net.minecraft.world.entity.npc.Villager cl = main == null ? null : cleric(level, main, c.room());
        if (cl == null) {
            c.cure = 0;
            c.cureAt = 0;
            return;
        }
        BlockPos spot = outsideSpot(level, c, main);
        String who = c.name, clName = cl.getName().getString();
        if (c.cure == 0) {
            if (c.cureAt == 0) {
                c.cureAt = now; // setting out
            }
            Builds.keepFor(level, cl, spot, c.room(), 100);
            double d = cl.distanceToSqr(spot.getBottomCenter());
            // there, or near enough after a while (or a minute on, wherever they've got to)
            if (d > 2.5 * 2.5 && !(d < 8 * 8 && now - c.cureAt > 600) && now - c.cureAt < 1200) {
                return;
            }
            cl.getLookControl().setLookAt(z);
            cl.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
            Votes.speakAt(level, spot, clName, cl, String.format(CURE_START[RNG.nextInt(CURE_START.length)], who));
            // a real splash potion, thrown at them: it breaks on the bars (or on them), close enough either way
            var potion = new net.minecraft.world.entity.projectile.ThrownPotion(level, cl);
            potion.setItem(net.minecraft.world.item.alchemy.PotionContents.createItemStack(
                    net.minecraft.world.item.Items.SPLASH_POTION, net.minecraft.world.item.alchemy.Potions.WEAKNESS));
            Vec3 aim = z.getBoundingBox().getCenter().subtract(cl.getEyePosition());
            potion.shoot(aim.x, aim.y + aim.horizontalDistance() * 0.15, aim.z, 0.55f, 0.5f);
            level.addFreshEntity(potion);
            level.playSound(null, cl.blockPosition(), SoundEvents.SPLASH_POTION_THROW, SoundSource.NEUTRAL, 0.8f, 0.9f);
            z.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.WEAKNESS, 1200));
            c.cure = 1;
            c.cureAt = now + 60;
            LifeState.save();
        } else if (c.cure == 1 && now >= c.cureAt) {
            Builds.keepFor(level, cl, spot, c.room(), 60);
            cl.getLookControl().setLookAt(z);
            Votes.speakAt(level, spot, clName, cl, CURE_FEED[RNG.nextInt(CURE_FEED.length)]);
            level.playSound(null, z.blockPosition(), SoundEvents.GENERIC_EAT, SoundSource.NEUTRAL, 1f, 1f);
            if (startCure(z, 3600 + RNG.nextInt(2401))) {
                c.cure = 2;
                for (ServerPlayer p : level.players()) {
                    if (p.distanceToSqr(c.centre()) < 96 * 96) {
                        Works.say(p, Msg.g(clName) + " has begun curing " + Msg.b(who) + ". ~~It takes a few minutes.~~",
                                ChatFormatting.GOLD);
                    }
                }
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} began curing {} in the jail", clName, who);
            } else {
                c.cure = 0;
                c.cureAt = 0;
                c.cureDay = day + 1;
            }
            LifeState.save();
        }
    }

    /** Starts Minecraft's own cure (what a weakened zombie villager fed a golden apple does). */
    private static boolean startCure(net.minecraft.world.entity.monster.ZombieVillager z, int ticks) {
        try {
            var m = net.minecraft.world.entity.monster.ZombieVillager.class.getDeclaredMethod("startConverting", UUID.class, int.class);
            m.setAccessible(true);
            m.invoke(z, null, ticks);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Couldn't start curing a zombie villager: {}", e.toString());
            return false;
        }
    }

    private static final String[] CURED = {"Where... where am I?", "I feel like myself again. Thank you.",
            "What happened to me?", "Thank you. I thought I was lost."};

    /**
     * A zombie villager cured (by the cleric, or a player): if they were in a cell, they walk free. The name of the
     * cleric who cured them ("" if none's by), or null if they weren't in the jail.
     */
    static String cured(ServerLevel level, Mob z, net.minecraft.world.entity.npc.Villager v) {
        if (z.getPersistentData().getBoolean(JAILNAME)) {
            v.setCustomName(null); // the jail's "Zombie Villager" isn't a name
            Gender.give(v);
        }
        v.getPersistentData().remove(JAILNAME);
        v.getPersistentData().remove(PRISONER);
        v.getPersistentData().remove(KILLS);
        String zid = z.getUUID().toString();
        String dim = level.dimension().location() + "|";
        for (var en : LifeState.data.jails.entrySet()) {
            if (!en.getKey().startsWith(dim)) {
                continue;
            }
            for (Cell c : en.getValue().cells) {
                if (!zid.equals(c.who)) {
                    continue;
                }
                BlockPos main = Works.bellOf(level, en.getKey());
                c.free();
                LifeState.save();
                BlockPos out = outsideSpot(level, c, main);
                v.teleportTo(out.getX() + 0.5, out.getY(), out.getZ() + 0.5);
                v.getNavigation().stop();
                String name = v.getName().getString();
                net.minecraft.world.entity.npc.Villager cl = main == null ? null : cleric(level, main, out);
                String by = cl == null ? "" : cl.getName().getString();
                if (cl != null && cl.distanceToSqr(v) < 16 * 16) {
                    Votes.speakAt(level, out, cl.getName().getString(), cl, "Welcome back, " + name + ".");
                }
                Votes.speakAt(level, out, name, v, CURED[RNG.nextInt(CURED.length)]);
                for (ServerPlayer p : level.players()) {
                    if (p.distanceToSqr(v) < 96 * 96) {
                        Works.say(p, "**" + Msg.g(name) + " is cured** and walks free of the jail.", ChatFormatting.GOLD);
                    }
                }
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} was cured and let out of the jail", name);
                return by;
            }
        }
        return null;
    }

    /** Villagers, guards and golems shut in an empty cell (not prisoners): out beside it. */
    private static void letOut(ServerLevel level, String vk, Cell c) {
        List<Mob> in = level.getEntitiesOfClass(Mob.class, new AABB(c.x, c.y, c.z, c.x + c.w, c.y + c.h, c.z + c.d),
                m -> m.isAlive() && !prisoner(m) && (m instanceof net.minecraft.world.entity.npc.AbstractVillager
                        || GuardCompat.isGuard(m) || m instanceof IronGolem));
        if (in.isEmpty() || !usable(level, c)) {
            return; // nobody, or the cell's open anyway
        }
        BlockPos out = outsideSpot(level, c, Works.bellOf(level, vk));
        for (Mob m : in) {
            m.teleportTo(out.getX() + 0.5, out.getY(), out.getZ() + 0.5);
            m.getNavigation().stop();
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} was shut in an empty jail cell; let out", m.getName().getString());
        }
    }

    /** Beside a cell, on the side nearest the bell: where someone let out stands. */
    private static BlockPos outsideSpot(ServerLevel level, Cell c, BlockPos main) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        int[][] spots = {{-2, 0}, {-2, 1}, {3, 0}, {3, 1}, {0, -2}, {1, -2}, {0, 3}, {1, 3}};
        for (int[] s : spots) {
            for (int dy = -1; dy <= 2; dy++) {
                BlockPos q = new BlockPos(c.x + s[0], c.y + dy, c.z + s[1]);
                if (solid(level, q.below()) && !solid(level, q) && !solid(level, q.above())) {
                    double d = main == null ? 0 : q.distSqr(main);
                    if (d < bd) {
                        best = q;
                        bd = d;
                    }
                    break;
                }
            }
        }
        if (best == null) {
            int x = c.x - 2, z = c.z;
            best = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
        }
        return best;
    }

    /** A prisoner out of a broken cell: a monster again. */
    private static void loose(ServerLevel level, Mob m, Cell c) {
        m.getPersistentData().remove(PRISONER);
        unname(m);
        c.free();
        LifeState.save();
        for (ServerPlayer p : level.players()) {
            if (p.distanceToSqr(m) < 64 * 64) {
                Works.say(p, "!!The " + m.getType().getDescription().getString() + " has escaped the jail!!", ChatFormatting.GOLD);
            }
        }
    }

    /** Executed prisoners' drops go to the village's Disposal. */
    static void onDrops(net.neoforged.neoforge.event.entity.living.LivingDropsEvent e) {
        if (!(e.getEntity().level() instanceof ServerLevel level) || !e.getEntity().getPersistentData().contains(EXECUTED)) {
            return;
        }
        BlockPos main = Works.bellOf(level, e.getEntity().getPersistentData().getString(EXECUTED));
        if (main == null) {
            return;
        }
        Storehouse.Box box = Storehouse.box(level, main, Storehouse.DISPOSAL);
        List<net.minecraft.world.entity.item.ItemEntity> left = new ArrayList<>();
        for (net.minecraft.world.entity.item.ItemEntity it : e.getDrops()) {
            net.minecraft.world.item.ItemStack rest = box.addItem(it.getItem().copy());
            if (!rest.isEmpty()) {
                it.setItem(rest);
                left.add(it);
            }
        }
        e.getDrops().clear();
        e.getDrops().addAll(left);
    }

    // ---------------------------------------------------------------- Trial Day

    /** Trials under way: village -> where the folk gather, and when the next prisoner goes. */
    private static final Map<String, long[]> TRIALS = new HashMap<>();

    private static List<Cell> held(Book b) {
        List<Cell> out = new ArrayList<>();
        for (Cell c : b.cells) {
            if (!c.empty() && !c.player()) {
                out.add(c);
            }
        }
        return out;
    }

    /** On Trial Day, from midday: the village gathers by the cells, and the prisoners are put to death one by one. */
    private static void trials(ServerLevel level) {
        if (!level.dimensionType().hasSkyLight()) {
            return; // no moon, no calendar (and no clearing the Overworld's trials)
        }
        if (!Calendar.TRIAL.equals(Calendar.today(level))) {
            String dim = level.dimension().location() + "|";
            TRIALS.keySet().removeIf(k -> k.startsWith(dim));
            return;
        }
        long tod = level.getDayTime() % 24000L, day = Calendar.day(level), now = level.getGameTime();
        if (tod < 6000 || tod >= 12000) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (ServerPlayer p : level.players()) {
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 96);
            if (bell == null) {
                continue;
            }
            BlockPos main = Crimes.main(level, bell);
            String vk = Builds.vkey(level, main);
            Book b = LifeState.data.jails.get(vk);
            if (!seen.add(vk) || b == null || b.trialDone == day) {
                continue;
            }
            List<Cell> left = new ArrayList<>(held(b));
            if (hasCleric(level, main)) {
                left.removeIf(Cell::zombieVillager); // to be cured, not tried
            }
            String place = Standing.placeName(level, main);
            long[] tr = TRIALS.get(vk);
            if (tr == null) {
                if (left.isEmpty()) {
                    b.trialDone = day; // an empty jail: nothing to try
                    LifeState.save();
                    continue;
                }
                BlockPos spot = front(level, left.get(0), main, 4);
                tr = new long[] {spot.asLong(), now + 400, 0}; // {where, next step at, 0 opening / 1 sentence / 2 carry out}
                TRIALS.put(vk, tr);
                BlockPos look = left.get(0).room();
                int i = 0;
                for (net.minecraft.world.entity.npc.Villager v : Laws.folk(level, main)) {
                    if (v.isSleeping() || v.isBaby()) {
                        continue;
                    }
                    double a = i++ * 2.4;
                    int x = spot.getX() + (int) Math.round(Math.cos(a) * (2 + i % 3)), z = spot.getZ() + (int) Math.round(Math.sin(a) * (2 + i % 3));
                    Builds.keepFor(level, v, Builds.groundAtPublic(level, x, z).above(), look, 2400);
                }
                for (ServerPlayer o : level.players()) {
                    if (o.distanceToSqr(main.getX(), main.getY(), main.getZ()) < 128 * 128) {
                        Works.say(o, "**It's [[Trial Day]]** in " + Msg.g(place) + ": the village gathers at the jail, where "
                                + Msg.g(left.size() + (left.size() == 1 ? " prisoner" : " prisoners")) + " will be put to death.",
                                ChatFormatting.GOLD);
                    }
                }
                LifeState.save();
                continue;
            }
            if (now < tr[1]) {
                continue;
            }
            BlockPos spot = BlockPos.of(tr[0]);
            Mob judge = Votes.elderNear(level, bell, spot, 32);
            if (judge == null) {
                judge = nearestGuard(level, spot.getCenter(), 24);
            }
            String judgeName = judge == null ? null : judge.getName().getString();
            if (left.isEmpty()) {
                b.trialDone = day;
                TRIALS.remove(vk);
                LifeState.save();
                if (judge != null && tr[2] != 0) {
                    Votes.speakAt(level, spot, judgeName, judge, "That's the last of them. Back to your day, everyone.");
                }
                for (ServerPlayer o : level.players()) {
                    if (o.distanceToSqr(main.getX(), main.getY(), main.getZ()) < 128 * 128) {
                        Works.say(o, "The trial in " + Msg.g(place) + " is over. ~~What they left behind is in the Disposal.~~",
                                ChatFormatting.GOLD);
                    }
                }
                continue;
            }
            Cell c = left.get(0);
            Entity e = null;
            try {
                e = level.getEntity(UUID.fromString(c.who));
            } catch (IllegalArgumentException ignored) {
            }
            tr[1] = now + 100; // five seconds between them
            if (!(e instanceof Mob m) || !m.isAlive()) {
                if (level.hasChunkAt(c.room())) {
                    c.free(); // gone (and not just unloaded)
                    LifeState.save();
                }
                continue;
            }
            if (judge != null && tr[2] == 0) {
                tr[2] = 1;
                Votes.speakAt(level, spot, judgeName, judge, "Thank you all for coming. " + (left.size() == 1
                        ? "One prisoner answers" : capital(Votes.words(left.size())) + " prisoners answer")
                        + " to the village today.");
                continue;
            }
            if (judge != null && tr[2] == 1) {
                tr[2] = 2;
                tr[1] = now + 50;
                String what = c.name.toLowerCase(java.util.Locale.ROOT);
                String did = killText(c.kills);
                if (Zombies.former(e)) {
                    Votes.speakAt(level, spot, judgeName, judge, c.name + " was one of us. With no " + Msg.CLERIC + " to cure them,"
                            + " the village must put them to rest.");
                    continue;
                }
                Votes.speakAt(level, spot, judgeName, judge, "This " + what + (did.isEmpty() ? " was caught within our walls."
                        : " " + Character.toLowerCase(did.charAt(0)) + java.util.regex.Pattern.compile("\\d+").matcher(did.substring(1))
                                .replaceAll(mr -> Votes.words(Integer.parseInt(mr.group()))) + ".")
                        + " The village puts it to death.");
                continue;
            }
            tr[2] = 1;
            Mob g = nearestGuard(level, c.centre(), 16);
            if (g != null) {
                g.getLookControl().setLookAt(m);
                g.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
            }
            String k = killText(c.kills), name = c.name; // (the death clears the cell)
            boolean former = Zombies.former(m);
            m.getPersistentData().putString(EXECUTED, vk);
            level.sendParticles(net.minecraft.core.particles.ParticleTypes.CRIT, m.getX(), m.getY() + 1, m.getZ(), 20, 0.3, 0.5, 0.3, 0.1);
            level.playSound(null, m.blockPosition(), SoundEvents.PLAYER_ATTACK_STRONG, SoundSource.HOSTILE, 1f, 0.8f);
            m.kill();
            if (judge == null) {
                for (ServerPlayer o : level.players()) {
                    if (o.distanceToSqr(m) < 96 * 96) {
                        Works.say(o, "The village puts the " + Msg.b(name) + " to death." + (k.isEmpty() ? "" : " ~~" + k + ".~~"),
                                ChatFormatting.GOLD);
                    }
                }
            } else {
                Mob j0 = judge;
                List<net.minecraft.world.entity.npc.Villager> crowd = new ArrayList<>(level.getEntitiesOfClass(
                        net.minecraft.world.entity.npc.Villager.class, new net.minecraft.world.phys.AABB(spot).inflate(12, 4, 12),
                        v -> v.isAlive() && !v.isBaby() && !v.isSleeping() && v != j0));
                if (!crowd.isEmpty()) {
                    java.util.Random r = new java.util.Random();
                    var v = crowd.get(r.nextInt(crowd.size()));
                    Votes.speakAt(level, spot, v.getName().getString(), v, former
                            ? String.format(MOURN[r.nextInt(MOURN.length)], name) : CROWD[r.nextInt(CROWD.length)]);
                }
            }
            VillagesRebuilt.LOG.info("[villages_rebuilt] Trial Day in {}: the {} was put to death", place, name);
        }
    }

    private static final String[] MOURN = {"Rest well, %s.", "Goodbye, %s.", "I'll miss you, %s.",
            "May you find peace, %s."};
    private static final String[] CROWD = {"Good riddance.", "Justice is done.", "It won't trouble us again.",
            "About time.", "Rest easy, everyone.", "One less of them."};

    private static String capital(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** A spot {@code out} blocks out from a cell, on the side facing the bell. */
    private static BlockPos front(ServerLevel level, Cell c, BlockPos main, int out) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (int[] d : new int[][] {{-out, 0}, {out + 1, 0}, {0, -out}, {0, out + 1}}) {
            int x = c.x + d[0] + (d[0] == 0 ? 1 : 0), z = c.z + d[1] + (d[1] == 0 ? 1 : 0);
            BlockPos g = Builds.groundAtPublic(level, x, z).above();
            double dd = g.distSqr(main);
            if (dd < bd) {
                best = g;
                bd = dd;
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- pardons

    /** The next Trial Day from today (today included). */
    private static long nextTrial(long day) {
        long d = day;
        while (!Calendar.TRIAL.equals(Calendar.kind(d))) {
            d++;
        }
        return d;
    }

    /** A pardon vote held that day would come before the prisoners are tried. */
    static boolean beforeTrial(ServerLevel level, long voteDay) {
        return voteDay < nextTrial(Calendar.day(level));
    }

    /** The monsters in this village's jail. */
    static List<Cell> prisoners(ServerLevel level, BlockPos bell) {
        Book b = LifeState.data.jails.get(Builds.vkey(level, Crimes.main(level, bell)));
        return b == null ? List.of() : held(b);
    }

    private static Cell cellOf(ServerLevel level, BlockPos bell, String who) {
        for (Cell c : prisoners(level, bell)) {
            if (c.who.equals(who)) {
                return c;
            }
        }
        return null;
    }

    /** A pardon vote item for this prisoner, or null. */
    static Votes.Item pardonItem(ServerLevel level, BlockPos bell, String who) {
        Cell c = cellOf(level, bell, who);
        return c == null ? null : Votes.item("pardon", "", c.who, c.name, "Pardon the " + c.name);
    }

    /** Now and then a villager wants a prisoner spared: a pardon for one of them, if the vote's before Trial Day. */
    static Votes.Item pardonSuggestion(ServerLevel level, BlockPos bell, long voteDay) {
        List<Cell> in = prisoners(level, bell);
        if (in.isEmpty() || !beforeTrial(level, voteDay)) {
            return null;
        }
        return pardonItem(level, bell, in.get(RNG.nextInt(in.size())).who);
    }

    /**
     * How much the village wants this prisoner spared: zombies and skeletons hardly ever, spiders seldom, slimes
     * readily enough; every villager, guard, golem or animal it killed weighs heavily against it.
     */
    static int pardonNeed(ServerLevel level, BlockPos bell, String who) {
        Cell c = cellOf(level, bell, who);
        if (c == null) {
            return -60;
        }
        String k = c.kind.substring(c.kind.indexOf(':') + 1);
        int s = k.contains("zombie") || k.contains("skeleton") || k.equals("husk") || k.equals("drowned") || k.equals("stray")
                || k.equals("bogged") ? -45 : k.contains("spider") ? -22 : k.contains("slime") || k.equals("magma_cube") ? 2 : -30;
        return s - Math.min(75, c.kills.size() * 25);
    }

    /** Pardoned: an animal joins the village's livestock in the pen; anything else is led out past the palisade. */
    static void pardon(ServerLevel level, BlockPos bell, String who) {
        Cell c = cellOf(level, bell, who);
        if (c == null) {
            return;
        }
        Entity e = null;
        try {
            e = level.getEntity(UUID.fromString(who));
        } catch (IllegalArgumentException ignored) {
        }
        String name = c.name;
        c.free();
        LifeState.save();
        BlockPos main = Crimes.main(level, bell);
        boolean animal = e instanceof net.minecraft.world.entity.animal.Animal;
        if (e instanceof Mob m) {
            m.getPersistentData().remove(PRISONER);
            unname(m);
            BlockPos to;
            if (animal) {
                BlockPos pen = Recruits.pen(level, main);
                to = pen != null ? pen : main;
                to = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, to.offset(RNG.nextInt(3) - 1, 0, RNG.nextInt(3) - 1));
                Livestock.mark(level, main, m); // one of the village's own now
            } else {
                // out past the palisade (or the village's edge), on the jail's side
                Vec3 dir = new Vec3(c.centre().x - main.getX(), 0, c.centre().z - main.getZ());
                dir = dir.lengthSqr() < 1 ? new Vec3(1, 0, 0) : dir.normalize();
                double r = Targets.bounds(level, main) + 6;
                int x = (int) Math.floor(main.getX() + dir.x * r), z = (int) Math.floor(main.getZ() + dir.z * r);
                to = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
            }
            level.sendParticles(net.minecraft.core.particles.ParticleTypes.POOF, m.getX(), m.getY() + 1, m.getZ(), 12, 0.3, 0.5, 0.3, 0.02);
            m.teleportTo(to.getX() + 0.5, to.getY(), to.getZ() + 0.5);
            m.getNavigation().stop();
        }
        for (ServerPlayer p : level.players()) {
            if (p.distanceToSqr(main.getX(), main.getY(), main.getZ()) < 128 * 128) {
                Works.say(p, "The " + Msg.b(name) + " is " + Msg.g("pardoned") + (animal ? " and joins the village's livestock."
                        : ", led out past the edge of " + Msg.g(Standing.placeName(level, main)) + " and let go."), ChatFormatting.GOLD);
            }
        }
    }

    // ---------------------------------------------------------------- the Ledger

    /** "killed 2 villagers and a golem", or "". */
    static String killText(List<String> kills) {
        if (kills == null || kills.isEmpty()) {
            return "";
        }
        Map<String, Integer> n = new java.util.LinkedHashMap<>();
        for (String k : kills) {
            n.merge(k, 1, Integer::sum);
        }
        List<String> parts = new ArrayList<>();
        for (var en : n.entrySet()) {
            String w = en.getKey();
            int k = en.getValue();
            parts.add(k == 1 ? ("aeiou".indexOf(w.charAt(0)) >= 0 ? "an " : "a ") + w
                    : k + " " + (w.equals("livestock") ? w : w + "s"));
        }
        String s = parts.size() == 1 ? parts.get(0)
                : String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.get(parts.size() - 1);
        return "Killed " + s;
    }

    private static String ago(ServerLevel level, long since) {
        long m = Math.max(0, level.getGameTime() - since) / 1200;
        return m < 1 ? "just now" : m < 60 ? m + (m == 1 ? " minute ago" : " minutes ago")
                : (m / 60) + ((m / 60) == 1 ? " hour ago" : " hours ago");
    }

    /** Threats → Jail: each cell, who's in it, what they've done, and a camera on it. */
    static void show(ServerPlayer p, ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        Book b = LifeState.data.jails.get(Builds.vkey(level, main));
        List<Net.Row> rows = new ArrayList<>();
        int i = 0, full = 0;
        if (b != null) {
            for (Cell c : b.cells) {
                i++;
                String title = "Cell " + i + (c.auto ? "" : " · built by hand");
                String sub;
                List<String> icon;
                if (c.empty()) {
                    sub = c.reserved ? "Empty · reserved" : "Empty";
                    icon = List.of("minecraft:iron_bars");
                } else {
                    full++;
                    String k = killText(c.kills);
                    if (c.player()) {
                        sub = c.name + " · jailed " + ago(level, c.since) + (c.stage == 3 ? " · serving time" : c.stage == 2 ? " · fines read" : " · waiting for a guard");
                        icon = List.of("minecraft:player_head");
                    } else {
                        sub = c.name + (c.zombieVillager() && !"Zombie Villager".equals(c.name) ? " · a zombie villager" : "")
                                + " · caught " + ago(level, c.since);
                        if (c.zombieVillager()) {
                            sub += c.cure == 2 ? " · being cured" : hasCleric(level, Crimes.main(level, bell))
                                    ? (Calendar.day(level) < c.cureDay ? " · the " + Msg.CLERIC + " comes tomorrow" : " · the " + Msg.CLERIC + " comes today")
                                    : " · no " + Msg.CLERIC + ", so faces Trial Day";
                        }
                        icon = Threats.egg(c.kind);
                        if (icon.isEmpty()) {
                            icon = List.of("minecraft:iron_bars");
                        }
                    }
                    if (!k.isEmpty()) {
                        sub += " · " + k;
                    }
                }
                rows.add(new Net.Row(title, sub, icon, "View", Net.view(c.x - 1, c.y - 1, c.z - 1, c.x + c.w, c.y + c.h, c.z + c.d)));
            }
        }
        if (rows.isEmpty()) {
            rows.add(new Net.Row("No cells yet", b != null && b.made ? "Mark cells you've built with the Rallying Flag (Jail)"
                    : "The village will put up its jail once there's a quiet spot near the bell"));
        }
        rows.add(Net.divider("Your own cells"));
        rows.add(new Net.Row("Mark a cell anywhere", "Click the floor inside it with the Rallying Flag (Jail); walls round it keep prisoners in",
                List.of("minecraft:iron_bars"), "", ""));
        Net.show(p, new Net.Board("ledger", "Jail", Standing.placeName(level, main) + " · " + (i - full) + " of " + i
                + (i == 1 ? " cell" : " cells") + " free", List.of(new Net.Page("Cells", rows, List.of())), 0, true));
    }
}
