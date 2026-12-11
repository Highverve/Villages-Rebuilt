package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.AABB;

/**
 * A village's bell calls to a player who hasn't opened its Ledger yet: on the hour from 8am to 6pm, two strokes from
 * the centre bell, heard only by them, out to a range (a setting), so a big village's centre can be found by ear.
 * Only the sound: the bell itself isn't rung (that would send the villagers indoors).
 */
final class BellCall {
    private BellCall() {
    }

    static void tick(MinecraftServer srv) {
        int range = LifeSettings.get().bellCallRange;
        if (range <= 0 || srv.getTickCount() % 20 != 0) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            if (!level.dimensionType().hasSkyLight()) {
                continue;
            }
            long tod = level.getDayTime() % 24000L, inHour = tod % 1000;
            // 8am is 2000, 6pm 12000; a stroke on the hour and another two seconds after
            if (tod < 2000 || tod >= 12060 || !(inHour < 20 || (inHour >= 40 && inHour < 60))) {
                continue;
            }
            try {
                call(level, p, range);
            } catch (RuntimeException ex) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] Bell call: {}", ex.toString());
            }
        }
    }

    private static void call(ServerLevel level, ServerPlayer p, int range) {
        BlockPos near = Crimes.bell(level, p.blockPosition(), range);
        if (near == null) {
            return;
        }
        BlockPos bell = Crimes.main(level, near);
        if (bell.distSqr(p.blockPosition()) > (double) range * range || visited(level, bell, p)
                || level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(48, 24, 48), Villager::isAlive).isEmpty()) {
            return;
        }
        p.connection.send(new ClientboundSoundPacket(BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundEvents.BELL_BLOCK),
                SoundSource.BLOCKS, bell.getX() + 0.5, bell.getY() + 0.5, bell.getZ() + 0.5, range / 16f, 1f,
                level.random.nextLong()));
    }

    private static boolean visited(ServerLevel level, BlockPos bell, ServerPlayer p) {
        List<String> seen = LifeState.data.ledgerSeen == null ? null : LifeState.data.ledgerSeen.get(p.getStringUUID());
        return seen != null && seen.contains(Builds.vkey(level, bell));
    }

    /** They've opened this village's Ledger: its bell stops calling to them. */
    static void opened(ServerLevel level, BlockPos bell, ServerPlayer p) {
        if (LifeState.data.ledgerSeen == null) {
            LifeState.data.ledgerSeen = new HashMap<>();
        }
        String vk = Builds.vkey(level, Crimes.main(level, bell));
        List<String> seen = LifeState.data.ledgerSeen.computeIfAbsent(p.getStringUUID(), k -> new ArrayList<>());
        if (!seen.contains(vk)) {
            seen.add(vk);
            LifeState.save();
        }
    }
}
