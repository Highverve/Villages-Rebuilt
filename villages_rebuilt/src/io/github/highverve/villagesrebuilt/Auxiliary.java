package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.InfestedBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/**
 * Auxiliary structures: small things (up to 7x10x7) a player copies with the Auxiliary Marker into their own library of
 * designs, then has any village build with the Auxiliary Builder, block by block from its Supplies (statues, wall
 * stands, wells). The building itself goes through {@link Builds}, like a house.
 */
final class Auxiliary {
    private Auxiliary() {
    }

    static final String MARKER = "village_life_aux_marker", BUILDER = "village_life_aux_builder";
    static final int MAX_W = 11, MAX_H = 16, MAX_DESIGNS = 30, MAX_ORDERS = 5;
    /** The tool that copies a design, and the one that marks where a village builds one. */
    static final String MEASURER_NAME = "Auxiliary Measurer", MARKER_NAME = "Auxiliary Marker";

    /** Tools made before the rename take their new names when held. */
    static void refreshName(ItemStack s) {
        Component n = s.get(DataComponents.CUSTOM_NAME);
        String now = n == null ? "" : n.getString();
        if (isMarker(s) && !now.equals(MEASURER_NAME)) {
            s.set(DataComponents.CUSTOM_NAME, Component.literal(MEASURER_NAME)
                    .setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        } else if (isBuilder(s) && !now.startsWith(MARKER_NAME + " · ") && !PlanNotices.isPlan(s)) { // a Plans tool keeps its own
            Design d = find(Works.tag(s).getString("design"));
            if (d != null) {
                stamp(s, d);
            }
        }
    }

    /** A captured layout, its front toward -z (north). Cells: (y * sz + z) * sx + x, the palette index or -1. */
    static final class Design {
        String id = "", name = "", owner = "";
        int sx, sy, sz;
        List<String> palette = new ArrayList<>();
        int[] cells = new int[0];
        long made;
    }

    // ---------------------------------------------------------------- the Prison Cell (built in)

    /** The Prison Cell: in everyone's library, free to build, and part of the jail once it's up. The village's own too. */
    static final String CELL_ID = "prison_cell", CELL_NAME = "Prison Cell";

    static boolean isCell(Design d) {
        return d != null && CELL_ID.equals(d.id);
    }

    /** The Prison Cell as it's shown and marked: 4x4, a floor, iron bars round a 2x2 room two high, a roof. */
    static Design prisonCell() {
        return cellDesign("minecraft:cobblestone", new int[16], 0, 0);
    }

    /**
     * A Prison Cell of this block. {@code below} layers under the floor make up the hollows ({@code fill}: how many of
     * them each column, z * 4 + x, needs); {@code above} layers over the roof are cleared. The room is cleared too
     * (cave air: a design's plain air leaves whatever's there).
     */
    static Design cellDesign(String block, int[] fill, int below, int above) {
        Design d = new Design();
        d.id = CELL_ID;
        d.name = CELL_NAME;
        d.sx = 4;
        d.sz = 4;
        d.sy = below + 4 + above;
        d.palette = new ArrayList<>(List.of(block, "minecraft:iron_bars", "minecraft:cave_air"));
        d.cells = new int[d.sx * d.sy * d.sz];
        for (int y = 0; y < d.sy; y++) {
            for (int z = 0; z < 4; z++) {
                for (int x = 0; x < 4; x++) {
                    boolean ring = x == 0 || x == 3 || z == 0 || z == 3;
                    int k = y - below, c;
                    if (k < 0) {
                        c = y >= below - fill[z * 4 + x] ? 0 : -1;
                    } else {
                        c = k == 0 ? 0 : k <= 2 ? (ring ? 1 : 2) : k == 3 ? (ring ? 1 : 0) : 2;
                    }
                    d.cells[(y * d.sz + z) * d.sx + x] = c;
                }
            }
        }
        return d;
    }

    // ---------------------------------------------------------------- the library

    static List<Design> library(UUID player) {
        if (LifeState.data.designs == null) {
            LifeState.data.designs = new HashMap<>();
        }
        return LifeState.data.designs.computeIfAbsent(player.toString(), k -> new ArrayList<>());
    }

    static Design find(String id) {
        if (CELL_ID.equals(id)) {
            return prisonCell();
        }
        Design light = Lights.fromPlanId(id);
        if (light != null) {
            return light; // a Plans builder's light, in its village's look
        }
        if (LifeState.data.designs == null) {
            return null;
        }
        for (List<Design> l : LifeState.data.designs.values()) {
            for (Design d : l) {
                if (d.id.equals(id)) {
                    return d;
                }
            }
        }
        return null;
    }

    private static Design mine(ServerPlayer p, String id) {
        if (CELL_ID.equals(id)) {
            return prisonCell();
        }
        for (Design d : library(p.getUUID())) {
            if (d.id.equals(id)) {
                return d;
            }
        }
        return null;
    }

    static BlockState state(ServerLevel level, Design d, int i) {
        return Builds.parseState(level, d.palette.get(i));
    }

    /** The items a design takes, with how many (a door or bed counted once, a double slab twice). */
    static Map<String, Integer> materials(ServerLevel level, Design d) {
        Map<String, Integer> out = new LinkedHashMap<>();
        List<BlockState> pal = new ArrayList<>();
        for (int i = 0; i < d.palette.size(); i++) {
            pal.add(state(level, d, i));
        }
        for (int c : d.cells) {
            if (c < 0 || c >= pal.size()) {
                continue;
            }
            BlockState s = pal.get(c);
            String id = itemId(s);
            if (id != null) {
                out.merge(id, cost(s), Integer::sum);
            }
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(out.entrySet());
        sorted.sort((a, b) -> b.getValue() - a.getValue());
        Map<String, Integer> res = new LinkedHashMap<>();
        for (var en : sorted) {
            res.put(en.getKey(), en.getValue());
        }
        return res;
    }

    /** The item a block is built from, or null if it costs nothing (or has none). */
    static String itemId(BlockState s) {
        var item = s.getBlock().asItem();
        return item == Items.AIR ? null : BuiltInRegistries.ITEM.getKey(item).toString();
    }

    /** How many of its item a block takes: the second half of a door or bed comes with the first. */
    static int cost(BlockState s) {
        if (s.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && s.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
            return 0;
        }
        if (s.getBlock() instanceof BedBlock && s.getValue(BedBlock.PART) == BedPart.HEAD) {
            return 0;
        }
        if (s.getBlock() instanceof SlabBlock && s.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) {
            return 2;
        }
        return 1;
    }

    static int blocks(Design d) {
        int n = 0;
        for (int c : d.cells) {
            if (c >= 0) {
                n++;
            }
        }
        return n;
    }

    static String size(Design d) {
        return d.sx + " wide, " + d.sz + " deep, " + d.sy + " tall";
    }

    // ---------------------------------------------------------------- the tools

    static ItemStack marker() {
        ItemStack s = new ItemStack(ModItems.AUX_MARKER.get());
        s.set(DataComponents.CUSTOM_NAME, Component.literal(MEASURER_NAME)
                .setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        s.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Click two opposite corners, then a block").withStyle(ChatFormatting.GRAY),
                Component.literal("at the top, then one on the front side.").withStyle(ChatFormatting.GRAY),
                Component.literal("Right-click the air to save the design.").withStyle(ChatFormatting.GRAY),
                Component.literal("Sneak-right-click the air to start over.").withStyle(ChatFormatting.GRAY),
                Component.literal("Up to 11 wide, 11 deep, 16 tall.").withStyle(ChatFormatting.DARK_GRAY))));
        CustomData.update(DataComponents.CUSTOM_DATA, s, t -> t.putInt(MARKER, 1));
        return s;
    }

    static ItemStack builder(Design d) {
        ItemStack s = new ItemStack(ModItems.AUX_BUILDER.get());
        stamp(s, d);
        return s;
    }

    /** A builder for the village's lights only (a Plans notice's), in its look; worn down a light at a time. */
    static ItemStack lightBuilder(ServerLevel level, BlockPos main) {
        String id = Lights.planId(level, main);
        Design d = Lights.fromPlanId(id);
        ItemStack s = builder(d);
        Works.setTag(s, t -> t.putString("design", id));
        return s;
    }

    private static void stamp(ItemStack s, Design d) {
        s.set(DataComponents.CUSTOM_NAME, Component.literal(MARKER_NAME + " · " + d.name)
                .setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        s.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Shows where it would go. Sneak + scroll").withStyle(ChatFormatting.GRAY),
                Component.literal("up: next design; down: turn it.").withStyle(ChatFormatting.GRAY),
                Component.literal("Right-click to mark it for the village").withStyle(ChatFormatting.GRAY),
                Component.literal("to build from its Supplies. Sneak-right-").withStyle(ChatFormatting.GRAY),
                Component.literal("click a red block to unmark that one.").withStyle(ChatFormatting.GRAY),
                Component.literal(size(d)).withStyle(ChatFormatting.DARK_GRAY))));
        CustomData.update(DataComponents.CUSTOM_DATA, s, t -> {
            t.putInt(BUILDER, 1);
            t.putString("design", d.id);
        });
    }

    static boolean isMarker(ItemStack s) {
        CustomData cd = s.get(DataComponents.CUSTOM_DATA);
        return !s.isEmpty() && s.is(ModItems.AUX_MARKER.get()) || cd != null && cd.copyTag().contains(MARKER);
    }

    static boolean isBuilder(ItemStack s) {
        CustomData cd = s.get(DataComponents.CUSTOM_DATA);
        return cd != null && cd.copyTag().contains(BUILDER);
    }

    private static void give(ServerPlayer p, ItemStack s) {
        if (!p.getInventory().add(s)) {
            p.drop(s, false);
        }
    }

    // ---------------------------------------------------------------- marking (four clicks)

    private static final class Mark {
        String dim;
        final List<BlockPos> pts = new ArrayList<>();
        Direction front;
    }

    private static final Map<UUID, Mark> MARKS = new HashMap<>();
    /** Each player's extra quarter turns for the builder preview (sneak + scroll). */
    private static final Map<UUID, Integer> TURNS = new HashMap<>();
    /** Where a player asked to build, waiting for them to confirm. */
    private record Pending(String dim, String design, BlockPos origin, int rot) {
    }

    private static final Map<UUID, Pending> PENDING = new HashMap<>();

    static void init() {
        Net.on("auxname", (p, choice, text, t) -> named(p, choice, text));
        Net.on("auxrename", (p, choice, text, t) -> renamed(p, choice, text));
        Net.on("auxdelete", (p, choice, text, t) -> deleted(p, choice));
        Net.on("auxscroll", (p, choice, text, t) -> turn(p, "-1".equals(choice) ? -1 : 1));
        Builds.stakeInit();
    }

    static void clear() {
        MARKS.clear();
        TURNS.clear();
        PENDING.clear();
        RENAMING.clear();
        FREE.clear();
        FREE_AT.clear();
    }

    /** The marked box: x0, y0, z0, x1, y1, z1 (or null before two corners). */
    private static int[] box(Mark m) {
        if (m == null || m.pts.size() < 2) {
            return null;
        }
        BlockPos a = m.pts.get(0), b = m.pts.get(1);
        int y0 = Math.min(a.getY(), b.getY()), y1 = Math.max(a.getY(), b.getY());
        if (m.pts.size() >= 3) {
            y0 = Math.min(y0, m.pts.get(2).getY());
            y1 = Math.max(y1, m.pts.get(2).getY());
        }
        return new int[] {Math.min(a.getX(), b.getX()), y0, Math.min(a.getZ(), b.getZ()), Math.max(a.getX(), b.getX()), y1,
                Math.max(a.getZ(), b.getZ())};
    }

    static void onRightClickBlock(PlayerInteractEvent.RightClickBlock e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)) {
            return;
        }
        ItemStack held = e.getItemStack();
        if (isMarker(held)) {
            e.setCanceled(true);
            e.setCancellationResult(InteractionResult.SUCCESS);
            if (e.getHand() == InteractionHand.MAIN_HAND) {
                markClick(level, p, e.getPos(), e.getFace());
            }
        } else if (isBuilder(held)) {
            e.setCanceled(true);
            e.setCancellationResult(InteractionResult.SUCCESS);
            if (e.getHand() == InteractionHand.MAIN_HAND) {
                if (p.isSecondaryUseActive()) {
                    unmark(level, p, e.getPos(), e.getFace());
                } else {
                    order(level, p, held);
                }
            }
        }
    }

    static void onRightClickItem(PlayerInteractEvent.RightClickItem e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || !(e.getLevel() instanceof ServerLevel level)
                || e.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        ItemStack held = e.getItemStack();
        if (isMarker(held)) {
            e.setCanceled(true);
            e.setCancellationResult(InteractionResult.SUCCESS);
            Mark m = MARKS.get(p.getUUID());
            if (p.isSecondaryUseActive()) {
                MARKS.remove(p.getUUID());
                Works.say(p, "Marker cleared. ~~Click the first corner.~~", ChatFormatting.GOLD);
                return;
            }
            if (m == null || m.pts.size() < 4 || !level.dimension().location().toString().equals(m.dim)) {
                Works.say(p, next(m), ChatFormatting.GRAY);
                return;
            }
            if (library(p.getUUID()).size() >= MAX_DESIGNS) {
                Works.say(p, "Your library is full (" + MAX_DESIGNS + " designs). Delete one on the Ledger's Auxiliary page.",
                        ChatFormatting.RED);
                return;
            }
            named(p, "save", "");
        } else if (isBuilder(held)) {
            e.setCanceled(true);
            e.setCancellationResult(InteractionResult.SUCCESS);
            if (p.isSecondaryUseActive()) {
                unmark(level, p, null, null);
            } else {
                order(level, p, held);
            }
        }
    }

    private static String next(Mark m) {
        int n = m == null ? 0 : m.pts.size();
        return switch (n) {
            case 0 -> "~~Click a block for the first corner.~~";
            case 1 -> "~~Click the opposite corner (up to 11 by 11).~~";
            case 2 -> "~~Click a block at the top height (up to 16 tall).~~";
            case 3 -> "~~Click a block on the side that's the front.~~";
            default -> "~~Right-click the air to save it.~~";
        };
    }

    private static void markClick(ServerLevel level, ServerPlayer p, BlockPos pos, Direction face) {
        String dim = level.dimension().location().toString();
        Mark m = MARKS.get(p.getUUID());
        if (m == null || !dim.equals(m.dim)) {
            m = new Mark();
            m.dim = dim;
            MARKS.put(p.getUUID(), m);
        }
        int n = m.pts.size();
        if (n == 1) {
            BlockPos a = m.pts.get(0);
            int w = Math.abs(pos.getX() - a.getX()) + 1, d = Math.abs(pos.getZ() - a.getZ()) + 1;
            if (w > MAX_W || d > MAX_W) {
                Works.say(p, "That's " + w + " by " + d + ": up to " + MAX_W + " by " + MAX_W + ".", ChatFormatting.RED);
                return;
            }
            if (Math.abs(pos.getY() - a.getY()) + 1 > MAX_H) {
                Works.say(p, "Too tall: up to " + MAX_H + " blocks.", ChatFormatting.RED);
                return;
            }
        } else if (n == 2) {
            int[] b = box(m);
            int y0 = Math.min(b[1], pos.getY()), y1 = Math.max(b[4], pos.getY());
            if (y1 - y0 + 1 > MAX_H) {
                Works.say(p, "That's " + (y1 - y0 + 1) + " tall: up to " + MAX_H + ".", ChatFormatting.RED);
                return;
            }
        }
        if (n >= 3) {
            int[] b = box(m);
            m.front = frontOf(b, pos, face, p);
            if (n == 3) {
                m.pts.add(pos);
            } else {
                m.pts.set(3, pos);
            }
            Works.say(p, "Front: the " + Msg.g(m.front.getName()) + " side. ~~Right-click the air to save it"
                    + " (click another block to change the front).~~", ChatFormatting.GOLD);
            return;
        }
        m.pts.add(pos);
        int[] b = box(m);
        String got = n == 0 ? "First corner set." : n == 1 ? "Corner set: [[" + (b[3] - b[0] + 1) + " by " + (b[5] - b[2] + 1) + "]]."
                : "Height set: [[" + (b[4] - b[1] + 1) + " tall]].";
        Works.say(p, got + " " + next(m), ChatFormatting.GOLD);
    }

    /** The side of the box the clicked block is on (the furthest out), else the face clicked. */
    private static Direction frontOf(int[] b, BlockPos c, Direction face, ServerPlayer p) {
        int[] score = {b[2] - c.getZ(), c.getX() - b[3], c.getZ() - b[5], b[0] - c.getX()}; // N, E, S, W
        Direction[] dirs = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
        int best = 0;
        for (int i = 1; i < 4; i++) {
            if (score[i] > score[best] || score[i] == score[best] && face == dirs[i]) {
                best = i;
            }
        }
        return dirs[best];
    }

    private static void named(ServerPlayer p, String choice, String text) {
        if (!"save".equals(choice) || !(p.level() instanceof ServerLevel level)) {
            return;
        }
        Mark m = MARKS.get(p.getUUID());
        if (m == null || m.pts.size() < 4 || m.front == null) {
            return;
        }
        String name = text == null ? "" : text.strip();
        if (name.isEmpty()) {
            int n = 0;
            for (Design o : library(p.getUUID())) {
                if (o.name.startsWith("Auxiliary #")) {
                    try {
                        n = Math.max(n, Integer.parseInt(o.name.substring(11).trim()));
                    } catch (NumberFormatException ignored) {
                        // renamed to something else
                    }
                }
            }
            name = "Auxiliary #" + (n + 1);
        }
        if (name.length() > 32) {
            name = name.substring(0, 32);
        }
        int[] skipped = {0};
        Design d = capture(level, box(m), m.front, skipped);
        if (blocks(d) == 0) {
            Works.say(p, "There's nothing in that box to copy.", ChatFormatting.RED);
            return;
        }
        d.id = UUID.randomUUID().toString();
        d.name = name;
        d.owner = p.getUUID().toString();
        d.made = level.getGameTime();
        library(p.getUUID()).add(d);
        MARKS.remove(p.getUUID());
        LifeState.save();
        Works.say(p, "Saved \"" + Msg.g(name) + "\" (" + Msg.g(size(d)) + ", " + blocks(d) + " blocks)"
                + (skipped[0] > 0 ? "; !!" + skipped[0] + " block" + (skipped[0] == 1 ? "" : "s")
                + " no one can build were left out!!" : "") + ". ~~Rename it on the Ledger's Auxiliary page.~~",
                ChatFormatting.GOLD);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} saved the design {} ({})", p.getName().getString(), name, size(d));
    }

    /** Copies the box's blocks, turned so its front faces north. */
    static Design capture(ServerLevel level, int[] b, Direction front, int[] skipped) {
        int w = b[3] - b[0] + 1, h = b[4] - b[1] + 1, dd = b[5] - b[2] + 1;
        boolean side = front == Direction.EAST || front == Direction.WEST;
        Rotation rot = switch (front) {
            case SOUTH -> Rotation.CLOCKWISE_180;
            case EAST -> Rotation.COUNTERCLOCKWISE_90;
            case WEST -> Rotation.CLOCKWISE_90;
            default -> Rotation.NONE;
        };
        Design d = new Design();
        d.sx = side ? dd : w;
        d.sy = h;
        d.sz = side ? w : dd;
        d.cells = new int[d.sx * d.sy * d.sz];
        java.util.Arrays.fill(d.cells, -1);
        Map<String, Integer> index = new HashMap<>();
        for (int x = b[0]; x <= b[3]; x++) {
            for (int y = b[1]; y <= b[4]; y++) {
                for (int z = b[2]; z <= b[5]; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState s = level.getBlockState(pos);
                    if (s.isAir() || s.getBlock() instanceof LiquidBlock) {
                        continue;
                    }
                    if (!buildable(level, pos, s)) {
                        skipped[0]++;
                        continue;
                    }
                    if (s.hasProperty(BlockStateProperties.WATERLOGGED)) {
                        s = s.setValue(BlockStateProperties.WATERLOGGED, false);
                    }
                    s = s.rotate(rot);
                    int lx, lz;
                    switch (front) {
                        case SOUTH -> {
                            lx = b[3] - x;
                            lz = b[5] - z;
                        }
                        case EAST -> {
                            lx = z - b[2];
                            lz = b[3] - x;
                        }
                        case WEST -> {
                            lx = b[5] - z;
                            lz = x - b[0];
                        }
                        default -> {
                            lx = x - b[0];
                            lz = z - b[2];
                        }
                    }
                    String key = BlockStateParser.serialize(s);
                    Integer i = index.get(key);
                    if (i == null) {
                        i = d.palette.size();
                        d.palette.add(key);
                        index.put(key, i);
                    }
                    d.cells[((y - b[1]) * d.sz + lz) * d.sx + lx] = i;
                }
            }
        }
        return d;
    }

    /** Something a village could build: it has an item, can be broken, and isn't a monster spawner or the like. */
    private static boolean buildable(ServerLevel level, BlockPos pos, BlockState s) {
        Block b = s.getBlock();
        return b.asItem() != Items.AIR && s.getDestroySpeed(level, pos) >= 0 && !(b instanceof InfestedBlock)
                && !s.is(Blocks.SPAWNER) && !s.is(Blocks.TRIAL_SPAWNER) && !s.is(Blocks.VAULT) && !s.is(Blocks.BUDDING_AMETHYST)
                && !s.is(Blocks.REINFORCED_DEEPSLATE) && !s.is(Blocks.SCULK_SHRIEKER) && !s.is(Blocks.SCULK_CATALYST);
    }

    // ---------------------------------------------------------------- outlines

    static void edges(Outlines.Out out, int x0, int y0, int z0, int x1, int y1, int z1, int colour) {
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    int on = (x == x0 || x == x1 ? 1 : 0) + (y == y0 || y == y1 ? 1 : 0) + (z == z0 || z == z1 ? 1 : 0);
                    if (on >= 2) {
                        out.add(x, y, z, colour);
                    }
                }
            }
        }
    }

    /** The front face's rim, in the front colour. */
    static void frontRim(Outlines.Out out, int[] b, Direction f) {
        switch (f) {
            case NORTH -> edges(out, b[0], b[1], b[2], b[3], b[4], b[2], Outlines.SPARK);
            case SOUTH -> edges(out, b[0], b[1], b[5], b[3], b[4], b[5], Outlines.SPARK);
            case EAST -> edges(out, b[3], b[1], b[2], b[3], b[4], b[5], Outlines.SPARK);
            default -> edges(out, b[0], b[1], b[2], b[0], b[4], b[5], Outlines.SPARK);
        }
    }

    static void markerOutline(ServerPlayer p, Outlines.Out out) {
        Mark m = MARKS.get(p.getUUID());
        if (m == null || m.pts.isEmpty() || !p.level().dimension().location().toString().equals(m.dim)) {
            return;
        }
        if (m.pts.size() == 1) {
            BlockPos a = m.pts.get(0);
            out.add(a.getX(), a.getY(), a.getZ(), Outlines.PLACE);
            return;
        }
        int[] b = box(m);
        if (m.front != null) {
            frontRim(out, b, m.front);
        }
        edges(out, b[0], b[1], b[2], b[3], b[4], b[5], Outlines.PLACE);
    }

    /** Where the builder in hand would put its design (the block looked at), or null. */
    private static Pending placement(ServerLevel level, ServerPlayer p, ItemStack held) {
        String id = Works.tag(held).getString("design"); // a Plans light builder's carries its village's look too
        if (id.equals(Lights.ID) && PlanNotices.isPlan(held)) {
            // a Plans light builder whose look was lost (renamed as an old marker): its village's look again
            BlockPos main = Works.bellOf(level, Works.tag(held).getString("vk"));
            if (main != null) {
                String fixed = Lights.planId(level, main);
                Works.setTag(held, t -> t.putString("design", fixed));
                held.set(DataComponents.CUSTOM_NAME, Component.literal(Lights.NAME + " Builder (Plans)")
                        .setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
                id = fixed;
            }
        }
        Design d = find(id);
        if (d == null) {
            return null;
        }
        HitResult hr = p.pick(24.0, 0f, false);
        if (!(hr instanceof BlockHitResult bh) || hr.getType() != HitResult.Type.BLOCK) {
            return null;
        }
        BlockPos at = level.getBlockState(bh.getBlockPos()).canBeReplaced() ? bh.getBlockPos()
                : bh.getBlockPos().relative(bh.getDirection());
        // its front toward the player, turned by sneak + scroll
        int base = switch (p.getDirection().getOpposite()) {
            case EAST -> 1;
            case SOUTH -> 2;
            case WEST -> 3;
            default -> 0;
        };
        int r = Math.floorMod(base + TURNS.getOrDefault(p.getUUID(), 0), 4);
        int w = r % 2 == 0 ? d.sx : d.sz, dp = r % 2 == 0 ? d.sz : d.sx;
        BlockPos origin = new BlockPos(at.getX() - w / 2, at.getY(), at.getZ() - dp / 2);
        return new Pending(level.dimension().location().toString(), id, origin, r);
    }

    /** Where the marker in hand would put its design now; changes when the player looks at another block. */
    static String aimKey(ServerLevel level, ServerPlayer p, ItemStack held) {
        Pending pl = placement(level, p, held);
        return pl == null ? "" : pl.toString();
    }

    private static final Direction[] FACING = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    static void builderOutline(ServerLevel level, ServerPlayer p, ItemStack held, Outlines.Out out) {
        Builds.auxOutline(level, p, out);
        Pending pl = placement(level, p, held);
        Design d = pl == null ? null : find(pl.design());
        if (d == null) {
            return;
        }
        int w = pl.rot() % 2 == 0 ? d.sx : d.sz, dp = pl.rot() % 2 == 0 ? d.sz : d.sx;
        int[] b = {pl.origin().getX(), pl.origin().getY(), pl.origin().getZ(), pl.origin().getX() + w - 1,
                pl.origin().getY() + d.sy - 1, pl.origin().getZ() + dp - 1};
        frontRim(out, b, FACING[pl.rot()]);
        for (int y = 0; y < d.sy; y++) {
            for (int z = 0; z < d.sz; z++) {
                for (int x = 0; x < d.sx; x++) {
                    if (d.cells[(y * d.sz + z) * d.sx + x] < 0) {
                        continue;
                    }
                    BlockPos q = Builds.turned(x, y, z, pl.rot(), d.sx, d.sz).offset(pl.origin());
                    out.add(q.getX(), q.getY(), q.getZ(), Outlines.PLACE);
                }
            }
        }
    }

    /** Sneak + scroll with the builder: up picks the next design in the library, down turns it a quarter turn. */
    private static void turn(ServerPlayer p, int by) {
        ItemStack held = p.getMainHandItem();
        if (!isBuilder(held)) {
            return;
        }
        if (by < 0 && PlanNotices.isPlan(held)) {
            return; // a Plans builder makes the one design
        }
        if (by < 0) {
            List<Design> lib = new ArrayList<>(library(p.getUUID()));
            lib.add(0, prisonCell());
            String cur = Works.tag(held).getString("design");
            int i = 0;
            while (i < lib.size() && !lib.get(i).id.equals(cur)) {
                i++;
            }
            // newest first, as on the Ledger
            Design d = lib.get(Math.floorMod(i >= lib.size() ? lib.size() - 1 : i - 1, lib.size()));
            stamp(held, d);
            TURNS.remove(p.getUUID());
            p.displayClientMessage(Msg.of(Msg.g(d.name) + " · " + size(d)), true);
            return;
        }
        int t = Math.floorMod(TURNS.getOrDefault(p.getUUID(), 0) + by, 4);
        TURNS.put(p.getUUID(), t);
        if (p.level() instanceof ServerLevel level) {
            Pending pl = placement(level, p, p.getMainHandItem());
            if (pl != null) {
                p.displayClientMessage(Msg.of("Front faces " + Msg.g(FACING[pl.rot()].getName())), true);
            }
        }
    }

    // ---------------------------------------------------------------- ordering one built

    /** Marks the design where the player is looking, for the village to build from its Supplies. */
    private static void order(ServerLevel level, ServerPlayer p, ItemStack held) {
        Pending pl = placement(level, p, held);
        Design d = pl == null ? null : find(pl.design());
        if (d == null) {
            Works.say(p, pl == null && find(Works.tag(held).getString("design")) != null
                    ? "Look at the ground where it should go." : "That design is gone from your library.", ChatFormatting.RED);
            return;
        }
        BlockPos bell = Crimes.bell(level, pl.origin(), 96);
        if (bell == null) {
            Works.say(p, "Only a village can build it: there's no village bell near here.", ChatFormatting.RED);
            return;
        }
        boolean plan = PlanNotices.isPlan(held);
        if (plan) {
            String no = PlanNotices.refuse(level, p, held);
            if (no == null && !Works.tag(held).getString("vk").equals(Builds.vkey(level, Crimes.main(level, bell)))) {
                no = "These lights are for another village.";
            }
            if (no != null) {
                Works.say(p, no, ChatFormatting.RED);
                return;
            }
        }
        if (!plan && !Roles.can(level, bell, p, Roles.PLANNER) && !(isCell(d) && Roles.can(level, bell, p, Roles.MARSHAL))
                && (isCell(d) || !trusted(level, bell, p))) {
            Works.say(p, isCell(d) ? "Only the village's Planner, Marshal, an Advisor or the Elder can mark a cell here."
                    : "Only the village's Planner, an Advisor, the Elder or someone with standing "
                    + LifeSettings.get().toolStanding + " here can mark it.", ChatFormatting.RED);
            return;
        }
        if (Builds.auxOrders(level, bell) >= MAX_ORDERS) {
            Works.say(p, "The village already has " + MAX_ORDERS + " of these marked. Let them finish first.", ChatFormatting.RED);
            return;
        }
        if (Builds.auxOverlaps(level, pl.origin(), pl.rot(), d)) {
            Works.say(p, "Something's already marked there.", ChatFormatting.RED);
            return;
        }
        Design use = copy(d);
        if (isCell(d)) {
            use.palette.set(0, Jails.cellBlock(level, bell)); // in the village's own block, like its other cells
        }
        Builds.orderAux(level, bell, p, use, pl.origin(), pl.rot());
        if (Lights.isLight(use)) {
            Lights.marked(level, bell, pl.origin());
        }
        if (plan && !Works.wear(level, p, held, 1)) {
            Works.say(p, "Marked the last of the lights.", ChatFormatting.GOLD);
            return;
        }
        int short_ = 0;
        for (var en : p.isCreative() || isCell(d) ? Map.<String, Integer>of().entrySet() : materials(level, d).entrySet()) {
            var item = BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(en.getKey()));
            if (item instanceof net.minecraft.world.item.BlockItem bi && free(level, bell, bi.getBlock().defaultBlockState())) {
                continue; // the village's own blocks cost nothing
            }
            short_ += Math.max(0, en.getValue() - Storehouse.count(level, bell, en.getKey()));
        }
        level.playSound(null, pl.origin(), net.minecraft.sounds.SoundEvents.WOOD_PLACE, net.minecraft.sounds.SoundSource.PLAYERS,
                0.8f, 1.2f);
        p.displayClientMessage(Msg.of("Marked " + Msg.g(d.name) + " for " + Msg.g(Standing.placeName(level, bell))
                + (isCell(d) ? " · free · it joins the jail when it's built" : p.isCreative() ? " · creative: no Supplies needed" : short_ > 0 ? " · Supplies is "
                + Msg.warn("short " + short_ + " blocks") : " · all in Supplies")), true);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} marked {} at {}", p.getName().getString(), d.name, pl.origin().toShortString());
    }

    /** Known well enough to mark the village's builds without a title (Tools At standing; creative always). */
    static boolean trusted(ServerLevel level, BlockPos bell, ServerPlayer p) {
        return p.isCreative() || Crimes.villageRegard(level, Crimes.main(level, bell), p) >= LifeSettings.get().toolStanding;
    }

    /** Sneak + right-click a marked design's red block: it's unmarked (what's built of it stays). */
    private static void unmark(ServerLevel level, ServerPlayer p, BlockPos clicked, Direction face) {
        Builds.Build b = Builds.auxAtHandle(level, p, clicked, face);
        if (b == null) {
            p.displayClientMessage(Msg.of("~~Sneak-right-click a marked design's red block to unmark it.~~"), true);
            return;
        }
        BlockPos bell = new BlockPos(b.bx, b.by, b.bz);
        if (!Roles.can(level, bell, p, Roles.PLANNER) && !(b.aux != null && !isCell(b.aux) && trusted(level, bell, p))) {
            Works.say(p, "Only the village's Planner, an Advisor, the Elder or someone with standing "
                    + LifeSettings.get().toolStanding + " here can unmark it.", ChatFormatting.RED);
            return;
        }
        String name = b.aux.name;
        Builds.cancelAux(level, b.id);
        level.playSound(null, p.blockPosition(), net.minecraft.sounds.SoundEvents.WOOD_BREAK,
                net.minecraft.sounds.SoundSource.PLAYERS, 0.8f, 1f);
        p.displayClientMessage(Msg.of("Unmarked " + Msg.g(name) + ". What's built of it stays."), true);
    }

    /** The order keeps its own copy, so changing the library doesn't change what's going up. */
    private static Design copy(Design d) {
        Design c = new Design();
        c.id = d.id;
        c.name = d.name;
        c.owner = d.owner;
        c.sx = d.sx;
        c.sy = d.sy;
        c.sz = d.sz;
        c.palette = new ArrayList<>(d.palette);
        c.cells = d.cells.clone();
        c.made = d.made;
        return c;
    }

    // ---------------------------------------------------------------- the village's own blocks

    /** The village's top building blocks, as families (cached a minute: working out a style can take a moment). */
    private static final Map<String, java.util.Set<String>> FREE = new HashMap<>();
    private static final Map<String, Long> FREE_AT = new HashMap<>();

    /** The five building blocks the village is built with most (its style's), as item ids. */
    static List<String> topBlocks(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        return Builds.styleBlocks(level, Builds.styleOf(level, main));
    }

    static java.util.Set<String> freeFamilies(ServerLevel level, BlockPos bell) {
        String k = Builds.vkey(level, Crimes.main(level, bell));
        long now = level.getGameTime();
        Long at = FREE_AT.get(k);
        if (at == null || now - at > 1200 || now < at) {
            java.util.Set<String> fams = new java.util.HashSet<>();
            for (String id : topBlocks(level, bell)) {
                BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.ResourceLocation.parse(id))
                        .ifPresent(b -> fams.add(family(b)));
            }
            FREE.put(k, fams);
            FREE_AT.put(k, now);
        }
        return FREE.get(k);
    }

    /**
     * Free to build here: one of the blocks the village is built with, or of the same family (spruce stairs, slabs,
     * fences, doors and logs when spruce planks is one; stone brick stairs and walls when stone bricks is).
     */
    static boolean free(ServerLevel level, BlockPos bell, BlockState s) {
        return freeFamilies(level, bell).contains(family(s.getBlock()));
    }

    private static final String[] FORMS = {"_wall_hanging_sign", "_hanging_sign", "_wall_sign", "_sign", "_fence_gate",
            "_fence", "_trapdoor", "_door", "_pressure_plate", "_button", "_stairs", "_slab", "_wall", "_planks", "_log",
            "_wood", "_stem", "_hyphae"};

    /** A block's family: "minecraft:spruce" for every spruce block, "minecraft:stone_brick" for stone bricks and theirs. */
    static String family(Block b) {
        var id = BuiltInRegistries.BLOCK.getKey(b);
        return id.getNamespace() + ":" + root(id.getPath());
    }

    private static String root(String p) {
        if (p.startsWith("stripped_")) {
            p = p.substring("stripped_".length());
        }
        for (String f : FORMS) {
            if (p.endsWith(f) && p.length() > f.length()) {
                p = p.substring(0, p.length() - f.length());
                break;
            }
        }
        if (p.endsWith("bricks") || p.endsWith("tiles")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    /** The form of a block within its family: "_stairs", "_log", "" for the plain block; stripped kept apart. */
    private static String form(String p) {
        if (p.startsWith("stripped_")) {
            p = p.substring("stripped_".length());
        }
        for (String f : FORMS) {
            if (p.endsWith(f) && p.length() > f.length()) {
                return f;
            }
        }
        return "";
    }

    private static boolean exists(String ns, String path) {
        return BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(ns, path))
                .filter(b -> b != Blocks.AIR).isPresent();
    }

    /** A wooden family (it has planks). */
    private static boolean woody(String fam) {
        int c = fam.indexOf(':');
        return exists(fam.substring(0, c), fam.substring(c + 1) + "_planks");
    }

    private static boolean logForm(String form) {
        return form.equals("_log") || form.equals("_wood") || form.equals("_stem") || form.equals("_hyphae");
    }

    /** A stone family: picked, sounds of stone, and not ore, metal, glass, terracotta or concrete. */
    private static boolean stony(Block b) {
        String p = BuiltInRegistries.BLOCK.getKey(b).getPath();
        BlockState s = b.defaultBlockState();
        var sound = s.getSoundType();
        return s.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE) && !p.contains("ore") && !p.contains("glass")
                && !p.contains("terracotta") && !p.contains("concrete") && !p.contains("copper") && !p.contains("ice")
                && !p.contains("amethyst") && sound != net.minecraft.world.level.block.SoundType.METAL
                && sound != net.minecraft.world.level.block.SoundType.GLASS && !(b instanceof net.minecraft.world.level.block.EntityBlock);
    }

    /** A building stone: its plain block is a full stone block, and it comes as stairs or slabs too. */
    private static boolean buildingStone(String fam) {
        Block base = inForm(fam, "", false);
        return base != null && stony(base) && base.defaultBlockState().isCollisionShapeFullBlock(
                net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                && (inForm(fam, "_stairs", false) != null || inForm(fam, "_slab", false) != null);
    }

    /** The block of a family in a form: spruce + _stairs, stone_brick + "" (stone_bricks), oak + _log; null if none. */
    private static Block inForm(String fam, String form, boolean stripped) {
        int c = fam.indexOf(':');
        String ns = fam.substring(0, c), r = fam.substring(c + 1);
        List<String> tries = new ArrayList<>();
        String pre = stripped ? "stripped_" : "";
        if (form.isEmpty()) {
            tries.add(r + "s");
            tries.add(r);
            tries.add(r + "_block");
        } else if (logForm(form)) {
            boolean wood = form.equals("_wood") || form.equals("_hyphae");
            for (String f : wood ? new String[] {"_wood", "_hyphae"} : new String[] {"_log", "_stem", "_block"}) {
                tries.add(pre + r + f);
            }
        } else {
            tries.add(r + form);
            tries.add(r + "s" + form);
        }
        for (String t : tries) {
            var o = BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(ns, t));
            if (o.isPresent() && o.get() != Blocks.AIR) {
                return o.get();
            }
        }
        return null;
    }

    /** A block swapped into another, keeping what properties both share (facing, half, shape...). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState swap(BlockState from, Block to) {
        BlockState s = to.defaultBlockState();
        for (var prop : from.getProperties()) {
            for (var tp : s.getProperties()) {
                if (tp.getName().equals(prop.getName()) && tp.getValueClass() == prop.getValueClass()
                        && tp.getPossibleValues().contains(from.getValue(prop))) {
                    s = s.setValue((net.minecraft.world.level.block.state.properties.Property) tp, (Comparable) from.getValue(prop));
                }
            }
        }
        return s;
    }

    /**
     * A design made over in this village's own blocks: its wood in the village's wood (planks for planks, stairs,
     * doors and fences; logs for logs), its stone in the village's stone, where the village's has that form. Null if
     * nothing would change.
     */
    static Design matched(ServerLevel level, BlockPos bell, Design d) {
        String plankFam = null, logFam = null;
        List<String> stoneFams = new ArrayList<>();
        for (String id : topBlocks(level, bell)) {
            var o = BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.ResourceLocation.parse(id));
            if (o.isEmpty()) {
                continue;
            }
            Block b = o.get();
            String fam = family(b), f = form(BuiltInRegistries.BLOCK.getKey(b).getPath());
            if (woody(fam)) {
                if (logForm(f)) {
                    logFam = logFam == null ? fam : logFam;
                } else {
                    plankFam = plankFam == null ? fam : plankFam;
                }
            } else if (buildingStone(fam) && !stoneFams.contains(fam)) {
                stoneFams.add(fam);
            }
        }
        if (plankFam == null) {
            plankFam = logFam;
        }
        if (logFam == null) {
            logFam = plankFam;
        }
        Design out = copy(d);
        boolean changed = false;
        for (int i = 0; i < out.palette.size(); i++) {
            BlockState s = state(level, out, i);
            if (s.isAir()) {
                continue;
            }
            String path = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
            String fam = family(s.getBlock()), f = form(path);
            boolean stripped = path.startsWith("stripped_");
            Block to = null;
            if (woody(fam) && plankFam != null) {
                String want = logForm(f) ? logFam : plankFam;
                if (!want.equals(fam)) {
                    to = inForm(want, f, stripped);
                }
            } else if (!stoneFams.isEmpty() && !stoneFams.contains(fam) && buildingStone(fam)) {
                for (String sf : stoneFams) {
                    to = inForm(sf, f, false);
                    if (to != null) {
                        break;
                    }
                }
            }
            if (to != null && to != s.getBlock()) {
                out.palette.set(i, BlockStateParser.serialize(swap(s, to)));
                changed = true;
            }
        }
        return changed ? out : null;
    }

    /** Makes a copy of the design in this village's own blocks, into the player's library. */
    private static void match(ServerLevel level, BlockPos bell, ServerPlayer p, String id) {
        Design d = mine(p, id);
        if (d == null) {
            return;
        }
        String place = Standing.placeName(level, bell);
        List<Design> lib = library(p.getUUID());
        if (lib.size() >= MAX_DESIGNS) {
            Works.say(p, "Your library is full (" + MAX_DESIGNS + " designs). Delete one first.", ChatFormatting.RED);
            return;
        }
        Design m = matched(level, bell, d);
        if (m == null) {
            Works.say(p, Msg.g(d.name) + " already suits " + Msg.g(place) + ": nothing in it to swap for the village's own "
                    + "wood or stone.", ChatFormatting.YELLOW);
            return;
        }
        String suffix = " (" + place + ")";
        String base = d.name.endsWith(")") && d.name.contains(" (") ? d.name.substring(0, d.name.lastIndexOf(" (")) : d.name;
        m.name = (base.length() + suffix.length() > 32 ? base.substring(0, Math.max(1, 32 - suffix.length())) : base) + suffix;
        m.id = UUID.randomUUID().toString();
        m.owner = p.getUUID().toString();
        m.made = System.currentTimeMillis();
        lib.add(m);
        LifeState.save();
        Works.say(p, "Saved " + Msg.g(m.name) + ": built in " + Msg.g(place) + "'s own wood and stone.", ChatFormatting.GOLD);
        view(level, bell, p, m.id);
    }

    // ---------------------------------------------------------------- the Ledger page

    static List<Net.Row> rows(ServerLevel level, BlockPos bell, ServerPlayer p) {
        List<Net.Row> out = new ArrayList<>();
        List<Net.Row> under = Builds.auxRows(level, bell);
        if (!under.isEmpty()) {
            out.add(Net.divider("Being built here"));
            out.addAll(under);
        }
        out.add(Net.divider("Village designs"));
        out.add(new Net.Row(CELL_NAME, "4 wide, 4 deep, 4 tall · free · joins the jail when it's built",
                Builds.planBlocks(level, "auxd:" + CELL_ID), "", "", List.of(), List.of(), "aux:view:" + CELL_ID));
        List<Design> lib = library(p.getUUID());
        out.add(Net.divider("Your designs · " + lib.size() + " of " + MAX_DESIGNS));
        if (lib.isEmpty()) {
            out.add(new Net.Row("No designs yet", "Copy one with the Auxiliary Measurer (up to 11 wide, 11 deep, 16 tall)",
                    List.of(), "", ""));
        }
        for (int i = lib.size() - 1; i >= 0; i--) {
            Design d = lib.get(i);
            out.add(new Net.Row(d.name, size(d) + " · " + blocks(d) + " blocks", Builds.planBlocks(level, "auxd:" + d.id),
                    "", "", List.of(), List.of(), "aux:view:" + d.id));
        }
        return out;
    }

    /** The page's buttons: the two tools. */
    static List<Net.Row> buttons() {
        return List.of(new Net.Row("Get " + MEASURER_NAME, "", List.of(), "", "aux:marker"),
                new Net.Row("Get " + MARKER_NAME, "", List.of(), "", "aux:tool"));
    }

    /** One line for the Planning page. */
    static Net.Row summary(ServerLevel level, BlockPos bell, ServerPlayer p) {
        int n = Builds.auxOrders(level, bell);
        return new Net.Row("Auxiliary: " + (n == 0 ? "nothing being built" : n + " being built"),
                "Your own designs, built from Supplies", List.of("villages_rebuilt:aux_builder"), "", "");
    }

    /** A Ledger action ("aux:..."); the page to show again, or -1. */
    static int action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        String[] a = action.split(":", 3);
        String arg = a.length > 2 ? a[2] : "";
        switch (a[1]) {
            case "marker" -> {
                give(p, marker());
                Works.say(p, "You have an " + Msg.g(MEASURER_NAME) + ". " + next(null), ChatFormatting.GOLD);
                return -1;
            }
            case "tool" -> {
                List<Design> lib = library(p.getUUID());
                give(p, builder(lib.isEmpty() ? prisonCell() : lib.get(lib.size() - 1)));
                TURNS.remove(p.getUUID());
                Works.say(p, "You have an " + Msg.g(MARKER_NAME) + ". ~~Sneak + scroll up for another design, down to turn it;"
                        + " right-click to mark where it goes.~~", ChatFormatting.GOLD);
                return -1;
            }
            case "build" -> {
                Design d = mine(p, arg);
                if (d == null) {
                    return Ledger.AUXILIARY;
                }
                // a builder already in the pack takes the new design; else a new one
                for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                    ItemStack s = p.getInventory().getItem(i);
                    if (isBuilder(s) && !PlanNotices.isPlan(s)) {
                        stamp(s, d);
                        Works.say(p, "Your " + Msg.g(MARKER_NAME) + " is set to " + Msg.g(d.name) + ".", ChatFormatting.GOLD);
                        TURNS.remove(p.getUUID());
                        return -1;
                    }
                }
                give(p, builder(d));
                TURNS.remove(p.getUUID());
                Works.say(p, "You have an " + Msg.g(MARKER_NAME) + " for " + Msg.g(d.name)
                        + ". ~~Look where it should go and right-click.~~",
                        ChatFormatting.GOLD);
                return -1;
            }
            case "view" -> {
                view(level, bell, p, arg);
                return -1;
            }
            case "match" -> {
                match(level, bell, p, arg);
                return -1;
            }
            case "plan" -> {
                Builds.Build b = Builds.auxBuild(arg);
                if (b != null && b.aux != null) {
                    show(level, bell, p, b.aux, b.aux.name, Builds.percent(level, b) + "% done", List.of(),
                            Builds.blueprint(level, "aux:" + b.id));
                }
                return -1;
            }
            case "cancel" -> {
                Builds.cancelAux(level, arg);
                Works.say(p, "Cancelled. What's built stays; the rest isn't taken from Supplies.", ChatFormatting.GOLD);
                return Ledger.AUXILIARY;
            }
            case "rename" -> {
                Design d = mine(p, arg);
                if (d != null) {
                    RENAMING.put(p.getUUID(), d.id);
                    Net.ask(p, new Net.Ask("auxrename", "Rename Design", "", "Name", d.name,
                            List.of(new Net.Option("use", "Rename", "")), "use"));
                }
                return -1;
            }
            case "delete" -> {
                Design d = mine(p, arg);
                if (d != null) {
                    RENAMING.put(p.getUUID(), d.id);
                    Net.ask(p, new Net.Ask("auxdelete", "Delete " + d.name + "?", "Anything already ordered still gets built.",
                            "", "", List.of(new Net.Option("delete", "Delete it", "It can't be brought back."),
                                    new Net.Option("keep", "Keep it", "")), "keep"));
                }
                return -1;
            }
            default -> {
                return -1;
            }
        }
    }

    private static final Map<UUID, String> RENAMING = new HashMap<>();

    private static void renamed(ServerPlayer p, String choice, String text) {
        Design d = mine(p, RENAMING.getOrDefault(p.getUUID(), ""));
        RENAMING.remove(p.getUUID());
        String name = text == null ? "" : text.strip();
        if (d == null || !"use".equals(choice) || name.isEmpty()) {
            return;
        }
        d.name = name.length() > 32 ? name.substring(0, 32) : name;
        LifeState.save();
        Ledger.reshow(p, Ledger.AUXILIARY);
    }

    private static void deleted(ServerPlayer p, String choice) {
        Design d = mine(p, RENAMING.getOrDefault(p.getUUID(), ""));
        RENAMING.remove(p.getUUID());
        if (d == null || !"delete".equals(choice)) {
            return;
        }
        library(p.getUUID()).remove(d);
        LifeState.save();
        Works.say(p, "Deleted " + Msg.g(d.name) + ".", ChatFormatting.GOLD);
        Ledger.reshow(p, Ledger.AUXILIARY);
    }

    private static void view(ServerLevel level, BlockPos bell, ServerPlayer p, String id) {
        Design d = mine(p, id);
        if (d == null) {
            return;
        }
        List<Net.Row> buttons = isCell(d) ? List.of(new Net.Row("Mark one", "", List.of(), "", "aux:build:" + d.id))
                : List.of(new Net.Row("Match this Village", "", List.of(), "", "aux:match:" + d.id),
                new Net.Row("Rename", "", List.of(), "", "aux:rename:" + d.id),
                new Net.Row("Delete", "", List.of(), "", "aux:delete:" + d.id));
        show(level, bell, p, d, d.name, size(d) + (isCell(d) ? " · free · joins the jail when it's built"
                : " · " + blocks(d) + " blocks"), buttons,
                Builds.blueprint(level, "auxd:" + d.id));
    }

    /** A design's plan: the three views, and each block it takes with what Supplies holds. */
    private static void show(ServerLevel level, BlockPos bell, ServerPlayer p, Design d, String title, String sub,
            List<Net.Row> buttons, Net.Blueprint plan) {
        List<Net.Row> rows = new ArrayList<>();
        for (var en : materials(level, d).entrySet()) {
            var item = BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(en.getKey()));
            int have = Storehouse.count(level, bell, en.getKey());
            boolean free = item instanceof net.minecraft.world.item.BlockItem bi && free(level, bell, bi.getBlock().defaultBlockState());
            rows.add(new Net.Row(item.getDescription().getString() + " ×" + en.getValue(), isCell(d)
                    ? "Free: jail cells cost the village nothing" : free
                    ? "Free here: one of " + Standing.placeName(level, bell) + "'s own blocks" : have + " in Supplies",
                    List.of(en.getKey()), "", ""));
        }
        Net.show(p, new Net.Board("ledger", title, sub, List.of(new Net.Page("Design", rows, buttons, false,
                plan)), 0, true));
    }
}
