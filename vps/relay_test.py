#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Проверки трубы relay.py по договору PROTOKOL.md.

Каждая проверка поднимает relay.py отдельным процессом на петле (порты 18xxx),
подставной «ПК» (TLS-клиент с секретом: CTRL + SPARE, сверяет отпечаток сервера)
и подставных клиентов. Только стандартная библиотека Python; нужен openssl
(есть в Git для Windows и в любом образе Linux) — им создаётся ключ сервера
той же командой, что в setup.sh.

Запуск:  python vps/relay_test.py
После каждой проверки журнал трубы сверяется: в нём нет ни секрета, ни метки
из содержимого трафика.
"""
import asyncio
import base64
import hashlib
import importlib.util
import json
import os
import random
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
RELAY = os.path.join(HERE, "relay.py")
SETUP = os.path.join(HERE, "setup.sh")
SECRET = os.urandom(32).hex()
MARK = b"GET /tajna-metka-trafika HTTP/1.1\r\nCookie: t=metka\r\n\r\n"  # в журнал попадать не должна
BIG = 50 << 20  # 50 МБ


def find_openssl():
    p = shutil.which("openssl")
    for c in (p, r"C:\Program Files\Git\mingw64\bin\openssl.exe", r"C:\Program Files\Git\usr\bin\openssl.exe"):
        if c and os.path.exists(c):
            return c
    return None


OPENSSL = find_openssl()
# На Windows bash из PATH может оказаться запускалкой WSL — берём только bash из Git.
BASH = r"C:\Program Files\Git\bin\bash.exe" if os.name == "nt" else shutil.which("bash")
if BASH and not os.path.exists(BASH):
    BASH = None
TMP = tempfile.mkdtemp(prefix="ryadom-relay-test-")
CERT = os.path.join(TMP, "relay.pem")
KEY = os.path.join(TMP, "relay.key")
PIN = None


def run(args, data=None):
    p = subprocess.run(args, input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if p.returncode != 0:
        raise AssertionError("%s: код %d\n%s" % (args[0], p.returncode, p.stderr.decode("utf-8", "replace")))
    return p.stdout


def b64url(raw):
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode()


def _tlv(buf, i):
    """Один элемент DER: (тег, начало значения, конец элемента)."""
    tag, ln, j = buf[i], buf[i + 1], i + 2
    if ln & 0x80:
        n = ln & 0x7F
        ln, j = int.from_bytes(buf[j:j + n], "big"), j + n
    return tag, j, j + ln


def spki_pin(cert_der):
    """Отпечаток по договору: SHA-256 от DER SubjectPublicKeyInfo, base64url без '='."""
    _, v, _ = _tlv(cert_der, 0)          # Certificate
    _, i, _ = _tlv(cert_der, v)          # tbsCertificate
    tag, _, end = _tlv(cert_der, i)
    if tag == 0xA0:                      # [0] version
        i = end
    for _ in range(5):                   # serial, signature, issuer, validity, subject
        i = _tlv(cert_der, i)[2]
    _, _, end = _tlv(cert_der, i)        # subjectPublicKeyInfo — целиком, с тегом
    return b64url(hashlib.sha256(cert_der[i:end]).digest())


def setUpModule():
    global PIN
    if not OPENSSL:
        raise RuntimeError("нужен openssl (Git для Windows или пакет openssl)")
    # Та же команда, что в setup.sh (make_cert).
    run([OPENSSL, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-sha256", "-days", "3650",
         "-subj", "/CN=ryadom-relay", "-keyout", KEY, "-out", CERT])
    with open(CERT) as f:
        PIN = spki_pin(ssl.PEM_cert_to_DER_cert(f.read()))


def tearDownModule():
    shutil.rmtree(TMP, ignore_errors=True)


def peak_mem(pid):
    """Пик памяти процесса в байтах (Windows — PeakWorkingSet, Linux — VmHWM); None, если не узнать."""
    try:
        if os.name == "nt":
            import ctypes
            from ctypes import wintypes as wt

            class PMC(ctypes.Structure):
                _fields_ = [("cb", wt.DWORD), ("PageFaultCount", wt.DWORD)] + [
                    (n, ctypes.c_size_t) for n in (
                        "PeakWorkingSetSize", "WorkingSetSize", "QuotaPeakPagedPoolUsage",
                        "QuotaPagedPoolUsage", "QuotaPeakNonPagedPoolUsage", "QuotaNonPagedPoolUsage",
                        "PagefileUsage", "PeakPagefileUsage")]
            k32 = ctypes.WinDLL("kernel32", use_last_error=True)
            k32.OpenProcess.restype = wt.HANDLE
            k32.OpenProcess.argtypes = [wt.DWORD, wt.BOOL, wt.DWORD]
            k32.K32GetProcessMemoryInfo.argtypes = [wt.HANDLE, ctypes.POINTER(PMC), wt.DWORD]
            k32.CloseHandle.argtypes = [wt.HANDLE]
            h = k32.OpenProcess(0x1000, False, pid)  # PROCESS_QUERY_LIMITED_INFORMATION
            if not h:
                return None
            try:
                m = PMC()
                m.cb = ctypes.sizeof(PMC)
                if not k32.K32GetProcessMemoryInfo(h, ctypes.byref(m), m.cb):
                    return None
                return m.PeakWorkingSetSize
            finally:
                k32.CloseHandle(h)
        with open("/proc/%d/status" % pid) as f:
            for line in f:
                if line.startswith("VmHWM:"):
                    return int(line.split()[1]) * 1024
    except Exception:
        return None
    return None


OPEN = []    # всё, что открыла проверка: закрывается после неё


def keep(*objs):
    OPEN.extend(objs)
    return objs[0] if len(objs) == 1 else objs


PORTS = [18400]


def free_port():
    while PORTS[0] < 18999:
        PORTS[0] += 1
        s = socket.socket()
        try:
            s.bind(("127.0.0.1", PORTS[0]))
            return PORTS[0]
        except OSError:
            continue
        finally:
            s.close()
    raise RuntimeError("нет свободных портов 18xxx")


def can_bind(addr, family=socket.AF_INET):
    s = socket.socket(family)
    try:
        s.bind((addr, 0))
        return True
    except OSError:
        return False
    finally:
        s.close()


class Relay:
    """relay.py отдельным процессом с временным конфигом."""

    def __init__(self, **over):
        self.pc_port, self.client_port, self.http_port = free_port(), free_port(), free_port()
        cfg = {"secret": SECRET, "cert": CERT, "key": KEY, "listen": ["127.0.0.1"],
               "pc_port": self.pc_port, "client_port": self.client_port, "http_port": self.http_port}
        cfg.update(over)
        self.pc_port, self.client_port = cfg["pc_port"], cfg["client_port"]
        d = tempfile.mkdtemp(dir=TMP)
        self.cfg_path = os.path.join(d, "relay.json")
        self.log_path = os.path.join(d, "relay.log")
        with open(self.cfg_path, "w") as f:
            json.dump(cfg, f)
        self.logf = open(self.log_path, "wb")
        self.proc = subprocess.Popen([sys.executable, RELAY, "--config", self.cfg_path],
                                     stdout=self.logf, stderr=subprocess.STDOUT)
        deadline = time.monotonic() + 15
        while "запущена" not in self.log():
            if self.proc.poll() is not None:
                raise AssertionError("relay.py не запустился (код %s):\n%s" % (self.proc.returncode, self.log()))
            if time.monotonic() > deadline:
                raise AssertionError("relay.py не сообщил о запуске за 15 с:\n" + self.log())
            time.sleep(0.05)

    def log(self):
        with open(self.log_path, "rb") as f:
            return f.read().decode("utf-8", "replace")

    def stop(self):
        if self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(10)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait(10)
        self.logf.close()
        text = self.log()
        if SECRET in text:
            raise AssertionError("секрет попал в журнал трубы")
        if b"tajna-metka" in text.encode() or "t=metka" in text:
            raise AssertionError("содержимое трафика попало в журнал трубы")
        return text


def tls_ctx():
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False          # имя не сверяется, сверяется отпечаток
    ctx.verify_mode = ssl.CERT_NONE
    return ctx


async def pc_connect(relay, line):
    """TLS до pc_port как ПК: сверить отпечаток, послать первую строку."""
    if relay.pc_port == relay.client_port:
        sock = socket.socket()
        sock.setblocking(False)
        loop = asyncio.get_running_loop()
        await loop.sock_connect(sock, ("127.0.0.1", relay.pc_port))
        await loop.sock_sendall(sock, b"RYADOM2\n")
        r, w = await asyncio.open_connection(sock=sock, ssl=tls_ctx(), server_hostname="localhost")
    else:
        r, w = await asyncio.open_connection("127.0.0.1", relay.pc_port, ssl=tls_ctx())
    keep(w)
    der = w.get_extra_info("ssl_object").getpeercert(binary_form=True)
    if spki_pin(der) != PIN:
        w.transport.abort()
        raise AssertionError("ПК: отпечаток ключа сервера не совпал")
    if line:
        w.write(line)
        await w.drain()
    return r, w


async def read_closed(r, limit):
    """Ждёт закрытия: (всё, что пришло, через сколько секунд закрыли). Не закрыли за limit — AssertionError."""
    t0, got = time.monotonic(), b""
    try:
        while True:
            d = await asyncio.wait_for(r.read(4096), limit - (time.monotonic() - t0))
            if not d:
                break
            got += d
    except asyncio.TimeoutError:
        raise AssertionError("соединение не закрыли за %.1f с" % limit)
    except (ConnectionError, OSError, ssl.SSLError):
        pass
    return got, time.monotonic() - t0


class Ctrl:
    def __init__(self, pc, r, w, answer):
        self.pc, self.r, self.w, self.answer = pc, r, w, answer
        self.lines, self.need, self.closed_at = [], 0, None
        self.closed, self.need_ev, self.stats = asyncio.Event(), asyncio.Event(), asyncio.Queue()
        self.task = keep(asyncio.ensure_future(self.loop()))

    async def loop(self):
        try:
            while True:
                line = await self.r.readline()
                if not line:
                    break
                line = line.rstrip(b"\n")
                self.lines.append(line)
                if line == b"PING" and self.answer:
                    self.w.write(b"PONG\n")
                elif line.startswith(b"STAT "):
                    self.stats.put_nowait(json.loads(line[5:].decode()))
                elif line.startswith(b"NEED "):
                    n = int(line[5:])
                    self.need += n
                    self.need_ev.set()
                    if self.pc.auto:
                        for _ in range(n):
                            self.pc.bg(self.pc.spare())
        except (ConnectionError, OSError, ssl.SSLError, ValueError):
            pass
        finally:
            self.closed_at = time.monotonic()
            self.closed.set()

    async def stat(self):
        self.w.write(b"STAT\n")
        return await asyncio.wait_for(self.stats.get(), 3)

    async def wait_spares(self, n, limit=3.0):
        t0, st = time.monotonic(), None
        while time.monotonic() - t0 < limit:
            st = await self.stat()
            if st["spares"] == n:
                return st
            await asyncio.sleep(0.05)
        raise AssertionError("запасных %s, ждали %d" % (st and st["spares"], n))


class Spare:
    def __init__(self, pc, r, w, mode):
        self.pc, self.r, self.w, self.mode = pc, r, w, mode
        self.proxy = asyncio.get_running_loop().create_future()
        self.got, self.closed = bytearray(), asyncio.Event()
        self.task = keep(asyncio.ensure_future(self.loop()))

    async def loop(self):
        try:
            line = await self.r.readuntil(b"\r\n")
            self.proxy.set_result(line)
            if self.pc.auto:
                self.pc.bg(self.pc.spare())   # как настоящий ПК: взамен занятого — новое
            if self.mode != "echo":
                return                        # дальше читает сама проверка
            while True:
                d = await self.r.read(65536)
                if not d:
                    break
                self.got += d
                self.w.write(d)
                await self.w.drain()
        except (asyncio.IncompleteReadError, ConnectionError, OSError, ssl.SSLError):
            pass
        finally:
            if self.mode == "echo" or not self.proxy.done():
                self.closed.set()


class FakePC:
    def __init__(self, relay, auto=False):
        self.relay, self.auto, self.spares, self.tasks = relay, auto, [], set()

    def bg(self, coro):
        keep(asyncio.ensure_future(coro))

    async def ctrl(self, answer=True):
        r, w = await pc_connect(self.relay, b"RYADOM1 CTRL %s\n" % SECRET.encode())
        ok = await asyncio.wait_for(r.readline(), 3)
        if ok != b"OK 1\n":
            raise AssertionError("на CTRL ответили %r" % ok)
        return Ctrl(self, r, w, answer)

    async def spare(self, mode="echo"):
        r, w = await pc_connect(self.relay, b"RYADOM1 SPARE %s\n" % SECRET.encode())
        s = Spare(self, r, w, mode)
        self.spares.append(s)
        return s


async def open_client(relay, src="127.0.0.1", port=None, host="127.0.0.1"):
    r, w = await asyncio.open_connection(host, port or relay.client_port, local_addr=(src, 0))
    keep(w)
    return r, w


async def probe(r, w, limit=3.0):
    """Клиент пропущен и связан с ПК: эхо вернулось. Закрыли — False."""
    try:
        w.write(b"?")
        await w.drain()
        return await asyncio.wait_for(r.readexactly(1), limit) == b"?"
    except (asyncio.IncompleteReadError, ConnectionError, OSError):
        return False


async def push(w, data, count, step=256 << 10):
    for off in range(0, len(data), step):
        w.write(data[off:off + step])
        await w.drain()
        count[0] = min(off + step, len(data))


async def read_hash(r, n):
    h, got = hashlib.sha256(), 0
    while got < n:
        d = await asyncio.wait_for(r.read(1 << 20), 30)
        if not d:
            break
        h.update(d)
        got += len(d)
    return h.hexdigest(), got


class Case(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        asyncio.get_running_loop().set_debug(False)   # unittest включает отладку asyncio: лишний шум

    async def asyncTearDown(self):
        tasks = [o for o in OPEN if isinstance(o, asyncio.Future)]
        for o in OPEN:
            if isinstance(o, asyncio.Future):
                o.cancel()
            else:
                o.transport.abort()
        OPEN.clear()
        await asyncio.gather(*tasks, return_exceptions=True)
        await asyncio.sleep(0.05)

    def relay(self, **over):
        r = Relay(**over)
        self.addCleanup(r.stop)
        return r


class T1Contract(unittest.TestCase):
    def test_defaults_match_protocol(self):
        """Числа по умолчанию — как в договоре."""
        spec = importlib.util.spec_from_file_location("relay_mod", RELAY)
        m = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(m)
        want = {"pc_port": 8443, "client_port": 443, "http_port": 80, "browser": False,
                "max_spares": 32, "need_wait": 5, "ping_interval": 15, "pong_timeout": 45,
                "hello_timeout": 10, "bad_delay": 1, "bad_log_every": 60,
                "per_ip_max": 64, "per_ip_new": 30, "per_ip_window": 10, "max_clients": 512}
        for k, v in want.items():
            self.assertEqual(m.DEFAULTS[k], v, k)

    def test_config_check(self):
        """--check: годный конфиг — код 0; плохой секрет — код 2, и сам он в выводе не появляется."""
        d = tempfile.mkdtemp(dir=TMP)
        p = os.path.join(d, "relay.json")
        for sec, code in ((SECRET, 0), (SECRET[:63] + "z", 2), (SECRET + "0", 2)):
            with open(p, "w") as f:
                json.dump({"secret": sec, "cert": CERT, "key": KEY}, f)
            out = subprocess.run([sys.executable, RELAY, "--config", p, "--check"],
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            self.assertEqual(out.returncode, code, out.stdout.decode("utf-8", "replace"))
            self.assertNotIn(sec[:40].encode(), out.stdout)

    def test_pin_same_as_openssl_and_setup_sh(self):
        """Отпечаток: разбор DER здесь == openssl (x509 -pubkey | pkey -outform DER) == setup.sh --pin."""
        pub = run([OPENSSL, "x509", "-in", CERT, "-noout", "-pubkey"])
        der = run([OPENSSL, "pkey", "-pubin", "-outform", "DER"], pub)
        self.assertEqual(b64url(hashlib.sha256(der).digest()), PIN)
        if not BASH:
            print("\n  [нет bash — setup.sh --pin не сверен]", file=sys.stderr)
            return
        out = run([BASH, SETUP, "--pin", CERT.replace("\\", "/")]).decode().strip()
        self.assertEqual(out, PIN)


class TSinglePort(Case):
    async def test_roles(self):
        port = free_port()
        relay = self.relay(pc_port=port, client_port=port, bad_delay=0.05)
        pc = FakePC(relay)
        ctrl = await pc.ctrl()
        spare = await pc.spare()
        await ctrl.wait_spares(1)
        bad, _ = await pc_connect(relay, b"RYADOM1 CTRL " + b"0"*64 + b"\n")
        self.assertEqual((await read_closed(bad, 2))[0], b"")
        for prefix in (b"GET / HTTP/1.1\r\n", b"RYADOM3\n"):
            r, w = await open_client(relay)
            w.write(prefix)
            self.assertEqual((await read_closed(r, 2))[0], b"")
        self.assertFalse(spare.proxy.done())
        r, w = await open_client(relay)
        w.write(b"\x16")
        await w.drain()
        self.assertTrue((await asyncio.wait_for(spare.proxy, 3)).endswith(b" %d\r\n" % port))
        w.write(MARK)
        self.assertEqual(await asyncio.wait_for(r.readexactly(1+len(MARK)), 3), b"\x16"+MARK)

class T2Pairs(Case):
    async def test_three_clients_three_spares_and_proxy_line(self):
        """3 клиента разом → 3 разных запасных, самые свежие; точная строка PROXY (TCP4)."""
        r = self.relay()
        pc = FakePC(r)
        ctrl = await pc.ctrl()
        sp = []
        for i in range(4):
            sp.append(await pc.spare())
            await ctrl.wait_spares(i + 1)
        srcs = ["127.0.0.1", "127.0.0.2", "127.0.0.3"] if can_bind("127.0.0.2") else ["127.0.0.1"] * 3

        async def one(i):
            cr, cw = await open_client(r, srcs[i])
            msg = b"client-%d|" % i + MARK
            cw.write(msg)
            await cw.drain()
            echo = await asyncio.wait_for(cr.readexactly(len(msg)), 5)
            return i, msg, echo, cw.get_extra_info("sockname"), cw

        res = await asyncio.gather(*(one(i) for i in range(3)))
        used = [s for s in sp if s.proxy.done()]
        self.assertEqual(len(used), 3, "каждому клиенту — своё соединение до ПК")
        self.assertFalse(sp[0].proxy.done(), "берутся самые свежие запасные, старое остаётся")
        for i, msg, echo, sock, _ in res:
            self.assertEqual(echo, msg, "байты не изменены")
            owners = [s for s in sp if bytes(s.got).startswith(b"client-%d|" % i)]
            self.assertEqual(len(owners), 1)
            want = ("PROXY TCP4 %s 127.0.0.1 %d %d\r\n" % (sock[0], sock[1], r.client_port)).encode()
            self.assertEqual(owners[0].proxy.result(), want)
            self.assertEqual(bytes(owners[0].got), msg, "в запасное пришёл ровно поток своего клиента")
        st = await ctrl.stat()
        self.assertEqual(set(st), {"spares", "clients", "uptime", "version"})
        self.assertEqual((st["spares"], st["clients"]), (1, 3))
        for *_, cw in res:
            cw.close()

    async def test_freshest_first_and_dead_spare_dropped(self):
        """Берётся самое свежее; закрытое ПК запасное выбывает и не достаётся клиенту."""
        r = self.relay()
        pc = FakePC(r)
        ctrl = await pc.ctrl()
        s = []
        for i in range(3):
            s.append(await pc.spare())
            await ctrl.wait_spares(i + 1)
        c1 = await open_client(r)
        self.assertTrue(await probe(*c1))
        self.assertEqual([x.proxy.done() for x in s], [False, False, True])
        s[1].w.close()                              # ПК закрыл запасное
        await ctrl.wait_spares(1)
        c2 = await open_client(r)
        self.assertTrue(await probe(*c2))
        self.assertTrue(s[0].proxy.done(), "живое старое, мёртвое пропущено")
        self.assertFalse(s[1].proxy.done())

    async def test_proxy_line_ipv6(self):
        """Клиент по IPv6 → строка PROXY TCP6."""
        if not can_bind("::1", socket.AF_INET6):
            self.skipTest("нет IPv6 на петле")
        r = self.relay(listen=["127.0.0.1", "::1"])
        pc = FakePC(r)
        await pc.ctrl()
        s = await pc.spare()
        cr, cw = await open_client(r, src="::1", host="::1")
        self.assertTrue(await probe(cr, cw))
        sock = cw.get_extra_info("sockname")
        self.assertEqual(s.proxy.result(), ("PROXY TCP6 ::1 ::1 %d %d\r\n" % (sock[1], r.client_port)).encode())

    async def test_http_port_only_with_browser(self):
        """Порт 80 слушается только при browser=true, в PROXY — его номер."""
        r = self.relay(browser=True)
        pc = FakePC(r)
        await pc.ctrl()
        s = await pc.spare()
        cr, cw = await open_client(r, port=r.http_port)
        self.assertTrue(await probe(cr, cw))
        sock = cw.get_extra_info("sockname")
        self.assertEqual(s.proxy.result(), ("PROXY TCP4 127.0.0.1 127.0.0.1 %d %d\r\n" % (sock[1], r.http_port)).encode())
        r2 = self.relay(browser=False)
        with self.assertRaises((OSError, asyncio.TimeoutError)):
            await asyncio.wait_for(open_client(r2, port=r2.http_port), 5)


class T3Stream(Case):
    async def test_big_stream_both_ways_backpressure(self):
        """50 МБ в каждую сторону без изменений; пока получатель не читает, труба не копит поток в памяти."""
        r = self.relay()
        pc = FakePC(r)
        await pc.ctrl()
        s = await pc.spare(mode="raw")
        cr, cw = await open_client(r)
        await asyncio.sleep(0.5)
        base = peak_mem(r.proc.pid)
        data = MARK + random.Random(7).randbytes(BIG - len(MARK))
        want = hashlib.sha256(data).hexdigest()
        res = {}
        for name, (w, rd) in (("клиент→ПК", (cw, s.r)), ("ПК→клиент", (s.w, cr))):
            cnt = [0]
            t = asyncio.ensure_future(push(w, data, cnt))
            if name == "клиент→ПК":
                await asyncio.wait_for(asyncio.shield(s.proxy), 5)
            await asyncio.sleep(1.5)                 # получатель не читает
            res[name] = cnt[0]
            got_hash, got = await read_hash(rd, BIG)
            await asyncio.wait_for(t, 30)
            self.assertEqual(got, BIG, name)
            self.assertEqual(got_hash, want, name + ": байты изменены")
        peak = peak_mem(r.proc.pid)
        grow = (peak - base) if (peak and base) else None
        print("\n  [поток] за паузу 1,5 с отправитель протолкнул: %s; пик памяти трубы: %s" % (
            ", ".join("%s %.1f МБ" % (k, v / 1048576) for k, v in res.items()),
            "+%.1f МБ (до %.1f МБ)" % (grow / 1048576, peak / 1048576) if grow is not None else "не измерить"),
            file=sys.stderr)
        for k, v in res.items():
            self.assertLess(v, 20 << 20, k + ": труба приняла слишком много, пока получатель стоял")
        if grow is not None:
            self.assertLess(grow, 25 << 20, "память трубы раздулась")


class T4Need(Case):
    async def test_need_then_spare_arrives(self):
        """Запасных нет → NEED по управляющему; ПК донёс запасное → клиента связали."""
        r = self.relay(need_wait=3.0)
        pc = FakePC(r)
        ctrl = await pc.ctrl()
        cr, cw = await open_client(r)
        await asyncio.wait_for(ctrl.need_ev.wait(), 2)
        self.assertEqual(ctrl.need, 1)
        await asyncio.sleep(0.3)
        s = await pc.spare()
        self.assertTrue(await probe(cr, cw))
        self.assertTrue(s.proxy.done())

    async def test_need_sum_and_wait_limit(self):
        """3 клиента без запасных → NEED на 3; не дождались need_wait — закрыты."""
        r = self.relay(need_wait=1.0)
        pc = FakePC(r)
        ctrl = await pc.ctrl()
        cl = [await open_client(r) for _ in range(3)]
        res = await asyncio.gather(*(read_closed(c[0], 4) for c in cl))
        for got, el in res:
            self.assertEqual(got, b"")
            self.assertGreaterEqual(el, 0.8)
            self.assertLess(el, 2.5)
        self.assertEqual(ctrl.need, 3)


class T5Hello(Case):
    async def test_bad_secret_and_bad_line(self):
        """Чужой секрет и не та строка → без ответа, закрыть через bad_delay; молчание → hello_timeout."""
        r = self.relay(bad_delay=0.4, hello_timeout=1.0)
        pc = FakePC(r)
        ctrl = await pc.ctrl()
        bad = [("неверный секрет", b"RYADOM1 SPARE %s\n" % (b"0" * 64)),
               ("неверный секрет CTRL", b"RYADOM1 CTRL %s\n" % os.urandom(32).hex().encode()),
               ("не то слово", b"RYADOM1 BOGUS %s\n" % SECRET.encode()),
               ("лишнее поле", b"RYADOM1 SPARE %s x\n" % SECRET.encode()),
               ("не та версия", b"RYADOM2 SPARE %s\n" % SECRET.encode()),
               ("чужая строка", b"GET / HTTP/1.1\n"),
               ("длинная строка", b"A" * 300)]
        for name, line in bad:
            rr, ww = await pc_connect(r, line)
            got, el = await read_closed(rr, 5)
            self.assertEqual(got, b"", name)
            self.assertGreaterEqual(el, 0.3, name + ": закрыли без паузы")
            self.assertLess(el, 0.95, name + ": пауза слишком длинная")
        rr, ww = await pc_connect(r, b"")
        got, el = await read_closed(rr, 5)
        self.assertEqual(got, b"")
        self.assertGreaterEqual(el, 0.9, "молчание: закрыли раньше hello_timeout")
        self.assertLess(el, 2.5, "молчание: не закрыли по hello_timeout")
        self.assertEqual((await ctrl.stat())["spares"], 0, "чужие запасные не приняты")
        self.assertFalse(ctrl.closed.is_set(), "чужое CTRL не заменило настоящее")
        self.assertEqual(r.log().count("отказ ПК 127.0.0.1"), 1, "строка об отказе — не чаще раза в минуту на адрес")


class T6Ctrl(Case):
    async def test_ping_pong_and_close_without_pong(self):
        """PING по таймеру; на PONG живёт; без PONG — закрыть через pong_timeout."""
        r = self.relay(ping_interval=0.2, pong_timeout=0.7)
        pc = FakePC(r)
        a = await pc.ctrl(answer=True)
        await asyncio.sleep(2.0)
        self.assertFalse(a.closed.is_set(), "отвечающее CTRL закрыли")
        self.assertGreaterEqual(a.lines.count(b"PING"), 5)
        t0 = time.monotonic()
        b = await pc.ctrl(answer=False)
        await asyncio.wait_for(b.closed.wait(), 4)
        el = b.closed_at - t0
        self.assertIn(b"PING", b.lines)
        self.assertGreaterEqual(el, 0.6, "закрыли раньше pong_timeout")
        self.assertLess(el, 1.8, "не закрыли после pong_timeout")

    async def test_new_ctrl_replaces_old_spares_stay_and_stat(self):
        """Новое CTRL закрывает прежнее, запасные остаются; STAT отвечает."""
        r = self.relay()
        pc = FakePC(r)
        a = await pc.ctrl()
        await pc.spare()
        await pc.spare()
        await a.wait_spares(2)
        b = await pc.ctrl()
        await asyncio.wait_for(a.closed.wait(), 5)
        st = await b.stat()
        self.assertEqual((st["spares"], st["clients"]), (2, 0))
        self.assertIsInstance(st["uptime"], int)
        self.assertIsInstance(st["version"], str)
        cr, cw = await open_client(r)
        self.assertTrue(await probe(cr, cw))
        self.assertEqual((await b.stat())["clients"], 1)

    async def test_max_spares_drops_oldest(self):
        """Сверх max_spares закрывается самое старое запасное."""
        r = self.relay(max_spares=3)
        pc = FakePC(r)
        ctrl = await pc.ctrl()
        s = []
        for i in range(3):
            s.append(await pc.spare())
            await ctrl.wait_spares(i + 1)
        s.append(await pc.spare())
        await asyncio.wait_for(s[0].closed.wait(), 3)
        await asyncio.sleep(0.2)
        self.assertEqual([x.closed.is_set() for x in s], [True, False, False, False])
        self.assertEqual((await ctrl.stat())["spares"], 3)


class T7Limits(Case):
    async def test_per_address_limits(self):
        """С адреса: не больше per_ip_max одновременно и per_ip_new новых за окно; другой адрес — свой счёт."""
        r = self.relay(per_ip_max=3, per_ip_new=5, per_ip_window=2.5)
        pc = FakePC(r, auto=True)
        await pc.ctrl()
        for _ in range(4):
            await pc.spare()
        c = [await open_client(r) for _ in range(3)]
        self.assertEqual([await probe(*x) for x in c], [True] * 3)
        self.assertFalse(await probe(*await open_client(r)), "4-е одновременное с адреса пропущено")
        if can_bind("127.0.0.2"):
            self.assertTrue(await probe(*await open_client(r, "127.0.0.2")), "другой адрес считается отдельно")
        for _, w in c:
            w.close()
        await asyncio.sleep(0.3)
        d = [await open_client(r) for _ in range(2)]   # 4-е и 5-е новое за окно
        self.assertEqual([await probe(*x) for x in d], [True, True])
        for _, w in d:
            w.close()
        await asyncio.sleep(0.3)
        self.assertFalse(await probe(*await open_client(r)), "6-е новое за окно пропущено")
        await asyncio.sleep(2.6)
        self.assertTrue(await probe(*await open_client(r)), "после окна не пускают")
        self.assertEqual(r.log().count("отказ клиенту 127.0.0.1"), 1, "строка об отказе — не чаще раза в минуту на адрес")

    async def test_total_limit(self):
        """Всего клиентов не больше max_clients."""
        r = self.relay(max_clients=4)
        pc = FakePC(r, auto=True)
        await pc.ctrl()
        for _ in range(4):
            await pc.spare()
        c = [await open_client(r) for _ in range(4)]
        self.assertEqual([await probe(*x) for x in c], [True] * 4)
        self.assertFalse(await probe(*await open_client(r)), "5-й сверх общего предела пропущен")
        c[0][1].close()
        await asyncio.sleep(0.3)
        self.assertTrue(await probe(*await open_client(r)), "место освободилось, а не пускают")


if __name__ == "__main__":
    unittest.main(verbosity=2)
