package io.github.highverve.villagesrebuilt;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ProjectileWeaponItem;
import net.minecraft.world.item.ShieldItem;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;

/**
 * Every guard carries a crossbow and keeps their melee weapon at their belt. They shoot at anything far off or in the
 * air, and draw the melee weapon only when the target is close and on the ground; once it backs off or takes to the
 * air, the crossbow comes back out. When the target is going after a villager, they run in with the melee weapon
 * whatever the distance, rather than shoot at a fight a villager is in the middle of.
 */
final class GuardWeapons {
    /** The weapon a guard isn't holding right now (their melee weapon, or the crossbow while they fight up close). */
    private static final String SIDE = "villages_rebuilt:sidearm";
    /** Set once a guard has been handed a crossbow, so a lost or broken one isn't replaced for free. */
    private static final String ARMED = "villages_rebuilt:crossbow_given";
    /** Game time of the last swap, so they don't flicker between the two. */
    private static final String SWAPPED = "villages_rebuilt:swapped";
    /** When a friend first stood in a guard's line of fire (0 = the line is clear). */
    private static final String BLOCKED = "villages_rebuilt:blocked_since";
    /** Until when a guard keeps the melee weapon out after a friend blocked their shot. */
    private static final String HOLD = "villages_rebuilt:melee_hold";
    /** How long a guard waits for a friend to step out of the way before drawing the melee weapon (ticks). */
    private static final int WAIT = 30;

    /** Closer than this (and on the ground): draw the melee weapon. */
    private static final double CLOSE = 4.0;
    /** Farther than this (or in the air): back to the crossbow. */
    private static final double FAR = 6.5;

    private GuardWeapons() {
    }

    static void tick(MinecraftServer srv) {
        if (!LifeSettings.get().guardCrossbows || GuardCompat.type() == null || srv.getTickCount() % 5 != 2) {
            return;
        }
        java.util.Set<Mob> seen = new java.util.HashSet<>();
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            ServerLevel level = p.serverLevel();
            for (Mob g : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(96, 48, 96),
                    m -> m.isAlive() && GuardCompat.isGuard(m))) {
                if (seen.add(g)) {
                    tend(level, g);
                }
            }
        }
    }

    private static void tend(ServerLevel level, Mob g) {
        CompoundTag tag = g.getPersistentData();
        ItemStack hand = g.getMainHandItem();
        // a bow (or nothing) in hand: someone set them up that way; leave them be
        if (!(hand.getItem() instanceof CrossbowItem) && !melee(hand)) {
            return;
        }
        ItemStack side = side(level, g);
        // a guard with only a melee weapon gets a crossbow, once
        if (side.isEmpty() && melee(hand) && !tag.getBoolean(ARMED)) {
            tag.putBoolean(ARMED, true);
            setSide(level, g, hand.copy());
            g.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.CROSSBOW));
            return;
        }
        if (side.isEmpty()) {
            return;
        }
        long now = level.getGameTime();
        LivingEntity t = g.getTarget();
        boolean holdingBow = hand.getItem() instanceof CrossbowItem;
        boolean live = t != null && t.isAlive();
        boolean blocked = live && inTheWay(level, g, t);
        if (holdingBow && blocked) {
            // a friend in the line of fire: hold the shot a moment, then go in with the melee weapon
            if (tag.getLong(BLOCKED) == 0) {
                tag.putLong(BLOCKED, now);
            } else if (now - tag.getLong(BLOCKED) >= WAIT && melee(side)) {
                tag.remove(BLOCKED);
                tag.putLong(HOLD, now + 100);
                swap(level, g, hand, side, now);
            }
            return;
        }
        if (!blocked) {
            tag.remove(BLOCKED);
        }
        if (now - tag.getLong(SWAPPED) < 20) {
            return;
        }
        // a mob going after a villager: run in with the melee weapon rather than shoot past (or into) them
        boolean rescue = t != null && t.isAlive() && !flies(t) && threatens(level, t);
        if (holdingBow && melee(side) && t != null && t.isAlive() && (rescue || close(g, t))) {
            swap(level, g, hand, side, now);
        } else if (!holdingBow && side.getItem() instanceof CrossbowItem && !blocked && now >= tag.getLong(HOLD)
                && (t == null || !t.isAlive() || !rescue && far(g, t) || rescue && t.getY() - g.getY() > 2.5)) {
            swap(level, g, hand, side, now);
        }
    }

    private static void swap(ServerLevel level, Mob g, ItemStack hand, ItemStack side, long now) {
        setSide(level, g, hand.copy());
        g.setItemSlot(EquipmentSlot.MAINHAND, side.copy());
        g.getPersistentData().putLong(SWAPPED, now);
        level.playSound(null, g.getX(), g.getY(), g.getZ(), SoundEvents.ARMOR_EQUIP_GENERIC.value(), SoundSource.NEUTRAL,
                0.6f, 1.1f);
    }

    /** Close enough to reach, on about the same level, and not something that flies. */
    private static boolean close(Mob g, LivingEntity t) {
        double dy = t.getY() - g.getY();
        return g.distanceTo(t) < CLOSE && dy < 1.6 && dy > -2.5 && !flies(t);
    }

    /** Is {@code t} after a villager: targeting one, having just hit one, or right next to one? */
    private static boolean threatens(ServerLevel level, LivingEntity t) {
        if (t instanceof Mob m && m.getTarget() instanceof net.minecraft.world.entity.npc.AbstractVillager) {
            return true;
        }
        if (t.getLastHurtMob() instanceof net.minecraft.world.entity.npc.AbstractVillager
                && t.tickCount - t.getLastHurtMobTimestamp() < 100) {
            return true;
        }
        return !level.getEntitiesOfClass(net.minecraft.world.entity.npc.AbstractVillager.class,
                t.getBoundingBox().inflate(3, 2, 3), LivingEntity::isAlive).isEmpty();
    }

    private static boolean far(Mob g, LivingEntity t) {
        double dy = t.getY() - g.getY();
        return g.distanceTo(t) > FAR || dy > 2.5 || flies(t);
    }

    /** Phantoms, ghasts, vexes, blazes, bees, parrots and the like: no sword reaches them for long. */
    private static boolean flies(LivingEntity t) {
        return t instanceof net.minecraft.world.entity.FlyingMob
                || t instanceof net.minecraft.world.entity.monster.Vex
                || t instanceof net.minecraft.world.entity.monster.Blaze
                || t instanceof net.minecraft.world.entity.monster.breeze.Breeze
                || t instanceof net.minecraft.world.entity.animal.FlyingAnimal
                || t.isNoGravity();
    }

    /** A weapon for close fighting: a sword, axe, trident, mace or anything else that hits hard. */
    static boolean melee(ItemStack s) {
        return !s.isEmpty() && !(s.getItem() instanceof ProjectileWeaponItem) && !(s.getItem() instanceof ShieldItem)
                && !(s.getItem() instanceof ArmorItem) && Gifts.weapon(s);
    }

    /** The guard's melee weapon, in hand or at their belt (empty if they have none). */
    static ItemStack meleeOf(ServerLevel level, Mob g) {
        ItemStack hand = g.getMainHandItem();
        if (melee(hand)) {
            return hand;
        }
        ItemStack side = side(level, g);
        return melee(side) ? side : ItemStack.EMPTY;
    }

    /** Gives the guard this melee weapon, where their old one was (in hand, or at their belt). */
    static void setMelee(ServerLevel level, Mob g, ItemStack s) {
        if (melee(g.getMainHandItem()) || g.getMainHandItem().isEmpty()) {
            g.setItemSlot(EquipmentSlot.MAINHAND, s);
        } else {
            setSide(level, g, s); // the crossbow's in hand
        }
    }

    private static ItemStack side(ServerLevel level, Mob g) {
        CompoundTag tag = g.getPersistentData();
        if (!tag.contains(SIDE)) {
            return ItemStack.EMPTY;
        }
        return ItemStack.parseOptional(level.registryAccess(), tag.getCompound(SIDE));
    }

    private static void setSide(ServerLevel level, Mob g, ItemStack s) {
        if (s.isEmpty()) {
            g.getPersistentData().remove(SIDE);
        } else {
            g.getPersistentData().put(SIDE, s.save(level.registryAccess()));
        }
    }

    /** Is a villager, golem, guard, player or village animal between the guard and what they're shooting at? */
    static boolean inTheWay(ServerLevel level, Mob g, LivingEntity t) {
        net.minecraft.world.phys.Vec3 from = g.getEyePosition(), to = t.getBoundingBox().getCenter();
        net.minecraft.world.phys.AABB span = new net.minecraft.world.phys.AABB(from, to).inflate(1.0);
        for (net.minecraft.world.entity.Entity e : level.getEntities(g, span,
                e -> e != t && e.isAlive() && friend(e))) {
            if (e.getBoundingBox().inflate(0.3).clip(from, to).isPresent()) {
                return true;
            }
        }
        return false;
    }

    private static boolean friend(net.minecraft.world.entity.Entity e) {
        return e instanceof net.minecraft.world.entity.npc.AbstractVillager
                || e instanceof net.minecraft.world.entity.animal.IronGolem
                || e instanceof net.minecraft.world.entity.animal.SnowGolem
                || e instanceof net.minecraft.world.entity.player.Player pl && !pl.isSpectator()
                || e instanceof net.minecraft.world.entity.TamableAnimal ta && ta.isTame()
                || GuardCompat.isGuard(e) || Livestock.village(e);
    }

    /** A guard's arrow or bolt with a friend in the way isn't loosed. */
    static void onShot(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent e) {
        if (e.loadedFromDisk() || !(e.getEntity() instanceof net.minecraft.world.entity.projectile.Projectile pr)
                || !(e.getLevel() instanceof ServerLevel level) || !(pr.getOwner() instanceof Mob g)
                || !GuardCompat.isGuard(g)) {
            return;
        }
        LivingEntity t = g.getTarget();
        if (t != null && t.isAlive() && inTheWay(level, g, t)) {
            e.setCanceled(true);
            if (g.getPersistentData().getLong(BLOCKED) == 0) {
                g.getPersistentData().putLong(BLOCKED, level.getGameTime());
            }
        }
    }

    /** A fallen guard drops the melee weapon they had at their belt (the crossbow they were given stays lost). */
    static void onDrops(LivingDropsEvent e) {
        if (!(e.getEntity() instanceof Mob g) || !(g.level() instanceof ServerLevel level) || !GuardCompat.isGuard(g)) {
            return;
        }
        ItemStack side = side(level, g);
        g.getPersistentData().remove(SIDE);
        if (melee(side)) {
            e.getDrops().add(new ItemEntity(level, g.getX(), g.getY() + 0.5, g.getZ(), side));
        }
    }
}
