package ru.raketo4ka.ryadom;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** Одинаковые предпочтения в настройках телефона и в открытой трансляции. */
final class PanelPrefs {
    static final int BUTTON=0, ROW=1, COLUMN=2;
    static final String STYLE="controlsStyle", ITEMS="quickItems";
    private static final String SIZE="quickSizePercent", BUTTON_ROW="quickButtonRow";

    static boolean buttonRow(Store s) { return s.bool(BUTTON_ROW,false); }

    private static final int MIN=80, MAX=140, STEP=5;
    static int size(Store store) {
        return (int)Math.max(MIN,Math.min(MAX,store.lnum(SIZE,100)));
    }
    enum Action {
        KEYBOARD("Клавиатура",R.drawable.ic_keyboard), RIGHT("Правый клик",R.drawable.ic_mouse),
        WIN("Пуск",R.drawable.ic_windows), TAB("Alt+Tab",R.drawable.ic_switch), SOUND("Звук",R.drawable.ic_volume),
        ESC("Esc",R.drawable.ic_esc), FN("F1–F12",R.drawable.ic_keyboard),
        MOUSE("Курсор",R.drawable.ic_cursor), QUALITY("Качество",R.drawable.ic_quality),
        STATS("Статистика",R.drawable.ic_chart), PAD("Геймпад",R.drawable.ic_gamepad),
        COPY("Ctrl+C",R.drawable.ic_copy), PASTE("Ctrl+V",R.drawable.ic_paste),
        DESKTOP("Рабочий стол",R.drawable.ic_desktop), FILL("Масштаб",R.drawable.ic_maximize),
        FILES("Файлы",R.drawable.ic_folder), MENU("Ещё",R.drawable.ic_dots);
        final String label;
        final int icon;
        Action(String label,int icon){this.label=label;this.icon=icon;}
    }
    private static final String DEFAULT="KEYBOARD,RIGHT,WIN,TAB,SOUND,FILES";
    static final int LIMIT=7;
    static int style(Store s) {
        long value=s.lnum(STYLE, BUTTON);
        return value==ROW || value==COLUMN ? (int)value : BUTTON;
    }
    static List<Action> actions(String encoded) {
        ArrayList<Action> result=new ArrayList<>();
        for(String key:encoded.split(",")){
            try {
                Action a=Action.valueOf(key);
                if(a!=Action.MENU && !result.contains(a)) result.add(a);
                if(result.size()==LIMIT) break;
            } catch(IllegalArgumentException ignored) { }
        }
        if (result.isEmpty()) return actions(DEFAULT);
        return result;
    }
    private static void save(Store s, List<Action> items) {
        ArrayList<String> keys=new ArrayList<>();
        for(Action a:items) keys.add(a.name());
        s.putStr(ITEMS,String.join(",",keys));
    }
    private static void sizeEditor(LinearLayout page,Store s,Runnable changed) {
        Context c=page.getContext();
        LinearLayout header=MenuUi.line(c);
        TextView title=Ui.text(c,"Размер панели",15,Ui.TEXT,false);
        TextView value=Ui.text(c,"",15,Ui.ACCENT_TEXT,true);
        SeekBar slider=new SeekBar(c);
        slider.setMax((MAX-MIN)/STEP);
        slider.setProgress((size(s)-MIN)/STEP);
        slider.setContentDescription("Размер панели");
        slider.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        slider.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        View reset=MenuUi.iconButton(c,R.drawable.ic_refresh,"Сбросить размер до 100 %",()->slider.setProgress((100-MIN)/STEP));
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        header.addView(value,MenuUi.lp(-2,-2));
        header.addView(reset);
        page.addView(header,MenuUi.lp(-1,-2));
        page.addView(slider,MenuUi.lp(-1,Ui.dp(c,44)));
        Runnable draw=()->{
            int percent=MIN+slider.getProgress()*STEP;
            value.setText(percent+" %");
            reset.setEnabled(percent!=100);
            reset.setAlpha(percent==100?.4f:1f);
            if(android.os.Build.VERSION.SDK_INT>=30)slider.setStateDescription(value.getText());
            int icon=Ui.dp(c,22*percent/100f);
            title.setCompoundDrawablesRelative(Ui.icon(c,R.drawable.ic_keyboard,Ui.TEXT2,icon),null,null,null);
            title.setCompoundDrawablePadding(Ui.dp(c,10));
        };
        draw.run();
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar bar){}
            public void onStopTrackingTouch(SeekBar bar){}
            public void onProgressChanged(SeekBar bar,int pos,boolean fromUser){
                s.putLong(SIZE,MIN+STEP*pos);
                draw.run();
                changed.run();
            }
        });
    }

    static void editor(LinearLayout page, Store s, Runnable changed) {
        Context c=page.getContext();
        int mode=style(s);
        LinearLayout popup=MenuUi.column(c);
        MenuUi.options(page,"Вид панели",new String[]{"Кнопка","В ряд","Столбцом"},mode,k->{
            s.putLong(STYLE,k);
            popup.setVisibility(k==BUTTON?View.VISIBLE:View.GONE);
            changed.run();
        });
        MenuUi.options(popup,"По нажатию на кнопку",new String[]{"Сетка","Один ряд"},
                buttonRow(s)?1:0,k->{s.putBool(BUTTON_ROW,k==1);changed.run();});
        popup.setVisibility(mode==BUTTON?View.VISIBLE:View.GONE);
        page.addView(popup,MenuUi.lp(-1,-2));
        MenuUi.gap(page,10);
        sizeEditor(page,s,changed);
        MenuUi.note(page,"Потяни за значок, чтобы переместить панель. Если в ряду видны не все действия, листай вбок.");
        LinearLayout group=MenuUi.column(c);
        page.addView(group,MenuUi.lp(-1,-2));
        List<Action> order=actions(s.str(ITEMS));
        Runnable refresh=new Runnable(){
            @Override public void run(){
                group.removeAllViews();
                MenuUi.section(group,"На панели · "+order.size()+" из "+LIMIT);
                LinearLayout selected=MenuUi.card(group);
                for(int i=0;i<order.size();i++){
                    Action a=order.get(i);
                    MenuUi.divider(selected);
                    LinearLayout line=MenuUi.line(c);
                    int idx=i;
                    TextView name=Ui.text(c,a.label,15,Ui.TEXT,false);
                    int p=Ui.dp(c,12);
                    name.setPadding(p,p,0,p);
                    name.setCompoundDrawablesRelative(Ui.icon(c,a.icon,Ui.ACCENT_TEXT,Ui.dp(c,20)),null,null,null);
                    name.setCompoundDrawablePadding(p);
                    line.addView(name,new LinearLayout.LayoutParams(0,-2,1));
                    Runnable redraw=this;
                    View up=MenuUi.iconButton(c,R.drawable.ic_arrow_up,"Выше · "+a.label,()->{
                        java.util.Collections.swap(order,idx,idx-1);save(s,order);redraw.run();changed.run();
                    });
                    up.setVisibility(i==0?View.INVISIBLE:View.VISIBLE);
                    line.addView(up);
                    if(order.size()>1) line.addView(MenuUi.iconButton(c,R.drawable.ic_x,"Убрать · "+a.label,()->{
                        order.remove(a);save(s,order);redraw.run();changed.run();
                    }));
                    selected.addView(line,MenuUi.lp(-1,-2));
                }
                MenuUi.note(group,"«Ещё» всегда остаётся последней кнопкой.");
                if(order.size()<LIMIT){
                    MenuUi.section(group,"Добавить действие");
                    LinearLayout available=MenuUi.card(group);
                    for(Action a:Action.values()) if(a!=Action.MENU&&!order.contains(a)){
                        TextView plus=MenuUi.row(available,a.icon,a.label,()->{
                            if(order.size()>=LIMIT||order.contains(a))return;
                            order.add(a);save(s,order);run();changed.run();
                        });
                        plus.setCompoundDrawablesRelative(Ui.icon(c,a.icon,Ui.ACCENT_TEXT,Ui.dp(c,22)),null,
                                Ui.icon(c,R.drawable.ic_plus,Ui.ACCENT_TEXT,Ui.dp(c,20)),null);
                    }
                }
                MenuUi.gap(group,14);
                MenuUi.row(MenuUi.card(group),R.drawable.ic_refresh,"Вернуть исходные действия",()->{
                    order.clear();order.addAll(actions(DEFAULT));save(s,order);run();changed.run();
                });
            }
        };
        refresh.run();
    }
}
