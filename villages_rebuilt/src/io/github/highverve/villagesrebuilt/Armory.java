package io.github.highverve.villagesrebuilt;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ProjectileWeaponItem;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.phys.AABB;

/**
 * The Armory: a storehouse chest of swords and armor for the guards. A guard who passes near a bell takes anything
 * better than what they wear and leaves what they had in its place. By day, gear worn past half is handed in for a smith
 * to mend (free, the next morning), if the village has a smith. The night levy draws its swords from here and hands
 * them back at dawn. A world village's Armory starts with a few iron swords and leather sets.
 */
final class Armory {
    private Armory() {
    }

    static final String KIND = Storehouse.ARMORY;
    /** On a guard: game time they last looked over the Armory. */
    private static final String LOOKED = "villages_rebuilt:armory_at";
    /** How near a bell a guard must pass (blocks). */
    private static final int NEAR = 8;
    private static final EquipmentSlot[] ARMOR = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};

    /** The village's Armory (a world village's stocked on first look). */
    static Storehouse.Box box(ServerLevel level, BlockPos main) {
        Hoard.stock(level, main, KIND);
        return Storehouse.box(level, main, KIND);
    }

    /** What belongs in the Armory rather than the Disposal chest: weapons, armor, shields, arrows. */
    static boolean belongs(ItemStack s) {
        return !s.isEmpty() && (s.getItem() instanceof ArmorItem || s.getItem() instanceof ShieldItem
                || s.getItem() instanceof ProjectileWeaponItem || s.getItem() instanceof ArrowItem || GuardWeapons.melee(s));
    }

    // ---------------------------------------------------------------- scoring

    private static double attr(ItemStack s, EquipmentSlot slot, Holder<Attribute> which) {
        double[] sum = {0};
        s.getAttributeModifiers().forEach(slot, (a, m) -> {
            if (a.equals(which) && m.operation() == net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.ADD_VALUE) {
                sum[0] += m.amount();
            }
        });
        return sum[0];
    }

    /** How much a piece protects in that slot (0 if it isn't for that slot). */
    static double armorScore(ItemStack s, EquipmentSlot slot) {
        if (s.isEmpty() || !(s.getItem() instanceof ArmorItem a) || a.getEquipmentSlot() != slot) {
            return 0;
        }
        return attr(s, slot, Attributes.ARMOR) * 10 + attr(s, slot, Attributes.ARMOR_TOUGHNESS) * 4
                + attr(s, slot, Attributes.KNOCKBACK_RESISTANCE) * 10 + s.getEnchantments().size();
    }

    /** How hard a melee weapon hits. */
    static double weaponScore(ItemStack s) {
        if (!GuardWeapons.melee(s)) {
            return 0;
        }
        return attr(s, EquipmentSlot.MAINHAND, Attributes.ATTACK_DAMAGE) * 10 + s.getEnchantments().size();
    }

    /** Worn past half: due for mending. */
    static boolean worn(ItemStack s) {
        return !s.isEmpty() && s.isDamageableItem() && s.getDamageValue() * 2 > s.getMaxDamage();
    }

    // ---------------------------------------------------------------- gearing up

    static void tick(MinecraftServer srv) {
        int t = srv.getTickCount();
        if (t % 100 != 61) {
            return;
        }
        Set<Mob> seen = new HashSet<>();
        Set<String> villages = new HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            BlockPos home = Crimes.bell(level, p.blockPosition(), 96);
            if (home != null && villages.add(level.dimension().location() + " " + home.toShortString())) {
                try {
                    mend(level, home);
                } catch (RuntimeException ex) {
                    VillagesRebuilt.LOG.warn("[villages_rebuilt] Armory mending failed: {}", ex.toString());
                }
            }
            if (GuardCompat.type() == null) {
                continue;
            }
            long now = level.getGameTime();
            for (Mob g : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(96, 48, 96),
                    m -> m.isAlive() && GuardCompat.isGuard(m))) {
                if (!seen.add(g) || now - g.getPersistentData().getLong(LOOKED) < 600) {
                    continue;
                }
                BlockPos main = Crimes.bell(level, g.blockPosition(), NEAR);
                if (main == null) {
                    continue;
                }
                g.getPersistentData().putLong(LOOKED, now);
                try {
                    gearUp(level, g, main);
                } catch (RuntimeException ex) {
                    VillagesRebuilt.LOG.warn("[villages_rebuilt] {} couldn't gear up: {}", g.getName().getString(), ex.toString());
                }
            }
        }
    }

    private static boolean day(ServerLevel level) {
        return level.getDayTime() % 24000L < 12000;
    }

    /** A guard by the bell: better armor and a better weapon from the Armory, and worn gear handed in by day. */
    static void gearUp(ServerLevel level, Mob g, BlockPos main) {
        Storehouse.Box box = box(level, main);
        boolean handIn = day(level) && smith(level, main, true) != null;
        boolean handInWeapon = day(level) && smith(level, main, false) != null;
        boolean changed = false;
        for (EquipmentSlot slot : ARMOR) {
            ItemStack cur = g.getItemBySlot(slot);
            if (!cur.isEmpty() && !(cur.getItem() instanceof ArmorItem)) {
                continue; // a pumpkin, a banner: someone dressed them that way
            }
            boolean wornOut = handIn && worn(cur);
            double have = cur.isEmpty() || wornOut ? 0 : armorScore(cur, slot);
            int best = -1;
            double bestScore = have;
            for (int i = 0; i < box.getContainerSize(); i++) {
                ItemStack s = box.getItem(i);
                double sc = armorScore(s, slot);
                if (sc > bestScore && (!worn(s) || cur.isEmpty())) {
                    best = i;
                    bestScore = sc;
                }
            }
            if (best >= 0) {
                ItemStack pick = box.getItem(best).copy();
                box.setItem(best, cur.copy()); // what they wore goes where the new piece was
                g.setItemSlot(slot, pick);
                changed = true;
            } else if (wornOut && putBack(box, cur)) {
                g.setItemSlot(slot, ItemStack.EMPTY); // without it until it's mended
                changed = true;
            }
        }
        changed |= weapon(level, g, box, handInWeapon);
        if (changed) {
            box.setChanged();
            LifeState.save();
            level.playSound(null, g.getX(), g.getY(), g.getZ(), SoundEvents.ARMOR_EQUIP_IRON.value(), SoundSource.NEUTRAL,
                    0.7f, 1f);
        }
    }

    private static boolean weapon(ServerLevel level, Mob g, Storehouse.Box box, boolean handIn) {
        ItemStack hand = g.getMainHandItem();
        if (!(hand.getItem() instanceof CrossbowItem) && !GuardWeapons.melee(hand)) {
            return false; // a bow, or nothing: someone set them up that way
        }
        ItemStack cur = GuardWeapons.meleeOf(level, g);
        boolean wornOut = handIn && worn(cur);
        double have = cur.isEmpty() || wornOut ? 0 : weaponScore(cur);
        int best = -1;
        double bestScore = have;
        for (int i = 0; i < box.getContainerSize(); i++) {
            ItemStack s = box.getItem(i);
            double sc = weaponScore(s);
            if (sc > bestScore && (!worn(s) || cur.isEmpty())) {
                best = i;
                bestScore = sc;
            }
        }
        if (best < 0) {
            return false; // a worn weapon stays in hand: a guard is never left without one
        }
        ItemStack pick = box.getItem(best).copy();
        box.setItem(best, cur.copy());
        GuardWeapons.setMelee(level, g, pick);
        return true;
    }

    private static boolean putBack(Storehouse.Box box, ItemStack s) {
        if (s.isEmpty()) {
            return true;
        }
        if (!box.canAddItem(s)) {
            return false;
        }
        box.addItem(s.copy());
        return true;
    }

    // ---------------------------------------------------------------- the night levy

    /** The best sword (or other melee weapon) in the Armory, taken out; empty if there's none. */
    static ItemStack takeWeapon(ServerLevel level, BlockPos main) {
        Storehouse.Box box = box(level, main);
        int best = -1;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < box.getContainerSize(); i++) {
            double w = weaponScore(box.getItem(i));
            double sc = w - (worn(box.getItem(i)) ? 1000 : 0); // a sound one before a worn one
            if (w > 0 && sc > bestScore) {
                best = i;
                bestScore = sc;
            }
        }
        if (best < 0) {
            return ItemStack.EMPTY;
        }
        ItemStack s = box.getItem(best).copy();
        box.setItem(best, ItemStack.EMPTY);
        box.setChanged();
        return s;
    }

    /** A levied villager laying down arms: their weapon and armor go back in (what won't fit is left at their feet). */
    static void handBack(ServerLevel level, Mob g, BlockPos main) {
        Storehouse.Box box = box(level, main);
        java.util.List<ItemStack> gear = new java.util.ArrayList<>();
        ItemStack melee = GuardWeapons.meleeOf(level, g);
        if (!melee.isEmpty()) {
            gear.add(melee.copy());
        }
        for (EquipmentSlot slot : ARMOR) {
            if (!g.getItemBySlot(slot).isEmpty()) {
                gear.add(g.getItemBySlot(slot).copy());
                g.setItemSlot(slot, ItemStack.EMPTY);
            }
        }
        for (ItemStack s : gear) {
            ItemStack rest = box.addItem(s);
            if (!rest.isEmpty()) {
                level.addFreshEntity(new ItemEntity(level, g.getX(), g.getY() + 0.5, g.getZ(), rest));
            }
        }
        box.setChanged();
    }

    /** How many melee weapons the Armory holds. */
    static int weapons(ServerLevel level, BlockPos main) {
        Storehouse.Box box = box(level, main);
        int n = 0;
        for (int i = 0; i < box.getContainerSize(); i++) {
            if (GuardWeapons.melee(box.getItem(i))) {
                n += box.getItem(i).getCount();
            }
        }
        return n;
    }

    // ---------------------------------------------------------------- mending

    /** A smith of the village: for armor an armorer, for weapons a weaponsmith; a toolsmith does either. */
    static Villager smith(ServerLevel level, BlockPos main, boolean armor) {
        for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(main).inflate(96, 32, 96),
                Membership.mine(level, main, v -> v.isAlive() && !v.isBaby()))) {
            VillagerProfession pr = v.getVillagerData().getProfession();
            if (pr == VillagerProfession.TOOLSMITH || pr == (armor ? VillagerProfession.ARMORER : VillagerProfession.WEAPONSMITH)) {
                return v;
            }
        }
        return null;
    }

    /** Each morning the village's smiths mend what's in the Armory (what was handed in the day before). */
    private static void mend(ServerLevel level, BlockPos main) {
        if (LifeState.data.hoard == null) {
            LifeState.data.hoard = new java.util.HashMap<>();
        }
        String k = Builds.vkey(level, main) + "#armory_mended";
        long today = level.getDayTime() / 24000L;
        Long last = LifeState.data.hoard.get(k);
        if (last != null && last >= today) {
            return;
        }
        LifeState.data.hoard.put(k, today);
        if (last == null) {
            LifeState.save();
            return; // first seen today: what's in there now waits for tomorrow
        }
        Storehouse.Box box = Storehouse.box(level, main, KIND);
        Villager armorer = null, weaponsmith = null;
        boolean lookedA = false, lookedW = false;
        int mended = 0;
        for (int i = 0; i < box.getContainerSize(); i++) {
            ItemStack s = box.getItem(i);
            if (s.isEmpty() || !s.isDamageableItem() || s.getDamageValue() == 0) {
                continue;
            }
            boolean armor = s.getItem() instanceof ArmorItem;
            if (armor && !lookedA) {
                armorer = smith(level, main, true);
                lookedA = true;
            } else if (!armor && !lookedW) {
                weaponsmith = smith(level, main, false);
                lookedW = true;
            }
            if ((armor ? armorer : weaponsmith) != null) {
                s.setDamageValue(0);
                mended++;
            }
        }
        if (mended > 0) {
            box.setChanged();
            VillagesRebuilt.LOG.info("[villages_rebuilt] The smiths of {} mended {} pieces in the Armory",
                    Standing.placeName(level, main), mended);
        }
        LifeState.save();
    }
}
