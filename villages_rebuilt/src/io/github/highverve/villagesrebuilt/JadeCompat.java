package io.github.highverve.villagesrebuilt;

import net.minecraft.core.BlockPos;

import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import snownee.jade.api.EntityAccessor;
import snownee.jade.api.IEntityComponentProvider;
import snownee.jade.api.IServerDataProvider;
import snownee.jade.api.ITooltip;
import snownee.jade.api.IWailaClientRegistration;
import snownee.jade.api.IWailaCommonRegistration;
import snownee.jade.api.IWailaPlugin;
import snownee.jade.api.WailaPlugin;
import snownee.jade.api.config.IPluginConfig;

/** Jade: "Regard: +42" when looking at a villager or guard. Only loaded when Jade is installed. */
@WailaPlugin(VillagesRebuilt.MODID)
public final class JadeCompat implements IWailaPlugin {
    private static final ResourceLocation UID = ResourceLocation.fromNamespaceAndPath(VillagesRebuilt.MODID, "regard");
    private static final String KEY = "village_life_regard";
    private static final String HOSTILE = "village_life_hostile";
    private static final String PARENTS = "village_life_parents";
    private static final String NEED = "village_life_need";
    private static final String ELDER = "village_life_elder";
    private static final String RECORD = "village_life_record";
    private static final String RECORD_TONE = "village_life_record_tone";

    @Override
    public void register(IWailaCommonRegistration reg) {
        reg.registerEntityDataProvider(Provider.INSTANCE, Mob.class);
        reg.registerBlockDataProvider(BellProvider.INSTANCE, net.minecraft.world.level.block.entity.BellBlockEntity.class);
    }

    @Override
    public void registerClient(IWailaClientRegistration reg) {
        reg.registerEntityComponent(Provider.INSTANCE, Mob.class);
        reg.registerBlockComponent(BellProvider.INSTANCE, net.minecraft.world.level.block.BellBlock.class);
    }

    /** Looking at a village bell: the village's name and your standing there. */
    enum BellProvider implements snownee.jade.api.IBlockComponentProvider, IServerDataProvider<snownee.jade.api.BlockAccessor> {
        INSTANCE;

        private static final ResourceLocation BELL_UID = ResourceLocation.fromNamespaceAndPath(VillagesRebuilt.MODID, "standing");

        /** Villagers (children too) living in the village: inside its grounds, or within 64 of the bell. */
        private static int population(net.minecraft.server.level.ServerLevel level, BlockPos bell) {
            var start = Crimes.village(level, bell);
            net.minecraft.world.phys.AABB area = start == null ? new net.minecraft.world.phys.AABB(bell).inflate(64, 32, 64)
                    : net.minecraft.world.phys.AABB.of(start.getBoundingBox()).inflate(16, 16, 16)
                            .minmax(new net.minecraft.world.phys.AABB(bell).inflate(48, 32, 48));
            return level.getEntitiesOfClass(net.minecraft.world.entity.npc.Villager.class, area,
                    net.minecraft.world.entity.LivingEntity::isAlive).size();
        }

        @Override
        public void appendServerData(CompoundTag data, snownee.jade.api.BlockAccessor acc) {
            if (!(acc.getLevel() instanceof net.minecraft.server.level.ServerLevel level) || acc.getPlayer() == null
                    || level.getEntitiesOfClass(net.minecraft.world.entity.npc.Villager.class,
                    new net.minecraft.world.phys.AABB(acc.getPosition()).inflate(48)).isEmpty()
                    && Settlements.near(level, acc.getPosition().getX(), acc.getPosition().getZ(), 0) == null) {
                return;
            }
            BlockPos bellAt = Crimes.main(level, acc.getPosition());
            data.putString("village_life_place", Standing.placeName(level, bellAt));
            // the rest (people, the day's events, your record and standing, repairs) is in the Ledger
            String building = Builds.jade(level, bellAt);
            if (building != null) {
                data.putString("village_life_repairs", building);
            }
            String elder = Rank.elderName(level, bellAt);
            if (elder != null) {
                data.putString("village_life_elder", elder);
            }
        }

        @Override
        public void appendTooltip(ITooltip tooltip, snownee.jade.api.BlockAccessor acc, IPluginConfig config) {
            CompoundTag d = acc.getServerData();
            if (!d.contains("village_life_place")) {
                return;
            }
            String place = d.getString("village_life_place");
            if (!place.equals("the village")) {
                tooltip.add(Component.literal(place).withStyle(ChatFormatting.GOLD));
            }
            if (d.contains("village_life_pop")) {
                tooltip.add(Component.literal("Population: " + d.getInt("village_life_pop")).withStyle(ChatFormatting.GRAY));
            }
            if (d.contains("village_life_elder")) {
                tooltip.add(Component.literal("Elder: " + d.getString("village_life_elder")).withStyle(ChatFormatting.GRAY));
            }
            if (d.contains("village_life_day")) {
                tooltip.add(Component.literal(d.getString("village_life_day")).withStyle(ChatFormatting.AQUA));
            }
            if (d.contains("village_life_gathering")) {
                tooltip.add(Component.literal(d.getString("village_life_gathering")).withStyle(ChatFormatting.AQUA));
            }
            if (d.contains(RECORD)) {
                int rt = d.getInt(RECORD_TONE);
                tooltip.add(Component.literal(d.getString(RECORD)).withStyle(
                        rt > 0 ? ChatFormatting.GREEN : rt < 0 ? ChatFormatting.RED : ChatFormatting.YELLOW));
            }
            if (d.contains("village_life_repairs")) {
                for (String line : d.getString("village_life_repairs").split("\n")) {
                    tooltip.add(Component.literal(line).withStyle(line.startsWith("Repair bill")
                            ? ChatFormatting.RED : ChatFormatting.AQUA));
                }
            }
            if (!d.contains("village_life_title")) {
                return;
            }
            int tone = d.getInt("village_life_tone"), avg = d.getInt("village_life_avg");
            ChatFormatting c = tone > 0 ? ChatFormatting.GREEN : tone < 0 ? ChatFormatting.RED : ChatFormatting.GRAY;
            tooltip.add(Component.literal("Your standing: ").append(Component.literal(d.getString("village_life_title"))
                    .withStyle(c)).append(Component.literal(" (" + (avg > 0 ? "+" : "") + avg + ")")
                    .withStyle(ChatFormatting.GRAY)));
        }

        @Override
        public ResourceLocation getUid() {
            return BELL_UID;
        }
    }

    enum Provider implements IEntityComponentProvider, IServerDataProvider<EntityAccessor> {
        INSTANCE;

        @Override
        public void appendServerData(CompoundTag data, EntityAccessor acc) {
            Player p = acc.getPlayer();
            if (p == null || !(acc.getEntity() instanceof Mob mob)) {
                return;
            }
            if (mob instanceof AbstractVillager || GuardCompat.isGuard(mob)) {
                data.putInt(KEY, Regard.get(mob, p));
            }
            if (Regard.hostile(mob, p)) {
                data.putBoolean(HOSTILE, true);
            }
            if (LifeSettings.get().fines && GuardCompat.isGuard(mob)
                    && mob.level() instanceof net.minecraft.server.level.ServerLevel sl) {
                Object[] r = Crimes.record(sl, mob.blockPosition(), p);
                data.putString(RECORD, (String) r[0]);
                data.putInt(RECORD_TONE, (int) r[1]);
            }
            String elderOf = LifeSettings.get().calendar ? Elder.elderOf(mob) : null;
            if (elderOf != null) {
                data.putString(ELDER, elderOf.equals("the village") ? "Village Elder" : "Elder of " + elderOf);
            }
            String lost = LifeSettings.get().lostItems ? Lost.jade(mob) : null;
            if (lost != null) {
                data.putString("village_life_lost", lost);
            }
            String need = Requests.jade(mob);
            if (need != null) {
                data.putString(NEED, need);
            }
            if (mob instanceof net.minecraft.world.entity.animal.Animal
                    && mob.level() instanceof net.minecraft.server.level.ServerLevel sl) {
                String owner = Livestock.ownerName(sl, mob);
                if (owner != null) {
                    data.putString("village_life_owner", owner);
                }
            }
            var parents = Family.parents(mob);
            if (parents.size() == 2) {
                data.putString(PARENTS, parents.get(0) + " & " + parents.get(1));
            }
        }

        @Override
        public void appendTooltip(ITooltip tooltip, EntityAccessor acc, IPluginConfig config) {
            CompoundTag d = acc.getServerData();
            if (d.contains(ELDER)) {
                tooltip.add(Component.literal(d.getString(ELDER)).withStyle(ChatFormatting.GOLD));
            }
            if (d.contains("village_life_owner")) {
                String o = d.getString("village_life_owner");
                tooltip.add(Component.literal(o.equals("the village") ? "Belongs to the village" : "Belongs to " + o)
                        .withStyle(ChatFormatting.GOLD));
            }
            if (d.contains("village_life_lost")) {
                tooltip.add(Component.literal(d.getString("village_life_lost")).withStyle(ChatFormatting.YELLOW));
            }
            if (d.contains(NEED)) {
                tooltip.add(Component.literal(d.getString(NEED)).withStyle(ChatFormatting.YELLOW));
            }
            if (d.contains(PARENTS)) {
                tooltip.add(Component.literal("Parents: " + d.getString(PARENTS)).withStyle(ChatFormatting.GRAY));
            }
            Component hostile = Component.literal("\u2694 Hostile").withStyle(ChatFormatting.RED);
            if (!d.contains(KEY)) {
                if (d.getBoolean(HOSTILE)) {
                    tooltip.add(hostile);
                }
                return;
            }
            int r = d.getInt(KEY);
            ChatFormatting color = r > 0 ? ChatFormatting.GREEN : r < 0 ? ChatFormatting.RED : ChatFormatting.GRAY;
            var line = Component.literal("Regard: ").append(Component.literal((r > 0 ? "+" : "") + r).withStyle(color));
            if (d.getBoolean(HOSTILE)) {
                line.append("  ").append(hostile);
            }
            tooltip.add(line);
            if (d.contains(RECORD)) {
                int rt = d.getInt(RECORD_TONE);
                tooltip.add(Component.literal(d.getString(RECORD)).withStyle(
                        rt > 0 ? ChatFormatting.GREEN : rt < 0 ? ChatFormatting.RED : ChatFormatting.YELLOW));
            }
        }

        @Override
        public ResourceLocation getUid() {
            return UID;
        }
    }
}
