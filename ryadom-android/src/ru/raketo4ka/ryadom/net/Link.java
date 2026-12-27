package ru.raketo4ka.ryadom.net;

import java.io.IOException;

/**
 * Один канал WebSocket со своим потоком: открыть, читать, при обрыве ждать
 * две секунды и открыть снова. Живость проверяем сами: раз в 3 с шлём ping,
 * и если 10 с с той стороны не пришло ничего (ни данных, ни pong) — рвём и
 * переподключаемся. Иначе «повисший» Wi-Fi держал бы мёртвый канал минутами.
 */
public abstract class Link {
    public static final int RETRY_MS = 2000;
    static final int PING_MS = 3000;
    static final int DEAD_MS = 10000;

    protected final Session ses;
    private final String name;
    private volatile Ws ws;
    private volatile boolean stopped;
    private volatile boolean up;
    private volatile long openedGeneration;
    private Net.Dial dial; // под монитором ses
    private volatile Url openedOn;

    /** Только адрес открытого канала. Следующая попытка подключения может идти другим путём. */
    public final Url liveAddress() { return isUp() && !stopped ? openedOn : null; }
    private volatile boolean retry = true;
    private Thread th;
    private final Object sleepLk = new Object();
    private volatile long lastPing, openedAt;
    public volatile String lastError = "";
    public volatile int opens;
    // Почему канал закрыли мы сами (таймер живости, сторож, переоткрытие): иначе в
    // lastError попадало бы «Socket closed» из оборванного чтения, а не причина (Т-6).
    private volatile String closeWhy;

    protected Link(Session ses, String name) {
        this.ses = ses;
        this.name = name;
    }

    protected abstract String path();

    /** Канал открылся — можно слать первые сообщения. */
    protected void onOpen(Ws w) throws IOException { }

    protected abstract void onMessage(Ws w, Ws.Msg m) throws IOException;

    /** Канал закрылся (любой причиной). Вызывается в потоке канала. */
    protected void onClosed() { }

    /**
     * Считать ли неудачу открытия этого канала поводом перейти на другой адрес.
     * Необязательный канал (микрофон) у старой программы не откроется никогда —
     * из-за него сеанс не должен уходить с рабочего адреса.
     */
    protected boolean steersAddress() { return true; }

    public boolean isUp() { return !stopped && up && openedGeneration == ses.generation; }

    public boolean isStopped() { return stopped; }

    public Ws ws() { return isUp() ? ws : null; }

    public synchronized void start() {
        if (th != null) return;
        stopped = false;
        th = new Thread(this::loop, "ryadom-" + name);
        th.setDaemon(true);
        th.start();
    }

    /** Больше не переподключаться (например, звук выключен на компьютере). */
    protected void noRetry() { retry = false; }

    private void loop() {
        int misses = 0;
        long previous = -1;
        while (!stopped) {
            boolean wasUp = false;
            Ws w = null;
            Url at;
            long round;
            Net.Dial attempt = new Net.Dial();
            synchronized (ses) {
                if (stopped) break;
                round = ses.generation;
                if (round != previous) misses = 0;
                previous = round;
                at = ses.attempt(this, misses);
                dial = at == null ? null : attempt;
            }
            if (at == null) {
                nap(RETRY_MS, round);
                continue;
            }
            closeWhy = null;
            try {
                w = Ws.open(at, path(), ses.token(), ses.openTimeout(at, misses), attempt);
                w.setReadTimeout(15000);
                synchronized (ses) {
                    if (stopped || round != ses.generation) continue;
                    misses = 0;
                    openedAt = lastPing = Net.now();
                    ws = w;
                    opens++;
                    closeWhy = null;
                    openedOn = at;
                    openedGeneration = round;
                    up = true;
                    wasUp = true;
                    Zhurnal.often("открыт " + name + " " + at, name + ": канал открыт, " + at);
                    ses.linkChanged(this);
                }
                onOpen(w);
                while (!stopped && round == ses.generation) {
                    Ws.Msg m = w.read();
                    if (!stopped && !w.isClosed() && round == ses.generation) onMessage(w, m);
                }
            } catch (AuthException e) {
                synchronized (ses) {
                    if (stopped || round != ses.generation) continue;
                    lastError = e.getMessage();
                    // Отказ на кабеле — сначала следующий адрес, а не «нужен код» (П-10).
                    boolean again = ses.retryAuth(at);
                    Zhurnal.often("отказ " + name + again + " " + at, name + ": компьютер не принял пропуск (401) на " + at
                            + (again ? " — пробую другой адрес" : " — нужен код"));
                    if (!again) {
                        stop(); // Будим и ожидающие ввода/звука потоки.
                        ses.authFailed(this);
                    }
                }
            } catch (IOException | RuntimeException e) {
                if (round != ses.generation) continue;
                String why = closeWhy;
                lastError = why != null ? why : String.valueOf(e.getMessage());
                closeWhy = null;
                // Наша же ошибка в коде — с трассой; обрыв сети — одной строкой.
                if (e instanceof RuntimeException)
                    Zhurnal.often("сбой " + name + " " + e.getClass().getName(), name + ": сбой в канале (" + at + ")", e);
                else if (!stopped)
                    Zhurnal.often((wasUp ? "обрыв " : "не открылся ") + name + " " + at + " " + oftenKey(lastError),
                            name + (wasUp ? ": обрыв — " : ": не открылся — ") + lastError + " (" + at + ")");
                if (!wasUp && w == null && steersAddress()) synchronized (ses) {
                    if (round == ses.generation) ses.connectFailed(this, at);
                }
            } finally {
                synchronized (ses) { dial = null; }
                if (w != null) w.close();
                ws = null;
                if (up) {
                    up = false;
                    ses.linkChanged(this);
                }
                try { onClosed(); } catch (RuntimeException ignored) { }
            }
            if (stopped || !retry) break;
            // Только что работавший канал пробуем поднять почти сразу, дальше — раз в 2 с.
            // Одна быстрая повторная попытка. При долгом обрыве не частим.
            if (!wasUp) misses++;
            boolean switched = at != ses.url();
            nap(wasUp || misses == 1 || (switched && misses == 2) ? 300 : RETRY_MS, round);
        }
    }

    Net.Dial networkChanged() {
        lastError = "";
        synchronized (sleepLk) { sleepLk.notifyAll(); }
        return dial;
    }

    private void nap(long ms, long round) {
        synchronized (sleepLk) {
            long end = Net.now() + ms;
            long left;
            while (!stopped && round == ses.generation && (left = end - Net.now()) > 0) {
                try { sleepLk.wait(left); } catch (InterruptedException e) { return; }
            }
        }
    }

    /** Порвать текущее соединение — поток сам откроет новое. */
    public void reconnect() {
        reconnect(ws);
    }

    /** За время ожидания канал мог открыться заново. Закрываем только прежний сокет. */
    public void reconnect(Ws expected) {
        if (expected != null && expected == ws) {
            closeWhy = "переоткрываю канал";
            expected.close();
        }
    }

    public void stop() {
        Net.Dial pending;
        Ws w;
        synchronized (ses) {
            stopped = true;
            w = ws;
            pending = dial;
        }
        if (w != null) w.close();
        else if (pending != null) pending.cancel(); // Ещё ждём ответа на открытие.
        synchronized (sleepLk) { sleepLk.notifyAll(); }
    }

    /** Зовётся таймером сеанса раз в полсекунды. */
    void keepAlive(long now) {
        Ws w = ws();
        if (w == null) return;
        if (now - w.lastHeard > DEAD_MS) {
            lastError = closeWhy = "нет ответа " + (DEAD_MS / 1000) + " с";
            w.close();
            return;
        }
        String why = starved(now);
        if (why != null) {
            lastError = closeWhy = why;
            w.close();
            return;
        }
        if (now - lastPing >= PING_MS) {
            // Запись занята (голос, кадр геймпада) — не ждём её, попробуем через полсекунды (Т-9).
            try { if (w.ping()) lastPing = now; } catch (IOException e) {
                closeWhy = "не отправилось: " + e.getMessage();
                w.close();
            }
        }
    }

    /**
     * Причина обрыва простыми словами — для строки под плашкой «Связь потеряна» (Т-6).
     * Пусто — сказать нечего. Неизвестную ошибку отдаём как есть, только короче.
     */
    public static String plain(String err) {
        if (err == null || err.isEmpty() || err.equals("null")) return "соединение оборвалось";
        // Ключ ПК не тот, что в QR (адрес своего сервера): текст уже для человека — целиком,
        // не обрезая и не путая с «сертификатом» ниже.
        if (err.startsWith(KeyMismatchException.TEXT)) return KeyMismatchException.TEXT;
        if (err.contains("Соединение с портом VPS есть")) return "Порт VPS ответил. Проверь связь ПК с VPS в диагностике бота.";
        if (err.contains("Ключ ПК проверен")) return "ПК ответил, но не завершил проверку приложения.";
        String e = err.toLowerCase(java.util.Locale.ROOT);
        if (e.contains("нужен код")) return "компьютер не принял пропуск";
        if (e.contains("отказал (403)")) return "компьютер отказал (403) — возможно, мешает роутер или прокси";
        if (e.startsWith("нет ответа")) return "компьютер не отвечает больше 10 с — слабый сигнал или сеть пропала";
        if (e.startsWith("нет кадров")) return "картинка с компьютера не идёт — переоткрываю";
        if (e.startsWith("переоткрываю")) return "переоткрываю канал";
        if (e.contains("кабель не подтвердился")) return "кабель не подтвердился";
        if (e.startsWith("компьютер ответил 503")) return "компьютер занят или перезапускается (ответ 503)";
        if (e.startsWith("компьютер ответил")) return err;
        if (e.contains("refused")) return "компьютер не пускает: программа закрыта или доступ выключен";
        // EHOSTUNREACH дома обычно значит, что ПК выключен (не ответил на ARP), а Wi‑Fi в порядке.
        if (e.contains("no route") || e.contains("host unreachable") || e.contains("ehostunreach"))
            return "компьютер недоступен — выключен или в другой сети";
        if (e.contains("unreachable")) return "сеть недоступна — нет Wi‑Fi или интернета";
        if (e.contains("resolve host") || e.contains("unknownhost") || e.contains("no address associated")
                || e.contains("адрес не найден")) return "адрес компьютера не найден";
        // Android (libcore) пишет срок ожидания так: «failed to connect to /адрес (port …) from /…
        // (port …) after 6000ms» — без «timed out». Отказ и «нет сети» с тем же началом разобраны выше.
        if (e.contains("timed out") || e.contains("timeout") || e.contains("failed to connect"))
            return "компьютер не отвечает — истёк срок ожидания";
        if (e.contains("certificate") || e.contains("ssl") || e.contains("handshake") || e.contains("сертификат"))
            return "защищённое соединение не установилось (сертификат)";
        if (e.contains("reset") || e.contains("broken pipe") || e.contains("closed") || e.contains("eof") || e.contains("закрыт")
                || e.contains("закрыл") || e.contains("оборвал") || e.contains("не отправилось")) return "соединение оборвалось";
        return err.length() > 80 ? err.substring(0, 80) + "…" : err;
    }

    /**
     * Причина для ключа частой записи журнала: простыми словами и без цифр. В неизвестном
     * тексте бывают случайный порт телефона и миллисекунды — с ними ключ каждый раз новый,
     * и «не чаще раза в минуту» не срабатывает.
     */
    public static String oftenKey(String err) { return plain(err).replaceAll("\\d+", "#"); }

    /**
     * Канал жив (pong идёт), но по делу с той стороны ничего нет — причина его
     * переоткрыть; null — всё в порядке. Таймер сеанса, раз в полсекунды.
     */
    protected String starved(long now) { return null; }

    /** Когда открыт текущий канал (Net.now — монотонные часы, Т-8). */
    protected long openedAt() { return openedAt; }

    /** Двоичное сообщение (геймпад на канале ввода). Ошибка — канал рвём, поток откроет новый. */
    protected boolean send(byte[] b) {
        Ws w = ws();
        if (w == null) return false;
        try {
            w.sendBinary(b);
            return true;
        } catch (IOException e) {
            closeWhy = "не отправилось: " + e.getMessage();
            w.close();
            return false;
        }
    }

    protected boolean send(String s) { return send(s, ws()); }
    protected boolean send(String s, Ws w) {
        if (w == null || w != ws()) return false;
        try {
            w.sendText(s);
            return true;
        } catch (IOException e) {
            closeWhy = "не отправилось: " + e.getMessage();
            w.close();
            return false;
        }
    }
}
