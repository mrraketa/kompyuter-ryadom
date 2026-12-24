package ru.raketo4ka.ryadom;

import android.os.Build;
import android.view.View;
import android.view.WindowInsets;

/**
 * Отступы от системных полос. С targetSdk 35 Android 15 рисует окно под
 * полосами всегда, поэтому отступы ставим сами — на всех версиях одинаково.
 */
final class Insets {
    private Insets() { }

    interface Sink { void on(int left, int top, int right, int bottom, int ime); }

    static void listen(View v, Sink s) {
        v.setOnApplyWindowInsetsListener((view, in) -> {
            int[] r = read(in);
            s.on(r[0], r[1], r[2], r[3], r[4]);
            return in;
        });
        v.requestApplyInsets();
    }

    /** {слева, сверху, справа, снизу (полосы), высота клавиатуры}. */
    static int[] read(WindowInsets in) {
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets b = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            android.graphics.Insets k = in.getInsets(WindowInsets.Type.ime());
            return new int[] { b.left, b.top, b.right, b.bottom, Math.max(0, k.bottom) };
        }
        return legacy(in);
    }

    @SuppressWarnings("deprecation")
    private static int[] legacy(WindowInsets in) {
        int bottom = in.getSystemWindowInsetBottom();
        int stable = in.getStableInsetBottom();
        // Ниже 30 клавиатура входит в «системный» отступ снизу: всё, что больше
        // обычной полосы навигации, — это она.
        int ime = bottom > stable + 80 ? bottom - stable : 0;
        return new int[] { in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(),
                in.getSystemWindowInsetRight(), ime > 0 ? stable : bottom, ime };
    }
}
