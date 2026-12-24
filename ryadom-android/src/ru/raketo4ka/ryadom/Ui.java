package ru.raketo4ka.ryadom;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Цвета и мелкие детали вида — те же, что у программы на компьютере: тёмный фон и синий акцент. */
final class Ui {
    private Ui() { }

    static final int BG = 0xFF0D0E10;
    static final int SURFACE = 0xFF17191D;
    static final int SURFACE2 = 0xFF22252B;
    static final int LINE = 0xFF2C3037;
    static final int TEXT = 0xFFE8EAED;
    // Вторичный текст: прежний #9AA0A6 на почти чёрном фоне давал APCA Lc около 50,
    // а подписям 12–15sp нужно 60 и больше.
    static final int TEXT2 = 0xFFB4BAC1;
    /** Синий для заливок: кнопка, выбранный сегмент, дорожка переключателя. */
    static final int ACCENT = 0xFF3390EC;
    /**
     * Синий для текста и значков на тёмном: ссылки, включённые плитки. Насыщенный ACCENT
     * буквами на тёмном читался плохо (Lc около 41) — в тёмной схеме Material и в ночной теме
     * Telegram для текста берут светлый тон того же синего.
     */
    static final int ACCENT_TEXT = 0xFF7AB8F7;
    static final int ACCENT_DIM = 0x333390EC;
    static final int OK = 0xFF3FB950;
    static final int DANGER = 0xFFE5534B;

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    static GradientDrawable roundStroke(int color, int stroke, int strokePx, float radiusPx) {
        GradientDrawable g = round(color, radiusPx);
        g.setStroke(strokePx, stroke);
        return g;
    }

    /** Фон с откликом на нажатие. */
    static Drawable press(Drawable base, float radiusPx) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), base, round(0xFFFFFFFF, radiusPx));
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static Drawable icon(Context c, int res, int color, int sizePx) {
        Drawable d = c.getDrawable(res);
        if (d == null) return null;
        d = d.mutate();
        d.setTint(color);
        d.setBounds(0, 0, sizePx, sizePx);
        return d;
    }

    /**
     * Переключатель справа от пункта — залитая дорожка с бегунком, как на компьютере, ноутбуке
     * и странице. Значок-контур toggle издалека читался картинкой: включённый отличался от
     * выключенного только цветом тонкой линии. Здесь видно по заливке и месту бегунка (Material 3).
     */
    static Drawable sw(Context c, boolean on) {
        GradientDrawable track = round(on ? ACCENT : SURFACE2, dp(c, 14));
        if (!on) track.setStroke(dp(c, 2), TEXT2);
        GradientDrawable knob = new GradientDrawable();
        knob.setShape(GradientDrawable.OVAL);
        knob.setColor(on ? 0xFFFFFFFF : TEXT2);
        LayerDrawable l = new LayerDrawable(new Drawable[] { track, knob });
        int w = dp(c, 46), h = dp(c, 28), k = dp(c, on ? 22 : 16);
        int x = dp(c, on ? 21 : 6), y = dp(c, on ? 3 : 6);
        l.setLayerInset(1, x, y, w - x - k, h - y - k);
        l.setBounds(0, 0, w, h);
        return l;
    }

    /** Крупная кнопка под палец: высота 52dp, скругление 14dp. */
    static TextView button(Context c, String s, boolean primary) {
        TextView b = text(c, s, 16, primary ? 0xFFFFFFFF : TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(c, 52));
        b.setPadding(dp(c, 20), 0, dp(c, 20), 0);
        float r = dp(c, 14);
        b.setBackground(press(round(primary ? ACCENT : SURFACE2, r), r));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    /**
     * Кнопка с значком сверху и подписью снизу — для панели в просмотре. Подпись
     * в две строки («Правый / щелчок»): ужимать кегль ниже 11sp хуже, чем перенести.
     * Значки прижаты к верху — так они на одной линии и при одно-, и при двухстрочной подписи.
     */
    static LinearLayout tile(Context c, int iconRes, String label) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        l.setMinimumHeight(dp(c, 80));
        l.setPadding(dp(c, 2), dp(c, 8), dp(c, 2), dp(c, 8));
        float r = dp(c, 14);
        l.setBackground(press(round(0x00000000, r), r));
        l.setClickable(true);
        l.setFocusable(true);
        View ic = new View(c);
        ic.setBackground(icon(c, iconRes, TEXT, dp(c, 26)));
        l.addView(ic, new LinearLayout.LayoutParams(dp(c, 26), dp(c, 26)));
        TextView t = text(c, label, 12, TEXT, false);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setSingleLine(false);
        t.setMaxLines(2);
        t.setLineSpacing(0, 0.95f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(c, 6);
        l.addView(t, lp);
        l.setContentDescription(label);
        return l;
    }

    /**
     * Показать диалог. Вид (поверхность, скругление, кнопки) задаёт тема Dialog.Ryadom,
     * а пояснение — только так: в диалоге Material оно берёт textColorPrimary, как заголовок.
     */
    static AlertDialog show(AlertDialog.Builder b) {
        // Т-16: диалог часто показывается из ответа фонового потока (ui.post) — окно к этому
        // времени могли закрыть, и show() у закрытого окна роняет приложение
        // (BadTokenException). Окно уходит — диалог не нужен, вызывающие проверяют null.
        Context c = b.getContext();
        while (c instanceof ContextWrapper && !(c instanceof Activity)) c = ((ContextWrapper) c).getBaseContext();
        if (c instanceof Activity && (((Activity) c).isFinishing() || ((Activity) c).isDestroyed())) return null;
        AlertDialog d = b.show();
        TextView m = d.findViewById(android.R.id.message);
        if (m != null) m.setTextColor(TEXT2);
        return d;
    }

    static void buzz(Context c) {
        try {
            Vibrator v = c.getSystemService(Vibrator.class);
            if (v != null && v.hasVibrator()) v.vibrate(VibrationEffect.createOneShot(12, 80));
        } catch (RuntimeException ignored) { }
    }
}
