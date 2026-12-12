package com.minezone.auth.client;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.util.EnumMap;
import java.util.Map;

/**
 * Генерация QR-кода для otpauth:// URI (ZXing встроена в мод через Jar-in-Jar).
 */
public final class QrUtil {
    private QrUtil() {
    }

    public static BitMatrix generate(String text) {
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(EncodeHintType.MARGIN, 2);
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            return new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints);
        } catch (Throwable e) {
            // NoClassDefFoundError тоже ловим: если zxing не оказалось на клиенте —
            // вернём null, а экран покажет секретный ключ для ручного ввода.
            return null;
        }
    }
}
