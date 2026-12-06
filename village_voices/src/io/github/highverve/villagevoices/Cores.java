package io.github.highverve.villagevoices;

import java.util.List;
import java.util.Locale;

/**
 * Keeps LM Studio on the last few of the processor's threads (Windows), leaving the rest to Minecraft, as set by
 * "LM Studio Cores". Applied whenever a model is about to be asked (at most every ten minutes, or at once when the
 * setting changed), so it also catches LM Studio started by hand or restarted.
 */
final class Cores {
    private Cores() {
    }

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    private static volatile int applied = -1;
    private static volatile long appliedAt;

    /** The processor's threads (at most 64, all one affinity mask can hold). */
    static int threads() {
        return Math.max(1, Math.min(64, Runtime.getRuntime().availableProcessors()));
    }

    /** A third of the threads, at least two: what a fresh settings file starts with. */
    static int defaultCores() {
        return threads() <= 2 ? 0 : Math.max(2, threads() / 3);
    }

    /** The last n threads (all of them for 0). */
    static long mask(int n) {
        int t = threads();
        long all = t >= 64 ? -1L : (1L << t) - 1;
        if (n <= 0 || n >= t) {
            return all;
        }
        return ((1L << n) - 1) << (t - n);
    }

    /** Sets LM Studio's cores if they're due (or the setting changed); does nothing off Windows. Never waits. */
    static void apply() {
        apply(false);
    }

    /** @param fresh LM Studio may have just started (by the start command): set them again even if lately done */
    static void apply(boolean fresh) {
        if (!WINDOWS) {
            return;
        }
        int n = VoicesSettings.get().aiCpuCores;
        boolean changed = n != applied;
        if (!fresh && !changed && System.currentTimeMillis() - appliedAt < 600_000) {
            return;
        }
        if (n <= 0 && applied <= 0) {
            applied = n; // never limited this session: nothing to undo
            return;
        }
        applied = n;
        appliedAt = System.currentTimeMillis();
        String ps = "Get-Process -Name 'LM Studio' -ErrorAction SilentlyContinue | ForEach-Object { try { $_.ProcessorAffinity = [IntPtr]"
                + mask(n) + " } catch {} }";
        Thread t = new Thread(() -> {
            try {
                new ProcessBuilder(List.of("powershell", "-NoProfile", "-NonInteractive", "-Command", ps))
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
                        .waitFor(20, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception e) {
                VillageVoices.LOG.debug("[village_voices] Couldn't set LM Studio's cores: {}", e.toString());
            }
        }, "village_voices-cores");
        t.setDaemon(true);
        t.start();
    }
}
