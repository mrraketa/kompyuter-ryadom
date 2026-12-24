using System;
using System.Collections.Generic;
using System.Threading;
using System.Diagnostics;

// Как RouteCheck.java. Каналы без ввода, только тестовые сокеты.
sealed class RouteCheck : Link, ISessionListener {
    readonly string route;
    volatile bool revoked;
    RouteCheck(Session s, string route = "/wsv") : base(s, "test") { this.route = route; }
    protected override string Path() { return route; }
    protected override void OnMessage(Ws w, bool text, byte[] d) {}
    public void OnLinkState(bool up) {}
    public void OnAuthFailed() { revoked = true; }

    static int Fail(string reason) {
        Console.Error.WriteLine("Windows: " + reason);
        return 1;
    }

    static int Live(Url a, Url b) {
        Session s = new Session(new List<Url>{a,b}, "");
        RouteCheck video = new RouteCheck(s);
        s.Listener = video;
        s.Add(video);
        s.Start();
        try {
            Stopwatch sw = Stopwatch.StartNew();
            while (!s.IsUp && sw.ElapsedMilliseconds < 3000) Thread.Sleep(10);
            if (!s.IsUp || video.LiveAddress != a) return Fail("/wsv не поднялся на A");
            RouteCheck second = new RouteCheck(s, "/ws");
            s.Add(second);
            // После добавления канала общая готовность ещё может относиться к одному видео.
            sw.Restart();
            while (true) {
                if (video.revoked) return Fail("сброшен вход");
                if (video.Opens != 1 || video.LiveAddress != a || s.Url != a)
                    return Fail("оборвался /wsv или сменился общий адрес A");
                if (second.LiveAddress == a && s.IsUp) return 0;
                if (sw.ElapsedMilliseconds >= 12000) return Fail("/ws не вернулся на A");
                Thread.Sleep(20);
            }
        } finally { s.Stop(); }
    }

    public static int Main(string[] args) {
        VideoLink.FrameTiming t = new VideoLink.FrameTiming();
        if (t.Ack(0,0,2) != "a") return Fail("замер в фоне");
        t.Enable(true);
        if (t.Ack(0,8,10) != "a:1" || t.Ack(3,11,12) != "a" || t.Read(12,false) != -1
            || t.Ack(1,52,60) != "a" || t.Read(60,true) != 42 || t.Read(60,true) != -1
            || t.Read(60,false) != 42 || t.Ack(0,1510,1510) != "a:2"
            || t.Ack(2,4600,4600) != "a:3" || t.Read(5060,false) != -1) return Fail("время свежего кадра");
        t.Enable(false);
        if (t.Ack(3,4610,4610) != "a" || t.Read(4610,false) != -1) return Fail("выключение статистики");
        Console.WriteLine("Ноутбук: время кадра OK");
        Program.NoteDir = Environment.CurrentDirectory;
        Diag.Off = true;
        Url a = Url.Parse("http://127.0.0.1:" + args[0]);
        Url b = Url.Parse("http://127.0.0.1:" + args[1]);
        if (args.Length > 2 && args[2] == "live") return Live(a,b);
        Session s = new Session(new List<Url>{a,b}, "");
        for (int i=0; i<4; i++) s.Add(new RouteCheck(s));
        Stopwatch sw = Stopwatch.StartNew();
        s.Start();
        try {
            while (!s.IsUp && sw.ElapsedMilliseconds<9600) Thread.Sleep(20);
            Console.WriteLine("Windows " + sw.ElapsedMilliseconds + " ms, ready=" + s.IsUp + ", backup=" + (s.Url==b));
            return s.IsUp && s.Url==b && sw.ElapsedMilliseconds<=3500 ? 0 : 1;
        } finally { s.Stop(); }
    }
}
