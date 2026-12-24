// Only compiled into the local white-IP exercise. There is no remote desktop server here.
using System;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Net.Security;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

static class Core
{
    public static readonly bool Shot = false, Test = false;
    public static string TxtDir;
}
static class Srv { public static bool Run = true; }
static class Tk
{
    static readonly Stopwatch sw = Stopwatch.StartNew();
    public static int Now { get { return (int)sw.ElapsedMilliseconds; } }
}

sealed class Settings
{
    public bool White = true, Registered, Cert = true, Protected, RemoteAdmin;
    public string Domain = "", Sub = "", Mode = "Авто", Target = "HOME-PC", Protocol = "HTTP";
    public bool Public;
    public int Port = TrainingPC.Port;
    public Settings Copy() { return (Settings)MemberwiseClone(); }
    public string Url { get { return Sub.Length == 0 || Domain.Length == 0 ? "" : "https://" + Sub + "." + Domain + ".test/"; } }
    public static bool Label(string s)
    {
        return s != null && Regex.IsMatch(s, @"\A[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\z");
    }
    public string DomainHelp()
    {
        if (Domain == "") return "В «Доменном имени» введи имя, нажми «Зарегистрировать», затем «Выбрать».";
        var fixes = new System.Collections.Generic.List<string>();
        if (RemoteAdmin) fixes.Add("Сними галочку «Управление роутером из интернета».");
        if (Mode == "Через облако") fixes.Add("В «Режиме работы» выбери «Авто».");
        if (!Cert) fixes.Add("Поставь галочку «Сертификат готов».");
        return string.Join("\n", fixes);
    }
    public string RuleHelp()
    {
        if (Sub == "") return "В разделе веб-приложений нажми «Добавить». Заполни поля по шагу 6.";
        var fields = new System.Collections.Generic.List<string>();
        if (Target != "HOME-PC") fields.Add("«Устройство» → HOME-PC");
        if (!Public) fields.Add("«Доступ из интернета» → «Свободный доступ»");
        if (Protocol != "HTTP") fields.Add("«Протокол» → HTTP");
        if (Port != TrainingPC.Port) fields.Add("«Порт TCP» → " + TrainingPC.Port);
        return fields.Count == 0 ? "" : "Нажми «Изменить». Выбери " + string.Join(", ", fields) + ". Нажми «Сохранить».";
    }
    public string Validate(string url)
    {
        if (!White) return "В «Системном мониторе» выбери сценарий «Белый IP».";
        if (!Registered) return "В «Клиентах локальной сети» нажми «Зарегистрировать» рядом с HOME-PC.";
        if (Domain == "") return DomainHelp();
        if (!Protected) return "На шаге 5 нажми «Включить учебную защиту».";
        string domain = DomainHelp(), rule = RuleHelp();
        if (domain != "" || rule != "") return (domain + "\n" + rule).Trim();
        if (Url != url) return "В Netcraze нажми «Копировать адрес» под веб-приложением. Вставь всю ссылку с https:// и окончанием .test/.";
        return "";
    }
}

static class RouterLab
{
    // Publish a new snapshot on each change. A successful check refers to that exact snapshot.
    static volatile Settings current = new Settings();
    static volatile Settings verified;
    public static Settings Read() { return current.Copy(); }
    public static void Save(Settings s) { current = s.Copy(); }
    public static bool StillValid(string url) { Settings s = current; return s == verified && s.Validate(url) == ""; }
    public static volatile bool Busy;
    static readonly object gate = new object();
    public static int Arrivals;
    public static string Probe(string url, string nonce)
    {
        lock (gate)
        {
            Busy = true;
            try
            {
                Settings s = current;
                verified = null;
                string issue = s.Validate(url);
                if (issue != "") return issue;
                if (!Exchange(nonce,false) || current != s)
                    return "Настройки изменились или истекло время ожидания. Повтори проверку.";
                verified = s;
                return "";
            }
            catch (Exception e) { return "Локальная проверка не завершилась (" + e.GetType().Name + "). Попробуй ещё раз."; }
            finally { Busy = false; }
        }
    }

    // A self-signed leaf belongs to this process only. No certificate is added to a trust store.
    static X509Certificate2 leaf;
    static X509Certificate2 Leaf()
    {
        if (leaf == null)
        {
            using (var key = new RSACng(2048))
            {
                var req = new CertificateRequest("CN=router.test",key,HashAlgorithmName.SHA256,RSASignaturePadding.Pkcs1);
                var san = new SubjectAlternativeNameBuilder();
                san.AddDnsName("router.test");
                req.CertificateExtensions.Add(san.Build());
                using (var tmp = req.CreateSelfSigned(DateTimeOffset.UtcNow.AddMinutes(-1),DateTimeOffset.UtcNow.AddDays(1)))
                    leaf = new X509Certificate2(tmp.Export(X509ContentType.Pfx));
            }
        }
        return leaf;
    }
    static TcpListener Listen()
    {
        var listener = new TcpListener(IPAddress.Loopback,0);
        listener.Start(1);
        return listener;
    }
    static TcpClient Open(TcpListener listener)
    {
        var c = new TcpClient(AddressFamily.InterNetwork);
        try { c.Connect(IPAddress.Loopback,((IPEndPoint)listener.LocalEndpoint).Port); return c; }
        catch { c.Close(); throw; }
    }
    static TcpClient Accept(TcpListener listener,TcpClient peer)
    {
        var c = listener.AcceptTcpClient();
        if(!c.Client.RemoteEndPoint.Equals(peer.Client.LocalEndPoint)) { c.Close(); throw new IOException(); }
        return c;
    }
    static Stream Wire(TcpClient c)
    {
        c.ReceiveTimeout = c.SendTimeout = 3500;
        return c.GetStream();
    }
    static void Send(Stream s, string msg)
    {
        byte[] b = Encoding.ASCII.GetBytes(msg);
        s.Write(b,0,b.Length); s.Flush();
    }
    static string ReadHeader(Stream s)
    {
        var b = new StringBuilder();
        while (b.Length < 512)
        {
            int n = s.ReadByte();
            if (n < 0) throw new EndOfStreamException();
            b.Append((char)n);
            if(n == 10 && b.ToString().EndsWith("\r\n\r\n",StringComparison.Ordinal)) return b.ToString();
        }
        throw new IOException();
    }
    // Both ends of each connection are ours. No user-entered value becomes a network destination.
    public static bool Exchange(string nonce,bool wrongCertificate)
    {
        if(!Regex.IsMatch(nonce,@"\A[0-9a-f]{32}\z")) throw new ArgumentException("nonce");
        var cert = Leaf();
        string request = "GET /hello?n=" + nonce + " HTTP/1.1\r\nHost: router.test\r\nConnection: close\r\n\r\n";
        const string reply = "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n";
        var router = Listen();
        try
        {
            using(var client = Open(router))
            using(var incoming = Accept(router,client))
            {
                router.Stop();
                Task forward = Task.Run(delegate {
                    using (var tls = new SslStream(Wire(incoming),false))
                    {
                        tls.AuthenticateAsServer(cert,false,SslProtocols.Tls12,false);
                        string msg = ReadHeader(tls);
                        if(msg != request) throw new IOException();
                        var pc = Listen();
                        try
                        {
                            using(var link = Open(pc))
                            using(var inbound = Accept(pc,link))
                            {
                                pc.Stop();
                                Stream fromRouter = Wire(link), onPc = Wire(inbound);
                                Send(fromRouter,msg);
                                string received = ReadHeader(onPc);
                                if(received != request) throw new IOException();
                                PhoneCast.Home.Observe(received.Substring("GET /hello?n=".Length,32));
                                Interlocked.Increment(ref Arrivals);
                                Send(onPc,reply);
                                Send(tls,ReadHeader(fromRouter));
                            }
                        }
                        finally { pc.Stop(); }
                    }
                });
                try
                {
                    using(var tls = new SslStream(Wire(client),false,delegate(object sender,X509Certificate remote,X509Chain chain,SslPolicyErrors errors){
                        return !wrongCertificate && remote != null && (errors & ~SslPolicyErrors.RemoteCertificateChainErrors) == 0
                            && remote.GetRawCertDataString() == cert.GetRawCertDataString() && cert.NotAfter > DateTime.Now;
                    }))
                    {
                        tls.AuthenticateAsClient("router.test",null,SslProtocols.Tls12,false);
                        Send(tls,request);
                        return ReadHeader(tls) == reply;
                    }
                }
                finally
                {
                    client.Close();
                    try { if(!forward.Wait(4500)) throw new TimeoutException(); }
                    catch(AggregateException) { if(!wrongCertificate) throw; }
                }
            }
        }
        finally { router.Stop(); }
    }
}
