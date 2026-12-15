package io.github.highverve.villagesrebuilt;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.BreakDoorGoal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;

/**
 * Horde nights. At night, every ten seconds, each village with a player nearby counts the monsters inside its walls
 * (or within the village, with no palisade). Past the threshold in the settings, the Marshal (or the Elder) sounds the
 * bell: everyone heads indoors and the villagers barricade their doors until dawn. Barricaded doors hold: zombies (and
 * any other door-breaker) can batter at them, and the cracks show, but they never give. Players can still open them,
 * and an open door lets anything in. On a calm night nothing changes: a lone zombie can still break in.
 */
final class Hordes {
    private Hordes() {
    }

    /** Villages in a horde night: village key → its main bell. Ends at dawn. */
    private static final Map<String, BlockPos> ACTIVE = new HashMap<>();
    /** Villages whose bell already rang tonight (so it rings at most once a night), by night number. */
    private static final Map<String, Long> RUNG = new HashMap<>();

    private static Field goalSelector, breakTime;
    private static Method doorBreakTime;
    private static boolean looked;

    static void clear() {
        ACTIVE.clear();
        RUNG.clear();
        RAIDING.clear();
        Tolls.clear();
        SHUTTING.clear();
        PEALS.clear();
    }

    /** Villages under a raid: village key → bell (their barricades stay up, day or night, till it's over). */
    private static final Map<String, BlockPos> RAIDING = new HashMap<>();

    /** A raid's first wave is coming: the bell, everyone indoors, the doors barricaded until it's over. */
    static void raid(ServerLevel level, BlockPos main) {
        if (!LifeSettings.get().hordeAlarm) {
            return;
        }
        String vk = Builds.vkey(level, main);
        RAIDING.put(vk, main);
        if (ACTIVE.containsKey(vk)) {
            return; // barricaded already
        }
        ACTIVE.put(vk, main);
        String who = Roles.holder(level, main, Roles.MARSHAL);
        String title = who != null ? "Marshal " : "Elder ";
        if (who == null) {
            who = Elder.elderName(level, main);
        }
        announce(level, main, (who != null ? title + Msg.g(who) + " sounds the bell" : "The bell sounds")
                + ": everyone indoors, and the doors barricaded until the raid is over.");
        int r = area(level, main);
        ring(level, main);
        PEALS.put(vk, 2);
        indoors(level, main, r);
        barricade(level, main, r);
    }

    /** The raid's over (won or lost): by day the barricades come down now; by night, at dawn as usual. */
    static void raidOver(ServerLevel level, BlockPos main, boolean won) {
        String vk = Builds.vkey(level, main);
        if (RAIDING.remove(vk) == null) {
            return;
        }
        if (!night(level.getServer())) {
            ACTIVE.remove(vk);
            announce(level, main, (won ? "The raiders are beaten. " : "The raid is over. ") + "The barricades come down in "
                    + Msg.g(Standing.placeName(level, main)) + ".");
        }
    }

    /** Bells still to strike at the start of a horde night: village key → strokes left. */
    private static final Map<String, Integer> PEALS = new HashMap<>();

    /** Villagers on their way to shut a door left open: villager → {door x, y, z, inside x, y, z, give-up tick}. */
    private static final Map<java.util.UUID, long[]> SHUTTING = new HashMap<>();

    /** Between dusk and dawn (overworld time). */
    private static boolean night(MinecraftServer srv) {
        long t = srv.overworld().getDayTime() % 24000L;
        return t >= 12500 && t < 23500;
    }

    /** Which night it is: the day it began on. */
    private static long nightOf(MinecraftServer srv) {
        return srv.overworld().getDayTime() / 24000L;
    }

    /** Did the horde bell ring here within the last few nights (since the server started)? */
    static boolean rungSince(ServerLevel level, BlockPos bell, int nights) {
        Long n = RUNG.get(Builds.vkey(level, Crimes.main(level, bell)));
        return n != null && level.getServer().overworld().getDayTime() / 24000L - n <= nights;
    }

    /** Is a horde night on in this village (its doors barricaded)? */
    static boolean active(ServerLevel level, BlockPos bell) {
        return ACTIVE.containsKey(Builds.vkey(level, Crimes.main(level, bell)));
    }

    /** How far the village's walls reach, or the village itself without a palisade. */
    private static int area(ServerLevel level, BlockPos main) {
        int reach = Palisades.reach(level, main);
        if (reach > 0) {
            return reach;
        }
        Settlements.Settlement s = Settlements.ofBell(level, main);
        return s != null ? s.radius : LifeSettings.get().villageRadius;
    }

    private static List<Mob> monsters(ServerLevel level, BlockPos main, int r) {
        double r2 = (double) r * r;
        return level.getEntitiesOfClass(Mob.class, new AABB(main).inflate(r, 32, r), m -> m.isAlive() && m instanceof Enemy
                && !GuardCompat.isGuard(m) && m.distanceToSqr(main.getX() + 0.5, m.getY(), main.getZ() + 0.5) <= r2);
    }

    static void tick(MinecraftServer srv) {
        LifeSettings s = LifeSettings.get();
        if (!s.hordeAlarm) {
            if (!ACTIVE.isEmpty()) {
                ACTIVE.clear();
            }
            return;
        }
        int t = srv.getTickCount();
        if (!night(srv)) {
            if (!ACTIVE.isEmpty()) {
                var it = ACTIVE.entrySet().iterator();
                while (it.hasNext()) {
                    var en = it.next();
                    if (RAIDING.containsKey(en.getKey())) {
                        continue; // a raid on: the barricades stay up till it's over
                    }
                    ServerLevel level = levelOf(srv, en.getKey());
                    if (level != null) {
                        announce(level, en.getValue(), "Dawn breaks over " + Msg.g(Standing.placeName(level, en.getValue()))
                                + ". The barricades come down.");
                    }
                    it.remove();
                }
            }
            if (ACTIVE.isEmpty()) {
                SHUTTING.clear();
                PEALS.clear();
                return;
            }
            // a raid by day: the doors held and shut, and villagers still outdoors sent in
            if (t % 10 == 0) {
                hold(srv);
            }
            if (t % 20 == 0) {
                shutDoors(srv, t);
            }
            if (t % 30 == 0 && !PEALS.isEmpty()) {
                peal(srv);
            }
            if (t % 200 == 0) {
                for (Map.Entry<String, BlockPos> en : ACTIVE.entrySet()) {
                    ServerLevel level = levelOf(srv, en.getKey());
                    if (level != null && level.hasChunkAt(en.getValue())) {
                        stragglers(level, en.getValue(), area(level, en.getValue()));
                    }
                }
            }
            return;
        }
        if (t % 10 == 0) {
            hold(srv);
        }
        if (t % 20 == 0) {
            shutDoors(srv, t);
        }
        if (t % 30 == 0 && !PEALS.isEmpty()) {
            peal(srv);
        }
        if (t % 200 != 0) {
            return;
        }
        long nightNo = nightOf(srv);
        Set<String> done = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            if (!(p.level() instanceof ServerLevel level)) {
                continue;
            }
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 96);
            if (bell == null) {
                continue;
            }
            BlockPos main = Crimes.main(level, bell);
            String vk = Builds.vkey(level, main);
            if (!done.add(vk)) {
                continue;
            }
            if (ACTIVE.containsKey(vk)) {
                stragglers(level, main, area(level, main)); // those still outdoors keep hearing it
                continue;
            }
            Long rung = RUNG.get(vk);
            if (rung != null && rung == nightNo) {
                continue;
            }
            int r = area(level, main);
            int n = monsters(level, main, r).size();
            if (n < Math.max(1, s.hordeSize)) {
                continue;
            }
            RUNG.put(vk, nightNo);
            ACTIVE.put(vk, main);
            Lights.horde(level, main, nightNo);
            sound(level, main, r, n);
        }
    }

    private static ServerLevel levelOf(MinecraftServer srv, String vk) {
        for (ServerLevel l : srv.getAllLevels()) {
            if (vk.startsWith(l.dimension().location() + "|")) {
                return l;
            }
        }
        return null;
    }

    /** The bell: the message, the ringing, everyone indoors, and the doors barricaded. */
    private static void sound(ServerLevel level, BlockPos main, int r, int n) {
        String who = Roles.holder(level, main, Roles.MARSHAL);
        String title = who != null ? "Marshal " : "Elder ";
        if (who == null) {
            who = Elder.elderName(level, main);
        }
        boolean walls = Palisades.reach(level, main) > 0;
        String sighted = "Monsters have been sighted " + (walls ? "within the walls" : "in the village") + " of "
                + Msg.g(Standing.placeName(level, main)) + ". ";
        String bell = who != null ? title + Msg.g(who) + " sounds the bell" : "The bell sounds";
        announce(level, main, sighted + bell + " to barricade all doors until dawn.");
        VillagesRebuilt.LOG.info("[villages_rebuilt] horde night at {}: {} monsters within {} blocks",
                Standing.placeName(level, main), n, r);
        ring(level, main);
        PEALS.put(Builds.vkey(level, main), 2);
        indoors(level, main, r);
        barricade(level, main, r);
    }

    /** Villagers awake and about head home, as when a bell rings. */
    private static void indoors(ServerLevel level, BlockPos main, int r) {
        long now = level.getGameTime();
        for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(main).inflate(r + 16, 32, r + 16),
                v -> v.isAlive() && !v.isSleeping())) {
            v.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            v.getBrain().setMemory(MemoryModuleType.HEARD_BELL_TIME, now);
        }
    }

    /**
     * Villagers still outdoors after the alarm are sent in again. Those already inside are left alone: hearing the bell
     * over and over sends a villager hiding in whichever house is nearest, so they would run from house to house.
     */
    private static void stragglers(ServerLevel level, BlockPos main, int r) {
        long now = level.getGameTime();
        for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(main).inflate(r + 16, 32, r + 16),
                v -> v.isAlive() && !v.isSleeping() && !Jails.prisoner(v))) {
            if (!level.canSeeSky(v.blockPosition().above()) || v.getBrain().hasMemoryValue(MemoryModuleType.HEARD_BELL_TIME)) {
                continue; // inside, or still hiding from the last call
            }
            v.getBrain().setMemory(MemoryModuleType.HEARD_BELL_TIME, now);
        }
    }

    /** Strikes the village bell (the main one, or the nearest real bell to it). */
    private static void ring(ServerLevel level, BlockPos main) {
        BlockPos at = main;
        if (!(level.getBlockState(at).getBlock() instanceof BellBlock)) {
            at = Crimes.bell(level, main, 24);
        }
        if (at == null || !level.hasChunkAt(at)) {
            return;
        }
        BlockState st = level.getBlockState(at);
        if (st.getBlock() instanceof BellBlock b) {
            b.attemptToRing(level, at, st.getValue(BellBlock.FACING));
        }
    }

    /** The rest of the alarm peal: a stroke every second and a half. */
    private static void peal(MinecraftServer srv) {
        java.util.Iterator<Map.Entry<String, Integer>> it = PEALS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Integer> en = it.next();
            ServerLevel level = levelOf(srv, en.getKey());
            BlockPos main = ACTIVE.get(en.getKey());
            if (level != null && main != null) {
                ring(level, main);
            }
            if (en.getValue() <= 1 || main == null) {
                it.remove();
            } else {
                en.setValue(en.getValue() - 1);
            }
        }
    }

    /**
     * The wooden doors of the villagers' houses (within 12 blocks of a bed, 4 up or down) shut and barricaded, with a
     * thud and splinters. Each bed's surroundings are searched once, even if many share a house.
     */
    private static void barricade(ServerLevel level, BlockPos main, int r) {
        Set<BlockPos> doors = new HashSet<>(), beds = new HashSet<>();
        for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(main).inflate(r + 16, 32, r + 16), Villager::isAlive)) {
            GlobalPos home = v.getBrain().getMemory(MemoryModuleType.HOME).orElse(null);
            if (home == null || !home.dimension().equals(level.dimension())) {
                continue;
            }
            BlockPos bed = home.pos();
            if (!beds.add(bed) || beds.stream().anyMatch(o -> o != bed && o.distManhattan(bed) <= 3)) {
                continue; // that house was searched already
            }
            for (BlockPos q : BlockPos.betweenClosed(bed.offset(-12, -4, -12), bed.offset(12, 4, 12))) {
                BlockState s = level.getBlockState(q);
                if (s.getBlock() instanceof DoorBlock d && d.type().canOpenByHand()
                        && s.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER) {
                    doors.add(q.immutable());
                }
            }
        }
        BlockParticleOption planks = new BlockParticleOption(ParticleTypes.BLOCK, Blocks.OAK_PLANKS.defaultBlockState());
        for (BlockPos q : doors) {
            BlockState s = level.getBlockState(q);
            if (s.getBlock() instanceof DoorBlock d && s.getValue(DoorBlock.OPEN)) {
                d.setOpen(null, level, s, q, false);
            }
            level.playSound(null, q, SoundEvents.WOOD_PLACE, SoundSource.BLOCKS, 1f, 0.6f);
            level.sendParticles(planks, q.getX() + 0.5, q.getY() + 1.0, q.getZ() + 0.5, 10, 0.3, 0.5, 0.3, 0.05);
        }
    }

    /**
     * Doors left open on a horde night (a guard or a player walked through): a villager at home checks every 10-15
     * seconds, and if a door of the house stands open, walks over and shuts it, staying inside.
     */
    private static void shutDoors(MinecraftServer srv, int t) {
        if (ACTIVE.isEmpty()) {
            SHUTTING.clear();
            return;
        }
        for (Map.Entry<String, BlockPos> en : ACTIVE.entrySet()) {
            ServerLevel level = levelOf(srv, en.getKey());
            if (level == null || !level.hasChunkAt(en.getValue())) {
                continue;
            }
            int r = area(level, en.getValue());
            for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(en.getValue()).inflate(r + 16, 32, r + 16),
                    v -> v.isAlive() && !v.isBaby() && !Jails.prisoner(v))) {
                long[] go = SHUTTING.get(v.getUUID());
                if (go != null) {
                    BlockPos door = new BlockPos((int) go[0], (int) go[1], (int) go[2]);
                    BlockPos in = new BlockPos((int) go[3], (int) go[4], (int) go[5]);
                    BlockState s = level.getBlockState(door);
                    if (!(s.getBlock() instanceof DoorBlock d) || !s.getValue(DoorBlock.OPEN) || t > go[6]) {
                        SHUTTING.remove(v.getUUID()); // shut already, gone, or out of reach
                    } else if (v.position().distanceToSqr(in.getX() + 0.5, in.getY(), in.getZ() + 0.5) <= 2.6) {
                        d.setOpen(null, level, s, door, false);
                        v.getLookControl().setLookAt(door.getX() + 0.5, door.getY() + 1, door.getZ() + 0.5);
                        SHUTTING.remove(v.getUUID()); // and back to bed, as its schedule says
                    } else {
                        v.getBrain().setMemory(MemoryModuleType.WALK_TARGET,
                                new net.minecraft.world.entity.ai.memory.WalkTarget(in, 0.6f, 0));
                    }
                    continue;
                }
                // each villager looks every 12 seconds or so, at its own moment (10-15s apart, as their ids fall)
                int every = 200 + Math.floorMod(v.getUUID().hashCode(), 5) * 20;
                if (Math.floorMod(t + v.getId() * 20, every) >= 20) {
                    continue;
                }
                BlockPos at = v.blockPosition();
                if (level.canSeeSky(at.above())) {
                    continue; // outdoors: not at home
                }
                GlobalPos home = v.getBrain().getMemory(MemoryModuleType.HOME).orElse(null);
                if (home == null || !home.dimension().equals(level.dimension()) || home.pos().distManhattan(at) > 12) {
                    continue;
                }
                BlockPos bed = home.pos();
                BlockPos best = null, bestIn = null;
                for (BlockPos q : BlockPos.betweenClosed(bed.offset(-7, -3, -7), bed.offset(7, 3, 7))) {
                    BlockState s = level.getBlockState(q);
                    if (!(s.getBlock() instanceof DoorBlock d) || !d.type().canOpenByHand() || !s.getValue(DoorBlock.OPEN)
                            || s.getValue(DoorBlock.HALF) != DoubleBlockHalf.LOWER) {
                        continue;
                    }
                    BlockPos in = inside(level, q, s);
                    if (in != null && (best == null || q.distSqr(bed) < best.distSqr(bed))) { // the door nearest its own bed
                        best = q.immutable();
                        bestIn = in;
                    }
                }
                if (best != null) {
                    if (v.isSleeping()) {
                        v.stopSleeping(); // woken by the draught: up to shut it
                    }
                    SHUTTING.put(v.getUUID(), new long[] {best.getX(), best.getY(), best.getZ(), bestIn.getX(), bestIn.getY(),
                            bestIn.getZ(), t + 200});
                    v.getBrain().setMemory(MemoryModuleType.WALK_TARGET,
                            new net.minecraft.world.entity.ai.memory.WalkTarget(bestIn, 0.6f, 0));
                }
            }
        }
    }

    /** The spot just inside a door (the side under a roof, the other open to the sky); null if neither or both are. */
    private static BlockPos inside(ServerLevel level, BlockPos door, BlockState s) {
        net.minecraft.core.Direction f = s.getValue(DoorBlock.FACING);
        BlockPos a = door.relative(f), b = door.relative(f.getOpposite());
        boolean aIn = !level.canSeeSky(a.above()), bIn = !level.canSeeSky(b.above());
        return aIn == bIn ? null : aIn ? a : b;
    }

    /** Door-breakers near a barricaded village: they batter and the cracks show, but the door never gives. */
    private static void hold(MinecraftServer srv) {
        if (ACTIVE.isEmpty() || !reflect()) {
            return;
        }
        for (Map.Entry<String, BlockPos> en : ACTIVE.entrySet()) {
            ServerLevel level = levelOf(srv, en.getKey());
            if (level == null) {
                continue;
            }
            BlockPos main = en.getValue();
            int r = area(level, main) + 8;
            for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(main).inflate(r, 32, r), Mob::isAlive)) {
                try {
                    GoalSelector gs = (GoalSelector) goalSelector.get(m);
                    for (WrappedGoal w : gs.getAvailableGoals()) {
                        if (w.isRunning() && w.getGoal() instanceof BreakDoorGoal g) {
                            int max = (int) doorBreakTime.invoke(g);
                            if (breakTime.getInt(g) > max * 7 / 10) {
                                breakTime.setInt(g, max / 2);
                            }
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    // not a goal-driven mob we can read
                }
            }
        }
    }

    private static boolean reflect() {
        if (!looked) {
            looked = true;
            try {
                goalSelector = Mob.class.getDeclaredField("goalSelector");
                goalSelector.setAccessible(true);
                breakTime = BreakDoorGoal.class.getDeclaredField("breakTime");
                breakTime.setAccessible(true);
                doorBreakTime = BreakDoorGoal.class.getDeclaredMethod("getDoorBreakTime");
                doorBreakTime.setAccessible(true);
            } catch (ReflectiveOperationException | RuntimeException e) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] can't hold barricaded doors: {}", e.toString());
                goalSelector = null;
            }
        }
        return goalSelector != null;
    }

    private static void announce(ServerLevel level, BlockPos bell, String msg) {
        VillagesRebuilt.LOG.info("[villages_rebuilt] {}", Msg.plain(msg));
        for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(160, 96, 160))) {
            pl.sendSystemMessage(Msg.of(msg));
        }
    }
}
