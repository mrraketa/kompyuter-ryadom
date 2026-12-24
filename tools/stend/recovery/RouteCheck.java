package ru.raketo4ka.ryadom.net;

import java.util.Arrays;

// Два обязательных канала с пустой нагрузкой. Только петля, без ввода.
public final class RouteCheck extends Link implements Session.Listener {
    private final String route;
    private volatile boolean revoked;
    RouteCheck(Session s) { this(s, "/wsv"); }
    RouteCheck(Session s, String route) { super(s, "test"); this.route = route; }
    protected String path() { return route; }
    protected void onMessage(Ws w, Ws.Msg m) { }
    public void onLinkState(boolean up) { }
    public void onAuthFailed() { revoked = true; }

    private static void live(Url a, Url b) throws InterruptedException {
        Session s = new Session(Arrays.asList(a,b), "");
        RouteCheck video = new RouteCheck(s);
        s.setListener(video);
        s.add(video);
        s.start();
        try {
            long end = Net.now() + 3000;
            while (!s.isUp() && Net.now() < end) Thread.sleep(10);
            if (!s.isUp() || video.liveAddress() != a) throw new AssertionError("Android: /wsv не поднялся на A");
            RouteCheck second = new RouteCheck(s, "/ws");
            if (!RouteLabel.text(video.liveAddress(), second.liveAddress(), false, false).contains("Ввод …"))
                throw new AssertionError("Индикатор показал ещё не открытый ввод");
            s.add(second);
            // После добавления канала общая готовность ещё может относиться к одному видео.
            end = Net.now() + 12000;
            while (true) {
                if (video.revoked) throw new AssertionError("Android: сброшен вход");
                if (video.opens != 1 || video.liveAddress() != a || s.url() != a)
                    throw new AssertionError("Android: оборвался /wsv или сменился общий адрес A");
                if (second.liveAddress() == a && s.isUp()) {
                    if (!"USB".equals(RouteLabel.text(video.liveAddress(), second.liveAddress(), false, true)))
                        throw new AssertionError("Не показано восстановление обоих каналов на петле");
                    return;
                }
                if (Net.now() >= end) throw new AssertionError("Android: /ws не вернулся на A");
                Thread.sleep(20);
            }
        } finally {
            s.stop();
            if (video.liveAddress() != null) throw new AssertionError("У остановленного канала остался маршрут");
        }
    }

    private static void detection() throws Exception {
        int wifi = Handoff.WIFI, mobile = Handoff.MOBILE, vpn = Handoff.VPN;
        Handoff h = new Handoff();
        long t = 0;
        for (int[] p : new int[][] {
                {1,wifi,0}, {1,wifi,0}, {2,mobile,0}, {1,wifi,0}, // дребезг
                {2,mobile,0}, {2,mobile,1}, {2,mobile,0}, {3,wifi,0}, {3,wifi,1},
                {7,wifi|vpn,0}, {7,wifi|vpn,1}, {7,mobile|vpn,0}, {7,mobile|vpn,1},
                {0,0,0}, {0,0,0}, {7,wifi|vpn,0}, {7,wifi|vpn,1}, {7,wifi|vpn,0},
                {7,wifi,0}, {7,wifi,1}, {0,0,0}, {7,wifi,0}, {7,wifi,1},
                {8,wifi,0}, {8,wifi,1}}) {
            if (h.sample(p[0], p[1], t) != (p[2] == 1)) throw new AssertionError("Сеть, t=" + t);
            t += 1000;
        }
        Url lan = Url.parse("http://192.168.1.22:8787");
        Url home = Url.parse("https://pc.example.test");
        Url pinned = Url.parse("https://vps.example.test#k=" + "A".repeat(43));
        if (!Handoff.routes(Arrays.asList(lan,pinned,home)).equals(Arrays.asList(pinned,home))
                || !Handoff.routes(Arrays.asList(pinned)).equals(Arrays.asList(pinned))
                || !Handoff.routes(Arrays.asList(lan)).isEmpty())
            throw new AssertionError("Смена сети изменила ключ VPS или вернула старый LAN");
    }

    private static void opening(Url silent, Url ok, Url denied) throws Exception {
        Session s = new Session(Arrays.asList(silent), "");
        RouteCheck ch = new RouteCheck(s);
        s.setListener(ch);
        s.add(ch);
        s.start();
        try {
            Thread.sleep(400); // сервер принимает запрос, но не отвечает на Upgrade
            s.changeNetwork(Arrays.asList(ok));
            long end = Net.now() + 1600;
            while (!s.isUp() && Net.now() < end) Thread.sleep(10);
            if (!s.isUp() || ch.liveAddress() != ok || ch.revoked)
                throw new AssertionError("Не отменён зависший Upgrade");
            s.changeNetwork(java.util.Collections.emptyList());
            Thread.sleep(150);
            if (s.isUp() || ch.liveAddress() != null || !s.waitingLan())
                throw new AssertionError("Без доверенного адреса нельзя использовать старые каналы");
            s.changeNetwork(Arrays.asList(denied));
            end = Net.now() + 1600;
            while (!ch.revoked && Net.now() < end) Thread.sleep(10);
            if (!ch.revoked) throw new AssertionError("Пропущен настоящий 401");
        } finally { s.stop(); }
    }

    // Сервер отдаёт ровно один пакет на открытие и замолкает без FIN.
    // Новые кадр и звук возможны лишь на новых сокетах.
    private static void handoff(Url a, Url b) throws Exception {
        Session s = new Session(Arrays.asList(a), "fixture", true);
        RouteCheck events = new RouteCheck(s);
        s.setListener(events);
        InputLink input = new InputLink(s);
        VideoLink video = new VideoLink(s, new VideoLink.Sink() {
            public void onFrame(Frame f) {}
            public void onTiles(Frame.Tiles t) {}
            public void onVideoOpen() {}
        });
        AudioLink audio = new AudioLink(s, new AudioLink.Sink() {
            public void onConfig(int rate, int channels) {}
            public void onOpus(long ts, byte[] buf, int off, int len) {}
            public void onOff() {}
        });
        s.add(input);
        s.add(video);
        s.add(audio);
        s.start();
        try {
            int round = 0;
            for (Url next : Arrays.asList(a,b,a,b,a)) {
                long start = Net.now();
                if (round > 0) {
                    s.changeNetwork(Arrays.asList(next));
                }
                round++;
                while (input.liveAddress() != next || audio.liveAddress() != next
                        || video.liveAddress() != next || !s.isUp() || video.keys < round
                        || video.acks < round || audio.packets < round) {
                    if (events.revoked || Net.now()-start > 2000)
                        throw new AssertionError("Смена сети " + (round-1) + ": нет новых кадров, звука или ввода");
                    Thread.sleep(10);
                }
                if (input.opens != round || video.opens != round || audio.opens != round)
                    throw new AssertionError("Лишние переподключения");
                System.out.println("Пакеты трёх каналов, этап " + round + ": " + (Net.now()-start) + " мс");
            }
        } finally { s.stop(); }
    }

    private static void savedAndTiming() throws Exception {
        String token = Discovery.hex(16), n = Discovery.hex(16);
        Url u = Url.parse("192.168.1.22:8787");
        String sig = Discovery.hmac(token, "ryadom-poisk\n"+n+"\n"+u.host+":"+u.port);
        String body = "{\"mode\":\"pin\",\"home\":true,\"port\":8787,\"sig\":{\""
                + Discovery.tokId(token) + "\":\"" + sig + "\"}}";
        if (!u.toString().equals("http://192.168.1.22:8787")
                || !Url.parse("https://192.168.1.22:8787").tls
                || Discovery.confirmed(u,token,n,body)==null
                || Discovery.confirmed(u,token,n,"{\"port\":8787}")!=null
                || Discovery.confirmed(u,token,Discovery.hex(16),body)!=null
                || Discovery.confirmed(u,Discovery.hex(16),n,body)!=null
                || Discovery.query(n,java.util.Collections.singletonList(token)).contains(token))
            throw new AssertionError("ошибка проверки сохранённого ПК");
        for (String wrong : new String[]{"192.168.1.22:8788","192.168.1.23:8787",
                "https://192.168.1.22:8787","127.0.0.1:8787","pc.example:8787","192.168.1.022:8787"})
            if (Discovery.confirmed(Url.parse(wrong),token,n,body)!=null)
                throw new AssertionError("принят другой адрес");
        VideoLink.FrameTiming t=new VideoLink.FrameTiming();
        if(!t.ack(0,1,2).equals("a"))throw new AssertionError();
        t.enable(true);
        if(!t.ack(0,5,10).equals("a:1") || !t.ack(2,22,25).equals("a") || t.read(25,false)!=-1
                || !t.ack(1,54,56).equals("a") || t.read(56,true)!=44 || t.read(56,true)!=-1
                || t.read(56,false)!=44 || !t.ack(0,1511,1512).equals("a:2")
                || t.read(6001,false)!=-1 || !t.ack(2,6002,6002).equals("a:3") || t.read(6003,false)!=-1)
            throw new AssertionError("замер нового кадра Android");
        t.enable(false);
        if(!t.ack(3,6010,6011).equals("a") || t.read(6011,false)!=-1) throw new AssertionError();
        System.out.println("Android: адрес, свежая подпись и время кадра OK");
    }

    public static void main(String[] args) throws Exception {
        savedAndTiming();
        String[] link = Pc.parseLink("ryadom://open?u=http%3A%2F%2F127.0.0.1%3A8796");
        if (link == null || !"http://127.0.0.1:8796".equals(link[0]) || !link[1].isEmpty() || !link[2].isEmpty())
            throw new AssertionError("Не разобран адрес из браузера без кода и пропуска");
        Pc pc = new Pc("test",link[0],"https://main.example.org","fixture");
        Discovery.Found f = new Discovery.Found("127.0.0.1","test",8796,"",1);
        if (!pc.matchesLink(Url.parse(pc.home),Arrays.asList(f))
                || pc.matchesLink(Url.parse("https://alias.example.org"),Arrays.asList(f))
                || pc.matchesLink(Url.parse(pc.lan),Arrays.asList(f)))
            throw new AssertionError("Неверный выбор сохранённой записи");
        f.signed.add(pc.token);
        if (!pc.matchesLink(Url.parse(pc.lan),Arrays.asList(f)))
            throw new AssertionError("Не узнали подписанный адрес в сети");
        pc.relay = "https://relay.example.org#k=" + "A".repeat(43);
        if (!pc.matchesLink(Url.parse(pc.relay),Arrays.asList(f))
                || pc.matchesLink(Url.parse("https://relay.example.org#k="+"B".repeat(42)+"A"),Arrays.asList(f))
                || pc.matchesLink(Url.parse("https://relay.example.org"),Arrays.asList(f)))
            throw new AssertionError("Адрес VPS надо сравнивать вместе с ключом ПК");
        Url a = Url.parse("http://127.0.0.1:" + args[0]);
        Url b = Url.parse("http://127.0.0.1:" + args[1]);
        if (args.length > 2 && "live".equals(args[2])) { live(a,b); return; }
        if (args.length > 2 && "handoff".equals(args[2])) {
            detection();
            handoff(a,b);
            opening(Url.parse("http://127.0.0.1:"+args[3]),a,Url.parse("http://127.0.0.1:"+args[4]));
            return;
        }
        // Ввод открылся до появления поверхности Android. Готовность ждёт видео.
        Session view = new Session(Arrays.asList(b), "", true);
        RouteCheck first = new RouteCheck(view);
        view.add(first);
        view.start();
        try {
            long end = Net.now()+1800;
            while (!first.isUp() && Net.now()<end) Thread.sleep(10);
            if (!first.isUp() || view.isUp()) throw new AssertionError("Нет поверхности");
            view.add(new VideoLink(view, new VideoLink.Sink() {
                public void onFrame(Frame f) {}
                public void onTiles(Frame.Tiles t) {}
                public void onVideoOpen() {}
            }));
            while (!view.isUp() && Net.now()<end) Thread.sleep(10);
            if (!view.isUp()) throw new AssertionError("Не учтён видеоканал");
        } finally { view.stop(); }
        Session s = new Session(Arrays.asList(a,b), "");
        for (int i=0; i<4; i++) s.add(new RouteCheck(s));
        long start = Net.now();
        s.start();
        try {
            while (!s.isUp() && Net.now()-start < 9600) Thread.sleep(20);
            System.out.println("Android " + (Net.now()-start) + " ms, ready=" + s.isUp() + ", backup=" + (s.url()==b));
            if (!s.isUp() || s.url()!=b || Net.now()-start > 3500) throw new AssertionError();
        } finally { s.stop(); }
    }
}
