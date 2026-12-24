package ru.raketo4ka.ryadom.net;

import java.io.IOException;
import java.util.Locale;

/**
 * Адрес компьютера: схема, хост, порт и, для своего сервера (трубы на VPS), отпечаток ключа
 * ПК. Путь не храним — он у каждого запроса свой.
 */
public final class Url {
    public final boolean tls;
    public final String host;
    public final int port;
    /**
     * Отпечаток ключа ПК (vps/PROTOKOL.md: SHA-256 от SPKI, base64url без «=») — из «#k=…»
     * адреса в QR. Есть — соединение принимается, только если ключ ПК ровно этот (Net.pinned),
     * имя и цепочка сертификатов не сверяются. Пусто — обычная проверка сертификата.
     */
    public final String key;

    public Url(boolean tls, String host, int port) { this(tls, host, port, ""); }

    public Url(boolean tls, String host, int port, String key) {
        this.tls = tls;
        this.host = host;
        this.port = port;
        this.key = key == null ? "" : key;
    }

    /**
     * Понимает «https://pc.example.net», «http://192.168.1.5:8787/», «192.168.1.5»
     * и «192.168.1.5:8787». Без схемы — это адрес в домашней сети, то есть http,
     * и порт по умолчанию тот, на котором работает программа, 8787.
     * Адрес своего сервера — «https://203.0.113.7/#k=<отпечаток ключа ПК>»: отпечаток
     * только для https (без схемы с ним — тоже https), испорченный — ошибка, а не адрес без него.
     */
    public static Url parse(String s) throws IOException {
        if (s == null) throw new IOException("пустой адрес");
        s = s.trim();
        String key = "";
        int hash = s.indexOf('#');
        if (hash >= 0) {
            key = fragKey(s.substring(hash + 1));
            s = s.substring(0, hash);
        }
        boolean tls = false;
        boolean schemeGiven = false;
        String low = s.toLowerCase(Locale.ROOT);
        if (low.startsWith("https://")) { tls = true; s = s.substring(8); schemeGiven = true; }
        else if (low.startsWith("http://")) { s = s.substring(7); schemeGiven = true; }
        else if (low.startsWith("wss://")) { tls = true; s = s.substring(6); schemeGiven = true; }
        else if (low.startsWith("ws://")) { s = s.substring(5); schemeGiven = true; }
        if (!key.isEmpty()) {
            // Отпечаток без шифрования ничего не защищает: пропуск ушёл бы открытым текстом.
            if (schemeGiven && !tls) throw new IOException("отпечаток ключа — только для https");
            tls = true;
        }
        int cut = s.length();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '/' || c == '?' || c == '#') { cut = i; break; }
        }
        s = s.substring(0, cut);
        int at = s.lastIndexOf('@');
        if (at >= 0) s = s.substring(at + 1);
        if (s.isEmpty()) throw new IOException("пустой адрес");
        String host = s;
        int port = -1;
        if (s.startsWith("[")) {
            int e = s.indexOf(']');
            if (e < 0) throw new IOException("неверный адрес");
            host = s.substring(1, e);
            if (e + 1 < s.length() && s.charAt(e + 1) == ':') port = num(s.substring(e + 2));
        } else {
            int c = s.lastIndexOf(':');
            if (c >= 0 && s.indexOf(':') == c) { host = s.substring(0, c); port = num(s.substring(c + 1)); }
        }
        if (host.isEmpty()) throw new IOException("пустой адрес");
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c <= ' ' || c == '"' || c == '<' || c == '>' || c == '\\') throw new IOException("неверный адрес");
        }
        if (port < 0) port = tls ? 443 : (schemeGiven ? 80 : 8787);
        if (port <= 0 || port > 65535) throw new IOException("неверный порт");
        return new Url(tls, host.toLowerCase(Locale.ROOT), port, key);
    }

    /** Отпечаток из фрагмента «k=…» (среди прочих через &); нет k= — пусто. */
    private static String fragKey(String frag) throws IOException {
        for (String kv : frag.split("&")) {
            if (!kv.startsWith("k=")) continue;
            String k = KeyPin.norm(kv.substring(2));
            if (k == null) throw new IOException("неверный отпечаток ключа компьютера");
            return k;
        }
        return "";
    }

    static int num(String s) throws IOException {
        try { return Integer.parseInt(s.trim()); }
        catch (NumberFormatException e) { throw new IOException("неверный порт"); }
    }

    /** Для ввода адреса и QR. Кабельный транспорт отдельно проверяет локальное подключение. */
    public boolean pointsToPhone() {
        String h = host.endsWith(".") ? host.substring(0, host.length()-1) : host;
        return h.equalsIgnoreCase("localhost") || h.matches("127(?:\\.[0-9]{1,3}){1,3}")
                || h.equals("::1") || h.equals("0:0:0:0:0:0:0:1");
    }

    /** Такой QR ведёт в частную сеть. Не разрешаем DNS-имена для выбора сети. */
    public boolean localRelay() {
        return tls && !key.isEmpty() && privateV4();
    }

    /** Только канонический локальный IPv4, без DNS и альтернативной записи чисел. */
    public boolean privateV4() {
        if (!host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return false;
        String[] fields = host.split("\\.");
        for (String field : fields) {
            if ((field.length() > 1 && field.startsWith("0")) || Integer.parseInt(field) > 255) return false;
        }
        int first = Integer.parseInt(fields[0]), second = Integer.parseInt(fields[1]);
        return first == 10 || (first == 172 && second >= 16 && second <= 31)
                || (first == 192 && second == 168);
    }

    /** Значение заголовка Host: порт по умолчанию не пишем. */
    public String hostHeader() {
        boolean def = tls ? port == 443 : port == 80;
        String h = host.indexOf(':') >= 0 ? "[" + host + "]" : host;
        return def ? h : h + ":" + port;
    }

    /** Схема, хост и порт — без отпечатка: «https://203.0.113.7». */
    public String address() {
        return (tls ? "https://" : "http://") + hostHeader();
    }

    /**
     * Нормальная запись: «http://192.168.1.5:8787», «https://pc.example.net»,
     * «https://203.0.113.7#k=<отпечаток>». Отпечаток в ней — чтобы он не терялся по дороге
     * (настройки, список адресов просмотра): parse читает запись обратно тем же адресом.
     */
    @Override public String toString() {
        return key.isEmpty() ? address() : address() + "#k=" + key;
    }

    /** То, что показываем человеку: без схемы и без порта по умолчанию. */
    public String shortText() {
        return hostHeader();
    }

    public static boolean isIpLiteral(String h) {
        if (h.indexOf(':') >= 0) return true;
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (!(c == '.' || (c >= '0' && c <= '9'))) return false;
        }
        return true;
    }

    @Override public boolean equals(Object o) {
        if (!(o instanceof Url)) return false;
        Url u = (Url) o;
        return u.tls == tls && u.port == port && u.host.equals(host) && u.key.equals(key);
    }

    @Override public int hashCode() { return (host.hashCode() * 31 + port + (tls ? 1 : 0)) * 31 + key.hashCode(); }
}
