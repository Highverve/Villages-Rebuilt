package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BannerPattern;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.block.entity.BannerPatterns;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A village's seal: a banner of its own, drawn once and kept. Its colours go together (a neutral field with colours of
 * one family, a colour with white or black, or neighbouring colours; never ones that clash, like red with blue), its
 * patterns a division, an ordinary and maybe a border or charge. It's flown by a door of each building and on the
 * pillars either side of the palisade's four gateways (inside and out), shown in the Ledger, and the Elder sells copies.
 */
final class Seals {
    private Seals() {
    }

    static final class Seal {
        String base = "white";
        /** "pattern id|colour", bottom layer first. */
        List<String> layers = new ArrayList<>();
        /** Where banners have been hung (by building, or a gate's spot): each once, so one taken down stays down. */
        Set<String> hung = new HashSet<>();
    }

    private static final String TAG = "villages_rebuilt_seal";

    private static final DyeColor[] NEUTRALS = {DyeColor.WHITE, DyeColor.LIGHT_GRAY, DyeColor.GRAY, DyeColor.BLACK};

    /** Colours that sit well together: neighbours on the wheel, and two classic pairs. */
    private static final DyeColor[][] FAMILIES = {
            {DyeColor.RED, DyeColor.ORANGE, DyeColor.YELLOW},
            {DyeColor.ORANGE, DyeColor.YELLOW, DyeColor.BROWN},
            {DyeColor.RED, DyeColor.BROWN, DyeColor.ORANGE},
            {DyeColor.YELLOW, DyeColor.LIME, DyeColor.GREEN},
            {DyeColor.GREEN, DyeColor.LIME, DyeColor.CYAN},
            {DyeColor.GREEN, DyeColor.BROWN, DyeColor.YELLOW},
            {DyeColor.CYAN, DyeColor.LIGHT_BLUE, DyeColor.BLUE},
            {DyeColor.BLUE, DyeColor.LIGHT_BLUE, DyeColor.PURPLE},
            {DyeColor.PURPLE, DyeColor.MAGENTA, DyeColor.PINK},
            {DyeColor.RED, DyeColor.PINK, DyeColor.MAGENTA},
            {DyeColor.BLUE, DyeColor.YELLOW},
            {DyeColor.PURPLE, DyeColor.YELLOW}};

    private static final List<ResourceKey<BannerPattern>> DIVISIONS = List.of(BannerPatterns.HALF_HORIZONTAL,
            BannerPatterns.HALF_VERTICAL, BannerPatterns.DIAGONAL_LEFT, BannerPatterns.DIAGONAL_RIGHT,
            BannerPatterns.DIAGONAL_LEFT_MIRROR, BannerPatterns.DIAGONAL_RIGHT_MIRROR, BannerPatterns.GRADIENT);
    private static final List<ResourceKey<BannerPattern>> ORDINARIES = List.of(BannerPatterns.CROSS,
            BannerPatterns.STRAIGHT_CROSS, BannerPatterns.STRIPE_CENTER, BannerPatterns.STRIPE_MIDDLE,
            BannerPatterns.TRIANGLE_BOTTOM, BannerPatterns.TRIANGLE_TOP, BannerPatterns.RHOMBUS_MIDDLE,
            BannerPatterns.CIRCLE_MIDDLE, BannerPatterns.STRIPE_DOWNRIGHT, BannerPatterns.STRIPE_DOWNLEFT,
            BannerPatterns.STRIPE_SMALL, BannerPatterns.TRIANGLES_BOTTOM);
    private static final List<ResourceKey<BannerPattern>> FINISHES = List.of(BannerPatterns.BORDER, BannerPatterns.BORDER,
            BannerPatterns.CURLY_BORDER, BannerPatterns.STRIPE_TOP, BannerPatterns.STRIPE_BOTTOM, BannerPatterns.FLOWER,
            BannerPatterns.TRIANGLES_TOP, BannerPatterns.GLOBE);

    private static Map<String, Seal> all() {
        if (LifeState.data.seals == null) {
            LifeState.data.seals = new HashMap<>();
        }
        return LifeState.data.seals;
    }

    /** The village's seal, drawn the first time it's asked for (the same for the same village). */
    static Seal of(ServerLevel level, BlockPos bell) {
        String vk = Builds.vkey(level, Crimes.main(level, bell));
        Seal s = all().get(vk);
        if (s == null) {
            s = draw(new Random(vk.hashCode() * 31L + level.getSeed()));
            all().put(vk, s);
            LifeState.save();
        }
        if (s.hung == null) {
            s.hung = new HashSet<>();
        }
        return s;
    }

    private static <T> T pick(Random r, List<T> l) {
        return l.get(r.nextInt(l.size()));
    }

    static Seal draw(Random r) {
        DyeColor[] fam = FAMILIES[r.nextInt(FAMILIES.length)];
        List<DyeColor> f = new ArrayList<>(List.of(fam));
        java.util.Collections.shuffle(f, r);
        DyeColor base;
        List<DyeColor> others = new ArrayList<>();
        int kind = r.nextInt(100);
        if (kind < 45) {
            // a neutral field, with one or two colours of a family
            base = NEUTRALS[r.nextInt(NEUTRALS.length)];
            others.add(f.get(0));
            if (f.size() > 1 && r.nextBoolean()) {
                others.add(f.get(1));
            }
        } else if (kind < 80) {
            // a coloured field, with white or black (and maybe a neighbouring colour)
            base = f.get(0);
            others.add(r.nextBoolean() ? DyeColor.WHITE : DyeColor.BLACK);
            if (f.size() > 1 && r.nextInt(3) == 0) {
                others.add(f.get(1));
            }
        } else {
            // neighbouring colours only, edged in white or black
            base = f.get(0);
            others.addAll(f.subList(1, f.size()));
            others.add(r.nextBoolean() ? DyeColor.WHITE : DyeColor.BLACK);
        }
        Seal s = new Seal();
        s.base = base.getName();
        DyeColor under = base;
        int c = 0;
        if (r.nextBoolean() && others.size() >= 1) {
            DyeColor d = others.get(c++ % others.size());
            s.layers.add(pick(r, DIVISIONS).location() + "|" + d.getName());
            under = d;
        }
        // the ordinary in a colour that shows against what's under it
        DyeColor o = others.get(c++ % others.size());
        if (o == under) {
            o = base != under ? base : others.get(c++ % others.size());
        }
        s.layers.add(pick(r, ORDINARIES).location() + "|" + o.getName());
        if (r.nextInt(10) < 6) {
            DyeColor e = others.get(c % others.size());
            if (e == o) {
                e = base;
            }
            s.layers.add(pick(r, FINISHES).location() + "|" + e.getName());
        }
        return s;
    }

    private static DyeColor color(String name) {
        DyeColor d = DyeColor.byName(name, null);
        return d == null ? DyeColor.WHITE : d;
    }

    private static BannerPatternLayers layers(ServerLevel level, Seal s) {
        var reg = level.registryAccess().lookupOrThrow(Registries.BANNER_PATTERN);
        BannerPatternLayers.Builder b = new BannerPatternLayers.Builder();
        for (String l : s.layers) {
            String[] a = l.split("\\|", 2);
            ResourceLocation id = ResourceLocation.tryParse(a[0]);
            if (id != null && a.length > 1) {
                b.addIfRegistered(reg, ResourceKey.create(Registries.BANNER_PATTERN, id), color(a[1]));
            }
        }
        return b.build();
    }

    /** The seal as a banner item, named for the village. */
    static ItemStack stack(ServerLevel level, BlockPos bell) {
        Seal s = of(level, bell);
        var item = BuiltInRegistries.ITEM.get(ResourceLocation.withDefaultNamespace(s.base + "_banner"));
        ItemStack st = new ItemStack(item == Items.AIR ? Items.WHITE_BANNER : item);
        st.set(DataComponents.BANNER_PATTERNS, layers(level, s));
        st.set(DataComponents.ITEM_NAME, Component.literal("Banner of " + Standing.placeName(level, bell)));
        CompoundTag t = new CompoundTag();
        t.putBoolean(TAG, true);
        st.set(DataComponents.CUSTOM_DATA, CustomData.of(t));
        return st;
    }

    /** The seal as an icon for the Ledger ("banner:base;pattern=colour,..."), drawn by the client. */
    static String icon(ServerLevel level, BlockPos bell) {
        Seal s = of(level, bell);
        List<String> l = new ArrayList<>();
        for (String x : s.layers) {
            l.add(x.replace('|', '='));
        }
        return "banner:" + s.base + ";" + String.join(",", l);
    }

    static boolean isSeal(ItemStack st) {
        CustomData d = st.get(DataComponents.CUSTOM_DATA);
        return d != null && d.copyTag().getBoolean(TAG);
    }

    // ---------------------------------------------------------------- hanging them

    private static boolean open(ServerLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return (s.isAir() || s.is(BlockTags.REPLACEABLE)) && s.getFluidState().isEmpty();
    }

    /** A wall banner of the seal at {@code at}, facing {@code face} (off the block behind it), if there's room. */
    private static boolean hang(ServerLevel level, BlockPos bell, BlockPos at, Direction face) {
        if (!open(level, at) || !open(level, at.below())) {
            return false; // the flag hangs into the block below as well
        }
        Seal s = of(level, bell);
        Block wb = BuiltInRegistries.BLOCK.get(ResourceLocation.withDefaultNamespace(s.base + "_wall_banner"));
        if (!(wb instanceof WallBannerBlock)) {
            return false;
        }
        BlockState st = wb.defaultBlockState().setValue(WallBannerBlock.FACING, face);
        if (!st.canSurvive(level, at)) {
            return false;
        }
        level.setBlock(at, st, 3);
        if (level.getBlockEntity(at) instanceof BannerBlockEntity be) {
            be.fromItem(stack(level, bell), color(s.base));
            be.setChanged();
            level.sendBlockUpdated(at, st, st, 3);
        }
        return true;
    }

    /**
     * Beside a door of the building (the side its sign isn't on), hung from the height of the lintel so the flag
     * runs down beside the door. Once a building: one taken down isn't put back.
     */
    static void atDoor(ServerLevel level, BlockPos bell, String building, BlockPos door, Direction out) {
        if (!LifeSettings.get().sealBanners || out == null) {
            return;
        }
        Seal s = of(level, bell);
        String k = "b:" + building;
        if (s.hung.contains(k)) {
            return;
        }
        for (Direction side : new Direction[] {out.getCounterClockWise(), out.getClockWise()}) {
            if (hang(level, bell, door.above(2).relative(out).relative(side), out)) {
                s.hung.add(k);
                LifeState.save();
                return;
            }
        }
    }

    /** When each village last looked at its gateways (server ticks). */
    private static final Map<String, Long> LOOKED = new HashMap<>();

    static void clear() {
        LOOKED.clear();
    }

    /**
     * Every five seconds, for villages with a finished palisade near a player (each at most once a minute): banners on
     * the pillars either side of the four gateways, inside and out, hung from the pillar's top.
     */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 100 != 53 || !LifeSettings.get().sealBanners) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos near = Crimes.bell(level, p.blockPosition(), 128);
            if (near == null) {
                continue;
            }
            BlockPos bell = Crimes.main(level, near);
            String vk = Builds.vkey(level, bell);
            Long last = LOOKED.get(vk);
            if (last != null && srv.getTickCount() - last < 1200 && srv.getTickCount() >= last) {
                continue;
            }
            LOOKED.put(vk, (long) srv.getTickCount());
            Settlements.Settlement ws = Settlements.wall(level, bell);
            if (ws == null || ws.wallR <= 0 || !ws.wallDone) {
                continue;
            }
            gates(level, bell, ws.wallR);
        }
    }

    private static void gates(ServerLevel level, BlockPos bell, int r) {
        Seal s = of(level, bell);
        List<int[]> ring = Builds.ring(bell, r);
        int n = ring.size();
        for (int i = 0; i < n; i++) {
            if (!Builds.quarterGate(bell, ring.get(i), r)) {
                continue;
            }
            for (int k : new int[] {i - 1, i + 1}) {
                int[] c = ring.get(Math.floorMod(k, n));
                if (Builds.quarterGate(bell, c, r) || !level.hasChunkAt(new BlockPos(c[0], 0, c[1]))) {
                    continue;
                }
                Palisades.Col col = Palisades.autoColAt(level, bell, c[0], c[1]);
                if (col == null || col.profile != Palisades.PILLAR) {
                    continue;
                }
                BlockPos top = new BlockPos(c[0], col.y + Palisades.LAYERS - 1, c[1]);
                if (level.getBlockState(top).isAir()) {
                    continue; // not raised yet
                }
                Direction outward = Direction.getNearest(c[0] - bell.getX(), 0, c[1] - bell.getZ());
                for (Direction face : new Direction[] {outward, outward.getOpposite()}) {
                    BlockPos at = top.relative(face);
                    String key = "g:" + at.getX() + "," + at.getY() + "," + at.getZ();
                    if (!s.hung.contains(key) && hang(level, bell, at, face)) {
                        s.hung.add(key);
                        LifeState.save();
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- the Elder's copies

    /** The elder sells copies of the seal. */
    static void offer(ServerLevel level, net.minecraft.world.entity.npc.Villager elder) {
        if (!LifeSettings.get().sealBanners) {
            return;
        }
        BlockPos bell = Crimes.bell(level, elder.blockPosition(), 96);
        if (bell == null) {
            return;
        }
        var offers = elder.getOffers();
        for (MerchantOffer o : offers) {
            if (isSeal(o.getResult())) {
                return;
            }
        }
        offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, Math.max(1, LifeSettings.get().sealPrice)),
                stack(level, bell), 8, 2, 0.05f));
    }
}
