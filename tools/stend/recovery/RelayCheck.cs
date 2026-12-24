using System;
using System.Collections.Generic;
using System.IO;

// Клиент ноутбука без окна. Адрес стенда и одноразовый код приходят по stdin.
sealed class RelayCheck : Link, ISessionListener
{
    bool waiting;
    public void OnLinkState(bool up) { }
    public void OnAuthFailed() { Console.WriteLine("REVOKED"); }
    RelayCheck(Session s) : base(s, "relay-test") { }
    protected override string Path() { return "/wsv"; }
    protected override void OnOpen(Ws w) { waiting = true; }
    protected override void OnMessage(Ws w, bool text, byte[] data)
    {
        if (text || data.Length < 3 || data[0] != 0xA1) return;
        w.SendText("a");
        if (waiting) { waiting = false; Console.WriteLine("FRAME"); }
    }

    public static int Main()
    {
        Program.NoteDir = Environment.CurrentDirectory;
        Diag.Off = true;
        try
        {
            Url u = Url.Parse(Console.ReadLine());
            if (!u.Tls || u.Host != "127.0.0.1" || u.Port != 18382 || u.Key.Length != 43) return 2;
            // Сначала проверяем отказ при другом ключе, без отправки кода.
            try
            {
                Api.Probe(new Url(true, u.Host, u.Port, Console.ReadLine()));
                return 3;
            }
            catch (IOException ex) { if (!KeyMismatchException.In(ex)) throw; }
            Api.AuthInfo auth = Api.Probe(u);
            if (auth.Home || !auth.Totp) return 4;
            string token = Api.Login(u, Console.ReadLine(), "Windows-test", null);
            string link = Js.Str(Api.Stat(u, token), "relay", "");
            if (link != "https://127.0.0.1:18382/#k=" + u.Key) return 5;

            Session session = new Session(new List<Url> { u }, token);
            RelayCheck view = new RelayCheck(session);
            session.Listener = view;
            session.Add(view);
            session.Start();
            try { Console.ReadLine(); }
            finally { session.Stop(); }
            return 0;
        }
        catch (Exception ex) { Console.WriteLine(ex.GetType().Name); return 1; }
    }
}
