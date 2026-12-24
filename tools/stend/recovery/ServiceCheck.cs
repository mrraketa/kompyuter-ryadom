// Проверка собранного файла. Не запускает настоящую службу и не посылает ввод.
using System;
using System.Reflection;
using System.Threading;
using S = System.ServiceProcess.ServiceControllerStatus;

class ServiceCheck
{
    static Assembly app;
    static Type svc;
    static int count;
    static void Check(bool ok, string what)
    {
        if (!ok) throw new Exception(what);
        count++;
    }
    static void Scenario(string name, S before, S after, int at, int expected, int starts, bool result)
    {
        int tick = 0, start = 0;
        var args = new object[] {
            new Func<S>(delegate { return tick == 0 && start == 0 ? before : after; }),
            new Action(delegate { ++start; }),
            new Func<bool>(delegate { return tick >= at; }),
            new Action<int>(delegate(int ms) { if (ms != 250 || ++tick > 60) throw new Exception("timeout"); })
        };
        object r = svc.GetMethod("AwaitAgent", BindingFlags.NonPublic | BindingFlags.Static).Invoke(null, args);
        Check((bool)r == result && tick == expected && start == starts, name + " tick=" + tick + " start=" + start);
    }
    static void Set(string type, string field, object value) { app.GetType(type,true).GetField(field).SetValue(null,value); }

    static void StartRace(bool success)
    {
        int tick=0, starts=0;
        try
        {
            var result = svc.GetMethod("AwaitAgent", BindingFlags.NonPublic | BindingFlags.Static).Invoke(null, new object[]{
                new Func<S>(delegate { return starts > 0 && success ? S.Running : S.Stopped; }),
                new Action(delegate { ++starts; throw new InvalidOperationException("start refused"); }),
                new Func<bool>(delegate { return tick == 1; }),
                new Action<int>(delegate(int ms) { ++tick; })});
            Check(success && starts == 1 && (bool)result, "concurrent service start");
        }
        catch (TargetInvocationException e)
        {
            Check(!success && e.InnerException is InvalidOperationException && starts == 1 && tick == 0,
                "unexpected retry on access denied");
        }
    }

    static void YieldDuringStream()
    {
        var quit = new AutoResetEvent(false);
        Set("PhoneCast.Upd","Quit",new Action<string>(delegate(string why) { quit.Set(); }));
        Set("PhoneCast.Enc","Clients",1);
        app.GetType("Vstraivanie",true).GetMethod("SlushatUstupit").Invoke(null,null);
        using (var proc = System.Diagnostics.Process.GetCurrentProcess())
        using (var e = EventWaitHandle.OpenExisting(@"Local\TelefonNaEkrane.Yield." + proc.Id))
        {
            e.Set();
            Check(SpinWait.SpinUntil(delegate {return !e.WaitOne(0);},3000) && !quit.WaitOne(300), "yield during stream");
            Set("PhoneCast.Enc","Clients",0);
            e.Set();
            Check(quit.WaitOne(3000), "ordinary yield after stream");
        }
    }

    static int Main(string[] args)
    {
        try
        {
            app = Assembly.LoadFrom(args[0]);
            svc = app.GetType("PhoneCast.Svc",true);
            Scenario("already", S.Running, S.Running, 0, 0, 0, true);
            Scenario("recovery", S.Stopped, S.Running, 42, 42, 1, true);
            Scenario("start pending", S.StartPending, S.Running, 34, 34, 0, true);
            Scenario("agent crashed", S.Running, S.Running, 49, 49, 0, true);
            Scenario("timeout", S.Running, S.Running, 100, 60, 0, false);
            Scenario("last tick", S.Running, S.Running, 60, 60, 0, true);
            Scenario("failed start", S.Stopped, S.Stopped, 1, 0, 1, false);
            Scenario("stopping", S.StopPending, S.Stopped, 1, 0, 0, false);
            Scenario("paused", S.Paused, S.Paused, 1, 0, 0, false);
            Scenario("stopped while waiting", S.Running, S.Stopped, 2, 1, 0, false);
            var test = new string[]{"--cast-on"};
            Set("Core","Test",true);
            Check(!(bool)svc.GetMethod("PreferAgent").Invoke(null,new object[]{test,false}), "test must skip service");
            Check(!(bool)svc.GetMethod("StoppedHere").Invoke(null,null), "test cannot restore service");
            Check(!(bool)svc.GetMethod("RunningHere").Invoke(null,null), "test must not use registered service");
            Set("Core","Test",false);
            Check(!(bool)svc.GetMethod("PreferAgent").Invoke(null,new object[]{test,false}), "standalone copy must skip service");
            foreach (var type in new string[]{"PhoneCast.Enc","PhoneCast.Grab","PhoneCast.Snd"})
            {
                Set(type, "Clients", 1);
                Check((bool)svc.GetMethod("Viewing").Invoke(null,null), "busy " + type);
                Set(type, "Clients", 0);
            }
            Check(!(bool)svc.GetMethod("Viewing").Invoke(null,null), "idle");
            using (var proc = System.Diagnostics.Process.GetCurrentProcess())
            {
                var wait = svc.GetMethod("WaitingForService",BindingFlags.NonPublic|BindingFlags.Static);
                var id = new object[]{proc.Id};
                using (var marker = new Mutex(false,@"Global\TelefonNaEkrane.Waiting."+proc.Id))
                    Check((bool)wait.Invoke(null,id), "waiting launch blocked agent");
                Check(!(bool)wait.Invoke(null,id), "wait marker not removed");
            }
            StartRace(true); StartRace(false);
            Console.WriteLine("SKIP embedded window handoff (standalone build)");
            Console.WriteLine("PASS service checks: " + count);
            return 0;
        }
        catch (Exception e) { Console.WriteLine(e); return 1; }
    }
}