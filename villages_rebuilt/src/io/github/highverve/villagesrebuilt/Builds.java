package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/**
 * Villages grow. When a village has more villagers than beds (and fewer than maxNewHouses new houses), its
 * villagers build a vanilla house in the village's own style at the edge of town, door facing the village, block by
 * block over the day, and lay a path to it. The elder also takes commissions: pay for a small, medium or large
 * house, get a builder's stake, and set it where you want it (the door faces you). It becomes your home.
 */
final class Builds {
    static final class Build {
        String id, dim, template, owner = "", size = "", place, style;
        /** In a founded village: home, farm or job (a workshop). */
        String role = "";
        int bx, by, bz, ox, oy, oz, rot, next, total;
        List<int[]> fill = new ArrayList<>();
        boolean done;
        long started;
        /** Blocks each player put in with the Village Hammer (by UUID), and the villagers they worked beside. */
        Map<String, Integer> helped = new HashMap<>();
        List<String> crew = new ArrayList<>();
        /** An auxiliary structure: its design (a copy, kept with the order), and what Supplies is out of, if anything. */
        Auxiliary.Design aux;
        String need = "";
        /** Marked by a player in creative mode: built without taking anything from Supplies. */
        boolean free;
    }

    static final class Commission {
        String player, size, place, elder;
        int bx, by, bz, price, paid;
        /** Buying an empty house (Houses), rather than having one built. */
        String house;
    }

    private record Step(BlockPos pos, BlockState state, int kind) { // kind 0 clear, 1 foundation, 2 house
    }

    private static final class Tpl {
        int sx, sy, sz, volume;
        final List<BlockPos> pos = new ArrayList<>();
        final List<BlockState> states = new ArrayList<>();
        BlockPos door, jig;
        boolean jigEntrance;
        boolean bed;
        /** Beds (head halves) and whether it holds a workstation villagers can take a job at. */
        int beds;
        boolean job;
    }

    private static final class Work {
        UUID worker, helper;
        long nextAt, walkStart = -1, reachUntil;
    }

    static final String STAKE = "village_life_stake";
    private static final Rotation[] ROT = {Rotation.NONE, Rotation.CLOCKWISE_90, Rotation.CLOCKWISE_180,
            Rotation.COUNTERCLOCKWISE_90};
    private static final Random RNG = new Random();
    private static final Map<String, Tpl> TPL = new HashMap<>();
    private static final Map<String, List<Step>> STEPS = new HashMap<>();
    private static final Map<String, Work> WORK = new HashMap<>();
    private static final Map<UUID, Integer> BLOCKING = new HashMap<>();

    private record Hold(ServerLevel level, BlockPos at, BlockPos look, long until) {
    }

    private static final Map<UUID, Hold> HOLD = new HashMap<>();
    /** A held villager's progress toward the spot: {where last seen moving (packed), since (game time), helped down yet}. */
    private static final Map<UUID, long[]> HOLD_STILL = new HashMap<>();

    /** Kept somewhere for now (called to the bell, building, posing...). */
    static boolean held(UUID id) {
        return HOLD.containsKey(id);
    }

    /**
     * Keeps a worker (building or repairing) at the job for the next few seconds. Their own schedule keeps sending
     * them off to their workstation or to wander between blocks; those walks are turned back to the job.
     */
    static void keep(ServerLevel level, Villager v, BlockPos at) {
        keep(level, v, at, at);
    }

    /** Keep the worker near {@code at}, eyes on {@code look} (the block being worked on). */
    static void keep(ServerLevel level, Villager v, BlockPos at, BlockPos look) {
        HOLD.put(v.getUUID(), new Hold(level, at, look, level.getGameTime() + 100));
    }

    static void release(UUID id) {
        HOLD.remove(id);
    }

    /** What this villager is building, for the Ledger ("Building a small house"), or null. */
    static String doing(ServerLevel level, UUID id) {
        for (var en : WORK.entrySet()) {
            Work w = en.getValue();
            if (!id.equals(w.worker) && !id.equals(w.helper)) {
                continue;
            }
            for (Build b : all()) {
                if (b.id.equals(en.getKey())) {
                    BlockPos at = new BlockPos(b.bx, b.by, b.bz);
                    return "Building " + (!b.owner.isEmpty() ? "a house for " + ownerName(level, b.owner)
                            : "a " + plainName(b.template, b.style == null ? styleOf(level, at) : b.style));
                }
            }
            return "Building";
        }
        return null;
    }

    /** Natural ground left by worldgen (modded rock too): not in any structure, not built by the village. */
    private static boolean wild(ServerLevel level, BlockPos p, BlockState s) {
        if (s.hasBlockEntity() || inside(level, p)) {
            return false;
        }
        var sm = level.structureManager();
        for (var st : sm.getAllStructuresAt(p).keySet()) {
            if (sm.getStructureWithPieceAt(p, st).isValid()) {
                return false;
            }
        }
        return true;
    }

    static void hold(MinecraftServer srv) {
        if (HOLD.isEmpty() || srv.getTickCount() % 2 != 0) {
            return;
        }
        var it = HOLD.entrySet().iterator();
        while (it.hasNext()) {
            var en = it.next();
            Hold h = en.getValue();
            if (h.level().getGameTime() > h.until() || !(h.level().getEntity(en.getKey()) instanceof Villager v)
                    || !v.isAlive() || v.isSleeping()) {
                it.remove();
                HOLD_STILL.remove(en.getKey());
                continue;
            }
            var walk = v.getBrain().getMemory(MemoryModuleType.WALK_TARGET);
            boolean away = v.blockPosition().distSqr(h.at()) > 5 * 5;
            if (away) {
                unstick(h, v);
            } else {
                HOLD_STILL.remove(v.getUUID());
            }
            if (!away) {
                // close enough to work: stand still and watch the work, instead of starting and stopping little
                // strolls between blocks (that made them twitch back and forth)
                v.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                v.getNavigation().stop();
                v.getBrain().setMemory(MemoryModuleType.LOOK_TARGET,
                        new net.minecraft.world.entity.ai.behavior.BlockPosTracker(h.look()));
                v.getLookControl().setLookAt(h.look().getX() + 0.5, h.look().getY() + 0.5, h.look().getZ() + 0.5);
            } else if (walk.isEmpty() || walk.get().getTarget().currentBlockPosition().distSqr(h.at()) > 5 * 5) {
                v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(h.at(), 0.55f, 2));
            }
        }
    }

    /**
     * Called somewhere (the bell, a building) but not getting anywhere: stuck on a ledge their pathfinding won't drop
     * from, say. After 15 seconds without moving they're helped down to lower ground nearer the spot; after 45, they're
     * found there (as a villager stuck in a pit is found back at the bell).
     */
    private static void unstick(Hold h, Villager v) {
        if (!v.onGround() || v.isPassenger() || v.isLeashed() || v.isTrading()) {
            return;
        }
        ServerLevel level = h.level();
        long now = level.getGameTime();
        BlockPos f = v.blockPosition();
        long[] s = HOLD_STILL.get(v.getUUID());
        if (s == null || BlockPos.of(s[0]).distSqr(f) > 2) {
            HOLD_STILL.put(v.getUUID(), new long[] {f.asLong(), now, s == null ? 0 : s[2]});
            return;
        }
        if (s[2] == 0 && now - s[1] >= 300) {
            BlockPos down = ledgeDown(level, f, h.at());
            s[2] = 1;
            s[1] = now;
            if (down != null) {
                v.getNavigation().stop();
                v.teleportTo(down.getX() + 0.5, down.getY(), down.getZ() + 0.5);
                v.getBrain().eraseMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} couldn't get off a ledge at {}; helped down", v.getName().getString(),
                        f.toShortString());
                return;
            }
        }
        if (now - s[1] >= 900) {
            BlockPos to = standAt(level, h.at());
            HOLD_STILL.remove(v.getUUID());
            if (to != null) {
                v.getNavigation().stop();
                v.teleportTo(to.getX() + 0.5, to.getY(), to.getZ() + 0.5);
                v.getBrain().eraseMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} couldn't find a way from {}; found at {}", v.getName().getString(),
                        f.toShortString(), to.toShortString());
            }
        }
    }

    private static boolean standable(ServerLevel level, BlockPos q) {
        return level.getBlockState(q.below()).isFaceSturdy(level, q.below(), net.minecraft.core.Direction.UP)
                && level.getBlockState(q).getCollisionShape(level, q).isEmpty()
                && level.getBlockState(q.above()).getCollisionShape(level, q.above()).isEmpty()
                && level.getFluidState(q).isEmpty() && level.getFluidState(q.below()).isEmpty();
    }

    /** Lower ground within 3 blocks and 5 down, nearer the spot than they are now: off the ledge. */
    private static BlockPos ledgeDown(ServerLevel level, BlockPos f, BlockPos goal) {
        BlockPos best = null;
        double here = f.distSqr(goal);
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = -1; dy >= -5; dy--) {
                    BlockPos q = f.offset(dx, dy, dz);
                    if (standable(level, q) && q.distSqr(goal) < here && (best == null || q.distSqr(goal) < best.distSqr(goal))) {
                        best = q;
                    }
                }
            }
        }
        return best;
    }

    /** Somewhere to stand at or beside this spot. */
    private static BlockPos standAt(ServerLevel level, BlockPos at) {
        for (int r = 0; r <= 3; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    for (int dy : new int[] {0, -1, 1, -2, 2}) {
                        BlockPos q = at.offset(dx, dy, dz);
                        if (standable(level, q)) {
                            return q;
                        }
                    }
                }
            }
        }
        return null;
    }

    private Builds() {
    }

    static void clear() {
        HOLD.clear();
        HOLD_STILL.clear();
        RAISING.clear();
        STEPS.clear();
        WORK.clear();
        BLOCKING.clear();
        stakeClear();
        GENERATED.clear();
    }

    private static List<Build> all() {
        return LifeState.data.builds;
    }

    // ---------------------------------------------------------------- auxiliary structures

    /** Auxiliary structures ordered from players' designs, kept apart from the village's own buildings. */
    static List<Build> aux() {
        if (LifeState.data.auxBuilds == null) {
            LifeState.data.auxBuilds = new ArrayList<>();
        }
        return LifeState.data.auxBuilds;
    }

    private static List<Build> active() {
        List<Build> l = new ArrayList<>(all());
        l.addAll(aux());
        return l;
    }

    static boolean isAux(Build b) {
        return b.aux != null;
    }

    private static boolean sameVillage(Build a, Build b) {
        return a.dim.equals(b.dim) && new BlockPos(a.bx, a.by, a.bz).distSqr(new BlockPos(b.bx, b.by, b.bz)) < 16;
    }

    /** Waiting its turn: a house first, then auxiliary orders one at a time, oldest first. */
    private static boolean blocked(Build b) {
        if (!isAux(b)) {
            return ahead(b) != null;
        }
        for (Build o : all()) {
            if (!o.done && sameVillage(o, b)) {
                return true;
            }
        }
        // prison cells go ahead of the other auxiliary orders; within each, oldest first
        boolean cell = Auxiliary.isCell(b.aux), before = true;
        for (Build o : aux()) {
            if (o == b) {
                before = false;
                continue;
            }
            if (o.done || !sameVillage(o, b)) {
                continue;
            }
            boolean oc = Auxiliary.isCell(o.aux);
            if (cell ? oc && before : oc || before) {
                return true;
            }
        }
        return false;
    }

    static Build auxBuild(String id) {
        for (Build b : aux()) {
            if (b.id.equals(id)) {
                return b;
            }
        }
        return null;
    }

    private static boolean ofVillage(ServerLevel level, Build b, BlockPos bell) {
        return b.dim.equals(level.dimension().location().toString()) && bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) < 16;
    }

    /** How many auxiliary structures this village has still to build. */
    static int auxOrders(ServerLevel level, BlockPos bell) {
        int n = 0;
        for (Build b : aux()) {
            if (!b.done && ofVillage(level, b, bell)) {
                n++;
            }
        }
        return n;
    }

    /** The prison cells this village has marked and not yet built. */
    static List<Build> cellOrders(ServerLevel level, BlockPos bell) {
        List<Build> out = new ArrayList<>();
        for (Build b : aux()) {
            if (!b.done && Auxiliary.isCell(b.aux) && ofVillage(level, b, bell)) {
                out.add(b);
            }
        }
        return out;
    }

    /** Marks an auxiliary structure for the village to build ({@code p} null: the village marked it itself). */
    static Build orderAux(ServerLevel level, BlockPos bell, ServerPlayer p, Auxiliary.Design d, BlockPos origin, int rot) {
        Build b = new Build();
        b.id = UUID.randomUUID().toString();
        b.dim = level.dimension().location().toString();
        b.aux = d;
        b.template = "aux:" + b.id;
        b.owner = "";
        b.size = "aux";
        b.place = Standing.placeName(level, bell);
        b.bx = bell.getX();
        b.by = bell.getY();
        b.bz = bell.getZ();
        b.ox = origin.getX();
        b.oy = origin.getY();
        b.oz = origin.getZ();
        b.rot = rot;
        b.started = level.getGameTime();
        b.free = p == null || p.isCreative() || Auxiliary.isCell(d); // jail cells cost nothing
        aux().add(b);
        b.total = steps(level, b).size();
        LifeState.save();
        return b;
    }

    /** Puts an auxiliary order up all at once: villages that don't build (houses off) still get their jail cells. */
    static void buildNow(ServerLevel level, Build b) {
        for (Step s : steps(level, b)) {
            apply(level, s);
        }
        finishAux(level, b);
    }

    static void cancelAux(ServerLevel level, String id) {
        Build b = auxBuild(id);
        if (b == null) {
            return;
        }
        Work w = WORK.remove(b.id);
        if (w != null) {
            for (UUID u : new UUID[] {w.worker, w.helper}) {
                if (u != null) {
                    release(u);
                }
            }
        }
        STEPS.remove(b.id);
        TPL.remove(b.template);
        aux().remove(b);
        LifeState.save();
    }

    /** The red block of a marked design: outside its front, in the middle, at its foot. */
    static BlockPos auxHandle(Build b) {
        int w = b.rot % 2 == 0 ? b.aux.sx : b.aux.sz, d = b.rot % 2 == 0 ? b.aux.sz : b.aux.sx;
        return switch (b.rot) {
            case 1 -> new BlockPos(b.ox + w, b.oy, b.oz + d / 2);
            case 2 -> new BlockPos(b.ox + w / 2, b.oy, b.oz + d);
            case 3 -> new BlockPos(b.ox - 1, b.oy, b.oz + d / 2);
            default -> new BlockPos(b.ox + w / 2, b.oy, b.oz - 1);
        };
    }

    /** The marked design whose red block was clicked (or is aimed at), or null. */
    static Build auxAtHandle(ServerLevel level, ServerPlayer p, BlockPos clicked, net.minecraft.core.Direction face) {
        String dim = level.dimension().location().toString();
        for (Build b : aux()) {
            if (b.done || b.aux == null || !b.dim.equals(dim)) {
                continue;
            }
            BlockPos h = auxHandle(b);
            if (clicked != null && (clicked.equals(h) || face != null && clicked.relative(face).equals(h)) || aimedAt(p, h)) {
                return b;
            }
        }
        return null;
    }

    /** Outlines of what's marked and still to go in nearby, each with its red block. */
    static void auxOutline(ServerLevel level, ServerPlayer p, Outlines.Out out) {
        String dim = level.dimension().location().toString();
        for (Build b : aux()) {
            if (b.done || b.aux == null || !b.dim.equals(dim) || p.distanceToSqr(b.ox, b.oy, b.oz) > 64 * 64) {
                continue;
            }
            BlockPos h = auxHandle(b);
            out.add(h.getX(), h.getY(), h.getZ(), Outlines.REMOVE);
            List<Step> steps = steps(level, b);
            for (int i = b.next; i < steps.size(); i++) {
                Step s = steps.get(i);
                if (s.kind() == 2 && !same(level.getBlockState(s.pos()), s.state())) {
                    out.add(s.pos().getX(), s.pos().getY(), s.pos().getZ(), Outlines.PLACE);
                }
            }
        }
    }

    /** Would this design here share a block with one already marked? */
    static boolean auxOverlaps(ServerLevel level, BlockPos origin, int rot, Auxiliary.Design d) {
        String dim = level.dimension().location().toString();
        int w = rot % 2 == 0 ? d.sx : d.sz, dp = rot % 2 == 0 ? d.sz : d.sx;
        var mine = new net.minecraft.world.level.levelgen.structure.BoundingBox(origin.getX(), origin.getY(), origin.getZ(),
                origin.getX() + w - 1, origin.getY() + d.sy - 1, origin.getZ() + dp - 1);
        for (Build b : aux()) {
            if (b.done || b.aux == null || !b.dim.equals(dim)) {
                continue;
            }
            var box = box(level, b);
            if (box != null && box.intersects(mine)) {
                return true;
            }
        }
        return false;
    }

    /** Finished auxiliary structures here with a bed (a home) or a workstation: buildings of the village. */
    static List<Build> auxBuildings(ServerLevel level, BlockPos bell) {
        List<Build> out = new ArrayList<>();
        BlockPos main = Crimes.main(level, bell);
        for (Build b : aux()) {
            if (!b.done || b.aux == null || !b.dim.equals(level.dimension().location().toString())) {
                continue;
            }
            BlockPos bb = new BlockPos(b.bx, b.by, b.bz);
            if (bb.distSqr(bell) >= 16 && Crimes.main(level, bb).distSqr(main) >= 16) {
                continue;
            }
            Tpl t = tpl(level, b.template);
            if (t != null && (t.beds > 0 || t.job)) {
                out.add(b);
            }
        }
        return out;
    }

    private static boolean auxBuilding(ServerLevel level, Build b) {
        Tpl t = isAux(b) ? tpl(level, b.template) : null;
        return t != null && (t.beds > 0 || t.job);
    }

    static String itemName(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl == null ? id : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(rl).getDescription().getString();
    }

    /** The Ledger's rows for the auxiliary structures going up in this village. */
    static List<io.github.highverve.villagesrebuilt.ui.Net.Row> auxRows(ServerLevel level, BlockPos bell) {
        List<io.github.highverve.villagesrebuilt.ui.Net.Row> out = new ArrayList<>();
        for (Build b : aux()) {
            if (b.done || b.aux == null || !ofVillage(level, b, bell)) {
                continue;
            }
            String status;
            Work wk = WORK.get(b.id);
            if (blocked(b)) {
                status = "waiting its turn";
            } else if (b.need != null && !b.need.isEmpty()) {
                status = "waiting for " + itemName(b.need) + " in Supplies";
            } else {
                List<String> names = new ArrayList<>();
                if (wk != null) {
                    for (UUID u : new UUID[] {wk.worker, wk.helper}) {
                        if (u != null && level.getEntity(u) instanceof Villager v && v.isAlive()) {
                            names.add(v.getName().getString());
                        }
                    }
                }
                status = names.isEmpty() ? "waiting for a builder" : String.join(" and ", names) + " at work";
            }
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row(b.aux.name, percent(level, b) + "% done · " + status,
                    planBlocks(level, b.template), "Cancel", "aux:cancel:" + b.id, List.of(), List.of(), "aux:plan:" + b.id)
                    .withView(viewOf(level, b)));
        }
        return out;
    }

    /** The item the next block to go in needs and Supplies hasn't got, or null. */
    private static String shortOf(ServerLevel level, Build b, List<Step> steps) {
        BlockPos bell = new BlockPos(b.bx, b.by, b.bz);
        for (int i = b.next; i < steps.size(); i++) {
            Step s = steps.get(i);
            if (s.kind() != 2 || same(level.getBlockState(s.pos()), s.state())) {
                continue;
            }
            String id = Auxiliary.itemId(s.state());
            int n = b.free || Auxiliary.free(level, bell, s.state()) ? 0 : Auxiliary.cost(s.state());
            id = Lights.payId(level, bell, b, s.state(), id, n);
            return id != null && n > 0 && Storehouse.count(level, bell, id) < n ? id : null;
        }
        return null;
    }

    /** One block in: for an auxiliary structure, paid for from Supplies (and what was in the way goes there). */
    private static boolean place(ServerLevel level, Build b, Step s) {
        if (!isAux(b) || s.kind() != 2) {
            return apply(level, s);
        }
        BlockState now = level.getBlockState(s.pos());
        if (same(now, s.state())) {
            return true;
        }
        BlockPos bell = new BlockPos(b.bx, b.by, b.bz);
        String id = Auxiliary.itemId(s.state());
        int n = b.free || Auxiliary.free(level, bell, s.state()) ? 0 : Auxiliary.cost(s.state());
        id = Lights.payId(level, bell, b, s.state(), id, n);
        if (id != null && n > 0 && Storehouse.count(level, bell, id) < n) {
            b.need = id;
            return false;
        }
        if (level.getBlockEntity(s.pos()) instanceof net.minecraft.world.Container c) {
            net.minecraft.world.Containers.dropContents(level, s.pos(), c); // nothing kept in it is lost
        }
        if (!apply(level, s)) {
            return false;
        }
        b.need = "";
        if (id != null && n > 0) {
            Storehouse.take(level, bell, id, n);
        }
        if (!now.isAir() && !now.canBeReplaced() && now.getFluidState().isEmpty()) {
            String was = Auxiliary.itemId(now);
            if (was != null) {
                Storehouse.put(level, bell, was, 1);
            }
        }
        return true;
    }

    private static void finishAux(ServerLevel level, Build b) {
        thank(level, b);
        b.done = true;
        b.need = "";
        STEPS.remove(b.id);
        WORK.remove(b.id);
        if (Auxiliary.isCell(b.aux)) {
            Jails.cellBuilt(level, b); // part of the jail now
        }
        LifeState.save();
        if (Lights.isLight(b.aux)) { // one word when the last of them is up, not one for each
            boolean more = false;
            for (Build o : aux()) {
                more |= !o.done && Lights.isLight(o.aux) && ofVillage(level, o, new BlockPos(b.bx, b.by, b.bz));
            }
            if (!more) {
                for (ServerPlayer p : level.getEntitiesOfClass(ServerPlayer.class, new AABB(new BlockPos(b.bx, b.by, b.bz))
                        .inflate(160, 64, 160))) {
                    p.sendSystemMessage(Msg.of("**" + Msg.g(b.place) + "'s new lights are all up.**"));
                }
            }
        } else for (ServerPlayer p : level.getEntitiesOfClass(ServerPlayer.class, new AABB(new BlockPos(b.bx, b.by, b.bz))
                .inflate(160, 64, 160))) {
            p.sendSystemMessage(Msg.of("**The " + Msg.g(b.aux.name) + " in " + Msg.g(b.place) + " is finished!**"));
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] The {} was finished in {} at {}", b.aux.name, b.place,
                new BlockPos(b.ox, b.oy, b.oz).toShortString());
        // only a short history of finished ones is kept
        List<Build> done = aux().stream().filter(x -> x.done && !auxBuilding(level, x)).toList();
        for (int i = 0; i < done.size() - 20; i++) {
            aux().remove(done.get(i));
            TPL.remove(done.get(i).template);
        }
        LifeState.save();
    }

    /** An unfinished building in the same village that was started before this one, or null. */
    private static Build ahead(Build b) {
        BlockPos bell = new BlockPos(b.bx, b.by, b.bz);
        for (Build o : all()) {
            if (o == b) {
                return null;
            }
            if (!o.done && o.dim.equals(b.dim) && bell.distSqr(new BlockPos(o.bx, o.by, o.bz)) < 16) {
                return o;
            }
        }
        return null;
    }

    /** Is this villager already building somewhere other than {@code self}? */
    private static boolean engaged(UUID id, Work self) {
        for (Work o : WORK.values()) {
            if (o != self && (id.equals(o.worker) || id.equals(o.helper))) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- templates

    private static final List<String> VANILLA = List.of("plains", "desert", "savanna", "snowy", "taiga");
    private static List<String> styleList;

    /** A style's pool of a kind ("houses", "town_centers", "decor"): vanilla styles go by short name. */
    static String pool(String style, String kind) {
        if (!style.contains(":")) {
            return "minecraft:village/" + style + "/" + kind;
        }
        String id = style + "/" + kind;
        String alt = POOL_ALT.get(kind);
        if (alt != null && !poolExists(id) && poolExists(style + "/" + alt)) {
            return style + "/" + alt; // ChoiceTheorem's villages say "house" and "deco"
        }
        return id;
    }

    private static final Map<String, String> POOL_ALT = Map.of("houses", "house", "decor", "deco");

    private static boolean poolExists(String id) {
        var server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return server != null && rl != null && server.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL).containsKey(rl);
    }

    /** A house plan: "house" in its name, or any plan kept in a "house"/"houses" folder. */
    static boolean housePlan(String id) {
        int cut = id.lastIndexOf('/');
        return HOUSE_NAME.matcher(id).find() || cut > 0 && (id.substring(0, cut).endsWith("/house") || id.substring(0, cut).endsWith("/houses"));
    }

    /** The structure plans in a pool, in a fixed order. */
    private static List<String> poolPlans(ServerLevel level, String poolId) {
        List<String> out = new ArrayList<>();
        var pool = level.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL).get(ResourceLocation.parse(poolId));
        if (pool == null) {
            return out;
        }
        for (var el : pool.getShuffledTemplates(net.minecraft.util.RandomSource.create(1))) {
            var m = ELEMENT.matcher(el.toString());
            if (m.find() && !out.contains(m.group(1))) {
                out.add(m.group(1));
            }
        }
        return out;
    }

    /**
     * The village styles a charter can found: vanilla's five, then every modded village style that has a town
     * square with a bell and a pool of houses (camps, ruins, outposts and zombie villages left out).
     */
    static synchronized List<String> styles(ServerLevel level) {
        if (styleList != null) {
            return styleList;
        }
        List<String> modded = new ArrayList<>();
        var reg = level.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL);
        for (ResourceLocation id : reg.keySet()) {
            String path = id.getPath();
            if (!path.endsWith("/town_centers")) {
                continue;
            }
            String base = path.substring(0, path.length() - "/town_centers".length());
            if (id.getNamespace().equals("minecraft") && base.startsWith("village/") || id.getNamespace().equals("graveyard")
                    || base.matches(".*(piglin|trader|ruin|outpost|overrun|abandoned|zombie|pillager|illager).*")
                    || !poolExists(pool(id.getNamespace() + ":" + base, "houses"))) {
                continue;
            }
            boolean bell = false;
            for (String c : poolPlans(level, id.toString())) {
                Tpl t = tpl(level, c);
                if (t != null && t.states.stream().anyMatch(s -> s.getBlock() instanceof net.minecraft.world.level.block.BellBlock)) {
                    bell = true;
                    break;
                }
            }
            if (bell) {
                modded.add(id.getNamespace() + ":" + base);
            }
        }
        modded.sort(Comparator.comparing(Builds::styleLabel));
        List<String> out = new ArrayList<>(VANILLA);
        out.addAll(modded);
        styleList = out;
        VillagesRebuilt.LOG.info("[villages_rebuilt] Village styles for charters: {}", out);
        return out;
    }

    /** "kaisyn:village/birch_forest_romanian" -> "birch_forest_romanian"; "plains" -> "plains". */
    static String shortName(String style) {
        return style.substring(Math.max(style.lastIndexOf('/'), style.lastIndexOf(':')) + 1);
    }

    /** "Birch Forest Romanian", "Plains". */
    static String styleLabel(String style) {
        StringBuilder sb = new StringBuilder();
        for (String w : shortName(style).replaceAll("_village$", "").split("_")) {
            if (!w.isEmpty()) {
                sb.append(sb.length() > 0 ? " " : "").append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
            }
        }
        return sb.toString();
    }

    /** Which mod a style comes from, by name. */
    static String styleMod(String style) {
        if (!style.contains(":")) {
            return "Minecraft";
        }
        String ns = style.substring(0, style.indexOf(':'));
        return switch (ns) {
            case "kaisyn" -> "Towns and Towers";
            case "biomeswevegone" -> "Oh The Biomes We've Gone";
            case "natures_spirit" -> "Nature's Spirit";
            default -> net.neoforged.fml.ModList.get().getModContainerById(ns)
                    .map(c -> c.getModInfo().getDisplayName()).orElse(ns);
        };
    }

    /** Whether a style's villages grow on this land naturally (its structure spawns in this biome). */
    static boolean suits(ServerLevel level, BlockPos at, String style) {
        if (!style.contains(":")) {
            return style.equals(matchedStyle(level, at));
        }
        String ns = style.substring(0, style.indexOf(':')), sn = shortName(style);
        var biome = level.getBiome(at);
        for (var e : level.registryAccess().registryOrThrow(Registries.STRUCTURE).entrySet()) {
            var key = e.getKey().location();
            if (key.getNamespace().equals(ns) && key.getPath().contains(sn) && e.getValue().biomes().contains(biome)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, List<String>> styleBlocks;
    private static final java.nio.file.Path STYLE_BLOCKS = net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get()
            .resolve("villages_rebuilt").resolve("style_blocks.json");

    /** A stair, slab, wall or fence counts as the block it's made of. */
    private static Block baseBlock(Block b) {
        ResourceLocation id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b);
        String p = id.getPath();
        for (String suf : new String[] {"_stairs", "_slab", "_wall", "_fence_gate", "_fence", "_pressure_plate", "_button"}) {
            if (!p.endsWith(suf)) {
                continue;
            }
            String root = p.substring(0, p.length() - suf.length());
            for (String c : new String[] {root, root + "s", root + "_planks", root + "_block"}) {
                var o = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getOptional(
                        ResourceLocation.fromNamespaceAndPath(id.getNamespace(), c));
                if (o.isPresent() && o.get() != Blocks.AIR) {
                    return o.get();
                }
            }
        }
        return b;
    }

    /** A building material worth showing: a full block with an item, not ground, glass or a workstation. */
    private static boolean material(Block b) {
        BlockState s = b.defaultBlockState();
        String p = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b).getPath();
        return b.asItem() != Items.AIR && !(b instanceof net.minecraft.world.level.block.EntityBlock)
                && s.isCollisionShapeFullBlock(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                && !s.is(BlockTags.DIRT) && !s.is(BlockTags.SAND) && !s.is(Blocks.GRAVEL) && !s.is(Blocks.DIRT_PATH)
                && !s.is(Blocks.FARMLAND) && !s.is(Blocks.JIGSAW) && !s.is(Blocks.STRUCTURE_BLOCK) && !p.contains("glass")
                && !s.is(BlockTags.LEAVES);
    }

    /**
     * The five building blocks a style uses most (its houses and town squares counted block by block), as item ids,
     * most used first. Worked out once per set of mods and kept in config/villages_rebuilt/style_blocks.json.
     */
    static synchronized List<String> styleBlocks(ServerLevel level, String style) {
        String mods = String.valueOf(net.neoforged.fml.ModList.get().getMods().stream()
                .map(m -> m.getModId() + "@" + m.getVersion()).sorted().toList().hashCode());
        if (styleBlocks == null) {
            styleBlocks = new HashMap<>();
            try {
                if (java.nio.file.Files.exists(STYLE_BLOCKS)) {
                    Map<String, List<String>> read = new com.google.gson.Gson().fromJson(
                            java.nio.file.Files.readString(STYLE_BLOCKS),
                            new com.google.gson.reflect.TypeToken<Map<String, List<String>>>() { }.getType());
                    if (read != null && read.containsKey("#mods") && read.get("#mods").contains(mods)) {
                        styleBlocks.putAll(read);
                    }
                }
            } catch (Exception e) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] Couldn't read {}: {}", STYLE_BLOCKS, e.toString());
            }
            styleBlocks.put("#mods", List.of(mods));
        }
        List<String> have = styleBlocks.get(style);
        if (have != null) {
            return have;
        }
        Map<Block, Integer> count = new HashMap<>();
        List<String> plans = new ArrayList<>(poolPlans(level, pool(style, "town_centers")));
        List<String> houses = poolPlans(level, pool(style, "houses"));
        plans.addAll(houses.subList(0, Math.min(24, houses.size())));
        for (String id : plans) {
            Tpl t = tpl(level, id);
            if (t == null) {
                continue;
            }
            for (BlockState s : t.states) {
                Block b = baseBlock(s.getBlock());
                if (material(b)) {
                    count.merge(b, 1, Integer::sum);
                }
            }
        }
        List<String> out = count.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(5)
                .map(e -> net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(e.getKey().asItem()).toString())
                .toList();
        styleBlocks.put(style, out);
        try {
            java.nio.file.Files.createDirectories(STYLE_BLOCKS.getParent());
            java.nio.file.Files.writeString(STYLE_BLOCKS, new com.google.gson.GsonBuilder().setPrettyPrinting().create()
                    .toJson(new java.util.TreeMap<>(styleBlocks)));
        } catch (Exception e) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] Couldn't save {}: {}", STYLE_BLOCKS, e.toString());
        }
        return out;
    }

    /** The five building blocks a plan uses most, as item ids. */
    static List<String> planBlocks(ServerLevel level, String id) {
        Map<Block, Integer> count = new HashMap<>();
        Tpl t = tpl(level, id);
        if (t != null) {
            for (BlockState s : t.states) {
                Block b = baseBlock(s.getBlock());
                if (material(b)) {
                    count.merge(b, 1, Integer::sum);
                }
            }
        }
        return count.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(5)
                .map(e -> net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(e.getKey().asItem()).toString())
                .toList();
    }

    /**
     * What an Advisor can pick from on the request screen: a house, a farm, and each kind of workshop. Each option
     * is one exact plan (a house and a farm picked at random each time), so what's shown is what gets built.
     */
    /** How many buildings of these plans the village has finished. */
    private static int builtOf(ServerLevel level, BlockPos bell, List<String> ids) {
        String dim = level.dimension().location().toString();
        int n = 0;
        for (Build b : all()) {
            if (b.done && b.dim.equals(dim) && bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) < 16 && ids.contains(b.template)) {
                n++;
            }
        }
        return n;
    }

    /** " ✔" once one's been built here (" ✔ ×3" for more). */
    private static String tick(int n) {
        return n <= 0 ? "" : n == 1 ? " \u2714" : " \u2714 \u00d7" + n;
    }

    static List<io.github.highverve.villagesrebuilt.ui.Net.Option> wishOptions(ServerLevel level, BlockPos bell) {
        String st = styleOf(level, bell);
        Plans p = plans(level, st);
        List<io.github.highverve.villagesrebuilt.ui.Net.Option> out = new ArrayList<>();
        // each kind of home the style has (small, medium, large...), one of its plans picked
        java.util.TreeMap<String, List<String>> homes = new java.util.TreeMap<>();
        for (String h : p.homes()) {
            homes.computeIfAbsent(plainName(h, st), k -> new ArrayList<>()).add(h);
        }
        for (var e : homes.entrySet()) {
            String id = pickOf(e.getValue());
            Tpl t = tpl(level, id);
            int beds = t == null ? 0 : t.beds;
            String n = titleCase(e.getKey());
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Option("tpl:home:" + id,
                    (n.toLowerCase().contains("house") ? n : "House (" + n + ")") + tick(builtOf(level, bell, e.getValue())),
                    "A new home" + (beds > 0 ? ", with " + beds + (beds == 1 ? " bed" : " beds") : "")
                            + " for more villagers to move in.", planBlocks(level, id), blueprint(level, id)));
        }
        if (!p.farms().isEmpty()) {
            String id = pickOf(p.farms());
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Option("tpl:farm:" + id, "Farm (" + titleCase(plainName(id, st)) + ")"
                    + tick(builtOf(level, bell, p.farms())),
                    "Fields to feed the village; its composter gives a jobless villager work as a farmer.",
                    planBlocks(level, id), blueprint(level, id)));
        }
        java.util.TreeMap<String, List<String>> jobs = new java.util.TreeMap<>();
        for (String j : p.jobs()) {
            jobs.computeIfAbsent(plainName(j, st), k -> new ArrayList<>()).add(j);
        }
        for (var e : jobs.entrySet()) {
            String n = e.getKey(), id = pickOf(e.getValue());
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Option("tpl:job:" + id, titleCase(n) + tick(builtOf(level, bell, e.getValue())),
                    "A " + n + ": its workstation gives a jobless villager work.", planBlocks(level, id),
                    blueprint(level, id)));
        }
        return out;
    }

    /** A plan drawn flat from the front (the side with the door), the right side, and above, for the UI. */
    static io.github.highverve.villagesrebuilt.ui.Net.Blueprint blueprint(ServerLevel level, String id) {
        Tpl t = tpl(level, id);
        if (t == null || t.pos.isEmpty()) {
            return null;
        }
        int sx = t.sx, sy = t.sy, sz = t.sz;
        BlockPos dp = t.door != null ? t.door : t.jig;
        int face = 0; // which side the door is on: 0 north (-z), 1 east (+x), 2 south (+z), 3 west (-x)
        if (dp != null) {
            int[] dist = {dp.getZ(), sx - 1 - dp.getX(), sz - 1 - dp.getZ(), dp.getX()};
            for (int i = 1; i < 4; i++) {
                if (dist[i] < dist[face]) {
                    face = i;
                }
            }
        }
        int fw = face % 2 == 0 ? sx : sz, fd = face % 2 == 0 ? sz : sx;
        int[] front = new int[fw * sy], side = new int[fd * sy], top = new int[fw * fd];
        int[] frontD = new int[front.length], sideD = new int[side.length], topH = new int[top.length];
        java.util.Arrays.fill(frontD, Integer.MAX_VALUE);
        java.util.Arrays.fill(sideD, Integer.MAX_VALUE);
        java.util.Arrays.fill(topH, Integer.MIN_VALUE);
        List<String> blocks = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        Map<Block, Integer> index = new HashMap<>();
        for (int i = 0; i < t.pos.size(); i++) {
            BlockState s = t.states.get(i);
            if (s.isAir() || s.is(Blocks.STRUCTURE_VOID) || s.is(Blocks.JIGSAW) || s.is(Blocks.STRUCTURE_BLOCK)) {
                continue;
            }
            BlockPos p = t.pos.get(i);
            int x = p.getX(), y = p.getY(), z = p.getZ();
            // u: left to right as seen from the front; w: depth from the front
            int u, w;
            switch (face) {
                case 0 -> {
                    u = sx - 1 - x;
                    w = z;
                }
                case 1 -> {
                    u = sz - 1 - z;
                    w = sx - 1 - x;
                }
                case 2 -> {
                    u = x;
                    w = sz - 1 - z;
                }
                default -> {
                    u = z;
                    w = x;
                }
            }
            if (u < 0 || u >= fw || w < 0 || w >= fd || y < 0 || y >= sy) {
                continue;
            }
            Block b = s.getBlock();
            Integer bi = index.get(b);
            if (bi == null) {
                bi = blocks.size();
                index.put(b, bi);
                blocks.add(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b).toString());
                int col = s.getMapColor(level, BlockPos.ZERO).col;
                if (col == 0) {
                    col = 0xA8C8D8; // glass and such: pale blue
                }
                // toned toward the panel's warm parchment, so it sits in with the UI
                int r = ((col >> 16) & 0xFF) * 4 / 5 + 0xC8 / 5, gr = ((col >> 8) & 0xFF) * 4 / 5 + 0xB0 / 5,
                        bl = (col & 0xFF) * 4 / 5 + 0x88 / 5;
                colors.add(r << 16 | gr << 8 | bl);
            }
            int row = sy - 1 - y;
            int fi = row * fw + u;
            if (w < frontD[fi]) {
                frontD[fi] = w;
                front[fi] = (255 - w * 120 / Math.max(1, fd - 1)) << 16 | (bi + 1);
            }
            int sd = fw - 1 - u, si = row * fd + w;
            if (sd < sideD[si]) {
                sideD[si] = sd;
                side[si] = (255 - sd * 120 / Math.max(1, fw - 1)) << 16 | (bi + 1);
            }
            int ti = (fd - 1 - w) * fw + u;
            if (y > topH[ti]) {
                topH[ti] = y;
                top[ti] = (135 + y * 120 / Math.max(1, sy - 1)) << 16 | (bi + 1);
            }
        }
        return new io.github.highverve.villagesrebuilt.ui.Net.Blueprint(blocks, colors, fw, sy, front, fd, sy, side, fw, fd, top);
    }

    /** The blueprint for a building under way here (by id), or the one asked for next ("wish"). */
    static io.github.highverve.villagesrebuilt.ui.Net.Blueprint blueprintOf(ServerLevel level, BlockPos bell, String which) {
        if ("wish".equals(which)) {
            Wish w = LifeState.data.wishes.get(vkey(level, bell));
            return w == null ? null : blueprint(level, w.id);
        }
        if (which.startsWith("gen:")) {
            Generated g = generatedAt(level, bell, which.substring(4));
            return g == null ? null : blueprint(level, g.id());
        }
        for (Build b : active()) {
            if (b.id.equals(which)) {
                return blueprint(level, b.template);
            }
        }
        return null;
    }

    /** For the Ledger's look at one building's plan: title, status, size, beds, and the plan's id. */
    static List<String> planInfo(ServerLevel level, BlockPos bell, String which) {
        String tid = null, title = null, sub = "";
        if ("wish".equals(which)) {
            Wish w = LifeState.data.wishes.get(vkey(level, bell));
            if (w != null) {
                tid = w.id;
                title = titleCase(w.what.replaceFirst("^an? ", ""));
                sub = "Asked for by Advisor " + w.byName;
            }
        } else if (which.startsWith("gen:")) {
            Generated g = generatedAt(level, bell, which.substring(4));
            if (g != null) {
                tid = g.id();
                title = generatedName(g.id());
                sub = conditionWord(g.pct()) + (g.pct() >= 0 ? " · " + g.pct() + "% standing" : "") + " · built with the village";
            }
        } else {
            for (Build b : active()) {
                if (b.id.equals(which)) {
                    tid = b.template;
                    title = isAux(b) ? b.aux.name : !b.owner.isEmpty() ? "House for " + ownerName(level, b.owner)
                            : titleCase(plainName(b.template, b.style == null ? styleOf(level, bell) : b.style));
                    sub = percent(level, b) + "% done" + (ahead(b) != null ? " · waiting its turn" : "");
                }
            }
        }
        Tpl t = tid == null ? null : tpl(level, tid);
        if (t == null) {
            return List.of();
        }
        return List.of(title, sub, t.sx + " wide, " + t.sz + " deep, " + t.sy + " tall",
                (t.beds > 0 ? t.beds + (t.beds == 1 ? " bed" : " beds") : "No beds") + (t.job ? " · a workstation" : ""),
                tid);
    }

    /** How many plans a style's house pool holds. */
    /** The kinds of building a style has (homes, farms, workshops), by name: "Large House", "Temple". */
    static List<String> kinds(ServerLevel level, String style) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        try {
            Plans p = plans(level, style);
            for (List<String> l : List.of(p.homes(), p.farms(), p.jobs())) {
                for (String id : l) {
                    out.add(titleCase(plainName(id, style)));
                }
            }
        } catch (Exception e) {
            // no plans to read
        }
        return new ArrayList<>(out);
    }

    static int planCount(ServerLevel level, String style) {
        return poolPlans(level, pool(style, "houses")).size();
    }

    /** The style vanilla would build here, or null for land where no village grows. */
    static String matchedStyle(ServerLevel level, BlockPos at) {
        var b = level.getBiome(at);
        if (b.is(BiomeTags.HAS_VILLAGE_PLAINS)) {
            return "plains";
        }
        String s = style(level, at);
        return s.equals("plains") ? null : s;
    }

    static String style(ServerLevel level, BlockPos at) {
        var b = level.getBiome(at);
        if (b.is(BiomeTags.HAS_VILLAGE_DESERT)) {
            return "desert";
        } else if (b.is(BiomeTags.HAS_VILLAGE_SAVANNA)) {
            return "savanna";
        } else if (b.is(BiomeTags.HAS_VILLAGE_SNOWY)) {
            return "snowy";
        } else if (b.is(BiomeTags.HAS_VILLAGE_TAIGA)) {
            return "taiga";
        }
        return "plains";
    }

    private static final Map<String, List<String>> FOLDER_PLANS = new HashMap<>();
    private static final java.util.regex.Pattern ELEMENT = java.util.regex.Pattern.compile(
            "Left\\[([a-z0-9_.\\-]+:[a-z0-9_./\\-]+)\\]");
    private static final java.util.regex.Pattern HOUSE_NAME = java.util.regex.Pattern.compile(
            "[^/]*house[^/]*$");
    private static final java.util.regex.Pattern SIZE_WORD = java.util.regex.Pattern.compile(
            "(?:^|[_/])(small|tiny|little|medium|med|mid|large|big)(?:$|_)");
    private static final Map<String, Map<String, List<String>>> FOLDER_SIZES = new HashMap<>();

    /**
     * Where this village's own house plans live, e.g. "kaisyn:village/birch_forest_romanian/houses": the folder most of
     * its generated houses came from. Null for a village we can't read (then the vanilla plans for the biome are used).
     */
    static String folder(ServerLevel level, BlockPos bell) {
        var start = Crimes.village(level, bell);
        if (start == null) {
            return null;
        }
        Map<String, Integer> count = new HashMap<>();
        for (var piece : start.getPieces()) {
            if (!(piece instanceof net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece pp)) {
                continue;
            }
            var m = ELEMENT.matcher(pp.getElement().toString());
            if (!m.find()) {
                continue;
            }
            String id = m.group(1);
            int cut = id.lastIndexOf('/');
            if (cut > 0 && housePlan(id)) {
                count.merge(id.substring(0, cut), 1, Integer::sum);
            }
        }
        return count.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
    }

    /**
     * Every house plan (with a bed) in that folder, by size (small / medium / large). A plan whose name says its
     * size goes by its name; the rest are sorted by how big they are and split into thirds.
     */
    private static List<String> folderPlans(ServerLevel level, String folder, String kind) {
        Map<String, List<String>> bySize = FOLDER_SIZES.computeIfAbsent(folder, f -> {
            List<String> all = level.getServer().getStructureManager().listTemplates().map(ResourceLocation::toString)
                    .filter(id -> id.startsWith(f + "/") && id.indexOf('/', f.length() + 1) < 0
                            && (HOUSE_NAME.matcher(id.substring(f.length() + 1)).find() || f.endsWith("/house") || f.endsWith("/houses")))
                    .sorted().toList();
            Map<String, List<String>> m = new HashMap<>();
            List<String> unsized = new ArrayList<>();
            for (String id : all) {
                Tpl t = tpl(level, id);
                if (t == null || !t.bed) {
                    continue;
                }
                var sm = SIZE_WORD.matcher(id.substring(f.length() + 1));
                if (sm.find()) {
                    String w = sm.group(1);
                    String size = w.equals("small") || w.equals("tiny") || w.equals("little") ? "small"
                            : w.equals("large") || w.equals("big") ? "large" : "medium";
                    m.computeIfAbsent(size, k -> new ArrayList<>()).add(id);
                } else {
                    unsized.add(id);
                }
            }
            unsized.sort(Comparator.comparingInt(id -> tpl(level, id).volume));
            for (int i = 0; i < unsized.size(); i++) {
                String size = i * 3 < unsized.size() ? "small" : i * 3 < unsized.size() * 2 ? "medium" : "large";
                m.computeIfAbsent(size, k -> new ArrayList<>()).add(unsized.get(i));
            }
            VillagesRebuilt.LOG.info("[villages_rebuilt] House plans in {}: {}", f, m);
            return m;
        });
        return bySize.getOrDefault(kind, List.of());
    }

    /** The village's own plans of that size, or the vanilla ones for the biome when it has none. */
    private static List<String> templates(ServerLevel level, String folder, String style, String kind) {
        if (folder != null && !folder.startsWith("minecraft:")) {
            List<String> own = folderPlans(level, folder, kind);
            if (!own.isEmpty()) {
                return own;
            }
        }
        return kind.equals("large") ? List.of() : templates(style, kind);
    }

    private static List<String> templates(String style, String kind) {
        int n = switch (kind) {
            case "small" -> style.equals("taiga") ? 5 : 8;
            default -> switch (style) {
                case "snowy" -> 3;
                case "taiga" -> 4;
                default -> 2;
            };
        };
        List<String> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            out.add("minecraft:village/" + style + "/houses/" + style + "_" + (kind.equals("small") ? "small" : "medium")
                    + "_house_" + i);
        }
        return out;
    }

    static BlockState parseState(ServerLevel level, String s) {
        try {
            return BlockStateParser.parseForBlock(level.holderLookup(Registries.BLOCK), s, false).blockState();
        } catch (Exception e) {
            return Blocks.AIR.defaultBlockState();
        }
    }

    private static Tpl tpl(ServerLevel level, String id) {
        Tpl cached = TPL.get(id);
        if (cached != null) {
            return cached;
        }
        if (id.startsWith("aux:") || id.startsWith("auxd:")) {
            Auxiliary.Design d = null;
            if (id.startsWith("auxd:")) {
                d = Auxiliary.find(id.substring(5));
            } else {
                for (Build b : aux()) {
                    if (id.equals(b.template)) {
                        d = b.aux;
                    }
                }
            }
            if (d == null) {
                return null;
            }
            Tpl t = new Tpl();
            t.sx = d.sx;
            t.sy = d.sy;
            t.sz = d.sz;
            List<BlockState> pal = new ArrayList<>();
            for (String s : d.palette) {
                pal.add(parseState(level, s));
            }
            for (int y = 0; y < d.sy; y++) {
                for (int z = 0; z < d.sz; z++) {
                    for (int x = 0; x < d.sx; x++) {
                        int c = d.cells[(y * d.sz + z) * d.sx + x];
                        if (c < 0 || c >= pal.size() || pal.get(c).isAir() && !pal.get(c).is(Blocks.CAVE_AIR)) {
                            continue; // air in a design leaves whatever's there (cave air, as in a prison cell, clears it)
                        }
                        BlockState st = pal.get(c);
                        if (st.getBlock() instanceof BedBlock && st.getValue(BedBlock.PART) == BedPart.HEAD) {
                            t.bed = true;
                            t.beds++;
                        }
                        if (PoiTypes.forState(st).map(h -> h.is(net.minecraft.tags.PoiTypeTags.ACQUIRABLE_JOB_SITE)).orElse(false)) {
                            t.job = true;
                        }
                        t.pos.add(new BlockPos(x, y, z));
                        t.states.add(st);
                        t.volume++;
                    }
                }
            }
            if (id.startsWith("aux:")) {
                TPL.put(id, t);
            }
            return t;
        }
        Optional<StructureTemplate> st = level.getServer().getStructureManager().get(ResourceLocation.parse(id));
        if (st.isEmpty()) {
            return null;
        }
        CompoundTag tag = st.get().save(new CompoundTag());
        ListTag size = tag.getList("size", Tag.TAG_INT);
        ListTag palette = tag.contains("palette") ? tag.getList("palette", Tag.TAG_COMPOUND)
                : tag.getList("palettes", Tag.TAG_LIST).getList(0);
        List<BlockState> pal = new ArrayList<>();
        for (Tag t : palette) {
            pal.add(NbtUtils.readBlockState(level.holderLookup(Registries.BLOCK), (CompoundTag) t));
        }
        Tpl t = new Tpl();
        t.sx = size.getInt(0);
        t.sy = size.getInt(1);
        t.sz = size.getInt(2);
        for (Tag bt : tag.getList("blocks", Tag.TAG_COMPOUND)) {
            CompoundTag b = (CompoundTag) bt;
            ListTag p = b.getList("pos", Tag.TAG_INT);
            BlockPos pos = new BlockPos(p.getInt(0), p.getInt(1), p.getInt(2));
            BlockState s = pal.get(b.getInt("state"));
            if (s.is(Blocks.JIGSAW)) {
                // where the house meets the street: vanilla sets this at ground level
                boolean entrance = b.getCompound("nbt").getString("name").contains("building_entrance");
                if (t.jig == null || entrance && !t.jigEntrance) {
                    t.jig = pos;
                    t.jigEntrance = entrance;
                }
                s = parseState(level, b.getCompound("nbt").getString("final_state"));
            }
            if (s.is(Blocks.STRUCTURE_VOID) || s.is(Blocks.STRUCTURE_BLOCK) || s.is(Blocks.JIGSAW)) {
                continue;
            }
            if (s.getBlock() instanceof DoorBlock && s.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER
                    && (t.door == null || pos.getY() < t.door.getY())) {
                t.door = pos;
            }
            if (s.getBlock() instanceof BedBlock) {
                t.bed = true;
                if (s.getValue(BedBlock.PART) == BedPart.HEAD) {
                    t.beds++;
                }
            }
            if (PoiTypes.forState(s).map(h -> h.is(net.minecraft.tags.PoiTypeTags.ACQUIRABLE_JOB_SITE)).orElse(false)) {
                t.job = true;
            }
            if (!s.isAir()) {
                t.volume++;
            }
            t.pos.add(pos);
            t.states.add(s);
        }
        TPL.put(id, t);
        return t;
    }

    /** Picks a template: small/medium at random, large = plains big house or the roomiest medium house. */
    private static String pick(ServerLevel level, String folder, String style, String size, boolean needBed) {
        if (size.equals("large")) {
            List<String> big = new ArrayList<>(templates(level, folder, style, "large"));
            java.util.Collections.shuffle(big, RNG);
            for (String id : big) {
                if (tpl(level, id) != null) {
                    return id;
                }
            }
            if (style.equals("plains") && (folder == null || folder.startsWith("minecraft:"))) {
                return "minecraft:village/plains/houses/plains_big_house_1";
            }
            String best = null;
            int vol = -1;
            for (String id : templates(level, folder, style, "medium")) {
                Tpl t = tpl(level, id);
                if (t != null && t.volume > vol) {
                    best = id;
                    vol = t.volume;
                }
            }
            return best;
        }
        List<String> ids = new ArrayList<>(templates(level, folder, style, size));
        java.util.Collections.shuffle(ids, RNG);
        for (String id : ids) {
            Tpl t = tpl(level, id);
            if (t != null && (!needBed || t.bed)) {
                return id;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- geometry

    private static BlockPos rot(BlockPos p, int r, int sx, int sz) {
        return switch (r) {
            case 1 -> new BlockPos(sz - 1 - p.getZ(), p.getY(), p.getX());
            case 2 -> new BlockPos(sx - 1 - p.getX(), p.getY(), sz - 1 - p.getZ());
            case 3 -> new BlockPos(p.getZ(), p.getY(), sx - 1 - p.getX());
            default -> p;
        };
    }

    /** A design's block (x, y, z) turned r quarter turns clockwise, as a build places it. */
    static BlockPos turned(int x, int y, int z, int r, int sx, int sz) {
        return rot(new BlockPos(x, y, z), r, sx, sz);
    }

    private static int w(Tpl t, int r) {
        return r % 2 == 0 ? t.sx : t.sz;
    }

    private static int d(Tpl t, int r) {
        return r % 2 == 0 ? t.sz : t.sx;
    }

    /** The side the door is on, as a unit step (outward from the house). */
    private static int[] outward(Tpl t, int r) {
        if (t.door == null) {
            return new int[] {0, 1};
        }
        BlockPos dp = rot(t.door, r, t.sx, t.sz);
        double dx = dp.getX() - (w(t, r) - 1) / 2.0, dz = dp.getZ() - (d(t, r) - 1) / 2.0;
        return Math.abs(dx) > Math.abs(dz) ? new int[] {(int) Math.signum(dx), 0} : new int[] {0, dz >= 0 ? 1 : -1};
    }

    /** The rotation whose door faces most nearly along (dx, dz). */
    private static int pickRot(Tpl t, double dx, double dz) {
        int best = 0;
        double bestDot = -2;
        double len = Math.max(1e-6, Math.sqrt(dx * dx + dz * dz));
        for (int r = 0; r < 4; r++) {
            int[] o = outward(t, r);
            double dot = (o[0] * dx + o[1] * dz) / len;
            if (dot > bestDot) {
                bestDot = dot;
                best = r;
            }
        }
        return best;
    }

    /** Open natural ground a path may replace (modded rock and soil too), not part of anything built. */
    static boolean groundOk(ServerLevel level, BlockPos p, BlockState s) {
        if (s.isAir() || !s.getFluidState().isEmpty() || s.is(BlockTags.LOGS) || s.is(BlockTags.LEAVES)
                || s.is(BlockTags.REPLACEABLE) || s.is(BlockTags.FLOWERS) || s.is(BlockTags.SAPLINGS) || s.hasBlockEntity()) {
            return false;
        }
        return s.is(Blocks.DIRT_PATH) || natural(s) || s.isCollisionShapeFullBlock(level, p) && wild(level, p, s);
    }

    static BlockPos groundAtPublic(ServerLevel level, int x, int z) {
        return groundAt(level, x, z, false);
    }

    static int wallLimitOf(Settlements.Settlement st) {
        return wallLimit(st);
    }

    private static boolean natural(BlockState s) {
        return s.isAir() || s.is(BlockTags.REPLACEABLE) || s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS)
                || s.is(BlockTags.DIRT) || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.SAND)
                || s.is(Blocks.GRAVEL) || s.is(Blocks.SNOW) || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.SANDSTONE)
                || s.is(BlockTags.TERRACOTTA) || s.is(Blocks.CLAY) || s.is(BlockTags.FLOWERS) || s.is(BlockTags.SAPLINGS);
    }

    private record Site(int oy, String why) {
    }

    /**
     * Can this footprint (origin x/z, rotation) take the house? Growth wants gentle ground (3 blocks of slope);
     * commissions may dig into slopes (4 blocks). Both clear trees, but never build through anything built.
     */
    private static Site site(ServerLevel level, Tpl t, int r, int ox, int oz, boolean growth) {
        return site(level, t, r, ox, oz, growth, false);
    }

    /** @param center a town square: it sits with its bottom layer in the ground, as vanilla sets its town centers */
    private static Site site(ServerLevel level, Tpl t, int r, int ox, int oz, boolean growth, boolean center) {
        int w = w(t, r), d = d(t, r);
        if (!level.hasChunksAt(ox - 3, oz - 3, ox + w + 3, oz + d + 3)) {
            return new Site(0, "that ground isn't loaded");
        }
        Map<Integer, Integer> count = new HashMap<>();
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (int x = 0; x < w; x++) {
            for (int z = 0; z < d; z++) {
                // the ground under any tree: a village clears trees for a new house, as it does for a palisade
                BlockPos top = groundAt(level, ox + x, oz + z, false);
                BlockState s = level.getBlockState(top);
                if (!s.getFluidState().isEmpty()) {
                    // commissions build over the shallow edge of a pond (the foundation fills it in)
                    if (growth || !level.getBlockState(top.below(2)).getFluidState().isEmpty()) {
                        return new Site(0, "there's water in the way");
                    }
                }
                min = Math.min(min, top.getY());
                max = Math.max(max, top.getY());
                count.merge(top.getY(), 1, Integer::sum);
            }
        }
        if (max - min > (growth ? 3 : 4)) {
            return new Site(0, "the ground is too steep there");
        }
        int oy = count.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
        if (t.jig != null && !center) {
            // as vanilla does: the house's street connection (by the door) is one above the ground there, where
            // the street's own connection sits on top of its path
            BlockPos jp = rot(t.jig, r, t.sx, t.sz);
            int g = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    new BlockPos(ox + jp.getX(), 0, oz + jp.getZ())).getY() - 1;
            int byDoor = g + 1 - t.jig.getY();
            if (byDoor >= min - 2 && byDoor <= max + 2) {
                oy = byDoor;
            }
        }
        if (Jails.overlaps(level, ox - 2, oy - 1, oz - 2, ox + w + 1, oy + t.sy, oz + d + 1)) {
            return new Site(0, "the jail is in the way");
        }
        boolean anyPlaced = !LifeState.data.playerPlaced.isEmpty() || !LifeState.data.placedBlocks.isEmpty();
        for (int x = -2; x < w + 2; x++) {
            for (int z = -2; z < d + 2; z++) {
                boolean inside = x >= 0 && z >= 0 && x < w && z < d;
                // a palisade column there comes down for the house
                boolean palCol = inside && Palisades.colAt(level, ox + x, oz + z);
                for (int y = -1; y < t.sy; y++) {
                    BlockPos p = new BlockPos(ox + x, oy + y, oz + z);
                    if (anyPlaced && y <= 4 && (LifeState.data.playerPlaced.contains(Repairs.key(level, p))
                            || LifeState.data.placedBlocks.contains(Repairs.key(level, p)))) {
                        return new Site(0, "someone has built there");
                    }
                    if (!inside || palCol) {
                        continue;
                    }
                    BlockState s = level.getBlockState(p);
                    // the floor and foundation go down over ground, paths and fields, but never over anything built
                    boolean floorBuilt = y <= 0 && (s.is(Blocks.IRON_BARS) || !natural(s) && !s.is(Blocks.DIRT_PATH)
                            && !s.is(Blocks.FARMLAND) && !s.is(Blocks.MUD) && !wild(level, p, s));
                    if (level.getBlockEntity(p) != null || floorBuilt || y > 0 && !natural(s) && !wild(level, p, s)
                            || growth && y > 0 && !(s.isAir() || s.is(BlockTags.REPLACEABLE) || s.is(BlockTags.LEAVES)
                            || s.is(BlockTags.LOGS) || s.is(Blocks.SNOW) // trees are felled for the house
                            || y <= 3 && natural(s) // dug into the hillside, as commissions are
                            || s.getCollisionShape(level, p).isEmpty() && s.getFluidState().isEmpty())) { // plants
                        return new Site(0, "the " + s.getBlock().getName().getString() + " at " + p.toShortString()
                                + " is in the way");
                    }
                }
                if (inside && (x + z) % 2 == 0 && (Repairs.villagePiece(level, new BlockPos(ox + x, oy, oz + z))
                        || Repairs.villagePiece(level, new BlockPos(ox + x, oy + 2, oz + z)))) {
                    return new Site(0, "that's on top of the village's own buildings or streets");
                }
            }
        }
        String dim = level.dimension().location().toString();
        for (Build b : all()) {
            Tpl bt = tpl(level, b.template);
            if (bt == null || !b.dim.equals(dim)) {
                continue;
            }
            int bw = w(bt, b.rot), bd = d(bt, b.rot);
            if (ox < b.ox + bw + 3 && ox + w + 3 > b.ox && oz < b.oz + bd + 3 && oz + d + 3 > b.oz) {
                return new Site(0, "that's too close to another new house");
            }
        }
        return new Site(oy, null);
    }

    /** Somewhere along the village's edge: near its streets and houses, but not on them. */
    private static boolean nearVillage(ServerLevel level, Tpl t, int r, int ox, int oy, int oz) {
        int w = w(t, r), d = d(t, r);
        for (int ring = 3; ring <= 9; ring += 3) {
            for (int x = -ring; x < w + ring; x += 2) {
                for (int z : new int[] {-ring, d + ring - 1}) {
                    if (Repairs.villagePiece(level, new BlockPos(ox + x, oy, oz + z))) {
                        return true;
                    }
                }
            }
            for (int z = -ring; z < d + ring; z += 2) {
                for (int x : new int[] {-ring, w + ring - 1}) {
                    if (Repairs.villagePiece(level, new BlockPos(ox + x, oy, oz + z))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- founding a village

    record Founded(BlockPos bell, String why) {
    }

    private static boolean force;

    private static List<String> centers(ServerLevel level, String style) {
        if (style.contains(":")) {
            List<String> ids = poolPlans(level, pool(style, "town_centers"));
            java.util.Collections.shuffle(ids, RNG);
            return ids;
        }
        List<String> out = new ArrayList<>();
        switch (style) {
            case "desert" -> {
                for (int i = 1; i <= 3; i++) {
                    out.add("desert_meeting_point_" + i);
                }
            }
            case "savanna" -> {
                for (int i = 1; i <= 4; i++) {
                    out.add("savanna_meeting_point_" + i);
                }
            }
            case "snowy" -> {
                for (int i = 1; i <= 3; i++) {
                    out.add("snowy_meeting_point_" + i);
                }
            }
            case "taiga" -> {
                for (int i = 1; i <= 2; i++) {
                    out.add("taiga_meeting_point_" + i);
                }
            }
            default -> {
                out.add("plains_fountain_01");
                for (int i = 1; i <= 3; i++) {
                    out.add("plains_meeting_point_" + i);
                }
            }
        }
        List<String> ids = new ArrayList<>();
        for (String n : out) {
            ids.add("minecraft:village/" + style + "/town_centers/" + n);
        }
        java.util.Collections.shuffle(ids, RNG);
        return ids;
    }

    /** The charter's moment: the biome's town square, bell and all, set down at once near {@code at}. */
    static Founded found(ServerLevel level, BlockPos at, ServerPlayer p, String name, String style) {
        String why = null;
        int[][] offsets = searchOffsets(6);
        int tries = 0;
        for (String plan : centers(level, style)) {
            Tpl t = tpl(level, plan);
            if (t == null) {
                continue;
            }
            BlockPos bellRel = null;
            for (int i = 0; i < t.pos.size(); i++) {
                if (t.states.get(i).getBlock() instanceof net.minecraft.world.level.block.BellBlock) {
                    bellRel = t.pos.get(i);
                    break;
                }
            }
            if (bellRel == null) {
                continue;
            }
            for (int[] off : offsets) {
                for (int rr = 0; rr < 4; rr++) {
                    if (++tries > 1200) {
                        return new Founded(null, why == null ? "there's no room" : why);
                    }
                    int ox = at.getX() + off[0] - w(t, rr) / 2, oz = at.getZ() + off[1] - d(t, rr) / 2;
                    Site s = site(level, t, rr, ox, oz, false, true);
                    if (s.why() != null) {
                        if (why == null) {
                            why = s.why();
                        }
                        continue;
                    }
                    BlockPos bell = rot(bellRel, rr, t.sx, t.sz).offset(ox, s.oy(), oz);
                    Settlements.add(level, bell, p, name, style);
                    Build b = start(level, bell, plan, t, rr, ox, s.oy(), oz, style, "", "center");
                    placeNow(level, b);
                    return new Founded(bell, null);
                }
            }
        }
        return new Founded(null, why == null ? "there's no room" : why);
    }

    /** The ground the land itself has around a build (its most common top block), grass if unsure. */
    private static BlockState localGround(ServerLevel level, Build b) {
        Map<BlockState, Integer> count = new HashMap<>();
        net.minecraft.world.level.levelgen.structure.BoundingBox box = box(level, b);
        if (box != null) {
            for (int x = box.minX() - 4; x <= box.maxX() + 4; x += 2) {
                for (int z = box.minZ() - 4; z <= box.maxZ() + 4; z += 2) {
                    if (box.isInside(new BlockPos(x, box.minY() + 1, z))) {
                        continue;
                    }
                    BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, new BlockPos(x, 0, z)).below();
                    BlockState st = level.getBlockState(top);
                    if (natural(st) && !st.isAir() && !st.is(BlockTags.LOGS) && !st.is(BlockTags.LEAVES)
                            && st.isSolidRender(level, top)) {
                        count.merge(st, 1, Integer::sum);
                    }
                }
            }
        }
        return count.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey)
                .orElse(Blocks.GRASS_BLOCK.defaultBlockState());
    }

    /** Every step of a build at once (no builders): used for the town square on founding day. */
    private static void placeNow(ServerLevel level, Build b) {
        List<Step> steps = steps(level, b);
        BlockState local = localGround(level, b);
        force = true;
        try {
            for (Step s : steps) {
                if (s.kind() == 2 && (s.state().is(Blocks.GRASS_BLOCK) || s.state().is(Blocks.DIRT))) {
                    // the plan's plain grass and dirt: keep the land's own ground (podzol, sand, snow...) instead
                    BlockState now = level.getBlockState(s.pos());
                    if (!now.isAir() && natural(now) && !now.is(BlockTags.LEAVES) && !now.is(BlockTags.LOGS)
                            && now.getFluidState().isEmpty()) {
                        continue;
                    }
                    apply(level, new Step(s.pos(), s.state().is(Blocks.GRASS_BLOCK) ? local : s.state(), 2));
                    continue;
                }
                apply(level, s);
            }
        } finally {
            force = false;
        }
        b.next = steps.size();
        b.done = true;
        STEPS.remove(b.id);
        WORK.remove(b.id);
        net.minecraft.world.level.levelgen.structure.BoundingBox box = box(level, b);
        if (box != null) {
            // anyone now stuck inside the new stonework: up on top
            for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, AABB.of(box).inflate(1))) {
                if (!level.noCollision(e)) {
                    BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, e.blockPosition());
                    e.teleportTo(e.getX(), top.getY(), e.getZ());
                }
            }
        }
        LifeState.save();
    }

    private static Build start(ServerLevel level, BlockPos bell, String id, Tpl t, int r, int ox, int oy, int oz,
            String style, String owner, String size) {
        // players' palisades and paths on the ground give way to the house
        int gw = w(t, r), gd = d(t, r);
        for (int x = ox; x < ox + gw; x++) {
            for (int z = oz; z < oz + gd; z++) {
                if (Palisades.colAt(level, x, z)) {
                    Palisades.giveWay(level, x, z);
                }
            }
        }
        Paths.giveWay(level, ox, oz, ox + gw - 1, oz + gd - 1);
        // trees standing on the plot are felled (their leaves outside it fall away on their own)
        for (int x = ox; x < ox + gw; x++) {
            for (int z = oz; z < oz + gd; z++) {
                groundAt(level, x, z, true);
            }
        }
        Build b = new Build();
        b.id = UUID.randomUUID().toString();
        b.dim = level.dimension().location().toString();
        b.template = id;
        b.style = style;
        b.owner = owner;
        b.size = size;
        b.place = Standing.placeName(level, bell);
        b.bx = bell.getX();
        b.by = bell.getY();
        b.bz = bell.getZ();
        b.ox = ox;
        b.oy = oy;
        b.oz = oz;
        b.rot = r;
        b.started = level.getGameTime();
        // foundation: fill under the floor down to solid ground (at most 6 deep)
        for (int i = 0; i < t.pos.size(); i++) {
            BlockPos p = t.pos.get(i);
            if (p.getY() != 0 || t.states.get(i).isAir()) {
                continue;
            }
            BlockPos at = rot(p, r, t.sx, t.sz).offset(ox, oy, oz);
            for (int y = 1; y <= 6; y++) {
                BlockPos q = at.below(y);
                BlockState s = level.getBlockState(q);
                if (!(s.isAir() || s.is(BlockTags.REPLACEABLE) || !s.getFluidState().isEmpty())) {
                    break;
                }
                b.fill.add(new int[] {q.getX(), q.getY(), q.getZ()});
            }
        }
        b.total = steps(level, b).size();
        all().add(b);
        LifeState.save();
        return b;
    }

    // ---------------------------------------------------------------- building

    private static List<Step> steps(ServerLevel level, Build b) {
        List<Step> cached = STEPS.get(b.id);
        if (cached != null) {
            return cached;
        }
        Tpl t = tpl(level, b.template);
        List<Step> out = new ArrayList<>();
        if (t == null) {
            return out;
        }
        List<Step> clears = new ArrayList<>(), places = new ArrayList<>(), fills = new ArrayList<>();
        BlockState filler = b.style != null && b.style.equals("desert") ? Blocks.SANDSTONE.defaultBlockState()
                : Blocks.DIRT.defaultBlockState();
        for (int i = 0; i < t.pos.size(); i++) {
            BlockPos at = rot(t.pos.get(i), b.rot, t.sx, t.sz).offset(b.ox, b.oy, b.oz);
            BlockState s = t.states.get(i);
            if (s.isAir()) {
                clears.add(new Step(at, s, 0));
            } else {
                places.add(new Step(at, s.rotate(ROT[b.rot]), 2));
            }
        }
        for (int[] f : b.fill) {
            fills.add(new Step(new BlockPos(f[0], f[1], f[2]), filler, 1));
        }
        clears.sort(Comparator.comparingInt((Step s) -> -s.pos().getY()));
        fills.sort(Comparator.comparingInt((Step s) -> s.pos().getY()));
        places.sort(Comparator.comparingInt((Step s) -> s.pos().getY() * 2 + (s.state().canOcclude() ? 0 : 1)));
        out.addAll(clears);
        out.addAll(fills);
        out.addAll(places);
        STEPS.put(b.id, out);
        return out;
    }

    /**
     * Nobody standing where a block goes. Villagers in the way are asked to step aside (and, after ten seconds,
     * moved); a player in the way just means waiting.
     */
    /** Open ground a few blocks from pos (away first), near its height: not on a roof, a tree or in leaves. */
    private static BlockPos safeSpot(ServerLevel level, BlockPos pos, Vec3 away) {
        double base = Math.atan2(away.z, away.x);
        for (int dist = 3; dist <= 8; dist++) {
            for (int k = 0; k < 8; k++) {
                double a = base + (k % 2 == 0 ? 1 : -1) * ((k + 1) / 2) * Math.PI / 4;
                int x = pos.getX() + (int) Math.round(Math.cos(a) * dist), z = pos.getZ() + (int) Math.round(Math.sin(a) * dist);
                for (int dy = 0; dy <= 6; dy++) {
                    for (int sign : new int[] {1, -1}) {
                        if (dy == 0 && sign == -1) {
                            continue;
                        }
                        BlockPos feet = new BlockPos(x, pos.getY() + dy * sign, z);
                        BlockState below = level.getBlockState(feet.below());
                        if (below.isFaceSturdy(level, feet.below(), net.minecraft.core.Direction.UP)
                                && !below.is(BlockTags.LEAVES) && !below.is(BlockTags.LOGS)
                                && level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                                && level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()
                                && level.getFluidState(feet).isEmpty() && !inside(level, feet)) {
                            return feet;
                        }
                    }
                }
            }
        }
        return level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                BlockPos.containing(pos.getX() + 0.5 + away.x * 4, pos.getY(), pos.getZ() + 0.5 + away.z * 4));
    }

    static boolean clearSpot(ServerLevel level, BlockPos pos) {
        if (force) {
            return true; // a town square set down all at once: anyone in the way is lifted out afterwards
        }
        List<LivingEntity> in = level.getEntitiesOfClass(LivingEntity.class, new AABB(pos));
        if (in.isEmpty()) {
            return true;
        }
        for (LivingEntity e : in) {
            if (e instanceof Player) {
                return false;
            }
            Vec3 away = e.position().subtract(pos.getCenter()).multiply(1, 0, 1);
            if (away.lengthSqr() < 0.01) {
                away = new Vec3(1, 0, 0);
            }
            away = away.normalize();
            BlockPos to = safeSpot(level, pos, away);
            int n = BLOCKING.merge(e.getUUID(), 1, Integer::sum);
            if (n > 10 && e instanceof Mob m) {
                BLOCKING.remove(e.getUUID());
                m.teleportTo(to.getX() + 0.5, to.getY(), to.getZ() + 0.5);
            } else if (e instanceof Villager v) {
                v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(to, 0.6f, 0));
            } else if (e instanceof Mob m) {
                m.getNavigation().moveTo(to.getX() + 0.5, to.getY(), to.getZ() + 0.5, 1.0);
            }
        }
        if (BLOCKING.size() > 200) {
            BLOCKING.clear();
        }
        return false;
    }

    private static boolean apply(ServerLevel level, Step s) {
        BlockState now = level.getBlockState(s.pos());
        switch (s.kind()) {
            case 0 -> {
                if (!now.isAir() && level.getBlockEntity(s.pos()) == null) {
                    level.setBlock(s.pos(), Blocks.AIR.defaultBlockState(), 3);
                }
                return true;
            }
            case 1 -> {
                if (now.isAir() || now.is(BlockTags.REPLACEABLE) || !now.getFluidState().isEmpty()) {
                    if (!clearSpot(level, s.pos())) {
                        return false;
                    }
                    level.setBlock(s.pos(), s.state(), 3);
                }
                return true;
            }
            default -> {
                if (same(now, s.state())) {
                    return true;
                }
                if (s.state().canOcclude() && !clearSpot(level, s.pos())) {
                    return false;
                }
                BlockState st = s.state();
                if (st.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
                    BlockPos other = st.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER
                            ? s.pos().above() : s.pos().below();
                    level.setBlock(s.pos(), st, 2);
                    level.setBlock(other, st.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF,
                            st.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER
                                    ? DoubleBlockHalf.UPPER : DoubleBlockHalf.LOWER), 2);
                } else if (st.getBlock() instanceof BedBlock) {
                    var f = st.getValue(BedBlock.FACING);
                    BlockPos other = st.getValue(BedBlock.PART) == BedPart.FOOT ? s.pos().relative(f) : s.pos().relative(f.getOpposite());
                    level.setBlock(s.pos(), st, 2);
                    level.setBlock(other, st.setValue(BedBlock.PART,
                            st.getValue(BedBlock.PART) == BedPart.FOOT ? BedPart.HEAD : BedPart.FOOT), 3);
                } else if (st.getBlock() instanceof net.minecraft.world.level.block.CrossCollisionBlock) {
                    level.setBlock(s.pos(), Block.updateFromNeighbourShapes(st, level, s.pos()), 2);
                } else {
                    level.setBlock(s.pos(), st, 2);
                }
                return true;
            }
        }
    }

    /** The block wanted is there: bars, panes and fences count however they've joined up with what's round them. */
    private static boolean same(BlockState now, BlockState want) {
        return now.equals(want) || now.getBlock() == want.getBlock()
                && want.getBlock() instanceof net.minecraft.world.level.block.CrossCollisionBlock;
    }

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 5 != 0 || !LifeSettings.get().houses) {
            return;
        }
        if (srv.getTickCount() % 200 == 0) {
            // founded villages every minute (every ten seconds on their first day), the rest every five
            grow(srv, srv.getTickCount() % 6000 == 0, srv.getTickCount() % 1200 == 0);
        }
        for (Build b : active()) {
            if (b.done || blocked(b)) {
                continue; // one building at a time in each village: the rest wait their turn
            }
            ServerLevel level = null;
            for (ServerLevel l : srv.getAllLevels()) {
                if (l.dimension().location().toString().equals(b.dim)) {
                    level = l;
                }
            }
            if (level == null) {
                continue;
            }
            BlockPos site = new BlockPos(b.ox, b.oy, b.oz);
            long tod = level.getDayTime() % 24000L, now = level.getGameTime();
            boolean off = tod < 1000 || tod > Threats.workEnd(level, new BlockPos(b.bx, b.by, b.bz)) || level.isRainingAt(site.above(8));
            if (off && Settlements.dayOne(level, new BlockPos(b.bx, b.by, b.bz))) {
                off = false; // a new village's first day: rain or dark, the work goes on
            }
            if (off || !level.hasChunkAt(site)
                    || Events.gathering(level, new BlockPos(b.bx, b.by, b.bz))
                    || level.getNearestPlayer(b.ox, b.oy, b.oz, 128, false) == null) {
                continue;
            }
            build(level, b, site, now);
        }
    }

    private static void build(ServerLevel level, Build b, BlockPos site, long now) {
        Work w = WORK.computeIfAbsent(b.id, k -> new Work());
        if (now < w.nextAt) {
            return;
        }
        List<Step> steps = steps(level, b);
        if (b.next >= steps.size()) {
            finish(level, b);
            return;
        }
        if (isAux(b)) {
            // out of something in Supplies: the builders down tools until it's stocked
            String need = shortOf(level, b, steps);
            b.need = need == null ? "" : need;
            if (need != null) {
                for (UUID id : new UUID[] {w.worker, w.helper}) {
                    if (id != null) {
                        release(id);
                    }
                }
                w.worker = null;
                w.helper = null;
                w.nextAt = now + 200;
                return;
            }
        }
        if (!Settlements.dayOne(level, new BlockPos(b.bx, b.by, b.bz)) && Works.ready(level, new BlockPos(b.bx, b.by, b.bz))) {
            // what the player marked (a palisade, say) comes first: the builders down tools and go to it
            for (UUID id : new UUID[] {w.worker, w.helper}) {
                if (id != null) {
                    release(id);
                }
            }
            w.worker = null;
            w.helper = null;
            w.nextAt = now + 100;
            return;
        }
        Villager worker = w.worker != null && level.getEntity(w.worker) instanceof Villager v && v.isAlive()
                && !Social.busy(v) && !engaged(v.getUUID(), w) && !Works.crewing(v.getUUID()) ? v : null;
        if (worker == null) {
            w.worker = null;
            for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(site).inflate(64, 24, 64),
                    v -> v.isAlive() && !v.isBaby() && !Social.busy(v) && !engaged(v.getUUID(), w)
                            && !Works.crewing(v.getUUID()))) {
                boolean mason = v.getVillagerData().getProfession() == VillagerProfession.MASON;
                boolean bestMason = worker != null && worker.getVillagerData().getProfession() == VillagerProfession.MASON;
                if (worker == null || mason && !bestMason
                        || mason == bestMason && v.distanceToSqr(site.getCenter()) < worker.distanceToSqr(site.getCenter())) {
                    worker = v;
                }
            }
            if (worker == null) {
                return;
            }
            w.worker = worker.getUUID();
            w.walkStart = now;
        }
        Step first = steps.get(b.next);
        double hd = Math.hypot(worker.getX() - first.pos().getX() - 0.5, worker.getZ() - first.pos().getZ() - 0.5);
        // Can't get closer (walls in the way, a slope)? After 5 s of trying, the builder works from where they
        // stand for the next 30 s, reaching over; from too far away they're moved next to the work.
        boolean reach = now < w.reachUntil && hd <= 16;
        keep(level, worker, reach ? worker.blockPosition() : first.pos(), first.pos());
        if (first.kind() == 2 && hd > 6 && !reach) {
            if (now - w.walkStart < 100) {
                worker.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(first.pos(), 0.55f, 3));
                return;
            }
            w.reachUntil = now + 600;
            if (hd > 16) {
                Vec3 dir = worker.position().subtract(first.pos().getCenter()).multiply(1, 0, 1);
                BlockPos to = safeSpot(level, first.pos(), dir.lengthSqr() < 0.01 ? new Vec3(1, 0, 0) : dir.normalize());
                worker.teleportTo(to.getX() + 0.5, to.getY(), to.getZ() + 0.5);
            }
            keep(level, worker, worker.blockPosition(), first.pos());
        }
        // a second pair of hands: someone else nearby lends a hand, and the work goes half again as fast
        final Villager wk = worker;
        Villager helper = w.helper != null && level.getEntity(w.helper) instanceof Villager hv && hv.isAlive()
                && !Social.busy(hv) && hv != wk && !engaged(hv.getUUID(), w) ? hv : null;
        boolean dayOne = Settlements.dayOne(level, new BlockPos(b.bx, b.by, b.bz));
        // a palisade or paths marked and waiting: a second pair of hands goes there instead (not on the first day,
        // when the first buildings come first)
        boolean projects = !dayOne && (Works.hasTasks(level, new BlockPos(b.bx, b.by, b.bz))
                || Paths.hasTasks(level, new BlockPos(b.bx, b.by, b.bz)));
        if (helper != null && projects) {
            helper = null;
            w.helper = null;
        }
        if (helper == null && !projects) {
            Villager best = null;
            for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(site).inflate(40, 16, 40),
                    v -> v.isAlive() && !v.isBaby() && !Social.busy(v) && v != wk && !v.isSleeping()
                            && !engaged(v.getUUID(), w))) {
                if (best == null || v.distanceToSqr(first.pos().getCenter()) < best.distanceToSqr(first.pos().getCenter())) {
                    best = v;
                }
            }
            helper = best;
            w.helper = best == null ? null : best.getUUID();
        }
        boolean helped = false;
        if (helper != null) {
            BlockPos beside = first.pos().offset(first.pos().getX() % 2 == 0 ? 2 : -2, 0, 1);
            keep(level, helper, beside, first.pos());
            if (helper.distanceToSqr(first.pos().getCenter()) > 7 * 7) {
                helper.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(first.pos(), 0.55f, 3));
            } else {
                helped = true;
            }
        }
        int done = 0, limit = first.kind() == 2 ? 1 : 6;
        while (done < limit && b.next < steps.size()) {
            Step s = steps.get(b.next);
            if (s.kind() == 0 && level.getBlockState(s.pos()).isAir()) {
                b.next++; // nothing to clear
                continue;
            }
            if (done > 0 && s.kind() != first.kind()) {
                break;
            }
            if (!place(level, b, s)) {
                break;
            }
            if (s.kind() != 0) {
                level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, s.state()), s.pos().getX() + 0.5,
                        s.pos().getY() + 0.5, s.pos().getZ() + 0.5, 8, 0.3, 0.3, 0.3, 0.05);
                level.playSound(null, s.pos(), s.state().getSoundType().getPlaceSound(), SoundSource.BLOCKS, 0.7f, 0.9f);
            }
            b.next++;
            done++;
        }
        if (done > 0) {
            worker.getNavigation().stop();
            worker.getLookControl().setLookAt(first.pos().getX() + 0.5, first.pos().getY() + 0.5, first.pos().getZ() + 0.5);
            worker.swing(InteractionHand.MAIN_HAND);
            if (helped) {
                helper.getNavigation().stop();
                helper.getLookControl().setLookAt(first.pos().getX() + 0.5, first.pos().getY() + 0.5, first.pos().getZ() + 0.5);
                helper.swing(InteractionHand.MAIN_HAND);
            }
            w.walkStart = now;
            if (b.next % 12 < done) {
                LifeState.save();
            }
        }
        // placing goes one block at a time, twice as often, so a house still takes as long as before
        // a helper makes it half again as fast; a mason builds 10% faster per level (1.5x as a master)
        double speed = (helped ? 1.5 : 1.0) * (dayOne ? 1.5 : 1.0); // the first day's house goes up quicker
        if (worker.getVillagerData().getProfession() == VillagerProfession.MASON) {
            speed *= 1.0 + 0.1 * Math.max(1, Math.min(5, worker.getVillagerData().getLevel()));
        }
        speed /= Threats.slow(level, new BlockPos(b.bx, b.by, b.bz)); // a frightened village works slower
        int every = Math.max(1, (int) Math.round(LifeSettings.get().buildInterval / speed));
        w.nextAt = now + (first.kind() == 2 ? Math.max(1, every / 2) : every);
    }

    // ---------------------------------------------------------------- the Village Hammer on a building site

    /** The spot that sparkles for a player: which building, where, and its step. */
    private record Spark(String build, BlockPos pos, int index) {
    }

    private static final Map<UUID, Spark> SPARK = new HashMap<>();

    /**
     * The unfinished building nearest the player, within reach, or null. One still waiting its turn (behind a house
     * or an earlier order) counts too: the player's hammer doesn't have to wait for the villagers.
     */
    private static Build siteNear(ServerLevel level, ServerPlayer p) {
        String dim = level.dimension().location().toString();
        Build best = null;
        double bd = 32 * 32;
        for (Build b : active()) {
            if (b.done || !b.dim.equals(dim)) {
                continue;
            }
            List<Step> steps = steps(level, b);
            if (b.next >= steps.size()) {
                continue;
            }
            double d = p.distanceToSqr(steps.get(b.next).pos().getCenter());
            if (d < bd) {
                bd = d;
                best = b;
            }
        }
        return best;
    }

    /**
     * Every few seconds, for each player holding a Village Hammer by a building going up: a block among the next ones
     * to go in sparkles (and is outlined, with a chime). Hitting it with the hammer builds the next few blocks at once.
     */
    static void hammerTick(MinecraftServer srv) {
        int every = Math.max(20, LifeSettings.get().hammerSparkTicks);
        // every half second, so a new site (or a spot just used up) sparkles at once; the chime keeps its own pace
        if (srv.getTickCount() % 10 != 0 || !LifeSettings.get().houses) {
            return;
        }
        boolean chime = srv.getTickCount() % every == 0;
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            if (!(p.level() instanceof ServerLevel level) || !Works.isHammer(p.getMainHandItem())) {
                SPARK.remove(p.getUUID());
                continue;
            }
            Build b = siteNear(level, p);
            if (b == null) {
                SPARK.remove(p.getUUID());
                continue;
            }
            List<Step> steps = steps(level, b);
            Spark sp = SPARK.get(p.getUUID());
            boolean fresh = sp == null || !sp.build().equals(b.id) || sp.index() < b.next;
            if (!fresh && !chime) {
                continue;
            }
            if (fresh) {
                // somewhere among the next blocks to go in, on the level being built
                int y = -1;
                List<Integer> pick = new ArrayList<>();
                for (int i = b.next; i < steps.size() && pick.size() < 10; i++) {
                    Step s = steps.get(i);
                    if (s.kind() == 0) {
                        continue;
                    }
                    if (y < 0) {
                        y = s.pos().getY();
                    } else if (s.pos().getY() != y) {
                        break;
                    }
                    pick.add(i);
                }
                // somewhere a hammer can reach: next to something already there, if there's such a spot
                List<Integer> touching = new ArrayList<>();
                for (int i : pick) {
                    BlockPos q = steps.get(i).pos();
                    for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
                        if (!level.getBlockState(q.relative(d)).isAir()) {
                            touching.add(i);
                            break;
                        }
                    }
                }
                if (!touching.isEmpty()) {
                    pick = touching;
                }
                if (pick.isEmpty()) {
                    SPARK.remove(p.getUUID());
                    continue;
                }
                int i = pick.get(RNG.nextInt(pick.size()));
                sp = new Spark(b.id, steps.get(i).pos(), i);
                SPARK.put(p.getUUID(), sp);
            }
            BlockPos q = sp.pos();
            level.sendParticles(p, ParticleTypes.WAX_ON, true, q.getX() + 0.5, q.getY() + 0.5, q.getZ() + 0.5, 14, 0.35,
                    0.35, 0.35, 0.5);
            level.sendParticles(p, ParticleTypes.END_ROD, true, q.getX() + 0.5, q.getY() + 0.5, q.getZ() + 0.5, 4, 0.25,
                    0.25, 0.25, 0.01);
            p.playNotifySound(SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 1.2f, 1.3f);
        }
    }

    /** Palisade and path blocks put in with the hammer today, by player and village: what standing they've earned. */
    private static final Map<String, Double> HAMMER_DAY = new HashMap<>();

    /** Hammer work on the village's palisade or paths: 1 standing per 100 blocks, up to the setting's most a day. */
    static void hammerStanding(ServerLevel level, BlockPos bell, ServerPlayer p, int blocks) {
        String k = p.getUUID() + "|" + vkey(level, Crimes.main(level, bell)) + "|" + level.getDayTime() / 24000L;
        if (HAMMER_DAY.size() > 500) {
            HAMMER_DAY.clear();
        }
        double had = HAMMER_DAY.getOrDefault(k, 0.0);
        double add = Math.min(Math.max(0, LifeSettings.get().hammerHelpStanding - had), blocks / 100.0);
        if (add > 0) {
            HAMMER_DAY.put(k, had + add);
            Standing.add(level, bell, p.getUUID(), add);
        }
    }

    /** The sparkling spot, outlined for the player holding the hammer. */
    static void hammerOutline(ServerPlayer p, Outlines.Out out) {
        Spark sp = SPARK.get(p.getUUID());
        if (sp != null) {
            out.add(sp.pos().getX(), sp.pos().getY(), sp.pos().getZ(), Outlines.SPARK);
        }
    }

    /** Is the player looking at the sparkling spot, within reach (it may be open air)? */
    private static boolean aimedAt(ServerPlayer p, BlockPos q) {
        Vec3 eye = p.getEyePosition();
        Vec3 end = eye.add(p.getViewVector(1f).scale(Math.max(4.5, p.blockInteractionRange() + 0.5)));
        return new AABB(q).inflate(0.15).clip(eye, end).isPresent();
    }

    /**
     * The hammer on the sparkling spot (or a face of a block next to it, or aimed at it in the air): the next blocks
     * go in. False if it wasn't.
     */
    static boolean hammerHit(ServerLevel level, ServerPlayer p, BlockPos clicked, net.minecraft.core.Direction face) {
        Spark sp = SPARK.get(p.getUUID());
        if (sp == null || !(clicked != null && (clicked.equals(sp.pos()) || face != null && clicked.relative(face).equals(sp.pos()))
                || aimedAt(p, sp.pos()))) {
            return false;
        }
        SPARK.remove(p.getUUID());
        Build b = null;
        for (Build x : active()) {
            if (x.id.equals(sp.build()) && !x.done) {
                b = x;
            }
        }
        if (b == null || b.next > sp.index()) {
            return false;
        }
        List<Step> steps = steps(level, b);
        int placed = 0, want = Math.max(1, LifeSettings.get().hammerBuildBlocks);
        for (int guard = 0; placed < want && b.next < steps.size() && guard < 400; guard++) {
            Step s = steps.get(b.next);
            if (s.kind() == 0 && level.getBlockState(s.pos()).isAir()) {
                b.next++;
                continue;
            }
            if (!place(level, b, s)) {
                break;
            }
            if (s.kind() != 0) {
                level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, s.state()), s.pos().getX() + 0.5,
                        s.pos().getY() + 0.5, s.pos().getZ() + 0.5, 6, 0.3, 0.3, 0.3, 0.05);
                placed++;
            }
            b.next++;
        }
        if (placed > 0) {
            if (b.helped == null) {
                b.helped = new HashMap<>();
            }
            if (b.crew == null) {
                b.crew = new ArrayList<>();
            }
            b.helped.merge(p.getUUID().toString(), placed, Integer::sum);
            Work wk = WORK.get(b.id);
            if (wk != null) {
                for (UUID u : new UUID[] {wk.worker, wk.helper}) {
                    if (u != null && !b.crew.contains(u.toString())) {
                        b.crew.add(u.toString());
                    }
                }
            }
        }
        if (placed == 0 && isAux(b) && b.need != null && !b.need.isEmpty()) {
            p.displayClientMessage(Component.literal("Supplies has no " + itemName(b.need) + " for the next block.")
                    .withStyle(ChatFormatting.RED), true);
            return true;
        }
        level.playSound(null, sp.pos(), SoundEvents.ANVIL_PLACE, SoundSource.PLAYERS, 0.35f, 1.6f);
        level.playSound(null, sp.pos(), SoundEvents.WOOD_PLACE, SoundSource.BLOCKS, 1f, 0.9f);
        p.displayClientMessage(Msg.of(b.next >= steps.size() ? "The last blocks go in!"
                : Msg.g(placed + " blocks") + " built (" + b.next * 100 / Math.max(1, steps.size()) + "% done)."), true);
        if (b.next >= steps.size()) {
            finish(level, b);
        }
        LifeState.save();
        return true;
    }

    /**
     * Thanks for the help with the hammer, by how much of the building each player put in: regard from the builders
     * they worked beside, and a little standing with the whole village.
     */
    private static void thank(ServerLevel level, Build b) {
        if (b.helped == null || b.helped.isEmpty()) {
            return;
        }
        int total = 0;
        for (Step s : steps(level, b)) {
            if (s.kind() != 0) {
                total++;
            }
        }
        BlockPos bell = new BlockPos(b.bx, b.by, b.bz);
        double most = Math.min(LifeSettings.get().hammerHelpStanding, total / 100.0); // a bigger building, more to earn
        for (var en : b.helped.entrySet()) {
            ServerPlayer pl;
            try {
                pl = level.getServer().getPlayerList().getPlayer(UUID.fromString(en.getKey()));
            } catch (IllegalArgumentException ex) {
                continue;
            }
            if (pl == null) {
                continue;
            }
            double share = Math.min(1.0, en.getValue() / (double) Math.max(1, total));
            int regard = Math.max(1, (int) Math.round(LifeSettings.get().hammerHelpRegard * share));
            double standing = most * share;
            List<String> names = new ArrayList<>();
            for (String c : b.crew == null ? List.<String>of() : b.crew) {
                try {
                    if (level.getEntity(UUID.fromString(c)) instanceof Villager v && v.isAlive()) {
                        Regard.adjust(v, pl, regard);
                        names.add(v.getName().getString());
                    }
                } catch (IllegalArgumentException ignored) {
                }
            }
            Standing.add(level, bell, pl.getUUID(), standing);
            pl.displayClientMessage(Msg.of("You built " + Msg.g(Math.round(share * 100) + "%") + " of it"
                    + (names.isEmpty() ? "" : "; " + names.stream().map(Msg::g).collect(java.util.stream.Collectors.joining(" and "))
                    + " won't forget the help") + ". The village is grateful"
                    + (standing >= 0.05 ? " (standing +" + String.format(java.util.Locale.ROOT, "%.1f", standing) + ")." : ".")), false);
        }
    }

    private static void finish(ServerLevel level, Build b) {
        if (isAux(b)) {
            finishAux(level, b);
            return;
        }
        thank(level, b);
        b.done = true;
        PlanNotices.built(level, b);
        STEPS.remove(b.id);
        WORK.remove(b.id);
        Tpl t = tpl(level, b.template);
        if (t != null) {
            path(level, b, t);
        }
        List<BlockPos> beds = new ArrayList<>();
        if (t != null) {
            for (int i = 0; i < t.pos.size(); i++) {
                BlockState s = t.states.get(i);
                if (s.getBlock() instanceof BedBlock && s.getValue(BedBlock.PART) == BedPart.HEAD) {
                    beds.add(rot(t.pos.get(i), b.rot, t.sx, t.sz).offset(b.ox, b.oy, b.oz));
                }
            }
        }
        ServerPlayer owner = b.owner.isEmpty() ? null : level.getServer().getPlayerList().getPlayer(UUID.fromString(b.owner));
        if (!b.owner.isEmpty()) {
            // the owner's beds: hold them so villagers don't move in
            PoiManager poi = level.getPoiManager();
            for (BlockPos bed : beds) {
                for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(bed).inflate(96, 32, 96), Villager::isAlive)) {
                    if (bed.equals(Social.bed(v, level))) {
                        v.getBrain().eraseMemory(MemoryModuleType.HOME);
                        Houses.freeBed(poi, bed);
                    }
                }
                poi.take(h -> h.is(PoiTypes.HOME), (h, p) -> p.equals(bed), bed, 1);
            }
            if (owner != null && !beds.isEmpty()) {
                Homes.claim(owner, level, beds.get(0));
            }
        }
        LifeState.save();
        String what = b.owner.isEmpty() ? "A new " + plainName(b.template, b.style == null ? styleOf(level, new BlockPos(b.bx,
                b.by, b.bz)) : b.style) : (owner != null ? owner.getName().getString() + "'s" : "A commissioned") + " new house";
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} was finished in {} at {}", what, b.place, new BlockPos(b.ox, b.oy, b.oz).toShortString());
        for (ServerPlayer p : level.getEntitiesOfClass(ServerPlayer.class, new AABB(new BlockPos(b.bx, b.by, b.bz)).inflate(160, 64, 160))) {
            p.sendSystemMessage(Msg.of(p == owner ? "**Your new house in " + Msg.g(b.place) + " is finished!** It's your home now."
                    : "**" + Msg.g(what) + " is finished**" + " in " + Msg.g(b.place) + "."));
        }
        Mob elder = Elder.elder(level, new BlockPos(b.bx, b.by, b.bz));
        if (owner != null && elder != null && elder.distanceTo(owner) < 24) {
            VillagesRebuiltApi.fire(elder, owner, "house_done", "");
        }
    }

    /** A dirt path from the front door to the nearest village path. */
    private static void path(ServerLevel level, Build b, Tpl t) {
        if (t.door == null) {
            return;
        }
        int[] o = outward(t, b.rot);
        BlockPos door = rot(t.door, b.rot, t.sx, t.sz).offset(b.ox, b.oy, b.oz);
        BlockPos start = door.offset(o[0], 0, o[1]);
        String what = !b.owner.isEmpty() ? "a new house" : "the " + plainName(b.template, b.style == null
                ? styleOf(level, new BlockPos(b.bx, b.by, b.bz)) : b.style);
        if (Paths.connect(level, new BlockPos(b.bx, b.by, b.bz), start.offset(o[0], 0, o[1]), what)) {
            return; // the village's crews lay it
        }
        BlockPos target = null;
        for (int r = 1; r <= 20 && target == null; r++) {
            for (int dx = -r; dx <= r && target == null; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
                        continue;
                    }
                    BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, start.offset(dx, 0, dz)).below();
                    if (isRoad(level, top)) {
                        target = top;
                        break;
                    }
                }
            }
        }
        // walk out of the door first, then toward the path
        int x = start.getX(), z = start.getZ();
        for (int i = 0; i < 30; i++) {
            BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, new BlockPos(x, 0, z)).below();
            BlockState s = level.getBlockState(top);
            if (isRoad(level, top) || target == null && i >= 2) {
                break;
            }
            if (s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.DIRT) || s.is(Blocks.COARSE_DIRT) || s.is(Blocks.PODZOL)
                    || s.is(Blocks.MYCELIUM) || s.is(Blocks.ROOTED_DIRT) || s.is(Blocks.SNOW_BLOCK)
                    || s.is(BlockTags.SAND) && roadBlock(b.style).is(Blocks.SMOOTH_SANDSTONE)) {
                if (level.getBlockState(top.above()).is(BlockTags.REPLACEABLE)) {
                    level.setBlock(top.above(), Blocks.AIR.defaultBlockState(), 3);
                }
                BlockState road = Paths.streetBlock(level, new BlockPos(b.bx, b.by, b.bz), b.style);
                level.setBlock(top, road, 3);
                if (!road.equals(roadBlock(b.style))) {
                    Paths.laidOnSpot(level, new BlockPos(b.bx, b.by, b.bz), top, s, road);
                }
            }
            if (target == null) {
                x += o[0];
                z += o[1];
                continue;
            }
            int dx = target.getX() - x, dz = target.getZ() - z;
            if (dx == 0 && dz == 0) {
                break;
            }
            if (i < 2) {
                x += o[0];
                z += o[1];
            } else if (Math.abs(dx) > Math.abs(dz)) {
                x += Integer.signum(dx);
            } else {
                z += Integer.signum(dz);
            }
        }
    }


    // ---------------------------------------------------------------- the town planner (founded villages)

    /** What a founded village can build: the game's own (weighted) plan list for its style, sorted by use. */
    private record Plans(List<String> homes, List<String> farms, List<String> jobs) {
    }

    private static final Map<String, Plans> PLANS = new HashMap<>();
    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private static Plans plans(ServerLevel level, String style) {
        return PLANS.computeIfAbsent(style, st -> {
            List<String> homes = new ArrayList<>(), farms = new ArrayList<>(), jobs = new ArrayList<>();
            var reg = level.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL);
            var pool = reg.get(ResourceLocation.parse(pool(st, "houses")));
            if (pool != null) {
                for (var el : pool.getShuffledTemplates(net.minecraft.util.RandomSource.create(1))) {
                    var m = ELEMENT.matcher(el.toString());
                    if (!m.find()) {
                        continue;
                    }
                    String id = m.group(1);
                    Tpl t = tpl(level, id);
                    if (t == null) {
                        continue;
                    }
                    if (id.substring(id.lastIndexOf('/') + 1).matches(".*(^|_)farm(_|$).*")) {
                        farms.add(id); // a farm (its composter makes a farmer's workplace too)
                    } else if (t.job) {
                        jobs.add(id);
                    } else if (t.bed) {
                        homes.add(id);
                    }
                }
            }
            VillagesRebuilt.LOG.info("[villages_rebuilt] Town plans for {} villages: {} homes, {} farms, {} workshops", st,
                    new java.util.TreeSet<>(homes).size(), new java.util.TreeSet<>(farms).size(),
                    new java.util.TreeSet<>(jobs).size());
            return new Plans(homes, farms, jobs);
        });
    }

    /** "minecraft:village/plains/houses/plains_fletcher_house_1" -> "fletcher house". */
    private static String plainName(String id, String style) {
        return cleanName(id);
    }

    /**
     * What a plan is, from its id: the style words its folders share dropped from the front ("badlands" in
     * kaisyn:village/badlands_pueblo/...), the numbers and left/right variants dropped from the end.
     * "kaisyn:village/badlands_pueblo/houses/badlands_medium_house_1_r" -> "medium house".
     */
    static String cleanName(String id) {
        String path = id.substring(id.indexOf(':') + 1);
        String[] segs = path.split("/");
        java.util.Set<String> folder = new java.util.HashSet<>();
        for (int i = 0; i < segs.length - 1; i++) {
            folder.addAll(List.of(segs[i].split("_")));
        }
        List<String> words = new ArrayList<>(List.of(segs[segs.length - 1].split("_")));
        words.removeIf(String::isEmpty);
        while (words.size() > 1 && folder.contains(words.get(0))) {
            words.remove(0);
        }
        while (words.size() > 1 && words.get(words.size() - 1).matches("\\d+|l|r|left|right")) {
            words.remove(words.size() - 1);
        }
        String n = String.join(" ", words);
        return n.equals("misc professions") || n.equals("professions misc") ? "workshops" : n;
    }

    static String titleCase(String s) {
        StringBuilder sb = new StringBuilder();
        for (String part : s.split(" ")) {
            if (!part.isEmpty()) {
                sb.append(sb.length() > 0 ? " " : "").append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
            }
        }
        return sb.toString();
    }

    private static String pickOf(List<String> l) {
        return l.isEmpty() ? null : l.get(RNG.nextInt(l.size()));
    }

    /**
     * A founded village, once a minute in daytime: what it needs next. A first home for two, then a farm; after
     * that a home whenever there are no spare beds, a workshop when villagers have no work to go to, and more
     * farms as it grows. One project at a time.
     */
    private static void plan(ServerLevel level, BlockPos bell, Settlements.Settlement st) {
        String dim = level.dimension().location().toString();
        for (Build b : all()) {
            if ("farm".equals(b.role) && b.done && b.dim.equals(dim) && bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) < 16) {
                thaw(level, b);
            }
        }
        boolean dayOne = Settlements.dayOne(level, bell);
        if (LifeSettings.get().foundedRestInRain && rainingAt(level, bell) && !dayOne) {
            return; // nobody builds in the rain (but the first day's work goes on)
        }
        light(level, st, roads(level, bell, st.radius));
        int homes = 0, farms = 0, total = 0, firstDay = 0;
        java.util.Set<String> jobPlans = new java.util.HashSet<>();
        for (Build b : all()) {
            if (dayOne && b.dim.equals(dim) && bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) < 16 && b.owner.isEmpty()
                    && !"center".equals(b.size) && b.started >= st.foundedAt) {
                firstDay++;
            }
            if (!b.dim.equals(dim) || bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) >= 16 || !b.owner.isEmpty()
                    || "center".equals(b.size)) {
                continue;
            }
            if (!b.done) {
                return; // one project at a time
            }
            String role = b.role == null ? "" : b.role;
            switch (role) {
                case "farm" -> farms++;
                case "job" -> jobPlans.add(b.template);
                default -> homes++;
            }
            total++;
        }
        if (total >= LifeSettings.get().foundedMaxBuildings) {
            return;
        }
        AABB area = new AABB(bell).inflate(st.radius, 32, st.radius);
        List<Villager> folk = level.getEntitiesOfClass(Villager.class, area, Villager::isAlive);
        if (folk.isEmpty()) {
            return; // nobody here yet: the first settler starts the first house
        }
        long beds = level.getPoiManager().getCountInRange(h -> h.is(PoiTypes.HOME), bell, st.radius, PoiManager.Occupancy.ANY);
        long jobless = folk.stream().filter(v -> !v.isBaby()
                && v.getVillagerData().getProfession() == VillagerProfession.NONE).count();
        long freeJobs = level.getPoiManager().getCountInRange(h -> h.is(net.minecraft.tags.PoiTypeTags.ACQUIRABLE_JOB_SITE),
                bell, st.radius, PoiManager.Occupancy.HAS_SPACE);
        Plans p = plans(level, st.style);
        String role, id;
        Wish w = LifeState.data.wishes.get(vkey(level, bell));
        if (w != null && w.stakeUntil > level.getGameTime()) {
            return; // the Advisor is choosing where it goes: nothing new starts meanwhile (up to five minutes)
        }
        if (w == null && dayOne && firstDay >= 2) {
            return; // two buildings on the first day; then the palisade, paths and what's asked for come first
        }
        if (w != null) {
            role = w.role;
            id = w.id;
        } else if (homes == 0) {
            role = "home";
            List<String> two = new ArrayList<>();
            for (String h : p.homes()) {
                Tpl t = tpl(level, h);
                if (t != null && t.beds >= 2) {
                    two.add(h);
                }
            }
            id = pickOf(two.isEmpty() ? p.homes() : two);
        } else if (farms == 0 && !p.farms().isEmpty()) {
            role = "farm";
            id = pickOf(p.farms());
        } else if (beds < folk.size() + 1) {
            role = "home";
            id = pickOf(p.homes());
        } else if (jobless > freeJobs && !p.jobs().isEmpty()) {
            role = "job";
            List<String> fresh = new ArrayList<>(p.jobs());
            fresh.removeAll(jobPlans);
            id = pickOf(fresh.isEmpty() ? p.jobs() : fresh);
        } else if (farms < 1 + folk.size() / 6 && !p.farms().isEmpty()) {
            role = "farm";
            id = pickOf(p.farms());
        } else {
            return;
        }
        Tpl t = id == null ? null : tpl(level, id);
        if (t == null) {
            return;
        }
        List<BlockPos> roads = roads(level, bell, st.radius);
        Spot spot = spotOnRoad(level, bell, st, t, roads);
        if (spot == null) {
            // no room along the streets there are: lay a new one, and build along it next time
            String spots = WHY.toString();
            if (!extendRoad(level, bell, st, roads) && !outgrow(level, bell, st)) {
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} found no room for a {} ({} street blocks; spots: {}) and couldn't"
                        + " lay a new street ({})", st.name, plainName(id, st.style), roads.size(), spots, WHY);
                STUCK.merge(st.id, 1, Integer::sum);
            } else {
                STUCK.remove(st.id);
            }
            return;
        }
        STUCK.remove(st.id);
        Build b = start(level, bell, id, t, spot.r(), spot.ox(), spot.oy(), spot.oz(), st.style, "", "");
        b.role = role;
        if (w != null) {
            LifeState.data.wishes.remove(vkey(level, bell));
        }
        int reach = (int) Math.sqrt(bell.distSqr(new BlockPos(spot.ox(), bell.getY(), spot.oz()))) + 32;
        if (reach > st.radius) {
            st.radius = Math.min(160, reach); // the village's grounds grow with it
        }
        LifeState.save();
        String what = role.equals("home") ? (homes == 0 ? "its first house" : "a new house")
                : role.equals("farm") ? "a farm" : "a " + plainName(id, st.style);
        if (w != null) {
            what = w.what + ", as Advisor " + w.byName + " asked";
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} ({} villagers, {} beds, {} jobless) started {} ({}) at {}", st.name,
                folk.size(), beds, jobless, what, id, new BlockPos(spot.ox(), spot.oy(), spot.oz()).toShortString());
        for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(160, 64, 160))) {
            pl.sendSystemMessage(Msg.of("The villagers of " + Msg.g(st.name) + " have started building "
                    + (w != null ? Msg.g(w.what) + ", as Advisor " + Msg.g(w.byName) + " asked" : Msg.g(what)) + "."));
        }
    }

    /**
     * Farm water in a cold place freezes, and frozen water waters no crops. The villagers break the ice and float
     * lily pads on it: covered water doesn't freeze.
     */
    private static void thaw(ServerLevel level, Build b) {
        Tpl t = tpl(level, b.template);
        if (t == null) {
            return;
        }
        for (int i = 0; i < t.pos.size(); i++) {
            BlockState s = t.states.get(i);
            if (!s.is(Blocks.WATER) || !s.getFluidState().isSource()) {
                continue;
            }
            BlockPos p = rot(t.pos.get(i), b.rot, t.sx, t.sz).offset(b.ox, b.oy, b.oz);
            if (!level.hasChunkAt(p)) {
                return;
            }
            boolean cold = level.getBiome(p).value().coldEnoughToSnow(p);
            BlockState now = level.getBlockState(p);
            if (now.is(Blocks.ICE)) {
                level.setBlock(p, Blocks.WATER.defaultBlockState(), 3);
                now = level.getBlockState(p);
            }
            if (cold && now.is(Blocks.WATER) && level.getBlockState(p.above()).isAir()) {
                level.setBlock(p.above(), Blocks.LILY_PAD.defaultBlockState(), 3);
            }
        }
    }

    private record Spot(int ox, int oy, int oz, int r) {
    }

    /** The street block of a village style: sandstone in the desert, as vanilla lays them; dirt path elsewhere. */
    static BlockState roadBlock(String style) {
        return style != null && style.matches(".*(desert|pueblo).*") ? Blocks.SMOOTH_SANDSTONE.defaultBlockState()
                : Blocks.DIRT_PATH.defaultBlockState();
    }

    /** A street block: dirt path, or smooth sandstone on the ground (not part of a house). */
    static boolean isRoad(ServerLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return s.is(Blocks.DIRT_PATH) || s.is(Blocks.SMOOTH_SANDSTONE) && !inside(level, p) || Paths.laidAt(level, p);
    }

    /** Lamp posts of each style (vanilla's own decor pieces). Savanna's is a bare torch: it gets a post instead. */
    private static List<String> lamps(ServerLevel level, String style) {
        if (style != null && style.contains(":")) {
            List<String> own = new ArrayList<>(poolPlans(level, pool(style, "decor")));
            own.removeIf(id -> !id.substring(id.lastIndexOf('/') + 1).contains("lamp"));
            return own.isEmpty() ? List.of("minecraft:village/plains/plains_lamp_1") : own;
        }
        return switch (style == null ? "" : style) {
            case "desert" -> List.of("minecraft:village/desert/desert_lamp_1");
            case "snowy" -> List.of("minecraft:village/snowy/snowy_lamp_post_01", "minecraft:village/snowy/snowy_lamp_post_02",
                    "minecraft:village/snowy/snowy_lamp_post_03");
            case "taiga" -> List.of("minecraft:village/snowy/snowy_lamp_post_01", "minecraft:village/snowy/snowy_lamp_post_02");
            case "savanna" -> List.of();
            default -> List.of("minecraft:village/plains/plains_lamp_1");
        };
    }

    /**
     * Lights a dark stretch of street: a lamp post of the village's style beside it, on open natural ground.
     * Spaced by light, so no stretch gets two. At most one per planning round.
     */
    private static void light(ServerLevel level, Settlements.Settlement st, List<BlockPos> roads) {
        lightAt(level, st.style, st.name, roads);
    }

    static void lightAt(ServerLevel level, String style, String stName, List<BlockPos> roads) {
        if (roads.isEmpty()) {
            return;
        }
        List<String> ids = lamps(level, style);
        Tpl t = null;
        if (!ids.isEmpty()) {
            t = tpl(level, ids.get(RNG.nextInt(ids.size())));
            if (t == null || t.jig == null) {
                return;
            }
        }
        for (int i = 0; i < 24; i++) {
            BlockPos road = roads.get(RNG.nextInt(roads.size()));
            if (level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, road.above()) >= 8) {
                continue;
            }
            for (int[] d : DIRS) {
                BlockPos g = null;
                for (int k = 1; k <= 3; k++) {
                    BlockPos c = groundAt(level, road.getX() + d[0] * k, road.getZ() + d[1] * k, false);
                    if (!isRoad(level, c)) {
                        g = c;
                        break;
                    }
                }
                BlockState gs = g == null ? null : level.getBlockState(g);
                if (gs == null || Math.abs(g.getY() - road.getY()) > 1 || !gs.getFluidState().isEmpty() || gs.isAir()
                        || !natural(gs) || gs.is(BlockTags.LOGS) || gs.is(BlockTags.LEAVES) || inside(level, g.above())
                        || inside(level, g)) {
                    continue;
                }
                List<BlockPos> at = new ArrayList<>();
                List<BlockState> what = new ArrayList<>();
                if (t == null) {
                    at.add(g.above());
                    what.add(Blocks.ACACIA_FENCE.defaultBlockState());
                    at.add(g.above(2));
                    what.add(Blocks.ACACIA_FENCE.defaultBlockState());
                    at.add(g.above(3));
                    what.add(Blocks.LANTERN.defaultBlockState());
                } else {
                    for (int j = 0; j < t.pos.size(); j++) {
                        BlockPos rel = t.pos.get(j).subtract(t.jig);
                        if (rel.getY() >= 1 && !t.states.get(j).isAir()) {
                            at.add(g.offset(rel));
                            what.add(t.states.get(j));
                        }
                    }
                }
                boolean clear = true;
                for (BlockPos p : at) {
                    BlockState here = level.getBlockState(p);
                    if (!(here.isAir() || here.is(BlockTags.REPLACEABLE)) || inside(level, p)) {
                        clear = false;
                        break;
                    }
                }
                if (!clear) {
                    continue;
                }
                for (int j = 0; j < at.size(); j++) {
                    level.setBlock(at.get(j), what.get(j), 3);
                }
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} put up a lamp post at {}", stName, g.above().toShortString());
                return;
            }
        }
    }

    /** Every street block in the village's grounds, in loaded land. */
    private static List<BlockPos> roads(ServerLevel level, BlockPos bell, int radius) {
        List<BlockPos> out = new ArrayList<>();
        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                if (x * x + z * z > radius * radius) {
                    continue;
                }
                BlockPos col = new BlockPos(bell.getX() + x, 0, bell.getZ() + z);
                if (!level.hasChunkAt(col)) {
                    continue;
                }
                BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, col).below();
                if (isRoad(level, top)) {
                    out.add(top);
                }
            }
        }
        return out;
    }

    /** Why spots were turned down, for the log when nothing fits. */
    private static final Map<String, Integer> WHY = new java.util.TreeMap<>();

    /** A spot beside a street, door facing it, clear of streets and other buildings. */
    private static Spot spotOnRoad(ServerLevel level, BlockPos bell, Settlements.Settlement st, Tpl t, List<BlockPos> roads) {
        WHY.clear();
        if (roads.isEmpty()) {
            WHY.put("no streets yet", 1);
            return null;
        }
        String dim = level.dimension().location().toString();
        for (int i = 0; i < 300; i++) {
            BlockPos road = roads.get(RNG.nextInt(roads.size()));
            int[] d = DIRS[RNG.nextInt(4)];
            int r = pickRot(t, -d[0], -d[1]);
            int w = w(t, r), dd = d(t, r);
            int gap = 2 + RNG.nextInt(2);
            int cx = road.getX() + d[0] * (gap + w / 2) + (d[0] == 0 ? RNG.nextInt(5) - 2 : 0);
            int cz = road.getZ() + d[1] * (gap + dd / 2) + (d[1] == 0 ? RNG.nextInt(5) - 2 : 0);
            int ox = cx - w / 2, oz = cz - dd / 2;
            String why = Math.hypot(cx - bell.getX(), cz - bell.getZ()) > st.radius - 6 ? "outside the grounds"
                    : st.wallR > 0 && !inWall(st, bell, cx, cz, 3 + Math.max(w, dd) / 2.0)
                            ? "outside the palisade"
                    : touchesRoad(level, ox, oz, w, dd) ? "on a street"
                    : nearBuild(level, dim, ox, oz, w, dd) ? "next to a building" : site(level, t, r, ox, oz, false).why();
            if (why == null) {
                return new Spot(ox, site(level, t, r, ox, oz, false).oy(), oz, r);
            }
            WHY.merge(why, 1, Integer::sum);
        }
        return null;
    }

    private static boolean touchesRoad(ServerLevel level, int ox, int oz, int w, int d) {
        for (int x = -1; x <= w; x++) {
            for (int z = -1; z <= d; z++) {
                BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                        new BlockPos(ox + x, 0, oz + z)).below();
                if (isRoad(level, top) && !Paths.playerPathAt(level, top)) {
                    return true; // (a path a player marked gives way to a house)
                }
            }
        }
        return false;
    }

    private static boolean nearBuild(ServerLevel level, String dim, int ox, int oz, int w, int d) {
        for (Build b : all()) {
            if (!b.dim.equals(dim)) {
                continue;
            }
            net.minecraft.world.level.levelgen.structure.BoundingBox bb = box(level, b);
            if (bb != null && bb.minX() - 2 <= ox + w - 1 && bb.maxX() + 2 >= ox
                    && bb.minZ() - 2 <= oz + d - 1 && bb.maxZ() + 2 >= oz) {
                return true;
            }
        }
        return false;
    }

    /** The ground at this column: below any tree; with cut, a trunk (and leaves) standing there are cleared. */
    private static BlockPos groundAt(ServerLevel level, int x, int z, boolean cut) {
        BlockPos p = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, new BlockPos(x, 0, z)).below();
        for (int i = 0; i < 40; i++) {
            BlockState s = level.getBlockState(p);
            if (!(s.is(BlockTags.LOGS) || s.is(BlockTags.LEAVES) || s.isAir() || s.is(BlockTags.REPLACEABLE)
                    || s.getCollisionShape(level, p).isEmpty() && s.getFluidState().isEmpty())) {
                break;
            }
            if (cut && (s.is(BlockTags.LOGS) || s.is(BlockTags.LEAVES))) {
                level.setBlock(p, Blocks.AIR.defaultBlockState(), 3);
            }
            p = p.below();
        }
        return p;
    }

    /** The town square of this village (crossed freely by new streets), or null. */
    private static net.minecraft.world.level.levelgen.structure.BoundingBox square(ServerLevel level, BlockPos bell) {
        for (Build b : all()) {
            if ("center".equals(b.size) && bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) < 16) {
                return box(level, b);
            }
        }
        return null;
    }

    /** Why a street block can't go here, or null when it can (and then, if really, it's laid). */
    private static String lay(ServerLevel level, BlockPos bell, BlockState road, String style, int x, int z, int nearY, boolean really) {
        if (!level.hasChunkAt(new BlockPos(x, 0, z))) {
            return "unloaded land";
        }
        if (Palisades.handAt(level, x, z) && Palisades.gateGround(level, bell, x, z) == null) {
            if (!really) {
                return null; // a player's palisade gives way to the street
            }
            Palisades.giveWay(level, x, z);
        }
        BlockPos g = groundAt(level, x, z, false);
        BlockState s = level.getBlockState(g);
        if (isRoad(level, g)) {
            return null;
        }
        if (Math.abs(g.getY() - nearY) > 1) {
            return "too steep";
        }
        if (!s.getFluidState().isEmpty()) {
            return "water";
        }
        if (!natural(s) || s.isAir()) {
            return "built ground";
        }
        if (inside(level, g.above())) {
            return "a building";
        }
        if (!really) {
            return null;
        }
        groundAt(level, x, z, true);
        for (int y = 1; y <= 3; y++) {
            BlockPos u = g.above(y);
            BlockState up = level.getBlockState(u);
            if (!up.isAir() && (up.getCollisionShape(level, u).isEmpty() || up.is(BlockTags.LEAVES)
                    || up.is(BlockTags.LOGS) || up.is(BlockTags.REPLACEABLE))) {
                level.setBlock(u, Blocks.AIR.defaultBlockState(), 3);
            }
        }
        level.setBlock(g, road, 3);
        if (!road.equals(roadBlock(style))) {
            Paths.laidOnSpot(level, bell, g, s, road);
        }
        return null;
    }

    /**
     * A new street, 3 wide, out from the town square or the end of an existing street, straight in one of the four
     * directions, following the ground up and down a block at a time. Every direction is tried, from the square's
     * edge and the few street blocks furthest that way; a street stops at water, cliffs, buildings and the edge of
     * the village's grounds (which then grow a little).
     */
    private static boolean extendRoad(ServerLevel level, BlockPos bell, Settlements.Settlement st, List<BlockPos> roads) {
        if (Roles.byPlayer(level, bell, Roles.WAYMASTER)) {
            return false; // a player Waymaster lays new streets by hand
        }
        WHY.clear();
        BlockState road = Paths.streetBlock(level, bell, st.style);
        net.minecraft.world.level.levelgen.structure.BoundingBox sq = square(level, bell);
        List<int[]> dirs = new ArrayList<>(List.of(DIRS));
        java.util.Collections.shuffle(dirs, RNG);
        for (int[] d : dirs) {
            List<BlockPos> starts = new ArrayList<>();
            if (sq != null) {
                BlockPos mid = sq.getCenter();
                starts.add(groundAt(level, mid.getX(), mid.getZ(), false));
            }
            List<BlockPos> far = new ArrayList<>(roads);
            far.sort(Comparator.comparingDouble(r -> -((r.getX() - bell.getX()) * d[0] + (r.getZ() - bell.getZ()) * d[1])));
            starts.addAll(far.subList(0, Math.min(6, far.size())));
            for (BlockPos from : starts) {
                int x = from.getX(), z = from.getZ(), y = from.getY();
                List<int[]> line = new ArrayList<>();
                String stop = null;
                for (int step = 0; step < 32 && line.size() < 16; step++) {
                    x += d[0];
                    z += d[1];
                    if (Math.hypot(x - bell.getX(), z - bell.getZ()) > st.radius + 16) {
                        stop = "edge of the grounds";
                        break;
                    }
                    if (st.wallR > 0 && !inWall(st, bell, x, z, 3)) {
                        stop = "the palisade";
                        break;
                    }
                    BlockPos g = groundAt(level, x, z, false);
                    if (sq != null && sq.inflatedBy(1).isInside(new BlockPos(x, sq.minY() + 1, z))) {
                        if (line.isEmpty()) {
                            y = g.getY();
                            continue; // still crossing the square
                        }
                        stop = "the square";
                        break;
                    }
                    if (line.isEmpty() && isRoad(level, g)) {
                        y = g.getY();
                        continue; // still on the old street
                    }
                    String why = lay(level, bell, road, st.style, x, z, y, false);
                    if (why != null) {
                        stop = why;
                        break;
                    }
                    line.add(new int[] {x, z, y});
                    y = g.getY();
                }
                if (line.size() < 4) {
                    WHY.merge(stop == null ? "too short" : stop, 1, Integer::sum);
                    continue;
                }
                for (int[] c : line) {
                    lay(level, bell, road, st.style, c[0], c[1], c[2], true);
                    BlockPos g = groundAt(level, c[0], c[1], false);
                    lay(level, bell, road, st.style, c[0] + d[1], c[1] + d[0], g.getY(), true);
                    lay(level, bell, road, st.style, c[0] - d[1], c[1] - d[0], g.getY(), true);
                }
                int[] end = line.get(line.size() - 1);
                Paths.street(level, bell, line.get(0)[0], line.get(0)[1], end[0], end[1]);
                int reach = (int) Math.hypot(end[0] - bell.getX(), end[1] - bell.getZ()) + 24;
                if (reach > st.radius) {
                    st.radius = Math.min(160, reach);
                }
                LifeState.save();
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} laid a new street ({} blocks) toward {}, {}", st.name,
                        line.size(), end[0], end[1]);
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- growth

    /** A building an Advisor asked for: built next (founded villages) or soon (others). */
    static final class Wish {
        String role, id, what, by, byName;
        /** The Advisor has a stake to say where it goes: until then (game time) the village waits for them. */
        long stakeUntil;
    }

    static final String PLAN = "village_life_plan_stake";

    // ---------------------------------------------------------------- a building Plan (PlanNotices)

    /**
     * Would this village take on a new building now: houses on, not a founded village (it lays itself out), no player
     * Planner, nothing of its own going up, and short of beds (or a building asked for that's waiting on no stake).
     */
    static boolean wantsBuilding(ServerLevel level, BlockPos bell) {
        return nextBuilding(level, bell) != null;
    }

    /**
     * What the village would build next, as a wish's words ("house", "farm", or "tpl:job:<plan>"), or null when it
     * wouldn't take one on now. A founded village goes by its own plan (a home when beds run short, farms as it grows, a
     * workshop for the jobless); a generated one builds houses when it's short of beds.
     */
    private static String nextBuilding(ServerLevel level, BlockPos bell) {
        if (!LifeSettings.get().houses || Roles.byPlayer(level, bell, Roles.PLANNER)) {
            return null;
        }
        Settlements.Settlement st = Settlements.ofBell(level, bell);
        if (st != null) {
            return foundedNext(level, bell, st);
        }
        String dim = level.dimension().location().toString();
        int built = 0;
        for (Build b : all()) {
            if (b.dim.equals(dim) && b.owner.isEmpty() && (b.size == null || b.size.isEmpty())
                    && bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) < 16) {
                built++;
                if (!b.done) {
                    return null;
                }
            }
        }
        Wish w = LifeState.data.wishes.get(vkey(level, bell));
        if (w != null) {
            return w.stakeUntil <= level.getGameTime() ? "" : null;
        }
        if (built >= LifeSettings.get().maxNewHouses) {
            return null;
        }
        int folk = level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(64, 24, 64),
                Membership.mine(level, bell, Villager::isAlive)).size();
        long beds = level.getPoiManager().getCountInRange(h -> h.is(PoiTypes.HOME), bell, 64, PoiManager.Occupancy.ANY);
        return folk > beds ? "house" : null;
    }

    /** A founded village's next building, by the same reckoning as {@link #plan} ("" for one already asked for). */
    private static String foundedNext(ServerLevel level, BlockPos bell, Settlements.Settlement st) {
        if (Settlements.dayOne(level, bell)) {
            return null; // its first day's buildings go up by themselves
        }
        String dim = level.dimension().location().toString();
        int homes = 0, farms = 0, total = 0;
        java.util.Set<String> jobPlans = new java.util.HashSet<>();
        for (Build b : all()) {
            if (!b.dim.equals(dim) || bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) >= 16 || !b.owner.isEmpty()
                    || "center".equals(b.size)) {
                continue;
            }
            if (!b.done) {
                return null; // one project at a time
            }
            String role = b.role == null ? "" : b.role;
            switch (role) {
                case "farm" -> farms++;
                case "job" -> jobPlans.add(b.template);
                default -> homes++;
            }
            total++;
        }
        if (total >= LifeSettings.get().foundedMaxBuildings) {
            return null;
        }
        Wish w = LifeState.data.wishes.get(vkey(level, bell));
        if (w != null) {
            return w.stakeUntil <= level.getGameTime() ? "" : null;
        }
        List<Villager> folk = level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(st.radius, 32, st.radius),
                Villager::isAlive);
        if (folk.isEmpty()) {
            return null;
        }
        Plans p = plans(level, st.style);
        long beds = level.getPoiManager().getCountInRange(h -> h.is(PoiTypes.HOME), bell, st.radius, PoiManager.Occupancy.ANY);
        long jobless = folk.stream().filter(v -> !v.isBaby()
                && v.getVillagerData().getProfession() == VillagerProfession.NONE).count();
        long freeJobs = level.getPoiManager().getCountInRange(h -> h.is(net.minecraft.tags.PoiTypeTags.ACQUIRABLE_JOB_SITE),
                bell, st.radius, PoiManager.Occupancy.HAS_SPACE);
        if (homes == 0 && !p.homes().isEmpty()) {
            return "house";
        }
        if (farms == 0 && !p.farms().isEmpty()) {
            return "farm";
        }
        if (beds < folk.size() + 1 && !p.homes().isEmpty()) {
            return "house";
        }
        if (jobless > freeJobs && !p.jobs().isEmpty()) {
            List<String> fresh = new ArrayList<>(p.jobs());
            fresh.removeAll(jobPlans);
            return "tpl:job:" + pickOf(fresh.isEmpty() ? p.jobs() : fresh);
        }
        if (farms < 1 + folk.size() / 6 && !p.farms().isEmpty()) {
            return "farm";
        }
        return null;
    }

    /** Is the village still holding its next building for this player's stake? */
    static boolean wishBy(String vk, String player, long now) {
        Wish w = LifeState.data.wishes.get(vk);
        return w != null && player.equals(w.by) && w.stakeUntil > now;
    }

    /**
     * A building Plan taken: the village's next building (the one asked for, else a house) waits a day for this player's
     * stake. Null when done, else the Elder's line why not.
     */
    static String planBuilding(ServerLevel level, BlockPos bell, ServerPlayer p) {
        String next = nextBuilding(level, bell);
        if (next == null) {
            return "~The builders have already started on something. Another time.";
        }
        String vk = vkey(level, bell);
        Wish w = LifeState.data.wishes.get(vk);
        if (w == null) {
            String why = wish(level, bell, p, next.isEmpty() ? "house" : next, false);
            w = LifeState.data.wishes.get(vk);
            if (why != null || w == null) {
                return "~We've no plans for a house that'd suit, after all.";
            }
        } else {
            w.by = p.getUUID().toString();
            w.byName = p.getName().getString();
        }
        planStake(level, bell, p, w, 24000); // a day to set it
        LifeState.save();
        return null;
    }

    /** A building Plan given up before its stake was set: the village stops waiting. */
    static void dropWish(String vk, String player) {
        Wish w = LifeState.data.wishes.get(vk);
        if (w != null && player.equals(w.by)) {
            w.stakeUntil = 0;
            LifeState.save();
        }
    }

    /** Hands the Advisor a stake for their requested building; the village holds off five minutes for it. */
    static void planStake(ServerLevel level, BlockPos bell, ServerPlayer p, Wish w) {
        planStake(level, bell, p, w, 6000);
    }

    static void planStake(ServerLevel level, BlockPos bell, ServerPlayer p, Wish w, long wait) {
        w.stakeUntil = level.getGameTime() + wait;
        LifeState.save();
        ItemStack s = new ItemStack(ModItems.BUILDERS_STAKE.get());
        String what = w.what.replaceFirst("^an? ", "");
        s.set(DataComponents.CUSTOM_NAME, Component.literal("Builder's Stake (" + titleCase(what) + ")").setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        s.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Right-click the ground where you want it.").withStyle(ChatFormatting.GRAY),
                Component.literal(wait >= 24000 ? "The village waits a day for you." : "The village waits five minutes for you.")
                        .withStyle(ChatFormatting.GRAY))));
        s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        CustomData.update(DataComponents.CUSTOM_DATA, s, t -> {
            t.putString(PLAN, vkey(level, bell));
            t.putString(PLAN + "_id", w.id);
        });
        if (!p.getInventory().add(s)) {
            p.drop(s, false);
        }
    }

    /** The Ledger's Building page: what's going up, and what's asked for next. */
    static List<io.github.highverve.villagesrebuilt.ui.Net.Row> ledgerRows(ServerLevel level, BlockPos bell) {
        List<io.github.highverve.villagesrebuilt.ui.Net.Row> out = new ArrayList<>();
        String dim = level.dimension().location().toString();
        List<Build> built = new ArrayList<>(auxBuildings(level, bell));
        for (Build b : all()) {
            if (!b.dim.equals(dim) || bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) >= 16 || "center".equals(b.size)) {
                continue;
            }
            if (b.done) {
                built.add(0, b); // newest first
                continue;
            }
            String name = !b.owner.isEmpty() ? "House for " + ownerName(level, b.owner)
                    : titleCase(plainName(b.template, b.style == null ? styleOf(level, bell) : b.style));
            Work wk = WORK.get(b.id);
            String who = ahead(b) != null ? " · waiting its turn" : "";
            if (wk != null) {
                List<String> names = new ArrayList<>();
                for (UUID u : new UUID[] {wk.worker, wk.helper}) {
                    if (u != null && level.getEntity(u) instanceof Villager v && v.isAlive()) {
                        names.add(v.getName().getString());
                    }
                }
                who = names.isEmpty() ? "" : " · " + String.join(" and ", names) + " at work";
            }
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row(name, percent(level, b) + "% done" + who,
                    planBlocks(level, b.template), "✕", "bcancel:" + b.id, List.of(), List.of(), "plan:" + b.id)
                    .withView(viewOf(level, b)));
        }
        Wish w = LifeState.data.wishes.get(vkey(level, bell));
        if (w != null) {
            boolean waiting = w.stakeUntil > level.getGameTime();
            out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row("Next: " + titleCase(w.what.replaceFirst("^an? ", "")),
                    "Asked for by Advisor " + w.byName + (waiting ? " · waiting for their stake" : ""),
                    planBlocks(level, w.id), "", "", List.of(), List.of(), "plan:wish"));
        }
        if (!built.isEmpty()) {
            out.add(io.github.highverve.villagesrebuilt.ui.Net.divider("Built · " + built.size()));
            for (Build b : built) {
                out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row(builtName(level, bell, b), bearing(level, bell, b)
                        + (b.place == null || b.place.isEmpty() ? "" : " · " + b.place), planBlocks(level, b.template), "", "",
                        List.of(), List.of(), "plan:" + b.id).withView(viewOf(level, b)));
            }
        }
        List<Generated> gen = generated(level, bell);
        if (!gen.isEmpty()) {
            out.add(io.github.highverve.villagesrebuilt.ui.Net.divider("Since its founding · " + gen.size()));
            for (Generated g : gen) {
                var x = g.box();
                out.add(new io.github.highverve.villagesrebuilt.ui.Net.Row(generatedName(g.id()), conditionWord(g.pct()) + (g.pct() >= 0 && g.pct() < 90 ? " (" + g.pct()
                        + "%)" : "") + " · " + bearing(bell, x), planBlocks(level, g.id()), "", "", List.of(), List.of(),
                        "plan:gen:" + x.minX() + "," + x.minY() + "," + x.minZ())
                        .withView(io.github.highverve.villagesrebuilt.ui.Net.view(x.minX(), x.minY(), x.minZ(), x.maxX(), x.maxY(), x.maxZ())));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- the buildings a village was generated with

    /** One of a world village's own buildings: its plan, where it stands, and how much of it is still there (-1 unseen). */
    record Generated(String id, net.minecraft.world.level.levelgen.structure.BoundingBox box, int pct) {
    }

    private static final Map<String, Object[]> GENERATED = new HashMap<>();

    /** The buildings this village was generated with (houses, workshops, farms, its square), nearest the bell first. */
    static List<Generated> generated(ServerLevel level, BlockPos bell) {
        String vk = vkey(level, bell);
        Object[] cached = GENERATED.get(vk);
        if (cached != null && level.getGameTime() - (long) cached[0] < 200) {
            @SuppressWarnings("unchecked")
            List<Generated> l = (List<Generated>) cached[1];
            return l;
        }
        List<Generated> out = new ArrayList<>();
        var start = Crimes.village(level, bell);
        if (start != null) {
            for (var piece : start.getPieces()) {
                if (!(piece instanceof net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece pp)) {
                    continue;
                }
                var m = ELEMENT.matcher(pp.getElement().toString());
                if (!m.find()) {
                    continue;
                }
                String id = m.group(1);
                if (!Signs.BUILDING.matcher(id).find() && !id.contains("town_center") || id.contains("accessory")) {
                    continue;
                }
                out.add(new Generated(id, piece.getBoundingBox(), condition(level, id, pp)));
            }
        }
        out.sort(Comparator.comparingDouble(g -> g.box().getCenter().distSqr(bell)));
        GENERATED.put(vk, new Object[] {level.getGameTime(), out});
        return out;
    }

    /**
     * How much of a generated building still stands, as a percentage: each block of its plan that's there counts in
     * full, a different solid block (moss, a biome's own wood, a repair) counts most of the way. Ground, plants and
     * crops in the plan don't count. -1 if it isn't loaded.
     */
    private static int condition(ServerLevel level, String id,
            net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece pp) {
        var box = pp.getBoundingBox();
        if (!level.hasChunksAt(box.minX(), box.minZ(), box.maxX(), box.maxZ())) {
            return -1;
        }
        Tpl t = tpl(level, id);
        if (t == null || t.pos.isEmpty()) {
            return -1;
        }
        double have = 0;
        int total = 0;
        for (int i = 0; i < t.pos.size(); i++) {
            BlockState want = t.states.get(i);
            if (want.isAir() || !want.getFluidState().isEmpty() || natural(want) || want.is(BlockTags.CROPS)
                    || want.is(Blocks.FARMLAND) || want.is(Blocks.DIRT_PATH)) {
                continue;
            }
            BlockPos q = net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.transform(t.pos.get(i),
                    net.minecraft.world.level.block.Mirror.NONE, pp.getRotation(), BlockPos.ZERO).offset(pp.getPosition());
            BlockState s = level.getBlockState(q);
            total++;
            if (s.is(want.getBlock())) {
                have += 1;
            } else if (!s.isAir() && s.getFluidState().isEmpty() && !s.is(BlockTags.REPLACEABLE)) {
                have += 0.75;
            }
        }
        return total == 0 ? -1 : (int) Math.round(100 * have / total);
    }

    /**
     * The doors of a world village's own buildings that are gone (zombies break them down, which no event tells of):
     * put on the repair list, as the plan has them. Not in a house a player owns, where a door may be gone on purpose.
     * How many were found.
     */
    static int missingDoors(ServerLevel level, BlockPos bell) {
        var start = Crimes.village(level, bell);
        if (start == null) {
            return 0;
        }
        int n = 0;
        for (var piece : start.getPieces()) {
            if (!(piece instanceof net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece pp)) {
                continue;
            }
            var m = ELEMENT.matcher(pp.getElement().toString());
            if (!m.find() || m.group(1).matches(".*(street|road|terminator|/villagers/|/animals/|deco).*")) {
                continue;
            }
            var box = piece.getBoundingBox();
            if (!level.hasChunksAt(box.minX(), box.minZ(), box.maxX(), box.maxZ()) || !Signs.players(level, box).isEmpty()) {
                continue;
            }
            Tpl t = tpl(level, m.group(1));
            if (t == null) {
                continue;
            }
            for (int i = 0; i < t.pos.size(); i++) {
                BlockState want = t.states.get(i);
                if (!(want.getBlock() instanceof net.minecraft.world.level.block.DoorBlock)) {
                    continue;
                }
                BlockPos q = net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.transform(t.pos.get(i),
                        net.minecraft.world.level.block.Mirror.NONE, pp.getRotation(), BlockPos.ZERO).offset(pp.getPosition());
                if (level.getBlockState(q).isAir()) {
                    Repairs.fill(level, q, want.rotate(level, q, pp.getRotation()));
                    n++;
                }
            }
        }
        return n;
    }

    /**
     * The post and light most used in a world village's own buildings (its fences or walls, its torches or
     * lanterns), from their plans: {post, light}, either null if it has none.
     */
    static String[] lightStyle(ServerLevel level, BlockPos bell) {
        Map<String, Integer> posts = new HashMap<>(), lights = new HashMap<>();
        var start = Crimes.village(level, bell);
        if (start != null) {
            for (var piece : start.getPieces()) {
                if (!(piece instanceof net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece pp)) {
                    continue;
                }
                var m = ELEMENT.matcher(pp.getElement().toString());
                if (!m.find()) {
                    continue;
                }
                Tpl t = tpl(level, m.group(1));
                if (t == null) {
                    continue;
                }
                for (BlockState s : t.states) {
                    Block bl = s.getBlock();
                    if (bl instanceof net.minecraft.world.level.block.FenceBlock || bl instanceof net.minecraft.world.level.block.WallBlock) {
                        posts.merge(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(bl).toString(), 1, Integer::sum);
                    } else if (bl == Blocks.TORCH || bl == Blocks.WALL_TORCH) {
                        lights.merge("minecraft:torch", 1, Integer::sum);
                    } else if (bl == Blocks.SOUL_TORCH || bl == Blocks.SOUL_WALL_TORCH) {
                        lights.merge("minecraft:soul_torch", 1, Integer::sum);
                    } else if (bl instanceof net.minecraft.world.level.block.LanternBlock) {
                        lights.merge(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(bl).toString(), 1, Integer::sum);
                    }
                }
            }
        }
        return new String[] {top(posts), top(lights)};
    }

    private static String top(Map<String, Integer> m) {
        return m.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
    }

    /** "Intact", "Damaged", "In ruins", "Mostly gone", or "Not seen lately". */
    static String conditionWord(int pct) {
        return pct < 0 ? "Not seen lately" : pct >= 90 ? "Intact" : pct >= 65 ? "Damaged" : pct >= 30 ? "In ruins" : "Mostly gone";
    }

    /** "minecraft:village/plains/houses/plains_small_house_1" -> "Small House"; a zombie village's too. */
    static String generatedName(String id) {
        return titleCase(cleanName(id));
    }

    /** Where a box stands from the bell: "by the bell" or "~24 blocks north-east". */
    private static String bearing(BlockPos bell, net.minecraft.world.level.levelgen.structure.BoundingBox box) {
        double dx = box.getCenter().getX() - bell.getX(), dz = box.getCenter().getZ() - bell.getZ();
        int d = (int) Math.round(Math.sqrt(dx * dx + dz * dz));
        return d < 6 ? "by the bell" : "~" + d + " blocks " + Expeditions.direction(Math.atan2(dx, -dz));
    }

    private static Generated generatedAt(ServerLevel level, BlockPos bell, String which) {
        for (Generated g : generated(level, bell)) {
            var b = g.box();
            if (which.equals(b.minX() + "," + b.minY() + "," + b.minZ())) {
                return g;
            }
        }
        return null;
    }

    /** Who last pressed a building's cancel button, and when (server ticks): the second press within 10 s does it. */
    private static final Map<UUID, String> CANCEL_ASKED = new HashMap<>();

    /**
     * The Ledger's cancel button on a building going up: calls it off and marks what's already up for deconstruction.
     * A Planner may call off the village's own; a commissioned house only by whoever it's for. True to show the page again.
     */
    static boolean cancelBuild(ServerLevel level, BlockPos bell, ServerPlayer p, String id) {
        Build b = null;
        for (Build x : all()) {
            if (x.id.equals(id) && !x.done) {
                b = x;
            }
        }
        if (b == null) {
            return true;
        }
        String name = builtName(level, bell, b);
        boolean mine = p.getUUID().toString().equals(b.owner);
        if (!b.owner.isEmpty() && !mine) {
            Works.say(p, "Only " + ownerName(level, b.owner) + " may call off their house.", ChatFormatting.RED);
            return false;
        }
        if (b.owner.isEmpty() && !Roles.can(level, bell, p, Roles.PLANNER)) {
            Works.say(p, "Only a Planner (or an Advisor or the Elder) may call off a building.", ChatFormatting.RED);
            return false;
        }
        long now = level.getServer().getTickCount();
        String ask = CANCEL_ASKED.get(p.getUUID());
        if (ask == null || !ask.startsWith(id + "|") || now - Long.parseLong(ask.substring(id.length() + 1)) > 200) {
            CANCEL_ASKED.put(p.getUUID(), id + "|" + now);
            Works.say(p, "Press ✕ again to call off " + Msg.g(name) + ". What's up already is marked for deconstruction"
                    + (mine ? "; what you paid isn't returned." : "."), ChatFormatting.GOLD);
            return false;
        }
        CANCEL_ASKED.remove(p.getUUID());
        // what the builders have put up so far (and is still there) comes down again
        List<Step> st = steps(level, b);
        List<Works.Task> tasks = new ArrayList<>();
        java.util.Set<String> keys = new java.util.HashSet<>();
        for (int i = 0; i < Math.min(b.next, st.size()); i++) {
            Step s = st.get(i);
            if (s.kind() == 0 || s.state().isAir() || !keys.add(Works.key(s.pos()))) {
                continue;
            }
            BlockState now2 = level.getBlockState(s.pos());
            if (now2.is(s.state().getBlock()) && Works.removable(level, s.pos(), now2)) {
                tasks.add(new Works.Task(s.pos(), "", true, false));
            }
        }
        Work w = WORK.remove(b.id);
        if (w != null) {
            for (UUID u : new UUID[] {w.worker, w.helper}) {
                if (u != null) {
                    release(u);
                }
            }
        }
        STEPS.remove(b.id);
        all().remove(b);
        if (!tasks.isEmpty()) {
            Works.Plan wp = Works.plan(vkey(level, bell));
            Works.unmark(wp, keys);
            Works.newJob(wp, "decon", "Called off: " + name, tasks);
        }
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} called off {} ({}), {} blocks marked to come down", p.getName().getString(),
                name, b.template, tasks.size());
        Works.say(p, "Called off " + Msg.g(name) + "." + (tasks.isEmpty() ? ""
                : " [[" + tasks.size() + "]] blocks are marked for deconstruction."), ChatFormatting.GOLD);
        return true;
    }

    /** A camera view of a building (empty if its bounds aren't known). */
    private static String viewOf(ServerLevel level, Build b) {
        try {
            var x = box(level, b);
            return x == null ? "" : io.github.highverve.villagesrebuilt.ui.Net.view(x.minX(), x.minY(), x.minZ(), x.maxX(), x.maxY(), x.maxZ());
        } catch (Exception e) {
            return "";
        }
    }

    /** A building's name: the house for its owner, or what it is ("Fletcher House"). */
    static String builtName(ServerLevel level, BlockPos bell, Build b) {
        if (isAux(b)) {
            return b.aux.name;
        }
        return !b.owner.isEmpty() ? "House for " + ownerName(level, b.owner)
                : titleCase(plainName(b.template, b.style == null ? styleOf(level, bell) : b.style));
    }

    /** Where a building stands from the bell: "~24 blocks north-east". */
    private static String bearing(ServerLevel level, BlockPos bell, Build b) {
        double cx = b.ox, cz = b.oz;
        try {
            var box = box(level, b);
            if (box != null) {
                cx = box.getCenter().getX();
                cz = box.getCenter().getZ();
            }
        } catch (Exception ignored) {
        }
        double dx = cx - bell.getX(), dz = cz - bell.getZ();
        int d = (int) Math.round(Math.sqrt(dx * dx + dz * dz));
        return d < 6 ? "by the bell" : "~" + d + " blocks " + Expeditions.direction(Math.atan2(dx, -dz));
    }

    private static String ownerName(ServerLevel level, String owner) {
        try {
            var pl = level.getServer().getPlayerList().getPlayer(UUID.fromString(owner));
            if (pl != null) {
                return pl.getName().getString();
            }
            var prof = level.getServer().getProfileCache() == null ? null
                    : level.getServer().getProfileCache().get(UUID.fromString(owner)).orElse(null);
            return prof != null ? prof.getName() : "a traveler";
        } catch (Exception e) {
            return "a traveler";
        }
    }

    /**
     * Is it raining at this village? Rain is world-wide in Minecraft, but a desert or savanna never sees a drop of it
     * (and up high, or somewhere cold, it's snow): only where the village's land has rain does it count.
     */
    static boolean rainingAt(ServerLevel level, BlockPos bell) {
        return level.isRaining() && level.getBiome(bell).value().getPrecipitationAt(bell)
                == net.minecraft.world.level.biome.Biome.Precipitation.RAIN;
    }

    /** Why the village's own palisade isn't going up just now (the crews resting, rain), or null when it is. */
    static String wallPause(ServerLevel level, BlockPos bell) {
        return Works.pause(level, Crimes.main(level, bell));
    }

    /** How much of the palisade going up is done, in percent. */
    static int wallPercent(ServerLevel level, BlockPos bell, Settlements.Settlement st) {
        int n = building(st, bell).size();
        int raised = st.wallAt - Works.autoPending(Works.plan(vkey(level, Crimes.main(level, bell)))); // marked, not yet built
        return n == 0 ? 0 : Math.max(0, Math.min(99, raised * 100 / n));
    }

    /** Keeps a villager at a spot (watching {@code look}) for a while: called to the bell, say. */
    /** Lets a villager held at a spot go back to their day. */
    static void letGo(java.util.UUID id) {
        HOLD.remove(id);
    }

    /** The village voted for a building (a "home", "farm" or "job"): it's next to go up. */
    static void wishFor(ServerLevel level, BlockPos bell, String role, String byName) {
        String key = vkey(level, bell);
        if (LifeState.data.wishes.containsKey(key)) {
            return;
        }
        String style = styleOf(level, bell);
        Plans plans = plans(level, style);
        String exact = null;
        if (role.startsWith("tpl:")) { // an exact plan, chosen on the Call a Vote page: "tpl:home:<plan>"
            String[] f = role.split(":", 3);
            if (f.length < 3) {
                return;
            }
            role = f[1];
            exact = f[2];
        }
        List<String> from = switch (role) {
            case "home" -> plans.homes();
            case "farm" -> plans.farms();
            default -> plans.jobs();
        };
        if (from.isEmpty() || exact != null && !from.contains(exact)) {
            return;
        }
        Wish wish = new Wish();
        wish.role = role;
        wish.id = exact != null ? exact : pickOf(from);
        wish.what = "a " + plainName(wish.id, style);
        wish.by = "";
        wish.byName = byName;
        LifeState.data.wishes.put(key, wish);
        LifeState.save();
    }

    static void keepFor(ServerLevel level, Villager v, BlockPos at, BlockPos look, int ticks) {
        HOLD.put(v.getUUID(), new Hold(level, at, look, level.getGameTime() + ticks));
    }

    static String vkey(ServerLevel level, BlockPos bell) {
        return level.dimension().location() + "|" + bell.getX() + "," + bell.getY() + "," + bell.getZ();
    }

    /** The village's style: a founded one keeps its own; others go by the land. */
    static String styleOf(ServerLevel level, BlockPos bell) {
        Settlements.Settlement s = Settlements.ofBell(level, bell);
        if (s != null && s.style != null) {
            return s.style;
        }
        // a generated village: the style its own houses came from (a modded one too), else the land's
        String f = folder(level, bell);
        if (f != null && (f.endsWith("/houses") || f.endsWith("/house"))) {
            String st = f.substring(0, f.lastIndexOf('/'));
            if (st.startsWith("minecraft:village/")) {
                st = st.substring("minecraft:village/".length());
            }
            if (level.registryAccess().registryOrThrow(Registries.TEMPLATE_POOL).get(ResourceLocation.parse(pool(st, "houses"))) != null) {
                return st;
            }
        }
        return style(level, bell);
    }

    /** What an Advisor may ask for here: a house, a farm, and the workshops this village's style has. */
    static List<String> wishable(ServerLevel level, BlockPos bell) {
        String st = styleOf(level, bell);
        Plans p = plans(level, st);
        java.util.TreeSet<String> jobs = new java.util.TreeSet<>();
        for (String j : p.jobs()) {
            jobs.add(plainName(j, st));
        }
        List<String> out = new ArrayList<>();
        out.add("a house");
        if (!p.farms().isEmpty()) {
            out.add("a farm");
        }
        out.addAll(jobs);
        return out;
    }

    private static final Map<String, String> WISH_WORDS = Map.ofEntries(Map.entry("smithy", "smith"),
            Map.entry("blacksmith", "smith"), Map.entry("forge", "smith"), Map.entry("church", "temple"),
            Map.entry("chapel", "temple"), Map.entry("shrine", "temple"), Map.entry("cleric", "temple"),
            Map.entry("priest", "temple"), Map.entry("librarian", "library"), Map.entry("books", "library"),
            Map.entry("map", "cartographer"), Map.entry("maps", "cartographer"), Map.entry("archer", "fletcher"),
            Map.entry("arrows", "fletcher"), Map.entry("bows", "fletcher"), Map.entry("leather", "tannery"),
            Map.entry("leatherworker", "tannery"), Map.entry("meat", "butcher"), Map.entry("armor", "armorer"),
            Map.entry("armour", "armorer"), Map.entry("fishing", "fisher"), Map.entry("fisherman", "fisher"),
            Map.entry("horses", "stable"), Map.entry("horse", "stable"), Map.entry("wool", "shepherd"),
            Map.entry("stonemason", "mason"), Map.entry("tools", "tool"), Map.entry("weapons", "weapon"));

    /** Records an Advisor's request. Null when taken, else why not: wish_pending, unknown_building, village_full. */
    static String wish(ServerLevel level, BlockPos bell, ServerPlayer p, String what) {
        return wish(level, bell, p, what, false);
    }

    static String wish(ServerLevel level, BlockPos bell, ServerPlayer p, String what, boolean replace) {
        String key = vkey(level, bell);
        if (LifeState.data.wishes.containsKey(key) && !replace) {
            return "wish_pending";
        }
        Settlements.Settlement st = Settlements.ofBell(level, bell);
        if (st != null) {
            String dim = level.dimension().location().toString();
            int total = 0;
            for (Build b : all()) {
                if (b.dim.equals(dim) && bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) < 16 && b.owner.isEmpty()
                        && !"center".equals(b.size)) {
                    total++;
                }
            }
            if (total >= LifeSettings.get().foundedMaxBuildings) {
                return "village_full";
            }
        }
        String style = styleOf(level, bell);
        Plans plans = plans(level, style);
        String w = what.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z ]", " ").trim();
        Wish wish = new Wish();
        if (what.startsWith("tpl:")) {
            // an exact plan from the request screen
            String[] f = what.split(":", 3);
            if (f.length < 3) {
                return "unknown_building";
            }
            List<String> from = switch (f[1]) {
                case "home" -> plans.homes();
                case "farm" -> plans.farms();
                default -> plans.jobs();
            };
            if (!from.contains(f[2])) {
                return "unknown_building";
            }
            wish.role = f[1];
            wish.id = f[2];
            wish.what = "a " + plainName(f[2], style);
            wish.by = p.getUUID().toString();
            wish.byName = p.getName().getString();
            LifeState.data.wishes.put(key, wish);
            LifeState.save();
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} asked {} for {} ({})", wish.byName, Standing.placeName(level, bell),
                    wish.what, wish.id);
            return null;
        }
        List<String> exactJob = plans.jobs().stream().filter(j -> plainName(j, style).equalsIgnoreCase(what.trim())).toList();
        if (!exactJob.isEmpty()) {
            wish.role = "job";
            wish.id = pickOf(exactJob);
            wish.what = "a " + plainName(wish.id, style);
        } else if (w.matches(".*\\b(house|houses|home|homes|cottage|hut|cabin|dwelling)\\b.*") && !plans.homes().isEmpty()) {
            wish.role = "home";
            wish.id = pickOf(plans.homes());
            wish.what = "a " + plainName(wish.id, style);
        } else if (w.matches(".*\\b(farm|farms|field|fields|crops|garden)\\b.*") && !plans.farms().isEmpty()) {
            wish.role = "farm";
            wish.id = pickOf(plans.farms());
            wish.what = "a " + plainName(wish.id, style);
        } else if (plans.jobs().stream().anyMatch(j -> plainName(j, style).equalsIgnoreCase(what.trim()))) {
            List<String> exact = plans.jobs().stream().filter(j -> plainName(j, style).equalsIgnoreCase(what.trim())).toList();
            wish.role = "job";
            wish.id = pickOf(exact);
            wish.what = "a " + plainName(wish.id, style);
        } else {
            List<String> words = new ArrayList<>();
            for (String t : w.split(" +")) {
                String s = WISH_WORDS.getOrDefault(t, t);
                if (s.length() >= 3 && !s.matches("the|and|for|new|one|please|build|some|could|would|you|can")) {
                    words.add(s.endsWith("s") && s.length() > 4 ? s.substring(0, s.length() - 1) : s);
                }
            }
            List<String> hits = new ArrayList<>();
            for (String j : plans.jobs()) {
                String n = plainName(j, style).replace(" ", "");
                for (String s : words) {
                    if (n.contains(s)) {
                        hits.add(j);
                        break;
                    }
                }
            }
            if (hits.isEmpty()) {
                return "unknown_building";
            }
            wish.role = "job";
            wish.id = pickOf(hits);
            wish.what = "a " + plainName(wish.id, style);
        }
        wish.by = p.getUUID().toString();
        wish.byName = p.getName().getString();
        LifeState.data.wishes.put(key, wish);
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} asked {} for {} ({})", wish.byName, Standing.placeName(level, bell),
                wish.what, wish.id);
        return null;
    }

    /** The palisade's block, by style. */
    static BlockState wallBlock(String style) {
        String s = style == null ? "" : shortName(style);
        if (s.matches(".*(badlands|pueblo|red_rock|mesa).*")) {
            return Blocks.CUT_RED_SANDSTONE.defaultBlockState();
        } else if (s.matches(".*desert.*")) {
            return Blocks.CUT_SANDSTONE.defaultBlockState();
        } else if (s.matches(".*(savanna|acacia|coconut).*")) {
            return Blocks.ACACIA_LOG.defaultBlockState();
        } else if (s.matches(".*(snow|taiga|spruce|swedish|viking|polish|swiss|rustic).*")) {
            return Blocks.SPRUCE_LOG.defaultBlockState();
        } else if (s.matches(".*birch.*")) {
            return Blocks.BIRCH_LOG.defaultBlockState();
        } else if (s.matches(".*(jungle|polynesian|tribal).*")) {
            return Blocks.JUNGLE_LOG.defaultBlockState();
        } else if (s.matches(".*(japanese|cherry).*")) {
            return Blocks.CHERRY_LOG.defaultBlockState();
        } else if (s.matches(".*(swamp|boat|cypress).*")) {
            return Blocks.MANGROVE_LOG.defaultBlockState();
        } else if (s.matches(".*(salem|forgotten|dark|tudor|pumpkin).*")) {
            return Blocks.DARK_OAK_LOG.defaultBlockState();
        }
        return Blocks.OAK_LOG.defaultBlockState();
    }

    /** The columns of a ring round the bell, in order. */
    static List<int[]> ring(BlockPos bell, int r) {
        List<int[]> out = new ArrayList<>();
        int n = (int) (Math.PI * 2 * r * 2);
        for (int i = 0; i < n; i++) {
            double a = Math.PI * 2 * i / n;
            int x = bell.getX() + (int) Math.round(Math.cos(a) * r), z = bell.getZ() + (int) Math.round(Math.sin(a) * r);
            int[] last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && last[0] == x && last[1] == z || !out.isEmpty() && out.get(0)[0] == x && out.get(0)[1] == z) {
                continue;
            }
            out.add(new int[] {x, z});
        }
        // a diagonal step gets a column on the outside of the corner, so the wall is two thick there, never joined
        // only at a corner
        List<int[]> full = new ArrayList<>();
        for (int i = 0; i < out.size(); i++) {
            int[] a = out.get(i), b = out.get((i + 1) % out.size());
            full.add(a);
            if (out.size() > 2 && a[0] != b[0] && a[1] != b[1] && Math.abs(a[0] - b[0]) <= 1 && Math.abs(a[1] - b[1]) <= 1) {
                int[] p = {b[0], a[1]}, q = {a[0], b[1]};
                double dp = Math.hypot(p[0] - bell.getX(), p[1] - bell.getZ()), dq = Math.hypot(q[0] - bell.getX(), q[1] - bell.getZ());
                full.add(dp >= dq ? p : q);
            }
        }
        return full;
    }

    /** The gateways at the four quarters (north, south, east, west of the bell), three blocks wide. */
    static boolean quarterGate(BlockPos bell, int[] c, int r) {
        int dx = c[0] - bell.getX(), dz = c[1] - bell.getZ();
        return Math.abs(dx) <= 1 && Math.abs(dz) > r / 2 || Math.abs(dz) <= 1 && Math.abs(dx) > r / 2;
    }

    /** Takes the wall's blocks out of this column (only the wall's own kind). */
    /**
     * Raiders break through the palisade nearest (x, z): three columns come down. Returns their places on the ring (for
     * mending), or null if there's no wall there to break.
     */
    static int[] breach(ServerLevel level, Settlements.Settlement st, BlockPos bell, double x, double z) {
        if (st.wallR <= 0) {
            return null;
        }
        List<int[]> ring = ring(bell, st.wallR);
        int best = -1;
        double bd = Double.MAX_VALUE;
        for (int i = 0; i < ring.size(); i++) {
            double d = Math.hypot(ring.get(i)[0] - x, ring.get(i)[1] - z);
            if (d < bd && Palisades.autoColAt(level, bell, ring.get(i)[0], ring.get(i)[1]) != null) {
                bd = d;
                best = i;
            }
        }
        if (best < 0 || bd > 12) {
            return null;
        }
        BlockState wall = wallBlock(st.style);
        int[] out = new int[3];
        var dust = new net.minecraft.core.particles.BlockParticleOption(net.minecraft.core.particles.ParticleTypes.BLOCK, wall);
        for (int k = 0; k < 3; k++) {
            int i = Math.floorMod(best - 1 + k, ring.size());
            int[] c = ring.get(i);
            out[k] = i;
            BlockPos g = Palisades.groundUnder(level, bell, c[0], c[1]);
            clearWall(level, bell, c, wall);
            level.sendParticles(dust, c[0] + 0.5, g.getY() + 2.5, c[1] + 0.5, 30, 0.4, 1.2, 0.4, 0.1);
            level.playSound(null, g.above(2), net.minecraft.sounds.SoundEvents.ZOMBIE_BREAK_WOODEN_DOOR,
                    net.minecraft.sounds.SoundSource.HOSTILE, 1.2f, 0.8f);
        }
        LifeState.save();
        return out;
    }

    /**
     * A breach mended: its columns raised again, as wall, or (for the village's hero) as a gateway, with pillars beside
     * it. The village stays closed; the gateway's only there.
     */
    static void mend(ServerLevel level, Settlements.Settlement st, BlockPos bell, int[] idx, boolean gate) {
        List<int[]> ring = ring(bell, st.wallR);
        for (int i : idx) {
            if (i < 0 || i >= ring.size()) {
                continue;
            }
            int[] c = ring.get(i);
            if (Palisades.autoColAt(level, bell, c[0], c[1]) != null || Palisades.colAt(level, c[0], c[1])) {
                continue;
            }
            BlockPos fl = wallFloor(level, c[0], c[1]);
            WallSpot sp = wallSpot(level, bell, ring, i, fl.getY(), gate ? 2 : 0);
            if (sp == null) {
                sp = new WallSpot(fl, 0, 0, 0);
            }
            Palisades.raiseAuto(level, bell, sp.g(), gate ? 2 : 0, sp.fill(), sp.plug(), sp.plugTop());
        }
        if (gate && idx.length > 0) {
            for (int side : new int[] {Math.floorMod(idx[0] - 1, ring.size()), Math.floorMod(idx[idx.length - 1] + 1, ring.size())}) {
                int[] c = ring.get(side);
                if (Palisades.autoColAt(level, bell, c[0], c[1]) != null) {
                    Palisades.reprofile(level, bell, c[0], c[1], 3);
                }
            }
        }
        LifeState.save();
    }

    private static void clearWall(ServerLevel level, BlockPos bell, int[] c, BlockState wall) {
        if (Palisades.handCol(level, bell, c[0], c[1])) {
            return; // marked by a player: theirs to keep
        }
        // the column as laid, with any footing under it: a gateway's open bottom doesn't stop its top coming down too
        Palisades.takeDown(level, bell, c[0], c[1]);
        BlockPos g = Palisades.groundUnder(level, bell, c[0], c[1]);
        for (int y = 1; y <= 6; y++) {
            BlockPos q = g.above(y);
            if (Palisades.takeBack(level, bell, q) || level.getBlockState(q).is(wall.getBlock())) {
                level.setBlock(q, Blocks.AIR.defaultBlockState(), 3);
            } else {
                break;
            }
        }
    }

    /** How far out a walled village may build: inside its wall (the old one, while a wider one goes up). */
    private static int wallLimit(Settlements.Settlement st) {
        return st.oldWallR > 0 ? st.oldWallR : st.wallR;
    }

    /** The palisade's lobes (centre x, z, radius). */
    static List<int[]> lobes(Settlements.Settlement st) {
        if (st.lobes == null) {
            st.lobes = new ArrayList<>();
        }
        return st.lobes;
    }

    /**
     * Inside the palisade by at least margin blocks: within the main ring (the old one, while a wider one goes up) or
     * a finished lobe.
     */
    static boolean inWall(Settlements.Settlement st, BlockPos bell, double x, double z, double margin) {
        if (Math.hypot(x - bell.getX(), z - bell.getZ()) <= wallLimit(st) - margin) {
            return true;
        }
        List<int[]> ls = lobes(st);
        for (int i = 0; i < Math.min(st.lobesReady, ls.size()); i++) {
            int[] l = ls.get(i);
            if (Math.hypot(x - l[0], z - l[1]) <= l[2] - margin) {
                return true;
            }
        }
        return false;
    }

    /** Within any of the palisade's circles (lobes going up too), or no more than margin outside. */
    static boolean nearWall(Settlements.Settlement st, BlockPos bell, double x, double z, double margin) {
        if (Math.hypot(x - bell.getX(), z - bell.getZ()) <= Math.max(st.wallR, st.oldWallR) + margin) {
            return true;
        }
        for (int[] l : lobes(st)) {
            if (Math.hypot(x - l[0], z - l[1]) <= l[2] + margin) {
                return true;
            }
        }
        return false;
    }

    /** A lobe's own columns: its circle, less what lies inside the main ring or another lobe. */
    private static List<int[]> lobeCols(Settlements.Settlement st, BlockPos bell, int idx) {
        List<int[]> ls = lobes(st);
        int[] lb = ls.get(idx);
        List<int[]> out = new ArrayList<>();
        for (int[] c : ring(new BlockPos(lb[0], 0, lb[1]), lb[2])) {
            boolean in = Math.hypot(c[0] - bell.getX(), c[1] - bell.getZ()) < st.wallR - 1.5;
            for (int i = 0; i < ls.size() && !in; i++) {
                in = i != idx && Math.hypot(c[0] - ls.get(i)[0], c[1] - ls.get(i)[1]) < ls.get(i)[2] - 1.5;
            }
            if (!in) {
                out.add(c);
            }
        }
        return out;
    }

    private static boolean raisingLobe(Settlements.Settlement st) {
        return st.lobesReady < lobes(st).size();
    }

    /** The stretch of wall going up: the newest lobe while one is, else the main ring. */
    private static List<int[]> building(Settlements.Settlement st, BlockPos bell) {
        return raisingLobe(st) ? lobeCols(st, bell, lobes(st).size() - 1) : ring(bell, st.wallR);
    }

    /** A lobe's gateway: three blocks wide, on its far side from the bell. */
    private static boolean lobeGate(BlockPos bell, int[] lb, int[] c) {
        double ux = lb[0] - bell.getX(), uz = lb[1] - bell.getZ(), len = Math.hypot(ux, uz);
        if (len < 1) {
            return false;
        }
        ux /= len;
        uz /= len;
        double px = c[0] - lb[0], pz = c[1] - lb[1];
        return px * ux + pz * uz > 0 && Math.abs(px * uz - pz * ux) <= 1.2;
    }

    private static String compass(double dx, double dz) {
        String[] n = {"east", "southeast", "south", "southwest", "west", "northwest", "north", "northeast"};
        return n[(int) Math.floorMod(Math.round(Math.toDegrees(Math.atan2(dz, dx)) / 45.0), 8)];
    }

    /**
     * A walled village with no room left inside walls in more land the way it's growing: a lobe overlapping the wall
     * there (on dry, loaded land), the wall running round it, and the old stretch now inside taken down once it
     * stands. The rest of the wall stays where it is. True when it began one.
     */
    private static boolean outgrow(ServerLevel level, BlockPos bell, Settlements.Settlement st) {
        LifeSettings cfg = LifeSettings.get();
        List<int[]> ls = lobes(st);
        if (Roles.byPlayer(level, bell, Roles.WALLWARDEN)) {
            return false;
        }
        if (!cfg.palisades || st.wallR == 0 || !st.wallDone || st.oldWallR > 0 || st.clearing || raisingLobe(st)
                || ls.size() >= cfg.palisadeLobes || st.lobeAt > 0 && level.getGameTime() - st.lobeAt < 24000) {
            return false;
        }
        int lr = cfg.palisadeLobeRadius;
        String dim = level.dimension().location().toString();
        double best = -1;
        int[] pick = null;
        for (int k = 0; k < 16; k++) {
            double a = Math.PI * 2 * k / 16 + RNG.nextDouble() * 0.2;
            double dx = Math.cos(a), dz = Math.sin(a);
            double edge = 0;
            for (int d = 0; d < 200; d++) {
                if (inWall(st, bell, bell.getX() + dx * d, bell.getZ() + dz * d, 0)) {
                    edge = d;
                }
            }
            double cd = edge + lr / 3.0;
            if (cd + lr > 150) {
                continue;
            }
            int cx = bell.getX() + (int) Math.round(dx * cd), cz = bell.getZ() + (int) Math.round(dz * cd);
            int land = 0;
            boolean loaded = true;
            for (int s = 0; s < 13; s++) {
                double b = Math.PI * 2 * s / 12, f = s == 12 ? 0 : lr * 0.7;
                int sx = cx + (int) Math.round(Math.cos(b) * f), sz = cz + (int) Math.round(Math.sin(b) * f);
                if (!level.hasChunkAt(new BlockPos(sx, 0, sz))) {
                    loaded = false;
                    break;
                }
                BlockState g = level.getBlockState(groundAt(level, sx, sz, false));
                if (!g.isAir() && g.getFluidState().isEmpty()) {
                    land++;
                }
            }
            if (!loaded || land < 9) {
                continue;
            }
            // how crowded the wall is that way
            double ex = bell.getX() + dx * edge, ez = bell.getZ() + dz * edge;
            int crowd = 0;
            for (Build b : all()) {
                if (!b.dim.equals(dim) || bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) >= 16) {
                    continue;
                }
                net.minecraft.world.level.levelgen.structure.BoundingBox bb = box(level, b);
                if (bb != null && Math.hypot((bb.minX() + bb.maxX()) / 2.0 - ex, (bb.minZ() + bb.maxZ()) / 2.0 - ez) < 28) {
                    crowd++;
                }
            }
            double score = crowd * 3 + land / 6.0 + RNG.nextDouble();
            if (score > best) {
                best = score;
                pick = new int[] {cx, cz, lr};
            }
        }
        if (pick == null) {
            return false;
        }
        ls.add(pick);
        st.lobeAt = level.getGameTime();
        st.wallAt = 0;
        st.wallDone = false;
        st.wallTopAt = -1;
        st.radius = Math.max(st.radius, Math.min(160,
                (int) Math.hypot(pick[0] - bell.getX(), pick[1] - bell.getZ()) + pick[2] + 8));
        LifeState.save();
        String way = compass(pick[0] - bell.getX(), pick[1] - bell.getZ());
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} is walling in more land to the {} ({}, {} r{})", st.name, way, pick[0],
                pick[1], pick[2]);
        for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(160, 64, 160))) {
            pl.sendSystemMessage(Msg.of("The villagers of " + Msg.g(st.name) + " have outgrown their palisade and begun"
                    + " walling in more land to the " + way + "."));
        }
        return true;
    }

    /** A street runs out here (within two blocks): the palisade leaves a gateway. */
    static boolean gateway(ServerLevel level, int cx, int cz, int x, int z) {
        double ux = x - cx, uz = z - cz, len = Math.hypot(ux, uz);
        if (len < 1) {
            return false;
        }
        ux /= len;
        uz /= len;
        // a street heading through: road just inside (or outside) the wall and again five blocks further on, in line
        // (one running along the wall is never on both)
        for (int side : new int[] {-1, 1}) {
            for (int o = -1; o <= 1; o++) {
                if (roadAt(level, x, z, ux, uz, side, o, 1, 2) && roadAt(level, x, z, ux, uz, side, o, 5, 6)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A street block at {@code from}..{@code to} blocks in or out (side) from the column, {@code o} along the wall. */
    private static boolean roadAt(ServerLevel level, int x, int z, double ux, double uz, int side, int o, int from, int to) {
        for (int t = from; t <= to; t++) {
            int px = (int) Math.round(x + side * ux * t - uz * o), pz = (int) Math.round(z + side * uz * t + ux * o);
            if (level.hasChunkAt(new BlockPos(px, 0, pz))) {
                BlockPos g = groundAt(level, px, pz, false);
                if (isRoad(level, g) || worldStreet(level, g) || RoadWeaverRoads.at(level, g)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The streets a village was generated with: every column one of its street pieces laid a block in, and the bounds of
     * any piece whose plan can't be read (taken whole).
     */
    private record Streets(java.util.Set<Long> cols, List<net.minecraft.world.level.levelgen.structure.BoundingBox> unread) {
    }

    /** The streets of the world's villages, by village, and when that was last looked up. */
    private static final Map<String, Streets> STREETS = new HashMap<>();
    private static long streetsAt;

    /**
     * On one of the streets a village was generated with, any style's (a piece from its streets pool), where it's laid
     * with something other than bare ground: modded villages pave theirs with planks, bricks and the like. Only where the
     * piece actually laid a block: its bounds reach well past the street (a plaza's corners, a bend's inside), and ground
     * there that just isn't in the vanilla tags (a modded salt flat, say) is no street.
     */
    private static boolean worldStreet(ServerLevel level, BlockPos g) {
        if (natural(level.getBlockState(g))) {
            return false;
        }
        var start = Crimes.village(level, g);
        if (start == null) {
            return false;
        }
        if (level.getGameTime() - streetsAt > 6000 || level.getGameTime() < streetsAt) {
            STREETS.clear();
            streetsAt = level.getGameTime();
        }
        Streets sts = STREETS.computeIfAbsent(level.dimension().location() + "|" + start.getChunkPos().toLong(), k -> {
            java.util.Set<Long> cols = new java.util.HashSet<>();
            List<net.minecraft.world.level.levelgen.structure.BoundingBox> unread = new ArrayList<>();
            for (var piece : start.getPieces()) {
                if (!(piece instanceof net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece pp)) {
                    continue;
                }
                String el = pp.getElement().toString();
                if (!el.contains("street")) {
                    continue;
                }
                var m = ELEMENT.matcher(el);
                Tpl t = m.find() ? tpl(level, m.group(1)) : null;
                if (t == null) {
                    unread.add(pp.getBoundingBox());
                    continue;
                }
                // laid as the piece places its plan: turned about its corner, then set at its position
                for (int i = 0; i < t.pos.size(); i++) {
                    if (t.states.get(i).isAir()) {
                        continue;
                    }
                    BlockPos w = net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.transform(
                            t.pos.get(i), net.minecraft.world.level.block.Mirror.NONE, pp.getRotation(), BlockPos.ZERO)
                            .offset(pp.getPosition());
                    cols.add(net.minecraft.world.level.ChunkPos.asLong(w.getX(), w.getZ()));
                }
            }
            return new Streets(cols, unread);
        });
        if (sts.cols().contains(net.minecraft.world.level.ChunkPos.asLong(g.getX(), g.getZ()))) {
            return true;
        }
        for (var b : sts.unread()) {
            if (g.getX() >= b.minX() && g.getX() <= b.maxX() && g.getZ() >= b.minZ() && g.getZ() <= b.maxZ()) {
                return true;
            }
        }
        return false;
    }

    /** Is this column of the wall a gateway (a street crossing, or the gaps at the quarters or a lobe's far side)? */
    private static boolean gateHere(ServerLevel level, BlockPos bell, Settlements.Settlement st, int[] lb, int[] c) {
        if (st.sealed) {
            return false; // closed to outsiders: no way in
        }
        int cx = lb != null ? lb[0] : bell.getX(), cz = lb != null ? lb[1] : bell.getZ();
        return gateway(level, cx, cz, c[0], c[1]) || (lb != null ? lobeGate(bell, lb, c) : quarterGate(bell, c, st.wallR));
    }

    /** Wall (0), gateway (2), or a pillar (3) beside a gateway, for the column at {@code i} of this stretch. */
    private static int profileAt(ServerLevel level, BlockPos bell, Settlements.Settlement st, int[] lb, List<int[]> cols, int i) {
        int[] c = cols.get(i);
        if (gateHere(level, bell, st, lb, c)) {
            return 2;
        }
        for (int k : new int[] {i - 1, i + 1}) {
            int[] n = cols.get(Math.floorMod(k, cols.size()));
            if (Math.abs(n[0] - c[0]) <= 1 && Math.abs(n[1] - c[1]) <= 1 && gateHere(level, bell, st, lb, n)) {
                return Palisades.PILLAR;
            }
        }
        return 0;
    }

    /** How deep a dip, or a hollow under the ground, the wall builds a footing up from (deeper is a ravine: left open). */
    private static final int MAX_FILL = 16;

    /**
     * Where a ring column goes: on the ground at {@code g}, with {@code fill} blocks of footing laid in a dip first, and
     * {@code plug} blocks closing a hollow under the ground (the top one at {@code plugTop}).
     */
    private record WallSpot(BlockPos g, int fill, int plug, int plugTop) {
    }

    /**
     * Where column {@code i} of the ring stands, on its ground at height {@code gy}, or null to leave it open:
     * - in a dip (2 or more below the middle height of the ground 6 columns either side, and below the highest ground
     *   on each side), a footing goes in up to that height first, so the top of the wall runs level instead of sinking;
     *   a ravine deeper than 16 is left open;
     * - over a hollow just under the ground (an overhang, a crust over a pit) that's open to the air close by, the
     *   hollow under it is closed down to its floor, so nothing walks through beneath (on an outcrop the wall still
     *   stands on top, so nothing walks over it either);
     * - never on water, in a building, on a player's or the crews' work; a gateway stands on its street as it lies.
     */
    private static WallSpot wallSpot(ServerLevel level, BlockPos bell, List<int[]> cols, int i, int gy, int pf) {
        int[] c = cols.get(i);
        BlockPos g = new BlockPos(c[0], gy, c[1]);
        BlockState gs = level.getBlockState(g);
        if (gs.is(Blocks.WATER) && pf != 2) {
            // shallow water (a shore, a pond's edge, up to 3 deep): the column stands on the bed, through the water
            for (int d = 1; d <= 3 && !wallSolid(level, g); d++) {
                BlockState s = level.getBlockState(g.below());
                if (!(s.is(Blocks.WATER) || s.is(Blocks.SEAGRASS) || s.is(Blocks.TALL_SEAGRASS) || s.is(Blocks.KELP)
                        || s.is(Blocks.KELP_PLANT) || wallSolid(level, g.below()))) {
                    break;
                }
                g = g.below();
            }
            if (!wallSolid(level, g)) {
                return null; // deeper: a river or a lake, left open
            }
            gy = g.getY();
            gs = level.getBlockState(g);
        }
        if (gs.isAir() || !gs.getFluidState().isEmpty() || inside(level, g) || inside(level, g.above())) {
            return null;
        }
        if (pf == 2) {
            return new WallSpot(g, 0, 0, 0);
        }
        if (!wallBase(level, bell, g, gs)) {
            return null;
        }
        // the ground along the ring round it: its middle height, and the highest on either side
        List<Integer> ys = new ArrayList<>();
        int left = Integer.MIN_VALUE, right = Integer.MIN_VALUE;
        for (int k = -6; k <= 6; k++) {
            int[] n = cols.get(Math.floorMod(i + k, cols.size()));
            if (k == 0 || Math.abs(n[0] - c[0]) > 9 || Math.abs(n[1] - c[1]) > 9
                    || !level.hasChunkAt(new BlockPos(n[0], 0, n[1]))) {
                continue;
            }
            int y = natGround(level, bell, n);
            ys.add(y);
            if (k < 0) {
                left = Math.max(left, y);
            } else {
                right = Math.max(right, y);
            }
        }
        int fill = 0;
        if (ys.size() >= 4 && left != Integer.MIN_VALUE && right != Integer.MIN_VALUE) {
            java.util.Collections.sort(ys);
            int to = Math.min(ys.get((ys.size() - 1) / 2), Math.min(left, right));
            if (gy < to - 1) {
                if (to - gy > MAX_FILL) {
                    return null; // a ravine: too deep to build up from
                }
                fill = to - gy;
                for (int y = gy + 1; y <= to + 1; y++) {
                    if (inside(level, new BlockPos(c[0], y, c[1]))) {
                        return null;
                    }
                }
            }
        }
        // a hollow under the ground, up to 16 down (under an overhang or a ledge, a crust over a pit)
        int top = Integer.MIN_VALUE;
        for (int y = gy - 1; y >= gy - MAX_FILL; y--) {
            BlockPos q = new BlockPos(c[0], y, c[1]);
            if (!level.getBlockState(q).getFluidState().isEmpty()) {
                break; // water under it: left be
            }
            if (!wallSolid(level, q)) {
                top = y;
                break;
            }
        }
        if (top != Integer.MIN_VALUE) {
            int floor = top - 1;
            while (floor > top - MAX_FILL && !wallSolid(level, new BlockPos(c[0], floor, c[1]))) {
                if (!level.getBlockState(new BlockPos(c[0], floor, c[1])).getFluidState().isEmpty()) {
                    floor = Integer.MIN_VALUE;
                    break;
                }
                floor--;
            }
            boolean loose = false; // sand or gravel just over it would fall in once the wall goes on top
            for (int y = top + 1; y <= Math.min(gy, top + 3); y++) {
                loose |= level.getBlockState(new BlockPos(c[0], y, c[1])).getBlock() instanceof net.minecraft.world.level.block.FallingBlock;
            }
            if (floor > top - MAX_FILL && wallSolid(level, new BlockPos(c[0], floor, c[1]))
                    && (loose && gy - top <= 3 || openBeside(level, c[0], c[1], top))) {
                return new WallSpot(g, fill, top - floor, top); // open to a pit or a cliff close by: closed to its floor
            }
        }
        return new WallSpot(g, fill, 0, 0);
    }

    /** Is a hollow reaching up to {@code top} open to the air close by (a column within 4 whose ground is lower)? */
    private static boolean openBeside(ServerLevel level, int x, int z, int top) {
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                if ((dx != 0 || dz != 0) && level.hasChunkAt(new BlockPos(x + dx, 0, z + dz))
                        && wallFloor(level, x + dx, z + dz).getY() < top) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The ground at this ring column before the wall: under a column already up (and its footing), or from the sky. */
    private static int natGround(ServerLevel level, BlockPos bell, int[] n) {
        int y = Palisades.groundY(level, bell, n[0], n[1]);
        return y != Integer.MIN_VALUE ? y : wallFloor(level, n[0], n[1]).getY();
    }

    /** The top of the ground at x, z for the wall: down through trees, plants and cacti (water stops it). */
    private static BlockPos wallFloor(ServerLevel level, int x, int z) {
        BlockPos p = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, new BlockPos(x, 0, z)).below();
        for (int i = 0; i < 48 && p.getY() > level.getMinBuildHeight(); i++) {
            BlockState s = level.getBlockState(p);
            if (!s.getFluidState().isEmpty()
                    || wallSolid(level, p) && !s.is(Blocks.CACTUS) && !s.is(Blocks.BAMBOO) && !Palisades.terrainSlab(s)) {
                break;
            }
            p = p.below();
        }
        return p;
    }

    /**
     * Ground a column of the wall can stand on: the land as the world made it, modded rock too (not a building, a
     * structure's blocks, nor what a player or the crews put there).
     */
    private static boolean wallBase(ServerLevel level, BlockPos bell, BlockPos g, BlockState s) {
        if (s.hasBlockEntity() || isRoad(level, g) || RoadWeaverRoads.at(level, g) || Repairs.byPlayer(level, g)
                || Works.placedAt(level, Crimes.main(level, bell), g)) {
            return false; // (a street, or one of RoadWeaver's roads: a gateway goes there, or it's left open)
        }
        return natural(s) || s.is(BlockTags.OVERWORLD_CARVER_REPLACEABLES) || wallSolid(level, g) && wild(level, g, s);
    }

    private static boolean wallSolid(ServerLevel level, BlockPos q) {
        BlockState s = level.getBlockState(q);
        return !(s.isAir() || s.is(BlockTags.REPLACEABLE) || s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS)
                || !s.getFluidState().isEmpty() || s.getCollisionShape(level, q).isEmpty());
    }

    /** Version of the ring's layout: walls finished under an older one are walked once more and brought up to it. */
    private static final int WALL_REV = 4;

    /**
     * A finished wall walked once more: gateways only where streets cross, pillars beside them, a column on the outside
     * of each diagonal step, a column wherever one can now stand (modded rock, a dip given a footing, over a hollow),
     * and a column sunk into a dip, or over an open hollow, laid again on a footing. A stretch at a time.
     */
    private static void revise(ServerLevel level, Settlements.Settlement st, BlockPos bell) {
        List<int[]> ls = lobes(st);
        List<List<int[]>> parts = new ArrayList<>();
        List<int[]> main = new ArrayList<>();
        for (int[] c : ring(bell, st.wallR)) {
            boolean in = false;
            for (int[] lb : ls) {
                in |= Math.hypot(c[0] - lb[0], c[1] - lb[1]) < lb[2] - 1.5;
            }
            if (!in) {
                main.add(c);
            }
        }
        parts.add(main);
        for (int i = 0; i < ls.size(); i++) {
            parts.add(lobeCols(st, bell, i));
        }
        if (st.revFor != WALL_REV) {
            // a walk under an older layout stopped part-way: this one goes all the way round
            st.revFor = WALL_REV;
            st.revAt = 0;
        }
        int n = 0;
        while (n < 24) {
            int at = st.revAt, part = 0;
            while (part < parts.size() && at >= parts.get(part).size()) {
                at -= parts.get(part).size();
                part++;
            }
            if (part >= parts.size()) {
                st.wallRev = WALL_REV;
                st.revAt = 0;
                LifeState.save();
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} brought its palisade up to date (gateways, footings, gaps)", st.name);
                return;
            }
            List<int[]> cols = parts.get(part);
            int[] c = cols.get(at);
            if (!level.hasChunkAt(new BlockPos(c[0], 0, c[1]))) {
                LifeState.save();
                return; // wait for that land to be loaded
            }
            st.revAt++;
            n++;
            int[] lb = part == 0 ? null : ls.get(part - 1);
            int want = profileAt(level, bell, st, lb, cols, at);
            Palisades.Col has = Palisades.autoColAt(level, bell, c[0], c[1]);
            if (has != null) {
                int gy = has.y - 1 - has.fill;
                WallSpot sp = wallSpot(level, bell, cols, at, gy, want);
                if (sp != null && (sp.fill() > has.fill || sp.plug() > 0 && has.plug == 0)) {
                    // sunk into a dip, or over a hollow open beneath it: laid again on a footing
                    Palisades.takeDown(level, bell, c[0], c[1]);
                    Palisades.raiseAuto(level, bell, sp.g(), want, sp.fill(), sp.plug(), sp.plugTop());
                } else if (want == 2 || want == Palisades.PILLAR || has.profile == 2 || has.profile == Palisades.PILLAR) {
                    Palisades.reprofile(level, bell, c[0], c[1], want);
                }
                continue;
            }
            if (Palisades.colAt(level, c[0], c[1])) {
                continue; // a player's column
            }
            // no column here: a corner the wall now fills, or a stretch it couldn't stand on before
            WallSpot sp = wallSpot(level, bell, cols, at, wallFloor(level, c[0], c[1]).getY(), want);
            if (sp != null) {
                Palisades.raiseAuto(level, bell, sp.g(), want, sp.fill(), sp.plug(), sp.plugTop());
            }
        }
        LifeState.save();
    }

    /**
     * Once a founded village is big enough, its villagers raise a palisade round it, two blocks high, a stretch at a
     * time in fair daytime weather, leaving open gateways wherever a street goes out (no gates: what can walk in,
     * walks in). The village then keeps its buildings and streets inside it.
     */
    static void palisade(ServerLevel level, Settlements.Settlement st, BlockPos bell, int folk) {
        LifeSettings cfg = LifeSettings.get();
        if (Palisades.ownOff(level, bell)) {
            return; // turned off on the Palisades page
        }
        if (st.sealed && !st.wallDone) {
            return; // a closed village's wall goes up all at once (Closed)
        }
        if (cfg.palisades && st.wallR > 0 && !Palisades.adopt(level, st, bell)) {
            return; // taking over a ring raised before profiles
        }
        if (st.wallR == 0 && Palisades.handLaid(level, bell)) {
            return; // the village has the palisade a player laid out: it raises none of its own
        }
        if (st.wallR == 0 && Roles.byPlayer(level, bell, Roles.WALLWARDEN)) {
            return; // a player Wallwarden lays out the palisade
        }
        if (!cfg.palisades || st.wallR == 0 && folk < cfg.palisadeVillagers
                || st.wallDone && st.wallTopAt < 0 && st.gates && st.oldWallR == 0 && !st.clearing && st.wallRev >= WALL_REV) {
            return;
        }
        long tod = level.getDayTime() % 24000L;
        if (tod < 1000 || tod > 11000 || rainingAt(level, bell)) {
            return;
        }
        String dim = level.dimension().location().toString();
        if (st.wallR == 0) {
            st.wallR = ringRadius(level, st, bell);
            st.wallAt = 0;
            st.gates = true;
            LifeState.save();
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} began a palisade, {} blocks out", st.name, st.wallR);
            for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(160, 64, 160))) {
                pl.sendSystemMessage(Msg.of("The villagers of " + Msg.g(st.name)
                        + " have begun raising a palisade round their village."));
            }
        }
        List<int[]> ring = ring(bell, st.wallR);
        BlockState wall = wallBlock(st.style);
        if (st.wallDone && st.clearing) {
            // the new lobe stands: the old wall inside it comes down, a stretch at a time (a player's columns stay)
            List<int[]> ls = lobes(st);
            int[] lb = ls.get(ls.size() - 1);
            List<int[]> inner = new ArrayList<>();
            List<List<int[]>> circles = new ArrayList<>();
            circles.add(ring);
            for (int i = 0; i < ls.size() - 1; i++) {
                circles.add(ring(new BlockPos(ls.get(i)[0], 0, ls.get(i)[1]), ls.get(i)[2]));
            }
            for (List<int[]> cs : circles) {
                for (int[] c : cs) {
                    if (Math.hypot(c[0] - lb[0], c[1] - lb[1]) < lb[2] - 1.5) {
                        inner.add(c);
                    }
                }
            }
            int n = 0;
            while (st.clearAt < inner.size() && n < 24) {
                int[] c = inner.get(st.clearAt);
                if (!level.hasChunkAt(new BlockPos(c[0], 0, c[1]))) {
                    LifeState.save();
                    return;
                }
                if (Palisades.autoCol(level, bell, c[0], c[1])) {
                    clearWall(level, bell, c, wall);
                }
                st.clearAt++;
                n++;
            }
            if (st.clearAt >= inner.size()) {
                st.clearing = false;
                st.clearAt = 0;
                st.lobesReady = ls.size();
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} opened its new land to the village", st.name);
                for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(160, 64, 160))) {
                    pl.sendSystemMessage(Msg.of("The villagers of " + Msg.g(st.name)
                            + " **have walled in their new land.**"));
                }
            }
            LifeState.save();
            return;
        }
        if (st.wallDone && st.oldWallR > 0) {
            // the new wall stands: the old one comes down, a stretch at a time
            List<int[]> old = ring(bell, st.oldWallR);
            int n = 0;
            while (st.oldAt < old.size() && n < 24) {
                int[] c = old.get(st.oldAt);
                if (!level.hasChunkAt(new BlockPos(c[0], 0, c[1]))) {
                    return;
                }
                clearWall(level, bell, c, wall);
                st.oldAt++;
                n++;
            }
            if (st.oldAt >= old.size()) {
                st.oldWallR = 0;
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} took down its old palisade", st.name);
            }
            LifeState.save();
            return;
        }
        if (st.wallDone && !st.gates) {
            // a wall built before there were gateways at the four quarters: open them
            for (int[] c : ring) {
                if (quarterGate(bell, c, st.wallR)) {
                    if (!level.hasChunkAt(new BlockPos(c[0], 0, c[1]))) {
                        return;
                    }
                    clearWall(level, bell, c, wall);
                }
            }
            st.gates = true;
            LifeState.save();
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} opened gateways in its palisade", st.name);
            return;
        }
        if (st.wallDone && st.wallTopAt >= 0) {
            st.wallTopAt = -1; // the old walk round topping up low stretches: the revision below sees to them now
            LifeState.save();
        }
        if (st.wallDone && st.wallRev < WALL_REV) {
            revise(level, st, bell);
            return;
        }
        if (st.wallDone) {
            return;
        }
        // raising: one column a second (see palisadeTick), for as long as these 10 s checks keep passing
        RAISING.put(dim + "|" + bell.asLong(), new Raising(level.dimension(), st, bell.immutable(), level.getGameTime()));
    }

    /** How far out a village's ring palisade goes: round its buildings (and a world village's houses and workplaces). */
    static int ringRadius(ServerLevel level, Settlements.Settlement st, BlockPos bell) {
        String dim = level.dimension().location().toString();
        double far = 0;
        for (Build b : all()) {
            if (!b.dim.equals(dim) || bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) >= 16) {
                continue;
            }
            net.minecraft.world.level.levelgen.structure.BoundingBox bb = box(level, b);
            if (bb == null) {
                continue;
            }
            for (int[] c : new int[][] {{bb.minX(), bb.minZ()}, {bb.minX(), bb.maxZ()}, {bb.maxX(), bb.minZ()},
                    {bb.maxX(), bb.maxZ()}}) {
                far = Math.max(far, Math.hypot(c[0] - bell.getX(), c[1] - bell.getZ()));
            }
        }
        if (Settlements.worldOnly(st)) {
            // one of the world's own: round its houses and workplaces
            far = Math.max(far, level.getPoiManager().getInRange(h -> h.is(net.minecraft.world.entity.ai.village.poi.PoiTypes.HOME)
                    || h.is(net.minecraft.tags.PoiTypeTags.ACQUIRABLE_JOB_SITE), bell, st.radius,
                    net.minecraft.world.entity.ai.village.poi.PoiManager.Occupancy.ANY)
                    .mapToDouble(r -> Math.hypot(r.getPos().getX() - bell.getX(), r.getPos().getZ() - bell.getZ()))
                    .max().orElse(0));
        }
        return Math.max(40, Math.min(110, (int) far + 14));
    }

    /**
     * A village closed to outsiders raises its palisade at once, before anyone gets near: every column a wall (no
     * gateways; streets walled across too), and the gateways of a wall it already had closed up. A stretch a call;
     * true once it's all up. Waits for land that isn't loaded yet.
     */
    static boolean sealNow(ServerLevel level, Settlements.Settlement st, BlockPos bell, int most) {
        if (st.wallR == 0) {
            st.wallR = ringRadius(level, st, bell);
            st.wallAt = 0;
        }
        List<int[]> ring = ring(bell, st.wallR);
        long t0 = System.nanoTime();
        int n = 0, i = st.wallAt, gap = -1;
        while (i < ring.size() && n < most && System.nanoTime() - t0 < 15_000_000L) {
            int[] c = ring.get(i++);
            if (!level.hasChunkAt(new BlockPos(c[0], 0, c[1]))) {
                if (gap < 0) {
                    gap = i - 1; // land not loaded yet: come back for it, and go on round meanwhile
                }
                continue;
            }
            Palisades.Col has = Palisades.autoColAt(level, bell, c[0], c[1]);
            if (has != null) {
                if (has.profile != 0) {
                    Palisades.reprofile(level, bell, c[0], c[1], 0); // a gateway (or a pillar by one) walled up
                    n++;
                }
                continue;
            }
            if (Palisades.colAt(level, c[0], c[1])) {
                continue; // someone's own column
            }
            n++;
            BlockPos fl = wallFloor(level, c[0], c[1]);
            WallSpot sp = wallSpot(level, bell, ring, i - 1, fl.getY(), 0);
            if (sp == null && level.getBlockState(fl).getFluidState().isEmpty()
                    && (isRoad(level, fl) || worldStreet(level, fl) || RoadWeaverRoads.at(level, fl))) {
                sp = new WallSpot(fl, 0, 0, 0); // a street going out: walled across
            }
            if (sp != null) {
                Palisades.raiseAuto(level, bell, sp.g(), 0, sp.fill(), sp.plug(), sp.plugTop());
            }
        }
        st.wallAt = gap >= 0 ? gap : i;
        if (gap >= 0 || i < ring.size()) {
            LifeState.save();
            return false;
        }
        st.wallDone = true;
        st.wallTopAt = -1;
        st.gates = true;
        st.wallRev = WALL_REV;
        st.revFor = WALL_REV;
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} is closed to outsiders: its palisade stands, with no gateways", st.name);
        return true;
    }

    private record Raising(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim,
            Settlements.Settlement st, BlockPos bell, long seen) {
    }

    /** Villages raising a palisade right now, as last confirmed by palisade(). */
    private static final java.util.Map<String, Raising> RAISING = new java.util.HashMap<>();

    /** Every second: each village raising its palisade puts up its next column. */
    static void palisadeTick(net.minecraft.server.MinecraftServer srv) {
        if (srv.getTickCount() % 20 != 0 || RAISING.isEmpty()) {
            return;
        }
        var it = RAISING.values().iterator();
        while (it.hasNext()) {
            Raising r = it.next();
            ServerLevel level = srv.getLevel(r.dim());
            if (level == null || r.st().wallDone || level.getGameTime() - r.seen() > 260) {
                it.remove(); // finished, or no longer confirmed (turned off, night, rain, nobody near)
                continue;
            }
            long tod = level.getDayTime() % 24000L;
            if (tod < 1000 || tod > 11000 || !level.hasChunkAt(r.bell()) || rainingAt(level, r.bell())) {
                continue;
            }
            raiseStep(level, r.st(), r.bell());
            if (r.st().wallDone) {
                it.remove();
            }
        }
    }

    /** Columns of the village's own palisade marked ahead of its crews: they work along it, a stretch at a time. */
    private static final int WALL_AHEAD = 24;

    private static void raiseStep(ServerLevel level, Settlements.Settlement st, BlockPos bell) {
        int placed = 0, looked = 0;
        boolean lobe = raisingLobe(st);
        int[] lb = lobe ? lobes(st).get(lobes(st).size() - 1) : null;
        List<int[]> raising = building(st, bell);
        Works.Plan wp = Works.plan(vkey(level, Crimes.main(level, bell)));
        int pending = Works.autoPending(wp);
        while (st.wallAt < raising.size() && placed < 4 && pending + placed < WALL_AHEAD && looked++ < 64) {
            int[] c = raising.get(st.wallAt);
            if (!level.hasChunkAt(new BlockPos(c[0], 0, c[1]))) {
                break; // wait for that land to be loaded
            }
            int pf = profileAt(level, bell, st, lobe ? lb : null, raising, st.wallAt);
            st.wallAt++;
            if (Palisades.colAt(level, c[0], c[1])) {
                continue; // a column already stands here (a player's, or one of an older ring)
            }
            WallSpot sp = wallSpot(level, bell, raising, st.wallAt - 1, wallFloor(level, c[0], c[1]).getY(), pf);
            if (sp == null) {
                continue; // water, a building, a ravine, or what someone built: left as it is
            }
            Palisades.markAuto(level, bell, sp.g(), pf, sp.fill(), sp.plug(), sp.plugTop());
            placed++;
        }
        if (st.wallAt >= raising.size() && Works.autoPending(wp) > 0) {
            if (placed > 0) {
                LifeState.save();
            }
            return; // all marked: the crews finish what's left
        }
        if (st.wallAt >= raising.size() && lobe) {
            st.wallDone = true;
            st.clearing = true;
            st.clearAt = 0;
            LifeState.save();
            return;
        }
        if (st.wallAt >= raising.size()) {
            st.wallDone = true;
            st.wallTopAt = -1;
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} finished its palisade", st.name);
            for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(160, 64, 160))) {
                pl.sendSystemMessage(Msg.of("The villagers of " + Msg.g(st.name) + " **have finished their palisade.**"));
            }
        }
        if (placed > 0 || st.wallDone) {
            LifeState.save();
        }
    }

    /** When each founded village last planned (game time), for its pace. */
    private static final Map<String, Long> PLANNED = new HashMap<>();
    /** Plans in a row that found no room, by settlement: each waits longer before the next try. */
    private static final Map<String, Integer> STUCK = new HashMap<>();

    private static void grow(MinecraftServer srv, boolean all, boolean minute) {
        if (!LifeSettings.get().houses) {
            return;
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            long tod = level.getDayTime() % 24000L;
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 64);
            boolean dayOne = bell != null && Settlements.dayOne(level, bell);
            if (bell == null || !minute && !dayOne || !dayOne && (tod < 1000 || tod > 9000)
                    || !seen.add(level.dimension().location() + bell.toShortString())) {
                continue;
            }
            // a founded village is new and small: it grows quicker, closer in, and clears trees for its houses
            Settlements.Settlement settlement = Settlements.ofBell(level, bell);
            boolean founded = settlement != null;
            Wish wish = LifeState.data.wishes.get(vkey(level, bell));
            if (wish != null && wish.stakeUntil > level.getGameTime()) {
                continue; // waiting for the Advisor's stake
            }
            if (!founded && !all && wish == null) {
                continue;
            }
            if (wish == null && Roles.byPlayer(level, bell, Roles.PLANNER)) {
                continue; // a player Planner decides what's built
            }
            if (founded) {
                long now = level.getGameTime();
                Long last = PLANNED.get(settlement.id);
                int wait = Math.min(10, 1 + STUCK.getOrDefault(settlement.id, 0));
                if (last == null || dayOne && now - last >= 190
                        || now - last >= wait * Math.max(1, LifeSettings.get().foundedPlanMinutes) * 1200L - 100) {
                    PLANNED.put(settlement.id, now);
                    plan(level, bell, settlement);
                }
                continue;
            }
            String dim = level.dimension().location().toString();
            int built = 0;
            boolean active = false;
            for (Build b : all()) {
                if (b.dim.equals(dim) && b.owner.isEmpty() && (b.size == null || b.size.isEmpty()) && bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) < 16) {
                    built++;
                    active |= !b.done;
                }
            }
            if (active || wish == null && built >= LifeSettings.get().maxNewHouses) {
                continue;
            }
            int folk = level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(64, 24, 64), Membership.mine(level, bell, Villager::isAlive)).size();
            long beds = level.getPoiManager().getCountInRange(h -> h.is(PoiTypes.HOME), bell, 64, PoiManager.Occupancy.ANY);
            if (wish == null && folk <= beds) {
                continue;
            }
            String style = wish != null ? styleOf(level, bell) : style(level, bell);
            String first = wish != null ? wish.id
                    : pick(level, folder(level, bell), style, RNG.nextInt(3) == 0 ? "medium" : "small", true);
            if (first == null) {
                continue;
            }
            // a medium house that fits nowhere: a small one is tried too (a smaller plot crosses less slope)
            List<String> designs = new ArrayList<>(List.of(first));
            if (wish == null && !founded && first.contains("medium")) {
                String small = pick(level, folder(level, bell), style, "small", true);
                if (small != null && !small.equals(first)) {
                    designs.add(small);
                }
            }
            // twice as many villagers as beds: the village builds as a commission would (steeper ground, pond edges)
            boolean crowded = !founded && folk >= 2 * Math.max(1, beds);
            // a palisade round it (raised or going up): new houses go inside it, and only look that far out
            Settlements.Settlement walled = Settlements.wall(level, bell);
            boolean walls = walled != null && walled.wallR > 0;
            int reach = walls ? Math.max(20, Math.min(58, wallLimit(walled) - 4)) : 58;
            boolean placed = false;
            Map<String, Integer> whyNot = new java.util.TreeMap<>();
            for (String id : designs) {
            Tpl t = tpl(level, id);
            if (t == null || placed) {
                continue;
            }
            for (int tries = 0; tries < (founded ? 150 : 40); tries++) {
                double a = RNG.nextDouble() * Math.PI * 2, dist = founded ? 10 + RNG.nextInt(30) : 18 + RNG.nextInt(reach - 18);
                int cx = bell.getX() + (int) (Math.cos(a) * dist), cz = bell.getZ() + (int) (Math.sin(a) * dist);
                int r = pickRot(t, bell.getX() - cx, bell.getZ() - cz);
                int ox = cx - w(t, r) / 2, oz = cz - d(t, r) / 2;
                if (walls && !inWallBox(walled, bell, ox, oz, w(t, r), d(t, r), 3)) {
                    whyNot.merge("outside the palisade", 1, Integer::sum);
                    continue;
                }
                Site s = site(level, t, r, ox, oz, !founded && !crowded);
                String no = s.why() != null ? s.why() : !founded && !nearVillage(level, t, r, ox, s.oy(), oz) ? "away from the village" : null;
                if (no != null) {
                    whyNot.merge(no.replaceAll(" at -?\\d+, .*", ""), 1, Integer::sum); // by kind, not by block
                    continue;
                }
                placed = true;
                Build b = start(level, bell, id, t, r, ox, s.oy(), oz, style, "", "");
                String what = "a new house";
                if (wish != null) {
                    b.role = wish.role;
                    what = wish.what + ", as Advisor " + wish.byName + " asked";
                    LifeState.data.wishes.remove(vkey(level, bell));
                    LifeState.save();
                }
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} ({} villagers, {} beds) started {} ({}) at {}", b.place,
                        folk, beds, what, id, new BlockPos(ox, s.oy(), oz).toShortString());
                for (ServerPlayer pl : level.getEntitiesOfClass(ServerPlayer.class, new AABB(bell).inflate(160, 64, 160))) {
                    pl.sendSystemMessage(Msg.of("The villagers of " + Msg.g(b.place) + " have started building "
                            + (wish != null ? Msg.g(wish.what) + ", as Advisor " + Msg.g(wish.byName) + " asked"
                            : Msg.g(what)) + "."));
                }
                break;
            }
            }
            if (!placed) {
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} ({} villagers, {} beds{}) found no spot for a new house ({}); tried: {}",
                        Standing.placeName(level, bell), folk, beds, crowded ? ", crowded" : "", String.join(" or ", designs), whyNot);
                if (walls && wish == null) {
                    outgrow(level, bell, walled); // no room left inside the palisade: it walls in more land (a lobe)
                }
            }
        }
    }

    /** A building's whole footprint (every corner) inside the palisade by at least margin blocks. */
    static boolean inWallBox(Settlements.Settlement st, BlockPos bell, int ox, int oz, int w, int d, double margin) {
        return inWall(st, bell, ox, oz, margin) && inWall(st, bell, ox + w - 1, oz, margin)
                && inWall(st, bell, ox, oz + d - 1, margin) && inWall(st, bell, ox + w - 1, oz + d - 1, margin);
    }

    /** Part of a new house (so the village mends it too). */
    static boolean inside(ServerLevel level, BlockPos p) {
        String dim = level.dimension().location().toString();
        for (Build b : all()) {
            if (!b.dim.equals(dim)) {
                continue;
            }
            Tpl t = tpl(level, b.template);
            if (t != null && p.getX() >= b.ox && p.getX() < b.ox + w(t, b.rot) && p.getZ() >= b.oz
                    && p.getZ() < b.oz + d(t, b.rot) && p.getY() >= b.oy - 6 && p.getY() < b.oy + t.sy) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- commissions

    /** The house's size: the commissioned size, or by its plan. */
    static String sizeOf(Build b) {
        if (isAux(b)) {
            Tpl t = TPL.get(b.template);
            int beds = t == null ? 1 : t.beds;
            return beds >= 3 ? "large" : beds == 2 ? "medium" : "small";
        }
        return b.size != null && !b.size.isEmpty() ? b.size : Houses.sizeOfTemplate(b.template);
    }

    /** The house's bounds (with its foundation), or null if its plan can't be read. */
    static net.minecraft.world.level.levelgen.structure.BoundingBox box(ServerLevel level, Build b) {
        Tpl t = tpl(level, b.template);
        if (t == null) {
            return null;
        }
        return new net.minecraft.world.level.levelgen.structure.BoundingBox(b.ox, b.oy - 1, b.oz,
                b.ox + w(t, b.rot) - 1, b.oy + t.sy - 1, b.oz + d(t, b.rot) - 1);
    }

    /** Where its beds are (head halves). */
    static List<BlockPos> bedsOf(ServerLevel level, Build b) {
        List<BlockPos> beds = new ArrayList<>();
        Tpl t = tpl(level, b.template);
        if (t != null) {
            for (int i = 0; i < t.pos.size(); i++) {
                BlockState s = t.states.get(i);
                if (s.getBlock() instanceof BedBlock && s.getValue(BedBlock.PART) == BedPart.HEAD) {
                    beds.add(rot(t.pos.get(i), b.rot, t.sx, t.sz).offset(b.ox, b.oy, b.oz));
                }
            }
        }
        return beds;
    }

    static int price(String size) {
        LifeSettings s = LifeSettings.get();
        return switch (size) {
            case "large" -> s.priceLarge;
            case "medium" -> s.priceMedium;
            default -> s.priceSmall;
        };
    }

    private static String sizeOf(String arg) {
        String a = arg == null ? "" : arg.toLowerCase(java.util.Locale.ROOT);
        return a.contains("large") || a.contains("big") ? "large" : a.contains("medium") ? "medium" : "small";
    }

    /** [COMMISSION:size] from the elder. Null, or: cannot, not_elder. */
    static String commission(Mob mob, ServerPlayer p, String arg) {
        if (!LifeSettings.get().commissions || !(mob.level() instanceof ServerLevel level)) {
            return "cannot";
        }
        if (Elder.elderOf(mob) == null) {
            return "not_elder";
        }
        Commission c = LifeState.data.commissions.get(p.getUUID().toString());
        if (c != null && c.paid >= c.price && c.house == null) {
            giveStake(mob, p, c.size, null);
            return null;
        }
        if ((arg == null || arg.isBlank()) && Houses.regive(mob, p)) {
            return null; // the Standing reward's stake, again
        }
        if (arg != null && arg.toLowerCase(java.util.Locale.ROOT).matches(".*(cancel|drop|call.?off|never ?mind|nevermind|none).*")) {
            if (c != null && c.paid < c.price) {
                LifeState.data.commissions.remove(c.player);
                for (int n = c.paid; n > 0; n -= 64) {
                    BehaviorUtils.throwItem(mob, new ItemStack(Items.EMERALD, Math.min(64, n)), p.position());
                }
                LifeState.save();
                p.sendSystemMessage(Msg.of("Your house order is called off" + (c.paid > 0 ? "; "
                        + Msg.g(c.paid + " emeralds") + " returned." : ".")));
            }
            return null;
        }
        String size = (arg == null || arg.isBlank()) && c != null ? c.size : sizeOf(arg);
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell == null) {
            bell = mob.blockPosition();
        }
        if (c == null && Crimes.villageRegard(level, bell, p) < LifeSettings.get().houseStanding) {
            return "low_standing"; // a new order; changing one already placed is fine
        }
        int paid = c == null ? 0 : c.paid;
        c = new Commission();
        c.player = p.getUUID().toString();
        c.size = size;
        c.price = price(size);
        c.paid = paid;
        c.elder = mob.getName().getString();
        c.place = Standing.placeName(level, bell);
        c.bx = bell.getX();
        c.by = bell.getY();
        c.bz = bell.getZ();
        LifeState.data.commissions.put(c.player, c);
        LifeState.save();
        p.sendSystemMessage(Msg.of("Commission: a " + size + " house for " + Msg.g(c.price + " emeralds")
                + (paid > 0 ? " (" + paid + " already paid)" : "") + ". " + Msg.hint("Pay " + c.elder
                + " by sneaking and handing over emeralds.")));
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} commissioned a {} house from {}", p.getName().getString(), size, c.elder);
        if (c.paid >= c.price) {
            giveStake(mob, p, c.size, null);
        }
        return null;
    }

    /** @param gift the Standing reward's key, or null for a paid commission */
    static void giveStake(Mob elder, ServerPlayer p, String size, String gift) {
        BehaviorUtils.throwItem(elder, stakeItem(size, p.getUUID(), gift, false), p.position());
    }

    /**
     * A builder's stake for a house of this size. Owned by one player (a paid commission, or the Standing reward), or
     * bought from the elder's trades: then it's for whoever's paid order it matches.
     */
    static ItemStack stakeItem(String size, UUID owner, String gift, boolean bought) {
        ItemStack s = new ItemStack(ModItems.BUILDERS_STAKE.get());
        String title = "Builder's Stake (" + Character.toUpperCase(size.charAt(0)) + size.substring(1) + " House)";
        s.set(DataComponents.CUSTOM_NAME, Component.literal(title).setStyle(Style.EMPTY.withItalic(false)
                .withColor(ChatFormatting.GOLD)));
        s.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Right-click the ground where you want it.").withStyle(ChatFormatting.GRAY),
                Component.literal("The house is centered there; its door faces you.").withStyle(ChatFormatting.GRAY))));
        s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        CustomData.update(DataComponents.CUSTOM_DATA, s, t -> {
            t.putString(STAKE, size);
            if (owner != null) {
                t.putUUID(STAKE + "_owner", owner);
            }
            if (gift != null) {
                t.putString(STAKE + "_gift", gift);
            }
            if (bought) {
                t.putBoolean(STAKE + "_bought", true);
            }
        });
        return s;
    }

    /** House sizes the builders have plans for in this village's style (large only where real large plans exist). */
    static List<String> stakeSizes(ServerLevel level, BlockPos bell) {
        String style = style(level, bell), folder = folder(level, bell);
        List<String> out = new ArrayList<>();
        for (String size : List.of("small", "medium")) {
            String id = pick(level, folder, style, size, true);
            if (id != null && tpl(level, id) != null) {
                out.add(size);
            }
        }
        boolean large = style.equals("plains") && (folder == null || folder.startsWith("minecraft:"));
        for (String id : templates(level, folder, style, "large")) {
            large |= tpl(level, id) != null;
        }
        if (large) {
            out.add("large");
        }
        return out;
    }

    /**
     * The elder's trades: a builder's stake for each house size the village can build, for whoever opens them with
     * standing enough (houseStanding) and no house order already open. Put back each time the trades are opened.
     */
    static void offerStakes(ServerLevel level, Villager elder, ServerPlayer p) {
        var offers = elder.getOffers();
        offers.removeIf(o -> isStake(o.getResult()));
        BlockPos near = Crimes.bell(level, elder.blockPosition(), 64);
        if (!LifeSettings.get().commissions || near == null
                || LifeState.data.commissions.containsKey(p.getUUID().toString())) {
            return;
        }
        BlockPos bell = Crimes.main(level, near);
        if (Crimes.villageRegard(level, bell, p) < LifeSettings.get().houseStanding) {
            return;
        }
        for (String size : stakeSizes(level, bell)) {
            int price = price(size);
            offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, Math.min(64, price)),
                    price > 64 ? java.util.Optional.of(new ItemCost(Items.EMERALD, Math.min(64, price - 64)))
                            : java.util.Optional.empty(),
                    stakeItem(size, null, null, true), 0, 1, 10, 0.05f));
        }
    }

    /** A stake bought from the elder's trades: the house order goes on record, paid in full. One order at a time. */
    static void onTrade(net.neoforged.neoforge.event.entity.player.TradeWithVillagerEvent e) {
        ItemStack got = e.getMerchantOffer().getResult();
        if (!isStake(got) || !(e.getEntity() instanceof ServerPlayer p) || !(e.getAbstractVillager() instanceof Villager elder)
                || !(elder.level() instanceof ServerLevel level)) {
            return;
        }
        CustomData cd = got.get(DataComponents.CUSTOM_DATA);
        if (cd == null || !cd.copyTag().getBoolean(STAKE + "_bought")) {
            return;
        }
        String size = cd.copyTag().getString(STAKE);
        BlockPos near = Crimes.bell(level, elder.blockPosition(), 64);
        BlockPos bell = near == null ? elder.blockPosition() : Crimes.main(level, near);
        Commission c = new Commission();
        c.player = p.getUUID().toString();
        c.size = size;
        c.price = price(size);
        c.paid = c.price;
        c.elder = elder.getName().getString();
        c.place = Standing.placeName(level, bell);
        c.bx = bell.getX();
        c.by = bell.getY();
        c.bz = bell.getZ();
        LifeState.data.commissions.put(c.player, c);
        LifeState.save();
        // the other sizes are off for now: one house order at a time (the screen may still show them)
        for (MerchantOffer o : elder.getOffers()) {
            if (isStake(o.getResult())) {
                o.setToOutOfStock();
            }
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} bought a {} house stake from {}", p.getName().getString(), size, c.elder);
        p.sendSystemMessage(Msg.of("A " + size + " house, paid for. " + Msg.hint("Right-click the ground with the stake"
                + " where you want it, here in " + c.place + "'s lands.")));
    }

    /** Paying the elder for a commission (sneak + emeralds). True when taken. */
    static boolean pay(Mob mob, ServerPlayer p, ItemStack held) {
        Commission c = LifeState.data.commissions.get(p.getUUID().toString());
        if (c == null || c.paid >= c.price || !held.is(Items.EMERALD) || Elder.elderOf(mob) == null
                || mob.blockPosition().distSqr(new BlockPos(c.bx, c.by, c.bz)) > 96 * 96) {
            return false;
        }
        int use = Math.min(held.getCount(), c.price - c.paid);
        held.shrink(use);
        c.paid += use;
        if (mob.level() instanceof ServerLevel sl) {
            Treasury.addNear(sl, mob.blockPosition(), use, "paid toward a commission", false);
        }
        mob.playSound(SoundEvents.VILLAGER_YES, 1f, 0.9f);
        if (c.paid >= c.price && c.house != null) {
            Houses.complete(mob, p, c);
        } else if (c.paid >= c.price) {
            giveStake(mob, p, c.size, null);
            VillagesRebuiltApi.fire(mob, p, "commission_paid", c.size + " house");
        } else {
            VillagesRebuiltApi.fire(mob, p, "commission_part", String.valueOf(c.price - c.paid));
        }
        LifeState.save();
        return true;
    }

    // ---------------------------------------------------------------- setting a builder's stake

    /** Who a stake in hand is for: a commissioned or gifted house, or an Advisor's requested building. */
    private record StakeCtx(boolean plan, BlockPos bell, String style, String size, String place, List<String> plans,
            Commission c, String gift, Houses.Reward reward, Wish w, String vk) {
    }

    /** A spot found for the stake: plan, rotation and origin. */
    private record Staked(String id, Tpl t, int r, int ox, int oy, int oz) {
    }

    /** A spot found and shown, waiting for the player to confirm it (right-click the air) in that hotbar slot. */
    private record StakeLock(String dim, Staked spot, BlockPos at, int slot) {
    }

    private static final Map<UUID, StakeLock> STAKE_LOCK = new HashMap<>();
    /** Sneak + scroll turns: quarter turns from the door facing the player. */
    private static final Map<UUID, Integer> STAKE_TURN = new HashMap<>();
    /** The house plan the builders picked for a commission stake ("size|bell|id"), so the preview holds still. */
    private static final Map<UUID, String> STAKE_PICK = new HashMap<>();

    static boolean isStake(ItemStack s) {
        CustomData cd = s.get(DataComponents.CUSTOM_DATA);
        if (cd == null) {
            return false;
        }
        CompoundTag t = cd.copyTag();
        return t.contains(STAKE) || t.contains(PLAN);
    }

    static void stakeInit() {
        io.github.highverve.villagesrebuilt.ui.Net.on("stakescroll",
                (p, choice, text, t) -> stakeTurn(p, "-1".equals(choice) ? -1 : 1));
    }

    /** What the stake in hand is for, or null (told why, unless quiet). */
    private static StakeCtx stakeCtx(ServerLevel level, ServerPlayer p, ItemStack held, boolean quiet) {
        CustomData cd = held.get(DataComponents.CUSTOM_DATA);
        if (cd == null) {
            return null;
        }
        CompoundTag tag = cd.copyTag();
        if (tag.contains(PLAN)) {
            String vk = tag.getString(PLAN);
            Wish w = LifeState.data.wishes.get(vk);
            if (w == null || !w.id.equals(tag.getString(PLAN + "_id")) || !p.getUUID().toString().equals(w.by)) {
                if (!quiet) {
                    p.displayClientMessage(Component.literal("The village has already seen to that building; the stake crumbles.")
                            .withStyle(ChatFormatting.GRAY), true);
                    held.shrink(1);
                }
                return null;
            }
            String dim = level.dimension().location().toString();
            if (!vk.startsWith(dim + "|")) {
                return null;
            }
            String[] c = vk.substring(dim.length() + 1).split(",");
            BlockPos bell = new BlockPos(Integer.parseInt(c[0]), Integer.parseInt(c[1]), Integer.parseInt(c[2]));
            return new StakeCtx(true, bell, styleOf(level, bell), "", Standing.placeName(level, bell), List.of(w.id), null,
                    "", null, w, vk);
        }
        if (!tag.contains(STAKE)) {
            return null;
        }
        String gift = tag.getString(STAKE + "_gift");
        Commission c = gift.isEmpty() ? LifeState.data.commissions.get(p.getUUID().toString()) : null;
        Houses.Reward reward = gift.isEmpty() ? null : Houses.useReward(gift);
        boolean mine = tag.hasUUID(STAKE + "_owner") && tag.getUUID(STAKE + "_owner").equals(p.getUUID())
                || tag.getBoolean(STAKE + "_bought"); // bought from the elder: whoever's paid order it matches
        if (!mine || (gift.isEmpty() ? c == null || c.paid < c.price || c.house != null : reward == null)) {
            if (!quiet) {
                p.displayClientMessage(Component.literal("This stake isn't yours to set.").withStyle(ChatFormatting.RED), true);
            }
            return null;
        }
        String size = c != null ? c.size : reward.size, place = c != null ? c.place : reward.place;
        BlockPos bell = c != null ? new BlockPos(c.bx, c.by, c.bz) : new BlockPos(reward.bx, reward.by, reward.bz);
        if (!size.equals(tag.getString(STAKE))
                || !gift.isEmpty() && !gift.contains("|" + level.dimension().location() + "|")) {
            if (!quiet) {
                p.displayClientMessage(Component.literal("That's too far from " + place + " for its builders.")
                        .withStyle(ChatFormatting.RED), true);
            }
            return null;
        }
        String style = style(level, bell);
        String folder = folder(level, bell);
        String pickKey = size + "|" + bell.asLong() + "|";
        String cached = STAKE_PICK.get(p.getUUID());
        String id = cached != null && cached.startsWith(pickKey) ? cached.substring(pickKey.length()) : null;
        if (id == null || tpl(level, id) == null) {
            id = pick(level, folder, style, size, false);
            if (id == null || tpl(level, id) == null) {
                if (!quiet) {
                    p.displayClientMessage(Component.literal("The builders can't find plans for that house.")
                            .withStyle(ChatFormatting.RED), true);
                }
                return null;
            }
            STAKE_PICK.put(p.getUUID(), pickKey + id);
        }
        // the plan the builders like first; then the other plans of that size
        List<String> plans = new ArrayList<>();
        plans.add(id);
        if (!size.equals("large")) {
            for (String other : templates(level, folder, style, size)) {
                if (!plans.contains(other)) {
                    plans.add(other);
                }
            }
        }
        return new StakeCtx(false, bell, style, size, place, plans, c, gift, reward, null, "");
    }

    /** Can the village's builders reach this spot? Null if so, else why not. */
    private static String stakeReach(ServerLevel level, StakeCtx x, BlockPos at) {
        if (!x.plan()) {
            return at.distSqr(x.bell()) > 128 * 128 ? "That's too far from " + x.place() + " for its builders." : null;
        }
        Settlements.Settlement st = Settlements.wall(level, x.bell());
        double far = Math.hypot(at.getX() - x.bell().getX(), at.getZ() - x.bell().getZ());
        if (far > (st != null ? st.radius : 96) || st != null && st.wallR > 0 && !inWall(st, x.bell(), at.getX(), at.getZ(), 4)) {
            return st != null && st.wallR > 0 ? "That's outside the palisade." : "That's too far from the village for its builders.";
        }
        return null;
    }

    /** The rotation the player wants for this plan at this spot: door toward them, turned by sneak + scroll. */
    private static int stakeRot(ServerPlayer p, Tpl t, BlockPos at) {
        return Math.floorMod(pickRot(t, p.getX() - (at.getX() + 0.5), p.getZ() - (at.getZ() + 0.5))
                + STAKE_TURN.getOrDefault(p.getUUID(), 0), 4);
    }

    /**
     * Looks around {@code at} for ground that works: the first plan with the wanted rotation, nearest first; then the
     * other plans; then (only if nothing else fits) the door facing another way. A Staked, or the reason as a String.
     */
    private static Object stakeSearch(ServerLevel level, ServerPlayer p, StakeCtx x, BlockPos at, String firstPlan,
            int forcedRot) {
        List<String> plans = new ArrayList<>(x.plans());
        if (firstPlan != null && plans.remove(firstPlan)) {
            plans.add(0, firstPlan);
        }
        String dim = level.dimension().location().toString();
        int[][] offsets = searchOffsets(x.plan() ? 8 : 10);
        Site first = null;
        int tries = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (String plan : plans) {
                Tpl pt = tpl(level, plan);
                if (pt == null) {
                    continue;
                }
                int want = forcedRot >= 0 && plan.equals(plans.get(0)) ? forcedRot : stakeRot(p, pt, at);
                for (int[] off : offsets) {
                    for (int rr = 0; rr < 4; rr++) {
                        if ((rr == want) != (pass == 0) || ++tries > 1500) {
                            continue;
                        }
                        int cx = at.getX() + off[0], cz = at.getZ() + off[1];
                        int tox = cx - w(pt, rr) / 2, toz = cz - d(pt, rr) / 2;
                        Site ts = site(level, pt, rr, tox, toz, false);
                        if (first == null) {
                            first = ts;
                        }
                        if (ts.why() == null && (!x.plan() || !nearBuild(level, dim, tox, toz, w(pt, rr), d(pt, rr)))) {
                            return new Staked(plan, pt, rr, tox, ts.oy(), toz);
                        }
                    }
                }
            }
        }
        return "Can't build around here: " + (first == null || first.why() == null ? "too close to other buildings" : first.why())
                + ". Try more open, level ground.";
    }

    /** Right-clicking the ground with a stake: find a spot near there and hold it for the player to confirm. */
    static void onUseStake(PlayerInteractEvent.RightClickBlock e) {
        if (!isStake(e.getItemStack())) {
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (!(e.getEntity() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)
                || e.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        stakeUse(level, p, e.getItemStack(), e.getPos());
    }

    /**
     * A right-click with a stake, on a block in reach or at the air: sneaking cancels a spot held; clicking on (or near)
     * the spot held, or at nothing, confirms it; clicking anywhere else, near or far, looks for a spot there.
     */
    private static void stakeUse(ServerLevel level, ServerPlayer p, ItemStack held, BlockPos clicked) {
        StakeLock lk = STAKE_LOCK.get(p.getUUID());
        if (lk != null && !lk.dim().equals(level.dimension().location().toString())) {
            STAKE_LOCK.remove(p.getUUID());
            lk = null;
        }
        if (p.isShiftKeyDown()) {
            stakeCancel(p, "Stake put away; nothing was set.");
            return;
        }
        BlockPos at = clicked != null ? clicked : aimed(level, p);
        if (lk != null) {
            Staked sp = lk.spot();
            int w = w(sp.t(), sp.r()), d = d(sp.t(), sp.r());
            if (at == null || at.getX() >= sp.ox() - 1 && at.getX() <= sp.ox() + w && at.getZ() >= sp.oz() - 1
                    && at.getZ() <= sp.oz() + d) {
                stakeConfirm(level, p, held, lk);
                return;
            }
        }
        if (at == null) {
            p.displayClientMessage(Msg.of("Look at the ground where it should go and right-click. ~~Sneak + scroll to turn it.~~"), true);
            return;
        }
        stakeFind(level, p, held, at);
    }

    /** The block the player is looking at, up to 24 blocks off (the ground under grass and snow), or null. */
    private static BlockPos aimed(ServerLevel level, ServerPlayer p) {
        net.minecraft.world.phys.HitResult hr = p.pick(24.0, 0f, false);
        if (!(hr instanceof net.minecraft.world.phys.BlockHitResult bh) || hr.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK) {
            return null;
        }
        BlockPos at = bh.getBlockPos();
        return level.getBlockState(at).canBeReplaced() ? at.below() : at;
    }

    /** Looks for a spot around {@code at} and holds it for the player to confirm. */
    private static void stakeFind(ServerLevel level, ServerPlayer p, ItemStack held, BlockPos at) {
        StakeCtx x = stakeCtx(level, p, held, false);
        if (x == null) {
            return;
        }
        String far = stakeReach(level, x, at);
        if (far != null) {
            p.displayClientMessage(Component.literal(far).withStyle(ChatFormatting.RED), true);
            return;
        }
        Object found = stakeSearch(level, p, x, at, null, -1);
        if (!(found instanceof Staked sp)) {
            STAKE_LOCK.remove(p.getUUID());
            p.displayClientMessage(Component.literal((String) found).withStyle(ChatFormatting.RED), true);
            return;
        }
        STAKE_LOCK.put(p.getUUID(), new StakeLock(level.dimension().location().toString(), sp, at, p.getInventory().selected));
        level.playSound(null, at, SoundEvents.WOOD_HIT, SoundSource.BLOCKS, 0.7f, 1.2f);
        p.displayClientMessage(Msg.of("Found a spot: the door faces " + Msg.g(doorFacing(sp.t(), sp.r()).getName())
                + ". ~~Right-click it again to confirm; sneak + right-click or switch items to cancel.~~"), true);
    }

    /** Right-clicking the air with a stake: confirms the spot found (or, sneaking, cancels it). */
    static void onUseStakeAir(PlayerInteractEvent.RightClickItem e) {
        if (!isStake(e.getItemStack())) {
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (!(e.getEntity() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)
                || e.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        stakeUse(level, p, e.getItemStack(), null);
    }

    /** Sets the stake at the spot held, if it still fits. */
    private static void stakeConfirm(ServerLevel level, ServerPlayer p, ItemStack held, StakeLock lk) {
        StakeCtx x = stakeCtx(level, p, held, false);
        if (x == null) {
            STAKE_LOCK.remove(p.getUUID());
            return;
        }
        Staked sp = lk.spot();
        Site s = site(level, sp.t(), sp.r(), sp.ox(), sp.oz(), false);
        String why = stakeReach(level, x, lk.at());
        if (why == null && s.why() != null) {
            why = "Something's in the way now: " + s.why() + ". Right-click the ground to look again.";
        }
        if (why != null) {
            STAKE_LOCK.remove(p.getUUID());
            p.displayClientMessage(Component.literal(why).withStyle(ChatFormatting.RED), true);
            return;
        }
        STAKE_LOCK.remove(p.getUUID());
        STAKE_TURN.remove(p.getUUID());
        STAKE_PICK.remove(p.getUUID());
        BlockPos at = new BlockPos(sp.ox(), s.oy(), sp.oz());
        if (x.plan()) {
            Build b = start(level, x.bell(), sp.id(), sp.t(), sp.r(), sp.ox(), s.oy(), sp.oz(), styleOf(level, x.bell()), "", "");
            b.role = x.w().role;
            LifeState.data.wishes.remove(x.vk());
            PlanNotices.staked(level, p, b);
            LifeState.save();
            held.shrink(1);
            level.playSound(null, at, SoundEvents.WOOD_PLACE, SoundSource.BLOCKS, 1f, 0.8f);
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} staked {} ({}) at {}", p.getName().getString(), x.w().what, sp.id(),
                    at.toShortString());
            p.sendSystemMessage(Msg.of("The stake is set. The villagers of " + Msg.g(x.place())
                    + " will build " + Msg.g(x.w().what) + " there."));
            return;
        }
        held.shrink(1);
        if (x.c() != null) {
            LifeState.data.commissions.remove(x.c().player);
        } else {
            Houses.rewardUsed(x.gift());
        }
        start(level, x.bell(), sp.id(), sp.t(), sp.r(), sp.ox(), s.oy(), sp.oz(), x.style(), p.getUUID().toString(), x.size());
        level.playSound(null, at, SoundEvents.WOOD_PLACE, SoundSource.BLOCKS, 1f, 0.8f);
        p.sendSystemMessage(Msg.of("The stake is set. The builders of " + Msg.g(x.place())
                + " will start on your house; it'll go up over the day."));
    }

    private static void stakeCancel(ServerPlayer p, String why) {
        if (STAKE_LOCK.remove(p.getUUID()) != null) {
            p.displayClientMessage(Component.literal(why).withStyle(ChatFormatting.GRAY), true);
        }
    }

    /** Sneak + scroll with a stake: turns the house a quarter turn (and, once a spot is held, looks again with it turned). */
    private static void stakeTurn(ServerPlayer p, int by) {
        if (!(p.level() instanceof ServerLevel level) || !isStake(p.getMainHandItem())) {
            return;
        }
        STAKE_TURN.put(p.getUUID(), Math.floorMod(STAKE_TURN.getOrDefault(p.getUUID(), 0) + by, 4));
        StakeLock lk = STAKE_LOCK.get(p.getUUID());
        if (lk == null) {
            Staked sp = stakePreview(level, p, p.getMainHandItem());
            if (sp != null) {
                p.displayClientMessage(Msg.of("The door faces " + Msg.g(doorFacing(sp.t(), sp.r()).getName())), true);
            }
            return;
        }
        StakeCtx x = stakeCtx(level, p, p.getMainHandItem(), true);
        if (x == null) {
            return;
        }
        int want = Math.floorMod(lk.spot().r() + by, 4);
        Object found = stakeSearch(level, p, x, lk.at(), lk.spot().id(), want);
        if (found instanceof Staked sp && sp.r() == want) {
            STAKE_LOCK.put(p.getUUID(), new StakeLock(lk.dim(), sp, lk.at(), lk.slot()));
            p.displayClientMessage(Msg.of("The door faces " + Msg.g(doorFacing(sp.t(), sp.r()).getName())
                    + ". ~~Right-click it to confirm.~~"), true);
        } else {
            p.displayClientMessage(Component.literal("It won't fit turned that way here.").withStyle(ChatFormatting.RED), true);
        }
    }

    /** Each tick: a held spot is dropped once the player switches to another hotbar slot or puts the stake away. */
    static void stakeTick(ServerPlayer p) {
        StakeLock lk = STAKE_LOCK.get(p.getUUID());
        if (lk != null && (p.getInventory().selected != lk.slot() || !isStake(p.getMainHandItem())
                || !p.level().dimension().location().toString().equals(lk.dim()))) {
            stakeCancel(p, "Stake put away; nothing was set.");
        }
    }

    /** Where the stake would put the house if the player clicked the block they're looking at (no checks). */
    private static Staked stakePreview(ServerLevel level, ServerPlayer p, ItemStack held) {
        net.minecraft.world.phys.HitResult hr = p.pick(24.0, 0f, false);
        if (!(hr instanceof net.minecraft.world.phys.BlockHitResult bh) || hr.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK) {
            return null;
        }
        StakeCtx x = stakeCtx(level, p, held, true);
        Tpl t = x == null ? null : tpl(level, x.plans().get(0));
        if (t == null) {
            return null;
        }
        BlockPos at = bh.getBlockPos();
        if (level.getBlockState(at).canBeReplaced()) {
            at = at.below();
        }
        int r = stakeRot(p, t, at);
        return new Staked(x.plans().get(0), t, r, at.getX() - w(t, r) / 2, at.getY(), at.getZ() - d(t, r) / 2);
    }

    /** Changes whenever the stake's outline would: a new block looked at, a turn, or a spot held. */
    static String stakeKey(ServerLevel level, ServerPlayer p, ItemStack held) {
        StakeLock lk = STAKE_LOCK.get(p.getUUID());
        Staked sp = lk != null ? lk.spot() : stakePreview(level, p, held);
        return sp == null ? "" : (lk != null ? "L" : "") + sp.id() + "|" + sp.r() + "|" + sp.ox() + "," + sp.oy() + "," + sp.oz();
    }

    /** The house's box where the stake would put it (gold), or where the spot found is held (green); the door side in blue. */
    static void stakeOutline(ServerLevel level, ServerPlayer p, ItemStack held, Outlines.Out out) {
        StakeLock lk = STAKE_LOCK.get(p.getUUID());
        Staked sp = lk != null ? lk.spot() : stakePreview(level, p, held);
        if (sp == null) {
            return;
        }
        int w = w(sp.t(), sp.r()), d = d(sp.t(), sp.r());
        int[] b = {sp.ox(), sp.oy(), sp.oz(), sp.ox() + w - 1, sp.oy() + sp.t().sy - 1, sp.oz() + d - 1};
        Auxiliary.frontRim(out, b, doorFacing(sp.t(), sp.r()));
        Auxiliary.edges(out, b[0], b[1], b[2], b[3], b[4], b[5], lk != null ? Outlines.HELD : Outlines.PLACE);
    }

    private static Direction doorFacing(Tpl t, int r) {
        int[] o = outward(t, r);
        return o[0] > 0 ? Direction.EAST : o[0] < 0 ? Direction.WEST : o[1] < 0 ? Direction.NORTH : Direction.SOUTH;
    }

    static void stakeClear() {
        STAKE_LOCK.clear();
        STAKE_TURN.clear();
        STAKE_PICK.clear();
    }

    /** Offsets around a point, nearest first, out to the given radius. */
    private static int[][] searchOffsets(int radius) {
        List<int[]> out = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz <= radius * radius) {
                    out.add(new int[] {dx, dz});
                }
            }
        }
        out.sort(Comparator.comparingInt(o -> o[0] * o[0] + o[1] * o[1]));
        return out.toArray(new int[0][]);
    }

    private static String dimOf(ServerLevel level, Commission c) {
        return level.dimension().location().toString(); // commissions are taken in the village's own dimension
    }

    // ---------------------------------------------------------------- for the AI and Jade

    static Build activeAt(ServerLevel level, BlockPos bell) {
        String dim = level.dimension().location().toString();
        for (Build b : all()) {
            if (!b.done && b.dim.equals(dim) && bell.distSqr(new BlockPos(b.bx, b.by, b.bz)) < 16) {
                return b;
            }
        }
        return null;
    }

    static int percent(ServerLevel level, Build b) {
        int total = Math.max(1, b.total > 0 ? b.total : steps(level, b).size());
        return Math.min(99, b.next * 100 / total);
    }

    static String jade(ServerLevel level, BlockPos bell) {
        if (!LifeSettings.get().houses) {
            return null;
        }
        Build b = activeAt(level, bell);
        if (b == null) {
            return null;
        }
        String whose = "a new house";
        if (!b.owner.isEmpty()) {
            ServerPlayer o = level.getServer().getPlayerList().getPlayer(UUID.fromString(b.owner));
            whose = (o != null ? o.getName().getString() + "'s" : "a commissioned") + " house";
        }
        return "Building: " + whose + " (" + percent(level, b) + "%)";
    }

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().houses || !(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Work> en : WORK.entrySet()) {
            if (mob.getUUID().equals(en.getValue().worker) || mob.getUUID().equals(en.getValue().helper)) {
                out.add("You're busy building a new house, block by block.");
            }
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell != null) {
            Build b = activeAt(level, bell);
            if (b != null) {
                out.add((b.owner.equals(p.getUUID().toString()) ? "The village is building " + p.getName().getString()
                        + "'s new house, which they paid for" : "The village is building a new house")
                        + " (" + percent(level, b) + "% done).");
            }
        }
        if (LifeSettings.get().commissions && Elder.elderOf(mob) != null) {
            String n = p.getName().getString();
            Commission c = LifeState.data.commissions.get(p.getUUID().toString());
            if (c == null && bell != null && Crimes.villageRegard(level, bell, p) < LifeSettings.get().houseStanding) {
                out.add("As elder, you take orders for new houses built by the village, but only from folk the village"
                        + " knows and trusts, and " + n + " isn't there yet: they'd need a better standing here first.");
            } else if (c == null || c.house != null) {
                LifeSettings s = LifeSettings.get();
                out.add("As elder, you take commissions for new houses built by the village: a small house for "
                        + s.priceSmall + " emeralds, a medium one for " + s.priceMedium + ", a large one for " + s.priceLarge
                        + ". When " + n + " asks for one and agrees on the size, take the order right away by adding"
                        + " [COMMISSION:small], [COMMISSION:medium] or [COMMISSION:large]: the order comes first, and they"
                        + " pay afterwards by handing you emeralds. Once it's fully paid you give them a builder's stake"
                        + " (it comes with the house; it isn't sold on its own) to set where they want the house, here in"
                        + " the village's lands; the village's builders raise it.");
            } else if (c.paid < c.price) {
                LifeSettings s = LifeSettings.get();
                String sizes = "A small house costs " + s.priceSmall + " emeralds, a medium one " + s.priceMedium
                        + ", a large one " + s.priceLarge + ". ";
                out.add(c.paid == 0
                        ? n + " has put in an order for a " + c.size + " house (" + c.price + " emeralds) but hasn't paid"
                                + " anything yet. It's only an order, not a debt: they're free to change or drop it. " + sizes
                                + "If they'd like a different size, add [COMMISSION:small], [COMMISSION:medium] or"
                                + " [COMMISSION:large]; if they want to call it off, [COMMISSION:cancel]. They pay by"
                                + " handing you emeralds."
                        : n + " has paid " + c.paid + " of the " + c.price + " emeralds for a " + c.size + " house; "
                                + (c.price - c.paid) + " more when they're ready (they hand them to you). " + sizes
                                + "To change the size, add [COMMISSION:size] (what they paid counts toward it); to call it"
                                + " off, [COMMISSION:cancel] (you give back what they paid).");
            } else {
                out.add(n + " paid for a " + c.size + " house; you gave them a builder's stake to set where they want it"
                        + " built. If they've lost it, add [COMMISSION] to give them another.");
            }
        }
        return String.join(" ", out);
    }
}
