package io.github.highverve.villagevoices;

import io.github.highverve.villagesrebuilt.VillagesRebuiltApi;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.level.Level;

/**
 * Bridge to Villages: Rebuilt (singleplayer: the integrated server). Reads how a mob feels and what it's doing for the
 * prompt, and carries out the actions the AI agreed to ([FOLLOW], [GUIDE:place]...).
 */
final class Life {
    record Snapshot(int regard, String status, boolean gifts, boolean busy) {
    }

    record Action(String verb, String arg) {
    }

    private static final Pattern TAG = Pattern.compile(
            "\\[\\s*(FOLLOW|STAY|GO[_ ]?HOME|HOME|STOP|GUIDE|PRICE|GIVE[_ ]?BACK|PAY|HAND[_ ]?OVER|LEND|INTRODUCE|SELL|MOOD|CALL[_ ]?(?:THE[_ ]?)?GUARDS?|CONFESS(?:ION)?|ABSOLVE|CORRECT|HIDE[_ ]?(?:AND|N|&)?[_ ]?SEEK|VERDICT|REMEDY|SERVICE|JAIL|COMMISSION|CHARTER|TITLE|BUILD|BUY[_ ]?HOUSE|SELL[_ ]?HOUSE)\\s*(?::\\s*([^\\]]*))?\\]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ANY_TAG = Pattern.compile("\\s*\\[[^\\]]{0,60}\\]\\s*");

    private Life() {
    }

    /** The singleplayer server, to act through Villages: Rebuilt; null on a multiplayer server or without that mod. */
    static IntegratedServer srv() {
        return VillageVoices.VR ? Minecraft.getInstance().getSingleplayerServer() : null;
    }

    static Mob serverMob(MinecraftServer srv, UUID id, ResourceKey<Level> dim) {
        ServerLevel l = srv.getLevel(dim);
        Entity e = l == null ? null : l.getEntity(id);
        return e instanceof Mob m ? m : null;
    }

    /** Can this mob take orders and gifts at all? */
    static boolean acts(Mob mob) {
        return (mob instanceof AbstractVillager || isGuard(mob)) && !(mob instanceof Raider);
    }

    static boolean isGuard(Mob mob) {
        return "guardvillagers:guard".equals(io.github.highverve.actiontext.ActionTextApi.mobId(mob));
    }

    /** How the mob feels and what it's up to, fetched from the server (waits at most a moment). */
    static Snapshot snapshot(Mob client) {
        return snapshot(client, null);
    }

    /** @param topic what's being talked about (lower case), so notes on other matters can be left out; null: all */
    static Snapshot snapshot(Mob client, String topic) {
        IntegratedServer srv = srv();
        Player cp = Minecraft.getInstance().player;
        if (srv == null || cp == null || !acts(client)) {
            return null;
        }
        UUID id = client.getUUID(), pid = cp.getUUID();
        ResourceKey<Level> dim = client.level().dimension();
        try {
            return srv.submit(() -> {
                Mob m = serverMob(srv, id, dim);
                ServerPlayer p = srv.getPlayerList().getPlayer(pid);
                if (m == null || p == null) {
                    return null;
                }
                return new Snapshot(VillagesRebuiltApi.regard(m, p), VillagesRebuiltApi.status(m, p, topic),
                        VillagesRebuiltApi.hasGifts(m), VillagesRebuiltApi.busy(id));
            }).get(150, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    /** The prompt section: feelings and the action tags this mob may use right now. */
    static String promptBlock(Persona p, Snapshot s, String you) {
        if (s == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("How you feel about ").append(you).append(": ").append(VillagesRebuiltApi.regardWords(s.regard()))
                .append(". Let it show in how you talk and what you agree to.\n");
        if (!s.status().isEmpty()) {
            sb.append(s.status()).append("\n");
        }
        boolean guard = isGuard(p.mob);
        boolean night = isNight();
        boolean idle = p.jobless && !p.child && !guard;
        int bonus = idle ? 15 : 0;
        if (idle) {
            sb.append("With no job you have time on your hands, so you're glad to help out, though you could use a few emeralds.\n");
        }
        String follow = p.child ? " (you're a child: you can't, your parents wouldn't allow it)"
                : s.regard() + bonus < -10 ? " (you don't want to: you don't trust them)"
                : night && s.regard() < 50 && !guard ? " (not now: it's getting dark and you want to be home)" : "";
        sb.append("Things you can do for ").append(you).append(". Only when you agree to do one right now, put its tag")
                .append(" at the very end of your reply:\n");
        if (follow.isEmpty()) {
            sb.append("[FOLLOW] go along with them wherever they walk (\"follow me\", \"come with me\", \"walk with me\")\n");
        } else {
            // left off the list entirely: small models tag what's listed, whatever the note beside it says
            sb.append("If they ask you to come along with them, say no").append(follow).append("\n");
        }
        sb.append("[STAY] stay right where you are and wait\n");
        sb.append("[GO_HOME] head back home\n");
        sb.append("[STOP] stop following or waiting and go back to your day (when they say you can go, or needn't wait)\n");
        if (!guard && !p.child && s.regard() + bonus < -20) {
            sb.append("You won't guide them anywhere or introduce them to anyone: you don't trust them.\n");
        } else if (!guard && !p.child) {
            int price = guidePrice(s.regard(), idle);
            sb.append("[GUIDE:place] walk ahead and lead them to one of the places under \"Places you know of\" (use its")
                    .append(" name). Only once they've asked you to take them there or said yes to your offer: if you're")
                    .append(" just offering (\"I could show you\"), ask and wait for their answer, with no tag yet.")
                    .append(" \"Follow me\" or \"come with me\" is [FOLLOW], never [GUIDE]\n");
            if (price > 0) {
                sb.append("[PRICE:n] together with [GUIDE:place] to ask n emeralds; you'd ask about ").append(price);
                if (s.regard() >= 0) {
                    sb.append(". You trust them to pay when you get there, so you set off right away.\n");
                } else {
                    sb.append(". You want the emeralds first: they hand them to you, and then you go.\n");
                }
            } else {
                sb.append("You like them enough to guide them for free.\n");
            }
        } else if (guard) {
            sb.append("As a guard you don't leave the village to guide people anywhere.\n");
        }
        if (!p.child && !guard && s.status().contains("could spare")) {
            sb.append("[PAY:n] pay them n emeralds for something they give you, or just gave you, that you really want")
                    .append(" (only what it's worth to you and what you can spare; never for nothing)\n");
        }
        if (!p.child && !guard && s.status().contains("could spare")
                && (s.status().contains("shut in") || s.status().contains("weapon in hand"))
                && !s.status().contains("you gave in")) {
            sb.append("[HAND_OVER:n] give in to their threats and hand over n emeralds of what you can spare. Only if")
                    .append(" they demand money and you're frightened enough; you may also refuse or beg. If you give")
                    .append(" in, you'll hate them for it. If you hand anything over, you must end with this tag\n");
        }
        if (s.status().contains("What you could sell by hand")) {
            sb.append("[SELL:item] sell them one thing from \"What you could sell by hand\", at that price; they hand")
                    .append(" you the emeralds first, then you give it to them\n");
        }
        if (s.status().contains("enough to lend them")) {
            sb.append("[LEND:n] lend them n emeralds, only if they ask to borrow money. Never for anything else\n");
        }
        if (!p.child && !guard && s.regard() + bonus >= -20) {
            sb.append("[INTRODUCE:name] take them to meet one of your neighbors (by name, from the Neighbors list)")
                    .append(" and introduce them\n");
        }
        if (!guard) {
            sb.append("[CALL_GUARDS:reason] shout for the guards, only if they threaten, rob or hurt you or others, or")
                    .append(" won't leave you alone when told. Not for mere rudeness. A guard will come and have a word")
                    .append(" with them\n");
        }
        if (p.mob instanceof net.minecraft.world.entity.npc.Villager vv && !p.child
                && vv.getVillagerData().getProfession() == net.minecraft.world.entity.npc.VillagerProfession.CLERIC) {
            sb.append("As the cleric, you hear confessions. [CONFESS] grant them absolution, only when they sincerely")
                    .append(" confess their wrongs or sins to you and ask forgiveness (you'll think a little better of")
                    .append(" them)\n");
        }
        if (p.child) {
            sb.append("You love games, riddles and jokes. Now and then ask ").append(you).append(" a riddle or tell a")
                    .append(" silly joke. If you asked a riddle and their answer is right, cheer and add [CORRECT]\n");
            sb.append("[HIDE_AND_SEEK] play hide and seek: you hide, they count to ten and come looking. Only once they")
                    .append(" agree to play or ask you to (agreeing without the tag plays nothing); if you're suggesting")
                    .append(" it, ask first and wait for their answer\n");
        }
        if (s.status().contains("You can give " + you + " a remedy")) {
            sb.append("[REMEDY] give them a remedy to take to the sick villager, right away if they offer to help\n");
        }
        if (guard && s.status().contains("You're questioning")) {
            sb.append("Once you've heard their side and made up your mind, end with [VERDICT:dismiss] (you believe")
                    .append(" them, or it was a misunderstanding), [VERDICT:warning], or [VERDICT:fine:n] (n emeralds,")
                    .append(" 1-3). Once they've given their side, decide; say your decision out loud when you give it\n");
        }
        if (s.status().contains("[BUY_HOUSE")) {
            sb.append("[BUY_HOUSE:small|medium|large] sell them an empty house, once they agree on it and the price\n");
        }
        if (s.status().contains("[TITLE")) {
            sb.append("[TITLE:name] make them that title of the village (Treasurer, Planner, Steward, Wallwarden,")
                    .append(" Waymaster, Marshal or Voyager), only once they ask you for it and you agree (explaining a title")
                    .append(" gives nothing). Saying yes")
                    .append(" without the tag gives them nothing: when you agree, always add it\n");
        }
        if (s.status().contains("[SELL_HOUSE]")) {
            sb.append("[SELL_HOUSE] buy their house back for the village, only once they ask and agree on the price\n");
        }
        if (s.status().contains("[BUILD")) {
            sb.append("[BUILD:what] have the village build what an Advisor asks for (a house, a farm, or a workshop")
                    .append(" named in your notes), once they ask\n");
        }
        if (s.status().contains("[CHARTER]")) {
            sb.append("[CHARTER] take their order for a Village Charter, once they want it and agree on the price;")
                    .append(" they pay you afterwards, by handing over emeralds\n");
        }
        if (s.status().contains("[COMMISSION")) {
            sb.append("[COMMISSION:small|medium|large] take their order for a house the village will build them, once")
                    .append(" they agree on the size and price (or to change the size of an order); [COMMISSION:cancel]")
                    .append(" calls off an unfinished order; [COMMISSION] alone gives them a new builder's stake\n");
        }
        if (guard && s.status().contains("[SERVICE]")) {
            sb.append("[SERVICE] assign the community service you offered, once they agree to do it\n");
        }
        if (guard && s.status().contains("[JAIL]")) {
            sb.append("[JAIL] take them to a jail cell to serve their fine as time, once they ask or agree to go\n");
        }
        if (s.gifts()) {
            sb.append("[GIVE_BACK:item] hand back something they gave you")
                    .append(s.regard() < -10 ? " (you'd rather not: they haven't earned it)" : "").append("\n");
        }
        sb.append("Always end with [MOOD:n], n from -3 to 3: how the traveler's own words just now made you feel")
                .append(" about them. Ordinary talk is 0 or 1; go below 0 only if they were rude, unkind or threatening")
                .append(" to you. Your own worries (the dark, danger, other people) never count against them.\n");
        sb.append("Use no other tag when you don't agree or nobody asked. Never mention tags, numbers or regard.");
        return sb.toString();
    }

    /**
     * Why the village would turn this order down, judged the same way the prompt warned the model (the server makes
     * the real call): night, dislike or child; null if it would likely go ahead.
     */
    static String wouldRefuse(Persona p, Snapshot s, String verb) {
        if (s == null) {
            return null;
        }
        boolean guard = isGuard(p.mob);
        int bonus = p.jobless && !p.child && !guard ? 15 : 0;
        return switch (verb) {
            case "FOLLOW" -> p.child ? "child" : s.regard() + bonus < -10 ? "dislike"
                    : isNight() && s.regard() < 50 && !guard ? "night" : null;
            case "GUIDE", "INTRODUCE" -> guard ? "guard_duty" : p.child ? "child"
                    : s.regard() + bonus < (verb.equals("GUIDE") ? -20 : 0) ? "dislike" : null;
            default -> null;
        };
    }

    /** Emeralds a villager would ask for guiding: friends go free, jobless villagers like a little more. */
    static int guidePrice(int regard, boolean idle) {
        int price = regard >= 60 ? 0 : regard >= 30 ? 1 : regard >= 0 ? 2 : 4;
        if (idle && regard < 80) {
            price += 1;
        }
        return price;
    }

    static boolean isNight() {
        var lvl = Minecraft.getInstance().level;
        if (lvl == null) {
            return false;
        }
        long t = lvl.getDayTime() % 24000L;
        return t >= 13000 && t < 23000;
    }

    static List<Action> parse(String reply) {
        List<Action> out = new ArrayList<>();
        if (reply == null) {
            return out;
        }
        Matcher m = TAG.matcher(reply);
        while (m.find()) {
            String verb = m.group(1).toUpperCase(Locale.ROOT).replace(' ', '_');
            if (verb.equals("GOHOME") || verb.equals("HOME")) {
                verb = "GO_HOME";
            } else if (verb.equals("HANDOVER")) {
                verb = "HAND_OVER";
            } else if (verb.equals("GIVEBACK")) {
                verb = "GIVE_BACK";
            } else if (verb.startsWith("CALL")) {
                verb = "CALL_GUARDS";
            } else if (verb.startsWith("HIDE")) {
                verb = "HIDE_AND_SEEK";
            } else if (verb.startsWith("CONFESS") || verb.equals("ABSOLVE")) {
                verb = "CONFESS";
            }
            out.add(new Action(verb, m.group(2) == null ? "" : m.group(2).trim()));
        }
        return out;
    }

    static String strip(String reply) {
        return reply == null ? null : ANY_TAG.matcher(reply).replaceAll(" ").replaceAll("\\s{2,}", " ").trim();
    }

    private static final Pattern SAYS_HOME = Pattern.compile(
            "(?i)\\b(go|head|get|walk|run|return|hurry)\\s+(back\\s+)?(home|to\\s+(the|your)\\s+(village|house|home|bed))\\b"
                    + "|\\breturn\\s+to\\s+(the|your)\\s+village\\b|\\bgo\\s+back\\b");
    private static final Pattern SAYS_STOP = Pattern.compile(
            "(?i)\\b(stop|quit)\\s+following\\b|\\byou\\s+can\\s+(go|leave)\\b|\\b(you're|you\\s+are)\\s+free\\s+to\\s+go\\b"
                    + "|\\bdon'?t\\s+follow\\b|\\bthat'?s\\s+far\\s+enough\\b|\\b(you're|you\\s+are)\\s+dismissed\\b"
                    + "|^\\s*dismissed\\b|\\bleave\\s+me\\s+(alone|be)\\b|\\bno\\s+need\\s+to\\s+(follow|wait)\\b"
                    + "|\\b(don'?t|do\\s+not)\\s+(have|need)\\s+to\\s+(wait|follow)\\b|\\b(stop|quit)\\s+waiting\\b");

    /** "Follow me", "come with me", "tag along": asking the mob to come, not to lead. */
    private static final Pattern ASKS_FOLLOW = Pattern.compile(
            "(?i)\\b(follow|come\\s+with|walk\\s+with|come\\s+along\\s+with|join|stick\\s+with)\\s+(me|us)\\b"
                    + "|\\b(come|tag)\\s+along\\b");
    /** The reply goes along with it. */
    private static final Pattern AGREES = Pattern.compile(
            "(?i)\\b(sure|yes|yeah|alright|all\\s+right|okay|ok|of\\s+course|gladly|happy\\s+to|glad\\s+to|i'?ll\\s+come"
                    + "|i'?m\\s+coming|coming|lead\\s+on|let'?s\\s+go|let'?s\\s+walk|let'?s\\s+head|right\\s+behind|after\\s+you"
                    + "|with\\s+you|i'?d\\s+(like|love)\\s+(that|to)|walk\\s+with\\s+you|join\\s+you)\\b");
    /** Asking to be led somewhere, or saying yes to an offer to lead. */
    private static final Pattern ASKS_LEAD = Pattern.compile(
            "(?i)\\b(take|show|lead|guide|bring|walk)\\s+(me|us)\\b|\\bthe\\s+way\\s+to\\b|\\bhow\\s+(do|can)\\s+(i|we)\\s+get\\b"
                    + "|\\b(yes|yeah|yep|yup|sure|please|ok(ay)?|alright|all\\s+right|let'?s\\s+go|lead\\s+the\\s+way"
                    + "|go\\s+ahead|i'?d\\s+like\\s+that)\\b");
    /** Words that invite the mob along, or say yes to coming. */
    private static final Pattern INVITES = Pattern.compile(
            "(?i)\\b(let'?s\\s+(go|walk|head|explore|move)|come\\s+(on|here|again)|yes|yeah|yep|sure|okay|ok|alright"
                    + "|please|lead\\s+on|after\\s+you|keep\\s+up|this\\s+way)\\b");
    private static final Pattern WANTS = Pattern.compile(
            "(?i)\\b(buy|order|deal|purchase|agreed|fine|i'?ll\\s+take|take\\s+it|sell|done)\\b");
    private static final Pattern OFFERS_HELP = Pattern.compile(
            "(?i)\\b(can|could|may)\\s+i\\s+help\\b|\\bi'?ll\\s+(help|take|bring|carry)\\b|\\bi\\s+can\\s+(help|take|bring|carry)\\b"
                    + "|\\blet\\s+me\\s+(help|take|bring)\\b|\\bhow\\s+can\\s+i\\s+help\\b");
    private static final Pattern ASKS_SERVICE = Pattern.compile(
            "(?i)\\b(community\\s+service|work\\s+(it|that|this|the\\s+fine|my\\s+fine)?\\s*off|do\\s+(some\\s+)?service|do\\s+(some\\s+)?work\\s+(for|instead))");
    private static final Pattern ASKS_LOAN =Pattern.compile("(?i)\\b(lend|loan|borrow|spot\\s+me|front\\s+me)");
    private static final Pattern ASKS_TITLE = Pattern.compile(
            "(?i)\\b(make|name|appoint|choose)\\s+me\\b|\\b(i'?d|i\\s+would)\\s+(like|love)\\b|\\bi\\s+want\\b"
                    + "|\\b(can|could|may)\\s+i\\s+(be|become|serve|have|take|get)\\b|\\bserve\\s+as\\b|\\bbecome\\b|\\blet\\s+me\\b"
                    + "|\\b(yes|yeah|sure|gladly|i\\s+accept|i'?ll\\s+(take|do)\\s+it)\\b");
    private static final Pattern WRONG_ANSWER = Pattern.compile(
            "(?i)\\b(not\\s+quite|nope|wrong|guess\\s+again|try\\s+again|something\\s+else|not\\s+it|close,?\\s+but|good\\s+guess)\\b");
    private static final Pattern HIDE_SEEK = Pattern.compile("(?i)\\bhide\\s*(-|and|&|n'?)?\\s*(go\\s*)?seek\\b");
    private static final Pattern STARTS_HIDING = Pattern.compile(
            "(?i)\\b(i'?ll\\s+hide|count\\s+to\\s+ten|you\\s+count|start\\s+counting|ready\\s+or\\s+not|come\\s+find\\s+me)\\b");
    /** The reply turns them down. */
    private static final Pattern TURNS_DOWN = Pattern.compile(
            "(?i)\\b(can'?t|cannot|won'?t|not\\s+now|not\\s+tonight|rather\\s+not|i'?d\\s+rather|no,|sorry|maybe\\s+later"
                    + "|another\\s+time|not\\s+allowed|wouldn'?t)\\b");

    /**
     * Squares the tags with what was actually said. Small models reach for [GUIDE] on "follow me", [LEND] when paying
     * for something, [TITLE] when only explaining one, [CORRECT] for a wrong answer; and they sometimes agree in words
     * ("I'll come", "I'll hide, you count") but drop the tag. The server still decides whether any of it can happen.
     */
    static void tidy(Mob mob, boolean child, String status, String said, String reply, List<Action> acts) {
        if (said == null || reply == null) {
            return;
        }
        boolean guard = isGuard(mob);
        boolean refuses = TURNS_DOWN.matcher(reply).find();
        boolean wantsFollow = ASKS_FOLLOW.matcher(said).find();
        // [FOLLOW] only when they invited it: otherwise it's the model's habit of tagging something
        if (has(acts, "FOLLOW") && !wantsFollow && !INVITES.matcher(said).find()) {
            VillageVoices.LOG.info("[village_voices] dropped FOLLOW (not invited): \"{}\"", said);
            acts.removeIf(a -> a.verb().equals("FOLLOW"));
        }
        // a deal needs them to want it, not just ask about it
        if (!WANTS.matcher(said).find() && !ASKS_TITLE.matcher(said).find()) {
            for (String v : List.of("CHARTER", "BUY_HOUSE", "SELL_HOUSE")) {
                if (has(acts, v)) {
                    VillageVoices.LOG.info("[village_voices] dropped {} (not asked for): \"{}\"", v, said);
                    acts.removeIf(a -> a.verb().equals(v));
                }
            }
        }
        if (status != null && status.contains("a remedy to take") && !has(acts, "REMEDY") && !refuses
                && OFFERS_HELP.matcher(said).find()) {
            acts.add(new Action("REMEDY", ""));
        }
        // asked to work off a fine and the guard named the work, but forgot the tag: assign it all the same
        if (guard && status != null && status.contains("[SERVICE]") && !has(acts, "SERVICE") && !refuses
                && ASKS_SERVICE.matcher(said).find()) {
            VillageVoices.LOG.info("[village_voices] added SERVICE (asked for it): \"{}\"", said);
            acts.add(new Action("SERVICE", ""));
        }
        // [GUIDE] only when they asked to be led (or said yes); "follow me" means follow
        if (has(acts, "GUIDE") && (guard || child || !ASKS_LEAD.matcher(said).find() || wantsFollow
                && !Pattern.compile("(?i)\\b(take|show|lead|guide|bring)\\s+(me|us)\\b").matcher(said).find())) {
            VillageVoices.LOG.info("[village_voices] dropped GUIDE (not asked to lead): \"{}\"", said);
            acts.removeIf(a -> a.verb().equals("GUIDE") || a.verb().equals("PRICE"));
        }
        if (wantsFollow && !refuses && AGREES.matcher(reply).find() && !child && !has(acts, "FOLLOW") && !has(acts, "GUIDE") && !has(acts, "STAY")
                && !has(acts, "STOP") && !has(acts, "GO_HOME") && !has(acts, "INTRODUCE")
                && !SAYS_STOP.matcher(said).find()) {
            acts.add(new Action("FOLLOW", ""));
        }
        // [LEND] only for a loan they asked for; anything else was the model meaning to pay (the server pays only
        // for a gift it owes, so a stray number costs nothing)
        if (has(acts, "LEND") && !ASKS_LOAN.matcher(said).find()) {
            for (Action a : List.copyOf(acts)) {
                if (a.verb().equals("LEND")) {
                    acts.remove(a);
                    String n = a.arg() == null ? "" : a.arg().replaceAll("[^0-9]", "");
                    if (!n.isEmpty() && !has(acts, "PAY")) {
                        acts.add(new Action("PAYS_OUT", n));
                    }
                }
            }
        }
        if (has(acts, "TITLE") && !ASKS_TITLE.matcher(said).find()) {
            VillageVoices.LOG.info("[village_voices] dropped TITLE (not asked for): \"{}\"", said);
            acts.removeIf(a -> a.verb().equals("TITLE"));
        }
        if (has(acts, "CORRECT") && WRONG_ANSWER.matcher(reply).find()) {
            acts.removeIf(a -> a.verb().equals("CORRECT"));
        }
        if (child && !has(acts, "HIDE_AND_SEEK") && !refuses && STARTS_HIDING.matcher(reply).find()
                && !reply.trim().endsWith("?") && (HIDE_SEEK.matcher(said).find() || ASKS_FOR_IT.matcher(said).find())) {
            acts.add(new Action("HIDE_AND_SEEK", ""));
        }
    }

    /**
     * Sending someone home or letting them go needs no persuading, so plain words do it even when the model
     * forgets the tag (only when they're actually doing something for the traveler).
     */
    static void addPlainOrders(Mob mob, String said, List<Action> acts) {
        if (said == null || !busy(mob) && !isGuard(mob)) {
            return;
        }
        // told plainly to stop following: that's the order, whatever tag the model picked ("I'll stay here" + FOLLOW)
        if (SAYS_STOP.matcher(said).find() && !has(acts, "GO_HOME")) {
            acts.removeIf(a -> a.verb().equals("FOLLOW") || a.verb().equals("GUIDE") || a.verb().equals("STAY"));
            if (!has(acts, "STOP")) {
                acts.add(new Action("STOP", ""));
            }
            return;
        }
        if (has(acts, "GO_HOME") || has(acts, "STOP") || has(acts, "FOLLOW") || has(acts, "GUIDE")) {
            return;
        }
        if (SAYS_HOME.matcher(said).find()) {
            acts.add(new Action("GO_HOME", ""));
        } else if (SAYS_STOP.matcher(said).find()) {
            acts.add(new Action("STOP", ""));
        }
    }

    private static final Pattern GIVES_EMERALDS = Pattern.compile(
            "(?i)\\b(here'?s|here\\s+are|here,|take|have|i'?d\\s+give\\s+you|i'?ll\\s+give\\s+you|i\\s+can\\s+give\\s+you)\\b[^.!?]{0,25}?\\b(\\d+|an?|one|two|three|four|five|six"
                    + "|seven|eight|nine|ten|some|my|the|your|these|those)\\s+emeralds?\\b");
    /** "Gimme those two emeralds": asking for money, not paying. */
    private static final Pattern ASKS_EMERALDS = Pattern.compile(
            "(?i)\\b(gimme|give\\s+me|pay\\s+me|owe\\s+me|hand\\s+me|i'?ll\\s+take|for\\s+(just\\s+)?\\d+|cost(s)?)\\b"
                    + "[^.!?]{0,20}emeralds?");
    private static final List<String> NUMBERS = List.of("zero", "one", "two", "three", "four", "five", "six", "seven",
            "eight", "nine", "ten");

    /**
     * "Here's two emeralds" with no tag: the model meant to pay. The server decides whether that's a payment for a
     * gift or giving in to a threat; otherwise nothing happens.
     */
    private static final java.util.regex.Pattern TITLES = java.util.regex.Pattern.compile(
            "(?i)\\b(treasurer|planner|steward|wallwarden|waymaster|marshal|voyager)\\b");
    private static final java.util.regex.Pattern GRANTED = java.util.regex.Pattern.compile(
            "(?i)(is yours|are yours|you'?re (now )?(the|our|my)|you are (now )?(the|our|my)|i (name|make|appoint|grant)"
                    + "|it'?s yours|take (it|the title)|consider it done|so be it"
                    + "|you['\u2019]?ll be|you will be|you shall be|i['\u2019]?ll make you|you can be|be (our|my|the) )");
    private static final java.util.regex.Pattern REFUSED = java.util.regex.Pattern.compile(
            "(?i)\\b(not|no|can'?t|cannot|won'?t|never|isn'?t|aren'?t|someday|perhaps|maybe|later)\\b");

    /**
     * The elder plainly agreed to a title the player asked for ("Marshal is yours") but left off [TITLE]: add it, so
     * the words and the deed match. The village still checks it can be given.
     */
    static void addPlainTitle(String said, String reply, List<Action> acts) {
        if (said == null || reply == null || has(acts, "TITLE")) {
            return;
        }
        java.util.regex.Matcher asked = TITLES.matcher(said);
        if (!asked.find()) {
            return;
        }
        String title = asked.group(1);
        for (String sentence : reply.split("(?<=[.!?])\\s+")) {
            java.util.regex.Matcher m = TITLES.matcher(sentence);
            if (m.find() && m.group(1).equalsIgnoreCase(title) && GRANTED.matcher(sentence).find()
                    && !REFUSED.matcher(sentence).find()) {
                acts.add(new Action("TITLE", Character.toUpperCase(title.charAt(0))
                        + title.substring(1).toLowerCase(java.util.Locale.ROOT)));
                return;
            }
        }
    }

    static void addPlainPayment(String reply, List<Action> acts) {
        if (reply == null || has(acts, "PAY") || has(acts, "HAND_OVER")) {
            return;
        }
        Matcher m = GIVES_EMERALDS.matcher(reply);
        if (!m.find() || ASKS_EMERALDS.matcher(reply).find()) {
            return;
        }
        String w = m.group(2).toLowerCase(Locale.ROOT);
        int n;
        if (w.matches("\\d+")) {
            n = Integer.parseInt(w);
        } else if (w.equals("a") || w.equals("an")) {
            n = 1;
        } else if (NUMBERS.contains(w)) {
            n = NUMBERS.indexOf(w);
        } else {
            n = 3;
        }
        acts.add(new Action("PAYS_OUT", String.valueOf(Math.max(1, n))));
    }

    private static final Pattern OFFERS = Pattern.compile(
            "(?i)\\b(i\\s+could|i\\s+can|want\\s+me\\s+to|shall\\s+i|should\\s+i|would\\s+you\\s+like(\\s+me)?\\s+to"
                    + "|if\\s+you('?d)?\\s+(like|want)|happy\\s+to|glad\\s+to)\\b[^.!?]{0,40}?\\b(show|take|lead|guide|bring"
                    + "|walk|introduce)\\b");
    private static final Pattern ASKS_FOR_IT = Pattern.compile(
            "(?i)\\b(take|show|lead|guide|bring|walk)\\s+(me|us)\\b|\\bintroduce\\s+me\\b|\\b(yes|yeah|yep|yup|sure"
                    + "|please|ok(ay)?|alright|all\\s+right|let'?s\\s+go|let'?s\\s+play|i'?ll\\s+play|i'?m\\s+in|lead\\s+the\\s+way|go\\s+ahead|i'?d\\s+like\\s+that)\\b");
    private static final Pattern DECLINES = Pattern.compile("(?i)\\b(no|nah|nope|not\\s+now|never\\s+mind|later|don'?t)\\b");

    /** The reply only offered to guide/introduce ("I could show you, if you like?") and nobody asked yet. */
    static boolean onlyOffered(String reply, String said) {
        if (reply == null) {
            return false;
        }
        boolean offer = OFFERS.matcher(reply).find() || reply.trim().replaceAll("[*\\s]+$", "").endsWith("?");
        return offer && (said == null || !ASKS_FOR_IT.matcher(said).find());
    }

    /** "Yes please" to an offer made earlier. */
    static boolean accepts(String said) {
        return said != null && ASKS_FOR_IT.matcher(said).find() && !DECLINES.matcher(said).find();
    }

    static boolean has(List<Action> acts, String verb) {
        return acts.stream().anyMatch(a -> a.verb().equals(verb));
    }

    /** Carries out the agreed actions on the server. */
    static void apply(Mob client, List<Action> acts) {
        IntegratedServer srv = srv();
        Player cp = Minecraft.getInstance().player;
        if (srv == null || cp == null || acts.isEmpty() || !acts(client)) {
            return;
        }
        UUID id = client.getUUID(), pid = cp.getUUID();
        ResourceKey<Level> dim = client.level().dimension();
        // resolve the guide destination on this side (where the known places live)
        String guideArg = null;
        for (Action a : acts) {
            if (a.verb().equals("GUIDE")) {
                WorldFacts.Place pl = WorldFacts.findPlace(client, a.arg());
                if (pl != null) {
                    guideArg = pl.x() + "," + pl.z() + "|" + pl.name();
                } else {
                    VillageVoices.LOG.info("[village_voices] No known place matches \"{}\"", a.arg());
                }
            }
        }
        final String guide = guideArg;
        srv.execute(() -> {
            Mob m = serverMob(srv, id, dim);
            ServerPlayer p = srv.getPlayerList().getPlayer(pid);
            if (m == null || p == null) {
                return;
            }
            int regard = VillagesRebuiltApi.regard(m, p);
            int price = 0;
            for (Action a : acts) {
                if (a.verb().equals("PRICE")) {
                    try {
                        price = Math.max(0, Math.min(10, Integer.parseInt(a.arg().replaceAll("[^0-9]", ""))));
                    } catch (NumberFormatException ignored) {
                        price = 2;
                    }
                }
            }
            for (Action a : acts) {
                String why = null;
                switch (a.verb()) {
                    case "MOOD" -> {
                        try {
                            VillagesRebuiltApi.mood(m, p, Integer.parseInt(a.arg().replaceAll("[^0-9-]", "")));
                        } catch (NumberFormatException ignored) {
                            // no mood
                        }
                    }
                    case "FOLLOW" -> why = VillagesRebuiltApi.order(m, p, "follow", null);
                    case "STAY" -> why = VillagesRebuiltApi.order(m, p, "stay", null);
                    case "GO_HOME" -> why = VillagesRebuiltApi.order(m, p, "home", null);
                    case "STOP" -> why = VillagesRebuiltApi.order(m, p, "stop", null);
                    case "PAY" -> {
                        try {
                            why = VillagesRebuiltApi.pay(m, p, Integer.parseInt(a.arg().replaceAll("[^0-9]", "")));
                        } catch (NumberFormatException ignored) {
                            why = "cannot";
                        }
                    }
                    case "PAYS_OUT" -> {
                        try {
                            String did = VillagesRebuiltApi.paysOut(m, p, Integer.parseInt(a.arg()));
                            VillageVoices.LOG.info("[village_voices] {} said they'd pay {}: {}", m.getName().getString(),
                                    a.arg(), did == null ? "nothing owed, nothing given" : did);
                        } catch (NumberFormatException ignored) {
                            // nothing
                        }
                    }
                    case "LEND" -> {
                        try {
                            why = VillagesRebuiltApi.lend(m, p, Integer.parseInt(a.arg().replaceAll("[^0-9]", "")));
                        } catch (NumberFormatException ignored) {
                            why = VillagesRebuiltApi.lend(m, p, 2);
                        }
                    }
                    case "INTRODUCE" -> why = VillagesRebuiltApi.order(m, p, "introduce", a.arg());
                    case "CALL_GUARDS" -> why = VillagesRebuiltApi.callGuards(m, p, a.arg());
                    case "CONFESS" -> why = VillagesRebuiltApi.confess(m, p);
                    case "CORRECT" -> why = VillagesRebuiltApi.riddle(m, p);
                    case "HIDE_AND_SEEK" -> why = VillagesRebuiltApi.hideAndSeek(m, p);
                    case "VERDICT" -> why = VillagesRebuiltApi.verdict(m, p, a.arg());
                    case "REMEDY" -> why = VillagesRebuiltApi.remedy(m, p);
                    case "SERVICE" -> why = VillagesRebuiltApi.service(m, p);
                    case "JAIL" -> why = VillagesRebuiltApi.jailMe(m, p);
                    case "COMMISSION" -> why = VillagesRebuiltApi.commission(m, p, a.arg());
                    case "CHARTER" -> why = VillagesRebuiltApi.charter(m, p);
                    case "TITLE" -> why = VillagesRebuiltApi.title(m, p, a.arg());
                    case "BUILD" -> why = VillagesRebuiltApi.build(m, p, a.arg());
                    case "BUY_HOUSE", "BUYHOUSE", "BUY HOUSE" -> why = VillagesRebuiltApi.buyHouse(m, p, a.arg());
                    case "SELL_HOUSE", "SELLHOUSE", "SELL HOUSE" -> why = VillagesRebuiltApi.sellHouse(m, p);
                    case "SELL" -> why = VillagesRebuiltApi.sell(m, p, a.arg());
                    case "HAND_OVER" -> {
                        try {
                            why = VillagesRebuiltApi.handOver(m, p, Integer.parseInt(a.arg().replaceAll("[^0-9]", "")));
                        } catch (NumberFormatException ignored) {
                            why = VillagesRebuiltApi.handOver(m, p, 99);
                        }
                    }
                    case "GIVE_BACK" -> {
                        if (regard >= -10) {
                            VillagesRebuiltApi.giveBack(m, p, a.arg());
                        }
                    }
                    case "GUIDE" -> {
                        if (guide == null) {
                            why = "unknown_place";
                        } else if (price > 0 && regard < 0) {
                            VillagesRebuiltApi.offerDeal(m, p, "guide", guide, price); // pay first
                        } else if (price > 0) {
                            why = VillagesRebuiltApi.order(m, p, "guide", guide); // pay on arrival
                            if (why == null) {
                                VillagesRebuiltApi.owe(m, p, price);
                            }
                        } else {
                            why = VillagesRebuiltApi.order(m, p, "guide", guide);
                        }
                    }
                    default -> {
                    }
                }
                if (why != null) {
                    VillageVoices.LOG.info("[village_voices] {} could not {}: {}", m.getName().getString(), a.verb(), why);
                    Reactions.refused(m.getId(), a.verb(), why);
                }
            }
        });
    }

    private static final Pattern CRUDE = Pattern.compile(
            "(?i)\\b(fuck\\w*|f\\*+k\\w*|shit\\w*|bitch\\w*|ass(hole|hat|wipe)?s?|arse(hole)?s?|dicks?|dickhead\\w*|cocks?|cunt\\w*|piss\\w*"
                    + "|bastard\\w*|slut\\w*|whore\\w*|tits?|boobs?|butt(s|hole|holes|naked)?|spank\\w*|horny|sexy|naked|nude"
                    + "|wtf|stfu|crap\\w*|bollocks|twat\\w*|prick\\w*)\\b");
    private static final Pattern INSULT = Pattern.compile(
            // aimed at them: "you idiot", "you're useless", "stupid villager", "shut up"; not "the zombies are stupid"
            "(?i)(\\b(you|ya|u)(\\s+are|'re|re|\\s+r)?\\s+(an?\\s+|such\\s+an?\\s+|so\\s+|really\\s+)?"
                    + "(idiot|stupid|moron|dumb|imbecile|ugly|loser|worthless|pathetic|useless|freak|peasant|fool|scum"
                    + "|filthy|clown|halfwit|dimwit|brainless)\\w*"
                    + "|\\b(stupid|dumb|ugly|worthless|pathetic|useless|filthy|brainless)\\s+(villager|guard|elder|peasant"
                    + "|old\\s+man|old\\s+woman|kid|brat)s?\\b"
                    + "|\\b(shut\\s+up|screw\\s+you|nobody\\s+likes\\s+you|i\\s+hate\\s+you|go\\s+die|drop\\s+dead)\\b"
                    + "|^\\W*(idiot|moron|fool|loser|imbecile|halfwit|dimwit)\\b)");

    /** How rude the player's words were: 0 none, 1 crude, 2 insulting, 3 both. */
    static int rudeness(String said) {
        if (said == null) {
            return 0;
        }
        return (CRUDE.matcher(said).find() ? 1 : 0) + (INSULT.matcher(said).find() ? 2 : 0);
    }

    /** "I'm going to kill you", "I'll burn your village down", "you're dead"... */
    static final Pattern THREAT = Pattern.compile("(?i)(\\bi\\s*(['’]m|\\s+am)?\\s*(going\\s+to|gonna|about\\s+to|['’]ll|\\s+will|\\s+shall|\\s+want\\s+to)\\s+"
            + "(kill|murder|slay|stab|gut|behead|slaughter|end|hurt|burn|butcher|strangle|choke|shoot|skewer|cut|beat|smash)\\s+"
            + "(you|u|ya|ye|all\\s+of\\s+you|every\\s*one|you\\s+all|y['’]?all|your\\s+(family|kids|village))\\b"
            + "|\\byou(['’]re|\\s+are)\\s+(dead|going\\s+to\\s+die|gonna\\s+die)\\b"
            + "|\\bi(['’]ll|\\s+will|['’]m\\s+going\\s+to|\\s+am\\s+going\\s+to|['’]m\\s+gonna)\\s+(burn|raze|torch)\\s+(this|your|the)\\s+(village|town|house|home)"
            + "|\\b(hand\\s+over|give\\s+me|gimme)\\b[^.!?]{0,30}\\bor\\s+(else|i['’]ll|you['’]ll\\s+(regret|be\\s+sorry|pay))"
            + "|\\bprepare\\s+to\\s+die\\b)");

    static final Pattern BUILDINGS_TALK = Pattern.compile(
            "(?i)\\b(what\\s+(can|could|should|would)\\s+(i|we|you|the\\s+village)\\s+(have\\s+)?(build|built|request|ask\\s+for)"
                    + "|show\\s+me\\s+(the\\s+)?(buildings|building\\s+list|what\\s+.{0,20}build\\w*)"
                    + "|(list|menu)\\s+of\\s+buildings|building\\s+(list|menu|options|choices)|what\\s+buildings)");

    /** Opens the Advisor's building request screen (the server checks they are one). */
    static void buildingScreen(Mob client) {
        IntegratedServer srv = srv();
        Player cp = Minecraft.getInstance().player;
        if (srv == null || cp == null) {
            return;
        }
        UUID id = client.getUUID(), pid = cp.getUUID();
        ResourceKey<Level> dim = client.level().dimension();
        srv.execute(() -> {
            Mob m = serverMob(srv, id, dim);
            ServerPlayer p = srv.getPlayerList().getPlayer(pid);
            if (m != null && p != null) {
                VillagesRebuiltApi.buildingScreen(m, p);
            }
        });
    }

    /** Threatening words to a villager or guard: the village's law against threats (the server decides). */
    static void threat(Mob client) {
        IntegratedServer srv = srv();
        Player cp = Minecraft.getInstance().player;
        if (srv == null || cp == null || !acts(client)) {
            return;
        }
        UUID id = client.getUUID(), pid = cp.getUUID();
        ResourceKey<Level> dim = client.level().dimension();
        srv.execute(() -> {
            Mob m = serverMob(srv, id, dim);
            ServerPlayer p = srv.getPlayerList().getPlayer(pid);
            if (m != null && p != null) {
                VillagesRebuiltApi.threaten(m, p);
            }
        });
    }

    /** Small regard loss for rude or crude words (on top of how the AI felt about them). */
    static void rude(Mob client, int amount) {
        IntegratedServer srv = srv();
        Player cp = Minecraft.getInstance().player;
        if (srv == null || cp == null || amount <= 0 || !acts(client)) {
            return;
        }
        UUID id = client.getUUID(), pid = cp.getUUID();
        ResourceKey<Level> dim = client.level().dimension();
        srv.execute(() -> {
            Mob m = serverMob(srv, id, dim);
            ServerPlayer p = srv.getPlayerList().getPlayer(pid);
            if (m != null && p != null) {
                VillagesRebuiltApi.rude(m, p, amount);
            }
        });
    }

    /** After two villagers talk, their opinions of the player drift toward each other. */
    static void spreadRegard(Mob a, Mob b) {
        IntegratedServer srv = srv();
        Player cp = Minecraft.getInstance().player;
        if (srv == null || cp == null) {
            return;
        }
        UUID ia = a.getUUID(), ib = b.getUUID(), pid = cp.getUUID();
        ResourceKey<Level> dim = a.level().dimension();
        srv.execute(() -> {
            Mob ma = serverMob(srv, ia, dim), mb = serverMob(srv, ib, dim);
            ServerPlayer p = srv.getPlayerList().getPlayer(pid);
            if (ma != null && mb != null && p != null) {
                VillagesRebuiltApi.spreadRegard(ma, mb, p);
            }
        });
    }

    static boolean busy(Mob mob) {
        return VillageVoices.VR && VillagesRebuiltApi.busy(mob.getUUID());
    }

    static boolean trader(Mob mob) {
        return mob instanceof WanderingTrader;
    }
}
