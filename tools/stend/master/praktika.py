"""Учебный сеанс WPF. python -I -B -u praktika.py <полный путь к тестовому exe ПК>."""
import ctypes
import errno
import hashlib
import importlib.util
import os
from pathlib import Path
import secrets
import socket
import struct
import subprocess
import sys
import tempfile
import time
from contextlib import ExitStack, redirect_stderr, redirect_stdout

HOST = "127.0.0.1"
ROUTE = "/test-master"


class Busy(Exception):
    """Тестовый порт занят."""


def require(condition):
    if not condition:
        raise RuntimeError()


def send(line):
    # stdout модуля проверки заглушён, сюда попадают только константы и числа.
    sys.__stdout__.buffer.write((line + "\n").encode("ascii"))
    sys.__stdout__.buffer.flush()


def load_stand():
    path = Path(__file__).resolve().with_name("proverka-mastera.py")
    spec = importlib.util.spec_from_file_location("proverka_mastera", path)
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    require(m.TEST_ARGS == ["--port", str(m.PORT), "--no-input", "--find-port", str(m.FIND_PORT)])

    # Тот же контроль PID при старте, без запуска PowerShell и его сетевых
    # фоновых проверок. У ПК TCP начинает слушать чуть раньше привязки UDP.
    def owns_listeners(proc, host, *ports):
        if proc.poll() is not None or host != HOST:
            return False
        if owners(ports) != {(HOST, p, proc.pid) for p in ports}:
            return False
        if m.PORT in ports and owners((m.FIND_PORT,), udp=True) != {(HOST, m.FIND_PORT, proc.pid)}:
            return False
        return proc.poll() is None

    m.owns_listeners = owns_listeners
    return m


class JobLimits(ctypes.Structure):
    # JOBOBJECT_EXTENDED_LIMIT_INFORMATION, включая поля размера указателя.
    _fields_ = [
        ("time_limits", ctypes.c_int64 * 2), ("flags", ctypes.c_uint32),
        ("working_set", ctypes.c_size_t * 2), ("processes", ctypes.c_uint32),
        ("affinity", ctypes.c_size_t), ("priority", ctypes.c_uint32),
        ("scheduling", ctypes.c_uint32), ("io", ctypes.c_uint64 * 6),
        ("memory", ctypes.c_size_t * 4),
    ]


class Children:
    """Подмена subprocess только в своём экземпляре модуля стенда."""
    DEVNULL = subprocess.DEVNULL
    STDOUT = subprocess.STDOUT

    def __init__(self, root, cleanup):
        self.root = root
        self.cleanup = cleanup
        keep = {"SYSTEMROOT", "WINDIR", "SYSTEMDRIVE", "COMSPEC", "PATH", "PATHEXT",
                "USERPROFILE", "LOCALAPPDATA", "APPDATA", "PROGRAMDATA", "PROGRAMFILES",
                "PROGRAMFILES(X86)", "PROGRAMW6432", "PROCESSOR_ARCHITECTURE", "NUMBER_OF_PROCESSORS"}
        self.env = {k: v for k, v in os.environ.items() if k.upper() in keep}
        self.kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        self.kernel.CreateJobObjectW.restype = ctypes.c_void_p
        self.job = ctypes.c_void_p(self.kernel.CreateJobObjectW(None, None))
        require(self.job.value)
        cleanup.callback(self.kernel.CloseHandle, self.job)
        limits = JobLimits()
        limits.flags = 0x2000  # JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE, включая потомков SSH
        require(self.kernel.SetInformationJobObject(self.job, 9, ctypes.byref(limits), ctypes.sizeof(limits)))

    def options(self, kw):
        kw.setdefault("cwd", self.root)
        if "input" not in kw:
            kw.setdefault("stdin", self.DEVNULL)
        kw["creationflags"] = subprocess.CREATE_NO_WINDOW
        si = subprocess.STARTUPINFO()
        si.dwFlags |= subprocess.STARTF_USESHOWWINDOW
        si.wShowWindow = subprocess.SW_HIDE
        kw["startupinfo"] = si
        kw["env"] = dict(kw.get("env", self.env), TEMP=str(self.root), TMP=str(self.root))
        return kw

    def run(self, args, **kw):
        # csc и openssl возвращают вывод только модулю.
        kw.setdefault("timeout", 30)
        return subprocess.run(args, **self.options(kw))

    @staticmethod
    def stop(proc):
        if proc.poll() is None:
            proc.kill()
        proc.wait(10)

    def Popen(self, args, **kw):
        proc = subprocess.Popen(args, **self.options(kw))
        # Регистрация до ожидания порта, вывода PID и даже присвоения Srv.p.
        self.cleanup.callback(self.stop, proc)
        require(self.kernel.AssignProcessToJobObject(self.job, ctypes.c_void_p(int(proc._handle))))
        send(f"PID {proc.pid}")
        return proc


def owners(ports, udp=False):
    """IPv4: PID и адрес только для портов стенда. Не подключаемся для проверки."""
    api = ctypes.WinDLL("iphlpapi")
    if udp:
        table, kind, row = api.GetExtendedUdpTable, 1, struct.Struct("<4sH2xI")
    else:
        # TCP_TABLE_OWNER_PID_LISTENER: состояние, локальный и удалённый адреса, PID.
        table, kind, row = api.GetExtendedTcpTable, 3, struct.Struct("<4x4sH2x8xI")
    size = ctypes.c_uint32(4096)
    while True:
        buf = ctypes.create_string_buffer(size.value)
        rc = table(buf, ctypes.byref(size), False, socket.AF_INET, kind, 0)
        if rc != 122:  # ERROR_INSUFFICIENT_BUFFER
            break
    require(rc == 0)
    result = set()
    for i in range(struct.unpack_from("<I", buf)[0]):
        addr, number, pid = row.unpack_from(buf, 4 + row.size * i)
        port = socket.ntohs(number)
        if port in ports and addr in (socket.inet_aton(HOST), b"\0" * 4):
            result.add((socket.inet_ntoa(addr), port, pid))
    return result


def reserve(stack, m, *ports, udp=False):
    try:
        for port in ports:
            stack.enter_context(m.reserve(HOST, port, socket.SOCK_DGRAM if udp else socket.SOCK_STREAM))
    except OSError as exc:
        if exc.errno in (errno.EADDRINUSE, errno.EACCES, 10048, 10013):
            raise Busy() from exc
        raise


class Session:
    def __init__(self, exe, cleanup):
        self.m = m = load_stand()
        self.ports = (m.PC_PORT, m.CL_PORT)
        self.offline = cleanup.enter_context(ExitStack())
        self.configured = False
        self.relay = None
        with ExitStack() as pc, ExitStack() as relay:
            reserve(pc, m, m.PORT)
            reserve(pc, m, m.FIND_PORT, udp=True)
            reserve(relay, m, *self.ports)

            temp = Path(os.environ["TEMP"]).resolve(strict=True)
            require(temp.is_absolute() and len(temp.drive) == 2 and "'" not in str(temp))
            require(ctypes.windll.kernel32.GetDriveTypeW(ctypes.c_wchar_p(temp.anchor)) == 3)
            root = Path(cleanup.enter_context(tempfile.TemporaryDirectory(
                prefix="ryadom-praktika-", dir=temp)))
            m.subprocess = Children(root, cleanup)
            self.fake = root / "ssh"
            self.server = root / "server"
            self.log = self.fake / "ssh.log"
            self.vps = root / "txt" / "vps.txt"
            self.pub = root / "txt" / "vps" / "id_ed25519.pub"
            self.auth = self.server / "home" / ".ssh" / "authorized_keys"
            self.rdir = root / "relay"
            require(m.OPENSSL and os.path.isfile(m.BASH) and m.build_fake(str(self.fake)))
            self.srv = m.Srv(m.copy_server(str(exe), str(root)), str(self.fake))
            relay.close()
            try:
                self.relay, self.pin, self.secret, _ = m.start_relay(str(self.rdir), HOST, m.CL_PORT)
            except RuntimeError:
                if owners(self.ports):
                    raise Busy()
                raise
            self.relay_config = self.rdir / "relay.json"
            self.config_hash = m.sha_file(self.relay_config)
            self.fake_config("")
            pc.close()
            if not self.srv.start():
                self.guard()
                raise RuntimeError()

        # В том числе опросы внутри m.master. Не отправляем запрос по одному
        # лишь совпадению номера порта, даже если предыдущий ответ был верным.
        original = m.req

        def request(*args, **kwargs):
            self.guard()
            return original(*args, **kwargs)

        m.req = request
        self.guard()

    def guard(self):
        m = self.m
        pc = self.srv.p
        tcp = owners((m.PORT, *self.ports))
        udp = owners((m.FIND_PORT,), udp=True)
        expected = {(HOST, m.PORT, pc.pid)}
        if self.relay is not None:
            expected.update((HOST, p, self.relay.pid) for p in self.ports)
        discovery = {(HOST, m.FIND_PORT, pc.pid)}
        if tcp - expected or udp - discovery:
            raise Busy()
        require(pc.poll() is None and tcp == expected and udp == discovery)
        require(self.relay is None or self.relay.poll() is None)

    def fake_config(self, password):
        digest = hashlib.sha256(password.encode("ascii")).hexdigest() if password else ""
        self.m.fake_cfg(self.fake, self.server, self.log, "ok", self.pin, self.secret, digest)

    def install(self, command):
        m = self.m
        self.guard()
        last = 0

        def during(d):
            nonlocal last
            # Между двумя опросами могут завершиться сразу несколько строк.
            for i in range(last + 1, 6):
                if d.get(f"row{i}", "").partition("|")[0] in ("run", "ok", "warn", "fail"):
                    send(f"ROW {i}")
                    last = i

        def attempt(password=None):
            n = len(m.calls(self.log))
            d = m.master(HOST, password, during=during)
            during(d)
            calls = m.calls(self.log)[n:]
            require(calls)
            return d, calls[0]["text"]

        if command == "IP" or (command == "KEY" and not self.pub.exists()):
            require(not self.auth.exists())
            d, first = attempt()
            require(d.get("result") == "fail" and d.get("kind") == "denied"
                    and "rc=255" in first and "askpass-present=no" in first
                    and self.pub.is_file() and not self.vps.exists())
            if command == "IP":
                return "DENIED"

        if command == "KEY":
            key = self.pub.read_text(encoding="utf-8").strip()
            require(key.startswith("ssh-ed25519 ") and len(key.splitlines()) == 1)
            self.auth.parent.mkdir(parents=True, exist_ok=True)
            self.auth.write_bytes((key + "\n").encode("ascii"))
            d, first = attempt()
            require("вошёл: ключ" in first and "askpass-present=no" in first)
        else:
            require(not self.auth.exists() and not self.vps.exists())
            password = "RyadomFixturePw-" + secrets.token_urlsafe(18)
            self.fake_config(password)
            try:
                d, first = attempt(password if command == "PASS" else password + "-wrong")
            finally:
                self.fake_config("")
            if command == "WRONG":
                require(d.get("result") == "fail" and d.get("kind") == "pass"
                        and "askpass: ответ неверный" in first and not self.auth.exists()
                        and not self.vps.exists())
                return "PASSWORD"
            require("вошёл: пароль" in first and "askpass: ответ верный" in first)

        require(d.get("result") == "ok" and d.get("step") == "5" and d.get("ready") == "1")
        config = m.parse(m.read(self.vps))
        require(config.get("host") == HOST and config.get("port") == str(m.PC_PORT)
                and config.get("pin") == self.pin and config.get("secret") == self.secret)
        self.configured = True
        return "OK"

    def stamp(self):
        m = self.m
        return (m.sha_file(self.vps), self.vps.stat().st_mtime_ns,
                len(m.calls(self.log)), (self.server / "calls.txt").read_bytes())

    def state(self):
        code, body = self.m.req("GET", ROUTE)
        require(code == 200)
        d = self.m.parse(body)
        require(d.get("result") == "ok" and "check" in d)
        return d

    def check(self):
        before = self.stamp()
        require(self.state()["check"] != "run")
        require(self.m.req("POST", ROUTE + "?check=1", "") == (200, "ok"))
        send("ROW 5")
        deadline = time.monotonic() + 60
        while True:
            d = self.state()
            if d["check"] in ("ok", "fail"):
                break
            require(d["check"] in ("", "run") and time.monotonic() < deadline)
            time.sleep(0.2)
        require(before == self.stamp() and d.get("step") == "5")
        if d["check"] == "fail":
            require(d.get("ready") == "0")
            return "DOWN" if self.relay is None else "UNREACHABLE"
        require(self.relay is not None and d.get("ready") == "1")
        return "OK"

    def reconnect(self):
        # start_relay при каждом вызове создаёт другой сертификат и секрет.
        # Повторяем только запуск процесса с теми же файлами из временной папки.
        m = self.m
        require(m.sha_file(self.relay_config) == self.config_hash)
        self.offline.close()
        with (self.rdir / "relay.log").open("ab") as out:
            self.relay = m.subprocess.Popen(
                [sys.executable, "-I", "-B", str(self.rdir / "relay.py"),
                 "--config", str(self.relay_config)],
                cwd=self.rdir, stdout=out, stderr=subprocess.STDOUT)
        if not m.wait(lambda: m.owns_listeners(self.relay, HOST, *self.ports), 20):
            self.guard()
            raise RuntimeError()

    def link(self, command):
        require(self.configured)
        self.guard()
        if command == "DOWN" and self.relay is not None:
            self.m.stop_relay(self.relay)
            self.relay = None
            # Ничего не слушает, а переподключения ПК не попадут к чужому процессу.
            reserve(self.offline, self.m, *self.ports)
        elif command == "UP" and self.relay is None:
            self.reconnect()
        answer = self.check()
        if command == "DOWN":
            require(answer == "DOWN")
        return answer


def main():
    require(len(sys.argv) == 2 and os.name == "nt")
    exe = Path(sys.argv[1])
    require(exe.is_absolute() and len(exe.drive) == 2 and exe.suffix.lower() == ".exe" and exe.is_file())
    session = None
    with ExitStack() as cleanup:
        for raw in sys.stdin.buffer:
            try:
                cmd = raw.decode("ascii").rstrip("\r\n")
                if cmd == "QUIT":
                    break
                if cmd == "RESET":
                    cleanup.close()
                    session = None
                    result = "RESET"
                elif cmd in ("IP", "KEY", "PASS", "WRONG"):
                    # После успешной установки новый учебный сценарий начинается
                    # на чистом VPS. До неё сохраняем ключ ПК между попытками.
                    if session is None or session.configured:
                        cleanup.close()
                        session = Session(exe, cleanup)
                    result = session.install(cmd)
                elif cmd in ("CHECK", "DOWN", "UP") and session is not None:
                    result = session.link(cmd)
                else:
                    raise ValueError()
            except Exception as exc:
                cleanup.close()
                session = None
                result = "BUSY" if isinstance(exc, Busy) else "ERROR"
            send("END " + result)


if __name__ == "__main__":
    with open(os.devnull, "w") as sink, redirect_stdout(sink), redirect_stderr(sink):
        try:
            main()
        except (BrokenPipeError, KeyboardInterrupt):
            pass
        except Exception:
            try:
                send("END ERROR")
            except OSError:
                pass
