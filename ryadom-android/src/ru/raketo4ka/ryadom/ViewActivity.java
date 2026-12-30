package ru.raketo4ka.ryadom;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import javax.net.ssl.HttpsURLConnection;

import ru.raketo4ka.ryadom.net.Api;
import ru.raketo4ka.ryadom.net.AudioLink;
import ru.raketo4ka.ryadom.net.Cursor;
import ru.raketo4ka.ryadom.net.Discovery;
import ru.raketo4ka.ryadom.net.Frame;
import ru.raketo4ka.ryadom.net.Handoff;
import ru.raketo4ka.ryadom.net.Http;
import ru.raketo4ka.ryadom.net.InputLink;
import ru.raketo4ka.ryadom.net.Json;
import ru.raketo4ka.ryadom.net.Link;
import ru.raketo4ka.ryadom.net.MicLink;
import ru.raketo4ka.ryadom.net.Net;
import ru.raketo4ka.ryadom.net.Pc;
import ru.raketo4ka.ryadom.net.RouteLabel;
import ru.raketo4ka.ryadom.net.Session;
import ru.raketo4ka.ryadom.net.Url;
import ru.raketo4ka.ryadom.net.VideoLink;
import ru.raketo4ka.ryadom.net.Ws;
import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * Просмотр: картинка компьютера на весь экран, свой курсор, жесты, панель,
 * клавиатура, звук и микрофон. Каналы (картинка, ввод, звук, микрофон) живут
 * в Session и переподключаются сами каждые 2 с; поверх картинки при разрыве — плашка.
 */
public final class ViewActivity extends Activity implements Stage.Host, Session.Listener {
    static final String X_NAME = "name", X_URLS = "urls", X_TOKEN = "token", X_LAN = "lan", X_HOME = "home", X_RELAY = "relay";
    static final int RESULT_AUTH = RESULT_FIRST_USER + 1;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Store store;
    // relay — адрес своего сервера с отпечатком ключа ПК: по нему главное окно находит запись,
    // когда пропуск не приняли (onAuthFailed), — у записи только с ним lan и home пусты.
    private String pcName, token, lan, home, relay;
    static final String X_TRAINING = "training";
    private boolean training;
    private final List<Url> urls = new ArrayList<>();

    @SuppressWarnings("deprecation")
    private void getRealSize(android.util.DisplayMetrics rm) { getWindowManager().getDefaultDisplay().getRealMetrics(rm); }

    /** Открытый сейчас просмотр — чтобы приёмник «кабель есть» мог перевести его на кабель. */
    private static volatile java.lang.ref.WeakReference<ViewActivity> live;

    /** Пришло «кабель есть» (CableReceiver): если смотрим этот компьютер не по кабелю — переходим. */
    static void cableNotice() {
        java.lang.ref.WeakReference<ViewActivity> w = live;
        ViewActivity a = w == null ? null : w.get();
        if (a != null) a.ui.post(a::toCable);
    }

    private void toCable() {
        if (training || isFinishing() || store == null) return;
        Url cab = CableReceiver.cableFor(this, store, lan);
        if (cab == null) return;
        Session cur = session;
        if (!urls.isEmpty() && urls.get(0).equals(cab) && cur != null && cur.url().equals(cab)) return;
        // Кабель в этом сеансе уже отказал (401) и мы ушли на другой адрес (П-10): «ещё тут»
        // приходит раз в ~8 с — не тащить просмотр обратно на отказ каждый раз.
        if (cur != null && cur.cableRefused()) return;
        // Сначала метка кабеля (docs/poisk.md): на 127.0.0.1 мог оказаться не компьютер.
        // Не подтвердилась — просмотр остаётся на прежнем адресе, а не рвётся впустую.
        final Store st = store;
        new Thread(() -> {
            if (!CableReceiver.verified(this, st, cab)) return;
            ui.post(() -> {
                if (isFinishing()) return;
                Zhurnal.w("КАБЕЛЬ: перевожу просмотр на кабель " + cab);
                while (urls.remove(cab)) { /* убрать прежние копии */ }
                urls.add(0, cab);
                if (session != null) { disconnect(); connect(); }
                tip("Телефон на кабеле — картинка пошла по нему");
            });
        }, "ryadom-kabel").start();
    }

    private Handoff network;
    private volatile Session session;
    private volatile InputLink input;
    private volatile VideoLink video;
    private volatile int cursorMode = Cursor.PHONE;
    private volatile AudioLink audio;
    private volatile AudioOut aout;
    private VideoDec dec;
    private final Cursor idleCursor = new Cursor();
    private boolean started, surfaceReady;
    private boolean surfaceVideo;
    private int streamFps, surfaceFps, rateRevision;
    private long rateKeys, nextRatePoll;

    private FrameLayout root;
    private Stage stage;
    private TextView plaque, stats, tipView;
    private String route = "";
    private View veil, fab;
    private LinearLayout more, updCard;
    private QuickStrip panel;
    private boolean quickOpen;
    private int safeL,safeT,safeR;
    private final java.util.Map<String,LinearLayout> pages=new java.util.LinkedHashMap<>();
    private String currentPage="";
    private TextView pageTitle,soundSetting;
    private View pageBack;
    // Прокрутка листа «Ещё»: при каждом открытии — к началу (openMore).
    private ScrollView moreScroll;
    // Клавиши над клавиатурой (placeMods): modBar выезжает над ней, внутри — два ряда
    // в портрете (modTop, modBottom) или один прокручиваемый в ландшафте (modScroll, modRow).
    private LinearLayout modBar, modTop, modBottom, modRow;
    private HorizontalScrollView modScroll;
    private final List<View> modKeys = new ArrayList<>();
    private int modPort = -1;
    private boolean modQuick;
    private LinearLayout modSound, modRight;
    private TextView moreFit, moreStats;
    private View hint;
    private View fabIcon;
    private IntConsumer modeSeg, cursorSeg, micPlaceSeg, micModeSeg;

    private boolean rightArmed;
    private KeyCatcher keys;
    private final TextView[] modBtns = new TextView[4];
    private final boolean[] mods = new boolean[4];      // c a s w
    private static final String MOD_CH = "casw";

    private boolean direct, soundOn, statsOn, kbWanted, everUp, updChecked;
    // Обновление: отметка в «Ещё», скачанная версия, идёт ли проверка/скачивание/установка.
    private LinearLayout updBox;
    private TextView updText, updGo, updAuto, updCardText;
    private String updCardIdle = "", readyName = "";
    private long readyCode;
    private boolean updBusy, installing;
    private int kbHeight;
    // Нижняя системная полоса и высота панели — над ними круглые кнопки (layoutFabs).
    private int barBottom;
    private OnBackInvokedCallback backCb;

    // Микрофон на компьютер (docs/mikrofon.md). Канал /wsm открываем при первом
    // включении и держим до конца просмотра: тем, кто микрофоном не пользуется,
    // лишнее соединение ни к чему, а включать повторно без рукопожатия быстрее.
    static final int REQ_MIC = 7;
    private volatile MicLink mic;
    private MicIn micIn;
    private boolean micOn, micMenu, micLock, micHold, micEcho;
    // Т-19: микрофон включён, но система отдаёт тишину (звонок, другое приложение пишет).
    private boolean micBusy;
    private View micFab, micFabIcon;
    private TextView micRow, micLockRow, micEchoRow;

    // Качество трансляции (QSet, docs/kachestvo.md): уровни и «Расширенные», два набора —
    // «Дома» (внутри домашней сети компьютера; по умолчанию «Без ограничений») и «В дороге»
    // («Обычно»). Прежний выбор уровня (ключ quality) становится набором «В дороге».
    static final String Q_KEY = "quality";
    private volatile QSet qHome, qRoad;
    private volatile boolean atHome, homeKnown;
    private volatile int maxFps = 60;
    private volatile boolean qPick;
    private boolean qAdvOpen;
    private final TextView[] qBtns = new TextView[4];
    private TextView qNote, qWhere, qAdvRow, qNow, qAdaptRow, qAdvHint;
    private LinearLayout qAdv;
    private TextView[] qResSeg, qCodecSeg, qSoundSeg, qSmoothSeg;
    private SeekBar qFpsBar, qKbpsBar, qCqBar;
    private final Object qLock = new Object();
    private boolean qBusy, qDirty;
    private volatile int[] geom = new int[6];

    // Геймпад, подключённый к телефону (Gamepad): его состояние уходит на компьютер
    // по каналу ввода, а компьютер решает, кем он там будет — Xbox для игр или мышью.
    private final Gamepad pad = new Gamepad();
    private byte[] padLast = Gamepad.NEUTRAL;
    // Был ли в этом просмотре ввод с геймпада: до него пункта в «Ещё» и строки статистики нет,
    // а «всё отпущено» не шлём — незачем будить на компьютере геймпад, которого нет.
    private boolean padSeen;
    // Круглые кнопки спрятаны, потому что играют геймпадом; касание экрана вернёт их.
    private boolean padHid;
    /** Режим с компьютера (сообщение B2): 0 — мышь, 1 — игра, −1 — ещё не знаем. */
    private int padMode = -1;
    private LinearLayout padRow;
    private InputManager.InputDeviceListener padDevices;

    // Сенсорный геймпад (TouchPad): кнопки на стекле поверх картинки — играть одним
    // телефоном, без геймпада в руке. Включается в «Ещё» и помнится между запусками.
    // Пока он на экране и окно впереди, компьютер держит режим игры (B4), а касания
    // картинки в мышь не идут. Руль — наклоном телефона (Tilt) или стиком на стекле.
    static final float[] TP_LOCKS = { 20f, 30f, 40f, 50f };
    // Ход ползунка руля (dp): «Короткий», «Средний», «Длинный».
    static final float[] TP_TRAVELS = { 60f, 90f, 130f };
    private TouchPad touch;
    private Tilt tilt;
    private boolean touchOn, touchSeen, resumed;
    // Слой на экране и окно не свёрнуто: тогда B4 1, наклон и вибрация самим телефоном.
    // Читает и поток канала ввода (вибрация), поэтому volatile.
    private volatile boolean touchLive;
    /**
     * Руль: 0 — наклон, 1 — ползунок, 2 — кнопки (TouchPad.TILT/SLIDE/BUTTONS). Прежний
     * выбор «Стик» хранился единицей — он и становится ползунком, переносить нечего.
     * Полный поворот при наклоне — TP_LOCKS[tpLock], ход ползунка — TP_TRAVELS[tpTravel];
     * педали: 0 — «Плавно», 1 — «До упора».
     */
    private int tpSteer, tpLock, tpTravel, tpPedal;
    private TextView touchRow;

    // ---------- жизнь окна ----------

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ZhurnalApp.init(this, "просмотр");
        Net.verifier = HttpsURLConnection.getDefaultHostnameVerifier();
        Intent i = getIntent();
        pcName = nz(i.getStringExtra(X_NAME));
        token = nz(i.getStringExtra(X_TOKEN));
        lan = nz(i.getStringExtra(X_LAN));
        home = nz(i.getStringExtra(X_HOME));
        relay = nz(i.getStringExtra(X_RELAY));
        training = i.getBooleanExtra(X_TRAINING, false);
        String[] us = training ? Pc.trainingAddresses(relay) : i.getStringArrayExtra(X_URLS);
        if (us != null) for (String s : us) {
            try { urls.add(Url.parse(s)); } catch (IOException ignored) { }
        }
        if (urls.isEmpty()) {
            Zhurnal.w("просмотр: ни одного годного адреса — закрываю");
            finish();
            return;
        }
        Zhurnal.w("просмотр: «" + pcName + "», адресов " + urls.size());

        store = new Store(this);
        // Соединения по кабелю (127.0.0.1) — только после метки компьютера (CableReceiver).
        CableReceiver.guard(this);
        WifiNet.start(this);
        live = new java.lang.ref.WeakReference<>(this);
        // Размер экрана — компьютеру, для «Отдельного экрана» (виртуальный монитор его формы).
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Rect wb = getWindowManager().getMaximumWindowMetrics().getBounds();
            VideoLink.screenW = wb.width();
            VideoLink.screenH = wb.height();
        } else {
            android.util.DisplayMetrics rm = new android.util.DisplayMetrics();
            getRealSize(rm);
            VideoLink.screenW = rm.widthPixels;
            VideoLink.screenH = rm.heightPixels;
        }
        direct = store.bool("direct", false);
        soundOn = store.bool("snd", false);
        micMenu = store.bool("micmenu", false);
        micLock = store.bool("miclock", false);
        micHold = store.bool("michold", false);
        micEcho = store.bool("micecho", true);
        diagOn = store.bool(Diag.KEY, true);
        diag = new Diag(this);
        qHome = QSet.load(store.str("q_home"), QSet.HOME_DEFAULT);
        qRoad = QSet.load(store.str("q_road"), (int) Math.max(0, Math.min(2, store.lnum(Q_KEY, QSet.ROAD_DEFAULT))));
        applyLocal(active());
        touchOn = store.bool("touchpad", false);
        tpSteer = (int) Math.max(0, Math.min(2, store.lnum("tp_steer", 0)));
        // Было 25/35/45°, стало 20/30/40/50°: прежний номер попадает в ближайшее (25→20, 35→30, 45→40).
        tpLock = (int) Math.max(0, Math.min(TP_LOCKS.length - 1, store.lnum("tp_lock", 1)));
        tpTravel = (int) Math.max(0, Math.min(TP_TRAVELS.length - 1, store.lnum("tp_travel", 1)));
        tpPedal = (int) Math.max(0, Math.min(1, store.lnum("tp_pedal", 0)));
        // Сенсорный геймпад рассчитан на телефон боком — сразу в ландшафт, до первой отрисовки.
        if (touchOn) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // До Android 11 высоту клавиатуры узнаём только по видимой части окна, а при
        // adjustNothing система её не уменьшает — строка Ctrl/Alt/стрелок оставалась бы под
        // клавиатурой. adjustPan её уменьшает, а сдвигать окно не будет: наш приёмник
        // клавиатуры стоит в левом верхнем углу и всегда виден. С 11-й высоту даёт WindowInsets.
        if (Build.VERSION.SDK_INT < 30) {
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        }
        build();
        immersive();
        dec = new VideoDec(new VideoDec.Listener() {
            @Override public void onNeedKey(int wait) {
                requestKey(wait);
            }

            @Override public void onTrouble(int w, int h, boolean supported, int fails) {
                ui.post(() -> decTrouble(w, h, supported, fails));
            }
        });
        stage.sv.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) {
                surfaceReady = true;
                dec.setSurface(h.getSurface());
                VideoLink v = video;
                if (v != null) v.reconnect();      // нужен свежий ключевой кадр для нового декодера
                else startVideo();
            }

            @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {
                refreshSurfaceRate();
            }

            @Override public void surfaceDestroyed(SurfaceHolder h) {
                surfaceReady = false;
                surfaceVideo = false;
                surfaceFps = 0;
                dec.setSurface(null);
            }
        });
        if (Build.VERSION.SDK_INT >= 33) {
            backCb = this::onBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCb);
        }
    }

    private static String nz(String s) { return s == null ? "" : s; }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        ui.removeCallbacks(endFileSession);
        network = new Handoff();
        screens = getSystemService(android.hardware.display.DisplayManager.class);
        if (screens != null) screens.registerDisplayListener(screenRates, ui);
        if(session==null)connect();
        else {
            if(surfaceReady)startVideo();
            if(soundOn)startSound();
        }
        ui.post(statTick);
        ui.removeCallbacks(lanProbe);
        if (!training) ui.postDelayed(lanProbe, 5000);
        listenPads(true);
    }

    // Wi-Fi в режиме малой задержки, пока открыт показ (как в Moonlight):
    // телефон не уводит радио в экономию между пакетами.
    private android.net.wifi.WifiManager.WifiLock wifiLock;

    private void wifiLow(boolean on) {
        try {
            if (on) {
                if (wifiLock == null) {
                    android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                    int mode = Build.VERSION.SDK_INT >= 29 ? android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                            : android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifiLock = wm.createWifiLock(mode, "ryadom:view");
                    wifiLock.setReferenceCounted(false);
                }
                wifiLock.acquire();
            } else if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (RuntimeException ignored) { }
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        refreshSurfaceRate();
        refreshInputRate();
        wifiLow(true);
        VideoLink vl = video;
        if (vl != null) vl.hold(false);
        touchSync();
        Updater.onNote = updNote;
        // Вернулись из окна установщика (отменил или не встало) — снять «Ставлю…».
        if (installing || !store.str(Updater.ERR).isEmpty()) updNote.run();
        // Т-21: подтверждение установки просили, пока приложение было в фоне, — окно сейчас.
        if (Updater.askNow(this)) installing = true;
    }

    @Override protected void onPause() {
        super.onPause();
        // Свернули или погас экран — микрофон выключаем сразу и без уведомления:
        // слушать комнату, когда человек ушёл из приложения, нельзя (docs/mikrofon.md).
        if (micOn) micOff();
        // Сенсорный геймпад: «убран» (B4 0), руль-наклон стоп, вибрация стоп.
        resumed = false;
        refreshSurfaceRate();
        wifiLow(false);
        // Не на экране — кадры могут законно не идти: сторож картинки (П-9) молчит.
        VideoLink vl = video;
        if (vl != null) vl.hold(true);
        touchSync();
        // Свернули с зажатой кнопкой — отпустить её на компьютере: отпускание уйдёт уже не нам.
        padRelease();
        inputRelease();
        if (Updater.onNote == updNote) Updater.onNote = null;
    }

    @Override protected void onStop() {
        super.onStop();
        started = false;
        surfaceVideo = false;
        if (screens != null) screens.unregisterDisplayListener(screenRates);
        screens = null;
        ui.removeCallbacks(statTick);
        ui.removeCallbacks(lanProbe);
        listenPads(false);
        if (kbWanted) hideKb();
        // Выбор файла временно закрывает окно. Не воспроизводим звук,
        // не получаем видео в фоне, ненадолго сохраняем авторизованный сеанс.
        Session current=session;
        if(fileSheet!=null&&fileSheet.selecting()&&!isFinishing()&&current!=null){
            stopSound();
            VideoLink old=video;video=null;
            if(old!=null) current.remove(old);
            ui.removeCallbacks(endFileSession);
            ui.postDelayed(endFileSession,30000);
        }else disconnect();
    }

    private final Runnable endFileSession=()->{if(!started&&session!=null)disconnect();};
    private ExchangeSheet fileSheet;
    private android.widget.TextView fileChip;
    private void openFiles(){
        closePanels();
        if(fileSheet!=null&&fileSheet.reopen())return;
        List<Url> routes=new ArrayList<>(urls);
        Session current=session;
        if(current!=null&&!current.waitingLan()){
            Url first=current.url();routes.remove(first);routes.add(0,first);
        }
        fileSheet=new ExchangeSheet(this,routes,token,pcName);
    }
    void fileStatus(String text){
        if(root==null||isFinishing()||isDestroyed())return;
        if(text==null){
            if(fileChip!=null)fileChip.setVisibility(View.GONE);
            return;
        }
        if(fileChip==null){
            fileChip=Ui.text(this,"",14,0xffffffff,true);
            int u=Ui.dp(this,8);
            fileChip.setPadding(2*u,u,2*u,u);
            fileChip.setBackground(Ui.round(0xee18558b,u*3));
            fileChip.setMaxLines(2);
            fileChip.setEllipsize(android.text.TextUtils.TruncateAt.END);
            fileChip.setOnClickListener(v->openFiles());
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-2,-2,android.view.Gravity.TOP|android.view.Gravity.CENTER_HORIZONTAL);
            lp.topMargin=5*u;lp.leftMargin=lp.rightMargin=3*u;
            root.addView(fileChip,lp);
        }
        fileChip.setText(text);fileChip.setVisibility(View.VISIBLE);fileChip.bringToFront();
    }
    @Override protected void onActivityResult(int request,int result,android.content.Intent data) {
        super.onActivityResult(request,result,data);
        if(fileSheet!=null)fileSheet.result(request,result,data);
    }

    @Override protected void onDestroy() {
        ui.removeCallbacks(endFileSession);
        if(session!=null)disconnect();
        if(fileSheet!=null)fileSheet.close();
        super.onDestroy();
        java.lang.ref.WeakReference<ViewActivity> w = live;
        if (w != null && w.get() == this) live = null;
        if (dec != null) dec.release();
        if (backCb != null && Build.VERSION.SDK_INT >= 33) getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCb);
    }

    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has) immersive();
        else {
            padRelease();       // окно разрешения, диалог, шторка — события геймпада идут не нам
            inputRelease();
        }
    }

    private void immersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            edgeToEdge();
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else legacyImmersive();
    }

    /** На Android 15 окно и так под полосами (targetSdk 35); на 11–14 просим это явно. */
    @SuppressWarnings("deprecation")
    private void edgeToEdge() {
        if (Build.VERSION.SDK_INT < 35) getWindow().setDecorFitsSystemWindows(false);
    }

    @SuppressWarnings("deprecation")
    private void legacyImmersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    // ---------- связь ----------

    private android.hardware.display.DisplayManager screens;
    private final android.hardware.display.DisplayManager.DisplayListener screenRates =
            new android.hardware.display.DisplayManager.DisplayListener() {
        @Override public void onDisplayChanged(int id) { refreshInputRate(); }
        @Override public void onDisplayAdded(int id) { refreshInputRate(); }
        @Override public void onDisplayRemoved(int id) { refreshInputRate(); }
    };

    private void refreshInputRate() {
        InputLink in = input;
        if (in == null || stage == null) return;
        // В первом onStart окно ещё может быть не прикреплено. До прикрепления
        // оставляем обычный интервал, затем берём экран именно этого окна.
        android.view.Display display = stage.getDisplay();
        in.setDisplayRate(display != null && display.isValid() ? display.getRefreshRate() : 0);
    }

    private void connect() {
        if (session != null) return;
        resetProfile();
        Session s = new Session(urls, token, true);
        s.setListener(new Session.Listener() {
            @Override public void onLinkState(boolean up) { if (s == session) ViewActivity.this.onLinkState(up); }
            @Override public void onAuthFailed() { if (s == session) ViewActivity.this.onAuthFailed(); }
        });
        InputLink in = new InputLink(s);
        in.diagnostics = diagOn;
        in.setListener(() -> stage.cursorLayer.postInvalidateOnAnimation());
        in.setPadListener(new InputLink.PadListener() {
            @Override public void onRumble(int large, int small) {
                pad.rumble(large, small);
                // Геймпада в руке нет, играют на стекле — трясём сам телефон, мягко.
                if (touchLive && pad.deviceId() < 0) touch.rumble(large, small);
                else touch.rumble(0, 0);
            }

            @Override public void onPadMode(int mode, boolean auto) { ui.post(() -> padModeChanged(mode, auto)); }
        });
        s.add(in);
        session = s;
        input = in;
        refreshInputRate();
        // Что прежний канал ввода не успел отпустить (связи не было) — отпустит этот (П-2).
        synchronized (owedInput) {
            in.owe(owedInput);
            owedInput.clear();
        }
        s.start();
        updateRoute();
        // Выбор качества — сразу, пока открывается картинка: так компьютер чаще
        // успевает взять его до запуска кодера и не перезапускает его ради нас.
        beginProfile(s);
        if (surfaceReady) startVideo();
        if (soundOn) startSound();
        if (everUp) scheduleReconnectNotice();
        else showPlaque("Подключаюсь к «" + pcName + "»…", false);
        connectAt = System.currentTimeMillis();
        downAt = connectAt;
        // Новый сеанс — новый отказ кабеля: строку записи проверки пишем заново (замечание волны 2).
        dCable = false;
        StringBuilder ub = new StringBuilder();
        for (Url u : urls) ub.append(ub.length() > 0 ? ", " : "").append(u);
        Zhurnal.w("просмотр: сеанс начат — " + ub + (soundOn ? ", звук вкл" : ""));
    }

    private long connectAt;
    // С какого момента связи нет (System.currentTimeMillis): от него — строка причины под плашкой; 0 — связь есть.
    private long downAt;

    // Отпускания, которые закрытый канал ввода отправить не смог: ждут следующего.
    private final java.util.Set<String> owedInput = new java.util.HashSet<>();

    private void handOver(InputLink from, java.util.Set<String> left) {
        if (left.isEmpty()) return;
        synchronized (owedInput) {
            InputLink cur = input;
            if (cur != null && cur != from) cur.owe(left);
            else owedInput.addAll(left);
        }
    }

    /** Свернули или окно потеряло фокус — отпустить на компьютере зажатые мышь и клавиши (П-2). */
    private void inputRelease() {
        InputLink in = input;
        if (in != null) in.releaseAll();
    }

    private void disconnect() {
        resetProfile();
        upSince = 0;
        Session s = session;
        session = null;
        video = null;
        synchronized (keyLock) { cancelKeyLocked(); }
        stopSound();
        stopMic();
        InputLink in = input;
        input = null;
        pad.rumble(0, 0);
        pad.reset();
        touch.rumble(0, 0);
        padLast = Gamepad.NEUTRAL;
        if (s == null) return;
        Zhurnal.w("просмотр: сеанс закрыт");
        if (in != null) {
            // Сначала «сенсорный убран» и «всё отпущено» (геймпад, мышь, клавиши), потом разрыв:
            // иначе на компьютере осталась бы зажатая кнопка (П-2). Раньше отпускание мыши
            // ложилось в очередь, а отправителя тут же останавливали. Слать в сеть из главного
            // потока Android не даёт — отдельным потоком.
            final boolean padOff = padSeen || touchSeen;
            new Thread(() -> {
                if (padOff) {
                    in.padGameOffNow();
                    in.padNow(Gamepad.NEUTRAL);
                }
                handOver(in, in.releaseAllNow());
                s.stop();
            }, "ryadom-pad-off").start();
        } else s.stop();
    }

    // Только подсказка для активного видео. До 60 к/с оставляем обычный режим
    // Android. В API 30 двухаргументный вызов допускает только бесшовный переход.
    private void refreshSurfaceRate() {
        if (Build.VERSION.SDK_INT < 30 || !surfaceReady) return;
        int fps = resumed && surfaceVideo && streamFps > 60 && streamFps <= 240 ? streamFps : 0;
        if (fps == surfaceFps) return;
        try {
            Surface surface = stage.sv.getHolder().getSurface();
            if (surface == null || !surface.isValid()) return;
            if (Build.VERSION.SDK_INT >= 31) {
                surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
            } else {
                surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
            }
            surfaceFps = fps;
        } catch (RuntimeException | LinkageError ignored) {
            // Отказ прошивки или уже закрытая поверхность не должны прерывать видео.
        }
    }

    private void startVideo() {
        Session s = session;
        if (s == null || video != null || !surfaceReady) return;
        VideoLink v = new VideoLink(s, new VideoLink.Sink() {
            @Override public int cursorMode() { return ViewActivity.this.cursorMode; }
            @Override public void onSeparateCursor(boolean separate) {
                if (s == session) stage.setSeparateCursor(separate);
            }
            private boolean showingTiles;
            // dec.feed завершает копирование в MediaCodec до возврата.
            @Override public boolean borrowFrames() { return true; }
            @Override public void onFrame(Frame f) {
                if (s != session) return;
                if (showingTiles) { geom = new int[6]; showingTiles = false; }
                int[] g = geom;
                if (g[0] != f.vx || g[1] != f.vy || g[2] != f.vw || g[3] != f.vh || g[4] != f.sw || g[5] != f.sh) {
                    final int[] n = { f.vx, f.vy, f.vw, f.vh, f.sw, f.sh };
                    geom = n;
                    ui.post(() -> {
                        if (s != session || video == null) return;
                        stage.setGeometry(n[0], n[1], n[2], n[3], n[4], n[5]);
                        if (!surfaceVideo && surfaceReady) {
                            surfaceVideo = true;
                            refreshSurfaceRate();
                        }
                        if (n[3] != g[3]) qRecheck();
                    });
                }
                dec.feed(f);
            }

            @Override public void onTiles(Frame.Tiles t) {
                if (s != session) return;
                stage.paintTiles(t, !showingTiles);
                if (!showingTiles) ui.post(() -> {
                    if (s != session) return;
                    surfaceVideo = false;
                    refreshSurfaceRate();
                });
                showingTiles = true;
            }

            @Override public void onVideoOpen() {
                if (s != session) return;
                dec.resetTiming();
                showingTiles = false;
                geom = new int[6];
            }

            @Override public boolean wantAv1() { return VideoDec.av1Usable() && active().codec != 2; }
        });
        v.hold(!resumed);
        v.measure(statsOn);
        video = v;
        s.add(v);
    }

    @Override public void onLinkState(boolean up) {
        Session origin = session;
        ui.post(() -> {
            if (origin == null || origin != session) return;
            updateRoute();
            if (up) downAt = 0;
            else if (downAt == 0) downAt = System.currentTimeMillis();
            if (up) {
                everUp = true;
                if (!training) store.connected(token);
                ui.removeCallbacks(lostLater);
                // Связь есть, а декодер картинку не собирает — об этом и говорим (Т-4).
                if (decMsg != null) showPlaque(decMsg, true);
                else hidePlaque();
                stage.resendView();
                // Канал ввода переоткрылся, пока держали стик или кнопку, — компьютер их не знает.
                if ((padSeen || touchSeen) && !Arrays.equals(padLast, Gamepad.NEUTRAL)) {
                    InputLink in = input;
                    if (in != null) in.pad(padLast);
                }
                beginProfile(session);
                // Жесты показываем один раз — при первой картинке, а не поверх «Подключаюсь».
                if (!store.bool("gestures", false)) showGestures();
                upSince = Net.now();
            } else if (started) {
                upSince = 0;
                resetProfile();
                scheduleReconnectNotice();
            }
        });
    }

    // Новый ключевой кадр запрашивает поток декодера, отложенный запрос выполняет UI.
    private final Object keyLock = new Object();
    private Runnable pendingKey;

    private void cancelKeyLocked() {
        if (pendingKey != null) ui.removeCallbacks(pendingKey);
        pendingKey = null;
    }

    private void requestKey(int wait) {
        Session s = session;
        VideoLink v = video;
        if (s == null || v == null) return;
        Ws w = v.ws();
        if (w == null) return;
        synchronized (keyLock) {
            if (s != session || v != video || w != v.ws()) return;
            cancelKeyLocked();
            if (wait > 0) {
                pendingKey = new Runnable() {
                    @Override public void run() {
                        synchronized (keyLock) {
                            if (pendingKey != this) return;
                            pendingKey = null;
                        }
                        // Пока ждали повтор, декодер мог уже показать 30 кадров.
                        // Срочные запросы без паузы по-прежнему выполняются сразу.
                        if (s == session && v == video && w == v.ws() && dec.needsRetry()) v.reconnect(w);
                    }
                };
                ui.postDelayed(pendingKey, wait);
                return;
            }
        }
        v.reconnect(w);
    }

    // Плашка «декодер не собирается» (Т-4); null — всё в порядке. Только из потока окна.
    private String decMsg;

    /**
     * Декодер не собирает картинку fails раз подряд (Т-4). Не тянет размер по своим же
     * словам — сразу просим у компьютера меньше; тянет, но не собирается — с третьего раза
     * (бывает, что памяти мало). После четырёх неудач — плашка. fails == 0 — снова показывает.
     */
    private void decTrouble(int w, int h, boolean supported, int fails) {
        if (isFinishing()) return;
        if (fails == 0) {
            if (decMsg == null) return;
            Zhurnal.w("декодер: снова показывает картинку");
            decMsg = null;
            Session s = session;
            if (s != null && s.isUp()) hidePlaque();
            return;
        }
        Zhurnal.often("декодер " + w + "x" + h + " " + supported, "декодер (Т-4): не собирает картинку " + w + "×" + h
                + ", неудач подряд " + fails + ", такой размер " + (supported ? "по его словам тянет" : "не тянет")
                + ", " + dec.codecName);
        if (h > 0 && (!supported || fails >= 3)) {
            int want = VideoDec.fitHeight(w, h), cap = VideoDec.cap();
            if (want > 0 && (cap == 0 || want < cap)) {
                Zhurnal.w("декодер (Т-4): прошу у компьютера не выше " + want + "p");
                VideoDec.capH = want;
                VideoDec.capHard = true;
                pushQuality();
            }
        }
        if (fails >= 4) {
            decMsg = "Телефон не может показать картинку"
                    + (w > 0 && h > 0 ? " " + w + "×" + h : "")
                    + ": видео не запускается. Пробую снова, с меньшим разрешением… Не пройдёт — "
                    + "выбери в «Качестве» разрешение 720p";
            Session s = session;
            if (s != null && s.isUp()) showPlaque(decMsg, true);
        }
    }

    // При коротком переоткрытии канала не мигаем поверх картинки.
    private void scheduleReconnectNotice() {
        ui.removeCallbacks(lostLater);
        ui.postDelayed(lostLater, 900);
    }

    private final Runnable lostLater = () -> {
        Session s = session;
        if (started && everUp && s != null && !s.isUp()) showPlaque("Переподключение…", true);
    };

    /**
     * Связи нет дольше 3 с — под плашкой мелкой строкой причина простыми словами (Т-6):
     * «Связь потеряна, подключаюсь…» без объяснения висело долго, и не понять, ждать ли.
     * Зовётся раз в секунду (statTick); строку меняем, только когда сменилась причина.
     */
    private void plaqueWhy(long now) {
        Session s = session;
        if (s == null || s.isUp() || downAt == 0 || now - downAt < 3000 || decMsg != null
                || plaque.getVisibility() != View.VISIBLE) return;
        String err = s.why();
        if (!s.waitingLan() && err.isEmpty()) return;
        String w = s.waitingLan() ? "Жду домашний Wi-Fi. Для мобильной сети нужен постоянный адрес или VPS."
                : "Причина: " + Link.plain(err);
        if (w.equals(plaqueWhyText)) return;
        plaqueWhyText = w;
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder(plaqueMain).append('\n');
        int from = b.length();
        b.append(w);
        int to = b.length();
        b.setSpan(new android.text.style.RelativeSizeSpan(0.8f), from, to, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new android.text.style.ForegroundColorSpan(Ui.TEXT2), from, to, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new android.text.style.TypefaceSpan("sans-serif"), from, to, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        plaque.setText(b);
    }

    @Override public void onAuthFailed() {
        ui.post(() -> {
            if (isFinishing()) return;
            Intent d = new Intent();
            d.putExtra(X_NAME, pcName);
            d.putExtra(X_LAN, lan);
            d.putExtra(X_HOME, home);
            d.putExtra(X_RELAY, relay);
            setResult(RESULT_AUTH, d);
            finish();
        });
    }

    // ---------- Stage.Host ----------

    @Override public void cmd(String c) {
        InputLink in = input;
        if (in != null) in.cmd(c);
    }

    @Override public Cursor cursor() {
        InputLink in = input;
        return in != null ? in.cursor : idleCursor;
    }

    @Override public boolean direct() { return direct; }

    @Override public String takeMods() {
        StringBuilder b = new StringBuilder();
        for (int k = 0; k < 4; k++) if (mods[k]) b.append(MOD_CH.charAt(k));
        if (b.length() > 0) modsOff();
        return b.toString();
    }

    @Override public void toggleKeyboard() {
        if (kbWanted) hideKb();
        else showKb();
    }

    @Override public boolean takeRight() {
        if (!rightArmed) return false;
        setRightArmed(false);
        return true;
    }

    @Override public void onZoomChanged() {
        if (moreFit == null) return;
        boolean z = stage.zoomed();
        // «Весь экран» на ноутбуке — полноэкранное окно; здесь же картинка растягивается
        // по экрану телефона, поэтому и слово другое.
        moreFit.setText(z ? "Вписать целиком" : "Заполнить экран");
        moreFit.setCompoundDrawablesRelative(Ui.icon(this, z ? R.drawable.ic_minimize : R.drawable.ic_maximize,
                Ui.TEXT, Ui.dp(this, 24)), null, null, null);
    }

    // ---------- вид ----------

    private void build() {
        root = new FrameLayout(this) {
            @Override protected void onMeasure(int width, int height) {
                int w=MeasureSpec.getSize(width), h=MeasureSpec.getSize(height);
                // Перестроить ряды до измерения дочерних видов, иначе при повороте на
                // один кадр остаются старые размеры и нижний ряд уходит за экран.
                if (w!=getWidth() || h!=getHeight()) fitPanel(w,h);
                super.onMeasure(width,height);
            }
        };
        root.setBackgroundColor(0xFF000000);
        stage = new Stage(this, this);
        stage.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { refreshInputRate(); }
            @Override public void onViewDetachedFromWindow(View v) {
                if (input != null) input.setDisplayRate(0);
            }
        });
        root.addView(stage, new FrameLayout.LayoutParams(-1, -1));
        root.addView(stage.cursorLayer, new FrameLayout.LayoutParams(-1, -1));
        buildTouch();

        keys = new KeyCatcher(this, new KeyCatcher.Sink() {
            @Override public void text(String s) { typeText(s); }

            @Override public void vk(int v) { key(v); }
        });
        keys.setAlpha(0f);
        root.addView(keys, new FrameLayout.LayoutParams(1, 1));

        stats = Ui.text(this, "", 12, Ui.TEXT, false);
        stats.setTypeface(android.graphics.Typeface.MONOSPACE);
        int sp = Ui.dp(this, 10);
        stats.setPadding(sp, Ui.dp(this, 8), sp, Ui.dp(this, 8));
        stats.setBackground(Ui.round(0xB3000000, Ui.dp(this, 12)));
        stats.setVisibility(View.GONE);
        int inset = Ui.dp(this, 8);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        slp.leftMargin = slp.topMargin = inset;
        root.addView(stats, slp);

        plaque = Ui.text(this, "", 15, Ui.TEXT, true);
        plaque.setGravity(Gravity.CENTER);
        plaque.setPadding(Ui.dp(this, 18), Ui.dp(this, 12), Ui.dp(this, 18), Ui.dp(this, 12));
        plaque.setBackground(Ui.round(0xE617191D, Ui.dp(this, 24)));
        plaque.setVisibility(View.GONE);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        plp.topMargin = Ui.dp(this, 24);
        root.addView(plaque, plp);
        placePlaque();

        tipView = Ui.text(this, "", 14, Ui.TEXT, false);
        tipView.setGravity(Gravity.CENTER);
        tipView.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        tipView.setBackground(Ui.round(0xE617191D, Ui.dp(this, 20)));
        tipView.setVisibility(View.GONE);
        // Плашки — поверх круглых кнопок (у тех 4dp): в правом нижнем углу кнопка микрофона
        // иначе закрывала бы конец длинной подсказки. Нажатия плашка не забирает.
        tipView.setElevation(Ui.dp(this, 16));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        tlp.bottomMargin = Ui.dp(this, 110);
        tlp.leftMargin = tlp.rightMargin = Ui.dp(this, 24);
        root.addView(tipView, tlp);

        // Подсказка про жесты: сама уходит через 8 с (строк семь — за 6 с не дочитать), касание по ней — сразу.
        LinearLayout first = MenuUi.line(this);
        hint = first;
        first.setBackground(Ui.round(0xF217191D, Ui.dp(this, 18)));
        first.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8));
        LinearLayout message = MenuUi.column(this);
        message.addView(Ui.text(this, "Три пальца открывают клавиатуру", 15, Ui.TEXT, true));
        MenuUi.gap(message, 4);
        message.addView(Ui.text(this, "Все жесты", 14, Ui.ACCENT_TEXT, true));
        message.setMinimumHeight(Ui.dp(this, 48));
        message.setGravity(Gravity.CENTER_VERTICAL);
        message.setFocusable(true);
        message.setOnClickListener(v -> gestureGuide());
        first.addView(message, new LinearLayout.LayoutParams(0, -2, 1));
        first.addView(MenuUi.iconButton(this, R.drawable.ic_x, "Скрыть подсказку", this::hideGestureHint));
        hint.setVisibility(View.GONE);
        hint.setElevation(Ui.dp(this, 8));
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        hlp.leftMargin = hlp.rightMargin = Ui.dp(this, 24);
        root.addView(hint, hlp);

        buildFab();
        buildMic();
        buildModRow();

        veil = new View(this);
        veil.setBackgroundColor(0x66000000);
        veil.setVisibility(View.GONE);
        veil.setOnClickListener(v -> closePanels());
        root.addView(veil, new FrameLayout.LayoutParams(-1, -1));

        buildPanel();
        buildMore();
        setContentView(root);
        root.post(()->{fitPanel();refreshControls(false);});

        if (Build.VERSION.SDK_INT >= 30) {
            Insets.listen(root, (l, t, r, bt, ime) -> {
                if (slp.leftMargin != inset + l || slp.topMargin != inset + t || slp.rightMargin != r) {
                    slp.setMargins(inset + l, inset + t, r, 0);
                    stats.setLayoutParams(slp);
                }
                if (plp.topMargin != Ui.dp(this, 24) + t) {
                    plp.topMargin = Ui.dp(this, 24) + t;
                    plaque.setLayoutParams(plp);
                }
                boolean changed = l!=safeL || r!=safeR || t!=safeT || bt!=barBottom;
                safeL=l;safeR=r;safeT=t;
                barBottom = bt;
                if(changed){
                    int p=Ui.dp(this,3);
                    modBar.setPadding(p+safeL,p,p+safeR,p);
                    fitPanel();
                    refreshControls(false);
                }
                onKeyboardHeight(ime);
            });
        } else {
            root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
                Rect vis = new Rect();
                root.getWindowVisibleDisplayFrame(vis);
                int full = root.getRootView().getHeight();
                int kb = full - vis.bottom;
                onKeyboardHeight(kb > full * 0.15f ? kb : 0);
            });
        }
    }

    private void buildFab() {
        FrameLayout f = new FrameLayout(this);
        int size = Ui.dp(this, 52);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xCC22252B);
        bg.setStroke(Ui.dp(this, 1), 0x33FFFFFF);
        f.setBackground(bg);
        View ic = new View(this);
        ic.setBackground(Ui.icon(this, touchOn ? R.drawable.ic_dots : R.drawable.ic_menu, Ui.TEXT, Ui.dp(this, 24)));
        f.addView(ic, new FrameLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24), Gravity.CENTER));
        fabIcon = ic;
        f.setContentDescription("Панель");
        f.setOnClickListener(v->{
            Ui.buzz(this);
            if(quickOpen)closePanels();
            else openPanel();
        });
        f.setElevation(Ui.dp(this, 4));
        root.addView(f, new FrameLayout.LayoutParams(size, size));
        fab = f;
        // Обе круглые кнопки (и эту, и микрофон) расставляет layoutFabs — см. spot.
        root.post(() -> layoutFabs(false));
        final float[] st = new float[4];
        final boolean[] drag = new boolean[1];
        f.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    st[0] = e.getRawX();
                    st[1] = e.getRawY();
                    st[2] = v.getX();
                    st[3] = v.getY();
                    drag[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - st[0], dy = e.getRawY() - st[1];
                    if (!drag[0] && Math.hypot(dx, dy) > Ui.dp(this, 8)) drag[0] = true;
                    if (drag[0]) {
                        v.setX(clamp(st[2] + dx, 0, root.getWidth() - v.getWidth()));
                        v.setY(clamp(st[3] + dy, 0, floorY() - v.getHeight()));
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    if (drag[0]) {
                        saveSpot(v,"fab");
                        if(quickOpen)layoutFabs(false);
                    } else v.performClick();
                    return true;
                default:
                    return true;
            }
        });
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) {
                fitPanel();
                refreshControls(false);
            }
        });
    }

    private boolean portrait() { return root.getHeight() > root.getWidth(); }

    /**
     * Место круглой кнопки, пока её не двигали. В портрете — правый нижний угол с отступом
     * 16dp, как FAB в Material, микрофон над ней: там под картинкой пустое поле, а у правого
     * края самой картинки — «свернуть / закрыть» окон Windows. В ландшафте — у правого края
     * на 35 и 55 % высоты. Перетащил — место запоминаем долями экрана, своё для каждой
     * ориентации: точка, удобная в портрете, в ландшафте приходится на картинку.
     */
    private float[] spot(View v, String name) {
        boolean port = portrait();
        String o = port ? "_p" : "_l";
        float fx = store.fnum(name + "x" + o, -1f), fy = store.fnum(name + "y" + o, -1f);
        int m = Ui.dp(this, 16), size = Ui.dp(this, 52);
        float w = root.getWidth() - size, h = root.getHeight() - size;
        if (fx < 0 || fy < 0) {
            if (port) return new float[] { w - m, h - m - barBottom - (v == micFab ? Ui.dp(this, 64) : 0) };
            fx = 1f;
            fy = v == micFab ? 0.55f : 0.35f;
        }
        return new float[] { clamp(fx * w, m, w - m), clamp(fy * h, m, h - m) };
    }

    private void saveSpot(View v, String name) {
        String o = portrait() ? "_p" : "_l";
        store.putNum(name + "x" + o, v.getX() / Math.max(1, root.getWidth() - v.getWidth()));
        store.putNum(name + "y" + o, v.getY() / Math.max(1, root.getHeight() - v.getHeight()));
    }

    /**
     * Верх того, что выехало снизу: клавиатуры с рядом Ctrl/Alt/стрелок или панели, — с
     * зазором 12dp. Ниже круглым кнопкам нельзя: с elevation они лежат поверх клавиш и
     * забирают нажатия. Снизу ничего нет — низ экрана.
     */
    private int controlsInset() {
        int row=0;
        if(modBar!=null && modBar.getVisibility()==View.VISIBLE){
            row=modBar.getHeight();
            if(row==0)row=Ui.dp(this,modPort==1?102:54);
        }
        return Math.max(barBottom,kbHeight)+row;
    }
    private float floorY() {
        return root.getHeight()-controlsInset();
    }

    /**
     * Расставить обе круглые кнопки: каждую на её место (spot), но не ниже floorY — так
     * FAB поднимается над Snackbar в CoordinatorLayout. Сохранённые места не меняются:
     * уехало то, что снизу, — кнопки вернулись. Упёрлись обе в одну точку — та, что стояла
     * выше, встаёт над другой.
     */
    private void layoutFabs(boolean anim) {
        if (fab == null || micFab == null || root.getWidth() == 0) return;
        // Сенсорный геймпад: кнопка меню — в верхнем углу, на место, оставленное раскладкой;
        // у правого края она легла бы на кнопки. Микрофон в это время спрятан (micFabShown).
        if (touchOn && touch.getWidth() > 0 && !quickOpen) {
            moveTo(fab, new float[] { touch.menuX(), touch.menuY() }, anim);
            return;
        }
        float[] a = spot(fab, "fab"), b = spot(micFab, "mic");
        int size = Ui.dp(this, 52), step = Ui.dp(this, 64);
        float top = floorY() - size;
        boolean lifted = a[1] > top || b[1] > top;
        boolean micAbove = b[1] <= a[1];
        a[1] = Math.min(a[1], top);
        b[1] = Math.min(b[1], top);
        if (lifted && fab.getVisibility() == View.VISIBLE && micFab.getVisibility() == View.VISIBLE
                && Math.abs(a[0] - b[0]) < size && Math.abs(a[1] - b[1]) < step) {
            int m = Ui.dp(this, 16);
            float[] up = micAbove ? b : a, low = micAbove ? a : b;
            if (low[1] - step >= m) up[1] = low[1] - step;
            else {
                // В ландшафте над клавиатурой с рядом Ctrl/Alt остаётся около 90dp: столбик
                // из двух кнопок туда не влезает, и верхнюю прижимало к краю прямо на нижнюю.
                // Тогда — в один ряд с зазором 12dp: верхняя встаёт слева от нижней (у края
                // экрана справа места нет), а не помещается слева — справа.
                float gap = size + Ui.dp(this, 12);
                up[1] = low[1];
                up[0] = low[0] - gap >= m ? low[0] - gap : low[0] + gap;
            }
        }
        if(quickOpen && panel.getVisibility()==View.VISIBLE)avoidPanel(a,size);
        moveTo(fab, a, anim);
        if (micFab.getVisibility()==View.VISIBLE && panel!=null && panel.getVisibility()==View.VISIBLE)
            avoidPanel(b, size);
        moveTo(micFab, b, anim);
    }

    // Смещение временное. После перемещения панели вернём микрофон на выбранное место.
    private void avoidPanel(float[] pos,int size) {
        float maxX=root.getWidth()-safeR-size, maxY=floorY()-size;
        float x=clamp(pos[0],safeL,maxX), y=clamp(pos[1],safeT,maxY);
        float gap=Ui.dp(this,8);
        float l=panel.getX()-size-gap, r=panel.getX()+panel.getMeasuredWidth()+gap;
        float t=panel.getY()-size-gap, b=panel.getY()+panel.getMeasuredHeight()+gap;
        if(x<=l || x>=r || y<=t || y>=b)return;
        float best=Float.MAX_VALUE;
        pos[0]=x;pos[1]=y;
        if(l>=safeL){best=x-l;pos[0]=l;}
        if(r<=maxX && r-x<best){best=r-x;pos[0]=r;}
        if(t>=safeT && y-t<best){best=y-t;pos[0]=x;pos[1]=t;}
        if(b<=maxY && b-y<best){pos[0]=x;pos[1]=b;}
    }

    private void moveTo(View v, float[] xy, boolean anim) {
        xy[0]=clamp(xy[0],safeL,root.getWidth()-safeR-Ui.dp(this,52));
        xy[1]=clamp(xy[1],safeT,floorY()-Ui.dp(this,52));
        v.animate().cancel();
        if (anim && v.getVisibility() == View.VISIBLE) {
            v.animate().x(xy[0]).y(xy[1]).setDuration(150).start();
        } else {
            v.setX(xy[0]);
            v.setY(xy[1]);
        }
    }

    private static float clamp(float v, float a, float b) { return Math.max(a, Math.min(b, v)); }

    private void buildPanel() {
        panel=new QuickStrip(this,store,this::quickAction);
        panel.onMoved(()->layoutFabs(false));
        root.addView(panel,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT));
    }

    private int stripStyle() {
        return touchOn?PanelPrefs.BUTTON:PanelPrefs.style(store);
    }
    private void fitPanel() {
        fitPanel(root.getWidth(),root.getHeight());
    }
    private void fitPanel(int w,int h) {
        if(panel==null || more==null || w==0 || h==0)return;
        int x=Math.max(0,(w-safeL-safeR-Ui.dp(this,580))/2);
        more.setPadding(safeL+x,safeT+Ui.dp(this,4),safeR+x,barBottom+Ui.dp(this,8));
        // Размер и положение плавающей панели не зависят от анимации клавиатуры.
        panel.layoutFor(w,h,safeL,safeT,safeR,barBottom,stripStyle());
    }
    private void refreshControls(boolean anim) {
        if (more==null || panel==null) return;
        boolean hidden=padHid || more.getVisibility()==View.VISIBLE;
        boolean pinned=stripStyle()!=PanelPrefs.BUTTON;
        boolean space=root.getHeight()-safeT-controlsInset()>=Ui.dp(this,56);
        // Запоминаем quickOpen до закрытия клавиатуры, в том числе при системном «Назад».
        boolean typing=kbWanted || kbHeight>0;
        boolean floating=!hidden && space && !typing;
        panel.setVisibility(floating && (pinned||quickOpen)?View.VISIBLE:View.GONE);
        fab.setVisibility(floating && !pinned?View.VISIBLE:View.GONE);
        drawPanelButton();
        boolean showMic=!hidden && space && micFabShown() && (typing?micOn:!quickOpen);
        micFab.setVisibility(showMic?View.VISIBLE:View.GONE);
        layoutFabs(anim);
    }
    private void quickAction(PanelPrefs.Action action) {
        switch(action){
            case KEYBOARD: toggleKeyboard();break;
            case RIGHT: rightClick();break;
            case WIN: key(Keys.WIN);break;
            case TAB: cmd("c=v&k=9&m=a");break;
            case ESC: key(Keys.ESC);break;
            case SOUND: toggleSound();break;
            case FILES: openFiles();break;
            case FN: if(kbWanted)hideKb();showFKeys();break;
            case MOUSE: openPage("Курсор и жесты");break;
            case QUALITY: openPage("Качество видео");break;
            case STATS: toggleStats();break;
            case PAD: openPage("Геймпад");break;
            case COPY: cmd("c=v&k=67&m=c");break;
            case PASTE: cmd("c=v&k=86&m=c");break;
            case DESKTOP: cmd("c=v&k=68&m=w");break;
            case FILL: toggleFit();break;
            case MENU: openMore();break;
        }
    }

    private void rightClick() {
        if (!direct) {
            String m = takeMods();
            cmd("c=k&b=r" + (m.isEmpty() ? "" : "&m=" + m));
            return;
        }
        setRightArmed(!rightArmed);
        if (rightArmed) tip("Коснись места — там будет правый щелчок");
    }

    private void setRightArmed(boolean on) {
        rightArmed=on;
        if(panel!=null)panel.update(soundOn,on);
        updateModActions();
        drawPanelButton();
    }
    private void drawPanelButton(){
        if(fabIcon==null)return;
        int icon=quickOpen?R.drawable.ic_x:rightArmed?R.drawable.ic_mouse:touchOn?R.drawable.ic_dots:R.drawable.ic_menu;
        fabIcon.setBackground(Ui.icon(this,icon,rightArmed&&!quickOpen?Ui.ACCENT_TEXT:Ui.TEXT,Ui.dp(this,24)));
        fab.setContentDescription(quickOpen?"Закрыть панель":"Панель");
    }
    private void drawSound(){
        if(panel!=null)panel.update(soundOn,rightArmed);
        updateModActions();
        drawToggle(soundSetting,R.drawable.ic_volume,"Звук с компьютера",soundOn);
    }
    private void toggleFit(){
        if(stage.zoomed())stage.doFit();else stage.doFill();
        if(more.getVisibility()==View.VISIBLE)closePanels();
    }
    private void toggleStats(){
        statsOn=!statsOn;
        if(video!=null)video.measure(statsOn);
        if(statsOn){
            updateRoute();
            stats.setText(RouteLabel.statsLine(route));
        }
        stats.setVisibility(statsOn?View.VISIBLE:View.GONE);
        moreStats.setText(statsOn?"Скрыть статистику":"Статистика");
        // Этот таймер также следит за сетью и восстановлением видео.
        // При скрытии цифр он продолжает работать до остановки экрана.
        if (statsOn && started) {
            ui.removeCallbacks(statTick);
            pollStat();
            ui.post(statTick);
        }
        if(more.getVisibility()==View.VISIBLE)closePanels();
    }
    private LinearLayout page(String name) {
        LinearLayout content=MenuUi.column(this);
        pages.put(name,content);
        return content;
    }
    private void link(LinearLayout parent,int icon,String name) {
        MenuUi.row(parent,icon,name,()->openPage(name));
    }
    private void buildMore() {
        more=MenuUi.column(this);
        more.setBackgroundColor(Ui.BG);
        more.setVisibility(View.GONE);
        more.setClickable(true);
        more.setElevation(Ui.dp(this,12));
        LinearLayout head=MenuUi.line(this);
        head.setPadding(Ui.dp(this,6),0,Ui.dp(this,6),0);
        pageBack=MenuUi.iconButton(this,R.drawable.ic_arrow_left,"Назад",this::onBack);
        head.addView(pageBack);
        pageTitle=Ui.text(this,"Трансляция",21,Ui.TEXT,true);
        head.addView(pageTitle,new LinearLayout.LayoutParams(0,-2,1));
        head.addView(MenuUi.iconButton(this,R.drawable.ic_x,"Закрыть меню",this::closePanels));
        more.addView(head,MenuUi.lp(-1,-2));
        moreScroll=new ScrollView(this);
        more.addView(moreScroll,new LinearLayout.LayoutParams(-1,0,1));
        root.addView(more,new FrameLayout.LayoutParams(-1,-1));

        LinearLayout main=page("");
        int p=Ui.dp(this,16);
        main.setPadding(p,0,p,p);
        MenuUi.gap(main,12);
        LinearLayout controls=MenuUi.card(main);
        link(controls,R.drawable.ic_quality,"Качество видео");
        link(controls,R.drawable.ic_cursor,"Курсор и жесты");
        link(controls,R.drawable.ic_keyboard,"Клавиши и буфер обмена");
        MenuUi.row(controls,R.drawable.ic_folder,"Файлы",this::openFiles);
        link(controls,R.drawable.ic_mic,"Звук и микрофон");
        link(controls,R.drawable.ic_gamepad,"Геймпад");
        moreStats=MenuUi.row(controls,R.drawable.ic_chart,"Статистика",this::toggleStats);
        MenuUi.gap(main,14);
        LinearLayout settings=MenuUi.card(main);
        link(settings,R.drawable.ic_menu,"Панель и быстрые действия");
        link(settings,R.drawable.ic_settings,"Настройки приложения");
        MenuUi.gap(main,18);
        TextView quit=MenuUi.row(MenuUi.card(main),R.drawable.ic_disconnect,"Отключиться",this::askDisconnect);
        quit.setTextColor(Ui.DANGER);
        quit.setCompoundDrawablesRelative(Ui.icon(this,R.drawable.ic_disconnect,Ui.DANGER,Ui.dp(this,22)),null,null,null);

        LinearLayout items=page("Качество видео");
        moreFit=row(items,R.drawable.ic_maximize,"Заполнить экран",Ui.TEXT,this::toggleFit);
        buildQuality(items);
        items=page("Курсор и жесты");
        modeSeg = segBlock(items, 20, R.drawable.ic_pointer, "Управление пальцем", new String[] { "Трекпад", "Касание" },
                new String[] { "Палец водит курсор, как по тачпаду ноутбука", "Курсор встаёт туда, куда ткнул" },
                direct ? 1 : 0, k -> { if ((k == 1) != direct) toggleMode(); });
        Pc savedPc = store.savedWithToken(token);
        cursorMode = savedPc == null ? Cursor.PHONE : savedPc.cursorMode;
        stage.setCursorMode(cursorMode);
        cursorSeg = segBlock(items, 20, R.drawable.ic_cursor, "Курсор", new String[] { "Телефон", "ПК", "Оба" },
                new String[] { "Стрелка телефона на трансляции. На мониторе курсор остаётся.",
                        "Только стрелка Windows, как на мониторе",
                        "Обе стрелки. При движении курсор Windows может немного отставать" },
                cursorMode, k -> {
                    if (k == cursorMode) return;
                    cursorMode = k;
                    stage.setCursorMode(k);
                    store.setCursorMode(token, k);
                    cursorSeg.accept(k);
                    VideoLink link = video;
                    if (link != null) link.cursorChanged();
                });
        row(items, R.drawable.ic_help, "Жесты", Ui.TEXT, () -> { closePanels(); gestureGuide(); });
        items=page("Геймпад");
        touchRow = row(items, R.drawable.ic_gamepad, "Сенсорный геймпад", Ui.TEXT, this::toggleTouch);
        drawToggle(touchRow, R.drawable.ic_gamepad, "Сенсорный геймпад", touchOn);
        // Появляется после первого нажатия на геймпаде: без геймпада пункт только путал бы.
        padRow = keyRow(items, R.drawable.ic_gamepad, "", "Сменить", this::padToggle);
        padRow.setVisibility(View.GONE);
        drawPadRow();
        // Ctrl+Alt+Del: при включённой службе компьютер посылает настоящее
        // сочетание, без неё — открывает Диспетчер задач (программе Windows его не даёт).
        row(items,R.drawable.ic_settings,"Руль и расположение кнопок",Ui.TEXT,()->{
            if(!touchOn){tip("Сначала включи сенсорный геймпад");return;}
            closePanels();touchSettings();
        });
        items=page("Клавиши и буфер обмена");
        row(items,R.drawable.ic_keyboard,"Клавиатура",Ui.TEXT,()->{closePanels();showKb();});
        row(items,R.drawable.ic_mouse,"Правый щелчок",Ui.TEXT,this::rightClick);
        keyRow(items,R.drawable.ic_switch,"Сменить окно","Alt+Tab",()->{cmd("c=v&k=9&m=a");closePanels();});
        row(items,R.drawable.ic_esc,"Esc",Ui.TEXT,()->{key(Keys.ESC);closePanels();});
        keyRow(items,R.drawable.ic_windows,"Меню «Пуск»","Win",()->{key(Keys.WIN);closePanels();});
        row(items, R.drawable.ic_shield_lock, "Ctrl+Alt+Del", Ui.TEXT, () -> {
            cmd("c=v&k=46&m=ca");
            closePanels();
        });
        keyRow(items, R.drawable.ic_desktop, "Показать рабочий стол", "Win+D", () -> { cmd("c=v&k=68&m=w"); closePanels(); });
        keyRow(items, R.drawable.ic_close_window, "Закрыть окно", "Alt+F4", () -> { cmd("c=v&k=115&m=a"); closePanels(); });
        keyRow(items, R.drawable.ic_copy, "Копировать", "Ctrl+C", () -> { cmd("c=v&k=67&m=c"); tip("Скопировано на компьютере"); closePanels(); });
        keyRow(items, R.drawable.ic_paste, "Вставить", "Ctrl+V", () -> { cmd("c=v&k=86&m=c"); closePanels(); });
        // F1–F12, громкость и музыка компьютера; общий буфер текста (идеи из TwinDesk, код свой).
        keyRow(items, R.drawable.ic_keyboard, "Клавиши F1–F12 и звук", "F5, F9…", () -> { closePanels(); showFKeys(); });
        row(items, R.drawable.ic_copy, "Текст с телефона — на компьютер", Ui.TEXT, () -> { closePanels(); clipToPc(); });
        row(items, R.drawable.ic_paste, "Текст с компьютера — на телефон", Ui.TEXT, () -> { closePanels(); clipFromPc(); });
        items=page("Звук и микрофон");
        soundSetting=row(items,R.drawable.ic_volume,"Звук с компьютера",Ui.TEXT,this::toggleSound);
        drawSound();
        buildMicRows(items);
        items=page("Настройки приложения");
        section(items,"Версия "+Updater.myName(this),false);
        buildUpd(items);
        items=page("Панель и быстрые действия");
        items.setPadding(p,0,p,p);
        // Редактор строим при первом открытии: он не задерживает подключение.
    }

    private LinearLayout keyRow(LinearLayout into, int icon, String name, String combo, Runnable r) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setMinimumHeight(Ui.dp(this, 56));
        l.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 20), 0);
        l.setBackground(Ui.press(Ui.round(0x00000000, 0), 0));
        l.setClickable(true);
        l.setOnClickListener(v -> { Ui.buzz(this); r.run(); });
        l.setContentDescription(name + ", " + combo);
        View ic = new View(this);
        ic.setBackground(Ui.icon(this, icon, Ui.TEXT, Ui.dp(this, 24)));
        l.addView(ic, new LinearLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24)));
        TextView n = Ui.text(this, name, 16, Ui.TEXT, false);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, -2, 1f);
        nlp.leftMargin = Ui.dp(this, 16);
        l.addView(n, nlp);
        TextView k = Ui.text(this, combo, 14, Ui.TEXT2, false);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(-2, -2);
        klp.leftMargin = Ui.dp(this, 12);
        l.addView(k, klp);
        into.addView(l, new LinearLayout.LayoutParams(-1, -2));
        return l;
    }

    /** Обновление в «Ещё»: отметка (видна, только когда есть что сказать), проверка и переключатель. */
    private void buildUpd(LinearLayout items) {
        updBox = new LinearLayout(this);
        updBox.setOrientation(LinearLayout.VERTICAL);
        updBox.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        updBox.setBackground(Ui.round(Ui.SURFACE2, Ui.dp(this, 14)));
        updText = Ui.text(this, "", 14, Ui.TEXT, false);
        updText.setLineSpacing(0, 1.15f);
        updBox.addView(updText);
        updGo = Ui.button(this, "Поставить сейчас", true);
        updGo.setMinHeight(Ui.dp(this, 44));
        updGo.setOnClickListener(v -> {
            if (updBusy) return;
            Ui.buzz(this);
            installNow(this::sayBox);
        });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-2, -2);
        glp.topMargin = Ui.dp(this, 10);
        updBox.addView(updGo, glp);
        updBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.leftMargin = blp.rightMargin = Ui.dp(this, 16);
        blp.topMargin = blp.bottomMargin = Ui.dp(this, 6);
        items.addView(updBox, blp);
        row(items, R.drawable.ic_refresh, "Проверить обновления", Ui.TEXT, this::manualUpdate);
        updAuto = row(items, R.drawable.ic_download, "Обновлять автоматически", Ui.TEXT, this::toggleAuto);
        drawAuto();
        diagRow = row(items, R.drawable.ic_chart, "Записывать для проверки", Ui.TEXT, this::toggleDiag);
        drawToggle(diagRow, R.drawable.ic_chart, "Записывать для проверки", diagOn);
        // Журнал шагов (Т-6): показать и переслать, когда просят рассказать, что случилось.
        row(items, R.drawable.ic_file_text, "Журнал", Ui.TEXT, () -> { closePanels(); ZhurnalApp.show(this); });
        // «Отладка по Wi-Fi» сама (AdbWifi) — только там, где она есть и компьютер выдал право.
        if (Build.VERSION.SDK_INT >= 30 && checkSelfPermission(AdbWifi.PERM) == PackageManager.PERMISSION_GRANTED) {
            adbRow = row(items, R.drawable.ic_desktop, ADB_LABEL, Ui.TEXT, this::toggleAdbWifi);
            drawToggle(adbRow, R.drawable.ic_desktop, ADB_LABEL, AdbWifi.auto(this));
        }
    }

    private static final String ADB_LABEL = "Включать отладку по Wi‑Fi дома";
    private TextView adbRow;

    private void toggleAdbWifi() {
        boolean on = !AdbWifi.auto(this);
        store.commitBool(AdbWifi.AUTO, on);
        drawToggle(adbRow, R.drawable.ic_desktop, ADB_LABEL, on);
        if (on) AdbWifi.plan(this);
        tip(on ? "Дома, рядом со своим компьютером, телефон сам включит «Отладку по Wi‑Fi» — для показа его экрана"
                : "«Отладку по Wi‑Fi» телефон сам больше не включает");
    }

    /**
     * «Качество» в «Ещё» (docs/kachestvo.md): заголовок с пометкой «Дома» / «В дороге»,
     * уровни сеткой 2×2 («Без ограничений» в четверть строки не влезает), пояснение и
     * «Расширенные ›» — раскрываются тут же. Наборов два, по сети: дома (внутри домашней
     * сети компьютера) и в дороге. Лист не закрывается — видно, что теперь выбрано.
     */
    private void buildQuality(LinearLayout items) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 6), Ui.dp(this, 20), Ui.dp(this, 10));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView h = Ui.text(this, "Качество", 16, Ui.TEXT, false);
        h.setCompoundDrawablesRelative(Ui.icon(this, R.drawable.ic_quality, Ui.TEXT, Ui.dp(this, 24)), null, null, null);
        h.setCompoundDrawablePadding(Ui.dp(this, 16));
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setMinHeight(Ui.dp(this, 44));
        head.addView(h, new LinearLayout.LayoutParams(0, -2, 1f));
        qWhere = Ui.text(this, "", 13, Ui.TEXT2, false);
        head.addView(qWhere, new LinearLayout.LayoutParams(-2, -2));
        box.addView(head, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        int sp = Ui.dp(this, 4);
        grid.setPadding(sp, sp, sp, sp);
        grid.setBackground(Ui.round(Ui.SURFACE2, Ui.dp(this, 14)));
        for (int r = 0; r < 2; r++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                final int k = r * 2 + c;
                TextView b = Ui.text(this, QSet.NAMES[k], 15, Ui.TEXT, true);
                b.setGravity(Gravity.CENTER);
                b.setMaxLines(1);
                b.setAutoSizeTextTypeUniformWithConfiguration(11,15,1,TypedValue.COMPLEX_UNIT_SP);
                b.setMinHeight(Ui.dp(this, 44));
                b.setClickable(true);
                b.setOnClickListener(v -> { Ui.buzz(this); setQuality(k); });
                line.addView(b, new LinearLayout.LayoutParams(0, -2, 1f));
                qBtns[k] = b;
            }
            grid.addView(line, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = Ui.dp(this, 4);
        box.addView(grid, slp);

        qNote = Ui.text(this, "", 13, Ui.TEXT2, false);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
        nlp.topMargin = Ui.dp(this, 8);
        box.addView(qNote, nlp);

        qAdvRow = Ui.text(this, "Расширенные", 15, Ui.ACCENT_TEXT, true);
        qAdvRow.setGravity(Gravity.CENTER_VERTICAL);
        qAdvRow.setMinHeight(Ui.dp(this, 44));
        qAdvRow.setClickable(true);
        qAdvRow.setBackground(Ui.press(Ui.round(0x00000000, Ui.dp(this, 8)), Ui.dp(this, 8)));
        qAdvRow.setOnClickListener(v -> { Ui.buzz(this); qAdvOpen = !qAdvOpen; drawQuality(); if (qAdvOpen) qLive.run(); });
        box.addView(qAdvRow, new LinearLayout.LayoutParams(-1, -2));

        qAdv = new LinearLayout(this);
        qAdv.setOrientation(LinearLayout.VERTICAL);
        buildAdvanced(qAdv);
        box.addView(qAdv, new LinearLayout.LayoutParams(-1, -2));
        items.addView(box, new LinearLayout.LayoutParams(-1, -2));
        drawQuality();
    }

    /** Расширенные: подписи цифрами — так решил владелец. Всё меняется сразу. */
    private void buildAdvanced(LinearLayout a) {
        qNow = Ui.text(this, "", 13, Ui.TEXT2, false);
        qNow.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 6));
        a.addView(qNow, new LinearLayout.LayoutParams(-1, -2));

        qResSeg = advSeg(a, "Разрешение", new String[] { "Авто", "Родное", "1080", "720" }, k -> {
            edit(q -> q.res = k == 0 ? QSet.RES_AUTO : k == 1 ? QSet.RES_NATIVE : k == 2 ? 1080 : 720);
        });
        qFpsBar = advSlider(a, 1, p -> edit(q -> q.fps = fpsAt(p), true));
        qKbpsBar = advSlider(a, 1000, p -> edit(q -> q.kbps = QSet.kbpsAt(p), true));
        qCqBar = advSlider(a, 20, p -> edit(q -> q.cq = 35 - p, true));
        qCodecSeg = advSeg(a, "Кодек", new String[] { "Авто", "AV1", "H.264" }, k -> edit(q -> q.codec = k));
        qAdaptRow = Ui.text(this, "Подстройка под сеть", 15, Ui.TEXT, false);
        qAdaptRow.setGravity(Gravity.CENTER_VERTICAL);
        qAdaptRow.setMinHeight(Ui.dp(this, 48));
        qAdaptRow.setClickable(true);
        qAdaptRow.setOnClickListener(v -> { Ui.buzz(this); edit(q -> q.adapt = !q.adapt); });
        a.addView(qAdaptRow, new LinearLayout.LayoutParams(-1, -2));
        qSoundSeg = advSeg(a, "Звук", new String[] { "Авто", "Без заминок", "Вплотную" }, k -> edit(q -> q.sound = k));
        qSmoothSeg = advSeg(a, "Плавность картинки", new String[] { "Авто", "Плавно", "Сразу" }, k -> edit(q -> q.smooth = k));
        qAdvHint = Ui.text(this, "", 12, Ui.TEXT2, false);
        qAdvHint.setPadding(0, Ui.dp(this, 6), 0, 0);
        a.addView(qAdvHint, new LinearLayout.LayoutParams(-1, -2));
    }

    private TextView[] advSeg(LinearLayout a, String title, String[] names, IntConsumer pick) {
        TextView t = Ui.text(this, title, 14, Ui.TEXT, false);
        t.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4));
        a.addView(t, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        int sp = Ui.dp(this, 3);
        seg.setPadding(sp, sp, sp, sp);
        seg.setBackground(Ui.round(Ui.SURFACE2, Ui.dp(this, 12)));
        TextView[] bs = new TextView[names.length];
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            TextView b = Ui.text(this, names[i], 14, Ui.TEXT, true);
            b.setGravity(Gravity.CENTER);
            b.setMaxLines(1);
            b.setHorizontallyScrolling(false);
            b.setMinHeight(Ui.dp(this, 40));
            b.setClickable(true);
            b.setOnClickListener(v -> { Ui.buzz(this); pick.accept(k); });
            seg.addView(b, new LinearLayout.LayoutParams(0, -2, 1f));
            bs[i] = b;
        }
        a.addView(seg, new LinearLayout.LayoutParams(-1, -2));
        return bs;
    }

    private static void drawSeg(TextView[] bs, int sel, float r) {
        for (int i = 0; i < bs.length; i++) {
            boolean on = i == sel;
            bs[i].setBackground(Ui.press(Ui.round(on ? Ui.ACCENT : 0x00000000, r), r));
            bs[i].setTextColor(on ? 0xFFFFFFFF : Ui.TEXT);
            bs[i].setSelected(on);
        }
    }

    /** Ползунок с подписью над ним: подпись перерисовывает drawQuality. */
    private SeekBar advSlider(LinearLayout a, int max, IntConsumer onMove) {
        TextView t = Ui.text(this, "", 14, Ui.TEXT, false);
        t.setPadding(0, Ui.dp(this, 10), 0, 0);
        a.addView(t, new LinearLayout.LayoutParams(-1, -2));
        SeekBar s = new SeekBar(this);
        s.setMax(max);
        s.setTag(t);
        s.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        s.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        s.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.LINE));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean user) { if (user) onMove.accept(p); }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            // Компьютеру — когда палец отпущен: каждый шаг ползунка перезапускал бы кодер.
            @Override public void onStopTrackingTouch(SeekBar sb) { qPick = true; pushQuality(); }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 40));
        a.addView(s, lp);
        return s;
    }

    /** Кадры: ползунок от 10 до частоты монитора компьютера. */
    private int fpsAt(int p) { return 10 + p; }

    private interface QEdit { void apply(QSet q); }

    private void edit(QEdit e) { edit(e, false); }

    /** Правка в расширенных: набор становится «Своим» (если не совпал с уровнем целиком). */
    private void edit(QEdit e, boolean sliding) {
        QSet q = active().copy();
        e.apply(q);
        q.preset = q.match();
        setActive(q, sliding);
        drawQuality();
    }

    private QSet active() { return atHome ? qHome : qRoad; }

    /** Сохранить набор; sliding — ползунок ещё тянут, компьютеру позже (onStopTrackingTouch). */
    private void setActive(QSet q, boolean sliding) {
        if (atHome) { qHome = q; store.putProfile("q_home",q); }
        else { qRoad = q; store.putProfile("q_road",q); }
        applyLocal(q);
        // Выбор человека: компьютер отдаёт качество этому телефону сразу (pick).
        qPick = true;
        if (!sliding) pushQuality();
    }

    /** Что телефон делает сам: звук, плавность, кодек (AV1 просим или нет). */
    private void applyLocal(QSet q) {
        AudioOut.mode = q.sound;
        VideoDec.smooth = q.smooth;
        if (dec != null) dec.homeAuto = homeKnown && atHome && q.smooth == 0;
        VideoLink v = video;
        boolean want = VideoDec.av1Usable() && q.codec != 2;
        if (v != null && v.isUp() && v.askedAv1 != want) v.reconnect();
    }

    private void drawQuality() {
        QSet q = active();
        float r = Ui.dp(this, 11);
        for (int i = 0; i < qBtns.length; i++) {
            if (qBtns[i] == null) continue;
            boolean on = i == q.preset;
            qBtns[i].setBackground(Ui.press(Ui.round(on ? Ui.ACCENT : 0x00000000, r), r));
            qBtns[i].setTextColor(on ? 0xFFFFFFFF : Ui.TEXT);
            qBtns[i].setSelected(on);
            qBtns[i].setContentDescription("Качество: " + QSet.NAMES[i] + (on ? ", выбрано" : ""));
        }
        if (qWhere != null) qWhere.setText(homeKnown ? (atHome ? "Дома" : "В дороге") : "");
        if (qNote != null) qNote.setText(q.preset >= 0 ? QSet.NOTES[q.preset]
                : "Свой: " + QSet.mbit(q.kbps) + ", " + (q.fps >= maxFps ? maxFps : q.fps) + " кадров/с");
        if (qAdvRow == null) return;
        qAdvRow.setText(qAdvOpen ? "Расширенные  ▴" : "Расширенные  ▾");
        qAdv.setVisibility(qAdvOpen ? View.VISIBLE : View.GONE);
        if (!qAdvOpen) return;
        float rr = Ui.dp(this, 9);
        drawSeg(qResSeg, q.res == QSet.RES_AUTO ? 0 : q.res == QSet.RES_NATIVE ? 1 : q.res >= 1080 ? 2 : 3, rr);
        int fps = Math.min(q.fps, maxFps);
        qFpsBar.setMax(Math.max(1, maxFps - 10));
        qFpsBar.setProgress(fps - 10);
        ((TextView) qFpsBar.getTag()).setText("Кадров в секунду: " + fps + (fps >= maxFps ? " (столько даёт монитор)" : ""));
        qKbpsBar.setProgress(QSet.posOf(q.kbps));
        ((TextView) qKbpsBar.getTag()).setText("Потолок потока: " + QSet.mbit(q.kbps));
        qCqBar.setProgress(35 - q.cq);
        ((TextView) qCqBar.getTag()).setText("Чёткость сжатия: " + (35 - q.cq) + " из 20  (больше — чище и толще поток)");
        drawSeg(qCodecSeg, q.codec, rr);
        qAdaptRow.setCompoundDrawablesRelative(null, null, Ui.sw(this, q.adapt), null);
        qAdaptRow.setContentDescription("Подстройка под сеть: " + (q.adapt ? "включено" : "выключено"));
        drawSeg(qSoundSeg, q.sound, rr);
        drawSeg(qSmoothSeg, q.smooth, rr);
        qAdvHint.setText((q.adapt ? "Подстройка опускает поток, когда сеть не тянет, и поднимает обратно."
                : "Подстройка выключена: поток держится как задан, даже если сеть не тянет — картинка начнёт отставать.")
                + "\nЗвук «без заминок» — позже картинки, «вплотную» — чаще прерывается."
                + "\nПлавность выравнивает кадры маленькой задержкой; «сразу» — как пришёл, так и показан.");
        drawNow();
    }

    /** «Сейчас: …» — что идёт на деле, и кто задаёт качество, если не этот телефон. */
    private void drawNow() {
        if (qNow == null) return;
        Map<String, Object> st = lastStat;
        if (st == null) { qNow.setText("Сейчас: …"); return; }
        long ew = Json.num(st, "ew", 0), eh = Json.num(st, "eh", 0);
        StringBuilder b = new StringBuilder("Сейчас: ");
        if (ew > 0) b.append(ew).append("×").append(eh).append(" · ");
        b.append(Json.str(st, "fps", "?")).append(" к/с · ")
                .append(QSet.mbit((int) Math.max(100, Json.num(st, "out", 0)))).append(" · ")
                .append("av1".equals(Json.str(st, "codec", "")) ? "AV1" : "H.264");
        long kb = Json.num(st, "kbps", 0), kw = Json.num(st, "kbpsw", 0);
        if (kw > 0 && kb < kw) b.append("\nПодстройка опустила потолок до ").append(QSet.mbit((int) kb));
        if (Json.num(st, "mine", 1) == 0) {
            String ow = Json.str(st, "ow", "");
            b.append("\nКачество задаёт: ").append(ow.isEmpty() ? "другое устройство" : ow)
                    .append(" — коснись экрана, и оно перейдёт сюда");
        }
        long age = (Net.now() - lastStatAt) / 1000;
        if (age >= 3) b.append("\nДанные получены ").append(age).append(" с назад");
        qNow.setText(b.toString());
    }

    /** Пока расширенные открыты — свежие цифры раз в полторы секунды. */
    private final Runnable qLive = new Runnable() {
        @Override public void run() {
            ui.removeCallbacks(this);
            if (!qAdvOpen || more.getVisibility() != View.VISIBLE || !"Качество видео".equals(currentPage)) return;
            pollStat();
            drawNow();
            ui.postDelayed(this, 1500);
        }
    };

    private void setQuality(int i) {
        QSet q = QSet.preset(i);
        setActive(q, false);
        drawQuality();
    }

    /**
     * Отправить набор компьютеру (GET /q с пропуском, как страница). Один поток на все
     * нажатия подряд: запросы не обгоняют друг друга, и последним уходит последний выбор.
     * Первым делом в сеансе — /stat: дома ли телефон (какой набор) и сколько кадров даёт монитор.
     */
    private volatile long profileEpoch;
    private long upSince, nextAddressPoll;
    private Url profileUrl;
    private long profileGeneration;
    private volatile boolean hasProgress;

    private void resetProfile() {
        profileEpoch++;
        streamFps = 0;
        rateRevision = 0;
        rateKeys = nextRatePoll = 0;
        refreshSurfaceRate();
        profileUrl = null;
        homeKnown = false;
        lastStat = null;
        nextAddressPoll = 0;
        hasProgress = false;
        if (dec != null) dec.homeAuto = false;
    }

    // Начало просмотра и готовность каналов часто приходят почти одновременно.
    private void beginProfile(Session s) {
        if (s == null || s.waitingLan()) return;
        if (s.url().equals(profileUrl) && profileGeneration == s.networkGeneration()) return;
        resetProfile();
        profileUrl = s.url();
        profileGeneration = s.networkGeneration();
        pushQuality();
    }

    private boolean sameRoute(Session s, Url u, long gen, long epoch) {
        return s == session && epoch == profileEpoch && !s.waitingLan()
                && gen == s.networkGeneration() && u.equals(s.url());
    }

    private void pushQuality() {
        synchronized (qLock) {
            qDirty = true;
            if (qBusy) return;
            qBusy = true;
        }
        new Thread(() -> {
            for (;;) {
                synchronized (qLock) {
                    if (!qDirty) { qBusy = false; return; }
                    qDirty = false;
                }
                Session s = session;
                if (s == null || s.waitingLan()) continue;
                final long epoch = profileEpoch, gen = s.networkGeneration();
                Url u = s.url();
                if (!homeKnown) {
                    try {
                        Map<String, Object> st = Api.stat(s, u, gen, true);
                        if (!sameRoute(s, u, gen, epoch)) continue;
                        hasProgress = st.containsKey("vseq");
                        if (st.containsKey("lanurl")) {
                            lastStatAt = Net.now();
                            lastStat = st;
                            readdr(u, st);
                        }
                        atHome = Json.num(st, "athome", 0) == 1;
                        maxFps = (int) Math.max(30, Json.num(st, "maxfps", 60));
                        homeKnown = true;
                        ui.post(() -> {
                            if (!sameRoute(s, u, gen, epoch)) return;
                            applyLocal(active());
                            drawQuality();
                        });
                    } catch (IOException e) {
                        Zhurnal.often("stat сбой", "качество: /stat не ответил — " + e.getMessage());
                        ui.postDelayed(() -> {
                            if (!sameRoute(s, u, gen, epoch) || homeKnown) return;
                            if (s.isUp()) pushQuality();
                            else profileUrl = null;
                        }, 3000);
                        continue;
                    }
                }
                if (!sameRoute(s, u, gen, epoch)) continue;
                QSet q = active();
                boolean pick = qPick;
                qPick = false;
                // Разрешение — не выше того, что тянет декодер телефона (Т-4); набор не меняется.
                int res = resForPc(q);
                int fps = Math.min(q.fps, maxFps);
                try {
                    Api.quality(s, u, gen, token, q.kbps, fps, q.cq, res, q.adapt, pick);
                    if (!sameRoute(s, u, gen, epoch)) continue;
                    qSentRes = res;
                    // Ползунок меняет набор на каждом шаге. Берём только отправленный
                    // выбор после ответа ПК. Повтор ради разрешения сохраняет частоту
                    // из /stat и не отменяет уже начатый запрос статистики.
                    ui.post(() -> {
                        if (!sameRoute(s, u, gen, epoch)) return;
                        if (pick || rateRevision == 0) {
                            rateRevision++;
                            streamFps = fps;
                            refreshSurfaceRate();
                        }
                    });
                    // В журнал — только когда выбор сменился: шлём его после каждого подключения.
                    String ql = "«" + q.name() + "» (" + (atHome ? "дома" : "в дороге") + ", " + q.save()
                            + ", до " + fps + " к/с, разрешение " + res + ")";
                    if (!ql.equals(qLogged)) {
                        qLogged = ql;
                        Zhurnal.w("качество: " + ql);
                    }
                } catch (IOException e) {
                    Zhurnal.often("q сбой", "качество: компьютер не принял выбор — " + e.getMessage());
                }
            }
        }, "ryadom-quality").start();
    }

    /** Какое разрешение (/q res) ушло на компьютер последним; −2 — ещё ничего. */
    private volatile int qSentRes = -2;
    // Последний записанный в журнал выбор качества (только поток pushQuality).
    private String qLogged = "";

    /** Разрешение для компьютера: набор с потолком декодера (QSet.resCapped). */
    private int resForPc(QSet q) {
        return QSet.resCapped(q.res, q.kbps, VideoDec.cap(), VideoDec.capHard, pcSrcH());
    }

    /**
     * Высота того, что компьютер снимает (кусок экрана или весь), 0 — ещё не знаем.
     * Из заголовка кадра, до первого кадра — экран из /stat (не меньше куска).
     */
    private int pcSrcH() {
        int h = geom[3];
        if (h > 0) return h;
        Map<String, Object> st = lastStat;
        return st != null ? (int) Json.num(st, "sh", 0) : 0;
    }

    /**
     * Экран компьютера стал известен или сменился: «авто» под потолком декодера могло
     * смениться на потолок или обратно (QSet.resCapped) — тогда сказать компьютеру.
     */
    private void qRecheck() {
        if (isFinishing() || VideoDec.capH <= 0 || active().res != QSet.RES_AUTO) return;
        if (resForPc(active()) != qSentRes) pushQuality();
    }

    /**
     * Выбор из двух значений в «Ещё» — устроен как «Качество»: заголовок со значком,
     * сегменты (видны все варианты сразу) и пояснение к выбранному. Лист не закрывается.
     * Возвращает, чем перерисовать выбор.
     */
    private IntConsumer segBlock(LinearLayout items, int insetDp, int icon, String title, String[] names, String[] notes,
            int sel, IntConsumer onPick) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int px = Ui.dp(this, insetDp);
        box.setPadding(px, Ui.dp(this, 6), px, Ui.dp(this, 10));
        TextView h = Ui.text(this, title, 16, Ui.TEXT, false);
        h.setCompoundDrawablesRelative(Ui.icon(this, icon, Ui.TEXT, Ui.dp(this, 24)), null, null, null);
        h.setCompoundDrawablePadding(Ui.dp(this, 16));
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setMinHeight(Ui.dp(this, 44));
        box.addView(h, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout seg = MenuUi.choices(this);
        int sp = Ui.dp(this, 4);
        seg.setPadding(sp, sp, sp, sp);
        seg.setBackground(Ui.round(Ui.SURFACE2, Ui.dp(this, 14)));
        final TextView[] btns = new TextView[names.length];
        for (int i = 0; i < names.length; i++) {
            final int k = i;
            TextView b = Ui.text(this, names[i], 14, Ui.TEXT, true);
            b.setGravity(Gravity.CENTER);
            b.setPadding(sp, sp, sp, sp);
            b.setHorizontallyScrolling(false);
            b.setMinHeight(Ui.dp(this, 48));
            b.setFocusable(true);
            b.setClickable(true);
            b.setOnClickListener(v -> { Ui.buzz(this); onPick.accept(k); });
            seg.addView(b, new LinearLayout.LayoutParams(0, -1, 1f));
            btns[i] = b;
        }
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = Ui.dp(this, 4);
        box.addView(seg, slp);

        final TextView note = Ui.text(this, "", 13, Ui.TEXT2, false);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
        nlp.topMargin = Ui.dp(this, 8);
        box.addView(note, nlp);
        items.addView(box, new LinearLayout.LayoutParams(-1, -2));

        IntConsumer draw = cur -> {
            float r = Ui.dp(this, 11);
            for (int i = 0; i < btns.length; i++) {
                boolean on = i == cur;
                btns[i].setBackground(Ui.press(Ui.round(on ? Ui.ACCENT : 0x00000000, r), r));
                btns[i].setTextColor(on ? 0xFFFFFFFF : Ui.TEXT);
                btns[i].setSelected(on);
                btns[i].setContentDescription(title + ": " + names[i] + (on ? ", выбрано" : ""));
            }
            note.setText(notes[cur]);
        };
        draw.accept(sel);
        return draw;
    }

    /** Подпись группы в «Ещё»: мелко, серым, прописными — не спутать с пунктом. */
    private void section(LinearLayout into, String title, boolean gap) {
        TextView t = Ui.text(this, title, 14, Ui.TEXT2, true);
        t.setLetterSpacing(0f);
        t.setPadding(Ui.dp(this, 20), Ui.dp(this, gap ? 18 : 6), Ui.dp(this, 20), Ui.dp(this, 4));
        into.addView(t, new LinearLayout.LayoutParams(-1, -2));
    }

    private void divider(LinearLayout into) {
        View d = new View(this);
        d.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, Ui.dp(this, 1) / 2));
        lp.topMargin = lp.bottomMargin = Ui.dp(this, 8);
        lp.leftMargin = lp.rightMargin = Ui.dp(this, 20);
        into.addView(d, lp);
    }

    private TextView row(LinearLayout into, int icon, String label, int color, Runnable r) {
        TextView t = Ui.text(this, label, 16, color, false);
        t.setCompoundDrawablesRelative(Ui.icon(this, icon, color, Ui.dp(this, 24)), null, null, null);
        t.setCompoundDrawablePadding(Ui.dp(this, 16));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(Ui.dp(this, 56));
        t.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 20), 0);
        t.setBackground(Ui.press(Ui.round(0x00000000, 0), 0));
        t.setClickable(true);
        t.setOnClickListener(v -> { Ui.buzz(this); r.run(); });
        into.addView(t, new LinearLayout.LayoutParams(-1, -2));
        return t;
    }

    /** Трекпад или касание. Лист не закрываем и не подсказываем: выбор и пояснение видны в блоке. */
    private void toggleMode() {
        direct = !direct;
        store.putBool("direct", direct);
        setRightArmed(false);
        if (modeSeg != null) modeSeg.accept(direct ? 1 : 0);
    }

    private void buildModRow() {
        modBar = new LinearLayout(this);
        modBar.setOrientation(LinearLayout.VERTICAL);
        modBar.setBackgroundColor(Ui.SURFACE);
        modBar.setClickable(true); // Промежутки между клавишами не передают щелчки на ПК.
        // 3dp поля и по 3dp вокруг каждой клавиши: 6dp от края и между клавишами.
        int p = Ui.dp(this, 3);
        modBar.setPadding(p, p, p, p);
        modTop = new LinearLayout(this);
        modBottom = new LinearLayout(this);
        modScroll = new HorizontalScrollView(this);
        modScroll.setHorizontalScrollBarEnabled(false);
        modScroll.setFillViewport(true);
        // Полосы прокрутки нет — край ряда затухает, и видно, что за ним ещё клавиши.
        modScroll.setHorizontalFadingEdgeEnabled(true);
        modScroll.setFadingEdgeLength(Ui.dp(this, 32));
        modRow = new LinearLayout(this);
        modRow.setGravity(Gravity.CENTER_VERTICAL);
        modScroll.addView(modRow);
        String[] names = { "Ctrl", "Alt", "Shift", "Win" };
        for (int k = 0; k < 4; k++) {
            final int kk = k;
            modBtns[k] = modKey(names[k], () -> {
                mods[kk] = !mods[kk];
                drawMods();
            });
        }
        modKey("Esc", () -> key(Keys.ESC));
        modKey("Tab", () -> key(Keys.TAB));
        arrowKey(R.drawable.ic_arrow_left, "Стрелка влево", Keys.LEFT);
        arrowKey(R.drawable.ic_arrow_up, "Стрелка вверх", Keys.UP);
        arrowKey(R.drawable.ic_arrow_down, "Стрелка вниз", Keys.DOWN);
        arrowKey(R.drawable.ic_arrow_right, "Стрелка вправо", Keys.RIGHT);
        modKey("Del", () -> key(Keys.DEL));
        modKey("Fn", () -> {hideKb();showFKeys();});
        modKeys.add(MenuUi.iconButton(this,R.drawable.ic_chevrons_down,"Скрыть клавиатуру",this::hideKb));
        modBar.setVisibility(View.GONE);
        modBar.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(kbWanted && (b-t!=ob-ot || r-l!=or-ol)){
                updateTypingViewport();
                refreshControls(false);
            }
        });
        root.addView(modBar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        placeMods();
        drawMods();
    }

    private void placeMods() {
        int port = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE ? 0 : 1;
        if (port == modPort) return;
        modPort = port;
        layoutMods();
    }

    // Быстрые действия заменяют верхний ряд клавиш. Нижний ряд и кнопка сворачивания
    // не сдвигаются, а высота рабочего стола при переключении не меняется.
    private void layoutMods() {
        modBar.removeAllViews();
        modTop.removeAllViews();
        modBottom.removeAllViews();
        modRow.removeAllViews();
        modScroll.scrollTo(0,0);
        modRight=modSound=null;
        boolean portrait=modPort==1;
        View toggle=MenuUi.iconButton(this,modQuick?R.drawable.ic_keyboard:R.drawable.ic_menu,
                modQuick?"Вернуть клавиши":"Быстрые действия",()->{
                    Ui.buzz(this);
                    modsOff();
                    modQuick=!modQuick;
                    layoutMods();
                });
        addMod(modTop,toggle);
        if(modQuick || !portrait){
            modTop.addView(modScroll,new LinearLayout.LayoutParams(0,-2,portrait?6f:1f));
        }
        if(modQuick){
            List<PanelPrefs.Action> actions=PanelPrefs.actions(store.str(PanelPrefs.ITEMS));
            actions.remove(PanelPrefs.Action.KEYBOARD); // Свернуть можно отдельной кнопкой.
            actions.add(PanelPrefs.Action.MENU);
            for(PanelPrefs.Action action:actions){
                LinearLayout button=MenuUi.iconButton(this,action.icon,action.label,()->{
                    Ui.buzz(this);
                    quickAction(action);
                });
                drawModAction(button,action.icon,false);
                if(action==PanelPrefs.Action.SOUND)modSound=button;
                if(action==PanelPrefs.Action.RIGHT)modRight=button;
                addMod(modRow,button);
            }
            updateModActions();
        } else if(portrait){
            for(int i:new int[]{0,1,2,3,5,4}) addMod(modTop,modKeys.get(i));
        } else {
            for(int i:new int[]{0,1,2,3,4,5,11,6,7,8,9,10}) addMod(modRow,modKeys.get(i));
        }
        modBar.addView(modTop,new LinearLayout.LayoutParams(-1,-2));
        if(portrait){
            for(int i:new int[]{11,6,7,8,9,10,12}) addMod(modBottom,modKeys.get(i));
            modBar.addView(modBottom,new LinearLayout.LayoutParams(-1,-2));
        } else {
            addMod(modTop,modKeys.get(12));
        }
    }

    private void addMod(LinearLayout row,View key) {
        boolean fit=modPort==1 && row!=modRow;
        int m=Ui.dp(this,2), size=Ui.dp(this,44);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(fit?0:size,size,fit||row==modRow?1f:0f);
        lp.setMargins(m,m,m,m);
        row.addView(key,lp);
    }

    private void updateModActions(){
        if(modSound!=null){
            modSound.setContentDescription(soundOn?"Звук включён":"Звук выключен");
            drawModAction(modSound,soundOn?R.drawable.ic_volume:R.drawable.ic_volume_off,soundOn);
        }
        if(modRight!=null)drawModAction(modRight,R.drawable.ic_mouse,rightArmed);
    }
    private void drawModAction(LinearLayout button,int icon,boolean active){
        button.setSelected(active);
        button.getChildAt(0).setBackground(Ui.icon(this,icon,active?Ui.ACCENT_TEXT:Ui.TEXT,Ui.dp(this,22)));
        int r=Ui.dp(this,10);
        button.setBackground(Ui.press(Ui.round(active?Ui.ACCENT_DIM:Ui.SURFACE2,r),r));
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (modBar != null) {placeMods();root.post(()->{fitPanel();refreshControls(false);});}
    }

    private TextView modKey(String s, Runnable r) {
        TextView t = Ui.text(this, s, 15, Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(1);
        t.setClickable(true);
        t.setAutoSizeTextTypeUniformWithConfiguration(10,14,1,TypedValue.COMPLEX_UNIT_SP);
        t.setOnClickListener(v -> { Ui.buzz(this); r.run(); });
        float rr = Ui.dp(this, 10);
        t.setBackground(Ui.press(Ui.round(Ui.SURFACE2, rr), rr));
        modKeys.add(t);
        return t;
    }

    /** Стрелка — значком Tabler: символ «←» в 15sp тоньше полужирных «Ctrl» и «Tab» и сидит ниже их. */
    private void arrowKey(int icon, String name, int vk) {
        FrameLayout f = new FrameLayout(this);
        float rr = Ui.dp(this, 10);
        f.setBackground(Ui.press(Ui.round(Ui.SURFACE2, rr), rr));
        View ic = new View(this);
        ic.setBackground(Ui.icon(this, icon, Ui.TEXT, Ui.dp(this, 20)));
        f.addView(ic, new FrameLayout.LayoutParams(Ui.dp(this, 20), Ui.dp(this, 20), Gravity.CENTER));
        f.setContentDescription(name);
        f.setClickable(true);
        f.setOnClickListener(v -> { Ui.buzz(this); key(vk); });
        modKeys.add(f);
    }

    private void drawMods() {
        for (int k = 0; k < 4; k++) {
            if (modBtns[k] == null) continue;
            float rr = Ui.dp(this, 10);
            modBtns[k].setBackground(Ui.press(Ui.round(mods[k] ? Ui.ACCENT : Ui.SURFACE2, rr), rr));
            modBtns[k].setTextColor(mods[k] ? 0xFFFFFFFF : Ui.TEXT);
        }
    }

    private void modsOff() {
        boolean any = false;
        for (int k = 0; k < 4; k++) { any |= mods[k]; mods[k] = false; }
        if (any) ui.post(this::drawMods);
    }

    private boolean anyMod() { return mods[0] || mods[1] || mods[2] || mods[3]; }

    // ---------- ввод с клавиатуры ----------

    private void typeText(String s) {
        if (!anyMod()) {
            // Вставка из буфера клавиатуры бывает длинной, а компьютер рвёт канал ввода на
            // сообщении больше 16 КБ (буква кириллицы в %XX — 6 байт). Режем по 500 символов,
            // не разрывая пару суррогатов (эмодзи).
            for (int i = 0; i < s.length(); ) {
                int e = Math.min(s.length(), i + 500);
                if (e < s.length() && Character.isHighSurrogate(s.charAt(e - 1))) e--;
                cmd("c=t&s=" + Http.enc(s.substring(i, e)));
                i = e;
            }
            return;
        }
        // Залип Ctrl/Alt/Win: буква — это сочетание клавиш, а не текст.
        String m = takeMods();
        for (int i = 0; i < s.length(); i++) {
            int vk = Keys.vkOfChar(s.charAt(i));
            if (vk != 0) cmd("c=v&k=" + vk + "&m=" + m);
            else cmd("c=t&s=" + Http.enc(String.valueOf(s.charAt(i))));
            m = "";
        }
    }

    private void key(int vk) { cmd("c=v&k=" + vk + "&m=" + takeMods()); }

    private void showKb() {
        hideGestureHint();
        kbWanted = true;
        if(modQuick){
            modQuick=false;
            layoutMods();
        }
        modBar.setTranslationY(-Math.max(barBottom,kbHeight));
        modBar.setVisibility(View.VISIBLE);
        refreshControls(false);
        keys.requestFocus();
        keys.post(this::kbShowNow);
        // Своё поле — не EditText: на части телефонов клавиатура не успевает «привязаться»
        // к нему к первой просьбе и молча не открывается. Через полсекунды просим ещё раз.
        ui.postDelayed(() -> { if (kbWanted && kbHeight == 0) kbShowNow(); }, 500);
    }

    /** Явная просьба (флаг 0), а не SHOW_IMPLICIT: неявную клавиатура вправе проигнорировать. */
    private void kbShowNow() {
        if(!kbWanted || isFinishing() || isDestroyed())return;
        if (!keys.hasFocus()) keys.requestFocus();
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.showSoftInput(keys, 0);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) c.show(WindowInsets.Type.ime());
        }
    }

    private void hideKb() {
        finishTyping();
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(keys.getWindowToken(), 0);
        keys.clearFocus();
        if(kbHeight==0)updateTypingViewport();
    }

    private void finishTyping(){
        kbWanted = false;
        modsOff();
        modBar.setVisibility(View.GONE);
        refreshControls(false);
    }

    private void updateTypingViewport(){
        if(root.getWidth()==0 || root.getHeight()==0)return;
        int bottom=kbWanted ? Math.max(barBottom,kbHeight)+modBar.getHeight() : kbHeight;
        stage.setViewport(root.getWidth(),Math.max(1,root.getHeight()-bottom));
    }

    private void onKeyboardHeight(int kb) {
        boolean opened = kb > 0 && kbHeight == 0;
        boolean closed = kb == 0 && kbHeight > 0;
        boolean changed = kb != kbHeight;
        kbHeight = kb;
        modBar.setTranslationY(-Math.max(barBottom,kb));
        if(!changed)return;
        if(closed && kbWanted){
            // Системная кнопка или жест скрытия клавиатуры.
            finishTyping();
            keys.clearFocus();
        } else refreshControls(false);
        root.post(() -> {
            updateTypingViewport();
            if (opened && kbHeight>0) stage.panToCursor();
        });
    }

    // ---------- панель ----------

    private void openPanel() {
        hideGestureHint();
        if(stripStyle()!=PanelPrefs.BUTTON){openMore();return;}
        padHid=false;
        quickOpen=true;
        more.setVisibility(View.GONE);
        fitPanel();
        // Рабочий стол вокруг быстрых действий остаётся доступным для ввода.
        veil.setVisibility(View.GONE);
        refreshControls(false);
    }
    private void openMore() { openPage(""); }
    private void openPage(String name) {
        hideGestureHint();
        if(kbWanted)hideKb();
        padHid=false;
        currentPage=name;
        LinearLayout content=pages.get(name);
        if(content==null){closePanels();return;}
        if("Панель и быстрые действия".equals(name) && content.getChildCount()==0)
            PanelPrefs.editor(content,store,this::fitPanel);
        if("Качество видео".equals(name)){onZoomChanged();drawQuality();}
        pageTitle.setText(name.isEmpty()?"Трансляция":name);
        pageBack.setVisibility(name.isEmpty()?View.GONE:View.VISIBLE);
        pageTitle.setPadding(name.isEmpty()?Ui.dp(this,12):0,0,0,0);
        moreScroll.removeAllViews();
        moreScroll.addView(content,new ScrollView.LayoutParams(-1,-2));
        moreScroll.scrollTo(0,0);
        veil.setVisibility(View.VISIBLE);
        if(more.getVisibility()!=View.VISIBLE)slideIn(more);
        refreshControls(false);
        ui.removeCallbacks(qLive);
        if(qAdvOpen && "Качество видео".equals(name))qLive.run();
    }
    private void closePanels() {
        padHid=false;
        // При возврате из «Ещё» не теряем открытую сетку. Крестик самой сетки и Назад сворачивают её.
        quickOpen=quickOpen && more.getVisibility()==View.VISIBLE && stripStyle()==PanelPrefs.BUTTON && !touchOn;
        currentPage="";
        more.animate().cancel();
        more.setVisibility(View.GONE);
        more.setTranslationY(0);
        veil.setVisibility(View.GONE);
        ui.removeCallbacks(qLive);
        fitPanel();
        refreshControls(!quickOpen);
    }

    private void slideIn(View v) {
        v.setVisibility(View.VISIBLE);
        v.setTranslationY(Ui.dp(this, 80));
        v.setAlpha(0f);
        v.animate().translationY(0).alpha(1f).setDuration(160).start();
    }

    private void onBack() {
        if (kbWanted) hideKb();
        else if (more.getVisibility()==View.VISIBLE && !currentPage.isEmpty()) openMore();
        else if (more.getVisibility()==View.VISIBLE || quickOpen) closePanels();
        else if (touch != null && touch.editing()) touch.endEdit();     // Назад в редакторе кнопок — как «Готово»
        else if (touch != null && touch.coaching()) touch.endCoach();   // и под подсказкой — закрыть её
        else openPanel();
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { onBack(); }

    private void askDisconnect() {
        new MenuDialog(this, R.drawable.ic_disconnect, "Отключиться от ПК?")
                .message("Трансляция и управление компьютером «" + pcName + "» остановятся. Войти снова можно из списка.")
                .destructive("Отключиться", this::finish).close("Остаться").open();
    }

    // ---------- звук ----------

    private void toggleSound() {
        soundOn = !soundOn;
        store.putBool("snd", soundOn);
        if (soundOn) startSound();
        else stopSound();
        drawSound();
        tip(soundOn ? "Звук включён" : "Звук выключен");
    }

    // У одного сеанса звук можно выключить и включить заново. Сверяем
    // владельца и при публикации дорожки, и в отложенных сообщениях.
    private final Object soundLock = new Object();
    private volatile AudioLink.Sink soundOwner;

    private void startSound() {
        Session s = session;
        if (s == null || audio != null) return;
        AudioLink.Sink owner = new AudioLink.Sink() {
            @Override public void onConfig(int rate, int ch) {
                AudioOut old;
                synchronized (soundLock) {
                    if (soundOwner != this || s != session) return;
                    old = aout;
                    aout = null;
                }
                if (old != null) old.close();
                AudioOut n = new AudioOut(rate, ch, s.audioHistory, s.url(), s.networkGeneration());
                if (!n.start()) {
                    ui.post(() -> {
                        if (soundOwner == this && s == session && aout == null)
                            tip("Звук не включился: телефон не раскодировал Opus");
                    });
                    return;
                }
                synchronized (soundLock) {
                    if (soundOwner == this && s == session) {
                        aout = n;
                        return;
                    }
                }
                n.close();
            }

            @Override public void onOpus(long ts, byte[] b, int off, int len) {
                AudioOut o = aout;
                if (o != null && soundOwner == this && s == session) o.feed(ts, b, off, len);
            }

            @Override public void onOff() {
                ui.post(() -> {
                    if (soundOwner != this || s != session) return;
                    soundOn = false;
                    store.putBool("snd", false);
                    stopSound();
                    drawSound();
                    tip("На компьютере звук выключен");
                });
            }
        };
        AudioLink a = new AudioLink(s, owner);
        soundOwner = owner;
        audio = a;
        s.add(a);
    }

    private void stopSound() {
        AudioLink a = audio;
        audio = null;
        AudioOut o;
        synchronized (soundLock) {
            soundOwner = null;
            o = aout;
            aout = null;
        }
        Session s = session;
        if (a != null) {
            if (s != null) s.remove(a);
            else a.stop();
        }
        if (o != null) o.close();
    }

    // ---------- микрофон ----------

    /**
     * Круглая кнопка «Микрофон» — того же вида и размера, что кнопка панели.
     * Одним пальцем здесь три действия, различаем их так:
     *  - палец ушёл дальше системного порога касания (touch slop), а кнопка не
     *    закреплена — это перетаскивание: микрофон не трогаем, а начатую в «держи»
     *    речь гасим;
     *  - «нажал — вкл/выкл»: отпустил, не сдвинув, — переключить;
     *  - «держи, чтобы говорить»: держит дольше тапа (tap timeout, ~100 мс) и не
     *    сдвигает — говорим, отпустил — замолчали. Не с первого касания: иначе
     *    каждое перетаскивание на миг включало бы микрофон на компьютере, а там это
     *    ещё и переключает микрофон Windows по умолчанию. Закреплённую кнопку не
     *    сдвинуть — ждать незачем, говорим сразу.
     */
    private void buildMic() {
        FrameLayout f = new FrameLayout(this);
        int size = Ui.dp(this, 52);
        View ic = new View(this);
        f.addView(ic, new FrameLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24), Gravity.CENTER));
        micFabIcon = ic;
        f.setElevation(Ui.dp(this, 4));
        root.addView(f, new FrameLayout.LayoutParams(size, size));
        micFab = f;
        f.setVisibility(micFabShown() ? View.VISIBLE : View.GONE);
        drawMic();
        // Место — как у кнопки панели и вместе с ней (spot, layoutFabs).
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        final float[] st = new float[4];
        final boolean[] drag = new boolean[1];
        final boolean[] talking = new boolean[1];
        final Runnable talk = () -> {
            if (micStart()) {
                talking[0] = true;
                Ui.buzz(this);
            }
        };
        f.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    st[0] = e.getRawX();
                    st[1] = e.getRawY();
                    st[2] = v.getX();
                    st[3] = v.getY();
                    drag[0] = false;
                    talking[0] = false;
                    if (micHold && !micOn && hasMicPerm()) {
                        if (micLock) talk.run();
                        else ui.postDelayed(talk, ViewConfiguration.getTapTimeout());
                    }
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - st[0], dy = e.getRawY() - st[1];
                    if (!drag[0] && !micLock && Math.hypot(dx, dy) > slop) {
                        drag[0] = true;
                        ui.removeCallbacks(talk);
                        if (talking[0]) {
                            talking[0] = false;
                            micOff();
                        }
                    }
                    if (drag[0]) {
                        v.setX(clamp(st[2] + dx, 0, root.getWidth() - v.getWidth()));
                        v.setY(clamp(st[3] + dy, 0, floorY() - v.getHeight()));
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    ui.removeCallbacks(talk);
                    if (drag[0]) {
                        saveSpot(v, "mic");
                        layoutFabs(false);
                    }
                    else if (micHold) {
                        if (talking[0]) {
                            talking[0] = false;
                            micOff();
                        } else if (!hasMicPerm()) askMic();
                        else if (micOn) micOff();      // включили строкой в меню — кнопка выключает
                        else tip("Держи кнопку, пока говоришь");
                    } else {
                        Ui.buzz(this);
                        toggleMic();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    // Палец увела система (окно разрешения, жест «назад») — молчим.
                    ui.removeCallbacks(talk);
                    if (talking[0]) {
                        talking[0] = false;
                        micOff();
                    }
                    return true;
                default:
                    return true;
            }
        });
    }

    /** «Ещё» → «Микрофон». Настройки не закрывают панель — видно, что переключилось. */
    private void buildMicRows(LinearLayout items) {
        section(items, "Микрофон", true);
        // Кнопка «в меню» — включать и выключать здесь. Строка всегда переключатель:
        // держать палец на пункте прокручиваемого списка ненадёжно, да и панель закрывает экран.
        micRow = row(items, R.drawable.ic_mic, "", Ui.TEXT, () -> {
            toggleMic();
            closePanels();
        });
        micPlaceSeg = segBlock(items, 20, R.drawable.ic_mic_button, "Кнопка микрофона", new String[] { "На экране", "В меню" },
                new String[] { "Кнопка микрофона — на экране, её можно перетащить", "Кнопка микрофона — здесь, в «Ещё»" },
                micMenu ? 1 : 0, k -> { if ((k == 1) != micMenu) toggleMicPlace(); });
        micLockRow = row(items, R.drawable.ic_lock, "Закрепить кнопку", Ui.TEXT, this::toggleMicLock);
        micModeSeg = segBlock(items, 20, R.drawable.ic_finger, "Как включать микрофон", new String[] { "Нажал — включён", "Пока держу" },
                new String[] { "Нажал — микрофон включён, нажал ещё раз — выключен", "Держи кнопку — компьютер слышит, отпустил — нет" },
                micHold ? 1 : 0, k -> { if ((k == 1) != micHold) toggleMicMode(); });
        // Волны, а не динамик: динамик уже у «Звука» на панели.
        micEchoRow = row(items, R.drawable.ic_echo, "Подавлять эхо", Ui.TEXT, this::toggleMicEcho);
        drawMic();
    }

    private GradientDrawable micBg(boolean on) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(on ? Ui.ACCENT : 0xCC22252B);
        bg.setStroke(Ui.dp(this, 1), 0x33FFFFFF);
        return bg;
    }

    /** Переключатель справа от пункта — как у «Обновлять автоматически». */
    private void drawToggle(TextView t, int icon, String label, boolean on) {
        if (t == null) return;
        t.setCompoundDrawablesRelative(Ui.icon(this, icon, Ui.TEXT, Ui.dp(this, 24)), null, Ui.sw(this, on), null);
        t.setContentDescription(label + ": " + (on ? "включено" : "выключено"));
    }

    private void drawMic() {
        if(kbWanted || kbHeight>0)refreshControls(false);
        // Заглушённый системой — не синий и перечёркнутый: компьютер его не слышит.
        boolean live = micOn && !micBusy;
        if (micFab != null) {
            micFab.setBackground(micBg(live));
            micFabIcon.setBackground(Ui.icon(this, live ? R.drawable.ic_mic : R.drawable.ic_mic_off,
                    live ? 0xFFFFFFFF : Ui.TEXT, Ui.dp(this, 24)));
            micFab.setContentDescription(!micOn ? "Микрофон выключен"
                    : micBusy ? "Микрофон занят другим приложением" : "Микрофон включён");
        }
        if (micRow == null) return;
        micRow.setText(!micOn ? "Микрофон: выключен" : micBusy ? "Микрофон: занят другим приложением" : "Микрофон: включён");
        drawToggle(micRow, R.drawable.ic_mic, "Микрофон", micOn);
        micRow.setVisibility(micMenu || touchOn ? View.VISIBLE : View.GONE);
        micPlaceSeg.accept(micMenu ? 1 : 0);
        drawToggle(micLockRow, R.drawable.ic_lock, "Закрепить кнопку", micLock);
        micModeSeg.accept(micHold ? 1 : 0);
        drawToggle(micEchoRow, R.drawable.ic_echo, "Подавлять эхо", micEcho);
    }

    private void toggleMic() {
        if (micOn) micOff();
        else if (micStart()) tip("Микрофон включён — компьютер тебя слышит");
    }

    /**
     * Включить: разрешение → канал /wsm (при первом включении) → запись.
     * «on» уходит раньше записи, чтобы первые 20 мс не выбросились как «выключено».
     */
    private boolean micStart() {
        if (micOn) return true;
        if (!hasMicPerm()) {
            askMic();
            return false;
        }
        Session s = session;
        if (s == null) return false;
        MicLink l = mic;
        if (l == null) {
            l = new MicLink(s, micSink);
            mic = l;
            s.add(l);
        }
        l.on();
        MicIn in = new MicIn(l, micEcho, micBusyCb);
        micBusy = false;
        if (!in.start()) {
            l.off();
            tip("Микрофон телефона не включился — возможно, его занял звонок или другое приложение");
            return false;
        }
        micIn = in;
        micOn = true;
        drawMic();
        ui.removeCallbacks(micSilent);
        ui.postDelayed(micSilent, 4000);
        return true;
    }

    private void micOff() {
        if (!micOn) return;
        micOn = false;
        micBusy = false;
        ui.removeCallbacks(micSilent);
        MicIn in = micIn;
        micIn = null;
        if (in != null) in.stop();
        MicLink l = mic;
        if (l != null) l.off();
        drawMic();
    }

    /** Конец просмотра: запись стоп, канал закрыть (без «off» — компьютер поймёт по разрыву). */
    private void stopMic() {
        micOn = false;
        micBusy = false;
        ui.removeCallbacks(micSilent);
        MicIn in = micIn;
        micIn = null;
        if (in != null) in.stop();
        MicLink l = mic;
        mic = null;
        Session s = session;
        if (l != null) {
            if (s != null) s.remove(l);
            else l.stop();
        }
        drawMic();
    }

    /**
     * Включили, а компьютер за 4 с так и не ответил «ok» — скорее всего, программа
     * на нём старая и /wsm не знает. Молча «говорить в пустоту» хуже, чем сказать.
     */
    private final Runnable micSilent = () -> {
        MicLink l = mic;
        if (micOn && l != null && !l.okSeen) tip("Компьютер не отвечает на микрофон — возможно, программа на нём старая, обнови её");
    };

    /**
     * Т-19: система заглушила запись или вернула. Кнопка перестаёт гореть, подсказка
     * говорит почему; вернула — снова горит. Старая запись (переоткрыли) не в счёт.
     */
    private final MicIn.Busy micBusyCb = (in, s) -> ui.post(() -> {
        if (in != micIn || !micOn || micBusy == s) return;
        micBusy = s;
        Zhurnal.w(s ? "микрофон: система заглушила запись (звонок или другое приложение пишет звук) — компьютер слышит тишину"
                : "микрофон: система вернула запись — голос снова идёт");
        drawMic();
        tip(s ? "Микрофон занят другим приложением или звонком — компьютер слышит тишину"
                : "Микрофон снова работает — компьютер тебя слышит");
    });

    private final MicLink.Sink micSink = new MicLink.Sink() {
        @Override public void onOk() { }

        @Override public void onNoCable() {
            ui.post(() -> {
                micOff();
                tip("На компьютере нет виртуального микрофона — нажми «Установить» в окне программы");
            });
        }

        @Override public void onTaken() {
            ui.post(() -> {
                micOff();
                tip("Микрофон перешёл на другое устройство");
            });
        }
    };

    /** Подсказки нет: то же написано пояснением под выбором. */
    private void toggleMicPlace() {
        micMenu = !micMenu;
        store.putBool("micmenu", micMenu);
        drawMic();
    }

    private void toggleMicLock() {
        micLock = !micLock;
        store.putBool("miclock", micLock);
        drawMic();
        tip(micLock ? "Кнопка микрофона закреплена — случайно не сдвинется" : "Кнопку микрофона можно перетащить пальцем");
    }

    private void toggleMicMode() {
        micHold = !micHold;
        store.putBool("michold", micHold);
        // В «держи» микрофон живёт, только пока палец на кнопке, — включённый с прошлого режима гасим.
        if (micHold) micOff();
        drawMic();
    }

    private void toggleMicEcho() {
        micEcho = !micEcho;
        store.putBool("micecho", micEcho);
        // Источник записи задаётся при открытии — включённый микрофон переоткрываем.
        MicIn old = micIn;
        MicLink l = mic;
        if (micOn && old != null && l != null) {
            old.stop();
            micBusy = false;
            MicIn in = new MicIn(l, micEcho, micBusyCb);
            if (in.start()) micIn = in;
            else {
                micIn = null;
                micOff();
            }
        }
        drawMic();
        tip(micEcho ? "Эхо подавляется: компьютер не услышит сам себя из динамика" : "Звук с микрофона идёт как есть, без обработки");
    }

    private String micStat() {
        if (!micOn) return "\nМикрофон: выключен";
        StringBuilder b = new StringBuilder("\nМикрофон: включён, 16 кГц");
        MicLink l = mic;
        if (l != null && !l.isUp()) b.append(", нет связи");
        if (micBusy) b.append(", занят другим приложением (тишина)");
        MicIn in = micIn;
        if (in != null && !in.fx.isEmpty()) b.append(", подавление: ").append(in.fx);
        if (l != null && l.drops > 0) b.append(", потеряно ").append(l.drops);
        return b.toString();
    }

    private boolean hasMicPerm() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void askMic() {
        requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, REQ_MIC);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code != REQ_MIC) return;
        if (res.length == 0 || res[0] != PackageManager.PERMISSION_GRANTED) {
            // Т-23: после «Больше не спрашивать» (или второго отказа на Android 11+) система
            // окно больше не показывает и сразу отвечает отказом — вернуть разрешение можно
            // только в настройках приложения. Туда и ведём кнопкой, а не «не получится».
            if (res.length > 0 && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                Zhurnal.w("микрофон: разрешение запрещено насовсем — предлагаю открыть настройки приложения");
                micPermSettings();
            } else {
                Zhurnal.w("микрофон: разрешение не дали");
                tip("Без разрешения на микрофон не получится");
            }
            return;
        }
        // Нажал — хотел включить, включаем. В «держи» палец уже отпущен — только подсказка.
        if (micHold && !micMenu) tip("Готово — теперь держи кнопку и говори");
        else toggleMic();
    }

    /** Разрешение на микрофон запрещено насовсем — путь к нему в настройках приложения. */
    private void micPermSettings() {
        new MenuDialog(this, R.drawable.ic_mic, "Нужен доступ к микрофону")
                .message("Открой «Разрешения» → «Микрофон» и разреши доступ во время использования. "
                        + "Вернись в трансляцию и снова нажми кнопку микрофона.")
                .primary("Открыть настройки", () -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())));
                    } catch (RuntimeException e) {
                        Zhurnal.w("микрофон: настройки приложения не открылись — " + e);
                        tip("В настройках телефона открой «Приложения» → «Компьютер рядом»");
                    }
                }).close("Отмена").open();
    }

    // ---------- геймпад ----------

    /**
     * Кнопки геймпада забираем все, кроме кнопки Xbox: иначе Android сам сделал бы из B
     * «назад», а из A — нажатие на то, что в фокусе. Клавиши телефона и клавиатуры — как раньше.
     */
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (!Gamepad.isPadKey(e)) return super.dispatchKeyEvent(e);
        pad.use(e.getDevice());
        pad.key(e);
        padInput(e.getAction() == KeyEvent.ACTION_DOWN);
        return true;
    }

    /** Стики, курки и крестовина-ось. Забираем, чтобы Android не превратил стик в стрелки. */
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (!Gamepad.isPadMotion(e)) return super.dispatchGenericMotionEvent(e);
        pad.use(e.getDevice());
        pad.motion(e);
        padInput(pad.deliberate());
        return true;
    }

    /**
     * Касание экрана возвращает круглые кнопки, спрятанные геймпадом. Не сразу, а следующим
     * шагом: само касание идёт на картинку, как обычно, а не в кнопку, вдруг оказавшуюся под пальцем.
     */
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (padHid && e.getActionMasked() == MotionEvent.ACTION_DOWN) ui.post(this::padShowFabs);
        return super.dispatchTouchEvent(e);
    }

    /**
     * Ввод с геймпада. Состояние уходит, только если поменялось. Взялись за геймпад всерьёз
     * (нажали, повели стик) — прячем круглые кнопки: в игре они лежат поверх картинки.
     */
    private void padInput(boolean deliberate) {
        padSend();
        if (!deliberate) return;
        if (!padSeen) {
            padSeen = true;
            drawPadRow();
        }
        if (!quickOpen && (fab.getVisibility()==View.VISIBLE || panel.getVisibility()==View.VISIBLE)
                && more.getVisibility() != View.VISIBLE) {
            padHid = true;
            panel.setVisibility(View.GONE);
            fab.setVisibility(View.GONE);
            micFab.setVisibility(View.GONE);
        }
    }

    private void padShowFabs() {
        if (!padHid) return;
        padHid=false;
        refreshControls(false);
    }

    private void padRelease() {
        pad.reset();
        pad.rumble(0, 0);
        touch.releaseAll();
        touch.rumble(0, 0);
        if ((!padSeen && !touchSeen) || Arrays.equals(padLast, Gamepad.NEUTRAL)) return;
        padLast = Gamepad.NEUTRAL;
        InputLink in = input;
        if (in != null) in.pad(Gamepad.NEUTRAL);
    }

    /** Следим, не отключился ли геймпад, — только пока просмотр на экране. */
    private void listenPads(boolean on) {
        InputManager im = getSystemService(InputManager.class);
        if (im == null) return;
        if (!on) {
            if (padDevices != null) im.unregisterInputDeviceListener(padDevices);
            padDevices = null;
            return;
        }
        if (padDevices != null) return;
        padDevices = new InputManager.InputDeviceListener() {
            @Override public void onInputDeviceAdded(int id) { }

            @Override public void onInputDeviceChanged(int id) { }

            @Override public void onInputDeviceRemoved(int id) {
                if (id != pad.deviceId()) return;
                padRelease();
                pad.forget();
                // Играть больше нечем — кнопки обратно, касаться экрана ради них не нужно.
                padShowFabs();
            }
        };
        im.registerInputDeviceListener(padDevices, ui);
    }

    /**
     * Компьютер сообщил режим (B2). Подсказка — когда режим сменился, а геймпад в деле, и
     * всегда в ответ на «Сменить»: человек ждёт ответа, даже если режим остался прежним.
     */
    private void padModeChanged(int mode, boolean auto) {
        ui.removeCallbacks(padNoAnswer);
        boolean changed = mode != padMode;
        boolean known = padMode >= 0;
        padMode = mode;
        drawPadRow();
        if ((changed || !auto) && (known || padSeen)) tip(padModeName() + (auto ? " — автоматически" : ""));
    }

    private String padModeName() {
        return padMode == 1 ? "Геймпад: режим игры" : padMode == 0 ? "Геймпад: режим мыши" : "Геймпад: режим игры / мыши";
    }

    private void drawPadRow() {
        if (padRow == null) return;
        String nm = padModeName();
        ((TextView) padRow.getChildAt(1)).setText(nm);
        padRow.setContentDescription(nm + ", сменить");
        padRow.setVisibility(padSeen ? View.VISIBLE : View.GONE);
    }

    /** «Ещё» → «Геймпад: режим …». Лист закрываем: ответ компьютера — подсказкой внизу, под листом её не видно. */
    private void padToggle() {
        InputLink in = input;
        if (in == null || !in.isUp()) {
            tip("Нет связи с компьютером");
            return;
        }
        in.padToggle();
        closePanels();
        ui.removeCallbacks(padNoAnswer);
        ui.postDelayed(padNoAnswer, 2000);
    }

    // Программа на компьютере старше геймпада молча пропускает просьбу — скажем, в чём дело.
    private final Runnable padNoAnswer = () -> tip("Компьютер не ответил — возможно, программу на нём пора обновить");

    private String padStat() {
        String t = touchOn ? "\nСенсорный геймпад: " + touch.layoutName() + ", руль — " + STEER_NAMES[steerMode()].toLowerCase(Locale.ROOT) : "";
        String n = pad.name();
        if (!padSeen || n.isEmpty()) return t;
        return "\nГеймпад: " + n + (padMode == 1 ? ", режим игры" : padMode == 0 ? ", режим мыши" : "") + t;
    }

    /**
     * Кадр на компьютер — только если поменялся. Геймпад в руке и сенсорный складываются
     * в один (Gamepad.merge): Xbox на компьютере один.
     */
    private void padSend() {
        byte[] f = pad.frame();
        if (touchLive) f = Gamepad.merge(f, touch.frame());
        if (Arrays.equals(f, padLast)) return;
        padLast = f;
        InputLink in = input;
        if (in != null) in.pad(f);
    }

    // ---------- сенсорный геймпад ----------

    private void buildTouch() {
        touch = new TouchPad(this, new TouchPad.Host() {
            @Override public void onPadState() { padSend(); }

            @Override public void onPadLayout() { layoutFabs(false); }

            @Override public void onRecenter() {
                tilt.recenter();
                tip("Руль выровнен");
            }

            @Override public void onSettings() { touchSettings(); }

            @Override public String loadPlaces(String key) { return store.str("tp_places:" + key); }

            @Override public void savePlaces(String key, String json) { store.putStr("tp_places:" + key, json); }

            @Override public void onEditReset() {
                new MenuDialog(ViewActivity.this, R.drawable.ic_move, "Сбросить расположение?")
                        .message("Кнопки вернутся на исходные места и примут прежний размер. Скрытые кнопки появятся снова.")
                        .destructive("Сбросить", () -> touch.resetPlaces()).close("Отмена").open();
            }

            @Override public void onEditDone() {
                plaque.setAlpha(1f);
                tip("Расположение кнопок сохранено");
            }

            @Override public void onCoachDone() {
                store.putBool("tp_coach", true);
                plaque.setAlpha(1f);
            }
        });
        touch.setVisibility(touchOn ? View.VISIBLE : View.GONE);
        // Сразу над картинкой: всё остальное (круглая кнопка, панель, «Ещё») — поверх слоя
        // и нажимается как раньше, а мимо них касание забирает слой, и в мышь оно не уходит.
        root.addView(touch, new FrameLayout.LayoutParams(-1, -1));
        tilt = new Tilt(this, lx -> touch.setTilt(lx));
        tilt.setLock(TP_LOCKS[tpLock]);
        touch.setSteerMode(steerMode());
        touch.setTravel(TP_TRAVELS[tpTravel]);
        touch.setPedalFull(tpPedal == 1);
        applyLook();
    }

    // Размер и прозрачность кнопок сенсорного геймпада (его слово 06.10.2026:
    // «кнопки занимают весь экран»). По умолчанию — средние и полупрозрачные.
    private static final float[] TP_SIZES = { 0.6f, 0.75f, 1f };
    private static final float[] TP_OPS = { 0.7f, 0.45f, 0.25f };

    private void applyLook() {
        int sz = (int) Math.max(0, Math.min(2, store.lnum("tp_size", 1)));
        int op = (int) Math.max(0, Math.min(2, store.lnum("tp_op", 1)));
        touch.setLook(TP_SIZES[sz], TP_OPS[op]);
    }

    /** Плашка «Подключаюсь» при сенсорном геймпаде — под верхним рядом кнопок и дугой руля, а не на них. */
    private void placePlaque() { plaque.setTranslationY(touchOn ? Ui.dp(this, 112) : 0); }

    static final String[] STEER_NAMES = { "Наклон", "Ползунок", "Кнопки" };

    /** Чем рулить на самом деле: выбрал наклон, а в телефоне нечем его мерить, — ползунком. */
    private int steerMode() { return tpSteer == TouchPad.TILT && !tilt.usable() ? TouchPad.SLIDE : tpSteer; }

    /** Круглая кнопка микрофона: на экране, если не убрана в меню и не мешает сенсорному геймпаду. */
    private boolean micFabShown() { return !micMenu && !touchOn; }

    /** «Ещё» → «Сенсорный геймпад». Лист закрываем — сразу видно кнопки. */
    private void toggleTouch() {
        touchOn = !touchOn;
        store.putBool("touchpad", touchOn);
        drawMic();
        drawToggle(touchRow, R.drawable.ic_gamepad, "Сенсорный геймпад", touchOn);
        touch.setVisibility(touchOn ? View.VISIBLE : View.GONE);
        // Боком, пока он на экране; выключили — как повернёт сам человек.
        setRequestedOrientation(touchOn ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        closePanels();
        placePlaque();
        touchSync();
        // В первый раз вместо подсказки внизу — подсказка поверх слоя (touchSync).
        if (touchOn && store.bool("tp_coach", false)) tip(STEER_NOTES[steerMode()]);
    }

    /**
     * Привести всё к тому, включён ли слой и впереди ли окно: наклон, B4, отпускание.
     * Убрали или свернули — «убран» (B4 0) и следом кадр «всё отпущено»: очередь канала
     * отправит их в этом порядке.
     */
    private void touchSync() {
        if (touch == null) return;
        boolean live = touchOn && resumed;
        // Слой убрали или свернули посреди правки — сохраняем, а не оставляем кнопки «в правке».
        if (!live) touch.endEdit();
        touch.setSteerMode(steerMode());
        // Наклон включается заново, когда слой включили или вернулись в приложение, — и
        // руль сам выравнивается по тому, как держат телефон сейчас (Tilt.start).
        if (live && steerMode() == TouchPad.TILT) tilt.start();
        else tilt.stop();
        // Первый раз — подсказка, где руль, газ, тормоз и настройки.
        if (live && !touch.coaching() && !touch.editing() && !store.bool("tp_coach", false)) {
            touch.showCoach();
            plaque.setAlpha(0f);
        }
        if (live == touchLive) return;
        touchLive = live;
        InputLink in = input;
        if (live) {
            touchSeen = true;
            if (in != null) in.padGame(true);
            return;
        }
        touch.releaseAll();
        touch.rumble(0, 0);
        if (in != null) in.padGame(false);
        // Кадр шлём, даже если ничего не держали: «всё отпущено» после B4 0 обещано компьютеру.
        padLast = pad.frame();
        if (in != null) in.pad(padLast);
    }

    // Пояснения к способам руля: и под выбором в настройках, и подсказкой при включении слоя.
    static final String[] STEER_NOTES = {
            "Наклоняй телефон, как руль. Коснись дуги наверху — руль выровняется",
            "Веди пальцем влево и вправо слева на экране: где коснулся, там центр",
            "Держи ‹ или › слева внизу — руль поворачивает плавно" };

    /**
     * Шестерёнка на слое. Группами, как настройки управления в гонках (Real Racing 3, CarX):
     * «Руль» — чем рулить и его чуткость (показана только та, что к нему относится: полный
     * поворот у наклона, ход у ползунка), «Педали», «Вид» (размер и прозрачность),
     * «Расположение» (редактор кнопок и подсказка по управлению).
     */
    private void touchSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, Ui.dp(this, 4), 0, 0);
        MenuDialog dialog = new MenuDialog(this, R.drawable.ic_gamepad, "Сенсорный геймпад");

        final IntConsumer[] steerSeg = new IntConsumer[1], lockSeg = new IntConsumer[1], travelSeg = new IntConsumer[1];
        String[] notes = STEER_NOTES.clone();
        if (!tilt.usable()) notes[0] = "В этом телефоне нет датчика наклона — руль работает ползунком";
        final View[] sens = new View[2];
        steerSeg[0] = segBlock(box, 0, R.drawable.ic_steering_wheel, "Чем рулить", STEER_NAMES, notes,
                tpSteer, k -> {
                    tpSteer = k;
                    store.putLong("tp_steer", k);
                    steerSeg[0].accept(k);
                    showSens(sens);
                    touchSync();
                });
        lockSeg[0] = segBlock(box, 0, R.drawable.ic_settings, "Полный поворот при наклоне",
                new String[] { "20°", "30°", "40°", "50°" },
                new String[] { "Очень чутко: хватает лёгкого наклона", "Обычно", "Спокойнее: наклонять нужно сильнее",
                        "Плавно: для точной езды" },
                tpLock, k -> {
                    tpLock = k;
                    store.putLong("tp_lock", k);
                    tilt.setLock(TP_LOCKS[k]);
                    lockSeg[0].accept(k);
                });
        sens[0] = box.getChildAt(box.getChildCount() - 1);
        travelSeg[0] = segBlock(box, 0, R.drawable.ic_settings, "Ход ползунка",
                new String[] { "Короткий", "Средний", "Длинный" },
                new String[] { "До упора — чуть-чуть пальцем", "Обычно", "Точнее: вести пальцем дальше" },
                tpTravel, k -> {
                    tpTravel = k;
                    store.putLong("tp_travel", k);
                    touch.setTravel(TP_TRAVELS[k]);
                    travelSeg[0].accept(k);
                });
        sens[1] = box.getChildAt(box.getChildCount() - 1);
        showSens(sens);

        MenuUi.section(box, "Педали");
        final IntConsumer[] pedalSeg = new IntConsumer[1];
        pedalSeg[0] = segBlock(box, 0, R.drawable.ic_chevrons_up, "Газ и тормоз", new String[] { "Плавно", "До упора" },
                new String[] { "Веди палец вверх, чтобы нажать сильнее. В верхней половине педаль нажата до упора.",
                        "Любое касание — педаль до упора" },
                tpPedal, k -> {
                    tpPedal = k;
                    store.putLong("tp_pedal", k);
                    touch.setPedalFull(k == 1);
                    pedalSeg[0].accept(k);
                });

        MenuUi.section(box, "Вид");
        final IntConsumer[] sizeSeg = new IntConsumer[1], opSeg = new IntConsumer[1];
        sizeSeg[0] = segBlock(box, 0, R.drawable.ic_maximize, "Размер кнопок",
                new String[] { "Мелкие", "Средние", "Крупные" },
                new String[] { "Меньше всего закрывают игру", "Обычно", "Проще попадать пальцем" },
                (int) store.lnum("tp_size", 1), k -> {
                    store.putLong("tp_size", k);
                    sizeSeg[0].accept(k);
                    applyLook();
                });
        opSeg[0] = segBlock(box, 0, R.drawable.ic_settings, "Прозрачность кнопок",
                new String[] { "Слабая", "Средняя", "Сильная" },
                new String[] { "Кнопки хорошо видны", "Игру видно сквозь кнопки", "Кнопки почти незаметны, пока их не трогаешь" },
                (int) store.lnum("tp_op", 1), k -> {
                    store.putLong("tp_op", k);
                    opSeg[0].accept(k);
                    applyLook();
                });

        MenuUi.section(box, "Расположение");
        LinearLayout layout = MenuUi.card(box);
        MenuUi.row(layout, R.drawable.ic_move, "Изменить расположение кнопок", () -> {
            dialog.dismiss();
            touch.startEdit();
            // Плашка «Подключаюсь» висит как раз над верхней панелью редактора — на время правки прячем.
            plaque.setAlpha(0f);
            tip("Перетаскивай кнопки пальцем. Нажми на кнопку — появятся размер и «Скрыть»");
        });
        MenuUi.row(layout, R.drawable.ic_help, "Подсказка по управлению", () -> {
            dialog.dismiss();
            touch.showCoach();
            plaque.setAlpha(0f);
        });
        dialog.content(box).close("Готово").open();
    }

    /**
     * F1–F12 и звук компьютера. Окно не закрывается после нажатия: в игре жмут
     * F5, потом F9, громкость — несколько раз подряд. Залипшие Ctrl/Alt/Shift
     * из строки над клавиатурой действуют и здесь (Shift+F5 и т. п.).
     */
    private void showFKeys() {
        LinearLayout box = MenuUi.column(this);
        for (int r = 0; r < 3; r++) {
            LinearLayout line = new LinearLayout(this);
            for (int c = 0; c < 4; c++) {
                final int n = r * 4 + c + 1;
                fkBtn(line, "F" + n, () -> key(111 + n));
            }
            box.addView(line, new LinearLayout.LayoutParams(-1, -2));
        }
        MenuUi.section(box, "Звук и воспроизведение");
        LinearLayout vol = new LinearLayout(this);
        fkBtn(vol, "Тише", () -> cmd("c=v&k=174&m="));
        fkBtn(vol, "Без звука", () -> cmd("c=v&k=173&m="));
        fkBtn(vol, "Громче", () -> cmd("c=v&k=175&m="));
        box.addView(vol, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout med = new LinearLayout(this);
        fkBtn(med, "Назад", () -> cmd("c=v&k=177&m="));
        fkBtn(med, "Пауза", () -> cmd("c=v&k=179&m="));
        fkBtn(med, "Дальше", () -> cmd("c=v&k=176&m="));
        box.addView(med, new LinearLayout.LayoutParams(-1, -2));
        new MenuDialog(this, R.drawable.ic_keyboard, "Клавиши ПК").content(box).close("Готово").open();
    }

    private void fkBtn(LinearLayout into, String label, Runnable r) {
        TextView b = Ui.button(this, label, false);
        b.setPadding(Ui.dp(this, 2), Ui.dp(this, 4), Ui.dp(this, 2), Ui.dp(this, 4));
        b.setMinHeight(Ui.dp(this, 48));
        b.setMaxLines(label.startsWith("F") ? 1 : 2);
        b.setHorizontallyScrolling(false);
        b.setAutoSizeTextTypeUniformWithConfiguration(12, 15, 1, TypedValue.COMPLEX_UNIT_SP);
        b.setOnClickListener(v -> { Ui.buzz(this); r.run(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
        int m = Ui.dp(this, 3);
        lp.setMargins(m, m, m, m);
        into.addView(b, lp);
    }

    /** Текст из буфера телефона — в буфер компьютера. Окно на экране, поэтому Android буфер даёт. */
    private void clipToPc() {
        android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
        CharSequence t = null;
        try {
            android.content.ClipData cd = cm == null ? null : cm.getPrimaryClip();
            if (cd != null && cd.getItemCount() > 0) t = cd.getItemAt(0).coerceToText(this);
        } catch (RuntimeException ignored) { }
        if (t == null || t.length() == 0) { tip("В буфере телефона нет текста"); return; }
        final String text = t.toString();
        Session s = session;
        if (s == null || s.waitingLan()) return;
        final Url u = s.url();
        new Thread(() -> {
            String msg;
            try { Api.clipSet(u, token, text); msg = "Текст на компьютере — вставь там Ctrl+V"; }
            catch (IOException e) { msg = "Не отправилось: " + e.getMessage(); }
            final String m2 = msg;
            ui.post(() -> tip(m2));
        }).start();
    }

    /** Текст из буфера компьютера — в буфер телефона. */
    private void clipFromPc() {
        Session s = session;
        if (s == null || s.waitingLan()) return;
        final Url u = s.url();
        new Thread(() -> {
            String t = null, err = null;
            try { t = Api.clipGet(u, token); } catch (IOException e) { err = e.getMessage(); }
            final String text = t, e2 = err;
            ui.post(() -> {
                if (e2 != null) { tip("Не получилось: " + e2); return; }
                if (text == null || text.isEmpty()) { tip("В буфере компьютера нет текста"); return; }
                android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
                if (cm == null) return;
                android.content.ClipData cd = android.content.ClipData.newPlainText("Компьютер", text);
                // В буфере компьютера бывает пароль: Android 13+ тогда не показывает текст
                // во всплывающем превью, а клавиатура не предлагает его в подсказках (Т-14).
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    android.os.PersistableBundle ex = new android.os.PersistableBundle();
                    ex.putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true);
                    cd.getDescription().setExtras(ex);
                }
                cm.setPrimaryClip(cd);
                tip("Текст с компьютера скопирован на телефон");
            });
        }).start();
    }

    /** Чуткость — только для выбранного руля: у кнопок своей нет. */
    private void showSens(View[] sens) {
        int m = steerMode();
        sens[0].setVisibility(m == TouchPad.TILT ? View.VISIBLE : View.GONE);
        sens[1].setVisibility(m == TouchPad.SLIDE ? View.VISIBLE : View.GONE);
    }

    // ---------- плашки ----------

    // Текст плашки без строки причины и сама строка (plaqueWhy).
    private String plaqueMain = "", plaqueWhyText = "";

    private void showPlaque(String s, boolean bad) {
        plaqueMain = s;
        plaqueWhyText = "";
        plaque.setText(s);
        plaque.setTextColor(bad ? 0xFFFFB4AE : Ui.TEXT);
        plaque.setVisibility(View.VISIBLE);
    }

    private void hidePlaque() { plaque.setVisibility(View.GONE); }

    private final Runnable tipHide = () -> tipView.animate().alpha(0f).setDuration(250)
            .withEndAction(() -> tipView.setVisibility(View.GONE)).start();

    private void tip(String s) {
        tipView.setText(s);
        tipView.animate().cancel();
        tipView.setAlpha(1f);
        tipView.setVisibility(View.VISIBLE);
        ui.removeCallbacks(tipHide);
        ui.postDelayed(tipHide, Math.min(4500, 1200 + s.length() * 45));
    }

    // Все жесты Stage.onTouchEvent, в словах страницы («касание», «правый щелчок»). Без
    // «удержи и веди» не догадаться, как сдвинуть окно или выделить текст. Прокрутка и щипок —
    // разными строками: вместе строка не влезала в ширину и рвалась после «щипок —».
    private final Runnable hintHide = () -> hint.animate().alpha(0f).setDuration(250)
            .withEndAction(() -> hint.setVisibility(View.GONE)).start();

    private void hideGestureHint() {
        ui.removeCallbacks(hintHide);
        hint.animate().cancel();
        hint.setVisibility(View.GONE);
    }

    private void gestureGuide() {
        hideGestureHint();
        LinearLayout guide = MenuUi.column(this);
        MenuUi.gestures(guide);
        new MenuDialog(this, R.drawable.ic_finger, "Жесты").content(guide).close("Готово").open();
    }

    private void showGestures() {
        if (kbWanted || quickOpen || more.getVisibility() == View.VISIBLE || touchOn) return;
        hint.animate().cancel();
        hint.setAlpha(1f);
        hint.setVisibility(View.VISIBLE);
        store.putBool("gestures", true);
        ui.removeCallbacks(hintHide);
        ui.postDelayed(hintHide, 8000);
    }

    // ---------- статистика ----------

    private long lastT, lastDecoded, lastFrames, lastBytes, lastPk;
    // Режим проверки: свои «прошлые» значения — статистика на экране считает свои.
    private Diag diag;
    private boolean diagOn;
    private TextView diagRow;
    private long dT, dDec, dFrames, dBytes, dPk, dUnder, dTrims, dDrops, dFlush, dSkip, dReset;
    private int dStarve;
    private VideoLink dVideo;
    private boolean dCable;
    private volatile Map<String, Object> lastStat;
    private volatile long lastStatAt;

    /**
     * Режим проверки: строка за секунду (Diag). Видео — пришло/показано кадров, кбит/с,
     * самая долгая пауза между кадрами; звук — пакетов/с, запас, провалы (опустел),
     * подрезано, потеряно (декодер не успевал); запрос → новый кадр, если был замер.
     */
    private void diagSecond(long now, VideoLink v, AudioLink a) {
        Diag d = diag;
        if (d == null) return;
        long fr = v != null ? v.frames : 0, by = v != null ? v.bytes : 0, pk = a != null ? a.packets : 0;
        long decd = dec.decoded, sk = dec.skipped, rs = dec.resets;
        AudioOut o = aout;
        long un = o != null ? o.underruns : 0, tr = o != null ? o.trims : 0, dr = o != null ? o.drops : 0, fl = o != null ? o.flushes : 0;
        if (dT > 0) {
            double sec = Math.max(0.001, (now - dT) / 1000.0);
            StringBuilder b = new StringBuilder();
            b.append("видео ").append(Math.round(Math.max(0, fr - dFrames) / sec)).append("/").append(Math.round(Math.max(0, decd - dDec) / sec))
                    .append("к/с ").append(Math.round(Math.max(0, by - dBytes) * 8 / sec / 1000)).append("кбит/с");
            if (v != null) {
                b.append(v.takeGaps());
                // Сторож картинки (П-9) переоткрыл канал: 20 с без кадров при живом канале.
                if (v != dVideo) { dVideo = v; dStarve = 0; }
                if (v.starves > dStarve) b.append(" СТОРОЖ: видеоканал переоткрыт, кадров не было");
                dStarve = v.starves;
            }
            if (sk > dSkip) b.append(" пропущено ").append(sk - dSkip);
            if (rs > dReset) b.append(" СБРОС декодера");
            b.append(' ').append(dec.kind);
            if (dec.smoothMs > 0) b.append(" плавн ").append(dec.smoothMs).append("мс");
            if (a != null) {
                b.append(" | звук ").append(Math.round(Math.max(0, pk - dPk) / sec)).append("п/с");
                if (o != null) {
                    b.append(' ').append(o.diag());
                    if (un > dUnder) b.append(" ПРОВАЛ×").append(un - dUnder);
                    if (tr > dTrims) b.append(" подрезано ").append(tr - dTrims);
                    if (dr > dDrops) b.append(" ПОТЕРЯНО ").append(dr - dDrops);
                    if (fl > dFlush) b.append(" СБРОС очереди");
                }
            } else b.append(" | звук выкл");
            InputLink controls = input;
            if (controls != null) b.append(controls.takeTiming());
            int fresh = v == null ? -1 : v.frameMs(true);
            if (fresh >= 0) b.append(" | запрос→кадр ").append(fresh).append("мс");
            Session s = session;
            if (s != null && s.networkGeneration() > 0) {
                b.append(" | после смены сети ").append(s.networkGeneration());
                b.append(" ввод ").append(input != null && input.isUp() ? "+" : "−");
                b.append(" видео ").append(v != null && v.isUp() ? "+" : "−");
                if (a != null) b.append(" звук ").append(a.isUp() ? "+" : "−");
            }
            d.add(b.toString());
            if (s != null && s.cableRefused() && !dCable) {
                dCable = true;
                d.add("КАБЕЛЬ: отказ (401) — перешёл на другой адрес, пропуск не стёрт");
            }
            if (s != null && !s.waitingLan()) d.maybeSend(s.url(), token, "Android " + Build.VERSION.RELEASE + ", приложение "
                    + Updater.myCode(this) + ", качество «" + active().name() + "» (" + (atHome ? "дома" : "в дороге")
                    + ", " + active().save() + "), декодер " + dec.codecName);
        }
        dT = now;
        dFrames = fr;
        dBytes = by;
        dPk = pk;
        dDec = decd;
        dSkip = sk;
        dReset = rs;
        dUnder = un;
        dTrims = tr;
        dDrops = dr;
        dFlush = fl;
    }

    private void toggleDiag() {
        diagOn = !diagOn;
        if (input != null) input.diagnostics = diagOn;
        store.putBool(Diag.KEY, diagOn);
        dT = 0;
        drawToggle(diagRow, R.drawable.ic_chart, "Записывать для проверки", diagOn);
        tip(diagOn ? "Цифры о звуке, картинке и сети раз в 10 с уходят на компьютер — для проверки"
                : "Запись для проверки выключена");
    }

    private volatile boolean statBusy;

    private void updateRoute() {
        VideoLink v = video;
        InputLink i = input;
        Url picture = v == null ? null : v.liveAddress();
        Url control = i == null ? null : i.liveAddress();
        String label = RouteLabel.text(picture, control, training, everUp);
        if (label.equals(route)) return;
        route = label;
        Zhurnal.w("Маршрут просмотра — " + label);
    }

    // Вызывается и при выключенных статистике и журнале. Живой USB оставляем в покое.
    private void checkNetwork() {
        Session s = session;
        if (s == null || !WifiNet.changed(this, network) || Net.loop(s.url())) return;
        List<Url> next = Handoff.routes(urls);
        String event = next.isEmpty() ? "жду подписанный ответ ПК" : "открываю каналы заново";
        Zhurnal.w("просмотр: сеть сменилась, " + event);
        if (diagOn && diag != null) diag.add("смена сети — " + event);
        resetProfile();
        s.changeNetwork(next);
        if (!training) {
            probeAt = 0;
            lanLast = null;
            ui.removeCallbacks(lanProbe);
            ui.post(lanProbe);
        }
    }

    private final Runnable statTick = new Runnable() {
        @Override public void run() {
            if (!started) return;
            checkNetwork();
            updateRoute();
            long now = System.currentTimeMillis();
            VideoLink v = video;
            AudioLink a = audio;
            long decd = dec.decoded, frames = v != null ? v.frames : 0, bytes = v != null ? v.bytes : 0;
            long pk = a != null ? a.packets : 0;
            Session activeSession = session;
            if (activeSession != null && activeSession.isUp() && v != null && frames > 0 && upSince > 0) {
                long stable = Net.now() - upSince;
                if (homeKnown && lastStat == null && stable >= 700 && Net.now() >= nextAddressPoll && !statBusy) {
                    nextAddressPoll = Net.now() + 15000;
                    pollStat();
                }
                if (!updChecked && stable >= 4000 && resumed && v.recentFrame()) {
                    updChecked = true;
                    checkUpdate();
                }
                // Смена качества у другого зрителя даёт опорный кадр.
                // Уточняем частоту один раз после смены, даже со скрытой статистикой.
                if (Build.VERSION.SDK_INT >= 30 && resumed && surfaceVideo && v.keys != rateKeys
                        && !statBusy && stable >= 1000 && Net.now() >= nextRatePoll) {
                    rateKeys = v.keys;
                    nextRatePoll = Net.now() + 5000;
                    if (!statsOn && !activeSession.waitingLan()) pollStat();
                }
                if (hasProgress) v.checkProgress();
            }
            if (lastT > 0 && statsOn) {
                double sec = Math.max(0.001, (now - lastT) / 1000.0);
                boolean tl = stage.isTiles();
                long fps = Math.round(((tl ? frames - lastFrames : decd - lastDecoded)) / sec);
                long kbps = Math.round((bytes - lastBytes) * 8 / sec / 1000);
                StringBuilder b = new StringBuilder();
                b.append(RouteLabel.statsLine(route)).append('\n');
                Map<String, Object> st = lastStat;
                String kind = dec.kind;
                b.append(tl ? "Запасной jpeg" : kind.isEmpty() ? "Быстрое видео" : "Быстрое видео " + kind)
                        .append("  ·  ").append(fps).append(" кадров/с");
                if (st != null) b.append(" (шлёт ").append(Json.str(st, "sfps", "?")).append(")");
                b.append("\nПоток ").append(kbps).append(" кбит/с");
                if (st != null) b.append(", потолок ").append(Json.str(st, "kbps", "?"));
                QSet qv = active();
                b.append("\nКачество «").append(qv.name()).append("»: ").append(Math.min(qv.fps, maxFps))
                        .append(" кадров/с, до ").append(qv.kbps).append(" кбит/с");
                if (st != null && Json.num(st, "ew", 0) > 0) b.append(", кадр ").append(Json.num(st, "ew", 0))
                        .append("×").append(Json.num(st, "eh", 0));
                if (dec.smoothMs > 0) b.append("\nПлавность: запас ").append(dec.smoothMs).append(" мс");
                int fresh = v == null ? -1 : v.frameMs(false);
                if (!tl && fresh >= 0) b.append("\nЗапрос → новый кадр ").append(fresh).append(" мс");
                if (st != null) b.append("\nЗадержка ").append(Json.str(st, "lag", "?")).append(" мс, дорога ")
                        .append(Json.str(st, "net", "?")).append(" мс");
                if (v != null) b.append("\nПодтверждено кадров: ").append(v.acks);
                if (!tl && !dec.codecName.isEmpty()) b.append("\nДекодер ").append(dec.codecName)
                        .append(dec.lowLatency ? ", низкая задержка" : "")
                        .append(dec.resets > 0 ? ", сбросов " + dec.resets : "")
                        .append(VideoDec.capH > 0 ? ", не выше " + VideoDec.capH + "p" : "");
                AudioOut o = aout;
                if (a != null) b.append("\nЗвук ").append(Math.round((pk - lastPk) / sec)).append(" пакетов/с")
                        .append(o != null ? ", запас " + o.aheadMs + " мс" : "");
                b.append(micStat());
                b.append(padStat());
                if (st != null) b.append("\nСжимает ").append(Json.str(st, "enc", "?")).append("  ·  экран ")
                        .append(Json.str(st, "sw", "?")).append("×").append(Json.str(st, "sh", "?"));
                Url activeVideo = v == null ? null : v.liveAddress();
                if (activeVideo != null) b.append("\nВидео ").append(activeVideo.shortText());
                stats.setText(b.toString());
                pollStat();
            }
            if (diagOn) diagSecond(now, v, a);
            lastT = now;
            lastDecoded = decd;
            lastFrames = frames;
            lastBytes = bytes;
            lastPk = pk;
            // Ни разу не подключились за 10 с — «Подключаюсь…» без конца ничего не объясняет.
            if (!everUp && connectAt > 0 && now - connectAt > 10000 && plaque.getVisibility() == View.VISIBLE) {
                String m = training
                        ? "Учебный VPS не отвечает. Проверь Wi-Fi и окно «Проверка VPS» на ПК. Пробую снова…"
                        : session != null && !session.url().key.isEmpty()
                        ? "Нет ответа от «" + pcName + "» через VPS. Повторяю подключение…"
                        : "Компьютер «" + pcName + "» не отвечает. Проверь, что программа на нём открыта. Пробую снова…";
                // Каждую секунду заново не ставим — иначе стиралась бы строка причины под плашкой.
                if (!m.equals(plaqueMain)) showPlaque(m, true);
            }
            plaqueWhy(now);
            // Первый кадр пришёл — снимаем «Подключаюсь».
            if (plaque.getVisibility() == View.VISIBLE && session != null && session.isUp()
                    && (decd > 0 || stage.isTiles()) && decMsg == null) hidePlaque();
            ui.postDelayed(this, 1000);
        }
    };

    /**
     * Ответ /stat пришёл с пропуском — отсюда, а не из поиска, берутся свежие адреса
     * компьютера (docs/poisk.md). Прежняя программа их не даёт — ничего не меняется.
     */
    private void readdr(Url via, Map<String, Object> st) {
        Pc p = store.readdr(token, Pc.confirmedLan(via, Json.str(st, "lanurl", "")), Json.str(st, "homeurl", ""));
        if (p == null) return;
        ui.post(() -> {
            lan = p.lan;
            home = p.home;
            // Первый вход мог быть только по LAN. Сохраняем для перехода подтверждённый
            // постоянный адрес из /stat. Pc.order отсекает дубликаты VPS без ключа.
            if (!training && urls.stream().noneMatch(u -> u.tls)) {
                for (Url u : p.order(null)) if (u.tls && !urls.contains(u)) urls.add(u);
            }
        });
    }

    // ---------- адрес в сети по ходу просмотра (Т-7) ----------

    static final int PROBE_EVERY_MS = 30_000, PROBE_DOWN_MS = 10_000, PROBE_LISTEN_MS = 4000;
    private volatile boolean probeBusy;
    private long probeAt, lanLastAt;
    private String lanLast;

    /**
     * Адреса сеанса задаются при входе, а сеть по ходу меняется (Т-7). Смотрим через
     * интернет (https) — раз в 30 с спрашиваем подписанный поиск: вернулся домой — переходим
     * на адрес в сети. Связи нет дольше 10 с (ПК сменил IP, телефон сменил сеть) — тот же
     * вопрос: ПК нашёлся по подписи на другом адресе — переходим на него. Верим только
     * подписи нашим пропуском: ответ без неё назовёт любое устройство в сети (КС-1).
     * Запись в списке не меняем — её адреса меняет только /stat (readdr).
     */
    private final Runnable lanProbe = new Runnable() {
        @Override public void run() {
            if (training) return;
            ui.postDelayed(this, 5000);
            Session s = session;
            if (s == null || probeBusy || token.isEmpty()) return;
            Url cur = s.url();
            if (Net.loop(cur)) return;          // кабель — быстрее не будет
            long now = SystemClock.elapsedRealtime();
            boolean down = s.waitingLan() || (!s.isUp() && downAt != 0
                    && System.currentTimeMillis() - downAt > PROBE_DOWN_MS);
            if (!cur.tls && !down) return;      // уже в сети и связь есть
            if (now - probeAt < (down ? PROBE_DOWN_MS : PROBE_EVERY_MS)) return;
            probeAt = now;
            probeBusy = true;
            final String tok = token;
            final long generation = s.networkGeneration();
            new Thread(() -> {
                String lanNow = null;
                try {
                    lanNow = findSigned(tok);
                    if (!down && lanNow != null && Discovery.direct(Url.parse(lanNow), tok, false) == null)
                        lanNow = null;
                } catch (IOException | RuntimeException e) { lanNow = null; Zhurnal.w("просмотр: сбой поиска по ходу просмотра", e); }
                probeBusy = false;
                final String l = lanNow;
                if (l != null) ui.post(() -> {
                    if (generation == s.networkGeneration()) switchLan(s, l, down);
                });
            }, "ryadom-probe").start();
        }
    };

    /** Адрес в сети компьютера, подписавшего ответ этим пропуском, — или null. Ждёт до 4 с. */
    private static String findSigned(String tok) {
        final String[] hit = { null };
        Discovery d = new Discovery(f -> {
            if (f.signed.contains(tok)) synchronized (hit) {
                if (hit[0] == null) hit[0] = f.lan();
                hit.notifyAll();
            }
        });
        d.tokens = () -> Collections.singletonList(tok);
        try { d.start(); } catch (IOException e) { return null; }
        try {
            synchronized (hit) {
                long end = SystemClock.elapsedRealtime() + PROBE_LISTEN_MS;
                long left;
                while (hit[0] == null && (left = end - SystemClock.elapsedRealtime()) > 0) hit.wait(left);
            }
        } catch (InterruptedException ignored) { }
        d.stop();
        synchronized (hit) { return hit[0]; }
    }

    private void switchLan(Session was, String lanUrl, boolean down) {
        if (training || isFinishing() || session != was) return;
        // Пока шёл поиск после обрыва, каналы могли подняться сами.
        // Для обычного перехода с работающего TLS есть отдельная проверка direct.
        if (down && was.isUp()) return;
        Url l;
        try { l = Url.parse(lanUrl); } catch (IOException e) { return; }
        // Уже на этом адресе — сеанс и так пробует его сам, переоткрывать незачем.
        Url cur = was.url();
        if (cur.equals(l) && !was.waitingLan()) return;
        // Уже переходили сюда, а сеанс ушёл обратно на https (поиск видно, а соединения нет —
        // бывает в гостевых сетях): 10 минут не дёргаем картинку каждые 30 с.
        long now = SystemClock.elapsedRealtime();
        if (!down && lanUrl.equals(lanLast) && now - lanLastAt < 600_000) return;
        lanLast = lanUrl;
        lanLastAt = now;
        Zhurnal.w("просмотр: компьютер подписал ответ на поиск с " + l + (down ? " — связи нет, " : " — сейчас через " + cur + ", ")
                + "перехожу на адрес в сети");
        // Прежние адреса в сети уходят (ПК сменил IP), постоянный и кабель остаются запасными.
        java.util.Iterator<Url> it = urls.iterator();
        while (it.hasNext()) {
            Url u = it.next();
            if (!u.tls && !Net.loop(u)) it.remove();
        }
        urls.add(0, l);
        disconnect();
        connect();
        tip(down ? "Компьютер нашёлся в этой сети — подключаюсь заново" : "Компьютер рядом — картинка пошла по домашней сети");
    }

    private void pollStat() {
        Session s = session;
        if (s == null || s.waitingLan() || statBusy) return;
        statBusy = true;
        final Url u = s.url();
        final long epoch = profileEpoch, gen = s.networkGeneration();
        final int revision = rateRevision;
        new Thread(() -> {
            try {
                Map<String, Object> st = Api.stat(s, u, gen, false);
                if (!sameRoute(s, u, gen, epoch)) return;
                if (lastStat == null) readdr(u, st);
                lastStatAt = Net.now();
                lastStat = st;
                // Общим кодером может управлять ноутбук. fpsw — его настройка,
                // секундные счётчики fps и sfps колеблются даже на ровном потоке.
                long fps = Json.num(st, "fpsw", 0);
                long limit = Json.num(st, "maxfps", maxFps);
                if (fps >= 5 && fps <= 240 && limit >= 5) ui.post(() -> {
                    if (revision != rateRevision || !sameRoute(s, u, gen, epoch)) return;
                    streamFps = (int) Math.min(fps, limit);
                    refreshSurfaceRate();
                });
            } catch (IOException ignored) { }
            finally { statBusy = false; }
        }, "ryadom-stat").start();
    }

    // ---------- обновление ----------

    /** При первом подключении: есть новее — либо молча скачать (обновлять автоматически), либо карточка. */
    private void checkUpdate() {
        Session s = session;
        if (s == null || s.waitingLan()) return;
        final Url u = s.url();
        final boolean auto = Updater.auto(store);
        new Thread(() -> {
            Map<String, Object> info = Updater.check(this, u, token);
            if (info == null) return;
            if (auto) quietDownload(u, info);
            else ui.post(() -> showUpdate(u, info));
        }, "ryadom-update").start();
    }

    /**
     * В фоне. Автообновление: новую версию качаем молча. Ставить посреди просмотра нельзя —
     * установка убивает процесс, — поэтому она встанет, когда выйдешь на список компьютеров
     * (или при следующем запуске). Здесь только отметка в «Ещё».
     */
    private void quietDownload(Url u, Map<String, Object> info) {
        String nm = Json.str(info, "name", "");
        PackageInfo have = Updater.ready(this);
        if (have == null || Updater.code(have) < Json.num(info, "code", 0)) {
            try {
                Updater.download(this, u, token, info, pc -> ui.post(() -> {
                    if (!updBusy) drawUpd("Скачиваю обновление " + nm + "… " + pc + "%", false);
                }));
                have = Updater.ready(this);
            } catch (IOException e) {
                // Тихо: попробуем при следующем подключении.
                ui.post(() -> { if (!updBusy) drawReady(); });
                return;
            }
        }
        final PackageInfo fh = have;
        ui.post(() -> {
            if (fh != null) setReady(fh);
            if (!updBusy) drawReady();
        });
    }

    /** «Проверить обновления»: есть новее — скачать и поставить сразу, человек сам попросил. */
    private void manualUpdate() {
        if (updBusy) return;
        Session s = session;
        if (s == null || s.waitingLan()) { tip("Нет связи с компьютером — обновление берётся с него"); return; }
        if (Updater.busy()) { tip("Обновление уже скачивается — подожди немного"); return; }
        updBusy = true;
        drawUpd("Проверяю…", false);
        final Url u = s.url();
        new Thread(() -> {
            Map<String, Object> info;
            try {
                info = Updater.fetch(this, u, token);
            } catch (IOException e) {
                ui.post(() -> {
                    updBusy = false;
                    drawReady();
                    tip("Не удалось проверить обновления. Попробуй ещё раз");
                });
                return;
            }
            if (info == null) {
                ui.post(() -> {
                    updBusy = false;
                    drawReady();
                    tip("У тебя последняя версия " + Updater.myName(this));
                });
                return;
            }
            getAndInstall(u, info, this::sayBox);
        }, "ryadom-update").start();
    }

    /** В фоне. Скачать, если ещё не скачано, и сразу поставить. say зовётся в главном потоке. */
    private void getAndInstall(Url u, Map<String, Object> info, Consumer<String> say) {
        String nm = Json.str(info, "name", "");
        PackageInfo have = Updater.ready(this);
        if (have == null || Updater.code(have) < Json.num(info, "code", 0)) {
            try {
                Updater.download(this, u, token, info, pc -> ui.post(() -> say.accept("Скачиваю " + nm + "… " + pc + "%")));
                have = Updater.ready(this);
            } catch (IOException e) {
                String m = e.getMessage();
                ui.post(() -> {
                    updBusy = false;
                    say.accept("Не скачалось: " + (m == null ? "связь оборвалась" : m));
                });
                return;
            }
        }
        final PackageInfo fh = have;
        ui.post(() -> {
            if (fh != null) setReady(fh);
            installNow(say);
        });
    }

    /** Поставить скачанное прямо сейчас: процесс закроется, просмотр оборвётся. */
    private void installNow(Consumer<String> say) {
        if (!Updater.canInstall(this)) {
            updBusy = false;
            say.accept("Разреши установку и нажми ещё раз");
            return;
        }
        updBusy = true;
        say.accept("Ставлю обновление — приложение закроется");
        Updater.install(this, err -> {
            if (err == null) {
                installing = true;
                return;
            }
            updBusy = false;
            say.accept("Не поставилось: " + err);
        });
    }

    /** Установщик ответил (отмена или ошибка) или мы вернулись из его окна. */
    private final Runnable updNote = () -> {
        installing = false;
        updBusy = false;
        String e = store.take(Updater.ERR);
        if (!e.isEmpty()) tip("Не обновилось. " + e);
        if (updCardText != null) updCardText.setText(updCardIdle);
        if (!Updater.busy()) drawReady();
    };

    private void setReady(PackageInfo pi) {
        readyCode = Updater.code(pi);
        readyName = Updater.name(pi);
    }

    private void sayBox(String s) { drawUpd(s, readyCode > 0 && !updBusy); }

    private void drawUpd(String s, boolean go) {
        if (updBox == null) return;
        if (s == null) {
            updBox.setVisibility(View.GONE);
            return;
        }
        updText.setText(s);
        updGo.setVisibility(go ? View.VISIBLE : View.GONE);
        updBox.setVisibility(View.VISIBLE);
    }

    /** Отметка про скачанную версию; её нет — отметка скрыта. */
    private void drawReady() {
        if (readyCode <= 0 || readyCode <= Updater.myCode(this)) {
            drawUpd(null, false);
            return;
        }
        boolean later = Updater.auto(store) && store.lnum(Updater.SKIP, 0) != readyCode;
        drawUpd("Готово обновление " + readyName + (later ? " — поставится, когда выйдешь из просмотра" : ""), true);
    }

    private void toggleAuto() {
        boolean on = !Updater.auto(store);
        store.putBool(Updater.AUTO, on);
        drawAuto();
        if (!updBusy && !Updater.busy()) drawReady();
        tip(on ? "Новые версии будут ставиться сами, когда выйдешь из просмотра" : "Новые версии — только по кнопке «Обновить»");
    }

    private void drawAuto() {
        if (updAuto == null) return;
        boolean on = Updater.auto(store);
        updAuto.setCompoundDrawablesRelative(Ui.icon(this, R.drawable.ic_download, Ui.TEXT, Ui.dp(this, 24)), null,
                Ui.sw(this, on), null);
        updAuto.setContentDescription("Обновлять автоматически: " + (on ? "включено" : "выключено"));
    }

    /** Обновлять автоматически выключено — как раньше: карточка «Есть новая версия — Обновить». */
    private void showUpdate(Url u, Map<String, Object> info) {
        if (updCard != null || isFinishing()) return;
        LinearLayout c = MenuUi.column(this);
        int p = Ui.dp(this, 12);
        c.setPadding(p, p, p, p);
        c.setBackground(Ui.round(0xF217191D, Ui.dp(this, 18)));
        c.setElevation(Ui.dp(this, 6));
        String nm = Json.str(info, "name", "");
        updCardIdle = nm.isEmpty() ? "Доступно обновление" : "Доступна версия " + nm;
        LinearLayout head = MenuUi.line(this);
        TextView t = Ui.text(this, updCardIdle, 15, Ui.TEXT, true);
        t.setCompoundDrawablePadding(Ui.dp(this, 10));
        t.setCompoundDrawablesRelative(Ui.icon(this, R.drawable.ic_download, Ui.ACCENT_TEXT, Ui.dp(this, 21)), null, null, null);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        updCardText = t;
        head.addView(MenuUi.iconButton(this, R.drawable.ic_x, "Скрыть обновление", () -> root.removeView(c)));
        c.addView(head, MenuUi.lp(-1, -2));
        TextView go = Ui.button(this, "Обновить", true);
        go.setMinHeight(Ui.dp(this, 46));
        c.addView(go, MenuUi.lp(-1, -2));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = safeT + Ui.dp(this, 12);
        lp.leftMargin = safeL + Ui.dp(this, 16);
        lp.rightMargin = safeR + Ui.dp(this, 16);
        root.addView(c, root.indexOfChild(veil), lp);
        updCard = c;
        go.setOnClickListener(v -> {
            if (updBusy) return;
            updBusy = true;
            t.setText("Скачиваю…");
            new Thread(() -> getAndInstall(u, info, st -> t.setText(st)), "ryadom-download").start();
        });
    }
}
