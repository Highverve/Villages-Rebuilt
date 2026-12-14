package io.github.highverve.villagesrebuilt;

import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The Elder's wares, sold from the talk box (Affairs, then Wares): the village's tools, which need standing
 * ({@code toolStanding}), and copies of its seal. The Elder's trade screen no longer sells any of these (nor the
 * stakes or the charter, which have their own replies under Affairs).
 */
final class Wares {
    private Wares() {
    }

    private record Ware(String id, String name, int price, boolean tool) {
    }

    private static List<Ware> wares(ServerLevel level, BlockPos bell) {
        LifeSettings s = LifeSettings.get();
        List<Ware> out = new java.util.ArrayList<>();
        if (s.palisades) {
            out.add(new Ware("framer", "Palisade Framer", Math.max(1, s.palisadeToolPrice), true));
        }
        if (s.pathways) {
            out.add(new Ware("spade", "Pathway Spade", Math.max(1, s.pathToolPrice), true));
        }
        out.add(new Ware("marker", "Deconstruction Marker", Math.max(1, s.deconToolPrice), true));
        out.add(new Ware("hammer", "Village Hammer", Math.max(1, s.hammerPrice), true));
        if (s.sealBanners && bell != null) {
            out.add(new Ware("seal", "Village Seal", Math.max(1, s.sealPrice), false));
        }
        return out;
    }

    private static ItemStack make(ServerLevel level, BlockPos bell, String id) {
        return switch (id) {
            case "framer" -> Palisades.tool(level, "palisade", false, null);
            case "spade" -> Paths.tool(level, false, null);
            case "marker" -> Works.tool(level, false, null);
            case "hammer" -> Works.hammer();
            case "seal" -> Seals.stack(level, bell);
            default -> ItemStack.EMPTY;
        };
    }

    /** Is there anything to sell here? */
    static boolean any(ServerLevel level, BlockPos bell) {
        return bell != null && !wares(level, bell).isEmpty();
    }

    /** Why this player can't buy it ("" when they can). */
    private static String why(ServerLevel level, BlockPos bell, ServerPlayer p, Ware w) {
        if (w.tool() && !p.isCreative()) {
            int standing = Crimes.villageRegard(level, bell, p), need = LifeSettings.get().toolStanding;
            if (standing < need) {
                return "Needs Standing " + need + " here (you have " + standing + ")";
            }
        }
        int have = p.getInventory().countItem(Items.EMERALD);
        return have >= w.price() || p.getAbilities().instabuild ? "" : "You have " + have + " of " + w.price() + " emeralds";
    }

    /** The Wares page's replies: one per ware, greyed with the reason when it can't be bought. */
    static String page(ServerLevel level, BlockPos bell, ServerPlayer p, List<String[]> replies) {
        if (bell == null) {
            return "~I've nothing to sell out here.";
        }
        for (Ware w : wares(level, bell)) {
            replies.add(new String[] {"ware:" + w.id(), w.name() + " {}", why(level, bell, p, w),
                    "minecraft:emerald" + (w.price() > 1 ? "*" + w.price() : "")});
        }
        return "~The village's tools, and its seal. What'll it be?";
    }

    /** Buys one: the emeralds go to the treasury. The Elder's line after it. */
    static String buy(ServerLevel level, BlockPos bell, Mob elder, ServerPlayer p, String id) {
        if (bell == null) {
            return "~Another time.";
        }
        Ware w = null;
        for (Ware x : wares(level, bell)) {
            if (x.id().equals(id)) {
                w = x;
            }
        }
        if (w == null) {
            return "~I've none of those left to sell.";
        }
        String why = why(level, bell, p, w);
        if (!why.isEmpty()) {
            return w.tool() && why.startsWith("Needs") ? "~Our tools go to folk the village knows well. In time, perhaps."
                    : "~That's " + w.price() + " emeralds.";
        }
        if (!p.getAbilities().instabuild) {
            var inv = p.getInventory();
            int left = w.price();
            for (int i = 0; i < inv.getContainerSize() && left > 0; i++) {
                ItemStack s = inv.getItem(i);
                if (s.is(Items.EMERALD)) {
                    int k = Math.min(left, s.getCount());
                    s.shrink(k);
                    left -= k;
                }
            }
            Treasury.add(level, bell, w.price(), "from the sale of a " + w.name(), false);
        }
        ItemStack got = make(level, bell, id);
        if (!p.getInventory().add(got)) {
            p.drop(got, false);
        }
        if (elder instanceof Villager v) {
            v.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
        }
        return "~There you are. Use it well.";
    }

    /** The trade screen's old sales come off: the tools, stakes, seal and charter are sold from the talk box now. */
    static void strip(Villager v) {
        v.getOffers().removeIf(o -> {
            ItemStack r = o.getResult();
            return Works.isTool(r) || Works.isHammer(r) || Palisades.isTool(r) || Paths.isTool(r) || Seals.isSeal(r)
                    || Builds.isStake(r) || Settlements.isCharter(r);
        });
    }
}
