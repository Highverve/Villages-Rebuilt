package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;

/**
 * Village gatherings at the bell, at midday: Founders' Day and Remembrance Day (from the moon {@link Calendar}),
 * weddings when two villagers pair up, and funerals when someone dies. Villagers gather and talk about them, and remember whether you came.
 */
final class Events {
    private static final Random RNG = new Random();
    private static final long START = 6000, END = 8000;

    static final class VEvent {
        String kind; // founders, remembrance, wedding, funeral (festival: old saves)
        String dim;
        int x, y, z;
        String place;
        String who = "";
        long day;
        boolean done, toldBefore, toldStart, storyTold;
        /** Founders' Day: how many of the story's three parts the Elder has told. */
        int storyParts;
        List<String> attended = new ArrayList<>();
        List<String> treated = new ArrayList<>();
        Map<String, Integer> presence = new HashMap<>();
    }

    private Events() {
    }

    private static List<VEvent> all() {
        return LifeState.data.events;
    }

    private static String label(VEvent e) {
        return switch (e.kind) {
            case "wedding" -> "wedding of " + e.who;
            case "funeral" -> "funeral for " + e.who;
            case "founders" -> "Founders' Day celebration";
            case "remembrance" -> "Remembrance Day gathering";
            case "victory" -> "victory feast";
            default -> "harvest festival";
        };
    }

    /** Weddings and funerals coming up here: {day, what}. */
    static List<Object[]> upcoming(ServerLevel level, BlockPos bell) {
        List<Object[]> out = new ArrayList<>();
        String dim = level.dimension().location().toString();
        for (VEvent e : all()) {
            if (e.dim.equals(dim) && bell.distSqr(new BlockPos(e.x, e.y, e.z)) < 16 && !e.done
                    && (e.kind.equals("wedding") || e.kind.equals("funeral") || e.kind.equals("victory"))) {
                String l = label(e);
                out.add(new Object[] {e.day, Character.toUpperCase(l.charAt(0)) + l.substring(1)});
            }
        }
        return out;
    }

    private static VEvent at(ServerLevel level, BlockPos bell) {
        String dim = level.dimension().location().toString();
        for (VEvent e : all()) {
            if (e.dim.equals(dim) && bell.distSqr(new BlockPos(e.x, e.y, e.z)) < 16 && !e.done) {
                return e;
            }
        }
        return null;
    }

    private static VEvent schedule(ServerLevel level, BlockPos bell, String kind, String who, long day) {
        if (!LifeSettings.get().events) {
            return null;
        }
        VEvent cur = at(level, bell);
        if (cur != null && !kind.equals("funeral")) {
            return null; // one thing at a time (a funeral takes precedence)
        }
        if (cur != null) {
            all().remove(cur);
        }
        VEvent e = new VEvent();
        e.kind = kind;
        e.dim = level.dimension().location().toString();
        e.x = bell.getX();
        e.y = bell.getY();
        e.z = bell.getZ();
        e.place = Standing.placeName(level, bell);
        e.who = who;
        e.day = day;
        all().add(e);
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] Scheduled the {} at {} for day {}", label(e), e.place, day);
        return e;
    }

    /** A calendar gathering (founders, remembrance) on the given day, unless already planned. */
    static void calendar(ServerLevel level, BlockPos bell, String kind, long day) {
        String dim = level.dimension().location().toString();
        for (VEvent e : all()) {
            if (e.dim.equals(dim) && bell.distSqr(new BlockPos(e.x, e.y, e.z)) < 16 && e.kind.equals(kind) && e.day == day) {
                return;
            }
        }
        VEvent cur = at(level, bell);
        if (cur != null && cur.day < day && cur.kind.equals(kind)) {
            return;
        }
        schedule(level, bell, kind, "", day);
    }

    private static boolean sad(VEvent e) {
        return e.kind.equals("funeral") || e.kind.equals("remembrance");
    }

    /**
     * The first day from {@code day} free of the calendar's own gatherings (Trial Day at the jail, Founders' and
     * Remembrance Day at the bell): a wedding or funeral then would leave one of them empty.
     */
    static long freeDay(long day) {
        while (Calendar.TRIAL.equals(Calendar.kind(day)) || Calendar.FOUNDERS.equals(Calendar.kind(day))
                || Calendar.REMEMBRANCE.equals(Calendar.kind(day))) {
            day++;
        }
        return day;
    }

    /** A raid seen off: a feast at the bell the next free day (unless there's a funeral to hold first). */
    static void victory(ServerLevel level, BlockPos bell, String hero) {
        long day = freeDay(level.getDayTime() / 24000L + 1);
        VEvent cur = at(level, bell);
        if (cur != null && cur.kind.equals("victory")) {
            if (!java.util.Arrays.asList(cur.who.split(", ")).contains(hero)) {
                cur.who = cur.who.isEmpty() ? hero : cur.who + ", " + hero;
                LifeState.save();
            }
            return;
        }
        schedule(level, bell, "victory", hero, day);
    }

    static void wedding(ServerLevel level, Mob a, Mob b) {
        BlockPos bell = Crimes.bell(level, a.blockPosition(), 64);
        if (bell != null) {
            schedule(level, bell, "wedding", a.getName().getString() + " and " + b.getName().getString(),
                    freeDay(level.getDayTime() / 24000L + 1 + RNG.nextInt(2)));
        }
    }

    static void onDeath(LivingDeathEvent e) {
        if (!(e.getEntity() instanceof net.minecraft.world.entity.Mob v) || !(v.level() instanceof ServerLevel level)) {
            return;
        }
        // villagers, guards with a name (most were villagers once), and villagers turned zombie: mourned the same
        if (!(v instanceof Villager) && !(GuardCompat.isGuard(v) && v.hasCustomName()) && !Zombies.former(v)) {
            return;
        }
        if (v instanceof Villager villager) {
            Elder.onDeath(villager, level);
        } else if (Zombies.former(v) && Zombies.was(v) != null) {
            Elder.onDeath(Zombies.was(v), v.getName().getString(), level);
        }
        BlockPos bell = Crimes.bell(level, v.blockPosition(), 64);
        if (bell != null) {
            String name = v.getName().getString();
            long day = freeDay(level.getDayTime() / 24000L + 1);
            VEvent cur = at(level, bell);
            if (cur != null && cur.kind.equals("funeral") && cur.day == day) {
                // died the same day or night: one funeral for them all
                if (!java.util.Arrays.asList(cur.who.split(", ")).contains(name)) {
                    cur.who = cur.who.isEmpty() ? name : cur.who + ", " + name;
                    LifeState.save();
                }
            } else {
                schedule(level, bell, "funeral", name, day);
            }
            Calendar.recordDeath(level, bell, v.getName().getString());
        }
    }

    /** Someone mourned is back (cured): their funeral to come is called off, and they're off the memorial. */
    static void notDead(ServerLevel level, String name) {
        String dim = level.dimension().location().toString();
        for (VEvent e : all()) {
            if (e.done || !e.kind.equals("funeral") || !e.dim.equals(dim)) {
                continue;
            }
            List<String> who = new ArrayList<>(java.util.Arrays.asList(e.who.split(", ")));
            if (who.remove(name)) {
                e.who = String.join(", ", who);
                e.done = who.isEmpty();
            }
        }
        if (LifeState.data.memorial != null) {
            long day = level.getDayTime() / 24000L;
            LifeState.data.memorial.removeIf(m -> m.dim.equals(dim) && m.name.equals(name) && day - m.day <= 5);
        }
    }

    /** What the client side may read (another thread): the gatherings going on right now. */
    private static volatile List<Gathering> SNAP = List.of();

    /** Is a gathering going on near here (within 32 blocks of its bell)? */
    static boolean gatheringNear(String dim, double x, double y, double z) {
        for (Gathering g : SNAP) {
            if (g.level().dimension().location().toString().equals(dim) && g.bell().distToCenterSqr(x, y, z) < 32 * 32) {
                return true;
            }
        }
        return false;
    }

    private record Gathering(ServerLevel level, BlockPos bell, List<java.util.UUID> folk, String kind) {
    }

    private static final List<Gathering> NOW = new ArrayList<>();

    /** A gathering under way at this bell right now (village work waits for it). */
    static boolean gathering(ServerLevel level, BlockPos bell) {
        for (Gathering g : NOW) {
            if (g.level() == level && g.bell().distSqr(bell) < 16) {
                return true;
            }
        }
        return false;
    }

    /**
     * Every tick: villagers at a gathering stay at it. Their own schedule (going to work, wandering off) keeps
     * picking somewhere else to walk; any such walk is turned back toward the bell, so they don't pace.
     */
    static void hold(MinecraftServer srv) {
        if (NOW.isEmpty() || srv.getTickCount() % 2 != 0) {
            return;
        }
        for (Gathering g : NOW) {
            // at a funeral or a wedding the guests stand still, facing the bell, instead of milling about
            boolean still = g.kind().equals("funeral") || g.kind().equals("wedding");
            for (java.util.UUID id : g.folk()) {
                if (!(g.level().getEntity(id) instanceof Villager v) || !v.isAlive() || v.isSleeping() || v.isBaby()
                        || Stuck.helpedLately(g.level(), id)) {
                    continue; // (the way to the bell just led one onto a perch: they're excused for a while)
                }
                if (still && v.blockPosition().distSqr(g.bell()) <= 36 && !Social.busy(v)) {
                    v.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                    v.getNavigation().stop();
                    v.getBrain().setMemory(MemoryModuleType.LOOK_TARGET,
                            new net.minecraft.world.entity.ai.behavior.BlockPosTracker(g.bell()));
                    continue;
                }
                var walk = v.getBrain().getMemory(MemoryModuleType.WALK_TARGET);
                if (walk.isPresent() && walk.get().getTarget().currentBlockPosition().distSqr(g.bell()) > 7 * 7) {
                    v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(g.bell(), 0.5f, 4));
                }
            }
        }
    }

    static void tick(MinecraftServer srv) {
        if (!LifeSettings.get().events || srv.getTickCount() % 20 != 0) {
            return;
        }
        all().removeIf(e -> {
            ServerLevel l = level(srv, e.dim);
            return l == null || l.getDayTime() / 24000L > e.day + 3;
        });
        NOW.clear();
        SNAP = List.of();
        for (VEvent e : all()) {
            ServerLevel level = level(srv, e.dim);
            if (level == null || e.done) {
                continue;
            }
            long t = level.getDayTime(), day = t / 24000L, tod = t % 24000L;
            BlockPos bell = new BlockPos(e.x, e.y, e.z);
            List<ServerPlayer> near = level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(96, 48, 96));
            boolean funeral = e.kind.equals("funeral"); // told at dawn, once everyone lost that night is known
            if (!e.toldBefore && (!funeral && day == e.day - 1 || day == e.day && tod < START) && !near.isEmpty()) {
                e.toldBefore = true;
                for (ServerPlayer p : near) {
                    p.sendSystemMessage(Msg.of((funeral ? "At midday" : day < e.day ? "Tomorrow at midday"
                            : "Today at midday")
                            + ", " + e.place + " holds the " + Msg.g(label(e)) + " at the village bell."));
                }
            }
            if (day > e.day || day == e.day && tod >= END) {
                e.done = true;
                LifeState.save();
                continue;
            }
            if (day != e.day || tod < START) {
                continue;
            }
            if (!e.toldStart) {
                e.toldStart = true;
                for (ServerPlayer p : near) {
                    p.sendSystemMessage(Msg.of("**The " + Msg.g(label(e)) + " has begun**" + " at the bell of " + e.place + "."));
                }
            }
            List<Villager> folk = level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(64, 24, 64),
                    Membership.mine(level, bell, v -> v.isAlive() && !v.isSleeping() && !Orders.has(v.getUUID()) && !Kids.active(v.getUUID())));
            boolean founders = e.kind.equals("founders") || e.kind.equals("victory"); // the children play at both
            NOW.add(new Gathering(level, bell, folk.stream().map(Villager::getUUID).toList(), e.kind));
            SNAP = List.copyOf(NOW);
            for (Villager v : folk) {
                if (founders && v.isBaby()) {
                    // the children play games around the square
                    if (RNG.nextInt(3) == 0) {
                        v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(
                                bell.offset(RNG.nextInt(13) - 6, 0, RNG.nextInt(13) - 6), 0.6f, 1));
                    }
                    if (RNG.nextInt(6) == 0) {
                        level.sendParticles(ParticleTypes.HAPPY_VILLAGER, v.getX(), v.getEyeY() + 0.3, v.getZ(), 2,
                                0.2, 0.2, 0.2, 0);
                    }
                    continue;
                }
                if (v.blockPosition().distSqr(bell) > 36 && !Stuck.helpedLately(level, v.getUUID())) {
                    v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(bell, 0.5f, 4));
                }
            }
            if (!folk.isEmpty() && RNG.nextInt(2) == 0) {
                Villager v = folk.get(RNG.nextInt(folk.size()));
                if (v.blockPosition().distSqr(bell) < 64) {
                    if (sad(e)) {
                        level.sendParticles(ParticleTypes.SOUL, v.getX(), v.getEyeY() + 0.4, v.getZ(), 1, 0.2, 0.1, 0.2, 0.01);
                    } else {
                        v.playSound(SoundEvents.VILLAGER_CELEBRATE, 0.8f, 1f);
                        level.sendParticles(e.kind.equals("wedding") ? ParticleTypes.HEART : ParticleTypes.HAPPY_VILLAGER,
                                v.getX(), v.getEyeY() + 0.4, v.getZ(), 3, 0.3, 0.2, 0.3, 0);
                    }
                }
            }
            if (e.kind.equals("founders")) {
                foundersDay(level, e, bell, tod);
            } else if (e.kind.equals("victory")) {
                if (LifeSettings.get().fireworks && RNG.nextInt(5) == 0) {
                    Calendar.firework(level, bell); // (confetti with it, with Supplementaries)
                }
                treats(level, e, bell);
            }
            for (ServerPlayer p : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(20, 10, 20))) {
                String id = p.getUUID().toString();
                if (e.attended.contains(id)) {
                    continue;
                }
                int ticks = e.presence.merge(id, 20, Integer::sum);
                if (ticks >= 600) {
                    e.attended.add(id);
                    int gain = sad(e) ? 2 : 1;
                    Mob thanker = null;
                    for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(64, 24, 64), Membership.mine(level, bell, Villager::isAlive))) {
                        Regard.adjust(v, p, gain);
                        if (thanker == null || v.distanceToSqr(p) < thanker.distanceToSqr(p)) {
                            thanker = v;
                        }
                    }
                    p.displayClientMessage(Msg.of("The village is glad you came."), true);
                    if (thanker != null) {
                        VillagesRebuiltApi.fire(thanker, p, "event_attended", label(e));
                    }
                    LifeState.save();
                }
            }
        }
    }

    private static final ItemStack[] TREATS = {new ItemStack(Items.COOKIE, 3), new ItemStack(Items.PUMPKIN_PIE),
            new ItemStack(Items.CAKE), new ItemStack(Items.HONEY_BOTTLE), new ItemStack(Items.GLOW_BERRIES, 4),
            new ItemStack(Items.GOLDEN_CARROT)};

    /** Founders' Day: the elder tells the founding story, and every guest gets a treat. */
    private static void foundersDay(ServerLevel level, VEvent e, BlockPos bell, long tod) {
        if (e.treated == null) {
            e.treated = new ArrayList<>();
        }
        // the story in three parts, a little apart, told while someone's there to hear it
        if (!e.storyTold && tod >= START + 600 + e.storyParts * 300L) {
            Mob elder = Elder.elder(level, bell);
            ServerPlayer listener = null;
            for (ServerPlayer p : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(24, 10, 24))) {
                if (listener == null || p.distanceToSqr(bell.getCenter()) < listener.distanceToSqr(bell.getCenter())) {
                    listener = p;
                }
            }
            if (elder != null && listener != null && elder.blockPosition().distSqr(bell) < 100) {
                e.storyParts++;
                e.storyTold = e.storyParts >= 3;
                elder.playSound(SoundEvents.VILLAGER_AMBIENT, 1f, 0.8f);
                VillagesRebuiltApi.fire(elder, listener, e.storyParts == 1 ? "founders_story"
                        : e.storyParts == 2 ? "founders_story_2" : "founders_story_3", Calendar.founding(level, bell));
                LifeState.save();
                VillagesRebuilt.LOG.info("[villages_rebuilt] Founders' Day: {} told the founding story", elder.getName().getString());
            } else if (elder == null && tod >= END - 600) {
                e.storyTold = true; // nobody old enough around to tell it
            }
        }
        treats(level, e, bell);
    }

    /** Every guest who's stayed a little gets a treat from the villager nearest them. */
    private static void treats(ServerLevel level, VEvent e, BlockPos bell) {
        if (e.treated == null) {
            e.treated = new ArrayList<>();
        }
        for (ServerPlayer p : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(20, 10, 20))) {
            String id = p.getUUID().toString();
            if (e.treated.contains(id) || e.presence.getOrDefault(id, 0) < 200) {
                continue;
            }
            Villager giver = null;
            for (Villager v : level.getEntitiesOfClass(Villager.class, p.getBoundingBox().inflate(8, 4, 8),
                    v -> v.isAlive() && !v.isBaby() && !v.isSleeping() && !Regard.hostile(v, p))) {
                if (giver == null || v.distanceToSqr(p) < giver.distanceToSqr(p)) {
                    giver = v;
                }
            }
            if (giver == null) {
                continue;
            }
            e.treated.add(id);
            ItemStack treat = TREATS[RNG.nextInt(TREATS.length)].copy();
            BehaviorUtils.throwItem(giver, treat, p.position());
            VillagesRebuiltApi.fire(giver, p, "treat", (treat.getCount() > 1 ? treat.getCount() + " " : "a ")
                    + treat.getHoverName().getString());
            LifeState.save();
        }
    }

    private static boolean recent(ServerLevel level, BlockPos bell) {
        String dim = level.dimension().location().toString();
        long day = level.getDayTime() / 24000L;
        for (VEvent e : all()) {
            if (e.dim.equals(dim) && bell.distSqr(new BlockPos(e.x, e.y, e.z)) < 16 && day - e.day < 5) {
                return true;
            }
        }
        return false;
    }

    private static ServerLevel level(MinecraftServer srv, String dim) {
        for (ServerLevel l : srv.getAllLevels()) {
            if (l.dimension().location().toString().equals(dim)) {
                return l;
            }
        }
        return null;
    }

    /** The gathering under way at this bell right now, as {kind, who}, or null. */
    static String[] now(ServerLevel level, BlockPos bell) {
        String dim = level.dimension().location().toString();
        long t = level.getDayTime(), day = t / 24000L, tod = t % 24000L;
        if (tod < START || tod >= END) {
            return null;
        }
        for (VEvent e : all()) {
            if (!e.done && e.day == day && e.dim.equals(dim) && bell.distSqr(new BlockPos(e.x, e.y, e.z)) < 16) {
                return new String[] {e.kind, e.who};
            }
        }
        return null;
    }

    /** A gathering at this bell today (the midday meal makes way for it). */
    static boolean busyToday(ServerLevel level, BlockPos bell) {
        String dim = level.dimension().location().toString();
        long day = level.getDayTime() / 24000L;
        for (VEvent e : all()) {
            if (e.dim.equals(dim) && e.day == day && bell.distSqr(new BlockPos(e.x, e.y, e.z)) < 16) {
                return true;
            }
        }
        return false;
    }

    /** Bell tooltip: a wedding or funeral today or tomorrow (calendar gatherings show through the calendar line). */
    static String jade(ServerLevel level, BlockPos bell) {
        if (!LifeSettings.get().events) {
            return null;
        }
        VEvent e = at(level, bell);
        if (e == null || !(e.kind.equals("wedding") || e.kind.equals("funeral"))) {
            return null;
        }
        long day = level.getDayTime() / 24000L;
        String l = label(e);
        l = Character.toUpperCase(l.charAt(0)) + l.substring(1);
        return (e.day > day ? "Tomorrow: " : "Today: ") + l;
    }

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().events || !(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        String dim = level.dimension().location().toString();
        long t = level.getDayTime(), day = t / 24000L, tod = t % 24000L;
        List<String> out = new ArrayList<>();
        String n = p.getName().getString();
        for (VEvent e : all()) {
            if (!e.dim.equals(dim) || mob.blockPosition().distSqr(new BlockPos(e.x, e.y, e.z)) > 72 * 72) {
                continue;
            }
            String what = label(e);
            boolean sad = sad(e);
            if (!e.done && (day < e.day || tod < START)) {
                out.add((day < e.day ? "Tomorrow" : "Today") + " at midday the village holds the " + what
                        + " at the bell" + (sad ? "; you're grieving." : "; you're looking forward to it.")
                        + " You might invite " + n + ".");
            } else if (!e.done) {
                out.add("The " + what + " is happening right now at the village bell.");
            } else if (day - e.day <= 2) {
                out.add(e.attended.contains(p.getUUID().toString())
                        ? n + " came to the " + what + (day == e.day ? " today" : " recently") + ", which meant a lot to you."
                        : n + " wasn't at the " + what + (day == e.day ? " today." : " recently."));
            }
        }
        return String.join(" ", out);
    }
}
