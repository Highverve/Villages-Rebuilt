package io.github.highverve.villagesrebuilt;

import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * A villager who likes you may lend you a few emeralds; you owe them back with a quarter on top within two days.
 * Paying back (sneak + right-click with emeralds) pleases them; defaulting costs a lot, and the village hears of it.
 */
final class Loans {
    private static final String KEY = "villages_rebuilt:loan";
    private static final long TERM = 48000;
    private static final long GRACE = 24000;

    private Loans() {
    }

    /** Most they'd lend this player right now (0 = won't). */
    static int limit(Mob mob, Player p) {
        if (!LifeSettings.get().loans || !(mob instanceof AbstractVillager) || mob.isBaby()
                || mob.getPersistentData().contains(KEY)) {
            return 0;
        }
        int r = Regard.get(mob, p);
        if (r < LifeSettings.get().loanRegard) {
            return 0;
        }
        return Math.min(Purchases.purse(mob), 2 + r / 10);
    }

    /** Returns null, or why not: child, dislike, broke, already_lent. */
    static String lend(Mob mob, Player p, int n) {
        if (!LifeSettings.get().loans || !(mob instanceof AbstractVillager)) {
            return "cannot";
        }
        if (mob.isBaby()) {
            return "child";
        }
        if (mob.getPersistentData().contains(KEY)) {
            return "already_lent";
        }
        if (Regard.get(mob, p) < LifeSettings.get().loanRegard) {
            return "dislike";
        }
        int give = Math.min(Math.max(1, n), limit(mob, p));
        if (give <= 0) {
            return "broke";
        }
        Purchases.spend(mob, give);
        Gifts.drop(mob, new ItemStack(Items.EMERALD, give), p);
        int back = give + Math.max(1, Math.round(give * 0.25f));
        CompoundTag t = new CompoundTag();
        t.putUUID("player", p.getUUID());
        t.putInt("lent", give);
        t.putInt("owed", back);
        t.putLong("due", mob.level().getGameTime() + TERM);
        mob.getPersistentData().put(KEY, t);
        mob.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} lent {} emeralds to {} ({} due back)", mob.getName().getString(), give,
                p.getName().getString(), back);
        return null;
    }

    static int owed(Mob mob, Player p) {
        CompoundTag t = mob.getPersistentData().getCompound(KEY);
        return t.hasUUID("player") && t.getUUID("player").equals(p.getUUID()) ? t.getInt("owed") : 0;
    }

    /** Emeralds handed over toward a loan; returns how many were used. */
    static int repay(Mob mob, ServerPlayer p, int count) {
        int owed = owed(mob, p);
        if (owed <= 0) {
            return 0;
        }
        int use = Math.min(count, owed);
        CompoundTag t = mob.getPersistentData().getCompound(KEY);
        if (use >= owed) {
            mob.getPersistentData().remove(KEY);
            boolean late = mob.level().getGameTime() > t.getLong("due");
            Regard.adjustPersonal(mob, p, late ? 2 : 5);
            VillagesRebuiltApi.fire(mob, p, "loan_repaid", String.valueOf(use));
        } else {
            t.putInt("owed", owed - use);
            mob.getPersistentData().put(KEY, t);
            VillagesRebuiltApi.fire(mob, p, "loan_part", String.valueOf(owed - use));
        }
        return use;
    }

    /** Called every couple of seconds for villagers near a player. */
    static void check(Mob mob, ServerPlayer near) {
        CompoundTag t = mob.getPersistentData().getCompound(KEY);
        if (!t.hasUUID("player")) {
            return;
        }
        long now = mob.level().getGameTime();
        long due = t.getLong("due");
        UUID who = t.getUUID("player");
        Player debtor = mob.level().getPlayerByUUID(who);
        if (now > due + GRACE) {
            mob.getPersistentData().remove(KEY);
            if (debtor != null) {
                Regard.adjustPersonal(mob, debtor, -30);
                for (Mob o : mob.level().getEntitiesOfClass(Mob.class, mob.getBoundingBox().inflate(32),
                        o -> o != mob && (o instanceof AbstractVillager || GuardCompat.isGuard(o)))) {
                    Regard.adjust(o, debtor, -6);
                }
                VillagesRebuiltApi.fire(mob, debtor, "loan_default", String.valueOf(t.getInt("owed")));
            } else {
                Regard.set(mob, who, Regard.own(mob, who) - 30);
            }
            return;
        }
        if (now > due && !t.getBoolean("reminded") && debtor != null && debtor.distanceTo(mob) < 16) {
            t.putBoolean("reminded", true);
            mob.getPersistentData().put(KEY, t);
            VillagesRebuiltApi.fire(mob, debtor, "loan_reminder", String.valueOf(t.getInt("owed")));
        }
    }

    static boolean has(Mob mob) {
        return mob.getPersistentData().contains(KEY);
    }

    /** For the AI. */
    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().loans || !(mob instanceof AbstractVillager) || mob.isBaby()) {
            return "";
        }
        int owed = owed(mob, p);
        String n = p.getName().getString();
        if (owed > 0) {
            long left = mob.getPersistentData().getCompound(KEY).getLong("due") - mob.level().getGameTime();
            String when = left < 0 ? "it's overdue" : left < 24000 ? "it's due back by tomorrow" : "it's due back within two days";
            return "You lent " + n + " emeralds; they still owe you " + owed + " (" + when + "; they pay by handing you emeralds).";
        }
        if (has(mob)) {
            return "You've already lent emeralds to someone, so you won't lend more for now.";
        }
        int lim = limit(mob, p);
        return lim > 0 ? "You trust " + n + " enough to lend them up to " + lim + " emeralds, to be paid back with a"
                + " quarter on top within two days." : "";
    }
}
