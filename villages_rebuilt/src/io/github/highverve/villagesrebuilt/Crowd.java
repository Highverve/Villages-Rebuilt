package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.behavior.BlockPosTracker;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.AABB;

/**
 * The crowd at the bell. During Founders' Day fireworks the village stays out in the square, watching the rockets
 * and calling out at the bursts. Otherwise, whenever folk are gathered, someone now and then says a short scripted
 * line (no AI) that fits: sniffling at a funeral, cheering at a wedding, small talk about what's going on in town.
 * The lines themselves live with Village Voices (config/village_voices/crowd_lines.json); this picks who and what about.
 */
final class Crowd {
    private static final class Show {
        ServerLevel level;
        BlockPos bell;
        long until;
        final Set<Integer> rockets = new HashSet<>();
        List<UUID> folk = new ArrayList<>();
        /** Open ground under the sky near the bell (a roofed bell's crowd steps out from under it to watch). */
        List<BlockPos> open;
    }

    /** Ground near the bell, about its level, with the sky above: nearest first. */
    private static List<BlockPos> openSky(ServerLevel level, BlockPos bell) {
        List<BlockPos> out = new ArrayList<>();
        for (int x = -12; x <= 12; x++) {
            for (int z = -12; z <= 12; z++) {
                if (x * x + z * z < 9 || x * x + z * z > 144) {
                    continue;
                }
                for (int dy : new int[] {0, -1, 1, -2, 2}) {
                    BlockPos q = bell.offset(x, dy, z);
                    if (level.getBlockState(q.below()).isFaceSturdy(level, q.below(), net.minecraft.core.Direction.UP)
                            && level.getBlockState(q).getCollisionShape(level, q).isEmpty()
                            && level.getBlockState(q.above()).getCollisionShape(level, q.above()).isEmpty()
                            && level.getFluidState(q).isEmpty() && level.canSeeSky(q.above())) {
                        out.add(q);
                        break;
                    }
                }
            }
        }
        out.sort(java.util.Comparator.comparingDouble(q -> q.distSqr(bell)));
        return out.size() > 40 ? new ArrayList<>(out.subList(0, 40)) : out;
    }

    private static final Random RNG = new Random();
    private static final Map<String, Show> SHOWS = new HashMap<>();
    private static final Map<String, Long> NEXT = new HashMap<>();
    private static final Map<UUID, Long> SPOKE = new HashMap<>();

    private Crowd() {
    }

    static void clear() {
        SHOWS.clear();
        NEXT.clear();
        SPOKE.clear();
    }

    private static String key(ServerLevel level, BlockPos bell) {
        return level.dimension().location() + "|" + bell.toShortString();
    }

    // ---------------------------------------------------------------- fireworks

    /** A rocket went up over the square (Calendar): keep the crowd out to watch for a while. */
    static void launched(ServerLevel level, BlockPos bell, Entity rocket) {
        if (!LifeSettings.get().crowd) {
            return;
        }
        Show s = SHOWS.computeIfAbsent(key(level, bell), k -> {
            Show n = new Show();
            n.level = level;
            n.bell = bell;
            return n;
        });
        s.until = level.getGameTime() + 300;
        s.rockets.add(rocket.getId());
    }

    private static boolean watching(ServerLevel level, BlockPos bell) {
        Show s = SHOWS.get(key(level, bell));
        return s != null && level.getGameTime() <= s.until;
    }

    /** Every tick while a show is on: hold the crowd in the square, eyes on the rockets; cheer the bursts. */
    static void showTick(MinecraftServer srv) {
        if (SHOWS.isEmpty()) {
            return;
        }
        var it = SHOWS.values().iterator();
        while (it.hasNext()) {
            Show s = it.next();
            ServerLevel level = s.level;
            long now = level.getGameTime();
            if (now > s.until) {
                it.remove();
                continue;
            }
            if (now % 20 == 0 || s.folk.isEmpty()) {
                s.folk = level.getEntitiesOfClass(Villager.class, new AABB(s.bell).inflate(48, 16, 48),
                        v -> v.isAlive() && !v.isSleeping() && !Orders.has(v.getUUID())).stream()
                        .map(Villager::getUUID).toList();
            }
            Entity rocket = null;
            int burst = 0;
            var rit = s.rockets.iterator();
            while (rit.hasNext()) {
                Entity r = level.getEntity(rit.next());
                if (r == null || !r.isAlive()) {
                    rit.remove();
                    burst++;
                } else if (rocket == null || r.getY() > rocket.getY()) {
                    rocket = r;
                }
            }
            BlockPos sky = s.bell.above(24);
            if (s.open == null) {
                s.open = openSky(level, s.bell);
            }
            List<Villager> near = new ArrayList<>();
            int idx = 0;
            for (UUID id : s.folk) {
                if (!(level.getEntity(id) instanceof Villager v) || !v.isAlive() || v.isSleeping()) {
                    continue;
                }
                var walk = v.getBrain().getMemory(MemoryModuleType.WALK_TARGET);
                boolean far = v.blockPosition().distSqr(s.bell) > 13 * 13;
                BlockPos mine = s.open.isEmpty() ? null : s.open.get(idx++ % s.open.size());
                if (walk.isPresent() ? walk.get().getTarget().currentBlockPosition().distSqr(s.bell) > 13 * 13 : far) {
                    v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(mine != null ? mine
                            : s.bell.offset(RNG.nextInt(9) - 4, 0, RNG.nextInt(9) - 4), 0.5f, mine != null ? 1 : 3));
                } else if (mine != null && !level.canSeeSky(v.blockPosition().above())
                        && (walk.isEmpty() || !walk.get().getTarget().currentBlockPosition().equals(mine))) {
                    // under the bell's roof: out to where the sky can be seen
                    v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(mine, 0.5f, 1));
                }
                if (!far) {
                    near.add(v);
                    if (rocket != null) {
                        v.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new EntityTracker(rocket, true));
                        v.getLookControl().setLookAt(rocket);
                    } else {
                        v.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new BlockPosTracker(sky));
                        v.getLookControl().setLookAt(sky.getX() + 0.5, sky.getY(), sky.getZ() + 0.5);
                    }
                }
            }
            if (burst > 0 && !near.isEmpty()) {
                ServerPlayer p = nearestPlayer(level, s.bell, 40);
                if (p != null) {
                    int say = 1 + (RNG.nextInt(3) == 0 ? 1 : 0);
                    java.util.Collections.shuffle(near, RNG);
                    for (Villager v : near) {
                        if (say <= 0) {
                            break;
                        }
                        if (ready(v, now, 120)) {
                            VillagesRebuiltApi.fire(v, p, "crowd", "fireworks|");
                            say--;
                        }
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- chatter

    private static ServerPlayer nearestPlayer(ServerLevel level, BlockPos bell, double r) {
        ServerPlayer best = null;
        for (ServerPlayer p : level.players()) {
            double d = p.distanceToSqr(bell.getCenter());
            if (d <= r * r && (best == null || d < best.distanceToSqr(bell.getCenter()))) {
                best = p;
            }
        }
        return best;
    }

    private static boolean ready(Villager v, long now, long gap) {
        Long last = SPOKE.get(v.getUUID());
        if (last != null && now - last < gap) {
            return false;
        }
        SPOKE.put(v.getUUID(), now);
        if (SPOKE.size() > 500) {
            SPOKE.clear();
        }
        return true;
    }

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 20 != 0 || !LifeSettings.get().crowd) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 40);
            if (bell == null || p.distanceToSqr(bell.getCenter()) > 32 * 32) {
                continue;
            }
            String k = key(level, bell);
            long now = level.getGameTime();
            if (!seen.add(k) || watching(level, bell) || now < NEXT.getOrDefault(k, 0L)) {
                continue;
            }
            String[] ev = Events.now(level, bell);
            List<Villager> crowd = level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(ev != null ? 12 : 9, 6,
                    ev != null ? 12 : 9), v -> v.isAlive() && !Social.busy(v) && (ev != null || !v.isBaby()));
            if (crowd.size() < (ev != null ? 2 : 3)) {
                NEXT.put(k, now + 100);
                continue;
            }
            String topic;
            if (ev != null) {
                String who = ev[1] == null ? "" : ev[1];
                if (ev[0].equals("funeral")) {
                    String[] names = who.split(", ");
                    who = names[RNG.nextInt(names.length)];
                }
                topic = ev[0] + "|" + who;
            } else {
                topic = smallTalk(level, bell);
            }
            int gap = LifeSettings.get().crowdSeconds * 20;
            NEXT.put(k, now + gap + RNG.nextInt(gap + 1));
            Villager v = crowd.get(RNG.nextInt(crowd.size()));
            if (ready(v, now, 200)) {
                VillagesRebuiltApi.fire(v, p, "crowd", topic);
            }
        }
        if (NEXT.size() > 200) {
            NEXT.clear();
        }
    }

    /** Something real to talk about, when there's anything; otherwise just passing the time. */
    private static String smallTalk(ServerLevel level, BlockPos bell) {
        List<String> about = new ArrayList<>();
        if (Builds.activeAt(level, bell) != null) {
            about.add("build|");
        }
        if (Repairs.pendingNear(level, bell) > 0) {
            about.add("repair|");
        }
        if (level.isRaining()) {
            about.add("rain|");
        }
        String lost = Calendar.recentLoss(level, bell, 3);
        if (lost != null) {
            about.add("loss|" + lost);
        }
        String today = Calendar.today(level);
        if (today != null) {
            about.add("day_" + today.toLowerCase(java.util.Locale.ROOT) + "|");
        }
        if (about.isEmpty() || RNG.nextBoolean()) {
            return "idle|";
        }
        return about.get(RNG.nextInt(about.size()));
    }
}
