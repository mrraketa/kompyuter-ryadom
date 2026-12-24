package ru.raketo4ka.ryadom;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

import java.io.File;

import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * Два известия об обновлении.
 * 1) Ответ установщика на нашу сессию (Updater.commit). Нужно подтверждение — показываем
 *    системное окно; не встало — запоминаем почему, экран покажет это при следующем открытии.
 * 2) ACTION_MY_PACKAGE_REPLACED — новая версия встала. Открыть приложение отсюда нельзя
 *    (запуск из фона запрещён), поэтому только записываем «обновилось до X».
 */
public final class UpdateReceiver extends BroadcastReceiver {
    static final String STATUS = "ru.raketo4ka.ryadom.INSTALL_STATUS";
    static final String X_CODE = "code";

    @Override public void onReceive(Context c, Intent i) {
        String act = i.getAction();
        ZhurnalApp.init(c, "установщик");
        Store st = new Store(c);
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)) {
            Zhurnal.w("обновление: встала версия " + Updater.myName(c) + " (" + Updater.myCode(c) + ")");
            st.putStr(Updater.DONE, Updater.myName(c));
            st.putStr(Updater.ERR, "");
            st.putLong(Updater.SKIP, 0);
            File f = Updater.file(c);
            if (f.exists() && !f.delete()) f.deleteOnExit();
            AdbWifi.plan(c);
            return;
        }
        if (!STATUS.equals(act)) return;
        int s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        long code = i.getLongExtra(X_CODE, 0);
        Zhurnal.w("обновление: установщик ответил — статус " + s + " для версии " + code
                + (s == PackageInstaller.STATUS_PENDING_USER_ACTION ? " (спросит человека)" : ""));
        if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // Установщик-владелец пока не мы (браузер, Телеграм) или прошивка так хочет — спросит сама.
            Intent ask = askIntent(i);
            if (ask != null) {
                ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                // Т-21: из фона окно не откроется (и не скажет об этом) — покажем, когда приложение откроют.
                if (!Updater.onScreen()) {
                    Zhurnal.w("обновление: приложение не на экране — окно подтверждения покажу, когда его откроют");
                    Updater.askLater(ask);
                    return;
                }
                try {
                    c.startActivity(ask);
                    return;
                } catch (RuntimeException e) {
                    Zhurnal.w("обновление: окно подтверждения не открылось", e);
                }
            }
            fail(st, code, "Телефон не показал окно установки.");
            return;
        }
        // Встало: процесс сейчас перезапустят, «обновилось» запишет MY_PACKAGE_REPLACED.
        if (s == PackageInstaller.STATUS_SUCCESS) return;
        if (s == PackageInstaller.STATUS_FAILURE_ABORTED) {
            // Сам нажал «Отмена» — не ругаемся и сами больше эту версию не предлагаем.
            Zhurnal.w("обновление: установку отменили — эту версию сами больше не ставим");
            st.putLong(Updater.SKIP, code);
            Updater.note();
            return;
        }
        fail(st, code, why(s, i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)));
    }

    private static void fail(Store st, long code, String why) {
        Zhurnal.w("обновление: не встало — " + why);
        st.putStr(Updater.ERR, why);
        st.putLong(Updater.SKIP, code);
        Updater.note();
    }

    private static String why(int s, String msg) {
        switch (s) {
            case PackageInstaller.STATUS_FAILURE_STORAGE: return "На телефоне не хватает места.";
            case PackageInstaller.STATUS_FAILURE_BLOCKED: return "Телефон запретил установку.";
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
            case PackageInstaller.STATUS_FAILURE_INVALID:
                return "Эта версия не встаёт поверх установленной" + (msg == null || msg.isEmpty() ? "." : ": " + msg);
            default:
                return msg == null || msg.isEmpty() ? "Установщик не сказал почему." : "Установщик ответил: " + msg;
        }
    }

    private static Intent askIntent(Intent i) {
        // Типизированный вариант есть с 33, но на 33 он с ошибкой — берём с 34.
        if (Build.VERSION.SDK_INT >= 34) return i.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
        return legacyAsk(i);
    }

    @SuppressWarnings("deprecation")
    private static Intent legacyAsk(Intent i) { return i.getParcelableExtra(Intent.EXTRA_INTENT); }
}
