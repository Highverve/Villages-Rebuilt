package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

/**
 * A fire in a village: villagers near it call out (a line over their heads, through Action Text), and those close to
 * it, by x and z only (so no one stands under a burning tree or roof), keep their distance till it's out.
 */
final class Fires {
    private Fires() {
    }

    /** How close to a burning block (x and z only) a villager won't stay. */
    private static final int TOO_CLOSE = 6;
    /** How far off a villager notices a fire and might call out. */
    private static final int NOTICE = 20;

    /** Burning blocks seen in villages, by dimension: where, and when seen. */
    private static final Map<String, LinkedHashMap<BlockPos, Long>> BURNING = new HashMap<>();
    /** When each villager last called out about a fire. */
    private static final Map<UUID, Long> SAID = new HashMap<>();
    /** When someone last called out, by dimension (so a blaze isn't a chorus). */
    private static final Map<String, Long> LAST_LINE = new HashMap<>();
    private static final RandomSource RNG = RandomSource.create();

    private static final String[] CLOSE = {
            "Fire! Get back!", "It's spreading, move!", "Mind the flames!", "Too hot! Away, away!",
            "Don't stand under it!", "My hat's smoking!", "Back, back, it's coming down!", "Watch the sparks!"};
    private static final String[] NEAR = {
            "Fire! Fire in the village!", "Someone fetch water!", "The house is burning!", "Who lit that?!",
            "Keep it off the roofs!", "Buckets! Where are the buckets?", "Stay clear of the smoke!", "Not again...",
            "We'll have to rebuild that.", "Is everyone out?", "Let it burn out, don't get close!",
            "Smell that? Something's burning!"};

    static void clear() {
        BURNING.clear();
        SAID.clear();
        LAST_LINE.clear();
    }

    /** A block caught fire in a village. */
    static void seen(ServerLevel level, BlockPos pos) {
        LinkedHashMap<BlockPos, Long> m = BURNING.computeIfAbsent(level.dimension().location().toString(), k -> new LinkedHashMap<>());
        if (m.size() >= 512 && !m.containsKey(pos)) {
            Iterator<BlockPos> it = m.keySet().iterator();
            it.next();
            it.remove();
        }
        m.put(pos.immutable(), level.getGameTime());
    }

    /** Once a second: forget what's burned out, move villagers off, and now and then someone calls out. */
    static void tick(MinecraftServer srv) {
        if (BURNING.isEmpty() || srv.getTickCount() % 20 != 0) {
            return;
        }
        for (ServerLevel level : srv.getAllLevels()) {
            String dim = level.dimension().location().toString();
            LinkedHashMap<BlockPos, Long> m = BURNING.get(dim);
            if (m == null || m.isEmpty()) {
                continue;
            }
            long now = level.getGameTime();
            List<BlockPos> fire = new ArrayList<>();
            m.entrySet().removeIf(en -> {
                BlockPos p = en.getKey();
                if (!level.hasChunkAt(p) || now - en.getValue() > 6000) {
                    return true;
                }
                if (!level.getBlockState(p).is(BlockTags.FIRE)) {
                    return true;
                }
                fire.add(p);
                return false;
            });
            if (fire.isEmpty()) {
                continue;
            }
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (BlockPos p : fire) {
                minX = Math.min(minX, p.getX());
                minY = Math.min(minY, p.getY());
                minZ = Math.min(minZ, p.getZ());
                maxX = Math.max(maxX, p.getX());
                maxY = Math.max(maxY, p.getY());
                maxZ = Math.max(maxZ, p.getZ());
            }
            AABB box = new AABB(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1).inflate(NOTICE, 16, NOTICE);
            List<Villager> near = level.getEntitiesOfClass(Villager.class, box, v -> v.isAlive() && !v.isSleeping());
            Villager speaker = null;
            boolean speakerClose = false;
            for (Villager v : near) {
                BlockPos f = nearest(fire, v);
                double dx = v.getX() - (f.getX() + 0.5), dz = v.getZ() - (f.getZ() + 0.5);
                double d = Math.sqrt(dx * dx + dz * dz);
                if (d > NOTICE) {
                    continue;
                }
                boolean close = d < TOO_CLOSE;
                if (close) {
                    flee(level, v, dx, dz, d);
                }
                Long said = SAID.get(v.getUUID());
                if ((said == null || now - said > 600) && (speaker == null || close && !speakerClose)) {
                    speaker = v;
                    speakerClose = close;
                }
            }
            Long last = LAST_LINE.get(dim);
            if (speaker != null && (last == null || now - last > 80) && RNG.nextInt(3) != 0) {
                String[] pool = speakerClose ? CLOSE : NEAR;
                say(level, speaker, pool[RNG.nextInt(pool.length)]);
                SAID.put(speaker.getUUID(), now);
                LAST_LINE.put(dim, now);
            }
        }
        if (SAID.size() > 2048) {
            SAID.clear();
        }
    }

    /** The burning block nearest a villager, by x and z. */
    private static BlockPos nearest(List<BlockPos> fire, Villager v) {
        BlockPos best = fire.get(0);
        double bd = Double.MAX_VALUE;
        for (BlockPos p : fire) {
            double dx = v.getX() - (p.getX() + 0.5), dz = v.getZ() - (p.getZ() + 0.5), d = dx * dx + dz * dz;
            if (d < bd) {
                bd = d;
                best = p;
            }
        }
        return best;
    }

    /** Off to somewhere a dozen blocks away from the fire, straight away from it (a little to one side if right on it). */
    private static void flee(ServerLevel level, Villager v, double dx, double dz, double d) {
        if (d < 0.5) {
            double a = RNG.nextDouble() * Math.PI * 2;
            dx = Math.cos(a);
            dz = Math.sin(a);
            d = 1;
        }
        double run = TOO_CLOSE + 8 - d;
        int tx = (int) Math.floor(v.getX() + dx / d * run), tz = (int) Math.floor(v.getZ() + dz / d * run);
        BlockPos to = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, new BlockPos(tx, 0, tz));
        v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(to, 0.7f, 1));
    }

    /** A line over the villager's head, for the players near enough to see it. */
    private static void say(ServerLevel level, Villager v, String line) {
        for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, v.getBoundingBox().inflate(48, 24, 48))) {
            io.github.highverve.villagesrebuilt.ui.Net.say(pl, v, line);
        }
    }
}
