package ru.raketo4ka.ryadom.net;

/** Временные оценки одной сессии. Не сохраняем их на диск и не переносим между ПК. */
public final class StreamPolicy {
    private StreamPolicy() { }

    public static final class AudioHistory {
        private Url path;
        private long generation, saved;
        private int ms, mode;
        public synchronized void remember(Url route, long gen, int profile, long now, int target) {
            path = route;
            generation = gen;
            mode = profile;
            saved = now;
            ms = target;
        }
        public synchronized int initial(Url route, long gen, int profile, long now, int start) {
            return path != null && path.equals(route) && generation == gen && mode == profile
                    && now >= saved && now - saved < 60_000 ? Math.max(start, ms) : start;
        }
    }

    public static int calmMs(int mode, int target, long quiet, int normal) {
        return mode == 0 && target > 90 && quiet >= 15_000 ? 5000 : normal;
    }

    /** Ускоряем движение только при свежих подтверждениях на быстром домашнем экране. */
    static final class Motion {
        private volatile long sentNs, fastUntil;
        private volatile int seq;
        private int last, good;
        synchronized void reset() { seq = last = good = 0; sentNs = fastUntil = 0; }
        synchronized void sent(int id, long now) {
            if (now - sentNs > 100_000_000L) { fastUntil = 0; good = 0; }
            sentNs = now;
            seq = id;
        }
        synchronized void ack(int id, long now) {
            if (id <= 0 || id == last) return;
            last = id;
            long elapsed = now - sentNs;
            if (id == seq && elapsed >= 0 && elapsed <= 9_000_000L) {
                if (++good >= 3) fastUntil = now + 25_000_000L;
            } else {
                good = 0;
                fastUntil = 0;
            }
        }
        long interval(long now, boolean allowed) {
            return allowed && fastUntil != 0 && now < fastUntil ? 8_000_000L : 12_000_000L;
        }
    }
}
