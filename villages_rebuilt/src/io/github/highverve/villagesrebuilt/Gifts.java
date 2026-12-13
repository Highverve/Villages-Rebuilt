package io.github.highverve.villagesrebuilt;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ProjectileWeaponItem;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.entity.living.LivingConversionEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/**
 * Sneak + right-click a villager with an item to give it to them. Food is eaten, good potions drunk, weapons held,
 * armor worn (it protects them, though villagers can't show it), anything else kept. Everything a villager keeps
 * drops when they die, and they may give things back if they like you.
 */
final class Gifts {
    static final String KEY = "villages_rebuilt:gifts";
    private static final String GAIN = "villages_rebuilt:gift_gain";
    static final TagKey<Item> GUARD_CONVERT = TagKey.create(Registries.ITEM,
            ResourceLocation.fromNamespaceAndPath("guardvillagers", "convertible_guard_items"));
    private static final String[] FAVORITES = {"minecraft:bread", "minecraft:cake", "minecraft:pumpkin_pie",
            "minecraft:cookie", "minecraft:baked_potato", "minecraft:apple", "minecraft:golden_carrot",
            "minecraft:sweet_berries", "minecraft:honey_bottle", "minecraft:cooked_cod", "minecraft:beetroot_soup",
            "minecraft:mushroom_stew", "minecraft:cooked_chicken", "minecraft:melon_slice", "minecraft:glow_berries",
            "minecraft:cooked_salmon", "minecraft:rabbit_stew", "minecraft:carrot"};

    private Gifts() {
    }

    static boolean jobless(Villager v) {
        VillagerProfession p = v.getVillagerData().getProfession();
        return p == VillagerProfession.NONE || p == VillagerProfession.NITWIT;
    }

    static String favorite(Mob mob) {
        long h = mob.getUUID().getMostSignificantBits() ^ (mob.getUUID().getLeastSignificantBits() * 7);
        return FAVORITES[(int) Math.floorMod(h, FAVORITES.length)];
    }

    static String favoriteName(Mob mob) {
        Item i = BuiltInRegistries.ITEM.get(ResourceLocation.parse(favorite(mob)));
        return new ItemStack(i).getHoverName().getString();
    }

    static void onInteract(PlayerInteractEvent.EntityInteract e) {
        if (e.getLevel().isClientSide() || e.getHand() != InteractionHand.MAIN_HAND || !LifeSettings.get().gifts
                || !(e.getEntity() instanceof ServerPlayer p) || !p.isShiftKeyDown()
                || !(e.getTarget() instanceof AbstractVillager mob) || !mob.isAlive()) {
            return;
        }
        ItemStack held = p.getMainHandItem();
        if (held.isEmpty()) {
            return;
        }
        if (settle(mob, p, held)) {
            e.setCanceled(true);
            e.setCancellationResult(InteractionResult.SUCCESS);
            return;
        }
        // Guard Villagers turns a jobless villager into a guard when handed a weapon: let it do that.
        if (mob instanceof Villager v && !v.isBaby() && Guards.mayEnlist(v) && ModList.get().isLoaded("guardvillagers")
                && held.is(GUARD_CONVERT)) {
            Regard.adjustPersonal(mob, p, 5);
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        give(mob, p, held);
    }

    /** Handing the held item over from the talk ("Take this."): a key, a delivery, a payment, or a gift. */
    static void handOver(AbstractVillager mob, ServerPlayer p, ItemStack held) {
        if (!held.isEmpty() && !settle(mob, p, held)) {
            give(mob, p, held);
        }
    }

    /**
     * Some of the emeralds in hand, counted out on the talk's "How many?" page. A payment owed to them takes what it
     * needs first (what's left over stays in hand); otherwise they're a tip.
     */
    static void giveEmeralds(AbstractVillager mob, ServerPlayer p, ItemStack held, int n) {
        if (n <= 0 || !held.is(Items.EMERALD)) {
            return;
        }
        n = Math.min(n, held.getCount());
        ItemStack part = held.copyWithCount(n);
        if (settle(mob, p, part)) {
            held.shrink(n - part.getCount());
            return;
        }
        int used = Orders.pay(mob, p, n);
        if (used <= 0) {
            used = Loans.repay(mob, p, n);
        }
        if (used > 0) {
            held.shrink(used);
            mob.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
            return;
        }
        held.shrink(n);
        gain(mob, p, 2 * n);
        mob.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
        VillagesRebuiltApi.fire(mob, p, "gift_tip", n == 1 ? "an emerald" : n + " emeralds");
    }

    /** A key sold, goods delivered, a lost item returned, or a payment: true when the item was taken as one of those. */
    private static boolean settle(AbstractVillager mob, ServerPlayer p, ItemStack held) {
        return Keys.sell(mob, p, held) || Service.deliver(mob, p, held) || Lost.giveBack(mob, p, held) || Repairs.pay(mob, p, held)
                || Builds.pay(mob, p, held) || Settlements.pay(mob, p, held);
    }

    private static void give(AbstractVillager mob, ServerPlayer p, ItemStack held) {
        ServerLevel level = (ServerLevel) mob.level();
        if (Illness.tryCure(mob, p, held)) {
            return;
        }
        String name = held.getHoverName().getString();
        boolean child = mob.isBaby();
        // emeralds: payment for a deal, or a tip
        if (held.is(Items.EMERALD)) {
            int used = Orders.pay(mob, p, held.getCount());
            if (used <= 0) {
                used = Loans.repay(mob, p, held.getCount());
            }
            if (used > 0) {
                held.shrink(used);
                mob.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
                return;
            }
            held.shrink(1);
            gain(mob, p, 2);
            mob.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
            VillagesRebuiltApi.fire(mob, p, "gift_tip", "an emerald");
            return;
        }
        if (Requests.offer(mob, p, held)) {
            return;
        }
        FoodProperties food = held.get(DataComponents.FOOD);
        if (food != null) {
            boolean gross = held.is(Items.ROTTEN_FLESH) || held.is(Items.SPIDER_EYE) || held.is(Items.POISONOUS_POTATO)
                    || held.is(Items.PUFFERFISH) || food.effects().stream().anyMatch(
                    pe -> !pe.effect().getEffect().value().isBeneficial());
            if (gross) {
                mob.playSound(SoundEvents.VILLAGER_NO, 1f, 1f);
                Regard.adjustPersonal(mob, p, -2);
                VillagesRebuiltApi.fire(mob, p, "gift_gross", name);
                return;
            }
            boolean fav = BuiltInRegistries.ITEM.getKey(held.getItem()).toString().equals(favorite(mob));
            int worth = Purchases.worth(mob, held);
            ItemStack one = held.split(1);
            mob.heal(food.nutrition());
            mob.playSound(SoundEvents.GENERIC_EAT, 1f, 1f);
            level.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, one), mob.getX(), mob.getEyeY() - 0.2,
                    mob.getZ(), 8, 0.15, 0.1, 0.15, 0.05);
            gain(mob, p, 1 + food.nutrition() / 3 + (fav ? 5 : 0));
            if (fav) {
                level.sendParticles(ParticleTypes.HEART, mob.getX(), mob.getEyeY() + 0.5, mob.getZ(), 3, 0.3, 0.2, 0.3, 0);
            }
            if (!Purchases.received(mob, p, one, worth)) {
                VillagesRebuiltApi.fire(mob, p, fav ? "gift_eat_favorite" : "gift_eat", name);
            }
            return;
        }
        PotionContents potion = held.get(DataComponents.POTION_CONTENTS);
        if (potion != null && held.is(Items.POTION)) {
            List<MobEffectInstance> effects = new ArrayList<>();
            potion.forEachEffect(effects::add);
            if (effects.stream().anyMatch(ef -> !ef.getEffect().value().isBeneficial())) {
                mob.playSound(SoundEvents.VILLAGER_NO, 1f, 1f);
                Regard.adjustPersonal(mob, p, -5);
                VillagesRebuiltApi.fire(mob, p, "gift_poison", name);
                return;
            }
            if (child) {
                refuseChild(mob, p, name);
                return;
            }
            int worth = Purchases.worth(mob, held);
            ItemStack drunk = held.split(1);
            p.getInventory().add(new ItemStack(Items.GLASS_BOTTLE));
            for (MobEffectInstance ef : effects) {
                mob.addEffect(new MobEffectInstance(ef));
            }
            mob.playSound(SoundEvents.GENERIC_DRINK, 1f, 1f);
            gain(mob, p, effects.isEmpty() ? 1 : 3);
            if (!Purchases.received(mob, p, drunk, worth)) {
                VillagesRebuiltApi.fire(mob, p, "gift_drink", name);
            }
            return;
        }
        if (held.is(Items.SPLASH_POTION) || held.is(Items.LINGERING_POTION)) {
            mob.playSound(SoundEvents.VILLAGER_NO, 1f, 1f);
            VillagesRebuiltApi.fire(mob, p, "gift_odd", name);
            return;
        }
        String use = held.getItem() instanceof ArmorItem ? "worn" : weapon(held) ? "held" : "kept";
        if (child && !use.equals("kept")) {
            refuseChild(mob, p, name);
            return;
        }
        if (stored(mob).size() >= LifeSettings.get().maxKeptGifts) {
            mob.playSound(SoundEvents.VILLAGER_NO, 1f, 1f);
            VillagesRebuiltApi.fire(mob, p, "gift_full", name);
            return;
        }
        ItemStack gift = held.split(use.equals("kept") ? held.getCount() : 1);
        int worth = Purchases.worth(mob, gift);
        store(mob, gift, use);
        showGifts(mob);
        mob.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
        gain(mob, p, 1);
        if (!Purchases.received(mob, p, gift, worth)) {
            VillagesRebuiltApi.fire(mob, p, "gift_" + (use.equals("held") ? "hold" : use.equals("worn") ? "wear" : "keep"),
                    (gift.getCount() > 1 ? gift.getCount() + " " : "") + name);
        }
    }

    private static void refuseChild(Mob mob, Player p, String name) {
        mob.playSound(SoundEvents.VILLAGER_NO, 1f, 1.4f);
        VillagesRebuiltApi.fire(mob, p, "gift_child", name);
    }

    /** Regard from gifts: +1 each, for the first few a day per villager (giftRegardPerDay). */
    private static void gain(Mob mob, Player p, int amount) {
        long day = mob.level().getDayTime() / 24000L;
        CompoundTag root = mob.getPersistentData();
        CompoundTag t = root.getCompound(GAIN);
        if (t.getLong("day") != day) {
            t.putLong("day", day);
            t.putInt("n", 0);
        }
        int add = Math.min(amount, Math.max(0, LifeSettings.get().giftRegardPerDay - t.getInt("n")));
        t.putInt("n", t.getInt("n") + add);
        root.put(GAIN, t);
        Regard.adjustPersonal(mob, p, add);
    }

    static boolean weapon(ItemStack s) {
        if (s.getItem() instanceof ProjectileWeaponItem) {
            return true;
        }
        ItemAttributeModifiers mods = s.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
        if (mods.modifiers().stream().anyMatch(m -> m.attribute().equals(Attributes.ATTACK_DAMAGE))) {
            return true;
        }
        return mods.modifiers().isEmpty() && s.getItem().getDefaultAttributeModifiers(s).modifiers().stream()
                .anyMatch(m -> m.attribute().equals(Attributes.ATTACK_DAMAGE));
    }

    // ---------------------------------------------------------------- storage

    /** @param bought they paid for it, so it's theirs now: they won't give it back. */
    record Kept(ItemStack stack, String use, boolean bought) {
        Kept(ItemStack stack, String use) {
            this(stack, use, false);
        }
    }

    /** They paid for the newest unpaid gift of this item. */
    static void markBought(Mob mob, String itemId) {
        List<Kept> kept = stored(mob);
        for (int i = kept.size() - 1; i >= 0; i--) {
            Kept k = kept.get(i);
            if (!k.bought() && BuiltInRegistries.ITEM.getKey(k.stack().getItem()).toString().equals(itemId)) {
                kept.set(i, new Kept(k.stack(), k.use(), true));
                save(mob, kept);
                return;
            }
        }
    }

    static List<Kept> stored(Mob mob) {
        List<Kept> out = new ArrayList<>();
        HolderLookup.Provider reg = mob.registryAccess();
        ListTag list = mob.getPersistentData().getList(KEY, Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag c = list.getCompound(i);
            ItemStack.parse(reg, c.get("item")).ifPresent(s -> out.add(new Kept(s, c.getString("use"),
                    c.getBoolean("bought"))));
        }
        return out;
    }

    static void save(Mob mob, List<Kept> kept) {
        ListTag list = new ListTag();
        for (Kept k : kept) {
            CompoundTag c = new CompoundTag();
            c.put("item", k.stack().save(mob.registryAccess()));
            c.putString("use", k.use());
            if (k.bought()) {
                c.putBoolean("bought", true);
            }
            list.add(c);
        }
        if (list.isEmpty()) {
            mob.getPersistentData().remove(KEY);
        } else {
            mob.getPersistentData().put(KEY, list);
        }
    }

    private static void store(Mob mob, ItemStack s, String use) {
        List<Kept> kept = stored(mob);
        if (!use.equals("kept")) {
            // the newest weapon (or armor for that slot) is the one in use; older ones are just kept
            EquipmentSlot slot = mob.getEquipmentSlotForItem(s);
            for (int i = 0; i < kept.size(); i++) {
                Kept k = kept.get(i);
                if (!k.use().equals("kept") && mob.getEquipmentSlotForItem(k.stack()) == slot) {
                    clearShown(mob, k.stack());
                    kept.set(i, new Kept(k.stack(), "kept", k.bought()));
                }
            }
        }
        kept.add(new Kept(s, use));
        save(mob, kept);
    }

    /** Puts copies of held/worn gifts in the mob's equipment slots (they never drop: the real ones are stored). */
    static void showGifts(Mob mob) {
        for (Kept k : stored(mob)) {
            if (k.use().equals("kept")) {
                continue;
            }
            EquipmentSlot slot = k.use().equals("held") ? EquipmentSlot.MAINHAND : mob.getEquipmentSlotForItem(k.stack());
            if (mob.getItemBySlot(slot).isEmpty()) {
                mob.setItemSlot(slot, k.stack().copy());
                mob.setDropChance(slot, 0f);
            }
        }
    }

    private static void clearShown(Mob mob, ItemStack s) {
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            if (ItemStack.isSameItemSameComponents(mob.getItemBySlot(slot), s)) {
                mob.setItemSlot(slot, ItemStack.EMPTY);
            }
        }
    }

    /** Hands back gifts matching {@code what} ("" or "all" = everything). Returns what was given back. */
    static List<String> giveBack(Mob mob, Player p, String what) {
        List<Kept> kept = stored(mob);
        List<Kept> keep = new ArrayList<>();
        List<String> out = new ArrayList<>();
        String w = what == null ? "" : what.toLowerCase(Locale.ROOT).trim();
        boolean all = w.isEmpty() || w.equals("all") || w.equals("everything");
        for (Kept k : kept) {
            String n = k.stack().getHoverName().getString().toLowerCase(Locale.ROOT);
            if (!k.bought() && (all || n.contains(w) || w.contains(n))) {
                clearShown(mob, k.stack());
                drop(mob, k.stack(), p);
                out.add(k.stack().getHoverName().getString());
            } else {
                keep.add(k);
            }
        }
        if (out.isEmpty() && kept.stream().anyMatch(k -> !k.bought()) && !all) {
            return giveBack(mob, p, "all");
        }
        save(mob, keep);
        if (!out.isEmpty()) {
            mob.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
        }
        return out;
    }

    static void drop(Mob mob, ItemStack s, Player toward) {
        ItemEntity ie = new ItemEntity(mob.level(), mob.getX(), mob.getEyeY() - 0.3, mob.getZ(), s.copy());
        if (toward != null) {
            Vec3 d = toward.position().subtract(mob.position()).normalize().scale(0.25);
            ie.setDeltaMovement(d.x, 0.2, d.z);
        }
        ie.setDefaultPickUpDelay();
        mob.level().addFreshEntity(ie);
    }

    static void onDrops(LivingDropsEvent e) {
        if (!(e.getEntity() instanceof Mob mob) || mob.level().isClientSide()) {
            return;
        }
        for (Kept k : stored(mob)) {
            e.getDrops().add(new ItemEntity(mob.level(), mob.getX(), mob.getY() + 0.5, mob.getZ(), k.stack().copy()));
        }
        mob.getPersistentData().remove(KEY);
    }

    static void onConverted(LivingConversionEvent.Post e) {
        if (e.getEntity() instanceof Mob mob && !mob.level().isClientSide()) {
            for (Kept k : stored(mob)) {
                drop(mob, k.stack(), null);
            }
            mob.getPersistentData().remove(KEY);
            e.getOutcome().getPersistentData().remove(KEY);
        }
    }

    /** Trading empties a villager's hand: put shown gifts back now and then. */
    static void tick(MinecraftServer srv) {
        if (srv.getTickCount() % 40 != 0) {
            return;
        }
        for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
            for (AbstractVillager v : p.level().getEntitiesOfClass(AbstractVillager.class, p.getBoundingBox().inflate(48),
                    v -> v.getPersistentData().contains(KEY) || v.getPersistentData().contains("villages_rebuilt:debt")
                            || Loans.has(v))) {
                Debts.check(v, p);
                Loans.check(v, p);
                if (!(v instanceof Villager vv && vv.getTradingPlayer() != null)) {
                    showGifts(v);
                }
            }
        }
    }
}
