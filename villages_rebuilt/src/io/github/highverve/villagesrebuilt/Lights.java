package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Village lights: a post (the village's own most common fence or wall) with a light on top (its most common torch or
 * lantern; a torch if it has neither), two blocks high. Once a village's palisade is finished (or from its second day,
 * without one), its builders put up 5 to 10 of them on the darkest open ground inside, off its paths, doors and fields,
 * at least 12 blocks apart, so monsters don't spawn within. Those first ones are free. A vote to put up more adds 2 to
 * 5, paid from Supplies (a post, else a plank; a torch or lantern, else a coal). Villagers call that vote themselves
 * after two horde nights in four days, every few days at most. Built as an Auxiliary design, like the jail's cells.
 */
final class Lights {
    private Lights() {
    }

    static final String ID = "village_light", NAME = "Village Light";
    private static final int SPACING = 12;

    /** A village's lights: when it was first seen, whether the first ones are marked, more voted for, horde nights. */
    static final class Book {
        long seen = -1;
        boolean made;
        int more;
        long nextTry;
        long proposedDay = -100;
        String post = "", light = "";
        /** Where its lights stand (or will), x, z packed. */
        List<Long> at = new ArrayList<>();
        /** The nights (day numbers) its doors were barricaded, the last few. */
        List<Long> hordes = new ArrayList<>();
    }

    private static Book of(String vk) {
        if (LifeState.data.lights == null) {
            LifeState.data.lights = new HashMap<>();
        }
        Book b = LifeState.data.lights.computeIfAbsent(vk, k -> new Book());
        if (b.at == null) {
            b.at = new ArrayList<>();
        }
        if (b.hordes == null) {
            b.hordes = new ArrayList<>();
        }
        return b;
    }

    private static Book of(ServerLevel level, BlockPos bell) {
        return of(Builds.vkey(level, Crimes.main(level, bell)));
    }

    /** Are the village's first lights marked (so a Plans notice may add more)? */
    static boolean made(ServerLevel level, BlockPos main) {
        return of(level, main).made;
    }

    /** The design id a Plans light builder carries: "village_light|post|light", in the village's look. */
    static String planId(ServerLevel level, BlockPos main) {
        String[] st = style(level, main, of(level, main));
        return ID + "|" + st[0] + "|" + st[1];
    }

    /** The light design for a Plans builder's id, or null. */
    static Auxiliary.Design fromPlanId(String id) {
        String[] f = id == null ? new String[0] : id.split("\\|");
        return f.length == 3 && f[0].equals(ID) ? design(f[1], f[2]) : null;
    }

    /** A light a player marked (from Plans): kept with the village's, for spacing and the Marker. */
    static void marked(ServerLevel level, BlockPos bell, BlockPos at) {
        of(level, bell).at.add(BlockPos.asLong(at.getX(), 0, at.getZ()));
        LifeState.save();
    }

    static boolean isLight(Auxiliary.Design d) {
        return d != null && ID.equals(d.id);
    }

    static Auxiliary.Design design(String post, String light) {
        Auxiliary.Design d = new Auxiliary.Design();
        d.id = ID;
        d.name = NAME;
        d.sx = 1;
        d.sy = 2;
        d.sz = 1;
        d.palette = new ArrayList<>(List.of(post, light));
        d.cells = new int[] {0, 1};
        return d;
    }

    // ---------------------------------------------------------------- the look

    /** The post and the light: the village's own (from its buildings' plans), else by its style. */
    private static String[] style(ServerLevel level, BlockPos main, Book b) {
        if (!b.post.isEmpty() && !b.light.isEmpty() && exists(b.post) && exists(b.light)) {
            return new String[] {b.post, b.light};
        }
        String[] s = Builds.lightStyle(level, main);
        String post = s[0], light = s[1];
        if (post == null || !exists(post)) {
            post = switch (Builds.styleOf(level, main)) {
                case "taiga", "snowy" -> "minecraft:spruce_fence";
                case "savanna" -> "minecraft:acacia_fence";
                case "desert" -> "minecraft:sandstone_wall";
                default -> "minecraft:oak_fence";
            };
        }
        if (light == null || !exists(light)) {
            light = "minecraft:torch";
        }
        b.post = post;
        b.light = light;
        return new String[] {post, light};
    }

    private static boolean exists(String id) {
        ResourceLocation r = ResourceLocation.tryParse(id);
        return r != null && BuiltInRegistries.BLOCK.containsKey(r);
    }

    // ---------------------------------------------------------------- paying (lights a vote added)

    private static final String[] PLANKS = {"oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry",
            "bamboo", "crimson", "warped"};

    /**
     * The item Supplies pays for this block with: the block's own, or, for a village light short of it, a plank for the
     * post or a coal for the light (one for one).
     */
    static String payId(ServerLevel level, BlockPos bell, Builds.Build b, BlockState st, String id, int n) {
        if (id == null || n <= 0 || !isLight(b.aux) || Storehouse.count(level, bell, id) >= n) {
            return id;
        }
        List<String> alts = new ArrayList<>();
        if (st.getBlock() instanceof FenceBlock || st.getBlock() instanceof WallBlock) {
            String path = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
            if (path.endsWith("_fence")) {
                alts.add("minecraft:" + path.substring(0, path.length() - 6) + "_planks");
            }
            for (String w : PLANKS) {
                alts.add("minecraft:" + w + "_planks");
            }
        } else {
            alts.add("minecraft:coal");
            alts.add("minecraft:charcoal");
        }
        for (String a : alts) {
            if (Storehouse.count(level, bell, a) >= n) {
                return a;
            }
        }
        return id;
    }

    // ---------------------------------------------------------------- every little while

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 200 != 97 || !LifeSettings.get().villageLights) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (ServerLevel level : srv.getAllLevels()) {
            for (ServerPlayer p : level.players()) {
                BlockPos bell = Crimes.bell(level, p.blockPosition(), 96);
                if (bell == null) {
                    continue;
                }
                BlockPos main = Crimes.main(level, bell);
                String vk = Builds.vkey(level, main);
                if (!seen.add(vk) || !level.hasChunkAt(main)) {
                    continue;
                }
                try {
                    check(level, main, of(vk));
                } catch (Throwable t) {
                    VillagesRebuilt.LOG.warn("[villages_rebuilt] village lights failed", t);
                }
            }
        }
    }

    private static void check(ServerLevel level, BlockPos main, Book b) {
        long day = level.getDayTime() / 24000L, now = level.getGameTime();
        if (b.seen < 0) {
            b.seen = day;
            LifeState.save();
        }
        if (now < b.nextTry) {
            return;
        }
        if (!b.made) {
            if (!ready(level, main, b, day)) {
                return;
            }
            int n = 5 + new Random(main.asLong() ^ level.getSeed()).nextInt(6);
            int put = place(level, main, b, n, true);
            if (put > 0) {
                b.made = true;
                tell(level, main, Msg.b(Standing.placeName(level, main)) + " is putting up " + Msg.g(put + " lights")
                        + " in its darker corners, so monsters don't spawn within.");
            } else {
                b.nextTry = now + 2400;
            }
            LifeState.save();
        } else if (b.more > 0) {
            int put = place(level, main, b, b.more, false);
            if (put > 0) {
                b.more = 0;
                tell(level, main, Msg.b(Standing.placeName(level, main)) + " is putting up " + Msg.g(put + " more lights")
                        + ". ~~They're paid for from Supplies: a post (or a plank) and a torch or lantern (or a coal) each.~~");
            } else {
                b.nextTry = now + 2400;
            }
            LifeState.save();
        }
    }

    /** After the palisade's finished; with none (or one that's stalled a good while), from the second day. */
    private static boolean ready(ServerLevel level, BlockPos main, Book b, long day) {
        if (Settlements.dayOne(level, main) || day < b.seen + 1) {
            return false;
        }
        Settlements.Settlement w = Settlements.wall(level, main);
        return w == null || w.wallR <= 0 || w.wallDone || day >= b.seen + 6;
    }

    private static void tell(ServerLevel level, BlockPos main, String text) {
        for (ServerPlayer p : level.players()) {
            if (p.distanceToSqr(main.getX(), main.getY(), main.getZ()) < 128 * 128) {
                Works.say(p, text, ChatFormatting.GOLD);
            }
        }
    }

    // ---------------------------------------------------------------- where

    /** The middle and reach of where lights go: inside the palisade, else most of the village. */
    private static int[] area(ServerLevel level, BlockPos main) {
        Settlements.Settlement w = Settlements.wall(level, main);
        if (w != null && w.wallR > 0) {
            return new int[] {w.x, w.z, Math.max(12, w.wallR - 4)};
        }
        int reach = Palisades.reach(level, main);
        if (reach > 0) {
            return new int[] {main.getX(), main.getZ(), Math.max(12, reach - 4)};
        }
        Settlements.Settlement s = Settlements.ofBell(level, main);
        int r = s != null ? s.radius : LifeSettings.get().villageRadius;
        return new int[] {main.getX(), main.getZ(), Math.max(16, Math.min(56, r * 3 / 4))};
    }

    private record Spot(BlockPos pos, int light, int tie) {
    }

    /** Marks up to {@code count} lights on the darkest open ground; how many it found room for. */
    private static int place(ServerLevel level, BlockPos main, Book b, int count, boolean free) {
        int[] a = area(level, main);
        int cx = a[0], cz = a[1], r = a[2];
        List<BoundingBox> buildings = new ArrayList<>();
        for (Signs.Bldg x : Signs.buildings(level, main)) {
            buildings.add(x.box().inflatedBy(1));
        }
        Random rng = new Random();
        List<Spot> spots = new ArrayList<>();
        for (int x = cx - r; x <= cx + r; x += 3) {
            for (int z = cz - r; z <= cz + r; z += 3) {
                int dx = x - cx, dz = z - cz;
                if (dx * dx + dz * dz > r * r || !level.hasChunkAt(new BlockPos(x, main.getY(), z))) {
                    continue;
                }
                double bx = x - main.getX(), bz = z - main.getZ();
                if (bx * bx + bz * bz < 36) {
                    continue; // clear of the bell
                }
                BlockPos g = Builds.groundAtPublic(level, x, z), top = g.above();
                if (!ground(level.getBlockState(g)) || !open(level, top) || !open(level, top.above())
                        || !level.canSeeSky(top)) {
                    continue;
                }
                int light = level.getBrightness(LightLayer.BLOCK, top);
                if (light > 4 || near(b, x, z) || inside(buildings, top) || busy(level, g)) {
                    continue;
                }
                spots.add(new Spot(top, light, rng.nextInt(1000)));
            }
        }
        spots.sort((p, q) -> p.light() != q.light() ? Integer.compare(p.light(), q.light()) : Integer.compare(p.tie(), q.tie()));
        String[] st = style(level, main, b);
        int put = 0;
        for (Spot s : spots) {
            if (put >= count) {
                break;
            }
            if (near(b, s.pos().getX(), s.pos().getZ())) {
                continue;
            }
            Builds.Build o = Builds.orderAux(level, main, null, design(st[0], st[1]), s.pos(), 0);
            o.free = free;
            if (!LifeSettings.get().houses) {
                Builds.buildNow(level, o); // a village that doesn't build: up at once
            }
            b.at.add(BlockPos.asLong(s.pos().getX(), 0, s.pos().getZ()));
            put++;
        }
        if (put > 0) {
            LifeState.save();
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} marked {} village lights ({} and {}, {})", Standing.placeName(level, main),
                    put, st[0], st[1], free ? "free" : "from Supplies");
        }
        return put;
    }

    /** Natural ground a post can stand on. */
    private static boolean ground(BlockState s) {
        return s.getFluidState().isEmpty() && (s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(Blocks.GRAVEL)
                || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(Blocks.SNOW_BLOCK) || s.is(BlockTags.TERRACOTTA)
                || s.is(Blocks.SANDSTONE) || s.is(Blocks.CLAY)) && !s.is(Blocks.FARMLAND) && !s.is(Blocks.DIRT_PATH);
    }

    private static boolean open(ServerLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return (s.isAir() || s.is(BlockTags.REPLACEABLE)) && s.getFluidState().isEmpty();
    }

    /** The post or light of one of the village's lights: not for the Deconstruction Marker. */
    static boolean guarded(ServerLevel level, BlockPos bell, BlockPos q) {
        Book b = LifeState.data.lights == null ? null : LifeState.data.lights.get(Builds.vkey(level, bell));
        if (b == null || b.at == null || !b.at.contains(BlockPos.asLong(q.getX(), 0, q.getZ()))) {
            return false;
        }
        BlockState s = level.getBlockState(q);
        return s.is(BlockTags.FENCES) || s.is(BlockTags.WALLS) || s.getLightEmission(level, q) > 0;
    }

    /** Within the spacing of a light the village has (or has marked). */
    private static boolean near(Book b, int x, int z) {
        for (long l : b.at) {
            BlockPos p = BlockPos.of(l);
            int dx = p.getX() - x, dz = p.getZ() - z;
            if (dx * dx + dz * dz < SPACING * SPACING) {
                return true;
            }
        }
        return false;
    }

    private static boolean inside(List<BoundingBox> boxes, BlockPos p) {
        for (BoundingBox x : boxes) {
            if (x.isInside(p)) {
                return true;
            }
        }
        return false;
    }

    /** A path, field, crop, door, bed, water or light source within two blocks: keep clear. */
    private static boolean busy(ServerLevel level, BlockPos g) {
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = -1; dy <= 2; dy++) {
                    BlockState s = level.getBlockState(g.offset(dx, dy, dz));
                    if (s.is(Blocks.DIRT_PATH) || s.is(Blocks.FARMLAND) || s.is(BlockTags.CROPS) || s.getBlock() instanceof DoorBlock
                            || s.getBlock() instanceof BedBlock || !s.getFluidState().isEmpty() || s.getLightEmission() > 0
                            || s.is(Blocks.BELL) || s.getBlock() instanceof FenceBlock || s.getBlock() instanceof WallBlock) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- horde nights and votes

    /** A horde night: the doors were barricaded. */
    static void horde(ServerLevel level, BlockPos main, long night) {
        Book b = of(level, main);
        if (!b.hordes.contains(night)) {
            b.hordes.add(night);
            while (b.hordes.size() > 6) {
                b.hordes.remove(0);
            }
            LifeState.save();
        }
    }

    private static int recentHordes(ServerLevel level, Book b) {
        long day = level.getDayTime() / 24000L;
        return (int) b.hordes.stream().filter(n -> day - n <= 4).count();
    }

    /** How much the village wants more lights, for a vote: a lot after horde nights, little otherwise. */
    static int voteNeed(ServerLevel level, BlockPos bell) {
        Book b = of(level, bell);
        if (!b.made) {
            return -20; // the first ones aren't even up
        }
        int h = recentHordes(level, b);
        return h >= 2 ? 30 : h == 1 ? 10 : 0;
    }

    /** Should a villager call for more lights tomorrow (two horde nights lately, and not asked in three days)? */
    static boolean wanted(ServerLevel level, BlockPos bell, long day) {
        Book b = of(level, bell);
        return b.made && b.more == 0 && recentHordes(level, b) >= 2 && day - b.proposedDay >= 3;
    }

    static void proposed(ServerLevel level, BlockPos bell, long day) {
        of(level, bell).proposedDay = day;
        LifeState.save();
    }

    /** The vote passed: 2 to 5 more, marked next time round. */
    static void more(ServerLevel level, BlockPos bell) {
        Book b = of(level, bell);
        b.more += 2 + new Random().nextInt(4);
        b.nextTry = 0;
        LifeState.save();
    }

    /** For the Ledger's Votes page. */
    static String describe(ServerLevel level, BlockPos bell) {
        Book b = of(level, bell);
        return b.made ? b.at.size() + " up or marked · 2-5 more, from Supplies" : "The first ones aren't up yet";
    }
}
