package ru.raketo4ka.ryadom.net;

import java.util.ArrayList;
import java.util.List;

/** Разбор Annex B: где лежат NAL, достать SPS/PPS для декодера и размер кадра из SPS. */
public final class H264 {
    private H264() { }

    /** Пары {начало со стартовым кодом, начало NAL, конец} для каждого NAL в куске. */
    public static List<int[]> nals(byte[] b, int off, int len) {
        List<int[]> r = new ArrayList<>();
        int end = off + len;
        int i = off;
        int curStart = -1, curNal = -1;
        while (i + 2 < end) {
            if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1) {
                int sc = (i > off && b[i - 1] == 0) ? i - 1 : i;
                if (curNal >= 0) r.add(new int[] { curStart, curNal, sc });
                curStart = sc;
                curNal = i + 3;
                i += 3;
            } else i++;
        }
        if (curNal >= 0 && curNal <= end) r.add(new int[] { curStart, curNal, end });
        return r;
    }

    public static int type(byte[] b, int[] nal) {
        return nal[1] < nal[2] ? b[nal[1]] & 0x1F : -1;
    }

    /** NAL нужного типа вместе со стартовым кодом 00 00 00 01 — так их ждёт MediaCodec в csd-0/csd-1. */
    public static byte[] find(byte[] b, int off, int len, int want) {
        for (int[] n : nals(b, off, len)) {
            if (type(b, n) == want) {
                int l = n[2] - n[1];
                byte[] o = new byte[4 + l];
                o[3] = 1;
                System.arraycopy(b, n[1], o, 4, l);
                return o;
            }
        }
        return null;
    }

    /** Ширина и высота кадра из SPS (со стартовым кодом или без). null — не разобрали. */
    public static int[] spsSize(byte[] sps) {
        try {
            int st = 0;
            if (sps.length > 4 && sps[0] == 0 && sps[1] == 0 && sps[2] == 0 && sps[3] == 1) st = 4;
            else if (sps.length > 3 && sps[0] == 0 && sps[1] == 0 && sps[2] == 1) st = 3;
            byte[] rb = unescape(sps, st + 1, sps.length - st - 1);
            Bits r = new Bits(rb);
            int profile = r.u(8);
            r.u(16);            // флаги ограничений и уровень
            r.ue();             // seq_parameter_set_id
            int chroma = 1;
            if (profile == 100 || profile == 110 || profile == 122 || profile == 244 || profile == 44
                    || profile == 83 || profile == 86 || profile == 118 || profile == 128
                    || profile == 138 || profile == 139 || profile == 134 || profile == 135) {
                chroma = r.ue();
                if (chroma == 3) r.u(1);
                r.ue();
                r.ue();
                r.u(1);
                if (r.u(1) == 1) {
                    int cnt = chroma != 3 ? 8 : 12;
                    for (int k = 0; k < cnt; k++) {
                        if (r.u(1) == 1) skipScaling(r, k < 6 ? 16 : 64);
                    }
                }
            }
            r.ue();             // log2_max_frame_num_minus4
            int poc = r.ue();
            if (poc == 0) r.ue();
            else if (poc == 1) {
                r.u(1);
                r.se();
                r.se();
                int n = r.ue();
                for (int k = 0; k < n; k++) r.se();
            }
            r.ue();             // max_num_ref_frames
            r.u(1);
            int wmb = r.ue() + 1;
            int hmu = r.ue() + 1;
            int frameMbsOnly = r.u(1);
            if (frameMbsOnly == 0) r.u(1);
            r.u(1);
            int w = wmb * 16;
            int h = (2 - frameMbsOnly) * hmu * 16;
            if (r.u(1) == 1) {
                int cl = r.ue(), cr = r.ue(), ct = r.ue(), cb = r.ue();
                int cx = (chroma == 1 || chroma == 2) ? 2 : 1;
                int cy = (chroma == 1 ? 2 : 1) * (2 - frameMbsOnly);
                if (chroma == 0) { cx = 1; cy = 2 - frameMbsOnly; }
                w -= (cl + cr) * cx;
                h -= (ct + cb) * cy;
            }
            if (w <= 0 || h <= 0 || w > 16384 || h > 16384) return null;
            return new int[] { w, h };
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void skipScaling(Bits r, int size) {
        int last = 8, next = 8;
        for (int j = 0; j < size; j++) {
            if (next != 0) next = (last + r.se() + 256) % 256;
            last = next == 0 ? last : next;
        }
    }

    /** Убрать байты-предохранители 00 00 03. */
    static byte[] unescape(byte[] b, int off, int len) {
        byte[] o = new byte[len];
        int n = 0, zeros = 0;
        for (int i = off; i < off + len; i++) {
            int c = b[i] & 0xFF;
            if (zeros >= 2 && c == 3) { zeros = 0; continue; }
            o[n++] = (byte) c;
            zeros = c == 0 ? zeros + 1 : 0;
        }
        byte[] r = new byte[n];
        System.arraycopy(o, 0, r, 0, n);
        return r;
    }

    static final class Bits {
        final byte[] b;
        int pos;

        Bits(byte[] b) { this.b = b; }

        int u(int n) {
            int v = 0;
            for (int k = 0; k < n; k++) {
                if (pos >= b.length * 8) throw new IndexOutOfBoundsException();
                v = (v << 1) | ((b[pos >> 3] >> (7 - (pos & 7))) & 1);
                pos++;
            }
            return v;
        }

        int ue() {
            int z = 0;
            while (u(1) == 0) {
                if (++z > 31) throw new IllegalStateException();
            }
            return z == 0 ? 0 : (1 << z) - 1 + u(z);
        }

        int se() {
            int k = ue();
            return (k & 1) == 1 ? (k + 1) / 2 : -(k / 2);
        }
    }

    /**
     * Данные для MediaCodec «audio/opus»: csd-0 — заголовок OpusHead (19 байт),
     * csd-1 — задержка кодека в наносекундах, csd-2 — предпрокрутка в наносекундах
     * (оба по 8 байт, младший байт первым). Так требует документация MediaCodec.
     */
    public static byte[][] opusCsd(int rate, int channels) {
        int preSkip = 312;
        byte[] head = new byte[19];
        byte[] magic = "OpusHead".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, head, 0, 8);
        head[8] = 1;
        head[9] = (byte) channels;
        head[10] = (byte) preSkip;
        head[11] = (byte) (preSkip >> 8);
        head[12] = (byte) rate;
        head[13] = (byte) (rate >> 8);
        head[14] = (byte) (rate >> 16);
        head[15] = (byte) (rate >> 24);
        head[16] = 0;
        head[17] = 0;
        head[18] = 0;
        long delayNs = preSkip * 1000000000L / 48000;
        long prerollNs = 80000000L;
        return new byte[][] { head, le64(delayNs), le64(prerollNs) };
    }

    static byte[] le64(long v) {
        byte[] b = new byte[8];
        for (int i = 0; i < 8; i++) b[i] = (byte) (v >> (8 * i));
        return b;
    }
}
