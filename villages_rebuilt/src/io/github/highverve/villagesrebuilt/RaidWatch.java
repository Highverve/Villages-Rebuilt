package io.github.highverve.villagesrebuilt;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Raids on the villages, watched: each wave is moved out past the palisade if it would have spawned inside it, and is
 * spotted coming (from which way); raiders with nobody to fight walk on toward the bell (through the gateways), and a
 * wave that's dragged on a minute glows, so the last of it can be found.
 */
final class RaidWatch {
    private RaidWatch() {
    }

    /** A raid on one of the villages: its level, its bell, and when its latest wave came. */
    private record Watch(ServerLevel level, BlockPos main, long waveAt) {
    }

    private static final Map<Integer, Watch> RAIDS = new HashMap<>();

    static void clear() {
        RAIDS.clear();
        WAVES.clear();
    }

    /** A raider joining the world as part of a wave (not loaded from disk). */
    static void onJoin(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent e) {
        if (e.loadedFromDisk() || !(e.getEntity() instanceof Raider r) || !(e.getLevel() instanceof ServerLevel level)) {
            return;
        }
        Raid raid = r.getCurrentRaid();
        if (raid == null) {
            return;
        }
        BlockPos bell = Crimes.bell(level, raid.getCenter(), 128);
        if (bell == null) {
            return;
        }
        BlockPos main = Crimes.main(level, bell);
        if (!r.isPassenger()) {
            place(level, main, r);
        }
        team(level, r, true);
        String wave = raid.getId() + "|" + raid.getGroupsSpawned();
        if (!WAVES.containsKey(wave)) { // the wave's first: where the rest of it comes too, and it's seen coming
            WAVES.put(wave, r.blockPosition());
            RAIDS.put(raid.getId(), new Watch(level, main, level.getGameTime()));
            spotted(level, main, r);
            Hordes.raid(level, main);
        }
    }

    private static final String TEAM = "villages_rebuilt_raiders";

    /** Raiders of the villages' raids are on a team of their own, so their glow is red. */
    private static void team(ServerLevel level, Raider r, boolean join) {
        var sb = level.getScoreboard();
        var t = sb.getPlayerTeam(TEAM);
        if (t == null) {
            if (!join) {
                return;
            }
            t = sb.addPlayerTeam(TEAM);
            t.setColor(net.minecraft.ChatFormatting.RED);
        }
        if (join) {
            sb.addPlayerToTeam(r.getStringUUID(), t);
        } else if (t.getPlayers().contains(r.getStringUUID())) {
            sb.removePlayerFromTeam(r.getStringUUID(), t);
        }
    }

    /** When no raid's left: the team's emptied (the dead and the gone with it). */
    private static void emptyTeam(MinecraftServer srv) {
        var sb = srv.getScoreboard();
        var t = sb.getPlayerTeam(TEAM);
        if (t != null && !t.getPlayers().isEmpty()) {
            for (String name : new java.util.ArrayList<>(t.getPlayers())) {
                sb.removePlayerFromTeam(name, t);
            }
        }
    }

    /** Where each wave gathers: raid id | wave -> the spot its first raider was given. */
    private static final Map<String, BlockPos> WAVES = new HashMap<>();

    /**
     * A raider set down outside the palisade, on the surface and about level with the bell (within 16 blocks up or
     * down): not in a cave under the village, nor on a cliff top above it. The wave keeps together.
     */
    private static void place(ServerLevel level, BlockPos main, Raider r) {
        Raid raid = r.getCurrentRaid();
        BlockPos have = raid == null ? null : WAVES.get(raid.getId() + "|" + raid.getGroupsSpawned());
        if (have != null) {
            r.setPos(have.getX() + 0.5 + ThreadLocalRandom.current().nextDouble(-2, 2), have.getY(),
                    have.getZ() + 0.5 + ThreadLocalRandom.current().nextDouble(-2, 2));
            return;
        }
        int reach = reach(level, main);
        double dx = r.getX() - main.getX(), dz = r.getZ() - main.getZ();
        double base = Math.hypot(dx, dz) < 1 ? ThreadLocalRandom.current().nextDouble(Math.PI * 2) : Math.atan2(dz, dx);
        BlockPos best = null;
        int bestOff = Integer.MAX_VALUE;
        // the way it came first, then turning further round; a little further out each ring
        for (int ring = 0; ring < 3 && bestOff > 16; ring++) {
            double dist = reach + 12 + ring * 10;
            for (int i = 0; i < 16; i++) {
                double a = base + (i % 2 == 0 ? 1 : -1) * ((i + 1) / 2) * (Math.PI / 8);
                int x = (int) Math.floor(main.getX() + Math.cos(a) * dist), z = (int) Math.floor(main.getZ() + Math.sin(a) * dist);
                if (!level.hasChunkAt(new BlockPos(x, 0, z))) {
                    continue;
                }
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                if (!level.getFluidState(new BlockPos(x, y - 1, z)).isEmpty()) {
                    continue; // not in a lake
                }
                int off = Math.abs(y - main.getY());
                if (off < bestOff) {
                    bestOff = off;
                    best = new BlockPos(x, y, z);
                    if (off <= 16) {
                        break;
                    }
                }
            }
        }
        if (best != null) {
            r.setPos(best.getX() + 0.5, best.getY(), best.getZ() + 0.5);
        }
    }

    private static void spotted(ServerLevel level, BlockPos main, Raider r) {
        String from = Orders.compass(r.getX() - main.getX(), r.getZ() - main.getZ());
        String msg = "**A raiding party** has been spotted heading toward " + Msg.g(Standing.placeName(level, main))
                + " from the " + from + "!";
        double r2 = Math.pow(reach(level, main) + 160, 2);
        for (ServerPlayer p : level.players()) {
            if (p.distanceToSqr(main.getX(), p.getY(), main.getZ()) < r2) {
                p.sendSystemMessage(Msg.of(msg));
            }
        }
    }

    private static int reach(ServerLevel level, BlockPos main) {
        Settlements.Settlement st = Settlements.wall(level, main);
        if (st != null && st.wallR > 0) {
            return st.wallR;
        }
        int reach = Palisades.reach(level, main);
        return reach > 0 ? reach : st != null ? st.radius : LifeSettings.get().villageRadius;
    }

    /**
     * A closed village has no gateways: twenty seconds into a wave, raiders up against its wall break a gap in it
     * (one a raid). It's mended the morning after (see Closed).
     */
    private static void breakIn(Watch w, Raid raid) {
        ServerLevel level = w.level();
        BlockPos main = w.main();
        String vk = Builds.vkey(level, main);
        Settlements.Settlement st = Settlements.wall(level, main);
        if (st == null || !st.sealed || st.wallR <= 0 || LifeState.data.breaches.containsKey(vk)) {
            return;
        }
        for (Raider r : raid.getAllRaiders()) {
            double d = Math.hypot(r.getX() - main.getX(), r.getZ() - main.getZ());
            if (!r.isAlive() || d < st.wallR - 2 || d > st.wallR + 8) {
                continue;
            }
            int[] idx = Builds.breach(level, st, main, r.getX(), r.getZ());
            if (idx == null) {
                continue;
            }
            long[] br = new long[2 + idx.length];
            br[0] = level.getDayTime() / 24000L;
            for (int i = 0; i < idx.length; i++) {
                br[2 + i] = idx[i];
            }
            LifeState.data.breaches.put(vk, br);
            LifeState.save();
            String msg = "**The raiders have broken through the wall** of " + Msg.g(Standing.placeName(level, main)) + "!";
            for (ServerPlayer p : level.players()) {
                if (p.distanceToSqr(main.getX(), p.getY(), main.getZ()) < Math.pow(st.wallR + 160, 2)) {
                    p.sendSystemMessage(Msg.of(msg));
                }
            }
            VillagesRebuilt.LOG.info("[villages_rebuilt] Raiders breached the wall of {}", st.name);
            return;
        }
    }

    /** Every second: raiders with no one to fight head for the bell; a wave a minute old glows. */
    static void tick(MinecraftServer srv) {
        if (RAIDS.isEmpty() || srv.getTickCount() % 20 != 7) {
            return;
        }
        var it = RAIDS.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            Watch w = en.getValue();
            Raid raid = w.level().getRaids().get(en.getKey());
            if (raid == null || raid.isOver() || raid.isStopped()) {
                Hordes.raidOver(w.level(), w.main(), raid != null && raid.isVictory());
                it.remove();
                if (RAIDS.isEmpty()) {
                    emptyTeam(srv);
                }
                continue;
            }
            boolean glow = w.level().getGameTime() - w.waveAt() > 1200;
            if (w.level().getGameTime() - w.waveAt() > 400) {
                breakIn(w, raid);
            }
            for (Raider r : raid.getAllRaiders()) {
                if (!r.isAlive() || r.isPassenger()) {
                    continue;
                }
                if (glow) {
                    r.addEffect(new MobEffectInstance(MobEffects.GLOWING, 40, 0, false, false));
                }
                if (r.getTarget() == null && r.getNavigation().isDone()
                        && r.distanceToSqr(w.main().getX(), r.getY(), w.main().getZ()) > 12 * 12) {
                    r.getNavigation().moveTo(w.main().getX() + 0.5, w.main().getY(), w.main().getZ() + 0.5, 1.0);
                }
            }
        }
        if (WAVES.size() > 200) {
            WAVES.clear();
        }
    }
}
