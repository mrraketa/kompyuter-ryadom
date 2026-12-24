// Общая часть подставного ПК для PinCheck и ParolCheck. В рабочую сборку не входит.
#if !RYADOM_STEND
#error Проверки Windows нужно собирать с /define:RYADOM_STEND
#endif

using System;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Threading;

sealed class VpsTest
{
    public enum Reply { Normal, Short, Slow, Refuse }

    readonly string pin;
    readonly Reply reply;
    int verified, received;
    byte[] modulus;
    public int Verified { get { return Thread.VolatileRead(ref verified); } }
    public int Received { get { return Thread.VolatileRead(ref received); } }
    public byte[] Modulus { get { lock (this) return modulus; } }

    public VpsTest(X509Certificate2 cert, Reply reply)
    {
        pin = Url.KeyOf(cert.RawData);
        this.reply = reply;
    }

    byte[] Read(Stream s, int count)
    {
        byte[] b = new byte[count];
        for (int pos = 0; pos < count; )
        {
            int n = s.Read(b, pos, count - pos);
            if (n <= 0) throw new EndOfStreamException();
            Interlocked.Add(ref received, n);
            pos += n;
        }
        return b;
    }

    // Проверяем независимо от кода клиента, включая границы полей и каждую смену строки.
    public bool Accept(Stream s, Socket socket)
    {
        if (!Same(Read(s, 8), Encoding.ASCII.GetBytes("\0RYAPP1\n"))) return false;
        byte[] challenge = new byte[32];
        using (RandomNumberGenerator rng = RandomNumberGenerator.Create()) rng.GetBytes(challenge);
        if (reply == Reply.Short)
        {
            s.Write(challenge, 0, 31);
            s.Flush();
            // Оставляем приём открытым: клиент не должен присылать ни подпись, ни HTTP.
            socket.Shutdown(SocketShutdown.Send);
            if (s.ReadByte() >= 0) Interlocked.Increment(ref received);
            return false;
        }
        if (reply == Reply.Slow)
        {
            // Каждый байт укладывается в срок сам по себе, все вместе — нет.
            for (int i = 0; i < challenge.Length; i++)
            {
                s.Write(challenge, i, 1);
                s.Flush();
                Thread.Sleep(150);
            }
        }
        else
        {
            s.Write(challenge, 0, 5);
            s.Flush();
            s.Write(challenge, 5, 27);
            s.Flush();
        }
        byte[] n = Read(s, 256), signature = Read(s, 256);
        if ((n[0] & 128) == 0 || pin.Length != 43) return false;
        using (MemoryStream data = new MemoryStream())
        using (RSACng rsa = new RSACng())
        {
            byte[] label = Encoding.ASCII.GetBytes("Ryadom/VPS/1\n");
            data.Write(label, 0, label.Length);
            data.Write(Encoding.ASCII.GetBytes(pin), 0, 43);
            data.WriteByte(10);
            data.Write(challenge, 0, 32);
            rsa.ImportParameters(new RSAParameters { Modulus = n, Exponent = new byte[] { 1, 0, 1 } });
            if (!rsa.VerifyData(data.ToArray(), signature, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1)) return false;
        }
        lock (this)
        {
            if (modulus != null && !Same(modulus, n)) return false;
            modulus = n;
            Interlocked.Increment(ref verified);
        }
        // Подтверждения нет. Сразу читаем HTTP либо обрываем соединение для проверки отказа.
        return reply != Reply.Refuse;
    }

    public static bool Same(byte[] a, byte[] b)
    {
        if (a == null || b == null || a.Length != b.Length) return false;
        for (int i = 0; i < a.Length; i++) if (a[i] != b[i]) return false;
        return true;
    }

    // Только сертификат имитатора. Schannel на .NET Framework нужен контейнер для
    // серверного TLS. Импорт временный, вне профиля пользователя, без PersistKeySet.
    // PFX на диск не пишем. Ключ приложения здесь не создаётся и не экспортируется.
    public static X509Certificate2 MakeCert(string cn)
    {
        using (RSACng rsa = new RSACng(2048))
        {
            CertificateRequest req = new CertificateRequest("CN=" + cn, rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
            SubjectAlternativeNameBuilder san = new SubjectAlternativeNameBuilder();
            san.AddIpAddress(IPAddress.Loopback);
            req.CertificateExtensions.Add(san.Build());
            using (X509Certificate2 c = req.CreateSelfSigned(DateTimeOffset.Now.AddDays(-1), DateTimeOffset.Now.AddDays(1)))
            {
                string password = Guid.NewGuid().ToString("N");
                byte[] pfx = c.Export(X509ContentType.Pfx, password);
                try { return new X509Certificate2(pfx, password, X509KeyStorageFlags.MachineKeySet); }
                finally { Array.Clear(pfx, 0, pfx.Length); }
            }
        }
    }
}
