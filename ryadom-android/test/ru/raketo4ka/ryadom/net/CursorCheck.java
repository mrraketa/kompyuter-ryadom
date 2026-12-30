package ru.raketo4ka.ryadom.net;

/** Детерминированный трекпад без телефона, сети и системного ввода. */
public final class CursorCheck {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    // Палец движется равномерно. На ПК каждые 4 единицы дают 3 или 5 пикселей.
    // Ответы с запаздыванием, часть собрана в пачки. Один шаг отрисовки на кадр.
    static int drag(int hz, int gain, int period, int delay, int sign) {
        Cursor c = new Cursor();
        c.onServer(1200, 500, 2560, 1080, 0);
        int reverse = 0;
        double min = 100, max = 0;
        for (int i = 1; i <= 120; i++) {
            double prev = c.x();
            if (i > delay && (i - delay) % period == 0) {
                int ack = i - delay;
                c.onServer(1200 + sign * ack * gain, 500, 2560, 1080, ack);
            }
            c.move(sign * 4, 0);
            check(c.takeMove() != null, "lost motion");
            c.step(1000.0 / hz);
            double delta = sign * (c.x() - prev);
            if (delta < 0) reverse++;
            min = Math.min(min, delta);
            max = Math.max(max, delta);
        }
        c.onServer(1200 + sign * 120 * gain, 500, 2560, 1080, 120);
        for (int i = 0; i < hz; i++) c.step(1000.0 / hz);
        check(c.x() == 1200 + sign * 120 * gain && c.pending() == 0, "wrong final position");
        System.out.printf(java.util.Locale.ROOT, "%dHz gain=%d every=%d delay=%d dir=%d min=%.2f max=%.2f reverse=%d%n",
                hz, gain, period, delay, sign, min, max, reverse);
        return reverse + (min < .5 || max > 7 ? 1 : 0);
    }

    static void local() {
        Cursor c = new Cursor();
        c.onServer(640, 360, 1280, 720, 0);
        c.move(.25, -.25);
        check(c.x() == 640.25 && c.y() == 359.75 && c.takeMove() == null, "fraction");
        c.move(3.75, -3.75);
        check("c=m&x=4&y=-4&s=1".equals(c.takeMove()), "wrong payload");
        c.onServer(647, 353, 1280, 720, 1);
        // Поправка уже пришла, но следующий сдвиг не должен добавлять её рывком.
        c.move(-1, 1);
        check(c.x() == 643 && c.y() == 357, "snap on reversal");
        check("c=m&x=-1&y=1&s=2".equals(c.takeMove()), "wrong reversal");
        c.onServer(646, 354, 1280, 720, 2);
        for (int i = 0; i < 60; i++) c.step(16);
        check(c.x() == 646 && c.y() == 354, "correction");
        c.setAbs(1278, 1);
        c.move(30, -30);
        check(c.x() == 1279 && c.y() == 0, "edge");
        c.move(-1, 1);
        check(c.x() == 1278 && c.y() == 1, "stuck at edge");
    }

    private static void visibility() throws java.io.IOException {
        InputLink link = new InputLink(null);
        Cursor c = link.cursor;
        int[] redraws = {0};
        link.setListener(() -> redraws[0]++);
        check(!c.shouldDraw(Cursor.PHONE), "no position");
        class Peer {
            void send(String s) throws java.io.IOException {
                link.onMessage(null, new Ws.Msg(true, s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            }
        }
        Peer pc = new Peer();
        pc.send("p 100 200 1280 720 0 1");
        check(c.shouldDraw(Cursor.PHONE) && !c.shouldDraw(Cursor.PC), "phone and video only");
        pc.send("p 100 200 1280 720 0 0");
        check(!c.shouldDraw(Cursor.PHONE) && c.known() && redraws[0] == 2, "hide at rest");
        c.move(6, -2);
        check(c.x() == 106 && !c.shouldDraw(Cursor.PHONE) && c.takeMove() != null, "hidden movement");
        pc.send("p 106 198 1280 720 1 0");
        check(c.pending() == 0 && !c.shouldDraw(Cursor.PHONE), "hidden ack");
        c.setAbs(150, 210);
        check(!c.shouldDraw(Cursor.PHONE), "tap must not reveal");
        pc.send("p 150 210 1280 720 1 1");
        check(c.shouldDraw(Cursor.PHONE) && !c.shouldDraw(Cursor.PC) && c.x() == 150, "restore");
        pc.send("p 150 210 1280 720 1 0");
        pc.send("p 150 210 1280 720 1");
        check(c.shouldDraw(Cursor.PHONE), "legacy peer with sequence");
        pc.send("p 150 210 1280 720 1 0");
        pc.send("p 150 210 1280 720");
        check(c.shouldDraw(Cursor.PHONE) && !c.shouldDraw(Cursor.PC), "oldest peer");
        pc.send("p 150 210 1280 720 1 0");
        c.resetSeq();
        check(!c.shouldDraw(Cursor.PHONE), "do not flash on reconnect");
        pc.send("p 150 210 1280 720 0 1");
        check(c.shouldDraw(Cursor.PHONE), "reconnect");
    }

    private static void hiddenWhileDriving() {
        Cursor c = new Cursor();
        c.phoneGesture(10);
        check(c.phoneHintMs(Cursor.PHONE, 10) == 0, "no invented position");
        c.onServer(50, 50, 1280, 720, 0, false);
        c.phoneGesture(100);
        c.move(10, 5);
        check(c.phoneHintMs(Cursor.PHONE, 101) == 3999 && c.x() == 60, "hidden trackpad");
        check(c.phoneHintMs(Cursor.BOTH, 101) > 0 && !c.shouldDrawServer(Cursor.BOTH, true), "one local pointer");
        check(c.phoneHintMs(Cursor.PC, 101) == 0, "pc only");
        c.setAbs(60, 90);
        c.phoneGesture(4099);
        c.onServer(60, 90, 1280, 720, 0, false);
        check(c.phoneHintMs(Cursor.PHONE, 4100) == 3999, "continued direct gesture");
        check(c.phoneHintMs(Cursor.PHONE, 8099) == 0, "idle after 4 seconds");
        c.phoneGesture(9000);
        c.onServer(60, 90, 1280, 720, 0, true, true);
        check(c.phoneHintMs(Cursor.PHONE, 9001) == 0 && c.shouldDraw(Cursor.PHONE) && c.isText(), "restore beam");
        c.resetSeq();
        c.onServer(60, 90, 1280, 720, 0, false);
        check(c.phoneHintMs(Cursor.PHONE, 9002) == 0, "clear at reconnect");
    }

    private static void textShape() throws java.io.IOException {
        InputLink input = new InputLink(null);
        Cursor c = input.cursor;
        int[] redraws = { 0 };
        input.setListener(() -> redraws[0]++);
        class Peer {
            void send(String suffix) throws java.io.IOException {
                input.onMessage(null, new Ws.Msg(true, ("p 123 456 1280 720 0" + suffix)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            }
        }
        Peer pc = new Peer();
        pc.send(" 1");
        check(!c.isText(), "legacy arrow");
        pc.send(" 1 i");
        check(c.isText() && redraws[0] == 2 && c.x() == 123 && c.y() == 456, "stationary I-beam");
        check(c.shouldDraw(Cursor.PHONE) && c.shouldDraw(Cursor.BOTH) && !c.shouldDraw(Cursor.PC),
                "text shape does not change mode");
        c.move(5, 4);
        pc.send(" 1");
        check(!c.isText() && c.x() == 128 && c.y() == 460, "no snap on shape change");
        pc.send(" 0 i");
        check(!c.isText() && !c.shouldDraw(Cursor.PHONE), "hidden overrides shape");
        pc.send(" 1 unknown");
        check(!c.isText(), "unknown shape");
        pc.send(" 1 i");
        c.resetSeq();
        check(!c.isText(), "shape reset on disconnect");
        pc.send(" 1 i");
        pc.send("");
        check(!c.isText() && c.shouldDraw(Cursor.PHONE), "old server");
    }
    private static void savedMode() {
        java.util.List<Pc> list = Pc.listFromJson("[{\"name\":\"A\"},{\"name\":\"B\"}]");
        check(list.size() == 2 && list.get(0).cursorMode == Cursor.PHONE, "legacy default");
        check(Pc.listFromJson("[{\"videoCursorOnly\":true}]").get(0).cursorMode == Cursor.PC, "upgrade 0.64");
        list.get(0).cursorMode = Cursor.PC;
        list.get(0).lastConnection = 12345;
        list.get(1).cursorMode = Cursor.BOTH;
        java.util.List<Pc> loaded = Pc.listFromJson(Pc.listToJson(list));
        check(loaded.get(0).cursorMode == Cursor.PC && loaded.get(1).cursorMode == Cursor.BOTH, "separate displays");
        check(loaded.get(0).lastConnection == 12345, "metadata");
        Cursor c = new Cursor();
        c.onServer(12, 24, 1280, 720, 0);
        check(!c.shouldDraw(loaded.get(0).cursorMode) && c.shouldDraw(loaded.get(1).cursorMode), "reopen");
        loaded.get(0).cursorMode = Cursor.PHONE;
        check(Pc.listFromJson(Pc.listToJson(loaded)).get(0).cursorMode == Cursor.PHONE, "back to phone");
        int[] requested = {-1};
        VideoLink v = new VideoLink(new Session(java.util.Collections.singletonList(new Url(false, "127.0.0.1", 8787)), "localtest"), new VideoLink.Sink() {
            public int cursorMode() { return requested[0]; }
            public void onFrame(Frame f) {}
            public void onTiles(Frame.Tiles t) {}
            public void onVideoOpen() {}
        });
        check(!v.path().contains("cursor="), "old viewer");
        for (int mode : new int[]{Cursor.PHONE, Cursor.PC, Cursor.BOTH, Cursor.PHONE}) {
            requested[0] = mode;
            check(v.path().contains("&cursor=" + (mode == Cursor.PHONE ? 0 : 1)), "server pointer " + mode);
            check(c.shouldDraw(mode) == (mode != Cursor.PC), "local pointer " + mode);
            check(!c.shouldDrawServer(mode, false) && c.shouldDrawServer(mode, true) == (mode != Cursor.PHONE),
                    "shared video " + mode);
        }
        c.move(30, 10);
        check(c.serverX() == 12 && c.serverY() == 24 && c.x() == 42, "prediction is not server position");
    }

    public static void main(String[] args) throws java.io.IOException {
        visibility();
        hiddenWhileDriving();
        textShape();
        savedMode();
        int bad = 0;
        for (int hz : new int[]{60, 120}) {
            bad += drag(hz, 4, 2, 2, 1);
            bad += drag(hz, 3, 6, 8, 1);
            bad += drag(hz, 5, 6, 8, -1);
        }
        local();
        check(bad == 0, "uneven cursor during steady drag");
    }
}
