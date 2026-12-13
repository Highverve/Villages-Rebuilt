package io.github.highverve.villagesrebuilt;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Village children: the ones who like you tag along for a while (until a parent calls them home), ask riddles, and
 * play hide and seek (they hide, you count to ten and then have a minute to find them).
 */
final class Kids {
    private static final Random RNG = new Random();
    private static final String NEXT_TAG = "villages_rebuilt:kid_next";
    private static final String RIDDLES = "villages_rebuilt:riddles";

    private record Follow(UUID player, long until) {
    }

    private static final class Game {
        UUID child, player;
        BlockPos start, spot;
        int stage; // 0 counting, 1 seeking, 2 coming back out
        long stageAt;
        int shownSecond = -1;
    }

    private static final Map<UUID, Follow> FOLLOWING = new ConcurrentHashMap<>();
    private static final Map<UUID, Game> GAMES = new ConcurrentHashMap<>();

    private Kids() {
    }

    static void clear() {
        FOLLOWING.clear();
        GAMES.clear();
    }

    /** Busy with the player (don't freeze them while talking). */
    static boolean active(UUID mob) {
        return FOLLOWING.containsKey(mob) || GAMES.containsKey(mob);
    }

    private static boolean isKid(Entity e) {
        return e instanceof Villager v && v.isBaby() && v.isAlive();
    }

    // ---------------------------------------------------------------- riddles

    /** The traveler solved a child's riddle: a little regard, a few times a day. */
    static String riddle(Mob child, ServerPlayer p) {
        if (!child.isBaby()) {
            return "cannot";
        }
        long day = child.level().getDayTime() / 24000L;
        CompoundTag t = child.getPersistentData().getCompound(RIDDLES);
        if (t.getLong("day") != day) {
            t.putLong("day", day);
            t.putInt("n", 0);
        }
        if (t.getInt("n") >= 3) {
            return null; // still pleased, but no more regard today
        }
        t.putInt("n", t.getInt("n") + 1);
        child.getPersistentData().put(RIDDLES, t);
        Regard.adjustPersonal(child, p, 1);
        return null;
    }

    // ---------------------------------------------------------------- tagging along

    static void tick(MinecraftServer srv) {
        tickGames(srv);
        if (srv.getTickCount() % 5 != 0) {
            return;
        }
        Iterator<Map.Entry<UUID, Follow>> it = FOLLOWING.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Follow> en = it.next();
            Entity ce = LifeState.find(srv, en.getKey());
            ServerPlayer p = srv.getPlayerList().getPlayer(en.getValue().player());
            if (!isKid(ce) || p == null || ce.level() != p.level()) {
                it.remove();
                continue;
            }
            Villager kid = (Villager) ce;
            ServerLevel level = (ServerLevel) kid.level();
            long now = level.getGameTime();
            if (now > en.getValue().until() || kid.distanceTo(p) > 32 || LifeState.night(level) || kid.isSleeping()
                    || GAMES.containsKey(kid.getUUID())) {
                it.remove();
                kid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                kid.getPersistentData().putLong(NEXT_TAG, now + 6000 + RNG.nextInt(18000));
                callHome(level, kid, p);
                continue;
            }
            kid.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new EntityTracker(p, true));
            if (kid.distanceTo(p) > 3) {
                kid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(new EntityTracker(p, false), 0.6f, 2));
            }
        }
        if (srv.getTickCount() % 20 != 0 || !LifeSettings.get().kidsFollow) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            if (LifeState.night(level) || p.isSpectator()) {
                continue;
            }
            long now = level.getGameTime();
            for (Villager kid : level.getEntitiesOfClass(Villager.class, p.getBoundingBox().inflate(12),
                    v -> isKid(v) && !v.isSleeping() && !active(v.getUUID()))) {
                if (now < kid.getPersistentData().getLong(NEXT_TAG) || RNG.nextInt(40) != 0
                        || Regard.get(kid, p) < LifeSettings.get().kidsFollowRegard) {
                    continue;
                }
                FOLLOWING.put(kid.getUUID(), new Follow(p.getUUID(), now + 1200 + RNG.nextInt(2400)));
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} is tagging along after {}", kid.getName().getString(),
                        p.getName().getString());
                VillagesRebuiltApi.fire(kid, p, "kid_follow", "");
                return; // one at a time
            }
        }
    }

    /** A parent (or another grown-up nearby) calls the child home. */
    private static void callHome(ServerLevel level, Villager kid, ServerPlayer p) {
        Mob caller = null;
        for (UUID id : Family.parentIds(kid)) {
            if (level.getEntity(id) instanceof Mob m && m.isAlive() && m.distanceTo(kid) < 48 && !m.isSleeping()) {
                caller = m;
                break;
            }
        }
        if (caller == null) {
            caller = level.getEntitiesOfClass(Villager.class, kid.getBoundingBox().inflate(24),
                    v -> !v.isBaby() && v.isAlive() && !v.isSleeping()).stream()
                    .min((a, b) -> Double.compare(a.distanceToSqr(kid), b.distanceToSqr(kid))).orElse(null);
        }
        if (caller != null) {
            VillagesRebuiltApi.fire(caller, p, "kid_called", kid.getName().getString());
        }
    }

    // ---------------------------------------------------------------- hide and seek

    /** Null when the game is on, else why not: cannot, night, playing, dislike, nowhere. */
    static String hideAndSeek(Mob mob, ServerPlayer p) {
        if (!isKid(mob) || !LifeSettings.get().hideAndSeek) {
            return "cannot";
        }
        ServerLevel level = (ServerLevel) mob.level();
        if (LifeState.night(level)) {
            return "night";
        }
        for (Game g : GAMES.values()) {
            if (g.player.equals(p.getUUID()) || g.child.equals(mob.getUUID())) {
                return "playing";
            }
        }
        if (Regard.get(mob, p) < 0) {
            return "dislike";
        }
        BlockPos spot = findSpot(level, (Villager) mob, p);
        if (spot == null) {
            return "nowhere";
        }
        FOLLOWING.remove(mob.getUUID());
        Game g = new Game();
        g.child = mob.getUUID();
        g.player = p.getUUID();
        g.start = p.blockPosition();
        g.spot = spot;
        g.stageAt = level.getGameTime();
        GAMES.put(mob.getUUID(), g);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} is hiding at {} (hide and seek with {})", mob.getName().getString(),
                spot.toShortString(), p.getName().getString());
        return null;
    }

    /** Somewhere 8-25 blocks away the child can walk to, out of the player's sight if possible. */
    private static BlockPos findSpot(ServerLevel level, Villager kid, ServerPlayer p) {
        BlockPos fallback = null;
        for (int tries = 0; tries < 80; tries++) {
            double ang = RNG.nextDouble() * Math.PI * 2, dist = 8 + RNG.nextDouble() * 17;
            int x = (int) Math.floor(kid.getX() + Math.cos(ang) * dist), z = (int) Math.floor(kid.getZ() + Math.sin(ang) * dist);
            BlockPos pos = null;
            for (int y = kid.getBlockY() + 4; y >= kid.getBlockY() - 6; y--) {
                BlockPos c = new BlockPos(x, y, z);
                if (level.getBlockState(c).getCollisionShape(level, c).isEmpty()
                        && level.getBlockState(c.above()).getCollisionShape(level, c.above()).isEmpty()
                        && level.getBlockState(c.below()).isFaceSturdy(level, c.below(), Direction.UP)
                        && level.getFluidState(c).isEmpty()) {
                    pos = c;
                    break;
                }
            }
            if (pos == null) {
                continue;
            }
            Path path = kid.getNavigation().createPath(pos, 1);
            if (path == null || !path.canReach()) {
                continue;
            }
            Vec3 eye = p.getEyePosition();
            boolean hidden = level.clip(new ClipContext(eye, Vec3.atCenterOf(pos).add(0, 0.2, 0), ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE, p)).getType() == HitResult.Type.BLOCK;
            if (hidden) {
                return pos;
            }
            if (fallback == null) {
                fallback = pos;
            }
        }
        return fallback;
    }

    /** An action-bar line: {@code color} for a whole-message colour (a scolding), or null for white with markup. */
    private static void bar(ServerPlayer p, String text, ChatFormatting color) {
        p.displayClientMessage(color == null ? Msg.of(text) : Component.literal(text).withStyle(color), true);
    }

    private static void tickGames(MinecraftServer srv) {
        if (GAMES.isEmpty()) {
            return;
        }
        Iterator<Game> it = GAMES.values().iterator();
        while (it.hasNext()) {
            Game g = it.next();
            Entity ce = LifeState.find(srv, g.child);
            ServerPlayer p = srv.getPlayerList().getPlayer(g.player);
            if (!isKid(ce) || p == null || ce.level() != p.level() || ce.distanceTo(p) > 80) {
                it.remove();
                continue;
            }
            Villager kid = (Villager) ce;
            ServerLevel level = (ServerLevel) kid.level();
            long now = level.getGameTime();
            long t = now - g.stageAt;
            switch (g.stage) {
                case 0 -> {
                    kid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(g.spot, 0.75f, 0));
                    if (Math.abs(p.getX() - (g.start.getX() + 0.5)) > 2.5 || Math.abs(p.getZ() - (g.start.getZ() + 0.5)) > 2.5) {
                        g.start = p.blockPosition();
                        g.stageAt = now;
                        g.shownSecond = -1;
                        bar(p, "No peeking! Stand still and count to ten.", ChatFormatting.RED);
                        continue;
                    }
                    int sec = (int) (t / 20) + 1;
                    if (sec != g.shownSecond && sec <= 10) {
                        g.shownSecond = sec;
                        bar(p, "Counting... " + sec, null);
                        p.playNotifySound(SoundEvents.NOTE_BLOCK_HAT.value(), net.minecraft.sounds.SoundSource.PLAYERS, 0.5f, 1f);
                    }
                    if (t >= 200) {
                        g.stage = 1;
                        g.stageAt = now;
                        g.shownSecond = -1;
                        bar(p, "Ready or not! Find " + Msg.g(kid.getName().getString()) + "!", null);
                    }
                }
                case 1 -> {
                    if (kid.blockPosition().distSqr(g.spot) > 2) {
                        kid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(g.spot, 0.75f, 0));
                    } else {
                        kid.getNavigation().stop();
                        kid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                    }
                    if (found(kid, p)) {
                        it.remove();
                        bar(p, "Found " + Msg.g(kid.getName().getString()) + "!", null);
                        Regard.adjustPersonal(kid, p, LifeSettings.get().hideAndSeekRegard);
                        kid.playSound(SoundEvents.VILLAGER_CELEBRATE, 1f, 1.4f);
                        VillagesRebuiltApi.fire(kid, p, "hs_found", "");
                        continue;
                    }
                    int left = 60 - (int) (t / 20);
                    if (left != g.shownSecond && (left % 10 == 0 || left <= 5)) {
                        g.shownSecond = left;
                        bar(p, "Find " + Msg.g(kid.getName().getString()) + "! " + left + "s left", null);
                    }
                    if (left <= 0) {
                        g.stage = 2;
                        g.stageAt = now;
                        bar(p, "Time's up! " + Msg.g(kid.getName().getString()) + " wins.", null);
                        kid.playSound(SoundEvents.VILLAGER_CELEBRATE, 1f, 1.4f);
                    }
                }
                default -> {
                    kid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(new EntityTracker(p, false), 0.75f, 2));
                    if (kid.distanceTo(p) < 4 || t > 600) {
                        it.remove();
                        kid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                        VillagesRebuiltApi.fire(kid, p, "hs_lost", "");
                    }
                }
            }
        }
    }

    private static boolean found(Villager kid, ServerPlayer p) {
        double d = kid.distanceTo(p);
        if (d < 2.5) {
            return true;
        }
        if (d > 12 || !p.hasLineOfSight(kid)) {
            return false;
        }
        Vec3 to = kid.getBoundingBox().getCenter().subtract(p.getEyePosition()).normalize();
        return to.dot(p.getViewVector(1f)) > 0.97;
    }

    /** For the AI. */
    static String status(Mob mob, net.minecraft.world.entity.player.Player p) {
        Game g = GAMES.get(mob.getUUID());
        if (g != null && g.player.equals(p.getUUID())) {
            return g.stage == 0 ? "You're playing hide and seek with " + p.getName().getString()
                    + ": they're counting and you're running off to hide!"
                    : "You're playing hide and seek with " + p.getName().getString() + " and you're hiding.";
        }
        Follow f = FOLLOWING.get(mob.getUUID());
        if (f != null && f.player().equals(p.getUUID())) {
            return "You're tagging along after " + p.getName().getString() + " for fun.";
        }
        return "";
    }

    static List<UUID> following() {
        return List.copyOf(FOLLOWING.keySet());
    }
}
