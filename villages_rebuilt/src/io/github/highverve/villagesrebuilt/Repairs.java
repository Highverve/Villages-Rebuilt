package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.VanillaGameEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;

/**
 * Villages mend themselves. Blocks of the village (inside its generated bounds, never ones a player placed) that
 * explosions, endermen, fire or players destroy go into a repair queue; by day a villager (a mason if there is one)
 * walks over and puts each back, bottom up, one every few seconds. Damage a player caused gets billed once it's
 * fixed: 1 emerald per 5 blocks of the village's buildings, paths and farms, 5 at the least. Unpaid, it becomes a fine.
 */
final class Repairs {
    static final class Rep {
        String dim, state, culprit = "";
        int bx, by, bz, x, y, z;
        long day;
        boolean billable;
    }

    static final class Bill {
        String dim, player, place;
        int bx, by, bz, blocks, amount;
        long sentAt = -1;
        boolean sent;
    }

    /** After the last repair in a village, the worker picks up the blocks left lying around. */
    private static final class Tidy {
        UUID worker;
        String dim;
        int x0, y0, z0, x1, y1, z1;
        long until, nextAt;
    }

    private static final Map<String, Tidy> TIDY = new HashMap<>();

    private static final class Work {
        UUID worker;
        Rep target;
        long start, nextAt;
    }

    private static final Map<String, Work> WORK = new HashMap<>();

    /** Is this villager on a repair crew right now? */
    static boolean mending(UUID id) {
        for (Work w : WORK.values()) {
            if (id.equals(w.worker) && w.target != null) {
                return true;
            }
        }
        return false;
    }

    private static final class Watch {
        /** culprit: the arsonist's UUID, or null for a fire no one's to blame for. */
        String dim, culprit;
        Map<BlockPos, BlockState> states = new HashMap<>();
        long until;
        /** Where the fire was (the middle of what's watched). */
        BlockPos at;
    }

    /** Chunks a fire was seen in that aren't any village's (chunk key to game time), so a forest fire costs little. */
    private static final Map<Long, Long> NOT_VILLAGE = new HashMap<>();

    private static final List<Watch> FIRES = new ArrayList<>();

    private Repairs() {
    }

    static void clear() {
        WORK.clear();
        TIDY.clear();
        FIRES.clear();
        NOT_VILLAGE.clear();
    }

    private static List<Rep> all() {
        return LifeState.data.repairs;
    }

    static String key(ServerLevel level, BlockPos p) {
        return level.dimension().location() + "|" + p.getX() + "|" + p.getY() + "|" + p.getZ();
    }

    /** Blocks waiting to be mended in this village. */
    static int pending(ServerLevel level, BlockPos bell) {
        String vk = level.dimension().location() + "|" + bell.getX() + "," + bell.getY() + "," + bell.getZ();
        int n = 0;
        for (Rep r : all()) {
            if (vkey(r).equals(vk)) {
                n++;
            }
        }
        return n;
    }

    private static String vkey(Rep r) {
        return r.dim + "|" + r.bx + "," + r.by + "," + r.bz;
    }

    // ---------------------------------------------------------------- what belongs to the village

    /** Inside a village's generated bounds (houses, streets, fields and the ground between). */
    static boolean inVillage(ServerLevel level, BlockPos pos) {
        if (Settlements.at(level, pos) != null) {
            return true;
        }
        var reg = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        for (Structure s : level.structureManager().getAllStructuresAt(pos).keySet()) {
            if (reg.wrapAsHolder(s).is(StructureTags.VILLAGE) && level.structureManager().getStructureAt(pos, s).isValid()) {
                return true;
            }
        }
        return false;
    }

    /** Part of a village building, street or farm (what a player gets billed for). */
    static boolean villagePiece(ServerLevel level, BlockPos pos) {
        return level.structureManager().getStructureWithPieceAt(pos, StructureTags.VILLAGE).isValid()
                || Builds.inside(level, pos) || Signs.is(level, pos);
    }

    /** A block a player put there (in a village), or a crop they planted. */
    static boolean byPlayer(ServerLevel level, BlockPos pos) {
        return playerPlaced(level, pos);
    }

    private static boolean playerPlaced(ServerLevel level, BlockPos pos) {
        String k = key(level, pos);
        return LifeState.data.playerPlaced.contains(k) || LifeState.data.placedBlocks.contains(k)
                || LifeState.data.plantedCrops.contains(k);
    }

    private static boolean worthMending(BlockState s) {
        return !s.isAir() && s.getFluidState().isEmpty() && !s.is(BlockTags.REPLACEABLE) && !s.is(BlockTags.CROPS)
                && !s.is(BlockTags.FIRE) && !s.is(Blocks.TNT) && !s.is(Blocks.SNOW) && s.getBlock().defaultDestroyTime() >= 0
                && !plant(s);
    }

    /** Grass, flowers, vines, saplings, leaves and the like (modded ones too): nature, not the village's. */
    private static boolean plant(BlockState s) {
        var b = s.getBlock();
        if (s.is(BlockTags.FLOWERS) || s.is(BlockTags.SAPLINGS) || s.is(BlockTags.LEAVES) || s.is(BlockTags.SMALL_FLOWERS)
                || b instanceof net.minecraft.world.level.block.BushBlock || b instanceof net.minecraft.world.level.block.VineBlock
                || b instanceof net.minecraft.world.level.block.MultifaceBlock
                || b instanceof net.minecraft.world.level.block.GrowingPlantBlock
                || b instanceof net.minecraft.world.level.block.BonemealableBlock && !s.isCollisionShapeFullBlock(
                        net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                        && !(b instanceof net.minecraft.world.level.block.StemBlock)) {
            return true;
        }
        // anything else that breaks instantly, has nothing to stand on and gives no light (modded plants)
        return b.defaultDestroyTime() == 0 && s.getLightEmission() == 0
                && s.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
    }

    /** What the player owes on a sent repair bill near here (0 if none). */
    static int owed(ServerLevel level, BlockPos near, Player p) {
        Bill b = billFor(level, near, p);
        return b == null ? 0 : b.amount;
    }

    /** Community service: takes up to n emeralds off the bill. Returns what's still owed. */
    static int workOff(ServerLevel level, BlockPos near, Player p, int n) {
        Bill b = billFor(level, near, p);
        if (b == null) {
            return 0;
        }
        b.amount -= n;
        if (b.amount <= 0) {
            LifeState.data.bills.values().remove(b);
            LifeState.save();
            return 0;
        }
        LifeState.save();
        return b.amount;
    }

    // ---------------------------------------------------------------- recording damage

    /** Puts this block on the repair crew's list (no one's to blame): a hole filled in, a step put back. */
    static void fill(ServerLevel level, BlockPos pos, BlockState state) {
        record(level, pos, state, null);
    }

    private static void record(ServerLevel level, BlockPos pos, BlockState state, Player culprit) {
        if (!LifeSettings.get().repairs || !worthMending(state) || playerPlaced(level, pos) || !inVillage(level, pos)) {
            return;
        }
        String dim = level.dimension().location().toString();
        for (Rep r : all()) {
            if (r.x == pos.getX() && r.y == pos.getY() && r.z == pos.getZ() && r.dim.equals(dim)) {
                return; // already queued (keep the original)
            }
        }
        if (all().size() > 6000) {
            return;
        }
        BlockPos bell = Crimes.bell(level, pos, 96);
        if (bell == null) {
            for (Rep r : all()) { // the bell itself may be gone: join the nearest repair group
                if (r.dim.equals(dim) && pos.distSqr(new BlockPos(r.bx, r.by, r.bz)) < 96 * 96) {
                    bell = new BlockPos(r.bx, r.by, r.bz);
                    break;
                }
            }
        }
        if (bell == null) {
            bell = pos;
        }
        Rep r = new Rep();
        r.dim = dim;
        r.state = NbtUtils.writeBlockState(state).toString();
        r.bx = bell.getX();
        r.by = bell.getY();
        r.bz = bell.getZ();
        r.x = pos.getX();
        r.y = pos.getY();
        r.z = pos.getZ();
        r.day = level.getDayTime() / 24000L;
        if (culprit != null && !Crimes.exempt(culprit) && LifeSettings.get().repairBills) {
            r.culprit = culprit.getUUID().toString();
            r.billable = villagePiece(level, pos);
            if (r.billable) {
                String bk = r.culprit + "|" + vkey(r);
                Bill b = LifeState.data.bills.computeIfAbsent(bk, k -> {
                    Bill n = new Bill();
                    n.dim = dim;
                    n.player = culprit.getUUID().toString();
                    n.bx = r.bx;
                    n.by = r.by;
                    n.bz = r.bz;
                    n.place = Standing.placeName(level, new BlockPos(r.bx, r.by, r.bz));
                    return n;
                });
                b.blocks++;
            }
        }
        all().add(r);
        LifeState.save();
    }

    static void onExplode(ExplosionEvent.Detonate e) {
        if (!(e.getLevel() instanceof ServerLevel level) || !LifeSettings.get().repairs) {
            return;
        }
        Player culprit = e.getExplosion().getIndirectSourceEntity() instanceof Player p ? p : null;
        for (BlockPos pos : e.getAffectedBlocks()) {
            BlockState s = level.getBlockState(pos);
            record(level, pos, s, culprit);
            other(level, pos, s, culprit);
        }
    }

    /** Doors and beds come in two halves: if one goes, the other does too. */
    private static void other(ServerLevel level, BlockPos pos, BlockState s, Player culprit) {
        if (s.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
            BlockPos o = s.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER ? pos.above() : pos.below();
            record(level, o, level.getBlockState(o), culprit);
        } else if (s.getBlock() instanceof BedBlock) {
            Direction f = s.getValue(BedBlock.FACING);
            BlockPos o = s.getValue(BedBlock.PART) == BedPart.FOOT ? pos.relative(f) : pos.relative(f.getOpposite());
            record(level, o, level.getBlockState(o), culprit);
        }
    }

    static void onBreak(BlockEvent.BreakEvent e) {
        if (e.isCanceled() || !(e.getLevel() instanceof ServerLevel level) || e.getPlayer() == null) {
            return;
        }
        if (LifeState.data.playerPlaced.remove(key(level, e.getPos()))) {
            LifeState.save();
            return; // theirs
        }
        if (e.getPlayer().isCreative()) {
            return;
        }
        UUID me = e.getPlayer().getUUID();
        if (Houses.ownHouse(level, e.getPos(), me) || Houses.ownHouse(level, e.getPos(), me, 16, 6)
                && !villagePiece(level, e.getPos())) {
            return; // their own house and yard (not the village's streets or buildings): no repair, no bill
        }
        record(level, e.getPos(), e.getState(), e.getPlayer());
        other(level, e.getPos(), e.getState(), e.getPlayer());
    }

    /** Anything a player places in a village is theirs (and fixes a hole, if there was one). */
    static void onPlace(BlockEvent.EntityPlaceEvent e) {
        if (e.isCanceled() || !(e.getEntity() instanceof Player) || !(e.getLevel() instanceof ServerLevel level)
                || !LifeSettings.get().repairs || !inVillage(level, e.getPos())) {
            return;
        }
        String dim = level.dimension().location().toString();
        BlockPos pos = e.getPos();
        all().removeIf(r -> r.x == pos.getX() && r.y == pos.getY() && r.z == pos.getZ() && r.dim.equals(dim));
        if (LifeState.data.playerPlaced.size() < 50000) {
            LifeState.data.playerPlaced.add(key(level, pos));
        }
        LifeState.save();
    }

    /** Endermen carrying off blocks. */
    static void onGameEvent(VanillaGameEvent e) {
        if (!(e.getLevel() instanceof ServerLevel level) || !(e.getCause() instanceof EnderMan)
                || !e.getVanillaEvent().equals(GameEvent.BLOCK_DESTROY) || e.getContext().affectedState() == null) {
            return;
        }
        record(level, BlockPos.containing(e.getEventPosition()), e.getContext().affectedState(), null);
    }

    /**
     * Any fire in a village (lightning, lava, a spreading blaze, a creative player's, one nobody saw lit): what could
     * burn round it is watched, and whatever it takes goes on the repair list, no one billed. A fire already watched
     * just keeps its watch going longer.
     */
    static void onNeighbor(BlockEvent.NeighborNotifyEvent e) {
        if (!e.getState().is(BlockTags.FIRE) || !(e.getLevel() instanceof ServerLevel level)) {
            return;
        }
        BlockPos pos = e.getPos();
        String dim = level.dimension().location().toString();
        long now = level.getGameTime();
        for (Watch w : FIRES) {
            if (w.dim.equals(dim) && w.at != null && Math.abs(pos.getX() - w.at.getX()) <= 5
                    && Math.abs(pos.getZ() - w.at.getZ()) <= 5 && Math.abs(pos.getY() - w.at.getY()) <= 3) {
                w.until = Math.max(w.until, now + 3600);
                Fires.seen(level, pos);
                return;
            }
        }
        long ck = net.minecraft.world.level.ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4);
        Long seen = NOT_VILLAGE.get(ck);
        if (seen != null && now - seen < 1200) {
            return;
        }
        if (!inVillage(level, pos)) {
            if (NOT_VILLAGE.size() > 4096) {
                NOT_VILLAGE.clear();
            }
            NOT_VILLAGE.put(ck, now);
            return;
        }
        Fires.seen(level, pos); // the villagers notice it
        watchFire(level, pos, null);
    }

    /**
     * A fire: remember what could burn nearby, and queue whatever it takes (on the arsonist's bill, when there's one
     * to blame).
     */
    static void watchFire(ServerLevel level, BlockPos at, Player culprit) {
        if (!LifeSettings.get().repairs) {
            return;
        }
        Watch w = new Watch();
        w.dim = level.dimension().location().toString();
        w.culprit = culprit == null ? null : culprit.getUUID().toString();
        w.until = level.getGameTime() + 3600;
        w.at = at.immutable();
        for (BlockPos q : BlockPos.betweenClosed(at.offset(-8, -3, -8), at.offset(8, 6, 8))) {
            BlockState s = level.getBlockState(q);
            if (worthMending(s) && s.isFlammable(level, q, Direction.UP)) {
                w.states.put(q.immutable(), s);
            }
        }
        if (!w.states.isEmpty()) {
            FIRES.add(w);
        }
    }

    private static void checkFires(MinecraftServer srv) {
        Iterator<Watch> it = FIRES.iterator();
        while (it.hasNext()) {
            Watch w = it.next();
            ServerLevel level = null;
            for (ServerLevel l : srv.getAllLevels()) {
                if (l.dimension().location().toString().equals(w.dim)) {
                    level = l;
                }
            }
            if (level == null) {
                it.remove();
                continue;
            }
            Player culprit = w.culprit == null ? null : srv.getPlayerList().getPlayer(UUID.fromString(w.culprit));
            var en = w.states.entrySet().iterator();
            while (en.hasNext()) {
                var x = en.next();
                BlockState now = level.getBlockState(x.getKey());
                if (now.isAir() || now.is(BlockTags.FIRE)) {
                    en.remove();
                    if (culprit != null) {
                        record(level, x.getKey(), x.getValue(), culprit);
                    } else {
                        record(level, x.getKey(), x.getValue(), null);
                    }
                }
            }
            if (w.states.isEmpty() || level.getGameTime() > w.until) {
                it.remove();
            }
        }
    }

    // ---------------------------------------------------------------- mending

    private static BlockState parse(ServerLevel level, String s) {
        try {
            CompoundTag t = TagParser.parseTag(s);
            return NbtUtils.readBlockState(level.holderLookup(Registries.BLOCK), t);
        } catch (Exception ex) {
            return null;
        }
    }

    private static boolean open(ServerLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return s.isAir() || s.is(BlockTags.REPLACEABLE) || s.is(BlockTags.FIRE) || !s.getFluidState().isEmpty() && s.canBeReplaced();
    }

    private static void removeAt(String dim, BlockPos p) {
        all().removeIf(r -> r.x == p.getX() && r.y == p.getY() && r.z == p.getZ() && r.dim.equals(dim));
    }

    /** Puts a block back (both halves of doors and beds). */
    private static void place(ServerLevel level, BlockPos pos, BlockState s) {
        String dim = level.dimension().location().toString();
        if (s.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
            BlockPos lower = s.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER ? pos : pos.below();
            if (open(level, lower) && open(level, lower.above())) {
                level.setBlock(lower, s.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER), 2);
                level.setBlock(lower.above(), s.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER), 3);
            }
            removeAt(dim, lower);
            removeAt(dim, lower.above());
            return;
        }
        if (s.getBlock() instanceof BedBlock) {
            Direction f = s.getValue(BedBlock.FACING);
            BlockPos foot = s.getValue(BedBlock.PART) == BedPart.FOOT ? pos : pos.relative(f.getOpposite());
            BlockPos head = foot.relative(f);
            if (open(level, foot) && open(level, head)) {
                level.setBlock(foot, s.setValue(BedBlock.PART, BedPart.FOOT), 2);
                level.setBlock(head, s.setValue(BedBlock.PART, BedPart.HEAD), 3);
            }
            removeAt(dim, foot);
            removeAt(dim, head);
            return;
        }
        level.setBlock(pos, s, 3);
        removeAt(dim, pos);
        Signs.restored(level, pos);
    }

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 20 != 0 || !LifeSettings.get().repairs) {
            return;
        }
        if (!FIRES.isEmpty() && srv.getTickCount() % 100 == 0) {
            checkFires(srv);
        }
        if (srv.getTickCount() % 200 == 0) {
            bills(srv);
        }
        tidy(srv);
        if (srv.getTickCount() % 200 == 60) {
            doorCheck(srv);
        }
        if (all().isEmpty()) {
            return;
        }
        Set<String> villages = new HashSet<>();
        for (Rep r : all()) {
            villages.add(vkey(r));
        }
        WORK.keySet().removeIf(k -> !villages.contains(k.substring(0, k.lastIndexOf('#'))));
        for (ServerLevel level : srv.getAllLevels()) {
            String dim = level.dimension().location().toString();
            long now = level.getGameTime(), tod = level.getDayTime() % 24000L;
            for (String vk : villages) {
                if (!vk.startsWith(dim + "|")) {
                    continue;
                }
                String[] b = vk.substring(dim.length() + 1).split(",");
                BlockPos bell = new BlockPos(Integer.parseInt(b[0]), Integer.parseInt(b[1]), Integer.parseInt(b[2]));
                if (tod < 1000 || tod > Threats.workEnd(level, bell) || level.isRainingAt(bell.above(2)) || !level.hasChunkAt(bell)
                        || Events.gathering(level, bell)
                        || level.getNearestPlayer(bell.getX(), bell.getY(), bell.getZ(), 128, false) == null) {
                    continue;
                }
                for (int crew = 0; crew < 3; crew++) {
                    mend(level, vk, crew, bell, now); // up to three villagers mending at once
                }
            }
        }
    }

    /** The morning a village's doors were last checked (in memory: once a session is enough to start). */
    private static final Map<String, Long> DOORS_CHECKED = new HashMap<>();

    /** Each morning, the doors gone from the village's own buildings in the night go on the list. */
    private static void doorCheck(MinecraftServer srv) {
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            long tod = level.getDayTime() % 24000L, day = level.getDayTime() / 24000L;
            if (tod < 1000 || tod > 11000) {
                continue;
            }
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 128);
            if (bell == null) {
                continue;
            }
            String vk = Builds.vkey(level, bell);
            Long last = DOORS_CHECKED.get(vk);
            if (last != null && last == day) {
                continue;
            }
            DOORS_CHECKED.put(vk, day);
            try {
                int n = Builds.missingDoors(level, bell);
                if (n > 0) {
                    VillagesRebuilt.LOG.info("[villages_rebuilt] {} door blocks gone at {}: on the repair list", n,
                            Standing.placeName(level, bell));
                }
            } catch (Throwable t) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] door check failed", t);
            }
        }
    }

    /** Another crew in this village is on this block, or this villager. */
    private static boolean taken(String vk, int crew, Rep r, java.util.UUID who) {
        for (int c = 0; c < 3; c++) {
            Work o = c == crew ? null : WORK.get(vk + "#" + c);
            if (o != null && (r != null && o.target == r || who != null && who.equals(o.worker))) {
                return true;
            }
        }
        return false;
    }

    private static void mend(ServerLevel level, String vk, int crew, BlockPos bell, long now) {
        Work w = WORK.computeIfAbsent(vk + "#" + crew, k -> new Work());
        if (now < w.nextAt) {
            return;
        }
        Villager worker = w.worker != null && level.getEntity(w.worker) instanceof Villager v && v.isAlive()
                && !Social.busy(v) && !Works.crewing(v.getUUID()) ? v : null;
        if (w.target == null || !all().contains(w.target)) {
            w.target = null;
            Rep best = null;
            BlockPos from = worker != null ? worker.blockPosition() : bell;
            for (Rep r : all()) {
                if (!vkey(r).equals(vk) || !level.hasChunkAt(new BlockPos(r.x, r.y, r.z)) || taken(vk, crew, r, null)) {
                    continue;
                }
                if (best == null || r.y < best.y
                        || r.y == best.y && from.distSqr(new BlockPos(r.x, r.y, r.z)) < from.distSqr(new BlockPos(best.x, best.y, best.z))) {
                    best = r;
                }
            }
            if (best == null) {
                return;
            }
            w.target = best;
            w.start = now;
        }
        BlockPos pos = new BlockPos(w.target.x, w.target.y, w.target.z);
        if (worker == null) {
            for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(64, 24, 64),
                    Membership.mine(level, bell, v -> v.isAlive() && !v.isBaby() && !Social.busy(v) && !taken(vk, crew, null, v.getUUID())
                            && !Works.crewing(v.getUUID())))) {
                boolean mason = v.getVillagerData().getProfession() == VillagerProfession.MASON;
                boolean bestMason = worker != null && worker.getVillagerData().getProfession() == VillagerProfession.MASON;
                if (worker == null || mason && !bestMason
                        || mason == bestMason && v.distanceToSqr(pos.getCenter()) < worker.distanceToSqr(pos.getCenter())) {
                    worker = v;
                }
            }
            if (worker == null) {
                return;
            }
            w.worker = worker.getUUID();
            w.start = now;
        }
        Builds.keep(level, worker, pos);
        BlockState want = parse(level, w.target.state);
        if (want == null) {
            all().remove(w.target);
            w.target = null;
            return;
        }
        if (!open(level, pos)) {
            all().remove(w.target); // something's there now (fixed, or built over)
            w.target = null;
            LifeState.save();
            return;
        }
        if (!Builds.clearSpot(level, pos)) {
            return; // someone's standing in the way (villagers are asked to move)
        }
        double d = worker.distanceToSqr(pos.getCenter());
        double hd = Math.hypot(worker.getX() - pos.getX() - 0.5, worker.getZ() - pos.getZ() - 0.5);
        // can't get right up to it (it's high up a wall, say)? After 5 s they reach over from within 8 blocks;
        // from further, they keep walking up to 15 s, then get on with it
        if (d > 3.5 * 3.5 && (now - w.start < 100 || hd > 8 && now - w.start < 300)) {
            worker.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(pos, 0.55f, 2));
            return;
        }
        worker.getNavigation().stop();
        worker.getLookControl().setLookAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        worker.swing(InteractionHand.MAIN_HAND);
        place(level, pos, want);
        level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, want), pos.getX() + 0.5, pos.getY() + 0.5,
                pos.getZ() + 0.5, 12, 0.3, 0.3, 0.3, 0.05);
        level.playSound(null, pos, want.getSoundType().getPlaceSound(), SoundSource.BLOCKS, 0.9f, 0.9f);
        w.target = null;
        w.start = now;
        w.nextAt = now + Math.round(LifeSettings.get().repairInterval * Threats.slow(level, bell));
        Tidy t = TIDY.get(vk);
        if (t == null || !t.dim.equals(level.dimension().location().toString())) {
            t = new Tidy();
            t.dim = level.dimension().location().toString();
            t.x0 = t.x1 = pos.getX();
            t.y0 = t.y1 = pos.getY();
            t.z0 = t.z1 = pos.getZ();
            TIDY.put(vk, t);
        }
        t.worker = worker.getUUID();
        t.x0 = Math.min(t.x0, pos.getX());
        t.y0 = Math.min(t.y0, pos.getY());
        t.z0 = Math.min(t.z0, pos.getZ());
        t.x1 = Math.max(t.x1, pos.getX());
        t.y1 = Math.max(t.y1, pos.getY());
        t.z1 = Math.max(t.z1, pos.getZ());
        t.until = now + 3000;
        LifeState.save();
    }

    private static boolean pending(String vk) {
        for (Rep r : all()) {
            if (vkey(r).equals(vk)) {
                return true;
            }
        }
        return false;
    }

    /** Debris: dropped blocks nobody threw (named or tagged items, like lost things, are left alone). */
    private static boolean debris(net.minecraft.world.entity.item.ItemEntity ie) {
        ItemStack s = ie.getItem();
        return ie.isAlive() && s.getItem() instanceof net.minecraft.world.item.BlockItem && ie.getOwner() == null
                && !s.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME)
                && !s.has(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
    }

    private static void tidy(MinecraftServer srv) {
        if (TIDY.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<String, Tidy>> it = TIDY.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Tidy> en = it.next();
            Tidy t = en.getValue();
            if (pending(en.getKey())) {
                continue; // still mending
            }
            ServerLevel level = null;
            for (ServerLevel l : srv.getAllLevels()) {
                if (l.dimension().location().toString().equals(t.dim)) {
                    level = l;
                }
            }
            long now = level == null ? 0 : level.getGameTime();
            if (level == null || now > t.until || !(level.getEntity(t.worker) instanceof Villager v) || !v.isAlive()
                    || v.isSleeping() || Votes.atVote(v.getUUID())) {
                it.remove();
                continue;
            }
            if (now < t.nextAt) {
                continue;
            }
            AABB area = new AABB(t.x0, t.y0, t.z0, t.x1 + 1, t.y1 + 1, t.z1 + 1).inflate(6, 4, 6);
            net.minecraft.world.entity.item.ItemEntity next = null;
            for (var ie : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area, Repairs::debris)) {
                if (next == null || ie.distanceToSqr(v) < next.distanceToSqr(v)) {
                    next = ie;
                }
            }
            if (next == null) {
                it.remove();
                continue;
            }
            if (v.distanceToSqr(next) <= 2.5 * 2.5) {
                v.getNavigation().stop();
                v.getLookControl().setLookAt(next);
                v.swing(InteractionHand.MAIN_HAND);
                level.playSound(null, next.blockPosition(), SoundEvents.ITEM_PICKUP, SoundSource.NEUTRAL, 0.4f, 1.2f);
                next.discard(); // the village keeps it
                t.nextAt = now + 10;
            } else {
                Builds.release(v.getUUID());
                v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(next.blockPosition(), 0.55f, 1));
            }
        }
    }

    // ---------------------------------------------------------------- bills

    private static boolean pending(Bill b) {
        String vk = b.dim + "|" + b.bx + "," + b.by + "," + b.bz;
        for (Rep r : all()) {
            if (r.culprit.equals(b.player) && vkey(r).equals(vk)) {
                return true;
            }
        }
        return false;
    }

    private static void bills(MinecraftServer srv) {
        Iterator<Map.Entry<String, Bill>> it = LifeState.data.bills.entrySet().iterator();
        while (it.hasNext()) {
            Bill b = it.next().getValue();
            ServerPlayer p = srv.getPlayerList().getPlayer(UUID.fromString(b.player));
            if (p == null || !p.level().dimension().location().toString().equals(b.dim)) {
                continue;
            }
            ServerLevel level = p.serverLevel();
            long now = level.getGameTime();
            if (!b.sent) {
                if (b.blocks <= 0 || pending(b)) {
                    continue;
                }
                b.amount = Math.max(5, (b.blocks + 4) / 5); // 1 per 5 blocks, 5 at the least
                b.sent = true;
                b.sentAt = now;
                LifeState.save();
                p.sendSystemMessage(Msg.of((b.place.equals("the village") ? "The village" : Msg.g(b.place))
                        + " has finished repairing the damage you did (" + b.blocks + " blocks) and sends you the bill: "
                                + Msg.g(b.amount + (b.amount == 1 ? " emerald" : " emeralds"))
                                + ". ~~Pay it to a guard or the elder within "
                                + LifeSettings.get().fineDueDays + " days, or it becomes a fine.~~"));
                VillagesRebuilt.LOG.info("[villages_rebuilt] {} billed {} {} for repairs ({} blocks)", b.place,
                        p.getName().getString(), b.amount, b.blocks);
                continue;
            }
            if (now - b.sentAt > LifeSettings.get().fineDueDays * 24000L) {
                it.remove();
                Crimes.add(level, new BlockPos(b.bx, b.by, b.bz), p, b.amount, "an unpaid repair bill", false, false);
                p.sendSystemMessage(Component.literal("Your repair bill in " + b.place + " went unpaid; it's now a fine.")
                        .withStyle(ChatFormatting.RED));
                LifeState.save();
            }
        }
    }

    private static Bill billFor(ServerLevel level, BlockPos near, Player p) {
        String dim = level.dimension().location().toString(), id = p.getUUID().toString();
        Bill best = null;
        for (Bill b : LifeState.data.bills.values()) {
            if (b.sent && b.player.equals(id) && b.dim.equals(dim) && near.distSqr(new BlockPos(b.bx, b.by, b.bz)) < 96 * 96) {
                best = b;
            }
        }
        return best;
    }

    /** Paying the bill: sneak and hand emeralds to a guard or the elder. True when taken. */
    static boolean pay(Mob mob, ServerPlayer p, ItemStack held) {
        if (!held.is(Items.EMERALD) || !(mob.level() instanceof ServerLevel level)
                || !(GuardCompat.isGuard(mob) || Elder.elderOf(mob) != null)) {
            return false;
        }
        Bill b = billFor(level, mob.blockPosition(), p);
        if (b == null) {
            return false;
        }
        int use = Math.min(held.getCount(), b.amount);
        held.shrink(use);
        b.amount -= use;
        Treasury.addNear(level, mob.blockPosition(), use, "repair bill paid by " + p.getName().getString(), false);
        mob.playSound(SoundEvents.VILLAGER_YES, 1f, 0.9f);
        if (b.amount <= 0) {
            LifeState.data.bills.values().remove(b);
            VillagesRebuiltApi.fire(mob, p, "bill_paid", "");
        } else {
            VillagesRebuiltApi.fire(mob, p, "bill_part", String.valueOf(b.amount));
        }
        LifeState.save();
        return true;
    }

    /** Paying the bill from the talk box: as many emeralds as are carried, up to what's owed. True if any were paid. */
    static boolean payFromInventory(Mob mob, ServerPlayer p) {
        if (!(mob.level() instanceof ServerLevel level)) {
            return false;
        }
        Bill b = billFor(level, mob.blockPosition(), p);
        int have = p.getInventory().countItem(Items.EMERALD);
        if (b == null || have <= 0) {
            return false;
        }
        int use = Math.min(have, b.amount), left = use;
        for (int i = 0; i < p.getInventory().getContainerSize() && left > 0; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.is(Items.EMERALD)) {
                int n = Math.min(left, s.getCount());
                s.shrink(n);
                left -= n;
            }
        }
        b.amount -= use;
        Treasury.addNear(level, mob.blockPosition(), use, "repair bill paid by " + p.getName().getString(), false);
        mob.playSound(SoundEvents.VILLAGER_YES, 1f, 0.9f);
        if (b.amount <= 0) {
            LifeState.data.bills.values().remove(b);
        }
        LifeState.save();
        return true;
    }

    // ---------------------------------------------------------------- for the AI and Jade

    static int pendingNear(ServerLevel level, BlockPos near) {
        String dim = level.dimension().location().toString();
        int n = 0;
        for (Rep r : all()) {
            if (r.dim.equals(dim) && near.distSqr(new BlockPos(r.bx, r.by, r.bz)) < 16) {
                n++;
            }
        }
        return n;
    }

    /** Bell tooltip lines: repairs under way, and the player's unpaid bill. */
    static List<String> jade(ServerLevel level, BlockPos bell, Player p) {
        List<String> out = new ArrayList<>();
        if (!LifeSettings.get().repairs) {
            return out;
        }
        int n = pendingNear(level, bell);
        if (n > 0) {
            out.add("Repairs: " + n + (n == 1 ? " block" : " blocks") + " to mend");
        }
        Bill b = billFor(level, bell, p);
        if (b != null) {
            out.add("Repair bill: " + b.amount + (b.amount == 1 ? " emerald" : " emeralds"));
        }
        return out;
    }

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().repairs || !(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        List<String> out = new ArrayList<>();
        for (Work w : WORK.values()) {
            if (mob.getUUID().equals(w.worker)) {
                out.add("You're busy repairing damage around the village, putting blocks back one by one.");
            }
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 64);
        if (bell != null) {
            int n = pendingNear(level, bell);
            if (n > 0) {
                out.add("The village is mending damage (" + n + " blocks still to fix).");
            }
        }
        Bill b = billFor(level, mob.blockPosition(), p);
        if (b != null && (GuardCompat.isGuard(mob) || Elder.elderOf(mob) != null)) {
            out.add(p.getName().getString() + " owes the village a repair bill of " + b.amount + " emeralds for damage"
                    + " they did. You can take payment: they hand you the emeralds.");
        }
        return String.join(" ", out);
    }
}
