"""Смена недоступного адреса и восстановление /ws при живом /wsv на A."""
import base64, hashlib, socketserver, subprocess, threading, time, sys
from pathlib import Path

UNAUTHORIZED = b'HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\n\r\n'

class Handler(socketserver.StreamRequestHandler):
    def handle(self):
        self.request.settimeout(12)
        request = self.rfile.readline(8192).split()
        if len(request) < 2:
            return
        path = request[1]
        key = None
        while line := self.rfile.readline(8192).strip():
            if line.lower().startswith(b'sec-websocket-key:'):
                key = line.split(b':',1)[1].strip()
        if self.server.mode == 'revoked':
            self.wfile.write(UNAUTHORIZED)
            return
        if self.server.mode == 'deny':
            self.wfile.write(UNAUTHORIZED)
            a = self.server.primary
            with a.lock:
                a.trace.append(('B' if a.video_up else 'B без видео', path))
            return
        if not key:
            return
        with self.server.lock:
            if self.server.mode == 'live':
                self.server.trace.append(('A', path))
                if path == b'/ws' and self.server.trace.count(('A', path)) <= 3:
                    return
            self.server.count+=1
            num=self.server.count
        if self.server.mode=='silent' or (self.server.mode=='mixed' and num!=1):
            time.sleep(11)
            return
        if self.server.mode=='mixed':
            return
        if self.server.mode=='late':
            if num<=2: return
            time.sleep(.6)
            self.wfile.write(UNAUTHORIZED)
            return
        time.sleep(0.06)
        accept = base64.b64encode(hashlib.sha1(key+b'258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest())
        self.wfile.write(b'HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: '+accept+b'\r\n\r\n')
        if self.server.mode == 'handoff':
            # Оболочки ключевого кадра и пакета звука. Декодер в этой проверке не нужен.
            if path.startswith(b'/wsv'):
                self.wfile.write(b'\x82\x0f\xa2\x01'+bytes(13))
            elif path == b'/wsa':
                self.wfile.write(b'\x82\x06\xa3'+bytes(5))
            time.sleep(11)
            return
        if self.server.mode == 'live':
            # Оба клиента шлют пустой ping с четырьмя байтами маски.
            if path == b'/wsv':
                with self.server.lock:
                    self.server.video_up = True
            try:
                while self.rfile.read(2) == b'\x89\x80' and len(self.rfile.read(4)) == 4:
                    self.wfile.write(b'\x8a\x00')
            except ConnectionError:
                pass
            finally:
                if path == b'/wsv':
                    with self.server.lock:
                        self.server.video_up = False
            return
        time.sleep(11)

def serve(mode):
    server=socketserver.ThreadingTCPServer(('127.0.0.1',0),Handler)
    server.mode=mode
    server.count=0
    server.lock=threading.Lock()
    server.daemon_threads=True
    threading.Thread(target=server.serve_forever,args=(0.05,),daemon=True).start()
    return server

def live(cmd):
    # Отдельные порты и журнал на каждый клиент. На B считаем только отправленные 401.
    with serve('live') as a, serve('deny') as b:
        a.trace = []
        a.video_up = False
        b.primary = a
        try:
            ports = [str(s.server_address[1]) for s in (a,b)]
            print('live', cmd[-1], flush=True)
            result = subprocess.run([*cmd, *ports, 'live'], timeout=19).returncode
        finally:
            a.shutdown()
            b.shutdown()
    trace = a.trace
    refusals = trace.count(('B', b'/ws'))
    expected = [('A', b'/wsv')] + [('A', b'/ws')]*3 + [('B', b'/ws')]*refusals + [('A', b'/ws')]
    print('live /ws: HTTP 401 на B =', refusals, flush=True)
    if refusals < 1 or trace != expected:
        print('Неверный порядок открытий:', trace, flush=True)
        return 1
    return result

def handoff(java):
    servers = [serve(mode) for mode in ('handoff','handoff','silent','revoked')]
    try:
        ports = [str(s.server_address[1]) for s in servers]
        cmd = [java, '-cp', 'classes', 'ru.raketo4ka.ryadom.net.RouteCheck']
        result = subprocess.run([*cmd,*ports[:2],'handoff',*ports[2:]],timeout=18)
        if [s.count for s in servers] != [10,6,1,0]:
            raise AssertionError('Не все подключения прошли по ожидаемому адресу')
        return result.returncode
    finally:
        for server in servers:
            server.shutdown()
            server.server_close()

def run():
    servers=[serve(mode) for mode in ('silent','mixed','late','ok')]
    result=handoff(sys.argv[1])
    for cmd in ([sys.argv[1],'-cp','classes','ru.raketo4ka.ryadom.net.RouteCheck'], [Path('RouteCheck.exe').resolve()]):
        for first in servers[:-1]:
            with first.lock: first.count=0
            ports=[str(s.server_address[1]) for s in (first,servers[-1])]
            print(first.mode,flush=True)
            result |= subprocess.run([*cmd,*ports],timeout=14).returncode
        result |= live(cmd)
    return result

if __name__=='__main__': sys.exit(run())
