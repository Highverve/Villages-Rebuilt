package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Now and then a villager needs something ("8 coal to keep the forge going"). They mention it when you talk, and
 * handing it over (sneak + right-click, in one go or bit by bit) earns a few emeralds and their gratitude.
 * One need at a time per villager, it goes stale after two days, and a new one takes a day or two to come up.
 */
final class Requests {
    private static final String KEY = "villages_rebuilt:need";
    private static final String NEXT = "villages_rebuilt:need_next";
    private static final Random RNG = new Random();

    record Need(String item, int count, int reward, String why) {
    }

    private static final List<Need> ANYONE = List.of(
            new Need("minecraft:torch", 8, 1, "to light the way home at night"),
            new Need("minecraft:bread", 3, 1, "for supper"),
            new Need("minecraft:white_wool", 3, 1, "for a warmer blanket"),
            new Need("minecraft:oak_log", 16, 2, "for firewood"),
            new Need("minecraft:candle", 2, 1, "to read by"));
    private static final Map<String, List<Need>> BY_JOB = Map.ofEntries(
            Map.entry("farmer", List.of(new Need("minecraft:bone_meal", 12, 2, "for the crops"),
                    new Need("minecraft:composter", 1, 1, "for the garden"))),
            Map.entry("fisherman", List.of(new Need("minecraft:string", 8, 2, "to mend the nets"))),
            Map.entry("shepherd", List.of(new Need("minecraft:wheat", 12, 1, "to feed the sheep"),
                    new Need("minecraft:shears", 1, 2, "since the old shears broke"))),
            Map.entry("fletcher", List.of(new Need("minecraft:feather", 12, 2, "for fletching"),
                    new Need("minecraft:flint", 8, 2, "for arrowheads"))),
            Map.entry("librarian", List.of(new Need("minecraft:ink_sac", 4, 2, "for ink"),
                    new Need("minecraft:paper", 12, 2, "for new books"))),
            Map.entry("cartographer", List.of(new Need("minecraft:paper", 12, 2, "for new maps"),
                    new Need("minecraft:compass", 1, 2, "since theirs went missing"))),
            Map.entry("cleric", List.of(new Need("minecraft:glass_bottle", 6, 2, "for remedies"),
                    new Need("minecraft:nether_wart", 4, 3, "for brewing"))),
            Map.entry("armorer", List.of(new Need("minecraft:coal", 12, 2, "to keep the forge going"),
                    new Need("minecraft:iron_ingot", 4, 3, "for a new breastplate"))),
            Map.entry("weaponsmith", List.of(new Need("minecraft:coal", 12, 2, "to keep the forge going"),
                    new Need("minecraft:iron_ingot", 4, 3, "for new blades"))),
            Map.entry("toolsmith", List.of(new Need("minecraft:coal", 12, 2, "to keep the forge going"),
                    new Need("minecraft:stick", 16, 1, "for tool handles"))),
            Map.entry("butcher", List.of(new Need("minecraft:coal", 8, 1, "for the smoker"))),
            Map.entry("leatherworker", List.of(new Need("minecraft:leather", 6, 2, "for new work"))),
            Map.entry("mason", List.of(new Need("minecraft:clay_ball", 10, 2, "for bricks"))));

    private Requests() {
    }

    private static boolean eligible(Mob mob) {
        return LifeSettings.get().requests && mob instanceof AbstractVillager && !(mob instanceof WanderingTrader)
                && !mob.isBaby();
    }

    static CompoundTag need(Mob mob) {
        CompoundTag t = mob.getPersistentData().getCompound(KEY);
        if (t.contains("item") && mob.level().getGameTime() > t.getLong("until")) {
            mob.getPersistentData().remove(KEY);
            mob.getPersistentData().putLong(NEXT, mob.level().getGameTime() + 24000);
            return new CompoundTag();
        }
        return t;
    }

    /** Every minute: villagers near players may come up with something they need. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 1200 != 0 || !LifeSettings.get().requests) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            for (Villager v : p.level().getEntitiesOfClass(Villager.class, p.getBoundingBox().inflate(48),
                    Requests::eligible)) {
                long now = v.level().getGameTime();
                if (need(v).contains("item") || now < v.getPersistentData().getLong(NEXT) || RNG.nextInt(8) != 0) {
                    continue;
                }
                Need n = pick(v);
                Item item = n == null ? null : BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(n.item())).orElse(null);
                if (item == null || n.count() <= 0) {
                    continue;
                }
                CompoundTag t = new CompoundTag();
                t.putString("item", n.item());
                t.putInt("count", n.count());
                t.putInt("got", 0);
                t.putInt("reward", n.reward());
                t.putString("why", n.why());
                t.putLong("due", now + 24000);
                t.putLong("until", now + 48000);
                v.getPersistentData().put(KEY, t);
                v.getPersistentData().putLong(NEXT, now + 24000 + RNG.nextInt(24000));
            }
        }
    }

    private static Need pick(Villager v) {
        List<Need> l = new ArrayList<>(ANYONE);
        String job = BuiltInRegistries.VILLAGER_PROFESSION.getKey(v.getVillagerData().getProfession()).getPath();
        List<Need> mine = BY_JOB.get(job);
        if (mine != null) {
            l.addAll(mine);
            l.addAll(mine); // their own work comes up more
        }
        l.removeIf(n -> n.count() <= 0 || BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(n.item())).isEmpty());
        return l.isEmpty() ? null : l.get(RNG.nextInt(l.size()));
    }

    /** Sneak + right-click with what they need. Returns true when it was taken. */
    static boolean offer(Mob mob, Player p, ItemStack held) {
        if (!eligible(mob)) {
            return false;
        }
        CompoundTag t = need(mob);
        if (!t.contains("item") || !BuiltInRegistries.ITEM.getKey(held.getItem()).toString().equals(t.getString("item"))) {
            return false;
        }
        int want = t.getInt("count") - t.getInt("got");
        int take = Math.min(want, held.getCount());
        held.shrink(take);
        String name = new ItemStack(held.getItem() == Items.AIR ? BuiltInRegistries.ITEM.get(
                ResourceLocation.parse(t.getString("item"))) : held.getItem()).getHoverName().getString();
        if (take < want) {
            t.putInt("got", t.getInt("got") + take);
            mob.getPersistentData().put(KEY, t);
            mob.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
            VillagesRebuiltApi.fire(mob, p, "request_part", (want - take) + " " + name);
            return true;
        }
        mob.getPersistentData().remove(KEY);
        boolean onTime = !t.contains("due") || mob.level().getGameTime() <= t.getLong("due");
        int reward = t.getInt("reward") + (onTime ? 1 : 0);
        if (reward > 0) {
            Gifts.drop(mob, new ItemStack(Items.EMERALD, reward), p);
        }
        Regard.adjustPersonal(mob, p, onTime ? 6 : 4);
        mob.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
        if (mob.level() instanceof net.minecraft.server.level.ServerLevel sl) {
            sl.sendParticles(net.minecraft.core.particles.ParticleTypes.HAPPY_VILLAGER, mob.getX(), mob.getEyeY() + 0.3,
                    mob.getZ(), 8, 0.4, 0.3, 0.4, 0);
        }
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} got the {} they needed from {}", mob.getName().getString(), name,
                p.getName().getString());
        if (mob.level() instanceof net.minecraft.server.level.ServerLevel sl) {
            Rumors.good(sl, mob.blockPosition(), p, "helped a villager with a job in");
        }
        VillagesRebuiltApi.fire(mob, p, "request_done", reward + "|" + t.getInt("count") + " " + name);
        return true;
    }

    /** For the talk: {item name, how many still needed, how many the player has on them, item id}, or null with no need. */
    static String[] wanted(Mob mob, Player p) {
        if (!eligible(mob)) {
            return null;
        }
        CompoundTag t = need(mob);
        if (!t.contains("item")) {
            return null;
        }
        Item item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(t.getString("item")));
        int left = t.getInt("count") - t.getInt("got");
        return new String[] {new ItemStack(item).getHoverName().getString(), Integer.toString(left),
                Integer.toString(p.getInventory().countItem(item)), t.getString("item")};
    }

    /** For the talk: what they need and why, and the reward, in their words. */
    static String needLine(Mob mob) {
        CompoundTag t = need(mob);
        if (!t.contains("item")) {
            return "~Nothing right now, thank you.";
        }
        int left = t.getInt("count") - t.getInt("got");
        String name = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(t.getString("item"))))
                .getHoverName().getString();
        int reward = t.getInt("reward");
        return "~I could use " + left + " " + name + " " + t.getString("why") + (late(mob, t) ? ". I hoped to have it by now."
                : ", " + dueWords(mob, t) + " if you can.") + (reward > 0 ? " I'd pay " + reward + (reward == 1 ? " emerald." : " emeralds.") : "");
    }

    /** For the talk: hands over what the player has of what they need (from anywhere in their inventory). */
    static boolean handIn(Mob mob, Player p) {
        boolean any = false;
        for (ItemStack s : p.getInventory().items) {
            if (!s.isEmpty() && need(mob).contains("item") && offer(mob, p, s)) {
                any = true;
            }
        }
        return any;
    }

    private static boolean late(Mob mob, CompoundTag t) {
        return t.contains("due") && mob.level().getGameTime() > t.getLong("due");
    }

    private static String dueWords(Mob mob, CompoundTag t) {
        long left = t.getLong("due") - mob.level().getGameTime();
        return left > 14000 ? "by this time tomorrow" : left > 6000 ? "by tonight" : "soon";
    }

    /** For Jade: "Wants: 8 Coal (due in 9h)". */
    static String jade(Mob mob) {
        if (!eligible(mob)) {
            return null;
        }
        CompoundTag t = need(mob);
        if (!t.contains("item")) {
            return null;
        }
        int left = t.getInt("count") - t.getInt("got");
        String name = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(t.getString("item"))))
                .getHoverName().getString();
        String due = "";
        if (t.contains("due")) {
            long ticks = t.getLong("due") - mob.level().getGameTime();
            due = ticks <= 0 ? " (overdue)" : ticks >= 1000 ? " (due in " + ticks / 1000 + "h)" : " (due soon)";
        }
        return "Wants: " + left + " " + name + due;
    }

    /** For the AI. */
    static String status(Mob mob, Player p) {
        if (!eligible(mob)) {
            return "";
        }
        CompoundTag t = need(mob);
        if (!t.contains("item")) {
            return "";
        }
        int left = t.getInt("count") - t.getInt("got");
        String name = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(t.getString("item"))))
                .getHoverName().getString();
        return "You need " + left + " " + name + " " + t.getString("why") + (t.getInt("got") > 0 ? " (" + p.getName()
                .getString() + " already brought some)" : "") + ". If it fits the conversation, ask " + p.getName()
                .getString() + " to bring it (they hand it to you); you'd give " + t.getInt("reward")
                + " emeralds for it" + (late(mob, t) ? ". You hoped to have it by now, but it's still welcome."
                : ", and a little extra if it comes " + dueWords(mob, t) + ".");
    }
}
