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
    private final TextView state,pick,refresh,pause,cancel,photo;
    private final ProgressBar progress;
    private final String recipient;
    private volatile boolean closed;
    private boolean busy;
    private volatile File temp;
    private boolean ready,loading,compact;
    private int picking;
    private Intent pendingPick;
    private String trustCode="";
    boolean selecting(){return picking!=0&&!closed;}
    private final List<Exchange.Entry> visible=new ArrayList<>();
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
        LinearLayout actions=MenuUi.card(body);
        photo=MenuUi.row(actions,R.drawable.ic_arrow_up,"Фото быстрее · копия JPEG до 1600 пкс",()->choose(true));
        pick=MenuUi.row(actions,R.drawable.ic_arrow_up,"Отправить файлы без сжатия",()->choose(false));
        refresh=MenuUi.row(actions,R.drawable.ic_refresh,"Обновить",this::list);
        pause=MenuUi.row(actions,R.drawable.ic_refresh,"Пауза",()->{
            client.paused=!client.paused;
            pauseText();
        });
        cancel=MenuUi.row(actions,R.drawable.ic_disconnect,"Отменить передачу",()->{
            if(pendingPick!=null){
                pendingPick=null;render(true,false);
                if(trustCode.isEmpty())state.setText("Открываю папку…");
                return;
            }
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
        list();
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
        if(closed)return;
        if(owner instanceof ViewActivity)((ViewActivity)owner).fileStatus(null);
        pendingSave=null;pendingPick=null;
        closed=true;client.cancelled=true;clearTemp();
        if(!busy)release();
    }
    private void release(){
        new Thread(client::releaseFolder,"Ryadom-close-folder").start();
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
        cancel.setVisibility(transfer||pendingPick!=null?View.VISIBLE:View.GONE);
        cancel.setText(pendingPick!=null?"Снять выбор":"Отменить передачу");
        boolean choose=pendingPick==null&&(loading||(!run&&ready));
        pick.setVisibility(choose?View.VISIBLE:View.GONE);
        photo.setVisibility(choose&&android.os.Build.VERSION.SDK_INT>=28?View.VISIBLE:View.GONE);
        refresh.setVisibility(run?View.GONE:View.VISIBLE);
        files.setVisibility(run?View.GONE:View.VISIBLE);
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
                after=()->{
                    loading=false;pendingPick=null;render(false,false);
                    if(!ready)files.removeAllViews();else draw();
                    state.setText(msg);status("Файлы · "+msg);
                };
                clearTemp();
            }
            Runnable action=after;
            owner.runOnUiThread(()->{
                if(closed||owner.isDestroyed()||owner.isFinishing()){clearTemp();release();return;}
                render(false,false);status("Файлы · Открыть");action.run();
            });
        },"Ryadom-files").start();
    }
    private List<Exchange.Entry> awaitFolder() throws IOException {
        long until=SystemClock.elapsedRealtime()+180000;
        String prior="";
        while(!closed){
            try{return client.openFolder();}
            catch(Exchange.Failure e){
                String code=client.waiting;
                if(code.isEmpty())throw e;
                if(SystemClock.elapsedRealtime()>=until)throw new Exchange.Failure("Подтверждение не получено. Нажми «Обновить», чтобы проверить ещё раз.");
                if(!prior.equals(code)){
                    prior=code;
                    owner.runOnUiThread(()->{
                        if(closed)return;
                        trustCode=code;state.setText(e.getMessage());status("Сверь на ПК · "+code);
                    });
                }
                for(int i=0;i<20&&!closed;i++)SystemClock.sleep(100);
            }
        }
        throw new InterruptedIOException();
    }
    private void draw(){
        files.removeAllViews();
        for(Exchange.Entry e:visible)
            MenuUi.row(files,R.drawable.ic_download,e.name+"\n"+size(e.size),()->receive(e));
    }
    private void list(){
        if(busy||closed)return;
        ready=false;loading=true;trustCode="";
        job("Подключаюсь к "+recipient+"… Уже можно выбрать файлы.",false,()->{
            List<Exchange.Entry> result=awaitFolder();
            return ()->{
                loading=false;ready=true;trustCode="";
                visible.clear();visible.addAll(result);
                Intent selected=pendingPick;pendingPick=null;
                render(false,false);
                if(selected!=null){upload(selected,compact);return;}
                status(hidden?"Файлы · Открыть папку":null);
                state.setText(result.isEmpty()?"После выбора файлы сразу отправятся на "+recipient+".":"Нажми на файл, чтобы скачать его на телефон.");
                draw();
            };
        });
    }
    private void choose(boolean smaller){
        if(closed||picking!=0||pendingPick!=null||(!loading&&(!ready||busy)))return;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(smaller?"image/*":"*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,!smaller);
        try {compact=smaller;owner.startActivityForResult(intent,PICK);picking=PICK;}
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
        if(code!=picking)return true;
        picking=0;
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
        if(loading){
            pendingPick=data;render(true,false);
            if(trustCode.isEmpty())state.setText("Файлы выбраны. Жду ответа от "+recipient+"…");
        }else if(ready)upload(data,compact);
        else state.setText("Нет связи с ПК. Нажми «Обновить» и выбери файлы заново.");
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
    // Декодер применяет ориентацию снимка. JPEG создаём только по явному выбору.
    @android.annotation.TargetApi(28)
    private static final class Photo {
        static byte[] copy(Activity a,Uri uri)throws IOException{
            android.graphics.Bitmap image=null;
            try{
                image=android.graphics.ImageDecoder.decodeBitmap(
                        android.graphics.ImageDecoder.createSource(a.getContentResolver(),uri),
                        (dec,info,src)->{
                            int w=info.getSize().getWidth(),h=info.getSize().getHeight();
                            if(w<=0||h<=0||(long)w*h>120000000||info.isAnimated())throw new IllegalArgumentException();
                            dec.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                            int d=Math.max(w,h);
                            if(d>1600)dec.setTargetSize(Math.max(1,(int)(w*1600L/d)),Math.max(1,(int)(h*1600L/d)));
                        });
                ByteArrayOutputStream out=new ByteArrayOutputStream(128*1024);
                if(!image.compress(android.graphics.Bitmap.CompressFormat.JPEG,82,out))throw new IOException();
                return out.toByteArray();
            }catch(IOException|RuntimeException|OutOfMemoryError e){
                throw new Exchange.Failure("Не удалось уменьшить фото. Выбери «Отправить файлы без сжатия».");
            }finally{if(image!=null)image.recycle();}
        }
    }
    private void upload(Intent data,boolean smaller){
        job(smaller?"Готовлю копию фото…":"Отправляю на "+recipient+"…",true,()->{
            ClipData clip=data.getClipData();
            int n=clip==null?1:clip.getItemCount();
            if(smaller&&n!=1)throw new Exchange.Failure("Выбери одно фото");
            if(n<1||n>100)throw new Exchange.Failure("Выбери до 100 файлов за раз");
            List<Source> selected=new ArrayList<>();
            for(int i=0;i<n;i++){
                if(client.cancelled)throw new InterruptedIOException();
                selected.add(describe(clip==null?data.getData():clip.getItemAt(i).getUri()));
            }
            List<Exchange.Entry> sent=new ArrayList<>();
            client.beginBatch(n);
            try{
                for(Source file:selected){
                    if(client.cancelled)throw new InterruptedIOException();
                    String name=file.name;
                    byte[] jpeg=null;
                    if(smaller){
                        long start=SystemClock.elapsedRealtime();
                        jpeg=Photo.copy(owner,file.uri);
                        int dot=name.lastIndexOf('.');
                        name=(dot>0?name.substring(0,dot):name);
                        if(name.length()>155)name="Фото";
                        name+=" (копия).jpg";
                        ru.raketo4ka.ryadom.net.Zhurnal.w("обмен: JPEG "+(SystemClock.elapsedRealtime()-start)+
                                " мс, КБ "+((file.size+1023)/1024)+" → "+((jpeg.length+1023)/1024));
                    }
                    long bytes=jpeg==null?file.size:jpeg.length;
                    meter(name);
                    try(InputStream input=jpeg==null?owner.getContentResolver().openInputStream(file.uri):new ByteArrayInputStream(jpeg)){
                        if(input==null)throw new IOException();
                        sent.add(new Exchange.Entry(client.send(input,name,bytes),bytes));
                    }
                }
            }catch(IOException|RuntimeException error){
                if(sent.isEmpty())throw error;
                String reason=client.cancelled?"Остановлено":error instanceof Exchange.Failure?error.getMessage():"Передача прервалась";
                return ()->showSent(sent,"Отправлено файлов: "+sent.size()+" из "+n+". "+reason+". Выбери только оставшиеся файлы.");
            }finally{client.endBatch();}
            return ()->showSent(sent,"Отправлено на "+recipient+" · "+(n==1?sent.get(0).name:"файлов "+n));
        });
    }
    private void showSent(List<Exchange.Entry> sent,String message){
        // Подтверждённые имена с ПК уже известны. Не ждём второго чтения папки.
        for(Exchange.Entry item:sent)visible.removeIf(old->old.name.equals(item.name));
        visible.addAll(0,sent);
        while(visible.size()>1000)visible.remove(visible.size()-1);
        state.setText(message);status("Файлы · "+message);
        draw();
    }
    private void receive(Exchange.Entry item){
        if(busy||closed)return;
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
                    try{owner.startActivityForResult(intent,SAVE);picking=SAVE;}
                    catch(RuntimeException e){clearTemp();state.setText("Не удалось открыть выбор папки");}
                };
                if(hidden){pendingSave=save;status("Файлы · Сохранить");}
                else save.run();
            };
        });
    }
}
