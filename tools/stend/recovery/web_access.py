"""ПК20. Вызывать из video.run() после видеопроверок, до остановки копии."""
import re
import time
from base64 import b64encode
from contextlib import closing
from hashlib import sha1
from html import unescape
from html.parser import HTMLParser
from http.client import HTTPConnection
from http.cookies import SimpleCookie
from pathlib import Path
from secrets import token_bytes
from urllib.parse import unquote, urlencode

_ADDR = ('127.0.0.1', 8796)
_OWN = 'http://%s:%d' % _ADDR
_OTHER = 'http://127.0.0.1:8797'  # Только значение Origin.


def _require(ok, message):
    if not ok:
        raise AssertionError(message)


def _request(method, path, statuses, headers=None, body=None, on_open=None):
    with closing(HTTPConnection(*_ADDR, timeout=3)) as conn:
        conn.request(method, path, body=body, headers=headers or {})
        with conn.getresponse() as r:
            _require(r.status in statuses, f"{method} {path.partition('?')[0]} вернул {r.status}, ожидалось {statuses}")
            if on_open:
                on_open(r)
            return r.headers, r.read()


class _Page(HTMLParser):
    def __init__(self):
        super().__init__()
        self.login = self.pin = False
        self.nonces = set()

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == 'form':
            self.login = (a.get('method') or '').lower() == 'post' and a.get('action') == '/web-login'
        elif tag == 'input' and self.login and a.get('name') == 'pin':
            self.pin = True
        elif tag == 'script':
            self.nonces.add(a.get('nonce'))

    def handle_endtag(self, tag):
        if tag == 'form':
            self.login = False


def _pages(cookie=None):
    seen, pages = set(), []
    for _ in range(2):
        h, body = _request('GET', '/', (200,), cookie)
        html = body.decode('utf-8')
        page = _Page()
        page.feed(html)
        page.close()
        if cookie:
            _require(not page.pin and '/wsv' in html, 'Не открылась страница управления')
        else:
            _require(page.pin, 'Нужна форма с полем pin и POST на /web-login')
        _require(h.get('X-Frame-Options', '').strip().upper() == 'DENY', 'Нет X-Frame-Options DENY')
        _require('no-store' in map(str.strip, h.get('Cache-Control', '').lower().split(',')), 'Нет no-store')
        parts = (d.split() for d in h.get('Content-Security-Policy', '').split(';'))
        csp = {p[0].lower(): p[1:] for p in parts if p}
        _require(csp.get('frame-ancestors') == ["'none'"], 'Нужен запрет frame-ancestors')
        _require(csp.get('connect-src') == ["'self'", _OWN.replace('http:', 'ws:')] and
                 csp.get('form-action') == ["'self'"], 'Нужны свои каналы и форма')
        _require(h.get('Referrer-Policy') == 'origin' and h.get('X-Content-Type-Options') == 'nosniff',
                 'Неполная защита ответа')
        scripts = csp.get('script-src', [])
        _require(page.nonces and all(n and f"'nonce-{n}'" in scripts for n in page.nonces),
                 'У скрипта нет nonce из CSP')
        _require(seen.isdisjoint(page.nonces), 'При повторном GET / совпали nonce')
        seen.update(page.nonces)
        pages.append(unquote(unescape(html)))
    return pages


def _revoke(response):
    # Канал уже принят. Не отправляем команд, проверяем закрытие сервером.
    _, answer = _request('GET', '/test-reset', (200,))
    _require(answer == b'ok', 'Не удалось сбросить доступ тестовой копии')
    deadline = time.monotonic() + 3
    try:
        while time.monotonic() < deadline:
            if not response.fp.read1(2048):
                return
    except ConnectionResetError:
        return
    raise AssertionError('После отзыва остался активный канал')


def _ws(cookie, statuses, origin=_OWN, on_open=None):
    key = b64encode(token_bytes(16)).decode('ascii')
    h, _ = _request('GET', '/ws', statuses, {
        **cookie, 'Origin': origin, 'Upgrade': 'websocket', 'Connection': 'Upgrade',
        'Sec-WebSocket-Version': '13', 'Sec-WebSocket-Key': key,
    }, on_open=on_open)
    if 101 in statuses:
        digest = sha1((key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').encode('ascii'))
        _require(h.get('Upgrade', '').lower() == 'websocket' and
                 h.get('Sec-WebSocket-Accept') == b64encode(digest.digest()).decode('ascii'),
                 'Неверное подтверждение WebSocket')


def _other_forms(form, pin):
    # Ключ генерирует изолированная копия. Просмотр ссылки даже со старым go=1
    # не расходует его. Только одно подтверждение с той же страницы даёт вход.
    _, data = _request('GET', '/test-once', (200,))
    key = data.split()[0].decode('ascii')
    _require(re.fullmatch('[0-9a-f]{32}', key), 'Не создан разовый ключ')
    for suffix in ('', '&go=1'):
        h, html = _request('GET', '/?once=' + key + suffix, (200,))
        _require('Set-Cookie' not in h and b"method='post' action='/web-login'" in html
                 and h.get('Referrer-Policy') == 'origin' and h.get('X-Frame-Options') == 'DENY',
                 'Кнопка подтверждения одноразового входа')
    body = urlencode({'once': key, 'go': '1'})
    _request('POST', '/web-login', (403,), {**form, 'Origin': _OTHER}, body)
    h, _ = _request('POST', '/web-login', (302,), form, body)
    _require('Set-Cookie' in h, 'Нет подтверждения входа по ссылке')
    h, _ = _request('POST', '/web-login', (200,), form, body)
    _require('Set-Cookie' not in h, 'Повторное подтверждение ссылки')

    credentials = {'u': 'stand', 'p': token_bytes(18).hex()}
    _, result = _request('POST', '/test-parol', (200,), form, urlencode(credentials))
    _require(result == b'ok', 'Пароль стенда')
    for mode in ('password', 'both'):
        _, result = _request('GET', '/test-login?m=' + mode, (200,))
        _require(result == b'ok', 'Не включён режим ' + mode)
        h, html = _request('GET', '/', (200,))
        _require(b"method='post' action='/login'" in html and b"name='p'" in html and
                 (b"name='pin'" in html) == (mode == 'both') and
                 h.get('X-Frame-Options') == 'DENY' and b'<script nonce=' in html, 'Форма ' + mode)
        fields = dict(credentials)
        if mode == 'both':
            fields['pin'] = pin
        _request('POST', '/login', (403,), {**form, 'Origin': _OTHER}, urlencode(fields))
        h, _ = _request('POST', '/login', (302,), form, urlencode(fields))
        grant = SimpleCookie(h['Set-Cookie'])['t']
        _require(grant['httponly'] and grant.value, 'Нет защищённой cookie ' + mode)
        for page in _pages({'Cookie': 't=' + grant.coded_value}):
            _require(grant.value not in page and fields['p'] not in page, 'Данные входа в странице ' + mode)
    _, result = _request('GET', '/test-login?m=code', (200,))
    _require(result == b'ok', 'Не восстановлен режим кода')
    print('Одноразовая ссылка, пароль, пароль с кодом OK', flush=True)


def check(addr):
    if type(addr) is not tuple or addr != _ADDR or type(addr[1]) is not int:
        raise ValueError('Допустим только адрес стенда video.py')
    root = Path.cwd().resolve()
    fixture = root / 'txt' / 'pin.txt'
    if ('ryadom-stend' not in root.parts or not (root / 'synthetic.flag').is_file()
            or fixture.resolve() != fixture):
        raise RuntimeError('Нужна одноразовая копия check.ps1')
    pin, native = fixture.read_text(encoding='utf-8-sig').splitlines()
    _require(re.fullmatch('[0-9]{6}', pin) and re.fullmatch('[0-9a-f]{32}', native),
             'Неверный формат тестовых данных video.py')

    forms = _pages()
    form = {'Content-Type': 'application/x-www-form-urlencoded', 'Origin': _OWN}
    body = urlencode({'pin': pin}).encode('ascii')
    h, _ = _request('POST', '/web-login', (403,), {**form, 'Origin': _OTHER}, body)
    _require('Set-Cookie' not in h, 'Чужому Origin выдана cookie')
    h, _ = _request('GET', '/web-login', (403, 405), form)
    _require('Set-Cookie' not in h, 'GET /web-login выдал cookie')
    _request('POST', '/web-login', (403,), {**form, 'Sec-Fetch-Site': 'cross-site'}, body)
    _request('POST', '/web-login', (403,), {**form, 'Origin': _OWN.replace('http:', 'https:')}, body)
    _request('POST', '/web-login', (403,), {'Content-Type': form['Content-Type']}, body)
    _request('POST', '/web-login', (400,), form, body + b'&unsupported=1')
    _request('POST', '/web-login', (415,), {**form, 'Content-Type': 'text/plain'}, body)
    h, _ = _request('POST', '/web-login', (302, 303), form, body)
    _require(h.get('Location') == '/', 'После входа нужен переход на /')
    t = SimpleCookie(h.get('Set-Cookie', '')).get('t')
    _require(t and t.value and t['httponly'], 'Нет HttpOnly cookie t')
    cookie = {'Cookie': 't=' + t.coded_value}
    for html in forms + _pages(cookie):
        _require(t.value not in html and native not in html and '@@TOK@@' not in html,
                 'В HTML попал пропуск или его шаблон')
        _require(not re.search(r'ryadom://open[^;\r\n]*[?&]t=', html, re.I),
                 'В Android-ссылке передаётся пропуск')

    # Без строки запроса и команд. Нативная проверка использует пару из video.py.
    web = {**cookie, 'Origin': _OWN, 'X-Ryadom-Input': '1'}
    _request('POST', '/i', (204,), web)
    _request('POST', '/i', (204,), {'Cookie': 't=' + native, 'X-Ryadom-T': native})
    for case, headers in (
        ('чужой Origin', {**web, 'Origin': _OTHER}),
        ('без Origin', {**cookie, 'X-Ryadom-Input': '1'}),
        ('без X-Ryadom-Input', {**cookie, 'Origin': _OWN}),
        ('неверный X-Ryadom-Input', {**web, 'X-Ryadom-Input': '0'}),
        ('без cookie', {'Origin': _OWN, 'X-Ryadom-Input': '1'}),
    ):
        try:
            _request('POST', '/i', (403,) if 'Cookie' in headers else (401, 403), headers)
        except AssertionError as exc:
            raise AssertionError(case) from exc
    _request('GET', '/stat', (200,), cookie)
    _request('GET', '/stat', (403,), {**cookie, 'Origin': _OTHER})
    _request('GET', '/i', (403,), web)
    _request('POST', '/i?t=' + native, (403,), {'X-Ryadom-Input': '1', 'Origin': _OWN})
    h, _ = _request('GET', '/setup', (404,), {**cookie, 'Sec-Fetch-Site': 'none', 'Sec-Fetch-Mode': 'navigate'})
    _require(h.get('X-Frame-Options') == 'DENY' and "frame-ancestors 'none'" in h.get('Content-Security-Policy', ''),
             'Страница отсутствующего архива без защиты')
    _request('GET', '/setup', (403,), {**cookie, 'Sec-Fetch-Site': 'cross-site'})
    _ws(cookie, (403,), _OTHER)
    _ws(cookie, (101,), on_open=_revoke)
    _request('GET', '/stat', (401,), cookie)
    _ws(cookie, (401,))
    _other_forms(form, fixture.read_text(encoding='utf-8-sig').splitlines()[0])
