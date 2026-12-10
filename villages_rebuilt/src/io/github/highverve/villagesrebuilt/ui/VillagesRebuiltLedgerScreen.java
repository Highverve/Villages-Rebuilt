package io.github.highverve.villagesrebuilt.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * A board. With several pages, the first is the home page: its rows, then a darker panel with a grid of buttons
 * (3 by 2) opening the other pages, each of which has a back button top-left. Rows sit on darker strips: text, a dim
 * line under it, small badges after the text, item icons and a button on the right (and an inspect button). A page
 * may have a search bar filtering its rows. Buttons go to the server as actions; the board stays open until its X.
 */
public class VillagesRebuiltLedgerScreen extends UiScreen {
    private static final int PAD = 10, ROW = 25, ICON = 17, ROW_BUTTON = 50, INSPECT = 20, COLS = 3, GRID_ROWS = 3,
            STRIP = 0x50000000, DARK = 0x60000000, SLOT = 0x45000000, PLAN_H = 84;
    private final Net.Board board;
    private final VillagesRebuiltLedgerScreen parent;
    private int page, scroll, rowsY, listY, perPage, gridY;
    private String search = "";
    private final List<Net.Row> shown = new ArrayList<>();
    /** The row the mouse is over (its description scrolls when it doesn't fit), and since when. */
    private Net.Row hovered;
    private long hoverSince;

    /** A row button: wide enough for its label with some room either side. */
    private int buttonW(Net.Row r) {
        return Math.max(ROW_BUTTON, font.width(r.button()) + 16);
    }

    public VillagesRebuiltLedgerScreen(Net.Board board, VillagesRebuiltLedgerScreen parent) {
        super(Component.literal(board.title()));
        this.board = board;
        this.parent = parent;
        this.page = Math.max(0, Math.min(board.pages().size() - 1, board.page()));
    }

    private int inner() {
        return panelW - PAD * 2;
    }

    private Net.Page cur() {
        return board.pages().get(page);
    }

    /** The first page is home, with buttons to the rest. */
    private boolean home() {
        return !board.child() && board.pages().size() > 1;
    }

    /** The pages this one has buttons to: its links, or (a home page with no links anywhere) all the others. */
    /** Rows of buttons in the home grid: as many as its links fill, up to three (six links: a 3x2 grid). */
    private int gridRows() {
        return Math.max(1, Math.min(GRID_ROWS, (grid().size() + COLS - 1) / COLS));
    }

    private List<Integer> grid() {
        if (!cur().links().isEmpty()) {
            return cur().links();
        }
        if (home() && page == 0 && board.pages().stream().allMatch(p -> p.links().isEmpty())) {
            List<Integer> all = new ArrayList<>();
            for (int i = 1; i < board.pages().size(); i++) {
                all.add(i);
            }
            return all;
        }
        return List.of();
    }

    /** A board sent again in place of this one: it keeps the search and the page of rows it was on. */
    void carry(VillagesRebuiltLedgerScreen old) {
        if (old.board.key().equals(board.key()) && old.page == page && old.board.child() == board.child()) {
            search = old.search;
            scroll = old.scroll;
        }
    }

    /** The page whose grid leads here (home if none), or the page it says to go back to. */
    private int up() {
        if (cur().back() >= 0 && cur().back() < board.pages().size()) {
            return cur().back();
        }
        for (int i = 0; i < board.pages().size(); i++) {
            if (board.pages().get(i).links().contains(page)) {
                return i;
            }
        }
        return 0;
    }

    /**
     * The line under the title: on a board of several pages (the Ledger), the page open, its first page keeping the
     * board's own line ("Hamlet Ledger"); a board of one page keeps its own.
     */
    private String subtitle() {
        if (board.pages().size() > 1 && page > 0 && cur().name() != null && !cur().name().isEmpty()) {
            return cur().name();
        }
        return board.subtitle();
    }

    private boolean onHome() {
        return !grid().isEmpty();
    }

    private int fixed() {
        return Math.max(0, Math.min(cur().fixed(), cur().rows().size()));
    }

    /** The rows below the fixed ones, as the search leaves them. */
    private List<Net.Row> filtered() {
        List<Net.Row> rows = cur().rows().subList(fixed(), cur().rows().size());
        if (!cur().search() || search.isBlank()) {
            return rows;
        }
        String q = search.trim().toLowerCase(Locale.ROOT);
        List<Net.Row> out = new ArrayList<>();
        for (Net.Row r : rows) {
            if (!Net.CENTER.equals(r.text()) && r.text().toLowerCase(Locale.ROOT).contains(q) || r.sub().toLowerCase(Locale.ROOT).contains(q)
                    || r.tips().stream().anyMatch(t -> t.toLowerCase(Locale.ROOT).contains(q))) {
                out.add(r);
            }
        }
        return out;
    }

    @Override
    protected void size() {
        panelW = Math.max(280, Math.min(360, width - 16));
        panelH = Math.max(180, Math.min(300, height - 8));
    }

    @Override
    protected void build() {
        shown.clear();
        if (board.pages().isEmpty()) {
            return;
        }
        // corner buttons
        button("×", panelW - 24, 4, 20, 20, this::onClose);
        if (home() && page > 0 || parent != null) {
            button("<", 4, 4, 20, 20, this::back);
        } else if (!cur().corner().isEmpty()) {
            button("", 4, 4, 20, 20, () -> act(cur().corner())); // a spyglass: the page's details
        }
        if (!cur().view().isEmpty()) {
            button("", 28, 4, 20, 20, () -> act(cur().view())); // an ender eye: a camera view
        }
        if (!cur().tools().isEmpty()) {
            button("", toolsX(), 4, 20, 20, () -> act(cur().tools())); // a command block: creative testing tools
        }
        int y0 = board.subtitle().isEmpty() ? 24 : 34;
        for (int i = 0; i < fixed(); i++) {
            Net.Row r = cur().rows().get(i);
            shown.add(r);
            rowWidgets(r, y0);
            y0 += ROW;
        }
        if (cur().search()) {
            EditBox box = textField(PAD, y0, inner(), search, 40);
            box.setHint(Component.literal("Search…").withColor(0xFF777777));
            box.setResponder(s -> {
                if (!s.equals(search)) {
                    search = s;
                    scroll = 0;
                    rebuildWidgets();
                }
            });
            setInitialFocus(box);
            y0 += 23;
        }
        rowsY = board.subtitle().isEmpty() ? 24 : 34;
        listY = y0;
        int bottom = cur().buttons().isEmpty() ? 8 : 30;
        int gridH = onHome() ? gridRows() * 20 + (gridRows() - 1) * 3 + 10 : 0;
        gridY = panelH - bottom - gridH;
        int rowsEnd = onHome() ? gridY - 6 : cur().plan() != null ? panelH - bottom - PLAN_H - 4 : panelH - bottom;
        List<Net.Row> rows = filtered();
        perPage = Math.max(1, (rowsEnd - listY) / ROW);
        if (rows.size() > perPage) {
            perPage = Math.max(1, (rowsEnd - listY - 22) / ROW);
        }
        int pages = Math.max(1, (rows.size() + perPage - 1) / perPage);
        scroll = Math.max(0, Math.min(scroll, pages - 1));
        int y = listY;
        for (int i = scroll * perPage; i < Math.min(rows.size(), (scroll + 1) * perPage); i++) {
            Net.Row r = rows.get(i);
            shown.add(r);
            rowWidgets(r, y);
            y += ROW;
        }
        if (pages > 1) {
            int py = listY + perPage * ROW + 1;
            button("<", PAD, py, 30, () -> {
                scroll--;
                rebuildWidgets();
            }).active = scroll > 0;
            button(">", PAD + inner() - 30, py, 30, () -> {
                scroll++;
                rebuildWidgets();
            }).active = scroll < pages - 1;
        }
        // the home page's grid of pages
        if (onHome()) {
            int cw = (inner() - 10 - (COLS - 1) * 3) / COLS;
            List<Integer> links = grid();
            for (int i = 0; i < COLS * gridRows() && i < links.size(); i++) {
                final int to = links.get(i);
                if (to < 0 || to >= board.pages().size()) {
                    continue;
                }
                addRenderableWidget(new IconButton(left + PAD + 5 + (i % COLS) * (cw + 3), top + gridY + 5 + (i / COLS) * 23,
                        cw, Component.literal(board.pages().get(to).name()), board.pages().get(to).icon(), () -> {
                            page = to;
                            scroll = 0;
                            search = "";
                            rebuildWidgets();
                        }));
            }
        }
        // the page's buttons along the bottom
        List<Net.Row> buttons = cur().buttons();
        if (!buttons.isEmpty()) {
            int bw = (inner() - (buttons.size() - 1) * 4) / buttons.size(), by = panelH - 26;
            for (int i = 0; i < buttons.size(); i++) {
                Net.Row b = buttons.get(i);
                disabledWhy(button(b.text(), PAD + i * (bw + 4), by, bw, () -> act(b.action())), b.action());
            }
        }
    }

    /** Width of a creative - or + button. */
    private static final int ADJ = 12;

    /** The testing button: right of the camera button (or where it would be). */
    private int toolsX() {
        return cur().view().isEmpty() ? 28 : 52;
    }

    /** A row's button (and inspect button) on the right. */
    private void rowWidgets(Net.Row r, int y) {
        int right = PAD + inner() - 2;
        if (!r.button().isEmpty()) {
            right -= buttonW(r);
            disabledWhy(button(r.button(), right, y + 2, buttonW(r), 19, () -> act(r.action())), r.action());
            right -= 2;
        }
        if (!r.view().isEmpty()) {
            right -= INSPECT;
            button("", right, y + 2, INSPECT, 19, () -> act(r.view()));
            right -= 2;
        }
        if (!r.adjust().isEmpty()) {
            right -= ADJ;
            button("+", right, y + 2, ADJ, 19, () -> act(r.adjust() + ":+"));
            right -= ADJ + 1;
            button("-", right, y + 2, ADJ, 19, () -> act(r.adjust() + ":-"));
            right -= 2;
        }
        if (!r.inspect().isEmpty()) {
            right -= INSPECT;
            button("", right, y + 2, INSPECT, 19, () -> act(r.inspect()));
        }
    }

    /** Off with no action; off with a reason (shown when pointed at) for a TIP action. */
    private static void disabledWhy(net.minecraft.client.gui.components.Button b, String action) {
        boolean tip = action.startsWith(Net.TIP);
        b.active = !action.isEmpty() && !tip;
        if (tip) {
            b.setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                    Component.literal(action.substring(Net.TIP.length()))));
        }
    }

    private void back() {
        if (home() && page > 0) {
            page = up();
            scroll = 0;
            search = "";
            rebuildWidgets();
        } else if (parent != null && minecraft != null) {
            minecraft.setScreen(parent);
        }
    }

    private void act(String action) {
        if (action.startsWith("cam:")) {
            CameraView.start(action.substring(4), this); // client side only
            return;
        }
        if (action.startsWith("goto:")) {
            // another page of this board, no word to the server
            try {
                int to = Integer.parseInt(action.substring(5));
                if (to >= 0 && to < board.pages().size()) {
                    page = to;
                    scroll = 0;
                    search = "";
                    rebuildWidgets();
                }
            } catch (NumberFormatException ignored) {
            }
            return;
        }
        if (!action.isEmpty()) {
            Net.answer(new Net.Chosen(board.key(), action, Integer.toString(page), false));
        }
    }

    private static ItemStack stack(String id) {
        if (id.startsWith("banner:")) {
            return banner(id);
        }
        var item = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(id));
        return item == null || item == Items.AIR ? null : new ItemStack(item);
    }

    /** A village's seal: "banner:base;pattern=colour,..." as a banner with those patterns. */
    static ItemStack banner(String spec) {
        String[] a = spec.substring(7).split(";", 2);
        var item = BuiltInRegistries.ITEM.get(ResourceLocation.withDefaultNamespace(a[0] + "_banner"));
        ItemStack st = new ItemStack(item == Items.AIR ? Items.WHITE_BANNER : item);
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (a.length < 2 || a[1].isEmpty() || mc.level == null) {
            return st;
        }
        var reg = mc.level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BANNER_PATTERN);
        var b = new net.minecraft.world.level.block.entity.BannerPatternLayers.Builder();
        for (String l : a[1].split(",")) {
            String[] pc = l.split("=", 2);
            ResourceLocation id = ResourceLocation.tryParse(pc[0]);
            var dye = pc.length > 1 ? net.minecraft.world.item.DyeColor.byName(pc[1], null) : null;
            if (id != null && dye != null) {
                b.addIfRegistered(reg, net.minecraft.resources.ResourceKey.create(
                        net.minecraft.core.registries.Registries.BANNER_PATTERN, id), dye);
            }
        }
        st.set(net.minecraft.core.component.DataComponents.BANNER_PATTERNS, b.build());
        return st;
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partial) {
        super.renderBackground(g, mouseX, mouseY, partial);
        // strips behind the rows, and the grid's panel: under the buttons
        int y = rowsY;
        for (int i = 0; i < shown.size(); i++) {
            if (i == fixed() && cur().search()) {
                y += 23; // the search bar sits between the fixed rows and the rest
            }
            if (!Net.DIVIDER.equals(shown.get(i).text()) && !Net.CENTER.equals(shown.get(i).text())) {
                round(g, left + PAD, top + y, left + PAD + inner(), top + y + ROW - 2, STRIP);
            }
            y += ROW;
        }
        if (onHome()) {
            int gh = gridRows() * 20 + (gridRows() - 1) * 3 + 10;
            round(g, left + PAD, top + gridY, left + PAD + inner(), top + gridY + gh, DARK);
            int cw = (inner() - 10 - (COLS - 1) * 3) / COLS;
            for (int i = grid().size(); i < COLS * gridRows(); i++) {
                int x = left + PAD + 5 + (i % COLS) * (cw + 3), sy = top + gridY + 5 + (i / COLS) * 23;
                round(g, x, sy, x + cw, sy + 20, SLOT);
            }
        }
    }

    @Override
    protected void extras(GuiGraphics g, int mouseX, int mouseY) {
        if (!subtitle().isEmpty()) {
            g.drawCenteredString(font, subtitle(), left + panelW / 2, top + 20, DIM);
        }
        int y = rowsY;
        ItemStack tip = null;
        String textTip = null;
        List<Component> lines = null;
        boolean overAny = false;
        for (int ri = 0; ri < shown.size(); ri++) {
            Net.Row r = shown.get(ri);
            if (ri == fixed() && cur().search()) {
                y += 23;
            }
            if (Net.CENTER.equals(r.text())) {
                ItemStack s = r.icons().isEmpty() ? null : stack(r.icons().get(0));
                int w = (s != null ? 20 : 0) + font.width(r.sub()), x = panelW / 2 - w / 2;
                if (s != null) {
                    g.renderItem(s, left + x, top + y + 4);
                    x += 20;
                }
                text(g, r.sub(), x, y + 8, TEXT);
                y += ROW;
                continue;
            }
            if (Net.DIVIDER.equals(r.text())) {
                int ly = top + y + ROW / 2 - 1, x0 = left + PAD + 2, x1 = left + PAD + inner() - 2;
                if (r.sub().isEmpty()) {
                    g.fill(x0, ly, x1, ly + 1, BORDER);
                } else {
                    int w = font.width(r.sub()), cx = left + panelW / 2;
                    g.fill(x0, ly, cx - w / 2 - 5, ly + 1, BORDER);
                    g.fill(cx + w / 2 + 5, ly, x1, ly + 1, BORDER);
                    g.drawCenteredString(font, r.sub(), cx, ly - 4, TITLE);
                }
                y += ROW;
                continue;
            }
            int right = PAD + inner() - 2 - (r.button().isEmpty() ? 0 : buttonW(r) + 2);
            if (!r.view().isEmpty()) {
                right -= INSPECT;
                g.renderItem(new ItemStack(Items.ENDER_EYE), left + right + 2, top + y + 3);
                if (mouseX >= left + right && mouseX < left + right + INSPECT && mouseY >= top + y + 2
                        && mouseY < top + y + 21) {
                    textTip = r.view().startsWith("cam:e:") ? "Follow" : r.view().startsWith("cam:t:") ? "Walk the route"
                            : r.view().startsWith("cam:o:") && r.view().contains("#") ? "View" : "View building";
                }
                right -= 3;
            }
            if (!r.adjust().isEmpty()) {
                right -= ADJ * 2 + 3;
            }
            if (!r.inspect().isEmpty()) {
                right -= INSPECT - (r.view().isEmpty() ? 0 : 1);
                ItemStack glass = new ItemStack(Items.SPYGLASS);
                g.renderItem(glass, left + right + 2, top + y + 3);
                if (mouseX >= left + right && mouseX < left + right + INSPECT && mouseY >= top + y + 2
                        && mouseY < top + y + 21) {
                    textTip = "Inspect";
                }
                right -= 3;
            }
            int iconsX = right;
            for (String id : r.icons()) {
                iconsX -= id.startsWith(Net.TAG) ? font.width(id.substring(Net.TAG.length())) + 6
                        : id.startsWith(Net.MORE) ? font.width(moreText(id)) + 6 : ICON;
            }
            int badgeW = r.badges().size() * 11;
            int textW = iconsX - PAD - 8 - badgeW;
            String t = font.width(r.text()) > textW ? font.plainSubstrByWidth(r.text(), textW - font.width("…")) + "…"
                    : r.text();
            text(g, t, PAD + 4, y + (r.sub().isEmpty() ? 8 : 3), TEXT);
            // badges right after the text
            int bx = PAD + 4 + font.width(t) + 3;
            for (int i = 0; i < r.badges().size(); i++) {
                ItemStack s = stack(r.badges().get(i));
                if (s != null) {
                    g.pose().pushPose();
                    g.pose().translate(left + bx, top + y + 2, 0);
                    g.pose().scale(0.625f, 0.625f, 1f);
                    g.renderItem(s, 0, 0);
                    g.pose().popPose();
                    if (mouseX >= left + bx && mouseX < left + bx + 10 && mouseY >= top + y + 2 && mouseY < top + y + 12) {
                        textTip = i < r.tips().size() && !r.tips().get(i).isEmpty() ? r.tips().get(i)
                                : s.getHoverName().getString();
                    }
                }
                bx += 11;
            }
            if (!r.sub().isEmpty()) {
                int subW = iconsX - PAD - 8, full = font.width(r.sub());
                boolean over = mouseX >= left + PAD && mouseX < left + PAD + inner() && mouseY >= top + y
                        && mouseY < top + y + ROW - 2;
                overAny |= over;
                if (over && hovered != r) {
                    hovered = r;
                    hoverSince = net.minecraft.Util.getMillis();
                }
                if (full > subW && over) {
                    // too long to fit, and pointed at: it scrolls along, pausing at each end, and back
                    int extra = full - subW;
                    double scrollMs = extra / 30.0 * 1000, cycle = 2 * scrollMs + 2400;
                    double ms = (net.minecraft.Util.getMillis() - hoverSince) % cycle, off;
                    if (ms < 1200) {
                        off = 0;
                    } else if (ms < 1200 + scrollMs) {
                        off = (ms - 1200) / scrollMs * extra;
                    } else if (ms < 2400 + scrollMs) {
                        off = extra;
                    } else {
                        off = extra - (ms - 2400 - scrollMs) / scrollMs * extra;
                    }
                    g.enableScissor(left + PAD + 4, top + y + 12, left + PAD + 4 + subW, top + y + 22);
                    text(g, r.sub(), PAD + 4 - (int) Math.round(off), y + 13, DIM);
                    g.disableScissor();
                } else {
                    String sub = full > subW ? font.plainSubstrByWidth(r.sub(), subW - font.width("…")) + "…" : r.sub();
                    text(g, sub, PAD + 4, y + 13, DIM);
                }
            }
            int x = iconsX;
            for (String id : r.icons()) {
                if (id.startsWith(Net.TAG)) {
                    // a short figure (a regard, say): green above nought, red below
                    String tag = id.substring(Net.TAG.length());
                    int c = tag.startsWith("+") ? 0xFF6FCF5F : tag.startsWith("-") ? 0xFFE05A4E : DIM;
                    text(g, tag, x + 2, y + 8, c);
                    x += font.width(tag) + 6;
                    continue;
                }
                if (id.startsWith(Net.MORE)) {
                    // "+N": the rest, by name, when pointed at
                    String more = moreText(id);
                    text(g, more, x + 2, y + 8, DIM);
                    if (mouseX >= left + x && mouseX < left + x + font.width(more) + 4 && mouseY >= top + y + 3
                            && mouseY < top + y + 19) {
                        lines = new java.util.ArrayList<>();
                        for (String m : id.substring(Net.MORE.length()).split(",")) {
                            ItemStack ms = stack(m);
                            if (ms != null) {
                                lines.add(ms.getHoverName());
                            }
                        }
                    }
                    x += font.width(more) + 6;
                    continue;
                }
                ItemStack s = stack(id);
                if (s != null) {
                    g.renderItem(s, left + x, top + y + 3);
                    if (mouseX >= left + x && mouseX < left + x + 16 && mouseY >= top + y + 3 && mouseY < top + y + 19) {
                        tip = s;
                    }
                }
                x += ICON;
            }
            y += ROW;
        }
        if (!overAny) {
            hovered = null; // off the rows: the next one pointed at starts from the beginning
        }
        if (cur().plan() != null) {
            int bottom = cur().buttons().isEmpty() ? 8 : 30;
            String block = BlueprintView.draw(g, font, cur().plan(), left + PAD, top + panelH - bottom - PLAN_H, inner(),
                    PLAN_H, mouseX, mouseY);
            if (block != null && textTip == null) {
                textTip = block;
            }
        }
        List<Net.Row> rows = filtered();
        if (rows.isEmpty()) {
            g.drawCenteredString(font, cur().rows().size() <= fixed() ? "Nothing here yet." : "No one matches that.",
                    left + panelW / 2, top + listY + 8, DIM);
        } else if (rows.size() > perPage) {
            int pages = (rows.size() + perPage - 1) / perPage;
            g.drawCenteredString(font, (scroll + 1) + " / " + pages, left + panelW / 2, top + listY + perPage * ROW + 7, DIM);
        }
        if (!(home() && page > 0 || parent != null) && !cur().corner().isEmpty()) {
            g.renderItem(new ItemStack(Items.SPYGLASS), left + 6, top + 6);
            if (mouseX >= left + 4 && mouseX < left + 24 && mouseY >= top + 4 && mouseY < top + 24 && textTip == null) {
                textTip = "Village details";
            }
        }
        if (!cur().tools().isEmpty()) {
            int tx = toolsX();
            g.renderItem(new ItemStack(Items.COMMAND_BLOCK), left + tx + 2, top + 6);
            if (mouseX >= left + tx && mouseX < left + tx + 20 && mouseY >= top + 4 && mouseY < top + 24 && textTip == null) {
                textTip = "Testing (creative)";
            }
        }
        String sealSpec = board.pages().isEmpty() ? null : board.pages().get(0).icon();
        if (sealSpec != null && sealSpec.startsWith("banner:")) {
            // the village's seal, just right of its name (on every page of its Ledger)
            ItemStack seal = banner(sealSpec);
            int sx = left + panelW / 2 + font.width(title) / 2 + 4, sy = top + 3;
            g.renderItem(seal, sx, sy);
            if (mouseX >= sx && mouseX < sx + 16 && mouseY >= sy && mouseY < sy + 16 && textTip == null) {
                textTip = "The seal of " + board.title();
            }
        }
        if (!cur().view().isEmpty()) {
            g.renderItem(new ItemStack(Items.ENDER_EYE), left + 30, top + 6);
            if (mouseX >= left + 28 && mouseX < left + 48 && mouseY >= top + 4 && mouseY < top + 24 && textTip == null) {
                textTip = cur().view().startsWith("cam:t:") ? "Tour the village" : "Sky View";
            }
        }
        drawNotice(g);
        if (lines != null && !lines.isEmpty()) {
            g.renderComponentTooltip(font, lines, mouseX, mouseY);
        } else if (tip != null) {
            g.renderTooltip(font, tip, mouseX, mouseY);
        } else if (textTip != null) {
            g.renderTooltip(font, Component.literal(textTip), mouseX, mouseY);
        }
    }

    private static String moreText(String id) {
        String rest = id.substring(Net.MORE.length());
        return "+" + (rest.isEmpty() ? 0 : rest.split(",").length);
    }

    // a message from the village (an error, say), shown on the board itself: the chat and action bar are behind it
    private static String noticeText = "";
    private static int noticeColor = 0xFFFFFFFF;
    private static long noticeUntil;

    static void notice(String text, int color) {
        noticeText = text;
        noticeColor = 0xFF000000 | color;
        noticeUntil = net.minecraft.Util.getMillis() + ClientUi.readTime(text);
    }

    private void drawNotice(GuiGraphics g) {
        long left = noticeUntil - net.minecraft.Util.getMillis();
        if (left <= 0 || noticeText.isEmpty()) {
            return;
        }
        List<net.minecraft.util.FormattedCharSequence> lines = ClientUi.lines(font, noticeText, noticeColor & 0xFFFFFF, panelW - 24);
        int h = lines.size() * 10 + 8, cx = this.left + panelW / 2;
        int y = top + panelH + 4;
        if (y + h > height) {
            y = Math.max(2, top - h - 4);
        }
        int w = 0;
        for (var l : lines) {
            w = Math.max(w, font.width(l));
        }
        int alpha = (int) Math.min(255, left / 4);
        g.pose().pushPose();
        g.pose().translate(0, 0, 400);
        g.fill(cx - w / 2 - 6, y, cx + w / 2 + 6, y + h, (Math.min(alpha, 200) << 24));
        for (int i = 0; i < lines.size(); i++) {
            int c = (noticeColor & 0xFFFFFF) | (Math.max(8, alpha) << 24);
            g.drawCenteredString(font, lines.get(i), cx, y + 4 + i * 10, c);
        }
        g.pose().popPose();
    }
}
