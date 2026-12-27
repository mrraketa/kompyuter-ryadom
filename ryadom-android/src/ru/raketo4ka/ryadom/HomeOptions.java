package ru.raketo4ka.ryadom;

import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import ru.raketo4ka.ryadom.net.Pc;

/** Предварительная настройка использует те же ключи, что и просмотр. Сеанс для неё не нужен. */
final class HomeOptions {
    private HomeOptions() {}
    static void draw(LinearLayout list,String page,Store store) {
        switch(page){
            case "Панель и быстрые действия":
                PanelPrefs.editor(list,store,()->{});
                break;
            case "Качество видео": {
                LinearLayout content=MenuUi.column(list.getContext());
                MenuUi.options(list,"Профиль сети",new String[]{"Дома","В дороге"},0,k->quality(content,store,k==0));
                list.addView(content);
                quality(content,store,true);
                break;
            }
            case "Курсор и жесты":
                MenuUi.options(list,"Управление пальцем",new String[]{"Трекпад","Касание"},
                        store.bool("direct",false)?1:0,k->store.putBool("direct",k==1));
                MenuUi.note(list,"Трекпад перемещает стрелку. Касание ставит её под палец.");
                int n=0;
                for(Pc pc:store.pcs())if(!pc.token.isEmpty()){
                    MenuUi.options(list,"Курсор · "+(pc.name.isEmpty()?"Компьютер "+(n+1):pc.name),
                            new String[]{"Телефон","ПК","Оба"},pc.cursorMode,k->store.setCursorMode(pc.token,k));
                    n++;
                }
                MenuUi.note(list,n==0?"Режим курсора можно выбрать после подключения.":"Выбор меняет только то, что видно на телефоне. На мониторе курсор остаётся.");
                MenuUi.section(list,"Жесты");
                MenuUi.gestures(list);
                break;
            case "Звук и микрофон":
                MenuUi.gap(list,14);
                flag(MenuUi.card(list),store,"snd",false,R.drawable.ic_volume,"Звук с компьютера");
                MenuUi.options(list,"Кнопка микрофона",new String[]{"На экране","В меню"},store.bool("micmenu",false)?1:0,
                        k->store.putBool("micmenu",k==1));
                MenuUi.options(list,"Как говорить",new String[]{"По нажатию","Пока держу"},store.bool("michold",false)?1:0,
                        k->store.putBool("michold",k==1));
                MenuUi.gap(list,16);
                LinearLayout audio=MenuUi.card(list);
                flag(audio,store,"miclock",false,R.drawable.ic_lock,"Закрепить кнопку");
                flag(audio,store,"micecho",true,R.drawable.ic_echo,"Подавлять эхо");
                MenuUi.note(list,"Микрофон включается только во время трансляции.");
                break;
            case "Геймпад":
                MenuUi.gap(list,14);
                flag(MenuUi.card(list),store,"touchpad",false,R.drawable.ic_gamepad,"Сенсорный геймпад");
                group(list,store,"tp_steer",0,"Руль","Наклон","Ползунок","Кнопки");
                group(list,store,"tp_lock",1,"Полный поворот при наклоне","20°","30°","40°","50°");
                group(list,store,"tp_travel",1,"Ход ползунка","Короткий","Средний","Длинный");
                group(list,store,"tp_pedal",0,"Газ и тормоз","Плавно","До упора");
                group(list,store,"tp_size",1,"Размер кнопок","Мелкие","Средние","Крупные");
                group(list,store,"tp_op",1,"Прозрачность","Слабая","Средняя","Сильная");
                MenuUi.note(list,"Расположение кнопок можно изменить на экране игры.");
                break;
            default: break;
        }
    }
    private static void group(LinearLayout list,Store s,String key,int def,String title,String... options){
        MenuUi.options(list,title,options,(int)s.lnum(key,def),k->s.putLong(key,k));
    }
    private static void flag(LinearLayout list,Store s,String key,boolean def,int icon,String title){
        MenuUi.toggle(list,icon,title,s.bool(key,def),v->s.putBool(key,v));
    }
    private static void slider(LinearLayout list,int max,int value,IntFunction<String> label,IntConsumer set){
        MenuUi.gap(list,14);
        TextView t=Ui.text(list.getContext(),label.apply(value),15,Ui.TEXT,false);
        list.addView(t);
        SeekBar bar=new SeekBar(list.getContext());
        bar.setMax(max);
        bar.setProgress(value);
        bar.setContentDescription(t.getText());
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int pos,boolean fromUser){
                if(!fromUser)return;
                set.accept(pos);
                t.setText(label.apply(pos));
                s.setContentDescription(t.getText());
            }
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        list.addView(bar,MenuUi.lp(-1,Ui.dp(list.getContext(),44)));
    }
    private static void quality(LinearLayout list,Store s,boolean home){
        list.removeAllViews();
        String key=home?"q_home":"q_road";
        int fallback=home?QSet.HOME_DEFAULT:(int)Math.max(0,Math.min(2,s.lnum(ViewActivity.Q_KEY,QSet.ROAD_DEFAULT)));
        QSet q=QSet.load(s.str(key),fallback);
        MenuUi.section(list,"Качество");
        LinearLayout box=MenuUi.card(list);
        TextView[] choices=new TextView[4];
        Runnable draw=()->{
            for(int i=0;i<4;i++){
                boolean active=q.preset==i;
                choices[i].setTextColor(active?Ui.ACCENT_TEXT:Ui.TEXT);
                choices[i].setSelected(active);
                choices[i].setCompoundDrawablesRelative(null,null,active?Ui.icon(list.getContext(),R.drawable.ic_quality,Ui.ACCENT_TEXT,Ui.dp(list.getContext(),22)):null,null);
            }
        };
        for(int i=0;i<4;i++){
            int k=i;
            QSet p=QSet.preset(i);
            choices[i]=MenuUi.row(box,R.drawable.ic_quality,QSet.NAMES[i]+"\n"+p.fps+" кадр/с  ·  "+QSet.mbit(p.kbps),()->{
                s.putStr(key,p.save());quality(list,s,home);
            });
            android.text.SpannableString content = new android.text.SpannableString(choices[i].getText());
            int begin = QSet.NAMES[i].length()+1;
            content.setSpan(new android.text.style.RelativeSizeSpan(.85f),begin,content.length(),0);
            content.setSpan(new android.text.style.ForegroundColorSpan(Ui.TEXT2),begin,content.length(),0);
            choices[i].setText(content);
        }
        draw.run();
        Runnable save=()->{
            int old=q.preset;
            q.preset=q.match();
            if(old!=q.preset)draw.run();
            s.putProfile(key,q);
        };
        int[] res={QSet.RES_AUTO,QSet.RES_NATIVE,1080,720};
        MenuUi.options(list,"Разрешение",new String[]{"Авто","Родное","1080","720"},
                q.res==0?0:q.res==1?1:q.res==1080?2:3,k->{q.res=res[k];save.run();});
        slider(list,230,Math.max(0,q.fps-10),v->"Кадров в секунду · "+(10+v),v->{q.fps=v+10;save.run();});
        slider(list,1000,QSet.posOf(q.kbps),v->"Поток · "+QSet.mbit(QSet.kbpsAt(v)),v->{q.kbps=QSet.kbpsAt(v);save.run();});
        slider(list,20,35-q.cq,v->"Чёткость · "+v+" из 20",v->{q.cq=35-v;save.run();});
        MenuUi.toggle(MenuUi.card(list),R.drawable.ic_refresh,"Подстройка под сеть",q.adapt,v->{q.adapt=v;save.run();});
        MenuUi.options(list,"Кодек",new String[]{"Авто","AV1","H.264"},q.codec,k->{q.codec=k;save.run();});
        MenuUi.options(list,"Плавность картинки",new String[]{"Авто","Плавно","Сразу"},q.smooth,k->{q.smooth=k;save.run();});
        MenuUi.options(list,"Звук",new String[]{"Авто","Без заминок","Вплотную"},q.sound,k->{q.sound=k;save.run();});
    }
}
