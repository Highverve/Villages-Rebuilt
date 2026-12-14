package io.github.highverve.villagesrebuilt;

import java.util.function.Supplier;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * The mod's own items: the tools, the charter and the stake. Their behaviour still keys on the custom data tags they
 * always carried, so copies made before these existed (vanilla items with the same tags) keep working, and are swapped
 * for the real item, tags, wear and name intact, when they turn up in a player's inventory or a trader's offers.
 */
public final class ModItems {
    private ModItems() {
    }

    static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(VillagesRebuilt.MODID);
    static final DeferredRegister<CreativeModeTab> TABS = DeferredRegister.create(Registries.CREATIVE_MODE_TAB,
            VillagesRebuilt.MODID);

    public static final DeferredItem<Item> PATHWAY_TOOL = ITEMS.registerSimpleItem("pathway_tool",
            new Item.Properties().stacksTo(1));
    public static final DeferredItem<Item> PALISADE_TOOL = ITEMS.registerSimpleItem("palisade_tool",
            new Item.Properties().stacksTo(1));
    public static final DeferredItem<Item> DECONSTRUCTION_TOOL = ITEMS.registerSimpleItem("deconstruction_tool",
            new Item.Properties().stacksTo(1));
    public static final DeferredItem<Item> VILLAGE_HAMMER = ITEMS.registerSimpleItem("village_hammer",
            new Item.Properties().stacksTo(1));
    public static final DeferredItem<Item> VILLAGE_CHARTER = ITEMS.registerSimpleItem("village_charter",
            new Item.Properties().stacksTo(16));
    public static final DeferredItem<Item> RALLYING_TOOL = ITEMS.registerSimpleItem("rallying_tool",
            new Item.Properties().stacksTo(1));
    public static final DeferredItem<Item> BUILDERS_STAKE = ITEMS.registerSimpleItem("builders_stake",
            new Item.Properties().stacksTo(1));
    public static final DeferredItem<Item> SURVEYORS_STAKE = ITEMS.registerSimpleItem("surveyors_stake",
            new Item.Properties().stacksTo(1));

    public static final DeferredItem<Item> AUX_MARKER = ITEMS.registerSimpleItem("aux_marker",
            new Item.Properties().stacksTo(1));
    public static final DeferredItem<Item> AUX_BUILDER = ITEMS.registerSimpleItem("aux_builder",
            new Item.Properties().stacksTo(1));
    public static final DeferredItem<Keys.KeyItem> SUPPLIES_KEY = ITEMS.registerItem("supplies_key",
            p -> new Keys.KeyItem(p, Keys.SUPPLIES), new Item.Properties().stacksTo(16));
    public static final DeferredItem<Keys.KeyItem> EXPEDITION_KEY = ITEMS.registerItem("expedition_key",
            p -> new Keys.KeyItem(p, Keys.EXPEDITIONS), new Item.Properties().stacksTo(16));
    public static final DeferredItem<Keys.KeyItem> ARMORY_KEY = ITEMS.registerItem("armory_key",
            p -> new Keys.KeyItem(p, Keys.ARMORY), new Item.Properties().stacksTo(16));
    public static final DeferredItem<Keys.KeyItem> TREASURY_KEY = ITEMS.registerItem("treasury_key",
            p -> new Keys.KeyItem(p, Keys.TREASURY), new Item.Properties().stacksTo(16));

    public static final DeferredItem<Notices.ChestItem> DELIVERY_CHEST = ITEMS.registerItem("delivery_chest",
            Notices.ChestItem::new, new Item.Properties().stacksTo(1));

    static final Supplier<CreativeModeTab> TAB = TABS.register("villages_rebuilt", () -> CreativeModeTab.builder()
            .title(Component.literal("Villages: Rebuilt"))
            .icon(() -> new ItemStack(VILLAGE_HAMMER.get()))
            .displayItems((params, out) -> {
                // the working items, as a trader would sell them (bound to no village; they wear out)
                out.accept(Paths.tool(null, false, null));
                out.accept(Palisades.tool(null, "palisade", false, null));
                out.accept(Works.tool(null, false, null));
                out.accept(Works.hammer());
                out.accept(Recruits.tool(null, null));
                out.accept(Settlements.charter());
                out.accept(Auxiliary.marker());
                out.accept(SUPPLIES_KEY.get());
                out.accept(EXPEDITION_KEY.get());
                out.accept(ARMORY_KEY.get());
                out.accept(TREASURY_KEY.get());
            })
            .build());

    static void register(IEventBus modBus) {
        Migrate.aliases();
        ITEMS.register(modBus);
        TABS.register(modBus);
        DeliveryChestMenu.register(modBus);
    }

    // ---------------------------------------------------------------- copies from before

    /** The item an old vanilla-based copy should become, or null when it's not one of ours (or already is). */
    static Item upgradeFor(ItemStack s) {
        if (s.isEmpty() || s.getItem().builtInRegistryHolder().key().location().getNamespace().equals(VillagesRebuilt.MODID)) {
            return null;
        }
        CustomData cd = s.get(DataComponents.CUSTOM_DATA);
        if (cd == null) {
            return null;
        }
        CompoundTag t = cd.copyTag();
        if (t.contains(Paths.TOOL)) {
            return PATHWAY_TOOL.get();
        }
        if (t.contains(Palisades.TOOL)) {
            return PALISADE_TOOL.get();
        }
        if (t.contains(Works.TOOL)) {
            return DECONSTRUCTION_TOOL.get();
        }
        if (t.contains(Works.HAMMER)) {
            return VILLAGE_HAMMER.get();
        }
        if (t.contains(Settlements.CHARTER)) {
            return VILLAGE_CHARTER.get();
        }
        if (t.contains(Builds.STAKE) || t.contains(Builds.PLAN)) {
            return BUILDERS_STAKE.get();
        }
        return null;
    }

    /** The same stack as the real item: every component it was given (tags, name, lore, wear, enchantments) carries over. */
    static ItemStack upgrade(ItemStack s) {
        Item to = upgradeFor(s);
        return to == null ? s : s.transmuteCopy(to, s.getCount());
    }

    /** Swaps any old copies in the player's inventory. Cheap: a scan of ~41 slots, every couple of seconds. */
    static void upgradeInventory(ServerPlayer p) {
        Inventory inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (upgradeFor(s) != null) {
                inv.setItem(i, upgrade(s));
            }
        }
        ItemStack carried = p.containerMenu.getCarried();
        if (upgradeFor(carried) != null) {
            p.containerMenu.setCarried(upgrade(carried));
        }
    }

    /** Swaps old copies among a trader's offers, keeping each offer's prices and uses. */
    static void upgradeOffers(MerchantOffers offers) {
        for (int i = 0; i < offers.size(); i++) {
            MerchantOffer o = offers.get(i);
            if (upgradeFor(o.getResult()) != null) {
                offers.set(i, new MerchantOffer(o.getItemCostA(), o.getItemCostB(), upgrade(o.getResult()), o.getUses(),
                        o.getMaxUses(), o.getXp(), o.getPriceMultiplier(), o.getDemand()));
            }
        }
    }
}
