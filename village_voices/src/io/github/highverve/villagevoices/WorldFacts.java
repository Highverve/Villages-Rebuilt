package io.github.highverve.villagevoices;

import io.github.highverve.actiontext.ActionTextApi;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.AbstractGolem;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Facts about the world the AI may talk about: recent deaths of villagers/golems/named mobs, and above-ground
 * structures nearby. Gathered on the singleplayer (integrated) server; read on the client thread.
 */
final class WorldFacts {
    record Death(String name, String kind, String cause, String dim, int x, int y, int z, long day) {
    }

    record Place(String name, String id, String dim, int x, int y, int z, int minX, int minZ, int maxX, int maxZ) {
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final List<Death> DEATHS = new CopyOnWriteArrayList<>();
    private static volatile List<Place> places = List.of();
    private static volatile Path serverDir;
    private static int scanTimer;
    private static double lastScanX = Double.NaN, lastScanZ;

    private WorldFacts() {
    }

    // ---------------------------------------------------------------- storage

    /** Where memory lives: inside the world save in singleplayer, else config/village_voices/servers/&lt;address&gt;. */
    static Path storageDir() {
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer srv = mc.getSingleplayerServer();
        if (srv != null) {
            return worldDir(srv.getWorldPath(LevelResource.ROOT).normalize());
        }
        ServerData sd = mc.getCurrentServer();
        if (sd != null) {
            return VoicesSettings.dir().resolve("servers").resolve(sd.ip.replaceAll("[^A-Za-z0-9._-]", "_"));
        }
        return null;
    }

    /** &lt;world&gt;/village_voices (moved over from the old &lt;world&gt;/action_text on first use). */
    private static Path worldDir(Path root) {
        Path dir = root.resolve(VillageVoices.MODID);
        Path old = root.resolve("action_text");
        try {
            if (!Files.exists(dir) && Files.isDirectory(old)) {
                Files.move(old, dir);
            }
        } catch (Exception ex) {
            VillageVoices.LOG.warn("[village_voices] Could not move {} to {}: {}", old, dir, ex.toString());
        }
        return dir;
    }

    // ---------------------------------------------------------------- server side

    static void onServerStarted(ServerStartedEvent e) {
        serverDir = worldDir(e.getServer().getWorldPath(LevelResource.ROOT).normalize());
        DEATHS.clear();
        places = List.of();
        Path f = serverDir.resolve("deaths.json");
        try {
            if (Files.exists(f)) {
                try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                    List<Death> l = GSON.fromJson(r, new TypeToken<List<Death>>() {
                    }.getType());
                    if (l != null) {
                        DEATHS.addAll(l);
                    }
                }
            }
        } catch (Exception ex) {
            VillageVoices.LOG.warn("[village_voices] Could not read deaths.json: {}", ex.toString());
        }
    }

    static void onServerStopped(ServerStoppedEvent e) {
        serverDir = null;
        DEATHS.clear();
        places = List.of();
        lastScanX = Double.NaN;
    }

    static void onDeath(LivingDeathEvent e) {
        if (!e.getEntity().level().isClientSide()) {
            // a villager killed by a zombie may turn into one instead: only a death if they didn't
            if (VillageVoices.VR) {
                io.github.highverve.villagesrebuilt.VillagesRebuiltApi.unlessTurned(e, () -> noteDeath(e));
            } else {
                noteDeath(e);
            }
        }
    }

    private static void noteDeath(LivingDeathEvent e) {
        LivingEntity ent = e.getEntity();
        if (ent.level().isClientSide() || !(ent.level() instanceof ServerLevel level) || serverDir == null
                || !VoicesSettings.get().aiDeathMemory) {
            return;
        }
        boolean villagerLike = ent instanceof AbstractVillager || ent instanceof AbstractGolem
                || (ent instanceof Mob m && VoicesSettings.get().aiSpeakingMobs.contains(ActionTextApi.mobId(m)));
        boolean named = ent.hasCustomName() && !(ent instanceof Enemy);
        if (!villagerLike && !named) {
            return;
        }
        String kind = ent.getType().getDescription().getString();
        String name = ent.hasCustomName() ? ent.getCustomName().getString() : kind;
        String cause = e.getSource().getLocalizedDeathMessage(ent).getString();
        DEATHS.add(new Death(name, kind, cause, level.dimension().location().toString(),
                ent.getBlockX(), ent.getBlockY(), ent.getBlockZ(), level.getDayTime()));
        while (DEATHS.size() > 100) {
            DEATHS.remove(0);
        }
        try {
            Files.createDirectories(serverDir);
            try (Writer w = Files.newBufferedWriter(serverDir.resolve("deaths.json"), StandardCharsets.UTF_8)) {
                GSON.toJson(new ArrayList<>(DEATHS), w);
            }
        } catch (Exception ex) {
            VillageVoices.LOG.warn("[village_voices] Could not save deaths.json: {}", ex.toString());
        }
    }

    /** Every 30 s (or after moving 64+ blocks) lists structures that start in loaded chunks near the player. */
    static void onServerTick(ServerTickEvent.Post e) {
        if (!VoicesSettings.get().aiEnabled) {
            return;
        }
        if (++residentTimer >= 100) {
            residentTimer = 0;
            try {
                scanResidents(e.getServer());
            } catch (Exception ex) {
                VillageVoices.LOG.warn("[village_voices] Resident scan failed: {}", ex.toString());
            }
        }
        if (!VoicesSettings.get().aiStructures) {
            return;
        }
        MinecraftServer server = e.getServer();
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) {
            return;
        }
        ServerPlayer p = players.get(0);
        boolean moved = Double.isNaN(lastScanX)
                || Math.abs(p.getX() - lastScanX) + Math.abs(p.getZ() - lastScanZ) > 64;
        if (++scanTimer < 600 && !moved) {
            return;
        }
        scanTimer = 0;
        lastScanX = p.getX();
        lastScanZ = p.getZ();
        try {
            List<Place> found = scan(p.serverLevel(), p.getBlockX(), p.getBlockZ());
            java.util.Map<String, String> towns = new java.util.HashMap<>();
            for (Place pl : found) {
                if (VillageVoices.VR && pl.name().contains("village")) {
                    int r = Math.max(pl.maxX() - pl.minX(), pl.maxZ() - pl.minZ()) / 2 + 48;
                    String t = io.github.highverve.villagesrebuilt.VillagesRebuiltApi.villageName(p.serverLevel(), pl.x(), pl.z(), r);
                    if (t != null) {
                        towns.put(townKey(pl), t);
                    }
                }
            }
            TOWNS = towns;
            places = found;
        } catch (Exception ex) {
            VillageVoices.LOG.warn("[village_voices] Structure scan failed: {}", ex.toString());
        }
    }

    // ---------------------------------------------------------------- residents (who lives around here)

    record Resident(java.util.UUID uuid, String name, String role, String dim, double x, double z,
                    Integer jobX, Integer jobZ, boolean protector) {
    }

    private static volatile List<Resident> residents = List.of();
    private static int residentTimer;

    /** Every 5 s: villagers, guards and golems in loaded chunks around the player, with jobs and workplaces. */
    private static void scanResidents(MinecraftServer server) {
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) {
            residents = List.of();
            return;
        }
        ServerPlayer p = players.get(0);
        ServerLevel level = p.serverLevel();
        String dim = level.dimension().location().toString();
        List<Resident> out = new ArrayList<>();
        for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(160), x -> x.isAlive()
                && (Persona.speaksWords(x) || x instanceof AbstractGolem))) {
            if (m instanceof net.minecraft.world.entity.raid.Raider) {
                continue;
            }
            String kind = m.getType().getDescription().getString();
            String name = m.hasCustomName() ? m.getCustomName().getString().replaceAll("§.?", "") : kind;
            String role;
            Integer jx = null, jz = null;
            boolean protector = false;
            if (m instanceof net.minecraft.world.entity.npc.Villager v) {
                var prof = v.getVillagerData().getProfession();
                if (v.isBaby()) {
                    role = "a child";
                } else if (prof == net.minecraft.world.entity.npc.VillagerProfession.NONE
                        || prof == net.minecraft.world.entity.npc.VillagerProfession.NITWIT) {
                    role = "no job";
                } else {
                    role = Persona.professionLabel(net.minecraft.core.registries.BuiltInRegistries.VILLAGER_PROFESSION.getKey(prof));
                    var site = v.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.JOB_SITE);
                    if (site.isPresent() && site.get().dimension().equals(level.dimension())) {
                        jx = site.get().pos().getX();
                        jz = site.get().pos().getZ();
                    }
                }
            } else if (m instanceof net.minecraft.world.entity.npc.WanderingTrader) {
                role = "wandering trader, just passing through";
            } else if (m instanceof AbstractGolem) {
                role = kind.toLowerCase();
                protector = true;
            } else {
                role = kind.toLowerCase();
                protector = true; // guards and other speaking protectors
            }
            out.add(new Resident(m.getUUID(), name, role, dim, m.getX(), m.getZ(), jx, jz, protector));
        }
        residents = out;
    }

    /** Who lives around {@code mob} (within 96 blocks), with work and where they are, for the AI. Null if unknown. */
    static List<String> residentsNear(Mob mob) {
        List<Resident> all = residents;
        if (all.isEmpty() || Minecraft.getInstance().getSingleplayerServer() == null) {
            return null;
        }
        String dim = mob.level().dimension().location().toString();
        List<Resident> l = new ArrayList<>(all);
        l.removeIf(r -> !r.dim().equals(dim) || r.uuid().equals(mob.getUUID())
                || (r.x() - mob.getX()) * (r.x() - mob.getX()) + (r.z() - mob.getZ()) * (r.z() - mob.getZ()) > 96 * 96);
        l.sort(Comparator.comparingDouble(r -> (r.x() - mob.getX()) * (r.x() - mob.getX())
                + (r.z() - mob.getZ()) * (r.z() - mob.getZ())));
        List<String> out = new ArrayList<>();
        int golems = 0;
        for (Resident r : l) {
            if (r.protector() && r.name().equalsIgnoreCase(r.role())) {
                golems++; // unnamed golems: just counted
                continue;
            }
            if (out.size() >= 14) {
                continue;
            }
            double dx = r.x() - mob.getX(), dz = r.z() - mob.getZ();
            double d = Math.sqrt(dx * dx + dz * dz);
            StringBuilder sb = new StringBuilder(r.name()).append(" (").append(r.role());
            if (r.jobX() != null) {
                double jx = r.jobX() + 0.5 - mob.getX(), jz = r.jobZ() + 0.5 - mob.getZ();
                double jd = Math.sqrt(jx * jx + jz * jz);
                sb.append(", workstation ").append(jd < 6 ? "right here" : roughDistance(jd) + " " + direction(jx, jz));
            }
            sb.append(", now ").append(d < 6 ? "right here" : roughDistance(d) + " " + direction(dx, dz)).append(")");
            out.add(sb.toString());
        }
        if (golems > 0) {
            out.add(golems + " unnamed golem" + (golems == 1 ? "" : "s") + " guarding the area");
        }
        return out;
    }

    // ---------------------------------------------------------------- useful blocks nearby (anvils, tables, chests...)

    private static final java.util.regex.Pattern USEFUL = java.util.regex.Pattern.compile(
            "(?:^|_)(anvil|crafting_table|workbench|smithing_table|grindstone|enchanting_table|stonecutter|loom|cartography_table"
                    + "|fletching_table|brewing_stand|blast_furnace|smoker|furnace|lectern|chest|barrel|bell|waystone|sharestone"
                    + "|portstone|warp_plate)(?:$|_)");
    private static final Map<net.minecraft.world.level.block.Block, String> USEFUL_CACHE = new java.util.HashMap<>();
    private static String blocksKey;
    private static long blocksAt;
    private static List<String> blocksCached = List.of();

    private static String usefulKind(net.minecraft.world.level.block.Block b) {
        return USEFUL_CACHE.computeIfAbsent(b, k -> {
            String path = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(k).getPath();
            if (path.contains("chestplate") || path.contains("potted") || path.contains("cactus") || path.contains("_pane") || path.endsWith("_slab")
                    || path.endsWith("_stairs") || path.endsWith("_wall")) {
                return "";
            }
            java.util.regex.Matcher m = USEFUL.matcher(path);
            if (!m.find()) {
                return "";
            }
            String g = m.group(1);
            return switch (g) {
                case "anvil" -> "anvil";
                case "crafting_table", "workbench" -> "crafting table";
                case "chest", "barrel" -> path.contains("ender") ? "ender chest" : "storage";
                default -> g.replace('_', ' ');
            };
        });
    }

    /** Useful blocks within 40 blocks of the mob (anvils, crafting tables, chests with untouched loot...). */
    static List<String> blocksNear(Mob mob, net.minecraft.world.entity.Entity from) {
        var level = mob.level();
        int bx = mob.getBlockX(), by = mob.getBlockY(), bz = mob.getBlockZ();
        String key = level.dimension().location() + "|" + (bx >> 3) + "|" + (by >> 3) + "|" + (bz >> 3) + "|" + from.getBlockX() + "|" + from.getBlockY() + "|" + from.getBlockZ();
        if (key.equals(blocksKey) && System.currentTimeMillis() - blocksAt < 15_000) {
            return blocksCached;
        }
        IntegratedServer srv = Minecraft.getInstance().getSingleplayerServer();
        ServerLevel sl = srv == null ? null : srv.getLevel(level.dimension());
        final int r = 40;
        Map<String, List<net.minecraft.core.BlockPos>> found = new java.util.LinkedHashMap<>();
        int untouched = 0;
        net.minecraft.core.BlockPos nearestLoot = null;
        double nearestLootD = Double.MAX_VALUE;
        for (int cx = (bx - r) >> 4; cx <= (bx + r) >> 4; cx++) {
            for (int cz = (bz - r) >> 4; cz <= (bz + r) >> 4; cz++) {
                var chunk = level.getChunkSource().getChunk(cx, cz, false);
                if (chunk == null) {
                    continue;
                }
                var sections = chunk.getSections();
                for (int si = 0; si < sections.length; si++) {
                    var sec = sections[si];
                    int sy = net.minecraft.core.SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(si));
                    if (sec == null || sec.hasOnlyAir() || sy + 16 < by - 24 || sy > by + 24
                            || !sec.getStates().maybeHas(s -> !usefulKind(s.getBlock()).isEmpty())) {
                        continue;
                    }
                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                var st = sec.getBlockState(x, y, z);
                                String kind = usefulKind(st.getBlock());
                                if (kind.isEmpty() || st.toString().contains("half=upper")) {
                                    continue; // the top half of a tall block (waystones) is the same block
                                }
                                var pos = new net.minecraft.core.BlockPos((cx << 4) + x, sy + y, (cz << 4) + z);
                                if (pos.distSqr(mob.blockPosition()) > r * r) {
                                    continue;
                                }
                                if (kind.equals("storage") && sl != null) {
                                    LevelChunk sc = sl.getChunkSource().getChunkNow(cx, cz);
                                    var be = sc == null ? null : sc.getBlockEntity(pos);
                                    if (be instanceof net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity rc
                                            && rc.getLootTable() != null) {
                                        untouched++;
                                        double d = pos.distSqr(mob.blockPosition());
                                        if (d < nearestLootD) {
                                            nearestLootD = d;
                                            nearestLoot = pos;
                                        }
                                    }
                                }
                                found.computeIfAbsent(kind, k -> new ArrayList<>()).add(pos);
                            }
                        }
                    }
                }
            }
        }
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, List<net.minecraft.core.BlockPos>> en : found.entrySet()) {
            var list = en.getValue();
            var near = list.stream().min(Comparator.comparingDouble(p -> p.distSqr(from.blockPosition()))).get();
            String name = en.getKey().equals("storage") ? "chests/barrels" : en.getKey();
            String where = where(from, near);
            String s = list.size() == 1 ? (Persona.article(name) + " " + name + " " + where)
                    : list.size() + " " + plural(name) + " (nearest " + where + ")";
            if (en.getKey().equals("storage") && untouched > 0) {
                s += "; " + untouched + " of them still untouched with loot inside (nearest " + where(from, nearestLoot) + ")";
            }
            out.add(s);
        }
        blocksKey = key;
        blocksAt = System.currentTimeMillis();
        blocksCached = out;
        return out;
    }

    private static String plural(String n) {
        return n.endsWith("s") ? n : n.endsWith("h") ? n + "es" : n + "s";
    }

    /** Where a block is as seen from {@code from} (the traveler), e.g. "about 12 blocks to the north-east". */
    private static String where(net.minecraft.world.entity.Entity from, net.minecraft.core.BlockPos p) {
        double dx = p.getX() + 0.5 - from.getX(), dz = p.getZ() + 0.5 - from.getZ();
        double d = Math.sqrt(dx * dx + dz * dz);
        int dy = p.getY() - from.getBlockY();
        String h = d < 4 ? "just a few steps away" : roughDistance(d) + " to the " + direction(dx, dz);
        if (dy > 4) {
            h += ", upstairs";
        } else if (dy < -4) {
            h += ", below ground";
        }
        return h;
    }

    private static List<Place> scan(ServerLevel level, int px, int pz) {
        int r = VoicesSettings.get().aiStructureRange >> 4;
        int pcx = px >> 4, pcz = pz >> 4;
        String dim = level.dimension().location().toString();
        var reg = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        List<Place> out = new ArrayList<>();
        for (int cx = pcx - r; cx <= pcx + r; cx++) {
            for (int cz = pcz - r; cz <= pcz + r; cz++) {
                LevelChunk c = level.getChunkSource().getChunkNow(cx, cz);
                if (c == null) {
                    continue;
                }
                for (Map.Entry<Structure, StructureStart> en : c.getAllStarts().entrySet()) {
                    StructureStart st = en.getValue();
                    if (st == null || !st.isValid()) {
                        continue;
                    }
                    ResourceLocation id = reg.getKey(en.getKey());
                    if (id == null) {
                        continue;
                    }
                    BoundingBox bb = st.getBoundingBox();
                    int x = (bb.minX() + bb.maxX()) / 2, z = (bb.minZ() + bb.maxZ()) / 2;
                    LevelChunk hc = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
                    int surface = hc != null ? hc.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15)
                            : c.getHeight(Heightmap.Types.WORLD_SURFACE, 8, 8);
                    if (bb.maxY() < surface - 2 || bb.minY() < surface - 24) {
                        continue; // underground or underwater
                    }
                    out.add(new Place(pretty(id), id.toString(), dim, x, (bb.minY() + bb.maxY()) / 2, z,
                            bb.minX(), bb.minZ(), bb.maxX(), bb.maxZ()));
                }
            }
        }
        // villages founded by players have no structure of their own
        for (String[] s : VillageVoices.VR ? io.github.highverve.villagesrebuilt.VillagesRebuiltApi.settlements(level)
                : java.util.List.<String[]>of()) {
            int x = Integer.parseInt(s[2]), y = Integer.parseInt(s[3]), z = Integer.parseInt(s[4]);
            int rad = Integer.parseInt(s[5]);
            if (Math.abs(x - px) <= VoicesSettings.get().aiStructureRange + rad
                    && Math.abs(z - pz) <= VoicesSettings.get().aiStructureRange + rad) {
                out.add(new Place(s[1] + " village", "villages_rebuilt:settlement", dim, x, y, z, x - rad, z - rad,
                        x + rad, z + rad));
            }
        }
        return out;
    }

    /** "towns_and_towers:village_meadow" -> "meadow village"; "minecraft:pillager_outpost" -> "pillager outpost". */
    static String pretty(ResourceLocation id) {
        String p = id.getPath();
        int slash = p.lastIndexOf('/');
        if (slash >= 0) {
            p = p.substring(slash + 1);
        }
        p = p.replaceAll("_?\\d+$", "").replaceAll("_(start|main|base|structure)$", "");
        if (p.startsWith("village_")) {
            p = p.substring(8) + "_village";
        }
        return p.replace('_', ' ').trim();
    }

    // ---------------------------------------------------------------- client side (prompt facts)

    static String direction(double dx, double dz) {
        String[] names = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};
        double deg = Math.toDegrees(Math.atan2(dx, -dz));
        int i = (int) Math.floorMod(Math.round(deg / 45.0), 8);
        return names[i];
    }

    static String roughDistance(double d) {
        if (d < 24) {
            return "very close by";
        }
        return "about " + (int) (Math.round(d / 10.0) * 10) + " blocks";
    }

    /** Above-ground places near the mob, nearest first (max 5). */
    /** The known place whose name best matches what the AI called it ("the Pillager Outpost", "outpost"...). */
    static Place findPlace(Mob mob, String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String n = name.toLowerCase(java.util.Locale.ROOT).replaceAll("^(the|a|an)\\s+", "").replaceAll("[^a-z0-9 ]", "").trim();
        String dim = mob.level().dimension().location().toString();
        Place best = null;
        double bestScore = 0;
        for (Place p : places) {
            if (!p.dim().equals(dim)) {
                continue;
            }
            String pn = (p.name() + (town(p) != null ? " " + town(p) : "")).toLowerCase(java.util.Locale.ROOT);
            double score = 0;
            if (pn.equals(n)) {
                score = 3;
            } else if (pn.contains(n) || n.contains(pn)) {
                score = 2;
            } else {
                for (String w : n.split(" ")) {
                    if (w.length() > 3 && pn.contains(w)) {
                        score = Math.max(score, 1);
                    }
                }
            }
            if (score == 0) {
                continue;
            }
            double dx = p.x() - mob.getX(), dz = p.z() - mob.getZ();
            score -= Math.sqrt(dx * dx + dz * dz) / 10000.0; // nearer wins a tie
            if (score > bestScore) {
                bestScore = score;
                best = p;
            }
        }
        return best;
    }

    /** Village name (from its waystone) per place. */
    private static volatile java.util.Map<String, String> TOWNS = java.util.Map.of();

    private static String townKey(Place p) {
        return p.dim() + "|" + p.minX() + "|" + p.minZ();
    }

    static String town(Place p) {
        return TOWNS.get(townKey(p));
    }

    static List<String> placesNear(Mob mob) {
        List<String> out = new ArrayList<>();
        if (!VoicesSettings.get().aiStructures) {
            return out;
        }
        String dim = mob.level().dimension().location().toString();
        double mx = mob.getX(), mz = mob.getZ();
        int range = VoicesSettings.get().aiStructureRange;
        List<Place> l = new ArrayList<>(places);
        l.removeIf(p -> !p.dim().equals(dim));
        l.sort(Comparator.comparingDouble(p -> (p.x() - mx) * (p.x() - mx) + (p.z() - mz) * (p.z() - mz)));
        for (Place p : l) {
            if (out.size() >= 5) {
                break;
            }
            double dx = p.x() - mx, dz = p.z() - mz;
            double d = Math.sqrt(dx * dx + dz * dz);
            boolean inside = mx >= p.minX() - 16 && mx <= p.maxX() + 16 && mz >= p.minZ() - 16 && mz <= p.maxZ() + 16;
            String town = town(p);
            if (inside && town != null) {
                out.add("you live in " + town + ", " + Persona.article(p.name()) + " " + p.name() + " (that is this"
                        + " village's name), right here");
            } else if (inside) {
                out.add("you are at the " + p.name() + " right here");
            } else if (d <= range && town != null) {
                out.add(town + " (" + Persona.article(p.name()) + " " + p.name() + ") " + roughDistance(d) + " to the "
                        + direction(dx, dz));
            } else if (d <= range) {
                out.add(Persona.article(p.name()) + " " + p.name() + " " + roughDistance(d) + " to the "
                        + direction(dx, dz));
            }
        }
        return out;
    }

    /** Recent deaths within 96 blocks of the mob in the last 7 days (max 4). */
    static List<String> deathsNear(Mob mob) {
        List<String> out = new ArrayList<>();
        if (!VoicesSettings.get().aiDeathMemory) {
            return out;
        }
        String dim = mob.level().dimension().location().toString();
        long now = mob.level().getDayTime();
        List<Death> l = new ArrayList<>(DEATHS);
        for (int i = l.size() - 1; i >= 0 && out.size() < 4; i--) {
            Death d = l.get(i);
            double dx = d.x() - mob.getX(), dz = d.z() - mob.getZ();
            long ago = (now - d.day()) / 24000L;
            if (!d.dim().equals(dim) || dx * dx + dz * dz > 96 * 96 || ago > 7 || ago < 0) {
                continue;
            }
            String when = ago == 0 ? "earlier today" : ago == 1 ? "yesterday" : ago + " days ago";
            String who = d.name().equals(d.kind()) ? Persona.article(d.kind()) + " " + d.kind()
                    : d.name() + " (" + d.kind().toLowerCase() + ")";
            String cause = d.cause();
            if (!d.name().equals(d.kind()) && cause.startsWith(d.name())) {
                cause = cause.substring(d.name().length()).trim();
            } else if (cause.startsWith(d.kind())) {
                cause = cause.substring(d.kind().length()).trim();
            }
            out.add(who + " " + cause + ", " + when);
        }
        return out;
    }
}
