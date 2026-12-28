package ru.raketo4ka.ryadom.net;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Random;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Клиент WebSocket (RFC 6455) без библиотек. Сервер программы самодельный:
 * требует только Sec-WebSocket-Key, отвечает 101 с Sec-WebSocket-Accept,
 * сам шлёт кадры без маски и не фрагментирует, а от клиента ждёт маску и
 * сообщения не длиннее 16 КБ. На ping отвечает pong, на канале ввода сам
 * пингует раз в секунду — отвечаем тем же содержимым.
 */
public final class Ws implements Closeable {
    public static final int TEXT = 1, BINARY = 2, CLOSE = 8, PING = 9, PONG = 10;
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int MAX_MSG = 32 << 20;
    private static final Random RND = new SecureRandom();

    public static final class Msg {
        public final boolean text;
        public final byte[] data;
        public final int length;

        Msg(boolean text, byte[] data) { this(text, data, data.length); }

        private Msg(boolean text, byte[] data, int length) {
            this.text = text;
            this.data = data;
            this.length = length;
        }

        public String str() { return new String(data, 0, length, StandardCharsets.UTF_8); }
    }

    private final Socket sock;
    private final InputStream in;
    private final OutputStream out;
    // Замок записи — ReentrantLock, а не synchronized: ping берёт его только если свободен (Т-9).
    private final ReentrantLock wlk = new ReentrantLock();
    private final byte[] maskKey = new byte[4];
    private volatile boolean closed;

    // Только синхронный видеоприёмник, до следующего read() этого соединения.
    // Редкие крупные кадры не увеличивают постоянный расход памяти.
    private static final int MAX_REUSE = 512 * 1024;
    private byte[] videoBuffer;
    void borrowVideoFrames() { videoBuffer = new byte[0]; }
    /** Когда пришёл последний pong (или любое сообщение) — по нему видно, жив ли канал. */
    public volatile long lastHeard = Net.now();
    public volatile long bytesIn;

    private Ws(Socket s, InputStream in, OutputStream out) {
        this.sock = s;
        this.in = in;
        this.out = out;
    }

    /**
     * Открыть канал. 401 от сервера — это AuthException: пропуск (cookie)
     * устарел или его нет, нужен код доступа. 403 — не про пропуск (Т-24): программа
     * на ПК (2–5) отвечает им только чужой странице (Origin) и неверному ключу кабеля,
     * а чаще — роутер или прокси по дороге. Пропуск не трогаем, канал пробует снова.
     */
    public static Ws open(Url u, String path, String token, int timeoutMs) throws IOException {
        return open(u, path, token, timeoutMs, null);
    }

    static Ws open(Url u, String path, String token, int timeoutMs, Net.Dial dial) throws IOException {
        Socket s = Net.open(u, timeoutMs, dial);
        try {
            byte[] kb = new byte[16];
            RND.nextBytes(kb);
            String key = Base64.getEncoder().encodeToString(kb);
            StringBuilder rq = new StringBuilder();
            rq.append("GET ").append(path).append(" HTTP/1.1\r\n");
            rq.append("Host: ").append(u.hostHeader()).append("\r\n");
            rq.append("Upgrade: websocket\r\n");
            rq.append("Connection: Upgrade\r\n");
            rq.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
            rq.append("Sec-WebSocket-Version: 13\r\n");
            rq.append("User-Agent: Ryadom/1\r\n");
            if (token != null && !token.isEmpty()) rq.append("Cookie: t=").append(token).append("\r\n");
            rq.append("\r\n");
            OutputStream os = new BufferedOutputStream(s.getOutputStream(), 32768);
            os.write(rq.toString().getBytes(StandardCharsets.UTF_8));
            os.flush();
            InputStream is = new BufferedInputStream(s.getInputStream(), 1 << 16);
            Http.Resp r = new Http.Resp();
            Http.readHead(is, r);
            if (r.code == 401) throw new AuthException("нужен код доступа", false);
            if (r.code == 403) throw new IOException(Api.FORBIDDEN);
            if (r.code != 101) throw new IOException("компьютер ответил " + r.code);
            String acc = r.header("sec-websocket-accept");
            if (acc == null || !acc.equals(accept(key))) throw new IOException("неверный ответ на рукопожатие");
            Ws w = new Ws(s, is, os);
            return w;
        } catch (IOException | RuntimeException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    static String accept(String key) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-1");
            byte[] h = sha.digest((key + GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    Socket transport() { return sock; }
    public void setReadTimeout(int ms) throws IOException { sock.setSoTimeout(ms); }

    public boolean isClosed() { return closed; }

    public void sendText(String s) throws IOException { send(TEXT, s.getBytes(StandardCharsets.UTF_8)); }

    public void sendBinary(byte[] b) throws IOException { send(BINARY, b); }

    /**
     * ping, если запись свободна; false — занята, этот круг пропускаем (Т-9). Таймер
     * живости у сеанса один на все каналы: голос на забитом мобильном канале держал
     * запись, ping ждал её без срока, и вставала проверка живости всех каналов. Живость
     * судим по тому, что приходит (lastHeard), — пропущенный ping её не обманет.
     */
    public boolean ping() throws IOException {
        if (!wlk.tryLock()) return false;
        try {
            send(PING, new byte[0]);
            return true;
        } finally {
            wlk.unlock();
        }
    }

    /** Кадр от клиента обязан быть под маской — это требование протокола. */
    public void send(int op, byte[] p) throws IOException {
        if (closed) throw new IOException("канал закрыт");
        int n = p.length;
        byte[] f;
        int o;
        if (n < 126) {
            f = new byte[6 + n];
            f[1] = (byte) (0x80 | n);
            o = 2;
        } else if (n < 65536) {
            f = new byte[8 + n];
            f[1] = (byte) (0x80 | 126);
            f[2] = (byte) (n >> 8);
            f[3] = (byte) n;
            o = 4;
        } else {
            f = new byte[14 + n];
            f[1] = (byte) (0x80 | 127);
            for (int i = 0; i < 8; i++) f[9 - i] = (byte) ((long) n >> (8 * i));
            o = 10;
        }
        f[0] = (byte) (0x80 | op);
        wlk.lock();
        try {
            RND.nextBytes(maskKey);
            System.arraycopy(maskKey, 0, f, o, 4);
            o += 4;
            for (int i = 0; i < n; i++) f[o + i] = (byte) (p[i] ^ maskKey[i & 3]);
            try {
                out.write(f);
                out.flush();
            } catch (IOException e) {
                close();
                throw e;
            }
        } finally {
            wlk.unlock();
        }
    }

    /**
     * Следующее сообщение с данными. Служебные кадры разбираются здесь же:
     * на ping отвечаем pong, pong отмечаем как признак жизни, close — конец.
     * Куски (continuation) склеиваются. Конец потока — EOFException.
     */
    public Msg read() throws IOException {
        ByteArrayOutputStream frag = null;
        boolean fragText = false;
        byte[] hd = new byte[8];
        while (true) {
            readFully(hd, 2);
            boolean fin = (hd[0] & 0x80) != 0;
            int op = hd[0] & 0x0F;
            boolean masked = (hd[1] & 0x80) != 0;
            long len = hd[1] & 0x7F;
            if (len == 126) {
                readFully(hd, 2);
                len = ((hd[0] & 0xFF) << 8) | (hd[1] & 0xFF);
            } else if (len == 127) {
                readFully(hd, 8);
                len = 0;
                for (int i = 0; i < 8; i++) len = (len << 8) | (hd[i] & 0xFF);
            }
            if (len < 0 || len > MAX_MSG) throw new IOException("слишком большое сообщение");
            byte[] mk = null;
            if (masked) {
                mk = new byte[4];
                readFully(mk, 4);
            }
            int size = (int) len;
            byte[] p;
            if (videoBuffer != null && op == BINARY && fin && mk == null
                    && size >= Frame.HEAD && size <= MAX_REUSE) {
                // Заголовок потока отличает видео от JPEG и уведомлений.
                readFully(hd, 1);
                int type = hd[0] & 255;
                if (type == Frame.H264 || type == Frame.AV1) {
                    if (videoBuffer.length < size) {
                        int capacity = Math.max(size, Math.max(16384, videoBuffer.length * 2));
                        videoBuffer = new byte[Math.min(MAX_REUSE, capacity)];
                    }
                    p = videoBuffer;
                } else p = new byte[size];
                p[0] = hd[0];
                readFully(p, 1, size);
            } else {
                p = new byte[size];
                readFully(p, size);
            }
            if (mk != null) for (int i = 0; i < p.length; i++) p[i] ^= mk[i & 3];
            bytesIn += 2 + len;
            lastHeard = Net.now();

            if (op == CLOSE) {
                try { send(CLOSE, new byte[0]); } catch (IOException ignored) { }
                close();
                throw new EOFException("компьютер закрыл канал");
            }
            if (op == PING) {
                send(PONG, p);
                continue;
            }
            if (op == PONG) continue;
            if (op == 0) {
                if (frag == null) throw new IOException("кусок без начала");
                frag.write(p, 0, p.length);
                if (frag.size() > MAX_MSG) throw new IOException("слишком большое сообщение");
                if (fin) {
                    Msg m = new Msg(fragText, frag.toByteArray());
                    frag = null;
                    return m;
                }
                continue;
            }
            if (op == TEXT || op == BINARY) {
                if (fin) return new Msg(op == TEXT, p, size);
                frag = new ByteArrayOutputStream(p.length * 2);
                frag.write(p, 0, p.length);
                fragText = op == TEXT;
                continue;
            }
            // Неизвестный код — пропускаем, как велит протокол для расширений.
        }
    }

    private void readFully(byte[] b, int n) throws IOException {
        readFully(b, 0, n);
    }

    private void readFully(byte[] b, int got, int n) throws IOException {
        while (got < n) {
            int k = in.read(b, got, n - got);
            if (k < 0) throw new EOFException("соединение закрылось");
            got += k;
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { sock.close(); }
        catch (IOException ignored) { }
        catch (RuntimeException e) {
            // Android: закрывать зовут из главного потока (сворачивание, новый ключевой
            // кадр), а шифрованный сокет при закрытии пишет в сеть прощальный close_notify —
            // это NetworkOnMainThreadException, и без этой ловушки приложение падало бы.
            // Сам сокет к этому моменту уже закрыт; на всякий случай добиваем в фоне.
            Thread t = new Thread(() -> {
                try { sock.close(); } catch (IOException | RuntimeException ignored) { }
            }, "ryadom-close");
            t.setDaemon(true);
            t.start();
        }
    }
}
