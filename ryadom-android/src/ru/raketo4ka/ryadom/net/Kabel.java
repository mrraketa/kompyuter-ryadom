package ru.raketo4ka.ryadom.net;

import java.io.IOException;
import java.util.List;

/**
 * На 127.0.0.1:порт по кабелю — правда наш компьютер? (КА-1, КС-5, docs/poisk.md.)
 * Метку m компьютер прислал в broadcast «кабель есть», знает её только наше
 * приложение. Спрашиваем /kabel со своим случайным числом c — без пропуска и Cookie —
 * и ждём среди ответов HMAC(m, "ryadom-kabel\n" + c). Посчитать его может только
 * компьютер: чужое приложение, занявшее порт на телефоне, метки не знает, а
 * переслать вопрос компьютеру по Wi-Fi не выйдет — /kabel отвечает только с его петли.
 */
public final class Kabel {
    private Kabel() { }

    public static boolean check(Url u, String mark, int timeoutMs) {
        if (mark == null || mark.length() != 32 || !Net.loop(u)) return false;
        String c = Discovery.hex(16);
        Net.bare.set(Boolean.TRUE);
        try {
            Http.Resp r = Http.get(u, "/kabel?c=" + c, null, timeoutMs);
            if (r.code != 200) return false;
            Object v = Json.obj(r.text()).get("s");
            if (!(v instanceof List)) return false;
            String want = Discovery.hmac(mark, "ryadom-kabel\n" + c);
            for (Object o : (List<?>) v) if (o instanceof String && Discovery.same((String) o, want)) return true;
            return false;
        } catch (IOException | RuntimeException e) {
            return false;
        } finally {
            Net.bare.remove();
        }
    }
}
