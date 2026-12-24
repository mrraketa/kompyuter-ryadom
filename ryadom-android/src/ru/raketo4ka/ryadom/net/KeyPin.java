package ru.raketo4ka.ryadom.net;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * Закрепление ключа ПК (vps/PROTOKOL.md, «Отпечаток ключа»): адрес своего сервера (трубы на
 * VPS) приходит из QR вместе с отпечатком ключа ПК — «https://<IP>/#k=<отпечаток>». Такому
 * адресу цепочка сертификатов и имя не важны: принимаем соединение, только если открытый ключ
 * листового сертификата — ровно тот. Даже «настоящий» сертификат от любого центра (его сервер
 * может выпустить себе на свой IP) подменить ПК не даст.
 *
 * Отпечаток — SHA-256 от DER SubjectPublicKeyInfo, base64url без «=» (43 знака). SPKI берём
 * из самого сертификата байт в байт (а не пересобираем из ключа) — так же считает программа
 * для ноутбука и openssl (`x509 -pubkey | pkey -pubin -outform DER | dgst -sha256`).
 *
 * Один экземпляр — на одно соединение: в got остаётся, что прислал тот конец, — по нему
 * Net отличает «ключ не совпал» от прочих сбоев рукопожатия.
 */
public final class KeyPin extends X509ExtendedTrustManager {
    private final String want;
    /** Отпечаток, присланный тем концом; null — до проверки сертификата не дошло. */
    volatile String got;

    KeyPin(String want) { this.want = want; }

    private void check(X509Certificate[] chain) throws CertificateException {
        if (chain == null || chain.length == 0 || chain[0] == null) {
            got = "";
            throw new CertificateException("нет сертификата");
        }
        String k;
        try { k = of(chain[0].getEncoded()); }
        catch (IOException | CertificateEncodingException e) { k = ""; }
        got = k;
        if (!same(k, want)) throw new CertificateException("ключ компьютера не совпал");
    }

    @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException { check(chain); }

    @Override public void checkServerTrusted(X509Certificate[] chain, String authType, Socket s) throws CertificateException { check(chain); }

    @Override public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine e) throws CertificateException { check(chain); }

    // Мы — только клиент: чужие клиентские сертификаты не принимаем вовсе.
    @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException { throw new CertificateException("не для этого"); }

    @Override public void checkClientTrusted(X509Certificate[] chain, String authType, Socket s) throws CertificateException { throw new CertificateException("не для этого"); }

    @Override public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine e) throws CertificateException { throw new CertificateException("не для этого"); }

    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }

    /** Отпечаток ключа из DER сертификата. Не сертификат — IOException. */
    public static String of(byte[] certDer) throws IOException {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(spki(certDer));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("нет SHA-256", e);
        }
    }

    /** Равны ли два отпечатка (за постоянное время; пустой не равен ничему). */
    public static boolean same(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.US_ASCII), b.getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * Отпечаток в обычной записи (base64url без «=», 43 знака) или null, если это не отпечаток.
     * Прощаем «=» в конце и знаки обычного base64 (+ и /) — их мог оставить человек или
     * чужой генератор QR; прочее не угадываем.
     */
    public static String norm(String k) {
        if (k == null) return null;
        String s = k.trim().replace('+', '-').replace('/', '_');
        while (s.endsWith("=")) s = s.substring(0, s.length() - 1);
        if (s.length() != 43) return null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_')) return null;
        }
        byte[] b;
        try { b = Base64.getUrlDecoder().decode(s); } catch (IllegalArgumentException e) { return null; }
        if (b.length != 32) return null;
        // Лишние биты в последнем знаке: другая запись того же числа — берём обычную.
        String n = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        return n.equals(s) ? n : null;
    }

    /** Коротко для журнала: первые 8 знаков отпечатка. */
    public static String brief(String k) {
        if (k == null || k.isEmpty()) return "—";
        return k.length() > 8 ? k.substring(0, 8) + "…" : k;
    }

    // ---------- SubjectPublicKeyInfo из DER сертификата ----------

    /**
     * Certificate ::= SEQUENCE { tbsCertificate SEQUENCE { [0] version OPTIONAL, serialNumber,
     * signature, issuer, validity, subject, subjectPublicKeyInfo, … }, … } — седьмой элемент
     * (шестой без версии) и есть SPKI. Отдаём его TLV целиком, как он лежит в сертификате.
     */
    static byte[] spki(byte[] d) throws IOException {
        if (d == null) throw bad();
        int[] p = { 0 };
        into(d, p, 0x30);                                             // Certificate
        into(d, p, 0x30);                                             // tbsCertificate
        if (p[0] < d.length && (d[p[0]] & 0xFF) == 0xA0) over(d, p);  // [0] version
        for (int i = 0; i < 5; i++) over(d, p);                       // serial, signature, issuer, validity, subject
        int from = p[0];
        int n = into(d, p, 0x30);                                     // subjectPublicKeyInfo
        return Arrays.copyOfRange(d, from, p[0] + n);
    }

    private static IOException bad() { return new IOException("это не сертификат X.509"); }

    /** Войти в элемент с тегом tag: p встаёт на его содержимое, вернуть длину содержимого. */
    private static int into(byte[] d, int[] p, int tag) throws IOException {
        if (p[0] >= d.length || (d[p[0]] & 0xFF) != tag) throw bad();
        p[0]++;
        int n = len(d, p);
        if (n > d.length - p[0]) throw bad();
        return n;
    }

    /** Перешагнуть элемент целиком (теги в tbsCertificate однобайтные). */
    private static void over(byte[] d, int[] p) throws IOException {
        if (p[0] >= d.length || (d[p[0]] & 0x1F) == 0x1F) throw bad();
        p[0]++;
        int n = len(d, p);
        if (n > d.length - p[0]) throw bad();
        p[0] += n;
    }

    private static int len(byte[] d, int[] p) throws IOException {
        if (p[0] >= d.length) throw bad();
        int b = d[p[0]++] & 0xFF;
        if (b < 0x80) return b;
        int k = b & 0x7F;
        // 0 — «неопределённая длина» (в DER её нет), больше трёх байт — не сертификат.
        if (k == 0 || k > 3) throw bad();
        int n = 0;
        for (int i = 0; i < k; i++) {
            if (p[0] >= d.length) throw bad();
            n = (n << 8) | (d[p[0]++] & 0xFF);
        }
        return n;
    }
}
