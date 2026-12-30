package ru.raketo4ka.ryadom;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Layout;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.Animation;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;

import ru.raketo4ka.ryadom.net.Api;
import ru.raketo4ka.ryadom.net.MirrorChoices;
import ru.raketo4ka.ryadom.net.AuthException;
import ru.raketo4ka.ryadom.net.Discovery;
import ru.raketo4ka.ryadom.net.Http;
import ru.raketo4ka.ryadom.net.Json;
import ru.raketo4ka.ryadom.net.KeyMismatchException;
import ru.raketo4ka.ryadom.net.Net;
import ru.raketo4ka.ryadom.net.Pc;
import ru.raketo4ka.ryadom.net.Url;
import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * Первый экран: компьютеры в этой сети (находятся сами) и сохранённые.
 * «Подключиться» — сразу в просмотр, если пропуск есть; нет — экран кода доступа.
 */
public final class MainActivity extends Activity {
    static final int REQ_VIEW = 1;
    private static final int REQ_SCAN = 2;
    private static final long FOUND_TTL = 7000;
    // Сколько ищем в этой сети, прежде чем сказать «не найден». Раньше «Ищу…» висело вечно:
    // не понять, ждать ещё или пора что-то делать. Ответ приходит за 1–2 с, 10 с — с запасом.
    private static final long SEARCH_MS = 10000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Store store;
    private Discovery discovery;
    private LinearLayout computers;
    private String settings = "";
    private boolean mirrorWaiting;
    private long mirrorEpoch;
    private final Runnable mirrorReady = () -> {
        if (!mirrorWaiting) return;
        mirrorWaiting = false;
        if (this.resumed && settings.isEmpty() && this.pinView == null && mirrorEpoch == WifiNet.epoch()) chooseMirror();
    };
    private int savedAttempt;
    private long foundEpoch, searchCycle;
    private boolean launchingViewer;
    private java.util.concurrent.FutureTask<Discovery.Found> warm;
    private String warmLan, warmToken;
    private long warmEpoch;
    private final Map<String, Discovery.Found> found = new LinkedHashMap<>();
    // Когда начали искать (elapsedRealtime) и перерисовка по истечении SEARCH_MS.
    private long searchFrom;
    private final Runnable searchDone = () -> {
        if (found.isEmpty()) Zhurnal.often("поиск пусто", "поиск: за " + SEARCH_MS / 1000 + " с в этой сети никого, сеть: " + Diag.net(this));
        queueRender();
    };

    private FrameLayout root;
    private ScrollView scroll;
    private LinearLayout list;
    // Страница поверх списка — «Код доступа» или «Адрес компьютера»: «Назад» и
    // автообновление обходятся с обеими одинаково.
    private View pinView;
    private boolean renderQueued;
    private OnBackInvokedCallback backCb;
    // Обновление: своя версия, что пишет строка «Проверить обновления» (null — саму надпись),
    // плашка «Обновляюсь», и ушло ли уже установщику.
    private String myName = "", updState;
    private int updColor = Ui.TEXT2;
    private TextView verAction, tipView;
    private View updView;
    private boolean resumed, installing;
    private MenuDialog showDialog;
    // Итог прошлой установки виден над списком, пока его не закроют.
    private String noteText;
    private boolean noteOk;

    /** Куда входим по коду. */
    static final class Target {
        // relay — адрес своего сервера с отпечатком ключа ПК («https://…#k=…»).
        String name = "", lan = "", home = "", relay = "";
        Api.LoginTarget loginTarget;
        boolean trainingOnly() {
            return (saved != null && saved.training) || (loginTarget != null && loginTarget.info.training);
        }
        // Сохранённая запись этого компьютера (как была при нажатии): вход обновляет её,
        // и прежний пропуск уходит только ей. null — компьютер новый, пропуска с собой нет.
        Pc saved;
        // Адрес ввели руками или подтвердили ссылку: по http идём, даже если поиск его не видит.
        boolean typed;

        static Target of(Pc p) {
            Target t = new Target();
            t.name = p.name;
            t.lan = p.lan;
            t.home = p.home;
            t.relay = p.relay;
            t.saved = p;
            return t;
        }

        /**
         * Адрес из ссылки или введённый руками — в своё место: с отпечатком ключа — адрес своего
         * сервера, прочий https — постоянный адрес, http — адрес в сети.
         */
        void at(Url u) {
            if (!u.key.isEmpty()) relay = u.toString();
            else if (u.tls) home = u.toString();
            else lan = u.toString();
        }
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ZhurnalApp.init(this, "список");
        Net.verifier = HttpsURLConnection.getDefaultHostnameVerifier();
        store = new Store(this);
        // Соединения по кабелю (127.0.0.1) — только после метки компьютера (CableReceiver).
        CableReceiver.guard(this);
        // Адреса домашней сети — через Wi-Fi, даже когда по умолчанию мобильная (Т-2).
        WifiNet.start(this);
        myName = Updater.myName(this);
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 20);
        list.setPadding(p, p, p, p);
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        Insets.listen(root, (l, t, r, bt, ime) -> root.setPadding(l, t, r, Math.max(bt, ime)));
        searchFrom = SystemClock.elapsedRealtime();
        render();
        // Восстановление после выгрузки процесса (b != null) — ссылка уже была разобрана.
        if (b == null) handleLink(getIntent());
        AdbWifi.plan(this);
    }

    /**
     * Т-16: тема, крупность шрифта, размер экрана, клавиатура — без пересоздания окна (манифест):
     * раньше набранный код и открытая страница пропадали. Список перерисовываем по новым
     * размерам сами; открытую страницу «Код доступа» или «Адрес» не трогаем — набранное на ней
     * дороже, по новым размерам она соберётся, когда её закроют.
     */
    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        int p = Ui.dp(this, 20);
        list.setPadding(p, p, p, p);
        queueRender();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        savedAttempt++;
        if (showDialog != null) showDialog.dismiss();
        if (!settings.isEmpty()) preferences("");
        setIntent(i);
        handleLink(i);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        launchingViewer = false;
        Updater.onNote = updNote;
        // Вернулись из окна установщика — значит, отменил или не встало (встало бы — процесс бы убили).
        boolean back = installing;
        if (back) {
            installing = false;
            hideUpdating();
        }
        showNotes();
        // Т-21: установщик просил подтверждения, пока приложение было в фоне, — окно сейчас.
        // Вернутся из него — как из окна установщика (installing).
        boolean ask = Updater.askNow(this);
        if (ask) installing = true;
        // Сразу после окна установщика снова не предлагаем: ответ «отменил» мог ещё не дойти.
        if (!back && !ask) scheduleAuto();
        // Не доверяем результату подписанного поиска из предыдущей сети.
        found.clear();
        foundEpoch = WifiNet.epoch();
        beginSearch();
        ui.postDelayed(pruneFound, 2000);
        ui.removeCallbacks(bootHint);
        ui.postDelayed(bootHint, 1500);
    }

    private void beginSearch() {
        cancelMirror();
        if (discovery != null) discovery.stop();
        warm = null;
        final long cycle = ++searchCycle;
        discovery = new Discovery(f -> {
            long net = WifiNet.epoch();
            ui.post(() -> { if (resumed && cycle == searchCycle && net == WifiNet.epoch()) addFound(f); });
        });
        discovery.tokens = store::tokens;
        Zhurnal.often("поиск", "поиск: ищу компьютеры в этой сети, сеть: " + Diag.net(this));
        try { discovery.start(); } catch (IOException e) { Zhurnal.w("поиск: не запустился — " + e.getMessage()); }
        warmLast();
        // Вернулся в список (из просмотра, из другого приложения) — ищем заново и снова
        // честно пишем «Ищу…»: сеть могла смениться.
        searchFrom = SystemClock.elapsedRealtime();
        ui.removeCallbacks(searchDone);
        ui.postDelayed(searchDone, SEARCH_MS);
        queueRender();
    }

    /**
     * Т-22: «Отладка по Wi-Fi сама» включена, а после включения телефона приложение само не
     * запустилось — прошивка не даёт автозапуск. Сказать и отвести в его настройку, иначе
     * компьютер не найдёт телефон по Wi-Fi, пока приложение не откроют, и непонятно почему.
     */
    private final Runnable bootHint = () -> {
        if (!resumed || installing || !settings.isEmpty() || pinView != null || updView != null || showDialog != null) return;
        if (!hasWindowFocus()) {
            retryBootHint = true;
            return;
        }
        if (AdbWifi.bootBlocked(this)) promptAutostart();
    };

    private boolean retryBootHint;
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && resumed && retryBootHint) {
            retryBootHint = false;
            ui.removeCallbacks(bootHint);
            ui.postDelayed(bootHint, 1500);
        }
    }

    private void promptAutostart() {
        MenuDialog prompt = new MenuDialog(this, R.drawable.ic_settings, "Автозапуск после перезагрузки")
                .message("Чтобы ПК находил телефон по Wi-Fi после перезагрузки, разреши автозапуск "
                        + "для приложения «Компьютер рядом». В настройках батареи выбери «Без ограничений».")
                .primary("Открыть настройки", () -> AdbWifi.openAutostart(this))
                .close("Позже")
                .secondary("Не напоминать", () -> {
                    store.commitBool(AdbWifi.NOHINT, true);
                    Zhurnal.w("отладка по Wi-Fi: подсказку про автозапуск попросили больше не показывать");
                }).open();
        if (prompt != null) AdbWifi.markHintShown(this);
    }

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        retryBootHint = false;
        cancelMirror();
        savedAttempt++;
        if (showDialog != null) showDialog.dismiss();
        if (Updater.onNote == updNote) Updater.onNote = null;
        ui.removeCallbacks(autoGo);
        if (!installing) hideUpdating();
        if (discovery != null) discovery.stop();
        discovery = null;
        warm = null;
        warmLan = warmToken = null;
        ui.removeCallbacks(pruneFound);
        ui.removeCallbacks(searchDone);
        ui.removeCallbacks(bootHint);
    }

    /**
     * Ответ на поиск. Сохранённые записи по нему не переписываем (КС-1): имя и адреса
     * в ответе назовёт любое устройство в сети, а адреса записи меняет только /stat
     * с пропуском (ViewActivity.readdr). На каждый круг новая программа отвечает дважды —
     * на прежний запрос без подписи и на новый с подписью: ответ без подписи не повод
     * забыть подпись, сошедшуюся только что.
     */
    private void refreshNetwork() {
        long net = WifiNet.epoch();
        if (foundEpoch != net) { found.clear(); foundEpoch = net; }
    }

    /** Только последний сохранённый ПК и только тот же Wi-Fi. Сам пропуск не передаётся. */
    private void warmLast() {
        if (installing) return;
        for (Pc p : store.pcs()) {
            if (p.training || p.lan.isEmpty() || p.token.isEmpty()) continue;
            final String address = warmLan = p.lan, key = warmToken = p.token;
            final long net = warmEpoch = WifiNet.epoch();
            final Discovery search = discovery;
            warm = new java.util.concurrent.FutureTask<>(() -> {
                try {
                    Url u = Url.parse(address);
                    if (u.tls || !u.privateV4() || !u.key.isEmpty()) return null;
                    java.net.InetAddress peer = java.net.InetAddress.getByName(u.host);
                    if (!WifiNet.onSubnet(peer) || net != WifiNet.epoch()) return null;
                    Discovery.Found hit = Discovery.direct(u, key, false);
                    if (hit == null || !WifiNet.onSubnet(peer) || net != WifiNet.epoch()) return null;
                    ui.post(() -> {
                        if (resumed && search == discovery && net == WifiNet.epoch() && store.tokens().contains(key))
                            addFound(hit);
                    });
                    return hit;
                } catch (IOException | RuntimeException ignored) { return null; }
            });
            new Thread(warm, "ryadom-local").start();
            break;
        }
    }

    private void addFound(Discovery.Found f) {
        refreshNetwork();
        String k = f.ip + ":" + f.port;
        Discovery.Found old = found.get(k);
        if (old != null) {
            if (old.sig) f.sig = true;
            if (f.signed.isEmpty() && f.at - old.sigAt < FOUND_TTL) {
                f.signed = old.signed;
                f.sigAt = old.sigAt;
            }
        }
        found.put(k, f);
        // Ответ приходит раз в 2 с, на каждый круг дважды — в журнал не чаще раза в минуту.
        boolean ok = !f.signed.isEmpty();
        Zhurnal.often("найден " + k + ok, "поиск: найден «" + f.name + "» " + k + ", версия " + f.ver
                + (ok ? ", подпись сошлась" : f.sig ? ", подписан не нашим пропуском" : ", без подписи"));
        // Подпись сошлась — запомнить, что этот компьютер умеет подписывать: ответ без
        // подписи от его адреса больше не засчитается (подставной на месте ПК).
        for (String t : f.signed) store.markSig(t);
        queueRender();
        if (mirrorWaiting && !awaitingOtherPc()) {
            ui.removeCallbacks(mirrorReady);
            mirrorReady.run();
        }
    }

    private final Runnable pruneFound = new Runnable() {
        @Override public void run() {
            long now = Net.now();       // f.at — по монотонным часам (Т-8)
            boolean ch = found.values().removeIf(f -> now - f.at > FOUND_TTL);
            if (ch) queueRender();
            ui.postDelayed(this, 2000);
        }
    };

    private void queueRender() {
        if (renderQueued) return;
        renderQueued = true;
        ui.postDelayed(() -> {
            renderQueued = false;
            if (pinView == null && settings.isEmpty()) render();
        }, 150);
    }

    // ---------- список ----------

    private void render() {
        if (!settings.isEmpty()) return;
        list.removeAllViews();
        MenuUi.title(list, getString(R.string.app_full), null, () -> preferences("Настройки"));
        if (noteText != null) drawNote();
        refreshNetwork();
        List<Pc> saved = store.pcs();
        List<Pc> shownSaved = new ArrayList<>();
        boolean searching = SystemClock.elapsedRealtime() - searchFrom < SEARCH_MS;
        String net = found.isEmpty() ? (searching ? "Ищу компьютеры по Wi-Fi…" : "Поиск по Wi-Fi")
                : "Поиск по Wi-Fi · найдено " + found.size();
        TextView search = Ui.text(this,net,14,Ui.ACCENT_TEXT,true);
        search.setGravity(Gravity.CENTER_VERTICAL);
        search.setMinHeight(Ui.dp(this,48));
        search.setCompoundDrawablePadding(Ui.dp(this,8));
        search.setCompoundDrawablesRelative(Ui.icon(this,R.drawable.ic_wifi,Ui.ACCENT_TEXT,Ui.dp(this,20)),null,
                Ui.icon(this,R.drawable.ic_refresh,Ui.ACCENT_TEXT,Ui.dp(this,19)),null);
        search.setContentDescription(net + ". Обновить поиск");
        search.setFocusable(true);
        search.setOnClickListener(v -> {
            if (!resumed) return;
            refreshNetwork();
            beginSearch();
            tip("Поиск обновлён");
        });
        list.addView(search,MenuUi.lp(-1,-2));
        if (saved.isEmpty()) {
            MenuUi.section(list,"Первое подключение");
            MenuUi.note(list,"На ПК открой «Компьютер рядом» и включи доступ. Отсканируй QR-код из окна программы.");
            MenuUi.gap(list,14);
            TextView scan = Ui.button(this,"Сканировать QR-код",true);
            scan.setCompoundDrawablesRelative(Ui.icon(this,R.drawable.ic_scan_qr,0xffffffff,Ui.dp(this,22)),null,null,null);
            scan.setOnClickListener(v->scanPc());
            list.addView(scan,MenuUi.lp(-1,-2));
            MenuUi.gap(list,10);
            TextView enter = Ui.button(this,"Ввести адрес вручную",false);
            enter.setOnClickListener(v->askAddress());
            list.addView(enter,MenuUi.lp(-1,-2));
        }
        if (!saved.isEmpty() || !found.isEmpty()) MenuUi.section(list,saved.isEmpty()?"В этой сети":"Компьютеры");
        computers=MenuUi.card(list);
        // Сначала подтверждённые ответы. Чужой ответ по старому адресу не получает пропуск.
        Map<Discovery.Found, Pc> mineOf = new HashMap<>();
        for (Discovery.Found f : found.values())
            for (Pc x : saved) if (!shownSaved.contains(x) && x.mine(f)) { mineOf.put(f, x); shownSaved.add(x); break; }
        for (Discovery.Found f : found.values()) {
            Pc s = mineOf.get(f);
            if (s == null) {
                // Т-12: на адресе сохранённого ПК отвечает новая программа, но подписывает не
                // нашим пропуском (сменили код, ПК забыл телефон) или пропуска уже нет. Скорее
                // всего, это он, — одна карточка «войти заново», а не «новый» плюс «не найден».
                // Но он не подтвердился: прежний пропуск ему не шлём, вход — как к новому
                // (КС-1, КС-2); запись обновится по адресу при входе (Store.put).
                // Только подписанный ответ: без подписи на адресе ПК, который умеет подписывать, —
                // уже не он (подставной), и такой ответ по-прежнему идёт отдельной карточкой.
                Pc st = null;
                if (f.sig) for (Pc x : saved)
                    if (!shownSaved.contains(x) && !x.lan.isEmpty() && Pc.norm(x.lan).equals(Pc.norm(f.lan()))) { st = x; break; }
                if (st != null) {
                    shownSaved.add(st);
                    final Pc fst = st;
                    // Имя — то, что назвал сам ответивший: подпись не нашим пропуском не
                    // доказывает, что это наш ПК, и его имя чужому адресу не даём (как Т-13).
                    String nm = !f.name.isEmpty() ? f.name : f.ip;
                    String again = !st.name.isEmpty() && !st.name.equals(nm)
                            ? "похоже на «" + st.name + "» — нужно войти заново" : "в этой сети — нужно войти заново";
                    card(nm, f.ip, again, Ui.OK, () -> {
                        Zhurnal.w("вход заново: «" + nm + "» " + f.lan() + " — подпись не нашим пропуском, вход как к новому");
                        Target t = new Target();
                        t.name = nm;
                        t.lan = f.lan();
                        enter(t, null);
                    }, () -> askRemove(fst));
                    continue;
                }
            }
            final Pc sv = s;
            String name = s != null && !s.name.isEmpty() ? s.name : f.name;
            card(name, f.ip + ":" + f.port, sv == null ? "Новый · по Wi-Fi" : "Доступен по Wi-Fi", Ui.OK, () -> {
                if (sv != null && !sv.token.isEmpty())
                    connect(sv, f.signed.contains(sv.token) && Net.now() - f.sigAt < FOUND_TTL ? f.lan() : null);
                else if (sv != null) {
                    Target t = Target.of(sv);
                    t.lan = f.lan();
                    enter(t, null);
                } else {
                    // Незнакомый компьютер — новая запись. Постоянный адрес из ответа на
                    // поиск в неё не берём: его назовёт любой, а пропуск потом ушёл бы на
                    // чужой https. Он придёт в /stat уже с пропуском (ViewActivity.readdr).
                    Target t = new Target();
                    t.name = name;
                    t.lan = f.lan();
                    enter(t, null);
                }
            }, sv == null ? null : () -> askRemove(sv),
                    sv != null && !sv.token.isEmpty() ? () -> mirrorSpecific(sv) : null, sv == null ? 0 : sv.lastConnection,
                    sv==null||sv.token.isEmpty()?null:()->openExchange(sv));
        }

        List<Pc> rest = new ArrayList<>();
        for (Pc x : saved) if (!shownSaved.contains(x)) rest.add(x);
        if (!rest.isEmpty()) {

            // «Показать мой экран» и здесь (23.11): с VPN, который не пускает в домашнюю сеть,
            // поиск компьютер не находит — просьба тогда идёт через постоянный адрес. Только
            // когда телефон в Wi-Fi: экран компьютер всё равно берёт по домашней сети.
            boolean wifiNow = !WifiNet.ownV4().isEmpty();
            for (Pc x : rest) {
                // Из интернета — постоянный адрес или свой сервер (труба на VPS).
                boolean far = !x.home.isEmpty() || !x.relay.isEmpty();
                String addr = shortAddr(!x.home.isEmpty() ? x.home : !x.relay.isEmpty() ? x.relay : x.lan);
                String st = x.training ? "Только через учебный VPS" : far ? "Через интернет" : "Сохранён · по Wi-Fi";
                card(x.name.isEmpty() ? addr : x.name, addr, st, Ui.TEXT2, () -> {
                    if (x.token.isEmpty()) enter(Target.of(x), null);
                    else connect(x, null);
                }, () -> askRemove(x), !x.training && !x.token.isEmpty() && far && wifiNow ? () -> showMine(x, null) : null, x.training ? 0 : x.lastConnection,
                        x.token.isEmpty()?null:()->openExchange(x));
            }
        }

        if (!saved.isEmpty()) {
            MenuUi.note(list,"Нажми на компьютер, чтобы подключиться.");
            MenuUi.gap(list,10);
            TextView send = Ui.button(this,"Показать экран телефона на ПК",false);
            send.setTextSize(15);
            send.setTextColor(Ui.ACCENT_TEXT);
            send.setCompoundDrawablePadding(Ui.dp(this,8));
            send.setCompoundDrawablesRelative(Ui.icon(this,R.drawable.ic_phone,Ui.ACCENT_TEXT,Ui.dp(this,22)),null,null,null);
            float r=Ui.dp(this,15);
            send.setBackground(Ui.press(Ui.round(Ui.ACCENT_DIM,r),r));
            send.setOnClickListener(v->startMirror());
            list.addView(send,MenuUi.lp(-1,-2));
            MenuUi.section(list,"Добавить компьютер");
            LinearLayout add=MenuUi.card(list);
            MenuUi.row(add,R.drawable.ic_scan_qr,"Сканировать QR-код",this::scanPc);
            MenuUi.row(add,R.drawable.ic_globe,"Ввести адрес вручную",this::askAddress);
        }
    }

    private void scanPc() {
        cancelMirror();
        startActivityForResult(new Intent(this,QrScanActivity.class),REQ_SCAN);
    }

    private void cancelMirror() {
        mirrorWaiting=false;
        ui.removeCallbacks(mirrorReady);
    }

    private List<MirrorChoices.Target> targets(){
        refreshNetwork();
        return MirrorChoices.current(store.pcs(),found.values(),Net.now(),FOUND_TTL);
    }

    // Если связанный ПК один, не ждём окончания поиска. При нескольких
    // оставляем короткое время на второй ответ, чтобы не выбрать более быстрый ПК за пользователя.
    private boolean awaitingOtherPc() {
        List<MirrorChoices.Target> hits=targets();
        if(hits.size()>=2)return false;
        for(Pc pc:store.pcs()){
            if(pc.training || pc.token.isEmpty()) continue;
            if(hits.isEmpty() || !hits.get(0).pc.token.equals(pc.token)) return true;
        }
        return false;
    }

    private void startMirror() {
        if (!resumed || mirrorWaiting || showDialog!=null || installing || authBusy) return;
        savedAttempt++;
        if (WifiNet.ownV4().isEmpty()) { tip("Подключи телефон к Wi-Fi компьютера"); return; }
        // Не отправлять на первый ответивший ПК, пока приходит первая партия ответов.
        long wait=1300-(SystemClock.elapsedRealtime()-searchFrom);
        if(wait>0 && awaitingOtherPc()){
            mirrorWaiting=true;
            mirrorEpoch=WifiNet.epoch();
            tip("Проверяю компьютеры по Wi-Fi…");
            ui.postDelayed(mirrorReady,wait);
        } else chooseMirror();
    }

    private void chooseMirror(){
        List<MirrorChoices.Target> hits=targets();
        if(hits.size()==1) {
            mirrorSpecific(hits.get(0).pc);
            return;
        }
        if(hits.isEmpty()){
            new MenuDialog(this, R.drawable.ic_wifi, "Нет доступных компьютеров")
                    .message("Подключи телефон и ПК к одной сети Wi-Fi и включи доступ на ПК. "
                            + "Если компьютер уже сохранён, открой его меню. Для первого входа отсканируй QR-код.")
                    .primary("Искать снова", () -> { beginSearch(); startMirror(); })
                    .secondary("Сканировать QR-код", this::scanPc).close("Закрыть").open();
            return;
        }
        long network=foundEpoch;
        LinearLayout content=MenuUi.column(this);
        LinearLayout choices=MenuUi.card(content);
        MenuDialog dialog=actionsDialog(R.drawable.ic_phone,"Где показать экран телефона?",content,"Отмена");
        for(MirrorChoices.Target hit:hits){
            String name=hit.pc.name.isEmpty()?hit.hit.name:hit.pc.name;
            if(name.isEmpty())name="Компьютер";
            String label=name+"\n"+shortAddr(hit.hit.lan());
            TextView row=MenuUi.row(choices,computerIcon(name),label,()->{
                dialog.dismiss();
                if(network!=WifiNet.epoch()){tip("Сеть изменилась. Выбери компьютер заново.");return;}
                mirrorSpecific(hit.pc);
            });
            android.text.SpannableString lines=new android.text.SpannableString(label);
            lines.setSpan(new android.text.style.ForegroundColorSpan(Ui.TEXT2),name.length()+1,label.length(),0);
            lines.setSpan(new android.text.style.RelativeSizeSpan(.88f),name.length()+1,label.length(),0);
            row.setText(lines);
        }
        dialog.open();
    }

    private MenuDialog actionsDialog(int icon, CharSequence title, LinearLayout content, String close) {
        return new MenuDialog(this, icon, title).content(content).close(close);
    }

    private static int computerIcon(String name) {
        boolean laptop=name.toLowerCase(Locale.ROOT).matches(".*(ноут|laptop|book).*");
        return laptop?R.drawable.ic_laptop:R.drawable.ic_desktop;
    }

    private void mirrorSpecific(Pc expected) {
        cancelMirror();
        if (expected.training || expected.token.isEmpty()) return;
        for (MirrorChoices.Target h:targets()) if (h.pc.token.equals(expected.token)) {
            showMine(h.pc,h.hit.lan());
            return;
        }
        tip("Компьютер уже не отвечает по Wi-Fi. Обнови поиск.");
    }

    private void drawNote() {
        LinearLayout c = MenuUi.line(this);
        int p = Ui.dp(this, 8);
        c.setPadding(Ui.dp(this, 16), p, p, p);
        c.setBackground(Ui.round(Ui.SURFACE, Ui.dp(this, 18)));
        int icon = Ui.dp(this, 22);
        c.addView(MenuUi.icon(this, R.drawable.ic_download, noteOk ? Ui.OK : Ui.DANGER, 22), MenuUi.lp(icon, icon));
        TextView t = Ui.text(this, noteText, 15, Ui.TEXT, false);
        t.setPadding(Ui.dp(this, 12), p, 0, p);
        t.setLineSpacing(0, 1.12f);
        c.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        c.addView(MenuUi.iconButton(this, R.drawable.ic_x, "Скрыть результат обновления", () -> {
            noteText = null;
            render();
        }));
        LinearLayout.LayoutParams lp = MenuUi.lp(-1, -2);
        lp.topMargin = lp.bottomMargin = p;
        list.addView(c, lp);
    }

    private void card(String name,String addr,String status,int color,Runnable go,Runnable remove) {
        card(name,addr,status,color,go,remove,null,0,null);
    }
    private void card(String name,String addr,String status,int color,Runnable go,Runnable remove,Runnable show,long connected,Runnable exchange) {
        MenuUi.divider(computers);
        LinearLayout row=MenuUi.line(this);
        int p=Ui.dp(this,14),sz=Ui.dp(this,44);
        LinearLayout item=MenuUi.line(this);
        item.setPadding(p,p,0,p);
        item.setMinimumHeight(Ui.dp(this,76));
        LinearLayout badge=MenuUi.line(this);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(Ui.round(Ui.ACCENT_DIM,Ui.dp(this,14)));
        int icon=computerIcon(name);
        int d=Ui.dp(this,25);
        badge.addView(MenuUi.icon(this,icon,Ui.ACCENT_TEXT,25),MenuUi.lp(d,d));
        item.addView(badge,MenuUi.lp(sz,sz));
        LinearLayout words=MenuUi.column(this);
        words.setPadding(Ui.dp(this,12),0,0,0);
        TextView title=Ui.text(this,name.isEmpty()?addr:name,17,Ui.TEXT,true);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(title);
        TextView sub=Ui.text(this,status,14,Ui.TEXT2,false);
        if (color==Ui.OK) {
            android.graphics.drawable.GradientDrawable dot=Ui.round(Ui.OK,Ui.dp(this,4));
            dot.setBounds(0,0,Ui.dp(this,7),Ui.dp(this,7));
            sub.setCompoundDrawablesRelative(dot,null,null,null);
            sub.setCompoundDrawablePadding(Ui.dp(this,6));
        }
        sub.setPadding(0,Ui.dp(this,3),0,0);
        words.addView(sub);
        item.addView(words,new LinearLayout.LayoutParams(0,-2,1));
        item.setBackground(Ui.press(Ui.round(0,0),0));
        item.setContentDescription("Подключиться · "+title.getText()+", "+status);
        item.setFocusable(true);
        Runnable open=()->{cancelMirror();go.run();};
        item.setOnClickListener(v->open.run());
        row.addView(item,new LinearLayout.LayoutParams(0,-2,1));
        Runnable details=()->{
            cancelMirror();
            String info=status+"\n"+addr+(connected>0?"\nПоследнее подключение · "+
                    new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm",Locale.getDefault()).format(new java.util.Date(connected)):"");
            LinearLayout actions=MenuUi.column(this);
            MenuUi.note(actions,info);
            MenuUi.gap(actions,10);
            LinearLayout buttons=MenuUi.card(actions);
            MenuDialog dialog=actionsDialog(computerIcon(name),title.getText(),actions,"Закрыть");
            MenuUi.row(buttons,R.drawable.ic_desktop,"Подключиться",()->{dialog.dismiss(); open.run();});
            if(exchange!=null)MenuUi.row(buttons,R.drawable.ic_folder,"Файлы",()->{dialog.dismiss();exchange.run();});
            if(show!=null)MenuUi.row(buttons,R.drawable.ic_phone,"Показать мой экран",()->{dialog.dismiss();show.run();});
            if(remove!=null)MenuUi.row(buttons,R.drawable.ic_disconnect,"Убрать из списка",()->{dialog.dismiss();remove.run();}).setTextColor(Ui.DANGER);
            dialog.open();
        };
        row.addView(MenuUi.iconButton(this,R.drawable.ic_dots_v,"О компьютере · "+name,details));
        item.setOnLongClickListener(v->{details.run();return true;});
        if(exchange!=null) {
            row.addView(MenuUi.iconButton(this,R.drawable.ic_folder,"Файлы · "+name,exchange),row.getChildCount()-1);
        }
        computers.addView(row,MenuUi.lp(-1,-2));
    }

    private static String shortAddr(String a) {
        try { return Url.parse(a).shortText(); } catch (IOException e) { return a; }
    }

    private ExchangeSheet fileSheet;
    private void openExchange(Pc p){
        cancelMirror();
        String lan=null;
        for(Discovery.Found f:found.values())
            if(p.mine(f)&&f.signed.contains(p.token)&&Net.now()-f.sigAt<FOUND_TTL){lan=f.lan();break;}
        // Для сохранённого LAN-адреса сначала доказывается владение пропуском
        // со стороны ПК, сам пропуск уходит только внутри закреплённого TLS.
        if(lan==null&&!p.training&&!p.lan.isEmpty())lan=p.lan;
        if(fileSheet!=null)fileSheet.close();
        fileSheet=new ExchangeSheet(this,p.order(lan),p.token,p.name);
    }
    @Override protected void onDestroy(){
        if(fileSheet!=null)fileSheet.close();
        super.onDestroy();
    }

    private void askRemove(Pc p) {
        String name = p.name.isEmpty() ? shortAddr(!p.lan.isEmpty() ? p.lan : !p.relay.isEmpty() ? p.relay : p.home) : p.name;
        new MenuDialog(this, R.drawable.ic_disconnect, "Убрать компьютер?")
                .message("«" + name + "» исчезнет из списка. Для следующего подключения понадобится код доступа.")
                .destructive("Убрать из списка", () -> { store.remove(p); render(); }).close("Отмена").open();
    }

    // ---------- ввод адреса ----------

    private EditText addrEdit;
    private TextView addrErr, addrGo;
    private boolean addrBusy;

    /**
     * Адрес — страницей, как соседний шаг «Код доступа» и как на ноутбуке: клавиатура
     * открывается сама, «Проверить адрес» неактивна, пока поле пустое, ошибка — строкой под полем.
     */
    private LinearLayout form(String title) {
        LinearLayout v = MenuUi.column(this);
        int p = Ui.dp(this, 16);
        v.setPadding(p, Ui.dp(this, 8), p, p);
        MenuUi.title(v, title, this::hidePin, null);
        return v;
    }

    private void presentForm(LinearLayout content, EditText focus) {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(Ui.BG);
        sv.setClickable(true);
        sv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        sv.addView(content, new ScrollView.LayoutParams(-1, -2));
        sv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int p = Ui.dp(this, 16);
            int side = Math.max(p, (r - l - Ui.dp(this, 520)) / 2);
            if (content.getPaddingLeft() != side)
                content.setPadding(side, Ui.dp(this, 8), side, p);
        });
        root.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        pinView = sv;
        showKb(focus);
        setBack(true);
    }

    private void styleField(LinearLayout v, EditText e, String label) {
        TextView caption = Ui.text(this, label, 14, Ui.TEXT2, true);
        if (e.getId() == View.NO_ID) e.setId(View.generateViewId());
        e.setSaveEnabled(false);
        caption.setLabelFor(e.getId());
        v.addView(caption, MenuUi.lp(-1, -2));
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.TEXT2);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused},
                Ui.roundStroke(Ui.SURFACE, Ui.ACCENT, Ui.dp(this, 2), Ui.dp(this, 14)));
        bg.addState(new int[0], Ui.roundStroke(Ui.SURFACE, Ui.LINE, Ui.dp(this, 1), Ui.dp(this, 14)));
        e.setBackground(bg);
        e.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        e.setMinHeight(Ui.dp(this, 54));
        LinearLayout.LayoutParams lp = MenuUi.lp(-1, -2);
        lp.topMargin = Ui.dp(this, 6);
        v.addView(e, lp);
    }

    private TextView formStatus(LinearLayout parent) {
        TextView text = Ui.text(this, "", 14, Ui.DANGER, false);
        text.setPadding(0, Ui.dp(this, 8), 0, 0);
        text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        text.setVisibility(View.GONE);
        text.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int i, int n, int a) {}
            public void onTextChanged(CharSequence s, int i, int n, int a) {}
            public void afterTextChanged(Editable s) {
                text.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                if (s.length() > 0) text.post(() -> {
                    if (text.isShown()) text.requestRectangleOnScreen(
                            new android.graphics.Rect(0, 0, text.getWidth(), text.getHeight()));
                });
            }
        });
        parent.addView(text, MenuUi.lp(-1, -2));
        return text;
    }

    private void askAddress() {
        savedAttempt++;
        hidePin();
        LinearLayout v = form("Адрес компьютера");
        MenuUi.note(v, "Скопируй адрес рядом с QR-кодом на ПК. Дома достаточно IP и порта. "
                + "Через интернет нужен полный адрес с https://");
        MenuUi.gap(v, 16);
        EditText e = new EditText(this);
        e.setHint("192.168.1.5:8787");
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        e.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        styleField(v, e, "IP и порт или ссылка");
        TextView err = formStatus(v);
        TextView go = Ui.button(this, "Проверить адрес", true);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-1, -2);
        glp.topMargin = Ui.dp(this, 16);
        v.addView(go, glp);
        go.setOnClickListener(x -> submitAddr());
        // «Перейти» на клавиатуре — то же, что «Проверить адрес».
        e.setOnEditorActionListener((x, id, ev) -> {
            if (id != EditorInfo.IME_ACTION_GO) return false;
            submitAddr();
            return true;
        });
        e.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence a, int b, int c, int d) { }

            @Override public void onTextChanged(CharSequence a, int b, int c, int d) { }

            @Override public void afterTextChanged(Editable x) {
                if (!addrBusy) addrSay("", false);
                drawAddrGo();
            }
        });

        // В горизонтальном положении с клавиатурой страница не влезает — пусть прокручивается.
        addrEdit = e;
        addrErr = err;
        addrGo = go;
        drawAddrGo();
        presentForm(v, e);
    }

    /** «Проверить адрес» нажимается, только когда есть что проверять и проверка не идёт. */
    private void drawAddrGo() {
        if (addrGo == null || addrEdit == null) return;
        boolean on = !addrBusy && !addrEdit.getText().toString().trim().isEmpty();
        addrGo.setEnabled(on);
        addrGo.setAlpha(on ? 1f : 0.4f);
    }

    private void addrSay(String s, boolean bad) {
        if (addrErr == null) return;
        addrErr.setText(s);
        addrErr.setTextColor(bad ? Ui.DANGER : Ui.TEXT2);
    }

    private static final String LOCAL_ADDRESS =
            "Этот адрес ведёт на сам телефон. Для входа выбери домашний ПК или отсканируй QR-код с доступным адресом сервера.";

    private void submitAddr() {
        if (addrEdit == null || addrBusy) return;
        String s = addrEdit.getText().toString().trim();
        if (s.isEmpty()) return;
        Url u;
        try { u = Url.parse(s); } catch (IOException ex) { addrSay("Не похоже на адрес", true); return; }
        if (u.pointsToPhone()) { addrSay(LOCAL_ADDRESS, true); return; }
        // Не понижаем HTTPS до HTTP. Если введён старый домашний адрес,
        // проверяем запись тем же способом, что и при нажатии на карточку.
        if (!u.tls && u.privateV4()) {
            Pc saved = store.find(u.toString(), "");
            if (saved != null && !saved.training && !saved.token.isEmpty()) {
                hidePin();
                connect(saved, null);
                return;
            }
        }
        probe(u);
    }

    /** Отвечает ли по адресу программа. 401 на /stat — да, это она, нужен код. */
    private void probe(Url u) {
        final EditText field = addrEdit;
        final String original = field.getText().toString();
        addrBusy = true;
        addrSay("Проверяю " + u.shortText() + "…", false);
        drawAddrGo();
        new Thread(() -> {
            String err = null;
            try {
                Http.Resp r = Http.get(u, "/stat", null, 7000);
                if (r.code != 401 && r.code != 200) err = "По этому адресу не программа «Компьютер рядом» (ответ " + r.code + ")";
            } catch (KeyMismatchException ex) {
                err = ex.getMessage();      // ответил не тот ключ — пропуска и кода он не увидел
            } catch (IOException ex) {
                err = connectionError(u.key.isEmpty() ? "" : u.toString());
            }
            Zhurnal.w("адрес вручную: " + u + (err == null ? " — отвечает программа" : " — " + err));
            final String fe = err;
            ui.post(() -> {
                if (field != addrEdit) return;
                addrBusy = false;
                drawAddrGo();
                if (!original.contentEquals(field.getText())) { addrSay("", false); return; }
                if (fe != null) {
                    if (u.tls && u.key.isEmpty() && u.privateV4() && u.port != 443) {
                        addrSay("Нет ответа по HTTPS. Если на ПК адрес начинается с http://, введи только "
                                + u.host + ":" + u.port + " и нажми «Проверить адрес».", true);
                    } else addrSay(fe, true);
                    return;
                }
                Target t = new Target();
                t.name = u.shortText();
                t.at(u);
                // Адрес введён руками — человек сам выбрал, куда идти, и по http тоже.
                t.typed = true;
                t.saved = store.find(t.lan, t.home, t.relay);
                if (t.saved != null && !t.saved.matchesLink(u, found.values())) t.saved = null;
                if (t.saved != null && !t.saved.name.isEmpty()) t.name = t.saved.name;
                enter(t, null);
            });
        }, "ryadom-probe").start();
    }

    private final Runnable tipHide = () -> tipView.animate().alpha(0f).setDuration(250)
            .withEndAction(() -> tipView.setVisibility(View.GONE)).start();

    /**
     * Подсказка — своей плашкой внизу, над строкой версии: там пусто. Системный тост —
     * белая капсула, не тёмная, и ложился он прямо на строку версии, то есть на то, что
     * только что нажали. Вверху плашка наполовину закрывала крупный заголовок, и из-под
     * неё торчали хвосты букв.
     */
    private void tip(String s) {
        if (tipView == null) {
            tipView = Ui.text(this, "", 14, Ui.TEXT, false);
            tipView.setGravity(Gravity.CENTER);
            tipView.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
            // Непрозрачная: если под ней всё же окажется текст, сквозь полупрозрачную он
            // читался бы текстом поверх текста.
            tipView.setBackground(Ui.round(Ui.SURFACE2, Ui.dp(this, 20)));
            // Поверх страниц «Код доступа» и «Адрес»: они добавляются в root позже плашки.
            tipView.setElevation(Ui.dp(this, 8));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            // Нижний системный отступ (и клавиатуру) уже учёл отступ root. От его края 108dp —
            // строка версии (48), строка «Журнал» (40) и поле списка (20): плашка встаёт ровно
            // над строкой версии, а не вплотную к её тексту.
            lp.bottomMargin = Ui.dp(this, 108);
            lp.leftMargin = lp.rightMargin = Ui.dp(this, 16);
            root.addView(tipView, lp);
        }
        tipView.setText(s);
        tipView.animate().cancel();
        tipView.setAlpha(1f);
        tipView.setVisibility(View.VISIBLE);
        ui.removeCallbacks(tipHide);
        ui.postDelayed(tipHide, Math.min(4500, 1200 + s.length() * 45));
    }

    // ---------- ссылка со страницы ----------

    private void handleLink(Intent i) {
        if (i == null || i.getDataString() == null) return;
        // Задача, начатая ссылкой, хранит её как исходную: открыли заново из «Недавних»
        // (процесс за это время выгрузили) — это не новая ссылка, второй раз не спрашиваем.
        if ((i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
            setIntent(new Intent(this, MainActivity.class));
            return;
        }
        String[] l = Pc.parseLink(i.getDataString());
        setIntent(new Intent(this, MainActivity.class));
        confirmLink(l);
    }

    private void confirmLink(String[] l) {
        if (l == null) {
            Zhurnal.w("ссылка ryadom://: не распознана");
            tip("Ссылка не распознана");
            return;
        }
        Url u;
        try { u = Url.parse(l[0]); } catch (IOException e) { return; }
        if (u.pointsToPhone()) {
            new MenuDialog(this, R.drawable.ic_globe, "Адрес этого телефона")
                    .message(LOCAL_ADDRESS).primary("Понятно", null).open();
            return;
        }
        // Саму ссылку не пишем: в ней пропуск (t=) и код. Только адрес и есть ли они.
        Zhurnal.w("ссылка ryadom://open: адрес " + u.address() + ", пропуск в ссылке " + (l[1].isEmpty() ? "нет" : "есть")
                + ", код в ссылке " + (l[2].isEmpty() ? "нет" : "есть")
                + (u.key.isEmpty() ? "" : ", свой сервер с отпечатком ключа ПК") + " — спрашиваю, его ли компьютер");
        Target t = new Target();
        t.name = u.shortText();
        t.at(u);
        // Адрес из ссылки человек подтверждает сам — дальше по нему идём и по http.
        t.typed = true;
        t.saved = store.find(t.lan, t.home, t.relay);
        if (t.saved != null && !t.saved.name.isEmpty()) t.name = t.saved.name;
        // Ссылку мог подсунуть кто угодно — страницей или QR-кодом (КА-3): прежде чем
        // идти по ней и что-то сохранять, спрашиваем, его ли это компьютер.
        new MenuDialog(this, R.drawable.ic_shield_lock, "Это твой компьютер?")
                .message(u.shortText() + "\n\n" + (u.localRelay() ? "Для этого адреса нужен домашний Wi-Fi.\n\n" : "")
                        + "Подтверди подключение, только если ты открыл QR-код или ссылку на своём компьютере.")
                .primary("Да, подключиться", () -> openLink(t, u, l)).close("Отмена").open();
    }

    /** Подтвердили адрес. Берём свой сохранённый вход или предлагаем войти. */
    private void openLink(Target t, Url u, String[] l) {
        Zhurnal.w("ссылка: подтвердил, что компьютер его");
        // Т-13: адрес из ссылки совпал с сохранённым компьютером — это ещё не он. При входе
        // ему ушёл бы прежний пропуск этой записи, а по http в чужой сети на том же IP:порт
        // может ответить кто угодно. Прежний пропуск — только тому, кого подтверждает
        // постоянный адрес https (его сертификат) или поиск прямо сейчас (как у карточки
        // «в этой сети»). Иначе входим как к новому компьютеру — без прежнего пропуска.
        // Свой сервер (адрес с отпечатком) подтверждает ключ ПК — но только тот, что уже был
        // в записи: отпечаток из самой ссылки ничего о прежнем компьютере не доказывает.
        if (t.saved != null && !t.saved.matchesLink(u, found.values())) {
            Zhurnal.w("ссылка: адрес совпал с сохранённым «" + t.saved.name + "», но поиск его сейчас не подтвердил"
                    + " — прежний пропуск не шлю, вход как к новому");
            t.saved = null;
            t.name = u.shortText();     // и имя записи ему не даём: на странице кода — адрес
        }
        if (l[1].isEmpty()) {
            // ПК 20 передаёт только адрес. Как в «Сохранённых», пробуем действующий
            // пропуск приложения. При отказе onActivityResult запросит вход заново.
            if (l[2].isEmpty() && t.saved != null && !t.saved.token.isEmpty())
                connect(t.saved, t.lan);
            else enter(t, l[2].isEmpty() ? null : l[2]);
            return;
        }
        // Пропуск прямо в ссылке — вход по коду не нужен. Проверяем и подключаемся.
        final String token = l[1];
        tip("Подключаюсь к " + t.name + "…");
        new Thread(() -> {
            int ok;
            String nm = null, why = null;
            try {
                ok = Api.tokenOk(u, token) ? 1 : 0;
                if (ok == 1) nm = Api.name(u, token);
            } catch (IOException e) {
                ok = -1;        // проверить не удалось — непроверенный пропуск не сохраняем
                why = e.getMessage();
                Zhurnal.w("ссылка: " + u + " не ответил на проверку пропуска — " + why);
            }
            if (ok >= 0) Zhurnal.w("ссылка: пропуск из ссылки " + (ok == 1 ? "годен — сохраняю и подключаюсь" : "не годен — нужен код"));
            final int fok = ok;
            final String fname = nm;
            final boolean f403 = Api.FORBIDDEN.equals(why);
            final boolean fkey = KeyMismatchException.TEXT.equals(why);
            ui.post(() -> {
                if (fok < 0) {
                    // Т-24: 403 — не «нужен код»: ответил кто-то по дороге или ПК отказал не из-за пропуска.
                    tip(fkey ? KeyMismatchException.TEXT
                            : f403 ? "Компьютер отказал (403) — возможно, мешает роутер или прокси. Открой ссылку ещё раз"
                            : "Компьютер не ответил — открой ссылку ещё раз, когда он будет на связи");
                    return;
                }
                if (fok == 0) { enter(t, null); return; }
                Pc p = new Pc(fname != null ? fname : t.name, t.lan, t.home, token);
                p.relay = t.relay;
                p.last = System.currentTimeMillis();
                // Пришёл ссылкой — для отладки по Wi-Fi он не свой, пока не войдут кодом или по кабелю.
                p.linked = true;
                Pc saved = store.put(p, t.saved);
                connect(saved, t.lan.isEmpty() ? null : t.lan);
            });
        }, "ryadom-link").start();
    }

    // ---------- подключение ----------

    /**
     * «Показать мой экран» (docs/pokaz.md): включить отладку по Wi-Fi и попросить этот
     * компьютер показать экран телефона. Просьба — по адресу в сети (lan, если поиск его
     * нашёл), не дошла — через постоянный адрес (роутер): с VPN, который не пускает в
     * домашнюю сеть, иначе никак. Сам экран компьютер берёт по домашней сети — поэтому
     * телефон должен быть в Wi-Fi, а свои адреса в ней идут в просьбе.
     */
    private void showMine(Pc p, String lan) {
        if (!resumed || showDialog != null || pinView != null || updView != null || installing || !settings.isEmpty()) return;
        cancelMirror();
        if (!AdbWifi.canRequest(this)) {
            Zhurnal.w("показать мой экран: просим включить отладку вручную");
            if (Build.VERSION.SDK_INT >= 30) {
                MenuDialog prompt = new MenuDialog(this, R.drawable.ic_wifi, "Включи отладку по Wi-Fi")
                        .message("После включения вернись и нажми «Показать экран телефона на ПК».\n\n"
                                + "Если ПК ещё не связан с телефоном\n" + PAIR_BY_CODE)
                        .primary("Открыть настройки", this::openWifiDebugging).close("Закрыть");
                prompt.setOnDismissListener(d -> { if (showDialog == d) showDialog = null; });
                showDialog = prompt.open();
            } else {
                new MenuDialog(this, R.drawable.ic_phone, "Подключи телефон по USB")
                        .message("Разреши отладку по USB на телефоне. На компьютере нажми «Показать телефон».")
                        .primary("Понятно", null).open();
            }
            return;
        }
        final List<String> ips = WifiNet.ownV4();
        if (ips.isEmpty()) {
            Zhurnal.w("показать мой экран: телефон не в Wi-Fi");
            tip("Подключи телефон к домашнему Wi\u2011Fi — экран идёт по нему");
            return;
        }
        final List<Url> urls = p.order(lan);
        if (urls.isEmpty()) {
            Zhurnal.w("показать мой экран: нет адреса компьютера");
            tip(notHere(p.name.isEmpty() ? shortAddr(p.lan) : p.name));
            return;
        }
        MenuDialog dialog = new MenuDialog(this, R.drawable.ic_phone, "Показать мой экран")
                .message("Готовлю подключение…")
                .primary("Открыть настройки", this::openWifiDebugging).close("Закрыть");
        dialog.primaryVisible(false);
        showDialog = dialog.open();
        if (showDialog == null) return;
        String token = p.token;
        Thread worker = new Thread(() -> requestShow(dialog, urls, token, ips), "pokaz");
        dialog.setOnDismissListener(d -> {
            worker.interrupt();
            if (showDialog == dialog) showDialog = null;
        });
        worker.start();
    }

    private static final String ACCEPT_SHOW = "На компьютере нажми «Принять»";
    private static final String CHECK_PC = "Проверь окно «Компьютер рядом» на компьютере";
    private static final String PAIR_BY_CODE = "На ПК выбери «Связать телефон» → «По коду».\n\n"
            + "На телефоне открой «Для разработчиков» → «Отладка по Wi-Fi» → "
            + "«Сопряжение с помощью кода» или «Подключение по коду».\n\n"
            + "Введи на ПК адрес с портом и 6-значный код из этого же окна. Не отправляй код в чат.";

    private void requestShow(MenuDialog dialog, List<Url> urls, String token, List<String> ips) {
        int port;
        try {
            if (Thread.currentThread().isInterrupted()) return;
            port = AdbWifi.openForShow(this);
        } catch (IOException e) {
            showMessage(dialog, "Не получилось: " + e.getMessage(), true);
            return;
        } catch (RuntimeException e) {
            showMessage(dialog, "Проверь «Отладку по Wi-Fi» в настройках «Для разработчиков»", true);
            return;
        }
        Api.Shown request = null;
        try {
            request = Api.pokazAny(urls, token, port, deviceName(), ips);
            String first = request.ask() ? ACCEPT_SHOW : "Компьютер принял запрос. " + CHECK_PC;
            showMessage(dialog, first, !request.watch());
            if (request.watch()) watchShow(dialog, request);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (AuthException e) {
            showMessage(dialog, "Нужно войти заново — нажми на карточку компьютера", true);
        } catch (Api.Refused | KeyMismatchException e) {
            showMessage(dialog, e.getMessage(), true);
        } catch (IOException | RuntimeException e) {
            // Не выводим тело ответа, адреса или сообщения сокета.
            showMessage(dialog, request == null ? "Компьютер не подтвердил запрос. " + CHECK_PC
                    : "Не удалось узнать результат. " + CHECK_PC, true);
        }
    }

    private void watchShow(MenuDialog dialog, Api.Shown request) throws IOException, InterruptedException {
        long until = SystemClock.elapsedRealtime() + 30000;
        String previous = request.ask() ? "pending" : "";
        while (true) {
            Thread.sleep(1000);
            if (SystemClock.elapsedRealtime() >= until) break;
            String state = request.state();
            if (Thread.currentThread().isInterrupted()) return;
            if (SystemClock.elapsedRealtime() >= until) break;
            if (state.equals(previous)) continue;
            previous = state;
            switch (state) {
                case "pending": showMessage(dialog, ACCEPT_SHOW, false); break;
                case "connecting":
                    showMessage(dialog, "Компьютер подключается к телефону…", false);
                    break;
                case "pair": case "denied":
                    ui.post(() -> {
                        if (!showActive(dialog)) return;
                        dialog.heading("denied".equals(state) ? "Телефон отклонил ключ компьютера" : "Свяжи телефон с компьютером");
                        dialog.message(PAIR_BY_CODE + "\n\nМожно и «По USB» с подтверждением на телефоне. "
                                + "Если в «Отладке по Wi-Fi» есть сканер, подойдёт и QR-код.");
                        dialog.primaryVisible(true);
                    });
                    break;
                case "started": showMessage(dialog, "На компьютере открывается окно с экраном телефона", true); return;
                case "failed": showMessage(dialog, "Не удалось показать экран. " + CHECK_PC, true); return;
                case "cancelled": showMessage(dialog, "Запрос отменён на компьютере", true); return;
                default: showMessage(dialog, CHECK_PC, true); return;
            }
        }
        if (!"pair".equals(previous) && !"denied".equals(previous))
            showMessage(dialog, "Проверь результат в окне «Компьютер рядом» на ПК.", true);
    }

    private boolean showActive(MenuDialog dialog) {
        return resumed && !isFinishing() && !isDestroyed() && showDialog == dialog && dialog.isShowing();
    }

    private void showMessage(MenuDialog dialog, String text, boolean done) {
        ui.post(() -> {
            if (!showActive(dialog)) return;
            if (done) {
                dialog.dismiss();
                tip(text);
            } else {
                dialog.heading("Показать мой экран");
                dialog.primaryVisible(false);
                dialog.message(text);
            }
        });
    }

    private void openWifiDebugging() {
        // На части прошивок (в том числе vivo) отдельный экран недоступен извне.
        Intent[] ways = {
                new Intent().setClassName("com.android.settings", "com.android.settings.Settings$WifiDebuggingActivity"),
                new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                new Intent(Settings.ACTION_SETTINGS)
        };
        for (Intent intent : ways) {
            try {
                startActivity(intent);
                return;
            } catch (RuntimeException ignored) { }
        }
        tip("Открой вручную «Настройки» → «Для разработчиков» → «Отладка по Wi-Fi»");
    }

    /** Автопоиск не обязателен. Без подписи с этого адреса пропуск не отправляем. */
    private void checkSaved(Pc p, int attempt, boolean backup) {
        final String token = p.token;
        final long net = WifiNet.epoch();
        final java.util.concurrent.FutureTask<Discovery.Found> pending =
                warm != null && !warm.isDone() && net == warmEpoch && p.lan.equals(warmLan)
                && token.equals(warmToken) ? warm : null;
        final String name = p.name.isEmpty() ? shortAddr(p.lan) : p.name;
        if (backup) {
            // Дадим локальному подтверждению короткую фору. Обе ветви заканчиваются на UI,
            // connect увеличивает savedAttempt и тем самым отменяет запоздавший ответ.
            ui.postDelayed(() -> {
                if (!resumed || installing || attempt != savedAttempt || isFinishing() || isDestroyed()
                        || pinView != null || authBusy) return;
                Pc current = store.savedWithToken(token);
                if (current != null && !current.training && token.equals(current.token))
                    connect(current, null, true);
            }, 120);
        } else tip("Проверяю сохранённый адрес…");
        new Thread(() -> {
            Discovery.Found proof = null;
            boolean local = false;
            try {
                Url u = Url.parse(p.lan);
                if (!p.training && !token.isEmpty() && !u.tls && u.privateV4()) {
                    java.net.InetAddress peer = java.net.InetAddress.getByName(u.host);
                    local = WifiNet.onSubnet(peer);
                    if (local) {
                        if (pending != null && backup) {
                            try { proof = pending.get(120, java.util.concurrent.TimeUnit.MILLISECONDS); }
                            catch (Exception ignored) { }
                        } else proof = Discovery.direct(u, token, !backup);
                        if (!WifiNet.onSubnet(peer)) { proof = null; local = false; }
                    }
                }
            } catch (IOException | RuntimeException ignored) { }
            final Discovery.Found verified = proof;
            final boolean sameSubnet = local;
            ui.post(() -> {
                if (!resumed || installing || attempt != savedAttempt || isFinishing() || isDestroyed()
                        || pinView != null || authBusy) return;
                Pc current = store.savedWithToken(token);
                if (current == null || current.training || !token.equals(current.token)) return;
                // Пока шла прямая проверка, ПК мог ответить на обычный поиск с новым IP.
                refreshNetwork();
                Discovery.Found hit = net == foundEpoch ? verified : null;
                if (hit == null) for (Discovery.Found f : found.values())
                    if (f.signed.contains(token) && Net.now() - f.sigAt < FOUND_TTL) { hit = f; break; }
                if (hit != null && hit.signed.contains(token) && Net.now() - hit.sigAt < FOUND_TTL) {
                    Zhurnal.w("сохранённый ПК: подпись подтверждена, подключаюсь");
                    current.sig = true;
                    connect(current, hit.lan());
                    return;
                }
                if (backup) { connect(current, null, true); return; }
                Zhurnal.w("сохранённый ПК: " + (sameSubnet ? "подпись не получена" : "адрес вне подключённой сети Wi-Fi"));
                String why = sameSubnet
                        ? "ПК не подтвердил сохранённый адрес. Проверь, что доступ открыт. Если включён VPN, проверь доступ к локальной сети. Если адрес изменился, отсканируй QR-код заново."
                        : "Подключи телефон к домашнему Wi-Fi компьютера. Если адрес на ПК изменился, отсканируй его QR-код заново.";
                connectionError(current,name,why);
            });
        }, "ryadom-saved").start();
    }

    private void connectionError(Pc pc,String name,String why) {
        LinearLayout body=MenuUi.column(this);
        MenuUi.note(body,why);
        MenuUi.gap(body,18);
        MenuDialog dialog=actionsDialog(R.drawable.ic_wifi,"Нет ответа от «"+name+"»",body,"Закрыть");
        TextView retry=Ui.button(this,"Повторить",true);
        retry.setOnClickListener(v->{dialog.dismiss();connect(pc,null);});
        body.addView(retry);
        MenuUi.section(body,"Другие действия");
        LinearLayout other=MenuUi.card(body);
        MenuUi.row(other,R.drawable.ic_scan_qr,"Сканировать QR-код",()->{dialog.dismiss();scanPc();});
        MenuUi.row(other,R.drawable.ic_globe,"Ввести адрес",()->{dialog.dismiss();askAddress();});
        MenuUi.row(other,R.drawable.ic_file_text,"Журнал",()->{dialog.dismiss();ZhurnalApp.show(this);});
        dialog.open();
    }

    private void connect(Pc p, String lanNow) { connect(p, lanNow, false); }

    private void connect(Pc p, String lanNow, boolean tried) {
        cancelMirror();
        if (launchingViewer) return;
        if (WifiNet.epoch() != foundEpoch) {
            refreshNetwork();
            if (!p.token.isEmpty()) lanNow = null;
        }
        int attempt = ++savedAttempt;
        if (installing) {
            tip("Сейчас ставится обновление — подожди пару секунд");
            return;
        }
        ui.removeCallbacks(autoGo);
        hideUpdating();
        String fl = lanNow;
        if (fl == null && !tried) {
            for (Discovery.Found f : found.values()) {
                if (!p.mine(f)) continue;
                if (!p.token.isEmpty() && (!f.signed.contains(p.token) || Net.now() - f.sigAt >= FOUND_TTL)) continue;
                fl = f.lan();
                break;
            }
        }
        List<Url> order = p.order(fl);
        // Телефон на кабеле у этого компьютера — сначала кабель (CableReceiver). Метку
        // кабеля охрана петли спросит до первого запроса с пропуском.
        Url cab = p.training ? null : CableReceiver.cableFor(this, store, p.lan);
        if (cab != null) order.add(0, cab);
        if (!tried && fl == null && cab == null && !p.training && !order.isEmpty()
                && !p.lan.isEmpty() && !p.token.isEmpty()) {
            checkSaved(p, attempt, true);
            return;
        }
        if (order.isEmpty()) {
            if (p.training) { tip("Открой «Проверка VPS» на ПК и отсканируй новый QR-код"); return; }
            if (!p.lan.isEmpty() && !p.token.isEmpty()) checkSaved(p, attempt, false);
            else tip(notHere(p.name.isEmpty() ? shortAddr(p.lan) : p.name));
            return;
        }
        String[] urls = new String[order.size()];
        for (int k = 0; k < urls.length; k++) urls[k] = order.get(k).toString();
        Zhurnal.w("подключение к «" + p.name + "»: адреса " + String.join(", ", urls) + (cab != null ? " (кабель первым)" : ""));
        p.last = System.currentTimeMillis();
        store.put(p);
        Intent i = new Intent(this, ViewActivity.class);
        i.putExtra(ViewActivity.X_NAME, p.name.isEmpty() ? order.get(0).shortText() : p.name);
        i.putExtra(ViewActivity.X_URLS, urls);
        i.putExtra(ViewActivity.X_TOKEN, p.token);
        i.putExtra(ViewActivity.X_LAN, p.lan);
        i.putExtra(ViewActivity.X_HOME, p.home);
        i.putExtra(ViewActivity.X_RELAY, p.relay);
        i.putExtra(ViewActivity.X_TRAINING, p.training);
        launchingViewer = true;
        try { startActivityForResult(i, REQ_VIEW); }
        catch (RuntimeException e) { launchingViewer = false; throw e; }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if(fileSheet!=null&&fileSheet.result(req,res,data))return;
        if (req == REQ_SCAN) {
            if (res == QrScanActivity.RESULT_MANUAL) askAddress();
            else if (res == RESULT_OK && data != null) confirmLink(QrScanActivity.result(data));
            return;
        }
        if (req != REQ_VIEW || res != ViewActivity.RESULT_AUTH || data == null) return;
        Target t = new Target();
        t.name = data.getStringExtra(ViewActivity.X_NAME);
        t.lan = data.getStringExtra(ViewActivity.X_LAN);
        t.home = data.getStringExtra(ViewActivity.X_HOME);
        t.relay = data.getStringExtra(ViewActivity.X_RELAY);
        if (t.name == null) t.name = "";
        if (t.lan == null) t.lan = "";
        if (t.home == null) t.home = "";
        if (t.relay == null) t.relay = "";
        Zhurnal.w("просмотр закрыт: компьютер «" + t.name + "» не принял пропуск — нужен повторный вход, страница кода");
        store.dropToken(t.lan, t.home, t.relay);
        t.saved = store.find(t.lan, t.home, t.relay);
        enter(t, null);
    }

    // ---------- код доступа ----------

    private TextView[] boxes;
    private EditText pinEdit;
    private TextView pinErr;
    private boolean pinBusy;

    /** Страница кода. totp — код из аутентификатора (меняется), иначе постоянный код из окна программы. */
    private void showPin(Target t, boolean totp) {
        hidePin();
        String title = totp ? "Код из аутентификатора" : "Код доступа";
        LinearLayout v = form(title);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        boxes = new TextView[6];
        for (int k = 0; k < 6; k++) {
            TextView d = Ui.text(this, "", 28, Ui.TEXT, true);
            d.setMaxLines(1);
            d.setAutoSizeTextTypeUniformWithConfiguration(14, 28, 1, TypedValue.COMPLEX_UNIT_SP);
            d.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            d.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 58), 1f);
            lp.leftMargin = lp.rightMargin = Ui.dp(this, 3);
            if (k == 3) lp.leftMargin = Ui.dp(this, 12);
            row.addView(d, lp);
            boxes[k] = d;
        }
        FrameLayout entry = new FrameLayout(this);
        MenuUi.gap(v, 18);
        v.addView(entry, MenuUi.lp(-1, -2));
        entry.addView(row, new FrameLayout.LayoutParams(-1, -2));
        pinEdit = new EditText(this);
        pinEdit.setContentDescription(title + ", шесть цифр");
        pinEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        pinEdit.setFilters(new InputFilter[] { new InputFilter.LengthFilter(6) });
        // Код доступа клавиатуре запоминать незачем (Т-14).
        pinEdit.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        pinEdit.setSaveEnabled(false);
        pinEdit.setCursorVisible(false);
        pinEdit.setBackground(null);
        pinEdit.setTextColor(0x00000000);
        pinEdit.setAlpha(0.01f);
        pinEdit.setOnClickListener(view -> showKb(pinEdit));
        entry.addView(pinEdit, new FrameLayout.LayoutParams(-1, -1));
        pinEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence a, int b, int c, int d) { }

            @Override public void onTextChanged(CharSequence a, int b, int c, int d) { }

            @Override public void afterTextChanged(Editable e) {
                drawBoxes(e.toString());
                if (e.length() == 6 && !pinBusy) submitPin(t, e.toString());
            }
        });

        pinErr = formStatus(v);
        MenuUi.gap(v, 8);
        MenuUi.note(v, totp
                ? "Введи шесть цифр из приложения-аутентификатора. Ищи запись «Telefon na ekrane». Код меняется каждые 30 секунд."
                : "Введи шесть цифр рядом с QR-кодом в окне «Компьютер рядом»"
                        + (t.name.isEmpty() ? "." : " на ПК «" + t.name + "»."));
        drawBoxes("");
        presentForm(v, pinEdit);
    }

    private void drawBoxes(String s) {
        if (boxes == null) return;
        for (int k = 0; k < 6; k++) {
            boolean filled = k < s.length();
            boolean cur = k == s.length();
            boxes[k].setText(filled ? String.valueOf(s.charAt(k)) : "");
            boxes[k].setBackground(Ui.roundStroke(Ui.SURFACE, cur ? Ui.ACCENT : Ui.LINE, Ui.dp(this, cur ? 2 : 1), Ui.dp(this, 14)));
        }
    }

    private void showKb(EditText e) {
        if (e == null) return;
        e.requestFocus();
        e.postDelayed(() -> {
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            // Флаг 0 — явная просьба: неявную (SHOW_IMPLICIT) клавиатура в горизонтальном
            // положении, где она раскрывается на весь экран, просто не выполняет.
            if (imm != null && e.isAttachedToWindow()) imm.showSoftInput(e, 0);
        }, 150);
    }

    private void hidePin() {
        if (pinView == null) return;
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(pinView.getWindowToken(), 0);
        root.removeView(pinView);
        pinView = null;
        pinBusy = false;
        boxes = null;
        pinEdit = null;
        pinErr = null;
        passUser = passPass = passCode = null;
        passGo = null;
        addrEdit = null;
        addrErr = null;
        addrGo = null;
        addrBusy = false;
        setBack(!settings.isEmpty());
        render();
    }

    private void submitPin(Target t, String pin) {
        final View origin = pinView;
        pinBusy = true;
        if (pinErr != null) {
            pinErr.setTextColor(Ui.TEXT2);
            pinErr.setText("Проверяю…");
        }
        final String[] addrs = t.loginTarget.forSubmit(addrs(t));
        final String dev = deviceName(), old = oldToken(t);
        new Thread(() -> {
            String token = null, err = null;
            String name = null, hit = null;
            boolean keyBad = false;
            for (String a : addrs) {
                if (a == null || a.isEmpty()) continue;
                // Код и пропуск в журнал не идут — только адрес и итог.
                try {
                    Url u = Url.parse(a);
                    token = Api.login(u, pin, dev, old);
                    name = Api.name(u, token);
                    hit = a;
                    err = null;
                    Zhurnal.w("вход по коду: " + u + " — пропуск получен" + (old.isEmpty() ? "" : " (прежняя запись продлена)"));
                    break;
                } catch (AuthException e) {
                    err = e.getMessage();
                    Zhurnal.w("вход по коду: компьютер отклонил код");
                    break;          // компьютер ответил — второй адрес не поможет
                } catch (IOException e) {
                    // Ключ не совпал (свой сервер) — код туда не ушёл; это и скажем, даже если
                    // следующий адрес просто не ответит.
                    if (e instanceof KeyMismatchException) keyBad = true;
                    err = keyBad ? KeyMismatchException.TEXT : connectionError(t.relay);
                    Zhurnal.w("вход по коду: " + a + " не отвечает — " + e.getMessage());
                }
            }
            // Адресов нет: компьютер знает только адрес в сети, а поиск его сейчас не видит (КС-2).
            if (token == null && err == null) err = notHere(t.name.isEmpty() ? shortAddr(t.lan) : t.name);
            final String ft = token, fe = err, fn = name, fh = hit;
            ui.post(() -> finishLogin(origin, t, ft, fe, fn, fh));
        }, "ryadom-login").start();
    }

    // ---------- логин и пароль (способ входа «Логин и пароль» или «Оба сразу», ПК с 24.11.2026) ----------

    private EditText passUser, passPass, passCode;
    private TextView passGo;

    /**
     * Страница логина и пароля. both — ещё и код (totp — из аутентификатора, иначе постоянный
     * из окна программы). Пароль живёт только в поле и в одном запросе: в Store уходит лишь
     * пропуск, как после кода. Сама не отправляется — «Войти», когда всё заполнено.
     */
    private void showPass(Target t, boolean both, boolean totp) {
        hidePin();
        LinearLayout v = form("Вход");
        String pc = t.name.isEmpty() ? "на ПК" : "на ПК «" + t.name + "»";
        String extra = !both ? "" : totp
                ? " Код возьми в аутентификаторе у «Telefon na ekrane»."
                : " Код доступа указан рядом с QR-кодом.";
        MenuUi.note(v, "Введи логин и пароль из раздела «Вход и устройства» " + pc + "." + extra);
        passUser = passField(v, "Логин", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                EditorInfo.IME_ACTION_NEXT, View.AUTOFILL_HINT_USERNAME, 14);
        passPass = passField(v, "Пароль", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
                both ? EditorInfo.IME_ACTION_NEXT : EditorInfo.IME_ACTION_GO, View.AUTOFILL_HINT_PASSWORD, 14);
        if (both) {
            passCode = passField(v, totp ? "Код из аутентификатора" : "Код доступа", InputType.TYPE_CLASS_NUMBER,
                    EditorInfo.IME_ACTION_GO, null, 14);
            passCode.setFilters(new InputFilter[] { new InputFilter.LengthFilter(6) });
        }

        pinErr = formStatus(v);
        passGo = Ui.button(this, "Войти", true);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-1, -2);
        glp.topMargin = Ui.dp(this, 16);
        v.addView(passGo, glp);
        passGo.setOnClickListener(x -> submitPass(t));
        (both ? passCode : passPass).setOnEditorActionListener((x, id, ev) -> {
            if (id != EditorInfo.IME_ACTION_GO) return false;
            submitPass(t);
            return true;
        });

        // В горизонтальном положении с клавиатурой страница не влезает — пусть прокручивается.
        drawPassGo();
        presentForm(v, passUser);
    }

    /** Поле страницы пароля: подпись сверху, рамка как у поля адреса. */
    private EditText passField(LinearLayout v, String label, int type, int ime, String autofill, int top) {
        MenuUi.gap(v, top);
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(type);
        // Пароль иначе рисуется моноширинным — как и логин, обычным шрифтом.
        e.setTypeface(Typeface.DEFAULT);
        // Логин и пароль клавиатуре запоминать незачем (как код, Т-14).
        e.setImeOptions(ime | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        if (autofill != null) e.setAutofillHints(autofill);
        styleField(v, e, label);
        e.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence a, int b, int c, int d) { }

            @Override public void onTextChanged(CharSequence a, int b, int c, int d) { }

            @Override public void afterTextChanged(Editable x) {
                if (!pinBusy && pinErr != null) pinErr.setText("");
                drawPassGo();
            }
        });
        return e;
    }

    /** «Войти» нажимается, когда всё заполнено и проверка не идёт. */
    private void drawPassGo() {
        if (passGo == null || passUser == null || passPass == null) return;
        boolean on = !pinBusy && !passUser.getText().toString().trim().isEmpty() && passPass.getText().length() > 0
                && (passCode == null || passCode.getText().length() == 6);
        passGo.setEnabled(on);
        passGo.setAlpha(on ? 1f : 0.4f);
    }

    private void submitPass(Target t) {
        if (pinBusy || passUser == null || passPass == null) return;
        final String user = passUser.getText().toString().trim(), pass = passPass.getText().toString();
        final String code = passCode == null ? null : passCode.getText().toString();
        if (user.isEmpty() || pass.isEmpty() || (code != null && code.length() != 6)) return;
        final View origin = pinView;
        pinBusy = true;
        drawPassGo();
        if (pinErr != null) {
            pinErr.setTextColor(Ui.TEXT2);
            pinErr.setText("Проверяю…");
        }
        final String[] addrs = t.loginTarget.forSubmit(addrs(t));
        final String dev = deviceName(), old = oldToken(t);
        new Thread(() -> {
            String token = null, err = null;
            String name = null, hit = null;
            boolean keyBad = false;
            for (String a : addrs) {
                if (a == null || a.isEmpty()) continue;
                // Логин и пароль в журнал не идут — только адрес и итог.
                try {
                    Url u = Url.parse(a);
                    token = Api.loginPass(u, user, pass, code, dev, old);
                    name = Api.name(u, token);
                    hit = a;
                    err = null;
                    Zhurnal.w("вход паролем: " + u + " — пропуск получен" + (old.isEmpty() ? "" : " (прежняя запись продлена)"));
                    break;
                } catch (AuthException e) {
                    err = e.getMessage();
                    Zhurnal.w("вход паролем: компьютер отклонил вход");
                    break;          // компьютер ответил — второй адрес не поможет
                } catch (IOException e) {
                    // Ключ не совпал (свой сервер) — пароль туда не ушёл; это и скажем.
                    if (e instanceof KeyMismatchException) keyBad = true;
                    err = keyBad ? KeyMismatchException.TEXT : connectionError(t.relay);
                    Zhurnal.w("вход паролем: " + a + " не отвечает — " + e.getMessage());
                }
            }
            if (token == null && err == null) err = notHere(t.name.isEmpty() ? shortAddr(t.lan) : t.name);
            final String ft = token, fe = err, fn = name, fh = hit;
            ui.post(() -> finishLogin(origin, t, ft, fe, fn, fh));
        }, "ryadom-login-pass").start();
    }

    /** После «Назад» и при смене формы результат прежней попытки больше не нужен. */
    private void finishLogin(View origin, Target t, String token, String error, String name, String via) {
        if (origin == null || origin != pinView || isFinishing() || isDestroyed()) return;
        pinBusy = false;
        if (token != null) {
            loggedIn(t, token, name, via);
            return;
        }
        if (pinEdit != null) pinEdit.setText("");
        if (passPass != null) passPass.setText("");
        if (passCode != null) passCode.setText("");
        if (pinErr != null) {
            pinErr.setTextColor(Ui.DANGER);
            pinErr.setText(error == null ? "Не получилось" : error);
        }
        drawPassGo();
    }

    /**
     * Вошли: сохраняем пропуск, закрываем страницу кода (если открыта) и подключаемся.
     * via — адрес, по которому компьютер выдал пропуск: был это адрес в сети — туда же
     * и подключаемся, даже если подписанный новым пропуском ответ на поиск ещё не пришёл.
     */
    private void loggedIn(Target t, String token, String name, String via) {
        Pc p = new Pc(name != null ? name : t.name, t.lan, t.home, token);
        p.relay = t.relay;
        p.training = t.trainingOnly();
        p.last = System.currentTimeMillis();
        // Входили в сохранённый — обновляется он, а не запись, похожая по адресу.
        Pc saved = store.put(p, t.saved);
        hidePin();
        connect(saved, via != null && !via.isEmpty() && Pc.norm(via).equals(Pc.norm(t.lan)) ? t.lan : null);
    }

    /**
     * В каком порядке пробовать адреса компьютера: дом → свой сервер (с отпечатком ключа) →
     * прочие (постоянный адрес). Нашёлся в этой сети (или других адресов нет) — сначала
     * адрес в сети, иначе он последним.
     * http-адрес в сети — только если этот компьютер найден поиском сейчас и
     * подтвердился (для сохранённого — mine), либо адрес введён руками или из
     * подтверждённой ссылки, либо компьютер новый и прежнего пропуска с собой нет
     * (КС-2): прежний пропуск уходит при входе, а вслепую по http в чужую сеть его
     * слать нельзя.
     */
    private String[] addrs(Target t) {
        if (t.trainingOnly()) return Pc.trainingAddresses(t.relay);
        boolean inLan = t.typed;
        for (Discovery.Found f : found.values())
            if (Pc.norm(f.lan()).equals(Pc.norm(t.lan)) && (t.saved == null || t.saved.mine(f))) inLan = true;
        String lan = inLan || t.saved == null ? t.lan : "";
        boolean lanFirst = inLan || (t.home.isEmpty() && t.relay.isEmpty());
        return Pc.addresses(lan, t.relay, t.home, lanFirst);
    }

    /** Первый непустой адрес из addrs (для подписи «Подключаюсь к …»); нет — пусто. */
    private static String firstAddr(String[] a) {
        for (String x : a) if (x != null && !x.isEmpty()) return x;
        return "";
    }

    /** Прошлый пропуск этого компьютера (действующий или отвергнутый) — или пустая строка. */
    private String oldToken(Target t) {
        return t.saved == null ? "" : t.saved.oldToken();
    }

    /** Компьютер знает только адрес в сети, а поиск его не подтвердил. */
    private static String notHere(String name) {
        return "«" + name + "» не найден в этой сети. Если он включён, а поиск его не видит, — «Ввести адрес вручную»";
    }

    /**
     * Имя телефона для компьютера: «Samsung SM-S911B», «Google Pixel 7». Его видит
     * владелец в программе, когда решает, кого выгнать, — поэтому производитель с
     * большой буквы. У части телефонов модель уже начинается с производителя
     * («HTC One») — тогда не повторяем его дважды. Не длиннее 40 знаков.
     */
    static String deviceName() {
        String m = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        if (!m.isEmpty()) m = m.substring(0, 1).toUpperCase(Locale.ROOT) + m.substring(1);
        String n = !m.isEmpty() && model.toLowerCase(Locale.ROOT).startsWith(m.toLowerCase(Locale.ROOT))
                ? model : (m + " " + model).trim();
        if (n.length() > 40) n = n.substring(0, 40).trim();
        return n.isEmpty() ? "Телефон" : n;
    }

    // ---------- как пускает компьютер ----------

    private static String connectionError(String relay) {
        if (!relay.isEmpty()) {
            try {
                if (Url.parse(relay).localRelay())
                    return "Это локальный адрес. Подключи телефон к домашнему Wi-Fi и повтори вход. "
                            + "Если учебный сеанс закончился, открой «Проверка VPS» и отсканируй новый QR-код.";
            } catch (IOException ignored) { }
        }
        return !relay.isEmpty()
                ? "Не удалось подключиться через VPS. Проверь, разрешена ли эта сеть и не истёк ли срок доступа. "
                    + "Если включён VPN, попробуй без него."
                : "Компьютер не отвечает. Проверь подключение к сети и доступ на компьютере.";
    }

    // Идёт вопрос /auth — второе нажатие на ту же карточку его не дублирует.
    private boolean authBusy;
    // Когда и куда последний раз вошли без кода. Если компьютер тут же снова отверг
    // пропуск, по кругу «вошёл — выгнали — вошёл» не ходим: показываем страницу кода.
    private long quietAt;
    private String quietKey = "";

    /**
     * Войти на компьютер, для которого нет действующего пропуска. Сначала спрашиваем
     * /auth: из домашней сети программа с кодом из аутентификатора пускает без кода —
     * тогда входим молча и сразу подключаемся. Иначе — страница кода, с текстом под
     * способ входа. pin — код из ссылки (null — нет): страница откроется и сразу его отправит.
     */
    private void enter(Target t, String pin) {
        if (authBusy) return;
        authBusy = true;
        final String[] addrs = addrs(t);
        final String dev = deviceName(), old = oldToken(t);
        if (firstAddr(addrs).isEmpty()) {
            authBusy = false;
            tip(notHere(t.name.isEmpty() ? shortAddr(t.lan) : t.name));
            return;
        }
        final String key = Pc.norm(t.lan) + "|" + Pc.norm(t.home) + "|" + Pc.norm(t.relay);
        final boolean again = key.equals(quietKey) && SystemClock.elapsedRealtime() - quietAt < 20000;
        // Страница адреса сама пишет «Проверяю…»; на списке говорим, что нажатие услышано.
        if (pinView == null) tip("Подключаюсь к " + (t.name.isEmpty() ? shortAddr(firstAddr(addrs)) : t.name) + "…");
        final View origin = pinView;
        new Thread(() -> {
            final Api.LoginTarget target;
            try {
                target = Api.findLogin(addrs);
            } catch (IOException e) {
                final boolean keyBad = e instanceof KeyMismatchException;
                final String message = keyBad ? KeyMismatchException.TEXT : connectionError(t.relay);
                ui.post(() -> {
                    authBusy = false;
                    if (isFinishing() || isDestroyed() || origin != pinView) return;
                    if (addrErr != null) addrSay(message, true);
                    else if (keyBad) tip(message);
                    else new MenuDialog(this, R.drawable.ic_wifi, "Нет связи с компьютером")
                            .message(message).primary("Повторить", () -> enter(t, null)).close("Закрыть").open();
                });
                return;
            }
            Api.AuthInfo info = target.info;
            Url at = target.url;
            Zhurnal.w("вход: " + at + " — " + (info.home ? "дома" : "не дома")
                    + (info.both() ? ", логин, пароль и код" : info.password() ? ", логин и пароль" : info.totp() ? ", аутентификатор" : ", постоянный код")
                    + (again ? ", только что отверг пропуск" : ""));
            String token = null, name = null;
            // Дома без кода и без пароля — с аутентификатором и при входе паролем (правила дома одни).
            if (info.home && (info.totp() || info.password()) && !again) {
                try {
                    token = Api.login(at, "", dev, old);
                    name = Api.name(at, token);
                    Zhurnal.w("вход без кода (дома): пропуск получен");
                } catch (IOException e) {
                    token = null;       // не пустил без кода — пусть введёт код
                    Zhurnal.w("вход без кода (дома): не пустил — " + e.getMessage());
                }
            }
            final boolean totp = info.totp();
            final boolean pass = info.password(), both = info.both();
            final String ft = token, fn = name, fat = at.toString();
            ui.post(() -> {
                authBusy = false;
                if (isFinishing() || isDestroyed() || origin != pinView) return;
                if (ft != null) {
                    quietKey = key;
                    quietAt = SystemClock.elapsedRealtime();
                    loggedIn(t, ft, fn, fat);
                    return;
                }
                t.loginTarget = target;
                // Вход паролем — своя страница; код из ссылки (постоянный) тут ни к чему.
                if (pass) {
                    showPass(t, both, totp);
                    return;
                }
                showPin(t, totp);
                if (!totp && pin != null && !pin.isEmpty()) submitPin(t, pin);
            });
        }, "ryadom-auth").start();
    }

    // ---------- обновление ----------

    /** Итоги прошлой установки — один раз, плашкой над списком (drawNote). */
    private void showNotes() {
        String done = store.take(Updater.DONE);
        if (!done.isEmpty()) note("Обновлено до версии " + done, true);
        String err = store.take(Updater.ERR);
        if (!err.isEmpty()) note("Не обновилось: " + low(err), false);
    }

    private void note(String s, boolean ok) {
        noteText = s;
        noteOk = ok;
        // Поверх списка открыта страница — плашку нарисует render, когда её закроют.
        if (pinView == null && settings.isEmpty()) render();
    }

    /** Установщик ответил: отменил или не встало. */
    private final Runnable updNote = () -> {
        if (installing) {
            installing = false;
            hideUpdating();
        }
        showNotes();
    };

    /**
     * Автообновление: версию, скачанную в просмотре, ставим здесь — когда вышел из
     * просмотра на список или только открыл приложение. Посреди просмотра нельзя:
     * установка убивает процесс. Сначала плашка, через полторы секунды — установка.
     * От версии, которую отменил или которая не встала, сами больше не пристаём.
     */
    private void scheduleAuto() {
        if (!Updater.auto(store) || updView != null) return;
        new Thread(() -> {
            PackageInfo pi = Updater.ready(this);
            if (pi == null || Updater.code(pi) == store.lnum(Updater.SKIP, 0) || !Updater.allowed(this)) return;
            ui.post(() -> {
                if (!resumed || pinView != null || updView != null || showDialog != null) return;
                showUpdating(Updater.name(pi));
                ui.postDelayed(autoGo, 1500);
            });
        }, "ryadom-autoupd").start();
    }

    private final Runnable autoGo = this::installNow;

    /** Плашка уже на экране — ставим. Список под ней не нажимается. */
    private void installNow() {
        installing = true;
        ui.removeCallbacks(unstick);
        ui.postDelayed(unstick, 30000);
        Updater.install(this, err -> {
            if (err == null) return;
            installing = false;
            hideUpdating();
            note("Не обновилось: " + low(err), false);
        });
    }

    /** Процесс жив через 30 с — установка не пошла и ответа не было: снимаем плашку. */
    private final Runnable unstick = () -> {
        if (!installing) return;
        installing = false;
        hideUpdating();
        tip("Обновление не встало — нажми «Проверить обновления» в настройках");
    };

    /** После двоеточия — со строчной: «Не обновилось: на телефоне не хватает места.» Сокращения вроде «APK» не трогаем. */
    private static String low(String s) {
        return s.length() > 1 && Character.isUpperCase(s.charAt(0)) && Character.isLowerCase(s.charAt(1))
                ? Character.toLowerCase(s.charAt(0)) + s.substring(1) : s;
    }

    private void showUpdating(String name) {
        if (showDialog != null) showDialog.dismiss();
        hideUpdating();
        FrameLayout v = new FrameLayout(this);
        v.setBackgroundColor(0xCC0D0E10);
        // Под плашкой список не нажимается: подключение всё равно оборвала бы установка.
        v.setClickable(true);
        // Открыться заново само приложение не может — запуск из фона Android запрещает.
        LinearLayout card = MenuUi.column(this);
        int p = Ui.dp(this, 20);
        card.setPadding(p, p, p, p);
        TextView title = Ui.text(this, "Обновление до " + name, 19, Ui.TEXT, true);
        title.setCompoundDrawablePadding(Ui.dp(this, 12));
        title.setCompoundDrawablesRelative(Ui.icon(this, R.drawable.ic_download, Ui.ACCENT_TEXT, Ui.dp(this, 24)), null, null, null);
        title.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(title, MenuUi.lp(-1, -2));
        MenuUi.note(card, "Приложение закроется. После установки открой его снова.");
        ScrollView status = new ScrollView(this);
        status.setBackground(Ui.round(Ui.SURFACE, Ui.dp(this, 20)));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.addView(card, new ScrollView.LayoutParams(-1, -2));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        lp.leftMargin = lp.rightMargin = lp.topMargin = lp.bottomMargin = p;
        v.addView(status, lp);
        root.addView(v, new FrameLayout.LayoutParams(-1, -1));
        updView = v;
    }

    private void hideUpdating() {
        ui.removeCallbacks(unstick);
        if (updView == null) return;
        root.removeView(updView);
        updView = null;
    }

    private final Runnable updClear = () -> setUpd(null);

    private void setUpd(String s) { setUpd(s, Ui.TEXT2, 0); }

    /**
     * Строка версии: что сейчас идёт («Проверяю…») или итог проверки — своим цветом прямо
     * там, куда нажали, как «Последняя версия» у Chrome. Итог через ms мс уходит, и строка
     * снова «Проверить обновления».
     */
    private void setUpd(String s, int color, long ms) {
        ui.removeCallbacks(updClear);
        updState = s;
        updColor = color;
        drawVer();
        if (ms > 0) ui.postDelayed(updClear, ms);
    }

    private void drawVer() {
        if (verAction == null) return;
        verAction.setText(updState != null ? updState : "Проверить обновления");
        verAction.setTextColor(updState != null ? updColor : Ui.ACCENT_TEXT);
    }

    /** До первой привязки доступен публичный выпуск. После — учитываем канал своего ПК. */
    private void checkNow() {
        if (updState != null || updView != null) return;
        Pc p = null;
        for (Pc x : store.pcs()) if (!x.token.isEmpty()) { p = x; break; }      // список уже по свежести
        if (Updater.busy()) { tip("Обновление уже скачивается — подожди немного"); return; }
        String fl = null;
        if (p != null) for (Discovery.Found f : found.values()) if (p.mine(f)) { fl = f.lan(); break; }
        final boolean github = p == null || store.bool(Updater.PUBLIC, false);
        final List<Url> order = github ? java.util.Collections.singletonList(null) : p.order(fl);
        if (order.isEmpty()) { tip("Подключись к своему ПК для проверки локальной версии"); return; }
        final String token = "";
        setUpd("Проверяю…");
        new Thread(() -> {
            Map<String, Object> info = null;
            Url hit = null;
            boolean keyBad = false, answered = false;
            for (Url u : order) {
                try {
                    info = Updater.fetch(this, u, token);
                    hit = u;
                    answered = true;
                    break;
                } catch (IOException e) {
                    if (e instanceof KeyMismatchException) keyBad = true;      // следующий адрес
                }
            }
            if (!answered) {
                final boolean fkey = keyBad;
                ui.post(() -> {
                    setUpd(fkey ? "Ключ компьютера не совпал" : github ? "GitHub не отвечает" : "Не удалось проверить обновления", Ui.DANGER, 4000);
                    if (fkey) tip(KeyMismatchException.TEXT);
                });
                return;
            }
            if (info == null) {
                ui.post(() -> setUpd("Последняя версия", Ui.OK, 3000));
                return;
            }
            String nm = Json.str(info, "name", "");
            PackageInfo have = Updater.ready(this);
            if (have == null || Updater.code(have) < Json.num(info, "code", 0)) {
                try {
                    Updater.download(this, hit, token, info, pc -> ui.post(() -> setUpd("Скачиваю " + nm + "… " + pc + "%")));
                } catch (IOException e) {
                    String m = e.getMessage();
                    ui.post(() -> {
                        setUpd(null);
                        tip("Не скачалось: " + (m == null ? "связь оборвалась" : m));
                    });
                    return;
                }
            }
            ui.post(() -> {
                setUpd(null);
                // Пока качалось, ушёл в просмотр — там ставить нельзя; скачанное встанет при выходе.
                if (!resumed || pinView != null) return;
                if (!Updater.canInstall(this)) {
                    tip("Разреши установку и нажми «Проверить обновления» ещё раз");
                    return;
                }
                showUpdating(nm);
                installNow();
            });
        }, "ryadom-update").start();
    }

    // ---------- «Назад» ----------

    private void menuBack() {
        if (pinView!=null) hidePin();
        else preferences("Настройки".equals(settings) ? "" : "Настройки");
    }

    private void preferences(String page) {
        savedAttempt++;
        cancelMirror();
        settings=page;
        verAction=null;
        setBack(!page.isEmpty());
        scroll.scrollTo(0,0);
        if(page.isEmpty()){render();return;}
        list.removeAllViews();
        MenuUi.title(list,page,this::menuBack,null);
        if("Настройки".equals(page)){
            MenuUi.section(list,"Трансляция");
            LinearLayout stream=MenuUi.card(list);
            setting(stream,R.drawable.ic_menu,"Панель и быстрые действия");
            setting(stream,R.drawable.ic_quality,"Качество видео");
            setting(stream,R.drawable.ic_cursor,"Курсор и жесты");
            setting(stream,R.drawable.ic_mic,"Звук и микрофон");
            setting(stream,R.drawable.ic_gamepad,"Геймпад");
            if (Build.VERSION.SDK_INT>=30 && checkSelfPermission(AdbWifi.PERM)==android.content.pm.PackageManager.PERMISSION_GRANTED) {
                MenuUi.section(list,"Экран телефона на ПК");
                MenuUi.toggle(MenuUi.card(list),R.drawable.ic_wifi,"Включать отладку по Wi-Fi дома",AdbWifi.auto(this),on->{
                    store.commitBool(AdbWifi.AUTO,on);
                    if(on)AdbWifi.plan(this);
                });
            }
            MenuUi.section(list,"Приложение");
            LinearLayout app=MenuUi.card(list);
            setting(app,R.drawable.ic_download,"Обновления");
            setting(app,R.drawable.ic_file_text,"Журнал и диагностика");
            setting(app,R.drawable.ic_help,"Помощь");
            MenuUi.note(list,"Компьютер рядом · "+myName);
        } else if ("Обновления".equals(page)) {
            MenuUi.section(list,"Установлена версия "+myName);
            LinearLayout opts=MenuUi.card(list);
            verAction=MenuUi.row(opts,R.drawable.ic_refresh,"",this::checkNow);
            drawVer();
            MenuUi.toggle(opts,R.drawable.ic_download,"Обновлять автоматически",Updater.auto(store),v->store.putBool(Updater.AUTO,v));
            MenuUi.note(list,"Новая версия устанавливается после выхода из трансляции.");
        } else if ("Журнал и диагностика".equals(page)) {
            MenuUi.gap(list,16);
            LinearLayout opts=MenuUi.card(list);
            MenuUi.row(opts,R.drawable.ic_file_text,"Открыть журнал",()->ZhurnalApp.show(this));
            MenuUi.toggle(opts,R.drawable.ic_chart,"Записывать для проверки",store.bool(Diag.KEY,true),v->store.putBool(Diag.KEY,v));
            MenuUi.note(list,"При включённой записи во время трансляции на твой ПК каждые 10 секунд отправляются показатели видео, звука и сети.");
        } else if("Помощь".equals(page)){
            MenuUi.section(list,"Подключить компьютер");
            MenuUi.note(list,"На ПК включи доступ. На телефоне отсканируй QR-код с его экрана или введи адрес вручную.");
            MenuUi.section(list,"Показать телефон на ПК");
            MenuUi.note(list,"Сначала войди на свой ПК. Подключи оба устройства к одной сети Wi-Fi. Когда доступно несколько компьютеров, выбери нужный из списка.");
            MenuUi.note(list,PAIR_BY_CODE);
            MenuUi.section(list,"Жесты");
            MenuUi.gestures(list);
        } else HomeOptions.draw(list,page,store);
    }

    private void setting(LinearLayout box,int icon,String title) {
        MenuUi.row(box,icon,title,()->preferences(title));
    }

    private void setBack(boolean pinShown) {
        if (pinShown) cancelMirror();
        if (pinShown && showDialog != null) showDialog.dismiss();
        if (Build.VERSION.SDK_INT < 33) return;
        OnBackInvokedDispatcher d = getOnBackInvokedDispatcher();
        if (pinShown && backCb == null) {
            backCb = this::menuBack;
            d.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCb);
        } else if (!pinShown && backCb != null) {
            d.unregisterOnBackInvokedCallback(backCb);
            backCb = null;
        }
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (pinView != null || !settings.isEmpty()) menuBack();
        else super.onBackPressed();
    }
}
