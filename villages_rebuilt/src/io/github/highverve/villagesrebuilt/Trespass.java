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
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/**
 * Walking into someone's home uninvited: at night, or by day when the owner is in and the doors are shut (after
 * lingering 15 s). The owner tells you to get out; still there 10 s later, they call the guards. Guests (regard 25+
 * with the owner) and people who live there are welcome.
 */
final class Trespass {
    private static final class T {
        UUID owner;
        long since, warnedAt = -1, last;
        int stage; // 0 noticed, 1 warned, 2 reported
    }

    private static final Map<UUID, T> STATE = new ConcurrentHashMap<>();

    private Trespass() {
    }

    static void clear() {
        STATE.clear();
    }

    private static BlockPos bedOf(Villager v, ServerLevel level) {
        if (!v.getBrain().hasMemoryValue(MemoryModuleType.HOME)) {
            return null;
        }
        Optional<GlobalPos> h = v.getBrain().getMemory(MemoryModuleType.HOME);
        return h.isPresent() && h.get().dimension().equals(level.dimension()) ? h.get().pos() : null;
    }

    private static boolean inside(BlockPos bed, BlockPos p) {
        return Math.abs(bed.getX() - p.getX()) <= 5 && Math.abs(bed.getZ() - p.getZ()) <= 5
                && Math.abs(bed.getY() - p.getY()) <= 3;
    }

    /**
     * Under a roof AND walled in: at least 3 of the 4 directions hit a wall within 6 blocks (an open doorway leaves
     * one side open). Standing outside under the eaves, by the door, doesn't count.
     */
    private static boolean indoors(ServerLevel level, BlockPos p) {
        if (level.canSeeSky(p.above())) {
            return false;
        }
        BlockPos eye = p.above();
        if (level.getBlockState(p).getBlock() instanceof DoorBlock) {
            return false; // in the doorway
        }
        int walls = 0;
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            for (int i = 1; i <= 6; i++) {
                BlockPos q = eye.relative(d, i);
                if (!level.getBlockState(q).getCollisionShape(level, q).isEmpty()) {
                    walls++;
                    break;
                }
            }
        }
        return walls >= 3;
    }

    /** Every door around the bed is shut (and there is one). */
    private static boolean doorsShut(ServerLevel level, BlockPos bed) {
        boolean any = false;
        for (BlockPos q : BlockPos.betweenClosed(bed.offset(-6, -2, -6), bed.offset(6, 2, 6))) {
            BlockState s = level.getBlockState(q);
            if (s.getBlock() instanceof DoorBlock && s.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER) {
                if (s.getValue(DoorBlock.OPEN)) {
                    return false;
                }
                any = true;
            }
        }
        return any;
    }

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 20 != 0 || !LifeSettings.get().trespassing) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            if (p.isCreative() || p.isSpectator() || !p.isAlive()) {
                continue;
            }
            ServerLevel level = p.serverLevel();
            long now = level.getGameTime();
            BlockPos pos = p.blockPosition();
            Villager owner = null;
            BlockPos ownerBed = null;
            if (indoors(level, pos)) {
                for (Villager v : level.getEntitiesOfClass(Villager.class, p.getBoundingBox().inflate(20, 8, 20),
                        v -> v.isAlive() && !v.isBaby())) {
                    BlockPos bed = bedOf(v, level);
                    if (bed != null && inside(bed, pos) && (ownerBed == null || bed.distSqr(pos) < ownerBed.distSqr(pos))) {
                        owner = v;
                        ownerBed = bed;
                    }
                }
            }
            boolean trespassing = false;
            if (owner != null && Regard.get(owner, p) < 25 && !livesThere(p, ownerBed) && !Rentals.guestNear(level, p, ownerBed)) {
                if (LifeState.night(level)) {
                    trespassing = owner.distanceToSqr(p) < 16 * 16;
                } else {
                    trespassing = owner.distanceToSqr(p) < 12 * 12 && indoors(level, owner.blockPosition())
                            && inside(ownerBed, owner.blockPosition()) && doorsShut(level, ownerBed);
                }
            }
            T s = STATE.get(p.getUUID());
            if (!trespassing) {
                if (s != null && now - s.last > (s.stage == 2 ? 2400 : 100)) {
                    STATE.remove(p.getUUID());
                }
                continue;
            }
            if (s == null || !s.owner.equals(owner.getUUID()) && s.stage < 2) {
                s = new T();
                s.owner = owner.getUUID();
                s.since = now;
                STATE.put(p.getUUID(), s);
            }
            s.last = now;
            if (!LifeState.night(level) && now - s.since < 300) {
                continue; // a moment's visit by day is fine
            }
            if (s.stage == 0) {
                if (owner.isSleeping()) {
                    owner.stopSleeping();
                }
                owner.getLookControl().setLookAt(p);
                s.stage = 1;
                s.warnedAt = now;
                Regard.adjust(owner, p, -2);
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} caught {} in their home", owner.getName().getString(),
                        p.getName().getString());
                VillagesRebuiltApi.fire(owner, p, "trespass_warn", "");
            } else if (s.stage == 1 && now - s.warnedAt >= 200) {
                s.stage = 2;
                Regard.adjust(owner, p, -4);
                Crimes.warn(level, pos, p, "trespassing");
                String why = Summons.call(owner, p, "they walked into my home and wouldn't leave");
                VillagesRebuiltApi.fire(owner, p, why == null ? "trespass_guards" : "trespass_angry", "");
            }
        }
    }

    private static boolean livesThere(ServerPlayer p, BlockPos bed) {
        Homes.Home h = Homes.of(p);
        return h != null && h.dim.equals(p.level().dimension().location().toString())
                && new BlockPos(h.x, h.y, h.z).distSqr(bed) < 8 * 8;
    }
}
