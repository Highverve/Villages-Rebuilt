package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BedBlock;

/**
 * A spare bed for the night, rented from the Elder (for a traveller who arrives late; not for those who live here).
 * The bed is one nobody sleeps in, in an empty house if there is one. Until the next morning it's the renter's: no
 * trespassing there, and a few sparks over it now and then so it can be found in the dark.
 */
final class Rentals {
    private Rentals() {
    }

    /** On a player: the bed rented (BlockPos.asLong), its dimension, and the day it's for (it lasts until that next morning). */
    private static final String KEY = "villages_rebuilt:rented_bed";

    static int price() {
        return Math.max(0, LifeSettings.get().bedRentPrice);
    }

    /** Lives here (owns a house in this village): no renting. */
    static boolean resident(ServerLevel level, BlockPos bell, Player p) {
        Homes.Home h = Homes.of(p);
        return h != null && h.dim.equals(level.dimension().location().toString())
                && bell.distSqr(new BlockPos(h.x, h.y, h.z)) < 112 * 112;
    }

    /** The bed rented tonight, if any (in this level). */
    static BlockPos rented(ServerLevel level, Player p) {
        CompoundTag t = p.getPersistentData().getCompound(KEY);
        if (t.isEmpty() || !t.getString("dim").equals(level.dimension().location().toString())) {
            return null;
        }
        long day = level.getDayTime() / 24000L, tod = level.getDayTime() % 24000L;
        long until = t.getLong("day") + 1; // the next morning, at 7am
        if (day > until || day == until && tod >= 1000) {
            p.getPersistentData().remove(KEY);
            return null;
        }
        return BlockPos.of(t.getLong("pos"));
    }

    /** Near the bed they rented (the room it's in): not trespassing. */
    static boolean guestNear(ServerLevel level, Player p, BlockPos bed) {
        BlockPos b = rented(level, p);
        return b != null && b.distSqr(bed) < 8 * 8;
    }

    /** A spare bed: in an empty house if there is one, else a free bed in any house no player owns. Nearest the bell. */
    private static BlockPos spare(ServerLevel level, BlockPos bell) {
        PoiManager poi = level.getPoiManager();
        Set<BlockPos> free = new HashSet<>(poi.getInRange(h -> h.is(PoiTypes.HOME), bell, 112, PoiManager.Occupancy.HAS_SPACE)
                .map(PoiRecord::getPos).toList());
        List<BlockPos> empty = new ArrayList<>(), any = new ArrayList<>();
        for (Houses.House h : Houses.houses(level, bell)) {
            if (Houses.ownedByAPlayer(level, h)) {
                continue;
            }
            boolean allFree = free.containsAll(h.beds());
            for (BlockPos b : h.beds()) {
                if (free.contains(b) && level.getBlockState(b).getBlock() instanceof BedBlock) {
                    (allFree ? empty : any).add(b);
                }
            }
        }
        List<BlockPos> from = empty.isEmpty() ? any : empty;
        BlockPos best = null;
        for (BlockPos b : from) {
            if (best == null || b.distSqr(bell) < best.distSqr(bell)) {
                best = b;
            }
        }
        return best;
    }

    private static String direction(BlockPos from, BlockPos to) {
        String[] names = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};
        double deg = Math.toDegrees(Math.atan2(to.getX() - from.getX(), -(to.getZ() - from.getZ())));
        return names[Math.floorMod((int) Math.round(deg / 45.0), 8)];
    }

    /** Renting: what the Elder says. */
    static String rent(ServerLevel level, BlockPos bell, ServerPlayer p) {
        if (resident(level, bell, p)) {
            return "~You've a home here already.";
        }
        BlockPos had = rented(level, p);
        if (had != null) {
            return "~Your bed's waiting, " + where(bell, had) + ".";
        }
        int price = price();
        if (p.getInventory().countItem(Items.EMERALD) < price) {
            return "~A bed's " + price + (price == 1 ? " emerald" : " emeralds") + " a night.";
        }
        BlockPos bed = spare(level, bell);
        if (bed == null) {
            return "~Every bed's taken tonight, I'm afraid.";
        }
        if (price > 0 && !p.getAbilities().instabuild) {
            var inv = p.getInventory();
            int left = price;
            for (int i = 0; i < inv.getContainerSize() && left > 0; i++) {
                var s = inv.getItem(i);
                if (s.is(Items.EMERALD)) {
                    int k = Math.min(left, s.getCount());
                    s.shrink(k);
                    left -= k;
                }
            }
        }
        if (price > 0) {
            Treasury.add(level, bell, price, "a bed for the night, let to " + p.getName().getString(), false);
        }
        CompoundTag t = new CompoundTag();
        t.putLong("pos", bed.asLong());
        t.putString("dim", level.dimension().location().toString());
        t.putLong("day", level.getDayTime() / 24000L);
        p.getPersistentData().put(KEY, t);
        sparks(level, p, bed);
        return "~There's a spare bed " + where(bell, bed) + ". It's yours till morning.";
    }

    private static String where(BlockPos bell, BlockPos bed) {
        int d = (int) Math.sqrt(bell.distSqr(bed));
        return d < 8 ? "right by the bell" : "about " + Math.max(10, Math.round(d / 5f) * 5) + " blocks " + direction(bell, bed) + " of the bell";
    }

    private static void sparks(ServerLevel level, ServerPlayer p, BlockPos bed) {
        level.sendParticles(p, ParticleTypes.HAPPY_VILLAGER, true, bed.getX() + 0.5, bed.getY() + 1.0, bed.getZ() + 0.5,
                6, 0.3, 0.3, 0.3, 0);
    }

    /** Every two seconds: a few sparks over a rented bed, for its renter, until they're in it or it's morning. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 40 != 0) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            if (!p.getPersistentData().contains(KEY) || p.isSleeping()) {
                continue;
            }
            ServerLevel level = p.serverLevel();
            BlockPos bed = rented(level, p);
            if (bed != null && p.distanceToSqr(bed.getCenter()) < 64 * 64) {
                sparks(level, p, bed);
            }
        }
    }
}
