package io.github.highverve.villagevoices;

import io.github.highverve.villagesrebuilt.VillagesRebuiltApi;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Reading a yes or a no: "@vote ..." at a village vote, and the Elder's answer to a villager asking for one. Plain
 * words (aye, yes, nay, no...) are read at once; anything else goes to the model, on a lane of its own so it never
 * waits behind villagers' chatter, asked only "yes, no, or unclear?" with nothing else to read.
 */
final class VoteSpeech {
    private VoteSpeech() {
    }

    private static final ExecutorService FAST = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "village_voices-vote");
        t.setDaemon(true);
        return t;
    });

    private static final String YES = "yes|yea|yeah|yep|aye|ay|for|agree|agreed|approve|approved|accept|allow|allowed|"
            + "sure|ok|okay|fine|absolutely|certainly|indeed|y|support|granted|go ahead";
    private static final String NO = "no|nay|nope|nah|against|disagree|deny|denied|reject|refuse|never|veto|n|oppose|"
            + "decline|declined";

    /** 1 yes, -1 no, 0 when plain words don't settle it. */
    static int plain(String said) {
        String s = said.toLowerCase(Locale.ROOT).replaceAll("[^a-z' ]", " ").trim().replaceAll("\\s+", " ");
        if (s.isEmpty()) {
            return 0;
        }
        boolean y = s.matches("(?:.* )?(?:" + YES + ")(?: .*)?"), n = s.matches("(?:.* )?(?:" + NO + ")(?: .*)?");
        if (s.matches(".*\\b(not|don't|dont|won't|wont|can't|cant|isn't)\\b.*")) {
            return 0; // "not for it", "don't allow": let the model read it
        }
        return y == n ? 0 : y ? 1 : -1;
    }

    /**
     * Reads a yes or a no, the model helping when it must. The answer comes on the server thread in singleplayer, or
     * on the client thread when playing on a server (where it's sent on with {@link #send}).
     */
    static void read(String said, IntConsumer then) {
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer srv = mc.getSingleplayerServer();
        java.util.concurrent.Executor on = srv != null ? srv : mc;
        int quick = plain(said);
        if (quick != 0 || !Ai.enabled()) {
            on.execute(() -> then.accept(quick));
            return;
        }
        CompletableFuture.supplyAsync(() -> {
            try {
                String r = Ai.now(List.of(new Ai.Msg("system", "Decide whether the message says YES (agrees, approves,"
                        + " is for it) or NO (disagrees, refuses, is against it). Reply with exactly one word: YES, NO,"
                        + " or UNCLEAR."), new Ai.Msg("user", said)), 4);
                String w = r.toUpperCase(Locale.ROOT);
                return w.startsWith("YES") ? 1 : w.startsWith("NO") ? -1 : 0;
            } catch (Exception e) {
                return 0;
            }
        }, FAST).thenAccept(v -> on.execute(() -> then.accept(v)));
    }

    /** Playing on a server (not this computer's own world)? Then answers go to it as a /villagesrebuilt command. */
    private static boolean remote() {
        Minecraft mc = Minecraft.getInstance();
        return mc.getSingleplayerServer() == null && mc.getConnection() != null;
    }

    /** Sends an answer, already read, to the server (Villages: Rebuilt answers it in chat). Client thread. */
    private static void send(String args) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getConnection() != null) {
            mc.getConnection().sendCommand("villagesrebuilt " + args);
        }
    }

    private static void tell(String msg, ChatFormatting c) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player != null && msg != null) {
                mc.player.displayClientMessage(Component.literal(msg).withStyle(c), false);
            }
        });
    }

    /** "@vote ...": the player's vote at the bell. */
    static void vote(String said) {
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer srv = mc.getSingleplayerServer();
        if (mc.player != null && remote()) {
            if (plain(said) == 0 && Ai.enabled()) {
                send("vote thinking");
            }
            read(said, v -> send("vote " + v));
            return;
        }
        if (mc.player == null || srv == null) {
            return;
        }
        UUID id = mc.player.getUUID();
        if (plain(said) == 0 && Ai.enabled()) {
            srv.execute(() -> {
                ServerPlayer p = srv.getPlayerList().getPlayer(id);
                if (p != null) {
                    VillagesRebuiltApi.voteThinking(p);
                }
            });
        }
        read(said, v -> {
            ServerPlayer p = srv.getPlayerList().getPlayer(id);
            if (p != null) {
                tell(VillagesRebuiltApi.vote(p, v), v == 0 ? ChatFormatting.GRAY : ChatFormatting.YELLOW);
            }
        });
    }

    /** "@jail ...": a jailed player's answer to their fines being read; pay or refuse. */
    static void jail(String said) {
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer srv = mc.getSingleplayerServer();
        boolean remote = mc.player != null && remote();
        if (mc.player == null || srv == null && !remote) {
            return;
        }
        UUID id = mc.player.getUUID();
        String s = said.toLowerCase(Locale.ROOT);
        java.util.function.IntConsumer then = remote ? v -> send("jail " + v) : v -> {
            ServerPlayer p = srv.getPlayerList().getPlayer(id);
            if (p != null) {
                tell(VillagesRebuiltApi.jail(p, v), ChatFormatting.GRAY);
            }
        };
        java.util.concurrent.Executor on = remote ? mc : srv;
        if (s.matches(".*\\b(wait|waiting|later|not yet|hold on|give me (a )?(minute|moment|time)|need time|let me think|think about it"
                + "|serve|serving|jail|imprison|imprisoned|prison|lock me up|locked up|do (the|my) time|time served|sentence|stay here|i'?ll stay)\\b.*")) {
            on.execute(() -> then.accept(2));
        } else if (s.matches(".*\\b(can'?t|cannot|won'?t|will not|refuse|never|no way|not paying|don'?t have|haven'?t got)\\b.*")) {
            on.execute(() -> then.accept(-1));
        } else if (s.matches(".*\\b(pay|paying|here|take it|fine|ok|okay|yes|sure|deal)\\b.*")) {
            on.execute(() -> then.accept(1));
        } else {
            read(said, then);
        }
    }

    /** The Elder talking to a villager who's asked for a vote: their words are read as an answer too. */
    static void answer(UUID mob, String said) {
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer srv = mc.getSingleplayerServer();
        if (mc.player != null && remote()) {
            // Only the server knows who's asking, so every plain yes or no to a villager is sent on (it ignores the
            // rest); plain words only, so talk on a server doesn't cost a second model request each time.
            int v = plain(said);
            if (v != 0) {
                send("answer " + mob + " " + v);
            }
            return;
        }
        if (mc.player == null || srv == null) {
            return;
        }
        UUID id = mc.player.getUUID();
        read(said, v -> {
            ServerPlayer p = srv.getPlayerList().getPlayer(id);
            if (p != null && v != 0) {
                tell(VillagesRebuiltApi.answerVote(p, mob, v), ChatFormatting.YELLOW);
            }
        });
    }
}
