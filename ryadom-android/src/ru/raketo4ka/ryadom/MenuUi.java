package ru.raketo4ka.ryadom;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Общие строки списка, настройки и заголовки. Размер кнопки не зависит от размера значка. */
final class MenuUi {
    private MenuUi() {}
    static LinearLayout.LayoutParams lp(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }
    static LinearLayout column(Context c) {
        LinearLayout x = new LinearLayout(c);
        x.setOrientation(LinearLayout.VERTICAL);
        return x;
    }
    static LinearLayout line(Context c) {
        LinearLayout x = new LinearLayout(c);
        x.setGravity(Gravity.CENTER_VERTICAL);
        return x;
    }
    static LinearLayout card(LinearLayout parent) {
        Context c = parent.getContext();
        LinearLayout x = column(c);
        x.setBackground(Ui.round(Ui.SURFACE, Ui.dp(c, 19)));
        x.setClipToOutline(true);
        parent.addView(x, lp(-1, -2));
        return x;
    }
    static void gap(LinearLayout parent, int dp) {
        Context c = parent.getContext();
        parent.addView(new View(c), lp(-1, Ui.dp(c, dp)));
    }
    static void section(LinearLayout parent, String text) {
        Context c = parent.getContext();
        TextView t = Ui.text(c, text, 14, Ui.TEXT2, true);
        t.setPadding(Ui.dp(c,2), Ui.dp(c,20), 0, Ui.dp(c,9));
        parent.addView(t,lp(-1,-2));
    }
    static void note(LinearLayout parent, String text) {
        Context c = parent.getContext();
        TextView t = Ui.text(c, text, 14, Ui.TEXT2, false);
        t.setLineSpacing(0, 1.12f);
        t.setPadding(Ui.dp(c,2), Ui.dp(c,9), Ui.dp(c,2), Ui.dp(c,4));
        parent.addView(t,lp(-1,-2));
    }
    static View icon(Context c, int id, int color, int size) {
        View v = new View(c);
        v.setBackground(Ui.icon(c, id, color, Ui.dp(c,size)));
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }
    static LinearLayout iconButton(Context c, int id, String name, Runnable click) {
        LinearLayout key = line(c);
        key.setGravity(Gravity.CENTER);
        int d = Ui.dp(c,22), r = Ui.dp(c,24);
        key.setMinimumHeight(2*r);
        key.setMinimumWidth(2*r);
        key.addView(icon(c,id,Ui.TEXT,22), lp(d,d));
        key.setBackground(Ui.press(Ui.round(0,r),r));
        key.setFocusable(true);
        key.setOnClickListener(v -> click.run());
        key.setContentDescription(name);
        key.setTooltipText(name);
        return key;
    }
    static void title(LinearLayout parent, String title, Runnable back, Runnable settings) {
        Context c = parent.getContext();
        LinearLayout bar = line(c);
        if (back != null) bar.addView(iconButton(c,R.drawable.ic_arrow_left,"Назад",back));
        TextView name = Ui.text(c, title, back == null ? 25 : 21, Ui.TEXT, true);
        name.setLetterSpacing(-0.025f);
        bar.addView(name,new LinearLayout.LayoutParams(0,-2,1));
        if (settings != null) bar.addView(iconButton(c,R.drawable.ic_settings,"Настройки",settings));
        parent.addView(bar,lp(-1,-2));
    }
    static void divider(LinearLayout parent) {
        if (parent.getChildCount() == 0) return;
        Context c = parent.getContext();
        View line = new View(c);
        line.setBackgroundColor(Ui.LINE);
        LinearLayout.LayoutParams d = lp(-1,Math.max(1,Ui.dp(c,.6f)));
        d.leftMargin = Ui.dp(c,16);
        parent.addView(line,d);
    }
    static TextView row(LinearLayout box, int icon, String name, Runnable action) {
        Context c = box.getContext();
        divider(box);
        TextView text = Ui.text(c,name,16,Ui.TEXT,false);
        text.setGravity(Gravity.CENTER_VERTICAL);
        int px = Ui.dp(c,15),py = Ui.dp(c,10), sz = Ui.dp(c,22);
        text.setPadding(px,py,px,py);
        text.setMinHeight(Ui.dp(c,56));
        text.setCompoundDrawablePadding(Ui.dp(c,13));
        text.setCompoundDrawablesRelative(Ui.icon(c,icon,Ui.ACCENT_TEXT,sz),null,
                Ui.icon(c,R.drawable.ic_chevron_right,Ui.TEXT2,Ui.dp(c,17)),null);
        text.setBackground(Ui.press(Ui.round(0,0),0));
        text.setFocusable(true);
        text.setOnClickListener(v -> action.run());
        box.addView(text,lp(-1,-2));
        return text;
    }
    static void toggle(LinearLayout box,int icon,String name,boolean on,java.util.function.Consumer<Boolean> save) {
        Context c = box.getContext();
        TextView text = row(box,icon,name,()->{});
        java.util.function.Consumer<Boolean> draw = value -> {
            text.setSelected(value);
            text.setContentDescription(name+(value?", включено":", выключено"));
            text.setCompoundDrawablesRelative(Ui.icon(c,icon,Ui.ACCENT_TEXT,Ui.dp(c,22)),null,Ui.sw(c,value),null);
        };
        draw.accept(on);
        text.setOnClickListener(v->{boolean next = !v.isSelected(); save.accept(next); draw.accept(next);});
    }
    /** Подписи не должны сливаться или обрезаться при крупном шрифте.
     * При нехватке ширины тот же выбор превращается в список без смены порядка. */
    static LinearLayout choices(Context c) {
        return new LinearLayout(c) {
            @Override protected void onMeasure(int w, int h) {
                int count = getChildCount();
                int width = MeasureSpec.getSize(w) - getPaddingLeft() - getPaddingRight();
                boolean stack = false;
                if (MeasureSpec.getMode(w) != MeasureSpec.UNSPECIFIED && count > 1) {
                    for (int i = 0; i < count; i++) {
                        TextView b = (TextView) getChildAt(i);
                        float text = b.getPaint().measureText(b.getText().toString());
                        if (text + b.getPaddingLeft() + b.getPaddingRight() > width / count) {
                            stack = true;
                            break;
                        }
                    }
                }
                int direction = stack ? VERTICAL : HORIZONTAL;
                if (getOrientation() != direction) {
                    setOrientation(direction);
                    for (int i = 0; i < count; i++) {
                        LayoutParams p = (LayoutParams) getChildAt(i).getLayoutParams();
                        p.width = stack ? -1 : 0;
                        p.height = stack ? -2 : -1;
                        p.weight = stack ? 0 : 1;
                    }
                }
                super.onMeasure(w, h);
            }
        };
    }

    static void gestures(LinearLayout parent) {
        gesture(parent, "Щелчки", "Коснись один раз для обычного щелчка или дважды для двойного. "
                + "Для правого щелчка коснись двумя пальцами или задержи палец и отпусти.");
        gesture(parent, "Перетаскивание", "Задержи палец на экране и веди его, не отрывая.");
        gesture(parent, "Прокрутка и масштаб", "Проведи двумя пальцами для прокрутки. Раздвинь их, чтобы приблизить, или сведи, чтобы отдалить.");
        gesture(parent, "Клавиатура", "Коснись экрана тремя пальцами, чтобы открыть или скрыть клавиатуру.");
    }

    private static void gesture(LinearLayout parent, String title, String body) {
        Context c = parent.getContext();
        if (parent.getChildCount() > 0) gap(parent, 12);
        parent.addView(Ui.text(c, title, 15, Ui.TEXT, true), lp(-1, -2));
        TextView text = Ui.text(c, body, 14, Ui.TEXT2, false);
        text.setLineSpacing(0, 1.12f);
        text.setPadding(0, Ui.dp(c, 4), 0, 0);
        parent.addView(text, lp(-1, -2));
    }
    static void options(LinearLayout parent,String title,String[] names,int selected,
            java.util.function.IntConsumer pick) {
        Context c=parent.getContext();
        if(!title.isEmpty()) section(parent,title);
        LinearLayout bar=choices(c);
        int p=Ui.dp(c,3);
        bar.setPadding(p,p,p,p);
        bar.setBackground(Ui.round(Ui.SURFACE2,Ui.dp(c,14)));
        for(int i=0;i<names.length;i++) {
            TextView option=Ui.text(c,names[i],14,Ui.TEXT,true);
            option.setGravity(Gravity.CENTER);
            option.setMinHeight(Ui.dp(c,48));
            option.setPadding(p,p,p,p);
            option.setHorizontallyScrolling(false);
            option.setFocusable(true);
            int index=i;
            option.setOnClickListener(v->{select(bar,index); pick.accept(index);});
            bar.addView(option,new LinearLayout.LayoutParams(0,-1,1));
        }
        parent.addView(bar,lp(-1,-2));
        select(bar,selected);
    }
    private static void select(LinearLayout bar,int selected) {
        float r=Ui.dp(bar.getContext(),11);
        for(int i=0;i<bar.getChildCount();i++){
            View v=bar.getChildAt(i);
            v.setSelected(i==selected);
            v.setBackground(Ui.press(Ui.round(i==selected?Ui.ACCENT:0,r),r));
        }
    }
}
