package io.github.highverve.villagesrebuilt;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;

/**
 * Answers typed in chat, read on the server so they work without Village Voices and on dedicated servers:
 * "@vote yes" at a village vote, "@jail pay" in a cell, the Elder's "@Name yes" to a villager asking for a vote, and
 * "@Guard pay" (or "service", or "jail") to settle a fine.
 * Plain words only (aye, nay, pay, serve...). Village Voices reads them itself in singleplayer, with the model's help
 * for anything less plain; on a server it reads them on the player's computer and sends the verdict with the
 * /villagesrebuilt command below.
 */
final class ChatAnswers {
    private ChatAnswers() {
    }

    private static final String YES = "yes|yea|yeah|yep|aye|ay|for|agree|agreed|approve|approved|accept|allow|allowed|"
            + "sure|ok|okay|fine|absolutely|certainly|indeed|y|support|granted|go ahead";
    private static final String NO = "no|nay|nope|nah|against|disagree|deny|denied|reject|refuse|never|veto|n|oppose|"
            + "decline|declined";

    /** 1 yes, -1 no, 0 when plain words don't settle it. */
    static int yesNo(String said) {
        String s = said.toLowerCase(Locale.ROOT).replaceAll("[^a-z' ]", " ").trim().replaceAll("\\s+", " ");
        if (s.isEmpty()) {
            return 0;
        }
        boolean y = s.matches("(?:.* )?(?:" + YES + ")(?: .*)?"), n = s.matches("(?:.* )?(?:" + NO + ")(?: .*)?");
        if (s.matches(".*\\b(not|don't|dont|won't|wont|can't|cant|isn't)\\b.*")) {
            return 0; // "not for it", "don't allow": too easily misread
        }
        return y == n ? 0 : y ? 1 : -1;
    }

    /** A jailed player's answer: 2 serve the time (or wait), -1 refuse, 1 pay, else as yesNo. */
    static int jailWords(String said) {
        String s = said.toLowerCase(Locale.ROOT);
        if (s.matches(".*\\b(wait|waiting|later|not yet|hold on|give me (a )?(minute|moment|time)|need time|let me think"
                + "|think about it|serve|serving|jail|imprison|imprisoned|prison|lock me up|locked up|do (the|my) time"
                + "|time served|sentence|stay here|i'?ll stay)\\b.*")) {
            return 2;
        }
        if (s.matches(".*\\b(can'?t|cannot|won'?t|will not|refuse|never|no way|not paying|don'?t have|haven'?t got)\\b.*")) {
            return -1;
        }
        if (s.matches(".*\\b(pay|paying|here|take it|fine|ok|okay|yes|sure|deal)\\b.*")) {
            return 1;
        }
        return yesNo(said);
    }

    /** Chat: answers starting "@vote", "@jail" or "@Name" (a villager asking the Elder) are taken and kept out of chat. */
    static void onChat(ServerChatEvent e) {
        ServerPlayer p = e.getPlayer();
        String msg = e.getRawText().trim();
        String low = msg.toLowerCase(Locale.ROOT);
        if (low.matches("@vote(\\s.*)?")) {
            e.setCanceled(true);
            tell(p, Votes.cast(p, yesNo(msg.substring(5))), ChatFormatting.YELLOW);
        } else if (low.matches("@jail(\\s.*)?")) {
            e.setCanceled(true);
            tell(p, Jails.answer(p, jailWords(msg.substring(5))), ChatFormatting.GRAY);
        } else if (low.startsWith("@")) {
            Mob guard = Fines.guardNamed(p, low);
            if (guard != null) {
                int choice = Fines.word(low.substring(1 + Fines.nameLength(guard, low)));
                if (choice != 0) {
                    e.setCanceled(true);
                    tell(p, Fines.choose(p, guard, choice), ChatFormatting.GOLD);
                    return;
                }
            }
            for (UUID mob : Votes.askingOf(p.getUUID())) {
                Entity m = p.serverLevel().getEntity(mob);
                String name = m == null ? "" : m.getName().getString().toLowerCase(Locale.ROOT);
                if (!name.isEmpty() && low.startsWith("@" + name)
                        && (low.length() == name.length() + 1 || !Character.isLetterOrDigit(low.charAt(name.length() + 1)))) {
                    e.setCanceled(true);
                    tell(p, Votes.answer(p, mob, yesNo(msg.substring(name.length() + 1))), ChatFormatting.YELLOW);
                    return;
                }
            }
        }
    }

    /**
     * /villagesrebuilt vote|jail|answer: the same answers, already read (by Village Voices on the player's computer).
     * Anyone may use it; it does no more than typing the answer in chat.
     */
    static void onCommands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("villagesrebuilt")
                .then(Commands.literal("vote")
                        .then(Commands.literal("thinking").executes(c -> {
                            Votes.thinking(c.getSource().getPlayerOrException());
                            return 1;
                        }))
                        .then(Commands.argument("verdict", IntegerArgumentType.integer(-1, 1)).executes(c -> {
                            ServerPlayer p = c.getSource().getPlayerOrException();
                            int v = verdict(c);
                            tell(p, Votes.cast(p, v), v == 0 ? ChatFormatting.GRAY : ChatFormatting.YELLOW);
                            return 1;
                        })))
                .then(Commands.literal("jail")
                        .then(Commands.argument("verdict", IntegerArgumentType.integer(-1, 2)).executes(c -> {
                            ServerPlayer p = c.getSource().getPlayerOrException();
                            tell(p, Jails.answer(p, verdict(c)), ChatFormatting.GRAY);
                            return 1;
                        })))
                .then(Commands.literal("fine")
                        .then(Commands.argument("guard", UuidArgument.uuid())
                                .then(Commands.argument("choice", IntegerArgumentType.integer(1, 3)).executes(c -> {
                                    ServerPlayer p = c.getSource().getPlayerOrException();
                                    if (p.serverLevel().getEntity(UuidArgument.getUuid(c, "guard")) instanceof Mob g
                                            && GuardCompat.isGuard(g) && g.distanceToSqr(p) < 32 * 32) {
                                        tell(p, Fines.choose(p, g, IntegerArgumentType.getInteger(c, "choice")),
                                                ChatFormatting.GOLD);
                                    }
                                    return 1;
                                }))))
                .then(Commands.literal("answer")
                        .then(Commands.argument("mob", UuidArgument.uuid())
                                .then(Commands.argument("verdict", IntegerArgumentType.integer(-1, 1)).executes(c -> {
                                    ServerPlayer p = c.getSource().getPlayerOrException();
                                    int v = verdict(c);
                                    if (v != 0) {
                                        tell(p, Votes.answer(p, UuidArgument.getUuid(c, "mob"), v), ChatFormatting.YELLOW);
                                    }
                                    return 1;
                                })))));
    }

    private static int verdict(CommandContext<CommandSourceStack> c) {
        return IntegerArgumentType.getInteger(c, "verdict");
    }

    private static void tell(ServerPlayer p, String msg, ChatFormatting c) {
        if (msg != null) {
            p.sendSystemMessage(Component.literal(msg).withStyle(c));
        }
    }
}
