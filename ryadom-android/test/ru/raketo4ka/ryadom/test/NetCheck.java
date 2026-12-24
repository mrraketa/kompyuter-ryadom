package ru.raketo4ka.ryadom.test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import ru.raketo4ka.ryadom.net.Api;
import ru.raketo4ka.ryadom.net.AudioLink;
import ru.raketo4ka.ryadom.net.Av1;
import ru.raketo4ka.ryadom.net.AuthException;
import ru.raketo4ka.ryadom.net.Discovery;
import ru.raketo4ka.ryadom.net.Frame;
import ru.raketo4ka.ryadom.net.H264;
import ru.raketo4ka.ryadom.net.Http;
import ru.raketo4ka.ryadom.net.InputLink;
import ru.raketo4ka.ryadom.net.Json;
import ru.raketo4ka.ryadom.net.MicLink;
import ru.raketo4ka.ryadom.net.Net;
import ru.raketo4ka.ryadom.net.Pc;
import ru.raketo4ka.ryadom.net.Session;
import ru.raketo4ka.ryadom.net.Url;
import ru.raketo4ka.ryadom.net.VideoLink;

/**
 * Проверка сетевой части приложения на настольной Java против проверочной копии
 * программы (--port N). Код доступа и пропуск читаются из pin.txt и не печатаются.
 *   java NetCheck <порт> <путь к pin.txt> [--tls] [--find-port <порт поиска копии>]
 * Поиск — только с --find-port (копия запущена с тем же --find-port) и только на
 * петлю: в сеть не кричим, UDP 8788 петли слушает рабочая программа.
 */
public final class NetCheck {
    static int fails;

    static void ok(boolean c, String what) {
        System.out.println((c ? "  ДА   " : "  НЕТ  ") + what);
        if (!c) fails++;
    }

    public static void main(String[] a) throws Exception {
        int port = Integer.parseInt(a[0]);
        List<String> pinTxt = Files.readAllLines(Paths.get(a[1]), StandardCharsets.UTF_8);
        String pin = pinTxt.get(0).trim().replace("﻿", "");
        String token0 = pinTxt.get(1).trim();
        boolean tls = Arrays.asList(a).contains("--tls");
        int findPort = 0;
        for (int i = 2; i + 1 < a.length; i++) if (a[i].equals("--find-port")) findPort = Integer.parseInt(a[i + 1]);

        System.out.println("== разбор без сети");
        offline();

        if (tls) {
            System.out.println("== шифрованный GET (сертификат Let's Encrypt/публичный)");
            Http.Resp r = Http.get(Url.parse("https://cdn.jsdelivr.net"), "/npm/@tabler/icons@3/package.json", null, 10000);
            ok(r.code == 200 && r.text().contains("\"name\""), "https://cdn.jsdelivr.net → " + r.code + ", " + r.body.length + " байт");
            try {
                Http.get(Url.parse("https://wrong.host.badssl.com"), "/", null, 10000);
                ok(false, "чужой сертификат отвергнут");
            } catch (IOException e) {
                ok(true, "чужой сертификат отвергнут (" + e.getClass().getSimpleName() + ")");
            }
        }

        Url u = Url.parse("http://127.0.0.1:" + port);
        System.out.println("== вход по коду на " + u);
        try {
            Api.login(u, pin.equals("000000") ? "000001" : "000000");
            ok(false, "неверный код отвергнут");
        } catch (AuthException e) {
            ok(e.getMessage().contains("Неверный"), "неверный код отвергнут, текст: «" + e.getMessage() + "»");
        }
        String token = Api.login(u, pin);
        ok(token != null && token.equals(token0), "верный код → cookie t=<пропуск> (совпал с pin.txt, длина " + token.length() + ")");
        ok(Api.tokenOk(u, token), "с пропуском /stat отвечает 200");
        ok(!Api.tokenOk(u, "0123456789abcdef0123456789abcdef"), "с чужим пропуском /stat отвечает 401");
        String name = Api.name(u, token);
        ok(name != null && !name.isEmpty(), "имя компьютера из заголовка страницы: «" + name + "»");
        Map<String, Object> app = Api.appInfo(u, null);
        ok(app != null && Json.num(app, "code", 0) >= 1, "/app.json без входа: " + (app == null ? "нет" : Json.write(app)));
        if (app != null) {
            java.io.ByteArrayOutputStream apk = new java.io.ByteArrayOutputStream();
            final long[] prog = new long[1];
            Api.download(u, null, Json.str(app, "url", "/app.apk"), apk, (got, total) -> prog[0] = got);
            boolean pk = apk.size() > 4 && apk.toByteArray()[0] == 'P' && apk.toByteArray()[1] == 'K';
            ok(apk.size() == Json.num(app, "size", -1) && prog[0] == apk.size(),
                    "/app.apk скачан: " + apk.size() + " байт, совпал с size" + (pk ? ", это zip (PK)" : " (в копии лежит заглушка, не apk)"));
        }
        if (findPort > 0) livePoisk(port, findPort, token, u);


        System.out.println("== три канала сразу: /wsv?v=h264, /ws, /wsa");
        Session s = new Session(Collections.singletonList(u), token);
        final AtomicLong firstKeyAt = new AtomicLong();
        final List<Long> frameTimes = Collections.synchronizedList(new ArrayList<>());
        final int[] size = new int[2];
        final byte[][] firstKey = new byte[1][];
        final AtomicInteger keysSeen = new AtomicInteger();
        final int[] crop = new int[6];
        VideoLink v = new VideoLink(s, new VideoLink.Sink() {
            @Override public void onFrame(Frame f) {
                long now = System.currentTimeMillis();
                if (f.key) {
                    keysSeen.incrementAndGet();
                    if (firstKey[0] == null) {
                        firstKeyAt.set(now);
                        firstKey[0] = Arrays.copyOfRange(f.buf, f.off, f.off + f.len);
                        crop[0] = f.vx; crop[1] = f.vy; crop[2] = f.vw; crop[3] = f.vh; crop[4] = f.sw; crop[5] = f.sh;
                    }
                }
                frameTimes.add(now);
            }

            @Override public void onTiles(Frame.Tiles t) { frameTimes.add(System.currentTimeMillis()); }

            @Override public void onVideoOpen() { }
        });
        InputLink in = new InputLink(s);
        final AtomicInteger cursorMsgs = new AtomicInteger();
        in.setListener(cursorMsgs::incrementAndGet);
        final AtomicLong audioFirst = new AtomicLong();
        final List<Long> audioTimes = Collections.synchronizedList(new ArrayList<>());
        final int[] acfg = new int[2];
        final boolean[] aoff = new boolean[1];
        final byte[][] firstOpus = new byte[1][];
        AudioLink au = new AudioLink(s, new AudioLink.Sink() {
            @Override public void onConfig(int rate, int ch) { acfg[0] = rate; acfg[1] = ch; }

            @Override public void onOpus(long ts, byte[] b, int off, int len) {
                long now = System.currentTimeMillis();
                if (audioFirst.get() == 0) {
                    audioFirst.set(now);
                    firstOpus[0] = Arrays.copyOfRange(b, off, off + len);
                }
                audioTimes.add(now);
            }

            @Override public void onOff() { aoff[0] = true; }
        });
        final List<Boolean> states = Collections.synchronizedList(new ArrayList<>());
        s.setListener(new Session.Listener() {
            @Override public void onLinkState(boolean up) { states.add(up); }

            @Override public void onAuthFailed() { System.out.println("  !! пропуск не принят"); }
        });
        s.add(v);
        s.add(in);
        s.add(au);
        long t0 = System.currentTimeMillis();
        s.start();

        // Ждём первый ключевой кадр (кодеру на компьютере нужно время завестись)
        while (firstKeyAt.get() == 0 && System.currentTimeMillis() - t0 < 15000) Thread.sleep(20);
        ok(firstKeyAt.get() != 0, "пришёл ключевой кадр через " + (firstKeyAt.get() - t0) + " мс после открытия");
        ok(v.firstWasKey, "первое сообщение видео — ключевой кадр 0xA2");
        if (firstKey[0] != null) {
            byte[] sps = H264.find(firstKey[0], 0, firstKey[0].length, 7);
            byte[] pps = H264.find(firstKey[0], 0, firstKey[0].length, 8);
            boolean idr = H264.find(firstKey[0], 0, firstKey[0].length, 5) != null;
            int[] wh = sps == null ? null : H264.spsSize(sps);
            StringBuilder types = new StringBuilder();
            for (int[] n : H264.nals(firstKey[0], 0, firstKey[0].length)) types.append(H264.type(firstKey[0], n)).append(' ');
            ok(sps != null && pps != null && idr, "в ключевом кадре Annex B: SPS, PPS и IDR (типы NAL: " + types.toString().trim() + ")");
            ok(wh != null, "размер из SPS: " + (wh == null ? "?" : wh[0] + "×" + wh[1])
                    + "; кусок экрана " + crop[0] + "," + crop[1] + " " + crop[2] + "×" + crop[3] + " из " + crop[4] + "×" + crop[5]);
            Files.write(Paths.get(System.getProperty("java.io.tmpdir"), "ryadom-key.h264"), firstKey[0]);
        }

        // Движение мыши на 1 точку туда-обратно: на экране компьютера ничего не меняется
        long mv0 = in.sent;
        int seq0 = in.cursor.seq();
        for (int i = 0; i < 20; i++) {
            in.cursor.move(i % 2 == 0 ? 1 : -1, 0);
            Thread.sleep(25);
        }
        // три секунды счёта кадров и пакетов
        long w0 = System.currentTimeMillis();
        long acks0 = v.acks;
        long bytes0 = v.bytes;
        Thread.sleep(3000);
        long w1 = System.currentTimeMillis();
        long acks1 = v.acks;
        int fr = 0;
        synchronized (frameTimes) { for (long t : frameTimes) if (t >= w0 && t < w1) fr++; }
        int ap = 0;
        synchronized (audioTimes) { for (long t : audioTimes) if (t >= w0 && t < w1) ap++; }
        double sec = (w1 - w0) / 1000.0;
        ok(fr >= 60, String.format("кадров за %.1f с: %d (%.1f кадр/с), подтверждений «a» отправлено: %d, поток %.0f кбит/с",
                sec, fr, fr / sec, acks1 - acks0, (v.bytes - bytes0) * 8 / sec / 1000));
        ok(v.acks >= v.frames - 1, "подтверждено каждое сообщение: кадров " + v.frames + ", «a» " + v.acks);

        ok(in.isUp(), "канал ввода жив после движений мыши (отправлено сообщений: " + (in.sent - mv0) + ")");
        ok(in.cursor.seq() > seq0, "сдвиги ушли с номерами: " + seq0 + " → " + in.cursor.seq());
        ok(in.lastSeqEcho == in.cursor.seq(), "компьютер вернул номер последнего сдвига: " + in.lastSeqEcho
                + " (сообщений о курсоре: " + cursorMsgs.get() + ", неучтённых сдвигов: " + in.cursor.pending() + ")");
        ok(in.cursor.scrW() > 0, "размер экрана из канала ввода: " + in.cursor.scrW() + "×" + in.cursor.scrH()
                + ", курсор " + Math.round(in.cursor.x()) + "," + Math.round(in.cursor.y()));

        Map<String, Object> st = Api.stat(u, token);
        ok(Json.num(st, "ec", 0) >= 1 && Json.num(st, "h264", 0) == 1,
                "/stat видит зрителя: clients=" + Json.str(st, "clients", "?") + " ec=" + Json.str(st, "ec", "?")
                        + " h264=" + Json.str(st, "h264", "?") + " sfps=" + Json.str(st, "sfps", "?")
                        + " lag=" + Json.str(st, "lag", "?") + " net=" + Json.str(st, "net", "?")
                        + " enc=" + Json.str(st, "enc", "?"));

        if (aoff[0]) ok(false, "звук: компьютер ответил «off» (звук выключен в копии)");
        else {
            ok(acfg[0] == 48000 && acfg[1] == 2, "звук: первое сообщение 0xA4 — " + acfg[0] + " Гц, каналов " + acfg[1]);
            // С 20.10.2026 пакеты по 10 мс — 100 в секунду (было по 20 мс, 50).
            ok(ap / sec >= 90 && ap / sec <= 110, String.format("звук: пакетов Opus за %.1f с: %d (%.1f в секунду)", sec, ap, ap / sec)
                    + ", sndps=" + Json.str(st, "sndps", "?"));
            if (firstOpus[0] != null) {
                int toc = firstOpus[0][0] & 0xFF;
                ok((toc >> 3) >= 16 && (toc & 4) != 0, "пакет Opus: TOC " + String.format("0x%02X", toc)
                        + " (конфигурация " + (toc >> 3) + ", стерео " + ((toc & 4) != 0) + "), " + firstOpus[0].length + " байт");
            }
        }

        System.out.println("== обрыв картинки → переподключение и новый ключевой кадр");
        int k0 = keysSeen.get();
        int opens0 = v.opens;
        long r0 = System.currentTimeMillis();
        v.reconnect();
        while ((v.opens == opens0 || keysSeen.get() == k0) && System.currentTimeMillis() - r0 < 12000) Thread.sleep(20);
        ok(v.opens > opens0 && keysSeen.get() > k0, "канал открыт заново, ключевой кадр через " + (System.currentTimeMillis() - r0) + " мс");

        System.out.println("== живость: ping каждые 3 с, pong приходит");
        long heard = v.ws() == null ? 0 : v.ws().lastHeard;
        ok(heard > 0 && Net.now() - heard < 3000, "видео-канал слышен, последнее " + (Net.now() - heard) + " мс назад");
        ok(!states.isEmpty() && states.get(0), "сеанс сообщил «связь есть» (" + states + ")");

        s.stop();
        Thread.sleep(600);

        System.out.println("== медленный телефон: подтверждаем кадр только через 100 мс после приёма");
        Session s2 = new Session(Collections.singletonList(u), token);
        final List<Long> slowTimes = Collections.synchronizedList(new ArrayList<>());
        final long[] slowMs = { 100 };
        VideoLink v2 = new VideoLink(s2, new VideoLink.Sink() {
            @Override public void onFrame(Frame f) {
                slowTimes.add(System.currentTimeMillis());
                try { Thread.sleep(slowMs[0]); } catch (InterruptedException ignored) { }
            }

            @Override public void onTiles(Frame.Tiles t) { }

            @Override public void onVideoOpen() { }
        });
        s2.add(v2);
        s2.start();
        long st0 = System.currentTimeMillis();
        while (slowTimes.isEmpty() && System.currentTimeMillis() - st0 < 15000) Thread.sleep(20);
        Thread.sleep(1000);
        long a0 = System.currentTimeMillis();
        Thread.sleep(3000);
        long a1 = System.currentTimeMillis();
        int slow = 0;
        synchronized (slowTimes) { for (long t : slowTimes) if (t >= a0 && t < a1) slow++; }
        slowMs[0] = 0;
        Thread.sleep(1500);
        long b0 = System.currentTimeMillis();
        Thread.sleep(2000);
        long b1 = System.currentTimeMillis();
        int fast = 0;
        synchronized (slowTimes) { for (long t : slowTimes) if (t >= b0 && t < b1) fast++; }
        ok(v2.isUp() && slow >= 20 && slow <= 36, String.format("при 100 мс на кадр компьютер сам сбавил до %.1f кадр/с, канал жив", slow / 3.0));
        ok(fast / 2.0 >= 25, String.format("телефон освободился — снова %.1f кадр/с", fast / 2.0));
        s2.stop();
        Thread.sleep(600);
        Map<String, Object> st2 = Api.stat(u, token);
        ok(Json.num(st2, "ec", 0) == 0, "после отключения зрителей не осталось: ec=" + Json.str(st2, "ec", "?"));

        System.out.println(fails == 0 ? "ИТОГ: всё прошло" : "ИТОГ: не прошло проверок: " + fails);
        System.exit(fails == 0 ? 0 : 1);
    }

    /**
     * Микрофон /wsm без программы на компьютере: сначала разметка байтов, потом
     * MicLink против крошечного сервера WebSocket на своём порту — порядок
     * «заголовок → on → пакеты → off» и ответы ok / nocable / taken.
     */
    static void micOffline() throws Exception {
        byte[] mh = MicLink.header(16000);
        ok(Arrays.equals(mh, new byte[] { (byte) 0xA7, 2, (byte) 0x80, 0x3E, 0, 0, 1 }),
                "заголовок микрофона 0xA7: 7 байт, PCM (2), 16000 младшим байтом вперёд, моно");
        byte[] pcm = new byte[MicLink.FRAME_BYTES];
        pcm[0] = 0x11;
        pcm[pcm.length - 1] = 0x22;
        byte[] mp = MicLink.packet(0x1234567890L, pcm, 0, pcm.length);
        ok(MicLink.FRAME_BYTES == 640 && mp.length == 645 && mp[0] == (byte) 0xA8
                && mp[1] == (byte) 0x90 && mp[2] == 0x78 && mp[3] == 0x56 && mp[4] == 0x34
                && mp[5] == 0x11 && mp[644] == 0x22,
                "пакет микрофона 0xA8: время u32 LE (обрезано до 32 бит) + 640 байт = 645");

        try (ServerSocket ss = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            ss.setSoTimeout(6000);
            final LinkedBlockingQueue<String> said = new LinkedBlockingQueue<>();
            MicLink.Sink sink = new MicLink.Sink() {
                @Override public void onOk() { said.offer("ok"); }

                @Override public void onNoCable() { said.offer("nocable"); }

                @Override public void onTaken() { said.offer("taken"); }
            };
            Session ses = new Session(Collections.singletonList(Url.parse("http://127.0.0.1:" + ss.getLocalPort())), "abc");
            MicLink ml = new MicLink(ses, sink);
            ses.add(ml);
            ml.on();            // до открытия канала: «on» должен уйти сам сразу за заголовком
            ses.start();
            try (Socket c = ss.accept()) {
                c.setSoTimeout(6000);
                InputStream in = c.getInputStream();
                OutputStream out = c.getOutputStream();
                String head = wsAccept(in, out);
                ok(head.startsWith("GET /wsm ") && head.contains("Cookie: t=abc"), "MicLink стучится в /wsm с пропуском");
                byte[] m1 = wsRead(in);
                ok(m1 != null && Arrays.equals(m1, mh), "первое сообщение — заголовок 0xA7");
                byte[] m2 = wsRead(in);
                ok(m2 != null && "on".equals(new String(m2, StandardCharsets.UTF_8)), "включённый до связи — «on» сразу за заголовком");
                wsText(out, "ok");
                ok("ok".equals(said.poll(3, TimeUnit.SECONDS)) && ml.okSeen, "ответ «ok» дошёл до Sink");
                for (int i = 0; i < 3; i++) ml.send(pcm);
                boolean pk = true;
                long prevTs = -1;
                for (int i = 0; i < 3; i++) {
                    byte[] m = wsRead(in);
                    if (m == null || m.length != 645 || m[0] != (byte) 0xA8 || m[5] != 0x11) { pk = false; break; }
                    long ts = (m[1] & 0xFFL) | (m[2] & 0xFFL) << 8 | (m[3] & 0xFFL) << 16 | (m[4] & 0xFFL) << 24;
                    if (prevTs >= 0 && ts < prevTs) pk = false;
                    prevTs = ts;
                }
                ok(pk, "три пакета по 645 байт, время не убывает");
                ml.off();
                ok(!ml.send(pcm), "после off пакеты не принимаются");
                byte[] m3 = wsRead(in);
                ok(m3 != null && "off".equals(new String(m3, StandardCharsets.UTF_8)), "«off» ушёл текстом");
                ml.on();
                wsRead(in);         // «on»
                wsText(out, "nocable");
                ok("nocable".equals(said.poll(3, TimeUnit.SECONDS)) && !ml.isOn(), "«nocable» → Sink и микрофон выключен");
                ml.on();
                wsRead(in);
                wsText(out, "taken");
                ok("taken".equals(said.poll(3, TimeUnit.SECONDS)) && !ml.isOn(), "«taken» → Sink и микрофон выключен");
            } finally {
                ses.stop();
            }
        }
    }

    /** Рукопожатие со стороны сервера: прочитать запрос, ответить 101. Возвращает запрос. */
    static String wsAccept(InputStream in, OutputStream out) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        while (true) {
            int x = in.read();
            if (x < 0) throw new IOException("запрос оборвался");
            b.write(x);
            byte[] a = b.toByteArray();
            int n = a.length;
            if (n >= 4 && a[n - 4] == '\r' && a[n - 3] == '\n' && a[n - 2] == '\r' && a[n - 1] == '\n') break;
        }
        String head = new String(b.toByteArray(), StandardCharsets.UTF_8);
        String key = "";
        for (String line : head.split("\r\n")) {
            if (line.toLowerCase().startsWith("sec-websocket-key:")) key = line.substring(18).trim();
        }
        byte[] h = MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII));
        String resp = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                + Base64.getEncoder().encodeToString(h) + "\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.US_ASCII));
        out.flush();
        return head;
    }

    /** Следующее сообщение от клиента (под маской); ping и pong пропускаем. */
    static byte[] wsRead(InputStream in) throws IOException {
        while (true) {
            int b0 = in.read(), b1 = in.read();
            if (b0 < 0 || b1 < 0) return null;
            long n = b1 & 0x7F;
            if (n == 126) n = (in.read() << 8) | in.read();
            else if (n == 127) {
                n = 0;
                for (int i = 0; i < 8; i++) n = (n << 8) | in.read();
            }
            byte[] mask = new byte[4];
            if ((b1 & 0x80) != 0) readFully(in, mask);
            byte[] p = new byte[(int) n];
            readFully(in, p);
            for (int i = 0; i < p.length; i++) p[i] ^= mask[i & 3];
            int op = b0 & 0x0F;
            if (op == 9 || op == 10) continue;
            return p;
        }
    }

    static void readFully(InputStream in, byte[] b) throws IOException {
        int o = 0;
        while (o < b.length) {
            int r = in.read(b, o, b.length - o);
            if (r < 0) throw new IOException("оборвалось");
            o += r;
        }
    }

    /** Текст от сервера: без маски, как шлёт программа. */
    static void wsText(OutputStream out, String s) throws IOException {
        byte[] p = s.getBytes(StandardCharsets.UTF_8);
        byte[] f = new byte[2 + p.length];
        f[0] = (byte) 0x81;
        f[1] = (byte) p.length;
        System.arraycopy(p, 0, f, 2, p.length);
        out.write(f);
        out.flush();
    }

    /**
     * Поиск и кабель против копии (docs/poisk.md): подпись нашим пропуском сходится,
     * чужим — нет, прежний запрос по-прежнему отвечается, /stat даёт адреса, метка
     * кабеля из /test-kabel подтверждается на /kabel, чужая — нет.
     */
    static void livePoisk(int port, int findPort, String token, Url u) throws Exception {
        System.out.println("== поиск: копия на 127.0.0.1:" + findPort + ", без широковещания");
        for (int round = 0; round < 2; round++) {
            final String tok = round == 0 ? token : "0123456789abcdef0123456789abcdef";
            final Discovery.Found[] signed = new Discovery.Found[1], plain = new Discovery.Found[1];
            Discovery dsc = new Discovery(x -> {
                if (x.port != port) return;
                if (x.sig) signed[0] = x; else plain[0] = x;
            }, findPort);
            dsc.onlyExtra = true;
            dsc.extra.add(InetAddress.getByName("127.0.0.1"));
            dsc.tokens = () -> Collections.singletonList(tok);
            dsc.start();
            long dt0 = System.currentTimeMillis();
            while ((signed[0] == null || plain[0] == null) && System.currentTimeMillis() - dt0 < 5000) Thread.sleep(20);
            dsc.stop();
            if (round == 0) {
                ok(signed[0] != null && signed[0].signed.contains(token),
                        signed[0] == null ? "подписанного ответа нет" : "ответ с подписью нашим пропуском через "
                                + (System.currentTimeMillis() - dt0) + " мс, имя «" + signed[0].name + "», ver " + signed[0].ver);
                ok(plain[0] != null && plain[0].signed.isEmpty(), "на прежний «RYADOM?» — прежний ответ без подписи");
                Pc saved = new Pc("", "http://127.0.0.1:" + port, "", token);
                saved.sig = true;
                ok(signed[0] != null && saved.mine(signed[0]) && (plain[0] == null || !saved.mine(plain[0])),
                        "своя запись узнаёт подписанный ответ и не верит неподписанному");
            } else {
                ok(signed[0] != null && signed[0].sig && signed[0].signed.isEmpty(), "незнакомый пропуск: \"sig\" есть, но пустой");
            }
        }
        Map<String, Object> st = Api.stat(u, token);
        ok(Json.str(st, "lanurl", "").startsWith("http://") && st.containsKey("homeurl"),
                "/stat с пропуском даёт lanurl («" + Json.str(st, "lanurl", "") + "») и homeurl");
        Http.Resp r = Http.get(u, "/test-kabel", null, 3000);
        String mark = r.code == 200 ? r.text().trim() : "";
        ok(mark.length() == 32, "метка кабеля из /test-kabel (" + r.code + ")");
        ok(ru.raketo4ka.ryadom.net.Kabel.check(u, mark, 3000), "/kabel: метка подтверждена");
        ok(!ru.raketo4ka.ryadom.net.Kabel.check(u, "fedcba9876543210fedcba9876543210", 3000), "/kabel: чужая метка не подтверждена");
        final String fm = mark;
        ru.raketo4ka.ryadom.net.Net.loopGuard = x -> ru.raketo4ka.ryadom.net.Kabel.check(x, fm, 3000);
        try {
            ok(Api.tokenOk(u, token), "охрана петли с верной меткой пропускает запрос с пропуском");
        } finally {
            ru.raketo4ka.ryadom.net.Net.loopGuard = null;
        }
    }

    /** Подпись поиска и кабеля — примеры из docs/poisk.md, и кто считается своим компьютером. */
    static void poisk() throws Exception {
        String tok = "00112233445566778899aabbccddeeff", n = "0123456789abcdef0123456789abcdef";
        ok(Discovery.tokId(tok).equals("039f292b88868b9b"), "номер пропуска = 16 знаков HMAC(пропуск, ryadom-id)");
        String sig = "a1c8854b23f9e83a778efcbd0fbff00230582a1a21f6bd0a636fbbc55e34c565";
        ok(Discovery.hmac(tok, "ryadom-poisk\n" + n + "\n192.168.1.5:8787").equals(sig), "подпись поиска совпала с примером");
        ok(Discovery.hmac("fedcba9876543210fedcba9876543210", "ryadom-kabel\n00000000111111112222222233333333")
                .equals("37a6a901450335447825d108e71107c94b339b86393be31a2cf6b0b9cc106232"), "подпись кабеля совпала с примером");
        List<String> toks = Collections.singletonList(tok);
        String q = Discovery.query(n, toks);
        ok(q.equals("RYADOM? n=" + n + " k=039f292b88868b9b") && !q.contains(tok), "запрос: число и номер, самого пропуска в нём нет");
        ok(Discovery.query(n, null).equals("RYADOM? n=" + n), "пропусков нет — k= не пишется");
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 12; i++) many.add("tok" + i);
        ok(Discovery.query(n, many).split(",").length == 8, "номеров в запросе не больше восьми");
        String body = "{\"name\":\"Дом\",\"port\":8787,\"home\":\"\",\"ver\":1,\"ip\":\"192.168.1.5\",\"sig\":{\"039f292b88868b9b\":\"" + sig + "\"}}";
        Discovery.Found good = Discovery.parse("192.168.1.5", body, toks, "ffff", n);
        ok(good != null && good.sig && good.signed.contains(tok), "подпись с прошлым числом принята");
        Discovery.Found relay = Discovery.parse("192.168.1.66", body.replace("192.168.1.5", "192.168.1.66"), toks, n, null);
        ok(relay != null && relay.sig && relay.signed.isEmpty(), "пересланная с чужого адреса подпись не сходится");
        Discovery.Found stale = Discovery.parse("192.168.1.5", body, toks, "aaaa", "bbbb");
        ok(stale != null && stale.signed.isEmpty(), "подпись со старым числом не принята");
        Discovery.Found other = Discovery.parse("192.168.1.5", "{\"name\":\"Дом\",\"port\":8787,\"sig\":{}}", toks, n, null);
        Discovery.Found plain = Discovery.parse("192.168.1.5", "{\"name\":\"Дом\",\"port\":8787,\"home\":\"https://pc.example.net\"}", toks, n, null);
        Discovery.Found plainHome = Discovery.parse("192.168.1.77", "{\"name\":\"Дом\",\"port\":8787,\"home\":\"https://pc.example.net\"}", toks, n, null);

        Pc saved = new Pc("Дом", "http://192.168.1.5:8787", "https://pc.example.net", tok);
        ok(saved.mine(good), "свой: подпись нашим пропуском");
        ok(!saved.mine(other), "новая программа, но наш пропуск ей неизвестен → не он");
        ok(saved.mine(plain), "прежняя программа: тот же IP:порт, запись ни разу не подписывалась → он");
        ok(!saved.mine(plainHome), "прежняя программа на другом адресе с тем же home и именем → не он");
        saved.sig = true;
        ok(!saved.mine(plain), "запись уже подписывалась, а ответ без подписи с её адреса → не он (подставной)");
        ok(saved.mine(good), "подписывавшаяся запись — по подписи по-прежнему он");
        Pc noTok = new Pc("Дом", "http://192.168.1.5:8787", "", "");
        ok(!noTok.mine(good), "запись без пропуска по чужой подписи — не он");
        Pc back = Pc.listFromJson(Pc.listToJson(Collections.singletonList(saved))).get(0);
        saved.linked = true;
        Pc back2 = Pc.listFromJson(Pc.listToJson(Collections.singletonList(saved))).get(0);
        ok(back.sig && !back.linked && back2.linked, "признаки «подписывался» и «из ссылки» переживают сохранение");

        ok(!ru.raketo4ka.ryadom.net.Kabel.check(Url.parse("https://127.0.0.1:1"), "fedcba9876543210fedcba9876543210", 500),
                "метку кабеля спрашиваем только на петле по http");
        ru.raketo4ka.ryadom.net.Net.loopGuard = u -> false;
        try {
            Http.get(Url.parse("http://127.0.0.1:1"), "/stat", "x", 500);
            ok(false, "охрана петли: соединение без метки не открыто");
        } catch (IOException e) {
            ok("кабель не подтвердился".equals(e.getMessage()), "охрана петли: соединение без метки не открыто («" + e.getMessage() + "»)");
        } finally {
            ru.raketo4ka.ryadom.net.Net.loopGuard = null;
        }
        // Кабель: свой ответчик /kabel на петле — знающий метку и не знающий
        String mark = "fedcba9876543210fedcba9876543210";
        ok(kabel(mark, mark), "кабель: ответчик знает метку → подтверждён");
        ok(!kabel(mark, "0123456789abcdef0123456789abcdef"), "кабель: чужой ответчик на том же порту → не подтверждён");
    }

    /** Поднять на петле ответчик /kabel, считающий подпись меткой his, и спросить его меткой ours. */
    static boolean kabel(String ours, String his) throws Exception {
        try (ServerSocket ss = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            Thread t = new Thread(() -> {
                try (Socket c = ss.accept()) {
                    InputStream in = c.getInputStream();
                    StringBuilder line = new StringBuilder();
                    for (int ch; (ch = in.read()) >= 0 && ch != '\n'; ) line.append((char) ch);
                    String path = line.toString().split(" ")[1];
                    String cc = path.substring(path.indexOf("c=") + 2);
                    String body = "{\"s\":[\"" + Discovery.hmac(his, "ryadom-kabel\n" + cc) + "\"]}";
                    String resp = "HTTP/1.1 200 OK\r\nContent-Length: " + body.length() + "\r\nConnection: close\r\n\r\n" + body;
                    c.getOutputStream().write(resp.getBytes(StandardCharsets.US_ASCII));
                } catch (IOException ignored) { }
            });
            t.setDaemon(true);
            t.start();
            return ru.raketo4ka.ryadom.net.Kabel.check(Url.parse("http://127.0.0.1:" + ss.getLocalPort()), ours, 2000);
        }
    }

    static void offline() throws Exception {
        ok(Url.parse("192.168.1.5").toString().equals("http://192.168.1.5:8787"), "адрес без схемы → http, порт 8787");
        ok(Url.parse("https://Pc.Example.net/").toString().equals("https://pc.example.net"), "https без порта → 443");
        ok(Url.parse("http://10.0.0.2:8787/?pin=1").port == 8787, "порт и хвост адреса разобраны");
        ok(Http.enc("привет & мир").equals("%D0%BF%D1%80%D0%B8%D0%B2%D0%B5%D1%82%20%26%20%D0%BC%D0%B8%D1%80"), "кодирование текста в %XX");
        String[] l = Pc.parseLink("ryadom://open?u=" + Http.enc("https://pc.example.net") + "&pin=012345");
        ok(l != null && l[0].equals("https://pc.example.net") && l[1].isEmpty() && l[2].equals("012345"), "ссылка ryadom://open?u=…&pin=…");
        l = Pc.parseLink("ryadom://open?u=" + Http.enc("http://192.168.1.5:8787") + "&t=0123456789abcdef0123456789abcdef");
        ok(l != null && l[0].equals("http://192.168.1.5:8787") && l[1].equals("0123456789abcdef0123456789abcdef"), "ссылка ryadom://open?u=…&t=<пропуск>");
        l = Pc.parseLink("ryadom://open?u=x&t=abc%0D%0ACookie:%20z");
        ok(l != null && l[1].isEmpty(), "пропуск с переводом строки из ссылки отброшен");
        List<Pc> pcs = new ArrayList<>();
        pcs.add(new Pc("Дом \"ПК\"", "http://192.168.1.5:8787", "https://pc.example.net", "abc"));
        List<Pc> back = Pc.listFromJson(Pc.listToJson(pcs));
        ok(back.size() == 1 && back.get(0).name.equals("Дом \"ПК\"") && back.get(0).token.equals("abc"), "список компьютеров туда-обратно через JSON");
        List<Url> ord = back.get(0).order("http://192.168.1.5:8787");
        ok(ord.size() == 2 && !ord.get(0).tls, "нашёлся в сети → сначала адрес в сети, потом постоянный");
        ord = back.get(0).order(null);
        ok(ord.size() == 1 && ord.get(0).tls, "не нашёлся → только постоянный https, сохранённый http не пробуем (КС-2)");
        ok(new Pc("", "http://192.168.1.5:8787", "", "abc").order(null).isEmpty(), "только адрес в сети и не нашёлся → адресов нет");
        Discovery.Found f = Discovery.parse("192.168.1.5", "{\"name\":\"Дом\",\"port\":8787,\"home\":\"https://pc.example.net\",\"ver\":1}");
        ok(f != null && f.lan().equals("http://192.168.1.5:8787") && f.home.equals("https://pc.example.net"), "ответ на поиск в сети разобран");
        poisk();
        byte[][] csd = H264.opusCsd(48000, 2);
        ok(csd[0].length == 19 && csd[1].length == 8 && csd[2].length == 8
                && new String(csd[0], 0, 8, StandardCharsets.US_ASCII).equals("OpusHead"), "CSD для Opus: 19 + 8 + 8 байт");
        byte[] hdr = new byte[] { (byte) 0xA2, 1, 0, 10, 0, 20, 3, 0, 2, 0, 7, (byte) 0x80, 4, 0x38, 0, 0, 0, 1, 0x65 };
        Frame fr = Frame.parse(hdr);
        ok(fr != null && fr.key && fr.vx == 10 && fr.vy == 20 && fr.vw == 768 && fr.vh == 512 && fr.sw == 1920 && fr.sh == 1080
                && fr.len == 5, "заголовок кадра 0xA2: 14 байт, числа старшим байтом вперёд");
        ok(!fr.av1, "0xA2 — кадр H.264");
        // AV1: разделитель (тип 2, длина 0), заголовок последовательности (тип 1, 3 байта), кадр (тип 6, 2 байта)
        byte[] av = new byte[] { (byte) 0xA6, 1, 0, 0, 0, 0, 7, (byte) 0x80, 4, 0x38, 7, (byte) 0x80, 4, 0x38,
                0x12, 0x00, 0x0A, 0x03, 0x11, 0x22, 0x33, 0x32, 0x02, 0x10, 0x20 };
        Frame fa = Frame.parse(av);
        byte[] sh = fa == null ? null : Av1.sequenceHeader(fa.buf, fa.off, fa.len);
        ok(fa != null && fa.av1 && fa.key && fa.vw == 1920 && fa.vh == 1080 && fa.len == 11
                && sh != null && Arrays.equals(sh, new byte[] { 0x0A, 0x03, 0x11, 0x22, 0x33 }),
                "кадр AV1 0xA6: тот же заголовок, заголовок последовательности найден среди OBU");
        ok(Av1.sequenceHeader(av, 21, av.length - 21) == null, "без заголовка последовательности → null");
        ok(Frame.parse(new byte[] { (byte) 0xA5, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0 }) == null, "незнакомый тип кадра отброшен");
        // Курсор: пришедшее место + неучтённые сдвиги
        ru.raketo4ka.ryadom.net.Cursor c = new ru.raketo4ka.ryadom.net.Cursor();
        c.onServer(100, 100, 1920, 1080, 0);
        c.move(10, 0);
        String m1 = c.takeMove();
        c.move(5, 0);
        String m2 = c.takeMove();
        c.onServer(110, 100, 1920, 1080, 1);     // учтён только первый сдвиг
        for (int i = 0; i < 100; i++) c.step(16);
        ok("c=m&x=10&y=0&s=1".equals(m1) && "c=m&x=5&y=0&s=2".equals(m2) && Math.round(c.x()) == 115,
                "курсор: номер сдвига, наложение неучтённого (ждали 115, вышло " + Math.round(c.x()) + ")");
        micOffline();
        // Поиск в сети: ответчик на своём порту петли, в сеть не кричим (onlyExtra).
        // Отвечает как новая программа: на «RYADOM? n=… k=…» — с подписью нашим пропуском.
        final int dport = 18788;
        final String tok = "00112233445566778899aabbccddeeff";
        try (DatagramSocket fake = new DatagramSocket(dport, InetAddress.getByName("127.0.0.1"))) {
            fake.setSoTimeout(6000);
            final Discovery.Found[] got = new Discovery.Found[1];
            Discovery d = new Discovery(x -> { if (x.sig) got[0] = x; }, dport);
            d.onlyExtra = true;
            d.extra.add(InetAddress.getByName("127.0.0.1"));
            d.tokens = () -> Collections.singletonList(tok);
            d.start();
            boolean asked = false, plain = false;
            try {
                for (int i = 0; i < 2; i++) {
                    DatagramPacket p = new DatagramPacket(new byte[600], 600);
                    fake.receive(p);
                    String q = new String(p.getData(), 0, p.getLength(), StandardCharsets.US_ASCII);
                    if (q.equals("RYADOM?")) { plain = true; continue; }
                    if (!q.startsWith("RYADOM? n=") || !q.endsWith(" k=" + Discovery.tokId(tok))) continue;
                    asked = true;
                    String n = q.substring(10, q.indexOf(' ', 10));
                    String sg = Discovery.hmac(tok, "ryadom-poisk\n" + n + "\n127.0.0.1:8795");
                    byte[] ans = ("{\"name\":\"Проверка\",\"port\":8795,\"home\":\"\",\"ver\":1,\"ip\":\"127.0.0.1\",\"sig\":{\""
                            + Discovery.tokId(tok) + "\":\"" + sg + "\"}}").getBytes(StandardCharsets.UTF_8);
                    fake.send(new DatagramPacket(ans, ans.length, p.getAddress(), p.getPort()));
                }
            } catch (IOException e) {
                System.out.println("  (запрос не дошёл до своего же порта: " + e.getMessage() + ")");
            }
            long t = System.currentTimeMillis();
            while (got[0] == null && System.currentTimeMillis() - t < 3000) Thread.sleep(20);
            d.stop();
            ok(asked && plain && got[0] != null && got[0].port == 8795 && got[0].signed.contains(tok),
                    "поиск: ушли оба запроса, подписанный ответ от " + (got[0] == null ? "?" : got[0].ip) + " узнан по пропуску");
        }
    }
}
