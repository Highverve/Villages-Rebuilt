package io.github.highverve.villagesrebuilt.ui;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.highverve.villagesrebuilt.LifeSettings;
import io.github.highverve.villagesrebuilt.VillagesRebuiltApi;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.Util;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;

/**
 * A talk with a villager: a dark box beside them on screen with their line and the replies to pick from. The box
 * fades in, then the line, then each reply in turn; the reply under the mouse (or picked with the arrow keys) lights
 * up and grows a little. Number keys pick a reply; Escape walks off. The world goes on behind it (no pause, no blur).
 * <p>
 * With Village Voices, "Talk" turns the box into a question box: type (it wraps), Enter or the
 * arrow sends, ". . ." while they think, then their answer types out and the box grows to fit it. Escape goes back.
 * <p>
 * Named for Spatial GUI's screen list ("VillagesRebuiltDialogue"). Under Spatial GUI the box keeps the place it opened
 * at, since the whole screen then hangs in the world and moving the view moves it already.
 */
public final class VillagesRebuiltDialogueScreen extends Screen {
    /** Talk with whoever you're looking at. Unbound to start with. */
    public static final KeyMapping KEY = new KeyMapping("key.villages_rebuilt.talk", InputConstants.UNKNOWN.getValue(),
            "key.categories.villages_rebuilt");

    private static final int W = 200, PAD = 8, ROW = 13, GAP = 14, SEND = 14, EDIT_LINES = 8;
    private static final long BOX_FADE = 220, TEXT_DELAY = 120, TEXT_FADE = 220, REPLY_DELAY = 300, REPLY_STEP = 150,
            REPLY_FADE = 200, HOVER = 110, ANSWER_WAIT = 120_000,
            REACT_WAIT = 25_000;
    private static final String ASK = "ask";

    /** The world's projection this frame (set while the level renders), for finding the speaker on screen. */
    private static Matrix4f projection;

    private Net.Talk talk;
    /** This page's replies: the server's, plus "Talk" when Village Voices can answer. */
    private final List<String> ids = new ArrayList<>(), labels = new ArrayList<>(), tips = new ArrayList<>();
    /** Each reply's item icon (drawn where its label has "{}"), or EMPTY. */
    private final List<net.minecraft.world.item.ItemStack> icons = new ArrayList<>();
    private String line = "";
    private final long openedAt = Util.getMillis();
    private long pageAt;
    private int selected = -1;
    private float[] glow = new float[0];
    private long lastFrame = Util.getMillis();
    private boolean answered, waiting;
    /** Where the box sits, eased toward its spot so it glides rather than jumps; and its height, eased as it grows. */
    private float bx = Float.NaN, by, bh = Float.NaN;
    /** Under Spatial GUI: the speaker's place on screen when it opened, kept. */
    private float[] fixed;

    // the question box
    private boolean asking;
    private AskBox edit;
    /** Their answer (typing out from answerAt), or null; asked = when the question went, 0 = not waiting. */
    private String answer;
    private long answerAt, asked;
    /** While waiting on Village Voices to react to something handed over: the line to show if it never does. */
    private String fallback;
    private boolean sendHover;
    private int lastHover = -1;
    private int sx, sy;

    private VillagesRebuiltDialogueScreen(Net.Talk t) {
        super(Component.literal(t.name()));
        page(t);
    }

    /** A talk message from the server: opens the screen, turns its page, or (empty) closes it. */
    static void show(Net.Talk t) {
        Minecraft mc = Minecraft.getInstance();
        if (t.ends()) {
            if (mc.screen instanceof VillagesRebuiltDialogueScreen d) {
                d.answered = true;
                mc.setScreen(null);
            }
            return;
        }
        if (mc.screen instanceof VillagesRebuiltDialogueScreen d && d.talk.entity() == t.entity()) {
            d.page(t);
        } else {
            if (mc.screen instanceof VillagesRebuiltDialogueScreen d) {
                d.answered = true; // the server already ended that talk for this one
            }
            mc.setScreen(new VillagesRebuiltDialogueScreen(t));
        }
    }

    private Mob speaker() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null && mc.level.getEntity(talk.entity()) instanceof Mob m ? m : null;
    }

    private void page(Net.Talk t) {
        talk = t;
        String raw = t.line();
        boolean react = raw.startsWith("^");
        line = voiced(speaker(), react ? raw.substring(1) : raw);
        answer = null;
        asked = 0;
        fallback = null;
        VillagesRebuiltApi.Asker va = VillagesRebuiltApi.asker();
        if (react && va != null && speaker() != null && va.available(speaker())) {
            fallback = line; // Village Voices will say something of its own: ". . ." until it does
            asked = Util.getMillis();
        }
        ids.clear();
        labels.clear();
        tips.clear();
        ids.addAll(t.ids());
        labels.addAll(t.labels());
        tips.addAll(t.tips());
        icons.clear();
        for (String ic : t.icons()) {
            icons.add(stack(ic));
        }
        VillagesRebuiltApi.Asker a = VillagesRebuiltApi.asker();
        Mob m = speaker();
        boolean words = a != null && m != null && a.available(m);
        if (!words && ids.contains("riddle")) { // a riddle is asked in words: only with Village Voices
            int i = ids.indexOf("riddle");
            ids.remove(i);
            labels.remove(i);
            tips.remove(i);
            icons.remove(i);
        }
        if (words && !ids.contains("back") && ids.contains("bye")) {
            int at = ids.contains("play") ? ids.indexOf("play") : ids.contains("trade") ? ids.indexOf("trade") : ids.indexOf("bye");
            ids.add(at, ASK);
            labels.add(at, "Talk");
            tips.add(at, "");
            icons.add(at, net.minecraft.world.item.ItemStack.EMPTY);
        }
        pageAt = Util.getMillis();
        glow = new float[ids.size()];
        selected = -1;
        waiting = false;
        asking = false;
        if (edit != null) {
            removeWidget(edit);
            edit = null;
        }
    }

    /** "minecraft:bread" or "minecraft:torch*8" as a stack to draw; EMPTY for none or an unknown item. */
    private static net.minecraft.world.item.ItemStack stack(String icon) {
        if (icon == null || icon.isEmpty()) {
            return net.minecraft.world.item.ItemStack.EMPTY;
        }
        int star = icon.indexOf('*');
        int count = 1;
        String id = icon;
        if (star > 0) {
            id = icon.substring(0, star);
            try {
                count = Math.max(1, Integer.parseInt(icon.substring(star + 1)));
            } catch (NumberFormatException ignored) {
            }
        }
        var rl = net.minecraft.resources.ResourceLocation.tryParse(id);
        var item = rl == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.getOptional(rl).orElse(null);
        if (item == null) {
            return net.minecraft.world.item.ItemStack.EMPTY;
        }
        net.minecraft.world.item.ItemStack st = new net.minecraft.world.item.ItemStack(item);
        st.setCount(count);
        return st;
    }

    /** A "~" line may open with the speaker's catch-word (from Village Voices), about half the time. */
    static String voiced(Mob mob, String text) {
        if (!text.startsWith("~")) {
            return text;
        }
        String rest = text.substring(1);
        String sound = mob == null ? null : VillagesRebuiltApi.catchWord(mob);
        return sound != null && Math.random() < 0.5 ? sound + " " + rest : rest;
    }

    @Override
    protected void init() {
        VillagesRebuiltApi.talkBox(talk.entity(), this::onAnswer);
        if (asking) {
            openEdit(edit == null ? "" : edit.getValue());
        }
    }

    // ---------------------------------------------------------------- client hooks

    /** Keeps the world's projection for this frame. */
    static void onRenderLevel(net.neoforged.neoforge.client.event.RenderLevelStageEvent e) {
        if (e.getStage() == net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_SKY) {
            projection = new Matrix4f(e.getProjectionMatrix());
        }
    }

    /** The Talk key: opens a talk with the villager under the crosshair. */
    static void onClientTick() {
        Minecraft mc = Minecraft.getInstance();
        while (KEY.consumeClick()) {
            if (mc.screen == null && mc.player != null && mc.crosshairPickEntity instanceof Mob m) {
                Net.answer(new Net.Chosen("talkopen", Integer.toString(m.getId()), "", false));
            }
        }
    }

    /** Spatial GUI's isActive(), looked up once; null when it isn't installed. */
    private static java.lang.reflect.Method spatialActive;
    private static boolean spatialLooked;

    /** Is Spatial GUI drawing this screen out in the world? */
    private static boolean spatial() {
        if (!spatialLooked) {
            spatialLooked = true;
            try {
                spatialActive = Class.forName("org.tastytrash.spatialGUI.api.SpatialGUIAPI").getMethod("isActive");
            } catch (ReflectiveOperationException | LinkageError e) {
                spatialActive = null;
            }
        }
        try {
            return spatialActive != null && (boolean) spatialActive.invoke(null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            spatialActive = null;
            return false;
        }
    }

    // ---------------------------------------------------------------- the question box

    private void openEdit(String text) {
        if (edit != null) {
            removeWidget(edit);
        }
        edit = new AskBox(font, W - PAD * 2 - SEND - 4, Component.literal("Ask " + firstName() + "..."));
        edit.setCharacterLimit(240);
        edit.setValue(text);
        addWidget(edit);
        setFocused(edit);
    }

    private String firstName() {
        String n = talk.name();
        int sp = n.indexOf(' ');
        return sp > 0 ? n.substring(0, sp) : n;
    }

    private static String pick(String... s) {
        return s[(int) (Math.random() * s.length)];
    }

    private void startAsking() {
        asking = true;
        pageAt = Util.getMillis();
        openEdit("");
    }

    private void send() {
        String said = edit == null ? "" : edit.getValue().replaceAll("\\s+", " ").trim();
        Mob m = speaker();
        VillagesRebuiltApi.Asker a = VillagesRebuiltApi.asker();
        if (said.isEmpty() || m == null || a == null || asked > 0) {
            return;
        }
        edit.setValue("");
        answer = null;
        asked = Util.getMillis();
        if (!a.ask(m, said)) {
            asked = 0;
            answered = true; // taken another way (a fine settled): the talk ends without a goodbye
            Net.answer(new Net.Chosen("talk", "quiet", "", false));
        }
    }

    /** Their answer: types out in place of the last. */
    private void onAnswer(Mob mob, String text) {
        answer = text;
        answerAt = Util.getMillis();
        asked = 0;
        fallback = null;
        line = text; // the page behind shows what they said last
    }

    /** How much of the answer has typed out so far. */
    private int typed() {
        if (answer == null) {
            return 0;
        }
        int speed = Math.max(5, LifeSettings.get().dialogueTypeSpeed);
        return (int) Math.min(answer.length(), (Util.getMillis() - answerAt) * speed / 1000);
    }

    // ---------------------------------------------------------------- drawing

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // nothing: the world stays in plain view
    }

    /** A filled box with its corners cut round ({@code r} of 1 or 2), each pixel drawn once so the shade stays even. */
    private static void rounded(GuiGraphics g, int x0, int y0, int x1, int y1, int r, int color) {
        for (int i = 0; i < r; i++) {
            int in = r - i;
            g.fill(x0 + in, y0 + i, x1 - in, y0 + i + 1, color);
            g.fill(x0 + in, y1 - i - 1, x1 - in, y1 - i, color);
        }
        g.fill(x0, y0 + r, x1, y1 - r, color);
    }

    private static float clamp01(float f) {
        return f < 0 ? 0 : f > 1 ? 1 : f;
    }

    private static int lerpColor(int a, int b, float t) {
        int r = (int) ((a >> 16 & 255) + ((b >> 16 & 255) - (a >> 16 & 255)) * t);
        int gr = (int) ((a >> 8 & 255) + ((b >> 8 & 255) - (a >> 8 & 255)) * t);
        int bl = (int) ((a & 255) + ((b & 255) - (a & 255)) * t);
        return r << 16 | gr << 8 | bl;
    }

    /**
     * The speaker's head on screen (gui coordinates) and how far their shoulders reach either side of it, or null if
     * they're behind the camera or gone.
     */
    private float[] anchor(float partial) {
        Minecraft mc = Minecraft.getInstance();
        Entity e = mc.level == null ? null : mc.level.getEntity(talk.entity());
        if (e == null || projection == null) {
            return null;
        }
        var cam = mc.gameRenderer.getMainCamera();
        Vec3 at = e.getPosition(partial).add(0, e.getBbHeight() * 0.85, 0).subtract(cam.getPosition());
        float[] head = onScreen(cam, at);
        // a shoulder's reach to the side (arms included), as the camera sees it
        var left = cam.getLeftVector();
        double reach = e.getBbWidth() * 0.5 + 0.45;
        float[] side = onScreen(cam, at.add(left.x() * reach, left.y() * reach, left.z() * reach));
        if (head == null) {
            return null;
        }
        return new float[] {head[0], head[1], side == null ? 0 : Math.abs(side[0] - head[0])};
    }

    private float[] onScreen(net.minecraft.client.Camera cam, Vec3 at) {
        Vector4f v = new Vector4f((float) at.x, (float) at.y, (float) at.z, 1f);
        new Matrix4f().rotation(cam.rotation().conjugate(new Quaternionf())).transform(v);
        projection.transform(v);
        if (v.w <= 0.05f) {
            return null;
        }
        return new float[] {(v.x / v.w + 1f) / 2f * width, (1f - v.y / v.w) / 2f * height};
    }

    /** Text wrapped to the box, as plain lines. */
    private List<String> wrap(String text) {
        List<String> out = new ArrayList<>();
        for (FormattedText ft : font.getSplitter().splitLines(text, W - PAD * 2, Style.EMPTY)) {
            out.add(ft.getString());
        }
        if (out.isEmpty()) {
            out.add("");
        }
        return out;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        long now = Util.getMillis();
        float dt = Math.min(100, now - lastFrame);
        lastFrame = now;
        if (asked > 0 && fallback != null && now - asked > REACT_WAIT) {
            onAnswer(null, fallback);
        } else if (asked > 0 && fallback == null && now - asked > ANSWER_WAIT) {
            onAnswer(null, "(No answer comes.)");
        }

        // what's said: the line, or in the question box their answer typing out, or ". . ." while they think
        List<String> said;
        int shown = Integer.MAX_VALUE;
        if (asked > 0 && (asking || fallback != null)) {
            said = List.of(". . .".substring(0, 1 + 2 * (int) (now / 350 % 3)));
        } else if (answer != null) {
            said = wrap(answer);
            shown = typed();
        } else {
            said = wrap(line);
        }
        // lines typed out so far (the box grows as they come)
        int lines = said.size();
        if (shown != Integer.MAX_VALUE) {
            int left = shown;
            lines = 1;
            for (int i = 0; i < said.size(); i++) {
                if (left <= said.get(i).length() || i == said.size() - 1) {
                    lines = i + 1;
                    break;
                }
                left -= said.get(i).length();
            }
        }
        int n = ids.size();
        int body = asking ? editHeight() + 4 + 9 : n * ROW;
        float h = PAD + 10 + lines * 10 + 6 + body + PAD - 2;
        bh = Float.isNaN(bh) ? h : bh + (h - bh) * clamp01(dt / 80f);
        int hh = Math.round(bh);

        // beside the speaker: their chosen side, or the other if there's no room
        float[] a;
        if (spatial()) {
            if (fixed == null) {
                fixed = anchor(partial);
            }
            a = fixed;
        } else {
            fixed = null;
            a = anchor(partial);
        }
        float ax = a == null ? width / 2f : a[0], ay = a == null ? height / 2f : a[1];
        float gap = GAP + (a == null ? 0 : Math.min(width / 3f, a[2])); // clear of their head and arms
        boolean right = LifeSettings.get().dialogueRight;
        float tx = right ? ax + gap : ax - gap - W;
        if (tx < 6 || tx + W > width - 6) {
            float other = right ? ax - gap - W : ax + gap;
            tx = other >= 6 && other + W <= width - 6 ? other : Math.max(6, Math.min(width - W - 6, tx));
        }
        float ty = Math.max(6, Math.min(height - hh - 6, ay - hh / 2f));
        if (Float.isNaN(bx)) {
            bx = tx;
            by = ty;
        } else {
            float k = clamp01(dt / 90f);
            bx += (tx - bx) * k;
            by += (ty - by) * k;
        }
        int x = Math.round(bx), y = Math.round(by);

        float box = clamp01((now - openedAt) / (float) BOX_FADE);
        rounded(g, x, y, x + W, y + hh, 2, (int) (box * 0xB0) << 24);
        // the gold edge along the top, following its rounded corners down
        int edge = (int) (box * 0x50) << 24 | 0xC8A060;
        g.fill(x + 2, y, x + W - 2, y + 1, edge);
        g.fill(x + 1, y + 1, x + 2, y + 2, edge);
        g.fill(x + W - 2, y + 1, x + W - 1, y + 2, edge);
        g.fill(x, y + 2, x + 1, y + 3, edge);
        g.fill(x + W - 1, y + 2, x + W, y + 3, edge);

        float words = clamp01((now - pageAt - TEXT_DELAY) / (float) TEXT_FADE);
        if (asking) {
            words = 1f;
        }
        int ty0 = y + PAD;
        if (words > 0.02f) {
            int al = Math.max(4, (int) (words * 255)) << 24;
            g.drawString(font, talk.name(), x + PAD, ty0, al | 0xE0B050, false);
            if (!asking && !ids.contains("back")) { // the main page: how they regard you, top right
                int r = talk.regard();
                String rs = r > 0 ? "+" + r : Integer.toString(r);
                int rc = r > 0 ? 0x6FD46F : r < 0 ? 0xE06060 : 0x9A9A9A;
                g.drawString(font, rs, x + W - PAD - font.width(rs), ty0, al | rc, false);
            }
            int left = shown;
            for (int i = 0; i < lines; i++) {
                String s = said.get(i);
                if (left < s.length()) {
                    s = s.substring(0, Math.max(0, left));
                }
                left -= said.get(i).length();
                if (y + hh - PAD < ty0 + 10 + i * 10 + 8) {
                    break; // the box is still growing to fit
                }
                g.drawString(font, s, x + PAD, ty0 + 10 + i * 10, al | (asked > 0 ? 0xB0B0B0 : 0xF0F0F0), false);
            }
        }
        int ry = y + hh - PAD + 2 - body;

        if (asking) {
            renderAsk(g, x, ry, mouseX, mouseY, partial);
            lastHover = -1;
            return;
        }

        // which reply is under the mouse
        int hover = -1;
        if (mouseX >= x && mouseX < x + W && mouseY >= ry - 2 && mouseY < ry - 2 + n * ROW) {
            hover = (mouseY - ry + 2) / ROW;
        }
        String tip = null;
        net.minecraft.world.item.ItemStack tipItem = net.minecraft.world.item.ItemStack.EMPTY;
        for (int i = 0; i < n; i++) {
            float in = clamp01((now - pageAt - REPLY_DELAY - i * REPLY_STEP) / (float) REPLY_FADE);
            boolean can = tips.get(i).isEmpty();
            float target = i == selected && can && !waiting ? 1f : 0f;
            glow[i] += (target - glow[i]) * clamp01(dt / HOVER);
            if (in <= 0.02f) {
                continue;
            }
            float gl = glow[i] * in;
            int top = ry + i * ROW - 2;
            if (gl > 0.02f) {
                rounded(g, x + 3, top, x + W - 3, top + ROW, 1, (int) (gl * 0x40) << 24 | 0xE0C080);
                g.fill(x + 3, top + 1, x + 4, top + ROW - 1, (int) (gl * 0xC0) << 24 | 0xE0B050);
            }
            int base = can ? (waiting ? 0x9A9A9A : 0xCFCFCF) : 0x6A6A6A;
            int col = Math.max(4, (int) (in * 255)) << 24 | lerpColor(base, 0xFFE27A, gl);
            String[] parts = ((i + 1) + ".  " + labels.get(i)).split("\\{\\}", 2);
            net.minecraft.world.item.ItemStack icon = i < icons.size() ? icons.get(i) : net.minecraft.world.item.ItemStack.EMPTY;
            float scale = 1f + 0.06f * gl;
            float lx = x + PAD + 2 * gl, ly = ry + i * ROW;
            int room = (int) ((W - PAD * 2 - 4) / scale);
            g.pose().pushPose();
            g.pose().translate(lx, ly + 4, 0);
            g.pose().scale(scale, scale, 1f);
            String first = font.plainSubstrByWidth(parts[0], room);
            g.drawString(font, first, 0, -4, col, false);
            if (parts.length > 1) {
                int ix = font.width(first);
                if (!icon.isEmpty() && in > 0.5f) {
                    g.pose().pushPose();
                    g.pose().translate(ix, -6.5f, 0);
                    g.pose().scale(0.75f, 0.75f, 1f);
                    g.renderItem(icon, 0, 0);
                    g.renderItemDecorations(font, icon, 0, 0);
                    g.pose().popPose();
                    float sx0 = lx + ix * scale, sy0 = ly + 4 - 6.5f * scale;
                    if (mouseX >= sx0 && mouseX < sx0 + 12 * scale && mouseY >= sy0 && mouseY < sy0 + 12 * scale) {
                        tipItem = icon;
                    }
                }
                int after = ix + (icon.isEmpty() ? 0 : 14);
                g.drawString(font, font.plainSubstrByWidth(parts[1], Math.max(0, room - after)), after, -4, col, false);
            }
            g.pose().popPose();
            if (i == hover && !can) {
                tip = tips.get(i);
            }
        }
        if (tip != null) {
            g.renderTooltip(font, Component.literal(tip), mouseX, mouseY);
        } else if (!tipItem.isEmpty()) {
            g.renderTooltip(font, tipItem.getHoverName(), mouseX, mouseY);
        }
        lastHover = hover;
    }

    /** The question box: where to type, the send arrow, and a hint under them. */
    private void renderAsk(GuiGraphics g, int x, int top, int mouseX, int mouseY, float partial) {
        float in = clamp01((Util.getMillis() - pageAt) / 200f);
        if (edit == null) {
            return;
        }
        int eh = editHeight();
        edit.setX(x + PAD);
        edit.setY(top);
        edit.setHeight(eh);
        edit.render(g, mouseX, mouseY, partial);
        // the send arrow, beside the box, level with its last line
        sx = x + W - PAD - SEND;
        sy = top + eh - SEND - Math.min(2, (eh - SEND) / 2);
        sendHover = mouseX >= sx && mouseX < sx + SEND && mouseY >= sy && mouseY < sy + SEND;
        boolean can = asked == 0 && !edit.getValue().isBlank();
        int al = Math.max(4, (int) (in * 255)) << 24;
        rounded(g, sx, sy, sx + SEND, sy + SEND, 1, (int) (in * (sendHover && can ? 0x70 : 0x30)) << 24 | 0xE0C080);
        int col = al | (can ? (sendHover ? 0xFFE27A : 0xE0B050) : 0x6A6A6A);
        for (int i = 0; i < 7; i++) { // a small arrow pointing right
            int w = 4 - Math.abs(3 - i);
            g.fill(sx + 5, sy + 4 + i, sx + 5 + w, sy + 5 + i, col);
        }
        g.pose().pushPose();
        g.pose().translate(x + PAD, top + eh + 4, 0);
        g.pose().scale(0.75f, 0.75f, 1f);
        g.drawString(font, "Esc: Back  •  Enter: Send", 0, 0, al | 0x8A8A8A, false);
        g.pose().popPose();
    }

    /** The question box's height: as many lines as are typed (up to EDIT_LINES, then it scrolls). */
    private int editHeight() {
        int lines = edit == null ? 1 : Math.max(1, Math.min(EDIT_LINES, edit.getInnerHeight() / font.lineHeight));
        return lines * font.lineHeight + 8;
    }

    /** The text box, restyled: a rounded charcoal panel with no border, letter count or scrollbar. */
    private static final class AskBox extends MultiLineEditBox {
        AskBox(net.minecraft.client.gui.Font font, int w, Component placeholder) {
            super(font, 0, 0, w, font.lineHeight + 8, placeholder, Component.literal("Your question"));
        }

        @Override
        protected void renderBackground(GuiGraphics g) {
            rounded(g, getX(), getY(), getX() + width, getY() + height, 2, 0xFF262626);
        }

        @Override
        protected void renderDecorations(GuiGraphics g) {
            // no letter count, no scrollbar
        }

        @Override
        protected boolean scrollbarVisible() {
            return false;
        }
    }

    // ---------------------------------------------------------------- input

    @Override
    public void mouseMoved(double mx, double my) {
        if (!asking && lastHover >= 0 && lastHover < ids.size()) {
            selected = lastHover;
        }
        super.mouseMoved(mx, my);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (asking) {
            if (button == 0 && sendHover) {
                send();
                return true;
            }
            return super.mouseClicked(mx, my, button);
        }
        if (button == 0 && lastHover >= 0 && lastHover < ids.size()) {
            pick(lastHover);
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (asking) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                asking = false; // back to the replies
                pageAt = Util.getMillis() - REPLY_DELAY;
                removeWidget(edit);
                edit = null;
                setFocused(null);
                return true;
            }
            if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && (mods & GLFW.GLFW_MOD_SHIFT) == 0) {
                send();
                return true;
            }
            return super.keyPressed(key, scan, mods);
        }
        int n = ids.size();
        if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_9 && key - GLFW.GLFW_KEY_1 < n) {
            pick(key - GLFW.GLFW_KEY_1);
            return true;
        }
        if (key >= GLFW.GLFW_KEY_KP_1 && key <= GLFW.GLFW_KEY_KP_9 && key - GLFW.GLFW_KEY_KP_1 < n) {
            pick(key - GLFW.GLFW_KEY_KP_1);
            return true;
        }
        if ((key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_S || key == GLFW.GLFW_KEY_W) && n > 0) {
            int step = key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_S ? 1 : -1;
            int s = selected;
            for (int tries = 0; tries < n; tries++) {
                s = Math.floorMod((s < 0 && step < 0 ? 0 : s) + step, n);
                if (tips.get(s).isEmpty()) {
                    break;
                }
            }
            selected = s;
            return true;
        }
        if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER || key == GLFW.GLFW_KEY_SPACE) && selected >= 0) {
            pick(selected);
            return true;
        }
        return super.keyPressed(key, scan, mods); // Escape: walk off
    }

    private void pick(int i) {
        if (waiting || i < 0 || i >= ids.size() || !tips.get(i).isEmpty() || Util.getMillis() - pageAt < REPLY_DELAY) {
            return;
        }
        if (ids.get(i).equals(ASK)) {
            startAsking();
            return;
        }
        if (ids.get(i).equals("riddle")) {
            startAsking(); // straight to the question box, the riddle asked for: then answer it there
            edit.setValue(pick("Tell me a riddle!", "Do you know any riddles?", "Can you give me a riddle?"));
            send();
            return;
        }
        waiting = true;
        selected = i;
        Net.answer(new Net.Chosen("talk", ids.get(i), "", false));
    }

    @Override
    public void removed() {
        VillagesRebuiltApi.talkBox(-1, null);
        if (!answered) {
            answered = true;
            Net.answer(new Net.Chosen("talk", "", "", false)); // walked off without a word
        }
        super.removed();
    }
}
