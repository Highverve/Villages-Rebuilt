package io.github.highverve.villagesrebuilt;

import io.github.highverve.villagesrebuilt.ui.Net;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The Tribute page. Anyone may donate emeralds to the treasury, which warms every villager to them (the elder twice
 * as much), up to a daily limit. The Elder may take tribute from the treasury, giving a reason: one that fits the
 * moment (defense while a threat lasts, rebuilding while there's damage to mend) costs nothing, a personal one costs
 * regard with everyone, and so does taking more than the treasury can spare in a week.
 */
final class Tribute {
    private Tribute() {
    }

    static final int FIXED = 2;
    private static final int[] STEPS = {1, 5, 10, 20, 50, 100};
    /** How much each player has chosen (an index into STEPS). */
    private static final Map<UUID, Integer> AMOUNT = new HashMap<>();

    private record Reason(String id, String text, String icon) {
    }

    private static final List<Reason> REASONS = List.of(new Reason("defense", "For the village's defense", "minecraft:iron_sword"),
            new Reason("rebuild", "To rebuild what's been damaged", "minecraft:bricks"), new Reason("keep", "For the Elder's keep", "minecraft:golden_helmet"));

    static int amount(ServerPlayer p) {
        return STEPS[AMOUNT.getOrDefault(p.getUUID(), 1)];
    }

    /** Does the reason fit the moment (no regard lost for it)? */
    private static boolean fits(ServerLevel level, BlockPos bell, String id) {
        return switch (id) {
            case "defense" -> Threats.active(level, bell);
            case "rebuild" -> Repairs.pending(level, bell) > 0;
            default -> false;
        };
    }

    /** Taken in tribute over the last seven days. */
    private static long lastWeek(ServerLevel level, BlockPos bell) {
        Treasury.Book b = Treasury.book(level, bell);
        long day = level.getDayTime() / 24000L, n = 0;
        b.tributes.removeIf(t -> t[0] <= day - 7);
        for (long[] t : b.tributes) {
            n += t[1];
        }
        return n;
    }

    /** What the treasury can spare in a week without anyone minding. */
    private static long allowance(ServerLevel level, BlockPos bell) {
        return Math.max(16, Treasury.balance(level, bell) / 4);
    }

    /** Regard lost with each villager for taking n for this reason. */
    private static int cost(ServerLevel level, BlockPos bell, String id, int n) {
        int c = fits(level, bell, id) ? 0 : (n + 4) / 5;
        long over = lastWeek(level, bell) + n - allowance(level, bell);
        if (over > 0) {
            c += (int) ((Math.min(over, n) + 4) / 5);
        }
        return c;
    }

    private static int donatedToday(ServerLevel level, BlockPos bell, ServerPlayer p) {
        Treasury.Book b = Treasury.book(level, bell);
        long[] d = b.donated.get(p.getUUID().toString());
        return d != null && d[0] == level.getDayTime() / 24000L ? (int) d[1] : 0;
    }

    static List<Net.Row> rows(ServerLevel level, BlockPos bell, ServerPlayer p) {
        LifeSettings cfg = LifeSettings.get();
        int n = amount(p);
        boolean elder = Rank.atLeast(level, bell, p, Rank.ELDER);
        List<Net.Row> out = new ArrayList<>();
        out.add(new Net.Row(Net.CENTER, Treasury.balance(level, bell) + " in the treasury", List.of("minecraft:emerald"),
                "", ""));
        out.add(new Net.Row(Net.CENTER, "Amount: " + n + (n == 1 ? " emerald" : " emeralds"), List.of(), "", ""));
        int left = Math.max(0, cfg.donationRegardTimes - donatedToday(level, bell, p));
        out.add(new Net.Row("Donate " + n + (n == 1 ? " emerald" : " emeralds"), left == 0
                ? "No more regard can be earned today"
                : "Warms the Elder, Advisor and titled villagers to you · " + left + " more today will count"
                        + (p.getAbilities().instabuild ? " · free in creative" : ""), List.of("minecraft:emerald"),
                "Donate", "tri:donate"));
        out.add(Net.divider("Tribute"));
        long week = lastWeek(level, bell), spare = allowance(level, bell);
        for (Reason r : REASONS) {
            String sub = "";
            if (elder) {
                int c = cost(level, bell, r.id(), n);
                sub = (fits(level, bell, r.id()) ? "Fits the moment" : "A personal reason") + " · "
                        + (c == 0 ? "no regard lost" : "costs " + c + " regard with everyone");
            }
            out.add(new Net.Row(r.text(), sub, List.of(r.icon()), "Take " + n, elder ? "tri:take:" + r.id()
                    : Roles.need("Elder")));
        }
        out.add(new Net.Row("This week: " + week + " taken", "The treasury can spare " + spare + " a week before it's felt"));
        return out;
    }

    static List<Net.Row> buttons() {
        return List.of(new Net.Row("Less", "", List.of(), "", "tri:less"), new Net.Row("More", "", List.of(), "", "tri:more"));
    }

    /** True to show the page again. */
    static boolean action(ServerLevel level, BlockPos bell, ServerPlayer p, String action) {
        int i = AMOUNT.getOrDefault(p.getUUID(), 1);
        if (action.equals("tri:less") || action.equals("tri:more")) {
            AMOUNT.put(p.getUUID(), Math.max(0, Math.min(STEPS.length - 1, i + (action.equals("tri:more") ? 1 : -1))));
            return true;
        }
        int n = STEPS[i];
        if (action.equals("tri:donate")) {
            return donate(level, bell, p, n);
        }
        if (action.startsWith("tri:take:")) {
            return take(level, bell, p, action.substring(9), n);
        }
        return false;
    }

    private static boolean donate(ServerLevel level, BlockPos bell, ServerPlayer p, int n) {
        var inv = p.getInventory();
        boolean free = p.getAbilities().instabuild; // creative: the emeralds come from nowhere
        if (!free && inv.countItem(Items.EMERALD) < n) {
            Works.say(p, "You haven't " + n + " emeralds to give.", ChatFormatting.RED);
            return false;
        }
        int left = free ? 0 : n;
        for (int s = 0; s < inv.getContainerSize() && left > 0; s++) {
            ItemStack st = inv.getItem(s);
            if (st.is(Items.EMERALD) && st.getComponentsPatch().isEmpty()) {
                int k = Math.min(left, st.getCount());
                st.shrink(k);
                left -= k;
            }
        }
        LifeSettings cfg = LifeSettings.get();
        // donations counted today (not emeralds): the first few each win +1 with those who answer for the treasury
        int before = donatedToday(level, bell, p);
        int counts = before < cfg.donationRegardTimes ? 1 : 0;
        Treasury.Book b = Treasury.book(level, bell);
        long day = level.getDayTime() / 24000L;
        b.donated.put(p.getUUID().toString(), new long[] {day, before + 1});
        Treasury.add(level, bell, n, "donated by " + p.getName().getString(), false);
        if (counts > 0) {
            Mob elder = Elder.elder(level, bell);
            for (Villager v : Laws.folk(level, bell)) {
                if (Roles.weight(level, bell, v, elder) > 1.0) { // the elder, the Advisor, a title holder
                    Regard.adjust(v, p, 1);
                }
            }
        }
        p.playNotifySound(SoundEvents.EXPERIENCE_ORB_PICKUP, net.minecraft.sounds.SoundSource.PLAYERS, 0.6f, 1.2f);
        Works.say(p, "You gave " + Msg.g(n + (n == 1 ? " emerald" : " emeralds")) + " to " + Msg.g(Standing.placeName(level, bell))
                + (counts > 0 ? ". The village's leaders are grateful." : "."), ChatFormatting.GOLD);
        return true;
    }

    private static boolean take(ServerLevel level, BlockPos bell, ServerPlayer p, String id, int n) {
        if (!Rank.atLeast(level, bell, p, Rank.ELDER)) {
            Works.say(p, "Only the Elder takes tribute.", ChatFormatting.RED);
            return false;
        }
        Reason r = REASONS.stream().filter(x -> x.id().equals(id)).findFirst().orElse(null);
        if (r == null) {
            return false;
        }
        if (Treasury.balance(level, bell) < n) {
            Works.say(p, "The treasury has only " + Treasury.balance(level, bell) + " emeralds.", ChatFormatting.RED);
            return false;
        }
        int c = cost(level, bell, id, n);
        Treasury.take(level, bell, n, "taken in tribute by " + p.getName().getString() + " ("
                + r.text().toLowerCase(java.util.Locale.ROOT) + ")");
        Treasury.book(level, bell).tributes.add(new long[] {level.getDayTime() / 24000L, n});
        LifeState.save();
        for (int left = n; left > 0; left -= 64) {
            ItemStack s = new ItemStack(Items.EMERALD, Math.min(64, left));
            if (!p.getInventory().add(s)) {
                p.drop(s, false);
            }
        }
        if (c > 0) {
            for (Villager v : Laws.folk(level, bell)) {
                Regard.adjust(v, p, -c);
            }
        }
        Works.say(p, "You took " + Msg.g(n) + " in tribute." + (c > 0 ? " !!The villagers won't soon forget it.!!" : ""),
                ChatFormatting.GOLD);
        return true;
    }
}
