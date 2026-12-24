// Скомпилировать csc /target:exe рядом со стендовой сборкой ПК.
// Загружаем код из готовой сборки, без входа в Main, сети, бота и окон.
using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Threading;

static class InstanceCheck
{
    static readonly string dir = AppDomain.CurrentDomain.BaseDirectory;
    static readonly Type instance = Assembly.LoadFrom(Path.Combine(dir, "Телефон на экране.exe")).GetType("MainInstance", true);

    static bool Start(string name, bool quiet)
    {
        return (bool)instance.GetMethod("Start").Invoke(null, new object[] { name, quiet });
    }

    static Process Child(string name, string mode)
    {
        return Process.Start(new ProcessStartInfo(Assembly.GetExecutingAssembly().Location, name + " " + mode)
            { UseShellExecute = false, CreateNoWindow = true });
    }

    static void Check(bool ok, string reason)
    {
        if (!ok) throw new Exception(reason);
    }

    static int Main(string[] args)
    {
        if (args.Length == 2) return Start(args[0], args[1] == "quiet") ? 1 : 0;
        string name = @"Local\Ryadom.InstanceCheck." + Guid.NewGuid().ToString("N");
        using (Process p = Child(name, "open"))
            Check(p.WaitForExit(5000) && p.ExitCode == 1, "Нет владельца");
        Check(Start(name, false), "Нельзя открыть после выхода");
        using (Process p = Child(name, "open"))
            Check(p.WaitForExit(5000) && p.ExitCode == 0, "Дубль при загрузке");
        var shown = new AutoResetEvent(false);
        instance.GetMethod("Ready").Invoke(null, new object[] { new Action(delegate { shown.Set(); }) });
        Check(shown.WaitOne(3000), "Потерян ранний запрос показа");
        using (Process p = Child(name, "quiet"))
            Check(p.WaitForExit(5000) && p.ExitCode == 0 && !shown.WaitOne(300), "Фоновый запуск поднял окно");
        GC.Collect();
        GC.WaitForPendingFinalizers();
        var copies = new Process[8];
        for (int i = 0; i < copies.Length; i++) copies[i] = Child(name, "open");
        foreach (Process p in copies)
            using (p) Check(p.WaitForExit(5000) && p.ExitCode == 0, "Два владельца");
        Check(shown.WaitOne(3000), "Нет запроса показа");
        Console.WriteLine("OK: restart, early click, background, 8 concurrent launches");
        return 0;
    }
}
