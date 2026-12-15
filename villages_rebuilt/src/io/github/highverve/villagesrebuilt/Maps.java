package io.github.highverve.villagesrebuilt;

import com.mojang.datafixers.util.Pair;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.saveddata.maps.MapDecorationType;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

/**
 * The cartographer's maps: once a day, what's within 512 blocks of the village is charted (a few milliseconds a
 * tick, never waiting on land being made, so it never stalls the server), and the nearest two or three are for sale as maps with the
 * spot marked. Villages aren't among them (the Ledger's Neighbours page has those).
 */
final class Maps {
    private Maps() {
    }

    /** What's looked for, by default: structure ids, or "#tags". Changed in services.json under "structures". */
    static final List<String> LOOK_FOR = List.of("#minecraft:ruined_portal", "minecraft:desert_pyramid",
            "minecraft:jungle_pyramid", "minecraft:igloo", "minecraft:swamp_hut", "minecraft:pillager_outpost",
            "#minecraft:shipwreck", "#minecraft:ocean_ruin", "minecraft:monument", "minecraft:trail_ruins",
            "minecraft:trial_chambers", "minecraft:mansion", "minecraft:ancient_city");
    private static final int RANGE = 512;

    record Found(String name, String key, BlockPos pos) {
    }

    private static final class Search {
        ServerLevel level;
        BlockPos center;
        Deque<String> left;
        final Deque<Cand> cands = new ArrayDeque<>();
        final List<Cand> loading = new ArrayList<>();
        List<Found> found = new ArrayList<>();
    }

    /** Today's charts: "village|day" → what's for sale. */
    private static final Map<String, List<Found>> CHARTS = new HashMap<>();
    private static final Map<String, Search> PENDING = new LinkedHashMap<>();
    /** Maps already bought: "village|day|player|index". */
    private static final Set<String> SOLD = new HashSet<>();

    static void clear() {
        CHARTS.clear();
        PENDING.clear();
        SOLD.clear();
    }

    private static BlockPos center(ServerLevel level, Mob mob) {
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 96);
        return bell == null ? mob.blockPosition() : Crimes.main(level, bell);
    }

    private static String key(ServerLevel level, Mob mob) {
        return Builds.vkey(level, center(level, mob)) + "|" + level.getDayTime() / 24000L;
    }

    /** Today's chart here, or null while it's still being drawn up (and it's started, if it wasn't). */
    private static List<Found> chart(ServerLevel level, Mob mob) {
        String k = key(level, mob);
        List<Found> c = CHARTS.get(k);
        if (c == null && !PENDING.containsKey(k)) {
            if (CHARTS.size() > 50) {
                CHARTS.clear();
                SOLD.clear();
            }
            Search s = new Search();
            s.level = level;
            s.center = center(level, mob);
            List<String> want = Services.structures();
            s.left = new ArrayDeque<>(want == null ? LOOK_FOR : want);
            PENDING.put(k, s);
        }
        return c;
    }

    /** A spot where a structure may stand: its chunk, and the land being made there (when it's not made yet). */
    private static final class Cand {
        String id;
        Holder<Structure> st;
        net.minecraft.world.level.levelgen.structure.placement.StructurePlacement pl;
        net.minecraft.world.level.ChunkPos at;
        java.util.concurrent.CompletableFuture<net.minecraft.server.level.ChunkResult<net.minecraft.world.level.chunk.ChunkAccess>> f;
    }

    /** Land being made for a chart at once, at most. */
    private static final int LOADING = 4;

    /**
     * A few milliseconds a tick on the chart being drawn. Where a structure may stand is worked out from how it's spread
     * over the world; what's already saved is read; land not made yet is asked for without waiting on it (with some
     * world generation mods making land takes many seconds), and looked at once it's there.
     */
    static void tick(MinecraftServer srv) {
        if (PENDING.isEmpty()) {
            return;
        }
        var it = PENDING.entrySet().iterator();
        var en = it.next();
        Search s = en.getValue();
        long until = System.nanoTime() + 3_000_000L;
        while (System.nanoTime() < until) {
            s.loading.removeIf(c -> {
                if (!c.f.isDone()) {
                    return false;
                }
                var chunk = c.f.getNow(null) == null ? null : c.f.getNow(null).orElse(null);
                if (chunk != null) {
                    var start = chunk.getStartForStructure(c.st.value());
                    if (start != null && start.isValid()) {
                        found(s, c);
                    }
                }
                return true;
            });
            if (!s.cands.isEmpty()) {
                if (s.loading.size() >= LOADING) {
                    break;
                }
                check(s, s.cands.poll());
                continue;
            }
            String id = s.left.poll();
            if (id == null) {
                break;
            }
            try {
                expand(s, id);
            } catch (RuntimeException e) {
                VillagesRebuilt.LOG.warn("[villages_rebuilt] couldn't chart {}: {}", id, e.toString());
            }
        }
        if (s.left.isEmpty() && s.cands.isEmpty() && s.loading.isEmpty()) {
            it.remove();
            List<Found> out = new ArrayList<>();
            Set<String> names = new HashSet<>();
            s.found.sort(Comparator.comparingDouble(f -> f.pos().distSqr(s.center)));
            for (Found f : s.found) {
                if (out.size() < 3 && names.add(f.name())) {
                    out.add(f);
                }
            }
            CHARTS.put(en.getKey(), out);
        }
    }

    /** Every spot within range where this kind of structure may stand. */
    private static void expand(Search s, String id) {
        Registry<Structure> reg = s.level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        HolderSet<Structure> set;
        if (id.startsWith("#")) {
            set = reg.getTag(TagKey.create(Registries.STRUCTURE, ResourceLocation.parse(id.substring(1)))).orElse(null);
        } else {
            set = reg.getHolder(ResourceKey.create(Registries.STRUCTURE, ResourceLocation.parse(id))).map(h -> (HolderSet<Structure>) HolderSet.direct(h)).orElse(null);
        }
        if (set == null) {
            return;
        }
        var state = s.level.getChunkSource().getGeneratorState();
        int cx = s.center.getX() >> 4, cz = s.center.getZ() >> 4, r = RANGE / 16;
        Set<Long> seen = new HashSet<>();
        for (Holder<Structure> h : set) {
            String key = h.unwrapKey().map(k -> k.location().toString()).orElse(id);
            if (key.contains("village")) {
                continue;
            }
            for (var pl : state.getPlacementsForStructure(h)) {
                if (!(pl instanceof net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement rs)) {
                    continue; // (strongholds' rings and such: not charted)
                }
                int sp = Math.max(1, rs.spacing());
                for (int gx = Math.floorDiv(cx - r, sp); gx <= Math.floorDiv(cx + r, sp); gx++) {
                    for (int gz = Math.floorDiv(cz - r, sp); gz <= Math.floorDiv(cz + r, sp); gz++) {
                        var at = rs.getPotentialStructureChunk(state.getLevelSeed(), gx * sp, gz * sp);
                        if ((long) (at.x - cx) * (at.x - cx) + (long) (at.z - cz) * (at.z - cz) > (long) r * r
                                || !seen.add(at.toLong() * 31 + h.hashCode()) || !rs.isStructureChunk(state, at.x, at.z)) {
                            continue;
                        }
                        Cand c = new Cand();
                        c.id = key;
                        c.st = h;
                        c.pl = rs;
                        c.at = at;
                        s.cands.add(c);
                    }
                }
            }
        }
    }

    /** Is it there? Known from what's saved, or the land's asked for (without waiting) to see. */
    private static void check(Search s, Cand c) {
        var r = s.level.structureManager().checkStructurePresence(c.at, c.st.value(), c.pl, false);
        if (r == net.minecraft.world.level.levelgen.structure.StructureCheckResult.START_PRESENT) {
            found(s, c);
        } else if (r == net.minecraft.world.level.levelgen.structure.StructureCheckResult.CHUNK_LOAD_NEEDED) {
            c.f = s.level.getChunkSource().getChunkFuture(c.at.x, c.at.z,
                    net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS, true);
            s.loading.add(c);
        }
    }

    private static void found(Search s, Cand c) {
        s.found.add(new Found(nameOf(c.id), c.id, c.pl.getLocatePos(c.at)));
    }

    private static String nameOf(String key) {
        String p = key.substring(key.indexOf(':') + 1);
        if (p.contains("ruined_portal")) {
            return "Ruined Portal";
        }
        if (p.contains("shipwreck")) {
            return "Shipwreck";
        }
        if (p.contains("ocean_ruin")) {
            return "Ocean Ruin";
        }
        return switch (p) {
            case "desert_pyramid" -> "Desert Temple";
            case "jungle_pyramid" -> "Jungle Temple";
            case "swamp_hut" -> "Witch Hut";
            case "monument" -> "Ocean Monument";
            case "mansion" -> "Woodland Mansion";
            case "pillager_outpost" -> "Pillager Outpost";
            case "trial_chambers" -> "Trial Chambers";
            case "ancient_city" -> "Ancient City";
            case "trail_ruins" -> "Trail Ruins";
            default -> {
                String q = p.substring(p.lastIndexOf('/') + 1).replace('_', ' ');
                StringBuilder sb = new StringBuilder();
                for (String w : q.split(" ")) {
                    if (!w.isEmpty()) {
                        sb.append(sb.length() > 0 ? " " : "").append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
                    }
                }
                yield sb.toString();
            }
        };
    }

    private static String dir(BlockPos from, BlockPos to) {
        double a = Math.toDegrees(Math.atan2(to.getX() - from.getX(), from.getZ() - to.getZ()));
        String[] d = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        return d[(int) Math.floorMod(Math.round(a / 45.0), 8)];
    }

    private static int dist(BlockPos a, BlockPos b) {
        return (int) Math.round(Math.sqrt(Math.pow(a.getX() - b.getX(), 2) + Math.pow(a.getZ() - b.getZ(), 2)));
    }

    private static double base(BlockPos from, Found f) {
        return Math.min(8, 4 + dist(from, f.pos()) / 128.0);
    }

    /** What the cartographer says on the services page. */
    static String line(ServerLevel level, Mob mob) {
        List<Found> c = chart(level, mob);
        if (c == null) {
            return "~Let me look over my charts. Ask me again in a moment.";
        }
        return c.isEmpty() ? "~Nothing worth a map near here, I'm afraid." : "~I've charted these nearby. Care for a map?";
    }

    static void replies(ServerLevel level, Mob mob, ServerPlayer p, List<String[]> replies) {
        List<Found> c = chart(level, mob);
        if (c == null) {
            return;
        }
        BlockPos from = center(level, mob);
        String k = key(level, mob);
        for (int i = 0; i < c.size(); i++) {
            Found f = c.get(i);
            int cost = Services.priceFor(mob, p, base(from, f));
            boolean sold = SOLD.contains(k + "|" + p.getUUID() + "|" + i);
            replies.add(new String[] {"svc:map:" + i, f.name() + ", " + Math.round(dist(from, f.pos()) / 10.0) * 10 + " " + dir(from, f.pos())
                    + " {}", sold ? "Bought today" : Services.affordFor(p, cost), Dialogue.icon(new ItemStack(Items.EMERALD), cost)});
        }
    }

    static String buy(ServerLevel level, Mob mob, ServerPlayer p, int i) {
        List<Found> c = CHARTS.get(key(level, mob));
        String k = key(level, mob);
        if (c == null || i < 0 || i >= c.size() || SOLD.contains(k + "|" + p.getUUID() + "|" + i)) {
            return null;
        }
        Found f = c.get(i);
        if (!Services.payFor(level, mob, p, Services.priceFor(mob, p, base(center(level, mob), f)), "a map")) {
            return null;
        }
        SOLD.add(k + "|" + p.getUUID() + "|" + i);
        ItemStack map = MapItem.create(level, f.pos().getX(), f.pos().getZ(), (byte) 2, true, true);
        MapItem.renderBiomePreviewMap(level, map);
        Holder<MapDecorationType> mark = f.key().endsWith("mansion") ? MapDecorationTypes.WOODLAND_MANSION
                : f.key().endsWith("monument") ? MapDecorationTypes.OCEAN_MONUMENT
                : f.key().endsWith("trial_chambers") ? MapDecorationTypes.TRIAL_CHAMBERS : MapDecorationTypes.RED_X;
        MapItemSavedData.addTargetDecoration(map, f.pos(), "+", mark);
        map.set(DataComponents.ITEM_NAME, Component.literal("Map to the " + f.name()));
        if (!p.getInventory().add(map)) {
            p.drop(map, false);
        }
        level.playSound(null, mob.blockPosition(), SoundEvents.VILLAGER_WORK_CARTOGRAPHER, SoundSource.NEUTRAL, 1f, 1f);
        return mob.getName().getString() + " sold you a map to the " + f.name() + ".";
    }
}
