package ru.raketo4ka.ryadom.net;

/**
 * Кадр быстрого видео с канала /wsv?v=h264[,av1]:
 * [тип][ключевой 0/1][vx][vy][vw][vh][sw][sh] (по 16 бит, старший байт первым).
 * Тип 0xA2 — дальше один кадр H.264 в виде Annex B (стартовые коды 00 00 01);
 * ключевой несёт перед собой SPS и PPS — сервер режет поток так, что они попадают
 * в тот же кусок. Тип 0xA6 — одна «временная единица» AV1: OBU с полем длины,
 * первым идёт разделитель; в ключевой входит заголовок последовательности.
 * vx..vh — какой кусок экрана компьютера в кадре, sw×sh — размер всего экрана.
 * С 20.10.2026, если просили (&t=1): во втором байте бит 2, в 14..17 — время выхода
 * кадра из кодера по часам компьютера (u32 LE, мс), данные с 18 — для плавного показа.
 */
public final class Frame {
    public static final int HEAD = 14;
    public static final int H264 = 0xA2, AV1 = 0xA6;
    public boolean key;
    /** Кадр AV1, а не H.264: кодек может смениться посреди соединения. */
    public boolean av1;
    public int vx, vy, vw, vh, sw, sh;
    /** Время кадра по часам компьютера, мс (u32), или −1 — сервер его не прислал. */
    public long ts = -1;
    /** Когда кадр пришёл (System.nanoTime). */
    public long recvNs;
    public byte[] buf;
    public int off, len;

    public static Frame parse(byte[] b) {
        return b == null ? null : parse(b, b.length);
    }

    static Frame parse(byte[] b, int size) {
        if (size < HEAD || size > b.length) return null;
        int t = b[0] & 0xFF;
        if (t != H264 && t != AV1) return null;
        Frame f = new Frame();
        f.av1 = t == AV1;
        f.key = (b[1] & 1) != 0;
        f.vx = u16(b, 2);
        f.vy = u16(b, 4);
        f.vw = u16(b, 6);
        f.vh = u16(b, 8);
        f.sw = u16(b, 10);
        f.sh = u16(b, 12);
        f.buf = b;
        f.off = HEAD;
        if ((b[1] & 2) != 0 && size >= HEAD + 4) {
            f.ts = (b[14] & 0xFFL) | ((b[15] & 0xFFL) << 8) | ((b[16] & 0xFFL) << 16) | ((b[17] & 0xFFL) << 24);
            f.off = HEAD + 4;
        }
        f.len = size - f.off;
        return f;
    }

    static int u16(byte[] b, int o) { return ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF); }

    /**
     * Запасной путь, когда на компьютере не завёлся кодер: плитки jpeg.
     * [0xA1][колонок][строк][W 16][H 16][n], дальше n раз: [номер][длина 24][jpeg].
     * n = 0 — весь кадр одним jpeg сразу после заголовка.
     */
    public static final class Tiles {
        public int tc, tr, w, h, n;
        public int[] idx, off, len;
        public byte[] buf;

        public static Tiles parse(byte[] b) {
            if (b == null || b.length < 8 || (b[0] & 0xFF) != 0xA1) return null;
            Tiles t = new Tiles();
            t.buf = b;
            t.tc = b[1] & 0xFF;
            t.tr = b[2] & 0xFF;
            t.w = u16(b, 3);
            t.h = u16(b, 5);
            t.n = b[7] & 0xFF;
            if (t.n == 0) {
                t.idx = new int[] { -1 };
                t.off = new int[] { 8 };
                t.len = new int[] { b.length - 8 };
                return t;
            }
            t.idx = new int[t.n];
            t.off = new int[t.n];
            t.len = new int[t.n];
            int o = 8;
            for (int k = 0; k < t.n; k++) {
                if (o + 4 > b.length) return null;
                t.idx[k] = b[o] & 0xFF;
                int l = ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
                o += 4;
                if (o + l > b.length) return null;
                t.off[k] = o;
                t.len[k] = l;
                o += l;
            }
            return t;
        }

        /** Левый верхний угол плитки в пикселях кадра — так же, как считает страница. */
        public int tileX(int i) { return (int) ((long) (i % tc) * w / tc); }

        public int tileY(int i) { return (int) ((long) (i / tc) * h / tr); }
    }

    /** Пакет звука: [0xA3][время мс u32 LE][Opus 20 мс]. Возвращает смещение Opus или -1. */
    public static int audioOffset(byte[] b) {
        if (b == null || b.length < 6 || (b[0] & 0xFF) != 0xA3) return -1;
        return 5;
    }

    public static long audioTs(byte[] b) {
        return (b[1] & 0xFFL) | ((b[2] & 0xFFL) << 8) | ((b[3] & 0xFFL) << 16) | ((b[4] & 0xFFL) << 24);
    }

    /** Первое сообщение звука: [0xA4][частота u32 LE][каналов u8]. {частота, каналы} или null. */
    public static int[] audioConfig(byte[] b) {
        if (b == null || b.length < 6 || (b[0] & 0xFF) != 0xA4) return null;
        int rate = (b[1] & 0xFF) | ((b[2] & 0xFF) << 8) | ((b[3] & 0xFF) << 16) | ((b[4] & 0xFF) << 24);
        return new int[] { rate, b[5] & 0xFF };
    }
}
