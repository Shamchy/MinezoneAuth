package com.minezone.auth.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractScrollWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineLabel;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.stream.Stream;

final class FallbackMapPromptScreen extends Screen {
    private static final int PANEL_PADDING = 10;
    private static final int BUTTON_HEIGHT = 20;
    private static final int BUTTON_GAP = 8;
    private static final int BOTTOM_MARGIN = 4;
    private static final int SCROLLBAR_GUTTER = 8;
    // The warning can use two slots and the tutorial one, in either order.
    private static final int PANEL_MIN_TOP = 3 * Toast.SLOT_HEIGHT + 4;

    private final MapChoiceViews.Prompt prompt;
    private final IntConsumer answer;
    private final MapPromptStyle style;
    private MultiLineLabel titleLabel;
    private MultiLineLabel subtitle;
    private MultiLineLabel heading;
    private MultiLineLabel description;
    private MultiLineLabel note;
    private Layout layout;
    private Button declineButton;
    private boolean decided;

    FallbackMapPromptScreen(MapChoiceViews.Prompt prompt, Consumer<Boolean> answer) {
        this(prompt, index -> answer.accept(index == 0), null);
    }

    FallbackMapPromptScreen(MapChoiceViews.Prompt prompt, IntConsumer answer, MapPromptStyle style) {
        super(prompt.title());
        this.prompt = prompt;
        this.answer = answer;
        this.style = style;
    }

    @Override protected void init() {
        int contentWidth = contentWidth(width);
        titleLabel = label(title, contentWidth);
        subtitle = label(prompt.subtitle(), contentWidth);
        heading = label(prompt.heading(), contentWidth);
        description = label(prompt.detail(), contentWidth);
        note = label(prompt.note(), contentWidth);
        layout = Layout.fitted(height, titleLabel.getLineCount() + subtitle.getLineCount(),
                heading.getLineCount(), description.getLineCount(), note.getLineCount(), font.lineHeight, actionRows());

        int left = (width - contentWidth) / 2;
        if (description.getLineCount() * font.lineHeight > layout.messageHeight()) {
            addRenderableWidget(new DescriptionScroll(left, layout.messageY(), contentWidth - SCROLLBAR_GUTTER,
                    layout.messageHeight()));
            description = MultiLineLabel.EMPTY;
        }
        if (actionRows() == 2) addRestartActions(left, layout.buttonsY(), contentWidth,
                font.width(prompt.actions().get(1)));
        else if (hasActions()) addActions(left, layout.buttonsY(), (contentWidth - BUTTON_GAP) / 2);
    }

    private MultiLineLabel label(Component message, int width) {
        return message.getString().isEmpty() ? MultiLineLabel.EMPTY : MultiLineLabel.create(font, message, width);
    }

    private boolean hasActions() {
        return !prompt.actions().isEmpty();
    }

    private int actionRows() {
        return prompt.actions().size() == 3 ? 2 : hasActions() ? 1 : 0;
    }

    void addActions(int left, int y, int buttonWidth) {
        addAction(0, left, y, buttonWidth);
        declineButton = addAction(1, left + buttonWidth + BUTTON_GAP, y, buttonWidth);
    }

    void addRestartActions(int left, int y, int contentWidth, int laterLabelWidth) {
        addAction(0, left, y, contentWidth);
        int lowerY = y + BUTTON_HEIGHT + BUTTON_GAP;
        int laterWidth = Math.max((contentWidth - BUTTON_GAP) / 2, laterLabelWidth + 16);
        addAction(1, left, lowerY, laterWidth);
        declineButton = addAction(2, left + laterWidth + BUTTON_GAP, lowerY, contentWidth - laterWidth - BUTTON_GAP);
    }

    private Button addAction(int index, int x, int y, int width) {
        var button = FallbackUi.button(font, prompt.actions().get(index), x, y, width, index == 0,
                () -> decide(index));
        return addRenderableWidget(style == null ? button : style.button(button, index == 0));
    }

    @Override protected void setInitialFocus() {
        if (hasActions()) setInitialFocus(declineButton);
    }

    @Override public boolean shouldCloseOnEsc() {
        return hasActions();
    }

    @Override public void onClose() {
        decide(prompt.actions().size() - 1);
    }

    private void decide(int index) {
        if (!hasActions() || decided) return;
        decided = true;
        answer.accept(index);
    }

    @Override public Component getNarrationMessage() {
        return CommonComponents.joinForNarration(Stream.of(title, prompt.subtitle(), prompt.heading(),
                prompt.detail(), prompt.note()).filter(message -> !message.getString().isEmpty()).toArray(Component[]::new));
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        super.renderBackground(graphics, mouseX, mouseY, delta);
        int left = (width - contentWidth(width)) / 2 - PANEL_PADDING;
        int right = width - left;
        if (style != null && style.window(graphics, left, layout.panelTop(), right - left,
                layout.panelBottom() - layout.panelTop(), width, height, minecraft.level == null)) return;
        graphics.fill(left, layout.panelTop(), right, layout.panelBottom(), 0xFF12273B);
        graphics.renderOutline(left, layout.panelTop(), right - left, layout.panelBottom() - layout.panelTop(), 0xFF37566F);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        super.render(graphics, mouseX, mouseY, delta);
        int left = (width - contentWidth(width)) / 2;
        titleLabel.renderLeftAligned(graphics, left, layout.titleY(), font.lineHeight, color("text", 0xEAF6FF));
        subtitle.renderLeftAligned(graphics, left, layout.titleY() + titleLabel.getLineCount() * font.lineHeight,
                font.lineHeight, color("muted", 0xB4C7DC));
        heading.renderCentered(graphics, width / 2, layout.headingY(), font.lineHeight, color("accent", 0x62ECCA));
        description.renderCentered(graphics, width / 2, layout.messageY(), font.lineHeight, color("text", 0xD5EDFF));
        note.renderCentered(graphics, width / 2, layout.noteY(), font.lineHeight, color("muted", 0xB4C7DC));
    }

    private int color(String key, int fallback) {
        return style == null ? fallback : style.color(key, fallback);
    }

    static int contentWidth(int width) {
        return Math.min(width - 32, 300);
    }

    record Layout(int panelTop, int titleY, int headingY, int messageY, int messageHeight, int buttonsY, int noteY,
                  int panelBottom) {
        static Layout fitted(int height, int headerLines, int headingLines, int messageLines, int noteLines,
                             int lineHeight, boolean actions) {
            return fitted(height, headerLines, headingLines, messageLines, noteLines, lineHeight, actions ? 1 : 0);
        }

        static Layout fitted(int height, int headerLines, int headingLines, int messageLines, int noteLines,
                             int lineHeight, int actionRows) {
            boolean actions = actionRows > 0;
            int headingOffset = PANEL_PADDING + headerLines * lineHeight + 7;
            int messageOffset = headingOffset + headingLines * lineHeight + (messageLines > 0 ? 6 : 0);
            int actionHeight = actionRows * (BUTTON_GAP + BUTTON_HEIGHT);
            int noteGap = noteLines > 0 ? 7 : 0;
            int belowMessage = actionHeight + noteGap + noteLines * lineHeight + PANEL_PADDING;
            int available = height - BOTTOM_MARGIN - PANEL_MIN_TOP - messageOffset - belowMessage;
            int messageHeight = Math.min(messageLines * lineHeight, Math.max(lineHeight, available));
            int buttonsOffset = messageOffset + messageHeight + (actions ? 8 : 0);
            int noteOffset = messageOffset + messageHeight + actionHeight + noteGap;
            int panelHeight = messageOffset + messageHeight + belowMessage;
            int top = Math.max(PANEL_MIN_TOP, (height - panelHeight) / 2);
            return new Layout(top, top + PANEL_PADDING, top + headingOffset, top + messageOffset, messageHeight,
                    top + buttonsOffset, top + noteOffset, top + panelHeight);
        }
    }

    private final class DescriptionScroll extends AbstractScrollWidget {
        private final MultiLineLabel text;

        DescriptionScroll(int x, int y, int width, int height) {
            super(x, y, width, height, prompt.detail());
            text = MultiLineLabel.create(font, prompt.detail(), width - totalInnerPadding());
        }

        @Override protected int getInnerHeight() {
            return text.getLineCount() * font.lineHeight;
        }

        @Override protected double scrollRate() {
            return font.lineHeight;
        }

        @Override protected void renderContents(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
            text.renderCentered(graphics, getX() + getWidth() / 2, getY() + innerPadding(), font.lineHeight, color("text", 0xD5EDFF));
        }

        @Override protected void updateWidgetNarration(NarrationElementOutput output) {
            output.add(NarratedElementType.TITLE, getMessage());
        }
    }
}
