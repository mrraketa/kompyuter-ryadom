package ru.raketo4ka.ryadom.net;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Обычные запросы к программе: вход по коду, проверка пропуска, имя, /stat, обновление. */
public final class Api {
    private Api() { }

    static final int TIMEOUT = 7000;
    // Как в Session: короткая попытка в домашней сети, только если дальше есть HTTPS.
    private static final int POKAZ_LAN_TIMEOUT = 1800;
    private static final Pattern ERR = Pattern.compile("<div class='e'>(.*?)</div>", Pattern.DOTALL);
    private static final Pattern TITLE = Pattern.compile("<title>(.*?)</title>", Pattern.DOTALL);

    /** Сколько ждём ответа на /auth: это лишь вопрос «как входить», дольше держать человека незачем. */
    static final int AUTH_TIMEOUT = 5000;

    /** Как этот компьютер пускает: способ входа, какой код, и пришли ли мы из домашней сети. */
    public static final class AuthInfo {
        /** «totp» — шесть цифр из приложения-аутентификатора, «pin» — постоянный код из окна программы. */
        public final String mode;
        /** Запрос пришёл из домашней сети (не через постоянный адрес) — там можно войти без кода. */
        public final boolean home;
        public final boolean training;
        /**
         * Способ входа (ПК с 24.11.2026): «code» — код, «password» — логин и пароль, «both» — и
         * пароль, и код (какой — в mode). Прежний ПК поля не шлёт — это «code».
         */
        public final String login;

        public AuthInfo(String mode, boolean home) { this(mode, home, "code"); }

        public AuthInfo(String mode, boolean home, String login) {
            this(mode, home, login, false);
        }

        private AuthInfo(String mode, boolean home, String login, boolean training) {
            this.training = training;
            this.mode = mode;
            this.home = home;
            this.login = login;
        }

        public boolean totp() { return "totp".equals(mode); }

        /** Нужны логин и пароль («Логин и пароль» или «Оба сразу»). */
        public boolean password() { return !"code".equals(login); }

        /** Нужны и пароль, и код. */
        public boolean both() { return "both".equals(login); }
    }

    /**
     * GET /auth, пропуск не нужен. Ответ {"mode":"totp"|"pin","home":true|false,"login":"code"|"password"|"both"}.
     * Старая программа /auth не знает: отвечает 401 или страницей входа — значит,
     * у неё постоянный код и входа без кода нет. Не ответил вовсе — IOException:
     * тогда пробуют другой адрес. Совместимость со старым ПК нужна только для
     * прямого подключения. У ПК с поддержкой VPS всегда есть /auth.
     */
    public static AuthInfo auth(Url u) throws IOException {
        Http.Resp r = Http.get(u, "/auth", null, AUTH_TIMEOUT);
        boolean relay = !u.key.isEmpty();
        if (r.code != 200) {
            if (!relay && r.code == 401) return new AuthInfo("pin", false);
            throw new IOException("/auth: HTTP " + r.code);
        }
        Map<String, Object> m;
        try {
            m = Json.obj(r.text());
        } catch (IOException e) {
            if (relay || !Pattern.compile("(?i)<input\\b[^>]*\\sname\\s*=\\s*['\"]?pin\\b").matcher(r.text()).find()) throw e;
            return new AuthInfo("pin", false);        // страница входа вместо JSON — старая программа
        }
        String mode = Json.str(m, "mode", "");
        String lg = m.containsKey("login") ? Json.str(m, "login", "") : "code";
        if (!("pin".equals(mode) || "totp".equals(mode))
                || !("code".equals(lg) || "password".equals(lg) || "both".equals(lg))
                || !(m.get("home") instanceof Boolean) || (relay && !Boolean.FALSE.equals(m.get("home")))) {
            throw new IOException("Некорректный ответ /auth");
        }
        boolean training = Boolean.TRUE.equals(m.get("training"));
        if (training && !relay) throw new IOException("Учебный ПК доступен только через VPS");
        return new AuthInfo(mode, Boolean.TRUE.equals(m.get("home")), lg, training);
    }

    /** Без ответа нельзя показывать форму или отправлять код из ссылки. */
    public static final class LoginTarget {
        public final Url url;
        public final AuthInfo info;

        private LoginTarget(Url url, AuthInfo info) {
            this.url = url;
            this.info = info;
        }

        /** Применяем форму только к выбранному адресу, если он по-прежнему разрешён. */
        public String[] forSubmit(String[] allowed) {
            for (String a : allowed) {
                if (a == null || a.isEmpty()) continue;
                try {
                    if (url.equals(Url.parse(a))) return new String[]{a};
                } catch (IOException ignored) { }
            }
            return new String[0];
        }
    }

    public static LoginTarget findLogin(String[] addresses) throws IOException {
        IOException failure = null;
        for (String address : addresses) {
            if (address == null || address.isEmpty()) continue;
            try {
                Url u = Url.parse(address);
                return new LoginTarget(u, auth(u));
            } catch (IOException e) {
                if (!(failure instanceof KeyMismatchException)) failure = e;
                Zhurnal.w("вход: нет ответа /auth — " + e.getMessage());
            }
        }
        throw failure != null ? failure : new IOException("Нет адреса компьютера");
    }

    /** Вход по коду без имени устройства — как раньше (проверка NetCheck). */
    public static String login(Url u, String pin) throws IOException {
        return login(u, pin, null, null);
    }

    /**
     * Вход: GET /?pin=XXXXXX&n=<имя телефона>&t=<прошлый пропуск>. Верный код — 302
     * и cookie t=…. Неверный или слишком много попыток — страница входа с текстом ошибки.
     * Имя — чтобы владелец видел в программе, какой это телефон, и мог его выгнать.
     * Прошлый пропуск — чтобы после истечения компьютер обновил ту же запись, а не
     * завёл рядом вторую. Из домашней сети с кодом из аутентификатора код может быть пустым.
     */
    public static String login(Url u, String pin, String device, String oldToken) throws IOException {
        StringBuilder q = new StringBuilder("/?pin=").append(Http.enc(pin == null ? "" : pin));
        if (device != null && !device.isEmpty()) q.append("&n=").append(Http.enc(device));
        if (oldToken != null && !oldToken.isEmpty()) q.append("&t=").append(Http.enc(oldToken));
        Http.Resp r = Http.get(u, q.toString(), null, TIMEOUT);
        String t = r.cookie("t");
        if (t != null && !t.isEmpty()) return t;
        if (r.code == 200) {
            Matcher m = ERR.matcher(r.text());
            if (m.find()) {
                String e = m.group(1).trim();
                throw new AuthException(e, e.startsWith("Слишком"));
            }
            throw new AuthException("Компьютер не принял код", false);
        }
        throw new IOException("компьютер ответил " + r.code);
    }

    /**
     * Вход логином и паролем (способ «Логин и пароль» или «Оба сразу»): POST /login, поля —
     * только в теле формы (u, p, pin, n, t): адрес запроса оседает в журналах посредников,
     * тело — нет. Ответ — как у входа кодом: 302 и cookie t=…, ошибка — страница входа с
     * текстом. code — код у «Оба сразу» (иначе null), oldToken — прежний пропуск этого
     * компьютера: тогда он обновит ту же запись. Пароль здесь не хранится и не пишется в журнал.
     */
    public static String loginPass(Url u, String user, String pass, String code, String device, String oldToken) throws IOException {
        StringBuilder b = new StringBuilder();
        b.append("u=").append(Http.enc(user == null ? "" : user.trim()));
        b.append("&p=").append(Http.enc(pass == null ? "" : pass));
        if (code != null && !code.isEmpty()) b.append("&pin=").append(Http.enc(code));
        if (device != null && !device.isEmpty()) b.append("&n=").append(Http.enc(device));
        if (oldToken != null && !oldToken.isEmpty()) b.append("&t=").append(Http.enc(oldToken));
        byte[] body = b.toString().getBytes(StandardCharsets.UTF_8);
        b.setLength(0);
        Http.Resp r;
        try {
            r = Http.postForm(u, "/login", body, TIMEOUT, 1 << 20);
        } finally {
            java.util.Arrays.fill(body, (byte) 0);
        }
        String t = r.cookie("t");
        if (t != null && !t.isEmpty()) return t;
        if (r.code == 200) {
            Matcher m = ERR.matcher(r.text());
            if (m.find()) {
                String e = m.group(1).trim();
                throw new AuthException(e, e.startsWith("Слишком"));
            }
            throw new AuthException("Компьютер не принял логин и пароль", false);
        }
        if (r.code == 403) throw new IOException(FORBIDDEN);
        if (r.code == 401 || r.code == 404) throw new AuthException("На компьютере старая программа — входа по паролю у неё нет. Обнови её", false);
        throw new IOException("компьютер ответил " + r.code);
    }

    /**
     * Ответ 403 (Т-24): пропуск компьютер не отвергал — им он отвечает 401. 403 шлёт посредник
     * (роутер, прокси) или ПК на чужую страницу и неверный ключ кабеля. Пропуск не стираем
     * и кода не просим — говорим как есть.
     */
    public static final String FORBIDDEN = "компьютер отказал (403)";

    /** Пропуск ещё действует? /stat без пропуска отвечает 401; 403 — не ответ про пропуск (Т-24). */
    public static boolean tokenOk(Url u, String token) throws IOException {
        Http.Resp r = Http.get(u, "/stat", token, TIMEOUT);
        if (r.code == 401) return false;
        if (r.code == 403) throw new IOException(FORBIDDEN);
        if (r.code != 200) throw new IOException("компьютер ответил " + r.code);
        return true;
    }

    /** Имя компьютера — из заголовка страницы, как его показывает браузер. */
    public static String name(Url u, String token) {
        try {
            Http.Resp r = Http.get(u, "/", token, TIMEOUT);
            if (r.code != 200) return null;
            Matcher m = TITLE.matcher(r.text());
            if (!m.find()) return null;
            String n = m.group(1).trim();
            if (n.isEmpty() || n.equals("Вход") || n.length() > 60) return null;
            return n;
        } catch (IOException e) {
            return null;
        }
    }

    public static Map<String, Object> stat(Url u, String token) throws IOException {
        return parseStats(Http.get(u, "/stat", token, TIMEOUT));
    }

    public static Map<String, Object> stat(Session s, Url u, long gen, boolean brief) throws IOException {
        return parseStats(s.request(u, gen, brief ? "/stat?brief=1" : "/stat", TIMEOUT));
    }

    private static Map<String, Object> parseStats(Http.Resp r) throws IOException {
        if (r.code == 401) throw new AuthException("нужен код доступа", false);
        if (r.code != 200) throw new IOException("компьютер ответил " + r.code);
        return Json.obj(r.text());
    }

    /**
     * Качество трансляции — тот же GET /q, что шлёт страница: потолок потока,
     * кадры в секунду и бережность сжатия. Компьютер сверяет с прошлым выбором
     * и перезапускает кодер, только если что-то поменялось; ответ — 204.
     */
    public static void quality(Url u, String token, int kbps, int fps, int cq, int res, boolean adapt, boolean pick) throws IOException {
        quality(null, u, 0, token, kbps, fps, cq, res, adapt, pick);
    }

    public static void quality(Session s, Url u, long gen, String token, int kbps, int fps, int cq, int res, boolean adapt, boolean pick) throws IOException {
        String path = "/q?kbps=" + kbps + "&fps=" + fps + "&cq=" + cq + "&res=" + res
                + "&adapt=" + (adapt ? 1 : 0) + (pick ? "&pick=1" : "");
        Http.Resp r = s == null ? Http.get(u, path, token, TIMEOUT) : s.request(u, gen, path, TIMEOUT);
        if (r.code == 401) throw new AuthException("нужен код доступа", false);
        if (r.code != 204 && r.code != 200) throw new IOException("компьютер ответил " + r.code);
    }

    /** Отказ самого компьютера, а не ошибка связи: человеку — что делать. */
    public static final class Refused extends IOException {
        private static final long serialVersionUID = 1L;

        public Refused(String m) { super(m); }
    }

    /** Разрешён один перевод строки в конце ответа ПК. Остальное сверяем целиком. */
    private static String pokazWord(Http.Resp response) {
        return response.text().replaceFirst("\\r?\\n\\z", "");
    }

    /** Подтверждение запроса. Только ответивший адрес и тот же пропуск могут дать результат. */
    public static final class Shown {
        public final String answer;
        public final Url url;
        private final String watchToken;

        private Shown(String answer, Url url, String token) {
            this.answer = answer;
            this.url = url;
            watchToken = answer.endsWith("-watch") ? token : null;
        }

        public boolean watch() { return watchToken != null && !watchToken.isEmpty(); }

        public boolean ask() { return "ask".equals(answer) || "ask-watch".equals(answer); }

        /** Один GET без перебора адресов. Старый ПК и неизвестное состояние завершают ожидание. */
        public String state() throws IOException {
            if (!watch() || Thread.currentThread().isInterrupted()) return "idle";
            Http.Resp r = Http.get(url, "/pokaz-state", watchToken, 2000, null, null, 64);
            if (r.code == 401) throw new AuthException("нужен код доступа", false);
            if (r.code != 200) return "idle";
            String state = pokazWord(r);
            switch (state) {
                case "pending": case "connecting": case "pair": case "denied":
                case "started": case "failed": case "cancelled": case "idle":
                    return state;
                default:
                    return "idle";
            }
        }
    }

    /**
     * «Показать мой экран» (POST /pokaz, docs/pokaz.md): попросить компьютер показать экран
     * этого телефона. «go» — запрос принят, «ask» — ждёт «Принять» на компьютере.
     * Только суффикс -watch разрешает узнавать результат (ПК 22 с идентификатором).
     * ips — свои адреса Wi-Fi. Пришла просьба из дома — компьютер берёт адрес из соединения
     * и список не смотрит; через роутер (VPN на телефоне не пускает в домашнюю сеть
     * напрямую) — берёт отсюда, но только адрес из своей сети.
     */
    public static String pokaz(Url u, String token, int port, String name, List<String> ips) throws IOException {
        return pokaz(u, token, port, name, ips, TIMEOUT);
    }

    private static String pokaz(Url u, String token, int port, String name, List<String> ips, int timeoutMs) throws IOException {
        String body = "port=" + port + "&name=" + URLEncoder.encode(name, "UTF-8")
                + "&ip=" + URLEncoder.encode(String.join(",", ips), "UTF-8") + "&watch=1";
        Http.Resp r = Http.postRead(u, "/pokaz", token, body.getBytes(StandardCharsets.UTF_8), timeoutMs, 4096);
        if (r.code == 401) throw new AuthException("нужен код доступа", false);
        if (r.code == 404) throw new Refused("на компьютере старая программа — обнови её");
        // 403: ПК 8 — адреса телефона нет в его домашней сети; ПК 7 — просьба не из дома
        // (через роутер он не принимал). Различить нельзя — говорим про оба.
        if (r.code == 403) throw new Refused("компьютер не видит телефон в своей домашней сети — подключи телефон к домашнему Wi\u2011Fi или обнови программу на компьютере");
        if (r.code != 200) throw new Refused("компьютер ответил " + r.code);
        String answer = pokazWord(r);
        if (!"go".equals(answer) && !"ask".equals(answer)
                && !"go-watch".equals(answer) && !"ask-watch".equals(answer))
            throw new IOException("компьютер не подтвердил запрос показа экрана");
        return answer;
    }

    /**
     * По адресам по очереди (дом, потом постоянный). Не ответил или отказал — следующий:
     * с VPN домашний адрес уходит в туннель. Пропуск не годен (401) — сразу «войти заново»:
     * на другом адресе он тот же. Не дошло никуда — отказ компьютера важнее ошибки связи:
     * он говорит, что делать.
     */
    public static Shown pokazAny(List<Url> urls, String token, int port, String name, List<String> ips) throws IOException {
        IOException last = null;
        for (int i = 0; i < urls.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            Url u = urls.get(i);
            int timeout = !u.tls && i + 1 < urls.size() && urls.get(i + 1).tls ? POKAZ_LAN_TIMEOUT : TIMEOUT;
            try {
                return new Shown(pokaz(u, token, port, name, ips, timeout), u, token);
            } catch (AuthException e) {
                throw e;
            } catch (IOException e) {
                if (!(last instanceof Refused) || e instanceof Refused) last = e;
            }
        }
        throw last != null ? last : new IOException("нет адреса компьютера");
    }

    /** Текст из буфера обмена компьютера (GET /clip). Старый компьютер маршрута не знает — 404. */
    public static String clipGet(Url u, String token) throws IOException {
        Http.Resp r = Http.get(u, "/clip", token, TIMEOUT);
        if (r.code == 401) throw new AuthException("нужен код доступа", false);
        if (r.code == 404) throw new IOException("на компьютере старая программа — обнови её");
        if (r.code != 200) throw new IOException("компьютер ответил " + r.code);
        return r.text();
    }

    /** Положить текст в буфер обмена компьютера (POST /clip). */
    public static void clipSet(Url u, String token, String text) throws IOException {
        Http.Resp r = Http.post(u, "/clip", token, text.getBytes(java.nio.charset.StandardCharsets.UTF_8), TIMEOUT);
        if (r.code == 401) throw new AuthException("нужен код доступа", false);
        if (r.code == 404) throw new IOException("на компьютере старая программа — обнови её");
        if (r.code != 204 && r.code != 200) throw new IOException("компьютер не принял текст");
    }

    /** Сведения о свежей версии приложения: {"code":N,"name":"…","size":…,"url":"/app.apk"} или null. */
    public static Map<String, Object> appInfo(Url u, String token) throws IOException {
        if (u == null) return ReleaseFeed.latest();
        Http.Resp r = Http.get(u, "/app.json", null, TIMEOUT);
        if ("github".equals(r.header("X-Ryadom-Updates"))) return ReleaseFeed.latest();
        if (r.code != 200) return null;
        Map<String, Object> m = Json.obj(r.text());
        m.remove("release");
        if (Json.num(m, "code", 0) <= 0) return null;
        return m;
    }

    public static long download(Url u, String token, String path, OutputStream out, Http.Progress p)
            throws IOException {
        if (path == null || !path.startsWith("/")) path = "/app.apk";
        Http.Resp r = Http.get(u, path, token, 20000, out, p, 0);
        if (r.code != 200) throw new IOException("компьютер ответил " + r.code);
        String cl = r.header("content-length");
        return cl == null ? -1 : Long.parseLong(cl.trim());
    }
}
