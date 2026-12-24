package ru.raketo4ka.ryadom;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import java.io.IOException;
import java.util.Map;

import ru.raketo4ka.ryadom.net.Http;
import ru.raketo4ka.ryadom.net.Json;
import ru.raketo4ka.ryadom.net.Kabel;
import ru.raketo4ka.ryadom.net.Net;
import ru.raketo4ka.ryadom.net.Pc;
import ru.raketo4ka.ryadom.net.Url;
import ru.raketo4ka.ryadom.net.Zhurnal;

/**
 * «Кабель сам» (идея из TwinDesk, код свой). Телефон воткнули в компьютер — программа
 * на нём пробрасывает свой порт по кабелю (adb reverse) и через adb шлёт сюда «кабель
 * есть»: порт, метку и, при новом подключении, одноразовый ключ. Ключ меняем у компьютера на
 * пропуск (/cable) — вход без кода. Приёмник закрыт правом DUMP: оно есть только у adb,
 * так что чужое приложение ни ключ, ни метку не получит и «кабель» не подсунет.
 * Пока кабель на месте, компьютер повторяет «ещё тут» раз в ~8 с без ключа — по этой
 * свежести подключение решает, пробовать ли сначала кабель.
 *
 * Но на 127.0.0.1:порт может слушать и чужое приложение — пока проброса нет или уже
 * нет (КА-1, КС-5). Поэтому прежде чем слать туда что-либо, спрашиваем у компьютера
 * метку (Kabel, docs/poisk.md): не подтвердилась — кабель не используем. Прежняя
 * программа на компьютере метки не шлёт — с ней кабель не используется вовсе.
 */
public final class CableReceiver extends BroadcastReceiver {
    static final String ACT = "ru.raketo4ka.ryadom.CABLE";
    /** Сколько «кабель есть» считается свежим: повтор идёт раз в ~8 с (было 45 с при повторе в ~30 с). */
    static final long FRESH_MS = 20_000;
    /** Сколько помнить, что метка подтвердилась: каждое соединение спрашивать незачем. */
    static final long OK_MS = 10_000;

    // Последняя удачная проверка метки: порт с меткой и когда.
    private static volatile String okKey = "";
    private static volatile long okAt;

    @Override public void onReceive(Context c, Intent i) {
        if (!ACT.equals(i.getAction())) return;
        final int port = i.getIntExtra("port", 0);
        if (port <= 0 || port > 65535) return;
        final String k = i.getStringExtra("k");
        String m = i.getStringExtra("m");
        ZhurnalApp.init(c, "кабель");
        final Store st = new Store(c);
        guard(c);
        st.putLong("cable_port", port);
        st.putLong("cable_at", System.currentTimeMillis());
        // Нет метки — прежняя программа на компьютере: кабель не подтвердить, не используем.
        boolean marked = m != null && m.length() == 32;
        st.putStr("cable_mark", marked ? m : "");
        // «Ещё тут» приходит раз в ~8 с — в журнал не чаще раза в минуту. Ключ и метку не пишем.
        boolean withKey = k != null && !k.isEmpty();
        Zhurnal.often("кабель есть " + withKey + marked, "КАБЕЛЬ: компьютер сообщил «кабель есть», порт " + port
                + (withKey ? ", с ключом входа" : "") + (marked ? "" : ", без метки (прежняя программа) — кабель не используем"));
        if (!withKey) { ViewActivity.cableNotice(); return; }
        final PendingResult pr = goAsync();
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try { login(app, st, port, k); }
            catch (IOException e) { Zhurnal.w("КАБЕЛЬ: вход по ключу не прошёл — " + e.getMessage()); }
            catch (RuntimeException e) { Zhurnal.w("КАБЕЛЬ: сбой при входе по ключу", e); }
            finally { pr.finish(); }
        }, "ryadom-cable").start();
    }

    private static void login(Context c, Store st, int port, String k) throws IOException {
        Url u = new Url(false, "127.0.0.1", port);
        // Ключ и имя телефона — только компьютеру, подтвердившему метку.
        if (!verified(c, st, u)) {
            Zhurnal.w("КАБЕЛЬ: метка не подтвердилась — ключ входа не отправлен");
            return;
        }
        // Свой прежний пропуск у этого компьютера (Т-3): с ним ПК продлит ту же запись
        // о телефоне, а не заведёт новую на каждое подключение кабеля (и бот не пишет
        // каждый раз «вошло новое устройство»). Компьютер узнаём по прошлому входу по
        // кабелю — пропуск другого ПК сюда не уходит. ПК версий 1 и 2 куку в /cable
        // читают сами (Gate.Tokens); без аутентификатора она им просто не нужна.
        Pc was = st.find(st.str("cable_lan"), "");
        String old = was != null ? was.oldToken() : "";
        Http.Resp r = Http.get(u, "/cable?k=" + Http.enc(k) + "&n=" + Http.enc(MainActivity.deviceName()), old, 5000);
        if (r.code != 200) {
            Zhurnal.w("КАБЕЛЬ: компьютер не принял ключ входа — ответ " + r.code);
            return;
        }
        Map<String, Object> m = Json.obj(r.text());
        String t = Json.str(m, "t", ""), lan = Json.str(m, "lan", ""), home = Json.str(m, "home", "");
        if (t.isEmpty() || lan.isEmpty()) {
            Zhurnal.w("КАБЕЛЬ: ответ на ключ без пропуска или адреса — вход не сохранён");
            return;
        }
        Zhurnal.w("КАБЕЛЬ: вход без кода — пропуск получен от «" + Json.str(m, "name", "") + "» (" + lan + ")"
                + (old.isEmpty() ? "" : ", прежняя запись продлена"));
        Pc p = new Pc(Json.str(m, "name", ""), lan, home.startsWith("https://") ? home : "", t);
        p.last = System.currentTimeMillis();
        st.put(p);
        // commit, а не apply: после приёмника процесс могут сразу убить.
        st.putStr("cable_lan", Pc.norm(lan));
        ViewActivity.cableNotice();
    }

    /**
     * Охрана соединений на петлю (Net.loopGuard): ставят просмотр, список и этот
     * приёмник — кто первым оказался в процессе.
     */
    static void guard(Context c) {
        if (Net.loopGuard != null) return;
        final Context app = c.getApplicationContext();
        final Store st = new Store(app);
        Net.loopGuard = u -> verified(app, st, u);
    }

    /**
     * Кабель свежий, USB на месте, и на u отвечает компьютер, знающий метку. Не на
     * главном потоке: это запрос на 127.0.0.1.
     */
    static boolean verified(Context c, Store st, Url u) {
        if (!fresh(c, st) || u.port != (int) st.lnum("cable_port", 0)) return false;
        String mark = st.str("cable_mark");
        if (mark.isEmpty()) return false;
        String key = u.port + "|" + mark;
        if (key.equals(okKey) && System.currentTimeMillis() - okAt < OK_MS) return true;
        if (!Kabel.check(u, mark, 2000)) {
            Zhurnal.often("кабель метка", "КАБЕЛЬ: на 127.0.0.1:" + u.port + " метка компьютера не подтвердилась — по кабелю не иду");
            return false;
        }
        okKey = key;
        okAt = System.currentTimeMillis();
        return true;
    }

    /**
     * Свежий ли «кабель есть»: не старше FRESH_MS и телефон сейчас подключён к питанию
     * (кабель выдернули — сразу не свежий, не дожидаясь срока; у беспроводной
     * зарядки кабеля нет). Состояние питания — из закреплённого системного
     * сообщения о батарее: приёмник на ACTION_POWER_DISCONNECTED в манифесте с
     * Android 8 не вызывается.
     */
    static boolean fresh(Context c, Store st) {
        if (System.currentTimeMillis() - st.lnum("cable_at", 0) > FRESH_MS) return false;
        int plugged = -1;
        try {
            Intent b = c.getApplicationContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b != null) plugged = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1);
        } catch (RuntimeException ignored) { }
        if (plugged == 0 || plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS) {
            st.putLong("cable_at", 0);
            okKey = "";
            return false;
        }
        return true;
    }

    /**
     * Адрес по кабелю для этого компьютера — если кабель свежий и компьютер прислал
     * метку; иначе null. Саму метку проверяет охрана петли при каждом соединении.
     */
    static Url cableFor(Context c, Store st, String lan) {
        if (lan == null || lan.isEmpty()) return null;
        if (!Pc.norm(lan).equals(st.str("cable_lan"))) return null;
        if (st.str("cable_mark").isEmpty() || !fresh(c, st)) return null;
        int port = (int) st.lnum("cable_port", 0);
        if (port <= 0) return null;
        return new Url(false, "127.0.0.1", port);
    }
}
