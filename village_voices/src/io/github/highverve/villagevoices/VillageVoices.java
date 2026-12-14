package io.github.highverve.villagevoices;

import io.github.highverve.villagesrebuilt.VillagesRebuiltApi;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientChatEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Village Voices: talk to villagers and named mobs through chat ("@Name ..."), answered by a local AI model with
 * memory and awareness of the world. Lines appear through Action Text; actions go through Villages: Rebuilt.
 */
@Mod(value = VillageVoices.MODID, dist = Dist.CLIENT)
public final class VillageVoices {
    public static final String MODID = "village_voices";
    public static final Logger LOG = LoggerFactory.getLogger(MODID);
    /**
     * Is Villages: Rebuilt installed? It's optional: without it villagers still talk and remember, but have no feelings
     * about the player to go on and can't act on what's said. Every call into it is behind this.
     */
    public static final boolean VR = net.neoforged.fml.ModList.get().isLoaded("villages_rebuilt");

    public VillageVoices(IEventBus modBus, net.neoforged.fml.ModContainer container) {
        VoicesSettings.load();
        // the Config button in the Mods list
        container.registerExtensionPoint(net.neoforged.neoforge.client.gui.IConfigScreenFactory.class,
                (mod, parent) -> new VoicesConfigScreen(parent));
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(EventPriority.NORMAL, false, ScreenEvent.Init.Post.class, Talk::onScreenInit);
        bus.addListener(EventPriority.HIGH, false, ClientChatEvent.class, Talk::onChat);
        bus.addListener(EventPriority.NORMAL, false, ClientTickEvent.Post.class, e -> Chatter.tick(Minecraft.getInstance()));
        bus.addListener(EventPriority.NORMAL, false, ClientTickEvent.Post.class, e -> Talk.tickTyping(Minecraft.getInstance()));
        bus.addListener(EventPriority.NORMAL, false, ClientTickEvent.Post.class, e -> Moods.tick(Minecraft.getInstance()));
        bus.addListener(EventPriority.NORMAL, false, ClientTickEvent.Post.class, e -> Reactions.tick(Minecraft.getInstance()));
        // integrated server (singleplayer): deaths, nearby structures and residents
        bus.addListener(EventPriority.NORMAL, false, LivingDeathEvent.class, WorldFacts::onDeath);
        bus.addListener(EventPriority.NORMAL, false, ServerStartedEvent.class, WorldFacts::onServerStarted);
        bus.addListener(EventPriority.NORMAL, false, ServerStoppedEvent.class, WorldFacts::onServerStopped);
        bus.addListener(EventPriority.NORMAL, false, ServerTickEvent.Post.class, WorldFacts::onServerTick);
        if (VR) {
            VillagesRebuiltApi.setListener(Reactions::onEvent);
            VillagesRebuiltApi.setCatchWords(m -> Voice.ownSound(m.getUUID())); // the talk box's "Hrm." and "Pah!"
            VillagesRebuiltApi.setArguer(VoteSpeech::argue); // arguments to a villager about a vote, judged
            VillagesRebuiltApi.setWriter(Books::write); // the librarian's books
            VillagesRebuiltApi.setAsker(new VillagesRebuiltApi.Asker() { // the talk box's "Talk" reply
                @Override
                public boolean available(net.minecraft.world.entity.Mob mob) {
                    return Ai.enabled() && Persona.talkable(mob);
                }

                @Override
                public boolean ask(net.minecraft.world.entity.Mob mob, String said) {
                    return Talk.ask(mob, said);
                }

                @Override
                public boolean ask(net.minecraft.world.entity.Mob mob, String said, String heard) {
                    Talk.heard(mob, heard);
                    return Talk.ask(mob, said);
                }

                @Override
                public boolean thinking(net.minecraft.world.entity.Mob mob) {
                    return Talk.thinking(mob);
                }
            });
        }
    }
}
