package ru.raketo4ka.ryadom.test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import ru.raketo4ka.ryadom.net.Api;
import ru.raketo4ka.ryadom.net.AuthException;
import ru.raketo4ka.ryadom.net.Discovery;
import ru.raketo4ka.ryadom.net.Http;
import ru.raketo4ka.ryadom.net.InputLink;
import ru.raketo4ka.ryadom.net.Link;
import ru.raketo4ka.ryadom.net.Session;
import ru.raketo4ka.ryadom.net.Net;
import ru.raketo4ka.ryadom.net.Url;
import ru.raketo4ka.ryadom.net.VideoLink;
import ru.raketo4ka.ryadom.net.Ws;
import ru.raketo4ka.ryadom.net.Frame;
import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * Проверка клиентских правок телефона на настольной Java, без программы на ПК:
 * привязка к Wi-Fi (Т-2), отпускание кнопок после обрыва (П-2), повтор и потолок
 * разрешения при неудаче декодера (Т-4; QSet, VideoDec и AudioOut — через отражение, они
 * не публичные; android.jar нужен и при запуске — заглушки, их методы не зовутся), все
 * адреса имени (Т-1), цель запаса звука (Т-5), сторож картинки (П-9), 401 на кабеле
 * (П-10). Сеть — только петля, свой адрес в сети (П-10) и недостижимый TEST-NET.
 * Собирать вместе с net/*, QSet.java, VideoDec.java, AudioOut.java (-cp android.jar).
 *   java KlientCheck
 *   java -Djava.net.preferIPv6Addresses=true KlientCheck t1   — перебор адресов (Т-1), ::1 впереди
 */
public final class KlientCheck {
    static int fails;

    static void ok(boolean c, String what) {
        System.out.println((c ? "  ДА   " : "  НЕТ  ") + what);
        if (!c) fails++;
    }

    public static void main(String[] a) throws Exception {
        // Только перебор адресов — для запуска с -Djava.net.preferIPv6Addresses=true
        // (с ним петля по умолчанию ::1, и подставные ПК остальных проверок мимо).
        if (a.length > 0 && a[0].equals("t1")) {
            adresa();
            System.out.println(fails == 0 ? "ИТОГ: всё сошлось" : "ИТОГ: не сошлось " + fails);
            System.exit(fails == 0 ? 0 : 1);
        }
        // Журнал (Т-6) — во временную папку: его пишут и все проверки ниже, а zhurnal() в конце читает.
        jdir = java.nio.file.Files.createTempDirectory("ryadom-zhurnal").toFile();
        Zhurnal.open(jdir);
        System.out.println("== Т-2: адреса домашней сети через Wi-Fi");
        wifi();
        System.out.println("== П-2: отпускание после обрыва и при закрытии");
        otpusk();
        System.out.println("== Т-4: декодер не собрался — пауза, потолок разрешения");
        dekoder();
        System.out.println("== Т-1: все адреса имени, сначала IPv4");
        adresa();
        System.out.println("== Т-5: цель запаса звука и запуск дорожки");
        zvuk();
        System.out.println("== П-9: сторож картинки — канал жив, кадров нет");
        storozh();
        System.out.println("== П-10: отказ (401) на кабеле — сначала следующий адрес");
        kabel401();
        System.out.println("== Т-24: ответ 403 — не «нужен код», 401 — как раньше");
        kod403();
        System.out.println("== Т-9: ping не ждёт занятой записи");
        pingZanyato();
        System.out.println("== Т-10: поиск адреса имени со сроком и прошлым ответом");
        dnsSrok();
        System.out.println("== Т-6: журнал — шаги связи, причина обрыва, без секретов, кольцо, частота");
        zhurnal();
        System.out.println(fails == 0 ? "ИТОГ: всё сошлось" : "ИТОГ: не сошлось " + fails);
        System.exit(fails == 0 ? 0 : 1);
    }

    /** Подставная «Wi-Fi»: что спросили и что привязали. */
    static final class FakeLan implements Net.Lan {
        volatile Object answer;
        volatile boolean failBind;
        final List<InetAddress> asked = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger tcpBinds = new AtomicInteger(), udpBinds = new AtomicInteger();

        @Override public Object wifi(InetAddress a) {
            asked.add(a);
            return answer;
        }

        @Override public void bind(Object net, Socket s) throws IOException {
            tcpBinds.incrementAndGet();
            if (failBind) throw new IOException("EPERM");
        }

        @Override public void bind(Object net, DatagramSocket s) throws IOException {
            udpBinds.incrementAndGet();
            if (failBind) throw new IOException("EPERM");
        }
    }

    static void wifi() throws Exception {
        InetAddress pc = InetAddress.getByName("192.168.1.5");
        ok(Net.inSubnet(pc, InetAddress.getByName("192.168.1.77"), 24), "192.168.1.5 в подсети 192.168.1.77/24");
        ok(!Net.inSubnet(pc, InetAddress.getByName("192.168.0.77"), 24), "192.168.1.5 не в 192.168.0.77/24");
        ok(Net.inSubnet(InetAddress.getByName("10.1.200.3"), InetAddress.getByName("10.1.0.1"), 16), "10.1.200.3 в 10.1.0.1/16");
        ok(Net.inSubnet(InetAddress.getByName("192.168.1.130"), InetAddress.getByName("192.168.1.129"), 25)
                && !Net.inSubnet(InetAddress.getByName("192.168.1.3"), InetAddress.getByName("192.168.1.129"), 25),
                "префикс не по границе байта (/25)");
        ok(!Net.inSubnet(pc, InetAddress.getByName("fe80::1"), 64), "IPv4 и IPv6 не путаются");
        ok(!Net.inSubnet(pc, InetAddress.getByName("192.168.1.1"), 0), "нулевой префикс — не подсеть");

        ok(Net.lanCandidate(Url.parse("http://192.168.1.5:8787")), "http на IP — кандидат для Wi-Fi");
        ok(!Net.lanCandidate(Url.parse("https://pc.example.net")), "постоянный адрес (https) — сетью по умолчанию");
        ok(!Net.lanCandidate(Url.parse("http://127.0.0.1:8787")), "кабель (петля) — не трогаем");
        String key = "#k=" + "A".repeat(43);
        for (String ip : new String[]{"10.1.2.3", "172.16.0.1", "172.31.255.253", "192.168.1.4"}) {
            Url qr = Url.parse("https://" + ip + ":58682/" + key);
            ok(Net.lanCandidate(qr) && qr.toString().endsWith(key), "локальный QR идёт через Wi-Fi с ключом " + ip);
        }
        for (String host : new String[]{"172.15.0.1", "172.32.0.1", "127.0.0.1", "203.0.113.7",
                "10.example.test", "192.168.1.5.example.test", "192.168.400.2", "10.0.01.1"})
            ok(!Net.lanCandidate(Url.parse("https://" + host + "/" + key)), "не выбираем Wi-Fi для " + host);
        ok(!Net.lanCandidate(Url.parse("https://192.168.1.4")), "обычный HTTPS без ключа — сеть по умолчанию");

        FakeLan l = new FakeLan();
        Net.lan = l;
        try {
            // TEST-NET-1: не отвечает никто, соединение кончится сроком — нам важна только привязка.
            Url far = Url.parse("http://192.0.2.1:8787");
            l.answer = null;
            tryGet(far);
            ok(l.asked.contains(InetAddress.getByName("192.0.2.1")) && l.tcpBinds.get() == 0,
                    "Wi-Fi по умолчанию (wifi → null): спросили, но не привязывали");
            l.answer = "wifi";
            tryGet(far);
            ok(l.tcpBinds.get() == 1, "Wi-Fi не по умолчанию: сокет привязан к ней");
            l.failBind = true;
            String err = tryGet(far);
            ok(l.tcpBinds.get() == 2 && !"EPERM".equals(err), "привязка не удалась (VPN) — соединяемся как раньше (" + err + ")");
            l.failBind = false;
            l.asked.clear();
            tryGet(Url.parse("http://127.0.0.1:1"));
            ok(l.asked.isEmpty(), "на петлю Wi-Fi не спрашиваем");

            // Поиск: подставной ответчик на петле; через «Wi-Fi» уходит второй сокет.
            try (DatagramSocket resp = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) {
                resp.setSoTimeout(200);
                Set<Integer> from = ConcurrentHashMap.newKeySet();
                Thread rt = new Thread(() -> {
                    byte[] buf = new byte[512];
                    byte[] ans = "{\"name\":\"Дом\",\"port\":8787}".getBytes(StandardCharsets.UTF_8);
                    while (!resp.isClosed()) {
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        try { resp.receive(p); } catch (IOException e) { continue; }
                        from.add(p.getPort());
                        try { resp.send(new DatagramPacket(ans, ans.length, p.getAddress(), p.getPort())); }
                        catch (IOException ignored) { }
                    }
                });
                rt.setDaemon(true);
                rt.start();
                AtomicInteger found = new AtomicInteger();
                Discovery d = new Discovery(f -> found.incrementAndGet(), resp.getLocalPort());
                d.onlyExtra = true;
                d.extra.add(InetAddress.getByName("127.0.0.1"));
                l.answer = "wifi";
                l.udpBinds.set(0);
                d.start();
                Thread.sleep(700);
                ok(from.size() == 2 && l.udpBinds.get() == 1 && found.get() >= 4,
                        "поиск: запросы с двух сокетов (обычный и Wi-Fi), ответы приняты обоими (" + from.size() + ", " + found.get() + ")");
                l.answer = null;
                from.clear();
                Thread.sleep(2300);
                ok(from.size() == 1, "Wi-Fi снова по умолчанию — второй сокет закрыт, спрашиваем одним");
                l.answer = "wifi2";
                l.failBind = true;
                from.clear();
                Thread.sleep(2100);
                ok(from.size() == 1 && l.udpBinds.get() == 2, "привязать поиск не вышло — ищем одним сокетом");
                d.stop();
            }
        } finally {
            Net.lan = null;
        }
    }

    /** Подставной компьютер: принимает канал ввода, читает сообщения. */
    static final class FakePc implements AutoCloseable {
        final ServerSocket ss;
        Socket c;
        InputStream in;
        OutputStream out;

        FakePc() throws IOException {
            ss = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());
            ss.setSoTimeout(5000);
        }

        Url url() throws IOException { return Url.parse("http://127.0.0.1:" + ss.getLocalPort()); }

        void accept() throws Exception {
            c = ss.accept();
            c.setSoTimeout(3000);
            in = c.getInputStream();
            out = c.getOutputStream();
            NetCheck.wsAccept(in, out);
        }

        String text() throws IOException {
            byte[] m = NetCheck.wsRead(in);
            return m == null ? null : new String(m, StandardCharsets.UTF_8);
        }

        /** Обрыв со стороны компьютера: что ушло после, до него не дошло. */
        void drop() throws IOException { c.close(); }

        @Override public void close() throws IOException {
            if (c != null) c.close();
            ss.close();
        }
    }

    static boolean waitUp(InputLink l, boolean up) throws InterruptedException {
        long t0 = System.currentTimeMillis();
        while (l.isUp() != up && System.currentTimeMillis() - t0 < 4000) Thread.sleep(10);
        return l.isUp() == up;
    }

    static void otpusk() throws Exception {
        try (FakePc pc = new FakePc()) {
            Session ses = new Session(Collections.singletonList(pc.url()), "abc");
            InputLink in = new InputLink(ses);
            ses.add(in);
            ses.start();
            try {
                pc.accept();
                ok(waitUp(in, true), "канал ввода поднялся");
                // Левая кнопка: нажали, отпустили — отпускание ушло, но канал тут же умер.
                in.cmd("c=d&b=l");
                ok("c=d&b=l".equals(pc.text()), "нажатие дошло");
                in.cmd("c=u&b=l");
                ok("c=u&b=l".equals(pc.text()), "отпускание ушло в канал");
                pc.drop();
                ok(waitUp(in, false), "обрыв замечен");
                pc.accept();
                ok(waitUp(in, true), "канал поднялся снова");
                ok("c=u&b=l".equals(pc.text()), "первым делом — повтор отпускания: прежнее могло пропасть в обрыве");
                // Клавиша зажата, канал умер: отпустить после подъёма.
                in.cmd("c=kd&k=16");
                ok("c=kd&k=16".equals(pc.text()), "клавиша Shift нажата");
                pc.drop();
                ok(waitUp(in, false), "обрыв с зажатой клавишей");
                in.cmd("c=ku&k=16");            // пока связи нет — теряется, как и раньше
                pc.accept();
                ok(waitUp(in, true), "канал поднялся");
                ok("c=ku&k=16".equals(pc.text()), "отпускание клавиши, потерянное без связи, ушло после подъёма");
                // Щелчок и сочетание не держатся: после обрыва повторять нечего.
                in.cmd("c=k&b=l&m=");
                ok("c=k&b=l&m=".equals(pc.text()), "щелчок дошёл");
                pc.drop();
                waitUp(in, false);
                pc.accept();
                ok(waitUp(in, true), "канал поднялся");
                in.cmd("c=w&d=120");
                ok("c=w&d=120".equals(pc.text()), "после обрыва без зажатого — лишних отпусканий нет");
                // Свернули приложение: отпустить зажатое через очередь.
                in.cmd("c=d&b=l");
                ok("c=d&b=l".equals(pc.text()), "снова нажата левая");
                in.releaseAll();
                ok("c=u&b=l".equals(pc.text()), "уход в фон: левая отпущена");
                in.releaseAll();
                in.cmd("c=w&d=1");
                ok("c=w&d=1".equals(pc.text()), "отпущенное повторно не отпускается");
                // Геймпад: держали кнопку, канал умер — после подъёма «всё отпущено».
                byte[] held = { (byte) 0xB0, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0 };
                in.pad(held);
                byte[] g = NetCheck.wsRead(pc.in);
                ok(g != null && Arrays.equals(g, held), "кадр геймпада с нажатой кнопкой дошёл");
                pc.drop();
                waitUp(in, false);
                pc.accept();
                ok(waitUp(in, true), "канал поднялся");
                // Левую отпустили меньше 20 с назад — её отпускание тоже повторится (другим потоком).
                byte[] n = NetCheck.wsRead(pc.in);
                byte[] n2 = NetCheck.wsRead(pc.in);
                boolean textFirst = n != null && n.length > 0 && n[0] == 'c';
                String other = new String(textFirst ? n : n2, StandardCharsets.UTF_8);
                if (textFirst) n = n2;
                ok("c=u&b=l".equals(other), "недавно отпущенная левая отпущена ещё раз");
                ok(n != null && n.length == 14 && n[0] == (byte) 0xB0 && n[1] == 1 && Arrays.equals(Arrays.copyOfRange(n, 2, 14), new byte[12]),
                        "геймпад: после подъёма «всё отпущено» (B0, номер 1, нули)");
                // Закрытие просмотра: отпустить сразу, в потоке вызова.
                in.cmd("c=d&b=l");
                ok("c=d&b=l".equals(pc.text()), "нажата левая перед закрытием");
                ok(in.releaseAllNow().isEmpty() && "c=u&b=l".equals(pc.text()), "закрытие: левая отпущена сразу, долга нет");
                in.cmd("c=d&b=l");
                pc.text();
                pc.drop();
                waitUp(in, false);
                java.util.Set<String> left = in.releaseAllNow();
                ok(left.contains("b=l"), "закрытие без связи: отпускание остаётся долгом (" + left + ")");
                ses.stop();
                // Новый сеанс того же компьютера забирает долг.
                Session ses2 = new Session(Collections.singletonList(pc.url()), "abc");
                InputLink in2 = new InputLink(ses2);
                ses2.add(in2);
                in2.owe(left);
                ses2.start();
                try {
                    pc.accept();
                    ok(waitUp(in2, true) && "c=u&b=l".equals(pc.text()), "новый канал ввода первым отпускает долг прежнего");
                } finally {
                    ses2.stop();
                }
            } finally {
                ses.stop();
            }
        }
    }

    static Object call(String cls, String name, Object... args) throws Exception {
        for (java.lang.reflect.Method m : Class.forName("ru.raketo4ka.ryadom." + cls).getDeclaredMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
            m.setAccessible(true);
            return m.invoke(null, args);
        }
        throw new NoSuchMethodException(name);
    }

    /** Потолок от неудачи декодера, экран компьютера выше потолка (как было до правки «авто»). */
    static int res(int res, int kbps, int cap) throws Exception { return res(res, kbps, cap, true, 0); }

    static int res(int res, int kbps, int cap, boolean hard, int srcH) throws Exception {
        return (Integer) call("QSet", "resCapped", res, kbps, cap, hard, srcH);
    }

    static void dekoder() throws Exception {
        int[] w = new int[8];
        for (int i = 1; i < 8; i++) w[i] = (Integer) call("VideoDec", "retryWait", i);
        ok(w[1] == 0 && w[2] == 500 && w[3] == 1000 && w[4] == 2000 && w[5] == 4000 && w[6] == 8000 && w[7] == 8000,
                "пауза перед новым ключевым кадром: сразу, 0,5, 1, 2, 4, 8, 8 с (" + Arrays.toString(w) + ")");
        // Набор человека: 0 — авто, 1 — родное, иначе высота.
        ok(res(1, 50000, 0) == 1 && res(0, 50000, 0) == 0 && res(720, 6000, 0) == 720, "без потолка — разрешение как в наборе");
        ok(res(1, 50000, 1080) == 1080, "родное при потолке 1080 → 1080");
        ok(res(1440, 50000, 1080) == 1080 && res(720, 50000, 1080) == 720, "своё разрешение — не выше потолка");
        ok(res(0, 50000, 1080) == 1080, "авто при большом потоке (родное) → потолок 1080");
        ok(res(0, 3000, 1080) == 0 && res(0, 1200, 720) == 0, "авто, которое и так не выше потолка, остаётся авто");
        ok(res(0, 3000, 720) == 720, "авто 1080 при потолке 720 → 720");
        // Потолок лишь по словам декодера (1920×1088 у недорогих MediaTek/Unisoc): «авто» не трогаем,
        // пока экран компьютера неизвестен или не выше потолка, — подстройку разрешения делает ПК.
        ok(res(0, 6000, 1080, false, 0) == 0, "«В дороге» 6 Мбит/с, авто, потолок по словам декодера, экран неизвестен → авто");
        ok(res(0, 6000, 1080, false, 1080) == 0 && res(0, 50000, 1080, true, 1080) == 0,
                "экран компьютера 1080 не выше потолка 1080 → авто (даже после неудачи)");
        ok(res(0, 6000, 1080, false, 1440) == 1080, "экран компьютера 1440 выше потолка 1080, поток 6 Мбит/с → 1080");
        ok(res(0, 3000, 1080, false, 1440) == 0, "экран 1440, поток 3 Мбит/с — ПК и так даст 1080 → авто");
        ok(res(0, 6000, 1080, true, 0) == 1080, "неудача декодера, экран неизвестен, поток 6 Мбит/с → 1080");
        ok(res(1, 6000, 1080, false, 0) == 1080 && res(1440, 6000, 1080, false, 0) == 1080,
                "родное и своё 1440 — предварительный потолок 1080 применяется");
        // Без android-декодера (настольная Java) возможности не узнать — «тянет» всё.
        ok((Integer) call("VideoDec", "fitHeight", 2560, 1440) == 1080, "2560×1440 не собрался → следующая ступень 1080");
        ok((Integer) call("VideoDec", "fitHeight", 3840, 2160) == 1440, "3840×2160 → 1440");
        ok((Integer) call("VideoDec", "fitHeight", 1920, 1080) == 720, "1920×1080 → 720");
        ok((Integer) call("VideoDec", "fitHeight", 1280, 720) == 0, "720 и ниже — снижать некуда");
        ok((Integer) call("VideoDec", "cap") == 0, "до подключения: декодер не ответил о возможностях — без потолка");
    }

    /**
     * Т-1. Порядок адресов — без сети. Перебор — на имени localhost: с
     * -Djava.net.preferIPv6Addresses=true первым приходит ::1, а подставной ПК слушает
     * только 127.0.0.1 (как настоящий — только IPv4). Прежний код брал первый адрес и не
     * соединялся.
     */
    static void adresa() throws Exception {
        InetAddress a6 = InetAddress.getByName("2001:db8::1"), b4 = InetAddress.getByName("192.0.2.7"),
                c6 = InetAddress.getByName("2001:db8::2"), d4 = InetAddress.getByName("198.51.100.3");
        List<InetAddress> o = Net.v4First(new InetAddress[] { a6, b4, c6, d4 });
        ok(o.equals(Arrays.asList(b4, d4, a6, c6)), "сначала IPv4 в порядке DNS, потом IPv6 (" + o + ")");
        ok(Net.v4First(new InetAddress[] { a6 }).equals(Collections.singletonList(a6)), "только IPv6 — пробуем его");

        InetAddress[] lh = InetAddress.getAllByName("localhost");
        boolean v6first = lh.length > 1 && !(lh[0] instanceof java.net.Inet4Address);
        System.out.println("       localhost → " + Arrays.toString(lh));
        try (ServerSocket ss = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            Thread t = new Thread(() -> {
                try (Socket c = ss.accept()) {
                    c.setSoTimeout(2000);
                    InputStream in = c.getInputStream();
                    int st = 0;
                    while (st < 4) {
                        int b = in.read();
                        if (b < 0) break;
                        st = (b == '\r' || b == '\n') ? st + 1 : 0;
                    }
                    c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                            .getBytes(StandardCharsets.US_ASCII));
                } catch (IOException ignored) { }
            });
            t.setDaemon(true);
            t.start();
            String err;
            int code = -1;
            try {
                code = Http.get(Url.parse("http://localhost:" + ss.getLocalPort()), "/", null, 2000).code;
                err = "";
            } catch (IOException e) { err = String.valueOf(e.getMessage()); }
            ok(code == 200, "имя с IPv6 первым (" + (v6first ? "::1 впереди" : "IPv6 не впереди — проверка слабее")
                    + "), ПК только на IPv4 → соединились по IPv4 " + err);
        }
        String err = "";
        try { Http.get(Url.parse("http://no-such-host.invalid:8787"), "/", null, 1000); }
        catch (IOException e) { err = e.getClass().getSimpleName(); }
        ok(!err.isEmpty(), "имени нет — ошибка соединения, а не падение (" + err + ")");
    }

    /**
     * Т-5. Android 8–11: дорожка ~300 мс, режим «без заминок» — цель до 500. Прежде цель
     * росла выше ёмкости, запись упиралась в полный буфер, и play() не звался никогда.
     */
    static void zvuk() throws Exception {
        int mx = Integer.MAX_VALUE;
        ok((Integer) call("AudioOut", "top", 150, 500, 300) == 250, "без заминок, дорожка 300 мс → цель не выше 250");
        ok((Integer) call("AudioOut", "top", 150, 500, 1000) == 500, "Android 12+, дорожка 1000 мс → до 500, как было");
        ok((Integer) call("AudioOut", "top", 40, 300, 300) == 250 && (Integer) call("AudioOut", "top", 20, 80, 300) == 80,
                "авто и вплотную на малой дорожке");
        ok((Integer) call("AudioOut", "top", 150, 500, 120) == 150, "дорожка меньше нижней границы — цель не ниже границы режима");
        ok((Integer) call("AudioOut", "top", 40, 300, mx) == 300, "ёмкость не известна — потолок режима");
        ok(!(Boolean) call("AudioOut", "startNow", 59L, 60, mx, false) && (Boolean) call("AudioOut", "startNow", 60L, 60, mx, false),
                "обычный запуск — по цели 60 мс");
        ok(!(Boolean) call("AudioOut", "startNow", 240L, 500, 300, false) && (Boolean) call("AudioOut", "startNow", 250L, 500, 300, false),
                "цель 500 выше дорожки 300 → старт на 250, а не никогда");
        ok((Boolean) call("AudioOut", "startNow", 100L, 500, mx, true), "дорожка полна (взяла не всё) — старт сразу");
        // Пакеты по 10 мс в дорожку на 300 мс, «застрявшая» цель 500: прежнее условие и новое.
        long buf = 0;
        boolean oldStart = false, newStart = false;
        int newAt = -1;
        for (int i = 0; i < 100 && !newStart; i++) {
            int w = buf + 10 <= 300 ? 10 : (int) (300 - buf);
            buf += w;
            if (buf >= 500) oldStart = true;
            if ((Boolean) call("AudioOut", "startNow", buf, 500, 300, w < 10)) { newStart = true; newAt = (int) buf; }
        }
        ok(!oldStart && newStart && newAt == 250, "дорожка 300 мс, цель 500: прежде не заиграла бы, теперь — с " + newAt + " мс");
    }

    /**
     * П-9. Подставной ПК держит канал картинки живым (текст раз в 0,4 с — как pong), а
     * кадров не шлёт: сторож переоткрывает канал. Срок 20 с в проверке — 1,5 с (через
     * отражение), удвоение после неудачи, сброс по кадру, молчание при hold.
     */
    static void storozh() throws Exception {
        java.lang.reflect.Field qf = VideoLink.class.getDeclaredField("quietMs");
        qf.setAccessible(true);
        java.lang.reflect.Method st = VideoLink.class.getDeclaredMethod("starved", long.class);
        st.setAccessible(true);
        AtomicInteger accepts = new AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean frames = new java.util.concurrent.atomic.AtomicBoolean();
        try (ServerSocket ss = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            Thread srv = new Thread(() -> {
                while (!ss.isClosed()) {
                    try {
                        Socket c = ss.accept();
                        Thread h = new Thread(() -> {
                            try (Socket cc = c) {
                                OutputStream out = cc.getOutputStream();
                                NetCheck.wsAccept(cc.getInputStream(), out);
                                accepts.incrementAndGet();
                                while (true) {
                                    // Двух байтов с типом кадра недостаточно для сброса таймера.
                                    // В рабочей фазе шлём заголовок 14 байт и непустую нагрузку.
                                    if (!frames.get()) out.write(new byte[] { (byte) 0x82, 2, (byte) 0xA2, 0 });
                                    else for (int i = 0; i < 20; i++) out.write(new byte[] {
                                            (byte) 0x82, 20, (byte) 0xA2, 1, 0, 0, 0, 0, 16, 0, 16, 0, 16, 0, 16, 0,
                                            0, 0, 0, 1, 9, 16 });
                                    NetCheck.wsText(out, "x");
                                    Thread.sleep(300);
                                }
                            } catch (Exception ignored) { }
                        });
                        h.setDaemon(true);
                        h.start();
                    } catch (IOException ignored) { }
                }
            });
            srv.setDaemon(true);
            srv.start();
            Session ses = new Session(Collections.singletonList(Url.parse("http://127.0.0.1:" + ss.getLocalPort())), "abc");
            VideoLink v = new VideoLink(ses, new VideoLink.Sink() {
                @Override public void onFrame(Frame f) { }
                @Override public void onTiles(Frame.Tiles t) { }
                @Override public void onVideoOpen() { }
            });
            ses.add(v);
            ses.start();
            try {
                long t0 = System.currentTimeMillis();
                while (accepts.get() < 1 && System.currentTimeMillis() - t0 < 4000) Thread.sleep(20);
                qf.setInt(v, 1500);
                Thread.sleep(1000);
                ok(accepts.get() == 1 && v.starves == 0, "1 с без кадров при сроке 1,5 с — канал не трогаем");
                t0 = System.currentTimeMillis();
                while (accepts.get() < 2 && System.currentTimeMillis() - t0 < 4000) Thread.sleep(20);
                ok(accepts.get() == 2 && v.starves == 1 && qf.getInt(v) == 3000,
                        "канал жив, кадров нет → переоткрыт, следующий срок вдвое (" + accepts.get() + ", " + v.starves + ", " + qf.getInt(v) + ")");
                // Причина — «нет кадров», а не «Socket closed» оборванного нами же чтения (Т-6).
                ok(v.lastError.startsWith("нет кадров"), "причина переоткрытия сохранилась: " + v.lastError);
                frames.set(true);
                t0 = System.currentTimeMillis();
                while (v.frames < 30 && System.currentTimeMillis() - t0 < 2400) Thread.sleep(20);
                ok(v.frames >= 30 && qf.getInt(v) == 20000 && v.starves == 1 && accepts.get() == 2, "кадры пошли (30+) — срок снова 20 с, канал не трогаем");
                // Кадры шли и встали — это и есть умершая отправка: порог остаётся 20 с, не удваивается.
                frames.set(false);
                // Пачка, ушедшая до остановки, ещё в пути: каждый её кадр ставит порог 20 с обратно.
                Thread.sleep(500);
                qf.setInt(v, 1500);
                t0 = System.currentTimeMillis();
                while (accepts.get() < 3 && System.currentTimeMillis() - t0 < 4000) Thread.sleep(20);
                ok(accepts.get() == 3 && v.starves == 2 && qf.getInt(v) == 20000,
                        "кадры шли и встали → переоткрыт, порог снова 20 с (" + v.starves + ", " + qf.getInt(v) + ")");
                long now = Net.now();       // часы сторожа — монотонные (Т-8)
                v.hold(true);
                ok(st.invoke(v, now + 1_000_000L) == null, "приложение не на экране (hold) — сторож молчит хоть сколько");
                v.hold(false);
                ok(st.invoke(v, now + 15_000L) == null && st.invoke(v, now + 21_000L) != null,
                        "вернулись — отсчёт заново: 15 с — тихо, 21 с — переоткрыть");
            } finally {
                ses.stop();
            }
        }
    }

    /** Подставной ПК: на каждое соединение — 401 или живой канал (текст раз в 0,3 с). */
    static final class AuthPc implements AutoCloseable {
        final ServerSocket ss;
        final AtomicInteger hits = new AtomicInteger();

        AuthPc(InetAddress at, boolean refuse) throws IOException { this(at, refuse ? 401 : 0); }

        /** code — чем отвечать на любой запрос (401, 403…); 0 — пускать в канал. */
        AuthPc(InetAddress at, int code) throws IOException {
            boolean refuse = code != 0;
            ss = new ServerSocket(0, 8, at);
            Thread t = new Thread(() -> {
                while (!ss.isClosed()) {
                    try {
                        Socket c = ss.accept();
                        hits.incrementAndGet();
                        Thread h = new Thread(() -> {
                            try (Socket cc = c) {
                                OutputStream out = cc.getOutputStream();
                                if (refuse) {
                                    InputStream in = cc.getInputStream();
                                    int st = 0;
                                    while (st < 4) {
                                        int x = in.read();
                                        if (x < 0) break;
                                        st = (x == '\r' || x == '\n') ? st + 1 : 0;
                                    }
                                    out.write(("HTTP/1.1 " + code + (code == 401 ? " Unauthorized" : " Forbidden")
                                            + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                                    out.flush();
                                    return;
                                }
                                NetCheck.wsAccept(cc.getInputStream(), out);
                                while (true) {
                                    NetCheck.wsText(out, "x");
                                    Thread.sleep(300);
                                }
                            } catch (Exception ignored) { }
                        });
                        h.setDaemon(true);
                        h.start();
                    } catch (IOException ignored) { }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        Url url(String host) throws IOException { return Url.parse("http://" + host + ":" + ss.getLocalPort()); }

        @Override public void close() throws IOException { ss.close(); }
    }

    /** Сеанс с двумя каналами (картинка и ввод) на адресах urls: сколько раз попросил код. */
    static int[] runAuth(List<Url> urls, long ms, Session[] out) throws Exception {
        Session ses = new Session(urls, "abc");
        AtomicInteger asked = new AtomicInteger();
        ses.setListener(new Session.Listener() {
            @Override public void onLinkState(boolean up) { }
            @Override public void onAuthFailed() { asked.incrementAndGet(); }
        });
        VideoLink v = new VideoLink(ses, new VideoLink.Sink() {
            @Override public void onFrame(Frame f) { }
            @Override public void onTiles(Frame.Tiles t) { }
            @Override public void onVideoOpen() { }
        });
        InputLink in = new InputLink(ses);
        ses.add(v);
        ses.add(in);
        ses.start();
        long t0 = System.currentTimeMillis();
        while (System.currentTimeMillis() - t0 < ms && !(v.isUp() && in.isUp()) && asked.get() == 0) Thread.sleep(20);
        Thread.sleep(300);
        int up = (v.isUp() ? 1 : 0) + (in.isUp() ? 1 : 0);
        out[0] = ses;
        ses.stop();
        return new int[] { asked.get(), up };
    }

    /**
     * П-10. Кабель (петля 127.0.0.1) отвечает 401, адрес в сети — пускает: сеанс уходит
     * на него, код не просит, пропуск не стирается. Второй адрес — свой IPv4 этого
     * компьютера (не петля); нет такого — проверка пропускается.
     */
    static void kabel401() throws Exception {
        InetAddress lanIp = null;
        for (java.net.NetworkInterface ni : Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
            if (!ni.isUp() || ni.isLoopback()) continue;
            for (InetAddress ia : Collections.list(ni.getInetAddresses()))
                if (ia instanceof java.net.Inet4Address && ia.isSiteLocalAddress()) { lanIp = ia; break; }
            if (lanIp != null) break;
        }
        if (lanIp == null) {
            System.out.println("       своего адреса в сети нет — проверка пропущена");
            return;
        }
        kabelRan = true;
        InetAddress loop = InetAddress.getByName("127.0.0.1");
        Session[] s = new Session[1];
        try (AuthPc cable = new AuthPc(loop, true); AuthPc lan = new AuthPc(lanIp, false); AuthPc lanNo = new AuthPc(lanIp, true)) {
            String lh = lanIp.getHostAddress();
            int[] r = runAuth(Arrays.asList(cable.url("127.0.0.1"), lan.url(lh)), 6000, s);
            ok(r[0] == 0 && r[1] == 2 && s[0].cableRefused() && s[0].url().equals(lan.url(lh)),
                    "кабель 401, сеть пускает → оба канала на адресе в сети, код не просили (" + r[0] + ", " + r[1] + ")");
            r = runAuth(Arrays.asList(cable.url("127.0.0.1"), lanNo.url(lh)), 6000, s);
            ok(r[0] >= 1 && r[1] == 0, "кабель 401 и сеть 401 → пропуск правда не годен, просим код (" + r[0] + ")");
            r = runAuth(Collections.singletonList(cable.url("127.0.0.1")), 6000, s);
            ok(r[0] >= 1, "только кабель, 401 → просим код, как раньше");
            r = runAuth(Arrays.asList(lanNo.url(lh), lan.url(lh)), 6000, s);
            ok(r[0] >= 1 && !s[0].cableRefused(), "401 не на кабеле → код, как раньше (следующий адрес не пробуем)");
        }
    }

    /**
     * Т-24. 403 шлёт посредник (роутер, прокси), а программа на ПК 2–5 им пропуск не отвергает
     * (это 401): канал на 403 код не просит, пропуск не трогает и пробует снова, проверка
     * пропуска (tokenOk) — ошибка связи, а не «не годен». На 401 — как раньше.
     */
    static void kod403() throws Exception {
        InetAddress loop = InetAddress.getByName("127.0.0.1");
        // Свой журнал: обрывы на 403 не должны попасть в счёт повторов проверки журнала (Т-6).
        Zhurnal.open(java.nio.file.Files.createTempDirectory("ryadom-zhurnal-403").toFile());
        try (AuthPc f = new AuthPc(loop, 403); AuthPc u = new AuthPc(loop, 401)) {
            String w403 = wsErr(f.url("127.0.0.1")), w401 = wsErr(u.url("127.0.0.1"));
            ok(w403.equals("io: " + Api.FORBIDDEN) && w401.startsWith("auth"),
                    "канал: 403 → «" + w403 + "», 401 → «" + w401 + "»");
            String t403, t401;
            try { t403 = "ответ " + Api.tokenOk(f.url("127.0.0.1"), "abc"); } catch (AuthException e) { t403 = "auth"; } catch (IOException e) { t403 = "io: " + e.getMessage(); }
            try { t401 = "ответ " + Api.tokenOk(u.url("127.0.0.1"), "abc"); } catch (IOException e) { t401 = "io: " + e.getMessage(); }
            ok(t403.equals("io: " + Api.FORBIDDEN) && t401.equals("ответ false"),
                    "проверка пропуска: 403 → «" + t403 + "», 401 → «" + t401 + "» (не годен)");
            int before = f.hits.get();
            Session[] s = new Session[1];
            int[] r = runAuth(Collections.singletonList(f.url("127.0.0.1")), 2500, s);
            int tries = f.hits.get() - before;
            ok(r[0] == 0 && r[1] == 0 && tries >= 3, "сеанс на 403: код не просил (" + r[0] + "), каналы пробуют снова (" + tries + " попыток)");
            r = runAuth(Collections.singletonList(u.url("127.0.0.1")), 6000, s);
            ok(r[0] >= 1, "сеанс на 401 → просим код, как раньше");
            String p = Link.plain(Api.FORBIDDEN);
            ok(p.contains("403") && !p.contains("пропуск"), "под плашкой: «" + p + "»");
            String j = Zhurnal.text(Integer.MAX_VALUE);
            ok(j.contains("не открылся — компьютер отказал (403)"), "403 — в журнале как отказ, а не «нужен код»");
        } finally {
            Zhurnal.open(jdir);
        }
    }

    /** Открыть канал и вернуть, чем кончилось: «ok», «auth: …» или «io: …». */
    static String wsErr(Url at) {
        try {
            Ws w = Ws.open(at, "/ws", "abc", 3000);
            w.close();
            return "ok";
        } catch (AuthException e) {
            return "auth: " + e.getMessage();
        } catch (IOException e) {
            return "io: " + e.getMessage();
        }
    }

    /**
     * Т-9. Подставной ПК принял канал и перестал читать: запись (голос, кадр) встала в
     * полный буфер сокета и держит замок. ping в этот момент не ждёт замка — сразу «занято».
     */
    static void pingZanyato() throws Exception {
        try (ServerSocket ss = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            Socket[] peer = new Socket[1];
            Thread srv = new Thread(() -> {
                try {
                    Socket c = ss.accept();
                    c.setReceiveBufferSize(4096);
                    peer[0] = c;
                    NetCheck.wsAccept(c.getInputStream(), c.getOutputStream());
                    // дальше не читаем ничего
                } catch (Exception ignored) { }
            });
            srv.setDaemon(true);
            srv.start();
            Ws w = Ws.open(Url.parse("http://127.0.0.1:" + ss.getLocalPort()), "/wsm", "abc", 3000);
            java.util.concurrent.atomic.AtomicLong lastOk = new java.util.concurrent.atomic.AtomicLong(Net.now());
            Thread wr = new Thread(() -> {
                byte[] big = new byte[60000];
                try { while (true) { w.sendBinary(big); lastOk.set(Net.now()); } } catch (IOException ignored) { }
            });
            wr.setDaemon(true);
            wr.start();
            // Ждём, пока запись встанет: полсекунды без единой ушедшей пачки.
            long t0 = Net.now();
            while (Net.now() - lastOk.get() < 500 && Net.now() - t0 < 10000) Thread.sleep(20);
            boolean stuck = Net.now() - lastOk.get() >= 500;
            long p0 = Net.now();
            boolean sent = w.ping();
            long took = Net.now() - p0;
            ok(stuck && !sent && took < 200, "запись встала (" + stuck + ") → ping не ждёт замка: «занято» за " + took + " мс");
            w.close();
            if (peer[0] != null) peer[0].close();
        }
        // Свободный канал — ping уходит как раньше.
        try (ServerSocket ss = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            Thread srv = new Thread(() -> {
                try (Socket c = ss.accept()) {
                    NetCheck.wsAccept(c.getInputStream(), c.getOutputStream());
                    Thread.sleep(2000);
                } catch (Exception ignored) { }
            });
            srv.setDaemon(true);
            srv.start();
            Ws w = Ws.open(Url.parse("http://127.0.0.1:" + ss.getLocalPort()), "/wsm", "abc", 3000);
            ok(w.ping(), "запись свободна — ping ушёл");
            w.close();
        }
    }

    /**
     * Т-10. Поиск адреса имени со своим сроком: «повисший» DNS (поиск, который не кончается)
     * держит не дольше срока; был прошлый ответ — берём его, не было — понятная ошибка.
     */
    @SuppressWarnings("unchecked")
    static void dnsSrok() throws Exception {
        java.lang.reflect.Field bf = Net.class.getDeclaredField("dnsBusy"), of = Net.class.getDeclaredField("dnsOk");
        bf.setAccessible(true);
        of.setAccessible(true);
        java.util.Map<String, java.util.concurrent.FutureTask<InetAddress[]>> busy =
                (java.util.Map<String, java.util.concurrent.FutureTask<InetAddress[]>>) bf.get(null);
        java.util.Map<String, InetAddress[]> okm = (java.util.Map<String, InetAddress[]>) of.get(null);
        java.util.concurrent.FutureTask<InetAddress[]> hang = new java.util.concurrent.FutureTask<>(() -> null);   // не запущен — не кончится
        synchronized (busy) { busy.put("slow.test", hang); }
        long t0 = Net.now();
        String err = "";
        try { Net.resolve("slow.test", 400); } catch (IOException e) { err = e.getMessage(); }
        long took = Net.now() - t0;
        ok(took < 1500 && err.contains("адрес не найден"), "DNS повис, прошлого ответа нет → ошибка за " + took + " мс: " + err
                + " → «" + Link.plain(err) + "»");
        InetAddress was = InetAddress.getByName("192.0.2.9");
        okm.put("slow.test", new InetAddress[] { was });
        t0 = Net.now();
        InetAddress[] r = Net.resolve("slow.test", 400);
        took = Net.now() - t0;
        ok(r.length == 1 && r[0].equals(was) && took < 1500, "DNS повис, прошлый ответ есть → он, за " + took + " мс");
        synchronized (busy) { busy.remove("slow.test"); }
        okm.remove("slow.test");
        r = Net.resolve("localhost", 3000);
        ok(r.length > 0 && okm.containsKey("localhost"), "живой DNS — ответ и запоминается (" + Arrays.toString(r) + ")");
        ok(Net.resolve("127.0.0.1", 1).length == 1, "IP-адрес — без DNS и без срока");
    }

    static java.io.File jdir;
    static boolean kabelRan;

    /**
     * Т-6. Журнал: шаги каналов и сеанса с причиной, отказ кабеля, сторож; пропуск
     * сеанса туда не попадает; clean() вырезает t=/k=/pin=/Cookie; кольцо в .old;
     * частое событие — раз в минуту с «и ещё N»; ошибка записи не роняет; причина
     * обрыва простыми словами.
     */
    static void zhurnal() throws Exception {
        // Сеанс с приметным пропуском: на 401 и на закрытый порт.
        String secret = "Zq9SecretTok7";
        int dead;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { dead = s.getLocalPort(); }
        Session ses = new Session(Collections.singletonList(Url.parse("http://127.0.0.1:" + dead)), secret);
        InputLink in = new InputLink(ses);
        ses.add(in);
        ses.start();
        Thread.sleep(2500);
        String why = ses.why();
        ses.stop();
        ok(!why.isEmpty() && Link.plain(why).contains("не пускает"),
                "закрытый порт: причина «" + why + "» → «" + Link.plain(why) + "»");
        try (AuthPc pc = new AuthPc(InetAddress.getByName("127.0.0.1"), true)) {
            Session s2 = new Session(Collections.singletonList(pc.url("127.0.0.1")), secret);
            AtomicInteger asked = new AtomicInteger();
            s2.setListener(new Session.Listener() {
                @Override public void onLinkState(boolean up) { }
                @Override public void onAuthFailed() { asked.incrementAndGet(); }
            });
            s2.add(new InputLink(s2));
            s2.start();
            long t0 = System.currentTimeMillis();
            while (asked.get() == 0 && System.currentTimeMillis() - t0 < 4000) Thread.sleep(20);
            s2.stop();
        }
        String j = Zhurnal.text(Integer.MAX_VALUE);
        ok(j.contains("input: не открылся") && j.contains("(http://127.0.0.1:" + dead + ")"), "обрыв канала — с причиной и адресом");
        ok(j.contains("компьютер не принял пропуск (401)") && j.contains("прошу код доступа"), "401 и «прошу код» — в журнале");
        if (kabelRan) ok(j.contains("КАБЕЛЬ: отказ (401)"), "отказ кабеля (П-10) — в журнале, а не только в записи проверки");
        ok(j.contains("СТОРОЖ: видеоканал переоткрыт"), "сторож картинки (П-9) — в журнале");
        ok(j.contains("связь есть") || j.contains("канал открыт"), "открытие канала — в журнале");
        ok(!j.contains(secret) && !j.contains("t=abc"), "пропуск сеанса в журнал не попал");
        // Частые: тот же обрыв раз в 2 с за 2,5 с — одна строка, не две.
        int n = 0;
        for (int k = j.indexOf("input: не открылся"); k >= 0; k = j.indexOf("input: не открылся", k + 1)) n++;
        ok(n == 1, "повторы обрыва не забивают журнал (" + n + " строк)");

        String c = Zhurnal.clean("ryadom://open?u=https%3A%2F%2Fpc.example.net&t=AbC123xyz&pin=123456 "
                + "/cable?k=KEY777&n=Pixel Cookie: t=TOK999 token=QQQ");
        ok(!c.contains("AbC123xyz") && !c.contains("123456") && !c.contains("KEY777") && !c.contains("TOK999")
                && !c.contains("QQQ") && c.contains("u=https%3A%2F%2Fpc.example.net") && c.contains("n=Pixel"),
                "clean(): пропуск, код, ключ кабеля, Cookie вырезаны, адрес оставлен: " + c);

        // Частота: первое сразу, через секунду — молчок, через минуту — с «и ещё 1».
        Zhurnal.often("проба", "ПРОБА-1", null, 1_000_000L);
        Zhurnal.often("проба", "ПРОБА-2", null, 1_001_000L);
        Zhurnal.often("проба", "ПРОБА-3", null, 1_061_000L);
        j = Zhurnal.text(Integer.MAX_VALUE);
        ok(j.contains("ПРОБА-1") && !j.contains("ПРОБА-2") && j.contains("ПРОБА-3 (и ещё 1 таких"), "частое событие — раз в минуту со счётом");

        // Кольцо: маленький предел, много строк — файл не больше предела, старое в .old.
        java.io.File d = java.nio.file.Files.createTempDirectory("ryadom-zhurnal-ring").toFile();
        Zhurnal.open(d);
        long was = Zhurnal.max;
        Zhurnal.max = 2000;
        for (int i = 0; i < 200; i++) Zhurnal.w("строка " + i + " ................................");
        java.io.File f = new java.io.File(d, Zhurnal.FILE), o = new java.io.File(d, Zhurnal.OLD);
        ok(f.length() <= 2000 && o.exists() && o.length() <= 2000, "кольцо: файл " + f.length() + " Б, старый " + o.length() + " Б (предел 2000)");
        String t = Zhurnal.text(Integer.MAX_VALUE);
        ok(t.contains("строка 199 ") && !t.contains("строка 0 ") && t.indexOf("строка 198 ") < t.indexOf("строка 199 "),
                "кольцо: свежее на месте, самое старое ушло, порядок старый → новый");
        ok(Zhurnal.text(100).length() <= 100, "хвост для окна — не длиннее запрошенного");
        Zhurnal.max = was;
        // Писать некуда — программа не падает.
        Zhurnal.open(new java.io.File(d, "нет/такой/папки"));
        boolean threw = false;
        try { Zhurnal.w("в никуда"); Zhurnal.w("в никуда", new RuntimeException("проба")); } catch (Throwable e) { threw = true; }
        ok(!threw, "ошибка записи журнала не роняет программу");
        Zhurnal.open(jdir);

        ok(Link.plain("нет ответа 10 с").contains("не отвечает") && Link.plain("компьютер ответил 503").contains("503")
                && Link.plain("failed to connect to /192.168.1.5 (port 8787) after 6000ms: isConnected failed: ECONNREFUSED (Connection refused)").contains("не пускает")
                && Link.plain("Unable to resolve host \"pc.example.net\": No address associated with hostname").contains("не найден")
                && Link.plain("connect timed out").contains("не отвечает") && Link.plain(null).contains("оборвалось"),
                "причина обрыва простыми словами");
        // Срок ожидания на Android (libcore) — без «timed out»; самый частый случай: ПК спит,
        // телефон на мобильной сети пробует домашний адрес.
        String droid = "failed to connect to /192.168.1.5 (port 8787) from /192.168.1.10 (port 43567) after 6000ms";
        ok(Link.plain(droid).contains("истёк срок"), "срок ожидания Android: «" + Link.plain(droid) + "»");
        ok(Link.plain("failed to connect to /100.64.0.7 (port 8787) from /10.0.0.2 (port 51234) after 6000ms: "
                + "isConnected failed: ENETUNREACH (Network is unreachable)").contains("сеть недоступна"),
                "«нет сети» с тем же началом — не срок ожидания");
        // Ключ частой записи — без цифр: разные порт телефона и миллисекунды дают один ключ.
        String a = "странный сбой из /10.0.0.2 (port 43567) через 6001ms", b = "странный сбой из /10.0.0.2 (port 50001) через 5999ms";
        ok(Link.oftenKey(a).equals(Link.oftenKey(b)) && Link.oftenKey(droid).equals(Link.oftenKey(droid.replace("43567", "40000"))),
                "ключ частой записи не зависит от порта и миллисекунд: «" + Link.oftenKey(a) + "»");
        java.io.File kd = java.nio.file.Files.createTempDirectory("ryadom-zhurnal-key").toFile();
        Zhurnal.open(kd);
        long t0 = 1_000_000L;
        for (int i = 0; i < 9; i++)
            Zhurnal.often("не открылся video ws://x " + Link.oftenKey(droid.replace("43567", String.valueOf(40000 + i))),
                    "video: не открылся", null, t0 + i * 8000L);
        String kt = Zhurnal.text(Integer.MAX_VALUE);
        int nk = kt.split("video: не открылся", -1).length - 1;
        ok(nk == 2 && kt.contains("и ещё 7"), "обрывы с разным портом за минуту — " + nk + " строки (ждём 2, вторая «и ещё 7»)");
        Zhurnal.open(jdir);
    }

    /** GET с коротким сроком; вернуть текст ошибки (или "" при ответе). */
    static String tryGet(Url u) {
        try {
            Http.get(u, "/stat", null, 300);
            return "";
        } catch (IOException e) {
            return String.valueOf(e.getMessage());
        }
    }
}
