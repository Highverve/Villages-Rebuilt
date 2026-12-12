package io.github.highverve.villagesrebuilt;

import java.util.List;
import java.util.Random;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.WrittenBookContent;

/**
 * A Warning notice: a sealed letter from one Elder to another, of trouble on the way (vague on when, and only words:
 * nothing comes of it). Carried by hand, so there's nothing in it to take: half a supply run's pay.
 */
final class Warnings {
    private Warnings() {
    }

    private static final String[][] TOPICS = {
            {"Rise in Undead", "Our watch has counted more of the dead walking each night, and they drift your way. Before the next "
                    + "full moon, perhaps sooner, keep your doors barred after dark."},
            {"Illager Raid", "Travellers tell of illagers gathering in the woods beyond the hills. We cannot say when they will "
                    + "march, only that it may be soon. See to your bell and your walls."},
            {"Wolves in the Hills", "A pack has come down from the high ground and taken sheep from our pens. They were last seen "
                    + "heading your way. Keep your flocks close in the coming weeks."},
            {"Bandits on the Road", "Strangers have been stopping carts on the road between our villages. Send no one alone for a "
                    + "while, and none at night."},
            {"Sickness in the Fields", "Blight has struck some of our wheat, and we do not know how it spreads. Watch your fields "
                    + "this season, and burn whatever turns grey."},
            {"Strange Lights", "Lights have been seen moving over the hills after dark, and the animals will not settle. We do not "
                    + "know what they mean. Keep watch, and send word of what you see."}};

    static String pick(Random r) {
        return TOPICS[r.nextInt(TOPICS.length)][0];
    }

    private static String body(String topic) {
        for (String[] t : TOPICS) {
            if (t[0].equals(topic)) {
                return t[1];
            }
        }
        return TOPICS[0][1];
    }

    private static BlockPos bellOf(ServerLevel level, Mob mob) {
        BlockPos b = Crimes.bell(level, mob.blockPosition(), 96);
        return b == null ? null : Crimes.main(level, b);
    }

    static String take(ServerLevel level, ServerPlayer p, Mob mob, String vk, Notices.Notice n) {
        BlockPos main = bellOf(level, mob);
        if (main == null || !Builds.vkey(level, main).equals(vk) || n.taken >= 0) {
            return "~Someone's already gone with that one.";
        }
        String from = Standing.placeName(level, main);
        // the sign-off on a page of its own: a long warning fills the first
        String text = "To the Elder of " + n.targetName + ",\n\n" + body(n.warning);
        String sign = "With care,\nthe Elder of " + from;
        String title = n.warning;
        if (title.length() > 32) {
            title = title.substring(0, 32);
        }
        ItemStack book = new ItemStack(Items.WRITTEN_BOOK);
        book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(title), "The Elder of " + from, 0,
                List.of(Filterable.passThrough(Component.literal(text)), Filterable.passThrough(Component.literal(sign))), true));
        book.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("For " + n.targetName).withStyle(st -> st.withItalic(false).withColor(ChatFormatting.GOLD)),
                Component.literal(Notices.way(n) + " of " + from).withStyle(st -> st.withItalic(false).withColor(ChatFormatting.GRAY)))));
        CompoundTag t = new CompoundTag();
        t.putString("id", n.id);
        t.putString("to", n.targetName);
        t.putString("from", from);
        CompoundTag root = new CompoundTag();
        root.put(Notices.TAG, t);
        book.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
        long day = level.getDayTime() / 24000L;
        n.taken = day;
        n.until = day + n.days;
        n.taker = p.getUUID().toString();
        Notices.give(p, book);
        LifeState.save();
        return "~Take this to the Elder of " + n.targetName + ", " + n.dir + " of here, within " + n.days + " days. They need to hear it.";
    }

    static String handOver(ServerLevel level, ServerPlayer p, Mob mob, String vk, Notices.Notice n) {
        BlockPos main = bellOf(level, mob);
        if (main == null || !Notices.isTarget(level, mob, n)) {
            return "~That's not meant for us.";
        }
        var inv = p.getInventory();
        boolean had = false;
        for (int k = 0; k < inv.getContainerSize(); k++) {
            ItemStack s = inv.getItem(k);
            if (s.is(Items.WRITTEN_BOOK) && Notices.noticeOf(s) == n) {
                inv.setItem(k, ItemStack.EMPTY);
                had = true;
                break;
            }
        }
        if (!had) {
            return "~You haven't got it on you.";
        }
        Notices.drop(vk, n);
        Notices.carried(vk, p, "a sealed message (a warning of " + n.warning.toLowerCase(java.util.Locale.ROOT) + ") to "
                + n.targetName, "their Elder took it seriously and thanked them");
        BlockPos home = BlockPos.of(n.home);
        long paid = Treasury.take(level, home, n.pay, "a warning carried to " + n.targetName);
        Notices.pay(p, (int) paid);
        for (Mob m : Crimes.folk(level, main)) {
            Regard.adjust(m, p, 1);
        }
        Notices.owed(vk, home, p, n.regard, 0, "");
        LifeState.save();
        return "~A warning from " + Standing.placeName(level, home) + "? ...We'll keep watch. Thank you for bringing it all this way.";
    }
}
