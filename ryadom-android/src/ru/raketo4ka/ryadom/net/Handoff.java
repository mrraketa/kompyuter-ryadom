package ru.raketo4ka.ryadom.net;

import java.util.ArrayList;
import java.util.List;

/** Смена сети во время просмотра. Скорость, уровень сигнала и значок 4G/5G роли не играют. */
public final class Handoff {
    public static final int WIFI = 1, MOBILE = 2, VPN = 4;
    private long handle, pending, since;
    private int transport, candidate;
    private boolean offline, initialized;

    /** Один и тот же VPN может остаться активным при смене Wi-Fi на LTE.
     * Переходное «нет сети» не рвёт рабочие каналы. Ждём два устойчивых замера. */
    public boolean sample(long id, int flags, long now) {
        if (id == 0) {
            offline = initialized;
            pending = 0;
            return false;
        }
        if (!initialized) {
            initialized = true;
            handle = id;
            transport = flags;
            return false;
        }
        if (!offline && id == handle && flags == transport) {
            pending = 0;
            return false;
        }
        if (pending != id || candidate != flags) {
            pending = id;
            candidate = flags;
            since = now;
            return false;
        }
        if (now - since < 450) return false;
        handle = id;
        transport = flags;
        offline = false;
        pending = 0;
        return true;
    }

    /** В другой сети прежний адрес LAN может принадлежать чужому ПК.
     * Возврат на него возможен только через подписанный поиск. Сохраняем ключи VPS. */
    public static List<Url> routes(List<Url> known) {
        List<Url> result = new ArrayList<>();
        for (Url u : known) if (u.tls) result.add(u);
        return result;
    }
}
