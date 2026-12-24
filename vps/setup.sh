#!/usr/bin/env bash
# Настройка VPS под трубу «Компьютер рядом» (протокол v1, см. PROTOKOL.md).
# Ubuntu 22.04/24.04, Debian 12. Запускать от root из папки, где лежат
# relay.py и ryadom-relay.service. Повторный запуск безопасен: ключ сервера и
# секрет не меняются, служба перезапускается (ПК переподключится сам).
#
#   sudo bash setup.sh               поставить или обновить
#   sudo bash setup.sh --browser     то же и открыть порт 80 (доступ из браузера)
#   sudo bash setup.sh --no-browser  то же и закрыть порт 80
#   sudo bash setup.sh --show        только напечатать две строки для ПК
#   bash setup.sh --pin файл.pem     отпечаток сертификата (для сверки)
#
# В stdout — ровно две строки для ПК (txt\vps.txt: pin= и secret=):
#   RELAY_PIN=<отпечаток ключа сервера>
#   RELAY_SECRET=<64 hex>
# Всё остальное (ход работы, предупреждения) — в stderr.
set -euo pipefail
umask 077

ETC=/etc/ryadom-relay
OPT=/opt/ryadom-relay
UNIT=/etc/systemd/system/ryadom-relay.service
RUSER=ryadom-relay
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
export DEBIAN_FRONTEND=noninteractive

say() { printf '[ryadom] %s\n' "$*" >&2; }
die() { printf '[ryadom] ОШИБКА: %s\n' "$*" >&2; exit 1; }

# Отпечаток по договору: SHA-256 от DER SubjectPublicKeyInfo, base64url без '='.
pin_of() {
  openssl x509 -in "$1" -noout -pubkey \
    | openssl pkey -pubin -outform DER \
    | openssl dgst -sha256 -binary \
    | openssl base64 -A | tr '+/' '-_' | tr -d '=\n'
  printf '\n'
}

# Записать stdin в файл целиком (через .new) с нужными правами.
put() {
  cat > "$1.new"
  chmod "$2" "$1.new"
  mv -f "$1.new" "$1"
}

conf_get() {  # поля конфига одной строкой: pc_port client_port http_port browser(0/1)
  python3 -c 'import json,sys; c=json.load(open(sys.argv[1]))
print(c.get("pc_port",8443), c.get("client_port",443), c.get("http_port",80), 1 if c.get("browser") else 0)' "$ETC/relay.json"
}

print_lines() {
  [ -s "$ETC/relay.pem" ] && [ -s "$ETC/relay.json" ] || die "труба ещё не настроена: sudo bash setup.sh"
  printf 'RELAY_PIN=%s\n' "$(pin_of "$ETC/relay.pem")"
  printf 'RELAY_SECRET=%s\n' "$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["secret"])' "$ETC/relay.json")"
}

need_root() { [ "$(id -u)" -eq 0 ] || die "нужен root: sudo bash setup.sh"; }

APT_UPDATED=0
need_pkg() {  # поставить только недостающие пакеты
  local p miss=()
  for p in "$@"; do
    dpkg-query -W -f='${Status}' "$p" 2>/dev/null | grep -q 'install ok installed' || miss+=("$p")
  done
  [ "${#miss[@]}" -eq 0 ] && return 0
  if [ "$APT_UPDATED" -eq 0 ]; then
    (umask 022; apt-get update -q >&2)
    APT_UPDATED=1
  fi
  say "ставлю пакеты: ${miss[*]}"
  # umask 022: иначе файлы, что создают скрипты пакетов (кэш python и т. п.), станут 0600.
  (umask 022; apt-get install -y -q --no-install-recommends "${miss[@]}" >&2)
}

BROWSER=keep
case "${1:-}" in
  --pin)        [ $# -eq 2 ] || die "нужно: bash setup.sh --pin файл.pem"; pin_of "$2"; exit 0 ;;
  --show)       need_root; print_lines; exit 0 ;;
  --browser)    BROWSER=1 ;;
  --no-browser) BROWSER=0 ;;
  "")           ;;
  *)            die "неизвестный ключ: $1 (есть --browser, --no-browser, --show, --pin)" ;;
esac

need_root
command -v systemctl >/dev/null 2>&1 || die "нужен systemd"
command -v apt-get >/dev/null 2>&1 || die "нужен apt (Ubuntu или Debian)"
[ -f "$HERE/relay.py" ] || die "рядом с setup.sh нет relay.py"
[ -f "$HERE/ryadom-relay.service" ] || die "рядом с setup.sh нет ryadom-relay.service"
if [ -r /etc/os-release ]; then
  # shellcheck disable=SC1091
  . /etc/os-release
  case "${ID:-}" in ubuntu|debian) ;; *) say "внимание: проверялось только для Ubuntu и Debian (здесь ${ID:-?})" ;; esac
fi

# ---------- 1. Пакеты из стандартного образа ----------
need_pkg python3 openssl unattended-upgrades
python3 -c 'import sys; sys.exit(sys.version_info < (3, 8))' || die "нужен python3 версии 3.8 или новее"

# ---------- 2. Пользователь без прав для трубы ----------
if ! id -u "$RUSER" >/dev/null 2>&1; then
  useradd --system --user-group --no-create-home --home-dir /nonexistent --shell /usr/sbin/nologin "$RUSER"
  say "создан пользователь $RUSER (без входа, без домашней папки)"
fi

# ---------- 3. Файлы ----------
install -d -m 0755 -o root -g root "$OPT"
install -m 0644 -o root -g root "$HERE/relay.py" "$OPT/relay.py"
install -d -m 0700 -o root -g root "$ETC"

# Ключ и самоподписанный сертификат сервера. Есть — не трогаем: иначе сменится отпечаток.
if [ ! -s "$ETC/relay.key" ] || [ ! -s "$ETC/relay.pem" ]; then
  say "создаю ключ и сертификат сервера"
  openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 3650 -subj "/CN=ryadom-relay" \
    -keyout "$ETC/relay.key.new" -out "$ETC/relay.pem.new" >/dev/null 2>&1 \
    || die "openssl не создал ключ"
  chmod 0600 "$ETC/relay.key.new" "$ETC/relay.pem.new"
  mv -f "$ETC/relay.key.new" "$ETC/relay.key"
  mv -f "$ETC/relay.pem.new" "$ETC/relay.pem"
fi

# Конфиг: секрет создаётся один раз, остальные поля — по умолчанию, если их нет.
python3 - "$ETC/relay.json" "$BROWSER" <<'PY'
import json, os, secrets, sys
path, browser = sys.argv[1], sys.argv[2]
cfg = {}
if os.path.exists(path):
    with open(path) as f:
        cfg = json.load(f)
sec = str(cfg.get("secret", ""))
if len(sec) != 64 or any(c not in "0123456789abcdef" for c in sec.lower()):
    cfg["secret"] = secrets.token_hex(32)
for k, v in (("cert", "relay.pem"), ("key", "relay.key"), ("pc_port", 8443),
             ("client_port", 443), ("http_port", 80), ("browser", False)):
    cfg.setdefault(k, v)
if browser in ("0", "1"):
    cfg["browser"] = browser == "1"
fd = os.open(path + ".new", os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
with os.fdopen(fd, "w") as f:
    json.dump(cfg, f, indent=2)
    f.write("\n")
os.replace(path + ".new", path)
PY
chown root:root "$ETC"/relay.json "$ETC"/relay.key "$ETC"/relay.pem
chmod 0600 "$ETC"/relay.json "$ETC"/relay.key "$ETC"/relay.pem
python3 -I "$OPT/relay.py" --config "$ETC/relay.json" --check 2>&1 | sed 's/^/[relay] /' >&2
read -r PC_PORT CL_PORT HTTP_PORT BROWSER_ON < <(conf_get)

# ---------- 4. Служба systemd с ограничениями ----------
install -m 0644 -o root -g root "$HERE/ryadom-relay.service" "$UNIT"
systemctl daemon-reload
systemctl enable ryadom-relay.service >/dev/null 2>&1
systemctl restart ryadom-relay.service
sleep 2
if ! systemctl is-active --quiet ryadom-relay.service; then
  journalctl -u ryadom-relay.service -n 30 --no-pager >&2 || true
  die "служба ryadom-relay не запустилась (журнал выше)"
fi
say "служба ryadom-relay работает"

# ---------- 5. Файрвол: входящие только SSH, $CL_PORT, $PC_PORT (и $HTTP_PORT при браузере) ----------
SSH_PORTS=$(sshd -T 2>/dev/null | awk '$1 == "port" {print $2}' | sort -u | tr '\n' ' ')
[ -n "${SSH_PORTS// /}" ] || SSH_PORTS=22
if command -v ufw >/dev/null 2>&1; then
  ufw default deny incoming >&2
  ufw default allow outgoing >&2
  for p in $SSH_PORTS; do ufw limit "$p/tcp" >&2; done
  ufw allow "$CL_PORT/tcp" >&2
  ufw allow "$PC_PORT/tcp" >&2
  if [ "$BROWSER_ON" = 1 ]; then
    ufw allow "$HTTP_PORT/tcp" >&2
  else
    ufw delete allow "$HTTP_PORT/tcp" >/dev/null 2>&1 || true
  fi
  ufw --force enable >&2
  say "файрвол: ufw"
else
  need_pkg nftables
  if [ -f /etc/nftables.conf ] && [ ! -f /etc/nftables.conf.ryadom-old ]; then
    cp -p /etc/nftables.conf /etc/nftables.conf.ryadom-old
  fi
  OPEN_PORTS="$CL_PORT, $PC_PORT"
  [ "$BROWSER_ON" = 1 ] && OPEN_PORTS="$OPEN_PORTS, $HTTP_PORT"
  SSH_SET=$(printf '%s' "$SSH_PORTS" | xargs | tr ' ' ',')
  put /etc/nftables.conf 0644 <<EOF
#!/usr/sbin/nft -f
# Создано setup.sh трубы «Компьютер рядом». Прежний файл: /etc/nftables.conf.ryadom-old
flush ruleset
table inet filter {
  chain input {
    type filter hook input priority 0; policy drop;
    ct state established,related accept
    ct state invalid drop
    iif "lo" accept
    meta l4proto { icmp, ipv6-icmp } accept
    tcp dport { $SSH_SET } accept
    tcp dport { $OPEN_PORTS } accept
  }
  chain forward {
    type filter hook forward priority 0; policy drop;
  }
  chain output {
    type filter hook output priority 0; policy accept;
  }
}
EOF
  nft -c -f /etc/nftables.conf || die "nft не принял /etc/nftables.conf"
  systemctl enable nftables.service >/dev/null 2>&1
  systemctl restart nftables.service
  say "файрвол: nftables"
fi

# ---------- 6. SSH только по ключу ----------
# Имя на 00-: sshd берёт ПЕРВОЕ найденное значение, а облачные образы кладут
# 50-cloud-init.conf с PasswordAuthentication yes.
KEYS=0
for h in /root "$(getent passwd "${SUDO_USER:-root}" | cut -d: -f6)"; do
  [ -n "$h" ] && [ -s "$h/.ssh/authorized_keys" ] && KEYS=1
done
if [ "$KEYS" -eq 0 ]; then
  say "ВНИМАНИЕ: ключей SSH (authorized_keys) нет — вход по паролю НЕ выключаю, чтобы не запереть сервер"
else
  grep -qiE '^[[:space:]]*Include[[:space:]]+/etc/ssh/sshd_config\.d/' /etc/ssh/sshd_config \
    || say "внимание: sshd_config не подключает sshd_config.d — настройка ниже может не действовать"
  install -d -m 0755 /etc/ssh/sshd_config.d
  put /etc/ssh/sshd_config.d/00-ryadom.conf 0644 <<'EOF'
# Создано setup.sh трубы «Компьютер рядом»: вход только по ключу.
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin prohibit-password
MaxAuthTries 3
LoginGraceTime 20
EOF
  if ! sshd -t; then
    rm -f /etc/ssh/sshd_config.d/00-ryadom.conf
    die "sshd -t не принял настройку — файл убран, SSH не тронут"
  fi
  systemctl reload ssh.service 2>/dev/null || systemctl reload sshd.service 2>/dev/null || true
  if sshd -T 2>/dev/null | grep -qi '^passwordauthentication no'; then
    say "SSH: вход только по ключу"
  else
    say "внимание: sshd -T не показывает PasswordAuthentication no — проверь руками"
  fi
fi

# ---------- 7. Автообновления безопасности, ночная перезагрузка при нужде ----------
put /etc/apt/apt.conf.d/20auto-upgrades 0644 <<'EOF'
APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";
EOF
put /etc/apt/apt.conf.d/52ryadom-unattended 0644 <<'EOF'
Unattended-Upgrade::Automatic-Reboot "true";
Unattended-Upgrade::Automatic-Reboot-Time "04:30";
EOF
systemctl enable --now unattended-upgrades.service >/dev/null 2>&1 || true

# ---------- 8. Сеть ядра и журнал ----------
printf 'net.ipv4.tcp_notsent_lowat = 16384\n' | put /etc/sysctl.d/60-ryadom.conf 0644
sysctl -q -p /etc/sysctl.d/60-ryadom.conf >&2 || true
install -d -m 0755 /etc/systemd/journald.conf.d
printf '[Journal]\nMaxRetentionSec=7day\n' | put /etc/systemd/journald.conf.d/60-ryadom.conf 0644
systemctl restart systemd-journald.service 2>/dev/null || true

say "готово. Две строки ниже — в txt\\vps.txt на ПК (pin= и secret=), вместе с host= и port=$PC_PORT"
print_lines
