package io.github.highverve.villagevoices;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.neoforged.fml.loading.FMLPaths;

/** config/village_voices/settings.json */
public final class VoicesSettings {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static VoicesSettings instance = new VoicesSettings();

    /** Let villagers and named mobs answer you with a local AI model. Chat "@Name message" (pre-filled when looking at one). */
    public boolean aiEnabled = true;
    /** Base URL of the OpenAI-compatible API. LM Studio: http://127.0.0.1:1234/v1  Ollama: http://127.0.0.1:11434/v1 */
    public String aiUrl = "http://127.0.0.1:1234/v1";
    /** Model id as the server lists it. If the server doesn't have it, the first model it lists is used; blank = always that. */
    public String aiModel = "action-text";
    /** Sent as "Authorization: Bearer ..." when set, for servers that want a key (cloud or remote). Local servers don't. */
    public String aiApiKey = "";
    /** Appends Qwen3's "/no_think" switch so replies come quickly. Turn off for other model families. */
    public boolean aiNoThink = true;
    public double aiTemperature = 0.8;
    public int aiTimeoutSeconds = 60;
    /** If the server is not reachable, run this (at most once a minute). Default starts LM Studio's server; "none" = never. */
    public String aiStartCommand = "";
    /** Windows: keep LM Studio on the processor's last this-many threads, leaving the rest to Minecraft; 0 = no limit. */
    public int aiCpuCores = Cores.defaultCores();
    /** Blocks: looking at a talkable mob this close pre-fills "@Name " when you open chat. */
    public double aiTalkRange = 6.0;
    /** Blocks: how far away a mob can be and still hear "@Name ..." typed by hand. */
    public double aiHearRange = 16.0;
    /** Add your lines and their replies to your chat history. */
    public boolean aiChatLog = true;
    /** Villagers who like you greet you as you pass; ones who don't mutter (canned lines, no AI). */
    public boolean moodBubbles = true;
    /** With nobody under the crosshair but 2+ speakers in view, opening chat pre-fills "@all " (anyone may answer). */
    public boolean aiGroupPrefill = true;
    /** Chance (0-1) that a nearby villager chimes in after someone answers you. */
    public double aiChimeInChance = 0.25;
    /** Same, after an "@all" message. */
    public double aiGroupChimeInChance = 0.6;
    /** Extra entity ids that speak in words (villagers, wandering traders and illagers always do). */
    public java.util.List<String> aiSpeakingMobs = new java.util.ArrayList<>(java.util.List.of("guardvillagers:guard"));
    /** Mention recent deaths of villagers, golems and named mobs nearby. */
    public boolean aiDeathMemory = true;
    /** Mention above-ground structures in loaded chunks nearby. */
    public boolean aiStructures = true;
    public int aiStructureRange = 256;
    /** Two nearby villagers on screen sometimes hold a short AI conversation. */
    public boolean aiChatter = true;
    public int chatterMinSeconds = 90;
    public int chatterMaxSeconds = 240;
    public int chatterMaxLines = 6;
    /** Also put villager-to-villager lines in chat history (grey). */
    public boolean chatterChatLog = true;

    /**
     * Writes config/village_voices/start-ai.ps1 (if missing): starts LM Studio's server and loads Qwen3 8B on the CPU
     * only (so it never fights Minecraft for the GPU) as "action-text", at below-normal priority.
     */
    private static String writeStartScript() {
        try {
            Path lms = Path.of(System.getProperty("user.home"), ".cache", "lm-studio", "bin", "lms.exe");
            if (!Files.exists(lms)) {
                return "";
            }
            Path ps1 = dir().resolve("start-ai.ps1");
            if (!Files.exists(ps1)) {
                Files.createDirectories(dir());
                Files.writeString(ps1, String.join("\r\n",
                        "# Started by Village Voices when the local AI is not reachable. Edit freely.",
                        "# --gpu off keeps the model on the CPU so it never competes with Minecraft for the GPU.",
                        "$lms = Join-Path $env:USERPROFILE '.cache\\lm-studio\\bin\\lms.exe'",
                        "& $lms server start | Out-Null",
                        "$loaded = (& $lms ps 2>$null | Out-String)",
                        "if ($loaded -notmatch 'action-text') {",
                        "  & $lms load qwen3-8b --gpu off -c 4096 --parallel 1 --ttl 3600 --identifier action-text -y | Out-Null",
                        "}",
                        "# Village Voices keeps LM Studio on the cores set by LM Studio Cores in its settings.",
                        "Get-Process -Name 'LM Studio' -ErrorAction SilentlyContinue | ForEach-Object {",
                        "  try { $_.PriorityClass = 'BelowNormal' } catch {}",
                        "}", ""), StandardCharsets.UTF_8);
            }
            return "powershell -NoProfile -ExecutionPolicy Bypass -File \"" + ps1 + "\"";
        } catch (Exception e) {
            return "";
        }
    }

    public static VoicesSettings get() {
        return instance;
    }

    static Path dir() {
        return FMLPaths.CONFIGDIR.get().resolve(VillageVoices.MODID);
    }

    private static Path file() {
        return dir().resolve("settings.json");
    }

    public static void load() {
        try {
            Path f = file();
            if (Files.exists(f)) {
                try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                    VoicesSettings s = GSON.fromJson(r, VoicesSettings.class);
                    if (s != null) {
                        instance = s;
                    }
                }
            }
            sanitize();
            save();
        } catch (Exception e) {
            VillageVoices.LOG.warn("[village_voices] Could not read settings.json, using defaults", e);
            instance = new VoicesSettings();
        }
    }

    /** Every setting back to a fresh install's (the config screen's Reset to Defaults); saved on Done. */
    static void reset() {
        instance = new VoicesSettings();
        sanitize();
    }

    static void sanitize() {
        VoicesSettings s = instance;
        if (s.aiUrl == null || s.aiUrl.isBlank()) {
            s.aiUrl = "http://127.0.0.1:1234/v1";
        }
        if (s.aiModel == null) {
            s.aiModel = "action-text";
        }
        if (s.aiApiKey == null) {
            s.aiApiKey = "";
        }
        s.aiCpuCores = Math.max(0, Math.min(Cores.threads(), s.aiCpuCores));
        if (s.aiStartCommand == null || s.aiStartCommand.isBlank()) {
            s.aiStartCommand = writeStartScript();
        }
        if (s.aiSpeakingMobs == null) {
            s.aiSpeakingMobs = new java.util.ArrayList<>();
        }
        s.aiTimeoutSeconds = Math.max(5, Math.min(180, s.aiTimeoutSeconds));
        s.aiTalkRange = Math.max(2, Math.min(16, s.aiTalkRange));
        s.aiHearRange = Math.max(s.aiTalkRange, Math.min(48, s.aiHearRange));
        s.chatterMinSeconds = Math.max(20, s.chatterMinSeconds);
        s.chatterMaxSeconds = Math.max(s.chatterMinSeconds, s.chatterMaxSeconds);
        s.chatterMaxLines = Math.max(2, Math.min(10, s.chatterMaxLines));
        s.aiStructureRange = Math.max(32, Math.min(512, s.aiStructureRange));
    }

    public static void save() {
        try {
            Files.createDirectories(dir());
            try (Writer w = Files.newBufferedWriter(file(), StandardCharsets.UTF_8)) {
                GSON.toJson(instance, w);
            }
        } catch (Exception e) {
            VillageVoices.LOG.warn("[village_voices] Could not write settings.json", e);
        }
    }
}
