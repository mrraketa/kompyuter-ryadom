package ru.raketo4ka.ryadom;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Collections;

import ru.raketo4ka.ryadom.net.Http;
import ru.raketo4ka.ryadom.net.Pc;
import ru.raketo4ka.ryadom.net.Url;

/** Читаем только яркость центрального квадрата. Возможен отступ в конце строки камеры. */
final class ScanQr {
    private final QRCodeReader reader = new QRCodeReader();
    private byte[] square;

    String decode(ByteBuffer y, int width, int height, int stride) {
        int size = Math.min(width, height);
        if (size < 32 || size > 4096 || stride < width) return null;
        int start = y.position() + (height - size) / 2 * stride + (width - size) / 2;
        if (start + (long)(size - 1) * stride + size > y.limit()) return null;
        if (square == null || square.length != size * size) square = new byte[size * size];
        for (int row = 0; row < size; row++) {
            y.position(start + row * stride);
            y.get(square, row * size, size);
        }
        PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(square, size, size, 0, 0, size, size, false);
        try {
            return reader.decode(new BinaryBitmap(new HybridBinarizer(source)),
                    Collections.singletonMap(DecodeHintType.TRY_HARDER, Boolean.TRUE)).getText();
        } catch (ReaderException e) {
            return null;
        } finally {
            reader.reset();
        }
    }

    // Обычный QR у ПК содержит HTTP(S)-адрес, у мастера VPS — ссылку приложения.
    // Не запускаем браузер и не передаём исходную строку сторонним приложениям.
    static String[] parse(String text) {
        if (text == null || text.length() > 2048) return null;
        try {
            boolean wrapped = text.startsWith("ryadom://open?");
            URI uri = URI.create(text);
            if (wrapped) {
                String query = uri.getRawQuery();
                if (uri.getRawFragment() != null || query == null || !query.startsWith("u=")
                        || query.contains("&")) return null;
                uri = URI.create(Http.dec(query.substring(2)));
            }
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getRawUserInfo() != null
                    || !("".equals(uri.getRawPath()) || "/".equals(uri.getRawPath()))) return null;
            String fragment = uri.getRawFragment(), query = uri.getRawQuery();
            if (fragment != null && !fragment.matches("k=[A-Za-z0-9_-]{43}")) return null;
            if (query != null && !query.matches("pin=[0-9]{1,12}")) return null;
            Url u = Url.parse(uri.toString());
            if (u.pointsToPhone()) return null;
            return Pc.parseLink("ryadom://open?u=" + Http.enc(u.toString()) + (query == null ? "" : "&" + query));
        } catch (IllegalArgumentException | IOException e) {
            return null;
        }
    }
}
