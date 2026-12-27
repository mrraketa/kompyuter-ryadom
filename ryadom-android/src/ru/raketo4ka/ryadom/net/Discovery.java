package ru.raketo4ka.ryadom.net;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Поиск компьютеров в домашней сети: раз в 2 с шлём широковещательно на порт
 * 8788 текст «RYADOM?», программа отвечает с того же IP строкой JSON
 * {"name":"…","port":8787,"home":"https://…","ver":1}. Новая программа на
 * компьютере отвечает и на «RYADOM? n=… k=…» — тем же JSON с подписью числа n
 * нашим пропуском (docs/poisk.md). Шлём оба: прежняя второго запроса не знает.
 */
public final class Discovery {
    public static final int PORT = 8788;
    static final byte[] ASK = "RYADOM?".getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RND = new SecureRandom();

    public static final class Found {
        public final String ip;
        public final String name;
        public final int port;
        public final String home;
        public final int ver;
        public final long at;
        /** Ответ новой программы на компьютере: в нём есть подпись (пусть и не нашим пропуском). */
        public boolean sig;
        /**
         * Пропуска, которыми подпись сошлась: этот компьютер их знает — он и есть
         * тот сохранённый (docs/poisk.md). sigAt — когда сошлась последний раз.
         */
        public List<String> signed = new ArrayList<>();
        public long sigAt;

        Found(String ip, String name, int port, String home, int ver) {
            this.ip = ip;
            this.name = name;
            this.port = port;
            this.home = home;
            this.ver = ver;
            this.at = Net.now();
        }

        /** Адрес в домашней сети: «http://192.168.1.5:8787». */
        public String lan() { return "http://" + ip + ":" + port; }
    }

    public interface Listener { void onFound(Found f); }

    private final Listener listener;
    private final int port;
    private volatile boolean stopped;
    private DatagramSocket sock;
    // Второй сокет — привязанный к Wi-Fi, когда она не сеть по умолчанию (Т-2): «Wi-Fi
    // без интернета» Android обходит, и широковещание ушло бы в мобильную сеть.
    // Первый остаётся как был: точка доступа самого телефона и прочие сети — через него.
    private DatagramSocket wsock;
    private Object wnet;
    private Thread rx, tx;
    // Число в запросе меняется каждый круг; годится текущее и прошлое — ответ
    // мог прийти уже после смены. Старую подпись не повторить: числа другие.
    private volatile String nonce = "", prevNonce = "";

    /**
     * Пропуска сохранённых компьютеров, свежие первыми: их номера уходят в запрос,
     * а подпись в ответе сверяется с ними. null — подпись не проверяем.
     */
    public volatile Supplier<List<String>> tokens;
    /** Только extra, без широковещания (проверка: в сеть не кричим). */
    public volatile boolean onlyExtra;

    public Discovery(Listener l) { this(l, PORT); }

    public Discovery(Listener l, int port) {
        this.listener = l;
        this.port = port;
    }

    /** Дополнительные адреса, куда тоже спрашивать (для проверки: копия слушает только 127.0.0.1). */
    public final List<InetAddress> extra = new java.util.concurrent.CopyOnWriteArrayList<>();

    public synchronized void start() throws IOException {
        if (sock != null) return;
        stopped = false;
        sock = new DatagramSocket();
        sock.setBroadcast(true);
        sock.setSoTimeout(1000);
        final DatagramSocket s = sock;
        rx = new Thread(() -> receive(s), "ryadom-find-rx");
        rx.setDaemon(true);
        rx.start();
        tx = new Thread(() -> ask(s), "ryadom-find-tx");
        tx.setDaemon(true);
        tx.start();
    }

    public synchronized void stop() {
        stopped = true;
        if (sock != null) sock.close();
        sock = null;
        if (wsock != null) wsock.close();
        wsock = null;
        wnet = null;
        if (tx != null) tx.interrupt();
    }

    /** Куда кричать: общий широковещательный адрес и адрес каждой сети телефона. */
    static List<InetAddress> targets() {
        Set<InetAddress> r = new LinkedHashSet<>();
        try { r.add(InetAddress.getByName("255.255.255.255")); } catch (IOException ignored) { }
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                try {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                } catch (IOException e) {
                    continue;
                }
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress b = ia.getBroadcast();
                    if (b != null) r.add(b);
                }
            }
        } catch (IOException | RuntimeException ignored) { }
        return new ArrayList<>(r);
    }

    private void ask(DatagramSocket s) {
        while (!stopped) {
            List<InetAddress> all = onlyExtra ? new ArrayList<>() : targets();
            all.addAll(extra);
            prevNonce = nonce;
            nonce = hex(16);
            byte[] ext = query(nonce, tokensNow()).getBytes(StandardCharsets.US_ASCII);
            DatagramSocket w = wifiSock();
            for (InetAddress a : all) {
                send(s, ext, a);
                send(s, ASK, a);
                if (w != null) {
                    send(w, ext, a);
                    send(w, ASK, a);
                }
            }
            try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
        }
    }

    private void send(DatagramSocket s, byte[] b, InetAddress a) {
        try { s.send(new DatagramPacket(b, b.length, a, port)); }
        catch (IOException | RuntimeException ignored) { }
    }

    /**
     * Сокет через Wi-Fi, если Wi-Fi есть и она не сеть по умолчанию; иначе null.
     * Сеть сменилась — прежний закрываем (его поток приёма выйдет сам) и заводим новый.
     */
    private DatagramSocket wifiSock() {
        Net.Lan l = Net.lan;
        Object n = null;
        if (l != null) {
            try { n = l.wifi(null); } catch (RuntimeException ignored) { }
        }
        synchronized (this) {
            if (stopped) return null;
            if (n == null ? wnet == null : n.equals(wnet)) return wsock;
            if (wsock != null) wsock.close();
            wsock = null;
            wnet = n;
            if (n == null) return null;
            DatagramSocket d = null;
            try {
                d = new DatagramSocket();
                l.bind(n, d);
                d.setBroadcast(true);
                d.setSoTimeout(1000);
            } catch (IOException | RuntimeException e) {
                // Не привязать (VPN без обхода) — ищем как раньше, одним сокетом.
                if (d != null) d.close();
                return null;
            }
            wsock = d;
            final DatagramSocket fd = d;
            Thread t = new Thread(() -> receive(fd), "ryadom-find-wifi");
            t.setDaemon(true);
            t.start();
            return d;
        }
    }

    private void receive(DatagramSocket s) {
        byte[] buf = new byte[2048];
        while (!stopped) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try { s.receive(p); }
            catch (SocketTimeoutException e) { continue; }
            catch (IOException e) { if (stopped || s.isClosed()) return; continue; }
            Found f = parse(p.getAddress().getHostAddress(),
                    new String(p.getData(), p.getOffset(), p.getLength(), StandardCharsets.UTF_8),
                    tokensNow(), nonce, prevNonce);
            if (f != null) listener.onFound(f);
        }
    }

    /** Проверка одного сохранённого ПК. Подпись должна быть свежей и относиться
     * именно к ожидаемым IP, порту и пропуску. Ни имя, ни HTTP 200 не подходят. */
    static Found confirmed(Url u, String token, String n, String json) {
        if (u.tls || !u.key.isEmpty() || !u.privateV4() || token.isEmpty() || n.isEmpty()) return null;
        Found f = parse(u.host, json, Collections.singletonList(token), n, null);
        return f != null && f.port == u.port && f.signed.contains(token) ? f : null;
    }

    public static Found direct(Url u, String token) {
        return direct(u, token, true);
    }

    /** При наличии рабочего запасного пути проверяем именно доступность TCP. */
    public static Found direct(Url u, String token, boolean allowUdp) {
        if (u.tls || !u.key.isEmpty() || !u.privateV4() || token.isEmpty()) return null;
        String n = hex(16);
        try {
            // С ПК 41 работает и при закрытом UDP. Никогда не передаём Cookie.
            Http.Resp r = Http.get(u, "/auth?lan=" + n + "&k=" + tokId(token), null, allowUdp ? 1800 : 850, null, null, 2048);
            if (r.code == 200) {
                Found f = confirmed(u, token, n, r.text());
                if (f != null) return f;
            }
        } catch (IOException | RuntimeException ignored) { }
        // Прежние ПК умеют подписывать только ответы UDP. Роутер может глушить
        // широковещательный поиск, но пропускать запрос по конкретному адресу.
        if (!allowUdp) return null;
        try (DatagramSocket d = new DatagramSocket()) {
            InetAddress ip = InetAddress.getByName(u.host);
            Net.Lan l = Net.lan;
            Object wifi = l == null ? null : l.wifi(ip);
            if (wifi != null) l.bind(wifi, d);
            d.connect(ip, PORT);
            d.setSoTimeout(800);
            n = hex(16);
            byte[] q = query(n, Collections.singletonList(token)).getBytes(StandardCharsets.US_ASCII);
            d.send(new DatagramPacket(q, q.length, ip, PORT));
            DatagramPacket p = new DatagramPacket(new byte[2048], 2048);
            d.receive(p);
            if (ip.equals(p.getAddress()) && p.getPort() == PORT)
                return confirmed(u, token, n, new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException ignored) { }
        return null;
    }

    private List<String> tokensNow() {
        Supplier<List<String>> t = tokens;
        if (t == null) return null;
        try { return t.get(); } catch (RuntimeException e) { return null; }
    }

    /** «RYADOM? n=<число> k=<номер>,<номер>» — номера не больше чем восьми пропусков. */
    public static String query(String n, List<String> tokens) {
        StringBuilder sb = new StringBuilder("RYADOM? n=").append(n);
        int cnt = 0;
        if (tokens != null) for (String t : tokens) {
            if (t == null || t.isEmpty()) continue;
            sb.append(cnt == 0 ? " k=" : ",").append(tokId(t));
            if (++cnt >= 8) break;
        }
        return sb.toString();
    }

    public static Found parse(String ip, String text) { return parse(ip, text, null, null, null); }

    /**
     * Разбор ответа. Не JSON или без порта — не наш. Подпись сверяем с адресом,
     * С КОТОРОГО пришёл ответ, а не с полем ip в нём: чужое устройство, переславшее
     * подпись настоящего компьютера, отвечает со своего адреса, и она не сойдётся.
     */
    public static Found parse(String ip, String text, List<String> tokens, String n1, String n2) {
        try {
            Map<String, Object> m = Json.obj(text.trim());
            int port = (int) Json.num(m, "port", 0);
            if (port <= 0 || port > 65535) return null;
            String name = Json.str(m, "name", "").trim();
            if (name.isEmpty()) name = ip;
            String home = Json.str(m, "home", "").trim();
            if (!home.startsWith("https://")) home = "";
            Found f = new Found(ip, name, port, home, (int) Json.num(m, "ver", 0));
            Object so = m.get("sig");
            if (so instanceof Map) {
                f.sig = true;
                @SuppressWarnings("unchecked") Map<String, Object> sig = (Map<String, Object>) so;
                if (tokens != null) for (String t : tokens) {
                    if (t == null || t.isEmpty()) continue;
                    String got = Json.str(sig, tokId(t), "");
                    if (got.length() != 64) continue;
                    for (String n : new String[] { n1, n2 }) {
                        if (n == null || n.isEmpty()) continue;
                        if (same(got, hmac(t, "ryadom-poisk\n" + n + "\n" + ip + ":" + port))) {
                            if (!f.signed.contains(t)) f.signed.add(t);
                            f.sigAt = f.at;
                        }
                    }
                }
            }
            return f;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Номер пропуска в запросе: 16 знаков HMAC(пропуск, "ryadom-id"). Сам пропуск
     * по нему не узнать, а компьютеру он говорит, каким пропуском подписывать.
     */
    public static String tokId(String token) { return hmac(token, "ryadom-id").substring(0, 16); }

    /** HMAC-SHA256, ключ и сообщение — UTF-8, ответ — 64 строчных hex. */
    public static String hmac(String key, String msg) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return hexOf(m.doFinal(msg.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Случайное число: bytes байт строчным hex. */
    public static String hex(int bytes) {
        byte[] b = new byte[bytes];
        RND.nextBytes(b);
        return hexOf(b);
    }

    static String hexOf(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return sb.toString();
    }

    /** Сравнение за постоянное время. */
    public static boolean same(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int d = 0;
        for (int i = 0; i < a.length(); i++) d |= a.charAt(i) ^ b.charAt(i);
        return d == 0;
    }
}
