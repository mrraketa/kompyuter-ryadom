package ru.raketo4ka.ryadom;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import ru.raketo4ka.ryadom.net.Cursor;
import ru.raketo4ka.ryadom.net.Pc;
import ru.raketo4ka.ryadom.net.Url;

/** Сохранённые компьютеры и мелкие настройки (звук, режим касания, место кнопки, обновление). */
final class Store {
    private final SharedPreferences sp;

    Store(Context c) { sp = c.getSharedPreferences("ryadom", Context.MODE_PRIVATE); }

    synchronized List<Pc> pcs() { return Pc.listFromJson(sp.getString("pcs", "")); }

    synchronized void savePcs(List<Pc> l) { sp.edit().putString("pcs", Pc.listToJson(l)).apply(); }

    /** Найти по адресу в сети или постоянному; нет — null. */
    synchronized Pc find(String lan, String home) { return find(lan, home, ""); }

    /** Найти по адресу в сети, постоянному или своего сервера (с отпечатком); нет — null. */
    synchronized Pc find(String lan, String home, String relay) {
        for (Pc p : pcs()) if (p.same(lan, home, relay)) return p;
        return null;
    }

    /** Пропуска сохранённых компьютеров, свежие первыми — для подписи поиска. */
    synchronized Pc savedWithToken(String token) {
        if (!token.isEmpty()) for (Pc p : pcs()) if (token.equals(p.token)) return p;
        return null;
    }

    synchronized List<String> tokens() {
        List<String> r = new ArrayList<>();
        for (Pc p : pcs()) if (!p.token.isEmpty()) r.add(p.token);
        return r;
    }

    // Не ищем по IP: по тому же адресу может оказаться другой компьютер.
    synchronized void setCursorMode(String token, int mode) {
        if (mode < Cursor.PHONE || mode > Cursor.BOTH) return;
        if (token == null || token.isEmpty()) return;
        List<Pc> all = pcs();
        for (Pc p : all) if (token.equals(p.token)) {
            if (p.cursorMode != mode) {
                p.cursorMode = mode;
                savePcs(all);
            }
            return;
        }
    }

    synchronized void connected(String token) {
        if (token == null || token.isEmpty()) return;
        List<Pc> all = pcs();
        for (Pc p : all) if (token.equals(p.token)) {
            p.lastConnection = System.currentTimeMillis();
            savePcs(all);
            return;
        }
    }

    synchronized Pc put(Pc n) { return put(n, null); }

    /**
     * Добавить или обновить: пустые поля нового не затирают сохранённое. into —
     * какую запись обновить, если это известно (вход в сохранённый компьютер,
     * найденный по подписи на новом адресе): тогда её ищут по её прежним адресам.
     */
    synchronized Pc put(Pc n, Pc into) {
        n.applyTrainingPolicy();
        List<Pc> l = pcs();
        Pc hit = null;
        if (!n.token.isEmpty()) for (Pc p : l) if (n.token.equals(p.token)) { hit = p; break; }
        if (hit == null && into != null) for (Pc p : l) if (p.same(into.lan, into.home, into.relay)) { hit = p; break; }
        if (hit == null) for (Pc p : l) if (p.same(n.lan, n.home, n.relay)) { hit = p; break; }
        if (hit == null) {
            hit = new Pc();
            l.add(0, hit);
        }
        if (!n.name.isEmpty()) hit.name = n.name;
        if (!n.lan.isEmpty()) hit.lan = Pc.norm(n.lan);
        if (!n.home.isEmpty()) hit.home = Pc.norm(n.home);
        if (!n.relay.isEmpty()) hit.relay = Pc.norm(n.relay);
        hit.training |= n.training;
        hit.applyTrainingPolicy();
        if (!n.token.isEmpty()) {
            if (!n.token.equals(hit.token)) {
                // Новый пропуск: подписью его ещё не проверяли, а пришёл ли он
                // ссылкой — знает только тот, кто его принёс.
                if (into == null && !hit.token.isEmpty()) hit.cursorMode = Cursor.PHONE;
                hit.sig = false;
                hit.linked = n.linked;
            } else if (!n.linked) hit.linked = false;
            hit.token = n.token;
            hit.prev = "";          // новый пропуск есть — старый больше не нужен
        }
        if (n.last > 0) hit.last = n.last;
        // Свежие — выше
        List<Pc> sorted = new ArrayList<>(l);
        sorted.sort((a, b) -> Long.compare(b.last, a.last));
        savePcs(sorted);
        return hit;
    }

    synchronized void remove(Pc x) {
        List<Pc> l = pcs();
        List<Pc> keep = new ArrayList<>();
        for (Pc p : l) if (!p.same(x.lan, x.home, x.relay)) keep.add(p);
        savePcs(keep);
    }

    /**
     * Пропуск больше не принимают — забываем его, но сам компьютер оставляем.
     * Сам пропуск откладываем в prev: при новом входе он уйдёт компьютеру, и тот
     * обновит прежнюю запись об этом телефоне вместо новой.
     */
    synchronized void dropToken(String lan, String home, String relay) {
        List<Pc> l = pcs();
        for (Pc p : l) if (p.same(lan, home, relay) && !p.token.isEmpty()) {
            p.prev = p.token;
            p.token = "";
        }
        savePcs(l);
    }

    /**
     * Подпись этим пропуском сошлась: компьютер умеет подписывать, и ответ без
     * подписи от его адреса больше не засчитается (подставной на месте ПК).
     */
    synchronized void markSig(String token) {
        if (token == null || token.isEmpty()) return;
        List<Pc> l = pcs();
        boolean ch = false;
        for (Pc p : l) if (token.equals(p.token) && !p.sig) { p.sig = true; ch = true; }
        if (ch) savePcs(l);
    }

    /**
     * Свежие адреса компьютера из /stat — ответа, полученного с действующим
     * пропуском. Только отсюда меняются адреса сохранённой записи, а не из ответа
     * на поиск (КС-1). Прежняя программа на компьютере их не даёт — ничего не
     * меняем. Запись — та, у которой этот пропуск. Вернёт её с новыми адресами
     * или null, если адреса менять было нечего.
     */
    synchronized Pc readdr(String token, String lanUrl, String homeUrl) {
        if (token == null || token.isEmpty()) return null;
        List<Pc> l = pcs();
        for (Pc p : l) {
            if (!token.equals(p.token)) continue;
            if (p.training) return null;
            boolean ch = false;
            // Адреса в /stat даёт только новая программа, а она подписывает ответ на
            // поиск этим пропуском. Значит, запись отныне «подтверждалась подписью»,
            // даже если дома её после обновления ещё не искали: кто входит только из
            // интернета, иначе так и узнавал бы по одному IP:порт подставного в
            // чужой Wi-Fi с той же подсетью и слал бы ему пропуск по http (КС-1, КС-2).
            boolean sg = lanUrl != null && !lanUrl.isEmpty() && !p.sig;
            if (sg) p.sig = true;
            try {
                Url lu = Url.parse(lanUrl == null ? "" : lanUrl);
                if (!lu.tls && !lu.host.startsWith("127.") && !Pc.norm(lanUrl).equals(p.lan)) { p.lan = Pc.norm(lanUrl); ch = true; }
            } catch (IOException ignored) { }
            try {
                Url hu = Url.parse(homeUrl == null ? "" : homeUrl);
                if (hu.tls && !Pc.norm(homeUrl).equals(p.home)) { p.home = Pc.norm(homeUrl); ch = true; }
            } catch (IOException ignored) { }
            if (ch || sg) savePcs(l);
            return ch ? p : null;
        }
        return null;
    }

    boolean bool(String k, boolean def) { return sp.getBoolean(k, def); }

    void putBool(String k, boolean v) { sp.edit().putBoolean(k, v).apply(); }

    boolean has(String k) { return sp.contains(k); }

    /** commit, а не apply: пишет фоновое задание, после которого процесс могут сразу убить. */
    void commitBool(String k, boolean v) { sp.edit().putBoolean(k, v).commit(); }

    void commitLong(String k, long v) { sp.edit().putLong(k, v).commit(); }

    float fnum(String k, float def) { return sp.getFloat(k, def); }

    void putNum(String k, float v) { sp.edit().putFloat(k, v).apply(); }

    long lnum(String k, long def) { return sp.getLong(k, def); }

    void putLong(String k, long v) { sp.edit().putLong(k, v).apply(); }

    String str(String k) { return sp.getString(k, ""); }

    /** Пустая строка — убрать ключ. commit, а не apply: пишет приёмник, после которого процесс могут сразу убить. */
    // Ползунок качества обновляется много раз за кадр. Запись на диск — вне UI.
    void putProfile(String key,QSet q) { sp.edit().putString(key,q.save()).apply(); }
    void putStr(String k, String v) {
        if (v == null || v.isEmpty()) sp.edit().remove(k).commit();
        else sp.edit().putString(k, v).commit();
    }

    /** Прочитать и сразу забыть — для сообщений, которые показываются один раз. */
    synchronized String take(String k) {
        String v = sp.getString(k, "");
        if (!v.isEmpty()) sp.edit().remove(k).apply();
        return v;
    }
}
