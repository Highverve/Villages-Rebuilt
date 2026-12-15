package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.gossip.GossipType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.AABB;

/**
 * Creative-mode testing tools on the Ledger: set your standing, rank and titles, wipe your criminal record, and nudge
 * one villager's regard. Never shown or accepted outside creative.
 */
final class Testing {
    private Testing() {
    }

    static boolean allowed(ServerPlayer p) {
        return p.isCreative();
    }

    /** The grown villagers whose regard makes up the village's standing (as {@link Crimes#villageRegard}). */
    private static List<net.minecraft.world.entity.Mob> folk(ServerLevel level, BlockPos bell) {
        return Crimes.folk(level, Crimes.main(level, bell));
    }

    static List<Net.Row> rows(ServerLevel level, BlockPos bell, ServerPlayer p) {
        List<Net.Row> out = new ArrayList<>();
        if (!allowed(p)) {
            out.add(new Net.Row(Net.CENTER, "Creative mode only", List.of(), "", ""));
            return out;
        }
        int st = Crimes.villageRegard(level, Crimes.main(level, bell), p);
        out.add(Net.divider("Standing"));
        out.add(new Net.Row("Standing: " + st + " · " + Standing.title(level, bell, p).text(),
                "Your standing with the village itself", List.of(), "+5", "cre:st:5"));
        out.add(new Net.Row("Lower standing", "", List.of(), "-5", "cre:st:-5"));
        out.add(new Net.Row("Reset standing", "Back to 0 here", List.of(), "Reset", "cre:st:z"));
        out.add(new Net.Row("Reset regard", "Every villager's regard for you back to 0 (standing unchanged)", List.of(), "Reset",
                "cre:st:0"));
        int rank = Rank.of(level, bell, p);
        out.add(Net.divider("Rank"));
        for (int r = Rank.STRANGER; r <= Rank.ELDER; r++) {
            LifeSettings cfg = LifeSettings.get();
            String sub = r == Rank.STRANGER ? "Owning a house here still makes you a Resident · standing unchanged"
                    : r == Rank.RESIDENT ? "Normally from owning a house here · standing unchanged"
                    : r == Rank.ADVISOR ? "Standing unchanged; kept while you're in creative"
                    : "Standing unchanged; kept while you're in creative · another player Elder steps down";
            out.add(new Net.Row(Rank.name(r) + (r == rank ? " · current" : ""), sub, List.of(), "Set",
                    r == rank ? "" : "cre:rank:" + r));
        }
        out.add(Net.divider("Titles"));
        for (String[] role : Roles.list()) {
            String holder = Roles.holder(level, bell, role[0]);
            boolean mine = Roles.holds(level, bell, p, role[0]);
            out.add(new Net.Row(role[1], holder == null ? "Nobody holds it" : mine ? "Yours" : "Held by " + holder,
                    List.of(role[2]), mine ? "Give up" : "Take", "cre:role:" + role[0]));
        }
        out.add(Net.divider("Record"));
        if (Hoard.worldVillage(level, Crimes.main(level, bell))) {
            out.add(new Net.Row("Restock the stores", "Empties the Supplies and Expeditions chests and fills them afresh",
                    List.of("minecraft:chest"), "Restock", "cre:restock"));
        }
        boolean lawful = p.getPersistentData().getBoolean(Crimes.LAWFUL_TEST);
        out.add(new Net.Row("Treat me as survival for crimes: " + (lawful ? "On" : "Off"), lawful
                ? "Fines, guards and burglary apply to you in creative" : "Creative players are above the law",
                List.of("minecraft:iron_bars"), lawful ? "Turn off" : "Turn on", "cre:lawful"));
        Object[] rec = Crimes.record(level, bell, p);
        out.add(new Net.Row("Criminal record", rec == null ? "Clean" : String.valueOf(rec[0]), List.of("minecraft:paper"),
                "Clear", "cre:clear"));
        omens(level, bell, out);
        return out;
    }

    /** What omens are coming here (hidden from everyone else), and a button to bring each kind now. */
    private static void omens(ServerLevel level, BlockPos bell, List<Net.Row> out) {
        BlockPos main = Crimes.main(level, bell);
        out.add(Net.divider("Omens"));
        long today = Calendar.day(level);
        List<Omens.Due> next = Omens.upcoming(level, main, 3);
        if (next.isEmpty()) {
            out.add(new Net.Row("None coming soon", Omens.ready(level, main, today) ? "" : "Not in a village's first days,"
                    + " nor a founded village's before its palisade stands", List.of(), "", ""));
        }
        for (Omens.Due d : next) {
            long in = d.day() - today;
            int h = (d.start() / 1000 + 6) % 24, m = d.start() % 1000 * 60 / 1000;
            String when = in == 0 ? "Today" : in == 1 ? "Tomorrow" : "In " + in + " days";
            out.add(new Net.Row(when + " · " + d.kind().name(), String.format("From about %d:%02d, for %d minutes", h, m,
                    d.length() / 1200) + (d.kind().blessing() != null ? " · a blessing" : ""), List.of(), "", ""));
        }
        for (Omens.Kind k : Omens.KINDS) {
            out.add(new Net.Row(k.name(), k.blessing() != null ? "Brings a blessing" : "Only strange", List.of(), "Now",
                    "cre:omen:" + k.id()));
        }
        out.add(new Net.Row("Raid", "Raiders come now, as strong as the village's size", List.of("minecraft:ominous_bottle"),
                "Now", "cre:raidnow"));
    }

    /** A testing action; the page to show again, or -1. */
    static int action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        if (!allowed(p)) {
            p.displayClientMessage(net.minecraft.network.chat.Component.literal("Creative mode only.")
                    .withStyle(ChatFormatting.RED), true);
            return -1;
        }
        String[] a = action.split(":");
        UUID id = p.getUUID();
        switch (a[1]) {
            case "st" -> {
                BlockPos main = Crimes.main(level, bell);
                if (a[2].equals("z")) {
                    Standing.set(level, main, id, 0); // standing (its own number since the split)
                } else if (a[2].equals("0")) {
                    if (folk(level, bell).isEmpty()) {
                        Works.say(p, "Nobody lives near this bell to think better or worse of you.", ChatFormatting.RED);
                        return Ledger.TESTING;
                    }
                    standTo(level, bell, p, 0); // regard
                } else {
                    Standing.set(level, main, id, Standing.get(level, main, p) + Integer.parseInt(a[2]));
                }
                LifeState.save();
                return Ledger.TESTING;
            }
            case "rank" -> {
                int r = Integer.parseInt(a[2]);
                // standing is left alone: in creative the rank check doesn't move a rank set here
                Rank.set(level, bell, p, r);
                return Ledger.TESTING;
            }
            case "role" -> {
                Roles.toggle(level, bell, p, a[2]);
                return Ledger.TESTING;
            }
            case "restock" -> {
                Works.say(p, Hoard.restock(level, bell) ? "The [[stores]] are filled afresh."
                        : "Only a village of the world's own has stores to fill.", ChatFormatting.GOLD);
                return Ledger.TESTING;
            }
            case "lawful" -> {
                boolean on = !p.getPersistentData().getBoolean(Crimes.LAWFUL_TEST);
                p.getPersistentData().putBoolean(Crimes.LAWFUL_TEST, on);
                Works.say(p, on ? "[[Crimes]] now count against you, as in survival." : "You're [[above the law]] again.",
                        ChatFormatting.GOLD);
                return Ledger.TESTING;
            }
            case "clear" -> {
                clearRecord(level, bell, p);
                Works.say(p, "Your [[record]] is wiped clean.", ChatFormatting.GOLD);
                return Ledger.TESTING;
            }
            case "raidnow" -> {
                BlockPos main = Crimes.main(level, bell);
                Omens.startRaid(level, main, p, Math.max(0, Math.min(2,
                        LifeState.data.stages.getOrDefault(Builds.vkey(level, main), 0))) + 1);
                return Ledger.TESTING;
            }
            case "omen" -> {
                Omens.force(level, Crimes.main(level, bell), a[2]);
                return Ledger.TESTING;
            }
            case "reg" -> {
                // cre:reg:<entity id>:+ or :-
                Entity e = level.getEntity(Integer.parseInt(a[2]));
                if (e instanceof Mob m && m.isAlive()) {
                    Regard.set(m, id, Regard.own(m, id) + (a[3].equals("+") ? 5 : -5));
                    LifeState.save();
                }
                return Ledger.VILLAGERS;
            }
            default -> {
                return -1;
            }
        }
    }

    /** Every grown villager near the bell regards the player at {@code target} (so Standing becomes about that). */
    private static void standTo(ServerLevel level, BlockPos bell, ServerPlayer p, int target) {
        UUID id = p.getUUID();
        for (net.minecraft.world.entity.Mob v : folk(level, bell)) {
            int own = Regard.own(v, id);
            int other = Regard.get(v, p) - own; // vanilla reputation's share
            Regard.set(v, id, target - other);
        }
        LifeState.save();
    }

    /** Fines, warnings, killings and banishment everywhere; bad rumors; grudges and bad gossip around here. */
    static void clearRecord(ServerLevel level, BlockPos bell, ServerPlayer p) {
        String tail = "|" + p.getUUID();
        LifeState.data.crimes.keySet().removeIf(k -> k.endsWith(tail));
        if (LifeState.data.loot != null) {
            LifeState.data.loot.keySet().removeIf(k -> k.contains("|" + p.getUUID() + "#"));
        }
        if (LifeState.data.rumors != null) {
            LifeState.data.rumors.removeIf(r -> p.getUUID().toString().equals(r.player) && !r.good);
        }
        for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(bell).inflate(128, 64, 128),
                m -> m.isAlive() && (m instanceof Villager || GuardCompat.isGuard(m)))) {
            Regard.grudge(m, p.getUUID(), false);
            var g = m instanceof Villager v ? v.getGossips() : GuardCompat.gossips(m);
            if (g != null) {
                g.remove(p.getUUID(), GossipType.MAJOR_NEGATIVE);
                g.remove(p.getUUID(), GossipType.MINOR_NEGATIVE);
            }
            if (m.getTarget() == p) {
                m.setTarget(null);
            }
        }
        LifeState.save();
    }
}
