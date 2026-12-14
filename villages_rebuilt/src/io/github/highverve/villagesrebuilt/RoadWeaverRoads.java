package io.github.highverve.villagesrebuilt;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/**
 * RoadWeaver's roads, when that mod is installed (it's optional: nothing here needs it). Asked through its own public
 * check, the one it uses to keep trees off its roads, so a village's ring palisade leaves a gateway where one of its
 * roads runs through, and never stands on one. Looked up by name: if RoadWeaver is missing, or a version of it has
 * moved or changed the check, the answer is simply "no road" (said once in the log).
 */
final class RoadWeaverRoads {
    private RoadWeaverRoads() {
    }

    /** Where the check has lived: RoadWeaver 2.3 (persistence) and its later builds (worldgen.road). */
    private static final String[] CLASSES = {"net.shiroha233.roadweaver.persistence.RoadPositionQuery",
            "net.shiroha233.roadweaver.worldgen.road.RoadPositionQuery"};

    private static MethodHandle onRoad;
    private static boolean looked;

    private static MethodHandle find() {
        if (looked) {
            return onRoad;
        }
        looked = true;
        if (!net.neoforged.fml.ModList.get().isLoaded("roadweaver")) {
            return null;
        }
        for (String name : CLASSES) {
            try {
                Class<?> c = Class.forName(name);
                onRoad = MethodHandles.publicLookup().findStatic(c, "isOnRoad",
                        MethodType.methodType(boolean.class, ServerLevel.class, BlockPos.class));
                VillagesRebuilt.LOG.info("[villages_rebuilt] RoadWeaver found: ring palisades leave gateways for its roads.");
                return onRoad;
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // not in this version: the next place, or none
            }
        }
        VillagesRebuilt.LOG.warn("[villages_rebuilt] RoadWeaver is installed, but its road check wasn't found; "
                + "ring palisades won't see its roads.");
        return null;
    }

    /** Is one of RoadWeaver's roads (or its shoulder) at this column? Height doesn't matter. */
    static boolean at(ServerLevel level, BlockPos p) {
        MethodHandle h = find();
        if (h == null) {
            return false;
        }
        try {
            return (boolean) h.invokeExact(level, p);
        } catch (Throwable t) {
            onRoad = null; // it broke: don't ask again this session
            VillagesRebuilt.LOG.warn("[villages_rebuilt] RoadWeaver's road check failed; ring palisades won't see its roads.", t);
            return false;
        }
    }

    // ---------------------------------------------------------------- its road network (road survey notices)

    private static boolean netLooked;
    private static java.lang.reflect.Method provider, locations, structList, connections, ensure;

    private static boolean net() {
        if (netLooked) {
            return ensure != null;
        }
        netLooked = true;
        if (!net.neoforged.fml.ModList.get().isLoaded("roadweaver")) {
            return false;
        }
        try {
            Class<?> wd = Class.forName("net.shiroha233.roadweaver.persistence.WorldDataProvider");
            provider = wd.getMethod("getInstance");
            locations = wd.getMethod("getStructureLocations", ServerLevel.class);
            connections = wd.getMethod("getStructureConnections", ServerLevel.class);
            structList = Class.forName("net.shiroha233.roadweaver.core.model.StructureLocationData").getMethod("structureLocations");
            ensure = Class.forName("net.shiroha233.roadweaver.api.RoadNetworkApi").getMethod("ensureConnection",
                    ServerLevel.class, BlockPos.class, BlockPos.class);
            VillagesRebuilt.LOG.info("[villages_rebuilt] RoadWeaver's road network found: villages can post road surveys.");
        } catch (ReflectiveOperationException | LinkageError e) {
            ensure = null;
            VillagesRebuilt.LOG.warn("[villages_rebuilt] RoadWeaver's road network wasn't found; no road surveys.");
        }
        return ensure != null;
    }

    /** Can villages ask RoadWeaver for roads here? */
    static boolean roads(ServerLevel level) {
        return net() && level.dimension() == net.minecraft.world.level.Level.OVERWORLD;
    }

    /** RoadWeaver's own place for the village around this spot (where its roads start and end), within 160 blocks. */
    static BlockPos endpoint(ServerLevel level, BlockPos near) {
        if (!net()) {
            return null;
        }
        try {
            Object data = locations.invoke(provider.invoke(null), level);
            if (data == null) {
                return null;
            }
            BlockPos best = null;
            for (Object o : (java.util.List<?>) structList.invoke(data)) {
                if (o instanceof BlockPos b) {
                    double d = (b.getX() - near.getX()) * (double) (b.getX() - near.getX())
                            + (b.getZ() - near.getZ()) * (double) (b.getZ() - near.getZ());
                    if (d <= 160 * 160 && (best == null || d < (best.getX() - near.getX()) * (double) (best.getX() - near.getX())
                            + (best.getZ() - near.getZ()) * (double) (best.getZ() - near.getZ()))) {
                        best = b;
                    }
                }
            }
            return best;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static boolean close(BlockPos a, BlockPos b) {
        return a != null && b != null && Math.abs(a.getX() - b.getX()) <= 48 && Math.abs(a.getZ() - b.getZ()) <= 48;
    }

    /** Has RoadWeaver a road between these two places (built, being built, or planned; not one that failed)? */
    static boolean connected(ServerLevel level, BlockPos a, BlockPos b) {
        if (!net()) {
            return false;
        }
        try {
            for (Object c : (java.util.List<?>) connections.invoke(provider.invoke(null), level)) {
                BlockPos f = (BlockPos) c.getClass().getMethod("from").invoke(c);
                BlockPos t = (BlockPos) c.getClass().getMethod("to").invoke(c);
                Object st = c.getClass().getMethod("status").invoke(c);
                if (st != null && st.toString().equals("FAILED")) {
                    continue;
                }
                if (close(f, a) && close(t, b) || close(f, b) && close(t, a)) {
                    return true;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
        return false;
    }

    /** Asks RoadWeaver to chart and build a road between the two; false if it couldn't be asked. */
    static boolean connect(ServerLevel level, BlockPos a, BlockPos b) {
        if (!net()) {
            return false;
        }
        try {
            ensure.invoke(null, level, a, b);
            VillagesRebuilt.LOG.info("[villages_rebuilt] Asked RoadWeaver for a road from {} to {}", a.toShortString(), b.toShortString());
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            VillagesRebuilt.LOG.warn("[villages_rebuilt] RoadWeaver couldn't be asked for a road: {}", e.toString());
            return false;
        }
    }
}
