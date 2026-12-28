package ru.raketo4ka.ryadom.net;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Простой GET поверх своего сокета. Сервер у программы самодельный и отвечает
 * всегда с Content-Length и «Connection: close»; постоянный адрес идёт через
 * роутер, а тот может ответить кусками (chunked) — понимаем и это.
 */
public final class Http {
    private Http() { }

    public interface Progress { void on(long got, long total); }

    public static final class Resp {
        public int code;
        public String status = "";
        public final Map<String, List<String>> headers = new LinkedHashMap<>();
        public byte[] body = new byte[0];

        public String header(String name) {
            List<String> l = headers.get(name.toLowerCase(Locale.ROOT));
            return l == null || l.isEmpty() ? null : l.get(0);
        }

        /** Значение cookie из Set-Cookie, или null. */
        public String cookie(String name) {
            List<String> l = headers.get("set-cookie");
            if (l == null) return null;
            for (String c : l) {
                int semi = c.indexOf(';');
                String kv = semi >= 0 ? c.substring(0, semi) : c;
                int eq = kv.indexOf('=');
                if (eq > 0 && kv.substring(0, eq).trim().equals(name)) return kv.substring(eq + 1).trim();
            }
            return null;
        }

        public String text() { return new String(body, StandardCharsets.UTF_8); }
    }

    public static Resp get(Url u, String path, String token, int timeoutMs) throws IOException {
        return get(u, path, token, timeoutMs, null, null, 4 << 20);
    }

    /** С sink тело пишется туда, а не в память (скачивание обновления). */
    public static Resp get(Url u, String path, String token, int timeoutMs,
                           OutputStream sink, Progress pr, int maxBody) throws IOException {
        return get(u, path, token, timeoutMs, sink, pr, maxBody, null);
    }

    static Resp get(Url u, String path, String token, int timeoutMs,
                    OutputStream sink, Progress pr, int maxBody, Net.Dial dial) throws IOException {
        try (Socket s = Net.open(u, timeoutMs, dial)) {
            StringBuilder rq = new StringBuilder();
            rq.append("GET ").append(path).append(" HTTP/1.1\r\n");
            rq.append("Host: ").append(u.hostHeader()).append("\r\n");
            rq.append("User-Agent: Ryadom/1\r\n");
            rq.append("Accept-Encoding: identity\r\n");
            if (token != null && !token.isEmpty()) rq.append("Cookie: t=").append(token).append("\r\n");
            rq.append("Connection: close\r\n\r\n");
            OutputStream os = s.getOutputStream();
            os.write(rq.toString().getBytes(StandardCharsets.UTF_8));
            os.flush();
            InputStream in = new BufferedInputStream(s.getInputStream(), 65536);
            Resp r = new Resp();
            readHead(in, r);
            readBody(in, r, sink, pr, maxBody);
            return r;
        }
    }

    /** Тело ответа — в память (не больше maxBody) или в sink; chunked и по Content-Length. */
    static void readBody(InputStream in, Resp r, OutputStream sink, Progress pr, long maxBody) throws IOException {
        ByteArrayOutputStream mem = sink == null ? new ByteArrayOutputStream() : null;
        OutputStream out = sink != null ? sink : mem;
        long total = -1;
        String cl = r.header("content-length");
        if (cl != null) {
            try { total = Long.parseLong(cl.trim()); } catch (NumberFormatException ignored) { }
        }
        String te = r.header("transfer-encoding");
        boolean chunked = te != null && te.toLowerCase(Locale.ROOT).contains("chunked");
        long limit = sink != null ? Long.MAX_VALUE : maxBody;
        long got = 0;
        byte[] buf = new byte[65536];
        if (chunked) {
            while (true) {
                String line = readLine(in);
                int semi = line.indexOf(';');
                if (semi >= 0) line = line.substring(0, semi);
                long n;
                try { n = Long.parseLong(line.trim(), 16); }
                catch (NumberFormatException e) { throw new IOException("испорченный ответ"); }
                if (n == 0) {
                    while (!readLine(in).isEmpty()) { /* хвостовые заголовки */ }
                    break;
                }
                while (n > 0) {
                    int k = in.read(buf, 0, (int) Math.min(buf.length, n));
                    if (k < 0) throw new IOException("ответ оборвался");
                    got += k;
                    n -= k;
                    if (got > limit) throw new IOException("ответ слишком большой");
                    out.write(buf, 0, k);
                    if (pr != null) pr.on(got, total);
                }
                readLine(in);
            }
        } else if (r.code != 204 && r.code != 304 && !(r.code >= 100 && r.code < 200)) {
            while (total < 0 || got < total) {
                int want = total < 0 ? buf.length : (int) Math.min(buf.length, total - got);
                int k = in.read(buf, 0, want);
                if (k < 0) {
                    if (total >= 0) throw new IOException("ответ оборвался");
                    break;
                }
                got += k;
                if (got > limit) throw new IOException("ответ слишком большой");
                out.write(buf, 0, k);
                if (pr != null) pr.on(got, total);
            }
        }
        if (mem != null) r.body = mem.toByteArray();
    }

    /** POST с телом без ответа по существу — запись проверки (Diag). Тело ответа не читаем. */
    public static Resp post(Url u, String path, String token, byte[] body, int timeoutMs) throws IOException {
        try (Socket s = Net.open(u, timeoutMs)) {
            StringBuilder rq = new StringBuilder();
            rq.append("POST ").append(path).append(" HTTP/1.1\r\n");
            rq.append("Host: ").append(u.hostHeader()).append("\r\n");
            rq.append("User-Agent: Ryadom/1\r\n");
            rq.append("Content-Type: text/plain; charset=utf-8\r\n");
            rq.append("Content-Length: ").append(body.length).append("\r\n");
            if (token != null && !token.isEmpty()) rq.append("Cookie: t=").append(token).append("\r\n");
            rq.append("Connection: close\r\n\r\n");
            OutputStream os = s.getOutputStream();
            os.write(rq.toString().getBytes(StandardCharsets.UTF_8));
            os.write(body);
            os.flush();
            Resp r = new Resp();
            readHead(new BufferedInputStream(s.getInputStream(), 4096), r);
            r.body = new byte[0];
            return r;
        }
    }

    /** POST с коротким ответом на «Показать мой экран». */
    public static Resp postRead(Url u, String path, String token, byte[] body, int timeoutMs, int maxBody) throws IOException {
        return postRead(u,path,token,body,timeoutMs,maxBody,null);
    }
    static Resp postRead(Url u,String path,String token,byte[] body,int timeoutMs,int maxBody,Net.Dial dial) throws IOException {
        try (Socket s = Net.open(u, timeoutMs,dial)) {
            return postStreams(u,path,token,body,maxBody,s.getInputStream(),s.getOutputStream());
        }
    }
    static Resp postStreams(Url u,String path,String token,byte[] body,int maxBody,InputStream source,OutputStream os) throws IOException {
        return postStreams(u,path,token,body,maxBody,source,os,null);
    }
    static Resp postStreams(Url u,String path,String token,byte[] body,int maxBody,InputStream source,OutputStream os, Exchange.Pipe pipe) throws IOException {
        // Диалог могли закрыть, пока шло соединение. Сам запрос ещё можно отменить.
        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
        StringBuilder rq = new StringBuilder();
        rq.append("POST ").append(path).append(" HTTP/1.1\r\n");
        rq.append("Host: ").append(u.hostHeader()).append("\r\n");
        rq.append("User-Agent: Ryadom/1\r\n");
        rq.append("Accept-Encoding: identity\r\n");
        if("/exchange".equals(path)&&u.tls&&!u.key.isEmpty()&&!Exchange.deviceName.isEmpty())
            rq.append("X-Ryadom-Device: ").append(java.util.Base64.getEncoder().encodeToString(
                    Exchange.deviceName.getBytes(java.nio.charset.StandardCharsets.UTF_8))).append("\r\n");
        rq.append("Content-Type: text/plain; charset=utf-8\r\n");
        rq.append("Content-Length: ").append(body.length).append("\r\n");
        if (token != null && !token.isEmpty()) rq.append("Cookie: t=").append(token).append("\r\n");
        if(pipe!=null)rq.append("Connection: Upgrade\r\nUpgrade: ").append(Exchange.Pipe.PROTOCOL).append("\r\nX-Ryadom-Files: ").append(pipe.files).append("\r\n\r\n");
        else rq.append("Connection: close\r\n\r\n");
        os.write(rq.toString().getBytes(StandardCharsets.UTF_8));
        os.write(body);
        os.flush();
        InputStream in = new BufferedInputStream(source, 4096);
        Resp r = new Resp();
        // Для /pokaz окончательный отказ известен из строки статуса.
        // Даже оборванные после неё заголовки не повод повторять запрос.
        readStatus(in, r);
        if (r.code == 401) return r;
        readHeaders(in, r);
        if(pipe!=null&&r.code==101)pipe.open(r,in,os);
        else readBody(in, r, null, null, maxBody);
        return r;
    }

    /**
     * POST формы (application/x-www-form-urlencoded) без пропуска в Cookie — вход паролем.
     * Ответ читается целиком: нужен Set-Cookie или страница с ошибкой.
     */
    public static Resp postForm(Url u, String path, byte[] body, int timeoutMs, int maxBody) throws IOException {
        try (Socket s = Net.open(u, timeoutMs)) {
            StringBuilder rq = new StringBuilder();
            rq.append("POST ").append(path).append(" HTTP/1.1\r\n");
            rq.append("Host: ").append(u.hostHeader()).append("\r\n");
            rq.append("User-Agent: Ryadom/1\r\n");
            rq.append("Accept-Encoding: identity\r\n");
            rq.append("Content-Type: application/x-www-form-urlencoded\r\n");
            rq.append("Content-Length: ").append(body.length).append("\r\n");
            rq.append("Connection: close\r\n\r\n");
            OutputStream os = s.getOutputStream();
            os.write(rq.toString().getBytes(StandardCharsets.UTF_8));
            os.write(body);
            os.flush();
            InputStream in = new BufferedInputStream(s.getInputStream(), 4096);
            Resp r = new Resp();
            readHead(in, r);
            readBody(in, r, null, null, maxBody);
            return r;
        }
    }

    static void readHead(InputStream in, Resp r) throws IOException {
        readStatus(in, r);
        readHeaders(in, r);
    }

    private static void readStatus(InputStream in, Resp r) throws IOException {
        String first = readLine(in);
        String[] p = first.split(" ", 3);
        if (p.length < 2 || !p[0].startsWith("HTTP/")) throw new IOException("это не ответ HTTP");
        try { r.code = Integer.parseInt(p[1]); }
        catch (NumberFormatException e) { throw new IOException("это не ответ HTTP"); }
        r.status = p.length > 2 ? p[2] : "";
    }

    private static void readHeaders(InputStream in, Resp r) throws IOException {
        int lines = 0;
        while (true) {
            String l = readLine(in);
            if (l.isEmpty()) break;
            if (++lines > 200) throw new IOException("слишком длинный ответ");
            int c = l.indexOf(':');
            if (c <= 0) continue;
            String k = l.substring(0, c).trim().toLowerCase(Locale.ROOT);
            List<String> v = r.headers.get(k);
            if (v == null) {
                v = new ArrayList<>();
                r.headers.put(k, v);
            }
            v.add(l.substring(c + 1).trim());
        }
    }

    /** Строка до \n, без \r. Не длиннее 16 КБ — иначе это не заголовок. */
    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(128);
        while (true) {
            int c = in.read();
            if (c < 0) {
                if (b.size() == 0) throw new IOException("соединение закрылось");
                break;
            }
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new IOException("слишком длинная строка");
        }
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Для строки запроса: всё, кроме латиницы, цифр и -_.~, идёт как %XX (UTF-8). */
    public static String enc(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        StringBuilder o = new StringBuilder(b.length * 3);
        for (byte x : b) {
            int c = x & 0xFF;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~') {
                o.append((char) c);
            } else {
                o.append('%');
                o.append(Character.toUpperCase(Character.forDigit(c >> 4, 16)));
                o.append(Character.toUpperCase(Character.forDigit(c & 15, 16)));
            }
        }
        return o.toString();
    }

    public static String dec(String s) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int h = Character.digit(s.charAt(i + 1), 16), l = Character.digit(s.charAt(i + 2), 16);
                if (h >= 0 && l >= 0) {
                    o.write(h * 16 + l);
                    i += 2;
                    continue;
                }
            }
            if (c == '+') {
                o.write(' ');
                continue;
            }
            byte[] u = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
            o.write(u, 0, u.length);
        }
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }
}
