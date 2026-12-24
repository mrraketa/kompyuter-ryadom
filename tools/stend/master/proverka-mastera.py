#!/usr/bin/env python3
"""Проверка мастера «Свой сервер» (этап 2 трубы) на стенде, без настоящего VPS.

Подставной ssh.exe (poddelka-ssh.cs) изображает свежий Ubuntu-сервер и отвечает так, как
ответил бы setup.sh; труба — настоящая vps/relay.py на петле (порты 18381/18382). Копия
программы — %TEMP%\\ryadom-stend\\master-*\\srv.exe --port 8790 --no-input --find-port 18790; путь к ssh подменяется
ключом --ssh-dir (действует только с --port). Мастер запускается проверочным адресом
/test-master (только --port и только с петли), как кнопкой «Настроить».
«Проверить связь» повторно проверяет действующий VPS без SSH и перезаписи vps.txt.

    python tools\\stend\\master\\proverka-mastera.py [--exe <собранный exe>] [--snimki <папка>]

Что проверяется: ключ SSH (ed25519, права только у текущего пользователя, настоящий
ssh-keygen его принимает, повтор не пересоздаёт); вызовы ssh (опции, known_hosts, ключ);
путь с паролем (askpass программы, пароль нигде: ни в txt\\, ни в журнале, ни в командных
строках и окружении процессов; после настройки сервер пароль не принимает); переданные
файлы совпадают с vps\\ байт в байт, setup.sh — с --no-browser; txt\\vps.txt — из
RELAY_PIN/RELAY_SECRET; труба поднялась против relay.py и /stat идёт через неё с
отпечатком ключа ПК; у каждой ошибки — своя строка, а рабочая труба после неё цела;
повтор на том же сервере без задвоений; отказ клиентского порта на 127.0.0.2 при рабочем
управляющем соединении, с прежней настройкой и без неё; настоящий OpenSSH (ssh-keygen) вызывает askpass
программы по пути с кириллицей. Порты 18401+ — у vps/relay_test.py, их не берём.
Гасим только свои PID. Каждый запуск получает новую папку и пустые файлы в program.
"""
import contextlib
import hashlib
import http.client
import json
import os
import re
import secrets
import select
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, "..", "..", ".."))
PORT, FIND_PORT, PC_PORT, CL_PORT = 8790, 18790, 18381, 18382
TEST_ARGS = ["--port", str(PORT), "--no-input", "--find-port", str(FIND_PORT)]
OTHER_HOST, OTHER_CL_PORT = "127.0.0.2", 18383
TRUBA = ("relay.py", "ryadom-relay.service", "setup.sh")   # файлы трубы, что уходят на сервер
CSC = r"C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
KEYGEN = r"C:\Windows\System32\OpenSSH\ssh-keygen.exe"
BASH = r"C:\Program Files\Git\bin\bash.exe"   # подстава исполняет сценарии программы им
OPENSSL = next((p for p in (r"C:\Program Files\Git\mingw64\bin\openssl.exe",
                            r"C:\Program Files\Git\usr\bin\openssl.exe") if os.path.exists(p)), None)

fails = 0


def ok(cond, what):
    global fails
    print(("  ДА   " if cond else "  НЕТ  ") + what, flush=True)
    if not cond:
        fails += 1
    return cond


def say(s):
    print(s, flush=True)


def read(p, enc="utf-8"):
    try:
        with open(p, "r", encoding=enc, errors="replace") as f:
            return f.read()
    except OSError:
        return ""


def sha_file(p):
    with open(p, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


@contextlib.contextmanager
def reserve(host, port, kind=socket.SOCK_STREAM):
    """Занимаем порт без listen и без запросов к чужим процессам."""
    with socket.socket(socket.AF_INET, kind) as s:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        s.bind((host, port))
        yield s


def owns_listeners(proc, host, *ports):
    """Проверка локальных TCP-портов без зависимости от PATH запускающего процесса."""
    import ctypes
    import struct
    if not ports or proc.poll() is not None:
        return False
    # Как в praktika.py: TCP_TABLE_OWNER_PID_LISTENER, IPv4, MIB_TCPROW_OWNER_PID.
    table = ctypes.WinDLL("iphlpapi").GetExtendedTcpTable
    row = struct.Struct("<4x4sH2x8xI")
    size = ctypes.c_uint32(4096)
    while True:
        buf = ctypes.create_string_buffer(size.value)
        rc = table(buf, ctypes.byref(size), False, socket.AF_INET, 3, 0)
        if rc != 122:  # ERROR_INSUFFICIENT_BUFFER
            break
    if rc:
        raise ctypes.WinError(rc)
    found = set()
    for i in range(struct.unpack_from("<I", buf)[0]):
        addr, number, pid = row.unpack_from(buf, 4 + row.size * i)
        port = socket.ntohs(number)
        if pid == proc.pid and port in ports:
            found.add((socket.inet_ntoa(addr), port))
    return proc.poll() is None and found == {(host, p) for p in ports}


def wait(fn, sec, step=0.2):
    t = time.time()
    while time.time() - t < sec:
        try:
            if fn():
                return True
        except Exception:
            pass
        time.sleep(step)
    return False


def req(method, path, body=None):
    try:
        c = http.client.HTTPConnection("127.0.0.1", PORT, timeout=30)
        hdr = {"Host": "127.0.0.1:%d" % PORT}
        if body is not None:
            hdr["Content-Type"] = "application/x-www-form-urlencoded"
        c.request(method, path, body=body.encode("utf-8") if body is not None else None, headers=hdr)
        r = c.getresponse()
        t = r.read().decode("utf-8", "replace")
        c.close()
        return r.status, t
    except Exception as e:
        return 0, "нет ответа: %s" % e


def parse(st):
    d = {}
    for ln in st.splitlines():
        if "=" in ln:
            k, v = ln.split("=", 1)
            d[k.strip()] = v
    return d


def master(ip, pw=None, timeout=120, during=None):
    """Как кнопка «Настроить»: запуск и ожидание конца. Возвращает состояние мастера."""
    body = "ip=" + urllib.parse.quote(ip, safe="")
    if pw is not None:
        body += "&pass=" + urllib.parse.quote(pw, safe="")
    code, t = req("POST", "/test-master", body)
    if code != 200 or t.strip() != "ok":
        return {"result": "fail", "error": t.strip(), "start": "%d %s" % (code, t.strip()[:120])}
    t0 = time.time()
    d = {}
    while time.time() - t0 < timeout:
        code, st = req("GET", "/test-master")
        d = parse(st)
        if d.get("result") in ("ok", "fail"):
            d["secs"] = "%.1f" % (time.time() - t0)
            return d
        if during and d.get("result") == "run":
            during(d)
        time.sleep(0.3)
    d["result"] = "timeout"
    return d


def check_link(vps_txt, log, expected):
    """«Проверить связь». Пустой expected означает отказ в запуске."""
    def stamp():
        if not os.path.exists(vps_txt):
            return None
        return sha_file(vps_txt), os.stat(vps_txt).st_mtime_ns

    before, n = stamp(), len(calls(log))
    code, status = req("GET", "/test-master")
    old = parse(status)
    ok(code == 200 and "result" in old and "check" in old, "у установки и проверки связи отдельные результаты")
    code, reply = req("POST", "/test-master?check=1", "")
    started = (code, reply) == (200, "ok")
    if expected:
        ok(started, "проверка действующего VPS начата")
    else:
        ok(code == 200 and reply.strip() not in ("", "ok"), "мастер объяснил отказ в проверке связи")

    same_result = True
    deadline = time.monotonic() + 60
    while True:
        code, status = req("GET", "/test-master")
        d = parse(status)
        same_result = same_result and d.get("result") == old.get("result")
        if not started or d.get("check") not in ("", "run") or time.monotonic() >= deadline:
            break
        time.sleep(0.2)
    ok(code == 200 and d.get("check") == expected and same_result,
       "проверка связи → %s, результат установки не изменился" % (expected or "не запущена"))
    if expected == "ok":
        ok(d.get("ready") == "1" and d.get("step") == "5", "связь подтверждена на шаге 5")
    else:
        ok(d.get("ready") == "0", "без подтверждения связи нет «Готово»")
    ok(stamp() == before and (not expected or before is not None), "проверка связи не переписала vps.txt")
    ok(len(calls(log)) == n, "проверка связи не вызывала SSH")


def rows(d):
    return "\n".join("        " + d[k] for k in sorted(d) if k.startswith("row"))


def openssl_pin_from_pem(pem_path):
    pub = subprocess.run([OPENSSL, "x509", "-in", pem_path, "-noout", "-pubkey"], capture_output=True, check=True).stdout
    der = subprocess.run([OPENSSL, "pkey", "-pubin", "-outform", "DER"], input=pub, capture_output=True, check=True).stdout
    return __import__("base64").urlsafe_b64encode(hashlib.sha256(der).digest()).decode().rstrip("=")


def pin_from_der(der, work):
    p = os.path.join(work, "peer.pem")
    with open(p, "w") as f:
        f.write(ssl.DER_cert_to_PEM_cert(der))
    return openssl_pin_from_pem(p)


# Имитатор приложения на стенде. Ключ живёт только до выхода Python.
def app_key():
    from cryptography.hazmat.primitives.asymmetric import rsa
    return rsa.generate_private_key(public_exponent=65537, key_size=2048)


def app_proof(ss, pin, key, replay=None):
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric import padding
    ss.sendall(b'\0RYAPP1\n')
    nonce = b''
    while len(nonce) < 32:
        part = ss.recv(32 - len(nonce))
        if not part:
            raise EOFError("Нет запроса подписи")
        nonce += part
    msg = b'Ryadom/VPS/1\n' + pin.encode('ascii') + b'\n' + nonce
    pub = key.public_key().public_numbers()
    proof = replay or pub.n.to_bytes(256, 'big') + key.sign(msg, padding.PKCS1v15(), hashes.SHA256())
    ss.sendall(proof)
    return proof


fixture_pin = ''
fixture_key = None


def tls_get(path, tok, work, endpoint=("127.0.0.1", CL_PORT)):
    try:
        return tls_get1(path, tok, work, endpoint)
    except Exception as e:
        return 0, "сбой: %s" % e, ""


def tls_get1(path, tok, work, endpoint):
    """Как телефон: TLS сквозь трубу (порт клиентов relay.py), отпечаток ключа ПК — из рукопожатия."""
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    s = socket.create_connection(endpoint, timeout=15)
    ss = ctx.wrap_socket(s, server_hostname=endpoint[0])
    der = ss.getpeercert(binary_form=True)
    peer = pin_from_der(der, work)
    if not fixture_pin or peer != fixture_pin:
        ss.close()
        raise ValueError("Чужой ключ тестового ПК")
    app_proof(ss, peer, fixture_key)
    req = "GET %s HTTP/1.1\r\nHost: 127.0.0.1\r\n%sConnection: close\r\n\r\n" % (path, ("Cookie: t=%s\r\n" % tok) if tok else "")
    ss.sendall(req.encode())
    buf = b""
    while True:
        try:
            b = ss.recv(65536)
        except (ssl.SSLError, OSError):
            break
        if not b:
            break
        buf += b
    ss.close()
    head, _, body = buf.partition(b"\r\n\r\n")
    m = re.match(rb"HTTP/1\.1 (\d+)", head)
    return (int(m.group(1)) if m else 0), body.decode("utf-8", "replace"), peer


def ps(cmd):
    # PowerShell 7 может оставить Windows PowerShell путь к несовместимой
    # версии Microsoft.PowerShell.Security. Нужен штатный Get-Acl из Windows.
    env = os.environ.copy()
    system = os.path.join(os.environ["SystemRoot"], "System32", "WindowsPowerShell", "v1.0")
    env["PSMODULEPATH"] = os.path.join(system, "Modules")
    r = subprocess.run([os.path.join(system, "powershell.exe"), "-NoProfile", "-NonInteractive",
                        "-Command", "$ErrorActionPreference='Stop'; " + cmd], capture_output=True, env=env)
    if r.returncode:
        raise RuntimeError("Windows PowerShell не смог прочитать права тестового ключа")
    return r.stdout.decode("utf-8", "replace").strip()


def acl(path):
    """Права файла: защищены ли от наследования и кому что дано (SID)."""
    out = ps("[Console]::OutputEncoding=[Text.Encoding]::UTF8; $a = Get-Acl -LiteralPath '%s'; "
             "$o = @{prot=$a.AreAccessRulesProtected; me=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value; "
             "owner=$a.GetOwner([Security.Principal.SecurityIdentifier]).Value; "
             "rules=@($a.Access | ForEach-Object { $_.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value + '|' + $_.IsInherited + '|' + $_.FileSystemRights + '|' + $_.AccessControlType })}; "
             "$o | ConvertTo-Json -Compress" % path.replace("'", "''"))
    try:
        return json.loads(out)
    except ValueError:
        return {"prot": None, "rules": [], "raw": out}


def copy_server(exe, folder):
    prog = os.path.join(folder, "program")
    os.mkdir(prog)
    for name in ("adb.exe", "ffmpeg.exe", "scrcpy.exe"):
        with open(os.path.join(prog, name), "xb"):
            pass
    return shutil.copyfile(exe, os.path.join(folder, "srv.exe"))


class Srv:
    def __init__(self, exe, fake_dir):
        self.exe, self.fake = exe, fake_dir
        self.p = None

    def start(self):
        # Службе на стенде не нужны данные других приложений из окружения.
        keep = {'SYSTEMROOT', 'WINDIR', 'COMSPEC', 'PATH', 'PATHEXT', 'TEMP', 'TMP',
                'USERPROFILE', 'LOCALAPPDATA', 'APPDATA', 'PROGRAMDATA', 'PROGRAMFILES',
                'PROGRAMFILES(X86)', 'PROCESSOR_ARCHITECTURE', 'NUMBER_OF_PROCESSORS'}
        env = {k: v for k, v in os.environ.items() if k.upper() in keep}
        self.env_marker = 'test-env-' + secrets.token_hex(12)
        env['RYADOM_STAND_MARKER'] = self.env_marker
        self.p = subprocess.Popen([self.exe, *TEST_ARGS,
                                   "--ssh-dir", self.fake, "--vps-ports", "%d,%d" % (PC_PORT, CL_PORT)],
                                  cwd=os.path.dirname(self.exe), env=env,
                                  stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        say("        srv.exe запущен, PID %d" % self.p.pid)
        return wait(lambda: owns_listeners(self.p, "127.0.0.1", PORT), 25)

    def stop(self):
        if self.p and self.p.poll() is None:
            pid = self.p.pid
            self.p.kill()   # TerminateProcess своего PID
            self.p.wait(15)
            say("        srv.exe PID %d погашен" % pid)
        self.p = None


def build_fake(fake_dir):
    os.makedirs(fake_dir, exist_ok=True)
    out = os.path.join(fake_dir, "ssh.exe")
    r = subprocess.run([CSC, "/nologo", "/target:exe", "/out:" + out, os.path.join(HERE, "poddelka-ssh.cs")],
                       capture_output=True)
    if r.returncode != 0:
        say(r.stdout.decode("cp866", "replace"))
        return False
    # ssh-keygen — настоящий: ключ делается по-настоящему и права проверяет он же.
    shutil.copyfile(KEYGEN, os.path.join(fake_dir, "ssh-keygen.exe"))
    return True


def fake_cfg(fake_dir, server_dir, log, scenario, pin, secret, pw_sha):
    with open(os.path.join(fake_dir, "poddelka.txt"), "w", encoding="utf-8") as f:
        f.write("scenario=%s\npin=%s\nsecret=%s\npass_sha256=%s\nserver=%s\nlog=%s\nbash=%s\n" %
                (scenario, pin, secret, pw_sha, server_dir, log, BASH))


def calls(log):
    """Журнал подставы — по вызовам."""
    parts = re.split(r"==== вызов (\d+) \(сценарий ([a-z]+)\)\r?\n", read(log))
    res = []
    for i in range(1, len(parts) - 2, 3):
        res.append({"n": int(parts[i]), "sc": parts[i + 1], "text": parts[i + 2]})
    return res


def journal_since(jr, mark):
    with open(jr, "rb") as f:
        f.seek(mark)
        return f.read().decode("utf-8", "replace")


def mtime(p):
    try:
        return os.path.getmtime(p)
    except OSError:
        return -1


def size(p):
    try:
        return os.path.getsize(p)
    except OSError:
        return 0


def stop_relay(relay):
    if relay.poll() is None:
        relay.kill()
        relay.wait(10)
        say("        relay.py PID %d погашена" % relay.pid)


def start_relay(rdir, host, client_port):
    """Настоящая relay.py на петле со своими тестовыми параметрами."""
    os.mkdir(rdir)
    subprocess.run([OPENSSL, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-sha256", "-days", "3",
                    "-subj", "/CN=ryadom-relay", "-keyout", os.path.join(rdir, "relay.key"),
                    "-out", os.path.join(rdir, "relay.pem")], capture_output=True, check=True)
    pin = openssl_pin_from_pem(os.path.join(rdir, "relay.pem"))
    secret = secrets.token_hex(32)
    config = os.path.join(rdir, "relay.json")
    with open(config, "x", encoding="utf-8") as f:
        json.dump({"secret": secret, "cert": "relay.pem", "key": "relay.key", "listen": [host],
                   "pc_port": PC_PORT, "client_port": client_port, "ping_interval": 5, "pong_timeout": 15,
                   "per_ip_max": 256, "per_ip_new": 1000}, f)
    rlog = os.path.join(rdir, "relay.log")
    script = os.path.join(rdir, "relay.py")
    shutil.copyfile(os.path.join(ROOT, "vps", "relay.py"), script)
    with open(rlog, "xb") as out:
        relay = subprocess.Popen([sys.executable, "-I", script, "--config", config],
                                 cwd=rdir, stdout=out, stderr=subprocess.STDOUT)
    if not wait(lambda: "запущена" in read(rlog) and owns_listeners(relay, host, PC_PORT, client_port), 20):
        stop_relay(relay)
        raise RuntimeError("Не запустилась relay.py, см. " + rlog)
    say("        relay.py запущена на %s:%d/%d, PID %d" % (host, PC_PORT, client_port, relay.pid))
    return relay, pin, secret, rlog


def blocked_client(rlog, txt, has_previous, pw=None):
    """Второй сервер принимает CTRL, но на ожидаемом порту устройств нет слушателя."""
    config = os.path.join(txt, "vps.txt")

    def snapshot():
        if not os.path.exists(config):
            return None
        return sha_file(config), os.stat(config).st_mtime_ns

    before = snapshot()
    ok((before is not None) == has_previous, "перед проверкой " +
       ("есть прежний vps.txt" if has_previous else "нет vps.txt"))
    mark = size(rlog)
    observed = False

    def during(d):
        nonlocal observed
        if not observed and "ПК подключил управляющее соединение" in journal_since(rlog, mark):
            observed = True
            ok(snapshot() == before and d.get("ready") == "0" and d.get("step") == "4",
               "после CTRL и до /hello файл не подменён, мастер остаётся на шаге проверки")

    d = master(OTHER_HOST, pw, during=during)
    ok(observed, "второй сервер принял CTRL с новым ключом и паролем трубы")
    ok(d.get("result") == "fail" and d.get("row5", "").startswith("fail|")
       and "порт %d)" % CL_PORT in d.get("error", ""),
       "отказ на клиентском порту %d после успешного CTRL" % CL_PORT)
    ok(wait(lambda: "управляющее соединение закрыто" in journal_since(rlog, mark), 10),
       "мастер закрыл пробное управляющее соединение")
    code, status = req("GET", "/test-master")
    again = parse(status)
    ok(code == 200 and again.get("result") == "fail" and again.get("step") == "4"
       and again.get("ready") == "0" and again.get("error") == d.get("error"),
       "повторное открытие мастера показывает ошибку на шаге 4, без «Готово»")
    ok(snapshot() == before and not any(n.startswith("vps.txt.") for n in os.listdir(txt)),
       "прежний файл сохранён байт в байт без перезаписи" if has_previous else "нет vps.txt и временных файлов")
    if has_previous:
        ok(again.get("state", "").startswith("работает"), "прежняя труба продолжает работать")
    else:
        ok(again.get("state") == "", "после первой неудачи труба не включена")


def reconnect_ctrl(stand, secret, jr):
    """Замещаем CTRL своей же тестовой трубы и ждём переподключения копии."""
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.load_verify_locations(cafile=os.path.join(stand, "relay", "relay.pem"))
    mark = size(jr)
    with socket.create_connection(("127.0.0.1", PC_PORT), timeout=5) as raw:
        with ctx.wrap_socket(raw, server_hostname="127.0.0.1") as ctrl:
            ctrl.sendall(("RYADOM1 CTRL " + secret + "\n").encode("ascii"))
            with ctrl.makefile("rb") as stream:
                ok(stream.readline(200) == b"OK 1\n", "тестовый relay заменил CTRL")
    back = wait(lambda: "труба: связь с сервером 127.0.0.1:%d есть" % PC_PORT in journal_since(jr, mark), 20)
    d = parse(req("GET", "/test-master")[1])
    ok(back and d.get("state", "").startswith("работает") and d.get("ready") == "0",
       "после переподключения CTRL прежнее подтверждение сброшено")


def wrong_route(listener, txt, tok, work):
    """TCP нового клиентского порта ведёт к старому relay. Ключ ПК совпадёт."""
    done = threading.Event()
    listener.listen(4)
    listener.settimeout(0.2)

    def forward():
        while not done.is_set():
            try:
                client, _ = listener.accept()
            except socket.timeout:
                continue
            with client, socket.create_connection(("127.0.0.1", CL_PORT), timeout=5) as old:
                try:
                    while not done.is_set():
                        for src in select.select([client, old], [], [], 0.2)[0]:
                            data = src.recv(65536)
                            if not data:
                                raise EOFError
                            (old if src is client else client).sendall(data)
                except (EOFError, OSError):
                    pass

    config = os.path.join(txt, "vps.txt")
    before = sha_file(config)
    thread = threading.Thread(target=forward, daemon=True)
    thread.start()
    try:
        d = master(OTHER_HOST)
        ok(d.get("result") == "fail" and "не через проверяемое соединение" in d.get("error", "")
           and d.get("ready") == "0" and sha_file(config) == before,
           "тот же ключ ПК через старый канал не подтверждает новый сервер")
    finally:
        done.set()
        thread.join(6)

    # Теперь принимаем TCP, но задерживаем TLS до закрытия окна мастера.
    # У пробной трубы есть настоящий порт устройств на 18383.
    listener.settimeout(5)
    closed = False

    def cancel(d):
        nonlocal closed
        if closed or not d.get("row5", "").startswith("run|"):
            return
        pending, _ = listener.accept()
        with pending:
            dest = (OTHER_HOST, OTHER_CL_PORT)
            for path in ("/hello", "/stat"):
                code, _, _ = tls_get(path, tok, work, dest)
                ok(code == 403, "пробный сервер отклоняет %s без метки даже с пропуском" % path)
            # Ещё одно соединение уже взято из запасных и ждёт заголовок.
            with socket.create_connection(dest, timeout=5) as raw:
                ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
                ctx.check_hostname = False
                ctx.verify_mode = ssl.CERT_NONE
                with ctx.wrap_socket(raw, server_hostname=OTHER_HOST) as held:
                    closed = req("POST", "/test-master?cancel=1", "") == (200, "ok")
                    try:
                        dropped = not held.recv(1)
                    except socket.timeout:
                        dropped = False
                    except (ConnectionError, ssl.SSLError):
                        dropped = True
                    ok(dropped, "отмена закрывает уже принятое пробное соединение")

    d = master(OTHER_HOST, during=cancel)
    ok(closed and d.get("result") == "fail" and "Окно настройки закрыто" in d.get("error", "")
       and sha_file(config) == before and d.get("ready") == "0",
       "закрытие мастера во время проверки отменяет сохранение")
    ok(tls_get("/stat", tok, work)[0] == 200, "после отмены прежний сервер доступен")


def cancel_during_keygen(exe, stand, fake_dir):
    say("== отмена первой настройки при создании ключа, до SSH")
    fresh = tempfile.mkdtemp(prefix="cancel-keygen-", dir=stand)
    fake = os.path.join(fresh, "poddelka")
    os.mkdir(fake)
    for name in ("ssh.exe", "ssh-keygen.exe"):
        shutil.copyfile(os.path.join(fake_dir, "ssh.exe"), os.path.join(fake, name))
    log = os.path.join(fake, "zhurnal.txt")
    fake_cfg(fake, fresh, log, "pausekeygen", "", "", "")
    srv = Srv(copy_server(exe, fresh), fake)
    go = os.path.join(fresh, "keygen-go")
    closed = False

    def cancel(_):
        nonlocal closed
        if os.path.exists(go) or not os.path.exists(os.path.join(fresh, "keygen-wait")):
            return
        try:
            closed = req("POST", "/test-master?cancel=1", "") == (200, "ok")
        finally:
            with open(go, "x"):
                pass

    try:
        if not ok(srv.start(), "чистая копия с подставным генератором запущена"):
            return
        d = master("127.0.0.1", "RyadomFixturePw-cancel", timeout=30, during=cancel)
        ok(closed and os.path.isfile(os.path.join(fresh, "txt", "vps", "id_ed25519.pub")),
           "отмена принята до выдачи ключа, генератор завершился успешно")
        ok(d.get("result") == "fail" and "Окно настройки закрыто" in d.get("error", ""),
           "мастер сообщил о закрытии окна настройки")
        ok(not os.path.exists(os.path.join(fresh, "calls.txt")) and not os.path.exists(log),
           "после отмены генерации ключа не было ни одного вызова SSH")
        ok(not os.path.exists(os.path.join(fresh, "txt", "vps.txt")), "vps.txt не создан")
    finally:
        srv.stop()


def main():
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass
    args = sys.argv[1:]
    exe = os.path.join(ROOT, "Телефон на экране.exe")
    snimki = ""
    for i, a in enumerate(args):
        if a == "--exe" and i + 1 < len(args):
            exe = os.path.abspath(args[i + 1])
        if a == "--snimki" and i + 1 < len(args):
            snimki = os.path.abspath(args[i + 1])
    if not os.path.exists(exe):
        say("нет собранной программы: " + exe + " — сначала СОБРАТЬ.bat")
        return 2
    if OPENSSL is None or not os.path.exists(BASH):
        say("нет openssl или bash (Git для Windows) — ключ трубы не сделать, сценарии не исполнить")
        return 2
    try:
        for host, ports in (("127.0.0.1", (PORT, PC_PORT, CL_PORT)), (OTHER_HOST, (PC_PORT, CL_PORT, OTHER_CL_PORT))):
            for p in ports:
                with reserve(host, p):
                    pass
        with reserve("127.0.0.1", FIND_PORT, socket.SOCK_DGRAM):
            pass
    except OSError as e:
        say("Тестовый порт недоступен. " + str(e))
        return 2

    # ---- стенд ----
    base = os.path.join(os.environ["TEMP"], "ryadom-stend")
    os.makedirs(base, exist_ok=True)
    stand = tempfile.mkdtemp(prefix="master-", dir=base)
    say("== стенд: " + stand)
    srv_exe = copy_server(exe, stand)
    fake_dir, server_dir, work = (os.path.join(stand, d) for d in ("poddelka", "server", "work"))
    os.makedirs(work, exist_ok=True)
    log = os.path.join(fake_dir, "zhurnal.txt")
    if not ok(build_fake(fake_dir), "подставной ssh.exe собран (рядом — настоящий ssh-keygen.exe)"):
        return 2
    cancel_during_keygen(exe, stand, fake_dir)

    # ---- труба: настоящая relay.py на петле, ключ из openssl (как в setup.sh) ----
    pw = "RyadomFixturePw-" + secrets.token_urlsafe(12)   # метку ищет подставной SSH
    pw_sha = hashlib.sha256(pw.encode()).hexdigest()

    srv = Srv(srv_exe, fake_dir)
    txt = os.path.join(stand, "txt")
    jr = os.path.join(txt, "start.txt")
    keyf = os.path.join(txt, "vps", "id_ed25519")
    vps_txt = os.path.join(txt, "vps.txt")
    relay, relay_pin, secret, rlog = start_relay(os.path.join(stand, "relay"), "127.0.0.1", CL_PORT)
    try:
        fake_cfg(fake_dir, server_dir, log, "ok", relay_pin, secret, pw_sha)
        if not ok(srv.start(), "копия поднялась на 127.0.0.1:%d" % PORT):
            return 2
        mark0 = size(jr)

        # ---- 0. настоящий OpenSSH зовёт askpass программы ----
        say("== настоящий OpenSSH (ssh-keygen 9.5) берёт фразу у askpass программы, путь с кириллицей")
        cyr = os.path.join(stand, "Папка с пробелом")
        os.makedirs(cyr, exist_ok=True)
        cyr_exe = os.path.join(cyr, "Копия рядом.exe")
        shutil.copyfile(srv_exe, cyr_exe)
        code, t = req("GET", "/test-askpass-real?exe=" + urllib.parse.quote(cyr_exe, safe=""))
        ok(code == 200 and t.startswith("ok"), "ssh-keygen: зашифрованный ключ создан и прочитан фразой из askpass, неверная — отказ (ответ %d)\n        " % code +
           t.replace("\n", "\n        ")[:600])

        # ---- 1. путь с паролем на свежем «сервере» ----
        say("== проверка связи до настройки VPS")
        check_link(vps_txt, log, "")
        ok(not os.path.exists(vps_txt), "до настройки vps.txt не создан")
        say("== путь с паролем: ключ при заказе не вставлен, пароль root из письма")
        ok(not os.path.exists(keyf), "ключа SSH до мастера нет")
        d = master("127.0.0.1", pw)
        ok(d.get("result") == "ok", "мастер дошёл до «Готово» за %s с: %s %s %s\n%s" % (d.get("secs"), d.get("result"), d.get("error", ""), d.get("start", ""), rows(d)))
        ok(re.search(r"ключ сервера SHA256:[A-Za-z0-9+/]{43}", d.get("row1", "")) is not None and d.get("hostkey", "").startswith("SHA256:"),
           "отпечаток ключа сервера (первое доверие) показан: " + d.get("hostkey", ""))
        pub0 = read(keyf + ".pub").strip()
        mt0 = mtime(keyf)
        ok(pub0.startswith("ssh-ed25519 ") and pub0.endswith(" kompyuter-ryadom"), "ключ ed25519 создан: " + pub0[:40] + "…")
        a = acl(keyf)
        me = a.get("me")
        rl = a.get("rules") or []
        ok(a.get("prot") is True and len(rl) == 1 and rl[0].startswith(me + "|False|FullControl|Allow"),
           "права ключа: только текущий пользователь, без наследования (%s)" % rl)
        r = subprocess.run([KEYGEN, "-y", "-f", keyf], capture_output=True)
        ok(r.returncode == 0 and r.stdout.decode().split()[:2] == pub0.split()[:2],
           "настоящий ssh-keygen принимает права и сам ключ (-y = .pub)" + ("" if r.returncode == 0 else ": " + r.stderr.decode("utf-8", "replace")))

        cl = calls(log)
        say("        вызовов ssh: %d" % len(cl))
        for c in cl:
            say("        — вызов %d: %s" % (c["n"], re.search(r"куда: ([^\r\n]*)", c["text"]).group(1) if "куда:" in c["text"] else "?"))
        ok(len(cl) == 4, "вызовов ssh 4: пароль+ключ на сервер, вход по ключу, настройка, проверка отказа пароля (было %d)" % len(cl))
        if len(cl) >= 4:
            c1, c2, c3, c4 = cl[:4]
            ok("askpass: ответ верный" in c1["text"] and "вошёл: пароль" in c1["text"] and "сценарий ключа: исполняю bash" in c1["text"]
               and "bash: код 0" in c1["text"], "1: вход паролем через askpass, сценарий ключа программы исполнен bash (код 0)")
            ok("askpass-forced=yes" in c1["text"] and "askpass-pipe=yes" in c1["text"],
               "1: SSH_ASKPASS_REQUIRE=force и одноразовое имя канала в окружении ssh")
            ok("вошёл: ключ" in c2["text"] and "опция BatchMode=yes" in c2["text"] and "askpass-present=no" in c2["text"],
               "2: новым соединением — вход по ключу (BatchMode, без askpass)")
            se = read(os.path.join(server_dir, "setup-emul.txt"))
            ok("вошёл: ключ" in c3["text"] and "сценарий настройки: исполняю bash" in c3["text"] and "bash: код 0" in c3["text"],
               "3: сценарий настройки программы исполнен bash по ключу (код 0)")
            ok(re.search(r"setup\.sh вызван: \S*setup\.sh --no-browser\r?$", se, re.M) is not None
               and re.search(r"setup\.sh вызван:.* --browser(\s|$)", se, re.M) is None
               and "с DPkg::Lock::Timeout" in se and "stdin setup.sh: пустой" in se,
               "3: setup.sh вызван с --no-browser (порт 80 закрыт), apt ждёт чужие обновления, stdin сценария не съеден\n        " +
               se.strip().replace("\n", "\n        "))
            ok("вошёл" not in c4["text"] and "rc=255" in c4["text"] and "askpass: запуск" not in c4["text"]
               and "опция PubkeyAuthentication=no" in c4["text"],
               "4: после настройки сервер пароль не спрашивает и не пускает (rc 255)")
        alltext = read(log)
        for opt_ in ("-F none", "StrictHostKeyChecking=accept-new", "IdentitiesOnly=yes", "UserKnownHostsFile="):
            ok(cl and all(opt_ in c["text"] for c in cl), "во всех вызовах ssh: " + opt_)
        khs = re.findall(r"опция UserKnownHostsFile=([^\r\n]*)", alltext)
        ok(khs and all(os.path.normcase(k) == os.path.normcase(os.path.join(txt, "vps", "known_hosts")) for k in khs),
           "known_hosts — свой, в txt\\vps\\ (%s)" % (khs[0] if khs else "нет"))
        # пароль нигде
        cmdlines = re.findall(r"(?:cmdline|askpass: запуск)[^\r\n]*", alltext)
        ok(cmdlines and not any(pw in x for x in cmdlines), "пароля нет в командных строках ssh и askpass (%d строк)" % len(cmdlines))
        ok(cl and all("fixture-password-in-env=no" in c["text"] for c in cl),
           "тестовый пароль отсутствует в окружении каждого ssh")
        ok(srv.env_marker not in alltext and not re.search(r"^env ", alltext, re.M),
           "подставной ssh не записывает значения переменных окружения")
        leak = []
        for base in (txt, fake_dir, server_dir):
            for dp, dn, fn in os.walk(base):
                for n in fn:
                    try:
                        b = open(os.path.join(dp, n), "rb").read()
                    except OSError:
                        continue
                    if pw.encode("utf-8") in b or pw.encode("utf-16-le") in b:
                        leak.append(os.path.join(dp, n))
        ok(not leak, "пароля нет ни в одном файле txt\\ (журнал, vps.txt, ключи), подставы и «сервера»" + (": " + ", ".join(leak) if leak else ""))
        # файлы на «сервере»
        sdir = os.path.join(server_dir, "root-ryadom-setup")
        names = sorted(os.listdir(sdir)) if os.path.isdir(sdir) else []
        ok(names == ["apt-wait.conf", "relay.py", "ryadom-relay.service", "setup.sh"], "на сервере файлы трубы и настройка apt, без .new: %s" % names)
        ak0 = [l for l in read(os.path.join(server_dir, "home", ".ssh", "authorized_keys")).splitlines() if l.strip()]
        ok(len(ak0) == 1 and ak0[0].split()[:2] == read(keyf + ".pub").split()[:2],
           "сценарий программы положил ключ в authorized_keys одной строкой")
        same = [n for n in TRUBA if n in names and sha_file(os.path.join(sdir, n)) == sha_file(os.path.join(ROOT, "vps", n))]
        ok(len(same) == 3, "три файла трубы совпадают с vps\\ байт в байт: %s" % same)
        ok('DPkg::Lock::Timeout "300";' in read(os.path.join(sdir, "apt-wait.conf")), "apt-wait.conf: apt ждёт чужие обновления до 5 минут")
        # vps.txt
        v = read(vps_txt)
        kv = dict(l.split("=", 1) for l in v.splitlines() if "=" in l)
        ok(kv.get("host") == "127.0.0.1" and kv.get("port") == str(PC_PORT) and kv.get("pin") == relay_pin
           and kv.get("secret") == secret and kv.get("browser") == "0" and kv.get("client_port") == str(CL_PORT),
           "txt\\vps.txt: host, port, pin=RELAY_PIN, secret=RELAY_SECRET, browser=0")
        jtxt = journal_since(jr, mark0)
        ok(secret not in jtxt, "пароля трубы (secret) в журнале нет")
        ok(re.search(r"труба: связь с сервером 127\.0\.0\.1:%d есть" % PC_PORT, jtxt) is not None, "труба поднялась против relay.py")
        ok("мастер" in jtxt and "готово" in jtxt, "журнал: строки мастера и «готово»\n        " +
           "\n        ".join(l[l.find("мастер"):][:150] for l in jtxt.splitlines() if "мастер" in l))
        ok(re.search(r"до сервера \d+ мс", d.get("row5", "") + d.get("state", "")) is not None, "«Работает, до сервера N мс»: " + d.get("state", ""))

        # ---- 2. /stat сквозь трубу с отпечатком ----
        say("== /stat через relay.py, TLS устройство↔ПК с закреплением ключа")
        tok = read(os.path.join(txt, "pin.txt")).replace("\ufeff", "").splitlines()[1].strip()
        m = re.search(r"отпечаток ключа этого компьютера ([A-Za-z0-9_-]{43})", jtxt)
        pc_pin = m.group(1) if m else ""
        global fixture_pin, fixture_key
        fixture_pin, fixture_key = pc_pin, app_key()
        mark = size(jr)
        blocked = os.path.join(txt, "vps-apps.txt.new")
        os.mkdir(blocked)
        try:
            code, pair = req("GET", "/test-once")
            single = pair.split()[1] if code == 200 else ""
            status = tls_get("/?pin=" + single, "", work)[0]
            ok(status == 503 and "по одноразовому коду вошло" not in journal_since(jr, mark),
               "Сбой привязки при одноразовом входе не сообщил об успехе")
        finally:
            os.rmdir(blocked)
        ok(tls_get("/stat", tok, work)[0] == 401, "Общий пропуск без привязки к ключу не открывает вход")
        otp = read(os.path.join(txt, "pin.txt")).replace("\ufeff", "").splitlines()[0].strip()
        ok(tls_get("/?pin=" + otp, "", work)[0] == 302, "Приложение впервые вошло по коду ПК")
        code, body, seen = tls_get("/stat", tok, work)
        ok(code == 200 and '"clients"' in body, "/stat с пропуском → %d" % code)
        ok(seen == pc_pin and pc_pin, "отпечаток в рукопожатии = отпечаток ключа ПК из журнала: %s" % seen)
        ok('"relay":"https://127.0.0.1:%d/#k=%s"' % (CL_PORT, pc_pin) in body, "/stat отдаёт порт приложений и #k= этого ПК (их же QR мастера)")
        code, body, seen = tls_get("/stat", "", work)
        ok(code == 401, "/stat без пропуска → %d (труба — не дом)" % code)
        check_link(vps_txt, log, "ok")

        # ---- 3. повтор на том же сервере, путь с ключом ----
        say("== повтор мастера на том же сервере (по ключу)")
        v0 = read(vps_txt)
        mark1 = size(jr)
        n0 = len(calls(log))
        d = master("127.0.0.1")
        ok(d.get("result") == "ok", "повтор дошёл до «Готово»: %s %s\n%s" % (d.get("result"), d.get("error", ""), rows(d)))
        ok(read(keyf + ".pub").strip() == pub0 and mtime(keyf) == mt0 and mt0 > 0, "ключ не пересоздан (тот же .pub, то же время файла)")
        names = sorted(os.listdir(sdir)) if os.path.isdir(sdir) else []
        ok(names == ["apt-wait.conf", "relay.py", "ryadom-relay.service", "setup.sh"] and all(sha_file(os.path.join(sdir, n)) == sha_file(os.path.join(ROOT, "vps", n)) for n in TRUBA),
           "сценарий переложил файлы на место, без .new и копий: %s" % names)
        ok(read(vps_txt) == v0, "txt\\vps.txt тот же, строки не задвоены")
        cl2 = calls(log)[n0:]
        ok(len(cl2) == 2 and all("вошёл: ключ" in c["text"] and "askpass-present=no" in c["text"]
                                and "askpass: запуск" not in c["text"] for c in cl2),
           "повтор: 2 вызова, оба по ключу, пароль не спрашивался")
        j1 = journal_since(jr, mark1)
        ok("труба: включаю" not in j1, "сервер тот же — труба не перезапускалась")
        code, body, seen = tls_get("/stat", tok, work)
        ok(code == 200 and seen == pc_pin, "после повтора /stat через трубу → %d, отпечаток тот же" % code)

        say("== повтор по пути с паролем: сценарий ключа исполняется ещё раз")
        n1 = len(calls(log))
        d = master("127.0.0.1", pw)
        ok(d.get("result") == "ok", "повтор с паролем дошёл до «Готово»: %s %s" % (d.get("result"), d.get("error", "")))
        cl3 = calls(log)[n1:]
        ok(len(cl3) >= 1 and "вошёл: ключ" in cl3[0]["text"] and "сценарий ключа: исполняю bash" in cl3[0]["text"] and "bash: код 0" in cl3[0]["text"],
           "сценарий ключа исполнен снова (ключ уже на сервере — вошёл без пароля)")
        ak = [l for l in read(os.path.join(server_dir, "home", ".ssh", "authorized_keys")).splitlines() if l.strip()]
        ok(len(ak) == 1, "в authorized_keys ключ по-прежнему один раз (строк: %d)" % len(ak))

        # ---- 4. перезапуск копии: ключ живёт в txt\vps ----
        say("== перезапуск копии")
        srv.stop()
        if not ok(srv.start(), "копия снова поднялась"):
            return 2
        ok(wait(lambda: re.search(r"труба: связь с сервером 127\.0\.0\.1:%d есть" % PC_PORT, journal_since(jr, mark1)) is not None, 20),
           "труба поднялась сама из txt\\vps.txt")
        restored = parse(req("GET", "/test-master")[1])
        ok(restored.get("step") == "5" and restored.get("ready") == "0",
           "при запуске из файла есть экран сервера, но один CTRL не означает «Готово»")
        check_link(vps_txt, log, "ok")

        # ---- 5. ошибки: у каждой своя строка, рабочая труба цела ----
        say("== ошибки: своя строка у каждой, txt\\vps.txt и труба не тронуты")
        cases = [
            ("timeout", "203.0.113.9", None, "не отвечает"),
            ("refused", "203.0.113.9", None, "SSH закрыт"),
            ("noresolve", "nosuch.example.invalid", None, "не находится"),
            ("reset", "203.0.113.9", None, "оборвал соединение"),
            ("denied", "203.0.113.9", None, "не принял ключ"),
            ("hostkey", "203.0.113.9", None, "Ключ сервера изменился"),
            ("notroot", "203.0.113.9", None, "root"),
            ("noos", "203.0.113.9", None, "Ubuntu"),
            ("nospace", "203.0.113.9", None, "место"),
            ("nopython", "203.0.113.9", None, "Python"),
            ("aptlock", "203.0.113.9", None, "обновлени"),
            ("servicefail", "203.0.113.9", None, "не запустилась"),
            ("badcopy", "203.0.113.9", None, "испорчен"),
            ("noreply", "203.0.113.9", None, "не выдал"),
            ("wrongpass", "203.0.113.9", "not-" + pw, "Пароль не подошёл"),
            ("nopassword", "203.0.113.9", pw, "по паролю"),
        ]
        texts = {}
        for sc, ip, p, want in cases:
            fake_cfg(fake_dir, server_dir, log, sc, relay_pin, secret, pw_sha)
            d = master(ip, p)
            e = d.get("error", "")
            texts[sc] = e
            ok(d.get("result") == "fail" and want.lower() in e.lower(), "%-11s → «%s»" % (sc, e))
        ok(len(set(texts.values())) == len(texts), "все %d строк ошибок разные" % len(texts))
        fake_cfg(fake_dir, server_dir, log, "ok", relay_pin, secret, pw_sha)
        for ip, want in (("10.0.0.5", "домашней сети"), ("не адрес", "Не похоже на адрес"), ("", "Впиши")):
            d = master(ip)
            ok(d.get("result") == "fail" and want.lower() in d.get("error", "").lower(), "ввод «%s» → «%s»" % (ip, d.get("error", "")))
        ok(read(vps_txt) == v0, "после всех ошибок txt\\vps.txt прежний")
        code, body, seen = tls_get("/stat", tok, work)
        ok(code == 200 and seen == pc_pin, "после всех ошибок труба работает: /stat → %d" % code)
        leak = [os.path.join(dp, n) for base in (txt,) for dp, dn, fn in os.walk(base) for n in fn
                if pw.encode() in open(os.path.join(dp, n), "rb").read()]
        ok(not leak, "и после неверного пароля — пароля нет в txt\\" + (": " + ", ".join(leak) if leak else ""))
        jall = journal_since(jr, mark0)
        ok(secret not in jall and pw not in jall and ("not-" + pw) not in jall, "в журнале нет ни секрета трубы, ни паролей")

        # ---- 6. Новый сервер принимает ПК, но порт устройств недоступен ----
        say("== смена сервера при недоступном клиентском порте")
        d = master("127.0.0.1")
        ok(d.get("result") == "ok" and d.get("step") == "5" and d.get("ready") == "1",
           "прежний сервер прошёл сквозную проверку")
        # Второй relay слушает клиентов на другом порту. Порт, куда пойдёт мастер,
        # удерживаем без listen, чтобы на нём точно не оказалось чужой программы.
        with reserve(OTHER_HOST, CL_PORT) as listener:
            other, pin2, secret2, log2 = start_relay(os.path.join(stand, "relay2"), OTHER_HOST, OTHER_CL_PORT)
            try:
                ok(pin2 != relay_pin and secret2 != secret, "отдельные ключ и пароль второй трубы")
                fake_cfg(fake_dir, server_dir, log, "ok", pin2, secret2, pw_sha)
                old_mark = size(rlog)
                blocked_client(log2, txt, True)
                ok("управляющее соединение" not in journal_since(rlog, old_mark),
                   "прежний CTRL не закрывался и не заменялся")
                code, body, seen = tls_get("/stat", tok, work)
                ok(code == 200 and seen == pc_pin and '"relay":"https://127.0.0.1:%d/#k=%s"' % (CL_PORT, pc_pin) in body,
                   "после ошибки /stat доступен через прежний сервер с прежним отпечатком и адресом")
                ok(tls_get("/stat", "", work)[0] == 401, "без пропуска по-прежнему отказ")
                ok(secret2 not in journal_since(jr, mark0), "пароля второй трубы в журнале нет")
                fake_cfg(fake_dir, server_dir, log, "ok", relay_pin, secret, pw_sha)
                d = master("127.0.0.1")
                ok(d.get("result") == "ok" and d.get("ready") == "1" and d.get("step") == "5",
                   "успешная повторная проверка снимает ошибку")

                say("== первая настройка при недоступном клиентском порте")
                srv.stop()
                fresh = os.path.join(stand, "first")
                os.mkdir(fresh)
                srv = Srv(copy_server(exe, fresh), fake_dir)
                fake_cfg(fake_dir, os.path.join(fresh, "server"), log, "ok", pin2, secret2, pw_sha)
                if not ok(srv.start(), "отдельная чистая копия запущена"):
                    return 2
                blocked_client(log2, os.path.join(fresh, "txt"), False, pw)
                srv.stop()
                if not ok(srv.start(), "чистая копия перезапущена"):
                    return 2
                initial = parse(req("GET", "/test-master")[1])
                ok(initial.get("step") == "1" and initial.get("ready") == "0" and initial.get("state") == "",
                   "после перезапуска нет недопроверенного сервера, мастер начинается с первого шага")

                say("== другое имя, ошибочная маршрутизация и отмена")
                srv.stop()
                srv = Srv(srv_exe, fake_dir)
                if not ok(srv.start(), "возврат к копии с прежним сервером"):
                    return 2
                fake_cfg(fake_dir, server_dir, log, "ok", relay_pin, secret, pw_sha)
                ok(master("127.0.0.1").get("ready") == "1", "прежняя труба снова проверена")
                reconnect_ctrl(stand, secret, jr)
                old_mark = size(rlog)
                new_mark = size(log2)
                d = master(OTHER_HOST)
                ok(d.get("result") == "fail" and "под другим именем" in d.get("error", "")
                   and "управляющее соединение" not in journal_since(rlog, old_mark)
                   and "управляющее соединение" not in journal_since(log2, new_mark),
                   "другое имя с теми же реквизитами не открывает второй CTRL")
                fake_cfg(fake_dir, server_dir, log, "ok", pin2, secret2, pw_sha)
                wrong_route(listener, txt, tok, work)

                say("== закрытие доступа во время SSH")
                fake_cfg(fake_dir, server_dir, log, "pausesetup", relay_pin, secret, pw_sha)
                mark = size(jr)
                before = sha_file(vps_txt)
                ok(req("POST", "/test-master", "ip=127.0.0.1") == (200, "ok"), "повтор начат")
                try:
                    if not ok(wait(lambda: os.path.exists(os.path.join(server_dir, "ssh-wait")), 20),
                              "подставной SSH дошёл до настройки"):
                        return 2
                    check_link(vps_txt, log, "")
                    ok(req("POST", "/test-master?stop=1", "") == (200, "ok"), "доступ закрыт до ответа SSH")
                finally:
                    with open(os.path.join(server_dir, "ssh-go"), "x"):
                        pass
                ok(wait(lambda: "мастер: не вышло — Доступ к компьютеру закрыт" in journal_since(jr, mark), 30)
                   and srv.p.poll() is None and not owns_listeners(srv.p, "127.0.0.1", PORT) and sha_file(vps_txt) == before,
                   "после ответа SSH мастер не открыл доступ заново и не изменил файл")

                say("== смена IP того же VPS при недоступном старом адресе")
                srv.stop()
                unavailable = "127.0.0.3"
                with reserve(unavailable, PC_PORT):
                    prior = read(vps_txt).replace("host=127.0.0.1", "host=" + unavailable)
                    if "host=" + unavailable not in prior:
                        raise RuntimeError("Не найден прежний адрес тестового сервера")
                    with open(vps_txt, "w", encoding="utf-8") as f:
                        f.write(prior)
                    fake_cfg(fake_dir, server_dir, log, "ok", relay_pin, secret, pw_sha)
                    if not ok(srv.start(), "запущена копия с недоступным старым адресом"):
                        return 2
                    ok(wait(lambda: parse(req("GET", "/test-master")[1]).get("state", "").startswith("нет связи"), 15),
                       "старая труба не отвечает")
                    check_link(vps_txt, log, "fail")
                    d = master("127.0.0.1")
                    ok(d.get("ready") == "1" and "host=127.0.0.1" in read(vps_txt)
                       and tls_get("/stat", tok, work)[0] == 200,
                       "новый адрес с прежним ключом проверен и сохранён")
            finally:
                stop_relay(other)
    finally:
        srv.stop()
        stop_relay(relay)

    # ---- снимки окна мастера ----
    if snimki:
        say("== снимки мастера (--shot) → " + snimki)
        sd = os.path.join(stand, "shot")
        r = subprocess.run([srv_exe, *TEST_ARGS, "--shot", sd], cwd=stand, timeout=600)
        os.makedirs(snimki, exist_ok=True)
        got = sorted(f for f in os.listdir(sd) if f.startswith("master")) if os.path.isdir(sd) else []
        for f in got:
            shutil.copyfile(os.path.join(sd, f), os.path.join(snimki, f))
        errs = [f for f in got if f.endswith(".txt")]
        ok(got and not errs, "снимков мастера: %d %s" % (len(got), ("ошибки: " + ", ".join(errs)) if errs else ""))

    say("ИТОГ: всё прошло" if fails == 0 else "ИТОГ: не прошло проверок: %d" % fails)
    return 0 if fails == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
