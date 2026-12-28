package ru.raketo4ka.ryadom;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.*;
import java.util.*;
import ru.raketo4ka.ryadom.net.Exchange;
import ru.raketo4ka.ryadom.net.Url;

/** Одна и та же папка из карточки и из сеанса. Ни файлового разрешения
 * на весь телефон, ни Intent с пропуском не требуется. */
final class ExchangeSheet {
    static final int PICK=6370, SAVE=6371;
    private final Activity owner;
    private final Exchange client;
    private final MenuDialog dialog;
    private final LinearLayout files;
    private final TextView state,pick,refresh,pause,cancel,send;
    private final ProgressBar progress;
    private final String recipient;
    private volatile boolean closed;
    private boolean busy;
    private volatile File temp;
    private boolean picking,ready;
    boolean selecting(){return picking&&!closed;}
    private final List<Source> queue=new ArrayList<>();
    private static final class Source {
        final Uri uri;
        final String name;
        final long size;
        Source(Uri uri,String name,long size){this.uri=uri;this.name=name;this.size=size;}
    }
    ExchangeSheet(Activity a,List<Url> urls,String token,String pc){
        owner=a;
        Exchange.deviceName=android.os.Build.MODEL==null?"":android.os.Build.MODEL;
        client=new Exchange(urls,token);
        recipient=pc==null||pc.trim().isEmpty()?"Компьютер":pc;
        LinearLayout body=MenuUi.column(a);
        state=Ui.text(a,"Открываю папку…",15,Ui.TEXT,false);
        state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(state,MenuUi.lp(-1,-2));
        progress=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        body.addView(progress,MenuUi.lp(-1,Ui.dp(a,16)));
        MenuUi.gap(body,8);
        send=Ui.button(a,"Отправить",true);
        body.addView(send,MenuUi.lp(-1,-2));
        send.setOnClickListener(v->submit());
        LinearLayout actions=MenuUi.card(body);
        pick=MenuUi.row(actions,R.drawable.ic_arrow_up,"Выбрать файлы",this::choose);
        refresh=MenuUi.row(actions,R.drawable.ic_refresh,"Обновить",()->list(""));
        pause=MenuUi.row(actions,R.drawable.ic_refresh,"Пауза",()->{
            client.paused=!client.paused;
            pauseText();
        });
        cancel=MenuUi.row(actions,R.drawable.ic_disconnect,"Отменить передачу",()->{
            client.cancelled=true;state.setText("Отменяю…");
        });
        MenuUi.section(body,"Папка «Обмен»");
        files=MenuUi.card(body);
        dialog=new MenuDialog(a,R.drawable.ic_folder,"Файлы · "+recipient).content(body);
        if(a instanceof ViewActivity)dialog.minimize("К трансляции",this::hide);
        else dialog.close("Закрыть");
        dialog.setOnDismissListener(ignored->dispose());
        dialog.setCanceledOnTouchOutside(false);
        dialog.open();
        list("");
    }
    private void pauseText(){pause.setText(client.paused?"Продолжить":"Пауза");}
    private boolean hidden;
    private String notice;
    private Runnable pendingSave;
    private void status(String text){
        notice=text;
        if(hidden&&!closed)((ViewActivity)owner).fileStatus(text);
    }
    private void hide(){
        if(closed)return;
        hidden=true;dialog.hide();
        status(notice);
    }
    boolean reopen(){
        if(closed)return false;
        if(hidden){
            hidden=false;
            ((ViewActivity)owner).fileStatus(null);
            dialog.open();
            if(pendingSave!=null){
                Runnable run=pendingSave;pendingSave=null;run.run();
            }
        }
        return true;
    }
    private void dispose(){
        if(owner instanceof ViewActivity)((ViewActivity)owner).fileStatus(null);
        pendingSave=null;
        closed=true;client.cancelled=true;clearTemp();
    }
    void close(){
        dispose();dialog.dismiss();
    }
    private void clearTemp(){File f=temp;temp=null;if(f!=null)f.delete();}
    private static String size(long n){
        return n<1024?n+" Б":n<1048576?(n+1023)/1024+" КБ":String.format(Locale.getDefault(),"%.1f МБ",n/1048576.0);
    }
    private void render(boolean run,boolean transfer){
        busy=run;progress.setProgress(0);pauseText();
        progress.setVisibility(transfer?View.VISIBLE:View.GONE);
        pause.setVisibility(transfer?View.VISIBLE:View.GONE);
        cancel.setVisibility(transfer?View.VISIBLE:View.GONE);
        pick.setVisibility(run||!ready?View.GONE:View.VISIBLE);
        refresh.setVisibility(run?View.GONE:View.VISIBLE);
        refresh.setText(queue.isEmpty()?"Обновить":"Снять выбор");
        send.setVisibility(!run&&!queue.isEmpty()?View.VISIBLE:View.GONE);
        files.setVisibility(run||!queue.isEmpty()?View.GONE:View.VISIBLE);
        dialog.setCancelable(owner instanceof ViewActivity||!transfer);
    }
    private interface Work { Runnable run() throws IOException; }
    private void job(String message,boolean transfer,Work task){
        if(busy||closed)return;
        client.cancelled=client.paused=false;
        render(true,transfer);state.setText(message);status("Файлы · "+message);
        new Thread(()->{
            Runnable after;
            try{after=task.run();}
            catch(IOException|RuntimeException e){
                String msg=client.cancelled?"Передача отменена":e instanceof Exchange.Failure?e.getMessage():
                        "Не удалось передать файл. Проверь доступ к нему и свободное место.";
                after=()->{files.removeAllViews();state.setText(msg);status("Файлы · "+msg);};
                clearTemp();
            }
            Runnable action=after;
            owner.runOnUiThread(()->{
                if(closed||owner.isDestroyed()||owner.isFinishing()){clearTemp();return;}
                render(false,false);status("Файлы · Открыть");action.run();
            });
        },"Ryadom-files").start();
    }
    private List<Exchange.Entry> awaitFolder() throws IOException {
        long until=SystemClock.elapsedRealtime()+180000;
        String prior="";
        while(!closed){
            try{return client.list();}
            catch(Exchange.Failure e){
                String code=client.waiting;
                if(code.isEmpty())throw e;
                if(SystemClock.elapsedRealtime()>=until)throw new Exchange.Failure("Подтверждение не получено. Нажми «Обновить», чтобы проверить ещё раз.");
                if(!prior.equals(code)){
                    prior=code;
                    owner.runOnUiThread(()->{
                        if(closed)return;
                        state.setText(e.getMessage());status("Сверь на ПК · "+code);
                    });
                }
                for(int i=0;i<20&&!closed;i++)SystemClock.sleep(100);
            }
        }
        throw new InterruptedIOException();
    }
    private void list(String message){
        if(busy||closed)return;
        queue.clear();
        ready=false;
        job("Открываю папку…",false,()->{
            List<Exchange.Entry> result=awaitFolder();
            return ()->{
                ready=true;render(false,false);
                status(hidden?(message.isEmpty()?"Файлы · Открыть папку":"Файлы · Отправлено"):null);
                files.removeAllViews();
                state.setText(!message.isEmpty()?message:result.isEmpty()?"Папка пуста. Выбери файлы на телефоне, чтобы отправить их на ПК.":"Нажми на файл, чтобы скачать его на телефон.");
                for(Exchange.Entry e:result)
                    MenuUi.row(files,R.drawable.ic_download,e.name+"\n"+size(e.size),()->receive(e));
            };
        });
    }
    private void choose(){
        if(busy||closed)return;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
        try {owner.startActivityForResult(intent,PICK);picking=true;}
        catch(RuntimeException e){state.setText("Не удалось открыть выбор файлов");}
    }
    private Source describe(Uri uri)throws IOException{
        if(uri==null||!"content".equals(uri.getScheme()))throw new IOException();
        try(Cursor c=owner.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
            if(c==null||!c.moveToFirst()||c.isNull(0)||c.isNull(1)) throw new Exchange.Failure("Не удалось узнать размер. Сохрани файл на телефон и выбери ещё раз.");
            String name=c.getString(0);long n=c.getLong(1);
            if(n<0||n>(32L<<30)||name.length()>180||name.isEmpty()||name.contains("/")||name.contains("\\")||
                    name.contains("\r")||name.contains("\n"))throw new Exchange.Failure("Проверь имя и размер файла. Максимум 32 ГБ.");
            return new Source(uri,name,n);
        }
    }
    boolean result(int code,int status,Intent data){
        if(code!=PICK&&code!=SAVE)return false;
        picking=false;
        if(closed||status!=Activity.RESULT_OK||data==null){
            clearTemp();
            if(!closed&&code==SAVE)state.setText("Сохранение отменено");
            return true;
        }
        if(code==SAVE){
            final Uri dest=data.getData();final File ready=temp;
            if(ready==null||dest==null||!"content".equals(dest.getScheme())){clearTemp();return true;}
            job("Сохраняю копию…",false,()->{
                try(InputStream in=new FileInputStream(ready);OutputStream out=owner.getContentResolver().openOutputStream(dest,"w")){
                    if(out==null)throw new IOException();
                    byte[] b=new byte[65536];int n;
                    while((n=in.read(b))!=-1)out.write(b,0,n);
                }finally{clearTemp();}
                return ()->state.setText("Файл сохранён на телефоне");
            });
            return true;
        }
        queue.clear();
        job("Проверяю выбранные файлы…",false,()->{
            ClipData clip=data.getClipData();
            int n=clip==null?1:clip.getItemCount();
            if(n<1||n>100)throw new Exchange.Failure("Выбери до 100 файлов за раз");
            List<Source> selected=new ArrayList<>();
            long total=0;
            StringBuilder names=new StringBuilder();
            for(int i=0;i<n;i++){
                Source item=describe(clip==null?data.getData():clip.getItemAt(i).getUri());
                total+=item.size;selected.add(item);names.append('\n').append(item.name);
            }
            String title="В «Обмен» на "+recipient+" · "+size(total)+names;
            return ()->{queue.addAll(selected);state.setText(title);render(false,false);};
        });
        return true;
    }
    private void meter(String name){
        long start=SystemClock.elapsedRealtime();
        long[] last={0};
        client.meter=(n,total)->{
            long now=SystemClock.elapsedRealtime();
            if(now-last[0]<180&&n<total)return;
            last[0]=now;
            String label=name+"\n"+size(n)+" из "+size(total)+" · "+size(n*1000/Math.max(1,now-start))+"/с";
            owner.runOnUiThread(()->{if(!closed&&busy){state.setText(label);status("Файлы · "+(n*100/Math.max(1,total))+" %");progress.setProgress((int)(n*1000/Math.max(1,total)));}});
        };
    }
    private void submit(){
        if(busy||queue.isEmpty())return;
        List<Source> selected=new ArrayList<>(queue);queue.clear();
        job("Отправляю на "+recipient+"…",true,()->{
            List<String> names=new ArrayList<>();
            client.beginBatch(selected.size());
            try{
                for(Source file:selected){
                    meter(file.name);
                    try(InputStream input=owner.getContentResolver().openInputStream(file.uri)){
                        if(input==null)throw new IOException();
                        names.add(client.send(input,file.name,file.size));
                    }
                }
            }finally{client.endBatch();}
            return ()->list("Отправлено на "+recipient+" · "+String.join(", ",names));
        });
    }
    private void receive(Exchange.Entry item){
        if(busy||closed)return;
        queue.clear();
        job("Скачиваю с "+recipient+"…",true,()->{
            File dir=owner.getCacheDir();
            if(item.size>dir.getUsableSpace()-33554432L)throw new Exchange.Failure("Недостаточно места на телефоне");
            File part=File.createTempFile("ryadom-exchange-",".part",dir);
            temp=part;
            meter(item.name);
            try(OutputStream out=new FileOutputStream(part)){client.receive(item,out);}
            if(closed||client.cancelled)throw new InterruptedIOException();
            return ()->{
                state.setText("Копия проверена. Выбери, куда сохранить файл.");
                Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,item.name);
                Runnable save=()->{
                    try{owner.startActivityForResult(intent,SAVE);picking=true;}
                    catch(RuntimeException e){clearTemp();state.setText("Не удалось открыть выбор папки");}
                };
                if(hidden){pendingSave=save;status("Файлы · Сохранить");}
                else save.run();
            };
        });
    }
}
