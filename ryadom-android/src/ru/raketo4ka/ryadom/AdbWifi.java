package ru.raketo4ka.ryadom;

import android.app.Activity;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.provider.Settings;

import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import ru.raketo4ka.ryadom.net.Api;
import ru.raketo4ka.ryadom.net.Discovery;
import ru.raketo4ka.ryadom.net.Pc;
import ru.raketo4ka.ryadom.net.Url;
import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * «Отладка по Wi-Fi» включается сама, когда телефон дома.
 *
 * Зачем: программа ПК «Компьютер рядом» показывает экран телефона на компьютере и без кабеля ходит
 * через adb по Wi-Fi. После перезагрузки телефон этот режим забывает, и вернуть его раньше
 * мог только кабель. Теперь: телефон в Wi-Fi → кричим в сеть «RYADOM?» → ответил компьютер
 * с программой → включаем adb_wifi_enabled, и компьютер находит телефон по объявлению в сети.
 *
 * Право WRITE_SECURE_SETTINGS выдаёт компьютер через кабель (pm grant) — без него не делаем
 * ничего. Чужие сети не трогаем: там Android спросил бы «разрешить отладку в этой сети?».
 *
 * Своим компьютер считается только по подписи ответа на поиск пропуском (КА-2, КС-4,
 * docs/poisk.md): ответ без подписи подделает любое устройство в сети и открыло бы себе adb.
 * Включённую нами отладку выключаем, когда компьютер не находится ~30 минут. Включать ли
 * самой — переключатель в «Ещё» (AUTO).
 */
public final class AdbWifi extends JobService {
    static final int JOB_PERIOD = 7301, JOB_SOON = 7302;
    static final String PERM = "android.permission.WRITE_SECURE_SETTINGS";
    /** Включать ли самой (переключатель); MINE — включённая сейчас отладка наша; SEEN — когда свой компьютер подписал ответ. */
    static final String AUTO = "adbwifi_auto", MINE = "adbwifi_mine", SEEN = "adbwifi_seen";
    /** Сколько компьютер может не находиться, прежде чем выключим включённую нами отладку. */
    static final long GONE_MS = 30 * 60 * 1000L;
    /**
     * Т-22: BOOTED — номер включения телефона (Settings.Global.BOOT_COUNT), на котором пришло
     * BOOT_COMPLETED; HINTED — на каком включении уже подсказали про автозапуск; NOHINT — «не напоминать».
     */
    static final String BOOTED = "adbwifi_booted", HINTED = "adbwifi_hinted", NOHINT = "adbwifi_nohint";

    /** Когда телефон включили, а приложение обновили или открыли: проверить, как только будет Wi-Fi, и дальше раз в 15 минут. */
    static void plan(Context c) {
        if (Build.VERSION.SDK_INT < 30) return;   // отладка по Wi-Fi — с Android 11
        auto(c);                                  // решить переключатель, пока видно, обновление это или новая установка
        if (c.checkSelfPermission(PERM) != PackageManager.PERMISSION_GRANTED) return;
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        ComponentName me = new ComponentName(c, AdbWifi.class);
        try {
            js.schedule(new JobInfo.Builder(JOB_SOON, me)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).build());
            if (js.getPendingJob(JOB_PERIOD) == null)
                js.schedule(new JobInfo.Builder(JOB_PERIOD, me)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                        .setPeriodic(15 * 60 * 1000L)
                        .setPersisted(true).build());
        } catch (RuntimeException ignored) { }   // лимит заданий у прошивки — не беда, попробуем при следующем открытии
    }

    /**
     * Включать ли отладку самой. Решается один раз: у новой установки — выключено, у
     * обновившейся с прежней версии, где это уже работало (компьютер выдал право), — включено,
     * как и было. Дальше — как человек поставит переключатель.
     */
    static boolean auto(Context c) {
        Store st = new Store(c);
        if (st.has(AUTO)) return st.bool(AUTO, false);
        boolean on = false;
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            on = pi.firstInstallTime != pi.lastUpdateTime
                    && c.checkSelfPermission(PERM) == PackageManager.PERMISSION_GRANTED;
        } catch (PackageManager.NameNotFoundException ignored) { }
        st.commitBool(AUTO, on);
        return on;
    }

    private static long bootCount(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    /**
     * Т-22: телефон перезагружали, а BOOT_COMPLETED так и не пришёл — прошивка (Xiaomi, vivo,
     * OPPO, Huawei…) не даёт приложению запускаться самому, и задания тоже режет. Тогда
     * «Отладка по Wi-Fi сама» после перезагрузки молчит, пока приложение не откроют, а сказать
     * об этом некому. true — подсказать (раз за включение телефона, пока не попросили не напоминать).
     */
    static boolean bootBlocked(Context c) {
        if (Build.VERSION.SDK_INT < 30 || c.checkSelfPermission(PERM) != PackageManager.PERMISSION_GRANTED) return false;
        Store st = new Store(c);
        if (!auto(c) || st.bool(NOHINT, false)) return false;
        long up = SystemClock.elapsedRealtime(), boot = bootCount(c);
        // Только включили — BOOT_COMPLETED на таких прошивках приходит и через минуты.
        if (boot < 0 || up < 10 * 60 * 1000L) return false;
        if (st.lnum(BOOTED, -1) == boot || st.lnum(HINTED, -1) == boot) return false;
        try {
            // Поставили или обновили уже после включения — перезагрузки с тех пор не было, судить не по чему.
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            if (pi.lastUpdateTime > System.currentTimeMillis() - up) return false;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
        st.commitLong(HINTED, boot);
        Zhurnal.w("отладка по Wi-Fi: после включения телефона приложение само не запустилось (BOOT_COMPLETED не пришёл, "
                + Build.MANUFACTURER + ") — прошивка не даёт автозапуск, подсказываю");
        return true;
    }

    /** Экран автозапуска своей прошивки; нет такого — сведения о приложении (там «Батарея» и автозапуск). */
    static void openAutostart(Activity a) {
        String[][] ways = {
                { "com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity" },
                { "com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity" },
                { "com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager" },
                { "com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity" },
                { "com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity" },
                { "com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity" },
                { "com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity" },
                { "com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity" },
        };
        for (String[] w : ways) {
            try {
                a.startActivity(new Intent().setComponent(new ComponentName(w[0], w[1])).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                Zhurnal.w("отладка по Wi-Fi: открыл настройку автозапуска " + w[0]);
                return;
            } catch (RuntimeException ignored) { }    // нет такого экрана или закрыт — следующий
        }
        try {
            a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.getPackageName())));
            Zhurnal.w("отладка по Wi-Fi: экрана автозапуска нет — открыл сведения о приложении");
        } catch (RuntimeException e) {
            Zhurnal.w("отладка по Wi-Fi: настройки не открылись — " + e);
        }
    }

    @Override public boolean onStartJob(JobParameters p) {
        ZhurnalApp.init(this, "отладка по Wi-Fi");
        Thread t = new Thread(() -> {
            try { run(this); } catch (RuntimeException e) { Zhurnal.w("отладка по Wi-Fi: сбой задания", e); }
            jobFinished(p, false);
        }, "ryadom-adbwifi");
        t.setDaemon(true);
        t.start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters p) { return false; }

    static boolean enabled(boolean written, int value) {
        return written && value == 1;
    }

    private static boolean enableWifi(ContentResolver cr) {
        try {
            return enabled(Settings.Global.putInt(cr, "adb_wifi_enabled", 1),
                    Settings.Global.getInt(cr, "adb_wifi_enabled", 0));
        } catch (SecurityException e) {
            return false;
        }
    }

    /**
     * «Показать мой экран» (docs/pokaz.md): человек сам нажал кнопку — включаем отладку по
     * Wi-Fi без поиска «RYADOM?» (его глушат VPN и роутер; адрес компьютера здесь уже
     * подтверждён пропуском). Возвращает свой порт отладки или 0, если не узнали.
     * Включённую так отладку выключит обычный порядок (MINE, 30 минут без компьютера).
     */
    static boolean canRequest(boolean alreadyOn, boolean canEnable) {
        return alreadyOn || canEnable;
    }

    static boolean canRequest(Context c) {
        try {
            return canRequest(Settings.Global.getInt(c.getContentResolver(), "adb_wifi_enabled", 0) == 1,
                    c.checkSelfPermission(PERM) == PackageManager.PERMISSION_GRANTED);
        } catch (SecurityException e) {
            return false;
        }
    }

    static int openForShow(Context c) throws IOException {
        ContentResolver cr = c.getContentResolver();
        Store st = new Store(c);
        if (Settings.Global.getInt(cr, "adb_wifi_enabled", 0) != 1) {
            if (c.checkSelfPermission(PERM) != PackageManager.PERMISSION_GRANTED ||
                    Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) != 1)
                throw new IOException("включи «Отладку по Wi-Fi» в настройках «Для разработчиков»");
            if (!enableWifi(cr))
                throw new IOException("включи «Отладку по Wi-Fi» в настройках «Для разработчиков»");
            st.commitBool(MINE, true);
            Zhurnal.w("показать мой экран: включил отладку по Wi-Fi");
        }
        st.commitLong(SEEN, System.currentTimeMillis());
        int port = ownPort(c, 5000);
        Zhurnal.w("показать мой экран: свой порт отладки " + (port > 0 ? "узнал" : "не узнал — компьютер поищет сам"));
        return port;
    }

    /**
     * Порт «Отладки по Wi-Fi» — из своего же объявления в сети (адрес = один из своих).
     * resolveService и getHost устарели с Android 14 (замена — registerServiceInfoCallback),
     * но замены нет на 8–13, а приложение с Android 8: работают и там, и там.
     */
    @SuppressWarnings("deprecation")
    static int ownPort(Context c, long waitMs) {
        final Set<String> mine = new HashSet<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces()))
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (!a.isLoopbackAddress()) mine.add(a.getHostAddress());
        } catch (Exception ignored) { }
        final NsdManager nsd = (NsdManager) c.getSystemService(Context.NSD_SERVICE);
        if (nsd == null || mine.isEmpty()) return 0;
        CompletableFuture<Integer> port = new CompletableFuture<>();
        NsdManager.DiscoveryListener dl = portListener(nsd, mine, port);
        try {
            nsd.discoverServices("_adb-tls-connect._tcp", NsdManager.PROTOCOL_DNS_SD, dl);
        } catch (RuntimeException e) { return 0; }
        try {
            return port.get(waitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 0;
        } catch (ExecutionException | TimeoutException e) {
            return 0;
        } finally {
            try { nsd.stopServiceDiscovery(dl); } catch (RuntimeException ignored) { }
        }
    }

    @SuppressWarnings("deprecation")
    static NsdManager.DiscoveryListener portListener(NsdManager nsd, Set<String> mine, CompletableFuture<Integer> port) {
        return new NsdManager.DiscoveryListener() {
            @Override public void onServiceFound(NsdServiceInfo s) {
                try {
                    nsd.resolveService(s, new NsdManager.ResolveListener() {
                        @Override public void onServiceResolved(NsdServiceInfo r) {
                            InetAddress h = r.getHost();
                            if (h != null && mine.contains(h.getHostAddress()) && r.getPort() > 0)
                                port.complete(r.getPort());
                        }
                        @Override public void onResolveFailed(NsdServiceInfo r, int err) { }
                    });
                } catch (RuntimeException ignored) { }
            }
            @Override public void onServiceLost(NsdServiceInfo s) { }
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            // Поиск не запустился — порт уже не придёт. Сразу даём компьютеру искать самому.
            @Override public void onStartDiscoveryFailed(String t, int e) { port.complete(0); }
            @Override public void onStopDiscoveryFailed(String t, int e) { }
        };
    }

    static void run(Context c) {
        if (c.checkSelfPermission(PERM) != PackageManager.PERMISSION_GRANTED) return;
        Store st = new Store(c);
        ContentResolver cr = c.getContentResolver();
        boolean on = Settings.Global.getInt(cr, "adb_wifi_enabled", 0) == 1;
        // Выключили не мы (человек, компьютер по кабелю, сам Android в другой сети) — та,
        // что включат потом, уже не наша: её не трогаем.
        if (!on && st.bool(MINE, false)) st.commitBool(MINE, false);
        boolean mine = on && st.bool(MINE, false);
        boolean auto = auto(c);
        if (!auto && !mine) return;
        // Отладку по USB человек выключил сам — значит, и по Wi-Fi её не включаем.
        if (!on && Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) != 1) return;
        boolean home = trustedHome(c);
        long now = System.currentTimeMillis();
        if (home) st.commitLong(SEEN, now);
        if (on) {
            if (mine && !home && now - st.lnum(SEEN, 0) > GONE_MS) {
                try {
                    Settings.Global.putInt(cr, "adb_wifi_enabled", 0);
                    st.commitBool(MINE, false);
                    Zhurnal.w("отладка по Wi-Fi: выключил — свой компьютер не виден больше 30 мин");
                } catch (SecurityException e) {
                    Zhurnal.w("отладка по Wi-Fi: выключить не дали — " + e.getMessage());
                }
            }
            return;
        }
        if (!auto || !home) return;
        if (enableWifi(cr)) {
            st.commitBool(MINE, true);
            Zhurnal.w("отладка по Wi-Fi: включил — дома, свой компьютер подписал ответ");
        } else {
            Zhurnal.w("отладка по Wi-Fi: Android не подтвердил включение");
        }
    }

    /**
     * Дома ли мы — и дома ли это ТОЧНО наш компьютер. Включать отладку по Wi-Fi на любой
     * ответ «RYADOM?» нельзя: любое устройство в сети прислало бы JSON и открыло бы adb, а
     * адрес отправителя подделать в своей сети нетрудно. Поэтому верим только ответу с
     * подписью пропуском сохранённого компьютера (docs/poisk.md) — без подписи не годится
     * никогда, даже совпавший по адресу. Компьютер, пришедший ссылкой ryadom://open, своим
     * не считается, пока в него не вошли кодом или по кабелю (КА-3).
     */
    static boolean trustedHome(Context c) {
        final List<String> tokens = new ArrayList<>();
        for (Pc p : new Store(c).pcs()) if (!p.token.isEmpty() && !p.linked) tokens.add(p.token);
        if (tokens.isEmpty()) return false;   // не с кем связывались — нечего и включать

        final boolean[] ok = { false };
        final Discovery.Found[] hit = { null };
        Discovery d = new Discovery(f -> {
            if (!f.signed.isEmpty()) synchronized (ok) {
                ok[0] = true;
                if (hit[0] == null) hit[0] = f;
                ok.notifyAll();
            }
        });
        d.tokens = () -> tokens;
        try { d.start(); } catch (IOException e) { return false; }
        try {
            synchronized (ok) {
                long end = System.currentTimeMillis() + 5000;
                while (!ok[0] && System.currentTimeMillis() < end) ok.wait(end - System.currentTimeMillis());
            }
        } catch (InterruptedException ignored) { }
        d.stop();
        Discovery.Found h;
        synchronized (ok) { h = hit[0]; }
        if (h != null) keepSeen(c, h);
        return h != null;
    }

    /** Когда последний раз отмечались у своего компьютера запросом с пропуском (Т-11). */
    static final String STAT = "adbwifi_stat";
    static final long DAY = 24 * 60 * 60 * 1000L;

    /**
     * Раз в сутки — /stat с пропуском у своего компьютера (Т-11). Компьютер забывает
     * устройство, которое 60 дней не приходило с пропуском, а подпись ответа на поиск его
     * «последний раз видели» не продлевает. Телефон, который только показывает себя на ПК
     * и сам не подключается, через 60 дней становился чужим, и отладка по Wi-Fi сама
     * больше не включалась — до кабеля. Пропуск шлём только сюда: ответ подписан им же,
     * значит, на этом адресе его знают — это и есть наш компьютер.
     */
    static void keepSeen(Context c, Discovery.Found f) {
        Store st = new Store(c);
        long now = System.currentTimeMillis(), last = st.lnum(STAT, 0);
        if (last > 0 && last <= now && now - last < DAY) return;
        st.commitLong(STAT, now);
        try {
            boolean ok = Api.tokenOk(Url.parse(f.lan()), f.signed.get(0));
            Zhurnal.w("отладка по Wi-Fi: отметился у своего компьютера " + f.ip + ":" + f.port
                    + (ok ? " — пропуск годен, компьютер его не забудет" : " — пропуск не принят (401)"));
        } catch (IOException e) {
            Zhurnal.w("отладка по Wi-Fi: свой компьютер не ответил на отметку — " + e.getMessage());
        }
    }

    /**
     * Телефон включили — расписание заданий само переживает перезагрузку, но первое ждать
     * 15 минут незачем. В манифесте exported="false": BOOT_COMPLETED шлёт система, а ей
     * закрытый приёмник не помеха; чужим приложениям сюда стучаться незачем.
     */
    public static final class Boot extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            if (!Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) return;
            ZhurnalApp.init(c, "включение телефона");
            // Т-22: пришло на этом включении — автозапуск прошивка даёт, подсказка не нужна.
            if (Build.VERSION.SDK_INT >= 30) new Store(c).commitLong(BOOTED, bootCount(c));
            plan(c);
        }
    }
}
