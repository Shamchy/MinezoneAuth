package com.minezone.auth.client;

import com.google.zxing.common.BitMatrix;
import com.minezone.auth.AuthPayloads;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

public class AuthScreen extends Screen {
    private final String mode;
    private final String message;
    private final String secret;

    private EditBox passwordBox;
    private EditBox confirmBox;
    private EditBox codeBox;
    private BitMatrix qr;
    private int qrTop;

    private String passwordText = "";
    private String confirmText = "";
    private boolean updatingPassword = false;
    private boolean updatingConfirm = false;

    public AuthScreen(AuthPayloads.State state) {
        super(Component.literal("Minezone — вход"));
        this.mode = state.mode();
        this.message = state.message();
        this.secret = state.secret();
    }

    @Override
    protected void init() {
        int cx = this.width / 2;
        int top = this.height / 2 - 90;

        StringWidget title = new StringWidget(cx - 150, top, 300, 16,
                Component.literal(mode.equals("SHOW_2FA") ? "§6Двухфакторная защита (2FA)" : "§6Вход в аккаунт"), this.font);
        addRenderableWidget(title);
        top += 24;

        if (!message.isEmpty()) {
            StringWidget msg = new StringWidget(cx - 200, top, 400, 16, Component.literal("§f" + message), this.font);
            addRenderableWidget(msg);
            top += 20;
        }

        if (mode.equals("SHOW_2FA")) {
            qr = QrUtil.generate(buildOtpAuthUri(secret));
            if (qr == null) {
                StringWidget noQr = new StringWidget(cx - 200, top, 400, 12,
                        Component.literal("§eQR не отобразился — введите секретный ключ вручную (Authenticator → «Ввести ключ настройки»)"), this.font);
                addRenderableWidget(noQr);
                top += 16;
            }
            top += 4;
            int qrSize = qr != null ? Math.max(2, 140 / qr.getWidth()) * qr.getWidth() : 140;
            qrTop = top;
            top += qrSize + 12;

            EditBox secretBox = new EditBox(this.font, cx - 150, top, 300, 20, Component.literal("Секретный ключ (запасной вариант)"));
            secretBox.setValue(secret);
            secretBox.setEditable(false);
            addRenderableWidget(secretBox);
            top += 28;

            StringWidget hint = new StringWidget(cx - 200, top, 400, 12,
                    Component.literal("§7Google Authenticator → + → Сканировать QR-код"), this.font);
            addRenderableWidget(hint);
            top += 14;

            StringWidget hint2 = new StringWidget(cx - 200, top, 400, 12,
                    Component.literal("§7Ключ сохраните на всякий случай! Без него вход будет невозможен."), this.font);
            addRenderableWidget(hint2);
            top += 20;

            codeBox = new EditBox(this.font, cx - 100, top, 200, 20, Component.literal("Код из приложения (6 цифр)"));
            codeBox.setMaxLength(6);
            codeBox.setFilter(s -> s == null || s.matches("\\d*"));
            addRenderableWidget(codeBox);
            top += 30;

            Button done = Button.builder(Component.literal("§aПодтвердить код"), b -> this.submit())
                    .bounds(cx - 100, top, 200, 20).build();
            addRenderableWidget(done);
            return;
        }

        passwordBox = new EditBox(this.font, cx - 100, top, 200, 20, Component.literal("Пароль"));
        passwordBox.setMaxLength(64);
        passwordBox.setResponder(this::onPasswordChanged);
        addRenderableWidget(passwordBox);
        top += 28;

        if (mode.equals("REGISTER")) {
            confirmBox = new EditBox(this.font, cx - 100, top, 200, 20, Component.literal("Повторите пароль"));
            confirmBox.setMaxLength(64);
            confirmBox.setResponder(this::onConfirmChanged);
            addRenderableWidget(confirmBox);
            top += 28;
        }

        if (mode.equals("LOGIN_2FA")) {
            codeBox = new EditBox(this.font, cx - 100, top, 200, 20, Component.literal("Код из приложения (6 цифр)"));
            codeBox.setMaxLength(6);
            codeBox.setFilter(s -> s == null || s.matches("\\d*"));
            addRenderableWidget(codeBox);
            top += 28;
        }

        String label = mode.equals("REGISTER") ? "Зарегистрироваться" : "Войти";
        Button submit = Button.builder(Component.literal("§a" + label), b -> this.submit())
                .bounds(cx - 100, top + 4, 200, 20).build();
        addRenderableWidget(submit);
    }

    private void onPasswordChanged(String v) {
        if (updatingPassword) return;
        if (v.length() < passwordText.length()) {
            passwordText = passwordText.substring(0, Math.max(0, v.length()));
        } else if (v.length() > passwordText.length()) {
            passwordText += v.substring(passwordText.length());
        }
        updatingPassword = true;
        passwordBox.setValue("•".repeat(v.length()));
        updatingPassword = false;
    }

    private void onConfirmChanged(String v) {
        if (updatingConfirm) return;
        if (v.length() < confirmText.length()) {
            confirmText = confirmText.substring(0, Math.max(0, v.length()));
        } else if (v.length() > confirmText.length()) {
            confirmText += v.substring(confirmText.length());
        }
        updatingConfirm = true;
        confirmBox.setValue("•".repeat(v.length()));
        updatingConfirm = false;
    }

    private void submit() {
        String pass = passwordText;
        String conf = confirmText;
        String code = codeBox != null ? codeBox.getValue() : "";
        String m = mode.equals("SHOW_2FA") ? "VERIFY_2FA" : mode;
        PacketDistributor.sendToServer(new AuthPayloads.Submit(m, pass, conf, code));
    }

    private String buildOtpAuthUri(String secret) {
        String name = "Player";
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.getUser() != null && mc.getUser().getName() != null && !mc.getUser().getName().isBlank()) {
                name = mc.getUser().getName();
            }
        } catch (Exception ignored) {
        }
        return "otpauth://totp/Minezone:" + name + "?secret=" + secret + "&issuer=Minezone&digits=6&period=30";
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g, mouseX, mouseY, partialTick);
        super.render(g, mouseX, mouseY, partialTick);
        if (qr != null) {
            int dim = qr.getWidth();
            int scale = Math.max(2, 140 / dim);
            int size = scale * dim;
            int x = this.width / 2 - size / 2;
            int y = qrTop;
            g.fill(x - 6, y - 6, x + size + 6, y + size + 6, 0xFFFFFFFF);
            for (int i = 0; i < dim; i++) {
                for (int j = 0; j < dim; j++) {
                    if (qr.get(i, j)) {
                        g.fill(x + i * scale, y + j * scale, x + (i + 1) * scale, y + (j + 1) * scale, 0xFF101010);
                    }
                }
            }
        }
    }
}
