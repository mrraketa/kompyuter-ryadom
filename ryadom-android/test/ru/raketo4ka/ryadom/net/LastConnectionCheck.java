package ru.raketo4ka.ryadom.net;

import java.util.Collections;

/** Старое время попытки не выдаётся за успешное подключение. */
public final class LastConnectionCheck {
    public static void main(String[] args) {
        String reported = "http://192.168.1.3:8787/";
        Url live = new Url(false, "10.0.2.2", 8796);
        if (!Pc.confirmedLan(live, reported).equals("http://10.0.2.2:8796"))
            throw new AssertionError("lost working adapter");
        if (!Pc.confirmedLan(live, "").isEmpty()) throw new AssertionError("legacy signature");
        for (Url via : new Url[] {new Url(true, "10.0.2.2", 7443), new Url(true, "demo.test", 443),
                new Url(false, "127.0.0.1", 8796), new Url(false, "192.0.2.1", 8787)})
            if (!Pc.confirmedLan(via, reported).equals(reported)) throw new AssertionError("wrong LAN");
        Pc old = Pc.listFromJson("[{\"name\":\"Demo\",\"lan\":\"http://192.0.2.2:8787/\",\"last\":100}]").get(0);
        if (old.lastConnection != 0 || old.last != 100) throw new AssertionError("legacy");
        old.lastConnection = 1700010000123L;
        old.last = old.lastConnection + 5000;
        Pc restored = Pc.listFromJson(Pc.listToJson(Collections.singletonList(old))).get(0);
        if (restored.lastConnection != old.lastConnection || restored.lastConnection == restored.last)
            throw new AssertionError("failed attempt changed last success");
        String before = Link.plain(Net.relayTimeout(false).getMessage());
        String after = Link.plain(Net.relayTimeout(true).getMessage());
        if (!before.contains("Порт VPS") || !after.contains("ПК ответил") || before.equals(after))
            throw new AssertionError("two distinct relay phases");
        System.out.println("OK legacy, last success, two connection phases");
    }
}
