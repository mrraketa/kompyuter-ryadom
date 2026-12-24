"""check.ps1 -WithRelay. Сетевые части двух приложений и имитация веб-входа.
Только временная сборка с искусственным источником. Никаких реальных устройств.
"""
import base64
from contextlib import closing
import hashlib
import hmac
import http.client
import http.cookies
import importlib.util
import json
from pathlib import Path
import queue
import re
import secrets
import socket
import ssl
import subprocess
import sys
import threading
import time

D = Path.cwd().resolve()
if D.parent.name != 'ryadom-stend' or not D.name.startswith('recovery-') or not (D/'synthetic.flag').is_file():
    raise SystemExit('Запускается только из check.ps1')
spec = importlib.util.spec_from_file_location('master', Path(__file__).resolve().parents[1]/'master'/'proverka-mastera.py')
m = importlib.util.module_from_spec(spec)
spec.loader.exec_module(m)
HOST = '127.0.0.1'
AUTHORITY = f'{HOST}:{m.CL_PORT}'
BASE = D/'clients'


def check(condition, message):
    if not condition:
        raise RuntimeError(message)
    print('OK', message)


def codes(key):
    """Разные шаги аутентификатора, как при трёх последовательных входах."""
    last = -1
    while True:
        step = int(time.time() // 30)
        if step <= last:
            time.sleep(.2)
            continue
        last = step
        mac = hmac.digest(key, step.to_bytes(8, 'big'), 'sha1')
        i = mac[-1] & 15
        yield '%06d' % ((int.from_bytes(mac[i:i+4], 'big') & 0x7fffffff) % 1000000)


def connection(pin):
    # Доверие только одноразовому ключу ПК из журнала копии. Системные сертификаты не меняем.
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    conn = http.client.HTTPSConnection(HOST, m.CL_PORT, context=ctx, timeout=8)
    conn.connect()
    if m.pin_from_der(conn.sock.getpeercert(binary_form=True), BASE) != pin:
        conn.close()
        raise RuntimeError('Чужой ключ стенда')
    return conn


def request(pin, path, cookie='', key=None, method='GET', body=None, headers=None):
    conn = connection(pin)
    try:
        if key is not None:
            m.app_proof(conn.sock, pin, key)
        h = dict(headers or {})
        if cookie:
            h['Cookie'] = cookie
        conn.request(method, path, body=body, headers=h)
        res = conn.getresponse()
        return res.status, res.headers, res.read(65536) if res.status != 101 else b''
    finally:
        conn.close()


def no_browser(pin, otp, cookie=''):
    # Даже с действующим кодом или cookie. Включая имена и заголовки приложений.
    check(request(pin, '/hello')[0] == 204, 'Проверка связи без доступа к экрану')
    for path in ('/', '/index.html', '/auth', '/?pin=' + otp, '/stat',
                 '/ws', '/wsv', '/wsa', '/wsm', '/clip', '/q', '/i', '/pokaz', '/s', '/mjpeg'):
        headers = {'User-Agent': 'Ryadom/31'}
        if path.startswith('/ws'):
            headers.update({'Connection': 'Upgrade', 'Upgrade': 'websocket',
                            'Sec-WebSocket-Version': '13', 'Sec-WebSocket-Key': base64.b64encode(secrets.token_bytes(16)).decode()})
        status, h, data = request(pin, path, cookie, headers=headers)
        if status != 403 or data or 'Set-Cookie' in h:
            raise RuntimeError('Обычный запрос не отклонён: ' + path.partition('?')[0])
    for form in ('/login', '/web-login'):
        status, h, data = request(pin, form, cookie, method='POST', body='pin=' + otp,
                                  headers={'Content-Type': 'application/x-www-form-urlencoded', 'Sec-Fetch-Site': 'same-origin'})
        check(status == 403 and not data and 'Set-Cookie' not in h,
              form + ', статус, каналы видео, звука, ввода и буфер закрыты' + (' даже с cookie' if cookie else ''))


def enrollment(pin, otp, key):
    no_browser(pin, otp)
    status, h, _ = request(pin, '/?pin=' + otp, key=key)
    check(status == 302 and h.get('Location') == '/', 'Приложение вошло тем же кодом, браузер его не израсходовал')
    ticket = http.cookies.SimpleCookie(h['Set-Cookie'])['t']
    check(ticket['secure'] and ticket['httponly'] and ticket['samesite'].lower() == 'lax',
          'Cookie содержит Secure, HttpOnly и SameSite=Lax')
    cookie = ticket.OutputString(attrs=[])
    no_browser(pin, otp, cookie)
    status, h, page = request(pin, '/', cookie, key)
    check(status == 200 and 'no-store' in h['Cache-Control'] and b'<title>' in page
          and b'<script' not in page and ticket.value.encode() not in page, 'В ответе только имя ПК без скрипта и пропуска')
    status, _, body = request(pin, '/stat', cookie, key)
    link = json.loads(body).get('relay') if status == 200 else None
    check(link == f'https://{AUTHORITY}/#k={pin}', 'Ссылка на VPS содержит порт клиента и ключ ПК')
    other = m.app_key()
    check(request(pin, '/stat', cookie, other)[0] == 401 and request(pin, '/wsv?t=' + ticket.value, key=other)[0] == 401,
          'Новый ключ со старым пропуском не открывает статус или видео')
    with closing(connection(pin)) as conn:
        proof = m.app_proof(conn.sock, pin, key)
    with closing(connection(pin)) as conn:
        try:
            m.app_proof(conn.sock, pin, key, replay=proof)
            conn.request('GET', '/stat', headers={'Cookie': cookie})
            raise RuntimeError('Сервер принял повтор подписи: ' + str(conn.getresponse().status))
        except (ConnectionError, ssl.SSLEOFError):
            print('OK Повтор старой подписи отклонён')
    return cookie, link


def password_modes(pin, otp):
    # Только тестовые методы одноразовой копии. Пароль не помещаем в URL или журнал.
    data = "u=test-device&p=Test1-" + secrets.token_urlsafe(18)
    check(m.req("POST", "/test-parol", data) == (200, "ok"), "Придуман пароль для стенда")
    headers = {"Content-Type": "application/x-www-form-urlencoded"}
    for mode in ("password", "both"):
        check(m.req("GET", "/test-login?m=" + mode) == (200, "ok"), "Способ входа " + mode)
        key = m.app_key()
        status, _, body = request(pin, "/auth", key=key)
        check(status == 200 and json.loads(body)["login"] == mode, "Приложению передан выбранный способ входа")
        if mode == "both":
            status, h, _ = request(pin, "/login", key=key, method="POST", body=data, headers=headers)
            check(status == 200 and "Set-Cookie" not in h, "Пароля без кода недостаточно")
            data += "&pin=" + next(otp)
        status, h, _ = request(pin, "/login", method="POST", body=data, headers=headers)
        check(status == 403 and "Set-Cookie" not in h, "Обычный веб-запрос отклонён до проверки данных")
        status, h, _ = request(pin, "/login", key=key, method="POST", body=data, headers=headers)
        check(status == 302 and "Set-Cookie" in h, "Вход с подтверждением приложения по " + mode)
        cookie = http.cookies.SimpleCookie(h["Set-Cookie"])["t"].OutputString(attrs=[])
        check(request(pin, "/stat", cookie, key)[0] == 200 and request(pin, "/stat", cookie, m.app_key())[0] == 401,
              "Пропуск привязан к ключу устройства для " + mode)


class Client:
    def __init__(self, name, cmd):
        self.name = name
        self.frames = queue.Queue()
        self.revoked = threading.Event()
        self.proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                     encoding='utf-8', cwd=D)
        print(name, 'PID', self.proc.pid)
        threading.Thread(target=self.reader, daemon=True).start()

    def reader(self):
        for line in self.proc.stdout:
            if line.strip() == 'FRAME':
                self.frames.put(time.monotonic())
            if line.strip() == 'REVOKED':
                self.revoked.set()
        self.frames.put(None)

    def start(self, url, other_key, otp):
        since = time.monotonic()
        self.proc.stdin.write(f'{url}\n{other_key}\n{otp}\n')
        self.proc.stdin.flush()
        self.wait(since, 'вход с проверкой ключа и первый пакет', 15)

    def wait(self, since, label, limit):
        until = since + limit
        try:
            while True:
                t = self.frames.get(timeout=max(0, until - time.monotonic()))
                if t is None:
                    raise RuntimeError(f'{self.name} завершился, код {self.proc.wait(timeout=3)}')
                if t >= since:
                    check(t <= until, f'{self.name}, {label} за {t - since:.2f} с')
                    return
        except queue.Empty:
            raise RuntimeError(f'{self.name}, нет пакета за {limit} с') from None

    def stop(self):
        try:
            self.proc.stdin.close()
            self.proc.wait(4)
        except (OSError, subprocess.TimeoutExpired):
            if self.proc.poll() is None:
                self.proc.kill()
                self.proc.wait(5)


def run():
    for port in (m.PORT, m.PC_PORT, m.CL_PORT):
        with m.reserve(HOST, port):
            pass
    with m.reserve(HOST, m.FIND_PORT, socket.SOCK_DGRAM):
        pass
    BASE.mkdir()
    txt = BASE/'txt'
    txt.mkdir()
    key = secrets.token_bytes(20)
    (txt/'totp.txt').write_bytes(base64.b32encode(key))
    otp = codes(key)
    fake = str(BASE/'fake')
    exe = m.copy_server(str(D/'Телефон на экране.exe'), str(BASE))
    check(m.build_fake(fake), 'Подставной SSH готов')
    srv = m.Srv(exe, fake)
    relay_dir = BASE/'relay'
    clients = []
    relay, other_key, secret, _ = m.start_relay(str(relay_dir), HOST, m.CL_PORT)
    try:
        # На чистом стенде ключ программы ещё не добавлен в заказ.
        password = 'RyadomFixturePw-' + secrets.token_urlsafe(18)
        m.fake_cfg(fake, str(BASE/'server'), str(BASE/'ssh.log'), 'ok', other_key, secret,
                   hashlib.sha256(password.encode()).hexdigest())
        check(srv.start(), 'Копия запущена без ввода')
        state = m.master(HOST, password)
        check(state.get('ready') == '1', 'Мастер подтвердил связь через relay.py')
        log = m.read(BASE/'ssh.log')
        check('fixture-password-in-env=no' in log and 'fixture-password-in-env=yes' not in log
              and srv.env_marker not in log and password not in log and not re.search(r'^env ', log, re.M),
              'Журнал имитатора SSH без тестового пароля и значений окружения')
        check(m.parse(m.read(txt/'vps.txt')).get('browser') == '0', 'В настройках браузер выключен')
        pin = re.search(r'отпечаток ключа этого компьютера ([A-Za-z0-9_-]{43})', m.read(txt/'start.txt')).group(1)
        device = m.app_key()
        # На одноразовой копии отдельно проверяем отказ записи ключа при первой регистрации.
        blocked = txt/'vps-apps.txt.new'
        before = m.read(txt/'devices.txt')
        blocked.mkdir()
        try:
            status, headers, _ = request(pin, '/?pin=' + next(otp), key=device)
            check(status == 503 and 'Set-Cookie' not in headers and m.read(txt/'devices.txt') == before,
                  'Сбой записи привязки не оставил устройство или пропуск')
        finally:
            blocked.rmdir()
        cookie, link = enrollment(pin, next(otp), device)
        # Устаревший флаг в сохранённой конфигурации не должен открыть веб-вход.
        srv.stop()
        settings = txt/'vps.txt'
        settings.write_bytes(settings.read_bytes().replace(b'browser=0', b'browser=1'))
        check(srv.start(), 'Копия ПК запущена с прежним browser=1')
        def ready():
            try:
                return request(pin, '/stat', cookie, device)[0] == 200
            except (OSError, http.client.HTTPException):
                return False
        check(m.wait(ready, 25), 'Привязка ключа сохраняется после перезапуска ПК')
        no_browser(pin, '000000', cookie)
        for name, cmd in [('Android', [sys.argv[1], '-Dryadom.test.ephemeral=true', '-cp', 'classes', 'ru.raketo4ka.ryadom.net.RelayCheck']),
                          ('Windows', [str(D/'RelayCheck.exe')])]:
            client = Client(name, cmd)
            clients.append(client)
            client.start(link, other_key, next(otp))
            if name == 'Android':
                for attempt in range(2):
                    since = time.monotonic()
                    client.proc.stdin.write('handoff\n')
                    client.proc.stdin.flush()
                    client.wait(since, 'смена сети, новый кадр через тот же VPS с ключом ПК', 6)
                    check(not client.revoked.is_set(), 'Смена сети сохранила вход')

        # Прерываем только собственный ретранслятор. Те же экземпляры Session ждут возврата.
        m.stop_relay(relay)
        time.sleep(3)
        since = time.monotonic()
        relay = subprocess.Popen([sys.executable, '-I', str(relay_dir/'relay.py'),
                                  '--config', str(relay_dir/'relay.json')], cwd=relay_dir,
                                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        print('relay.py PID', relay.pid)
        check(m.wait(lambda: m.owns_listeners(relay, HOST, m.PC_PORT, m.CL_PORT), 15),
              'После обрыва оба порта заняты нашим процессом ретранслятора')
        for client in clients:
            client.wait(since, 'возврат видео без нового кода', 35)
        check(m.req('GET', '/test-reset') == (200, 'ok'), 'Доступ отозван на копии ПК')
        check(request(pin, '/stat', cookie, device)[0] == 401, 'Отозванный пропуск не действует даже со своим ключом')
        for client in clients:
            check(client.revoked.wait(8), f'{client.name}, открытый сеанс потерял доступ и запросил код')
        for client in clients:
            client.stop()
        clients.clear()
        password_modes(pin, otp)
    finally:
        for client in clients:
            client.stop()
        srv.stop()
        m.stop_relay(relay)


if __name__ == '__main__':
    run()
