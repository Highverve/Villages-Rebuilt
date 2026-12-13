package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

/**
 * Now and then a villager loses something ("Timmy's Iron Axe") somewhere outside the village. The item really is
 * out there, and never despawns; it carries a hidden owner tag, so only the real thing counts. Hand it back
 * (sneak + right-click the owner) any time for their gratitude and a small reward.
 */
final class Lost {
    static final String OWNER = "village_life_owner";
    private static final Random RNG = new Random();
    private static final Item[] THINGS = {Items.IRON_AXE, Items.SHEARS, Items.FISHING_ROD, Items.BOOK, Items.CLOCK,
            Items.COMPASS, Items.IRON_HOE, Items.SPYGLASS, Items.GOLDEN_APPLE, Items.LANTERN};

    static final class L {
        String dim, owner, ownerName, item;
        int bx, by, bz, x, y, z;
        long day;
        boolean returned;
        List<String> told = new ArrayList<>();
    }

    private Lost() {
    }

    private static List<L> all() {
        return LifeState.data.lost;
    }

    private static L forVillage(ServerLevel level, BlockPos bell) {
        String dim = level.dimension().location().toString();
        L best = null;
        for (L l : all()) {
            if (l.dim.equals(dim) && bell.distSqr(new BlockPos(l.bx, l.by, l.bz)) < 16 && (best == null || l.day > best.day)) {
                best = l;
            }
        }
        return best;
    }

    private static String itemName(L l) {
        return new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(l.item))).getHoverName().getString();
    }

    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 1200 != 0 || !LifeSettings.get().lostItems) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            long day = level.getDayTime() / 24000L, tod = level.getDayTime() % 24000L;
            all().removeIf(l -> day - l.day > 10);
            BlockPos bell = Crimes.bell(level, p.blockPosition(), 64);
            if (bell == null || tod < 1000 || tod > 10000) {
                continue;
            }
            L cur = forVillage(level, bell);
            if (cur != null && (!cur.returned || day - cur.day < 3) || RNG.nextInt(30) != 0) {
                continue;
            }
            lose(level, bell, day);
        }
    }

    private static void lose(ServerLevel level, BlockPos bell, long day) {
        List<Villager> folk = level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(48, 16, 48),
                Membership.mine(level, bell, v -> v.isAlive() && !v.isBaby()));
        if (folk.isEmpty()) {
            return;
        }
        Villager owner = folk.get(RNG.nextInt(folk.size()));
        for (int tries = 0; tries < 12; tries++) {
            double a = RNG.nextDouble() * Math.PI * 2, d = 18 + RNG.nextInt(19);
            BlockPos col = bell.offset((int) (Math.cos(a) * d), 0, (int) (Math.sin(a) * d));
            if (!level.hasChunkAt(col)) {
                continue;
            }
            BlockPos at = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, col);
            if (!level.getFluidState(at).isEmpty() || !level.getFluidState(at.below()).isEmpty()) {
                continue;
            }
            Item thing = THINGS[RNG.nextInt(THINGS.length)];
            ItemStack s = new ItemStack(thing);
            s.set(DataComponents.CUSTOM_NAME, Component.literal(owner.getName().getString() + "'s "
                    + s.getHoverName().getString()).setStyle(Style.EMPTY.withItalic(false)));
            CustomData.update(DataComponents.CUSTOM_DATA, s, tag -> tag.putUUID(OWNER, owner.getUUID()));
            ItemEntity e = new ItemEntity(level, at.getX() + 0.5, at.getY() + 0.2, at.getZ() + 0.5, s);
            e.setUnlimitedLifetime();
            e.setDeltaMovement(0, 0, 0);
            level.addFreshEntity(e);
            L l = new L();
            l.dim = level.dimension().location().toString();
            l.owner = owner.getUUID().toString();
            l.ownerName = owner.getName().getString();
            l.item = BuiltInRegistries.ITEM.getKey(thing).toString();
            l.bx = bell.getX();
            l.by = bell.getY();
            l.bz = bell.getZ();
            l.x = at.getX();
            l.y = at.getY();
            l.z = at.getZ();
            l.day = day;
            all().add(l);
            LifeState.save();
            VillagesRebuilt.LOG.info("[villages_rebuilt] {} lost their {} at {}", l.ownerName, itemName(l), at.toShortString());
            return;
        }
    }

    private static UUID ownerOf(ItemStack s) {
        CustomData cd = s.get(DataComponents.CUSTOM_DATA);
        if (cd == null) {
            return null;
        }
        CompoundTag t = cd.copyTag();
        return t.hasUUID(OWNER) ? t.getUUID(OWNER) : null;
    }

    /** For the talk: {item name, where it was lost, item id} for what this villager has lost, or null. */
    static String[] lostBy(Mob mob) {
        if (!LifeSettings.get().lostItems) {
            return null;
        }
        String id = mob.getUUID().toString(), dim = mob.level().dimension().location().toString();
        for (L l : all()) {
            if (!l.returned && l.owner.equals(id) && l.dim.equals(dim)) {
                return new String[] {itemName(l), where(l), l.item};
            }
        }
        return null;
    }

    /** For the talk: the villager's own lost item, if the player carries it (empty if not). */
    static ItemStack carriedFor(Player p, Mob mob) {
        for (ItemStack s : p.getInventory().items) {
            if (!s.isEmpty() && mob.getUUID().equals(ownerOf(s))) {
                return s;
            }
        }
        return ItemStack.EMPTY;
    }

    /** Handing a lost item back (sneak + right-click). True when it was a lost item (to this mob or not). */
    static boolean giveBack(Mob mob, ServerPlayer p, ItemStack held) {
        UUID owner = ownerOf(held);
        if (owner == null || !(mob.level() instanceof ServerLevel level)) {
            return false;
        }
        String name = held.getHoverName().getString();
        if (!owner.equals(mob.getUUID())) {
            VillagesRebuiltApi.fire(mob, p, "lost_not_mine", name);
            return true;
        }
        held.shrink(held.getCount());
        mob.playSound(SoundEvents.VILLAGER_CELEBRATE, 1f, 1f);
        Regard.adjustPersonal(mob, p, 6);
        int pay = 1 + RNG.nextInt(3);
        BehaviorUtils.throwItem(mob, new ItemStack(Items.EMERALD, pay), p.position());
        for (L l : all()) {
            if (l.owner.equals(owner.toString())) {
                l.returned = true;
            }
        }
        LifeState.save();
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} returned {} to {}", p.getName().getString(), name, mob.getName().getString());
        VillagesRebuiltApi.fire(mob, p, "lost_returned", name + "|" + pay);
        return true;
    }

    /** The owner mentions it the first time the player comes near. */
    static void notice(MinecraftServer srv) {
        if (srv.getTickCount() % 40 != 0 || all().isEmpty() || !LifeSettings.get().lostItems) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            for (L l : all()) {
                if (l.returned || l.told.contains(p.getUUID().toString())
                        || !l.dim.equals(p.level().dimension().location().toString())) {
                    continue;
                }
                if (LifeState.find(srv, UUID.fromString(l.owner)) instanceof Villager v && v.isAlive() && !v.isSleeping()
                        && v.level() == p.level() && v.distanceTo(p) < 8 && v.hasLineOfSight(p) && !Social.busy(v)) {
                    l.told.add(p.getUUID().toString());
                    LifeState.save();
                    VillagesRebuiltApi.fire(v, p, "lost_item", itemName(l) + "|" + where(l));
                }
            }
        }
    }

    private static String where(L l) {
        double dx = l.x - l.bx, dz = l.z - l.bz;
        return "somewhere out to the " + Orders.compass(dx, dz) + " of the village, " + Orders.roughDistance(Math.sqrt(dx * dx + dz * dz))
                + " from the bell";
    }

    /** Jade: "Lost: Iron Axe". */
    static String jade(Mob mob) {
        String id = mob.getUUID().toString();
        for (L l : all()) {
            if (!l.returned && l.owner.equals(id)) {
                return "Lost: " + itemName(l);
            }
        }
        return null;
    }

    static String status(Mob mob, Player p) {
        if (!LifeSettings.get().lostItems || all().isEmpty() || !(mob.level() instanceof ServerLevel level)) {
            return "";
        }
        String id = mob.getUUID().toString();
        List<String> out = new ArrayList<>();
        for (L l : all()) {
            if (l.returned || !l.dim.equals(level.dimension().location().toString())) {
                continue;
            }
            if (l.owner.equals(id)) {
                out.add("You lost your " + itemName(l) + " " + where(l) + ". You'd be so grateful to get it back, and"
                        + " would happily reward whoever brings it.");
            } else if (mob.blockPosition().distSqr(new BlockPos(l.bx, l.by, l.bz)) < 64 * 64) {
                out.add(l.ownerName + " lost their " + itemName(l) + " " + where(l) + ".");
            }
        }
        return String.join(" ", out);
    }
}
