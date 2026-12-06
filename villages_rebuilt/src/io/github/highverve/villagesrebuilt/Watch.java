package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

/**
 * The night watch: watch posts the guards spread across at night (while the law has them keep the posts), and the
 * routes the village's big golems walk after dark. Both are marked with the Rallying Flag by the Marshal, an Advisor
 * or the Elder, and listed on the Night Watch page.
 */
final class Watch {
    private Watch() {
    }

    static final class Book {
        /** The watch posts, in order: the first ones filled first. */
        List<int[]> posts = new ArrayList<>();
        /** The default posts have been laid down (they're laid once, when the village's ground is loaded). */
        boolean seeded;
        List<Route> routes = new ArrayList<>();
        int nextRoute = 1;
        /** A golem (UUID) kept to one route (its id); a golem not here picks one each evening. */
        Map<String, Integer> golems = new HashMap<>();
    }

    static final class Route {
        int id;
        String name = "";
        List<int[]> points = new ArrayList<>();
    }

    /** Guards to a post: the first round fills every post with one guard, the second with another. */
    static final int PER_POST = 2;
    /** How far from its post a guard chases a monster before it lets it go and walks back. */
    static final int LEASH = 16;
    static final int MAX_POINTS = 16;
    static final String POSTED = "village_life_posted", FROM = "village_life_posted_from";

    static Book of(ServerLevel level, BlockPos bell) {
        return LifeState.data.watch.computeIfAbsent(Builds.vkey(level, Crimes.main(level, bell)), k -> new Book());
    }

    // ---------------------------------------------------------------- posts

    /** The village's watch posts, laying down the defaults the first time its ground is loaded. */
    static List<int[]> posts(ServerLevel level, BlockPos bell) {
        Book b = of(level, bell);
        if (!b.seeded) {
            List<int[]> d = defaults(level, Crimes.main(level, bell));
            if (d != null) {
                b.posts = d;
                b.seeded = true;
                LifeState.save();
            }
        }
        return b.posts;
    }

    private static final int[][] DIRS = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};

    /**
     * By the bell, then one each way (north, east, south, west): on a street about halfway out to the gateway, never
     * close to a gate (it's dark there, and one guard alone gets overwhelmed). Null while the ground isn't loaded.
     */
    static List<int[]> defaults(ServerLevel level, BlockPos main) {
        if (!level.hasChunkAt(main)) {
            return null;
        }
        List<int[]> out = new ArrayList<>();
        out.add(new int[] {main.getX(), main.getY(), main.getZ()});
        Settlements.Settlement st = Settlements.wall(level, main);
        boolean wall = st != null && st.wallR > 0;
        int edge = wall ? st.wallR : Math.min(40, st != null ? st.radius : LifeSettings.get().villageRadius);
        int target = Math.max(8, edge / 2), far = wall ? edge - 12 : edge - 4;
        for (int[] d : DIRS) {
            int px = -d[1], pz = d[0];
            List<int[]> cands = new ArrayList<>();
            for (int t = Math.max(6, target - 6); t <= Math.min(far, target + 6); t++) {
                for (int l = -6; l <= 6; l++) {
                    int x = main.getX() + d[0] * t + px * l, z = main.getZ() + d[1] * t + pz * l;
                    if (!level.hasChunkAt(new BlockPos(x, 0, z))) {
                        return null;
                    }
                    BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, new BlockPos(x, 0, z)).below();
                    if (street(level, top)) {
                        cands.add(new int[] {x, top.getY() + 1, z, Math.abs(t - target) * 10 + Math.abs(l) * 7});
                    }
                }
            }
            cands.sort(java.util.Comparator.comparingInt(c -> c[3]));
            int[] pick = null;
            for (int[] c : cands) {
                if (!wall || !Palisades.nearGate(level, main, c[0], c[2], 8)) {
                    pick = c;
                    break;
                }
            }
            if (pick == null) {
                // no street that way: the ground halfway out
                int x = main.getX() + d[0] * Math.min(target, far), z = main.getZ() + d[1] * Math.min(target, far);
                BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, new BlockPos(x, 0, z));
                if (level.getBlockState(top.below()).liquid() || Math.abs(top.getY() - main.getY()) > 12) {
                    continue; // over water, or up a cliff: no post that way
                }
                pick = new int[] {x, top.getY(), z};
            }
            out.add(new int[] {pick[0], pick[1], pick[2]});
        }
        return out;
    }

    /** A street underfoot: a laid path, or the stone, gravel or planks villages pave theirs with. */
    private static boolean street(ServerLevel level, BlockPos top) {
        if (Builds.isRoad(level, top)) {
            return true;
        }
        BlockState s = level.getBlockState(top);
        if (!level.getBlockState(top.above()).isAir()) {
            return false;
        }
        String id = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
        return s.is(Blocks.GRAVEL) || s.is(Blocks.COBBLESTONE) || s.is(Blocks.MOSSY_COBBLESTONE) || s.is(Blocks.PACKED_MUD)
                || s.is(Blocks.MUD_BRICKS) || s.is(Blocks.COARSE_DIRT) || id.endsWith("stone_bricks") || id.endsWith("_planks")
                || id.startsWith("polished_") && !id.contains("slab") && !id.contains("stairs");
    }

    static String postName(BlockPos bell, int[] c) {
        double dx = c[0] + 0.5 - (bell.getX() + 0.5), dz = c[2] + 0.5 - (bell.getZ() + 0.5);
        double d = Math.hypot(dx, dz);
        if (d < 4) {
            return "By the bell";
        }
        String w = Orders.compass(dx, dz);
        return Character.toUpperCase(w.charAt(0)) + w.substring(1) + " post, " + Math.round(d) + " blocks out";
    }

    /** Marks a post here (or, sneaking, takes away the one nearest); false if the player may not. */
    static void mark(ServerLevel level, BlockPos main, ServerPlayer p, BlockPos at, boolean take) {
        Book b = of(level, main);
        List<int[]> posts = posts(level, main);
        int near = -1;
        double best = take ? 4 * 4 : 3 * 3;
        for (int i = 0; i < posts.size(); i++) {
            int[] c = posts.get(i);
            double d = at.distSqr(new BlockPos(c[0], c[1], c[2]));
            if (d <= best) {
                best = d;
                near = i;
            }
        }
        if (take) {
            if (near < 0) {
                Works.say(p, "No watch post here to take away.", ChatFormatting.RED);
                return;
            }
            String name = postName(main, posts.remove(near));
            b.seeded = true;
            LifeState.save();
            Works.say(p, Msg.g(name) + ": no longer a watch post.", ChatFormatting.GOLD);
            return;
        }
        if (near >= 0) {
            Works.say(p, "There's a watch post here already (" + postName(main, posts.get(near)) + ").", ChatFormatting.YELLOW);
            return;
        }
        int[] c = {at.getX(), at.getY(), at.getZ()};
        posts.add(c);
        b.seeded = true;
        LifeState.save();
        level.sendParticles(p, ParticleTypes.HAPPY_VILLAGER, true, at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5, 20,
                0.5, 0.5, 0.5, 0);
        level.playSound(null, at, net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL.value(),
                net.minecraft.sounds.SoundSource.PLAYERS, 0.6f, 1.2f);
        Works.say(p, "Watch post " + posts.size() + ": " + Msg.g(postName(main, c)) + ". Guards keep it at night, "
                + (Laws.of(level, main).posture == 1 ? "as the law has them do." : "once the law has them keep the posts."),
                ChatFormatting.GOLD);
    }

    // ---------------------------------------------------------------- guards at their posts

    /**
     * Every five seconds (from Laws.tick): at night, while the law has them keep the posts, the guards go to them,
     * one to each post in order, then a second to each; the night levy after the village's own guards. Guards a
     * player has following them or standing somewhere are left be. Otherwise they're let go as they were.
     */
    static void guards(ServerLevel level, BlockPos bell, boolean man) {
        List<Mob> pool = new ArrayList<>();
        for (Mob g : level.getEntitiesOfClass(Mob.class, new AABB(bell).inflate(64, 24, 64),
                m -> m.isAlive() && GuardCompat.isGuard(m))) {
            var t = g.getPersistentData();
            boolean posted = t.contains(POSTED), levy = t.contains(Militia.KEY);
            if (GuardCompat.following(g)) {
                t.remove(POSTED); // a player took them along: theirs now
                t.remove(FROM);
                continue;
            }
            if (!posted && !levy && GuardCompat.patrolling(g)) {
                BlockPos at = GuardCompat.patrolPos(g);
                if (at != null && Math.abs(at.getX() - bell.getX()) + Math.abs(at.getZ() - bell.getZ()) > 4) {
                    continue; // told to stand somewhere by a player (or held for a jail)
                }
            }
            pool.add(g);
        }
        List<int[]> posts = man ? posts(level, bell) : List.of();
        if (man && posts.isEmpty()) {
            posts = List.of(new int[] {bell.getX(), bell.getY(), bell.getZ()});
        }
        pool.sort(java.util.Comparator.<Mob>comparingInt(m -> m.getPersistentData().contains(Militia.KEY) ? 1 : 0)
                .thenComparing(m -> m.getUUID().toString()));
        for (int i = 0; i < pool.size(); i++) {
            Mob g = pool.get(i);
            var t = g.getPersistentData();
            if (!man || i >= posts.size() * PER_POST) {
                if (t.contains(POSTED)) {
                    // back as they were: patrolling round the bell (the levy, and guards that were), or free
                    if (t.contains(Militia.KEY) || t.getBoolean(FROM)) {
                        GuardCompat.stay(g, bell);
                    } else {
                        GuardCompat.release(g);
                    }
                    t.remove(POSTED);
                    t.remove(FROM);
                }
                continue;
            }
            int[] c = posts.get(i % posts.size());
            BlockPos post = new BlockPos(c[0], c[1], c[2]);
            String want = c[0] + "," + c[1] + "," + c[2];
            if (!want.equals(t.getString(POSTED))) {
                if (!t.contains(POSTED)) {
                    t.putBoolean(FROM, GuardCompat.patrolling(g));
                }
                GuardCompat.stay(g, post);
                t.putString(POSTED, want);
            }
            LivingEntity target = g.getTarget();
            if (target != null && g.distanceToSqr(post.getX() + 0.5, post.getY(), post.getZ() + 0.5) > LEASH * LEASH
                    && target.distanceToSqr(post.getX() + 0.5, post.getY(), post.getZ() + 0.5) > LEASH * LEASH) {
                g.setTarget(null); // chased too far from the post: let it go, and walk back
            }
        }
    }

    /** How many guards keep each post tonight (by the same order guards() fills them). */
    private static int[] manned(ServerLevel level, BlockPos bell, List<int[]> posts) {
        int[] n = new int[posts.size()];
        for (Mob g : level.getEntitiesOfClass(Mob.class, new AABB(bell).inflate(64, 24, 64),
                m -> m.isAlive() && GuardCompat.isGuard(m) && m.getPersistentData().contains(POSTED))) {
            String at = g.getPersistentData().getString(POSTED);
            for (int i = 0; i < posts.size(); i++) {
                int[] c = posts.get(i);
                if (at.equals(c[0] + "," + c[1] + "," + c[2])) {
                    n[i]++;
                }
            }
        }
        return n;
    }

    // ---------------------------------------------------------------- golem patrols

    private static final class Walk {
        String vk;
        int route, point;
        long arrived = -1, moved;
        /** Getting no nearer: the closest it has come to the mark it's making for, and when. */
        double best = Double.MAX_VALUE;
        long bestAt;
        /** Marks given up on in a row; once every mark has been, the golem roams the rest of the night. */
        int fails;
        boolean fought, idle;
    }

    /** Golems out on a patrol tonight, by UUID. */
    private static final Map<UUID, Walk> WALKS = new HashMap<>();

    private record Showing(UUID player, List<int[]> points, long until) {
    }

    private static final List<Showing> SHOWING = new ArrayList<>();

    static void clear() {
        WALKS.clear();
        EVENING.clear();
        SHOWING.clear();
    }

    static Route route(Book b, int id) {
        for (Route r : b.routes) {
            if (r.id == id) {
                return r;
            }
        }
        return null;
    }

    /** The village's big golems (those with an iron golem's health, near enough: the guardians). */
    static List<Mob> golems(ServerLevel level, BlockPos bell) {
        return level.getEntitiesOfClass(Mob.class, new AABB(bell).inflate(64, 24, 64), m -> m.isAlive() && Recruits.guardian(m));
    }

    private static boolean night(ServerLevel level) {
        long tod = level.getDayTime() % 24000L;
        return tod >= 12500 && tod < 23000;
    }

    /** Every second: golems walk their routes after dark (pausing a few seconds at each mark), roam by day; views. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 20 != 9) {
            return;
        }
        showing(srv);
        Set<String> seen = new HashSet<>();
        Set<UUID> out = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos near = Crimes.bell(level, p.blockPosition(), 96);
            if (near == null) {
                continue;
            }
            BlockPos bell = Crimes.main(level, near);
            String vk = Builds.vkey(level, bell);
            if (!seen.add(vk)) {
                continue;
            }
            Book b = LifeState.data.watch.get(vk);
            if (!night(level)) {
                continue;
            }
            if (b == null || b.routes.isEmpty()) {
                b = LifeSettings.get().golemDefaultPatrol ? evening(level, vk, bell) : null;
                if (b == null) {
                    continue;
                }
            }
            for (Mob g : golems(level, bell)) {
                out.add(g.getUUID());
                walk(level, vk, b, g);
            }
        }
        WALKS.keySet().retainAll(out); // by day (and out of the way), they roam
    }

    /** Tonight's loop round the bell for a village with no routes of its own: {vk|day → a book with just that route}. */
    private static final Map<String, Book> EVENING = new HashMap<>();

    /**
     * A loop of four points around the bell, 16 to 32 blocks out, one each way, on dry ground within 10 blocks of the
     * bell's height; picked once an evening. Null if no way has ground like that.
     */
    private static Book evening(ServerLevel level, String vk, BlockPos bell) {
        String k = vk + "|" + level.getDayTime() / 24000L;
        Book cached = EVENING.get(k);
        if (cached != null) {
            return cached.routes.isEmpty() ? null : cached;
        }
        EVENING.keySet().removeIf(x -> x.startsWith(vk + "|"));
        Book b = new Book();
        Route r = new Route();
        r.id = -1;
        r.name = "round the bell";
        java.util.Random rng = new java.util.Random();
        for (int q = 0; q < 4; q++) {
            for (int tries = 0; tries < 8; tries++) {
                double a = Math.PI / 2 * q + rng.nextDouble() * Math.PI / 2;
                int dist = 16 + rng.nextInt(17);
                int x = bell.getX() + (int) Math.round(Math.cos(a) * dist), z = bell.getZ() + (int) Math.round(Math.sin(a) * dist);
                if (!level.hasChunkAt(new BlockPos(x, 0, z))) {
                    continue;
                }
                BlockPos g = Builds.groundAtPublic(level, x, z);
                if (Math.abs(g.getY() - bell.getY()) > 10 || !level.getFluidState(g).isEmpty()
                        || !level.getFluidState(g.above()).isEmpty()) {
                    continue;
                }
                r.points.add(new int[] {x, g.getY() + 1, z});
                break;
            }
        }
        if (r.points.size() >= 2) {
            b.routes.add(r);
        }
        EVENING.put(k, b);
        return b.routes.isEmpty() ? null : b;
    }

    private static void walk(ServerLevel level, String vk, Book b, Mob g) {
        Walk w = WALKS.get(g.getUUID());
        Integer kept = b.golems.get(g.getUUID().toString());
        long now = level.getGameTime();
        if (w == null || route(b, w.route) == null || kept != null && kept != w.route && route(b, kept) != null) {
            w = new Walk();
            w.vk = vk;
            w.route = kept != null && route(b, kept) != null ? kept : leastWalked(b, vk);
            w.point = nearest(route(b, w.route), g); // golems are slow: start from the mark nearest, not the first
            w.bestAt = now;
            WALKS.put(g.getUUID(), w);
        }
        Route r = route(b, w.route);
        if (r == null || r.points.isEmpty() || w.idle) {
            return;
        }
        if (g.getTarget() != null) {
            w.fought = true;
            return; // fighting comes first
        }
        if (w.fought) {
            // the fight over: on from whichever mark is nearest now
            w.fought = false;
            w.point = nearest(r, g);
            w.arrived = -1;
            w.best = Double.MAX_VALUE;
            w.bestAt = now;
        }
        w.point = Math.floorMod(w.point, r.points.size());
        int[] c = r.points.get(w.point);
        double d = g.distanceToSqr(c[0] + 0.5, c[1], c[2] + 0.5);
        if (d <= 2.5 * 2.5) {
            w.fails = 0;
            if (w.arrived < 0) {
                w.arrived = now;
                g.getNavigation().stop();
            } else if (now - w.arrived >= 60 + (g.getUUID().hashCode() & 31)) {
                next(w, r, now); // on to the next mark, and round again from the last
            }
            return;
        }
        w.arrived = -1;
        double dist = Math.sqrt(d);
        if (dist < w.best - 1) {
            w.best = dist;
            w.bestAt = now;
        } else if (now - w.bestAt > 200) {
            skip(w, r, g, now); // ten seconds and no nearer: stuck, or no way there
            return;
        }
        BlockPos going = g.getNavigation().getTargetPos();
        if (g.getNavigation().isDone() || going == null || going.distSqr(new BlockPos(c[0], c[1], c[2])) > 4
                || now - w.moved >= 100) {
            boolean ok = g.getNavigation().moveTo(c[0] + 0.5, c[1], c[2] + 0.5, 0.6);
            w.moved = now;
            if (!ok) {
                skip(w, r, g, now); // no path at all
            }
        }
    }

    private static void next(Walk w, Route r, long now) {
        w.point = (w.point + 1) % r.points.size();
        w.arrived = -1;
        w.best = Double.MAX_VALUE;
        w.bestAt = now;
    }

    /** A mark the golem can't get to: on to the next; if it can reach none of them, it roams till morning. */
    private static void skip(Walk w, Route r, Mob g, long now) {
        w.fails++;
        if (w.fails >= r.points.size()) {
            w.idle = true;
            g.getNavigation().stop();
            return;
        }
        next(w, r, now);
    }

    /** The mark of the route nearest the golem. */
    private static int nearest(Route r, Mob g) {
        int best = 0;
        double bd = Double.MAX_VALUE;
        for (int i = 0; r != null && i < r.points.size(); i++) {
            int[] c = r.points.get(i);
            double d = g.distanceToSqr(c[0] + 0.5, c[1], c[2] + 0.5);
            if (d < bd) {
                bd = d;
                best = i;
            }
        }
        return best;
    }

    /** The route with the fewest golems on it tonight. */
    private static int leastWalked(Book b, String vk) {
        int best = b.routes.get(0).id, fewest = Integer.MAX_VALUE;
        List<Route> order = new ArrayList<>(b.routes);
        java.util.Collections.shuffle(order);
        for (Route r : order) {
            int n = 0;
            for (Walk w : WALKS.values()) {
                if (w.vk.equals(vk) && w.route == r.id) {
                    n++;
                }
            }
            if (n < fewest) {
                fewest = n;
                best = r.id;
            }
        }
        return best;
    }

    /** A route shown to a player for a while: sparks at its marks, a trail between them. */
    private static void showing(MinecraftServer srv) {
        long now = srv.overworld().getGameTime();
        for (Iterator<Showing> it = SHOWING.iterator(); it.hasNext();) {
            Showing s = it.next();
            ServerPlayer p = srv.getPlayerList().getPlayer(s.player());
            if (p == null || now > s.until()) {
                it.remove();
                continue;
            }
            trail(p, s.points());
        }
    }

    private static void trail(ServerPlayer p, List<int[]> pts) {
        ServerLevel level = p.serverLevel();
        for (int i = 0; i < pts.size(); i++) {
            int[] a = pts.get(i), b = pts.get((i + 1) % pts.size());
            level.sendParticles(p, i == 0 ? ParticleTypes.HAPPY_VILLAGER : ParticleTypes.END_ROD, true, a[0] + 0.5,
                    a[1] + 1.2, a[2] + 0.5, i == 0 ? 6 : 3, 0.15, 0.4, 0.15, 0);
            if (pts.size() < 2) {
                continue;
            }
            double len = Math.sqrt(Math.pow(b[0] - a[0], 2) + Math.pow(b[1] - a[1], 2) + Math.pow(b[2] - a[2], 2));
            int n = (int) Math.min(40, len / 1.5);
            for (int k = 1; k < n; k++) {
                double f = k / (double) n;
                level.sendParticles(p, ParticleTypes.ELECTRIC_SPARK, true, a[0] + 0.5 + (b[0] - a[0]) * f,
                        a[1] + 0.6 + (b[1] - a[1]) * f, a[2] + 0.5 + (b[2] - a[2]) * f, 1, 0, 0, 0, 0);
            }
        }
    }

    // ---------------------------------------------------------------- marking routes with the flag

    /** A mark on the route being drawn with the flag (sneaking: takes back the last one). */
    static void routePoint(ServerLevel level, BlockPos main, ServerPlayer p, net.minecraft.world.item.ItemStack held,
            BlockPos at, boolean undo) {
        var pts = new ArrayList<int[]>(pending(held));
        if (undo) {
            if (pts.isEmpty()) {
                Works.say(p, "No marks to take back. Click blocks in order to draw a golem's route.", ChatFormatting.YELLOW);
                return;
            }
            pts.remove(pts.size() - 1);
            setPending(held, pts);
            Works.say(p, "Took back the last mark (" + pts.size() + " left).", ChatFormatting.GOLD);
            return;
        }
        if (pts.size() >= MAX_POINTS) {
            Works.say(p, "A route has " + MAX_POINTS + " marks at most: right-click the air to save it.", ChatFormatting.RED);
            return;
        }
        pts.add(new int[] {at.getX(), at.getY(), at.getZ()});
        setPending(held, pts);
        level.sendParticles(p, ParticleTypes.END_ROD, true, at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5, 10,
                0.3, 0.3, 0.3, 0.02);
        level.playSound(null, at, net.minecraft.sounds.SoundEvents.NOTE_BLOCK_CHIME.value(),
                net.minecraft.sounds.SoundSource.PLAYERS, 0.5f, 0.8f + pts.size() * 0.08f);
        Works.say(p, "Mark " + pts.size() + (pts.size() == 1 ? ": click the next spot, in order; right-click the air to save."
                : ": right-click the air to save the route (it loops back to the first)."), ChatFormatting.GOLD);
    }

    /** Right-click in the air with the flag on Golem Patrol: saves the route drawn. */
    static void saveRoute(ServerLevel level, ServerPlayer p, net.minecraft.world.item.ItemStack held) {
        List<int[]> pts = pending(held);
        if (pts.isEmpty()) {
            Works.say(p, "Click blocks in order to draw a golem's route, then right-click the air to save it.",
                    ChatFormatting.YELLOW);
            return;
        }
        if (pts.size() < 2) {
            Works.say(p, "A route needs two marks at least.", ChatFormatting.RED);
            return;
        }
        int[] f = pts.get(0);
        BlockPos first = new BlockPos(f[0], f[1], f[2]);
        BlockPos bell = Works.toolBell(level, p, held, first, "where the village's golems patrol");
        if (bell == null) {
            return;
        }
        if (!Roles.can(level, bell, p, Roles.MARSHAL)) {
            Works.say(p, "Only the Marshal, an Advisor or the Elder of " + Standing.placeName(level, bell)
                    + " may set the golems' routes.", ChatFormatting.RED);
            return;
        }
        Book b = of(level, bell);
        Route r = new Route();
        r.id = b.nextRoute++;
        r.name = "Route " + r.id;
        r.points = new ArrayList<>(pts);
        b.routes.add(r);
        LifeState.save();
        setPending(held, List.of());
        SHOWING.add(new Showing(p.getUUID(), r.points, level.getServer().overworld().getGameTime() + 200));
        Works.say(p, Msg.g(r.name) + " saved: " + pts.size() + " marks. The village's big golems walk it after dark.",
                ChatFormatting.GOLD);
    }

    static List<int[]> pending(net.minecraft.world.item.ItemStack held) {
        int[] flat = Works.tag(held).getIntArray("route");
        List<int[]> out = new ArrayList<>();
        for (int i = 0; i + 2 < flat.length; i += 3) {
            out.add(new int[] {flat[i], flat[i + 1], flat[i + 2]});
        }
        return out;
    }

    private static void setPending(net.minecraft.world.item.ItemStack held, List<int[]> pts) {
        int[] flat = new int[pts.size() * 3];
        for (int i = 0; i < pts.size(); i++) {
            System.arraycopy(pts.get(i), 0, flat, i * 3, 3);
        }
        Works.setTag(held, x -> {
            if (flat.length == 0) {
                x.remove("route");
            } else {
                x.putIntArray("route", flat);
            }
        });
    }

    /** While the flag's held on Watch Post or Golem Patrol: the posts, or the routes (the one being drawn brightest). */
    static void outline(ServerLevel level, BlockPos main, boolean posts, net.minecraft.world.item.ItemStack held,
            Outlines.Out out) {
        Book b = LifeState.data.watch.get(Builds.vkey(level, main));
        if (posts) {
            for (int[] c : posts(level, main)) {
                out.add(c[0], c[1], c[2], 0x60A0FF);
                out.add(c[0], c[1] + 1, c[2], 0x60A0FF);
            }
            return;
        }
        if (b != null) {
            for (Route r : b.routes) {
                for (int[] c : r.points) {
                    out.add(c[0], c[1], c[2], 0xB08040);
                }
            }
        }
        for (int[] c : pending(held)) {
            out.add(c[0], c[1], c[2], 0xFFD24A);
            out.add(c[0], c[1] + 1, c[2], 0xFFD24A);
        }
    }

    // ---------------------------------------------------------------- the Night Watch page

    static final int FIXED = 1;

    static List<Net.Row> rows(ServerLevel level, BlockPos bell, ServerPlayer p) {
        BlockPos main = Crimes.main(level, bell);
        boolean marshal = Roles.can(level, main, p, Roles.MARSHAL);
        boolean lawful = Rank.atLeast(level, main, p, Rank.ADVISOR) || Roles.holds(level, main, p, Roles.MARSHAL);
        Book b = of(level, main);
        Laws.Book law = Laws.of(level, main);
        List<Net.Row> out = new ArrayList<>();
        out.add(new Net.Row("Guards at night: " + Laws.POSTURES[law.posture], law.posture == 1
                ? "They keep the watch posts below, two to a post at most" : "They keep watch as they see fit",
                List.of("minecraft:lantern"), "Change", lawful ? "watch:posture" : Roles.need("Marshal", "Advisor", "Elder")));
        out.add(Net.divider("Watch Posts"));
        List<int[]> posts = posts(level, main);
        int[] manned = manned(level, main, posts);
        for (int i = 0; i < posts.size(); i++) {
            int[] c = posts.get(i);
            out.add(new Net.Row((i + 1) + ". " + postName(main, c), c[0] + ", " + c[1] + ", " + c[2]
                    + (manned[i] > 0 ? " · " + manned[i] + (manned[i] == 1 ? " guard" : " guards") + " here now" : ""),
                    List.of(i == 0 ? "minecraft:bell" : "minecraft:lantern"), marshal ? "Remove" : "",
                    "watch:del:" + i).withView(view(List.of(c))));
        }
        if (posts.isEmpty()) {
            out.add(new Net.Row("No watch posts", "Guards keep the bell. Mark posts with the Rallying Flag (Watch Post)."));
        }
        out.add(Net.divider("Golem Patrols"));
        for (Route r : b.routes) {
            int on = 0;
            for (Walk w : WALKS.values()) {
                if (w.route == r.id && w.vk.equals(Builds.vkey(level, main))) {
                    on++;
                }
            }
            int[] f = r.points.get(0);
            out.add(new Net.Row(r.name, r.points.size() + " marks from " + postName(main, f).toLowerCase()
                    .replace(" post,", ",") + (on > 0 ? " · " + on + " on it now" : ""), List.of("minecraft:iron_block"),
                    marshal ? "Remove" : "", "watch:rdel:" + r.id).withView(view(r.points)));
        }
        if (b.routes.isEmpty()) {
            out.add(new Net.Row("No patrol routes", (LifeSettings.get().golemDefaultPatrol
                    ? "Big golems walk a loop round the bell at night. " : "Big golems roam at night too. ")
                    + "Draw a route with the Rallying Flag (Golem Patrol): click blocks in order, then right-click the air."));
        }
        List<Mob> golems = golems(level, main);
        if (!golems.isEmpty() && !b.routes.isEmpty()) {
            out.add(Net.divider("Golems"));
            for (Mob g : golems) {
                Integer kept = b.golems.get(g.getUUID().toString());
                Route r = kept == null ? null : route(b, kept);
                double dx = g.getX() - main.getX() - 0.5, dz = g.getZ() - main.getZ() - 0.5;
                out.add(new Net.Row(g.getName().getString(), (r == null ? "Picks a route each evening" : "Walks " + r.name)
                        + " · " + Orders.compass(dx, dz) + ", " + Math.round(Math.hypot(dx, dz)) + " blocks out",
                        List.of(), marshal ? "Change" : "", "watch:golem:" + g.getUUID()).withView("cam:e:" + g.getId()));
            }
        }
        return out;
    }

    /** A camera view taking in these marks (circling them from above), each mark's block lit up. */
    static String view(List<int[]> pts) {
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        List<String> marks = new ArrayList<>();
        for (int[] c : pts) {
            x0 = Math.min(x0, c[0] - 2);
            y0 = Math.min(y0, c[1] - 1);
            z0 = Math.min(z0, c[2] - 2);
            x1 = Math.max(x1, c[0] + 2);
            y1 = Math.max(y1, c[1] + 2);
            z1 = Math.max(z1, c[2] + 2);
            marks.add(c[0] + "," + (c[1] - 1) + "," + c[2]); // the ground it stands on
            marks.add(c[0] + "," + c[1] + "," + c[2]);
        }
        return pts.isEmpty() ? "" : Net.view(x0, y0, z0, x1, y1, z1) + "#" + String.join(";", marks);
    }

    static List<Net.Row> buttons(boolean marshal) {
        return List.of(new Net.Row("Default Posts", "", List.of(), "", marshal ? "watch:reset" : Roles.need("Marshal", "Elder")),
                new Net.Row("Get Rallying Flag", "", List.of(), "", "rec:tool"));
    }

    /** A Night Watch page action; true to show the page again. */
    static boolean action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        BlockPos main = Crimes.main(level, bell);
        Book b = of(level, main);
        String[] a = action.split(":", 3);
        String place = Standing.placeName(level, main);
        switch (a[1]) {
            case "posture" -> {
                return Laws.action(level, main, p, "law:posture");
            }
            case "del" -> {
                List<int[]> posts = posts(level, main);
                int i = parse(a);
                if (i >= 0 && i < posts.size()) {
                    String name = postName(main, posts.remove(i));
                    b.seeded = true;
                    LifeState.save();
                    Treasury.note(level, main, p.getName().getString() + " took away the watch post " + name.toLowerCase());
                }
                return true;
            }
            case "reset" -> {
                List<int[]> d = defaults(level, main);
                if (d == null) {
                    Works.say(p, "Come closer to " + place + " first: its streets aren't loaded.", ChatFormatting.RED);
                    return false;
                }
                b.posts = d;
                b.seeded = true;
                LifeState.save();
                Works.say(p, "The watch posts of " + Msg.g(place) + " are back to the bell and the four ways out.",
                        ChatFormatting.GOLD);
                return true;
            }
            case "rdel" -> {
                Route r = route(b, parse(a));
                if (r != null) {
                    b.routes.remove(r);
                    b.golems.values().removeIf(id -> id == r.id);
                    LifeState.save();
                    Works.say(p, Msg.g(r.name) + " is no longer walked.", ChatFormatting.GOLD);
                }
                return true;
            }
            case "view" -> {
                Route r = route(b, parse(a));
                if (r != null) {
                    SHOWING.removeIf(s -> s.player().equals(p.getUUID()));
                    SHOWING.add(new Showing(p.getUUID(), r.points, level.getServer().overworld().getGameTime() + 300));
                    trail(p, r.points);
                    Works.say(p, "Showing " + Msg.g(r.name) + " for fifteen seconds (close the Ledger to see it): it starts "
                            + "at the green sparks.", ChatFormatting.GOLD);
                }
                return false;
            }
            case "golem" -> {
                // cycles: picks its own, then each route in turn
                String id = a.length > 2 ? a[2] : "";
                Integer kept = b.golems.get(id);
                int idx = -1;
                for (int i = 0; i < b.routes.size(); i++) {
                    if (kept != null && b.routes.get(i).id == kept) {
                        idx = i;
                    }
                }
                idx++;
                if (idx >= b.routes.size()) {
                    b.golems.remove(id);
                } else {
                    b.golems.put(id, b.routes.get(idx).id);
                }
                LifeState.save();
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private static int parse(String[] a) {
        try {
            return a.length > 2 ? Integer.parseInt(a[2]) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
