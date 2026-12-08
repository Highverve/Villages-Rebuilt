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
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.TagParser;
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
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.Unbreakable;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import org.joml.Vector3f;

/**
 * Pathways: paths marked out with the Pathway Spade (click point to point; sneak-click two points to take a path up
 * again) are laid by the village's repair crews whenever there's nothing to mend. Each village has its path block
 * and slope block (stairs or slabs on one-block steps), a width, and a stock of blocks players supply; blocks on the
 * free lists (settings: pathBlocks, pathSlopeBlocks) cost nothing. A path waits when its blocks run out. Under every
 * laid block the original is remembered, so taking a path up puts the ground back as it was (and supplied blocks back
 * in stock). New buildings get a path from their door to the nearest street, and dark stretches get lamp posts.
 */
final class Paths {
    private Paths() {
    }

    static final String TOOL = "village_life_path_tool";

    /** One village's paths. */
    static final class Plan {
        String block = "", slope = "";
        int width = 1;
        boolean auto = true, lamps = true;
        Map<String, Integer> stock = new HashMap<>();
        List<Seg> segs = new ArrayList<>();
        int nextSeg = 1;
        /** "x,y,z" -> what was there before the path. */
        Map<String, Laid> laid = new HashMap<>();
    }

    static final class Seg {
        int id, total, done, sinceLamp;
        /** The day it was finished (-1 while not): finished paths leave the list at the next dawn. */
        long doneDay = -1;
        String label = "";
        boolean takeUp;
        /** Every cell, for showing it. */
        List<int[]> all = new ArrayList<>();
        /** Still to do. */
        List<Cell> cells = new ArrayList<>();
    }

    /** kind 0 = path block (in the ground), 1 = slope (on top of the lower ground), 2 = take up. */
    static final class Cell {
        int x, y, z, kind, facing = -1;

        Cell() {
        }

        Cell(BlockPos p, int kind, int facing) {
            x = p.getX();
            y = p.getY();
            z = p.getZ();
            this.kind = kind;
            this.facing = facing;
        }

        BlockPos pos() {
            return new BlockPos(x, y, z);
        }
    }

    static final class Laid {
        String orig, item = "";
        boolean supplied;
        /** Laid on a path a player marked (not one of the village's own streets): a house may go over it. */
        boolean player;
    }

    /** The village's own street (laid by the village, not marked by a player). */
    private static boolean villageSeg(Seg s) {
        return s != null && (s.label.startsWith("New street") || s.label.startsWith("Path to"));
    }

    private static final class Crew {
        UUID worker;
        Cell target;
        Seg seg;
        long start, nextAt;
    }

    private static final Map<String, Crew> CREWS = new HashMap<>();
    /** Players shown one path's cells (from the Ledger) until a game time. */
    private static final Map<UUID, Object[]> SHOW = new HashMap<>();
    private record Pick(String dim, BlockPos bell) {
    }

    private static final Map<UUID, Pick> PICKS = new HashMap<>();

    static void init() {
        Net.on("pathsave", (p, c, t, tg) -> saved(p, c));
    }

    static void clear() {
        CREWS.clear();
        SHOW.clear();
        PICKS.clear();
    }

    private static Map<String, Plan> all() {
        return LifeState.data.paths;
    }

    static Plan plan(String vk) {
        return all().computeIfAbsent(vk, k -> new Plan());
    }

    private static String key(BlockPos p) {
        return p.getX() + "," + p.getY() + "," + p.getZ();
    }

    private static BlockPos bellOf(ServerLevel level, String vk) {
        String dim = level.dimension().location().toString();
        if (!vk.startsWith(dim + "|")) {
            return null;
        }
        String[] c = vk.substring(dim.length() + 1).split(",");
        return new BlockPos(Integer.parseInt(c[0]), Integer.parseInt(c[1]), Integer.parseInt(c[2]));
    }

    /** A path laid here (any village)? Counts as a street for new paths and lamp posts. */
    static boolean laidAt(ServerLevel level, BlockPos p) {
        if (all().isEmpty()) {
            return false;
        }
        String dim = level.dimension().location().toString() + "|", k = key(p);
        for (var en : all().entrySet()) {
            if (en.getKey().startsWith(dim) && en.getValue().laid.containsKey(k)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- blocks

    private static Block block(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl == null || !BuiltInRegistries.BLOCK.containsKey(rl)) {
            return null;
        }
        return BuiltInRegistries.BLOCK.get(rl);
    }

    private static String itemId(Block b) {
        return BuiltInRegistries.ITEM.getKey(b.asItem()).toString();
    }

    private static String name(String id) {
        Block b = block(id);
        return b == null ? id : b.getName().getString();
    }

    /** The village's path block: chosen, or the street block of its style. */
    private static String pathBlock(ServerLevel level, BlockPos bell, Plan pl) {
        if (!pl.block.isEmpty() && block(pl.block) != null) {
            return pl.block;
        }
        return itemId(Builds.roadBlock(Builds.styleOf(level, bell)).getBlock());
    }

    private static boolean free(String id, boolean slope) {
        List<String> l = slope ? LifeSettings.get().pathSlopeBlocks : LifeSettings.get().pathBlocks;
        return l != null && l.contains(id) || !slope && (id.equals("minecraft:dirt_path") || id.equals("minecraft:smooth_sandstone"));
    }

    /** Can this be laid as a path (a plain, full block) or as a slope (stairs, slabs)? */
    private static boolean usable(Block b, boolean slope) {
        if (b == null || b == Blocks.AIR) {
            return false;
        }
        BlockState s = b.defaultBlockState();
        if (slope) {
            return b instanceof StairBlock || b instanceof SlabBlock;
        }
        return !s.hasBlockEntity() && !(b instanceof StairBlock) && !(b instanceof SlabBlock)
                && (s.isCollisionShapeFullBlock(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                        || b == Blocks.DIRT_PATH)
                && !(b instanceof net.minecraft.world.level.block.FallingBlock && b != Blocks.GRAVEL
                        && !s.is(BlockTags.SAND));
    }

    /** How many of this block can be laid now: plenty if it's free, else what's in stock. */
    private static int available(ServerLevel level, BlockPos bell, Plan pl, String id, boolean slope) {
        return free(id, slope) ? Integer.MAX_VALUE : Storehouse.count(level, bell, id) + pl.stock.getOrDefault(id, 0);
    }

    // ---------------------------------------------------------------- the tool

    static ItemStack tool(ServerLevel level, boolean infinite, String vk) {
        ItemStack s = new ItemStack(ModItems.PATHWAY_TOOL.get());
        s.set(DataComponents.CUSTOM_NAME, Component.literal("Pathway Spade")
                .setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        s.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Right-click the ground, point to point,").withStyle(ChatFormatting.GRAY),
                Component.literal("to mark a path for the village to lay.").withStyle(ChatFormatting.GRAY),
                Component.literal("Right-click the air to finish a path.").withStyle(ChatFormatting.GRAY),
                Component.literal("Sneak-click two points to take one up.").withStyle(ChatFormatting.GRAY),
                Component.literal(infinite ? "Never wears out." : "Each block marked uses it up a little.")
                        .withStyle(ChatFormatting.DARK_GRAY))));
        if (infinite) {
            s.set(DataComponents.UNBREAKABLE, new Unbreakable(false));
            level.registryAccess().registry(Registries.ENCHANTMENT)
                    .flatMap(r -> r.getHolder(Enchantments.INFINITY)).ifPresent(h -> s.enchant(h, 1));
        } else {
            s.set(DataComponents.MAX_DAMAGE, Math.max(1, LifeSettings.get().pathToolUses));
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

    private static net.minecraft.nbt.CompoundTag tag(ItemStack s) {
        CustomData cd = s.get(DataComponents.CUSTOM_DATA);
        return cd == null ? new net.minecraft.nbt.CompoundTag() : cd.copyTag();
    }

    private static void setTag(ItemStack s, java.util.function.Consumer<net.minecraft.nbt.CompoundTag> f) {
        CustomData.update(DataComponents.CUSTOM_DATA, s, f);
    }

    /** An action-bar notice: GOLD means white with markup (see {@link Msg}); other colours are plain text. */
    private static void say(ServerPlayer p, String msg, ChatFormatting c) {
        p.displayClientMessage(c == ChatFormatting.GOLD ? Msg.of(msg) : Component.literal(Msg.plain(msg)).withStyle(c), true);
    }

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
        var t = tag(held);
        String vk = t.getString("vk");
        BlockPos bell;
        if (vk.isEmpty()) {
            bell = Crimes.bell(level, e.getPos(), 64);
            if (bell == null) {
                say(p, "Use it in a village: it marks paths for villagers to lay.", ChatFormatting.RED);
                return;
            }
            bell = Crimes.main(level, bell);
            vk = Builds.vkey(level, bell);
            final String fvk = vk;
            setTag(held, x -> x.putString("vk", fvk));
        } else {
            bell = bellOf(level, vk);
            if (bell == null) {
                say(p, "This tool belongs to a village in another world.", ChatFormatting.RED);
                return;
            }
        }
        BlockPos at = e.getPos();
        if (!within(level, bell, at)) {
            say(p, "That's outside " + Standing.placeName(level, bell) + ".", ChatFormatting.RED);
            return;
        }
        boolean take = p.isSecondaryUseActive();
        String k = take ? "u" : "p";
        if (t.contains(k + "x")) {
            int ax = t.getInt(k + "x"), az = t.getInt(k + "z");
            if (ax == at.getX() && az == at.getZ()) {
                return; // the same point again (a held right-click)
            }
            Plan pl = plan(vk);
            if (take) {
                int n = takeUp(level, pl, ax, az, at.getX(), at.getZ());
                setTag(held, x -> {
                    x.remove("ux");
                    x.remove("uz");
                });
                say(p, n == 0 ? "There's no path there to take up." : "Marked [[" + n + "]]" + (n == 1 ? " block" : " blocks")
                        + " to take up.", n == 0 ? ChatFormatting.GRAY : ChatFormatting.GOLD);
                LifeState.save();
                return;
            }
            boolean infinite = t.getBoolean("infinite");
            int left = infinite ? Integer.MAX_VALUE : held.getMaxDamage() - held.getDamageValue();
            Seg s = lay(level, bell, pl, ax, az, at.getX(), at.getZ(), left, "Path");
            if (s == null) {
                say(p, "Nothing there to lay a path on (only open, natural ground).", ChatFormatting.RED);
                return;
            }
            setTag(held, x -> {
                x.putInt("px", at.getX());
                x.putInt("pz", at.getZ());
            });
            if (!infinite) {
                int used = s.total;
                held.setDamageValue(held.getDamageValue() + used);
                if (held.getDamageValue() >= held.getMaxDamage()) {
                    held.shrink(1);
                    level.playSound(null, p.blockPosition(), SoundEvents.ITEM_BREAK, SoundSource.PLAYERS, 0.8f, 1f);
                    say(p, "Marked [[" + used + "]] blocks; the [[Pathway Spade]] is !!worn out!!.", ChatFormatting.GOLD);
                    LifeState.save();
                    return;
                }
            }
            say(p, "Marked [[" + s.total + "]]" + (s.total == 1 ? " block" : " blocks")
                    + ". ~~Click the next point, or the air to finish.~~",
                    ChatFormatting.GOLD);
            LifeState.save();
        } else {
            setTag(held, x -> {
                x.putInt(k + "x", at.getX());
                x.putInt(k + "z", at.getZ());
            });
            say(p, take ? "Taking up a path: ~~sneak-click where it ends.~~" : "The path starts here: ~~click the next point.~~",
                    ChatFormatting.GOLD);
        }
    }

    static void onRightClickItem(PlayerInteractEvent.RightClickItem e) {
        if (!isTool(e.getItemStack())) {
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (!(e.getEntity() instanceof ServerPlayer p)) {
            return;
        }
        var t = tag(e.getItemStack());
        if (t.contains("px") || t.contains("ux")) {
            setTag(e.getItemStack(), x -> {
                x.remove("px");
                x.remove("pz");
                x.remove("ux");
                x.remove("uz");
            });
            say(p, "**Path finished.**", ChatFormatting.GOLD);
        }
    }

    static boolean within(ServerLevel level, BlockPos bell, BlockPos at) {
        Settlements.Settlement st = Settlements.wall(level, bell);
        double far = Math.hypot(at.getX() - bell.getX(), at.getZ() - bell.getZ());
        int r = st != null ? st.radius : LifeSettings.get().villageRadius;
        if (st != null && st.wallR > 0) {
            // inside the wall, or through one of its gateways (and a little way out, to meet the road beyond)
            return far <= r && (Builds.inWall(st, bell, at.getX(), at.getZ(), 2)
                    || Builds.inWall(st, bell, at.getX(), at.getZ(), -3) && Palisades.nearGate(level, bell, at.getX(), at.getZ(), 3));
        }
        return far <= r;
    }

    // ---------------------------------------------------------------- marking

    /** The columns from a to b, each step to a side-neighbour, so a path never connects only at corners. */
    private static List<int[]> line(int ax, int az, int bx, int bz) {
        List<int[]> out = new ArrayList<>();
        int nx = Math.abs(bx - ax), nz = Math.abs(bz - az), sx = Integer.signum(bx - ax), sz = Integer.signum(bz - az);
        int x = ax, z = az;
        out.add(new int[] {x, z});
        for (int ix = 0, iz = 0; ix < nx || iz < nz;) {
            if ((0.5 + ix) / nx < (0.5 + iz) / nz) {
                x += sx;
                ix++;
            } else {
                z += sz;
                iz++;
            }
            out.add(new int[] {x, z});
        }
        return out;
    }

    private static int[] laneOffsets(int width) {
        return width >= 3 ? new int[] {-1, 0, 1} : width == 2 ? new int[] {0, 1} : new int[] {0};
    }

    /** The ground of a column, if a path may go there: natural ground (or a path of ours), nothing built. */
    private static BlockPos ground(ServerLevel level, BlockPos bell, Plan pl, int x, int z) {
        BlockPos gate = Palisades.gateGround(level, bell, x, z);
        if (gate != null && !Builds.inside(level, gate)) {
            return gate; // under a gateway of the palisade
        }
        BlockPos g = Builds.groundAtPublic(level, x, z);
        BlockState s = level.getBlockState(g);
        if (pl.laid.containsKey(key(g))) {
            return g;
        }
        if (s.isAir() || !s.getFluidState().isEmpty() || Builds.inside(level, g)
                || LifeState.data.playerPlaced.contains(Repairs.key(level, g))
                || LifeState.data.placedBlocks.contains(Repairs.key(level, g))) {
            return null;
        }
        return Builds.groundOk(level, g, s) ? g : null;
    }

    private static int dirIndex(int dx, int dz) {
        return dz < 0 ? 0 : dx > 0 ? 1 : dz > 0 ? 2 : 3; // north, east, south, west
    }

    private static Direction dir(int i) {
        return switch (i) {
            case 0 -> Direction.NORTH;
            case 1 -> Direction.EAST;
            case 2 -> Direction.SOUTH;
            default -> Direction.WEST;
        };
    }

    /** Marks a path from a to b (at most {@code limit} blocks). Null if there's nowhere on the way to lay one. */
    static Seg lay(ServerLevel level, BlockPos bell, Plan pl, int ax, int az, int bx, int bz, int limit, String label) {
        List<int[]> center = line(ax, az, bx, bz);
        int max = Math.max(4, LifeSettings.get().pathMaxLength);
        if (center.size() > max) {
            center = center.subList(0, max);
        }
        boolean alongX = Math.abs(bx - ax) >= Math.abs(bz - az);
        Set<String> pending = new HashSet<>();
        for (Seg s : pl.segs) {
            for (Cell c : s.cells) {
                pending.add(key(c.pos()));
            }
        }
        String want = pathBlock(level, bell, pl);
        Seg seg = new Seg();
        for (int off : laneOffsets(pl.width)) {
            List<BlockPos> lane = new ArrayList<>();
            for (int[] c : center) {
                int x = c[0] + (alongX ? 0 : off), z = c[1] + (alongX ? off : 0);
                if ((label.startsWith("New street") || label.startsWith("Path to")) && Palisades.handAt(level, x, z)
                        && Palisades.gateGround(level, bell, x, z) == null) {
                    Palisades.giveWay(level, x, z); // the village's street goes through a player's palisade
                }
                BlockPos g = within(level, bell, new BlockPos(x, bell.getY(), z)) ? ground(level, bell, pl, x, z) : null;
                lane.add(g);
                if (g == null || pending.contains(key(g))) {
                    continue;
                }
                Laid l = pl.laid.get(key(g));
                if (l != null && l.item.equals(want)) {
                    continue; // already this path
                }
                if (l == null && block(want) != null && level.getBlockState(g).is(block(want))) {
                    continue; // already the path block (a street laid on the spot)
                }
                seg.cells.add(new Cell(g, 0, -1));
                pending.add(key(g));
            }
            if (pl.slope.isEmpty()) {
                continue;
            }
            for (int i = 0; i + 1 < lane.size(); i++) {
                BlockPos a = lane.get(i), b = lane.get(i + 1);
                if (a == null || b == null || Math.abs(a.getY() - b.getY()) != 1) {
                    continue;
                }
                BlockPos low = a.getY() < b.getY() ? a : b, high = low == a ? b : a;
                BlockPos at = low.above();
                BlockState here = level.getBlockState(at), over = level.getBlockState(at.above());
                if (!(here.isAir() || here.is(BlockTags.REPLACEABLE) || pl.laid.containsKey(key(at)))
                        || !(over.isAir() || over.is(BlockTags.REPLACEABLE)) || pending.contains(key(at))) {
                    continue;
                }
                seg.cells.add(new Cell(at, 1, dirIndex(high.getX() - low.getX(), high.getZ() - low.getZ())));
                pending.add(key(at));
            }
        }
        if (seg.cells.isEmpty()) {
            return null;
        }
        if (seg.cells.size() > limit) {
            seg.cells = new ArrayList<>(seg.cells.subList(0, Math.max(0, limit)));
        }
        seg.id = pl.nextSeg++;
        seg.label = label;
        seg.total = seg.cells.size();
        for (Cell c : seg.cells) {
            seg.all.add(new int[] {c.x, c.y, c.z});
        }
        pl.segs.add(seg);
        trim(pl);
        return seg;
    }

    /** Marks every laid path block in the columns from a to b (the village's path width) to be taken up. */
    private static int takeUp(ServerLevel level, Plan pl, int ax, int az, int bx, int bz) {
        Set<Long> cols = new HashSet<>();
        boolean alongX = Math.abs(bx - ax) >= Math.abs(bz - az);
        for (int[] c : line(ax, az, bx, bz)) {
            for (int off : laneOffsets(Math.max(pl.width, 1))) {
                int x = c[0] + (alongX ? 0 : off), z = c[1] + (alongX ? off : 0);
                cols.add(((long) x << 32) ^ (z & 0xFFFFFFFFL));
            }
        }
        // anything still waiting to be laid there is just forgotten
        for (Seg s : pl.segs) {
            int before = s.cells.size();
            s.cells.removeIf(c -> c.kind != 2 && cols.contains(((long) c.x << 32) ^ (c.z & 0xFFFFFFFFL)));
            s.total -= before - s.cells.size();
        }
        Seg seg = new Seg();
        seg.takeUp = true;
        for (String k : pl.laid.keySet()) {
            String[] f = k.split(",");
            int x = Integer.parseInt(f[0]), y = Integer.parseInt(f[1]), z = Integer.parseInt(f[2]);
            if (cols.contains(((long) x << 32) ^ (z & 0xFFFFFFFFL))) {
                Cell c = new Cell(new BlockPos(x, y, z), 2, -1);
                seg.cells.add(c);
                seg.all.add(new int[] {x, y, z});
            }
        }
        pl.segs.removeIf(s -> !s.takeUp && s.cells.isEmpty() && s.done == 0);
        if (seg.cells.isEmpty()) {
            return 0;
        }
        seg.id = pl.nextSeg++;
        seg.label = "Taking up a path";
        seg.total = seg.cells.size();
        pl.segs.add(seg);
        trim(pl);
        return seg.total;
    }

    /** Keeps the list short: finished paths beyond the last dozen are forgotten. */
    private static void trim(Plan pl) {
        int finished = 0;
        for (int i = pl.segs.size() - 1; i >= 0; i--) {
            if (pl.segs.get(i).cells.isEmpty() && ++finished > 12) {
                pl.segs.remove(i);
            }
        }
    }

    /**
     * A new building's door: a path from just outside it to the nearest street or path, if the village wants that.
     * False when it doesn't (or there's no street near), so the builders lay their own short stub instead.
     */
    static boolean connect(ServerLevel level, BlockPos bell, BlockPos start, String what) {
        if (!LifeSettings.get().pathways) {
            return false;
        }
        String vk = Builds.vkey(level, bell);
        Plan pl = plan(vk);
        if (!pl.auto) {
            return false;
        }
        BlockPos target = null;
        for (int r = 2; r <= 24 && target == null; r++) {
            for (int dx = -r; dx <= r && target == null; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
                        continue;
                    }
                    BlockPos g = Builds.groundAtPublic(level, start.getX() + dx, start.getZ() + dz);
                    if (Builds.isRoad(level, g)) {
                        target = g;
                        break;
                    }
                }
            }
        }
        if (target == null) {
            return false;
        }
        Seg s = lay(level, bell, pl, start.getX(), start.getZ(), target.getX(), target.getZ(), Integer.MAX_VALUE,
                "Path to " + what);
        LifeState.save();
        return s != null;
    }

    // ---------------------------------------------------------------- laying

    static void tick(MinecraftServer srv) {
        if (!LifeSettings.get().pathways || all().isEmpty()) {
            return;
        }
        int t = srv.getTickCount();
        if (t % 10 == 0) {
            show(srv);
        }
        if (t % 100 == 0) {
            sweep(srv);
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
                if (!vk.startsWith(dim) || pl.segs.stream().allMatch(s -> s.cells.isEmpty())) {
                    continue;
                }
                BlockPos bell = bellOf(level, vk);
                if (bell == null) {
                    continue;
                }
                boolean off = tod < 1000 || tod > Threats.workEnd(level, bell) || level.isRainingAt(bell.above(2));
                if (off && Settlements.dayOne(level, bell)) {
                    off = false; // a new village's first day: the work goes on, rain or dark
                }
                if (off || !level.hasChunkAt(bell)
                        || Events.gathering(level, bell) || Repairs.pending(level, bell) > 0
                        || level.getNearestPlayer(bell.getX(), bell.getY(), bell.getZ(), 128, false) == null) {
                    continue;
                }
                for (int c = 0; c < 3; c++) {
                    work(level, vk, bell, pl, c, now);
                }
            }
        }
    }

    /** At dawn, paths finished before today leave the list. */
    private static void sweep(MinecraftServer srv) {
        long today = srv.overworld().getDayTime() / 24000L;
        boolean changed = false;
        for (Plan pl : all().values()) {
            changed |= pl.segs.removeIf(s -> s.cells.isEmpty() && s.doneDay < today);
        }
        if (changed) {
            LifeState.save();
        }
    }

    /** Are there paths marked here not yet laid? */
    static boolean hasTasks(ServerLevel level, BlockPos bell) {
        Plan pl = all().get(Builds.vkey(level, Crimes.main(level, bell)));
        return pl != null && pl.segs.stream().anyMatch(s -> !s.cells.isEmpty());
    }

    /** A block of a path a player marked (not the village's own street). */
    static boolean playerPathAt(ServerLevel level, BlockPos p) {
        String dim = level.dimension().location().toString() + "|", k = key(p);
        for (var en : all().entrySet()) {
            Laid l = en.getKey().startsWith(dim) ? en.getValue().laid.get(k) : null;
            if (l != null) {
                return l.player;
            }
        }
        return false;
    }

    /** A house goes up over this ground: players' paths there are forgotten (and nothing more is laid there). */
    static void giveWay(ServerLevel level, int x0, int z0, int x1, int z1) {
        String dim = level.dimension().location().toString() + "|";
        boolean changed = false;
        for (var en : all().entrySet()) {
            if (!en.getKey().startsWith(dim)) {
                continue;
            }
            Plan pl = en.getValue();
            changed |= pl.laid.entrySet().removeIf(e -> {
                String[] f = e.getKey().split(",");
                int x = Integer.parseInt(f[0]), z = Integer.parseInt(f[2]);
                return e.getValue().player && x >= x0 && x <= x1 && z >= z0 && z <= z1;
            });
            for (Seg s : pl.segs) {
                changed |= s.cells.removeIf(c -> c.x >= x0 && c.x <= x1 && c.z >= z0 && c.z <= z1);
            }
        }
        if (changed) {
            LifeState.save();
        }
    }

    static boolean crewing(UUID id) {
        for (Crew c : CREWS.values()) {
            if (id.equals(c.worker)) {
                return true;
            }
        }
        return false;
    }

    private static boolean onCrew(UUID id, Crew self) {
        for (Crew c : CREWS.values()) {
            if (c != self && id.equals(c.worker)) {
                return true;
            }
        }
        return false;
    }

    private static boolean targeted(Cell cell, Crew self) {
        for (Crew c : CREWS.values()) {
            if (c != self && c.target == cell) {
                return true;
            }
        }
        return false;
    }

    private static boolean free(ServerLevel level, Villager v, Crew self) {
        return v.isAlive() && !v.isBaby() && !v.isSleeping() && !Social.busy(v) && !onCrew(v.getUUID(), self)
                && !Works.crewing(v.getUUID()) && Builds.doing(level, v.getUUID()) == null && !Repairs.mending(v.getUUID());
    }

    private static void work(ServerLevel level, String vk, BlockPos bell, Plan pl, int n, long now) {
        Crew w = CREWS.computeIfAbsent(vk + "#" + n, k -> new Crew());
        if (now < w.nextAt) {
            return;
        }
        Villager worker = w.worker != null && level.getEntity(w.worker) instanceof Villager v && free(level, v, w) ? v : null;
        String pathId = pathBlock(level, bell, pl);
        boolean pathOk = available(level, bell, pl, pathId, false) > 0,
                slopeOk = !pl.slope.isEmpty() && available(level, bell, pl, pl.slope, true) > 0;
        if (w.target == null || w.seg == null || !w.seg.cells.contains(w.target)) {
            w.target = null;
            BlockPos from = worker != null ? worker.blockPosition() : bell;
            Cell best = null;
            Seg bestSeg = null;
            for (Seg s : pl.segs) {
                for (Cell c : s.cells) {
                    if (c.kind == 0 && !pathOk || c.kind == 1 && !slopeOk || targeted(c, w)
                            || !level.hasChunkAt(c.pos())) {
                        continue;
                    }
                    if (best == null || from.distSqr(c.pos()) < from.distSqr(best.pos())) {
                        best = c;
                        bestSeg = s;
                    }
                }
            }
            if (best == null) {
                return;
            }
            w.target = best;
            w.seg = bestSeg;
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
        double d = worker.distanceToSqr(pos.getCenter());
        double hd = Math.hypot(worker.getX() - pos.getX() - 0.5, worker.getZ() - pos.getZ() - 0.5);
        if (d > 3.5 * 3.5 && (now - w.start < 100 || hd > 8 && now - w.start < 300)) {
            worker.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(pos, 0.55f, 2));
            return;
        }
        if (!Builds.clearSpot(level, pos.above())) {
            return;
        }
        worker.getNavigation().stop();
        worker.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new BlockPosTracker(pos));
        worker.swing(InteractionHand.MAIN_HAND);
        Cell c = w.target;
        Seg seg = w.seg;
        seg.cells.remove(c);
        seg.done++;
        if (seg.cells.isEmpty()) {
            seg.doneDay = level.getDayTime() / 24000L;
        }
        w.target = null;
        w.start = now;
        w.nextAt = now + Math.round(Math.max(5, LifeSettings.get().pathInterval) * Threats.slow(level, bell));
        BlockState placed = apply(level, bell, pl, c, pathId, seg);
        if (placed != null) {
            level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, placed), pos.getX() + 0.5, pos.getY() + 1,
                    pos.getZ() + 0.5, 8, 0.3, 0.2, 0.3, 0.05);
            level.playSound(null, pos, placed.getSoundType().getPlaceSound(), SoundSource.BLOCKS, 0.8f, 0.9f);
            if (c.kind == 0 && pl.lamps && ++seg.sinceLamp >= 8) {
                seg.sinceLamp = 0;
                Settlements.Settlement st = Settlements.ofBell(level, bell);
                Builds.lightAt(level, st != null ? st.style : Builds.styleOf(level, bell), Standing.placeName(level, bell),
                        List.of(pos));
            }
        }
        LifeState.save();
    }

    private static BlockState parse(ServerLevel level, String snbt) {
        try {
            return NbtUtils.readBlockState(level.holderLookup(Registries.BLOCK), TagParser.parseTag(snbt));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The Village Hammer: lays (or takes up) the marked cell here, or just above or below, at once. -1 if nothing's
     * marked there, 0 if it's waiting for blocks, 1 when done.
     */
    static int hammer(ServerLevel level, BlockPos bell, BlockPos at) {
        Plan pl = all().get(Builds.vkey(level, bell));
        if (pl == null) {
            return -1;
        }
        Cell best = null;
        Seg seg = null;
        for (Seg s : pl.segs) {
            for (Cell c : s.cells) {
                if (c.x == at.getX() && c.z == at.getZ() && Math.abs(c.y - at.getY()) <= 1
                        && (best == null || Math.abs(c.y - at.getY()) < Math.abs(best.y - at.getY()))) {
                    best = c;
                    seg = s;
                }
            }
        }
        if (best == null) {
            return -1;
        }
        String pathId = pathBlock(level, bell, pl);
        if (!canLay(level, bell, pl, best, pathId)) {
            return 0;
        }
        // the clicked block, then the nearest marked blocks around it (hammerPathBlocks in all)
        final Cell first = best;
        Map<Cell, Seg> segOf = new HashMap<>();
        for (Seg s : pl.segs) {
            for (Cell c : s.cells) {
                segOf.put(c, s);
            }
        }
        List<Cell> order = new ArrayList<>(segOf.keySet());
        order.remove(first);
        order.removeIf(c -> Math.hypot(c.x - first.x, c.z - first.z) > 8);
        order.sort(java.util.Comparator.comparingDouble(c -> Math.hypot(c.x - first.x, c.z - first.z)));
        order.add(0, first);
        int want = Math.max(1, LifeSettings.get().hammerPathBlocks), done = 0;
        for (Cell c : order) {
            if (done >= want) {
                break;
            }
            if (!canLay(level, bell, pl, c, pathId)) {
                continue;
            }
            Seg sg = segOf.get(c);
            sg.cells.remove(c);
            sg.done++;
            if (sg.cells.isEmpty()) {
                sg.doneDay = level.getDayTime() / 24000L;
            }
            BlockState placed = apply(level, bell, pl, c, pathId, sg);
            BlockPos pos = c.pos();
            if (placed != null) {
                level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, placed), pos.getX() + 0.5, pos.getY() + 1,
                        pos.getZ() + 0.5, 8, 0.3, 0.2, 0.3, 0.05);
                level.playSound(null, pos, placed.getSoundType().getPlaceSound(), SoundSource.BLOCKS, 0.9f, 0.9f);
            }
            done++;
        }
        LifeState.save();
        return done;
    }

    private static boolean canLay(ServerLevel level, BlockPos bell, Plan pl, Cell c, String pathId) {
        return !(c.kind == 0 && available(level, bell, pl, pathId, false) <= 0
                || c.kind == 1 && (pl.slope.isEmpty() || available(level, bell, pl, pl.slope, true) <= 0));
    }

    /** Into the storehouse (what doesn't fit is kept aside until there's room). */
    private static void give(ServerLevel level, BlockPos bell, Plan pl, String item, int n) {
        if (n > 0 && !item.isEmpty()) {
            int left = Storehouse.put(level, bell, item, n);
            if (left > 0) {
                pl.stock.merge(item, left, Integer::sum);
            }
        }
    }

    /** Lays (or takes up) one cell. Returns what's there now, or null if nothing happened. */
    private static BlockState apply(ServerLevel level, BlockPos bell, Plan pl, Cell c, String pathId, Seg seg) {
        BlockPos pos = c.pos();
        String k = key(pos);
        BlockState now = level.getBlockState(pos);
        if (c.kind == 2) {
            Laid l = pl.laid.remove(k);
            if (l == null) {
                return null;
            }
            Block b = block(l.item);
            if (b != null && now.is(b)) {
                BlockState orig = parse(level, l.orig);
                level.setBlock(pos, orig == null ? Blocks.DIRT.defaultBlockState() : orig, 3);
                if (l.supplied) {
                    give(level, bell, pl, l.item, 1);
                }
                return orig == null || orig.isAir() ? now : orig;
            }
            return null;
        }
        boolean slope = c.kind == 1;
        String id = slope ? pl.slope : pathId;
        Block b = block(id);
        if (b == null || !usable(b, slope) || available(level, bell, pl, id, slope) <= 0) {
            return null;
        }
        Laid old = pl.laid.get(k);
        if (slope) {
            if (!(now.isAir() || now.is(BlockTags.REPLACEABLE) || old != null)) {
                return null;
            }
        } else if (old == null && (now.isAir() || !now.getFluidState().isEmpty() || Builds.inside(level, pos)
                || !Builds.groundOk(level, pos, now))) {
            return null; // something's changed there
        }
        BlockState s = b.defaultBlockState();
        if (b instanceof StairBlock) {
            s = s.setValue(StairBlock.FACING, dir(Math.max(0, c.facing))).setValue(StairBlock.HALF, Half.BOTTOM);
        } else if (b instanceof SlabBlock) {
            s = s.setValue(SlabBlock.TYPE, SlabType.BOTTOM);
        }
        Laid l = new Laid();
        l.player = old != null ? old.player || seg != null && !villageSeg(seg) && !seg.label.startsWith("Refreshing")
                : seg != null && !villageSeg(seg);
        if (old != null) {
            l.orig = old.orig;
            if (old.supplied) {
                give(level, bell, pl, old.item, 1);
            }
        } else {
            l.orig = NbtUtils.writeBlockState(slope ? Blocks.AIR.defaultBlockState() : now).toString();
        }
        l.item = id;
        l.supplied = !free(id, slope);
        if (l.supplied && Storehouse.take(level, bell, id, 1) == 0) {
            pl.stock.merge(id, -1, Integer::sum);
            if (pl.stock.getOrDefault(id, 0) <= 0) {
                pl.stock.remove(id);
            }
        }
        if (!slope) {
            BlockState up = level.getBlockState(pos.above());
            if (up.is(BlockTags.REPLACEABLE) || up.is(BlockTags.FLOWERS) || up.is(BlockTags.SAPLINGS)
                    || up.getCollisionShape(level, pos.above()).isEmpty() && up.getFluidState().isEmpty() && !up.isAir()
                    && !up.hasBlockEntity()) {
                level.setBlock(pos.above(), Blocks.AIR.defaultBlockState(), 3);
            }
        }
        level.setBlock(pos, s, 3);
        pl.laid.put(k, l);
        return s;
    }

    /**
     * The block a street or door path is laid with on the spot: the village's chosen path block when the village has
     * it free, else its style's street block (a block that has to come from Supplies is laid later, by the crews).
     */
    static BlockState streetBlock(ServerLevel level, BlockPos bell, String style) {
        if (LifeSettings.get().pathways) {
            Plan pl = plan(Builds.vkey(level, bell));
            Block b = pl.block.isEmpty() ? null : block(pl.block);
            if (b != null && usable(b, false) && free(pl.block, false)) {
                return b.defaultBlockState();
            }
        }
        return Builds.roadBlock(style);
    }

    /** A street block laid on the spot in the chosen path block: it's the village's path from now on (a street, too). */
    static void laidOnSpot(ServerLevel level, BlockPos bell, BlockPos g, BlockState before, BlockState road) {
        Laid l = new Laid();
        l.orig = NbtUtils.writeBlockState(before).toString();
        l.item = itemId(road.getBlock());
        plan(Builds.vkey(level, bell)).laid.put(key(g), l);
    }

    /** A street just laid on the spot: the crews add the village's slopes on its steps (and a Supplies path block). */
    static void street(ServerLevel level, BlockPos bell, int ax, int az, int bx, int bz) {
        if (!LifeSettings.get().pathways || Roles.byPlayer(level, bell, Roles.WAYMASTER)) {
            return; // a player Waymaster lays the village's ways by hand
        }
        Plan pl = plan(Builds.vkey(level, bell));
        if (pl.slope.isEmpty() && free(pathBlock(level, bell, pl), false)) {
            return;
        }
        if (lay(level, bell, pl, ax, az, bx, bz, Integer.MAX_VALUE, "New street") != null) {
            LifeState.save();
        }
    }

    /** Outlines on every marked cell of this village's paths: gold to lay, red to take up. */
    static void outline(String vk, Outlines.Out out) {
        Plan pl = vk == null || vk.isEmpty() ? null : all().get(vk);
        if (pl == null) {
            return;
        }
        for (Seg s : pl.segs) {
            for (Cell c : s.cells) {
                out.add(c.x, c.y, c.z, c.kind == 2 ? Outlines.REMOVE : Outlines.PLACE);
            }
        }
    }

    /** Gold dust over marked cells for anyone holding a Pathway Spade, and over a path picked in the Ledger. */
    private static void show(MinecraftServer srv) {
        var dust = new DustParticleOptions(new Vector3f(0.95f, 0.75f, 0.3f), 1.0f);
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
                        level.sendParticles(p, dust, true, c[0] + 0.5, c[1] + 1.15, c[2] + 0.5, 1, 0.15, 0.05, 0.15, 0);
                    }
                }
            }
            ItemStack held = p.getMainHandItem();
            if (!isTool(held)) {
                continue;
            }
            var t = tag(held);
            String vk = t.getString("vk");
            Plan pl = vk.isEmpty() ? null : all().get(vk);
            int shown = 0;
            if (pl != null) {
                for (Seg s : pl.segs) {
                    for (Cell c : s.cells) {
                        if (shown > 300 || p.distanceToSqr(c.x + 0.5, c.y, c.z + 0.5) > 40 * 40) {
                            continue;
                        }
                        level.sendParticles(p, c.kind == 2 ? red : dust, true, c.x + 0.5, c.y + 1.15, c.z + 0.5, 1, 0.15,
                                0.05, 0.15, 0);
                        shown++;
                    }
                }
            }
            for (String k : new String[] {"p", "u"}) {
                if (t.contains(k + "x")) {
                    BlockPos g = Builds.groundAtPublic(level, t.getInt(k + "x"), t.getInt(k + "z"));
                    level.sendParticles(p, k.equals("p") ? ParticleTypes.HAPPY_VILLAGER : ParticleTypes.ANGRY_VILLAGER, true,
                            g.getX() + 0.5, g.getY() + 1.3, g.getZ() + 0.5, 2, 0.2, 0.2, 0.2, 0);
                }
            }
        }
    }

    // ---------------------------------------------------------------- trades

    /** The elder and masons sell Pathway Spades: offered to the player who talks trade with them. */
    static void onInteract(PlayerInteractEvent.EntityInteract e) {
        if (e.isCanceled() || !LifeSettings.get().pathways || e.getLevel().isClientSide()
                || !(e.getTarget() instanceof Villager v) || e.getHand() != InteractionHand.MAIN_HAND || v.isBaby()) {
            return;
        }
        VillagerProfession prof = v.getVillagerData().getProfession();
        if (prof == VillagerProfession.NONE || prof == VillagerProfession.NITWIT
                || prof != VillagerProfession.MASON && Elder.elderOf(v) == null) {
            return;
        }
        var offers = v.getOffers();
        for (MerchantOffer o : offers) {
            if (isTool(o.getResult())) {
                return;
            }
        }
        offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, Math.max(1, LifeSettings.get().pathToolPrice)),
                tool((ServerLevel) e.getLevel(), false, null), 3, 5, 0.05f));
    }

    // ---------------------------------------------------------------- the Ledger's Pathways page

    static List<Net.Row> rows(ServerLevel level, BlockPos bell) {
        String vk = Builds.vkey(level, bell);
        Plan pl = plan(vk);
        String pathId = pathBlock(level, bell, pl);
        List<Net.Row> out = new ArrayList<>();
        int todo = 0, slopes = 0, laid = pl.laid.size(), taking = 0;
        for (Seg s : pl.segs) {
            for (Cell c : s.cells) {
                if (c.kind == 2) {
                    taking++;
                } else if (c.kind == 1) {
                    slopes++;
                } else {
                    todo++;
                }
            }
        }
        out.add(new Net.Row("Scheduled: " + (todo + slopes) + (todo + slopes == 1 ? " block" : " blocks")
                + (taking > 0 ? ", " + taking + " to take up" : ""), laid + " laid so far"));
        int have = available(level, bell, pl, pathId, false);
        if (todo > 0 && have < todo) {
            out.add(new Net.Row("Waiting for " + (todo - have) + " more " + name(pathId),
                    "Add more to the Supplies chest, or choose another block", List.of(pathId), "", ""));
        }
        if (slopes > 0 && !pl.slope.isEmpty() && available(level, bell, pl, pl.slope, true) < slopes) {
            out.add(new Net.Row("Waiting for " + (slopes - available(level, bell, pl, pl.slope, true)) + " more " + name(pl.slope),
                    "Add more to the Supplies chest, or choose another slope block", List.of(pl.slope), "", ""));
        }
        // the path block and the slope block, in one line: free, or from Supplies
        List<String> icons = new ArrayList<>(List.of(pathId));
        if (!pl.slope.isEmpty()) {
            icons.add(pl.slope);
        }
        out.add(new Net.Row("Paths and slopes", "Paths: " + (free(pathId, false) ? "Free" : "Supplies")
                + " • Slopes: " + (pl.slope.isEmpty() ? "None" : free(pl.slope, true) ? "Free" : "Supplies"), icons, "", ""));
        out.add(new Net.Row("Width: " + pl.width + (pl.width == 1 ? " block" : " blocks"), "For paths marked from now on",
                List.of(), "Change", "path:width"));
        out.add(new Net.Row("Paths to new buildings: " + (pl.auto ? "On" : "Off"),
                "A path from each new door to the nearest street", List.of(), pl.auto ? "Turn Off" : "Turn On", "path:auto"));
        out.add(new Net.Row("Lamp posts along paths: " + (pl.lamps ? "On" : "Off"), "Where a path runs dark", List.of(),
                pl.lamps ? "Turn Off" : "Turn On", "path:lamps"));
        Map<String, Integer> store = new java.util.LinkedHashMap<>();
        Storehouse.contents(level, bell).forEach((k, v) -> {
            if (usable(block(k), false) || usable(block(k), true)) {
                store.put(k, v);
            }
        });
        pl.stock.forEach((k, v) -> store.merge(k, v, Integer::sum));
        int stock = store.values().stream().mapToInt(Integer::intValue).sum();
        List<String> kinds = new ArrayList<>(store.keySet());
        out.add(new Net.Row("Storehouse: " + stock + (stock == 1 ? " block" : " blocks") + " for paths", kinds.isEmpty()
                ? "Put blocks in the Supplies chest" : String.join(", ", kinds.stream().map(k -> store.get(k) + " "
                        + name(k)).toList()), kinds.subList(0, Math.min(4, kinds.size())), "Open", "path:store"));
        for (int i = pl.segs.size() - 1; i >= 0; i--) {
            Seg s = pl.segs.get(i);
            int left = s.cells.size();
            String state = s.takeUp ? (left == 0 ? "Taken up" : (s.total - left) + " of " + s.total + " taken up")
                    : left == 0 ? "Done" : s.done * 100 / Math.max(1, s.total) + "% laid";
            out.add(new Net.Row(s.label + " #" + s.id + " · " + s.total + (s.total == 1 ? " block" : " blocks"), state,
                    List.of(), left > 0 ? "Cancel" : "", "path:cancel:" + s.id, List.of(), List.of(), "").withView(Net.view(s.all)));
        }
        return out;
    }

    private static boolean slopeItem(String id) {
        Block b = block(id);
        return b instanceof StairBlock || b instanceof SlabBlock;
    }

    /** Laid blocks that aren't the village's path (or slope) block any more, and aren't already being redone. */
    private static List<Cell> outdated(ServerLevel level, BlockPos bell, Plan pl) {
        String pathId = pathBlock(level, bell, pl);
        Set<String> pending = new HashSet<>();
        for (Seg s : pl.segs) {
            for (Cell c : s.cells) {
                pending.add(key(c.pos()));
            }
        }
        List<Cell> out = new ArrayList<>();
        for (var en : pl.laid.entrySet()) {
            if (pending.contains(en.getKey())) {
                continue;
            }
            String[] f = en.getKey().split(",");
            BlockPos pos = new BlockPos(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]));
            String item = en.getValue().item;
            if (!slopeItem(item)) {
                if (!item.equals(pathId)) {
                    out.add(new Cell(pos, 0, -1));
                }
            } else if (pl.slope.isEmpty()) {
                out.add(new Cell(pos, 2, -1)); // no slopes now: take them up
            } else if (!item.equals(pl.slope)) {
                int facing = -1;
                BlockState now = level.getBlockState(pos);
                if (now.getBlock() instanceof StairBlock) {
                    facing = switch (now.getValue(StairBlock.FACING)) {
                        case NORTH -> 0;
                        case EAST -> 1;
                        case SOUTH -> 2;
                        default -> 3;
                    };
                } else {
                    // a slab: the stairs face the path block it leads up to
                    for (int i = 0; i < 4 && facing < 0; i++) {
                        BlockPos n = pos.relative(dir(i));
                        Laid l = pl.laid.get(key(n));
                        if (l != null && !slopeItem(l.item)) {
                            facing = i;
                        }
                    }
                }
                out.add(new Cell(pos, 1, Math.max(0, facing)));
            }
        }
        return out;
    }

    static List<Net.Row> buttons(ServerLevel level, BlockPos bell, boolean advisor) {
        List<Net.Row> b = new ArrayList<>();
        b.add(new Net.Row("Change Blocks", "", List.of(), "", "path:block"));
        boolean stale = !outdated(level, bell, plan(Builds.vkey(level, bell))).isEmpty();
        b.add(new Net.Row("Refresh Pathways", "", List.of(), "", stale ? "path:refresh" : ""));
        b.add(new Net.Row("Get Pathway Spade", "", List.of(), "", "path:tool"));
        return b;
    }

    /** A Pathways action from the Ledger. True when the Ledger should be shown again (on the Pathways page). */
    static boolean action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        String vk = Builds.vkey(level, bell);
        Plan pl = plan(vk);
        String a = action.substring(5);
        switch (a) {
            case "block", "slope" -> {
                openEditor(level, bell, p);
                return false;
            }
            case "refresh" -> {
                List<Cell> cells = outdated(level, bell, pl);
                if (cells.isEmpty()) {
                    return true;
                }
                Seg seg = new Seg();
                seg.id = pl.nextSeg++;
                seg.label = "Refreshing paths";
                seg.cells = new ArrayList<>(cells);
                seg.total = cells.size();
                for (Cell c : cells) {
                    seg.all.add(new int[] {c.x, c.y, c.z});
                }
                pl.segs.add(seg);
                say(p, "The village will relay [[" + cells.size() + "]]" + (cells.size() == 1 ? " block" : " blocks")
                        + " with the new choice.", ChatFormatting.GOLD);
            }
            case "width" -> pl.width = pl.width % 3 + 1;
            case "auto" -> pl.auto = !pl.auto;
            case "lamps" -> pl.lamps = !pl.lamps;
            case "store" -> {
                Storehouse.open(p, level, bell, Storehouse.SUPPLIES, Standing.placeName(level, bell) + ": Supplies");
                return false;
            }
            case "reclaim" -> {
                int total = 0;
                for (var en : pl.stock.entrySet()) {
                    Item item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(en.getKey()));
                    int left = en.getValue();
                    total += left;
                    while (left > 0) {
                        int n = Math.min(left, item.getDefaultMaxStackSize());
                        ItemStack s = new ItemStack(item, n);
                        if (!p.getInventory().add(s)) {
                            p.drop(s, false);
                        }
                        left -= n;
                    }
                }
                pl.stock.clear();
                say(p, total == 0 ? "There's nothing in stock." : "Took back [[" + total + "]] blocks.", ChatFormatting.GOLD);
            }
            case "tool" -> {
                if (!Roles.can(level, bell, p, Roles.WAYMASTER)) {
                    return true;
                }
                ItemStack s = tool(level, true, vk);
                if (!p.getInventory().add(s)) {
                    p.drop(s, false);
                }
                say(p, "You have the village's [[Pathway Spade]].", ChatFormatting.GOLD);
            }
            default -> {
                if (a.startsWith("cancel:") || a.startsWith("show:")) {
                    int id;
                    try {
                        id = Integer.parseInt(a.substring(a.indexOf(':') + 1));
                    } catch (NumberFormatException ex) {
                        return true;
                    }
                    for (Seg s : pl.segs) {
                        if (s.id != id) {
                            continue;
                        }
                        if (a.startsWith("show:")) {
                            SHOW.put(p.getUUID(), new Object[] {new ArrayList<>(s.all), level.getGameTime() + 200});
                            say(p, "Showing " + Msg.g(s.label.toLowerCase(java.util.Locale.ROOT) + " #" + s.id) + " for ten seconds.",
                                    ChatFormatting.GOLD);
                            return false;
                        }
                        s.total -= s.cells.size();
                        s.cells.clear();
                    }
                    pl.segs.removeIf(s -> s.id == id && s.done == 0);
                }
            }
        }
        LifeState.save();
        return true;
    }

    /** The free blocks a path may be laid with here: the village's own street block, then the settings' lists. */
    private static List<String> freeBlocks(ServerLevel level, BlockPos bell) {
        List<String> out = new ArrayList<>();
        out.add(itemId(Builds.roadBlock(Builds.styleOf(level, bell)).getBlock()));
        for (String id : LifeSettings.get().pathBlocks) {
            if (usable(block(id), false) && !out.contains(id)) {
                out.add(id);
            }
        }
        for (String id : LifeSettings.get().pathSlopeBlocks) {
            if (usable(block(id), true) && !out.contains(id)) {
                out.add(id);
            }
        }
        return out;
    }

    /** What's in the storehouse (and supplied for paths) that could pave a path or a slope, with how many. */
    private static Map<String, Integer> stockBlocks(ServerLevel level, BlockPos bell, Plan pl) {
        Map<String, Integer> store = new java.util.LinkedHashMap<>(Storehouse.contents(level, bell));
        pl.stock.forEach((k, v) -> store.merge(k, v, Integer::sum));
        store.keySet().removeIf(id -> !usable(block(id), false) && !usable(block(id), true));
        return store;
    }

    /** The block picker (the one Palisades and Signage use): a Path slot and a Slope slot. */
    private static void openEditor(ServerLevel level, BlockPos bell, ServerPlayer p) {
        PICKS.put(p.getUUID(), new Pick(level.dimension().location().toString(), bell));
        Plan pl = plan(Builds.vkey(level, bell));
        List<String> free = freeBlocks(level, bell), stock = new ArrayList<>();
        for (var en : stockBlocks(level, bell, pl).entrySet()) {
            if (!free.contains(en.getKey())) {
                stock.add(en.getKey() + "=" + en.getValue());
            }
        }
        // selected = 2 tells the picker it's for paths
        Net.edit(p, new Net.Profiles(Standing.placeName(level, bell) + ": Path Blocks", 2, List.of(pl.block, pl.slope),
                List.of(free.get(0), ""), free, stock)); // defaults: the village's own street block, shown when the path slot is empty
    }

    private static void saved(ServerPlayer p, String choice) {
        Pick pk = PICKS.get(p.getUUID());
        if (pk == null || !(p.level() instanceof ServerLevel level) || !level.dimension().location().toString().equals(pk.dim())) {
            return;
        }
        if (!Roles.can(level, pk.bell(), p, Roles.WAYMASTER)) {
            say(p, "Only the Waymaster, an Advisor or the Elder may choose the path blocks.", ChatFormatting.RED);
            return;
        }
        String[] f = choice == null ? new String[0] : choice.split("\n", -1);
        if (f.length != 2) {
            return;
        }
        Plan pl = plan(Builds.vkey(level, pk.bell()));
        List<String> free = freeBlocks(level, pk.bell());
        Map<String, Integer> stock = stockBlocks(level, pk.bell(), pl);
        for (int i = 0; i < 2; i++) {
            boolean slope = i == 1;
            String id = f[i].trim();
            if (!id.isEmpty() && (!usable(block(id), slope) || !free.contains(id) && !stock.containsKey(id))) {
                say(p, name(id) + (usable(block(id), slope) ? " isn't free here and the storehouse has none."
                        : slope ? " can't make a slope: stairs or slabs only." : " can't pave a path."), ChatFormatting.RED);
                continue;
            }
            if (slope) {
                pl.slope = id;
            } else {
                pl.block = id.equals(free.get(0)) ? "" : id; // the village's own street block: keep it following the style
            }
        }
        LifeState.save();
        PICKS.remove(p.getUUID());
        Ledger.show(level, pk.bell(), p, Ledger.PATHWAYS);
    }
}
