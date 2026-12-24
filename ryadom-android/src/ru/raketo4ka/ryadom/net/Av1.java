package ru.raketo4ka.ryadom.net;

/**
 * Разбор AV1 в виде «низких накладных» (OBU с полем длины) — ровно столько,
 * сколько нужно декодеру: найти заголовок последовательности. По нему, как по
 * SPS у H.264, видно, что сменился размер кадра и декодер пора пересобрать.
 */
public final class Av1 {
    public static final int OBU_SEQUENCE_HEADER = 1;

    private Av1() { }

    /**
     * Первый OBU нужного типа целиком (с заголовком и длиной) или null.
     * Без поля длины OBU тянется до конца куска — так его и берём.
     */
    public static byte[] find(byte[] b, int off, int len, int want) {
        int end = off + len;
        int p = off;
        while (p < end) {
            int hd = b[p] & 0xFF;
            // Старший бит заголовка OBU обязан быть нулём: иначе это не AV1 или мы сбились.
            if ((hd & 0x80) != 0) return null;
            int type = (hd >> 3) & 15;
            boolean ext = (hd & 4) != 0, sized = (hd & 2) != 0;
            int o = p + 1 + (ext ? 1 : 0);
            long size = end - o;
            if (sized) {
                size = 0;
                int i = 0;
                for (;; i++) {
                    if (o >= end || i >= 8) return null;
                    int c = b[o++] & 0xFF;
                    size |= (long) (c & 0x7F) << (7 * i);
                    if ((c & 0x80) == 0) break;
                }
            }
            if (size < 0 || o + size > end) return null;
            int next = o + (int) size;
            if (type == want) {
                byte[] r = new byte[next - p];
                System.arraycopy(b, p, r, 0, r.length);
                return r;
            }
            p = next;
        }
        return null;
    }

    public static byte[] sequenceHeader(byte[] b, int off, int len) {
        return find(b, off, len, OBU_SEQUENCE_HEADER);
    }
}
