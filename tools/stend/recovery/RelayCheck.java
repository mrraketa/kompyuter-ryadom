package ru.raketo4ka.ryadom.net;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.Collections;

// Сетевой код Android без эмуляции экрана. Отмечаем первый пакет плиток при каждом открытии.
public final class RelayCheck extends Link implements Session.Listener {
    private boolean waiting;
    public void onLinkState(boolean up) { }
    public void onAuthFailed() { System.out.println("REVOKED"); }
    private RelayCheck(Session session) { super(session, "relay-test"); }
    protected String path() { return "/wsv"; }
    protected void onOpen(Ws w) { waiting = true; }
    protected void onMessage(Ws w, Ws.Msg m) throws IOException {
        if (m.text || m.data.length < 3 || (m.data[0] & 255) != 0xa1) return;
        w.sendText("a");
        if (waiting) { waiting = false; System.out.println("FRAME"); }
    }

    public static void main(String[] args) throws Exception {
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        Url u = Url.parse(input.readLine());
        if (!u.tls || !"127.0.0.1".equals(u.host) || u.port != 18382 || u.key.length() != 43)
            throw new AssertionError("Адрес вне стенда");
        try {
            Api.auth(new Url(true, u.host, u.port, input.readLine()));
            throw new AssertionError("Принят чужой ключ");
        } catch (IOException e) { if (!KeyMismatchException.in(e)) throw e; }
        Api.AuthInfo auth = Api.auth(u);
        if (auth.home || !auth.totp()) throw new AssertionError("Ожидался вход извне");
        String token = Api.login(u, input.readLine(), "Android-test", null);
        if (!("https://127.0.0.1:18382/#k=" + u.key).equals(Api.stat(u, token).get("relay")))
            throw new AssertionError("Адрес изменился");

        Session session = new Session(Collections.singletonList(u), token);
        RelayCheck view = new RelayCheck(session);
        session.setListener(view);
        session.add(view);
        session.start();
        try {
            while ("handoff".equals(input.readLine())) {
                session.changeNetwork(Handoff.routes(Collections.singletonList(u)));
            }
        } finally { session.stop(); }
    }
}
