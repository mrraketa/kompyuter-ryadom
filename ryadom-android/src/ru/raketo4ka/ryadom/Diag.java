package ru.raketo4ka.ryadom;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import ru.raketo4ka.ryadom.net.Http;
import ru.raketo4ka.ryadom.net.Url;
import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * Режим проверки (20.10.2026, docs/proverka.md): раз в секунду строка с цифрами
 * звука, картинки и сети, раз в 10 с — пачкой на компьютер (POST /diag), он кладёт
 * их в txt\diag рядом со своими цифрами за те же секунды. Владелец ничего не
 * пересылает сам: Claude читает файл на компьютере. Не дошло — копим до двух минут
 * и шлём следующей пачкой.
 */
final class Diag {
    static final String KEY = "diag";
    private static final int MAX_LINES = 120;

    private final Context ctx;
    private final StringBuilder buf = new StringBuilder();
    private int lines;
    private long sentAt;
    private volatile boolean busy;
    private final SimpleDateFormat hms = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);

    Diag(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    /** Строка за секунду; время и сеть дописываются здесь. */
    void add(String line) {
        synchronized (buf) {
            if (lines >= MAX_LINES) {
                int nl = buf.indexOf("\n");
                buf.delete(0, nl + 1);
                lines--;
            }
            buf.append(hms.format(new Date())).append(' ').append(net(ctx)).append(" | ").append(line).append('\n');
            lines++;
        }
    }

    /** Пора — отправить накопленное (в своём потоке). */
    void maybeSend(Url u, String token, String note) {
        long now = System.currentTimeMillis();
        if (busy || u == null || now - sentAt < 10000) return;
        final String body;
        synchronized (buf) {
            if (lines == 0) return;
            body = (note == null || note.isEmpty() ? "" : "# " + note + "\n") + buf;
        }
        sentAt = now;
        busy = true;
        final int sent = lines;
        new Thread(() -> {
            try {
                Http.Resp r = Http.post(u, "/diag?d=" + Http.enc(Build.MANUFACTURER + " " + Build.MODEL),
                        token, body.getBytes(java.nio.charset.StandardCharsets.UTF_8), 8000);
                if (r.code == 204) {
                    synchronized (buf) {
                        // Отдаём ровно то, что ушло: за время отправки могли прийти новые строки.
                        int cut = 0;
                        for (int i = 0; i < sent && cut >= 0; i++) cut = buf.indexOf("\n", cut) + 1;
                        if (cut > 0) buf.delete(0, cut);
                        lines = Math.max(0, lines - sent);
                    }
                } else Zhurnal.often("diag " + r.code, "запись проверки: компьютер ответил " + r.code + " на /diag");
            } catch (java.io.IOException | RuntimeException e) {
                Zhurnal.often("diag сбой", "запись проверки: пачка не ушла — " + e.getMessage());
            } finally {
                busy = false;
            }
        }, "ryadom-diag").start();
    }

    /** Wi-Fi или мобильная сеть и оценка скорости канала, как её видит Android. Ещё — для журнала (ZhurnalApp). */
    static String net(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            NetworkCapabilities c = n != null ? cm.getNetworkCapabilities(n) : null;
            if (c == null) return "сети нет";
            String k = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "wifi"
                    : c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "моб"
                    : c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "кабель" : "другая";
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) k += "+vpn";
            int dn = c.getLinkDownstreamBandwidthKbps(), up = c.getLinkUpstreamBandwidthKbps();
            return k + " ↓" + dn / 1000 + "/↑" + up / 1000 + "Мбит";
        } catch (RuntimeException e) {
            return "сеть ?";
        }
    }
}
