"""Проверка первого кадра и восстановления на искусственном источнике."""
import base64, socket, http.client, subprocess, time, secrets, os, sys
from pathlib import Path
D=Path.cwd().resolve()
if 'ryadom-stend' not in D.parts or not (D/'synthetic.flag').is_file():
    raise SystemExit('Только через check.ps1 в одноразовой папке')
addr=('127.0.0.1',8796)
def get(path,token=None):
    c=http.client.HTTPConnection(*addr,timeout=2)
    c.request('GET',path,headers={'Cookie':'t='+token} if token else {})
    r=c.getresponse()
    row=(r.status,r.read())
    c.close()
    return row
def ws(token,query='h264,av1'):
    s=socket.create_connection(addr,timeout=12)
    h=base64.b64encode(os.urandom(16)).decode()
    s.sendall((f"GET /wsv?v={query}&t=1 HTTP/1.1\r\nHost: 127.0.0.1:8796\r\nCookie: t={token}\r\nConnection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Key: {h}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
    f=s.makefile('rb')
    status=f.readline()
    assert b'101' in status,status
    while f.readline().strip(): pass
    return s,f
def read(s,f,raw=False,reply=b"a"):
    while True:
        b=f.read(2)
        assert len(b)==2,'EOF'
        n=b[1]&127
        if n==126:n=int.from_bytes(f.read(2),'big')
        elif n==127:n=int.from_bytes(f.read(8),'big')
        data=f.read(n)
        if b[0]&15==2:
            mask=b'ABCD'
            s.sendall(bytes([129,128+len(reply)])+mask+bytes(b^mask[i%4] for i,b in enumerate(reply)))
            if data[0]==161: assert b'\xff\xd8' in data
            else: assert data[1]&1
            return data if raw else data[0]
def desktop_pause(tok):
    (D/'program'/'mode').write_text('good')
    for query,typ in [('h264,av1',0xa6),('h264',0xa2),('',0xa1)]:
        flag=D/'paused.flag'
        s,f=ws(tok,query)
        try:
            first=read(s,f,True)
            assert first[0]==typ
            for cycle in range(2):
                if cycle: flag=D/('copy-failed.flag' if typ==0xa1 else 'other.flag')
                flag.touch()
                start=time.monotonic()
                while True:
                    frame=read(s,f,True)
                    if frame[0]==0xa1 and frame!=first:break
                    assert time.monotonic()-start<2
                assert time.monotonic()-start<2
                if typ!=0xa1:
                    assert frame[3:8]==bytes([3,192,2,28,0]), 'expected full 960x540 pause image'
                elif cycle==0:
                    pause_image=frame
                else:
                    assert frame==pause_image, 'capture failure must show the same notice as desktop pause'
                time.sleep(2.6)
                flag.unlink()
                start=time.monotonic()
                while True:
                    back=read(s,f,True)
                    if back[0]==typ and back!=frame:break
                    assert time.monotonic()-start<3
                assert time.monotonic()-start<3
                if typ==0xa1: assert back==first, 'original desktop frame not restored'
                print('pause/resume',hex(typ),flag.name,round(time.monotonic()-start,3),flush=True)
        finally:
            flag.unlink(missing_ok=True)
            s.close(); f.close()
        time.sleep(.35)
def pause_with_viewers(tok):
    # Подключение во время запроса Windows. Два зрителя, у одного задержка.
    flag=D/'paused.flag'
    streams=[]
    try:
        flag.touch()
        time.sleep(.15)
        for i in range(2):
            sock,reader=ws(tok,'h264')
            streams.append((sock,reader))
            sock.settimeout(4)
            first=read(sock,reader,True)
            assert first[0]==0xa1 and first[3:8]==bytes([3,192,2,28,0])
        time.sleep(2.1)
        for sock,reader in streams:
            assert read(sock,reader,True)==first
        flag.unlink()
        for i,(sock,reader) in enumerate(streams):
            if i: time.sleep(.25)
            assert read(sock,reader)==0xa2
        print('OK two viewers joined on pause, delayed ACK, resumed H264',flush=True)
    finally:
        flag.unlink(missing_ok=True)
        for sock,reader in streams:
            sock.close();reader.close()
    time.sleep(.4)

def video_cases(tok):
    failures=0
    # Веб-клиент без WebCodecs выбирает JPEG сразу.
    s,f=ws(tok, '')
    try: assert read(s,f)==161
    finally: s.close(); f.close()
    time.sleep(.3)
    cases = [
        ('hangav', 0xa2, 3.8), ('good', 0xa6, 2), ('failav', 0xa2, 2), ('good', 0xa6, 2),
        ('hangav', 0xa2, 3.8), ('down', 0xa1, 3.5), ('hang', 0xa1, 5.8),
        ('stall', 0xa1, 6.5), ('good', 0xa6, 2),
    ]
    for case,typ,limit in cases:
        (D/'program'/'mode').write_text(case)
        start=time.monotonic()
        s,f=ws(tok)
        try:
            data=read(s,f)
            if case=='stall':
                for _ in range(4):read(s,f)
                (D/'program'/'mode').write_text('down')
                data=read(s,f)
            elapsed=time.monotonic()-start
            ok=data==typ and elapsed<=limit
            print(case,hex(data),round(elapsed,3),'OK' if ok else 'FAIL',flush=True)
            failures+=int(not ok)
        finally:s.close(); f.close()
        time.sleep(.4)
    return failures

def frame_timing(tok):
    import json
    (D/'program'/'mode').write_text('good')
    for query,typ in [('h264',0xa2), ('h264,av1',0xa6)]:
        s,f=ws(tok,query)
        try:
            first=read(s,f,True,b'a:63')
            assert first[0]==typ and first[1]==3
            before=time.monotonic()
            for i in range(20):
                msg=read(s,f,True)
                assert msg[0]==typ and msg[1]&3==3 and msg[18:]==first[18:]
                if msg[1]>>2:
                    assert msg[1]>>2==63
                    break
            else: raise AssertionError('нет ответа на запрос времени')
            took=(time.monotonic()-before)*1000
            for reply in [b'a:64',b'a:0',b'a:x',b'a',b'a',b'a']:
                assert read(s,f,True,reply)[1]==3
            stat=json.loads(get('/stat',tok)[1])
            assert all(x in stat for x in ('lag','net','sfps','kbps','enc','codec'))
            print('OK frame timing',hex(typ),round(took,1),'ms, payload unchanged',flush=True)
        finally: s.close();f.close()
        time.sleep(.45)

def run():
    tok=secrets.token_hex(16)
    (D/'txt'/'pin.txt').write_text('567895\n'+tok,encoding='utf-8')
    (D/'program'/'attempts').write_text('')
    with socket.socket() as check: check.bind(addr)
    proc=subprocess.Popen([D/'Телефон на экране.exe','--port','8796','--no-input','--find-port','18796'],cwd=D,creationflags=subprocess.CREATE_NO_WINDOW)
    print('Test PID',proc.pid,flush=True)
    failures=0
    try:
        query = ("Get-NetTCPConnection -State Listen -OwningProcess %d -LocalPort 8796 "
                 "-ErrorAction SilentlyContinue | Select-Object -ExpandProperty LocalAddress") % proc.pid
        for i in range(4):
            if proc.poll() is not None:
                raise RuntimeError('Тестовый процесс завершился')
            listeners = subprocess.run(['pwsh', '-NoProfile', '-NonInteractive', '-Command', query],
                                       timeout=15, capture_output=True, text=True).stdout.splitlines()
            if listeners:
                break
            time.sleep(.2)
        assert listeners == ['127.0.0.1'] and proc.poll() is None, 'Стенд должен принимать соединения только на петле'
        assert get('/hello')[0] == 204
        assert get('/auth')[0] == 200
        status, form = get('/')
        assert status == 200 and b"name='pin'" in form
        assert get('/?pin=567895')[0] == 302
        status, page = get('/',tok)
        assert status == 200 and b'/wsv' in page
        print('Direct page and login OK',flush=True)
        assert get('/stat')[0]==401
        assert get('/stat',tok)[0]==200
        print('loopback only, input disabled, login OK',flush=True)
        if '--web-only' not in sys.argv:
            failures = video_cases(tok)
            frame_timing(tok)
            desktop_pause(tok)
            pause_with_viewers(tok)
        # Проверка формы в конце меняет код только этой временной копии.
        import web_access
        if proc.poll() is not None:
            raise RuntimeError('Тестовая копия уже остановлена')
        web_access.check(addr)
        print('Браузер, вход, управление без команд и отзыв OK',flush=True)
    finally:
        if proc.poll() is None: proc.terminate()
        proc.wait(timeout=4)
        print('Attempts:',(D/'program'/'attempts').read_text().splitlines())
    return failures
if __name__=='__main__':sys.exit(run())
