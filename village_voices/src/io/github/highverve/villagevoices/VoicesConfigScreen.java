package io.github.highverve.villagevoices;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Village Voices' settings, opened from the Config button in the Mods list. Laid out like Minecraft's own options
 * screens. Changes apply as they're made and are saved to config/village_voices/settings.json on Done.
 */
final class VoicesConfigScreen extends Screen {
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    private final Screen parent;
    private final HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this);
    private SettingsList list;

    /** The Test connection result: text and colour, written from the HTTP thread. */
    private volatile String status = "";
    private volatile int statusColor = 0xA0A0A0;
    private volatile boolean testing;

    VoicesConfigScreen(Screen parent) {
        super(Component.literal("Village Voices Settings"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        layout.addTitleHeader(title, font);
        list = layout.addToContents(new SettingsList(minecraft, width, layout.getContentHeight(), layout.getHeaderHeight()));
        fill(list);
        LinearLayout footer = layout.addToFooter(LinearLayout.horizontal().spacing(8));
        footer.addChild(Button.builder(Component.literal("Reset to Defaults"), b -> {
            VoicesSettings.reset();
            minecraft.setScreen(new VoicesConfigScreen(parent));
        }).width(150).tooltip(Tooltip.create(Component.literal("Every setting back to how a fresh install has it."))).build());
        footer.addChild(Button.builder(Component.literal("Done"), b -> onClose()).width(150).build());
        layout.visitWidgets(this::addRenderableWidget);
        repositionElements();
    }

    @Override
    protected void repositionElements() {
        layout.arrangeElements();
        if (list != null) {
            list.updateSize(width, layout);
        }
    }

    @Override
    public void onClose() {
        VoicesSettings.sanitize();
        VoicesSettings.save();
        Cores.apply(); // at once, if the cores changed
        minecraft.setScreen(parent);
    }

    // ---- the settings ----

    private void fill(SettingsList l) {
        VoicesSettings s = VoicesSettings.get();

        l.header("AI Server");
        l.pair(toggle("AI Replies", s.aiEnabled, v -> s.aiEnabled = v,
                        "Villagers and named mobs answer you with a local AI model. Chat \"@Name message\" (pre-filled when you look at one)."),
                toggle("Skip Thinking", s.aiNoThink, v -> s.aiNoThink = v,
                        "Adds Qwen3's \"/no_think\" switch so replies come quickly. Turn off for other model families."));
        l.field("Server URL", s.aiUrl, 256, v -> s.aiUrl = v,
                "Base URL of an OpenAI-compatible server.\nLM Studio: http://127.0.0.1:1234/v1\nOllama: http://127.0.0.1:11434/v1");
        l.field("Model", s.aiModel, 128, v -> s.aiModel = v,
                "The model id as the server lists it. If the server doesn't have it, the first model it lists is used instead.\nLeave blank to always use that.");
        l.field("API Key", s.aiApiKey, 512, v -> s.aiApiKey = v,
                "Only for servers that want a key (cloud or remote). Local servers like LM Studio and Ollama don't.\nKept in config/village_voices/settings.json as plain text.")
                .setFormatter((text, start) -> net.minecraft.util.FormattedCharSequence.forward("*".repeat(text.length()),
                        net.minecraft.network.chat.Style.EMPTY));
        l.pair(slider("Temperature", 0, 1.5, 0.05, s.aiTemperature, v -> s.aiTemperature = v, v -> String.format("%.2f", v),
                        "Higher is more varied and surprising; lower is steadier."),
                slider("Timeout", 5, 180, 5, s.aiTimeoutSeconds, v -> s.aiTimeoutSeconds = (int) v, v -> (int) v + "s",
                        "How long to wait for a reply before giving up."));
        l.field("Start Command", s.aiStartCommand, 1024, v -> s.aiStartCommand = v,
                "Run when the server can't be reached (at most once a minute).\nLeave blank to use start-ai.ps1 for LM Studio, if it's installed; \"none\" never runs anything.");
        int threads = Cores.threads();
        l.pair(slider("LM Studio Cores", 0, threads, 1, s.aiCpuCores, v -> s.aiCpuCores = (int) v,
                v -> (int) v == 0 ? "No limit" : (int) v + " of " + threads,
                "Windows: keeps LM Studio on this many of your processor's threads (the last ones), leaving the rest to"
                        + " Minecraft. Fewer keeps the game smoother; more gives faster replies.\nFor the best speed, set"
                        + " LM Studio's CPU Thread Pool Size to the same number."), null);
        Button test = Button.builder(Component.literal("Test Connection"), b -> test()).width(150)
                .tooltip(Tooltip.create(Component.literal("Asks the server which models it has, and checks the model above is one of them.")))
                .build();
        l.addEntry(new Row(List.of(test)) {
            @Override
            void layout(GuiGraphics g, int left, int top, int width) {
                test.setX(left);
                test.setY(top);
                test.active = !testing;
                if (testing) {
                    g.drawString(font, "Testing...", left + 160, top + 6, 0xA0A0A0);
                }
            }
        });
        // the result, on up to two lines of its own
        l.addEntry(new Row(List.of()) {
            @Override
            void layout(GuiGraphics g, int left, int top, int width) {
                if (testing || status.isEmpty()) {
                    return;
                }
                var lines = font.split(Component.literal(status), width);
                for (int i = 0; i < Math.min(2, lines.size()); i++) {
                    g.drawString(font, lines.get(i), left, top + 2 + i * 10, statusColor);
                }
            }
        });

        l.header("Talking");
        l.pair(slider("Talk Range", 2, 16, 0.5, s.aiTalkRange, v -> s.aiTalkRange = v, v -> blocks(v),
                        "Looking at someone this close fills in \"@Name \" when you open chat."),
                slider("Hear Range", 2, 48, 1, s.aiHearRange, v -> s.aiHearRange = v, v -> blocks(v),
                        "How far away someone can be and still hear \"@Name ...\" typed by hand (never less than the talk range)."));
        l.pair(toggle("Talk in Chat Log", s.aiChatLog, v -> s.aiChatLog = v,
                        "Adds your lines and their replies to your chat history."),
                toggle("\"@all\" Prefill", s.aiGroupPrefill, v -> s.aiGroupPrefill = v,
                        "With nobody under the crosshair but two or more speakers in view, opening chat fills in \"@all \" (anyone may answer)."));
        l.pair(slider("Chime In", 0, 1, 0.05, s.aiChimeInChance, v -> s.aiChimeInChance = v, v -> percent(v),
                        "Chance that a nearby villager chimes in after someone answers you."),
                slider("Chime In (@all)", 0, 1, 0.05, s.aiGroupChimeInChance, v -> s.aiGroupChimeInChance = v, v -> percent(v),
                        "The same, after an \"@all\" message."));
        l.field("Speaking Mobs", String.join(", ", s.aiSpeakingMobs), 1024,
                v -> s.aiSpeakingMobs = new ArrayList<>(Arrays.stream(v.split("[,\\s]+")).filter(x -> !x.isBlank()).toList()),
                "Extra entity ids that speak in words, separated by commas. Villagers, wandering traders and illagers always do.\nExample: guardvillagers:guard");

        l.header("World Awareness");
        l.pair(toggle("Mood Bubbles", s.moodBubbles, v -> s.moodBubbles = v,
                        "Villagers who like you greet you as you pass; ones who don't mutter. Canned lines, no AI."),
                toggle("Remember Deaths", s.aiDeathMemory, v -> s.aiDeathMemory = v,
                        "They mention recent deaths of villagers, golems and named mobs nearby."));
        l.pair(toggle("Know Structures", s.aiStructures, v -> s.aiStructures = v,
                        "They mention above-ground structures in loaded chunks nearby."),
                slider("Structure Range", 32, 512, 16, s.aiStructureRange, v -> s.aiStructureRange = (int) v, v -> blocks(v),
                        "How far away a structure can be and still come up."));

        l.header("Villager Chatter");
        l.pair(toggle("Chatter", s.aiChatter, v -> s.aiChatter = v,
                        "Two nearby villagers on screen sometimes hold a short AI conversation."),
                toggle("Chatter in Chat Log", s.chatterChatLog, v -> s.chatterChatLog = v,
                        "Also puts villager-to-villager lines in your chat history, in grey."));
        l.pair(slider("Least Gap", 20, 600, 10, s.chatterMinSeconds, v -> s.chatterMinSeconds = (int) v, v -> (int) v + "s",
                        "The shortest wait between conversations."),
                slider("Longest Gap", 20, 900, 10, s.chatterMaxSeconds, v -> s.chatterMaxSeconds = (int) v, v -> (int) v + "s",
                        "The longest wait between conversations (never less than the shortest)."));
        l.pair(slider("Lines Each", 2, 10, 1, s.chatterMaxLines, v -> s.chatterMaxLines = (int) v, v -> String.valueOf((int) v),
                        "The most lines one conversation runs to."), null);
    }

    private static String blocks(double v) {
        return (v == Math.floor(v) ? String.valueOf((int) v) : String.valueOf(v)) + " blocks";
    }

    private static String percent(double v) {
        return Math.round(v * 100) + "%";
    }

    private static CycleButton<Boolean> toggle(String label, boolean value, Consumer<Boolean> set, String tip) {
        return CycleButton.onOffBuilder(value).withTooltip(v -> Tooltip.create(Component.literal(tip)))
                .create(0, 0, 150, 20, Component.literal(label), (b, v) -> set.accept(v));
    }

    private static Slider slider(String label, double min, double max, double step, double value, DoubleConsumer set,
            DoubleFunction<String> fmt, String tip) {
        Slider s = new Slider(label, min, max, step, value, set, fmt);
        s.setTooltip(Tooltip.create(Component.literal(tip)));
        return s;
    }

    /** Checks the server's model list, off the render thread. */
    private void test() {
        VoicesSettings s = VoicesSettings.get();
        String model = s.aiModel == null ? "" : s.aiModel.trim();
        HttpRequest req;
        try {
            URI uri = URI.create(s.aiUrl.trim().replaceAll("/+$", "") + "/models");
            req = Ai.auth(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(6)).GET()).build();
        } catch (Exception e) {
            report("That isn't a valid URL (it should start with http://).", 0xFF5555);
            return;
        }
        testing = true;
        HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((res, err) -> {
            testing = false;
            if (err != null) {
                Throwable c = err.getCause() != null ? err.getCause() : err;
                String why = c instanceof java.net.http.HttpTimeoutException ? "It timed out."
                        : c instanceof java.net.ConnectException ? "Nothing is answering at that URL. Is the server running?"
                        : c.getClass().getSimpleName() + ".";
                report("Can't connect. " + why, 0xFF5555);
                return;
            }
            if (res.statusCode() == 401 || res.statusCode() == 403) {
                report("The server wants a valid API key (error " + res.statusCode() + ").", 0xFF5555);
                return;
            }
            if (res.statusCode() != 200) {
                report("The server answered with error " + res.statusCode() + ". Check the URL ends in /v1.", 0xFF5555);
                return;
            }
            List<String> ids = new ArrayList<>();
            try {
                JsonObject o = JsonParser.parseString(res.body()).getAsJsonObject();
                for (JsonElement e : o.getAsJsonArray("data")) {
                    String id = e.getAsJsonObject().get("id").getAsString();
                    if (!id.toLowerCase(java.util.Locale.ROOT).contains("embed")) {
                        ids.add(id); // embedding models can't chat
                    }
                }
            } catch (Exception e) {
                report("Connected, but the reply wasn't a model list.", 0xFFAA00);
                return;
            }
            String cmd = s.aiStartCommand == null ? "" : s.aiStartCommand.trim();
            String use = Ai.choose(model, ids);
            if (ids.contains(model)) {
                report("Connected. \"" + model + "\" is ready.", 0x55FF55);
            } else if (!model.isEmpty() && !cmd.isEmpty() && !cmd.equalsIgnoreCase("none") && Ai.startLoads(model)) {
                report("Connected. \"" + model + "\" isn't loaded yet: the Start Command loads it when needed.", 0x55FF55);
            } else if (ids.isEmpty()) {
                report("Connected, but the server has no chat models. Download or load one.", 0xFFAA00);
            } else if (model.isEmpty()) {
                report("Connected. It will use \"" + use + "\".", 0x55FF55);
            } else {
                report("Connected. No \"" + model + "\" there, so it will use \"" + use + "\".", 0x55FF55);
            }
        });
    }

    private void report(String text, int color) {
        statusColor = color;
        status = text;
    }

    // ---- the list ----

    private final class SettingsList extends ContainerObjectSelectionList<Row> {
        SettingsList(Minecraft mc, int width, int height, int top) {
            super(mc, width, height, top, 25);
        }

        @Override
        public int getRowWidth() {
            return 310;
        }

        @Override
        public int addEntry(Row row) {
            return super.addEntry(row);
        }

        void header(String text) {
            addEntry(new Row(List.of()) {
                @Override
                void layout(GuiGraphics g, int left, int top, int width) {
                    g.drawCenteredString(font, Component.literal(text).withStyle(ChatFormatting.BOLD, ChatFormatting.YELLOW),
                            left + width / 2, top + 9, 0xFFFFFF);
                }
            });
        }

        void pair(AbstractWidget a, AbstractWidget b) {
            addEntry(new Row(b == null ? List.of(a) : List.of(a, b)) {
                @Override
                void layout(GuiGraphics g, int left, int top, int width) {
                    a.setX(left);
                    a.setY(top);
                    if (b != null) {
                        b.setX(left + 160);
                        b.setY(top);
                    }
                }
            });
        }

        EditBox field(String label, String value, int max, Consumer<String> set, String tip) {
            EditBox box = new EditBox(font, 0, 0, 198, 18, Component.literal(label));
            box.setMaxLength(max);
            box.setValue(value == null ? "" : value);
            box.moveCursorToStart(false);
            box.setResponder(set);
            box.setTooltip(Tooltip.create(Component.literal(tip)));
            addEntry(new Row(List.of(box)) {
                @Override
                void layout(GuiGraphics g, int left, int top, int width) {
                    g.drawString(font, label, left, top + 6, 0xFFFFFF);
                    box.setX(left + width - 199);
                    box.setY(top + 1);
                }
            });
            return box;
        }
    }

    /** One row: its widgets, placed (and anything else drawn) by layout() each frame. */
    private abstract static class Row extends ContainerObjectSelectionList.Entry<Row> {
        private final List<AbstractWidget> widgets;

        Row(List<AbstractWidget> widgets) {
            this.widgets = widgets;
        }

        abstract void layout(GuiGraphics g, int left, int top, int width);

        @Override
        public void render(GuiGraphics g, int index, int top, int left, int width, int height, int mouseX, int mouseY,
                boolean hovered, float partial) {
            layout(g, left, top, width);
            for (AbstractWidget w : widgets) {
                w.render(g, mouseX, mouseY, partial);
            }
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return widgets;
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return widgets;
        }
    }

    /** A vanilla slider over [min, max] in steps, showing "Label: value". */
    private static final class Slider extends AbstractSliderButton {
        private final String label;
        private final double min, max, step;
        private final DoubleConsumer set;
        private final DoubleFunction<String> fmt;

        Slider(String label, double min, double max, double step, double value, DoubleConsumer set, DoubleFunction<String> fmt) {
            super(0, 0, 150, 20, Component.empty(), (Math.max(min, Math.min(max, value)) - min) / (max - min));
            this.label = label;
            this.min = min;
            this.max = max;
            this.step = step;
            this.set = set;
            this.fmt = fmt;
            updateMessage();
        }

        private double current() {
            double v = min + value * (max - min);
            v = Math.round(v / step) * step;
            v = Math.round(v * 1000) / 1000.0; // no 0.30000000000000004
            return Math.max(min, Math.min(max, v));
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(label + ": " + fmt.apply(current())));
        }

        @Override
        protected void applyValue() {
            set.accept(current());
        }
    }
}
