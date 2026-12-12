package io.github.highverve.actiontext;

import net.minecraft.world.entity.Mob;

/**
 * What other mods (Village Voices) may use: put lines above a mob's head. Client thread only.
 */
public final class ActionTextApi {
    private ActionTextApi() {
    }

    /** Action Text is switched on (toggle key / settings). */
    public static boolean enabled() {
        return Settings.get().enabled;
    }

    /** Shows a spoken line that stays up long enough to read (longer for longer text) and isn't overwritten. */
    public static void say(Mob mob, String text) {
        Tracker.setBubble(mob, Bubble.spoken(text));
    }

    /** Animated "..." while a mob thinks of a reply; replace it with {@link #say} or remove it with {@link #clear}. */
    public static void thinking(Mob mob) {
        Tracker.setBubble(mob, Bubble.thinking());
    }

    /** A short, ordinary line that ambient lines may replace. */
    public static void flash(Mob mob, String text, int ticks) {
        Tracker.setBubble(mob, new Bubble(text, ticks, false));
    }

    /** The mob has a line up right now. */
    public static boolean hasBubble(Mob mob) {
        return Tracker.bubbleFor(mob) != null;
    }

    /** Removes a thinking or spoken line. */
    public static void clear(Mob mob) {
        Tracker.clearPinned(mob);
    }

    /** One of the mob's canned lines for the first state that has any ("greet", "idle", "hurt"...), or null. */
    public static String cannedLine(Mob mob, String... states) {
        return Tracker.cannedLine(mob, states);
    }

    /** What just happened to the mob ("you were hurt a moment ago"), or null. */
    public static String recentEvents(Mob mob) {
        return Tracker.recentEvents(mob);
    }

    /** Client ticks counted by Action Text. */
    public static long tickNow() {
        return Tracker.tickNow();
    }

    /** Mobs to leave without canned lines (idle, greetings, footsteps...) while the test holds; null for none. */
    public static void setQuiet(java.util.function.Predicate<Mob> test) {
        Tracker.quiet = test;
    }

    /** The id Action Text uses for a mob's lines ("minecraft:villager", "guardvillagers:guard"...). */
    public static String mobId(Mob mob) {
        return Groups.id(mob);
    }
}
