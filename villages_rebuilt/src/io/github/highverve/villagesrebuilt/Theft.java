package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.entity.player.PlayerContainerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;

/**
 * Taking things out of a chest (or barrel...) in a village while a villager watches costs regard; taking from the
 * chest by their own bed costs more. Containers players placed themselves are never counted, and putting things in
 * never is.
 */
final class Theft {
    record Opened(ResourceKey<Level> dim, List<BlockPos> at, long time) {
    }

    record Snapshot(ResourceKey<Level> dim, List<BlockPos> at, Map<Item, Integer> counts) {
    }

    private static final Map<UUID, Opened> CLICKED = new ConcurrentHashMap<>();
    private static final Map<UUID, Snapshot> OPEN = new ConcurrentHashMap<>();

    private Theft() {
    }

    static String key(Level level, BlockPos p) {
        return level.dimension().location() + "|" + p.getX() + "|" + p.getY() + "|" + p.getZ();
    }

    static void onPlace(BlockEvent.EntityPlaceEvent e) {
        if (e.getLevel().isClientSide() || !(e.getEntity() instanceof net.minecraft.world.entity.player.Player)
                || !(e.getLevel() instanceof Level level)) {
            return;
        }
        if (level.getBlockEntity(e.getPos()) instanceof Container) {
            LifeState.data.placedContainers.add(key(level, e.getPos()));
            LifeState.save();
        }
    }

    static void onBreak(BlockEvent.BreakEvent e) {
        if (!e.getLevel().isClientSide() && e.getLevel() instanceof Level level
                && LifeState.data.placedContainers.remove(key(level, e.getPos()))) {
            LifeState.save();
        }
    }

    static void onRightClick(PlayerInteractEvent.RightClickBlock e) {
        if (e.getLevel().isClientSide() || !LifeSettings.get().theft || !(e.getEntity() instanceof ServerPlayer p)) {
            return;
        }
        Level level = e.getLevel();
        BlockPos pos = e.getPos();
        if (!(level.getBlockEntity(pos) instanceof Container)) {
            return;
        }
        List<BlockPos> at = new ArrayList<>(List.of(pos));
        BlockState s = level.getBlockState(pos);
        if (s.getBlock() instanceof ChestBlock && s.hasProperty(ChestBlock.TYPE)
                && s.getValue(ChestBlock.TYPE) != net.minecraft.world.level.block.state.properties.ChestType.SINGLE) {
            at.add(pos.relative(ChestBlock.getConnectedDirection(s)));
        }
        CLICKED.put(p.getUUID(), new Opened(level.dimension(), at, level.getGameTime()));
    }

    static void onOpen(PlayerContainerEvent.Open e) {
        if (!(e.getEntity() instanceof ServerPlayer p)) {
            return;
        }
        Opened o = CLICKED.remove(p.getUUID());
        OPEN.remove(p.getUUID());
        if (o == null || p.level().getGameTime() - o.time() > 5 || !p.level().dimension().equals(o.dim())) {
            return;
        }
        for (BlockPos b : o.at()) {
            if (LifeState.data.placedContainers.contains(key(p.level(), b))) {
                return; // their own storage
            }
        }
        OPEN.put(p.getUUID(), new Snapshot(o.dim(), o.at(), count(p.level(), o.at())));
    }

    static void onClose(PlayerContainerEvent.Close e) {
        if (!(e.getEntity() instanceof ServerPlayer p)) {
            return;
        }
        Snapshot s = OPEN.remove(p.getUUID());
        if (s == null || !p.level().dimension().equals(s.dim())) {
            return;
        }
        Map<Item, Integer> now = count(p.level(), s.at());
        int taken = 0;
        Item most = null;
        int mostN = 0;
        for (Map.Entry<Item, Integer> en : s.counts().entrySet()) {
            int d = en.getValue() - now.getOrDefault(en.getKey(), 0);
            if (d > 0) {
                taken += d;
                if (d > mostN) {
                    mostN = d;
                    most = en.getKey();
                }
            }
        }
        if (taken > 0) {
            witnessed((ServerLevel) p.level(), p, s.at().get(0), new ItemStack(most).getHoverName().getString(), taken);
        }
    }

    private static Map<Item, Integer> count(Level level, List<BlockPos> at) {
        Map<Item, Integer> m = new HashMap<>();
        for (BlockPos b : at) {
            BlockEntity be = level.getBlockEntity(b);
            if (be instanceof Container c) {
                for (int i = 0; i < c.getContainerSize(); i++) {
                    ItemStack st = c.getItem(i);
                    if (!st.isEmpty()) {
                        m.merge(st.getItem(), st.getCount(), Integer::sum);
                    }
                }
            }
        }
        return m;
    }

    private static Optional<BlockPos> bed(Mob mob) {
        if (!(mob instanceof Villager v)) {
            return Optional.empty();
        }
        return v.getBrain().getMemory(MemoryModuleType.HOME).filter(g -> g.dimension().equals(v.level().dimension()))
                .map(GlobalPos::pos);
    }

    private static void witnessed(ServerLevel level, ServerPlayer p, BlockPos chest, String item, int taken) {
        List<Mob> near = level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(48),
                m -> m.isAlive() && (m instanceof AbstractVillager || GuardCompat.isGuard(m)));
        // only chests in a village (someone's bed nearby) count
        Mob owner = null;
        boolean village = false;
        for (Mob m : near) {
            Optional<BlockPos> b = bed(m);
            if (b.isPresent()) {
                double d = b.get().distSqr(chest);
                if (d < 32 * 32) {
                    village = true;
                }
                if (d < 8 * 8 && (owner == null || d < bed(owner).get().distSqr(chest))) {
                    owner = m;
                }
            }
        }
        if (!village) {
            return;
        }
        Mob speaker = null;
        boolean ownerSaw = false;
        for (Mob m : near) {
            if (m.isSleeping() || m.distanceTo(p) > 16 || !m.hasLineOfSight(p)) {
                continue;
            }
            if (m == owner) {
                Regard.adjustPersonal(m, p, -LifeSettings.get().theftOwnPenalty);
                ownerSaw = true;
                speaker = m;
            } else {
                Regard.adjust(m, p, -LifeSettings.get().theftSeenPenalty);
                if (!ownerSaw && (speaker == null || m.distanceTo(p) < speaker.distanceTo(p))) {
                    speaker = m;
                }
            }
        }
        if (speaker != null) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} saw {} take {} from a chest{}", speaker.getName().getString(),
                    p.getName().getString(), item, ownerSaw ? " (theirs)" : "");
            VillagesRebuiltApi.fire(speaker, p, ownerSaw ? "theft_own" : "theft_seen", item);
            Crimes.add(level, chest, p, 2 + Math.min(4, taken / 16), "stealing from a chest", false, false);
        }
    }

    static String itemId(Item i) {
        return BuiltInRegistries.ITEM.getKey(i).toString();
    }
}
