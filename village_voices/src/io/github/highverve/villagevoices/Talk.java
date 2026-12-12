package io.github.highverve.villagevoices;

import io.github.highverve.actiontext.ActionTextApi;
import io.github.highverve.villagesrebuilt.VillagesRebuiltApi;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientChatEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;

/**
 * Player-to-mob conversations through the vanilla chat box: "@Name message". Opening chat while looking at a
 * talkable mob pre-fills "@Name ". The line never reaches the server; the reply comes from the local AI model.
 */
final class Talk {
    private static final Pattern ASTERISK = Pattern.compile("\\*([^*]{0,60})\\*");
    private static final Pattern NARRATION_WORDS = Pattern.compile(
            "(?i)\\b(a|an|the|and|his|her|their|he|she|they|at|to|with|while|as|into|toward|towards|back|in|away|"
                    + "closer|forward|up|down|over|head|eyes?|arms?|hands?|brow|"
                    + "(lean|tilt|nod|smil|grin|shrug|wink|frown|glar|look|star|point|wav|cross|fold|roll|rais|turn|"
                    + "step|paus|blush|gestur|squint|narrow|clench|pat|tap|lift|shak|scratch|rub|walk|snort|scoff|"
                    + "laugh|chuckl|giggl|snap|sneer|smirk|beam|cring|flinch|wince|gasp|grunt)\\w*)\\b");
    /** Something upsetting just happened: the catch-word comes out more, and startled. */
    private static final Pattern STRESS = Pattern.compile(
            "(?i)\\b(hurt|frighten\\w*|scared|afraid|stole|steal\\w*|take \\S+ out of|threat\\w*|attack\\w*|on fire|"
                    + "monsters?|abandon\\w*|alone|cheated|betray\\w*|harmful|banished|scrawl|deface)\\b");
    /** Emoji and pictographs: never spoken. */
    private static final Pattern EMOJI = Pattern.compile("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]");
    private static UUID prefillTarget;
    /** Offers to guide or introduce, waiting for the traveler's yes (mob -> the actions, and when offered). */
    private static final java.util.Map<UUID, List<Life.Action>> OFFERED = new java.util.HashMap<>();
    private static final java.util.Map<UUID, Long> OFFERED_AT = new java.util.HashMap<>();
    private static EditBox chatBox;
    private static final java.util.Random RNG = new java.util.Random();
    private static final String[] AGREED = {"Alright.", "Very well.", "Hmm, alright.", "Fine, then."};

    private Talk() {
    }

    // ---------------------------------------------------------------- chat box hooks

    static void onScreenInit(ScreenEvent.Init.Post e) {
        if (!(e.getScreen() instanceof ChatScreen)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        boolean jailed = VillageVoices.VR && mc.player != null && VillagesRebuiltApi.jailAsked(mc.player.getUUID());
        boolean voting = VillageVoices.VR && !jailed && mc.player != null && VillagesRebuiltApi.voteNear(mc.player.getUUID());
        if (!voting && !jailed && !Ai.enabled()) {
            return;
        }
        Mob target = voting || jailed ? null : lookedAt(mc.player, VoicesSettings.get().aiTalkRange);
        prefillTarget = null;
        String prefill = null;
        if (jailed) {
            prefill = "@jail ";
        } else if (voting) {
            prefill = "@vote ";
        } else if (target != null) {
            prefill = "@" + Persona.of(target).name + " ";
        } else if (VoicesSettings.get().aiGroupPrefill && onScreenTalkers(mc.player, 10).size() >= 2) {
            prefill = "@all ";
        }
        if (prefill == null) {
            return;
        }
        for (var l : e.getListenersList()) {
            if (l instanceof EditBox box) {
                chatBox = box;
                if (box.getValue().isEmpty()) {
                    box.setValue(prefill);
                    prefillTarget = target != null ? target.getUUID() : null;
                }
                return;
            }
        }
    }

    private static int typingTick;

    /** While the chat box is open with "@Name ...", that mob stays put and doesn't wander off mid-sentence. */
    static void tickTyping(Minecraft mc) {
        if (!(mc.screen instanceof ChatScreen) || chatBox == null || mc.player == null || ++typingTick % 10 != 0) {
            if (!(mc.screen instanceof ChatScreen)) {
                chatBox = null;
            }
            return;
        }
        String v = chatBox.getValue();
        if (v == null || !v.startsWith("@") || v.length() < 3) {
            return;
        }
        String lower = v.substring(1).toLowerCase(Locale.ROOT);
        double hear = VoicesSettings.get().aiHearRange;
        Mob best = null;
        int bestScore = -1;
        for (Mob m : mc.level.getEntitiesOfClass(Mob.class, mc.player.getBoundingBox().inflate(hear),
                m -> Persona.talkable(m) && m.distanceToSqr(mc.player) <= hear * hear)) {
            String n = Persona.of(m).name;
            for (String cand : new String[]{n, Persona.firstName(n)}) {
                String c = cand.toLowerCase(Locale.ROOT);
                if (c.length() >= 2 && lower.startsWith(c)
                        && (lower.length() == c.length() || !Character.isLetterOrDigit(lower.charAt(c.length())))) {
                    int score = c.length() * 4 + (m.getUUID().equals(prefillTarget) ? 2 : 0);
                    if (score > bestScore) {
                        bestScore = score;
                        best = m;
                    }
                }
            }
        }
        if (best != null && !Life.busy(best)) {
            Holds.hold(best, mc.player, 30);
        }
    }

    /** Mobs that speak in words, awake, within {@code range} blocks and in view, nearest first. */
    static List<Mob> onScreenTalkers(LocalPlayer player, double range) {
        List<Mob> out = player.level().getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(range), m ->
                m.isAlive() && !m.isSleeping() && Persona.speaksWords(m) && m.distanceToSqr(player) <= range * range
                        && inView(player, m));
        out.sort(Comparator.comparingDouble(m -> m.distanceToSqr(player)));
        return out;
    }

    static boolean inView(LocalPlayer player, Mob m) {
        Vec3 to = m.getBoundingBox().getCenter().subtract(player.getEyePosition());
        double len = to.length();
        return len > 0.01 && to.scale(1 / len).dot(player.getViewVector(1f)) > 0.5 && Sight.sees(player, m);
    }

    static void onChat(ClientChatEvent e) {
        String msg = e.getMessage();
        if (VillageVoices.VR && msg != null && msg.toLowerCase(Locale.ROOT).matches("@jail(\\s.*)?")) {
            // in jail with the fines read: pay, or refuse
            e.setCanceled(true);
            remember(msg);
            VoteSpeech.jail(msg.substring(5).trim());
            return;
        }
        if (VillageVoices.VR && msg != null && msg.toLowerCase(Locale.ROOT).matches("@vote(\\s.*)?")) {
            // a vote at the village bell: read as a yes or a no (plain words at once, the model for the rest)
            e.setCanceled(true);
            remember(msg);
            VoteSpeech.vote(msg.substring(5).trim());
            return;
        }
        if (msg == null || !msg.startsWith("@") || !Ai.enabled()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            return;
        }
        String rest = msg.substring(1);
        Mob target = null;
        int best = -1;
        String lowerRest = rest.toLowerCase(Locale.ROOT);
        double hear = VoicesSettings.get().aiHearRange;
        if (lowerRest.startsWith("all") && (lowerRest.length() == 3 || !Character.isLetterOrDigit(lowerRest.charAt(3)))) {
            e.setCanceled(true);
            remember(msg);
            String said = rest.substring(3).replaceFirst("^[\\s,:;!.-]+", "").trim();
            if (said.isEmpty()) {
                said = "Hello, everyone.";
            }
            List<Mob> group = onScreenTalkers(mc.player, hear);
            if (group.isEmpty()) {
                group = mc.level.getEntitiesOfClass(Mob.class, mc.player.getBoundingBox().inflate(8),
                        m -> m.isAlive() && !m.isSleeping() && Persona.speaksWords(m));
                group.sort(Comparator.comparingDouble(m -> m.distanceToSqr(mc.player)));
            }
            if (group.isEmpty()) {
                log(Component.literal("[You → everyone] ").withStyle(ChatFormatting.GRAY)
                        .append(Component.literal(said).withStyle(ChatFormatting.WHITE)), VoicesSettings.get().aiChatLog);
                mc.player.displayClientMessage(Component.literal("No one is close enough to hear you.")
                        .withStyle(ChatFormatting.GRAY), true);
                return;
            }
            // someone in the crowd named in the message? then only they answer
            Mob named = null;
            int bestLen = 0;
            List<Mob> hearers = mc.level.getEntitiesOfClass(Mob.class, mc.player.getBoundingBox().inflate(hear),
                    m -> Persona.talkable(m) && !m.isSleeping() && m.distanceToSqr(mc.player) <= hear * hear);
            for (Mob m : hearers) {
                String n = Persona.of(m).name;
                for (String cand : new String[]{n, Persona.firstName(n)}) {
                    if (cand.length() >= 3 && cand.length() > bestLen && java.util.regex.Pattern.compile(
                            "(?i)(?<![\\p{L}\\d])" + java.util.regex.Pattern.quote(cand) + "(?![\\p{L}\\d])").matcher(said).find()) {
                        bestLen = cand.length();
                        named = m;
                    }
                }
            }
            if (named != null) {
                say(named, Persona.of(named), said, group, true);
                return;
            }
            // usually the nearest answers, sometimes one of the next two
            int pick = RNG.nextDouble() < 0.6 ? 0 : RNG.nextInt(Math.min(3, group.size()));
            Mob responder = group.get(pick);
            say(responder, Persona.of(responder), said, group);
            return;
        }
        List<Mob> near = mc.level.getEntitiesOfClass(Mob.class, mc.player.getBoundingBox().inflate(hear),
                m -> Persona.talkable(m) && m.distanceToSqr(mc.player) <= hear * hear);
        near.sort(Comparator.comparingDouble(m -> m.distanceToSqr(mc.player)));
        for (Mob m : near) {
            String n = Persona.of(m).name;
            for (String cand : new String[]{n, Persona.firstName(n)}) {
                String c = cand.toLowerCase(Locale.ROOT);
                boolean match = lowerRest.startsWith(c)
                        && (lowerRest.length() == c.length() || !Character.isLetterOrDigit(lowerRest.charAt(c.length())));
                int score = c.length() * 4 + (m.getUUID().equals(prefillTarget) ? 2 : 0);
                if (match && score > best) {
                    best = score;
                    target = m;
                }
            }
        }
        if (target == null) {
            return; // not one of ours; let it through as normal chat
        }
        e.setCanceled(true);
        Persona p = Persona.of(target);
        String said = rest.length() > 0 ? rest.substring(Math.min(rest.length(), matchedLength(rest, p.name)))
                .replaceFirst("^[\\s,:;!.-]+", "").trim() : "";
        if (said.isEmpty()) {
            said = "Hello.";
        }
        remember(msg);
        ask(target, said);
    }

    /**
     * Says something to one mob, as "@Name ..." does; from chat, or from the Villages: Rebuilt talk box. False when
     * it was taken another way (settling a fine, asking to be jailed): no answer is coming.
     */
    static boolean ask(Mob target, String said) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || !target.isAlive()) {
            return false;
        }
        Persona p = Persona.of(target);
        if (VillageVoices.VR && Life.isGuard(target)) {
            int fine = VillagesRebuiltApi.fineWord(said);
            if (fine > 0) { // "@Guard pay|service|jail": settled by the village, not the model
                mc.player.connection.sendCommand("villagesrebuilt fine " + target.getUUID() + " " + fine);
                return false;
            }
        }
        if (Life.isGuard(target) && JAIL_ASK.matcher(said.toLowerCase(Locale.ROOT)).find() && askJail(target, p, said)) {
            return false; // a guard asked to take them to jail, and did
        }
        if (VillageVoices.VR && (mc.getSingleplayerServer() == null // on a server, only it knows who's asking: sent on
                || VillagesRebuiltApi.voteAsked(target.getUUID(), mc.player.getUUID()))) {
            VoteSpeech.answer(target.getUUID(), said); // they asked the Elder for a vote: this may be the answer
        }
        say(target, p, said, null);
        return true;
    }

    /**
     * What the talk box showed this mob saying before the player spoke (a scripted line, say): kept as their own last
     * line, so the model sees it as something they said to the player, not the other way round. Skipped when it's
     * already their last line (an answer of theirs), or when they're no talker.
     */
    static void heard(Mob target, String heard) {
        if (heard == null || heard.isBlank() || !target.isAlive()) {
            return;
        }
        Persona p = Persona.of(target);
        if (!p.speaks) {
            return;
        }
        Memory.Data mem = Memory.get(p.uuid, p.name);
        String h = heard.trim();
        for (int i = mem.recent.size() - 1; i >= 0; i--) {
            Memory.Line l = mem.recent.get(i);
            if (l.who != null && l.who.equals(mem.name)) {
                if (h.equals(l.text == null ? null : l.text.trim())) {
                    return; // already theirs
                }
                break;
            }
        }
        mem.recent.add(new Memory.Line(mem.name, h));
        while (mem.recent.size() > Memory.RECENT_MAX) {
            mem.recent.remove(0);
        }
    }

    /** Mob -> answers still on their way from the model (several can queue: a reaction, then a question). */
    private static final java.util.Map<UUID, Integer> THINKING = new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether an answer from this mob is still on its way. */
    static boolean thinking(Mob mob) {
        Long at = THINKING_AT.get(mob.getUUID()); // one lost on the way stops counting after two minutes
        return THINKING.containsKey(mob.getUUID()) && at != null && System.currentTimeMillis() - at < 120_000;
    }

    private static final java.util.Map<UUID, Long> THINKING_AT = new java.util.concurrent.ConcurrentHashMap<>();

    /** A mob's line: in the talk box when it's open with them (Villages: Rebuilt), otherwise over their head. */
    static void speak(Mob target, String text) {
        if (VillageVoices.VR && VillagesRebuiltApi.inTalkBox(target)) {
            ActionTextApi.clear(target);
            VillagesRebuiltApi.replied(target, text);
        } else {
            ActionTextApi.say(target, text);
        }
    }

    /** Asking a guard to be jailed (to serve a fine as time) is done at once, not left to the model. */
    private static final Pattern JAIL_ASK = Pattern.compile("\\b(jail me|send me to (jail|a cell|prison)|take me to (jail|a cell|prison)"
            + "|put me in (jail|a cell|prison)|throw me in (jail|a cell|prison)|lock me up|imprison me|arrest me"
            + "|serve (my|the) (time|sentence|fine)|do (my|the) time|(go|going) to (jail|prison)|(rather|prefer) (go to )?(jail|prison)"
            + "|i'?ll (take|serve) (the )?(jail|time))\\b");

    private static final String[] JAIL_OK = {"Right. Come with me.", "Fine. This way, then.", "As you like. Off to a cell.",
            "Hmph. Into the cell with you.", "Your choice. Walk with me."};

    /** The guard takes them to a cell (true), or can't (false: the model answers, knowing why). */
    private static boolean askJail(Mob guard, Persona p, String said) {
        Minecraft mc = Minecraft.getInstance();
        var srv = Life.srv();
        if (srv == null || mc.player == null) {
            return false;
        }
        UUID pid = mc.player.getUUID(), gid = guard.getUUID();
        String why;
        try {
            why = srv.submit(() -> {
                var sp = srv.getPlayerList().getPlayer(pid);
                Entity g = sp == null ? null : sp.serverLevel().getEntity(gid);
                return g instanceof Mob gm ? VillagesRebuiltApi.jailMe(gm, sp) : "no_cell";
            }).get(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ex) {
            return false;
        }
        if (why != null) {
            VillageVoices.LOG.info("[village_voices] {} couldn't take them to jail: {}", p.name, why);
            return false;
        }
        log(Component.literal("[You → " + p.name + "] ").withStyle(ChatFormatting.GRAY)
                .append(Component.literal(said).withStyle(ChatFormatting.WHITE)), VoicesSettings.get().aiChatLog);
        String line = JAIL_OK[RNG.nextInt(JAIL_OK.length)];
        ActionTextApi.say(guard, line);
        logReply(p.name, line);
        return true;
    }

    private static void remember(String msg) {
        var chat = Minecraft.getInstance().gui.getChat();
        var recent = chat.getRecentChat();
        if (recent.isEmpty() || !msg.equals(recent.get(recent.size() - 1))) {
            chat.addRecentChat(msg);
        }
    }

    private static int matchedLength(String rest, String name) {
        if (rest.toLowerCase(Locale.ROOT).startsWith(name.toLowerCase(Locale.ROOT))) {
            return name.length();
        }
        return Persona.firstName(name).length();
    }

    /** The talkable mob under the crosshair within {@code range} blocks (with line of sight), or null. */
    static Mob lookedAt(LocalPlayer player, double range) {
        if (player == null) {
            return null;
        }
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(player.getViewVector(1f).scale(range));
        Mob best = null;
        double bestD = Double.MAX_VALUE;
        for (Mob m : player.level().getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(range),
                Persona::talkable)) {
            AABB box = m.getBoundingBox().inflate(0.3);
            var hit = box.clip(eye, end);
            if (hit.isPresent()) {
                double d = eye.distanceToSqr(hit.get());
                if (d < bestD && Sight.sees(player, m)) {
                    bestD = d;
                    best = m;
                }
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- one-to-one conversation

    /** @param group everyone addressed by "@all" (null for a one-to-one line) */
    private static void say(Mob target, Persona p, String said, List<Mob> group) {
        say(target, p, said, group, false);
    }

    /** @param namedInGroup an "@all" message that mentioned this mob by name: only they answer, nobody chimes in. */
    private static void say(Mob target, Persona p, String said, List<Mob> group, boolean namedInGroup) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        String you = player.getName().getString();
        boolean event = said.startsWith("(");
        if (!event) {
            String told = Names.detect(said, you);
            if (told != null) {
                Names.learn(target, told);
                if (group != null) {
                    for (Mob m : group) {
                        Names.learn(m, told);
                    }
                }
            }
            if (Life.BUILDINGS_TALK.matcher(said).find()) {
                Life.buildingScreen(target); // an Advisor's list of what the village can build
            }
            if (Life.THREAT.matcher(said).find()) {
                Life.threat(target);
                Voice.grudge(target, "threat", "threatened you");
                VillageVoices.LOG.info("[village_voices] {} was threatened", p.name);
            }
            int rude = Life.rudeness(said);
            if (rude > 0) {
                Life.rude(target, rude); // crude 1, insulting 2, both 3
                if (rude >= 2) {
                    Voice.grudge(target, "insult", "insulted you to your face");
                }
                VillageVoices.LOG.info("[village_voices] {} took offense ({})", p.name,
                        rude == 1 ? "crude" : rude == 2 ? "insulting" : "crude and insulting");
            }
            log(Component.literal("[You → " + (group != null ? "everyone" : p.name) + "] ").withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(said).withStyle(ChatFormatting.WHITE)), VoicesSettings.get().aiChatLog);
        }

        if (!p.speaks) {
            // Animals and mindless creatures never speak in words: answer with one of their sound lines.
            String line = ActionTextApi.cannedLine(target, "greet", "stared", "idle");
            if (line != null) {
                speak(target, line);
                logReply(p.name, line);
            }
            return;
        }
        if (Chatter.isInConversation(target)) {
            Chatter.playerJoins(target, p, said);
            return;
        }
        if (!(VillageVoices.VR && VillagesRebuiltApi.inTalkBox(target))) {
            ActionTextApi.thinking(target); // the talk box shows its own ". . ."
        }
        Holds.hold(target, player, 20 * 30);
        Memory.Data mem = Memory.get(p.uuid, p.name);
        List<Ai.Msg> msgs = new ArrayList<>();
        String know = knowledgeBlock(said);
        String extra = know;
        if (namedInGroup) {
            extra += "\nThe traveler spoke to everyone nearby and mentioned you by name, so you answer (for example,"
                    + " let them know you're right here).";
        }
        if (group != null) {
            List<String> names = new ArrayList<>();
            for (Mob m : group) {
                if (m != target && names.size() < 5) {
                    names.add(Persona.of(m).name);
                }
            }
            String g = "The traveler spoke to everyone nearby" + (names.isEmpty() ? "" : " (you, " + String.join(", ", names) + ")")
                    + ", and you are the one who answers.";
            extra = know == null ? g : g + "\n" + know;
        }
        StringBuilder topicText = new StringBuilder(said);
        for (int i = Math.max(0, mem.recent.size() - 6); i < mem.recent.size(); i++) {
            topicText.append(' ').append(mem.recent.get(i).text);
        }
        String topic = topicText.toString().toLowerCase(java.util.Locale.ROOT);
        Life.Snapshot snap = Life.snapshot(target, topic);
        String actions = Life.promptBlock(p, snap, you);
        String sys = systemPrompt(p, player, mem, actions, 1, topic);
        final long gameTime = target.level().getGameTime();
        final long today = target.level().getDayTime() / 24000L;
        int regard = snap != null ? snap.regard() : 0;
        List<String> voice = new ArrayList<>();
        if (!event) {
            voice.add(Voice.greeting(mem, you, gameTime, today));
        }
        voice.addAll(Voice.manner(p, you, regard, Moods.title()));
        String duty = Voice.duty(target);
        if (duty != null) {
            voice.add(duty);
        }
        if (!p.child && actions != null && (actions.contains("Your child is") || actions.contains("Your children are"))) {
            voice.add("You're protective of your children: if " + you + " is around them or asks about them, you're"
                    + " watchful (warmer if you trust " + you + ").");
        }
        voice.addAll(Voice.notes(mem, you, today));
        String feel = feeling(target, said, event, snap != null ? snap.status() : null, regard);
        if (feel != null) {
            voice.add(feel + " Let it show in how you speak, first of all.");
        }
        if (!mem.openers.isEmpty()) {
            voice.add("Your last replies began with: " + String.join(", ", mem.openers) + ". Begin this one differently.");
        }
        if (!event) {
            Voice.notePromise(mem, said, today);
        }
        float hpNow = target.getHealth() / Math.max(1f, target.getMaxHealth());
        final boolean stress = target.hurtTime > 0 || hpNow < 0.5f || regard <= -25
                || event && STRESS.matcher(said).find();
        final boolean cold = regard <= -25 && !event;
        msgs.add(new Ai.Msg("system", sys));
        for (Memory.Line l : mem.recent) {
            boolean isMob = l.who != null && l.who.equals(mem.name);
            msgs.add(new Ai.Msg(isMob ? "assistant" : "user", l.text));
        }
        String last = liveFacts(p, player, mem, topic) + "\n" + Names.apply("(How you're talking:\n- "
                + String.join("\n- ", voice) + ")", you, Names.known(p.mob, mem, you)) + (extra != null ? "\n" + extra : "") + "\n\n" + said;
        final String context = sys + "\n" + last;
        msgs.add(new Ai.Msg("user", last));
        try {
            java.nio.file.Files.writeString(VoicesSettings.dir().resolve("last-prompt.txt"), sys
                    + "\n--- (" + mem.recent.size() + " earlier lines)\n--- last message:\n" + last,
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            // troubleshooting aid only
        }
        final long day = target.level().getDayTime() / 24000L;
        List<String> mine = new ArrayList<>();
        for (int i = mem.recent.size() - 1; i >= 0 && mine.size() < 4; i--) {
            Memory.Line l = mem.recent.get(i);
            if (l.who != null && l.who.equals(mem.name)) {
                mine.add(l.text);
            }
        }
        THINKING.merge(target.getUUID(), 1, Integer::sum);
        THINKING_AT.put(target.getUUID(), System.currentTimeMillis());
        chatFresh(msgs, know != null ? 200 : 150, mine).whenComplete((reply, err) -> mc.execute(() -> {
            THINKING.computeIfPresent(target.getUUID(), (k, n) -> n > 1 ? n - 1 : null);
            if (!target.isAlive()) {
                return;
            }
            List<Life.Action> acts = Life.parse(reply);
            if (event) {
                // reacting to something that just happened: feelings only, never a new order (avoids loops); and
                // never a loss: nothing the traveler said caused it
                acts.removeIf(a -> !a.verb().equals("MOOD") || a.arg() == null || a.arg().contains("-"));
            } else {
                UUID tid = target.getUUID();
                Life.tidy(target, p.child, snap != null ? snap.status() : null, said, Life.strip(reply), acts);
                boolean leads = Life.has(acts, "GUIDE") || Life.has(acts, "INTRODUCE") || Life.has(acts, "HIDE_AND_SEEK");
                Long at = OFFERED_AT.get(tid);
                boolean fresh = at != null && System.currentTimeMillis() - at < 180_000;
                if (leads && Life.onlyOffered(Life.strip(reply), said)) {
                    // just an offer: wait for a yes before setting off
                    List<Life.Action> held = new ArrayList<>();
                    for (Life.Action a : acts) {
                        if (a.verb().equals("GUIDE") || a.verb().equals("INTRODUCE") || a.verb().equals("PRICE")
                                || a.verb().equals("HIDE_AND_SEEK")) {
                            held.add(a);
                        }
                    }
                    acts.removeAll(held);
                    OFFERED.put(tid, held);
                    OFFERED_AT.put(tid, System.currentTimeMillis());
                    VillageVoices.LOG.info("[village_voices] {} offered {}; waiting for an answer", p.name, held);
                } else {
                    if (!leads && fresh && Life.accepts(said) && OFFERED.containsKey(tid)) {
                        acts.addAll(OFFERED.get(tid));
                        VillageVoices.LOG.info("[village_voices] {}: offer accepted, {}", p.name, OFFERED.get(tid));
                    }
                    OFFERED.remove(tid);
                    OFFERED_AT.remove(tid);
                }
                Life.addPlainOrders(target, said, acts);
                Life.addPlainPayment(Life.strip(reply), acts);
                Life.addPlainTitle(said, Life.strip(reply), acts);
            }
            if (!acts.isEmpty()) {
                VillageVoices.LOG.info("[village_voices] {} actions: {}", p.name, acts);
            }
            String text = err == null ? clean(Life.strip(reply), p, know != null,
                    Life.has(acts, "PRICE") || Life.has(acts, "PAY") || Life.has(acts, "HAND_OVER") || Life.has(acts, "LEND") || Life.has(acts, "SELL") || event && said.contains("emerald")) : null;
            if (text != null) {
                Life.apply(target, acts);
            }
            if (text == null) {
                ActionTextApi.clear(target);
                if (err != null) {
                    warnFailure(err);
                }
                boolean order = acts.stream().anyMatch(a -> !a.verb().equals("MOOD"));
                if (err == null) {
                    VillageVoices.LOG.info("[village_voices] {}'s reply had nothing sayable left: {}", p.name, reply);
                }
                if (err == null && order) {
                    // a bare tag the village will refuse anyway: skip the "Alright." and go straight to saying no
                    for (Life.Action a : acts) {
                        String no = a.verb().equals("MOOD") ? null : Life.wouldRefuse(p, snap, a.verb());
                        if (no != null) {
                            Reactions.refused(target.getId(), a.verb(), no);
                            Holds.hold(target, player, 60);
                            return;
                        }
                    }
                    // the words got lost, but they did agree to something: do it (a refusal still gets spoken)
                    Life.apply(target, acts);
                    speak(target, AGREED[RNG.nextInt(AGREED.length)]);
                    Holds.hold(target, player, 60);
                    return;
                }
                String canned = ActionTextApi.cannedLine(target, "greet", "idle");
                if (canned != null) {
                    speak(target, canned);
                }
                Holds.hold(target, player, 60);
                return;
            }
            text = Voice.noInventedNames(text, context);
            text = Voice.freshOpener(mem, text);
            if (cold) {
                String[] first = text.split("(?<=[.!?…])\\s+", 2);
                text = first[0];
            }
            text = Voice.flavor(p, text, stress, 0.22);
            speak(target, text);
            Holds.hold(target, player, 20 * 12);
            logReply(p.name, text);
            Memory.addExchange(mem, you, said, text, day);
            mem.lastTalkTime = gameTime;
            Voice.noteStory(mem, text);
            Voice.noteOpener(mem, text);
            for (Life.Action a : acts) {
                if (a.verb().equals("MOOD") && a.arg() != null) {
                    String v = a.arg().trim();
                    int sign = v.startsWith("-") ? -1 : v.matches("\\+?[1-9].*") ? 1 : 0;
                    if (sign != 0) {
                        mem.lastMood = sign;
                        mem.lastMoodDay = day;
                    }
                }
            }
            Memory.save(p.uuid);
            maybeSummarize(p, mem, you);
            if (!namedInGroup && !event) {
                chimeIn(target, p, said, text, group);
            }
        }));
    }

    /** Reacts in words to something that just happened ("(The traveler hands you a Bread...)"). */
    static void react(Mob target, String event) {
        if (!target.isAlive() || Chatter.isInConversation(target)) {
            return;
        }
        say(target, Persona.of(target), event, null, false);
    }

    /** Sometimes a villager standing nearby adds one remark of their own to what was just said. */
    private static void chimeIn(Mob first, Persona pf, String said, String reply, List<Mob> group) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        VoicesSettings cfg = VoicesSettings.get();
        boolean hot = Life.THREAT.matcher(said).find() || Life.rudeness(said) > 0;
        double chance = group != null ? cfg.aiGroupChimeInChance : cfg.aiChimeInChance;
        if (player == null || RNG.nextDouble() >= (hot ? Math.max(0.7, chance) : chance)) {
            return;
        }
        boolean raider = first instanceof net.minecraft.world.entity.raid.Raider;
        List<Mob> pool = group != null ? new ArrayList<>(group)
                : player.level().getEntitiesOfClass(Mob.class, first.getBoundingBox().inflate(8), m -> true);
        pool.removeIf(m -> m == first || !m.isAlive() || m.isSleeping() || !Persona.speaksWords(m)
                || Chatter.isInConversation(m) || m.distanceToSqr(player) > 14 * 14
                || (m instanceof net.minecraft.world.entity.raid.Raider) != raider);
        if (pool.isEmpty()) {
            return;
        }
        String low = said.toLowerCase(Locale.ROOT);
        pool.sort(Comparator.comparingDouble(m -> (low.contains(Persona.firstName(Persona.of(m).name).toLowerCase(Locale.ROOT))
                ? -1000 : 0) + m.distanceToSqr(player)));
        Mob b = pool.get(0);
        Persona pb = Persona.of(b);
        Memory.Data mb = Memory.get(pb.uuid, pb.name);
        String you = player.getName().getString();
        String extra = "Just now the traveler " + you + " said to " + (group != null ? "everyone nearby" : pf.name)
                + ": \"" + said + "\"\n" + pf.name + " answered: \"" + reply + "\"\n"
                + "You overheard and chime in with ONE short remark (under 20 words), to the traveler or to "
                + pf.name + ". " + (hot ? "What the traveler said shocked you: react to it (alarmed, scolding or"
                + " scornful, as fits you)." : "You might agree, disagree, tease, or add something useful.");
        List<Ai.Msg> msgs = List.of(new Ai.Msg("system", systemPrompt(pb, player, mb, extra)),
                new Ai.Msg("user", "(" + pb.name + " chimes in)"));
        ActionTextApi.thinking(b);
        Holds.hold(b, player, 20 * 20);
        final long day = b.level().getDayTime() / 24000L;
        Ai.chat(msgs, 80).whenComplete((txt, err) -> mc.execute(() -> {
            String text = err == null ? clean(txt, pb) : null;
            if (!b.isAlive()) {
                return;
            }
            if (text == null) {
                ActionTextApi.clear(b);
                Holds.hold(b, player, 20);
                return;
            }
            text = Voice.flavor(pb, text, hot, 0.2);
            ActionTextApi.say(b, text);
            Holds.hold(b, player, 20 * 10);
            logReply(pb.name, text);
            Memory.addExchange(mb, you, "(to " + pf.name + ") " + said, text, day);
            Memory.save(pb.uuid);
        }));
    }

    static void logReply(String name, String text) {
        log(Component.literal("[" + name + "] ").withStyle(ChatFormatting.GOLD)
                .append(Component.empty().withStyle(ChatFormatting.WHITE).append(io.github.highverve.actiontext.Markup.parse(text, true))),
                VoicesSettings.get().aiChatLog);
    }

    /** Adds a line to chat history if that's wanted, and always when Action Text's bubbles are off: chat is then the only place to read it. */
    static void log(MutableComponent c, boolean enabled) {
        if (VillageVoices.VR && VillagesRebuiltApi.talkBoxOpen()) {
            quietly(c); // the talk box shows it: kept in chat, without popping up over the hotbar
        } else if (enabled || !ActionTextApi.enabled()) {
            Minecraft.getInstance().gui.getChat().addMessage(c);
        }
    }

    private static java.lang.reflect.Field trimmed;

    /** Into chat history without the pop-up: the new lines are marked as shown long ago (they're there when chat opens). */
    @SuppressWarnings("unchecked")
    private static void quietly(MutableComponent c) {
        Minecraft mc = Minecraft.getInstance();
        var chat = mc.gui.getChat();
        try {
            if (trimmed == null) {
                trimmed = net.minecraft.client.gui.components.ChatComponent.class.getDeclaredField("trimmedMessages");
                trimmed.setAccessible(true);
            }
            List<net.minecraft.client.GuiMessage.Line> lines = (List<net.minecraft.client.GuiMessage.Line>) trimmed.get(chat);
            chat.addMessage(c);
            int old = mc.gui.getGuiTicks() - 1000;
            // newest first: this message's lines run from the top down to the one before the last message's end
            for (int i = 0; i < lines.size() && (i == 0 || !lines.get(i).endOfEntry()); i++) {
                var l = lines.get(i);
                lines.set(i, new net.minecraft.client.GuiMessage.Line(old, l.content(), l.tag(), l.endOfEntry()));
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            chat.addMessage(c); // can't hide it: shown as usual
        }
    }

    static void warnFailure(Throwable err) {
        VillageVoices.LOG.warn("[village_voices] AI request failed: {}", err.toString());
        if (Ai.shouldWarn()) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.displayClientMessage(Component.literal("Village Voices: local AI not reachable at "
                        + VoicesSettings.get().aiUrl + " (using normal lines)").withStyle(ChatFormatting.YELLOW), true);
            }
        }
    }

    /** Every few exchanges, has the model fold the recent lines into the mob's long-term summary. */
    private static void maybeSummarize(Persona p, Memory.Data mem, String you) {
        if (mem.sinceSummary < 3 || Ai.pending() > 0) {
            return;
        }
        mem.sinceSummary = 0;
        StringBuilder sb = new StringBuilder();
        sb.append("Previous notes: ").append(mem.summary.isEmpty() ? "(none)" : mem.summary).append("\n");
        sb.append("Recent conversation:\n");
        for (Memory.Line l : mem.recent) {
            sb.append(l.who).append(": ").append(l.text).append("\n");
        }
        List<Ai.Msg> msgs = List.of(
                new Ai.Msg("system", "You keep short memory notes for " + p.name + ", a character in a village. "
                        + "Write what " + p.name + " knows and feels about " + you + " and what they talked about, "
                        + "in under 60 words, third person, plain sentences. Keep important older facts. Do not record "
                        + "claims about where other villagers are or what their jobs are, and do not record rumors or "
                        + "gossip heard from others as facts."),
                new Ai.Msg("user", sb.toString()));
        Ai.chat(msgs, 140).whenComplete((sum, err) -> Minecraft.getInstance().execute(() -> {
            if (err == null && sum != null && !sum.isBlank()) {
                mem.summary = sum.replaceAll("\\s+", " ").trim();
                if (mem.summary.length() > 600) {
                    mem.summary = mem.summary.substring(0, 600);
                }
                Memory.save(p.uuid);
            }
        }));
    }

    // ---------------------------------------------------------------- prompt

    /** System prompt with personality, rules and facts. {@code other} = conversation partner (chatter) or null. */
    static String systemPrompt(Persona p, LocalPlayer player, Memory.Data mem, String extra) {
        return systemPrompt(p, player, mem, extra, 0, null);
    }

    /** The newest, ever-changing facts, sent along with the newest message rather than in the system prompt. */
    static String liveFacts(Persona p, LocalPlayer player, Memory.Data mem, String topic) {
        StringBuilder sb = new StringBuilder("(Right now:\n");
        for (String f : facts(p, player, mem, 2, topic)) {
            sb.append("- ").append(f).append("\n");
        }
        return Names.apply(sb.append(")").toString(), player.getName().getString(),
                Names.known(p.mob, mem, player.getName().getString()));
    }

    static String systemPrompt(Persona p, LocalPlayer player, Memory.Data mem, String extra, int part, String topic) {
        String you = player.getName().getString();
        StringBuilder sb = new StringBuilder();
        sb.append("You are ").append(p.describe()).append(", living in the world of Minecraft.\n");
        sb.append("Personality: ").append(p.traits()).append(".\n");
        if (!(p.mob instanceof net.minecraft.world.entity.raid.Raider)) {
            sb.append("Toward travelers: ").append(p.disposition()).append(". Villagers are kind at heart; your mood ")
                    .append("toward the traveler follows how they treat you and what you remember of them.\n");
        }
        String rules = p.rules();
        if (!rules.isEmpty()) {
            sb.append(rules).append("\n");
        }
        String style = Voice.style(p, extra != null && extra.contains("You are the elder of"));
        if (!style.isEmpty()) {
            sb.append(style).append("\n");
        }
        sb.append("""
                Stay in character as %s and answer %s, a traveler, in 1-2 short sentences (under 35 words) unless asked about something in your Knowledge.
                Speak plainly in your own voice. No narration, no stage directions, no quotation marks, no emoji. \
                Never write sounds, actions or gestures such as *sigh*, *heh*, *leans in* or *smiles*.
                Never name your feelings in asterisks (*happy*, *sweet*): let the words carry them.
                Never explain how a thing is made or crafted unless the facts say so: if asked, say you're not sure.
                Never mention being an AI, a game, or game terms (mobs, spawning, blocks, chunks, health points, players).
                Refer to %s by name or as "the traveler", never as he or she.
                Only mention places, people and events from the facts below; never invent new ones. Use a fact only \
                when it fits naturally; do not list them.
                """.formatted(p.name, you, you));
        sb.append("Facts:\n");
        for (String f : facts(p, player, mem, part, topic)) {
            sb.append("- ").append(f).append("\n");
        }
        if (part == 1) {
            sb.append("- More facts, about this very moment, come in brackets (Right now: ...) with the traveler's newest")
                    .append(" words; they are facts too, and newer than anything above.\n");
        }
        if (extra != null) {
            sb.append(extra).append("\n");
        }
        return Names.apply(sb.toString(), you, Names.known(p.mob, mem, you));
    }

    static List<String> facts(Persona p, LocalPlayer player, Memory.Data mem) {
        return facts(p, player, mem, 0, null);
    }

    private static final java.util.regex.Pattern PEOPLE_TALK = java.util.regex.Pattern.compile(
            "\\b(where|who|whom|find|meet|introduce|anyone|someone|somebody|seen|looking for|take me|show me)\\b");
    private static final java.util.regex.Pattern BLOCK_TALK = java.util.regex.Pattern.compile(
            "\\b(anvil|craft\\w*|table|furnace|smoker|chest|workstation|station|grindstone|stonecutter|loom|lectern"
                    + "|enchant\\w*|brewing|cauldron|smith\\w*|forge|repair\\w*|barrel|composter|block|blocks|where"
                    + "|nearby|near here|around here|find)\\b");

    /**
     * @param part 0 everything (as one list), 1 only what stays the same from one message to the next (so the AI
     *     server can reuse what it already read), 2 only what changes (sent with the newest message)
     * @param topic what's being talked about (lower case); with it, where everyone is and the list of useful blocks
     *     are only given when asked about. Null: always given.
     */
    static List<String> facts(Persona p, LocalPlayer player, Memory.Data mem, int part, String topic) {
        Mob mob = p.mob;
        List<String> st = new ArrayList<>(), lv = new ArrayList<>();
        var level = mob.level();
        long t = level.getDayTime() % 24000L;
        String time = t < 1000 ? "early morning" : t < 6000 ? "morning" : t < 9000 ? "afternoon"
                : t < 12000 ? "late afternoon" : t < 13500 ? "evening" : t < 22500 ? "night" : "dawn";
        String weather = level.isThundering() ? "a thunderstorm" : level.isRaining() ? "rain" : "clear skies";
        lv.add("It is " + time + ", " + weather + ".");
        String biome = level.getBiome(mob.blockPosition()).unwrapKey()
                .map(k -> k.location().getPath().replace('_', ' ')).orElse("wilds");
        String dim = level.dimension().location().getPath().replace('_', ' ');
        st.add("You are in a " + biome + " area" + (dim.equals("overworld") ? "" : " in " + dim) + ".");
        float hp = mob.getHealth() / Math.max(1f, mob.getMaxHealth());
        List<String> state = new ArrayList<>();
        if (hp < 0.35f) {
            state.add("badly hurt");
        } else if (hp < 0.75f) {
            state.add("a bit hurt");
        }
        if (mob.isSleeping()) {
            state.add("you were asleep and just got woken up");
        }
        String ev = ActionTextApi.recentEvents(mob);
        if (ev != null) {
            state.add(ev);
        }
        if (!state.isEmpty()) {
            lv.add("Right now: " + String.join("; ", state) + ".");
        }
        List<String> danger = new ArrayList<>();
        for (Mob m : level.getEntitiesOfClass(Mob.class, mob.getBoundingBox().inflate(16),
                m -> m instanceof Enemy && m.isAlive())) {
            String n = m.getType().getDescription().getString();
            if (!danger.contains(n) && danger.size() < 4) {
                danger.add(n);
            }
        }
        if (!danger.isEmpty()) {
            lv.add("Dangerous creatures nearby: " + String.join(", ", danger) + ".");
        }
        List<String> roster = WorldFacts.residentsNear(mob);
        List<String> villagers = roster != null ? new ArrayList<>(roster) : new ArrayList<>();
        List<Mob> neighbors = roster != null ? new ArrayList<>() : new ArrayList<>(level.getEntitiesOfClass(Mob.class, mob.getBoundingBox().inflate(48),
                m -> m != mob && m.isAlive() && m.hasCustomName() && Persona.speaksWords(m)));
        neighbors.sort(Comparator.comparingDouble(m -> m.distanceToSqr(mob)));
        for (Mob m : neighbors) {
            if (villagers.size() >= 8) {
                break;
            }
            Persona op = Persona.of(m);
            String role = op.job != null ? op.job.replaceFirst("^\\S+ ", "")
                    : op.child ? "a child" : m instanceof net.minecraft.world.entity.npc.Villager ? "no job" : op.kind;
            double dx = m.getX() - mob.getX(), dz = m.getZ() - mob.getZ();
            double d = Math.sqrt(dx * dx + dz * dz);
            String where = d < 6 ? "right here" : WorldFacts.roughDistance(d) + " " + WorldFacts.direction(dx, dz);
            villagers.add(op.name + " (" + role + ", " + where + ")");
        }
        boolean askPeople = topic == null || PEOPLE_TALK.matcher(topic).find();
        if (!askPeople) {
            for (String v : villagers) {
                String name = v.contains(" (") ? v.substring(0, v.indexOf(" (")).toLowerCase(java.util.Locale.ROOT) : "";
                askPeople |= !name.isEmpty() && topic.contains(name);
            }
        }
        if (topic != null && !villagers.isEmpty()) {
            // who lives here (names and trades) stays put in the cached part, asked about or not; where they are
            // right now changes all the time, so that goes with the newest message, and only when asked
            List<String> who = new ArrayList<>();
            for (String v : villagers) {
                who.add(v.replaceAll(", workstation [^,)]*", "").replaceAll(", now [^)]*", ""));
            }
            // by name, not by distance: the order must not change as people walk about, or the AI server has to
            // re-read everything after this line on every message
            String golemLine = who.isEmpty() || !who.get(who.size() - 1).contains("golem") ? null
                    : who.remove(who.size() - 1);
            who.sort(String.CASE_INSENSITIVE_ORDER);
            if (golemLine != null) {
                who.add(golemLine);
            }
            st.add("Neighbors (everyone you know of around here, with their work; \"no job\" means no trade): "
                    + String.join("; ", who) + ". Never invent other people or jobs.");
        }
        if (!askPeople && !villagers.isEmpty()) {
            // positions not needed
        } else if (villagers.isEmpty()) {
            lv.add("No neighbors are nearby right now. If asked about a person or a kind of worker, say you don't know "
                    + "of one nearby; never invent people or where they are.");
        } else {
            lv.add("Neighbors (everyone you know of around here, with their work, their workstation and where they are "
                    + "right now, as seen from you; \"no job\" means they have no trade): "
                    + String.join("; ", villagers) + ". If asked about a person or a kind of worker not in this list, "
                    + "say you don't know of one nearby; never invent people, jobs or where they are. If anything you "
                    + "remember disagrees with this list, the list is right.");
        }
        String you = player.getName().getString();
        ItemStack held = player.getMainHandItem();
        StringBuilder pl = new StringBuilder(you + " is ");
        pl.append(held.isEmpty() ? "empty-handed" : "holding " + held.getHoverName().getString());
        ItemStack chest = player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST);
        if (!chest.isEmpty()) {
            pl.append(", wearing ").append(chest.getHoverName().getString());
        }
        if (player.isOnFire()) {
            pl.append(", and is on fire");
        } else if (player.isInWaterOrRain() && player.isInWater()) {
            pl.append(", dripping wet");
        }
        float php = player.getHealth() / Math.max(1f, player.getMaxHealth());
        if (php < 0.35f) {
            pl.append(" and looks badly hurt");
        }
        lv.add(pl + ".");
        String moon = Voice.moon(mob);
        if (moon != null) {
            lv.add(moon);
        }
        if (topic == null || BLOCK_TALK.matcher(topic).find()) try {
            List<String> blocks = WorldFacts.blocksNear(mob, player);
            String all = String.join("; ", blocks);
            StringBuilder sb = new StringBuilder();
            if (blocks.isEmpty()) {
                sb.append("There are no anvils, crafting tables, workstations or chests near you.");
            } else {
                sb.append("Useful blocks nearby (complete list; directions are from where ").append(you)
                        .append(" is standing, so repeat them as they are): ").append(all).append(".");
                if (all.contains("anvil")) {
                    sb.append(" An anvil repairs gear.");
                }
                if (all.contains("grindstone")) {
                    sb.append(" A grindstone removes enchantments.");
                }
            }
            sb.append(" Anything not listed here (an anvil, a crafting table...) is NOT nearby: if asked about one,"
                    + " say you don't know of one around here. Never invent blocks or say where one is unless listed.");
            lv.add(sb.toString());
        } catch (Exception ex) {
            VillageVoices.LOG.warn("[village_voices] Block scan failed: {}", ex.toString());
        }
        List<String> places = WorldFacts.placesNear(mob);
        if (!places.isEmpty()) {
            st.add("Places you know of nearby: " + String.join("; ", places) + ".");
        }
        List<String> deaths = WorldFacts.deathsNear(mob);
        if (!deaths.isEmpty()) {
            st.add("Recent deaths nearby (you knew of them): " + String.join("; ", deaths) + ". Anyone named here you"
                    + " knew and still mourn: speak of them by name, gently, when it fits.");
        }
        long day = level.getDayTime() / 24000L;
        if (mem != null) {
            if (mem.talks == 0) {
                lv.add("You have never spoken with " + you + " before.");
            } else {
                long since = day - mem.lastTalkDay;
                lv.add("You have spoken with " + you + " " + mem.talks + " time" + (mem.talks == 1 ? "" : "s")
                        + (since <= 0 ? ", last time earlier today" : since == 1 ? ", last time yesterday"
                        : ", last time " + since + " days ago") + ".");
            }
            if (!mem.summary.isEmpty()) {
                st.add("What you remember: " + mem.summary);
            }
            if (!mem.lastChatter.isEmpty() && day - mem.lastChatterDay <= 1) {
                st.add("Earlier you chatted with a neighbor: " + String.join(" / ", mem.lastChatter));
            }
        }
        if (part == 1) {
            return st;
        }
        if (part == 2) {
            return lv;
        }
        List<String> all = new ArrayList<>(lv.subList(0, Math.min(1, lv.size())));
        all.addAll(st);
        all.addAll(lv.subList(Math.min(1, lv.size()), lv.size()));
        return all;
    }

    // ---------------------------------------------------------------- reply checks

    /** Cleans a model reply and enforces the speaking rules; null if nothing usable is left. */
    static String clean(String raw, Persona p) {
        return clean(raw, p, false);
    }

    /** Starred words with a sentence ending before them (or nothing) and a new sentence (or nothing) after. */
    private static boolean standsAlone(String s, int start, int end) {
        int i = start - 1;
        while (i >= 0 && Character.isWhitespace(s.charAt(i))) {
            i--;
        }
        boolean before = i < 0 || ".!?\u2026:;-\u2014".indexOf(s.charAt(i)) >= 0;
        int j = end;
        while (j < s.length() && Character.isWhitespace(s.charAt(j))) {
            j++;
        }
        boolean after = j >= s.length() || Character.isUpperCase(s.charAt(j)) || ".!?\u2026".indexOf(s.charAt(j)) >= 0;
        return before && after;
    }

    private static final java.util.regex.Pattern WARNS = java.util.regex.Pattern.compile(
            "(?i)\\b(behind you|watch out|look out|run|careful|danger|incoming|duck|zombies?|creepers?|skeletons?|spiders?"
                    + "|pillagers?|raid|monsters?)\\b");
    private static final java.util.regex.Pattern WRONGED = java.util.regex.Pattern.compile(
            "(?i)(get out|in your (home|house)|break part|broke|stole|steal|took .* from|hit you|hurt you|attack|trampl|tell them off)");
    private static final java.util.regex.Pattern GIFTED = java.util.regex.Pattern.compile(
            "(?i)(hands you|gives you)(?!.*\\b(refuse|full)\\b)");

    /** How the mob feels right now, from what's happening (one line for the prompt), or null when nothing stands out. */
    static String feeling(Mob mob, String said, boolean event, String status, int regard) {
        String s = said == null ? "" : said;
        if (!event && WARNS.matcher(s).find() && (s.contains("!") || s.toLowerCase(Locale.ROOT).contains("behind"))) {
            Mob near = null;
            for (Mob m : mob.level().getEntitiesOfClass(Mob.class, mob.getBoundingBox().inflate(12),
                    m -> m instanceof Enemy && m.isAlive())) {
                if (near == null || m.distanceToSqr(mob) < near.distanceToSqr(mob)) {
                    near = m;
                }
            }
            if (near != null) {
                double dx = near.getX() - mob.getX(), dz = near.getZ() - mob.getZ();
                return "The traveler is warning you, and they're right: there really is a "
                        + near.getType().getDescription().getString() + " " + WorldFacts.roughDistance(Math.sqrt(dx * dx + dz * dz))
                        + " " + WorldFacts.direction(dx, dz) + " of you! You're frightened: react with alarm (short, urgent,"
                        + " an exclamation), not facts about it.";
            }
            return "The traveler is warning you of danger, but you look around and see nothing there: you're startled,"
                    + " then relieved, or you suspect they're teasing you.";
        }
        float hp = mob.getHealth() / Math.max(1f, mob.getMaxHealth());
        if (hp < 0.35f) {
            return "You're hurt and in pain, and scared.";
        }
        if (event && WRONGED.matcher(s).find()) {
            return "You're angry at what they just did: sharp, short words.";
        }
        if (event && GIFTED.matcher(s).find()) {
            return "You're happy and grateful for the gift.";
        }
        if (status != null && status.contains("you're grieving")) {
            return "You're grieving today: sad and quieter than usual, even in small talk (unless they cheer you up).";
        }
        if (regard <= -25) {
            return "You're wary of them and cold.";
        }
        return null;
    }

    /**
     * A reply that doesn't just say again what the mob said lately (small models copy their own last line). Sentences
     * already said are dropped; if that leaves nothing, the model is asked once more for something new.
     */
    static java.util.concurrent.CompletableFuture<String> chatFresh(List<Ai.Msg> msgs, int max, List<String> mine) {
        return Ai.chat(msgs, max).thenCompose(r -> {
            if (r == null || mine.isEmpty()) {
                return java.util.concurrent.CompletableFuture.completedFuture(r);
            }
            String kept = dropRepeats(r, mine);
            if (!Life.strip(kept).isBlank()) {
                if (!kept.equals(r)) {
                    VillageVoices.LOG.info("[village_voices] dropped a repeated line: \"{}\"", Life.strip(r));
                }
                return java.util.concurrent.CompletableFuture.completedFuture(kept);
            }
            VillageVoices.LOG.info("[village_voices] reply only repeated itself; asking again: \"{}\"", Life.strip(r));
            List<Ai.Msg> again = new ArrayList<>(msgs);
            again.add(new Ai.Msg("assistant", r));
            again.add(new Ai.Msg("user", "(You already said that, word for word. Answer what they just said instead,"
                    + " in new words; don't repeat anything you said before.)"));
            return Ai.chat(again, max).thenApply(r2 -> {
                String k2 = r2 == null ? null : dropRepeats(r2, mine);
                return k2 == null || Life.strip(k2).isBlank() ? r2 : k2;
            });
        });
    }

    /** The reply without the sentences the mob already said in its recent lines (its tags are kept). */
    static String dropRepeats(String reply, List<String> mine) {
        List<String> said = new ArrayList<>();
        for (String m : mine) {
            said.add(norm(m));
        }
        StringBuilder out = new StringBuilder();
        java.util.regex.Matcher m = SENTENCE.matcher(reply);
        while (m.find()) {
            String sent = m.group();
            String n = norm(sent.replaceAll("\\[[^\\]]*\\]", ""));
            boolean repeat = n.length() >= 12 && said.stream().anyMatch(x -> x.contains(n));
            if (!repeat) {
                out.append(sent);
            }
        }
        return out.toString().trim();
    }

    private static final java.util.regex.Pattern SENTENCE = java.util.regex.Pattern.compile("[^.!?…]+[.!?…]*\\s*");

    private static String norm(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]", "").replaceAll("\\s+", " ").trim();
    }

    /** Facts block for anything the player asked about, or null. */
    static String knowledgeBlock(String said) {
        if (!asksAbout(said)) {
            return null; // a gift, a reaction or a passing mention: no lecture on what the thing is
        }
        List<String> k = Knowledge.lookup(said);
        if (k.isEmpty()) {
            return null;
        }
        return "Knowledge (things you have heard from travelers and elders). The traveler is asking about this: "
                + "answer helpfully in character, in up to 3 sentences, giving the most useful specifics from these "
                + "facts (where it lives or is found, how dangerous it is, what it drops or how it is made):\n- "
                + String.join("\n- ", k);
    }

    private static final java.util.regex.Pattern ASKS = java.util.regex.Pattern.compile(
            "(?i)\\?|\\b(what|where|how|which|why|who|tell me|know about|heard of|seen any|ever seen|explain|describe)\\b");

    /** The player's own words asking something (not a bracketed event, not a passing mention). */
    static boolean asksAbout(String said) {
        return said != null && !said.trim().startsWith("(") && ASKS.matcher(said).find();
    }

    static String clean(String raw, Persona p, boolean longer) {
        return clean(raw, p, longer, false);
    }

    /** @param paidFavor the reply asks for emeralds for a favor (guiding), so payment words stay in. */
    static String clean(String raw, Persona p, boolean longer, boolean paidFavor) {
        if (raw == null) {
            return null;
        }
        // strip Minecraft formatting codes (some mod item names contain them) so replies never turn red/scrambled
        String s = raw.replaceAll("§.?", "").replace("\r", "").trim();
        int nl = s.indexOf("\n\n");
        if (nl > 0) {
            s = s.substring(0, nl);
        }
        s = s.replace('\n', ' ');
        // drop "Marlo:" style prefixes and surrounding quotes
        s = s.replaceFirst("^\\s*(" + Pattern.quote(p.name) + "|" + Pattern.quote(Persona.firstName(p.name))
                + ")\\s*:\\s*", "");
        s = s.replaceAll("^[\"“”']+|[\"“”']+$", "").trim();
        s = s.replace("**", "*"); // no bold from the model
        // asterisks: a stressed word or two stays (shown in italics); sounds and narration go
        Matcher m = ASTERISK.matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String inner = m.group(1).trim();
            boolean word = !inner.isEmpty() && inner.split("\\s+").length <= 3 && inner.matches("[\\p{L}' -]+[!?]?")
                    && !Voice.SOUND_WORD.matcher(inner).matches() && !NARRATION_WORDS.matcher(inner).find();
            if (word && standsAlone(s, m.start(), m.end())) {
                word = false; // "Done! *happy* We're both better off": a feeling named, not a word stressed
            }
            m.appendReplacement(out, word ? Matcher.quoteReplacement("*" + inner + "*") : "");
        }
        m.appendTail(out);
        s = EMOJI.matcher(out.toString()).replaceAll("");
        // leftover tags or notes in brackets: [..], (..), <..>, {..}
        s = s.replaceAll("\\([^)]*\\)|\\[[^\\]]*\\]|<[^>]*>|\\{[^}]*\\}", "")
                .replaceAll("\\s+([,.!?…])", "$1").replaceAll("^[\\s,.;:]+", "").replaceAll("\\s{2,}", " ").trim();
        s = s.replaceFirst("^(?i)(" + Pattern.quote(p.name) + "|" + Pattern.quote(Persona.firstName(p.name))
                + ")\\s*:\\s*", "");
        if (s.chars().filter(ch -> ch == '*').count() % 2 == 1) {
            int last = s.lastIndexOf('*');
            s = (s.substring(0, last) + s.substring(last + 1)).trim();
        }
        // sentences: keep at most 2 (3 if very short), and drop trade talk for jobless villagers/children
        List<String> sentences = new ArrayList<>();
        for (String sent : s.split("(?<=[.!?…])\\s+")) {
            String x = sent.trim();
            if (x.isEmpty() || (p.jobless && !paidFavor && Persona.TRADE_WORDS.matcher(x).find())) {
                continue;
            }
            sentences.add(x);
        }
        StringBuilder r = new StringBuilder();
        for (String x : sentences) {
            int maxLen = longer ? 300 : 200;
            int maxSent = longer ? 3 : 2;
            if (r.length() > 0 && (r.length() + x.length() > maxLen || countSentences(r) >= maxSent && r.length() > 60)) {
                break;
            }
            if (r.length() > 0) {
                r.append(' ');
            }
            r.append(x);
        }
        String res = r.toString().trim();
        int cap = longer ? 330 : 230;
        if (res.length() > cap) {
            res = res.substring(0, res.lastIndexOf(' ', cap - 3) > 0 ? res.lastIndexOf(' ', cap - 3) : cap - 3) + "...";
        }
        return res.isBlank() ? null : res;
    }

    private static int countSentences(CharSequence s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '.' || c == '!' || c == '?') {
                n++;
            }
        }
        return n;
    }

    static boolean near(Entity a, Entity b, double d) {
        return a.distanceToSqr(b) <= d * d;
    }
}
