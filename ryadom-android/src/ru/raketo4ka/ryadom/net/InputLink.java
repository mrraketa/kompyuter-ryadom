package ru.raketo4ka.ryadom.net;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Ввод: /ws, текстовые команды в виде строки запроса («c=k&b=l»). В одном
 * сообщении можно слать несколько команд через перевод строки — так и делаем,
 * когда их накопилось больше одной. Сдвиги мыши копятся в Cursor и уходят раз
 * в 8 или 12 мс с номером; компьютер присылает «p x y ширина высота номер» и раз в
 * секунду ping — на него Ws сам отвечает pong.
 *
 * Геймпад — здесь же, двоичными сообщениями: телефон шлёт состояние (B0) и
 * просьбу сменить режим (B3), компьютер — моторы (B1) и режим (B2). Старая
 * программа двоичное на этом канале пропускает, поэтому версию не спрашиваем.
 *
 * B4 1 / B4 0 — на экране телефона сенсорный геймпад / убран. Пока он есть,
 * компьютер держит режим игры: из кнопок на стекле мышь не нужна никому.
 */
public final class InputLink extends Link {
    public interface Listener { void onCursor(); }

    /** Геймпад: что прислал компьютер. Зовётся в потоке канала. */
    public interface PadListener {
        /** Моторы 0..255: large — левый, тяжёлый; small — правый, лёгкий. 0, 0 — стоп. */
        void onRumble(int large, int small);

        /** Режим: 0 — геймпад водит мышь, 1 — компьютер видит Xbox. auto — сменил сам компьютер. */
        void onPadMode(int mode, boolean auto);
    }

    /** Кадры геймпада — не чаще раза в 4 мс: стик шлёт события сотнями в секунду. */
    static final long PAD_GAP_NS = 4_000_000L;
    private static final byte[] PAD_TOGGLE = { (byte) 0xB3, 1 };
    private static final byte[] GAME_ON = { (byte) 0xB4, 1 }, GAME_OFF = { (byte) 0xB4, 0 };

    private final Object work = new Object();
    private boolean movePending;
    private volatile int displayHz;

    public void setDisplayRate(float hz) {
        int next = Float.isFinite(hz) && hz > 0 ? Math.round(hz) : 0;
        if (displayHz == next) return;
        displayHz = next;
        motion.reset();
    }

    private boolean fastRoute() { return localMoves && displayHz >= 90; }
    private final StreamPolicy.Motion motion = new StreamPolicy.Motion();
    private volatile boolean localMoves;
    public final Cursor cursor = new Cursor(this::wakeMove);

    private void wakeMove() {
        synchronized (work) {
            movePending = true;
            work.notifyAll();
        }
    }

    private void enqueue(String text) {
        Ws target = ws();
        if (target != null && q.offer(new Command(text, target, diagnostics ? System.nanoTime() : 0)))
            synchronized (work) { work.notifyAll(); }
    }

    // Движение после простоя отправляем сразу. При перетаскивании объединяем
    // сдвиги до 12 мс, нажатия будят поток сразу. Не берём замок Cursor под work.
    private boolean awaitWork(long lastMoveNs) throws InterruptedException {
        synchronized (work) {
            while (!isStopped() && q.isEmpty()) {
                if (!movePending) { work.wait(); continue; }
                // Не брать монитор Cursor под work: пробуждение движения идёт в обратном порядке.
                long now = System.nanoTime();
                long interval = motion.interval(now, fastRoute());
                long left = interval - (now - lastMoveNs);
                if (lastMoveNs == 0 || left <= 0) {
                    movePending = false;
                    return lastMoveNs != 0 && interval == 8_000_000L;
                }
                work.wait(left / 1_000_000L, (int) (left % 1_000_000L));
            }
            movePending = false;
            return false; // Команда не ждёт следующего тика мыши.
        }
    }
    /** Предел одного сообщения с запасом: компьютер рвёт канал на сообщении длиннее 16384 байт. */
    static final int MAX_MSG = 12000;
    private static final class Command {
        final String text;
        final Ws target;
        final long at;
        Command(String value, Ws target, long at) { this.text = value; this.target = target; this.at = at; }
    }
    private final LinkedBlockingQueue<Command> q = new LinkedBlockingQueue<>(512);
    public volatile boolean diagnostics;
    private int queueMax, writeMax, samples, moveCount, quickCount;
    private synchronized void note(long queued, long start, long end, boolean move, boolean quick) {
        if (move) {
            moveCount++;
            if (quick) quickCount++;
        }
        if (queued != 0) queueMax = Math.max(queueMax, (int)((start - queued) / 1000));
        writeMax = Math.max(writeMax, (int)((end - start) / 1000));
        samples++;
    }
    public synchronized String takeTiming() {
        if (samples == 0) return "";
        String timing = " | ввод пакетов " + samples + " очередь команд≤" + queueMax + "мкс запись≤" + writeMax + "мкс";
        if (moveCount > 0) timing += " экран " + displayHz + "Гц движений " + moveCount + " при 8мс " + quickCount;
        samples = queueMax = writeMax = moveCount = quickCount = 0;
        return timing;
    }
    private volatile Listener listener;
    private volatile PadListener padListener;
    private volatile Thread writer, padWriter;
    public volatile long sent, cursorMsgs, lastSeqEcho = -1, padSent;
    // Геймпад: последнее ещё не отправленное состояние (старое затирается новым — очередь
    // из устаревших положений стика только добавила бы задержку) и служебные сообщения
    // (B3, B4) — эти очередью: «сменить режим» и «сенсорный геймпад убран» терять нельзя.
    private final Object padLk = new Object();
    private byte[] padNext;
    private final ArrayDeque<byte[]> padCtl = new ArrayDeque<>();
    // Сенсорный геймпад на экране (B4). Помним сами: после переподключения компьютер
    // его не знает, и повторить должен канал, а не тот, кто его включал.
    private volatile boolean game;

    // Что компьютер мог получить нажатым (П-2): «b=l» — кнопка мыши, «k=16» — клавиша.
    // Значение — 0, пока держим, иначе когда ушло отпускание. Отпускание, отданное в
    // уже мёртвый канал, пропадает (запись в сокет проходит, а до компьютера не доходит),
    // поэтому при обрыве долг — всё, что держали или отпустили за последние HELD_MS:
    // после подъёма канала это отпускаем первым делом. Лишнее отпускание безвредно.
    static final long HELD_MS = 20000;
    private final Object heldLk = new Object();
    private final Map<String, Long> held = new HashMap<>();
    private final Set<String> owed = new LinkedHashSet<>();
    // Геймпад так же: последний ушедший кадр не «всё отпущено» или отпустили недавно.
    private byte[] padSentLast;
    private long padFreeAt;
    private boolean padOwed;

    public InputLink(Session s) { super(s, "input"); }

    public void setListener(Listener l) { listener = l; }

    public void setPadListener(PadListener l) { padListener = l; }

    @Override protected String path() { return "/ws"; }

    @Override public synchronized void start() {
        super.start();
        if (writer == null) {
            writer = new Thread(this::writeLoop, "ryadom-input-send");
            writer.setDaemon(true);
            writer.start();
        }
        if (padWriter == null) {
            padWriter = new Thread(this::padLoop, "ryadom-pad-send");
            padWriter.setDaemon(true);
            padWriter.start();
        }
    }

    @Override protected void onOpen(Ws w) {
        cursor.resetSeq();
        motion.reset();
        Url route = liveAddress();
        localMoves = route != null && !route.tls && route.privateV4();
        q.clear();
        // Сначала отпустить то, что могло остаться зажатым после обрыва (П-2).
        byte[] padFree = null;
        synchronized (heldLk) {
            for (String it : owed) enqueue(releaseOf(it));
            owed.clear();
            if (padOwed && padSentLast != null) padFree = neutral(padSentLast);
            padOwed = false;
        }
        if (padFree != null) ctl(padFree);
        if (game) ctl(GAME_ON);
    }

    @Override protected void onClosed() {
        q.clear();
        long now = Net.now();
        synchronized (heldLk) {
            for (Map.Entry<String, Long> e : held.entrySet()) {
                long at = e.getValue();
                if (at == 0 || now - at < HELD_MS) owed.add(e.getKey());
            }
            held.clear();
            if (padSentLast != null && (!isNeutral(padSentLast) || now - padFreeAt < HELD_MS)) padOwed = true;
        }
        synchronized (padLk) {
            padNext = null;
            padCtl.clear();
        }
        // Остановить моторы некому, кроме нас: компьютер на оборванном канале не пришлёт «0, 0».
        PadListener pl = padListener;
        if (pl != null) pl.onRumble(0, 0);
    }

    @Override protected void onMessage(Ws w, Ws.Msg m) throws IOException {
        if (!m.text) {
            onBinary(m.data);
            return;
        }
        String s = m.str();
        if (s.startsWith("p ")) {
            String[] a = s.split(" ");
            if (a.length < 5) return;
            try {
                double x = Double.parseDouble(a[1]), y = Double.parseDouble(a[2]);
                int sw = Integer.parseInt(a[3]), sh = Integer.parseInt(a[4]);
                int sq = a.length > 5 ? Integer.parseInt(a[5]) : -1;
                // На старых ПК нет флага видимости. Там оставляем прежнее поведение.
                cursor.onServer(x, y, sw, sh, sq, a.length < 7 || !"0".equals(a[6]),
                        a.length >= 8 && "i".equals(a[7]));
                cursorMsgs++;
                lastSeqEcho = sq;
                if (fastRoute()) motion.ack(sq, System.nanoTime());
            } catch (NumberFormatException ignored) {
                return;
            }
            Listener l = listener;
            if (l != null) l.onCursor();
        }
    }

    /** B1 — моторы, B2 — режим геймпада. Остальное (и чужие версии) пропускаем. */
    private void onBinary(byte[] d) {
        PadListener pl = padListener;
        if (pl == null || d.length < 3) return;
        int t = d[0] & 0xFF;
        if (t == 0xB1) pl.onRumble(d[1] & 0xFF, d[2] & 0xFF);
        else if (t == 0xB2) pl.onPadMode(d[1] & 0xFF, d[2] == 0);
    }

    /**
     * Состояние геймпада (14 байт, см. Gamepad.frame). Уходит последнее: если прежнее
     * ещё ждёт отправки, оно заменяется. Пока канала нет — теряется, как и команды.
     */
    public void pad(byte[] frame) {
        if (!isUp()) return;
        synchronized (padLk) {
            padNext = frame;
            padLk.notifyAll();
        }
    }

    /** Попросить компьютер сменить режим геймпада: игра ↔ мышь. Ответит сообщением B2. */
    public void padToggle() {
        if (!isUp()) return;
        ctl(PAD_TOGGLE);
    }

    /**
     * Сенсорный геймпад показан / убран (B4). Уходит раньше кадра состояния, поставленного
     * следом: «убран», потом «всё отпущено». Запоминается и повторяется после переподключения.
     */
    public void padGame(boolean on) {
        if (game == on) return;
        game = on;
        if (isUp()) ctl(on ? GAME_ON : GAME_OFF);
    }

    /** Как padGame(false), но сразу, в потоке вызова (не главном!) — перед закрытием просмотра. */
    public void padGameOffNow() {
        if (!game) return;
        game = false;
        synchronized (padLk) { padCtl.clear(); }
        if (isUp() && send(GAME_OFF)) padSent++;
    }

    private void ctl(byte[] m) {
        synchronized (padLk) {
            padCtl.add(m);
            padLk.notifyAll();
        }
    }

    /**
     * Отправить кадр сразу, в потоке вызова (не главном!). Для «всё отпущено» перед
     * закрытием просмотра: через очередь он не успел бы уйти до разрыва канала.
     */
    public void padNow(byte[] frame) {
        synchronized (padLk) { padNext = null; }
        if (isUp() && send(frame)) {
            padSent++;
            padSentOk(frame);
        }
    }

    /** Ушёл кадр состояния геймпада (B0) — помним, держат ли что-то. */
    private void padSentOk(byte[] f) {
        if (f.length < 3 || (f[0] & 0xFF) != 0xB0) return;
        synchronized (heldLk) {
            if (isNeutral(f) && padSentLast != null && !isNeutral(padSentLast)) padFreeAt = Net.now();
            padSentLast = f;
        }
    }

    /** Кадр B0 без нажатий: после типа и номера — одни нули (как Gamepad.NEUTRAL). */
    static boolean isNeutral(byte[] f) {
        for (int i = 2; i < f.length; i++) if (f[i] != 0) return false;
        return true;
    }

    /** «Всё отпущено» в формате кадра f: тот же тип и номер, остальное — нули. */
    static byte[] neutral(byte[] f) {
        byte[] n = new byte[f.length];
        n[0] = f[0];
        if (f.length > 1) n[1] = f[1];
        return n;
    }

    private void padLoop() {
        long last = System.nanoTime() - PAD_GAP_NS;
        try {
            while (!isStopped()) {
                byte[] f;
                synchronized (padLk) {
                    while (true) {
                        if (isStopped()) return;
                        if (!padCtl.isEmpty()) {
                            f = padCtl.poll();
                            break;
                        }
                        if (padNext == null) {
                            padLk.wait();
                            continue;
                        }
                        long left = last + PAD_GAP_NS - System.nanoTime();
                        if (left <= 0) {
                            f = padNext;
                            padNext = null;
                            break;
                        }
                        padLk.wait(left / 1_000_000L, (int) (left % 1_000_000L));
                    }
                }
                if (send(f)) {
                    padSent++;
                    padSentOk(f);
                }
                last = System.nanoTime();
            }
        } catch (InterruptedException e) {
            // stop() — выходим.
        }
    }

    /** Команда ввода. Пока канала нет — теряется: слать клик через секунду после касания хуже. */
    public void cmd(String c) {
        if (!isUp()) return;
        enqueue(c);
    }

    private void writeLoop() {
        StringBuilder b = new StringBuilder();
        long lastMoveNs = 0;
        while (!isStopped()) {
            boolean quick;
            try { quick = awaitWork(lastMoveNs); }
            catch (InterruptedException e) { return; }
            if (isStopped()) return;
            Command first = q.poll();
            Ws target = ws();
            if (first != null && first.target != target) first = null;
            b.setLength(0);
            // Сначала накопленный сдвиг: он был сделан раньше, чем команды после него.
            String mv = cursor.takeMove();
            if (mv != null) {
                b.append(mv);
                lastMoveNs = System.nanoTime();
                if (fastRoute()) motion.sent(cursor.seq(), lastMoveNs);
            }
            if (first != null) {
                if (b.length() > 0) b.append('\n');
                b.append(first.text);
                // Проверяем ДО добавления: раньше хвостовая команда могла вытолкнуть
                // сообщение за предел. Команды — только ASCII (%XX), символ = байт.
                Command more;
                while ((more = q.peek()) != null && more.target == target && b.length() + 1 + more.text.length() <= MAX_MSG) {
                    if (!q.remove(more)) break;
                    b.append('\n').append(more.text);
                }
            }
            if (b.length() == 0) continue;
            String m = b.toString();
            long at = diagnostics ? System.nanoTime() : 0;
            if (send(m, target)) {
                if (at != 0) note(first == null ? 0 : first.at, at, System.nanoTime(), mv != null, quick);
                sent++;
                track(m);
            }
        }
    }

    /**
     * Нажатие или отпускание, которое держится: «c=d&b=l» → «b=l», «c=kd&k=16» → «k=16»;
     * down[0] — нажатие. Щелчок, колесо, сочетание и прочее не держатся — null.
     */
    static String heldItem(String c, boolean[] down) {
        String cmd = null, b = null, k = null;
        for (String p : c.split("&")) {
            if (p.startsWith("c=")) cmd = p.substring(2);
            else if (p.startsWith("b=")) b = p;
            else if (p.startsWith("k=")) k = p;
        }
        if (cmd == null) return null;
        switch (cmd) {
            case "d": down[0] = true; return b;
            case "u": down[0] = false; return b;
            case "kd": down[0] = true; return k;
            case "ku": down[0] = false; return k;
            default: return null;
        }
    }

    /** Команда, отпускающая item: «b=l» → «c=u&b=l», «k=16» → «c=ku&k=16». */
    static String releaseOf(String item) {
        return (item.startsWith("k=") ? "c=ku&" : "c=u&") + item;
    }

    /** Ушедшее сообщение (команды через перевод строки): отметить нажатое и отпущенное. */
    private void track(String m) {
        boolean[] down = new boolean[1];
        long now = Net.now();
        synchronized (heldLk) {
            for (String c : m.split("\n")) {
                String it = heldItem(c, down);
                if (it == null) continue;
                if (down[0]) held.put(it, 0L);
                else if (held.containsKey(it)) held.put(it, now);
            }
        }
    }

    /**
     * Отпустить всё, что держим, через очередь: свернули приложение или окно потеряло
     * фокус — отпускания от пальцев и клавиш уже не придут. Канала нет — отпустим,
     * когда он поднимется.
     */
    public void releaseAll() {
        List<String> rel = new ArrayList<>();
        synchronized (heldLk) {
            for (Map.Entry<String, Long> e : held.entrySet()) if (e.getValue() == 0) rel.add(e.getKey());
            if (!isUp()) {
                owed.addAll(rel);
                return;
            }
        }
        for (String it : rel) enqueue(releaseOf(it));
    }

    /**
     * Перед закрытием просмотра — сразу, в потоке вызова (не главном!): через очередь
     * отпускание не успело бы уйти до разрыва. Возвращает то, что отпустить не удалось
     * (канала нет): это отдают следующему каналу ввода того же компьютера (owe).
     */
    public Set<String> releaseAllNow() {
        Set<String> rel = new LinkedHashSet<>();
        synchronized (heldLk) {
            for (Map.Entry<String, Long> e : held.entrySet()) if (e.getValue() == 0) rel.add(e.getKey());
            rel.addAll(owed);
            owed.clear();
        }
        if (rel.isEmpty()) return rel;
        StringBuilder b = new StringBuilder();
        for (String it : rel) b.append(b.length() > 0 ? "\n" : "").append(releaseOf(it));
        String m = b.toString();
        if (isUp() && send(m)) {
            track(m);
            rel.clear();
        }
        return rel;
    }

    /** Долг отпусканий от прежнего канала ввода: уйдёт первым, как только этот поднимется. */
    public void owe(Collection<String> items) {
        if (items == null || items.isEmpty()) return;
        synchronized (heldLk) {
            if (!isUp()) {
                owed.addAll(items);
                return;
            }
        }
        for (String it : items) enqueue(releaseOf(it));
    }

    @Override public void stop() {
        super.stop();
        Thread t = writer;
        if (t != null) t.interrupt();
        Thread p = padWriter;
        if (p != null) p.interrupt();
    }
}
