package ru.raketo4ka.ryadom;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import ru.raketo4ka.ryadom.net.Api;
import ru.raketo4ka.ryadom.net.Http;
import ru.raketo4ka.ryadom.net.ReleaseFeed;
import ru.raketo4ka.ryadom.net.Json;
import ru.raketo4ka.ryadom.net.Url;
import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * GitHub Releases или файлы локального ПК. Только версию новее установленной
 * качаем в getCacheDir() и ставим сессией PackageInstaller. Когда установщик-владелец
 * приложения — оно само (после первого обновления отсюда), Android 12+ ставит следующие
 * версии без вопросов. Сессия не создалась — прежний путь: окно установщика (ACTION_VIEW).
 */
final class Updater {
    private Updater() { }

    /** Ключи в Store. */
    static final String AUTO = "upd_auto";      // обновлять само (по умолчанию да)
    static final String PUBLIC = "upd_last_github"; // ручная проверка доступна и без связи с обычным ПК
    static final String SKIP = "upd_skip";      // версия, от которой отказались или которая не встала: сама больше не ставится
    static final String DONE = "upd_done";      // «обновилось до X» — показать один раз
    static final String ERR = "upd_err";        // почему установка не удалась — показать один раз

    /** Два скачивания в один файл сразу (фоновое из просмотра и ручное со списка) испортили бы его. */
    private static final AtomicBoolean busy = new AtomicBoolean();

    /**
     * Кто сейчас на экране и ждёт ответа установщика. Приёмник зовёт его в главном
     * потоке, записав итог в Store; экран сам решает, что показать.
     */
    static volatile Runnable onNote;

    static void note() {
        Runnable r = onNote;
        if (r != null) r.run();
    }

    /**
     * Т-21: установщик просит подтверждения, а приложение уже в фоне (свернули, пока шла
     * установка) — окно оттуда Android молча не открывает, исключения нет. Тогда окно ждёт
     * здесь, пока приложение не откроют: список и просмотр открывают его в onResume.
     * Только в памяти: процесс выгрузили — следующее автообновление создаст новую сессию.
     */
    private static volatile Intent askLater;

    /** Приложение на экране: окно подтверждения можно открыть сразу. */
    static boolean onScreen() {
        try {
            ActivityManager.RunningAppProcessInfo i = new ActivityManager.RunningAppProcessInfo();
            ActivityManager.getMyMemoryState(i);
            return i.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE;
        } catch (RuntimeException e) {
            return true;        // не узнали — как раньше, открываем сразу
        }
    }

    static void askLater(Intent ask) { askLater = ask; }

    /** Отложенное окно подтверждения установки — открыть сейчас; true — открыто. */
    static boolean askNow(Activity a) {
        Intent i = askLater;
        askLater = null;
        if (i == null) return false;
        try {
            a.startActivity(i);
            Zhurnal.w("обновление: приложение открыли — показываю отложенное окно подтверждения установки");
            return true;
        } catch (RuntimeException e) {
            Zhurnal.w("обновление: отложенное окно подтверждения не открылось", e);
            return false;
        }
    }

    static boolean auto(Store s) { return s.bool(AUTO, true); }

    static boolean busy() { return busy.get(); }

    static long myCode(Context c) {
        PackageInfo pi = mine(c);
        return pi == null ? 0 : code(pi);
    }

    static String myName(Context c) {
        PackageInfo pi = mine(c);
        return pi == null || pi.versionName == null ? "" : pi.versionName;
    }

    private static PackageInfo mine(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    static long code(PackageInfo pi) { return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : legacyCode(pi); }

    @SuppressWarnings("deprecation")
    private static long legacyCode(PackageInfo pi) { return pi.versionCode; }

    static String name(PackageInfo pi) { return pi.versionName == null ? "" : pi.versionName; }

    /** В фоне. Есть новее — {code, name, url, size}; нет — null; компьютер не ответил — IOException. */
    static Map<String, Object> fetch(Context c, Url u, String token) throws IOException {
        Map<String, Object> m;
        try {
            m = Api.appInfo(u, token);
            if (u != null && m != null) new Store(c).putBool(PUBLIC, m.containsKey("release"));
        } catch (IOException e) {
            Zhurnal.often("обновление нет ответа " + u, "обновление: " + u + " не ответил — " + e.getMessage());
            throw e;
        }
        if (m == null) {
            Zhurnal.often("обновление нет apk " + u, "обновление: на " + u + " приложения для телефона нет");
            return null;
        }
        long have = myCode(c), there = Json.num(m, "code", 0);
        Zhurnal.often("обновление " + u + " " + there, "обновление: " + (m.containsKey("release") ? "GitHub" : "ПК") + ", версия " + Json.str(m, "name", "?")
                + " (" + there + "), у меня " + have + (there > have ? " — есть новее" : " — новее нет"));
        return there > have ? m : null;
    }

    /** То же, но молча: для проверки при подключении ошибка сети — просто «нет обновления». */
    static Map<String, Object> check(Context c, Url u, String token) {
        try {
            return fetch(c, u, token);
        } catch (IOException e) {
            return null;
        }
    }

    static File file(Context c) { return new File(c.getCacheDir(), ApkProvider.NAME); }

    /**
     * В фоне (разбирает apk). Скачанный файл годится, если это наше приложение и оно
     * новее установленного; иначе он лишний — стираем и возвращаем null.
     */
    @SuppressWarnings("deprecation")
    static PackageInfo ready(Context c) {
        File f = file(c);
        if (!f.exists()) return null;
        PackageManager pm = c.getPackageManager();
        PackageInfo pi = pm.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNATURES);
        if (pi != null && c.getPackageName().equals(pi.packageName) && code(pi) > myCode(c)
                && pi.signatures != null && pi.signatures.length > 0) {
            try {
                PackageInfo self = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
                if (java.util.Arrays.equals(self.signatures, pi.signatures)) return pi;
            } catch (PackageManager.NameNotFoundException ignored) { }
        }
        if (!f.delete()) f.deleteOnExit();
        return null;
    }

    interface Progress { void on(int percent); }

    /** В фоне. Скачать в кэш; вернуть файл или бросить ошибку с понятным текстом. */
    static File download(Context c, Url u, String token, Map<String, Object> info, Progress p) throws IOException {
        if (!busy.compareAndSet(false, true)) throw new IOException("уже скачивается — подожди немного");
        Zhurnal.w("обновление: качаю " + Json.str(info, "name", "?") + " (" + Json.num(info, "code", 0) + ", "
                + Json.num(info, "size", -1) / 1024 + " КБ) с " + (info.containsKey("release") ? "GitHub" : "ПК"));
        try {
            File f = file(c);
            File tmp = new File(c.getCacheDir(), ApkProvider.NAME + ".part");
            long want = Json.num(info, "size", -1);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                final long[] last = { -1 };
                Http.Progress progress = (got, total) -> {
                    long t = total > 0 ? total : want;
                    if (t <= 0 || p == null) return;
                    long pc = got * 100 / t;
                    if (pc != last[0]) {
                        last[0] = pc;
                        p.on((int) pc);
                    }
                };
                if (info.containsKey("release")) ReleaseFeed.download(info, out, progress);
                else Api.download(u, null, "/app.apk", out, progress);
            }
            if (want > 0 && tmp.length() != want) {
                if (!tmp.delete()) tmp.deleteOnExit();
                throw new IOException("файл скачался не целиком");
            }
            if (f.exists() && !f.delete()) throw new IOException("не удалось заменить старый файл");
            if (!tmp.renameTo(f)) throw new IOException("не удалось сохранить файл");
            // Проверяем, что скачалось именно наше и новее: иначе установщик ответил бы непонятной ошибкой.
            PackageInfo checked = ready(c);
            if (checked == null || code(checked) != Json.num(info,"code",0)) {
                if (f.exists()) f.delete();
                throw new IOException("версия или подпись приложения не совпала");
            }
            Zhurnal.w("обновление: скачано, " + f.length() / 1024 + " КБ");
            return f;
        } catch (IOException | RuntimeException e) {
            Zhurnal.w("обновление: не скачалось — " + e.getMessage());
            throw e;
        } finally {
            busy.set(false);
        }
    }

    /** Разрешено ли этому приложению ставить приложения — без вопросов пользователю. */
    static boolean allowed(Context c) { return c.getPackageManager().canRequestPackageInstalls(); }

    /** Разрешено ли ставить приложения; нет — открыть настройку и вернуть false. */
    static boolean canInstall(Activity a) {
        if (allowed(a)) return true;
        Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName()));
        try { a.startActivity(i); } catch (RuntimeException ignored) { }
        return false;
    }

    interface Done { void on(String err); }

    /**
     * Поставить скачанное. Зовётся в главном потоке, файл в сессию пишется в фоне;
     * done — снова в главном: null — ушло установщику (дальше ответит UpdateReceiver),
     * иначе текст ошибки. После удачной установки процесс убьют — это нормально.
     */
    static void install(Activity a, Done done) {
        final Handler ui = new Handler(Looper.getMainLooper());
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            PackageInfo pi = ready(app);
            if (pi == null) {
                Zhurnal.w("обновление: ставить нечего — файл пропал");
                ui.post(() -> done.on("файл обновления пропал — проверь обновления ещё раз"));
                return;
            }
            Zhurnal.w("обновление: ставлю " + name(pi) + " (" + code(pi) + ")");
            boolean sent;
            try {
                commit(app, file(app), code(pi));
                sent = true;
                Zhurnal.w("обновление: отдано установщику (сессия)");
            } catch (IOException | RuntimeException e) {
                sent = false;       // урезанная прошивка или запрет — пробуем окном установщика
                Zhurnal.w("обновление: сессия установщика не создалась — пробую окном установщика", e);
            }
            final boolean fs = sent;
            ui.post(() -> {
                boolean ok = fs || view(a);
                if (!fs) Zhurnal.w(ok ? "обновление: открыто окно установщика" : "обновление: телефон не открыл установщик");
                done.on(ok ? null : "телефон не открыл установщик");
            });
        }, "ryadom-install").start();
    }

    /** Сессия PackageInstaller: ответ придёт в UpdateReceiver. */
    private static void commit(Context c, File apk, long code) throws IOException {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(c.getPackageName());
        sp.setSize(apk.length());
        // Android 12+: не спрашивать, если установщик-владелец — мы сами и есть
        // UPDATE_PACKAGES_WITHOUT_USER_ACTION. Иначе система всё равно спросит (PENDING_USER_ACTION).
        if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(sp);
        boolean sent = false;
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = s.openWrite("ryadom.apk", 0, apk.length())) {
                byte[] b = new byte[64 * 1024];
                for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
                s.fsync(out);
            }
            Intent i = new Intent(c, UpdateReceiver.class).setAction(UpdateReceiver.STATUS).putExtra(UpdateReceiver.X_CODE, code);
            // Изменяемый: иначе система не допишет в него EXTRA_STATUS и EXTRA_INTENT (окно подтверждения).
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(c, id, i, fl).getIntentSender());
            sent = true;
        } catch (IOException | RuntimeException e) {
            if (sent) return;       // ушло установщику, споткнулось лишь закрытие — второй раз не ставим
            try { pi.abandonSession(id); } catch (RuntimeException ignored) { }
            throw e;
        }
    }

    /** Запасной путь — окно установщика; false — не открылось (урезанная прошивка, запрет). */
    private static boolean view(Activity a) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(ApkProvider.uri(), ApkProvider.MIME);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            a.startActivity(i);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
