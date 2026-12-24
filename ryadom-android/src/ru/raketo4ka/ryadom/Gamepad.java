package ru.raketo4ka.ryadom;

import android.os.Build;
import android.os.CombinedVibration;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * Геймпад, подключённый к телефону (Xbox по Bluetooth и похожие). Собирает его
 * состояние из событий Android и отдаёт кадром для компьютера — 14 байт, как у
 * XInput: кнопки, курки 0..255, стики −32768..32767, вверх — плюс. Мёртвую зону
 * не вырезаем: это делает компьютер, тут только обрезаем края. И трясёт моторами
 * самого геймпада, когда просит игра (не телефоном).
 *
 * Все методы, кроме rumble, — из главного потока; rumble зовёт поток канала ввода.
 */
final class Gamepad {
    // Биты кнопок XInput (XUSB).
    static final int UP = 0x0001, DOWN = 0x0002, LEFT = 0x0004, RIGHT = 0x0008;
    static final int START = 0x0010, BACK = 0x0020, LTHUMB = 0x0040, RTHUMB = 0x0080;
    static final int LB = 0x0100, RB = 0x0200, A = 0x1000, B = 0x2000, X = 0x4000, Y = 0x8000;

    /** Всё отпущено, стики в центре. Не менять: на него ссылаются как на «нейтраль». */
    static final byte[] NEUTRAL = { (byte) 0xB0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0 };

    // Крестовина бывает и клавишами, и осью «шляпки» (у Xbox — осью). Храним раздельно и
    // складываем: иначе отпускание по одному источнику гасило бы нажатие по другому.
    private int keyBits, hatBits;
    private int ltAxis, rtAxis, ltKey, rtKey;
    private int lx, ly, rx, ry;
    private volatile int deviceId = -1;
    private volatile String name = "";
    // Правый стик: у Xbox и DualShock это Z/RZ, у части других — RX/RY.
    private int axisRx = MotionEvent.AXIS_Z, axisRy = MotionEvent.AXIS_RZ;

    String name() { return name; }

    int deviceId() { return deviceId; }

    /** Событие от геймпада или джойстика, а не от клавиатуры и не от экранной клавиатуры. */
    private static boolean fromPad(InputEvent e) {
        // Источник самого события — геймпад: так приходят и нажатия, переданные
        // системой (input gamepad), у которых устройство виртуальное. Стрелки
        // экранной клавиатуры приходят с источником «клавиатура» и сюда не попадут.
        if ((e.getSource() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (e.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) return true;
        InputDevice d = e.getDevice();
        if (d == null || d.isVirtual()) return false;
        int s = d.getSources();
        return (s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    /**
     * Наша ли это клавиша. Кнопку Xbox (BUTTON_MODE) не берём — она системе. BACK бывает
     * кнопкой «View» на старых раскладках Xbox; от геймпада это кнопка, а не «назад».
     */
    static boolean isPadKey(KeyEvent e) {
        int c = e.getKeyCode();
        if (bit(c) == 0 && c != KeyEvent.KEYCODE_BUTTON_L2 && c != KeyEvent.KEYCODE_BUTTON_R2) return false;
        return fromPad(e);
    }

    static boolean isPadMotion(MotionEvent e) {
        return e.isFromSource(InputDevice.SOURCE_JOYSTICK) && e.getActionMasked() == MotionEvent.ACTION_MOVE
                && fromPad(e);
    }

    private static int bit(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A: return A;
            case KeyEvent.KEYCODE_BUTTON_B: return B;
            case KeyEvent.KEYCODE_BUTTON_X: return X;
            case KeyEvent.KEYCODE_BUTTON_Y: return Y;
            case KeyEvent.KEYCODE_BUTTON_L1: return LB;
            case KeyEvent.KEYCODE_BUTTON_R1: return RB;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_BACK: return BACK;
            case KeyEvent.KEYCODE_BUTTON_START:
            case KeyEvent.KEYCODE_MENU: return START;
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return LTHUMB;
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return RTHUMB;
            case KeyEvent.KEYCODE_DPAD_UP: return UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return RIGHT;
            case KeyEvent.KEYCODE_DPAD_UP_LEFT: return UP | LEFT;
            case KeyEvent.KEYCODE_DPAD_UP_RIGHT: return UP | RIGHT;
            case KeyEvent.KEYCODE_DPAD_DOWN_LEFT: return DOWN | LEFT;
            case KeyEvent.KEYCODE_DPAD_DOWN_RIGHT: return DOWN | RIGHT;
            default: return 0;
        }
    }

    /**
     * Запомнить, с какого геймпада ввод. Взяли другой — начинаем с чистого состояния:
     * кнопки, зажатые на прежнем, на этом никто не отпустит.
     */
    void use(InputDevice d) {
        if (d == null || d.getId() == deviceId) return;
        reset();
        deviceId = d.getId();
        name = d.getName() == null ? "" : d.getName();
        boolean z = d.getMotionRange(MotionEvent.AXIS_Z, InputDevice.SOURCE_JOYSTICK) != null;
        axisRx = z ? MotionEvent.AXIS_Z : MotionEvent.AXIS_RX;
        axisRy = z ? MotionEvent.AXIS_RZ : MotionEvent.AXIS_RY;
    }

    /** Геймпад отключился — забыть его. */
    void forget() {
        reset();
        deviceId = -1;
        name = "";
    }

    /** Всё отпустить (свернули приложение, геймпад пропал). */
    void reset() {
        keyBits = hatBits = 0;
        ltAxis = rtAxis = ltKey = rtKey = 0;
        lx = ly = rx = ry = 0;
    }

    /** Нажатие или отпускание. Автоповтор ничего не меняет. */
    void key(KeyEvent e) {
        if (e.getRepeatCount() > 0) return;
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (!down && e.getAction() != KeyEvent.ACTION_UP) return;
        int c = e.getKeyCode();
        if (c == KeyEvent.KEYCODE_BUTTON_L2) ltKey = down ? 255 : 0;
        else if (c == KeyEvent.KEYCODE_BUTTON_R2) rtKey = down ? 255 : 0;
        else if (down) keyBits |= bit(c);
        else keyBits &= ~bit(c);
    }

    /**
     * Стики, курки и «шляпка». Промежуточные отсчёты пачки (historical) не нужны:
     * кадр уходит не чаще раза в 4 мс, и важно последнее положение.
     */
    void motion(MotionEvent e) {
        lx = stick(e.getAxisValue(MotionEvent.AXIS_X));
        ly = stick(-e.getAxisValue(MotionEvent.AXIS_Y));       // у Android вниз — плюс, у XInput вверх
        rx = stick(e.getAxisValue(axisRx));
        ry = stick(-e.getAxisValue(axisRy));
        // Xbox шлёт курок двумя осями сразу (LTRIGGER и BRAKE), другие — одной из них.
        ltAxis = trigger(Math.max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE)));
        rtAxis = trigger(Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS)));
        float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X), hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
        hatBits = (hx < -0.5f ? LEFT : hx > 0.5f ? RIGHT : 0) | (hy < -0.5f ? UP : hy > 0.5f ? DOWN : 0);
    }

    /**
     * Человек действительно взялся за геймпад, а не стик чуть дрожит в покое. По этому
     * прячем круглые кнопки: от дрожания они исчезали бы сразу после касания экрана.
     */
    boolean deliberate() {
        int lim = 32767 / 4;
        return keyBits != 0 || hatBits != 0 || Math.max(ltAxis, ltKey) > 25 || Math.max(rtAxis, rtKey) > 25
                || Math.abs(lx) > lim || Math.abs(ly) > lim || Math.abs(rx) > lim || Math.abs(ry) > lim;
    }

    private static int stick(float v) {
        if (Float.isNaN(v)) return 0;
        int i = Math.round(v < 0 ? v * 32768f : v * 32767f);
        return Math.max(-32768, Math.min(32767, i));
    }

    private static int trigger(float v) {
        if (Float.isNaN(v)) return 0;
        return Math.max(0, Math.min(255, Math.round(v * 255f)));
    }

    /** Кадр состояния: B0 01, кнопки, курки, LX LY RX RY — числа младшим байтом вперёд. */
    byte[] frame() {
        byte[] f = new byte[14];
        f[0] = (byte) 0xB0;
        f[1] = 1;
        int b = keyBits | hatBits;
        f[2] = (byte) b;
        f[3] = (byte) (b >> 8);
        f[4] = (byte) Math.max(ltAxis, ltKey);
        f[5] = (byte) Math.max(rtAxis, rtKey);
        put16(f, 6, lx);
        put16(f, 8, ly);
        put16(f, 10, rx);
        put16(f, 12, ry);
        return f;
    }

    static void put16(byte[] f, int o, int v) {
        f[o] = (byte) v;
        f[o + 1] = (byte) (v >> 8);
    }

    private static int get16(byte[] f, int o) { return (short) ((f[o] & 0xFF) | (f[o + 1] << 8)); }

    /**
     * Два кадра в один: геймпад в руке и сенсорный на экране. Компьютер видит один Xbox,
     * поэтому складываем, а не выбираем: кнопки — нажата на любом, курок — сильнее нажатый,
     * стик — отклонённый дальше (по каждой оси). Иначе лежащий геймпад «отпускал» бы газ на стекле.
     */
    static byte[] merge(byte[] a, byte[] b) {
        byte[] f = a.clone();
        f[2] = (byte) (a[2] | b[2]);
        f[3] = (byte) (a[3] | b[3]);
        f[4] = (byte) Math.max(a[4] & 0xFF, b[4] & 0xFF);
        f[5] = (byte) Math.max(a[5] & 0xFF, b[5] & 0xFF);
        for (int o = 6; o < 14; o += 2) {
            int x = get16(a, o), y = get16(b, o);
            put16(f, o, Math.abs(y) > Math.abs(x) ? y : x);
        }
        return f;
    }

    /**
     * Моторы геймпада: large — левый, тяжёлый; small — правый, лёгкий; 0..255, оба 0 — стоп.
     * Игра держит вибрацию, пока не пришлёт новую силу, поэтому включаем бесконечный
     * повтор, а останавливаем явно. Моторов два — каждому свою силу; один — сильнейшую
     * из двух. Нет моторов — ничего. Телефон не трясём.
     */
    void rumble(int large, int small) {
        InputDevice d = InputDevice.getDevice(deviceId);
        if (d == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 31) rumble31(d, large, small);
            else rumbleOld(d, Math.max(large, small));
        } catch (RuntimeException ignored) {
            // Геймпад мог отключиться между проверкой и вызовом.
        }
    }

    private static VibrationEffect hold(int amp) {
        return VibrationEffect.createWaveform(new long[] { 1000 }, new int[] { Math.max(0, Math.min(255, amp)) }, 0);
    }

    private static void rumble31(InputDevice d, int large, int small) {
        VibratorManager vm = d.getVibratorManager();
        int[] ids = vm.getVibratorIds();
        if (ids.length == 0) return;
        if (large == 0 && small == 0) {
            vm.cancel();
            return;
        }
        // У Xbox первый мотор — левый, тяжёлый (так их нумерует Android для «rumble»).
        if (ids.length >= 2) {
            vm.vibrate(CombinedVibration.startParallel()
                    .addVibrator(ids[0], hold(large))
                    .addVibrator(ids[1], hold(small))
                    .combine());
        } else vm.vibrate(CombinedVibration.createParallel(hold(Math.max(large, small))));
    }

    @SuppressWarnings("deprecation")
    private static void rumbleOld(InputDevice d, int amp) {
        Vibrator v = d.getVibrator();
        if (v == null || !v.hasVibrator()) return;
        if (amp == 0) v.cancel();
        else v.vibrate(hold(amp));
    }
}
