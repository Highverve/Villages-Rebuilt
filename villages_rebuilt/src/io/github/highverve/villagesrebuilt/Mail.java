package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;

/**
 * A Mail notice: a Delivery Chest of 3-7 letters for folk in this village, collected from the Elder and handed to each
 * one by hand. 1 emerald a letter, and the one who gets it thinks a little better of you. A love letter can bring two
 * villagers together.
 */
final class Mail {
    private Mail() {
    }

    // a letter: recipient uuid | kind | from (text) | sender uuid (or "") | done 0/1 | recipient's name
    private static final int TO = 0, KIND = 1, FROM = 2, SENDER = 3, DONE = 4, NAME = 5;
    private static final String COURTED = "villages_rebuilt:courted:";

    private static String[] parts(String l) {
        return l.split("\\|", -1);
    }

    static int open(Notices.Notice n) {
        int k = 0;
        for (String l : n.letters) {
            if (!"1".equals(parts(l)[DONE])) {
                k++;
            }
        }
        return k;
    }

    private static String name(Mob m) {
        return m.getName().getString();
    }

    /** A morning's mail notice for this village, or null when there aren't enough folk to write to. */
    static Notices.Notice post(ServerLevel level, BlockPos main, List<Villager> folk, Random r, long day) {
        List<Villager> adults = new ArrayList<>();
        for (Villager v : folk) {
            if (!v.isBaby() && v.isAlive()) {
                adults.add(v);
            }
        }
        if (adults.size() < 4) {
            return null;
        }
        java.util.Collections.shuffle(adults, r);
        List<String> away = new ArrayList<>();
        try {
            for (Neighbours.Near nb : Neighbours.nearest(level, main, Neighbours.startAt(level, main), 3)) {
                away.add(nb.name());
            }
        } catch (RuntimeException e) {
            // no neighbours known: letters from here only
        }
        String here = Standing.placeName(level, main);
        int k = Math.min(adults.size(), 3 + r.nextInt(5));
        Notices.Notice n = new Notices.Notice();
        n.id = Long.toString(r.nextLong() & 0xffffffffffL, 36);
        n.kind = "mail";
        for (int i = 0; i < k; i++) {
            Villager to = adults.get(i);
            n.letters.add(letter(to, adults, away, here, r));
        }
        n.pay = k;
        n.regard = 1;
        n.days = 2;
        n.posted = day;
        n.until = day + Notices.BOARD_DAYS - 1;
        n.home = main.asLong();
        n.targetName = here;
        return n;
    }

    private static Villager someoneElse(List<Villager> adults, Villager to, Random r) {
        List<Villager> o = new ArrayList<>(adults);
        o.remove(to);
        return o.isEmpty() ? null : o.get(r.nextInt(o.size()));
    }

    private static String letter(Villager to, List<Villager> adults, List<String> away, String here, Random r) {
        String[] kinds = {"love", "friend", "friend", "trade", "family", "thanks", "invite", "overdue"};
        for (int tries = 0; tries < 8; tries++) {
            String kind = kinds[r.nextInt(kinds.length)];
            String from = null, sender = "";
            switch (kind) {
                case "love" -> {
                    UUID pid = Bonds.partnerId(to);
                    Villager by = null;
                    if (pid != null) {
                        by = adults.stream().filter(v -> v.getUUID().equals(pid)).findFirst().orElse(null);
                    } else {
                        List<Villager> c = new ArrayList<>();
                        for (Villager v : adults) {
                            if (v != to && Bonds.partnerId(v) == null && Gender.couple(to, v) && !Family.related(to, v)) {
                                c.add(v);
                            }
                        }
                        by = c.isEmpty() ? null : c.get(r.nextInt(c.size()));
                    }
                    if (by != null) {
                        from = name(by);
                        sender = by.getUUID().toString();
                    }
                }
                case "friend" -> {
                    Villager by = r.nextBoolean() ? someoneElse(adults, to, r) : null;
                    if (by != null) {
                        from = name(by) + " of " + here;
                    } else if (!away.isEmpty()) {
                        from = "a friend in " + away.get(r.nextInt(away.size()));
                    }
                }
                case "trade" -> {
                    if (!away.isEmpty()) {
                        from = "the merchants of " + away.get(r.nextInt(away.size()));
                    }
                }
                case "family" -> {
                    if (!away.isEmpty()) {
                        String[] kin = {"cousin", "aunt", "uncle", "brother", "sister", "grandmother", "grandfather"};
                        from = "your " + kin[r.nextInt(kin.length)] + " in " + away.get(r.nextInt(away.size()));
                    }
                }
                case "thanks", "invite" -> {
                    Villager by = someoneElse(adults, to, r);
                    if (by != null) {
                        from = name(by);
                    }
                }
                case "overdue" -> from = "the Treasury of " + here;
                default -> {
                }
            }
            if (from != null) {
                return to.getUUID() + "|" + kind + "|" + from.replace("|", "") + "|" + sender + "|0|" + name(to).replace("|", "");
            }
        }
        return to.getUUID() + "|overdue|the Treasury of " + here + "||0|" + name(to).replace("|", "");
    }

    private static String title(String kind) {
        return switch (kind) {
            case "love" -> "Love Letter";
            case "friend" -> "Friendship Letter";
            case "trade" -> "Trading Opportunity";
            case "family" -> "Letter from Family";
            case "thanks" -> "Thank-You Note";
            case "invite" -> "Invitation";
            default -> "Overdue Notice";
        };
    }

    private static ItemStack paper(Notices.Notice n, int i) {
        String[] x = parts(n.letters.get(i));
        ItemStack s = new ItemStack(Items.PAPER);
        s.set(DataComponents.CUSTOM_NAME, Component.literal(title(x[KIND])).withStyle(st -> st.withItalic(false)));
        String from = x[KIND].equals("invite") ? "To supper, from " + x[FROM] : "From " + x[FROM];
        s.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("To " + x[NAME]).withStyle(st -> st.withItalic(false).withColor(ChatFormatting.GOLD)),
                Component.literal(from).withStyle(st -> st.withItalic(false).withColor(ChatFormatting.GRAY)))));
        CompoundTag t = new CompoundTag();
        t.putString("id", n.id);
        t.putInt("letter", i);
        CompoundTag root = new CompoundTag();
        root.put(Notices.TAG, t);
        s.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
        return s;
    }

    private static BlockPos bellOf(ServerLevel level, Mob mob) {
        BlockPos b = Crimes.bell(level, mob.blockPosition(), 96);
        return b == null ? null : Crimes.main(level, b);
    }

    /** The Elder hands over the bag of letters (a Delivery Chest of them). */
    static String take(ServerLevel level, ServerPlayer p, Mob mob, String vk, Notices.Notice n) {
        BlockPos main = bellOf(level, mob);
        if (main == null || !Builds.vkey(level, main).equals(vk) || n.taken >= 0) {
            return "~Someone's already out with those letters.";
        }
        List<ItemStack> letters = new ArrayList<>();
        for (int i = 0; i < n.letters.size(); i++) {
            letters.add(paper(n, i));
        }
        long day = level.getDayTime() / 24000L;
        n.taken = day;
        n.until = day + n.days;
        n.taker = p.getUUID().toString();
        ItemStack chest = new ItemStack(ModItems.DELIVERY_CHEST.get());
        chest.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(letters));
        CompoundTag t = new CompoundTag();
        t.putString("id", n.id);
        t.putBoolean("mail", true);
        t.putString("from", n.targetName);
        CompoundTag root = new CompoundTag();
        root.put(Notices.TAG, t);
        chest.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
        Notices.give(p, chest);
        LifeState.save();
        return "~The village's letters: " + letters.size() + " of them, each with a name on it. Hand them over yourself, within "
                + n.days + " days.";
    }

    /** "Letter" in the talk, for whoever has one waiting in the player's pack. */
    static void replies(Mob mob, ServerPlayer p, List<String[]> out) {
        String me = mob.getUUID().toString();
        for (ItemStack s : p.getInventory().items) {
            if (!s.is(Items.PAPER)) {
                continue;
            }
            Notices.Notice n = Notices.noticeOf(s);
            if (n == null || !n.kind.equals("mail")) {
                continue;
            }
            int i = s.get(DataComponents.CUSTOM_DATA).copyTag().getCompound(Notices.TAG).getInt("letter");
            if (i >= 0 && i < n.letters.size()) {
                String[] x = parts(n.letters.get(i));
                if (x[TO].equals(me) && !"1".equals(x[DONE])) {
                    out.add(new String[] {"notice:letter:" + n.id + "/" + i, "Letter {}", "", "minecraft:paper"});
                    return;
                }
            }
        }
    }

    /** A letter handed to the one it's for. */
    static String deliver(ServerLevel level, ServerPlayer p, Mob mob, String vk, Notices.Notice n, int i) {
        if (i < 0 || i >= n.letters.size()) {
            return null;
        }
        String[] x = parts(n.letters.get(i));
        if (!x[TO].equals(mob.getUUID().toString()) || "1".equals(x[DONE])) {
            return "~That's not for me.";
        }
        var inv = p.getInventory();
        boolean had = false;
        for (int k = 0; k < inv.getContainerSize(); k++) {
            ItemStack s = inv.getItem(k);
            if (s.is(Items.PAPER) && Notices.noticeOf(s) == n
                    && s.get(DataComponents.CUSTOM_DATA).copyTag().getCompound(Notices.TAG).getInt("letter") == i) {
                inv.setItem(k, ItemStack.EMPTY);
                had = true;
                break;
            }
        }
        if (!had) {
            return "~You haven't got it on you.";
        }
        x[DONE] = "1";
        n.letters.set(i, String.join("|", x));
        long paid = Treasury.take(level, BlockPos.of(n.home), 1, "a letter delivered");
        Notices.pay(p, (int) paid);
        Regard.adjustPersonal(mob, p, 1);
        String line = switch (x[KIND]) {
            case "love" -> love(level, mob, x);
            case "friend" -> "~A letter from " + x[FROM] + "! How kind of you to bring it.";
            case "trade" -> "~Business from " + x[FROM].replace("the merchants of ", "") + "? I'll look it over. Thank you.";
            case "family" -> "~From " + x[FROM].replace("your ", "my ").replaceAll(" in .*", "") + "! It's been far too long. Thank you.";
            case "thanks" -> "~A thank-you note, from " + x[FROM] + "? Well, now I'm smiling.";
            case "invite" -> "~Supper with " + x[FROM] + "? I'd like that. Thanks for bringing it.";
            default -> "~An overdue notice. Wonderful. ...Not your fault, I suppose. Thank you.";
        };
        if (open(n) == 0) {
            Object[] f = Notices.lookup(n.id);
            if (f != null) {
                Notices.drop((String) f[0], n);
                Notices.carried((String) f[0], p, "this village's letters to their recipients", "every letter got to"
                        + " the one it was for");
            }
            p.sendSystemMessage(Msg.of("All the letters are delivered."));
        }
        LifeState.save();
        return line;
    }

    /**
     * A love letter: from an unpartnered villager to another, each one makes it likelier they pair up (35%, then 70%,
     * then 90%). From a partner, it's just sweet.
     */
    private static String love(ServerLevel level, Mob mob, String[] x) {
        if (x[SENDER].isEmpty() || Bonds.partnerId(mob) != null) {
            return "~From " + x[FROM] + "? ...I'll read this one later. Thank you.";
        }
        Entity e = level.getEntity(UUID.fromString(x[SENDER]));
        if (!(e instanceof Villager by) || !by.isAlive() || Bonds.partnerId(by) != null) {
            return "~From " + x[FROM] + "? ...Oh. Thank you for bringing it.";
        }
        String key = COURTED + x[SENDER];
        int times = mob.getPersistentData().getInt(key) + 1;
        mob.getPersistentData().putInt(key, times);
        double chance = Math.min(0.9, 0.35 * times);
        if (level.random.nextDouble() < chance) {
            Bonds.link(mob, by, "partner");
            mob.getPersistentData().remove(key);
            if (level.random.nextBoolean()) {
                Events.wedding(level, mob, by);
            }
            VillagesRebuilt.LOG.info("[villages_rebuilt] A love letter brought {} and {} together", name(mob), name(by));
            return "~From " + x[FROM] + "... I've hoped for this. I think I'll answer it in person.";
        }
        return "~From " + x[FROM] + "? ...I'll read this one later. Thank you.";
    }
}
