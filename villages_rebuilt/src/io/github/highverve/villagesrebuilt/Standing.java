package io.github.highverve.villagesrebuilt;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;

/**
 * Your standing in a village: a number of its own (-100..100), kept per village and player, and the title it earns
 * ("Friend of Arcanholm", "Known Thief"...). It started out as the average of the folk's regard, and moves with what
 * you do for (or to) the village as a whole: a change of regard among its folk counts for its share of the village
 * (every adult +1 is standing +1), a kindness to one villager for a quarter, talk not at all. Deaths, and folk out
 * of the village, don't move it. Like regard it mends: a bad name 3 a day back toward nothing, a good one fades 1 a
 * day but never below the last 25 reached.
 */
final class Standing {
    record Title(String text, int average, int tone) {
    }

    private Standing() {
    }

    /** One player's standing in one village. */
    static final class St {
        double v;
        int peak;
        long day;
    }

    private static java.util.Map<String, St> table(String vk) {
        if (LifeState.data.standing == null) {
            LifeState.data.standing = new java.util.HashMap<>();
        }
        return LifeState.data.standing.computeIfAbsent(vk, k -> new java.util.HashMap<>());
    }

    /** The record, started from the folk's regard if there is none yet; null if there's none and nobody to ask. */
    private static St rec(ServerLevel level, BlockPos bell, java.util.UUID player) {
        BlockPos main = Crimes.main(level, bell);
        var t = table(Builds.vkey(level, main));
        St s = t.get(player.toString());
        long day = level.getDayTime() / 24000L;
        if (s == null) {
            var folk = Crimes.folk(level, main);
            if (folk.isEmpty()) {
                return null;
            }
            Player p = level.getPlayerByUUID(player);
            double sum = 0;
            for (Mob m : folk) {
                sum += p != null ? Regard.get(m, p) : Regard.own(m, player);
            }
            s = new St();
            s.v = sum / folk.size();
            s.peak = (int) Math.max(0, Math.round(s.v));
            s.day = day;
            t.put(player.toString(), s);
            return s;
        }
        long days = day - s.day;
        if (days > 0) {
            s.day = day;
            if (s.v < 0) {
                s.v = Math.min(0, s.v + 3 * days);
            } else if (s.v > 0) {
                int floor = Math.min(100, s.peak / 25 * 25);
                if (s.v > floor) {
                    s.v = Math.max(floor, s.v - days);
                }
            }
        }
        return s;
    }

    /** The player's standing in this village, -100..100. */
    static int get(ServerLevel level, BlockPos bell, Player p) {
        St s = rec(level, bell, p.getUUID());
        return s == null ? 0 : (int) Math.round(s.v);
    }

    /** Makes sure the record exists (before a change of regard, so the change isn't counted twice). */
    static void ensure(ServerLevel level, BlockPos bell, java.util.UUID player) {
        rec(level, bell, player);
    }

    /** Creative testing: the player's standing here set outright (its high mark too, so it doesn't fade back up). */
    static void set(ServerLevel level, BlockPos bell, java.util.UUID player, int to) {
        St s = rec(level, bell, player);
        if (s == null) {
            s = new St();
            s.day = level.getDayTime() / 24000L;
            table(Builds.vkey(level, Crimes.main(level, bell))).put(player.toString(), s);
        }
        s.v = Math.max(-100, Math.min(100, to));
        s.peak = (int) Math.max(0, Math.round(s.v));
    }

    /** Raises or lowers the player's standing here directly. */
    static void add(ServerLevel level, BlockPos bell, java.util.UUID player, double by) {
        if (by == 0) {
            return;
        }
        St s = rec(level, bell, player);
        if (s == null) {
            s = new St(); // nobody about to ask: start from nothing
            s.day = level.getDayTime() / 24000L;
            table(Builds.vkey(level, Crimes.main(level, bell))).put(player.toString(), s);
        }
        s.v = Math.max(-100, Math.min(100, s.v + by));
        s.peak = Math.max(s.peak, (int) Math.round(s.v));
    }

    static String placeName(ServerLevel level, BlockPos bell) {
        Settlements.Settlement s = Settlements.near(level, bell.getX(), bell.getZ(), 32);
        if (s != null) {
            return s.name;
        }
        String have = names().get(Builds.vkey(level, Crimes.main(level, bell)));
        if (have != null) {
            return have; // named once (from its waystone, or given): its waystones may since be "North <name>"
        }
        String n = WaystoneCompat.nameNear(level, bell.getX(), bell.getZ(), 128);
        return n != null ? n : given(level, bell);
    }

    /**
     * A village's waystones named for where they stand: a world village takes its waystone's name as its own (kept),
     * then each of its generated waystones nobody has found yet becomes "<name> Square" by the bell or
     * "North-East <name>" out toward the edge. Done once per village, the first time a player comes near.
     */
    /** When each village last looked over its waystones (server ticks). */
    private static final java.util.Map<String, Long> WAYSTONE_LOOKED = new java.util.HashMap<>();

    static void waystoneTick(net.minecraft.server.MinecraftServer srv) {
        if (srv.getTickCount() % 100 != 37 || !net.neoforged.fml.ModList.get().isLoaded("waystones")) {
            return;
        }
        if (LifeState.data.waystonesNamed == null) {
            LifeState.data.waystonesNamed = new java.util.HashSet<>();
        }
        java.util.List<net.minecraft.server.level.ServerPlayer> players = srv.getPlayerList().getPlayers();
        for (net.minecraft.server.level.ServerPlayer p : players) {
            ServerLevel level = p.serverLevel();
            BlockPos main = Crimes.bell(level, p.blockPosition(), 96);
            if (main == null) {
                continue;
            }
            String k = Builds.vkey(level, main);
            Long last = WAYSTONE_LOOKED.get(k);
            if (last != null && srv.getTickCount() - last < 1200) {
                continue;
            }
            WAYSTONE_LOOKED.put(k, (long) srv.getTickCount());
            LifeState.data.waystonesNamed.add(k);
            if (Settlements.near(level, main.getX() + 0.5, main.getZ() + 0.5, 0) == null) {
                String name = names().get(k);
                if (name != null && WaystoneCompat.madeUp(srv, name)) {
                    // it took a waystone's made-up name before: it gets a proper one now
                    names().remove(k);
                    name = null;
                }
                String spoken = name == null ? Neighbours.spokenOf(level, Neighbours.startAt(level, main)) : null;
                if (spoken != null) {
                    name = spoken; // heard of before it was found: the name it's known by, waystone or not
                    names().put(k, name);
                }
                if (name == null) {
                    name = WaystoneCompat.nameNear(level, main.getX(), main.getZ(), 128);
                    if (name == null) {
                        name = given(level, main);
                    } else {
                        names().put(k, name);
                        VillagesRebuilt.LOG.info("[villages_rebuilt] The village at {} takes its waystone's name, {}",
                                main.toShortString(), name);
                    }
                }
                WaystoneCompat.nameFor(level, main, name, players);
            }
            LifeState.save();
        }
    }

    /**
     * A village of the world's own with no waystone: a name of its own, picked the way a charter picks one, the first
     * time it's asked for, and kept.
     */
    private static String given(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        String k = Builds.vkey(level, main);
        String have = Standing.names().get(k);
        if (have != null) {
            return have;
        }
        if (!level.hasChunkAt(main) || !(level.getBlockState(main).getBlock() instanceof net.minecraft.world.level.block.BellBlock)) {
            return "the village";
        }
        ChunkPos start = Neighbours.startAt(level, main);
        String n = start != null ? Neighbours.name(level, start) : Settlements.randomName();
        Standing.names().put(k, n);
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] Named the village at {} {}", main.toShortString(), n);
        return n;
    }

    /**
     * The village takes a new name (a vote, or its Elder): founded or found standing, its waystones named after it
     * follow ("North Ashford" becomes "North Oakmere"), and everyone near hears of it.
     */
    static void rename(ServerLevel level, BlockPos bell, String name, String how) {
        BlockPos main = Crimes.main(level, bell);
        String old = placeName(level, main);
        Settlements.Settlement s = Settlements.near(level, main.getX(), main.getZ(), 32);
        if (s != null) {
            s.name = name;
        } else {
            names().put(Builds.vkey(level, main), name);
        }
        LifeState.save();
        WaystoneCompat.rename(level, main, old, name);
        Treasury.note(level, main, old + " was renamed " + name + " " + how);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} renamed {} ({})", old, name, how);
        for (net.minecraft.server.level.ServerPlayer p : level.getEntitiesOfClass(net.minecraft.server.level.ServerPlayer.class,
                new net.minecraft.world.phys.AABB(main).inflate(160, 96, 160))) {
            p.sendSystemMessage(Msg.of("**" + Msg.g(old) + " is now called " + Msg.g(name) + ".**"));
        }
    }

    static java.util.Map<String, String> names() {
        if (LifeState.data.villageNames == null) {
            LifeState.data.villageNames = new java.util.HashMap<>();
        }
        return LifeState.data.villageNames;
    }

    /** The name given to a village around (x, z) with no waystone, or null. */
    static String givenNear(ServerLevel level, int x, int z, int radius) {
        String dim = level.dimension().location() + "|";
        String best = null;
        double bd = (double) radius * radius;
        for (var en : Standing.names().entrySet()) {
            if (!en.getKey().startsWith(dim)) {
                continue;
            }
            String[] c = en.getKey().substring(dim.length()).split(",");
            try {
                double dx = Integer.parseInt(c[0]) - x, dz = Integer.parseInt(c[2]) - z;
                if (dx * dx + dz * dz <= bd) {
                    bd = dx * dx + dz * dz;
                    best = en.getValue();
                }
            } catch (RuntimeException ignored) {
                // not a bell's key
            }
        }
        return best;
    }

    /** tone: 1 good, 0 neutral, -1 bad. */
    static Title title(ServerLevel level, BlockPos bell, Player p) {
        int avg = Crimes.villageRegard(level, bell, p);
        String place = placeName(level, bell);
        long now = level.getGameTime();
        LifeState.Crime c = Crimes.rec(level, bell, p.getUUID(), false);
        LifeSettings cfg = LifeSettings.get();
        if (c != null && now - c.lastKill < cfg.killMemoryDays * 24000L) {
            return new Title("Killer", avg, -1);
        }
        if (c != null && Crimes.banished(c, now)) {
            return new Title("Banished from " + place, avg, -1);
        }
        if (c != null && c.fine > 0 && c.reasons.stream().anyMatch(r -> r.contains("stealing"))) {
            return new Title("Known Thief", avg, -1);
        }
        if (avg <= -70) {
            return new Title("Outcast", avg, -1);
        }
        if (avg <= -40) {
            return new Title("Troublemaker", avg, -1);
        }
        if (avg >= 70 || Omens.heroCount(level, bell, p) > 0) {
            return new Title("Hero of " + place, avg, 1);
        }
        if (avg >= 45) {
            return new Title("Friend of " + place, avg, 1);
        }
        Homes.Home h = Homes.of(p);
        if (h != null && h.dim.equals(level.dimension().location().toString())
                && bell.distSqr(new BlockPos(h.x, h.y, h.z)) < 96 * 96) {
            return new Title("Resident of " + place, avg, 1);
        }
        if (avg >= 15) {
            return new Title("Welcome Guest", avg, 0);
        }
        if (avg <= -15) {
            return new Title("Unwelcome Stranger", avg, -1);
        }
        return new Title("Stranger", avg, 0);
    }

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().titles || !(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell == null) {
            return "";
        }
        Title t = title(level, bell, p);
        if (t.text().equals("Stranger")) {
            return "";
        }
        return "Around this village, " + p.getName().getString() + " is known as: " + t.text() + ".";
    }
}
