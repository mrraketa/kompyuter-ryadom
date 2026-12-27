package ru.raketo4ka.ryadom.test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import ru.raketo4ka.ryadom.net.Api;
import ru.raketo4ka.ryadom.net.AuthException;
import ru.raketo4ka.ryadom.net.Discovery;
import ru.raketo4ka.ryadom.net.MirrorChoices;
import ru.raketo4ka.ryadom.net.Url;
import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * «Показать мой экран» с VPN (docs/pokaz.md, 23.11): просьба идёт по адресам компьютера
 * по очереди — домашний адрес, потом постоянный (через роутер). Адрес телефона в сети
 * уходит в теле: через роутер компьютер его из соединения не узнает. Только петля.
 * Собирать вместе с net/*:
 *   javac -d out src/ru/raketo4ka/ryadom/net/*.java test/.../PokazCheck.java
 *   java -cp out ru.raketo4ka.ryadom.test.PokazCheck
 */
public final class PokazCheck {
    static int fails;

    static void ok(boolean c, String what) {
        System.out.println((c ? "  ДА   " : "  НЕТ  ") + what);
        if (!c) fails++;
    }

    /** Подставной компьютер: для GET состояние задаём отдельно от ответа на просьбу. */
    static final class Pc implements AutoCloseable {
        final ServerSocket ss;
        final AtomicInteger hits = new AtomicInteger();
        final AtomicInteger posts = new AtomicInteger();
        volatile String last = "";
        volatile int stateCode = 200;
        volatile String state = "idle";

        Pc(int code, String body) throws IOException {
            this(code, body, 0);
        }

        Pc(int code, String body, int bodyDelayMs) throws IOException {
            ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            Thread t = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket c = ss.accept()) {
                        c.setSoTimeout(3000);
                        last = read(c.getInputStream());
                        hits.incrementAndGet();
                        boolean post = last.startsWith("POST ");
                        if (post) posts.incrementAndGet();
                        int status = post ? code : stateCode;
                        byte[] b = (post ? body : state).getBytes(StandardCharsets.UTF_8);
                        OutputStream o = c.getOutputStream();
                        if (bodyDelayMs < 0) {
                            o.write(("HTTP/1.1 " + status + " X\r\n").getBytes(StandardCharsets.US_ASCII));
                            o.flush();
                            continue;
                        }
                        o.write(("HTTP/1.1 " + status + " X\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                                + b.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                        if (bodyDelayMs > 0) {
                            o.flush();
                            Thread.sleep(bodyDelayMs);
                        }
                        o.write(b);
                        o.flush();
                    } catch (InterruptedException e) {
                        return;
                    } catch (IOException ignored) { }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        Url url() throws IOException { return Url.parse("http://127.0.0.1:" + ss.getLocalPort()); }

        @Override public void close() throws IOException { ss.close(); }
    }

    /** Заголовки и тело (по Content-Length) одним текстом. */
    static String read(InputStream in) throws IOException {
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        int m = 0;
        while (m < 4) {
            int b = in.read();
            if (b < 0) break;
            h.write(b);
            m = (b == '\r' || b == '\n') ? m + 1 : 0;
        }
        String head = h.toString("UTF-8");
        int len = 0;
        for (String l : head.split("\r\n"))
            if (l.toLowerCase().startsWith("content-length:")) len = Integer.parseInt(l.substring(15).trim());
        byte[] body = new byte[len];
        int got = 0;
        while (got < len) {
            int k = in.read(body, got, len - got);
            if (k < 0) break;
            got += k;
        }
        return head + new String(body, 0, got, StandardCharsets.UTF_8);
    }

    static Url dead() throws IOException {
        int p;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { p = s.getLocalPort(); }
        return Url.parse("http://127.0.0.1:" + p);
    }

    static final List<String> IPS = Arrays.asList("192.168.1.50", "192.168.1.51");

    /** Локальный адрес принимает запрос и молчит. На запасном ждём только начало TLS. */
    static void slowLan() throws Exception {
        InetAddress loop = InetAddress.getByName("127.0.0.1");
        try (ServerSocket lan = new ServerSocket(0, 1, loop); ServerSocket https = new ServerSocket(0, 1, loop)) {
            String local = "http://127.0.0.1:" + lan.getLocalPort();
            String home = "https://127.0.0.1:" + https.getLocalPort();
            ru.raketo4ka.ryadom.net.Pc saved = new ru.raketo4ka.ryadom.net.Pc("ПК", local, home, "tok123");
            ok(saved.order(null).equals(Collections.singletonList(Url.parse(home))),
                    "без ответа на поиск пробуем только сохранённый HTTPS");
            FutureTask<Api.Shown> request = new FutureTask<>(() ->
                    Api.pokazAny(saved.order(local), saved.token, 0, "Т", IPS));
            Thread t = new Thread(request);
            t.setDaemon(true);
            t.start();
            lan.setSoTimeout(4000);
            try (Socket first = lan.accept()) {
                first.setSoTimeout(3000);
                ok(read(first.getInputStream()).startsWith("POST /pokaz "), "сначала запрос по найденному адресу");
                long start = System.nanoTime();
                https.setSoTimeout(4500);
                try (Socket second = https.accept()) {
                    long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                    second.setSoTimeout(3000);
                    ok(second.getInputStream().read() == 22, "переход к HTTPS через " + ms + " мс, начат TLS");
                }
            }
            try {
                request.get(3, TimeUnit.SECONDS);
                ok(false, "без рукопожатия TLS нет подтверждения");
            } catch (ExecutionException e) {
                ok(e.getCause() instanceof IOException, "обрыв TLS — ошибка связи");
            }
        }
    }

    static void watch() throws Exception {
        for (String answer : Arrays.asList("go-watch", "ask-watch")) {
            try (Pc first = new Pc(403, ""); Pc pc = new Pc(200, answer + "\n"); Pc other = new Pc(200, "go")) {
                Api.Shown r = Api.pokazAny(Arrays.asList(first.url(), pc.url(), other.url()), "tok123", 0, "Т", IPS);
                ok(answer.equals(r.answer) && r.watch() && r.ask() == answer.startsWith("ask")
                        && pc.hits.get() == 1, answer + " — первый ответ без ожидания результата");
                for (String state : Arrays.asList("pending", "connecting", "pair", "denied", "started",
                        "failed", "cancelled", "idle")) {
                    pc.state = state + "\n";
                    ok(state.equals(r.state()) && pc.last.startsWith("GET /pokaz-state HTTP/1.1\r\n")
                            && pc.last.contains("\r\nCookie: t=tok123\r\n") && pc.last.endsWith("\r\n\r\n")
                            && !pc.last.contains("192.168.") && !pc.last.contains("port="), "состояние " + state);
                }
                for (String bad : Arrays.asList("", "denied extra", "pair\nstarted", "STARTED", "pair\0", "<html>pair</html>")) {
                    pc.state = bad;
                    ok("idle".equals(r.state()), "неизвестный ответ завершает ожидание");
                }
                pc.state = "started";
                int hits = pc.hits.get();
                Thread.currentThread().interrupt();
                try {
                    ok("idle".equals(r.state()) && pc.hits.get() == hits, "после отмены нового GET нет");
                } finally {
                    Thread.interrupted();
                }
                pc.stateCode = 404;
                ok("idle".equals(r.state()), "неподдерживаемый маршрут завершает ожидание");
                pc.stateCode = 401;
                try {
                    r.state();
                    ok(false, "401 на проверке результата должен остановить запрос");
                } catch (AuthException expected) {
                    ok(true, "401 при проверке результата — нужен вход");
                }
                ok(first.hits.get() == 1 && pc.posts.get() == 1 && other.hits.get() == 0,
                        "после подтверждения нет повторного POST и смены адреса");
            }
        }
        try (Pc pc = new Pc(200, "go-watch")) {
            Api.Shown r = Api.pokazAny(Collections.singletonList(pc.url()), "", 0, "Т", IPS);
            ok(!r.watch() && "idle".equals(r.state()) && pc.hits.get() == 1, "без пропуска нет GET");
        }
        try (Pc pc = new Pc(200, "maybe-watch")) {
            try {
                Api.pokazAny(Collections.singletonList(pc.url()), "tok123", 0, "Т", IPS);
                ok(false, "неизвестный ответ с суффиксом должен быть ошибкой");
            } catch (IOException expected) {
                ok(pc.hits.get() == 1 && !expected.getMessage().contains("maybe-watch"), "неизвестный ответ отклонён");
            }
        }
    }

    static void mirrorChoices() {
        var home = new ru.raketo4ka.ryadom.net.Pc("ПК","http://192.168.1.5:8787","","home");
        var laptop = new ru.raketo4ka.ryadom.net.Pc("ПК","http://192.168.1.6:8787","","laptop");
        var saved = Arrays.asList(home, laptop);
        var a = Discovery.parse("192.168.1.5", "{\"name\":\"ПК\",\"port\":8787}");
        var b = Discovery.parse("192.168.1.6", "{\"name\":\"ПК\",\"port\":8787}");
        var c = Discovery.parse("192.168.1.7", "{\"name\":\"ПК\",\"port\":8787}");
        var hits = Arrays.asList(a,b,c);
        a.sigAt = b.sigAt = 999;
        c.sigAt = 1000;
        b.signed.add("other");
        ok(MirrorChoices.current(saved,hits,1000,100).isEmpty(), "Показ экрана не выбирает ПК по имени или совпадению IP");
        a.signed.add(home.token);
        c.signed.add(home.token);
        var one = MirrorChoices.current(saved,hits,1000,100);
        ok(one.size()==1 && one.get(0).pc==home && one.get(0).hit==c, "Для одного ПК с двумя адресами выбираем свежий ответ");
        b.signed.add(laptop.token);
        ok(MirrorChoices.current(saved,hits,1000,100).size()==2, "Два связанных ПК с одинаковым именем требуют выбора");
        laptop.training = true;
        ok(MirrorChoices.current(saved,hits,1000,100).size()==1, "Учебный VPS исключён из показа по Wi-Fi");
        laptop.training = false;
        ok(MirrorChoices.current(saved,hits,1100,100).isEmpty(), "После истечения срока ответа не запрашиваем показ");
    }

    public static void main(String[] a) throws Exception {
        mirrorChoices();
        Zhurnal.open(java.nio.file.Files.createTempDirectory("ryadom-pokaz").toFile());

        System.out.println("== ответ компьютера доходит до телефона");
        watch();
        try (Pc go = new Pc(200, "go\n")) {
            Api.Shown r = Api.pokazAny(Collections.singletonList(go.url()), "tok123", 41234, "vivo V2419A", IPS);
            ok("go".equals(r.answer), "доверенный: ответ «go» прочитан (а не пусто) — «" + r.answer + "»");
            String q = go.last;
            ok(q.startsWith("POST /pokaz "), "запрос — POST /pokaz");
            ok(Arrays.asList(q.substring(q.indexOf("\r\n\r\n") + 4).split("&")).contains("watch=1"),
                    "в теле есть отдельное поле watch=1");
            ok(!r.watch() && !r.ask() && "idle".equals(r.state()) && go.hits.get() == 1, "старое go без GET");
            ok(q.contains("Cookie: t=tok123"), "пропуск в запросе");
            ok(q.contains("port=41234") && (q.contains("name=vivo+V2419A") || q.contains("name=vivo%20V2419A")),
                    "порт и имя в теле");
            ok(q.contains("ip=192.168.1.50%2C192.168.1.51") || q.contains("ip=192.168.1.50,192.168.1.51"),
                    "свои адреса Wi-Fi в теле (для пути через роутер)");
        }

        System.out.println("== домашний адрес недоступен (VPN) — идёт через постоянный");
        slowLan();
        try (Pc home = new Pc(200, "ask")) {
            Url lan = dead();
            Api.Shown r = Api.pokazAny(Arrays.asList(lan, home.url()), "tok123", 0, "Телефон", IPS);
            ok("ask".equals(r.answer) && r.url.equals(home.url()), "ответ «ask» через второй адрес");
            ok(!r.watch() && r.ask() && "idle".equals(r.state()) && home.hits.get() == 1, "старое ask без GET");
        }
        try (Pc page = new Pc(200, "<html>login</html>"); Pc home = new Pc(200, "go")) {
            Api.Shown r = Api.pokazAny(Arrays.asList(page.url(), home.url()), "tok123", 0, "Т", IPS);
            ok("go".equals(r.answer) && r.url.equals(home.url()) && page.hits.get() == 1 && home.hits.get() == 1,
                    "страница с кодом 200 не мешает получить подтверждение со второго адреса");
        }
        try (Pc empty = new Pc(200, "")) {
            try {
                Api.pokazAny(Collections.singletonList(empty.url()), "tok123", 0, "Т", IPS);
                ok(false, "пустой ответ не означает «Принять»");
            } catch (IOException e) {
                ok(empty.hits.get() == 1, "пустой ответ не означает «Принять»");
            }
        }

        System.out.println("== отказ на одном адресе — пробует следующий; пропуск не годен — стоп");
        try (Pc f403 = new Pc(403, ""); Pc home = new Pc(200, "ask")) {
            Api.Shown r = Api.pokazAny(Arrays.asList(f403.url(), home.url()), "tok123", 0, "Т", IPS);
            ok("ask".equals(r.answer) && f403.hits.get() == 1, "403 на первом → дошёл через второй");
        }
        try (Pc f401 = new Pc(401, ""); Pc home = new Pc(200, "ask")) {
            String got;
            try { Api.pokazAny(Arrays.asList(f401.url(), home.url()), "tok123", 0, "Т", IPS); got = "ответ"; }
            catch (AuthException e) { got = "auth"; }
            ok("auth".equals(got) && home.hits.get() == 0, "401 → «войти заново», второй адрес не трогаем (" + got + ")");
        }
        try (Pc f401 = new Pc(401, "", -1); Pc home = new Pc(200, "ask")) {
            try {
                Api.pokazAny(Arrays.asList(f401.url(), home.url()), "tok123", 0, "Т", IPS);
                ok(false, "401 с оборванными заголовками должен остановить запрос");
            } catch (AuthException expected) {
                ok(home.hits.get() == 0, "обрыв после 401 без перехода на второй адрес");
            }
        }
        try (Pc f401 = new Pc(401, "login", 2500); Pc home = new Pc(200, "ask")) {
            long start = System.nanoTime();
            try {
                Api.pokazAny(Arrays.asList(f401.url(), home.url()), "tok123", 0, "Т", IPS);
                ok(false, "401 с задержанным телом должен вызвать AuthException");
            } catch (AuthException e) {
                long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                ok(ms < 1800 && home.hits.get() == 0, "401 за " + ms + " мс, без ожидания тела и второго адреса");
            }
        }

        System.out.println("== все адреса не ответили / отказали");
        try (Pc f403 = new Pc(403, "")) {
            String got;
            try { Api.pokazAny(Arrays.asList(f403.url(), dead()), "tok123", 0, "Т", IPS); got = "ответ"; }
            catch (Api.Refused e) { got = "отказ: " + e.getMessage(); }
            catch (IOException e) { got = "связь: " + e.getMessage(); }
            ok(got.startsWith("отказ: ") && got.contains("домашн"), "403 и мёртвый → внятный отказ, а не ошибка связи — «" + got + "»");
        }
        {
            String got;
            try { Api.pokazAny(Arrays.asList(dead(), dead()), "tok123", 0, "Т", IPS); got = "ответ"; }
            catch (Api.Refused e) { got = "отказ"; }
            catch (IOException e) { got = "связь"; }
            ok("связь".equals(got), "оба мёртвые → ошибка связи (" + got + ")");
        }
        {
            String got;
            try { Api.pokazAny(Collections.<Url>emptyList(), "tok123", 0, "Т", IPS); got = "ответ"; }
            catch (IOException e) { got = "нет адреса"; }
            ok("нет адреса".equals(got), "адресов нет → ошибка, а не падение");
        }

        System.out.println(fails == 0 ? "ИТОГ: всё сошлось" : "ИТОГ: не сошлось " + fails);
        System.exit(fails == 0 ? 0 : 1);
    }
}
