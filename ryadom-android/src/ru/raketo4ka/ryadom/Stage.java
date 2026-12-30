package ru.raketo4ka.ryadom;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.widget.FrameLayout;

import java.util.Locale;

import ru.raketo4ka.ryadom.net.Cursor;
import ru.raketo4ka.ryadom.net.Frame;

/**
 * Сцена просмотра: картинка компьютера, свой курсор поверх неё и жесты.
 *
 * Система координат — экран компьютера целиком (scrW×scrH). Кадр несёт только
 * кусок экрана (cropX…cropH), SurfaceView ставится ровно на место этого куска:
 * left = ox + cropX·zoom, ширина cropW·zoom. zoom — точек телефона на точку
 * компьютера, ox/oy — где на телефоне левый верхний угол экрана компьютера.
 * Касание в точке (x, y) телефона — это ((x − ox)/(scrW·zoom), (y − oy)/(scrH·zoom))
 * в долях экрана компьютера, ровно как считает страница программы.
 */
final class Stage extends FrameLayout {
    interface Host {
        void cmd(String c);

        Cursor cursor();

        boolean direct();

        /** Залипшие модификаторы для щелчка («c», «sa»…), с их снятием. */
        String takeMods();

        void toggleKeyboard();

        void onZoomChanged();

        /** Нажата ли кнопка «Правый щелчок» в режиме касания — с её снятием. */
        boolean takeRight();
    }

    final SurfaceView sv;
    private final Host host;
    private final float density;
    private final float slop, pinchMin, step;

    // что показываем
    private int scrW, scrH, cropX, cropY, cropW, cropH;
    private boolean tiles;
    private Bitmap tileBmp;
    private Canvas tileCanvas;
    private final Object tileLk = new Object();
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    // как показываем
    private float zoom = 1, ox, oy, fit = 1;
    private int vpW, vpH;
    private boolean fitted;
    private String lastView = "";

    private final Drawable curIcon;
    private final TextPointer textPointer;

    // Острие обычной стрелки и центр текстового указателя указывают на одну точку.
    static final class TextPointer {
        private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float[] lines;
        TextPointer(float density) {
            float w = 3.5f * density, h = 8.5f * density;
            lines = new float[] {0, -h, 0, h, -w, -h, w, -h, -w, h, w, h};
            outline.setColor(0xED000000);
            outline.setStrokeWidth(3.4f * density);
            outline.setStrokeCap(Paint.Cap.ROUND);
            stroke.setColor(0xFFFFFFFF);
            stroke.setStrokeWidth(1.45f * density);
            stroke.setStrokeCap(Paint.Cap.ROUND);
        }
        void draw(Canvas canvas, float x, float y) {
            canvas.save();
            canvas.translate(x, y);
            canvas.drawLines(lines, outline);
            canvas.drawLines(lines, stroke);
            canvas.restore();
        }
    }
    private final int curSize;
    private long lastDraw;

    /**
     * Курсор — отдельным слоем поверх сцены, а не в её же рисовании. Компьютер
     * шлёт весь экран, и при приближении поверхность видео становится больше
     * экрана телефона; на его Vivo (Android 15) такая поверхность затирала всё,
     * что сцена рисовала поверх неё, — курсор пропадал, а кнопка меню, отдельный
     * элемент, оставалась видна (его жалоба 14.10.2026, журнал с телефона).
     */
    final View cursorLayer;

    Stage(Context c, Host h) {
        super(c);
        host = h;
        density = c.getResources().getDisplayMetrics().density;
        slop = 12 * density;
        pinchMin = 20 * density;
        step = 18 * density;
        setWillNotDraw(false);
        sv = new SurfaceView(c);
        addView(sv, new LayoutParams(1, 1));
        curSize = Ui.dp(c, 22);
        textPointer = new TextPointer(density);
        curIcon = c.getDrawable(R.drawable.ic_cursor);
        if (curIcon != null) curIcon.setBounds(0, 0, curSize, curSize);
        cursorLayer = new View(c) {
            @Override protected void onDraw(Canvas cv) { drawCursor(cv); }
        };
        cursorLayer.setWillNotDraw(false);
        cursorLayer.setClickable(false);
        cursorLayer.setFocusable(false);
    }

    // Всё, что перерисовывает сцену, перерисовывает и курсор.
    @Override public void invalidate() {
        super.invalidate();
        if (cursorLayer != null) cursorLayer.invalidate();
    }

    @Override public void postInvalidateOnAnimation() {
        super.postInvalidateOnAnimation();
        if (cursorLayer != null) cursorLayer.postInvalidateOnAnimation();
    }

    // ---------- что показываем ----------

    /** Заголовок кадра: где кусок лежит на экране и каков экран. Вызывать в потоке окна. */
    void setGeometry(int vx, int vy, int vw, int vh, int sw, int sh) {
        boolean scr = sw > 0 && (sw != scrW || sh != scrH || tiles);
        // Первый doFit уже должен видеть новый участок, иначе он раскладывает
        // прежнюю картинку и дважды сообщает о смене масштаба.
        boolean crop = vw > 0 && (vx != cropX || vy != cropY || vw != cropW || vh != cropH);
        if (crop) {
            cropX = vx;
            cropY = vy;
            cropW = vw;
            cropH = vh;
        }
        if (scr) {
            float k = fit > 0 && fitted ? zoom / fit : 1;
            float cx = scrW > 0 ? (vpW / 2f - ox) / zoom / scrW : 0.5f;
            float cy = scrH > 0 ? (vpH / 2f - oy) / zoom / scrH : 0.5f;
            if (tiles) host.cursor().setScreen(sw, sh, false);
            scrW = sw;
            scrH = sh;
            tiles = false;
            if (!fitted) {
                if (vpW > 0) doFit();
                else layoutSurface();
                fitted = true;
            } else {
                calcFit();
                zoom = Math.max(fit, fit * k);
                ox = vpW / 2f - cx * scrW * zoom;
                oy = vpH / 2f - cy * scrH * zoom;
                clampView();
                apply();
            }
        } else if (crop) layoutSurface();
    }

    boolean isTiles() { return tiles; }

    int scrW() { return scrW; }

    int cropX() { return cropX; }

    int cropY() { return cropY; }

    int cropW() { return cropW > 0 ? cropW : scrW; }

    int cropH() { return cropH > 0 ? cropH : scrH; }

    int scrH() { return scrH; }

    /** Запасной путь: плитки jpeg дорисовываем в свою картинку. Вызывается из потока канала. */
    void paintTiles(Frame.Tiles t, boolean switchToTiles) {
        synchronized (tileLk) {
            boolean resized = tileBmp == null || tileBmp.getWidth() != t.w || tileBmp.getHeight() != t.h;
            if (resized) {
                if (t.w <= 0 || t.h <= 0) return;
                tileBmp = Bitmap.createBitmap(t.w, t.h, Bitmap.Config.ARGB_8888);
                tileCanvas = new Canvas(tileBmp);
            }
            // После JPEG → видео → JPEG того же размера холст уже есть,
            // но setGeometry выключил его показ. Включаем и при повторе.
            if (switchToTiles || resized) {
                final int w = t.w, h = t.h;
                post(() -> {
                    if (tiles && scrW == w && scrH == h) return;
                    tiles = true;
                    scrW = w;
                    scrH = h;
                    cropX = cropY = 0;
                    cropW = w;
                    cropH = h;
                    host.cursor().setScreen(w, h, true);
                    doFit();
                    fitted = true;
                });
            }
            // Канал ввода мог переподключиться и забыть, что координаты — размер картинки.
            if (host.cursor().scrW() != t.w) host.cursor().setScreen(t.w, t.h, true);
            for (int k = 0; k < t.idx.length; k++) {
                Bitmap b = BitmapFactory.decodeByteArray(t.buf, t.off[k], t.len[k]);
                if (b == null) continue;
                if (t.idx[k] < 0) tileCanvas.drawBitmap(b, 0, 0, null);
                else tileCanvas.drawBitmap(b, t.tileX(t.idx[k]), t.tileY(t.idx[k]), null);
                b.recycle();
            }
        }
        postInvalidateOnAnimation();
    }

    // ---------- раскладка ----------

    /** Видимая часть: меньше экрана, когда открыта клавиатура. */
    void setViewport(int w, int h) {
        if (w == vpW && h == vpH) return;
        float cx = scrW > 0 && zoom > 0 ? (vpW / 2f - ox) / zoom : 0;
        float cy = scrH > 0 && zoom > 0 ? (vpH / 2f - oy) / zoom : 0;
        boolean first = vpW == 0;
        vpW = w;
        vpH = h;
        if (scrW <= 0) return;
        float k = fit > 0 ? zoom / fit : 1;
        calcFit();
        if (first) {
            doFit();
            return;
        }
        // Приближение держим, а не сбрасываем: клавиатура оставляет узкую полоску.
        zoom = Math.max(fit, fit * k);
        ox = vpW / 2f - cx * zoom;
        oy = vpH / 2f - cy * zoom;
        clampView();
        apply();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (vpW == 0 || (vpW == ow && vpH == oh)) setViewport(w, h);
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension(MeasureSpec.getSize(wSpec), MeasureSpec.getSize(hSpec));
        int w = Math.max(1, Math.round(cropW * zoom)), h = Math.max(1, Math.round(cropH * zoom));
        if (cropW <= 0) { w = 1; h = 1; }
        sv.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        placeSurface();
    }

    private void placeSurface() {
        int x = Math.round(ox + cropX * zoom), y = Math.round(oy + cropY * zoom);
        int w = sv.getMeasuredWidth(), h = sv.getMeasuredHeight();
        sv.layout(x, y, x + w, y + h);
    }

    private void calcFit() {
        if (scrW <= 0 || vpW <= 0) return;
        fit = Math.min((float) vpW / scrW, (float) vpH / scrH);
    }

    void doFit() {
        if (scrW <= 0 || vpW <= 0) return;
        calcFit();
        zoom = fit;
        ox = (vpW - scrW * zoom) / 2;
        oy = (vpH - scrH * zoom) / 2;
        apply();
    }

    /** «Весь экран»: картинка заполняет экран телефона целиком, лишнее уходит за край. */
    void doFill() {
        if (scrW <= 0 || vpW <= 0) return;
        calcFit();
        zoom = Math.max((float) vpW / scrW, (float) vpH / scrH);
        ox = (vpW - scrW * zoom) / 2;
        oy = (vpH - scrH * zoom) / 2;
        clampView();
        apply();
    }

    boolean zoomed() { return fit > 0 && zoom > fit * 1.02f; }

    /** Подвинуть вид к курсору, не меняя масштаб (при открытии клавиатуры). */
    void panToCursor() {
        Cursor c = host.cursor();
        if (scrW <= 0 || !c.known()) return;
        ox = vpW / 2f - (float) c.x() * zoom;
        oy = vpH / 2f - (float) c.y() * zoom;
        clampView();
        apply();
    }

    private void clampView() {
        if (scrW <= 0) return;
        float vw = scrW * zoom, vh = scrH * zoom;
        ox = vw <= vpW ? (vpW - vw) / 2 : Math.min(0, Math.max(vpW - vw, ox));
        oy = vh <= vpH ? (vpH - vh) / 2 : Math.min(0, Math.max(vpH - vh, oy));
    }

    private void layoutSurface() {
        // Размер мог измениться от заголовка кадра между двумя жестами.
        // Если сдвинулся только участок, повторное измерение не требуется.
        int w = Math.max(1, Math.round(cropW * zoom)), h = Math.max(1, Math.round(cropH * zoom));
        if (w != sv.getMeasuredWidth() || h != sv.getMeasuredHeight()) requestLayout();
        else placeSurface();
    }

    private void apply() {
        layoutSurface();
        invalidate();
        reportView();
        host.onZoomChanged();
    }

    // ---------- какой кусок смотрим ----------

    private final Runnable viewSend = this::sendView;

    private void sendView() {
        if (scrW <= 0 || tiles || vpW <= 0) return;
        int x = Math.max(0, (int) Math.floor(-ox / zoom));
        int y = Math.max(0, (int) Math.floor(-oy / zoom));
        int x2 = Math.min(scrW, (int) Math.ceil((vpW - ox) / zoom));
        int y2 = Math.min(scrH, (int) Math.ceil((vpH - oy) / zoom));
        int w = Math.max(16, x2 - x), h = Math.max(16, y2 - y);
        String key = x + "," + y + "," + w + "," + h;
        if (key.equals(lastView)) return;
        lastView = key;
        host.cmd("c=view&x=" + x + "&y=" + y + "&w=" + w + "&h=" + h);
    }

    /**
     * Сообщаем компьютеру, какой кусок экрана сейчас виден, — он снимает и
     * шлёт только его, картинка при приближении чётче. С задержкой: пока палец
     * двигается, вид меняется десятки раз в секунду.
     */
    private void reportView() {
        removeCallbacks(viewSend);
        postDelayed(viewSend, 350);
    }

    /** После переподключения ввода — сказать про вид заново. */
    void resendView() {
        lastView = "";
        reportView();
    }

    // ---------- рисование ----------

    @Override protected void dispatchDraw(Canvas c) {
        super.dispatchDraw(c);
        if (tiles) {
            synchronized (tileLk) {
                if (tileBmp != null) {
                    c.save();
                    c.translate(ox, oy);
                    c.scale(zoom * scrW / tileBmp.getWidth(), zoom * scrH / tileBmp.getHeight());
                    c.drawBitmap(tileBmp, 0, 0, bmpPaint);
                    c.restore();
                }
            }
        }
    }

    // Только внешний вид: координаты и передача движений работают во всех трёх режимах.
    private int cursorMode;
    private volatile boolean separateCursor;
    void setSeparateCursor(boolean separate) {
        if (separateCursor == separate) return;
        separateCursor = separate;
        cursorLayer.postInvalidateOnAnimation();
    }
    void setCursorMode(int mode) {
        cursorMode = mode;
        cursorLayer.invalidate();
    }
    private boolean hideQueued;
    private final Runnable hideHint = () -> {
        hideQueued = false;
        invalidatePointer();
    };
    private void invalidatePointer() {
        cursorLayer.postInvalidateOnAnimation();
    }
    private void phoneGesture() {
        if (cursorMode == Cursor.PC) return;
        host.cursor().phoneGesture(SystemClock.uptimeMillis());
        invalidatePointer();
    }
    private void drawCursor(Canvas c) {
        Cursor cur = host.cursor();
        long now = SystemClock.uptimeMillis();
        long dt = lastDraw == 0 ? 16 : now - lastDraw;
        lastDraw = now;
        boolean moving = cur.step(dt);
        if (scrW > 0 && curIcon != null && cur.scrW() > 0) {
            boolean text = cur.isText();
            if (cur.shouldDrawServer(cursorMode, separateCursor)) drawPointer(c, cur.serverX(), cur.serverY(), text);
            long hint = cur.phoneHintMs(cursorMode, now);
            if (cur.shouldDraw(cursorMode) || hint > 0) drawPointer(c, cur.x(), cur.y(), text);
            // Один отложенный вызов на жест, без непрерывной перерисовки в покое.
            if (hint > 0 && !hideQueued) hideQueued = cursorLayer.postDelayed(hideHint, hint);
        }
        if (moving) cursorLayer.postInvalidateOnAnimation();
        else lastDraw = 0;
    }
    private void drawPointer(Canvas c, double x, double y, boolean text) {
        float px = ox + (float) x * zoom, py = oy + (float) y * zoom;
        if (text) {
            textPointer.draw(c, px, py);
            return;
        }
        // Острие стрелки Tabler «pointer» — около (3.3, 3.3) из 24.
        float tip = curSize * 3.3f / 24f;
        c.save();
        c.translate(px - tip, py - tip);
        curIcon.draw(c);
        c.restore();
    }

    // ---------- жесты ----------

    private int fingers;
    private long t0;
    private float sx, sy, lx, ly, moved;
    private boolean armed, held;
    private String g2;
    private float pinch0, pinchPrev, midX, midY, accX, accY, hAcc, scrollAcc, g3Y, moved3;

    private final Runnable longPress = this::onLongPress;

    private void onLongPress() {
        if (fingers == 1 && moved < slop) {
            armed = true;
            Ui.buzz(getContext());
            if (host.direct()) absTo(sx, sy);
        }
    }

    private static float dist(MotionEvent e) {
        return (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int n = e.getPointerCount();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // Касания — сразу, а не пачкой к следующему кадру экрана.
                requestUnbufferedDispatch(e);
                fingers = 1;
                t0 = SystemClock.uptimeMillis();
                if (!host.direct()) phoneGesture();
                sx = lx = e.getX();
                sy = ly = e.getY();
                moved = 0;
                armed = held = false;
                g2 = null;
                removeCallbacks(longPress);
                // Удержание ~650 мс: отпустил на месте — правый щелчок, повёл — перетаскивание.
                postDelayed(longPress, 650);
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                fingers = Math.max(fingers, n);
                removeCallbacks(longPress);
                if (held) {
                    host.cmd("c=u&b=l");
                    held = false;
                }
                armed = false;
                if (n == 2) {
                    pinch0 = pinchPrev = dist(e);
                    midX = (e.getX(0) + e.getX(1)) / 2;
                    midY = (e.getY(0) + e.getY(1)) / 2;
                    g2 = null;
                    accX = accY = hAcc = scrollAcc = 0;
                } else if (n >= 3) {
                    g2 = "three";
                    g3Y = e.getY(0);
                    moved3 = 0;
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (fingers == 1 && n == 1) oneMove(e);
                else if (fingers == 2 && n == 2) twoMove(e);
                else if (n >= 3) moved3 = Math.max(moved3, Math.abs(e.getY(0) - g3Y));
                return true;

            case MotionEvent.ACTION_UP: {
                removeCallbacks(longPress);
                long dt = SystemClock.uptimeMillis() - t0;
                if (held) host.cmd("c=u&b=l");
                else if (fingers == 1) {
                    if (armed) {
                        host.takeRight();   // удержание и так правый щелчок — кнопку просто снимаем
                        click("r");
                    } else if (moved < slop) {
                        if (host.direct()) absTo(sx, sy);
                        click(host.takeRight() ? "r" : "l");
                    }
                } else if (fingers == 2 && g2 == null && dt < 350 && Math.abs(pinchPrev - pinch0) < pinchMin) {
                    click("r");
                } else if (fingers >= 3 && dt < 500 && moved3 < slop * 2) {
                    host.toggleKeyboard();
                }
                fingers = 0;
                held = armed = false;
                g2 = null;
                return true;
            }

            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                if (held) host.cmd("c=u&b=l");
                fingers = 0;
                held = armed = false;
                g2 = null;
                return true;

            default:
                return true;
        }
    }

    private void click(String b) {
        String m = host.takeMods();
        host.cmd("c=k&b=" + b + (m.isEmpty() ? "" : "&m=" + m));
    }

    private void oneMove(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        float mx = x - lx, my = y - ly;
        lx = x;
        ly = y;
        // Расстояние от точки старта, а не сумма шагов: дрожащий палец не мешает удержанию.
        moved = Math.max(moved, (float) Math.hypot(x - sx, y - sy));
        if (moved >= slop) removeCallbacks(longPress);
        if (armed && !held && moved >= slop) {
            held = true;
            host.cmd("c=d&b=l");
        }
        if (host.direct()) {
            if (moved >= slop || held) absTo(x, y);
        } else {
            // Как на странице: 1.6 точки компьютера на точку (css) пальца, с поправкой на приближение.
            float zc = zoom / density;
            float k = 1.6f / Math.max(0.35f, zc) / density;
            host.cursor().move(mx * k, my * k);
            if (mx != 0 || my != 0) phoneGesture();
            follow();
            invalidate();
        }
    }

    /**
     * Приближенный вид едет за курсором, когда его подводят пальцем к краю:
     * иначе курсор уходит за край куска и пропадает (его жалоба 14.10.2026).
     * Сам по себе, от движений мыши на компьютере, вид не двигается.
     */
    private void follow() {
        float[] s = outside();
        if (s == null) return;
        ox -= s[0];
        oy -= s[1];
        clampView();
        apply();
    }

    /**
     * Вид отвели двумя пальцами — курсор не остаётся за краем, а упирается в
     * него и едет вместе с видом, как стрелка в лупе Windows.
     */
    private void pushCursor() {
        float[] s = outside();
        if (s == null) return;
        host.cursor().move(-s[0] / zoom, -s[1] / zoom);
        invalidate();
    }

    /** Где курсор на экране телефона; null — места ещё нет. */
    private float[] cursorOnScreen() {
        Cursor c = host.cursor();
        if (scrW <= 0 || !c.known() || c.scrW() <= 0) return null;
        return new float[] { ox + (float) c.x() * zoom, oy + (float) c.y() * zoom };
    }

    /**
     * На сколько курсор вылез за поля видимого куска (в точках телефона, по
     * обеим осям); null — не вылез или весь экран и так виден.
     */
    private float[] outside() {
        if (scrW * zoom <= vpW + 1 && scrH * zoom <= vpH + 1) return null;
        float[] p = cursorOnScreen();
        if (p == null) return null;
        // Справа и снизу запас больше: стрелка рисуется от острия вправо-вниз.
        float l = Math.max(16 * density, vpW * 0.04f), t = Math.max(16 * density, vpH * 0.04f);
        float r = l + curSize, b = t + curSize;
        float sx = 0, sy = 0;
        if (p[0] < l) sx = p[0] - l;
        else if (p[0] > vpW - r) sx = p[0] - (vpW - r);
        if (p[1] < t) sy = p[1] - t;
        else if (p[1] > vpH - b) sy = p[1] - (vpH - b);
        return sx == 0 && sy == 0 ? null : new float[] { sx, sy };
    }

    private void absTo(float x, float y) {
        if (scrW <= 0) return;
        double nx = (x - ox) / (scrW * zoom), ny = (y - oy) / (scrH * zoom);
        nx = Math.max(0, Math.min(1, nx));
        ny = Math.max(0, Math.min(1, ny));
        host.cmd(String.format(Locale.ROOT, "c=a&x=%.5f&y=%.5f", nx, ny));
        host.cursor().setAbs(nx * scrW, ny * scrH);
        phoneGesture();
        invalidate();
    }

    /**
     * Два пальца: что это за жест, решаем один раз и до конца касания не меняем.
     * Щипок — масштаб картинки. Проводка — двигаем видимый кусок, а если двигать
     * некуда (весь экран и так влез), — колесо мыши, вверх-вниз и вбок.
     */
    private void twoMove(MotionEvent e) {
        float d = dist(e);
        float cx = (e.getX(0) + e.getX(1)) / 2, cy = (e.getY(0) + e.getY(1)) / 2;
        float dm = cy - midY, dmx = cx - midX;
        if (g2 == null) {
            if (Math.abs(d - pinch0) > pinchMin) g2 = "zoom";
            else {
                accY += dm;
                accX += dmx;
                if (Math.abs(accX) > step || Math.abs(accY) > step)
                    g2 = (scrW * zoom > vpW + 1 || scrH * zoom > vpH + 1) ? "pan" : "scroll";
            }
        }
        if ("zoom".equals(g2) && pinchPrev > 0 && scrW > 0) {
            float max = fit * 6;   // до шести раз: пока компьютер не прислал кусок поменьше, поверхность растёт вместе с приближением
            float nz = Math.max(fit, Math.min(max, zoom * d / pinchPrev));
            // В режиме трекпада приближаем вокруг курсора, а не вокруг пальцев:
            // смотрят туда, где курсор, и он не уезжает за край (его жалоба 14.10.2026).
            float ax = cx, ay = cy;
            float[] p = cursorOnScreen();
            if (!host.direct() && p != null && p[0] >= 0 && p[0] <= vpW && p[1] >= 0 && p[1] <= vpH) {
                ax = p[0];
                ay = p[1];
            }
            ox = ax - (ax - ox) * (nz / zoom);
            oy = ay - (ay - oy) * (nz / zoom);
            zoom = nz;
            clampView();
            if (!host.direct()) follow();
            apply();
        } else if ("pan".equals(g2)) {
            boolean mv = false;
            if (scrW * zoom > vpW + 1) { ox += dmx; mv = true; }
            else hAcc = wheel(hAcc + dmx, "h", true);
            if (scrH * zoom > vpH + 1) { oy += dm; mv = true; }
            else scrollAcc = wheel(scrollAcc + dm, "w", false);
            if (mv) {
                clampView();
                if (!host.direct()) pushCursor();
                apply();
            }
        } else if ("scroll".equals(g2)) {
            scrollAcc = wheel(scrollAcc + dm, "w", false);
            hAcc = wheel(hAcc + dmx, "h", true);
        }
        pinchPrev = d;
        midX = cx;
        midY = cy;
    }

    /** Накопленный сдвиг пальцев → щелчки колеса по 120, как на странице. Возвращает остаток. */
    private float wheel(float acc, String c, boolean horizontal) {
        // Суммируем деления только из одного события, сохраняя ось, знак и остаток.
        int ticks = (int) (acc / step);
        if (ticks != 0) {
            host.cmd("c=" + c + "&d=" + (ticks * (horizontal ? -120 : 120)));
            acc -= ticks * step;
        }
        return acc;
    }

}
