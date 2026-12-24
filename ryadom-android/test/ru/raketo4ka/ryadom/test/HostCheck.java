package ru.raketo4ka.ryadom.test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

import ru.raketo4ka.ryadom.net.Kabel;
import ru.raketo4ka.ryadom.net.Url;

/**
 * Петля без Tailscale (24.11.2026, решение владельца: чужой сервис убран из
 * программы). Раньше с петли приходил Tailscale Funnel — интернет с заголовками
 * посредника и именем *.ts.net в Host, и такие запросы пускались. Теперь:
 *   - петля с чужим именем в Host — 421, с заголовками посредника и без;
 *   - петля с заголовками посредника и своим именем — 403 до всего остального:
 *     ни страницы кода, ни замка перебора, ни проверки кабеля;
 *   - кабель (петля без заголовков) — как раньше: /stat с пропуском, /kabel, /auth.
 * Против проверочной копии (--port N, без --loop-home), только петля. Пропуск
 * читается из pin.txt копии (вторая строка) и не печатается.
 *   javac -d out src/ru/raketo4ka/ryadom/net/*.java test/.../HostCheck.java
 *   java -cp out ru.raketo4ka.ryadom.test.HostCheck <порт> <pin.txt копии>
 */
public final class HostCheck {
    static int fails;

    static void ok(boolean c, String what) {
        System.out.println((c ? "  ДА   " : "  НЕТ  ") + what);
        if (!c) fails++;
    }

    /** Сырой GET на 127.0.0.1:port с заданными строками заголовка; код ответа или -1. */
    static int get(int port, String path, String... headers) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            s.setSoTimeout(8000);
            StringBuilder r = new StringBuilder("GET ").append(path).append(" HTTP/1.1\r\n");
            for (String h : headers) r.append(h).append("\r\n");
            r.append("Connection: close\r\n\r\n");
            OutputStream out = s.getOutputStream();
            out.write(r.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = s.getInputStream();
            StringBuilder line = new StringBuilder();
            for (int ch; (ch = in.read()) >= 0 && ch != '\n'; ) line.append((char) ch);
            String[] p = line.toString().trim().split(" ");
            return p.length >= 2 ? Integer.parseInt(p[1]) : -1;
        } catch (IOException | NumberFormatException e) {
            return -1;
        }
    }

    public static void main(String[] a) throws Exception {
        int port = Integer.parseInt(a[0]);
        List<String> pinTxt = Files.readAllLines(Paths.get(a[1]), StandardCharsets.UTF_8);
        String token = pinTxt.get(1).trim();
        String own = "Host: 127.0.0.1:" + port;
        String ck = "Cookie: t=" + token;
        String ts = "Host: pc.tail1234.ts.net";
        String xff = "X-Forwarded-For: 203.0.113.7";

        System.out.println("== кабель и сам компьютер: петля без заголовков посредника");
        int c = get(port, "/stat", own, ck);
        ok(c == 200, "своё имя, пропуск → /stat " + c + " (ждали 200)");
        c = get(port, "/auth", own);
        ok(c == 200, "/auth без пропуска → " + c + " (ждали 200)");
        Url u = Url.parse("http://127.0.0.1:" + port);
        String mark = "";
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            s.setSoTimeout(5000);
            s.getOutputStream().write(("GET /test-kabel HTTP/1.1\r\n" + own + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            byte[] buf = new byte[4096];
            int n, got = 0;
            InputStream in = s.getInputStream();
            while ((n = in.read(buf, got, buf.length - got)) > 0) got += n;
            String resp = new String(buf, 0, got, StandardCharsets.UTF_8);
            int b = resp.indexOf("\r\n\r\n");
            if (resp.startsWith("HTTP/1.1 200") && b > 0) mark = resp.substring(b + 4).trim();
        } catch (IOException ignored) { }
        ok(mark.length() == 32, "/test-kabel выдал метку кабеля (" + mark.length() + " знаков)");
        ok(mark.length() == 32 && Kabel.check(u, mark, 3000), "/kabel: метка подтверждена — проверка кабеля работает");

        System.out.println("== петля с чужим именем в Host → 421");
        c = get(port, "/stat", ts, ck);
        ok(c == 421, "Host *.ts.net без заголовков, с пропуском → " + c + " (ждали 421)");
        c = get(port, "/stat", ts, ck, xff, "X-Forwarded-Proto: https", "X-Forwarded-Host: pc.tail1234.ts.net",
                "Tailscale-Funnel-Request: ?1");
        ok(c == 421, "Host *.ts.net с заголовками Funnel, с пропуском → " + c + " (ждали 421; раньше пускался)");
        c = get(port, "/", ts, xff);
        ok(c == 421, "Host *.ts.net с X-Forwarded-For, страница кода → " + c + " (ждали 421)");

        System.out.println("== петля со своим именем, но с заголовками посредника → 403");
        c = get(port, "/stat", own, ck, xff);
        ok(c == 403, "X-Forwarded-For и верный пропуск, /stat → " + c + " (ждали 403; раньше 200)");
        c = get(port, "/stat", own, ck, "Tailscale-Funnel-Request: ?1");
        ok(c == 403, "заголовок Tailscale-*, /stat → " + c + " (ждали 403)");
        c = get(port, "/?pin=000000", own, "X-Real-IP: 203.0.113.7");
        ok(c == 403, "X-Real-IP, ввод кода → " + c + " (ждали 403: ни страницы кода, ни замка)");
        c = get(port, "/kabel?c=00000000111111112222222233333333", own, xff);
        ok(c == 403, "X-Forwarded-For, /kabel → " + c + " (ждали 403)");
        c = get(port, "/app.json", own, "Forwarded: for=203.0.113.7");
        ok(c == 403, "Forwarded, /app.json без входа → " + c + " (ждали 403)");

        System.out.println("== после отказов кабель по-прежнему жив");
        c = get(port, "/stat", own, ck);
        ok(c == 200, "своё имя, пропуск → /stat " + c + " (ждали 200)");

        System.out.println(fails == 0 ? "ИТОГ: всё прошло" : "ИТОГ: не прошло проверок: " + fails);
        System.exit(fails == 0 ? 0 : 1);
    }
}
