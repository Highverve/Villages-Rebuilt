package io.github.highverve.villagesrebuilt;

import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.TradeWithVillagerEvent;

/**
 * The Elder's tools for sale when the Elder has no job. Minecraft closes a jobless villager's trade screen at once, so
 * this opens one of its own over the Elder's offers. A sale still counts as a trade with the Elder (the treasury,
 * a bought stake's commission).
 */
final class ElderShop implements Merchant {
    private final Villager elder;
    private Player trading;

    private ElderShop(Villager elder) {
        this.elder = elder;
    }

    /** Opens the Elder's tools for this player. */
    static void open(Villager elder, Player p) {
        new ElderShop(elder).openTradingScreen(p, elder.getDisplayName(), 1);
    }

    @Override
    public void setTradingPlayer(Player p) {
        trading = p;
    }

    @Override
    public Player getTradingPlayer() {
        return trading;
    }

    @Override
    public MerchantOffers getOffers() {
        return elder.getOffers();
    }

    @Override
    public void overrideOffers(MerchantOffers offers) {
    }

    @Override
    public void notifyTrade(MerchantOffer offer) {
        offer.increaseUses();
        elder.playSound(SoundEvents.VILLAGER_YES, 1f, 1f);
        if (trading != null) {
            NeoForge.EVENT_BUS.post(new TradeWithVillagerEvent(trading, offer, elder));
        }
    }

    @Override
    public void notifyTradeUpdated(ItemStack stack) {
    }

    @Override
    public int getVillagerXp() {
        return 0;
    }

    @Override
    public void overrideXp(int xp) {
    }

    @Override
    public boolean showProgressBar() {
        return false;
    }

    @Override
    public SoundEvent getNotifyTradeSound() {
        return SoundEvents.VILLAGER_YES;
    }

    @Override
    public boolean isClientSide() {
        return elder.level().isClientSide();
    }
}
