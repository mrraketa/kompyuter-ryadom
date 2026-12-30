package ru.raketo4ka.ryadom;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import ru.raketo4ka.ryadom.net.Handoff;
import ru.raketo4ka.ryadom.net.Net;

/**
 * Привязка к Wi-Fi для домашней сети (Т-2). Дома пропал интернет у провайдера —
 * Android делает сетью по умолчанию мобильную, и всё, что телефон шлёт на 192.168.x,
 * уходит туда: ПК в метре не находится, пока не выключишь мобильные данные. Поэтому
 * поиск и локальные соединения (включая учебный QR) идут через Wi-Fi своей
 * подсети. Внешние адреса идут сетью по умолчанию. Wi-Fi и так по умолчанию — ничего
 * не трогаем.
 *
 * Сети Wi-Fi узнаём подпиской (а не перебором getAllNetworks: тот устарел): на
 * каждую — её адреса с длиной префикса. Подписка одна на процесс, на всю жизнь.
 */
final class WifiNet extends ConnectivityManager.NetworkCallback implements Net.Lan {
    private static WifiNet one;

    /** Отдельно от поиска LAN. Смотрим сеть приложения, ничего к ней не привязываем. */
    static boolean changed(Context ctx, Handoff history) {
        try {
            ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
            if (cm == null) return false;
            Network n = cm.getActiveNetwork();
            NetworkCapabilities c = n == null ? null : cm.getNetworkCapabilities(n);
            long now = android.os.SystemClock.elapsedRealtime();
            // У активной сети могут временно отсутствовать сведения о транспорте.
            // Только отсутствие самой сети отмечаем как потерю связи.
            if (c == null) return n == null && history.sample(0, 0, now);
            int kind = 0;
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) kind |= Handoff.WIFI;
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) kind |= Handoff.MOBILE;
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) kind |= Handoff.VPN;
            return history.sample(n.getNetworkHandle(), kind, now);
        } catch (RuntimeException ignored) { return false; }
    }

    private final ConnectivityManager cm;
    private final Map<Network, LinkProperties> nets = new ConcurrentHashMap<>();

    private WifiNet(ConnectivityManager cm) { this.cm = cm; }

    static synchronized void start(Context c) {
        if (one != null) return;
        try {
            ConnectivityManager cm = c.getApplicationContext().getSystemService(ConnectivityManager.class);
            if (cm == null) return;
            WifiNet w = new WifiNet(cm);
            // Без «интернет» в запросе: нам нужна как раз Wi-Fi, у которой его нет.
            NetworkRequest r = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            cm.registerNetworkCallback(r, w);
            one = w;
            Net.lan = w;
        } catch (RuntimeException ignored) {
            // Нет права или подписок слишком много — работаем как раньше, без привязки.
        }
    }

    private static final java.util.concurrent.atomic.AtomicLong epoch = new java.util.concurrent.atomic.AtomicLong();
    static long epoch() { return epoch.get(); }
    @Override public void onLinkPropertiesChanged(Network n, LinkProperties lp) {
        LinkProperties old = nets.put(n, lp);
        if (old == null || !old.getLinkAddresses().equals(lp.getLinkAddresses())) epoch.incrementAndGet();
    }

    @Override public void onLost(Network n) { nets.remove(n); epoch.incrementAndGet(); }

    @Override public Object wifi(InetAddress a) {
        if (nets.isEmpty()) return null;
        Network def;
        try { def = cm.getActiveNetwork(); } catch (RuntimeException e) { def = null; }
        if (def != null && nets.containsKey(def)) return null;
        for (Map.Entry<Network, LinkProperties> e : nets.entrySet()) {
            if (a == null) return e.getKey();
            for (LinkAddress la : e.getValue().getLinkAddresses()) {
                if (Net.inSubnet(a, la.getAddress(), la.getPrefixLength())) return e.getKey();
            }
        }
        return null;
    }

    @Override public void bind(Object n, Socket s) throws IOException { ((Network) n).bindSocket(s); }

    /**
     * Свои адреса IPv4 в сетях Wi-Fi — для «Показать мой экран» через роутер (docs/pokaz.md):
     * по ним компьютер подключается к телефону. VPN не мешает: это адреса самой Wi-Fi, а не
     * туннеля. Подписки нет — по именам устройств (Wi-Fi у Android — wlan*). Не больше шести.
     */
    static List<String> ownV4() {
        List<String> r = new ArrayList<>();
        WifiNet w = one;
        if (w != null)
            for (LinkProperties lp : w.nets.values())
                for (LinkAddress la : lp.getLinkAddresses()) {
                    InetAddress a = la.getAddress();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress() && !r.contains(a.getHostAddress()) && r.size() < 6)
                        r.add(a.getHostAddress());
                }
        if (r.isEmpty()) {
            try {
                for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    if (!ni.isUp() || !ni.getName().startsWith("wlan")) continue;
                    for (InetAddress a : Collections.list(ni.getInetAddresses()))
                        if (a instanceof Inet4Address && !r.contains(a.getHostAddress()) && r.size() < 6)
                            r.add(a.getHostAddress());
                }
            } catch (Exception ignored) { }
        }
        return r;
    }

    // Адрес из сохранённой записи может встретиться и в другой сети. Это
    // лишь условие начала поиска. Личность ПК отдельно подтверждает подпись.
    static boolean onSubnet(InetAddress peer) {
        WifiNet w = one;
        if (w != null)
            for (LinkProperties lp : w.nets.values())
                for (LinkAddress la : lp.getLinkAddresses())
                    if (!peer.equals(la.getAddress()) && Net.inSubnet(peer, la.getAddress(), la.getPrefixLength()))
                        return true;
        if (w != null && !w.nets.isEmpty()) return false;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || !ni.getName().startsWith("wlan")) continue;
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses())
                    if (!peer.equals(ia.getAddress()) && Net.inSubnet(peer, ia.getAddress(), ia.getNetworkPrefixLength()))
                        return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    @Override public void bind(Object n, DatagramSocket s) throws IOException { ((Network) n).bindSocket(s); }
}
