package ru.raketo4ka.ryadom.net;

import java.io.IOException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Микрофон телефона → компьютер: /wsm (docs/mikrofon.md, «Канал /wsm»).
 * Первым сообщением — заголовок [0xA7][2][частота u32 LE][1]: PCM s16le,
 * 16 кГц, моно. Дальше пакеты по 20 мс: [0xA8][время мс u32 LE][640 байт].
 * Текст «on»/«off» — кнопка нажата/отпущена; пока «off», пакеты не идут, а
 * канал живёт, чтобы следующее включение не ждало рукопожатия.
 * Компьютер отвечает текстом: «ok», «nocable» (нет VB-Cable), «taken»
 * (микрофон забрало другое устройство).
 *
 * Пишет в сеть отдельный поток, а не тот, кто позвал: on()/off() зовутся из
 * главного потока, а Android запрещает там сеть. Одна очередь на текст и звук —
 * чтобы «on» никогда не обгонял первые пакеты и «off» не уходил раньше хвоста.
 */
public final class MicLink extends Link {
    public interface Sink {
        void onOk();

        void onNoCable();

        void onTaken();
    }

    public static final int RATE = 16000;
    /** 20 мс моно s16 при 16 кГц: 320 отсчётов × 2 байта. */
    public static final int FRAME_BYTES = RATE / 50 * 2;
    static final int CODEC_PCM = 2;
    /**
     * 10 пакетов = 200 мс. Больше не копим: встала сеть — голос секундной
     * давности компьютеру не нужен (он сам держит только ~100 мс), лучше потерять.
     */
    static final int QUEUE = 10;

    private final Sink sink;
    private final LinkedBlockingQueue<Object> q = new LinkedBlockingQueue<>(QUEUE);
    private volatile boolean on;
    /** Канал, на который уже ушёл заголовок: до него пакеты слать нельзя. */
    private volatile Ws ready;
    private Thread writer;
    public volatile long packets, bytes, drops;
    /** Пришёл ли «ok» по нынешнему соединению — по нему видно, что компьютер знает /wsm. */
    public volatile boolean okSeen;

    public MicLink(Session s, Sink sink) {
        super(s, "mic");
        this.sink = sink;
    }

    @Override protected String path() { return "/wsm"; }

    /**
     * Старая программа на компьютере /wsm не знает и отвечает не 101. Это не
     * повод менять адрес всего сеанса — картинка и ввод по нему живут.
     */
    @Override protected boolean steersAddress() { return false; }

    public boolean isOn() { return on; }

    @Override public synchronized void start() {
        super.start();
        if (writer == null) {
            writer = new Thread(this::writeLoop, "ryadom-mic-send");
            writer.setDaemon(true);
            writer.start();
        }
    }

    @Override protected void onOpen(Ws w) throws IOException {
        // Всё, что накопилось без связи, — уже прошлое. Чистим ДО заголовка:
        // «off», поставленный в очередь после этой строки, не потеряется.
        q.clear();
        okSeen = false;
        w.sendBinary(header(RATE));
        // Переподключились посреди разговора — компьютер нас забыл, напоминаем.
        if (on) w.sendText("on");
        ready = w;
    }

    @Override protected void onClosed() {
        ready = null;
        q.clear();
    }

    @Override protected void onMessage(Ws w, Ws.Msg m) {
        if (!m.text) return;
        String s = m.str().trim();
        if ("ok".equals(s)) {
            okSeen = true;
            sink.onOk();
        } else if ("nocable".equals(s)) {
            on = false;
            sink.onNoCable();
        } else if ("taken".equals(s)) {
            on = false;
            sink.onTaken();
        }
    }

    /** Кнопка нажата. Канала ещё нет — «on» уйдёт сам сразу за заголовком. */
    public void on() {
        on = true;
        text("on");
    }

    public void off() {
        on = false;
        text("off");
    }

    /**
     * 20 мс звука из потока записи. Выключено — выбрасываем; очередь полна
     * (сеть встала) — тоже: старый голос хуже тишины.
     */
    public boolean send(byte[] pcm) {
        if (!on || ready == null) return false;
        if (!q.offer(packet(nowMs(), pcm, 0, pcm.length))) {
            drops++;
            return false;
        }
        return true;
    }

    /** Текст не теряем никогда: если места нет, выталкиваем самое старое (это звук). */
    private void text(String s) {
        while (!q.offer(s)) q.poll();
    }

    private void writeLoop() {
        while (!isStopped()) {
            Object o;
            try { o = q.poll(200, TimeUnit.MILLISECONDS); }
            catch (InterruptedException e) { return; }
            Ws w = ready;
            if (o == null || w == null) continue;
            try {
                if (o instanceof String) w.sendText((String) o);
                else {
                    byte[] b = (byte[]) o;
                    w.sendBinary(b);
                    packets++;
                    bytes += b.length;
                }
            } catch (IOException e) {
                w.close();
            }
        }
    }

    @Override public void stop() {
        super.stop();
        Thread t = writer;
        if (t != null) t.interrupt();
    }

    /** Часы для отметки пакета: монотонные, чтобы перевод времени не путал порядок. */
    static long nowMs() { return System.nanoTime() / 1_000_000L; }

    /** [0xA7][кодек][частота u32 LE][каналы] — 7 байт. */
    public static byte[] header(int rate) {
        byte[] b = new byte[7];
        b[0] = (byte) 0xA7;
        b[1] = CODEC_PCM;
        le32(b, 2, rate);
        b[6] = 1;
        return b;
    }

    /** [0xA8][время мс u32 LE][данные]. Время обрезается до 32 бит — компьютеру нужен только порядок. */
    public static byte[] packet(long tsMs, byte[] pcm, int off, int len) {
        byte[] b = new byte[5 + len];
        b[0] = (byte) 0xA8;
        le32(b, 1, tsMs);
        System.arraycopy(pcm, off, b, 5, len);
        return b;
    }

    private static void le32(byte[] b, int o, long v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >> 8);
        b[o + 2] = (byte) (v >> 16);
        b[o + 3] = (byte) (v >> 24);
    }
}
