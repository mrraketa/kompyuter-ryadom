// Проверка закрепления ключа ПК в программе для ноутбука (vps/PROTOKOL.md, «Отпечаток ключа»):
// адрес своего сервера «https://<IP>/#k=<отпечаток>» — и программа верит только ключу с этим
// отпечатком (SHA-256 от DER SubjectPublicKeyInfo, base64url без «=»), а не цепочке сертификатов.
// Всё на петле, сеть и ПК не нужны. Те же случаи, что у телефона (ryadom-android\test\...\PinCheck.java):
//  - отпечаток совпадает с эталоном, посчитанным openssl (два зашитых сертификата, RSA и EC);
//  - разбор #k= в адресе, запись компьютера (Relay), порядок адресов дом → свой сервер → прочие;
//  - TLS-сервер на 127.0.0.1 проверяет подпись на каждом HTTP и WS, включая одновременные открытия,
//    обрыв, медленный ответ и отказ после подписи не дают перейти к старому протоколу,
//    с отпечатком второго — отказ «ключ не совпал» до первого байта запроса и строка в журнал,
//    без отпечатка к самоподписанному — отказ обычной проверкой.
// Собирается тем же csc вместе с ryadom.cs (точка входа — этот класс): test\pincheck.bat.

using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

static class PinCheck
{
    static int fails;

    static void Ok(bool c, string what)
    {
        Console.WriteLine((c ? "  ДА   " : "  НЕТ  ") + what);
        if (!c) fails++;
    }

    // Эталоны — те же, что у телефона: сертификаты сделаны openssl (req -x509), отпечатки посчитаны
    // в Git Bash: openssl x509 -pubkey -noout | openssl pkey -pubin -outform DER |
    // openssl dgst -sha256 -binary | base64 → base64url без «=».
    const string RsaPem =
        "MIIDJjCCAg6gAwIBAgIUA55jwMXnGSPDXkhUY/i1sE0Ez6wwDQYJKoZIhvcNAQEL" +
        "BQAwGjEYMBYGA1UEAwwPcnlhZG9tLXRlc3QtcnNhMB4XDTI2MTEyMzIzNDIwOFoX" +
        "DTM2MTEyMDIzNDIwOFowGjEYMBYGA1UEAwwPcnlhZG9tLXRlc3QtcnNhMIIBIjAN" +
        "BgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAz2VJ/ckvK9EED0t//pGgT3QzAxoC" +
        "W6ZPphMp1wyEeni3K3QoepBApdPQs8DXFWiffqrYdB/7xDSHjZTTzo9d4c/icRBG" +
        "wJ8CSLaAGDIBY0wCvOq/zJvMcLT0zFZutE0S/bxA0liGlbzLfor5BmB4KkLQZ83J" +
        "pV5j2ZnGuvH1uexeRR/fgZz9aIyRh8tqYyc7sYDAUpqTvMiZZyssbQDVTiG6YGtF" +
        "NSDjbmWHga/9oj19Yj90aZq5wr4dfy8jym3AUvSV6dMNHhQgzc+T+W7qBWbZWTzy" +
        "3AevKHPPjrEyuomE0z8RelbXpmyFq7qLu89q+lN/JHX014pyn42honyxUQIDAQAB" +
        "o2QwYjAdBgNVHQ4EFgQUKkvo732U9UAIRbjZZz65TcP0smYwHwYDVR0jBBgwFoAU" +
        "Kkvo732U9UAIRbjZZz65TcP0smYwDwYDVR0TAQH/BAUwAwEB/zAPBgNVHREECDAG" +
        "hwTLAHEHMA0GCSqGSIb3DQEBCwUAA4IBAQCgZSCwcpl7u2+s4tP3CcIBPx9mwkLW" +
        "JnctkOX4MKIAUkpzeBQrPNUYtOpWL1MEPRQYK8BZCJjvnQy6Ju8WISwTs38Na6PG" +
        "CXO7gwGpVfipCfNtP/9Eu23Sry/gG97Bv/77oz1jPqu1Jf/bsjvUXGLSS97JvM9w" +
        "CJY//J0n+s/6Tujav4kxTd3Qzf9bmf+38Y5r2yAireD+TQ6pswlnrT6GmypDk5bt" +
        "lrqyiyO/gF78fJgkU0V/xnQhgZ8Nzw/ikR6SkKh4W5hwPImOBOkVxPWqZnxCqE5I" +
        "hp+UWWMPSSu4JHpgK1MWoY9rW6ObrpvgKCJIynqGi2toJHwqACIlXWT4";
    const string RsaKey = "_Jy-QtG2R9P70ydD6FbPCG0I0GWS3zyMuPawn-Pj1vM";
    const string EcPem =
        "MIIBhzCCAS2gAwIBAgIUVExGHMEvPk9V7sDp92v7fHRomwIwCgYIKoZIzj0EAwIw" +
        "GTEXMBUGA1UEAwwOcnlhZG9tLXRlc3QtZWMwHhcNMjYxMTIzMjM0MjA4WhcNMzYx" +
        "MTIwMjM0MjA4WjAZMRcwFQYDVQQDDA5yeWFkb20tdGVzdC1lYzBZMBMGByqGSM49" +
        "AgEGCCqGSM49AwEHA0IABCVRHNs4ucwRNgNyBYbsmrPeRq+B/0HrEvwqsf3TPURO" +
        "XEbq7zZ5ddp+/YDq6Z9RSURvIUbZ0rVohfGdHiuUJjKjUzBRMB0GA1UdDgQWBBRt" +
        "SOjNDC9WGZERP1S0H0mr+xFAkDAfBgNVHSMEGDAWgBRtSOjNDC9WGZERP1S0H0mr" +
        "+xFAkDAPBgNVHRMBAf8EBTADAQH/MAoGCCqGSM49BAMCA0gAMEUCIQD0x2lehGSd" +
        "d9vlJl9KHh7/uvT5khTXzRziDbdMTb+6uwIgT2/PP/l5p0IJVTUzqCcwpapKaVp+" +
        "MD3qu3dam2GrACk=";
    const string EcKey = "HMvftzbT5CGn_nG9c_8cPTwky7IlB94eMxkdGZ27GtI";
    const string Tok = "0123456789abcdef";

    static int Main(string[] a)
    {
        Console.OutputEncoding = Encoding.UTF8;
        string dir = Path.Combine(Path.GetTempPath(), "ryadom-pincheck-" + Guid.NewGuid().ToString("N").Substring(0, 8));
        Directory.CreateDirectory(dir);
        // Журнал программы (view.log) — во временную папку: его строку проверка читает.
        Program.NoteDir = dir;
        try { Run(dir); }
        catch (Exception e) { Ok(false, "сбой самой проверки: " + e); }
        finally { try { Directory.Delete(dir, true); } catch { } }
        Console.WriteLine(fails == 0 ? "ИТОГ: всё сошлось" : "ИТОГ: не сошлось " + fails);
        return fails == 0 ? 0 : 1;
    }

    static void Run(string dir)
    {
        Console.WriteLine("== отпечаток: эталон openssl (зашитые сертификаты)");
        string rsa = Try(delegate { return Url.KeyOf(Convert.FromBase64String(RsaPem)); });
        Ok(rsa == RsaKey, "RSA 2048: " + rsa + " = openssl " + RsaKey);
        string ec = Try(delegate { return Url.KeyOf(Convert.FromBase64String(EcPem)); });
        Ok(ec == EcKey, "EC P-256: " + ec + " = openssl " + EcKey);
        try { Url.KeyOf(new byte[] { 0x30, 0x03, 0x02, 0x01, 0x01 }); Ok(false, "не сертификат — ошибка, а не отпечаток"); }
        catch (IOException e) { Ok(true, "не сертификат — ошибка, а не отпечаток (" + e.Message + ")"); }

        Console.WriteLine("== разбор адреса с #k=");
        Parsing(RsaKey);

        Console.WriteLine("== два свежих самоподписанных ключа");
        using (X509Certificate2 c1 = VpsTest.MakeCert("ryadom-test-pc1"))
        using (X509Certificate2 c2 = VpsTest.MakeCert("ryadom-test-pc2"))
        {
            string k1 = Try(delegate { return Url.KeyOf(c1.RawData); }), k2 = Try(delegate { return Url.KeyOf(c2.RawData); });
            Ok(k1 != null && k2 != null && k1 != k2, "отпечатки разные");
            Keys(c1, c2);
            Tls(dir, c1, k1, k2);
            Reject(c1, VpsTest.Reply.Short);
            Reject(c1, VpsTest.Reply.Slow);
            Reject(c1, VpsTest.Reply.Refuse);
        }
    }

    static void Parsing(string fp)
    {
        Url u = Parse("https://203.0.113.7/#k=" + fp);
        Ok(u != null && u.Tls && u.Host == "203.0.113.7" && u.Port == 443 && u.Key == fp,
           "https://203.0.113.7/#k=… → https, 203.0.113.7, 443, отпечаток на месте");
        if (u == null) return;
        Ok(u.ToString() == "https://203.0.113.7#k=" + fp, "запись: " + u);
        Ok(u.HostHeader() == "203.0.113.7" && u.Short() == "203.0.113.7", "в Host и человеку — без отпечатка");
        Ok(u.Equals(Parse(u.ToString())), "записанный адрес читается обратно тем же");
        Ok(!u.Equals(Parse("https://203.0.113.7")), "с отпечатком и без — разные адреса");
        Url u2 = Parse("https://203.0.113.7:8443/?a=1#x=2&k=" + fp);
        Url shared = Parse("https://203.0.113.7:7443/#k=" + fp);
        Ok(shared != null && shared.Tls && shared.Port == 7443 && shared.Key == fp && shared.HostHeader() == "203.0.113.7:7443"
            && shared.Equals(Parse(shared.ToString())), "Общий порт VPS и отпечаток сохраняются");
        Ok(u2 != null && u2.Port == 8443 && u2.Key == fp, "порт и путь перед #, k= не первым: " + u2);
        Url u3 = Parse("203.0.113.7#k=" + fp);
        Ok(u3 != null && u3.Tls && u3.Port == 443 && u3.Key == fp, "без схемы, но с отпечатком — https: " + u3);
        Url u4 = Parse("HTTPS://203.0.113.7/#k=" + fp);
        Ok(u4 != null && u4.Key == fp, "регистр отпечатка не трогается (схема заглавными)");
        Url k = Parse("https://pc.example.net/");
        Ok(k != null && k.Key.Length == 0, "KeenDNS без отпечатка — Key пуст (обычная проверка)");
        Url kt = Parse("https://pc.example.net/#top");
        Ok(kt != null && kt.Key.Length == 0, "фрагмент без k= — не отпечаток");
        Bad("https://203.0.113.7/#k=abc", "короткий отпечаток");
        Bad("https://203.0.113.7/#k=" + fp.Substring(1) + "!", "чужие знаки в отпечатке");
        Bad("http://203.0.113.7/#k=" + fp, "отпечаток к http (без шифрования)");

        Console.WriteLine("== запись компьютера: адрес своего сервера с отпечатком");
        Pc p = new Pc("ПК", "http://192.168.1.5:8787", "https://pc.example.net", "");
        p.Relay = Pc.Norm("https://203.0.113.7/#k=" + fp);
        bool ns;
        Pc q = Pc.FromMap(Js.Obj(Js.Write(p.ToMap())), out ns);
        Ok(q.Relay == "https://203.0.113.7#k=" + fp, "сохранился и прочитался: " + q.Relay);
        List<Url> ord = q.Order("http://192.168.1.5:8787");
        Ok(ord.Count == 3 && !ord[0].Tls && ord[1].Key == fp && ord[2].Host == "pc.example.net",
           "порядок: дом → свой сервер → прочие: " + string.Join(", ", ord));
        Ok(q.Order(null).Count == 2 && q.Order(null)[0].Key == fp, "не дома — сначала свой сервер");
        Ok(q.Same("", "", "https://203.0.113.7/#k=" + fp), "тот же компьютер по адресу своего сервера");
        Ok(!q.Same("", "", "https://203.0.113.7/#k=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"), "тот же адрес с другим ключом — не он");
        q.Home = "https://203.0.113.7:443/";
        Ok(q.Order(null).Count == 1 && q.Order(null)[0].Key == fp, "без повтора на тот же сервер без отпечатка");
        Ok(Pc.OtherAddress("http://203.0.113.7:443", q.Relay) == "", "по тому же адресу нельзя перейти на HTTP");
        Ok(Pc.OtherAddress("https://203.0.113.7:8443", q.Relay) != "", "отдельный порт остаётся доступен");
        q.Relay = "203.0.113.7#k=abc";
        Ok(q.Order(null).Count == 0, "повреждённый отпечаток не разрешает повтор без проверки");
        Pc old = Pc.FromMap(Js.Obj("{\"name\":\"Старый\",\"lan\":\"http://192.168.1.5:8787\"}"), out ns);
        Ok(old.Relay.Length == 0 && old.Order("http://192.168.1.5:8787").Count == 1, "прежняя запись без relay читается как раньше");
    }

    static void Keys(X509Certificate2 a, X509Certificate2 b)
    {
        Console.WriteLine("== одновременный первый вход и ключи разных ПК");
        using (Server first = new Server(a))
        using (Server again = new Server(a))
        using (Server other = new Server(b))
        {
            Url one = first.Address, two = again.Address;
            Task<Resp> left = Task.Factory.StartNew(delegate { return Http.Get(one, "/stat", Tok, 5000); });
            Task<Resp> right = Task.Factory.StartNew(delegate { return Http.Get(two, "/stat", Tok, 5000); });
            Task.WaitAll(left, right);
            Ok(left.Result.Code == 200 && right.Result.Code == 200 && VpsTest.Same(first.Proof.Modulus, again.Proof.Modulus),
               "один отпечаток на двух портах — один ключ приложения");
            Resp r = Http.Get(other.Address, "/stat", Tok, 5000);
            Ok(r.Code == 200 && other.Proof.Verified == 1 && !VpsTest.Same(first.Proof.Modulus, other.Proof.Modulus),
               "у другого ПК свой ключ приложения");
        }
    }

    static void Reject(X509Certificate2 cert, VpsTest.Reply reply)
    {
        using (Server pc = new Server(cert, reply))
        {
            bool slow = reply == VpsTest.Reply.Slow;
            string what = slow ? "ответ по байту" : reply == VpsTest.Reply.Short ? "обрыв на 31 байте" : "отказ после подписи";
            long start = Clock.Ms;
            bool rejected = false;
            try { Http.Get(pc.Address, "/stat", Tok, slow ? 1200 : 5000); }
            catch (IOException) { rejected = true; }
            catch (SocketException) { rejected = true; }
            catch (ObjectDisposedException) { rejected = true; }
            long elapsed = Clock.Ms - start;
            pc.WaitDone(1, 5500);
            int proofs = reply == VpsTest.Reply.Refuse ? 1 : 0;
            Ok(rejected && pc.Done == 1 && pc.Requests == 0 && pc.Proof.Verified == proofs &&
               pc.Proof.Received == 8 + 512 * proofs && (!slow || (elapsed >= 1000 && elapsed < 4000)),
               what + " — соединение закрыто без повтора (" + elapsed + " мс)");
        }
    }

    static void Tls(string dir, X509Certificate2 c1, string k1, string k2)
    {
        using (Server pc = new Server(c1))
        {
            string bas = "https://127.0.0.1:" + pc.Port;
            Url good = Parse(bas + "/#k=" + k1), bad = Parse(bas + "/#k=" + k2), none = Parse(bas);
            if (good == null || bad == null || none == null) { Ok(false, "адреса проверки не разобрались"); return; }

            Console.WriteLine("== ПК с первым ключом, отпечаток верный");
            Resp r = Must("GET /stat", delegate { return Http.Get(good, "/stat", Tok, 5000); });
            if (r != null) Ok(r.Code == 200 && r.Text().Contains("ok"), "GET /stat → " + r.Code + " " + r.Text().Trim() + " (путь: " + Net.Via + ")");
            Ws w = Must("WebSocket /wsv", delegate { return Ws.Open(good, "/wsv?v=h264", Tok, 5000); });
            Ok(w != null, "WebSocket /wsv открылся (101)");
            if (w != null) w.Close();
            r = Must("POST /diag", delegate { return Http.Post(good, "/diag?d=test", Tok, new byte[] { 1 }, 5000); });
            if (r != null) Ok(r.Code == 204, "POST /diag → " + r.Code);
            string token = Must("вход по коду", delegate { return Api.Login(good, "123456", "Проверка", null); });
            Ok(token == Tok && Api.Name(good, token) == "Тест", "вход по коду и имя ПК из одного заголовка страницы");
            pc.WaitDone(5, 3000);
            Ok(pc.Requests == 5 && pc.Proof.Verified == 5 && pc.Proof.Received == 5 * (8 + 512),
               "пять запросов, у каждого своя верная подпись, ключ приложения один");

            Console.WriteLine("== отпечаток второго ключа");
            int req0 = pc.Requests, bytes0 = pc.AppBytes, done0 = pc.Done, hs0 = pc.Handshakes;
            Mismatch("GET /stat", delegate { Http.Get(bad, "/stat", Tok, 5000); });
            Mismatch("Api.Login — код", delegate { Api.Login(bad, "123456", "Проверка", Tok); });
            Mismatch("Api.Probe (/auth)", delegate { Api.Probe(bad); });
            Mismatch("WebSocket /ws (ввод)", delegate { Ws.Open(bad, "/ws", Tok, 5000); });
            Mismatch("WebSocket /wsa (звук)", delegate { Ws.Open(bad, "/wsa", Tok, 5000); });
            Mismatch("POST /diag", delegate { Http.Post(bad, "/diag?d=x", Tok, new byte[] { 1 }, 5000); });
            Mismatch("обновление (Upd.Fetch)", delegate { Upd.Fetch(bad, Tok); });
            pc.WaitDone(done0 + 7, 5000);
            Ok(pc.Requests == req0 && pc.AppBytes == bytes0,
               "сервер не получил ни байта запроса: запросов " + (pc.Requests - req0) + ", байт " + (pc.AppBytes - bytes0));
            // В .NET Framework сертификат сверяется сразу после рукопожатия SChannel (у телефона —
            // внутри него), поэтому сервер может успеть счесть рукопожатие завершённым. Важно
            // другое — строкой выше: ни байта запроса (пропуск, код) он не получил.
            Ok(pc.Done - done0 >= 7, "соединения были (" + (pc.Done - done0) + "); рукопожатий у сервера завершилось "
               + (pc.Handshakes - hs0) + " — клиент закрыл их, не отправив запроса");
            string plain = null;
            try { Http.Get(bad, "/stat", Tok, 5000); } catch (Exception e) { plain = Link.Plain(e); }
            Ok(plain == KeyMismatchException.Text, "плашка просмотра: «" + plain + "»");
            string log = Path.Combine(dir, "view.log");
            string zh = File.Exists(log) ? File.ReadAllText(log, Encoding.UTF8) : "";
            Ok(zh.ToLowerInvariant().Contains("ключ компьютера не совпал"), "запись в журнале: " + LastLine(zh, "ключ"));
            Ok(!zh.Contains(Tok) && !zh.Contains(k1) && !zh.Contains(k2), "пропуска и отпечатков в журнале нет");

            Console.WriteLine("== без отпечатка к самоподписанному: " + none);
            pc.WaitDone(done0 + 8, 5000);
            int req1 = pc.Requests, done1 = pc.Done, bytes1 = pc.AppBytes;
            try { Http.Get(none, "/stat", Tok, 5000); Ok(false, "отказ"); }
            catch (Exception e)
            {
                Ok(!KeyMismatchException.In(e), "отказ обычной проверкой сертификата (" + e.GetType().Name + ": " + e.Message + ")");
            }
            pc.WaitDone(done1 + 1, 2000);
            Ok(pc.Done > done1 && pc.Requests == req1 && pc.AppBytes == bytes1, "и тут ни одного байта запроса");
        }
    }

    // ---------- мелочи ----------

    delegate T Fn<T>();
    delegate void Act();

    static string Try(Fn<string> f)
    {
        try { return f(); } catch (Exception e) { Console.WriteLine("       (" + e.GetType().Name + ": " + e.Message + ")"); return null; }
    }

    static T Must<T>(string what, Fn<T> f) where T : class
    {
        try { return f(); } catch (Exception e) { Ok(false, what + ": " + e.GetType().Name + ": " + e.Message); return null; }
    }

    static Url Parse(string s)
    {
        try { return Url.Parse(s); } catch (Exception e) { Console.WriteLine("       (" + s + ": " + e.Message + ")"); return null; }
    }

    static void Bad(string s, string what)
    {
        try { Url.Parse(s); Ok(false, what + " — отвергнут"); }
        catch (IOException e) { Ok(true, what + " — отвергнут (" + e.Message + ")"); }
    }

    static void Mismatch(string what, Act f)
    {
        try { f(); Ok(false, what + ": отказ"); }
        catch (Exception e)
        {
            if (KeyMismatchException.In(e)) Ok(true, what + ": отказ — «" + Link.Plain(e) + "»");
            else Ok(false, what + ": отказ, но не «ключ не совпал»: " + e.GetType().Name + ": " + e.Message);
        }
    }

    static string LastLine(string s, string word)
    {
        string hit = "";
        foreach (string l in s.Split('\n')) if (l.ToLowerInvariant().Contains(word)) hit = l.Trim();
        return hit.Length > 160 ? hit.Substring(0, 160) + "…" : hit;
    }

    /// Подставной ПК: TLS на петле с ключом cert. На каждое соединение — рукопожатие,
    /// проверка приложения и обычный запрос без промежуточного ответа. Считает
    /// соединения, удачные рукопожатия, запросы и байты прикладных данных.
    sealed class Server : IDisposable
    {
        readonly TcpListener l;
        readonly X509Certificate2 cert;
        public readonly int Port;
        public readonly VpsTest Proof;
        public readonly Url Address;
        int requests, appBytes, done, handshakes;
        public int Requests { get { return Thread.VolatileRead(ref requests); } }
        public int AppBytes { get { return Thread.VolatileRead(ref appBytes) + Proof.Received; } }
        public int Done { get { return Thread.VolatileRead(ref done); } }
        public int Handshakes { get { return Thread.VolatileRead(ref handshakes); } }

        public Server(X509Certificate2 c, VpsTest.Reply reply = VpsTest.Reply.Normal)
        {
            cert = c;
            Proof = new VpsTest(c, reply);
            l = new TcpListener(IPAddress.Loopback, 0);
            l.Start();
            Port = ((IPEndPoint)l.LocalEndpoint).Port;
            Address = Url.Parse("https://127.0.0.1:" + Port + "/#k=" + Url.KeyOf(c.RawData));
            Thread t = new Thread(Loop);
            t.IsBackground = true;
            t.Start();
        }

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
                using (SslStream ss = new SslStream(c.GetStream(), false))
                {
                    c.ReceiveTimeout = c.SendTimeout = 5000;
                    try { ss.AuthenticateAsServer(cert, false, (SslProtocols)(3072 | 768), false); }
                    catch { return; }
                    Interlocked.Increment(ref handshakes);
                    if (!Proof.Accept(ss, c.Client)) return;
                    StringBuilder head = new StringBuilder();
                    int b;
                    while ((b = ss.ReadByte()) >= 0)
                    {
                        Interlocked.Increment(ref appBytes);
                        head.Append((char)b);
                        if (head.Length > 16384) return;
                        if (head.Length >= 4 && head.ToString(head.Length - 4, 4) == "\r\n\r\n") break;
                    }
                    string h = head.ToString(), resp;
                    if (!h.EndsWith("\r\n\r\n") || !(h.StartsWith("GET /") || h.StartsWith("POST /"))) return;
                    Interlocked.Increment(ref requests);
                    if (h.ToLowerInvariant().Contains("upgrade: websocket"))
                    {
                        string key = "";
                        foreach (string ln in h.Split(new string[] { "\r\n" }, StringSplitOptions.None))
                            if (ln.ToLowerInvariant().StartsWith("sec-websocket-key:")) key = ln.Substring(18).Trim();
                        string acc;
                        using (SHA1 sha = SHA1.Create())
                            acc = Convert.ToBase64String(sha.ComputeHash(Encoding.ASCII.GetBytes(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")));
                        resp = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + acc + "\r\n\r\n";
                    }
                    else if (h.StartsWith("POST /diag"))
                    {
                        if (ss.ReadByte() != 1) return;
                        resp = "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n";
                    }
                    else if (h.StartsWith("GET /?pin=123456"))
                        resp = "HTTP/1.1 302 Found\r\nLocation: /\r\nSet-Cookie: t=" + Tok + "; Path=/\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                    else if (h.StartsWith("GET / ") && h.Contains("\r\nCookie: t=" + Tok + "\r\n"))
                    {
                        string title = "<title>Тест</title>";
                        resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: " + Encoding.UTF8.GetByteCount(title) +
                               "\r\nConnection: close\r\n\r\n" + title;
                    }
                    else resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 8\r\nConnection: close\r\n\r\n{\"ok\":1}";
                    byte[] rb = Encoding.UTF8.GetBytes(resp);
                    ss.Write(rb, 0, rb.Length);
                    ss.Flush();
                }
            }
            catch { }
            finally { Interlocked.Increment(ref done); }
        }

        public void WaitDone(int n, int ms)
        {
            long end = Clock.Ms + ms;
            while (Done < n && Clock.Ms < end) Thread.Sleep(20);
        }

        public void Dispose() { try { l.Stop(); } catch { } }
    }
}
