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
    private boolean compress,retryCompact;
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
        volatile String original;
        int group(){String n=original;return n==null?-1:Groups.type(n);}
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
    // Категории меняют только представление. Расширение не определяет разрешения,
    // сжатие или порядок отправки. Файлы с ПК здесь никогда не исполняются.
    private static final class Groups {
        static final int PHOTO=0, OTHER=6, ALL=7;
        static final String[] LABEL={"Фото","Видео","Документы","Приложения","Архивы","Аудио","Прочее","Все файлы"};
        static final Map<String,Integer> types=new HashMap<>();
        static {
            String[] extensions={
                "jpg jpeg png heic webp heif gif avif dng bmp tif tiff jpe",
                "mp4 webm mkv mov avi m4v 3gp ts mpeg mpg wmv flv",
                "pdf html htm txt doc docx xls xlsx ppt pptx odt ods odp csv md rtf epub fb2",
                "apk apks xapk aab exe msi apkm msix",
                "zip rar tar gz 7z bz2 xz tgz zst",
                "mp3 m4a ogg wav flac opus aac wma amr aiff"
            };
            for(int i=0;i<extensions.length;i++)
                for(String e:extensions[i].split(" "))types.put(e,i);
        }
        static int type(String name){
            int dot=name.lastIndexOf('.');
            if(dot<=0||dot==name.length()-1)return OTHER;
            Integer index=types.get(name.substring(dot+1).toLowerCase(Locale.ROOT));
            return index==null?OTHER:index;
        }
        static boolean matches(Item item,int group,String query){
            if(group!=ALL&&group!=item.group())return false;
            String original=item.original;
            return query.isEmpty()||item.name.toLowerCase(Locale.ROOT).contains(query)||
                    (original!=null&&original.toLowerCase(Locale.ROOT).contains(query));
        }
        final int[] count=new int[ALL+1],sent=new int[ALL+1];
        final Item[] photos=new Item[2];
        final StringBuilder other=new StringBuilder();
        int pending;
        Groups(List<Item> items){
            count[ALL]=items.size();
            for(Item file:items){
                int kind=file.group();
                boolean done="На ПК".equals(file.status);
                if(done)sent[ALL]++;
                if(kind<0){pending++;continue;}
                if(kind==PHOTO&&count[kind]<photos.length)photos[count[kind]]=file;
                if(kind==OTHER&&count[kind]<2){
                    if(other.length()>0)other.append(", ");
                    other.append(file.name);
                }
                count[kind]++;
                if(done)sent[kind]++;
            }
            if(count[OTHER]>2)other.append(" и ещё ").append(count[OTHER]-2);
        }
    }
    private final class Panel {
        final LinearLayout box,grid;
        final TextView all,reading;
        final Tile[] tiles=new Tile[Groups.ALL];
        final int[] icons={R.drawable.ic_quality,R.drawable.ic_desktop,R.drawable.ic_file_text,
                R.drawable.ic_phone,R.drawable.ic_folder,R.drawable.ic_volume,R.drawable.ic_dots};
        final int[] colors={Ui.ACCENT_TEXT,0xffbda6ff,0xff87caff,0xff76dbaf,0xffffc873,0xffffa5b7,Ui.TEXT2};
        final java.util.concurrent.ExecutorService metadata=java.util.concurrent.Executors.newSingleThreadExecutor();
        final java.util.concurrent.ThreadPoolExecutor pictures=new java.util.concurrent.ThreadPoolExecutor(
                1,1,10,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.LinkedBlockingQueue<>());
        final android.util.LruCache<Item,android.graphics.Bitmap> cache=new android.util.LruCache<Item,android.graphics.Bitmap>(4*1024*1024){
            @Override protected int sizeOf(Item key,android.graphics.Bitmap value){return value.getAllocationByteCount();}
        };
        List<Item> items=Collections.emptyList();
        volatile int generation;
        int visibleMask=-1;
        Browser browser;
        MenuDialog preview;
        TextView detail,detailName;
        Item selected;
        int dp(int n){return Ui.dp(owner,n);}
        LinearLayout.LayoutParams stretch(){return new LinearLayout.LayoutParams(0,-2,1);}
        boolean wide(){
            android.content.res.Configuration c=owner.getResources().getConfiguration();
            return Math.min(c.screenWidthDp,480)>=360*c.fontScale;
        }
        Panel(LinearLayout parent){
            box=MenuUi.column(owner);
            parent.addView(box,MenuUi.lp(-1,-2));
            LinearLayout head=MenuUi.line(owner);
            head.addView(Ui.text(owner,"Содержимое",17,Ui.TEXT,true),stretch());
            all=Ui.text(owner,"",15,Ui.ACCENT_TEXT,true);
            all.setGravity(android.view.Gravity.CENTER);
            all.setMinHeight(dp(48));
            all.setMinWidth(dp(72));
            all.setBackground(Ui.press(Ui.round(0,dp(12)),dp(12)));
            all.setOnClickListener(v->open(Groups.ALL));
            head.addView(all);
            box.addView(head,MenuUi.lp(-1,-2));
            reading=Ui.text(owner,"",13,Ui.TEXT2,false);
            box.addView(reading,MenuUi.lp(-1,-2));
            grid=MenuUi.column(owner);
            box.addView(grid,MenuUi.lp(-1,-2));
            box.setVisibility(View.GONE);
            pictures.allowCoreThreadTimeOut(true);
        }
        void close(){
            generation++;
            dismissChildren();
            metadata.shutdownNow();pictures.shutdownNow();activeThumbs.clear();cache.evictAll();
        }
        void dismissChildren(){
            if(preview!=null)preview.dismiss();
            if(browser!=null)browser.window.dismiss();
            preview=null;browser=null;selected=null;detail=detailName=null;
        }
        void set(List<Item> queue){
            final int id=++generation;
            dismissChildren();
            pictures.getQueue().clear();activeThumbs.clear();cache.evictAll();
            items=queue;
            box.setVisibility(items.isEmpty()?View.GONE:View.VISIBLE);
            update();
            if(queue.isEmpty())return;
            // Провайдер может быть облачным. Начало отправки не ждёт чтения всей очереди.
            metadata.execute(()->{
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                long last=0;
                for(Item item:queue){
                    if(closed||id!=generation)return;
                    if(item.original==null){
                        try{
                            Source source=describe(item.uri,false);
                            synchronized(item){
                                if(item.original==null){
                                    item.name=source.name;item.bytes=source.size;item.original=source.name;
                                }
                            }
                        }catch(IOException|RuntimeException e){
                            synchronized(item){if(item.original==null)item.original="";}
                        }
                    }
                    long now=SystemClock.elapsedRealtime();
                    if(now-last>=160){postUpdate(id);last=now;}
                }
                postUpdate(id);
            });
        }
        void postUpdate(int id){
            owner.runOnUiThread(()->{if(!closed&&generation==id)update();});
        }
        void update(){
            Groups g=new Groups(items);
            String label="Все "+items.size();
            if(!label.contentEquals(all.getText()))all.setText(label);
            all.setContentDescription("Все файлы, "+g.sent[Groups.ALL]+" из "+items.size()+" на ПК");
            reading.setVisibility(g.pending>0?View.VISIBLE:View.GONE);
            if(g.pending>0)reading.setText("Читаю имена файлов… "+(items.size()-g.pending)+" из "+items.size());
            int mask=0;
            for(int i=0;i<tiles.length;i++)if(g.count[i]>0)mask|=1<<i;
            if(mask!=visibleMask){
                visibleMask=mask;
                discardImages(grid);grid.removeAllViews();
                Arrays.fill(tiles,null);
                LinearLayout line=null;
                int n=Integer.bitCount(mask&((1<<Groups.OTHER)-1));
                for(int k=0;k<tiles.length;k++){
                    if(g.count[k]==0)continue;
                    boolean single=k==Groups.OTHER||!wide()||(line==null&&n==1);
                    if(line==null||single){
                        line=MenuUi.line(owner);
                        grid.addView(line,MenuUi.lp(-1,-2));
                        MenuUi.gap(grid,8);
                    }else line.addView(new View(owner),MenuUi.lp(dp(8),1));
                    tiles[k]=new Tile(k);
                    line.addView(tiles[k].card,stretch());
                    if(single||line.getChildCount()>1)line=null;
                    n--;
                }
            }
            for(Tile tile:tiles)if(tile!=null)tile.bind(g);
            if(browser!=null)browser.refresh();
            if(detail!=null&&selected!=null){
                detailName.setText(selected.name);
                detail.setText(selected.detail());
            }
        }
        final class Tile {
            final LinearLayout card=MenuUi.column(owner);
            final TextView count=Ui.text(owner,"",15,Ui.TEXT,true);
            final TextView status=Ui.text(owner,"",13,Ui.TEXT2,false);
            final ProgressBar bar=new ProgressBar(owner,null,android.R.attr.progressBarStyleHorizontal);
            final int kind;
            final android.widget.ImageView[] thumbnails=new android.widget.ImageView[2];
            Tile(int index){
                kind=index;
                int r=dp(15),p=dp(12);
                card.setBackground(Ui.press(Ui.round(Ui.SURFACE2,r),r));
                card.setPadding(p,p,p,dp(8));
                card.setFocusable(true);
                card.setOnClickListener(v->open(index));
                LinearLayout top=MenuUi.line(owner);
                if(kind==Groups.PHOTO){
                    for(int i=0;i<2;i++){
                        thumbnails[i]=image();
                        LinearLayout.LayoutParams lp=MenuUi.lp(dp(31),dp(27));
                        if(i>0)lp.leftMargin=dp(3);
                        top.addView(thumbnails[i],lp);
                    }
                }else top.addView(MenuUi.icon(owner,icons[kind],colors[kind],23),MenuUi.lp(dp(27),dp(27)));
                count.setGravity(android.view.Gravity.END);
                top.addView(count,stretch());
                card.addView(top,MenuUi.lp(-1,-2));
                MenuUi.gap(card,5);
                card.addView(Ui.text(owner,Groups.LABEL[kind],15,Ui.TEXT,true),MenuUi.lp(-1,-2));
                status.setSingleLine(true);status.setEllipsize(android.text.TextUtils.TruncateAt.END);
                card.addView(status,MenuUi.lp(-1,-2));
                bar.setProgressTintList(android.content.res.ColorStateList.valueOf(colors[kind]));
                card.addView(bar,MenuUi.lp(-1,dp(11)));
            }
            void bind(Groups g){
                int n=g.count[kind],done=g.sent[kind];
                count.setText(String.valueOf(n));
                String text=done+" из "+n+" на ПК";
                status.setText(kind==Groups.OTHER?g.other.toString():text);
                card.setContentDescription(Groups.LABEL[kind]+", "+text);
                bar.setMax(n);bar.setProgress(done);
                if(kind==Groups.PHOTO)for(int i=0;i<2;i++){
                    thumbnails[i].setVisibility(g.photos[i]==null?View.GONE:View.VISIBLE);
                    bindImage(thumbnails[i],g.photos[i],grid);
                }
            }
        }
        android.widget.ImageView image(){
            android.widget.ImageView view=new android.widget.ImageView(owner);
            view.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            view.setBackground(Ui.round(Ui.SURFACE,dp(7)));
            view.setClipToOutline(true);
            return view;
        }
        // При прокрутке удаляем устаревшие задачи, а готовые миниатюры храним только в памяти.
        final class Thumb implements Runnable {
            final Item item;
            final android.widget.ImageView view;
            final Object scope;
            final boolean large;
            final int id=generation;
            Thumb(android.widget.ImageView v,Item f,boolean big,Object group){view=v;item=f;large=big;scope=group;}
            @Override public void run(){
                if(closed||id!=generation||!active)return;
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                try{
                    android.graphics.Bitmap b=large?null:cache.get(item);
                    final android.graphics.Bitmap bitmap=b!=null?b:decode(item.uri,large?960:256);
                    if(bitmap==null)return;
                    owner.runOnUiThread(()->{
                        if(closed||id!=generation||!active||view.getTag()!=this)return;
                        if(!large)cache.put(item,bitmap);
                        view.setImageBitmap(bitmap);
                    });
                }catch(IOException|RuntimeException|OutOfMemoryError ignored){
                    // Отказ в миниатюре не прерывает передачу исходного файла.
                }finally{owner.runOnUiThread(()->activeThumbs.remove(this));}
            }
            volatile boolean active=true;
        }
        void discardImages(Object scope){
            for(Thumb t:new ArrayList<>(activeThumbs)){
                if(t.scope==scope){
                    t.active=false;pictures.remove(t);activeThumbs.remove(t);
                }
            }
        }
        final Set<Thumb> activeThumbs=new HashSet<>();
        void bindImage(android.widget.ImageView v,Item f,Object scope){
            boolean large=scope instanceof MenuDialog;
            Thumb old=(Thumb)v.getTag();
            if(old!=null){
                if(old.item==f&&old.id==generation&&old.active)return;
                old.active=false;pictures.remove(old);activeThumbs.remove(old);
            }
            v.setTag(null);v.setImageDrawable(null);
            if(f==null||closed)return;
            Thumb next=new Thumb(v,f,large,scope);
            v.setTag(next);
            android.graphics.Bitmap b=cache.get(f);
            if(b!=null)v.setImageBitmap(b);
            else v.setImageDrawable(Ui.icon(owner,icons[0],colors[0],dp(22)));
            if(b==null||large){activeThumbs.add(next);pictures.execute(next);}
        }
        android.graphics.Bitmap decode(Uri uri,int bound)throws IOException{
            if(uri==null||!"content".equals(uri.getScheme()))return null;
            android.content.ContentResolver resolver=owner.getContentResolver();
            if(android.os.Build.VERSION.SDK_INT>=29){
                try{
                    android.graphics.Bitmap b=resolver.loadThumbnail(uri,new android.util.Size(bound,bound),null);
                    if(b!=null&&b.getWidth()<=bound&&b.getHeight()<=bound)return b;
                }catch(IOException|RuntimeException ignored){}
            }
            if(android.os.Build.VERSION.SDK_INT>=28){
                try{return android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(resolver,uri),
                    (decoder,info,source)->{
                        int w=info.getSize().getWidth(),h=info.getSize().getHeight(),side=Math.max(w,h);
                        if(w<=0||h<=0||(long)w*h>120000000)throw new IllegalArgumentException();
                        if(side>bound)decoder.setTargetSize(Math.max(1,(int)(w*(long)bound/side)),Math.max(1,(int)(h*(long)bound/side)));
                    });}catch(IOException|RuntimeException ignored){ /* Провайдер может отдавать только поток. */ }
            }
            android.graphics.BitmapFactory.Options o=new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds=true;
            try(InputStream in=resolver.openInputStream(uri)){android.graphics.BitmapFactory.decodeStream(in,null,o);}
            if(o.outWidth<=0||o.outHeight<=0||(long)o.outWidth*o.outHeight>120000000)return null;
            o.inJustDecodeBounds=false;
            o.inSampleSize=1;
            while(Math.max(o.outWidth,o.outHeight)/o.inSampleSize>bound)o.inSampleSize*=2;
            try(InputStream in=resolver.openInputStream(uri)){return android.graphics.BitmapFactory.decodeStream(in,null,o);}
        }
        void open(int kind){
            if(closed||browser!=null||owner.isFinishing()||owner.isDestroyed())return;
            browser=new Browser(kind);
            browser.show();
        }
        final class Browser extends android.widget.BaseAdapter {
            final android.app.Dialog window=new android.app.Dialog(owner,R.style.Dialog_Ryadom);
            final android.widget.GridView list=new android.widget.GridView(owner);
            final TextView heading=Ui.text(owner,"",18,Ui.TEXT,true);
            final TextView empty=Ui.text(owner,"Ничего не найдено",15,Ui.TEXT2,false);
            final android.widget.EditText input=new android.widget.EditText(owner);
            final ArrayList<Item> found=new ArrayList<>();
            final int kind;
            final boolean gallery;
            String query="";
            Browser(int index){
                kind=index;gallery=index==Groups.PHOTO;
                window.setOwnerActivity(owner);
                window.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
                LinearLayout sheet=MenuUi.column(owner);
                sheet.setPadding(dp(10),dp(8),dp(10),dp(12));
                LinearLayout header=MenuUi.line(owner);
                header.addView(MenuUi.iconButton(owner,R.drawable.ic_arrow_left,"Назад",window::dismiss));
                header.addView(heading,stretch());
                sheet.addView(header,MenuUi.lp(-1,-2));
                sheet.setFocusableInTouchMode(true);sheet.requestFocus();
                input.setHint("Имя или расширение");input.setSingleLine(true);
                input.setTextSize(16);input.setTextColor(Ui.TEXT);input.setHintTextColor(Ui.TEXT2);
                input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE|android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
                input.setBackground(Ui.round(Ui.SURFACE2,dp(12)));
                input.setPadding(dp(14),dp(9),dp(14),dp(9));
                input.setMinimumHeight(dp(48));
                input.addTextChangedListener(new android.text.TextWatcher(){
                    public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                    public void onTextChanged(CharSequence s,int start,int before,int count){}
                    public void afterTextChanged(android.text.Editable text){
                        query=text.toString().trim().toLowerCase(Locale.ROOT);refresh();list.setSelection(0);
                    }
                });
                sheet.addView(input,MenuUi.lp(-1,-2));
                MenuUi.gap(sheet,8);
                list.setNumColumns(gallery&&wide()?2:1);
                list.setVerticalSpacing(dp(6));list.setHorizontalSpacing(dp(6));
                list.setAdapter(this);
                list.setOnItemClickListener((parent,view,i,id)->{
                    Object tag=view.getTag();
                    if(tag instanceof Row)inspect(((Row)tag).bound);
                });
                sheet.addView(list,new LinearLayout.LayoutParams(-1,0,1));
                empty.setGravity(android.view.Gravity.CENTER);
                sheet.addView(empty,new LinearLayout.LayoutParams(-1,0,1));
                list.setEmptyView(empty);
                window.setContentView(sheet);
                window.setOnDismissListener(d->{discardImages(this);if(browser==this)browser=null;});
                window.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|
                        android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            }
            void show(){
                refresh();
                try{
                    window.show();
                    android.util.DisplayMetrics dm=owner.getResources().getDisplayMetrics();
                    window.getWindow().setLayout(Math.min(dp(496),dm.widthPixels-dp(12)),Math.min(dp(680),dm.heightPixels-dp(24)));
                }catch(android.view.WindowManager.BadTokenException e){browser=null;}
            }
            void refresh(){
                found.clear();
                int total=0;
                for(Item item:items){
                    if(kind!=Groups.ALL&&item.group()!=kind)continue;
                    total++;
                    if(Groups.matches(item,kind,query))found.add(item);
                }
                heading.setText(Groups.LABEL[kind]+" · "+(query.isEmpty()?"":found.size()+" из ")+total);
                input.setVisibility(total>8||input.length()>0?View.VISIBLE:View.GONE);
                notifyDataSetChanged();
            }
            public int getCount(){return found.size();}
            public Item getItem(int i){return found.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View recycled,android.view.ViewGroup parent){
                Row row=recycled==null?new Row():(Row)recycled.getTag();
                row.bind(found.get(i));return row.view;
            }
            final class Row {
                final LinearLayout view=gallery?MenuUi.column(owner):MenuUi.line(owner);
                final android.widget.ImageView icon=image();
                final TextView name=Ui.text(owner,"",15,Ui.TEXT,true);
                final TextView status=Ui.text(owner,"",13,Ui.TEXT2,false);
                Item bound;
                Row(){
                    view.setTag(this);int p=dp(9);
                    view.setBackground(Ui.round(Ui.SURFACE2,dp(12)));
                    view.setPadding(p,p,p,p);
                    view.addView(icon,MenuUi.lp(gallery?-1:dp(42),dp(gallery?104:42)));
                    LinearLayout labels=MenuUi.column(owner);
                    labels.setPadding(gallery?0:dp(10),gallery?dp(6):0,0,0);
                    name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                    status.setSingleLine(true);status.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    labels.addView(name,MenuUi.lp(-1,-2));labels.addView(status,MenuUi.lp(-1,-2));
                    view.addView(labels,gallery?MenuUi.lp(-1,-2):stretch());
                }
                void bind(Item item){
                    bound=item;
                    name.setText(item.name);status.setText(item.detail());
                    status.setTextColor("На ПК".equals(item.status)?Ui.OK:Ui.TEXT2);
                    int k=item.group();
                    if(k==Groups.PHOTO){
                        icon.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                        bindImage(icon,item,Browser.this);
                    }else{
                        bindImage(icon,null,Browser.this);
                        if(k<0)k=Groups.OTHER;
                        icon.setScaleType(android.widget.ImageView.ScaleType.CENTER);
                        icon.setImageDrawable(Ui.icon(owner,icons[k],colors[k],dp(24)));
                    }
                }
            }
        }
        void inspect(Item file){
            if(file==null||closed||preview!=null||browser==null)return;
            int k=file.group();
            if(k<0)k=Groups.OTHER;
            MenuDialog info=new MenuDialog(owner,icons[k],"Сведения");
            LinearLayout content=MenuUi.column(owner);
            if(k==Groups.PHOTO){
                android.widget.ImageView picture=image();
                picture.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                content.addView(picture,MenuUi.lp(-1,dp(230)));
                bindImage(picture,file,info);
                MenuUi.gap(content,10);
            }
            detailName=Ui.text(owner,file.name,16,Ui.TEXT,true);
            content.addView(detailName,MenuUi.lp(-1,-2));
            detail=Ui.text(owner,file.detail(),15,Ui.TEXT2,false);
            content.addView(detail,MenuUi.lp(-1,-2));
            selected=file;
            info.content(content).close("Назад");
            info.setOnDismissListener(d->{discardImages(info);if(preview==info){preview=null;detail=detailName=null;selected=null;}});
            preview=info.open();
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
            remaining=Collections.emptyList();panel.set(remaining);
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
        closed=true;client.cancelled=true;panel.close();clearTemp();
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
        try {compact=images&&compress;owner.startActivityForResult(intent,PICK);picking=PICK;}
        catch(RuntimeException e){state.setText("Не удалось открыть выбор файлов");}
    }
    private Source describe(Uri uri)throws IOException{
        return describe(uri,true);
    }
    private Source describe(Uri uri,boolean requireSize)throws IOException{
        if(uri==null||!"content".equals(uri.getScheme()))throw new IOException();
        try(Cursor c=owner.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
            if(c==null||!c.moveToFirst()||c.isNull(0)||(requireSize&&c.isNull(1))) throw new Exchange.Failure("Не удалось узнать размер. Сохрани файл на телефон и выбери ещё раз.");
            String name=c.getString(0);long n=c.isNull(1)?-1:c.getLong(1);
            if((requireSize&&(n<0||n>(32L<<30)))||name.length()>180||name.isEmpty()||name.contains("/")||name.contains("\\")||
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
        panel.set(selection);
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
                        synchronized(item){item.name=name;item.bytes=file.size;item.original=name;}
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
        if(remaining.isEmpty())panel.set(Collections.emptyList());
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
