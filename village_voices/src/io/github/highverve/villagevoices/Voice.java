package io.github.highverve.villagevoices;

import io.github.highverve.villagesrebuilt.VillagesRebuiltApi;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.entity.raid.Raider;

/**
 * How a character sounds: their catch-word (a sound, never a word), a speaking style from their trade and age, a light
 * dialect, a rare sentence-end tic, how they address the traveler, and the notes they keep (promises, stories told,
 * grudges, gossip). Catch-words and tics are added in code, so they stay consistent and rare.
 */
final class Voice {
    private static final Random RNG = new Random();

    /** One sound per texture trait (same order as Persona's TEXTURE). */
    private static final Map<String, String> SOUND = Map.ofEntries(
            Map.entry("shy", "Eep!"), Map.entry("proud", "Hmph."), Map.entry("nervous", "Erm…"),
            Map.entry("dry-humored", "Heh."), Map.entry("practical", "Hrm."), Map.entry("superstitious", "Ooh…"),
            Map.entry("boastful", "Hah!"), Map.entry("absent-minded", "Ehh…"), Map.entry("stubborn", "Hmph!"),
            Map.entry("fussy", "Tch!"), Map.entry("blunt", "Tch."), Map.entry("weary", "Whew…"),
            Map.entry("grumpy", "Pah!"), Map.entry("stern", "Hrm."), Map.entry("anxious", "Eep!"),
            Map.entry("nosy", "Oho!"), Map.entry("sentimental", "Ahh…"), Map.entry("forgetful", "Ehh…"),
            Map.entry("cautious", "Hmm…"), Map.entry("dramatic", "Aha!"), Map.entry("chatty", "Mhm!"),
            Map.entry("humble", "Ahh…"), Map.entry("clumsy", "Oof!"), Map.entry("thoughtful", "Hmm…"));
    /** Interjections the model may open with on its own; they're swapped for the character's own sound. */
    static final Pattern LEADING_SOUND = Pattern.compile(
            "^\\s*\\*?(h+m+p*h*|h+r+m+|h+e+h+|h+a+h+|ha(ha)+|he(he)+|hah|tch|tsk|pah|bah|ugh+|o+h+o+|o+o+h+|a+h+a+|eep|"
                    + "e+r+m+|u+m+|e+h+|whew|phew|oof|m+h+m+|mm+)\\*?[.!?…,]+\\s+(?=\\S)",
            Pattern.CASE_INSENSITIVE);
    /** Bare sounds inside asterisks (*heh*, *sigh*): dropped, the catch-word takes their place. */
    static final Pattern SOUND_WORD = Pattern.compile(
            "(?i)(h+m+p*h*|h+r+m+|h+e+h+|h+a+h*|ha(ha)+|he(he)+|tch|tsk|pah|bah|ugh+|o+h+|o+o+h+|a+h+|aha|oho|eep|"
                    + "e+r+m+|u+h+|u+m+|e+h+|whew|phew|oof|m+h+m+|mm+|sighs?|ahem|cough|sniff|yawns?|gasps?|grumbles?|"
                    + "mutters?|groans?|giggles?|chuckles?|huffs?|snorts?|scoffs?|tuts?|whistles?|hums?)[.!?…]*");
    private static final String[] TICS = {", eh?", ", hm?", ", you see.", ", mind.", ", no?"};
    private static final String[] PET = {"friend", "dear", "old friend", "sunshine", "pal", "my friend", "good friend"};
    private static final String[] PET_KID = {"buddy", "friend"};
    private static final Map<UUID, UUID> PARENT = new HashMap<>();

    private Voice() {
    }

    private static Random rng(UUID id, int salt) {
        return new Random(id.getMostSignificantBits() * 31 + id.getLeastSignificantBits() + salt * 7919L);
    }

    // ---------------------------------------------------------------- catch-words

    /** The sound an adult with this id makes ("Hmph.", "Ooh…"). */
    static String ownSound(UUID id) {
        return SOUND.getOrDefault(Persona.traitParts(id)[1], "Hmm…");
    }

    /** This character's catch-word: a child borrows one parent's, until grown. */
    static String sound(Persona p) {
        if (p.child && p.mob instanceof Villager) {
            UUID parent = parentOf(p.mob);
            if (parent != null) {
                return ownSound(parent);
            }
        }
        return ownSound(p.uuid);
    }

    /** Startled form: "Hmph." becomes "Hmph!". */
    static String startled(String sound) {
        return sound.replaceAll("[.!?…]+$", "") + "!";
    }

    /** The one parent whose sound a child picked up (the same one every time), or null if unknown. */
    private static UUID parentOf(Mob child) {
        UUID id = child.getUUID();
        if (PARENT.containsKey(id)) {
            return PARENT.get(id);
        }
        UUID pick = null;
        var srv = Life.srv();
        if (srv != null) {
            var dim = child.level().dimension();
            try {
                List<UUID> ps = srv.submit(() -> {
                    Mob m = Life.serverMob(srv, id, dim);
                    return m == null ? List.<UUID>of() : VillagesRebuiltApi.parents(m);
                }).get(120, TimeUnit.MILLISECONDS);
                if (!ps.isEmpty()) {
                    pick = ps.get((int) Math.floorMod(id.getLeastSignificantBits(), (long) ps.size()));
                }
            } catch (Exception e) {
                return null; // try again next time
            }
        }
        PARENT.put(id, pick);
        return pick;
    }

    /**
     * Adds the character's own sound (now and then; often when upset or startled) and, rarely, their tic. Any other
     * sound the model opened with is dropped first, so each character only ever makes their own.
     */
    static String flavor(Persona p, String text, boolean stress, double chance) {
        if (text == null || text.isBlank() || p.mob instanceof Raider) {
            return text;
        }
        String own = sound(p);
        String ownBare = own.replaceAll("[.!?…]+$", "").toLowerCase(Locale.ROOT);
        Matcher m = LEADING_SOUND.matcher(text);
        boolean had = false;
        if (m.find()) {
            String lead = m.group().replaceAll("[*\\s.!?…,]", "").toLowerCase(Locale.ROOT);
            had = lead.equals(ownBare);
            text = text.substring(m.end());
            text = Character.toUpperCase(text.charAt(0)) + text.substring(1);
        }
        if (had || RNG.nextDouble() < (stress ? Math.max(0.55, chance) : chance)) {
            text = (stress ? startled(own) : own) + " " + text;
        }
        String tic = tic(p);
        if (tic != null && !stress && RNG.nextDouble() < 0.12 && text.endsWith(".") && !text.endsWith("...")
                && !text.endsWith("…")) {
            text = text.substring(0, text.length() - 1) + tic;
        }
        return text;
    }

    /** About one adult in five has a little sentence-end habit. */
    static String tic(Persona p) {
        if (p.child || !(p.mob instanceof Villager)) {
            return null;
        }
        Random r = rng(p.uuid, 3);
        return r.nextInt(5) == 0 ? TICS[r.nextInt(TICS.length)] : null;
    }

    // ---------------------------------------------------------------- style (stable: goes in the system prompt)

    static String profession(Mob mob) {
        if (!(mob instanceof Villager v)) {
            return null;
        }
        VillagerProfession prof = v.getVillagerData().getProfession();
        return BuiltInRegistries.VILLAGER_PROFESSION.getKey(prof).getPath();
    }

    /** How this character talks, in a few short lines. */
    static String style(Persona p, boolean elder) {
        List<String> out = new ArrayList<>();
        Mob mob = p.mob;
        if (mob instanceof Raider) {
            return "";
        }
        String prof = profession(mob);
        String trade = prof == null ? null : switch (prof) {
            case "farmer" -> "earthy and unhurried; you think in seasons, soil and harvests";
            case "librarian" -> "precise and a little bookish; you like a well-chosen word";
            case "cleric" -> "gentle and solemn; you speak of blessings, health and the stars";
            case "armorer", "weaponsmith", "toolsmith" -> "short and practical, like someone used to heat and hammering";
            case "fisherman" -> "patient and easygoing, with talk of water, weather and the catch";
            case "shepherd" -> "soft-spoken and calm, fond of your flock";
            case "fletcher" -> "sharp-eyed and exact; you notice small details";
            case "cartographer" -> "you think in directions and distances, and love talk of faraway places";
            case "butcher" -> "hearty and blunt";
            case "leatherworker" -> "careful, and proud of fine craft";
            case "mason" -> "steady and solid; you like things built to last";
            case "nitwit" -> "rambling and easily distracted; you drift off topic";
            default -> null;
        };
        if (Life.isGuard(mob)) {
            trade = "clipped and watchful, like a soldier";
        } else if (mob instanceof WanderingTrader) {
            trade = "smooth and worldly, with a seller's patter";
        } else if (trade == null && mob instanceof Villager && !p.child) {
            trade = "unhurried, with time on your hands to chat";
        }
        if (trade != null) {
            out.add("Your way of talking: " + trade + ".");
        }
        if (p.child) {
            out.add("You're a curious child: you often ask the traveler things (about monsters, adventures, faraway"
                    + " places, what they're carrying) and get excited easily. Short, simple sentences.");
        } else if (mob instanceof Villager v && v.getVillagerData().getLevel() >= 5) {
            out.add("You're a seasoned master of your trade: unhurried and sure of yourself.");
        }
        if (elder) {
            out.add("As the elder you speak with calm authority and often say \"we\" for the village. Now and then"
                    + " (not every time) you offer a short old proverb of your own, rustic and plain (about crops,"
                    + " wells, weather, bells or neighbors).");
        }
        Random r = rng(p.uuid, 1);
        if (mob instanceof Villager && !p.child && r.nextInt(100) < 45) {
            out.add("Your speech has a light country lilt: once in a while a word like \"aye\", \"reckon\", \"folk\" or"
                    + " \"yonder\". Keep it light.");
        }
        if (!p.jobless && mob instanceof Villager || mob instanceof WanderingTrader) {
            out.add("When bargaining: " + dealStyle(Persona.traitParts(p.uuid)) + ".");
        }
        out.add("Don't start with sounds like hmm, heh, oh or ah; just speak. Vary how you begin.");
        out.add("You may stress one word now and then with asterisks (*never*). No other asterisks.");
        out.add("Take an interest in the traveler. When they tell you something they did, where they've been or what"
                + " they're about, answer that first, and often ask a natural follow-up about it (how it went, how it"
                + " was received, what they saw on the way). Not every reply needs a question, and never ask about"
                + " something you'd have no way of knowing. If the traveler says goodbye, say a short farewell and stop.");
        if (!p.child && mob instanceof Villager) {
            out.add("When you speak of neighbors, let your friendships and rivalries show.");
        }
        return String.join("\n", out);
    }

    private static String dealStyle(String[] traits) {
        String a = traits[0], b = traits[1];
        if (List.of("stubborn", "proud", "grumpy", "stern", "fussy").contains(b)) {
            return "you drive a hard bargain and don't budge easily";
        }
        if (List.of("shy", "nervous", "anxious", "humble", "sentimental").contains(b)) {
            return "you give in easily and undersell yourself";
        }
        if (List.of("boastful", "dramatic").contains(b)) {
            return "you talk your goods up grandly";
        }
        if (List.of("generous", "kind", "sweet-natured", "warm").contains(a)) {
            return "you're generous and happy to knock a little off";
        }
        return "you're fair and plain about prices, with good humor";
    }

    // ---------------------------------------------------------------- live notes (go with the newest message)

    /** A pet name for a traveler this character is very fond of. */
    static String petName(Persona p) {
        String[] pool = p.child ? PET_KID : Life.isGuard(p.mob) ? new String[] {"friend"} : PET;
        return pool[rng(p.uuid, 2).nextInt(pool.length)];
    }

    /** Address, warmth and length, from regard and the traveler's title. */
    static List<String> manner(Persona p, String you, int regard, String title) {
        List<String> out = new ArrayList<>();
        if (title != null && !title.isEmpty() && !p.child) {
            out.add("Folk here address " + you + " by title, as \"" + title + " " + you + "\" (or just \""
                    + title + "\").");
        }
        if (regard >= 60) {
            out.add("You're very fond of " + you + "; now and then you call them \"" + petName(p) + "\".");
        }
        if (regard <= -25) {
            out.add("You're cold toward " + you + ": keep it to one short, clipped sentence.");
        } else if (regard >= 40) {
            out.add("You're at ease with " + you + " and happy to talk a little longer.");
        }
        return out;
    }

    /** Guards sound different on duty, at the end of a shift, and on night watch. */
    static String duty(Mob mob) {
        if (!Life.isGuard(mob)) {
            return null;
        }
        long t = mob.level().getDayTime() % 24000L;
        return t < 11000 ? "You're on duty: brief, formal and alert."
                : t < 13000 ? "Your shift is nearly over: a little more relaxed than usual."
                : "You're on night watch: tense, terse, eyes on the dark.";
    }

    /** Moon lore for the night: full moons and new moons get talked about. */
    static String moon(Mob mob) {
        var level = mob.level();
        long t = level.getDayTime() % 24000L;
        if (t < 12000 || t > 23000) {
            return null;
        }
        int phase = level.getMoonPhase();
        String[] tr = Persona.traitParts(mob.getUUID());
        boolean superstitious = tr[1].equals("superstitious") || tr[1].equals("anxious") || tr[2].contains("ghost")
                || tr[2].contains("legends");
        if (phase == 0) {
            return "Tonight there's a full moon." + (superstitious ? " You're superstitious about full moons: odd"
                    + " things happen, and the dead walk more." : "");
        }
        if (phase == 4) {
            return "Tonight there's no moon at all, very dark." + (superstitious ? " A moonless night makes you"
                    + " uneasy; you'd rather be indoors." : "");
        }
        return null;
    }

    // ---------------------------------------------------------------- what they keep in mind

    static final Pattern PROMISE = Pattern.compile(
            "(?i)\\b(i\\s+promise|i'?ll\\s+(bring|get|come back|be back|return|fetch|find|help|build|fix|pay|make)"
                    + "|i\\s+will\\s+(bring|get|come back|be back|return|fetch|find|help|build|fix|pay|make)"
                    + "|i'?m\\s+going\\s+to\\s+(bring|get|come back|return|fetch|find|help|build|fix|pay|make))\\b[^.!?]*");
    private static final Pattern STORY = Pattern.compile(
            "(?i)\\b(legend|story|tale|long ago|years ago|once upon|they say that|back when|when i was young|old days)\\b");
    private static final Pattern FILLER = Pattern.compile("^(?i)(well|ah|ahh|oh|so|why|now|ahem|aye)\\b[,!.…]*\\s+");

    /** A promise the traveler just made, kept for a week. */
    static void notePromise(Memory.Data mem, String said, long day) {
        Matcher m = PROMISE.matcher(said);
        if (!m.find()) {
            return;
        }
        String what = m.group().trim();
        if (what.length() > 90) {
            what = what.substring(0, 90);
        }
        mem.promises.removeIf(n -> day - n.day > 7);
        mem.promises.add(new Memory.Note(what, day));
        while (mem.promises.size() > 3) {
            mem.promises.remove(0);
        }
    }

    /** A story the character just told, so they don't tell it again. */
    static void noteStory(Memory.Data mem, String reply) {
        if (!STORY.matcher(reply).find()) {
            return;
        }
        String gist = plainText(reply);
        gist = gist.length() > 80 ? gist.substring(0, gist.lastIndexOf(' ', 78) > 0 ? gist.lastIndexOf(' ', 78) : 78) + "…"
                : gist;
        mem.told.add(gist);
        while (mem.told.size() > 6) {
            mem.told.remove(0);
        }
    }

    private static String plainText(String s) {
        return io.github.highverve.actiontext.Markup.plain(s);
    }

    /** The first word of each reply, so the next one can start differently. */
    static void noteOpener(Memory.Data mem, String reply) {
        String w = opener(reply);
        if (w.isEmpty()) {
            return;
        }
        mem.openers.add(w);
        while (mem.openers.size() > 5) {
            mem.openers.remove(0);
        }
    }

    static String opener(String reply) {
        String s = plainText(reply).replaceAll("^[^\\p{L}]+", "");
        int i = 0;
        while (i < s.length() && (Character.isLetter(s.charAt(i)) || s.charAt(i) == '\'')) {
            i++;
        }
        return s.substring(0, i).toLowerCase(Locale.ROOT);
    }

    /** Drops a filler opener ("Well,", "Ah,") the character already used in one of their last few replies. */
    static String freshOpener(Memory.Data mem, String text) {
        Matcher m = FILLER.matcher(text);
        if (m.find() && mem.openers.contains(m.group(1).toLowerCase(Locale.ROOT)) && m.end() < text.length()) {
            String rest = text.substring(m.end());
            return Character.toUpperCase(rest.charAt(0)) + rest.substring(1);
        }
        return text;
    }

    /** Something the traveler did to them that they won't forget soon (one note per kind a day). */
    static void grudge(Mob mob, String kind, String what) {
        Persona p = Persona.of(mob);
        if (!p.speaks) {
            return;
        }
        Memory.Data mem = Memory.get(p.uuid, p.name);
        long day = mob.level().getDayTime() / 24000L;
        mem.grudges.removeIf(n -> day - n.day > 30 || n.kind != null && n.kind.equals(kind) && n.day == day);
        Memory.Note n = new Memory.Note(what, day);
        n.kind = kind;
        mem.grudges.add(n);
        while (mem.grudges.size() > 4) {
            mem.grudges.remove(0);
        }
        Memory.save(p.uuid);
    }

    /** What a grudge sounds like passed on (hops 1: who told them; hops 2: vaguer, "folk say"). */
    private static String drift(Memory.Note g, int hops) {
        if (hops <= 1) {
            return g.text;
        }
        return switch (g.kind == null ? "" : g.kind) {
            case "struck" -> "got rough with someone";
            case "theft" -> "helped themselves to things that weren't theirs";
            case "debt" -> "doesn't pay what they owe";
            case "threat" -> "said something threatening";
            case "vandal" -> "messed with the village signs";
            case "abandoned" -> "left someone alone out in the dark";
            case "poison" -> "tried to give someone something harmful";
            default -> "caused some trouble";
        };
    }

    /**
     * After two villagers chat, each may pass on one thing they hold against the traveler, or one bit of gossip they
     * heard. Gossip is kept apart from the memory summary and gets vaguer as it travels (at most two hops).
     */
    static void gossip(Persona from, Persona to, String you, long day) {
        Memory.Data a = Memory.get(from.uuid, from.name), b = Memory.get(to.uuid, to.name);
        List<Memory.Heard> pool = new ArrayList<>();
        for (Memory.Note g : a.grudges) {
            if (day - g.day <= 10) {
                Memory.Heard h = new Memory.Heard();
                h.text = drift(g, 1);
                h.kind = g.kind;
                h.from = from.name;
                h.hops = 1;
                h.day = g.day;
                pool.add(h);
            }
        }
        for (Memory.Heard h : a.heard) {
            if (h.hops < 2 && day - h.day <= 10) {
                Memory.Heard n = new Memory.Heard();
                Memory.Note g = new Memory.Note(h.text, h.day);
                g.kind = h.kind;
                n.text = drift(g, 2);
                n.kind = h.kind;
                n.from = null;
                n.hops = 2;
                n.day = h.day;
                pool.add(n);
            }
        }
        if (pool.isEmpty() || RNG.nextInt(100) >= 60) {
            return;
        }
        Memory.Heard pick = pool.get(RNG.nextInt(pool.size()));
        b.heard.removeIf(h -> h.kind != null && h.kind.equals(pick.kind) || day - h.day > 10);
        b.heard.add(pick);
        while (b.heard.size() > 3) {
            b.heard.remove(0);
        }
        Memory.save(to.uuid);
        VillageVoices.LOG.info("[village_voices] {} told {} about {}: {}", from.name, to.name, you, pick.text);
    }

    /** Notes for the prompt: promises, stories told, grudges and gossip. */
    static List<String> notes(Memory.Data mem, String you, long day) {
        List<String> out = new ArrayList<>();
        List<String> pr = new ArrayList<>();
        for (Memory.Note n : mem.promises) {
            if (day - n.day <= 7) {
                pr.add("\"" + n.text + "\" (" + ago(day - n.day) + ")");
            }
        }
        if (!pr.isEmpty()) {
            out.add(you + " promised you: " + String.join("; ", pr) + ". If they come back without doing it, you may"
                    + " bring it up; if they did it, thank them.");
        }
        if (!mem.told.isEmpty()) {
            out.add("Stories you've already told " + you + " (don't tell them again; you may refer back): "
                    + String.join(" / ", mem.told));
        }
        List<String> gr = new ArrayList<>();
        for (Memory.Note n : mem.grudges) {
            if (day - n.day <= 30) {
                gr.add(n.text + " (" + ago(day - n.day) + ")");
            }
        }
        if (!gr.isEmpty()) {
            out.add("What " + you + " has done to you, and you haven't forgotten: " + String.join("; ", gr)
                    + ". Name it when it fits, rather than being vaguely upset.");
        }
        List<String> hd = new ArrayList<>();
        for (Memory.Heard h : mem.heard) {
            if (day - h.day <= 10) {
                hd.add((h.from != null ? h.from + " told you " : "folk are saying ") + you + " " + h.text);
            }
        }
        if (!hd.isEmpty()) {
            out.add("Gossip (second-hand: you didn't see it, and you say so if you mention it): " + String.join("; ", hd)
                    + ".");
        }
        return out;
    }

    private static String ago(long d) {
        return d <= 0 ? "today" : d == 1 ? "yesterday" : d + " days ago";
    }

    /** How long since they last talked, and how it ended: shapes the greeting. */
    static String greeting(Memory.Data mem, String you, long gameTime, long day) {
        boolean ongoing = mem.lastTalkTime > 0 && gameTime - mem.lastTalkTime >= 0 && gameTime - mem.lastTalkTime < 2400;
        if (ongoing) {
            return "You're in the middle of talking with " + you + ": don't greet them again.";
        }
        StringBuilder sb = new StringBuilder("This is the start of a new conversation: ");
        long since = day - mem.lastTalkDay;
        if (mem.talks == 0) {
            sb.append("you've never met ").append(you).append(", so greet them as a stranger.");
        } else if (since <= 0) {
            sb.append("you already spoke earlier today, so no big greeting.");
        } else if (since <= 3) {
            sb.append("greet them as someone you know.");
        } else {
            sb.append("it's been ").append(since).append(" days; remark that it's been a while.");
        }
        if (mem.lastMood != 0 && day - mem.lastMoodDay <= 1) {
            sb.append(" Last time, you were left feeling ").append(mem.lastMood > 0 ? "pleased with" : "annoyed with")
                    .append(" them, and it still colors your mood a little.");
        }
        return sb.toString();
    }

    /** "a man named Bob" with Bob in no fact or memory: the invented name is dropped. */
    private static final Pattern NAMED = Pattern.compile("(?<=\\b(?:man|woman|fellow|villager|someone|somebody|friend|"
            + "guy|girl|boy|lad|lass|trader|merchant|person|chap|kid|cousin|brother|sister|uncle|aunt|traveler|"
            + "stranger)),?\\s+(named|called)\\s+([A-Z][a-z]+)");

    static String noInventedNames(String text, String context) {
        Matcher m = NAMED.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            boolean known = context.contains(m.group(2));
            m.appendReplacement(out, known ? Matcher.quoteReplacement(m.group()) : "");
        }
        m.appendTail(out);
        return out.toString().replaceAll("\\s{2,}", " ").trim();
    }
}
