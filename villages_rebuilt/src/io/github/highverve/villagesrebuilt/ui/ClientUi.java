package io.github.highverve.villagesrebuilt.ui;

import net.minecraft.client.Minecraft;

/** Client only: opens screens the server asked for. Only touched from inside client packet handling. */
public final class ClientUi {
    private ClientUi() {
    }

    static void open(Net.Ask ask) {
        Minecraft.getInstance().setScreen(new VillagesRebuiltChoiceScreen(ask));
    }

    /** villages_rebuilt:profile = 0, 0.5 or 1 for the Palisade Tool's profile 1, 2 or 3 (its model picks the icon). */
    static void itemProperties() {
        net.minecraft.client.renderer.item.ItemProperties.register(io.github.highverve.villagesrebuilt.ModItems.PALISADE_TOOL.get(),
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("villages_rebuilt", "profile"),
                (stack, level, entity, seed) -> {
                    var cd = stack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
                    return cd == null ? 0f : Math.floorMod(cd.copyTag().getInt("pf"), 6) * 0.2f;
                });
    }

    static void registerClient() {
        CameraView.register();
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                net.neoforged.neoforge.client.event.InputEvent.MouseScrollingEvent.class, ClientUi::onScroll);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                net.neoforged.neoforge.client.event.RenderLevelStageEvent.class, ClientUi::onRender);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                net.neoforged.neoforge.client.event.RenderGuiEvent.Post.class, ClientUi::drawNotice);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                net.neoforged.neoforge.client.event.RenderLevelStageEvent.class, VillagesRebuiltDialogueScreen::onRenderLevel);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                net.neoforged.neoforge.client.event.ClientTickEvent.Post.class, e -> VillagesRebuiltDialogueScreen.onClientTick());
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                net.neoforged.neoforge.client.event.ClientTickEvent.Post.class, e -> OmenRainClient.tick());
    }

    // ---------------------------------------------------------------- notices over the hotbar

    private static String hudText = "";
    private static int hudColor = 0xFFFFFF;
    private static long hudAt, hudUntil;

    /** How long a notice stays up: four seconds, and longer the more there is to read (up to 15). */
    static long readTime(String text) {
        return Math.min(15000, 4000 + io.github.highverve.villagesrebuilt.Msg.plain(text).length() * 45L);
    }

    /** A notice's lines: its own line breaks, then wrapped to {@code width}. */
    static java.util.List<net.minecraft.util.FormattedCharSequence> lines(net.minecraft.client.gui.Font font, String text,
            int color, int width) {
        java.util.List<net.minecraft.util.FormattedCharSequence> out = new java.util.ArrayList<>();
        for (String part : text.split("\n")) {
            out.addAll(font.split(io.github.highverve.villagesrebuilt.Msg.of(part.trim(), color), width));
        }
        return out;
    }

    /** Over the hotbar: wrapped onto as many lines as it needs, there long enough to read, then fading. */
    private static void drawNotice(net.neoforged.neoforge.client.event.RenderGuiEvent.Post e) {
        long now = net.minecraft.Util.getMillis(), left = hudUntil - now;
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (left <= 0 || hudText.isEmpty() || mc.options.hideGui) {
            return;
        }
        var g = e.getGuiGraphics();
        var font = mc.font;
        int sw = g.guiWidth(), sh = g.guiHeight();
        var ls = lines(font, hudText, hudColor, Math.min(340, sw - 40));
        int alpha = (int) Math.min(255, left * 255 / 800); // the last 0.8 s fades out
        if (alpha < 8) {
            return;
        }
        int w = 0;
        for (var l : ls) {
            w = Math.max(w, font.width(l));
        }
        int bottom = sh - (mc.gameMode != null && !mc.gameMode.canHurtPlayer() ? 52 : 64); // clear of the hearts and armour
        int top = bottom - ls.size() * 10;
        g.fill(sw / 2 - w / 2 - 4, top - 3, sw / 2 + w / 2 + 4, bottom + 1, (alpha * 90 / 255) << 24);
        for (int i = 0; i < ls.size(); i++) {
            g.drawCenteredString(font, ls.get(i), sw / 2, top + i * 10, (hudColor & 0xFFFFFF) | (alpha << 24));
        }
    }

    // ---------------------------------------------------------------- outlines on marked blocks

    private static long[] boxes = new long[0];
    private static int[] colours = new int[0];
    private static long boxesAt;

    /** Action Text's say(Mob, String), looked up once; null when Action Text isn't installed. */
    private static java.lang.reflect.Method actionSay;
    /** Action Text (if it's in, and new enough): no canned lines over whoever the talk box is open with. */
    public static void quietTalkers() {
        try {
            Class.forName("io.github.highverve.actiontext.ActionTextApi")
                    .getMethod("setQuiet", java.util.function.Predicate.class)
                    .invoke(null, (java.util.function.Predicate<net.minecraft.world.entity.Mob>)
                            io.github.highverve.villagesrebuilt.VillagesRebuiltApi::inTalkBox);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            // Action Text missing or older: nothing to quiet
        }
    }

    private static boolean actionLooked;

    /** A mob's spoken line, put in a bubble over its head by Action Text (when it's installed and switched on). */
    static void say(Net.Say s) {
        var mc = Minecraft.getInstance();
        if (mc.level == null || !(mc.level.getEntity(s.entity()) instanceof net.minecraft.world.entity.Mob mob)) {
            return;
        }
        boolean talk = s.text().startsWith("~"); // a talk's parting line: nowhere else to read it without Action Text
        String said = VillagesRebuiltDialogueScreen.voiced(mob, s.text());
        if (!actionLooked) {
            actionLooked = true;
            try {
                actionSay = Class.forName("io.github.highverve.actiontext.ActionTextApi")
                        .getMethod("say", net.minecraft.world.entity.Mob.class, String.class);
            } catch (ReflectiveOperationException | LinkageError e) {
                actionSay = null;
            }
        }
        if (actionSay != null) {
            try {
                actionSay.invoke(null, mob, io.github.highverve.villagesrebuilt.Msg.local(said));
                return;
            } catch (ReflectiveOperationException | RuntimeException e) {
                actionSay = null;
            }
        }
        if (talk) {
            notice(new Net.Notice(mob.getName().getString() + ": " + said, 0xF0F0F0));
        }
    }

    static void notice(Net.Notice n) {
        if (n.text().startsWith(Net.TITLE)) {
            String[] t = n.text().substring(Net.TITLE.length()).split("\n", 2);
            TitleCompat.show(t[0], t.length > 1 ? t[1] : "");
            return;
        }
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.screen instanceof VillagesRebuiltLedgerScreen) {
            VillagesRebuiltLedgerScreen.notice(n.text(), n.color());
        } else {
            hudText = n.text();
            hudColor = n.color();
            hudAt = net.minecraft.Util.getMillis();
            hudUntil = hudAt + readTime(n.text());
        }
    }

    static void outline(Net.Outline o) {
        long[] b = new long[o.pos().size()];
        int[] c = new int[b.length];
        for (int i = 0; i < b.length; i++) {
            b[i] = o.pos().get(i);
            c[i] = o.col().get(i);
        }
        boxes = b;
        colours = c;
        boxesAt = System.currentTimeMillis();
    }

    /** Blocks outlined while a camera view shows them (a palisade's or a path's). */
    private static long[] marks = new long[0];

    static void highlight(long[] p) {
        marks = p;
    }

    private static void onRender(net.neoforged.neoforge.client.event.RenderLevelStageEvent e) {
        if (e.getStage() != net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }
        if (boxes.length > 0 && System.currentTimeMillis() - boxesAt > 2000) {
            boxes = new long[0]; // the server stopped sending (tool put away, or gone)
        }
        long[] shown = marks.length > 0 && CameraView.isActive() ? marks : new long[0];
        if (boxes.length == 0 && shown.length == 0) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        var cam = e.getCamera().getPosition();
        var ps = e.getPoseStack();
        ps.pushPose();
        ps.translate(-cam.x, -cam.y, -cam.z);
        var buf = mc.renderBuffers().bufferSource();
        var vc = buf.getBuffer(net.minecraft.client.renderer.RenderType.lines());
        for (int i = 0; i < boxes.length; i++) {
            int x = net.minecraft.core.BlockPos.getX(boxes[i]), y = net.minecraft.core.BlockPos.getY(boxes[i]),
                    z = net.minecraft.core.BlockPos.getZ(boxes[i]);
            int c = colours[i];
            net.minecraft.client.renderer.LevelRenderer.renderLineBox(ps, vc, x - 0.005, y - 0.005, z - 0.005,
                    x + 1.005, y + 1.005, z + 1.005, (c >> 16 & 255) / 255f, (c >> 8 & 255) / 255f, (c & 255) / 255f, 0.9f);
        }
        for (long m : shown) {
            int x = net.minecraft.core.BlockPos.getX(m), y = net.minecraft.core.BlockPos.getY(m), z = net.minecraft.core.BlockPos.getZ(m);
            net.minecraft.client.renderer.LevelRenderer.renderLineBox(ps, vc, x - 0.01, y - 0.01, z - 0.01,
                    x + 1.01, y + 1.01, z + 1.01, 1f, 0.82f, 0.29f, 1f);
        }
        ps.popPose();
        buf.endBatch(net.minecraft.client.renderer.RenderType.lines());
    }

    /** Sneak + scroll with the Palisade Tool in hand: its next or previous profile (instead of the next hotbar slot). */
    private static void onScroll(net.neoforged.neoforge.client.event.InputEvent.MouseScrollingEvent e) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null || !mc.player.isShiftKeyDown() || e.getScrollDeltaY() == 0) {
            return;
        }
        var cd = mc.player.getMainHandItem().get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        if (cd == null) {
            return;
        }
        var t = cd.copyTag();
        String key = t.contains("village_life_palisade_tool") ? "palscroll" : t.contains("village_life_decon_tool")
                ? "decscroll" : t.contains("village_life_rally_tool") ? "rallyscroll"
                : t.contains("village_life_aux_builder") ? "auxscroll"
                : t.contains("village_life_stake") || t.contains("village_life_plan_stake") ? "stakescroll" : null;
        if (key == null) {
            return;
        }
        e.setCanceled(true);
        Net.answer(new Net.Chosen(key, e.getScrollDeltaY() > 0 ? "-1" : "1", "", false));
    }

    static void open(Net.Profiles p) {
        Minecraft mc = Minecraft.getInstance();
        mc.setScreen(new VillagesRebuiltProfileScreen(p, mc.screen));
    }

    static void open(Net.Board board) {
        Minecraft mc = Minecraft.getInstance();
        VillagesRebuiltLedgerScreen parent = board.child() && mc.screen instanceof VillagesRebuiltLedgerScreen b ? b : null;
        VillagesRebuiltLedgerScreen next = new VillagesRebuiltLedgerScreen(board, parent);
        if (mc.screen instanceof VillagesRebuiltLedgerScreen old) {
            next.carry(old);
        }
        mc.setScreen(next);
    }
}
