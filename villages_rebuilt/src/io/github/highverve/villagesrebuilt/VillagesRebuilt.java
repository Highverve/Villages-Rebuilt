package io.github.highverve.villagesrebuilt;

import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingConversionEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Villages: Rebuilt: villagers with a bit of a will of their own. They like or dislike you (regard), forgive accidental
 * hits during fights, accept gifts, follow / stay / go home / guide when asked, take up the arms of fallen guards,
 * and have children now and then. All server-side; Village Voices lets them talk about it.
 */
@Mod(VillagesRebuilt.MODID)
public final class VillagesRebuilt {
    public static final String MODID = "villages_rebuilt";
    public static final Logger LOG = LoggerFactory.getLogger(MODID);

    public VillagesRebuilt(IEventBus modBus, net.neoforged.fml.ModContainer container) {
        LifeSettings.load();
        ModItems.register(modBus);
        ModEffects.register(modBus);
        modBus.addListener(net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent.class,
                io.github.highverve.villagesrebuilt.ui.Net::register);
        Settlements.init();
        Ledger.init();
        Paths.init();
        Palisades.init();
        Signs.init();
        Auxiliary.init();
        Works.init();
        Recruits.init();
        Targets.init();
        Dialogue.init();
        if (net.neoforged.fml.loading.FMLEnvironment.dist.isClient()) {
            io.github.highverve.villagesrebuilt.ui.Net.clientSetup();
            modBus.addListener(net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent.class,
                    io.github.highverve.villagesrebuilt.ui.Net::keys);
            io.github.highverve.villagesrebuilt.ui.VillagesRebuiltSettingsScreen.register(container); // the Mods list's Config button
            modBus.addListener(net.neoforged.neoforge.client.event.RegisterMenuScreensEvent.class,
                    io.github.highverve.villagesrebuilt.ui.DeliveryChestScreen::register);
            modBus.addListener(net.neoforged.fml.event.lifecycle.FMLClientSetupEvent.class,
                    e -> e.enqueueWork(io.github.highverve.villagesrebuilt.ui.Net::clientItems));
            modBus.addListener(net.neoforged.fml.event.lifecycle.FMLClientSetupEvent.class,
                    e -> io.github.highverve.villagesrebuilt.ui.ClientUi.quietTalkers());
        }
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(net.neoforged.neoforge.event.AddReloadListenerEvent.class, e -> {
            e.addListener(Traders.loader());
            e.addListener(TraderSets.loader());
        });
        bus.addListener(EventPriority.HIGH, false, net.neoforged.neoforge.event.ServerChatEvent.class, ChatAnswers::onChat);
        bus.addListener(net.neoforged.neoforge.event.RegisterCommandsEvent.class, ChatAnswers::onCommands);
        bus.addListener(EventPriority.HIGHEST, false, PlayerInteractEvent.RightClickBlock.class, Votes::onRightClickBell);
        bus.addListener(EventPriority.LOWEST, false, PlayerInteractEvent.RightClickBlock.class, Ledger::onClientBell);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.RightClickBlock.class, Keys::onRightClickBell);
        bus.addListener(EventPriority.NORMAL, false, PlayerInteractEvent.RightClickBlock.class, Ledger::onRightClickBell);
        bus.addListener(EventPriority.NORMAL, false, LivingDropsEvent.class, Keys::onDrops);
        bus.addListener(EventPriority.NORMAL, false,
                net.neoforged.neoforge.event.entity.player.PlayerContainerEvent.Close.class, Heists::onClose);
        bus.addListener(EventPriority.HIGH, false, LivingIncomingDamageEvent.class, Forgive::onIncomingDamage);
        bus.addListener(EventPriority.NORMAL, false, LivingIncomingDamageEvent.class, Livestock::onIncoming);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.EntityInteract.class, Gifts::onInteract);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.EntityInteract.class, Crimes::onInteract);
        bus.addListener(EventPriority.LOW, false,
                net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent.class, Crimes::onTarget);
        bus.addListener(EventPriority.NORMAL, false, LivingDeathEvent.class, Zombies.deferred(Crimes::onDeath));
        bus.addListener(EventPriority.NORMAL, false, LivingDropsEvent.class, Gifts::onDrops);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.entity.living.BabyEntitySpawnEvent.class,
                Livestock::onBaby);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post.class,
                Livestock::onHurt);
        bus.addListener(EventPriority.NORMAL, false, LivingDeathEvent.class, Livestock::onDeath);
        bus.addListener(EventPriority.NORMAL, false, LivingDeathEvent.class, Traders::onDeath);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.entity.living.MobDespawnEvent.class,
                Livestock::onDespawn);
        bus.addListener(EventPriority.LOW, false, net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Pre.class,
                Jails::onDamage);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.level.BlockEvent.BreakEvent.class,
                Jails::onBreak);
        bus.addListener(EventPriority.HIGH, false, net.neoforged.neoforge.event.level.BlockEvent.BreakEvent.class,
                Scaffolds::onBreak);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.level.ExplosionEvent.Detonate.class,
                Scaffolds::onExplode);
        bus.addListener(EventPriority.NORMAL, false, LivingDeathEvent.class, Zombies.deferred(Jails::onDeath));
        bus.addListener(EventPriority.LOW, false, net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Pre.class,
                Jails::onMobDamage);
        bus.addListener(EventPriority.HIGH, false, net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent.class,
                Jails::onTarget);
        bus.addListener(EventPriority.LOW, false, LivingDropsEvent.class, Jails::onDrops);
        bus.addListener(EventPriority.LOW, false, LivingDropsEvent.class, Targets::onDrops);
        bus.addListener(EventPriority.NORMAL, false, LivingDropsEvent.class, GuardWeapons::onDrops);
        bus.addListener(EventPriority.NORMAL, false, LivingConversionEvent.Post.class, Gifts::onConverted);
        bus.addListener(EventPriority.LOW, false, LivingConversionEvent.Post.class, Zombies::onConverted);
        bus.addListener(EventPriority.NORMAL, false, LivingDeathEvent.class, Zombies.deferred(Regard::onDeath));
        bus.addListener(EventPriority.NORMAL, false, LivingDeathEvent.class, Zombies.deferred(NightWatch::onDeath));
        bus.addListener(EventPriority.NORMAL, false, LivingDeathEvent.class, Zombies.deferred(Events::onDeath));
        bus.addListener(EventPriority.LOW, false, LivingDeathEvent.class, Zombies.deferred(Threats::onDeath));
        bus.addListener(EventPriority.NORMAL, false, LivingDeathEvent.class, Zombies.deferred(Roles::onDeath));
        bus.addListener(EventPriority.NORMAL, false,
                net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post.class, Threats::onHurt);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.entity.item.ItemTossEvent.class,
                Litter::onToss);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.entity.player.PlayerWakeUpEvent.class,
                Homes::onWake);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.entity.living.BabyEntitySpawnEvent.class,
                Family::onBaby);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.entity.living.BabyEntitySpawnEvent.class,
                Membership::onBaby);
        bus.addListener(EventPriority.HIGHEST, false, net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class,
                Migrate::onJoin);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class,
                Conversions::onJoin);
        bus.addListener(EventPriority.HIGH, false, net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class,
                Zombies::onJoin);
        bus.addListener(EventPriority.HIGH, false, net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class,
                Traders::onJoin);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent.class,
                Traders::onLeave);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent.class,
                Notices::onLeave);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.entity.player.TradeWithVillagerEvent.class,
                e -> {
                    if (e.getAbstractVillager() instanceof net.minecraft.world.entity.npc.WanderingTrader wt && !wt.level().isClientSide()) {
                        Traders.meet(wt, e.getEntity());
                    }
                });
        bus.addListener(EventPriority.LOW, false, net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class,
                Gender::onJoin);
        bus.addListener(EventPriority.HIGH, false, net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class,
                GuardWeapons::onShot);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class,
                Hazards::onJoin);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent.class,
                Theft::onPlace);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent.class,
                Vandalism::onPlace);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent.class,
                SignVandal::onPlace);
        bus.addListener(EventPriority.LOWEST, false, PlayerInteractEvent.RightClickBlock.class, SignVandal::onRightClick);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.level.BlockEvent.BreakEvent.class,
                Vandalism::onBreak);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.level.BlockEvent.BreakEvent.class,
                Theft::onBreak);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.level.BlockEvent.BreakEvent.class,
                Crimes::onBreak);
        bus.addListener(EventPriority.LOWEST, false, PlayerInteractEvent.RightClickBlock.class, Theft::onRightClick);
        bus.addListener(EventPriority.LOW, false, PlayerInteractEvent.RightClickBlock.class, Arson::onRightClick);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.RightClickBlock.class, Builds::onUseStake);
        bus.addListener(EventPriority.HIGHEST, false, PlayerInteractEvent.RightClickBlock.class, Auxiliary::onRightClickBlock);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.RightClickItem.class, Auxiliary::onRightClickItem);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.RightClickItem.class, Builds::onUseStakeAir);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.RightClickItem.class, Surveys::onUse);
        bus.addListener(EventPriority.HIGHEST, false, PlayerInteractEvent.RightClickBlock.class, Paths::onRightClickBlock);
        bus.addListener(EventPriority.HIGHEST, false, PlayerInteractEvent.RightClickBlock.class, Palisades::onRightClickBlock);
        bus.addListener(EventPriority.HIGHEST, false, PlayerInteractEvent.RightClickBlock.class, Works::onRightClickBlock);
        bus.addListener(EventPriority.HIGHEST, false, PlayerInteractEvent.RightClickBlock.class, Works::onHammer);
        bus.addListener(EventPriority.HIGHEST, false, PlayerInteractEvent.RightClickBlock.class, Recruits::onRightClickBlock);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.entity.player.TradeWithVillagerEvent.class,
                Treasury::onTrade);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.entity.player.TradeWithVillagerEvent.class,
                Builds::onTrade);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.RightClickItem.class, Palisades::onRightClickItem);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.RightClickItem.class, Works::onRightClickItem);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.RightClickItem.class, Works::onHammerAir);
        bus.addListener(EventPriority.NORMAL, false, PlayerInteractEvent.EntityInteract.class, Works::onInteract);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.RightClickItem.class, Paths::onRightClickItem);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.RightClickItem.class, Recruits::onRightClickItem);
        bus.addListener(EventPriority.NORMAL, false, PlayerInteractEvent.EntityInteract.class, Paths::onInteract);
        bus.addListener(EventPriority.LOWEST, false, PlayerInteractEvent.EntityInteract.class, Dialogue::onInteract);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.RightClickBlock.class, Settlements::onUseCharter);
        bus.addListener(Settlements::onWandererTrades);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent.class,
                Crops::onPlace);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent.class,
                Service::onPlace);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.level.BlockEvent.BreakEvent.class,
                Crops::onBreak);
        bus.addListener(EventPriority.LOWEST, false,
                net.neoforged.neoforge.event.level.BlockEvent.FarmlandTrampleEvent.class, Crops::onTrample);
        bus.addListener(EventPriority.NORMAL, false, LivingDeathEvent.class, Zombies.deferred(Service::onKill));
        // LOW: before Vandalism/Crops (LOWEST) forget which blocks the player placed
        bus.addListener(EventPriority.LOW, false, net.neoforged.neoforge.event.level.BlockEvent.BreakEvent.class,
                Repairs::onBreak);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent.class,
                Repairs::onPlace);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.level.ExplosionEvent.Detonate.class,
                Repairs::onExplode);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.VanillaGameEvent.class,
                Repairs::onGameEvent);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.level.BlockEvent.NeighborNotifyEvent.class,
                Repairs::onNeighbor);
        bus.addListener(EventPriority.NORMAL, false,
                net.neoforged.neoforge.event.entity.player.PlayerContainerEvent.Open.class, Theft::onOpen);
        bus.addListener(EventPriority.LOW, false,
                net.neoforged.neoforge.event.entity.player.PlayerContainerEvent.Open.class, Calendar::onOpen);
        bus.addListener(EventPriority.LOWEST, false, net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent.class,
                Calendar::onPlace);
        bus.addListener(EventPriority.NORMAL, false,
                net.neoforged.neoforge.event.entity.player.PlayerContainerEvent.Close.class, Theft::onClose);
        bus.addListener(EventPriority.NORMAL, false, net.neoforged.neoforge.event.tick.PlayerTickEvent.Post.class, e -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp && sp.tickCount % 40 == 7) {
                ModItems.upgradeInventory(sp);
            }
        });
        bus.addListener(EventPriority.LOW, false, net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class, RaidWatch::onJoin);
        bus.addListener(net.neoforged.neoforge.event.entity.living.MobEffectEvent.Applicable.class, Omens::onApplicable);
        bus.addListener(net.neoforged.neoforge.event.entity.living.MobEffectEvent.Added.class, Omens::onAdded);
        bus.addListener(EventPriority.NORMAL, false, ServerTickEvent.Post.class, e -> {
            timed("Builds.hammerTick", () -> Builds.hammerTick(e.getServer()));
            timed("Outlines.tick", () -> Outlines.tick(e.getServer()));
            timed("Recruits.tick", () -> Recruits.tick(e.getServer()));
            timed("Rank.tick", () -> Rank.tick(e.getServer()));
            timed("Laws.tick", () -> Laws.tick(e.getServer()));
            timed("SignVandal.tick", () -> SignVandal.tick(e.getServer()));
            timed("Yield.tick", () -> Yield.tick(e.getServer()));
            timed("Heists.tick", () -> Heists.tick(e.getServer()));
            timed("Roles.tick", () -> Roles.tick(e.getServer()));
            timed("Votes.tick", () -> Votes.tick(e.getServer()));
            timed("Expeditions.tick", () -> Expeditions.tick(e.getServer()));
            timed("Signs.tick", () -> Signs.tick(e.getServer()));
            timed("Seals.tick", () -> Seals.tick(e.getServer()));
            timed("Watch.tick", () -> Watch.tick(e.getServer()));
            timed("Standing.waystoneTick", () -> Standing.waystoneTick(e.getServer()));
            timed("VillageTitles.tick", () -> VillageTitles.tick(e.getServer()));
            timed("Stuck.tick", () -> Stuck.tick(e.getServer()));
            timed("Zombies.tick", Zombies::tick);
            timed("Builds.palisadeTick", () -> Builds.palisadeTick(e.getServer()));
            timed("LifeState.flushTick", () -> LifeState.flushTick(e.getServer()));
        });
        bus.addListener(EventPriority.NORMAL, false, ServerStartedEvent.class, LifeState::onServerStarted);
        bus.addListener(EventPriority.LOW, false, ServerStartedEvent.class, e -> Recruits.warm(e.getServer()));
        bus.addListener(EventPriority.NORMAL, false, ServerStoppedEvent.class, e -> {
            LifeState.onServerStopped(e);
            Holds.clear();
            Dialogue.clear();
            Summons.clear();
            Kids.clear();
            NightWatch.clear();
            Escort.clear();
            Litter.clear();
            Votes.clear();
            Expeditions.clear();
            Signs.clear();
            Seals.clear();
            Watch.clear();
            Calendar.clear();
            Trespass.clear();
            Appearance.clear();
            Social.clear();
            Repairs.clear();
            Fires.clear();
            Builds.clear();
            VillageTitles.clear();
            Stuck.clear();
            Paths.clear();
            Works.clear();
            Outlines.clear();
            Recruits.clear();
            Palisades.clear();
            Storehouse.clear();
            Heists.clear();
            Auxiliary.clear();
            Threats.clear();
            Hordes.clear();
            Maps.clear();
            Closed.clear();
            Omens.clear();
            RaidWatch.clear();
            Scaffolds.clear();
            GolemMending.clear();
            Neighbours.clear();
            Crowd.clear();
            Crimes.clearBells();
            Crops.clear();
            Orders.clear();
            Guards.clear();
            Livestock.clear();
        });
        bus.addListener(EventPriority.NORMAL, false, ServerTickEvent.Post.class, e -> {
            timed("Holds.tick", () -> Holds.tick(e.getServer()));
            timed("Dialogue.tick", () -> Dialogue.tick(e.getServer()));
            timed("Paths.tick", () -> Paths.tick(e.getServer()));
            timed("Works.tick", () -> Works.tick(e.getServer()));
            timed("Threats.tick", () -> Threats.tick(e.getServer()));
            timed("Hordes.tick", () -> Hordes.tick(e.getServer()));
            timed("Tolls.tick", () -> Tolls.tick(e.getServer()));
            timed("Closed.tick", () -> Closed.tick(e.getServer()));
            timed("Omens.tick", () -> Omens.tick(e.getServer()));
            timed("RaidWatch.tick", () -> RaidWatch.tick(e.getServer()));
            timed("Livestock.tick", () -> Livestock.tick(e.getServer()));
            timed("Maps.tick", () -> Maps.tick(e.getServer()));
            timed("Scaffolds.tick", () -> Scaffolds.tick(e.getServer()));
            timed("Orders.tick", () -> Orders.tick(e.getServer()));
            timed("Gifts.tick", () -> Gifts.tick(e.getServer()));
            timed("Guards.tick", () -> Guards.tick(e.getServer()));
            timed("GuardWeapons.tick", () -> GuardWeapons.tick(e.getServer()));
            timed("Armory.tick", () -> Armory.tick(e.getServer()));
            timed("Workshops.tick", () -> Workshops.tick(e.getServer()));
            timed("Family.tick", () -> Family.tick(e.getServer()));
            timed("Notices.tick", () -> Notices.tick(e.getServer()));
            timed("VillageBells.tick", () -> VillageBells.tick(e.getServer()));
            timed("MarketBuying.tick", () -> MarketBuying.tick(e.getServer()));
            timed("BellCall.tick", () -> BellCall.tick(e.getServer()));
            timed("GolemMending.tick", () -> GolemMending.tick(e.getServer()));
            timed("Births.tick", () -> Births.tick(e.getServer()));
            timed("Requests.tick", () -> Requests.tick(e.getServer()));
            timed("Crimes.tick", () -> Crimes.tick(e.getServer()));
            timed("Jails.tick", () -> Jails.tick(e.getServer()));
            timed("Crimes.escort", () -> Crimes.escort(e.getServer()));
            timed("Targets.tick", () -> Targets.tick(e.getServer()));
            timed("Healing.tick", () -> Healing.tick(e.getServer()));
            timed("Summons.tick", () -> Summons.tick(e.getServer()));
            timed("Kids.tick", () -> Kids.tick(e.getServer()));
            timed("Homes.tick", () -> Homes.tick(e.getServer()));
            timed("NightWatch.tick", () -> NightWatch.tick(e.getServer()));
            timed("Illness.tick", () -> Illness.tick(e.getServer()));
            timed("Events.tick", () -> Events.tick(e.getServer()));
            timed("Events.hold", () -> Events.hold(e.getServer()));
            timed("Escort.tick", () -> Escort.tick(e.getServer()));
            timed("Litter.tick", () -> Litter.tick(e.getServer()));
            timed("Disposal.tick", () -> Disposal.tick(e.getServer()));
            timed("Calendar.tick", () -> Calendar.tick(e.getServer()));
            timed("Trespass.tick", () -> Trespass.tick(e.getServer()));
            timed("Rentals.tick", () -> Rentals.tick(e.getServer()));
            timed("Lights.tick", () -> Lights.tick(e.getServer()));
            timed("Service.tick", () -> Service.tick(e.getServer()));
            timed("Appearance.tick", () -> Appearance.tick(e.getServer()));
            timed("Social.tick", () -> Social.tick(e.getServer()));
            timed("Lost.tick", () -> Lost.tick(e.getServer()));
            timed("Lost.notice", () -> Lost.notice(e.getServer()));
            timed("Repairs.tick", () -> Repairs.tick(e.getServer()));
            timed("Fires.tick", () -> Fires.tick(e.getServer()));
            timed("Builds.tick", () -> Builds.tick(e.getServer()));
            timed("Builds.hold", () -> Builds.hold(e.getServer()));
            timed("Crowd.tick", () -> Crowd.tick(e.getServer()));
            timed("Houses.tick", () -> Houses.tick(e.getServer()));
            timed("Settlements.tick", () -> Settlements.tick(e.getServer()));
            timed("DoorSnow.tick", () -> DoorSnow.tick(e.getServer()));
            timed("Militia.tick", () -> Militia.tick(e.getServer()));
            timed("Crowd.showTick", () -> Crowd.showTick(e.getServer()));
        });
    }

    private static long lastSlowLog;

    /** Runs one of the mod's tick systems, and notes it in the log when it holds the server up (a few times a minute at most). */
    private static void timed(String name, Runnable r) {
        long t0 = System.nanoTime();
        r.run();
        long ms = (System.nanoTime() - t0) / 1_000_000;
        if (ms >= 40) {
            long now = System.currentTimeMillis();
            if (now - lastSlowLog > 5000) {
                lastSlowLog = now;
                LOG.warn("[villages_rebuilt] Slow tick: {} took {} ms", name, ms);
            }
        }
    }
}
