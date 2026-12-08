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
}
