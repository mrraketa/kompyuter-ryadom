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
    /** Время от запроса в подтверждении до получения нового кадра на том же канале. */
    static final class FrameTiming {
        private boolean enabled;
        private int id, sample = -1, pending = -1;
        private long sent = -1, next, at;

        synchronized void enable(boolean on) { enabled = on; reset(); }
        synchronized void reset() { sent = -1; next = 0; sample = pending = -1; }

        synchronized String ack(int mark, long received, long now) {
            if (!enabled) return "a";
            if (mark < 0) { reset(); return "a"; }
            if (sent >= 0) {
                long dt = received - sent;
                if (dt > 3000) sent = -1;
                else if (mark == id && dt >= 0) {
                    sample = pending = (int) dt;
                    at = received;
                    sent = -1;
                }
            }
            if (sent >= 0 || now < next) return "a";
            id = id % 63 + 1;
            sent = now;
            next = now + 1500;
            return "a:" + id;
        }

        synchronized int read(long now, boolean diag) {
            int value = diag ? pending : sample;
            if (diag) pending = -1;
            return now - at <= 5000 ? value : -1;
        }
    }
    private final FrameTiming timing = new FrameTiming();
    public void measure(boolean on) { timing.enable(on); }
    public int frameMs(boolean diag) { return timing.read(Net.now(), diag); }

    public interface Sink {
        /** Отдать кадр декодеру. Может подождать свободного места — это и есть наш тормоз. */
        void onFrame(Frame f);

        /** true — onFrame копирует или потребляет все байты до возврата.
         * Хранить f.buf в этом режиме нельзя, читать только off..off+len. */
        default boolean borrowFrames() { return false; }

        void onTiles(Frame.Tiles t);

        void onVideoOpen();

        /**
         * Звать ли AV1 при каждом открытии канала. Спрашиваем заново на каждое
         * переподключение: если декодер AV1 сломался, следующий заход — только H.264.
         */
        default boolean wantAv1() { return false; }
        default int cursorMode() { return -1; }
        default void onSeparateCursor(boolean separate) {}
    }

    private final Sink sink;
    public volatile long frames, keys, acks, bytes;
    /** Самая долгая пауза между кадрами (мс) — для записи проверки, сбрасывает она же. */
    // Сравниваем одну и ту же пару кадров по часам ПК и телефона. Абсолютное
    // время двух устройств не сравниваем. Отдельно видна занятость приёмника.
    static final class FrameGaps {
        private long last = -1, source = -1, gap, pc = -1, busy;
        synchronized void reset() {
            last = source = pc = -1;
            gap = busy = 0;
        }
        synchronized void frame(long now, long stamp, long done) {
            if (last >= 0 && now - last > gap) {
                gap = now - last;
                int delta = (int)(stamp - source);
                pc = stamp >= 0 && source >= 0 && delta >= 0 ? delta : -1;
                busy = Math.max(0, Math.min(now, done) - last);
            }
            last = now;
            source = stamp;
        }
        synchronized String take() {
            String s = " пауза≤" + gap;
            if (gap >= 80) s += (pc >= 0 ? " между кадрами ПК " + pc + "мс" : "")
                    + " обработка на телефоне " + busy + "мс";
            gap = busy = 0;
            pc = -1;
            return s;
        }
    }
    private final FrameGaps gaps = new FrameGaps();
    private long handledAt;
    public String takeGaps() { return gaps.take(); }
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
     * двух минут, как у ноутбука 25. По умолчанию ждём 20 с, после 30 кадров при живой связи — 12 с;
     * не пошли и после прошлого переоткрытия (картинке на ПК взяться неоткуда) — ждём
     * вдвое дольше, до двух минут, чтобы не перезапускать его кодер каждые 20 с.
     */
    static final int NO_FRAMES_MS = 20_000, NO_FRAMES_MAX = 120_000;
    // Раньше переоткрываем только работающий поток, если связь есть, а кадров нет.
    // ПК 53 может уйти до 9 с на рестарт и переход к JPEG. Даём ещё 3 с на доставку.
    static final int FROZEN_MS = 12_000;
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
        gaps.reset();
    }

    @Override protected String starved(long now) {
        if (hold) return null;
        long last = Math.max(frameAt, openedAt());
        long since = now - last;
        int limit = tileMode ? NO_FRAMES_MAX : quietMs;
        Ws w = ws();
        if (!tileMode && openFrames >= 30 && w != null) {
            long heard = w.lastHeard;
            if (heard - last >= PING_MS && now - heard <= PING_MS + 1000) limit = FROZEN_MS;
        }
        if (since < limit || hold || frameAt > last || w != ws()) return null;
        starves++;
        quietMs = openFrames >= 30 ? NO_FRAMES_MS : Math.min(NO_FRAMES_MAX, quietMs * 2);
        Zhurnal.often("сторож", "СТОРОЖ: видеоканал переоткрыт — " + since / 1000 + " с без кадров при живом канале"
                + (tileMode ? " (плитки jpeg)" : "") + ", следующий срок " + quietMs / 1000 + " с");
        return "нет кадров " + since / 1000 + " с при живом канале";
    }

    public boolean recentFrame() {
        return !hold && (tileMode ? frameAt >= openAt : gotFirst && Net.now() - frameAt < 1500);
    }

    private volatile boolean checking;
    private volatile long nextCheck;
    private Ws probed;
    private long probedFrame, probedGen, probedSeq, probedAt;

    /** Только при поддержке vseq на ПК. Не трогаем медленный первый кадр, JPEG и старые ПК. */
    public void checkProgress() {
        final long now = Net.now(), last = frameAt;
        final Ws w = ws();
        final Url via = liveAddress();
        if (checking || hold || tileMode || openFrames < 30 || now - last < 2200
                || now < nextCheck || via == null || w == null || !ses.isUp()
                || !via.equals(ses.url())) return;
        final long generation = ses.networkGeneration();
        checking = true;
        nextCheck = now + 850;
        new Thread(() -> {
            try {
                java.util.Map<String, Object> st = Api.stat(ses, via, generation, true);
                long seq = Json.num(st, "vseq", -1), gen = Json.num(st, "gen", -1);
                long t = Net.now();
                if (seq <= 0 || gen < 0 || Json.num(st, "ec", 0) < 1 || t - now > 1500
                        || generation != ses.networkGeneration() || !ses.isUp()
                        || hold || tileMode || w != ws() || last != frameAt) return;
                if (probed == w && probedFrame == last && probedGen == gen && seq > probedSeq
                        && t - probedAt >= 600 && t - probedAt < 3500 && t - last >= 3000
                        && w.lastHeard > last && t - w.lastHeard < PING_MS + 1000) {
                    // Два свежих ответа одного кодера. Переоткрываем только этот видеоканал.
                    if (hold || tileMode || last != frameAt || ws() != w) return;
                    nextCheck = t + 60_000;
                    starves++;
                    Zhurnal.often("видео прогресс", "Кадры на ПК идут, на телефоне нет — переоткрываю видео");
                    reconnect(w);
                }
                probed = w;
                probedFrame = last;
                probedGen = gen;
                probedSeq = seq;
                probedAt = t;
            } catch (IOException | RuntimeException ignored) {
                // Ошибка диагностики не является причиной прерывать поток.
            } finally { checking = false; }
        }, "ryadom-progress").start();
    }

    public VideoLink(Session s, Sink sink) {
        super(s, "video");
        this.sink = sink;
    }

    private volatile int askedCursor = -1;
    public void cursorChanged() {
        if (isUp() && askedCursor != Cursor.capture(sink.cursorMode())) reconnect();
    }

    @Override protected String path() {
        boolean av1 = sink.wantAv1();
        askedAv1 = av1;
        askedCursor = Cursor.capture(sink.cursorMode());
        // t=1 — время кадра для плавного показа; прежний компьютер его не знает и не шлёт.
        return (av1 ? "/wsv?v=h264,av1&t=1" : "/wsv?v=h264&t=1")
                + (askedCursor < 0 ? "" : "&cursor=" + askedCursor)
                + (screenW > 0 ? "&sw=" + screenW + "&sh=" + screenH : "");
    }

    /** Экран телефона в точках — для «Отдельного экрана» на компьютере (виртуальный монитор его размера). */
    public static volatile int screenW, screenH;

    @Override protected void onOpen(Ws w) {
        if (askedCursor != Cursor.capture(sink.cursorMode())) { reconnect(w); return; }
        if (sink.borrowFrames()) w.borrowVideoFrames();
        timing.reset();
        gaps.reset();
        openAt = Net.now();
        openFrames = 0;
        gotFirst = false;
        sink.onVideoOpen();
        sink.onSeparateCursor(false);
    }

    @Override protected void onMessage(Ws w, Ws.Msg m) throws IOException {
        if (m.text) {
            if (askedCursor == 1 && m.length <= 16) {
                String signal = m.str();
                if ("cursor:separate".equals(signal)) sink.onSeparateCursor(true);
                else if ("cursor:video".equals(signal)) sink.onSeparateCursor(false);
            }
            return;
        }
        // Срок тишины сбрасывают только распознанные кадры с данными.
        long received = Net.now();
        int mark = -1;
        byte[] b = m.data;
        bytes += m.length;
        int type = m.length > 0 ? b[0] & 0xFF : -1;
        if (type == Frame.H264 || type == Frame.AV1) {
            Frame f = Frame.parse(b, m.length);
            if (f != null && f.len > 0) {
                frameAt = received;
                if (tileMode) openFrames = 0;
                tileMode = false;
                if (++openFrames >= 30) quietMs = NO_FRAMES_MS;
                mark = (b[1] & 255) >>> 2;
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
                if (!hold) gaps.frame(received, f.ts, handledAt);
                sink.onFrame(f);
            }
        } else if (type == 0xA1) {
            Frame.Tiles t = Frame.Tiles.parse(b);
            if (t != null && m.length > 8) {
                frameAt = received;
                if (!tileMode) gaps.reset();
                tileMode = true;
                openFrames = 0;
                frames++;
                sink.onTiles(t);
            }
        }
        // Подтверждаем КАЖДОЕ сообщение, даже пропущенное: без «a» сервер
        // считает кадр в полёте и после окна перестаёт слать совсем.
        w.sendText(timing.ack(mark, received, Net.now()));
        handledAt = Net.now();
        acks++;
    }
}
