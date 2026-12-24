// Сборка /main:SharedPortProbe только для сквозного теста. Не открывает порт
// на ПК, не запускает Srv.Start и не переводит пробный канал в рабочий режим.
using System;
using System.IO;
using System.Reflection;
using System.Threading;
using PhoneCast;

class SharedPortProbe
{
    static int Main(string[] argv)
    {
        Core.Test = Inp.Dry = true;
        Core.Init();
        Vps v = null;
        try
        {
            string server = Console.ReadLine();
            string value = Console.ReadLine();
            string pin = Console.ReadLine();
            string secret = Console.ReadLine();
            int port = int.Parse(value);
            Srv.Run = true; // только флаг жизненного цикла для Vps.BeginCheck
            if (argv.Length == 1 && argv[0] == "--expiry-local" && server == "127.0.0.1")
            {
                string f = Path.Combine(Core.TxtDir, "vps-trial.txt");
                string cfg = "host=" + server + "\nport=" + port + "\nclient_port=" + port + "\npin=" + pin +
                    "\nsecret=" + secret + "\nbrowser=0\n";
                if (File.Exists(f) || File.Exists(Path.Combine(Core.TxtDir, "vps.txt"))) return 20;
                try
                {
                    foreach (int sec in new int[] { -1, 3600, 0 })
                    {
                        File.WriteAllText(f, cfg + (sec == 0 ? "" : "until_utc_ticks=" + DateTime.UtcNow.AddSeconds(sec).Ticks));
                        Vps.Start();
                        if (Vps.On || Vps.Host.Length != 0) return 21;
                    }
                    File.WriteAllText(f, cfg + "until_utc_ticks=" + DateTime.UtcNow.AddSeconds(6).Ticks);
                    Vps.Start();
                    for (int i = 0; i < 40 && !Vps.Ok; i++) Thread.Sleep(100);
                    if (!Vps.Ok || !Vps.Link().StartsWith("https://127.0.0.1:" + port + "/#k=") || Vps.AppLink() == "") return 22;
                    MethodInfo get = typeof(Master).GetMethod("Hello", BindingFlags.NonPublic | BindingFlags.Static);
                    object[] call = { server, port, Vps.Active, -1 };
                    if (((string)get.Invoke(null, call)).Length != 0) return 23;
                    Console.WriteLine("live link and hello OK");
                    for (int i = 0; i < 75 && Vps.On; i++) Thread.Sleep(100);
                    if (Vps.On || !Srv.Run || Vps.Link() != "") return 24;
                    Vps.Start();
                    if (Vps.On) return 25;
                    Console.WriteLine("expiry and restart OK");
                    return 0;
                }
                finally { Vps.Stop(); File.Delete(f); }
            }
            v = Vps.BeginCheck("host=" + server + "\nport=" + port + "\nclient_port=" + port +
                "\npin=" + pin + "\nsecret=" + secret + "\nbrowser=0\n");
            if (v.ClientPort != port || v.HttpHost != server + ":" + port) return 3;
            for (int n = 0; n < 160 && !v.Connected; n++) Thread.Sleep(100);
            if (!v.Connected) { Console.WriteLine("control unavailable"); return 4; }
            Console.WriteLine("control OK");
            MethodInfo hello = typeof(Master).GetMethod("Hello", BindingFlags.NonPublic | BindingFlags.Static);
            for (int n = 0; n < 3; n++)
            {
                object[] args = { server, port, v, -1 };
                if (((string)hello.Invoke(null, args)).Length != 0)
                { Console.WriteLine("hello failed"); return 5; }
                Console.WriteLine("hello OK ms=" + args[3]);
            }
            return 0;
        }
        catch (Exception e) { Console.WriteLine(e.GetType().Name); return 9; }
        finally { if (v != null) v.EndCheck(); Srv.Run = false; }
    }
}
