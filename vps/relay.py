#!/usr/bin/env python3
"""Труба «Компьютер рядом» на своём сервере (VPS), протокол v1 — см. PROTOKOL.md.

ПК сам открывает к серверу TLS: одно управляющее соединение (CTRL) и запасные (SPARE).
Каждого клиента сервер связывает со своим запасным: пишет строку PROXY v1 и дальше
только копирует байты с обратным давлением (внутри — TLS «устройство ↔ ПК»).
Только стандартная библиотека Python 3.8+:  python3 relay.py --config relay.json [--check]
В журнале нет ни секрета, ни содержимого трафика; адреса клиентов — только при отказе.
"""
import argparse
import asyncio
import collections
import hmac
import ipaddress
import json
import logging
import os
import signal
import socket
import ssl
import sys
import time

VERSION = "1.1"
DEFAULT_CONFIG = "/etc/ryadom-relay/relay.json"
CHUNK = 32 * 1024          # кусок перекладки; читатель встаёт на паузу при 2×CHUNK в буфере
TLS_BUF = 64 * 1024        # потолок буферов одного TLS-соединения с ПК
HELLO_MAX = 200            # первая строка ПК вместе с \n
LINGER = 10.0              # сколько ждать вежливого закрытия, потом обрыв

DEFAULTS = {
    "secret": "",                                   # 64 hex (32 случайных байта)
    "cert": "relay.pem", "key": "relay.key",        # пути относительно папки конфига
    "listen": ["0.0.0.0", "::"],
    "pc_port": 8443, "client_port": 443, "http_port": 80,
    "browser": False,                               # слушать ли http_port
    "max_spares": 32, "need_wait": 5,               # need_wait — сколько клиент ждёт запасное, с
    "ping_interval": 15, "pong_timeout": 45, "hello_timeout": 10,
    "bad_delay": 1,                                 # пауза перед закрытием при неверном приветствии
    "bad_log_every": 60,                            # строка об отказе — не чаще раза в N с на адрес
    "per_ip_max": 64, "per_ip_new": 30, "per_ip_window": 10,   # одновременно / новых за окно
    "max_clients": 512,
    "stat_log_every": 600, "log_level": "info",     # сводка счётчиков в журнал раз в N с
}
INTS = ("pc_port", "client_port", "http_port", "max_spares", "per_ip_max", "per_ip_new", "max_clients")
NUMBERS = [k for k, v in DEFAULTS.items() if type(v) in (int, float)]

log = logging.getLogger("ryadom-relay")


class ConfigError(Exception):
    pass


def load_config(path):
    """Читает и проверяет relay.json. В ошибках нет содержимого файла."""
    try:
        with open(path, "r", encoding="utf-8") as f:
            raw = json.load(f)
    except (OSError, ValueError) as e:
        raise ConfigError("не прочитать конфиг %s: %s" % (path, type(e).__name__))
    if not isinstance(raw, dict):
        raise ConfigError("конфиг должен быть объектом JSON")
    cfg = dict(DEFAULTS)
    cfg.update({k: v for k, v in raw.items() if k in DEFAULTS})
    cfg["_unknown"] = sorted(set(raw) - set(DEFAULTS))
    sec = cfg["secret"]
    if not (isinstance(sec, str) and len(sec) == 64 and all(c in "0123456789abcdefABCDEF" for c in sec)):
        raise ConfigError("поле secret: нужно 64 шестнадцатеричных знака")
    cfg["secret"] = sec.lower()
    for k in NUMBERS:
        v = cfg[k]
        if type(v) not in (int, float) or v <= 0 or (k in INTS and int(v) != v):
            raise ConfigError("поле %s: нужно положительное %s" % (k, "целое" if k in INTS else "число"))
        if k in INTS:
            cfg[k] = int(v)
    if max(cfg["pc_port"], cfg["client_port"], cfg["http_port"]) > 65535:
        raise ConfigError("порты: 1–65535")
    if isinstance(cfg["listen"], str):
        cfg["listen"] = [cfg["listen"]]
    if not cfg["listen"] or not all(isinstance(h, str) for h in cfg["listen"]):
        raise ConfigError("поле listen: список адресов")
    base = os.path.dirname(os.path.abspath(path))
    cfg["cert"], cfg["key"] = os.path.join(base, cfg["cert"]), os.path.join(base, cfg["key"])
    cfg["browser"] = bool(cfg["browser"])
    if cfg["pc_port"] == cfg["client_port"] and (cfg["browser"] or cfg["pc_port"] == 80):
        raise ConfigError("общий порт только для приложений с TLS, без HTTP и порта 80")
    return cfg


def tls_context(cfg):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(cfg["cert"], cfg["key"])
    return ctx


def plain_ip(addr):
    """Адрес без зоны; IPv4, завёрнутый в IPv6 (::ffff:a.b.c.d), — как IPv4."""
    a = ipaddress.ip_address(addr.split("%", 1)[0])
    return a.ipv4_mapped if a.version == 6 and a.ipv4_mapped else a


def proxy_line(peer, local):
    """Строка PROXY protocol v1 для ПК: настоящий адрес клиента и порт сервера."""
    c, s = plain_ip(peer[0]), plain_ip(local[0])
    if c.version != s.version:
        return b"PROXY UNKNOWN\r\n"
    fam = "TCP4" if c.version == 4 else "TCP6"
    return ("PROXY %s %s %s %d %d\r\n" % (fam, c, s, peer[1], local[1])).encode("ascii")


def tune(writer, tls=False):
    """Проверка живости TCP (полуоткрытые отпадут примерно за минуту); для TLS — буферы
    поменьше: у asyncio по умолчанию 256 КБ на чтение и 512 КБ на запись."""
    sock, tr = writer.get_extra_info("socket"), writer.transport
    try:
        if tls:
            tr.set_write_buffer_limits(high=TLS_BUF)
            if hasattr(tr, "set_read_buffer_limits"):        # Python 3.11+
                tr.set_read_buffer_limits(high=TLS_BUF)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
        for name, val in (("TCP_KEEPIDLE", 30), ("TCP_KEEPINTVL", 10), ("TCP_KEEPCNT", 3)):
            if hasattr(socket, name):
                sock.setsockopt(socket.IPPROTO_TCP, getattr(socket, name), val)
    except (AttributeError, NotImplementedError, ValueError, OSError):
        pass


def shut(writer, hard=False):
    """Закрыть соединение: вежливо (дописав буфер, но не дольше LINGER) или сразу."""
    tr = writer.transport
    if hard:
        tr.abort()
    elif not tr.is_closing():
        tr.close()
        asyncio.get_running_loop().call_later(LINGER, tr.abort)


async def read_hello(reader):
    """Первая строка ПК побайтно — чтобы не прочитать лишнего. (строка | None, причина)."""
    buf = bytearray()
    while len(buf) < HELLO_MAX:
        b = await reader.read(1)
        if not b:
            return None, "закрыл, не прислав строку"
        if b == b"\n":
            return bytes(buf).rstrip(b"\r"), ""
        buf += b
    return None, "первая строка длиннее %d байт" % HELLO_MAX


async def pump(src, dst):
    """Перекладка с обратным давлением: пока получатель не принял — дальше не читаем."""
    try:
        while True:
            data = await src.read(CHUNK)
            if not data:
                return
            dst.write(data)
            await dst.drain()
    except (ConnectionError, OSError, ssl.SSLError):
        return


class Spare:
    __slots__ = ("reader", "writer", "watch")

    def __init__(self, reader, writer):
        self.reader, self.writer, self.watch = reader, writer, None



# Бот наблюдает только за одним ПК. Команд управления в протоколе нет.
# Для управления владелец передаёт чтение чата самому ПК на короткое время.
import base64
import datetime
import http.client
import re
import tempfile


def telegram(key, method, params):
    # Без прокси из окружения, переходов по ссылкам и записи URL в исключениях.
    con = http.client.HTTPSConnection("api.telegram.org", timeout=7)
    try:
        con.request("POST", "/bot" + key + "/" + method, json.dumps(params).encode(),
                    {"Content-Type": "application/json"})
        res = con.getresponse()
        data = json.loads(res.read(1024 * 1024))
        if res.status != 200 or not data.get("ok"):
            raise ValueError("telegram")
        return data["result"]
    finally:
        con.close()


class WatchBot:
    def __init__(self, directory, api=telegram):
        self.file = os.path.join(directory, "bot.json") if directory else None
        self.api = api
        self.lock = asyncio.Lock()
        self.data = None
        self.grant = self.until = self.last = 0
        self.health = {}
        self.errors = 0
        self.session = ""
        self.sent = 0
        self.next_retry = 0
        self.polling = asyncio.Lock()
        if self.file and os.path.isfile(self.file):
            with open(self.file, encoding="utf-8") as f:
                self.data = json.load(f)
            if not isinstance(self.data, dict) or not all(k in self.data for k in ("key","chat","owner","offset","history","lost","notice","seen")):
                raise ValueError("invalid watch state")
            # Дать завершиться краткому опросу ПК после перезапуска VPS.
            self.grant = time.monotonic() + 22
            self.last = time.monotonic() - min(30, max(0, time.time() - self.data["seen"]))

    def save(self, data):
        fd, path = tempfile.mkstemp(dir=os.path.dirname(self.file))
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                json.dump(data, f)
                f.flush()
                os.fsync(f.fileno())
            os.replace(path, self.file)
        finally:
            if os.path.exists(path):
                os.unlink(path)
        self.sent = time.monotonic()

    @staticmethod
    def stamp(t):
        return datetime.datetime.fromtimestamp(t, datetime.timezone.utc).strftime("%d.%m %H:%M UTC")

    def status(self, history=False):
        d = self.data
        rows = ["VPS на связи."]
        if d["lost"]:
            rows.append("Нет связи с программой на ПК уже %d с. Последний ответ %s." %
                        (max(0, int(time.time() - d["seen"])), self.stamp(d["seen"])))
            rows.append("Возможны сон, остановка программы или обрыв сети. Включить ПК через бота нельзя.")
        elif self.health:
            rows.append("ПК на связи. Последний ответ %d с назад." % max(0, int(time.time() - d["seen"])))
            h = self.health
            rows.append("Доступ " + ("открыт." if h.get("access") else "закрыт на ПК."))
            if h.get("access"):
                rows.append("Канал трансляции до VPS " + ("подключён." if h.get("link") else "не подключён. Проверяю повторно."))
            rows.append("Видео передаётся." if h.get("video") else "Нет подтверждения передачи видео.")
            if h.get("awake"):
                rows.append("Автосон от сети приостановлен.")
        else:
            rows.append("Жду свежего ответа ПК.")
        if history:
            rows.append("Последние перерывы связи с ПК")
            rows.extend("%s · %d с" % (self.stamp(t), seconds) for t, seconds in reversed(d["history"]))
            if not d["history"]:
                rows.append("Завершённых перерывов пока нет.")
        return "\n".join(rows)

    async def call(self, d, method, **params):
        return await asyncio.to_thread(self.api, d["key"], method, params)

    async def send(self, d, text):
        if d is not self.data:
            return
        keys = [[dict(text="Диагностика", callback_data="diag"), dict(text="История", callback_data="history")]]
        if not d["lost"]:
            keys.append([dict(text="Управление на ПК", callback_data="controls")])
        await self.call(d, "sendMessage", chat_id=d["chat"], text=text, reply_markup=dict(inline_keyboard=keys))

    async def route(self, d, u):
        cb = u.get("callback_query", {})
        m = cb.get("message") or u.get("message") or {}
        if (m.get("chat", {}).get("type") != "private" or str(m["chat"]["id"]) != d["chat"]
                or str((cb or m).get("from", {}).get("id")) != d["chat"]):
            return
        cmd = cb.get("data") or m.get("text", "")
        if cb.get("id"):
            # Подтверждение не задерживает ответ.
            asyncio.create_task(self.ack(d, cb["id"]))
        if cmd in ("controls", "/control") and not d["lost"] and self.health:
            self.until = time.monotonic() + 90
            await self.send(d, "Передаю меню на ПК на 90 секунд. Дождись кнопок управления. Если они не появились, проверь связь ПК с Telegram.")
        else:
            await self.send(d, self.status(cmd in ("history", "/history")))

    async def ack(self, d, q):
        try:
            await self.call(d, "answerCallbackQuery", callback_query_id=q)
        except Exception:
            pass

    async def request(self, req):
        async with self.lock:
            op = req.get("op")
            owner = req.get("owner", "")
            if not self.file or not re.fullmatch("[a-f0-9]{32}", owner):
                return "UNAVAILABLE"
            d = self.data
            if d and not hmac.compare_digest(owner, d["owner"]):
                return "OCCUPIED"
            if op == "off":
                if d:
                    async with self.polling:
                        os.unlink(self.file)
                        self.data = None
                        self.until = self.grant = 0
                        self.health = {}
                        self.session = ""
                    return "OFF " + str(d["offset"])
                return "OFF 0"
            if op == "enable":
                if d:
                    return "ACTIVE" if d["key"] == req.get("key") and d["chat"] == req.get("chat") else "OCCUPIED"
                key, chat = req["key"], req["chat"]
                if not re.fullmatch(r"[0-9]{4,16}:[a-zA-Z0-9_-]{20,100}", key) or not re.fullmatch("[1-9][0-9]{0,18}", chat):
                    return "INVALID"
                d = dict(owner=owner, key=key, chat=chat, seen=int(time.time()), offset=int(req["offset"]),
                         lost=False, history=[], notice="")
                try:
                    me = await self.call(d, "getMe")
                    contact = await self.call(d, "getChat", chat_id=chat)
                    if str(me["id"]) != key.split(":")[0] or str(contact["id"]) != chat or contact["type"] != "private":
                        return "INVALID"
                    await self.call(d, "getUpdates", timeout=0, offset=d["offset"], limit=1,
                                    allowed_updates=["message", "callback_query"])
                except Exception:
                    return "TELEGRAM"
                self.save(d)
                self.last = time.monotonic()
                self.data, self.errors = d, 0
                self.next_retry = 0
                return "ACTIVE"
            if not d:
                return "MISSING"
            if op != "pulse":
                return "INVALID"
            now = time.monotonic()
            self.last = now
            self.health = {k: req.get(k) is True for k in ("access", "video", "link", "awake")}
            if d["lost"]:
                duration = max(0, int(time.time() - d["seen"]))
                d["history"] = (d["history"] + [[d["seen"], duration]])[-10:]
                d["notice"] = "Связь с ПК восстановлена после %d с." % duration
                d["lost"] = False
                self.sent = 0
            d["seen"] = int(time.time())
            if self.session and self.session == req.get("session") and now < self.grant:
                d["offset"] = max(d["offset"], int(req.get("offset", 0)))
            if now - self.sent > 30:
                self.save(d)
            if self.session == req["session"] and req.get("released") and self.until <= now:
                self.grant = 0
                self.session = ""
                self.save(d)
            if self.until > now and (not self.session or self.session == req["session"]):
                self.grant = now + 25
                self.session = req["session"]
                return "CONTROL " + str(d["offset"])
            return "DELAY" if self.errors else "OK"

    async def client(self, reader, writer):
        try:
            if not self.file:
                return
            writer.write(b"BOT 1\n")
            await writer.drain()
            while True:
                line = await asyncio.wait_for(reader.readline(), 25)
                if not line or len(line) > 2048:
                    break
                answer = await self.request(json.loads(base64.b64decode(line.strip(), validate=True)))
                writer.write(answer.encode("ascii") + b"\n")
                await writer.drain()
        except Exception:
            pass   # Ошибка возвращается закрытием соединения. Никогда не пишем пакет в журнал.
        finally:
            shut(writer)

    async def step(self, d):
        now = time.monotonic()
        if not d["lost"] and now - self.last > 30:
            d["lost"] = True
            self.until = 0
            d["notice"] = self.status()
            self.save(d)
        if d["notice"] and time.monotonic() >= self.next_retry:
            notice = d["notice"]
            try:
                await self.send(d, notice)
            except Exception:
                self.next_retry = time.monotonic() + 30
                raise
            if d is self.data and d["notice"] == notice:
                d["notice"] = ""
                self.save(d)
        if self.until > now or self.grant > now:
            await asyncio.sleep(0.5)
            return
        self.session = ""
        async with self.polling:
            if d is not self.data:
                return
            batch = await self.call(d, "getUpdates", timeout=3, offset=d["offset"], limit=10,
                                    allowed_updates=["message", "callback_query"])
            for u in batch:
                if d is not self.data:
                    return
                if u["update_id"] < d["offset"]:
                    continue
                d["offset"] = u["update_id"] + 1
                self.save(d)
                await self.route(d, u)
                if self.until > time.monotonic():
                    break

    async def run(self):
        while True:
            try:
                if self.data:
                    await self.step(self.data)
                    self.errors = 0
                else:
                    await asyncio.sleep(1)
            except Exception:
                self.errors += 1
                await asyncio.sleep(min(10, 2 * self.errors))




class Relay:
    def __init__(self, cfg):
        self.cfg = cfg
        try:
            self.watch = WatchBot(os.environ.get("STATE_DIRECTORY"))
        except (OSError, KeyError, ValueError, TypeError):
            log.warning("Состояние бота не читается. Основная трансляция продолжит работать.")
            self.watch = WatchBot(None)
        self.secret = cfg["secret"].encode("ascii")
        self.started = time.monotonic()
        self.ctrl = None                      # writer управляющего соединения
        self.spares = []                      # от старых к свежим
        self.waiters = collections.deque()    # future клиентов, ждущих запасное
        self.need_pending, self.need_scheduled = 0, False
        self.clients = 0
        self.per_ip = {}                      # ключ адреса -> [сейчас, deque(времена новых)]
        self.rare_t = {}                      # ключ -> время последней строки в журнал
        self.count = collections.Counter()
        self.servers = []
        self.acceptors = []
        self.handshakes = set()

    def rare(self, key, msg, *args):
        """Строка в журнал не чаще раза в bad_log_every на ключ (адрес)."""
        t, every = time.monotonic(), self.cfg["bad_log_every"]
        if t - self.rare_t.get(key, -1e9) < every:
            return
        if len(self.rare_t) > 4096:
            self.rare_t = {k: v for k, v in self.rare_t.items() if t - v < every}
        self.rare_t[key] = t
        log.warning(msg, *args)

    def stat(self):
        return {"spares": len(self.spares), "clients": self.clients,
                "uptime": int(time.monotonic() - self.started), "version": VERSION}

    async def on_pc(self, reader, writer):
        try:
            addr = str(plain_ip(writer.get_extra_info("peername")[0]))
        except (TypeError, ValueError):
            addr = "?"
        tune(writer, tls=True)
        line, why = None, ""
        try:
            line, why = await asyncio.wait_for(read_hello(reader), self.cfg["hello_timeout"])
        except asyncio.TimeoutError:
            why = "нет первой строки за %s с" % self.cfg["hello_timeout"]
        except (ConnectionError, OSError, ssl.SSLError) as e:
            why = "обрыв: %s" % type(e).__name__
        kind = None
        if line is not None:
            kind, why = self.check_hello(line)
        if kind is None:
            self.count["плохих приветствий"] += 1
            self.rare("pc " + addr, "отказ ПК %s: %s", addr, why)
            if line is not None or why.startswith("первая строка"):
                await asyncio.sleep(self.cfg["bad_delay"])
            shut(writer, hard=True)
        elif kind == b"BOT":
            await self.watch.client(reader, writer)
        elif kind == b"CTRL":
            await self.run_ctrl(reader, writer)
        else:
            self.add_spare(Spare(reader, writer))

    def check_hello(self, line):
        """(b"CTRL" | b"SPARE" | None, причина). Секрет сравнивается за постоянное время."""
        parts = line.split(b" ")
        if len(parts) != 3 or parts[0] != b"RYADOM1" or parts[1] not in (b"CTRL", b"SPARE", b"BOT"):
            return None, "неверная первая строка"
        if not hmac.compare_digest(parts[2].lower(), self.secret):
            return None, "неверный секрет"
        return parts[1], ""

    async def run_ctrl(self, reader, writer):
        old, self.ctrl = self.ctrl, writer
        log.info("новое управляющее соединение заменило прежнее" if old else "ПК подключил управляющее соединение")
        if old is not None:
            shut(old)
        self.count["управляющих"] += 1
        writer.write(b"OK 1\n")
        waiting = sum(1 for w in self.waiters if not w.done())
        if waiting:
            writer.write(b"NEED %d\n" % waiting)
        state = {"pong": time.monotonic(), "why": "ПК закрыл"}
        pinger = asyncio.ensure_future(self.ctrl_ping(writer, state))
        try:
            while True:
                line = await reader.readline()
                if not line:
                    break
                cmd = line.strip()
                if cmd == b"PONG":
                    state["pong"] = time.monotonic()
                elif cmd == b"STAT":
                    writer.write(b"STAT " + json.dumps(self.stat()).encode() + b"\n")
                if writer.transport.get_write_buffer_size() > 65536:
                    state["why"] = "ПК не читает ответы"
                    break
        except (ValueError, ConnectionError, OSError, ssl.SSLError) as e:
            state["why"] = "обрыв: %s" % type(e).__name__
        finally:
            pinger.cancel()
            if self.ctrl is writer:
                self.ctrl = None
                log.info("управляющее соединение закрыто (%s)", state["why"])
            shut(writer)

    async def ctrl_ping(self, writer, state):
        every, limit = self.cfg["ping_interval"], self.cfg["pong_timeout"]
        next_ping = time.monotonic() + every
        while not writer.transport.is_closing():
            t = time.monotonic()
            if t - state["pong"] > limit:
                state["why"] = "нет PONG %s с" % limit
                shut(writer, hard=True)
                return
            if t >= next_ping:
                writer.write(b"PING\n")
                next_ping = t + every
            await asyncio.sleep(max(0.01, min(next_ping, state["pong"] + limit) - t + 0.005))

    def ask_need(self, n):
        """NEED по управляющему; просьбы одного шага цикла склеиваются в одну строку."""
        self.need_pending += n
        if not self.need_scheduled:
            self.need_scheduled = True
            asyncio.get_running_loop().call_soon(self.flush_need)

    def flush_need(self):
        n, self.need_pending, self.need_scheduled = self.need_pending, 0, False
        c = self.ctrl
        if n > 0 and c is not None and not c.transport.is_closing():
            c.write(b"NEED %d\n" % n)

    def add_spare(self, sp):
        while self.waiters:                   # кто-то уже ждёт — сразу ему
            fut = self.waiters.popleft()
            if not fut.done():
                fut.set_result(sp)
                return
        self.spares.append(sp)
        sp.watch = asyncio.ensure_future(self.watch_spare(sp))
        while len(self.spares) > self.cfg["max_spares"]:
            old = self.spares.pop(0)
            old.watch.cancel()
            shut(old.writer)
            self.count["лишних запасных закрыто"] += 1

    async def watch_spare(self, sp):
        """ПК в запасное до клиента не пишет: данные или конец = соединение мёртвое."""
        try:
            await sp.reader.read(1)
        except Exception:                     # CancelledError (3.8+) сюда не попадает
            pass
        if sp in self.spares:
            self.spares.remove(sp)
        shut(sp.writer, hard=True)

    async def take_spare(self):
        """Самое свежее живое запасное или None."""
        while self.spares:
            sp = self.spares.pop()
            sp.watch.cancel()
            await asyncio.wait({sp.watch})    # дождаться отмены, не глотая отмену себя
            if not sp.writer.transport.is_closing() and not sp.reader.at_eof():
                return sp
            shut(sp.writer, hard=True)
        return None

    async def get_spare(self):
        """Запасное сразу или после NEED, но не дольше need_wait; None — не дождались."""
        sp = await self.take_spare()
        if sp is not None:
            return sp
        fut = asyncio.get_running_loop().create_future()
        self.waiters.append(fut)
        self.ask_need(1)
        try:
            await asyncio.wait({fut}, timeout=self.cfg["need_wait"])
        finally:
            fut.cancel()                      # уже готовый не тронется
            if fut in self.waiters:
                self.waiters.remove(fut)
        return None if fut.cancelled() else fut.result()

    def admit(self, key):
        """None — пустить, иначе причина отказа. Новые считаются только пропущенные."""
        if self.clients >= self.cfg["max_clients"]:
            return "всего клиентов уже %d" % self.cfg["max_clients"]
        e = self.per_ip.setdefault(key, [0, collections.deque()])
        t, win = time.monotonic(), self.cfg["per_ip_window"]
        while e[1] and t - e[1][0] > win:
            e[1].popleft()
        if e[0] >= self.cfg["per_ip_max"]:
            return "с адреса уже %d одновременно" % self.cfg["per_ip_max"]
        if len(e[1]) >= self.cfg["per_ip_new"]:
            return "с адреса больше %d новых за %s с" % (self.cfg["per_ip_new"], win)
        e[1].append(t)
        e[0] += 1
        return None

    async def on_client(self, reader, writer, first=b""):
        peer, local = writer.get_extra_info("peername"), writer.get_extra_info("sockname")
        try:
            ip = plain_ip(peer[0])
        except (TypeError, ValueError):
            writer.transport.abort()
            return
        # IPv6: сеть /64 — один «адрес» (у одного абонента их обычно целая /64).
        key = str(ip) if ip.version == 4 else str(ipaddress.ip_network("%s/64" % ip, strict=False))
        why = self.admit(key)
        if why:
            self.count["отказов по пределам"] += 1
            self.rare("cl " + key, "отказ клиенту %s: %s", ip, why)
            writer.transport.abort()
            return
        self.clients += 1
        sp = None
        try:
            tune(writer)
            sp = await self.get_spare()
            if sp is None:
                self.count["не дождались запасного"] += 1
                self.rare("need", "клиент не дождался запасного за %s с (ПК не на связи?)", self.cfg["need_wait"])
                return
            sp.writer.write(proxy_line(peer, local) + first)
            self.count["пар"] += 1
            a = asyncio.ensure_future(pump(reader, sp.writer))
            b = asyncio.ensure_future(pump(sp.reader, writer))
            try:   # кончилась одна сторона — закрываем обе, дописав буферы
                await asyncio.wait({a, b}, return_when=asyncio.FIRST_COMPLETED)
            finally:
                a.cancel()
                b.cancel()
        finally:
            self.clients -= 1
            self.per_ip[key][0] -= 1
            shut(writer)
            if sp is not None:
                shut(sp.writer)

    async def housekeeping(self):
        last = time.monotonic()
        while True:
            await asyncio.sleep(5)
            t, win = time.monotonic(), self.cfg["per_ip_window"]
            for k in [k for k, e in self.per_ip.items() if e[0] <= 0 and (not e[1] or t - e[1][-1] > win)]:
                del self.per_ip[k]
            if t - last >= self.cfg["stat_log_every"]:
                last, s = t, self.stat()
                log.info("сводка: запасных %d, клиентов %d, работает %d с; %s", s["spares"], s["clients"], s["uptime"],
                         ", ".join("%s %d" % kv for kv in sorted(self.count.items())) or "событий нет")

    async def shared_connection(self, sock, ctx):
        # Читаем с самого сокета ровно заголовок роли. Остальные байты,
        # включая пришедший тем же пакетом ClientHello, остаются в ядре.
        loop = asyncio.get_running_loop()
        async def header():
            first = await loop.sock_recv(sock, 1)
            if first == b"\x16":  # TLS Handshake от устройства
                return first
            if first != b"R":
                return None
            tail = b"YADOM2\n"
            while tail:
                data = await loop.sock_recv(sock, len(tail))
                if not data or not tail.startswith(data):
                    return None
                tail = tail[len(data):]
            return b""

        writer = None
        try:
            timeout = self.cfg["hello_timeout"]
            first = await asyncio.wait_for(header(), timeout)
            if first is None:
                return
            reader = asyncio.StreamReader(limit=CHUNK)
            protocol = asyncio.StreamReaderProtocol(reader)
            opts = {} if first else dict(ssl=ctx, ssl_handshake_timeout=timeout)
            transport, _ = await loop.connect_accepted_socket(lambda: protocol, sock, **opts)
            sock = None  # теперь соединением владеет transport
            writer = asyncio.StreamWriter(transport, protocol, reader, loop)
            if first:
                await self.on_client(reader, writer, first)
            else:
                await self.on_pc(reader, writer)
        except (OSError, asyncio.TimeoutError, ConnectionError):
            if writer is not None:
                shut(writer, hard=True)
        finally:
            if sock is not None:
                sock.close()

    async def accept_shared(self, listener, ctx):
        loop = asyncio.get_running_loop()
        limit = self.cfg["max_clients"] + self.cfg["max_spares"] + 1
        while True:
            try:
                conn, _ = await loop.sock_accept(listener)
            except OSError:
                await asyncio.sleep(0.2)
                continue
            if len(self.handshakes) >= limit:
                conn.close()
                continue
            task = asyncio.create_task(self.shared_connection(conn, ctx))
            self.handshakes.add(task)
            task.add_done_callback(self.handshakes.discard)

    async def listen_shared(self, port, ctx):
        for host in self.cfg["listen"]:
            listener = None
            try:
                family = socket.AF_INET6 if ":" in host else socket.AF_INET
                listener = socket.socket(family, socket.SOCK_STREAM)
                if os.name != "nt":
                    listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                if family == socket.AF_INET6:
                    listener.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 1)
                listener.setblocking(False)
                listener.bind((host, port))
                listener.listen(128)
            except OSError as e:
                if listener is not None:
                    listener.close()
                log.warning("общий порт %s:%d недоступен: %s", host, port, e.strerror or e)
                continue
            self.servers.append(listener)
            self.acceptors.append(asyncio.create_task(self.accept_shared(listener, ctx)))
        if not self.acceptors:
            raise ConfigError("не удалось открыть общий порт %d" % port)

    async def listen(self, cb, port, ctx=None):
        kw = {"limit": CHUNK}
        if ctx is not None:
            kw.update(ssl=ctx, ssl_handshake_timeout=self.cfg["hello_timeout"])
            if sys.version_info >= (3, 11):
                kw["ssl_shutdown_timeout"] = 5
        before = len(self.servers)
        for host in self.cfg["listen"]:
            try:
                self.servers.append(await asyncio.start_server(cb, host, port, **kw))
            except OSError as e:
                log.warning("не слушается %s порт %d: %s", host, port, e.strerror or e)
        if len(self.servers) == before:
            raise ConfigError("порт %d не открыть ни на одном адресе" % port)

    async def run(self):
        stop, loop = asyncio.Event(), asyncio.get_running_loop()
        for name in ("SIGTERM", "SIGINT"):
            try:
                loop.add_signal_handler(getattr(signal, name), stop.set)
            except (AttributeError, NotImplementedError, RuntimeError):
                pass                       # Windows: остановка — Ctrl+C или завершение процесса
        ctx = tls_context(self.cfg)
        # asyncio (3.11+) заранее берёт на каждое TLS-соединение буфер 256 КБ — при
        # десятках запасных и сотнях пар это основная память трубы. 64 КБ хватает.
        sslproto = getattr(asyncio, "sslproto", None)
        if sslproto is not None and getattr(sslproto.SSLProtocol, "max_size", 0) > TLS_BUF:
            sslproto.SSLProtocol.max_size = TLS_BUF
        ports = [self.cfg["client_port"]] + ([self.cfg["http_port"]] if self.cfg["browser"] else [])
        if self.cfg["pc_port"] == self.cfg["client_port"]:
            await self.listen_shared(self.cfg["pc_port"], ctx)
        else:
            await self.listen(self.on_pc, self.cfg["pc_port"], ctx)
            for p in ports:
                await self.listen(self.on_client, p)
        monitor = asyncio.create_task(self.watch.run())
        hk = asyncio.ensure_future(self.housekeeping())
        log.info("труба %s запущена: ПК — порт %d (TLS), клиенты — %s", VERSION, self.cfg["pc_port"],
                 ", ".join(map(str, ports)))
        try:
            await stop.wait()
        finally:
            hk.cancel()
            monitor.cancel()
            tasks = self.acceptors + list(self.handshakes)
            for task in tasks:
                task.cancel()
            if tasks:
                await asyncio.gather(*tasks, return_exceptions=True)
            for s in self.servers:
                s.close()
            for sp in self.spares:
                shut(sp.writer, hard=True)
            if self.ctrl is not None:
                shut(self.ctrl, hard=True)
            log.info("труба остановлена")


def main(argv=None):
    ap = argparse.ArgumentParser(description="Труба «Компьютер рядом» (протокол v1)")
    ap.add_argument("--config", default=DEFAULT_CONFIG, help="путь к relay.json")
    ap.add_argument("--check", action="store_true", help="только проверить конфиг и ключ")
    args = ap.parse_args(argv)
    if hasattr(sys.stderr, "reconfigure"):
        sys.stderr.reconfigure(encoding="utf-8", errors="replace")
    fmt = "%(levelname)s %(message)s" if os.environ.get("JOURNAL_STREAM") else "%(asctime)s %(levelname)s %(message)s"
    logging.basicConfig(level=logging.INFO, format=fmt, stream=sys.stderr)
    try:
        cfg = load_config(args.config)
        log.setLevel(getattr(logging, str(cfg["log_level"]).upper(), logging.INFO))
        if cfg["_unknown"]:
            log.warning("в конфиге неизвестные поля: %s", ", ".join(cfg["_unknown"]))
        tls_context(cfg)
    except (ConfigError, OSError, ssl.SSLError) as e:
        log.error("%s", e if isinstance(e, ConfigError) else "ключ или сертификат: %s" % e)
        return 2
    if args.check:
        log.info("конфиг в порядке")
        return 0
    try:
        asyncio.run(Relay(cfg).run())
    except ConfigError as e:
        log.error("%s", e)
        return 1
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
