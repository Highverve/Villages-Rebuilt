package io.github.highverve.villagesrebuilt.ui;

import io.github.highverve.villagesrebuilt.DeliveryChestMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

/**
 * The Delivery Chest's screen: a crimson-and-gold panel of its own for the 3x3, over the player's inventory as the
 * resource pack draws it (the lower part of the dispenser's screen).
 */
public final class DeliveryChestScreen extends AbstractContainerScreen<DeliveryChestMenu> {
    private static final ResourceLocation PANEL = ResourceLocation.fromNamespaceAndPath("villages_rebuilt",
            "textures/gui/delivery_chest.png");
    private static final ResourceLocation INVENTORY = ResourceLocation.withDefaultNamespace("textures/gui/container/dispenser.png");
    /** Where the chest's panel ends and the inventory starts. */
    private static final int SPLIT = 76;

    public static void register(RegisterMenuScreensEvent e) {
        e.register(DeliveryChestMenu.TYPE.get(), DeliveryChestScreen::new);
        // the chest shows open (its own icon) while its screen is up
        net.minecraft.client.renderer.item.ItemProperties.register(io.github.highverve.villagesrebuilt.ModItems.DELIVERY_CHEST.get(),
                ResourceLocation.fromNamespaceAndPath("villages_rebuilt", "open"), (stack, level, who, seed) -> isOpen(stack) ? 1 : 0);
    }

    /** Is this the chest whose screen is open? */
    static boolean isOpen(net.minecraft.world.item.ItemStack stack) {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (!(mc.screen instanceof DeliveryChestScreen s) || mc.player == null) {
            return false;
        }
        int i = s.getMenu().shownSlot;
        return i >= 0 && i < mc.player.getInventory().getContainerSize() && mc.player.getInventory().getItem(i) == stack;
    }

    /** The back arrow, top left: where it sits, and its size. */
    private static final int BACK_X = 6, BACK_Y = 5, BACK_W = 9, BACK_H = 8;

    private boolean overBack(double mx, double my) {
        return mx >= leftPos + BACK_X && mx < leftPos + BACK_X + BACK_W && my >= topPos + BACK_Y && my < topPos + BACK_Y + BACK_H;
    }

    /** Back to the inventory the chest was opened from (Escape still closes everything). */
    private void back() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        onClose();
        if (mc.player == null || mc.gameMode == null) {
            return;
        }
        if (mc.gameMode.hasInfiniteItems()) {
            mc.setScreen(new net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen(mc.player,
                    mc.player.connection.enabledFeatures(), mc.options.operatorItemsTab().get() && mc.player.canUseGameMasterBlocks()));
        } else {
            mc.setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(mc.player));
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0 && overBack(mx, my)) {
            back();
            return true;
        }
        if (button == 1 && hoveredSlot != null && hoveredSlot.getItem().is(io.github.highverve.villagesrebuilt.ModItems.DELIVERY_CHEST.get())) {
            back(); // right-clicking a chest closes this one, as right-clicking opened it
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    public DeliveryChestScreen(DeliveryChestMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        imageWidth = 176;
        imageHeight = 166;
    }

    @Override
    protected void init() {
        super.init();
        titleLabelX = (imageWidth - font.width(title)) / 2;
        titleLabelY = 5;
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        renderTooltip(g, mx, my);
    }

    @Override
    protected void renderBg(GuiGraphics g, float pt, int mx, int my) {
        int x = leftPos, y = topPos;
        g.blit(INVENTORY, x, y + SPLIT, 0, SPLIT, imageWidth, imageHeight - SPLIT);
        g.blit(PANEL, x, y, 0, 0, imageWidth, SPLIT, 256, 256);
        // the back arrow, drawn pixel by pixel: a left-pointing head and a shaft, gold as the latch (brighter when hovered)
        int col = overBack(mx, my) ? 0xFFFFF0A0 : 0xFFE0A030, shade = 0xFF3A1010;
        int ax = x + BACK_X, ay = y + BACK_Y;
        for (int pass = 0; pass < 2; pass++) {
            int o = pass == 0 ? 1 : 0, c = pass == 0 ? shade : col;
            for (int i = 0; i < 4; i++) {
                g.fill(ax + i + o, ay + 3 - i + o, ax + i + 1 + o, ay + 4 + i + o, c); // the head
            }
            g.fill(ax + 3 + o, ay + 3 + o, ax + BACK_W - 1 + o, ay + 4 + o, c); // the shaft
        }
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mx, int my) {
        g.drawString(font, title, titleLabelX, titleLabelY, 0xFFE070, true); // gold, as the latch
    }
}
