package ru.raketo4ka.ryadom.test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * Вход по логину и паролю (docs/vhod.md, «Способ входа»), сторона ПК — против проверочной копии.
 * Сырой HTTP напрямую по петле и «телефонами» сквозь подставную трубу из VpsCheck (адрес
 * клиента — из строки PROXY, так проверяется замок перебора по адресу). Проверка сама пишет
 * txt\parol.txt копии (PBKDF2-SHA256 считает здесь же — это и сверка формата), txt\vps.txt,
 * поднимает и гасит только свою копию. Код и пропуска копии — из её pin.txt, не печатаются.
 *   javac -encoding UTF-8 -d out test/.../VpsCheck.java test/.../ParolCheck.java
 *   java -cp out ru.raketo4ka.ryadom.test.ParolCheck <папка копии со srv.exe> <порт> [--pc-port 18371] [--client-port 18372]
 * Папка копии должна лежать в ...\ryadom-stend\...: проверка стирает в её txt\ parol.txt и devices.txt.
 *
 * Что проверяется: режим «Код» — как прежде (код пускает, пароль нет, без пароля на пароль
 * не переключить); «Логин и пароль» — верные пускают, неверные нет, 8 промахов — замок по
 * адресу клиента (через трубу — vps>адрес), пароль в адресе запроса не принимается, с чужой
 * страницы — 403, общий пропуск режима кода не действует; «Оба сразу» — нужны и пароль, и код,
 * промахи того и другого — в один замок; дома без пароля (как дома без кода); общий замок на
 * 30 промахов с разных адресов; смена пароля и способа выгоняют всех и рвут соединения;
 * пароля нет открытым текстом ни в одном файле копии; parol.txt, записанный программой, —
 * соль и PBKDF2, который сходится с расчётом здесь.
 */
public final class ParolCheck {
    static int fails;
    static final String LOGIN = "Хозяин";
    static final String PASS = "Пароль-проверки-7";
    static final String WRONG = "Пароль-проверки-8";
    static final String NEWPASS = "Новый-пароль-2026";
    static final String PH_A = "198.51.100.31", PH_B = "198.51.100.32", PH_C = "198.51.100.33", PH_D = "198.51.100.34";

    static void ok(boolean c, String what) {
        System.out.println((c ? "  ДА   " : "  НЕТ  ") + what);
        if (!c) fails++;
    }

    // ---------- PBKDF2-HMAC-SHA256 (RFC 8018) — своими руками, чтобы не гадать о кодировке ----------
    static byte[] pbkdf2(byte[] pass, byte[] salt, int iter, int len) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(pass.length == 0 ? new byte[1] : pass, "HmacSHA256"));
        if (pass.length == 0) throw new IllegalArgumentException("пустой пароль");
        byte[] out = new byte[len];
        int blocks = (len + 31) / 32;
        for (int b = 1; b <= blocks; b++) {
            mac.update(salt);
            mac.update(new byte[] { (byte) (b >>> 24), (byte) (b >>> 16), (byte) (b >>> 8), (byte) b });
            byte[] u = mac.doFinal(), t = u.clone();
            for (int i = 1; i < iter; i++) {
                u = mac.doFinal(u);
                for (int k = 0; k < t.length; k++) t[k] ^= u[k];
            }
            System.arraycopy(t, 0, out, (b - 1) * 32, Math.min(32, len - (b - 1) * 32));
        }
        return out;
    }

    static byte[] passBytes(String p) {
        return Normalizer.normalize(p, Normalizer.Form.NFC).getBytes(StandardCharsets.UTF_8);
    }

    /** parol.txt как его пишет программа: способ, логин, соль, итерации, хэш. Пароля нет. */
    static void writeParol(Path txt, String mode, String login, String pass) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        int iter = 30000;
        String s = "# test\r\nmode=" + mode + "\r\n";
        if (pass != null) {
            byte[] h = pbkdf2(passBytes(pass), salt, iter, 32);
            s += "login=" + login + "\r\nsalt=" + Base64.getEncoder().encodeToString(salt) + "\r\niter=" + iter +
                    "\r\nhash=" + Base64.getEncoder().encodeToString(h) + "\r\n";
        }
        Files.write(txt.resolve("parol.txt"), s.getBytes(StandardCharsets.UTF_8));
    }

    static Map<String, String> readKv(Path f) throws IOException {
        Map<String, String> m = new LinkedHashMap<>();
        for (String l : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            l = l.replace("﻿", "");
            int e = l.indexOf('=');
            if (l.startsWith("#") || e <= 0) continue;
            m.put(l.substring(0, e).trim(), l.substring(e + 1).trim());
        }
        return m;
    }

    // ---------- запросы ----------
    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { throw new RuntimeException(e); }
    }

    static String form(String... kv) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (b.length() > 0) b.append('&');
            b.append(kv[i]).append('=').append(enc(kv[i + 1]));
        }
        return b.toString();
    }

    static String req(String method, String path, String host, String body, String... headers) {
        StringBuilder q = new StringBuilder(method).append(' ').append(path).append(" HTTP/1.1\r\nHost: ").append(host).append("\r\n");
        for (String h : headers) q.append(h).append("\r\n");
        if (body != null) {
            q.append("Content-Type: application/x-www-form-urlencoded\r\nContent-Length: ")
             .append(body.getBytes(StandardCharsets.UTF_8).length).append("\r\n");
        }
        q.append("Connection: close\r\n\r\n");
        if (body != null) q.append(body);
        return q.toString();
    }

    static VpsCheck.Resp direct(int port, String method, String path, String body, String... headers) {
        VpsCheck.Resp res = new VpsCheck.Resp();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            s.setSoTimeout(15000);
            s.getOutputStream().write(req(method, path, "127.0.0.1:" + port, body, headers).getBytes(StandardCharsets.UTF_8));
            return VpsCheck.read(s.getInputStream());
        } catch (IOException e) {
            res.err = e.getMessage();
            return res;
        }
    }

    static VpsCheck.Resp viaRelay(VpsCheck.Relay r, String ip, String pin, String method, String path, String body, String... headers) {
        VpsCheck.Phone p = VpsCheck.phone(r, ip, pin);
        VpsCheck.Resp res = new VpsCheck.Resp();
        if (p.s == null) { res.err = p.err; return res; }
        try {
            p.s.setSoTimeout(15000);
            OutputStream out = p.s.getOutputStream();
            out.write(req(method, path, VpsCheck.HOST, body, headers).getBytes(StandardCharsets.UTF_8));
            out.flush();
            return VpsCheck.read(p.s.getInputStream());
        } catch (IOException e) {
            res.err = e.getClass().getSimpleName() + ": " + e.getMessage();
            return res;
        } finally {
            VpsCheck.close(p.s);
        }
    }

    static String cookie(VpsCheck.Resp r) {
        for (String h : r.head.split("\r\n"))
            if (h.toLowerCase(Locale.ROOT).startsWith("set-cookie:")) {
                String v = h.substring(11).trim();
                int semi = v.indexOf(';');
                String kv = semi >= 0 ? v.substring(0, semi) : v;
                if (kv.startsWith("t=")) return kv.substring(2);
            }
        return null;
    }

    static String setCookieLine(VpsCheck.Resp r) {
        for (String h : r.head.split("\r\n")) if (h.toLowerCase(Locale.ROOT).startsWith("set-cookie:")) return h;
        return "";
    }

    static String err(VpsCheck.Resp r) {
        int i = r.body.indexOf("<div class='e'>");
        if (i < 0) return null;
        int e = r.body.indexOf("</div>", i);
        return e < 0 ? null : r.body.substring(i + 15, e);
    }

    /** Что вернул вход — человеку: код, есть ли пропуск, текст ошибки. */
    static String say(VpsCheck.Resp r) {
        String c = cookie(r), e = err(r);
        return r.code + (c != null ? ", пропуск выдан" : ", пропуска нет") + (e != null ? ", «" + e + "»" : "") + (r.err.length() > 0 ? " (" + r.err + ")" : "");
    }

    static boolean refused(VpsCheck.Resp r) { return cookie(r) == null && (r.code == 200 || r.code == 403 || r.code == 405) && r.err.isEmpty(); }

    static VpsCheck.Resp login(int port, String u, String p, String pin) {
        List<String> kv = new ArrayList<>();
        if (u != null) { kv.add("u"); kv.add(u); }
        if (p != null) { kv.add("p"); kv.add(p); }
        if (pin != null) { kv.add("pin"); kv.add(pin); }
        kv.add("n"); kv.add("ParolCheck");
        return direct(port, "POST", "/login", form(kv.toArray(new String[0])));
    }

    static VpsCheck.Resp loginVia(VpsCheck.Relay r, String ip, String pin, String u, String p, String code) {
        List<String> kv = new ArrayList<>();
        if (u != null) { kv.add("u"); kv.add(u); }
        if (p != null) { kv.add("p"); kv.add(p); }
        if (code != null) { kv.add("pin"); kv.add(code); }
        kv.add("n"); kv.add("ParolCheck " + ip);
        return viaRelay(r, ip, pin, "POST", "/login", form(kv.toArray(new String[0])));
    }

    // ---------- копия ----------
    static Process start(Path exe, Path dir, int port, boolean loopHome) throws IOException {
        List<String> c = new ArrayList<>(List.of(exe.toString(), "--port", String.valueOf(port), "--no-input", "--cast-on"));
        if (loopHome) c.add("--loop-home");
        ProcessBuilder pb = new ProcessBuilder(c);
        pb.directory(dir.toFile());
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        ok(VpsCheck.waitFor(() -> VpsCheck.portUp(port), 20000), "копия поднялась на 127.0.0.1:" + port + " (pid " + p.pid() + ")");
        return p;
    }

    static void stop(Process p, int port) throws InterruptedException {
        p.destroy();
        p.waitFor();
        VpsCheck.waitFor(() -> !VpsCheck.portUp(port), 5000);
    }

    static String[] pinTxt(Path txt) throws IOException {
        List<String> l = Files.readAllLines(txt.resolve("pin.txt"), StandardCharsets.UTF_8);
        return new String[] { l.get(0).trim().replace("﻿", ""), l.get(1).trim() };
    }

    static String wrongCode(String code) { return String.format("%06d", (Integer.parseInt(code) + 1) % 1000000); }

    /** Труба этой копии поднялась: новое управляющее после c0 и запасные ждут. */
    static boolean tunnel(VpsCheck.Relay r, int c0) {
        return VpsCheck.waitFor(() -> r.ctrlN.get() > c0 && r.spares.size() >= 2, 20000);
    }

    static int auth(int port, String want, String wantMode) {
        VpsCheck.Resp a = direct(port, "GET", "/auth", null);
        String b = a.body.trim();
        ok(a.code == 200 && b.contains("\"login\":\"" + want + "\"") && (wantMode == null || b.contains("\"mode\":\"" + wantMode + "\"")),
                "/auth → " + a.code + " " + b + " (ждали login:\"" + want + "\"" + (wantMode != null ? ", mode:\"" + wantMode + "\"" : "") + ")");
        return a.code;
    }

    public static void main(String[] a) throws Exception {
        Path dir = Paths.get(a[0]).toAbsolutePath();
        int port = Integer.parseInt(a[1]);
        int pcPort = 18371, cliPort = 18372;
        for (int i = 2; i + 1 < a.length; i++) {
            if (a[i].equals("--pc-port")) pcPort = Integer.parseInt(a[i + 1]);
            if (a[i].equals("--client-port")) cliPort = Integer.parseInt(a[i + 1]);
        }
        if (!dir.toString().toLowerCase(Locale.ROOT).contains("ryadom-stend")) {
            System.out.println("папка копии должна лежать в ...\\ryadom-stend\\... — проверка стирает в ней parol.txt и devices.txt");
            System.exit(2);
        }
        Path exe = dir.resolve("srv.exe"), txt = dir.resolve("txt"), jr = txt.resolve("start.txt");
        Files.createDirectories(txt);
        if (VpsCheck.portUp(port)) {
            System.out.println("порт " + port + " уже занят — копия запущена? Погаси свою копию и запусти снова");
            System.exit(2);
        }

        // Подставная труба — как в VpsCheck: ключ из keytool, пароль трубы случайный.
        Path work = Files.createTempDirectory("parolcheck");
        Path p12 = work.resolve("relay.p12");
        String keytool = Paths.get(System.getProperty("java.home"), "bin", "keytool").toString();
        Process kt = new ProcessBuilder(keytool, "-genkeypair", "-alias", "relay", "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=relay-test", "-validity", "3", "-storetype", "PKCS12", "-keystore", p12.toString(),
                "-storepass", "ryadomtest", "-keypass", "ryadomtest").redirectErrorStream(true).start();
        kt.getInputStream().readAllBytes();
        kt.waitFor();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(p12)) { ks.load(in, "ryadomtest".toCharArray()); }
        String relayPin = VpsCheck.pinOf(ks.getCertificate("relay"));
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
        try {
            run(r, exe, dir, port, txt, jr);
        } finally {
            r.stop();
            Files.deleteIfExists(txt.resolve("vps.txt"));
        }
        System.out.println(fails == 0 ? "ИТОГ: всё прошло" : "ИТОГ: не прошло проверок: " + fails);
        System.exit(fails == 0 ? 0 : 1);
    }

    static void run(VpsCheck.Relay r, Path exe, Path dir, int port, Path txt, Path jr) throws Exception {
        // ================= 1. «Код», parol.txt нет — всё как прежде =================
        System.out.println("== 1. способ «Код», пароля нет (так у владельца сейчас)");
        Files.deleteIfExists(txt.resolve("parol.txt"));
        Files.deleteIfExists(txt.resolve("devices.txt"));
        int c0 = r.ctrlN.get();
        Process pc = start(exe, dir, port, false);
        String pcKey;
        try {
            String[] pt = pinTxt(txt);
            String code = pt[0], tok = pt[1];
            auth(port, "code", "pin");
            VpsCheck.Resp x = direct(port, "GET", "/?pin=" + code + "&n=ParolCheck", null);
            ok(x.code == 302 && tok.equals(cookie(x)), "GET /?pin=<код> → " + say(x) + " (ждали 302 и общий пропуск, как прежде)");
            x = direct(port, "GET", "/?pin=" + wrongCode(code), null);
            ok(refused(x) && err(x) != null, "неверный код → " + say(x));
            x = login(port, LOGIN, PASS, null);
            ok(refused(x), "POST /login в режиме «Код» → " + say(x) + " (ждали отказ)");
            x = direct(port, "GET", "/", null);
            ok(x.code == 200 && x.body.contains("name='pin'") && !x.body.contains("type='password'"), "страница входа — поле кода, без пароля");
            x = direct(port, "GET", "/stat", null, "Cookie: t=" + tok);
            ok(x.code == 200, "/stat с общим пропуском → " + x.code);
            x = direct(port, "GET", "/test-login?m=password", null);
            ok(!x.body.trim().equals("ok"), "переключить на «Логин и пароль» без пароля нельзя: " + x.code + " «" + x.body.trim() + "»");
            auth(port, "code", "pin");
            ok(tunnel(r, c0), "труба поднялась (для проверок через неё)");
            pcKey = VpsCheck.pcPin(jr, 0, 5000);
            VpsCheck.Phone tofu = VpsCheck.phone(r, PH_B, null);
            if (pcKey == null) pcKey = tofu.trust.seen;
            VpsCheck.close(tofu.s);
        } finally {
            stop(pc, port);
        }

        // ================= 2. «Код», пароль задан — пароль не действует =================
        System.out.println("== 2. способ «Код», логин и пароль заданы");
        writeParol(txt, "code", LOGIN, PASS);
        c0 = r.ctrlN.get();
        pc = start(exe, dir, port, false);
        try {
            String[] pt = pinTxt(txt);
            auth(port, "code", "pin");
            VpsCheck.Resp x = direct(port, "GET", "/?pin=" + pt[0], null);
            ok(x.code == 302 && pt[1].equals(cookie(x)), "код пускает → " + say(x));
            x = login(port, LOGIN, PASS, null);
            ok(refused(x), "верный пароль при способе «Код» → " + say(x) + " (ждали отказ)");
        } finally {
            stop(pc, port);
        }

        // ================= 3. «Логин и пароль» =================
        System.out.println("== 3. способ «Логин и пароль»");
        writeParol(txt, "password", LOGIN, PASS);
        Files.deleteIfExists(txt.resolve("devices.txt"));
        c0 = r.ctrlN.get();
        pc = start(exe, dir, port, false);
        try {
            String[] pt = pinTxt(txt);
            String code = pt[0], shared = pt[1];
            long m0 = VpsCheck.size(jr);
            auth(port, "password", null);
            VpsCheck.Resp x = direct(port, "GET", "/", null);
            ok(x.code == 200 && x.body.contains("method='post'") && x.body.contains("action='/login'") && x.body.contains("name='u'") &&
               x.body.contains("type='password'") && !x.body.contains("name='pin'"), "страница входа: логин и пароль POST-ом на /login, без поля кода");
            long t0 = System.currentTimeMillis();
            x = login(port, LOGIN.toLowerCase(Locale.ROOT), PASS, null);
            long ms = System.currentTimeMillis() - t0;
            String t1 = cookie(x);
            ok(x.code == 302 && t1 != null && t1.matches("[0-9a-f]{32}") && !t1.equals(shared),
               "верные логин (другим регистром) и пароль → " + say(x) + " (ждали 302 и свой пропуск устройства)");
            ok(ms <= 1500, "сверка пароля заняла " + ms + " мс (PBKDF2 из файла проверки — 30000 итераций)");
            x = direct(port, "GET", "/stat", null, "Cookie: t=" + t1);
            ok(x.code == 200, "/stat с новым пропуском → " + x.code);
            x = direct(port, "GET", "/stat", null, "Cookie: t=" + shared);
            ok(x.code == 401, "общий пропуск режима кода → " + x.code + " (ждали 401)");
            x = login(port, LOGIN, WRONG, null);
            ok(refused(x) && err(x) != null, "неверный пароль → " + say(x));
            x = login(port, "Гость", PASS, null);
            ok(refused(x) && err(x) != null, "неверный логин, верный пароль → " + say(x));
            x = direct(port, "GET", "/?pin=" + code + "&n=ParolCheck", null);
            ok(refused(x), "верный постоянный код вместо пароля → " + say(x) + " (ждали отказ)");
            x = direct(port, "GET", "/login?u=" + enc(LOGIN) + "&p=" + enc(PASS), null);
            ok(cookie(x) == null, "GET /login?u=…&p=<верный> (пароль в адресе) → " + say(x) + " (ждали без пропуска)");
            x = direct(port, "POST", "/login?u=" + enc(LOGIN) + "&p=" + enc(PASS), "");
            ok(cookie(x) == null, "POST /login?u=…&p=<верный> с пустым телом → " + say(x) + " (ждали без пропуска)");
            x = direct(port, "GET", "/?u=" + enc(LOGIN) + "&p=" + enc(PASS) + "&pin=", null);
            ok(cookie(x) == null, "GET /?u=…&p=<верный> → " + say(x) + " (ждали без пропуска)");
            x = direct(port, "POST", "/login", form("u", LOGIN, "p", PASS), "Origin: http://evil.example");
            ok(x.code == 403 && cookie(x) == null, "POST /login с чужой страницы (Origin) → " + x.code + " (ждали 403)");
            x = direct(port, "POST", "/login", form("u", LOGIN, "p", PASS), "Sec-Fetch-Site: cross-site");
            ok(x.code == 403 && cookie(x) == null, "POST /login, Sec-Fetch-Site: cross-site → " + x.code + " (ждали 403)");

            System.out.println("== 3б. через трубу: замок по адресу клиента");
            ok(tunnel(r, c0), "труба поднялась");
            long m1 = VpsCheck.size(jr);
            VpsCheck.Resp y = loginVia(r, PH_B, pcKey, LOGIN, PASS, null);
            String sc = setCookieLine(y);
            ok(y.code == 302 && cookie(y) != null && sc.contains("; Secure"), "через трубу верные → " + say(y) + ", cookie " + (sc.contains("; Secure") ? "с Secure" : "без Secure"));
            boolean allRefused = true;
            for (int i = 0; i < 8; i++) {
                y = loginVia(r, PH_A, pcKey, LOGIN, WRONG, null);
                if (!refused(y)) allRefused = false;
            }
            ok(allRefused, "8 неверных паролей с " + PH_A + " — все отказ, последний: " + say(y));
            y = loginVia(r, PH_A, pcKey, LOGIN, PASS, null);
            ok(refused(y) && err(y) != null && err(y).startsWith("Слишком"), "9-я попытка с " + PH_A + ", пароль верный → " + say(y) + " (ждали замок)");
            y = loginVia(r, PH_C, pcKey, LOGIN, PASS, null);
            ok(y.code == 302 && cookie(y) != null, "с другого адреса " + PH_C + " верные → " + say(y) + " (замок — по адресу)");
            x = login(port, LOGIN, PASS, null);
            ok(x.code == 302 && cookie(x) != null, "напрямую с петли верные → " + say(x) + " (чужой замок не держит)");
            VpsCheck.sleep(400);
            String j = VpsCheck.journal(jr, m1);
            ok(j.contains("замок перебора — адрес vps>" + PH_A), "журнал: замок по адресу из строки PROXY\n" + VpsCheck.lines(j, "вход:"));
            // Промахи пишутся не чаще раза в минуту — первая строка группы та, где логин верный.
            String j0 = VpsCheck.journal(jr, m0);
            ok(j0.contains("неверный логин или пароль (логин «" + LOGIN + "»)"), "журнал: заданный логин в строке промаха виден\n" + VpsCheck.lines(j0, "неверный логин"));

            System.out.println("== 3в. смена пароля выгоняет всех");
            String t2 = cookie(login(port, LOGIN, PASS, null));
            VpsCheck.WsRes w = VpsCheck.ws(r, PH_B, pcKey, "/ws", t2);
            ok(w.code == 101 && w.op >= 0, "/ws с пропуском открыт: " + w.code + ", первое сообщение " + (w.op >= 0 ? "есть" : "нет") + " " + w.err);
            boolean alive = false;
            try { w.p.s.setSoTimeout(3000); alive = w.p.s.getInputStream().read() >= 0; } catch (Exception ignored) { }
            ok(alive, "/ws жив и до смены пароля (сообщения идут)");
            x = direct(port, "POST", "/test-parol", form("u", LOGIN, "p", NEWPASS));
            ok(x.code == 200 && x.body.trim().equals("ok"), "/test-parol (тот же путь, что «Сменить пароль» в окне) → " + x.code + " «" + x.body.trim() + "»");
            long k0 = System.currentTimeMillis();
            boolean gone = false;
            if (w.p != null && w.p.s != null) {
                try {
                    w.p.s.setSoTimeout(5000);
                    InputStream kin = w.p.s.getInputStream();
                    byte[] kb = new byte[4096];
                    while (System.currentTimeMillis() - k0 < 5000) { if (kin.read(kb) < 0) { gone = true; break; } }
                } catch (IOException e) { gone = true; }
                VpsCheck.close(w.p.s);
            }
            ok(gone && System.currentTimeMillis() - k0 < 4000, "канал /ws порван за " + (System.currentTimeMillis() - k0) + " мс");
            for (String t : new String[] { t1, t2 }) {
                x = direct(port, "GET", "/stat", null, "Cookie: t=" + t);
                ok(x.code == 401, "прежний пропуск после смены пароля → " + x.code + " (ждали 401)");
            }
            x = login(port, LOGIN, PASS, null);
            ok(refused(x), "старый пароль → " + say(x));
            long n0 = System.currentTimeMillis();
            x = login(port, LOGIN, NEWPASS, null);
            long nms = System.currentTimeMillis() - n0;
            String t3 = cookie(x);
            ok(x.code == 302 && t3 != null, "новый пароль → " + say(x));
            ok(nms >= 80 && nms <= 600, "вход новым паролем занял " + nms + " мс (итерации подобраны программой на ~100–200 мс)");
            Map<String, String> kv = readKv(txt.resolve("parol.txt"));
            byte[] salt = Base64.getDecoder().decode(kv.getOrDefault("salt", ""));
            int iter = Integer.parseInt(kv.getOrDefault("iter", "0"));
            boolean same = false;
            try {
                same = Base64.getEncoder().encodeToString(pbkdf2(passBytes(NEWPASS), salt, iter, 32)).equals(kv.get("hash"));
            } catch (Exception e) { System.out.println("       (" + e + ")"); }
            ok("password".equals(kv.get("mode")) && LOGIN.equals(kv.get("login")) && salt.length == 16 && same,
               "parol.txt от программы: mode=password, логин, соль 16 байт, PBKDF2-SHA256 сходится с расчётом здесь");
            ok(iter >= 10000, "итераций подобрано: " + iter);
            String raw = new String(Files.readAllBytes(txt.resolve("parol.txt")), StandardCharsets.UTF_8);
            ok(!raw.contains(NEWPASS) && !raw.contains(PASS), "в parol.txt пароля открытым текстом нет");

            System.out.println("== 3г. смена способа выгоняет всех");
            x = direct(port, "GET", "/test-login?m=code", null);
            ok(x.code == 200 && x.body.trim().equals("ok"), "/test-login?m=code → " + x.code + " «" + x.body.trim() + "»");
            x = direct(port, "GET", "/stat", null, "Cookie: t=" + t3);
            ok(x.code == 401, "пропуск, выданный по паролю, после смены способа → " + x.code + " (ждали 401)");
            auth(port, "code", null);
            String[] pt2 = pinTxt(txt);
            x = direct(port, "GET", "/?pin=" + pt2[0], null);
            ok(x.code == 302 && cookie(x) != null, "снова «Код» — код пускает → " + say(x));
            x = direct(port, "GET", "/test-login?m=password", null);
            ok(x.code == 200 && x.body.trim().equals("ok"), "обратно на «Логин и пароль» (пароль задан) → «" + x.body.trim() + "»");
            auth(port, "password", null);
        } finally {
            stop(pc, port);
        }

        // ================= 4. «Оба сразу» (постоянный код) =================
        System.out.println("== 4. способ «Оба сразу» — пароль и постоянный код");
        writeParol(txt, "both", LOGIN, PASS);
        Files.deleteIfExists(txt.resolve("devices.txt"));
        c0 = r.ctrlN.get();
        pc = start(exe, dir, port, false);
        try {
            String[] pt = pinTxt(txt);
            String code = pt[0];
            auth(port, "both", "pin");
            VpsCheck.Resp x = direct(port, "GET", "/", null);
            ok(x.code == 200 && x.body.contains("name='u'") && x.body.contains("type='password'") && x.body.contains("name='pin'"),
               "страница входа: логин, пароль и код");
            x = login(port, LOGIN, PASS, null);
            ok(refused(x), "только логин и пароль → " + say(x) + " (ждали отказ)");
            x = login(port, null, null, code);
            ok(refused(x), "только код (POST) → " + say(x) + " (ждали отказ)");
            x = direct(port, "GET", "/?pin=" + code, null);
            ok(refused(x), "только код (GET /?pin=) → " + say(x) + " (ждали отказ)");
            x = login(port, LOGIN, PASS, wrongCode(code));
            ok(refused(x), "пароль верный, код неверный → " + say(x));
            x = login(port, LOGIN, WRONG, code);
            ok(refused(x), "пароль неверный, код верный → " + say(x));
            x = login(port, LOGIN, PASS, code);
            ok(x.code == 302 && cookie(x) != null, "и пароль, и код верные → " + say(x));
            System.out.println("== 4б. промахи пароля и кода — в один замок по адресу");
            ok(tunnel(r, c0), "труба поднялась");
            for (int i = 0; i < 4; i++) loginVia(r, PH_D, pcKey, LOGIN, PASS, wrongCode(code));
            for (int i = 0; i < 4; i++) loginVia(r, PH_D, pcKey, LOGIN, WRONG, code);
            VpsCheck.Resp y = loginVia(r, PH_D, pcKey, LOGIN, PASS, code);
            ok(refused(y) && err(y) != null && err(y).startsWith("Слишком"), "4 неверных кода + 4 неверных пароля с " + PH_D + ", потом всё верно → " + say(y) + " (ждали замок)");
        } finally {
            stop(pc, port);
        }

        // ================= 5. Дома — без пароля, как без кода =================
        System.out.println("== 5. дома (--loop-home), способ «Логин и пароль»");
        writeParol(txt, "password", LOGIN, PASS);
        Files.deleteIfExists(txt.resolve("devices.txt"));
        pc = start(exe, dir, port, true);
        try {
            VpsCheck.Resp a2 = direct(port, "GET", "/auth", null);
            ok(a2.body.contains("\"home\":true") && a2.body.contains("\"login\":\"password\""), "/auth дома → " + a2.body.trim());
            VpsCheck.Resp x = direct(port, "GET", "/?pin=&n=" + enc("Телефон дома"), null);
            ok(x.code == 302 && cookie(x) != null, "дома вход без пароля (как приложения входят дома без кода) → " + say(x));
            x = direct(port, "GET", "/", null);
            ok(x.code == 302 && cookie(x) != null, "дома браузер на / сразу получает пропуск → " + say(x));
        } finally {
            stop(pc, port);
        }

        // ================= 6. Общий замок: 30 промахов с разных адресов =================
        System.out.println("== 6. общий замок перебора");
        writeParol(txt, "password", LOGIN, PASS);
        Files.deleteIfExists(txt.resolve("devices.txt"));
        c0 = r.ctrlN.get();
        pc = start(exe, dir, port, false);
        try {
            ok(tunnel(r, c0), "труба поднялась");
            long m6 = VpsCheck.size(jr);
            for (int k = 0; k < 4; k++)
                for (int i = 0; i < 8; i++) loginVia(r, "198.51.100." + (60 + k), pcKey, LOGIN, WRONG, null);
            VpsCheck.Resp y = loginVia(r, "198.51.100.70", pcKey, LOGIN, PASS, null);
            ok(refused(y) && err(y) != null && err(y).startsWith("Слишком"), "32 промаха с 4 адресов — новый адрес с верным паролем → " + say(y) + " (ждали общий замок)");
            VpsCheck.sleep(300);
            ok(VpsCheck.journal(jr, m6).contains("ОБЩИЙ замок"), "журнал: общий замок\n" + VpsCheck.lines(VpsCheck.journal(jr, m6), "ОБЩИЙ"));
        } finally {
            stop(pc, port);
        }

        // ================= 7. Пароля нет ни в одном файле копии =================
        System.out.println("== 7. пароль не оседает в файлах копии");
        List<String> hits = new ArrayList<>();
        int[] files = { 0 };
        try (Stream<Path> st = Files.walk(dir)) {
            st.filter(Files::isRegularFile).filter(f -> !f.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".exe")).forEach(f -> {
                files[0]++;
                try {
                    byte[] b = Files.readAllBytes(f);
                    for (String p : new String[] { PASS, WRONG, NEWPASS }) {
                        if (indexOf(b, p.getBytes(StandardCharsets.UTF_8)) >= 0 || indexOf(b, p.getBytes(StandardCharsets.UTF_16LE)) >= 0
                                || indexOf(b, enc(p).getBytes(StandardCharsets.US_ASCII)) >= 0)
                            hits.add(dir.relativize(f) + " ← " + (p.equals(PASS) ? "пароль" : p.equals(WRONG) ? "неверный пароль" : "новый пароль"));
                    }
                } catch (IOException ignored) { }
            });
        }
        ok(hits.isEmpty(), "файлов просмотрено " + files[0] + " (start.txt, devices.txt, parol.txt, diag…): пароля нет" +
                (hits.isEmpty() ? "" : " — НАЙДЕН: " + hits));
        Files.deleteIfExists(txt.resolve("parol.txt"));
    }

    static int indexOf(byte[] h, byte[] n) {
        outer:
        for (int i = 0; i + n.length <= h.length; i++) {
            for (int k = 0; k < n.length; k++) if (h[i + k] != n[k]) continue outer;
            return i;
        }
        return -1;
    }
}
