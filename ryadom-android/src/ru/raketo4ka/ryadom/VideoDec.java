package ru.raketo4ka.ryadom;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.io.IOException;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

import ru.raketo4ka.ryadom.net.Av1;
import ru.raketo4ka.ryadom.net.Frame;
import ru.raketo4ka.ryadom.net.H264;
import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * Аппаратный декодер H.264 или AV1 прямо на поверхность экрана. SPS/PPS берём из
 * ключевого кадра (сервер кладёт их в тот же кусок Annex B) и отдаём как
 * csd-0/csd-1. Выход — сразу на экран, без очереди: releaseOutputBuffer(idx, true).
 *
 * AV1 — только если на телефоне есть аппаратный декодер: программный на 60 кадрах/с
 * отстаёт и греет телефон, H.264 тогда лучше. Кодек может смениться посреди
 * соединения: пришёл кадр другого типа — старый декодер выбрасываем и ждём ключевой
 * нового. Если AV1 не завёлся или раз за разом ломается — до конца запуска
 * приложения больше его не просим (канал переоткрывается с одним h264).
 *
 * Входные кадры не копим: feed() ждёт свободный буфер декодера, и пока ждёт,
 * канал не шлёт подтверждение — компьютер сам придерживает следующие кадры.
 * Если декодер встал насовсем (1,5 с нет места) или сломался — сбрасываем его
 * и просим новый ключевой кадр (переподключением канала картинки).
 *
 * Плавность (20.10.2026, docs/kachestvo.md). Мобильная сеть отдаёт кадры пачками —
 * показанные сразу, они дёргаются. С временем кадра (сервер шлёт его по &t=1) каждый
 * кадр уходит на экран к моменту «время кадра + сдвиг»: сдвиг — наименьшая дорога за
 * последние секунды плюс запас под 95 % заминок (как джиттер-буфер звука), до 150 мс
 * в «авто» и 40–300 в «плавно». Момент задаёт сама система:
 * releaseOutputBuffer(idx, время) — опоздавший кадр она пропустит. «Сразу» — как раньше.
 *
 * Декодер не собрался или ломается раз за разом (Т-4). Раньше неудача сборки только
 * выбрасывала кадр, а компьютер шлёт ключевой кадр лишь по просьбе — чёрный экран
 * навсегда, без слова. Теперь каждая неудача — просьба нового ключевого кадра с
 * растущей паузой (подряд неудачи — реже, до 8 с: переподключение задевает и других
 * зрителей), а снаружи узнают, сколько неудач подряд и какой был кадр: они снижают
 * разрешение (capH) и показывают плашку. Счёт обнуляется, когда декодер показал кадры.
 */
final class VideoDec {
    interface Listener {
        /** Нужен новый ключевой кадр: декодер сброшен. wait — через сколько мс просить. */
        void onNeedKey(int wait);

        /**
         * Декодер не собирается: fails неудач подряд, последний кадр w×h; supported —
         * тянет ли декодер такой размер по своим же словам. fails == 0 — снова показывает.
         */
        default void onTrouble(int w, int h, boolean supported, int fails) { }
    }

    /**
     * Потолок высоты кадра для компьютера (Т-4): декодер телефона больше не тянет.
     * −1 — ещё не узнавали, 0 — без потолка. На весь запуск приложения: это свойство
     * телефона, а не компьютера.
     */
    static volatile int capH = -1;
    /**
     * capH поставила настоящая неудача декодера, а не его слова до подключения: только
     * такой потолок меняет «авто» на число, когда экран компьютера ещё неизвестен.
     */
    static volatile boolean capHard;
    /** Неудачи подряд: сборка не удалась или декодер сломался, не показав кадров. */
    private final java.util.concurrent.atomic.AtomicInteger fails = new java.util.concurrent.atomic.AtomicInteger();

    static final String MIME_AV1 = "video/av01";
    /** AV1 на этом телефоне не работает — до перезапуска приложения только H.264. */
    static volatile boolean av1Broken;
    private static volatile int av1Fails;
    /** Имя аппаратного декодера AV1; "" — такого нет, null — ещё не искали. */
    private static volatile String av1Name;

    private final Listener listener;
    private final Object lk = new Object();
    private Surface surface;
    private volatile MediaCodec codec;
    private byte[] sps, pps, seq;
    private boolean av1;
    private boolean waitKey = true;
    private volatile int gen;
    private final ArrayBlockingQueue<Integer> freeIn = new ArrayBlockingQueue<>(64);
    private HandlerThread thread;
    private Handler handler;
    // Готовый кадр, ещё не отданный на экран. Пришёл следующий раньше вывода —
    // старый выбрасываем: на экран идёт только самый свежий (как в Moonlight).
    private int pendingOut = -1;
    private MediaCodec pendingCodec;
    public volatile long skipped;
    private final Runnable flushOut = this::flushOut;

    private void flushOut() {
        MediaCodec mc = pendingCodec;
        int idx = pendingOut;
        pendingOut = -1;
        pendingCodec = null;
        if (idx < 0 || mc == null || mc != codec) return;
        try {
            // Со временем «сейчас»: если к ближайшему обновлению экрана подоспеет
            // ещё кадр, система покажет его, а не этот.
            mc.releaseOutputBuffer(idx, System.nanoTime());
        } catch (RuntimeException ignored) { }
    }
    /** Плавность: 0 — авто, 1 — плавно, 2 — сразу (как раньше). Меняется на ходу. */
    static volatile int smooth;
    /** Запас плавности сейчас, мс — для статистики и записи проверки. */
    volatile int smoothMs;
    // Сколько кадр был в дороге (по часам телефона минус время компьютера: сдвиг часов
    // постоянный, нужна лишь разница) за последние ~150 кадров.
    private final int[] road = new int[150];
    private int roadN, roadPos, roadMode, offset;
    private int timingGen;
    private long drainUntilNs, busyEndNs;
    private long gapUntilNs, gapCooldownNs;
    private long lastRecvNs, protectUntil, shrinkAt;
    private long lastFrameTs, scheduledNs;
    private static final int HOME_BURST_MS = 15;
    private int floorMs;
    volatile boolean homeAuto;

    // После смены канала старый запас уже не описывает задержку новой сети.
    synchronized void resetTiming() {
        roadN = roadPos = smoothMs = 0;
        scheduledNs = 0;
        gapUntilNs = gapCooldownNs = 0;
        drainUntilNs = busyEndNs = lastRecvNs = protectUntil = shrinkAt = 0;
        floorMs = 0;
    }
    private final int[] sorted = new int[150];
    volatile long decoded, fed, dropped, resets;
    volatile int width, height;
    volatile String codecName = "";
    /** «H.264» или «AV1» — для статистики. */
    volatile String kind = "";
    volatile boolean lowLatency;

    VideoDec(Listener l) { listener = l; }

    void setSurface(Surface s) {
        synchronized (lk) {
            releaseLocked();
            surface = s;
            waitKey = true;
        }
    }

    void release() {
        synchronized (lk) {
            releaseLocked();
            surface = null;
        }
        HandlerThread t = thread;
        thread = null;
        handler = null;
        if (t != null) t.quitSafely();
    }

    // Смена поколения и подтверждение восстановления не должны обогнать друг друга.
    // Не держим этот замок в stop/release и не берём lk из обработчика декодера.
    private int detachLocked() {
        synchronized (fails) {
            codec = null;
            gen++;
            return outputs.count.get();
        }
    }

    private int releaseLocked() {
        MediaCodec c = codec;
        int count = detachLocked();
        freeIn.clear();
        sps = pps = seq = null;
        if (c != null) {
            try { c.stop(); } catch (RuntimeException ignored) { }
            try { c.release(); } catch (RuntimeException ignored) { }
        }
        return count;
    }

    /** Отдать кадр. true — лёг в декодер. Вызывается из потока канала картинки. */
    boolean feed(Frame f) {
        MediaCodec c;
        int g;
        boolean giveUpAv1 = false;
        int[] failWh = null;
        synchronized (lk) {
            if (surface == null) {
                waitKey = true;
                dropped++;
                return false;
            }
            // Сменился кодек: декодер H.264 кадр AV1 не поймёт и наоборот. Выбрасываем,
            // новый соберём по ключевому кадру — сервер меняет кодек всегда с него.
            if (codec != null && f.av1 != av1) {
                releaseLocked();
                waitKey = true;
            }
            if (f.key && f.av1) {
                // Уже отказались от AV1 и переподключаемся — остатки старого потока просто пропускаем.
                if (av1Broken) {
                    dropped++;
                    return false;
                }
                byte[] q = Av1.sequenceHeader(f.buf, f.off, f.len);
                // Новый заголовок последовательности — как новый SPS: сменился размер кадра.
                if (codec == null || (q != null && !Arrays.equals(q, seq))) {
                    releaseLocked();
                    if (!configureLocked(true, f.vw, f.vh, q, null)) {
                        av1Broken = true;
                        giveUpAv1 = true;
                        Zhurnal.w("декодер: AV1 не собрался — переподключаюсь на H.264");
                    }
                }
                if (codec != null) waitKey = false;
            } else if (f.key) {
                byte[] s = H264.find(f.buf, f.off, f.len, 7);
                byte[] p = H264.find(f.buf, f.off, f.len, 8);
                // Новый SPS — другой размер кадра (сменился кусок экрана): пересобираем декодер.
                if (s != null && p != null && (codec == null || !Arrays.equals(s, sps) || !Arrays.equals(p, pps))) {
                    releaseLocked();
                    if (!configureLocked(false, 0, 0, s, p)) {
                        int[] wh = H264.spsSize(s);
                        failWh = wh != null ? wh : new int[] { 0, 0 };
                    }
                }
                if (codec != null) waitKey = false;
            }
            if (waitKey || codec == null) {
                dropped++;
                c = null;
                g = 0;
            } else {
                c = codec;
                g = gen;
            }
        }
        // Зовём снаружи замка: канал переоткроется уже с одним h264.
        if (giveUpAv1) listener.onNeedKey(0);
        // Не собрался H.264 — просить ключевой кадр снова (с паузой), а не ждать вечно.
        if (failWh != null) failed(failWh[0], failWh[1], false);
        if (c == null) return false;
        Integer idx = null;
        long startNs = System.nanoTime();
        try {
            while (idx == null) {
                idx = freeIn.poll(40, TimeUnit.MILLISECONDS);
                if (gen != g) return false;
                if (idx == null && System.nanoTime() - startNs >= 1_500_000_000L) {
                    broken(g);
                    return false;
                }
            }
        } catch (InterruptedException e) {
            return false;
        }
        try {
            ByteBuffer b = c.getInputBuffer(idx);
            if (b == null || b.capacity() < f.len) {
                broken(g);
                return false;
            }
            // Через Buffer, а не ByteBuffer: javac из JDK 11 пишет вызов clear() с возвратом
            // ByteBuffer, а такой метод есть на Android только с 9-й версии — на 8.x было бы
            // NoSuchMethodError (это Error, его никто не ловит) и падение приложения.
            ((Buffer) b).clear();
            b.put(f.buf, f.off, f.len);
            c.queueInputBuffer(idx, 0, f.len, showAt(f) / 1000,
                    f.key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
            fed++;
            return true;
        } catch (RuntimeException e) {
            broken(g);
            return false;
        }
    }

    /**
     * Когда показать кадр (System.nanoTime). Едет через декодер в presentationTimeUs:
     * декодер возвращает его с готовым кадром. Без плавности — «сейчас».
     */
    private synchronized long showAt(Frame f) {
        long now = System.nanoTime();
        int g = gen;
        boolean firstInput = timingGen != g;
        timingGen = g;
        int m = smooth;
        if (f.ts < 0 || m == 2 || f.recvNs == 0) { resetTiming(); return now; }
        if (roadMode != m || f.recvNs < lastRecvNs || f.recvNs - lastRecvNs > 1_000_000_000L)
            resetTiming();
        roadMode = m;
        int sourceGap = (int)(f.ts - lastFrameTs);
        lastFrameTs = f.ts;
        long gapNs = f.recvNs - lastRecvNs;
        lastRecvNs = f.recvNs;
        boolean home = m == 0 && homeAuto;
        // Пока feed собирал MediaCodec и ждал первый вход, канал не читал
        // следующие кадры. Исключаем из статистики только локальную паузу
        // и короткую пачку сразу за ней, даже если первый выход уже готов.
        if (firstInput || !home) {
            drainUntilNs = home && now - f.recvNs >= HOME_BURST_MS * 1_000_000L
                    ? now + 30_000_000L : 0;
        }
        int d = (int) (f.recvNs / 1000000L - f.ts);
        // Сдвиг часов не влияет на разброс. Вычитание по модулю 2^32
        // оставляет рядом соседние значения даже при переходе через границу int.
        if (roadN == 0) offset = d;
        d -= offset;
        if (drainUntilNs != 0) {
            if (f.recvNs <= drainUntilNs) {
                // При смене кодека сохраняем прежнее расписание показа.
                if (roadN == 0) smoothMs = 4;
                int base = roadN == 0 ? 0 : sorted[0];
                return Math.max(now, f.recvNs + (long) (base + smoothMs - d) * 1_000_000L);
            }
            drainUntilNs = 0;
        }
        // После одной долгой паузы TCP отдаёт старые кадры пачкой.
        // Иначе одна такая пачка поднимает p95 до 150 мс на следующие
        // 150 кадров, даже когда свежие уже приходят вовремя.
        // Пока feed ждал вход декодера, он не читал следующие кадры.
        // Пропускаем замеры короткой пачки, сохраняя обычный расчёт времени показа.
        if (!home || firstInput) busyEndNs = 0;
        long sinceBusy = f.recvNs - busyEndNs;
        // Кадр, который даже по кратчайшей дороге шёл бы дольше паузы,
        // измеряем как обычно. Сравниваем только разности, без синхронизации часов.
        boolean local = busyEndNs != 0 && roadN > 0 && sinceBusy >= 0
                && sinceBusy <= 30_000_000L && sinceBusy <= (long)(d - sorted[0]) * 1_000_000L;
        if (home && !local && now - f.recvNs >= HOME_BURST_MS * 1_000_000L)
            busyEndNs = now;
        int sample = d;
        if (!home || firstInput) {
            gapUntilNs = gapCooldownNs = 0;
        } else if (!local && roadN >= 30) {
            int late = d - sorted[0];
            if (gapNs >= 120_000_000L) {
                gapUntilNs = 0;
                if (late >= 100 && smoothMs <= 40 && f.recvNs >= gapCooldownNs) {
                    gapUntilNs = f.recvNs + 350_000_000L;
                    gapCooldownNs = f.recvNs + 6_000_000_000L;
                }
            }
            // Защита для повторной паузы и постоянно медленной сети остаётся.
            if (late <= 36) gapUntilNs = 0;
            else if (f.recvNs < gapUntilNs) sample = sorted[0] + 36;
        }
        if (!local) addSample(sample);
        int base = sorted[0], p95 = sorted[Math.min(roadN - 1, roadN * 95 / 100)];
        int lo = m == 1 ? 40 : 0, hi = m == 1 ? 300 : 150;
        // Авто в домашней сети: редкие задержки теряются в p95. После первой
        // задержки сохраняем небольшой запас, затем убираем его без резкого скачка.
        if (home) {
            long ms = f.recvNs / 1_000_000L;
            if (!local && d - base >= HOME_BURST_MS) {
                floorMs = Math.max(floorMs, Math.min(40, d - base + 4));
                protectUntil = ms + 6000;
            } else if (ms >= protectUntil && ms >= shrinkAt && floorMs > 0) {
                floorMs--;
                // Пока запас покрывает хотя бы минимальный всплеск, сохраняем
                // прежний темп. Ниже порога быстрее убираем остаток по 1 мс
                // за шаг. Текущий p95 по-прежнему ограничивает снижение снизу.
                shrinkAt = ms + (floorMs < HOME_BURST_MS ? 25 : 100);
            }
            lo = floorMs;
        } else floorMs = 0;
        int sh = Math.max(lo, Math.min(hi, p95 - base + 4));
        smoothMs = sh;
        long wait = (long) (base + sh - d) * 1000000L;
        long deadline = wait > 0 ? f.recvNs + wait : now;
        // p95 остаётся оценкой сети. Если после пачки он резко снизился,
        // сжимаем только ещё не показанный хвост, сохраняя порядок меток.
        if (m == 0 && scheduledNs > now && sourceGap > 0 && sourceGap <= 80) {
            long minStep = (sourceGap - Math.min(8, sourceGap / 3)) * 1_000_000L;
            deadline = Math.max(deadline, Math.min(f.recvNs + 150_000_000L, scheduledNs + minStep));
        }
        scheduledNs = deadline;
        return deadline;
    }

    // В окне заменяется только один отсчёт. Сдвигаем лишь диапазон
    // между старым и новым местами, сохраняя точный перцентиль.
    private void addSample(int value) {
        int old = road[roadPos];
        road[roadPos] = value;
        roadPos = (roadPos + 1) % road.length;
        if (roadN < road.length) {
            int insert = Arrays.binarySearch(sorted, 0, roadN, value);
            if (insert < 0) insert = ~insert;
            System.arraycopy(sorted, insert, sorted, insert + 1, roadN - insert);
            sorted[insert] = value;
            roadN++;
        } else if (old != value) {
            int out = Arrays.binarySearch(sorted, old);
            int insert = Arrays.binarySearch(sorted, value);
            if (insert < 0) insert = ~insert;
            if (insert > out) {
                insert--;
                System.arraycopy(sorted, out + 1, sorted, out, insert - out);
            } else {
                System.arraycopy(sorted, insert, sorted, insert + 1, out - insert);
            }
            sorted[insert] = value;
        }
    }

    private void broken(int g) {
        boolean worked;
        int w, h;
        synchronized (lk) {
            if (gen != g || codec == null) return;
            w = width;
            h = height;
            int count = releaseLocked();
            if (av1) {
                // Декодер, проработавший хоть несколько секунд, сломался случайно — счёт заново.
                // Три поломки подряд без этого — AV1 здесь не жилец, переходим на H.264.
                av1Fails = count > AV1_OK ? 1 : av1Fails + 1;
                if (av1Fails >= 3 && !av1Broken) {
                    av1Broken = true;
                    Zhurnal.w("декодер: AV1 сломался трижды подряд — до перезапуска только H.264");
                }
            }
            worked = count >= SHOWN_OK;
            waitKey = true;
            resets++;
        }
        // Показывал кадры и сломался — случайность, просим сразу. Ломается, не показав
        // ничего, — та же история, что с неудачной сборкой: реже и со счётом.
        if (worked) fails.set(0);
        failed(w, h, worked);
    }

    /** Сколько кадров показать после сборки, чтобы считать декодер рабочим. */
    private static final int SHOWN_OK = 30;
    private static final int AV1_OK = 300;
    // decoded — общая статистика. Для восстановления считаем только выходы одного декодера.
    private static final class Outputs {
        final java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
        final int limit;
        Outputs(boolean av1) { limit = av1 ? AV1_OK + 1 : SHOWN_OK; }
    }
    private volatile Outputs outputs = new Outputs(false);

    boolean needsRetry() { return fails.get() > 0; }

    /** Ещё одна неудача подряд: сказать снаружи и попросить ключевой кадр через паузу. */
    private void failed(int w, int h, boolean quiet) {
        int n = fails.incrementAndGet();
        if (!quiet || n > 1) listener.onTrouble(w, h, w <= 0 || avcSupports(w, h), n);
        listener.onNeedKey(retryWait(n));
    }

    /** Пауза перед просьбой ключевого кадра: 1-я неудача — сразу, дальше 0,5–1–2–4–8 с. */
    static int retryWait(int fails) {
        return fails <= 1 ? 0 : Math.min(8000, 500 << Math.min(4, fails - 2));
    }

    /** Декодер показал кадры — счёт неудач заново (зовётся из потока декодера). */
    private void shown(int outputGen) {
        // Берём ссылку до проверки поколения. При пересборке старый обработчик
        // сможет увеличить только свой счётчик. Дальше порога нужны лишь проверки сбоев.
        Outputs current = outputs;
        if (gen != outputGen) return;
        int count = current.count.get();
        if (count < current.limit) count = current.count.incrementAndGet();
        if (count < SHOWN_OK || fails.get() == 0) return;
        synchronized (fails) {
            if (gen != outputGen || fails.getAndSet(0) == 0) return;
        }
        listener.onTrouble(width, height, true, 0);
    }

    /** Возможности декодера H.264, который выдаёт createDecoderByType; null — не узнать. */
    private static volatile MediaCodecInfo.VideoCapabilities avcCaps;
    private static volatile boolean avcCapsRead;

    private static MediaCodecInfo.VideoCapabilities avcCaps() {
        if (!avcCapsRead) {
            try {
                for (MediaCodecInfo i : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                    if (i.isEncoder()) continue;
                    for (String t : i.getSupportedTypes()) {
                        if (t.equalsIgnoreCase(MediaFormat.MIMETYPE_VIDEO_AVC)) {
                            avcCaps = i.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).getVideoCapabilities();
                            break;
                        }
                    }
                    if (avcCaps != null) break;
                }
            } catch (RuntimeException ignored) { }
            avcCapsRead = true;
        }
        return avcCaps;
    }

    /** Тянет ли декодер H.264 кадр w×h — по его же словам. Не узнать — считаем, что тянет. */
    static boolean avcSupports(int w, int h) {
        MediaCodecInfo.VideoCapabilities vc = avcCaps();
        if (vc == null || w <= 0 || h <= 0) return true;
        try { return vc.isSizeSupported(w, h); } catch (RuntimeException e) { return true; }
    }

    /**
     * Наибольшая обычная высота ниже h, которую декодер тянет при той же форме кадра
     * w×h: 2160, 1440, 1080, 720. Ниже 720 не опускаемся; h не выше 720 — 0 (снижать некуда).
     */
    static int fitHeight(int w, int h) {
        if (h <= 720) return 0;
        for (int t : QSet.CAP_STEPS) {
            if (t >= h) continue;
            int tw = w > 0 ? (int) ((long) w * t / h) & ~1 : t * 16 / 9;
            if (avcSupports(tw, t)) return t;
        }
        return 720;
    }

    /**
     * Потолок до подключения — по словам декодера (Т-4): 4K 16:9 тянет — без потолка,
     * иначе наибольшая из 1440, 1080, 720, что тянет. Шире 16:9 (3440×1440) — узнаем по
     * первой неудаче. Считается один раз за запуск.
     */
    static int cap() {
        int c = capH;
        if (c < 0) {
            c = avcSupports(3840, 2160) ? 0 : fitHeight(3840, 2160);
            capH = c;
        }
        return c;
    }

    /**
     * Собрать декодер. H.264: s/p — SPS/PPS, размер из SPS. AV1: s — заголовок
     * последовательности (только для сравнения), размер — vw×vh из заголовка кадра.
     */
    private boolean configureLocked(boolean isAv1, int vw, int vh, byte[] s, byte[] p) {
        if (thread == null) {
            thread = new HandlerThread("ryadom-video-dec");
            thread.start();
            handler = new Handler(thread.getLooper());
        }
        String mime = isAv1 ? MIME_AV1 : MediaFormat.MIMETYPE_VIDEO_AVC;
        int[] wh = isAv1 ? (vw > 0 && vh > 0 ? new int[] { vw, vh } : null) : H264.spsSize(s);
        int w = wh != null ? wh[0] : 1920, h = wh != null ? wh[1] : 1080;
        String av1Dec = isAv1 ? av1Decoder() : null;
        if (isAv1 && av1Dec == null) return false;
        for (int attempt = 0; attempt < 2; attempt++) {
            MediaCodec c = null;
            try {
                // AV1 — строго по имени найденного аппаратного: по типу система
                // может отдать программный, если он в списке раньше.
                c = isAv1 ? MediaCodec.createByCodecName(av1Dec) : MediaCodec.createDecoderByType(mime);
                MediaFormat fmt = MediaFormat.createVideoFormat(mime, w, h);
                // У AV1 csd не даём: заголовок последовательности едет в самом ключевом
                // кадре, декодеры его там берут. csd-0 для AV1 — это не голый OBU, а
                // запись av1C из mp4; собранная с ошибкой, она сама сорвала бы запуск.
                if (!isAv1) {
                    fmt.setByteBuffer("csd-0", ByteBuffer.wrap(s));
                    fmt.setByteBuffer("csd-1", ByteBuffer.wrap(p));
                }
                fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(w * h * 3 / 2, 1 << 20));
                boolean ll = false;
                if (attempt == 0) {
                    fmt.setInteger(MediaFormat.KEY_PRIORITY, 0);
                    if (Build.VERSION.SDK_INT >= 30) {
                        MediaCodecInfo.CodecCapabilities caps =
                                c.getCodecInfo().getCapabilitiesForType(mime);
                        if (caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)) {
                            fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
                            ll = true;
                        }
                    }
                    // Ключи производителей для того же — незнакомые декодер пропускает.
                    fmt.setInteger("vendor.qti-ext-dec-low-latency.enable", 1);
                    // Qualcomm: отдавать кадры в порядке декодирования, не ждать.
                    fmt.setInteger("vendor.qti-ext-dec-picture-order.enable", 1);
                    fmt.setInteger("vdec-lowlatency", 1);                       // MediaTek
                    fmt.setInteger("vendor.rtc-ext-dec-low-latency.enable", 1); // Samsung Exynos
                    // Huawei Kirin
                    fmt.setInteger("vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1);
                    fmt.setInteger("vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-rdy", -1);
                }
                final int myGen = gen + 1;
                c.setCallback(new MediaCodec.Callback() {
                    @Override public void onInputBufferAvailable(MediaCodec mc, int index) {
                        if (mc == codec && gen == myGen) freeIn.offer(index);
                    }

                    @Override public void onOutputBufferAvailable(MediaCodec mc, int index, MediaCodec.BufferInfo info) {
                        try {
                            if (mc != codec || gen != myGen
                                    || (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                mc.releaseOutputBuffer(index, false);
                                return;
                            }
                            decoded++;
                            shown(myGen);
                            if (smoothMs > 0) {
                                // Плавность: на экран к своему моменту — система сама
                                // покажет его вовремя или пропустит опоздавший.
                                long at = info.presentationTimeUs * 1000L, now = System.nanoTime();
                                if (at < now || at - now > 400000000L) at = now;
                                if (pendingOut >= 0 && pendingCodec == mc) {
                                    mc.releaseOutputBuffer(pendingOut, now);
                                    pendingOut = -1;
                                    pendingCodec = null;
                                }
                                mc.releaseOutputBuffer(index, at);
                                return;
                            }
                            // Вывод — следующим шагом того же потока: если декодер
                            // успел выдать пачку, до вывода дойдёт только последний.
                            boolean scheduled = pendingOut >= 0 && pendingCodec == mc;
                            if (scheduled) {
                                mc.releaseOutputBuffer(pendingOut, false);
                                skipped++;
                            }
                            pendingOut = index;
                            pendingCodec = mc;
                            // Уже поставленная задача заберёт последний кадр пачки.
                            if (!scheduled) handler.post(flushOut);
                        } catch (RuntimeException ignored) { }
                    }

                    @Override public void onError(MediaCodec mc, MediaCodec.CodecException e) {
                        // mc.getName() не звать: у освобождённого прежнего декодера он бросает
                        // IllegalStateException, и поток декодера упал бы из-за строки журнала.
                        Zhurnal.often("декодер ошибка " + e.getErrorCode(), "декодер "
                                + (mc == codec ? codecName : "прежний") + ": ошибка "
                                + e.getDiagnosticInfo() + (e.isRecoverable() ? ", восстановимая" : "") + " — сбрасываю", e);
                        // Сбрасывать декодер из его же обработчика нельзя — зависнет. Уходим в свой поток.
                        if (mc == codec) new Thread(() -> broken(myGen), "ryadom-video-reset").start();
                    }

                    @Override public void onOutputFormatChanged(MediaCodec mc, MediaFormat f) {
                        if (mc != codec || gen != myGen) return;
                        try {
                            width = f.getInteger(MediaFormat.KEY_WIDTH);
                            height = f.getInteger(MediaFormat.KEY_HEIGHT);
                        } catch (RuntimeException ignored) { }
                    }
                }, handler);
                c.configure(fmt, surface, null, 0);
                gen = myGen;
                outputs = new Outputs(isAv1);
                freeIn.clear();
                codec = c;
                c.start();
                av1 = isAv1;
                if (isAv1) seq = s;
                else {
                    sps = s;
                    pps = p;
                }
                String k = isAv1 ? "AV1" : "H.264";
                // Смена кодека или декодера — в журнал; пересборка того же (новый SPS) — нет, она частая.
                if (!k.equals(kind) || !c.getName().equals(codecName))
                    Zhurnal.w("декодер: " + k + " " + c.getName() + ", " + w + "×" + h + (ll ? ", низкая задержка" : ""));
                kind = k;
                width = w;
                height = h;
                lowLatency = ll;
                codecName = c.getName();
                return true;
            } catch (IOException | RuntimeException e) {
                Zhurnal.often("декодер сборка " + isAv1 + attempt, "декодер: " + (isAv1 ? "AV1" : "H.264") + " " + w + "×" + h
                        + " не собрался (попытка " + (attempt + 1) + ")", e);
                if (codec != null) detachLocked();
                if (c != null) {
                    try { c.release(); } catch (RuntimeException ignored) { }
                }
            }
        }
        return false;
    }

    /** Звать ли AV1: есть аппаратный декодер и он ещё не подвёл за этот запуск. */
    static boolean av1Usable() { return !av1Broken && av1Decoder() != null; }

    private static String av1Decoder() {
        String n = av1Name;
        if (n == null) {
            n = findAv1();
            av1Name = n;
        }
        return n.isEmpty() ? null : n;
    }

    private static String findAv1() {
        try {
            for (MediaCodecInfo i : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (i.isEncoder()) continue;
                for (String t : i.getSupportedTypes()) {
                    if (t.equalsIgnoreCase(MIME_AV1) && hardware(i)) return i.getName();
                }
            }
        } catch (RuntimeException ignored) { }
        return "";
    }

    /**
     * С 10-й версии система сама говорит, аппаратный ли декодер. Раньше — по имени:
     * программные у Google называются OMX.google.* и c2.android.*.
     */
    private static boolean hardware(MediaCodecInfo i) {
        if (Build.VERSION.SDK_INT >= 29) return i.isHardwareAccelerated();
        String n = i.getName().toLowerCase(Locale.ROOT);
        return !n.startsWith("omx.google.") && !n.startsWith("c2.android.");
    }
}
