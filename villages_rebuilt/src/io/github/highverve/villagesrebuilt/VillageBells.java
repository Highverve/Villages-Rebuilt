package io.github.highverve.villagesrebuilt;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BellAttachType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.phys.AABB;

/**
 * A bell for a village the world built without one. Some villages (CTOV's mountain, mesa and fortified plains
 * villages, and maybe others) have their bell only in a building that may not generate, and a village without a bell
 * has no Elder, calendar or records. When a player is in such a village, once it's all loaded and its people are
 * about, a plain bell goes up near the middle of its town centre: on a block of what the centre is mostly built of.
 * Once per village: a bell someone takes down later isn't put back.
 */
final class VillageBells {
    private VillageBells() {
    }

    /** Looks in a row finding no bell (so a bell still loading doesn't get a twin). */
    private static final Map<String, Integer> CHECKS = new HashMap<>();

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 100 != 61) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            try {
                check(p.serverLevel(), p);
            } catch (RuntimeException ex) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] Village bell check: {}", ex.toString());
            }
        }
    }

    private static void check(ServerLevel level, ServerPlayer p) {
        StructureStart s = Neighbours.villageAround(level, p.blockPosition());
        if (s == null || !s.isValid() || s.getPieces().isEmpty()) {
            return;
        }
        ChunkPos start = s.getChunkPos();
        String key = level.dimension().location() + "|" + start.x + "," + start.z;
        if (LifeState.data.belledStarts == null) {
            LifeState.data.belledStarts = new java.util.ArrayList<>();
        }
        BoundingBox centre = s.getPieces().get(0).getBoundingBox(); // the start piece: the town centre
        if (LifeState.data.belledStarts.contains(key)) {
            recheck(level, key, centre);
            return;
        }
        BlockPos mid = centre.getCenter();
        if (!loaded(level, centre) || hasBell(level, mid)) {
            if (hasBell(level, mid)) {
                remember(key); // it has one: nothing more to do here, ever
            }
            CHECKS.remove(key);
            return;
        }
        if (level.getEntitiesOfClass(AbstractVillager.class, new AABB(mid).inflate(112, 128, 112),
                v -> !(v instanceof WanderingTrader)).isEmpty()) {
            CHECKS.remove(key);
            return; // nobody about: a ruin, or its people not loaded yet
        }
        int n = CHECKS.merge(key, 1, Integer::sum);
        if (n < 3) {
            return; // look again before building anything
        }
        CHECKS.remove(key);
        BlockPos at = spot(level, centre);
        if (at == null) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] No room for a bell in the village at {}", mid.toShortString());
            remember(key);
            return;
        }
        BlockState base = commonest(level, centre);
        put(level, at, base);
        placed().put(key, at.above().asLong());
        remember(key);
        VillagesRebuilt.LOG.info("[villages_rebuilt] The village at {} had no bell: put one up at {} on {}", mid.toShortString(),
                at.above().toShortString(), base.getBlock().getDescriptionId());
    }

    private static Map<String, Long> placed() {
        if (LifeState.data.placedBells == null) {
            LifeState.data.placedBells = new HashMap<>();
        }
        return LifeState.data.placedBells;
    }

    /**
     * A bell this put up that ended up somewhere poor (on a roof, or on glass: older builds could) is moved, once, to a
     * proper spot. The village is filed under its bell, so what it had kept under the old one starts over.
     */
    private static void recheck(ServerLevel level, String key, BoundingBox centre) {
        Long at = placed().get(key);
        if (at == null || LifeState.data.bellsRechecked != null && LifeState.data.bellsRechecked.contains(key)) {
            return;
        }
        BlockPos bell = BlockPos.of(at), base = bell.below();
        if (!level.hasChunkAt(bell) || !loaded(level, centre)) {
            return;
        }
        if (LifeState.data.bellsRechecked == null) {
            LifeState.data.bellsRechecked = new java.util.ArrayList<>();
        }
        LifeState.data.bellsRechecked.add(key);
        LifeState.save();
        if (!level.getBlockState(bell).is(Blocks.BELL) || level.getBlockState(base).canOcclude() && ground(level, base.below())) {
            return; // gone already, or where it ought to be
        }
        BlockPos to = spot(level, centre);
        if (to == null) {
            return;
        }
        level.setBlock(bell, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(base, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        put(level, to, commonest(level, centre));
        placed().put(key, to.above().asLong());
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] Moved the bell put up at {} (on a roof or glass) to {}", bell.toShortString(),
                to.above().toShortString());
    }

    private static void put(ServerLevel level, BlockPos at, BlockState base) {
        BlockState over = level.getBlockState(at.above(2));
        if (!over.isAir()) {
            level.setBlock(at.above(2), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL); // the top of a tall plant
        }
        level.setBlock(at, base, Block.UPDATE_ALL);
        level.setBlock(at.above(), Blocks.BELL.defaultBlockState().setValue(BellBlock.ATTACHMENT, BellAttachType.FLOOR)
                .setValue(BellBlock.FACING, Direction.NORTH), Block.UPDATE_ALL);
    }

    /** Solid, dry ground that isn't a roof (nothing hollow right under it) or a path or field. */
    private static boolean ground(ServerLevel level, BlockPos g) {
        BlockState ground = level.getBlockState(g);
        if (!ground.isFaceSturdy(level, g, Direction.UP) || !ground.canOcclude() || !ground.getFluidState().isEmpty()
                || ground.is(Blocks.DIRT_PATH) || ground.is(Blocks.FARMLAND) || ground.hasBlockEntity()) {
            return false;
        }
        for (int k = 1; k <= 4; k++) {
            BlockState under = level.getBlockState(g.below(k));
            if (under.isAir() || !under.isCollisionShapeFullBlock(level, g.below(k)) && under.getFluidState().isEmpty()) {
                return false; // a room, a hollow or an overhang beneath: a roof, not the ground
            }
        }
        return true;
    }

    private static void remember(String key) {
        LifeState.data.belledStarts.add(key);
        LifeState.save();
    }

    private static boolean loaded(ServerLevel level, BoundingBox b) {
        for (int x = b.minX() - 64; x <= b.maxX() + 64; x += 16) {
            for (int z = b.minZ() - 64; z <= b.maxZ() + 64; z += 16) {
                if (!level.hasChunkAt(new BlockPos(x, b.minY(), z))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean hasBell(ServerLevel level, BlockPos mid) {
        return level.getPoiManager().findClosest(h -> h.is(PoiTypes.MEETING), mid, 128, PoiManager.Occupancy.ANY).isPresent();
    }

    /** The open, outdoor spot nearest the middle of the town centre: solid ground, three blocks of air, sky above. */
    private static BlockPos spot(ServerLevel level, BoundingBox b) {
        BlockPos mid = b.getCenter();
        int reach = Math.max(b.getXSpan(), b.getZSpan()) / 2 + 16;
        for (int r = 0; r <= reach; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
                        continue; // the ring at this distance
                    }
                    BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, mid.offset(dx, 0, dz));
                    if (Palisades.terrainSlab(level.getBlockState(top.below()))) {
                        top = top.below(); // a terrain slab gives way to the pedestal, which stands on the ground under it
                    }
                    if (top.getY() < b.minY() - 4 || top.getY() > b.maxY() + 8) {
                        continue; // a cliff top or a hollow, not the square
                    }
                    if (fits(level, top)) {
                        return top;
                    }
                }
            }
        }
        return null;
    }

    /** Air, a plant or snow layer to clear away, or (where the pedestal goes) a terrain slab. */
    private static boolean clear(BlockState s, boolean pedestal) {
        if (s.isAir() || pedestal && Palisades.terrainSlab(s)) {
            return true;
        }
        return s.canBeReplaced() && s.getFluidState().isEmpty() && !s.hasBlockEntity();
    }

    private static boolean fits(ServerLevel level, BlockPos top) {
        if (!ground(level, top.below())) {
            return false;
        }
        for (int y = 0; y < 3; y++) {
            if (!clear(level.getBlockState(top.above(y)), y == 0)) {
                return false;
            }
        }
        if (!level.canSeeSky(top.above())) {
            return false;
        }
        for (Direction d : Direction.Plane.HORIZONTAL) {
            for (int y = 0; y < 2; y++) {
                BlockState side = level.getBlockState(top.relative(d).above(y));
                if (side.getBlock() instanceof DoorBlock || side.getBlock() instanceof BedBlock
                        || side.getBlock() instanceof FenceGateBlock || !side.getFluidState().isEmpty()) {
                    return false; // not in a doorway or a gate
                }
            }
            if (level.getBlockState(top.relative(d).below()).is(Blocks.DIRT_PATH)
                    && level.getBlockState(top.relative(d.getOpposite()).below()).is(Blocks.DIRT_PATH)) {
                return false; // not across a path
            }
        }
        return true;
    }

    /** What the town centre is mostly built of (natural ground and plants aside); cobblestone if nothing stands out. */
    private static BlockState commonest(ServerLevel level, BoundingBox b) {
        Map<Block, Integer> count = new HashMap<>();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        int step = Math.max(1, Math.max(b.getXSpan(), b.getZSpan()) / 48); // big centres sampled, not every block
        for (int x = b.minX(); x <= b.maxX(); x += step) {
            for (int z = b.minZ(); z <= b.maxZ(); z += step) {
                for (int y = b.minY(); y <= b.maxY(); y++) {
                    BlockState st = level.getBlockState(m.set(x, y, z));
                    if (built(level, m, st)) {
                        count.merge(st.getBlock(), 1, Integer::sum);
                    }
                }
            }
        }
        return count.entrySet().stream().filter(e -> e.getValue() >= 8).max(Map.Entry.comparingByValue())
                .map(e -> e.getKey().defaultBlockState()).orElse(Blocks.COBBLESTONE.defaultBlockState());
    }

    private static boolean built(ServerLevel level, BlockPos at, BlockState st) {
        if (st.isAir() || !st.canOcclude() || Palisades.terrainSlab(st) || "terrain_slabs".equals(net.minecraft.core.registries.BuiltInRegistries.BLOCK
                .getKey(st.getBlock()).getNamespace()) || !st.getFluidState().isEmpty() || st.hasBlockEntity() || !st.isCollisionShapeFullBlock(level, at)) {
            return false;
        }
        return !(st.is(BlockTags.DIRT) || st.is(BlockTags.SAND) || st.is(BlockTags.BASE_STONE_OVERWORLD)
                || st.is(BlockTags.LEAVES) || st.is(BlockTags.TERRACOTTA) || st.is(BlockTags.SNOW) || st.is(BlockTags.ICE)
                || st.is(Blocks.GRAVEL) || st.is(Blocks.CLAY) || st.is(Blocks.FARMLAND) || st.is(Blocks.DIRT_PATH)
                || st.is(BlockTags.COAL_ORES) || st.is(BlockTags.IRON_ORES) || st.is(BlockTags.COPPER_ORES)
                || st.is(Blocks.SANDSTONE) || st.is(Blocks.RED_SANDSTONE) || st.is(Blocks.CALCITE) || st.is(Blocks.TUFF)
                || st.is(Blocks.MOSS_BLOCK) || st.is(Blocks.BEDROCK) || st.is(BlockTags.LOGS) && !st.getBlock().builtInRegistryHolder()
                        .key().location().getPath().startsWith("stripped") && level.getBlockState(at.above()).is(BlockTags.LEAVES));
    }
}
