"""Windows, Python 3.10+. Настоящие TLS и приложение, вместо Telegram локальный имитатор."""
import asyncio
import http.server
import json
import os
from pathlib import Path
import queue
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import secrets

root = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(root / "vps"))
import relay
import relay_test
from watch_test import Telegram

inbox = queue.Queue()
outbox = queue.Queue()

class Mock(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        u = urllib.parse.urlsplit(self.path)
        method = u.path.rsplit("/",1)[-1]
        params = dict(urllib.parse.parse_qsl(u.query))
        result = True
        if method == "getUpdates":
            try:
                result = [inbox.get(timeout=.15)]
            except queue.Empty:
                result = []
        if method == "answerCallbackQuery":
            time.sleep(2.5)
        if method == "sendMessage":
            outbox.put(params)
        b = json.dumps(dict(ok=True, result=result)).encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(b)))
        try:
            self.end_headers()
            self.wfile.write(b)
        except OSError:
            pass

def build(d, port):
    src = (root / "app.cs").read_text("utf-8-sig")
    assert src.count("https://api.telegram.org/bot") >= 2
    src = src.replace("https://api.telegram.org/bot","http://127.0.0.1:%d/bot" % port)
    (d/"app.cs").write_text(src, encoding="utf-8-sig")
    fw = Path(os.environ["WINDIR"]) / "Microsoft.NET/Framework64/v4.0.30319"
    refs = "System System.Core System.Drawing System.Windows.Forms System.Security System.IO.Compression.FileSystem System.Web.Extensions System.ServiceProcess System.Xaml WPF/WindowsBase WPF/PresentationCore WPF/PresentationFramework".split()
    subprocess.run([str(fw/"csc.exe"), "/nologo", "/codepage:65001", "/main:BotCheck",
                    "/target:exe", "/out:BotCheck.exe", *("/r:"+str(fw/(r+".dll")) for r in refs),
                    "app.cs", str(Path(__file__).with_name("BotCheck.cs"))], cwd=d, check=True)

async def scenario(d, server, case):
    server.watch.api.bad = case == "reject"
    p = await asyncio.create_subprocess_exec(str(d/"BotCheck.exe"), case, cwd=d,
                  stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE)
    print("ПК стенда", p.pid, case)
    try:
        while True:
            line = await asyncio.wait_for(p.stdout.readline(), 32)
            if not line:
                break
            print(line.decode("utf-8","replace").strip())
            if line.strip() == b"READY":
                assert server.watch.data is not None
                chat = {"id":1, "type":"private"}
                m = {"chat":chat, "from":{"id":1}, "text":"/control"}
                server.watch.api.updates.append({"update_id":1,"message":m})
                answer = await asyncio.to_thread(outbox.get, True, 15)
                assert "Управление" in answer["text"]
                key = json.loads(answer["reply_markup"])["inline_keyboard"][1][1]["callback_data"]
                assert key.startswith("access:open:") and len(key.encode()) <= 64
                cb = {"from":{"id":1},"message":m,"data":"diag","id":"fixture"}
                start = time.monotonic()
                inbox.put({"update_id":2, "callback_query":cb})
                answer = await asyncio.to_thread(outbox.get, True, 4)
                elapsed = time.monotonic()-start
                print("diagnostics with delayed ACK %.3fs" % elapsed)
                assert "Диагностика" in answer["text"] and elapsed < 2
                inbox.put({"update_id":2, "callback_query":cb})
                inbox.put({"update_id":3, "callback_query":dict(cb, **{"from":{"id":9}})})
                await asyncio.sleep(.7)
                assert outbox.empty()
                p.stdin.write(b"off\n")
                await p.stdin.drain()
        assert await p.wait() == 0
        assert not server.watch.data and not (d/"bot.json").exists()
    finally:
        if p.returncode is None:
            p.kill()
            await p.wait()

async def main(d):
    txt = d / "txt"
    txt.mkdir()
    key = "12345:" + secrets.token_hex(16)
    (txt/"bot.txt").write_text(key+"\n1\ntest\n")
    cfg = dict(relay.DEFAULTS, secret=secrets.token_hex(32), cert=relay_test.CERT,
               key=relay_test.KEY, listen=["127.0.0.1"], bad_delay=.01)
    server = relay.Relay(cfg)
    server.watch = relay.WatchBot(str(d), Telegram())
    await server.listen_shared(0, relay.tls_context(cfg))
    port = server.servers[0].getsockname()[1]
    (txt/"vps.txt").write_text("host=127.0.0.1\nport=%s\nclient_port=%s\npin=%s\nsecret=%s\n" %
                                (port, port, relay_test.PIN, cfg["secret"]))
    worker = asyncio.create_task(server.watch.run())
    try:
        await scenario(d, server, "reject")
        await scenario(d, server, "ok")
        if (txt/"start.txt").exists():
            assert key not in (txt/"start.txt").read_text("utf-8-sig")
    finally:
        for t in [worker, *server.acceptors]:
            t.cancel()
        for s in server.servers:
            s.close()

if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as temp, http.server.ThreadingHTTPServer(("127.0.0.1",0), Mock) as api:
        threading.Thread(target=api.serve_forever, daemon=True).start()
        try:
            relay_test.setUpModule()
            build(Path(temp), api.server_port)
            asyncio.run(main(Path(temp)))
        finally:
            api.shutdown()
            relay_test.tearDownModule()
