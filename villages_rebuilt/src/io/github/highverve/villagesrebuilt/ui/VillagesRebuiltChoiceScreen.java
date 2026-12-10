package io.github.highverve.villagesrebuilt.ui;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/**
 * Pick one of a few options (and fill in a line of text, if asked): a column of buttons, the selected one marked,
 * its description below, then Confirm / Cancel. Escape cancels.
 */
public class VillagesRebuiltChoiceScreen extends UiScreen {
    private static final int PAD = 12, MIN_DETAIL = 3, PLAN_H = 76;
    private final Net.Ask ask;
    private final List<IconButton> buttons = new ArrayList<>();
    private String selected;
    private EditBox field;
    private Button confirm;
    private final List<Net.Option> shown = new ArrayList<>();
    private boolean answered;
    private int subtitleY, labelY, optionsY, pagerY, detailY, page = -1, perPage = 7;
    /** Lines the description gets: room for the longest option's, so it never runs into the buttons below. */
    private int detailLines = MIN_DETAIL;

    public VillagesRebuiltChoiceScreen(Net.Ask ask) {
        super(Component.literal(ask.title()));
        this.ask = ask;
        this.selected = ask.selected() == null || ask.selected().isEmpty() ? null : ask.selected();
    }

    private int pages() {
        return (ask.options().size() + perPage - 1) / perPage;
    }

    private int inner() {
        return panelW - PAD * 2;
    }

    private boolean toggled, builtOnce;
    private int toggleY;

    /** The checkbox's label: its first line (any further lines are its tooltip). */
    private String toggleText() {
        String l = ask.toggleLabel();
        int nl = l.indexOf('\n');
        return nl < 0 ? l : l.substring(0, nl);
    }

    private String toggleTip() {
        String l = ask.toggleLabel();
        int nl = l.indexOf('\n');
        return nl < 0 ? "" : l.substring(nl + 1);
    }

    private boolean hasToggle() {
        return !ask.toggleLabel().isEmpty();
    }

    private int planY;

    private boolean hasPlans() {
        return ask.options().stream().anyMatch(o -> o.plan() != null);
    }

    private boolean hasText() {
        return !ask.textLabel().isEmpty();
    }

    @Override
    protected void size() {
        panelW = Math.max(240, Math.min(340, width - 16));
        int y = 22;
        subtitleY = y;
        int sub = wrapHeight(ask.subtitle(), inner());
        y += sub == 0 ? 0 : sub + 6;
        if (hasText()) {
            labelY = y;
            y += 32;
        }
        // the description's room: the longest option's, unless the screen is too short (then it's cut with "…")
        int longest = MIN_DETAIL;
        for (Net.Option o : ask.options()) {
            longest = Math.max(longest, font.split(Component.literal(o.detail()), inner()).size());
        }
        int bare = y + 24 + 8 + 28 + 8 + (hasToggle() ? 24 : 0) + (hasPlans() ? PLAN_H + 4 : 0);
        int room = (height - 8 - bare - Math.min(3, ask.options().size()) * 22) / 9;
        detailLines = Math.max(MIN_DETAIL, Math.min(longest, room));
        // as many options to a page as the screen has room for (3 to 7)
        int fixed = bare + detailLines * 9;
        perPage = Math.max(3, Math.min(7, (height - fixed) / 22));
        if (page < 0) {
            page = 0;
            for (int i = 0; i < ask.options().size(); i++) {
                if (ask.options().get(i).id().equals(selected)) {
                    page = i / perPage; // open on the page with the pre-selected option
                }
            }
        }
        page = Math.min(page, pages() - 1);
        optionsY = y;
        y += Math.min(perPage, ask.options().size()) * 22;
        if (pages() > 1) {
            pagerY = y;
            y += 24;
        }
        if (hasToggle()) {
            toggleY = y + 2;
            y += 24;
        }
        detailY = y + 2;
        y += detailLines * 9 + 8;
        if (hasPlans()) {
            planY = y - 4;
            y += PLAN_H + 4;
        }
        panelH = y + 28;
    }

    @Override
    protected void build() {
        buttons.clear();
        shown.clear();
        if (hasText()) {
            field = textField(PAD, labelY + 11, inner(), field != null ? field.getValue() : ask.text(), 32);
        }
        int y = optionsY;
        List<Net.Option> all = ask.options();
        for (int i = page * perPage; i < Math.min(all.size(), (page + 1) * perPage); i++) {
            Net.Option o = all.get(i);
            shown.add(o);
            buttons.add(addRenderableWidget(new IconButton(left + PAD, top + y, inner(), label(o), o.icons(),
                    inner() >= 300 ? 5 : 4, () -> select(o.id()))));
            y += 22;
        }
        if (pages() > 1) {
            button("<", PAD, pagerY, 40, () -> turn(-1)).active = page > 0;
            button(">", PAD + inner() - 40, pagerY, 40, () -> turn(1)).active = page < pages() - 1;
        }
        if (hasToggle()) {
            if (!builtOnce) {
                toggled = ask.toggle();
                builtOnce = true;
            }
            var box = net.minecraft.client.gui.components.Checkbox.builder(Component.literal(toggleText()), font)
                    .pos(left + PAD, top + toggleY).selected(toggled).onValueChange((cb, v) -> toggled = v);
            if (!toggleTip().isEmpty()) {
                box.tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(toggleTip())));
            }
            addRenderableWidget(box.build());
        }
        int half = (inner() - 4) / 2;
        confirm = button("Confirm", PAD, panelH - 28, half, this::confirm);
        button("Cancel", PAD + half + 4, panelH - 28, half, this::onClose);
        confirm.active = selected != null;
    }

    private Component label(Net.Option o) {
        // a label may carry its own colour (a § code); the selected one is always yellow
        return o.id().equals(selected)
                ? Component.literal("» " + ChatFormatting.stripFormatting(o.label())).withStyle(ChatFormatting.YELLOW)
                : Component.literal(o.label());
    }

    private void turn(int by) {
        page = Math.max(0, Math.min(pages() - 1, page + by));
        rebuildWidgets();
    }

    private void select(String id) {
        selected = id;
        for (int i = 0; i < buttons.size(); i++) {
            buttons.get(i).setMessage(label(shown.get(i)));
        }
        confirm.active = true;
    }

    private void confirm() {
        if (selected == null || answered) {
            return;
        }
        answered = true;
        Net.answer(new Net.Chosen(ask.key(), selected, field == null ? "" : field.getValue(), toggled));
        minecraft.setScreen(null);
    }

    @Override
    public void onClose() {
        if (!answered) {
            answered = true;
            Net.answer(new Net.Chosen(ask.key(), "", "", false));
        }
        super.onClose();
    }

    /** The selected option's description, in the room it has (cut short with "…" only on a very short screen). */
    private void detail(GuiGraphics g, String s) {
        var lines = font.split(Component.literal(s), inner());
        for (int i = 0; i < Math.min(lines.size(), detailLines); i++) {
            var line = lines.get(i);
            if (i == detailLines - 1 && lines.size() > detailLines) {
                // the last line that fits, trimmed to leave room for the ellipsis
                StringBuilder sb = new StringBuilder();
                line.accept((idx, style, cp) -> {
                    sb.appendCodePoint(cp);
                    return true;
                });
                String rest = font.plainSubstrByWidth(sb.toString(), inner() - font.width("…")) + "…";
                g.drawString(font, rest, left + PAD, top + detailY + i * 9, TEXT, false);
            } else {
                g.drawString(font, line, left + PAD, top + detailY + i * 9, TEXT, false);
            }
        }
    }

    @Override
    protected void extras(GuiGraphics g, int mouseX, int mouseY) {
        wrap(g, ask.subtitle(), PAD, subtitleY, inner(), DIM);
        if (hasText()) {
            text(g, ask.textLabel(), PAD, labelY, TEXT);
        }
        if (pages() > 1) {
            g.drawCenteredString(font, "Page " + (page + 1) + " of " + pages(), left + panelW / 2, top + pagerY + 6, DIM);
        }
        String block = null;
        for (Net.Option o : ask.options()) {
            if (o.id().equals(selected)) {
                detail(g, o.detail());
                if (o.plan() != null) {
                    block = BlueprintView.draw(g, font, o.plan(), left + PAD, top + planY, inner(), PLAN_H, mouseX, mouseY);
                }
            }
        }
        if (hasPlans() && selected == null) {
            g.drawCenteredString(font, "Pick a building to see its plan.", left + panelW / 2, top + planY + PLAN_H / 2 - 4, DIM);
        }
        if (block != null) {
            g.renderTooltip(font, net.minecraft.network.chat.Component.literal(block), mouseX, mouseY);
        }
        for (IconButton b : buttons) {
            var icon = b.iconAt(mouseX, mouseY);
            if (icon != null) {
                g.renderTooltip(font, icon, mouseX, mouseY); // what that block is
            }
        }
    }
}
