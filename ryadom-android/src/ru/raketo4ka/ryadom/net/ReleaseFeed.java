package ru.raketo4ka.ryadom.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;

/** Отдельное соединение с выпусками. Адрес, cookie и ключи ПК сюда не передаются. */
public final class ReleaseFeed {
    private ReleaseFeed() {}
    static final String ROOT = "https://github.com/mrraketa/kompyuter-ryadom/releases/";
    static final int LIMIT = 16 << 20;

    static boolean allowed(URL url) {
        if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null || url.getRef() != null
                || (url.getPort() != -1 && url.getPort() != 443)) return false;
        String host = url.getHost();
        return ("github.com".equals(host) && url.getPath().startsWith("/mrraketa/kompyuter-ryadom/releases/")
                && !url.getPath().contains("..") && !url.getPath().contains("%") && !url.getPath().contains("\\"))
                || "release-assets.githubusercontent.com".equals(host) || "objects.githubusercontent.com".equals(host);
    }

    private static void get(String part, long limit, OutputStream out, Http.Progress progress,
                            MessageDigest digest) throws IOException {
        URL url = new URL(ROOT + part);
        long start = System.nanoTime();
        for (int i = 0; i < 5; i++) {
            if (!allowed(url)) throw new IOException("неверный адрес выпуска");
            HttpsURLConnection conn = (HttpsURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("Accept-Encoding", "identity");
            try {
                int status = conn.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String next = conn.getHeaderField("Location");
                    if (next == null) throw new IOException("нет адреса файла");
                    url = new URL(url, next);
                    continue;
                }
                long size = conn.getContentLengthLong();
                if (status != 200 || size > limit) throw new IOException("GitHub не отдал файл (" + status + ")");
                long got = 0;
                try (InputStream input = conn.getInputStream()) {
                    byte[] buf = new byte[32768];
                    for (int n; (n = input.read(buf)) != -1;) {
                        got += n;
                        if (got > limit || System.nanoTime() - start > 90000000000L)
                            throw new IOException("превышен размер или время загрузки");
                        out.write(buf, 0, n);
                        if (digest != null) digest.update(buf, 0, n);
                        if (progress != null) progress.on(got, limit);
                    }
                }
                if (got == 0 || (size >= 0 && got != size)) throw new IOException("файл скачался не целиком");
                return;
            } finally { conn.disconnect(); }
        }
        throw new IOException("слишком много перенаправлений");
    }

    public static Map<String,Object> latest() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        get("latest/download/clients.json", 4096, out, null, null);
        return parse(new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    static Map<String,Object> parse(String data) throws IOException {
        Map<String,Object> src = Json.obj(data);
        long tag = Json.num(src,"release",0), code = Json.num(src,"android",0), size = Json.num(src,"androidSize",0);
        String sha = Json.str(src,"androidSha","");
        if (tag < 42 || tag > Integer.MAX_VALUE || code < 1 || code > Integer.MAX_VALUE ||
                size < 1 || size > LIMIT || !sha.matches("[a-fA-F0-9]{64}")) throw new IOException("неверное описание выпуска");
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("release", (double)tag);
        result.put("code", (double)code);
        result.put("name", "0." + code);
        result.put("size", (double)size);
        result.put("sha", sha);
        return result;
    }

    public static void download(Map<String,Object> info, OutputStream out, Http.Progress progress) throws IOException {
        long tag = Json.num(info, "release", 0), size = Json.num(info, "size", 0);
        if (tag < 42 || size <= 0 || size > LIMIT) throw new IOException("неверный размер или версия");
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException(e); }
        get("download/pc-" + tag + "/ryadom.apk", size, out, progress, digest);
        StringBuilder hash = new StringBuilder();
        for (byte b : digest.digest()) hash.append(Integer.toHexString((b & 255) | 256).substring(1));
        if (!hash.toString().equalsIgnoreCase(Json.str(info,"sha",""))) throw new IOException("файл не совпал с выпуском");
    }
}
