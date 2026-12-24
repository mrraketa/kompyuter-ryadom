package ru.raketo4ka.ryadom.test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;

import ru.raketo4ka.ryadom.net.Api;
import ru.raketo4ka.ryadom.net.AuthException;
import ru.raketo4ka.ryadom.net.Http;
import ru.raketo4ka.ryadom.net.KeyMismatchException;
import ru.raketo4ka.ryadom.net.Url;

/**
 * Вход по логину и паролю — сторона телефона (net/Api), на настольной Java.
 * Без программы на ПК: подставной ПК на петле (обычный и TLS с ключом из keytool) отвечает на
 * /auth и /login, проверка смотрит, что именно пришло: способ из /auth читается (и старый
 * ответ без него — «Код»), вход паролем — POST /login, пароль и логин только в теле, в строке
 * запроса и заголовках их нет, пропуск из Set-Cookie, ошибка — текст из <div class='e'>,
 * через адрес с отпечатком (#k=) чужой ключ отвергается раньше, чем уйдёт хоть байт с паролем.
 * С папкой копии — ещё и вживую: копия в способе «Логин и пароль», «телефон» входит сквозь
 * подставную трубу (VpsCheck) по адресу https://127.0.0.1:<порт клиентов>/#k=<отпечаток ПК>;
 * с --win <exe проверки ноутбука> — то же для программы ноутбука (ryadom-windows\test\ParolCheck.cs).
 *   javac -encoding UTF-8 -d out src/ru/raketo4ka/ryadom/net/*.java test/.../VpsCheck.java test/.../ParolCheck.java test/.../ParolKlientCheck.java
 *   java -Dryadom.test.ephemeral=true -cp out ru.raketo4ka.ryadom.test.ParolKlientCheck [<папка копии> <порт> [--win <ParolCheck.exe>]]
 */
public final class ParolKlientCheck {
    static int fails;

    static void ok(boolean c, String what) {
        System.out.println((c ? "  ДА   " : "  НЕТ  ") + what);
        if (!c) fails++;
    }

    /** Что пришло на подставной ПК. */
    static final class Got {
        String line = "", head = "", body = "";
        Map<String, String> form = new LinkedHashMap<>();
    }

    /** Подставной ПК: /auth — заданный JSON, /login — пропуск на «верный» пароль, иначе страница с ошибкой. */
    static final class Fake implements AutoCloseable {
        final ServerSocket ss;
        final String pin;
        final List<Got> got = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger conns = new AtomicInteger();
        volatile String authJson = "{\"mode\":\"pin\",\"home\":false,\"login\":\"password\"}";
        volatile int authStatus = 200;
        static final String TOK = "0123456789abcdef0123456789abcdef";

        Fake(ServerSocket s) { this(s, null); }

        Fake(ServerSocket s, String pin) {
            ss = s;
            this.pin = pin;
            Thread t = new Thread(this::loop);
            t.setDaemon(true);
            t.start();
        }

        int port() { return ss.getLocalPort(); }

        void loop() {
            while (true) {
                Socket c;
                try { c = ss.accept(); } catch (IOException e) { return; }
                conns.incrementAndGet();
                Thread t = new Thread(() -> serve(c));
                t.setDaemon(true);
                t.start();
            }
        }

        /** Только для имитатора VPS. До верной подписи не читаем ни /auth, ни форму входа. */
        boolean verify(InputStream in, OutputStream out) throws IOException, GeneralSecurityException {
            if (!Arrays.equals(in.readNBytes(8), "\0RYAPP1\n".getBytes(StandardCharsets.US_ASCII))) return false;
            byte[] nonce = new byte[32];
            new SecureRandom().nextBytes(nonce);
            out.write(nonce);
            out.flush();
            byte[] proof = in.readNBytes(512);
            if (proof.length != 512) return false;
            BigInteger n = new BigInteger(1, proof, 0, 256);
            if (n.bitLength() != 2048) return false;
            Signature check = Signature.getInstance("SHA256withRSA");
            check.initVerify(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, BigInteger.valueOf(65537))));
            check.update(("Ryadom/VPS/1\n" + pin + "\n").getBytes(StandardCharsets.US_ASCII));
            check.update(nonce);
            return check.verify(proof, 256, 256);
        }

        void serve(Socket c) {
            try (Socket s = c) {
                s.setSoTimeout(5000);
                InputStream in = s.getInputStream();
                if (pin != null && !verify(in, s.getOutputStream())) return;
                ByteArrayOutputStream h = new ByteArrayOutputStream();
                int st = 0;
                for (int ch; (ch = in.read()) >= 0; ) {
                    h.write(ch);
                    st = (ch == '\n') ? st + 1 : (ch == '\r' ? st : 0);
                    if (st == 2) break;
                }
                Got g = new Got();
                g.head = h.toString(StandardCharsets.UTF_8.name());
                g.line = g.head.split("\r?\n")[0];
                int len = 0;
                for (String l : g.head.split("\r?\n"))
                    if (l.toLowerCase(Locale.ROOT).startsWith("content-length:")) len = Integer.parseInt(l.substring(15).trim());
                byte[] b = in.readNBytes(len);
                g.body = new String(b, StandardCharsets.UTF_8);
                for (String kv : g.body.split("&")) {
                    int e = kv.indexOf('=');
                    if (e > 0) g.form.put(kv.substring(0, e), Http.dec(kv.substring(e + 1)));
                }
                got.add(g);
                String path = g.line.split(" ").length > 1 ? g.line.split(" ")[1] : "";
                String resp;
                if (path.equals("/auth")) {
                    byte[] j = authJson.getBytes(StandardCharsets.UTF_8);
                    resp = "HTTP/1.1 " + authStatus + " Test\r\nContent-Type: application/json\r\nContent-Length: " + j.length + "\r\nConnection: close\r\n\r\n" + authJson;
                } else if (path.equals("/login") && g.line.startsWith("POST ") && "верный пароль 1".equals(g.form.get("p"))) {
                    resp = "HTTP/1.1 302 Found\r\nLocation: /\r\nSet-Cookie: t=" + TOK + "; Path=/; HttpOnly\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                } else {
                    String html = "<!doctype html><title>Вход</title><div class='e'>Неверный логин или пароль</div>";
                    byte[] hb = html.getBytes(StandardCharsets.UTF_8);
                    resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + hb.length + "\r\nConnection: close\r\n\r\n" + html;
                }
                OutputStream out = s.getOutputStream();
                out.write(resp.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException | GeneralSecurityException ignored) {
            }
        }

        Got last() { synchronized (got) { return got.isEmpty() ? null : got.get(got.size() - 1); } }

        @Override public void close() { try { ss.close(); } catch (IOException ignored) { } }
    }

    static Url url(String s) {
        try { return Url.parse(s); } catch (IOException e) { throw new RuntimeException(e); }
    }

    public static void main(String[] a) throws Exception {
        if (!Boolean.getBoolean("ryadom.test.ephemeral"))
            throw new IllegalArgumentException("Для проверки на петле укажите -Dryadom.test.ephemeral=true");
        bezPK();
        if (a.length >= 2) {
            String win = null;
            for (int i = 2; i + 1 < a.length; i++) if (a[i].equals("--win")) win = a[i + 1];
            vzhivuyu(Paths.get(a[0]).toAbsolutePath(), Integer.parseInt(a[1]), win);
        }
        System.out.println(fails == 0 ? "ИТОГ: всё сошлось" : "ИТОГ: не сошлось " + fails);
        System.exit(fails == 0 ? 0 : 1);
    }

    static void bezPK() throws Exception {
        System.out.println("== /auth: способ входа");
        try (Fake f = new Fake(new ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress()))) {
            Url u = url("http://127.0.0.1:" + f.port());
            Api.AuthInfo ai = Api.auth(u);
            ok("password".equals(ai.login) && ai.password() && !ai.both() && !ai.totp(), "{login:password} → login=" + ai.login + ", пароль нужен, код нет");
            f.authJson = "{\"mode\":\"totp\",\"home\":false,\"login\":\"both\"}";
            ai = Api.auth(u);
            ok("both".equals(ai.login) && ai.password() && ai.both() && ai.totp(), "{mode:totp, login:both} → login=" + ai.login + ", нужны и пароль, и код из аутентификатора");
            f.authJson = "{\"mode\":\"totp\",\"home\":true}";
            ai = Api.auth(u);
            ok("code".equals(ai.login) && !ai.password() && ai.totp() && ai.home, "прежний ответ без login → «Код» (старая программа на ПК): login=" + ai.login);
            f.authJson = "{\"mode\":\"pin\",\"home\":false,\"login\":\"что-то новое\"}";
            expectNoAuth(u, "Неизвестный способ входа не запрашивает постоянный код");
            f.authJson = "{}";
            expectNoAuth(u, "Пустой ответ не запрашивает постоянный код");
            f.authJson = "<html>Service unavailable</html>";
            expectNoAuth(u, "HTML ошибки не запрашивает постоянный код");
            f.authJson = "<form><input name='pin'></form>";
            ok("pin".equals(Api.auth(u).mode), "Старая страница с полем pin");
            f.authStatus = 401;
            ai = Api.auth(u);
            ok("pin".equals(ai.mode) && !ai.home, "старый ПК без /auth по прямому адресу по-прежнему просит код");
            f.authStatus = 200;

            System.out.println("== вход паролем: POST /login, пароль только в теле");
            String tok = Api.loginPass(u, "Хозяин", "верный пароль 1", "123456", "Pixel 7", "fedcba9876543210fedcba9876543210");
            Got g = f.last();
            ok(Fake.TOK.equals(tok), "пропуск из Set-Cookie: " + (Fake.TOK.equals(tok) ? "получен" : tok));
            ok(g != null && g.line.startsWith("POST /login ") && !g.line.contains("?"), "строка запроса: «" + (g == null ? "" : g.line) + "»");
            ok(g != null && !g.head.contains("верный") && !g.head.contains(Http.enc("верный пароль 1")) && !g.head.contains("Хозяин") && !g.head.contains(Http.enc("Хозяин")),
               "в строке запроса и заголовках нет ни пароля, ни логина");
            ok(g != null && g.head.toLowerCase(Locale.ROOT).contains("content-type: application/x-www-form-urlencoded"), "тело — форма (application/x-www-form-urlencoded)");
            ok(g != null && "Хозяин".equals(g.form.get("u")) && "верный пароль 1".equals(g.form.get("p")) && "123456".equals(g.form.get("pin"))
               && "Pixel 7".equals(g.form.get("n")) && "fedcba9876543210fedcba9876543210".equals(g.form.get("t")),
               "в теле u, p, pin, n, t: " + (g == null ? "" : g.form.keySet()));
            ok(g != null && !g.head.contains("Cookie: t="), "прежний пропуск — в теле (t), не в Cookie");
            Api.loginPass(u, "Хозяин", "верный пароль 1", null, "Pixel 7", null);
            g = f.last();
            ok(g != null && !g.form.containsKey("pin") && !g.form.containsKey("t"), "без кода и прежнего пропуска — полей pin и t нет: " + (g == null ? "" : g.form.keySet()));
            try {
                Api.loginPass(u, "Хозяин", "неверный", null, "Pixel 7", null);
                ok(false, "неверный пароль — AuthException");
            } catch (AuthException e) {
                ok("Неверный логин или пароль".equals(e.getMessage()) && !e.locked, "неверный пароль → AuthException «" + e.getMessage() + "»");
            }
        }

        System.out.println("== через адрес с отпечатком (#k=): ключ сверяется до пароля");
        Path work = Files.createTempDirectory("parolklient");
        KeyStore ks1 = key(work, "pc1"), ks2 = key(work, "pc2");
        String k1 = VpsCheck.pinOf(ks1.getCertificate("pc")), k2 = VpsCheck.pinOf(ks2.getCertificate("pc"));
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks1, "ryadomtest".toCharArray());
        SSLContext sc = SSLContext.getInstance("TLS");
        sc.init(kmf.getKeyManagers(), null, null);
        SSLServerSocket tss = (SSLServerSocket) sc.getServerSocketFactory().createServerSocket();
        tss.bind(new InetSocketAddress("127.0.0.1", 0));
        try (Fake f = new Fake(tss, k1)) {
            Url good = url("https://127.0.0.1:" + f.port() + "/#k=" + k1), bad = url("https://127.0.0.1:" + f.port() + "/#k=" + k2);
            Api.AuthInfo ai = Api.auth(good);
            ok("password".equals(ai.login), "/auth по TLS с верным отпечатком → login=" + ai.login);
            for (String invalid : new String[] {"<html>ошибка</html>", "{}", "{\"mode\":\"other\",\"home\":false}",
                    "{\"mode\":\"totp\",\"home\":true}", "{\"mode\":\"pin\",\"home\":false,\"login\":\"other\"}"}) {
                f.authJson = invalid;
                expectNoAuth(good, "VPS: некорректный /auth не открывает вход");
            }
            f.authJson = "{\"mode\":\"totp\",\"home\":false,\"login\":\"code\"}";
            f.authStatus = 503;
            expectNoAuth(good, "VPS: HTTP 503 не должен превращаться в запрос кода");
            f.authStatus = 200;
            ai = Api.auth(good);
            ok(ai.totp() && !ai.home && !ai.password(), "после восстановления VPS нужен код из аутентификатора");
            String closed;
            try (ServerSocket offline = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
                closed = "http://127.0.0.1:" + offline.getLocalPort();
            }
            try {
                Api.findLogin(new String[]{null, "", closed});
                ok(false, "без соединения не запрашивать код");
            } catch (IOException e) {
                ok(!(e instanceof KeyMismatchException), "без соединения не запрашивать код");
            }
            Api.LoginTarget selected = Api.findLogin(new String[]{closed, good.toString()});
            ok(selected.info.totp() && selected.url.key.equals(k1), "после отказа первого адреса найден рабочий VPS");
            String[] submit = selected.forSubmit(new String[]{closed,good.toString()});
            ok(submit.length==1 && good.toString().equals(submit[0]), "Код получает только ответивший адрес");
            ok(selected.forSubmit(new String[]{bad.toString()}).length==0, "Не отправляем код при смене ключа");
            ok(good.pointsToPhone() && url("https://[::1]:9443").pointsToPhone()
                    && url("http://localhost").pointsToPhone() && !url("https://192.168.1.2").pointsToPhone(),
                    "Локальный QR распознаётся до входа, домашняя сеть доступна");
            try {
                Api.findLogin(new String[]{bad.toString(), closed});
                ok(false, "ошибка ключа важнее сбоя сети");
            } catch (KeyMismatchException e) {
                ok(true, "ошибка ключа важнее сбоя сети");
            }
            String tok = Api.loginPass(good, "Хозяин", "верный пароль 1", null, "Pixel 7", null);
            ok(Fake.TOK.equals(tok), "вход паролем по TLS с верным отпечатком → пропуск " + (Fake.TOK.equals(tok) ? "получен" : tok));
            int before = f.got.size();
            try {
                Api.loginPass(bad, "Хозяин", "верный пароль 1", null, "Pixel 7", null);
                ok(false, "чужой отпечаток — отказ");
            } catch (KeyMismatchException e) {
                ok(true, "чужой отпечаток → KeyMismatchException");
            } catch (IOException e) {
                ok(false, "чужой отпечаток → " + e.getClass().getSimpleName() + ": " + e.getMessage() + " (ждали KeyMismatchException)");
            }
            VpsCheck.sleep(300);
            ok(f.got.size() == before, "подставной ПК с чужим ключом не получил запроса (пароля): " + (f.got.size() - before));
        }
    }

    static void expectNoAuth(Url u, String what) throws Exception {
        try {
            Api.findLogin(new String[]{u.toString()});
            ok(false, what);
        } catch (IOException e) {
            ok(!(e instanceof KeyMismatchException), what);
        }
    }

    static KeyStore key(Path work, String name) throws Exception {
        Path p12 = work.resolve(name + ".p12");
        work.toFile().deleteOnExit();
        p12.toFile().deleteOnExit();
        String keytool = Paths.get(System.getProperty("java.home"), "bin", "keytool").toString();
        Process kt = new ProcessBuilder(keytool, "-genkeypair", "-alias", "pc", "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=" + name, "-validity", "3", "-storetype", "PKCS12", "-keystore", p12.toString(),
                "-storepass", "ryadomtest", "-keypass", "ryadomtest").redirectErrorStream(true).start();
        kt.getInputStream().readAllBytes();
        kt.waitFor();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(p12)) { ks.load(in, "ryadomtest".toCharArray()); }
        Files.deleteIfExists(p12);
        return ks;
    }

    // ---------- вживую: копия ПК в способе «Логин и пароль», телефон сквозь трубу ----------
    static void vzhivuyu(Path dir, int port, String win) throws Exception {
        System.out.println("== вживую: копия ПК, способ «Логин и пароль», телефон и ноутбук сквозь трубу с ключом ПК");
        if (!dir.toString().toLowerCase(Locale.ROOT).contains("ryadom-stend")) { ok(false, "папка копии не в ryadom-stend"); return; }
        Path exe = dir.resolve("srv.exe"), txt = dir.resolve("txt"), jr = txt.resolve("start.txt");
        Files.createDirectories(txt);
        int pcPort = 18371, cliPort = 18372;
        Path work = Files.createTempDirectory("parolklient-r");
        KeyStore ks = key(work, "relay");
        String relayPin = VpsCheck.pinOf(ks.getCertificate("pc"));
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "ryadomtest".toCharArray());
        SSLContext rctx = SSLContext.getInstance("TLS");
        rctx.init(kmf.getKeyManagers(), null, null);
        byte[] sb = new byte[32];
        new SecureRandom().nextBytes(sb);
        String secret = VpsCheck.hex(sb);
        VpsCheck.Relay r = new VpsCheck.Relay(rctx, pcPort, cliPort, secret);
        r.start();
        Files.write(txt.resolve("vps.txt"), ("host=" + VpsCheck.HOST + "\r\nport=" + pcPort + "\r\npin=" + relayPin +
                "\r\nsecret=" + secret + "\r\n").getBytes(StandardCharsets.UTF_8));
        ParolCheck.writeParol(txt, "password", ParolCheck.LOGIN, ParolCheck.PASS);
        Files.deleteIfExists(txt.resolve("devices.txt"));
        int c0 = r.ctrlN.get();
        long mark = VpsCheck.size(jr);
        Process pc = ParolCheck.start(exe, dir, port, false);
        try {
            ok(ParolCheck.tunnel(r, c0), "труба поднялась");
            String pcKey = VpsCheck.pcPin(jr, mark, 5000);
            ok(pcKey != null, "отпечаток ключа ПК из журнала: " + pcKey);
            if (pcKey == null) return;
            r.ipFor.clear();
            Url u = url("https://127.0.0.1:" + cliPort + "/#k=" + pcKey);
            Api.AuthInfo ai = Api.auth(u);
            ok("password".equals(ai.login) && !ai.home, "телефон: /auth через трубу → login=" + ai.login + ", home=" + ai.home);
            String tok = Api.loginPass(u, ParolCheck.LOGIN, ParolCheck.PASS, null, "ParolKlientCheck", null);
            ok(tok != null && tok.matches("[0-9a-f]{32}"), "телефон: вход паролем через трубу → пропуск получен");
            ok(Api.tokenOk(u, tok), "телефон: пропуск действует (/stat 200)");
            try {
                Api.loginPass(u, ParolCheck.LOGIN, ParolCheck.WRONG, null, "ParolKlientCheck", null);
                ok(false, "телефон: неверный пароль — отказ");
            } catch (AuthException e) {
                ok(true, "телефон: неверный пароль → «" + e.getMessage() + "»");
            }
            try {
                Api.login(u, ParolCheck.pinTxt(txt)[0], "ParolKlientCheck", null);
                ok(false, "телефон: прежний вход кодом при способе «Логин и пароль» — отказ");
            } catch (AuthException e) {
                ok(true, "телефон: вход кодом (как старое приложение) → «" + e.getMessage() + "»");
            }
            Url bad = url("https://127.0.0.1:" + cliPort + "/#k=" + relayPin);
            try {
                Api.loginPass(bad, ParolCheck.LOGIN, ParolCheck.PASS, null, "ParolKlientCheck", null);
                ok(false, "телефон: чужой отпечаток через трубу — отказ");
            } catch (KeyMismatchException e) {
                ok(true, "телефон: чужой отпечаток через трубу → KeyMismatchException, пароль не ушёл");
            }
            if (win != null) {
                System.out.println("== вживую: программа ноутбука (" + win + ")");
                ProcessBuilder pb = new ProcessBuilder(win, "--e2e", u.toString());
                pb.environment().put("RYADOM_TEST_U", ParolCheck.LOGIN);
                pb.environment().put("RYADOM_TEST_P", ParolCheck.PASS);
                pb.environment().put("RYADOM_TEST_WRONG", ParolCheck.WRONG);
                pb.redirectErrorStream(true);
                Process w = pb.start();
                String outp = new String(w.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                int rc = w.waitFor();
                for (String l : outp.split("\r?\n")) if (l.trim().length() > 0) System.out.println("    " + l);
                ok(rc == 0, "программа ноутбука вживую: код выхода " + rc);
            }
            VpsCheck.sleep(300);
            String j = VpsCheck.journal(jr, mark);
            ok(!j.contains(ParolCheck.PASS) && !j.contains(ParolCheck.WRONG), "пароля в журнале копии нет");
        } finally {
            ParolCheck.stop(pc, port);
            r.stop();
            Files.deleteIfExists(txt.resolve("vps.txt"));
            Files.deleteIfExists(txt.resolve("parol.txt"));
        }
    }
}
