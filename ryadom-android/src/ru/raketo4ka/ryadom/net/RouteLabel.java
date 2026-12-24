package ru.raketo4ka.ryadom.net;

/** Метка текущего просмотра. Никаких догадок по типу сети или первому адресу из QR. */
public final class RouteLabel {
    private RouteLabel() { }

    public static String statsLine(String route) {
        return "Связь  ·  " + route;
    }

    private static String via(Url u, boolean training) {
        if (u == null) return "…";
        if (Net.loop(u)) return "USB";
        if (!u.key.isEmpty()) return training ? "Учебный VPS" : "VPS";
        return "Напрямую";
    }

    public static String text(Url video, Url input, boolean training, boolean everUp) {
        if (video == null && input == null)
            return everUp ? "Переподключение…" : "Подключение…";
        String v = via(video, training), i = via(input, training);
        if (v.equals(i)) return v;
        return "Видео " + v + "  ·  Ввод " + i;
    }
}
