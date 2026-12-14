package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/**
 * Road surveys (with RoadWeaver): a village with no road to a neighbour posts a notice to survey one. The Elder hands
 * over a Surveyor's Stake; walk to the other village and set it by their bell (right-click), and RoadWeaver charts and
 * builds the road between them. Village-to-village work, so it wants the standing deliveries do. Pays by distance,
 * with standing at home and a little at the other end.
 */
final class Surveys {
    private Surveys() {
    }

    static final String KIND = "road";

    /** A road survey to a neighbour with no road yet, or null (no RoadWeaver, every neighbour joined, none near). */
    static Notices.Notice post(ServerLevel level, BlockPos main, List<Notices.Notice> list, Random r, long day) {
        if (!LifeSettings.get().roadSurveys || !RoadWeaverRoads.roads(level) || list.stream().anyMatch(n -> KIND.equals(n.kind))) {
            return null;
        }
        BlockPos home = RoadWeaverRoads.endpoint(level, main);
        if (home == null) {
            return null; // RoadWeaver doesn't know this village: it couldn't start a road here
        }
        ChunkPos self = Neighbours.startAt(level, main);
        List<Neighbours.Near> near = new ArrayList<>(Neighbours.nearest(level, main, self, 4));
        near.removeIf(nb -> nb.dist() > 1500 || nb.dist() < 96 || Tolls.closed(level, nb.start()));
        java.util.Collections.shuffle(near, r);
        for (Neighbours.Near to : near) {
            BlockPos mid = to.start().getMiddleBlockPosition(main.getY());
            BlockPos there = RoadWeaverRoads.endpoint(level, mid);
            if (there == null || RoadWeaverRoads.connected(level, home, there) || surveyed(level, main, there)) {
                continue;
            }
            Notices.Notice n = new Notices.Notice();
            n.id = Long.toString(r.nextLong() & 0xffffffffffL, 36);
            n.kind = KIND;
            n.targetStart = to.start().toLong();
            n.targetName = to.name();
            n.dist = to.dist();
            n.dir = to.dir();
            n.days = (int) Math.min(5, 2 + to.dist() / 500);
            n.pay = (int) Math.min(24, 8 + to.dist() / 100);
            n.regard = 2;
            n.posted = day;
            n.until = day + Notices.BOARD_DAYS - 1;
            n.home = main.asLong();
            return n;
        }
        return null;
    }

    /** Roads this village has already had surveyed (RoadWeaver may still be building them). */
    private static boolean surveyed(ServerLevel level, BlockPos main, BlockPos there) {
        List<String> done = LifeState.data.surveyed;
        return done != null && done.contains(Builds.vkey(level, main) + ">" + there.getX() + "," + there.getZ());
    }

    static String take(ServerLevel level, ServerPlayer p, Mob mob, String vk, Notices.Notice n, BlockPos main) {
        if (main == null || !Builds.vkey(level, main).equals(vk) || n.taken >= 0) {
            return "~Someone's already out surveying that one.";
        }
        n.taken = Notices.today(level);
        n.until = n.taken + n.days;
        n.taker = p.getUUID().toString();
        String from = Standing.placeName(level, main);
        ItemStack s = new ItemStack(ModItems.SURVEYORS_STAKE.get());
        s.set(DataComponents.CUSTOM_NAME, Component.literal("Surveyor's Stake (" + n.targetName + ")")
                .setStyle(Style.EMPTY.withItalic(false).withColor(ChatFormatting.GOLD)));
        s.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("A road from " + from + " to " + n.targetName + ",").withStyle(ChatFormatting.GRAY),
                Component.literal(Notices.way(n) + ".").withStyle(ChatFormatting.GRAY),
                Component.literal("Right-click by their bell to set it.").withStyle(ChatFormatting.GRAY))));
        CompoundTag t = new CompoundTag();
        t.putString("id", n.id);
        t.putString("to", n.targetName);
        t.putString("from", from);
        CompoundTag root = new CompoundTag();
        root.put(Notices.TAG, t);
        s.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
        Notices.give(p, s);
        LifeState.save();
        return "~We've no road to " + n.targetName + ", " + n.dir + " of here. Walk there, and set this stake by their bell."
                + " The road will follow. " + n.days + " days.";
    }

    /** Right-click with the stake: by the other village's bell, the road is surveyed. */
    static void onUse(PlayerInteractEvent.RightClickItem e) {
        ItemStack held = e.getItemStack();
        if (!held.is(ModItems.SURVEYORS_STAKE.get()) || !(e.getEntity() instanceof ServerPlayer p)
                || !(e.getLevel() instanceof ServerLevel level)) {
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        Notices.Notice n = Notices.noticeOf(held);
        if (n == null || !KIND.equals(n.kind)) {
            Works.say(p, "This survey was called off.", ChatFormatting.GRAY);
            held.shrink(1);
            return;
        }
        if (!p.getUUID().toString().equals(n.taker)) {
            Works.say(p, "This stake was given to someone else.", ChatFormatting.RED);
            return;
        }
        BlockPos near = Crimes.bell(level, p.blockPosition(), 48);
        BlockPos mid = new ChunkPos(n.targetStart).getMiddleBlockPosition(p.getBlockY());
        var st = Neighbours.villageAround(level, p.blockPosition());
        boolean there = near != null && (st != null && st.getChunkPos().toLong() == n.targetStart
                || near.distSqr(new BlockPos(mid.getX(), near.getY(), mid.getZ())) <= 160 * 160);
        if (!there) {
            Works.say(p, "Set it by the bell of " + n.targetName + ": " + Notices.way(n) + ".", ChatFormatting.GRAY);
            return;
        }
        BlockPos homeBell = BlockPos.of(n.home);
        BlockPos from = RoadWeaverRoads.endpoint(level, homeBell), to = RoadWeaverRoads.endpoint(level, mid);
        if (from == null || to == null || !RoadWeaverRoads.connect(level, from, to)) {
            Works.say(p, "The road can't be charted from here just now.", ChatFormatting.RED);
            return;
        }
        Object[] f = Notices.find(n.id);
        String vk = f == null ? Builds.vkey(level, homeBell) : (String) f[0];
        if (f != null) {
            LifeState.data.notices.get(vk).remove(n);
        }
        if (LifeState.data.surveyed == null) {
            LifeState.data.surveyed = new ArrayList<>();
        }
        LifeState.data.surveyed.add(vk + ">" + to.getX() + "," + to.getZ());
        held.shrink(1);
        long paid = Treasury.take(level, homeBell, n.pay, "a road surveyed to " + n.targetName);
        if (paid > 0) {
            Notices.give(p, new ItemStack(Items.EMERALD, (int) paid));
        }
        Standing.add(level, homeBell, p.getUUID(), n.regard);
        Standing.add(level, Crimes.main(level, near), p.getUUID(), 1);
        Notices.carried(vk, p, "a road surveyed to " + n.targetName, "done");
        LifeState.save();
        level.playSound(null, p.blockPosition(), SoundEvents.WOOD_PLACE, SoundSource.PLAYERS, 1f, 0.8f);
        p.sendSystemMessage(Msg.of("The road from " + Msg.g(Standing.placeName(level, homeBell)) + " to " + Msg.g(n.targetName)
                + " is surveyed. RoadWeaver charts it now" + (paid > 0 ? "; you're paid " + Msg.g(paid + " emeralds") : "")
                + " (standing +" + n.regard + " there, +1 here)."));
    }
}
