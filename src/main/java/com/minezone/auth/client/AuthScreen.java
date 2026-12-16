package com.minezone.auth.client;

import com.minezone.auth.AuthPayloads;
import net.minecraft.ChatFormatting;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

/** Vanilla account form for clients that are still acquiring the compatible UI Kit. */
final class AuthScreen extends Screen {
    private static final long RESPONSE_TIMEOUT_MS = 30_000L;
    private int panelTop, panelHeight;
    private final String mode;
    private final String message;
    private final String secret;
    private final boolean[][] qr;
    private final Consumer<List<String>> submit;
    private final boolean setup;
    private final Mask password = new Mask();
    private final Mask confirmation = new Mask();
    private List<FormattedCharSequence> messageLines = List.of();
    private EditBox code;
    private enum Disclosure { HIDDEN, QR, KEY }
    private Disclosure disclosure = Disclosure.HIDDEN;
    private int qrScale, qrTop, formTop;
    private boolean copied, error;
    private EditBox passwordBox, confirmationBox;
    private Button submitButton;
    private String submitLabel;
    private String transportError = "";
    private long submittedAt = -1;

    AuthScreen(AuthPayloads.State state, boolean[][] qr, Consumer<List<String>> submit) {
        super(Component.literal(switch (state.mode()) {
            case "REGISTER" -> "Регистрация";
            case "SHOW_2FA" -> "Настройка 2FA";
            case "LOGIN_2FA" -> "Вход с подтверждением";
            default -> "Вход в аккаунт";
        }));
        this.mode = state.mode();
        this.message = state.message();
        this.secret = state.secret();
        this.qr = qr;
        this.submit = submit;
        this.setup = mode.equals("SHOW_2FA");
    }

    @Override
    protected void init() {
        String previousCode = code == null ? "" : code.getValue();

        String notice = text(message).getString();
        error = message.contains("§c") || notice.startsWith("Неверн") || notice.startsWith("Пароли не")
                || notice.contains("слишком короткий") || notice.startsWith("Нет активной")
                || notice.startsWith("Этот ник уже");
        if (!transportError.isEmpty()) notice = transportError;
        // Current and legacy servers may send directions already included in the form.
        if (notice.startsWith("Вы администратор — включена 2FA.") || notice.equals("Введите пароль.")
                || notice.equals("Введите пароль и код из приложения 2FA.")) notice = "";
        // Keep QR available on 320×240 even when a server sends a multi-line retry hint.
        // The original notice is restored when the user hides the QR or switches to the key.
        int setupHeight = 169;
        qrScale = qr.length == 0 ? 0 : Math.max(0, Math.min(140, height - 12 - setupHeight) / qr.length);
        if (qrScale == 0 && disclosure == Disclosure.QR) disclosure = Disclosure.HIDDEN;
        messageLines = disclosure == Disclosure.QR || notice.isBlank() ? List.of()
                : font.split(text((error || !transportError.isEmpty() ? "!  " : "") + notice), contentWidth());
        int messageHeight = messageLines.isEmpty() ? 0 : 5 + messageLines.size() * 11;
        boolean second = mode.equals("REGISTER") || mode.equals("LOGIN_2FA");
        int contentHeight = 99 + messageHeight + (second ? 39 : 0);
        if (setup) {
            int fixed = setupHeight + messageHeight;
            int size = disclosure == Disclosure.QR ? qrScale * qr.length : 30;
            contentHeight = fixed + size;
        }
        panelHeight = Math.min(contentHeight, height - 12);
        panelTop = (height - panelHeight) / 2;
        formTop = panelTop + 27 + messageHeight;
        if (setup) {
            setupControls(previousCode);
            return;
        }
        passwordBox = field(formTop + 12, 224, "Пароль");
        password.bind(passwordBox);
        int y = formTop + 39;
        if (mode.equals("REGISTER")) {
            confirmationBox = field(y + 12, 224, "Повторите пароль");
            confirmation.bind(confirmationBox);
            y += 39;
        } else if (mode.equals("LOGIN_2FA")) {
            code = codeField(y + 12, previousCode);
            y += 39;
        }
        submit(y, mode.equals("REGISTER") ? "Зарегистрироваться" : "Войти");
    }

    private void toggle(Disclosure target) {
        disclosure = disclosure == target ? Disclosure.HIDDEN : target;
        copied = false;
        rebuildWidgets();
    }

    private void setupControls(String previousCode) {
        int w = Math.min(132, (contentWidth() - 6) / 2);
        action(width / 2 - w - 3, formTop + 14, w,
                disclosure == Disclosure.QR ? "Скрыть QR" : "Показать QR",
                () -> toggle(Disclosure.QR)).active = qrScale > 0;
        action(width / 2 + 3, formTop + 14, w,
                disclosure == Disclosure.KEY ? "Скрыть ключ" : "Показать ключ",
                () -> toggle(Disclosure.KEY));
        qrTop = formTop + 42;
        int size = disclosure == Disclosure.QR ? qrScale * qr.length : 30;
        if (disclosure == Disclosure.KEY) {
            action(width / 2 - 80, qrTop + 11, 160, "Скопировать ключ", () -> {
                minecraft.keyboardHandler.setClipboard(secret);
                copied = true;
            });
        }
        code = codeField(qrTop + size + 44, previousCode);
        submit(qrTop + size + 69, "Подтвердить код");
    }

    private int contentWidth() {
        return Math.min(300, width - 40);
    }

    private static Component text(String value) {
        return Component.literal(ChatFormatting.stripFormatting(value));
    }

    private Button action(int x, int y, int w, String label, Runnable press) {
        return addRenderableWidget(FallbackUi.button(font, text(label), x, y, w, false, press));
    }

    private EditBox field(int y, int preferredWidth, String name) {
        int w = Math.min(preferredWidth, contentWidth());
        return addRenderableWidget(FallbackUi.input(font, (width - w) / 2, y, w, text(name)));
    }

    private int color(String role) {
        return switch (role) {
            case "error" -> FallbackUi.ERROR;
            case "warning" -> FallbackUi.WARNING;
            case "success" -> FallbackUi.MINT;
            case "muted" -> 0xFFB4C7DC;
            default -> 0xFFF0F6FF;
        };
    }

    private void line(GuiGraphics g, int y, String line, String role) {
        g.drawString(font, line, (width - font.width(line)) / 2, y, color(role), false);
    }

    private EditBox codeField(int y, String value) {
        EditBox field = field(y, 224, "Код из приложения (6 цифр)");
        field.setMaxLength(6);
        field.setFilter(input -> input.matches("\\d*"));
        field.setValue(value);
        return field;
    }

    private void submit(int y, String label) {
        int w = Math.min(contentWidth(), 224);
        submitLabel = label;
        submitButton = addRenderableWidget(FallbackUi.button(font, text(label), (width - w) / 2, y, w, true, this::send));
        refreshSubmissionControls();
    }

    @Override
    protected void setInitialFocus() {
        if (error || !transportError.isEmpty()) {
            setInitialFocus(retryField());
        } else {
            super.setInitialFocus();
        }
    }

    private EditBox retryField() {
        if (setup) return code;
        if (password.value.isEmpty()) return passwordBox;
        if (confirmationBox != null && confirmation.value.isEmpty()) return confirmationBox;
        if (code != null && (code.getValue().isEmpty() || message.contains("код"))) return code;
        if (confirmationBox != null && message.contains("не совпадают")) return confirmationBox;
        return passwordBox;
    }

    private void send() {
        if (submittedAt >= 0) return;
        submittedAt = Util.getMillis();
        refreshSubmissionControls();
        try {
            submit.accept(List.of(password.value, confirmation.value, code == null ? "" : code.getValue()));
        } catch (RuntimeException sendFailed) {
            // The connection can close while the form is still handling input.
            restoreAfterTransportError("Не удалось отправить запрос. Попробуйте ещё раз.");
        }
    }

    private void refreshSubmissionControls() {
        boolean waiting = submittedAt >= 0;
        submitButton.active = !waiting;
        submitButton.setMessage(text(waiting ? "Проверяем…" : submitLabel));
        if (passwordBox != null) passwordBox.setEditable(!waiting);
        if (confirmationBox != null) confirmationBox.setEditable(!waiting);
        if (code != null) code.setEditable(!waiting);
    }

    private void restoreAfterTransportError(String notice) {
        submittedAt = -1;
        disclosure = Disclosure.HIDDEN;
        transportError = notice;
        rebuildWidgets();
    }

    @Override
    public void tick() {
        if (submittedAt >= 0 && Util.getMillis() - submittedAt >= RESPONSE_TIMEOUT_MS) {
            restoreAfterTransportError("Сервер не ответил. Попробуйте ещё раз.");
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            if (submittedAt >= 0) return true;
            if (getFocused() == null || getFocused() instanceof EditBox) {
                send();
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        FallbackUi.window(graphics, font, width, height, panelTop, contentWidth() + 24, panelHeight,
                title.getString(), error ? FallbackUi.ERROR : FallbackUi.MINT);
        boolean showStatus = submittedAt < 0;
        for (int i = 0; showStatus && i < messageLines.size(); i++) {
            var line = messageLines.get(i);
            graphics.drawString(font, line, (width - font.width(line)) / 2, panelTop + 27 + i * 11,
                    color(error || !transportError.isEmpty() ? "error" : "muted"), false);
        }
        if (!setup) {
            boolean codeError = showStatus && error && message.contains("код");
            label(graphics, passwordBox, "Пароль", showStatus && error && !codeError);
            if (confirmationBox != null) label(graphics, confirmationBox, "Повторите пароль", showStatus && error);
            if (code != null) label(graphics, code, "Код из приложения (6 цифр)", codeError);
            return;
        }
        line(graphics, formTop, "1. Добавьте аккаунт в приложение 2FA", "text");
        if (disclosure == Disclosure.QR && qrScale > 0) {
            drawQr(graphics);
        } else if (disclosure == Disclosure.KEY) {
            line(graphics, qrTop - 1, secret, "text");
        } else {
            line(graphics, qrTop + 2, "Остановите трансляцию экрана.", "warning");
            line(graphics, qrTop + 15, "Никому не показывайте QR и ключ.", "warning");
        }
        int y = code.getY();
        line(graphics, y - 35, copied ? "Ключ в буфере обмена. Очистите его" : "Сохраните ключ в безопасном месте",
                copied ? "success" : "muted");
        line(graphics, y - 24, copied ? "после сохранения ключа." : "для восстановления доступа.", "muted");
        label(graphics, code, "2. Введите код из приложения (6 цифр)", showStatus && error);
    }

    private void label(GuiGraphics g, EditBox box, String label, boolean invalid) {
        g.drawString(font, label, box.getX(), box.getY() - 11, color(invalid ? "error" : "text"), false);
        if (invalid) g.fill(box.getX() - 4, box.getY(), box.getX() - 2, box.getY() + 20, color("error"));
    }

    private void drawQr(GuiGraphics graphics) {
        int size = qr.length * qrScale;
        int x = (width - size) / 2;
        graphics.fill(x - 5, qrTop - 5, x + size + 5, qrTop + size + 5, 0xFFFFFFFF);
        for (int row = 0; row < qr.length; row++) {
            for (int col = 0; col < qr[row].length; col++) {
                if (qr[row][col]) {
                    int left = x + col * qrScale;
                    int top = qrTop + row * qrScale;
                    graphics.fill(left, top, left + qrScale, top + qrScale, 0xFF101010);
                }
            }
        }
    }

    /** Keep password values out of the vanilla field's clipboard and narration. */
    private static final class Mask {
        private String value = "";
        private boolean updating;

        void bind(EditBox box) {
            box.setMaxLength(64);
            box.setValue("•".repeat(value.length()));
            box.setResponder(newValue -> {
                if (updating) return;
                if (newValue.length() < value.length()) {
                    value = value.substring(0, newValue.length());
                } else if (newValue.length() > value.length()) {
                    value += newValue.substring(value.length());
                }
                updating = true;
                box.setValue("•".repeat(newValue.length()));
                updating = false;
            });
        }
    }
}
