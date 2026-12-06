package io.github.highverve.villagevoices;

import io.github.highverve.actiontext.ActionTextApi;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.phys.Vec3;

/**
 * Now and then two villagers near the player (and on screen) hold a short AI conversation: they stop, face each
 * other and trade a few lines. Being hit, bumped into, danger or walking apart breaks it off. The player can join
 * in by chatting "@Name ..." at either of them.
 */
final class Chatter {
    private static final String[] BUMP = {"Hrm! Excuse me!", "Watch it!", "Oof!", "Hey! Mind your step!",
            "Hrm. We were talking..."};
    private static final String[] DANGER = {"Hrm! Trouble!", "Monster! Inside, quick!", "Later! Run!"};
    private static final Random RNG = new Random();

    private static final class Conv {
        Mob a, b;
        Persona pa, pb;
        final List<Mob> speakers = new ArrayList<>();
        final List<String> texts = new ArrayList<>();
        final List<String> transcript = new ArrayList<>();
        int idx;
        long nextAt;
        boolean generating;
        boolean playing;
        boolean joined;
    }

    private static Conv conv;
    private static long nextTry = -1;

    private Chatter() {
    }

    static boolean isInConversation(Mob m) {
        Conv c = conv;
        return c != null && (c.a == m || c.b == m);
    }

    static void tick(Minecraft mc) {
        long now = ActionTextApi.tickNow();
        VoicesSettings cfg = VoicesSettings.get();
        if (mc.level == null || mc.player == null) {
            conv = null;
            return;
        }
        if (conv != null) {
            run(mc, conv, now);
            return;
        }
        // villager-to-villager chatter is something seen in bubbles; with them off it would only clutter chat
        if (!cfg.aiChatter || !Ai.enabled() || !ActionTextApi.enabled() || mc.isPaused()) {
            return;
        }
        if (nextTry < 0) {
            nextTry = now + 20L * (30 + RNG.nextInt(60));
        }
        if (now < nextTry) {
            return;
        }
        if (!tryStart(mc, now)) {
            nextTry = now + 200; // nobody suitable: look again in 10 s
        } else {
            nextTry = now + 20L * (cfg.chatterMinSeconds + RNG.nextInt(cfg.chatterMaxSeconds - cfg.chatterMinSeconds + 1));
        }
    }

    // ---------------------------------------------------------------- starting

    private static boolean tryStart(Minecraft mc, long now) {
        LocalPlayer player = mc.player;
        long t = mc.level.getDayTime() % 24000L;
        if (Ai.pending() > 0 || mc.screen != null || t > 12000) {
            return false;
        }
        // no idle AI gossip during a funeral or wedding: the scripted crowd lines speak for the crowd then
        if (VillageVoices.VR && io.github.highverve.villagesrebuilt.VillagesRebuiltApi.gatheringNear(player)) {
            return false;
        }
        List<Mob> cands = mc.level.getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(14), m ->
                m instanceof AbstractVillager && m.isAlive() && !m.isBaby() && !m.isSleeping() && !Life.busy(m)
                        && Persona.speaksWords(m) && onScreen(player, m) && !m.isAggressive());
        Mob bestA = null, bestB = null;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0; i < cands.size(); i++) {
            for (int j = i + 1; j < cands.size(); j++) {
                Mob a = cands.get(i), b = cands.get(j);
                if (a.distanceToSqr(b) > 36) {
                    continue;
                }
                double score = a.distanceToSqr(player) + b.distanceToSqr(player);
                if (score < bestScore) {
                    bestScore = score;
                    bestA = a;
                    bestB = b;
                }
            }
        }
        if (bestA == null || danger(bestA) || danger(bestB)) {
            return false;
        }
        Conv c = new Conv();
        c.a = bestA;
        c.b = bestB;
        c.pa = Persona.of(bestA);
        c.pb = Persona.of(bestB);
        c.generating = true;
        conv = c;
        int n = VoicesSettings.get().chatterMaxLines;
        n = 4 + RNG.nextInt(Math.max(1, n - 3));
        n = Math.min(n, VoicesSettings.get().chatterMaxLines);
        List<Ai.Msg> msgs = List.of(new Ai.Msg("system", scriptPrompt(c, player, n)),
                new Ai.Msg("user", "Write the conversation now."));
        final int lines = n;
        Ai.chat(msgs, 60 + lines * 40).whenComplete((txt, err) -> mc.execute(() -> {
            if (conv != c || c.joined) {
                return;
            }
            c.generating = false;
            if (err != null || txt == null) {
                if (err != null) {
                    Talk.warnFailure(err);
                }
                conv = null;
                return;
            }
            parse(c, txt, lines);
            if (c.texts.size() < 2 || !stillOk(mc, c)) {
                conv = null;
                return;
            }
            c.playing = true;
            c.idx = 0;
            c.nextAt = ActionTextApi.tickNow();
            Holds.hold(c.a, c.b, 20 * 60);
            Holds.hold(c.b, c.a, 20 * 60);
        }));
        return true;
    }

    private static String scriptPrompt(Conv c, LocalPlayer player, int n) {
        String you = player.getName().getString();
        String s = scriptPrompt0(c, player, n);
        String known = Names.known(c.pa.mob, Memory.get(c.pa.uuid, c.pa.name), you);
        if (known == null) {
            return s.replace("the traveler " + you, "the traveler").replace(you, "the traveler");
        }
        return known.equals(you) ? s : s.replace(you, known);
    }

    /** How the two get along, from Villages: Rebuilt (friends, rivals, partners). */
    private static String bondLine(Conv c) {
        var srv = Life.srv();
        if (srv == null) {
            return null;
        }
        java.util.UUID ia = c.a.getUUID(), ib = c.b.getUUID();
        var dim = c.a.level().dimension();
        try {
            String k = srv.submit(() -> {
                Mob a = Life.serverMob(srv, ia, dim), b = Life.serverMob(srv, ib, dim);
                if (a == null || b == null) {
                    return null;
                }
                String kin = io.github.highverve.villagesrebuilt.VillagesRebuiltApi.kin(a, b);
                return kin != null ? kin : io.github.highverve.villagesrebuilt.VillagesRebuiltApi.bond(a, b);
            }).get(150, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (k == null) {
                return null;
            }
            return switch (k) {
                case "sibling" -> c.pa.name + " and " + c.pb.name + " are siblings: they tease each other the way"
                        + " siblings do, fondly.";
                case "parent" -> c.pa.name + " is " + c.pb.name + "'s parent: a little fussing, a little pride.";
                case "child" -> c.pb.name + " is " + c.pa.name + "'s parent: a little fussing, a little pride.";
                case "partner" -> c.pa.name + " and " + c.pb.name + " are partners and fond of each other: gentle"
                        + " teasing, finishing each other's thoughts.";
                case "friend" -> c.pa.name + " and " + c.pb.name + " are close friends.";
                case "rival" -> c.pa.name + " and " + c.pb.name + " can't stand each other (an old rivalry): they bicker.";
                default -> null;
            };
        } catch (Exception e) {
            return null;
        }
    }

    private static String scriptPrompt0(Conv c, LocalPlayer player, int n) {
        String you = player.getName().getString();
        StringBuilder sb = new StringBuilder();
        sb.append("Write a short, natural conversation between two Minecraft villagers who are neighbors.\n");
        sb.append(c.pa.describe()).append(". Personality: ").append(c.pa.traits()).append(". ").append(c.pa.rules()).append("\n");
        sb.append(c.pb.describe()).append(". Personality: ").append(c.pb.traits()).append(". ").append(c.pb.rules()).append("\n");
        String bond = bondLine(c);
        if (bond != null) {
            sb.append(bond).append("\n");
        }
        sb.append("They talk to each other, not to the traveler ").append(you)
                .append(" standing nearby (they may mention ").append(you)
                .append(" by name or as the traveler, never as he or she).\n");
        sb.append("Facts they know:\n");
        for (String f : Talk.facts(c.pa, player, null)) {
            sb.append("- ").append(f).append("\n");
        }
        Memory.Data ma = Memory.get(c.pa.uuid, c.pa.name);
        if (!ma.summary.isEmpty()) {
            sb.append("- ").append(c.pa.name).append(" remembers: ").append(ma.summary).append("\n");
        }
        Memory.Data mb = Memory.get(c.pb.uuid, c.pb.name);
        if (!mb.summary.isEmpty()) {
            sb.append("- ").append(c.pb.name).append(" remembers: ").append(mb.summary).append("\n");
        }
        sb.append("""
                Rules: exactly %d lines, alternating, starting with %s. Format every line as "Name: words". \
                Each line under 18 words. Plain speech in their own voices; no narration, stage directions, \
                quotation marks or emoji; no sounds or gestures like *heh* or *leans in* (asterisks only to stress \
                one word, rarely). Don't start lines with hmm, heh, oh or ah. Never mention being an AI, a game, \
                or game terms. Only mention places, people and events from the facts; never invent new ones. \
                Pick one topic: daily life, the weather, their work, a recent death, a nearby place, or the traveler. \
                End naturally, as if they will part ways.""".formatted(n, c.pa.name));
        return sb.toString();
    }

    /** Reads "Name: text" lines into the conversation. */
    private static void parse(Conv c, String txt, int max) {
        Pattern line = Pattern.compile("^[\\s*\\-\\d.)]*([^:]{1,40}?)\\s*:\\s*(.+)$");
        for (String raw : txt.split("\\r?\\n")) {
            if (c.texts.size() >= max) {
                break;
            }
            Matcher m = line.matcher(raw.trim());
            if (!m.matches()) {
                continue;
            }
            String who = m.group(1).replace("*", "").trim();
            Mob speaker = matches(who, c.pa) ? c.a : matches(who, c.pb) ? c.b : null;
            if (speaker == null) {
                continue;
            }
            String text = Talk.clean(m.group(2), speaker == c.a ? c.pa : c.pb);
            text = Voice.flavor(speaker == c.a ? c.pa : c.pb, text, false, 0.15);
            if (text != null) {
                c.speakers.add(speaker);
                c.texts.add(text);
            }
        }
    }

    private static boolean matches(String who, Persona p) {
        return who.equalsIgnoreCase(p.name) || who.equalsIgnoreCase(Persona.firstName(p.name));
    }

    // ---------------------------------------------------------------- running

    private static void run(Minecraft mc, Conv c, long now) {
        LocalPlayer player = mc.player;
        if (!Ai.enabled() || !c.a.isAlive() || !c.b.isAlive() || c.a.isRemoved() || c.b.isRemoved()) {
            end(c, null, null);
            return;
        }
        // interruptions
        if (c.a.hurtTime > 0 || c.b.hurtTime > 0) {
            end(c, null, null); // the normal "hurt" reaction takes over
            return;
        }
        for (Mob m : new Mob[]{c.a, c.b}) {
            if (player.getBoundingBox().intersects(m.getBoundingBox().inflate(0.05))) {
                end(c, m, BUMP[RNG.nextInt(BUMP.length)]);
                return;
            }
        }
        if (danger(c.a) || danger(c.b)) {
            end(c, c.a, DANGER[RNG.nextInt(DANGER.length)]);
            return;
        }
        if (c.a.distanceToSqr(c.b) > 49 || c.a.distanceToSqr(player) > 24 * 24 || c.b.distanceToSqr(player) > 24 * 24
                || c.a.isSleeping() || c.b.isSleeping()) {
            end(c, null, null);
            return;
        }
        if (!c.playing || now < c.nextAt) {
            return;
        }
        if (c.idx >= c.texts.size()) {
            end(c, null, null);
            return;
        }
        Mob who = c.speakers.get(c.idx);
        String text = c.texts.get(c.idx);
        Persona p = who == c.a ? c.pa : c.pb;
        ActionTextApi.say(who, text);
        c.transcript.add(p.name + ": " + text);
        if (c.joined) {
            Talk.logReply(p.name, text);
        } else {
            Talk.log(Component.literal(p.name + ": " + text).withStyle(ChatFormatting.GRAY),
                    VoicesSettings.get().chatterChatLog);
        }
        c.idx++;
        c.nextAt = now + Math.min(200, 45 + (int) (text.length() * 2.2)) + 6;
        if (!c.joined) {
            Holds.hold(c.a, c.b, 20 * 20);
            Holds.hold(c.b, c.a, 20 * 20);
        }
    }

    /** Ends the conversation; {@code who} (optional) says {@code line} as it breaks off. */
    private static void end(Conv c, Mob who, String line) {
        if (conv != c) {
            return;
        }
        conv = null;
        ActionTextApi.clear(c.a);
        ActionTextApi.clear(c.b);
        if (who != null && line != null && who.isAlive()) {
            ActionTextApi.flash(who, line, 60);
        }
        Holds.release(c.a);
        Holds.release(c.b);
        if (!c.transcript.isEmpty()) {
            Life.spreadRegard(c.a, c.b);
            long day = c.a.level().getDayTime() / 24000L;
            List<String> last = c.transcript.subList(Math.max(0, c.transcript.size() - 6), c.transcript.size());
            for (Persona p : new Persona[]{c.pa, c.pb}) {
                Memory.Data d = Memory.get(p.uuid, p.name);
                d.lastChatter = new ArrayList<>(last);
                d.lastChatterDay = day;
                Memory.save(p.uuid);
            }
            var pl = Minecraft.getInstance().player;
            if (pl != null) {
                String you = pl.getName().getString();
                Voice.gossip(c.pa, c.pb, you, day);
                Voice.gossip(c.pb, c.pa, you, day);
            }
        }
    }

    // ---------------------------------------------------------------- the player joins in

    static void playerJoins(Mob target, Persona p, String said) {
        Conv c = conv;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (c == null || player == null) {
            return;
        }
        Mob other = target == c.a ? c.b : c.a;
        Persona po = target == c.a ? c.pb : c.pa;
        // cut the remaining script; wait for the new lines
        while (c.texts.size() > c.idx) {
            c.texts.remove(c.texts.size() - 1);
            c.speakers.remove(c.speakers.size() - 1);
        }
        c.playing = false;
        c.joined = true;
        c.generating = true;
        ActionTextApi.thinking(target);
        Holds.hold(target, player, 20 * 30);
        Holds.hold(other, player, 20 * 30);
        Memory.Data mem = Memory.get(p.uuid, p.name);
        String extra = "You were just chatting with your neighbor " + po.describe() + ":\n"
                + (c.transcript.isEmpty() ? "(you had only just started)" : String.join("\n", c.transcript))
                + "\nThe traveler " + player.getName().getString() + " now speaks to you. Answer them as " + p.name
                + ". Then " + po.name + " may add one short remark, or say nothing.\n"
                + "Format: one line \"" + p.name + ": ...\" and optionally a second line \"" + po.name + ": ...\"."
                + (Talk.knowledgeBlock(said) != null ? "\n" + Talk.knowledgeBlock(said) : "");
        List<Ai.Msg> msgs = List.of(new Ai.Msg("system", Talk.systemPrompt(p, player, mem, extra)),
                new Ai.Msg("user", said));
        final long day = target.level().getDayTime() / 24000L;
        final String you = player.getName().getString();
        Ai.chat(msgs, 160).whenComplete((txt, err) -> mc.execute(() -> {
            if (conv != c) {
                ActionTextApi.clear(target);
                return;
            }
            c.generating = false;
            ActionTextApi.clear(target);
            if (err != null || txt == null) {
                if (err != null) {
                    Talk.warnFailure(err);
                }
                end(c, target, ActionTextApi.cannedLine(target, "greet", "idle"));
                return;
            }
            int before = c.texts.size();
            parse(c, txt.contains(":") ? txt : p.name + ": " + txt, before + 2);
            if (c.texts.size() == before) {
                end(c, null, null);
                return;
            }
            // the addressed villager answers first
            if (c.speakers.get(before) != target) {
                Mob s = c.speakers.remove(before);
                String t2 = c.texts.remove(before);
                c.speakers.add(s);
                c.texts.add(t2);
            }
            Memory.addExchange(mem, you, said, c.texts.get(before), day);
            Memory.save(p.uuid);
            c.playing = true;
            c.nextAt = ActionTextApi.tickNow();
        }));
    }

    // ---------------------------------------------------------------- helpers

    private static boolean danger(Mob m) {
        return !m.level().getEntitiesOfClass(Mob.class, m.getBoundingBox().inflate(10),
                e -> e instanceof Enemy && e.isAlive() && !(e instanceof AbstractVillager)).isEmpty();
    }

    private static boolean onScreen(LocalPlayer player, Mob m) {
        Vec3 to = m.getBoundingBox().getCenter().subtract(player.getEyePosition());
        double len = to.length();
        return len > 0.01 && to.scale(1 / len).dot(player.getViewVector(1f)) > 0.55 && Sight.sees(player, m);
    }

    private static boolean stillOk(Minecraft mc, Conv c) {
        return c.a.isAlive() && c.b.isAlive() && c.a.distanceToSqr(c.b) <= 49
                && c.a.distanceToSqr(mc.player) < 24 * 24 && !danger(c.a);
    }
}
