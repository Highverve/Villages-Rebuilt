package io.github.highverve.villagesrebuilt;

import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;

/**
 * Emeralds owed for a favor done on trust (guided now, pay after). Kept in the mob's saved data. Once due (on
 * arrival, or when the trip ends early), paying makes them happy; not paying within a few minutes, or leaving
 * without paying, costs a lot of regard.
 */
final class Debts {
    private static final String KEY = "villages_rebuilt:debt";
    static final long GRACE = 20 * 60 * 5;

    private Debts() {
    }

    static void owe(Mob mob, Player p, int amount) {
        CompoundTag t = new CompoundTag();
        t.putUUID("player", p.getUUID());
        t.putInt("amount", amount);
        t.putLong("due", -1);
        t.putBoolean("reminded", false);
        mob.getPersistentData().put(KEY, t);
    }

    /** How much the player owes, or 0. */
    static int owed(Mob mob, Player p) {
        CompoundTag t = mob.getPersistentData().getCompound(KEY);
        return t.hasUUID("player") && t.getUUID("player").equals(p.getUUID()) ? t.getInt("amount") : 0;
    }

    static boolean isDue(Mob mob) {
        return mob.getPersistentData().getCompound(KEY).getLong("due") >= 0
                && mob.getPersistentData().contains(KEY);
    }

    /** The favor is done (or over): payment is expected from now on. */
    static void makeDue(Mob mob) {
        CompoundTag root = mob.getPersistentData();
        if (!root.contains(KEY)) {
            return;
        }
        CompoundTag t = root.getCompound(KEY);
        if (t.getLong("due") < 0) {
            t.putLong("due", mob.level().getGameTime());
            root.put(KEY, t);
        }
    }

    /** Emeralds handed over; returns how many were used. */
    static int pay(Mob mob, ServerPlayer p, int count) {
        int owed = owed(mob, p);
        if (owed <= 0) {
            return 0;
        }
        int use = Math.min(count, owed);
        CompoundTag root = mob.getPersistentData();
        CompoundTag t = root.getCompound(KEY);
        if (use >= owed) {
            root.remove(KEY);
            Regard.adjustPersonal(mob, p, 4);
            VillagesRebuiltApi.fire(mob, p, "debt_paid", String.valueOf(use));
        } else {
            t.putInt("amount", owed - use);
            root.put(KEY, t);
            VillagesRebuiltApi.fire(mob, p, "debt_part", String.valueOf(owed - use));
        }
        return use;
    }

    /** Called every couple of seconds for mobs near players (and when a player comes back). */
    static void check(Mob mob, ServerPlayer near) {
        CompoundTag root = mob.getPersistentData();
        if (!root.contains(KEY)) {
            return;
        }
        CompoundTag t = root.getCompound(KEY);
        long due = t.getLong("due");
        if (due < 0) {
            return;
        }
        long now = mob.level().getGameTime();
        UUID who = t.getUUID("player");
        Player debtor = mob.level().getPlayerByUUID(who);
        if (now - due > GRACE) {
            root.remove(KEY);
            if (debtor != null) {
                Regard.adjustPersonal(mob, debtor, -25);
                VillagesRebuiltApi.fire(mob, debtor, "debt_unpaid", String.valueOf(t.getInt("amount")));
            } else {
                // they left: remember it against them when they're next met
                Regard.set(mob, who, Regard.own(mob, who) - 25);
            }
            return;
        }
        if (!t.getBoolean("reminded") && now - due > GRACE / 2 && debtor != null && debtor.distanceTo(mob) < 16) {
            t.putBoolean("reminded", true);
            root.put(KEY, t);
            VillagesRebuiltApi.fire(mob, debtor, "debt_reminder", String.valueOf(t.getInt("amount")));
        }
    }
}
