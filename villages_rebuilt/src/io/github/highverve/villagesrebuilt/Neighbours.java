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

    /** Words in a structure's name that mean nobody lives there (ruins, overrun villages, statues, camps...). */
    private static final Set<String> NOT_LIVED_IN = Set.of("ruin", "ruins", "ruined", "remnant", "remnants", "overrun",
            "abandoned", "destroyed", "burnt", "burned", "haunted", "zombie", "pillager", "camp", "ribbit", "statue",
            "outcast", "illager");

    /**
     * A lived-in village structure: vanilla's tag, or a mod structure with "village" (or "villages") as a word of its
     * name, and no word saying it's a ruin. ("villager_statue" or "remnant_classic_village" don't count.)
     */
    static boolean village(Holder<Structure> h) {
        return h.unwrapKey().map(k -> {
            String[] words = k.location().getPath().split("[/_\\-.]");
            boolean named = false;
            for (String w : words) {
                if (NOT_LIVED_IN.contains(w)) {
                    return false;
                }
                named |= w.equals("village") || w.equals("villages");
            }
            return named || h.is(StructureTags.VILLAGE);
        }).orElse(h.is(StructureTags.VILLAGE));
    }

    /** Remember that nobody lives at this village start (it's ruins), so it's never offered again. */
    static void markEmpty(ServerLevel level, ChunkPos start) {
        if (LifeState.data.emptyVillageStarts == null) {
            LifeState.data.emptyVillageStarts = new ArrayList<>();
        }
        String k = key(level, start);
        if (!LifeState.data.emptyVillageStarts.contains(k)) {
            LifeState.data.emptyVillageStarts.add(k);
            LifeState.save();
        }
        CACHE.clear();
    }

    static boolean isEmpty(ServerLevel level, ChunkPos start) {
        return empty(level, start);
    }

    /** It has people after all: offer it again. */
    static void unmarkEmpty(ServerLevel level, ChunkPos start) {
        if (LifeState.data.emptyVillageStarts != null && LifeState.data.emptyVillageStarts.remove(key(level, start))) {
            LifeState.save();
            CACHE.clear();
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} has people after all: offered as a neighbour again", name(level, start));
        }
    }

    private static boolean empty(ServerLevel level, ChunkPos start) {
        return LifeState.data.emptyVillageStarts != null && LifeState.data.emptyVillageStarts.contains(key(level, start));
    }

    /** The village structure this spot is part of, or null (not a world village, or not generated with one). */
    static ChunkPos startAt(ServerLevel level, BlockPos pos) {
        try {
            StructureStart s = level.structureManager().getStructureWithPieceAt(pos, Neighbours::village);
            if (s == null || !s.isValid()) {
                s = villageAround(level, pos); // between its buildings, or above or below them
            }
            return s != null && s.isValid() ? s.getChunkPos() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * The village whose ground this column is part of, at any height (above its roofs, below its cellars): the
     * structures the chunk belongs to, not the pieces at this exact spot. Null when there's none.
     */
    static StructureStart villageAround(ServerLevel level, BlockPos pos) {
        try {
            var reg = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
            StructureStart[] found = {null};
            for (var en : level.structureManager().getAllStructuresAt(pos).entrySet()) {
                if (!village(reg.wrapAsHolder(en.getKey()))) {
                    continue;
                }
                level.structureManager().fillStartsForStructure(en.getKey(), en.getValue(), st -> {
                    if (found[0] == null && st.isValid()) {
                        found[0] = st;
                    }
                });
                if (found[0] != null) {
                    return found[0];
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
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
                if (empty(level, a[0])) {
                    continue;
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
