package ru.raketo4ka.ryadom.net;

import java.io.IOException;

/**
 * Картинка: /wsv?v=h264 (или h264,av1, если телефон умеет AV1). Сервер держит в полёте не больше «окна» кадров
 * (2…12) и следующий шлёт только после нашего «a». Поэтому «a» уходит после
 * того, как кадр отдан декодеру: пока декодер не успевает, сервер сам ждёт,
 * и очередь нигде не копится. Первым приходит ключевой кадр с SPS/PPS.
 * Кадры H.264 (0xA2) и AV1 (0xA6) идут по одному каналу: кодек меняется посреди
 * соединения, когда приходит или уходит другой зритель без AV1, — всегда с ключевого.
 * Если кодер на компьютере не завёлся, по тому же каналу идут плитки jpeg (0xA1).
 */
public final class VideoLink extends Link {
    public interface Sink {
        /** Отдать кадр декодеру. Может подождать свободного места — это и есть наш тормоз. */
        void onFrame(Frame f);

        void onTiles(Frame.Tiles t);

        void onVideoOpen();

        /**
         * Звать ли AV1 при каждом открытии канала. Спрашиваем заново на каждое
         * переподключение: если декодер AV1 сломался, следующий заход — только H.264.
         */
        default boolean wantAv1() { return false; }
    }

    private final Sink sink;
    public volatile long frames, keys, acks, bytes;
    /** Самая долгая пауза между кадрами (мс) — для записи проверки, сбрасывает она же. */
    public volatile int gapMax;
    private long lastAt;
    public volatile long firstKeyAt, openAt;
    public volatile boolean firstWasKey;
    /** С каким адресом открыт текущий канал: просили ли AV1. */
    public volatile boolean askedAv1;
    private volatile boolean gotFirst;

    /**
     * Сторож картинки (П-9), как у ноутбука. Отправка кадров на ПК может умереть, а
     * канал — жить и отвечать на ping: картинка замерла навсегда, ввод работает,
     * плашки нет. Кадры H.264/AV1 идут и на неподвижном экране (ffmpeg повторяет
     * кадр с частотой съёмки), поэтому 20 с без кадров при живом канале — повод тихо
     * переоткрыть его. Плитки jpeg — другое дело: ПК (всех версий) шлёт их на
     * неподвижном экране «раз в 10 с» по счёту Sleep(2), а без таймера кодера Sleep(2)
     * длится ~15,6 мс — на деле плитка раз в ~78 с. Пока идут плитки, порог не меньше
     * двух минут, как у ноутбука 25. Кадры шли и встали — порог остаётся 20 с;
     * не пошли и после прошлого переоткрытия (картинке на ПК взяться неоткуда) — ждём
     * вдвое дольше, до двух минут, чтобы не перезапускать его кодер каждые 20 с.
     */
    static final int NO_FRAMES_MS = 20_000, NO_FRAMES_MAX = 120_000;
    private volatile long frameAt;
    private volatile int quietMs = NO_FRAMES_MS, openFrames;
    private volatile boolean hold;
    /** Последними приходили плитки 0xA1. Переживает переоткрытие; сбрасывает кадр кодера. */
    private volatile boolean tileMode;
    /** Сколько раз сторож переоткрыл канал — для записи проверки. */
    public volatile int starves;

    /**
     * Приложение не на экране (onPause): кадры могут законно не идти, сторож молчит.
     * Вернулись — отсчёт заново.
     */
    public void hold(boolean on) {
        if (!on) frameAt = Net.now();
        hold = on;
    }

    @Override protected String starved(long now) {
        if (hold) return null;
        long since = now - Math.max(frameAt, openedAt());
        if (since < (tileMode ? Math.max(quietMs, NO_FRAMES_MAX) : quietMs)) return null;
        starves++;
        quietMs = openFrames >= 30 ? NO_FRAMES_MS : Math.min(NO_FRAMES_MAX, quietMs * 2);
        Zhurnal.often("сторож", "СТОРОЖ: видеоканал переоткрыт — " + since / 1000 + " с без кадров при живом канале"
                + (tileMode ? " (плитки jpeg)" : "") + ", следующий срок " + quietMs / 1000 + " с");
        return "нет кадров " + since / 1000 + " с при живом канале";
    }

    public VideoLink(Session s, Sink sink) {
        super(s, "video");
        this.sink = sink;
    }

    @Override protected String path() {
        boolean av1 = sink.wantAv1();
        askedAv1 = av1;
        // t=1 — время кадра для плавного показа; прежний компьютер его не знает и не шлёт.
        return (av1 ? "/wsv?v=h264,av1&t=1" : "/wsv?v=h264&t=1")
                + (screenW > 0 ? "&sw=" + screenW + "&sh=" + screenH : "");
    }

    /** Экран телефона в точках — для «Отдельного экрана» на компьютере (виртуальный монитор его размера). */
    public static volatile int screenW, screenH;

    @Override protected void onOpen(Ws w) {
        openAt = Net.now();
        openFrames = 0;
        gotFirst = false;
        sink.onVideoOpen();
    }

    @Override protected void onMessage(Ws w, Ws.Msg m) throws IOException {
        if (m.text) return;
        // Любое двоичное сообщение — отправка картинки на ПК жива (сторож П-9).
        // Поток кодера пошёл по-настоящему — порог снова 20 с; по плиткам не
        // сбрасываем — их на неподвижном экране и так ждём до двух минут.
        frameAt = Net.now();
        byte[] b = m.data;
        bytes += b.length;
        int type = b.length > 0 ? b[0] & 0xFF : -1;
        if (type == Frame.H264 || type == Frame.AV1) {
            tileMode = false;
            if (++openFrames >= 30) quietMs = NO_FRAMES_MS;
        } else if (type == 0xA1) {
            tileMode = true;
            openFrames++;
        }
        if (type == Frame.H264 || type == Frame.AV1) {
            Frame f = Frame.parse(b);
            if (f != null) {
                f.recvNs = System.nanoTime();
                if (!gotFirst) {
                    gotFirst = true;
                    firstWasKey = f.key;
                }
                if (f.key) {
                    keys++;
                    if (firstKeyAt == 0) firstKeyAt = Net.now();
                }
                frames++;
                // Монотонные часы без android.*: пакет net проверяется и на настольной Java (NetCheck).
                long now = System.nanoTime() / 1_000_000L;
                if (lastAt > 0 && now - lastAt > gapMax) gapMax = (int) (now - lastAt);
                lastAt = now;
                sink.onFrame(f);
            }
        } else if (type == 0xA1) {
            Frame.Tiles t = Frame.Tiles.parse(b);
            if (t != null) {
                frames++;
                sink.onTiles(t);
            }
        }
        // Подтверждаем КАЖДОЕ сообщение, даже пропущенное: без «a» сервер
        // считает кадр в полёте и после окна перестаёт слать совсем.
        w.sendText("a");
        acks++;
    }
}
