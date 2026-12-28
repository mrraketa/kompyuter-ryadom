package ru.raketo4ka.ryadom;

import android.app.Activity;
import android.app.Dialog;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Окна приложения. Заголовок, содержимое и действия прокручиваются вместе
 * даже в узком окне, при увеличенном шрифте и в альбомной ориентации. */
final class MenuDialog extends Dialog {
    private final LinearLayout body;
    private final ScrollView scroll;
    private final TextView heading, description;
    private TextView primary;

    MenuDialog(Activity owner, int icon, CharSequence title) {
        super(owner, R.style.Dialog_Ryadom);
        setOwnerActivity(owner);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setCanceledOnTouchOutside(true);
        scroll = new ScrollView(owner) {
            @Override protected void onMeasure(int w, int h) {
                if (MeasureSpec.getMode(w) == MeasureSpec.AT_MOST) {
                    int width = Math.min(MeasureSpec.getSize(w), Ui.dp(owner, 480));
                    w = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
                }
                super.onMeasure(w, h);
            }
        };
        body = MenuUi.column(owner);
        int p = Ui.dp(owner, 18);
        body.setPadding(p, p, p, Ui.dp(owner, 14));
        LinearLayout head = MenuUi.line(owner);
        int d = Ui.dp(owner, 24);
        head.addView(MenuUi.icon(owner, icon, Ui.ACCENT_TEXT, 24), MenuUi.lp(d, d));
        heading = Ui.text(owner, "", 20, Ui.TEXT, true);
        heading.setLetterSpacing(-.02f);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        LinearLayout.LayoutParams pos = new LinearLayout.LayoutParams(0, -2, 1);
        pos.leftMargin = Ui.dp(owner, 12);
        head.addView(heading, pos);
        body.addView(head, MenuUi.lp(-1, -2));
        description = Ui.text(owner, "", 15, Ui.TEXT2, false);
        description.setPadding(0, Ui.dp(owner, 12), 0, Ui.dp(owner, 4));
        description.setLineSpacing(0, 1.12f);
        description.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        description.setVisibility(View.GONE);
        body.addView(description, MenuUi.lp(-1, -2));
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        setContentView(scroll);
        heading(title);
    }

    MenuDialog heading(CharSequence text) {
        setTitle(text);
        heading.setText(text);
        return this;
    }

    MenuDialog message(CharSequence text) {
        description.setText(text);
        description.setVisibility(View.VISIBLE);
        return this;
    }

    MenuDialog content(View view) {
        MenuUi.gap(body, 12);
        body.addView(view, MenuUi.lp(-1, -2));
        return this;
    }

    private TextView button(String label, boolean main, Runnable run) {
        Activity a = getOwnerActivity();
        TextView b = Ui.button(a, label, main);
        b.setMinHeight(Ui.dp(a, 48));
        b.setPadding(Ui.dp(a, 12), Ui.dp(a, 8), Ui.dp(a, 12), Ui.dp(a, 8));
        b.setOnClickListener(v -> {
            if (!isShowing()) return;
            dismiss();
            if (run != null && !a.isFinishing() && !a.isDestroyed()) run.run();
        });
        LinearLayout.LayoutParams lp = MenuUi.lp(-1, -2);
        lp.topMargin = Ui.dp(a, main ? 16 : 8);
        body.addView(b, lp);
        return b;
    }

    MenuDialog primary(String label, Runnable run) {
        primary = button(label, true, run);
        return this;
    }

    MenuDialog destructive(String label, Runnable run) {
        TextView b = button(label, false, run);
        b.setTextColor(0xFFFFB4AE);
        float r = Ui.dp(getContext(), 14);
        b.setBackground(Ui.press(Ui.round((Ui.DANGER & 0x00ffffff) | 0x18000000, r), r));
        return this;
    }

    MenuDialog secondary(String label, Runnable run) {
        button(label, false, run);
        return this;
    }

    private Runnable minimize;
    MenuDialog minimize(String label,Runnable run) {
        minimize=run;
        button(label,false,null).setOnClickListener(v->run.run());
        return this;
    }
    @Override public void cancel() {
        if(minimize!=null){minimize.run();return;}
        super.cancel();
    }

    MenuDialog close(String label) {
        button(label, false, null);
        return this;
    }

    void primaryVisible(boolean visible) {
        primary.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    void scrollToEnd() {
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    MenuDialog open() {
        Activity a = getOwnerActivity();
        if (a.isFinishing() || a.isDestroyed()) return null;
        try {
            show();
            return this;
        } catch (WindowManager.BadTokenException closed) {
            // Между ответом фоновой задачи и показом окно могло закрыться.
            return null;
        }
    }
}
