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
 * With Village Voices, a line to type on sits under the replies on every page: a thin rule until you start (the first
 * letter typed, a click, or Enter with nothing picked), then a panel that grows as you type. Enter or the arrow sends;
 * ". . ." while they think, then their answer types out in place of their line, the replies still there below it. The
 * line they last said goes with the question, as theirs, so a follow-up to a scripted line makes sense. Escape clears
 * and leaves the line; a second Escape walks off.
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

    /** The world's projection this frame (set while the level renders), for finding the speaker on screen. */
    private static Matrix4f projection;

    private Net.Talk talk;
    /** This page's replies, as the server sent them (less the riddle without Village Voices). */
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

    // the line to type on (with Village Voices): words = they can be asked things now
    private boolean words;
    private AskBox edit;
    /** Their answer (typing out from answerAt), or null; asked = when the question went, 0 = not waiting. */
    private String answer;
    private long answerAt, asked;
    /** While waiting on Village Voices to react to something handed over: the line to show if it never does. */
    private String fallback;
    private boolean sendHover;
    private int lastHover = -1;
    /** The lit reply was lit by the mouse (it goes out when the mouse leaves the replies). */
    private boolean mousePicked;
    private int sx, sy;

    // a counted gift ("How many?"): its reply's row, the count picked (from 1 up to max), and its - and + buttons
    private int amountRow = -1, amount = 1, amountMax = 1;
    private int minusX = -1, plusX = -1, stepY;

    /** On a vote-intention page: {issue, facts} to judge an argument by (null elsewhere); the bar's notch, and where it's drawn. */
    private String[] argue;
    private boolean bar;
    private float notch, notchAt = Float.NaN;
    private static final int BAR_H = 12;
    /** A service asked for in words: "name" (a new name for what's in hand) or "book" (a subject); null otherwise. */
    private String typed;
    private boolean focusLine;

    private VillagesRebuiltDialogueScreen(Net.Talk t) {
        super(Component.literal(t.name()));
        page(t);
    }

    /** A talk message from the server: opens the screen, turns its page, or (empty) closes it. */
    static void show(Net.Talk t) {
        Minecraft mc = Minecraft.getInstance();
        boolean vote = t.ids().stream().anyMatch(id -> id.startsWith("vote:"));
        boolean toll = t.ids().stream().anyMatch(id -> id.startsWith("toll:"));
        boolean jail = t.ids().stream().anyMatch(id -> id.startsWith("jail:"));
        boolean auto = (vote || toll || jail) && t.regard() == 1;
        if (auto && !(mc.screen instanceof VillagesRebuiltDialogueScreen) && blocked(mc)) {
            // opened by itself at a bad moment: not now, just a word (the next item tries again)
            mc.gui.setOverlayMessage(Component.literal(jail ? "A guard is reading out your fines."
                    : toll ? "A guard wants a word with you."
                    : "The vote has begun: right-click the bell to take part.").withStyle(net.minecraft.ChatFormatting.YELLOW), false);
            Net.answer(new Net.Chosen("talk", jail ? "jail:hold" : toll ? "toll:hold" : "vote:hold", "", false));
            return;
        }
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
            VillagesRebuiltDialogueScreen d = new VillagesRebuiltDialogueScreen(t);
            if (auto && LifeSettings.get().talkTurnCamera && mc.player != null) {
                d.turnAt = Util.getMillis(); // the view turns to whoever is speaking
                d.turnYaw = mc.player.getYRot();
                d.turnPitch = mc.player.getXRot();
            }
            mc.setScreen(d);
        }
    }

    /** Not a moment for the box to open by itself: another screen up, a fight just now, gliding or riding. */
    private static boolean blocked(Minecraft mc) {
        var pl = mc.player;
        return mc.screen != null || pl == null || pl.isFallFlying() || pl.isPassenger() || pl.hurtTime > 0
                || pl.getLastHurtByMob() != null && pl.tickCount - pl.getLastHurtByMobTimestamp() < 100;
    }

    /** Turning the view to the speaker (opened by itself): when it began (0 = not turning), and from where. */
    private long turnAt;
    private float turnYaw, turnPitch;
    private static final long TURN = 500;

    private void turn() {
        if (turnAt == 0) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Mob m = speaker();
        if (mc.player == null || m == null) {
            turnAt = 0;
            return;
        }
        float k = clamp01((Util.getMillis() - turnAt) / (float) TURN);
        k = k * k * (3 - 2 * k); // eased
        Vec3 eye = mc.player.getEyePosition(), head = m.getEyePosition();
        double dx = head.x - eye.x, dy = head.y - eye.y, dz = head.z - eye.z;
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        float y = turnYaw + net.minecraft.util.Mth.wrapDegrees(yaw - turnYaw) * k;
        float x = turnPitch + (pitch - turnPitch) * k;
        mc.player.setYRot(y);
        mc.player.setXRot(x);
        mc.player.yRotO = y;
        mc.player.xRotO = x;
        mc.player.setYHeadRot(y);
        if (k >= 1) {
            turnAt = 0;
        }
    }

    private Mob speaker() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null && mc.level.getEntity(talk.entity()) instanceof Mob m ? m : null;
    }

    private void page(Net.Talk t) {
        // the same replies again (a vote's count going up, a choice made): no fading in afresh
        boolean same = talk != null && talk.entity() == t.entity() && talk.ids().equals(t.ids()) && talk.labels().equals(t.labels());
        talk = t;
        String raw = t.line();
        boolean react = raw.startsWith("^");
        line = voiced(speaker(), react ? raw.substring(1) : raw);
        answer = null;
        if (asked == 0 || fallback != null) {
            asked = 0; // a question still out keeps its ". . ." under the new page's line, until the answer comes
        }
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
        words = a != null && m != null && a.available(m) && !ids.contains("vote:leave") && !ids.contains("toll:leave")
                && !ids.contains("jail:pay"); // no typing at a vote or the toll
        if (!words && ids.contains("riddle")) { // a riddle is asked in words: only with Village Voices
            int i = ids.indexOf("riddle");
            ids.remove(i);
            labels.remove(i);
            tips.remove(i);
            icons.remove(i);
        }
        // a villager's intention on a vote: the bar, and an argument made on the line (Village Voices judges it)
        argue = null;
        bar = false;
        for (String id : ids) {
            if (id.startsWith("vint:back|")) {
                String[] parts = id.split("\\|", 3);
                argue = new String[] {parts.length > 1 ? parts[1] : "", parts.length > 2 ? parts[2] : ""};
                bar = true;
                notch = Math.max(-50, Math.min(50, t.regard()));
                if (Float.isNaN(notchAt)) {
                    notchAt = notch;
                }
            }
        }
        if (!bar) {
            notchAt = Float.NaN;
        }
        typed = ids.contains("svc:back|name") ? "name" : ids.contains("svc:back|book") ? "book" : null;
        if ("name".equals(typed)) {
            words = true; // a name is typed, Village Voices or not
        }
        if (typed != null && words) {
            focusLine = true;
        }
        if ((!words || VillagesRebuiltApi.writer() == null) && ids.contains("svc:book")) { // a book is asked for in words
            int i = ids.indexOf("svc:book");
            ids.remove(i);
            labels.remove(i);
            tips.remove(i);
            icons.remove(i);
        }
        if ((!words || VillagesRebuiltApi.arguer() == null) && ids.contains("vint:argue")) { // argued in words only
            int i = ids.indexOf("vint:argue");
            ids.remove(i);
            labels.remove(i);
            tips.remove(i);
            icons.remove(i);
        }
        amountRow = -1;
        for (int i = 0; i < ids.size(); i++) {
            if (ids.get(i).startsWith("giftn:")) {
                amountRow = i;
                try {
                    amountMax = Math.max(1, Integer.parseInt(ids.get(i).substring(6)));
                } catch (NumberFormatException e) {
                    amountMax = 1;
                }
                amount = 1;
            }
        }
        minusX = plusX = -1;
        waiting = false;
        if (same && glow.length == ids.size()) {
            if (font != null) {
                ensureEdit();
            }
            return;
        }
        pageAt = Util.getMillis();
        glow = new float[ids.size()];
        selected = -1;
        if (font != null) {
            ensureEdit();
        }
    }

    /** Icons drawn with a count of 0 (a price waived): "minecraft:emerald*0". */
    private static final java.util.Set<net.minecraft.world.item.ItemStack> ZERO =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    /** "minecraft:bread" or "minecraft:torch*8" as a stack to draw; EMPTY for none or an unknown item. */
    private static net.minecraft.world.item.ItemStack stack(String icon) {
        if (icon != null && icon.endsWith("*0")) {
            var one = stack(icon.substring(0, icon.length() - 2));
            if (!one.isEmpty()) {
                ZERO.add(one);
            }
            return one;
        }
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
        boolean had = edit != null && getFocused() == edit;
        String text = edit == null ? "" : edit.getValue();
        edit = null; // init() clears the widgets: a fresh one, keeping what was typed
        ensureEdit();
        if (edit != null) {
            edit.setValue(text);
            if (had) {
                setFocused(edit);
            }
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

    // ---------------------------------------------------------------- the line to type on

    /** The typing line when they can be asked things, gone when they can't. */
    private void ensureEdit() {
        if (words && edit == null) {
            edit = new AskBox(font, W - PAD * 2 - SEND - 4, Component.empty());
            edit.setCharacterLimit(240);
            addWidget(edit);
        } else if (!words && edit != null) {
            removeWidget(edit);
            if (getFocused() == edit) {
                setFocused(null);
            }
            edit = null;
        }
    }

    private boolean typing() {
        return edit != null && getFocused() == edit;
    }

    /** Is the typing line open as a panel (being typed in, or holding words), rather than a thin rule? */
    private boolean editOpen() {
        return edit != null && (typing() || !edit.getValue().isEmpty());
    }

    /** What they said last, as it reads (no markup), to go with the question as theirs. */
    private String heard() {
        String h = line == null ? "" : line.replace("**", "").replace("[[", "").replace("]]", "").replaceAll("~~", "").trim();
        return h.startsWith("(") ? "" : h;
    }

    /** Is an answer from them still on its way, past the one just shown (Village Voices keeps count)? */
    private boolean thinking() {
        VillagesRebuiltApi.Asker a = VillagesRebuiltApi.asker();
        Mob m = speaker();
        return words && a != null && m != null && a.thinking(m);
    }

    private static String pick(String... s) {
        return s[(int) (Math.random() * s.length)];
    }

    private void send() {
        String said = edit == null ? "" : edit.getValue().replaceAll("\\s+", " ").trim();
        if ("name".equals(typed) && !said.isEmpty() && !waiting) {
            edit.setValue("");
            waiting = true;
            Net.answer(new Net.Chosen("talk", "svcname:" + said, "", false));
            return;
        }
        VillagesRebuiltApi.Writer wr = VillagesRebuiltApi.writer();
        if ("book".equals(typed) && wr != null && !said.isEmpty() && asked == 0) {
            edit.setValue("");
            answer = null;
            line = "Let me see if I have that book...";
            asked = Util.getMillis();
            if (!wr.write(talk.name(), said, r -> {
                asked = 0;
                Net.answer(new Net.Chosen("talk", "svcbook:" + r, "", false));
            })) {
                asked = 0;
            }
            return;
        }
        Mob m = speaker();
        VillagesRebuiltApi.Asker a = VillagesRebuiltApi.asker();
        if (said.isEmpty() || m == null || a == null || asked > 0) {
            return;
        }
        String h = heard();
        edit.setValue("");
        answer = null;
        asked = Util.getMillis();
        VillagesRebuiltApi.Arguer ar = VillagesRebuiltApi.arguer();
        if (argue != null && ar != null) {
            // an argument about the vote: judged, and the villager answers it (and the bar moves) from the server
            if (!ar.argue(argue[0], argue[1], said, r -> {
                asked = 0;
                Net.answer(new Net.Chosen("talk", "vargue:" + r, "", false));
            })) {
                asked = 0;
            }
            return;
        }
        if (!a.ask(m, said, h)) {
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
        if (focusLine && edit != null) {
            focusLine = false;
            setFocused(edit); // a name or a subject: straight onto the line
        }
        turn();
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
        String dots = ". . .".substring(0, 1 + 2 * (int) (now / 350 % 3));
        boolean more = asked == 0 && thinking();
        if (asked > 0 && fallback != null) {
            said = List.of(dots); // a reaction on its way: the line it stands in for waits
        } else if (asked > 0) {
            said = line.isEmpty() ? new ArrayList<>() : new ArrayList<>(wrap(line)); // a question out: their line stays, ". . ." under it
            said.add(dots);
        } else if (answer != null) {
            said = new ArrayList<>(wrap(answer));
            shown = typed();
            if (more && shown >= answer.length()) {
                said.add(dots); // another answer still to come (a reaction, then a question)
                shown = Integer.MAX_VALUE;
            }
        } else {
            said = line.isEmpty() ? new ArrayList<>() : new ArrayList<>(wrap(line)); // no line: replies only
            if (more) {
                said.add(dots);
            }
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
        int body = n * ROW + (edit != null ? 4 + rowHeight() : 0);
        float h = PAD + 10 + lines * 10 + 6 + (bar ? BAR_H : 0) + body + PAD - 2;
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

        float wordsIn = clamp01((now - pageAt - TEXT_DELAY) / (float) TEXT_FADE);
        int ty0 = y + PAD;
        if (wordsIn > 0.02f) {
            int al = Math.max(4, (int) (wordsIn * 255)) << 24;
            g.drawString(font, talk.name(), x + PAD, ty0, al | 0xE0B050, false);
            if (ids.contains("bye")) { // the main page: how they regard you, top right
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
                g.drawString(font, s, x + PAD, ty0 + 10 + i * 10, al | ((asked > 0 || more) && i == said.size() - 1 ? 0xB0B0B0 : 0xF0F0F0), false);
            }
        }
        int ry = y + hh - PAD + 2 - body;
        if (bar && wordsIn > 0.02f) {
            renderBar(g, x, ry - BAR_H - 2, wordsIn, dt);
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
                    if (ZERO.contains(icon)) {
                        g.renderItemDecorations(font, icon, 0, 0, "0");
                    } else {
                        g.renderItemDecorations(font, icon, 0, 0);
                    }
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
            if (i == amountRow) {
                renderAmount(g, x, top, in, mouseX, mouseY);
            }
            if (i == hover && !can) {
                tip = tips.get(i);
            }
        }
        if (edit != null) {
            renderAsk(g, x, ry + n * ROW + 4, mouseX, mouseY, partial);
        }
        if (tip != null) {
            g.renderTooltip(font, Component.literal(tip), mouseX, mouseY);
        } else if (!tipItem.isEmpty()) {
            g.renderTooltip(font, tipItem.getHoverName(), mouseX, mouseY);
        }
        lastHover = hover;
        if (hover < 0 && mousePicked) {
            selected = -1;
            mousePicked = false;
        }
    }

    /** The count on a counted gift's row, right-aligned: [-] 5 [+]. */
    /** Five segments, red to green, and a notch where they lean (sliding when an argument moves them). */
    private void renderBar(GuiGraphics g, int x, int top, float in, float dt) {
        int[] cols = {0xD84A4A, 0xE0903C, 0xE0D050, 0xA0D050, 0x5CC060};
        int x0 = x + PAD, w = W - PAD * 2, seg = (w - 4) / 5, al = Math.max(4, (int) (in * 0xD0)) << 24;
        int y0 = top + 4;
        for (int i = 0; i < 5; i++) {
            int sx = x0 + i * (seg + 1);
            g.fill(sx, y0, sx + seg, y0 + 4, al | cols[i]);
        }
        notchAt += (notch - notchAt) * clamp01(dt / 250f);
        int full = seg * 5 + 4;
        int nx = x0 + Math.round((notchAt + 50) / 100f * (full - 1));
        int na = Math.max(4, (int) (in * 255)) << 24;
        g.fill(nx - 1, y0 - 3, nx + 2, y0 + 7, na | 0x202020);
        g.fill(nx, y0 - 2, nx + 1, y0 + 6, na | 0xFFFFFF);
    }

    private void renderAmount(GuiGraphics g, int x, int top, float in, int mouseX, int mouseY) {
        int al = Math.max(4, (int) (in * 255)) << 24;
        plusX = x + W - PAD - 10;
        minusX = plusX - 32;
        stepY = top + 2;
        for (int b = 0; b < 2; b++) {
            int bx0 = b == 0 ? minusX : plusX;
            boolean can = b == 0 ? amount > 1 : amount < amountMax;
            boolean over = overStep(bx0, mouseX, mouseY);
            rounded(g, bx0, stepY, bx0 + 10, stepY + 10, 1, (int) (in * (over && can ? 0x70 : 0x30)) << 24 | 0xE0C080);
            int col = al | (can ? (over ? 0xFFE27A : 0xE0B050) : 0x6A6A6A);
            g.fill(bx0 + 2, stepY + 4, bx0 + 8, stepY + 6, col); // the bar of - and +
            if (b == 1) {
                g.fill(bx0 + 4, stepY + 2, bx0 + 6, stepY + 8, col);
            }
        }
        String num = Integer.toString(amount);
        g.drawString(font, num, (minusX + 10 + plusX) / 2 - font.width(num) / 2 + 1, stepY + 1, al | 0xF0F0F0, false);
    }

    private boolean overStep(int bx0, double mx, double my) {
        return bx0 >= 0 && mx >= bx0 - 1 && mx < bx0 + 11 && my >= stepY - 1 && my < stepY + 11;
    }

    /** Steps the count by one (by ten with Shift), within 1 to what's in hand. */
    private void step(int dir) {
        int by = hasShiftDown() ? 10 : 1;
        amount = Math.max(1, Math.min(amountMax, amount + dir * by));
    }

    /** The typing line: a thin rule until it's in use, then the panel; and the send arrow beside it. */
    private void renderAsk(GuiGraphics g, int x, int top, int mouseX, int mouseY, float partial) {
        float in = clamp01((Util.getMillis() - pageAt - REPLY_DELAY - ids.size() * REPLY_STEP) / (float) REPLY_FADE);
        if (edit == null) {
            return;
        }
        int eh = rowHeight();
        edit.setX(x + PAD);
        edit.setY(top);
        edit.setHeight(eh);
        if (editOpen()) {
            edit.render(g, mouseX, mouseY, partial);
        } else {
            int mid = top + eh / 2;
            boolean over = edit.isMouseOver(mouseX, mouseY);
            g.fill(x + PAD, mid, x + W - PAD - SEND - 4, mid + 1, (int) (in * (over ? 0x90 : 0x50)) << 24 | 0xC8A060);
        }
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
    }

    /** The typing line's height: the send arrow's while it's a rule, else as many lines as are typed (up to EDIT_LINES). */
    private int rowHeight() {
        return editOpen() ? editHeight() : SEND;
    }

    /** The panel's height: as many lines as are typed (up to EDIT_LINES, then it scrolls). */
    private int editHeight() {
        int lines = edit == null ? 1 : Math.max(1, Math.min(EDIT_LINES, edit.getInnerHeight() / font.lineHeight));
        return lines * font.lineHeight + 8;
    }

    /** The text box, restyled: a rounded charcoal panel with no border, letter count or scrollbar. */
    private static final class AskBox extends MultiLineEditBox {
        AskBox(net.minecraft.client.gui.Font font, int w, Component placeholder) {
            super(font, 0, 0, w, font.lineHeight + 8, placeholder, Component.literal("Say something"));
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
        if (lastHover >= 0 && lastHover < ids.size()) {
            selected = lastHover;
            mousePicked = true;
        } else if (mousePicked) {
            selected = -1; // the mouse moved off: nothing lit (a reply picked with the keys stays lit)
            mousePicked = false;
        }
        super.mouseMoved(mx, my);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (amountRow >= 0 && button == 0 && (overStep(minusX, mx, my) || overStep(plusX, mx, my))) {
            step(overStep(plusX, mx, my) ? 1 : -1);
            if (typing()) {
                setFocused(null);
            }
            return true;
        }
        if (edit != null && button == 0 && sendHover) {
            send();
            return true;
        }
        if (edit != null && edit.isMouseOver(mx, my)) {
            setFocused(edit);
            return super.mouseClicked(mx, my, button);
        }
        if (typing()) {
            setFocused(null); // clicking away leaves the line (what's typed stays)
        }
        if (button == 0 && lastHover >= 0 && lastHover < ids.size()) {
            pick(lastHover);
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    /** The wheel steps a counted gift's number (unless the line is being typed in). */
    @Override
    public boolean mouseScrolled(double mx, double my, double sxd, double syd) {
        if (amountRow >= 0 && !typing() && syd != 0) {
            step(syd > 0 ? 1 : -1);
            return true;
        }
        return super.mouseScrolled(mx, my, sxd, syd);
    }

    /** With the typing line: the first letter typed starts it (numbers pick replies until there's something typed). */
    @Override
    public boolean charTyped(char c, int mods) {
        if (edit != null && !typing() && (!edit.getValue().isEmpty() || !(Character.isDigit(c) || Character.isWhitespace(c)))) {
            setFocused(edit);
        }
        return super.charTyped(c, mods);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (typing()) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                edit.setValue(""); // clears and leaves the line; a second Escape walks off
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
        boolean typed = edit != null && !edit.getValue().isEmpty();
        if (amountRow >= 0 && (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT)) {
            step(key == GLFW.GLFW_KEY_RIGHT ? 1 : -1);
            return true;
        }
        if (typed) {
            // words already on the line: keys go there (charTyped focuses it)
        } else if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_9 && key - GLFW.GLFW_KEY_1 < n) {
            pick(key - GLFW.GLFW_KEY_1);
            return true;
        }
        else if (key >= GLFW.GLFW_KEY_KP_1 && key <= GLFW.GLFW_KEY_KP_9 && key - GLFW.GLFW_KEY_KP_1 < n) {
            pick(key - GLFW.GLFW_KEY_KP_1);
            return true;
        }
        if ((key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_UP
                || edit == null && (key == GLFW.GLFW_KEY_S || key == GLFW.GLFW_KEY_W)) && n > 0) { // W/S type, with the line
            int step = key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_S ? 1 : -1;
            int s = selected;
            for (int tries = 0; tries < n; tries++) {
                s = Math.floorMod((s < 0 && step < 0 ? 0 : s) + step, n);
                if (tips.get(s).isEmpty()) {
                    break;
                }
            }
            selected = s;
            mousePicked = false;
            return true;
        }
        if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER || key == GLFW.GLFW_KEY_SPACE && !typed) && selected >= 0) {
            pick(selected);
            return true;
        }
        if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && edit != null) {
            setFocused(edit); // nothing picked: Enter starts the line
            return true;
        }
        return super.keyPressed(key, scan, mods); // Escape: walk off
    }

    private void pick(int i) {
        if (waiting || i < 0 || i >= ids.size() || !tips.get(i).isEmpty() || Util.getMillis() - pageAt < REPLY_DELAY) {
            return;
        }
        if (ids.get(i).equals("vint:argue") && edit != null) {
            setFocused(edit); // the argument is made on the line
            return;
        }
        if (ids.get(i).equals("riddle") && edit != null) {
            setFocused(edit); // asked for on the line, then answered there
            edit.setValue(pick("Tell me a riddle!", "Do you know any riddles?", "Can you give me a riddle?"));
            send();
            return;
        }
        waiting = true;
        selected = i;
        String id = ids.get(i).startsWith("giftn:") ? "giftn:" + amount : ids.get(i);
        Net.answer(new Net.Chosen("talk", id, "", false));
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
