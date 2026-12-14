package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.Unbreakable;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/**
 * Palisades: named profiles of five blocks, bottom to top (by default Wall, Window and Gate; a gate's three lower
 * blocks are left open), edited in the profile editor. The Palisade Framer marks columns in whichever profile it's set to
 * (sneak + scroll to change it) for the village's crews (see {@link Works}) to raise. Blocks on the village's list
 * (palisadeBlocks in the settings) are free; any other must be given, through the Supplies chest. The village's own
 * ring palisade is raised in the first profile, with the third at its gateways.
 */
final class Palisades {
    private Palisades() {
    }

    static final String TOOL = "village_life_palisade_tool";
    static final String[] KINDS = {"palisade"};
    private static final String[] NAMES = {"Wall", "Window", "Gate", "Pillar", "Profile 5", "Profile 6"};
    private static final int VERSION = 3;
    /** Blocks in a profile, bottom to top. */
    static final int LAYERS = 5;
    /** The profile beside a gateway. */
    static final int PILLAR = 3;

    static final class Profile {
        String name = "";
        List<String> blocks = new ArrayList<>(List.of("", "", "", "", ""));

        Profile() {
        }

        Profile(String name, String... blocks) {
            this.name = name;
            this.blocks = new ArrayList<>(List.of(blocks));
        }
    }

    /** A column the tool has marked: where it stands and in which profile (kind: only read from older saves). */
    static final class Col {
        int y, profile, kind;
        /** Marked by a player (the village's own wall never takes it down). */
        boolean hand;
        /**
         * The footing the village's own ring gave it: {@code fill} blocks laid in a dip under it (it stands on the
         * ground at y - 1 - fill), and {@code plug} blocks closing a hollow beneath its ground, the top one at plugTop.
         */
        int fill, plug, plugTop;
    }

    static final class Pal {
        List<Profile> profiles = new ArrayList<>();
        Map<String, Col> cols = new LinkedHashMap<>();
        /** The ring palisade taken over (its radius, 0 = not yet) and how far round that's got. */
        int adoptedR, adoptAt;
        int version;
        /** The village's own ring palisade turned off (it's on unless turned off). */
        boolean ownOff;
    }

    /** How far the village's palisade reaches from its bell: its farthest column, 0 with none. */
    static int reach(ServerLevel level, BlockPos bell) {
        BlockPos main = Crimes.main(level, bell);
        Pal p = LifeState.data.pals.get(Builds.vkey(level, main));
        if (p == null || p.cols.isEmpty()) {
            return 0;
        }
        double far = 0;
        for (String k : p.cols.keySet()) {
            String[] xz = k.split(",");
            try {
                double dx = Integer.parseInt(xz[0]) - main.getX(), dz = Integer.parseInt(xz[1]) - main.getZ();
                far = Math.max(far, dx * dx + dz * dz);
            } catch (RuntimeException e) {
                // not a column key
            }
        }
        return (int) Math.ceil(Math.sqrt(far));
    }

    static boolean ownOff(ServerLevel level, BlockPos bell) {
        Pal p = LifeState.data.pals.get(Builds.vkey(level, Crimes.main(level, bell)));
        return p != null && p.ownOff;
    }

    // ---------------------------------------------------------------- profiles

    private static boolean exists(String id) {
        return Works.block(id) != null;
    }

    private static String style(ServerLevel level, BlockPos bell) {
        Settlements.Settlement st = Settlements.ofBell(level, bell);
        return st != null ? st.style : Builds.styleOf(level, bell);
    }

    /**
     * Five high, of the village's wood (or its sandstone): Wall (log, planks, planks, planks, fence), Window (glass in
     * the middle), Gate (the top only), Pillar beside a gateway (log, planks, planks, planks, log).
     */
    static List<Profile> defaults(ServerLevel level, BlockPos bell) {
        String log = Works.itemId(Builds.wallBlock(style(level, bell)).getBlock());
        String wood = log.endsWith("_log") ? log.substring(0, log.length() - 4) : null;
        String base, mid, top, cap;
        if (wood != null && exists(wood + "_planks") && exists(wood + "_fence")) {
            base = log;
            mid = wood + "_planks";
            top = wood + "_fence";
            cap = log;
        } else if (log.contains("red_sandstone")) {
            base = "minecraft:cut_red_sandstone";
            mid = "minecraft:red_sandstone";
            top = "minecraft:red_sandstone_wall";
            cap = "minecraft:chiseled_red_sandstone";
        } else if (log.contains("sandstone")) {
            base = "minecraft:cut_sandstone";
            mid = "minecraft:sandstone";
            top = "minecraft:sandstone_wall";
            cap = "minecraft:chiseled_sandstone";
        } else {
            base = "minecraft:oak_log";
            mid = "minecraft:oak_planks";
            top = "minecraft:oak_fence";
            cap = base;
        }
        return new ArrayList<>(List.of(new Profile(NAMES[0], base, mid, mid, mid, top),
                new Profile(NAMES[1], base, mid, "minecraft:glass_pane", mid, top),
                new Profile(NAMES[2], "", "", "", "", top),
                new Profile(NAMES[3], base, mid, mid, mid, cap),
                new Profile(NAMES[4], base, mid, mid, mid, top),
                new Profile(NAMES[5], base, mid, mid, mid, top)));
    }

    static Pal pal(ServerLevel level, BlockPos bell) {
        String vk = Builds.vkey(level, Crimes.main(level, bell));
        Pal p = LifeState.data.pals.computeIfAbsent(vk, k -> new Pal());
        if (p.version < VERSION) {
            // the first profiles (three palisade styles, windows and gates made by the tool) give way to Wall, Window, Gate
            p.profiles = defaults(level, bell);
            for (Col c : p.cols.values()) {
                c.profile = Math.max(0, Math.min(2, c.kind));
                c.kind = 0;
            }
            p.version = VERSION;
        }
        if (p.profiles.size() < 6) {
            List<Profile> d = defaults(level, bell);
            while (p.profiles.size() < 6) {
                p.profiles.add(d.get(p.profiles.size()));
            }
        }
        if (p.version < 3) {
            // five blocks high now: the profiles made for four stand as they were (open fifth), and the fourth
            // becomes the Pillar beside gateways, unless it was made into something else already
            for (Profile pr : p.profiles) {
                while (pr.blocks.size() < LAYERS) {
                    pr.blocks.add("");
                }
            }
            Profile four = p.profiles.get(PILLAR);
            Profile wall = p.profiles.get(0);
            if (four.name.equals("Profile 4") && four.blocks.equals(wall.blocks)) {
                p.profiles.set(PILLAR, defaults(level, bell).get(PILLAR));
            } else if (four.name.equals("Profile 4")) {
                four.name = NAMES[PILLAR];
            }
            p.version = 3;
        }
        for (Profile pr : p.profiles) {
            while (pr.blocks.size() < LAYERS) {
                pr.blocks.add("");
            }
        }
        return p;
    }

    /** Free blocks: those on the village's list. Any other is given, from Supplies. */
    static boolean free(ServerLevel level, BlockPos bell, String id) {
        List<String> l = LifeSettings.get().palisadeBlocks;
        return l != null && l.contains(id) || LifeSettings.get().palisadeFreeDecor && worthless(level, id);
    }

    // ---------------------------------------------------------------- which blocks are worth nothing much

    private static final Map<String, Boolean> WORTHLESS = new java.util.HashMap<>();
    private static boolean loggedFree;
    /** By item: what one of it crafts back into (n of), and what it's crafted from (each ingredient's items). */
    private static Map<net.minecraft.world.item.Item, List<ItemStack>> uncraft;
    private static Map<net.minecraft.world.item.Item, List<List<ItemStack>>> madeFrom;

    private static net.minecraft.tags.TagKey<net.minecraft.world.item.Item> itemTag(String ns, String path) {
        return net.minecraft.tags.TagKey.create(Registries.ITEM, net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static final List<net.minecraft.tags.TagKey<net.minecraft.world.item.Item>> VALUABLE = List.of(
            itemTag("c", "gems"), itemTag("c", "ingots"), itemTag("c", "nuggets"), itemTag("c", "dusts"),
            itemTag("c", "raw_materials"), itemTag("minecraft", "coals"));
    private static final List<net.minecraft.tags.TagKey<net.minecraft.world.item.Item>> PRECIOUS = List.of(
            itemTag("c", "ingots"), itemTag("c", "nuggets"), itemTag("c", "raw_materials"), itemTag("c", "gems/diamond"),
            itemTag("c", "gems/emerald"));
    private static final net.minecraft.tags.TagKey<Block> ORES = net.minecraft.tags.TagKey.create(Registries.BLOCK,
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("c", "ores"));

    private static boolean valuable(ItemStack s) {
        return VALUABLE.stream().anyMatch(s::is) || s.getRarity() != net.minecraft.world.item.Rarity.COMMON;
    }

    private static boolean precious(ItemStack s) {
        return PRECIOUS.stream().anyMatch(s::is) || s.getRarity() != net.minecraft.world.item.Rarity.COMMON;
    }

    private static void index(ServerLevel level) {
        if (uncraft != null) {
            return;
        }
        uncraft = new java.util.HashMap<>();
        madeFrom = new java.util.HashMap<>();
        var ra = level.registryAccess();
        List<net.minecraft.world.item.crafting.RecipeHolder<?>> all = new ArrayList<>();
        all.addAll(level.getRecipeManager().getAllRecipesFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING));
        all.addAll(level.getRecipeManager().getAllRecipesFor(net.minecraft.world.item.crafting.RecipeType.STONECUTTING));
        for (var h : all) {
            try {
                var r = h.value();
                ItemStack out = r.getResultItem(ra);
                if (out.isEmpty()) {
                    continue;
                }
                List<net.minecraft.world.item.crafting.Ingredient> ing = r.getIngredients().stream()
                        .filter(i -> !i.isEmpty()).toList();
                List<List<ItemStack>> from = new ArrayList<>();
                for (var i : ing) {
                    from.add(List.of(i.getItems()));
                }
                madeFrom.computeIfAbsent(out.getItem(), k -> new ArrayList<>()).addAll(from);
                if (ing.size() == 1 && out.getCount() >= 4) {
                    for (ItemStack s : ing.get(0).getItems()) {
                        uncraft.computeIfAbsent(s.getItem(), k -> new ArrayList<>()).add(out);
                    }
                }
            } catch (RuntimeException ignored) {
                // a recipe that won't say what it makes
            }
        }
    }

    /** Crafts back into gems, metal or dust (a block of them). */
    private static boolean storage(net.minecraft.world.item.Item it) {
        return uncraft.getOrDefault(it, List.of()).stream().anyMatch(Palisades::valuable);
    }

    /**
     * Worth nothing much: not an ore, not very hard to get, not mined or crafted back into gems, metal, dust or
     * coal, and not crafted from metal, diamonds or emeralds (or a block of them). Common decor: wood, stone, dirt,
     * glass, wool, terracotta, concrete, quartz, bricks and the like.
     */
    static boolean worthless(ServerLevel level, String id) {
        Boolean known = WORTHLESS.get(id);
        if (known != null) {
            return known;
        }
        boolean w;
        try {
            w = judge(level, id);
        } catch (RuntimeException ex) {
            w = false;
        }
        WORTHLESS.put(id, w);
        return w;
    }

    private static boolean judge(ServerLevel level, String id) {
        Block b = Works.block(id);
        if (b == null || !usable(b) || b.asItem() == Items.AIR) {
            return false;
        }
        BlockState s = b.defaultBlockState();
        float hard = b.defaultDestroyTime();
        if (s.is(ORES) || id.contains("_ore") || id.contains("copper") || id.contains("ancient_debris") || id.contains("gilded") || id.contains("budding")
                || hard < 0 || hard >= 30 || b == net.minecraft.world.level.block.Blocks.TNT
                || b == net.minecraft.world.level.block.Blocks.SPONGE || b == net.minecraft.world.level.block.Blocks.WET_SPONGE
                || b == net.minecraft.world.level.block.Blocks.HAY_BLOCK) { // hay: its wheat sells to farmers for emeralds
            return false;
        }
        ItemStack self = new ItemStack(b.asItem());
        if (self.getRarity() != net.minecraft.world.item.Rarity.COMMON) {
            return false;
        }
        index(level);
        if (storage(b.asItem())) {
            return false;
        }
        for (List<ItemStack> alt : madeFrom.getOrDefault(b.asItem(), List.of())) {
            if (!alt.isEmpty() && alt.stream().allMatch(x -> precious(x) || storage(x.getItem()))) {
                return false; // made of metal, diamonds or emeralds
            }
        }
        // what it drops, mined with a pickaxe (a few times, for chance drops)
        ItemStack pick = new ItemStack(Items.NETHERITE_PICKAXE);
        for (int i = 0; i < 4; i++) {
            var params = new net.minecraft.world.level.storage.loot.LootParams.Builder(level)
                    .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN,
                            net.minecraft.world.phys.Vec3.ZERO)
                    .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.TOOL, pick);
            for (ItemStack d : s.getDrops(params)) {
                if (d.getItem() != b.asItem() && valuable(d)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Can this go in a palisade? A plain block: nothing that holds things, falls, or stands two high. */
    static boolean usable(Block b) {
        if (b == null || b.defaultBlockState().isAir()) {
            return false;
        }
        BlockState s = b.defaultBlockState();
        return !s.hasBlockEntity() && !(b instanceof FallingBlock) && !s.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && !s.hasProperty(BlockStateProperties.BED_PART) && !FUNCTIONAL.computeIfAbsent(b, Palisades::functional);
    }

    private static final Map<Block, Boolean> FUNCTIONAL = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * A block that does something rather than just stands there: a villager's workstation or other point of interest,
     * redstone (powered, triggered, lit, a piston), something explosive, something to right-click and use, or copper
     * that would weather (its waxed kind stays as built).
     */
    private static boolean functional(Block b) {
        try {
            BlockState s = b.defaultBlockState();
            String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b).getPath();
            if (net.minecraft.world.entity.ai.village.poi.PoiTypes.hasPoi(s) || s.isSignalSource()
                    || s.hasAnalogOutputSignal()
                    || s.hasProperty(BlockStateProperties.POWERED) || s.hasProperty(BlockStateProperties.TRIGGERED)
                    || s.hasProperty(BlockStateProperties.EXTENDED) || s.hasProperty(BlockStateProperties.ENABLED)
                    || s.hasProperty(BlockStateProperties.POWER) || s.hasProperty(BlockStateProperties.LIT)
                    || b instanceof net.minecraft.world.level.block.TntBlock
                    || b instanceof net.minecraft.world.level.block.piston.PistonBaseBlock
                    || b instanceof net.minecraft.world.level.block.WeatheringCopper
                    || id.contains("tnt") || id.contains("explosive") || id.contains("geyser") || id.contains("spawner")
                    || id.contains("workbench") || id.contains("_table") || id.contains("_station") || id.contains("_bench")
                    || id.contains("_forge") || id.contains("_kit")) {
                return true;
            }
            // anything that answers a right-click (fences aside: that's only for leads)
            for (Class<?> c = b.getClass(); c != null && c != Block.class
                    && c != net.minecraft.world.level.block.FenceBlock.class; c = c.getSuperclass()) {
                for (var m : c.getDeclaredMethods()) {
                    String n = m.getName();
                    if (n.equals("useWithoutItem") || n.equals("useItemOn") || n.equals("use")) {
                        return true;
                    }
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            return true;
        }
        return false;
    }

    /** The five blocks (bottom up) of a profile; "" = left open. */
    private static String[] layers(Profile p) {
        return p.blocks.toArray(new String[0]);
    }

    private static String describe(Profile p) {
        List<String> n = new ArrayList<>();
        for (String b : p.blocks) {
            n.add(b.isEmpty() ? "open" : Works.name(b));
        }
        return "Bottom up: " + String.join(" · ", n);
    }

    // ---------------------------------------------------------------- ground and columns

    /** The ground under a column, beneath anything the crews have put up (and open air, and terrain slabs). */
    static BlockPos groundUnder(ServerLevel level, BlockPos bell, int x, int z) {
        BlockPos g = Builds.groundAtPublic(level, x, z);
        for (int i = 0; i < 10; i++) {
            BlockState s = level.getBlockState(g);
            if (!(Works.placedAt(level, Crimes.main(level, bell), g) || s.isAir() || s.is(BlockTags.REPLACEABLE) || terrainSlab(s))) {
                break;
            }
            g = g.below();
        }
        return g;
    }

    /**
     * The ground under a column marked by hand, found from the height that was clicked (not down from the sky, which
     * lands on tree tops): the first solid block near that height with room above it.
     */
    static BlockPos groundNear(ServerLevel level, BlockPos bell, int x, int z, int refY) {
        BlockPos main = Crimes.main(level, bell);
        for (int y = refY + 3; y >= refY - 12; y--) {
            BlockPos g = new BlockPos(x, y, z);
            BlockState s = level.getBlockState(g);
            if (s.isAir() || s.is(BlockTags.REPLACEABLE) || s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS) || terrainSlab(s)
                    || Works.placedAt(level, main, g) || s.getCollisionShape(level, g).isEmpty() && s.getFluidState().isEmpty()) {
                continue;
            }
            BlockState up = level.getBlockState(g.above());
            if (up.isAir() || up.is(BlockTags.REPLACEABLE) || up.is(BlockTags.LEAVES) || up.is(BlockTags.LOGS) || terrainSlab(up)
                    || Works.placedAt(level, main, g.above())) {
                return g;
            }
        }
        return groundUnder(level, bell, x, z);
    }

    private static String colKey(int x, int z) {
        return x + "," + z;
    }

    /** Marks one column in a profile; false if it can't stand there. */
    private static boolean markColumn(ServerLevel level, BlockPos bell, Pal pal, Works.Plan wp, int x, int z, int pf,
            List<Works.Task> out, Set<String> keys, boolean hand, int refY) {
        Col c = pal.cols.get(colKey(x, z));
        int y;
        if (c != null) {
            y = c.y;
        } else {
            BlockPos g = refY == Integer.MIN_VALUE ? groundUnder(level, bell, x, z) : groundNear(level, bell, x, z, refY);
            BlockState s = level.getBlockState(g);
            if (s.isAir() || !s.getFluidState().isEmpty() || Builds.inside(level, g) || Builds.inside(level, g.above())
                    || Paths.laidAt(level, g)) {
                return false;
            }
            y = g.getY() + 1;
        }
        String[] l = layers(pal.profiles.get(pf));
        for (int i = 0; i < LAYERS; i++) {
            BlockPos pos = new BlockPos(x, y + i, z);
            String k = Works.key(pos);
            Works.Placed had = wp.placed.get(k);
            keys.add(k); // whatever was queued here before is off
            if (l[i].isEmpty()) {
                if (had != null) {
                    out.add(new Works.Task(pos, "", true, true));
                }
            } else if (had == null || !had.item.equals(l[i]) || !level.getBlockState(pos).is(Works.block(l[i]))) {
                Works.Task t = new Works.Task(pos, l[i], false, false);
                t.clear = terrainSlab(level.getBlockState(pos)); // a terrain slab gives way to the column
                out.add(t);
            }
        }
        Col nc = new Col();
        nc.y = y;
        nc.profile = pf;
        nc.hand = hand;
        if (c != null) {
            nc.fill = c.fill; // it keeps the footing it stands on
            nc.plug = c.plug;
            nc.plugTop = c.plugTop;
        }
        pal.cols.put(colKey(x, z), nc);
        return true;
    }

    /** Takes a column down (only what the crews put up). */
    private static void takeColumn(ServerLevel level, BlockPos bell, Pal pal, Works.Plan wp, int x, int z,
            List<Works.Task> out, Set<String> keys) {
        Col c = pal.cols.remove(colKey(x, z));
        int y = c != null ? c.y : groundUnder(level, bell, x, z).getY() + 1;
        List<BlockPos> at = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            at.add(new BlockPos(x, y + i, z));
        }
        if (c != null) {
            for (int i = 1; i <= c.fill; i++) {
                at.add(new BlockPos(x, c.y - i, z)); // its footing comes out too, from the top down
            }
            for (int i = 0; i < c.plug; i++) {
                at.add(new BlockPos(x, c.plugTop - i, z));
            }
        }
        for (BlockPos pos : at) {
            keys.add(Works.key(pos));
            if (wp.placed.containsKey(Works.key(pos))) {
                out.add(new Works.Task(pos, "", true, true));
            }
        }
    }

    /** The columns from a to b, each step to a side-neighbour (so a wall never joins only at a corner). */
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

    // ---------------------------------------------------------------- the village's own ring

    /**
     * Raises one column of the village's ring palisade: the first profile, or (at a gateway) the third. Blocks it must
     * be given come from Supplies; when there are none, the default block goes in instead. Built round anything in the way.
     */
    static void raiseAuto(ServerLevel level, BlockPos bell, BlockPos g, int pf, int fill, int plug, int plugTop) {
        BlockPos main = Crimes.main(level, bell);
        Pal pal = pal(level, main);
        Works.Plan wp = Works.plan(Builds.vkey(level, main));
        String[] l = layers(pal.profiles.get(pf)), dl = layers(defaults(level, main).get(pf));
        Col col = new Col();
        col.y = g.getY() + 1 + fill;
        col.profile = pf;
        col.fill = fill;
        col.plug = plug;
        col.plugTop = plugTop;
        pal.cols.put(colKey(g.getX(), g.getZ()), col);
        // the footing first, from the bottom up (it holds up the ground over a hollow before anything above is touched)
        String[] f = footing(level, main, pal, pf);
        for (int y = plugTop - plug + 1; y <= plugTop; y++) {
            layAuto(level, main, wp, new BlockPos(g.getX(), y, g.getZ()), f[0], f[1]);
        }
        for (int i = 1; i <= fill; i++) {
            layAuto(level, main, wp, g.above(i), f[0], f[1]);
        }
        for (int i = 0; i < LAYERS; i++) {
            if (!l[i].isEmpty()) {
                layAuto(level, main, wp, new BlockPos(g.getX(), col.y + i, g.getZ()), l[i], dl[i]);
            }
        }
    }

    /**
     * The village's own palisade marks a column for its crews to raise (rather than raising it at once): the footing
     * from the bottom up, then the profile's layers. Precious blocks fall back to the default when Supplies are short.
     */
    static void markAuto(ServerLevel level, BlockPos bell, BlockPos g, int pf, int fill, int plug, int plugTop) {
        BlockPos main = Crimes.main(level, bell);
        Pal pal = pal(level, main);
        Works.Plan wp = Works.plan(Builds.vkey(level, main));
        String[] l = layers(pal.profiles.get(pf)), dl = layers(defaults(level, main).get(pf));
        Col col = new Col();
        col.y = g.getY() + 1 + fill;
        col.profile = pf;
        col.fill = fill;
        col.plug = plug;
        col.plugTop = plugTop;
        pal.cols.put(colKey(g.getX(), g.getZ()), col);
        List<Works.Task> tasks = new ArrayList<>();
        String[] f = footing(level, main, pal, pf);
        for (int y = plugTop - plug + 1; y <= plugTop; y++) {
            markOne(level, wp, tasks, new BlockPos(g.getX(), y, g.getZ()), f[0], f[1]);
        }
        for (int i = 1; i <= fill; i++) {
            markOne(level, wp, tasks, g.above(i), f[0], f[1]);
        }
        for (int i = 0; i < LAYERS; i++) {
            if (!l[i].isEmpty()) {
                markOne(level, wp, tasks, new BlockPos(g.getX(), col.y + i, g.getZ()), l[i], dl[i]);
            }
        }
        Works.addAuto(wp, tasks);
    }

    private static void markOne(ServerLevel level, Works.Plan wp, List<Works.Task> tasks, BlockPos q, String id, String def) {
        if (!clearable(level.getBlockState(q))) {
            wp.blocked.add(Works.key(q));
            return;
        }
        String use = id.isEmpty() ? def : id;
        if (use.isEmpty() || Works.block(use) == null) {
            return;
        }
        Works.Task t = new Works.Task(q, use, false, false);
        t.fallback = def.equals(use) ? "" : def;
        t.clear = true;
        tasks.add(t);
    }

    /** What a column's footing is made of: the bottom block of its profile (of the Wall profile, at a gateway). */
    private static String[] footing(ServerLevel level, BlockPos main, Pal pal, int pf) {
        List<Profile> def = defaults(level, main);
        for (int p : new int[] {pf, 0}) {
            if (p >= pal.profiles.size() || p >= def.size()) {
                continue;
            }
            String id = layers(pal.profiles.get(p))[0], d = layers(def.get(p))[0];
            if (!id.isEmpty() || !d.isEmpty()) {
                return new String[] {id.isEmpty() ? d : id, d.isEmpty() ? id : d};
            }
        }
        return new String[] {"minecraft:cobblestone", "minecraft:cobblestone"};
    }

    /** The footing under a ring column (a dip filled, a hollow closed) comes down with it: what the crews put in. */
    private static void takeFooting(ServerLevel level, BlockPos bell, int x, int z, Col c) {
        for (int i = 1; i <= c.fill; i++) {
            BlockPos q = new BlockPos(x, c.y - i, z);
            if (takeBack(level, bell, q)) {
                level.setBlock(q, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
            }
        }
        for (int i = 0; i < c.plug; i++) {
            BlockPos q = new BlockPos(x, c.plugTop - i, z);
            if (takeBack(level, bell, q)) {
                level.setBlock(q, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
            }
        }
    }

    /** A column of the village's own ring taken down whole, footing and all, and off the map (a player's stays). */
    static void takeDown(ServerLevel level, BlockPos bell, int x, int z) {
        Col c = pal(level, bell).cols.get(colKey(x, z));
        if (c == null || c.hand) {
            return;
        }
        Works.Plan wp = Works.all().get(Builds.vkey(level, Crimes.main(level, bell)));
        for (int i = LAYERS; i >= 0; i--) {
            BlockPos q = new BlockPos(x, c.y + i, z);
            if (takeBack(level, bell, q)) {
                level.setBlock(q, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
            }
            if (wp != null) {
                wp.blocked.remove(Works.key(q));
            }
        }
        takeFooting(level, bell, x, z, c);
        forget(level, bell, x, z);
    }

    /** The village's own ring column here (not a player's), or null. */
    static Col autoColAt(ServerLevel level, BlockPos bell, int x, int z) {
        Col c = pal(level, bell).cols.get(colKey(x, z));
        return c == null || c.hand ? null : c;
    }

    /** The ground a column of this village's palisade stands on (under any footing), or MIN_VALUE if there's none. */
    static int groundY(ServerLevel level, BlockPos bell, int x, int z) {
        Col c = pal(level, bell).cols.get(colKey(x, z));
        return c == null ? Integer.MIN_VALUE : c.y - 1 - c.fill;
    }

    /**
     * A half block of ground that Countered's Terrain Slabs laid over the land, or a plant it set on one: a column
     * stands on the ground beneath and takes its place (a whole, doubled slab is ground like any other).
     */
    static boolean terrainSlab(BlockState s) {
        if (!"terrain_slabs".equals(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(s.getBlock()).getNamespace())) {
            return false;
        }
        return !s.hasProperty(BlockStateProperties.SLAB_TYPE)
                || s.getValue(BlockStateProperties.SLAB_TYPE) != net.minecraft.world.level.block.state.properties.SlabType.DOUBLE;
    }

    /** Can a column's block go in here: nothing there but air, plants, a tree, a cactus, or a terrain slab (cleared for it)? */
    static boolean clearable(BlockState s) {
        return s.isAir() || s.is(BlockTags.REPLACEABLE) || s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS) || terrainSlab(s)
                || s.is(net.minecraft.world.level.block.Blocks.CACTUS) || s.is(net.minecraft.world.level.block.Blocks.BAMBOO)
                || s.is(net.minecraft.world.level.block.Blocks.SUGAR_CANE) || s.is(net.minecraft.world.level.block.Blocks.WATER)
                || s.is(net.minecraft.world.level.block.Blocks.KELP) || s.is(net.minecraft.world.level.block.Blocks.KELP_PLANT)
                || s.getBlock() instanceof net.minecraft.world.level.block.BushBlock
                        && !(s.getBlock() instanceof net.minecraft.world.level.block.CropBlock) && !s.hasBlockEntity();
    }

    /** One block of the ring going in: given from Supplies, or the default when there's none. Round anything in the way. */
    private static void layAuto(ServerLevel level, BlockPos main, Works.Plan wp, BlockPos q, String id, String def) {
        BlockState s = level.getBlockState(q);
        if (!clearable(s)) {
            wp.blocked.add(Works.key(q));
            return;
        }
        boolean supplied = !free(level, main, id);
        if (supplied && Storehouse.take(level, main, id, 1) == 0) {
            id = def;
            supplied = false;
        }
        Block b = Works.block(id);
        if (b == null || id.isEmpty()) {
            return;
        }
        level.setBlock(q, Block.updateFromNeighbourShapes(b.defaultBlockState(), level, q), 3);
        wp.placed.put(Works.key(q), new Works.Placed(id, supplied));
    }

    /** Is there a column of the village's own ring here (not a player's)? Its profile, or -1. */
    static int autoProfile(ServerLevel level, BlockPos bell, int x, int z) {
        Col c = pal(level, bell).cols.get(colKey(x, z));
        return c == null || c.hand ? -1 : c.profile;
    }

    /**
     * A column of the village's own ring turned to another profile (a gateway that wasn't one becomes wall, the
     * columns beside a gateway become pillars): what differs comes down (given blocks back to Supplies) and goes in anew.
     */
    static void reprofile(ServerLevel level, BlockPos bell, int x, int z, int pf) {
        BlockPos main = Crimes.main(level, bell);
        Pal pal = pal(level, main);
        Col c = pal.cols.get(colKey(x, z));
        if (c == null || c.hand || c.profile == pf) {
            return;
        }
        Works.Plan wp = Works.plan(Builds.vkey(level, main));
        String[] l = layers(pal.profiles.get(pf)), dl = layers(defaults(level, main).get(pf));
        for (int i = 0; i < LAYERS; i++) {
            BlockPos q = new BlockPos(x, c.y + i, z);
            String k = Works.key(q);
            Works.Placed had = wp.placed.get(k);
            Block hb = had == null ? null : Works.block(had.item);
            if (had != null && had.item.equals(l[i]) && hb != null && level.getBlockState(q).is(hb)) {
                continue;
            }
            if (had != null) {
                wp.placed.remove(k);
                if (had.supplied) {
                    Works.give(level, main, had.item, 1);
                }
                if (hb != null && level.getBlockState(q).is(hb)) {
                    level.setBlock(q, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                }
            }
            wp.blocked.remove(k);
            if (!l[i].isEmpty()) {
                layAuto(level, main, wp, q, l[i], dl[i]);
            }
        }
        c.profile = pf;
    }

    /** One block of the ring coming down: true if the crews put it up (and what was given goes back to Supplies). */
    static boolean takeBack(ServerLevel level, BlockPos bell, BlockPos q) {
        BlockPos main = Crimes.main(level, bell);
        Works.Plan wp = Works.all().get(Builds.vkey(level, main));
        Works.Placed pl = wp == null ? null : wp.placed.get(Works.key(q));
        if (pl == null || Works.block(pl.item) == null || !level.getBlockState(q).is(Works.block(pl.item))) {
            return false;
        }
        wp.placed.remove(Works.key(q));
        if (pl.supplied) {
            Works.give(level, main, pl.item, 1);
        }
        return true;
    }

    // ---------------------------------------------------------------- the Palisade Framer

    /** One tool for every profile (the kind is ignored: tools from before were Wall, Window and Gate tools). */
    static ItemStack tool(ServerLevel level, String kind, boolean infinite, String vk) {
        ItemStack s = new ItemStack(ModItems.PALISADE_TOOL.get());
        s.set(DataComponents.CUSTOM_NAME, Component.literal("Palisade Framer")
                .setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        s.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Right-click the ground, point to point,").withStyle(ChatFormatting.GRAY),
                Component.literal("to mark a palisade for the village to raise.").withStyle(ChatFormatting.GRAY),
                Component.literal("Sneak + scroll to change the profile.").withStyle(ChatFormatting.GRAY),
                Component.literal("Right-click the air to finish a line.").withStyle(ChatFormatting.GRAY),
                Component.literal("Sneak-click two points to take one down.").withStyle(ChatFormatting.GRAY),
                Component.literal(infinite ? "Never wears out." : "Each column marked uses it up a little.")
                        .withStyle(ChatFormatting.DARK_GRAY))));
        if (infinite) {
            s.set(DataComponents.UNBREAKABLE, new Unbreakable(false));
            level.registryAccess().registry(Registries.ENCHANTMENT)
                    .flatMap(r -> r.getHolder(Enchantments.INFINITY)).ifPresent(h -> s.enchant(h, 1));
        } else {
            s.set(DataComponents.MAX_DAMAGE, Math.max(1, LifeSettings.get().palisadeToolUses));
            s.set(DataComponents.DAMAGE, 0);
        }
        CustomData.update(DataComponents.CUSTOM_DATA, s, t -> {
            t.putString(TOOL, "palisade");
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

    static String kindOf(ItemStack s) {
        return Works.tag(s).getString(TOOL);
    }

    private static void rename(ItemStack held, String profile) {
        held.set(DataComponents.CUSTOM_NAME, Component.literal("Palisade Framer · " + profile)
                .setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
    }

    /** The job the tool is adding to (if it's still going and of the same sort), else a new one. */
    private static void addTasks(Works.Plan wp, ItemStack held, String label, List<Works.Task> tasks) {
        int cur = Works.tag(held).getInt("job");
        for (Works.Job j : wp.jobs) {
            if (j.id == cur && j.kind.equals("palisade") && j.label.equals(label) && !j.tasks.isEmpty()) {
                for (Works.Task t : tasks) {
                    j.tasks.add(t);
                    j.all.add(new int[] {t.x, t.y, t.z});
                }
                j.total += tasks.size();
                return;
            }
        }
        int id = Works.newJob(wp, "palisade", label, tasks).id;
        Works.setTag(held, x -> x.putInt("job", id));
    }

    /** A line left this long (game ticks) is over: the next click starts a new one. */
    private static final long CHAIN = 2400;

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
        BlockPos bell = Works.toolBell(level, p, held, at, "palisades for the village to raise");
        if (bell == null) {
            return;
        }
        Pal pal = pal(level, bell);
        Works.Plan wp = Works.plan(Builds.vkey(level, bell));
        var t = Works.tag(held);
        int pf = Math.floorMod(t.getInt("pf"), 6);
        boolean take = p.isSecondaryUseActive();
        String k = take ? "u" : "p";
        long now = level.getGameTime();
        boolean chain = t.contains(k + "x") && now - t.getLong(k + "t") < CHAIN;
        if (take && !chain) {
            Works.setTag(held, x -> {
                x.putInt("ux", at.getX());
                x.putInt("uz", at.getZ());
                x.putLong("ut", now);
            });
            Works.say(p, "Taking down: ~~sneak-click where it ends (this column again for just this one).~~", ChatFormatting.GOLD);
            return;
        }
        int ax = chain ? t.getInt(k + "x") : at.getX(), az = chain ? t.getInt(k + "z") : at.getZ();
        int ay = chain && t.contains(k + "y") ? t.getInt(k + "y") : at.getY();
        List<int[]> line = line(ax, az, at.getX(), at.getZ());
        int max = Math.max(4, LifeSettings.get().pathMaxLength);
        if (line.size() > max + 1) {
            line = line.subList(0, max + 1);
        }
        if (!take && chain) {
            if (line.size() == 1) {
                return; // the same column again (a held right-click)
            }
            line = line.subList(1, line.size()); // where the line left off is marked already
        }
        List<Works.Task> tasks = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        int cols = 0, skipped = 0, left = Works.usesLeft(held);
        for (int[] c : line) {
            if (take) {
                takeColumn(level, bell, pal, wp, c[0], c[1], tasks, keys);
            } else if (cols < left) {
                double along = Math.hypot(c[0] - ax, c[1] - az), whole = Math.max(1, Math.hypot(at.getX() - ax, at.getZ() - az));
                int refY = (int) Math.round(ay + (at.getY() - ay) * Math.min(1, along / whole));
                if (markColumn(level, bell, pal, wp, c[0], c[1], pf, tasks, keys, true, refY)) {
                    cols++;
                } else {
                    skipped++;
                }
            }
        }
        int[] end = line.get(line.size() - 1);
        Works.setTag(held, x -> {
            if (take) {
                x.remove("ux");
                x.remove("uz");
                x.remove("ut");
            } else {
                x.putInt("px", end[0]);
                x.putInt("pz", end[1]);
                x.putInt("py", at.getY());
                x.putLong("pt", now);
            }
        });
        Works.unmark(wp, keys);
        if (!tasks.isEmpty()) {
            addTasks(wp, held, take ? "Taking down" : pal.profiles.get(pf).name, tasks);
        }
        LifeState.save();
        if (take && PlanNotices.isPlan(held) && !tasks.isEmpty()) {
            Set<Long> cs = new HashSet<>();
            for (Works.Task tk : tasks) {
                cs.add(BlockPos.asLong(tk.x, 0, tk.z));
            }
            if (!Works.wear(level, p, held, cs.size())) {
                Works.say(p, "Marked [[" + cs.size() + "]]" + (cs.size() == 1 ? " column" : " columns")
                        + " to take down; that's the last of the [[Plans]] work.", ChatFormatting.GOLD);
                return;
            }
        }
        if (take) {
            Works.say(p, tasks.isEmpty() ? "There's no palisade there to take down." : "Marked [[" + tasks.size() + "]]"
                    + (tasks.size() == 1 ? " block" : " blocks") + " to take down.", tasks.isEmpty() ? ChatFormatting.GRAY
                    : ChatFormatting.GOLD);
            return;
        }
        boolean ok = Works.wear(level, p, held, cols);
        String msg = cols == 0 ? "Nowhere there for a palisade to stand." : "Marked [[" + cols + "]]" + (cols == 1 ? " column" : " columns")
                + " (" + Msg.g(pal.profiles.get(pf).name) + ")" + (skipped > 0 ? ", !!" + skipped + " skipped!!" : "")
                + (ok ? ". ~~Click the next point, or the air to finish.~~" : "; the tool is !!worn out!!.");
        Works.say(p, msg, cols == 0 ? ChatFormatting.RED : ChatFormatting.GOLD);
    }

    static void onRightClickItem(PlayerInteractEvent.RightClickItem e) {
        ItemStack held = e.getItemStack();
        if (!isTool(held)) {
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (!(e.getEntity() instanceof ServerPlayer p)) {
            return;
        }
        if (p.isSecondaryUseActive()) {
            turn(p, 1);
            return;
        }
        var t = Works.tag(held);
        if (t.contains("px") || t.contains("ux")) {
            Works.setTag(held, x -> {
                for (String r : new String[] {"px", "pz", "pt", "ux", "uz", "ut", "job"}) {
                    x.remove(r);
                }
            });
            Works.say(p, "**Palisade finished.**", ChatFormatting.GOLD);
        } else {
            Works.say(p, "~~Sneak + scroll to change the profile.~~", ChatFormatting.GOLD);
        }
    }

    /** Sneak + scroll (or sneak + right-click the air): the tool's next or previous profile. */
    static void turn(ServerPlayer p, int d) {
        ItemStack held = p.getMainHandItem();
        if (!isTool(held) || !(p.level() instanceof ServerLevel level)) {
            return;
        }
        var t = Works.tag(held);
        int pf = Math.floorMod(t.getInt("pf") + d, 6);
        Works.setTag(held, x -> {
            x.putInt("pf", pf);
            x.remove("job");
        });
        String vk = t.getString("vk");
        BlockPos bell = vk.isEmpty() ? Crimes.bell(level, p.blockPosition(), 64) : Works.bellOf(level, vk);
        String name = bell != null ? pal(level, bell).profiles.get(pf).name : NAMES[pf];
        rename(held, name);
    }

    // ---------------------------------------------------------------- the profile editor (VillagesRebuiltProfileScreen)

    private record Edit(String dim, BlockPos bell) {
    }

    private static final Map<java.util.UUID, Edit> EDITING = new java.util.HashMap<>();

    static void init() {
        Net.on("palsave", (p, choice, text, t) -> saved(p, choice));
        Net.on("palscroll", (p, choice, text, t) -> turn(p, "-1".equals(choice) ? -1 : 1));
    }

    static void clear() {
        EDITING.clear();
        WORTHLESS.clear();
        uncraft = null;
        madeFrom = null;
    }

    private static List<String> flat(List<Profile> ps) {
        List<String> out = new ArrayList<>();
        for (Profile p : ps) {
            out.add(p.name);
            out.addAll(p.blocks);
        }
        return out;
    }

    static void openEditor(ServerPlayer p, ServerLevel level, BlockPos bell, int sel) {
        EDITING.put(p.getUUID(), new Edit(level.dimension().location().toString(), bell));
        List<String> free = new ArrayList<>();
        for (String id : LifeSettings.get().palisadeBlocks) {
            if (usable(Works.block(id)) && !free.contains(id)) {
                free.add(id);
            }
        }
        if (LifeSettings.get().palisadeFreeDecor) {
            List<String> kept = new ArrayList<>();
            for (String id : pickable()) { // common decor blocks are free too
                if (!free.contains(id) && worthless(level, id)) {
                    free.add(id);
                } else if (!free.contains(id)) {
                    kept.add(id);
                }
            }
            if (!loggedFree) {
                loggedFree = true;
                VillagesRebuilt.LOG.info("[villages_rebuilt] Palisade blocks: {} free; not free ({}): {}", free.size(), kept.size(), kept);
            }
        }
        List<String> stock = new ArrayList<>();
        Storehouse.contents(level, bell).forEach((id, n) -> {
            if (!free.contains(id) && usable(Works.block(id)) && !free(level, bell, id)) {
                stock.add(id + "=" + n);
            }
        });
        Net.edit(p, new Net.Profiles(Standing.placeName(level, bell) + ": Palisade Profiles", sel,
                flat(pal(level, bell).profiles), flat(defaults(level, bell)), free, stock));
    }

    /** A block the editor may set: open, free, in Supplies, or what was there already. */
    private static boolean ok(ServerLevel level, BlockPos bell, String id, String was) {
        return id.isEmpty() || id.equals(was) || usable(Works.block(id))
                && (free(level, bell, id) || Storehouse.count(level, bell, id) > 0);
    }

    private static List<String> PICKABLE;

    /**
     * Every block a palisade can be built of, by id: whole blocks, slabs, stairs, walls, fences and panes (vanilla's
     * and mods'), each with an item to give.
     */
    private static List<String> pickable() {
        if (PICKABLE == null) {
            List<String> out = new ArrayList<>();
            for (Block b : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
                if (!usable(b) || b.asItem() == Items.AIR) {
                    continue;
                }
                BlockState s = b.defaultBlockState();
                boolean shape = b instanceof net.minecraft.world.level.block.SlabBlock
                        || b instanceof net.minecraft.world.level.block.StairBlock
                        || b instanceof net.minecraft.world.level.block.WallBlock
                        || b instanceof net.minecraft.world.level.block.FenceBlock
                        || b instanceof net.minecraft.world.level.block.IronBarsBlock;
                boolean whole;
                try {
                    whole = s.isCollisionShapeFullBlock(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                            && s.getRenderShape() == net.minecraft.world.level.block.RenderShape.MODEL;
                } catch (RuntimeException ex) {
                    whole = false;
                }
                if ((shape || whole) && !(b instanceof net.minecraft.world.level.block.LeavesBlock)
                        && !(b instanceof net.minecraft.world.level.block.InfestedBlock) && s.getFluidState().isEmpty()) {
                    out.add(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b).toString());
                }
            }
            PICKABLE = out;
        }
        return PICKABLE;
    }

    private static void saved(ServerPlayer p, String choice) {
        Edit e = EDITING.get(p.getUUID());
        ServerLevel level = p.serverLevel();
        if (e == null || !e.dim().equals(level.dimension().location().toString())) {
            return;
        }
        String[] f = choice.split("\n", -1);
        if (f.length != 6 * (LAYERS + 1)) {
            return;
        }
        Pal pal = pal(level, e.bell());
        for (int i = 0; i < 6; i++) {
            Profile pr = pal.profiles.get(i);
            String n = f[i * (LAYERS + 1)].trim();
            if (!n.isEmpty()) {
                pr.name = n.length() > 24 ? n.substring(0, 24) : n;
            }
            for (int k = 0; k < LAYERS; k++) {
                String id = f[i * (LAYERS + 1) + 1 + k];
                if (ok(level, e.bell(), id, pr.blocks.get(k))) {
                    pr.blocks.set(k, id);
                }
            }
        }
        LifeState.save();
        Works.say(p, outdated(level, e.bell()).isEmpty() ? "Palisade profiles saved."
                : "Palisade profiles saved. ~~Refresh Palisades on the Ledger to rebuild the walls with them.~~", ChatFormatting.GOLD);
    }

    // ---------------------------------------------------------------- refreshing to the profiles

    /** Columns standing (or marked) that don't match their profile any more, and aren't already being redone. */
    static List<String> outdated(ServerLevel level, BlockPos bell) {
        Pal pal = pal(level, bell);
        Works.Plan wp = Works.plan(Builds.vkey(level, Crimes.main(level, bell)));
        Set<String> pending = new HashSet<>();
        for (Works.Job j : wp.jobs) {
            for (Works.Task t : j.tasks) {
                pending.add(Works.key(t.pos()));
            }
        }
        List<String> out = new ArrayList<>();
        for (var en : pal.cols.entrySet()) {
            Col c = en.getValue();
            String[] xz = en.getKey().split(",");
            int x = Integer.parseInt(xz[0]), z = Integer.parseInt(xz[1]);
            String[] l = layers(pal.profiles.get(Math.floorMod(c.profile, 6)));
            for (int i = 0; i < LAYERS; i++) {
                String k = Works.key(new BlockPos(x, c.y + i, z));
                if (pending.contains(k) || wp.blocked.contains(k)) {
                    continue;
                }
                Works.Placed had = wp.placed.get(k);
                if (l[i].isEmpty() ? had != null : had == null || !had.item.equals(l[i])) {
                    out.add(en.getKey());
                    break;
                }
            }
        }
        return out;
    }

    /** Has the crews rebuild every outdated column; how many. */
    static int refresh(ServerLevel level, BlockPos bell, String label) {
        Pal pal = pal(level, bell);
        Works.Plan wp = Works.plan(Builds.vkey(level, Crimes.main(level, bell)));
        List<String> cols = outdated(level, bell);
        List<Works.Task> tasks = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (String k : cols) {
            Col c = pal.cols.get(k);
            String[] xz = k.split(",");
            markColumn(level, bell, pal, wp, Integer.parseInt(xz[0]), Integer.parseInt(xz[1]), Math.floorMod(c.profile, 6),
                    tasks, keys, c.hand, Integer.MIN_VALUE);
        }
        Works.unmark(wp, keys);
        if (!tasks.isEmpty()) {
            Works.newJob(wp, "palisade", label, tasks);
        }
        LifeState.save();
        return cols.size();
    }

    // ---------------------------------------------------------------- the village's ring, taken over

    /**
     * A village with no ring of its own has a palisade a player laid out. (Asked only before the village raises its
     * own, so every column there is a player's: marked so, for those laid out before columns were told apart.)
     */
    static boolean handLaid(ServerLevel level, BlockPos bell) {
        Pal pal = pal(level, bell);
        for (Col c : pal.cols.values()) {
            c.hand = true;
        }
        return !pal.cols.isEmpty();
    }

    /** A column a player marked. */
    static boolean handCol(ServerLevel level, BlockPos bell, int x, int z) {
        Col c = pal(level, bell).cols.get(colKey(x, z));
        return c != null && c.hand;
    }

    /**
     * The ground under a palisade column that can be walked through (a gateway: its two lowest blocks open), or null.
     * Paths may be laid there, under the gate.
     */
    static BlockPos gateGround(ServerLevel level, BlockPos bell, int x, int z) {
        Col c = pal(level, bell).cols.get(colKey(x, z));
        if (c == null) {
            return null;
        }
        BlockPos g = new BlockPos(x, c.y - 1, z);
        for (int i = 1; i <= 2; i++) {
            BlockPos q = g.above(i);
            if (!level.getBlockState(q).getCollisionShape(level, q).isEmpty()) {
                return null;
            }
        }
        BlockState s = level.getBlockState(g);
        return s.isAir() || !s.getFluidState().isEmpty() ? null : g;
    }

    /** True if a walk-through palisade column stands within {@code r} blocks of this spot. */
    static boolean nearGate(ServerLevel level, BlockPos bell, int x, int z, int r) {
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                if (gateGround(level, bell, x + dx, z + dz) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The palisade column standing (or marked) at x, z, in whichever village here: {village key, column}, or null. */
    private static Object[] colAnywhere(ServerLevel level, int x, int z) {
        if (LifeState.data.pals == null || LifeState.data.pals.isEmpty()) {
            return null;
        }
        String dim = level.dimension().location() + "|", k = colKey(x, z);
        for (var e : LifeState.data.pals.entrySet()) {
            Col c = e.getKey().startsWith(dim) && e.getValue().cols != null ? e.getValue().cols.get(k) : null;
            if (c != null) {
                return new Object[] {e.getKey(), c, e.getValue()};
            }
        }
        return null;
    }

    /** A palisade column (any village's) at x, z. */
    static boolean colAt(ServerLevel level, int x, int z) {
        return colAnywhere(level, x, z) != null;
    }

    /** A palisade column a player marked at x, z. */
    static boolean handAt(ServerLevel level, int x, int z) {
        Object[] f = colAnywhere(level, x, z);
        return f != null && ((Col) f[1]).hand;
    }

    /**
     * A palisade column gives way (to a house, or a street the village lays): the blocks the crews put up come down
     * (what was given goes back to Supplies), anything still to do there is dropped, and it's off the map.
     */
    static void giveWay(ServerLevel level, int x, int z) {
        Object[] f = colAnywhere(level, x, z);
        if (f == null) {
            return;
        }
        String vk = (String) f[0];
        Col c = (Col) f[1];
        Pal pal = (Pal) f[2];
        BlockPos main;
        try {
            String[] p = vk.substring(vk.lastIndexOf('|') + 1).split(",");
            main = new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
        } catch (RuntimeException ex) {
            return;
        }
        Works.Plan wp = Works.all().get(vk);
        if (wp != null) {
            // its footing stays where it is, as ground for what comes (no longer the wall's)
            for (int i = 1; i <= c.fill; i++) {
                wp.placed.remove(Works.key(new BlockPos(x, c.y - i, z)));
            }
            for (int i = 0; i < c.plug; i++) {
                wp.placed.remove(Works.key(new BlockPos(x, c.plugTop - i, z)));
            }
            for (int i = 0; i < LAYERS; i++) {
                BlockPos q = new BlockPos(x, c.y + i, z);
                Works.Placed pl = wp.placed.remove(Works.key(q));
                if (pl != null) {
                    if (pl.supplied) {
                        Works.give(level, main, pl.item, 1);
                    }
                    level.setBlock(q, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                }
            }
            for (Works.Job j : wp.jobs) {
                if (j.kind.equals("palisade")) {
                    int before = j.tasks.size();
                    j.tasks.removeIf(tk -> tk.x == x && tk.z == z);
                    j.total -= before - j.tasks.size();
                }
            }
        }
        pal.cols.remove(colKey(x, z));
        LifeState.save();
    }

    /** A block of a palisade column (the village's or one a player marked): not for the Deconstruction Marker. */
    static boolean guarded(ServerLevel level, BlockPos bell, BlockPos q) {
        Col c = pal(level, bell).cols.get(colKey(q.getX(), q.getZ()));
        return c != null && q.getY() >= c.y && q.getY() <= c.y + 8 && !level.getBlockState(q).isAir();
    }

    /** A column of the village's own wall. */
    static boolean autoCol(ServerLevel level, BlockPos bell, int x, int z) {
        Col c = pal(level, bell).cols.get(colKey(x, z));
        return c != null && !c.hand;
    }

    /** Where a column of the village's own ring starts (its lowest block), or MIN_VALUE if there's none. */
    static int colY(ServerLevel level, BlockPos bell, int x, int z) {
        Col c = pal(level, bell).cols.get(colKey(x, z));
        return c == null || c.hand ? Integer.MIN_VALUE : c.y;
    }

    /** A ring column coming down: off the map. */
    static void forget(ServerLevel level, BlockPos bell, int x, int z) {
        pal(level, bell).cols.remove(colKey(x, z));
    }

    /**
     * The ring palisade raised before profiles (stacked logs or sandstone, open gaps at the quarters) is taken over: its
     * columns go on the map (the Gate profile at the quarters and where streets go out, Wall elsewhere), its blocks
     * count as the village's own, and then the crews rebuild it. A stretch at a time, as the land is loaded. True when done.
     */
    static boolean adopt(ServerLevel level, Settlements.Settlement st, BlockPos bell) {
        Pal pal = pal(level, bell);
        if (pal.adoptedR == st.wallR) {
            return true;
        }
        List<int[]> ring = Builds.ring(bell, st.wallR);
        int upTo = st.wallDone ? ring.size() : Math.min(st.wallAt, ring.size());
        Works.Plan wp = Works.plan(Builds.vkey(level, Crimes.main(level, bell)));
        Block wall = Builds.wallBlock(st.style).getBlock();
        String wallId = Works.itemId(wall);
        int n = 0;
        while (pal.adoptAt < upTo && n < 48) {
            int[] c = ring.get(pal.adoptAt);
            if (!level.hasChunkAt(new BlockPos(c[0], 0, c[1]))) {
                LifeState.save();
                return false;
            }
            pal.adoptAt++;
            n++;
            if (pal.cols.containsKey(colKey(c[0], c[1]))) {
                continue;
            }
            BlockPos g = Builds.groundAtPublic(level, c[0], c[1]);
            for (int i = 0; i < 6 && level.getBlockState(g).is(wall); i++) {
                g = g.below();
            }
            int found = 0;
            for (int y = 1; y <= 5; y++) {
                BlockPos q = g.above(y);
                String k = Works.key(q);
                if (wp.placed.containsKey(k)) {
                    found++;
                } else if (level.getBlockState(q).is(wall)) {
                    wp.placed.put(k, new Works.Placed(wallId, false));
                    found++;
                } else {
                    break;
                }
            }
            boolean gate = Builds.gateway(level, bell.getX(), bell.getZ(), c[0], c[1]) || Builds.quarterGate(bell, c, st.wallR);
            BlockState gs = level.getBlockState(g);
            if (found > 0 || gate && !gs.isAir() && gs.getFluidState().isEmpty() && !Builds.inside(level, g.above())) {
                Col col = new Col();
                col.y = g.getY() + 1;
                col.profile = gate ? 2 : 0;
                pal.cols.put(colKey(c[0], c[1]), col);
            }
        }
        if (pal.adoptAt < upTo) {
            LifeState.save();
            return false;
        }
        pal.adoptedR = st.wallR;
        pal.adoptAt = 0;
        st.gates = true;
        if (st.wallDone) {
            st.wallTopAt = -1;
        }
        int redo = refresh(level, bell, "Rebuilding the palisade");
        if (redo > 0) {
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} is rebuilding {} palisade columns", st.name, redo);
        }
        LifeState.save();
        return true;
    }

    // ---------------------------------------------------------------- the Ledger's Palisades page

    static List<Net.Row> rows(ServerLevel level, BlockPos bell) {
        Pal pal = pal(level, bell);
        Works.Plan wp = Works.plan(Builds.vkey(level, bell));
        List<Net.Row> out = new ArrayList<>();
        int todo = 0, down = 0;
        Map<String, Integer> need = new LinkedHashMap<>();
        for (Works.Job j : wp.jobs) {
            if (!j.kind.equals("palisade")) {
                continue;
            }
            for (Works.Task t : j.tasks) {
                if (t.remove) {
                    down++;
                } else {
                    todo++;
                    if (!free(level, bell, t.item) && t.fallback.isEmpty()) {
                        need.merge(t.item, 1, Integer::sum);
                    }
                }
            }
        }
        out.add(new Net.Row("Scheduled: " + todo + (todo == 1 ? " block" : " blocks") + (down > 0 ? ", " + down
                + " to take down" : ""), pal.cols.size() + (pal.cols.size() == 1 ? " column" : " columns") + " marked so far"));
        Settlements.Settlement st = Settlements.wall(level, bell);
        String ring;
        if (pal.ownOff) {
            ring = "Off: the village raises none of its own";
        } else if (!LifeSettings.get().palisades) {
            ring = "Turned off in the settings";
        } else if ((st == null || st.wallR == 0) && handLaid(level, bell)) {
            ring = "None: the village keeps the palisade you laid out";
        } else if (st == null || st.wallR == 0) {
            ring = "Begins at " + LifeSettings.get().palisadeVillagers + " villagers: " + pal.profiles.get(0).name
                    + ", with " + pal.profiles.get(2).name + " at the gateways";
        } else if (!st.wallDone) {
            String pause = Builds.wallPause(level, bell);
            ring = Builds.wallPercent(level, bell, st) + (st.lobesReady < Builds.lobes(st).size() ? "% of a new lobe raised"
                    : "% raised, " + st.wallR + " blocks out") + (pause != null ? " · " + pause : "");
        } else if (st.clearing) {
            ring = "Taking down the old wall inside the new lobe";
        } else {
            int n = Builds.lobes(st).size();
            ring = "Standing, " + st.wallR + " blocks out" + (n == 0 ? "" : " with " + n + (n == 1 ? " lobe" : " lobes"));
        }
        out.add(new Net.Row("The village's own palisade", ring, List.of(), pal.ownOff ? "Turn on" : "Turn off", "pal:own"));
        out.add(new Net.Row("Precious blocks come from Supplies", "Common building and decor blocks are free",
                List.of("minecraft:chest"), "Open", "pal:store"));
        for (var en : need.entrySet()) {
            int have = Storehouse.count(level, bell, en.getKey());
            if (have < en.getValue()) {
                out.add(new Net.Row("Waiting for " + (en.getValue() - have) + " more " + Works.name(en.getKey()),
                        "Put them in the Supplies chest", List.of(en.getKey()), "Open", "pal:store"));
            }
        }
        out.add(Net.divider("Profiles"));
        for (int i = 0; i < 6; i++) {
            Profile p = pal.profiles.get(i);
            List<String> icons = new ArrayList<>();
            for (String b : p.blocks) {
                if (!b.isEmpty()) {
                    icons.add(b);
                }
            }
            out.add(new Net.Row((i + 1) + ". " + p.name, describe(p), icons, "Edit", "pal:edit:" + i));
        }
        return out;
    }

    /** The palisades marked here, newest first: each with a camera view of its blocks. */
    static List<Net.Row> history(ServerLevel level, BlockPos bell) {
        List<Net.Row> out = new ArrayList<>();
        Works.jobRows(Works.plan(Builds.vkey(level, bell)), "palisade", "pal:", out, true);
        if (out.isEmpty()) {
            out.add(new Net.Row(Net.CENTER, "No palisades marked yet", List.of(), "", ""));
        }
        return out;
    }

    static List<Net.Row> buttons(ServerLevel level, BlockPos bell, boolean advisor) {
        return List.of(new Net.Row("Get Palisade Framer", "", List.of(), "", "pal:tool"),
                new Net.Row("Refresh Palisades", "", List.of(), "", outdated(level, bell).isEmpty() ? "" : "pal:refresh"),
                new Net.Row("History", "", List.of(), "", "goto:" + Ledger.PAL_HISTORY));
    }

    /** A Palisades page action; true to show the page again. */
    static boolean action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        String rest = action.substring("pal:".length());
        if (rest.equals("store")) {
            Storehouse.open(p, level, bell, Storehouse.SUPPLIES, Standing.placeName(level, bell) + ": Supplies");
            return false;
        }
        if (rest.startsWith("edit")) {
            int sel = 0;
            try {
                sel = Integer.parseInt(rest.substring(rest.indexOf(':') + 1));
            } catch (NumberFormatException ex) {
                // the first
            }
            openEditor(p, level, bell, sel);
            return false;
        }
        if (rest.equals("refresh")) {
            int n = refresh(level, bell, "Refreshing palisades");
            Works.say(p, n == 0 ? "The palisades already match their profiles." : "The village will rebuild [[" + n
                    + "]]" + (n == 1 ? " column" : " columns") + " to match the profiles.", ChatFormatting.GOLD);
            return true;
        }
        if (rest.equals("own")) {
            if (!Roles.can(level, bell, p, Roles.WALLWARDEN)) {
                return true;
            }
            Pal pal = pal(level, bell);
            pal.ownOff = !pal.ownOff;
            LifeState.save();
            Works.say(p, pal.ownOff ? "The village will raise no palisade of its own." : "The village will raise its own palisade.",
                    ChatFormatting.GOLD);
            return true;
        }
        if (rest.startsWith("tool")) {
            if (!Roles.can(level, bell, p, Roles.WALLWARDEN)) {
                return true;
            }
            ItemStack s = tool(level, "palisade", true, Builds.vkey(level, bell));
            rename(s, pal(level, bell).profiles.get(0).name);
            if (!p.getInventory().add(s)) {
                p.drop(s, false);
            }
            Works.say(p, "You have the village's [[Palisade Framer]]. ~~Sneak + scroll to change its profile.~~",
                    ChatFormatting.GOLD);
            return false;
        }
        Works.Plan wp = Works.plan(Builds.vkey(level, bell));
        if (rest.startsWith("cancel:")) {
            // columns never begun come off the map
            int id;
            try {
                id = Integer.parseInt(rest.substring(7));
            } catch (NumberFormatException ex) {
                return true;
            }
            Pal pal = pal(level, bell);
            for (Works.Job j : wp.jobs) {
                if (j.id != id) {
                    continue;
                }
                for (Works.Task t : j.tasks) {
                    Col c = pal.cols.get(colKey(t.x, t.z));
                    if (c != null && !t.remove) {
                        boolean any = false;
                        for (int i = 0; i < LAYERS; i++) {
                            any |= wp.placed.containsKey(Works.key(new BlockPos(t.x, c.y + i, t.z)));
                        }
                        if (!any) {
                            pal.cols.remove(colKey(t.x, t.z));
                        }
                    }
                }
            }
        }
        return Works.jobAction(p, wp, rest);
    }
}
