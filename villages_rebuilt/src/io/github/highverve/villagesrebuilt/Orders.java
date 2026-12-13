package io.github.highverve.villagesrebuilt;

import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.behavior.BlockPosTracker;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.levelgen.Heightmap;

/** Follow / stay / go home / guide, as agreed in conversation. Server thread. */
final class Orders {
    enum Kind { FOLLOW, STAY, HOME, GUIDE, ESCORT }

    static final class Order {
        Kind kind;
        UUID player;
        BlockPos target;
        String place;
        long started;
        long lastProgress;
        double best = Double.MAX_VALUE;
        long lostSince = -1;
        long until = Long.MAX_VALUE;
        /** Introducing: the neighbor being walked to. */
        UUID who;
    }

    record Deal(UUID player, String action, String arg, int price, int paid, long expires) {
    }

    private static final Map<UUID, Order> ORDERS = new ConcurrentHashMap<>();
    private static final Map<UUID, Deal> DEALS = new ConcurrentHashMap<>();
    private static final String ORIGIN = "villages_rebuilt:origin";

    private Orders() {
    }

    static void clear() {
        ORDERS.clear();
        DEALS.clear();
    }

    static boolean moving(UUID mob) {
        Order o = ORDERS.get(mob);
        return o != null && o.kind != Kind.STAY;
    }

    static boolean has(UUID mob) {
        return ORDERS.containsKey(mob);
    }

    // ---------------------------------------------------------------- starting

    /** Starts an order. Returns null when done, else why not ("child", "night", "dislike", "too_far"...). */
    static String start(Mob mob, ServerPlayer p, String action, String arg) {
        String a = action.toLowerCase(java.util.Locale.ROOT);
        long now = mob.level().getGameTime();
        int regard = Regard.get(mob, p);
        if (GuardCompat.isGuard(mob)) {
            switch (a) {
                case "follow" -> {
                    if (regard < -20) {
                        return "dislike";
                    }
                    GuardCompat.follow(mob, p);
                    Escort.start(mob, p);
                }
                case "stay" -> {
                    Escort.stop(mob);
                    GuardCompat.stay(mob, mob.blockPosition());
                }
                case "home", "stop" -> {
                    Escort.stop(mob);
                    GuardCompat.release(mob);
                }
                default -> {
                    return "guard_duty";
                }
            }
            return null;
        }
        if (!(mob instanceof AbstractVillager)) {
            return "cannot";
        }
        rememberOrigin(mob);
        int bonus = mob instanceof Villager iv && !mob.isBaby() && Gifts.jobless(iv) ? 15 : 0;
        if ((a.equals("guide") || a.equals("introduce") || a.equals("follow")) && !mob.isBaby()) {
            Order cur = ORDERS.get(mob.getUUID());
            if (cur != null && !cur.player.equals(p.getUUID()) && cur.kind != Kind.HOME) {
                return "busy";
            }
            if (working(mob) && regard < LifeSettings.get().workRegard) {
                return "working";
            }
        }
        Order o = new Order();
        o.player = p.getUUID();
        o.started = now;
        o.lastProgress = now;
        switch (a) {
            case "follow" -> {
                if (mob.isBaby()) {
                    return "child";
                }
                if (regard + bonus < -10) {
                    return "dislike";
                }
                if (LifeState.night((ServerLevel) mob.level()) && regard < LifeSettings.get().nightRegard) {
                    return "night";
                }
                o.kind = Kind.FOLLOW;
            }
            case "stay" -> {
                o.kind = Kind.STAY;
                o.target = mob.blockPosition();
                o.until = now + 24000;
            }
            case "home", "stop" -> {
                if (a.equals("stop") && !ORDERS.containsKey(mob.getUUID())) {
                    return null;
                }
                Debts.makeDue(mob);
                o.kind = Kind.HOME;
                o.target = home(mob);
                if (o.target == null || o.target.distSqr(mob.blockPosition()) < 16) {
                    ORDERS.remove(mob.getUUID());
                    stop(mob);
                    return null;
                }
            }
            case "guide" -> {
                if (mob.isBaby()) {
                    return "child";
                }
                if (regard + bonus < -20) {
                    return "dislike";
                }
                String[] parts = arg == null ? new String[0] : arg.split("\\|", 2);
                String[] xz = parts.length > 0 ? parts[0].split(",") : new String[0];
                if (xz.length < 2) {
                    return "unknown_place";
                }
                int x = Integer.parseInt(xz[0].trim()), z = Integer.parseInt(xz[1].trim());
                o.kind = Kind.GUIDE;
                o.target = new BlockPos(x, mob.getBlockY(), z);
                o.place = parts.length > 1 ? parts[1] : "the place";
                if (horizontal(mob, o.target) < 16) {
                    return "already_there";
                }
                if (Math.sqrt(o.target.distSqr(new BlockPos(mob.getBlockX(), mob.getBlockY(), mob.getBlockZ())))
                        > LifeSettings.get().guideMaxBlocks) {
                    return "too_far";
                }
            }
            case "introduce" -> {
                if (mob.isBaby()) {
                    return "child";
                }
                if (regard + bonus < 0) {
                    return "dislike";
                }
                Mob t = neighbor(mob, arg);
                if (t == null) {
                    return "unknown_person";
                }
                if (mob.distanceTo(t) < 10) {
                    introduce(mob, t, p);
                    return null;
                }
                if (mob.distanceTo(t) > 200) {
                    return "too_far";
                }
                o.kind = Kind.GUIDE;
                o.who = t.getUUID();
                o.target = t.blockPosition();
                o.place = t.getName().getString();
            }
            default -> {
                return "cannot";
            }
        }
        ORDERS.put(mob.getUUID(), o);
        Holds.unfreeze(mob);
        return null;
    }

    /** A neighbor (villager or guard) by name, nearest first. */
    static Mob neighbor(Mob mob, String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String n = name.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z ]", "").trim();
        Mob best = null;
        for (Mob m : mob.level().getEntitiesOfClass(Mob.class, mob.getBoundingBox().inflate(200),
                m -> m != mob && m.isAlive() && m.hasCustomName()
                        && (m instanceof AbstractVillager || GuardCompat.isGuard(m)))) {
            String mn = m.getCustomName().getString().toLowerCase(java.util.Locale.ROOT);
            String first = mn.split(" ")[0];
            if ((mn.equals(n) || first.equals(n) || n.startsWith(first + " ") || n.endsWith(" " + first))
                    && (best == null || m.distanceToSqr(mob) < best.distanceToSqr(mob))) {
                best = m;
            }
        }
        return best;
    }

    /** Some of how the introducer feels about the traveler rubs off on the neighbor. */
    static void introduce(Mob by, Mob to, ServerPlayer p) {
        int rb = Regard.get(by, p), rt = Regard.get(to, p);
        String bond = Bonds.kind(by, to);
        int shift = rb > rt ? Math.min(20, Math.round((rb - rt) * 0.4f)) : 0;
        if ("rival".equals(bond)) {
            shift = -2; // introduced by someone they can't stand: off to a bad start
        } else if ("friend".equals(bond) || "partner".equals(bond)) {
            shift = Math.min(25, shift + shift / 2 + 3);
        }
        if (shift != 0) {
            Regard.adjust(to, p, shift);
        }
        look(by, p);
        look(to, p);
        if (to.level() instanceof ServerLevel sl) {
            Holds.hold(sl.getServer(), to.getUUID(), p.getUUID(), 200);
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} introduced {} to {} (regard +{})", by.getName().getString(),
                p.getName().getString(), to.getName().getString(), shift);
        VillagesRebuiltApi.fire(to, p, "rival".equals(bond) ? "intro_rival" : "intro_met", by.getName().getString());
    }

    /** Stops whatever the mob was doing for the player and lets it get on with its day. */
    static void cancel(Mob mob) {
        ORDERS.remove(mob.getUUID());
        stop(mob);
        if (GuardCompat.isGuard(mob)) {
            GuardCompat.release(mob);
        }
    }

    // ---------------------------------------------------------------- deals

    static void setDeal(Mob mob, Player p, String action, String arg, int price) {
        DEALS.put(mob.getUUID(), new Deal(p.getUUID(), action, arg, Math.max(1, price), 0,
                mob.level().getGameTime() + 20 * 60 * 10));
    }

    static Deal deal(Mob mob, Player p) {
        Deal d = DEALS.get(mob.getUUID());
        if (d == null || !d.player().equals(p.getUUID()) || mob.level().getGameTime() > d.expires()) {
            return null;
        }
        return d;
    }

    /** Emeralds handed over toward a deal. Returns how many were used (0 = no deal open). */
    static int pay(Mob mob, ServerPlayer p, int count) {
        int debt = Debts.pay(mob, p, count);
        if (debt > 0) {
            return debt;
        }
        Deal d = deal(mob, p);
        if (d == null) {
            return 0;
        }
        int use = Math.min(count, d.price() - d.paid());
        int paid = d.paid() + use;
        if (paid < d.price()) {
            DEALS.put(mob.getUUID(), new Deal(d.player(), d.action(), d.arg(), d.price(), paid, d.expires()));
            VillagesRebuiltApi.fire(mob, p, "paid_part", paid + " of " + d.price());
            return use;
        }
        DEALS.remove(mob.getUUID());
        if (d.action().equals("sell")) {
            if (!Selling.deliver(mob, p, d.arg())) {
                VillagesRebuiltApi.fire(mob, p, "paid_failed", d.arg());
                Gifts.drop(mob, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.EMERALD, paid), p);
            }
            return use;
        }
        String why = start(mob, p, d.action(), d.arg());
        String place = d.arg() != null && d.arg().contains("|") ? d.arg().substring(d.arg().indexOf('|') + 1) : "";
        VillagesRebuiltApi.fire(mob, p, why == null ? "paid" : "paid_failed", place);
        if (why != null) {
            Gifts.drop(mob, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.EMERALD, paid), p);
        }
        return use;
    }

    // ---------------------------------------------------------------- status

    /** At their workstation during working hours. */
    static boolean working(Mob mob) {
        return mob instanceof Villager v && !v.isBaby() && !Gifts.jobless(v)
                && v.getBrain().isActive(net.minecraft.world.entity.schedule.Activity.WORK);
    }

    static String status(Mob mob, Player p) {
        StringBuilder sb = new StringBuilder();
        String n = p.getName().getString();
        if (working(mob) && !ORDERS.containsKey(mob.getUUID()) && Regard.get(mob, p) < LifeSettings.get().workRegard) {
            sb.append("You're in the middle of your work right now, so you won't go off guiding, following or")
                    .append(" introducing anyone; politely say you're busy and maybe later. ");
        }
        Order busyWith = ORDERS.get(mob.getUUID());
        if (busyWith != null && !busyWith.player.equals(p.getUUID()) && busyWith.kind != Kind.HOME) {
            sb.append("You're already busy helping someone else, so you can't take on anything new. ");
        }
        if (GuardCompat.isGuard(mob)) {
            if (p instanceof ServerPlayer sp && Escort.escorting(mob, sp)) {
                sb.append("You are going along with ").append(n).append(" as their escort right now, wherever they walk. ");
            } else if (GuardCompat.following(mob)) {
                sb.append("You are following ").append(n).append(" as their escort right now. ");
            } else if (GuardCompat.patrolling(mob)) {
                sb.append("You are holding your post where you were told to stay. ");
            }
        }
        Order o = ORDERS.get(mob.getUUID());
        if (o != null) {
            boolean theirs = o.player.equals(p.getUUID());
            switch (o.kind) {
                case FOLLOW -> sb.append(theirs ? "You are following " + n + " right now. " : "You are following someone else. ");
                case STAY -> sb.append("You were asked to stay right here, and you're waiting. ");
                case HOME -> sb.append("You are on your way back home. ");
                case ESCORT -> sb.append("It's dark and you're far from home, so you're sticking close to ").append(n)
                        .append(" and counting on them to keep you safe until morning. ");
                case GUIDE -> sb.append("You are ").append(o.who != null ? "taking " : "guiding ").append(theirs ? n : "someone")
                        .append(o.who != null ? " to meet " : " to ").append(o.place)
                        .append(" (").append(roughDistance(Math.sqrt(o.target.distSqr(mob.blockPosition()))))
                        .append(" left). ");
            }
        }
        int owed = Debts.owed(mob, p);
        if (owed > 0) {
            sb.append(n).append(" agreed to pay you ").append(owed).append(" emeralds for guiding them")
                    .append(Debts.isDue(mob) ? ", and hasn't paid yet: it's due now (they pay by handing you emeralds). "
                            : ", once you get there. ");
        }
        Deal d = deal(mob, p);
        if (d != null && d.action().equals("sell")) {
            sb.append("You agreed to sell ").append(n).append(" ").append(d.arg()).append(" for ").append(d.price())
                    .append(" emeralds; they have paid ").append(d.paid())
                    .append(" so far. You hand it over once they've paid (they pay by handing you emeralds). ");
        }
        if (d != null && d.action().equals("guide")) {
            String place = d.arg().contains("|") ? d.arg().substring(d.arg().indexOf('|') + 1) : "there";
            sb.append("You offered to guide ").append(n).append(" to ").append(place).append(" for ").append(d.price())
                    .append(" emeralds; they have paid ").append(d.paid()).append(" so far (they pay by handing you emeralds). ");
        }
        return sb.toString().trim();
    }

    // ---------------------------------------------------------------- ticking

    static void tick(MinecraftServer srv) {
        if (ORDERS.isEmpty() || srv.getTickCount() % 5 != 0) {
            return;
        }
        Iterator<Map.Entry<UUID, Order>> it = ORDERS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Order> en = it.next();
            Entity e = LifeState.find(srv, en.getKey());
            if (!(e instanceof Mob mob) || !mob.isAlive()) {
                it.remove();
                continue;
            }
            Order o = en.getValue();
            ServerPlayer p = srv.getPlayerList().getPlayer(o.player);
            try {
                tickOne((ServerLevel) mob.level(), mob, o, p);
            } catch (Exception ex) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] Order failed for {}: {}", mob.getName().getString(), ex.toString());
                it.remove();
            }
        }
    }

    private static void tickOne(ServerLevel level, Mob mob, Order o, ServerPlayer p) {
        long now = level.getGameTime();
        boolean playerHere = p != null && p.level() == level && p.isAlive();
        double dp = playerHere ? mob.distanceTo(p) : Double.MAX_VALUE;
        if (mob.isSleeping()) {
            mob.stopSleeping();
        }
        if (mob.hurtTime > 0 && o.kind != Kind.HOME) {
            return; // let them flinch / panic
        }
        int regard = p != null ? Regard.get(mob, p) : 0;
        switch (o.kind) {
            case FOLLOW -> {
                if (!playerHere || dp > 48) {
                    if (o.lostSince < 0) {
                        o.lostSince = now;
                    }
                    stop(mob);
                    if (now - o.lostSince > 20 * 30) {
                        goHome(mob, o, "follow_lost", "", p);
                    }
                    return;
                }
                o.lostSince = -1;
                BlockPos home = home(mob);
                if (LifeState.night(level) && regard < LifeSettings.get().nightRegard && now - o.started > 1200) {
                    if (home != null && Math.sqrt(home.distSqr(mob.blockPosition())) > 64) {
                        escort(mob, o, "escort_start", "", p);
                    } else {
                        goHome(mob, o, "follow_night", "", p);
                    }
                    return;
                }
                if (home != null && regard < 30 && Math.sqrt(home.distSqr(mob.blockPosition()))
                        > LifeSettings.get().followMaxBlocksFromHome) {
                    goHome(mob, o, "follow_far", "", p);
                    return;
                }
                if (dp > 3.5) {
                    walkTo(mob, p, dp > 10 ? 0.85f : 0.6f);
                } else {
                    stop(mob);
                }
                look(mob, p);
            }
            case STAY -> {
                if (now > o.until || (LifeState.night(level) && regard < LifeSettings.get().nightRegard
                        && now - o.started > 200)) {
                    goHome(mob, o, now > o.until ? null : "stay_night", "", p);
                    return;
                }
                if (Math.sqrt(o.target.distSqr(mob.blockPosition())) > 2) {
                    walk(mob, o.target, 0.6f);
                } else {
                    stop(mob);
                    if (playerHere && dp < 12) {
                        look(mob, p);
                    }
                }
            }
            case HOME -> {
                double d = horizontal(mob, o.target);
                if (d < 3) {
                    ORDERS.remove(mob.getUUID());
                    stop(mob);
                    return;
                }
                if (d < o.best - 1) {
                    o.best = d;
                    o.lastProgress = now;
                }
                if (now - o.lastProgress > 20 * 20 && (!playerHere || dp > 40)) {
                    // they find their way somehow when nobody's watching
                    mob.teleportTo(o.target.getX() + 0.5, o.target.getY() + 0.6, o.target.getZ() + 0.5);
                    ORDERS.remove(mob.getUUID());
                    stop(mob);
                    return;
                }
                walk(mob, d <= 20 ? o.target : hop(level, mob, o.target, 20, now - o.lastProgress > 100), 0.65f);
            }
            case ESCORT -> {
                if (!playerHere || dp > 40) {
                    if (o.lostSince < 0) {
                        o.lostSince = now;
                    }
                    stop(mob);
                    if (now - o.lostSince > 20 * 30) {
                        if (p != null) {
                            Regard.adjustPersonal(mob, p, -15);
                        } else {
                            Regard.set(mob, o.player, Regard.own(mob, o.player) - 15);
                        }
                        goHome(mob, o, "escort_abandoned", "", p);
                    }
                    return;
                }
                o.lostSince = -1;
                if (!LifeState.night(level)) {
                    Regard.adjustPersonal(mob, p, 5);
                    goHome(mob, o, "escort_done", "", p);
                    return;
                }
                if (dp > 2.5) {
                    walkTo(mob, p, dp > 8 ? 0.85f : 0.6f);
                } else {
                    stop(mob);
                }
                look(mob, p);
            }
            case GUIDE -> {
                if (!playerHere || dp > 64) {
                    if (o.lostSince < 0) {
                        o.lostSince = now;
                    }
                    stop(mob);
                    if (now - o.lostSince > 20 * 45) {
                        goHome(mob, o, "guide_lost", o.place, p);
                    }
                    return;
                }
                o.lostSince = -1;
                if (o.who != null) {
                    Entity t = level.getEntity(o.who);
                    if (!(t instanceof Mob tm) || !tm.isAlive()) {
                        goHome(mob, o, "intro_lost", o.place, p);
                        return;
                    }
                    o.target = tm.blockPosition();
                    double dt = mob.distanceTo(tm);
                    if (dt < 16) {
                        Holds.hold(level.getServer(), tm.getUUID(), mob.getUUID(), 60);
                    }
                    if (dt < 4 && dp < 10) {
                        ORDERS.remove(mob.getUUID());
                        stop(mob);
                        introduce(mob, tm, p);
                        return;
                    }
                }
                double d = horizontal(mob, o.target);
                if (d < 12 && o.who == null) {
                    Debts.makeDue(mob);
                    String detail = o.place + "|" + Debts.owed(mob, p);
                    if (LifeState.night(level)) {
                        escort(mob, o, "guide_arrived_night", detail, p);
                        return;
                    }
                    ORDERS.remove(mob.getUUID());
                    stop(mob);
                    VillagesRebuiltApi.fire(mob, p, "guide_arrived", detail);
                    Order wait = new Order();
                    wait.kind = Kind.STAY;
                    wait.player = o.player;
                    wait.target = mob.blockPosition();
                    wait.started = now;
                    wait.until = now + 20 * 60;
                    ORDERS.put(mob.getUUID(), wait);
                    return;
                }
                if (dp > 14) {
                    stop(mob);
                    look(mob, p);
                    o.lastProgress = now; // waiting for the traveler doesn't count as stuck
                    return;
                }
                if (d < o.best - 1.5) {
                    o.best = d;
                    o.lastProgress = now;
                }
                if (now - o.lastProgress > 20 * 15) {
                    if (LifeState.night(level)) {
                        Debts.makeDue(mob);
                        escort(mob, o, "guide_stuck_night", o.place, p);
                        return;
                    }
                    goHome(mob, o, "guide_stuck", roughDistance(d) + " " + compass(o.target.getX() - mob.getX(),
                            o.target.getZ() - mob.getZ()) + "|" + o.place, p);
                    return;
                }
                walk(mob, hop(level, mob, o.target, 16, now - o.lastProgress > 100), 0.7f);
            }
        }
    }

    private static void escort(Mob mob, Order o, String event, String detail, Player p) {
        ORDERS.remove(mob.getUUID());
        stop(mob);
        Order e = new Order();
        e.kind = Kind.ESCORT;
        e.player = o.player;
        e.started = mob.level().getGameTime();
        e.lastProgress = e.started;
        ORDERS.put(mob.getUUID(), e);
        VillagesRebuiltApi.fire(mob, p, event, detail);
    }

    private static void goHome(Mob mob, Order o, String event, String detail, Player p) {
        if (o.kind == Kind.GUIDE) {
            Debts.makeDue(mob);
        }
        ORDERS.remove(mob.getUUID());
        stop(mob);
        if (event != null) {
            VillagesRebuiltApi.fire(mob, p, event, detail);
        }
        BlockPos h = home(mob);
        if (h != null && h.distSqr(mob.blockPosition()) > 16) {
            Order g = new Order();
            g.kind = Kind.HOME;
            g.player = o.player;
            g.target = h;
            g.started = mob.level().getGameTime();
            g.lastProgress = g.started;
            ORDERS.put(mob.getUUID(), g);
        }
    }

    // ---------------------------------------------------------------- movement

    private static void walk(Mob mob, BlockPos pos, float speed) {
        if (pos == null) {
            return;
        }
        if (mob instanceof Villager v) {
            v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(pos, speed, 1));
            v.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new BlockPosTracker(pos.above()));
        } else {
            mob.getNavigation().moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, speed * 1.4);
        }
    }

    private static void walkTo(Mob mob, Entity target, float speed) {
        if (mob instanceof Villager v) {
            v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(target, speed, 2));
        } else {
            mob.getNavigation().moveTo(target, speed * 1.4);
        }
    }

    private static void look(Mob mob, Entity target) {
        mob.getLookControl().setLookAt(target, 30f, 30f);
        if (mob instanceof Villager v) {
            v.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new EntityTracker(target, true));
        }
    }

    static void stop(Mob mob) {
        if (mob instanceof Villager v) {
            v.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
        }
        mob.getNavigation().stop();
    }

    /** A point up to {@code len} blocks toward {@code target}, on the ground, avoiding water when it can. */
    private static BlockPos hop(ServerLevel level, Mob mob, BlockPos target, int len, boolean wiggle) {
        double dx = target.getX() - mob.getX(), dz = target.getZ() - mob.getZ();
        double d = Math.sqrt(dx * dx + dz * dz);
        if (d <= len) {
            BlockPos s = surface(level, target.getX(), target.getZ());
            return s != null ? s : target;
        }
        double base = Math.atan2(dz, dx);
        int[] angles = wiggle ? new int[]{40, -40, 70, -70, 0} : new int[]{0, 20, -20, 45, -45};
        BlockPos fallback = null;
        for (int a : angles) {
            double ang = base + Math.toRadians(a + (wiggle ? mob.getRandom().nextInt(21) - 10 : 0));
            int x = (int) Math.floor(mob.getX() + Math.cos(ang) * len);
            int z = (int) Math.floor(mob.getZ() + Math.sin(ang) * len);
            BlockPos s = surface(level, x, z);
            if (s == null) {
                continue;
            }
            if (fallback == null) {
                fallback = s;
            }
            if (!level.getFluidState(s).is(FluidTags.WATER) && !level.getFluidState(s.below()).is(FluidTags.WATER)) {
                return s;
            }
        }
        return fallback;
    }

    private static BlockPos surface(ServerLevel level, int x, int z) {
        BlockPos p = new BlockPos(x, 0, z);
        if (!level.isLoaded(p)) {
            return null;
        }
        return new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
    }

    private static double horizontal(Mob mob, BlockPos t) {
        double dx = t.getX() + 0.5 - mob.getX(), dz = t.getZ() + 0.5 - mob.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** Where "home" is: their bed, else the village meeting point, else their workstation, else where we met. */
    static BlockPos home(Mob mob) {
        if (mob instanceof Villager v) {
            for (var mem : new MemoryModuleType[]{MemoryModuleType.HOME, MemoryModuleType.MEETING_POINT,
                    MemoryModuleType.JOB_SITE}) {
                @SuppressWarnings("unchecked")
                Optional<GlobalPos> g = v.getBrain().getMemory((MemoryModuleType<GlobalPos>) mem);
                if (g.isPresent() && g.get().dimension() == v.level().dimension()) {
                    return g.get().pos();
                }
            }
        }
        var t = mob.getPersistentData();
        if (t.contains(ORIGIN)) {
            long l = t.getLong(ORIGIN);
            return BlockPos.of(l);
        }
        return null;
    }

    private static void rememberOrigin(Mob mob) {
        var t = mob.getPersistentData();
        if (!t.contains(ORIGIN)) {
            t.putLong(ORIGIN, mob.blockPosition().asLong());
        }
    }

    static String compass(double dx, double dz) {
        double ang = Math.toDegrees(Math.atan2(dx, -dz));
        String[] n = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};
        return n[(int) Math.floorMod(Math.round(ang / 45.0), 8)];
    }

    static String roughDistance(double d) {
        if (d < 30) {
            return "about " + Math.max(5, (int) (Math.round(d / 5.0) * 5)) + " blocks";
        }
        if (d < 200) {
            return "about " + (int) (Math.round(d / 10.0) * 10) + " blocks";
        }
        return "about " + (int) (Math.round(d / 50.0) * 50) + " blocks";
    }
}
