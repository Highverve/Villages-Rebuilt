package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

/**
 * Plans: the village's notices for work on the village itself. Taking one from the Elder gives a tool with a set
 * number of uses (a Palisade Framer, a Pathway Spade, a Deconstruction Marker, a Builder for its lights) or, for a
 * building, a stake for where it goes (and a Village Hammer to help raise it). A tool used up, or the building finished,
 * fills the notice: +1 standing. Plans need the village's notice standing; a player holds two at most, of different
 * kinds. A Plans tool works for whoever took it, and not while the village thinks badly of them.
 */
final class PlanNotices {
    private PlanNotices() {
    }

    static final String KIND = "plan";
    /** On a Plans tool: its notice, and who took it. */
    static final String TAG = "vr_plan", WHO = "vr_plan_by";
    /** Untaken Plans on the board at most. */
    private static final int MAX_POSTED = 3;
    static final int MAX_HELD = 2;

    static String label(String plan) {
        return switch (plan) {
            case "building" -> "Help raise a new building";
            case "palisade" -> "Palisade work";
            case "path" -> "Path work";
            case "light" -> "Put up lights";
            default -> "Clear obstacles";
        };
    }

    static String reply(String plan) {
        return switch (plan) {
            case "building" -> "New Building {}";
            case "palisade" -> "Palisade Work {}";
            case "path" -> "Path Work {}";
            case "light" -> "Lights {}";
            default -> "Clear Obstacles {}";
        };
    }

    static String icon(String plan) {
        return switch (plan) {
            case "building" -> "villages_rebuilt:builders_stake";
            case "palisade" -> "villages_rebuilt:palisade_tool";
            case "path" -> "villages_rebuilt:pathway_tool";
            case "light" -> "minecraft:lantern";
            default -> "villages_rebuilt:deconstruction_tool";
        };
    }

    /** "12 columns to mark or take down". */
    static String work(Notices.Notice n) {
        return switch (n.plan) {
            case "building" -> "Set the stake, then help build it";
            case "palisade" -> n.count + " palisade columns to mark or take down";
            case "path" -> n.count + " path blocks to mark or take up";
            case "light" -> n.count + " lights to mark";
            default -> n.count + " blocks to mark for taking down";
        };
    }

    // ---------------------------------------------------------------- posting

    /** The kinds that make sense here today. */
    private static List<String> kinds(ServerLevel level, BlockPos main) {
        LifeSettings s = LifeSettings.get();
        List<String> out = new ArrayList<>();
        if (Builds.wantsBuilding(level, main)) {
            out.add("building");
        }
        if (s.palisades) {
            out.add("palisade");
        }
        if (s.pathways) {
            out.add("path");
        }
        if (s.villageLights && Lights.made(level, main)) {
            out.add("light");
        }
        out.add("obstacle");
        return out;
    }

    /** The morning's Plans (from Notices.refresh): one of a kind at a time, a few untaken at most. */
    static void post(ServerLevel level, BlockPos main, List<Notices.Notice> list, Random r, long day) {
        if (!LifeSettings.get().planNotices) {
            list.removeIf(n -> KIND.equals(n.kind) && n.taken < 0);
            return;
        }
        // a building plan whose stake the village has stopped waiting for, or that was built another way: called off
        String vk = Builds.vkey(level, main);
        list.removeIf(n -> KIND.equals(n.kind) && n.plan.equals("building") && n.taken >= 0 && n.build.isEmpty()
                && !Builds.wishBy(vk, n.taker, level.getGameTime()));
        List<String> kinds = new ArrayList<>(kinds(level, main));
        java.util.Collections.shuffle(kinds, r);
        for (String k : kinds) {
            if (list.stream().filter(n -> KIND.equals(n.kind) && n.taken < 0).count() >= MAX_POSTED) {
                break;
            }
            if (list.stream().anyMatch(n -> KIND.equals(n.kind) && n.plan.equals(k)) || r.nextInt(3) == 0) {
                continue;
            }
            Notices.Notice n = new Notices.Notice();
            n.id = Long.toString(r.nextLong() & 0xffffffffffL, 36);
            n.kind = KIND;
            n.plan = k;
            n.count = switch (k) {
                case "palisade" -> 12 + r.nextInt(13);
                case "path" -> 24 + r.nextInt(25);
                case "light" -> 3 + r.nextInt(3);
                case "obstacle" -> 16 + r.nextInt(17);
                default -> 1;
            };
            n.posted = day;
            n.until = day + Notices.BOARD_DAYS - 1;
            n.home = main.asLong();
            list.add(n);
        }
    }

    // ---------------------------------------------------------------- taking one

    private static List<Notices.Notice> heldBy(String player) {
        List<Notices.Notice> out = new ArrayList<>();
        if (LifeState.data.notices != null) {
            for (List<Notices.Notice> l : LifeState.data.notices.values()) {
                for (Notices.Notice n : l) {
                    if (KIND.equals(n.kind) && n.taken >= 0 && player.equals(n.taker)) {
                        out.add(n);
                    }
                }
            }
        }
        return out;
    }

    /** Why this player can't take it ("" when they can): two in hand already, or one of the kind. */
    static String cantTake(ServerPlayer p, Notices.Notice n) {
        List<Notices.Notice> mine = heldBy(p.getUUID().toString());
        if (mine.stream().anyMatch(m -> m.plan.equals(n.plan))) {
            return "You're already on one of these";
        }
        return mine.size() >= MAX_HELD ? "You have " + MAX_HELD + " Plans in hand already" : "";
    }

    static String take(ServerLevel level, ServerPlayer p, Mob mob, String vk, Notices.Notice n, BlockPos main) {
        if (main == null || !Builds.vkey(level, main).equals(vk) || n.taken >= 0) {
            return "~Someone's already seen to that one.";
        }
        String no = cantTake(p, n);
        if (!no.isEmpty()) {
            return no.startsWith("You're") ? "~You're already on one of those. Finish it first."
                    : "~You've enough of the village's work in hand. Finish one first.";
        }
        String uuid = p.getUUID().toString();
        String line;
        if (n.plan.equals("building")) {
            String why = Builds.planBuilding(level, main, p);
            if (why != null) {
                Notices.of(level, main).remove(n);
                LifeState.save();
                return why;
            }
            line = "~Here's the stake. Set it where the new building should go, and lend the builders a hand.";
        } else {
            ItemStack tool = tool(level, main, vk, n, uuid);
            if (tool.isEmpty()) {
                Notices.of(level, main).remove(n);
                LifeState.save();
                return "~On second thought, that can wait.";
            }
            Notices.give(p, tool);
            line = switch (n.plan) {
                case "palisade" -> "~The palisade needs seeing to. Mark where it should stand, or what should come down.";
                case "path" -> "~Mark out paths where folk walk, or take up the ones that go nowhere.";
                case "light" -> "~Somewhere dark wants a light. Mark where they should go.";
                default -> "~Trees, boulders, clutter. Mark what's in the way, and the builders will clear it.";
            };
        }
        n.taken = Notices.today(level);
        n.taker = uuid;
        n.until = Long.MAX_VALUE / 4; // no days to run out: dropped from the Ledger when it's lost
        LifeState.save();
        return line;
    }

    private static ItemStack tool(ServerLevel level, BlockPos main, String vk, Notices.Notice n, String uuid) {
        ItemStack s = switch (n.plan) {
            case "palisade" -> Palisades.tool(level, "palisade", false, vk);
            case "path" -> Paths.tool(level, false, vk);
            case "obstacle" -> Works.tool(level, false, vk);
            case "light" -> Auxiliary.lightBuilder(level, main);
            default -> ItemStack.EMPTY;
        };
        if (s.isEmpty()) {
            return s;
        }
        s.set(DataComponents.MAX_DAMAGE, Math.max(1, n.count));
        s.set(DataComponents.DAMAGE, 0);
        String name = n.plan.equals("light") ? Lights.NAME + " Builder" : s.getHoverName().getString().replaceFirst(" · .*", "");
        s.set(DataComponents.CUSTOM_NAME, Component.literal(name + " (Plans)")
                .setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        ItemLore lore = s.get(DataComponents.LORE);
        List<Component> lines = new ArrayList<>(lore == null ? List.of() : lore.lines());
        lines.removeIf(c -> c.getString().startsWith("Each block marked") || c.getString().startsWith("Never wears"));
        lines.add(Component.literal("For " + Standing.placeName(level, main) + "'s Plans: " + n.count
                + (n.plan.equals("light") ? " lights." : " uses.")).withStyle(ChatFormatting.DARK_GRAY));
        s.set(DataComponents.LORE, new ItemLore(lines));
        Works.setTag(s, t -> {
            t.putString(TAG, n.id);
            t.putString(WHO, uuid);
            t.putString("vk", vk);
        });
        return s;
    }

    // ---------------------------------------------------------------- using one

    static boolean isPlan(ItemStack s) {
        return Works.tag(s).contains(TAG);
    }

    /** Why this player can't use this Plans tool here (null when they can, or it's not one). */
    static String refuse(ServerLevel level, ServerPlayer p, ItemStack held) {
        var t = Works.tag(held);
        if (!t.contains(TAG)) {
            return null;
        }
        if (!p.getUUID().toString().equals(t.getString(WHO))) {
            return "This was given to someone else for the village's Plans.";
        }
        Object[] f = Notices.find(t.getString(TAG));
        if (f == null) {
            return "Those Plans were called off.";
        }
        Notices.Notice n = (Notices.Notice) f[1];
        BlockPos main = BlockPos.of(n.home);
        if (!p.isCreative() && Crimes.villageRegard(level, main, p) < 0) {
            return "The village won't have you working on its Plans just now.";
        }
        return null;
    }

    /** A Plans tool worn out: its notice is filled. */
    static void usedUp(ServerLevel level, ServerPlayer p, ItemStack held) {
        var t = Works.tag(held);
        if (t.contains(TAG)) {
            done(level, p, t.getString(TAG));
        }
    }

    private static void done(ServerLevel level, ServerPlayer p, String id) {
        Object[] f = Notices.find(id);
        if (f == null) {
            return;
        }
        Notices.Notice n = (Notices.Notice) f[1];
        BlockPos main = BlockPos.of(n.home);
        LifeState.data.notices.get((String) f[0]).remove(n);
        Standing.add(level, main, UUID.fromString(n.taker), 1.0);
        LifeState.save();
        if (p != null) {
            Works.say(p, "Plans done for [[" + Standing.placeName(level, main) + "]]: " + label(n.plan).toLowerCase()
                    + " (standing +1).", ChatFormatting.GOLD);
        }
    }

    /** The building plan's stake was set: its building is on record, and the taker gets a hammer to help. */
    static void staked(ServerLevel level, ServerPlayer p, Builds.Build b) {
        for (Notices.Notice n : heldBy(p.getUUID().toString())) {
            if (n.plan.equals("building") && n.build.isEmpty()) {
                n.build = b.id;
                ItemStack h = Works.hammer();
                h.set(DataComponents.MAX_DAMAGE, Math.max(30, b.total * 3));
                h.set(DataComponents.DAMAGE, 0);
                Notices.give(p, h);
                Works.say(p, "Here's a [[Village Hammer]] to help raise it.", ChatFormatting.GOLD);
                LifeState.save();
                return;
            }
        }
    }

    /** A building finished: the building plan behind it, if any, is filled. */
    static void built(ServerLevel level, Builds.Build b) {
        if (LifeState.data.notices == null) {
            return;
        }
        for (List<Notices.Notice> l : LifeState.data.notices.values()) {
            for (Notices.Notice n : l) {
                if (KIND.equals(n.kind) && b.id.equals(n.build)) {
                    ServerPlayer p = level.getServer().getPlayerList().getPlayer(UUID.fromString(n.taker));
                    done(level, p, n.id);
                    return;
                }
            }
        }
    }

    /** The Ledger's Drop: the player gives up a Plan they took (the tool lost, say). */
    static void drop(ServerPlayer p, String id) {
        Object[] f = Notices.find(id);
        if (f == null) {
            return;
        }
        Notices.Notice n = (Notices.Notice) f[1];
        if (!KIND.equals(n.kind) || !p.getUUID().toString().equals(n.taker)) {
            return;
        }
        LifeState.data.notices.get((String) f[0]).remove(n);
        if (n.plan.equals("building") && n.build.isEmpty()) {
            Builds.dropWish((String) f[0], n.taker);
        }
        LifeState.save();
        Works.say(p, "You've given up those Plans.", ChatFormatting.GRAY);
    }
}
