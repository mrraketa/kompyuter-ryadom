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

    // Одна запись ffmpeg может прийти по байту, в ней могут быть несколько
    // срезов. Следующий кадр для выдачи этого не нужен.
    sealed class Chunks : MemoryStream
    {
        public Chunks(byte[] b) : base(b, false) { }
        public override int Read(byte[] b, int p, int n) { return base.Read(b, p, Math.Min(1, n)); }
    }

    static byte[] Tag(byte packet, byte[] payload)
    {
        var s = new MemoryStream();
        int n = payload.Length + 5;
        s.Write(new byte[] {9, (byte)(n >> 16), (byte)(n >> 8), (byte)n, 0,0,0,0,0,0,0, 0x17,packet,0,0,0}, 0, 16);
        s.Write(payload, 0, payload.Length);
        n += 11;
        s.Write(new byte[] {0, (byte)(n >> 16), (byte)(n >> 8), (byte)n}, 0, 4);
        return s.ToArray();
    }

    static void AvcFrames()
    {
        Check(Enc.AvcOutput("x -f h264 -").EndsWith("-f flv -"), "H.264: формат трубы");
        Check(Enc.AvcOutput("x -f ivf -") == "x -f ivf -", "AV1: порядок байтов");
        var s = new MemoryStream();
        byte[] config = Tag(0, new byte[] {1,100,0,32,255,225,0,2,103,88,1,0,2,104,7});
        s.Write(new byte[] {70,76,86,1,1,0,0,0,9,0,0,0,0}, 0, 13);
        s.Write(config, 0, config.Length);
        int pos = (int)s.Position;
        byte[] pic = Tag(1, new byte[] {0,0,0,2,101,128,0,0,0,2,101,64});
        s.Write(pic, 0, pic.Length);
        bool key;
        byte[] full = s.ToArray();
        byte[] d = new Enc.AvcPipe(new Chunks(full)).Next(out key);
        Check(key && BitConverter.ToString(d) ==
            "00-00-00-01-67-58-00-00-00-01-68-07-00-00-00-01-65-80-00-00-00-01-65-40",
            "IDR с двумя срезами и параметрами");
        for (int i = 0; i < full.Length; i++)
            Check(new Enc.AvcPipe(new MemoryStream(full, 0, i)).Next(out key) == null, "Обрыв на " + i);
        foreach (int index in new int[] {0, 8, 25, 29, 33, pos, pos+12, pos+16, full.Length-1})
        {
            byte[] broken = (byte[])full.Clone();
            broken[index] ^= 128;
            Check(new Enc.AvcPipe(new Chunks(broken)).Next(out key) == null, "Повреждение на " + index);
        }
        byte[] p = new byte[32768];
        p[2] = 127; p[3] = 252; p[4] = 65; p[5] = 128;
        byte[] next = Tag(1, p); next[11] = 39;
        s.Write(next, 0, next.Length);
        var pipe = new Enc.AvcPipe(new MemoryStream(s.ToArray()));
        Check(pipe.Next(out key) != null && key, "IDR перед P");
        d = pipe.Next(out key);
        Check(!key && d.Length == p.Length && d[3] == 1 && d[4] == 65, "Кадр ровно 32768 байт");
        Check(pipe.Next(out key) == null, "Конец без повтора");
        Console.WriteLine("OK H.264 Annex B");
    }

    [STAThread] static void Main()
    {
        Core.TxtDir = Path.GetFullPath("txt");
        Jr.Dir = Core.TxtDir;
        EarlyExit();
        PacketSizes();
        AvcFrames();
        Console.WriteLine("OK WPF + WebSocket");
    }
}
