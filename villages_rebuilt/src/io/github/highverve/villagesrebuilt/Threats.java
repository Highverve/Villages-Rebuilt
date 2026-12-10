package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;

/**
 * Threats to a village: who died and what killed them, and which monsters keep coming (and from where: each is noted
 * once, where it was first seen near the village). Deaths over the last five days make the village dangerous: work
 * slows and newcomers stay away. When one kind of monster has done most of the killing, the elder asks the player to
 * deal with it, and until then nobody works outside after mid-afternoon. Dealing with it earns regard with everyone.
 */
final class Threats {
    private Threats() {
    }

    static final int WINDOW = 5;

    static final class Threat {
        int total;
        List<Death> deaths = new ArrayList<>();
        List<Day> days = new ArrayList<>();
        Task task;
    }

    static final class Death {
        long day;
        String killer, who;
    }

    /**
     * One day's sightings: per monster type, how many were noted (each once), the sum of their directions (unit
     * vectors) and distances, and the most there were at once; and the most monsters of any kind at once.
     */
    static final class Day {
        long day;
        Map<String, double[]> seen = new HashMap<>(); // noted, sx, sz, distance, most at once
        int most;
    }

    static final class Task {
        String type;
        int need, killed, reward;
        long day;
        List<String> by = new ArrayList<>();
    }

    private static final Map<String, Set<UUID>> NOTED = new HashMap<>();
    /** Villagers who ran home hurt, until (game time). */
    private static final Map<UUID, Long> HIDING = new HashMap<>();

    static boolean hiding(Villager v) {
        Long until = HIDING.get(v.getUUID());
        if (until == null) {
            return false;
        }
        if (v.level().getGameTime() > until) {
            HIDING.remove(v.getUUID());
            return false;
        }
        return true;
    }

    /**
     * Hurt while the village is in danger (moderate or worse, or the elder has asked for help): the villager drops
     * what they're doing and runs home to hide, as they do when the bell rings.
     */
    static void onHurt(net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post e) {
        if (!(e.getEntity() instanceof Villager v) || !(v.level() instanceof ServerLevel level) || !v.isAlive()
                || !LifeSettings.get().threats || e.getSource().getEntity() instanceof net.minecraft.world.entity.player.Player) {
            return;
        }
        BlockPos bell = Crimes.bell(level, v.blockPosition(), 96);
        if (bell == null) {
            return;
        }
        Threat t = all().get(Builds.vkey(level, Crimes.main(level, bell)));
        if (danger(level, bell) < 0.34 && (t == null || t.task == null)) {
            return;
        }
        long now = level.getGameTime();
        boolean already = hiding(v);
        HIDING.put(v.getUUID(), now + 1200);
        Builds.release(v.getUUID());
        var brain = v.getBrain();
        brain.eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET);
        brain.setMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.HEARD_BELL_TIME, now);
        if (!already) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} was hurt and ran home to hide", v.getName().getString());
        }
    }
    private static long notedDay = -1;

    static void clear() {
        NOTED.clear();
        HIDING.clear();
        notedDay = -1;
    }

    private static Map<String, Threat> all() {
        return LifeState.data.threats;
    }

    private static Threat of(String vk) {
        return all().computeIfAbsent(vk, k -> new Threat());
    }

    private static long today(ServerLevel level) {
        return level.getServer().overworld().getDayTime() / 24000L;
    }

    private static int radius(ServerLevel level, BlockPos bell) {
        Settlements.Settlement s = Settlements.ofBell(level, bell);
        return s != null ? s.radius : LifeSettings.get().villageRadius;
    }

    /** How many of the village's own this kind of mob has killed (in the death log). */
    static int killsBy(ServerLevel level, BlockPos main, String type) {
        int n = 0;
        for (Death d : of(Builds.vkey(level, main)).deaths) {
            if (type.equals(d.killer)) {
                n++;
            }
        }
        return n;
    }

    static String typeName(String id) {
        if (id.startsWith("cause:")) {
            String c = id.substring(6);
            return switch (c) {
                case "fall" -> "Falls";
                case "drown" -> "Drowning";
                case "inFire", "onFire", "lava", "hotFloor" -> "Fire";
                case "lightningBolt" -> "Lightning";
                case "starve" -> "Hunger";
                case "freeze" -> "Cold";
                case "explosion", "explosion.player" -> "Explosions";
                default -> "Accidents";
            };
        }
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl == null) {
            return id;
        }
        String n = EntityType.byString(id).map(t -> t.getDescription().getString()).orElse("");
        return n.isEmpty() || n.startsWith("entity.") || n.contains(".") ? pretty(rl.getPath()) : n;
    }

    /** "curseflame_fireballs" -> "Curseflame Fireballs" (for mods that don't name their creatures). */
    private static String pretty(String path) {
        StringBuilder sb = new StringBuilder();
        for (String w : path.substring(path.lastIndexOf('/') + 1).split("[_.]")) {
            if (!w.isEmpty()) {
                sb.append(sb.length() > 0 ? " " : "").append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
            }
        }
        return sb.toString();
    }

    /** A living creature (something that can be hunted down), not a projectile or the like. */
    private static boolean creature(String id) {
        return EntityType.byString(id).map(t -> t.getCategory() != net.minecraft.world.entity.MobCategory.MISC).orElse(false);
    }

    /**
     * Who to blame: the shooter of a projectile; when a projectile (or the like) has no shooter recorded, the nearest
     * monster (most likely what cast it).
     */
    private static String killer(ServerLevel level, LivingEntity dead, net.minecraft.world.damagesource.DamageSource src) {
        Entity who = src.getEntity() != null ? src.getEntity() : src.getDirectEntity();
        if (who == null) {
            return "cause:" + src.type().msgId();
        }
        if (who instanceof net.minecraft.world.entity.projectile.Projectile pr && pr.getOwner() != null) {
            who = pr.getOwner();
        }
        if (!(who instanceof LivingEntity)) {
            Mob near = null;
            for (Mob m : level.getEntitiesOfClass(Mob.class, dead.getBoundingBox().inflate(32),
                    m -> m.isAlive() && m instanceof Enemy && !GuardCompat.isGuard(m))) {
                if (near == null || m.distanceToSqr(dead) < near.distanceToSqr(dead)) {
                    near = m;
                }
            }
            if (near != null) {
                who = near;
            }
        }
        return who instanceof net.minecraft.world.entity.player.Player ? "player" : EntityType.getKey(who.getType()).toString();
    }

    private static String plural(String name) {
        if (name.endsWith("s") || name.equals("Fire") || name.equals("Lightning") || name.equals("Hunger") || name.equals("Cold")) {
            return name;
        }
        return name.endsWith("y") && !name.endsWith("ey") ? name.substring(0, name.length() - 1) + "ies" : name + "s";
    }

    static List<String> egg(String id) {
        if (id.startsWith("cause:")) {
            return List.of();
        }
        String e = Targets.egg(id);
        return e.isEmpty() ? List.of() : List.of(e);
    }

    // ---------------------------------------------------------------- recording

    static void onDeath(LivingDeathEvent e) {
        LivingEntity dead = e.getEntity();
        if (!(dead.level() instanceof ServerLevel level)) {
            return;
        }
        Entity src = e.getSource().getEntity();
        if (src instanceof net.minecraft.world.entity.projectile.Projectile pr && pr.getOwner() != null) {
            src = pr.getOwner(); // a monster shot by a player counts as the player's
        }
        if (dead instanceof Villager || dead instanceof Mob m && GuardCompat.isGuard(m)) {
            BlockPos bell = Crimes.bell(level, dead.blockPosition(), 96);
            if (bell == null) {
                return;
            }
            bell = Crimes.main(level, bell);
            Threat t = of(Builds.vkey(level, bell));
            Death d = new Death();
            d.day = today(level);
            d.who = dead.getName().getString();
            d.killer = killer(level, dead, e.getSource());
            t.total++;
            t.deaths.add(d);
            t.deaths.removeIf(x -> x.day < d.day - 30);
            escalate(level, bell, t);
            LifeState.save();
            return;
        }
        if (dead instanceof Enemy && src instanceof ServerPlayer p) {
            String type = EntityType.getKey(dead.getType()).toString();
            for (var en : all().entrySet()) {
                Task task = en.getValue().task;
                if (task == null || !task.type.equals(type)) {
                    continue;
                }
                BlockPos bell = bell(level, en.getKey());
                if (bell == null) {
                    continue;
                }
                int r = radius(level, bell) + 64;
                if (dead.blockPosition().distSqr(bell) > (double) r * r) {
                    continue;
                }
                task.killed++;
                if (!task.by.contains(p.getUUID().toString())) {
                    task.by.add(p.getUUID().toString());
                }
                if (task.killed >= task.need) {
                    resolve(level, bell, en.getValue());
                } else {
                    p.displayClientMessage(Msg.of(Msg.g(task.killed + " of " + task.need) + " "
                            + plural(typeName(type)).toLowerCase(java.util.Locale.ROOT) + " dealt with."), true);
                }
                LifeState.save();
            }
        }
    }

    private static BlockPos bell(ServerLevel level, String vk) {
        String dim = level.dimension().location().toString() + "|";
        if (!vk.startsWith(dim)) {
            return null;
        }
        String[] c = vk.substring(dim.length()).split(",");
        return new BlockPos(Integer.parseInt(c[0]), Integer.parseInt(c[1]), Integer.parseInt(c[2]));
    }

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 200 != 0 || !LifeSettings.get().threats) {
            return;
        }
        long day = srv.overworld().getDayTime() / 24000L;
        if (day != notedDay) {
            NOTED.clear();
            notedDay = day;
        }
        Set<String> done = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            if (!(p.level() instanceof ServerLevel level)) {
                continue;
            }
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 96);
            if (bell == null) {
                continue;
            }
            bell = Crimes.main(level, bell);
            String vk = Builds.vkey(level, bell);
            if (!done.add(vk)) {
                continue;
            }
            Threat t = of(vk);
            int r = radius(level, bell) + 32;
            Set<UUID> noted = NOTED.computeIfAbsent(vk, k -> new HashSet<>());
            Day d = t.days.isEmpty() || t.days.get(t.days.size() - 1).day != day ? null : t.days.get(t.days.size() - 1);
            List<Mob> near = level.getEntitiesOfClass(Mob.class, new AABB(bell).inflate(r, 48, r),
                    m -> m.isAlive() && m instanceof Enemy && !GuardCompat.isGuard(m));
            if (!near.isEmpty() && d == null) {
                d = new Day();
                d.day = day;
                t.days.add(d);
                t.days.removeIf(x -> x.day <= day - WINDOW);
            }
            Map<String, Integer> now = new HashMap<>();
            for (Mob m : near) {
                String type = EntityType.getKey(m.getType()).toString();
                now.merge(type, 1, Integer::sum);
                double[] v = d.seen.get(type);
                if (v == null || v.length < 5) {
                    double[] nv = new double[5];
                    if (v != null) {
                        System.arraycopy(v, 0, nv, 0, v.length);
                    }
                    d.seen.put(type, v = nv);
                }
                if (!noted.add(m.getUUID())) {
                    continue;
                }
                double dx = m.getX() - bell.getX() - 0.5, dz = m.getZ() - bell.getZ() - 0.5, len = Math.max(1, Math.hypot(dx, dz));
                v[0]++;
                v[1] += dx / len;
                v[2] += dz / len;
                v[3] += len;
            }
            if (d != null) {
                for (var en : now.entrySet()) {
                    double[] v = d.seen.get(en.getKey());
                    v[4] = Math.max(v[4], en.getValue());
                }
                d.most = Math.max(d.most, near.size());
            }
            if (t.task != null && !creature(t.task.type)) {
                // asked for before projectiles were put down to their shooters: not something that can be hunted
                VillagesRebuilt.LOG.info("[villages_rebuilt] dropped the request to deal with {} (not a creature)", t.task.type);
                t.task = null;
                LifeState.save();
            }
            Task task = t.task;
            if (task != null) {
                long last = Math.max(task.day, t.deaths.stream().filter(x -> x.killer.equals(task.type))
                        .mapToLong(x -> x.day).max().orElse(task.day));
                if (day - last >= 3) {
                    t.task = null;
                    announce(level, bell, "The " + plural(typeName(task.type)).toLowerCase(java.util.Locale.ROOT)
                            + " seem to have moved on. " + Msg.g(Standing.placeName(level, bell)) + " goes back to work as usual.");
                    LifeState.save();
                }
            }
        }
    }

    // ---------------------------------------------------------------- reading it

    private static int recentDeaths(Threat t, long day) {
        return (int) t.deaths.stream().filter(d -> d.day > day - WINDOW && !d.killer.equals("player")).count();
    }

    /** 0 (calm) to 1 (deadly), from deaths over the last five days. */
    static double danger(ServerLevel level, BlockPos bell) {
        if (!LifeSettings.get().threats) {
            return 0;
        }
        Threat t = all().get(Builds.vkey(level, Crimes.main(level, bell)));
        return t == null ? 0 : Math.min(1, recentDeaths(t, today(level)) / 6.0);
    }

    /** Villagers and guards lost here since yesterday (last night's dead). */
    static int lostLastNight(ServerLevel level, BlockPos bell) {
        Threat t = all().get(Builds.vkey(level, Crimes.main(level, bell)));
        if (t == null || t.deaths == null) {
            return 0;
        }
        long today = today(level);
        return (int) t.deaths.stream().filter(d -> d.day >= today - 1).count();
    }

    /** How much longer work takes here (1 = normal, up to 1.6 when deadly). */
    static double slow(ServerLevel level, BlockPos bell) {
        return 1 + 0.6 * danger(level, bell);
    }

    /** Time of day outdoor work stops: mid-afternoon while the elder's curfew holds. */
    static long workEnd(ServerLevel level, BlockPos bell) {
        return active(level, bell) ? 8000 : Laws.curfewEnd(level, bell);
    }

    /** The elder's standing request, for the talk: {what (plural, lower case), how many still, spawn egg id or ""}, or null. */
    static String[] request(ServerLevel level, BlockPos bell) {
        Threat t = LifeSettings.get().threats ? all().get(Builds.vkey(level, Crimes.main(level, bell))) : null;
        if (t == null || t.task == null) {
            return null;
        }
        List<String> egg = egg(t.task.type);
        return new String[] {plural(typeName(t.task.type)).toLowerCase(java.util.Locale.ROOT),
                Integer.toString(Math.max(0, t.task.need - t.task.killed)), egg.isEmpty() ? "" : egg.get(0)};
    }

    /** A threat the village is dealing with (everyone in early, guards on watch). */
    static boolean active(ServerLevel level, BlockPos bell) {
        Threat t = LifeSettings.get().threats ? all().get(Builds.vkey(level, Crimes.main(level, bell))) : null;
        return t != null && t.task != null;
    }

    private record Kind(String id, int deaths, int seen, double sx, double sz, double dist, int most) {
    }

    private static List<Kind> kinds(Threat t, long day) {
        Map<String, double[]> m = new HashMap<>(); // deaths, seen, sx, sz, dist, most at once
        for (Death d : t.deaths) {
            if (d.day > day - WINDOW) {
                m.computeIfAbsent(d.killer, k -> new double[6])[0]++;
            }
        }
        for (Day d : t.days) {
            if (d.day <= day - WINDOW) {
                continue;
            }
            for (var en : d.seen.entrySet()) {
                double[] a = m.computeIfAbsent(en.getKey(), k -> new double[6]);
                double[] v = en.getValue();
                a[1] += v[0];
                a[2] += v[1];
                a[3] += v[2];
                a[4] += v[3];
                a[5] = Math.max(a[5], v.length > 4 ? v[4] : 0);
            }
        }
        List<Kind> out = new ArrayList<>();
        m.forEach((k, a) -> out.add(new Kind(k, (int) a[0], (int) a[1], a[2], a[3], a[4], (int) a[5])));
        out.sort((a, b) -> b.deaths * 1000 + b.most - (a.deaths * 1000 + a.most));
        return out;
    }

    private static String direction(double sx, double sz, double dist, int n) {
        if (n <= 0) {
            return "Around";
        }
        double len = Math.hypot(sx, sz) / n;
        if (len < 0.35) {
            return "Around";
        }
        String[] names = {"south", "southwest", "west", "northwest", "north", "northeast", "east", "southeast"};
        double ang = Math.toDegrees(Math.atan2(-sx, sz)); // 0 = south (+z), 90 = west
        int i = (int) Math.round(((ang % 360) + 360) % 360 / 45) % 8;
        int d = (int) Math.round(dist / n / 10) * 10;
        return "Mostly the " + names[i] + ", " + Math.max(0, d - 15) + "–" + (d + 15) + " blocks out";
    }

    /** Is a threat bad enough to escalate? Most of five days' (3+) deaths, by one kind. */
    private static Kind serious(Threat t, long day) {
        int recent = recentDeaths(t, day);
        if (recent < 3) {
            return null;
        }
        for (Kind k : kinds(t, day)) {
            if (creature(k.id) && k.deaths >= 2 && k.deaths * 2 >= recent) {
                return k;
            }
        }
        return null;
    }

    private static String priority(Threat t, long day, Kind k) {
        Kind s = serious(t, day);
        return s != null && s.id.equals(k.id) ? "High priority" : k.deaths > 0 ? "Medium priority" : "Low priority";
    }

    private static void escalate(ServerLevel level, BlockPos bell, Threat t) {
        long day = today(level);
        Kind k = serious(t, day);
        if (k == null || t.task != null) {
            return;
        }
        Task task = new Task();
        task.type = k.id;
        task.need = Math.max(6, Math.min(16, 4 + 2 * k.deaths));
        if (k.most > 0) {
            // never more than were ever seen at once: somewhere between 70% of that and all of them
            int lo = Math.max(1, (int) Math.ceil(k.most * 0.7));
            task.need = Math.min(task.need, lo + new java.util.Random().nextInt(k.most - lo + 1));
        }
        task.reward = Math.max(1, Math.min(5, 1 + (k.deaths - 2)));
        task.day = day;
        t.task = task;
        String elder = Elder.elderName(level, bell);
        String what = plural(typeName(k.id)).toLowerCase(java.util.Locale.ROOT);
        announce(level, bell, (elder != null ? Msg.g(elder) + ", elder of " + Standing.placeName(level, bell) + ": \"" : "\"")
                + "**The " + what + " have killed " + k.deaths + " of us these past days.** Deal with " + Msg.g(task.need)
                + " of them, and until then nobody works outside after mid-afternoon.\"");
    }

    private static void resolve(ServerLevel level, BlockPos bell, Threat t) {
        Task task = t.task;
        t.task = null;
        int r = radius(level, bell);
        List<Villager> folk = level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(r, 32, r), Membership.mine(level, bell, Villager::isAlive));
        for (String id : task.by) {
            ServerPlayer p = level.getServer().getPlayerList().getPlayer(UUID.fromString(id));
            if (p == null) {
                continue;
            }
            for (Villager v : folk) {
                Regard.adjust(v, p, task.reward);
            }
        }
        String elder = Elder.elderName(level, bell);
        announce(level, bell, (elder != null ? Msg.g(elder) + ": \"" : "\"") + "The " + plural(typeName(task.type))
                .toLowerCase(java.util.Locale.ROOT) + " are dealt with. " + Standing.placeName(level, bell)
                + " won't forget it.\" (" + Msg.g("+" + task.reward + " regard") + " with every villager)");
    }

    private static void announce(ServerLevel level, BlockPos bell, String msg) {
        VillagesRebuilt.LOG.info("[villages_rebuilt] {}", Msg.plain(msg));
        for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(160, 96, 160))) {
            pl.sendSystemMessage(Msg.of(msg));
        }
    }

    /** For the villagers' talk: what's been killing them, and the elder's request. */
    static String status(ServerLevel level, BlockPos bell) {
        Threat t = all().get(Builds.vkey(level, Crimes.main(level, bell)));
        if (t == null) {
            return "";
        }
        long day = today(level);
        int recent = recentDeaths(t, day);
        StringBuilder sb = new StringBuilder();
        if (recent > 0) {
            List<Kind> ks = kinds(t, day);
            Kind top = ks.isEmpty() ? null : ks.get(0);
            sb.append(recent).append(recent == 1 ? " villager has" : " villagers have").append(" died here in the last few days");
            if (top != null && top.deaths > 0) {
                sb.append(", mostly to ").append(plural(typeName(top.id)).toLowerCase(java.util.Locale.ROOT));
            }
            sb.append(recent >= 3 ? "; everyone is frightened. " : ". ");
        }
        if (t.task != null) {
            sb.append("The elder has asked for ").append(t.task.need).append(" ")
                    .append(plural(typeName(t.task.type)).toLowerCase(java.util.Locale.ROOT)).append(" to be dealt with (")
                    .append(t.task.killed).append(" so far); until then nobody works outside after mid-afternoon. ");
        }
        return sb.toString().trim();
    }

    // ---------------------------------------------------------------- the Ledger's Threats page

    static List<Net.Row> rows(ServerLevel level, BlockPos bell) {
        Threat t = of(Builds.vkey(level, bell));
        long day = today(level);
        List<Net.Row> out = new ArrayList<>();
        int recent = recentDeaths(t, day);
        out.add(new Net.Row("Deaths: " + t.total + " in all", recent + " in the last " + WINDOW + " days · "
                + String.format(java.util.Locale.ROOT, "%.1f", recent / (double) WINDOW) + " a day"));
        double dg = danger(level, bell);
        out.add(new Net.Row("Danger: " + (dg == 0 ? "Calm" : dg < 0.34 ? "Low" : dg < 0.67 ? "Moderate" : "High"),
                dg == 0 ? "Nothing slowed" : "Work " + Math.round(60 * dg) + "% slower · fewer newcomers"));
        if (t.task != null) {
            out.add(new Net.Row("Elder's request: deal with " + t.task.need + " "
                    + plural(typeName(t.task.type)).toLowerCase(java.util.Locale.ROOT),
                    t.task.killed + " so far · no work outside after mid-afternoon · +" + t.task.reward + " regard",
                    egg(t.task.type), "", ""));
        }
        List<Kind> ks = kinds(t, day);
        double sx = 0, sz = 0, dist = 0;
        int n = 0;
        for (Kind k : ks) {
            sx += k.sx;
            sz += k.sz;
            dist += k.dist;
            n += k.seen;
        }
        int most = 0;
        for (Day d : t.days) {
            if (d.day > day - WINDOW) {
                most = Math.max(most, d.most);
            }
        }
        out.add(new Net.Row("Threats come from: " + direction(sx, sz, dist, n).replace("Mostly the ", "the "),
                "Up to " + most + (most == 1 ? " monster" : " monsters") + " near the village at once, these " + WINDOW
                        + " days"));
        out.add(Net.divider("Worst threats"));
        int shown = 0;
        for (Kind k : ks) {
            if (k.id.equals("player") || shown >= 3) {
                continue;
            }
            shown++;
            String sub = k.deaths + (k.deaths == 1 ? " death" : " deaths") + (k.most > 0 ? " · up to " + k.most + " at once · "
                    + direction(k.sx, k.sz, k.dist, k.seen).replace("Mostly the ", "") : "") + " · " + priority(t, day, k);
            out.add(new Net.Row(plural(typeName(k.id)), sub, egg(k.id), "", ""));
        }
        if (shown == 0) {
            out.add(new Net.Row("No threats noted yet", "Monsters near the village are noted as they come"));
        }
        return out;
    }

    static List<Net.Row> buttons() {
        return List.of(new Net.Row("Death Log", "", List.of(), "", "threat:log"),
                new Net.Row("Targets", "", List.of(), "", "threat:targets"),
                new Net.Row("Jail", "", List.of(), "", "threat:jail"));
    }

    private static String cause(String killer) {
        if (killer.equals("player")) {
            return "Killed by a player";
        }
        if (!killer.startsWith("cause:")) {
            String n = typeName(killer);
            return "Killed by " + ("AEIOU".indexOf(Character.toUpperCase(n.charAt(0))) >= 0 ? "an " : "a ") + n;
        }
        return switch (typeName(killer)) {
            case "Falls" -> "Died in a fall";
            case "Drowning" -> "Drowned";
            case "Fire" -> "Burned";
            case "Lightning" -> "Struck by lightning";
            case "Hunger" -> "Starved";
            case "Cold" -> "Froze";
            case "Explosions" -> "Killed in an explosion";
            default -> "Died in an accident";
        };
    }

    /** Who died, of what, and when: the last 30 days, newest first. */
    static void showLog(ServerPlayer p, ServerLevel level, BlockPos bell) {
        Threat t = of(Builds.vkey(level, bell));
        long day = today(level);
        List<Net.Row> rows = new ArrayList<>();
        for (int i = t.deaths.size() - 1; i >= 0; i--) {
            Death d = t.deaths.get(i);
            long ago = day - d.day;
            rows.add(new Net.Row(d.who, cause(d.killer) + " · " + (ago <= 0 ? "today" : ago == 1 ? "yesterday" : ago + " days ago"),
                    egg(d.killer), "", ""));
        }
        if (rows.isEmpty()) {
            rows.add(new Net.Row("Nobody has died here", "In the last 30 days"));
        }
        Net.show(p, new Net.Board("ledger", "Death Log", Standing.placeName(level, bell) + " · the last 30 days",
                List.of(new Net.Page("Deaths", rows, List.of())), 0, true));
    }
}
