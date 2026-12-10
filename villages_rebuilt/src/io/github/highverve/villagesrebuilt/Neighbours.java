package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

/**
 * The villages around a village, found from the world's seed the way a map finds them (nothing loaded or generated),
 * each with a name of its own from the start. The name is worked out from the seed and where the village stands, kept
 * once given, and is the name the village has when someone first walks into it: a village heard of is the village
 * found. (A village already visited keeps the name it has.)
 */
final class Neighbours {
    private Neighbours() {
    }

    /** A village nearby: where its start is, its name, how far and which way from here. */
    record Near(ChunkPos start, String name, int dist, String dir, BlockPos at) {
    }

    /** How far out to look (blocks). */
    private static final int RANGE = 3000;
    private static final Map<String, List<Near>> CACHE = new HashMap<>();

    static void clear() {
        CACHE.clear();
    }

    private static Map<String, String> preNames() {
        if (LifeState.data.villagePreNames == null) {
            LifeState.data.villagePreNames = new HashMap<>();
        }
        return LifeState.data.villagePreNames;
    }

    private static String key(ServerLevel level, ChunkPos c) {
        return level.dimension().location() + "|" + c.x + "," + c.z;
    }

    /** A village structure (vanilla's tag, or anything a mod calls a village). */
    static boolean village(Holder<Structure> h) {
        return h.is(StructureTags.VILLAGE)
                || h.unwrapKey().map(k -> k.location().getPath().contains("village")).orElse(false);
    }

    /** The village structure this spot is part of, or null (not a world village, or not generated with one). */
    static ChunkPos startAt(ServerLevel level, BlockPos pos) {
        try {
            StructureStart s = level.structureManager().getStructureWithPieceAt(pos, Neighbours::village);
            return s != null && s.isValid() ? s.getChunkPos() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Has this village been named before anyone came (it was spoken of)? */
    static String spokenOf(ServerLevel level, ChunkPos start) {
        return start == null ? null : preNames().get(key(level, start));
    }

    /** The village's name: the one it was given, a visited village's own, or a new one worked out from the seed. */
    static String name(ServerLevel level, ChunkPos start) {
        String k = key(level, start);
        String have = preNames().get(k);
        if (have != null) {
            return have;
        }
        BlockPos mid = start.getMiddleBlockPosition(64);
        String visited = Standing.givenNear(level, mid.getX(), mid.getZ(), 96);
        String n = visited != null ? visited : Settlements.randomName(new Random(level.getSeed() * 31 + start.toLong()));
        preNames().put(k, n);
        LifeState.save();
        return n;
    }

    /** The {@code n} nearest villages to {@code from} (not counting one whose start is {@code self}), nearest first. */
    static List<Near> nearest(ServerLevel level, BlockPos from, ChunkPos self, int n) {
        String ck = level.dimension().location() + "|" + from.getX() / 64 + "," + from.getZ() / 64 + "|" + n;
        List<Near> hit = CACHE.get(ck);
        if (hit != null) {
            return hit;
        }
        List<Near> out = new ArrayList<>();
        try {
            var state = level.getChunkSource().getGeneratorState();
            long seed = state.getLevelSeed();
            Set<Long> seen = new HashSet<>();
            List<ChunkPos[]> found = new ArrayList<>();
            int fx = from.getX() >> 4, fz = from.getZ() >> 4, range = RANGE >> 4;
            for (Holder<Structure> h : level.registryAccess().registryOrThrow(Registries.STRUCTURE).holders().toList()) {
                if (!village(h)) {
                    continue;
                }
                for (StructurePlacement pl : state.getPlacementsForStructure(h)) {
                    if (!(pl instanceof RandomSpreadStructurePlacement rs)) {
                        continue;
                    }
                    int sp = rs.spacing();
                    for (int cx = Math.floorDiv(fx - range, sp); cx <= Math.floorDiv(fx + range, sp); cx++) {
                        for (int cz = Math.floorDiv(fz - range, sp); cz <= Math.floorDiv(fz + range, sp); cz++) {
                            ChunkPos c = rs.getPotentialStructureChunk(seed, cx * sp, cz * sp);
                            if (seen.contains(c.toLong()) || self != null && c.equals(self)) {
                                continue;
                            }
                            long dx = c.x - fx, dz = c.z - fz;
                            if (dx * dx + dz * dz > (long) range * range || !rs.isStructureChunk(state, c.x, c.z)) {
                                continue;
                            }
                            StructureCheckResult r = level.structureManager().checkStructurePresence(c, h.value(), pl, false);
                            if (r != StructureCheckResult.START_NOT_PRESENT) {
                                seen.add(c.toLong());
                                found.add(new ChunkPos[] {c});
                            }
                        }
                    }
                }
            }
            found.sort(Comparator.comparingLong(a -> {
                long dx = a[0].x - fx, dz = a[0].z - fz;
                return dx * dx + dz * dz;
            }));
            for (ChunkPos[] a : found) {
                if (out.size() >= n) {
                    break;
                }
                BlockPos at = a[0].getMiddleBlockPosition(64);
                double dx = at.getX() - from.getX(), dz = at.getZ() - from.getZ();
                int dist = (int) Math.sqrt(dx * dx + dz * dz);
                double angle = Math.atan2(dx, -dz); // 0 north, as expeditions reckon it
                out.add(new Near(a[0], name(level, a[0]), dist, Expeditions.direction(angle), at));
            }
        } catch (RuntimeException e) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Couldn't look for neighbouring villages: {}", e.toString());
        }
        CACHE.put(ck, out);
        return out;
    }
}
