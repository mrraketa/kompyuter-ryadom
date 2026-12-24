package ru.raketo4ka.ryadom;

import android.net.nsd.NsdManager;

import java.util.Collections;
import java.util.concurrent.CompletableFuture;

import ru.raketo4ka.ryadom.test.PokazCheck;

/**
 * На обычной Java с android.jar в classpath. Службу и поиск на устройстве не запускаем.
 * Из ryadom-android в PowerShell, $jar — android.jar (API 35), $out — временная папка:
 * javac --release 11 -encoding UTF-8 -cp $jar -sourcepath "src;test" -d $out test/ru/raketo4ka/ryadom/AdbWifiCheck.java
 * java -cp "$out;$jar" ru.raketo4ka.ryadom.AdbWifiCheck
 */
public final class AdbWifiCheck {
    public static void main(String[] args) throws Exception {
        if (AdbWifi.canRequest(false, false) || !AdbWifi.canRequest(true, false)
                || !AdbWifi.canRequest(false, true) || !AdbWifi.canRequest(true, true))
            throw new AssertionError("ручная отладка по Wi-Fi должна работать без выдачи системного права");
        if (AdbWifi.enabled(false, 1) || AdbWifi.enabled(true, 0) || AdbWifi.enabled(true, -1)
                || !AdbWifi.enabled(true, 1))
            throw new AssertionError("включение требует успешной записи и подтверждения от Android");
        System.out.println("  ДА   ложный успех включения отладки исключён");
        CompletableFuture<Integer> port = new CompletableFuture<>();
        NsdManager.DiscoveryListener listener = AdbWifi.portListener(null, Collections.emptySet(), port);
        // Ошибка может прийти ещё до начала ожидания. Одного notifyAll тогда недостаточно.
        listener.onStartDiscoveryFailed("_adb-tls-connect._tcp", NsdManager.FAILURE_INTERNAL_ERROR);
        if (port.getNow(-1) != 0) throw new AssertionError("после отказа поиска всё ещё ждём порт");
        System.out.println("  ДА   отказ запуска поиска сразу даёт порт 0 для поиска на ПК");
        PokazCheck.main(args);
    }
}
