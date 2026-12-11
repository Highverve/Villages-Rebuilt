package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.level.BlockEvent;

/**
 * Community service: a guard lets a player work off a fine with a task the village can count. Deliveries to a
 * villager, harvesting and replanting the fields, lighting dark spots, or clearing out monsters. Each finished task
 * takes a few emeralds off the fine (or half a day off a banishment), and settles the village's grudge.
 */
final class Service {
    static final class Task {
        String player, dim, kind, item = "", target = "", targetName = "";
        int bx, by, bz, need, done;
        long assigned;
    }

    private static final Object[][] GOODS = {{Items.WHEAT, 16}, {Items.BREAD, 6}, {Items.COAL, 8}, {Items.CARROT, 12},
            {Items.PUMPKIN, 4}, {Items.OAK_LOG, 16}, {Items.IRON_INGOT, 3}, {Items.PAPER, 12}, {Items.LEATHER, 4}};

    private Service() {
    }

    private static Task of(Player p) {
        return LifeState.data.service.get(p.getUUID().toString());
    }

    static boolean farming(Player p) {
        Task t = of(p);
        return t != null && t.kind.equals("farm");
    }

    /** The task this guard would hand out today (the same all day, so what it says is what it assigns). */
    private static Task pick(ServerLevel level, BlockPos bell, Player p) {
        long day = level.getDayTime() / 24000L;
        Random r = new Random(p.getUUID().getLeastSignificantBits() ^ day * 31 ^ bell.asLong());
        Task t = new Task();
        t.player = p.getUUID().toString();
        t.dim = level.dimension().location().toString();
        t.bx = bell.getX();
        t.by = bell.getY();
        t.bz = bell.getZ();
        List<String> kinds = new ArrayList<>(List.of("deliver", "farm", LifeState.night(level) ? "patrol" : "light"));
        List<Villager> folk = level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(48, 16, 48),
                Membership.mine(level, bell, v -> v.isAlive() && !v.isBaby()));
        folk.sort(Comparator.comparing(Entity::getUUID));
        if (folk.isEmpty()) {
            kinds.remove("deliver");
        }
        t.kind = kinds.get(r.nextInt(kinds.size()));
        switch (t.kind) {
            case "deliver" -> {
                Object[] g = GOODS[r.nextInt(GOODS.length)];
                t.item = BuiltInRegistries.ITEM.getKey((Item) g[0]).toString();
                t.need = (int) g[1];
                Villager v = folk.get(r.nextInt(folk.size()));
                t.target = v.getUUID().toString();
                t.targetName = v.getName().getString();
            }
            case "farm" -> t.need = 12;
            case "light" -> t.need = 8;
            default -> t.need = 5;
        }
        return t;
    }

    static String describe(Task t) {
        return switch (t.kind) {
            case "deliver" -> "bring " + t.need + " " + new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(t.item)))
                    .getHoverName().getString() + " to " + t.targetName + " (sneak and hand it over)";
            case "farm" -> "harvest and replant " + t.need + " crops in the village fields";
            case "light" -> "light up " + t.need + " dark spots around the village with torches or lanterns";
            default -> "kill " + t.need + " monsters in or around the village";
        };
    }

    /** The player's task as the guard says it, in the talk box ("Bring 3 Iron Ingot to Marylin..."), or null. */
    static String spoken(Player p) {
        Task t = of(p);
        if (t == null) {
            return null;
        }
        return switch (t.kind) {
            case "deliver" -> "Bring " + t.need + " " + new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(t.item)))
                    .getHoverName().getString() + " to " + t.targetName + ". Hand it to them, and we're square.";
            case "farm" -> "Harvest and replant " + t.need + " crops in our fields. Then we're square.";
            case "light" -> "Light up " + t.need + " dark spots around the village. Torches or lanterns will do.";
            default -> "Kill " + t.need + " monsters in or around the village. That'll square it.";
        };
    }

    /** [SERVICE] from a guard: assign today's task. Null, or: nothing_owed, cannot. */
    static String assign(Mob guard, ServerPlayer p) {
        return assign(guard, p, true);
    }

    /** As above; {@code tell} false when the guard says it themselves (in the talk box). */
    static String assign(Mob guard, ServerPlayer p, boolean tell) {
        if (!LifeSettings.get().communityService || !GuardCompat.isGuard(guard)
                || !(guard.level() instanceof ServerLevel level)) {
            return "cannot";
        }
        BlockPos bell = Crimes.anchor(level, guard.blockPosition(), 96, p.getUUID(), false);
        LifeState.Crime c = Crimes.rec(level, bell, p.getUUID(), false);
        if ((c == null || c.fine <= 0 && !Crimes.banished(c, level.getGameTime()))
                && Repairs.owed(level, guard.blockPosition(), p) <= 0) {
            return "nothing_owed";
        }
        Task t = of(p);
        if (t == null) {
            t = pick(level, bell, p);
            t.assigned = level.getGameTime();
            LifeState.data.service.put(t.player, t);
            LifeState.save();
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} gave {} community service: {}", guard.getName().getString(),
                    p.getName().getString(), describe(t));
        }
        if (tell) {
            p.sendSystemMessage(Msg.of("[[Community service]]: " + describe(t) + "."));
        }
        return null;
    }

    private static void progress(ServerLevel level, ServerPlayer p, Task t, int n) {
        t.done = Math.min(t.need, t.done + n);
        p.displayClientMessage(Msg.of("Community service: [[" + t.done + "/" + t.need + "]]"), true);
        if (t.done >= t.need) {
            complete(level, p, t);
        }
        LifeState.save();
    }

    private static void complete(ServerLevel level, ServerPlayer p, Task t) {
        LifeState.data.service.remove(t.player);
        BlockPos bell = new BlockPos(t.bx, t.by, t.bz);
        LifeState.Crime c = Crimes.rec(level, bell, p.getUUID(), false);
        long now = level.getGameTime();
        String result = "";
        int value = LifeSettings.get().serviceValue, left = value;
        if (c != null && (c.fine > 0 || Crimes.banished(c, now))) {
            left = Math.max(0, value - c.fine);
            c.fine = Math.max(0, c.fine - value);
            if (Crimes.banished(c, now)) {
                c.banishedUntil -= 12000;
                if (c.banishedUntil <= now) {
                    c.banishedUntil = -1;
                    result = "banishment lifted";
                } else {
                    result = "banishment shortened";
                }
            }
            if (c.fine <= 0) {
                c.fine = 0;
                c.fineSince = -1;
                result = result.isEmpty() ? "fine cleared" : result + ", fine cleared";
            } else {
                result = (result.isEmpty() ? "" : result + ", ") + c.fine + " emeralds still owed";
            }
        }
        if (left > 0 && Repairs.owed(level, bell, p) > 0) {
            int still = Repairs.workOff(level, bell, p, left);
            String bill = still <= 0 ? "repair bill cleared" : still + " emeralds still owed on the repair bill";
            result = result.isEmpty() ? bill : result + ", " + bill;
        }
        for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(bell).inflate(64, 24, 64),
                m -> m.isAlive() && (m instanceof Villager || GuardCompat.isGuard(m)))) {
            Regard.grudge(m, p.getUUID(), false);
            Regard.adjust(m, p, 1);
        }
        p.playNotifySound(SoundEvents.PLAYER_LEVELUP, net.minecraft.sounds.SoundSource.PLAYERS, 0.6f, 1.2f);
        p.sendSystemMessage(Msg.of("[[Community service done]]: " + (result.isEmpty() ? "thank you" : result) + "."));
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} finished community service ({})", p.getName().getString(), result);
        Mob guard = null;
        for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(48),
                m -> m.isAlive() && GuardCompat.isGuard(m))) {
            if (guard == null || m.distanceToSqr(p) < guard.distanceToSqr(p)) {
                guard = m;
            }
        }
        if (guard != null) {
            VillagesRebuiltApi.fire(guard, p, "service_done", result);
        }
        LifeState.save();
    }

    private static boolean near(ServerLevel level, Task t, BlockPos pos) {
        return t.dim.equals(level.dimension().location().toString()) && pos.distSqr(new BlockPos(t.bx, t.by, t.bz)) < 80 * 80;
    }

    // ---- counting

    /** Handing over the goods (sneak + right-click the villager). True when taken. */
    static boolean deliver(Mob mob, ServerPlayer p, ItemStack held) {
        Task t = of(p);
        if (t == null && LifeSettings.get().communityService && mob.level() instanceof ServerLevel sl) {
            // a guard named today's task but never assigned it: bringing just that still counts
            BlockPos bell = Crimes.anchor(sl, mob.blockPosition(), 96, p.getUUID(), false);
            LifeState.Crime c = bell == null ? null : Crimes.rec(sl, bell, p.getUUID(), false);
            Task today = bell == null ? null : pick(sl, bell, p);
            if (today != null && today.kind.equals("deliver") && today.target.equals(mob.getUUID().toString())
                    && BuiltInRegistries.ITEM.getKey(held.getItem()).toString().equals(today.item)
                    && (c != null && c.fine > 0 || Repairs.owed(sl, mob.blockPosition(), p) > 0)) {
                today.assigned = sl.getGameTime();
                LifeState.data.service.put(today.player, today);
                LifeState.save();
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} brought today's community service unasked: {}",
                        p.getName().getString(), describe(today));
                t = today;
            }
        }
        if (t == null || !t.kind.equals("deliver") || !t.target.equals(mob.getUUID().toString())
                || !BuiltInRegistries.ITEM.getKey(held.getItem()).toString().equals(t.item)
                || !(mob.level() instanceof ServerLevel level)) {
            return false;
        }
        int use = Math.min(held.getCount(), t.need - t.done);
        held.shrink(use);
        mob.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
        progress(level, p, t, use);
        return true;
    }

    static void onReplant(ServerLevel level, BlockPos pos, ServerPlayer p) {
        Task t = of(p);
        if (t != null && t.kind.equals("farm") && near(level, t, pos)) {
            progress(level, p, t, 1);
        }
    }

    /** A light placed where there was none within 5 blocks. */
    static void onPlace(BlockEvent.EntityPlaceEvent e) {
        if (e.isCanceled() || !(e.getEntity() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)) {
            return;
        }
        Task t = of(p);
        BlockPos pos = e.getPos();
        if (t == null || !t.kind.equals("light") || !near(level, t, pos)
                || e.getPlacedBlock().getLightEmission(level, pos) < 10) {
            return;
        }
        for (BlockPos q : BlockPos.betweenClosed(pos.offset(-5, -3, -5), pos.offset(5, 3, 5))) {
            if (!q.equals(pos) && level.getBlockState(q).getLightEmission(level, q) >= 10) {
                return; // already lit
            }
        }
        progress(level, p, t, 1);
    }

    static void onKill(LivingDeathEvent e) {
        if (!(e.getEntity() instanceof Enemy) || !(e.getSource().getEntity() instanceof ServerPlayer p)
                || !(p.level() instanceof ServerLevel level)) {
            return;
        }
        Task t = of(p);
        if (t != null && t.kind.equals("patrol") && near(level, t, e.getEntity().blockPosition())) {
            progress(level, p, t, 1);
        }
    }

    /** Unfinished tasks lapse after two days. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 1200 != 0 || LifeState.data.service.isEmpty()) {
            return;
        }
        long now = srv.overworld().getGameTime();
        var it = LifeState.data.service.values().iterator();
        while (it.hasNext()) {
            Task t = it.next();
            if (now - t.assigned > 48000) {
                it.remove();
                ServerPlayer p = srv.getPlayerList().getPlayer(UUID.fromString(t.player));
                if (p != null) {
                    String where = null;
                    for (ServerLevel lv : srv.getAllLevels()) {
                        if (lv.dimension().location().toString().equals(t.dim)) {
                            where = Standing.placeName(lv, new net.minecraft.core.BlockPos(t.bx, t.by, t.bz));
                        }
                    }
                    p.sendSystemMessage(Msg.of("Your [[community service]]" + (where == null ? "" : " to " + Msg.g(where)) + " has lapsed."));
                }
                LifeState.save();
            }
        }
    }

    // ---- for the AI

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().communityService || !GuardCompat.isGuard(mob) || !(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        String n = p.getName().getString();
        Task t = of(p);
        if (t != null) {
            return n + " is doing community service for the village: " + describe(t) + " (" + t.done + " of " + t.need
                    + " so far). Finishing it takes " + LifeSettings.get().serviceValue + " emeralds off their fine.";
        }
        BlockPos bell = Crimes.anchor(level, mob.blockPosition(), 96, p.getUUID(), false);
        LifeState.Crime c = Crimes.rec(level, bell, p.getUUID(), false);
        int bill = Repairs.owed(level, mob.blockPosition(), p);
        boolean fined = c != null && (c.fine > 0 || Crimes.banished(c, level.getGameTime()));
        if (!fined && bill <= 0) {
            return "";
        }
        if (!fined) {
            return "If " + n + " can't or won't pay their repair bill (" + bill + " emeralds), or asks to work it off,"
                    + " you can offer community service: " + describe(pick(level, bell, p)) + ". It would take "
                    + LifeSettings.get().serviceValue + " emeralds off the bill. Only once they agree, add [SERVICE].";
        }
        int fine = c.fine;
        String jail = fine > 0 && LifeSettings.get().jails && Jails.cellFor(level, mob.blockPosition())
                ? " Or, if " + n + " would rather go to jail than pay, you can take them to a cell to serve their time: an hour"
                        + " for each emerald, " + fine + (fine == 1 ? " hour" : " hours") + ". Only once they ask or agree, add [JAIL]."
                : "";
        return "If " + n + " can't or won't pay, or asks to work it off, you can offer community service: "
                + describe(pick(level, bell, p)) + ". It would take " + LifeSettings.get().serviceValue
                + " emeralds off their fine" + (bill > 0 ? " (anything left over goes off their repair bill)" : "") + (Crimes.banished(c, level.getGameTime()) ? " and half a day off the banishment" : "")
                + ". Only once they agree, add [SERVICE]." + jail;
    }
}
