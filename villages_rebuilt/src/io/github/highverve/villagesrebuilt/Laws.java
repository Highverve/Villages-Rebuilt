package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.phys.AABB;

/**
 * A village's laws: the tax on trade (which raises its prices by as much), how heavy fines are, when outdoor work
 * stops (the curfew), and where the guards keep at night. The Elder sets them: a player Elder from the Laws page (a
 * harsher law costs a little regard with everyone), a villager elder now and then by decree, as the village needs.
 */
final class Laws {
    private Laws() {
    }

    static final class Book {
        /** Percent of the emeralds in each trade. */
        int tax = 10;
        /** 0 lenient (half), 1 standard, 2 harsh (double). */
        int fines = 1;
        /** 0 early (4pm), 1 evening (5:30pm), 2 late (6:30pm). */
        int curfew = 1;
        /** 0 the guards roam at night, 1 they keep the watch posts (see Watch). */
        int posture = 0;
        /** The day a player last set the guards' posture: the villager elder leaves it be for three days after. */
        long postureDay = -100;
        /** Villagers' requests for a vote, while a player is Elder: 0 ask me, 1 allow them all, 2 turn them all down. */
        int requests = 0;
        /** Threatening words to villagers and guards: 1 against the law (the default), 0 allowed. */
        int threats = 1;
        /** Robbing the stores with a key: 0 a fine only, 1 the guards seize you and attack (the default), 2 and banish. */
        int burglary = 1;
        /** Harming the village's own animals: 0 allowed, 1 a warning then fines (the default), 2 fines from the first blow. */
        int animals = 1;
        /** The day a villager elder last changed the tax by decree. */
        long decreeDay = -1;
        /**
         * Who may vote (and call a vote): 0 anyone, 1 residents (the default), 2 those holding a title. -1 not settled
         * yet: a village found standing draws it once (mostly residents), a founded one starts with residents. Only a
         * vote changes it.
         */
        int voting = -1;
        /** Outsider Acceptance (see Tolls): -1 as drawn for the village, else 0 open, 1 a toll, 2 closed. */
        int outsiders = -1;
        /** The toll in emeralds, once set (0: as drawn). */
        int toll = 0;
        /** The day a villager elder last changed it by decree. */
        long outsiderDay = -1;
    }

    static final String[] VOTING = {"Unrestricted", "Residents", "Roles"};

    /** Who may vote here (see Book.voting), settled the first time it's asked. */
    static int voting(ServerLevel level, BlockPos bell) {
        Book b = of(level, bell);
        if (b.voting < 0 || b.voting > 2) {
            double r = new java.util.Random().nextDouble();
            b.voting = Settlements.ofBell(level, Crimes.main(level, bell)) != null || r < 0.7 ? 1 : r < 0.85 ? 0 : 2;
            LifeState.save();
        }
        return b.voting;
    }

    /** May this villager or guard vote here? Under the Roles law, only the elder and those holding a title. */
    static boolean mayVote(ServerLevel level, BlockPos bell, Mob m) {
        return voting(level, bell) != 2 || m == Elder.elder(level, bell) || Roles.titleOf(m) != null;
    }

    /** May this player vote here, and call a vote? */
    static boolean mayVote(ServerLevel level, BlockPos bell, net.minecraft.world.entity.player.Player p) {
        return switch (voting(level, bell)) {
            case 0 -> true;
            case 2 -> Rank.atLeast(level, bell, p, Rank.ADVISOR) || Roles.holdsAny(level, bell, p);
            default -> Rank.atLeast(level, bell, p, Rank.RESIDENT);
        };
    }

    /** Who votes here, in a few words: "residents", "anyone", "title-holders". */
    static String voters(ServerLevel level, BlockPos bell) {
        return switch (voting(level, bell)) {
            case 0 -> "anyone";
            case 2 -> "title-holders, Advisors and the Elder";
            default -> "residents";
        };
    }

    static final int[] TAXES = {0, 5, 10, 15, 20};
    private static final String[] FINES = {"Lenient", "Standard", "Harsh"};
    private static final String[] CURFEWS = {"Early", "Evening", "Late"};
    private static final long[] CURFEW_END = {10000, 11500, 12500};
    private static final String[] BURGLARY = {"Fine only", "Seize the thief", "Seize and banish"};
    private static final String[] ANIMALS = {"Allowed", "Warning, then fines", "Fines"};
    static final String[] POSTURES = {"Roam", "Keep the watch posts"};

    static Book of(ServerLevel level, BlockPos bell) {
        return LifeState.data.laws.computeIfAbsent(Builds.vkey(level, Crimes.main(level, bell)), k -> {
            Book b = new Book();
            b.tax = (int) Math.round(LifeSettings.get().treasuryTradeTax * 100);
            return b;
        });
    }

    /** The trade tax here, as a fraction. */
    static double tax(ServerLevel level, BlockPos bell) {
        return of(level, bell).tax / 100.0;
    }

    /** A fine as the law here weighs it. */
    static int fine(ServerLevel level, BlockPos bell, int fine) {
        return switch (of(level, bell).fines) {
            case 0 -> (fine + 1) / 2;
            case 2 -> fine * 2;
            default -> fine;
        };
    }

    /** When outdoor work stops here (unless a threat calls everyone in sooner). */
    static long curfewEnd(ServerLevel level, BlockPos bell) {
        return CURFEW_END[Math.max(0, Math.min(2, of(level, bell).curfew))];
    }

    static String clock(long t) {
        long h = (t / 1000 + 6) % 24, m = (t % 1000) * 60 / 1000;
        return (h % 12 == 0 ? 12 : h % 12) + (m == 0 ? "" : ":" + (m < 10 ? "0" : "") + m) + (h < 12 ? "am" : "pm");
    }

    /** The tax shows in the prices: a trade costs that much more. */
    static void priceUp(ServerLevel level, Villager v) {
        BlockPos bell = Crimes.bell(level, v.blockPosition(), 96);
        if (bell == null || !LifeSettings.get().treasury) {
            return;
        }
        int pct = of(level, bell).tax;
        if (pct <= 0) {
            return;
        }
        for (MerchantOffer o : v.getOffers()) {
            int up = Math.round(o.getBaseCostA().getCount() * pct / 100f);
            if (up > 0) {
                o.addToSpecialPriceDiff(up);
            }
        }
    }

    // ---------------------------------------------------------------- page

    static final int FIXED = 1;

    static List<Net.Row> rows(ServerLevel level, BlockPos bell, ServerPlayer p) {
        Book b = of(level, bell);
        boolean elder = Rank.atLeast(level, bell, p, Rank.ELDER);
        boolean treasurer = elder || Roles.holds(level, bell, p, Roles.TREASURER);
        boolean marshal = elder || Roles.holds(level, bell, p, Roles.MARSHAL);
        boolean guardsLaw = marshal || Rank.atLeast(level, bell, p, Rank.ADVISOR);
        String by = Rank.elderPlayer(level, bell) != null ? (elder ? "you" : Rank.elderName(level, bell))
                : Rank.elderName(level, bell) == null ? "the village" : Rank.elderName(level, bell) + ", the elder";
        List<Net.Row> out = new ArrayList<>();
        out.add(new Net.Row("Set by " + by, elder ? "A harsher law costs a little regard with everyone"
                : "Only the Elder changes the laws", List.of("minecraft:writable_book"), "", ""));
        String btn = "Change";
        out.add(new Net.Row("Tax: " + b.tax + "%", b.tax == 0 ? "No tax on trade, and no price rise"
                : "Of the emeralds in each trade, to the treasury · prices " + b.tax + "% higher",
                List.of("minecraft:emerald"), btn, treasurer ? "law:tax" : Roles.need("Treasurer", "Elder")));
        out.add(new Net.Row("Fines: " + FINES[b.fines], b.fines == 0 ? "Fines are halved" : b.fines == 2 ? "Fines are doubled"
                : "Fines as they stand", List.of("minecraft:iron_bars"), btn, elder ? "law:fines" : Roles.need("Elder")));
        out.add(new Net.Row("Curfew: " + CURFEWS[b.curfew], "Outdoor work stops at " + clock(CURFEW_END[b.curfew])
                + " (earlier while a threat keeps everyone in)", List.of("minecraft:clock"), btn, marshal ? "law:curfew" : Roles.need("Marshal", "Elder")));
        out.add(new Net.Row("Guards at night: " + POSTURES[b.posture], b.posture == 0 ? "Guards keep watch as they see fit"
                : "Guards keep the watch posts from dusk to dawn (see Night Watch, under Allies)", List.of("minecraft:shield"), btn,
                guardsLaw ? "law:posture" : Roles.need("Marshal", "Advisor", "Elder")));
        int vt = voting(level, bell);
        out.add(new Net.Row("Voting: " + VOTING[vt], (vt == 0 ? "Anyone at the bell may vote and call a vote"
                : vt == 1 ? "Residents may vote and call a vote" : "Only title-holders, Advisors and the Elder vote")
                + " · only a vote changes this", List.of("minecraft:name_tag"), "Propose",
                mayVote(level, bell, p) ? "goto:" + Ledger.PROPOSE : Net.TIP + "Only those who may vote can call one"));
        String[] req = {"Ask me", "Allow them all", "Turn them all down"};
        out.add(new Net.Row("Vote requests: " + req[Math.max(0, Math.min(2, b.requests))],
                b.requests == 0 ? "A villager wanting a vote asks the Elder in person, the evening before"
                        : b.requests == 1 ? "Villagers' votes go ahead without asking" : "Villagers can't call votes",
                List.of("minecraft:bell"), btn, elder ? "law:requests" : Roles.need("Elder")));
        out.add(new Net.Row("Threatening words: " + (b.threats == 1 ? "Against the law" : "Allowed"), b.threats == 1
                ? "A warning · a fine with a sword drawn · a blow after a threat is an attack" : "Say what you like",
                List.of("minecraft:iron_sword"), btn, elder ? "law:threats" : Roles.need("Elder")));
        int bg = Math.max(0, Math.min(2, b.burglary));
        out.add(new Net.Row("Burglary: " + BURGLARY[bg], (bg == 0 ? "A fine"
                : bg == 1 ? "A fine, and the guards come for the thief" : "A fine, the guards come for the thief, and a day's banishment")
                + " · the stolen goods are taken back", List.of("villages_rebuilt:treasury_key"), btn,
                elder ? "law:burglary" : Roles.need("Elder")));
        if (LifeSettings.get().outsiderLaw) {
            int ru = Tolls.rule(level, bell);
            out.add(new Net.Row("Outsiders: " + Tolls.describe(level, bell), ru == Tolls.OPEN ? "Anyone may come and go"
                    : ru == Tolls.FEE ? "Outsiders pay a guard on the way in, good for the day · residents and friends (standing "
                            + LifeSettings.get().tollWaiveStanding + ") go free · refusing is a fine"
                    : "No outsiders", List.of("minecraft:oak_fence_gate"), ru == Tolls.CLOSED ? "" : btn,
                    elder ? "law:outsiders" : Roles.need("Elder")));
        }
        int an = Math.max(0, Math.min(2, b.animals));
        out.add(new Net.Row("Animal abuse: " + ANIMALS[an], an == 0 ? "The village's animals have no protection"
                : (an == 1 ? "A warning for the first blow, then a fine" : "A fine for every blow")
                + " · killing one is a bigger fine · it must be seen by a villager or guard",
                List.of("minecraft:lead"), btn, elder ? "law:animals" : Roles.need("Elder")));
        return out;
    }

    /** A law changed from the page (the Elder only); true to show the page again. */
    static boolean action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        boolean elder = Rank.atLeast(level, bell, p, Rank.ELDER);
        boolean ok = elder || action.equals("law:tax") && Roles.holds(level, bell, p, Roles.TREASURER)
                || (action.equals("law:curfew") || action.equals("law:posture")) && Roles.holds(level, bell, p, Roles.MARSHAL)
                || action.equals("law:posture") && Rank.atLeast(level, bell, p, Rank.ADVISOR);
        if (!ok) {
            Works.say(p, "Only the Elder changes that law.", ChatFormatting.RED);
            return false;
        }
        Book b = of(level, bell);
        String what;
        boolean harsher;
        switch (action) {
            case "law:tax" -> {
                int i = 0;
                while (i < TAXES.length && TAXES[i] != b.tax) {
                    i++;
                }
                int next = TAXES[(i + 1) % TAXES.length];
                harsher = next > b.tax;
                b.tax = next;
                what = "set the tax to " + Msg.g(next + "%");
            }
            case "law:fines" -> {
                int next = (b.fines + 1) % 3;
                harsher = next > b.fines;
                b.fines = next;
                what = "made fines " + Msg.g(FINES[next].toLowerCase(java.util.Locale.ROOT));
            }
            case "law:curfew" -> {
                int next = (b.curfew + 1) % 3;
                harsher = next < b.curfew;
                b.curfew = next;
                what = "set the curfew at " + Msg.g(clock(CURFEW_END[next]));
            }
            case "law:requests" -> {
                b.requests = (b.requests + 1) % 3;
                harsher = false;
                what = b.requests == 0 ? "asked to hear villagers' requests for votes"
                        : b.requests == 1 ? "let villagers call votes freely" : "stopped villagers calling votes";
            }
            case "law:threats" -> {
                b.threats = 1 - b.threats;
                harsher = b.threats == 1;
                what = b.threats == 1 ? "outlawed threatening words" : "allowed threatening words";
            }
            case "law:burglary" -> {
                int next = (Math.max(0, Math.min(2, b.burglary)) + 1) % 3;
                harsher = next > b.burglary;
                b.burglary = next;
                what = "set the punishment for burglary to " + Msg.g(BURGLARY[next].toLowerCase(java.util.Locale.ROOT));
            }
            case "law:animals" -> {
                int next = (Math.max(0, Math.min(2, b.animals)) + 1) % 3;
                harsher = next > b.animals;
                b.animals = next;
                what = next == 0 ? "lifted the protection on the village's animals"
                        : "set the law on animal abuse to " + Msg.g(ANIMALS[next].toLowerCase(java.util.Locale.ROOT));
            }
            case "law:outsiders" -> {
                if (Tolls.rule(level, bell) == Tolls.CLOSED) {
                    return false;
                }
                harsher = Tolls.cycle(level, bell, b);
                b.outsiderDay = level.getDayTime() / 24000L;
                what = b.outsiders == Tolls.OPEN ? "opened the village to outsiders, free"
                        : "set a toll of " + Msg.g(b.toll + " emeralds") + " on outsiders";
            }
            case "law:posture" -> {
                b.posture = (b.posture + 1) % 2;
                b.postureDay = level.getDayTime() / 24000L;
                harsher = false;
                what = b.posture == 1 ? "had the guards keep the watch posts at night" : "let the guards roam at night";
            }
            default -> {
                return false;
            }
        }
        LifeState.save();
        Treasury.note(level, bell, p.getName().getString() + " " + Msg.plain(what));
        if (harsher) {
            for (Villager v : folk(level, bell)) {
                Regard.adjust(v, p, -1);
            }
            Works.say(p, "You " + what + ". !!The villagers grumble.!!", ChatFormatting.GOLD);
        } else {
            Works.say(p, "You " + what + ".", ChatFormatting.GOLD);
        }
        return true;
    }

    static List<Villager> folk(ServerLevel level, BlockPos bell) {
        return Membership.folk(level, bell, false); // its own people, not a neighbor village's
    }

    // ---------------------------------------------------------------- tick

    /** Every five seconds: guards keep the watch posts at night where the law says so; a villager elder's decrees. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 100 != 71) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos near = Crimes.bell(level, p.blockPosition(), 64);
            if (near == null) {
                continue;
            }
            BlockPos bell = Crimes.main(level, near);
            if (!seen.add(Builds.vkey(level, bell))) {
                continue;
            }
            Book b = of(level, bell);
            decree(level, bell, b);
            long tod = level.getDayTime() % 24000L;
            boolean night = tod >= 13000 && tod < 23000;
            Watch.guards(level, bell, b.posture == 1 && night);
        }
    }

    /**
     * A villager elder's decrees: the guards keep the watch posts while a threat lasts (and roam again after), and every few
     * days the tax goes up a step when the treasury runs low or down a step when it's well stocked.
     */
    private static void decree(ServerLevel level, BlockPos bell, Book b) {
        if (Rank.elderPlayer(level, bell) != null) {
            return;
        }
        String elder = Rank.elderName(level, bell);
        if (elder == null) {
            return;
        }
        boolean threat = Threats.active(level, bell);
        if (threat != (b.posture == 1) && !Roles.byPlayer(level, bell, Roles.MARSHAL)
                && level.getDayTime() / 24000L - b.postureDay >= 3) {
            b.posture = threat ? 1 : 0;
            LifeState.save();
            Treasury.note(level, bell, elder + " decreed the guards " + (threat ? "keep the watch posts at night, for the threat"
                    : "roam again, the threat over"));
            return;
        }
        if (LifeSettings.get().outsiderLaw) {
            Tolls.decree(level, bell, b, elder);
        }
        long day = level.getDayTime() / 24000L;
        if (Roles.byPlayer(level, bell, Roles.TREASURER) || b.decreeDay >= 0 && day - b.decreeDay < 3) {
            return;
        }
        long coins = Treasury.balance(level, bell);
        int was = b.tax;
        if (coins < 10 && b.tax < 15) {
            b.tax += 5;
        } else if (coins > 150 && b.tax > 5) {
            b.tax -= 5;
        }
        if (b.tax != was || b.decreeDay < 0) {
            b.decreeDay = day;
            LifeState.save();
        }
        if (b.tax != was) {
            Treasury.note(level, bell, elder + " decreed the tax " + (b.tax > was ? "up" : "down") + " to " + b.tax + "%"
                    + (b.tax > was ? ", the treasury running low" : ", the treasury well stocked"));
        }
    }
}
