package ru.raketo4ka.ryadom;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ru.raketo4ka.ryadom.net.Json;

/**
 * Сенсорный геймпад: полупрозрачные кнопки поверх картинки. Его состояние — тот же
 * кадр, что у настоящего геймпада (Gamepad.frame), и уходит тем же путём; компьютер
 * делает из него Xbox 360 для игры.
 *
 * Что где лежит, задаёт раскладка (Layout): список элементов с местами, посчитанными
 * от краёв безопасной области — за вырезом камеры и над полосой жестов. Сейчас одна
 * раскладка, «Гонки»; следующая — ещё один подкласс Layout, сам слой менять не нужно.
 *
 * Руль — одним из трёх способов (его слово 06.10.2026: «руль не очень удобный, надо
 * доделать»), как в Real Racing 3, Asphalt и CarX: наклоном телефона (Tilt), ползунком
 * (палец ведут влево-вправо, вертикаль не в счёт — стик на стекле уводил машину от
 * случайного движения вверх-вниз) или двумя кнопками ‹ ›. Что сейчас с рулём, видно по
 * дуге наверху посередине; при наклоне касание дуги — «выровнять».
 *
 * Пальцев сколько угодно: каждый элемент помнит свой палец (pointer id) с момента
 * касания и до отпускания, поэтому газ, тормоз и A жмутся вместе, а палец, съехавший
 * с педали, продолжает ею управлять. Кнопки срабатывают при касании, а не при
 * отпускании — как настоящие. Мимо кнопок касание никуда не уходит: мышь на
 * компьютере, пока слой на экране, не двигается.
 *
 * Расположение можно поменять самому (его слово 06.10.2026: «чтобы кнопки можно было
 * менять, редактировать, изменять расположение»), как в редакторах Xbox Cloud Gaming
 * и GeForce NOW: режим правки (startEdit) — кнопки тащат пальцем, меняют размер,
 * прячут. Раскладка при этом не переписывается: поверх её мест кладутся свои (Place)
 * по постоянному имени элемента — «BTN:LB», «PEDAL:RT», «STEER:SLIDER». Центр хранится
 * долей безопасной области, а не пикселями: место переживает поворот и другой телефон.
 * Свои места для имён, которых в раскладке больше нет (прежние «STICK:L»,
 * «ACT:RECENTER»), просто не находят себе элемента и ни на что не влияют.
 *
 * В первый раз поверх слоя — подсказка (showCoach): где руль, газ, тормоз и настройки.
 *
 * Всё в главном потоке, кроме rumble — его зовёт поток канала ввода.
 */
final class TouchPad extends View {
    interface Host {
        /** Поменялось состояние — пора отправить кадр. */
        void onPadState();

        /** Раскладка пересчитана (повернули экран, сменили руль) — переставить кнопку меню. */
        void onPadLayout();

        /** Касание дуги руля при наклоне: как держат телефон сейчас — это руль прямо. */
        void onRecenter();

        /** Шестерёнка: настройки сенсорного геймпада. */
        void onSettings();

        /** Свои места кнопок (JSON) для раскладки key, например «гонки:стик»; нет — пустая строка. */
        String loadPlaces(String key);

        /** Запомнить свои места; пустая строка — своих нет, всё как в раскладке. */
        void savePlaces(String key, String json);

        /** Редактор: нажали «Сбросить» — спросить, точно ли (потом resetPlaces). */
        void onEditReset();

        /** Редактор закрыт, места сохранены. */
        void onEditDone();

        /** Подсказку по управлению закрыли — больше сама не показывается. */
        void onCoachDone();
    }

    // Виды элементов. SLIDER — поле руля-ползунка, SBTN — кнопка руля ‹ или ›.
    static final int BTN = 0, PEDAL = 1, DPAD = 2, STICK = 3, ACT = 4, SLIDER = 5, SBTN = 6;
    // Педаль: какой курок. Стик и кнопка руля: левый или правый. Действие: какое.
    static final int LT = 0, RT = 1, LEFT = 0, RIGHT = 1, INDICATOR = 0, SETTINGS = 1;
    /** Чем рулить: наклоном, ползунком, кнопками. Номера — как в настройке «Руль». */
    static final int TILT = 0, SLIDE = 1, BUTTONS = 2;
    /** Педаль у самого низа даёт не ноль, а столько: коснулся — машина уже едет. */
    static final int PEDAL_MIN = 90;
    /**
     * Верхняя часть педали (55 %) — до упора. В мобильных гонках педаль обычно жмут
     * «в пол»; так до полного газа не надо тянуться к самому верху, а частичный — ниже.
     */
    static final float PEDAL_TOP = 0.55f;
    /** Ползунок: у самого центра (4 % хода) — ровно ноль, чтобы прямо ехалось прямо. */
    static final float DETENT = 0.04f;
    /** Кнопки руля: до упора за столько, обратно в ноль — за столько (мс). */
    static final float RAMP_IN = 220f, RAMP_OUT = 120f, SLIDE_BACK = 80f;

    /** Один элемент раскладки. Место — в пикселях окна; состояние меняет сам слой. */
    static final class Ctl {
        final int kind, code;
        final String label;
        final int color, icon;
        final boolean round;
        /** Постоянное имя для своих мест: по нему их находят после поворота и перезапуска. */
        final String id;
        final RectF r = new RectF();
        float radius;           // стик: насколько далеко отводится
        String tag = "";        // педаль: подпись внизу прописными
        boolean hidden;         // спрятан в редакторе: не рисуется и касаний не ловит
        // Состояние.
        int ptr = -1;           // палец, который держит элемент
        int val;                // педаль 0..255, крестовина — биты направлений
        float sx, sy, kx, ky;   // стик и ползунок: где коснулись (центр) и куда отвели
        long at;                // когда нажали или отпустили: для анимации нажатия

        Ctl(int kind, int code, String label, int color, int icon, boolean round) {
            this.kind = kind;
            this.code = code;
            this.label = label;
            this.color = color;
            this.icon = icon;
            this.round = round;
            id = idOf(kind, code, label);
        }

        // Кнопки — по подписи (LB, A, View): она у кнопки своя и не меняется; остальное — по
        // назначению. Номер в списке не годится: кнопки руля есть только в одном из режимов.
        private static String idOf(int kind, int code, String label) {
            switch (kind) {
                case PEDAL: return code == LT ? "PEDAL:LT" : "PEDAL:RT";
                case DPAD: return "DPAD";
                case STICK: return code == LEFT ? "STICK:L" : "STICK:R";
                case ACT: return code == SETTINGS ? "ACT:SETTINGS" : "ACT:INDICATOR";
                case SLIDER: return "STEER:SLIDER";
                case SBTN: return code == LEFT ? "STEER:LEFT" : "STEER:RIGHT";
                default: return "BTN:" + label;
            }
        }

        /** Шестерёнку прятать нельзя: через неё открывают редактор обратно. */
        boolean hideable() { return !(kind == ACT && code == SETTINGS); }

        /** Поле, а не кнопка: большое, пустое, касание в любом его месте — начало жеста. */
        boolean zone() { return kind == STICK || kind == SLIDER; }

        Ctl at(float x, float y, float w, float h) {
            r.set(x, y, x + w, y + h);
            return this;
        }
    }

    /** Безопасная область окна (пиксели) и выбор человека, по которым раскладка расставляет элементы. */
    static final class Room {
        float l, t, r, b, w, h;
        /** dp — единица кнопок (учитывает «Размер кнопок»), px — настоящий dp экрана. */
        float dp, px;
        /** Чем рулить: TILT, SLIDE, BUTTONS. */
        int steer;
        /** Где встать круглой кнопке меню (левый верхний угол её 52dp). Ставит раскладка. */
        float menuX, menuY;
    }

    /**
     * Своё место элемента. Центр — доля безопасной области (0..1), −1 — где поставила
     * раскладка; размер — проценты от размера в раскладке (50..200), а он уже учитывает
     * общий «Размер кнопок» из настроек.
     */
    static final class Place {
        float x = -1, y = -1;
        int pct = 100;
        boolean hidden;

        boolean plain() { return x < 0 && pct == 100 && !hidden; }
    }

    static final int PCT_MIN = 50, PCT_MAX = 200, PCT_STEP = 10;

    /** Раскладка: какие кнопки и где. Новая (например, «Стрелялки») — ещё один подкласс. */
    abstract static class Layout {
        /** Для статистики: «гонки». */
        final String name;

        Layout(String name) { this.name = name; }

        abstract void place(Room m, List<Ctl> out);
    }

    // Цвета букв Xbox: A зелёная, B красная, X синяя, Y жёлтая.
    static final int C_A = 0xFF3FB950, C_B = 0xFFF85149, C_X = 0xFF2F81F7, C_Y = 0xFFE3B341;
    /**
     * Подложка кнопок — тёмный полупрозрачный диск, как у Xbox Cloud Gaming: цвет у
     * кнопки только в тонком кольце и букве, а заливка — когда нажата. Прежние цветные
     * заливки в покое закрывали игру пятнами и спорили с ней по цвету.
     */
    static final int DISC = 0xCC1B1D22;

    /**
     * «Гонки» (Forza Horizon и похожие). Педали — высокими полосами у нижних углов, как
     * в мобильных гонках: тормоз слева, газ справа, сила — высотой пальца. Буквы — ромбом
     * слева от газа. Сверху: LB и RB по углам (в левом ещё круглая кнопка меню), мелкие
     * View, шестерёнка и Menu — посередине, под ними дуга руля. Правый стик (обзор) —
     * между буквами и газом, только если ромб при этом не заезжает на левую половину.
     *
     * Левая сторона — по рулю:
     *  - наклон: левый палец свободен — тормоз у края и крестовина рядом с ним;
     *  - ползунок: тормоз у края, поле руля — от него до середины; крестовина мельче и
     *    внизу посередине, между полем и кнопкой X;
     *  - кнопки: ‹ › в левом нижнем углу, где лежит большой палец; тормоз — над ними у
     *    края, палец дотягивается до него, не отрываясь далеко от руля. Крестовина — как
     *    у ползунка.
     */
    static final Layout RACING = new Layout("гонки") {
        @Override void place(Room m, List<Ctl> out) {
            float d = m.dp, px = m.px, cx = (m.l + m.r) / 2;
            // Верхний ряд выровнен по середине круглой кнопки меню (52dp в левом углу).
            m.menuX = m.l + px * 12;
            m.menuY = m.t + px * 12;
            float mid = m.menuY + px * 26, rowBottom = m.menuY + px * 52;
            float lw = d * 80, lh = d * 48;
            out.add(new Ctl(BTN, Gamepad.LB, "LB", 0, 0, false).at(m.menuX + px * 64, mid - lh / 2, lw, lh));
            out.add(new Ctl(BTN, Gamepad.RB, "RB", 0, 0, false).at(m.r - px * 12 - lw, mid - lh / 2, lw, lh));
            // Посередине мелко: View, шестерёнка, Menu — нужны редко, место им не главное.
            // Не меньше 40dp при любом «Размере кнопок»: мельче в них не попасть.
            float s = Math.max(px * 40, d * 48), g = px * 12;
            out.add(new Ctl(BTN, Gamepad.BACK, "View", 0, R.drawable.ic_copy, true).at(cx - s / 2 - g - s, mid - s / 2, s, s));
            out.add(new Ctl(ACT, SETTINGS, "Настройки", 0, R.drawable.ic_settings, true).at(cx - s / 2, mid - s / 2, s, s));
            out.add(new Ctl(BTN, Gamepad.START, "Menu", 0, R.drawable.ic_menu, true).at(cx + s / 2 + g, mid - s / 2, s, s));
            // Дуга руля — под ними: видно, куда сейчас повёрнуты колёса.
            float iw = d * 160, ih = d * 40;
            out.add(new Ctl(ACT, INDICATOR, "Руль", 0, 0, false).at(cx - iw / 2, rowBottom + px * 4, iw, ih));

            // Педали 90×200dp; низ — над полосой жестов и не ближе 16dp к краю.
            float pb = Math.min(m.h - d * 16, m.b - d * 8);
            float ph = Math.max(d * 120, Math.min(d * 200, pb - rowBottom - d * 16));
            float pw = d * 90, edge = m.l + d * 16, leftEnd;
            if (m.steer == SLIDE) {
                // Поле ползунка — первым в списке: рисуется под кнопками.
                Ctl z = new Ctl(SLIDER, 0, "Руль", 0, 0, false).at(edge + pw + d * 12, rowBottom + d * 16, 0, 0);
                z.r.right = cx - d * 16;
                z.r.bottom = m.h;
                out.add(z);
            }
            if (m.steer == BUTTONS) {
                float bs = d * 96, gap = d * 14, by = pb - bs;
                out.add(new Ctl(SBTN, LEFT, "Влево", 0, R.drawable.ic_chevron_left, true).at(edge, by, bs, bs));
                out.add(new Ctl(SBTN, RIGHT, "Вправо", 0, R.drawable.ic_chevron_right, true).at(edge + bs + gap, by, bs, bs));
                float bot = by - gap, bh = Math.max(d * 90, Math.min(d * 200, bot - rowBottom - d * 16));
                out.add(pedal(LT, edge, bot - bh, pw, bh));
                leftEnd = edge + bs * 2 + gap;
            } else {
                out.add(pedal(LT, edge, pb - ph, pw, ph));
                leftEnd = edge + pw;
            }
            float gasL = m.r - d * 16 - pw;
            out.add(pedal(RT, gasL, pb - ph, pw, ph));

            // Ромб A B X Y: кнопки 58dp, центры в 60dp от середины ромба.
            float bs = d * 58, off = d * 60, half = off + bs / 2;
            float rsW = d * 120;
            float withStick = gasL - d * 12 - rsW - d * 8 - half;
            boolean rs = withStick - half >= cx + d * 4;
            float acx = rs ? withStick : gasL - d * 16 - half;
            float acy = pb - d * 6 - half;
            out.add(new Ctl(BTN, Gamepad.Y, "Y", C_Y, 0, true).at(acx - bs / 2, acy - off - bs / 2, bs, bs));
            out.add(new Ctl(BTN, Gamepad.X, "X", C_X, 0, true).at(acx - off - bs / 2, acy - bs / 2, bs, bs));
            out.add(new Ctl(BTN, Gamepad.B, "B", C_B, 0, true).at(acx + off - bs / 2, acy - bs / 2, bs, bs));
            out.add(new Ctl(BTN, Gamepad.A, "A", C_A, 0, true).at(acx - bs / 2, acy + off - bs / 2, bs, bs));
            // Крестовина. При наклоне — три клетки по 52dp справа от тормоза. Иначе левый
            // палец занят рулём, и крестовина там наезжала на круг руля (снимок 06.10.2026):
            // мельче и внизу посередине — между левой частью и кнопкой X.
            boolean tilt = m.steer == TILT;
            float cell = tilt ? d * 52 : d * 36, ds = cell * 3;
            float xLeft = acx - off - bs / 2;
            float lim = Math.max(leftEnd + d * 16, cx - d * 16);
            float dcx = tilt ? leftEnd + d * 20 + ds / 2 : Math.min((lim + xLeft) / 2, xLeft - d * 8 - ds / 2);
            float dcy = pb - d * 6 - ds / 2;
            out.add(new Ctl(DPAD, 0, "", 0, 0, false).at(dcx - ds / 2, dcy - ds / 2, ds, ds));
            if (rs) {
                Ctl st = new Ctl(STICK, RIGHT, "Обзор", 0, 0, true).at(gasL - d * 12 - rsW, acy - half, rsW, pb - (acy - half));
                st.radius = d * 55;
                out.add(st);
            }
        }

        private Ctl pedal(int code, float x, float y, float w, float h) {
            Ctl p = code == LT ? new Ctl(PEDAL, LT, "Тормоз", C_B, R.drawable.ic_chevrons_down, false)
                    : new Ctl(PEDAL, RT, "Газ", C_A, R.drawable.ic_chevrons_up, false);
            p.tag = code == LT ? "ТОРМОЗ" : "ГАЗ";
            return p.at(x, y, w, h);
        }
    };

    private final Host host;
    private final float dp;
    private final Vibrator vib;
    private final boolean ampCtl;
    private Layout layout = RACING;
    private int steerMode = TILT;
    // Ход ползунка: сколько пикселей пальцем — до упора. Педали «До упора» — любое касание 255.
    private float travel;
    private boolean pedalFull;
    // Вид (его слово 06.10.2026: «кнопки занимают весь экран»): размер кнопок и
    // прозрачность — как у Xbox Cloud Gaming и GeForce NOW. Пока к слою не
    // прикасались полторы секунды, он бледнеет до opIdle; под пальцем — ярче.
    private float sizeK = 0.75f, opIdle = 0.45f, u;
    private long lastTouch;
    private final Runnable fade = this::invalidate;
    private final List<Ctl> ctls = new ArrayList<>();
    private final SparseArray<Ctl> owners = new SparseArray<>();
    private final Room room = new Room();
    private int cutL, cutT, cutR, cutB, gestB;

    // Состояние, собранное со всех элементов (collect), и руль наклоном снаружи.
    private int bits, lt, rt, lx, ly, rx, ry, tiltX;
    private volatile int rumbleAmp;

    // Руль ползунком и кнопками: −1..1, уходит в LX. Отпустили ползунок — значение
    // плавно (SLIDE_BACK) уходит в ноль от relFrom; кнопки разгоняют и возвращают руль
    // за RAMP_IN/RAMP_OUT. Шаги — по кадрам экрана (postOnAnimation).
    private float steer, relFrom;
    private long relAt = -1, animAt;
    private boolean animOn;
    private final Runnable steerAnim = this::steerStep;
    // Щелчки вибрацией у руля: дошёл до упора, вернулся в центр — по одному разу, не гудя.
    private boolean hLock, hOff;

    // Подсказка поверх слоя (showCoach): какие элементы обвести и где подписи.
    private boolean coach, coachDown;
    private final List<Hint> hints = new ArrayList<>();
    private final RectF coachFoot = new RectF();

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tiny = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hTitle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hSub = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF(), tmp2 = new RectF();
    private final Path path = new Path(), path2 = new Path();
    // Значки рисуются на каждом кадре (при наклоне — 50 раз в секунду): один на размер.
    private final Map<Long, Drawable> icons = new HashMap<>();

    // Свои места (редактор): для какой раскладки и руля загружены и сами места по id.
    private final Map<String, Place> places = new HashMap<>();
    private String placesKey;

    // Редактор. Пока он открыт, на компьютер уходит «всё отпущено»: кнопки двигают, а не жмут.
    // Палец один: второй, случайно задевший стекло, ничего не тащит.
    private boolean editing, dragging;
    private String sel;                 // id выбранного элемента
    private Ctl dragC;
    private int editPtr = -1, press;     // press — какая кнопка панели под пальцем (UI_*)
    private float downX, downY, startCx, startCy;
    // Кнопки панелей редактора, рисуются на самом слое: верхняя («Готово», «Сбросить»,
    // «Вернуть скрытые») и маленькая у выбранного (−, +, «Скрыть»).
    private static final int UI_NONE = 0, UI_DONE = 1, UI_RESET = 2, UI_SHOW = 3,
            UI_MINUS = 4, UI_PLUS = 5, UI_HIDE = 6, UI_PANEL = 7;
    private final RectF barR = new RectF(), bReset = new RectF(), bShow = new RectF(), bDone = new RectF();
    private final RectF toolR = new RectF(), tMinus = new RectF(), tPct = new RectF(), tPlus = new RectF(),
            tHide = new RectF();
    private boolean toolOn;
    private final Paint dash = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint uiText = new Paint(Paint.ANTI_ALIAS_FLAG);

    TouchPad(Context c, Host h) {
        super(c);
        host = h;
        dp = Ui.dp(c, 1);
        Vibrator v = c.getSystemService(Vibrator.class);
        vib = v != null && v.hasVibrator() ? v : null;
        ampCtl = vib != null && vib.hasAmplitudeControl();
        u = dp * sizeK;
        travel = dp * 90;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(dp * 1.5f);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeCap(Paint.Cap.ROUND);
        Typeface tf = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        text.setTypeface(tf);
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(0xFFFFFFFF);
        small.setTypeface(tf);
        small.setTextAlign(Paint.Align.CENTER);
        small.setColor(0xFFFFFFFF);
        small.setTextSize(sp(c, 14));
        // Подпись педали: мелко, прописными, с разрядкой — читается, но не кричит.
        tiny.setTypeface(tf);
        tiny.setTextAlign(Paint.Align.CENTER);
        tiny.setLetterSpacing(0.08f);
        tiny.setTextSize(sp(c, 11));
        hTitle.setTypeface(tf);
        hTitle.setColor(0xFFFFFFFF);
        hTitle.setTextSize(sp(c, 15));
        hSub.setColor(Ui.TEXT2);
        hSub.setTextSize(sp(c, 13));
        // Редактор: пунктир вокруг каждого элемента — «это можно двигать», сплошная синяя — выбранный.
        dash.setStyle(Paint.Style.STROKE);
        dash.setStrokeWidth(dp * 1.5f);
        dash.setColor(0xCCFFFFFF);
        dash.setPathEffect(new DashPathEffect(new float[] { dp * 6, dp * 4 }, 0));
        mark.setStyle(Paint.Style.STROKE);
        mark.setStrokeWidth(dp * 3);
        mark.setColor(Ui.ACCENT);
        uiText.setTypeface(tf);
        uiText.setTextAlign(Paint.Align.CENTER);
        uiText.setTextSize(sp(c, 15));
        setContentDescription("Сенсорный геймпад");
    }

    private static float sp(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, c.getResources().getDisplayMetrics());
    }

    String layoutName() { return layout.name; }

    /** Размер кнопок (доля от полного) и непрозрачность в покое (0..1). */
    void setLook(float size, float op) {
        if (size == sizeK && op == opIdle) return;
        sizeK = size; opIdle = op;
        u = dp * sizeK;
        small.setTextSize(sp(getContext(), 14) * sizeK / 0.75f);
        tiny.setTextSize(sp(getContext(), 11) * Math.max(1f, sizeK / 0.75f));
        ctls.clear();   // раскладка пересчитается под новый размер
        relayout();
        invalidate();
    }

    /** Где поставить круглую кнопку меню, пока слой на экране. */
    float menuX() { return room.menuX; }

    float menuY() { return room.menuY; }

    /** Чем рулить: TILT, SLIDE, BUTTONS. Раскладка меняется: слева поле ползунка или кнопки ‹ ›. */
    void setSteerMode(int mode) {
        if (steerMode == mode) return;
        steerMode = mode;
        steer = 0;
        relAt = -1;
        relayout();
        collect();
        invalidate();
    }

    /** Ход ползунка в dp: столько пальцем от места касания — руль до упора. */
    void setTravel(float dpv) { travel = dp * dpv; }

    /** Педали «До упора»: любое касание — 255; иначе сила по высоте пальца. */
    void setPedalFull(boolean on) { pedalFull = on; }

    /** Руль наклоном: −32768..32767, присылает Tilt. */
    void setTilt(int v) {
        if (tiltX == v) return;
        tiltX = v;
        if (steerMode != TILT) return;
        if (!editing && !coach) feel(Math.abs(v) / 32767f);
        collect();
        invalidate();       // дуга руля
    }

    // ---------- места ----------

    @Override public WindowInsets onApplyWindowInsets(WindowInsets in) {
        readInsets(in);
        relayout();
        return in;
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        readInsets(getRootWindowInsets());
        relayout();
    }

    /** Вырез камеры — со всех сторон, снизу ещё полоса жестов «домой»: туда педаль не ставим. */
    private void readInsets(WindowInsets in) {
        if (in == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets c = in.getInsets(WindowInsets.Type.displayCutout());
            android.graphics.Insets g = in.getInsets(WindowInsets.Type.mandatorySystemGestures());
            cutL = c.left;
            cutT = c.top;
            cutR = c.right;
            cutB = c.bottom;
            gestB = g.bottom;
        } else if (Build.VERSION.SDK_INT >= 28) {
            DisplayCutout dc = in.getDisplayCutout();
            if (dc != null) {
                cutL = dc.getSafeInsetLeft();
                cutT = dc.getSafeInsetTop();
                cutR = dc.getSafeInsetRight();
                cutB = dc.getSafeInsetBottom();
            }
        }
    }

    private void relayout() { relayout(false); }

    /** force — расставить заново, даже если окно то же: поменялись свои места. */
    private void relayout(boolean force) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        // Отступы приходят и тогда, когда ничего не сдвинулось (выехали полосы по свайпу), —
        // тогда держим педали дальше, а не отпускаем их посреди поворота.
        int b = h - Math.max(cutB, gestB);
        if (!force && !ctls.isEmpty() && room.l == cutL && room.t == cutT && room.r == w - cutR && room.b == b
                && room.w == w && room.h == h && room.steer == steerMode && room.dp == u) return;
        releaseAll();
        room.l = cutL;
        room.t = cutT;
        room.r = w - cutR;
        room.b = b;
        room.w = w;
        room.h = h;
        room.dp = u;
        room.px = dp;
        room.steer = steerMode;
        ctls.clear();
        layout.place(room, ctls);
        // У каждого руля раскладка своя, поэтому и свои места свои: переставленное для
        // одного руля не ломает другой. Ползунок — под прежним именем «стик»: он занял
        // место стика, и кнопки, переставленные при стике, остаются, где их поставили.
        String key = layout.name + (room.steer == TILT ? ":наклон" : room.steer == SLIDE ? ":стик" : ":кнопки");
        if (!key.equals(placesKey)) {
            if (editing && placesKey != null) writePlaces();
            placesKey = key;
            readPlaces(host.loadPlaces(key));
        }
        applyPlaces();
        // Педали и кнопки руля у боковых краёв: жест «назад» с края не должен уводить палец.
        if (Build.VERSION.SDK_INT >= 29) {
            List<Rect> ex = new ArrayList<>();
            for (Ctl c : ctls) {
                if ((c.kind != PEDAL && c.kind != SBTN) || c.hidden) continue;
                Rect r = new Rect();
                c.r.roundOut(r);
                ex.add(r);
            }
            setSystemGestureExclusionRects(ex);
        }
        if (editing) placeUi();
        if (coach) placeCoach();
        invalidate();
        host.onPadLayout();
    }

    // ---------- свои места ----------

    /** Поверх мест из раскладки — свои: центр, размер, спрятан ли. */
    private void applyPlaces() {
        for (Ctl c : ctls) {
            Place p = places.get(c.id);
            if (p == null) continue;
            c.hidden = p.hidden && c.hideable();
            float cx = p.x >= 0 ? room.l + p.x * (room.r - room.l) : c.r.centerX();
            float cy = p.y >= 0 ? room.t + p.y * (room.b - room.t) : c.r.centerY();
            float k = p.pct / 100f;
            float hw = c.r.width() * k / 2, hh = c.r.height() * k / 2;
            c.r.set(cx - hw, cy - hh, cx + hw, cy + hh);
            if (p.x >= 0 || p.pct != 100) fit(c);
        }
    }

    /**
     * Поставить центр элемента в (cx, cy), не выпуская его за край: кнопки — в безопасную
     * область (вырез, полоса жестов), поля стика и ползунка — в окно, как их ставит
     * раскладка (поле руля уходит под полосу жестов: там касание тоже начинает руль).
     */
    private void moveTo(Ctl c, float cx, float cy) {
        float hw = c.r.width() / 2, hh = c.r.height() / 2;
        c.r.set(cx - hw, cy - hh, cx + hw, cy + hh);
        fit(c);
    }

    private void fit(Ctl c) {
        boolean zone = c.zone();
        float l = zone ? 0 : room.l, t = zone ? 0 : room.t, r = zone ? room.w : room.r, b = zone ? room.h : room.b;
        // Больше области (200 % у педали на маленьком экране) — ужимаем до неё.
        float w = Math.min(c.r.width(), r - l), h = Math.min(c.r.height(), b - t);
        float x = Math.max(l, Math.min(r - w, c.r.centerX() - w / 2));
        float y = Math.max(t, Math.min(b - h, c.r.centerY() - h / 2));
        c.r.set(x, y, x + w, y + h);
    }

    private Place placeOf(String id) {
        Place p = places.get(id);
        if (p == null) {
            p = new Place();
            places.put(id, p);
        }
        return p;
    }

    private void readPlaces(String s) {
        places.clear();
        if (s == null || s.isEmpty()) return;
        try {
            for (Map.Entry<String, Object> e : Json.obj(s).entrySet()) {
                if (!(e.getValue() instanceof Map)) continue;
                @SuppressWarnings("unchecked") Map<String, Object> o = (Map<String, Object>) e.getValue();
                Place p = new Place();
                p.x = frac(o.get("x"));
                p.y = frac(o.get("y"));
                if (p.x < 0 || p.y < 0) p.x = p.y = -1;
                p.pct = (int) Math.max(PCT_MIN, Math.min(PCT_MAX, Json.num(o, "k", 100)));
                p.hidden = Json.num(o, "h", 0) != 0;
                places.put(e.getKey(), p);
            }
        } catch (IOException ignored) {
            // Испорченная строка — живём с раскладкой как есть, а не падаем.
            places.clear();
        }
    }

    private static float frac(Object v) {
        if (!(v instanceof Double)) return -1;
        double d = (Double) v;
        return d >= 0 && d <= 1 ? (float) d : -1;
    }

    /** Записать свои места; одинаковые с раскладкой не пишем — их сбрасывает обновление раскладки. */
    private void writePlaces() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Map.Entry<String, Place> e : places.entrySet()) {
            Place p = e.getValue();
            if (p.plain()) continue;
            Map<String, Object> o = new LinkedHashMap<>();
            if (p.x >= 0) {
                o.put("x", Math.round(p.x * 10000) / 10000.0);
                o.put("y", Math.round(p.y * 10000) / 10000.0);
            }
            if (p.pct != 100) o.put("k", p.pct);
            if (p.hidden) o.put("h", Boolean.TRUE);
            m.put(e.getKey(), o);
        }
        host.savePlaces(placesKey, m.isEmpty() ? "" : Json.write(m));
    }

    // ---------- редактор ----------

    boolean editing() { return editing; }

    /** Открыть редактор: всё отпускаем, и компьютер получает «ничего не нажато». */
    void startEdit() {
        if (editing) return;
        coach = false;
        releaseAll();
        editing = true;
        sel = null;
        dragC = null;
        dragging = false;
        press = UI_NONE;
        editPtr = -1;
        collect();
        placeUi();
        invalidate();
    }

    /** «Готово» (и Назад, и когда слой убрали): сохранить и вернуть кнопки в игру. */
    void endEdit() {
        if (!editing) return;
        editing = false;
        sel = null;
        dragC = null;
        dragging = false;
        editPtr = -1;
        press = UI_NONE;
        if (placesKey != null) writePlaces();
        relayout(true);
        collect();
        host.onEditDone();
    }

    /** «Сбросить» подтвердили: всё как в раскладке. Сохранится по «Готово». */
    void resetPlaces() {
        places.clear();
        sel = null;
        relayout(true);
    }

    private int hiddenCount() {
        int n = 0;
        for (Ctl c : ctls) if (c.hidden) n++;
        return n;
    }

    private Ctl find(String id) {
        if (id == null) return null;
        for (Ctl c : ctls) if (!c.hidden && c.id.equals(id)) return c;
        return null;
    }

    /** Какой элемент под пальцем в редакторе: кнопки — как в игре, ближайшая; поля — меньшее. */
    private Ctl pick(float x, float y) {
        Ctl best = null;
        float bd = Float.MAX_VALUE, slop = dp * 8;
        for (Ctl c : ctls) {
            if (c.hidden || c.zone()) continue;
            if (x < c.r.left - slop || x > c.r.right + slop || y < c.r.top - slop || y > c.r.bottom + slop) continue;
            float dd = (float) Math.hypot(x - c.r.centerX(), y - c.r.centerY());
            if (dd < bd) {
                bd = dd;
                best = c;
            }
        }
        if (best != null) return best;
        float area = Float.MAX_VALUE;
        for (Ctl c : ctls) {
            if (c.hidden || !c.zone() || !c.r.contains(x, y)) continue;
            float a = c.r.width() * c.r.height();
            if (a < area) {
                area = a;
                best = c;
            }
        }
        return best;
    }

    private void editTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                editPtr = e.getPointerId(0);
                editDown(e.getX(0), e.getY(0));
                break;
            case MotionEvent.ACTION_MOVE: {
                int i = e.findPointerIndex(editPtr);
                if (i >= 0) editMove(e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex();
                if (e.getPointerId(i) != editPtr) break;
                editPtr = -1;
                editUp(e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                // Система отняла касание посреди перетаскивания — элемент остаётся там, где был до него.
                editPtr = -1;
                press = UI_NONE;
                dragC = null;
                if (dragging) {
                    dragging = false;
                    relayout(true);
                } else invalidate();
                break;
            default:
                break;
        }
    }

    private void editDown(float x, float y) {
        press = hitUi(x, y);
        if (press != UI_NONE) {
            if (press != UI_PANEL) tick();
            invalidate();
            return;
        }
        Ctl c = pick(x, y);
        sel = c == null ? null : c.id;
        dragC = c;
        dragging = false;
        downX = x;
        downY = y;
        if (c != null) {
            startCx = c.r.centerX();
            startCy = c.r.centerY();
            tick();
        }
        placeUi();
        invalidate();
    }

    private void editMove(float x, float y) {
        if (press != UI_NONE || dragC == null) return;
        if (!dragging && Math.hypot(x - downX, y - downY) < dp * 8) return;   // это ещё касание, а не тащат
        dragging = true;
        // Центр — по сетке 8dp: ряды кнопок легко выровнять на глаз.
        float g = dp * 8;
        float cx = startCx + x - downX, cy = startCy + y - downY;
        cx = room.l + Math.round((cx - room.l) / g) * g;
        cy = room.t + Math.round((cy - room.t) / g) * g;
        moveTo(dragC, cx, cy);
        invalidate();
    }

    private void editUp(float x, float y) {
        if (press != UI_NONE) {
            int b = press;
            press = UI_NONE;
            if (b != UI_PANEL && hitUi(x, y) == b) uiAction(b);
            else invalidate();
            return;
        }
        Ctl c = dragC;
        dragC = null;
        if (c == null || !dragging) {
            invalidate();
            return;
        }
        dragging = false;
        Place p = placeOf(c.id);
        p.x = Math.max(0f, Math.min(1f, (c.r.centerX() - room.l) / (room.r - room.l)));
        p.y = Math.max(0f, Math.min(1f, (c.r.centerY() - room.t) / (room.b - room.t)));
        relayout(true);
    }

    private void uiAction(int b) {
        Ctl c = find(sel);
        switch (b) {
            case UI_DONE:
                endEdit();
                return;
            case UI_RESET:
                host.onEditReset();
                break;
            case UI_SHOW:
                for (Place p : places.values()) p.hidden = false;
                relayout(true);
                break;
            case UI_MINUS:
            case UI_PLUS:
                if (c == null) break;
                Place p = placeOf(c.id);
                p.pct = Math.max(PCT_MIN, Math.min(PCT_MAX, p.pct + (b == UI_PLUS ? PCT_STEP : -PCT_STEP)));
                relayout(true);
                break;
            case UI_HIDE:
                if (c == null || !c.hideable()) break;
                placeOf(c.id).hidden = true;
                sel = null;
                relayout(true);
                break;
            default:
                break;
        }
        invalidate();
    }

    /** Что из панелей редактора под пальцем (с запасом 4dp). Пока тащат, панелей нет. */
    private int hitUi(float x, float y) {
        if (dragging) return UI_NONE;
        if (toolOn) {
            if (hit(tMinus, x, y)) return UI_MINUS;
            if (hit(tPlus, x, y)) return UI_PLUS;
            if (!tHide.isEmpty() && hit(tHide, x, y)) return UI_HIDE;
            if (toolR.contains(x, y)) return UI_PANEL;
        }
        if (hit(bDone, x, y)) return UI_DONE;
        if (hit(bReset, x, y)) return UI_RESET;
        if (!bShow.isEmpty() && hit(bShow, x, y)) return UI_SHOW;
        if (barR.contains(x, y)) return UI_PANEL;
        return UI_NONE;
    }

    private boolean hit(RectF r, float x, float y) {
        float s = dp * 4;
        return x >= r.left - s && x <= r.right + s && y >= r.top - s && y <= r.bottom + s;
    }

    private String showLabel() { return "Вернуть скрытые (" + hiddenCount() + ")"; }

    /**
     * Где встать панелям. Верхняя — посередине сверху, но не на кнопках: опускается, пока не
     * найдёт свободную полосу (в «Гонках» сверху View, шестерёнка, Menu и дуга руля — без
     * этого их было бы не достать). Поля стика и ползунка не в счёт: они большие и пустые.
     * Маленькая — над выбранным, иначе под ним, слева, справа; на сам элемент и на верхнюю
     * не ложится.
     */
    private void placeUi() {
        float pad = dp * 4, bh = dp * 40, gap = dp * 4;
        int n = hiddenCount();
        float wReset = btnW("Сбросить"), wShow = n > 0 ? btnW(showLabel()) : 0, wDone = btnW("Готово");
        float bw = pad * 2 + wReset + gap + (n > 0 ? wShow + gap : 0) + wDone;
        float h = bh + pad * 2;
        float bx = Math.max(room.l + dp * 4, (room.l + room.r) / 2 - bw / 2);
        float by = room.t + dp * 8, y0 = by;
        RectF menu = new RectF(room.menuX, room.menuY, room.menuX + dp * 52, room.menuY + dp * 52);
        for (float y = y0; y + h <= room.b - dp * 8; y += dp * 8) {
            barR.set(bx, y, bx + bw, y + h);
            if (!overlaps(barR, menu)) {
                by = y;
                break;
            }
        }
        barR.set(bx, by, bx + bw, by + h);
        float x = bx + pad, t = by + pad;
        bReset.set(x, t, x + wReset, t + bh);
        x += wReset + gap;
        if (n > 0) {
            bShow.set(x, t, x + wShow, t + bh);
            x += wShow + gap;
        } else bShow.setEmpty();
        bDone.set(x, t, x + wDone, t + bh);

        Ctl c = find(sel);
        toolOn = c != null;
        if (c == null) {
            sel = null;
            return;
        }
        float wb = dp * 48, wp = dp * 60, wh = c.hideable() ? btnW("Скрыть") : 0;
        float tw = pad * 2 + wb + wp + wb + (wh > 0 ? gap + wh : 0), m = dp * 10;
        float cx = c.r.centerX() - tw / 2, cy = c.r.centerY() - h / 2;
        float[][] spots = {
                { cx, c.r.top - m - h },        // над
                { cx, c.r.bottom + m },         // под
                { c.r.left - m - tw, cy },      // слева
                { c.r.right + m, cy },          // справа
        };
        // Из подходящих мест — то, где панель закрывает меньше всего других кнопок (у View
        // слева она легла на LB и шестерёнку, справа — только на Menu; снимок 06.10.2026).
        int best = Integer.MAX_VALUE;
        float bx2 = 0, by2 = 0;
        for (float[] s : spots) {
            float sx = Math.max(room.l + dp * 4, Math.min(room.r - dp * 4 - tw, s[0]));
            float sy = Math.max(room.t + dp * 4, Math.min(room.b - dp * 4 - h, s[1]));
            toolR.set(sx, sy, sx + tw, sy + h);
            if (RectF.intersects(toolR, c.r) || RectF.intersects(toolR, barR) || RectF.intersects(toolR, menu)) continue;
            int n2 = 0;
            for (Ctl o : ctls) if (o != c && !o.hidden && !o.zone() && RectF.intersects(toolR, o.r)) n2++;
            if (n2 < best) {
                best = n2;
                bx2 = sx;
                by2 = sy;
            }
        }
        if (best != Integer.MAX_VALUE) toolR.set(bx2, by2, bx2 + tw, by2 + h);
        else {
            // Поле руля бывает почти во весь экран — тогда панель прямо на нём, посередине.
            float sx = Math.max(room.l + dp * 4, Math.min(room.r - dp * 4 - tw, cx));
            float sy = Math.max(room.t + dp * 4, Math.min(room.b - dp * 4 - h, cy));
            toolR.set(sx, sy, sx + tw, sy + h);
        }
        x = toolR.left + pad;
        t = toolR.top + pad;
        tMinus.set(x, t, x + wb, t + bh);
        x += wb;
        tPct.set(x, t, x + wp, t + bh);
        x += wp;
        tPlus.set(x, t, x + wb, t + bh);
        x += wb + gap;
        if (wh > 0) tHide.set(x, t, x + wh, t + bh);
        else tHide.setEmpty();
    }

    /** Полоса панели задевает кнопку (поля и круглая кнопка меню — отдельно). */
    private boolean overlaps(RectF bar, RectF menu) {
        if (RectF.intersects(bar, menu)) return true;
        float s = dp * 4;
        for (Ctl c : ctls) {
            if (c.hidden || c.zone()) continue;
            if (bar.left < c.r.right + s && bar.right > c.r.left - s && bar.top < c.r.bottom + s && bar.bottom > c.r.top - s) return true;
        }
        return false;
    }

    private float btnW(String s) { return uiText.measureText(s) + dp * 32; }

    // ---------- подсказка по управлению ----------

    /** Подпись подсказки: что обвести (target), где сама подпись (box) и текст в две строки. */
    private static final class Hint {
        final RectF target = new RectF(), box = new RectF();
        final List<Ctl> ctls = new ArrayList<>();
        String title, sub;
        int[] prefs;            // куда от обведённого пробовать ставить подпись, по порядку
        boolean inside;
    }

    boolean coaching() { return coach; }

    /**
     * Показать подсказку: слой притемнён, руль (по выбранному способу), газ, тормоз и
     * шестерёнка обведены и подписаны. Касание где угодно закрывает. Пока она на экране,
     * на компьютер уходит «ничего не нажато» — как в редакторе.
     */
    void showCoach() {
        if (editing) return;
        releaseAll();
        coach = true;
        coachDown = false;
        placeCoach();
        collect();
        invalidate();
    }

    void endCoach() {
        if (!coach) return;
        coach = false;
        coachDown = false;
        lastTouch = SystemClock.uptimeMillis();
        removeCallbacks(fade);
        postDelayed(fade, 1600);
        collect();
        invalidate();
        host.onCoachDone();
    }

    private Ctl byId(String id) {
        for (Ctl c : ctls) if (!c.hidden && c.id.equals(id)) return c;
        return null;
    }

    private void addHint(String title, String sub, int[] prefs, Ctl... cs) {
        Hint h = new Hint();
        h.prefs = prefs;
        for (Ctl c : cs) {
            if (c == null) continue;
            if (h.ctls.isEmpty()) h.target.set(c.r);
            else h.target.union(c.r);
            h.ctls.add(c);
        }
        if (h.ctls.isEmpty()) return;
        h.title = title;
        h.sub = sub;
        hints.add(h);
    }

    // Куда от обведённого искать место подписи.
    private static final int H_LEFT = 0, H_RIGHT = 1, H_ABOVE = 2, H_BELOW = 3, H_INSIDE = 4;

    // Сначала пробуем полные подписи рядом с кнопками. Для тесной раскладки
    // есть короткие подписи, а если и они пересекаются — отдельная памятка.
    private boolean compactCoach;
    private float guideScale = 1f;

    private void placeCoach() {
        guideScale = 1f;
        if (!placeLabels(false) && !placeLabels(true)) coachGrid();
    }

    private boolean placeLabels(boolean compact) {
        compactCoach = compact;
        hints.clear();
        Ctl gear = byId("ACT:SETTINGS"), ind = byId("ACT:INDICATOR");
        if (steerMode == TILT) {
            addHint(compact ? "Руль" : "Руль — наклон телефона", compact ? "Наклоняй телефон" : "Коснись дуги, чтобы выровнять",
                    new int[] { H_LEFT, H_BELOW, H_RIGHT }, ind);
        } else if (steerMode == SLIDE) {
            addHint(compact ? "Руль" : "Руль — веди пальцем", compact ? "Веди влево и вправо" : "Влево и вправо, в любом месте поля",
                    new int[] { H_INSIDE, H_RIGHT, H_ABOVE }, byId("STEER:SLIDER"));
        } else {
            addHint(compact ? "Руль" : "Руль — кнопки ‹ ›", compact ? "Удерживай ‹ или ›" : "Держи, чтобы повернуть",
                    new int[] { H_RIGHT, H_ABOVE }, byId("STEER:LEFT"), byId("STEER:RIGHT"));
        }
        addHint("Газ", pedalFull ? "Нажми и держи" : compact ? "Выше — сильнее" : "Выше палец — сильнее",
                new int[] { H_LEFT, H_ABOVE }, byId("PEDAL:RT"));
        addHint("Тормоз", compact ? "И задний ход" : "Он же задний ход", new int[] { H_RIGHT, H_ABOVE, H_BELOW }, byId("PEDAL:LT"));
        addHint("Настройки", compact ? "Руль и кнопки" : "Руль, педали и расположение кнопок", new int[] { H_RIGHT, H_BELOW, H_LEFT }, gear);

        float pad = dp * 14, gap = dp * 18;
        List<RectF> taken = new ArrayList<>();
        // Поле ползунка — почти пол-экрана: считать его занятым — подписи тормоза и руля
        // не находили места и ложились друг на друга (снимок 06.10.2026). Его обводка видна
        // и сквозь подпись, поэтому оно не помеха.
        for (Hint h : hints) {
            tmp.set(h.target);
            tmp.inset(-dp * 6, -dp * 6);
            if (!h.ctls.get(0).zone()) taken.add(new RectF(tmp));
            else {
                // Занята только середина поля — стрелки ‹ ›.
                float zx = h.target.centerX(), zy = h.target.centerY();
                taken.add(new RectF(zx - u * 70, zy - u * 30, zx + u * 70, zy + u * 30));
            }
        }
        boolean fits = true;
        for (int i = 0; i < hints.size(); i++) {
            Hint h = hints.get(i);
            float bw = Math.max(hTitle.measureText(h.title), hSub.measureText(h.sub)) + pad * 2;
            float bh = lineH(hTitle) + dp * 4 + lineH(hSub) + dp * 20;
            // Подпись под шестерёнкой — ниже и дуги руля: дуга сразу под шестерёнкой.
            RectF t = new RectF(h.target), below = new RectF(h.target);
            if (h.ctls.contains(gear) && ind != null) below.union(ind.r);
            int[] pr = h.prefs;
            RectF first = null, ok = null;
            int okDir = -1;
            for (int dir : pr) {
                RectF c = spot(dir == H_BELOW ? below : t, dir, bw, bh, gap);
                if (first == null) {
                    first = c;
                    okDir = dir;
                }
                boolean bad = false;
                for (int k = 0; k < taken.size() && !bad; k++) {
                    if (dir == H_INSIDE && k == i) continue;     // своё поле — можно, подпись в нём
                    if (RectF.intersects(c, taken.get(k))) bad = true;
                }
                if (!bad) {
                    ok = c;
                    okDir = dir;
                    break;
                }
            }
            if (ok == null || bw + dp * 16 > room.r - room.l || bh + dp * 16 > room.b - room.t) fits = false;
            h.box.set(ok != null ? ok : first);
            h.inside = okDir == H_INSIDE && ok != null;
            RectF occupied = new RectF(h.box);
            occupied.inset(-dp * 4, -dp * 4);
            taken.add(occupied);
        }
        // «Коснись экрана…» — посередине, на ближайшей к середине свободной полосе.
        String foot = footText();
        float fw = uiText.measureText(foot) + dp * 40, fh = Math.max(dp * 44, lineH(uiText) + dp * 12);
        float cx = (room.l + room.r) / 2, cy = (room.t + room.b) / 2;
        coachFoot.set(cx - fw / 2, cy - fh / 2, cx + fw / 2, cy + fh / 2);
        if (!fits || fw + dp * 16 > room.r - room.l) return false;
        for (int k = 0; k < 60; k++) {
            float y = cy + (k % 2 == 0 ? 1 : -1) * ((k + 1) / 2) * dp * 8 - fh / 2;
            if (y < room.t + dp * 8 || y + fh > room.b - dp * 8) continue;
            tmp.set(cx - fw / 2, y, cx + fw / 2, y + fh);
            boolean bad = false;
            for (RectF r : taken) if (RectF.intersects(tmp, r)) { bad = true; break; }
            if (!bad) {
                coachFoot.set(tmp);
                return true;
            }
        }
        return false;
    }

    private String footText() {
        return compactCoach ? "Коснись, чтобы закрыть" : "Коснись экрана, чтобы закрыть";
    }

    // При крупном шрифте или нестандартной раскладке не закрываем одну подсказку другой.
    private void coachGrid() {
        if (hints.isEmpty()) return;
        float gap = dp * 8, cellW = 0, cellH = 0;
        for (Hint h : hints) {
            cellW = Math.max(cellW, h.box.width());
            cellH = Math.max(cellH, h.box.height());
        }
        int cols = room.r - room.l > room.b - room.t ? 2 : 1;
        int rows = (hints.size() + cols - 1) / cols;
        float width = cols * (cellW + gap) - gap;
        float height = rows * (cellH + gap) + coachFoot.height();
        float cx = (room.l + room.r) * .5f, y = (room.t + room.b - height) * .5f;
        for (int i = 0; i < hints.size(); i++) {
            Hint h = hints.get(i);
            float left = cx - width * .5f + (i % cols) * (cellW + gap);
            float top = y + (i / cols) * (cellH + gap);
            h.box.set(left, top, left + cellW, top + cellH);
            h.inside = true;
        }
        coachFoot.offsetTo(cx - coachFoot.width() * .5f, y + rows * (cellH + gap));
        guideScale = Math.min(1f, Math.min((room.r - room.l) / (Math.max(width, coachFoot.width()) + 2 * gap),
                (room.b - room.t) / (height + 2 * gap)));
    }

    private RectF spot(RectF t, int dir, float bw, float bh, float gap) {
        float x, y;
        switch (dir) {
            case H_LEFT: x = t.left - gap - bw; y = t.centerY() - bh / 2; break;
            case H_RIGHT: x = t.right + gap; y = t.centerY() - bh / 2; break;
            case H_ABOVE: x = t.centerX() - bw / 2; y = t.top - gap - bh; break;
            case H_BELOW: x = t.centerX() - bw / 2; y = t.bottom + gap; break;
            // В поле — на верхней трети: посередине поля остаются видны стрелки ‹ ›.
            default: x = t.centerX() - bw / 2; y = t.top + t.height() * 0.3f - bh / 2; break;
        }
        float m = dp * 8;
        x = Math.max(room.l + m, Math.min(room.r - m - bw, x));
        y = Math.max(room.t + m, Math.min(room.b - m - bh, y));
        return new RectF(x, y, x + bw, y + bh);
    }

    private static float lineH(Paint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        return fm.descent - fm.ascent;
    }

    private void coachTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                coachDown = true;
                break;
            case MotionEvent.ACTION_UP:
                if (coachDown) endCoach();
                break;
            case MotionEvent.ACTION_CANCEL:
                coachDown = false;
                break;
            default:
                break;
        }
    }

    // ---------- касания ----------

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (editing) {
            editTouch(e);
            return true;
        }
        if (coach) {
            coachTouch(e);
            return true;
        }
        lastTouch = SystemClock.uptimeMillis();
        removeCallbacks(fade);
        postDelayed(fade, 1600);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(e);
                int i = e.getActionIndex();
                grab(e.getPointerId(i), e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) move(e.getPointerId(i), e.getX(i), e.getY(i));
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex();
                release(e.getPointerId(i), e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                break;
            default:
                break;
        }
        // Всё касание — наше, даже мимо кнопок: на компьютер, в мышь, оно уходить не должно.
        return true;
    }

    /** Дугу руля жмут только при наклоне («выровнять»); при других рулях она лишь показывает. */
    private boolean live(Ctl c) {
        return !c.hidden && !(c.kind == ACT && c.code == INDICATOR && steerMode != TILT);
    }

    /**
     * Чей палец. Кнопки ловят с запасом 8dp вокруг; под пальцем две — ближайшая по центру.
     * Поля стика и ползунка — в последнюю очередь: они большие и лежат вокруг кнопок.
     */
    private void grab(int id, float x, float y) {
        Ctl best = null;
        float bd = Float.MAX_VALUE, slop = dp * 8;
        for (Ctl c : ctls) {
            if (c.zone() || !live(c)) continue;
            if (x < c.r.left - slop || x > c.r.right + slop || y < c.r.top - slop || y > c.r.bottom + slop) continue;
            float dd = (float) Math.hypot(x - c.r.centerX(), y - c.r.centerY());
            if (dd < bd) {
                bd = dd;
                best = c;
            }
        }
        if (best == null) for (Ctl c : ctls) if (c.zone() && !c.hidden && c.r.contains(x, y)) { best = c; break; }
        if (best == null || best.ptr >= 0) return;      // мимо или уже держит другой палец
        best.ptr = id;
        best.at = SystemClock.uptimeMillis();
        owners.put(id, best);
        switch (best.kind) {
            case BTN:
            case ACT:
                tick();
                break;
            case SBTN:
                tick();
                kick();
                break;
            case PEDAL:
                best.val = pedal(best, y);
                break;
            case DPAD:
                best.val = dir(best, x, y);
                if (best.val != 0) tick();
                break;
            case STICK:
                best.sx = x;
                best.sy = y;
                best.kx = best.ky = 0;
                break;
            case SLIDER:
                // Где коснулся — там центр: руль не дёргается от того, куда попал палец.
                best.sx = x;
                best.sy = y;
                best.kx = 0;
                steer = 0;
                relAt = -1;
                hLock = hOff = false;
                break;
            default:
                break;
        }
        collect();
        invalidate();
    }

    private void move(int id, float x, float y) {
        Ctl c = owners.get(id);
        if (c == null) return;
        switch (c.kind) {
            case PEDAL: {
                int v = pedal(c, y);
                if (v == c.val) return;
                c.val = v;
                break;
            }
            case DPAD: {
                int v = dir(c, x, y);
                if (v == c.val) return;
                if (v != 0) tick();
                c.val = v;
                break;
            }
            case STICK: {
                float dx = x - c.sx, dy = y - c.sy, n = (float) Math.hypot(dx, dy);
                if (n > c.radius) {
                    dx *= c.radius / n;
                    dy *= c.radius / n;
                }
                c.kx = dx;
                c.ky = dy;
                break;
            }
            case SLIDER: {
                // Только по горизонтали: палец гуляет вверх-вниз, а руль от этого не уходит.
                float dx = Math.max(-travel, Math.min(travel, x - c.sx));
                if (dx == c.kx) return;
                c.kx = dx;
                steer = slide(dx / travel);
                feel(Math.abs(steer));
                break;
            }
            default:
                return;
        }
        collect();
        invalidate();
    }

    private void release(int id, float x, float y) {
        Ctl c = owners.get(id);
        owners.remove(id);
        if (c == null) return;
        long now = SystemClock.uptimeMillis();
        // Отпустили ползунок — руль возвращается в ноль за SLIDE_BACK, а не скачком:
        // машину не дёргает, как от брошенного руля.
        if (c.kind == SLIDER && steer != 0) {
            relFrom = steer;
            relAt = now;
            kick();
        }
        free(c);
        c.at = now;
        if (c.kind == SBTN) kick();
        // Действия (шестерёнка, дуга руля) — по отпусканию, как обычная кнопка: задетые
        // случайно не срабатывают, если увести палец.
        float slop = dp * 16;
        if (c.kind == ACT && x >= c.r.left - slop && x <= c.r.right + slop && y >= c.r.top - slop && y <= c.r.bottom + slop) {
            if (c.code == INDICATOR) host.onRecenter();
            else host.onSettings();
        }
        collect();
        invalidate();
    }

    private static void free(Ctl c) {
        c.ptr = -1;
        c.val = 0;
        c.kx = c.ky = 0;
    }

    /** Отпустить всё: слой убрали, приложение свернули, система отняла касание. */
    void releaseAll() {
        owners.clear();
        for (Ctl c : ctls) free(c);
        steer = 0;
        relAt = -1;
        animOn = false;
        removeCallbacks(steerAnim);
        collect();
        invalidate();
    }

    /** Педаль: «Плавно» — верхние 55 % дают 255, ниже — до PEDAL_MIN у низа; «До упора» — 255. */
    private int pedal(Ctl c, float y) {
        if (pedalFull) return 255;
        float f = Math.max(0f, Math.min(1f, (c.r.bottom - y) / c.r.height()));
        float lim = 1f - PEDAL_TOP;
        if (f >= lim) return 255;
        return Math.round(PEDAL_MIN + (255 - PEDAL_MIN) * f / lim);
    }

    /** Ползунок: доля хода −1..1 → руль, с нулём у самого центра и тем же откликом, что у наклона. */
    private static float slide(float f) {
        float a = Math.abs(f);
        if (a < DETENT) return 0f;
        return Tilt.curve(Math.signum(f) * (a - DETENT) / (1f - DETENT));
    }

    /**
     * Крестовина: направление по углу от центра. Прямые — по 60°, диагонали — узкие, по 30°:
     * на стекле палец не чувствует края, и широкие диагонали срабатывали бы сами.
     * В самом центре — ничего.
     */
    private int dir(Ctl c, float x, float y) {
        float dx = x - c.r.centerX(), dy = y - c.r.centerY();
        if (Math.hypot(dx, dy) < c.r.width() * 0.12f) return 0;
        double a = Math.toDegrees(Math.atan2(-dy, dx));
        if (a < 0) a += 360;
        for (int k = 0; k < 4; k++) {
            double diag = 45 + 90 * k;
            if (Math.abs(a - diag) <= 15) {
                switch (k) {
                    case 0: return Gamepad.UP | Gamepad.RIGHT;
                    case 1: return Gamepad.UP | Gamepad.LEFT;
                    case 2: return Gamepad.DOWN | Gamepad.LEFT;
                    default: return Gamepad.DOWN | Gamepad.RIGHT;
                }
            }
        }
        switch ((int) Math.round(a / 90) % 4) {
            case 0: return Gamepad.RIGHT;
            case 1: return Gamepad.UP;
            case 2: return Gamepad.LEFT;
            default: return Gamepad.DOWN;
        }
    }

    // ---------- руль ползунком и кнопками: плавность ----------

    /** Запустить шаги руля по кадрам экрана, если ещё не идут. */
    private void kick() {
        if (animOn) return;
        animOn = true;
        animAt = SystemClock.uptimeMillis();
        postOnAnimation(steerAnim);
    }

    private boolean held(int code) {
        for (Ctl c : ctls) if (c.kind == SBTN && c.code == code && c.ptr >= 0) return true;
        return false;
    }

    /**
     * Один шаг. Кнопки: держишь — руль идёт к упору за RAMP_IN (сразу на весь упор машину
     * срывает в занос), отпустил — в ноль за RAMP_OUT; держишь обе — в ноль; держал ‹,
     * нажал › — сначала через ноль. Ползунок: после отпускания — в ноль за SLIDE_BACK.
     */
    private void steerStep() {
        animOn = false;
        long now = SystemClock.uptimeMillis();
        float dt = Math.max(1f, Math.min(50f, now - animAt));
        animAt = now;
        boolean more = false;
        if (steerMode == BUTTONS) {
            int dir = (held(RIGHT) ? 1 : 0) - (held(LEFT) ? 1 : 0);
            float v = steer;
            if (dir != 0 && v * dir >= 0) v = dir * Math.min(1f, Math.abs(v) + dt / RAMP_IN);
            else if (v != 0) v = Math.signum(v) * Math.max(0f, Math.abs(v) - dt / RAMP_OUT);
            steer = v;
            more = dir != 0 ? v != dir : v != 0;
        } else if (relAt >= 0) {
            float k = (now - relAt) / SLIDE_BACK;
            if (k >= 1) {
                steer = 0;
                relAt = -1;
            } else {
                steer = relFrom * (1 - k) * (1 - k);
                more = true;
            }
        }
        collect();
        invalidate();
        if (more) kick();
    }

    /** Щелчок у упора и в центре — по одному разу, с запасом, чтобы не трещало на границе. */
    private void feel(float a) {
        if (a >= 0.999f) {
            if (!hLock) {
                hLock = true;
                tick();
            }
        } else if (a < 0.9f) hLock = false;
        if (a == 0f) {
            if (hOff) {
                hOff = false;
                tick();
            }
        } else if (a > 0.15f) hOff = true;
    }

    /** Собрать состояние со всех элементов. Поменялось — сказать хозяину. */
    private void collect() {
        int b = 0, l = 0, r = 0, x = 0, y = 0, x2 = 0, y2 = 0;
        // В редакторе и под подсказкой — ничего не нажато, и наклон тоже не в счёт: машина
        // не уедет, пока двигают кнопки или читают подписи.
        if (!editing && !coach) {
            for (Ctl c : ctls) {
                switch (c.kind) {
                    case BTN:
                        if (c.ptr >= 0) b |= c.code;
                        break;
                    case DPAD:
                        b |= c.val;
                        break;
                    case PEDAL:
                        if (c.code == LT) l = c.val;
                        else r = c.val;
                        break;
                    case STICK: {
                        int sx = axis(c.kx / c.radius), sy = axis(-c.ky / c.radius);      // вверх — плюс
                        if (c.code == LEFT) { x = sx; y = sy; } else { x2 = sx; y2 = sy; }
                        break;
                    }
                    default:
                        break;
                }
            }
            x = steerMode == TILT ? tiltX : axis(steer);
        }
        if (b == bits && l == lt && r == rt && x == lx && y == ly && x2 == rx && y2 == ry) return;
        bits = b;
        lt = l;
        rt = r;
        lx = x;
        ly = y;
        rx = x2;
        ry = y2;
        host.onPadState();
    }

    private static int axis(float v) {
        if (Float.isNaN(v)) return 0;
        return Math.max(-32768, Math.min(32767, Math.round(v * 32767f)));
    }

    /** Кадр состояния — как Gamepad.frame: B0 01, кнопки, курки, LX LY RX RY. */
    byte[] frame() {
        byte[] f = new byte[14];
        f[0] = (byte) 0xB0;
        f[1] = 1;
        f[2] = (byte) bits;
        f[3] = (byte) (bits >> 8);
        f[4] = (byte) lt;
        f[5] = (byte) rt;
        Gamepad.put16(f, 6, lx);
        Gamepad.put16(f, 8, ly);
        Gamepad.put16(f, 10, rx);
        Gamepad.put16(f, 12, ry);
        return f;
    }

    // ---------- вибрация ----------

    /** Короткий лёгкий щелчок под пальцем. Пока трясёт игра — не перебиваем её. */
    private void tick() {
        if (vib == null || rumbleAmp != 0) return;
        try { vib.vibrate(VibrationEffect.createOneShot(10, ampCtl ? 70 : VibrationEffect.DEFAULT_AMPLITUDE)); }
        catch (RuntimeException ignored) { }
    }

    /**
     * Вибрация из игры (B1) — самим телефоном, мягко: сильнейший из двух моторов, не
     * больше 120 из 255 — иначе телефон гудит в руках громче игры. Без регулировки силы
     * у вибромотора — только сильные толчки. 0, 0 — стоп. Зовётся из потока канала.
     */
    void rumble(int large, int small) {
        if (vib == null) return;
        int m = Math.max(large, small);
        int amp = m == 0 ? 0 : ampCtl ? Math.max(1, m * 120 / 255) : m >= 128 ? VibrationEffect.DEFAULT_AMPLITUDE : 0;
        synchronized (this) {
            if (amp == rumbleAmp) return;
            rumbleAmp = amp;
        }
        try {
            if (amp == 0) vib.cancel();
            // Игра держит вибрацию, пока не пришлёт новую силу, — повторяем без конца.
            else vib.vibrate(VibrationEffect.createWaveform(new long[] { 1000 }, new int[] { amp }, 0));
        } catch (RuntimeException ignored) { }
    }

    // ---------- рисование ----------

    @Override protected void onDraw(Canvas cv) {
        if (editing) {
            drawEdit(cv);
            return;
        }
        if (coach) {
            drawCoach(cv);
            return;
        }
        boolean active = owners.size() > 0 || SystemClock.uptimeMillis() - lastTouch < 1500;
        int a = Math.round(255 * (active ? Math.min(1f, opIdle + 0.35f) : opIdle));
        int sc = cv.saveLayerAlpha(0, 0, getWidth(), getHeight(), a);
        drawAll(cv);
        cv.restoreToCount(sc);
    }

    private void drawAll(Canvas cv) {
        Ctl top = null;
        for (Ctl c : ctls) {
            if (c.hidden) continue;
            // Дорожка ползунка под пальцем — поверх всего: она длиннее поля и ложилась под крестовину.
            if (c.kind == SLIDER && c.ptr >= 0) top = c;
            else drawCtl(cv, c);
        }
        if (top != null) drawCtl(cv, top);
    }

    private void drawCtl(Canvas cv, Ctl c) {
        switch (c.kind) {
            case BTN:
            case SBTN:
                drawButton(cv, c);
                break;
            case ACT:
                if (c.code == INDICATOR) drawIndicator(cv, c);
                else drawButton(cv, c);
                break;
            case PEDAL:
                drawPedal(cv, c);
                break;
            case DPAD:
                drawDpad(cv, c);
                break;
            case STICK:
                drawStick(cv, c);
                break;
            case SLIDER:
                drawSlider(cv, c);
                break;
            default:
                break;
        }
    }

    /**
     * Подсказка: всё как есть, сверху тёмная вуаль; руль, газ, тормоз и шестерёнка —
     * поверх вуали, синей обводкой, с подписью и линией к ней.
     */
    private void drawCoach(Canvas cv) {
        drawAll(cv);
        cv.drawColor(0xC8000000);
        float o = dp * 6;
        for (Hint h : hints) {
            for (Ctl c : h.ctls) {
                drawCtl(cv, c);
                tmp.set(c.r);
                tmp.inset(-o, -o);
                float rad = radOf(c) + o;
                cv.drawRoundRect(tmp, rad, rad, mark);
            }
        }
        cv.save();
        if (guideScale < 1f)
            cv.scale(guideScale, guideScale, (room.l + room.r) * .5f, (room.t + room.b) * .5f);
        float rad = dp * 14;
        for (Hint h : hints) {
            if (!h.inside) {
                // Линия от подписи к обводке: с какой стороны подпись, оттуда и линия.
                float px = Math.max(h.box.left, Math.min(h.box.right, h.target.centerX()));
                float py = Math.max(h.box.top, Math.min(h.box.bottom, h.target.centerY()));
                tmp.set(h.target);
                tmp.inset(-o, -o);
                float qx = Math.max(tmp.left, Math.min(tmp.right, px));
                float qy = Math.max(tmp.top, Math.min(tmp.bottom, py));
                line.setColor(Ui.ACCENT);
                line.setStrokeWidth(dp * 2);
                cv.drawLine(px, py, qx, qy, line);
                line.setStrokeWidth(dp * 1.5f);
                fill.setColor(Ui.ACCENT);
                cv.drawCircle(qx, qy, dp * 3.5f, fill);
            }
            fill.setColor(0xF217191D);
            cv.drawRoundRect(h.box, rad, rad, fill);
            stroke(0x4D3390EC);
            cv.drawRoundRect(h.box, rad, rad, line);
            float x = h.box.left + dp * 14, y = h.box.top + dp * 10;
            Paint.FontMetrics fm = hTitle.getFontMetrics();
            cv.drawText(h.title, x, y - fm.ascent, hTitle);
            y += lineH(hTitle) + dp * 4;
            fm = hSub.getFontMetrics();
            cv.drawText(h.sub, x, y - fm.ascent, hSub);
        }
        fill.setColor(Ui.ACCENT);
        float fr = coachFoot.height() / 2;
        cv.drawRoundRect(coachFoot, fr, fr, fill);
        uiText.setColor(0xFFFFFFFF);
        center(cv, footText(), coachFoot.centerX(), coachFoot.centerY(), uiText);
        cv.restore();
    }

    private float radOf(Ctl c) {
        if (c.kind == PEDAL) return u * 18;
        if (c.kind == DPAD) return u * 10;
        if (c.zone()) return dp * 16;
        return c.round ? Math.min(c.r.width(), c.r.height()) / 2 : c.r.height() / 2;
    }

    /**
     * Редактор: картинка притемнена, кнопки — без прозрачности, у каждой пунктир; поля
     * стика и ползунка — прямоугольниками с подписью (в игре они почти невидимы, а
     * двигать их тоже надо). Пока тащат, панелей нет: не мешают видеть, куда ставишь.
     */
    private void drawEdit(Canvas cv) {
        cv.drawColor(0x8C000000);
        float o = dp * 3;
        // Сначала поля, потом кнопки: перетащенное поле не закрывает кнопку, на которую легло.
        for (int pass = 0; pass < 2; pass++) for (Ctl c : ctls) {
            if (c.hidden || c.zone() != (pass == 0)) continue;
            if (c.zone()) {
                fill.setColor(0x4D3390EC);
                cv.drawRoundRect(c.r, dp * 16, dp * 16, fill);
                center(cv, c.label, c.r.centerX(), c.r.centerY(), small);
            } else drawCtl(cv, c);
            float rad = radOf(c);
            tmp.set(c.r);
            tmp.inset(-o, -o);
            boolean on = c.id.equals(sel);
            cv.drawRoundRect(tmp, rad + o, rad + o, on ? mark : dash);
        }
        if (dragging) return;
        drawPanel(cv, barR);
        drawBtn(cv, bReset, "Сбросить", false, press == UI_RESET);
        if (!bShow.isEmpty()) drawBtn(cv, bShow, showLabel(), false, press == UI_SHOW);
        drawBtn(cv, bDone, "Готово", true, press == UI_DONE);
        if (!toolOn) return;
        Ctl c = find(sel);
        Place p = c == null ? null : places.get(c.id);
        int pct = p == null ? 100 : p.pct;
        drawPanel(cv, toolR);
        uiText.setTextSize(sp(getContext(), 22));
        drawBtn(cv, tMinus, "−", false, press == UI_MINUS, pct > PCT_MIN);
        drawBtn(cv, tPlus, "+", false, press == UI_PLUS, pct < PCT_MAX);
        uiText.setTextSize(sp(getContext(), 15));
        uiText.setColor(Ui.TEXT2);
        center(cv, pct + " %", tPct.centerX(), tPct.centerY(), uiText);
        if (!tHide.isEmpty()) drawBtn(cv, tHide, "Скрыть", false, press == UI_HIDE);
    }

    private void drawPanel(Canvas cv, RectF r) {
        float rad = dp * 16;
        fill.setColor(0xF217191D);
        cv.drawRoundRect(r, rad, rad, fill);
        stroke(0x33FFFFFF);
        cv.drawRoundRect(r, rad, rad, line);
    }

    private void drawBtn(Canvas cv, RectF r, String s, boolean primary, boolean down) {
        drawBtn(cv, r, s, primary, down, true);
    }

    private void drawBtn(Canvas cv, RectF r, String s, boolean primary, boolean down, boolean enabled) {
        float rad = dp * 12;
        fill.setColor(primary ? (down ? 0xFF2A78C6 : Ui.ACCENT) : (down ? 0xFF33373F : Ui.SURFACE2));
        cv.drawRoundRect(r, rad, rad, fill);
        uiText.setColor(primary ? 0xFFFFFFFF : enabled ? Ui.TEXT : 0x66E8EAED);
        center(cv, s, r.centerX(), r.centerY(), uiText);
    }

    private void stroke(int color) {
        line.setColor(color);
    }

    /** Значок нужного цвета и размера; один на (значок, размер) — не создаём на каждом кадре. */
    private Drawable icon(int res, int color, int size) {
        long key = ((long) res << 16) | (size & 0xFFFF);
        Drawable d = icons.get(key);
        if (d == null) {
            d = Ui.icon(getContext(), res, color, size);
            if (d == null) return null;
            icons.put(key, d);
        }
        d.setTint(color);
        return d;
    }

    private void drawIcon(Canvas cv, int res, int color, float size, float x, float y) {
        int s = Math.round(size);
        Drawable d = icon(res, color, s);
        if (d == null) return;
        cv.save();
        cv.translate(x - s / 2f, y - s / 2f);
        d.draw(cv);
        cv.restore();
    }

    /** Насколько кнопка «вдавлена» (0..1): нажатие и отпускание — за 60 мс. */
    private float pressK(Ctl c) {
        float p = Math.min(1f, (SystemClock.uptimeMillis() - c.at) / 60f);
        if (p < 1f) postInvalidateOnAnimation();
        return c.ptr >= 0 ? p : 1f - p;
    }

    /**
     * Кнопка как у Xbox Cloud Gaming: тёмный диск, тонкое кольцо и буква цвета кнопки;
     * нажата — залита своим цветом, буква белая, сама чуть меньше (0,92) — «вдавилась».
     * Бесцветные (LB, RB, View, Menu, шестерёнка, руль ‹ ›) нажатыми — синие.
     */
    private void drawButton(Canvas cv, Ctl c) {
        boolean on = c.ptr >= 0;
        float k = pressK(c), sc = 1f - 0.08f * k;
        float x = c.r.centerX(), y = c.r.centerY();
        cv.save();
        cv.scale(sc, sc, x, y);
        float rad = c.round ? Math.min(c.r.width(), c.r.height()) / 2 : c.r.height() / 2;
        int fg;
        if (c.color != 0) {
            fill.setColor(on ? c.color : DISC);
            cv.drawRoundRect(c.r, rad, rad, fill);
            line.setStrokeWidth(dp * 2);
            stroke(on ? c.color : withAlpha(c.color, 0xE6));
            cv.drawRoundRect(c.r, rad, rad, line);
            line.setStrokeWidth(dp * 1.5f);
            fg = on ? 0xFFFFFFFF : c.color;
        } else {
            fill.setColor(on ? Ui.ACCENT : DISC);
            cv.drawRoundRect(c.r, rad, rad, fill);
            stroke(on ? 0xE6FFFFFF : 0x59FFFFFF);
            cv.drawRoundRect(c.r, rad, rad, line);
            fg = on ? 0xFFFFFFFF : Ui.TEXT;
        }
        if (c.icon != 0) {
            float s = Math.min(c.r.width(), c.r.height()) * (c.kind == SBTN ? 0.5f : 0.48f);
            drawIcon(cv, c.icon, fg, s, x, y);
        } else {
            text.setColor(fg);
            text.setTextSize(c.label.length() == 1 ? u * 26 : u * 16);
            center(cv, c.label, x, y, text);
            text.setColor(0xFFFFFFFF);
        }
        cv.restore();
    }

    /**
     * Дуга руля: тонкая дуга, риска в центре и метка, где руль сейчас. Отклонён — метка и
     * дуга от центра до неё синие. При наклоне под дугой лёгкая подложка: её можно нажать.
     */
    private void drawIndicator(Canvas cv, Ctl c) {
        float s = Math.max(-1f, Math.min(1f, lx / 32767f));
        if (editing || coach) s = 0;
        boolean off = Math.abs(s) > 0.02f;
        float w = c.r.width(), ccx = c.r.centerX();
        if (steerMode == TILT) {
            fill.setColor(c.ptr >= 0 ? 0xCC33373F : 0x661B1D22);
            float rad = c.r.height() / 2;
            cv.drawRoundRect(c.r, rad, rad, fill);
        }
        // Дуга — кусок круга ±40°: хорда 80 % ширины, верх дуги на трети высоты.
        double th = Math.toRadians(40);
        float half = w * 0.4f, rr = (float) (half / Math.sin(th));
        float top = c.r.top + c.r.height() * 0.32f, ccy = top + rr;
        tmp.set(ccx - rr, top, ccx + rr, top + rr * 2);
        arc.setStrokeWidth(u * 4);
        arc.setColor(0x80FFFFFF);
        cv.drawArc(tmp, -130, 80, false, arc);
        if (off) {
            arc.setColor(Ui.ACCENT);
            cv.drawArc(tmp, -90, 40 * s, false, arc);
        }
        arc.setStrokeWidth(u * 2.5f);
        arc.setColor(0xCCFFFFFF);
        cv.drawLine(ccx, top - u * 7, ccx, top + u * 5, arc);
        double a = Math.toRadians(-90 + 40 * s);
        float mx = ccx + (float) (rr * Math.cos(a)), my = ccy + (float) (rr * Math.sin(a));
        fill.setColor(off ? Ui.ACCENT : 0xFFE8EAED);
        cv.drawCircle(mx, my, u * 7, fill);
        stroke(0xE6FFFFFF);
        cv.drawCircle(mx, my, u * 7, line);
    }

    /**
     * Педаль: тёмная полоса, сверху значок (газ — шевроны вверх, тормоз — вниз), внизу
     * мелкая подпись. Нажата — снизу поднимается заливка: зелёная у газа, красная у
     * тормоза, высотой — сила. При «Плавно» — риска, выше которой педаль до упора.
     */
    private void drawPedal(Canvas cv, Ctl c) {
        boolean on = c.ptr >= 0;
        float rad = u * 18;
        fill.setColor(0x991B1D22);
        cv.drawRoundRect(c.r, rad, rad, fill);
        if (on) {
            float top = c.r.bottom - c.r.height() * c.val / 255f;
            cv.save();
            cv.clipRect(c.r.left, top, c.r.right, c.r.bottom);
            fill.setColor(withAlpha(c.color, 0xCC));
            cv.drawRoundRect(c.r, rad, rad, fill);
            cv.restore();
        }
        stroke(on ? 0xE6FFFFFF : 0x59FFFFFF);
        cv.drawRoundRect(c.r, rad, rad, line);
        if (!pedalFull) {
            float y = c.r.bottom - c.r.height() * (1f - PEDAL_TOP);
            stroke(0x40FFFFFF);
            cv.drawLine(c.r.left + c.r.width() * 0.3f, y, c.r.right - c.r.width() * 0.3f, y, line);
        }
        float is = Math.min(u * 34, c.r.width() * 0.5f);
        drawIcon(cv, c.icon, on ? 0xFFFFFFFF : c.color, is, c.r.centerX(), c.r.top + u * 10 + is / 2);
        tiny.setColor(on ? 0xFFFFFFFF : 0xB3FFFFFF);
        center(cv, c.tag, c.r.centerX(), c.r.bottom - u * 18, tiny);
    }

    private void drawDpad(Canvas cv, Ctl c) {
        float cell = c.r.width() / 3, rad = u * 10;
        float l = c.r.left, t = c.r.top;
        path.reset();
        path.addRoundRect(l + cell, t, l + 2 * cell, t + 3 * cell, rad, rad, Path.Direction.CW);
        Path h = path2;
        h.reset();
        h.addRoundRect(l, t + cell, l + 3 * cell, t + 2 * cell, rad, rad, Path.Direction.CW);
        path.op(h, Path.Op.UNION);
        fill.setColor(DISC);
        cv.drawPath(path, fill);
        stroke(0x59FFFFFF);
        cv.drawPath(path, line);
        // Нажатые стороны — синим.
        fill.setColor(Ui.ACCENT);
        if ((c.val & Gamepad.UP) != 0) arm(cv, l + cell, t, cell, rad);
        if ((c.val & Gamepad.DOWN) != 0) arm(cv, l + cell, t + 2 * cell, cell, rad);
        if ((c.val & Gamepad.LEFT) != 0) arm(cv, l, t + cell, cell, rad);
        if ((c.val & Gamepad.RIGHT) != 0) arm(cv, l + 2 * cell, t + cell, cell, rad);
        // Стрелки-треугольники в каждой стороне.
        fill.setColor(0xE6FFFFFF);
        float cx = c.r.centerX(), cy = c.r.centerY(), a = cell * 0.18f;
        tri(cv, cx, t + cell / 2, 0, -1, a);
        tri(cv, cx, t + 2.5f * cell, 0, 1, a);
        tri(cv, l + cell / 2, cy, -1, 0, a);
        tri(cv, l + 2.5f * cell, cy, 1, 0, a);
    }

    private void arm(Canvas cv, float x, float y, float cell, float rad) {
        tmp.set(x, y, x + cell, y + cell);
        cv.drawRoundRect(tmp, rad, rad, fill);
    }

    /** Треугольник остриём в сторону (dx, dy). */
    private void tri(Canvas cv, float x, float y, int dx, int dy, float a) {
        Path p = path2;
        p.reset();
        p.moveTo(x + dx * a, y + dy * a);
        p.lineTo(x - dx * a * 0.6f + dy * a, y - dy * a * 0.6f + dx * a);
        p.lineTo(x - dx * a * 0.6f - dy * a, y - dy * a * 0.6f - dx * a);
        p.close();
        cv.drawPath(p, fill);
    }

    private void drawStick(Canvas cv, Ctl c) {
        if (c.ptr < 0) {
            // Пока не трогают — бледное кольцо посередине поля и подпись: здесь стик.
            // Поле могли ужать в редакторе — кольцо не шире поля.
            float x = c.r.centerX(), y = c.r.centerY();
            float rr = Math.min(c.radius * 0.7f, Math.min(c.r.width(), c.r.height()) / 2 - dp * 4);
            fill.setColor(0x661B1D22);
            cv.drawCircle(x, y, rr, fill);
            stroke(0x40FFFFFF);
            cv.drawCircle(x, y, rr, line);
            small.setAlpha(0x99);
            center(cv, c.label, x, y, small);
            small.setAlpha(0xFF);
            return;
        }
        fill.setColor(0x801B1D22);
        cv.drawCircle(c.sx, c.sy, c.radius, fill);
        stroke(0x80FFFFFF);
        cv.drawCircle(c.sx, c.sy, c.radius, line);
        fill.setColor(Ui.ACCENT);
        cv.drawCircle(c.sx + c.kx, c.sy + c.ky, c.radius * 0.45f, fill);
        stroke(0xE6FFFFFF);
        cv.drawCircle(c.sx + c.kx, c.sy + c.ky, c.radius * 0.45f, line);
    }

    /**
     * Ползунок. В покое — две бледные стрелки ‹ › посреди поля: «здесь руль, веди вбок».
     * Под пальцем — тонкая дорожка на весь ход, риска центра и бегунок; от центра до
     * бегунка дорожка синяя.
     */
    private void drawSlider(Canvas cv, Ctl c) {
        if (c.ptr < 0) {
            float x = c.r.centerX(), y = c.r.centerY(), s = u * 40;
            drawIcon(cv, R.drawable.ic_chevron_left, 0x73FFFFFF, s, x - u * 30, y);
            drawIcon(cv, R.drawable.ic_chevron_right, 0x73FFFFFF, s, x + u * 30, y);
            return;
        }
        float x0 = c.sx, y = c.sy, th = u * 8, tr = th / 2;
        tmp.set(x0 - travel, y - tr, x0 + travel, y + tr);
        fill.setColor(0xB31B1D22);
        cv.drawRoundRect(tmp, tr, tr, fill);
        stroke(0x59FFFFFF);
        cv.drawRoundRect(tmp, tr, tr, line);
        boolean off = steer != 0;
        if (off) {
            tmp2.set(Math.min(x0, x0 + c.kx), y - tr, Math.max(x0, x0 + c.kx), y + tr);
            fill.setColor(Ui.ACCENT);
            cv.drawRoundRect(tmp2, tr, tr, fill);
        }
        arc.setStrokeWidth(u * 2.5f);
        arc.setColor(0xCCFFFFFF);
        cv.drawLine(x0, y - u * 14, x0, y + u * 14, arc);
        float kr = u * 18;
        fill.setColor(off ? Ui.ACCENT : 0xFFE8EAED);
        cv.drawCircle(x0 + c.kx, y, kr, fill);
        stroke(0xE6FFFFFF);
        cv.drawCircle(x0 + c.kx, y, kr, line);
    }

    private static void center(Canvas cv, String s, float x, float y, Paint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        cv.drawText(s, x, y - (fm.ascent + fm.descent) / 2, p);
    }

    private static int withAlpha(int c, int a) { return (c & 0x00FFFFFF) | (a << 24); }
}
