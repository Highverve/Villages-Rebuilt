package io.github.highverve.villagesrebuilt.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * The little UI library's wire. Two kinds of screen the server can open on a player's game:
 * <ul>
 * <li>{@link Ask}: pick one of a few options (maybe with a line of text and a checkbox) → {@link VillagesRebuiltChoiceScreen}. The
 * answer (empty choice = cancelled) comes back once, and the screen closes.</li>
 * <li>{@link Board}: a panel with tabs (pages) of rows, each row maybe with a button, and buttons along the bottom →
 * {@link VillagesRebuiltLedgerScreen}. Every button press comes back as an action; the board stays open.</li>
 * </ul>
 * Both answer as a {@link Chosen} to whatever handler registered for the screen's key with {@link #on}.
 */
public final class Net {
    private Net() {
    }

    /** What to do with a player's answer or action. {@code choice} is empty when they cancelled. */
    public interface Handler {
        void chosen(ServerPlayer player, String choice, String text, boolean toggled);
    }

    private static final Map<String, Handler> HANDLERS = new HashMap<>();

    public static void on(String key, Handler h) {
        HANDLERS.put(key, h);
    }

    /**
     * One option: what comes back ({@code id}), its button text, a line or two shown when it's selected, and item
     * ids to show as icons on its button (may be empty).
     */
    public record Option(String id, String label, String detail, List<String> icons, Blueprint plan) {
        public Option(String id, String label, String detail, List<String> icons) {
            this(id, label, detail, icons, null);
        }

        public Option(String id, String label, String detail) {
            this(id, label, detail, List.of());
        }
    }

    /**
     * A building drawn flat, three ways: from the front, from the side and from above. Each cell is
     * {@code (shade << 16) | (block + 1)}, 0 = empty; {@code block} indexes {@code blocks} (ids) and
     * {@code colors} (RGB); shade 0-255 darkens cells further back.
     */
    public record Blueprint(List<String> blocks, List<Integer> colors, int fw, int fh, int[] front, int sw, int sh,
            int[] side, int tw, int th, int[] top) {
    }

    private static void writePlan(FriendlyByteBuf b, Blueprint p) {
        b.writeBoolean(p != null);
        if (p == null) {
            return;
        }
        writeList(b, p.blocks());
        b.writeVarInt(p.colors().size());
        for (int c : p.colors()) {
            b.writeInt(c);
        }
        b.writeVarInt(p.fw());
        b.writeVarInt(p.fh());
        b.writeVarIntArray(p.front());
        b.writeVarInt(p.sw());
        b.writeVarInt(p.sh());
        b.writeVarIntArray(p.side());
        b.writeVarInt(p.tw());
        b.writeVarInt(p.th());
        b.writeVarIntArray(p.top());
    }

    private static Blueprint readPlan(FriendlyByteBuf b) {
        if (!b.readBoolean()) {
            return null;
        }
        List<String> blocks = readList(b);
        int n = b.readVarInt();
        List<Integer> colors = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            colors.add(b.readInt());
        }
        int fw = b.readVarInt(), fh = b.readVarInt();
        int[] front = b.readVarIntArray();
        int sw = b.readVarInt(), sh = b.readVarInt();
        int[] side = b.readVarIntArray();
        int tw = b.readVarInt(), th = b.readVarInt();
        return new Blueprint(blocks, colors, fw, fh, front, sw, sh, side, tw, th, b.readVarIntArray());
    }

    /**
     * A question for the player. {@code textLabel} empty = no text field; {@code toggleLabel} empty = no checkbox.
     * {@code selected} = the option picked to begin with (may be empty).
     */
    public record Ask(String key, String title, String subtitle, String textLabel, String text, List<Option> options,
            String selected, String toggleLabel, boolean toggle) implements CustomPacketPayload {
        public static final Type<Ask> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("villages_rebuilt", "ask"));
        public static final StreamCodec<FriendlyByteBuf, Ask> CODEC = StreamCodec.of(Net::writeAsk, Net::readAsk);

        public Ask(String key, String title, String subtitle, String textLabel, String text, List<Option> options,
                String selected) {
            this(key, title, subtitle, textLabel, text, options, selected, "", false);
        }

        @Override
        public Type<Ask> type() {
            return TYPE;
        }
    }

    /**
     * A line on a board page: text, a dimmer line under it, icons on the right, a button (empty = none) sending
     * action, small badges right after the text (item ids, each with its own tooltip in {@code tips}), and an
     * inspect action (empty = no inspect button).
     */
    public record Row(String text, String sub, List<String> icons, String button, String action, List<String> badges,
            List<String> tips, String inspect, String view, String adjust) {
        public Row(String text, String sub, List<String> icons, String button, String action, List<String> badges,
                List<String> tips, String inspect, String view) {
            this(text, sub, icons, button, action, badges, tips, inspect, view, "");
        }

        public Row(String text, String sub, List<String> icons, String button, String action, List<String> badges,
                List<String> tips, String inspect) {
            this(text, sub, icons, button, action, badges, tips, inspect, "");
        }

        /** This row with small - and + buttons (left of the camera button) sending {@code action + ":-"} / {@code ":+"}. */
        public Row withAdjust(String action) {
            return new Row(text, sub, icons, button, action(), badges, tips, inspect, view, action);
        }

        public Row(String text, String sub, List<String> icons, String button, String action) {
            this(text, sub, icons, button, action, List.of(), List.of(), "");
        }

        /** This row with a camera button (left of the inspect button): a view of the building (see {@link #view}). */
        public Row withView(String action) {
            return new Row(text, sub, icons, button, action(), badges, tips, inspect, action, adjust);
        }

        public Row(String text, String sub) {
            this(text, sub, List.of(), "", "");
        }
    }

    /**
     * A board page: its rows, the buttons along the bottom while it's open (text = label), and whether it has a
     * search bar filtering its rows.
     */
    public record Page(String name, List<Row> rows, List<Row> buttons, boolean search, Blueprint plan, List<Integer> links,
            String icon, int fixed, int back, String corner, String view, String tools) {
        public Page(String name, List<Row> rows, List<Row> buttons, boolean search, Blueprint plan, List<Integer> links,
                String icon, int fixed, int back, String corner, String view) {
            this(name, rows, buttons, search, plan, links, icon, fixed, back, corner, view, "");
        }

        /** This page with a command block button right of the camera button (creative testing tools). */
        public Page withTools(String action) {
            return new Page(name, rows, buttons, search, plan, links, icon, fixed, back, corner, view, action);
        }

        public Page(String name, List<Row> rows, List<Row> buttons, boolean search, Blueprint plan, List<Integer> links,
                String icon, int fixed, int back, String corner) {
            this(name, rows, buttons, search, plan, links, icon, fixed, back, corner, "");
        }

        public Page(String name, List<Row> rows, List<Row> buttons, boolean search, Blueprint plan, List<Integer> links,
                String icon, int fixed, int back) {
            this(name, rows, buttons, search, plan, links, icon, fixed, back, "");
        }

        /** This page with a camera button by its top-left corner ("cam:..."; a tour, or the village from above). */
        public Page withView(String action) {
            return new Page(name, rows, buttons, search, plan, links, icon, fixed, back, corner, action, tools);
        }

        /** This page with a spyglass button in its top-left corner doing that action (a page's details, say). */
        public Page withCorner(String action) {
            return new Page(name, rows, buttons, search, plan, links, icon, fixed, back, action, view, tools);
        }

        public Page(String name, List<Row> rows, List<Row> buttons, boolean search, Blueprint plan, List<Integer> links,
                String icon) {
            this(name, rows, buttons, search, plan, links, icon, 0, -1);
        }

        public Page(String name, List<Row> rows, List<Row> buttons, boolean search, Blueprint plan, List<Integer> links) {
            this(name, rows, buttons, search, plan, links, "");
        }

        /** This page with its first n rows always shown (above the search and the pages of the rest). */
        public Page withFixed(int n) {
            return new Page(name, rows, buttons, search, plan, links, icon, n, back, corner, view, tools);
        }

        /** This page's back button going to this page (by index), not the one whose grid leads here. */
        public Page withBack(int to) {
            return new Page(name, rows, buttons, search, plan, links, icon, fixed, to, corner, view, tools);
        }

        public Page(String name, List<Row> rows, List<Row> buttons, boolean search, Blueprint plan) {
            this(name, rows, buttons, search, plan, List.of());
        }

        /** This page with an item icon (shown on its button in the grid). */
        public Page withIcon(String item) {
            return new Page(name, rows, buttons, search, plan, links, item, fixed, back, corner, view, tools);
        }

        public Page(String name, List<Row> rows, List<Row> buttons, boolean search) {
            this(name, rows, buttons, search, null);
        }

        /** This page with a grid of buttons to these pages (by index); they get a back button to here. */
        public Page withLinks(Integer... to) {
            return new Page(name, rows, buttons, search, plan, List.of(to), icon, fixed, back, corner, view, tools);
        }

        public Page(String name, List<Row> rows, List<Row> buttons) {
            this(name, rows, buttons, false);
        }
    }

    /**
     * A board: a title, a line under it, pages, and which page to open on. With more than one page, the first is
     * the home page, with a grid of buttons to the others (each has a back button). A {@code child} board opens on
     * top of the board that's open, and its back button returns there.
     */
    public record Board(String key, String title, String subtitle, List<Page> pages, int page, boolean child)
            implements CustomPacketPayload {
        public static final Type<Board> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("villages_rebuilt", "board"));
        public static final StreamCodec<FriendlyByteBuf, Board> CODEC = StreamCodec.of(Net::writeBoard, Net::readBoard);

        public Board(String key, String title, String subtitle, List<Page> pages, int page) {
            this(key, title, subtitle, pages, page, false);
        }

        @Override
        public Type<Board> type() {
            return TYPE;
        }
    }

    /** The answer, or a board action. */
    /** The palisade profile editor: title, the profile to show first, then each profile (name, bottom..top, window), and the defaults. */
    public record Profiles(String title, int selected, List<String> data, List<String> defaults, List<String> free,
            List<String> stock) implements CustomPacketPayload {
        public static final Type<Profiles> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("villages_rebuilt", "profiles"));
        public static final StreamCodec<FriendlyByteBuf, Profiles> CODEC = StreamCodec.of((b, d) -> {
            b.writeUtf(d.title());
            b.writeVarInt(d.selected());
            b.writeVarInt(d.data().size());
            for (String s : d.data()) {
                b.writeUtf(s);
            }
            for (List<String> l : List.of(d.defaults(), d.free(), d.stock())) {
                b.writeVarInt(l.size());
                for (String s : l) {
                    b.writeUtf(s);
                }
            }
        }, b -> {
            String title = b.readUtf();
            int sel = b.readVarInt();
            List<List<String>> ls = new ArrayList<>();
            for (int k = 0; k < 4; k++) {
                List<String> l = new ArrayList<>();
                for (int i = b.readVarInt(); i > 0; i--) {
                    l.add(b.readUtf());
                }
                ls.add(l);
            }
            return new Profiles(title, sel, ls.get(0), ls.get(1), ls.get(2), ls.get(3));
        });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client only: sneak + scroll turns the Palisade Tool's profile. */
    public static void clientSetup() {
        ClientUi.registerClient();
    }

    /** Client only, mod bus: the Talk key (unbound to start with). */
    public static void keys(net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent e) {
        e.register(VillagesRebuiltDialogueScreen.KEY);
    }

    /** Client only, on client setup: the Palisade Tool's icon follows its profile. */
    public static void clientItems() {
        ClientUi.itemProperties();
    }

    /** Blocks to outline for the player (BlockPos.asLong) and each one's colour; empty clears them. */
    public record Outline(List<Long> pos, List<Integer> col) implements CustomPacketPayload {
        public static final Type<Outline> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("villages_rebuilt", "outline"));
        public static final StreamCodec<FriendlyByteBuf, Outline> CODEC = StreamCodec.of((b, d) -> {
            b.writeVarInt(d.pos().size());
            for (int i = 0; i < d.pos().size(); i++) {
                b.writeLong(d.pos().get(i));
                b.writeInt(d.col().get(i));
            }
        }, b -> {
            int n = Math.min(4096, b.readVarInt());
            List<Long> pos = new ArrayList<>();
            List<Integer> col = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                pos.add(b.readLong());
                col.add(b.readInt());
            }
            return new Outline(pos, col);
        });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static void outline(ServerPlayer p, Outline o) {
        PacketDistributor.sendToPlayer(p, o);
    }

    /** A row drawn as a line across the board (with an optional label in it). */
    public static final String DIVIDER = "\u0000divider";
    /** A row drawn as its icon and its sub line, centred, on no strip. */
    public static final String CENTER = "\u0000center";
    /** An icon entry drawn as a short bit of text instead of an item (the rest of the string). */
    public static final String TAG = "\u0000tag:";
    /** A button's action that leaves it disabled, with the rest of the string as its tooltip (why it's disabled). */
    public static final String TIP = "\u0000tip:";
    /** An icon entry: "+N", with the N item ids (comma-separated) listed by name when pointed at. */
    public static final String MORE = "\u0000more:";
    /** A notice shown as a title on screen instead: the title, a line break, and the subtitle. */
    public static final String TITLE = "\u0000title:";

    /** A camera view of the blocks of a job (a palisade, a path): round their bounds, each block outlined. */
    public static String view(List<int[]> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return "";
        }
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        for (int[] b : blocks) {
            x0 = Math.min(x0, b[0]);
            y0 = Math.min(y0, b[1]);
            z0 = Math.min(z0, b[2]);
            x1 = Math.max(x1, b[0]);
            y1 = Math.max(y1, b[1]);
            z1 = Math.max(z1, b[2]);
        }
        StringBuilder sb = new StringBuilder(view(x0, y0, z0, x1, y1, z1)).append('#');
        int n = 0;
        for (int[] b : blocks) {
            if (n >= 1200) {
                break;
            }
            sb.append(n++ == 0 ? "" : ";").append(b[0]).append(',').append(b[1]).append(',').append(b[2]);
        }
        return sb.toString();
    }

    /** A camera view of a building (its bounds). */
    public static String view(int x0, int y0, int z0, int x1, int y1, int z1) {
        return "cam:o:" + x0 + "," + y0 + "," + z0 + "," + x1 + "," + y1 + "," + z1;
    }

    public static Row divider(String label) {
        return new Row(DIVIDER, label);
    }

    public static void edit(ServerPlayer p, Profiles d) {
        PacketDistributor.sendToPlayer(p, d);
    }

    /** A message for the player: shown on the board when one is open (it hides the chat), else over the hotbar. */
    public record Notice(String text, int color) implements CustomPacketPayload {
        public static final Type<Notice> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("villages_rebuilt", "notice"));
        public static final StreamCodec<FriendlyByteBuf, Notice> CODEC = StreamCodec.of(
                (b, n) -> {
                    b.writeUtf(n.text());
                    b.writeInt(n.color());
                },
                b -> new Notice(b.readUtf(), b.readInt()));

        @Override
        public Type<Notice> type() {
            return TYPE;
        }
    }

    /** An omen's rain over a village (bell x, z and radius) for this many more ticks; an empty kind ends it. */
    public record OmenRain(String kind, int x, int z, int r, int ticks, int length) implements CustomPacketPayload {
        public static final Type<OmenRain> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("villages_rebuilt", "omen_rain"));
        public static final StreamCodec<FriendlyByteBuf, OmenRain> CODEC = StreamCodec.of(
                (b, o) -> {
                    b.writeUtf(o.kind());
                    b.writeInt(o.x());
                    b.writeInt(o.z());
                    b.writeInt(o.r());
                    b.writeInt(o.ticks());
                    b.writeInt(o.length());
                },
                b -> new OmenRain(b.readUtf(), b.readInt(), b.readInt(), b.readInt(), b.readInt(), b.readInt()));

        @Override
        public Type<OmenRain> type() {
            return TYPE;
        }
    }

    public static void omenRain(ServerPlayer p, String kind, int x, int z, int r, int ticks, int length) {
        PacketDistributor.sendToPlayer(p, new OmenRain(kind, x, z, r, ticks, length));
    }

    public static void notice(ServerPlayer p, String text, int color) {
        PacketDistributor.sendToPlayer(p, new Notice(text, color));
    }

    /** A line spoken by a mob: shown in a bubble over its head when Action Text is installed (chat has it either way). */
    public record Say(int entity, String text) implements CustomPacketPayload {
        public static final Type<Say> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("villages_rebuilt", "say"));
        public static final StreamCodec<FriendlyByteBuf, Say> CODEC = StreamCodec.of(
                (b, s) -> {
                    b.writeVarInt(s.entity());
                    b.writeUtf(s.text());
                },
                b -> new Say(b.readVarInt(), b.readUtf()));

        @Override
        public Type<Say> type() {
            return TYPE;
        }
    }

    public static void say(ServerPlayer p, net.minecraft.world.entity.Entity who, String text) {
        PacketDistributor.sendToPlayer(p, new Say(who.getId(), text));
    }

    /**
     * A talk with a mob: their line and the replies (id, label, and why it can't be picked; empty when it can). No line
     * and no replies ends the talk (closes the screen).
     */
    public record Talk(int entity, String name, String line, List<String> ids, List<String> labels, List<String> tips,
            List<String> icons, int regard) implements CustomPacketPayload {
        public static final Type<Talk> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("villages_rebuilt", "talk"));
        public static final StreamCodec<FriendlyByteBuf, Talk> CODEC = StreamCodec.of(
                (b, t) -> {
                    b.writeVarInt(t.entity());
                    b.writeUtf(t.name());
                    b.writeUtf(t.line());
                    writeList(b, t.ids());
                    writeList(b, t.labels());
                    writeList(b, t.tips());
                    writeList(b, t.icons());
                    b.writeVarInt(t.regard());
                },
                b -> new Talk(b.readVarInt(), b.readUtf(), b.readUtf(), readList(b), readList(b), readList(b), readList(b), b.readVarInt()));

        boolean ends() {
            return line.isEmpty() && ids.isEmpty();
        }

        @Override
        public Type<Talk> type() {
            return TYPE;
        }
    }

    /**
     * Shows the talk: the mob's line, replies as {id, label, tip, icon}, and how they regard the player. A label's "{}"
     * is where its icon goes ("item_id" or "item_id*count"); the icon may be left out.
     */
    public static void talk(ServerPlayer p, net.minecraft.world.entity.Entity who, String line, List<String[]> replies,
            int regard) {
        List<String> ids = new java.util.ArrayList<>(), labels = new java.util.ArrayList<>(), tips = new java.util.ArrayList<>(),
                icons = new java.util.ArrayList<>();
        for (String[] r : replies) {
            ids.add(r[0]);
            labels.add(r[1]);
            tips.add(r[2]);
            icons.add(r.length > 3 ? r[3] : "");
        }
        PacketDistributor.sendToPlayer(p, new Talk(who.getId(), who.getName().getString(), line, ids, labels, tips, icons, regard));
    }

    /** Closes the player's talk screen. */
    public static void talkEnd(ServerPlayer p) {
        PacketDistributor.sendToPlayer(p, new Talk(-1, "", "", List.of(), List.of(), List.of(), List.of(), 0));
    }

    public record Chosen(String key, String choice, String text, boolean toggled) implements CustomPacketPayload {
        public static final Type<Chosen> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("villages_rebuilt", "chosen"));
        public static final StreamCodec<FriendlyByteBuf, Chosen> CODEC = StreamCodec.of(
                (b, c) -> {
                    b.writeUtf(c.key());
                    b.writeUtf(c.choice());
                    b.writeUtf(c.text());
                    b.writeBoolean(c.toggled());
                },
                b -> new Chosen(b.readUtf(), b.readUtf(), b.readUtf(), b.readBoolean()));

        @Override
        public Type<Chosen> type() {
            return TYPE;
        }
    }

    private static void writeList(FriendlyByteBuf b, List<String> l) {
        b.writeVarInt(l.size());
        for (String s : l) {
            b.writeUtf(s);
        }
    }

    private static List<String> readList(FriendlyByteBuf b) {
        int n = b.readVarInt();
        List<String> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(b.readUtf());
        }
        return out;
    }

    private static void writeAsk(FriendlyByteBuf b, Ask a) {
        b.writeUtf(a.key());
        b.writeUtf(a.title());
        b.writeUtf(a.subtitle());
        b.writeUtf(a.textLabel());
        b.writeUtf(a.text());
        b.writeVarInt(a.options().size());
        for (Option o : a.options()) {
            b.writeUtf(o.id());
            b.writeUtf(o.label());
            b.writeUtf(o.detail());
            writeList(b, o.icons());
            writePlan(b, o.plan());
        }
        b.writeUtf(a.selected());
        b.writeUtf(a.toggleLabel());
        b.writeBoolean(a.toggle());
    }

    private static Ask readAsk(FriendlyByteBuf b) {
        String key = b.readUtf(), title = b.readUtf(), sub = b.readUtf(), label = b.readUtf(), text = b.readUtf();
        int n = b.readVarInt();
        List<Option> opts = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String id = b.readUtf(), olabel = b.readUtf(), detail = b.readUtf();
            List<String> icons = readList(b);
            opts.add(new Option(id, olabel, detail, icons, readPlan(b)));
        }
        return new Ask(key, title, sub, label, text, opts, b.readUtf(), b.readUtf(), b.readBoolean());
    }

    private static void writeRows(FriendlyByteBuf b, List<Row> rows) {
        b.writeVarInt(rows.size());
        for (Row r : rows) {
            b.writeUtf(r.text());
            b.writeUtf(r.sub());
            writeList(b, r.icons());
            b.writeUtf(r.button());
            b.writeUtf(r.action());
            writeList(b, r.badges());
            writeList(b, r.tips());
            b.writeUtf(r.inspect());
            b.writeUtf(r.view());
            b.writeUtf(r.adjust());
        }
    }

    private static List<Row> readRows(FriendlyByteBuf b) {
        int n = b.readVarInt();
        List<Row> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String text = io.github.highverve.villagesrebuilt.Msg.local(b.readUtf()),
                    sub = io.github.highverve.villagesrebuilt.Msg.local(b.readUtf());
            List<String> icons = readList(b);
            String button = b.readUtf(), action = b.readUtf();
            List<String> badges = readList(b), tips = readList(b);
            String inspect = b.readUtf();
            String view = b.readUtf();
            out.add(new Row(text, sub, icons, button, action, badges, tips, inspect, view, b.readUtf()));
        }
        return out;
    }

    private static void writeBoard(FriendlyByteBuf b, Board d) {
        b.writeUtf(d.key());
        b.writeUtf(d.title());
        b.writeUtf(d.subtitle());
        b.writeVarInt(d.pages().size());
        for (Page p : d.pages()) {
            b.writeUtf(p.name());
            writeRows(b, p.rows());
            writeRows(b, p.buttons());
            b.writeBoolean(p.search());
            writePlan(b, p.plan());
            b.writeVarInt(p.links().size());
            for (int l : p.links()) {
                b.writeVarInt(l);
            }
            b.writeUtf(p.icon());
            b.writeVarInt(p.fixed());
            b.writeVarInt(p.back() + 1);
            b.writeUtf(p.corner());
            b.writeUtf(p.view());
            b.writeUtf(p.tools());
        }
        b.writeVarInt(d.page());
        b.writeBoolean(d.child());
    }

    private static Board readBoard(FriendlyByteBuf b) {
        String key = b.readUtf(), title = b.readUtf(), sub = b.readUtf();
        int n = b.readVarInt();
        List<Page> pages = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String name = b.readUtf();
            List<Row> rows = readRows(b), buttons = readRows(b);
            boolean search = b.readBoolean();
            Blueprint plan = readPlan(b);
            int nl = b.readVarInt();
            List<Integer> links = new ArrayList<>();
            for (int j = 0; j < nl; j++) {
                links.add(b.readVarInt());
            }
            String icon = b.readUtf();
            int fixed = b.readVarInt(), back = b.readVarInt() - 1;
            String corner = b.readUtf(), view = b.readUtf(), tools = b.readUtf();
            pages.add(new Page(name, rows, buttons, search, plan, links, icon, fixed, back, corner, view, tools));
        }
        return new Board(key, title, sub, pages, b.readVarInt(), b.readBoolean());
    }

    /** Mod bus: registers the messages. */
    public static void register(RegisterPayloadHandlersEvent e) {
        PayloadRegistrar r = e.registrar("14");
        r.playToClient(Outline.TYPE, Outline.CODEC, (d, ctx) -> ctx.enqueueWork(() -> ClientUi.outline(d)));
        r.playToClient(Profiles.TYPE, Profiles.CODEC, (d, ctx) -> ctx.enqueueWork(() -> ClientUi.open(d)));
        r.playToClient(Ask.TYPE, Ask.CODEC, (a, ctx) -> ctx.enqueueWork(() -> ClientUi.open(a)));
        r.playToClient(Board.TYPE, Board.CODEC, (d, ctx) -> ctx.enqueueWork(() -> ClientUi.open(d)));
        r.playToClient(Notice.TYPE, Notice.CODEC, (d, ctx) -> ctx.enqueueWork(() -> ClientUi.notice(d)));
        r.playToClient(OmenRain.TYPE, OmenRain.CODEC, (d, ctx) -> ctx.enqueueWork(() -> OmenRainClient.receive(d)));
        r.playToClient(Say.TYPE, Say.CODEC, (d, ctx) -> ctx.enqueueWork(() -> ClientUi.say(d)));
        r.playToClient(Talk.TYPE, Talk.CODEC, (d, ctx) -> ctx.enqueueWork(() -> VillagesRebuiltDialogueScreen.show(d)));
        r.playToServer(Chosen.TYPE, Chosen.CODEC, (c, ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer sp) {
                Handler h = HANDLERS.get(c.key());
                if (h != null) {
                    h.chosen(sp, c.choice(), c.text(), c.toggled());
                }
            }
        }));
    }

    public static void ask(ServerPlayer p, Ask a) {
        PacketDistributor.sendToPlayer(p, a);
    }

    public static void show(ServerPlayer p, Board b) {
        PacketDistributor.sendToPlayer(p, b);
    }

    /** Client side: send the answer. */
    static void answer(Chosen c) {
        PacketDistributor.sendToServer(c);
    }
}
