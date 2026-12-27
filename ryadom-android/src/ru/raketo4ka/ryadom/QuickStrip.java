package ru.raketo4ka.ryadom;

import android.content.Context;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import java.util.function.Consumer;
import ru.raketo4ka.ryadom.PanelPrefs.Action;

/** Один набор команд для раскрывающейся и закреплённой панели.
 * Ловим движение в родителе: Android отменяет нажатие команды при перетаскивании. */
final class QuickStrip extends LinearLayout {
    private final Store store;
    private final Consumer<Action> execute;
    private final int slop;
    private final Context context;
    private int style, left, top, right, bottom;
    private boolean dragging, scrollable, scrolling;
    private Runnable afterMove;
    private float downX, downY, initialX, initialY;
    private String key;
    private String signature="";
    private LinearLayout soundKey, rightKey;
    private boolean soundOn, rightOn;
    private int iconPx;
    private float keyRadius;

    QuickStrip(Context c,Store store,Consumer<Action> run) {
        super(c);
        context=c;
        this.store=store;
        execute=run;
        slop=ViewConfiguration.get(c).getScaledTouchSlop();
        setClickable(true);
        setVisibility(GONE);
        setElevation(dp(6));
        setOrientation(VERTICAL);
    }
    void onMoved(Runnable callback){afterMove=callback;}
    private int dp(float d){return Ui.dp(context,d);}
    private static float clamp(float x,int min,int max){return Math.max(min,Math.min(x,max));}
    private void place(float x,float y){
        setX(clamp(x,left,right-getMeasuredWidth()));
        setY(clamp(y,top,bottom-getMeasuredHeight()));
    }

    void layoutFor(int w,int h,int l,int t,int r,int b,int mode){
        if(w<1||h<1)return;
        String actions=store.str(PanelPrefs.ITEMS);
        int percent=PanelPrefs.size(store);
        boolean popupRow=mode==PanelPrefs.BUTTON && PanelPrefs.buttonRow(store);
        boolean singleRow=popupRow || mode==PanelPrefs.ROW;
        String id=w+":"+h+":"+l+":"+t+":"+r+":"+b+":"+mode+":"+popupRow+":"+actions+":"+percent;
        if(signature.equals(id))return;
        signature=id;
        dragging=false;
        style=mode;
        left=l+dp(6);top=t+dp(6);right=w-r-dp(6);bottom=h-b-dp(6);
        key=(popupRow?"stripButtonRow":"strip"+mode)+(h>w?"p":"l");
        int width=Math.max(dp(44),right-left),height=Math.max(dp(44),bottom-top);
        // В низком окне оставляем компактные значки.
        // Исходный режим и нормированные координаты сохраняются.
        boolean compact=height<dp(248);
        boolean grid=!compact && mode==PanelPrefs.BUTTON && !popupRow;
        boolean vertical=!compact && mode==PanelPrefs.COLUMN;
        float scale=percent/100f;
        List<Action> list=PanelPrefs.actions(actions);
        list.add(Action.MENU);
        int n=list.size();
        int border=dp(4);
        int minW=dp(grid?Math.min(86f,98*scale):44);
        int minH=dp(grid?Math.min(60f,64*scale):44);
        int maxCols=Math.max(1,(width-2*border)/minW);
        int maxRows=Math.max(1,(height-2*border)/minH);
        int cols=singleRow?n:vertical?(n+maxRows-1)/maxRows:Math.min(n,maxCols);
        int rows=(n+cols-1)/cols;
        if((grid || compact) && rows>1)cols=(n+rows-1)/rows;
        if(rows>maxRows){rows=Math.min(n,maxRows);cols=(n+rows-1)/rows;}
        int cellW=dp(Math.max(44,(grid?98:50)*scale));
        if(!singleRow)cellW=Math.min(cellW,(width-2*border)/cols);
        int cellH=Math.min(dp(Math.max(44,(grid?64:50)*scale)),(height-2*border)/rows);
        // Даже у панели по центру с одной из сторон должно оставаться место для
        // крестика или микрофона (52 dp с отступом 8 dp). У края уже есть 6 dp.
        int clearance=2*(dp(52)+dp(8)-dp(6))+2;
        int spareW=(width-2*border-clearance)/cols, spareH=(height-2*border-clearance)/rows;
        int limit=width-2*border;
        if(singleRow){
            // При крупном масштабе сохраняем выбранный размер. В узком окне
            // прокручиваем одну строку вместо переноса или слишком мелких кнопок.
            if(cellH>spareH)limit=Math.max(dp(44),limit-clearance);
            if(percent<=100)cellW=Math.min(cellW,Math.max(minW,limit/cols));
        } else if(cellW>spareW && cellH>spareH){
            if((long)spareW*cellH>(long)spareH*cellW)cellW=Math.max(dp(28),spareW);
            else cellH=Math.max(dp(28),spareH);
        }
        int small=Math.min(cellW,cellH);
        int m=Math.max(0,Math.min(dp(2),(small-dp(44))/2));
        iconPx=Math.min(dp(22*scale),small-2*m-dp(2));
        keyRadius=grid?dp(15*scale):small/2f;
        setPadding(border,border,border,border);
        setBackground(Ui.roundStroke(grid?Ui.SURFACE:0xF022252B,0x30FFFFFF,dp(1),grid?dp(20*scale):small/2f+border));
        removeAllViews();
        rightKey=soundKey=null;
        scrollable=singleRow && cellW*cols>limit;
        for(int y=0;y<rows;y++){
            LinearLayout line=MenuUi.line(context);
            line.setGravity(Gravity.CENTER);
            if(scrollable){
                HorizontalScrollView scroll=new HorizontalScrollView(context);
                scroll.setHorizontalScrollBarEnabled(false);
                scroll.setHorizontalFadingEdgeEnabled(true);
                scroll.setFadingEdgeLength(dp(16));
                scroll.addView(line,new HorizontalScrollView.LayoutParams(-2,cellH));
                addView(scroll,MenuUi.lp(limit,cellH));
            } else addView(line,MenuUi.lp(cellW*cols,cellH));
            for(int x=0;x<cols;x++){
                int idx=vertical?x*rows+y:y*cols+x;
                if(idx>=n)continue;
                Action a=list.get(idx);
                LinearLayout item=MenuUi.column(context);
                item.setGravity(Gravity.CENTER);
                item.setContentDescription(a.label);
                item.setTooltipText(a.label);
                item.setFocusable(true);
                item.setOnClickListener(v->{Ui.buzz(context);execute.accept(a);});
                View icon=new View(context);
                icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                item.addView(icon,MenuUi.lp(iconPx,iconPx));
                if(grid && cellH>=dp(50)){
                    TextView text=Ui.text(context,a.label,12,Ui.TEXT,false);
                    text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,Math.max(11f,12*scale));
                    text.setGravity(Gravity.CENTER);
                    text.setMaxLines(1);
                    int maxW=cellW-dp(9);
                    float fit=Math.min(1f,maxW/Math.max(1f,text.getPaint().measureText(a.label)));
                    int labelH=Math.min(cellH-2*m-iconPx,dp(Math.max(19f,21*scale)));
                    text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,Math.min(labelH*.78f,text.getTextSize()*fit));
                    text.setIncludeFontPadding(false);
                    item.addView(text,MenuUi.lp(-1,labelH));
                }
                LayoutParams p=new LayoutParams(cellW-2*m,cellH-2*m);
                p.setMargins(m,m,m,m);
                line.addView(item,p);
                if(a==Action.RIGHT)rightKey=item;
                if(a==Action.SOUND)soundKey=item;
                paint(item,a.icon,false);
            }
        }
        update(soundOn,rightOn);
        measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.AT_MOST),MeasureSpec.makeMeasureSpec(height,MeasureSpec.AT_MOST));
        restorePosition(getMeasuredWidth(),getMeasuredHeight());
        requestLayout();
    }

    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) {
        super.onSizeChanged(w,h,oldW,oldH);
        if(key!=null && !dragging)restorePosition(w,h);
    }
    private void restorePosition(int w, int h) {
        int mode=style;
        int rangeX=Math.max(0,right-left-w);
        int rangeY=Math.max(0,bottom-top-h);
        float fx=store.fnum(key+"x",mode==PanelPrefs.COLUMN?1f:0.5f);
        float fy=store.fnum(key+"y",mode==PanelPrefs.COLUMN?0.5f:1f);
        setX(left+rangeX*clamp(fx,0,1));
        setY(top+rangeY*clamp(fy,0,1));
    }
    private void paint(LinearLayout v,int icon,boolean active){
        if(v==null)return;
        int color=active?Ui.ACCENT_TEXT:Ui.TEXT;
        float radius=keyRadius;
        v.setSelected(active);
        v.setBackground(Ui.press(Ui.round(active?Ui.ACCENT_DIM:style==PanelPrefs.BUTTON?Ui.SURFACE2:0,radius),radius));
        v.getChildAt(0).setBackground(Ui.icon(context,icon,color,iconPx));
        if(v.getChildCount()>1)((TextView)v.getChildAt(1)).setTextColor(color);
    }
    void update(boolean sound,boolean rightPressed){
        soundOn=sound;rightOn=rightPressed;
        paint(soundKey,sound?R.drawable.ic_volume:R.drawable.ic_volume_off,sound);
        if(soundKey!=null)soundKey.setContentDescription(sound?"Звук включён":"Звук выключен");
        paint(rightKey,R.drawable.ic_mouse,rightPressed);
    }
    private void begin(MotionEvent e){
        downX=e.getRawX();downY=e.getRawY();initialX=getX();initialY=getY();dragging=scrolling=false;
    }
    private void finishMove(){
        boolean moved=dragging;
        dragging=false;
        if(moved && afterMove!=null)afterMove.run();
    }
    private boolean moved(MotionEvent e){
        return Math.hypot(e.getRawX()-downX,e.getRawY()-downY)>slop;
    }
    @Override public boolean onInterceptTouchEvent(MotionEvent e){
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN)begin(e);
        if(e.getActionMasked()==MotionEvent.ACTION_MOVE && moved(e)){
            // В переполненной строке движение вдоль значков листает их.
            // Поперёк строки по-прежнему можно сдвинуть всю панель.
            if(scrollable && (scrolling || Math.abs(e.getRawX()-downX)>Math.abs(e.getRawY()-downY))){
                scrolling=true;
                return false;
            }
            dragging=true;
            place(initialX+e.getRawX()-downX,initialY+e.getRawY()-downY);
            return true;
        }
        return false;
    }
    @Override public boolean onTouchEvent(MotionEvent e){
        switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN:begin(e);break;
            case MotionEvent.ACTION_MOVE:
                if(dragging||moved(e)){
                    dragging=true;place(initialX+e.getRawX()-downX,initialY+e.getRawY()-downY);
                }
                break;
            case MotionEvent.ACTION_UP:
                if(dragging){
                    store.putNum(key+"x",(getX()-left)/Math.max(1,right-left-getMeasuredWidth()));
                    store.putNum(key+"y",(getY()-top)/Math.max(1,bottom-top-getMeasuredHeight()));
                }
                finishMove();break;
            case MotionEvent.ACTION_CANCEL:finishMove();break;
            default:break;
        }
        return true;
    }
}
