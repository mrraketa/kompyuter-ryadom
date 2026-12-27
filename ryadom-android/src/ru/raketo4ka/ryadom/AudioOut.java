package ru.raketo4ka.ryadom;

import ru.raketo4ka.ryadom.net.StreamPolicy;
import ru.raketo4ka.ryadom.net.Url;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import java.io.IOException;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;

import ru.raketo4ka.ryadom.net.H264;
import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * Звук компьютера: пакеты Opus (с 20.10.2026 по 10 мс) → MediaCodec «audio/opus» → AudioTrack.
 *
 * Запас подстраивается сам, как джиттер-буфер в WebRTC (NetEq): начинаем с 60 мс;
 * опустел (сеть задержала пакеты) — цель +20 мс, до 300; 15 секунд без провалов —
 * цель −10 мс, до 40. Дома запас сам ужимается до малого, в мобильной сети растёт ровно
 * настолько, насколько она дёргается. До 20.10.2026 запас был жёсткий 50–70 мс: в мобильной
 * сети звук то и дело опустевал и начинался заново — это и были щелчки и провалы.
 *
 * Лишнее (наименьший запас за секунду выше цели на 20 мс) выбрасываем по пакету, но только
 * тихий: выброс посреди звука щёлкает. Тишины нет 3 с, а лишнего больше 60 мс — выбрасываем
 * любой. Больше 800 мс (сеть стояла и выдала пачкой) — сброс и заново.
 *
 * Пакет, которому не нашлось места в декодере, ждёт в своей очереди, а не выбрасывается:
 * мобильная сеть отдаёт пакеты пачками, а у декодера всего несколько входных буферов.
 *
 * Ошибка декодера (Т-20) — декодер пересоздаётся в своём потоке, дорожка остаётся: раньше
 * звук молчал до переподключения. Не больше RESETS раз за подключение.
 */
final class AudioOut {
    private static final int START_MS = 60, MIN_MS = 40, MAX_TARGET = 300, HARD_MS = 800;
    private static final int UP_MS = 20, DOWN_MS = 10, CALM_MS = 15000, SLACK_MS = 20, FORCE_MS = 60;
    /** Сколько оставлять свободным в дорожке над целью: пачка после заминки и размер вывода декодера. */
    private static final int CAP_SLACK_MS = 50;
    /** Пик тише −30 дБ — пакет можно выбросить без щелчка. */
    private static final int QUIET = 1036;
    /** Сколько раз за подключение пересоздаём сломавшийся декодер; дальше — молчим до переподключения. */
    private static final int RESETS = 3;

    private final int rate, channels;
    // Текущий декодер; меняется под inLk вместе с freeIn — индекс входного буфера всегда
    // от того декодера, у которого его взяли (Т-20).
    private volatile MediaCodec dec;
    private AudioTrack track;
    private HandlerThread thread;
    private Handler handler;
    private MediaFormat fmt;
    // Пересоздание декодера и close() — по очереди: после close() новый не создаётся.
    private final Object resetLk = new Object();
    private int resets;
    private final Object inLk = new Object();
    private final ArrayDeque<Integer> freeIn = new ArrayDeque<>();
    private final ArrayDeque<byte[]> wait = new ArrayDeque<>();
    private volatile boolean closed;
    private long written;           // кадров (отсчёт на все каналы) записано с последнего сброса
    private boolean playing;
    private byte[] pcm = new byte[0];
    private final StreamPolicy.AudioHistory history;
    private final Url path;
    private final long generation;
    private long steadyAt, savedAt;
    private int savedTarget, savedMode;
    /**
     * Режим звука (docs/kachestvo.md): 0 — авто (как выше), 1 — без заминок (запас не
     * меньше 150 мс, до 500: звук позже картинки, зато почти не прерывается), 2 — вплотную
     * (20–80 мс: вместе с картинкой, но в неровной сети чаще провалы). Меняется на ходу.
     */
    static volatile int mode;

    private static int lo() { int m = mode; return m == 1 ? 150 : m == 2 ? 20 : MIN_MS; }

    private static int hi() { int m = mode; return m == 1 ? 500 : m == 2 ? 80 : MAX_TARGET; }
    private int target = START_MS;
    // Ёмкость дорожки в мс (getBufferSizeInFrames). На Android 8–11 это ~300 мс, а цель
    // «без заминок» — до 500: цель выше ёмкости не набиралась никогда, и play() не звался (Т-5).
    private int capMs = Integer.MAX_VALUE;
    private int winMin = Integer.MAX_VALUE;
    private long winAt, calmAt, excessSince;
    private boolean excess;
    volatile int aheadMs, targetMs = START_MS;
    volatile long packets, drops, flushes, underruns, trims;
    // Для записи проверки: за секунду (сбрасывает diag()).
    private int dMin = Integer.MAX_VALUE, dMax, dGap, dJmin = Integer.MAX_VALUE, dJmax = Integer.MIN_VALUE;
    private long lastIn, lastHead, played;
    // Разброс времени в пути за последние 1–2 с — подстройка запаса после провала.
    private int jCurMin = Integer.MAX_VALUE, jCurMax = Integer.MIN_VALUE, jPrev;
    private long jAt;

    AudioOut(int rate, int channels, StreamPolicy.AudioHistory history, Url path, long generation) {
        this.rate = rate > 0 ? rate : 48000;
        this.channels = channels == 1 ? 1 : 2;
        this.path = path;
        this.history = history;
        this.generation = generation;
        steadyAt = SystemClock.uptimeMillis();
        int start = history.initial(path, generation, mode, SystemClock.elapsedRealtime(), START_MS);
        target = targetMs = Math.max(lo(), Math.min(hi(), start));
    }

    boolean start() {
        try {
            thread = new HandlerThread("ryadom-audio-dec");
            thread.start();
            handler = new Handler(thread.getLooper());
            int chMask = channels == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            int min = AudioTrack.getMinBufferSize(rate, chMask, AudioFormat.ENCODING_PCM_16BIT);
            // Буфер дорожки — с запасом под самую большую цель и пачку после заминки.
            // Но Android начинает играть, только когда буфер заполнен до «порога
            // старта», а по умолчанию порог — весь буфер: секундный буфер не заиграл
            // бы никогда (сброс на 800 мс). Порог задаётся с Android 12; на старших
            // версиях буфер как раньше, 300 мс.
            boolean thr = android.os.Build.VERSION.SDK_INT >= 31;
            int bytes = rate * channels * 2 * (thr ? HARD_MS + 200 : 300) / 1000;
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(chMask)
                            .build())
                    .setBufferSizeInBytes(Math.max(min, bytes))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build();
            // Играть сразу по play(): когда начинать, решает play() ниже — по цели запаса.
            if (thr) track.setStartThresholdInFrames(Math.max(1, rate * 10 / 1000));
            capMs = (int) ((long) track.getBufferSizeInFrames() * 1000 / rate);
            target = targetMs = Math.min(target, top());

            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, rate, channels);
            byte[][] csd = H264.opusCsd(rate, channels);
            f.setByteBuffer("csd-0", ByteBuffer.wrap(csd[0]));
            f.setByteBuffer("csd-1", ByteBuffer.wrap(csd[1]));
            f.setByteBuffer("csd-2", ByteBuffer.wrap(csd[2]));
            fmt = f;
            openDec();
            return true;
        } catch (IOException | RuntimeException e) {
            close();
            return false;
        }
    }

    /** Новый декодер Opus по fmt; прежнего уже нет (dec == null). */
    private void openDec() throws IOException {
        MediaCodec c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS);
        try {
            c.setCallback(new MediaCodec.Callback() {
                @Override public void onInputBufferAvailable(MediaCodec mc, int index) {
                    if (closed) return;
                    byte[] w;
                    synchronized (inLk) {
                        if (mc != dec) return;
                        w = wait.poll();
                        if (w == null) {
                            freeIn.add(index);
                            return;
                        }
                    }
                    queue(mc, index, w, 0, w.length);
                }

                @Override public void onOutputBufferAvailable(MediaCodec mc, int index, MediaCodec.BufferInfo info) {
                    if (closed || mc != dec) return;
                    try {
                        ByteBuffer b = mc.getOutputBuffer(index);
                        int n = info.size;
                        if (b != null && n > 0) {
                            if (pcm.length < n) pcm = new byte[n];
                            // Через Buffer: см. VideoDec.feed — иначе падение на Android 8.x.
                            ((Buffer) b).position(info.offset);
                            b.get(pcm, 0, n);
                        }
                        mc.releaseOutputBuffer(index, false);
                        if (b != null && n > 0 && mc == dec && !closed) play(pcm, n);
                    } catch (RuntimeException ignored) { }
                }

                @Override public void onError(MediaCodec mc, MediaCodec.CodecException e) {
                    // mc.getName() не звать (см. VideoDec): у освобождённого декодера бросает.
                    boolean cur = mc == dec;
                    Zhurnal.often("звук декодер ошибка", "звук: декодер Opus — ошибка " + e.getDiagnosticInfo()
                            + (cur ? " — пересоздаю" : " (прежний)"), e);
                    // Сбрасывать декодер из его же обработчика нельзя — зависнет. Уходим в свой поток.
                    if (cur && !closed) new Thread(() -> reset(mc), "ryadom-audio-reset").start();
                }

                @Override public void onOutputFormatChanged(MediaCodec mc, MediaFormat mf) { }
            }, handler);
            c.configure(fmt, null, null, 0);
            synchronized (inLk) {
                freeIn.clear();
                dec = c;
            }
            c.start();
        } catch (RuntimeException e) {
            synchronized (inLk) {
                if (dec == c) dec = null;
            }
            try { c.release(); } catch (RuntimeException ignored) { }
            throw e;
        }
    }

    /**
     * Т-20: декодер сообщил об ошибке — закрыть его и открыть новый, дорожка играет дальше.
     * Ждущие пакеты выбрасываем: к новому декодеру они уже опоздали.
     */
    private void reset(MediaCodec bad) {
        synchronized (resetLk) {
            if (closed || dec != bad) return;
            synchronized (inLk) {
                dec = null;
                freeIn.clear();
                wait.clear();
            }
            try { bad.stop(); } catch (RuntimeException ignored) { }
            try { bad.release(); } catch (RuntimeException ignored) { }
            if (++resets > RESETS) {
                Zhurnal.w("звук: декодер Opus сломался " + resets + " раза за подключение — звук молчит до переподключения");
                return;
            }
            try {
                openDec();
                Zhurnal.w("звук: декодер Opus пересоздан, звук идёт дальше");
            } catch (IOException | RuntimeException e) {
                Zhurnal.w("звук: декодер Opus не пересоздался — звук молчит до переподключения", e);
            }
        }
    }

    /** Пакет Opus из сети; tsMs — время отправки по часам компьютера. */
    void feed(long tsMs, byte[] b, int off, int len) {
        if (closed || dec == null) return;
        long now = SystemClock.uptimeMillis();
        synchronized (this) {
            if (lastIn > 0) dGap = Math.max(dGap, (int) (now - lastIn));
            lastIn = now;
            // Разброс дороги: время в пути минус постоянный сдвиг часов.
            int tr = (int) (now - (tsMs & 0xFFFFFFFFL));
            if (tr < dJmin) dJmin = tr;
            if (tr > dJmax) dJmax = tr;
            if (now - jAt >= 1000) {
                jPrev = jCurMax >= jCurMin ? jCurMax - jCurMin : 0;
                jCurMin = Integer.MAX_VALUE;
                jCurMax = Integer.MIN_VALUE;
                jAt = now;
            }
            if (tr < jCurMin) jCurMin = tr;
            if (tr > jCurMax) jCurMax = tr;
        }
        Integer idx;
        MediaCodec d;
        synchronized (inLk) {
            d = dec;
            if (d == null) return;      // декодер как раз пересоздаётся
            idx = freeIn.poll();
            if (idx == null) {
                // Декодер занят — пакет ждёт; больше секунды не копим.
                if (wait.size() >= 100) {
                    wait.poll();
                    drops++;
                }
                byte[] c = new byte[len];
                System.arraycopy(b, off, c, 0, len);
                wait.add(c);
                return;
            }
        }
        queue(d, idx, b, off, len);
    }

    private void queue(MediaCodec d, int idx, byte[] b, int off, int len) {
        try {
            ByteBuffer in = d.getInputBuffer(idx);
            if (in != null && in.capacity() >= len) {
                ((Buffer) in).clear();
                in.put(b, off, len);
                d.queueInputBuffer(idx, 0, len, System.nanoTime() / 1000, 0);
                packets++;
                return;
            }
            drops++;            // пакет не влез в буфер — выбрасываем пакет, но не буфер
        } catch (RuntimeException ignored) { }
        // Т-20: буфер не потрачен — вернуть его, иначе декодер больше его не предложит,
        // и с каждым таким случаем входных буферов меньше, пока звук не встанет совсем.
        synchronized (inLk) {
            if (d == dec && !closed) freeIn.add(idx);
        }
    }

    /** В потоке декодера: решить, играть пакет, выкинуть или начать заново. */
    private void play(byte[] data, int n) {
        AudioTrack t = track;
        if (t == null) return;
        int frameBytes = channels * 2;
        long now = SystemClock.uptimeMillis();
        long head = t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
        int ahead = (int) ((written - head) * 1000 / rate);
        aheadMs = Math.max(0, ahead);
        synchronized (this) {
            if (head > lastHead) played += head - lastHead;
            lastHead = head;
        }
        if (playing) {
            synchronized (this) {
                if (ahead < dMin) dMin = ahead;
                if (ahead > dMax) dMax = ahead;
            }
            if (ahead <= 0 || ahead > HARD_MS) {
                // Опустели — сеть задержала звук дольше запаса: запас нужен больше.
                // Переполнились — сеть стояла и выдала пачкой: начинаем заново.
                if (ahead <= 0) {
                    // Сразу до того, насколько сеть дёргается сейчас: запись 20.10.2026 по
                    // мобильной сети — разброс 160–400 мс, а по +20 мс запас догонял его
                    // минуту и успевал опустеть шесть раз.
                    underruns++;
                    int j;
                    synchronized (this) { j = Math.max(jPrev, jCurMax >= jCurMin ? jCurMax - jCurMin : 0); }
                    target = Math.min(top(), Math.max(target + UP_MS, j + UP_MS));
                } else flushes++;
                steadyAt = calmAt = now;
                t.pause();
                t.flush();
                synchronized (this) { lastHead = 0; }
                written = 0;
                playing = false;
                excess = false;
            } else {
                if (target > top()) target = top();
                if (target < lo()) target = lo();
                if (ahead < 45 || (now - winAt >= 1000 && noisy())) steadyAt = now;
                if (target > lo() && now - calmAt >= StreamPolicy.calmMs(mode, target, now - steadyAt, CALM_MS)) {
                    target = Math.max(lo(), target - DOWN_MS);
                    calmAt = now;
                }
                if (ahead < winMin) winMin = ahead;
                if (now - winAt >= 1000) {
                    boolean ex = winMin > target + SLACK_MS;
                    if (ex && !excess) excessSince = now;
                    excess = ex;
                    winMin = Integer.MAX_VALUE;
                    winAt = now;
                }
                if (excess && ahead > target + SLACK_MS / 2
                        && (quiet(data, n) || (now - excessSince > 3000 && ahead > target + FORCE_MS))) {
                    trims++;
                    return;
                }
            }
        }
        targetMs = target;
        // В следующее подключение переносим только цель, с которой дорожка играет:
        // не заигравшая (Т-5) не должна застрять и там.
        if (playing && (now - savedAt >= 1000 || savedTarget != target || savedMode != mode)) {
            savedTarget = target;
            savedAt = now;
            savedMode = mode;
            history.remember(path, generation, savedMode, SystemClock.elapsedRealtime(), target);
        }
        int w = t.write(data, 0, n, AudioTrack.WRITE_NON_BLOCKING);
        if (w > 0) written += w / frameBytes;
        // Запуск — по цели, а если дорожка уже полна (взяла не всё), то сразу: ждать
        // дальше нечего, места не прибавится, пока она не играет (Т-5).
        if (!playing && startNow(written * 1000 / rate, target, capMs, w >= 0 && w < n)) {
            t.play();
            playing = true;
            winMin = Integer.MAX_VALUE;
            winAt = now;
            if (calmAt == 0) calmAt = now;
        }
    }

    /** Потолок цели: в режиме, но не выше ёмкости дорожки минус запас (и не ниже нижней границы режима). */
    private synchronized boolean noisy() {
        return jPrev >= 20 || (jCurMax >= jCurMin && jCurMax - jCurMin >= 20);
    }
    private int top() { return top(lo(), hi(), capMs); }

    static int top(int lo, int hi, int capMs) {
        return Math.max(lo, Math.min(hi, capMs - CAP_SLACK_MS));
    }

    /** Пора ли запускать дорожку: запас набран (не больше, чем в неё влезает) или она уже полна. */
    static boolean startNow(long bufferedMs, int target, int capMs, boolean full) {
        return full || bufferedMs >= Math.min(target, capMs - CAP_SLACK_MS);
    }

    private static boolean quiet(byte[] d, int n) {
        for (int i = 0; i + 1 < n; i += 2) {
            int v = (short) ((d[i] & 0xFF) | (d[i + 1] << 8));
            if (v > QUIET || v < -QUIET) return false;
        }
        return true;
    }

    /**
     * Для записи проверки — за секунду с прошлого вызова: запас от–до, цель,
     * самая долгая пауза между пакетами и разброс времени в пути (мс).
     */
    synchronized String diag() {
        String r = "запас " + (dMin == Integer.MAX_VALUE ? "-" : dMin + "–" + dMax) + " цель " + targetMs
                + " пауза≤" + dGap + " разброс " + (dJmax >= dJmin ? dJmax - dJmin : 0)
                + " проиграно " + played * 1000 / rate + "мс";
        played = 0;
        dMin = Integer.MAX_VALUE;
        dMax = 0;
        dGap = 0;
        dJmin = Integer.MAX_VALUE;
        dJmax = Integer.MIN_VALUE;
        return r;
    }

    void close() {
        closed = true;
        MediaCodec d;
        synchronized (resetLk) {
            synchronized (inLk) {
                d = dec;
                dec = null;
            }
        }
        if (d != null) {
            try { d.stop(); } catch (RuntimeException ignored) { }
            try { d.release(); } catch (RuntimeException ignored) { }
        }
        AudioTrack t = track;
        track = null;
        if (t != null) {
            try { t.pause(); t.flush(); } catch (RuntimeException ignored) { }
            try { t.release(); } catch (RuntimeException ignored) { }
        }
        HandlerThread th = thread;
        thread = null;
        if (th != null) th.quitSafely();
    }
}
