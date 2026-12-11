package io.github.highverve.villagesrebuilt;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * The Delivery Chest's own screen: its 3x3 above the player's inventory (laid out as the dispenser's, so the same
 * slots line up). The chest being held can't be moved while it's open, and nothing that holds items goes in it.
 */
public final class DeliveryChestMenu extends AbstractContainerMenu {
    static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, VillagesRebuilt.MODID);
    public static final DeferredHolder<MenuType<?>, MenuType<DeliveryChestMenu>> TYPE = MENUS.register("delivery_chest",
            () -> net.neoforged.neoforge.common.extensions.IMenuTypeExtension.create(
                    (id, inv, buf) -> new DeliveryChestMenu(id, inv, buf.readVarInt())));

    static void register(IEventBus modBus) {
        MENUS.register(modBus);
    }

    private final Container box;
    private final ItemStack held;
    /** The chest's slot in the player's inventory (-1 on the client). */
    private final int invSlot;
    private final int locked;

    /** Which inventory slot the open chest is in (both sides; the client's copy uses it for the open chest's icon). */
    public final int shownSlot;

    /** The client's copy. */
    public DeliveryChestMenu(int id, Inventory inv, int shownSlot) {
        this(id, inv, new SimpleContainer(9), ItemStack.EMPTY, -1, shownSlot);
    }

    DeliveryChestMenu(int id, Inventory inv, Container box, ItemStack held, int invSlot) {
        this(id, inv, box, held, invSlot, invSlot);
    }

    private DeliveryChestMenu(int id, Inventory inv, Container box, ItemStack held, int invSlot, int shownSlot) {
        super(TYPE.get(), id);
        this.shownSlot = shownSlot;
        this.box = box;
        this.held = held;
        this.invSlot = invSlot;
        // its own slot here: hotbar 0-8 are the last row (36-44), the rest of the inventory 9-35 (the offhand isn't shown)
        this.locked = invSlot < 0 || invSlot >= 36 ? -1 : invSlot < 9 ? 36 + invSlot : invSlot;
        box.startOpen(inv.player);
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) {
                addSlot(new Slot(box, c + r * 3, 62 + c * 18, 17 + r * 18) {
                    @Override
                    public boolean mayPlace(ItemStack s) {
                        return !holdsItems(s);
                    }
                });
            }
        }
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 9; c++) {
                addSlot(new Slot(inv, c + r * 9 + 9, 8 + c * 18, 84 + r * 18));
            }
        }
        for (int c = 0; c < 9; c++) {
            addSlot(new Slot(inv, c, 8 + c * 18, 142));
        }
    }

    static boolean holdsItems(ItemStack s) {
        return s.is(ModItems.DELIVERY_CHEST.get()) || s.has(DataComponents.CONTAINER) || s.has(DataComponents.BUNDLE_CONTENTS);
    }

    @Override
    public void clicked(int slot, int button, ClickType type, Player who) {
        if (invSlot >= 0 && (slot == locked || type == ClickType.SWAP && button == (invSlot == Inventory.SLOT_OFFHAND ? 40 : invSlot))) {
            return; // not the chest itself
        }
        super.clicked(slot, button, type, who);
    }

    @Override
    public ItemStack quickMoveStack(Player who, int index) {
        Slot slot = slots.get(index);
        if (!slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        ItemStack s = slot.getItem(), was = s.copy();
        if (index < 9) {
            if (!moveItemStackTo(s, 9, 45, true)) {
                return ItemStack.EMPTY;
            }
        } else if (holdsItems(s) || !moveItemStackTo(s, 0, 9, false)) {
            return ItemStack.EMPTY;
        }
        if (s.isEmpty()) {
            slot.setByPlayer(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        if (s.getCount() == was.getCount()) {
            return ItemStack.EMPTY;
        }
        slot.onTake(who, s);
        return was;
    }

    @Override
    public boolean stillValid(Player who) {
        return invSlot < 0 || who.getInventory().getItem(invSlot) == held && !held.isEmpty();
    }

    @Override
    public void removed(Player who) {
        super.removed(who);
        box.stopOpen(who);
        if (invSlot < 0) {
            return; // the client's copy
        }
        for (int i = 0; i < box.getContainerSize(); i++) {
            ItemStack s = box.getItem(i);
            if (holdsItems(s)) {
                box.setItem(i, ItemStack.EMPTY);
                who.getInventory().placeItemBackInInventory(s); // no chests in chests
            }
        }
        if (!held.isEmpty()) {
            held.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(((SimpleContainer) box).getItems()));
        }
    }
}
