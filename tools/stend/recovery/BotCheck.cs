// Временный экземпляр с подставным Telegram и настоящим каналом ПК — VPS.
using System;
using System.Threading;
using System.IO;
using System.Diagnostics;
using PhoneCast;

class BotCheck
{
    static void Check(bool condition, string name)
    {
        if (!condition) throw new Exception(name);
        Console.WriteLine("OK " + name);
    }
    static void Await(Func<bool> condition, string name)
    {
        for (int i=0; i<180 && !condition(); ++i) Thread.Sleep(100);
        Check(condition(), name);
    }
    public static int Main(string[] args)
    {
        try
        {
            Core.Test = true;
            // Образцы старых записей очищаются и без доступа к прежним пропускам.
            string metrics = Diag.Metrics("# private error\n09:41:22 Wi-Fi | видео 60/60/60к/с 60000кбит/с пауза≤18 h264 private\n" +
                "09:41:23 | видео 60/59к/с 2000кбит/с | звук выкл\n" +
                "09:41:24 | видео 60/59/58к/с 6000кбит/с av1 | запрос→кадр 22мс\n");
            Check(metrics.Contains("60/60/60к/с 60000кбит/с") && metrics.Contains("60/59к/с 2000кбит/с") &&
                  metrics.Contains("запрос→кадр 22мс") && !metrics.Contains("private") && !metrics.Contains("error"),
                  "stream diagnostics retain measurements only");
            Check(Diag.Metrics("private\nвидео sample\n").Length == 0, "no diagnostic free text");
            Check(Enc.Game60(true, true, 60, 60000) && !Enc.Game60(true, false, 60, 60000) &&
                  !Enc.Game60(false, true, 60, 60000) && !Enc.Game60(true, true, 90, 60000) &&
                  Enc.LimitSpikes(true, true, true, true, false) && !Enc.LimitSpikes(true, false, true, true, false),
                  "game profile activation and fallback");
            string sample = Jr.Scrub("H.264 60 fps\r\nAuthorization: Bearer old-bearer\r\n" +
                "Cookie: sample=old-cookie\r\nhttps://example.invalid/#token=old-fragment\r\n" +
                Path.Combine(@"C:\", "Users", "Example User", "test.txt"));
            Check(sample.Contains("H.264 60 fps") && !sample.Contains("old-") &&
                !sample.Contains("Example User"), "diagnostics redact historical values");
            Core.Root = Path.GetDirectoryName(typeof(BotCheck).Assembly.Location);
            Core.TxtDir = Path.Combine(Core.Root,"txt");
            Inp.Dry = true;
            Srv.Port = 8796;
            string empty = Bot.Diagnose();
            Check(empty.Contains("Бот не настроен") && !empty.Contains("жду ответа"), "no key diagnostics");
            Bot.Load();
            Check(Bot.Paired && !Bot.Remote, "initial local");
            Check(Bot.Access("show").Contains("устарела") && !Srv.Run, "old toggle ignored");
            string close = Bot.AccessKey(false);
            Check(Bot.Access(close).Contains("закрыт") && !Srv.Run, "double close");
            Bot.accessStamp = Guid.NewGuid().ToString("N");
            Check(Bot.Access(close).Contains("устарела") && !Srv.Run, "stale keyboard");
            Check(!Bot.KeepAwake(true,true,false) && Bot.KeepAwake(true,true,true) &&
                !Bot.KeepAwake(true,false,true) && !Bot.KeepAwake(false,true,true), "power");
            // Для ночных задач доступ к компьютеру может быть полностью закрыт.
            File.WriteAllText(Path.Combine(Core.TxtDir,"awake.on"), "1");
            Check(Bot.ReadSleepMode()==Bot.SleepMode.Access &&
                  !Bot.WantsPower(Bot.ReadSleepMode(),false,1), "legacy access only");
            Check(Bot.SetSleepMode(Bot.SleepMode.Mains) && Bot.ReadSleepMode()==Bot.SleepMode.Mains, "save AC mode");
            foreach (bool access in new[] {false,true})
            {
                foreach (int source in new[] {-1,0,1})
                {
                    Check(Bot.WantsPower(Bot.SleepMode.Mains,access,source)==(source==1) &&
                          Bot.WantsPower(Bot.SleepMode.Access,access,source)==(access && source==1) &&
                          !Bot.WantsPower(Bot.SleepMode.Windows,access,source), "AC mode matrix");
                }
            }
            var flags = new System.Collections.Generic.List<uint>();
            Func<uint,uint> record = delegate(uint f) { flags.Add(f); return 1U; };
            Bot.ApplyPower(false,1,false,record);
            Bot.ApplyPower(false,1,false,record);
            Bot.ApplyPower(false,1,true,record);
            Bot.ApplyPower(false,0,false,record);
            Check(flags.Count==3 && flags[0]==0x80000001U && flags[1]==flags[0] &&
                  flags[2]==0x80000000U && !Bot.Held,"display unaffected, resume and battery");
            Bot.ApplyPower(false,1,false,record);
            Bot.ApplyPower(false,1,true,delegate(uint f) { return 0U; });
            Bot.ApplyPower(false,0,false,record);
            Check(flags.Count==5 && flags[4]==0x80000000U && !Bot.Held, "release after failed resume");
            File.WriteAllText(Path.Combine(Core.TxtDir,"awake.on"),"1");
            Bot.ApplyPower(false,1,false,record);
            Check(Bot.Mode==Bot.SleepMode.Access && !Bot.Held, "re-read mode from another window");
            Check(Bot.SetSleepMode(Bot.SleepMode.Windows) && Bot.ReadSleepMode()==Bot.SleepMode.Windows, "clear AC mode");
            Check(Bot.Diagnose().Contains("закрыт") && Bot.Diagnose().Contains("не проверен") == false &&
                Bot.Diagnose().Contains("отключён"), "offline diagnostics");
            Bot.Start();
            Await(delegate { return Bot.State.StartsWith("на связи"); }, "local poll");
            Vps v = Vps.SavedBotHost();
            Bot.SwitchHost(true, "wrong");
            Await(delegate { return !Bot.Moving; }, "changed host");
            Check(!Bot.Remote, "confirmed host bound");
            Bot.SwitchHost(true, v.ServerPin);
            Await(delegate { return !Bot.Moving; }, "activation completed");
            if (args[0] == "reject")
            {
                Check(!Bot.Remote && !File.Exists(Path.Combine(Core.TxtDir,"bot-host.txt")), "failed activation rolls back");
                Await(delegate { return Bot.State.StartsWith("на связи"); }, "local after rollback");
                return 0;
            }
            Check(Bot.Remote, "activated");
            Bot.Unpair();
            Check(Bot.Paired, "cannot orphan bot");
            Await(delegate { return Bot.State.Contains("VPS"); }, "heartbeat with access closed");
            Console.WriteLine("READY");
            string action = Console.ReadLine();
            if (action != "off") return 2;
            Bot.SwitchHost(false, v.ServerPin);
            Await(delegate { return !Bot.Moving; }, "switch back");
            Check(!Bot.Remote && !File.Exists(Path.Combine(Core.TxtDir,"bot-host.txt")), "local restored");
            Await(delegate { return Bot.State.StartsWith("на связи"); }, "local poll restored");
            return 0;
        }
        catch (Exception e) { Console.WriteLine("FAIL " + e.GetType().Name + " " + Bot.HostNote); return 1; }
        finally { Bot.Stop(); }
    }
}
