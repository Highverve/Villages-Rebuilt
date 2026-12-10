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
    }

    /** Between dusk and dawn (overworld time). */
    private static boolean night(MinecraftServer srv) {
        long t = srv.overworld().getDayTime() % 24000L;
        return t >= 12500 && t < 23500;
    }

    /** Which night it is: the day it began on. */
    private static long nightOf(MinecraftServer srv) {
        return srv.overworld().getDayTime() / 24000L;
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
                for (Map.Entry<String, BlockPos> en : ACTIVE.entrySet()) {
                    ServerLevel level = levelOf(srv, en.getKey());
                    if (level != null) {
                        announce(level, en.getValue(), "Dawn breaks over " + Msg.g(Standing.placeName(level, en.getValue()))
                                + ". The barricades come down.");
                    }
                }
                ACTIVE.clear();
            }
            return;
        }
        if (t % 10 == 0) {
            hold(srv);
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
                indoors(level, main, area(level, main)); // stragglers keep hearing it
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
        BlockState st = level.getBlockState(main);
        if (st.getBlock() instanceof BellBlock b) {
            b.attemptToRing(level, main, st.getValue(BellBlock.FACING));
        }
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
