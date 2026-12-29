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
    private final LinearLayout files,chooser,controls,library,recovery;
    private final TextView more,retry,originalRetry;
    private boolean compress,retryCompact,imagesSelected;
    private final Panel panel;
    private List<Item> remaining=Collections.emptyList();
    private static final int PAGE=25, LIMIT=1000, BATCH=100;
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
    private static final class Item {
        final Uri uri;
        volatile String name,status="В очереди",ticket;
        volatile long bytes=-1;
        Item(Uri uri,int index){this.uri=uri;name="Файл "+(index+1);}
        String detail(){return (bytes<0?"":size(bytes)+" · ")+status;}
    }
    private static boolean validName(String name){
        if(name==null||name.isEmpty()||name.length()>180||name.startsWith(".")||name.endsWith(".")||
                !name.trim().equals(name)||name.matches(".*[\\\\/:*?\"<>|].*"))return false;
        for(int i=0;i<name.length();i++){
            char c=name.charAt(i);
            if(Character.isISOControl(c)||Character.getType(c)==Character.FORMAT)return false;
        }
        String lower=name.toLowerCase(Locale.ROOT);
        String part=lower.split("\\.",2)[0].trim();
        return !part.matches("con|prn|aux|nul|conin\\$|conout\\$|clock\\$|com[0-9¹²³]|lpt[0-9¹²³]")&&
                !lower.equals("desktop.ini")&&!lower.equals("thumbs.db")&&
                !lower.matches(".*\\.(lnk|url|scf|library-ms|search-ms|searchconnector-ms|local|website|settingcontent-ms|theme|pif|desklink)");
    }
    // Список живёт вместе с окном обмена. На экране только одна страница.
    private final class Panel {
        private static final int ROWS=12;
        final LinearLayout box,details,strip;
        final TextView toggle,prev,next,range;
        final List<TextView> rows=new ArrayList<>();
        final List<TextView> badges=new ArrayList<>();
        List<Item> items=Collections.emptyList();
        volatile int from;
        boolean expanded;
        volatile int generation;
        Panel(LinearLayout parent){
            box=MenuUi.column(owner);
            parent.addView(box,MenuUi.lp(-1,-2));
            strip=MenuUi.line(owner);
            box.addView(strip,MenuUi.lp(-1,-2));
            MenuUi.gap(box,6);
            toggle=Ui.button(owner,"Вся очередь",false);
            toggle.setOnClickListener(v->expand(!expanded));
            box.addView(toggle,MenuUi.lp(-1,-2));
            details=MenuUi.column(owner);
            box.addView(details,MenuUi.lp(-1,-2));
            range=Ui.text(owner,"",14,Ui.TEXT2,false);
            details.addView(range,MenuUi.lp(-1,-2));
            LinearLayout pager=MenuUi.line(owner);
            prev=Ui.button(owner,"Назад",false);
            next=Ui.button(owner,"Дальше",false);
            prev.setOnClickListener(v->page(from-ROWS));
            next.setOnClickListener(v->page(from+ROWS));
            pager.addView(prev,new LinearLayout.LayoutParams(0,-2,1));
            pager.addView(next,new LinearLayout.LayoutParams(0,-2,1));
            details.addView(pager,MenuUi.lp(-1,-2));
            box.setVisibility(View.GONE);
        }
        void set(List<Item> queue,boolean images){
            items=queue;
            int id=++generation;
            badges.clear();strip.removeAllViews();
            from=0;
            box.setVisibility(items.isEmpty()?View.GONE:View.VISIBLE);
            for(int i=0;i<Math.min(3,items.size());i++){
                TextView badge=Ui.button(owner,images?"Фото":"Файл",false);
                badge.setOnClickListener(v->expand(true));
                badges.add(badge);
                strip.addView(badge,new LinearLayout.LayoutParams(0,Ui.dp(owner,58),1));
            }
            if(items.size()>3){
                TextView rest=Ui.button(owner,"+"+(items.size()-3),false);
                rest.setContentDescription("Показать все файлы, ещё "+(items.size()-3));
                rest.setOnClickListener(v->expand(true));
                strip.addView(rest,new LinearLayout.LayoutParams(0,Ui.dp(owner,58),1));
            }
            expand(false);update();
            if(images&&android.os.Build.VERSION.SDK_INT>=29&&!items.isEmpty()){
                new Thread(()->{
                    for(int i=0;i<Math.min(3,queue.size())&&!closed&&generation==id;i++){
                        final int index=i;
                        Uri u=queue.get(i).uri;
                        if(u==null||!"content".equals(u.getScheme()))continue;
                        try{
                            android.graphics.Bitmap bmp=owner.getContentResolver().loadThumbnail(u,new android.util.Size(144,112),null);
                            owner.runOnUiThread(()->{
                                if(closed||id!=generation||bmp==null)return;
                                TextView b=badges.get(index);
                                b.setBackground(new android.graphics.drawable.BitmapDrawable(owner.getResources(),bmp));
                                b.setText("");
                            });
                        }catch(IOException|RuntimeException|OutOfMemoryError ignored){}
                    }
                },"Ryadom-preview").start();
            }
        }
        void expand(boolean open){
            expanded=open;
            details.setVisibility(open?View.VISIBLE:View.GONE);
            toggle.setText(open?"Свернуть список":"Вся очередь · "+items.size());
            if(open)page(from);
        }
        void page(int start){
            if(start<0||start>=items.size())return;
            from=start;
            while(details.getChildCount()>2)details.removeViewAt(2);
            int end=Math.min(items.size(),start+ROWS);
            range.setText((start+1)+"–"+end+" из "+items.size());
            prev.setEnabled(start>0);next.setEnabled(end<items.size());
            rows.clear();
            for(int i=start;i<end;i++){
                TextView line=Ui.text(owner,"",14,Ui.TEXT,false);
                line.setPadding(0,Ui.dp(owner,8),0,Ui.dp(owner,8));
                details.addView(line,MenuUi.lp(-1,-2));
                rows.add(line);
            }
            update();
            int id=generation;
            List<Item> snapshot=items;
            new Thread(()->{
                for(int i=start;i<end&&!closed&&generation==id&&from==start;i++){
                    Item item=snapshot.get(i);
                    if(item.bytes>=0)continue;
                    try{
                        Source file=describe(item.uri);
                        synchronized(item){if(item.bytes<0){item.name=file.name;item.bytes=file.size;}}
                    }catch(IOException|RuntimeException ignored){}
                }
                owner.runOnUiThread(()->{if(!closed&&id==generation)update();});
            },"Ryadom-page").start();
        }
        void update(){
            for(int i=0;i<badges.size();i++){
                TextView b=badges.get(i);
                String name=items.get(i).name;
                int dot=name.lastIndexOf('.');
                if(b.getText().length()>0&&dot>0&&dot<name.length()-1&&name.length()-dot<=6)
                    b.setText(name.substring(dot+1).toUpperCase(Locale.ROOT));
                b.setContentDescription(name+". Показать очередь");
            }
            if(!expanded)return;
            for(int i=0;i<rows.size();i++){
                Item item=items.get(from+i);
                String text=(from+i+1)+". "+item.name+"\n"+item.detail();
                if(!text.contentEquals(rows.get(i).getText()))rows.get(i).setText(text);
            }
        }
    }
    // Конец представления очереди.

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
        panel=new Panel(body);
        recovery=MenuUi.column(a);
        body.addView(recovery,MenuUi.lp(-1,-2));
        retry=Ui.button(a,"Дослать оставшиеся",true);
        retry.setOnClickListener(v->sendQueue(remaining,retryCompact));
        recovery.addView(retry,MenuUi.lp(-1,-2));
        MenuUi.gap(recovery,8);
        originalRetry=Ui.button(a,"Отправить оставшиеся без сжатия",false);
        originalRetry.setOnClickListener(v->sendQueue(remaining,false));
        recovery.addView(originalRetry,MenuUi.lp(-1,-2));
        TextView discard=Ui.button(a,"Очистить очередь",false);
        discard.setOnClickListener(v->{
            if(busy)return;
            remaining=Collections.emptyList();panel.set(remaining,false);
            state.setText("Выбор снят. Отправленные файлы остались на ПК.");
            status(null);render(false,false);
        });
        recovery.addView(discard,MenuUi.lp(-1,-2));
        chooser=MenuUi.column(a);
        body.addView(chooser,MenuUi.lp(-1,-2));
        if(android.os.Build.VERSION.SDK_INT>=28){
            String original="Без сжатия. Размер и формат сохранятся.";
            TextView hint=Ui.text(a,original,14,Ui.TEXT2,false);
            MenuUi.options(chooser,"Качество фото",new String[]{"Оригинал","Сжать"},0,index->{
                compress=index==1;
                hint.setText(compress?"Копии JPEG до 1600 пкс. Оригиналы останутся на телефоне.":original);
            });
            MenuUi.gap(chooser,8);
            chooser.addView(hint,MenuUi.lp(-1,-2));
            MenuUi.gap(chooser,12);
        }
        photo=Ui.button(a,"Выбрать фото",true);
        photo.setOnClickListener(v->choose(true));
        chooser.addView(photo,MenuUi.lp(-1,-2));
        MenuUi.gap(chooser,8);
        pick=Ui.button(a,"Все файлы · без сжатия",false);
        pick.setOnClickListener(v->choose(false));
        chooser.addView(pick,MenuUi.lp(-1,-2));
        controls=MenuUi.column(a);
        body.addView(controls,3,MenuUi.lp(-1,-2));
        pause=MenuUi.row(controls,R.drawable.ic_refresh,"Пауза",()->{
            client.paused=!client.paused;
            pauseText();
        });
        cancel=MenuUi.row(controls,R.drawable.ic_disconnect,"Отменить передачу",()->{
            if(pendingPick!=null){
                pendingPick=null;render(true,false);
                if(trustCode.isEmpty())state.setText("Открываю папку…");
                return;
            }
            client.cancelled=true;state.setText("Отменяю…");
        });
        library=MenuUi.column(a);
        body.addView(library,MenuUi.lp(-1,-2));
        MenuUi.section(library,"Папка «Обмен»");
        refresh=MenuUi.row(MenuUi.card(library),R.drawable.ic_refresh,"Обновить",this::list);
        MenuUi.gap(library,8);
        files=MenuUi.card(library);
        more=Ui.button(a,"Показать ещё",false);
        library.addView(more,MenuUi.lp(-1,-2));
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
        pendingSave=null;pendingPick=null;remaining=Collections.emptyList();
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
        controls.setVisibility(transfer||pendingPick!=null?View.VISIBLE:View.GONE);
        boolean choose=pendingPick==null&&(loading||(!run&&ready));
        chooser.setVisibility(choose&&remaining.isEmpty()?View.VISIBLE:View.GONE);
        recovery.setVisibility(!run&&!remaining.isEmpty()?View.VISIBLE:View.GONE);
        retry.setVisibility(ready?View.VISIBLE:View.GONE);
        boolean canRetryOriginal=false;
        if(ready&&retryCompact)for(Item item:remaining)if(item.ticket==null){canRetryOriginal=true;break;}
        originalRetry.setVisibility(canRetryOriginal?View.VISIBLE:View.GONE);
        library.setVisibility(run?View.GONE:View.VISIBLE);
        files.setVisibility(ready&&!visible.isEmpty()?View.VISIBLE:View.GONE);
        if(!ready)more.setVisibility(View.GONE);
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
        files.setVisibility(visible.isEmpty()?View.GONE:View.VISIBLE);
        refresh.setText("Обновить · файлов "+visible.size()+" из "+LIMIT);
        appendRows(0);
    }
    private void appendRows(int from){
        int end=Math.min(visible.size(),from+PAGE);
        for(int i=from;i<end;i++){
            Exchange.Entry e=visible.get(i);
            MenuUi.row(files,R.drawable.ic_download,e.name+"\n"+size(e.size),()->receive(e));
        }
        int left=visible.size()-end;
        more.setVisibility(left>0?View.VISIBLE:View.GONE);
        if(left>0){
            more.setText("Показать ещё "+Math.min(PAGE,left)+" · осталось "+left);
            more.setOnClickListener(v->appendRows(end));
        }
    }
    private void list(){
        if(busy||closed)return;
        ready=false;loading=true;trustCode="";refresh.setText("Обновить");
        job("Подключаюсь к "+recipient+"…",false,()->{
            List<Exchange.Entry> result=awaitFolder();
            return ()->{
                loading=false;ready=true;trustCode="";
                visible.clear();visible.addAll(result);
                Intent selected=pendingPick;pendingPick=null;
                render(false,false);
                if(selected!=null){upload(selected,compact);return;}
                status(hidden?"Файлы · Открыть папку":null);
                state.setText(remaining.isEmpty()?"Выбери один или несколько файлов. Они сразу отправятся на "+recipient+".":retryLabel());
                draw();
            };
        });
    }
    private void choose(boolean images){
        if(closed||picking!=0||pendingPick!=null||(!loading&&(!ready||busy)))return;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(images?"image/*":"*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
        try {imagesSelected=images;compact=images&&compress;owner.startActivityForResult(intent,PICK);picking=PICK;}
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
    private long lastUpdate;
    private void meter(String name){lastUpdate=0;meter(name,0,1);}
    private void meter(String name,int index,int count){
        long start=SystemClock.elapsedRealtime();
        String title=count==1?name:"Файл "+(index+1)+" из "+count+" · "+name;
        client.meter=(n,total)->{
            long now=SystemClock.elapsedRealtime();
            if(lastUpdate!=0&&now-lastUpdate<180)return;
            lastUpdate=now;
            int part=(int)Math.min(1000,n*1000/Math.max(1,total));
            int value=Math.min(999,(index*1000+part)/count);
            String label=title+"\n"+size(n)+" из "+size(total)+" · "+size(n*1000/Math.max(1,now-start))+"/с";
            String chip=count==1?value/10+" %":(index+1)+" из "+count;
            owner.runOnUiThread(()->{
                if(!closed&&busy&&!client.cancelled){
                    panel.update();state.setText(label);status("Файлы · "+chip);progress.setProgress(value);
                }
            });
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
                throw new Exchange.Failure("Не удалось уменьшить фото. Можно отправить оставшиеся без сжатия.");
            }finally{if(image!=null)image.recycle();}
        }
    }
    private void upload(Intent data,boolean smaller){
        ClipData clip=data.getClipData();
        int n=clip==null?1:clip.getItemCount();
        if(n<1||n>LIMIT){
            state.setText("Выбери от 1 до "+LIMIT+" файлов за раз.");
            draw();return;
        }
        List<Item> selection=new ArrayList<>(n);
        for(int i=0;i<n;i++)selection.add(new Item(clip==null?data.getData():clip.getItemAt(i).getUri(),i));
        panel.set(selection,imagesSelected);
        sendQueue(selection,smaller);
    }
    private String retryLabel(){
        return "Осталось "+remaining.size()+" · "+(retryCompact?"сжатие фото":"без сжатия");
    }
    private void sendQueue(List<Item> selection,boolean smaller){
        if(busy||closed||!ready||selection.isEmpty())return;
        int total=selection.size(),room=LIMIT-visible.size();
        int checks=0;
        for(Item item:selection)if(item.ticket!=null)checks++;
        final boolean noRoom=total-checks>room;
        if(noRoom&&checks==0){
            showSent(Collections.emptyList(),selection,smaller,
                    "Выбрано "+total+". В папке «Обмен» свободных мест: "+room+
                    ". Перемести часть файлов из папки на ПК и нажми «Обновить» или выбери меньше файлов.");
            return;
        }
        job((smaller?"Готовлю фото":"Отправляю файлы")+" · 1 из "+total,true,()->{
            // В очереди только ссылки системного выбора. Декодируем по одному снимку.
            List<Exchange.Entry> sent=new ArrayList<>();
            List<Item> rest=new ArrayList<>();
            int i=0;
            String problem="";
            lastUpdate=0;
            try{
                for(;i<total;i++){
                    while(client.paused&&!client.cancelled)SystemClock.sleep(80);
                    if(client.cancelled)throw new InterruptedIOException();
                    if(i%BATCH==0){
                        if(i>0)client.endBatch();
                        client.beginBatch(Math.min(BATCH,total-i));
                    }
                    Item item=selection.get(i);
                    Uri uri=item.uri;
                    item.status="Подготовка";
                    if(item.ticket!=null){
                        item.status="Проверяю получение";
                        String saved;
                        try{saved=client.confirm(item.ticket);}
                        catch(IOException error){
                            if(client.cancelled)throw error;
                            item.status="Проверить получение";
                            problem="Проверь файл на ПК. Копию повторно не отправляю.";
                            rest.add(item);continue;
                        }
                        sent.add(new Exchange.Entry(saved,item.bytes));
                        item.name=saved;item.ticket=null;item.status="На ПК";
                        continue;
                    }
                    if(noRoom){
                        item.status="Нет места в папке";
                        problem="Освободи место на ПК и нажми «Обновить».";
                        rest.add(item);continue;
                    }
                    String name;
                    long bytes;
                    InputStream input;
                    try{
                        Source file=describe(uri);
                        name=file.name;
                        synchronized(item){item.name=name;item.bytes=file.size;}
                        if(!validName(name))throw new Exchange.Failure("Переименуй файл для Windows и выбери его заново.");
                        if(smaller){
                            long start=SystemClock.elapsedRealtime();
                            byte[] jpeg=Photo.copy(owner,uri);
                            int dot=name.lastIndexOf('.');
                            name=dot>0?name.substring(0,dot):name;
                            if(name.length()>155)name="Фото";
                            name+=" (копия).jpg";
                            bytes=jpeg.length;
                            input=new ByteArrayInputStream(jpeg);
                            ru.raketo4ka.ryadom.net.Zhurnal.w("обмен: JPEG "+(SystemClock.elapsedRealtime()-start)+
                                    " мс, КБ "+((file.size+1023)/1024)+" → "+((bytes+1023)/1024));
                        }else{
                            bytes=file.size;
                            input=owner.getContentResolver().openInputStream(uri);
                            if(input==null)throw new IOException();
                        }
                    }catch(IOException|RuntimeException local){
                        rest.add(item);
                        problem=local instanceof Exchange.Failure?local.getMessage():"Не удалось прочитать файл на телефоне.";
                        item.status=problem;
                        continue;
                    }
                    try{
                        if(client.cancelled)throw new InterruptedIOException();
                        meter(name,i,total);
                        item.status="Отправка";item.bytes=bytes;
                        String saved=client.send(input,name,bytes);
                        sent.add(new Exchange.Entry(saved,bytes));
                        item.name=saved;item.status="На ПК";
                    }finally{
                        // После подтверждения ПК ошибка закрытия источника не повод отправлять файл заново.
                        try{input.close();}catch(IOException|RuntimeException ignored){}
                    }
                }
            }catch(IOException|RuntimeException error){
                rest.addAll(selection.subList(i,total));
                Item current=selection.get(i);
                if(current.ticket==null)current.ticket=client.takeUnconfirmed();
                problem=client.cancelled?"Передача остановлена.":error instanceof Exchange.Failure?
                        error.getMessage():"Передача прервалась. Проверь связь с ПК.";
                if(current.ticket!=null)problem="Нет подтверждения. Проверь файл в папке на ПК. При повторе запрошу только подтверждение.";
                current.status=current.ticket==null?"Остановлено":"Проверить получение";
            }finally{client.endBatch();}
            String result=rest.isEmpty()?"Отправлено на "+recipient+" · "+(total==1?sent.get(0).name:"файлов "+total):
                    "Отправлено "+sent.size()+" из "+total+". "+problem;
            return ()->showSent(sent,rest,smaller,result);
        });
    }
    private void showSent(List<Exchange.Entry> sent,List<Item> rest,boolean smaller,String message){
        Set<String> names=new HashSet<>();
        for(Exchange.Entry item:sent)names.add(item.name);
        visible.removeIf(old->names.contains(old.name));
        while(visible.size()+sent.size()>LIMIT)visible.remove(visible.size()-1);
        visible.addAll(0,sent);
        remaining=rest;retryCompact=smaller;panel.update();
        if(!rest.isEmpty()){
            int checks=0;
            for(Item item:rest)if(item.ticket!=null)checks++;
            retry.setText(checks==0?"Дослать "+rest.size()+" · "+(smaller?"сжать фото":"без сжатия"):
                    checks==rest.size()?"Проверить получение":"Проверить и дослать оставшиеся");
        }
        render(false,false);
        state.setText(message);
        status(rest.isEmpty()?"Файлы · отправлено "+sent.size():"Файлы · осталось "+rest.size());
        draw();
    }
    private void receive(Exchange.Entry item){
        if(busy||closed)return;
        if(remaining.isEmpty())panel.set(Collections.emptyList(),false);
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
