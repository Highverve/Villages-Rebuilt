package io.github.highverve.villagesrebuilt;

import java.util.Comparator;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;

/**
 * Settling a fine by saying so to a guard, in chat: "@Robby pay", "@Robby service" (work it off) or "@Robby jail"
 * (serve it as time). Plain words, read on the server, so it works without Village Voices and on dedicated servers.
 * An unnamed guard answers to "@guard".
 */
final class Fines {
    private Fines() {
    }

    /** The guard this "@Name ..." is said to: one nearby whose name it starts with (the nearest, if several). */
    static Mob guardNamed(ServerPlayer p, String low) {
        return p.serverLevel().getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(24),
                        m -> m.isAlive() && GuardCompat.isGuard(m) && nameLength(m, low) > 0)
                .stream().min(Comparator.comparingDouble(m -> m.distanceToSqr(p))).orElse(null);
    }

    /** How much of "@name ..." (after the @) is this guard's name; 0 if it isn't theirs. */
    static int nameLength(Mob m, String low) {
        String name = m.getName().getString().toLowerCase(Locale.ROOT);
        if (name.isEmpty() || !low.startsWith("@" + name)) {
            return 0;
        }
        int end = name.length() + 1;
        return low.length() == end || !Character.isLetterOrDigit(low.charAt(end)) ? name.length() : 0;
    }

    /** 1 pay, 2 community service, 3 jail; 0 for anything else (left to chat, or to Village Voices). */
    static int word(String rest) {
        String s = rest.toLowerCase(Locale.ROOT).replaceAll("[^a-z' ]", " ").trim().replaceAll("\\s+", " ")
                .replaceAll("^(i'?ll|i will|let me) ", "").replaceAll(" (please|then|now)$", "");
        if (s.matches("pay|pay it|pay the fine|pay my fine")) {
            return 1;
        }
        if (s.matches("service|community service|work|work it off|do service|do community service")) {
            return 2;
        }
        if (s.matches("jail|go to jail|serve|serve time|serve my time|do the time|do my time|lock me up|cell")) {
            return 3;
        }
        return 0;
    }

    /** Carries out the choice. Returns what to tell the player (null when what happened already says it). */
    static String choose(ServerPlayer p, Mob guard, int choice) {
        ServerLevel level = p.serverLevel();
        BlockPos at = guard.blockPosition();
        int fine = Crimes.owed(level, at, p);
        if (fine <= 0 && (choice != 2 || Repairs.owed(level, at, p) <= 0)) {
            return "You don't owe this village a fine.";
        }
        String name = guard.getName().getString();
        switch (choice) {
            case 1 -> {
                if (Crimes.payFromPockets(level, at, p, guard, "")) {
                    return "You pay the " + fine + (fine == 1 ? " emerald" : " emeralds") + " you owed.";
                }
                return "You don't have the " + fine + " emeralds on you. Hand " + name + " what you have (sneak +"
                        + " right-click with emeralds), or say \"@" + name + " service\" to work it off.";
            }
            case 2 -> {
                String why = Service.assign(guard, p);
                return why == null ? null : "This village doesn't take community service.";
            }
            default -> {
                String why = Jails.surrender(guard, p);
                return why == null ? null : "There's no free cell here. Pay, or say \"@" + name + " service\" to work it off.";
            }
        }
    }

    /** When a fine starts: how to settle it, naming the nearest guard. */
    static void hint(ServerLevel level, BlockPos where, ServerPlayer p) {
        Mob guard = level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(48), m -> m.isAlive() && GuardCompat.isGuard(m))
                .stream().min(Comparator.comparingDouble(m -> m.distanceToSqr(p))).orElse(null);
        String n = "@" + (guard == null ? "Guard" : guard.getName().getString());
        StringBuilder sb = new StringBuilder("To settle a fine, tell a guard: \"" + n + " pay\"");
        boolean service = LifeSettings.get().communityService;
        boolean jail = LifeSettings.get().jails && Jails.cellFor(level, where);
        if (service) {
            sb.append(jail ? ", " : " or ").append("\"").append(n).append(" service\" (work it off)");
        }
        if (jail) {
            sb.append(" or \"").append(n).append(" jail\" (serve it as time)");
        }
        p.sendSystemMessage(Msg.of(Msg.hint(sb.append(".").toString())));
    }
}
