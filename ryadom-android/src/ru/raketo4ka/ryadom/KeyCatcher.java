package ru.raketo4ka.ryadom;

import android.content.Context;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/**
 * Невидимый приёмник системной клавиатуры. Своё поле ввода ничего не хранит:
 * буквы сразу уходят на компьютер текстом, Backspace/Enter/стрелки — клавишами.
 * Клавиатуры, которые набирают слово «на черновик» (composing), тоже поддержаны:
 * шлём разницу между прошлым и новым черновиком — стёртое и дописанное.
 */
final class KeyCatcher extends View {
    interface Sink {
        void text(String s);

        /** Код виртуальной клавиши Windows. */
        void vk(int vk);
    }

    private final Sink sink;
    private String composing = "";

    KeyCatcher(Context c, Sink s) {
        super(c);
        sink = s;
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    @Override public boolean onCheckIsTextEditor() { return true; }

    @Override public InputConnection onCreateInputConnection(EditorInfo out) {
        // Обычный текст без подсказок. Раньше тут был «видимый пароль», чтобы
        // клавиатура не держала слово черновиком, — но vivo на поля паролей
        // подменяет клавиатуру своей «безопасной»: только английская раскладка
        // и другой размер. Черновик и так разбирается в composeTo.
        out.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        if (android.os.Build.VERSION.SDK_INT >= 24)
            out.hintLocales = new android.os.LocaleList(new java.util.Locale("ru"), java.util.Locale.ENGLISH);
        // NO_PERSONALIZED_LEARNING (Т-14): печатают на компьютер, бывает и пароль Windows —
        // клавиатура не должна заносить это в свой словарь и подсказки.
        out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_NONE;
        out.initialSelStart = 0;
        out.initialSelEnd = 0;
        composing = "";
        return new Conn(this);
    }

    private void emitText(String s) {
        if (s.isEmpty()) return;
        StringBuilder run = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\n') {
                if (run.length() > 0) { sink.text(run.toString()); run.setLength(0); }
                sink.vk(13);
            } else if (ch == '\t') {
                if (run.length() > 0) { sink.text(run.toString()); run.setLength(0); }
                sink.vk(9);
            } else run.append(ch);
        }
        if (run.length() > 0) sink.text(run.toString());
    }

    private void backspaces(int n) {
        for (int i = 0; i < n; i++) sink.vk(8);
    }

    /** Черновик сменился: стереть то, чего больше нет, и дописать новое. */
    private void composeTo(String now) {
        int common = 0;
        int max = Math.min(composing.length(), now.length());
        while (common < max && composing.charAt(common) == now.charAt(common)) common++;
        backspaces(composing.length() - common);
        emitText(now.substring(common));
        composing = now;
    }

    private final class Conn extends BaseInputConnection {
        Conn(View v) { super(v, false); }

        @Override public boolean commitText(CharSequence text, int pos) {
            composeTo(text.toString());
            composing = "";
            return true;
        }

        @Override public boolean setComposingText(CharSequence text, int pos) {
            composeTo(text.toString());
            return true;
        }

        @Override public boolean finishComposingText() {
            composing = "";
            return true;
        }

        @Override public boolean deleteSurroundingText(int before, int after) {
            if (!composing.isEmpty()) {
                int k = Math.min(before, composing.length());
                composing = composing.substring(0, composing.length() - k);
            }
            backspaces(before);
            for (int i = 0; i < after; i++) sink.vk(46);
            return true;
        }

        @Override public boolean deleteSurroundingTextInCodePoints(int before, int after) {
            return deleteSurroundingText(before, after);
        }

        @Override public boolean performEditorAction(int action) {
            sink.vk(13);
            return true;
        }

        @Override public boolean sendKeyEvent(KeyEvent e) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) handleKey(e);
            return true;
        }

        @Override public CharSequence getTextBeforeCursor(int n, int flags) { return composing; }

        @Override public CharSequence getTextAfterCursor(int n, int flags) { return ""; }
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_BACK) return super.onKeyDown(code, e);
        return handleKey(e) || super.onKeyDown(code, e);
    }

    private boolean handleKey(KeyEvent e) {
        int vk = Keys.vkOf(e.getKeyCode());
        if (vk != 0) {
            sink.vk(vk);
            return true;
        }
        int u = e.getUnicodeChar();
        if (u > 0) {
            emitText(new String(Character.toChars(u)));
            return true;
        }
        return false;
    }
}
