package ru.raketo4ka.ryadom.net;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Курсор рисует приложение, а не картинка: он идёт за пальцем сразу, без
 * ожидания кадра. Настоящее место приходит с компьютера по каналу ввода
 * («p x y ширина высота номер») с опозданием на всю дорогу. У каждого нашего
 * сдвига есть номер; компьютер возвращает номер последнего учтённого, и к
 * пришедшему месту прибавляем только ещё не учтённые сдвиги. Остаток
 * расхождения догоняем плавно — ровно как на странице программы.
 */
public final class Cursor {
    private final Runnable moveReady;
    public Cursor() { this(null); }
    Cursor(Runnable moveReady) { this.moveReady = moveReady; }
    private double curX, curY, tgtX, tgtY;
    // Последняя подтверждённая позиция Windows до локального предсказания.
    private double serverX, serverY;
    public synchronized double serverX() { return serverX; }
    public synchronized double serverY() { return serverY; }
    public synchronized boolean shouldDrawServer(int mode, boolean separate) {
        return separate && known && systemVisible && (mode == PC || mode == BOTH);
    }
    private int scrW, scrH;
    private boolean tiles;
    private boolean known;
    private boolean systemVisible = true;
    private boolean textPointer;
    // В игре и плеере Windows может убрать указатель. Во время управления
    // пальцем оставляем локальный ориентир, а в покое не закрываем видео.
    private long phoneUntil;
    public synchronized void phoneGesture(long now) {
        phoneUntil = now + 4000;
    }
    public synchronized long phoneHintMs(int mode, long now) {
        if (!known || systemVisible || (mode != PHONE && mode != BOTH)) return 0;
        return Math.max(0L, phoneUntil - now);
    }
    public synchronized boolean isText() { return textPointer; }

    /** Отрисовка независима от координат, жестов и подтверждения движений. */
    public static final int PHONE = 0, PC = 1, BOTH = 2;

    // Меняется только источник видео. «ПК» и «Оба» используют один и тот же поток.
    static int capture(int mode) {
        return mode == PHONE ? 0 : mode == PC || mode == BOTH ? 1 : -1;
    }

    public synchronized boolean shouldDraw(int mode) {
        return known && systemVisible && (mode == PHONE || mode == BOTH);
    }
    /** Накопитель сдвигов, ещё не отправленных (дробные остатки тоже здесь). */
    private double dx, dy;
    private int mseq;
    private final ArrayDeque<int[]> pend = new ArrayDeque<>();

    public synchronized int scrW() { return scrW; }

    public synchronized int scrH() { return scrH; }

    public synchronized double x() { return curX; }

    public synchronized double y() { return curY; }

    public synchronized boolean known() { return known; }

    public synchronized int seq() { return mseq; }

    public synchronized int pending() { return pend.size(); }

    /**
     * В запасном режиме (плитки jpeg) система координат — размер присланной
     * картинки, а не настоящий экран. Тогда пришедшее место переводим в неё.
     */
    public synchronized void setScreen(int w, int h, boolean tilesMode) {
        if (w <= 0 || h <= 0) return;
        if (scrW > 0 && (w != scrW || h != scrH)) {
            serverX = serverX * w / scrW;
            serverY = serverY * h / scrH;
            curX = curX * w / scrW;
            curY = curY * h / scrH;
            tgtX = tgtX * w / scrW;
            tgtY = tgtY * h / scrH;
        }
        scrW = w;
        scrH = h;
        tiles = tilesMode;
    }

    /** Ответ компьютера: где курсор и какой наш сдвиг последним учтён (s < 0 — номера нет). */
    public void onServer(double x, double y, int w, int h, int s) {
        onServer(x, y, w, h, s, true);
    }

    public void onServer(double x, double y, int w, int h, int s, boolean visible) {
        onServer(x, y, w, h, s, visible, false);
    }

    public synchronized void onServer(double x, double y, int w, int h, int s, boolean visible, boolean text) {
        systemVisible = visible;
        textPointer = visible && text;
        if (w > 0) {
            if (scrW == 0 || !tiles) {
                scrW = w;
                scrH = h;
            } else {
                x = x * scrW / w;
                y = y * scrH / h;
            }
        }
        serverX = clamp(x, scrW);
        serverY = clamp(y, scrH);
        double nx = x, ny = y;
        if (s >= 0) {
            while (!pend.isEmpty() && seqLe(pend.peekFirst()[0], s)) pend.pollFirst();
            for (Iterator<int[]> it = pend.iterator(); it.hasNext(); ) {
                int[] p = it.next();
                nx += p[1];
                ny += p[2];
            }
            nx += dx;
            ny += dy;
        } else pend.clear();
        tgtX = clamp(nx, scrW);
        tgtY = clamp(ny, scrH);
        if (!known) {
            curX = tgtX;
            curY = tgtY;
            known = true;
        }
    }

    /** Номера идут по кругу int — сравниваем с учётом переполнения. */
    private static boolean seqLe(int a, int b) { return a - b <= 0; }

    private static double clamp(double v, int max) {
        if (max <= 0) return v;
        return Math.max(0, Math.min(max - 1, v));
    }

    /** Сдвиг пальцем (режим «Трекпад»): курсор идёт сразу, сдвиг копится до отправки. */
    public synchronized void move(double mx, double my) {
        boolean idle = Math.round(dx) == 0 && Math.round(dy) == 0;
        dx += mx;
        dy += my;
        if (idle && moveReady != null && (Math.round(dx) != 0 || Math.round(dy) != 0))
            moveReady.run();
        if (scrW <= 0) return;
        // Палец сразу сдвигает обе точки на одинаковое расстояние.
        // Поправку от ПК добавляет только step(), даже пока палец движется.
        tgtX = clamp(tgtX + mx, scrW);
        tgtY = clamp(tgtY + my, scrH);
        curX = clamp(curX + mx, scrW);
        curY = clamp(curY + my, scrH);
    }

    /** Режим «Касание»: курсор встал туда, куда ткнули. */
    public synchronized void setAbs(double x, double y) {
        tgtX = curX = clamp(x, scrW);
        tgtY = curY = clamp(y, scrH);
        known = true;
    }

    /**
     * Раз в 12 мс: целые пиксели накопителя уходят командой с номером,
     * дробный остаток остаётся — иначе округление копится и наш курсор
     * медленно уползает от настоящего.
     */
    public synchronized String takeMove() {
        if (dx == 0 && dy == 0) return null;
        long sx = Math.round(dx), sy = Math.round(dy);
        if (sx == 0 && sy == 0) return null;
        dx -= sx;
        dy -= sy;
        mseq++;
        pend.addLast(new int[] { mseq, (int) sx, (int) sy });
        if (pend.size() > 240) pend.pollFirst();
        return "c=m&x=" + sx + "&y=" + sy + "&s=" + mseq;
    }

    /** Плавно догнать цель. true — ещё едем, нужен следующий кадр. */
    public synchronized boolean step(double dtMs) {
        double ex = tgtX - curX, ey = tgtY - curY;
        if (Math.abs(ex) < 0.4 && Math.abs(ey) < 0.4) {
            curX = tgtX;
            curY = tgtY;
            return false;
        }
        double k = 1 - Math.exp(-Math.min(64, dtMs) / 45.0);
        curX += ex * k;
        curY += ey * k;
        return true;
    }

    /** Разрыв связи: старые номера больше ничего не значат. */
    public synchronized void resetSeq() {
        phoneUntil = 0;
        textPointer = false;
        pend.clear();
        dx = 0;
        dy = 0;
    }
}
