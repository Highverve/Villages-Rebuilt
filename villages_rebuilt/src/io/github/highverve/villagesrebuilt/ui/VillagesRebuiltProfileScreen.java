package io.github.highverve.villagesrebuilt.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The palisade profile editor: the three profiles along the top; the column (top block first) on the left; the
 * blocks it may be built of on the right (the village's free ones, then what's in Supplies, tinted, with how many),
 * to drag (or click) onto the column; the name, Save and Reset along the bottom.
 */
public class VillagesRebuiltProfileScreen extends UiScreen {
    private static final int PAD = 10, CELL = 18, SLOT = 20, LEFT_W = 100, DARK = 0x60000000, SLOT_BG = 0x45000000,
            HOVER = 0x40FFFFFF, PICKED = 0xA0E8C170, STOCK = 0x70B06A20,
            NONE = 0x50202020;
    private static final String[] LAYER = {"Bottom", "Second", "Third", "Fourth", "Top"}, SIGN = {"Business", "Resident"},
            PATH = {"Path", "Slope"};
    /** A profile's name and its five blocks. */
    private static final int STRIDE = 6;

    /** One block to choose: free (count -1) or from Supplies (how many there are). */
    private record Pick(String id, ItemStack stack, int count) {
    }

    private final Net.Profiles data;
    private final Screen parent;
    /** Each profile being edited: name, then the blocks bottom to top. */
    private final String[][] work = new String[6][10];
    private final List<Pick> palette = new ArrayList<>();
    private int sel, page;
    private String search = "", carried, note = "";
    private boolean dragging;
    private long noteUntil;
    private List<Pick> shown = List.of();
    private int gridX, gridY, cols, rows, pages;
    /** The signage picker: two slots (business, resident sign), no profiles. */
    private final boolean signs;
    /** The path picker: two slots (the path block, the slope block), no profiles (sent with selected = 2). */
    private final boolean paths;
    /** The Targets page: nine slots of spawn eggs, in a 3x3 grid. */
    private final boolean targets;
    /** Targets, read-only: this player can't set the village's targets. */
    private final boolean locked;
    /** Targets put to the village's vote (selected == 2): Save proposes them instead. */
    private final boolean vote;
    private final int slots;

    public VillagesRebuiltProfileScreen(Net.Profiles data, Screen parent) {
        super(Component.literal(data.title()));
        this.data = data;
        this.parent = parent;
        paths = data.data().size() == 2 && data.selected() == 2;
        signs = data.data().size() == 2 && !paths;
        targets = data.data().size() == 9;
        slots = signs || paths ? 2 : targets ? 9 : STRIDE - 1;
        for (int p = 0; p < 6; p++) {
            for (int i = 0; i < 10; i++) {
                work[p][i] = signs || paths || targets ? (p == 0 && i >= 1 && i <= slots ? data.data().get(i - 1) : "")
                        : i < STRIDE && p * STRIDE + i < data.data().size() ? data.data().get(p * STRIDE + i) : "";
            }
        }
        locked = targets && data.selected() == 1;
        vote = targets && data.selected() == 2;
        sel = targets ? 0 : Math.max(0, Math.min(5, data.selected()));
        for (String id : data.free()) {
            ItemStack s = stack(id);
            if (!s.isEmpty()) {
                palette.add(new Pick(id, s, -1));
            }
        }
        for (String e : data.stock()) {
            int eq = e.lastIndexOf('=');
            if (eq < 0) {
                continue;
            }
            ItemStack s = stack(e.substring(0, eq));
            if (!s.isEmpty()) {
                int n;
                try {
                    n = Integer.parseInt(e.substring(eq + 1));
                } catch (NumberFormatException ex) {
                    n = 0;
                }
                palette.add(new Pick(e.substring(0, eq), s, n));
            }
        }
    }

    private static ItemStack stack(String id) {
        if (id == null || id.isEmpty()) {
            return ItemStack.EMPTY;
        }
        Item it = BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(id));
        return it == null || it == Items.AIR ? ItemStack.EMPTY : new ItemStack(it);
    }

    /** What a slot shows when empty. */
    private String nameOf(String id, int f) {
        return paths && (id == null || id.isEmpty()) ? (f == 1 ? "Village's own: " + nameOf(data.defaults().get(0)) : "None") : nameOf(id);
    }

    /** Puts a block in a slot (paths: stairs or slabs only on the slope, never on the path); false if it can't go. */
    private boolean place(int f, String id) {
        if (paths && id != null && !id.isEmpty()) {
            boolean stepped = id.contains("stairs") || id.contains("slab");
            if (f == 2 && !stepped) {
                say("Slopes take stairs or slabs.");
                return false;
            }
            if (f == 1 && stepped) {
                say("Paths take whole blocks: stairs and slabs go on the slope.");
                return false;
            }
        }
        work[sel][f] = id;
        return true;
    }

    private String nameOf(String id) {
        ItemStack s = stack(id);
        return s.isEmpty() ? (signs || targets ? "None" : "Open") : s.getHoverName().getString().replace(" Spawn Egg", "");
    }

    /** The field (1..) a slot shows: top to bottom, the column's top block first; for signs, in order. */
    private int field(int k) {
        return signs || paths || targets ? k + 1 : slots - k;
    }

    private String label(int f) {
        return targets ? "Target " + f : signs ? SIGN[f - 1] : paths ? PATH[f - 1] : LAYER[f - 1];
    }

    private void filter() {
        String q = search.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            shown = palette;
        } else {
            List<Pick> out = new ArrayList<>();
            for (Pick p : palette) {
                if (p.id().contains(q) || p.stack().getHoverName().getString().toLowerCase(Locale.ROOT).contains(q)) {
                    out.add(p);
                }
            }
            shown = out;
        }
        int per = Math.max(1, cols * rows);
        pages = Math.max(1, (shown.size() + per - 1) / per);
        page = Math.min(page, pages - 1);
    }

    @Override
    protected void size() {
        panelW = Math.min(width - 16, 340);
        panelH = Math.min(height - 8, 230);
    }

    @Override
    protected void build() {
        int inner = panelW - 2 * PAD;
        int tw = (inner - 20) / 6;
        for (int i = 0; i < (signs || paths || targets ? 0 : 6); i++) {
            final int to = i;
            String n = work[i][0].isEmpty() ? "Profile " + (i + 1) : work[i][0];
            button(n, PAD + i * (tw + 4), 24, tw, 20, () -> {
                sel = to;
                rebuildWidgets();
            }).active = i != sel;
        }
        if (parent != null) {
            button("<", 4, 4, 20, 20, this::onClose); // back to the Ledger
        }
        gridX = PAD + LEFT_W + 6;
        int gw = panelW - PAD - gridX;
        EditBox find = textField(gridX, 50, gw, search, 40);
        find.setHint(Component.literal(targets ? "Search mobs" : signs ? "Search signs" : "Search blocks"));
        find.setResponder(v -> {
            search = v;
            page = 0;
            filter();
        });
        gridY = 72;
        cols = Math.max(1, (gw - 4) / CELL);
        int bottom = panelH - 32;
        rows = Math.max(2, (bottom - 22 - gridY - 4) / CELL);
        filter();
        int py = gridY + rows * CELL + 6;
        button("<", gridX, py, 20, 16, () -> page = (page + pages - 1) % pages);
        button(">", panelW - PAD - 20, py, 20, 16, () -> page = (page + 1) % pages);
        int bw = 70, rw = 96;
        if (!signs && !paths && !targets) {
            EditBox name = textField(PAD, bottom + 4, inner - bw - rw - 8, work[sel][0], 24);
            name.setHint(Component.literal("Profile name"));
            name.setResponder(v -> work[sel][0] = v);
        }
        button(vote ? "Propose" : "Save", panelW - PAD - rw - 4 - bw, bottom + 3, bw, 20, this::save).active = !locked;
        button(targets ? "Clear All" : "Reset to Default", panelW - PAD - rw, bottom + 3, rw, 20, () -> {
            if (targets) {
                for (int i = 1; i <= slots; i++) {
                    work[0][i] = "";
                }
                say("Cleared: Save to keep it.");
                rebuildWidgets();
                return;
            }
            for (int i = 0; i < STRIDE; i++) {
                work[sel][i] = paths ? "" : signs ? (i >= 1 && i <= 2 ? data.defaults().get(i - 1) : "") : data.defaults().get(sel * STRIDE + i);
            }
            say("Reset: Save to keep it.");
            rebuildWidgets();
        }).active = !locked;
    }

    private void save() {
        if (targets) {
            List<String> t = new ArrayList<>();
            for (int i = 1; i <= slots; i++) {
                t.add(work[0][i]);
            }
            Net.answer(new Net.Chosen(vote ? "targetvote" : "targetsave", String.join("\n", t), "", false));
            say(vote ? "Proposed." : "Saved.");
            rebuildWidgets();
            return;
        }
        if (paths) {
            Net.answer(new Net.Chosen("pathsave", work[0][1] + "\n" + work[0][2], "", false));
            say("Saved.");
            rebuildWidgets();
            return;
        }
        if (signs) {
            Net.answer(new Net.Chosen("signsave", work[0][1] + "\n" + work[0][2], "", false));
            say("Saved.");
            rebuildWidgets();
            return;
        }
        List<String> all = new ArrayList<>();
        for (String[] p : work) {
            for (String s : p) {
                all.add(s == null ? "" : s.replace('\n', ' '));
            }
        }
        Net.answer(new Net.Chosen("palsave", String.join("\n", all), "", false));
        say("Saved.");
        rebuildWidgets();
    }

    private void say(String s) {
        note = s;
        noteUntil = System.currentTimeMillis() + 2500;
    }

    /** The column's slots, top to bottom (slot 0 is the top block); targets in rows of three. */
    private int slotY(int k) {
        return targets ? 56 + (k / 3) * 28 : 56 + k * 24;
    }

    private int slotX(int k) {
        return targets ? PAD + 9 + (k % 3) * 28 : PAD + 6;
    }

    /** Which block of the profile (1 bottom .. 4 top) is under the mouse, or -1. */
    private int slotAt(double mx, double my) {
        for (int k = 0; k < slots; k++) {
            int x = left + slotX(k), y = top + slotY(k);
            if (mx >= x && mx < x + SLOT && my >= y && my < y + SLOT) {
                return field(k);
            }
        }
        return -1;
    }

    private int gridAt(double mx, double my) {
        if (mx < left + gridX + 2 || my < top + gridY + 2) {
            return -1;
        }
        int gx = (int) ((mx - left - gridX - 2) / CELL), gy = (int) ((my - top - gridY - 2) / CELL);
        if (gx >= cols || gy >= rows) {
            return -1;
        }
        int i = page * cols * rows + gy * cols + gx;
        return i < shown.size() ? i : -1;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (locked && (slotAt(mx, my) > 0 || gridAt(mx, my) >= 0)) {
            say("Only the Marshal, an Advisor or the Elder can change the targets.");
            return true;
        }
        int s = slotAt(mx, my);
        if (s > 0) {
            if (button == 1) {
                work[sel][s] = "";
            } else if (carried != null) {
                place(s, carried);
                carried = null;
            } else if (!work[sel][s].isEmpty()) {
                carried = work[sel][s];
                dragging = true;
            }
            return true;
        }
        int g = gridAt(mx, my);
        if (g >= 0) {
            carried = shown.get(g).id();
            dragging = true;
            return true;
        }
        if (carried != null && button == 1) {
            carried = null;
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (dragging) {
            dragging = false;
            int s = slotAt(mx, my);
            if (s > 0 && carried != null) {
                place(s, carried);
                carried = null;
            }
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        if (mx >= left + gridX && dy != 0) {
            page = Math.floorMod(page + (dy < 0 ? 1 : -1), pages);
            return true;
        }
        return super.mouseScrolled(mx, my, dx, dy);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partial) {
        super.renderBackground(g, mouseX, mouseY, partial);
        round(g, left + PAD, top + 50, left + PAD + LEFT_W, top + slotY(slots - 1) + SLOT + 6, DARK);
        round(g, left + gridX, top + gridY, left + gridX + cols * CELL + 4, top + gridY + rows * CELL + 4, DARK);
    }

    @Override
    protected void extras(GuiGraphics g, int mouseX, int mouseY) {
        for (int k = 0; k < slots; k++) {
            int f = field(k);
            int x = left + slotX(k), y = top + slotY(k);
            boolean over = mouseX >= x && mouseX < x + SLOT && mouseY >= y && mouseY < y + SLOT;
            g.fill(x, y, x + SLOT, y + SLOT, over && carried != null ? PICKED : SLOT_BG);
            ItemStack s = stack(paths && f == 1 && work[sel][f].isEmpty() ? data.defaults().get(0) : work[sel][f]);
            if (!s.isEmpty()) {
                g.renderItem(s, x + 2, y + 2);
            }
            if (!targets) {
                g.drawString(font, label(f), x + SLOT + 5, y + 2, TEXT);
                g.drawString(font, font.plainSubstrByWidth(nameOf(work[sel][f], f), LEFT_W - SLOT - 14),
                        x + SLOT + 5, y + 11, DIM);
            }
        }
        int per = cols * rows, from = page * per;
        for (int i = 0; i < per && from + i < shown.size(); i++) {
            Pick p = shown.get(from + i);
            int x = left + gridX + 2 + (i % cols) * CELL, y = top + gridY + 2 + (i / cols) * CELL;
            if (p.count() > 0) {
                g.fill(x, y, x + CELL, y + CELL, STOCK);
            } else if (p.count() == 0) {
                g.fill(x, y, x + CELL, y + CELL, NONE);
            }
            if (mouseX >= x && mouseX < x + CELL && mouseY >= y && mouseY < y + CELL) {
                g.fill(x, y, x + CELL, y + CELL, HOVER);
            }
            g.renderItem(p.stack(), x + 1, y + 1);
            if (p.count() > 0) {
                g.renderItemDecorations(font, p.stack(), x + 1, y + 1, p.count() > 999 ? "999+" : String.valueOf(p.count()));
            }
        }
        int py = gridY + rows * CELL + 6;
        String pg = shown.isEmpty() ? (targets ? "No mobs match" : signs ? "No signs match" : "No blocks match") : (page + 1) + " / " + pages;
        g.drawCenteredString(font, pg, left + gridX + (panelW - PAD - gridX) / 2, top + py + 4, DIM);
        if (System.currentTimeMillis() < noteUntil) {
            text(g, note, PAD, panelH - 46, TITLE);
        } else {
            text(g, locked ? "Only the Marshal, an Advisor or the Elder can change these" : paths
                    ? "Drag a block onto Path, stairs or slabs onto Slope · right-click to clear · amber: from Supplies" : vote ? "Set the targets as you'd have them, then Propose: the village votes on the whole list" : targets ? "Drag a spawn egg onto a slot: guards kill them on sight · right-click to clear" : signs ? "Drag a sign onto Business or Resident · right-click for none" : "Drag blocks onto the column · right-click to leave one open · amber: from Supplies", PAD, panelH - 46, DIM);
        }
        if (carried != null) {
            g.pose().pushPose();
            g.pose().translate(0, 0, 300);
            g.renderItem(stack(carried), mouseX - 8, mouseY - 8);
            g.pose().popPose();
            return;
        }
        int gi = gridAt(mouseX, mouseY);
        if (gi >= 0) {
            Pick p = shown.get(gi);
            g.renderTooltip(font, Component.literal(targets ? nameOf(p.id()) : p.stack().getHoverName().getString() + (signs ? "" : p.count() > 0
                    ? " · " + p.count() + " in Supplies (not free)" : p.count() == 0 ? " · not free: give it through Supplies"
                    : " · free")), mouseX, mouseY);
        }
        int s = slotAt(mouseX, mouseY);
        if (s > 0) {
            g.renderTooltip(font, Component.literal(label(s) + ": " + nameOf(work[sel][s], s)
                    + (work[sel][s].isEmpty() || locked ? "" : paths ? (s == 1 ? " · right-click for the village's own"
                    : " · right-click for none") : signs || targets ? " · right-click for none" : " · right-click to leave it open")), mouseX, mouseY);
        }
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}
