package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * A building going up gets scaffolding at its four corners, 2-5 high, just outside its walls: put up when work starts
 * (free, and only into open air), taken down when it's finished or called off. Players can't pull it down.
 */
final class Scaffolds {
    private Scaffolds() {
    }

    /** dimension|packed position of every piece up, for the break check. */
    private static Set<String> index;

    private static Set<String> index() {
        if (index == null) {
            index = new HashSet<>();
            for (Map.Entry<String, List<String>> en : LifeState.data.scaffolds.entrySet()) {
                index.addAll(en.getValue());
            }
        }
        return index;
    }

    static void clear() {
        index = null;
    }

    private static String at(ServerLevel level, BlockPos p) {
        return level.dimension().location() + "|" + p.asLong();
    }

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 100 != 0) {
            return;
        }
        Map<String, List<String>> up = LifeState.data.scaffolds;
        Set<String> going = new HashSet<>();
        for (Builds.Build b : LifeState.data.builds) {
            if (b.done || Builds.isAux(b) || b.next <= 0) {
                continue;
            }
            going.add(b.id);
            if (up.containsKey(b.id)) {
                continue;
            }
            ServerLevel level = levelOf(srv, b.dim);
            if (level == null) {
                continue;
            }
            BoundingBox box = Builds.box(level, b);
            if (box == null || !level.isLoaded(new BlockPos(box.minX(), b.oy, box.minZ()))
                    || !level.isLoaded(new BlockPos(box.maxX(), b.oy, box.maxZ()))) {
                continue;
            }
            List<String> placed = new ArrayList<>();
            Random r = new Random(b.id.hashCode());
            int[][] corners = {{box.minX() - 1, box.minZ() - 1}, {box.maxX() + 1, box.minZ() - 1},
                    {box.minX() - 1, box.maxZ() + 1}, {box.maxX() + 1, box.maxZ() + 1}};
            BlockState sc = Blocks.SCAFFOLDING.defaultBlockState().setValue(ScaffoldingBlock.DISTANCE, 0)
                    .setValue(ScaffoldingBlock.BOTTOM, false);
            for (int[] c : corners) {
                BlockPos base = footing(level, c[0], b.oy, c[1]);
                if (base == null) {
                    continue;
                }
                int h = 2 + r.nextInt(4);
                for (int i = 0; i < h; i++) {
                    BlockPos q = base.above(i);
                    if (!level.getBlockState(q).isAir()) {
                        break;
                    }
                    level.setBlock(q, sc, 3);
                    placed.add(at(level, q));
                }
            }
            up.put(b.id, placed);
            index().addAll(placed);
            LifeState.save();
        }
        // finished or called off: down it comes
        for (String id : new ArrayList<>(up.keySet())) {
            if (going.contains(id)) {
                continue;
            }
            List<String> placed = up.get(id);
            boolean all = true;
            for (int i = placed.size() - 1; i >= 0; i--) {
                String k = placed.get(i);
                int bar = k.lastIndexOf('|');
                ServerLevel level = levelOf(srv, k.substring(0, bar));
                BlockPos q = BlockPos.of(Long.parseLong(k.substring(bar + 1)));
                if (level == null || !level.isLoaded(q)) {
                    all = false;
                    continue;
                }
                if (level.getBlockState(q).is(Blocks.SCAFFOLDING)) {
                    level.setBlock(q, Blocks.AIR.defaultBlockState(), 3);
                }
                index().remove(k);
                placed.remove(i);
            }
            if (all) {
                up.remove(id);
            }
            LifeState.save();
        }
    }

    /** Open air on firm ground near the building's floor, or null. */
    private static BlockPos footing(ServerLevel level, int x, int y, int z) {
        for (int yy = y + 2; yy >= y - 4; yy--) {
            BlockPos q = new BlockPos(x, yy, z);
            if (level.getBlockState(q).isAir() && level.getBlockState(q.below()).isFaceSturdy(level, q.below(), Direction.UP)) {
                return q;
            }
        }
        return null;
    }

    private static ServerLevel levelOf(MinecraftServer srv, String dim) {
        for (ServerLevel l : srv.getAllLevels()) {
            if (l.dimension().location().toString().equals(dim)) {
                return l;
            }
        }
        return null;
    }

    /** Players (not in creative) can't pull the scaffolding down. */
    static void onBreak(net.neoforged.neoforge.event.level.BlockEvent.BreakEvent e) {
        if (e.getLevel() instanceof ServerLevel level && !e.getPlayer().isCreative() && e.getState().is(Blocks.SCAFFOLDING)
                && index().contains(at(level, e.getPos()))) {
            e.setCanceled(true);
        }
    }

    /** Nor blow it up. */
    static void onExplode(net.neoforged.neoforge.event.level.ExplosionEvent.Detonate e) {
        if (e.getLevel() instanceof ServerLevel level && !index().isEmpty()) {
            e.getAffectedBlocks().removeIf(q -> index().contains(at(level, q)));
        }
    }
}
