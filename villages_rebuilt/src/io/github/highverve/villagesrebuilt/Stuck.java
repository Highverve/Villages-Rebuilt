package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Villagers and guards fallen into a pit in the ground (a hole two deep they can't jump out of) dig themselves a step
 * out of it, through plain ground only, never into anything built. If there's no way to dig out, after 30 seconds
 * they're found back at the bell. Either way the hole is noted, and once it's empty the village's repair crew fills it
 * in with the ground around it (and puts back the step).
 *
 * Only a pit in natural ground counts: a villager in a cell someone built (a trading hall, a jail) is left where they are.
 *
 * Villagers carried off by a river's current swim for the bank, walk back, or at worst are found back at the bell too.
 */
final class Stuck {
    private Stuck() {
    }

    /** When each villager was first seen stuck (game time), and whether they've tried digging. */
    private static final Map<UUID, long[]> SINCE = new HashMap<>();
    /** Holes waiting for their villager to be gone before they're noted for the repair crew. */
    private static final List<Hole> HOLES = new ArrayList<>();
    /** How long stuck before digging, and before being found back at the bell (ticks). */
    private static final int DIG_AFTER = 100, HOME_AFTER = 600;
    /** Villagers perched on a block that won't step down: {first seen there (game time), where (packed)}. */
    private static final Map<UUID, long[]> PERCHED = new HashMap<>();
    /** How long a villager who wants to be somewhere stands still on a perch before being helped down (ticks). */
    private static final int PERCH_AFTER = 200;
    /** Villagers helped off a perch: the spot, how often in a row, and when last (to catch one who keeps climbing back). */
    private static final Map<UUID, long[]> HELPED = new HashMap<>();
    /** Perches someone was helped off lately, and when: a spot villagers keep climbing onto. */
    private static final Map<Long, Long> SPOTS = new HashMap<>();

    /** Was this villager helped down from a perch in the last five minutes (so shouldn't be sent the same way again)? */
    static boolean helpedLately(ServerLevel level, UUID id) {
        long[] h = HELPED.get(id);
        return h != null && level.getGameTime() - h[2] < 6000;
    }
    /**
     * Villagers and guards caught in a current: {in the water since, bell (packed), where they went in (packed),
     * out of the water since (0 while in it), the bank they're making for (packed, 0 for none yet)}.
     */
    private static final Map<UUID, long[]> SWEPT = new HashMap<>();
    /** Standing in the shallows without getting anywhere: {since (game time), where (packed)}. */
    private static final Map<UUID, long[]> WADING = new HashMap<>();
    /** In the water this long, they make for the bank; this long, they're found back at the bell (ticks). */
    private static final int SWIM_AFTER = 200, RESCUE_AFTER = 600;
    /** Out of the water this far from where they went in, they were carried off: this long to walk back (ticks). */
    private static final int DRIFT = 24, WALK_BACK = 1200;

    private record Hole(String dim, BlockPos feet, BlockState fill, Map<BlockPos, BlockState> dug, long at) {
    }

    private static final Direction[] SIDES = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 20 != 7) {
            return;
        }
        java.util.Set<Mob> seen = new java.util.HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(64, 32, 64),
                    m -> m.isAlive() && (m instanceof AbstractVillager || GuardCompat.isGuard(m)
                            || m instanceof net.minecraft.world.entity.animal.IronGolem || Recruits.guardian(m)))) {
                if (seen.add(m)) {
                    look(level, m);
                }
            }
        }
        SINCE.keySet().removeIf(id -> seen.stream().noneMatch(m -> m.getUUID().equals(id)));
        PERCHED.keySet().removeIf(id -> seen.stream().noneMatch(m -> m.getUUID().equals(id)));
        HELPED.keySet().removeIf(id -> seen.stream().noneMatch(m -> m.getUUID().equals(id)));
        SWEPT.keySet().removeIf(id -> seen.stream().noneMatch(m -> m.getUUID().equals(id)));
        WADING.keySet().removeIf(id -> seen.stream().noneMatch(m -> m.getUUID().equals(id)));
        STILL.keySet().removeIf(id -> seen.stream().noneMatch(m -> m.getUUID().equals(id)));
        fillHoles(srv);
    }

    private static void look(ServerLevel level, Mob m) {
        if (m instanceof Villager v) {
            perch(level, v);
        } else {
            pinned(level, m);
        }
        if (!(m instanceof AbstractVillager) && !GuardCompat.isGuard(m)) {
            return; // golems: only the boxed-in help (they wade rivers and stand where they like)
        }
        if (m instanceof Villager || !(m instanceof AbstractVillager)) {
            swept(level, m); // not wandering traders: they roam far on purpose
        }
        if (!m.onGround() || m.isPassenger() || m.isLeashed() || m.isSleeping() || !trapped(level, m.blockPosition())) {
            SINCE.remove(m.getUUID());
            return;
        }
        long now = level.getGameTime();
        long[] s = SINCE.computeIfAbsent(m.getUUID(), k -> new long[] {now, 0});
        long stuck = now - s[0];
        if (stuck >= DIG_AFTER && s[1] == 0) {
            s[1] = 1;
            digOut(level, m);
        } else if (stuck >= HOME_AFTER) {
            SINCE.remove(m.getUUID());
            home(level, m);
        }
    }

    /** A guard or golem standing still: {since (game time), where (packed)}. */
    private static final Map<UUID, long[]> STILL = new HashMap<>();
    /** Still this long, a guard or golem is checked for being boxed in (ticks); this much room to move and it isn't. */
    private static final int PINNED_AFTER = 600, ROOM = 20;

    /**
     * A guard or golem boxed in (a guard in the leaves of a tree, a golem wedged between a palisade and a wall): thirty
     * seconds without getting two blocks anywhere, with almost nowhere it could walk, it's lifted to open ground close
     * by, or with none found back at the bell. Guards following a player, standing where one put them or keeping a
     * watch post are left be.
     */
    private static void pinned(ServerLevel level, Mob m) {
        UUID id = m.getUUID();
        boolean guard = GuardCompat.isGuard(m);
        if (!m.onGround() || m.isPassenger() || m.isLeashed() || Orders.has(id) || Escort.active(id) || Jails.prisoner(m)
                || guard && (GuardCompat.following(m) || m.getPersistentData().contains(Watch.POSTED))) {
            STILL.remove(id);
            return;
        }
        long now = level.getGameTime();
        BlockPos f = m.blockPosition();
        long[] s = STILL.get(id);
        if (s == null || BlockPos.of(s[1]).distSqr(f) > 4) {
            STILL.put(id, new long[] {now, f.asLong()});
            return;
        }
        if (now - s[0] < PINNED_AFTER) {
            return;
        }
        s[0] = now; // looked at: again in another thirty seconds if still here
        BlockPos bell = Crimes.bell(level, f, 96);
        if (bell == null) {
            return;
        }
        if (guard && GuardCompat.patrolling(m)) {
            BlockPos at = GuardCompat.patrolPos(m);
            if (at != null && Math.abs(at.getX() - bell.getX()) + Math.abs(at.getZ() - bell.getZ()) > 4) {
                return; // told to stand there by a player
            }
        }
        boolean big = m.getBbWidth() > 1.0f;
        int h = Math.max(2, (int) Math.ceil(m.getBbHeight()));
        if (room(level, f, big, h) >= ROOM) {
            return;
        }
        List<BlockPos> spots = new ArrayList<>();
        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 5; z++) {
                for (int y = -3; y <= 3; y++) {
                    BlockPos q = f.offset(x, y, z);
                    if (q.distSqr(f) > 2 && fits(level, q, big, h)) {
                        spots.add(q);
                    }
                }
            }
        }
        // nearest first, but out on the level before up or down (not up onto a roof over them)
        spots.sort(java.util.Comparator.comparingDouble(q -> q.distSqr(f) + 6.0 * Math.abs(q.getY() - f.getY())));
        BlockPos out = null;
        for (int i = 0; i < Math.min(6, spots.size()) && out == null; i++) {
            if (room(level, spots.get(i), big, h) >= ROOM) {
                out = spots.get(i);
            }
        }
        STILL.remove(id);
        if (out != null) {
            m.getNavigation().stop();
            m.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            m.teleportTo(out.getX() + 0.5, out.getY(), out.getZ() + 0.5);
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} was boxed in at {}; helped out", m.getName().getString(), f.toShortString());
        } else if (bringHome(level, m, bell)) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} was boxed in at {}; found back at the bell", m.getName().getString(),
                    f.toShortString());
        }
    }

    /**
     * Could a mob of this size stand here: firm ground below, clear and dry for its height (a big one, a golem, needs a
     * two-by-two space).
     */
    private static boolean fits(ServerLevel level, BlockPos q, boolean big, int h) {
        BlockPos under = q.below();
        if (!level.getBlockState(under).isFaceSturdy(level, under, Direction.UP)) {
            return false;
        }
        if (!big) {
            return clear(level, q, h);
        }
        for (int ox = -1; ox <= 0; ox++) {
            for (int oz = -1; oz <= 0; oz++) {
                if (clear(level, q.offset(ox, 0, oz), h) && clear(level, q.offset(ox + 1, 0, oz), h)
                        && clear(level, q.offset(ox, 0, oz + 1), h) && clear(level, q.offset(ox + 1, 0, oz + 1), h)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean clear(ServerLevel level, BlockPos q, int h) {
        for (int y = 0; y < h; y++) {
            BlockPos p = q.above(y);
            if (solid(level, p) || !level.getFluidState(p).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /** How many places a mob could walk to from here (up a block, or down two), counted up to ROOM, within 8 blocks. */
    private static int room(ServerLevel level, BlockPos start, boolean big, int h) {
        java.util.ArrayDeque<BlockPos> todo = new java.util.ArrayDeque<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        todo.add(start);
        seen.add(start.asLong());
        int n = 0;
        while (!todo.isEmpty() && n < ROOM) {
            BlockPos c = todo.poll();
            n++;
            for (Direction d : SIDES) {
                for (int dy : new int[] {0, 1, -1, -2}) {
                    BlockPos nb = c.relative(d).above(dy);
                    if (Math.abs(nb.getX() - start.getX()) > 8 || Math.abs(nb.getZ() - start.getZ()) > 8
                            || dy == 1 && solid(level, c.above(h))) {
                        continue;
                    }
                    if (fits(level, nb, big, h)) {
                        if (seen.add(nb.asLong())) {
                            todo.add(nb);
                        }
                        break;
                    }
                }
            }
        }
        return n;
    }

    /** Standing in a pit of plain ground, open above, with no side they can walk or jump out of. */
    static boolean trapped(ServerLevel level, BlockPos f) {
        if (solid(level, f) || solid(level, f.above()) || solid(level, f.above(2)) || !solid(level, f.below())) {
            return false;
        }
        for (Direction d : SIDES) {
            BlockPos n = f.relative(d);
            boolean low = solid(level, n), high = solid(level, n.above());
            if (!high && (!low || !solid(level, n.above(2)))) {
                return false; // walk out, or jump up a block
            }
            if (low && !ground(level, n) || high && !ground(level, n.above())) {
                return false; // walled in by something built: someone's cell, not a pit
            }
        }
        return true;
    }

    /**
     * A villager standing on a block (a raised block indoors, say) who wants to go somewhere but hasn't moved in 10
     * seconds, with no way out on the level and a one-block step down beside them: their pathfinding sometimes won't
     * take that step, so they're helped down it (toward where they're going), and walk on from there.
     */
    private static void perch(ServerLevel level, Villager v) {
        BlockPos f = v.blockPosition();
        var brain = v.getBrain();
        var walk = brain.getMemory(MemoryModuleType.WALK_TARGET);
        BlockPos to = walk.isPresent() ? walk.get().getTarget().currentBlockPosition() : null;
        String dim = level.dimension().location().toString();
        if (v.onGround() && !v.isSleeping() && !v.isPassenger() && !v.isLeashed() && LifeState.data.traps.contains(dim + "|" + f.asLong())) {
            BlockPos off = stepDown(level, f, to);
            if (off != null) {
                // a known trap: off it at once, and wherever they were headed is somewhere else now
                v.getNavigation().stop();
                v.teleportTo(off.getX() + 0.5, off.getY(), off.getZ() + 0.5);
                brain.eraseMemory(MemoryModuleType.WALK_TARGET);
                brain.eraseMemory(MemoryModuleType.PATH);
                PERCHED.remove(v.getUUID());
                return;
            }
            LifeState.data.traps.remove(dim + "|" + f.asLong()); // not a perch any more (rebuilt): forgotten
            LifeState.save();
        }
        avoidTraps(level, v, dim);
        boolean wants = to != null && to.distSqr(f) > 3 * 3 || brain.hasMemoryValue(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
        BlockPos down = wants && v.onGround() && !v.isSleeping() && !v.isPassenger() && !v.isLeashed() && !v.isTrading()
                ? stepDown(level, f, to) : null;
        if (down == null) {
            PERCHED.remove(v.getUUID());
            return;
        }
        long now = level.getGameTime();
        long[] s = PERCHED.get(v.getUUID());
        if (s == null || s[1] != f.asLong()) {
            PERCHED.put(v.getUUID(), new long[] {now, f.asLong()});
            return;
        }
        if (now - s[0] < PERCH_AFTER) {
            return;
        }
        PERCHED.remove(v.getUUID());
        long[] h = HELPED.get(v.getUUID());
        Long last = SPOTS.put(f.asLong(), now);
        SPOTS.values().removeIf(t -> now - t > 6000);
        boolean again = h != null && h[0] == f.asLong() && now - h[2] < 6000 || last != null && now - last < 6000;
        h = new long[] {f.asLong(), again && h != null && h[0] == f.asLong() ? h[1] + 1 : 1, now};
        HELPED.put(v.getUUID(), h);
        v.getNavigation().stop();
        v.teleportTo(down.getX() + 0.5, down.getY(), down.getZ() + 0.5);
        if (again && !LifeState.data.traps.contains(level.dimension().location() + "|" + f.asLong())) {
            // caught someone twice in five minutes: remembered as a trap, steered round from now on
            LifeState.data.traps.add(level.dimension().location() + "|" + f.asLong());
            while (LifeState.data.traps.size() > 200) {
                LifeState.data.traps.remove(0);
            }
            LifeState.save();
            VillagesRebuilt.LOG.info("[villages_rebuilt] The perch at {} keeps catching villagers: remembered as a trap", f.toShortString());
        }
        if (again) {
            // back up the same block within five minutes: wherever they were headed (a bed or workstation up a stair that
            // goes nowhere, say) can't really be reached from here. Mark it so, long enough ago that the villager's own
            // brain gives that place up now and looks for another, instead of climbing straight back.
            brain.setMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE, now - 2400);
            brain.eraseMemory(MemoryModuleType.WALK_TARGET);
            brain.eraseMemory(MemoryModuleType.PATH);
            brain.eraseMemory(MemoryModuleType.LOOK_TARGET);
        } else {
            brain.eraseMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
        }
        if (h[1] <= 2) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} was stuck up on a block at {}; helped down{}", v.getName().getString(),
                    f.toShortString(), again ? " again (sent somewhere else)" : "");
        }
    }

    /** A villager whose path runs over a known trap stops and picks somewhere else to go (vanilla wanders on). */
    private static void avoidTraps(ServerLevel level, Villager v, String dim) {
        if (LifeState.data.traps.isEmpty()) {
            return;
        }
        var path = v.getNavigation().getPath();
        if (path == null || path.isDone()) {
            return;
        }
        for (int i = path.getNextNodeIndex(); i < path.getNodeCount(); i++) {
            BlockPos n = path.getNodePos(i);
            if (LifeState.data.traps.contains(dim + "|" + n.asLong()) && stepDown(level, n, null) != null) {
                v.getNavigation().stop();
                v.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                v.getBrain().eraseMemory(MemoryModuleType.PATH);
                return;
            }
        }
    }

    /**
     * Where a villager on a perch can step down (feet and head clear, the ground a block lower), nearest the way
     * they're going; null if there's a way out on the level (then it's not a perch) or no step down.
     */
    private static BlockPos stepDown(ServerLevel level, BlockPos f, BlockPos to) {
        if (!solid(level, f.below()) || solid(level, f) || solid(level, f.above())) {
            return null;
        }
        BlockPos best = null;
        for (Direction d : SIDES) {
            BlockPos n = f.relative(d);
            if (solid(level, n) || solid(level, n.above())) {
                continue;
            }
            if (solid(level, n.below())) {
                return null; // they can walk off on the level
            }
            BlockPos landing = n.below();
            if (!solid(level, landing) && solid(level, landing.below()) && level.getFluidState(landing).isEmpty()
                    && level.getFluidState(landing.below()).isEmpty()
                    && (best == null || to != null && landing.distSqr(to) < best.distSqr(to))) {
                best = landing;
            }
        }
        return best;
    }

    /** Digs a step out (toward the bell first) and walks them up it. */
    private static void digOut(ServerLevel level, Mob m) {
        BlockPos f = m.blockPosition();
        BlockPos bell = Crimes.bell(level, f, 96);
        List<Direction> order = new ArrayList<>(List.of(SIDES));
        if (bell != null) {
            order.sort(java.util.Comparator.comparingDouble(d -> f.relative(d, 3).distSqr(bell)));
        }
        for (Direction d : order) {
            BlockPos n = f.relative(d), e = n.relative(d);
            // the step: n stays as the tread (feet one up), the two above it and the headroom come out
            List<BlockPos> dig = new ArrayList<>();
            for (int k = 1; k <= 3; k++) {
                if (solid(level, n.above(k))) {
                    dig.add(n.above(k));
                }
            }
            boolean stepUp = solid(level, e.above()) && !solid(level, e.above(2)) && !solid(level, e.above(3));
            boolean walk = !solid(level, e.above()) && !solid(level, e.above(2));
            if (!solid(level, n) || !(stepUp || walk) || dig.isEmpty()) {
                continue;
            }
            boolean ok = true;
            for (BlockPos q : dig) {
                ok &= diggable(level, q);
            }
            if (!ok) {
                continue;
            }
            Map<BlockPos, BlockState> dug = new HashMap<>();
            for (BlockPos q : dig) {
                dug.put(q.immutable(), level.getBlockState(q));
                level.destroyBlock(q, false, m);
            }
            m.swing(InteractionHand.MAIN_HAND);
            m.getNavigation().moveTo(e.getX() + 0.5, e.getY() + (stepUp ? 2 : 1), e.getZ() + 0.5, 0.6);
            HOLES.add(new Hole(level.dimension().location().toString(), f.immutable(), common(level, f), dug,
                    level.getGameTime()));
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} dug out of a hole at {}", m.getName().getString(), f.toShortString());
            return;
        }
    }

    /**
     * A villager (or guard) carried off by moving water, a river with a current (Streams Reflowing's, say): after 10
     * seconds afloat they make for the nearest bank, on the bell's side if they can; still in the water after 30
     * seconds, they're found back at the bell. If they got out well downstream of where they went in, they walk back;
     * still not back after a minute, they're found back at the bell too. Wading in the shallows doesn't count, and
     * nobody under a player's orders, on a lead, in a boat or on an escort is moved.
     */
    private static void swept(ServerLevel level, Mob m) {
        UUID id = m.getUUID();
        if (m.isPassenger() || m.isLeashed() || m.isSleeping() || Orders.has(id) || Escort.active(id)) {
            SWEPT.remove(id);
            return;
        }
        long now = level.getGameTime();
        BlockPos f = m.blockPosition();
        // afloat, or bobbing in water too deep to wade (touching the bottom now and then still counts); the shallows don't
        boolean afloat = m.isInFluidType() && !m.isInLava()
                && (!m.onGround() || !level.getFluidState(f.above()).isEmpty());
        wading(level, m, f, now, m.isInFluidType() && !m.isInLava() && !afloat);
        long[] s = SWEPT.get(id);
        if (afloat) {
            if (s == null) {
                BlockPos bell = Crimes.bell(level, f, 128);
                if (bell != null) {
                    SWEPT.put(id, new long[] {now, bell.asLong(), f.asLong(), 0, 0});
                }
                return;
            }
            s[3] = 0;
            BlockPos bell = BlockPos.of(s[1]);
            if (now - s[0] >= RESCUE_AFTER) {
                SWEPT.remove(id);
                if (bringHome(level, m, bell)) {
                    VillagesRebuilt.LOG.info("[villages_rebuilt] {} was carried off by the water at {}; found back at the bell",
                            m.getName().getString(), f.toShortString());
                }
            } else if (now - s[0] >= SWIM_AFTER) {
                BlockPos bank = s[4] == 0 ? null : BlockPos.of(s[4]);
                if (bank == null || bank.distSqr(f) > 20 * 20) {
                    bank = bank(level, f, bell);
                    s[4] = bank == null ? 0 : bank.asLong();
                }
                if (bank != null) {
                    walk(m, bank, 0.7f);
                }
            }
            return;
        }
        if (s == null) {
            return;
        }
        if (s[3] == 0) {
            s[3] = now;
        }
        BlockPos in = BlockPos.of(s[2]);
        BlockPos bell = BlockPos.of(s[1]);
        double drift = Math.hypot(f.getX() - in.getX(), f.getZ() - in.getZ());
        if (drift <= DRIFT || f.distSqr(bell) < 24 * 24) {
            SWEPT.remove(id); // a crossing, not a drift, or they're home anyway
        } else if (now - s[3] >= WALK_BACK) {
            SWEPT.remove(id);
            if (bringHome(level, m, bell)) {
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} washed up at {} and couldn't get home; found back at the bell",
                        m.getName().getString(), f.toShortString());
            }
        } else if (m.onGround()) {
            walk(m, in, 0.6f); // back upstream to where they went in
        }
    }

    /**
     * Stuck in the shallows: bobbing at the foot of a bank a block too high to climb out of the water. Ten seconds in
     * the water without getting two blocks anywhere, they're helped up onto the nearest dry bank close by.
     */
    private static void wading(ServerLevel level, Mob m, BlockPos f, long now, boolean wet) {
        UUID id = m.getUUID();
        if (!wet) {
            WADING.remove(id);
            return;
        }
        long[] w = WADING.get(id);
        if (w == null || BlockPos.of(w[1]).distSqr(f) > 4) {
            WADING.put(id, new long[] {now, f.asLong()});
            return;
        }
        if (now - w[0] < 200) {
            return;
        }
        WADING.remove(id);
        BlockPos bell = Crimes.bell(level, f, 128);
        BlockPos bank = bank(level, f, bell == null ? f : bell);
        if (bank == null || bank.distSqr(f) > 4 * 4) {
            return;
        }
        m.getNavigation().stop();
        m.teleportTo(bank.getX() + 0.5, bank.getY(), bank.getZ() + 0.5);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} was stuck in the shallows at {}; helped out", m.getName().getString(),
                f.toShortString());
    }

    /** Walks a villager (by their brain) or a guard (by their navigation) somewhere. */
    private static void walk(Mob m, BlockPos to, float speed) {
        if (m instanceof Villager v) {
            v.getBrain().setMemory(MemoryModuleType.WALK_TARGET,
                    new net.minecraft.world.entity.ai.memory.WalkTarget(to, speed, 1));
        } else {
            m.getNavigation().moveTo(to.getX() + 0.5, to.getY(), to.getZ() + 0.5, 1.0);
        }
    }

    /** The nearest dry bank within 12 blocks to stand on (feet), leaning toward the bell's side; null if none. */
    private static BlockPos bank(ServerLevel level, BlockPos f, BlockPos bell) {
        BlockPos best = null;
        double score = 0;
        for (int x = -12; x <= 12; x++) {
            for (int z = -12; z <= 12; z++) {
                BlockPos g = Builds.groundAtPublic(level, f.getX() + x, f.getZ() + z);
                if (Math.abs(g.getY() - f.getY()) > 4 || !level.getFluidState(g).isEmpty()
                        || !level.getBlockState(g).isFaceSturdy(level, g, Direction.UP)
                        || solid(level, g.above()) || solid(level, g.above(2))
                        || !level.getFluidState(g.above()).isEmpty()) {
                    continue;
                }
                double sc = Math.sqrt(x * x + z * z) + 0.5 * Math.sqrt(g.distSqr(bell));
                if (best == null || sc < score) {
                    best = g.above();
                    score = sc;
                }
            }
        }
        return best;
    }

    /** No way to dig out: found back by the bell. */
    private static void home(ServerLevel level, Mob m) {
        BlockPos f = m.blockPosition();
        BlockPos bell = Crimes.bell(level, f, 128);
        if (bell == null || !bringHome(level, m, bell)) {
            return;
        }
        HOLES.add(new Hole(level.dimension().location().toString(), f.immutable(), common(level, f), Map.of(),
                level.getGameTime()));
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} couldn't get out of a hole at {}; found back at the bell",
                m.getName().getString(), f.toShortString());
    }

    /** Puts them on clear, dry ground a few steps from the bell; false if there's nowhere to stand. */
    private static boolean bringHome(ServerLevel level, Mob m, BlockPos bell) {
        BlockPos spot = null;
        for (int r = 1; r <= 5 && spot == null; r++) {
            for (int x = -r; x <= r && spot == null; x++) {
                for (int z = -r; z <= r && spot == null; z++) {
                    if (Math.max(Math.abs(x), Math.abs(z)) != r) {
                        continue;
                    }
                    // the ground at the bell's own level (not the top of the column: a roofed bell's roof is that)
                    for (int dy : new int[] {0, -1, 1, -2, 2, -3, 3}) {
                        BlockPos g = new BlockPos(bell.getX() + x, bell.getY() + dy - 1, bell.getZ() + z);
                        BlockState under = level.getBlockState(g);
                        if (under.isFaceSturdy(level, g, Direction.UP) && under.getFluidState().isEmpty()
                                && !solid(level, g.above()) && !solid(level, g.above(2))
                                && level.getFluidState(g.above()).isEmpty()) {
                            spot = g.above();
                            break;
                        }
                    }
                }
            }
        }
        if (spot == null) {
            return false;
        }
        m.getNavigation().stop();
        m.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
        m.teleportTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
        if (m instanceof Villager v) {
            v.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
        }
        return true;
    }

    /** Once nobody's in a hole any more, the repair crew is set to fill it in (and put back the step dug out of it). */
    private static void fillHoles(MinecraftServer srv) {
        var it = HOLES.iterator();
        while (it.hasNext()) {
            Hole h = it.next();
            ServerLevel level = null;
            for (ServerLevel l : srv.getAllLevels()) {
                if (l.dimension().location().toString().equals(h.dim())) {
                    level = l;
                }
            }
            if (level == null || level.getGameTime() - h.at() > 24000) {
                it.remove();
                continue;
            }
            if (!level.hasChunkAt(h.feet()) || !level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                    new AABB(h.feet()).inflate(1.5, 2, 1.5), net.minecraft.world.entity.LivingEntity::isAlive).isEmpty()) {
                continue;
            }
            it.remove();
            for (var en : h.dug().entrySet()) {
                Repairs.fill(level, en.getKey(), en.getValue());
            }
            Repairs.fill(level, h.feet(), h.fill());
            Repairs.fill(level, h.feet().above(), h.fill());
        }
    }

    /** The ground the hole's walls are mostly made of: what it's filled back in with. */
    private static BlockState common(ServerLevel level, BlockPos f) {
        Map<Block, Integer> n = new HashMap<>();
        for (Direction d : SIDES) {
            for (int k = 0; k <= 1; k++) {
                BlockState s = level.getBlockState(f.relative(d).above(k));
                if (ground(level, f.relative(d).above(k))) {
                    // grass or mycelium on a wall's top is still dirt underneath
                    Block b = s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.MYCELIUM) || s.is(Blocks.PODZOL) ? Blocks.DIRT : s.getBlock();
                    n.merge(b, 1, Integer::sum);
                }
            }
        }
        return n.entrySet().stream().max(Map.Entry.comparingByValue()).map(e -> e.getKey().defaultBlockState())
                .orElse(Blocks.DIRT.defaultBlockState());
    }

    private static boolean solid(ServerLevel level, BlockPos q) {
        BlockState s = level.getBlockState(q);
        return !s.getCollisionShape(level, q).isEmpty();
    }

    /** Plain ground: earth, stone, sand and the like, not placed by anyone, not part of the village's buildings. */
    private static boolean ground(ServerLevel level, BlockPos q) {
        BlockState s = level.getBlockState(q);
        if (s.hasBlockEntity() || !(s.is(BlockTags.DIRT) || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.SAND)
                || s.is(Blocks.GRAVEL) || s.is(Blocks.CLAY) || s.is(Blocks.SANDSTONE) || s.is(BlockTags.TERRACOTTA)
                || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.DIRT_PATH) || s.is(Blocks.FARMLAND) || s.is(Blocks.MUD))) {
            return false;
        }
        String k = Repairs.key(level, q);
        return !LifeState.data.playerPlaced.contains(k) && !LifeState.data.placedBlocks.contains(k);
    }

    /** May a villager dig this out? Plain ground, outside every building, jail and street, with no water or lava by it. */
    private static boolean diggable(ServerLevel level, BlockPos q) {
        BlockState s = level.getBlockState(q);
        if (!ground(level, q) || s.is(Blocks.DIRT_PATH) || s.is(Blocks.FARMLAND) || s.getDestroySpeed(level, q) < 0
                || Builds.inside(level, q) || Repairs.villagePiece(level, q)
                || Jails.overlaps(level, q.getX(), q.getY(), q.getZ(), q.getX(), q.getY(), q.getZ())) {
            return false;
        }
        for (Direction d : Direction.values()) {
            if (!level.getFluidState(q.relative(d)).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    static void clear() {
        SINCE.clear();
        PERCHED.clear();
        SWEPT.clear();
        HOLES.clear();
    }
}
