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
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.ai.behavior.BlockPosTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.Unbreakable;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import org.joml.Vector3f;

/**
 * Village works: crews of villagers putting blocks up (palisades) and taking them down (deconstruction), a block at a
 * time by day, like the path crews. Blocks come from, and go back to, the storehouse's Supplies chest. Also the
 * Deconstruction Marker and the Ledger's Deconstruction page.
 */
final class Works {
    private Works() {
    }

    static final String TOOL = "village_life_decon_tool";

    /** One village's works. */
    static final class Plan {
        List<Job> jobs = new ArrayList<>();
        int nextJob = 1;
        /** Blocks the crews put up ("x,y,z"): what, and whether it came from the storehouse. */
        Map<String, Placed> placed = new HashMap<>();
        /** Blocks taken down by deconstruction, all told. */
        int removed;
        /** Spots a block couldn't go (something built in the way): refreshing leaves them be. */
        Set<String> blocked = new HashSet<>();
    }

    static final class Job {
        int id, total, done;
        long doneDay = -1;
        /** "palisade" or "decon". */
        String kind = "", label = "";
        /** The village's own palisade, marked by the village itself (a stretch at a time) rather than a player. */
        boolean auto;
        List<int[]> all = new ArrayList<>();
        List<Task> tasks = new ArrayList<>();
    }

    /** Put {@code item} here, or (remove) take what's here down; ownOnly: only a block the crews put up. */
    static final class Task {
        int x, y, z;
        String item = "";
        boolean remove, ownOnly;
        /** The village's own palisade: the block to use instead when {@code item} isn't free and Supplies has none. */
        String fallback = "";
        /** The village's own palisade: it may clear trees, brush and water out of the way, as the ring always has. */
        boolean clear;

        Task() {
        }

        Task(BlockPos p, String item, boolean remove, boolean ownOnly) {
            x = p.getX();
            y = p.getY();
            z = p.getZ();
            this.item = item;
            this.remove = remove;
            this.ownOnly = ownOnly;
        }

        BlockPos pos() {
            return new BlockPos(x, y, z);
        }
    }

    static final class Placed {
        String item = "";
        boolean supplied;

        Placed() {
        }

        Placed(String item, boolean supplied) {
            this.item = item;
            this.supplied = supplied;
        }
    }

    private static final class Crew {
        UUID worker;
        Task target;
        Job job;
        long start, nextAt;
    }

    private static final Map<String, Crew> CREWS = new HashMap<>();
    private static final Map<UUID, Object[]> SHOW = new HashMap<>();

    static void clear() {
        CREWS.clear();
        SHOW.clear();
        SLOT.clear();
    }

    static Map<String, Plan> all() {
        return LifeState.data.works;
    }

    static Plan plan(String vk) {
        return all().computeIfAbsent(vk, k -> new Plan());
    }

    static String key(BlockPos p) {
        return p.getX() + "," + p.getY() + "," + p.getZ();
    }

    static BlockPos bellOf(ServerLevel level, String vk) {
        String dim = level.dimension().location().toString();
        if (!vk.startsWith(dim + "|")) {
            return null;
        }
        String[] c = vk.substring(dim.length() + 1).split(",");
        return new BlockPos(Integer.parseInt(c[0]), Integer.parseInt(c[1]), Integer.parseInt(c[2]));
    }

    static Block block(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        return rl == null || !BuiltInRegistries.BLOCK.containsKey(rl) ? null : BuiltInRegistries.BLOCK.get(rl);
    }

    static String name(String id) {
        Block b = block(id);
        return b == null ? id : b.getName().getString();
    }

    static String itemId(Block b) {
        return BuiltInRegistries.ITEM.getKey(b.asItem()).toString();
    }

    static boolean crewing(UUID id) {
        for (Crew c : CREWS.values()) {
            if (id.equals(c.worker)) {
                return true;
            }
        }
        return false;
    }

    /** A block the crews put up here (in this village)? */
    static boolean placedAt(ServerLevel level, BlockPos bell, BlockPos p) {
        Plan pl = all().get(Builds.vkey(level, bell));
        return pl != null && pl.placed.containsKey(key(p));
    }

    /** Into the Supplies chest; what doesn't fit is left by the bell. */
    static void give(ServerLevel level, BlockPos bell, ItemStack s) {
        if (s.isEmpty()) {
            return;
        }
        int left = Storehouse.put(level, bell, BuiltInRegistries.ITEM.getKey(s.getItem()).toString(), s.getCount());
        if (left > 0) {
            ItemStack rest = s.copyWithCount(left);
            ItemEntity ie = new ItemEntity(level, bell.getX() + 0.5, bell.getY() + 1.2, bell.getZ() + 0.5, rest);
            ie.setDefaultPickUpDelay();
            level.addFreshEntity(ie);
        }
    }

    static void give(ServerLevel level, BlockPos bell, String item, int n) {
        var it = BuiltInRegistries.ITEM.getOptional(ResourceLocation.tryParse(item)).orElse(null);
        if (it != null && it != Items.AIR && n > 0) {
            give(level, bell, new ItemStack(it, n));
        }
    }

    /** Can deconstruction take this down? Not air, water, the bell, anything unbreakable or holding things. */
    static boolean removable(ServerLevel level, BlockPos p, BlockState s) {
        return !s.isAir() && !(s.getBlock() instanceof LiquidBlock) && !(s.getBlock() instanceof BellBlock)
                && !s.hasBlockEntity() && s.getDestroySpeed(level, p) >= 0 && !Paths.laidAt(level, p);
    }

    /** Pending tasks at these spots (any job) are dropped: a new marking replaces them. */
    static void unmark(Plan pl, Set<String> at) {
        for (Job j : pl.jobs) {
            j.tasks.removeIf(t -> at.contains(key(t.pos())));
        }
    }

    static Job newJob(Plan pl, String kind, String label, List<Task> tasks) {
        Job j = new Job();
        j.id = pl.nextJob++;
        j.kind = kind;
        j.label = label;
        j.tasks = new ArrayList<>(tasks);
        j.total = tasks.size();
        for (Task t : tasks) {
            j.all.add(new int[] {t.x, t.y, t.z});
        }
        pl.jobs.add(j);
        return j;
    }

    // ---------------------------------------------------------------- the crews

    static void tick(MinecraftServer srv) {
        int t = srv.getTickCount();
        if (t % 5 == 0) {
            putAway(srv);
        }
        if (all().isEmpty()) {
            return;
        }
        if (t % 10 == 0) {
            show(srv);
        }
        if (t % 100 == 0) {
            long today = srv.overworld().getDayTime() / 24000L;
            boolean changed = false;
            for (Plan pl : all().values()) {
                changed |= pl.jobs.removeIf(j -> j.tasks.isEmpty() && j.doneDay >= 0 && j.doneDay < today);
            }
            if (changed) {
                LifeState.save();
            }
        }
        if (t % 5 != 0) {
            return;
        }
        for (ServerLevel level : srv.getAllLevels()) {
            String dim = level.dimension().location().toString() + "|";
            long now = level.getGameTime(), tod = level.getDayTime() % 24000L;
            for (var en : all().entrySet()) {
                String vk = en.getKey();
                Plan pl = en.getValue();
                if (!vk.startsWith(dim)) {
                    continue;
                }
                BlockPos bell = pl.jobs.stream().allMatch(j -> j.tasks.isEmpty()) ? null : bellOf(level, vk);
                if (bell == null || !open(level, bell)) {
                    for (int c = 0; c < MAX_CREWS; c++) { // nothing on: the crews' villagers are free for other work
                        Crew w = CREWS.get(vk + "#" + c);
                        if (w != null) {
                            w.worker = null;
                            w.target = null;
                        }
                    }
                    continue;
                }
                int crews = crews(level, bell, pl);
                for (int c = 0; c < MAX_CREWS; c++) {
                    if (c < crews) {
                        work(level, vk, bell, pl, c, now);
                    } else {
                        Crew w = CREWS.get(vk + "#" + c);
                        if (w != null) { // fewer crews now: this one's villager goes back to their day
                            w.worker = null;
                            w.target = null;
                        }
                    }
                }
            }
        }
    }

    /**
     * Are the crews out now? The workday (a new village's first day, all of it); with a threat about, defenses come
     * first: the crews keep on through rain and until dusk, when everyone else has gone in early.
     */
    /** Why the crews aren't out just now (night, rain, a gathering, nobody near), or null when they are. */
    static String pause(ServerLevel level, BlockPos bell) {
        if (open(level, bell)) {
            return null;
        }
        long tod = level.getDayTime() % 24000L;
        boolean threat = Threats.active(level, bell);
        return tod < 1000 || tod > (threat ? 11500 : Threats.workEnd(level, bell)) ? "resting until 7am"
                : level.isRainingAt(bell.above(2)) ? "waiting out the rain"
                : Events.gathering(level, bell) ? "everyone's at the gathering" : "waiting for you to come by";
    }

    private static boolean open(ServerLevel level, BlockPos bell) {
        long tod = level.getDayTime() % 24000L;
        boolean threat = Threats.active(level, bell);
        boolean off = tod < 1000 || tod > (threat ? 11500 : Threats.workEnd(level, bell))
                || !threat && level.isRainingAt(bell.above(2));
        if (off && Settlements.dayOne(level, bell)) {
            off = false; // a new village's first day: its palisade goes up rain or dark
        }
        return !off && level.hasChunkAt(bell) && !Events.gathering(level, bell)
                && level.getNearestPlayer(bell.getX(), bell.getY(), bell.getZ(), 128, false) != null;
    }

    /**
     * Marked work the crews could get on with right now (a block to take down, or one to put up that's free or in
     * Supplies): building waits for it, since what's marked comes first.
     */
    static boolean ready(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        Plan pl = all().get(Builds.vkey(level, main));
        if (pl == null || !open(level, main)) {
            return false;
        }
        for (Job j : pl.jobs) {
            if (j.auto) {
                continue; // the village's own palisade: a builder keeps on with the houses meanwhile
            }
            for (Task t : j.tasks) {
                if (level.hasChunkAt(t.pos()) && (t.remove || have(level, main, t.item))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The village's own palisade job (marked by the village), or null. */
    static Job autoJob(Plan pl) {
        for (Job j : pl.jobs) {
            if (j.auto) {
                return j;
            }
        }
        return null;
    }

    /** Adds the village's own marks to its palisade job (one job for the whole ring). */
    static void addAuto(Plan pl, List<Task> tasks) {
        if (tasks.isEmpty()) {
            return;
        }
        Job j = autoJob(pl);
        if (j == null) {
            j = newJob(pl, "palisade", "The village's palisade", tasks);
            j.auto = true;
            return;
        }
        for (Task t : tasks) {
            j.tasks.add(t);
            j.all.add(new int[] {t.x, t.y, t.z});
        }
        j.total += tasks.size();
        j.doneDay = -1;
    }

    /** Columns of the village's own palisade marked and not yet finished. */
    static int autoPending(Plan pl) {
        Job j = autoJob(pl);
        if (j == null) {
            return 0;
        }
        Set<Long> cols = new HashSet<>();
        for (Task t : j.tasks) {
            cols.add(((long) t.x << 32) ^ (t.z & 0xffffffffL));
        }
        return cols.size();
    }

    /**
     * How many crews are out: three for marked work; while the village's own palisade is going up, one for every three
     * villagers (two at least, six at most), since it's what keeps them safe.
     */
    private static int crews(ServerLevel level, BlockPos bell, Plan pl) {
        Job j = autoJob(pl);
        if (j == null || j.tasks.isEmpty() || Palisades.ownOff(level, bell)) {
            return 3;
        }
        return Math.max(2, Math.min(MAX_CREWS, Laws.folk(level, bell).size() / 3));
    }

    private static final int MAX_CREWS = 6;

    /** Is there work marked here (a palisade to raise, blocks to take down, ...) not yet done? */
    static boolean hasTasks(ServerLevel level, BlockPos bell) {
        Plan pl = all().get(Builds.vkey(level, Crimes.main(level, bell)));
        return pl != null && pl.jobs.stream().anyMatch(j -> !j.tasks.isEmpty());
    }

    private static boolean onCrew(UUID id, Crew self) {
        for (Crew c : CREWS.values()) {
            if (c != self && id.equals(c.worker)) {
                return true;
            }
        }
        return false;
    }

    private static boolean targeted(Task t, Crew self) {
        for (Crew c : CREWS.values()) {
            if (c != self && c.target == t) {
                return true;
            }
        }
        return false;
    }

    private static boolean free(ServerLevel level, Villager v, Crew self) {
        return v.isAlive() && !v.isBaby() && !v.isSleeping() && !Social.busy(v) && !onCrew(v.getUUID(), self)
                && !Paths.crewing(v.getUUID()) && Builds.doing(level, v.getUUID()) == null && !Repairs.mending(v.getUUID());
    }

    /** Is there one of these to put up (free, or in the storehouse)? */
    private static boolean have(ServerLevel level, BlockPos bell, String item) {
        return Palisades.free(level, bell, item) || Storehouse.count(level, bell, item) > 0;
    }

    /** The next task: the oldest job first; within it, the lowest spot first going up, the highest coming down. */
    private static boolean pick(ServerLevel level, BlockPos bell, Plan pl, Crew w, BlockPos from) {
        for (Job j : pl.jobs) {
            if (j.auto && Palisades.ownOff(level, bell)) {
                continue; // turned off on the Palisades page: what's marked of it waits
            }
            Task best = null;
            for (Task t : j.tasks) {
                if (targeted(t, w) || !level.hasChunkAt(t.pos()) || !t.remove && !have(level, bell, t.item) && t.fallback.isEmpty()) {
                    continue;
                }
                if (j.auto) {
                    // the village's own palisade: the nearest column first, each from the bottom up
                    boolean under = false;
                    for (Task o : j.tasks) {
                        under |= o != t && o.x == t.x && o.z == t.z && o.y < t.y;
                    }
                    if (!under && (best == null || from.distSqr(t.pos()) < from.distSqr(best.pos()))) {
                        best = t;
                    }
                    continue;
                }
                if (best == null) {
                    best = t;
                    continue;
                }
                int dy = t.remove ? t.y - best.y : best.y - t.y;
                if (dy > 0 || dy == 0 && from.distSqr(t.pos()) < from.distSqr(best.pos())) {
                    best = t;
                }
            }
            if (best != null) {
                w.target = best;
                w.job = j;
                return true;
            }
        }
        return false;
    }

    private static void work(ServerLevel level, String vk, BlockPos bell, Plan pl, int n, long now) {
        Crew w = CREWS.computeIfAbsent(vk + "#" + n, k -> new Crew());
        if (now < w.nextAt) {
            return;
        }
        Villager worker = w.worker != null && level.getEntity(w.worker) instanceof Villager v && free(level, v, w) ? v : null;
        if (w.target == null || w.job == null || !w.job.tasks.contains(w.target)) {
            w.target = null;
            if (!pick(level, bell, pl, w, worker != null ? worker.blockPosition() : bell)) {
                w.worker = null; // nothing this crew can do now
                return;
            }
            w.start = now;
        }
        BlockPos pos = w.target.pos();
        if (worker == null) {
            for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(64, 24, 64), Membership.mine(level, bell, v -> free(level, v, w)))) {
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
        double hd = Math.hypot(worker.getX() - pos.getX() - 0.5, worker.getZ() - pos.getZ() - 0.5);
        // palisade columns: walk up to 3 seconds, then build it from wherever they got to (steep ground, no path)
        boolean col = !w.target.remove && w.job != null && w.job.kind.equals("palisade");
        if (hd > 3 && (col ? now - w.start < 60
                : now - w.start < 100 || hd > 8 && now - w.start < (w.job != null && w.job.auto ? 600 : 300))) {
            worker.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(pos, 0.55f, 2));
            return;
        }
        worker.getNavigation().stop();
        worker.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new BlockPosTracker(pos));
        worker.swing(InteractionHand.MAIN_HAND);
        Task t = w.target;
        Job job = w.job;
        if (!t.remove && job.kind.equals("palisade")) {
            column(level, bell, pl, w, job, t, now); // a palisade column goes up all at once, bottom to top
            return;
        }
        BlockState before = level.getBlockState(pos);
        int r = apply(level, bell, pl, t);
        if (r == WAIT) {
            w.target = null;
            w.nextAt = now + 20;
            return;
        }
        job.tasks.remove(t);
        job.done++;
        if (job.tasks.isEmpty()) {
            job.doneDay = level.getDayTime() / 24000L;
        }
        w.target = null;
        w.start = now;
        w.nextAt = now + Math.round(Math.max(5, LifeSettings.get().workInterval) * Threats.slow(level, bell));
        if (r == DONE) {
            BlockState shown = t.remove ? before : level.getBlockState(pos);
            if (!shown.isAir()) {
                level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, shown), pos.getX() + 0.5, pos.getY() + 0.5,
                        pos.getZ() + 0.5, 10, 0.3, 0.3, 0.3, 0.05);
                level.playSound(null, pos, t.remove ? shown.getSoundType().getBreakSound() : shown.getSoundType().getPlaceSound(),
                        SoundSource.BLOCKS, 0.8f, 0.9f);
            }
        }
        LifeState.save();
    }

    private static final int DONE = 0, SKIP = 1, WAIT = 2;

    /**
     * The crew's villager at a marked palisade column raises all of it at once, from the bottom up (stopping at a block
     * that's waiting for Supplies: nothing goes up over a gap).
     */
    private static void column(ServerLevel level, BlockPos bell, Plan pl, Crew w, Job job, Task first, long now) {
        List<Task> col = new ArrayList<>();
        for (Task o : job.tasks) {
            if (!o.remove && o.x == first.x && o.z == first.z) {
                col.add(o);
            }
        }
        col.sort(java.util.Comparator.comparingInt(o -> o.y));
        int done = 0;
        BlockState top = null;
        BlockPos topAt = null;
        for (Task o : col) {
            int r = apply(level, bell, pl, o);
            if (r == WAIT) {
                break;
            }
            job.tasks.remove(o);
            job.done++;
            if (r == DONE) {
                done++;
                topAt = o.pos();
                top = level.getBlockState(topAt);
            }
        }
        if (job.tasks.isEmpty()) {
            job.doneDay = level.getDayTime() / 24000L;
        }
        long began = w.start;
        w.target = null;
        w.start = now;
        if (done == 0 && job.tasks.stream().anyMatch(o -> o.x == first.x && o.z == first.z)) {
            w.nextAt = now + 20; // the bottom block's waiting for Supplies
            return;
        }
        // about one column every 3.5 seconds per villager, walk included
        w.nextAt = Math.max(now + 10, began + 70);
        if (top != null && !top.isAir()) {
            for (Task o : col) {
                if (!job.tasks.contains(o)) {
                    level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, top), o.x + 0.5, o.y + 0.5, o.z + 0.5,
                            4, 0.3, 0.3, 0.3, 0.05);
                }
            }
            level.playSound(null, topAt, top.getSoundType().getPlaceSound(), SoundSource.BLOCKS, 0.9f, 0.9f);
        }
        LifeState.save();
    }

    private static ItemStack silk(ServerLevel level) {
        ItemStack tool = new ItemStack(Items.NETHERITE_PICKAXE);
        level.registryAccess().registry(Registries.ENCHANTMENT).flatMap(r -> r.getHolder(Enchantments.SILK_TOUCH))
                .ifPresent(h -> tool.enchant(h, 1));
        return tool;
    }

    private static boolean open(BlockState s) {
        return s.isAir() || s.is(BlockTags.REPLACEABLE) || s.is(BlockTags.LEAVES);
    }

    private static int apply(ServerLevel level, BlockPos bell, Plan pl, Task t) {
        BlockPos pos = t.pos();
        String k = key(pos);
        BlockState now = level.getBlockState(pos);
        Placed old = pl.placed.get(k);
        Block oldBlock = old == null ? null : block(old.item);
        boolean ours = oldBlock != null && now.is(oldBlock);
        if (old != null && !ours) {
            pl.placed.remove(k); // someone's changed it since
            old = null;
        }
        if (t.remove) {
            if (ours) {
                pl.placed.remove(k);
                level.setBlock(pos, now.getFluidState().createLegacyBlock(), 3);
                if (old.supplied) {
                    give(level, bell, old.item, 1);
                }
                return DONE;
            }
            if (t.ownOnly || !removable(level, pos, now)) {
                return SKIP;
            }
            if (now.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                    && now.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER
                    && level.getBlockState(pos.below()).is(now.getBlock())) {
                pos = pos.below(); // a door or tall plant: its drops are the lower half's
                now = level.getBlockState(pos);
            }
            for (ItemStack d : Block.getDrops(now, level, pos, null, null, silk(level))) {
                give(level, bell, d);
            }
            level.setBlock(pos, now.getFluidState().createLegacyBlock(), 3);
            LifeState.data.playerPlaced.remove(Repairs.key(level, pos));
            LifeState.data.placedBlocks.remove(Repairs.key(level, pos));
            pl.removed++;
            return DONE;
        }
        String item = t.item;
        Block b = block(item);
        if (b == null) {
            return SKIP;
        }
        if (ours && old.item.equals(item)) {
            return SKIP;
        }
        if (!ours && !open(now) && !(t.clear && Palisades.clearable(now))) {
            pl.blocked.add(k);
            return SKIP; // something's in the way: built round
        }
        boolean supplied = !Palisades.free(level, bell, item);
        if (supplied && Storehouse.take(level, bell, item, 1) == 0) {
            if (t.fallback.isEmpty() || block(t.fallback) == null) {
                return WAIT;
            }
            item = t.fallback; // the village's own palisade never stalls: the plain block instead
            b = block(item);
            supplied = false;
        }
        if (ours && old.supplied) {
            give(level, bell, old.item, 1);
        }
        level.setBlock(pos, Block.updateFromNeighbourShapes(b.defaultBlockState(), level, pos), 3);
        pl.placed.put(k, new Placed(item, supplied));
        pl.blocked.remove(k);
        return DONE;
    }

    /**
     * The Village Hammer on a marked palisade column: everything marked in it is done at once. -1 if nothing's marked
     * there, 0 if it's all waiting for blocks, else how many blocks were done.
     */
    static int hammerColumn(ServerLevel level, BlockPos bell, BlockPos at) {
        return hammerTasks(level, bell, at, false);
    }

    /** The Village Hammer on a block marked for deconstruction: taken down now. -1 if none's marked there. */
    static int hammerDecon(ServerLevel level, BlockPos bell, BlockPos at) {
        return hammerTasks(level, bell, at, true);
    }

    /** How many palisade columns the last swing of the hammer did. */
    static int hammeredColumns;

    private static int hammerTasks(ServerLevel level, BlockPos bell, BlockPos at, boolean decon) {
        Plan pl = all().get(Builds.vkey(level, bell));
        if (pl == null) {
            return -1;
        }
        List<Task> col = new ArrayList<>();
        Map<Task, Job> jobOf = new HashMap<>();
        for (Job j : pl.jobs) {
            if (!j.kind.equals(decon ? "decon" : "palisade")) {
                continue;
            }
            for (Task t : j.tasks) {
                if (t.x == at.getX() && t.z == at.getZ() && (!decon || t.y == at.getY())) {
                    col.add(t);
                    jobOf.put(t, j);
                }
            }
        }
        if (col.isEmpty()) {
            return -1;
        }
        if (decon) {
            // the clicked block, then the marked blocks around it, working outward a little unevenly
            Task first = col.get(0);
            java.util.Random rng = new java.util.Random();
            Map<Task, Double> dist = new HashMap<>();
            for (Job j : pl.jobs) {
                if (!j.kind.equals("decon")) {
                    continue;
                }
                for (Task t : j.tasks) {
                    if (t != first) {
                        double dx = t.x - first.x, dy = t.y - first.y, dz = t.z - first.z;
                        dist.put(t, Math.sqrt(dx * dx + dy * dy + dz * dz) + rng.nextDouble() * 2.5);
                        jobOf.put(t, j);
                    }
                }
            }
            List<Task> near = new ArrayList<>(dist.keySet());
            near.sort(java.util.Comparator.comparingDouble(dist::get));
            int want = Math.max(1, LifeSettings.get().hammerDeconBlocks);
            col = new ArrayList<>();
            col.add(first);
            for (Task t : near) {
                if (col.size() >= want || dist.get(t) > 12) {
                    break;
                }
                col.add(t);
            }
        } else {
            // the clicked column, then the nearest marked columns around it (hammerPalisadeColumns in all)
            Map<String, int[]> cols = new HashMap<>();
            for (Job j : pl.jobs) {
                if (j.kind.equals("palisade")) {
                    for (Task t : j.tasks) {
                        cols.putIfAbsent(t.x + "," + t.z, new int[] {t.x, t.z});
                        jobOf.put(t, j);
                    }
                }
            }
            List<int[]> near = new ArrayList<>(cols.values());
            near.removeIf(c -> c[0] == at.getX() && c[1] == at.getZ());
            near.sort(java.util.Comparator.comparingDouble(c -> Math.hypot(c[0] - at.getX(), c[1] - at.getZ())));
            java.util.Set<String> take = new java.util.HashSet<>();
            for (int[] c : near) {
                if (take.size() + 1 >= Math.max(1, LifeSettings.get().hammerPalisadeColumns)
                        || Math.hypot(c[0] - at.getX(), c[1] - at.getZ()) > 8) {
                    break;
                }
                take.add(c[0] + "," + c[1]);
            }
            for (Job j : pl.jobs) {
                if (j.kind.equals("palisade")) {
                    for (Task t : j.tasks) {
                        if (take.contains(t.x + "," + t.z)) {
                            col.add(t);
                        }
                    }
                }
            }
            hammeredColumns = take.size() + 1;
        // what comes down first (from the top), then what goes up (from the bottom)
        col.sort((a, b) -> a.remove != b.remove ? (a.remove ? -1 : 1) : a.remove ? b.y - a.y : a.y - b.y);
        }
        int done = 0;
        for (Task t : col) {
            BlockState before = level.getBlockState(t.pos());
            int r = apply(level, bell, pl, t);
            if (r == WAIT) {
                continue;
            }
            Job j = jobOf.get(t);
            j.tasks.remove(t);
            j.done++;
            if (j.tasks.isEmpty()) {
                j.doneDay = level.getDayTime() / 24000L;
            }
            done++;
            BlockState shown = t.remove ? before : level.getBlockState(t.pos());
            if (r == DONE && !shown.isAir()) {
                level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, shown), t.x + 0.5, t.y + 0.5, t.z + 0.5, 8,
                        0.3, 0.3, 0.3, 0.05);
                level.playSound(null, t.pos(), t.remove ? shown.getSoundType().getBreakSound()
                        : shown.getSoundType().getPlaceSound(), SoundSource.BLOCKS, 0.8f, 0.9f);
            }
        }
        LifeState.save();
        return done;
    }

    // ---------------------------------------------------------------- the Village Hammer

    static final String HAMMER = "village_life_hammer";

    static ItemStack hammer() {
        return hammer(null, false);
    }

    /** A Village Hammer: bought ones wear out; the village's own (from the Ledger, for Advisors) never does. */
    static ItemStack hammer(ServerLevel level, boolean infinite) {
        ItemStack s = new ItemStack(ModItems.VILLAGE_HAMMER.get());
        s.set(DataComponents.CUSTOM_NAME, Component.literal("Village Hammer")
                .setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        s.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Right-click a marked path block or palisade").withStyle(ChatFormatting.GRAY),
                Component.literal("column to build it yourself, right away,").withStyle(ChatFormatting.GRAY),
                Component.literal("or marked blocks to take down (10 at a time).").withStyle(ChatFormatting.GRAY),
                Component.literal("By a building going up, hit the block").withStyle(ChatFormatting.GRAY),
                Component.literal("that sparkles to build the next few.").withStyle(ChatFormatting.GRAY),
                Component.literal(infinite ? "Never wears out." : "Palisade column 4, building 3, take-down 3, path 1.")
                        .withStyle(ChatFormatting.DARK_GRAY))));
        if (infinite && level != null) {
            s.set(DataComponents.UNBREAKABLE, new Unbreakable(false));
            level.registryAccess().registry(Registries.ENCHANTMENT)
                    .flatMap(r -> r.getHolder(Enchantments.INFINITY)).ifPresent(h -> s.enchant(h, 1));
        } else {
            s.set(DataComponents.MAX_DAMAGE, Math.max(4, LifeSettings.get().hammerUses));
            s.set(DataComponents.DAMAGE, 0);
        }
        boolean inf = infinite && level != null;
        CustomData.update(DataComponents.CUSTOM_DATA, s, t -> {
            t.putInt(HAMMER, 1);
            t.putBoolean("infinite", inf);
        });
        return s;
    }

    static boolean isHammer(ItemStack s) {
        CustomData cd = s.get(DataComponents.CUSTOM_DATA);
        return cd != null && cd.copyTag().contains(HAMMER);
    }

    /** The hammer swung at the air: a sparkling spot in open air can be hit this way. */
    static void onHammerAir(PlayerInteractEvent.RightClickItem e) {
        ItemStack held = e.getItemStack();
        if (!isHammer(held)) {
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (!(e.getLevel() instanceof ServerLevel level) || !(e.getEntity() instanceof ServerPlayer p)
                || e.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        if (Builds.hammerHit(level, p, null, null)) {
            p.swing(InteractionHand.MAIN_HAND, true);
            if (!wear(level, p, held, Math.max(1, LifeSettings.get().hammerBuildWear))) {
                say(p, "The hammer is !!worn out!!.", ChatFormatting.GOLD);
            }
        }
    }

    static void onHammer(PlayerInteractEvent.RightClickBlock e) {
        ItemStack held = e.getItemStack();
        if (!isHammer(held)) {
            return;
        }
        if (e.getLevel().getBlockState(e.getPos()).getBlock() instanceof net.minecraft.world.level.block.BellBlock) {
            return; // the bell opens the Ledger, whatever's in hand
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (!(e.getLevel() instanceof ServerLevel level) || !(e.getEntity() instanceof ServerPlayer p)
                || e.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        BlockPos at = e.getPos();
        if (Builds.hammerHit(level, p, at, e.getFace())) {
            p.swing(InteractionHand.MAIN_HAND, true);
            if (!wear(level, p, held, Math.max(1, LifeSettings.get().hammerBuildWear))) {
                say(p, "The hammer is !!worn out!!.", ChatFormatting.GOLD);
            }
            return;
        }
        BlockPos bell = Crimes.bell(level, at, 96);
        if (bell == null) {
            say(p, "Use it in a village, on a marked path, palisade or block to take down.", ChatFormatting.RED);
            return;
        }
        bell = Crimes.main(level, bell);
        int n = hammerColumn(level, bell, at);
        if (n > 0) {
            p.swing(InteractionHand.MAIN_HAND, true);
            boolean ok = wear(level, p, held, 4);
            String what = hammeredColumns == 1 ? "Palisade column built" : "[[" + hammeredColumns + "]] palisade columns built";
            say(p, ok ? what + "." : what + "; the hammer is !!worn out!!.", ChatFormatting.GOLD);
            return;
        }
        if (n == 0) {
            say(p, "That column is waiting for blocks in the Supplies chest.", ChatFormatting.RED);
            return;
        }
        int d = hammerDecon(level, bell, at);
        if (d > 0) {
            p.swing(InteractionHand.MAIN_HAND, true);
            boolean ok = wear(level, p, held, Math.max(1, LifeSettings.get().hammerDeconWear));
            say(p, "[[" + d + "]]" + (d == 1 ? " block" : " blocks") + " taken down" + (ok ? "." : "; the hammer is !!worn out!!."),
                    ChatFormatting.GOLD);
            return;
        }
        int r = Paths.hammer(level, bell, at);
        if (r > 0) {
            p.swing(InteractionHand.MAIN_HAND, true);
            boolean ok = wear(level, p, held, 1);
            say(p, "[[" + r + "]]" + (r == 1 ? " path block" : " path blocks") + " laid" + (ok ? "." : "; the hammer is !!worn out!!."),
                    ChatFormatting.GOLD);
        } else {
            say(p, r == 0 ? "That path is waiting for blocks in the Supplies chest." : "Nothing's marked there to build.",
                    r == 0 ? ChatFormatting.RED : ChatFormatting.GRAY);
        }
    }

    // ---------------------------------------------------------------- a line ends when the tool is put away

    private static final Map<UUID, Integer> SLOT = new HashMap<>();
    private static final String[] CHAIN = {"px", "pz", "py", "pt", "ux", "uz", "ut", "cx", "cy", "cz", "rm", "job"};

    /** Switching away from a Pathway, Palisade or Deconstruction Marker forgets its first click. */
    private static final String[][] OLD_NAMES = {{"Deconstruction Tool", "Deconstruction Marker"},
            {"Palisade Tool", "Palisade Framer"}, {"Pathway Tool", "Pathway Spade"}, {"Rallying Tool", "Rallying Flag"}};

    /** A tool made before the tools were renamed takes its new name when it's held. */
    private static void rename(ItemStack s) {
        Component n = s.isEmpty() ? null : s.get(DataComponents.CUSTOM_NAME);
        if (n == null) {
            return;
        }
        String t = n.getString();
        for (String[] o : OLD_NAMES) {
            if (t.startsWith(o[0])) {
                s.set(DataComponents.CUSTOM_NAME, Component.literal(o[1] + t.substring(o[0].length())).withStyle(n.getStyle()));
                return;
            }
        }
    }

    private static void putAway(MinecraftServer srv) {
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            rename(p.getMainHandItem());
            int now = p.getInventory().selected;
            Integer was = SLOT.put(p.getUUID(), now);
            if (was == null || was == now) {
                continue;
            }
            ItemStack prev = p.getInventory().getItem(was);
            if (!Paths.isTool(prev) && !Palisades.isTool(prev) && !isTool(prev)) {
                continue;
            }
            var t = tag(prev);
            boolean had = false;
            for (String k : CHAIN) {
                had |= t.contains(k);
            }
            if (had) {
                setTag(prev, x -> {
                    for (String k : CHAIN) {
                        x.remove(k);
                    }
                });
            }
        }
    }

    // ---------------------------------------------------------------- showing marked blocks

    /** Outlines on this village's palisade and/or deconstruction work still to do: gold to build, red to take down. */
    static void outline(String vk, boolean decon, boolean palisade, Outlines.Out out) {
        Plan pl = vk == null || vk.isEmpty() ? null : all().get(vk);
        if (pl == null) {
            return;
        }
        for (Job j : pl.jobs) {
            boolean d = j.kind.equals("decon");
            if (d ? !decon : !palisade) {
                continue;
            }
            for (Task k : j.tasks) {
                out.add(k.x, k.y, k.z, k.remove ? Outlines.REMOVE : Outlines.PLACE);
            }
        }
    }

    static void showJob(ServerPlayer p, Job j) {
        SHOW.put(p.getUUID(), new Object[] {j.all, p.level().getGameTime() + 200});
    }

    private static void show(MinecraftServer srv) {
        var gold = new DustParticleOptions(new Vector3f(0.95f, 0.75f, 0.3f), 1.0f);
        var red = new DustParticleOptions(new Vector3f(0.9f, 0.3f, 0.25f), 1.0f);
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            if (!(p.level() instanceof ServerLevel level)) {
                continue;
            }
            Object[] sh = SHOW.get(p.getUUID());
            if (sh != null) {
                if (level.getGameTime() > (long) sh[1]) {
                    SHOW.remove(p.getUUID());
                } else {
                    @SuppressWarnings("unchecked")
                    List<int[]> cells = (List<int[]>) sh[0];
                    for (int[] c : cells) {
                        level.sendParticles(p, gold, true, c[0] + 0.5, c[1] + 0.5, c[2] + 0.5, 1, 0.2, 0.2, 0.2, 0);
                    }
                }
            }
            ItemStack held = p.getMainHandItem();
            boolean decon = isTool(held);
            if (!decon && !Palisades.isTool(held)) {
                continue;
            }
            var t = tag(held);
            String vk = t.getString("vk");
            Plan pl = vk.isEmpty() ? null : all().get(vk);
            if (pl != null) {
                int shown = 0;
                for (Job j : pl.jobs) {
                    if (decon != j.kind.equals("decon")) {
                        continue;
                    }
                    for (Task k : j.tasks) {
                        if (shown > 400 || p.distanceToSqr(k.x + 0.5, k.y, k.z + 0.5) > 40 * 40) {
                            continue;
                        }
                        level.sendParticles(p, k.remove ? red : gold, true, k.x + 0.5, k.y + 0.5, k.z + 0.5, 1, 0.2, 0.2,
                                0.2, 0);
                        shown++;
                    }
                }
            }
            if (t.contains("cx")) {
                level.sendParticles(p, ParticleTypes.ANGRY_VILLAGER, true, t.getInt("cx") + 0.5, t.getInt("cy") + 1.2,
                        t.getInt("cz") + 0.5, 2, 0.2, 0.2, 0.2, 0);
            }
        }
    }

    // ---------------------------------------------------------------- the Deconstruction Marker

    static ItemStack tool(ServerLevel level, boolean infinite, String vk) {
        ItemStack s = new ItemStack(ModItems.DECONSTRUCTION_TOOL.get());
        s.set(DataComponents.CUSTOM_NAME, Component.literal("Deconstruction Marker · Box")
                .setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        s.set(DataComponents.LORE, new ItemLore(lore(infinite)));
        if (infinite) {
            s.set(DataComponents.UNBREAKABLE, new Unbreakable(false));
            level.registryAccess().registry(Registries.ENCHANTMENT)
                    .flatMap(r -> r.getHolder(Enchantments.INFINITY)).ifPresent(h -> s.enchant(h, 1));
        } else {
            s.set(DataComponents.MAX_DAMAGE, Math.max(1, LifeSettings.get().deconToolUses));
            s.set(DataComponents.DAMAGE, 0);
        }
        CustomData.update(DataComponents.CUSTOM_DATA, s, t -> {
            t.putInt(TOOL, 1);
            t.putBoolean("infinite", infinite);
            if (vk != null) {
                t.putString("vk", vk);
            }
        });
        return s;
    }

    static boolean isTool(ItemStack s) {
        CustomData cd = s.get(DataComponents.CUSTOM_DATA);
        return cd != null && cd.copyTag().contains(TOOL);
    }

    static net.minecraft.nbt.CompoundTag tag(ItemStack s) {
        CustomData cd = s.get(DataComponents.CUSTOM_DATA);
        return cd == null ? new net.minecraft.nbt.CompoundTag() : cd.copyTag();
    }

    static void setTag(ItemStack s, java.util.function.Consumer<net.minecraft.nbt.CompoundTag> f) {
        CustomData.update(DataComponents.CUSTOM_DATA, s, f);
    }

    /** A notice over the hotbar (or under the open Ledger), in {@link Msg} markup; gold means plain white now. */
    static void say(ServerPlayer p, String msg, ChatFormatting c) {
        Integer col = c == ChatFormatting.GOLD || c == ChatFormatting.WHITE ? null : c.getColor();
        io.github.highverve.villagesrebuilt.ui.Net.notice(p, msg, col == null ? 0xFFFFFF : col);
    }

    /** The village a tool belongs to (bound on first use), or null after telling the player why not. */
    static BlockPos toolBell(ServerLevel level, ServerPlayer p, ItemStack held, BlockPos at, String what) {
        String vk = tag(held).getString("vk");
        BlockPos bell;
        if (vk.isEmpty()) {
            bell = Crimes.bell(level, at, 64);
            if (bell == null) {
                say(p, "Use it in a village: it marks " + what + ".", ChatFormatting.RED);
                return null;
            }
            bell = Crimes.main(level, bell);
            String fvk = Builds.vkey(level, bell);
            setTag(held, x -> x.putString("vk", fvk));
        } else {
            bell = bellOf(level, vk);
            if (bell == null) {
                say(p, "This tool belongs to a village in another world.", ChatFormatting.RED);
                return null;
            }
        }
        if (!reach(level, bell, at)) {
            say(p, "That's outside " + Standing.placeName(level, bell) + ".", ChatFormatting.RED);
            return null;
        }
        return bell;
    }

    /** In the village, or at its ring palisade (a few blocks either side of it). */
    static boolean reach(ServerLevel level, BlockPos bell, BlockPos at) {
        if (Paths.within(level, bell, at)) {
            return true;
        }
        Settlements.Settlement st = Settlements.wall(level, bell);
        return st != null && st.wallR > 0 && Builds.nearWall(st, bell, at.getX(), at.getZ(), 5);
    }

    /** Wears a bought tool down by n; false (and gone) when it's worn out. */
    static boolean wear(ServerLevel level, ServerPlayer p, ItemStack held, int n) {
        if (tag(held).getBoolean("infinite") || n <= 0) {
            return true;
        }
        held.setDamageValue(held.getDamageValue() + n);
        if (held.getDamageValue() >= held.getMaxDamage()) {
            held.shrink(1);
            level.playSound(null, p.blockPosition(), SoundEvents.ITEM_BREAK, SoundSource.PLAYERS, 0.8f, 1f);
            return false;
        }
        return true;
    }

    static int usesLeft(ItemStack held) {
        return tag(held).getBoolean("infinite") ? Integer.MAX_VALUE : held.getMaxDamage() - held.getDamageValue();
    }

    /** Only an Advisor may have the village's own buildings taken down. */
    private static boolean mayTake(ServerLevel level, BlockPos bell, ServerPlayer p, BlockPos pos) {
        return Houses.advisor(level, bell, p) || !Repairs.villagePiece(level, pos);
    }

    static final String[] SHAPES = {"Box", "Line", "Sphere"};

    private static List<Component> lore(boolean infinite) {
        return List.of(
                Component.literal("Right-click where it starts, then where it ends,").withStyle(ChatFormatting.GRAY),
                Component.literal("to mark blocks for the village to take down.").withStyle(ChatFormatting.GRAY),
                Component.literal("Sneak + scroll: box, line or sphere.").withStyle(ChatFormatting.GRAY),
                Component.literal("Sneak-click to start unmarking instead.").withStyle(ChatFormatting.GRAY),
                Component.literal("What comes down goes to the Supplies chest.").withStyle(ChatFormatting.GRAY),
                Component.literal(infinite ? "Never wears out." : "Each block marked uses it up a little.")
                        .withStyle(ChatFormatting.DARK_GRAY));
    }

    static void init() {
        Net.on("decscroll", (p, choice, text, t) -> turnShape(p, "-1".equals(choice) ? -1 : 1));
    }

    /** Sneak + scroll: the tool's next or previous shape. */
    static void turnShape(ServerPlayer p, int d) {
        ItemStack held = p.getMainHandItem();
        if (!isTool(held)) {
            return;
        }
        int shape = Math.floorMod(tag(held).getInt("shape") + d, SHAPES.length);
        setTag(held, x -> x.putInt("shape", shape));
        held.set(DataComponents.CUSTOM_NAME, Component.literal("Deconstruction Marker · " + SHAPES[shape])
                .setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        held.set(DataComponents.LORE, new ItemLore(lore(tag(held).getBoolean("infinite"))));
    }

    /**
     * The blocks of a shape from a to b: the box between them, the line from one to the other, or the sphere around a
     * reaching b. Null when it would hold more than cap blocks.
     */
    static List<BlockPos> shape(BlockPos a, BlockPos b, int shape, int cap) {
        List<BlockPos> out = new ArrayList<>();
        int dx = b.getX() - a.getX(), dy = b.getY() - a.getY(), dz = b.getZ() - a.getZ();
        if (shape == 1) {
            int n = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
            Set<BlockPos> seen = new java.util.LinkedHashSet<>();
            for (int i = 0; i <= n; i++) {
                double f = n == 0 ? 0 : (double) i / n;
                seen.add(a.offset((int) Math.round(dx * f), (int) Math.round(dy * f), (int) Math.round(dz * f)));
            }
            out.addAll(seen);
        } else if (shape == 2) {
            double r = Math.sqrt(dx * dx + dy * dy + dz * dz), lim = (r + 0.5) * (r + 0.5);
            if (4.19 * Math.pow(r + 0.5, 3) > cap) {
                return null;
            }
            int R = (int) Math.ceil(r);
            for (int x = -R; x <= R; x++) {
                for (int y = -R; y <= R; y++) {
                    for (int z = -R; z <= R; z++) {
                        if (x * x + y * y + z * z <= lim) {
                            out.add(a.offset(x, y, z));
                        }
                    }
                }
            }
        } else {
            if ((long) (Math.abs(dx) + 1) * (Math.abs(dy) + 1) * (Math.abs(dz) + 1) > cap) {
                return null;
            }
            for (BlockPos q : BlockPos.betweenClosed(a, b)) {
                out.add(q.immutable());
            }
        }
        return out;
    }

    /** Takes these spots out of the deconstruction jobs; how many were marked. */
    private static int unmarkDecon(Plan pl, Set<String> keys) {
        int n = 0;
        for (Job j : new ArrayList<>(pl.jobs)) {
            if (!j.kind.equals("decon")) {
                continue;
            }
            int before = j.tasks.size();
            j.tasks.removeIf(x -> keys.contains(key(x.pos())));
            int gone = before - j.tasks.size();
            if (gone == 0) {
                continue;
            }
            n += gone;
            j.total -= gone;
            j.all.removeIf(c -> keys.contains(c[0] + "," + c[1] + "," + c[2]));
            if (j.tasks.isEmpty() && j.done == 0) {
                pl.jobs.remove(j);
            }
        }
        return n;
    }

    /**
     * The Deconstruction Marker, like the Pathway and Palisade Framers: a click where it starts, a click where it ends (the
     * same block twice for one block), in the tool's shape (box, line or sphere: sneak + scroll). Starting with a
     * sneak-click unmarks instead.
     */
    static void onRightClickBlock(PlayerInteractEvent.RightClickBlock e) {
        ItemStack held = e.getItemStack();
        if (!isTool(held)) {
            return;
        }
        if (e.getLevel().getBlockState(e.getPos()).getBlock() instanceof net.minecraft.world.level.block.BellBlock) {
            return; // the bell opens the Ledger, whatever's in hand
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (!(e.getLevel() instanceof ServerLevel level) || !(e.getEntity() instanceof ServerPlayer p)
                || e.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        BlockPos at = e.getPos();
        BlockPos bell = toolBell(level, p, held, at, "blocks for villagers to take down");
        if (bell == null) {
            return;
        }
        Plan pl = plan(Builds.vkey(level, bell));
        var t = tag(held);
        int shape = Math.floorMod(t.getInt("shape"), SHAPES.length);
        if (!t.contains("cx")) {
            boolean rm = p.isSecondaryUseActive();
            setTag(held, x -> {
                x.putInt("cx", at.getX());
                x.putInt("cy", at.getY());
                x.putInt("cz", at.getZ());
                x.putBoolean("rm", rm);
            });
            say(p, (rm ? "Unmarking: " : "") + (shape == 2 ? "the sphere's centre here: ~~click how far it reaches.~~"
                    : "the " + SHAPES[shape].toLowerCase() + " starts here: ~~click where it ends (here again for one block).~~"),
                    rm ? ChatFormatting.GRAY : ChatFormatting.GOLD);
            return;
        }
        BlockPos c = new BlockPos(t.getInt("cx"), t.getInt("cy"), t.getInt("cz"));
        boolean rm = t.getBoolean("rm");
        setTag(held, x -> {
            x.remove("cx");
            x.remove("cy");
            x.remove("cz");
            x.remove("rm");
        });
        int max = Math.max(1, LifeSettings.get().deconMaxArea);
        List<BlockPos> area = shape(c, at, shape, max * 4);
        if (area == null) {
            say(p, "That's too big a " + SHAPES[shape].toLowerCase() + ". Mark it in parts.", ChatFormatting.RED);
            return;
        }
        if (rm) {
            Set<String> keys = new HashSet<>();
            for (BlockPos q : area) {
                keys.add(key(q));
            }
            int n = unmarkDecon(pl, keys);
            say(p, n > 0 ? "Unmarked [[" + n + "]]" + (n == 1 ? " block." : " blocks.") : "Nothing was marked there.",
                    n > 0 ? ChatFormatting.GOLD : ChatFormatting.GRAY);
            LifeState.save();
            return;
        }
        int left = usesLeft(held);
        List<Task> tasks = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        int refused = 0;
        for (BlockPos q : area) {
            if (tasks.size() >= Math.min(max, left)) {
                break;
            }
            BlockState s = level.getBlockState(q);
            if (!removable(level, q, s) && !pl.placed.containsKey(key(q)) || !reach(level, bell, q)) {
                continue;
            }
            if (!mayTake(level, bell, p, q)) {
                refused++;
                continue;
            }
            tasks.add(new Task(q, "", true, false));
            keys.add(key(q));
        }
        if (tasks.isEmpty()) {
            BlockState s = level.getBlockState(at);
            say(p, refused > 0 ? "Only an Advisor may have the village's buildings taken down."
                    : area.size() == 1 && s.hasBlockEntity() ? "Empty and take that one down yourself."
                    : "Nothing there to take down.", ChatFormatting.RED);
            return;
        }
        unmark(pl, keys);
        Job j = null;
        if (area.size() == 1) {
            // single blocks gather into one job, until the air is clicked
            int cur = t.getInt("job");
            for (Job x : pl.jobs) {
                if (x.id == cur && x.kind.equals("decon") && !x.tasks.isEmpty()) {
                    j = x;
                }
            }
        }
        if (j != null) {
            j.tasks.addAll(tasks);
            for (Task k : tasks) {
                j.all.add(new int[] {k.x, k.y, k.z});
            }
            j.total += tasks.size();
        } else {
            String label = area.size() == 1 ? "Blocks" : shape == 1 ? "Line of " + area.size()
                    : shape == 2 ? "Sphere (" + Math.round(Math.sqrt(c.distSqr(at))) + " across " + area.size() + ")"
                    : "Area " + (Math.abs(c.getX() - at.getX()) + 1) + "×" + (Math.abs(c.getY() - at.getY()) + 1) + "×"
                            + (Math.abs(c.getZ() - at.getZ()) + 1);
            if (shape == 2) {
                label = "Sphere, radius " + Math.round(Math.sqrt(c.distSqr(at)));
            }
            j = newJob(pl, "decon", label, tasks);
            int id = j.id;
            if (area.size() == 1) {
                setTag(held, x -> x.putInt("job", id));
            } else {
                setTag(held, x -> x.remove("job"));
            }
        }
        boolean ok = wear(level, p, held, tasks.size());
        say(p, "Marked [[" + tasks.size() + "]]" + (tasks.size() == 1 ? " block" : " blocks") + " to take down"
                + (refused > 0 ? " (!!" + refused + " of the village's own left!!: ~~Advisors only~~)" : "")
                + (ok ? "." : "; the tool is !!worn out!!."), ChatFormatting.GOLD);
        LifeState.save();
    }

    static void onRightClickItem(PlayerInteractEvent.RightClickItem e) {
        if (!isTool(e.getItemStack())) {
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (e.getEntity() instanceof ServerPlayer p) {
            boolean had = tag(e.getItemStack()).contains("cx");
            setTag(e.getItemStack(), x -> {
                x.remove("job");
                x.remove("cx");
                x.remove("cy");
                x.remove("cz");
                x.remove("rm");
            });
            say(p, had ? "Start cleared." : "~~The next block you mark starts a new job.~~", ChatFormatting.GOLD);
        }
    }

    /** The elder sells Deconstruction Markers (and the palisade tools). */
    static void onInteract(PlayerInteractEvent.EntityInteract e) {
        if (e.isCanceled() || e.getLevel().isClientSide() || e.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        ServerLevel level = (ServerLevel) e.getLevel();
        if (e.getTarget() instanceof net.minecraft.world.entity.npc.AbstractVillager av) {
            ModItems.upgradeOffers(av.getOffers());
        }
        int hammerPrice = Math.max(1, LifeSettings.get().hammerPrice);
        if (e.getTarget() instanceof net.minecraft.world.entity.npc.WanderingTrader wt) {
            if (wt.getOffers().stream().noneMatch(o -> isHammer(o.getResult()))) {
                wt.getOffers().add(new MerchantOffer(new ItemCost(Items.EMERALD, hammerPrice), hammer(), 2, 1, 0.05f));
            }
            return;
        }
        if (!(e.getTarget() instanceof Villager v) || v.isBaby() || Elder.elderOf(v) == null) {
            return;
        }
        var offers = v.getOffers();
        // one Palisade Framer (the Wall, Window and Gate tools of before come off)
        offers.removeIf(o -> Palisades.isTool(o.getResult()) && !Palisades.kindOf(o.getResult()).equals("palisade"));
        boolean decon = false, pal = false, ham = false;
        for (MerchantOffer o : offers) {
            decon |= isTool(o.getResult());
            pal |= Palisades.isTool(o.getResult());
            ham |= isHammer(o.getResult());
        }
        if (LifeSettings.get().palisades && !pal) {
            offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, Math.max(1, LifeSettings.get().palisadeToolPrice)),
                    Palisades.tool(level, "palisade", false, null), 3, 5, 0.05f));
        }
        if (!decon) {
            offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, Math.max(1, LifeSettings.get().deconToolPrice)),
                    tool(level, false, null), 3, 5, 0.05f));
        }
        if (!ham) {
            offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, hammerPrice), hammer(), 3, 5, 0.05f));
        }
        Seals.offer(level, v);
        if (e.getEntity() instanceof ServerPlayer sp) {
            Settlements.offerCharter(level, v, sp); // for whoever's opening the trades, by their standing
            Builds.offerStakes(level, v, sp);
        }
        // a jobless Elder: Minecraft would close the trades at once, so the Elder's tools open on their own
        if (v.getVillagerData().getProfession() == net.minecraft.world.entity.npc.VillagerProfession.NONE
                && !e.getEntity().isShiftKeyDown() && !v.getOffers().isEmpty() && !v.isSleeping()
                && !e.getItemStack().is(Items.NAME_TAG) && !e.getItemStack().is(Items.LEAD) && v.getTradingPlayer() == null) {
            e.setCanceled(true);
            e.setCancellationResult(net.minecraft.world.InteractionResult.SUCCESS);
            ElderShop.open(v, e.getEntity());
        }
    }

    // ---------------------------------------------------------------- the Ledger

    static int scheduled(ServerLevel level, BlockPos bell, String kind) {
        Plan pl = all().get(Builds.vkey(level, bell));
        if (pl == null) {
            return 0;
        }
        int n = 0;
        for (Job j : pl.jobs) {
            if (j.kind.equals(kind)) {
                n += j.tasks.size();
            }
        }
        return n;
    }

    /** The job rows of one kind, newest first. */
    static void jobRows(Plan pl, String kind, String prefix, List<Net.Row> out) {
        jobRows(pl, kind, prefix, out, false);
    }

    /** With camera: a view of the job's blocks (each outlined) in place of the inspect button. */
    static void jobRows(Plan pl, String kind, String prefix, List<Net.Row> out, boolean camera) {
        for (int i = pl.jobs.size() - 1; i >= 0; i--) {
            Job j = pl.jobs.get(i);
            if (!j.kind.equals(kind)) {
                continue;
            }
            int left = j.tasks.size();
            String state = left == 0 ? "Done" : j.done * 100 / Math.max(1, j.total) + "% done";
            Net.Row row = new Net.Row(j.label + " #" + j.id + " · " + j.total + (j.total == 1 ? " block" : " blocks"), state,
                    List.of(), left > 0 ? "Cancel" : "", prefix + "cancel:" + j.id, List.of(), List.of(),
                    camera ? "" : prefix + "show:" + j.id);
            out.add(camera ? row.withView(Net.view(j.all)) : row);
        }
    }

    /** Cancel/show for a job; true when handled. */
    static boolean jobAction(ServerPlayer p, Plan pl, String rest) {
        String[] f = rest.split(":");
        if (f.length < 2) {
            return false;
        }
        int id;
        try {
            id = Integer.parseInt(f[1]);
        } catch (NumberFormatException ex) {
            return false;
        }
        for (Job j : pl.jobs) {
            if (j.id != id) {
                continue;
            }
            if (f[0].equals("cancel")) {
                j.tasks.clear();
                j.total = j.done;
                if (j.done == 0) {
                    pl.jobs.remove(j);
                } else {
                    j.doneDay = p.level().getDayTime() / 24000L;
                }
                LifeState.save();
            } else if (f[0].equals("show")) {
                showJob(p, j);
                say(p, "Showing " + Msg.g(j.label.toLowerCase(java.util.Locale.ROOT) + " #" + j.id) + " for ten seconds.",
                        ChatFormatting.GOLD);
                return false;
            }
            return true;
        }
        return false;
    }

    static List<Net.Row> rows(ServerLevel level, BlockPos bell) {
        Plan pl = plan(Builds.vkey(level, bell));
        List<Net.Row> out = new ArrayList<>();
        int todo = scheduled(level, bell, "decon");
        out.add(new Net.Row("Scheduled: " + todo + (todo == 1 ? " block" : " blocks") + " to take down",
                pl.removed + " taken down so far"));
        out.add(new Net.Row("How to mark", "Deconstruction Marker: click blocks, or sneak-click two corners for an area",
                List.of("minecraft:golden_pickaxe"), "", ""));
        out.add(new Net.Row("What comes down goes to Supplies", Storehouse.slotsUsed(level, bell, Storehouse.SUPPLIES) + " of "
                + Storehouse.SIZE + " slots used", List.of("minecraft:chest"), "Open", "dec:store"));
        jobRows(pl, "decon", "dec:", out);
        return out;
    }

    static List<Net.Row> buttons(boolean advisor) {
        return List.of(new Net.Row("Get Deconstruction Marker", "", List.of(), "", "dec:tool"));
    }

    /** A Deconstruction page action; true to show the page again. */
    static boolean action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        String rest = action.substring("dec:".length());
        Plan pl = plan(Builds.vkey(level, bell));
        switch (rest) {
            case "store" -> {
                Storehouse.open(p, level, bell, Storehouse.SUPPLIES, Standing.placeName(level, bell) + ": Supplies");
                return false;
            }
            case "tool" -> {
                if (!Roles.can(level, bell, p, Roles.PLANNER)) {
                    return true;
                }
                ItemStack s = tool(level, true, Builds.vkey(level, bell));
                if (!p.getInventory().add(s)) {
                    p.drop(s, false);
                }
                say(p, "You have the village's [[Deconstruction Marker]].", ChatFormatting.GOLD);
                return false;
            }
            default -> {
                return jobAction(p, pl, rest);
            }
        }
    }
}
