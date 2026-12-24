package ru.raketo4ka.ryadom;

import android.view.KeyEvent;

/** Коды клавиш Android → виртуальные клавиши Windows (то, что понимает c=v&k=…). */
final class Keys {
    private Keys() { }

    static final int BACK = 8, TAB = 9, ENTER = 13, ESC = 27, SPACE = 32, DEL = 46;
    static final int LEFT = 37, UP = 38, RIGHT = 39, DOWN = 40;
    static final int WIN = 91;

    /** Служебные клавиши. Буквы и цифры сюда не входят — они идут текстом. */
    static int vkOf(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DEL: return BACK;
            case KeyEvent.KEYCODE_FORWARD_DEL: return DEL;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return ENTER;
            case KeyEvent.KEYCODE_TAB: return TAB;
            case KeyEvent.KEYCODE_ESCAPE: return ESC;
            case KeyEvent.KEYCODE_DPAD_LEFT: return LEFT;
            case KeyEvent.KEYCODE_DPAD_UP: return UP;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return RIGHT;
            case KeyEvent.KEYCODE_DPAD_DOWN: return DOWN;
            case KeyEvent.KEYCODE_MOVE_HOME: return 36;
            case KeyEvent.KEYCODE_MOVE_END: return 35;
            case KeyEvent.KEYCODE_PAGE_UP: return 33;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 34;
            case KeyEvent.KEYCODE_INSERT: return 45;
            default:
                if (code >= KeyEvent.KEYCODE_F1 && code <= KeyEvent.KEYCODE_F12) return 112 + (code - KeyEvent.KEYCODE_F1);
                return 0;
        }
    }

    private static final String RU = "йцукенгшщзхъфывапролджэячсмитьбюё";
    private static final String EN = "qwertyuiop[]asdfghjkl;'zxcvbnm,.`";

    /**
     * Клавиша Windows для символа — нужна, когда залип Ctrl/Alt/Win: «Ctrl+с»
     * набранное по-русски — это та же клавиша, что Ctrl+C. 0 — не клавиша.
     */
    static int vkOfChar(char ch) {
        char c = Character.toLowerCase(ch);
        int r = RU.indexOf(c);
        if (r >= 0) c = EN.charAt(r);
        if (c >= 'a' && c <= 'z') return Character.toUpperCase(c);
        if (c >= '0' && c <= '9') return c;
        switch (c) {
            case ' ': return SPACE;
            case '-': return 189;
            case '=': return 187;
            case '[': return 219;
            case ']': return 221;
            case '\\': return 220;
            case ';': return 186;
            case '\'': return 222;
            case ',': return 188;
            case '.': return 190;
            case '/': return 191;
            case '`': return 192;
            default: return 0;
        }
    }
}
