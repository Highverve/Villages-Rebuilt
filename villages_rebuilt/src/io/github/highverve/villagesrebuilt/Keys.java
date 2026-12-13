package io.github.highverve.villagesrebuilt;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Evoker;
import net.minecraft.world.entity.monster.Witch;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/**
 * The village keys: a Supplies Key, an Expedition Key, an Armory Key and a Treasury Key. Raiders drop them (evokers often). With one
 * in hand, sneak and use a village bell to open that store; the key is used up, unless you may open it anyway. Or sell
 * a key back to the village's Elder.
 */
final class Keys {
    private Keys() {
    }

    static final String SUPPLIES = Storehouse.SUPPLIES, EXPEDITIONS = Storehouse.EXPEDITIONS, TREASURY = "treasury",
            ARMORY = Storehouse.ARMORY;

    /** A key: which store it opens, and a line saying how to use it. */
    static final class KeyItem extends Item {
        final String kind;

        KeyItem(Properties p, String kind) {
            super(p);
            this.kind = kind;
        }

        @Override
        public void appendHoverText(ItemStack s, TooltipContext ctx, List<Component> lines, TooltipFlag flag) {
            lines.add(Component.literal("Shift-click the village bell to steal from the " + storeName(kind) + ",")
                    .withStyle(ChatFormatting.GRAY));
            lines.add(Component.literal("or sell it to the Village Elder.").withStyle(ChatFormatting.GRAY));
        }
    }

    static String storeName(String kind) {
        return switch (kind) {
            case SUPPLIES -> "Supplies chest";
            case EXPEDITIONS -> "Expeditions chest";
            case ARMORY -> "Armory";
            default -> "Treasury";
        };
    }

    /** The store a held key opens, or null. */
    static String kindOf(ItemStack s) {
        return !s.isEmpty() && s.getItem() instanceof KeyItem k ? k.kind : null;
    }

    static ItemStack random(net.minecraft.util.RandomSource r) {
        return new ItemStack(switch (r.nextInt(4)) {
            case 0 -> ModItems.SUPPLIES_KEY.get();
            case 1 -> ModItems.EXPEDITION_KEY.get();
            case 2 -> ModItems.ARMORY_KEY.get();
            default -> ModItems.TREASURY_KEY.get();
        });
    }

    // ---------------------------------------------------------------- drops

    static void onDrops(LivingDropsEvent e) {
        if (!(e.getEntity() instanceof Raider r) || r.level().isClientSide() || !(e.getSource().getEntity() instanceof Player p)) {
            return;
        }
        if (r instanceof Witch && r.getCurrentRaid() == null) {
            return; // an ordinary witch, not one with a raid
        }
        LifeSettings cfg = LifeSettings.get();
        int looting = 0;
        try {
            var ench = r.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.LOOTING);
            looting = EnchantmentHelper.getEnchantmentLevel(ench, p);
        } catch (RuntimeException ignored) {
            // no looting
        }
        double chance = r instanceof Evoker ? cfg.keyDropEvoker : cfg.keyDropRaider + 0.01 * looting;
        if (r.getRandom().nextDouble() < chance) {
            e.getDrops().add(new ItemEntity(r.level(), r.getX(), r.getY() + 0.5, r.getZ(), random(r.getRandom())));
        }
    }

    // ---------------------------------------------------------------- selling one to the Elder

    /** Sneak-handing a key to the village's elder: they buy it back (from the treasury). True when handled. */
    static boolean sell(Mob mob, ServerPlayer p, ItemStack held) {
        if (kindOf(held) == null || !(mob instanceof Villager) || Elder.elderOf(mob) == null
                || !(mob.level() instanceof ServerLevel level)) {
            return false;
        }
        BlockPos bell = Crimes.bell(level, mob.blockPosition(), 96);
        if (bell == null) {
            return false;
        }
        bell = Crimes.main(level, bell);
        int price = LifeSettings.get().keyPrice;
        if (Treasury.balance(level, bell) < price) {
            mob.playSound(SoundEvents.VILLAGER_NO, 1f, 1f);
            Works.say(p, mob.getName().getString() + " would buy it back, but the treasury can't spare " + price
                    + " emeralds.", ChatFormatting.YELLOW);
            return true;
        }
        String what = held.getHoverName().getString();
        held.shrink(1);
        Treasury.take(level, bell, price, "bought a " + what + " back from " + p.getName().getString());
        ItemStack pay = new ItemStack(Items.EMERALD, price);
        if (!p.getInventory().add(pay)) {
            p.drop(pay, false);
        }
        mob.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
        long day = level.getDayTime() / 24000L;
        String tag = "villages_rebuilt:key_sold|" + Builds.vkey(level, bell);
        boolean thanks = p.getPersistentData().getLong(tag) != day + 1; // stored +1 so 0 means never
        if (thanks) {
            p.getPersistentData().putLong(tag, day + 1);
            Regard.adjustPersonal(mob, p, LifeSettings.get().keySaleRegard);
            for (Villager v : level.getEntitiesOfClass(Villager.class, new AABB(bell).inflate(48),
                    Membership.mine(level, bell, v -> v != mob && v.isAlive() && !v.isBaby()))) {
                Regard.set(v, p.getUUID(), Regard.own(v, p.getUUID()) + LifeSettings.get().keySaleStanding);
            }
        }
        LifeState.save();
        VillagesRebuiltApi.fire(mob, p, "key_sold", what + "|" + price);
        VillagesRebuilt.LOG.info("[villages_rebuilt] {} sold a {} to the elder {}{}", p.getName().getString(), what,
                mob.getName().getString(), thanks ? "" : " (no regard: already today)");
        return true;
    }

    // ---------------------------------------------------------------- using one at the bell

    /** May this player open that store here anyway (their rank or title)? */
    static boolean allowed(ServerLevel level, BlockPos bell, Player p, String kind) {
        return switch (kind) {
            case SUPPLIES -> Roles.supplies(level, bell, p);
            case EXPEDITIONS -> Roles.can(level, bell, p, Roles.VOYAGER);
            case ARMORY -> Roles.can(level, bell, p, Roles.MARSHAL);
            default -> Roles.can(level, bell, p, Roles.TREASURER);
        };
    }

    static void onRightClickBell(PlayerInteractEvent.RightClickBlock e) {
        if (e.isCanceled() || !(e.getLevel() instanceof ServerLevel level) || !(e.getEntity() instanceof ServerPlayer p)
                || e.getHand() != InteractionHand.MAIN_HAND || !p.isSecondaryUseActive()
                || !(level.getBlockState(e.getPos()).getBlock() instanceof BellBlock)) {
            return;
        }
        ItemStack held = p.getMainHandItem();
        String kind = kindOf(held);
        if (kind == null) {
            return;
        }
        BlockPos near = Crimes.bell(level, e.getPos(), 4);
        if (near == null) {
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        BlockPos main = Crimes.main(level, near);
        if (level.getEntitiesOfClass(Mob.class, new AABB(main).inflate(48, 24, 48),
                m -> m.isAlive() && (m instanceof Villager || GuardCompat.isGuard(m))).isEmpty()
                && Settlements.ofBell(level, main) == null) {
            Works.say(p, "Nobody lives here: there's nothing to unlock.", ChatFormatting.GOLD);
            return;
        }
        String place = Standing.placeName(level, main);
        if (allowed(level, near, p, kind)) {
            open(p, level, near, main, kind, place, false); // theirs to open anyway: the key stays
            return;
        }
        held.shrink(1);
        level.playSound(null, e.getPos(), SoundEvents.IRON_TRAPDOOR_OPEN, net.minecraft.sounds.SoundSource.BLOCKS, 0.8f, 1.4f);
        open(p, level, near, main, kind, place, true);
    }

    /** Opens the store (stocking a world village's on first look); a theft is watched by {@link Heists}. */
    static void open(ServerPlayer p, ServerLevel level, BlockPos bell, BlockPos main, String kind, String place, boolean theft) {
        if (kind.equals(TREASURY)) {
            Hoard.seed(level, main);
            TreasuryBox box = new TreasuryBox(level, main, p, theft);
            p.openMenu(new SimpleMenuProvider((id, inv, pl) -> ChestMenu.sixRows(id, inv, box),
                    Component.literal(place + ": Treasury")));
            if (theft) {
                Heists.begin(level, p, main, kind, box, java.util.Map.of());
            }
            return;
        }
        BlockPos at = kind.equals(SUPPLIES) ? bell : main; // as the Ledger opens them
        Hoard.stock(level, at, kind);
        Storehouse.Box box = Storehouse.box(level, at, kind);
        java.util.Map<String, Integer> before = theft ? Heists.count(box) : java.util.Map.of();
        Storehouse.open(p, level, at, kind, place + ": " + (kind.equals(SUPPLIES) ? "Supplies"
                : kind.equals(ARMORY) ? "Armory" : "Expeditions"));
        if (theft) {
            Heists.begin(level, p, main, kind, box, before);
        }
    }

    /** The treasury as a chest: its emeralds in stacks. What's taken out (or put in) is settled when it's closed. */
    static final class TreasuryBox extends SimpleContainer {
        final ServerLevel level;
        final BlockPos bell;
        final boolean theft;
        final int start;
        private boolean settled;
        /** Emeralds taken out, once closed (the box is emptied then). */
        int settledTaken = -1;

        TreasuryBox(ServerLevel level, BlockPos bell, ServerPlayer p, boolean theft) {
            super(54);
            this.level = level;
            this.bell = bell;
            this.theft = theft;
            long bal = Treasury.balance(level, bell);
            int n = (int) Math.min(bal, 54L * 64);
            start = n;
            for (int i = 0; n > 0 && i < 54; i++) {
                int c = Math.min(64, n);
                setItem(i, new ItemStack(Items.EMERALD, c));
                n -= c;
            }
        }

        int emeralds() {
            int n = 0;
            for (int i = 0; i < getContainerSize(); i++) {
                if (getItem(i).is(Items.EMERALD)) {
                    n += getItem(i).getCount();
                }
            }
            return n;
        }

        /** Emeralds taken out so far. */
        int taken() {
            return Math.max(0, start - emeralds());
        }

        @Override
        public boolean stillValid(Player p) {
            return p.level() == level && p.blockPosition().distSqr(bell) < 16 * 16;
        }

        @Override
        public void stopOpen(Player p) {
            super.stopOpen(p);
            if (settled) {
                return;
            }
            settled = true;
            int now = emeralds();
            settledTaken = Math.max(0, start - now);
            String who = p.getName().getString();
            if (now < start) {
                Treasury.take(level, bell, start - now, theft ? "stolen from the treasury" : "taken out by " + who);
            } else if (now > start) {
                Treasury.add(level, bell, now - start, "put in by " + who, false);
            }
            for (int i = 0; i < getContainerSize(); i++) {
                ItemStack s = getItem(i);
                if (!s.isEmpty() && !s.is(Items.EMERALD)) {
                    p.getInventory().placeItemBackInInventory(s.copy()); // only emeralds are kept here
                }
            }
            clearContent();
        }
    }
}
