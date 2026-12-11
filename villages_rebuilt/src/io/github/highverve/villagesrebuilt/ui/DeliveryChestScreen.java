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
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mx, int my) {
        g.drawString(font, title, titleLabelX, titleLabelY, 0xFFE070, true); // gold, as the latch
    }
}
