// Вход по логину и паролю в программе для ноутбука (docs\vhod.md, «Способ входа»).
// Без программы на ПК: подставной ПК на петле (обычный и TLS со свежим ключом) отвечает на /auth
// и /login, а проверка смотрит, что пришло:
//  - способ из /auth читается («code», «password», «both»), прежний ответ без него — «Код»;
//  - вход паролем — POST /login, логин и пароль только в теле формы, не в строке запроса и не в
//    заголовках; пропуск — из Set-Cookie; ошибка — текст из <div class='e'>;
//  - по адресу с отпечатком (#k=) сначала проверяются ключ ПК и подпись приложения.
// С ключом --e2e <адрес> — вживую против копии ПК (адрес своего сервера с отпечатком, его даёт
// ryadom-android\test\...\ParolKlientCheck.java): логин и пароль — из RYADOM_TEST_U/RYADOM_TEST_P,
// неверный — RYADOM_TEST_WRONG; в аргументах их нет.
// Собирается тем же csc вместе с ryadom.cs (точка входа — этот класс): test\parolcheck.bat.

using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Threading;

static class ParolCheck
{
    static int fails;

    static void Ok(bool c, string what)
    {
        Console.WriteLine((c ? "  ДА   " : "  НЕТ  ") + what);
        if (!c) fails++;
    }

    const string Tok = "0123456789abcdef0123456789abcdef";
    const string Right = "верный пароль 1";

    static int Main(string[] a)
    {
        Console.OutputEncoding = Encoding.UTF8;
        string dir = Path.Combine(Path.GetTempPath(), "ryadom-parolcheck-" + Guid.NewGuid().ToString("N").Substring(0, 8));
        Directory.CreateDirectory(dir);
        Program.NoteDir = dir;
        try
        {
            if (a.Length >= 2 && a[0] == "--e2e") E2e(a[1], dir);
            else Run();
        }
        catch (Exception e) { Ok(false, "сбой самой проверки: " + e.GetType().Name); }
        finally { try { Directory.Delete(dir, true); } catch { } }
        Console.WriteLine(fails == 0 ? "ИТОГ: всё сошлось" : "ИТОГ: не сошлось " + fails);
        return fails == 0 ? 0 : 1;
    }

    static void RejectProbe(Url u, string message)
    {
        try { Api.Probe(u); Ok(false, message); }
        catch (IOException) { Ok(true, message); }
    }

    static void Run()
    {
        Console.WriteLine("== /auth: способ входа");
        using (Fake f = new Fake(null))
        {
            Url u = Url.Parse("http://127.0.0.1:" + f.Port);
            f.AuthJson = "{\"mode\":\"pin\",\"home\":false,\"login\":\"password\"}";
            Api.AuthInfo ai = Api.Probe(u);
            Ok(ai.Login == "password" && ai.Password && !ai.Both && !ai.Totp, "{login:password} → Login=" + ai.Login + ", пароль нужен, код нет");
            f.AuthJson = "{\"mode\":\"totp\",\"home\":false,\"login\":\"both\"}";
            ai = Api.Probe(u);
            Ok(ai.Login == "both" && ai.Password && ai.Both && ai.Totp, "{mode:totp, login:both} → Login=" + ai.Login + ", пароль и код из аутентификатора");
            f.AuthJson = "{\"mode\":\"totp\",\"home\":true}";
            ai = Api.Probe(u);
            Ok(ai.Login == "code" && !ai.Password && ai.Totp && ai.Home, "прежний ответ без login → «Код»: Login=" + ai.Login);
            f.Status = "503 Service Unavailable";
            RejectProbe(u, "Сбой посредника не открывает форму кода");
            f.Status = "200 OK";
            f.AuthJson = "<html>Service temporarily unavailable</html>";
            RejectProbe(u, "Страница ошибки вместо /auth не запрашивает код");
            f.AuthJson = "{}";
            RejectProbe(u, "Пустой ответ не меняет способ входа на постоянный код");
            f.AuthJson = "<form><input name='pin'></form>";
            Ok(!Api.Probe(u).Totp, "Прежняя страница входа с полем pin");
            var target = new Target();
            string[] order = { "http://127.0.0.1:1", u.ToString() };
            Ok(target.LoginAddresses(order).Length == 0, "Нет ответа — код отправить нельзя");
            target.AuthAddress = order[1];
            string[] addresses = target.LoginAddresses(order);
            Ok(addresses.Length == 1 && addresses[0] == order[1], "Код уходит только по ответившему адресу");
            Ok(target.LoginAddresses(new string[] {order[0]}).Length == 0, "Смена адреса требует новой проверки");

            Console.WriteLine("== вход паролем: POST /login, пароль только в теле");
            string t = Api.LoginPass(u, "Хозяин", Right, "123456", "Ноутбук ПРОВЕРКА", "fedcba9876543210fedcba9876543210");
            Got g = f.Last();
            Ok(t == Tok, "пропуск из Set-Cookie: " + (t == Tok ? "получен" : t));
            Ok(g != null && g.Line.StartsWith("POST /login ") && !g.Line.Contains("?"), "строка запроса: «" + (g == null ? "" : g.Line) + "»");
            Ok(g != null && !g.Head.Contains("верный") && !g.Head.Contains(Http.Enc(Right)) && !g.Head.Contains("Хозяин") && !g.Head.Contains(Http.Enc("Хозяин")),
               "в строке запроса и заголовках нет ни пароля, ни логина");
            Ok(g != null && g.Head.ToLowerInvariant().Contains("content-type: application/x-www-form-urlencoded"), "тело — форма");
            Ok(g != null && F(g, "u") == "Хозяин" && F(g, "p") == Right && F(g, "pin") == "123456" && F(g, "n") == "Ноутбук ПРОВЕРКА"
               && F(g, "t") == "fedcba9876543210fedcba9876543210", "в теле u, p, pin, n, t: " + (g == null ? "" : string.Join(",", g.Form.Keys)));
            Ok(g != null && !g.Head.Contains("Cookie: t="), "прежний пропуск — в теле, не в Cookie");
            Api.LoginPass(u, "Хозяин", Right, null, "Ноутбук ПРОВЕРКА", null);
            g = f.Last();
            Ok(g != null && !g.Form.ContainsKey("pin") && !g.Form.ContainsKey("t"), "без кода и прежнего пропуска — полей pin и t нет: " + (g == null ? "" : string.Join(",", g.Form.Keys)));
            try { Api.LoginPass(u, "Хозяин", "неверный", null, "Ноутбук", null); Ok(false, "неверный пароль — AuthException"); }
            catch (AuthException e) { Ok(e.Message == "Неверный логин или пароль" && !e.Locked, "неверный пароль → AuthException «" + e.Message + "»"); }
        }

        Console.WriteLine("== через адрес с отпечатком (#k=): ключ сверяется до пароля");
        using (X509Certificate2 c1 = VpsTest.MakeCert("ryadom-parol-pc1"))
        using (X509Certificate2 c2 = VpsTest.MakeCert("ryadom-parol-pc2"))
        {
            string k1 = Url.KeyOf(c1.RawData), k2 = Url.KeyOf(c2.RawData);
            using (Fake f = new Fake(c1))
            {
                Url good = Url.Parse("https://127.0.0.1:" + f.Port + "/#k=" + k1), bad = Url.Parse("https://127.0.0.1:" + f.Port + "/#k=" + k2);
                f.AuthJson = "{\"mode\":\"pin\",\"home\":true,\"login\":\"password\"}";
                Api.AuthInfo ai = Api.Probe(good);
                Ok(ai.Login == "password" && !ai.Home, "через свой сервер нужен пароль даже при признаке домашней сети");
                string t = Api.LoginPass(good, "Хозяин", Right, null, "Ноутбук", null);
                Ok(t == Tok && f.Proof.Verified == 2, "подписи /auth и /login верны, пропуск получен");
                int before = f.Count, bytes = f.Proof.Received;
                try { Api.LoginPass(bad, "Хозяин", Right, null, "Ноутбук", null); Ok(false, "чужой отпечаток — отказ"); }
                catch (Exception e) { Ok(KeyMismatchException.In(e), "чужой отпечаток → " + (KeyMismatchException.In(e) ? "«ключ не совпал»" : e.GetType().Name + ": " + e.Message)); }
                f.WaitDone(3);
                Ok(f.Count == before && f.Proof.Received == bytes, "подставной ПК с чужим ключом не получил ни приветствия, ни пароля");
                f.Status = "401 Unauthorized";
                RejectProbe(good, "VPS без подтверждения доступа не запрашивает код");
                f.Status = "200 OK";
                f.AuthJson = "{\"mode\":\"totp\",\"home\":false,\"login\":\"code\"}";
                Ok(Api.Probe(good).Totp, "После восстановления VPS запрашивается аутентификатор");
            }
        }
    }

    static void E2e(string addr, string dir)
    {
        string user = Environment.GetEnvironmentVariable("RYADOM_TEST_U") ?? "";
        string pass = Environment.GetEnvironmentVariable("RYADOM_TEST_P") ?? "";
        string wrong = Environment.GetEnvironmentVariable("RYADOM_TEST_WRONG") ?? "";
        Url u = Url.Parse(addr);
        Api.AuthInfo ai = Api.Probe(u);
        Ok(ai.Login == "password" && !ai.Home, "ноутбук: /auth через трубу → Login=" + ai.Login + ", Home=" + ai.Home);
        string t = Api.LoginPass(u, user, pass, null, Api.DeviceName, null);
        Ok(t != null && t.Length == 32, "ноутбук: вход паролем через трубу → пропуск получен");
        Dictionary<string, object> st = null;
        try { st = Api.Stat(u, t); } catch (Exception e) { Console.WriteLine("       (" + e.GetType().Name + ")"); }
        Ok(st != null, "ноутбук: пропуск действует (/stat)");
        try { Api.LoginPass(u, user, wrong, null, Api.DeviceName, null); Ok(false, "ноутбук: неверный пароль — отказ"); }
        catch (AuthException) { Ok(true, "ноутбук: неверный пароль отклонён"); }
        string log = Path.Combine(dir, "view.log");
        string zh = File.Exists(log) ? File.ReadAllText(log, Encoding.UTF8) : "";
        Ok(!zh.Contains(pass) && !zh.Contains(wrong), "в журнале ноутбука пароля нет");
    }

    static string F(Got g, string k) { string v; return g.Form.TryGetValue(k, out v) ? v : null; }

    sealed class Got
    {
        public string Line = "", Head = "", Body = "";
        public readonly Dictionary<string, string> Form = new Dictionary<string, string>();
    }

    /// Подставной ПК: /auth — заданный JSON, POST /login с «верным» паролем — пропуск, иначе страница с ошибкой.
    sealed class Fake : IDisposable
    {
        readonly TcpListener l;
        readonly X509Certificate2 cert;
        readonly List<Got> got = new List<Got>();
        public readonly VpsTest Proof;
        int done;
        public volatile string AuthJson = "{}";
        public volatile string Status = "200 OK";
        public readonly int Port;

        public Fake(X509Certificate2 c)
        {
            cert = c;
            if (cert != null) Proof = new VpsTest(cert, VpsTest.Reply.Normal);
            l = new TcpListener(IPAddress.Loopback, 0);
            l.Start();
            Port = ((IPEndPoint)l.LocalEndpoint).Port;
            Thread t = new Thread(Loop);
            t.IsBackground = true;
            t.Start();
        }

        public int Count { get { lock (got) return got.Count; } }
        public Got Last() { lock (got) return got.Count == 0 ? null : got[got.Count - 1]; }

        void Loop()
        {
            while (true)
            {
                TcpClient c;
                try { c = l.AcceptTcpClient(); } catch { return; }
                Thread t = new Thread(delegate() { Serve(c); });
                t.IsBackground = true;
                t.Start();
            }
        }

        void Serve(TcpClient c)
        {
            try
            {
                using (c)
                using (Stream s = cert == null ? (Stream)c.GetStream() : new SslStream(c.GetStream(), false))
                {
                    c.ReceiveTimeout = c.SendTimeout = 5000;
                    if (cert != null)
                    {
                        ((SslStream)s).AuthenticateAsServer(cert, false, SslProtocols.Tls12, false);
                        if (!Proof.Accept(s, c.Client)) return;
                    }
                    MemoryStream h = new MemoryStream();
                    int st = 0;
                    while (st < 2)
                    {
                        int ch = s.ReadByte();
                        if (ch < 0) return;
                        h.WriteByte((byte)ch);
                        st = ch == '\n' ? st + 1 : (ch == '\r' ? st : 0);
                    }
                    Got g = new Got();
                    g.Head = Encoding.UTF8.GetString(h.ToArray());
                    g.Line = g.Head.Split('\n')[0].Trim();
                    int len = 0;
                    foreach (string ln in g.Head.Split('\n'))
                        if (ln.ToLowerInvariant().StartsWith("content-length:")) int.TryParse(ln.Substring(15).Trim(), out len);
                    byte[] b = new byte[len];
                    int n = 0;
                    while (n < len) { int k = s.Read(b, n, len - n); if (k <= 0) break; n += k; }
                    g.Body = Encoding.UTF8.GetString(b, 0, n);
                    foreach (string kv in g.Body.Split('&'))
                    {
                        int e = kv.IndexOf('=');
                        if (e > 0) g.Form[kv.Substring(0, e)] = Uri.UnescapeDataString(kv.Substring(e + 1).Replace("+", " "));
                    }
                    lock (got) got.Add(g);
                    string[] p = g.Line.Split(' ');
                    string path = p.Length > 1 ? p[1] : "";
                    string resp;
                    if (path == "/auth")
                    {
                        byte[] j = Encoding.UTF8.GetBytes(AuthJson);
                        resp = "HTTP/1.1 " + Status + "\r\nContent-Type: application/json\r\nContent-Length: " + j.Length + "\r\nConnection: close\r\n\r\n" + AuthJson;
                    }
                    else if (path == "/login" && g.Line.StartsWith("POST ") && F(g, "p") == Right)
                        resp = "HTTP/1.1 302 Found\r\nLocation: /\r\nSet-Cookie: t=" + Tok + "; Path=/; HttpOnly\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                    else
                    {
                        string html = "<!doctype html><title>Вход</title><div class='e'>Неверный логин или пароль</div>";
                        resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + Encoding.UTF8.GetByteCount(html) +
                               "\r\nConnection: close\r\n\r\n" + html;
                    }
                    byte[] rb = Encoding.UTF8.GetBytes(resp);
                    s.Write(rb, 0, rb.Length);
                    s.Flush();
                }
            }
            catch { }
            finally { Interlocked.Increment(ref done); }
        }

        public void WaitDone(int count)
        {
            long end = Clock.Ms + 5000;
            while (Thread.VolatileRead(ref done) < count && Clock.Ms < end) Thread.Sleep(10);
            if (Thread.VolatileRead(ref done) < count) throw new IOException("имитатор не завершил проверку");
        }

        public void Dispose() { try { l.Stop(); } catch { } }
    }
}
