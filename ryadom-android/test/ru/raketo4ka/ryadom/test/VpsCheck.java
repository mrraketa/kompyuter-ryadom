package ru.raketo4ka.ryadom.test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * Труба через свой сервер (VPS), этап 1 — сторона ПК, против проверочной копии.
 * Подставная труба здесь же, по договору vps/PROTOKOL.md: порт ПК — TLS на ключе из
 * keytool (закрепляется в txt\vps.txt копии), порт клиентов — обычный TCP, в запасное
 * соединение пишется строка PROXY с выдуманным адресом «телефона», дальше байты копируются.
 * «Телефон» поднимает TLS сквозь трубу и закрепляет отпечаток ключа ПК (SHA-256 от
 * SubjectPublicKeyInfo, base64url без '='), как будут делать приложения.
 *
 * Проверка сама пишет txt\vps.txt копии, запускает её (--port N --no-input --cast-on) и
 * гасит только свой процесс. Код и пропуск копии — из её pin.txt, не печатаются.
 *   javac -d out test/.../VpsCheck.java
 *   java -cp out ru.raketo4ka.ryadom.test.VpsCheck <папка копии со srv.exe> <порт копии> [--pc-port 18343] [--client-port 18344]
 *   ... VpsCheck <папка копии> <порт копии> --relay-py vps\relay.py   — сквозная с настоящей трубой
 *     (Python в PATH, openssl из Git для Windows; труба слушает только петлю). Порты 18401+
 *     не брать — их занимают проверки vps/relay_test.py.
 *
 * Что проверяется: труба поднимается (управляющее + запасные, пароль верный); /stat с
 * пропуском отвечает через трубу; отпечаток в рукопожатии совпадает с журналом; вход по
 * коду даёт cookie с Secure (а напрямую — без); три WebSocket (/ws, /wsv, /wsa) — три
 * разных соединения до ПК одновременно; запасных не хватило — NEED, все дошли; строки
 * входа и замка в журнале — с адресом «телефона», а не трубы; неверная строка PROXY →
 * закрытие; обрыв сервера на 30 с → труба сама поднимается ≤ 30 с после возврата;
 * PING → PONG; сервер замолчал (нет PING) → ПК переподключается; тело POST, пришедшее
 * вместе с заголовком, не теряется; «Сменить код и выгнать всех» рвёт и соединения
 * трубы; подменённый ключ ПК → «телефон» со старым отпечатком отказывает.
 */
public final class VpsCheck {
    static int fails;
    static final String HOST = "127.0.0.1";          // адрес сервера в vps.txt — его же «телефон» шлёт в Host
    static final String PHONE_A = "198.51.100.23";  // адрес «телефона» для замка перебора
    static final String PHONE_B = "198.51.100.24";
    static final String PHONE_C = "198.51.100.25";

    static void ok(boolean c, String what) {
        System.out.println((c ? "  ДА   " : "  НЕТ  ") + what);
        if (!c) fails++;
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 0xFF));
        return s.toString();
    }

    /** Отпечаток ключа: SHA-256 от DER SubjectPublicKeyInfo, base64url без '='. */
    static String pinOf(java.security.cert.Certificate c) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(c.getPublicKey().getEncoded());
            return Base64.getUrlEncoder().withoutPadding().encodeToString(h);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    static Thread bg(Runnable r) {
        Thread t = new Thread(r);
        t.setDaemon(true);
        t.start();
        return t;
    }

    static void close(Socket s) {
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }

    /** Строка до \n (без \r\n), не длиннее max байт; null — конец потока или слишком длинная. */
    static String line(InputStream in, int max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int ch; (ch = in.read()) >= 0; ) {
            if (ch == '\n') {
                String s = b.toString(StandardCharsets.US_ASCII.name());
                return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
            }
            b.write(ch);
            if (b.size() > max) return null;
        }
        return null;
    }

    // =====================================================================
    // Подставная труба по договору vps/PROTOKOL.md
    // =====================================================================
    static final class Relay {
        final SSLContext ctx;
        final int pcPort, clientPort;
        final String secret;
        volatile ServerSocket pcSrv, cliSrv;
        volatile boolean on, silent;
        final AtomicInteger ctrlN = new AtomicInteger(), spareN = new AtomicInteger(), badHello = new AtomicInteger(),
                needN = new AtomicInteger(), pongN = new AtomicInteger(), pairN = new AtomicInteger(),
                statN = new AtomicInteger(), active = new AtomicInteger(), spareIds = new AtomicInteger(),
                maxActive = new AtomicInteger();
        volatile Ctl ctl;
        final LinkedBlockingDeque<Spare> spares = new LinkedBlockingDeque<>();
        final Set<Socket> all = ConcurrentHashMap.newKeySet();
        /** Порт «телефона» (его локальный) → адрес в строке PROXY. */
        final Map<Integer, String> ipFor = new ConcurrentHashMap<>();
        /** Порт «телефона» → номер запасного соединения ПК, с которым его спарили. */
        final Map<Integer, Integer> spareOf = new ConcurrentHashMap<>();

        static final class Ctl {
            Socket s;
            OutputStream out;
            volatile long lastPong;
        }

        static final class Spare {
            int id;
            Socket s;
            OutputStream out;
            volatile OutputStream cli;   // куда отдавать байты от ПК (клиент или сборщик)
            volatile Socket cliSock;
            volatile boolean dead;
            final ByteArrayOutputStream got = new ByteArrayOutputStream();
        }

        Relay(SSLContext ctx, int pcPort, int clientPort, String secret) {
            this.ctx = ctx; this.pcPort = pcPort; this.clientPort = clientPort; this.secret = secret;
        }

        void start() throws IOException {
            SSLServerSocket ps = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket();
            ps.setReuseAddress(true);
            ps.bind(new InetSocketAddress("127.0.0.1", pcPort));
            ServerSocket cs = new ServerSocket();
            cs.setReuseAddress(true);
            cs.bind(new InetSocketAddress("127.0.0.1", clientPort));
            pcSrv = ps; cliSrv = cs; on = true;
            bg(() -> acceptPc(ps));
            bg(() -> acceptCli(cs));
            bg(this::pinger);
        }

        void stop() {
            on = false;
            try { if (pcSrv != null) pcSrv.close(); } catch (IOException ignored) { }
            try { if (cliSrv != null) cliSrv.close(); } catch (IOException ignored) { }
            for (Socket s : all) close(s);
            all.clear();
            spares.clear();
            ctl = null;
        }

        void acceptPc(ServerSocket ss) {
            while (on) {
                Socket s;
                try { s = ss.accept(); } catch (IOException e) { return; }
                all.add(s);
                bg(() -> pc(s));
            }
        }

        void pc(Socket s) {
            try {
                s.setSoTimeout(10000);
                ((SSLSocket) s).startHandshake();
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();
                String hello = line(in, 200);
                if (hello != null && hello.equals("RYADOM1 CTRL " + secret)) {
                    Ctl c = new Ctl();
                    c.s = s; c.out = out; c.lastPong = System.currentTimeMillis();
                    synchronized (out) { out.write("OK 1\n".getBytes(StandardCharsets.US_ASCII)); out.flush(); }
                    Ctl old = ctl;
                    ctl = c;
                    ctrlN.incrementAndGet();
                    if (old != null) close(old.s);
                    s.setSoTimeout(0);
                    for (String l; (l = line(in, 4096)) != null; ) {
                        if (l.equals("PONG")) { pongN.incrementAndGet(); c.lastPong = System.currentTimeMillis(); }
                        else if (l.equals("STAT")) {
                            statN.incrementAndGet();
                            String j = "STAT {\"spares\":" + spares.size() + ",\"clients\":" + active.get() + ",\"uptime\":1,\"version\":\"test\"}\n";
                            synchronized (out) { out.write(j.getBytes(StandardCharsets.US_ASCII)); out.flush(); }
                        }
                    }
                    if (ctl == c) ctl = null;
                    close(s);
                    return;
                }
                if (hello != null && hello.equals("RYADOM1 SPARE " + secret)) {
                    Spare sp = new Spare();
                    sp.id = spareIds.incrementAndGet();
                    sp.s = s; sp.out = out;
                    s.setSoTimeout(0);
                    spareN.incrementAndGet();
                    spares.addLast(sp);
                    while (spares.size() > 32) { Spare o = spares.pollFirst(); if (o != null) { o.dead = true; close(o.s); } }
                    // Этот поток — чтение от ПК: до пары ПК молчать обязан, после — байты клиенту.
                    byte[] b = new byte[16384];
                    try {
                        for (int n; (n = in.read(b)) > 0; ) {
                            OutputStream co = sp.cli;
                            if (co == null) break;   // ПК заговорил до строки PROXY — нарушение
                            co.write(b, 0, n);
                            co.flush();
                        }
                    } catch (IOException ignored) { }
                    sp.dead = true;
                    spares.remove(sp);
                    close(s);
                    close(sp.cliSock);
                    return;
                }
                badHello.incrementAndGet();
                sleep(1000);
                close(s);
            } catch (IOException e) {
                close(s);
            }
        }

        void pinger() {
            int tick = 0;
            while (on) {
                sleep(1000);
                tick++;
                Ctl c = ctl;
                if (c == null) continue;
                if (!silent && System.currentTimeMillis() - c.lastPong > 45000) { close(c.s); continue; }
                if (silent || tick % 15 != 0) continue;
                try { synchronized (c.out) { c.out.write("PING\n".getBytes(StandardCharsets.US_ASCII)); c.out.flush(); } }
                catch (IOException e) { close(c.s); }
            }
        }

        void need(int n) {
            Ctl c = ctl;
            if (c == null) return;
            try {
                synchronized (c.out) { c.out.write(("NEED " + n + "\n").getBytes(StandardCharsets.US_ASCII)); c.out.flush(); }
                needN.incrementAndGet();
            } catch (IOException ignored) { }
        }

        /** Свежее живое запасное; нет — NEED и ждать до waitMs. */
        Spare take(int waitMs) {
            long until = System.currentTimeMillis() + waitMs;
            boolean asked = false;
            while (true) {
                Spare sp;
                while ((sp = spares.pollLast()) != null) if (!sp.dead) return sp;
                if (System.currentTimeMillis() >= until || !on) return null;
                if (!asked) { need(2); asked = true; }
                sleep(20);
            }
        }

        void acceptCli(ServerSocket ss) {
            while (on) {
                Socket c;
                try { c = ss.accept(); } catch (IOException e) { return; }
                all.add(c);
                bg(() -> client(c));
            }
        }

        void client(Socket c) {
            Spare sp = take(5000);
            if (sp == null) { close(c); return; }
            pairN.incrementAndGet();
            int act = active.incrementAndGet();
            maxActive.accumulateAndGet(act, Math::max);
            try {
                int lp = c.getPort();
                String ip = ipFor.getOrDefault(lp, "198.51.100.9");
                spareOf.put(lp, sp.id);
                sp.cliSock = c;
                sp.cli = c.getOutputStream();
                String px = ip.contains(":") ? "PROXY TCP6 " + ip + " 2001:db8::5 " + lp + " 443\r\n"
                                             : "PROXY TCP4 " + ip + " 203.0.113.5 " + lp + " 443\r\n";
                synchronized (sp.out) { sp.out.write(px.getBytes(StandardCharsets.US_ASCII)); sp.out.flush(); }
                InputStream in = c.getInputStream();
                byte[] b = new byte[16384];
                for (int n; (n = in.read(b)) > 0; ) { synchronized (sp.out) { sp.out.write(b, 0, n); sp.out.flush(); } }
            } catch (IOException ignored) {
            } finally {
                active.decrementAndGet();
                close(sp.s);
                close(c);
            }
        }

        /** Взять запасное и написать в него сырую строку; true — ПК закрыл его за waitMs. */
        boolean raw(String text, int waitMs) {
            Spare sp = take(3000);
            if (sp == null) return false;
            sp.cli = sp.got;   // ответ ПК (его быть не должно) — в сборщик
            try { synchronized (sp.out) { sp.out.write(text.getBytes(StandardCharsets.ISO_8859_1)); sp.out.flush(); } }
            catch (IOException e) { return true; }
            long until = System.currentTimeMillis() + waitMs;
            while (!sp.dead && System.currentTimeMillis() < until) sleep(20);
            boolean closed = sp.dead;
            close(sp.s);
            return closed;
        }
    }

    // =====================================================================
    // «Телефон»: TCP до порта клиентов, внутри — TLS с закреплением отпечатка ПК
    // =====================================================================
    static final class PinTrust extends X509ExtendedTrustManager {
        final String want;
        volatile String seen;

        PinTrust(String want) { this.want = want; }

        void check(X509Certificate[] chain) throws CertificateException {
            if (chain == null || chain.length == 0) throw new CertificateException("нет сертификата");
            seen = pinOf(chain[0]);
            if (want != null && !want.equals(seen)) throw new CertificateException("ключ компьютера не совпал");
        }

        @Override public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException { check(c); }
        @Override public void checkServerTrusted(X509Certificate[] c, String a, Socket s) throws CertificateException { check(c); }
        @Override public void checkServerTrusted(X509Certificate[] c, String a, SSLEngine e) throws CertificateException { check(c); }
        @Override public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException { throw new CertificateException(); }
        @Override public void checkClientTrusted(X509Certificate[] c, String a, Socket s) throws CertificateException { throw new CertificateException(); }
        @Override public void checkClientTrusted(X509Certificate[] c, String a, SSLEngine e) throws CertificateException { throw new CertificateException(); }
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }

    static final class Phone {
        Socket raw;
        SSLSocket s;
        PinTrust trust;
        String err = "";
    }

    // Ключи только для одноразовой копии. Протокол как у приложений ПК 19.
    static final java.util.Map<String, java.security.KeyPair> devices = new java.util.HashMap<>();
    static synchronized java.security.KeyPair device(String pin) throws Exception {
        if (!devices.containsKey(pin)) {
            java.security.KeyPairGenerator gen = java.security.KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            devices.put(pin, gen.generateKeyPair());
        }
        return devices.get(pin);
    }

    static void prove(SSLSocket socket, String pin) throws Exception {
        OutputStream out = socket.getOutputStream();
        out.write(new byte[] { 0, 82, 89, 65, 80, 80, 49, 10 });
        out.flush();
        byte[] nonce = new byte[32];
        new java.io.DataInputStream(socket.getInputStream()).readFully(nonce);
        java.security.KeyPair kp = device(pin);
        java.security.Signature sig = java.security.Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(("Ryadom/VPS/1\n" + pin + "\n").getBytes(StandardCharsets.US_ASCII));
        sig.update(nonce);
        byte[] mod = ((java.security.interfaces.RSAPublicKey) kp.getPublic()).getModulus().toByteArray();
        out.write(mod, mod.length - 256, 256);
        out.write(sig.sign());
        out.flush();
    }

    /** Соединение «телефона» сквозь трубу. pin == null — принять любой ключ и запомнить его. */
    static Phone phone(Relay r, String ip, String pin) {
        Phone p = new Phone();
        p.trust = new PinTrust(pin);
        try {
            p.raw = new Socket();
            p.raw.bind(new InetSocketAddress("127.0.0.1", 0));
            r.ipFor.put(p.raw.getLocalPort(), ip);
            p.raw.connect(new InetSocketAddress("127.0.0.1", r.clientPort), 3000);
            p.raw.setSoTimeout(10000);
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(null, new TrustManager[] { p.trust }, null);
            p.s = (SSLSocket) sc.getSocketFactory().createSocket(p.raw, "203.0.113.5", 443, true);
            p.s.startHandshake();
            if (pin != null) prove(p.s, pin);
        } catch (Exception e) {
            Throwable t = e;
            while (t.getCause() != null) t = t.getCause();
            p.err = t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : "");
            close(p.s);
            close(p.raw);
            p.s = null;
        }
        return p;
    }

    static final class Resp {
        int code = -1;
        String head = "", body = "", err = "";
    }

    /** Весь ответ до закрытия (Connection: close). */
    static Resp read(InputStream in) throws IOException {
        Resp r = new Resp();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try {
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        } catch (IOException e) {
            if (b.size() == 0) throw e;
        }
        String all = b.toString(StandardCharsets.UTF_8.name());
        int e = all.indexOf("\r\n\r\n");
        r.head = e >= 0 ? all.substring(0, e) : all;
        r.body = e >= 0 ? all.substring(e + 4) : "";
        String[] p = r.head.split("\r\n")[0].split(" ");
        if (p.length >= 2) try { r.code = Integer.parseInt(p[1]); } catch (NumberFormatException ignored) { }
        return r;
    }

    static String request(String path, String host, String... headers) {
        StringBuilder q = new StringBuilder("GET ").append(path).append(" HTTP/1.1\r\nHost: ").append(host).append("\r\n");
        for (String h : headers) q.append(h).append("\r\n");
        return q.append("Connection: close\r\n\r\n").toString();
    }

    /** Запрос сквозь трубу «телефоном» с адресом ip. */
    static Resp get(Relay r, String ip, String pin, String path, String host, String... headers) {
        Phone p = phone(r, ip, pin);
        Resp res = new Resp();
        if (p.s == null) { res.err = p.err; return res; }
        try {
            OutputStream out = p.s.getOutputStream();
            out.write(request(path, host, headers).getBytes(StandardCharsets.UTF_8));
            out.flush();
            Resp x = read(p.s.getInputStream());
            return x;
        } catch (IOException e) {
            res.err = e.getClass().getSimpleName() + ": " + e.getMessage();
            return res;
        } finally {
            close(p.s);
        }
    }

    /** Запрос напрямую на петлю — как кабель или браузер на самом ПК. */
    static Resp direct(int port, String path, String... headers) {
        Resp res = new Resp();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            s.setSoTimeout(8000);
            s.getOutputStream().write(request(path, "127.0.0.1:" + port, headers).getBytes(StandardCharsets.UTF_8));
            return read(s.getInputStream());
        } catch (IOException e) {
            res.err = e.getMessage();
            return res;
        }
    }

    // ---------- WebSocket ----------
    static final class WsRes {
        Phone p;
        int code = -1;
        int op = -1;          // код первого сообщения от ПК
        String err = "";
    }

    static WsRes ws(Relay r, String ip, String pin, String path, String tok) {
        WsRes w = new WsRes();
        w.p = phone(r, ip, pin);
        if (w.p.s == null) { w.err = w.p.err; return w; }
        try {
            byte[] k = new byte[16];
            new SecureRandom().nextBytes(k);
            String req = "GET " + path + " HTTP/1.1\r\nHost: " + HOST + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: " + Base64.getEncoder().encodeToString(k) +
                    "\r\nCookie: t=" + tok + "\r\n\r\n";
            OutputStream out = w.p.s.getOutputStream();
            out.write(req.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = w.p.s.getInputStream();
            String st = line(in, 200);
            if (st != null) { String[] sp = st.split(" "); if (sp.length >= 2) w.code = Integer.parseInt(sp[1]); }
            for (String h; (h = line(in, 2000)) != null && h.length() > 0; ) { }
            if (w.code != 101) return w;
            w.p.s.setSoTimeout(8000);
            int b0 = in.read(), b1 = in.read();
            if (b0 >= 0 && b1 >= 0) w.op = b0 & 0x0F;
        } catch (Exception e) {
            w.err = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        return w;
    }

    // ---------- копия и её журнал ----------
    static Process launch(Path exe, Path dir, int port) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(exe.toString(), "--port", String.valueOf(port), "--no-input", "--cast-on");
        pb.directory(dir.toFile());
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        return pb.start();
    }

    static boolean portUp(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 500);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    static long size(Path f) {
        try { return Files.exists(f) ? Files.size(f) : 0; } catch (IOException e) { return 0; }
    }

    /** Журнал копии с отметки mark (байты от начала start.txt). */
    static String journal(Path f, long mark) {
        try {
            byte[] b = Files.readAllBytes(f);
            if (mark > b.length) mark = 0;
            return new String(b, (int) mark, b.length - (int) mark, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    static final Pattern PIN_LINE = Pattern.compile("отпечаток ключа этого компьютера ([A-Za-z0-9_-]{43})");

    /** Отпечаток ПК из журнала (последний после mark), ждать до waitMs. */
    static String pcPin(Path jr, long mark, int waitMs) {
        long until = System.currentTimeMillis() + waitMs;
        do {
            Matcher m = PIN_LINE.matcher(journal(jr, mark));
            String last = null;
            while (m.find()) last = m.group(1);
            if (last != null) return last;
            sleep(250);
        } while (System.currentTimeMillis() < until);
        return null;
    }

    static boolean waitFor(java.util.function.BooleanSupplier c, int ms) {
        long until = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < until) {
            if (c.getAsBoolean()) return true;
            sleep(100);
        }
        return c.getAsBoolean();
    }

    static String lines(String text, String needle) {
        StringBuilder b = new StringBuilder();
        for (String l : text.split("\r?\n")) if (l.contains(needle)) b.append("        ").append(l.length() > 160 ? l.substring(0, 160) + "…" : l).append('\n');
        return b.toString();
    }

    public static void main(String[] a) throws Exception {
        Path dir = Paths.get(a[0]).toAbsolutePath();
        int port = Integer.parseInt(a[1]);
        // Порты 18401 и выше заняты проверками vps/relay_test.py — берём ниже.
        int pcPort = 18343, cliPort = 18344;
        Path relayPy = null;
        for (int i = 2; i + 1 < a.length; i++) {
            if (a[i].equals("--pc-port")) pcPort = Integer.parseInt(a[i + 1]);
            if (a[i].equals("--client-port")) cliPort = Integer.parseInt(a[i + 1]);
            if (a[i].equals("--relay-py")) relayPy = Paths.get(a[i + 1]).toAbsolutePath();
        }
        Path exe = dir.resolve("srv.exe"), txt = dir.resolve("txt"), jr = txt.resolve("start.txt");
        Files.createDirectories(txt);
        if (portUp(port)) {
            System.out.println("порт " + port + " уже занят — копия запущена? Погаси свою копию и запусти снова");
            System.exit(2);
        }
        if (relayPy != null) {
            runPy(relayPy, exe, dir, port, txt, jr, pcPort, cliPort);
            System.out.println(fails == 0 ? "ИТОГ: всё прошло" : "ИТОГ: не прошло проверок: " + fails);
            System.exit(fails == 0 ? 0 : 1);
        }

        // Ключ подставного сервера и пароль трубы.
        Path work = Files.createTempDirectory("vpscheck");
        Path p12 = work.resolve("relay.p12");
        String keytool = Paths.get(System.getProperty("java.home"), "bin", "keytool").toString();
        Process kt = new ProcessBuilder(keytool, "-genkeypair", "-alias", "relay", "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=relay-test", "-validity", "3", "-storetype", "PKCS12", "-keystore", p12.toString(),
                "-storepass", "ryadomtest", "-keypass", "ryadomtest").redirectErrorStream(true).start();
        kt.getInputStream().readAllBytes();
        kt.waitFor();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(p12)) { ks.load(in, "ryadomtest".toCharArray()); }
        String relayPin = pinOf(ks.getCertificate("relay"));
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "ryadomtest".toCharArray());
        SSLContext rctx = SSLContext.getInstance("TLS");
        rctx.init(kmf.getKeyManagers(), null, null);
        byte[] sb = new byte[32];
        new SecureRandom().nextBytes(sb);
        String secret = hex(sb);

        Relay r = new Relay(rctx, pcPort, cliPort, secret);
        r.start();
        Files.write(txt.resolve("vps.txt"), ("host=" + HOST + "\r\nport=" + pcPort + "\r\npin=" + relayPin +
                "\r\nsecret=" + secret + "\r\n").getBytes(StandardCharsets.UTF_8));

        long mark0 = size(jr);
        Process pc = launch(exe, dir, port);
        try {
            run(r, pc, exe, dir, port, txt, jr, mark0, secret);
        } finally {
            pc.destroy();
            r.stop();
        }
        System.out.println(fails == 0 ? "ИТОГ: всё прошло" : "ИТОГ: не прошло проверок: " + fails);
        System.exit(fails == 0 ? 0 : 1);
    }

    static Process pcProc;

    // =====================================================================
    // Сквозная проверка с настоящей трубой vps/relay.py (Python, его ключ из openssl).
    // Адрес «телефона» тут настоящий — 127.0.0.1, сырые строки PROXY и молчание сервера
    // не подделать: это проверяет подставная труба выше. Здесь — что .NET-клиент ПК и
    // Python-сервер договариваются (TLS, приветствие, PING/PONG, NEED) и всё доходит.
    // =====================================================================
    static Process startRelay(Path relayPy, Path cfg, Path log) throws IOException {
        ProcessBuilder pb = new ProcessBuilder("python", "-I", relayPy.toString(), "--config", cfg.toString());
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        return pb.start();
    }

    static String text(Path f) {
        try { return new String(Files.readAllBytes(f), StandardCharsets.UTF_8); } catch (IOException e) { return ""; }
    }

    static void runPy(Path relayPy, Path exe, Path dir, int port, Path txt, Path jr, int pcPort, int cliPort) throws Exception {
        System.out.println("== сквозная проверка с vps/relay.py");
        Path work = Files.createTempDirectory("vpscheck-py");
        String openssl = null;
        for (String c : new String[] { "C:\\Program Files\\Git\\mingw64\\bin\\openssl.exe", "C:\\Program Files\\Git\\usr\\bin\\openssl.exe" })
            if (Files.exists(Paths.get(c))) { openssl = c; break; }
        if (openssl == null) { ok(false, "нет openssl (Git для Windows) — ключ трубы не сделать"); return; }
        // Та же команда, что в vps/setup.sh.
        Process op = new ProcessBuilder(openssl, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-sha256", "-days", "3",
                "-subj", "/CN=ryadom-relay", "-keyout", work.resolve("relay.key").toString(), "-out", work.resolve("relay.pem").toString())
                .redirectErrorStream(true).start();
        op.getInputStream().readAllBytes();
        op.waitFor();
        java.security.cert.Certificate rc;
        try (InputStream in = Files.newInputStream(work.resolve("relay.pem"))) {
            rc = java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
        String relayPin = pinOf(rc);
        byte[] sb = new byte[32];
        new SecureRandom().nextBytes(sb);
        String secret = hex(sb);
        // Только петля (иначе Windows спросит про брандмауэр); пределы с одного адреса
        // шире: все «телефоны» проверки приходят с 127.0.0.1. PING чаще — быстрее проверка.
        Path cfg = work.resolve("relay.json");
        Files.write(cfg, ("{\"secret\":\"" + secret + "\",\"cert\":\"relay.pem\",\"key\":\"relay.key\",\"listen\":[\"127.0.0.1\"]," +
                "\"pc_port\":" + pcPort + ",\"client_port\":" + cliPort + ",\"ping_interval\":5,\"pong_timeout\":15," +
                "\"per_ip_max\":256,\"per_ip_new\":1000}").getBytes(StandardCharsets.UTF_8));
        Path rlog = work.resolve("relay.log");
        Process relay = startRelay(relayPy, cfg, rlog);
        ok(waitFor(() -> text(rlog).contains("запущена"), 15000), "relay.py запущена (её журнал: «запущена»)");
        Files.write(txt.resolve("vps.txt"), ("host=" + HOST + "\r\nport=" + pcPort + "\r\npin=" + relayPin +
                "\r\nsecret=" + secret + "\r\n").getBytes(StandardCharsets.UTF_8));
        Relay r = new Relay(null, pcPort, cliPort, secret);   // только порт клиентов для «телефона»
        long mark0 = size(jr);
        Process pc = launch(exe, dir, port);
        try {
            ok(waitFor(() -> portUp(port), 20000), "копия поднялась на 127.0.0.1:" + port);
            List<String> pinTxt = Files.readAllLines(txt.resolve("pin.txt"), StandardCharsets.UTF_8);
            String code = pinTxt.get(0).trim().replace("\uFEFF", "");
            String tok = pinTxt.get(1).trim();
            String wrong = String.format("%06d", (Integer.parseInt(code) + 1) % 1000000);
            boolean up = waitFor(() -> journal(jr, mark0).contains("труба: связь с сервером " + HOST + ":" + pcPort + " есть"), 20000);
            ok(up, "ПК: «связь с сервером есть» (TLS .NET → Python, пароль принят)\n" + lines(journal(jr, mark0), "труба:"));
            if (!up) { System.out.println(text(rlog)); return; }
            sleep(1500);   // запасные успели открыться
            String pin = pcPin(jr, mark0, 5000);
            Phone tofu = phone(r, PHONE_B, null);
            ok(tofu.s != null && pin != null && pin.equals(tofu.trust.seen), "телефон → relay.py → ПК: рукопожатие " +
                    (tofu.s != null ? tofu.s.getSession().getProtocol() : tofu.err) + ", отпечаток = журнал");
            close(tofu.s);
            ok(get(r, PHONE_B, pin, "/?pin=" + code + "&n=VpsCheck", HOST).code == 302, "первый вход с ключом приложения по коду");
            Resp st = get(r, PHONE_B, pin, "/stat", HOST, "Cookie: t=" + tok);
            ok(st.code == 200 && st.body.contains("\"clients\""), "/stat с пропуском → " + st.code + " " + st.err);
            st = get(r, PHONE_B, pin, "/stat", HOST);
            ok(st.code == 401, "/stat без пропуска → " + st.code);
            st = get(r, PHONE_B, pin, "/?pin=" + code + "&n=VpsCheck", HOST);
            String sc = "";
            for (String h : st.head.split("\r\n")) if (h.toLowerCase().startsWith("set-cookie:")) sc = h;
            ok(st.code == 302 && sc.contains("; Secure"), "вход по коду → " + st.code + ", cookie " + (sc.contains("; Secure") ? "с Secure" : "без Secure"));

            WsRes w1 = ws(r, PHONE_C, pin, "/ws", tok), w2 = ws(r, PHONE_C, pin, "/wsv", tok), w3 = ws(r, PHONE_C, pin, "/wsa", tok);
            WsRes[] wl = { w1, w2, w3 };
            String[] names = { "/ws", "/wsv", "/wsa" };
            Set<Integer> lp = new HashSet<>();
            for (int i = 0; i < 3; i++) {
                ok(wl[i].code == 101 && wl[i].op >= 0, names[i] + " через relay.py: " + wl[i].code + ", первое сообщение " + (wl[i].op >= 0 ? "есть" : "нет") +
                        (wl[i].err.length() > 0 ? " — " + wl[i].err : ""));
                if (wl[i].p.raw != null) lp.add(wl[i].p.raw.getLocalPort());
            }
            // /ws жив и после того, как открылись остальные: ещё одно сообщение (курсор/ping за ≤ 2 с).
            boolean alive = false;
            try { w1.p.s.setSoTimeout(3000); InputStream in = w1.p.s.getInputStream(); alive = in.read() >= 0; } catch (Exception ignored) { }
            ok(lp.size() == 3 && alive, "три канала — три своих TCP-соединения до трубы, /ws жив, пока открыты остальные");
            for (WsRes w : wl) close(w.p.s);

            List<Thread> th = new ArrayList<>();
            AtomicInteger good = new AtomicInteger();
            final String pinF = pin;
            for (int i = 0; i < 9; i++) th.add(bg(() -> { Resp x = get(r, PHONE_B, pinF, "/auth", HOST); if (x.code == 200) good.incrementAndGet(); }));
            for (Thread t : th) t.join(15000);
            ok(good.get() == 9, "9 соединений разом через relay.py (запасных 4 → NEED): ответили " + good.get());

            long m2 = size(jr);
            for (int i = 0; i < 8; i++) get(r, PHONE_A, pin, "/?pin=" + wrong, HOST);
            sleep(300);
            String j2 = journal(jr, m2);
            ok(j2.contains("неверный код — адрес vps>127.0.0.1") && j2.contains("замок перебора — адрес vps>127.0.0.1") && !j2.contains("адрес 127.0.0.1"),
                    "журнал: адрес из строки PROXY relay.py, с пометкой vps>\n" + lines(j2, "вход:"));

            System.out.println("== relay.py: обрыв на 30 с и возврат");
            long m4 = size(jr);
            relay.destroy();
            relay.waitFor();
            long downAt = System.currentTimeMillis();
            ok(waitFor(() -> journal(jr, m4).contains("нет связи с сервером"), 5000), "ПК: «нет связи с сервером»");
            sleep(Math.max(0, 30000 - (System.currentTimeMillis() - downAt)));
            relay = startRelay(relayPy, cfg, rlog);
            long back = System.currentTimeMillis();
            long statAt = -1;
            while (System.currentTimeMillis() - back < 45000) {
                if (journal(jr, m4).contains("есть (Tls13) — снова") || journal(jr, m4).contains("есть (Tls12) — снова")) {
                    Resp x = get(r, PHONE_B, pin, "/stat", HOST, "Cookie: t=" + tok);
                    if (x.code == 200) { statAt = System.currentTimeMillis() - back; break; }
                }
                sleep(200);
            }
            ok(statAt >= 0 && statAt <= 30000, "после возврата relay.py /stat снова 200 через " + statAt + " мс (ждали ≤ 30 с)");

            System.out.println("== relay.py: PING раз в 5 с, нет PONG 15 с — закрыла бы; 25 с без обрыва");
            long m5 = size(jr);
            sleep(25000);
            ok(!journal(jr, m5).contains("нет связи"), "25 с управляющее живо (ПК отвечает PONG relay.py)\n" + lines(journal(jr, m5), "труба:"));
            String rl = text(rlog);
            ok(!rl.contains("Traceback"), "в журнале relay.py нет падений");
            ok(!rl.contains(secret), "в журнале relay.py нет пароля трубы");
            System.out.println("        журнал relay.py (хвост):");
            String[] rls = rl.split("\r?\n");
            for (int i = Math.max(0, rls.length - 14); i < rls.length; i++) System.out.println("        " + rls[i]);
        } finally {
            pc.destroy();
            pc.waitFor();
            relay.destroy();
            relay.waitFor();
        }
    }

    static void run(Relay r, Process pc, Path exe, Path dir, int port, Path txt, Path jr, long mark0, String secret) throws Exception {
        pcProc = pc;
        ok(waitFor(() -> portUp(port), 20000), "копия поднялась на 127.0.0.1:" + port);
        List<String> pinTxt = Files.readAllLines(txt.resolve("pin.txt"), StandardCharsets.UTF_8);
        String code = pinTxt.get(0).trim().replace("﻿", "");
        String tok = pinTxt.get(1).trim();
        String wrong = String.format("%06d", (Integer.parseInt(code) + 1) % 1000000);

        System.out.println("== труба поднимается сама");
        boolean up = waitFor(() -> r.ctrlN.get() >= 1, 20000);
        ok(up, "управляющее соединение пришло на сервер (CTRL с верным паролем), за 20 с");
        ok(r.badHello.get() == 0, "неверных приветствий не было: " + r.badHello.get());
        if (!up) {
            ok(false, "трубы нет — остальные проверки трубы не выполнялись");
            return;
        }
        ok(waitFor(() -> r.spares.size() >= 4, 10000), "запасных соединений ждёт клиента: " + r.spares.size() + " (ждали ≥ 4)");
        String pin = pcPin(jr, mark0, 5000);
        ok(pin != null, "отпечаток ключа ПК записан в журнал: " + (pin != null ? pin : "нет строки"));
        String jr0 = journal(jr, mark0);
        ok(!jr0.contains(secret), "пароля трубы в журнале нет");

        System.out.println("== /stat через трубу, TLS устройство↔ПК с закреплением ключа");
        Phone tofu = phone(r, PHONE_B, null);
        ok(tofu.s != null, "рукопожатие сквозь трубу прошло" + (tofu.s == null ? ": " + tofu.err : ", " + tofu.s.getSession().getProtocol()));
        close(tofu.s);
        ok(pin != null && pin.equals(tofu.trust.seen), "отпечаток в рукопожатии = отпечаток в журнале (разбор DER на ПК верный): " + tofu.trust.seen);
        if (pin == null) pin = tofu.trust.seen;
        ok(get(r, PHONE_B, pin, "/?pin=" + code + "&n=VpsCheck", HOST).code == 302, "первый вход с ключом приложения по коду");
        Resp st = get(r, PHONE_B, pin, "/stat", HOST, "Cookie: t=" + tok);
        ok(st.code == 200 && st.body.contains("\"clients\""), "/stat с пропуском → " + st.code + (st.err.length() > 0 ? " (" + st.err + ")" : "") + " (ждали 200 и JSON)");
        String relayWant = "\"relay\":\"https://" + HOST + "/#k=" + pin + "\"";
        ok(st.body.contains(relayWant), "/stat отдаёт путь через свой сервер: " + relayWant);
        st = get(r, PHONE_B, pin, "/stat", HOST);
        ok(st.code == 401, "/stat без пропуска → " + st.code + " (ждали 401: труба — не дом и не кабель)");
        st = get(r, PHONE_B, pin, "/auth", HOST);
        ok(st.code == 200 && st.body.contains("\"home\":false"), "/auth через трубу → " + st.code + " " + st.body.trim() + " (ждали home:false)");
        st = get(r, PHONE_B, pin, "/kabel?c=00000000111111112222222233333333", HOST);
        ok(st.code != 200, "/kabel через трубу не отвечает как кабель → " + st.code);

        System.out.println("== вход по коду: cookie с Secure только на TLS");
        st = get(r, PHONE_B, pin, "/?pin=" + code + "&n=VpsCheck", HOST);
        String sc = "";
        for (String h : st.head.split("\r\n")) if (h.toLowerCase().startsWith("set-cookie:")) sc = h;
        ok(st.code == 302 && sc.contains("; Secure"), "через трубу: " + st.code + ", Set-Cookie " + (sc.contains("; Secure") ? "с Secure" : "без Secure"));
        Resp d = direct(port, "/?pin=" + code);
        String dc = "";
        for (String h : d.head.split("\r\n")) if (h.toLowerCase().startsWith("set-cookie:")) dc = h;
        ok(d.code == 302 && dc.length() > 0 && !dc.contains("Secure"), "напрямую по петле: " + d.code + ", Set-Cookie " + (dc.contains("Secure") ? "с Secure" : "без Secure") + " (как было)");

        System.out.println("== три канала — три разных соединения до ПК");
        r.maxActive.set(r.active.get());
        WsRes w1 = ws(r, PHONE_C, pin, "/ws", tok), w2 = ws(r, PHONE_C, pin, "/wsv", tok), w3 = ws(r, PHONE_C, pin, "/wsa", tok);
        WsRes[] wl = { w1, w2, w3 };
        String[] names = { "/ws", "/wsv", "/wsa" };
        Set<Integer> ids = new HashSet<>();
        for (int i = 0; i < 3; i++) {
            ok(wl[i].code == 101 && wl[i].op >= 0, names[i] + ": " + wl[i].code + ", первое сообщение от ПК: " +
                    (wl[i].op >= 0 ? "есть (op " + wl[i].op + ")" : "нет") + (wl[i].err.length() > 0 ? " — " + wl[i].err : ""));
            if (wl[i].p.raw != null) { Integer id = r.spareOf.get(wl[i].p.raw.getLocalPort()); if (id != null) ids.add(id); }
        }
        ok(ids.size() == 3, "сервер спарил их с тремя разными соединениями ПК: " + ids);
        int act = r.maxActive.get();
        ok(act >= 3, "все три были живы одновременно, пар на сервере разом: " + act);
        for (WsRes w : wl) close(w.p.s);
        sleep(500);

        System.out.println("== запасных не хватило — NEED, и все клиенты дошли");
        int need0 = r.needN.get();
        List<Thread> th = new ArrayList<>();
        AtomicInteger good = new AtomicInteger();
        final String pinF = pin;
        for (int i = 0; i < 9; i++) th.add(bg(() -> { Resp x = get(r, PHONE_B, pinF, "/auth", HOST); if (x.code == 200) good.incrementAndGet(); }));
        for (Thread t : th) t.join(15000);
        ok(good.get() == 9, "9 одновременных соединений через трубу: ответили " + good.get());
        System.out.println("        (NEED от сервера за это время: " + (r.needN.get() - need0) + ")");

        System.out.println("== чужое имя в Host через трубу — не дом: пускаем, только строка в журнал");
        long m1 = size(jr);
        st = get(r, PHONE_B, pin, "/stat", "203.0.113.77", "Cookie: t=" + tok);
        ok(st.code == 200, "Host 203.0.113.77 с пропуском → " + st.code + " (ждали 200, как у роутера)");
        String j1 = journal(jr, m1);
        ok(j1.contains("пропускаю — чужое имя в Host «203.0.113.77» с vps>" + PHONE_B), "журнал: «пропускаю … с vps>" + PHONE_B + "»\n" + lines(j1, "чужое имя"));

        System.out.println("== журнал входа и замка — адрес «телефона», а не трубы");
        long m2 = size(jr);
        int pages = 0;
        for (int i = 0; i < 8; i++) {
            Resp x = get(r, PHONE_A, pin, "/?pin=" + wrong, HOST);
            if (x.code == 200 && x.body.contains("class='e'")) pages++;
        }
        ok(pages == 8, "8 неверных кодов через трубу — страница «Неверный код» " + pages + " раз из 8");
        Resp lockd = get(r, PHONE_A, pin, "/?pin=" + code, HOST);
        ok(lockd.code == 200 && lockd.body.contains("Подожди"), "с этого адреса вход заперт (и верный код ждёт): " + lockd.code);
        Resp other = get(r, PHONE_C, pin, "/?pin=" + code, HOST);
        ok(other.code == 302, "с другого адреса через ту же трубу вход открыт: " + other.code + " (замок по адресу телефона, а не трубы)");
        sleep(300);
        String j2 = journal(jr, m2);
        ok(j2.contains("неверный код — адрес vps>" + PHONE_A), "журнал: «неверный код — адрес vps>" + PHONE_A + "»\n" + lines(j2, "неверный код"));
        ok(j2.contains("замок перебора — адрес vps>" + PHONE_A), "журнал: «замок перебора — адрес vps>" + PHONE_A + "»\n" + lines(j2, "замок"));
        ok(!j2.contains("адрес 127.0.0.1") && !j2.contains("vps>127.0.0.1") && !j2.contains("адрес vps>203.0.113.5"),
                "в журнале нет адреса трубы (127.0.0.1) и сервера вместо адреса телефона");

        System.out.println("== неверная строка PROXY — ПК закрывает соединение");
        long m3 = size(jr);
        ok(r.raw("PROXY TCP4 999.1.1.1 203.0.113.5 50000 443\r\n", 3000), "адрес 999.1.1.1 → закрыто");
        ok(r.raw("GET / HTTP/1.1\r\n", 3000), "не PROXY, а HTTP → закрыто");
        ok(r.raw("PROXY TCP4 198.51.100.1 203.0.113.5 50000 443\n", 3000), "строка без \\r → закрыто");
        StringBuilder lng = new StringBuilder("PROXY TCP4 198.51.100.1 203.0.113.5 50000 443");
        while (lng.length() < 120) lng.append(' ');
        ok(r.raw(lng.append("\r\n").toString(), 3000), "строка длиннее 107 байт → закрыто");
        ok(r.raw("PROXY TCP4 2001:db8::1 203.0.113.5 50000 443\r\n", 3000), "TCP4 с адресом IPv6 → закрыто");
        ok(r.raw("PROXY TCP4 198.51.100.1 203.0.113.5 50000 80\r\n", 3000), "порт 80 (браузер, этап 3) → закрыто");
        sleep(300);
        String j3 = journal(jr, m3);
        ok(j3.contains("неверная строка PROXY"), "журнал: «неверная строка PROXY»\n" + lines(j3, "PROXY"));
        st = get(r, PHONE_B, pin, "/stat", HOST, "Cookie: t=" + tok);
        ok(st.code == 200, "после них труба работает: /stat → " + st.code);

        System.out.println("== обрыв сервера на 30 с — труба поднимается сама");
        long m4 = size(jr);
        r.stop();
        long downAt = System.currentTimeMillis();
        sleep(3000);
        String j4 = journal(jr, m4);
        ok(j4.contains("нет связи с сервером"), "журнал: «нет связи с сервером»\n" + lines(j4, "труба"));
        sleep(Math.max(0, 30000 - (System.currentTimeMillis() - downAt)));
        r.start();
        long back = System.currentTimeMillis();
        int c0 = r.ctrlN.get();
        long ctrlAt = -1, statAt = -1;
        while (System.currentTimeMillis() - back < 45000) {
            if (ctrlAt < 0 && r.ctrlN.get() > c0) ctrlAt = System.currentTimeMillis() - back;
            if (ctrlAt >= 0 && r.spares.size() > 0) {
                Resp x = get(r, PHONE_B, pin, "/stat", HOST, "Cookie: t=" + tok);
                if (x.code == 200) { statAt = System.currentTimeMillis() - back; break; }
            }
            sleep(200);
        }
        ok(ctrlAt >= 0 && ctrlAt <= 30000, "управляющее снова пришло через " + ctrlAt + " мс после возврата сервера (ждали ≤ 30 с)");
        ok(statAt >= 0 && statAt <= 30000, "/stat через трубу снова 200 через " + statAt + " мс после возврата");

        System.out.println("== PING от сервера — PONG от ПК");
        int pg0 = r.pongN.get();
        ok(waitFor(() -> r.pongN.get() > pg0, 20000), "на PING (раз в 15 с) ПК ответил PONG: " + (r.pongN.get() - pg0));
        ok(r.statN.get() > 0, "ПК спрашивал STAT (круг до сервера): " + r.statN.get() + " раз");

        System.out.println("== сервер молчит (нет PING) — ПК переподключается сам");
        r.silent = true;
        int c1 = r.ctrlN.get();
        long s0 = System.currentTimeMillis();
        boolean re = waitFor(() -> r.ctrlN.get() > c1, 65000);
        ok(re, "новое управляющее через " + (System.currentTimeMillis() - s0) + " мс без PING (ждали ≤ 46 с после последнего PING)");
        r.silent = false;

        System.out.println("== тело POST пришло вместе с заголовком — не теряется (PrefixStream)");
        String mark = "vpscheck-" + Long.toHexString(new SecureRandom().nextLong());
        byte[] body = ("vps 1\n" + mark + "\n").getBytes(StandardCharsets.UTF_8);
        String hdr = "POST /diag?d=VpsCheck HTTP/1.1\r\nHost: " + HOST + "\r\nCookie: t=" + tok +
                "\r\nContent-Type: text/plain\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
        byte[] one = new byte[hdr.length() + body.length];
        System.arraycopy(hdr.getBytes(StandardCharsets.US_ASCII), 0, one, 0, hdr.length());
        System.arraycopy(body, 0, one, hdr.length(), body.length);
        Phone pp = phone(r, PHONE_B, pin);
        int pc0 = -1;
        if (pp.s != null) {
            try {
                pp.s.getOutputStream().write(one);   // одной записью: тело в той же TLS-записи
                pp.s.getOutputStream().flush();
                pc0 = read(pp.s.getInputStream()).code;
            } catch (IOException e) { pp.err = e.getMessage(); }
            close(pp.s);
        }
        ok(pc0 == 204, "POST /diag через трубу → " + pc0 + " (ждали 204)");
        String day = java.time.LocalDate.now().toString();
        Path dg = txt.resolve("diag").resolve(day + ".txt");
        ok(waitFor(() -> { try { return Files.exists(dg) && new String(Files.readAllBytes(dg), StandardCharsets.UTF_8).contains(mark); } catch (IOException e) { return false; } }, 3000),
                "тело дошло до записи проверки целиком (txt\\diag\\" + day + ".txt)");

        System.out.println("== «Сменить код и выгнать всех» рвёт и соединения трубы");
        WsRes kw = ws(r, PHONE_C, pin, "/ws", tok);
        ok(kw.code == 101, "/ws через трубу открыт: " + kw.code);
        Resp rs = direct(port, "/test-reset");
        ok(rs.code == 200 && rs.body.trim().equals("ok"), "/test-reset (петля, проверочная копия) → " + rs.code + " " + rs.body.trim());
        long k0 = System.currentTimeMillis();
        boolean gone = false;
        if (kw.p.s != null) {
            try {
                kw.p.s.setSoTimeout(5000);
                InputStream kin = kw.p.s.getInputStream();
                byte[] kb = new byte[4096];
                while (System.currentTimeMillis() - k0 < 5000) { if (kin.read(kb) < 0) { gone = true; break; } }
            } catch (IOException e) { gone = true; }
            close(kw.p.s);
        }
        ok(gone && System.currentTimeMillis() - k0 < 4000, "канал /ws через трубу порван за " + (System.currentTimeMillis() - k0) + " мс");
        List<String> pin3 = Files.readAllLines(txt.resolve("pin.txt"), StandardCharsets.UTF_8);
        String tokOld = tok;
        tok = pin3.get(1).trim();
        String freshCode = pin3.get(0).trim().replace("\uFEFF", "");
        st = get(r, PHONE_B, pin, "/stat", HOST, "Cookie: t=" + tokOld);
        ok(st.code == 401, "прежний пропуск через трубу → " + st.code + " (ждали 401)");
        st = get(r, PHONE_B, pin, "/stat", HOST, "Cookie: t=" + tok);
        ok(st.code == 401, "новый пропуск требует повторного входа с ключом");
        ok(get(r, PHONE_B, pin, "/?pin=" + freshCode, HOST).code == 302, "повторный вход с новым кодом");
        st = get(r, PHONE_B, pin, "/stat", HOST, "Cookie: t=" + tok);
        ok(st.code == 200, "новый пропуск через трубу → " + st.code);

        System.out.println("== подменённый ключ ПК — «телефон» со старым отпечатком отказывает");
        pc.destroy();
        pc.waitFor();
        waitFor(() -> !portUp(port), 5000);
        Path pfx = txt.resolve("vps").resolve("pc.pfx");
        boolean had = Files.exists(pfx);
        ok(had, "ключ ПК лежит в txt\\vps\\pc.pfx");
        if (had) Files.move(pfx, pfx.resolveSibling("pc.pfx.old"), StandardCopyOption.REPLACE_EXISTING);
        long m5 = size(jr);
        int c2 = r.ctrlN.get();
        Process pc2 = launch(exe, dir, port);
        pcProc = pc2;
        try {
            ok(waitFor(() -> portUp(port), 20000) && waitFor(() -> r.ctrlN.get() > c2 && r.spares.size() > 0, 20000), "копия снова поднялась, труба тоже");
            String pin2 = pcPin(jr, m5, 5000);
            ok(pin2 != null && !pin2.equals(pin), "новый ключ — новый отпечаток: " + pin2);
            String j5 = journal(jr, m5);
            ok(j5.contains("ключ этого компьютера создан"), "журнал: «ключ этого компьютера создан»\n" + lines(j5, "ключ"));
            Phone old = phone(r, PHONE_B, pin);
            ok(old.s == null && old.err.contains("ключ компьютера не совпал"), "со старым отпечатком: " + (old.s == null ? "отказ — " + old.err : "соединился!"));
            close(old.s);
            ok(get(r, PHONE_B, pin2, "/?pin=" + freshCode, HOST).code == 302, "новая пара ключей после смены отпечатка ПК");
            st = get(r, PHONE_B, pin2, "/stat", HOST, "Cookie: t=" + tok);
            ok(st.code == 200, "с новым отпечатком /stat → " + st.code);
        } finally {
            pc2.destroy();
            pc2.waitFor();
        }
    }
}
