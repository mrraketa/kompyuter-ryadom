package ru.raketo4ka.ryadom.net;

import java.util.Collections;
import java.util.List;

/** Не открывает сокеты. Адреса подставлены как при переходе с Wi-Fi на USB. */
public final class TrainingCheck {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static Pc saved(Pc computer) {
        return Pc.listFromJson(Pc.listToJson(Collections.singletonList(computer))).get(0);
    }

    public static void main(String[] args) throws Exception {
        String lan = "http://192.168.1.8:8787", home = "https://pc.example.test";
        String key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        Url relay = Url.parse("https://192.168.1.8:42511/#k=" + key);
        Url direct = Url.parse(lan), usb = Url.parse("http://127.0.0.1:8787");
        Pc pc = new Pc("Новое имя", lan, home, "fixture");
        pc.relay = relay.toString();
        pc.training = true;
        Pc lab = saved(pc);
        check(lab.training && lab.lan.isEmpty() && lab.home.isEmpty(), "Метка и адреса после перезапуска");
        Discovery.Found found = new Discovery.Found("192.168.1.8", pc.name, 8787, home, 1);
        found.signed.add(pc.token);
        check(!lab.mine(found) && !lab.same(lan, home) && lab.same("", "", pc.relay), "Не сливать с ПК из поиска");
        check(!lab.matchesLink(direct, Collections.singletonList(found)), "Прямая ссылка на ПК");
        check(lab.matchesLink(relay, Collections.singletonList(found)), "Повторный QR с ключом");
        check(!lab.same("", "", pc.relay.replace(key, "B" + key.substring(1))), "Чужой ключ на том же порту");
        lab.lan = lan;
        lab.home = home;
        for (String alternative : new String[] { lan, home, usb.toString(), null }) {
            List<Url> order = lab.order(alternative);
            check(order.size() == 1 && order.get(0).equals(relay), "Есть запасной маршрут");
            Session session = new Session(order, lab.token, true);
            InputLink input = new InputLink(session);
            for (int misses = 0; misses < 20; misses++) {
                Url next = session.attempt(input, misses);
                check(relay.equals(next), "Смена адреса после обрыва");
                session.connectFailed(input, next);
            }
        }
        for (String bad : new String[] { "", lan, home, usb.toString(), home + "#k=bad" }) {
            lab.relay = bad;
            check(lab.order(lan).isEmpty(), "Ошибка ключа открыла прямой доступ");
        }
        pc.training = false;
        pc.name = "Учебный ПК";
        check(saved(pc).training, "Обновление записи 0.49");
        pc.relay = "https://example.test/#k=" + key;
        check(!saved(pc).training, "Обычный VPS с похожим именем");
        pc.name = "Мой ПК";
        pc.relay = relay.toString();
        Pc normal = saved(pc);
        check(!normal.training && normal.mine(found) && normal.order(lan).get(0).equals(direct),
                "Обычная запись в той же сети");
        check(RouteLabel.text(relay, relay, true, true).equals("Учебный VPS"), "Стенд");
        check(RouteLabel.text(relay, relay, false, true).equals("VPS"), "Свой сервер");
        check(RouteLabel.text(direct, direct, true, true).equals("Напрямую"), "Метка по сокету");
        check(RouteLabel.text(usb, usb, false, true).equals("USB"), "Кабель");
        check(RouteLabel.text(relay, direct, false, true).equals("Видео VPS  ·  Ввод Напрямую"), "Разные каналы");
        check(RouteLabel.text(null, relay, true, true).contains("Видео …"), "Нет видео");
        check(RouteLabel.text(null, null, true, true).equals("Переподключение…"), "Обрыв");
        check(RouteLabel.text(null, null, true, false).equals("Подключение…"), "До входа");
        check(RouteLabel.statsLine(RouteLabel.text(direct, direct, false, true)).equals("Связь  ·  Напрямую"),
                "Прямое подключение в статистике");
        check(RouteLabel.statsLine(RouteLabel.text(relay, relay, true, true)).equals("Связь  ·  Учебный VPS"),
                "Стенд в статистике");
        System.out.println("OK — маршруты, 80 повторных попыток, миграция и метки");
    }
}
