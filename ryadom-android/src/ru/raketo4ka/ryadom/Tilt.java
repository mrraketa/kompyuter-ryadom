package ru.raketo4ka.ryadom;

import android.app.Activity;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.SystemClock;
import android.view.Display;
import android.view.Surface;

/**
 * Руль наклоном: телефон в ландшафте держат двумя руками и поворачивают, как руль, —
 * угол поворота вокруг оси, глядящей из экрана, становится левым стиком по горизонтали.
 *
 * Как считаем. Датчик даёт направление «вверх» (против силы тяжести) в осях самого
 * телефона: у игрового вектора поворота это третья строка матрицы поворота, у
 * акселерометра — само показание в покое. Переводим его в оси экрана с учётом того,
 * каким боком повёрнута картинка (90 или 270), и берём угол этой стрелки от «вверх
 * экрана». Наклон телефона назад (экраном к небу) угол не меняет — меняется только
 * длина проекции; когда телефон лежит почти плашмя, стрелка короткая и шумная, такие
 * отсчёты пропускаем.
 *
 * Дальше (его слово 06.10.2026: «руль не очень удобный, надо доделать»):
 *  - центр. Как держат телефон, когда слой включили или вернулись в приложение, — это
 *    и есть «прямо» (первый отсчёт после start). Отдельная кнопка «Выровнять» не нужна;
 *    перевыровнять — касание дуги руля наверху (recenter);
 *  - фильтр One Euro (Casiez, 2012) вместо постоянного сглаживания. Постоянное либо
 *    дрожит в покое, либо запаздывает на быстром повороте. Здесь частота среза растёт
 *    со скоростью поворота: держишь ровно — сильное сглаживание, рвёшь руль — почти
 *    без задержки. Подобрано моделью (30° за 150 мс, шум датчика 0,15–1°): задержка
 *    20–40 мс, в покое разброс меньше 0,3° — это внутри мёртвой зоны;
 *  - мёртвая зона ±1,5° и кривая отклика (curve): у центра точнее, к краям быстрее —
 *    как у руля в Forza на геймпаде;
 *  - полный поворот при заданном угле (20/30/40/50°).
 *
 * Игровой вектор поворота (без компаса) — сплав гироскопа и акселерометра: не дрожит
 * от вибрации в руке и не тянется за магнитами. Нет его — акселерометр; у него шум
 * больше, и частота среза в покое ниже. Всё в главном потоке.
 */
final class Tilt implements SensorEventListener {
    interface Sink { void onSteer(int lx); }

    /** Мёртвая зона в градусах: руку ровно не удержать, машину не должно водить от дыхания. */
    static final float DEAD = 1.5f;

    // One Euro: частота среза в покое (Гц), прибавка на каждый градус в секунду, срез для скорости.
    private static final float BETA = 0.05f, D_CUTOFF = 1f;

    private final Activity act;
    private final Sink sink;
    private final SensorManager sm;
    private final Sensor sensor;
    private final boolean fused;
    private final float minCutoff;
    private final float[] rm = new float[9];
    private boolean on, primed, wantCenter;
    private float raw, smooth, dSmooth, prevA, center, lock = 30f;
    private long prevT;
    private int last;
    private int rotation = Surface.ROTATION_90;
    private long rotAt;

    Tilt(Activity a, Sink s) {
        act = a;
        sink = s;
        sm = a.getSystemService(SensorManager.class);
        Sensor g = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
        fused = g != null;
        sensor = g != null ? g : sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        minCutoff = fused ? 1f : 0.6f;
    }

    /** Есть ли чем мерить наклон. Нет — руль ползунком. */
    boolean usable() { return sensor != null; }

    void setLock(float deg) { lock = Math.max(DEAD + 1f, deg); }

    /**
     * Отклик руля: x — отклонение −1..1, ответ того же знака. Линейная часть (0,4) не даёт
     * центру стать «ватным», степенная (0,6·|x|^1,8) разгоняет к краям: мелкие поправки
     * на прямой точные, а до упора не надо выворачивать руки. Тот же отклик у ползунка.
     */
    static float curve(float x) {
        float a = Math.min(1f, Math.abs(x));
        return Math.signum(x) * (0.4f * a + 0.6f * (float) Math.pow(a, 1.8));
    }

    /** «Выровнять»: как держишь сейчас — это прямо. Отсчётов ещё не было — по первому. */
    void recenter() {
        if (!primed) {
            wantCenter = true;
            return;
        }
        center = raw;
        smooth = 0;
        dSmooth = 0;
        prevA = 0;
        emit();
    }

    /** Включить. Центр — по первому отсчёту: как держат телефон сейчас, так и прямо. */
    void start() {
        if (on || sensor == null) return;
        on = true;
        primed = false;
        wantCenter = true;
        rotAt = 0;
        sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME);
    }

    void stop() {
        if (!on) return;
        on = false;
        sm.unregisterListener(this);
        smooth = 0;
        if (last != 0) {
            last = 0;
            sink.onSteer(0);
        }
    }

    @Override public void onSensorChanged(SensorEvent e) {
        if (!on) return;
        float ux, uy, uz;
        if (fused) {
            SensorManager.getRotationMatrixFromVector(rm, e.values);
            ux = rm[6];
            uy = rm[7];
            uz = rm[8];
        } else {
            ux = e.values[0];
            uy = e.values[1];
            uz = e.values[2];
        }
        float n = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
        if (n < 1e-3f) return;
        ux /= n;
        uy /= n;
        // Куда повёрнута картинка, спрашиваем не на каждом отсчёте: переворот 90↔270
        // не меняет размеров окна, и onConfigurationChanged о нём не скажет.
        long now = SystemClock.uptimeMillis();
        if (now - rotAt > 500) {
            rotAt = now;
            rotation = rotation();
        }
        float sx, sy;
        switch (rotation) {
            case Surface.ROTATION_90: sx = -uy; sy = ux; break;
            case Surface.ROTATION_180: sx = -ux; sy = -uy; break;
            case Surface.ROTATION_270: sx = uy; sy = -ux; break;
            default: sx = ux; sy = uy; break;
        }
        // Телефон почти плашмя: «вверх» смотрит из экрана, угол на стекле — шум.
        if (sx * sx + sy * sy < 0.04f) return;
        // Повернул телефон по часовой — «вверх» на экране ушёл влево: руль вправо, плюс.
        raw = (float) Math.toDegrees(Math.atan2(-sx, sy));
        if (wantCenter) {
            wantCenter = false;
            center = raw;
        }
        float a = wrap(raw - center);
        if (!primed) {
            primed = true;
            smooth = a;
            prevA = a;
            dSmooth = 0;
            prevT = e.timestamp;
        } else {
            // Шаг по времени — по меткам датчика: SENSOR_DELAY_GAME обещает около 50 Гц,
            // а на деле бывает и 100, и пропуски. Странные метки — как 20 мс.
            float te = (e.timestamp - prevT) / 1e9f;
            prevT = e.timestamp;
            if (!(te > 0.002f && te < 0.2f)) te = 0.02f;
            float dx = wrap(a - prevA) / te;
            prevA = a;
            dSmooth += alpha(D_CUTOFF, te) * (dx - dSmooth);
            float fc = minCutoff + BETA * Math.abs(dSmooth);
            smooth += alpha(fc, te) * (a - smooth);
        }
        emit();
    }

    /** Доля шага к новому значению для фильтра первого порядка с частотой среза fc. */
    private static float alpha(float fc, float te) {
        float tau = 1f / (2f * (float) Math.PI * fc);
        return 1f / (1f + tau / te);
    }

    private void emit() {
        float d = Math.abs(smooth);
        int lx = 0;
        if (d > DEAD) {
            float v = Math.min(1f, (d - DEAD) / (lock - DEAD));
            lx = Math.round(curve(Math.signum(smooth) * v) * 32767f);
        }
        if (lx == last) return;
        last = lx;
        sink.onSteer(lx);
    }

    private static float wrap(float a) {
        while (a > 180f) a -= 360f;
        while (a < -180f) a += 360f;
        return a;
    }

    private int rotation() {
        if (Build.VERSION.SDK_INT >= 30) {
            Display d = act.getDisplay();
            return d != null ? d.getRotation() : rotation;
        }
        return oldRotation();
    }

    @SuppressWarnings("deprecation")
    private int oldRotation() { return act.getWindowManager().getDefaultDisplay().getRotation(); }

    @Override public void onAccuracyChanged(Sensor s, int accuracy) { }
}
