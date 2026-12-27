using System;
using System.IO;
using System.Reflection;
using System.Windows;
using System.Windows.Threading;
using PhoneCast;

// Только объекты WPF до Show и запись WebSocket в память.
static class PerfCheck
{
    const BindingFlags Private = BindingFlags.NonPublic | BindingFlags.Instance;
    static void Check(bool ok, string what) { if (!ok) throw new Exception(what); }

    static void EarlyExit()
    {
        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        Core.Defaults();
        T.Init();
        int gone = 0;
        for (int i = 0; i < 10; i++)
        {
            var f = new PhoneFrame(null, "GLASS", "", "");
            f.Gone += delegate { gone++; };
            var timer = (DispatcherTimer)typeof(PhoneFrame).GetField("idle", Private).GetValue(f);
            var finish = typeof(PhoneFrame).GetMethod("FinishMirror", Private);
            finish.Invoke(f, null);
            finish.Invoke(f, null);
            Check(!timer.IsEnabled && app.Windows.Count == 0 && PhoneFrame.Last == null, "Осталась оболочка scrcpy");
        }
        Check(gone == 10, "Повторное завершение");
    }

    delegate bool Send(byte[] prefix, byte[] data, int opcode);
    static void PacketSizes()
    {
        Type session = typeof(Srv).GetNestedType("WsSess", BindingFlags.NonPublic);
        object client = Activator.CreateInstance(session, true);
        var wire = new MemoryStream();
        session.GetField("ns").SetValue(client, wire);
        var method = typeof(Srv).GetMethod("WsWrite", BindingFlags.Static | BindingFlags.NonPublic,
            null, new Type[] { session, typeof(byte[]), typeof(byte[]), typeof(int) }, null);
        var send = (Send)Delegate.CreateDelegate(typeof(Send), client, method);
        var rng = new Random(53);
        foreach (int size in new[] { 16384, 1, 125, 126, 16385, 65535, 65536, 14, 0 })
        {
            byte[] prefix = size >= 18 ? new byte[18] : new byte[0];
            byte[] data = new byte[size - prefix.Length];
            rng.NextBytes(prefix);
            rng.NextBytes(data);
            wire.SetLength(0);
            Check(send(prefix, data, 2), "Ошибка записи");
            wire.Position = 0;
            Check(wire.ReadByte() == 0x82, "Код сообщения");
            int len = wire.ReadByte();
            if (len >= 126)
            {
                int n = len == 126 ? 2 : 8;
                len = 0;
                for (int i = 0; i < n; i++) len = (len << 8) | wire.ReadByte();
            }
            Check(len == size && wire.Length - wire.Position == size, "Лишние байты прошлого пакета");
            foreach (byte b in prefix) Check(wire.ReadByte() == b, "Заголовок видео");
            foreach (byte b in data) Check(wire.ReadByte() == b, "Данные видео");
        }
    }

    [STAThread] static void Main()
    {
        Core.TxtDir = Path.GetFullPath("txt");
        Jr.Dir = Core.TxtDir;
        EarlyExit();
        PacketSizes();
        Console.WriteLine("OK WPF + WebSocket");
    }
}
