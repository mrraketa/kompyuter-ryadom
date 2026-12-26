package ru.raketo4ka.ryadom.net;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;

/** Открытие соединения: обычного в домашней сети и шифрованного для постоянного адреса. */
public final class Net {
    private Net() { }

    /**
     * Монотонные часы в мс — для сроков живости, пауз и «сколько прошло» (Т-8).
     * System.currentTimeMillis прыгает, когда телефон сверяет время с сетью: шаг
     * вперёд рвал все каналы разом, назад — откладывал переподключение. nanoTime,
     * а не SystemClock: пакет net проверяется и на настольной Java (KlientCheck).
     */
    public static long now() { return System.nanoTime() / 1_000_000L; }

    /**
     * Проверка имени в сертификате. На настольной Java её делает сам сокет
     * (endpoint identification), на Android сюда ставят системную проверку
     * HttpsURLConnection — голый SSLSocket там имя не сверяет.
     */
    public static volatile HostnameVerifier verifier;

    /**
     * Соединение на петлю телефона (127.*) по http — это кабель (adb reverse). Там
     * может слушать и чужое приложение, занявшее порт, пока проброса нет, — поэтому
     * перед каждым таким соединением приложение спрашивает у компьютера метку
     * кабеля (Kabel, docs/poisk.md). Не подтвердилась — соединения нет, и пропуск
     * туда не уходит. null — не проверять (настольная проверка NetCheck).
     */
    public static volatile Predicate<Url> loopGuard;
    // Сам вопрос о метке идёт на ту же петлю — его охрана не проверяет.
    static final ThreadLocal<Boolean> bare = new ThreadLocal<>();

    /**
     * Сеть Wi-Fi для адресов домашней сети (Т-2). Когда у Wi-Fi нет интернета, Android
     * делает сетью по умолчанию мобильную, и соединение на 192.168.x уходит туда — ПК
     * в метре от телефона не виден, пока не выключишь мобильные данные. Приложение
     * ставит сюда привязку к Wi-Fi (WifiNet); null — не привязывать (настольная проверка).
     */
    public interface Lan {
        /**
         * Сеть Wi-Fi, если она есть и НЕ сеть по умолчанию (иначе null): для адреса a —
         * только та, в чьей подсети он лежит; a == null — любая (для поиска).
         */
        Object wifi(InetAddress a);

        void bind(Object net, Socket s) throws IOException;

        void bind(Object net, DatagramSocket s) throws IOException;
    }

    public static volatile Lan lan;

    public static boolean loop(Url u) {
        return !u.tls && (u.host.startsWith("127.") || u.host.equals("localhost") || u.host.equals("::1"));
    }

    // Подключение может ещё висеть в TCP/TLS/Upgrade, когда Ws пока нет.
    // Закрываем именно сокет старой попытки, никогда не сокет следующей сети.
    static final class Dial {
        private Socket raw;
        private boolean cancelled;

        synchronized void track(Socket s) throws IOException {
            if (cancelled) throw new IOException("прошлая сеть");
            raw = s;
        }

        void cancel() {
            Socket s;
            synchronized (this) { cancelled = true; s = raw; }
            if (s != null) try { s.close(); } catch (IOException | RuntimeException ignored) { }
        }
    }

    public static Socket open(Url u, int timeoutMs) throws IOException {
        return open(u, timeoutMs, null);
    }

    static Socket open(Url u, int timeoutMs, Dial dial) throws IOException {
        // Url можно создать и без parse. Адрес с ключом никогда не открываем как обычный.
        if (!u.key.isEmpty() && (!u.tls || !u.key.equals(KeyPin.norm(u.key))))
            throw new IOException("Неверный адрес с ключом компьютера");
        Predicate<Url> g = loopGuard;
        if (g != null && loop(u) && bare.get() == null && !g.test(u))
            throw new IOException("кабель не подтвердился");
        // Все адреса имени, сначала IPv4, каждому свой срок (Т-1): в мобильной сети
        // с IPv6 первой идёт запись AAAA, а IPv6 бывает объявлен, но не пропущен, —
        // и ПК слушает только IPv4. Так же делает программа для ноутбука.
        IOException last = null;
        for (InetAddress a : v4First(resolve(u.host, Math.min(timeoutMs, DNS_MS)))) {
            Socket s = new Socket();
            try {
                if (dial != null) dial.track(s);
                // Привязка к Wi-Fi (Т-2) — для каждого адреса своя.
                bindLan(s, u, a);
                s.connect(new InetSocketAddress(a, u.port), timeoutMs);
            } catch (IOException | RuntimeException e) {
                try { s.close(); } catch (IOException ignored) { }
                last = e instanceof IOException ? (IOException) e : new IOException(String.valueOf(e.getMessage()), e);
                continue;
            }
            // Компьютер по этому адресу ответил. Ошибка дальше (рукопожатие, сертификат) —
            // уже его ответ: другой адрес того же имени не поможет.
            return finish(s, u, timeoutMs);
        }
        throw last != null ? last : new IOException("адрес не найден");
    }

    /** Срок на поиск адреса имени (DNS) — свой, срок соединения его не покрывает (Т-10). */
    static final int DNS_MS = 4000;
    // Последний ответ DNS по имени — запасной, если DNS не ответил в срок или ошибся.
    private static final Map<String, InetAddress[]> dnsOk = new ConcurrentHashMap<>();
    // Идущий поиск по имени: следующая попытка ждёт его же, а не ставит в очередь ещё один.
    private static final Map<String, FutureTask<InetAddress[]>> dnsBusy = new HashMap<>();

    /**
     * Адреса имени со сроком (Т-10). InetAddress.getAllByName сам срока не знает: при
     * плохой связи переподключение висело в нём дольше срока соединения, а переход на
     * другой адрес запаздывал. Ищем в отдельном потоке и ждём не дольше ms; не дождались
     * или DNS ошибся — берём прошлый ответ по этому имени, если он был. IP-адрес DNS не нужен.
     */
    public static InetAddress[] resolve(String host, int ms) throws IOException {
        if (Url.isIpLiteral(host)) return InetAddress.getAllByName(host);
        FutureTask<InetAddress[]> t;
        synchronized (dnsBusy) {
            t = dnsBusy.get(host);
            if (t == null || t.isDone()) {
                t = new FutureTask<>(() -> InetAddress.getAllByName(host));
                dnsBusy.put(host, t);
                Thread th = new Thread(t, "ryadom-dns");
                th.setDaemon(true);
                th.start();
            }
        }
        IOException err;
        try {
            InetAddress[] r = t.get(ms, TimeUnit.MILLISECONDS);
            dnsOk.put(host, r);
            return r;
        } catch (TimeoutException e) {
            err = new IOException("DNS не ответил за " + (ms >= 1000 ? ms / 1000 + " с" : ms + " мс") + " — адрес не найден");
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            err = c instanceof IOException ? (IOException) c : new IOException(String.valueOf(c), c);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("поиск адреса прерван");
        }
        InetAddress[] old = dnsOk.get(host);
        if (old == null) throw err;
        Zhurnal.often("dns " + host, "сеть: имя " + host + " — DNS: " + err.getMessage() + "; беру прошлый адрес");
        return old;
    }

    /** Адреса в порядке попытки: сначала IPv4, потом остальные, внутри — как отдал DNS. */
    public static List<InetAddress> v4First(InetAddress[] all) {
        List<InetAddress> r = new ArrayList<>();
        for (InetAddress a : all) if (a instanceof Inet4Address) r.add(a);
        for (InetAddress a : all) if (!(a instanceof Inet4Address)) r.add(a);
        return r;
    }

    /** Соединение установлено — настроить, для https пройти рукопожатие. */
    private static Socket finish(Socket s, Url u, int timeoutMs) throws IOException {
        try {
            s.setTcpNoDelay(true);
            s.setSoTimeout(timeoutMs);
            if (!u.tls) return s;
            if (!u.key.isEmpty()) return pinned(s, u, timeoutMs);
            SSLSocketFactory f = (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket ss = (SSLSocket) f.createSocket(s, u.host, u.port, true);
            SSLParameters p = ss.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS");
            if (!Url.isIpLiteral(u.host)) {
                try { p.setServerNames(Collections.singletonList(new SNIHostName(u.host))); }
                catch (IllegalArgumentException ignored) { }
            }
            ss.setSSLParameters(p);
            ss.setSoTimeout(timeoutMs);
            ss.startHandshake();
            HostnameVerifier v = verifier;
            if (v != null && !v.verify(u.host, ss.getSession())) {
                ss.close();
                throw new IOException("сертификат выдан другому адресу");
            }
            return ss;
        } catch (IOException | RuntimeException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    // Хранилище ключей может задержаться и после отмены. Ограничиваем число потоков,
    // оставляя место для одновременного открытия каналов и коротких запросов.
    private static final ThreadPoolExecutor pinnedWorkers = new ThreadPoolExecutor(
            8, 8, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
                Thread thread = new Thread(task, "ryadom-vps");
                thread.setDaemon(true);
                return thread;
            });
    static { pinnedWorkers.allowCoreThreadTimeOut(true); }

    static int timeLeft(long deadline) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Проверка приложения прервана");
        long ms = deadline - now();
        if (ms <= 0) throw new SocketTimeoutException("Время проверки приложения истекло");
        return (int) ms;
    }

    /**
     * Адрес своего сервера с отпечатком ключа ПК (#k= из QR, vps/PROTOKOL.md): TLS, в котором
     * верим только ключу с этим отпечатком (KeyPin). Имя не сверяем — адрес трубы это IP, а ПК
     * доказывает себя ключом; цепочку и центр сертификации — тоже: сервер мог бы выпустить
     * себе «настоящий» сертификат на свой IP. Это единственный путь https с отпечатком: через
     * Net.open идут и HTTP (Http, Api), и все каналы WebSocket (Ws: /ws, /wsv, /wsa, микрофон).
     * Ключ не тот — рукопожатие рвётся до первого байта запроса (пропуска и кода там ещё нет),
     * строка в журнал и KeyMismatchException с текстом для человека.
     */
    private static Socket pinned(Socket s, Url u, int timeoutMs) throws IOException {
        long deadline = now() + timeoutMs;
        KeyPin pin = new KeyPin(u.key);
        SSLSocket ss;
        try {
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(null, new TrustManager[] { pin }, null);
            ss = (SSLSocket) c.getSocketFactory().createSocket(s, u.host, u.port, true);
        } catch (GeneralSecurityException e) {
            throw new IOException("защищённое соединение не готовится: " + e.getMessage(), e);
        }
        // SO_TIMEOUT не ограничивает запись, работу хранилища и сборку TLS-записи по частям.
        // На весь обмен даём один срок. Только этот поток может передать сокет дальше в HTTP.
        final java.util.concurrent.atomic.AtomicBoolean verified = new java.util.concurrent.atomic.AtomicBoolean();
        FutureTask<Void> check = new FutureTask<>(() -> {
            verifyServer(ss, u, pin, deadline);
            verified.set(true);
            VpsProof.send(ss, u.key, deadline);
            return null;
        });
        boolean ready = false;
        try {
            pinnedWorkers.execute(check);
            check.get(timeLeft(deadline), TimeUnit.MILLISECONDS);
            timeLeft(deadline);
            ss.setSoTimeout(timeoutMs);
            ready = true;
            return ss;
        } catch (TimeoutException | SocketTimeoutException e) {
            throw relayTimeout(verified.get());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Проверка приложения прервана");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof SocketTimeoutException) throw relayTimeout(verified.get());
            if (e.getCause() instanceof IOException) throw (IOException) e.getCause();
            throw new IOException("Не удалось проверить соединение с компьютером");
        } finally {
            if (!ready) {
                check.cancel(true);
                pinnedWorkers.remove(check);
                // Сначала оборвать TCP, в том числе если поток ещё ждёт данные внутри TLS.
                try { s.close(); } catch (IOException | RuntimeException ignored) { }
                try { ss.close(); } catch (IOException | RuntimeException ignored) { }
            }
        }
    }

    static SocketTimeoutException relayTimeout(boolean verified) {
        return new SocketTimeoutException(verified
                ? "Ключ ПК проверен, но проверка приложения не завершилась"
                : "Соединение с портом VPS есть, защищённый ответ ПК не получен");
    }

    private static void verifyServer(SSLSocket ss, Url u, KeyPin pin, long deadline) throws IOException {
        if (!Url.isIpLiteral(u.host)) {
            SSLParameters p = ss.getSSLParameters();
            try { p.setServerNames(Collections.singletonList(new SNIHostName(u.host))); }
            catch (IllegalArgumentException ignored) { }
            ss.setSSLParameters(p);
        }
        ss.setSoTimeout(timeLeft(deadline));
        try {
            ss.startHandshake();
        } catch (IOException e) {
            String got = pin.got;
            if (got == null || KeyPin.same(got, u.key)) throw e;
            Zhurnal.often("ключ " + u.address(), "сеть: " + u.address() + " — ключ компьютера не совпал, соединение закрыто в рукопожатии,"
                    + " запрос и пропуск не отправлены. Не тот компьютер или его переустановили — нужен новый QR");
            KeyMismatchException k = new KeyMismatchException(got);
            k.initCause(e);
            throw k;
        }
        // Проверка ключа идёт в самом рукопожатии; дошли сюда — ключ тот. Ещё раз — на случай
        // чужой реализации TLS, что зовёт проверку иначе: без неё соединения нет.
        if (!KeyPin.same(pin.got, u.key)) throw new KeyMismatchException(pin.got);
    }

    /**
     * Для локального адреса ищем Wi-Fi с подходящей подсетью. Для учебного
     * HTTPS меняется только маршрут сокета, проверку ключа выполняет finish.
     * Привязать не вышло (например, VPN без обхода) — соединяемся как раньше.
     */
    static boolean bindLan(Socket s, Url u, InetAddress a) {
        Lan l = lan;
        if (l == null || !lanCandidate(u) || a == null) return false;
        try {
            Object n = l.wifi(a);
            if (n == null) return false;
            l.bind(n, s);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Обычный локальный адрес или QR с ключом и частным IPv4. */
    public static boolean lanCandidate(Url u) {
        return u.tls ? u.localRelay() : !loop(u) && Url.isIpLiteral(u.host);
    }

    /** Лежит ли адрес a в подсети base/prefix (того же семейства). */
    public static boolean inSubnet(InetAddress a, InetAddress base, int prefix) {
        if (a == null || base == null) return false;
        byte[] x = a.getAddress(), y = base.getAddress();
        if (x.length != y.length || prefix <= 0 || prefix > x.length * 8) return false;
        for (int i = 0; i < prefix; i++) {
            int m = 0x80 >> (i & 7);
            if ((x[i >> 3] & m) != (y[i >> 3] & m)) return false;
        }
        return true;
    }
}
