"""Проверка карточки 7. Временная копия Home, пробный TLS только на петле, без правок доверия Windows."""
from pathlib import Path
from datetime import datetime, timedelta, timezone
import ipaddress
import socket
import ssl
import subprocess
import tempfile
import threading

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID

root = Path(__file__).resolve().parents[3]
csc = Path(r"C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe")
preamble = r'''
using System;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading;
using Crypto = System.Security.Cryptography;
static class Core { public static bool Test, Shot; public static string TxtDir = Path.GetFullPath("txt"); }
static class Tk { public static int Now = 1000; }
static class Srv { public static bool Run = true; public static int Port = 8796; }
'''
fixture = r'''
    static string mode = "good";
    static IPAddress[] DemoAddresses(string name)
    {
        if (mode == "dns") throw new SocketException();
        if (mode == "ipv6") return new[]{IPAddress.IPv6Loopback};
        if (mode == "mixed") return new[]{IPAddress.Parse("8.8.8.8"),IPAddress.Loopback};
        return new[]{IPAddress.Parse("8.8.8.8")};
    }
    static string Visit(string url, string nonce)
    {
        if (mode == "cert" || mode == "dns" || mode == "ipv6" || mode == "mixed") return VisitLocal(url,nonce);
        if (mode == "timeout") return "timeout";
        if (mode != "empty") Observe(mode == "other" ? "other" : nonce);
        return mode == "bad-response" ? HttpIssue("HTTP/1.1 502 Bad Gateway") : "";
    }
    static int count;
    static void Verify(bool ok, string item)
    {
        if (!ok) throw new Exception(item);
        count++;
    }
    static void Main()
    {
        const string url = "https://dom.example.org/";
        const string old = "https://before.example.org/";
        const string newer = "https://new.example.org/";
        foreach (string bad in new[] { "", "http://dom.example.org", "https://localhost", "https://localhost:443/",
            "https://foo.local", "https://127.0.0.1", "https://[::1]/", "https://10.10.10.10", "https://x.localhost",
            "https://a:b@dom.example.org/", "https://dom.example.org/#k=test", url + "hello", url + "?pin=x",
            "https://dom.example.org:999", "https://dom.example.org/../", "https://dom.example.org\r\nx-a: 1",
            "https://dom.example.org\\a", "https://dom.example.org//", "https://dom.example.org:443:443" })
            Verify(Normalize(bad) == "", "bad url");
        Verify(Normalize(" HTTPS://DOM.EXAMPLE.ORG:443/ ") == url, "normalized");
        foreach (string bad in new[] { "0.0.0.0", "10.0.0.1", "100.64.0.1", "100.127.255.254", "127.0.0.1",
            "169.254.1.1", "172.16.0.1", "172.31.255.254", "192.168.0.1", "192.0.2.1", "192.0.0.1", "192.88.99.0",
            "198.18.0.1", "198.19.0.1", "198.51.100.1", "203.0.113.8", "224.0.0.1", "240.0.0.1", "::1", "::ffff:127.0.0.1" })
            Verify(!PublicV4(IPAddress.Parse(bad)), "nonpublic");
        foreach (string good in new[] { "100.63.255.255", "100.128.0.1", "172.15.1.1", "172.32.1.1" })
            Verify(PublicV4(IPAddress.Parse(good)), "public boundary");
        Verify(NetworkIssue(WebExceptionStatus.NameResolutionFailure).Contains("DNS"),"auto DNS");
        Verify(NetworkIssue(WebExceptionStatus.TrustFailure).Contains("сертификат"),"auto TLS");
        Verify(NetworkIssue(WebExceptionStatus.SecureChannelFailure).Contains("HTTPS"),"auto handshake");
        Verify(NetworkIssue(WebExceptionStatus.ConnectFailure).Contains("443"),"auto port");
        Verify(NetworkIssue(WebExceptionStatus.Timeout).Contains("вовремя"),"auto timeout");
        Verify(NetworkIssue(WebExceptionStatus.UnknownError)=="","auto unknown");
        bool blocked, suggest;
        foreach (string bad in new[]{"-1.1.1.1","192.168.1.1","10.0.0.1","172.31.0.1","100.64.0.0","100.127.255.255",
              "127.0.0.1","0.0.0.0","8.8.8","888.8.8.8","8.8.8.8:443","008.8.8.8","a.b.c.d","::1","1.1.1.1/32","169.254.0.1"})
            Verify(WanHint(bad,out blocked,out suggest).Length>0 && blocked,"wan " + bad);
        Verify(WanHint("",out blocked,out suggest).Length>0 && !blocked,"optional");
        Verify(WanHint(" 100.64.2.3 ",out blocked,out suggest).Contains("CGNAT") && blocked && suggest,"carrier NAT");
        Verify(WanHint("172.16.0.1",out blocked,out suggest).Contains("Частный") && blocked && suggest,"private");
        foreach (string ip in new[]{"100.63.255.255","100.128.0.1","172.15.1.1","172.32.1.1"," 8.8.8.8 "})
            Verify(WanHint(ip,out blocked,out suggest).Contains("Похож") && !blocked && !suggest,"public " + ip);
        foreach(string line in new[] {"HTTP/1.0 204 No Content","HTTP/1.1 204 "})
            Verify(HttpIssue(line)=="","ok status");
        foreach(string line in new[] {"HTTP/1.1 200 OK","HTTP/1.1 2040 BAD","x","HTTP/1.0 404 Not Found","HTTP/1.1 301 secret"})
            Verify(HttpIssue(line)!="" && !HttpIssue(line).Contains("secret"),"http reject");
        foreach(string code in new[]{"301","302","307","308"})
            Verify(HttpIssue("HTTP/1.1 "+code+" Redirect").Contains("перенаправляет"),"redirect");
        foreach(string code in new[]{"401","403"})
            Verify(HttpIssue("HTTP/1.1 "+code+" Denied").Contains("Вход закрыт"),"denied");
        foreach(string code in new[]{"502","503","504"})
            Verify(HttpIssue("HTTP/1.1 "+code+" Error").Contains("8796"),"gateway port");
        Directory.CreateDirectory(Core.TxtDir);
        Core.Shot = true;
        Verify(Probe(url) != "" && SaveVerified(url) != "" && !File.Exists(File_), "shots");
        Core.Shot = false; Core.Test = true;
        Verify(Probe(url) != "", "stand");
        Core.Test = false;
        Srv.Run = false;
        Verify(Probe(url) != "", "closed");
        Srv.Run = true;
        Verify(SaveVerified(url) != "", "no check");
        Verify(Probe(old) == "" && !File.Exists(File_) && Url == "", "initial probe");
        Verify(SaveVerified(old) == "" && DiskAddress().Trim() == old && Url == old && Ok, "first save");
        Pending = "active";
        Observe(Pending);
        foreach (string bad in new[] { "dns", "mixed", "ipv6", "cert", "timeout", "other", "empty", "bad-response" })
        {
            mode = bad;
            string issue=Probe(url);
            if (mode == "cert") Verify(issue.Contains("сертификата"),"tls failure");
            if (mode == "mixed") Verify(issue.Contains("непубличный"),"mixed DNS");
            if (mode == "ipv6") Verify(issue.Contains("нет IPv4"),"no IPv4");
            if (mode == "dns") Verify(issue.Contains("DNS"),"lookup failure");
            if (mode == "other") Verify(issue.Contains("метка"),"wrong nonce");
            if (mode == "bad-response") Verify(issue.Contains("8796"),"exact port");
            Verify(issue != "" && SaveVerified(url) != "" && DiskAddress().Trim() == old
                && Url == old && Ok && Pending == "active" && Nonce == Pending, "unchanged " + bad);
        }
        mode = "good";
        Verify(Probe(url) == "" && Probe("bad")!="" && SaveVerified(url)!="", "failed retry invalidates old proof");
        Verify(Probe(url) == "" && SaveVerified(newer) != "" && DiskAddress().Trim() == old, "wrong target");
        Tk.Now += 121000;
        Verify(SaveVerified(url) != "" && Url == old, "expired");
        Verify(Probe(url) == "" && Url == old, "previous still active");
        File.WriteAllText(File_, newer);
        Verify(SaveVerified(url) != "" && DiskAddress() == newer, "concurrent edit");
        File.WriteAllText(File_, old);
        Verify(Probe(url) == "" && SaveVerified(url) == "" && Url == url && DiskAddress().Trim() == url, "explicit replacement");
        Verify(SaveVerified(url) != "", "single-use confirmation");
        Console.WriteLine("PASS white-IP " + count);
    }
'''


def test(work, port):
    source = (root/'app.cs').read_text(encoding='utf-8-sig')
    assert 'if (!c.Vps && parts[0] == "GET") Home.Observe(n);' in source
    source = source[source.index('static class Home\n{'):source.index('// ---------- Соединение клиента')].rstrip()
    # Валидация сертификата остаётся штатной. Копия обращается только к проверочному сокету.
    source = source.replace('Dns.GetHostAddresses(host)', 'DemoAddresses(host)')
    source = source.replace('static string Visit(', 'static string VisitLocal(')
    source = source.replace('tc.Connect(dst, 443);', f'tc.Connect(IPAddress.Loopback, {port});')
    # Обычный фоновый монитор действующего адреса на стенде никогда не запускаем.
    source = source[:source.index('    public static void Start()')] + '    public static void Start() {}\n' + fixture + '}'
    assert 'Dns.' not in source and 'WebRequest' not in source and f'tc.Connect(IPAddress.Loopback, {port})' in source and 'tc.Connect(dst' not in source
    (work/'Home.cs').write_text(preamble+source, encoding='utf-8-sig')
    subprocess.run([csc, '/nologo', '/target:exe', '/out:Home.exe', 'Home.cs'], cwd=work, check=True)
    subprocess.run([work/'Home.exe'], cwd=work, check=True, timeout=30)


def main():
    with tempfile.TemporaryDirectory(prefix='white-ip-') as td, socket.socket() as listener:
        work = Path(td)
        key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, 'dom.example.org')])
        now = datetime.now(timezone.utc)
        cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name)
                .public_key(key.public_key()).serial_number(x509.random_serial_number())
                .not_valid_before(now-timedelta(minutes=1)).not_valid_after(now+timedelta(hours=1))
                .add_extension(x509.SubjectAlternativeName([x509.DNSName('dom.example.org')]), False)
                .sign(key, hashes.SHA256()))
        pem = work/'fixture.pem'
        pem.write_bytes(cert.public_bytes(serialization.Encoding.PEM) +
                        key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                          serialization.NoEncryption()))
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(pem)
        listener.bind(('127.0.0.1', 0))
        listener.listen(1)
        listener.settimeout(20)
        result = []

        def router():
            raw, addr = listener.accept()
            assert ipaddress.ip_address(addr[0]).is_loopback
            with raw:
                raw.settimeout(10)
                try:
                    with ctx.wrap_socket(raw, server_side=True) as stream:
                        result.append('sent' if stream.recv(1) else 'closed')
                except (ssl.SSLError, ConnectionError):
                    result.append('closed')

        th = threading.Thread(target=router, daemon=True)
        th.start()
        test(work, listener.getsockname()[1])
        th.join(12)
        assert result == ['closed'], 'Неверный сертификат не остановил передачу метки'
        print('PASS TLS certificate rejected before HTTP')


if __name__ == '__main__':
    main()

