package io.github.highverve.villagevoices;

import io.github.highverve.actiontext.ActionTextApi;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Talks to a local OpenAI-compatible chat server (LM Studio, Ollama, llama.cpp...).
 * One request at a time on a background thread, so the game never waits on the model.
 */
final class Ai {
    record Msg(String role, String content) {
    }

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "action_text-ai");
        t.setDaemon(true);
        return t;
    });
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    private static final Pattern THINK = Pattern.compile("(?s)<think>.*?</think>");
    private static final AtomicInteger PENDING = new AtomicInteger();
    private static volatile long lastStartAttempt;
    private static volatile boolean warned;
    /** The model picked for the current URL and Model setting (see model()), and when. */
    private static volatile String pickedFor, picked;
    private static volatile long pickedAt;

    private Ai() {
    }

    /** Number of queued or running requests. */
    static int pending() {
        return PENDING.get();
    }

    static boolean enabled() {
        VoicesSettings s = VoicesSettings.get();
        return s.aiEnabled; // with Action Text's bubbles off, replies still come, in chat (see Talk.log)
    }

    /** Adds the API key, if one is set, as a bearer token (cloud and remote servers want one). */
    static HttpRequest.Builder auth(HttpRequest.Builder b) {
        String key = VoicesSettings.get().aiApiKey;
        return key == null || key.isBlank() ? b : b.header("Authorization", "Bearer " + key.trim());
    }

    /** The ids the server offers (GET /models). Embedding models are left out: they can't chat. */
    static List<String> models() throws Exception {
        VoicesSettings cfg = VoicesSettings.get();
        HttpRequest req = auth(HttpRequest.newBuilder(URI.create(cfg.aiUrl.trim().replaceAll("/+$", "") + "/models"))
                .timeout(Duration.ofSeconds(6)).GET()).build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() / 100 != 2) {
            throw new IllegalStateException("HTTP " + resp.statusCode());
        }
        List<String> ids = new ArrayList<>();
        for (JsonElement e : JsonParser.parseString(resp.body()).getAsJsonObject().getAsJsonArray("data")) {
            String id = e.getAsJsonObject().get("id").getAsString();
            if (!id.toLowerCase(java.util.Locale.ROOT).contains("embed")) {
                ids.add(id);
            }
        }
        return ids;
    }

    /**
     * Which of the server's models to use for the one wanted: that one if it's there (by id, or by its last part,
     * as in "qwen/qwen3-8b" for "qwen3-8b"), otherwise the first the server lists. Blank wants whatever there is.
     */
    static String choose(String want, List<String> ids) {
        if (ids.isEmpty() || ids.contains(want)) {
            return want;
        }
        for (String id : ids) {
            if (!want.isEmpty() && (id.equalsIgnoreCase(want) || id.toLowerCase(java.util.Locale.ROOT)
                    .endsWith("/" + want.toLowerCase(java.util.Locale.ROOT)))) {
                return id;
            }
        }
        return ids.get(0);
    }

    /**
     * The model to ask, checked against the server every five minutes. If the wanted one isn't there, the start
     * command gets a chance to load it first (so a model meant to run a particular way isn't loaded any other way);
     * only then does another model stand in.
     */
    private static String model(boolean mayStart) {
        VoicesSettings cfg = VoicesSettings.get();
        String want = cfg.aiModel == null ? "" : cfg.aiModel.trim();
        String key = cfg.aiUrl + "|" + want;
        if (key.equals(pickedFor) && System.currentTimeMillis() - pickedAt < 300_000) {
            return picked;
        }
        String use;
        try {
            List<String> ids = models();
            if (!ids.contains(want) && startLoads(want) && hasStartCommand()) {
                if (mayStart && tryStartServer()) {
                    ids = models();
                }
                // Until the command has had its chance, no stand-in (one might load another way, e.g. on the GPU).
                // Once it has run and the model still isn't there, it can't load it, so another model stands in.
                if (!ids.contains(want) && System.currentTimeMillis() - lastStartAttempt > 300_000) {
                    return want;
                }
            }
            use = choose(want, ids);
        } catch (Exception e) {
            return want; // can't reach it: the chat request itself reports that (or starts the server)
        }
        if (!use.equals(want)) {
            VillageVoices.LOG.info("[village_voices] The AI server has no model \"{}\"; using \"{}\"", want, use);
        }
        pickedFor = key;
        picked = use;
        pickedAt = System.currentTimeMillis();
        return use;
    }

    /** Forget the picked model, so the next request checks the server again. */
    private static void repick() {
        pickedFor = null;
    }

    /**
     * Could the start command load this model? Any command the player wrote, yes. The generated start-ai.ps1 only
     * starts LM Studio and loads "action-text", so it's only worth running for that, on LM Studio's port.
     */
    static boolean startLoads(String want) {
        VoicesSettings cfg = VoicesSettings.get();
        return !generatedScript() || cfg.aiUrl.contains(":1234") && "action-text".equals(want);
    }

    private static boolean hasStartCommand() {
        String cmd = VoicesSettings.get().aiStartCommand;
        return cmd != null && !cmd.isBlank() && !cmd.equalsIgnoreCase("none");
    }

    private static boolean generatedScript() {
        String cmd = VoicesSettings.get().aiStartCommand;
        return cmd != null && cmd.contains("start-ai.ps1");
    }

    /** Sends a chat request; completes with the cleaned reply text, or exceptionally on failure/timeout. */
    static CompletableFuture<String> chat(List<Msg> messages, int maxTokens) {
        CompletableFuture<String> out = new CompletableFuture<>();
        PENDING.incrementAndGet();
        EXEC.execute(() -> {
            try {
                out.complete(send(messages, maxTokens, true));
            } catch (Throwable t) {
                out.completeExceptionally(t);
            } finally {
                PENDING.decrementAndGet();
            }
        });
        return out;
    }

    /** A request made right here, on the caller's thread (for a short question that mustn't wait its turn). */
    static String now(List<Msg> messages, int maxTokens) throws Exception {
        return send(messages, maxTokens, false);
    }

    private static String send(List<Msg> messages, int maxTokens, boolean mayStart) throws Exception {
        VoicesSettings cfg = VoicesSettings.get();
        Cores.apply();
        JsonObject body = new JsonObject();
        body.addProperty("model", model(mayStart));
        body.addProperty("max_tokens", maxTokens);
        body.addProperty("temperature", cfg.aiTemperature);
        body.addProperty("stream", false);
        JsonArray arr = new JsonArray();
        List<Msg> msgs = new ArrayList<>(messages);
        if (cfg.aiNoThink && !msgs.isEmpty()) {
            Msg last = msgs.get(msgs.size() - 1);
            msgs.set(msgs.size() - 1, new Msg(last.role(), last.content() + " /no_think"));
        }
        for (Msg m : msgs) {
            JsonObject o = new JsonObject();
            o.addProperty("role", m.role());
            // never show the model Minecraft formatting codes (mod item names like "§c§l§kFlesh Animosity")
            o.addProperty("content", m.content().replaceAll("§.?", ""));
            arr.add(o);
        }
        body.add("messages", arr);
        String url = cfg.aiUrl.replaceAll("/+$", "") + "/chat/completions";
        HttpRequest req = auth(HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(cfg.aiTimeoutSeconds))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)))
                .build();
        HttpResponse<String> resp;
        try {
            resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (ConnectException ce) {
            repick();
            if (mayStart && (!generatedScript() || cfg.aiUrl.contains(":1234")) && tryStartServer()) {
                return send(messages, maxTokens, false);
            }
            throw ce;
        }
        if (resp.statusCode() / 100 != 2) {
            repick();
        }
        if (resp.statusCode() / 100 != 2 && mayStart && (resp.statusCode() == 404 || resp.statusCode() == 400)
                && resp.body().toLowerCase(java.util.Locale.ROOT).contains("model") && startLoads(cfg.aiModel.trim())
                && tryStartServer()) {
            return send(messages, maxTokens, false); // model not loaded (e.g. unloaded after idle): load it, retry
        }
        if (resp.statusCode() / 100 != 2) {
            throw new IllegalStateException("AI server answered HTTP " + resp.statusCode() + ": "
                    + resp.body().substring(0, Math.min(200, resp.body().length())));
        }
        JsonObject root = JsonParser.parseString(resp.body()).getAsJsonObject();
        JsonElement content = root.getAsJsonArray("choices").get(0).getAsJsonObject()
                .getAsJsonObject("message").get("content");
        String text = content == null || content.isJsonNull() ? "" : content.getAsString();
        warned = false;
        return THINK.matcher(text).replaceAll("").replace("<think>", "").replace("</think>", "").trim();
    }

    /** Runs the configured start command once a minute at most, then waits for it. */
    private static boolean tryStartServer() {
        String cmd = VoicesSettings.get().aiStartCommand;
        if (cmd == null || cmd.isBlank() || cmd.equalsIgnoreCase("none")
                || System.currentTimeMillis() - lastStartAttempt < 60_000) {
            return false;
        }
        lastStartAttempt = System.currentTimeMillis();
        try {
            List<String> parts = new ArrayList<>();
            java.util.regex.Matcher m = Pattern.compile("\"([^\"]*)\"|(\\S+)").matcher(cmd);
            while (m.find()) {
                parts.add(m.group(1) != null ? m.group(1) : m.group(2));
            }
            Process p = new ProcessBuilder(parts).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            p.waitFor(120, java.util.concurrent.TimeUnit.SECONDS);
            VillageVoices.LOG.info("[village_voices] Ran AI start command: {}", cmd);
            Cores.apply(true);
            return true;
        } catch (Exception e) {
            VillageVoices.LOG.warn("[village_voices] AI start command failed: {}", e.toString());
            return false;
        }
    }

    /** True the first time a failure is reported since the last success (so the player is told once). */
    static boolean shouldWarn() {
        if (warned) {
            return false;
        }
        warned = true;
        return true;
    }
}
