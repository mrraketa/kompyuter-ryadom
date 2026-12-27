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

    public static void main(String[] args) {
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
