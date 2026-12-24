"""Личный кабинет располагается только на петле. В домашнюю сеть выходит только TLS гостя."""
import base64
import hashlib
import http.server
import ipaddress
import json
import os
from pathlib import Path
import secrets
import socket
import socketserver
import subprocess
import threading
import select

here=Path(__file__).resolve().parent

class LocalHTTP(http.server.ThreadingHTTPServer):
    allow_reuse_address=False
    def handle_error(self,*_): pass

class Page(http.server.BaseHTTPRequestHandler):
    def log_message(self,*_): pass
    def setup(self):
        super().setup()
        self.connection.settimeout(5)

    def reply(self,code,data=b"",kind="application/json"):
        self.send_response(code)
        self.send_header("Content-Type",kind+"; charset=utf-8")
        self.send_header("Content-Length",str(len(data)))
        self.send_header("Cache-Control","no-store")
        self.send_header("Referrer-Policy","no-referrer")
        self.send_header("X-Content-Type-Options","nosniff")
        self.send_header("Content-Security-Policy","default-src 'none'; img-src data:; connect-src 'self'; style-src 'unsafe-inline'; script-src 'nonce-"+self.server.nonce+"'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.headers.get("Host")!=self.server.host or self.path!="/":
            return self.reply(404)
        self.reply(200,self.server.page,"text/html")

    def do_POST(self):
        s=self.server
        if (self.headers.get("Host")!=s.host or self.headers.get("Origin")!="http://"+s.host
            or not secrets.compare_digest(self.headers.get("X-Session","").encode(),s.token.encode())
            or self.headers.get("Content-Length","0")!="0"):
            return self.reply(403)
        with s.guard:
            if self.path=="/wizard":
                if not s.ordered or not s.info:
                    return self.reply(409)
                s.show_wizard.set()
                return self.reply(204)
            if self.path=="/order":
                s.ordered=True
            elif self.path!="/status":
                return self.reply(404)
            result={"ordered":s.ordered,"ready":bool(s.info)}
            if s.ordered and s.info:
                result.update(s.info)
            self.reply(200,json.dumps(result).encode())

class Provider:
    def __init__(self):
        s=self.http=LocalHTTP(("127.0.0.1",0),Page)
        s.host="127.0.0.1:"+str(s.server_port)
        s.token=secrets.token_urlsafe(32)
        s.nonce=secrets.token_urlsafe(20)
        s.guard=threading.Lock()
        s.show_wizard=threading.Event()
        s.page=(here/"hosting.html").read_text(encoding="utf-8").replace("__NONCE__",s.nonce).encode()
        s.ordered=False
        s.info=None
        threading.Thread(target=s.serve_forever,daemon=True).start()

    def show(self):
        os.startfile("http://"+self.http.host+"/#"+self.http.token)

    def requested_wizard(self):
        if not self.http.show_wizard.is_set():
            return False
        self.http.show_wizard.clear()
        return True

    def publish(self,password,keys):
        fps={}
        for k in keys:
            alg,raw=k.split()
            fp=base64.b64encode(hashlib.sha256(base64.b64decode(raw)).digest()).decode().rstrip("=")
            fps[alg]="SHA256:"+fp
        with self.http.guard:
            self.http.info=dict(password=password,fps=dict(sorted(fps.items())),ip="127.0.0.1",port=22,login="ubuntu")

    def close(self):
        self.http.shutdown()
        self.http.server_close()
        self.http.info=None

def home_network():
    # Только активный физический адаптер частной домашней сети, без VPN.
    ps=r"""$ErrorActionPreference='Stop'
    $ids=@(Get-NetAdapter -Physical | Where-Object Status -eq 'Up' | Select-Object -ExpandProperty ifIndex)
    foreach($profile in Get-NetConnectionProfile -NetworkCategory Private -ErrorAction SilentlyContinue){
      if($profile.InterfaceIndex -notin $ids){continue}
      $cfg=Get-NetIPConfiguration -InterfaceIndex $profile.InterfaceIndex
      if(!$cfg.IPv4DefaultGateway){continue}
      foreach($ip in $cfg.IPv4Address){Write-Output ($ip.IPAddress+'/'+$ip.PrefixLength)}
    }"""
    exe=Path(os.environ["SystemRoot"])/"System32/WindowsPowerShell/v1.0/powershell.exe"
    output=subprocess.run([exe,"-NoProfile","-NonInteractive","-Command",ps],
        capture_output=True,timeout=20,check=True,creationflags=subprocess.CREATE_NO_WINDOW)
    result=[]
    for line in output.stdout.decode("ascii").splitlines():
        item=ipaddress.IPv4Interface(line.strip())
        if any(item.ip in ipaddress.ip_network(c) for c in ("192.168.0.0/16","10.0.0.0/8","172.16.0.0/12")) and 16<=item.network.prefixlen<=30:
            result.append(item)
    if len(result)!=1:
        raise RuntimeError("Нужна одна домашняя сеть")
    return result[0]

class Bridge(socketserver.ThreadingTCPServer):
    """Побайтовая пересылка TLS. Ни SSH, ни HTTP мастера здесь не обслуживаются."""
    daemon_threads=True
    def __init__(self,addr):
        self.network=addr.network
        self.stop=threading.Event()
        self.limit=threading.BoundedSemaphore(20)
        super().__init__((str(addr.ip),0),Pipe)
        self.endpoint="%s:%d"%self.server_address
        threading.Thread(target=self.serve_forever,daemon=True).start()

    def verify_request(self,request,address):
        return ipaddress.ip_address(address[0]) in self.network and self.limit.acquire(False)
    def close(self):
        self.stop.set()
        self.shutdown()
        self.server_close()

class Pipe(socketserver.BaseRequestHandler):
    def handle(self):
        try:
            with socket.create_connection(("127.0.0.1",9443),timeout=4) as target:
                client=self.request
                client.settimeout(8)
                target.settimeout(8)
                while not self.server.stop.is_set():
                    for src in select.select([client,target],[],[],1)[0]:
                        data=src.recv(65536)
                        if not data:return
                        (target if src is client else client).sendall(data)
        except OSError: pass
        finally: self.server.limit.release()
