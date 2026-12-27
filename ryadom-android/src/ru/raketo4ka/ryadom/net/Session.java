package ru.raketo4ka.ryadom.net;

import java.util.ArrayList;
import java.util.List;

/**
 * Сеанс с одним компьютером: адрес(а), пропуск и три канала — картинка, ввод,
 * звук. Каналы живут сами по себе, каждый со своим переподключением; сеанс
 * только держит общий таймер живости и говорит наружу «связь есть / потеряна».
 * Если адресов два (в сети и постоянный) и первый не отвечает, переходим на второй.
 */
public final class Session {
    public interface Listener {
        /** Связь появилась или пропала (ввод и картинка вместе). */
        void onLinkState(boolean up);

        /** Компьютер не принял пропуск — нужен код доступа. */
        void onAuthFailed();
    }

    private final List<Url> urls = new ArrayList<>();
    private int cur;
    volatile long generation;
    private final String token;
    public final StreamPolicy.AudioHistory audioHistory = new StreamPolicy.AudioHistory();
    private volatile Listener listener;
    private final List<Link> links = new ArrayList<>();
    private Thread timer;
    private volatile boolean stopped;
    private volatile boolean lastUp;
    private volatile int fails;
    /** Подряд неудачных открытий после отказа кабеля (П-10). */
    private volatile int refusedMiss;
    // Кабель (петля) ответил 401 — в этом сеансе на него больше не возвращаемся (П-10).
    private volatile boolean cableRefused;

    private final boolean requireVideo;

    public Session(List<Url> urls, String token) { this(urls, token, false); }

    public Session(List<Url> urls, String token, boolean requireVideo) {
        this.requireVideo = requireVideo;
        if (urls.isEmpty()) throw new IllegalArgumentException("нет адреса");
        this.urls.addAll(urls);
        this.token = token;
    }

    public void setListener(Listener l) { listener = l; }

    public synchronized Url url() { return urls.get(cur % urls.size()); }

    public String token() { return token; }

    // Короткий срок на первые две попытки по локальному адресу,
    // когда есть куда переключиться. Удалённому TLS оставляем полное время.
    synchronized int openTimeout(Url at, int misses) {
        return urls.size() > 1 && !at.tls && misses < 2 ? 1800 : 6000;
    }

    /** Каналы остаются теми же, включая отпускаемые клавиши, микрофон и декодер.
     * Пустой список означает ожидание подписанного ответа домашнего ПК. */
    private boolean waitingLan;
    public long networkGeneration() { return generation; }
    public synchronized boolean waitingLan() { return waitingLan; }

    private final List<Net.Dial> requests = new ArrayList<>();

    Http.Resp request(Url via, long expected, String path, int timeout) throws java.io.IOException {
        Net.Dial dial = new Net.Dial();
        synchronized (this) {
            if (stopped || waitingLan || generation != expected || !via.equals(url()))
                throw new java.io.IOException("маршрут изменён");
            requests.add(dial);
        }
        try { return Http.get(via, path, token, timeout, null, null, 4 << 20, dial); }
        finally { synchronized (this) { requests.remove(dial); } }
    }

    public void changeNetwork(List<Url> routes) {
        List<Net.Dial> old = new ArrayList<>();
        synchronized (this) {
            if (stopped) return;
            waitingLan = routes.isEmpty();
            if (!waitingLan) {
                urls.clear();
                urls.addAll(routes);
                cur = 0;
            }
            fails = refusedMiss = 0;
            generation++;
            old.addAll(requests);
            requests.clear();
            for (Link l : links) {
                Net.Dial d = l.networkChanged();
                if (d != null) old.add(d);
            }
            if (lastUp) {
                lastUp = false;
                if (listener != null) listener.onLinkState(false);
            }
        }
        // Вне монитора сеанса: закрытие разбудит поток чтения.
        for (Net.Dial d : old) d.cancel();
    }

    public synchronized void add(Link l) {
        links.add(l);
        if (timer != null) l.start();
    }

    public synchronized void remove(Link l) {
        links.remove(l);
        l.stop();
        linkChanged(l);
    }

    public synchronized void start() {
        stopped = false;
        for (Link l : links) l.start();
        if (timer == null) {
            timer = new Thread(this::tick, "ryadom-keepalive");
            timer.setDaemon(true);
            timer.start();
        }
    }

    public void stop() {
        stopped = true;
        List<Link> copy;
        List<Net.Dial> old;
        synchronized (this) {
            lastUp = false;
            copy = new ArrayList<>(links);
            old = new ArrayList<>(requests);
            requests.clear();
        }
        for (Net.Dial d : old) d.cancel();
        for (Link l : copy) l.stop();
        Thread t = timer;
        if (t != null) t.interrupt();
    }

    private void tick() {
        while (!stopped) {
            long now = Net.now();
            List<Link> copy;
            synchronized (this) { copy = new ArrayList<>(links); }
            for (Link l : copy) l.keepAlive(now);
            try { Thread.sleep(500); } catch (InterruptedException e) { return; }
        }
    }

    // Подсчёт и оповещение должны идти подряд, иначе опоздавший канал
    // затирает уже установленное «связь есть» своим старым результатом.
    synchronized void linkChanged(Link changed) {
        if (stopped) return;
        if (changed.isUp()) { fails = 0; refusedMiss = 0; }
        // Поверхность Android иногда появляется позже канала ввода.
        boolean up = true, videoPresent = false;
        for (Link l : links) {
            if (l instanceof VideoLink) videoPresent = true;
            // Звук и микрофон могут быть отключены.
            if (l instanceof AudioLink || l instanceof MicLink) continue;
            if (!l.isUp()) up = false;
        }
        if (requireVideo && !videoPresent) up = false;
        if (up != lastUp) {
            lastUp = up;
            if (up) Zhurnal.often("связь есть " + url(), "связь есть: " + url());
            else Zhurnal.often("связь потеряна " + url() + " " + Link.oftenKey(why()), "связь потеряна: " + why() + " (" + url() + ")");
            Listener li = listener;
            if (li != null) li.onLinkState(up);
        }
    }

    /**
     * Почему связи нет: последняя ошибка первого лежащего канала картинки или ввода
     * (звук и микрофон не в счёт, как и в linkChanged). Пусто — не знаем.
     */
    public String why() {
        String any = "";
        synchronized (this) {
            for (Link l : links) {
                if (l instanceof AudioLink || l instanceof MicLink) continue;
                String e = l.lastError;
                if (!l.isUp() && e != null && !e.isEmpty()) return e;
                if (any.isEmpty() && e != null) any = e;
            }
        }
        return any;
    }

    // Из-за отказа одного канала не переносим весь сеанс с работающего адреса.
    // Если он по-прежнему не открывается, только этот канал раз в три попытки
    // пробует запасной путь. Его 401 не отменяет доступ на основном адресе.
    private Url liveRoute(Url except) {
        for (Link link : links) {
            if (link instanceof AudioLink || link instanceof MicLink) continue;
            Url addr = link.liveAddress();
            if (addr != null && !addr.equals(except)) return addr;
        }
        return null;
    }

    synchronized Url attempt(Link link, int misses) {
        if (waitingLan) return null;
        if (urls.size() > 1 && misses >= 3 && misses % 3 == 0
                && !(link instanceof AudioLink || link instanceof MicLink) && liveRoute(null) != null) {
            int offset = 1 + (misses / 3 - 1) % (urls.size() - 1);
            Url alt = urls.get((cur + offset) % urls.size());
            if (!cableRefused || !Net.loop(alt)) return alt;
        }
        return url();
    }

    private boolean preferLive(Url except) {
        Url addr = liveRoute(except);
        if (addr == null) return false;
        cur = urls.indexOf(addr);
        fails = refusedMiss = 0;
        return true;
    }

    /** Не удалось даже открыть канал. Два раза подряд — пробуем другой адрес, если он есть. */
    void connectFailed(Link l, Url attempted) {
        boolean ask = false;
        Url from = null, to = null;
        synchronized (this) {
            // Ввод, видео и звук открываются одновременно. Промахи старого
            // адреса не должны перебросить сеанс обратно с нового.
            if (stopped || waitingLan || urls.size() < 2 || l.isStopped() || attempted != url() || preferLive(null)) return;
            if (++fails >= 2) {
                fails = 0;
                from = url();
                cur = (cur + 1) % urls.size();
                if (cableRefused && Net.loop(url())) cur = (cur + 1) % urls.size();
                to = url();
            }
            // Кабель отказал (П-10), а прочие адреса не открываются (Wi-Fi нет, кабель —
            // единственный путь): не висеть на «Подключаюсь…», а попросить код, как
            // было до П-10. Счёт сбрасывает любой поднявшийся канал.
            if (cableRefused && ++refusedMiss >= 4) { refusedMiss = 0; ask = true; }
        }
        if (from != null && !from.equals(to))
            Zhurnal.often("другой адрес " + from + " " + to, "сеанс: " + from + " не открывается — перехожу на " + to);
        if (ask) {
            Zhurnal.w("КАБЕЛЬ: отказал, а другие адреса не открываются — прошу код");
            authFailed(l);
        }
    }

    /**
     * Канал получил 401 на адресе at: пробовать ли дальше, а не просить код (П-10).
     * ПК считает кабель (петлю) не домом, и с аутентификатором кабельный вход бывает
     * отвергнут, хотя по Wi-Fi тот же пропуск дома годен, — тогда переходим на
     * следующий адрес; рабочий пропуск не стираем. Сеанс уже ушёл с at (другой канал
     * перешёл раньше) — тоже повторить, уже на новом адресе. Отказ не на кабеле или
     * некуда идти — пропуск правда не годен.
     */
    synchronized boolean retryAuth(Url at) {
        if (stopped || at == null) return false;
        if (!url().equals(at) || preferLive(at)) return true;
        if (!Net.loop(at) || cableRefused || urls.size() < 2) return false;
        cableRefused = true;
        fails = 0;
        cur = (cur + 1) % urls.size();
        Zhurnal.w("КАБЕЛЬ: отказ (401) на " + at + " — перехожу на " + url() + ", пропуск не стёрт");
        return true;
    }

    /** Кабель в этом сеансе отказал (401) — просмотр не переводит на него снова. */
    public boolean cableRefused() { return cableRefused; }

    void authFailed(Link l) {
        Listener li = listener;
        if (li != null && !stopped) {
            Zhurnal.often("нужен код", "сеанс: компьютер не принял пропуск — прошу код доступа");
            li.onAuthFailed();
        }
    }

    public boolean isUp() { return lastUp; }
}
