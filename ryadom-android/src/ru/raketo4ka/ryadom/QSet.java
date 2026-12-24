package ru.raketo4ka.ryadom;

/**
 * Набор качества (docs/kachestvo.md): поток, кадры, чёткость сжатия, разрешение, кодек,
 * подстройка под сеть, звук и плавность. Наборов два — «Дома» и «В дороге»; уровень
 * задаёт их целиком, тронул любое поле — уровень «Свой» (preset −1).
 */
final class QSet {
    static final String[] NAMES = { "Экономно", "Обычно", "Максимум", "Без ограничений" };
    /** Поток кбит/с, кадры (240 — сколько даст монитор компьютера), cq. */
    static final int[][] VALS = { { 1200, 20, 29 }, { 6000, 30, 25 }, { 25000, 60, 19 }, { 50000, 240, 17 } };
    static final String[] NOTES = {
            "Для мобильного интернета: 20 кадров/с, поток до 1,2 Мбит/с",
            "Для большинства сетей: 30 кадров/с, поток до 6 Мбит/с",
            "Для домашнего Wi-Fi: 60 кадров/с, поток до 25 Мбит/с",
            "Всё, что тянет компьютер: родное разрешение, кадров — сколько даёт монитор, поток до 50 Мбит/с" };
    static final int RES_AUTO = 0, RES_NATIVE = 1;
    /** Ступени потолка высоты, когда декодер телефона не тянет кадр (Т-4). */
    static final int[] CAP_STEPS = { 2160, 1440, 1080, 720 };
    static final int HOME_DEFAULT = 3, ROAD_DEFAULT = 1;

    int preset;
    int kbps, fps, cq;
    /** 0 — авто, 1 — родное, иначе высота кадра: 1080, 720. */
    int res;
    /** 0 — авто, 1 — AV1, 2 — H.264. */
    int codec;
    boolean adapt = true;
    /** Звук: 0 — авто, 1 — без заминок, 2 — вплотную (AudioOut.mode). */
    int sound;
    /** Плавность: 0 — авто, 1 — плавно, 2 — сразу (VideoDec.smooth). */
    int smooth;

    static QSet preset(int i) {
        i = Math.max(0, Math.min(VALS.length - 1, i));
        QSet q = new QSet();
        q.preset = i;
        q.kbps = VALS[i][0];
        q.fps = VALS[i][1];
        q.cq = VALS[i][2];
        // Скромные уровни — для неровной сети: разрешение подстраивается, кадры выравниваются.
        boolean low = i <= 1;
        q.res = low ? RES_AUTO : RES_NATIVE;
        q.smooth = low ? 1 : 0;
        return q;
    }

    /** Какому уровню набор равен целиком, или −1. */
    int match() {
        for (int i = 0; i < VALS.length; i++) {
            QSet p = preset(i);
            if (p.kbps == kbps && p.fps == fps && p.cq == cq && p.res == res && p.codec == codec
                    && p.adapt == adapt && p.sound == sound && p.smooth == smooth) return i;
        }
        return -1;
    }

    QSet copy() {
        QSet q = new QSet();
        q.preset = preset; q.kbps = kbps; q.fps = fps; q.cq = cq; q.res = res;
        q.codec = codec; q.adapt = adapt; q.sound = sound; q.smooth = smooth;
        return q;
    }

    String save() {
        return preset + "," + kbps + "," + fps + "," + cq + "," + res + "," + codec + "," + (adapt ? 1 : 0)
                + "," + sound + "," + smooth;
    }

    static QSet load(String s, int def) {
        try {
            String[] p = s.split(",");
            if (p.length >= 9) {
                QSet q = new QSet();
                q.preset = Integer.parseInt(p[0]);
                q.kbps = Math.max(500, Math.min(100000, Integer.parseInt(p[1])));
                q.fps = Math.max(5, Math.min(240, Integer.parseInt(p[2])));
                q.cq = Math.max(15, Math.min(35, Integer.parseInt(p[3])));
                q.res = Integer.parseInt(p[4]);
                q.codec = Math.max(0, Math.min(2, Integer.parseInt(p[5])));
                q.adapt = !"0".equals(p[6]);
                q.sound = Math.max(0, Math.min(2, Integer.parseInt(p[7])));
                q.smooth = Math.max(0, Math.min(2, Integer.parseInt(p[8])));
                return q;
            }
        } catch (RuntimeException ignored) { }
        return preset(def);
    }

    /**
     * Разрешение для компьютера (/q res) с потолком декодера телефона (Т-4): cap — наибольшая
     * высота, которую телефон тянет, 0 — без потолка. Набор человека не меняется — только то,
     * что уходит на компьютер.
     *
     * «Авто» компьютер считает от ТЕКУЩЕГО потока после подстройки (мало — 720, средне —
     * 1080): на мобильной сети он сам опускает кадр. Жёсткое число эту подстройку
     * выключает — кадр 1080 при 1 Мбит/с рассыпается на квадраты. Поэтому «авто» меняем на
     * потолок только по делу: экран компьютера (srcH — высота того, что он снимает, 0 — ещё
     * не знаем) выше потолка, или потолок поставила настоящая неудача декодера (hard).
     * Потолок лишь по словам декодера при неизвестном экране — «авто» остаётся «авто»:
     * недорогие телефоны заявляют 1920×1088, а экран компьютера чаще всего и есть 1080.
     * И «авто» остаётся, если компьютер и так выберет не выше потолка.
     */
    static int resCapped(int res, int kbps, int cap, boolean hard, int srcH) {
        if (cap <= 0) return res;
        if (res == RES_AUTO) {
            if (srcH > 0 && srcH <= cap) return RES_AUTO;
            if (srcH <= 0 && !hard) return RES_AUTO;
            int auto = kbps < 1500 ? 720 : kbps < 4000 ? 1080 : 0;
            return auto > 0 && auto <= cap ? RES_AUTO : cap;
        }
        if (res == RES_NATIVE) return cap;
        return Math.min(res, cap);
    }

    String name() { return preset >= 0 && preset < NAMES.length ? NAMES[preset] : "Свой"; }

    /** «6 Мбит/с», «0,5 Мбит/с». */
    static String mbit(int kbps) {
        if (kbps < 10000 && kbps % 1000 != 0) {
            String s = String.valueOf(kbps / 100 / 10.0);
            return s.replace('.', ',') + " Мбит/с";
        }
        return (kbps / 1000) + " Мбит/с";
    }

    /** Ползунок потока: 0…1000 → 0,5…100 Мбит/с по степенной шкале (внизу точнее). */
    static int kbpsAt(int p) {
        double k = 500 * Math.pow(200, p / 1000.0);
        int step = k < 1000 ? 100 : k < 10000 ? 500 : 1000;
        return (int) Math.max(500, Math.min(100000, Math.round(k / step) * step));
    }

    static int posOf(int kbps) {
        return (int) Math.round(Math.log(Math.max(500, kbps) / 500.0) / Math.log(200) * 1000);
    }
}
