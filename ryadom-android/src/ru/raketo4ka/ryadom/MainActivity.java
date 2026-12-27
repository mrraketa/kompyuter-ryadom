package ru.raketo4ka.ryadom;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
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
import android.text.TextPaint;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.Animation;
import android.view.animation.LinearInterpolator;
import android.view.animation.RotateAnimation;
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
    private int savedAttempt;
    private long foundEpoch;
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
    private AlertDialog showDialog;
    // Итог прошлой установки — плашкой над списком, пока не нажал «Понятно» (null — нет).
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
        discovery = new Discovery(f -> {
            long net = WifiNet.epoch();
            ui.post(() -> { if (resumed && net == WifiNet.epoch()) addFound(f); });
        });
        discovery.tokens = store::tokens;
        Zhurnal.often("поиск", "поиск: ищу компьютеры в этой сети, сеть: " + Diag.net(this));
        try { discovery.start(); } catch (IOException e) { Zhurnal.w("поиск: не запустился — " + e.getMessage()); }
        warmLast();
        ui.postDelayed(pruneFound, 2000);
        // Вернулся в список (из просмотра, из другого приложения) — ищем заново и снова
        // честно пишем «Ищу…»: сеть могла смениться.
        searchFrom = SystemClock.elapsedRealtime();
        ui.removeCallbacks(searchDone);
        ui.postDelayed(searchDone, SEARCH_MS);
        queueRender();
        ui.removeCallbacks(bootHint);
        ui.postDelayed(bootHint, 1500);
    }

    /**
     * Т-22: «Отладка по Wi-Fi сама» включена, а после включения телефона приложение само не
     * запустилось — прошивка не даёт автозапуск. Сказать и отвести в его настройку, иначе
     * компьютер не найдёт телефон по Wi-Fi, пока приложение не откроют, и непонятно почему.
     */
    private final Runnable bootHint = () -> {
        if (!resumed || installing || pinView != null || updView != null || showDialog != null || !AdbWifi.bootBlocked(this)) return;
        Ui.show(new AlertDialog.Builder(this)
                .setTitle("Разреши автозапуск")
                .setMessage("После включения телефона «Рядом» не запустился сам — так настроена прошивка. "
                        + "Пока приложение не откроешь, телефон сам не включит «Отладку по Wi‑Fi», и компьютер "
                        + "не найдёт его по Wi‑Fi. Включи для «Рядом» автозапуск, а в экономии батареи — «Без ограничений».")
                .setPositiveButton("Открыть настройки", (d, w) -> AdbWifi.openAutostart(this))
                .setNegativeButton("Позже", null)
                .setNeutralButton("Не напоминать", (d, w) -> {
                    store.commitBool(AdbWifi.NOHINT, true);
                    Zhurnal.w("отладка по Wi-Fi: подсказку про автозапуск попросили больше не показывать");
                }));
    };

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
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
            if (pinView == null) render();
        }, 150);
    }

    // ---------- список ----------

    private void render() {
        list.removeAllViews();
        TextView title = Ui.text(this, getString(R.string.app_full), 28, Ui.TEXT, true);
        list.addView(title);
        TextView sub = Ui.text(this, "Выбери компьютер из списка или наведи камеру на QR-код с его экрана.", 15, Ui.TEXT2, false);
        sub.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 18));
        list.addView(sub);
        TextView scan = Ui.button(this, "Сканировать QR-код", true);
        int side = Ui.dp(this, 22);
        scan.setCompoundDrawablesRelative(Ui.icon(this, R.drawable.ic_scan_qr, 0xFFFFFFFF, side), null, null, null);
        scan.setCompoundDrawablePadding(Ui.dp(this, 10));
        scan.setOnClickListener(v -> startActivityForResult(new Intent(this, QrScanActivity.class), REQ_SCAN));
        LinearLayout.LayoutParams scanParams = new LinearLayout.LayoutParams(-1, -2);
        scanParams.bottomMargin = Ui.dp(this, 16);
        list.addView(scan, scanParams);
        if (noteText != null) drawNote();

        List<Pc> saved = store.pcs();
        List<Pc> shownSaved = new ArrayList<>();

        boolean empty = found.isEmpty() && saved.isEmpty();
        section("В этой сети");
        if (found.isEmpty()) {
            if (SystemClock.elapsedRealtime() - searchFrom < SEARCH_MS) drawSearching();
            else if (!empty) {
                // Поиск идёт и дальше: найдётся — карточка появится как обычно. В пустом списке
                // строку не пишем: то же, только подробнее, говорит карточка прямо под ней.
                TextView h = Ui.text(this, "Автопоиск пока ничего не нашёл. Нажми «Подключиться» у сохранённого компьютера.", 14, Ui.TEXT2, false);
                h.setLineSpacing(0, 1.15f);
                h.setPadding(0, 0, 0, Ui.dp(this, 12));
                list.addView(h);
            }
        }
        // Сначала — кто подтвердился (mine), и только потом догадки по адресу (Т-12): иначе
        // ПК, сменивший IP, мог бы отдать свою запись чужому ответу с его прежнего адреса.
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
            card(name, f.ip, "в этой сети", Ui.OK, () -> {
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
                    sv != null && !sv.token.isEmpty() ? () -> showMine(sv, f.lan()) : null);
        }

        List<Pc> rest = new ArrayList<>();
        for (Pc x : saved) if (!shownSaved.contains(x)) rest.add(x);
        if (!rest.isEmpty()) {
            section("Сохранённые");
            // «Показать мой экран» и здесь (23.11): с VPN, который не пускает в домашнюю сеть,
            // поиск компьютер не находит — просьба тогда идёт через постоянный адрес. Только
            // когда телефон в Wi-Fi: экран компьютер всё равно берёт по домашней сети.
            boolean wifiNow = !WifiNet.ownV4().isEmpty();
            for (Pc x : rest) {
                // Из интернета — постоянный адрес или свой сервер (труба на VPS).
                boolean far = !x.home.isEmpty() || !x.relay.isEmpty();
                String addr = shortAddr(!x.home.isEmpty() ? x.home : !x.relay.isEmpty() ? x.relay : x.lan);
                String st = x.training ? "Только через учебный VPS" : far ? "через интернет" : "по Wi-Fi";
                card(x.name.isEmpty() ? addr : x.name, addr, st, Ui.TEXT2, () -> {
                    if (x.token.isEmpty()) enter(Target.of(x), null);
                    else connect(x, null);
                }, () -> askRemove(x), !x.training && !x.token.isEmpty() && far && wifiNow ? () -> showMine(x, null) : null, x.training ? 0 : x.lastConnection);
            }
        }

        if (empty) {
            // Называем переключатель, который открывает доступ: «Показать телефон» на компьютере
            // показывает там телефон, а к самому компьютеру не пускает.
            TextView e = Ui.text(this, "Открой на компьютере программу «Компьютер рядом» и включи «Доступ к этому компьютеру». "
                    + "Если телефон в той же сети Wi‑Fi, компьютер появится здесь сам.\n\n"
                    + "Не дома — открой на телефоне постоянный адрес компьютера и нажми на странице "
                    + "«Открыть в приложении» или введи адрес вручную.", 15, Ui.TEXT2, false);
            e.setLineSpacing(0, 1.2f);
            // Вне дома ввести адрес — главное, что можно сделать на этом экране, поэтому это
            // главная кнопка прямо в карточке, а не ссылка под ней (как на ноутбуке). Поля и
            // скругление — как у карточек компьютеров (16 и 28): углы кнопки (14) вложены почти ровно.
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            int p = Ui.dp(this, 16);
            c.setPadding(p, Ui.dp(this, 18), p, p);
            c.setBackground(Ui.round(Ui.SURFACE, Ui.dp(this, 28)));
            e.setPadding(Ui.dp(this, 2), 0, Ui.dp(this, 2), 0);
            c.addView(e);
            TextView go = Ui.button(this, "Ввести адрес вручную", false);
            go.setOnClickListener(v -> askAddress());
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-1, -2);
            glp.topMargin = Ui.dp(this, 18);
            c.addView(go, glp);
            list.addView(c, new LinearLayout.LayoutParams(-1, -2));
        }

        // «Добавить» — сразу под списком, как у Moonlight и RD Client: внизу экрана, за пустотой
        // в полэкрана, ссылку принимали за подвал. Пружина теперь между ней и версией — строка
        // версии по-прежнему прижата к низу.
        LinearLayout manual = new LinearLayout(this);
        manual.setGravity(Gravity.CENTER_VERTICAL);
        manual.setMinimumHeight(Ui.dp(this, 48));
        // Черта плюса начинается в 3dp от края его клетки: с отступом 1dp она встаёт ровно
        // под буквы заголовков разделов (у тех 4dp).
        manual.setPadding(Ui.dp(this, 1), 0, Ui.dp(this, 12), 0);
        float mr = Ui.dp(this, 12);
        manual.setBackground(Ui.press(Ui.round(0, mr), mr));
        View plus = new View(this);
        plus.setBackground(Ui.icon(this, R.drawable.ic_plus, Ui.ACCENT_TEXT, Ui.dp(this, 18)));
        manual.addView(plus, new LinearLayout.LayoutParams(Ui.dp(this, 18), Ui.dp(this, 18)));
        LinearLayout.LayoutParams mtp = new LinearLayout.LayoutParams(-2, -2);
        mtp.leftMargin = Ui.dp(this, 8);
        manual.addView(Ui.text(this, "Ввести адрес вручную", 14, Ui.ACCENT_TEXT, false), mtp);
        manual.setClickable(true);
        manual.setOnClickListener(v -> askAddress());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-2, -2);
        mlp.topMargin = Ui.dp(this, 8);
        // В пустом списке то же действие — кнопкой в карточке: вторая ссылка рядом лишняя.
        if (!empty) list.addView(manual, mlp);

        View spring = new View(this);
        list.addView(spring, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Версия и ручная проверка: обновление берётся с компьютера, к которому подключались последним.
        LinearLayout vr = new LinearLayout(this);
        vr.setGravity(Gravity.CENTER);
        vr.setMinimumHeight(Ui.dp(this, 48));
        vr.addView(Ui.text(this, "Версия " + myName + "  ·  ", 13, Ui.TEXT2, false));
        verAction = Ui.text(this, "", 13, Ui.ACCENT_TEXT, false);
        vr.addView(verAction);
        drawVer();
        vr.setOnClickListener(v -> checkNow());
        list.addView(vr, new LinearLayout.LayoutParams(-1, -2));
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            TextView keys = Ui.text(this, "Ввод с клавиатуры ПК", 13, Ui.ACCENT_TEXT, false);
            keys.setGravity(Gravity.CENTER);
            keys.setMinHeight(Ui.dp(this, 48));
            keys.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Ввод с клавиатуры ПК")
                .setMessage(getString(R.string.pc_typing_info) + "\n\nВ специальных возможностях включи «Рядом · ввод с ПК» и заново открой показ телефона на компьютере. Кнопка быстрого доступа не нужна. Отключить ввод можно там же.")
                .setNegativeButton("Назад", null)
                .setPositiveButton("Открыть настройки", (d, w) -> {
                    try { startActivity(new android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
                    catch (android.content.ActivityNotFoundException ignored) { }
                }).show());
            list.addView(keys, new LinearLayout.LayoutParams(-1, -2));
        }
        // Журнал (Т-6) — неброско, под версией: нужен, когда просят прислать, что случилось.
        TextView log = Ui.text(this, "Журнал", 13, Ui.TEXT2, false);
        log.setGravity(Gravity.CENTER);
        log.setMinHeight(Ui.dp(this, 40));
        log.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        float lr = Ui.dp(this, 12);
        log.setBackground(Ui.press(Ui.round(0, lr), lr));
        log.setClickable(true);
        log.setOnClickListener(v -> ZhurnalApp.show(this));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-2, -2);
        llp.gravity = Gravity.CENTER_HORIZONTAL;
        list.addView(log, llp);
    }

    /**
     * «Ищу компьютеры…» с крутящимся кольцом (Tabler loader-2): одно многоточие читалось
     * как застывший текст. Кольцо — анимация View, а не Animator: после перерисовки списка
     * старая строка выпадает из окна, и её анимация останавливается вместе с ней. Анимации
     * в системе выключены — кольцо стоит, текст тот же.
     */
    private void drawSearching() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, 0, 0, Ui.dp(this, 12));
        int sz = Ui.dp(this, 16);
        View ring = new View(this);
        ring.setBackground(Ui.icon(this, R.drawable.ic_loader, Ui.TEXT2, sz));
        r.addView(ring, new LinearLayout.LayoutParams(sz, sz));
        if (ValueAnimator.areAnimatorsEnabled()) {
            RotateAnimation a = new RotateAnimation(0, 360, Animation.RELATIVE_TO_SELF, 0.5f,
                    Animation.RELATIVE_TO_SELF, 0.5f);
            a.setDuration(1000);
            a.setInterpolator(new LinearInterpolator());
            a.setRepeatCount(Animation.INFINITE);
            ring.startAnimation(a);
        }
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
        tlp.leftMargin = Ui.dp(this, 8);
        r.addView(Ui.text(this, "Ищу компьютеры в этой сети Wi‑Fi…", 14, Ui.TEXT2, false), tlp);
        list.addView(r);
    }

    /**
     * Итог установки — карточкой в самом списке, как сообщает об обновлении Telegram.
     * Системный тост был белой капсулой на тёмном экране, а «Не обновилось» — серым
     * системным окном. Висит, пока не нажал «Понятно»: прочитать успевает каждый.
     */
    private void drawNote() {
        LinearLayout c = new LinearLayout(this);
        c.setGravity(Gravity.CENTER_VERTICAL);
        int p = Ui.dp(this, 8);
        // Текст — в 16dp от краёв; справа меньше: у «Понятно» свои поля.
        c.setPadding(Ui.dp(this, 16), p, p, p);
        c.setBackground(Ui.round(Ui.SURFACE, Ui.dp(this, 18)));
        TextView t = Ui.text(this, noteText, 15, noteOk ? Ui.OK : Ui.DANGER, false);
        t.setPadding(0, p, 0, p);
        t.setLineSpacing(0, 1.15f);
        c.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView ok = Ui.text(this, "Понятно", 15, Ui.ACCENT_TEXT, true);
        ok.setGravity(Gravity.CENTER);
        ok.setMinHeight(Ui.dp(this, 48));
        ok.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        float r = Ui.dp(this, 24);
        ok.setBackground(Ui.press(Ui.round(0, r), r));
        ok.setOnClickListener(v -> {
            noteText = null;
            render();
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(-2, -2);
        olp.leftMargin = Ui.dp(this, 8);
        c.addView(ok, olp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = Ui.dp(this, 12);
        list.addView(c, lp);
    }

    private void section(String s) {
        TextView t = Ui.text(this, s.toUpperCase(), 12, Ui.TEXT2, true);
        t.setLetterSpacing(0.06f);
        t.setPadding(Ui.dp(this, 4), Ui.dp(this, 8), 0, Ui.dp(this, 10));
        list.addView(t);
    }

    /**
     * Карточка компьютера. Раскладка одна на все карточки, с «⋮» и без: имя во всю ширину
     * сверху, под ним адрес и статус, справа от них «Подключиться» — низом вровень с последней
     * строкой. Раньше кнопка стояла справа от всей колонки: имени оставалось 130dp, и
     * WIN-F9Q0P3MUHIS ломался по дефису, а у сохранённой «⋮» сталкивал кнопку вниз — соседние
     * кнопки стояли по-разному, и карточки выходили разной высоты.
     */
    private void card(String name, String addr, String status, int statusColor, Runnable go, Runnable longPress) {
        card(name, addr, status, statusColor, go, longPress, null);
    }

    /** show — «Показать мой экран» (docs/pokaz.md); null — кнопки нет. */
    private void card(String name, String addr, String status, int statusColor, Runnable go, Runnable longPress, Runnable show) {
        card(name, addr, status, statusColor, go, longPress, show, 0);
    }

    private void card(String name, String addr, String status, int statusColor, Runnable go, Runnable longPress, Runnable show, long connected) {
        FrameLayout c = new FrameLayout(this);
        // Скругление карточки = скругление квадрата значка + отступ (12 + 16): углы вложены
        // друг в друга с ровным просветом, как у Apple и Windows 11. При 18dp просвет в углу
        // выходил шире, чем по сторонам, и квадрат сидел в карточке криво.
        float r = Ui.dp(this, 28);
        c.setBackground(Ui.press(Ui.round(Ui.SURFACE, r), r));
        c.setClickable(true);
        c.setOnClickListener(v -> go.run());
        if (longPress != null) {
            c.setOnLongClickListener(v -> { longPress.run(); return true; });
            // Убрать сохранённый — видимой кнопкой «⋮», как у Parsec и AnyDesk: спрятанное
            // долгое нажатие для хозяина то же, что убранная функция; теперь оно её только
            // дублирует. Пункт один — сразу вопрос, без меню: PopupMenu вышел бы серым системным.
            FrameLayout dots = new FrameLayout(this);
            View di = new View(this);
            di.setBackground(Ui.icon(this, R.drawable.ic_dots_v, Ui.TEXT2, Ui.dp(this, 20)));
            dots.addView(di, new FrameLayout.LayoutParams(Ui.dp(this, 20), Ui.dp(this, 20), Gravity.CENTER));
            float dr = Ui.dp(this, 24);
            dots.setBackground(Ui.press(Ui.round(0, dr), dr));
            dots.setContentDescription("Убрать из списка");
            dots.setOnClickListener(v -> longPress.run());
            // «⋮» — в самом углу: поле 48dp заходит на отступы карточки, значок в 14dp от краёв.
            // Над «Подключиться», а не в один ряд с ней — иначе колонка текста сужается вдвое.
            // Добавлен раньше содержимого: где поле накрывает верх кнопки, нажатие достаётся кнопке.
            c.addView(dots, new FrameLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48), Gravity.TOP | Gravity.END));
        }

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        int p = Ui.dp(this, 16);
        top.setPadding(p, p, p, p);
        View ic = new View(this);
        int is = Ui.dp(this, 46);
        // Синий значок на бледно-синем квадрате — как на компьютере и ноутбуке.
        ic.setBackground(Ui.round(Ui.ACCENT_DIM, Ui.dp(this, 12)));
        FrameLayout icBox = new FrameLayout(this);
        icBox.addView(ic, new FrameLayout.LayoutParams(is, is));
        View glyph = new View(this);
        glyph.setBackground(Ui.icon(this, R.drawable.ic_desktop, Ui.ACCENT_TEXT, Ui.dp(this, 24)));
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24), Gravity.CENTER);
        icBox.addView(glyph, glp);
        top.addView(icBox, new LinearLayout.LayoutParams(is, is));

        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.setPadding(Ui.dp(this, 12), 0, 0, 0);
        // Имя — одной строкой: по концу имени компьютеры и различают. Не влезает в 18sp —
        // мельче, до 15sp; не влезает и так — перенос после дефиса (пробел нулевой ширины),
        // а не посреди имени.
        Fit n = new Fit(this, name, name.replace("-", "-\u200B"), 18, 15, Ui.TEXT, true);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
        // Справа от имени — угол с «⋮»: его поле 48dp минус отступ карточки 16.
        if (longPress != null) nlp.rightMargin = Ui.dp(this, 32);
        txt.addView(n, nlp);

        LinearLayout low = new LinearLayout(this);
        low.setOrientation(LinearLayout.HORIZONTAL);
        // Адрес и статус — низом вровень с низом кнопки.
        low.setGravity(Gravity.BOTTOM);
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        TextView a = Ui.text(this, addr, 13, Ui.TEXT2, false);
        a.setMaxLines(2);
        a.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Отдаём адресу всю строку, иначе последняя цифра порта уезжает под IP.
        txt.addView(a, new LinearLayout.LayoutParams(-1, -2));
        // Статус — своей строкой и целиком: в строку с адресом он не влезал и рвался посреди
        // фразы («8796 · не» / «найден в этой сети»). Отдельной строкой у всех карточек — так
        // у всех по три строки и одна высота. Пробелы неразрывные; не влезет и так (узкий
        // экран) — перенос, но без висячих «не» и «в».
        Fit st = new Fit(this, status.replace(' ', '\u00A0'), status.replaceAll("(^|\\s)(\\S{1,2}) ", "$1$2\u00A0"),
                13, 13, statusColor, false);
        st.setPadding(0, Ui.dp(this, 2), 0, 0);
        meta.addView(st);
        low.addView(meta, new LinearLayout.LayoutParams(0, -2, 1f));

        // Карточка и так нажимается целиком, поэтому кнопка компактная и сбоку, как на ноутбуке:
        // на экран входит больше компьютеров. Залитая синяя — только у найденного в этой
        // сети. У сохранённого тональная: его адрес может и ответить, но заранее это не известно.
        boolean here = statusColor == Ui.OK;
        TextView b = Ui.text(this, "Подключиться", 15, here ? 0xFFFFFFFF : Ui.ACCENT_TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setMinHeight(Ui.dp(this, 40));
        b.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        float br = Ui.dp(this, 20);
        b.setBackground(Ui.press(Ui.round(here ? Ui.ACCENT : Ui.ACCENT_DIM, br), br));
        b.setClickable(true);
        b.setOnClickListener(v -> go.run());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
        blp.leftMargin = Ui.dp(this, 8);
        low.addView(b, blp);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, -2);
        // Зазор, чтобы длинное имя, что проходит над кнопкой, не легло на неё вплотную.
        llp.topMargin = Ui.dp(this, 4);
        txt.addView(low, llp);
        if (connected > 0 && connected <= System.currentTimeMillis()) {
            String time = new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()).format(new java.util.Date(connected));
            txt.addView(Ui.text(this, "Последнее подключение · " + time, 12, Ui.TEXT2, false));
        }
        if (show != null) {
            // Под строкой с «Подключиться», на всю ширину колонки: обратное направление —
            // экран телефона на этом компьютере. Тональная: главное действие карточки — «Подключиться».
            TextView sb = Ui.text(this, "Показать мой экран", 15, Ui.ACCENT_TEXT, true);
            sb.setGravity(Gravity.CENTER);
            sb.setSingleLine(true);
            sb.setMinHeight(Ui.dp(this, 40));
            sb.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
            sb.setBackground(Ui.press(Ui.round(Ui.ACCENT_DIM, br), br));
            sb.setClickable(true);
            sb.setContentDescription("Показать экран этого телефона на компьютере");
            sb.setOnClickListener(v -> show.run());
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.topMargin = Ui.dp(this, 10);
            txt.addView(sb, slp);
        }
        top.addView(txt, new LinearLayout.LayoutParams(0, -2, 1f));
        c.addView(top, new FrameLayout.LayoutParams(-1, -2));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = Ui.dp(this, 12);
        list.addView(c, lp);
    }

    /**
     * Строка карточки, что сама подбирает вид под ширину. Ширину знает только измерение:
     * её делят значок, кнопка и «⋮», а при повороте список не перерисовывается. Сначала —
     * одной строкой, от крупного кегля к мелкому с шагом 1sp; не встало и мелким — запасной
     * текст в две строки. Встроенный автоподбор TextView тут не годится: когда разрешены две
     * строки, он берёт крупный кегль в две, а нужно сперва мельче, но в одну.
     */
    private static final class Fit extends TextView {
        private final String one, two;
        private final float big, small;
        private int fitW = -1;

        Fit(Context c, String one, String two, float big, float small, int color, boolean bold) {
            super(c);
            this.one = one;
            this.two = two;
            this.big = big;
            this.small = small;
            setTextColor(color);
            if (bold) setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            setEllipsize(android.text.TextUtils.TruncateAt.END);
            // Запасной текст в две строки — поровну, а не «длинная строка и огрызок».
            setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED);
            show(one, big, 1);
        }

        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws) - getCompoundPaddingLeft() - getCompoundPaddingRight();
            // Подбираем заново, только когда сменилась ширина: show() внутри измерения просит
            // новую раскладку, и на той же ширине круг бы не кончался.
            if (MeasureSpec.getMode(ws) != MeasureSpec.UNSPECIFIED && w > 0 && w != fitW) {
                fitW = w;
                pick(w);
            }
            super.onMeasure(ws, hs);
        }

        private void pick(int w) {
            TextPaint tp = new TextPaint(getPaint());
            for (float s = big; s >= small; s -= 1) {
                tp.setTextSize(px(s));
                if (Math.ceil(tp.measureText(one)) <= w) {
                    show(one, s, 1);
                    return;
                }
            }
            // Одной строкой не встало и мелким: переносим — самым крупным кеглем, при котором
            // каждый кусок между переносами встаёт в строку целиком, а не рвётся посреди слова.
            for (float s = big; s >= small; s -= 1) {
                tp.setTextSize(px(s));
                boolean ok = true;
                for (String part : two.split("[ \n\u200B]")) if (Math.ceil(tp.measureText(part)) > w) ok = false;
                if (ok) {
                    show(two, s, 2);
                    return;
                }
            }
            show(two, small, 2);
        }

        private float px(float sp) {
            return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, getResources().getDisplayMetrics());
        }

        private void show(String s, float sp, int lines) {
            if (!s.contentEquals(getText())) setText(s);
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            setMaxLines(lines);
        }
    }

    private static String shortAddr(String a) {
        try { return Url.parse(a).shortText(); } catch (IOException e) { return a; }
    }

    private void askRemove(Pc p) {
        Ui.show(new AlertDialog.Builder(this)
                .setTitle("Убрать «" + (p.name.isEmpty() ? shortAddr(!p.lan.isEmpty() ? p.lan : !p.relay.isEmpty() ? p.relay : p.home) : p.name) + "» из списка?")
                .setMessage("Чтобы подключиться снова, понадобится код доступа.")
                .setPositiveButton("Убрать", (d, w) -> { store.remove(p); render(); })
                .setNegativeButton("Отмена", null));
    }

    // ---------- ввод адреса ----------

    private EditText addrEdit;
    private TextView addrErr, addrGo;
    private boolean addrBusy;

    /**
     * Адрес — страницей, как соседний шаг «Код доступа» и как на ноутбуке: клавиатура
     * открывается сама, «Дальше» неактивна, пока поле пустое, ошибка — строкой под полем.
     */
    private void askAddress() {
        savedAttempt++;
        hidePin();
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 20);
        v.setPadding(p, Ui.dp(this, 8), p, p);

        TextView back = Ui.text(this, "Назад", 16, Ui.TEXT, false);
        back.setCompoundDrawablesRelative(Ui.icon(this, R.drawable.ic_back, Ui.TEXT, Ui.dp(this, 24)), null, null, null);
        back.setCompoundDrawablePadding(Ui.dp(this, 6));
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setMinHeight(Ui.dp(this, 48));
        back.setOnClickListener(x -> hidePin());
        v.addView(back, new LinearLayout.LayoutParams(-2, -2));

        TextView h = Ui.text(this, "Адрес компьютера", 28, Ui.TEXT, true);
        h.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 8));
        v.addView(h);
        TextView s = Ui.text(this, "Адрес показан на ПК рядом с QR-кодом. Дома введи только IP и порт, например 192.168.1.5:8787. "
                + "Для входа через интернет вставь полный адрес с https://", 15, Ui.TEXT2, false);
        s.setLineSpacing(0, 1.15f);
        v.addView(s);

        EditText e = new EditText(this);
        e.setHint("192.168.1.5:8787 или https://…");
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        e.setImeOptions(EditorInfo.IME_ACTION_GO);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.TEXT2);
        // Рамка как у ячеек кода доступа: в фокусе синяя 2dp, иначе серая 1dp.
        StateListDrawable fbg = new StateListDrawable();
        fbg.addState(new int[] { android.R.attr.state_focused },
                Ui.roundStroke(Ui.SURFACE, Ui.ACCENT, Ui.dp(this, 2), Ui.dp(this, 14)));
        fbg.addState(new int[0], Ui.roundStroke(Ui.SURFACE, Ui.LINE, Ui.dp(this, 1), Ui.dp(this, 14)));
        e.setBackground(fbg);
        e.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 56));
        elp.topMargin = Ui.dp(this, 24);
        v.addView(e, elp);

        // Строка под полем: «Проверяю…» серым или ошибка красным; пустая не занимает места.
        TextView err = Ui.text(this, "", 14, Ui.DANGER, false);
        err.setPadding(0, Ui.dp(this, 8), 0, 0);
        err.setVisibility(View.GONE);
        v.addView(err, new LinearLayout.LayoutParams(-1, -2));

        TextView go = Ui.button(this, "Дальше", true);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-1, -2);
        glp.topMargin = Ui.dp(this, 16);
        v.addView(go, glp);
        go.setOnClickListener(x -> submitAddr());
        // «Перейти» на клавиатуре — то же, что «Дальше».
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
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(Ui.BG);
        sv.setClickable(true);
        sv.addView(v, new ScrollView.LayoutParams(-1, -2));
        root.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        pinView = sv;
        addrEdit = e;
        addrErr = err;
        addrGo = go;
        drawAddrGo();
        showKb(e);
        setBack(true);
    }

    /** «Дальше» нажимается, только когда есть что проверять и проверка не идёт. */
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
        addrErr.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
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
                                + u.host + ":" + u.port + " и нажми «Дальше».", true);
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
            Ui.show(new AlertDialog.Builder(this).setTitle("Локальный адрес")
                    .setMessage(LOCAL_ADDRESS).setPositiveButton("Понятно", null));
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
        Ui.show(new AlertDialog.Builder(this)
                .setTitle("Подключиться к " + u.shortText() + "?")
                .setMessage((u.localRelay() ? "Этот адрес работает в домашней сети. Подключи телефон к домашнему Wi-Fi.\n\n" : "")
                        + "Подтверди, только если QR-код или ссылка открыты на твоём компьютере.")
                .setPositiveButton("Да, мой", (d, w) -> openLink(t, u, l))
                .setNegativeButton("Нет", null));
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
        if (!resumed || showDialog != null || pinView != null || updView != null || installing) return;
        AlertDialog.Builder prompt = new AlertDialog.Builder(this)
                .setNegativeButton("Закрыть", null)
                .setPositiveButton("Открыть настройки", (d, w) -> openWifiDebugging());
        if (!AdbWifi.canRequest(this)) {
            Zhurnal.w("показать мой экран: просим включить отладку вручную");
            if (Build.VERSION.SDK_INT >= 30) {
                showDialog = Ui.show(prompt.setTitle("Включи «Отладку по Wi-Fi»")
                        .setOnDismissListener(d -> { if (showDialog == d) showDialog = null; })
                        .setMessage("Вернись сюда и снова нажми «Показать мой экран». Кабель не нужен.\n\n"
                                + "Если ПК ещё не связан с телефоном\n" + PAIR_BY_CODE));
                return;
            }
            Ui.show(new AlertDialog.Builder(this)
                    .setTitle("Подключи кабель")
                    .setMessage("Разреши отладку по USB на телефоне. На компьютере нажми «Показать телефон».")
                    .setPositiveButton("Понятно", null));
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
        AlertDialog dialog = Ui.show(prompt
                .setTitle("Показать мой экран")
                .setMessage("Готовлю подключение…"));
        if (dialog == null) return;
        showDialog = dialog;
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(View.GONE);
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

    private void requestShow(AlertDialog dialog, List<Url> urls, String token, List<String> ips) {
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

    private void watchShow(AlertDialog dialog, Api.Shown request) throws IOException, InterruptedException {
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
                        dialog.setTitle("denied".equals(state) ? "Телефон отклонил ключ компьютера" : "Свяжи телефон с компьютером");
                        dialog.setMessage(PAIR_BY_CODE + "\n\nМожно и «По USB» с подтверждением на телефоне. "
                                + "Если в «Отладке по Wi-Fi» есть сканер, подойдёт и QR-код.");
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(View.VISIBLE);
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

    private boolean showActive(AlertDialog dialog) {
        return resumed && !isFinishing() && !isDestroyed() && showDialog == dialog && dialog.isShowing();
    }

    private void showMessage(AlertDialog dialog, String text, boolean done) {
        ui.post(() -> {
            if (!showActive(dialog)) return;
            if (done) {
                dialog.dismiss();
                tip(text);
            } else {
                dialog.setTitle("Показать мой экран");
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(View.GONE);
                dialog.setMessage(text);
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
                Ui.show(new AlertDialog.Builder(this).setTitle(name).setMessage(why)
                        .setPositiveButton("Повторить", (d, w) -> connect(current, null))
                        .setNeutralButton("Сканировать QR", (d, w) ->
                                startActivityForResult(new Intent(this, QrScanActivity.class), REQ_SCAN))
                        .setNegativeButton("Закрыть", null));
            });
        }, "ryadom-saved").start();
    }

    private void connect(Pc p, String lanNow) { connect(p, lanNow, false); }

    private void connect(Pc p, String lanNow, boolean tried) {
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
        if (req == REQ_SCAN) {
            if (res == RESULT_OK && data != null) confirmLink(QrScanActivity.result(data));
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
        Zhurnal.w("просмотр закрыт: компьютер «" + t.name + "» не принял пропуск — пропуск стёрт, страница кода");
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
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setBackgroundColor(Ui.BG);
        int p = Ui.dp(this, 20);
        v.setPadding(p, Ui.dp(this, 8), p, p);
        v.setClickable(true);

        TextView back = Ui.text(this, "Назад", 16, Ui.TEXT, false);
        back.setCompoundDrawablesRelative(Ui.icon(this, R.drawable.ic_back, Ui.TEXT, Ui.dp(this, 24)), null, null, null);
        back.setCompoundDrawablePadding(Ui.dp(this, 6));
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setMinHeight(Ui.dp(this, 48));
        back.setOnClickListener(x -> hidePin());
        v.addView(back, new LinearLayout.LayoutParams(-2, -2));

        TextView h = Ui.text(this, totp ? "Код из аутентификатора" : "Код доступа", 28, Ui.TEXT, true);
        h.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 8));
        v.addView(h);
        // Код из аутентификатора живёт 30 секунд — говорим об этом сразу: иначе
        // «код не подошёл» после долгого набора выглядит загадкой.
        TextView s = Ui.text(this, totp
                ? "Открой на телефоне приложение-аутентификатор (Google Authenticator или другое) — "
                        + "шесть цифр у «Telefon na ekrane». Код меняется каждые 30 секунд."
                : "Он написан в окне программы «Компьютер рядом» на компьютере"
                        + (t.name.isEmpty() ? "" : " «" + t.name + "»") + " — там же, где адрес.", 15, Ui.TEXT2, false);
        s.setLineSpacing(0, 1.15f);
        v.addView(s);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        boxes = new TextView[6];
        for (int k = 0; k < 6; k++) {
            TextView d = Ui.text(this, "", 32, Ui.TEXT, true);
            d.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 64), 1f);
            lp.leftMargin = lp.rightMargin = Ui.dp(this, 4);
            // Код на компьютере и на ноутбуке показан как «123 456»: шесть цифр подряд
            // глаз переписывает с ошибкой, две тройки — нет. Те же тройки и здесь,
            // зазор посередине 20dp против 8dp между остальными клетками.
            if (k == 3) lp.leftMargin = Ui.dp(this, 16);
            row.addView(d, lp);
            boxes[k] = d;
        }
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = Ui.dp(this, 28);
        v.addView(row, rlp);
        row.setOnClickListener(x -> showKb(pinEdit));

        pinEdit = new EditText(this);
        pinEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        pinEdit.setFilters(new InputFilter[] { new InputFilter.LengthFilter(6) });
        // Код доступа клавиатуре запоминать незачем (Т-14).
        pinEdit.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        pinEdit.setCursorVisible(false);
        pinEdit.setBackground(null);
        pinEdit.setTextColor(0x00000000);
        pinEdit.setAlpha(0.01f);
        v.addView(pinEdit, new LinearLayout.LayoutParams(Ui.dp(this, 2), Ui.dp(this, 2)));
        pinEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence a, int b, int c, int d) { }

            @Override public void onTextChanged(CharSequence a, int b, int c, int d) { }

            @Override public void afterTextChanged(Editable e) {
                drawBoxes(e.toString());
                if (e.length() == 6 && !pinBusy) submitPin(t, e.toString());
            }
        });

        pinErr = Ui.text(this, "", 15, Ui.DANGER, false);
        pinErr.setGravity(Gravity.CENTER);
        pinErr.setPadding(0, Ui.dp(this, 18), 0, 0);
        v.addView(pinErr, new LinearLayout.LayoutParams(-1, -2));

        root.addView(v, new FrameLayout.LayoutParams(-1, -1));
        pinView = v;
        drawBoxes("");
        showKb(pinEdit);
        setBack(true);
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
        boxes = null;
        pinEdit = null;
        pinErr = null;
        passUser = passPass = passCode = null;
        passGo = null;
        addrEdit = null;
        addrErr = null;
        addrGo = null;
        addrBusy = false;
        setBack(false);
        render();
    }

    private void submitPin(Target t, String pin) {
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
            ui.post(() -> {
                pinBusy = false;
                if (ft == null) {
                    if (pinErr != null) {
                        pinErr.setTextColor(Ui.DANGER);
                        pinErr.setText(fe == null ? "Не получилось" : fe);
                    }
                    if (pinEdit != null) pinEdit.setText("");
                    return;
                }
                loggedIn(t, ft, fn, fh);
            });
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
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 20);
        v.setPadding(p, Ui.dp(this, 8), p, p);

        TextView back = Ui.text(this, "Назад", 16, Ui.TEXT, false);
        back.setCompoundDrawablesRelative(Ui.icon(this, R.drawable.ic_back, Ui.TEXT, Ui.dp(this, 24)), null, null, null);
        back.setCompoundDrawablePadding(Ui.dp(this, 6));
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setMinHeight(Ui.dp(this, 48));
        back.setOnClickListener(x -> hidePin());
        v.addView(back, new LinearLayout.LayoutParams(-2, -2));

        TextView h = Ui.text(this, "Вход", 28, Ui.TEXT, true);
        h.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 8));
        v.addView(h);
        String pc = t.name.isEmpty() ? "" : " «" + t.name + "»";
        TextView s = Ui.text(this, both
                ? "Логин, пароль и " + (totp ? "шесть цифр у «Telefon na ekrane» в приложении-аутентификаторе" : "код доступа из окна программы")
                        + ". Логин и пароль задают в окне «Вход и устройства» на компьютере" + pc + "."
                : "Логин и пароль, которые задали в окне «Вход и устройства» на компьютере" + pc + ".", 15, Ui.TEXT2, false);
        s.setLineSpacing(0, 1.15f);
        v.addView(s);

        passUser = passField(v, "Логин", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                EditorInfo.IME_ACTION_NEXT, View.AUTOFILL_HINT_USERNAME, 24);
        passPass = passField(v, "Пароль", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
                both ? EditorInfo.IME_ACTION_NEXT : EditorInfo.IME_ACTION_GO, View.AUTOFILL_HINT_PASSWORD, 14);
        if (both) {
            passCode = passField(v, totp ? "Код из аутентификатора" : "Код доступа", InputType.TYPE_CLASS_NUMBER,
                    EditorInfo.IME_ACTION_GO, null, 14);
            passCode.setFilters(new InputFilter[] { new InputFilter.LengthFilter(6) });
        }

        pinErr = Ui.text(this, "", 14, Ui.DANGER, false);
        pinErr.setPadding(0, Ui.dp(this, 10), 0, 0);
        v.addView(pinErr, new LinearLayout.LayoutParams(-1, -2));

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
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(Ui.BG);
        sv.setClickable(true);
        sv.addView(v, new ScrollView.LayoutParams(-1, -2));
        root.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        pinView = sv;
        drawPassGo();
        showKb(passUser);
        setBack(true);
    }

    /** Поле страницы пароля: подпись сверху, рамка как у поля адреса. */
    private EditText passField(LinearLayout v, String label, int type, int ime, String autofill, int top) {
        TextView l = Ui.text(this, label, 14, Ui.TEXT2, false);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, -2);
        llp.topMargin = Ui.dp(this, top);
        v.addView(l, llp);
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(type);
        // Пароль иначе рисуется моноширинным — как и логин, обычным шрифтом.
        e.setTypeface(Typeface.DEFAULT);
        // Логин и пароль клавиатуре запоминать незачем (как код, Т-14).
        e.setImeOptions(ime | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.TEXT2);
        if (autofill != null) e.setAutofillHints(autofill);
        StateListDrawable fbg = new StateListDrawable();
        fbg.addState(new int[] { android.R.attr.state_focused },
                Ui.roundStroke(Ui.SURFACE, Ui.ACCENT, Ui.dp(this, 2), Ui.dp(this, 14)));
        fbg.addState(new int[0], Ui.roundStroke(Ui.SURFACE, Ui.LINE, Ui.dp(this, 1), Ui.dp(this, 14)));
        e.setBackground(fbg);
        e.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 56));
        elp.topMargin = Ui.dp(this, 6);
        v.addView(e, elp);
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
            ui.post(() -> {
                pinBusy = false;
                if (ft == null) {
                    // Пароль и код — заново, логин остаётся. Ошибку — после: иначе её стёр бы
                    // слушатель полей.
                    if (passPass != null) passPass.setText("");
                    if (passCode != null) passCode.setText("");
                    if (pinErr != null) {
                        pinErr.setTextColor(Ui.DANGER);
                        pinErr.setText(fe == null ? "Не получилось" : fe);
                    }
                    drawPassGo();
                    return;
                }
                loggedIn(t, ft, fn, fh);
            });
        }, "ryadom-login-pass").start();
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
        if (pinView != null) {
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) imm.hideSoftInputFromWindow(pinView.getWindowToken(), 0);
            root.removeView(pinView);
            pinView = null;
            setBack(false);
            render();
        }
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
                    else Ui.show(new AlertDialog.Builder(this)
                            .setTitle("Нет связи с компьютером")
                            .setMessage(message)
                            .setPositiveButton("Повторить", (d, w) -> enter(t, null))
                            .setNegativeButton("Закрыть", null));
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
        if (pinView == null) render();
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
        tip("Обновление не встало — нажми «Проверить обновления» внизу");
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
        TextView t = Ui.text(this, "Обновляюсь до " + name + ". Приложение закроется — через пару секунд открой его снова",
                16, Ui.TEXT, false);
        t.setGravity(Gravity.CENTER);
        t.setLineSpacing(0, 1.2f);
        int p = Ui.dp(this, 20);
        t.setPadding(p, p, p, p);
        t.setBackground(Ui.round(Ui.SURFACE, Ui.dp(this, 18)));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        lp.leftMargin = lp.rightMargin = Ui.dp(this, 24);
        v.addView(t, lp);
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

    private void setBack(boolean pinShown) {
        if (pinShown && showDialog != null) showDialog.dismiss();
        if (Build.VERSION.SDK_INT < 33) return;
        OnBackInvokedDispatcher d = getOnBackInvokedDispatcher();
        if (pinShown && backCb == null) {
            backCb = this::hidePin;
            d.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCb);
        } else if (!pinShown && backCb != null) {
            d.unregisterOnBackInvokedCallback(backCb);
            backCb = null;
        }
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (pinView != null) hidePin();
        else super.onBackPressed();
    }
}
