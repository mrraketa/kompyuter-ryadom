package ru.raketo4ka.ryadom;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Build;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.TimeZone;

import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * Журнал на телефоне (Т-6): завести при первом входе в процесс (экран, приёмник, задание —
 * кто первый), записать запуск и поставить приёмник падений; кнопка «Журнал» — показать
 * и поделиться. Сам журнал — net/Zhurnal: его пишет и сетевая часть, где android.* нет.
 */
final class ZhurnalApp {
    private ZhurnalApp() { }

    /** Сколько показывать в окне: 2 МБ текста TextView листает тяжело, хвоста хватает. */
    private static final int SHOW_CHARS = 60_000;
    private static boolean ready;

    /** Один раз на процесс; where — кто поднял процесс («список», «просмотр», «кабель»…). */
    static synchronized void init(Context c, String where) {
        if (ready) return;
        ready = true;
        Context app = c.getApplicationContext();
        Zhurnal.open(app.getFilesDir());
        Zhurnal.w("=== запуск (" + where + "): приложение " + Updater.myName(app) + " (" + Updater.myCode(app) + "), "
                + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + " (API "
                + Build.VERSION.SDK_INT + "), пояс " + TimeZone.getDefault().getID() + ", сеть: " + Diag.net(app)
                + ", установка разрешена: " + (Updater.allowed(app) ? "да" : "нет"));
        // Падение — трассу в журнал, дальше как было: прежний приёмник (системный) закроет приложение.
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try { Zhurnal.w("ПАДЕНИЕ в потоке «" + t.getName() + "»", e); } catch (Throwable ignored) { }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    /** Окно с хвостом журнала: «Поделиться» — весь журнал файлом, «Закрыть». */
    static void show(Activity a) {
        Zhurnal.w("журнал открыт на экране");
        String txt = Zhurnal.text(SHOW_CHARS);
        TextView t = Ui.text(a, txt.isEmpty() ? "Журнал пока пуст" : txt, 12, Ui.TEXT, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        t.setLineSpacing(0, 1.12f);
        int p = Ui.dp(a, 12);
        t.setPadding(p, p, p, p);
        t.setBackground(Ui.round(Ui.BG, Ui.dp(a, 14)));
        MenuDialog dialog = new MenuDialog(a, R.drawable.ic_file_text, "Журнал")
                .content(t).primary("Поделиться", () -> share(a)).close("Закрыть").open();
        if (dialog != null) dialog.scrollToEnd();
    }

    /**
     * Весь журнал (старый и текущий файл) — одним файлом через ApkProvider, без новых
     * разрешений: получатель читает его по разовому разрешению на адрес.
     */
    private static void share(Activity a) {
        File f = new File(a.getCacheDir(), ApkProvider.LOG);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(Zhurnal.text(Integer.MAX_VALUE).getBytes(StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            Zhurnal.w("журнал: не удалось подготовить файл, чтобы поделиться", e);
            return;
        }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_STREAM, ApkProvider.logUri());
        i.putExtra(Intent.EXTRA_SUBJECT, "Журнал «Компьютер рядом» " + Updater.myName(a));
        i.setClipData(ClipData.newRawUri("", ApkProvider.logUri()));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            a.startActivity(Intent.createChooser(i, "Отправить журнал"));
            Zhurnal.w("журнал: отдан на отправку (" + f.length() + " байт)");
        } catch (RuntimeException e) {
            Zhurnal.w("журнал: телефон не открыл окно «Поделиться»", e);
        }
    }
}
