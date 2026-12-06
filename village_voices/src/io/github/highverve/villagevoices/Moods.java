package io.github.highverve.villagevoices;

import io.github.highverve.actiontext.ActionTextApi;
import io.github.highverve.villagesrebuilt.VillagesRebuiltApi;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;

/**
 * Regard you can see without talking: villagers who like you greet you as you pass, ones who don't mutter. Canned
 * lines only (no AI), now and then.
 */
final class Moods {
    private static final Random RNG = new Random();
    private static final Map<UUID, Integer> REGARD = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> NEXT = new HashMap<>();
    private static final String[] FRIENDLY = {"Hello, %s!", "Good to see you, %s!", "Oh, hello %s!", "Hey there!",
            "Hello again, %s!", "Hi there, %s!", "Nice to see you about, %s."};
    private static final String[] FRIENDLY_KID = {"Hi, %s!", "Wanna play, %s?", "Hehe! Hi!", "Hiii!",
            "%s! Over here!"};
    private static final String[] FRIENDLY_GUARD = {"%s.", "All quiet, %s.", "Mm. %s.", "Stay safe, %s."};
    /** "~" is the villager's own catch-word. */
    private static final String[] UNFRIENDLY = {"~", "~ Not you again.", "~", "Keep walking.", "~ Go away.",
            "Not you again."};
    private static final String[] UNFRIENDLY_GUARD = {"I've got my eye on you.", "Watch yourself.", "~",
            "Move along."};
    private static int tick;

    private Moods() {
    }

    static void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null || mc.isPaused()) {
            return;
        }
        tick++;
        if (tick % 40 == 0) {
            refresh(mc); // regard and title, which talk uses too
        }
        if (!VoicesSettings.get().moodBubbles || !ActionTextApi.enabled()) {
            return;
        }
        if (tick % 10 != 0) {
            return;
        }
        long now = ActionTextApi.tickNow();
        for (Mob m : mc.level.getEntitiesOfClass(Mob.class, mc.player.getBoundingBox().inflate(5),
                m -> m.isAlive() && !m.isSleeping() && Life.acts(m) && Persona.speaksWords(m))) {
            Integer r = REGARD.get(m.getUUID());
            if (r == null || now < NEXT.getOrDefault(m.getUUID(), 0L) || ActionTextApi.hasBubble(m)
                    || Chatter.isInConversation(m) || !Sight.sees(mc.player, m)) {
                continue;
            }
            NEXT.put(m.getUUID(), now + 20 * (90 + RNG.nextInt(120)));
            boolean guard = Life.isGuard(m);
            String[] lines;
            if (r >= 25) {
                lines = guard ? FRIENDLY_GUARD : m.isBaby() ? FRIENDLY_KID : FRIENDLY;
            } else if (r <= -25) {
                lines = guard ? UNFRIENDLY_GUARD : UNFRIENDLY;
            } else {
                continue;
            }
            if (RNG.nextInt(100) >= 45) {
                continue;
            }
            Persona p = Persona.of(m);
            String user = mc.player.getName().getString();
            String name = Names.known(m, Memory.get(p.uuid, p.name), user);
            if (!title.isEmpty()) {
                name = title + " " + user; // everyone knows the village's Advisor, Marshal...
            }
            String line = String.format(lines[RNG.nextInt(lines.length)], name == null ? "traveler" : name);
            if (line.startsWith("~")) {
                line = (Voice.sound(p) + line.substring(1)).trim();
            }
            ActionTextApi.flash(m, Character.toUpperCase(line.charAt(0)) + line.substring(1), 60);
        }
    }

    /** Fetches regard for the mobs around the player from the server, every couple of seconds. */
    /** The player's title where they are ("Advisor"), or empty. */
    private static volatile String title = "";

    static String title() {
        return title;
    }

    private static void refresh(Minecraft mc) {
        IntegratedServer srv = Life.srv();
        if (srv == null) {
            return;
        }
        UUID pid = mc.player.getUUID();
        var dim = mc.level.dimension();
        srv.execute(() -> {
            ServerPlayer p = srv.getPlayerList().getPlayer(pid);
            ServerLevel l = srv.getLevel(dim);
            if (p == null || l == null) {
                return;
            }
            for (Mob m : l.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(10), Life::acts)) {
                REGARD.put(m.getUUID(), VillagesRebuiltApi.regard(m, p));
            }
            String t = VillagesRebuiltApi.address(p);
            title = t == null ? "" : t;
            if (REGARD.size() > 400) {
                REGARD.clear();
            }
        });
    }
}
