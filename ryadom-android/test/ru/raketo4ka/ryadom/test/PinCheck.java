package ru.raketo4ka.ryadom.test;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

import ru.raketo4ka.ryadom.net.Api;
import ru.raketo4ka.ryadom.net.Http;
import ru.raketo4ka.ryadom.net.KeyMismatchException;
import ru.raketo4ka.ryadom.net.KeyPin;
import ru.raketo4ka.ryadom.net.Link;
import ru.raketo4ka.ryadom.net.Pc;
import ru.raketo4ka.ryadom.net.Url;
import ru.raketo4ka.ryadom.net.Ws;
import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * Закрепление ключа ПК для адреса своего сервера (труба на VPS, vps/PROTOKOL.md): адрес
 * «https://<IP>/#k=<отпечаток>» из QR или ссылки ryadom://open, и приложение верит только
 * ключу с этим отпечатком (SHA-256 от DER SubjectPublicKeyInfo, base64url без «=»), а не
 * цепочке сертификатов. Всё на петле, сеть и ПК не нужны.
 *
 * Сама создаёт keytool'ом из той же JDK два самоподписанных ключа, поднимает на 127.0.0.1
 * TLS-сервер с первым и проверяет: с верным отпечатком и подписью приложения есть связь (HTTP, WebSocket,
 * POST); с отпечатком второго ключа — отказ с понятной строкой ДО отправки хоть одного байта
 * запроса (сервер не получил ни байта прикладных данных) и запись в журнал; без отпечатка к
 * самоподписанному — отказ, как раньше. Отпечаток сверяется с эталоном, посчитанным openssl
 * (`openssl x509 -pubkey -noout | openssl pkey -pubin -outform DER | openssl dgst -sha256
 * -binary | base64` → base64url без «=»): два зашитых сертификата (RSA и EC) и, если openssl
 * найден, ещё и свежие ключи этой проверки.
 *
 * Собирать вместе с net/*:
 *   javac -encoding UTF-8 -d out src/ru/raketo4ka/ryadom/net/*.java test/ru/raketo4ka/ryadom/test/PinCheck.java
 *   java -Dryadom.test.ephemeral=true -cp out ru.raketo4ka.ryadom.test.PinCheck
 */
public final class PinCheck {
    static int fails;

    static void ok(boolean c, String what) {
        System.out.println((c ? "  ДА   " : "  НЕТ  ") + what);
        if (!c) fails++;
    }

    // Эталоны: сертификаты сделаны openssl (req -x509), отпечатки посчитаны в Git Bash цепочкой
    // из шапки. Закрытые ключи к ним выброшены — нужны только открытые части.
    static final String RSA_PEM =
            "MIIDJjCCAg6gAwIBAgIUA55jwMXnGSPDXkhUY/i1sE0Ez6wwDQYJKoZIhvcNAQEL"
            + "BQAwGjEYMBYGA1UEAwwPcnlhZG9tLXRlc3QtcnNhMB4XDTI2MTEyMzIzNDIwOFoX"
            + "DTM2MTEyMDIzNDIwOFowGjEYMBYGA1UEAwwPcnlhZG9tLXRlc3QtcnNhMIIBIjAN"
            + "BgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAz2VJ/ckvK9EED0t//pGgT3QzAxoC"
            + "W6ZPphMp1wyEeni3K3QoepBApdPQs8DXFWiffqrYdB/7xDSHjZTTzo9d4c/icRBG"
            + "wJ8CSLaAGDIBY0wCvOq/zJvMcLT0zFZutE0S/bxA0liGlbzLfor5BmB4KkLQZ83J"
            + "pV5j2ZnGuvH1uexeRR/fgZz9aIyRh8tqYyc7sYDAUpqTvMiZZyssbQDVTiG6YGtF"
            + "NSDjbmWHga/9oj19Yj90aZq5wr4dfy8jym3AUvSV6dMNHhQgzc+T+W7qBWbZWTzy"
            + "3AevKHPPjrEyuomE0z8RelbXpmyFq7qLu89q+lN/JHX014pyn42honyxUQIDAQAB"
            + "o2QwYjAdBgNVHQ4EFgQUKkvo732U9UAIRbjZZz65TcP0smYwHwYDVR0jBBgwFoAU"
            + "Kkvo732U9UAIRbjZZz65TcP0smYwDwYDVR0TAQH/BAUwAwEB/zAPBgNVHREECDAG"
            + "hwTLAHEHMA0GCSqGSIb3DQEBCwUAA4IBAQCgZSCwcpl7u2+s4tP3CcIBPx9mwkLW"
            + "JnctkOX4MKIAUkpzeBQrPNUYtOpWL1MEPRQYK8BZCJjvnQy6Ju8WISwTs38Na6PG"
            + "CXO7gwGpVfipCfNtP/9Eu23Sry/gG97Bv/77oz1jPqu1Jf/bsjvUXGLSS97JvM9w"
            + "CJY//J0n+s/6Tujav4kxTd3Qzf9bmf+38Y5r2yAireD+TQ6pswlnrT6GmypDk5bt"
            + "lrqyiyO/gF78fJgkU0V/xnQhgZ8Nzw/ikR6SkKh4W5hwPImOBOkVxPWqZnxCqE5I"
            + "hp+UWWMPSSu4JHpgK1MWoY9rW6ObrpvgKCJIynqGi2toJHwqACIlXWT4";
    static final String RSA_KEY = "_Jy-QtG2R9P70ydD6FbPCG0I0GWS3zyMuPawn-Pj1vM";
    static final String EC_PEM =
            "MIIBhzCCAS2gAwIBAgIUVExGHMEvPk9V7sDp92v7fHRomwIwCgYIKoZIzj0EAwIw"
            + "GTEXMBUGA1UEAwwOcnlhZG9tLXRlc3QtZWMwHhcNMjYxMTIzMjM0MjA4WhcNMzYx"
            + "MTIwMjM0MjA4WjAZMRcwFQYDVQQDDA5yeWFkb20tdGVzdC1lYzBZMBMGByqGSM49"
            + "AgEGCCqGSM49AwEHA0IABCVRHNs4ucwRNgNyBYbsmrPeRq+B/0HrEvwqsf3TPURO"
            + "XEbq7zZ5ddp+/YDq6Z9RSURvIUbZ0rVohfGdHiuUJjKjUzBRMB0GA1UdDgQWBBRt"
            + "SOjNDC9WGZERP1S0H0mr+xFAkDAfBgNVHSMEGDAWgBRtSOjNDC9WGZERP1S0H0mr"
            + "+xFAkDAPBgNVHRMBAf8EBTADAQH/MAoGCCqGSM49BAMCA0gAMEUCIQD0x2lehGSd"
            + "d9vlJl9KHh7/uvT5khTXzRziDbdMTb+6uwIgT2/PP/l5p0IJVTUzqCcwpapKaVp+"
            + "MD3qu3dam2GrACk=";
    static final String EC_KEY = "HMvftzbT5CGn_nG9c_8cPTwky7IlB94eMxkdGZ27GtI";

    public static void main(String[] a) throws Exception {
        if (!Boolean.getBoolean("ryadom.test.ephemeral"))
            throw new IllegalArgumentException("Для проверки на петле укажите -Dryadom.test.ephemeral=true");
        File dir = Files.createTempDirectory("ryadom-pincheck").toFile();
        try {
            run(dir);
        } finally {
            Zhurnal.open(null);
            File[] fs = dir.listFiles();
            if (fs != null) for (File f : fs) if (!f.delete()) f.deleteOnExit();
            if (!dir.delete()) dir.deleteOnExit();
        }
        System.out.println(fails == 0 ? "ИТОГ: всё сошлось" : "ИТОГ: не сошлось " + fails);
        System.exit(fails == 0 ? 0 : 1);
    }

    static void run(File dir) throws Exception {
        System.out.println("== отпечаток: эталон openssl (зашитые сертификаты)");
        String rsa = KeyPin.of(Base64.getDecoder().decode(RSA_PEM));
        ok(RSA_KEY.equals(rsa), "RSA 2048: " + rsa + " = openssl " + RSA_KEY);
        String ec = KeyPin.of(Base64.getDecoder().decode(EC_PEM));
        ok(EC_KEY.equals(ec), "EC P-256: " + ec + " = openssl " + EC_KEY);
        ok(rsa != null && rsa.length() == 43 && rsa.matches("[A-Za-z0-9_-]+"), "формат: 43 знака base64url, без «=»");
        try {
            KeyPin.of(new byte[] { 0x30, 0x03, 0x02, 0x01, 0x01 });
            ok(false, "не сертификат — ошибка, а не отпечаток");
        } catch (IOException e) {
            ok(true, "не сертификат — ошибка, а не отпечаток (" + e.getMessage() + ")");
        }

        System.out.println("== разбор адреса с #k=");
        parsing(RSA_KEY);

        System.out.println("== два самоподписанных ключа (keytool)");
        char[] pw = "ryadom-test".toCharArray();
        File ks1 = keytool(dir, "pc1", pw), ks2 = keytool(dir, "pc2", pw);
        X509Certificate c1 = cert(ks1, pw), c2 = cert(ks2, pw);
        String k1 = KeyPin.of(c1.getEncoded()), k2 = KeyPin.of(c2.getEncoded());
        ok(k1 != null && k2 != null && !k1.equals(k2), "отпечатки разные: " + k1 + " / " + k2);
        // Тот же отпечаток другим путём — SHA-256 от getPublicKey().getEncoded() (X.509 SPKI).
        ok(k1.equals(b64url(sha256(c1.getPublicKey().getEncoded()))), "совпал с SHA-256 от PublicKey.getEncoded()");
        String o1 = opensslKey(dir, c1);
        if (o1 == null) System.out.println("  --   openssl не найден — свежий ключ сверен только с зашитыми эталонами");
        else ok(k1.equals(o1), "свежий ключ: openssl посчитал " + o1);

        Zhurnal.open(dir);
        try (Server pc = new Server(ks1, pw)) {
            String base = "https://127.0.0.1:" + pc.port;
            Url good = Url.parse(base + "/#k=" + k1);
            Url bad = Url.parse(base + "/#k=" + k2);
            Url none = Url.parse(base);

            System.out.println("== ПК с первым ключом, отпечаток верный: " + good);
            Object r = must("GET /stat", () -> Http.get(good, "/stat", "0123456789abcdef", 5000));
            if (r != null) ok(((Http.Resp) r).code == 200 && ((Http.Resp) r).text().contains("ok"),
                    "GET /stat → " + ((Http.Resp) r).code + " " + ((Http.Resp) r).text().trim());
            ok(Boolean.TRUE.equals(must("Api.tokenOk", () -> Api.tokenOk(good, "0123456789abcdef"))), "Api.tokenOk (/stat с пропуском) → да");
            Object w = must("WebSocket /wsv", () -> Ws.open(good, "/wsv?v=h264", "0123456789abcdef", 5000));
            ok(w != null, "WebSocket /wsv открылся (101)");
            if (w != null) ((Ws) w).close();
            r = must("POST /diag", () -> Http.post(good, "/diag?d=test", "0123456789abcdef", "x".getBytes(StandardCharsets.UTF_8), 5000));
            if (r != null) ok(((Http.Resp) r).code == 204, "POST /diag → " + ((Http.Resp) r).code);
            pc.waitFinished(4, 3000);
            ok(pc.requests.get() == 4, "сервер получил 4 запроса: " + pc.requests.get());
            ok(pc.proofs.get() == 4, "HTTP и WebSocket подтвердили один ключ приложения четырьмя подписями");

            System.out.println("== отпечаток второго ключа: " + bad);
            int req0 = pc.requests.get(), bytes0 = pc.appBytes.get(), fin0 = pc.finished.get();
            mismatch("GET /stat", () -> Http.get(bad, "/stat", "0123456789abcdef", 5000));
            mismatch("Api.tokenOk — пропуск в Cookie", () -> Api.tokenOk(bad, "0123456789abcdef"));
            mismatch("Api.login — код", () -> Api.login(bad, "123456", "Проверка", "0123456789abcdef"));
            mismatch("WebSocket /ws (ввод)", () -> Ws.open(bad, "/ws", "0123456789abcdef", 5000));
            mismatch("WebSocket /wsa (звук)", () -> Ws.open(bad, "/wsa", "0123456789abcdef", 5000));
            mismatch("GET /clip", () -> Api.clipGet(bad, "0123456789abcdef"));
            mismatch("POST /diag", () -> Http.post(bad, "/diag?d=x", "0123456789abcdef", new byte[] { 1 }, 5000));
            pc.waitFinished(fin0 + 7, 5000);
            ok(pc.requests.get() == req0 && pc.appBytes.get() == bytes0,
                    "сервер не получил ни байта запроса: запросов " + (pc.requests.get() - req0) + ", байт " + (pc.appBytes.get() - bytes0));
            ok(pc.finished.get() - fin0 == 7 && pc.handshakes.get() == 4,
                    "соединения были (7), рукопожатие ни одно не завершилось (всего удачных " + pc.handshakes.get() + " — от первой части)");
            String plain = Link.plain(KeyMismatchException.TEXT);
            ok(KeyMismatchException.TEXT.equals(plain), "плашка просмотра: «" + plain + "»");
            File zf = new File(dir, Zhurnal.FILE);
            String zh = zf.isFile() ? new String(Files.readAllBytes(zf.toPath()), StandardCharsets.UTF_8) : "";
            ok(zh.toLowerCase().contains("ключ компьютера не совпал"), "запись в журнале: " + lastLine(zh, "ключ"));
            ok(!zh.contains("0123456789abcdef"), "пропуска в журнале нет");
            ok(!Zhurnal.clean(good.toString()).contains(k1) && !zh.contains(k1) && !zh.contains(k2),
                    "в журнал не попадает отпечаток из ссылки");

            System.out.println("== без отпечатка к самоподписанному: " + none);
            int req1 = pc.requests.get();
            try {
                Http.get(none, "/stat", "0123456789abcdef", 5000);
                ok(false, "отказ");
            } catch (KeyMismatchException e) {
                ok(false, "отказ обычной проверкой, а не «ключ не совпал»");
            } catch (IOException e) {
                ok(true, "отказ обычной проверкой сертификата (" + e.getClass().getSimpleName() + ")");
            }
            pc.waitFinished(fin0 + 8, 5000);
            ok(pc.requests.get() == req1, "и тут запрос до сервера не дошёл");

            System.out.println("== сеанс: адрес с чужим ключом пропускается, дальше — верный");
            List<Url> order = new ArrayList<>();
            order.add(bad);
            order.add(good);
            Pc p = new Pc("ПК", "", "", "0123456789abcdef");
            p.relay = good.toString();
            ok(p.order(null).equals(Collections.singletonList(good)), "Pc.order без дома — только свой сервер: " + p.order(null));
            Api.Shown sh = null;
            try { sh = Api.pokazAny(order, "0123456789abcdef", 5555, "Проверка", Collections.singletonList("192.168.1.9")); }
            catch (IOException e) { ok(false, "pokazAny: " + e.getMessage()); }
            ok(sh != null && sh.url.equals(good), "«Показать мой экран» дошла по второму адресу: " + (sh == null ? "нет" : sh.url));

            p.home = base;
            ok(p.order(null).equals(Collections.singletonList(good)), "тот же VPS без ключа не остаётся запасным адресом");
            p.relay = base + "/#k=abc";
            ok(p.order(null).isEmpty(), "повреждённый отпечаток тоже не разрешает вход на тот же VPS без ключа");
            p.relay = good.toString();
            ok("PC 19".equals(Api.name(good, p.token)), "для имени достаточно одного title в ответе на /");
            try (Server other = new Server(ks2, pw)) {
                Url second = Url.parse("https://127.0.0.1:" + other.port + "/#k=" + k2);
                FutureTask<Boolean> first = new FutureTask<>(() -> Api.tokenOk(second, p.token));
                new Thread(first, "second-pc").start();
                boolean next = Api.tokenOk(second, p.token);
                ok(first.get(10, TimeUnit.SECONDS) && next && other.proofs.get() == 2,
                        "два одновременных входа на новый ПК используют один ключ");
                ok(pc.appKey.get() != null && other.appKey.get() != null && !pc.appKey.get().equals(other.appKey.get()),
                        "у разных ПК разные ключи приложения");
            }
            try (Server moved = new Server(ks1, pw)) {
                Url same = Url.parse("https://127.0.0.1:" + moved.port + "/#k=" + k1);
                ok(Api.tokenOk(same, p.token) && moved.appKey.get().equals(pc.appKey.get()),
                        "после смены порта у ПК остался тот же ключ приложения");
                moved.waitFinished(1, 3000);
                moved.shortChallenge = true;
                try {
                    Http.get(same, "/stat", p.token, 1500);
                    ok(false, "пришёл только 31 байт, нужен отказ по времени");
                } catch (SocketTimeoutException expected) {
                    ok(true, "пришёл только 31 байт, срок проверки истёк");
                }
                moved.waitFinished(2, 3000);
                ok(moved.finished.get() == 2 && moved.clientClosed && moved.requests.get() == 1 && moved.proofs.get() == 1,
                        "после неполного ответа приложение закрыло сокет без подписи и запроса");
            }
        }
    }

    static void parsing(String fp) throws IOException {
        Url u = Url.parse("https://203.0.113.7/#k=" + fp);
        ok(u.tls && u.host.equals("203.0.113.7") && u.port == 443 && fp.equals(u.key),
                "https://203.0.113.7/#k=… → https, 203.0.113.7, 443, отпечаток на месте");
        ok(u.toString().equals("https://203.0.113.7#k=" + fp), "запись: " + u);
        ok(u.hostHeader().equals("203.0.113.7") && u.shortText().equals("203.0.113.7"), "в Host и человеку — без отпечатка");
        ok(Url.parse(u.toString()).equals(u), "записанный адрес читается обратно тем же");
        ok(!u.equals(Url.parse("https://203.0.113.7")), "с отпечатком и без — разные адреса");
        Url u2 = Url.parse("https://203.0.113.7:8443/?a=1#x=2&k=" + fp);
        Url shared = Url.parse("https://203.0.113.7:7443/#k=" + fp);
        ok(shared.tls && shared.port == 7443 && fp.equals(shared.key) && shared.hostHeader().equals("203.0.113.7:7443")
                && Url.parse(shared.toString()).equals(shared), "Общий порт VPS и отпечаток сохраняются");
        ok(u2.port == 8443 && fp.equals(u2.key), "порт и путь перед #, k= не первым: " + u2);
        Url u3 = Url.parse("203.0.113.7#k=" + fp);
        ok(u3.tls && u3.port == 443 && fp.equals(u3.key), "без схемы, но с отпечатком — https: " + u3);
        Url u4 = Url.parse("HTTPS://203.0.113.7/#k=" + fp);
        ok(fp.equals(u4.key), "регистр отпечатка не трогается (схема заглавными)");
        ok(Url.parse("https://pc.example.net/").key.isEmpty(), "KeenDNS без отпечатка — key пуст (обычная проверка)");
        ok(Url.parse("https://pc.example.net/#top").key.isEmpty(), "фрагмент без k= — не отпечаток");
        ok(Url.parse("http://192.168.1.5:8787").key.isEmpty(), "адрес дома — без отпечатка");
        bad("https://203.0.113.7/#k=abc", "короткий отпечаток");
        bad("https://203.0.113.7/#k=" + fp.substring(1) + "!", "чужие знаки в отпечатке");
        bad("http://203.0.113.7/#k=" + fp, "отпечаток к http (без шифрования)");

        System.out.println("== ссылка ryadom://open с отпечатком");
        String enc = Http.enc("https://203.0.113.7/#k=" + fp);
        link("ryadom://open?u=" + enc + "&t=abc123", fp, "abc123", "u= закодирован целиком, #k= внутри");
        link("ryadom://open?u=" + Http.enc("https://203.0.113.7") + "&t=abc123&k=" + fp, fp, "abc123", "k= отдельным параметром");
        link("ryadom://open?u=https://203.0.113.7/#k=" + fp + "&t=abc123", fp, "abc123", "# в u= не закодирован");
        link("ryadom://open?u=" + Http.enc("https://203.0.113.7") + "&t=abc123#k=" + fp, fp, "abc123", "k= во фрагменте самой ссылки");
        link("ryadom://open?u=" + Http.enc("https://pc.example.net") + "&t=abc123", "", "abc123", "KeenDNS без отпечатка — как раньше");
        String other = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        ok(Pc.parseLink("ryadom://open?u=" + enc + "&k=" + other + "&t=abc") == null, "два разных отпечатка — ссылка не принимается");
        ok(Pc.parseLink("ryadom://open?u=" + Http.enc("https://203.0.113.7") + "&k=xyz") == null, "испорченный k= — ссылка не принимается");
        ok(Pc.parseLink("ryadom://open?u=" + Http.enc("http://203.0.113.7") + "&k=" + fp) == null, "k= к http — ссылка не принимается");

        System.out.println("== запись компьютера: адрес своего сервера с отпечатком");
        Pc p = new Pc("ПК", "http://192.168.1.5:8787", "https://pc.example.net", "tok");
        p.relay = Pc.norm("https://203.0.113.7/#k=" + fp);
        Pc q = Pc.listFromJson(Pc.listToJson(Collections.singletonList(p))).get(0);
        ok(q.relay.equals("https://203.0.113.7#k=" + fp), "сохранился и прочитался: " + q.relay);
        List<Url> ord = q.order("http://192.168.1.5:8787");
        ok(ord.size() == 3 && !ord.get(0).tls && fp.equals(ord.get(1).key) && ord.get(2).host.equals("pc.example.net"),
                "порядок: дом → свой сервер → прочие: " + ord);
        ok(q.order(null).get(0).key.equals(fp), "не дома — сначала свой сервер: " + q.order(null));
        ok(q.same("", "", "https://203.0.113.7/#k=" + fp), "тот же компьютер по адресу своего сервера");
        ok(!q.same("", "", "https://203.0.113.7/#k=" + other), "тот же адрес с другим ключом — не он");
        Pc old = Pc.fromMap(obj("{\"name\":\"Старый\",\"lan\":\"http://192.168.1.5:8787\",\"token\":\"t\"}"));
        ok(old.relay.isEmpty() && old.order("http://192.168.1.5:8787").size() == 1, "прежняя запись без relay читается как раньше");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(String s) throws IOException {
        return (Map<String, Object>) ru.raketo4ka.ryadom.net.Json.parse(s);
    }

    static void bad(String s, String what) {
        try {
            Url.parse(s);
            ok(false, what + " — отвергнут");
        } catch (IOException e) {
            ok(true, what + " — отвергнут (" + e.getMessage() + ")");
        }
    }

    static void link(String l, String fp, String tok, String what) throws IOException {
        String[] r = Pc.parseLink(l);
        if (r == null) { ok(false, what + ": ссылка не разобралась"); return; }
        Url u = Url.parse(r[0]);
        ok(u.host.equals("203.0.113.7") || u.host.equals("pc.example.net"), what + ": адрес " + u.shortText());
        ok(fp.equals(u.key) && tok.equals(r[1]), what + ": отпечаток " + (u.key.isEmpty() ? "нет" : "есть") + ", пропуск на месте");
    }

    interface Call { Object run() throws IOException; }

    /** Шаг, который должен пройти: исключение — провал с причиной, а не падение всей проверки. */
    static Object must(String what, Call c) {
        try {
            return c.run();
        } catch (IOException | RuntimeException e) {
            ok(false, what + ": " + e);
            return null;
        }
    }

    static void mismatch(String what, Call c) {
        try {
            c.run();
            ok(false, what + ": отказ");
        } catch (KeyMismatchException e) {
            ok(KeyMismatchException.TEXT.equals(e.getMessage()), what + ": отказ — «" + e.getMessage() + "»");
        } catch (IOException e) {
            ok(false, what + ": отказ, но не «ключ не совпал»: " + e);
        }
    }

    static String lastLine(String s, String word) {
        String hit = "";
        for (String l : s.split("\n")) if (l.toLowerCase().contains(word)) hit = l.trim();
        return hit.length() > 160 ? hit.substring(0, 160) + "…" : hit;
    }

    // ---------- ключи ----------

    static File keytool(File dir, String name, char[] pw) throws Exception {
        File ks = new File(dir, name + ".p12");
        String kt = new File(System.getProperty("java.home"), "bin" + File.separator
                + (File.separatorChar == '\\' ? "keytool.exe" : "keytool")).getPath();
        Process p = new ProcessBuilder(kt, "-genkeypair", "-alias", "pc", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "30", "-dname", "CN=ryadom-test-" + name, "-ext", "san=ip:127.0.0.1",
                "-keystore", ks.getPath(), "-storetype", "PKCS12",
                "-storepass", new String(pw), "-keypass", new String(pw))
                .redirectErrorStream(true).start();
        byte[] out = p.getInputStream().readAllBytes();
        if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0)
            throw new IOException("keytool: " + new String(out, StandardCharsets.UTF_8));
        return ks;
    }

    static KeyStore store(File ks, char[] pw) throws Exception {
        KeyStore k = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(ks)) { k.load(in, pw); }
        return k;
    }

    static X509Certificate cert(File ks, char[] pw) throws Exception {
        return (X509Certificate) store(ks, pw).getCertificate("pc");
    }

    static byte[] sha256(byte[] b) throws Exception { return MessageDigest.getInstance("SHA-256").digest(b); }

    static String b64url(byte[] b) { return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }

    /** Отпечаток, посчитанный openssl (x509 -pubkey → pkey -outform DER → dgst -sha256); нет openssl — null. */
    static String opensslKey(File dir, X509Certificate c) throws Exception {
        String exe = null;
        for (String p : new String[] { "C:\\Program Files\\Git\\usr\\bin\\openssl.exe", "C:\\Program Files\\Git\\mingw64\\bin\\openssl.exe" })
            if (new File(p).isFile()) { exe = p; break; }
        if (exe == null) return null;
        File pem = new File(dir, "c.pem"), pub = new File(dir, "pub.pem"), der = new File(dir, "pub.der"), h = new File(dir, "h.bin");
        Files.write(pem.toPath(), ("-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder().encodeToString(c.getEncoded())
                + "\n-----END CERTIFICATE-----\n").getBytes(StandardCharsets.US_ASCII));
        if (!sh(exe, "x509", "-in", pem.getPath(), "-pubkey", "-noout", "-out", pub.getPath())) return null;
        if (!sh(exe, "pkey", "-pubin", "-in", pub.getPath(), "-outform", "DER", "-out", der.getPath())) return null;
        if (!sh(exe, "dgst", "-sha256", "-binary", "-out", h.getPath(), der.getPath())) return null;
        return b64url(Files.readAllBytes(h.toPath()));
    }

    static boolean sh(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        return p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0;
    }

    // ---------- подставной ПК: TLS на петле ----------

    /**
     * TLS-сервер с ключом ks. На каждое соединение: рукопожатие, проверка приложения, запрос, ответ —
     * 101 на WebSocket, 204 на POST, 200 {"ok":1} на прочее. Считает соединения, удачные
     * рукопожатия, полученные запросы и байты прикладных данных.
     */
    static final class Server implements AutoCloseable {
        final SSLServerSocket ss;
        final int port;
        final String pin;
        final SecureRandom random = new SecureRandom();
        final AtomicReference<BigInteger> appKey = new AtomicReference<>();
        final AtomicInteger proofs = new AtomicInteger();
        volatile boolean shortChallenge, clientClosed;
        final AtomicInteger handshakes = new AtomicInteger(), requests = new AtomicInteger(),
                appBytes = new AtomicInteger(), finished = new AtomicInteger();

        Server(File ks, char[] pw) throws Exception {
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            KeyStore keys = store(ks, pw);
            pin = b64url(sha256(keys.getCertificate("pc").getPublicKey().getEncoded()));
            kmf.init(keys, pw);
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(kmf.getKeyManagers(), null, null);
            ss = (SSLServerSocket) c.getServerSocketFactory().createServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
            port = ss.getLocalPort();
            Thread t = new Thread(this::loop, "pc");
            t.setDaemon(true);
            t.start();
        }

        void loop() {
            while (!ss.isClosed()) {
                Socket s;
                try { s = ss.accept(); } catch (IOException e) { return; }
                Thread t = new Thread(() -> serve((SSLSocket) s), "pc-conn");
                t.setDaemon(true);
                t.start();
            }
        }

        boolean verify(InputStream in, OutputStream out) throws Exception {
            byte[] hello = in.readNBytes(8);
            appBytes.addAndGet(hello.length);
            if (!Arrays.equals(hello, new byte[] { 0, 82, 89, 65, 80, 80, 49, 10 })) return false;
            byte[] nonce = new byte[32];
            random.nextBytes(nonce);
            boolean cut = shortChallenge;
            out.write(nonce, 0, 7);
            out.flush();
            out.write(nonce, 7, cut ? 24 : 25);
            out.flush();
            if (cut) {
                try { clientClosed = in.read() == -1; }
                catch (SocketTimeoutException late) { clientClosed = false; }
                catch (IOException closed) { clientClosed = true; }
                return false;
            }
            byte[] modulus = in.readNBytes(256);
            byte[] signature = in.readNBytes(256);
            appBytes.addAndGet(modulus.length + signature.length);
            BigInteger n = new BigInteger(1, modulus);
            if (n.bitLength() != 2048 || signature.length != 256) return false;
            Signature check = Signature.getInstance("SHA256withRSA");
            check.initVerify(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, BigInteger.valueOf(65537))));
            check.update("Ryadom/VPS/1\n".getBytes(StandardCharsets.US_ASCII));
            check.update(pin.getBytes(StandardCharsets.US_ASCII));
            check.update((byte) 10);
            check.update(nonce);
            if (!check.verify(signature)) return false;
            if (!appKey.compareAndSet(null, n) && !n.equals(appKey.get())) return false;
            proofs.incrementAndGet();
            return true;
        }

        void serve(SSLSocket s) {
            try (SSLSocket x = s) {
                x.setSoTimeout(5000);
                try { x.startHandshake(); } catch (IOException e) { return; }
                handshakes.incrementAndGet();
                InputStream in = x.getInputStream();
                OutputStream out = x.getOutputStream();
                if (!verify(in, out)) return;
                StringBuilder head = new StringBuilder();
                int c;
                while ((c = in.read()) >= 0) {
                    appBytes.incrementAndGet();
                    head.append((char) c);
                    if (head.length() >= 4 && head.substring(head.length() - 4).equals("\r\n\r\n")) break;
                }
                if (head.length() == 0) return;
                String h = head.toString();
                if (!h.startsWith("GET ") && !h.startsWith("POST ")) return;
                requests.incrementAndGet();
                String resp;
                if (h.toLowerCase().contains("upgrade: websocket")) {
                    String key = "";
                    for (String l : h.split("\r\n")) if (l.toLowerCase().startsWith("sec-websocket-key:")) key = l.substring(18).trim();
                    String acc = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                            .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
                    resp = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + acc + "\r\n\r\n";
                } else if (h.startsWith("GET / HTTP/")) {
                    String title = "<title>PC 19</title>";
                    resp = "HTTP/1.1 200 OK\r\nContent-Length: " + title.length() + "\r\nConnection: close\r\n\r\n" + title;
                } else if (h.startsWith("POST /pokaz")) {
                    resp = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\ngo";
                } else if (h.startsWith("POST")) {
                    resp = "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n";
                } else {
                    resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 8\r\nConnection: close\r\n\r\n{\"ok\":1}";
                }
                out.write(resp.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                // POST: тело не ждём — Http.post тело ответа не читает, а сервер просто закрывает.
            } catch (Exception ignored) {
                // обрыв клиентом — обычное дело
            } finally {
                finished.incrementAndGet();
            }
        }

        void waitFinished(int n, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (finished.get() < n && System.currentTimeMillis() < end) Thread.sleep(20);
        }

        @Override public void close() throws IOException { ss.close(); }
    }
}
