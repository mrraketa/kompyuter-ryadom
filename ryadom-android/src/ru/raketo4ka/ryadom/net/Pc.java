package ru.raketo4ka.ryadom.net;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Сохранённый компьютер: имя, адрес в домашней сети (http), адрес своего сервера (труба на
 * VPS, с отпечатком ключа ПК), постоянный адрес (https) и пропуск. Список хранится строкой
 * JSON в настройках приложения.
 */
public final class Pc {
    public String name = "";
    public String lan = "";
    public String home = "";
    // Адрес своего сервера вместе с отпечатком ключа этого ПК — как пришёл в QR или ссылке:
    // «https://203.0.113.7#k=…» (запись Url.toString). Через него пускает только ПК с этим
    // ключом (Net.pinned). Пусто — своего сервера нет.
    public String relay = "";
    public String token = "";
    // Пропуск, который компьютер перестал принимать (истёк или устройство выгнали).
    // Шлём его при новом входе: компьютер обновит ту же запись об этом телефоне.
    public String prev = "";
    public long last;
    public int cursorMode = Cursor.PHONE; // Отдельно для каждого ПК.
    public long lastConnection; // Только подтверждённая связь. last меняется и при неудачной попытке.
    // Этот компьютер хоть раз подтвердил себя подписью при поиске: значит, на нём
    // новая программа, и ответ без подписи от его адреса — уже не он (docs/poisk.md).
    public boolean sig;
    // Пропуск пришёл ссылкой ryadom://open, а входа кодом или по кабелю ещё не было.
    // Такой компьютер не считается своим для отладки по Wi-Fi (КА-3).
    public boolean linked;
    public boolean training;

    /** До 0.50 стенд сохранялся без явной метки. Имени без адреса стенда недостаточно. */
    public void applyTrainingPolicy() {
        if (!training && "Учебный ПК".equals(name)) {
            try { training = Url.parse(relay).localRelay(); } catch (IOException ignored) { }
        }
        if (training) lan = home = "";
    }

    /** На стенде даже при ошибке ключа не должно остаться запасного адреса. */
    public static String[] trainingAddresses(String relay) {
        if (relay != null && !relay.isEmpty()) try {
            Url u = Url.parse(relay);
            if (u.tls && !u.key.isEmpty()) return new String[] { u.toString() };
        } catch (IOException ignored) { }
        return new String[0];
    }

    // У ПК с несколькими адаптерами адрес из /stat может быть недоступен
    // с телефона. Сохраняем путь, по которому сам /stat уже ответил.
    // Через VPS и HTTPS берём локальный адрес от ПК, как и раньше.
    public static String confirmedLan(Url via, String reported) {
        if (reported.isEmpty() || via.tls || !via.privateV4()) return reported;
        return via.toString();
    }

    public Pc() { }

    public Pc(String name, String lan, String home, String token) {
        this.name = name == null ? "" : name;
        this.lan = lan == null ? "" : lan;
        this.home = home == null ? "" : home;
        this.token = token == null ? "" : token;
    }

    /** Пропуск для повторного входа: действующий или последний отвергнутый. */
    public String oldToken() { return !token.isEmpty() ? token : prev; }

    /**
     * Тот же компьютер? Совпал адрес в сети или постоянный адрес. Только для
     * адресов, которым верим (сохранённые, введённые руками, из /stat), — не для
     * ответа на поиск: его подделает любое устройство в сети (КС-1).
     */
    public boolean same(String lanAddr, String homeAddr) { return same(lanAddr, homeAddr, ""); }

    /**
     * То же и по адресу своего сервера — вместе с отпечатком: тот же IP с другим ключом —
     * другой компьютер (или переустановленный), и прежняя запись с её пропуском ему не отходит.
     */
    public boolean same(String lanAddr, String homeAddr, String relayAddr) {
        if (training) return !relay.isEmpty() && norm(relay).equals(norm(relayAddr));
        return (!lan.isEmpty() && norm(lan).equals(norm(lanAddr)))
                || (!home.isEmpty() && norm(home).equals(norm(homeAddr)))
                || (!relay.isEmpty() && norm(relay).equals(norm(relayAddr)));
    }

    /**
     * Найденный в сети — этот компьютер? Новая программа на компьютере доказывает
     * это подписью нашим пропуском (docs/poisk.md). Прежняя подписи не даёт — тогда
     * только совпадение адреса IP:порт с сохранённым, и то если запись ни разу не
     * подтверждалась подписью. По имени и постоянному адресу из ответа — никогда.
     */
    public boolean mine(Discovery.Found f) {
        if (training) return false;
        if (!token.isEmpty() && f.signed.contains(token)) return true;
        if (f.sig || sig) return false;
        return !lan.isEmpty() && norm(lan).equals(norm(f.lan()));
    }

    /** Можно ли использовать свою запись после подтверждения ссылки.
     * Для сети одного совпадения IP недостаточно. У VPS сверяем и сохранённый ключ. */
    public boolean matchesLink(Url u, Iterable<Discovery.Found> found) {
        if (training) return !u.key.isEmpty() && u.toString().equals(norm(relay));
        if (u.tls) return u.toString().equals(norm(u.key.isEmpty() ? home : relay));
        if (token.isEmpty() || !u.toString().equals(norm(lan))) return false;
        for (Discovery.Found f : found)
            if (f.signed.contains(token) && u.toString().equals(norm(f.lan()))) return true;
        return false;
    }

    public static String norm(String a) {
        if (a == null || a.isEmpty()) return "";
        try { return Url.parse(a).toString(); } catch (IOException e) { return a.trim(); }
    }

    /**
     * Какие адреса пробовать и в каком порядке. Нашёлся в сети и подтвердился
     * (mine) — сначала адрес в сети (он быстрее, и это точно этот компьютер);
     * запасным — постоянный https. Не нашёлся — только https: сохранённый http-адрес
     * вне дома ведёт в чужую сеть, и пропуск ушёл бы туда открытым текстом (КС-2).
     * Дома, где роутер глушит поиск, остаётся «Ввести адрес вручную».
     * Порядок: дом → свой сервер (с отпечатком ключа) → прочие (постоянный адрес роутера).
     */
    public List<Url> order(String foundLan) {
        List<Url> r = new ArrayList<>();
        String[] candidates = training ? trainingAddresses(relay) : addresses(foundLan, relay, home, true);
        for (String a : candidates) addUrl(r, a);
        return r;
    }

    /** Один порядок для входа и сеанса. Не повторяем попытку на тот же VPS без ключа. */
    public static String[] addresses(String lan, String relay, String home, boolean lanFirst) {
        int hash = relay == null ? -1 : relay.indexOf('#');
        if (hash >= 0 && ("&" + relay.substring(hash + 1)).contains("&k=")) {
            // Даже повреждённый #k= запрещает такой повтор. Адрес без фрагмента
            // нужен только для сравнения. В список всегда идёт исходная строка relay.
            String base = relay.substring(0, hash);
            try {
                Url vps = Url.parse(base.contains("://") ? base : "https://" + base);
                if (withoutKey(lan, vps)) lan = "";
                if (withoutKey(home, vps)) home = "";
            } catch (IOException ignored) { }
        }
        return lanFirst ? new String[] { lan, relay, home } : new String[] { relay, home, lan };
    }

    private static boolean withoutKey(String address, Url vps) {
        if (address == null || address.isEmpty()) return false;
        try {
            Url u = Url.parse(address);
            return u.key.isEmpty() && u.host.equals(vps.host) && u.port == vps.port;
        } catch (IOException e) { return false; }
    }

    private static void addUrl(List<Url> r, String a) {
        if (a == null || a.isEmpty()) return;
        try {
            Url u = Url.parse(a);
            if (!r.contains(u)) r.add(u);
        } catch (IOException ignored) { }
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("lan", lan);
        m.put("home", home);
        if (!relay.isEmpty()) m.put("relay", relay);
        m.put("token", token);
        m.put("prev", prev);
        m.put("last", (double) last);
        if (lastConnection > 0) m.put("connected", (double) lastConnection);
        if (cursorMode == Cursor.PC) m.put("videoCursorOnly", true); // Совместимость с 0.64.
        if (cursorMode == Cursor.BOTH) m.put("bothCursors", true);
        if (sig) m.put("sig", true);
        if (linked) m.put("linked", true);
        if (training) m.put("training", true);
        return m;
    }

    public static Pc fromMap(Map<String, Object> m) {
        Pc p = new Pc(Json.str(m, "name", ""), Json.str(m, "lan", ""), Json.str(m, "home", ""),
                Json.str(m, "token", ""));
        p.relay = Json.str(m, "relay", "");
        p.prev = Json.str(m, "prev", "");
        p.last = Json.num(m, "last", 0);
        p.lastConnection = Json.num(m, "connected", 0);
        p.cursorMode = Boolean.TRUE.equals(m.get("videoCursorOnly")) ? Cursor.PC
                : Boolean.TRUE.equals(m.get("bothCursors")) ? Cursor.BOTH : Cursor.PHONE;
        p.sig = Json.num(m, "sig", 0) != 0;
        p.linked = Json.num(m, "linked", 0) != 0;
        p.training = Boolean.TRUE.equals(m.get("training"));
        p.applyTrainingPolicy();
        return p;
    }

    public static String listToJson(List<Pc> l) {
        List<Object> a = new ArrayList<>();
        for (Pc p : l) a.add(p.toMap());
        return Json.write(a);
    }

    @SuppressWarnings("unchecked")
    public static List<Pc> listFromJson(String s) {
        List<Pc> r = new ArrayList<>();
        if (s == null || s.isEmpty()) return r;
        try {
            Object v = Json.parse(s);
            if (!(v instanceof List)) return r;
            for (Object o : (List<Object>) v) if (o instanceof Map) r.add(fromMap((Map<String, Object>) o));
        } catch (IOException ignored) { }
        return r;
    }

    /**
     * С ПК 20 страница передаёт только адрес ryadom://open?u=<адрес>.
     * Прежние ссылки с t или pin по-прежнему понимаем.
     * Адрес своего сервера несёт отпечаток ключа ПК (vps/PROTOKOL.md): внутри u= («…%23k%3D…»),
     * отдельным k= или после «#» самой ссылки (в том числе незакодированный «#» внутри u=, —
     * тогда хвост ссылки и есть «фрагмент»). Два разных отпечатка или испорченный — ссылку не
     * принимаем: угадывать, какому ключу верить, нельзя. Адрес с отпечатком отдаём записью
     * Url.toString — «https://…#k=…».
     * {адрес, пропуск, код} (пропуск или код могут быть пустыми) или null.
     */
    public static String[] parseLink(String link) {
        if (link == null || !link.startsWith("ryadom://")) return null;
        int q = link.indexOf('?');
        if (q < 0) return null;
        String u = null, pin = "", tok = "", key = null;
        for (String kv : link.substring(q + 1).replace('#', '&').split("&")) {
            int e = kv.indexOf('=');
            if (e <= 0) continue;
            String k = kv.substring(0, e), v = Http.dec(kv.substring(e + 1));
            if (k.equals("u")) u = v;
            else if (k.equals("pin")) pin = v;
            else if (k.equals("t")) tok = v.trim();
            else if (k.equals("k")) {
                String nk = KeyPin.norm(v);
                if (nk == null || (key != null && !key.equals(nk))) return null;
                key = nk;
            }
        }
        if (u == null || u.isEmpty()) return null;
        Url pu;
        try { pu = Url.parse(u); } catch (IOException e) { return null; }
        if (key != null) {
            if (!pu.key.isEmpty() && !pu.key.equals(key)) return null;
            try { pu = Url.parse(pu.address() + "#k=" + key); } catch (IOException e) { return null; }
            if (!pu.tls) return null;
        }
        if (!pu.key.isEmpty()) u = pu.toString();
        // Пропуск идёт в заголовок Cookie — только буквы и цифры, чтобы ссылкой
        // нельзя было подсунуть в запрос лишние строки.
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < tok.length() && t.length() < 128; i++) {
            char c = tok.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) t.append(c);
            else { t.setLength(0); break; }
        }
        StringBuilder d = new StringBuilder();
        for (int i = 0; i < pin.length(); i++) if (Character.isDigit(pin.charAt(i))) d.append(pin.charAt(i));
        if (t.length() == 0 && d.length() == 0) return new String[] { u, "", "" };
        return new String[] { u, t.toString(), d.toString() };
    }
}
